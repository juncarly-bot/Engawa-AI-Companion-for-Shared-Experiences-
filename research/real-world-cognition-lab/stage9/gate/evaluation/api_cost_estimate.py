#!/usr/bin/env python3
"""Estimate API cost savings from the spontaneous speech gate without calling any paid API.

Separates gated proactive calls (affected by the speech gate) from non-gated calls
(user-requested chats / other API paths, unaffected). Prices are the documented
deepseek-flash table in Phase 13 ApiUsage.java (checked 2026-12-16); token/cache
assumptions are explicit and are NOT billed measurements (actual API calls: 0).
"""
from __future__ import annotations

import json
import pathlib
import sys

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402

OUT = EVAL_DIR / "api_cost_report.json"

# USD per 1M tokens from Phase 13 engawa/ApiUsage.java (checked 2026-12-16).
PRICES = {
    "peak": {"hit": 0.006, "miss": 0.30, "output": 1.20},
    "off_peak": {"hit": 0.003, "miss": 0.15, "output": 0.60},
}
JPY_PER_USD = 150.0  # provisional in ApiUsage.java


def cost_per_call_usd(input_tokens: float, cache_hit_rate: float, output_tokens: float, period: str) -> float:
    p = PRICES[period]
    hit = max(0.0, min(1.0, cache_hit_rate)) * input_tokens
    miss = max(0.0, input_tokens - hit)
    return (hit * p["hit"] + miss * p["miss"] + output_tokens * p["output"]) / 1_000_000.0


def summarize_gated(name, legacy, distilled, route_deliberate_ratio: float) -> dict:
    avoided = legacy - distilled
    reduction = avoided / legacy if legacy else 0.0
    profiles = {}
    for label, inp, hit, out in (
        ("phase12_mock_chat_profile", 1226.0, 0.8214, 61.2),
        ("bridge_short_profile_400in_82pcthit",
         400.0, 0.8214, 64.0 * (1 - route_deliberate_ratio) + 120.0 * route_deliberate_ratio),
    ):
        for period in ("peak", "off_peak"):
            c = cost_per_call_usd(inp, hit, out, period)
            profiles[f"{label}_{period}"] = {
                "assumed_input_tokens": round(inp, 2),
                "assumed_cache_hit_rate": hit,
                "assumed_output_tokens": round(out, 2),
                "cost_per_gated_call_usd": round(c, 8),
                "cost_per_gated_call_jpy": round(c * JPY_PER_USD, 6),
                "legacy_gated_cost_usd": round(legacy * c, 6),
                "distilled_gated_cost_usd": round(distilled * c, 6),
                "gated_saving_usd": round(avoided * c, 6),
                "gated_saving_jpy": round(avoided * c * JPY_PER_USD, 4),
                "gated_reduction_rate": round(reduction, 4),
            }
    return {
        "benchmark": name,
        "legacy_gated_calls": int(legacy),
        "distilled_gated_calls": int(distilled),
        "avoided_gated_calls": int(avoided),
        "gated_reduction_rate": round(reduction, 4),
        "deliberate_route_share_assumed": round(route_deliberate_ratio, 4),
        "cost_profiles": profiles,
    }


def route_share_for_speak(X, y_pred) -> float:
    """DELIBERATE share per Java DeepSeekContextBridge reason-code logic among predicted SPEAK."""
    mask = y_pred == ec.SPEAK
    if not np.any(mask):
        return 0.0
    rows = X[mask]
    deliberate = (
        (rows[:, 9] > 0.5)  # foreshadow_payoff
        | (rows[:, 10] > 0.5)  # prediction_event
        | (rows[:, 11] > 0.5)  # truth_correction
    )
    return float(np.mean(deliberate))


def main():
    comp = json.loads((EVAL_DIR / "comparison_report.json").read_text(encoding="utf-8"))
    X_te = ec.original_data()["test_clean"]["X"]
    raw_te = ec.mlp_probs(X_te)
    pred_te, _ = ec.apply_safety_guard(X_te, raw_te)
    X_ind, y_ind, _ = ind.load_csv()
    raw_ind = ec.mlp_probs(X_ind)
    pred_ind, _ = ec.apply_safety_guard(X_ind, raw_ind)

    route_te = route_share_for_speak(X_te, pred_te)
    route_ind = route_share_for_speak(X_ind, pred_ind)
    route_avg = 0.5 * (route_te + route_ind)

    # Counts from comparison_report (gated call candidate = predicted SPEAK).
    te_legacy = comp["splits"]["test_clean"]["models"]["legacy_heuristic"]["speak_count"]
    te_mlp = comp["splits"]["test_clean"]["models"]["distilled_mlp_627p_guarded"]["speak_count"]
    ind_legacy = comp["splits"]["independent_authored"]["models"]["legacy_heuristic"]["speak_count"]
    ind_mlp = comp["splits"]["independent_authored"]["models"]["distilled_mlp_627p_guarded"]["speak_count"]

    # 24h Java benchmark counts (SpontaneousSpeechGateTest, fixed RNG seed 20261219L).
    java_legacy, java_distilled = 12178, 2051
    gated = [
        summarize_gated("24h_virtual_java_benchmark_5s_stream", java_legacy, java_distilled, route_avg),
        summarize_gated("original_test_clean_2000_events", te_legacy, te_mlp, route_te),
        summarize_gated("independent_authored_2500_events", ind_legacy, ind_mlp, route_ind),
    ]

    # Sensitivity grid for per-call cost (peak price, unless noted)
    grid = []
    for inp in (300.0, 600.0, 1226.0):
        for hit in (0.0, 0.5, 0.8214):
            for out in (64.0, 120.0):
                grid.append({
                    "input_tokens": inp, "cache_hit_rate": hit, "output_tokens": out,
                    "peak_usd_per_call": round(cost_per_call_usd(inp, hit, out, "peak"), 8),
                    "off_peak_usd_per_call": round(cost_per_call_usd(inp, hit, out, "off_peak"), 8),
                })

    # Parametric total-cost effect when non-gated calls exist.
    # Using 24h benchmark gated counts and same per-call cost for illustration only.
    c_gate_peak = cost_per_call_usd(400.0, 0.8214, 64.0 * (1 - route_avg) + 120.0 * route_avg, "peak")
    sensitivity_nongated = []
    for n_ng in (0, 100, 500, 2000, 10000):
        legacy_total = java_legacy * c_gate_peak + n_ng * c_gate_peak
        new_total = java_distilled * c_gate_peak + n_ng * c_gate_peak
        saved = legacy_total - new_total
        sensitivity_nongated.append({
            "non_gated_calls_per_day_assumed": n_ng,
            "gated_legacy_calls_per_day": java_legacy,
            "gated_new_calls_per_day": java_distilled,
            "non_gated_calls_saved": 0,
            "total_call_reduction_rate": round(saved / legacy_total, 4) if legacy_total else 0.0,
            "gated_cost_saving_usd_per_day": round(saved, 6),
        })

    report = {
        "schema": "engawa-spontaneous-gate-api-cost-estimate-v1",
        "warning": (
            "All costs are offline estimates using a documented price table and assumed tokens/cache. "
            "Actual paid API calls: 0; billed $0. Real provider billing, cache hit rate and response quality "
            "are unverified and require separate approval and a real test."
        ),
        "price_table": {"source": "Phase 13 engawa/ApiUsage.java (deepseek-flash, checked 2026-12-16)",
                        "usd_per_million_tokens": PRICES, "jpy_per_usd_provisional": JPY_PER_USD},
        "gated_vs_non_gated": {
            "gated": "proactive/spontaneous DeepSeek calls that pass the pre-call policy gate (Phase 9 ApiCostGate / new SpontaneousSpeechGate path; AutonomyHost.model().think)",
            "non_gated": [
                "user-initiated chat/voice turns in the conversation panel (documented in API_COST_REPORT.md as excluded from ApiCostGate)",
                "explicit user-triggered requests/tools and any other API paths outside the proactive gate",
            ],
            "treatment": "The spontaneous gate only reduces gated calls. Non-gated calls are unaffected (0% reduction by construction).",
            "note": "Synthetic benchmarks do not contain real non-gated traffic; total-bill savings cannot be claimed without real gated/non-gated call logs.",
        },
        "route_mix": {
            "deliberate_share_test_clean": round(route_te, 4),
            "deliberate_share_independent": round(route_ind, 4),
            "deliberate_share_avg_used": round(route_avg, 4),
            "deliberate_reasons": ["speak_foreshadow_payoff", "speak_prediction_outcome", "speak_truth_correction"],
        },
        "gated_call_estimates": gated,
        "per_call_sensitivity_grid": grid,
        "non_gated_sensitivity_illustration": {
            "assumption": "24h Java gated counts; same per-call cost for gated and non-gated (illustrative only; real non-gated token profiles differ)",
            "assumed_gated_cost_per_call_peak_usd": round(c_gate_peak, 8),
            "table": sensitivity_nongated,
        },
        "unverified": [
            "real DeepSeek billed cost, real cache-hit ratio, real token counts for DeepSeekContextBridge prompts",
            "share of non-gated calls in real usage",
            "effect of prefix cache/prompt changes on provider billing",
        ],
    }
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT}")
    for g in gated:
        prof = g["cost_profiles"]["bridge_short_profile_400in_82pcthit_peak"]
        print(g["benchmark"], "avoided", g["avoided_gated_calls"], "reduction",
              g["gated_reduction_rate"], "bridge_peak_saving_usd", prof["gated_saving_usd"])
    print("route shares", route_te, route_ind, route_avg)


if __name__ == "__main__":
    main()
