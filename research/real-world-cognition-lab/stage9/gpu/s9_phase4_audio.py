"""Stage-9 Phase 4/2(audio): teacher comparison (AST, CLAP) and improved multi-task Conformer student on ESC-50/FSD50K.
Reuses Stage-8 dataset protocol (ESC-50 folds 1-2 train, fold3 val, folds4-5 test; seed-607 test mixtures 285; FSD50K CC0/CC-BY subset).
Stage-9 changes: teacher embedding refresh, improved student recipe (mixup, FSD background mixing, noise/gain aug, longer training),
per-class threshold + hysteresis decode, calibration, energy/prototype unknown detection. Outputs -> /content/s9_outputs/phase4/."""
import csv, gc, io, json, math, os, random, sys, time, zipfile
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
sys.path.insert(0, "/content/s9_code")
import s9_common as C
import soundfile as sf, librosa, torchaudio, requests
from scipy.signal import resample_poly
OUT4 = C.OUT / "phase4"; OUT4.mkdir(parents=True, exist_ok=True)
WORKA = C.WORK / "audio"; WORK4 = C.WORK / "audio_s9"; WORK4.mkdir(parents=True, exist_ok=True)
device = "cuda" if torch.cuda.is_available() else "cpu"
SEED = 909; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
SR = 16000; OUT_FRAMES = 125; FPS_OUT = OUT_FRAMES / 5.0; N_MELS = 64; HOP = 160; SNRS = [-10, -5, 0, 5, 10, 20]
T0 = time.time()
C.log(f"device {device} torch {torch.__version__}")

# ---------------- data: ESC-50 ----------------
esc_dir = WORKA / "ESC-50-master"
assert (esc_dir / "meta" / "esc50.csv").exists(), "ESC-50 not found"
rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
classes = sorted({r["category"] for r in rows}); c2i = {c: i for i, c in enumerate(classes)}; NC50 = len(classes)
wavs = {}
for r in rows:
    w, sr = sf.read(str(esc_dir / "audio" / r["filename"]), dtype="float32")
    if w.ndim > 1: w = w.mean(1)
    if sr != 16000: w = librosa.resample(w, orig_sr=sr, target_sr=16000)
    if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
    wavs[r["filename"]] = w[:80000].astype(np.float32)
train_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) in (1, 2)]
val_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) == 3]
test_esc = [(wavs[r["filename"]], c2i[r["category"]], r["filename"]) for r in rows if int(r["fold"]) >= 4]
C.log(f"ESC loaded train {len(train_esc)} val {len(val_esc)} test {len(test_esc)}")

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

rng = random.Random(607); test_cases = []; test_mix_wavs = []
for n_src, snr, n in [(2, -10, 35), (2, -5, 35), (2, 0, 40), (2, 5, 40), (2, 10, 40), (2, 20, 35), (3, None, 60)]:
    for _ in range(n):
        chosen, srcs = sample_mixture_from_pool(test_esc, rng, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); test_mix_wavs.append(w)
        test_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_test_mix = np.zeros((len(test_cases), NC50), dtype=int)
for i, c in enumerate(test_cases):
    for l in c["labels"]: y_test_mix[i, l] = 1
test_clean_wavs = [w for w, _, _ in test_esc]; y_test_clean = np.eye(NC50)[[lab for _, lab, _ in test_esc]].astype(np.float32)
rngv = random.Random(608); val_cases = []; val_mix_wavs = []
for i in range(300):
    n_src = 2 if i < 240 else 3; snr = SNRS[(i % 6)] if n_src == 2 else None
    chosen, srcs = sample_mixture_from_pool(val_esc, rngv, n_src=n_src, snr=snr); w, fl, cl = make_buffer(srcs); val_mix_wavs.append(w); val_cases.append({"n_src": n_src, "snr": snr, "labels": [int(l) for _, l, _ in chosen], "srcs": [(float(s[2]), float(s[3]), float(s[4])) for s in srcs]})
y_val_mix = np.zeros((len(val_cases), NC50), dtype=int)
for i, c in enumerate(val_cases):
    for l in c["labels"]: y_val_mix[i, l] = 1
val_clean_wavs = [w for w, _, _ in val_esc]; y_val_clean = np.eye(NC50)[[lab for _, lab, _ in val_esc]].astype(np.float32)

def sample_train_item(rng):
    k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
    chosen = rng.sample(train_esc, k); srcs = []
    for j, (w, lab, fn) in enumerate(chosen):
        dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8; onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
        snr = 0.0 if j == 0 else rng.choice(SNRS); srcs.append((w, lab, onset, dur, snr))
    return chosen, make_buffer(srcs)
rngt = random.Random(909); train_mix_wavs = []; train_mix_labels = []
for _ in range(2000):
    chosen, (w, fl, cl) = sample_train_item(rngt); train_mix_wavs.append(w); train_mix_labels.append(cl)
train_mix_labels = np.stack(train_mix_labels, 0).astype(np.float32)
train_clean_wavs = [w for w, _, _ in train_esc]; train_clean_labels = np.eye(NC50)[[lab for _, lab, _ in train_esc]].astype(np.float32); train_clean_fns = [fn for _, _, fn in train_esc]
C.log(f"ESC mixtures train {len(train_mix_wavs)} val {len(val_mix_wavs)} test {len(test_mix_wavs)}")

# ---------------- data: FSD50K ----------------
manifest = list(csv.DictReader((C.INPUTS / "fsd50k_selected_manifest.csv").open(encoding="utf-8")))
def _hf_text(url):
    r = requests.get(url, timeout=60); r.raise_for_status(); return r.text
vocab_rows = list(csv.reader(io.StringIO(_hf_text("https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/labels/vocabulary.csv"))))
fsd_mids = [r[2] for r in vocab_rows]; fsd_names = [r[1] for r in vocab_rows]; f2i = {m: i for i, m in enumerate(fsd_mids)}; NC200 = len(fsd_mids)
mid_labels = {}
for split in ("dev", "eval"):
    rr = list(csv.DictReader(io.StringIO(_hf_text(f"https://huggingface.co/datasets/Fhrozen/FSD50k/resolve/main/labels/{split}.csv"))))
    mid_labels[split] = {r["fname"]: [m for m in r["mids"].split(",") if m] for r in rr}
fsd_audio_dir = WORKA / "fsd50k"
def load_fsd(r):
    p = fsd_audio_dir / r["split"] / f"{r['fname']}.wav"
    try:
        w, sr = sf.read(str(p), dtype="float32")
        if w.ndim > 1: w = w.mean(1)
        if sr != SR: w = resample_poly(w, SR, sr).astype(np.float32)
        if len(w) < 80000: w = np.pad(w, (0, 80000 - len(w)))
        if len(w) > 80000: off = (len(w) - 80000) // 2; w = w[off:off + 80000]
        return w.astype(np.float32)
    except Exception:
        return None
fsd_dev_rows = [r for r in manifest if r["split"] == "dev"]; fsd_eval_rows = [r for r in manifest if r["split"] == "eval"]
rngf = random.Random(808); rngf.shuffle(fsd_dev_rows)
fsd_val_rows = fsd_dev_rows[:400]; fsd_train_rows = fsd_dev_rows[400:]
def load_fsd_set(rows):
    ws = []; labs = []; fns = []
    for r in rows:
        w = load_fsd(r)
        if w is None: continue
        lab = np.zeros(NC200, dtype=np.float32)
        for m in mid_labels[r["split"]].get(r["fname"], []):
            if m in f2i: lab[f2i[m]] = 1.0
        ws.append(w); labs.append(lab); fns.append(r["fname"])
    return ws, np.stack(labs, 0), fns
t0 = time.time(); fsd_train_wavs, fsd_train_labels, fsd_train_fns = load_fsd_set(fsd_train_rows); C.log(f"FSD train {len(fsd_train_wavs)} {time.time()-t0:.0f}s")
t0 = time.time(); fsd_val_wavs, fsd_val_labels, fsd_val_fns = load_fsd_set(fsd_val_rows); C.log(f"FSD val {len(fsd_val_wavs)} {time.time()-t0:.0f}s")
t0 = time.time(); fsd_test_wavs, fsd_test_labels, fsd_test_fns = load_fsd_set(fsd_eval_rows); C.log(f"FSD test {len(fsd_test_wavs)} {time.time()-t0:.0f}s")
rngm = random.Random(818); fsd_mix_wavs = []; fsd_mix_labels = []
n_fsd = len(fsd_test_wavs)
for i in range(400):
    a, b = rngm.sample(range(n_fsd), 2); wa = fsd_test_wavs[a][:rngm.randint(40000, 80000)]; wb = fsd_test_wavs[b][:rngm.randint(40000, 80000)]
    ons = rngm.randint(0, 40000); mix = np.zeros(80000, dtype=np.float32); mix[:len(wa)] += wa * 0.5; e = min(80000, ons + len(wb)); mix[ons:e] += wb[:e - ons] * (0.5 * 10 ** (-rngm.choice([0, 5, 10]) / 20.0))
    fsd_mix_wavs.append(mix.astype(np.float32)); fsd_mix_labels.append(np.maximum(fsd_test_labels[a], fsd_test_labels[b]))
fsd_mix_labels = np.stack(fsd_mix_labels, 0)
C.log("FSD ready")

# ---------------- metrics ----------------
def ap(y_true, y_score):
    order = np.argsort(-y_score); y = y_true[order]; tp = np.cumsum(y); prec = tp / (np.arange(len(y)) + 1.0); npos = int(y.sum())
    return float((prec * y).sum() / npos) if npos > 0 else None
def multilabel_metrics(y, scores, thr=0.5, per_class_thr=None, nc=None):
    nc = nc or y.shape[1]
    pred = ((scores[:, :nc] >= thr) if per_class_thr is None else (scores[:, :nc] >= np.array(per_class_thr)[None, :])).astype(int)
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
        out[str(snr)] = {"n": len(idx), "target_top1": round(float(np.mean([int(scores[i].argmax() == cases[i]["labels"][0]) for i in idx])), 4)}
    return out
def events_from_trace(trace, thr=0.4, min_len=2, smooth=1, hyst_low=None, per_class_thr=None):
    if trace.ndim == 3: return [events_from_trace(trace[i], thr, min_len, smooth, hyst_low, per_class_thr) for i in range(trace.shape[0])]
    T, Cc = trace.shape; tr = trace
    if smooth and smooth > 1:
        k = np.ones(smooth, dtype=np.float32) / smooth; pad = smooth // 2
        tr = np.stack([np.convolve(np.pad(trace[:, c], (pad, pad), mode="edge"), k, mode="valid")[:T] for c in range(Cc)], 1)
    ev = {}
    for c in range(Cc):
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
    miss = fa = total_gt = total_pred = 0; errs = []; sh = onset_shift * FPS_OUT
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
            "false_alarms_per_min": round(fa / max(1, len(cases)) * 12.0, 3), "event_precision": round(prec, 4), "event_recall": round(rec, 4), "event_f1": round(f1, 4), "onset_mae_s": round(float(np.mean(errs)), 3) if errs else None}
def ece_score(y, probs, n_bins=10):
    p = probs.reshape(-1); t = y.reshape(-1); bins = np.linspace(0, 1, n_bins + 1); ece = 0.0
    for b in range(n_bins):
        m = (p >= bins[b]) & (p < bins[b + 1] if b < n_bins - 1 else p <= 1.0)
        if m.sum() == 0: continue
        ece += m.sum() / len(p) * abs(p[m].mean() - t[m].mean())
    return round(float(ece), 4)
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

# ---------------- teacher embeddings ----------------
def get_embeddings(etype, sets):
    cache = WORK4 / f"emb_{etype}_{sum(len(sets[k]) for k in sets)}.npz"
    if cache.exists():
        z = np.load(cache); C.log(f"cache {cache.name}"); return {k: z[k] for k in z.files}
    am = None; cm = None
    if etype == "ast":
        from transformers import ASTFeatureExtractor, ASTModel
        af = ASTFeatureExtractor.from_pretrained("MIT/ast-finetuned-audioset-10-10-0.4593"); am = ASTModel.from_pretrained("MIT/ast-finetuned-audioset-10-10-0.4593").to(device).eval()
        @torch.no_grad()
        def emb(wlist, batch=24):
            outs = []
            for i in range(0, len(wlist), batch):
                arrs = [np.pad(w, (0, max(0, 102400 - len(w))))[:102400] for w in wlist[i:i + batch]]
                inp = af(arrs, sampling_rate=16000, return_tensors="pt"); o = am(inp["input_values"].to(device))
                f = o.pooler_output if getattr(o, "pooler_output", None) is not None else o.last_hidden_state.mean(1)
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
                o = cm.get_audio_features(**inp); f = o.pooler_output if getattr(o, "pooler_output", None) is not None else o.last_hidden_state.mean(1); f = F.normalize(f.float(), dim=-1)
                outs.append(f.cpu().numpy())
            return np.concatenate(outs, 0)
    t0 = time.time(); out = {}
    for k in sets: out[k] = emb(sets[k]); C.log(f"{etype} emb {k} {out[k].shape} {time.time()-t0:.0f}s")
    np.savez_compressed(cache, **out)
    del am, cm; gc.collect(); torch.cuda.empty_cache(); return out

esc_sets = {"train_clean": train_clean_wavs, "train_mix": train_mix_wavs, "val_clean": val_clean_wavs, "val_mix": val_mix_wavs, "test_clean": test_clean_wavs, "test_mix": test_mix_wavs}
fsd_sets = {"fsd_train": fsd_train_wavs, "fsd_val": fsd_val_wavs, "fsd_test": fsd_test_wavs, "fsd_mix": fsd_mix_wavs}
E_esc = {}; E_fsd = {}
for etype in ["ast", "clap"]:
    try:
        E_esc[etype] = get_embeddings(etype, esc_sets); E_fsd[etype] = get_embeddings(etype, fsd_sets)
    except Exception as e:
        import traceback; C.log(f"EMB {etype} ERR {e!r} {traceback.format_exc()[-600:]}")

class MLPHead(nn.Module):
    def __init__(self, ind, hid=256, out=50):
        super().__init__(); self.net = nn.Sequential(nn.Linear(ind, hid), nn.ReLU(), nn.Dropout(0.2), nn.Linear(hid, out))
    def forward(self, x): return self.net(x)
def train_head_generic(E, train_keys, y_train, pred_keys, n_classes, seed=0, epochs=40):
    torch.manual_seed(seed); Xt = torch.tensor(np.concatenate([E[k] for k in train_keys], 0), device=device); Yt = torch.tensor(np.concatenate(y_train, 0), device=device)
    model = MLPHead(E[train_keys[0]].shape[1], 256, n_classes).to(device); opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-3)
    for ep in range(epochs):
        perm = torch.randperm(len(Xt)); model.train()
        for i in range(0, len(Xt), 256):
            idx = perm[i:i + 256]; opt.zero_grad(); loss = F.binary_cross_entropy_with_logits(model(Xt[idx]), Yt[idx]); loss.backward(); opt.step()
    model.eval(); out = {}
    with torch.no_grad():
        for k in pred_keys: out[k] = torch.sigmoid(model(torch.tensor(E[k], device=device))).cpu().numpy()
    return model, out

teacher_summary = {"schema": "engawa-stage9-audio-teachers-v1", "datasets": {"esc_train": len(train_clean_wavs), "esc_mix_train": len(train_mix_wavs), "esc_val": len(val_clean_wavs), "esc_test_clean": len(test_clean_wavs), "esc_test_mix": len(test_mix_wavs), "fsd_train": len(fsd_train_wavs), "fsd_val": len(fsd_val_wavs), "fsd_test": len(fsd_test_wavs)}, "teachers": {}}
sc_esc = {}; sc_fsd = {}
esc_pred_keys = ["train_clean", "train_mix", "val_clean", "val_mix", "test_clean", "test_mix"]
fsd_pred_keys = ["fsd_train", "fsd_val", "fsd_test", "fsd_mix"]
for etype in ["ast", "clap"]:
    if etype not in E_esc: continue
    model_e, sc_e = train_head_generic(E_esc[etype], ["train_clean", "train_mix"], [train_clean_labels, train_mix_labels], esc_pred_keys, NC50, seed=0); sc_esc[etype] = sc_e
    model_f, sc_f = train_head_generic(E_fsd[etype], ["fsd_train"], [fsd_train_labels], fsd_pred_keys, NC200, seed=1); sc_fsd[etype] = sc_f
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([sc_e["val_mix"], sc_e["val_clean"]], 0); bt, bf, per_c = calibrate_global_thr(yv, sv, NC50)
    et = {"esc": {"clean_top1": round(float(np.mean(sc_e["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4), "clean_macro_f1": multilabel_metrics(y_test_clean, sc_e["test_clean"], nc=NC50), "mix_default": multilabel_metrics(y_test_mix, sc_e["test_mix"], nc=NC50), "mix_val_thr": multilabel_metrics(y_test_mix, sc_e["test_mix"], thr=bt, nc=NC50), "val_thr": round(bt, 4)},
          "fsd": {"test_default": multilabel_metrics(fsd_test_labels, sc_f["fsd_test"], nc=NC200), "test_val_thr": multilabel_metrics(fsd_test_labels, sc_f["fsd_test"], thr=calibrate_global_thr(fsd_val_labels, sc_f["fsd_val"], NC200)[0], nc=NC200)},
          "n_params_head": int(sum(p.numel() for p in model_e.parameters())) + int(sum(p.numel() for p in model_f.parameters()))}
    teacher_summary["teachers"][etype] = et; C.log(f"teacher {etype}: {json.dumps(et)[:320]}")
    del model_e, model_f; torch.cuda.empty_cache()
if len(sc_esc) == 2:
    ens_e = {k: 0.5 * (sc_esc["ast"][k] + sc_esc["clap"][k]) for k in esc_pred_keys}; ens_f = {k: 0.5 * (sc_fsd["ast"][k] + sc_fsd["clap"][k]) for k in fsd_pred_keys}
    sc_esc["ens"] = ens_e; sc_fsd["ens"] = ens_f
    yv = np.concatenate([y_val_mix, y_val_clean], 0); sv = np.concatenate([ens_e["val_mix"], ens_e["val_clean"]], 0); bt, bf, per_c = calibrate_global_thr(yv, sv, NC50)
    fbt, fbf, fpc = calibrate_global_thr(fsd_val_labels, ens_f["fsd_val"], NC200)
    teacher_summary["teachers"]["ensemble"] = {"esc": {"clean_top1": round(float(np.mean(ens_e["test_clean"].argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4), "mix_default": multilabel_metrics(y_test_mix, ens_e["test_mix"], nc=NC50), "mix_val_thr": multilabel_metrics(y_test_mix, ens_e["test_mix"], thr=bt, nc=NC50), "val_thr": round(bt, 4)},
                                                "fsd": {"test_default": multilabel_metrics(fsd_test_labels, ens_f["fsd_test"], nc=NC200), "test_val_thr": multilabel_metrics(fsd_test_labels, ens_f["fsd_test"], thr=fbt, nc=NC200)}}
    C.log("teacher ensemble: " + json.dumps(teacher_summary["teachers"]["ensemble"])[:350])

# ---------------- Conformer-lite (same architecture as Stage 8) + improved training ----------------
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
    def forward(self, x, return_feat=False):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
        x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
            x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        h = self.norm(x); lg = self.head(h)
        return (lg, h) if return_feat else lg

esc_soft = {} if "ens" in sc_esc else None
if esc_soft is not None:
    for j, fn in enumerate(train_clean_fns): esc_soft[fn] = sc_esc["ens"]["train_clean"][j]
fsd_soft_train = sc_fsd["ens"]["fsd_train"] if "ens" in sc_fsd else None
def sample_train_mtl(rng, esc_train_items, fsd_pool):
    if rng.random() < 0.7:
        k = 1 if rng.random() < 0.25 else (2 if rng.random() < 0.7 else 3)
        chosen = rng.sample(esc_train_items, k); srcs = []; soft = np.zeros((OUT_FRAMES, NC50), dtype=np.float32)
        for j, (w, lab, fn) in enumerate(chosen):
            dur = rng.uniform(1.5, 4.0) if k > 1 else 4.8; onset = rng.uniform(0, max(0.0, 4.9 - dur)) if k > 1 else rng.uniform(0, 0.1)
            snr = 0.0 if j == 0 else rng.choice(SNRS); srcs.append((w, lab, onset, dur, snr))
            tp = esc_soft.get(fn) if esc_soft else None
            if tp is not None:
                f0 = min(OUT_FRAMES - 1, int(round(onset * FPS_OUT))); f1 = min(OUT_FRAMES - 1, int(round((onset + dur) * FPS_OUT))); soft[f0:f1 + 1] = np.maximum(soft[f0:f1 + 1], tp[None, :])
        w, fl, cl = make_buffer(srcs)
        # Stage-9 FSD background mixing (p=0.35): add a real FSD recording at -10..-18 dB relative to mix RMS
        if rng.random() < BG_P and len(fsd_train_wavs) > 0:
            bw = fsd_train_wavs[rng.randrange(len(fsd_train_wavs))]
            g = 10 ** (-rng.uniform(10, 18) / 20.0) * (np.sqrt(np.mean(w ** 2)) / (np.sqrt(np.mean(bw ** 2)) + 1e-6) + 1e-6)
            off = rng.randint(0, 20000); w = w.copy(); e = min(80000, off + len(bw)); w[off:e] += bw[:e - off] * g
        hard = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); hard[:, :50] = fl
        softf = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); softf[:, :50] = soft
        active = (fl.sum(1) > 0).astype(np.float32)
        return w, hard, softf, active, "esc"
    else:
        j = rng.randrange(len(fsd_pool)); w = fsd_pool[j][0].copy(); i0 = fsd_pool[j][1]; lab = fsd_train_labels[i0]
        # random gain + slight background noise for FSD
        w *= rng.uniform(0.6, 1.2)
        if rng.random() < 0.3: w = w + np.random.randn(len(w)).astype(np.float32) * float(np.sqrt(np.mean(w ** 2)) + 1e-6) * 0.01
        hard = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32); hard[:, 50:] = lab[None, :]
        softf = np.zeros((OUT_FRAMES, 50 + NC200), dtype=np.float32)
        if fsd_soft_train is not None: softf[:, 50:] = fsd_soft_train[i0][None, :]
        active = np.ones(OUT_FRAMES, dtype=np.float32)
        return w, hard, softf, active, "fsd"

STEPS = int(os.environ.get("S9_AUDIO_STEPS", "8000")); BATCH = 16; MIXUP_P = float(os.environ.get("S9_AUDIO_MIXUP", "0.3")); BG_P = float(os.environ.get("S9_AUDIO_BG", "0.35")); TAG = os.environ.get("S9_AUDIO_TAG", "improved")
C.seed_all(SEED); rng_s = random.Random(SEED)
model = ConformerLite(50 + NC200).to(device); nparams = int(sum(p.numel() for p in model.parameters())); C.log(f"student params {nparams}")
opt = torch.optim.AdamW(model.parameters(), lr=2.0e-3, weight_decay=1e-4); sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=STEPS)
fsd_pool = [(fsd_train_wavs[i], i) for i in range(len(fsd_train_wavs))]

@torch.no_grad()
def predict_batch(wl, bs=32, head_slice=slice(0, 50), return_feat=False):
    model.eval(); outs = []; feats = []
    for i in range(0, len(wl), bs):
        w = torch.tensor(np.stack(wl[i:i + bs]))
        if return_feat:
            lg, h = model(to_feat(w), return_feat=True); outs.append(torch.sigmoid(lg[..., head_slice]).cpu().numpy()); feats.append(h.mean(1).cpu().numpy())
        else: lg = model(to_feat(w)); outs.append(torch.sigmoid(lg[..., head_slice]).cpu().numpy())
    return (np.concatenate(outs, 0), np.concatenate(feats, 0)) if return_feat else np.concatenate(outs, 0)

def eval_val():
    pm = predict_batch(val_mix_wavs, 32, slice(0, 50)); pc = predict_batch(val_clean_wavs, 32, slice(0, 50))
    vm = multilabel_metrics(y_val_mix, pm.max(axis=1), nc=NC50); vc = multilabel_metrics(y_val_clean, pc.max(axis=1), nc=NC50); vev = event_metrics_from_events(events_from_trace(pm, 0.4, 2), val_cases)
    return {"val_mix_macro_f1": vm["macro_f1"], "val_mix_mAP": vm["mAP"], "val_clean_macro_f1": vc["macro_f1"], "val_event_f1": vev["event_f1"], "val_event_precision": vev["event_precision"], "val_event_recall": vev["event_recall"]}

t0 = time.time(); curve = []; eval_curve = []; best_val = {"val_mix_macro_f1": -1}; ckpt = OUT4 / f"s9_audio_student_{TAG}.pt"; ckpt_last = OUT4 / f"s9_audio_student_{TAG}_last.pt"
model.train()
for step in range(STEPS):
    items = [sample_train_mtl(rng_s, train_esc, fsd_pool) for _ in range(BATCH)]
    w = torch.tensor(np.stack([x[0] for x in items]))
    if rng_s.random() < 0.7: x = spec_augment(to_feat(w), rng_s)
    else: x = to_feat(w)
    if rng_s.random() < 0.3:
        noise = torch.randn_like(w) * (w.pow(2).mean().sqrt() * (10 ** (-rng_s.uniform(12, 25) / 20.0))); x = to_feat((w + noise).clamp(-1, 1))
    hard_all = torch.tensor(np.stack([x_[1] for x_ in items]), device=device); soft_all = torch.tensor(np.stack([x_[2] for x_ in items]), device=device); act_all = torch.tensor(np.stack([x_[3] for x_ in items]), device=device)
    esc_f = torch.tensor([1.0 if x_[4] == "esc" else 0.0 for x_ in items], device=device); fsd_f = 1.0 - esc_f
    if MIXUP_P > 0 and rng_s.random() < MIXUP_P:
        lam = float(np.random.beta(0.4, 0.4)); perm = torch.randperm(BATCH, device=device)
        x = lam * x + (1 - lam) * x[perm]
        hard_all = lam * hard_all + (1 - lam) * hard_all[perm]; soft_all = lam * soft_all + (1 - lam) * soft_all[perm]
        act_all = torch.maximum(act_all, act_all[perm]); esc_f = lam * esc_f + (1 - lam) * esc_f[perm]; fsd_f = lam * fsd_f + (1 - lam) * fsd_f[perm]
    logits = model(x)
    l_esc = F.binary_cross_entropy_with_logits(logits[..., :50], hard_all[..., :50], pos_weight=torch.tensor(2.0, device=device), reduction="none").mean(-1)
    loss_esc_h = (l_esc * esc_f[:, None]).sum() / (esc_f.sum() * OUT_FRAMES).clamp(min=1.0)
    soft_mask = (soft_all.sum(-1) > 0).float() * act_all * esc_f[:, None]
    l_s = F.binary_cross_entropy_with_logits(logits[..., :50], soft_all[..., :50], reduction="none").mean(-1)
    loss_s = (l_s * soft_mask).sum() / soft_mask.sum().clamp(min=1.0)
    l_fh = F.binary_cross_entropy_with_logits(logits[..., 50:], hard_all[..., 50:], pos_weight=torch.tensor(2.0, device=device), reduction="none").mean(-1)
    loss_fsd_h = (l_fh * fsd_f[:, None]).sum() / (fsd_f.sum() * OUT_FRAMES).clamp(min=1.0)
    l_fs = F.binary_cross_entropy_with_logits(logits[..., 50:], soft_all[..., 50:], reduction="none").mean(-1)
    loss_fsd_s = (l_fs * fsd_f[:, None]).sum() / (fsd_f.sum() * OUT_FRAMES).clamp(min=1.0)
    loss = loss_esc_h + 0.7 * loss_s + 0.6 * loss_fsd_h + 0.4 * loss_fsd_s
    opt.zero_grad(); loss.backward(); opt.step(); sched.step(); curve.append(float(loss.item()))
    if step % 400 == 0: C.log(f"student[{TAG}] step {step} loss {np.mean(curve[-100:]):.4f} elapsed {time.time()-t0:.0f}s")
    if (step + 1) % 1600 == 0 or step == STEPS - 1:
        ev = eval_val(); rec = {"step": step + 1, "loss": round(float(np.mean(curve[-100:])), 4), **ev, "elapsed_s": round(time.time() - t0, 1)}; eval_curve.append(rec); C.log("EVAL " + json.dumps(rec))
        torch.save({"state_dict": model.state_dict(), "step": step + 1, "n_classes": 50 + NC200, "esc_classes": classes, "fsd_classes": fsd_names, "n_params": nparams}, ckpt_last)
        if ev["val_mix_macro_f1"] > best_val["val_mix_macro_f1"]:
            best_val = dict(ev); best_val["step"] = step + 1; torch.save({"state_dict": model.state_dict(), "step": step + 1, "n_classes": 50 + NC200, "esc_classes": classes, "fsd_classes": fsd_names, "n_params": nparams, "val": best_val, "recipe": {"mixup_p": MIXUP_P, "fsd_background_p": 0.35, "steps": STEPS}}, ckpt)
        model.train()
train_seconds = time.time() - t0; C.log(f"student[{TAG}] trained {train_seconds:.1f}s best_val {best_val}")
ck = torch.load(ckpt, map_location="cpu", weights_only=False); model.load_state_dict(ck["state_dict"]); model.eval()

# ---------------- evaluate Stage-9 student ----------------
ptc = predict_batch(test_clean_wavs, 32, slice(0, 50)); ptm = predict_batch(test_mix_wavs, 32, slice(0, 50)); pvm = predict_batch(val_mix_wavs, 32, slice(0, 50)); pvc = predict_batch(val_clean_wavs, 32, slice(0, 50))
pfsd_val = predict_batch(fsd_val_wavs, 32, slice(50, 250)); pfsd_test = predict_batch(fsd_test_wavs, 32, slice(50, 250)); pfsd_mix = predict_batch(fsd_mix_wavs, 32, slice(50, 250))
student_res = {"tag": TAG, "n_params": nparams, "train_steps": STEPS, "train_seconds": round(train_seconds, 1), "best_val": best_val, "eval_curve": eval_curve,
               "recipe": {"mixup_p": MIXUP_P, "fsd_background_p": BG_P, "spec_augment": True, "teacher_distill": "ast+clap_ensemble_frame_soft" if esc_soft is not None else "none", "steps": STEPS},
               "esc": {"clean_default": {**multilabel_metrics(y_test_clean, ptc.max(axis=1), nc=NC50), "top1_clip": round(float(np.mean(ptc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4)},
                       "mix_default": multilabel_metrics(y_test_mix, ptm.max(axis=1), nc=NC50), "two_source_by_snr": top1_by_snr(ptm.max(axis=1), test_cases),
                       "events_default": event_metrics_from_events(events_from_trace(ptm, 0.4, 2), test_cases)},
               "fsd": {"test_default": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), nc=NC200), "mix_default": multilabel_metrics(fsd_mix_labels, pfsd_mix.max(axis=1), nc=NC200)}}
# latency
with torch.no_grad():
    torch.cuda.synchronize(); t1 = time.time()
    for i in range(20): _ = model(to_feat(torch.tensor(np.stack([test_clean_wavs[i]]))))
    torch.cuda.synchronize(); student_res["single_latency_ms"] = round(1000 * (time.time() - t1) / 20, 3)
    torch.cuda.synchronize(); t1 = time.time(); _ = predict_batch(test_clean_wavs, 32, slice(0, 50)); torch.cuda.synchronize(); student_res["batch_per_clip_ms"] = round(1000 * (time.time() - t1) / len(test_clean_wavs), 3)
    student_res["peak_allocated_mb"] = round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1)
# calibration
bt, bf, per_c = calibrate_global_thr(y_val_mix, pvm.max(axis=1), NC50)
student_res["esc"]["mix_global_val_thr"] = round(bt, 4); student_res["esc"]["mix_calibrated_clip_global"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=bt, nc=NC50)
student_res["esc"]["mix_calibrated_clip_perclass"] = multilabel_metrics(y_test_mix, ptm.max(axis=1), thr=bt, per_class_thr=per_c, nc=NC50)
student_res["esc"]["clean_calibrated_clip_perclass"] = multilabel_metrics(y_test_clean, ptc.max(axis=1), thr=bt, per_class_thr=per_c, nc=NC50)
try:
    from scipy.optimize import minimize_scalar
    correct = (ptc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in test_esc])).astype(np.float32); conf_raw = ptc.max(axis=1).max(1); ece_raw = ece_score(correct, conf_raw)
    val_correct = (pvc.max(axis=1).argmax(1) == np.array([lab for _, lab, _ in val_esc])).astype(np.float32); val_conf = pvc.max(axis=1).max(1)
    def nll(T):
        p = np.clip(val_conf ** (1.0 / np.exp(T)), 1e-6, 1 - 1e-6); return -np.mean(val_correct * np.log(p) + (1 - val_correct) * np.log(1 - p))
    rT = minimize_scalar(nll, bounds=(-2, 2), method="bounded"); Topt = float(np.exp(rT.x)); conf_cal = np.clip(conf_raw ** (1.0 / Topt), 0, 1)
    student_res["calibration"] = {"top1_confidence": {"ece_raw": ece_raw, "ece_temperature_scaled": ece_score(correct, conf_cal), "temperature": round(Topt, 4), "n": int(len(correct))}}
    def temp_class(probs_val, y_val, probs_test):
        out = np.zeros_like(probs_test); Ts = []
        for c in range(NC50):
            pv = np.clip(probs_val[:, c], 1e-6, 1 - 1e-6); lv = np.log(pv / (1 - pv))
            def nllc(T):
                p = 1.0 / (1.0 + np.exp(-lv / np.exp(T))); p = np.clip(p, 1e-6, 1 - 1e-6); return -np.mean(y_val[:, c] * np.log(p) + (1 - y_val[:, c]) * np.log(1 - p))
            rr = minimize_scalar(nllc, bounds=(-2, 2), method="bounded"); T = float(np.exp(rr.x)); Ts.append(round(T, 3))
            pv2 = np.clip(probs_test[:, c], 1e-6, 1 - 1e-6); out[:, c] = 1.0 / (1.0 + np.exp(-np.log(pv2 / (1 - pv2)) / T))
        return out, Ts
    _, Ts = temp_class(pvm.max(axis=1), y_val_mix, ptm.max(axis=1)); cal_probs = None
    # per-class sigmoid temp on max-pooled clip probs (note: max-pooled probabilities are not calibrated logits; collect raw per-frame max logits is complex -> apply temperature directly on prob logit as Stage 8 did)
    pmv = np.clip(pvm.max(axis=1), 1e-6, 1 - 1e-6); pmt = np.clip(ptm.max(axis=1), 1e-6, 1 - 1e-6); cal = np.zeros_like(pmt)
    for c in range(NC50):
        T = Ts[c]; cal[:, c] = 1.0 / (1.0 + np.exp(-np.log(pmt[:, c] / (1 - pmt[:, c])) / T))
    student_res["calibration"]["class_temperature_scaling"] = {"ece_raw_test_mix_clip_probs": ece_score(y_test_mix, pmt), "ece_scaled_test_mix_clip_probs": ece_score(y_test_mix, cal), "temperature_range": [min(Ts), max(Ts)]}
except Exception as e:
    student_res["calibration"] = {"error": repr(e)}
# decode grid on val
grid = []
for use_pc in [False, True]:
    for smooth in [1, 3, 5]:
        for hyst_low in [None, 0.2]:
            for thr in [0.25, 0.4, 0.55]:
                for shift in [0.0, 0.12]:
                    ev = event_metrics_from_events(events_from_trace(pvm, thr, 2, smooth, hyst_low, per_class_thr=(per_c if use_pc else None)), val_cases, onset_shift=shift)
                    grid.append({"use_perclass": use_pc, "smooth": smooth, "hyst_low": hyst_low, "thr": thr, "onset_shift_s": shift, "val_event_precision": ev["event_precision"], "val_event_recall": ev["event_recall"], "val_event_f1": ev["event_f1"], "val_onset_mae_s": ev["onset_mae_s"], "val_fa_per_min": ev["false_alarms_per_min"]})
feas = [g for g in grid if g["val_event_precision"] >= 0.70]; best_cfg = max(feas, key=lambda g: g["val_event_f1"]) if feas else max(grid, key=lambda g: g["val_event_f1"])
student_res["selected_decode_on_val"] = best_cfg; pct = per_c if best_cfg["use_perclass"] else None
student_res["esc"]["events_calibrated"] = event_metrics_from_events(events_from_trace(ptm, best_cfg["thr"], 2, best_cfg["smooth"], best_cfg["hyst_low"], per_class_thr=pct), test_cases, onset_shift=best_cfg["onset_shift_s"])
fsdv_bt, fsdv_bf, fsdv_pc = calibrate_global_thr(fsd_val_labels, pfsd_val.max(axis=1), NC200)
student_res["fsd"].update({"val_global_threshold": round(fsdv_bt, 4), "test_val_thr": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), thr=fsdv_bt, nc=NC200), "test_perclass_val_thr": multilabel_metrics(fsd_test_labels, pfsd_test.max(axis=1), thr=fsdv_bt, per_class_thr=fsdv_pc, nc=NC200), "mix_val_thr": multilabel_metrics(fsd_mix_labels, pfsd_mix.max(axis=1), thr=fsdv_bt, nc=NC200)})
# cue class report
per_class_report = {}; name2i = {n: i for i, n in enumerate(fsd_names)}
for cname in ["Laughter", "Giggle", "Chuckle_and_chortle", "Sigh", "Gasp", "Crying_and_sobbing", "Screaming", "Whispering", "Speech", "Male_speech_and_male_speaking", "Female_speech_and_woman_speaking", "Child_speech_and_kid_speaking", "Shout", "Breathing", "Cough", "Sneeze"]:
    if cname in name2i:
        c = name2i[cname]; pred = (pfsd_test.max(axis=1)[:, c] >= fsdv_bt).astype(int); y = fsd_test_labels[:, c].astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
        per_class_report[cname] = {"n_pos": int(y.sum()), "precision": round(tp / max(1, tp + fp), 4), "recall": round(tp / max(1, tp + fn), 4), "f1": round(2 * tp / max(1, 2 * tp + fp + fn), 4)}
student_res["fsd"]["cue_class_report"] = per_class_report
# unknown detection: known ESC clean vs unknown FSD eval scored with ESC head (confidence, neg entropy, penultimate feature prototype similarity)
pfsd_esc, f_fsd = predict_batch(fsd_test_wavs, 32, slice(0, 50), return_feat=True); ptc_f, f_esc = predict_batch(test_clean_wavs, 32, slice(0, 50), return_feat=True)
def ent(p): p = np.clip(p, 1e-6, 1); return -(p * np.log(p)).sum(1)
known_conf = ptc.max(axis=1).max(1); unk_conf = pfsd_esc.max(axis=1).max(1)
# energy: max logit unavailable here; use margin & cosine prototype
proto = {}
_, f_val = predict_batch(val_clean_wavs, 32, slice(0, 50), return_feat=True)
for c in range(NC50):
    idx = [i for i, (_, lab, _) in enumerate(val_esc) if lab == c]
    P = f_val[idx]; proto[c] = P.mean(0) / (np.linalg.norm(P.mean(0)) + 1e-6)
Pm = np.stack([proto[c] for c in range(NC50)])
sim_known = (F.normalize(torch.tensor(f_esc), dim=-1).numpy() @ Pm.T).max(1); sim_unk = (F.normalize(torch.tensor(f_fsd), dim=-1).numpy() @ Pm.T).max(1)
student_res["unknown_holdout"] = {"known_source": "ESC-50 folds4-5 clean (800)", "unknown_source": "FSD50K eval subset real clips (2300, scored with ESC 50-class head)", "auroc_max_confidence": round(C.auroc(np.r_[np.ones(len(known_conf)), np.zeros(len(unk_conf))], np.r_[known_conf, unk_conf]), 4), "auroc_neg_entropy": round(C.auroc(np.r_[np.ones(len(known_conf)), np.zeros(len(unk_conf))], np.r_[-ent(ptc.max(axis=1)), -ent(pfsd_esc.max(axis=1))]), 4), "auroc_proto_cosine": round(C.auroc(np.r_[np.ones(len(known_conf)), np.zeros(len(unk_conf))], np.r_[sim_known, sim_unk]), 4)}
# baseline Stage-8 checkpoint evaluated on identical functions
base_res = None
try:
    ck8 = torch.load(C.INPUTS / "weights_baseline_s8" / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False)
    m8 = ConformerLite(250).to(device); m8.load_state_dict(ck8["state_dict"]); m8.eval(); model_s9 = model; model = m8
    btc = predict_batch(test_clean_wavs, 32, slice(0, 50)); btm = predict_batch(test_mix_wavs, 32, slice(0, 50)); bvm = predict_batch(val_mix_wavs, 32, slice(0, 50)); bvc = predict_batch(val_clean_wavs, 32, slice(0, 50))
    bf_val = predict_batch(fsd_val_wavs, 32, slice(50, 250)); bf_test = predict_batch(fsd_test_wavs, 32, slice(50, 250)); bf_mix = predict_batch(fsd_mix_wavs, 32, slice(50, 250))
    bt8, _, pc8 = calibrate_global_thr(np.concatenate([y_val_mix, y_val_clean], 0), np.concatenate([bvm.max(1), bvc.max(1)], 0), NC50)
    fbt8, _, fpc8 = calibrate_global_thr(fsd_val_labels, bf_val.max(1), NC200)
    base_res = {"esc": {"clean_top1": round(float(np.mean(btc.max(1).argmax(1) == np.array([lab for _, lab, _ in test_esc]))), 4), "mix_default": multilabel_metrics(y_test_mix, btm.max(1), nc=NC50), "mix_global_val_thr": round(bt8, 4), "mix_calibrated_clip_global": multilabel_metrics(y_test_mix, btm.max(1), thr=bt8, nc=NC50), "events": event_metrics_from_events(events_from_trace(btm, best_cfg["thr"], 2, best_cfg["smooth"], best_cfg["hyst_low"], per_class_thr=None), test_cases, onset_shift=best_cfg["onset_shift_s"])}, "fsd": {"test_default": multilabel_metrics(fsd_test_labels, bf_test.max(1), nc=NC200), "test_val_thr": multilabel_metrics(fsd_test_labels, bf_test.max(1), thr=fbt8, nc=NC200), "mix_val_thr": multilabel_metrics(fsd_mix_labels, bf_mix.max(1), thr=fbt8, nc=NC200)}}
    model = model_s9
except Exception as e:
    base_res = {"error": repr(e)}

out = {"schema": "engawa-stage9-audio-v1", "dataset_note": "ESC-50 CC BY-NC 4.0 research only; FSD50K CC0/CC-BY-3.0 subset; artificial mixtures over real recordings; controlled synthetic labels (not human annotations of continuous streams).", "teachers": teacher_summary, "student_stage9": student_res, "student_stage8_recomputed": base_res, "elapsed_s": round(time.time() - T0, 1)}
C.sj(OUT4 / "audio_s9.json", out)
C.log("STUDENT_S9 " + json.dumps({"esc_mix_default": student_res["esc"]["mix_default"], "esc_events": student_res["esc"]["events_calibrated"], "fsd_test_default": student_res["fsd"]["test_default"], "fsd_test_val_thr": student_res["fsd"]["test_val_thr"], "unknown": student_res["unknown_holdout"]})[:700])
print("PHASE4_AUDIO_DONE=" + json.dumps({"elapsed": out["elapsed_s"], "best_val": best_val}))
