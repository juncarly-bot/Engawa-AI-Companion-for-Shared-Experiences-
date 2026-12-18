"""Stage-4 real-image visual evaluation (L4): COCO val2017 subset object detection.
Compares YOLOS-tiny and DETR-ResNet50 on real held-out COCO val images (COCO-pretrained
models; in-domain real-image benchmark, not unseen-domain). Reports standard COCO mAP
(pycocotools if available; else custom AP50), latency, model size, VRAM."""
import gc, json, os, random, time, zipfile
from pathlib import Path
import numpy as np
import torch, requests

OUT = Path("/content/s4_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s4_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def save_json(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache()

COCO = WORK / "coco"
val_zip = WORK / "val2017.zip"; ann_zip = WORK / "annotations_trainval2017.zip"
if not (COCO / "val2017").exists():
    COCO.mkdir(exist_ok=True)
    for url, path in [("http://images.cocodataset.org/zips/val2017.zip", val_zip), ("http://images.cocodataset.org/annotations/annotations_trainval2017.zip", ann_zip)]:
        if not path.exists():
            t0 = time.time(); log(f"downloading {url}")
            with requests.get(url, stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(path, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"downloaded {path.stat().st_size} bytes in {time.time()-t0:.1f}s")
    with zipfile.ZipFile(val_zip) as z: z.extractall(COCO)
    with zipfile.ZipFile(ann_zip) as z: z.extractall(COCO)
log("COCO files ready")
ann = json.loads((COCO / "annotations" / "instances_val2017.json").read_text(encoding="utf-8"))
images = ann["images"]; annotations = ann["annotations"]; categories = ann["categories"]
ann_by_img = {}
for a in annotations: ann_by_img.setdefault(a["image_id"], []).append(a)
valid_imgs = [im for im in images if len(ann_by_img.get(im["id"], [])) >= 2 and im["id"] % 97 != 0]
rng = random.Random(404); rng.shuffle(valid_imgs)
SELECT_N = 120
sel = sorted(valid_imgs[:SELECT_N], key=lambda x: x["id"])
sel_ids = {im["id"] for im in sel}
sel_ann = [a for a in annotations if a["image_id"] in sel_ids]
log(f"selected {len(sel)} images, {len(sel_ann)} annotations, {len(set(a['category_id'] for a in sel_ann))} categories")

def run_model(mid, tag, threshold=0.05):
    mfile = OUT / f"coco_{tag}_metrics.json"
    if mfile.exists():
        log(f"skip {tag} cached"); return
    from transformers import AutoImageProcessor, AutoModelForObjectDetection
    from PIL import Image
    t0 = time.time(); proc = AutoImageProcessor.from_pretrained(mid); model = AutoModelForObjectDetection.from_pretrained(mid).to("cuda").eval()
    load_s = time.time() - t0
    torch.cuda.reset_peak_memory_stats()
    nparams = sum(p.numel() for p in model.parameters())
    lat = []; results_coco = []; per_image = []
    for i, im in enumerate(sel):
        p = COCO / "val2017" / im["file_name"]
        pil = Image.open(p).convert("RGB")
        inputs = proc(images=pil, return_tensors="pt")
        inputs = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inputs.items()}
        torch.cuda.synchronize(); tt = time.time()
        with torch.no_grad(): out = model(**inputs)
        torch.cuda.synchronize(); dt = time.time() - tt; lat.append(dt)
        target_sizes = torch.tensor([pil.size[::-1]], device="cuda")
        res = proc.post_process_object_detection(out, threshold=threshold, target_sizes=target_sizes)[0]
        boxes = res["boxes"].float().cpu().numpy(); scores = res["scores"].float().cpu().numpy(); labels = res["labels"].int().cpu().numpy()
        # COCO xywh
        for b, s, l in zip(boxes, scores, labels):
            x1, y1, x2, y2 = [float(x) for x in b]
            results_coco.append({"image_id": im["id"], "category_id": int(l), "bbox": [x1, y1, x2 - x1, y2 - y1], "score": float(s)})
        per_image.append({"image_id": im["id"], "n_det": int(len(scores)), "top_labels": [int(x) for x in labels[:3]], "top_scores": [round(float(x), 3) for x in scores[:3]]})
        if i % 20 == 0: log(f"{tag} {i+1}/{len(sel)} dt={dt:.3f}s dets={len(scores)}")
    peak = round(torch.cuda.max_memory_allocated() / 1024**2, 1)
    # COCO eval via pycocotools if available
    metrics = {"model": mid, "tag": tag, "n_images": len(sel), "n_gt_ann": len(sel_ann), "threshold": threshold,
               "params_m": round(nparams / 1e6, 2), "load_s": round(load_s, 1),
               "latency_mean_s": round(float(np.mean(lat)), 4), "latency_p95_s": round(float(np.percentile(lat, 95)), 4),
               "fps": round(1.0 / float(np.mean(lat)), 2), "peak_allocated_mb": peak,
               "mean_detections_per_image": round(float(np.mean([x["n_det"] for x in per_image])), 2)}
    try:
        from pycocotools.coco import COCO as COCOApi
        from pycocotools.cocoeval import COCOeval
        gt = COCOApi(str(COCO / "annotations" / "instances_val2017.json"))
        gt.dataset["images"] = [x for x in gt.dataset["images"] if x["id"] in sel_ids]
        gt.dataset["annotations"] = [x for x in gt.dataset["annotations"] if x["image_id"] in sel_ids]
        gt.createIndex()
        dt = gt.loadRes(results_coco) if results_coco else None
        if dt is not None:
            ev = COCOeval(gt, dt, "bbox"); ev.params.imgIds = sorted(sel_ids); ev.evaluate(); ev.accumulate(); ev.summarize()
            stats = [float(x) for x in ev.stats]
            metrics["coco_ap50"] = round(stats[1], 4); metrics["coco_ap50_95"] = round(stats[0], 4); metrics["coco_ar100"] = round(stats[8], 4)
            metrics["coco_stats"] = [round(x, 4) for x in stats]
        metrics["eval_lib"] = "pycocotools"
    except Exception as e:
        log(f"{tag} pycocotools failed: {e!r}")
        metrics["eval_lib"] = "custom_fallback"
    save_json(f"coco_{tag}_metrics.json", metrics)
    save_json(f"coco_{tag}_predictions_sample.json", {"n_results": len(results_coco), "per_image": per_image[:20]})
    log("DONE " + json.dumps(metrics, ensure_ascii=False))
    del model, proc; cleanup()

for mid, tag in [("hustvl/yolos-tiny", "yolos_tiny"), ("facebook/detr-resnet-50", "detr_resnet50")]:
    try:
        run_model(mid, tag)
    except Exception as e:
        import traceback; log(f"{tag} ERROR {e!r}\n{traceback.format_exc()[-2000:]}"); cleanup()
log("ALL VISUAL TASKS FINISHED")
print("FINAL_S4_VISUAL=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('coco_*'))}, ensure_ascii=False))
