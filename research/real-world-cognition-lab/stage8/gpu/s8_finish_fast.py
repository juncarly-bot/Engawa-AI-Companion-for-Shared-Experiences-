"""Finish fast recovery when /content/s8_outputs already existed (merge /s8_outputs into /content/s8_outputs, preserve fixed meta, install seed predictions)."""
import glob, json, os, shutil, time
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
SRC = "/s8_outputs"; DST = "/content/s8_outputs"
if os.path.exists(SRC):
    n = 0
    for root, dirs, files in os.walk(SRC):
        rel = os.path.relpath(root, SRC); td = DST if rel == "." else os.path.join(DST, rel); os.makedirs(td, exist_ok=True)
        for f in files:
            sp = os.path.join(root, f); dp = os.path.join(td, f)
            if f == "media_meta.json" and os.path.exists(dp) and os.path.getsize(dp) > 2_000_000: continue
            if not os.path.exists(dp): shutil.copy2(sp, dp); n += 1
    shutil.rmtree(SRC); log(f"merged {n} files from /s8_outputs")
os.makedirs(DST + "/longvideo", exist_ok=True)
shutil.copyfile("/content/fixed_media_meta.json", DST + "/longvideo_prep/media_meta.json")
if os.path.exists("/content/lvb_subtitle_stats.json"): shutil.copyfile("/content/lvb_subtitle_stats.json", DST + "/longvideo_prep/lvb_subtitle_stats.json")
shutil.copyfile("/content/seed_eval_predictions.json", DST + "/longvideo/eval_predictions.json")
for p in ["/content/migrate_s8.tar"] + glob.glob("/content/mig/up_*.bin"):
    try: os.remove(p)
    except Exception: pass
mm = json.loads(open(DST + "/longvideo_prep/media_meta.json", encoding="utf-8").read())
seed_n = len(json.loads(open(DST + "/longvideo/eval_predictions.json", encoding="utf-8").read()).get("predictions", []))
print("FAST_RECOVER_OK=" + json.dumps({"lvb": len(mm.get("lvb", {})), "lvb_subs": sum(1 for v in mm.get("lvb", {}).values() if (v.get("subtitle_text") or "").strip()), "seed_pred": seed_n, "lvb_frames": len(glob.glob("/content/s8_work/lvb_frames/*/63.jpg")), "vmme_frames": len(glob.glob("/content/s8_work/vmme_frames/*/63.jpg")), "prev": len(os.listdir("/content/s8_prev")), "outputs": sorted(os.listdir(DST))}), flush=True)
