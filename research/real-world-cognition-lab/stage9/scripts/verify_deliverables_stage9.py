"""Verify Stage-9 deliverables: normalize text line endings to LF, regenerate results/SHA256SUMS.txt for all files
(except itself / __pycache__), verify required deliverables exist and all hashes match."""
from __future__ import annotations
import hashlib, sys
from pathlib import Path
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]
REQUIRED = ["FINAL_REPORT.md", "STAGE8_VS_STAGE9.md", "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "OSS_TECHNOLOGY_SURVEY.md",
            "TEACHER_DISTILLATION_REPORT.md", "LICENSE_AUDIT.md", "FAILURE_ANALYSIS.md", "ANDROID_INTEGRATION_HANDOFF.md",
            "SPEECH_GATE_INTEGRATION.md", "END_TO_END_REPORT.md", "CU_USAGE.md", "REPRODUCE.md", "RESEARCH_STATE.json", "PROGRESS.md"]

def main(write=True):
    for d in list(S9.rglob("__pycache__")):
        if d.is_dir():
            import shutil; shutil.rmtree(d, ignore_errors=True)
    text_exts = {".md", ".json", ".csv", ".py", ".jsonl", ".txt", ".yaml", ".yml", ".sh"}
    fixed = 0
    for p in S9.rglob("*"):
        if p.is_file() and p.suffix.lower() in text_exts:
            b = p.read_bytes()
            if b"\r\n" in b:
                p.write_bytes(b.replace(b"\r\n", b"\n")); fixed += 1
    out = S9 / "results" / "SHA256SUMS.txt"; lines = []
    for p in sorted(S9.rglob("*")):
        if not p.is_file(): continue
        rel = p.relative_to(S9).as_posix()
        if rel == "results/SHA256SUMS.txt" or "__pycache__" in p.parts: continue
        lines.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {rel}")
    if write: out.write_bytes(("\n".join(lines) + "\n").encode("utf-8"))
    missing = [r for r in REQUIRED if not (S9 / r).exists()]
    bad = 0
    if out.exists():
        for ln in out.read_text(encoding="utf-8").splitlines():
            parts = ln.split("  ", 1)
            if len(parts) != 2: bad += 1; continue
            h, rel = parts; fp = S9 / rel
            if not fp.exists() or hashlib.sha256(fp.read_bytes()).hexdigest() != h: bad += 1
    print(f"crlf_fixed={fixed} sha_entries={len(lines)} missing_required={missing} bad_hashes={bad}")
    if missing or bad: sys.exit(1)

if __name__ == "__main__":
    main(write="--check" not in sys.argv)
