"""Stage-6 GPU Task B (T4): ESC-50 real audio multi-label event learning.
Trains a small CRNN on ESC-50 official folds 1-3 (clean + artificial multi-source mixtures
with random onsets/SNRs) and evaluates on folds 4-5:
 - real single-label recordings (clean)
 - artificial 2-source mixtures at SNR -10..20 dB and 3-source mixtures (labels/onsets/SNR kept)
Compares CRNN vs CLAP zero-shot (same mixtures), reports Macro-F1/mAP/event-F1/onset MAE/
miss/FA/RTF/single-latency/batch-speed; exports ONNX/INT8 and FP16/pruned checks.
Raw ESC-50 audio ephemeral; CC BY-NC 4.0 -> trained weights are non-commercial research only."""
import csv, gc, json, math, os, pickle, random, shutil, subprocess, sys, time, zipfile
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import requests

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s6_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
SEED = 606; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"

# ---------- ESC-50 data ----------
try:
    esc_dir = WORK / "ESC-50-master"
    if not (esc_dir / "meta" / "esc50.csv").exists():
        z = WORK / "esc50.zip"
        if not z.exists():
            log("downloading ESC-50 zip")
            with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(z, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
        with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
    rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
    classes = sorted({r["category"] for r in rows}); c2i = {c: i for i, c in enumerate(classes)}; NC = len(classes)
    import soundfile as sf, librosa
    t0 = time.time(); wavs = {}
    for r in rows:
        w, sr = sf.read(str(esc_dir / "audio" / r["filename"]), dtype="float32")
        if w.ndim > 1: w = w.mean(1)
        if sr != 16000: w = librosa.resample(w, orig_sr=sr, target_sr=16000)
        if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
        wavs[r["filename"]] = w[:80000].astype(np.float32)
    log(f"loaded {len(wavs)} ESC clips {time.time()-t0:.1f}s")
    train_rows = [r for r in rows if int(r["fold"]) <= 3]; test_rows = [r for r in rows if int(r["fold"]) >= 4]
    train_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in train_rows]
    test_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in test_rows]
except Exception as e:
    import traceback; log("DATA ERROR " + repr(e) + traceback.format_exc()[-1500:]); raise

# ---------- feature/model ----------
SR = 16000; N_FFT = 512; HOP = 160; N_MELS = 64
mel = torch.nn.Sequential()  # use torchaudio transform
try:
    import torchaudio
    mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=N_FFT, hop_length=HOP, n_mels=N_MELS, f_min=40, f_max=8000).to(device)
except Exception:
    mel_tf = None
def to_feat(wav_batch):
    """wav_batch tensor [B, T] on GPU -> normalized log-mel [B,1,F,T]"""
    x = wav_batch.to(device)
    if mel_tf is not None:
        m = mel_tf(x)
    else:
        # fallback simple STFT magnitude
        s = torch.stft(x, n_fft=N_FFT, hop_length=HOP, return_complex=True).abs(); m = s[:, :N_MELS]
    m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
    return m.unsqueeze(1)

class CRNN(nn.Module):
    def __init__(self, n_classes=NC, n_mels=N_MELS, hidden=64):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 16); self.c2 = cbr(16, 32); self.c3 = cbr(32, 64)
        self.drop = nn.Dropout(0.2); self.gru = nn.GRU(64, hidden, batch_first=True, bidirectional=True); self.out = nn.Linear(hidden * 2, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1))
        x = self.drop(x.mean(dim=2))  # B,64,T'
        x = x.permute(0, 2, 1); y, _ = self.gru(x); return self.out(y)  # B,T',C

# helper to build frame labels: 125 output frames (T_out = ceil(501 / 4) = 126? check)
OUT_FRAMES = 125; FPS_OUT = OUT_FRAMES / 5.0  # 25 output frames/sec (40 ms/frame)
def make_buffer(sources, rng, target_frames=OUT_FRAMES):
    """sources: list of (wav, label, onset_s, dur_s, snr_db). returns mix [80000], frame_labels [T,NC], clip_labels"""
    mix = np.zeros(80000, dtype=np.float32); frame_lab = np.zeros((target_frames, NC), dtype=np.float32); clip_lab = np.zeros(NC, dtype=np.float32)
    for (w, lab, onset_s, dur_s, snr_db) in sources:
        st = int(onset_s * SR); n = int(dur_s * SR); seg = w[:n].copy()
        # scale relative to first source rms
        seg = seg / (np.sqrt(np.mean(seg ** 2)) + 1e-6) * (10 ** (-snr_db / 20.0)) * 0.1
        e = min(80000, st + len(seg));
        if e > st: mix[st:e] += seg[:e - st]
        f0 = min(target_frames - 1, int(round(onset_s * FPS_OUT))); f1 = min(target_frames - 1, int(round((onset_s + dur_s) * FPS_OUT)))
        frame_lab[f0:f1 + 1, lab] = 1.0; clip_lab[lab] = 1.0
    mx = float(np.max(np.abs(mix)))
    if mx > 0.98: mix *= 0.98 / mx
    return mix, frame_lab, clip_lab

SNRS = [-10, -5, 0, 5, 10, 20]
def sample_train_item(rng):
    k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
    chosen = rng.sample(train_items, k); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8
        onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
        snr = 0.0 if j == 0 else rng.choice(SNRS)
        srcs.append((w, lab, onset, dur, snr))
    return make_buffer(srcs, rng)

def sample_mixture_from_test(test_subset, rng, n_src=2, snr=None):
    chosen = rng.sample(test_subset, n_src); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.8, 4.0); onset = rng.uniform(0.0, max(0.0, 4.9 - dur))
        snr_j = 0.0 if j == 0 else (snr if snr is not None else rng.choice(SNRS))
        srcs.append((w, lab, onset, dur, snr_j))
    return chosen, srcs

def collate(items):
    w = torch.tensor(np.stack([x[0] for x in items])); fl = torch.tensor(np.stack([x[1] for x in items])); cl = torch.tensor(np.stack([x[2] for x in items]))
    return w, fl, cl

# ---------- train ----------
rng = random.Random(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
model = CRNN().to(device); nparams = sum(p.numel() for p in model.parameters()); log(f"CRNN params {nparams/1e6:.2f}M")
opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-4)
STEPS = 800; BATCH = 16; t0 = time.time(); model.train(); losses = []
for step in range(STEPS):
    items = [sample_train_item(rng) for _ in range(BATCH)]
    w, fl, cl = collate(items); x = to_feat(w); y = fl.to(device); logits = model(x)
    if logits.shape[1] != y.shape[1]:
        # interpolate time dimension to match label frames
        logits = F.interpolate(logits.transpose(1, 2), size=y.shape[1], mode="linear", align_corners=False).transpose(1, 2)
    # frame-level BCE with positive weighting
    loss = F.binary_cross_entropy_with_logits(logits, y, pos_weight=torch.tensor(3.0, device=device))
    opt.zero_grad(); loss.backward(); opt.step(); losses.append(float(loss.item()))
    if step % 50 == 0: log(f"train step {step} loss {np.mean(losses[-50:]):.4f} elapsed {time.time()-t0:.1f}s")
model.eval(); torch.save(model.state_dict(), OUT / "audio_crnn.pt")
log(f"trained CRNN in {time.time()-t0:.1f}s final loss {np.mean(losses[-30:]):.4f}")

# ---------- inference helpers ----------
@torch.no_grad()
def predict_batch(wavs_list, batch=16):
    outs = []
    for i in range(0, len(wavs_list), batch):
        w = torch.tensor(np.stack(wavs_list[i:i + batch])).to(device); x = to_feat(w); logits = model(x)
        outs.append(torch.sigmoid(logits).cpu().numpy())
    return np.concatenate(outs, 0)  # B,T,NC

def events_from_trace(trace, thr=0.4, min_len=2):
    """trace: [T,NC] or [B,T,NC]; returns dict class->segs or list of dicts per batch item"""
    if trace.ndim == 3: return [events_from_trace(trace[i], thr, min_len) for i in range(trace.shape[0])]
    ev = {}
    for c in range(trace.shape[1]):
        on = trace[:, c] >= thr; segs = []; s = None
        for i, v in enumerate(on):
            if v and s is None: s = i
            if (not v) and s is not None:
                if i - s >= min_len: segs.append((s, i - 1, float(trace[s:i, c].max())))
                s = None
        if s is not None and len(on) - s >= min_len: segs.append((s, len(on) - 1, float(trace[s:, c].max())))
        ev[c] = segs
    return ev

def average_precision(y_true, y_score):
    order = np.argsort(-y_score); y = y_true[order]; tp = np.cumsum(y); prec = tp / (np.arange(len(y)) + 1.0); npos = int(y.sum())
    return float((prec * y).sum() / npos) if npos > 0 else None

# clean ESC-50 test (real recordings, single-label)
t0 = time.time(); preds_clean = predict_batch([w for w, lab, fn in test_items], batch=16)
# frame downsample/upsample: use clip score = max over time
clip_scores = preds_clean.max(axis=1)  # [N,NC]
y_clip = np.eye(NC)[[lab for _, lab, _ in test_items]]
pred_clip = (clip_scores >= 0.5).astype(int)
# macro F1 (multi-label) + top1 accuracy
f1s = []; aps = []
for c in range(NC):
    tp = int(((pred_clip[:, c] == 1) & (y_clip[:, c] == 1)).sum()); fp = int(((pred_clip[:, c] == 1) & (y_clip[:, c] == 0)).sum()); fn = int(((pred_clip[:, c] == 0) & (y_clip[:, c] == 1)).sum())
    f1s.append(2 * tp / max(1, 2 * tp + fp + fn)); ap = average_precision(y_clip[:, c], clip_scores[:, c]);
    if ap is not None: aps.append(ap)
top1 = float(np.mean(preds_clean.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_items])))
clean_metrics = {"n": len(test_items), "macro_f1_frame": round(float(np.mean(f1s)), 4), "mAP": round(float(np.mean(aps)), 4), "top1_clip": round(top1, 4), "elapsed_s": round(time.time() - t0, 1)}
log("CRNN clean " + json.dumps(clean_metrics))

# artificial mixtures
rng = random.Random(607)
mix_cases = []; mix_wavs = []
for n_src, snr, n in [(2, -10, 35), (2, -5, 35), (2, 0, 40), (2, 5, 40), (2, 10, 40), (2, 20, 35), (3, None, 60)]:
    for _ in range(n):
        chosen, srcs = sample_mixture_from_test(test_items, rng, n_src=n_src, snr=snr)
        w, fl, cl = make_buffer(srcs, rng); mix_wavs.append(w); mix_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs], "filenames": [f for _, _, f in chosen]})
preds_mix = predict_batch(mix_wavs, batch=16)
mix_scores = preds_mix.max(axis=1)
y_mix = np.zeros((len(mix_cases), NC), dtype=int)
for i, c in enumerate(mix_cases):
    for l in c["labels"]: y_mix[i, l] = 1
# mixture multi-label metrics overall & by SNR for 2-source target top1
def multilabel_metrics(y, scores, thr=0.5):
    pred = (scores >= thr).astype(int); f1s = []; aps = []
    for c in range(NC):
        tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
        if (y[:, c].sum() + pred[:, c].sum()) > 0: f1s.append(2 * tp / max(1, 2 * tp + fp + fn))
        ap = average_precision(y[:, c], scores[:, c]);
        if ap is not None: aps.append(ap)
    return {"macro_f1": round(float(np.mean(f1s)), 4), "mAP": round(float(np.mean(aps)), 4), "n_classes_eval": len(f1s)}
mix_overall = multilabel_metrics(y_mix, mix_scores)
# 2-source target top1/top3 by SNR
by_snr = {}
for snr in SNRS:
    idx = [i for i, c in enumerate(mix_cases) if c["n_src"] == 2 and c["snr"] == snr]
    if not idx: continue
    top1s = []; top3s = []
    for i in idx:
        tgt = mix_cases[i]["labels"][0]; sc = mix_scores[i]; order = np.argsort(-sc)
        top1s.append(int(order[0] == tgt)); top3s.append(int(tgt in order[:3]))
    by_snr[str(snr)] = {"n": len(idx), "target_top1": round(float(np.mean(top1s)), 4), "target_top3": round(float(np.mean(top3s)), 4)}
# event-level metrics on mixtures: for each source event compare predicted events for that class
evs = events_from_trace(preds_mix, thr=0.4, min_len=2)  # list of dict(class -> [(start,end,score)]) per mixture
miss = 0; fa = 0; total_gt = 0; total_pred = 0; errs = []
for i, c in enumerate(mix_cases):
    ev = evs[i]
    for j, (src, lab) in enumerate(zip(c["srcs"], c["labels"])):
        onset_s, dur_s, snr_j = src; g0 = int(round(onset_s * FPS_OUT)); g1 = min(OUT_FRAMES - 1, int(round((onset_s + dur_s) * FPS_OUT))); total_gt += 1
        pe = ev.get(lab, []); best = None; best_iou = 0.0
        for k, (p0, p1, ps) in enumerate(pe):
            inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
            if inter / max(1, union) > best_iou: best_iou = inter / max(1, union); best = k
        if best is not None and best_iou >= 0.1:
            p0, p1, ps = pe[best]; errs.append(abs(p0 - g0) / FPS_OUT)
        else: miss += 1
    for lab, pe in ev.items():
        gs = []
        for src, l in zip(c["srcs"], c["labels"]):
            if l == lab:
                onset_s, dur_s, snr_j = src; g0 = int(round(onset_s * FPS_OUT)); g1 = min(OUT_FRAMES - 1, int(round((onset_s + dur_s) * FPS_OUT))); gs.append((g0, g1))
        for (p0, p1, ps) in pe:
            total_pred += 1; ok = False
            for (g0, g1) in gs:
                inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                if inter / max(1, union) >= 0.1: ok = True; break
            if not ok: fa += 1
event_metrics = {"total_gt_events": total_gt, "pred_events": total_pred, "hits": max(0, total_gt - miss), "miss_rate": round(miss / max(1, total_gt), 4), "false_alarms": fa,
                 "false_alarms_per_mixture": round(fa / max(1, len(mix_cases)), 4), "event_recall": round((total_gt - miss) / max(1, total_gt), 4),
                 "event_precision": round((total_gt - miss) / max(1, total_pred), 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}
# RTF + latency
w_one = [test_items[0][0]]
# single latency loop on 20 clips
torch.cuda.synchronize(); t0 = time.time()
for i in range(20): _ = predict_batch([test_items[i][0]], batch=1)
torch.cuda.synchronize(); single_ms = 1000 * (time.time() - t0) / 20
torch.cuda.synchronize(); t0 = time.time(); _ = predict_batch([w for w, _, _ in test_items], batch=16); torch.cuda.synchronize(); batch_s = time.time() - t0
rtf = batch_s / (len(test_items) * 5.0)
crnn_out = {"clean_real_records": clean_metrics, "mixtures_overall": mix_overall, "two_source_by_snr": by_snr, "event_metrics": event_metrics,
            "n_mixtures": len(mix_cases), "single_latency_ms": round(single_ms, 3), "batch16_per_clip_ms": round(1000 * batch_s / len(test_items), 3), "rtf": round(rtf, 5),
            "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1), "model_params": int(nparams)}
log("CRNN mixtures " + json.dumps(crnn_out, ensure_ascii=False)[:500])

# ---------- CLAP zero-shot baseline on same clean (subset 100? full 800 for top1; use 200 subset for speed) and all mixtures ----------
try:
    from transformers import AutoProcessor, ClapModel
    mid = "laion/clap-htsat-unfused"; t0 = time.time(); cp = AutoProcessor.from_pretrained(mid); cm = ClapModel.from_pretrained(mid).to(device).eval(); load_s = time.time() - t0
    def cemb(o):
        if hasattr(o, "pooler_output") and o.pooler_output is not None: return o.pooler_output
        if hasattr(o, "last_hidden_state"): return o.last_hidden_state.mean(1)
        return o
    def clap_audio(wavs16, batch=16):
        outs = []
        for i in range(0, len(wavs16), batch):
            arrs = [librosa.resample(w, orig_sr=16000, target_sr=48000).astype(np.float32) if False else None for w in wavs16[i:i + batch]]
            # faster resample via scipy
            from scipy.signal import resample_poly
            arrs = [resample_poly(w, 3, 1).astype(np.float32) for w in wavs16[i:i + batch]]
            inp = cp(audio=arrs, sampling_rate=48000, return_tensors="pt", padding=True); inp = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in inp.items()}
            with torch.no_grad(): a = cemb(cm.get_audio_features(**inp)).float(); a = a / a.norm(dim=-1, keepdim=True); outs.append(a.cpu().numpy())
        return np.concatenate(outs, 0)
    prompts = [f"This is a sound of {c}." for c in classes]
    tin = cp(text=prompts, return_tensors="pt", padding=True); tin = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in tin.items()}
    with torch.no_grad(): t = cemb(cm.get_text_features(**tin)).float(); t = t / t.norm(dim=-1, keepdim=True); t_np = t.cpu().numpy()
    # clean first 200 test clips
    sub = test_items[:200]; ce = clap_audio([w for w, _, _ in sub], batch=16); logits_c = ce @ t_np.T; top1 = float(np.mean(logits_c.argmax(1) == np.array([l for _, l, _ in sub])))
    # zero-shot clap on mixtures
    me = clap_audio(mix_wavs, batch=16); mlog = me @ t_np.T; mprob = 1 / (1 + np.exp(-mlog))  # independent sigmoid scores for multi-label
    mix_clap = multilabel_metrics(y_mix, mprob, thr=0.5)
    clap_by_snr = {}
    for snr in SNRS:
        idx = [i for i, c in enumerate(mix_cases) if c["n_src"] == 2 and c["snr"] == snr]
        if not idx: continue
        t1 = [int(mlog[i].argmax() == mix_cases[i]["labels"][0]) for i in idx]; t3 = [int(mix_cases[i]["labels"][0] in np.argsort(-mlog[i])[:3]) for i in idx]
        clap_by_snr[str(snr)] = {"n": len(idx), "target_top1": round(float(np.mean(t1)), 4), "target_top3": round(float(np.mean(t3)), 4)}
    clap_out = {"model": mid, "load_s": round(load_s, 1), "clean_subset_n": 200, "clean_top1": round(top1, 4), "mixtures_overall": mix_clap, "two_source_by_snr": clap_by_snr,
                "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1)}
    log("CLAP " + json.dumps(clap_out, ensure_ascii=False)[:400])
    del cm, cp, t; cleanup()
except Exception as e:
    import traceback; log("CLAP ERROR " + repr(e) + traceback.format_exc()[-1200:]); clap_out = {"error": repr(e)}

# ---------- save mixtures metadata (first 20 examples + counts) & metrics ----------
sj("audio_event_metrics.json", {"dataset": "ESC-50 real audio (CC BY-NC 4.0), official folds 1-3 train/4-5 test; mixtures are ARTIFICIAL real-clip mixtures", "crnn": crnn_out, "clap_zero_shot": clap_out,
                                 "mixture_examples": mix_cases[:8], "class_list": classes})

# ---------- ONNX/quantization/FP16/pruning checks ----------
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime"], check=True, timeout=240)
    import onnx, onnxruntime as ort
    from onnxruntime.quantization import quantize_dynamic, QuantType
    class Wrap(nn.Module):
        def __init__(self, m): super().__init__(); self.m = m
        def forward(self, x):
            y = self.m(x); return F.interpolate(y.transpose(1, 2), size=OUT_FRAMES, mode="linear", align_corners=False).transpose(1, 2)
    wrap = Wrap(model).eval().cpu(); dummy = torch.randn(1, 1, N_MELS, 501)
    p32 = OUT / "audio_crnn.onnx"; torch.onnx.export(wrap, dummy, str(p32), input_names=["mel"], output_names=["logits"], opset_version=17, dynamic_axes={"mel": {0: "b"}, "logits": {0: "b"}})
    p8 = OUT / "audio_crnn_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
    sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
    for _ in range(3): sess.run(None, {"mel": xin})
    t0 = time.perf_counter()
    for _ in range(20): sess.run(None, {"mel": xin})
    fp32_ms = 1000 * (time.perf_counter() - t0) / 20
    sess8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"])
    t0 = time.perf_counter()
    for _ in range(20): sess8.run(None, {"mel": xin})
    int8_ms = 1000 * (time.perf_counter() - t0) / 20
    # FP16 state dict size (storage)
    fp16_bytes = 0
    for k, v in model.state_dict().items(): fp16_bytes += v.numel() * (2 if v.is_floating_point() else 4)
    # unstructured magnitude pruning 30% on weights (dense storage same size; measure accuracy on clean 800)
    import torch.nn.utils.prune as prune
    model.cpu()
    for name, mod in model.named_modules():
        if isinstance(mod, (nn.Conv2d, nn.Linear)): prune.l1_unstructured(mod, name="weight", amount=0.3)
    model.to(device).eval(); preds_p = predict_batch([w for w, _, _ in test_items], batch=16); scores_p = preds_p.max(axis=1)
    prune_m = multilabel_metrics(y_clip, scores_p, thr=0.5)
    conv = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_batch1": round(fp32_ms, 2), "onnx_int8_cpu_ms_batch1": round(int8_ms, 2),
            "state_fp16_bytes_estimate": int(fp16_bytes), "prune30_dense_clean": prune_m, "note": "ONNX export input mel [B,1,64,501]; Conv/GRU supported? conversion succeeded as measured; int8 dynamic quant; prune30 dense size unchanged unless sparse format"}
    log("EXPORT " + json.dumps(conv, ensure_ascii=False))
    sj("audio_event_metrics.json", {"dataset": "ESC-50 real audio (CC BY-NC 4.0), official folds 1-3 train/4-5 test; mixtures are ARTIFICIAL real-clip mixtures", "crnn": crnn_out, "clap_zero_shot": clap_out,
                                     "mixture_examples": mix_cases[:8], "class_list": classes, "export": conv})
except Exception as e:
    import traceback; log("EXPORT ERROR " + repr(e) + traceback.format_exc()[-1200:])
log("AUDIO EVENT SCRIPT FINISHED")
print("FINAL_AUDIO_EVENT=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}, ensure_ascii=False))
