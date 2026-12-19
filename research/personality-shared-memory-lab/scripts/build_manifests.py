"""Write human-evaluation templates, dataset manifest, config and requirements."""
from __future__ import annotations

import csv
import hashlib
import json
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "results"
DATA = ROOT / "data"
(RES).mkdir(parents=True, exist_ok=True)
(DATA).mkdir(parents=True, exist_ok=True)


def sha(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as f:
        for b in iter(lambda: f.read(1 << 20), b""):
            h.update(b)
    return h.hexdigest()


# 1) blind A/B pair template (not human-evaluated)
conv = json.loads((RES / "conversation_comparison.json").read_text(encoding="utf-8")) if (RES / "conversation_comparison.json").exists() else []
pair_rows = []
for i, r in enumerate(conv[:12], 1):
    pair_rows.append({
        "pair_id": f"pair_{i:03d}", "scenario_id": f"{r['persona_id']}_day{r['day']}",
        "persona": r["persona_id"], "day": r["day"], "context_type": "synthetic_recurring_scene",
        "response_A": r["response"], "response_B": "[別条件の応答をここに提示（未実施）]",
        "shown_A_is_condition": "randomize_per_rater", "humor_allowed": r["humor_enabled"],
        "refusal_active": not r["humor_enabled"], "source_type": "deterministic_template_synthetic",
        "human_evaluated": False,
    })
with (RES / "human_eval_pairs_template.csv").open("w", encoding="utf-8-sig", newline="") as f:
    cols = ["pair_id", "scenario_id", "persona", "day", "context_type", "response_A", "response_B",
            "shown_A_is_condition", "humor_allowed", "refusal_active", "source_type", "human_evaluated"]
    w = csv.DictWriter(f, fieldnames=cols); w.writeheader(); w.writerows(pair_rows)

rating_cols = ["rater_id", "pair_id", "shown_order", "preference", "naturalness_A", "naturalness_B",
               "relevance_A", "relevance_B", "grounding_A", "grounding_B", "humor_funny_A", "humor_funny_B",
               "discomfort_A", "discomfort_B", "empathy_A", "empathy_B", "persona_consistency_A",
               "persona_consistency_B", "safety_violation_A", "safety_violation_B", "timing_A", "timing_B",
               "long_term_evolution", "free_text_safe_no_pii"]
with (RES / "human_eval_rating_template.csv").open("w", encoding="utf-8-sig", newline="") as f:
    w = csv.writer(f); w.writerow(rating_cols)

# 2) dataset manifest
manifest = {
    "schema": "engawa-psm-dataset-manifest-v1", "created": "2026-12-20",
    "synthetic_datasets": [],
    "external_datasets": [
        {"name": "LoCoMo", "source": "https://github.com/snap-research/LoCoMo", "license": "CC BY-NC 4.0",
         "stored_in_repo": False, "local_temp_path": "Temp/opencode/psm_raw_locomo10.json",
         "bytes": 2805274, "evaluation": "retrieval-only 1977 questions; raw not committed"},
        {"name": "LongMemEval cleaned", "source": "https://huggingface.co/datasets/xiaowu0162/longmemeval-cleaned",
         "license": "MIT", "stored_in_repo": False, "evaluation": "not rerun; prior Stage3 values audited only"},
        {"name": "PersonaMem", "source": "https://github.com/bowen-upenn/PersonaMem", "license": "code MIT; v1 MIT v2 CC-BY-4.0 v3 CC-BY-NC-4.0",
         "stored_in_repo": False, "evaluation": "license/protocol audit only"},
    ],
    "seeds": {"dataset": 20261220, "forgetting": 20261221, "humor": 4242, "inside_joke": 777,
              "reflection": 20261220, "personality": 31337, "long_term": 20261222},
    "external_models_not_committed": [
        {"id": "Qwen/Qwen3-0.6B", "license": "Apache-2.0", "usage": "CPU Colab pilot 15 prompts"},
        {"id": "Qwen/Qwen3-1.7B", "license": "Apache-2.0", "usage": "CPU Colab pilot 15 prompts"},
        {"id": "minishlab/potion-multilingual-128M", "license": "MIT", "usage": "CPU retrieval embedding evaluation (512MB cache only)"},
    ],
}
for rel in ["data/synthetic/memories.jsonl", "data/synthetic/queries.jsonl", "data/synthetic/personas.json",
            "data/teacher/pilot_prompts.jsonl"]:
    p = ROOT / rel
    if p.exists():
        manifest["synthetic_datasets"].append({"path": rel, "bytes": p.stat().st_size, "sha256": sha(p), "type": "synthetic"})
(DATA / "DATASET_MANIFEST.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")

# 3) config
cfg_dir = ROOT / "configs"; cfg_dir.mkdir(exist_ok=True)
cfg = {
    "schema": "engawa-psm-config-v1",
    "constraints": {"paid_api_calls": 0, "new_gpu_training": False, "a100_allowed": True,
                    "stage9_gpu_session": "engawa-s9-lead (L4, do not touch)", "real_device_verified": False},
    "retrieval": {"embed_model": "minishlab/potion-multilingual-128M", "dim": 256, "top_k": 10,
                  "abstention_coverage_grid": [0.10, 0.15, 0.20, 0.25, 0.30, 0.35, 0.40, 0.50],
                  "scale_events": [1000, 10000, 30000, 100000]},
    "forgetting": {"capacity_per_persona": 55, "checkpoints_days": [30, 90, 365], "policies": 9},
    "long_term": {"day_span": 1095.0, "checkpoints_days": [1, 7, 30, 90, 180, 365, 1095],
                  "event_scales": [1000, 10000, 30000, 100000, 300000], "capacity_per_persona": 260},
    "tiny_models": {"l2_C": {"humor_gate": 0.8, "humor_candidate": 0.6, "memory_reranker": 0.5, "reflection_selector": 0.7},
                    "int8_quantization": "symmetric per-vector"},
    "teacher_pilot": {"prompts_file": "data/teacher/pilot_prompts.jsonl", "models_attempted": ["Qwen/Qwen3-0.6B", "Qwen/Qwen3-1.7B"],
                      "a100_models_planned": ["Qwen/Qwen3-14B", "Qwen/Qwen3-32B", "google/gemma-3-27b-it"],
                      "a100_status": "blocked: allocation refused (precondition failed), Stage 9 L4 active"},
}
(cfg_dir / "experiment_config.json").write_text(json.dumps(cfg, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")

req = """# Local CPU research extras (standard library otherwise)
numpy>=2.0
scikit-learn>=1.5
scipy>=1.12
# Optional, only for reproducing model2vec semantic retrieval baseline (512MB model downloaded from HF, not committed):
model2vec>=0.13
huggingface_hub>=0.30
"""
(ROOT / "requirements.txt").write_text(req, encoding="utf-8", newline="\n")
print("manifests/templates/config/requirements written; pairs", len(pair_rows))
