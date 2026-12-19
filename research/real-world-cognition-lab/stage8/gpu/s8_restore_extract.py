"""Reassemble and extract the migrated Stage-8 tar chunks (s8_outputs, s8_work/lvb_frames+vmme+vmme_frames, s8_prev) on a fresh VM.
Run after uploading up_00..up_10.bin to /content/mig/. Outputs are moved under /content/."""
import glob, os, shutil, tarfile, time
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
parts = sorted(glob.glob("/content/mig/up_*.bin"))
log(f"parts {len(parts)}")
tar_p = "/content/migrate_s8.tar"
with open(tar_p, "wb") as o:
    for p in parts: o.write(open(p, "rb").read())
log(f"tar bytes {os.path.getsize(tar_p)}")
t0 = time.time()
with tarfile.open(tar_p) as t: t.extractall("/")
log(f"extracted in {time.time()-t0:.1f}s")
for d in ["s8_outputs", "s8_work", "s8_prev"]:
    src = "/" + d; dst = "/content/" + d
    if os.path.exists(src) and not os.path.exists(dst): shutil.move(src, dst); log("moved " + d)
print("OUTPUTS", sorted(os.listdir("/content/s8_outputs")))
print("WORK", sorted(os.listdir("/content/s8_work")))
print("LVB_FRAMES", len(os.listdir("/content/s8_work/lvb_frames")), "VMME_FRAMES", len(os.listdir("/content/s8_work/vmme_frames")), "VMME", len(os.listdir("/content/s8_work/vmme")))
print("PREV", sorted(os.listdir("/content/s8_prev")))
for p in ["/content/migrate_s8.tar"] + parts:
    try: os.remove(p)
    except Exception as e: print("cleanup err", p, repr(e)[:80])
