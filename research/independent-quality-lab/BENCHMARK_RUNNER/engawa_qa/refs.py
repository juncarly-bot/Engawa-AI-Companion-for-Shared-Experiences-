"""Read-only git ref resolution and source extraction for evaluation.

Product sources are never modified: refs are materialised with `git archive` into an isolated
work directory and compiled there. The repository worktree only receives lab outputs under
research/independent-quality-lab/.
"""
from __future__ import annotations

import io
import os
import tarfile
import tempfile
from pathlib import Path

from .config import DEFAULT_REFS
from .util import run, sha256_text


def lab_root() -> Path:
    return Path(__file__).resolve().parents[2]


def repo_root() -> Path:
    """Git worktree root (research/independent-quality-lab -> worktree root)."""
    return lab_root().parents[1]


def git(args: list[str], cwd: Path | None = None, timeout: int = 120):
    cwd = cwd or repo_root()
    return run(["git", "-c", "core.quotepath=false"] + args, cwd=cwd, timeout=timeout)


def resolve_ref(ref: str) -> dict:
    sha = git(["rev-parse", "--verify", ref + "^{commit}"]).stdout_text.strip()
    if not sha or len(sha) < 7:
        raise RuntimeError(f"cannot resolve ref: {ref}")
    meta = git(["show", "-s", "--format=%H%x1f%an%x1f%aI%x1f%cI%x1f%s", sha]).stdout_text.strip().split("\x1f")
    return {"ref": ref, "commit": sha, "author": meta[1] if len(meta) > 1 else "",
            "authored_at": meta[2] if len(meta) > 2 else "", "committed_at": meta[3] if len(meta) > 3 else "",
            "subject": meta[4] if len(meta) > 4 else ""}


def detect_phase10() -> dict:
    """Check whether any Phase 10 ref exists using local refs only (no network / no credentials prompt)."""
    refs_out = git(["for-each-ref", "--format=%(refname)", "refs/heads", "refs/remotes", "refs/tags"]).stdout_text
    names = [line.strip() for line in refs_out.splitlines() if line.strip()]
    matches = sorted({n.replace("refs/remotes/origin/", "").replace("refs/heads/", "").replace("refs/tags/", "")
                      for n in names if any(k in n.lower() for k in ("phase10", "phase-10", "phase_10"))})
    log = git(["log", "--all", "--oneline", "--grep=Phase 10", "-i"]).stdout_text.strip()
    tag_matches = sorted({n.replace("refs/tags/", "") for n in names
                          if n.startswith("refs/tags/") and ("phase10" in n.lower() or "phase-10" in n.lower())})
    remote_total = sum(1 for n in names if n.startswith("refs/remotes/origin/"))
    return {"exists": bool(matches or log or tag_matches), "branches": matches,
            "log_matches": log.splitlines()[:5], "tags": tag_matches,
            "checked_remote_branches": remote_total,
            "checked_at_commit": resolve_ref("origin/main")["commit"],
            "method": "local refs (refs/heads, refs/remotes, refs/tags) + git log --all; no network call"}


def extract_ref(commit: str, dest: Path, paths: list[str] | None = None) -> Path:
    """Extract selected repository paths at a commit using git archive + tarfile (binary safe)."""
    dest = Path(dest)
    if dest.exists() and (dest / "engawa").exists():
        return dest
    dest.mkdir(parents=True, exist_ok=True)
    # Archive the whole tree snapshot of the commit (small for these refs; avoids missing optional paths).
    tar_path = dest / "_archive.tar"
    proc = git(["archive", "--format=tar", "-o", str(tar_path), commit])
    if proc.returncode != 0 or not tar_path.exists():
        raise RuntimeError(f"git archive failed for {commit}: {proc.stderr_text[:400]}")
    with tarfile.open(tar_path, "r:") as tf:
        tf.extractall(dest, filter="data")
    tar_path.unlink(missing_ok=True)
    return dest


def snapshot_hash(extracted: Path) -> str:
    """Deterministic hash of the extracted main source tree (for traceability)."""
    main = extracted / "engawa" / "app" / "src" / "main"
    entries = []
    for p in sorted(main.rglob("*")):
        if p.is_file():
            entries.append(p.relative_to(main).as_posix() + ":" + sha256_text(p.read_bytes().hex()))
    return sha256_text("\n".join(entries))


def default_workdir(tag: str = "run") -> Path:
    base = Path(tempfile.gettempdir()) / "engawa-quality-lab" / tag
    base.mkdir(parents=True, exist_ok=True)
    return base
