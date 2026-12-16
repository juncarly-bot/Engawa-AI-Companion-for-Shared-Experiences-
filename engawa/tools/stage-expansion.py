"""Extend an already staged private webp512 directory with the approved expansion v1."""
import hashlib, json, pathlib, sys, zipfile

archive, dest = map(pathlib.Path, sys.argv[1:])
if hashlib.sha256(archive.read_bytes()).hexdigest() != "c11c169959677a7efac8a6feb8cfef63e4f75f1af0f440f7f4118c1cf34c6ec6":
    raise ValueError("Expected the reviewed expansion v1 archive")
base = dest / "engawa"
out = base / "expansion"
with zipfile.ZipFile(archive) as z:
    prefix = "engawa-expression-expansion/"
    spec = json.loads(z.read(prefix + "manifest-expansion.json"))
    names = set(spec["newPoses"].values()) | set(spec["newLayers"].values())
    if len(names) != 56 or len(spec["animations"]) != 37:
        raise ValueError("Incomplete pack")
    for clip in spec["animations"].values():
        for phase in clip["phases"]:
            origin, name = phase["asset"].split(":")
            if not (0 < phase["durationMs"] <= 10000 and
                    (origin == "existing" and (base / "webp512" / name).is_file()
                     or origin == "expansion" and name in names)):
                raise ValueError(phase)
    out.mkdir()
    for name in names | {"manifest-expansion.json", "LICENSE.md"}:
        target = out / name
        target.parent.mkdir(exist_ok=True)
        target.write_bytes(z.read(prefix + name))
