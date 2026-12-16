#!/usr/bin/env python3
"""Generational persistent backup, SHA-256 verification, and restore test utility.

Saves versioned checkpoints to Google Drive without overwriting prior generations:
  /content/drive/MyDrive/engawa_research_backup/<phase>_<UTC_TS>_<git_sha>/
    - research_autonomous_engine.zip
    - engawa_research_branch.bundle
    - manifest_sha256.json
    - metadata.json
    - autonomous-engine/   (mirrored directory for direct inspection)
    - RESTORE_PROCEDURE.md
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
import tempfile
import time
import zipfile
from pathlib import Path
from typing import Any

REPO_DEFAULT = Path("/content/engawa")
DRIVE_BACKUP_DEFAULT = Path("/content/drive/MyDrive/engawa_research_backup")
BRANCH_NAME = "research/autonomous-engine"
BASE_COMMIT = "cdbc6fc"


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def run_git(repo: Path, args: list[str], check: bool = True) -> str:
    res = subprocess.run(
        ["git", "-C", str(repo), *args],
        capture_output=True,
        text=True,
        check=check,
    )
    return res.stdout.strip()


def zip_directory(src_dir: Path, dst_zip: Path) -> None:
    skip_dirs = {"__pycache__", ".pytest_cache", ".mypy_cache", ".ruff_cache"}
    with zipfile.ZipFile(dst_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for root, dirs, files in os.walk(src_dir):
            dirs[:] = sorted(d for d in dirs if d not in skip_dirs)
            for fname in sorted(files):
                fpath = Path(root) / fname
                rel = fpath.relative_to(src_dir)
                zf.write(fpath, arcname=str(rel))


def verify_drive_mounted(drive_root: Path) -> None:
    if not Path("/content/drive/MyDrive").exists():
        raise RuntimeError(
            "Google Drive is NOT mounted at /content/drive/MyDrive. "
            "Mount Drive first before running backups."
        )
    drive_root.mkdir(parents=True, exist_ok=True)


def create_checkpoint(
    phase: str,
    repo: Path = REPO_DEFAULT,
    drive_root: Path = DRIVE_BACKUP_DEFAULT,
    note: str = "",
    verify_restore: bool = False,
    mirror_tree: bool = True,
) -> Path:
    verify_drive_mounted(drive_root)
    res_dir = repo / "research" / "autonomous-engine"
    if not res_dir.exists():
        raise FileNotFoundError(f"Research directory not found: {res_dir}")

    branch = run_git(repo, ["rev-parse", "--abbrev-ref", "HEAD"])
    if branch != BRANCH_NAME:
        raise RuntimeError(f"Expected branch {BRANCH_NAME}, got {branch}")

    head_sha = run_git(repo, ["rev-parse", "HEAD"])
    short_sha = run_git(repo, ["rev-parse", "--short", "HEAD"])
    status_porcelain = run_git(repo, ["status", "--porcelain"])
    ts = time.strftime("%Y%m%dT%H%M%SZ", time.gmtime())

    gen_name = f"{phase}_{ts}_{short_sha}"
    gen_dir = drive_root / gen_name
    if gen_dir.exists():
        raise FileExistsError(f"Refusing to overwrite existing backup generation: {gen_dir}")
    gen_dir.mkdir(parents=True, exist_ok=False)

    with tempfile.TemporaryDirectory(prefix="engawa_ckpt_") as tmp:
        tmp_path = Path(tmp)
        local_zip = tmp_path / f"engawa_{gen_name}.zip"
        local_bundle = tmp_path / f"engawa_{gen_name}.bundle"

        zip_directory(res_dir, local_zip)
        # Full branch bundle including HEAD so `git clone` checks out cleanly
        run_git(
            repo,
            ["bundle", "create", str(local_bundle), "HEAD", f"refs/heads/{BRANCH_NAME}"],
        )
        run_git(repo, ["bundle", "verify", str(local_bundle)])

        dst_zip = gen_dir / local_zip.name
        dst_bundle = gen_dir / local_bundle.name
        shutil.copy2(local_zip, dst_zip)
        shutil.copy2(local_bundle, dst_bundle)

        # Verify copied archive and bundle match local SHA-256 byte-for-byte
        zip_sha_local = sha256_file(local_zip)
        zip_sha_drive = sha256_file(dst_zip)
        assert zip_sha_local == zip_sha_drive, "ZIP SHA-256 mismatch on Google Drive!"

        bundle_sha_local = sha256_file(local_bundle)
        bundle_sha_drive = sha256_file(dst_bundle)
        assert bundle_sha_local == bundle_sha_drive, "Git bundle SHA-256 mismatch on Google Drive!"

    # Mirror directory for direct inspection on Drive (skip caches)
    mirrored_files = 0
    if mirror_tree:
        mirror_dst = gen_dir / "autonomous-engine"
        shutil.copytree(
            res_dir,
            mirror_dst,
            ignore=shutil.ignore_patterns("__pycache__", ".pytest_cache", "*.pyc"),
        )
        mirrored_files = sum(1 for p in mirror_dst.rglob("*") if p.is_file())

    # Copy restore guide to top level of generation dir if present
    restore_doc = res_dir / "docs" / "RESTORE_PROCEDURE.md"
    if restore_doc.exists():
        shutil.copy2(restore_doc, gen_dir / "RESTORE_PROCEDURE.md")

    manifest: dict[str, Any] = {
        "generation": gen_name,
        "phase": phase,
        "timestamp_utc": ts,
        "branch": branch,
        "commit_sha": head_sha,
        "short_sha": short_sha,
        "dirty_working_tree": bool(status_porcelain),
        "note": note,
        "mirrored_file_count": mirrored_files,
        "artifacts": {
            dst_zip.name: {
                "size_bytes": dst_zip.stat().st_size,
                "sha256": zip_sha_drive,
            },
            dst_bundle.name: {
                "size_bytes": dst_bundle.stat().st_size,
                "sha256": bundle_sha_drive,
            },
        },
    }

    manifest_path = gen_dir / "manifest_sha256.json"
    manifest_bytes = json.dumps(manifest, indent=2, ensure_ascii=False).encode("utf-8")
    manifest_path.write_bytes(manifest_bytes)
    assert manifest_path.read_bytes() == manifest_bytes, "Manifest read-back failed!"

    # Append to generation index log (append-only, never overwrites previous entries)
    index_path = drive_root / "BACKUP_INDEX.jsonl"
    with index_path.open("a", encoding="utf-8") as f:
        f.write(json.dumps(manifest, ensure_ascii=False) + "\n")
        f.flush()
        os.fsync(f.fileno())

    print(f"[PERSIST OK] Generation: {gen_dir}")
    print(f"  ZIP:    {dst_zip.name} ({dst_zip.stat().st_size:,} B) sha256={zip_sha_drive[:16]}...")
    print(f"  BUNDLE: {dst_bundle.name} ({dst_bundle.stat().st_size:,} B) sha256={bundle_sha_drive[:16]}...")
    print(f"  MIRROR: {mirrored_files} files")

    if verify_restore:
        run_restore_test(gen_dir, dst_zip, dst_bundle, head_sha)

    return gen_dir


def run_restore_test(gen_dir: Path, dst_zip: Path, dst_bundle: Path, expected_sha: str) -> None:
    """Verify full recovery from Google Drive ZIP + Git bundle in an isolated temp dir."""
    with tempfile.TemporaryDirectory(prefix="engawa_restore_verify_") as tmp:
        tmp_path = Path(tmp)
        # 1. Verify manifest SHA-256 matches actual Drive files
        manifest = json.loads((gen_dir / "manifest_sha256.json").read_text(encoding="utf-8"))
        for fname, info in manifest["artifacts"].items():
            actual = sha256_file(gen_dir / fname)
            assert actual == info["sha256"], f"SHA-256 mismatch on {fname}!"

        # 2. Clone from Git bundle
        restored_repo = tmp_path / "restored_repo"
        subprocess.run(
            ["git", "clone", "-b", BRANCH_NAME, str(dst_bundle), str(restored_repo)],
            check=True,
            capture_output=True,
            text=True,
        )
        restored_sha = run_git(restored_repo, ["rev-parse", "HEAD"])
        assert restored_sha == expected_sha, f"Restored SHA {restored_sha} != {expected_sha}"

        # 3. Extract ZIP archive and check key files
        unzipped = tmp_path / "unzipped"
        with zipfile.ZipFile(dst_zip, "r") as zf:
            zf.extractall(unzipped)
        extracted_count = sum(1 for p in unzipped.rglob("*") if p.is_file())
        assert extracted_count > 10, f"Unexpectedly few files in ZIP: {extracted_count}"
        assert (unzipped / "README.md").exists(), "README.md missing in restored ZIP"

        print(
            f"[RESTORE TEST OK] Cloned git bundle -> HEAD={restored_sha[:12]} | "
            f"Unzipped {extracted_count} files | SHA-256 manifest verified."
        )


def main() -> int:
    parser = argparse.ArgumentParser(description="Engawa research generational Drive backup")
    parser.add_argument("--phase", required=True, help="Phase label, e.g. phase0_init, phase1_v1")
    parser.add_argument("--repo", type=Path, default=REPO_DEFAULT)
    parser.add_argument("--drive-root", type=Path, default=DRIVE_BACKUP_DEFAULT)
    parser.add_argument("--note", default="")
    parser.add_argument("--verify-restore", action="store_true")
    parser.add_argument("--no-mirror", action="store_true")
    args = parser.parse_args()

    create_checkpoint(
        phase=args.phase,
        repo=args.repo,
        drive_root=args.drive_root,
        note=args.note,
        verify_restore=args.verify_restore,
        mirror_tree=not args.no_mirror,
    )
    return 0


if __name__ == "__main__":
    sys.exit(main())
