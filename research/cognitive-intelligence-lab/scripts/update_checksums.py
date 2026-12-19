#!/usr/bin/env python3
"""Regenerates SHA256SUMS.txt for research/episodic-memory-stage2/ (excludes SHA256SUMS.txt itself)."""
from __future__ import annotations

import hashlib
from pathlib import Path

BASE = Path(__file__).resolve().parents[1]


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def main() -> int:
    rows = []
    for p in sorted(BASE.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(BASE).as_posix()
        if rel == "SHA256SUMS.txt":
            continue
        rows.append(f"{sha256(p)}  {rel}")
    out = BASE / "SHA256SUMS.txt"
    out.write_text("\n".join(rows) + "\n", encoding="utf-8", newline="\n")
    print(f"wrote {out} ({len(rows)} files)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
