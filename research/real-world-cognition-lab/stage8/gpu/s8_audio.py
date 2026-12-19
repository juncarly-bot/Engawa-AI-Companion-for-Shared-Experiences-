"""Stage-8 Phase 5: real-recording audio events, overlapping sources, frame distillation, calibration (T4).
Data:
  ESC-50 (CC BY-NC 4.0, research only): folds1-2 train 800 / fold3 val 400 / folds4-5 test 800 + Stage7-identical 285 artificial mixtures (seed 607) + val 300 (seed 608).
  FSD50K CC0/CC-BY-3.0 subset (from Phase-1 data prep): dev 3,300 (2,900 train / 400 val) + eval 2,300 test (200 classes, real recordings, per-clip license recorded).
Teachers: frozen AST + CLAP embeddings -> MLP heads (ESC-50 50-class; FSD50K 200-class). Ensemble = mean.
Student: multi-task Conformer-lite (250 outputs = 50 ESC + 200 FSD) trained on ESC mixtures + FSD real clips with
         hard labels + frame-level distillation from teacher source probabilities (teacher probs assigned to each source's active frames).
Eval: ESC-50 clean/mix macro-F1, event P/R/onset (val-selected decode), FSD50K eval multi-label, FSD real-recording 2-source mixtures,
      class-wise confidence calibration (EPT/ECE), unknown-sound holdout AUROC, speech/laughter/sigh class report.
Outputs -> /content/s8_outputs/audio/
"""
import csv, gc, io, json, math, os, random, re, subprocess, sys, time, zipfile
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import requests

OUT = Path("/content/s8_outputs/audio"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work/audio"); WORK.mkdir(parents=True, exist_ok=True)
PREPDIR = Path("/content/s8_outputs/data_prep")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect();
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
SR = 16000; OUT_FRAMES = 125; FPS_OUT = OUT_FRAMES / 5.0; N_MELS = 64; HOP = 160; SNRS = [-10, -5, 0, 5, 10, 20]
import soundfile as sf, librosa, torchaudio
from scipy.signal import resample_poly
t_start = time.time()

results = {"schema": "engawa-stage8-audio-v1", "dataset_note": "ESC-50 CC BY-NC 4.0 (non-commercial research only); FSD50K CC0/CC-BY-3.0 subset (commercial-friendly). Artificial mixtures over real recordings; no human GT frames.", "models": {}}
sj("audio_s8.json", results)

# ---------------- load ESC-50 ----------------
esc_dir = WORK / "ESC-50-master"
if not (esc_dir / "meta" / "esc50.csv").exists():
    z = WORK / "esc50.zip"
    if not z.exists():
        log("downloading ESC-50")
        with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=600) as r:
            r.raise_for_status()
            with open(z, "wb") as f:
                for ch in r.iter_content(1 << 20): f.write(ch)
    with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
classes = sorted({r["category"] for r in rows}); c2i = {c: i for i, c in enumerate(classes)}; NC50 = len(classes)
wavs = {}; t0 = time.time()
for r in rows:
    w, sr = sf.read(str(esc_dir / "audio" / r["filename"]), dtype="float32")
    if w.ndim > 1: w = w.mean(1)
    if sr != 16000: w = librosa.resample(w, orig_sr=sr, target_sr=16000)
    if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
    wavs[r["filename"]] = w[:80000].astype(np.float32)
train_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) in (1, 2)]
val_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) == 3]
test_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) >= 4]
log(f"ESC-50 loaded {time.time()-t0:.1f}s train {len(train_esc)} val {len(val_esc)} test {len(test_esc)}")

def make_buffer(sources, target_frames=OUT_FRAMES):
    mix = np.zeros(80000, dtype=np.float32); frame_lab = np.zeros((target_frames, NC50), dtype=np.float32); clip_lab = np.zeros(NC50, dtype=np.float32)
    for (w, lab, onset_s, dur_s, snr_db) in sources:
        st = int(onset_s * SR); n = int(dur_s * SR); seg = w[:n].copy(); seg = seg / (np.sqrt(np.mean(seg ** 2)) + 1e-6) * (10 ** (-snr_db / 20.0)) * 0.1
        e = min(80000, st + len(seg))
        if e > st: mix[st:e] += seg[:e - st]
        f0 = min(target_frames - 1, int(round(onset_s * FPS_OUT))); f1 = min(target_frames - 1, int(round((onset_s + dur_s) * FPS_OUT)))
        frame_lab[f0:f1 + 1, lab] = 1.0; clip_lab[lab] = 1.0
    mx = float(np.max(np.abs(mix)))
    if mx > 0.98: mix *= 0.98 / mx
    return mix, frame_lab, clip_lab

def sample_mixture_from_pool(pool, rng, n_src=2, snr=None):
    chosen = rng.sample(pool, n_src); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.8, 4.0); onset = rng.uniform(0.0, max(0.0, 4.9 - dur)); snr_j = 0.0 if j == 0 else (snr if snr is not None else rng.choice(SNRS))
        srcs.append((w, lab, onset, dur, snr_j))
    return chosen, srcs

# fixed Stage7-identical test mixtures seed 607
rng = random.Random(607); test_cases = []; test_mix_wavs = []
for n_src, snr, n in [(2, -10, 35), (2, -5, 35), (2, 0, 40), (2, 5, 40), (2, 10, 40), (2, 20, 35), (3, None, 60)]:
    for _ in range(n):
        chosen, srcs = sample_mixture_from_pool(test_esc, rng, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); test_mix_wavs.append(w)
        test_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_test_mix = np.zeros((len(test_cases), NC50), dtype=int)
for i, c in enumerate(test_cases):
    for l in c["labels"]: y_test_mix[i, l] = 1
y_test_clean = np.eye(NC50)[[lab for _, lab, _ in test_esc]]; test_clean_wavs = [w for w, _, _ in test_esc]
# val mixtures seed 608
rngv = random.Random(608); val_cases = []; val_mix_wavs = []
for i in range(300):
    n_src = 2 if i < 240 else 3; snr = SNRS[(i % 6)] if n_src == 2 else None
    chosen, srcs = sample_mixture_from_pool(val_esc, rngv, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); val_mix_wavs.append(w); val_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_val_mix = np.zeros((len(val_cases), NC50), dtype=int)
for i, c in enumerate(val_cases):
    for l in c["labels"]: y_val_mix[i, l] = 1
y_val_clean = np.eye(NC50)[[lab for _, lab, _ in val_esc]]; val_clean_wavs = [w for w, _, _ in val_esc]
# train mixtures seed 909
def sample_train_item(rng):
    k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
    chosen = rng.sample(train_esc, k); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8; onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
        snr = 0.0 if j == 0 else rng.choice(SNRS); srcs.append((w, lab, onset, dur, snr))
    return chosen, make_buffer(srcs)
rngt = random.Random(909); train_mix_wavs = []; train_mix_labels = []; train_mix_sources = []
for _ in range(2000):
    chosen, (w, fl, cl) = sample_train_item(rngt); train_mix_wavs.append(w); train_mix_labels.append(cl); train_mix_sources.append([fn for _, _, fn in chosen])
train_clean_wavs = [w for w, _, _ in train_esc]; train_clean_labels = np.eye(NC50)[[lab for _, lab, _ in train_esc]].astype(np.float32); train_clean_fns = [fn for _, _, fn in train_esc]
train_mix_labels = np.stack(train_mix_labels, 0).astype(np.float32)
log(f"ESC mixtures ready test {len(test_mix_wavs)} val {len(val_mix_wavs)} train {len(train_mix_wavs)}")

# ---------------- load FSD50K subset ----------------
fsd_manifest = list(csv.DictReader((PREPDIR / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
fsd_summary = json.loads((PREPDIR / "fsd50k_summary.json").read_text(encoding="utf-8"))
# official FSD50K ground truth (200 smeared classes) from HF labels/ (vocabulary.csv, dev.csv, eval.csv)
def _hf_text(url):
    r = requests.get(url, timeout=60); r.raise_for_status(); return r.text
vocab_rows = list(csv.reader(io.StringIO(_hf_text("https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/labels/vocabulary.csv"))))
fsd_mids = [r[2] for r in vocab_rows]; fsd_names = [r[1] for r in vocab_rows]; fsd_classes = fsd_names; f2i = {m: i for i, m in enumerate(fsd_mids)}; NC200 = len(fsd_mids)
mid_labels = {}
for split in ("dev", "eval"):
    rr = list(csv.DictReader(io.StringIO(_hf_text(f"https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/labels/{split}.csv"))))
    mid_labels[split] = {r["fname"]: [m for m in r["mids"].split(",") if m] for r in rr}
log(f"FSD official vocabulary {NC200} classes; dev {len(mid_labels['dev'])} eval {len(mid_labels['eval'])}")
fsd_audio_dir = Path("/content/s8_work/audio/fsd50k")
def load_fsd(r):
    p = fsd_audio_dir / r["split"] / f"{r['fname']}.wav"
    try:
        w, sr = sf.read(str(p), dtype="float32")
        if w.ndim > 1: w = w.mean(1)
        if sr != SR: w = resample_poly(w, SR, sr).astype(np.float32)
        if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
        if len(w) > 80000: off = (len(w) - 80000) // 2; w = w[off:off + 80000]
        return w.astype(np.float32), r
    except Exception as e:
        return None, r
fsd_dev_rows = [r for r in fsd_manifest if r["split"] == "dev"]; fsd_eval_rows = [r for r in fsd_manifest if r["split"] == "eval"]
rngf = random.Random(SEED); rngf.shuffle(fsd_dev_rows)
fsd_val_rows = fsd_dev_rows[:400]; fsd_train_rows = fsd_dev_rows[400:]
def load_set(rows):
    ws = []; labs = []; fns = []
    for r in rows:
        w, r2 = load_fsd(r)
        if w is None: continue
        lab = np.zeros(NC200, dtype=np.float32)
        for m in mid_labels[r["split"]].get(r["fname"], []):
            if m in f2i: lab[f2i[m]] = 1.0
        ws.append(w); labs.append(lab); fns.append(r["fname"])
    return ws, np.stack(labs, 0), fns
t0 = time.time(); fsd_train_wavs, fsd_train_labels, fsd_train_fns = load_set(fsd_train_rows); log(f"FSD train loaded {len(fsd_train_wavs)} {time.time()-t0:.1f}s")
t0 = time.time(); fsd_val_wavs, fsd_val_labels, fsd_val_fns = load_set(fsd_val_rows); log(f"FSD val loaded {len(fsd_val_wavs)} {time.time()-t0:.1f}s")
t0 = time.time(); fsd_test_wavs, fsd_test_labels, fsd_test_fns = load_set(fsd_eval_rows); log(f"FSD test loaded {len(fsd_test_wavs)} {time.time()-t0:.1f}s")
# FSD real-recording 2-source mixtures (seed 818) from eval clips (test only)
rngm = random.Random(818); fsd_mix_wavs = []; fsd_mix_labels = []; fsd_mix_idxs = []
n_fsd = len(fsd_test_wavs)
for i in range(400):
    a, b = rngm.sample(range(n_fsd), 2); wa = fsd_test_wavs[a][:rngm.randint(40000, 80000)]; wb = fsd_test_wavs[b][:rngm.randint(40000, 80000)]
    ons = rngm.randint(0, 40000); mix = np.zeros(80000, dtype=np.float32); mix[:len(wa)] += wa * 0.5; e = min(80000, ons + len(wb)); mix[ons:e] += wb[:e - ons] * (0.5 * 10 ** (-rngm.choice([0, 5, 10]) / 20.0))
    fsd_mix_wavs.append(mix.astype(np.float32)); fsd_mix_labels.append(np.maximum(fsd_test_labels[a], fsd_test_labels[b])); fsd_mix_idxs.append((a, b))
fsd_mix_labels = np.stack(fsd_mix_labels, 0)
log(f"FSD data ready classes {NC200} mix {len(fsd_mix_wavs)}")

# ---------------- metrics ----------------
def ap(y_true, y_score):
    order = np.argsort(-y_score); y = y_true[order]; tp = np.cumsum(y); prec = tp / (np.arange(len(y)) + 1.0); npos = int(y.sum())
    return float((prec * y).sum() / npos) if npos > 0 else None
def multilabel_metrics(y, scores, thr=0.5, per_class_thr=None, nc=None):
    nc = nc or y.shape[1]
    if per_class_thr is None: pred = (scores[:, :nc] >= thr).astype(int)
    else: pred = (scores[:, :nc] >= np.array(per_class_thr)[None, :]).astype(int)
    f1s = []; aps = []
    for c in range(nc):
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
def events_from_trace(trace, thr=0.4, min_len=2, smooth=1, hyst_low=None, per_class_thr=None):
    if trace.ndim == 3: return [events_from_trace(trace[i], thr, min_len, smooth, hyst_low, per_class_thr) for i in range(trace.shape[0])]
    T, C = trace.shape; tr = trace
    if smooth and smooth > 1:
        k = np.ones(smooth, dtype=np.float32) / smooth; pad = smooth // 2
        tr = np.stack([np.convolve(np.pad(trace[:, c], (pad, pad), mode="edge"), k, mode="valid")[:T] for c in range(C)], 1)
    ev = {}
    for c in range(C):
        v = tr[:, c]
        if per_class_thr is not None:
            hi = float(per_class_thr[c]); lo = hi * (hyst_low / max(1e-6, thr)) if hyst_low is not None else hi
        else:
            hi = thr; lo = hyst_low if hyst_low is not None else thr
        on_hi = v >= hi; on_lo = v >= lo; segs = []; s = None; active = False
        for i in range(T):
            if not active and on_hi[i]: s = i; active = True
            elif active and not on_lo[i]:
                if i - s >= min_len: segs.append((s, i - 1, float(v[s:i].max())))
                active = False; s = None
        if active and T - s >= min_len: segs.append((s, T - 1, float(v[s:].max())))
        ev[c] = segs
    return ev
def event_metrics_from_events(evs, cases, iou_min=0.1, onset_shift=0.0):
    miss = fa = total_gt = total_pred = 0; errs = []
    sh = onset_shift * FPS_OUT
    for i, c in enumerate(cases):
        ev = evs[i]
        for src, lab in zip(c["srcs"], c["labels"]):
            onset_s, dur_s, snr_j = src; g0 = int(round(onset_s * FPS_OUT)); g1 = min(OUT_FRAMES - 1, int(round((onset_s + dur_s) * FPS_OUT))); total_gt += 1
            pe = ev.get(lab, []); best_iou = 0.0; best = None
            for k, (p0, p1, ps) in enumerate(pe):
                q0 = p0 - sh; inter = max(0, min(g1, p1) - max(g0, q0) + 1); union = max(g1, p1) - min(g0, q0) + 1
                if inter / max(1, union) > best_iou: best_iou = inter / max(1, union); best = k
            if best is not None and best_iou >= iou_min: errs.append(abs((pe[best][0] - sh) - g0) / FPS_OUT)
            else: miss += 1
        for lab, pe in ev.items():
            gs = [(int(round(src[0] * FPS_OUT)), min(OUT_FRAMES - 1, int(round((src[0] + src[1]) * FPS_OUT)))) for src, l in zip(c["srcs"], c["labels"]) if l == lab]
            for (p0, p1, ps) in pe:
                total_pred += 1; ok = False; q0 = p0 - sh
                for (g0, g1) in gs:
                    inter = max(0, min(g1, p1) - max(g0, q0) + 1); union = max(g1, p1) - min(g0, q0) + 1
                    if inter / max(1, union) >= iou_min: ok = True; break
                if not ok: fa += 1
    prec = (total_gt - miss) / max(1, total_pred); rec = (total_gt - miss) / max(1, total_gt); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"total_gt_events": total_gt, "pred_events": total_pred, "hits": max(0, total_gt - miss), "miss_rate": round(miss / max(1, total_gt), 4), "false_alarms": fa, "false_alarms_per_mixture": round(fa / max(1, len(cases)), 4),
            "event_precision": round(prec, 4), "event_recall": round(rec, 4), "event_f1": round(f1, 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}
def ece_score(y, probs, n_bins=10):
    p = probs.reshape(-1); t = y.reshape(-1); bins = np.linspace(0, 1, n_bins + 1); ece = 0.0; n = len(p)
    for b in range(n_bins):
        m = (p >= bins[b]) & (p < bins[b + 1] if b < n_bins - 1 else p <= 1.0)
        if m.sum() == 0: continue
        ece += m.sum() / n * abs(p[m].mean() - t[m].mean())
    return round(float(ece), 4)
def roc_auc(y, s):
    y = np.asarray(y); s = np.asarray(s); pos = s[y == 1]; neg = s[y == 0]
    if len(pos) == 0 or len(neg) == 0: return None
    order = np.argsort(s); ranks = np.empty(len(s)); ranks[order] = np.arange(1, len(s) + 1); return float((ranks[y == 1].sum() - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg)))

# ---------------- teacher embeddings ----------------
def get_embeddings(etype, sets):
    keys = list(sets.keys()); cache = WORK / f"emb_{etype}_{sum(len(sets[k]) for k in keys)}.npz"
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
                inp = af(arrs, sampling_rate=16000, return_tensors="pt"); o = am(inp["input_values"].to(device)); f = o.pooler_output if getattr(o, "pooler_output", None) is not None else o.last_hidden_state.mean(1)
                outs.append(F.normalize(f.float(), dim=-1).cpu().numpy())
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
    t0 = time.time(); out = {}
    for k in keys:
        out[k] = emb(sets[k]); log(f"{etype} emb {k} {out[k].shape} {time.time()-t0:.0f}s")
    np.savez_compressed(cache, **out)
    gc.collect(); torch.cuda.empty_cache(); return out

esc_sets = {"train_clean": train_clean_wavs, "train_mix": train_mix_wavs, "val_clean": val_clean_wavs, "val_mix": val_mix_wavs, "test_clean": test_clean_wavs, "test_mix": test_mix_wavs}
fsd_sets = {"fsd_train": fsd_train_wavs, "fsd_val": fsd_val_wavs, "fsd_test": fsd_test_wavs, "fsd_mix": fsd_mix_wavs}
E_esc = {}; E_fsd = {}
for etype in ["ast", "clap"]:
    try:
        E_esc[etype] = get_embeddings(etype, esc_sets); E_fsd[etype] = get_embeddings(etype, fsd_sets)
    except Exception as e:
        import traceback; log(f"EMB {etype} ERR {e!r} {traceback.format_exc()[-800:]}"); results["models"][f"emb_{etype}_error"] = repr(e); sj("audio_s8.json", results)

class MLPHead(nn.Module):
    def __init__(self, ind, hid=256, out=50):
        super().__init__(); self.net = nn.Sequential(nn.Linear(ind, hid), nn.ReLU(), nn.Dropout(0.2), nn.Linear(hid, out))
    def forward(self, x): return self.net(x)

def train_head_generic(E, train_keys, y_train, pred_keys, n_classes, seed=0, epochs=40):
    torch.manual_seed(seed)
    Xt = torch.tensor(np.concatenate([E[k] for k in train_keys], 0), device=device); Yt = torch.tensor(np.concatenate(y_train, 0), device=device)
    model = MLPHead(E[train_keys[0]].shape[1], 256, n_classes).to(device); opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-3); t0 = time.time()
    for ep in range(epochs):
        perm = torch.randperm(len(Xt)); model.train()
        for i in range(0, len(Xt), 128):
            idx = perm[i:i + 128]; opt.zero_grad(); loss = F.binary_cross_entropy_with_logits(model(Xt[idx]), Yt[idx]); loss.backward(); opt.step()
    model.eval()
    out = {}
    with torch.no_grad():
        for k in pred_keys: out[k] = torch.sigmoid(model(torch.tensor(E[k], device=device))).cpu().numpy()
    return model, out, round(time.time() - t0, 1)

def calibrate_global_thr(yv, sv, n_classes):
    best_th, best_f1 = 0.5, -1
    for th in np.linspace(0.05, 0.95, 37):
        f1 = multilabel_metrics(yv, sv, thr=th, nc=n_classes)["macro_f1"]
        if f1 > best_f1: best_f1, best_th = f1, float(th)
    per_c = []
    for c in range(n_classes):
        bt, bf = best_th, -1
        for th in np.linspace(0.05, 0.95, 37):
            pred = (sv[:, c] >= th).astype(int); tp = int(((pred == 1) & (yv[:, c] == 1)).sum()); fp = int(((pred == 1) & (yv[:, c] == 0)).sum()); fn = int(((pred == 0) & (yv[:, c] == 1)).sum()); f1c = 2 * tp / max(1, 2 * tp + fp + fn)
            if f1c > bf: bf, bt = f1c, float(th)
        per_c.append(float(bt))
    return best_th, best_f1, per_c

# ---- ESC-50 teacher heads (reproduce Stage7 recipe) ----
sc_esc = {}; esc_teacher_res = {}
y_val_clean = np.eye(NC50)[[lab for _, lab, _ in val_esc]].astype(np.float32)
esc_pred_keys = ["train_clean", "val_clean", "val_mix", "test_clean", "test_mix"]
for etype in ["ast", "clap"]:
    if etype not in E_esc: continue
    E = E_esc[etype]
    model, sc, ts = train_head_generic(E, ["train_clean", "train_mix"], [train_clean_labels, train_mix_labels], esc_pred_keys, NC50, seed=0, epochs=40)
    sc_esc[etype] = sc
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([sc["val_mix"], sc["val_clean"]], 0); bt, bf, per_c = calibrate_global_thr(yv, sv, NC50)
    r = {"train_seconds": ts, "n_params": int(sum(p.numel() for p in model.parameters())), "val_global_threshold": round(bt, 4), "val_macro_f1_at_global": round(bf, 4),
         "clean_default": {**multilabel_metrics(y_test_clean, sc["test_clean"], nc=NC50), "top1_clip": round(float(np.mean(sc["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4)},
         "clean_calibrated": {**multilabel_metrics(y_test_clean, sc["test_clean"], thr=bt, per_class_thr=per_c, nc=NC50), "top1_clip": round(float(np.mean(sc["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4)},
         "mix_default": multilabel_metrics(y_test_mix, sc["test_mix"], nc=NC50), "mix_calibrated": multilabel_metrics(y_test_mix, sc["test_mix"], thr=bt, per_class_thr=per_c, nc=NC50), "two_source_by_snr": top1_by_snr(sc["test_mix"], test_cases),
         "per_class_thresholds": [round(float(x), 3) for x in per_c]}
    esc_teacher_res[etype] = r; results["models"][f"esc_teacher_{etype}"] = r
    torch.save({"state_dict": model.state_dict(), "in_dim": E["train_clean"].shape[1], "hid": 256, "out": NC50, "dataset": "ESC-50 50", "n_params": r["n_params"]}, OUT / f"s8_audio_{etype}_head_esc.pt")
    log(f"ESC teacher {etype} clean top1 {r['clean_default']['top1_clip']} mix default {r['mix_default']['macro_f1']} valthr {r['mix_calibrated']['macro_f1']}")
    sj("audio_s8.json", results)
if len(sc_esc) == 2:
    ens = {k: 0.5 * (sc_esc["ast"][k] + sc_esc["clap"][k]) for k in sc_esc["ast"]}
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([ens["val_mix"], ens["val_clean"]], 0); bt, bf, per_c = calibrate_global_thr(yv, sv, NC50)
    r = {"val_global_threshold": round(bt, 4), "val_macro_f1": round(bf, 4), "clean_default": {**multilabel_metrics(y_test_clean, ens["test_clean"], nc=NC50), "top1_clip": round(float(np.mean(ens["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4)},
         "mix_default": multilabel_metrics(y_test_mix, ens["test_mix"], nc=NC50), "mix_at_val_thr": multilabel_metrics(y_test_mix, ens["test_mix"], thr=bt, nc=NC50), "mix_perclass_val_thr": multilabel_metrics(y_test_mix, ens["test_mix"], thr=bt, per_class_thr=per_c, nc=NC50),
         "two_source_by_snr": top1_by_snr(ens["test_mix"], test_cases), "per_class_thresholds": [round(float(x), 3) for x in per_c]}
    results["models"]["esc_teacher_ensemble"] = r; sc_esc["ens"] = ens
    log("ESC ensemble " + json.dumps({"clean": r["clean_default"], "mix_default": r["mix_default"], "mix_at_val_thr": r["mix_at_val_thr"], "mix_perclass": r["mix_perclass_val_thr"]})[:400]); sj("audio_s8.json", results)

# ---- FSD50K teacher heads (200 classes) ----
sc_fsd = {}; fsd_teacher_res = {}
fsd_pred_keys = ["fsd_train", "fsd_val", "fsd_test", "fsd_mix"]
for etype in ["ast", "clap"]:
    if etype not in E_fsd: continue
    E = E_fsd[etype]
    model, sc, ts = train_head_generic(E, ["fsd_train"], [fsd_train_labels], fsd_pred_keys, NC200, seed=1, epochs=40)
    sc2 = dict(sc); sc2["train_clean"] = sc["fsd_train"]; sc2["train_mix"] = sc["fsd_train"][:0]; sc2["val_clean"] = sc["fsd_val"]; sc2["val_mix"] = sc["fsd_val"][:0]; sc2["test_clean"] = sc["fsd_test"]; sc2["test_mix"] = sc["fsd_test"][:0]
    sc_fsd[etype] = sc2
    bt, bf, per_c = calibrate_global_thr(fsd_val_labels, sc["fsd_val"], NC200)
    r = {"train_seconds": ts, "n_params": int(sum(p.numel() for p in model.parameters())), "val_global_threshold": round(bt, 4), "val_macro_f1": round(bf, 4),
         "test_default": multilabel_metrics(fsd_test_labels, sc["fsd_test"], nc=NC200), "test_val_thr": multilabel_metrics(fsd_test_labels, sc["fsd_test"], thr=bt, nc=NC200), "test_perclass_val_thr": multilabel_metrics(fsd_test_labels, sc["fsd_test"], thr=bt, per_class_thr=per_c, nc=NC200),
         "test_mix_default": multilabel_metrics(fsd_mix_labels, sc["fsd_mix"], nc=NC200), "test_mix_val_thr": multilabel_metrics(fsd_mix_labels, sc["fsd_mix"], thr=bt, nc=NC200)}
    fsd_teacher_res[etype] = r; results["models"][f"fsd_teacher_{etype}"] = r
    torch.save({"state_dict": model.state_dict(), "in_dim": E["fsd_train"].shape[1], "hid": 256, "out": NC200, "dataset": "FSD50K 200", "n_params": r["n_params"]}, OUT / f"s8_audio_{etype}_head_fsd.pt")
    log(f"FSD teacher {etype} test default {r['test_default']} valthr {r['test_val_thr']}")
    sj("audio_s8.json", results)
if len(sc_fsd) == 2:
    ens = {k: 0.5 * (sc_fsd["ast"][k] + sc_fsd["clap"][k]) for k in ["fsd_train", "fsd_val", "fsd_test", "fsd_mix"]}
    ens2 = dict(ens); ens2["train_clean"] = ens["fsd_train"]; ens2["train_mix"] = ens["fsd_train"][:0]; ens2["val_clean"] = ens["fsd_val"]; ens2["val_mix"] = ens["fsd_val"][:0]; ens2["test_clean"] = ens["fsd_test"]; ens2["test_mix"] = ens["fsd_test"][:0]
    sc_fsd["ens"] = ens2
    bt, bf, per_c = calibrate_global_thr(fsd_val_labels, ens["fsd_val"], NC200)
    r = {"val_global_threshold": round(bt, 4), "val_macro_f1": round(bf, 4), "test_default": multilabel_metrics(fsd_test_labels, ens["fsd_test"], nc=NC200), "test_val_thr": multilabel_metrics(fsd_test_labels, ens["fsd_test"], thr=bt, nc=NC200), "test_perclass_val_thr": multilabel_metrics(fsd_test_labels, ens["fsd_test"], thr=bt, per_class_thr=per_c, nc=NC200),
         "test_mix_default": multilabel_metrics(fsd_mix_labels, ens["fsd_mix"], nc=NC200), "test_mix_val_thr": multilabel_metrics(fsd_mix_labels, ens["fsd_mix"], thr=bt, nc=NC200)}
    results["models"]["fsd_teacher_ensemble"] = r; log("FSD ensemble " + json.dumps(r)[:400]); sj("audio_s8.json", results)

# ---------------- student multi-task Conformer-lite with frame distillation ----------------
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
    def __init__(self, n_classes=250, d=128, n_heads=4, layers=2, ffn=256, drop=0.1):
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

# teacher soft targets per ESC source clip + per FSD clip
esc_soft = {}
if "ens" in sc_esc:
    for j, fn in enumerate(train_clean_fns): esc_soft[fn] = sc_esc["ens"]["train_clean"][j]
    esc_soft_test = {fn: sc_esc["ens"]["test_clean"][j] for j, fn in enumerate([f for _, _, f in test_esc])}
else:
    esc_soft = {}
fsd_soft_train = sc_fsd["ens"]["fsd_train"] if "ens" in sc_fsd else None
fsd_soft_test = sc_fsd["ens"]["fsd_test"] if "ens" in sc_fsd else None

def sample_train_mtl(rng, esc_train_items, fsd_pool):
    if rng.random() < 0.7:  # ESC mixture with frame-level teacher soft labels
        k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
        chosen = rng.sample(esc_train_items, k); srcs = []; soft = np.zeros((OUT_FRAMES, NC50), dtype=np.float32)
        for j, (w, lab, fn) in enumerate(chosen):
            dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8; onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
            snr = 0.0 if j == 0 else rng.choice(SNRS); srcs.append((w, lab, onset, dur, snr))
            tp = esc_soft.get(fn)
            if tp is not None:
                f0 = min(OUT_FRAMES - 1, int(round(onset * FPS_OUT))); f1 = min(OUT_FRAMES - 1, int(round((onset + dur) * FPS_OUT))); soft[f0:f1 + 1] = np.maximum(soft[f0:f1 + 1], tp[None, :])
        w, fl, cl = make_buffer(srcs)
        # 250-dim targets: ESC part hard + soft, FSD part zero
        hard = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); hard[:, :50] = fl
        softf = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); softf[:, :50] = soft
        active = (fl.sum(1) > 0).astype(np.float32)
        return w, hard, softf, active, "esc"
    else:
        j = rng.randrange(len(fsd_pool)); w = fsd_pool[j][0]; i0 = fsd_pool[j][1]
        lab = fsd_train_labels[i0]
        hard = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); hard[:, 50:] = lab[None, :]
        softf = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32)
        if fsd_soft_train is not None: softf[:, 50:] = fsd_soft_train[i0][None, :]
        active = np.ones(OUT_FRAMES, dtype=np.float32)
        return w, hard, softf, active, "fsd"

STEPS = int(os.environ.get("S8_AUDIO_STEPS", "6000")); BATCH = 16
torch.manual_seed(SEED); rng_s = random.Random(SEED)
model = ConformerLite(50 + NC200).to(device); nparams = int(sum(p.numel() for p in model.parameters())); log(f"MTL Conformer params {nparams}")
opt = torch.optim.AdamW(model.parameters(), lr=2.0e-3, weight_decay=1e-4); sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=STEPS)
fsd_pool = [(fsd_train_wavs[i], i) for i in range(len(fsd_train_wavs))]

@torch.no_grad()
def predict_batch(wl, bs=16, head_slice=slice(0, 50)):
    model.eval(); outs = []
    for i in range(0, len(wl), bs):
        w = torch.tensor(np.stack(wl[i:i + bs])); logits = model(to_feat(w)); outs.append(torch.sigmoid(logits[..., head_slice]).cpu().numpy())
    return np.concatenate(outs, 0)

t0 = time.time(); curve = []; eval_curve = []; best_val = {"mix_macro_f1": -1}; ckpt = OUT / "s8_audio_student_mtl.pt"; ckpt_last = OUT / "s8_audio_student_mtl_last.pt"
model.train()
for step in range(STEPS):
    items = [sample_train_mtl(rng_s, train_esc, fsd_pool) for _ in range(BATCH)]
    w = torch.tensor(np.stack([x[0] for x in items])); x = to_feat(w)
    if rng_s.random() < 0.7: x = spec_augment(x, rng_s)
    if rng_s.random() < 0.3:
        noise = torch.randn_like(w) * (w.pow(2).mean().sqrt() * (10 ** (-rng_s.uniform(12, 25) / 20.0))); x = to_feat((w + noise).clamp(-1, 1))
    hard = torch.tensor(np.stack([x_[1] for x_ in items])).to(device); soft = torch.tensor(np.stack([x_[2] for x_ in items])).to(device); act = torch.tensor(np.stack([x_[3] for x_ in items])).to(device)
    is_esc = torch.tensor([1.0 if x_[4] == "esc" else 0.0 for x_ in items], device=device); is_fsd = 1.0 - is_esc
    logits = model(x)
    # per-branch losses (avoid 30% FSD all-zero ESC targets diluting ESC head learning)
    l_esc = F.binary_cross_entropy_with_logits(logits[..., :50], hard[..., :50], pos_weight=torch.tensor(2.0, device=device), reduction="none").mean(-1)
    loss_esc_h = (l_esc * is_esc[:, None]).sum() / (is_esc.sum() * OUT_FRAMES).clamp(min=1.0)
    soft_mask = (soft.sum(-1) > 0).float() * act * is_esc[:, None]
    l_s = F.binary_cross_entropy_with_logits(logits[..., :50], soft[..., :50], reduction="none").mean(-1)
    loss_s = (l_s * soft_mask).sum() / soft_mask.sum().clamp(min=1.0)
    l_fh = F.binary_cross_entropy_with_logits(logits[..., 50:], hard[..., 50:], pos_weight=torch.tensor(2.0, device=device), reduction="none").mean(-1)
    loss_fsd_h = (l_fh * is_fsd[:, None]).sum() / (is_fsd.sum() * OUT_FRAMES).clamp(min=1.0)
    l_fs = F.binary_cross_entropy_with_logits(logits[..., 50:], soft[..., 50:], reduction="none").mean(-1)
    loss_fsd_s = (l_fs * is_fsd[:, None]).sum() / (is_fsd.sum() * OUT_FRAMES).clamp(min=1.0)
    loss = loss_esc_h + 0.7 * loss_s + 0.6 * loss_fsd_h + 0.4 * loss_fsd_s
    opt.zero_grad(); loss.backward(); opt.step(); sched.step(); curve.append(float(loss.item()))
    if step % 400 == 0: log(f"student step {step} loss {np.mean(curve[-100:]):.4f} elapsed {time.time()-t0:.0f}s")
    if (step + 1) % 1300 == 0 or step == STEPS - 1:
        model.eval()
        pm = predict_batch(val_mix_wavs, 16, slice(0, 50)); pc = predict_batch(val_clean_wavs, 16, slice(0, 50))
        vmix = multilabel_metrics(y_val_mix, pm.max(axis=1), nc=NC50); vclean = multilabel_metrics(y_val_clean, pc.max(axis=1), nc=NC50); vev = event_metrics_from_events(events_from_trace(pm, 0.4, 2), val_cases)
        rec = {"step": step + 1, "loss": round(float(np.mean(curve[-100:])), 4), "val_mix_macro_f1": vmix["macro_f1"], "val_mix_mAP": vmix["mAP"], "val_clean_macro_f1": vclean["macro_f1"], "val_event_f1": vev["event_f1"], "elapsed_s": round(time.time() - t0, 1)}
        eval_curve.append(rec); log("STUDENT EVAL " + json.dumps(rec))
        torch.save({"state_dict": model.state_dict(), "step": step + 1, "n_classes": 50 + NC200, "esc_classes": classes, "fsd_classes": fsd_classes, "n_params": nparams}, ckpt_last)
        if vmix["macro_f1"] > best_val["mix_macro_f1"]:
            best_val = {"mix_macro_f1": vmix["macro_f1"], "clean_macro_f1": vclean["macro_f1"], "step": step + 1}; torch.save({"state_dict": model.state_dict(), "step": step + 1, "n_classes": 50 + NC200, "esc_classes": classes, "fsd_classes": fsd_classes, "n_params": nparams, "val": best_val}, ckpt)
        model.train()
train_seconds = time.time() - t0; log(f"student trained {train_seconds:.1f}s best_val {best_val}")
ck = torch.load(ckpt, map_location="cpu", weights_only=False); model.load_state_dict(ck["state_dict"]); model.eval()

# ---- evaluate student ----
ptc = predict_batch(test_clean_wavs, 16, slice(0, 50)); ptm = predict_batch(test_mix_wavs, 16, slice(0, 50)); pvm = predict_batch(val_mix_wavs, 16, slice(0, 50)); pvc = predict_batch(val_clean_wavs, 16, slice(0, 50))
pfsd_val = predict_batch(fsd_val_wavs, 16, slice(50, 50 + NC200)); pfsd_test = predict_batch(fsd_test_wavs, 16, slice(50, 50 + NC200)); pfsd_mix = predict_batch(fsd_mix_wavs, 16, slice(50, 50 + NC200))
fused_pool = []
student_res = {"n_params": nparams, "train_steps": STEPS, "train_seconds": round(train_seconds, 1), "best_val": best_val, "eval_curve": eval_curve,
               "esc": {"clean_default": {**multilabel_metrics(y_test_clean, ptc.max(axis=1), nc=NC50), "top1_clip": round(float(np.mean(ptc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4)},
                       "mix_default": multilabel_metrics(y_test_mix, ptm.max(axis=1), nc=NC50), "two_source_by_snr": top1_by_snr(ptm.max(axis=1), test_cases), "events_default": event_metrics_from_events(events_from_trace(ptm, 0.4, 2), test_cases)},
               "fsd": {"test_default": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), nc=NC200), "mix_default": multilabel_metrics(fsd_mix_labels, pfsd_mix.max(axis=1), nc=NC200)}}
# latency (T4)
with torch.no_grad():
    torch.cuda.synchronize(); t1 = time.time()
    for i in range(20): _ = model(to_feat(torch.tensor(np.stack([test_clean_wavs[i]]))))
    torch.cuda.synchronize(); student_res["single_latency_ms"] = round(1000 * (time.time() - t1) / 20, 3)
    torch.cuda.synchronize(); t1 = time.time(); _ = predict_batch(test_clean_wavs, 16, slice(0, 50)); torch.cuda.synchronize(); student_res["batch16_per_clip_ms"] = round(1000 * (time.time() - t1) / len(test_clean_wavs), 3)
    student_res["rtf"] = round((time.time() - t1) / (len(test_clean_wavs) * 5.0), 5); student_res["peak_allocated_mb"] = round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1)
# calibration of clip-level probabilities: global threshold + per-class thresholds on val + ECE with per-class temperature scaling
clip_val = pvm.max(axis=1); y_val_for_cal = y_val_mix
bt, bf, per_c = calibrate_global_thr(y_val_for_cal, clip_val, NC50)
student_res["esc"]["mix_global_val_thr"] = round(bt, 4); student_res["esc"]["mix_calibrated_clip_global"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=bt, nc=NC50)
student_res["esc"]["mix_calibrated_clip_perclass"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=bt, per_class_thr=per_c, nc=NC50)
student_res["esc"]["clean_calibrated_clip_perclass"] = multilabel_metrics(y_test_clean, ptc.max(axis=1), thr=bt, per_class_thr=per_c, nc=NC50)
# temperature scaling per class (Platt) on val clean+mix frame/clean scores for ECE
student_res["calibration"] = {}
try:
    from scipy.optimize import minimize_scalar
    # clip-level ECE on test high-confidence max probs: probability that max class is correct (top1 accuracy) vs max prob
    correct = (ptc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_esc])).astype(np.float32); conf_raw = ptc.max(axis=1).max(1)
    ece_raw = ece_score(correct, conf_raw)
    # fit temperature on val clean top1 conf
    val_correct = (pvc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in val_esc])).astype(np.float32); val_conf = pvc.max(axis=1).max(1)
    def nll(T):
        p = np.clip(val_conf ** (1.0 / np.exp(T)), 1e-6, 1 - 1e-6); return -np.mean(val_correct * np.log(p) + (1 - val_correct) * np.log(1 - p))
    rT = minimize_scalar(nll, bounds=(-2, 2), method="bounded"); Topt = float(np.exp(rT.x)); conf_cal = np.clip(conf_raw ** (1.0 / Topt), 0, 1)
    student_res["calibration"]["top1_confidence"] = {"ece_raw": ece_raw, "ece_temperature_scaled": ece_score(correct, conf_cal), "temperature": round(Topt, 4), "n": int(len(correct))}
    # class-wise temperature scaling on val_mix clip probabilities for macro ECE
    def temp_class(probs_val, y_val, probs_test, y_test):
        out = np.zeros_like(probs_test); Ts = []
        for c in range(NC50):
            def nllc(T):
                p = np.clip(1.0 / (1.0 + np.exp(-(np.log(np.clip(probs_val[:, c], 1e-6, 1 - 1e-6) / (1 - np.clip(probs_val[:, c], 1e-6, 1 - 1e-6))) / np.exp(T)))), 1e-6, 1 - 1e-6)
                return -np.mean(y_val[:, c] * np.log(p) + (1 - y_val[:, c]) * np.log(1 - p))
            rr = minimize_scalar(nllc, bounds=(-2, 2), method="bounded"); T = float(np.exp(rr.x)); Ts.append(round(T, 3))
            pv = np.clip(probs_test[:, c], 1e-6, 1 - 1e-6); logit = np.log(pv / (1 - pv)); out[:, c] = 1.0 / (1.0 + np.exp(-logit / T))
        return out, Ts
    pmv = pvm.max(axis=1); pmt = ptm.max(axis=1)
    # split val in half: fit temps on first 150, report ECE on second 150? use val for fit and test for report with caution
    cal_probs, Ts = temp_class(pmv, y_val_mix, pmt, y_test_mix)
    student_res["calibration"]["class_temperature_scaling"] = {"ece_raw_test_mix_clip_probs": ece_score(y_test_mix, pmt), "ece_scaled_test_mix_clip_probs": ece_score(y_test_mix, cal_probs), "temperature_range": [min(Ts), max(Ts)], "macro_f1_after_scaling_default": multilabel_metrics(y_test_mix, cal_probs, nc=NC50)}
except Exception as e:
    import traceback; log("calibration err " + repr(e)[:200]); student_res["calibration"] = {"error": repr(e)}

# event decode calibration on val mixtures (grid incl. per-class thresholds + onset shift)
grid = []
for use_pc in [False, True]:
    for smooth in [1, 3, 5]:
        for hyst_low in [None, 0.2]:
            for thr in [0.25, 0.4, 0.55]:
                for shift in [0.0, 0.12]:
                    pct = per_c if use_pc else None
                    ev = event_metrics_from_events(events_from_trace(pvm, thr, 2, smooth, hyst_low, per_class_thr=pct), val_cases, onset_shift=shift)
                    grid.append({"use_perclass": use_pc, "smooth": smooth, "hyst_low": hyst_low, "thr": thr, "onset_shift_s": shift, "val_event_precision": ev["event_precision"], "val_event_recall": ev["event_recall"], "val_event_f1": ev["event_f1"], "val_onset_mae_s": ev["onset_mae_s"]})
feas = [g for g in grid if g["val_event_precision"] >= 0.70]; best_cfg = max(feas, key=lambda g: g["val_event_f1"]) if feas else max(grid, key=lambda g: g["val_event_f1"])
student_res["val_decode_grid_top10"] = sorted(grid, key=lambda g: -g["val_event_f1"])[:10]; student_res["selected_decode_on_val"] = best_cfg
pct = per_c if best_cfg["use_perclass"] else None
evs = events_from_trace(ptm, best_cfg["thr"], 2, best_cfg["smooth"], best_cfg["hyst_low"], per_class_thr=pct); student_res["esc"]["events_calibrated"] = event_metrics_from_events(evs, test_cases, onset_shift=best_cfg["onset_shift_s"])
pr_curve = []
for thr in np.linspace(0.05, 0.95, 19):
    ev = event_metrics_from_events(events_from_trace(ptm, float(thr), 2), test_cases); pr_curve.append({"thr": round(float(thr), 3), "event_precision": ev["event_precision"], "event_recall": ev["event_recall"], "event_f1": ev["event_f1"], "pred_events": ev["pred_events"], "onset_mae_s": ev["onset_mae_s"]})
student_res["esc"]["event_pr_curve"] = pr_curve
# FSD per-class thresholds + mixture evaluation
fsdv_bt, fsdv_bf, fsdv_pc = calibrate_global_thr(fsd_val_labels, pfsd_val.max(axis=1), NC200)
student_res["fsd"].update({"val_global_threshold": round(fsdv_bt, 4), "test_val_thr": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), thr=fsdv_bt, nc=NC200), "test_perclass_val_thr": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), thr=fsdv_bt, per_class_thr=fsdv_pc, nc=NC200),
                            "mix_val_thr": multilabel_metrics(fsd_mix_labels, pfsd_mix.max(axis=1), thr=fsdv_bt, nc=NC200), "mix_default": multilabel_metrics(fsd_mix_labels, pfsd_mix.max(axis=1), nc=NC200), "per_class_thresholds": [round(float(x), 3) for x in fsdv_pc]})
# per-class report for speech/laughter etc.
per_class_report = {}
name2i = {n: i for i, n in enumerate(fsd_names)}
for cname in ["Laughter", "Giggle", "Chuckle_and_chortle", "Sigh", "Gasp", "Crying_and_sobbing", "Screaming", "Whispering", "Speech", "Male_speech_and_man_speaking", "Female_speech_and_woman_speaking", "Child_speech_and_kid_speaking", "Shout", "Breathing", "Cough", "Sneeze"]:
    if cname in name2i:
        c = name2i[cname]; pred = (pfsd_test.max(axis=1)[:, c] >= fsdv_bt).astype(int); y = fsd_test_labels[:, c].astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
        per_class_report[cname] = {"n_pos": int(y.sum()), "precision": round(tp / max(1, tp + fp), 4), "recall": round(tp / max(1, tp + fn), 4), "f1": round(2 * tp / max(1, 2 * tp + fp + fn), 4)}
student_res["fsd"]["cue_class_report"] = per_class_report
# unknown-sound holdout AUROC: known ESC test clean vs unknown FSD eval clips, both scored with the ESC 50-class head
pfsd_esc = predict_batch(fsd_test_wavs, 16, slice(0, 50))
known_conf = ptc.max(axis=1).max(1); unk_conf = pfsd_esc.max(axis=1).max(1)
# entropy
def ent(p): p = np.clip(p, 1e-6, 1); return -(p * np.log(p)).sum(1)
student_res["unknown_holdout"] = {"known_source": "ESC-50 folds4-5 clean (800 real clips)", "unknown_source": "FSD50K eval subset real clips (2300; scored with ESC 50-class head; may contain overlapping acoustic classes)",
                                  "auroc_max_confidence": round(roc_auc(np.r_[np.ones(len(known_conf)), np.zeros(len(unk_conf))], np.r_[known_conf, unk_conf]), 4),
                                  "auroc_neg_entropy": round(roc_auc(np.r_[np.ones(len(known_conf)), np.zeros(len(unk_conf))], np.r_[-ent(ptc.max(axis=1)), -ent(pfsd_esc.max(axis=1))]), 4),
                                  "known_conf_mean": round(float(known_conf.mean()), 4), "unknown_conf_mean": round(float(unk_conf.mean()), 4)}
results["models"]["student_mtl_conformer"] = student_res; sj("audio_s8.json", results)
log(f"STUDENT ESC calibrated events {json.dumps(student_res['esc']['events_calibrated'])}")
log(f"STUDENT ESC clean top1 {student_res['esc']['clean_default']['top1_clip']} mix default {student_res['esc']['mix_default']['macro_f1']} perclass {student_res['esc']['mix_calibrated_clip_perclass']}")
log(f"STUDENT FSD test default {student_res['fsd']['test_default']} perclass {student_res['fsd']['test_perclass_val_thr']} mix {student_res['fsd']['mix_default']}")

# ---- save fixture / teacher probs for later fusion ----
try:
    fix_idx = [0, 1, 2, 3]
    with torch.no_grad():
        mel = torch.stack([to_feat(torch.tensor(np.stack([test_clean_wavs[i]])))[0].cpu() for i in fix_idx])  # [4,1,64,501]
    np.savez_compressed(OUT / "audio_fixture.npz", mel=mel.numpy().astype(np.float16), esc_expected=ptc[fix_idx].astype(np.float32), fsd_expected=predict_batch([fsd_test_wavs[i] for i in range(4)], 4, slice(50, 50 + NC200)).astype(np.float32), esc_classes=np.array(classes), fsd_classes=np.array(fsd_classes))
except Exception as e: log("fixture err " + repr(e)[:200])
# save teacher/student test probs compact for fusion/ablation
np.savez_compressed(OUT / "audio_probs_summary.npz", esc_student_test_mix=ptm.max(axis=1).astype(np.float32), esc_teacher_ens_test_mix=(sc_esc["ens"]["test_mix"].astype(np.float32) if "ens" in sc_esc else np.zeros((0, NC50), np.float32)),
                    y_test_mix=y_test_mix.astype(np.int8), esc_teacher_ens_test_clean=(sc_esc["ens"]["test_clean"].astype(np.float32) if "ens" in sc_esc else np.zeros((0, NC50), np.float32)), y_test_clean=y_test_clean.astype(np.int8),
                    fsd_student_test=pfsd_test.max(axis=1).astype(np.float32), fsd_teacher_ens_test=(sc_fsd["ens"]["fsd_test"].astype(np.float32) if "ens" in sc_fsd else np.zeros((0, NC200), np.float32)), y_fsd_test=fsd_test_labels.astype(np.int8))
# save compact eval mels for Android conversion (task accuracy after quantization: 120 ESC test mixtures + 200 FSD eval clips)
try:
    import numpy as _np
    mix_idx = sorted(random.Random(808).sample(range(len(test_mix_wavs)), 90))
    with torch.no_grad():
        esc_mels = torch.stack([to_feat(torch.tensor(_np.stack([test_mix_wavs[i]])))[0].cpu() for i in mix_idx]).numpy().astype(np.float16)
        fsd_idx = sorted(random.Random(809).sample(range(len(fsd_test_wavs)), 160))
        fsd_mels = torch.stack([to_feat(torch.tensor(_np.stack([fsd_test_wavs[i]])))[0].cpu() for i in fsd_idx]).numpy().astype(np.float16)
    srcs_arr = []
    for i in mix_idx:
        arr = [[float(o), float(dd), float(l)] for (o, dd, snr), l in zip(test_cases[i]["srcs"], test_cases[i]["labels"])]
        while len(arr) < 4: arr.append([0.0, 0.0, -1.0])
        srcs_arr.append(arr[:4])
    ev = {"esc_mels": esc_mels, "esc_mix_idx": _np.array(mix_idx), "esc_y_clip": y_test_mix[mix_idx].astype(np.int8), "esc_srcs": _np.array(srcs_arr, dtype=_np.float32), "esc_frame_probs": ptm[mix_idx].astype(np.float16),
          "fsd_mels": fsd_mels, "fsd_idx": _np.array(fsd_idx), "fsd_y": fsd_test_labels[fsd_idx].astype(np.int8),
          "esc_expected_clip": ptm.max(axis=1)[mix_idx].astype(_np.float32), "fsd_expected_clip": pfsd_test.max(axis=1)[fsd_idx].astype(_np.float32),
          "esc_classes": _np.array(classes), "fsd_classes": _np.array(fsd_classes)}
    _np.savez_compressed(OUT / "audio_eval_data.npz", **ev); log("saved audio_eval_data.npz " + str((OUT / "audio_eval_data.npz").stat().st_size))
except Exception as e:
    import traceback; log("audio_eval_data err " + repr(e)[:200] + traceback.format_exc()[-500:])
# save model config
torch.save({"state_dict": model.state_dict(), "n_classes": 50 + NC200, "esc_classes": classes, "fsd_classes": fsd_classes, "n_params": nparams, "feature": {"sr": SR, "n_fft": 512, "hop": HOP, "n_mels": N_MELS, "f_min": 40, "f_max": 8000}}, OUT / "s8_audio_student_mtl.pt")
results["data_counts"] = {"esc_real_clips": 2000, "esc_train_mix": 2000, "esc_val_mix": 300, "esc_test_mix": 285, "fsd_real_clips_downloaded": len(fsd_manifest), "fsd_train": len(fsd_train_wavs), "fsd_val": len(fsd_val_wavs), "fsd_test": len(fsd_test_wavs), "fsd_test_mix": len(fsd_mix_wavs), "fsd_license_summary": fsd_summary.get("license_counts_full")}
results["elapsed_s"] = round(time.time() - t_start, 1); sj("audio_s8.json", results)
log("AUDIO PHASE DONE " + str(results["elapsed_s"]))
print("FINAL_AUDIO=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))})[:1200])
