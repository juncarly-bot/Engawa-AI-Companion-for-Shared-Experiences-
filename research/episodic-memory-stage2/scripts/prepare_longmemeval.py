#!/usr/bin/env python3
"""Downloads LongMemEval-cleaned (MIT) at a pinned Hugging Face revision and converts it to compact JSONL.

Raw data is written only to the given temporary --out directory and is never committed. The pinned files:
  - longmemeval_oracle.json     sha256 821a2034d219ab45846873dd14c14f12cfe7776e73527a483f9dac095d38620c (15,388,478 B)
  - longmemeval_s_cleaned.json  sha256 d6f21ea9d60a0d56f34a05b609c79c88a451d2ae03597821ea3d5a9678c3a442 (277,383,467 B)
License: MIT (dataset card, xiaowu0162/longmemeval-cleaned). Paper: LongMemEval (ICLR 2025).
The 277 MB file is decoded one question at a time with JSONDecoder.raw_decode so peak memory stays small.
"""
from __future__ import annotations

import argparse
import hashlib
import json
import urllib.request
from pathlib import Path

REVISION = "98d7416c24c778c2fee6e6f3006e7a073259d48f"
BASE = f"https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned/resolve/{REVISION}"
FILES = {
    "longmemeval_oracle.json": ("longmemeval_oracle.jsonl", "821a2034d219ab45846873dd14c14f12cfe7776e73527a483f9dac095d38620c"),
    "longmemeval_s_cleaned.json": ("longmemeval_s_cleaned.jsonl", "d6f21ea9d60a0d56f34a05b609c79c88a451d2ae03597821ea3d5a9678c3a442"),
}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def iter_json_array(path: Path, chunk_chars: int = 4 << 20):
    """Streams elements of a top-level JSON array without loading the whole file."""
    dec = json.JSONDecoder()
    with open(path, "r", encoding="utf-8") as f:
        buf = f.read(chunk_chars)
        pos = buf.find("[") + 1
        while True:
            # skip separators / whitespace
            while True:
                while pos < len(buf) and buf[pos] in " \t\r\n,":
                    pos += 1
                if pos < len(buf):
                    break
                more = f.read(chunk_chars)
                if not more:
                    return
                buf, pos = more, 0
            if buf[pos] == "]":
                return
            try:
                obj, end = dec.raw_decode(buf, pos)
            except json.JSONDecodeError:
                more = f.read(chunk_chars)
                if not more:
                    raise
                buf = buf[pos:] + more  # keep the incomplete element from its exact start
                pos = 0
                continue
            yield obj
            pos = end
            if pos > chunk_chars:
                buf, pos = buf[pos:], 0


def convert(raw: Path, jsonl: Path) -> int:
    count = 0
    with open(jsonl, "w", encoding="utf-8", newline="\n") as out:
        for q in iter_json_array(raw):
            sessions = []
            for sid, date, turns in zip(q["haystack_session_ids"], q["haystack_dates"], q["haystack_sessions"]):
                sessions.append({
                    "session_id": sid,
                    "date": date,
                    "turns": [{"role": t.get("role", ""), "content": t.get("content", ""), "has_answer": bool(t.get("has_answer", False))} for t in turns],
                })
            row = {
                "question_id": q["question_id"], "question_type": q["question_type"], "question": q["question"],
                "answer": q.get("answer", ""), "question_date": q.get("question_date", ""),
                "abstention": str(q["question_id"]).endswith("_abs"),
                "answer_session_ids": q.get("answer_session_ids", []), "sessions": sessions,
            }
            out.write(json.dumps(row, ensure_ascii=False) + "\n")
            count += 1
    return count


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", required=True)
    args = ap.parse_args()
    out = Path(args.out)
    out.mkdir(parents=True, exist_ok=True)
    manifest_path = out / "longmemeval_manifest.json"
    previous = {}
    if manifest_path.exists():
        try:
            prev = json.loads(manifest_path.read_text(encoding="utf-8"))
            previous = {f["name"]: f for f in prev.get("files", [])}
        except Exception:
            previous = {}
    manifest = []
    for remote, (jsonl_name, expected) in FILES.items():
        jsonl = out / jsonl_name
        prev = previous.get(remote)
        if prev and jsonl.exists() and sha256(jsonl) == prev.get("jsonl_sha256") and prev.get("raw_sha256") == expected:
            manifest.append({**prev, "name": remote, "jsonl": jsonl_name, "jsonl_bytes": jsonl.stat().st_size})
            print(f"reusing verified {jsonl}", flush=True)
            continue
        raw = out / remote
        if not raw.exists() or sha256(raw) != expected:
            print(f"downloading {remote} ...", flush=True)
            req = urllib.request.Request(f"{BASE}/{remote}", headers={"User-Agent": "engawa-episodic-research/1.0"})
            with urllib.request.urlopen(req, timeout=600) as r, open(raw, "wb") as f:
                while True:
                    chunk = r.read(1 << 20)
                    if not chunk:
                        break
                    f.write(chunk)
        actual = sha256(raw)
        if actual != expected:
            raise RuntimeError(f"SHA-256 mismatch for {remote}: {actual} != {expected}")
        jsonl = out / jsonl_name
        count = convert(raw, jsonl)
        manifest.append({
            "name": remote, "revision": REVISION, "license": "MIT", "raw_sha256": actual, "raw_bytes": raw.stat().st_size,
            "questions": count, "jsonl": jsonl_name, "jsonl_bytes": jsonl.stat().st_size, "jsonl_sha256": sha256(jsonl),
        })
        print(f"wrote {jsonl} ({jsonl.stat().st_size} bytes, {count} questions)", flush=True)
        raw.unlink()  # keep only the compact jsonl in temp
    manifest_path.write_text(json.dumps({
        "dataset": "xiaowu0162/longmemeval-cleaned", "revision": REVISION, "license": "MIT",
        "source": "https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned", "files": manifest,
    }, ensure_ascii=False, indent=2), encoding="utf-8")
    print(manifest_path.read_text(encoding="utf-8"))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
