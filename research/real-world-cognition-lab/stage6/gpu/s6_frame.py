"""Stage-6 GPU Task E (T4): real-film frame-change / adaptive selection improvement.
Re-downloads 3 CC films ephemerally, computes multiscale region diff, SSIM, optical flow,
histogram/edge change and MobileNetV3 embedding diff at 2fps, and evaluates supervised
classifiers leave-one-film-out against the ffmpeg scene reference (MACHINE-ASSISTED proxy,
not human cut GT). Reports F1, false triggers/min, selected fraction, recall-target operating
point, and API cost tradeoff."""
import gc, json, math, os, subprocess, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image
import requests, cv2

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s6_work"); WORK.mkdir(exist_ok=True); MEDIA = WORK / "media"; MEDIA.mkdir(exist_ok=True)
FILMS = {
    "bbb": {"title": "Big Buck Bunny", "url": "https://media.w3.org/2010/05/bunny/movie.mp4", "license": "CC-BY-3.0"},
    "tos": {"title": "Tears of Steel", "url": "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "license": "CC-BY-3.0"},
    "ed": {"title": "Elephants Dream", "url": "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "license": "CC-BY-2.5"},
}
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
device = "cuda" if torch.cuda.is_available() else "cpu"
STAGE5 = OUT.parents[0] / "stage5" if False else Path("/content") / "unused"
# Stage5 reference cuts embedded as file uploaded? We will re-run ffmpeg scene detection locally to avoid dependency, but save as machine-assisted ref.
def download(url, path):
    if path.exists() and path.stat().st_size > 1e6: return
    with requests.get(url, stream=True, timeout=180) as r:
        r.raise_for_status()
        with open(path, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
def frames_ffmpeg(video, W=160, H=90, fps=2):
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video), "-vf", f"fps={fps},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3; frames = []
    while True:
        buf = p.stdout.read(nb)
        if len(buf) < nb: break
        frames.append(np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).astype(np.float32) / 255.0)
    p.wait(); return np.stack(frames) if frames else np.zeros((0, H, W, 3), dtype=np.float32)
def ffmpeg_ref_times(video, thr=0.25, fps=2):
    p = subprocess.run(["ffmpeg", "-hide_banner", "-i", str(video), "-filter:v", f"fps={fps},select='gt(scene,{thr})',showinfo", "-an", "-f", "null", "-"], capture_output=True, text=True, errors="ignore")
    import re
    return sorted(set(round(float(x), 2) for x in re.findall(r"pts_time:([0-9]+\.?[0-9]*)", p.stderr)))

# MobileNet frame embeddings
bb = models = None
try:
    from torchvision import models, transforms
    bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
    for p in bb.parameters(): p.requires_grad_(False)
    tfs = transforms.Compose([transforms.Resize((96, 96)), transforms.Normalize([0.485, 0.456, 0.406], [0.229, 0.224, 0.225])])
except Exception as e:
    log("backbone error " + repr(e)); bb = None

@torch.no_grad()
def frame_embeddings(frames):
    if bb is None: return np.zeros((len(frames), 1), dtype=np.float32)
    outs = []
    for i in range(0, len(frames), 128):
        x = torch.tensor(frames[i:i + 128]).permute(0, 3, 1, 2).to(device)  # B,3,H,W in [0,1]
        # already [0,1] raw; apply normalization without resize? resize handled by interpolate to 96
        x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False)
        x = (x - torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]) / torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
        f = bb(x.to(device)); f = F.normalize(f.float(), dim=-1); outs.append(f.cpu().numpy())
    return np.concatenate(outs, 0)

try:
    from skimage.metrics import structural_similarity as _ssim
    def ssim_fn(a, b):
        ga = a.mean(2); gb = b.mean(2)
        return float(_ssim(ga, gb, data_range=1.0))
except Exception:
    def ssim_fn(a, b):
        ga = a.mean(2).ravel(); gb = b.mean(2).ravel(); ga = ga - ga.mean(); gb = gb - gb.mean()
        return float((ga @ gb) / (np.linalg.norm(ga) * np.linalg.norm(gb) + 1e-9))

def region_mat(diff, gy, gx):
    H, W = diff.shape; out = []
    for iy in range(gy):
        for ix in range(gx):
            out.append(float(np.mean(diff[iy * H // gy:(iy + 1) * H // gy, ix * W // gx:(ix + 1) * W // gx])))
    return max(out)

def extract_features(frames, fps=2):
    T = len(frames); names = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean",
                              "hist_l1", "edge_change", "emb_cos_dist"]
    feats = {n: np.zeros(T, dtype=np.float32) for n in names}
    prev_gray = None; prev = None; prev_edge = None; prev_feat = None; prev_pan = None
    emb = frame_embeddings(frames)
    for t in range(T):
        cur = frames[t]; gray = cv2.cvtColor((cur * 255).astype(np.uint8), cv2.COLOR_RGB2GRAY)
        if prev is not None:
            diff = np.mean(np.abs(cur - prev), axis=2)
            feats["global_mae"][t] = float(np.mean(diff)); feats["region8_max"][t] = region_mat(diff, 8, 8); feats["region4_max"][t] = region_mat(diff, 4, 4); feats["region16_max"][t] = region_mat(diff, 16, 16)
            best = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = prev[:, :sh]; b = cur[:, -sh:]
                if a.shape != b.shape or a.size == 0: continue
                best = min(best, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae"][t] = best
            # dhash 8x8
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for b in bits: v = (v << 1) | int(b)
            if 'prev_dh' in dir() or prev is not None:
                pass
            if t == 1 or 'last_dh' not in globals(): last_dh = None
            # store last_dh locally persistent via list
            if prev_pan is None: prev_pan = [None]
            if prev_pan[0] is not None: feats["dhash"][t] = bin(v ^ prev_pan[0]).count("1")
            prev_pan[0] = v
            feats["ssim"][t] = 1.0 - ssim_fn(prev, cur)
            # optical flow on 80x45
            pg = cv2.resize(prev_gray, (80, 45)); cg = cv2.resize(gray, (80, 45))
            flow = cv2.calcOpticalFlowFarneback(pg, cg, None, 0.5, 3, 15, 3, 5, 1.2, 0)
            mag = np.sqrt(flow[..., 0] ** 2 + flow[..., 1] ** 2)
            feats["flow_mag_mean"][t] = float(mag.mean()); feats["flow_mag_p95"][t] = float(np.percentile(mag, 95)); feats["flow_dx_mean"][t] = float(np.abs(flow[..., 0]).mean()); feats["flow_dy_mean"][t] = float(np.abs(flow[..., 1]).mean())
            # hist l1
            h1 = cv2.calcHist([cv2.cvtColor((prev * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256]); h2 = cv2.calcHist([cv2.cvtColor((cur * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256])
            h1 = h1 / (h1.sum() + 1e-9); h2 = h2 / (h2.sum() + 1e-9); feats["hist_l1"][t] = float(np.abs(h1 - h2).sum() / 2)
            e1 = cv2.Canny((prev * 255).astype(np.uint8), 80, 160); e2 = cv2.Canny((cur * 255).astype(np.uint8), 80, 160)
            feats["edge_change"][t] = float(np.mean(np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))))
            feats["emb_cos_dist"][t] = float(1.0 - np.dot(emb[t], emb[t - 1]))
        prev = cur; prev_gray = gray
    return feats

try:
    out = {"note": "3 real CC films, 2fps 160x90, ffmpeg scene>0.25 reference is MACHINE-ASSISTED proxy not human cut GT; leave-one-film-out supervised frame-change classifiers", "films": {}, "methods": {}, "folds": {}}
    data = {}
    for key, info in FILMS.items():
        path = MEDIA / f"{key}.mp4"; t0 = time.time(); download(info["url"], path)
        frames = frames_ffmpeg(path, fps=2); ref_times = ffmpeg_ref_times(path, thr=0.25, fps=2); ref_idx = [int(round(t * 2)) for t in ref_times if 0 <= int(round(t * 2)) < len(frames)]
        feats = extract_features(frames, fps=2)
        # temporal context: value at t, max over t-1..t, max over t-2..t, diff t-(t-1)
        names = list(feats.keys()); X = []
        for t in range(len(frames)):
            row = []
            for n in names:
                a = feats[n]; v = float(a[t]); p1 = float(a[t - 1]) if t > 0 else 0.0; p2 = float(a[t - 2]) if t > 1 else 0.0
                row += [v, max(v, p1), max(v, p1, p2), v - p1]
            X.append(row)
        y = np.zeros(len(frames), dtype=int)
        for i in ref_idx: y[i] = 1
        data[key] = {"X": np.array(X, dtype=np.float32), "y": y, "ref_times": ref_times[:200], "n_frames": len(frames), "duration_min": round(len(frames) / 2 / 60.0, 2), "elapsed_s": round(time.time() - t0, 1),
                     "signal": {k: v for k, v in feats.items()}}
        out["films"][key] = {"n_frames": len(frames), "n_ref_cuts": len(ref_idx), "duration_min": round(len(frames) / 2 / 60.0, 2), "elapsed_s": round(time.time() - t0, 1)}
        log(f"{key} frames={len(frames)} refs={len(ref_idx)} features {X[0].__len__()} elapsed {time.time()-t0:.1f}s")
    # evaluate simple thresholds per feature + classifiers leave-one-film-out
    from sklearn.ensemble import HistGradientBoostingClassifier
    from sklearn.linear_model import LogisticRegression
    from sklearn.preprocessing import StandardScaler
    from sklearn.pipeline import make_pipeline
    from sklearn.metrics import f1_score, precision_score, recall_score
    def eval_pred(y, pred, n_frames):
        tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum()); tn = int(((pred == 0) & (y == 0)).sum())
        prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec); dur_min = n_frames / 2 / 60.0
        return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "selected_fraction": round(float(np.mean(pred == 1)), 4), "false_triggers_per_min_nonref": round(fp / max(1e-9, dur_min), 3), "tp": tp, "fp": fp, "fn": fn}
    def threshold_from_train(vals, y, target_recall=None):
        # vals higher = cut. choose threshold maximizing F1 on train, or achieving target recall with max precision
        qs = np.unique(np.quantile(vals, np.linspace(0.5, 0.999, 200)))
        best = None
        for th in qs:
            p = (vals >= th).astype(int); tp = int(((p == 1) & (y == 1)).sum()); fp = int(((p == 1) & (y == 0)).sum()); fn = int(((p == 0) & (y == 1)).sum()); pr = tp / max(1, tp + fp); rc = tp / max(1, tp + fn); f1 = 2 * pr * rc / max(1e-9, pr + rc)
            if target_recall is None:
                if best is None or f1 > best[1]: best = (th, f1)
            else:
                if rc >= target_recall and (best is None or pr > best[1]): best = (th, pr)
        return float(best[0]) if best else float(np.median(vals))
    # single-feature thresholds and classifiers leave-one-film-out
    feature_names = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
    # map index of current value in X: each feature contributes 4 entries [v, max1, max2, diff]
    methods = {"baseline_global_mae_thr": {"per_film": {}}, "baseline_region8_thr": {"per_film": {}}, "learned_logreg": {"per_film": {}}, "learned_hgb": {"per_film": {}}, "learned_hgb_recall90": {"per_film": {}}}
    for test_key in ["bbb", "tos", "ed"]:
        train_keys = [k for k in ["bbb", "tos", "ed"] if k != test_key]
        Xtr = np.concatenate([data[k]["X"] for k in train_keys], 0); ytr = np.concatenate([data[k]["y"] for k in train_keys], 0)
        Xte, yte, nt = data[test_key]["X"], data[test_key]["y"], data[test_key]["n_frames"]
        # simple baseline thresholds from train single feature
        gidx = 0; ridx = 4
        thg = threshold_from_train(Xtr[:, gidx], ytr); pg = (Xte[:, gidx] >= thg).astype(int); methods["baseline_global_mae_thr"]["per_film"][test_key] = {"threshold": round(thg, 5), **eval_pred(yte, pg, nt)}
        thr = threshold_from_train(Xtr[:, ridx], ytr); pr = (Xte[:, ridx] >= thr).astype(int); methods["baseline_region8_thr"]["per_film"][test_key] = {"threshold": round(thr, 5), **eval_pred(yte, pr, nt)}
        # logreg
        lr = make_pipeline(StandardScaler(), LogisticRegression(C=0.1, max_iter=1000, class_weight="balanced")).fit(Xtr, ytr)
        prob = lr.predict_proba(Xte)[:, 1]; th = threshold_from_train(lr.predict_proba(Xtr)[:, 1], ytr); methods["learned_logreg"]["per_film"][test_key] = {"threshold": round(th, 4), **eval_pred(yte, (prob >= th).astype(int), nt)}
        th90 = threshold_from_train(lr.predict_proba(Xtr)[:, 1], ytr, target_recall=0.90); methods.setdefault("learned_logreg_recall90", {"per_film": {}})["per_film"][test_key] = {"threshold": round(th90, 4), **eval_pred(yte, (prob >= th90).astype(int), nt)}
        # HGB
        hgb = HistGradientBoostingClassifier(max_iter=180, max_depth=4, learning_rate=0.06, random_state=0).fit(Xtr, ytr)
        probh = hgb.predict_proba(Xte)[:, 1]; thh = threshold_from_train(hgb.predict_proba(Xtr)[:, 1], ytr); methods["learned_hgb"]["per_film"][test_key] = {"threshold": round(thh, 4), **eval_pred(yte, (probh >= thh).astype(int), nt)}
        thh90 = threshold_from_train(hgb.predict_proba(Xtr)[:, 1], ytr, target_recall=0.90); methods["learned_hgb_recall90"]["per_film"][test_key] = {"threshold": round(thh90, 4), **eval_pred(yte, (probh >= thh90).astype(int), nt)}
        out["folds"][test_key] = {"train_films": train_keys}
        log(f"fold test={test_key} baseline_global_f1={methods['baseline_global_mae_thr']['per_film'][test_key]['f1']} hgb={methods['learned_hgb']['per_film'][test_key]['f1']} logreg={methods['learned_logreg']['per_film'][test_key]['f1']}")
    # aggregate means across films
    for m, v in methods.items():
        pf = v["per_film"]; keys = ["precision", "recall", "f1", "selected_fraction", "false_triggers_per_min_nonref"]
        out["methods"][m] = {k: round(float(np.mean([pf[f][k] for f in pf])), 4) for k in keys}
    # cost tradeoff using Stage4 hypothetical: image label call $0.000104, uniform 0.5fps 1800 frames/hr=$0.1872, ASR $0.0483/hr (VAD Stage5 best)
    cost = {"assumed_usd_per_frame_call": 0.000104, "uniform_0.5fps_frames_per_hour": 1800, "uniform_frame_cost_usd_per_hour": 0.1872}
    for m, v in out["methods"].items():
        sel = v["selected_fraction"]; cost[m] = {"selected_frames_per_hour": int(round(1800 * sel)), "frame_cost_usd_per_hour": round(1800 * sel * 0.000104, 5), "recall": v["recall"], "f1": v["f1"], "false_triggers_per_min": v["false_triggers_per_min_nonref"]}
    out["api_cost_tradeoff"] = cost
    sj("frame_selection.json", out)
    log("DONE frame selection")
except Exception as e:
    import traceback; log("FRAME ERROR " + repr(e) + traceback.format_exc()[-1800:])
print("FINAL_FRAME=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("frame*"))}, ensure_ascii=False))
