"""Merge downloaded GPU teacher observations into the ToS suite input."""
from __future__ import annotations
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
OUT = ROOT / "gpu" / "outputs"
SUITES = ROOT / "data" / "suites"


def main():
    obs = []
    audio_file = "audio_obs_ja.jsonl" if (OUT / "audio_obs_ja.jsonl").exists() else "audio_obs.jsonl"
    for fn, mod in (("vision_obs.jsonl", "visual"), (audio_file, "audio")):
        p = OUT / fn
        if not p.exists():
            print("missing", p); continue
        for line in p.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            d = json.loads(line)
            obs.append({"id": d["id"], "pos_ms": d["pos_ms"], "modality": d.get("modality", mod),
                        "text": d["text"], "keyframe": d.get("keyframe", "")})
    obs.sort(key=lambda x: x["pos_ms"])
    (SUITES / "tos_gpu_observations.json").write_text(json.dumps({"observations": obs}, ensure_ascii=False, indent=1), encoding="utf-8")
    print("merged observations:", len(obs), "visual", sum(1 for o in obs if o["modality"] == "visual"), "audio", sum(1 for o in obs if o["modality"] == "audio"))
    for o in obs:
        print(o["id"], o["modality"], o["text"][:140])


if __name__ == "__main__":
    main()
