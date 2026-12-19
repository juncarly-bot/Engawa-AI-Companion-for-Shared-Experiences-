from __future__ import annotations

import hashlib
import json
import subprocess
from pathlib import Path


def run(cmd: list[str], cwd: Path | None = None, timeout: int = 300, env: dict | None = None):
    return subprocess.run(cmd, cwd=str(cwd) if cwd else None, capture_output=True, timeout=timeout, env=env)


def decode(data: bytes) -> str:
    for enc in ("utf-8", "cp932", "utf-8", "latin-1"):
        try:
            return data.decode(enc)
        except Exception:
            continue
    return data.decode("utf-8", errors="replace")


class Completed:
    def __init__(self, proc: subprocess.CompletedProcess):
        self.returncode = proc.returncode
        self.stdout_text = decode(proc.stdout or b"")
        self.stderr_text = decode(proc.stderr or b"")


def run_text(cmd: list[str], cwd: Path | None = None, timeout: int = 300, env: dict | None = None) -> Completed:
    return Completed(subprocess.run(cmd, cwd=str(cwd) if cwd else None, capture_output=True, timeout=timeout, env=env))


def read_json(path: Path, default=None):
    if not Path(path).exists():
        return default
    return json.loads(Path(path).read_text(encoding="utf-8"))


def write_json(path: Path, data) -> None:
    path = Path(path)
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(json.dumps(data, ensure_ascii=False, indent=2), encoding="utf-8")


def sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        for chunk in iter(lambda: f.read(1 << 20), b""):
            h.update(chunk)
    return h.hexdigest()


def sha256_text(text: str) -> str:
    return hashlib.sha256(text.encode("utf-8")).hexdigest()
