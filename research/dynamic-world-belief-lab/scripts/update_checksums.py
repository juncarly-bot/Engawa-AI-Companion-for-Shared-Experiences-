#!/usr/bin/env python3
"""Writes/verifies SHA256SUMS.

  * results/SHA256SUMS.txt — every file under results/ except results/SHA256SUMS.txt, logs/ optional excluded? logs are included.
  * SHA256SUMS.txt (root) — every deliverable file under this lab directory except SHA256SUMS.txt itself,
    including results/SHA256SUMS.txt.
Caches (__pycache__, *.pyc, *.class, Java build outputs) are skipped.
"""
from __future__ import annotations

import argparse
import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SKIP_DIRS = {"__pycache__", ".git", ".pytest_cache", ".mypy_cache"}
SKIP_SUFFIXES = {".pyc", ".pyo", ".class"}


def sha256(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


def collect(base: Path, *, exclude_self: Path, skip_logs: bool = False) -> list[Path]:
    out = []
    for p in base.rglob("*"):
        if not p.is_file():
            continue
        rel_parts = p.relative_to(base).parts
        if any(part in SKIP_DIRS for part in rel_parts):
            continue
        if p.suffix in SKIP_SUFFIXES:
            continue
        if p.resolve() == exclude_self.resolve():
            continue
        if skip_logs and "logs" in rel_parts:
            continue
        out.append(p)
    out.sort(key=lambda p: p.relative_to(base).as_posix())
    return out


def write_sums(base: Path, files: list[Path], target: Path) -> None:
    lines = [f"{sha256(p)}  {p.relative_to(base).as_posix()}" for p in files]
    target.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")


def check_sums(base: Path, target: Path) -> tuple[int, int]:
    bad = 0
    total = 0
    if not target.exists():
        print("missing", target)
        return 1, 0
    for line in target.read_text(encoding="utf-8").splitlines():
        if not line.strip():
            continue
        digest, rel = line.split("  ", 1)
        total += 1
        p = base / rel
        if not p.exists() or sha256(p) != digest:
            print("MISMATCH", rel)
            bad += 1
    return bad, total


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true")
    args = ap.parse_args()
    res_dir = ROOT / "results"
    res_sums = res_dir / "SHA256SUMS.txt"
    root_sums = ROOT / "SHA256SUMS.txt"
    if args.check:
        bad1, n1 = check_sums(ROOT, root_sums)
        bad2, n2 = check_sums(res_dir, res_sums)
        print(f"root: {n1 - bad1}/{n1} OK; results: {n2 - bad2}/{n2} OK")
        return 1 if (bad1 or bad2) else 0
    if res_dir.exists():
        files = collect(res_dir, exclude_self=res_sums)
        write_sums(res_dir, files, res_sums)
        print(f"wrote {res_sums} ({len(files)} files)")
    files = collect(ROOT, exclude_self=root_sums)
    write_sums(ROOT, files, root_sums)
    print(f"wrote {root_sums} ({len(files)} files)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
