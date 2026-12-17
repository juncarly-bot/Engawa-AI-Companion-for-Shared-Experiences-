"""Persist Perception Lab checkpoints, results, and SHA-256 manifest to Drive (if mounted) and local staging."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import time
from pathlib import Path

LAB_ROOT = Path("/content/Engawa/research/perception-lab")
DRIVE_DEST = Path("/content/drive/MyDrive/Engawa_Perception_Lab")
LOCAL_BACKUP = Path("/content/perception_lab_backup")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(65536), b""):
            h.update(chunk)
    return h.hexdigest()


def build_manifest(root: Path) -> dict:
    entries = {}
    for p in sorted(root.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(root).as_posix()
        if ".git/" in rel or "__pycache__" in rel or rel.endswith(".pyc") or rel == "SHA256_MANIFEST.json":
            continue
        entries[rel] = {
            "size_bytes": p.stat().st_size,
            "sha256": sha256_file(p),
        }
    return {
        "generated_at_utc": time.strftime("%Y-%m-%dT%H:%M:%SZ", time.gmtime()),
        "root": str(root),
        "file_count": len(entries),
        "files": entries,
    }


def sync_tree(src: Path, dst: Path) -> int:
    dst.mkdir(parents=True, exist_ok=True)
    copied = 0
    for p in sorted(src.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(src)
        if "__pycache__" in rel.parts or p.suffix == ".pyc":
            continue
        target = dst / rel
        target.parent.mkdir(parents=True, exist_ok=True)
        if not target.exists() or target.stat().st_size != p.stat().st_size or sha256_file(target) != sha256_file(p):
            shutil.copy2(p, target)
            copied += 1
    return copied


def main() -> None:
    parser = argparse.ArgumentParser()
    parser.add_argument("--phase", required=True)
    args = parser.parse_args()

    manifest = build_manifest(LAB_ROOT)
    manifest["phase"] = args.phase
    manifest_path = LAB_ROOT / "SHA256_MANIFEST.json"
    manifest_path.write_text(json.dumps(manifest, indent=2, ensure_ascii=False) + "\n", encoding="utf-8")

    # Always maintain local staging backup
    local_phase = LOCAL_BACKUP / args.phase
    n_local = sync_tree(LAB_ROOT, local_phase)
    print(f"[LOCAL BACKUP] phase={args.phase} synced={n_local} files -> {local_phase}")

    # Persist to Drive if mounted (NEVER list or touch outside Engawa_Perception_Lab!)
    if Path("/content/drive/MyDrive").is_dir():
        DRIVE_DEST.mkdir(parents=True, exist_ok=True)
        n_drive = sync_tree(LAB_ROOT, DRIVE_DEST)
        print(f"[DRIVE BACKUP] phase={args.phase} synced={n_drive} files -> {DRIVE_DEST}")
    else:
        print("[DRIVE BACKUP] SKIPPED: /content/drive/MyDrive is not mounted yet (run Drive mount cell in browser to authorize).")


if __name__ == "__main__":
    main()
