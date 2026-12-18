"""Stage-7 Phase 2C (T4): fine-tune YOLO11s on MOT17 train sequences (02,04,05,09,10,13; every 2nd frame) to fix the detector bottleneck.
Held-out NEW independent test MOT17-11-FRCNN is excluded from training. Weights COCO-pretrained yolo11s.pt; Ultralytics AGPL-3.0 (research use).
Outputs -> /content/s7_outputs : s7_yolo11s_mot17_best.pt, yolo_ft_train_metrics.json
"""
import json, os, random, shutil, sys, time
from pathlib import Path
from collections import defaultdict
WORK = Path("/content/s7_work"); OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
ROOT = WORK / "mot17" / "train"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
TRAIN_SEQS = ["MOT17-02-FRCNN", "MOT17-04-FRCNN", "MOT17-05-FRCNN", "MOT17-09-FRCNN", "MOT17-10-FRCNN", "MOT17-13-FRCNN"]
TEST_SEQ = "MOT17-11-FRCNN"
DS = WORK / "yolo_ds"
for sub in ["images/train", "images/val", "labels/train", "labels/val"]: (DS / sub).mkdir(parents=True, exist_ok=True)

def load_gt(seq):
    out = defaultdict(list); p = ROOT / seq / "gt" / "gt.txt"
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 8: continue
        fr = int(float(c[0])); x, y, w, h = [float(v) for v in c[2:6]]; conf = float(c[6]); cls = int(float(c[7]))
        if cls != 1 or conf <= 0 or w <= 1 or h <= 1: continue
        out[fr].append((x, y, w, h))
    return out

t0 = time.time(); n_train = n_val = 0; n_boxes_train = 0
for seq in TRAIN_SEQS:
    gt = load_gt(seq); frames_dir = ROOT / seq / "img1"
    avail = sorted(int(p.stem) for p in frames_dir.glob("*.jpg"))
    if not avail: log(f"WARN no images for {seq}"); continue
    for fr in avail:
        if fr % 2 != 1: continue  # every 2nd frame (odd frames)
        is_val = (seq == "MOT17-13-FRCNN" and fr % 16 == 1)
        split = "val" if is_val else "train"
        name = f"{seq}_{fr:06d}"
        src = frames_dir / f"{fr:06d}.jpg"; dst = DS / "images" / split / f"{name}.jpg"; lbl = DS / "labels" / split / f"{name}.txt"
        if not dst.exists():
            try: os.symlink(src, dst)
            except FileExistsError: pass
        rows = gt.get(fr, []); lines = []
        for (x, y, w, h) in rows:
            x1 = max(0.0, x); y1 = max(0.0, y); x2 = min(1920.0, x + w); y2 = min(1080.0, y + h)
            bw = x2 - x1; bh = y2 - y1
            if bw < 3 or bh < 6: continue
            cx = (x1 + x2) / 2 / 1920.0; cy = (y1 + y2) / 2 / 1080.0; lines.append(f"0 {cx:.6f} {cy:.6f} {bw / 1920.0:.6f} {bh / 1080.0:.6f}")
        lbl.write_text("\n".join(lines) + ("\n" if lines else ""), encoding="utf-8")
        if split == "train": n_train += 1; n_boxes_train += len(lines)
        else: n_val += 1
log(f"dataset built n_train {n_train} n_val {n_val} train_boxes {n_boxes_train} in {time.time()-t0:.1f}s")
(DS / "data.yaml").write_text(f"path: {DS}\ntrain: images/train\nval: images/val\nnc: 1\nnames: ['person']\n", encoding="utf-8")

from ultralytics import YOLO
model = YOLO("yolo11s.pt")
t0 = time.time()
res = model.train(data=str(DS / "data.yaml"), epochs=6, imgsz=896, batch=8, workers=2, device=0, optimizer="AdamW", lr0=0.001, lrf=0.05, cos_lr=True, warmup_epochs=1.0,
                  mosaic=0.8, close_mosaic=2, hsv_h=0.015, hsv_s=0.5, hsv_v=0.4, degrees=0.0, translate=0.1, scale=0.4, shear=0.0, fliplr=0.5, flipud=0.0, erasing=0.2,
                  val=True, save=True, save_period=2, project=str(WORK / "yolo_runs"), name="yolo11s_mot17", exist_ok=True, seed=707, deterministic=True, plots=False, pretrained=True, verbose=True, cache=False)
train_s = time.time() - t0; log(f"training finished {train_s:.1f}s")
best = WORK / "yolo_runs" / "yolo11s_mot17" / "weights" / "best.pt"; last = WORK / "yolo_runs" / "yolo11s_mot17" / "weights" / "last.pt"
if best.exists(): shutil.copy(best, OUT / "s7_yolo11s_mot17_best.pt"); shutil.copy(last, OUT / "s7_yolo11s_mot17_last.pt")
meta = {"dataset": {"train_sequences": TRAIN_SEQS, "excluded_heldout_test": TEST_SEQ, "every_nth_frame": 2, "n_train_images": n_train, "n_val_images": n_val, "n_train_boxes": n_boxes_train, "val_source": "MOT17-13 every 16th odd frame (monitoring only)"},
        "config": {"model": "yolo11s.pt (COCO pretrained)", "epochs": 6, "imgsz": 896, "batch": 8, "optimizer": "AdamW lr0 0.001 cosine", "aug": "mosaic 0.8, hsv, translate .1, scale .4, fliplr .5, erasing .2", "seed": 707},
        "train_seconds": round(train_s, 1), "best_ckpt_bytes": (OUT / "s7_yolo11s_mot17_best.pt").stat().st_size if (OUT / "s7_yolo11s_mot17_best.pt").exists() else None,
        "results_dict": {k: (float(v) if isinstance(v, (int, float)) else v) for k, v in (getattr(res, "results_dict", {}) or {}).items()}, "license": "Ultralytics AGPL-3.0; MOT17 research data -> research use"}
sj("yolo_ft_train_metrics.json", meta); log("YOLO FT DONE " + json.dumps({k: meta[k] for k in ["train_seconds", "best_ckpt_bytes"]}))
print("FINAL_YOLOFT=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("s7_yolo11s*"))}))
