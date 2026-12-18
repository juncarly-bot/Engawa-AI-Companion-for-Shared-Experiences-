"""Stage-7 Phase 5 (T4/GPU): multi-source audio event recognition on ESC-50.
Split: train folds1-2 (800 real clips), val fold3 (400, threshold calibration/early stop), test folds4-5 (800 real clean + Stage6-identical 285 artificial mixtures seed607).
Teachers (frozen, clip-level): AST (MIT/ast-finetuned-audioset, BSD-3) + CLAP (laion/clap-htsat-unfused) embeddings -> trained MLP heads -> ensemble.
Student (frame-level): Conformer-lite CRNN with SpecAugment/noise augmentation, trained on folds1-2 on-the-fly mixtures; per-class thresholds + temporal smoothing + hysteresis calibrated on fold3 val; test fixed.
PR curves saved. Outputs -> /content/s7_outputs : audio_s7.json, s7_audio_conformer.pt, s7_audio_ast_head.pt, s7_audio_clap_head.pt
"""
import csv, gc, json, math, os, random, subprocess, sys, time, zipfile
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import requests

OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s7_work/audio"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
SR = 16000; OUT_FRAMES = 125; FPS_OUT = OUT_FRAMES / 5.0; N_MELS = 64; HOP = 160; SNRS = [-10, -5, 0, 5, 10, 20]

# ---------- data ----------
esc_dir = WORK / "ESC-50-master"
if not (esc_dir / "meta" / "esc50.csv").exists():
    z = WORK / "esc50.zip"
    if not z.exists():
        log("downloading ESC-50 zip")
        with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=300) as r:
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
train_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) in (1, 2)]
val_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) == 3]
test_items = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) >= 4]
log(f"loaded 2000 ESC clips {time.time()-t0:.1f}s; train {len(train_items)} val {len(val_items)} test {len(test_items)}")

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

def sample_mixture_from_pool(pool, rng, n_src=2, snr=None):
    chosen = rng.sample(pool, n_src); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.8, 4.0); onset = rng.uniform(0.0, max(0.0, 4.9 - dur)); snr_j = 0.0 if j == 0 else (snr if snr is not None else rng.choice(SNRS))
        srcs.append((w, lab, onset, dur, snr_j))
    return chosen, srcs

# fixed test mixtures identical to Stage6 (seed 607)
rng = random.Random(607); test_cases = []; test_mix_wavs = []
for n_src, snr, n in [(2, -10, 35), (2, -5, 35), (2, 0, 40), (2, 5, 40), (2, 10, 40), (2, 20, 35), (3, None, 60)]:
    for _ in range(n):
        chosen, srcs = sample_mixture_from_pool(test_items, rng, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); test_mix_wavs.append(w)
        test_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_test_mix = np.zeros((len(test_cases), NC), dtype=int)
for i, c in enumerate(test_cases):
    for l in c["labels"]: y_test_mix[i, l] = 1
y_test_clean = np.eye(NC)[[lab for _, lab, _ in test_items]]
test_clean_wavs = [w for w, _, _ in test_items]
# val mixtures (fold3 only) seed 608
rngv = random.Random(608); val_cases = []; val_mix_wavs = []
for i in range(300):
    n_src = 2 if i < 240 else 3; snr = SNRS[(i % 6)] if n_src == 2 else None
    chosen, srcs = sample_mixture_from_pool(val_items, rngv, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); val_mix_wavs.append(w); val_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_val_mix = np.zeros((len(val_cases), NC), dtype=int)
for i, c in enumerate(val_cases):
    for l in c["labels"]: y_val_mix[i, l] = 1
y_val_clean = np.eye(NC)[[lab for _, lab, _ in val_items]]; val_clean_wavs = [w for w, _, _ in val_items]
# train mixtures for clip-level teachers (seed 909, 2000)
rngt = random.Random(909); train_mix_wavs = []; train_mix_labels = []; train_mix_frames = []
for _ in range(2000):
    w, fl, cl = sample_train_item(rngt); train_mix_wavs.append(w); train_mix_labels.append(cl); train_mix_frames.append(fl)
train_clean_wavs = [w for w, _, _ in train_items]; train_clean_labels = np.eye(NC)[[lab for _, lab, _ in train_items]].astype(np.float32)
train_mix_labels = np.stack(train_mix_labels, 0).astype(np.float32)
log(f"mixtures ready: test {len(test_mix_wavs)} val {len(val_mix_wavs)} train {len(train_mix_wavs)}")

# ---------- metrics ----------
def ap(y_true, y_score):
    order = np.argsort(-y_score); y = y_true[order]; tp = np.cumsum(y); prec = tp / (np.arange(len(y)) + 1.0); npos = int(y.sum())
    return float((prec * y).sum() / npos) if npos > 0 else None
def multilabel_metrics(y, scores, thr=0.5, per_class_thr=None):
    if per_class_thr is None: pred = (scores >= thr).astype(int)
    else: pred = (scores >= np.array(per_class_thr)[None, :]).astype(int)
    f1s = []; aps = []
    for c in range(NC):
        tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
        if (y[:, c].sum() + pred[:, c].sum()) > 0: f1s.append(2 * tp / max(1, 2 * tp + fp + fn))
        a = ap(y[:, c], scores[:, c])
        if a is not None: aps.append(a)
    return {"macro_f1": round(float(np.mean(f1s)), 4), "mAP": round(float(np.mean(aps)), 4), "n_classes_eval": len(f1s)}
def top1_by_snr(scores, cases):
    out = {}
    for snr in SNRS:
        idx = [i for i, c in enumerate(cases) if c["n_src"] == 2 and c["snr"] == snr]
        if not idx: continue
        top1 = np.mean([int(scores[i].argmax() == cases[i]["labels"][0]) for i in idx]); top3 = np.mean([int(cases[i]["labels"][0] in np.argsort(-scores[i])[:3]) for i in idx])
        out[str(snr)] = {"n": len(idx), "target_top1": round(float(top1), 4), "target_top3": round(float(top3), 4)}
    return out
def events_from_trace(trace, thr=0.4, min_len=2, smooth=1, hyst_low=None):
    """trace [T,NC] or [B,T,NC]; returns dict/list of dicts class->[(s,e,score)]. smooth: moving-average window; hyst_low: lower threshold to keep event alive after onset."""
    if trace.ndim == 3: return [events_from_trace(trace[i], thr, min_len, smooth, hyst_low) for i in range(trace.shape[0])]
    T, C = trace.shape; tr = trace
    if smooth and smooth > 1:
        k = np.ones(smooth, dtype=np.float32) / smooth; pad = smooth // 2
        tr = np.stack([np.convolve(np.pad(trace[:, c], (pad, pad), mode="edge"), k, mode="valid")[:T] for c in range(C)], 1)
    ev = {}
    for c in range(C):
        v = tr[:, c]; on_hi = v >= thr; on_lo = v >= (hyst_low if hyst_low is not None else thr); segs = []; s = None; active = False
        for i in range(T):
            if not active and on_hi[i]: s = i; active = True
            elif active and not on_lo[i]:
                if i - s >= min_len: segs.append((s, i - 1, float(v[s:i].max())))
                active = False; s = None
        if active and T - s >= min_len: segs.append((s, T - 1, float(v[s:].max())))
        ev[c] = segs
    return ev
def event_metrics_from_events(evs, cases, iou_min=0.1):
    miss = fa = total_gt = total_pred = 0; errs = []
    for i, c in enumerate(cases):
        ev = evs[i]
        for src, lab in zip(c["srcs"], c["labels"]):
            onset_s, dur_s, snr_j = src; g0 = int(round(onset_s * FPS_OUT)); g1 = min(OUT_FRAMES - 1, int(round((onset_s + dur_s) * FPS_OUT))); total_gt += 1
            pe = ev.get(lab, []); best_iou = 0.0; best = None
            for k, (p0, p1, ps) in enumerate(pe):
                inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                if inter / max(1, union) > best_iou: best_iou = inter / max(1, union); best = k
            if best is not None and best_iou >= iou_min: errs.append(abs(pe[best][0] - g0) / FPS_OUT)
            else: miss += 1
        for lab, pe in ev.items():
            gs = [(int(round(src[0] * FPS_OUT)), min(OUT_FRAMES - 1, int(round((src[0] + src[1]) * FPS_OUT)))) for src, l in zip(c["srcs"], c["labels"]) if l == lab]
            for (p0, p1, ps) in pe:
                total_pred += 1; ok = False
                for (g0, g1) in gs:
                    inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                    if inter / max(1, union) >= iou_min: ok = True; break
                if not ok: fa += 1
    prec = (total_gt - miss) / max(1, total_pred); rec = (total_gt - miss) / max(1, total_gt); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"total_gt_events": total_gt, "pred_events": total_pred, "hits": max(0, total_gt - miss), "miss_rate": round(miss / max(1, total_gt), 4), "false_alarms": fa, "false_alarms_per_mixture": round(fa / max(1, len(cases)), 4),
            "event_precision": round(prec, 4), "event_recall": round(rec, 4), "event_f1": round(f1, 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}

results = {"dataset": "ESC-50 real clips CC BY-NC 4.0 (train folds1-2 800 / val fold3 400 / test folds4-5 800). Artificial mixtures: train 2000 seed909 online-pool folds1-2; val 300 seed608; test 285 identical to Stage6 seed607. Weights non-commercial research only.",
           "n_classes": NC, "classes": classes}

# ---------- teacher embeddings (AST, CLAP) ----------
def get_embeddings(etype):
    cache = WORK / f"emb_{etype}.npz"
    if cache.exists():
        z = np.load(cache); return {k: z[k] for k in z.files}
    if etype == "ast":
        from transformers import ASTFeatureExtractor, ASTModel
        af = ASTFeatureExtractor.from_pretrained("MIT/ast-finetuned-audioset-10-10-0.4593"); am = ASTModel.from_pretrained("MIT/ast-finetuned-audioset-10-10-0.4593").to(device).eval()
        @torch.no_grad()
        def emb(wlist, batch=16):
            outs = []
            for i in range(0, len(wlist), batch):
                arrs = [np.pad(w, (0, max(0, 102400 - len(w))))[:102400] for w in wlist[i:i + batch]]
                inp = af(arrs, sampling_rate=16000, return_tensors="pt"); feats = inp["input_values"].to(device); o = am(feats)
                f = o.pooler_output if getattr(o, "pooler_output", None) is not None else o.last_hidden_state.mean(1); outs.append(F.normalize(f.float(), dim=-1).cpu().numpy())
            return np.concatenate(outs, 0)
    else:
        from transformers import AutoProcessor, ClapModel
        cp = AutoProcessor.from_pretrained("laion/clap-htsat-unfused"); cm = ClapModel.from_pretrained("laion/clap-htsat-unfused").to(device).eval()
        @torch.no_grad()
        def emb(wlist, batch=32):
            outs = []
            for i in range(0, len(wlist), batch):
                arrs = [resample_poly(w, 3, 1).astype(np.float32) for w in wlist[i:i + batch]]
                inp = cp(audio=arrs, sampling_rate=48000, return_tensors="pt", padding=True); inp = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in inp.items()}
                o = cm.get_audio_features(**inp); f = o.pooler_output if getattr(o, "pooler_output", None) is not None else o.last_hidden_state.mean(1); f = f.float(); f = f / f.norm(dim=-1, keepdim=True); outs.append(f.cpu().numpy())
            return np.concatenate(outs, 0)
    t0 = time.time(); sets = {"train_clean": train_clean_wavs, "train_mix": train_mix_wavs, "val_clean": val_clean_wavs, "val_mix": val_mix_wavs, "test_clean": test_clean_wavs, "test_mix": test_mix_wavs}
    out = {}
    for k, wl in sets.items(): out[k] = emb(wl); log(f"{etype} emb {k} {out[k].shape} {time.time()-t0:.1f}s")
    np.savez_compressed(cache, **out); return out

class MLPHead(nn.Module):
    def __init__(self, ind, hid=256, out=NC):
        super().__init__(); self.net = nn.Sequential(nn.Linear(ind, hid), nn.ReLU(), nn.Dropout(0.2), nn.Linear(hid, out))
    def forward(self, x): return self.net(x)

def train_teacher_head(etype, E):
    torch.manual_seed(0); Xt = torch.tensor(np.concatenate([E["train_clean"], E["train_mix"]], 0), device=device); Yt = torch.tensor(np.concatenate([train_clean_labels, train_mix_labels], 0), device=device)
    model = MLPHead(E["train_clean"].shape[1]).to(device); opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-3); t0 = time.time()
    for ep in range(40):
        perm = torch.randperm(len(Xt)); model.train()
        for i in range(0, len(Xt), 128):
            idx = perm[i:i + 128]; opt.zero_grad(); loss = F.binary_cross_entropy_with_logits(model(Xt[idx]), Yt[idx]); loss.backward(); opt.step()
    model.eval()
    def sig(k):
        with torch.no_grad(): return torch.sigmoid(model(torch.tensor(E[k], device=device))).cpu().numpy()
    sc = {k: sig(k) for k in E}
    torch.save({"state_dict": model.state_dict(), "in_dim": E["train_clean"].shape[1], "hid": 256, "n_params": int(sum(p.numel() for p in model.parameters()))}, OUT / f"s7_audio_{etype}_head.pt")
    # val threshold calibration (global + per-class) on val mixtures + clean
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([sc["val_mix"], sc["val_clean"]], 0)
    best_th = 0.5; best_f1 = -1
    for th in np.linspace(0.05, 0.95, 37):
        f1 = multilabel_metrics(yv, sv, thr=th)["macro_f1"]
        if f1 > best_f1: best_f1, best_th = f1, float(th)
    per_c = []
    for c in range(NC):
        bt = best_th; bf = -1
        for th in np.linspace(0.05, 0.95, 37):
            pred = (sv[:, c] >= th).astype(int); tp = int(((pred == 1) & (yv[:, c] == 1)).sum()); fp = int(((pred == 1) & (yv[:, c] == 0)).sum()); fn = int(((pred == 0) & (yv[:, c] == 1)).sum())
            f1c = 2 * tp / max(1, 2 * tp + fp + fn)
            if f1c > bf: bf, bt = f1c, float(th)
        per_c.append(bt)
    res = {"train_seconds": round(time.time() - t0, 1), "n_params": int(sum(p.numel() for p in model.parameters())), "val_global_threshold": round(best_th, 4), "val_macro_f1_at_global": round(best_f1, 4),
           "clean_default": {**multilabel_metrics(y_test_clean, sc["test_clean"]), "top1_clip": round(float(np.mean(sc["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)},
           "clean_calibrated": {**multilabel_metrics(y_test_clean, sc["test_clean"], thr=best_th, per_class_thr=per_c), "top1_clip": round(float(np.mean(sc["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)},
           "mix_default": multilabel_metrics(y_test_mix, sc["test_mix"]), "mix_calibrated": multilabel_metrics(y_test_mix, sc["test_mix"], thr=best_th, per_class_thr=per_c),
           "two_source_by_snr": top1_by_snr(sc["test_mix"], test_cases), "val_mix_calibrated": multilabel_metrics(y_val_mix, sc["val_mix"], thr=best_th, per_class_thr=per_c), "per_class_thresholds": [round(float(x), 3) for x in per_c]}
    log(f"TEACHER[{etype}] " + json.dumps({"clean": res["clean_default"], "mix_default": res["mix_default"], "mix_cal": res["mix_calibrated"], "top1": {k: v["target_top1"] for k, v in res["two_source_by_snr"].items()}}, ensure_ascii=False)[:700])
    return res, sc, yv, sv

sc_all = {}
for etype in ["ast", "clap"]:
    try:
        t0 = time.time(); E = get_embeddings(etype); results["model_load_s"] = results.get("model_load_s", {}); results["model_load_s"][etype] = round(time.time() - t0, 1)
        r, sc, yv, sv = train_teacher_head(etype, E); results[f"teacher_{etype}"] = r; sc_all[etype] = sc; sj("audio_s7.json", results)
    except Exception as e:
        import traceback; log(f"TEACHER {etype} ERROR " + repr(e) + traceback.format_exc()[-900:]); results[f"teacher_{etype}"] = {"error": repr(e)}; sj("audio_s7.json", results)
# ensemble of available teacher heads (equal weights) on test
if len(sc_all) >= 2:
    ens = {k: 0.5 * (sc_all["ast"][k] + sc_all["clap"][k]) for k in sc_all["ast"]}
    # calibrate global threshold on val
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([ens["val_mix"], ens["val_clean"]], 0); bt, bf = 0.5, -1
    for th in np.linspace(0.05, 0.95, 37):
        f1 = multilabel_metrics(yv, sv, thr=th)["macro_f1"]
        if f1 > bf: bf, bt = f1, float(th)
    results["teacher_ensemble_ast_clap"] = {"val_global_threshold": round(bt, 4), "val_macro_f1": round(bf, 4), "clean_default": {**multilabel_metrics(y_test_clean, ens["test_clean"]), "top1_clip": round(float(np.mean(ens["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)},
        "mix_default": multilabel_metrics(y_test_mix, ens["test_mix"]), "mix_at_val_thr": multilabel_metrics(y_test_mix, ens["test_mix"], thr=bt), "two_source_by_snr": top1_by_snr(ens["test_mix"], test_cases)}
    log("TEACHER[ensemble] " + json.dumps({"clean": results["teacher_ensemble_ast_clap"]["clean_default"], "mix_default": results["teacher_ensemble_ast_clap"]["mix_default"], "top1": {k: v["target_top1"] for k, v in results["teacher_ensemble_ast_clap"]["two_source_by_snr"].items()}}, ensure_ascii=False)[:600]); sj("audio_s7.json", results)

# ---------- student frame-level Conformer-lite CRNN ----------
import torchaudio
mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=HOP, n_mels=N_MELS, f_min=40, f_max=8000).to(device)
def to_feat(wav_batch):
    x = wav_batch.to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5); return m.unsqueeze(1)
def spec_augment(m, rng, n_time=2, n_freq=2, tmax=24, fmax=8):
    B, _, Fq, T = m.shape; out = m.clone()
    for b in range(B):
        for _ in range(n_freq):
            f = rng.randint(0, fmax); f0 = rng.randint(0, max(1, Fq - f)); out[b, :, f0:f0 + f, :] = 0
        for _ in range(n_time):
            t = rng.randint(0, tmax); t0 = rng.randint(0, max(1, T - t)); out[b, :, :, t0:t0 + t] = 0
    return out
class ConformerLite(nn.Module):
    def __init__(self, n_classes=NC, d=128, n_heads=4, layers=2, ffn=256, drop=0.1):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2)
        self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, OUT_FRAMES, d))
        self.blocks = nn.ModuleList([nn.ModuleDict({
            "n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop),
            "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop),
            "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
        self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
        x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
            x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))

STEPS = int(os.environ.get("S7_AUDIO_STEPS", "4200")); BATCH = 16
torch.manual_seed(SEED); rng_s = random.Random(SEED)
model = ConformerLite().to(device); nparams = int(sum(p.numel() for p in model.parameters())); log(f"ConformerLite params {nparams}")
opt = torch.optim.AdamW(model.parameters(), lr=2.0e-3, weight_decay=1e-4); sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=STEPS)
t0 = time.time(); curve = []; best_val = {"mix_macro_f1": -1}; ckpt = OUT / "s7_audio_conformer.pt"
@torch.no_grad()
def predict_batch(wl, bs=16):
    model.eval(); outs = []
    for i in range(0, len(wl), bs):
        w = torch.tensor(np.stack(wl[i:i + bs])); logits = model(to_feat(w)); outs.append(torch.sigmoid(logits).cpu().numpy())
    return np.concatenate(outs, 0)
model.train()
for step in range(STEPS):
    rng_s.seed(SEED * 1000 + step) if False else None
    items = [sample_train_item(rng_s) for _ in range(BATCH)]
    w = torch.tensor(np.stack([x[0] for x in items])); w = w * (1.0 + 0.0)  # keep
    x = to_feat(w)
    if rng_s.random() < 0.7: x = spec_augment(x, rng_s)
    if rng_s.random() < 0.3:
        noise = torch.randn_like(w) * (w.pow(2).mean().sqrt() * (10 ** (-rng_s.uniform(12, 25) / 20.0))); x = to_feat((w + noise).clamp(-1, 1))
    y = torch.tensor(np.stack([x_[1] for x_ in items])).to(device); logits = model(x)
    loss = F.binary_cross_entropy_with_logits(logits, y, pos_weight=torch.tensor(2.0, device=device))
    opt.zero_grad(); loss.backward(); opt.step(); sched.step(); curve.append(float(loss.item()))
    if step % 300 == 0: log(f"conformer step {step} loss {np.mean(curve[-100:]):.4f} elapsed {time.time()-t0:.1f}s")
    if (step + 1) % 1400 == 0 or step == STEPS - 1:
        model.eval()
        pc = predict_batch(val_clean_wavs, 16); pm = predict_batch(val_mix_wavs, 16)
        cs = pc.max(axis=1); ms = pm.max(axis=1)
        vmix = multilabel_metrics(y_val_mix, ms); vclean = multilabel_metrics(y_val_clean, cs)
        vev = event_metrics_from_events(events_from_trace(pm, 0.4, 2), val_cases)
        rec = {"step": step + 1, "loss": round(float(np.mean(curve[-100:])), 4), "val_clean_macro_f1": vclean["macro_f1"], "val_mix_macro_f1": vmix["macro_f1"], "val_mix_mAP": vmix["mAP"], "val_event_f1": vev["event_f1"], "elapsed_s": round(time.time() - t0, 1)}
        curve.append({"eval": rec}) if False else None
        recs = curve_evals if False else None
        try: eval_curve.append(rec)
        except NameError: eval_curve = [rec]
        log("CONFORMER EVAL " + json.dumps(rec))
        torch.save({"state_dict": model.state_dict(), "step": step + 1, "val_mix_macro_f1": vmix["macro_f1"], "val_clean_macro_f1": vclean["macro_f1"]}, OUT / "s7_audio_conformer_last.pt")
        if vmix["macro_f1"] > best_val["mix_macro_f1"]:
            best_val = {"mix_macro_f1": vmix["macro_f1"], "clean_macro_f1": vclean["macro_f1"], "step": step + 1}; torch.save({"state_dict": model.state_dict(), "step": step + 1, "val": best_val}, ckpt)
        model.train()
train_seconds = time.time() - t0; log(f"conformer trained {train_seconds:.1f}s best_val {best_val}")
ck = torch.load(ckpt, map_location="cpu", weights_only=False); model.load_state_dict(ck["state_dict"]); model.eval()
# test default and calibrated decoding
ptc = predict_batch(test_clean_wavs, 16); ptm = predict_batch(test_mix_wavs, 16); pvm = predict_batch(val_mix_wavs, 16); pvc = predict_batch(val_clean_wavs, 16)
student_res = {"n_params": nparams, "train_steps": STEPS, "train_seconds": round(train_seconds, 1), "best_val": best_val, "eval_curve": eval_curve, "single_latency_ms": None,
               "clean_default": {**multilabel_metrics(y_test_clean, ptc.max(axis=1)), "top1_clip": round(float(np.mean(ptc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_items]))), 4)},
               "mix_default": multilabel_metrics(y_test_mix, ptm.max(axis=1)), "two_source_by_snr": top1_by_snr(ptm.max(axis=1), test_cases),
               "events_default": event_metrics_from_events(events_from_trace(ptm, 0.4, 2), test_cases)}
# measure latency
with torch.no_grad():
    torch.cuda.synchronize(); t1 = time.time()
    for i in range(20): _ = model(to_feat(torch.tensor(np.stack([test_clean_wavs[i]]))))
    torch.cuda.synchronize(); student_res["single_latency_ms"] = round(1000 * (time.time() - t1) / 20, 3)
    torch.cuda.synchronize(); t1 = time.time(); _ = predict_batch(test_clean_wavs, 16); torch.cuda.synchronize(); student_res["batch16_per_clip_ms"] = round(1000 * (time.time() - t1) / len(test_clean_wavs), 3)
    student_res["rtf"] = round((time.time() - t1) / (len(test_clean_wavs) * 5.0), 5); student_res["peak_allocated_mb"] = round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1) if torch.cuda.is_available() else None
# threshold calibration on val (global + class-wise + smoothing/hysteresis grid)
y_v = np.concatenate([y_val_mix, np.zeros((len(y_val_clean), NC))], 0)  # for per-class use mix frames only
def val_event(precision, recall):
    return 2 * precision * recall / max(1e-9, precision + recall)
grid = []
for smooth in [1, 3, 5]:
    for hyst_low in [None, 0.15, 0.25]:
        for thr in [0.2, 0.3, 0.4, 0.5, 0.6, 0.7]:
            if hyst_low is not None and hyst_low >= thr: continue
            ev = event_metrics_from_events(events_from_trace(pvm, thr, 2, smooth, hyst_low), val_cases)
            grid.append({"smooth": smooth, "hyst_low": hyst_low, "thr": thr, "val_event_precision": ev["event_precision"], "val_event_recall": ev["event_recall"], "val_event_f1": ev["event_f1"], "val_onset_mae_s": ev["onset_mae_s"]})
# choose: maximize F1 subject to precision >= .70 if feasible else max F1
feas = [g for g in grid if g["val_event_precision"] >= 0.70]; best_cfg = max(feas, key=lambda g: g["val_event_f1"]) if feas else max(grid, key=lambda g: g["val_event_f1"])
student_res["val_decode_grid_top10"] = sorted(grid, key=lambda g: -g["val_event_f1"])[:10]; student_res["selected_decode_on_val"] = best_cfg
evs_cal = events_from_trace(ptm, best_cfg["thr"], 2, best_cfg["smooth"], best_cfg["hyst_low"]); student_res["events_calibrated"] = event_metrics_from_events(evs_cal, test_cases)
# global score-level calibration: scale logits temperature? simple class-wise threshold on clip-level probabilities for macro-F1 using val mix
clip_val = pvm.max(axis=1); best_th, best_f1 = 0.5, -1
for th in np.linspace(0.05, 0.95, 37):
    f1 = multilabel_metrics(y_val_mix, clip_val, thr=th)["macro_f1"]
    if f1 > best_f1: best_f1, best_th = f1, float(th)
per_c = []
for c in range(NC):
    bt, bf = best_th, -1
    for th in np.linspace(0.05, 0.95, 37):
        pred = (clip_val[:, c] >= th).astype(int); tp = int(((pred == 1) & (y_val_mix[:, c] == 1)).sum()); fp = int(((pred == 1) & (y_val_mix[:, c] == 0)).sum()); fn = int(((pred == 0) & (y_val_mix[:, c] == 1)).sum()); f1c = 2 * tp / max(1, 2 * tp + fp + fn)
        if f1c > bf: bf, bt = f1c, float(th)
    per_c.append(bt)
student_res["mix_calibrated_clip_global_thr"] = round(best_th, 4); student_res["mix_calibrated_clip"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=best_th)
student_res["mix_calibrated_clip_perclass"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=best_th, per_class_thr=per_c)
# PR curve (event-level, test) for thresholds 0.05..0.95 (no smoothing, min_len 2)
pr_curve = []
for thr in np.linspace(0.05, 0.95, 19):
    ev = event_metrics_from_events(events_from_trace(ptm, float(thr), 2), test_cases); pr_curve.append({"thr": round(float(thr), 3), "event_precision": ev["event_precision"], "event_recall": ev["event_recall"], "event_f1": ev["event_f1"], "pred_events": ev["pred_events"], "onset_mae_s": ev["onset_mae_s"]})
student_res["event_pr_curve"] = pr_curve
clip_pr = []
for thr in np.linspace(0.05, 0.95, 19):
    m = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=float(thr)); clip_pr.append({"thr": round(float(thr), 3), "mix_macro_f1": m["macro_f1"], "mix_mAP": m["mAP"]})
student_res["clip_macro_f1_vs_thr"] = clip_pr
results["student_conformer"] = student_res; sj("audio_s7.json", results)
log(f"STUDENT calibrated events {json.dumps(student_res['events_calibrated'])}")
log(f"STUDENT default events {json.dumps(student_res['events_default'])}")
# optional: clip-level probability fusion teacher ensemble + student (val-calibrated weight grid) - quick
if len(sc_all) >= 2:
    try:
        ens_test = 0.5 * (sc_all["ast"]["test_mix"] + sc_all["clap"]["test_mix"]); ens_val = 0.5 * (sc_all["ast"]["val_mix"] + sc_all["clap"]["val_mix"])
        best_w = 0.0; best_s = -1
        for wgt in [0.0, 0.25, 0.5, 0.75, 1.0]:
            f1 = multilabel_metrics(y_val_mix, (1 - wgt) * ens_val + wgt * clip_val, thr=0.5)["macro_f1"]
            if f1 > best_s: best_s, best_w = f1, wgt
        fused = (1 - best_w) * ens_test + best_w * ptm.max(axis=1)
        results["fusion_teacher_ensemble_plus_student"] = {"chosen_student_weight_on_val": best_w, "val_macro_f1_at_0.5": round(best_s, 4), "mix_default": multilabel_metrics(y_test_mix, fused), "two_source_by_snr": top1_by_snr(fused, test_cases)}
        log("FUSION " + json.dumps(results["fusion_teacher_ensemble_plus_student"])[:400])
    except Exception as e: log("fusion error " + repr(e))
# text summary
results["train_clip_counts"] = {"real_train_clips": 800, "real_val_clips": 400, "real_test_clips": 800, "artificial_train_mixtures": 2000, "artificial_val_mixtures": 300, "artificial_test_mixtures": 285, "note": "real recorded clips vs artificial mixtures counted separately; no external FSD50K/DESED used in Stage7 audio training"}
sj("audio_s7.json", results)
log("AUDIO PHASE DONE")
print("FINAL_AUDIO=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("s7_audio_*"))}))
