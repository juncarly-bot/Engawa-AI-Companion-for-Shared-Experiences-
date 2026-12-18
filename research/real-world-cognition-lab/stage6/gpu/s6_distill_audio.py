"""Stage-6 GPU Task: distillation + compression.
Teacher = CLAP(laion/clap-htsat-unfused) + trained MLP multi-label head (trained on folds1-3 clean + 2400 mixtures).
Student = lightweight CRNN (~0.09M params) trained on folds1-3 with:
  (A) hard labels only (same data, same steps), (B) hard + teacher soft targets (distillation).
Evaluated on folds4-5 clean 800 real recordings + 285 artificial mixtures (same deterministic test set as v2)
plus event-level metrics. Exports ONNX/INT8 for student. Raw ESC-50 ephemeral; CC BY-NC 4.0 non-commercial research weights."""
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
# ---------- data ----------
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
        e = min(80000, st + len(seg))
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
        a = ap(y[:, c], scores[:, c])
        if a is not None: aps.append(a)
    return {"macro_f1": round(float(np.mean(f1s)), 4), "mAP": round(float(np.mean(aps)), 4), "n_classes_eval": len(f1s)}
def snr_top1(scores):
    out = {}
    for snr in SNRS:
        idx = [i for i, c in enumerate(mix_cases) if c["n_src"] == 2 and c["snr"] == snr]
        top1 = np.mean([int(scores[i].argmax() == mix_cases[i]["labels"][0]) for i in idx]); top3 = np.mean([int(mix_cases[i]["labels"][0] in np.argsort(-scores[i])[:3]) for i in idx])
        out[str(snr)] = {"n": len(idx), "target_top1": round(float(top1), 4), "target_top3": round(float(top3), 4)}
    return out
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
def event_metrics(pm):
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
    return {"total_gt_events": total_gt, "pred_events": total_pred, "hits": max(0, total_gt - miss), "miss_rate": round(miss / max(1, total_gt), 4), "false_alarms": fa,
            "false_alarms_per_mixture": round(fa / max(1, len(mix_cases)), 4), "event_recall": round((total_gt - miss) / max(1, total_gt), 4),
            "event_precision": round((total_gt - miss) / max(1, total_pred), 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}

# ---------- teacher: CLAP + MLP head ----------
res = {"dataset": "ESC-50 folds1-3 train / folds4-5 test; artificial 2/3-source mixtures; CC BY-NC 4.0 (non-commercial research weights only)"}
Etr = None; teacher = None; cp = None; cm = None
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
    rng_c = random.Random(909); tr_w = [w for w, _, _ in train_items]; tr_y = [np.eye(NC)[lab] for _, lab, _ in train_items]
    for _ in range(2400):
        w, fl, cl = sample_train_item(rng_c); tr_w.append(w); tr_y.append(cl)
    tr_y = np.stack(tr_y, 0).astype(np.float32)
    t0 = time.time(); Etr = clap_embed(tr_w, batch=32); log(f"CLAP teacher train embeddings {Etr.shape} {time.time()-t0:.1f}s")
    torch.manual_seed(0)
    class MLPHead(nn.Module):
        def __init__(self, ind=512, hid=256, out=NC):
            super().__init__(); self.net = nn.Sequential(nn.Linear(ind, hid), nn.ReLU(), nn.Dropout(0.2), nn.Linear(hid, out))
        def forward(self, x): return self.net(x)
    teacher = MLPHead().to(device); Xt = torch.tensor(Etr, device=device); Yt = torch.tensor(tr_y, device=device)
    opt = torch.optim.AdamW(teacher.parameters(), lr=2e-3, weight_decay=1e-3)
    for ep in range(35):
        perm = torch.randperm(len(Xt)); teacher.train()
        for i in range(0, len(Xt), 128):
            idx = perm[i:i + 128]; opt.zero_grad(); loss = F.binary_cross_entropy_with_logits(teacher(Xt[idx]), Yt[idx]); loss.backward(); opt.step()
    teacher.eval()
    with torch.no_grad():
        Eclean = clap_embed(clean_wavs, batch=32); Emix = clap_embed(mix_wavs, batch=32)
        tsc = torch.sigmoid(teacher(torch.tensor(Eclean, device=device))).cpu().numpy(); tsm = torch.sigmoid(teacher(torch.tensor(Emix, device=device))).cpu().numpy()
    teacher_clean = {**multilabel_metrics(y_clip, tsc), "top1_clip": round(float(np.mean(tsc.argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)}
    teacher_mix = multilabel_metrics(y_mix, tsm)
    res["teacher"] = {"model": mid, "load_s": round(load_s, 1), "head_params": int(sum(p.numel() for p in teacher.parameters())), "clean_real_records": teacher_clean, "mixtures_overall": teacher_mix,
                      "two_source_by_snr": snr_top1(tsm), "train_clean": 1200, "train_mixtures": 2400}
    log("TEACHER " + json.dumps({"clean": teacher_clean, "mix": teacher_mix, "top1_by_snr": {k: v["target_top1"] for k, v in res["teacher"]["two_source_by_snr"].items()}}, ensure_ascii=False))
    # ---------- distillation training data: 1200 clean train + 3000 train mixtures (seed 910) ----------
    rng_d = random.Random(910)
    clean_w = [w for w, _, _ in train_items]; clean_y = [np.eye(NC)[lab] for _, lab, _ in train_items]
    clean_fl = [np.ones((OUT_FRAMES, NC), dtype=np.float32) * 0.0 for _ in range(len(train_items))]
    for i, (w, lab, fn) in enumerate(train_items): clean_fl[i][:, lab] = 1.0
    mix_d_w = []; mix_d_fl = []; mix_d_cl = []
    for _ in range(3000):
        w, fl, cl = sample_train_item(rng_d); mix_d_w.append(w); mix_d_fl.append(fl); mix_d_cl.append(cl)
    t0 = time.time(); Emix_tr = clap_embed(mix_d_w, batch=32); log(f"CLAP distill-train embeddings {Emix_tr.shape} {time.time()-t0:.1f}s")
    with torch.no_grad():
        soft_clean = torch.sigmoid(teacher(torch.tensor(Etr[:len(clean_w)], device=device))).cpu().numpy()
        soft_mix = torch.sigmoid(teacher(torch.tensor(Emix_tr, device=device))).cpu().numpy()
    # release CLAP backbone
    del cm, cp; cleanup()
    soft_all = np.concatenate([soft_clean, soft_mix], 0).astype(np.float32)
    hard_all = np.concatenate([np.stack(clean_y, 0).astype(np.float32), np.stack(mix_d_cl, 0).astype(np.float32)], 0)
    frame_all = np.concatenate([np.stack(clean_fl, 0).astype(np.float16), np.stack(mix_d_fl, 0).astype(np.float16)], 0)
    wav_all = clean_w + mix_d_w
    log(f"distill train set wavs {len(wav_all)} frames {frame_all.shape} soft {soft_all.shape}")
    res["distill_train"] = {"n_clean": len(clean_w), "n_mixtures": len(mix_d_w), "teacher_soft_label_mean_pos": round(float(soft_all.mean()), 4), "hard_pos_mean": round(float(hard_all.mean()), 4)}
except Exception as e:
    import traceback; log("TEACHER/DATA ERROR " + repr(e) + traceback.format_exc()[-1500:]); res["error"] = repr(e)
    sj("audio_distill_metrics.json", res); sys.exit(1)

# ---------- student CRNN training (hard-only vs distilled) ----------
import torchaudio
mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=HOP, n_mels=N_MELS, f_min=40, f_max=8000).to(device)
def to_feat(wav_batch):
    x = wav_batch.to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5); return m.unsqueeze(1)
class StudentCRNN(nn.Module):
    def __init__(self, n_classes=NC, hidden=48):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 16); self.c2 = cbr(16, 32); self.c3 = cbr(32, 64); self.c4 = cbr(64, 64)
        self.drop = nn.Dropout(0.2); self.gru = nn.GRU(64, hidden, batch_first=True, bidirectional=True); self.out = nn.Linear(hidden * 2, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
        x = self.drop(x.mean(dim=2)); x = x.permute(0, 2, 1); y, _ = self.gru(x); return self.out(y)

def train_student(mode, steps=2600, batch=16, seed=611):
    random.seed(seed); np.random.seed(seed); torch.manual_seed(seed)
    model = StudentCRNN().to(device); nparams = int(sum(p.numel() for p in model.parameters()))
    opt = torch.optim.AdamW(model.parameters(), lr=2.5e-3, weight_decay=1e-4); sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=steps)
    rng_s = random.Random(seed); t0 = time.time(); model.train(); losses = []
    for step in range(steps):
        idx = [rng_s.randrange(len(wav_all)) for _ in range(batch)]
        w = torch.tensor(np.stack([wav_all[i] for i in idx])); x = to_feat(w)
        y_frame = torch.tensor(frame_all[idx].astype(np.float32)).to(device)
        logits = model(x)
        hard_loss = F.binary_cross_entropy_with_logits(logits, y_frame, pos_weight=torch.tensor(3.0, device=device))
        if mode == "distill":
            y_soft = torch.tensor(soft_all[idx]).to(device)
            clip_logits = logits.max(dim=1).values  # clip-level logits for teacher soft targets [B,NC]
            soft_loss = F.binary_cross_entropy_with_logits(clip_logits, y_soft)
            loss = hard_loss + 0.5 * soft_loss
        else:
            loss = hard_loss
        opt.zero_grad(); loss.backward(); opt.step(); sched.step(); losses.append(float(loss.item()))
        if step % 400 == 0: log(f"student[{mode}] step {step} loss {np.mean(losses[-100:]):.4f} elapsed {time.time()-t0:.1f}s")
    model.eval(); train_s = time.time() - t0
    torch.save(model.state_dict(), OUT / f"audio_student_{mode}.pt")
    @torch.no_grad()
    def predict_batch(wl, bs=16):
        outs = []
        for i in range(0, len(wl), bs):
            w = torch.tensor(np.stack(wl[i:i + bs])).to(device); logits = model(to_feat(w)); outs.append(torch.sigmoid(logits).cpu().numpy())
        return np.concatenate(outs, 0)
    pc = predict_batch(clean_wavs, 16); pm = predict_batch(mix_wavs, 16)
    cs = pc.max(axis=1); ms = pm.max(axis=1)
    clean_m = {**multilabel_metrics(y_clip, cs), "top1_clip": round(float(np.mean(cs.argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)}
    mix_m = multilabel_metrics(y_mix, ms); ev_met = event_metrics(pm)
    torch.cuda.synchronize(); t0 = time.time()
    for i in range(20): _ = predict_batch([clean_wavs[i]], 1)
    torch.cuda.synchronize(); single_ms = 1000 * (time.time() - t0) / 20
    out = {"n_params": nparams, "state_fp32_bytes_estimate": int(nparams * 4), "train_steps": steps, "train_seconds": round(train_s, 1), "final_loss_mean_last100": round(float(np.mean(losses[-100:])), 4),
           "clean_real_records": clean_m, "mixtures_overall": mix_m, "two_source_by_snr": snr_top1(ms), "event_metrics": ev_met, "single_latency_ms": round(single_ms, 3)}
    log(f"STUDENT[{mode}] " + json.dumps({"clean": clean_m, "mix": mix_m, "events": ev_met, "top1_by_snr": {k: v["target_top1"] for k, v in out["two_source_by_snr"].items()}, "ms": out["single_latency_ms"]}, ensure_ascii=False)[:900])
    return out, model

try:
    hard_res, hard_model = train_student("hard")
    dist_res, dist_model = train_student("distill")
    res["student_hard_only"] = hard_res; res["student_distilled"] = dist_res
    res["delta_distill_minus_hard"] = {
        "clean_top1": round(dist_res["clean_real_records"]["top1_clip"] - hard_res["clean_real_records"]["top1_clip"], 4),
        "clean_macro_f1": round(dist_res["clean_real_records"]["macro_f1"] - hard_res["clean_real_records"]["macro_f1"], 4),
        "clean_mAP": round(dist_res["clean_real_records"]["mAP"] - hard_res["clean_real_records"]["mAP"], 4),
        "mix_macro_f1": round(dist_res["mixtures_overall"]["macro_f1"] - hard_res["mixtures_overall"]["macro_f1"], 4),
        "mix_mAP": round(dist_res["mixtures_overall"]["mAP"] - hard_res["mixtures_overall"]["mAP"], 4),
        "event_recall": round(dist_res["event_metrics"]["event_recall"] - hard_res["event_metrics"]["event_recall"], 4),
        "event_precision": round(dist_res["event_metrics"]["event_precision"] - hard_res["event_metrics"]["event_precision"], 4)}
    # export distilled student ONNX/INT8
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime"], check=True, timeout=300)
        import onnxruntime as ort
        from onnxruntime.quantization import quantize_dynamic, QuantType
        m = dist_model.cpu().eval(); dummy = torch.randn(1, 1, N_MELS, 501); p32 = OUT / "audio_student_distilled.onnx"
        torch.onnx.export(m, dummy, str(p32), input_names=["mel"], output_names=["logits"], opset_version=17, dynamic_axes={"mel": {0: "b"}, "logits": {0: "b"}})
        p8 = OUT / "audio_student_distilled_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
        sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
        for _ in range(3): sess.run(None, {"mel": xin})
        t0 = time.perf_counter()
        for _ in range(20): sess.run(None, {"mel": xin})
        ms32 = 1000 * (time.perf_counter() - t0) / 20
        s8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"]); t0 = time.perf_counter()
        for _ in range(20): s8.run(None, {"mel": xin})
        ms8 = 1000 * (time.perf_counter() - t0) / 20
        res["export_distilled_student"] = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_batch1": round(ms32, 2), "onnx_int8_cpu_ms_batch1": round(ms8, 2),
                                           "state_fp16_bytes_estimate": int(dist_res["n_params"] * 2)}
        log("EXPORT " + json.dumps(res["export_distilled_student"]))
    except Exception as e:
        import traceback; log("EXPORT ERROR " + repr(e) + traceback.format_exc()[-1000:]); res["export_distilled_student"] = {"error": repr(e)}
except Exception as e:
    import traceback; log("STUDENT ERROR " + repr(e) + traceback.format_exc()[-1500:]); res["student_error"] = repr(e)

sj("audio_distill_metrics.json", res)
log("AUDIO DISTILL FINISHED")
print("FINAL_AUDIODISTILL=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('*distill*')) + sorted(OUT.glob('audio_student*'))}, ensure_ascii=False))
