"""Finish recovery after s8_recover_pipeline's partial extract (s8_outputs dir already existed with fixed meta, so tar's s8_outputs stayed at /s8_outputs):
merge /s8_outputs into /content/s8_outputs (preserving fixed media_meta.json), run restore_data + restore_games (+games2 fallback), verify."""
import glob, json, os, runpy, shutil, time
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
SRC = "/s8_outputs"; DST = "/content/s8_outputs"
if os.path.exists(SRC):
    n = 0
    for root, dirs, files in os.walk(SRC):
        rel = os.path.relpath(root, SRC); tdir = DST if rel == "." else os.path.join(DST, rel)
        os.makedirs(tdir, exist_ok=True)
        for f in files:
            sp = os.path.join(root, f); dp = os.path.join(tdir, f)
            if f == "media_meta.json" and os.path.exists(dp) and os.path.getsize(dp) > 2_000_000: continue
            if not os.path.exists(dp) or os.path.getsize(dp) != os.path.getsize(sp): shutil.copy2(sp, dp); n += 1
    shutil.rmtree(SRC); log(f"merged {n} files from /s8_outputs")
print("OUTPUT_DIRS", sorted(os.listdir(DST)))
print("DATA_PREP", sorted(os.listdir(DST + "/data_prep")))
runpy.run_path("/content/s8_restore_data.py", run_name="__main__")
runpy.run_path("/content/s8_restore_games.py", run_name="__main__")
if len(glob.glob("/content/s8_work/games/*.webm")) < 13 and os.path.exists("/content/s8_restore_games2.py"):
    log("fallback s8_restore_games2.py")
    runpy.run_path("/content/s8_restore_games2.py", run_name="__main__")
mm = json.loads(open(DST + "/longvideo_prep/media_meta.json", encoding="utf-8").read())
films = sorted(os.path.basename(p) for p in glob.glob("/content/s8_work/media/*") if os.path.getsize(p) > 1000000)
games = sorted(os.path.basename(p) for p in glob.glob("/content/s8_work/games/*.webm"))
esc = len(glob.glob("/content/s8_work/audio/ESC-50-master/audio/*.wav"))
print("RECOVER_FINISH_SUMMARY=" + json.dumps({"lvb": len(mm.get("lvb", {})), "lvb_subs": sum(1 for v in mm.get("lvb", {}).values() if (v.get("subtitle_text") or "").strip()), "lvb_fix": "lvb_subtitle_fix" in mm, "vmme": len(mm.get("vmme", {})), "films": films, "games": len(games), "esc": esc, "sensevoice": os.path.exists("/content/s8_work/sensevoice_hf/model.pt"), "yolo": os.path.exists("/content/yolo11s.pt")}, ensure_ascii=False))
print("FRAMES", len(glob.glob("/content/s8_work/lvb_frames/*/63.jpg")), len(glob.glob("/content/s8_work/vmme_frames/*/63.jpg")))
