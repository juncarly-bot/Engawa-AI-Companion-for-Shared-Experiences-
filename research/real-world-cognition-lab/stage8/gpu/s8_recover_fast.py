"""Fast VM recovery for repeated Colab session losses during long-video eval:
waits for migration tar chunks + fixed media_meta + seed eval_predictions backup, extracts outputs+frames+prev+vmme ONLY
(skips films/ESC/SenseVoice/games/packages), installs fixed meta and seed predictions, verifies."""
import glob, json, os, shutil, tarfile, time
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
t0 = time.time(); last = 0
while time.time() - t0 < 1200:
    parts = sum(1 for i in range(11) if os.path.exists(f"/content/mig/up_{i:02d}.bin"))
    meta = os.path.exists("/content/fixed_media_meta.json") and os.path.getsize("/content/fixed_media_meta.json") > 2_000_000
    seed = os.path.exists("/content/seed_eval_predictions.json") and os.path.getsize("/content/seed_eval_predictions.json") > 1000
    if parts == 11 and meta and seed: break
    if time.time() - last > 15: log(f"waiting parts {parts}/11 meta={meta} seed={seed}"); last = time.time()
    time.sleep(1.5)
else: raise RuntimeError("upload wait timeout")
with open("/content/migrate_s8.tar", "wb") as o:
    for i in range(11): o.write(open(f"/content/mig/up_{i:02d}.bin", "rb").read())
with tarfile.open("/content/migrate_s8.tar") as t: t.extractall("/")
for d in ["s8_outputs", "s8_work", "s8_prev"]:
    src = "/" + d; dst = "/content/" + d
    if os.path.exists(src) and not os.path.exists(dst): shutil.move(src, dst)
shutil.copyfile("/content/fixed_media_meta.json", "/content/s8_outputs/longvideo_prep/media_meta.json")
if os.path.exists("/content/lvb_subtitle_stats.json"): shutil.copyfile("/content/lvb_subtitle_stats.json", "/content/s8_outputs/longvideo_prep/lvb_subtitle_stats.json")
shutil.copyfile("/content/seed_eval_predictions.json", "/content/s8_outputs/longvideo/eval_predictions.json")
for p in ["/content/migrate_s8.tar"] + glob.glob("/content/mig/up_*.bin"):
    try: os.remove(p)
    except Exception: pass
mm = json.loads(open("/content/s8_outputs/longvideo_prep/media_meta.json", encoding="utf-8").read())
seed_n = len(json.loads(open("/content/seed_eval_predictions.json", encoding="utf-8").read()).get("predictions", []))
print("FAST_RECOVER_OK=" + json.dumps({"lvb": len(mm.get("lvb", {})), "lvb_subs": sum(1 for v in mm.get("lvb", {}).values() if (v.get("subtitle_text") or "").strip()), "seed_pred": seed_n, "lvb_frames": len(glob.glob("/content/s8_work/lvb_frames/*/63.jpg")), "vmme_frames": len(glob.glob("/content/s8_work/vmme_frames/*/63.jpg")), "prev": len(os.listdir("/content/s8_prev")), "outputs": len(os.listdir("/content/s8_outputs"))}), flush=True)
log("FAST RECOVER DONE " + str(round(time.time() - t0, 1)) + "s")
