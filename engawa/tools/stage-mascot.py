"""Stage only the validated private WebP pack. Do not publish the staged directory."""
import json, re, sys, zipfile
from pathlib import Path

def check(ok, msg):
    if not ok:
        raise ValueError(msg)

archive, destination = sys.argv[1:]
root = Path(destination)
prefix = "engawa-character-assets-light/"
with zipfile.ZipFile(archive) as z:
    files = [item for item in z.infolist() if not item.is_dir()]
    check(len(files) <= 130 and sum(f.file_size for f in files) < 24000000, "pack size")
    data = {}
    for item in files:
        check(item.filename.startswith(prefix), "unexpected folder")
        key = item.filename[len(prefix):]
        if key == "README.md":
            continue
        check(key not in data and item.file_size < 1000000, key)
        check(key in ("LICENSE.md","manifest-light.json") or
              re.fullmatch(r"webp512/(?:(?:expressions|poses|layers)/)?[a-z0-9_]+\.webp",key),key)
        data[key] = z.read(item)
    m = json.loads(data["manifest-light.json"])["sourceManifest"]
    check("LICENSE.md" in data and len(m["animations"]) == 16, "missing metadata")
    for group,n in (("expressions",27),("poses",38),("layers",18)):
        check(len(m[group]) == n,group)
        for path in m[group].values():
            check("webp512/"+path.replace(".png",".webp") in data,path)
    for spec in m["animations"].values():
        check(len(spec["frames"]) == len(spec["durationsMs"]) > 0, "frames")
        for path,ms in zip(spec["frames"],spec["durationsMs"]):
            check("webp512/"+path.replace(".png",".webp") in data and 0<ms<=5000,path)
    root.mkdir(parents=True,exist_ok=False)
    for name,raw in data.items():
        file=root/"engawa"/name
        file.parent.mkdir(parents=True,exist_ok=True)
        file.write_bytes(raw)
    print(len(data)-2,"WebP files,",len(m["animations"]),"animations")
