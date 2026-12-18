"""Stage-5 GPU tracking-only task (fixed fp16 input cast): YOLOS-tiny cross-domain +
YOLOS+CLIP appearance tracking proxies on 45s segments of the 3 open films.
Requires media already in /content/s5_work/media from s5_video_gpu.py. Outputs tracking_metrics.json."""
import gc, json, math, os, re, subprocess, sys, time
from collections import Counter
from pathlib import Path
import numpy as np
import torch

OUT = Path("/content/s5_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s5_work"); MEDIA = WORK / "media"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None

FILMS = {"bbb": {"title": "Big Buck Bunny", "path": MEDIA / "bbb.mp4", "url": "https://media.w3.org/2010/05/bunny/movie.mp4", "track_start": 300},
         "tos": {"title": "Tears of Steel", "path": MEDIA / "tos.mp4", "url": "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov", "track_start": 200},
         "ed": {"title": "Elephants Dream", "path": MEDIA / "ed.mp4", "url": "https://archive.org/download/ElephantsDream/ed_1024_512kb.mp4", "track_start": 240}}
try:
    import requests
    MEDIA.mkdir(parents=True, exist_ok=True)
    for key, info in FILMS.items():
        if not info["path"].exists() or info["path"].stat().st_size < 1_000_000:
            log("re-download " + key)
            with requests.get(info["url"], stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(info["path"], "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)

    import cv2
    from PIL import Image
    from scipy.optimize import linear_sum_assignment
    from transformers import AutoImageProcessor, AutoModelForObjectDetection, CLIPModel, CLIPProcessor
    yid = "hustvl/yolos-tiny"; cid = "openai/clip-vit-base-patch32"
    t0 = time.time(); yproc = AutoImageProcessor.from_pretrained(yid); ymodel = AutoModelForObjectDetection.from_pretrained(yid, torch_dtype=torch.float16).to("cuda").eval()
    cproc = CLIPProcessor.from_pretrained(cid); cmodel = CLIPModel.from_pretrained(cid, torch_dtype=torch.float16).to("cuda").eval(); load_s = time.time() - t0; log(f"models loaded {load_s:.1f}s")
    def to_cuda_half(inp):
        out = {}
        for k, v in inp.items():
            if hasattr(v, "to"):
                out[k] = v.to("cuda").half() if v.dtype.is_floating_point else v.to("cuda")
            else: out[k] = v
        return out
    def detect(pil, thr=0.35):
        inp = to_cuda_half(yproc(images=pil, return_tensors="pt"))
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
        inp = to_cuda_half(cproc(images=crops, return_tensors="pt"))
        with torch.no_grad(): f = cmodel.get_image_features(**inp)
        if hasattr(f, "pooler_output") and f.pooler_output is not None: f = f.pooler_output
        elif hasattr(f, "last_hidden_state"): f = f.last_hidden_state.mean(1)
        f = f.float(); f = f / f.norm(dim=-1, keepdim=True)
        return f.float().cpu().numpy()
    def iou(a, b):
        x1 = max(a[0], b[0]); y1 = max(a[1], b[1]); x2 = min(a[2], b[2]); y2 = min(a[3], b[3])
        inter = max(0, x2 - x1) * max(0, y2 - y1); aa = max(0, a[2] - a[0]) * max(0, a[3] - a[1]); bb = max(0, b[2] - b[0]) * max(0, b[3] - b[1])
        return inter / max(1e-9, aa + bb - inter)
    def iou_mat(A, B):
        if len(A) == 0 or len(B) == 0: return np.zeros((len(A), len(B)))
        return np.array([[iou(a, b) for b in B] for a in A])
    def make_tracker(kind):
        tracks = []; next_id = [1]
        def update(boxes, feats, frame):
            nonlocal tracks
            for tr in tracks:
                tr["pred"] = tr["box"] + tr["vel"] * (frame - tr["last_frame"]) if tr.get("vel") is not None else tr["box"]
            out = [None] * len(boxes)
            if kind == "iou":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 3]
                sim = iou_mat([tr["pred"] for tr in active], boxes); matched = set()
                for ti, bi in sorted([(t, b) for t in range(len(active)) for b in range(len(boxes)) if sim[t, b] > 0.3], key=lambda x: -sim[x[0], x[1]]):
                    if ti in matched or out[bi] is not None: continue
                    matched.add(ti); out[bi] = active[ti]; active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            elif kind == "kalman_iou":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 15]
                sim = iou_mat([tr["pred"] for tr in active], boxes); matched = set()
                for ti, bi in sorted([(t, b) for t in range(len(active)) for b in range(len(boxes)) if sim[t, b] > 0.25], key=lambda x: -sim[x[0], x[1]]):
                    if ti in matched or out[bi] is not None: continue
                    matched.add(ti); out[bi] = active[ti]; old = active[ti]["box"]
                    active[ti]["vel"] = (boxes[bi] - old) if active[ti].get("vel") is None else 0.5 * active[ti]["vel"] + 0.5 * (boxes[bi] - old)
                    active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
            elif kind == "appearance":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 12]; out2 = [None] * len(boxes)
                if active and len(feats):
                    sim = feats @ np.stack([tr["feat"] for tr in active], axis=1); matched = set()
                    for bi, ti in sorted([(b, t) for t in range(len(active)) for b in range(len(boxes)) if sim[b, t] > 0.80], key=lambda x: -sim[x[0], x[1]]):
                        if ti in matched or out2[bi] is not None: continue
                        matched.add(ti); out2[bi] = active[ti]; active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
                out = out2
            elif kind == "combined":
                active = [tr for tr in tracks if frame - tr["last_frame"] <= 12]; out2 = [None] * len(boxes); matched = set()
                if active and len(boxes):
                    iom = iou_mat([tr["pred"] for tr in active], boxes)
                    app = feats @ np.stack([tr["feat"] for tr in active], axis=1) if len(feats) else np.zeros((len(boxes), len(active)))
                    cand = []
                    for ti in range(len(active)):
                        for bi in range(len(boxes)):
                            if iom[ti, bi] >= 0.15 or app[bi, ti] >= 0.78:
                                cand.append((0.6 * iom[ti, bi] + 0.4 * max(0.0, app[bi, ti]), ti, bi))
                    for cost, ti, bi in sorted(cand, key=lambda x: -x[0]):
                        if ti in matched or out2[bi] is not None: continue
                        matched.add(ti); out2[bi] = active[ti]; old = active[ti]["box"]
                        active[ti]["vel"] = (boxes[bi] - old) if active[ti].get("vel") is None else 0.5 * active[ti]["vel"] + 0.5 * (boxes[bi] - old)
                        active[ti]["box"] = boxes[bi]; active[ti]["feat"] = feats[bi]; active[ti]["last_frame"] = frame
                out = out2
            for bi, tr in enumerate(out):
                if tr is None:
                    tr = {"id": next_id[0], "box": boxes[bi], "feat": feats[bi], "vel": None, "last_frame": frame}; next_id[0] += 1; tracks.append(tr)
            maxage = {"iou": 3, "kalman_iou": 15, "appearance": 12, "combined": 12}[kind]
            tracks = [tr for tr in tracks if frame - tr["last_frame"] <= maxage]
            return out
        return update
    # cross-domain detection behavior
    cross = {}
    for key, info in FILMS.items():
        cap = cv2.VideoCapture(str(info["path"])); fps = cap.get(cv2.CAP_PROP_FPS); nfr = int(cap.get(cv2.CAP_PROP_FRAME_COUNT))
        times = np.linspace(0, max(0, nfr / fps - 2), 24); dets_counts = []; person_counts = []; labels_all = []; scores_all = []; lat = []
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
                      "note": "COCO label IDs (1=person); NO film-domain human GT for class correctness"}
    tracking = {}
    for key, info in FILMS.items():
        segdir = WORK / f"frames_{key}"; segdir.mkdir(exist_ok=True); start = info["track_start"]; dur = 45
        if not list(segdir.glob("*.jpg")):
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", str(start), "-t", str(dur), "-i", str(info["path"]), "-vf", "fps=4", "-q:v", "4", str(segdir / "f_%04d.jpg")], check=True)
        files = sorted(segdir.glob("*.jpg")); trackers = {k: make_tracker(k) for k in ["iou", "kalman_iou", "appearance", "combined"]}
        tracker_outputs = {k: [] for k in trackers}; det_time = []; app_time = []; n_dets = []; n_person = []
        ref_tracks = []; ref_next = [1]; ref_hist = {}; frame_dets = []
        for fi, fpath in enumerate(files):
            pil = Image.open(fpath).convert("RGB")
            torch.cuda.synchronize(); t0 = time.time(); boxes, scores, labels = detect(pil, 0.35); torch.cuda.synchronize(); dt_det = time.time() - t0
            keep = [i for i in range(len(boxes)) if (boxes[i][2] - boxes[i][0]) >= 8 and (boxes[i][3] - boxes[i][1]) >= 8]
            boxes = boxes[keep]; scores = scores[keep]; labels = labels[keep]
            torch.cuda.synchronize(); t1 = time.time(); feats = clip_feats(pil, boxes); torch.cuda.synchronize(); dt_app = time.time() - t1
            det_time.append(dt_det); app_time.append(dt_app); n_dets.append(len(boxes)); n_person.append(int(np.sum(labels == 1)))
            frame_dets.append({"boxes": boxes, "scores": scores, "labels": labels, "feats": feats})
            for kind, fn in trackers.items(): tracker_outputs[kind].append([tr["id"] if tr is not None else None for tr in fn(boxes, feats, fi)])
            hc = [i for i in range(len(boxes)) if scores[i] >= 0.65]
            active = [tr for tr in ref_tracks if fi - tr["last"] <= 12]; assigned = {}
            if hc and active:
                iom = iou_mat([boxes[i] for i in hc], [tr["box"] for tr in active])  # (hc, active)
                app = feats[hc] @ np.stack([tr["feat"] for tr in active], axis=1) if len(feats) else np.zeros((len(hc), len(active)))
                rows, cols = linear_sum_assignment(-iom - 0.5 * app)
                for r, c in zip(rows, cols):
                    if iom[r, c] >= 0.1 or app[r, c] >= 0.78:
                        tr = active[c]; tr["box"] = boxes[hc[r]]; tr["feat"] = feats[hc[r]]; tr["last"] = fi; assigned[hc[r]] = tr["id"]
            for i in hc:
                if i not in assigned:
                    tr = {"id": ref_next[0], "box": boxes[i], "feat": feats[i], "last": fi, "born": fi}; ref_next[0] += 1; ref_tracks.append(tr); assigned[i] = tr["id"]
            ref_hist[fi] = assigned
            if fi % 40 == 0: log(f"tracking {key} {fi+1}/{len(files)} dets={len(boxes)}")
        T = len(files); seg_out = {}
        for kind in trackers:
            outs = tracker_outputs[kind]; co = {}; tot_tr = 0; tot_ref = 0; seq_ref = {}
            for fi in range(T):
                boxes = frame_dets[fi]["boxes"]; tids = outs[fi]; tot_tr += sum(1 for t in tids if t is not None)
                ref_ids_here = ref_hist[fi]; tot_ref += len(ref_ids_here); used = set()
                for ri, rid in ref_ids_here.items():
                    best = None; best_iou = 0.5
                    for ti in range(len(boxes)):
                        if tids[ti] is None or ti in used: continue
                        v = iou(boxes[ri], boxes[ti])
                        if v > best_iou: best_iou = v; best = ti
                    if best is not None:
                        used.add(best); tid = tids[best]; co[(tid, rid)] = co.get((tid, rid), 0) + 1
                        seq_ref.setdefault(rid, []).append((fi, tid))
            if co:
                tids_u = sorted({a for a, b in co}); rids_u = sorted({b for a, b in co}); cmat = np.zeros((len(tids_u), len(rids_u)))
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
            seg_out[kind] = {"proxy_idf1": round(float(idf1), 4) if idf1 is not None else None, "id_switches": idsw,
                              "n_ref_tracks": len(set(r for (_, r) in co)) if co else 0, "reentry_events": reentry_total,
                              "reentry_same_id_rate": round(reentry_same / reentry_total, 4) if reentry_total else None,
                              "tracker_detections": tot_tr, "ref_detections": tot_ref}
        seg_out["_timing"] = {"frames": T, "detections_per_frame_mean": round(float(np.mean(n_dets)), 2), "person_det_per_frame_mean": round(float(np.mean(n_person)), 2),
                               "yolos_ms_mean": round(1000 * float(np.mean(det_time)), 2), "yolos_ms_p95": round(1000 * float(np.percentile(det_time, 95)), 2),
                               "clip_crop_feature_ms_per_frame_mean": round(1000 * float(np.mean(app_time)), 3),
                               "clip_crop_feature_ms_per_detection_mean": round(1000 * float(np.sum(app_time) / max(1, sum(n_dets))), 3),
                               "total_perception_plus_tracker_ms_mean_estimate": round(1000 * (float(np.mean(det_time)) + float(np.mean(app_time))) + 1.5, 2),
                               "note": "appearance feature extraction cost included; tracker update microsecond-scale not separately timed; T4 GPU"}
        seg_out["_reference_note"] = "proxy metrics vs machine-assisted pseudo-GT (high-confidence YOLOS score>=0.65 linked by Hungarian IoU+CLIP); NOT human-annotated tracking GT; 45s segments at 4fps"
        tracking[key] = seg_out
        log(f"tracking {key} done frames={T} dets={np.mean(n_dets):.1f}")
    import hashlib
    media_hashes = {}
    for key, info in FILMS.items():
        try:
            h = hashlib.sha256()
            with open(info["path"], "rb") as f:
                for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
            media_hashes[key] = {"sha256": h.hexdigest(), "bytes": info["path"].stat().st_size}
        except Exception as e: media_hashes[key] = {"error": repr(e)}
    sj("tracking_metrics.json", {"cross_domain_yolos": cross, "tracking_segments": tracking, "model_load_s": round(load_s, 1), "media_hashes": media_hashes})
    log("DONE tracking")
except Exception as e:
    import traceback; log("TRACK ERROR " + repr(e) + traceback.format_exc()[-1800:]); cleanup()
print("FINAL_TRACK=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("tracking*"))}, ensure_ascii=False))
