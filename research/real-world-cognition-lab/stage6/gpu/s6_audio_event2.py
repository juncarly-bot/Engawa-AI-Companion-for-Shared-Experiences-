"""Stage-6 GPU Task B2 (T4): improved audio event learning on ESC-50 real clips + artificial mixtures.
1) Larger/longer CRNN v2 trained on folds1-3 clean+mixtures (2200 steps).
2) CLAP-backbone multi-label heads (MLP and linear) trained on folds1-3 clean+mixtures embeddings.
Evaluates on folds4-5 clean real recordings + same artificial 2/3-source test mixtures;
exports ONNX/INT8 and compares with Stage6 zero-shot CLAP baseline (from prev metrics upload).
Raw ESC-50 audio ephemeral; CC BY-NC 4.0 -> non-commercial research weights."""
import csv, gc, json, math, os, random, subprocess, sys, time, zipfile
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
SR = 16000; OUT_FRAMES = 125; FPS_OUT = OUT_FRAMES / 5.0; N_MELS = 64; HOP = 160
prev = json.loads(Path("/content/prev_audio_event_metrics.json").read_text(encoding="utf-8")) if Path("/content/prev_audio_event_metrics.json").exists() else {}
# data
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
from scipy.signal import resample_poly
t0 = time.time(); wavs = {}
for r in rows:
    w, sr = sf.read(str(esc_dir / "audio" / r["filename"]), dtype="float32")
    if w.ndim > 1: w = w.mean(1)
    if sr != 16000: w = librosa.resample(w, orig_sr=sr, target_sr=16000)
    if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
    wavs[r["filename"]] = w[:80000].astype(np.float32)
train_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) <= 3]
test_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) >= 4]
log(f"loaded ESC 2000 clips {time.time()-t0:.1f}s")
SNRS = [-10, -5, 0, 5, 10, 20]

def make_buffer(sources, target_frames=OUT_FRAMES):
    mix = np.zeros(80000, dtype=np.float32); frame_lab = np.zeros((target_frames, NC), dtype=np.float32); clip_lab = np.zeros(NC, dtype=np.float32)
    for (w, lab, onset_s, dur_s, snr_db) in sources:
        st = int(onset_s * SR); n = int(dur_s * SR); seg = w[:n].copy(); seg = seg / (np.sqrt(np.mean(seg ** 2)) + 1e-6) * (10 ** (-snr_db / 20.0)) * 0.1
        e = min(80000, st + len(seg));
        if e > st: mix[st:e] += seg[:e - st]
        f0 = min(target_frames - 1, int(round(onset_s * FPS_OUT))); f1 = min(target_frames - 1, int(round((onset_s + dur_s) * FPS_OUT)))
        frame_lab[f0:f1 + 1, lab] = 1.0; clip_lab[lab] = 1.0
    mx = float(np.max(np.abs(mix)))
    if mx > 0.98: mix *= 0.98 / mx
    return mix, frame_lab, clip_lab

def sample_train_item(rng):
    k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
    chosen = rng.sample(train_items, k); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8; onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
        snr = 0.0 if j == 0 else rng.choice(SNRS)
        srcs.append((w, lab, onset, dur, snr))
    return make_buffer(srcs)

def sample_mixture_from_test(test_subset, rng, n_src=2, snr=None):
    chosen = rng.sample(test_subset, n_src); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.8, 4.0); onset = rng.uniform(0.0, max(0.0, 4.9 - dur)); snr_j = 0.0 if j == 0 else (snr if snr is not None else rng.choice(SNRS))
        srcs.append((w, lab, onset, dur, snr_j))
    return chosen, srcs
# build same test mixtures as previous run (deterministic seed 607)
rng = random.Random(607); mix_cases = []; mix_wavs = []
for n_src, snr, n in [(2, -10, 35), (2, -5, 35), (2, 0, 40), (2, 5, 40), (2, 10, 40), (2, 20, 35), (3, None, 60)]:
    for _ in range(n):
        chosen, srcs = sample_mixture_from_test(test_items, rng, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); mix_wavs.append(w); mix_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_mix = np.zeros((len(mix_cases), NC), dtype=int)
for i, c in enumerate(mix_cases):
    for l in c["labels"]: y_mix[i, l] = 1
y_clip = np.eye(NC)[[lab for _, lab, _ in test_items]]
clean_wavs = [w for w, _, _ in test_items]

def ap(y_true, y_score):
    order = np.argsort(-y_score); y = y_true[order]; tp = np.cumsum(y); prec = tp / (np.arange(len(y)) + 1.0); npos = int(y.sum())
    return float((prec * y).sum() / npos) if npos > 0 else None
def multilabel_metrics(y, scores, thr=0.5):
    pred = (scores >= thr).astype(int); f1s = []; aps = []
    for c in range(NC):
        tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
        if (y[:, c].sum() + pred[:, c].sum()) > 0: f1s.append(2 * tp / max(1, 2 * tp + fp + fn))
        a = ap(y[:, c], scores[:, c]);
        if a is not None: aps.append(a)
    return {"macro_f1": round(float(np.mean(f1s)), 4), "mAP": round(float(np.mean(aps)), 4), "n_classes_eval": len(f1s)}
def snr_top1(scores, ytrue):
    out = {}
    for snr in SNRS:
        idx = [i for i, c in enumerate(mix_cases) if c["n_src"] == 2 and c["snr"] == snr]
        if not idx: continue
        top1 = np.mean([int(scores[i].argmax() == mix_cases[i]["labels"][0]) for i in idx]); top3 = np.mean([int(mix_cases[i]["labels"][0] in np.argsort(-scores[i])[:3]) for i in idx])
        out[str(snr)] = {"n": len(idx), "target_top1": round(float(top1), 4), "target_top3": round(float(top3), 4)}
    return out

# ---------- CLAP embeddings + trained multi-label heads ----------
clap_out = {"zero_shot_prev": prev.get("clap_zero_shot", {})}
try:
    from transformers import AutoProcessor, ClapModel
    mid = "laion/clap-htsat-unfused"; t0 = time.time(); cp = AutoProcessor.from_pretrained(mid); cm = ClapModel.from_pretrained(mid).to(device).eval(); load_s = time.time() - t0
    def cemb(o):
        if hasattr(o, "pooler_output") and o.pooler_output is not None: return o.pooler_output
        if hasattr(o, "last_hidden_state"): return o.last_hidden_state.mean(1)
        return o
    @torch.no_grad()
    def clap_embed(wlist, batch=32):
        outs = []
        for i in range(0, len(wlist), batch):
            arrs = [resample_poly(w, 3, 1).astype(np.float32) for w in wlist[i:i + batch]]
            inp = cp(audio=arrs, sampling_rate=48000, return_tensors="pt", padding=True); inp = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in inp.items()}
            a = cemb(cm.get_audio_features(**inp)).float(); a = a / a.norm(dim=-1, keepdim=True); outs.append(a.cpu().numpy())
        return np.concatenate(outs, 0)
    # train mixtures for head (2400) + clean train 1200
    rng_c = random.Random(909); tr_w = [w for w, _, _ in train_items]; tr_y = [np.eye(NC)[lab] for _, lab, _ in train_items]
    for _ in range(2400):
        w, fl, cl = sample_train_item(rng_c); tr_w.append(w); tr_y.append(cl)
    tr_y = np.stack(tr_y, 0).astype(np.float32)
    t0 = time.time(); Etr = clap_embed(tr_w, batch=32); log(f"CLAP train embeddings {Etr.shape} {time.time()-t0:.1f}s")
    Eclean = clap_embed(clean_wavs, batch=32); Emix = clap_embed(mix_wavs, batch=32)
    torch.manual_seed(0)
    class MLPHead(nn.Module):
        def __init__(self, ind=512, hid=256, out=NC): super().__init__(); self.net = nn.Sequential(nn.Linear(ind, hid), nn.ReLU(), nn.Dropout(0.2), nn.Linear(hid, out))
        def forward(self, x): return self.net(x)
    Xt = torch.tensor(Etr, device=device); Yt = torch.tensor(tr_y, device=device)
    heads = {}
    for name, model in [("clap_mlp_head", MLPHead().to(device)), ("clap_linear_head", nn.Linear(512, NC).to(device))]:
        opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-3)
        for ep in range(35):
            perm = torch.randperm(len(Xt)); model.train()
            for i in range(0, len(Xt), 128):
                idx = perm[i:i + 128]; opt.zero_grad(); loss = F.binary_cross_entropy_with_logits(model(Xt[idx]), Yt[idx]); loss.backward(); opt.step()
        model.eval()
        with torch.no_grad():
            sc = torch.sigmoid(model(torch.tensor(Eclean, device=device))).cpu().numpy(); sm = torch.sigmoid(model(torch.tensor(Emix, device=device))).cpu().numpy()
        clean_m = multilabel_metrics(y_clip, sc); top1 = float(np.mean(sc.argmax(1) == np.array([lab for _, lab, _ in test_items])))
        mix_m = multilabel_metrics(y_mix, sm)
        sz = sum(p.numel() * 4 for p in model.parameters())
        heads[name] = {"n_params": int(sum(p.numel() for p in model.parameters())), "fp32_bytes_estimate": int(sz), "clean_real_records": {**clean_m, "top1_clip": round(top1, 4)}, "mixtures_overall": mix_m, "two_source_by_snr": snr_top1(sm, y_mix)}
        torch.save(model.state_dict(), OUT / (name + ".pt"))
        log(name + " " + json.dumps({"clean": heads[name]["clean_real_records"], "mix": mix_m, "top1_by_snr": {k: v["target_top1"] for k, v in heads[name]["two_source_by_snr"].items()}}, ensure_ascii=False))
    clap_out.update({"model": mid, "load_s": round(load_s, 1), "trained_heads": heads, "n_train_clean": 1200, "n_train_mixtures": 2400,
                     "note": "CLAP-backbone heads are multi-label clip-level (512->50), trained on folds1-3 real+artificial mixtures; backbone is heavy (server/research), not lightweight"})
    del cm, cp; cleanup()
except Exception as e:
    import traceback; log("CLAP HEAD ERROR " + repr(e) + traceback.format_exc()[-1500:])

# ---------- improved CRNN v2 ----------
try:
    import torchaudio
    mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=HOP, n_mels=N_MELS, f_min=40, f_max=8000).to(device)
    def to_feat(wav_batch):
        x = wav_batch.to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5); return m.unsqueeze(1)
    class CRNN2(nn.Module):
        def __init__(self, n_classes=NC, hidden=96):
            super().__init__()
            def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
            self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128)
            self.drop = nn.Dropout(0.25); self.gru = nn.GRU(128, hidden, batch_first=True, bidirectional=True); self.out = nn.Linear(hidden * 2, n_classes)
        def forward(self, x):
            x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
            x = self.drop(x.mean(dim=2)); x = x.permute(0, 2, 1); y, _ = self.gru(x); return self.out(y)
    rng2 = random.Random(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
    model = CRNN2().to(device); nparams = sum(p.numel() for p in model.parameters()); log(f"CRNN2 params {nparams/1e6:.3f}M")
    STEPS = 2200; BATCH = 16; opt = torch.optim.AdamW(model.parameters(), lr=2.5e-3, weight_decay=1e-4); sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=STEPS)
    t0 = time.time(); model.train(); losses = []
    for step in range(STEPS):
        items = [sample_train_item(rng2) for _ in range(BATCH)]; w = torch.tensor(np.stack([x[0] for x in items])); fl = torch.tensor(np.stack([x[1] for x in items]))
        x = to_feat(w); y = fl.to(device); logits = model(x)
        if logits.shape[1] != y.shape[1]: logits = F.interpolate(logits.transpose(1, 2), size=y.shape[1], mode="linear", align_corners=False).transpose(1, 2)
        loss = F.binary_cross_entropy_with_logits(logits, y, pos_weight=torch.tensor(3.0, device=device))
        opt.zero_grad(); loss.backward(); opt.step(); sched.step(); losses.append(float(loss.item()))
        if step % 200 == 0: log(f"crnn2 step {step} loss {np.mean(losses[-100:]):.4f} elapsed {time.time()-t0:.1f}s")
    model.eval(); torch.save(model.state_dict(), OUT / "audio_crnn_v2.pt")
    @torch.no_grad()
    def predict_batch(wl, batch=16):
        outs = []
        for i in range(0, len(wl), batch):
            w = torch.tensor(np.stack(wl[i:i + batch])).to(device); logits = model(to_feat(w)); outs.append(torch.sigmoid(logits).cpu().numpy())
        return np.concatenate(outs, 0)
    pc = predict_batch(clean_wavs, 16); pm = predict_batch(mix_wavs, 16)
    cs = pc.max(axis=1); ms = pm.max(axis=1)
    clean_m = multilabel_metrics(y_clip, cs); top1 = float(np.mean(cs.argmax(1) == np.array([lab for _, lab, _ in test_items]))); mix_m = multilabel_metrics(y_mix, ms)
    # event metrics
    def events_from_trace(trace, thr=0.4, min_len=2):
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
    evs = events_from_trace(pm, 0.4, 2); miss = fa = total_gt = total_pred = 0; errs = []
    for i, c in enumerate(mix_cases):
        ev = evs[i]
        for src, lab in zip(c["srcs"], c["labels"]):
            onset_s, dur_s, snr_j = src; g0 = int(round(onset_s * FPS_OUT)); g1 = min(OUT_FRAMES - 1, int(round((onset_s + dur_s) * FPS_OUT))); total_gt += 1
            pe = ev.get(lab, []); best_iou = 0.0; best = None
            for k, (p0, p1, ps) in enumerate(pe):
                inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                if inter / max(1, union) > best_iou: best_iou = inter / max(1, union); best = k
            if best is not None and best_iou >= 0.1: errs.append(abs(pe[best][0] - g0) / FPS_OUT)
            else: miss += 1
        for lab, pe in ev.items():
            gs = [(int(round(src[0] * FPS_OUT)), min(OUT_FRAMES - 1, int(round((src[0] + src[1]) * FPS_OUT)))) for src, l in zip(c["srcs"], c["labels"]) if l == lab]
            for (p0, p1, ps) in pe:
                total_pred += 1; ok = False
                for (g0, g1) in gs:
                    inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                    if inter / max(1, union) >= 0.1: ok = True; break
                if not ok: fa += 1
    ev_met = {"total_gt_events": total_gt, "pred_events": total_pred, "hits": max(0, total_gt - miss), "miss_rate": round(miss / max(1, total_gt), 4), "false_alarms": fa, "false_alarms_per_mixture": round(fa / max(1, len(mix_cases)), 4), "event_recall": round((total_gt - miss) / max(1, total_gt), 4), "event_precision": round((total_gt - miss) / max(1, total_pred), 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}
    # latencies
    torch.cuda.synchronize(); t0 = time.time()
    for i in range(20): _ = predict_batch([clean_wavs[i]], 1)
    torch.cuda.synchronize(); single_ms = 1000 * (time.time() - t0) / 20
    torch.cuda.synchronize(); t0 = time.time(); _ = predict_batch(clean_wavs, 16); torch.cuda.synchronize(); bs = time.time() - t0
    crnn2 = {"clean_real_records": {**clean_m, "top1_clip": round(top1, 4)}, "mixtures_overall": mix_m, "two_source_by_snr": snr_top1(ms, y_mix), "event_metrics": ev_met,
             "single_latency_ms": round(single_ms, 3), "batch16_per_clip_ms": round(1000 * bs / len(clean_wavs), 3), "rtf": round(bs / (len(clean_wavs) * 5.0), 5), "model_params": int(nparams), "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1), "train_steps": STEPS}
    log("CRNN2 " + json.dumps({"clean": crnn2["clean_real_records"], "mix": mix_m, "events": ev_met, "single_ms": crnn2["single_latency_ms"], "batch_ms": crnn2["batch16_per_clip_ms"]}, ensure_ascii=False)[:700])
    # ONNX export fixed (legacy exporter)
    export = {}
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime", "onnxscript"], check=True, timeout=300)
        import onnxruntime as ort
        from onnxruntime.quantization import quantize_dynamic, QuantType
        class Wrap(nn.Module):
            def __init__(self, m): super().__init__(); self.m = m
            def forward(self, x):
                y = self.m(x); return F.interpolate(y.transpose(1, 2), size=OUT_FRAMES, mode="linear", align_corners=False).transpose(1, 2)
        wrap = Wrap(model).eval().cpu(); dummy = torch.randn(1, 1, N_MELS, 501)
        p32 = OUT / "audio_crnn_v2.onnx"
        try: torch.onnx.export(wrap, dummy, str(p32), input_names=["mel"], output_names=["logits"], opset_version=17, dynamic_axes={"mel": {0: "b"}, "logits": {0: "b"}}, dynamo=False)
        except TypeError: torch.onnx.export(wrap, dummy, str(p32), input_names=["mel"], output_names=["logits"], opset_version=17, dynamic_axes={"mel": {0: "b"}, "logits": {0: "b"}})
        p8 = OUT / "audio_crnn_v2_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
        sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
        for _ in range(3): sess.run(None, {"mel": xin})
        t0 = time.perf_counter()
        for _ in range(20): sess.run(None, {"mel": xin})
        fp32_ms = 1000 * (time.perf_counter() - t0) / 20
        sess8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"])
        t0 = time.perf_counter()
        for _ in range(20): sess8.run(None, {"mel": xin})
        i8_ms = 1000 * (time.perf_counter() - t0) / 20
        fp16_bytes = sum(v.numel() * (2 if v.is_floating_point() else 4) for v in model.state_dict().values())
        export = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_batch1": round(fp32_ms, 2), "onnx_int8_cpu_ms_batch1": round(i8_ms, 2), "state_fp16_bytes_estimate": int(fp16_bytes)}
        log("EXPORT " + json.dumps(export))
    except Exception as e:
        import traceback; log("EXPORT ERROR " + repr(e) + traceback.format_exc()[-1200:]); export = {"error": repr(e)}
    crnn2["export"] = export
except Exception as e:
    import traceback; log("CRNN2 ERROR " + repr(e) + traceback.format_exc()[-1500:]); crnn2 = {"error": repr(e)}
out = {"dataset": "ESC-50 real audio CC BY-NC 4.0; official folds1-3 train / folds4-5 test; artificial mixtures ON-THE-FLY; 5s 16k", "clap": clap_out, "crnn_v2": crnn2, "stage6_prev": {"crnn_v1": prev.get("crnn"), "clap_zero_shot": prev.get("clap_zero_shot")}}
sj("audio_event_metrics_v2.json", out)
log("AUDIO V2 FINISHED")
print("FINAL_AUDIOV2=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}, ensure_ascii=False))
