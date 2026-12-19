import json, os, time, tarfile
from pathlib import Path
SRC = Path("/content/s8_outputs"); DST = Path("/content/s8_exports"); DST.mkdir(exist_ok=True)
tar_path = DST / "s8_outputs.tar"
files = []
with tarfile.open(tar_path, "w") as t:
    for p in sorted(SRC.rglob("*")):
        if p.is_file():
            rel = p.relative_to(SRC).as_posix()
            if rel.endswith(".tmp") or ".part" in rel: continue
            t.add(p, arcname="s8_outputs/" + rel); files.append((rel, p.stat().st_size))
print("PACKED", len(files), "files", round(tar_path.stat().st_size / 1e6, 1), "MB")
print("BY_DIR", json.dumps({d: {"n": sum(1 for f, _ in files if f.startswith(d)), "mb": round(sum(s for f, s in files if f.startswith(d)) / 1e6, 1)} for d in sorted({f.split("/")[0] for f, _ in files})}, ensure_ascii=False))
