import os, time, tarfile, json
from pathlib import Path
OUT = Path("/content/s8_exports"); OUT.mkdir(exist_ok=True)
items = [("/content/s8_outputs", "s8_outputs"), ("/content/s8_prev", "s8_prev"), ("/content/s8_work/lvb_frames", "s8_work/lvb_frames"), ("/content/s8_work/vmme_frames", "s8_work/vmme_frames"), ("/content/s8_work/vmme", "s8_work/vmme"), ("/content/s8_work/sensevoice_hf", "s8_work/sensevoice_hf"), ("/content/s8_work/audio/ESC-50-master", "s8_work/audio/ESC-50-master")]
def dsize(p):
    if os.path.isfile(p): return os.path.getsize(p)
    t = 0
    for dp, dn, fn in os.walk(p):
        for f in fn:
            try: t += os.path.getsize(os.path.join(dp, f))
            except Exception: pass
    return t
for src, arc in items: print("SIZE", arc, round(dsize(src) / 1e6, 1), "MB", flush=True)
tar_path = OUT / "migrate_s8.tar"
t0 = time.time(); n = 0
with tarfile.open(tar_path, "w") as t:
    for src, arc in items:
        if not os.path.exists(src): print("MISSING", src); continue
        if os.path.isfile(src): t.add(src, arcname=arc); n += 1; continue
        for dp, dn, fn in os.walk(src):
            for f in fn:
                p = os.path.join(dp, f); rel = os.path.relpath(p, src).replace("\\", "/")
                if arc.endswith("s8_work/vmme") and f.endswith(".mp4"): continue  # raw vmme videos not needed
                if arc.endswith("s8_work/audio/ESC-50-master") and f.endswith(".jpg"): continue
                try: t.add(p, arcname=arc + "/" + rel); n += 1
                except Exception: pass
print("PACKED", n, "files", round(tar_path.stat().st_size / 1e6, 1), "MB", round(time.time() - t0, 1), "s")
