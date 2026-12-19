import os, time, tarfile, subprocess, glob
from pathlib import Path
OUT = Path("/content/s8_exports"); OUT.mkdir(exist_ok=True)
for p in OUT.glob("migrate_s8.tar*"): p.unlink()
items = [("/content/s8_outputs", "s8_outputs"), ("/content/s8_prev", "s8_prev"), ("/content/s8_work/lvb_frames", "s8_work/lvb_frames"), ("/content/s8_work/vmme_frames", "s8_work/vmme_frames"), ("/content/s8_work/vmme", "s8_work/vmme")]
tar_path = OUT / "migrate_s8.tar"; t0 = time.time(); n = 0
with tarfile.open(tar_path, "w") as t:
    for src, arc in items:
        if not os.path.exists(src): continue
        if os.path.isfile(src): t.add(src, arcname=arc); n += 1; continue
        for dp, dn, fn in os.walk(src):
            for f in fn:
                p = os.path.join(dp, f); rel = os.path.relpath(p, src).replace("\\", "/")
                if arc.endswith("s8_work/vmme") and f.endswith(".mp4"): continue
                try: t.add(p, arcname=arc + "/" + rel); n += 1
                except Exception: pass
size = tar_path.stat().st_size
print("PACKED", n, "files", round(size / 1e6, 1), "MB in", round(time.time() - t0, 1), "s", flush=True)
# split into ~240MB parts
subprocess.run(["split", "-b", "240M", "-d", "-a", "2", str(tar_path), str(OUT / "mig_s8_")], check=True)
parts = sorted(glob.glob(str(OUT / "mig_s8_*")))
print("PARTS", [(os.path.basename(p), round(os.path.getsize(p) / 1e6, 1)) for p in parts])
