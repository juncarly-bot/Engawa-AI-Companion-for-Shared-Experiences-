"""Verify Stage-8 deliverables: normalize text line endings (LF), regenerate results/SHA256SUMS.txt for all files
(except itself/__pycache__), verify required deliverables exist, and optionally re-check every hash."""
from __future__ import annotations
import hashlib, sys
from pathlib import Path
HERE = Path(__file__).resolve().parent; S8 = HERE.parents[0]
REQUIRED = ["RESEARCH_PLAN.md", "PROGRESS.md", "BASELINE_AUDIT.md", "DATASET_MANIFEST.json", "LICENSE_AUDIT.md", "DATA_LEAKAGE_AUDIT.md",
            "VISUAL_ATTENTION_REPORT.md", "ACTIVE_PERCEPTION_REPORT.md", "TEMPORAL_SCENE_GRAPH_REPORT.md", "OBJECT_TRACKING_REPORT.md",
            "GAME_AND_UI_UNDERSTANDING_REPORT.md", "AUDIO_EVENT_REPORT.md", "SPEECH_RECOGNITION_REPORT.md", "MULTIMODAL_FUSION_REPORT.md",
            "LONG_VIDEO_UNDERSTANDING_REPORT.md", "TEACHER_DISTILLATION_REPORT.md", "ANDROID_MODEL_HANDOFF.md", "END_TO_END_REPORT.md",
            "MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv", "FAILURE_ANALYSIS.md", "CU_USAGE.md", "REPRODUCE.md", "RESEARCH_STATE.json", "FINAL_REPORT.md"]

def main(write=True):
    for d in list(S8.rglob("__pycache__")):
        if d.is_dir():
            import shutil; shutil.rmtree(d, ignore_errors=True)
    text_exts = {".md", ".json", ".csv", ".py", ".jsonl", ".txt", ".yaml", ".yml", ".sh"}
    fixed = 0
    for p in S8.rglob("*"):
        if p.is_file() and p.suffix.lower() in text_exts:
            b = p.read_bytes()
            if b"\r\n" in b: p.write_bytes(b.replace(b"\r\n", b"\n")); fixed += 1
    out = S8 / "results" / "SHA256SUMS.txt"; lines = []
    for p in sorted(S8.rglob("*")):
        if not p.is_file(): continue
        rel = p.relative_to(S8).as_posix()
        if rel == "results/SHA256SUMS.txt" or "__pycache__" in p.parts: continue
        lines.append(f"{hashlib.sha256(p.read_bytes()).hexdigest()}  {rel}")
    if write: out.write_bytes(("\n".join(lines) + "\n").encode("utf-8"))
    missing = [r for r in REQUIRED if not (S8 / r).exists()]
    bad = 0
    if out.exists():
        for ln in out.read_text(encoding="utf-8").splitlines():
            parts = ln.split("  ", 1)
            if len(parts) != 2: bad += 1; continue
            h, rel = parts; fp = S8 / rel
            if not fp.exists() or hashlib.sha256(fp.read_bytes()).hexdigest() != h: bad += 1
    print(f"crlf_fixed={fixed} sha_entries={len(lines)} missing_required={missing} bad_hashes={bad}")
    if missing or bad: sys.exit(1)

if __name__ == "__main__":
    main(write="--check" not in sys.argv)
