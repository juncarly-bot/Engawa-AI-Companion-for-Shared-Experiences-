"""Stage-5 GPU Task A (T4): real open-license film mini-GT pipeline.
Downloads 3 CC/public-domain films ephemerally (no raw media committed), extracts audio,
runs real-video change/adaptive-frame metrics vs machine-assisted ffmpeg scene reference,
YOLOS-tiny cross-domain detection, and YOLOS+CLIP appearance tracking proxies on 45s segments.
All outputs written to /content/s5_outputs for immediate download."""
import json, math, os, re, subprocess, sys, time
from collections import Counter
from pathlib import Path
import numpy as np
import torch, requests

OUT = Path("/content/s5_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s5_work"); WORK.mkdir(exist_ok=True)
MEDIA = WORK / "media"; MEDIA.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if False else None

FILMS = {
    "bbb": {"title": "Big Buck Bunny", "url": "https://media.w3.org/2010/05/bunny/movie.mp4", "license": "CC-BY-3.0 (Blender Foundation)", "type": "3D animation", "track_start": 300},
    "tos": {"title": "Tears of Steel", "url": "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "license": "CC-BY-3.0 (Blender Foundation / Mango)", "type": "live-action sci-fi", "track_start": 200},
    "ed": {"title": "Elephants Dream", "url": "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "license": "CC-BY-2.5 (Orange Open Movie Project)", "type": "3D surreal animation", "track_start": 240},
}
def download(url, path):
    if path.exists() and path.stat().st_size > 1_000_000: return path.stat().st_size
    t0 = time.time(); log("download " + url)
    with requests.get(url, stream=True, timeout=180) as r:
        r.raise_for_status()
        with open(path, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
    log(f"downloaded {path.stat().st_size} B in {time.time()-t0:.1f}s"); return path.stat().st_size

def probe(path):
    import cv2
    cap = cv2.VideoCapture(str(path)); fps = cap.get(cv2.CAP_PROP_FPS); n = cap.get(cv2.CAP_PROP_FRAME_COUNT)
    w = int(cap.get(cv2.CAP_PROP_FRAME_WIDTH)); h = int(cap.get(cv2.CAP_PROP_FRAME_HEIGHT)); cap.release()
    return {"fps": round(float(fps), 3), "frames": int(n), "duration_s": round(float(n / fps), 2) if fps else None, "width": w, "height": h}

def extract_audio(video, wav):
    if wav.exists() and wav.stat().st_size > 100000: return
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(video), "-vn", "-ac", "1", "-ar", "16000", str(wav)], check=True)

def ffmpeg_scene_times(video, thr=0.25, fps=2):
    cmd = ["ffmpeg", "-hide_banner", "-i", str(video), "-filter:v", f"fps={fps},select='gt(scene,{thr})',showinfo", "-an", "-f", "null", "-"]
    p = subprocess.run(cmd, capture_output=True, text=True, errors="ignore")
    times = [float(x) for x in re.findall(r"pts_time:([0-9]+\.?[0-9]*)", p.stderr)]
    return sorted(set(round(t, 2) for t in times))

def frames_ffmpeg(video, W=160, H=90, fps=2):
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video), "-vf", f"fps={fps},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE)
    nbytes = W * H * 3; frames = []
    while True:
        buf = p.stdout.read(nbytes)
        if len(buf) < nbytes: break
        frames.append(np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).astype(np.float32) / 255.0)
    p.wait()
    return np.stack(frames) if frames else np.zeros((0, H, W, 3), dtype=np.float32)

def dhash(img, size=8):
    g = img.mean(axis=2)
    im = np.asarray(torch.nn.functional.interpolate(torch.tensor(g)[None, None], size=(size, size + 1), mode="bilinear", align_corners=False)[0, 0])
    bits = (im[:, 1:] > im[:, :-1]).flatten()
    v = 0
    for b in bits: v = (v << 1) | int(b)
    return v

def scene_metrics(frames, fps=2):
    T = len(frames); gm = np.zeros(T); rm = np.zeros(T); pm = np.zeros(T); dh = np.zeros(T)
    prev_d = None
    for t in range(1, T):
        prev, cur = frames[t - 1], frames[t]
        diff = np.mean(np.abs(cur - prev), axis=2)
        gm[t] = float(np.mean(diff))
        H, W = diff.shape; cells = []
        for gy in range(8):
            for gx in range(8):
                cells.append(float(np.mean(diff[gy * H // 8:(gy + 1) * H // 8, gx * W // 8:(gx + 1) * W // 8])))
        rm[t] = max(cells)
        best = 1e9
        for sh in range(-3, 4):
            if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
            else: a = prev[:, :sh]; b = cur[:, -sh:]
            if a.shape != b.shape or a.size == 0: continue
            best = min(best, float(np.mean(np.abs(a - b))))
        pm[t] = best
        d = dhash(cur)
        if prev_d is not None: dh[t] = bin(d ^ prev_d).count("1")
        prev_d = d
    return {"global_mae": gm, "region_max_cell": rm, "pan_comp_mae": pm, "dhash_hamming": dh}

def eval_threshold(scores, ref_idx, thr, T, tol=1):
    pred = scores >= thr
    ref = np.zeros(T, dtype=bool)
    for r in ref_idx:
        if 0 <= r < T: ref[r] = True
    tp = int(np.sum(pred & ref)); fp = int(np.sum(pred & ~ref)); fn = int(np.sum(~pred & ref))
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    ref_events = [r for r in ref_idx if 0 <= r < T]
    captured = 0
    for r in ref_events:
        if pred[max(0, r - tol):min(T, r + tol + 1)].any(): captured += 1
    dur_min = T / 2.0 / 60.0
    return {"threshold": round(float(thr), 5), "precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4),
            "tp": tp, "fp": fp, "fn": fn, "selected_fraction": round(float(np.mean(pred)), 4),
            "event_recall_within_1sample": round(captured / max(1, len(ref_events)), 4), "n_ref_events": len(ref_events),
            "false_triggers_per_min_nonref": round(fp / max(1e-9, dur_min), 3), "predicted_triggers_per_min": round(float(np.sum(pred)) / max(1e-9, dur_min), 3)}

def calibrate(scores, ref_idx, T):
    cands = np.unique(np.quantile(scores[1:], np.linspace(0.80, 0.999, 80))) if len(scores) > 1 else [0.1]
    best = None
    for thr in cands:
        e = eval_threshold(scores, ref_idx, thr, T)
        if best is None or e["f1"] > best["f1"]: best = e
    return best

# ---------------- Task A0/A1 media + scene/adaptive ----------------
video_out = {"films": {}, "reference_note": "ffmpeg scene>0.25 at 2fps used as machine-assisted reference, NOT human-annotated ground truth"}
film_paths = {}
for key, info in FILMS.items():
    path = MEDIA / f"{key}.mp4"
    download(info["url"], path)
    film_paths[key] = path
    film_paths[key + "_wav"] = MEDIA / f"{key}.wav"
try:
    media_info = {"films": {}, "source_note": "raw media ephemeral in /content; only metadata/derived metrics saved; not committed"}
    for key in FILMS:
        path = film_paths[key]; wav = film_paths[key + "_wav"]
        pinfo = probe(path); extract_audio(path, wav)
        media_info["films"][key] = {**pinfo, **{k: v for k, v in FILMS[key].items() if k != "track_start"}, "wav_bytes": wav.stat().st_size}
    sj("media_info.json", media_info)
except Exception as e:
    import traceback; log("MEDIA ERROR " + repr(e) + traceback.format_exc()[-1200:])

try:
    scene = {}
    all_metrics = {}
    for key in FILMS:
        t0 = time.time()
        frames = frames_ffmpeg(film_paths[key], fps=2)
        ref_times = ffmpeg_scene_times(film_paths[key], thr=0.25, fps=2)
        ref_idx = [int(round(t * 2)) for t in ref_times]
        metrics = scene_metrics(frames, fps=2)
        all_metrics[key] = {"metrics": {k: v.tolist() for k, v in metrics.items()}, "ref_idx": ref_idx, "n_frames": int(len(frames))}
        scene[key] = {"n_sampled_frames": int(len(frames)), "n_ref_cuts": len(ref_idx), "ref_cut_times": ref_times[:200], "duration_min": round(len(frames) / 2 / 60, 2),
                      "elapsed_s": round(time.time() - t0, 1)}
        log(f"scene metrics {key} frames={len(frames)} ref_cuts={len(ref_idx)} {time.time()-t0:.1f}s")
    # calibrate on bbb, evaluate across films
    metrics_names = ["global_mae", "region_max_cell", "pan_comp_mae", "dhash_hamming"]
    calibrated = {}
    for m in metrics_names:
        if m == "dhash_hamming":
            best = None
            for thr in [4, 6, 8, 10, 12, 16, 20]:
                e = eval_threshold(np.array(all_metrics["bbb"]["metrics"][m]), all_metrics["bbb"]["ref_idx"], thr, all_metrics["bbb"]["n_frames"])
                if best is None or e["f1"] > best["f1"]: best = e
        else:
            best = calibrate(np.array(all_metrics["bbb"]["metrics"][m]), all_metrics["bbb"]["ref_idx"], all_metrics["bbb"]["n_frames"])
        calibrated[m] = {"aaa_bbb_calibration": best, "per_film": {}}
        for key in FILMS:
            e = eval_threshold(np.array(all_metrics[key]["metrics"][m]), all_metrics[key]["ref_idx"], best["threshold"], all_metrics[key]["n_frames"])
            calibrated[m]["per_film"][key] = e
    # adaptive selection using region_max_cell threshold calibrated on bbb (capture event within ±1 sample), compare Stage3 synthetic 10.4%
    thr_sel = calibrated["region_max_cell"]["aaa_bbb_calibration"]["threshold"]
    adaptive = {}
    for key in FILMS:
        e = eval_threshold(np.array(all_metrics[key]["metrics"]["region_max_cell"]), all_metrics[key]["ref_idx"], thr_sel, all_metrics[key]["n_frames"])
        adaptive[key] = {k: e[k] for k in ("threshold", "selected_fraction", "event_recall_within_1sample", "n_ref_events", "false_triggers_per_min_nonref", "predicted_triggers_per_min", "precision", "recall", "f1")}
    video_out["scene_additional"] = scene; video_out["threshold_results"] = calibrated; video_out["adaptive_selection_region"] = adaptive
    video_out["comparison_to_synthetic_stage3"] = {"synthetic_selected_fraction": 0.1042, "synthetic_region_f1": 0.937, "note": "synthetic 10.4% selection from Stage3 160x90 procedural frames; real-film rates measured here"}
    sj("video_scene_metrics.json", video_out)
    (OUT / "video_scene_arrays.npz").write_bytes(b"") if False else None
    np.savez_compressed(OUT / "video_scene_signals.npz", **{f"{k}_{m}": np.array(all_metrics[k]["metrics"][m], dtype=np.float32) for k in FILMS for m in metrics_names},
                       **{f"{k}_ref": np.array(all_metrics[k]["ref_idx"], dtype=np.int32) for k in FILMS})
    log("DONE scene/adaptive")
except Exception as e:
    import traceback; log("SCENE ERROR " + repr(e) + traceback.format_exc()[-1500:])

# ---------------- Task A2 YOLOS cross-domain + CLIP appearance tracking proxy ----------------
try:
    import gc, cv2
    from PIL import Image
    from scipy.optimize import linear_sum_assignment
    from transformers import AutoImageProcessor, AutoModelForObjectDetection, CLIPModel, CLIPProcessor
    torch.cuda.empty_cache()
    yid = "hustvl/yolos-tiny"; cid = "openai/clip-vit-base-patch32"
    yproc = AutoImageProcessor.from_pretrained(yid); ymodel = AutoModelForObjectDetection.from_pretrained(yid, torch_dtype=torch.float16).to("cuda").eval()
    cproc = CLIPProcessor.from_pretrained(cid); cmodel = CLIPModel.from_pretrained(cid, torch_dtype=torch.float16).to("cuda").eval()
    def detect(pil, thr=0.35):
        inp = yproc(images=pil, return_tensors="pt"); inp = {k: v.to("cuda") for k, v in inp.items() if hasattr(v, "to")}
        with torch.no_grad(): out = ymodel(**inp)
        res = yproc.post_process_object_detection(out, threshold=thr, target_sizes=torch.tensor([pil.size[::-1]]))[0]
        return res["boxes"].float().cpu().numpy(), res["scores"].float().cpu().numpy(), res["labels"].int().cpu().numpy()
    def clip_feats(pil, boxes):
        if len(boxes) == 0: return np.zeros((0, 512), dtype=np.float32)
        W, H = pil.size; crops = []
        for b in boxes:
            x1, y1, x2, y2 = [int(max(0, min(W - 1, v))) for v in b[:4]]
            if x2 - x1 < 4 or y2 - y1 < 4: x2 = min(W, x1 + 8); y2 = min(H, y1 + 8)
            crops.append(pil.crop((x1, y1, max(x1 + 2, x2), max(y1 + 2, y2))).resize((224, 224)))
        inp = cproc(images=crops, return_tensors="pt"); inp = {k: v.to("cuda") for k, v in inp.items() if hasattr(v, "to")}
        with torch.no_grad(): f = cmodel.get_image_features(**inp)
        f = f / f.norm(dim=-1, keepdim=True)
        return f.float().cpu().numpy()
    def iou(a, b):
        x1 = max(a[0], b[0]); y1 = max(a[1], b[1]); x2 = min(a[2], b[2]); y2 = min(a[3], b[3])
        inter = max(0, x2 - x1) * max(0, y2 - y1); aa = max(0, a[2] - a[0]) * max(0, a[3] - a[1]); bb = max(0, b[2] - b[0]) * max(0, b[3] - b[1])
        return inter / max(1e-9, aa + bb - inter)
    def iou_mat(A, B):
        if len(A) == 0 or len(B) == 0: return np.zeros((len(A), len(B)))
        return np.array([[iou(a, b) for b in B] for a in A])
    def make_tracker(kind):
        tracks = []  # dict id, box, feat, vel, last_frame
        next_id = [1]
        def update(boxes, feats, frame, thr=0.35):
            nonlocal tracks
            # predict all
            for tr in tracks:
                if tr.get("vel") is not None:
                    tr["pred"] = tr["box"] + tr["vel"] * (frame - tr["last_frame"])
                else:
                    tr["pred"] = tr["box"]
            if kind == "iou":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 3]
                sim = iou_mat([tr["pred"] for tr in active], boxes); matched_t = set(); out = [None] * len(boxes)
                for ti, bi in sorted([(t, b) for t in range(len(active)) for b in range(len(boxes)) if sim[t, b] > 0.3], key=lambda x: -sim[x[0], x[1]]):
                    if ti in matched_t or out[bi] is not None: continue
                    matched_t.add(ti); out[bi] = active[ti]; active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            elif kind == "kalman_iou":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 15]
                sim = iou_mat([tr["pred"] for tr in active], boxes); matched_t = set(); out = [None] * len(boxes)
                for ti, bi in sorted([(t, b) for t in range(len(active)) for b in range(len(boxes)) if sim[t, b] > 0.25], key=lambda x: -sim[x[0], x[1]]):
                    if ti in matched_t or out[bi] is not None: continue
                    matched_t.add(ti); out[bi] = active[ti]
                    old = active[ti]["box"]; active[ti]["vel"] = (boxes[bi] - old) if active[ti].get("vel") is None else 0.5 * active[ti]["vel"] + 0.5 * (boxes[bi] - old)
                    active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            elif kind == "appearance":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 12]
                out = [None] * len(boxes)
                if active and len(feats):
                    sim = feats @ np.stack([tr["feat"] for tr in active], axis=1)
                    for ti, bi in sorted([(t, b) for t in range(len(active)) for b in range(len(boxes)) if sim[b, t] > 0.80], key=lambda x: -sim[x[1], x[0]]):
                        if ti in {id(out[o]) for o in out if o is not None} or out[bi] is not None: continue
                        out[bi] = active[ti]; active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            elif kind == "combined":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 12]
                out = [None] * len(boxes); matched = set()
                if active and len(boxes):
                    iom = iou_mat([tr["pred"] for tr in active], boxes)
                    app = feats @ np.stack([tr["feat"] for tr in active], axis=1) if len(feats) else np.zeros((len(boxes), len(active)))
                    cand = []
                    for ti in range(len(active)):
                        for bi in range(len(boxes)):
                            if iom[ti, bi] >= 0.15 or app[bi, ti] >= 0.78:
                                cost = 0.6 * iom[ti, bi] + 0.4 * max(0.0, app[bi, ti])
                                cand.append((cost, ti, bi))
                    for cost, ti, bi in sorted(cand, key=lambda x: -x[0]):
                        if ti in matched or out[bi] is not None: continue
                        matched.add(ti); out[bi] = active[ti]
                        old = active[ti]["box"]
                        active[ti]["vel"] = (boxes[bi] - old) if active[ti].get("vel") is None else 0.5 * active[ti]["vel"] + 0.5 * (boxes[bi] - old)
                        active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            for bi, tr in enumerate(out):
                if tr is None:
                    tr = {"id": next_id[0], "box": boxes[bi], "feat": feats[bi], "vel": None, "last_frame": frame, "born": frame}
                    next_id[0] += 1; tracks.append(tr)
            # prune old
            maxage = {"iou": 3, "kalman_iou": 15, "appearance": 12, "combined": 12}[kind]
            tracks = [tr for tr in tracks if frame - tr["last_frame"] <= maxage]
            return out
        return update
    # cross-domain detection behavior (24 frames/film)
    cross = {}
    for key in FILMS:
        cap = cv2.VideoCapture(str(film_paths[key])); fps = cap.get(cv2.CAP_PROP_FPS); nfr = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
        times = np.linspace(0, max(0, nfr / fps - 2), 24)
        dets_counts = []; person_counts = []; labels_all = []; scores_all = []; lat = []
        for tt in times:
            cap.set(cv2.CAP_PROP_POS_MSEC, float(tt) * 1000); ok, frame = cap.read()
            if not ok: continue
            pil = Image.fromarray(frame[:, :, ::-1])
            torch.cuda.synchronize(); t0 = time.time(); boxes, scores, labels = detect(pil, 0.35); torch.cuda.synchronize(); lat.append(time.time() - t0)
            dets_counts.append(len(labels)); person_counts.append(int(np.sum(labels == 1))); labels_all.extend(labels.tolist()); scores_all.extend(scores.tolist())
        cap.release()
        cross[key] = {"n_frames": len(lat), "mean_detections_per_frame": round(float(np.mean(dets_counts)), 2) if dets_counts else None,
                      "mean_person_detections_per_frame": round(float(np.mean(person_counts)), 2) if person_counts else None,
                      "person_frames_fraction": round(float(np.mean([p > 0 for p in person_counts])), 3) if person_counts else None,
                      "top5_label_ids": [int(x) for x, _ in Counter(labels_all).most_common(5)] if labels_all else [],
                      "mean_confidence": round(float(np.mean(scores_all)), 3) if scores_all else None,
                      "latency_ms_mean": round(1000 * float(np.mean(lat)), 2) if lat else None,
                      "note": "COCO label IDs (1=person); no film-domain human GT for class correctness"}
    # tracking 45s segment @4fps
    tracking = {}
    for key, info in FILMS.items():
        segdir = WORK / f"frames_{key}"; segdir.mkdir(exist_ok=True)
        start = info["track_start"]; dur = 45
        if not any(segdir.glob("*.jpg")):
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", str(start), "-t", str(dur), "-i", str(film_paths[key]), "-vf", "fps=4", "-q:v", "4", str(segdir / "f_%04d.jpg")], check=True)
        files = sorted(segdir.glob("*.jpg"))
        trackers = {k: make_tracker(k) for k in ["iou", "kalman_iou", "appearance", "combined"]}
        tracker_outputs = {k: [] for k in trackers}
        det_time = []; app_time = []; total_time = []; n_dets = []; n_person = []
        # reference pseudo-GT tracks from high-conf detections, offline online Hungarian with gap 12
        ref_tracks = []; ref_next = [1]; ref_active_frames = []; ref_hist = {}  # det index -> ref id per frame
        frame_dets = []
        for fi, fpath in enumerate(files):
            pil = Image.open(fpath).convert("RGB")
            torch.cuda.synchronize(); t0 = time.time(); boxes, scores, labels = detect(pil, 0.35); torch.cuda.synchronize(); dt_det = time.time() - t0
            # filter tiny boxes
            keep = [i for i in range(len(boxes)) if (boxes[i][2] - boxes[i][0]) >= 8 and (boxes[i][3] - boxes[i][1]) >= 8]
            boxes = boxes[keep]; scores = scores[keep]; labels = labels[keep]
            torch.cuda.synchronize(); t1 = time.time(); feats = clip_feats(pil, boxes); torch.cuda.synchronize(); dt_app = time.time() - t1
            det_time.append(dt_det); app_time.append(dt_app); n_dets.append(len(boxes)); n_person.append(int(np.sum(labels == 1)))
            frame_dets.append({"boxes": boxes, "scores": scores, "labels": labels, "feats": feats})
            for kind, fn in trackers.items():
                out = fn(boxes, feats, fi); tracker_outputs[kind].append([tr["id"] if tr is not None else None for tr in out])
            # reference update using high-conf detections and Hungarian
            hc = [i for i in range(len(boxes)) if scores[i] >= 0.65]
            active = [tr for tr in ref_tracks if fi - tr["last"] <= 12]
            assigned = {}
            if hc and active:
                iom = iou_mat([tr["box"] for tr in active], boxes[hc])
                app = feats[hc] @ np.stack([tr["feat"] for tr in active], axis=1) if len(feats) else np.zeros((len(hc), len(active)))
                cost = -iom - 0.5 * app
                rows, cols = linear_sum_assignment(cost)
                for r, c in zip(rows, cols):
                    if iom[c, r] >= 0.1 or app[r, c] >= 0.78:
                        tr = active[c]; tr["box"] = boxes[hc[r]]; tr["feat"] = feats[hc[r]]; tr["last"] = fi; assigned[hc[r]] = tr["id"]
            for i in hc:
                if i not in assigned:
                    tr = {"id": ref_next[0], "box": boxes[i], "feat": feats[i], "last": fi, "born": fi, "seen": [fi]}
                    ref_next[0] += 1; ref_tracks.append(tr); assigned[i] = tr["id"]
            for tr in ref_tracks:
                if tr["last"] == fi: tr["seen"].append(fi)
            ref_hist[fi] = assigned
        T = len(files)
        # pseudo-GT evaluation for each tracker
        for kind in trackers:
            outs = tracker_outputs[kind]
            # build matched pairs per frame between tracker ids and ref ids using max IoU >=0.5
            co = {}
            tot_tr = 0; tot_ref = 0; seq_ref = {}
            for fi in range(T):
                boxes = frame_dets[fi]["boxes"]; tids = outs[fi]
                tot_tr += sum(1 for t in tids if t is not None)
                ref_ids_here = ref_hist[fi]; tot_ref += len(ref_ids_here)
                used = set()
                for ri, rid in ref_ids_here.items():
                    best = None; best_iou = 0.5
                    for ti in range(len(boxes)):
                        if tids[ti] is None or ti in used: continue
                        v = iou(boxes[ri], boxes[ti])
                        if v > best_iou: best_iou = v; best = ti
                    if best is not None:
                        used.add(best); tid = tids[best]
                        co[(tid, rid)] = co.get((tid, rid), 0) + 1
                        seq_ref.setdefault(rid, []).append((fi, tid))
            if co:
                tids_u = sorted({a for a, b in co}); rids_u = sorted({b for a, b in co})
                cmat = np.zeros((len(tids_u), len(rids_u)))
                for (tid, rid), c in co.items(): cmat[tids_u.index(tid), rids_u.index(rid)] = c
                rr, cc = linear_sum_assignment(-cmat); idtp = int(cmat[rr, cc].sum())
            else: idtp = 0
            idf1 = 2 * idtp / max(1, 2 * idtp + (tot_tr - idtp) + (tot_ref - idtp)) if tot_ref + tot_tr else None
            idsw = 0; reentry_total = 0; reentry_same = 0
            for rid, seq in seq_ref.items():
                ids = [t for _, t in seq]; idsw += sum(1 for i in range(1, len(ids)) if ids[i] != ids[i - 1])
                frames_s = [f for f, _ in seq]
                for i in range(1, len(frames_s)):
                    if frames_s[i] - frames_s[i - 1] >= 5:
                        reentry_total += 1; reentry_same += int(ids[i] == ids[i - 1])
            tracking[kind] = {"proxy_idf1": round(float(idf1), 4) if idf1 is not None else None, "id_switches": idsw, "n_ref_tracks": len(set(r for (_, r) in co)) if co else 0,
                              "reentry_events": reentry_total, "reentry_same_id_rate": round(reentry_same / reentry_total, 4) if reentry_total else None,
                              "tracker_detections": tot_tr, "ref_detections": tot_ref}
        tracking["_timing"] = {"frames": T, "detections_per_frame_mean": round(float(np.mean(n_dets)), 2), "person_det_per_frame_mean": round(float(np.mean(n_person)), 2),
                               "yolos_ms_mean": round(1000 * float(np.mean(det_time)), 2), "yolos_ms_p95": round(1000 * float(np.percentile(det_time, 95)), 2),
                               "clip_crop_feature_ms_per_frame_mean": round(1000 * float(np.mean(app_time)), 3),
                               "clip_crop_feature_ms_per_detection_mean": round(1000 * float(np.sum(app_time) / max(1, sum(n_dets))), 3),
                               "total_perception_plus_tracker_ms_mean_estimate": round(1000 * (float(np.mean(det_time)) + float(np.mean(app_time))) + 1.5, 2),
                               "note": "appearance feature extraction cost included; tracker update is microsecond-scale not separately timed; T4 GPU"}
        tracking["_reference_note"] = "proxy metrics vs machine-assisted pseudo-GT (high-confidence YOLOS detections score>=0.65 linked by Hungarian IoU+CLIP); NOT human-annotated tracking ground truth; clips are 45s segments at 4fps"
        log(f"tracking {key} done frames={T} dets={np.mean(n_dets):.1f}")
    sj("tracking_metrics.json", {"cross_domain_yolos": cross, "tracking_segments": tracking})
    log("DONE tracking")
except Exception as e:
    import traceback; log("TRACK ERROR " + repr(e) + traceback.format_exc()[-1800:])
log("VIDEO SCRIPT FINISHED")
print("FINAL_VIDEO=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}, ensure_ascii=False))
