#!/usr/bin/env python3
"""Writes SHA256SUMS.txt for every tracked deliverable under this research directory (excluding itself and caches)."""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SKIP_DIRS = {"__pycache__", ".git", "classes", "weights"}
SKIP_NAMES = {"SHA256SUMS.txt"}
SKIP_SUFFIXES = {".pyc", ".class", ".db", ".db-wal", ".db-shm"}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="verify existing SHA256SUMS.txt instead of writing")
    args = ap.parse_args()
    checksum_file = ROOT / "SHA256SUMS.txt"
    if args.check:
        bad = 0
        for line in checksum_file.read_text(encoding="utf-8").splitlines():
            if not line.strip():
                continue
            digest, rel = line.split("  ", 1)
            p = ROOT / rel
            if not p.exists() or sha256(p) != digest:
                print("MISMATCH", rel)
                bad += 1
        print("checked", "OK" if bad == 0 else f"{bad} mismatches")
        return 1 if bad else 0
    files = []
    for p in ROOT.rglob("*"):
        if not p.is_file():
            continue
        if any(part in SKIP_DIRS for part in p.relative_to(ROOT).parts):
            continue
        if p.name in SKIP_NAMES or p.suffix in SKIP_SUFFIXES:
            continue
        files.append(p)
    files.sort(key=lambda p: p.relative_to(ROOT).as_posix())
    lines = [f"{sha256(p)}  {p.relative_to(ROOT).as_posix()}" for p in files]
    checksum_file.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print(f"wrote {checksum_file} ({len(lines)} files)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
