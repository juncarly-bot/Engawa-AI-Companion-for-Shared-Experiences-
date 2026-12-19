"""Write SHA256SUMS.txt for lab files (deterministic sorted relative paths)."""
from __future__ import annotations

import hashlib
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
SKIP_DIRS = {"__pycache__", ".git", "build"}


def digest(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def main() -> None:
    files = []
    for p in ROOT.rglob("*"):
        if not p.is_file():
            continue
        rel = p.relative_to(ROOT)
        if any(part in SKIP_DIRS for part in rel.parts):
            continue
        if rel.name in ("SHA256SUMS.txt", "run.log") or p.suffix in (".pyc", ".pyo"):
            continue
        files.append(rel)
    lines = [f"{digest(ROOT / rel)}  {rel.as_posix()}" for rel in sorted(files, key=lambda x: x.as_posix())]
    (ROOT / "SHA256SUMS.txt").write_text("\n".join(lines) + "\n", encoding="utf-8")
    print(f"wrote SHA256SUMS.txt ({len(lines)} files)")


if __name__ == "__main__":
    main()
