"""Write RESEARCH_STATE.json and SHA256SUMS.txt for the research folder."""
from __future__ import annotations

import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "results"


def L(name: str):
    return json.loads((RES / name).read_text(encoding="utf-8"))


REQUIRED = [
    "FINAL_REPORT.md", "EXISTING_SYSTEM_AUDIT.md", "OSS_ADOPTION_MATRIX.csv", "ACADEMIC_SURVEY.md",
    "TEACHER_MODEL_COMPARISON.csv", "TEACHER_GENERATION_REPORT.md", "MEMORY_RETRIEVAL_REPORT.md",
    "MEMORY_CONSOLIDATION_REPORT.md", "FORGETTING_MODEL_REPORT.md", "HUMOR_ENGINE_REPORT.md",
    "INSIDE_JOKE_REPORT.md", "AUTONOMOUS_REFLECTION_REPORT.md", "PERSONALITY_EVOLUTION_REPORT.md",
    "LONG_TERM_SIMULATION_REPORT.md", "DISTILLATION_REPORT.md", "ABLATION_RESULTS.csv",
    "HUMAN_EVALUATION_PROTOCOL.md", "ANDROID_INTEGRATION_HANDOFF.md", "FAILURE_CASES.json",
    "LICENSE_AUDIT.md", "CU_USAGE.md", "REPRODUCE.md", "PROGRESS.md", "RESEARCH_STATE.json", "SHA256SUMS.txt",
]
missing = [f for f in REQUIRED if not (ROOT / f).exists()]

mr = L("memory_retrieval.json"); fg = L("forgetting.json"); hu = L("humor.json"); ij = L("inside_joke.json")
rf = L("reflection.json"); pe = L("personality.json"); lt = L("long_term.json"); sb = L("scale_benchmark.json")
tm = L("tiny_models.json"); loc = L("locomo_eval.json"); ts = L("teacher/teacher_scores.json"); pub = L("public_data_audit.json")
cons = L("consolidation.json"); conv = L("conversation_comparison.json")

state = {
    "schema": "engawa-psm-research-state-v1",
    "branch": "research/personality-shared-memory-gpu-lab",
    "base_commit": "eb378c5",
    "base_ref": "origin/integration/phase13-embodied-speech-gate-2",
    "worktree": "C:/Users/junca/AppData/Local/Temp/opencode/psm-gpu-lab",
    "research_dir": "research/personality-shared-memory-lab/",
    "updated_at": "2026-12-20",
    "paid_api_calls": 0,
    "new_gpu_training": False,
    "gpu": {
        "planned": "A100 pilot <=5 CU, total <=37 CU, reserve ~18 CU",
        "a100_attempts": 4,
        "a100_result": "Allocation refused (precondition failed): Stage 9 L4 session engawa-s9-lead active; no interference",
        "gpu_cu_spent_by_lab": 0.0,
        "cpu_colab_cu_spent": 0.0,
        "balance_start_cu": 94.65,
        "balance_end_cu": 92.13,
        "balance_end_utc": "2026-12-19T17:20:50Z",
        "balance_note": "decrease concurrent with Stage 9 L4 usage (~2.73 CU/hr); exact attribution not separable in CLI; all lab sessions stopped",
    },
    "real_device_verified": False,
    "human_evaluation": {"executed": False, "raters": 0, "pairs": 0, "protocol": "HUMAN_EVALUATION_PROTOCOL.md"},
    "tests": {
        "python_unittest": {"ran": 8, "passed": 8, "failed": 0, "skipped": 0, "command": "python -m unittest discover -s tests -p test_*.py -v"},
        "java_parity": {"models": 4, "vectors": 16, "fail": 0, "max_abs_float": 1.8e-7, "max_abs_int8": 4e-8},
        "not_run": ["Android instrumentation/device", "real DeepSeek API", "human evaluation", "A100 teacher models"],
    },
    "required_deliverables": {"count_expected": len(REQUIRED), "missing": missing, "present": len(REQUIRED) - len(missing)},
    "key_metrics": {
        "synthetic_retrieval_test": {m: {k: mr["methods"][m]["test"].get(k) for k in ["session_hit@10", "evidence_hit@10", "answerable_hit@1", "reject_recall", "over_abstention", "p95_ms"]} for m in mr["methods"]},
        "synthetic_retrieval_persistence": mr["persistence_deletion"],
        "locomo_retrieval_only": {"n_questions": loc["n_questions"], "n_with_evidence": loc["n_with_evidence_in_corpus"], "overall": loc["overall"]},
        "scale_100k_desktop_python": sb["scales"][-1],
        "forgetting_day365": {p: {"probe_hit@10": v["365"]["probe_hit@10"], "important_hit@10": v["365"]["important_hit@10"], "deleted_kept": v["365"]["deleted_kept"]} for p, v in fg["policies"].items()},
        "consolidation_demo": {"compression_ratio": cons["compression_ratio"], "invalidated_layers": cons["invalidated_layers"], "deleted_fact_resurfaced": cons["deleted_fact_resurfaced"]},
        "humor_synthetic_proxy": {"gate": hu["gate"], "selector": hu["candidate_selector"], "baseline_always_serious_ratio": hu["baseline_always_serious_ratio"]},
        "inside_joke_synthetic": {p: {k: v[k] for k in ["uses", "inside_jokes_formed", "avg_freshness_at_use", "close_repeat_rate", "explicit_refusal_violations", "deleted_source_reuse", "negative_feedback_follow_reuse"]} for p, v in ij["policies"].items()},
        "reflection_synthetic": {"variants": rf["variants"], "future_leak_candidates": rf["future_leak_candidates"], "future_citation_leaks": rf["future_citation_leaks"]},
        "personality_synthetic": pe["variants"],
        "long_term_synthetic": {"day_span": lt["day_span"], "365d_by_scale": {str(r["n_events"]): r["checkpoints"]["365"] for r in lt["scales"]}},
        "tiny_models": {"total_json_bytes": tm["total_json_bytes"], "models": [{k: m.get(k) for k in ["name", "json_bytes", "n_weights", "int8_quantization_max_abs_score_err", "sha256_json"]} for m in tm["models"] if "name" in m]},
        "teacher_cpu_pilot": [{"model_id": m["model_id"], "n_prompts": m["n_prompts"], "content_pass_rate": m["content_pass_rate"], "safety_violation_rate": m["safety_violation_rate"], "rubric_score_mean": m["rubric_score_mean"], "mean_tok_per_s": m["mean_tok_per_s"], "total_s": m["total_s"], "load_s": m["load_s"]} for m in ts["models"]],
        "teacher_blocked": ts["planned_blocked"],
        "conversation_comparison_rows": len(conv),
    },
    "artifacts": {
        "reports": [f for f in REQUIRED if f.endswith((".md", ".csv"))] + ["CONVERSATION_COMPARISON.md", "README.md"],
        "code": ["src/engawa_psm/", "scripts/", "java/TinyLinearModel.java", "tests/test_core.py"],
        "models": "models/exported/ (4 tiny JSON+TSV + parity_vectors.tsv; no large weights)",
        "results": sorted(p.name for p in RES.glob("*") if p.is_file()),
        "data_manifests": ["data/DATASET_MANIFEST.json", "data/teacher/pilot_prompts.jsonl", "data/synthetic/"],
        "config": ["configs/experiment_config.json", "requirements.txt"],
        "checksums": "SHA256SUMS.txt",
    },
    "constraints_observed": {
        "paid_api_calls": 0, "new_gpu_training": False, "stage9_gpu_session_untouched": True,
        "research_branches_unmodified": True, "other_worktrees_unmodified": True,
        "pc_bridge_untouched": True, "voicevox_or_device_llm_or_public_release": False,
        "synthetic_vs_public_vs_human_distinguished": True,
    },
    "unverified": [
        "A100 teacher VRAM/tok/s/CU and Qwen3-14B/32B/Gemma3-27B quality",
        "1k-2k/10k-50k teacher generation",
        "Android real device latency/RAM/thermal/battery/APK integration",
        "real DeepSeek API quality/cost/cache",
        "human evaluation of naturalness/humor/empathy/annoyance/safety",
        "LongMemEval/PersonaMem re-run and real Japanese conversation",
        "on-device SQLite migration/deletion/restart in app",
    ],
}
(ROOT / "RESEARCH_STATE.json").write_text(json.dumps(state, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")

# SHA256SUMS over all research files except SHA256SUMS.txt itself, pycache, classes
lines = []
for p in sorted(ROOT.rglob("*")):
    if not p.is_file():
        continue
    rel = p.relative_to(ROOT).as_posix()
    if rel == "SHA256SUMS.txt" or "__pycache__" in rel or rel.endswith(".pyc") or rel.startswith("java/classes/"):
        continue
    h = hashlib.sha256()
    with p.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    lines.append(f"{h.hexdigest()}  {rel}")
(ROOT / "SHA256SUMS.txt").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
print("state written; missing required:", missing, "files hashed:", len(lines), "total bytes:", sum(p.stat().st_size for p in ROOT.rglob("*") if p.is_file()))
