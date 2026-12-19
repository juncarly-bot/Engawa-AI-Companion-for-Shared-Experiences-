"""Read-only git ref resolution / source extraction for the End-to-End Experience Lab.

Product sources are never modified: refs are materialised via `git archive` into an isolated
temporary work directory and compiled there. Only outputs under
`research/end-to-end-experience-lab/` are written into the repository.
"""
from __future__ import annotations

import tempfile
import tarfile
from pathlib import Path

from .util import run_text, sha256_text


def lab_root() -> Path:
    return Path(__file__).resolve().parents[2]


def repo_root() -> Path:
    return lab_root().parents[1]


def git(args: list[str], cwd: Path | None = None, timeout: int = 180):
    return run_text(["git", "-c", "core.quotepath=false"] + args, cwd=cwd or repo_root(), timeout=timeout)


def resolve_ref(ref: str) -> dict:
    sha_r = git(["rev-parse", "--verify", ref + "^{commit}"])
    sha = sha_r.stdout_text.strip()
    if sha_r.returncode != 0 or not sha or len(sha) < 7:
        raise RuntimeError(f"cannot resolve ref: {ref}: {sha_r.stderr_text[:200]}")
    meta = git(["show", "-s", "--format=%H%x1f%an%x1f%aI%x1f%cI%x1f%s", sha]).stdout_text.strip().split("\x1f")
    return {
        "ref": ref, "commit": sha,
        "author": meta[1] if len(meta) > 1 else "",
        "authored_at": meta[2] if len(meta) > 2 else "",
        "committed_at": meta[3] if len(meta) > 3 else "",
        "subject": meta[4] if len(meta) > 4 else "",
    }


def detect_phase10() -> dict:
    """Local refs only (no network). Checks branch/tag names and commit subjects for Phase 10."""
    refs_out = git(["for-each-ref", "--format=%(refname)", "refs/heads", "refs/remotes", "refs/tags"]).stdout_text
    names = [line.strip() for line in refs_out.splitlines() if line.strip()]
    matches = sorted({
        n.replace("refs/remotes/origin/", "").replace("refs/heads/", "").replace("refs/tags/", "")
        for n in names if any(k in n.lower() for k in ("phase10", "phase-10", "phase_10"))
    })
    log = git(["log", "--all", "--oneline", "--grep=Phase 10", "-i"]).stdout_text.strip()
    remote_total = sum(1 for n in names if n.startswith("refs/remotes/origin/"))
    checked_main = ""
    try:
        checked_main = resolve_ref("origin/main")["commit"]
    except Exception:
        pass
    return {
        "exists": bool(matches or log),
        "branches": matches,
        "log_matches": log.splitlines()[:10],
        "checked_remote_branches": remote_total,
        "checked_at_origin_main": checked_main,
        "method": "local refs (refs/heads, refs/remotes, refs/tags) + git log --all; no network call",
    }


def extract_ref(commit: str, dest: Path) -> Path:
    dest = Path(dest)
    marker = dest / ".extracted_commit"
    if marker.exists() and marker.read_text(encoding="utf-8").strip() == commit:
        return dest
    dest.mkdir(parents=True, exist_ok=True)
    tar_path = dest / "_archive.tar"
    proc = git(["archive", "--format=tar", "-o", str(tar_path), commit])
    if proc.returncode != 0 or not tar_path.exists():
        raise RuntimeError(f"git archive failed for {commit}: {proc.stderr_text[:400]}")
    with tarfile.open(tar_path, "r:") as tf:
        tf.extractall(dest, filter="data")
    tar_path.unlink(missing_ok=True)
    marker.write_text(commit, encoding="utf-8")
    return dest


def snapshot_hash(extracted: Path) -> str:
    """Deterministic hash of the extracted main source tree (traceability)."""
    main = Path(extracted) / "engawa" / "app" / "src" / "main"
    entries = []
    for p in sorted(main.rglob("*")):
        if p.is_file():
            entries.append(p.relative_to(main).as_posix() + ":" + sha256_text(p.read_bytes().hex()))
    return sha256_text("\n".join(entries))


def default_workdir(tag: str = "run") -> Path:
    base = Path(tempfile.gettempdir()) / "engawa-e2e-lab" / tag
    base.mkdir(parents=True, exist_ok=True)
    return base
