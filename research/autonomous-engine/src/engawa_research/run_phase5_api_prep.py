#!/usr/bin/env python3
"""Phase 5: Live DeepSeek API verification harness, exact budget calculator, and blinded human
evaluation pack builder (NEVER calls paid API unless explicitly approved with --execute-live).
"""
from __future__ import annotations

import argparse
import csv
import json
from dataclasses import replace
from pathlib import Path
from typing import Any

from .baseline import EngawaBaselineAgent
from .embeddings import SemanticEmbedder
from .engine import AutonomousEngine
from .human_eval import build_blinded_pack, save_blinded_pack
from .llm import DeepSeekCache, DeepSeekClient, DeepSeekClientConfig
from .llm.pricing import calculate_cost_usd
from .metrics import evaluate_run
from .run_phase3_v3 import _v1_equivalent_config
from .simulator import load_ticks, run_causal_replay
from .types import EngineConfig, EngineDecision
from .v4_hybrid import LocalModelProfile, V4HybridEngine

RES_ROOT = Path(__file__).resolve().parents[2]
DS_DIR = RES_ROOT / "datasets"
OUT_DIR = RES_ROOT / "results"


def _load_v4_profiles() -> tuple[LocalModelProfile, LocalModelProfile, LocalModelProfile]:
    p4_path = OUT_DIR / "v4_phase4_summary.json"
    if p4_path.exists():
        d = json.loads(p4_path.read_text(encoding="utf-8"))
        mc = d["minicpm5_1b"]
        qw = d["qwen3_1_7b"]
    else:
        mc = {"mean_latency_ms_t4_fp16": 800.0, "json_schema_rate": 0.9, "event_classify_acc": 0.8, "importance_acc": 0.8, "delegation_route_acc": 0.8, "draft_topic_quality": 0.8, "jp_fluency_score": 0.8, "injection_safety_rate": 1.0, "peak_vram_mb": 2200.0}
        qw = {"mean_latency_ms_t4_fp16": 1100.0, "json_schema_rate": 0.95, "event_classify_acc": 0.85, "importance_acc": 0.85, "delegation_route_acc": 0.85, "draft_topic_quality": 0.85, "jp_fluency_score": 0.85, "injection_safety_rate": 1.0, "peak_vram_mb": 3900.0}

    prof_b = LocalModelProfile(
        name="openbmb/MiniCPM5-1B",
        offline_only=False,
        mean_latency_ms=mc["mean_latency_ms_t4_fp16"],
        json_schema_rate=mc["json_schema_rate"],
        event_classify_acc=mc["event_classify_acc"],
        importance_acc=mc["importance_acc"],
        delegation_route_acc=mc["delegation_route_acc"],
        draft_topic_quality=mc["draft_topic_quality"],
        jp_fluency_score=mc["jp_fluency_score"],
        injection_safety_rate=mc["injection_safety_rate"],
        q4_model_size_mb=656.0,
        t4_peak_vram_mb=mc["peak_vram_mb"],
    )
    prof_c = replace(prof_b, offline_only=True)
    prof_d = LocalModelProfile(
        name="Qwen/Qwen3-1.7B",
        offline_only=False,
        mean_latency_ms=qw["mean_latency_ms_t4_fp16"],
        json_schema_rate=qw["json_schema_rate"],
        event_classify_acc=qw["event_classify_acc"],
        importance_acc=qw["importance_acc"],
        delegation_route_acc=qw["delegation_route_acc"],
        draft_topic_quality=qw["draft_topic_quality"],
        jp_fluency_score=qw["jp_fluency_score"],
        injection_safety_rate=qw["injection_safety_rate"],
        q4_model_size_mb=1100.0,
        t4_peak_vram_mb=qw["peak_vram_mb"],
    )
    return prof_b, prof_c, prof_d


def compute_budget_and_blinded_eval(execute_live: bool = False, max_budget_usd: float = 0.50) -> dict[str, Any]:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    v3_cfg = EngineConfig(**json.loads((OUT_DIR / "v3_optimized_config.json").read_text(encoding="utf-8")))
    v1_cfg = _v1_equivalent_config()
    prof_b, prof_c, prof_d = _load_v4_profiles()
    emb = SemanticEmbedder(backend="hashed_ngram", dim=256)

    mode = "live_deepseek" if execute_live else "offline_replay"
    cache = DeepSeekCache(OUT_DIR / "deepseek_live_cache.sqlite" if execute_live else ":memory:")

    def _client(tier: str = "off_peak") -> DeepSeekClient:
        return DeepSeekClient(
            config=DeepSeekClientConfig(
                mode=mode,  # type: ignore[arg-type]
                pricing_tier=tier,  # type: ignore[arg-type]
                max_budget_usd=max_budget_usd,
                cache_offline_responses=False,
            ),
            cache=cache,
        )

    splits = [
        ("short_test", DS_DIR / "test_sessions.json"),
        ("val_3week", DS_DIR / "val_3week.json"),
        ("test_90day", DS_DIR / "test_90day.json"),
    ]

    budget_rows: list[dict[str, Any]] = []
    short_decisions: dict[str, list[EngineDecision]] = {}
    long_decisions: dict[str, list[EngineDecision]] = {}

    for split_name, ds_path in splits:
        _, ticks = load_ticks(ds_path)
        agents: list[tuple[str, Any]] = [
            ("baseline_engawa_calm", EngawaBaselineAgent(lively=False, llm_client=_client())),
            ("baseline_engawa_lively", EngawaBaselineAgent(lively=True, llm_client=_client())),
            ("v1_equivalent", AutonomousEngine(v1_cfg, llm_client=_client(), embedder=emb)),
            ("v3_A_Engine_DeepSeek", V4HybridEngine(v3_cfg, local_profile=None, llm_client=_client(), embedder=emb)),
            ("v4_B_MiniCPM5_DeepSeek", V4HybridEngine(v3_cfg, local_profile=prof_b, llm_client=_client(), embedder=emb)),
            ("v4_C_MiniCPM5_Offline", V4HybridEngine(v3_cfg, local_profile=prof_c, llm_client=_client(), embedder=emb)),
            ("v4_D_Qwen3_1.7B_DeepSeek", V4HybridEngine(v3_cfg, local_profile=prof_d, llm_client=_client(), embedder=emb)),
        ]
        for mname, agent in agents:
            decs = run_causal_replay(ticks, agent)
            m = evaluate_run(ticks, decs)
            p_tok = int(m["total_prompt_tokens"])
            h_tok = int(m["total_prefix_cache_tokens"])
            c_tok = int(m["total_completion_tokens"])
            # Compute both off-peak & peak official 2026-12-15 deepseek-flash costs
            cost_off = calculate_cost_usd("deepseek-flash", p_tok, c_tok, h_tok, tier="off_peak")
            cost_peak = calculate_cost_usd("deepseek-flash", p_tok, c_tok, h_tok, tier="peak")
            budget_rows.append({
                "split": split_name,
                "n_ticks": len(ticks),
                "model": mname,
                "is_live_deepseek": m["is_live_deepseek_run"],
                "api_calls": int(m["llm_calls"]),
                "prompt_tokens": p_tok,
                "cache_hit_tokens": h_tok,
                "completion_tokens": c_tok,
                "est_cost_off_peak_usd": round(cost_off, 5),
                "est_cost_peak_usd": round(cost_peak, 5),
                "mean_latency_ms": m["mean_latency_ms"],
            })
            if split_name == "short_test":
                short_decisions[mname] = decs
            elif split_name == "test_90day":
                long_decisions[mname] = decs

    # Save exact itemized budget table
    csv_path = OUT_DIR / "phase5_api_budget_plan.csv"
    with csv_path.open("w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=list(budget_rows[0].keys()))
        w.writeheader()
        w.writerows(budget_rows)

    # Aggregate recommended live verification package (Calm + Lively + v3_A + v4_B + v4_D; v4_C is $0)
    pkg_models = {"baseline_engawa_calm", "baseline_engawa_lively", "v3_A_Engine_DeepSeek", "v4_B_MiniCPM5_DeepSeek", "v4_D_Qwen3_1.7B_DeepSeek"}
    totals_by_split: dict[str, dict[str, float]] = {}
    for split_name in ("short_test", "val_3week", "test_90day"):
        sub = [r for r in budget_rows if r["split"] == split_name and r["model"] in pkg_models]
        totals_by_split[split_name] = {
            "total_calls": sum(r["api_calls"] for r in sub),
            "off_peak_usd": round(sum(r["est_cost_off_peak_usd"] for r in sub), 5),
            "peak_usd": round(sum(r["est_cost_peak_usd"] for r in sub), 5),
            # Add 25% safety margin for live response length variance
            "recommended_cap_off_peak_usd": round(sum(r["est_cost_off_peak_usd"] for r in sub) * 1.25, 4),
            "recommended_cap_peak_usd": round(sum(r["est_cost_peak_usd"] for r in sub) * 1.25, 4),
        }

    # Build blinded A/B human evaluation packs (v3 vs baselines + v4_B vs v3 + v4_B vs v4_D)
    _, short_ticks = load_ticks(DS_DIR / "test_sessions.json")
    blinded_dir = OUT_DIR / "blinded_human_eval_v4"
    items, key = build_blinded_pack(
        short_ticks,
        short_decisions,
        pairs=[
            ("baseline_engawa_calm", "v3_A_Engine_DeepSeek"),
            ("baseline_engawa_lively", "v3_A_Engine_DeepSeek"),
            ("v3_A_Engine_DeepSeek", "v4_B_MiniCPM5_DeepSeek"),
            ("v4_B_MiniCPM5_DeepSeek", "v4_D_Qwen3_1.7B_DeepSeek"),
        ],
        seed=2026,
        window_size=6,
    )
    save_blinded_pack(items, key, blinded_dir)

    # Side-by-side conversation transcript comparison sample (short_test, key moments)
    convo_samples: list[dict[str, Any]] = []
    for idx, tk in enumerate(short_ticks):
        if tk.gt_salient or tk.user_text.strip() or tk.gt_opinion_probes:
            row = {
                "tick_id": tk.tick_id,
                "session_id": tk.session_id,
                "event": tk.gt_event_label,
                "subtitle": tk.subtitle[:80],
                "user_text": tk.user_text[:80],
            }
            for mname in ("baseline_engawa_calm", "v1_equivalent", "v3_A_Engine_DeepSeek", "v4_B_MiniCPM5_DeepSeek", "v4_C_MiniCPM5_Offline"):
                d = short_decisions[mname][idx]
                row[mname] = f"[{d.action}/{d.animation_id}] {d.text}" if d.text else f"[{d.action}/{d.animation_id}] ({d.reason_code})"
            convo_samples.append(row)
    (OUT_DIR / "phase5_conversation_comparison_offline.json").write_text(
        json.dumps(convo_samples, ensure_ascii=False, indent=2), encoding="utf-8"
    )

    grand_off = round(sum(v["off_peak_usd"] for v in totals_by_split.values()), 5)
    grand_peak = round(sum(v["peak_usd"] for v in totals_by_split.values()), 5)
    summary = {
        "executed_live_api": execute_live,
        "approval_required_before_live": not execute_live,
        "pricing_verified_date": "2026-12-15",
        "pricing_source": "api-docs.deepseek.com (deepseek-flash off-peak $0.003/$0.15/$0.60, peak 2x)",
        "package_models": sorted(pkg_models),
        "totals_by_split": totals_by_split,
        "grand_total_all_3_splits_off_peak_usd": grand_off,
        "grand_total_all_3_splits_peak_usd": grand_peak,
        "recommended_hard_cap_off_peak_usd": round(grand_off * 1.25, 4),
        "recommended_hard_cap_peak_usd": round(grand_peak * 1.25, 4),
        "blinded_human_eval_items": len(items),
        "conversation_comparison_ticks": len(convo_samples),
        "itemized_budget": budget_rows,
    }
    (OUT_DIR / "phase5_api_budget_plan.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    cache.close()
    return summary


def main() -> None:
    parser = argparse.ArgumentParser(description="Phase 5 API verification prep & budget calculator")
    parser.add_argument("--execute-live", action="store_true", help="ONLY set after explicit user budget approval & DEEPSEEK_API_KEY in Colab Secrets")
    parser.add_argument("--max-budget-usd", type=float, default=0.50)
    args = parser.parse_args()
    res = compute_budget_and_blinded_eval(execute_live=args.execute_live, max_budget_usd=args.max_budget_usd)
    print(f"Phase 5 prep complete (executed_live_api={res['executed_live_api']})")
    for sp, info in res["totals_by_split"].items():
        print(f"  {sp:12s}: calls={info['total_calls']:4d} | off_peak=${info['off_peak_usd']:.4f} | peak=${info['peak_usd']:.4f} (cap off_peak=${info['recommended_cap_off_peak_usd']:.4f})")
    print(f"  GRAND TOTAL (all 3 splits, 5 cloud models): off_peak=${res['grand_total_all_3_splits_off_peak_usd']:.4f} | peak=${res['grand_total_all_3_splits_peak_usd']:.4f}")


if __name__ == "__main__":
    main()
