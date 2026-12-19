"""Complete Stage-8 recovery on a fresh engawa-s8-lead VM (single long exec keeps the kernel/session attached).
Waits for uploaded migration chunks (up_00..up_10.bin in /content/mig) + scripts + fixed media_meta; extracts tar to /;
moves s8_outputs/s8_work/s8_prev under /content; replaces LVB-subtitle-fixed media_meta; runs restore_data + restore_games
(+games2 fallback); prints verification."""
import glob, json, os, runpy, shutil, subprocess, tarfile, time
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
t0 = time.time(); last = 0
def ready():
    parts = sum(1 for i in range(11) if os.path.exists(f"/content/mig/up_{i:02d}.bin"))
    src = all(os.path.exists(p) for p in ["/content/s8_restore_data.py", "/content/s8_restore_games.py", "/content/s8_restore_games2.py"])
    meta = os.path.exists("/content/fixed_media_meta.json") and os.path.getsize("/content/fixed_media_meta.json") > 2_000_000
    return parts, src, meta
while time.time() - t0 < 1800:
    parts, src, meta = ready()
    if parts == 11 and src and meta: break
    if time.time() - last > 25: log(f"waiting uploads: parts {parts}/11 scripts={src} meta={meta}"); last = time.time()
    time.sleep(2)
else: raise RuntimeError(f"upload wait timeout state={ready()}")
log("uploads ready; writing+extracting tar")
with open("/content/migrate_s8.tar", "wb") as o:
    for i in range(11): o.write(open(f"/content/mig/up_{i:02d}.bin", "rb").read())
log(f"tar {os.path.getsize('/content/migrate_s8.tar')} bytes")
te = time.time()
with tarfile.open("/content/migrate_s8.tar") as t: t.extractall("/")
log(f"extracted in {time.time()-te:.1f}s")
for d in ["s8_outputs", "s8_work", "s8_prev"]:
    src = "/" + d; dst = "/content/" + d
    if os.path.exists(src):
        if not os.path.exists(dst): shutil.move(src, dst); log("moved " + d)
        else:
            n = 0
            for root, dirs, files in os.walk(src):
                rel = os.path.relpath(root, src); td = dst if rel == "." else os.path.join(dst, rel); os.makedirs(td, exist_ok=True)
                for f in files:
                    sp = os.path.join(root, f); dp = os.path.join(td, f)
                    if not os.path.exists(dp): shutil.copy2(sp, dp); n += 1
            shutil.rmtree(src); log(f"merged {n} files into {d}")
shutil.copyfile("/content/fixed_media_meta.json", "/content/s8_outputs/longvideo_prep/media_meta.json")
if os.path.exists("/content/lvb_subtitle_stats.json"): shutil.copyfile("/content/lvb_subtitle_stats.json", "/content/s8_outputs/longvideo_prep/lvb_subtitle_stats.json")
log("fixed media_meta installed")
for p in ["/content/migrate_s8.tar"] + glob.glob("/content/mig/up_*.bin"):
    try: os.remove(p)
    except Exception: pass
print("EXTRACTED", sorted(os.listdir("/content/s8_outputs")), "lvb_frames", len(os.listdir("/content/s8_work/lvb_frames")), "vmme_frames", len(os.listdir("/content/s8_work/vmme_frames")), "vmme", len(os.listdir("/content/s8_work/vmme")), "prev", len(os.listdir("/content/s8_prev")), flush=True)
log("running s8_restore_data.py")
runpy.run_path("/content/s8_restore_data.py", run_name="__main__")
log("running s8_restore_games.py (sequential)")
runpy.run_path("/content/s8_restore_games.py", run_name="__main__")
if len(glob.glob("/content/s8_work/games/*.webm")) < 13:
    log("running s8_restore_games2.py fallback")
    runpy.run_path("/content/s8_restore_games2.py", run_name="__main__")
mm = json.loads(open("/content/s8_outputs/longvideo_prep/media_meta.json", encoding="utf-8").read())
films = sorted(os.path.basename(p) for p in glob.glob("/content/s8_work/media/*") if os.path.getsize(p) > 1000000)
games = sorted(os.path.basename(p) for p in glob.glob("/content/s8_work/games/*.webm"))
esc = len(glob.glob("/content/s8_work/audio/ESC-50-master/audio/*.wav"))
print("RECOVER_SUMMARY=" + json.dumps({"lvb": len(mm.get("lvb", {})), "lvb_subs": sum(1 for v in mm.get("lvb", {}).values() if (v.get("subtitle_text") or "").strip()), "lvb_fix": "lvb_subtitle_fix" in mm, "vmme": len(mm.get("vmme", {})), "films": films, "games": len(games), "esc": esc, "sensevoice": os.path.exists("/content/s8_work/sensevoice_hf/model.pt"), "yolo": os.path.exists("/content/yolo11s.pt")}, ensure_ascii=False))
print("FRAMES", len(glob.glob("/content/s8_work/lvb_frames/*/63.jpg")), len(glob.glob("/content/s8_work/vmme_frames/*/63.jpg")))
log("RECOVER PIPELINE DONE " + str(round(time.time() - t0, 1)) + "s")
