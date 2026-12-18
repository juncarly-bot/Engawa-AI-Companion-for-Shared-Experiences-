"""Normalize text line endings (LF), generate results/SHA256SUMS.txt (all files except itself/__pycache__), verify required deliverables."""
from __future__ import annotations
import hashlib, json, shutil, sys
from pathlib import Path
HERE = Path(__file__).resolve().parent; STAGE7 = HERE.parents[0]
REQUIRED = ["RESEARCH_PLAN.md", "PROGRESS.md", "STAGE6_AUDIT.md", "DATASET_MANIFEST.json", "LICENSE_AUDIT.md", "DATA_LEAKAGE_AUDIT.md", "TRACKING_REPORT.md", "REAL_GAME_REPORT.md", "FRAME_SELECTION_REPORT.md",
            "MULTI_SOURCE_AUDIO_REPORT.md", "ASR_REPORT.md", "WORLD_MODEL_REPORT.md", "REJECTION_V4_REPORT.md", "DISTILLATION_REPORT.md", "ANDROID_MODEL_HANDOFF.md", "INTEGRATED_TRIAL_REPORT.md",
            "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "FAILURE_ANALYSIS.md", "REPRODUCE.md", "CU_USAGE.md", "RESEARCH_STATE.json", "FINAL_REPORT.md"]

def main():
    # remove pycache
    for d in list(STAGE7.rglob("__pycache__")):
        if d.is_dir(): shutil.rmtree(d, ignore_errors=True)
    text_exts = {".md", ".json", ".csv", ".py", ".jsonl", ".txt", ".yaml", ".yml"}
    fixed = 0
    for p in STAGE7.rglob("*"):
        if p.is_file() and (p.suffix.lower() in text_exts or p.name == ".gitattributes"):
            b = p.read_bytes()
            if b"\r\n" in b:
                p.write_bytes(b.replace(b"\r\n", b"\n")); fixed += 1
    out = STAGE7 / "results" / "SHA256SUMS.txt"; lines = []
    for p in sorted(STAGE7.rglob("*")):
        if not p.is_file(): continue
        rel = p.relative_to(STAGE7).as_posix()
        if rel == "results/SHA256SUMS.txt" or "__pycache__" in p.parts: continue
        lines.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {rel}")
    out.write_bytes(("\n".join(lines) + "\n").encode("utf-8"))
    missing = [r for r in REQUIRED if not (STAGE7 / r).exists()]
    print("crlf_fixed", fixed, "sha_entries", len(lines), "missing_required", missing)
    if missing: sys.exit(1)

if __name__ == "__main__":
    main()
