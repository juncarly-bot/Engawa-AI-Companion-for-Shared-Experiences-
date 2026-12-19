"""Pack /content/s8_outputs/android (models, fixtures, android_s8.json) into /content/s8_exports/android_bundle.tar.gz with arcname weights/android/... for local handoff."""
import os, tarfile, time
from pathlib import Path
OUT = Path("/content/s8_outputs/android"); EXP = Path("/content/s8_exports"); EXP.mkdir(parents=True, exist_ok=True)
tar_p = EXP / "android_bundle.tar.gz"
if tar_p.exists(): tar_p.unlink()
n = 0
with tarfile.open(tar_p, "w:gz") as t:
    for p in sorted(OUT.rglob("*")):
        if p.is_file():
            t.add(p, arcname="weights/android/" + p.relative_to(OUT).as_posix()); n += 1
print("PACKED_ANDROID", n, "files", tar_p.stat().st_size, "bytes")
