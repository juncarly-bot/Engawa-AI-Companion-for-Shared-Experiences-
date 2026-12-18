"""Prepare 100-interval L4 trial input (30 authored visual QA frames + 70 caption-only
intervals) and freeze hashes BEFORE any teacher output exists."""
from __future__ import annotations

import hashlib, json, sys, zipfile
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
sys.path.insert(0, str(HERE))
from build_stage2_independent import render_frame, frame_specs, OUT  # noqa: E402

DATA = STAGE2 / "data" / "independent_v2"


def main():
    qa = [json.loads(l) for l in (DATA / "teacher_visual_qa.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    specs = frame_specs()
    extra = []
    extra_dir = DATA / "media_extra"; extra_dir.mkdir(exist_ok=True)
    # 14 additional caption-only intervals per 5 visual works = 70; total 30 QA + 70 = 100 intervals
    for wi, (work, timemap) in enumerate(specs.items()):
        times = sorted(timemap)
        base_specs = [timemap[t] for t in times]
        for j in range(14):
            t_ms = 10000 + j * 19000 + wi * 1200
            spec = dict(base_specs[j % len(base_specs)])
            spec["header"] = spec.get("header", work) + f"  +{j+1:02d}"
            spec["footer"] = (spec.get("footer", "") + f"  interval {j+1}").strip()
            rel = f"media_extra/{work}/frame_{t_ms:06d}.jpg"
            p = DATA / rel
            render_frame(p, work, t_ms, spec)
            extra.append({"id": f"extra/{work}/{j+1:02d}", "work_key": work, "t_ms": t_ms, "image": rel})
    (DATA / "extra_intervals.jsonl").write_text("\n".join(json.dumps(x, ensure_ascii=False) for x in extra) + "\n", encoding="utf-8")
    # freeze record
    freeze = {"frozen_at_utc": datetime.now(timezone.utc).isoformat(),
              "teacher_outputs_existed_at_freeze": False, "n_authored_visual_qa": len(qa), "n_caption_intervals": len(extra),
              "manifest_sha256": hashlib.sha256((DATA / "MANIFEST.json").read_bytes()).hexdigest(),
              "files": {}}
    for fn in ["records.jsonl", "queries.jsonl", "answers.jsonl", "teacher_visual_qa.jsonl", "extra_intervals.jsonl", "MANIFEST.json"]:
        freeze["files"][fn] = hashlib.sha256((DATA / fn).read_bytes()).hexdigest()
    (STAGE2 / "results" / "PRE_GPU_FREEZE.json").write_text(json.dumps(freeze, ensure_ascii=False, indent=2), encoding="utf-8")
    # zip for upload (ASCII temp path)
    zpath = Path(r"C:\Users\junca\AppData\Local\Temp\opencode\stage2_trial_input.zip")
    with zipfile.ZipFile(zpath, "w", zipfile.ZIP_DEFLATED) as z:
        for fn in ["teacher_visual_qa.jsonl", "extra_intervals.jsonl", "MANIFEST.json"]:
            z.write(DATA / fn, fn)
        for p in sorted((DATA / "media").rglob("*.jpg")):
            z.write(p, str(p.relative_to(DATA)).replace("\\", "/"))
        for p in sorted((DATA / "media_extra").rglob("*.jpg")):
            z.write(p, str(p.relative_to(DATA)).replace("\\", "/"))
    print(json.dumps({"freeze": freeze, "zip": str(zpath), "zip_bytes": zpath.stat().st_size}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
