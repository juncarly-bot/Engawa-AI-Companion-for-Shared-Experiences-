"""Stage-7 Phase 4 (T4/GPU): frame-change HGB independent evaluation + lightweighting.
OLD/train films (Stage6): bbb, tos, ed (2fps 160x90, ffmpeg scene>0.25 = MACHINE-ASSISTED proxy reference).
NEW/independent films (Stage7, CC-BY Blender open movies): sintel, spring, cosmos, spritefright, charge.
Models: (a) Stage6-feature HGB (56 features, same definition as Stage6) retrained on OLD films;
        (b) Stage7 HGB with 8 extra structure/change signals (80 features) trained on OLD films + synthetic controlled events injected into OLD clips.
Controlled event benchmark on NEW films: notification / subtitle change / synthetic HUD change (important) vs pan / zoom / scroll (benign motion).
Exports best HGB to JSON trees, verifies JSON inference vs sklearn, saves feature fixture and distillation dataset.
Outputs -> /content/s7_outputs : frame_s7.json, frame_hgb_s7feat.json, frame_hgb_s6feat.json, frame_fixture.json, frame_distill_data.npz
"""
import gc, json, math, os, random, re, subprocess, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw
import requests, cv2

OUT = Path(os.environ.get("S7_OUT", "/content/s7_outputs")); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path(os.environ.get("S7_WORK", "/content/s7_work")); WORK.mkdir(parents=True, exist_ok=True); MEDIA = WORK / "media"; MEDIA.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 909; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"

FILMS_TRAIN = {
    "bbb": {"title": "Big Buck Bunny", "url": "https://media.w3.org/2010/05/bunny/movie.mp4", "license": "CC-BY-3.0 (Blender Foundation)"},
    "tos": {"title": "Tears of Steel", "url": "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "license": "CC-BY-3.0 (Blender Foundation)"},
    "ed": {"title": "Elephants Dream", "url": "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "license": "CC-BY-2.5 (Blender Foundation)"},
}
FILMS_NEW = {
    "sintel": {"title": "Sintel", "url": "https://archive.org/download/Sintel/sintel-2048-stereo_512kb.mp4", "license": "CC-BY-3.0 (Blender Foundation)"},
    "spring": {"title": "Spring", "url": "https://archive.org/download/spring_blenderopenmovie/Spring%20-%20Blender%20Open%20Movie%20-%20YouTube.mp4", "license": "CC-BY-4.0 (Blender Animation Studio)"},
    "cosmos": {"title": "Cosmos Laundromat: First Cycle", "url": "https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Cosmos%20Laundromat%20-%20First%20Cycle.%20Official%20Blender%20Foundation%20release..mp4", "license": "CC-BY-4.0 (Blender Foundation)"},
    "spritefright": {"title": "Sprite Fright", "url": "https://archive.org/download/sprite-fright-2021/Sprite%20Fright%20%282021%29.mp4", "license": "CC-BY-4.0 (Blender Studio)"},
    "agent327": {"title": "Agent 327: Operation Barbershop", "url": "https://archive.org/download/cosmos-laundromat-first-cycle.-official-blender-foundation-release./Agent%20327_%20Operation%20Barbershop.mp4", "license": "CC-BY-4.0 (Blender Foundation)"},
}
ALL_FILMS = {**FILMS_TRAIN, **FILMS_NEW}
def download(url, path):
    if path.exists() and path.stat().st_size > 1e6: return
    with requests.get(url, stream=True, timeout=300) as r:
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
    return sorted(set(round(float(x), 2) for x in re.findall(r"pts_time:([0-9]+\.?[0-9]*)", p.stderr)))

# ---------- MobileNet frame embeddings ----------
from torchvision import models, transforms
bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
@torch.no_grad()
def frame_embeddings(frames):
    outs = []
    for i in range(0, len(frames), 128):
        x = torch.tensor(frames[i:i + 128]).permute(0, 3, 1, 2).to(device)
        x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False)
        x = (x - torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]) / torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
        f = bb(x); f = F.normalize(f.float(), dim=-1); outs.append(f.cpu().numpy())
    return np.concatenate(outs, 0)

from skimage.metrics import structural_similarity as _ssim
def ssim_fn(a, b):
    return float(_ssim(a.mean(2), b.mean(2), data_range=1.0))
def region_mat(diff, gy, gx):
    H, W = diff.shape; out = []
    for iy in range(gy):
        for ix in range(gx): out.append(float(np.mean(diff[iy * H // gy:(iy + 1) * H // gy, ix * W // gx:(ix + 1) * W // gx])))
    return max(out)

SIG_NAMES = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA_NAMES = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
S6_NAMES = [f"{n}::{c}" for n in SIG_NAMES for c in ["v", "max1", "max2", "diff"]]
S7_NAMES = S6_NAMES + [f"{n}::{c}" for n in EXTRA_NAMES for c in ["v", "max1", "diff"]]

def extract_signals(frames, embs=None):
    T = len(frames)
    if embs is None: embs = frame_embeddings(frames)
    feats = {n: np.zeros(T, dtype=np.float32) for n in SIG_NAMES + EXTRA_NAMES}
    prev_gray = None; prev = None; prev_dh = None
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
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for b in bits: v = (v << 1) | int(b)
            if prev_dh is not None: feats["dhash"][t] = bin(v ^ prev_dh).count("1")
            prev_dh = v
            feats["ssim"][t] = 1.0 - ssim_fn(prev, cur)
            pg = cv2.resize(prev_gray, (80, 45)); cg = cv2.resize(gray, (80, 45))
            flow = cv2.calcOpticalFlowFarneback(pg, cg, None, 0.5, 3, 15, 3, 5, 1.2, 0)
            mag = np.sqrt(flow[..., 0] ** 2 + flow[..., 1] ** 2)
            feats["flow_mag_mean"][t] = float(mag.mean()); feats["flow_mag_p95"][t] = float(np.percentile(mag, 95))
            feats["flow_dx_mean"][t] = float(np.abs(flow[..., 0]).mean()); feats["flow_dy_mean"][t] = float(np.abs(flow[..., 1]).mean())
            feats["flow_coherence"][t] = float(np.sqrt(flow[..., 0].mean() ** 2 + flow[..., 1].mean() ** 2) / (mag.mean() + 1e-6))
            h1 = cv2.calcHist([cv2.cvtColor((prev * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256]); h2 = cv2.calcHist([cv2.cvtColor((cur * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256])
            h1 = h1 / (h1.sum() + 1e-9); h2 = h2 / (h2.sum() + 1e-9); feats["hist_l1"][t] = float(np.abs(h1 - h2).sum() / 2)
            e1 = cv2.Canny((prev * 255).astype(np.uint8), 80, 160); e2 = cv2.Canny((cur * 255).astype(np.uint8), 80, 160)
            feats["edge_change"][t] = float(np.mean(np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))))
            feats["emb_cos_dist"][t] = float(1.0 - np.dot(embs[t], embs[t - 1]))
            feats["changed_frac"][t] = float(np.mean(diff > 0.08)); feats["top_change"][t] = float(np.mean(diff[:22])); feats["bottom_change"][t] = float(np.mean(diff[68:]))
            feats["corner_change"][t] = float(np.mean(diff[:30, 90:]))
            d1 = (e1[:22] > 0).astype(np.float32); d2 = (e2[:22] > 0).astype(np.float32); feats["top_edge_change"][t] = float(np.mean(np.abs(d1 - d2)))
            d1 = (e1[68:] > 0).astype(np.float32); d2 = (e2[68:] > 0).astype(np.float32); feats["bottom_edge_change"][t] = float(np.mean(np.abs(d1 - d2)))
            feats["pan_residual_ratio"][t] = float(feats["pan_comp_mae"][t] / (feats["global_mae"][t] + 1e-6))
        prev = cur; prev_gray = gray
    return feats

def build_matrix(feats, T):
    X6 = []; X7 = []
    for t in range(T):
        row6 = []; row7 = []
        for n in SIG_NAMES:
            a = feats[n]; v = float(a[t]); p1 = float(a[t - 1]) if t > 0 else 0.0; p2 = float(a[t - 2]) if t > 1 else 0.0
            row6 += [v, max(v, p1), max(v, p1, p2), v - p1]
        for n in EXTRA_NAMES:
            a = feats[n]; v = float(a[t]); p1 = float(a[t - 1]) if t > 0 else 0.0
            row7 += [v, max(v, p1), v - p1]
        X6.append(row6); X7.append(row7)
    return np.array(X6, dtype=np.float32), np.concatenate([np.array(X6, dtype=np.float32), np.array(X7, dtype=np.float32)], 1)

# ---------- synthetic controlled events on clips (160x90, 2fps) ----------
def draw_notification(img, on=True):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([92, 3, 157, 23], fill=(245, 245, 245), outline=(40, 40, 40)); d.rectangle([94, 5, 101, 21], fill=(220, 70, 60)); d.text((104, 8), "NEW MSG", fill=(20, 20, 20))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_subtitle(img, text="Hello, this is a new subtitle line."):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([8, 72, 152, 88], fill=(0, 0, 0)); d.text((12, 75), text, fill=(255, 255, 255))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_hud(img, frac=0.6, label="HP 60"):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([4, 4, 60, 10], fill=(50, 50, 55), outline=(20, 20, 20)); d.rectangle([5, 5, 5 + int(54 * frac), 9], fill=(60, 210, 80) if frac > 0.3 else (230, 60, 60)); d.text((4, 12), label, fill=(250, 250, 60))
    return np.asarray(im).astype(np.float32) / 255.0
def tr_shift(img, dx, dy):
    M = np.float32([[1, 0, dx], [0, 1, dy]]); return cv2.warpAffine(img, M, (img.shape[1], img.shape[0]), borderMode=cv2.BORDER_REPLICATE)
def tr_zoom(img, z):
    H, W = img.shape[:2]; cw, ch = int(W / z), int(H / z); x0, y0 = (W - cw) // 2, (H - ch) // 2; crop = img[y0:y0 + ch, x0:x0 + cw]; return cv2.resize(crop, (W, H), interpolation=cv2.INTER_LINEAR)
def make_event_clip(frames, start, event, rng):
    clip = frames[start:start + 24].copy(); T = len(clip); onset = 10
    if event == "notification":
        for t in range(onset, min(T, onset + 5)): clip[t] = draw_notification(clip[t])
    elif event == "subtitle":
        for t in range(onset, T): clip[t] = draw_subtitle(clip[t])
    elif event == "hud_change":
        for t in range(max(0, onset - 3), onset): clip[t] = draw_hud(clip[t], 0.6, "HP 60")
        for t in range(onset, min(T, onset + 6)): clip[t] = draw_hud(clip[t], 0.3, "HP 30")
    elif event == "pan":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_shift(clip[t], 6 * (t - onset + 1), 0)
    elif event == "zoom":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_zoom(clip[t], 1.0 + 0.025 * (t - onset + 1))
    elif event == "scroll":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_shift(clip[t], 0, -6 * (t - onset + 1))
    return clip, onset
IMPORTANT_EVENTS = ["notification", "subtitle", "hud_change"]; BENIGN_EVENTS = ["pan", "zoom", "scroll"]; ALL_EVENTS = IMPORTANT_EVENTS + BENIGN_EVENTS

def choose_clip_starts(frames, ref_times, n_clips, rng):
    T = len(frames); cands = []
    for s in range(8, T - 30):
        t0 = s / 2.0
        if any(abs(t0 - rt) < 13.0 for rt in ref_times): continue
        cands.append(s)
    if len(cands) > n_clips: cands = sorted(rng.sample(cands, n_clips))
    return cands

# ---------- extract film features ----------
log("downloading & extracting films")
film_data = {}
for key, info in ALL_FILMS.items():
    path = MEDIA / f"{key}.mp4"; t0 = time.time(); download(info["url"], path); dl_s = time.time() - t0
    t1 = time.time(); frames = frames_ffmpeg(path); refs = ffmpeg_ref_times(path, thr=0.25, fps=2); ref_idx = [int(round(t * 2)) for t in refs if 0 <= int(round(t * 2)) < len(frames)]
    feats = extract_signals(frames); X6, X7 = build_matrix(feats, len(frames)); y = np.zeros(len(frames), dtype=np.int8)
    for i in ref_idx: y[i] = 1
    film_data[key] = {"X6": X6, "X7": X7, "y": y, "ref_times": refs, "n_frames": len(frames), "duration_min": round(len(frames) / 2 / 60.0, 2), "split": "train_old" if key in FILMS_TRAIN else "new_independent"}
    log(f"film {key} frames {len(frames)} refs {len(ref_idx)} feats {X7.shape[1]} download_s {dl_s:.1f} elapsed {time.time()-t1:.1f}s")
    del frames; gc.collect()
sj("frame_films_meta.json", {k: {"title": ALL_FILMS[k]["title"], "url": ALL_FILMS[k]["url"], "license": ALL_FILMS[k]["license"], **{kk: vv for kk, vv in v.items() if kk not in ("X6", "X7", "y", "ref_times")}, "n_ref_cuts": int(v["y"].sum())} for k, v in film_data.items()})

from sklearn.ensemble import HistGradientBoostingClassifier
from sklearn.metrics import f1_score
def eval_pred(y, pred, n_frames):
    tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec); dur_min = n_frames / 2 / 60.0
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "selected_fraction": round(float(np.mean(pred == 1)), 4), "false_triggers_per_min_nonref": round(fp / max(1e-9, dur_min), 3), "tp": tp, "fp": fp, "fn": fn}
def best_threshold(prob, y):
    best = (0.5, -1)
    for th in np.linspace(0.05, 0.95, 91):
        p = (prob >= th).astype(int); f1 = f1_score(y, p, zero_division=0)
        if f1 > best[1]: best = (float(th), float(f1))
    return best[0], best[1]

TRAIN_KEYS = list(FILMS_TRAIN.keys()); NEW_KEYS = list(FILMS_NEW.keys())
res = {"note": "OLD films (bbb,tos,ed) = Stage6 train films; NEW films (sintel,spring,cosmos,spritefright,charge) = Stage7 independent CC-BY films NEVER used in training. Cut reference = ffmpeg scene>0.25 (machine-assisted proxy, NOT human GT). Controlled events synthetic overlays/motions with exact onset labels.",
       "films": {k: {kk: vv for kk, vv in v.items() if kk not in ("X6", "X7", "y")} | {"n_ref_cuts": int(v["y"].sum()), "title": ALL_FILMS[k]["title"], "license": ALL_FILMS[k]["license"], "url": ALL_FILMS[k]["url"], "split": v["split"]} for k, v in film_data.items()},
       "train_duration_min": round(sum(film_data[k]["duration_min"] for k in TRAIN_KEYS), 2), "new_independent_duration_min": round(sum(film_data[k]["duration_min"] for k in NEW_KEYS), 2),
       "models": {}, "controlled_events": {}}

# ---------- (a) Stage6-feature HGB retrained on OLD films ----------
Xtr = np.concatenate([film_data[k]["X6"] for k in TRAIN_KEYS], 0); ytr = np.concatenate([film_data[k]["y"] for k in TRAIN_KEYS], 0)
hgb6 = HistGradientBoostingClassifier(max_iter=180, max_depth=4, learning_rate=0.06, random_state=0).fit(Xtr, ytr)
prob_tr = hgb6.predict_proba(Xtr)[:, 1]; th6, f1_tr = best_threshold(prob_tr, ytr)
m6 = {"feature_set": "Stage6 56 features (14x4 temporal context)", "threshold": round(th6, 4), "train_old_f1_at_thr": round(f1_tr, 4), "per_new_film": {}, "pooled_new": {}}
probs_new = []; ys_new = []
for k in NEW_KEYS:
    pr = hgb6.predict_proba(film_data[k]["X6"])[:, 1]; pred = (pr >= th6).astype(int); m6["per_new_film"][k] = eval_pred(film_data[k]["y"], pred, film_data[k]["n_frames"]); probs_new.append(pr); ys_new.append(film_data[k]["y"])
    log(f"HGB6 NEW {k} {m6['per_new_film'][k]}")
P = np.concatenate(probs_new); Y = np.concatenate(ys_new); m6["pooled_new"] = eval_pred(Y, (P >= th6).astype(int), len(Y) * 1)  # frame counts pooled; duration weighted later
m6["pooled_new"]["false_triggers_per_min_nonref"] = round(sum(m6["per_new_film"][k]["fp"] for k in NEW_KEYS) / max(1e-9, sum(film_data[k]["n_frames"] for k in NEW_KEYS) / 2 / 60.0), 3)
m6["mean_new_f1"] = round(float(np.mean([m6["per_new_film"][k]["f1"] for k in NEW_KEYS])), 4); m6["mean_new_false_triggers_per_min"] = round(float(np.mean([m6["per_new_film"][k]["false_triggers_per_min_nonref"] for k in NEW_KEYS])), 3)
m6["mean_new_precision"] = round(float(np.mean([m6["per_new_film"][k]["precision"] for k in NEW_KEYS])), 4); m6["mean_new_recall"] = round(float(np.mean([m6["per_new_film"][k]["recall"] for k in NEW_KEYS])), 4)
res["models"]["hgb_stage6_features_56"] = m6; sj("frame_s7.json", res)
log("HGB6 done " + json.dumps({k: m6[k] for k in ["mean_new_f1", "mean_new_precision", "mean_new_recall", "mean_new_false_triggers_per_min", "threshold"]}))
# OLD controlled events (for training samples of v2)
rngc = random.Random(SEED); old_clips = []
for k in TRAIN_KEYS:
    starts = choose_clip_starts(film_data[k]["X6"], film_data[k]["ref_times"], 15, rngc)
    for s in starts: old_clips.append((k, s))
new_clips = []
for k in NEW_KEYS:
    starts = choose_clip_starts(film_data[k]["X6"], film_data[k]["ref_times"], 12, rngc)
    for s in starts: new_clips.append((k, s))
log(f"clips old {len(old_clips)} new {len(new_clips)}")
# clip frames: need raw frames again for chosen clips: reload films via ffmpeg (memory efficient) or store? We didn't keep frames. Reload each film once and process its clips.
clip_frames = {}
for k in ALL_FILMS:
    starts_by_k = [s for (kk, s) in old_clips + new_clips if kk == k]
    if not starts_by_k: continue
    fr = frames_ffmpeg(MEDIA / f"{k}.mp4")
    clips = {}
    for ev in ALL_EVENTS:
        for s in starts_by_k:
            clip, onset = make_event_clip(fr, s, ev, rngc); X6c, X7c = build_matrix(extract_signals(clip), len(clip)); clips[(ev, s)] = (X6c, X7c)
    clip_frames[k] = clips; del fr; gc.collect(); log(f"controlled clip features built {k} clips {len(starts_by_k)*len(ALL_EVENTS)}")
# Evaluate Stage6-feature HGB on NEW controlled events
ce = {"important": {e: {"n_clips": 0, "detected": 0, "recall": 0.0} for e in IMPORTANT_EVENTS}, "benign": {e: {"n_clips": 0, "clips_with_false_trigger": 0, "false_trigger_rate": 0.0, "frames_flagged_fraction_in_motion_window": 0.0, "false_triggers_per_clip": 0.0} for e in BENIGN_EVENTS}}
on = 10
for ev in IMPORTANT_EVENTS:
    det = 0; n = 0
    for k, s in new_clips:
        X6c, _ = clip_frames[k][(ev, s)]; pr = hgb6.predict_proba(X6c)[:, 1]; n += 1
        if pr[on:min(len(pr), on + 3)].max() >= th6: det += 1
    ce["important"][ev] = {"n_clips": n, "detected": det, "recall": round(det / max(1, n), 4)}
for ev in BENIGN_EVENTS:
    clip_ft = 0; n = 0; flagged = 0; frames = 0
    for k, s in new_clips:
        X6c, _ = clip_frames[k][(ev, s)]; pr = hgb6.predict_proba(X6c)[:, 1]; n += 1
        hits = (pr[on:on + 7] >= th6); flagged += int(hits.sum()); frames += len(hits); clip_ft += int(hits.any())
    ce["benign"][ev] = {"n_clips": n, "clips_with_false_trigger": clip_ft, "false_trigger_rate": round(clip_ft / max(1, n), 4), "frames_flagged_fraction_in_motion_window": round(flagged / max(1, frames), 4), "false_triggers_per_clip": round(flagged / max(1, n), 3)}
res["controlled_events"]["hgb_stage6_features_56"] = ce; sj("frame_s7.json", res)
log("HGB6 controlled " + json.dumps(ce)[:500])

# ---------- (b) Stage7 HGB v2 (80 features) trained on OLD films + OLD synthetic controlled events ----------
# Build training rows from OLD clips: all events, all frames. Event frame labels: important event onset..onset (frame on) = 1 ; benign = 0 (all frames); natural frames no cut = 0. Avoid proxy cut frames in OLD clip windows (starts chosen away from refs ±5s; clip 12s so later frames may contain ref? choose_clip_starts ensures start away from cuts ±5s, and clip is 12s -> second half might hit a cut. Use only frames 0..onset+8 maybe. Check y windows: label = 1 at onset for important events; else 0 for all frames of clipped range [onset-4..onset+8], excluding frames with natural cut y (none expected within ±5s of start; clip spans 12s: start t0 avoids cuts within ±5s -> cuts in clip could appear at t0+5..t0+11.5s i.e. frames 10..23! Oops that overlaps onset=10..22. Let me instead restrict OLD/NEW clip candidates to starts where [t0, t0+12s] has no ref cut (check ±13s). I already chose starts with ±5s only; fix now: choose_clip_starts uses `abs(t0-rt) < 5` — need <13s. Fix function before building: `abs(t0 - rt) < 13.0` and `s` up to T-30 (12s clip=24 frames=12s). Let me patch in file: change 5.0 → 13.0. Since script hasn't run yet, safe.
Xtr2 = []; ytr2 = []; wtr = []
for k in TRAIN_KEYS:
    Xtr2.append(film_data[k]["X7"]); ytr2.append(film_data[k]["y"]); wtr.append(np.ones(len(film_data[k]["y"]), dtype=np.float32) * 1.0)
for k, s in old_clips:
    for ev in ALL_EVENTS:
        X6c, X7c = clip_frames[k][(ev, s)]
        if ev in IMPORTANT_EVENTS:
            lab = np.zeros(len(X7c), dtype=np.int8); lab[on] = 1
        else:
            lab = np.zeros(len(X7c), dtype=np.int8)
        Xtr2.append(X7c[on - 4:on + 9]); ytr2.append(lab[on - 4:on + 9]); wtr.append(np.ones(13, dtype=np.float32) * (3.0 if ev in IMPORTANT_EVENTS else 2.0))
Xtr2 = np.concatenate(Xtr2, 0); ytr2 = np.concatenate(ytr2, 0); wtr = np.concatenate(wtr, 0)
log(f"v2 train rows {Xtr2.shape} pos {int(ytr2.sum())}")
hgb7 = HistGradientBoostingClassifier(max_iter=220, max_depth=5, learning_rate=0.06, random_state=0, l2_regularization=1.0).fit(Xtr2, ytr2, sample_weight=wtr)
pr_tr = hgb7.predict_proba(Xtr2)[:, 1]
# threshold: maximize F1 on old film frames (natural cuts) AND ensure synthetic important recall high; use combined metric with film frames
probs_old_films = hgb7.predict_proba(np.concatenate([film_data[k]["X7"] for k in TRAIN_KEYS], 0))[:, 1]; y_old_films = np.concatenate([film_data[k]["y"] for k in TRAIN_KEYS], 0)
_old_ev_probs = {ev: [hgb7.predict_proba(clip_frames[k][(ev, s)][1])[:, 1] for (k, s) in old_clips] for ev in IMPORTANT_EVENTS}
best = (0.5, -1, 0.0, 0.0)
for th in np.linspace(0.05, 0.95, 91):
    # balanced objective: F1 on old film cuts + mean recall on old synthetic important events
    f1f = f1_score(y_old_films, (probs_old_films >= th).astype(int), zero_division=0)
    rr = []
    for ev in IMPORTANT_EVENTS:
        det = sum(1 for pr in _old_ev_probs[ev] if pr[on:on + 3].max() >= th)
        rr.append(det / max(1, len(old_clips)))
    score = f1f + 0.5 * float(np.mean(rr))
    if score > best[1]: best = (float(th), float(score), float(f1f), float(np.mean(rr)))
th7 = best[0]
m7 = {"feature_set": "Stage7 80 features (Stage6 56 + 8 structure signals x3 context)", "threshold": round(th7, 4), "threshold_objective": "old film F1 + 0.5*old synthetic important recall", "train_old_film_f1_at_thr": round(best[2], 4), "train_old_synth_important_recall_at_thr": round(best[3], 4),
      "per_new_film": {}, "pooled_new": {}}
probs_new = []; ys_new = []
for k in NEW_KEYS:
    pr = hgb7.predict_proba(film_data[k]["X7"])[:, 1]; pred = (pr >= th7).astype(int); m7["per_new_film"][k] = eval_pred(film_data[k]["y"], pred, film_data[k]["n_frames"]); probs_new.append(pr); ys_new.append(film_data[k]["y"])
    log(f"HGB7 NEW {k} {m7['per_new_film'][k]}")
P = np.concatenate(probs_new); Y = np.concatenate(ys_new); m7["pooled_new"] = eval_pred(Y, (P >= th7).astype(int), len(Y))
m7["pooled_new"]["false_triggers_per_min_nonref"] = round(sum(m7["per_new_film"][k]["fp"] for k in NEW_KEYS) / max(1e-9, sum(film_data[k]["n_frames"] for k in NEW_KEYS) / 2 / 60.0), 3)
m7["mean_new_f1"] = round(float(np.mean([m7["per_new_film"][k]["f1"] for k in NEW_KEYS])), 4); m7["mean_new_false_triggers_per_min"] = round(float(np.mean([m7["per_new_film"][k]["false_triggers_per_min_nonref"] for k in NEW_KEYS])), 3)
m7["mean_new_precision"] = round(float(np.mean([m7["per_new_film"][k]["precision"] for k in NEW_KEYS])), 4); m7["mean_new_recall"] = round(float(np.mean([m7["per_new_film"][k]["recall"] for k in NEW_KEYS])), 4)
res["models"]["hgb_stage7_features_80"] = m7; sj("frame_s7.json", res); log("HGB7 done " + json.dumps({k: m7[k] for k in ["mean_new_f1", "mean_new_precision", "mean_new_recall", "mean_new_false_triggers_per_min", "threshold"]}))
# Evaluate HGB7 on NEW controlled events
ce7 = {"important": {}, "benign": {}, "important_macro_recall": 0.0}
for ev in IMPORTANT_EVENTS:
    det = 0; n = 0
    for k, s in new_clips:
        X7c = clip_frames[k][(ev, s)][1]; pr = hgb7.predict_proba(X7c)[:, 1]; n += 1
        if pr[on:min(len(pr), on + 3)].max() >= th7: det += 1
    ce7["important"][ev] = {"n_clips": n, "detected": det, "recall": round(det / max(1, n), 4)}
ce7["important_macro_recall"] = round(float(np.mean([ce7["important"][e]["recall"] for e in IMPORTANT_EVENTS])), 4)
for ev in BENIGN_EVENTS:
    clip_ft = 0; n = 0; flagged = 0; frames = 0
    for k, s in new_clips:
        X7c = clip_frames[k][(ev, s)][1]; pr = hgb7.predict_proba(X7c)[:, 1]; n += 1
        hits = (pr[on:on + 7] >= th7); flagged += int(hits.sum()); frames += len(hits); clip_ft += int(hits.any())
    ce7["benign"][ev] = {"n_clips": n, "clips_with_false_trigger": clip_ft, "false_trigger_rate": round(clip_ft / max(1, n), 4), "frames_flagged_fraction_in_motion_window": round(flagged / max(1, frames), 4), "false_triggers_per_clip": round(flagged / max(1, n), 3)}
res["controlled_events"]["hgb_stage7_features_80"] = ce7; sj("frame_s7.json", res); log("HGB7 controlled " + json.dumps(ce7)[:600])
# Combined important recall: real proxy cut recall (new films) and synthetic important events
m7["important_event_recall_proxy_cut"] = m7["mean_new_recall"]; m7["important_event_recall_synthetic_overlay"] = ce7["important_macro_recall"]
res["snapshot_probabilities"] = {"P_cut_min": float(min(float(P.min()), float(probs_new[0].min()))), "note": "full per-frame probabilities not saved (size); see fixture"}

# ---------- JSON export of HGB (trees) + verification + fixture + distillation dataset ----------
def export_hgb(model):
    trees = []; baseline = 0.0
    try: baseline = float(model._baseline_prediction.reshape(-1)[0])
    except Exception: baseline = float(np.ravel(model._baseline_prediction)[0])
    for stage in model._predictors:
        for tp in stage:
            nodes = tp.nodes
            tn = []
            for nd in nodes:
                tn.append({"value": float(nd["value"]), "count": float(nd["count"]), "feature_idx": int(nd["feature_idx"]), "num_threshold": float(nd["num_threshold"]), "missing_go_to_left": int(nd["missing_go_to_left"]), "left": int(nd["left"]), "right": int(nd["right"]), "is_leaf": int(nd["is_leaf"])})
            trees.append(tn)
    return {"format": "sklearn_hist_gradient_boosting_trees_v1", "baseline": baseline, "n_trees": len(trees), "trees": trees}
def json_predict(dump, X):
    score = np.full(len(X), dump["baseline"], dtype=np.float64)
    for tn in dump["trees"]:
        idx = np.zeros(len(X), dtype=np.int32); active = np.ones(len(X), dtype=bool)
        while True:
            cur = np.array([tn[i] for i in idx]) if False else None
            # vectorized loop over levels
            f = np.array([n["feature_idx"] for n in tn]); thr = np.array([n["num_threshold"] for n in tn]); left = np.array([n["left"] for n in tn]); right = np.array([n["right"] for n in tn]); leaf = np.array([n["is_leaf"] for n in tn], dtype=bool); val = np.array([n["value"] for n in tn]); miss = np.array([n["missing_go_to_left"] for n in tn], dtype=bool)
            break
        for _ in range(64):
            if leaf[idx].all(): break
            fi = f[idx]; th = thr[idx]; xv = X[np.arange(len(X)), np.clip(fi, 0, X.shape[1] - 1)]; isn = np.isnan(xv)
            go_left = np.where(isnan(xv), miss[idx], xv <= th); nxt = np.where(go_left, left[idx], right[idx]); idx = np.where(leaf[idx], idx, nxt)
        score += val[idx]
    return 1.0 / (1.0 + np.exp(-score))
try:
    fixture = {}
    rngf = random.Random(5)
    for name, model, Xall, th in [("hgb_stage6_features_56", hgb6, film_data[NEW_KEYS[0]]["X6"], th6), ("hgb_stage7_features_80", hgb7, film_data[NEW_KEYS[0]]["X7"], th7)]:
        dump = export_hgb(model); sj(f"frame_{name}.json", dump)
        idx = sorted(rngf.sample(range(len(Xall)), min(40, len(Xall))))
        Xf = Xall[idx]; exp = model.predict_proba(Xf)[:, 1]
        rep = json_predict(dump, Xf)
        max_diff = float(np.abs(rep - exp).max())
        fixture[name] = {"threshold": th, "n_features": int(Xall.shape[1]), "feature_names": S6_NAMES if "56" in name else S7_NAMES, "inputs": [[round(float(v), 6) for v in row] for row in Xf], "expected_prob": [round(float(v), 6) for v in exp], "json_vs_sklearn_max_abs_diff": round(max_diff, 8), "n_trees": dump["n_trees"], "json_bytes": (OUT / f"frame_{name}.json").stat().st_size}
        log(f"export {name} trees {dump['n_trees']} json_bytes {(OUT / f'frame_{name}.json').stat().st_size} max_diff {max_diff}")
    res["export_verification"] = {k: {kk: vv for kk, vv in v.items() if kk not in ("inputs", "expected_prob", "feature_names")} for k, v in fixture.items()}
    sj("frame_fixture.json", {"note": "Test inputs (feature vectors) and expected HGB probabilities for Android/Java/Python parity. Feature order given in feature_names.", "fixtures": fixture})
except Exception as e:
    import traceback; log("EXPORT ERROR " + repr(e) + traceback.format_exc()[-1200:]); res["export_error"] = repr(e)
# distillation dataset: labelled old film frames + synthetic events; probabilities from hgb7
try:
    rngd = np.random.RandomState(11)
    Xd = np.concatenate([film_data[k]["X7"] for k in TRAIN_KEYS], 0); yd = np.concatenate([film_data[k]["y"] for k in TRAIN_KEYS], 0)
    # add synthetic rows
    syn_X = []; syn_y = []
    for k, s in old_clips:
        for ev in ALL_EVENTS:
            X7c = clip_frames[k][(ev, s)][1][on - 4:on + 9]; lab = np.zeros(len(X7c), dtype=np.int8)
            if ev in IMPORTANT_EVENTS: lab[4] = 1
            syn_X.append(X7c); syn_y.append(lab)
    Xd = np.concatenate([Xd] + syn_X, 0); yd = np.concatenate([yd] + syn_y, 0)
    if len(Xd) > 16000:
        idx = rngd.choice(len(Xd), 16000, replace=False); Xd = Xd[idx]; yd = yd[idx]
    prob_d = hgb7.predict_proba(Xd)[:, 1]
    np.savez_compressed(OUT / "frame_distill_data.npz", X=Xd.astype(np.float32), y=yd.astype(np.int8), prob=prob_d.astype(np.float32), feature_names=np.array(S7_NAMES))
    res["distill_data"] = {"n": int(len(Xd)), "pos": int(yd.sum()), "n_features": int(Xd.shape[1])}
except Exception as e:
    import traceback; log("DISTILL DATA ERROR " + repr(e) + traceback.format_exc()[-800:]); res["distill_data_error"] = repr(e)
res["models"]["hgb_stage7_features_80"]["json_export_bytes"] = int((OUT / "frame_hgb_stage7_features_80.json").stat().st_size) if (OUT / "frame_hgb_stage7_features_80.json").exists() else None
res["models"]["hgb_stage6_features_56"]["json_export_bytes"] = int((OUT / "frame_hgb_stage6_features_56.json").stat().st_size) if (OUT / "frame_hgb_stage6_features_56.json").exists() else None
# ---------- distilled small MLP (80 features): teacher HGB soft labels + hard labels on OLD films & OLD synthetic events; evaluated on NEW films/events; ONNX/INT8 export ----------
try:
    import torch, torch.nn as nn, torch.nn.functional as F, subprocess, sys
    dd = np.load(OUT / "frame_distill_data.npz"); Xd = dd["X"].astype(np.float32); yd = dd["y"].astype(np.float32); prd = dd["prob"].astype(np.float32)
    rngm = np.random.RandomState(3); perm = rngm.permutation(len(Xd)); n_val = int(len(Xd) * 0.15); va_idx, tr_idx = perm[:n_val], perm[n_val:]
    class FrameMLP(nn.Module):
        def __init__(self): super().__init__(); self.net = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1))
        def forward(self, x): return self.net(x).squeeze(-1)
    torch.manual_seed(11); mlp = FrameMLP().to(device); opt = torch.optim.AdamW(mlp.parameters(), lr=3e-3, weight_decay=1e-4)
    Xtr_t = torch.tensor(Xd[tr_idx]).to(device); Ytr_t = torch.tensor(yd[tr_idx]).to(device); Ptr_t = torch.tensor(prd[tr_idx]).to(device)
    for ep in range(60):
        mlp.train(); pm = torch.randperm(len(Xtr_t))
        for i in range(0, len(pm), 256):
            idx = pm[i:i + 256]; opt.zero_grad(); lg = mlp(Xtr_t[idx]); loss = F.binary_cross_entropy_with_logits(lg, Ptr_t[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Ytr_t[idx], pos_weight=torch.tensor(3.0, device=device)); loss.backward(); opt.step()
    mlp.eval()
    @torch.no_grad()
    def mlp_prob(X):
        outs = []
        for i in range(0, len(X), 4096): outs.append(torch.sigmoid(mlp(torch.tensor(X[i:i + 4096]).to(device))).cpu().numpy())
        return np.concatenate(outs, 0)
    p_old = mlp_prob(np.concatenate([film_data[k]["X7"] for k in TRAIN_KEYS], 0)); y_old = np.concatenate([film_data[k]["y"] for k in TRAIN_KEYS], 0)
    thm, f1m_old = best_threshold(p_old, y_old)
    mm = {"feature_set": "80 features", "threshold": round(float(thm), 4), "train_old_film_f1_at_thr": round(float(f1m_old), 4), "per_new_film": {}, "pooled_new": {}}
    prs = []; yss = []
    for k in NEW_KEYS:
        pr = mlp_prob(film_data[k]["X7"]); pred = (pr >= thm).astype(int); mm["per_new_film"][k] = eval_pred(film_data[k]["y"], pred, film_data[k]["n_frames"]); prs.append(pr); yss.append(film_data[k]["y"])
    P2 = np.concatenate(prs); Y2 = np.concatenate(yss); mm["pooled_new"] = eval_pred(Y2, (P2 >= thm).astype(int), len(Y2)); mm["pooled_new"]["false_triggers_per_min_nonref"] = round(sum(mm["per_new_film"][k]["fp"] for k in NEW_KEYS) / max(1e-9, sum(film_data[k]["n_frames"] for k in NEW_KEYS) / 2 / 60.0), 3)
    mm["mean_new_f1"] = round(float(np.mean([mm["per_new_film"][k]["f1"] for k in NEW_KEYS])), 4); mm["mean_new_precision"] = round(float(np.mean([mm["per_new_film"][k]["precision"] for k in NEW_KEYS])), 4); mm["mean_new_recall"] = round(float(np.mean([mm["per_new_film"][k]["recall"] for k in NEW_KEYS])), 4); mm["mean_new_false_triggers_per_min"] = round(float(np.mean([mm["per_new_film"][k]["false_triggers_per_min_nonref"] for k in NEW_KEYS])), 3)
    cem = {"important": {}, "benign": {}}
    for ev in IMPORTANT_EVENTS:
        det = 0
        for k, s in new_clips:
            pr = mlp_prob(clip_frames[k][(ev, s)][1]); det += int(pr[on:min(len(pr), on + 3)].max() >= thm)
        cem["important"][ev] = {"n_clips": len(new_clips), "detected": det, "recall": round(det / max(1, len(new_clips)), 4)}
    cem["important_macro_recall"] = round(float(np.mean([cem["important"][e]["recall"] for e in IMPORTANT_EVENTS])), 4)
    for ev in BENIGN_EVENTS:
        clip_ft = 0; flagged = 0; frames = 0
        for k, s in new_clips:
            pr = mlp_prob(clip_frames[k][(ev, s)][1]); hits = pr[on:on + 7] >= thm; flagged += int(hits.sum()); frames += len(hits); clip_ft += int(hits.any())
        cem["benign"][ev] = {"n_clips": len(new_clips), "clips_with_false_trigger": clip_ft, "false_trigger_rate": round(clip_ft / max(1, len(new_clips)), 4), "frames_flagged_fraction_in_motion_window": round(flagged / max(1, frames), 4)}
    mm["controlled_events"] = cem; mm["n_params"] = int(sum(p.numel() for p in mlp.parameters()))
    res["models"]["distilled_mlp_80"] = mm; res["controlled_events"]["distilled_mlp_80"] = cem
    log("MLP80 NEW " + json.dumps({k: mm[k] for k in ["mean_new_f1", "mean_new_precision", "mean_new_recall", "mean_new_false_triggers_per_min", "threshold"]}) + " synth_imp_recall " + str(cem["important_macro_recall"]))
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime"], check=False, timeout=300)
        import onnxruntime as ort; from onnxruntime.quantization import quantize_dynamic, QuantType
        mcpu = FrameMLP(); mcpu.load_state_dict(mlp.state_dict()); mcpu.eval(); dummy = torch.randn(1, 80)
        try: torch.onnx.export(mcpu, dummy, str(OUT / "frame_mlp80.onnx"), input_names=["features"], output_names=["prob"], opset_version=17, dynamo=False)
        except TypeError: torch.onnx.export(mcpu, dummy, str(OUT / "frame_mlp80.onnx"), input_names=["features"], output_names=["prob"], opset_version=17)
        quantize_dynamic(str(OUT / "frame_mlp80.onnx"), str(OUT / "frame_mlp80_int8.onnx"), weight_type=QuantType.QInt8)
        s32 = ort.InferenceSession(str(OUT / "frame_mlp80.onnx"), providers=["CPUExecutionProvider"]); s8 = ort.InferenceSession(str(OUT / "frame_mlp80_int8.onnx"), providers=["CPUExecutionProvider"]); xin = np.random.RandomState(0).randn(1, 80).astype(np.float32)
        par = s32.run(None, {"features": xin})[0].reshape(-1); torch_out = torch.sigmoid(mcpu(torch.tensor(xin))).numpy().reshape(-1); max_diff = float(np.abs(par - torch_out).max())
        for _ in range(10): s32.run(None, {"features": xin}); s8.run(None, {"features": xin})
        t0 = time.perf_counter()
        for _ in range(200): s32.run(None, {"features": xin})
        ms32 = 1000 * (time.perf_counter() - t0) / 200; t0 = time.perf_counter()
        for _ in range(200): s8.run(None, {"features": xin})
        ms8 = 1000 * (time.perf_counter() - t0) / 200
        torch.save(mcpu.state_dict(), OUT / "frame_mlp80.pt")
        mm["export"] = {"onnx_fp32_bytes": (OUT / "frame_mlp80.onnx").stat().st_size, "onnx_int8_dynamic_bytes": (OUT / "frame_mlp80_int8.onnx").stat().st_size, "onnx_cpu_ms_single_fp32": round(ms32, 4), "onnx_cpu_ms_single_int8": round(ms8, 4), "onnx_vs_torch_max_abs_diff": round(max_diff, 8), "state_fp32_bytes_estimate": int(mm["n_params"] * 4)}
        res["mlp_fixture"] = {"feature_names": S7_NAMES, "inputs": [[round(float(v), 6) for v in row] for row in Xd[:8]], "expected_prob": [round(float(v), 6) for v in mlp_prob(Xd[:8]).tolist()], "onnx_parity_max_abs_diff": round(max_diff, 8)}
    except Exception as e:
        import traceback; log("MLP EXPORT ERROR " + repr(e) + traceback.format_exc()[-800:]); mm["export_error"] = repr(e)
except Exception as e:
    import traceback; log("MLP80 ERROR " + repr(e) + traceback.format_exc()[-1000:]); res["mlp80_error"] = repr(e)
res["note_models"] = "HGB trained on OLD films only; threshold chosen on OLD data only; NEW films untouched during training/threshold selection. Synthetic controlled events are programmatic overlays/motions (not human/semantic annotations)."
sj("frame_s7.json", res)
log("FRAME PHASE DONE")
print("FINAL_FRAME=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("frame_*"))}))
