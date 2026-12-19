#!/usr/bin/env python3
"""Downloads LoCoMo (snap-research/locomo, commit 3eb6f2c585f5e1699204e3c3bdf7adc5c28cb376) to a temporary directory
and converts it to compact JSONL. Raw data is never committed.

License: CC BY-NC 4.0 (Attribution-NonCommercial 4.0 International) - research / non-commercial use only.
Pinned file: data/locomo10.json, 2,805,274 bytes,
sha256 79fa87e90f04081343b8c8debecb80a9a6842b76a7aa537dc9fdf651ea698ff4.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import urllib.request
from pathlib import Path

COMMIT = "3eb6f2c585f5e1699204e3c3bdf7adc5c28cb376"
URL = f"https://raw.githubusercontent.com/snap-research/locomo/{COMMIT}/data/locomo10.json"
LICENSE_URL = f"https://raw.githubusercontent.com/snap-research/locomo/{COMMIT}/LICENSE.txt"
EXPECTED_RAW_SHA256 = "79fa87e90f04081343b8c8debecb80a9a6842b76a7aa537dc9fdf651ea698ff4"
EXPECTED_RAW_BYTES = 2805274


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def convert(raw: dict, out_path: Path) -> int:
    rows = 0
    with open(out_path, "w", encoding="utf-8", newline="\n") as out:
        for sample in raw:
            conv = sample["conversation"]
            sessions = []
            for k in sorted(
                (k for k in conv if k.startswith("session_") and not k.endswith("_date_time")),
                key=lambda x: int(x.split("_")[1]),
            ):
                turns = []
                for t in conv.get(k, []):
                    turns.append(
                        {
                            "speaker": t.get("speaker", ""),
                            "dia_id": t.get("dia_id", ""),
                            "text": t.get("text", ""),
                            "caption": t.get("blip_caption", "") or "",
                        }
                    )
                sessions.append(
                    {
                        "session_id": "D" + k.split("_")[1],
                        "date_raw": conv.get(k + "_date_time", ""),
                        "turns": turns,
                    }
                )
            qa = []
            for q in sample.get("qa", []):
                qa.append(
                    {
                        "question": q.get("question", ""),
                        "answer": q.get("answer", ""),
                        "evidence": q.get("evidence", []),
                        "category": int(q.get("category", 0)),
                        "adversarial_answer": q.get("adversarial_answer", ""),
                    }
                )
            row = {
                "sample_id": sample.get("sample_id", ""),
                "speakers": [conv.get("speaker_a", ""), conv.get("speaker_b", "")],
                "sessions": sessions,
                "qa": qa,
            }
            out.write(json.dumps(row, ensure_ascii=False) + "\n")
            rows += 1
    return rows


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    out_dir = Path(args.out)
    out_dir.mkdir(parents=True, exist_ok=True)
    jsonl = out_dir / "locomo10.jsonl"
    manifest_path = out_dir / "locomo_manifest.json"
    raw_path = out_dir / "locomo10_raw.json"
    if jsonl.exists() and manifest_path.exists():
        try:
            m = json.loads(manifest_path.read_text(encoding="utf-8"))
            if m.get("jsonl_sha256") == sha256(jsonl) and m.get("raw_sha256") == EXPECTED_RAW_SHA256:
                print(f"reusing verified {jsonl}")
                return 0
        except Exception:
            pass
    if not raw_path.exists() or sha256(raw_path) != EXPECTED_RAW_SHA256:
        print("downloading locomo10.json ...", flush=True)
        req = urllib.request.Request(URL, headers={"User-Agent": "engawa-episodic-research/1.0"})
        with urllib.request.urlopen(req, timeout=180) as r, open(raw_path, "wb") as f:
            while True:
                chunk = r.read(1 << 20)
                if not chunk:
                    break
                f.write(chunk)
    actual = sha256(raw_path)
    if actual != EXPECTED_RAW_SHA256:
        raise RuntimeError(f"SHA-256 mismatch for locomo10.json: {actual} != {EXPECTED_RAW_SHA256}")
    raw = json.loads(raw_path.read_text(encoding="utf-8"))
    n = convert(raw, jsonl)
    manifest = {
        "dataset": "snap-research/locomo (LoCoMo, ACL 2024)",
        "source": "https://github.com/snap-research/locomo",
        "commit": COMMIT,
        "license": "CC-BY-NC-4.0 (research / non-commercial use only)",
        "raw_file": "data/locomo10.json",
        "raw_bytes": raw_path.stat().st_size,
        "raw_sha256": actual,
        "conversations": n,
        "jsonl": jsonl.name,
        "jsonl_sha256": sha256(jsonl),
        "jsonl_bytes": jsonl.stat().st_size,
    }
    manifest_path.write_text(json.dumps(manifest, ensure_ascii=False, indent=2), encoding="utf-8")
    raw_path.unlink(missing_ok=True)
    print(f"wrote {jsonl} ({jsonl.stat().st_size} bytes, {n} conversations)")
    print(json.dumps(manifest, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
