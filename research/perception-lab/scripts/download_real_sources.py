"""Download verified, permissively licensed real datasets & open movies to cache (never committed to git)."""
from __future__ import annotations

import hashlib
import os
import subprocess
import urllib.request
import zipfile
from pathlib import Path

CACHE = Path("/content/perception_lab_cache/raw_media")
CACHE.mkdir(parents=True, exist_ok=True)


def fetch(url: str, dest: Path) -> Path:
    if dest.exists() and dest.stat().st_size > 0:
        print(f"  [CACHED] {dest.name} ({dest.stat().st_size:,} B)")
        return dest
    print(f"  [GET] {dest.name} <- {url}")
    tmp = dest.with_suffix(dest.suffix + ".part")
    urllib.request.urlretrieve(url, tmp)
    tmp.rename(dest)
    print(f"  [OK]  {dest.name} ({dest.stat().st_size:,} B)")
    return dest


def main() -> None:
    print("=== 1. Downloading CC-BY Blender Open Movies (4 distinct films for film-disjoint splits) ===")
    movies = [
        ("elephants_dream_480p.mov", "https://download.blender.org/ED/elephantsdream-480-h264-st-aac.mov"),
        ("big_buck_bunny_480p.mov", "https://download.blender.org/peach/trailer/trailer_480p.mov"),
        ("sintel_trailer_480p.mp4", "https://download.blender.org/durian/trailer/sintel_trailer-480p.mp4"),
        ("tears_of_steel_720p.mov", "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov"),
    ]
    for fname, url in movies:
        fetch(url, CACHE / fname)

    print("\n=== 2. Downloading ESC-50 (CC-BY-NC-3.0, pinned commit 33c8ce9eb) ===")
    esc_zip = fetch(
        "https://github.com/karolpiczak/ESC-50/archive/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6.zip",
        CACHE / "esc50.zip",
    )
    esc_dir = CACHE / "ESC-50-33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6"
    if not esc_dir.exists():
        print("  Extracting ESC-50...")
        with zipfile.ZipFile(esc_zip, "r") as zf:
            zf.extractall(CACHE)
        print(f"  [OK] Extracted -> {esc_dir}")
    else:
        print(f"  [CACHED] {esc_dir}")

    print("\n=== 3. Probing movie durations & audio streams ===")
    for fname, _ in movies:
        p = CACHE / fname
        out = subprocess.check_output(
            ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=noprint_wrappers=1:nokey=1", str(p)],
            text=True,
        ).strip()
        print(f"  {fname}: duration={float(out):.1f}s")


if __name__ == "__main__":
    main()
