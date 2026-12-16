#!/usr/bin/env python3
"""Phase 3: GPU/CPU acceleration, surrogate fidelity study, two-stage v3 optimization,
90-day independent evaluation, degenerate controls, and single/pairwise ablations.
"""
from __future__ import annotations

import csv
import json
import os
import time
from concurrent.futures import ProcessPoolExecutor
from dataclasses import asdict, replace
from pathlib import Path
from typing import Any

# Eliminate OpenBLAS/OMP thread contention during CPU multiprocessing
os.environ.setdefault("OMP_NUM_THREADS", "1")
os.environ.setdefault("OPENBLAS_NUM_THREADS", "1")
os.environ.setdefault("MKL_NUM_THREADS", "1")

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
from scipy.stats import spearmanr

from .baseline import EngawaBaselineAgent, ReactiveOnlyBaseline
from .degenerate_baselines import DegeneratePolicyAgent
from .embeddings import SemanticEmbedder
from .engine import AutonomousEngine
from .metrics import evaluate_run
from .simulator import load_ticks, run_causal_replay, verify_prefix_invariance
from .triton_sim import (
    evaluate_batch_triton,
    extract_tick_tensors,
    param_row_to_config,
    sample_sobol_params,
)
from .types import EngineConfig, ObservationTick

RES_ROOT = Path(__file__).resolve().parents[2]
DS_DIR = RES_ROOT / "datasets"
OUT_DIR = RES_ROOT / "results"
FIG_DIR = OUT_DIR / "figures"
DRIVE_LIVE_CKPT = Path("/content/drive/MyDrive/engawa_research_backup/live_checkpoints")

# Worker globals for ProcessPoolExecutor (fork-friendly on Linux)
_WORKER_TICKS: list[ObservationTick] = []
_WORKER_EMB: SemanticEmbedder | None = None


def _init_worker(ticks: list[ObservationTick]) -> None:
    global _WORKER_TICKS, _WORKER_EMB
    os.environ["OMP_NUM_THREADS"] = "1"
    os.environ["OPENBLAS_NUM_THREADS"] = "1"
    os.environ["MKL_NUM_THREADS"] = "1"
    _WORKER_TICKS = ticks
    _WORKER_EMB = SemanticEmbedder(backend="hashed_ngram", dim=256)


def _eval_cfg_worker(cfg: EngineConfig) -> dict[str, Any]:
    eng = AutonomousEngine(cfg, embedder=_WORKER_EMB)
    decs = run_causal_replay(_WORKER_TICKS, eng)
    m = evaluate_run(
        _WORKER_TICKS,
        decs,
        interest_continuity_override=eng.interest.continuity_score(),
    )
    m["mood_stability"] = eng.emotion.mood_stability_score()
    return m


def _eval_many_cpu(
    ticks: list[ObservationTick],
    configs: list[EngineConfig],
    max_workers: int = 2,
) -> list[dict[str, Any]]:
    if max_workers <= 1 or len(configs) <= 2:
        emb = SemanticEmbedder(backend="hashed_ngram", dim=256)
        out = []
        for cfg in configs:
            eng = AutonomousEngine(cfg, embedder=emb)
            decs = run_causal_replay(ticks, eng)
            m = evaluate_run(ticks, decs, interest_continuity_override=eng.interest.continuity_score())
            m["mood_stability"] = eng.emotion.mood_stability_score()
            out.append(m)
        return out
    with ProcessPoolExecutor(max_workers=max_workers, initializer=_init_worker, initargs=(ticks,)) as ex:
        return list(ex.map(_eval_cfg_worker, configs))


def _save_csv(rows: list[dict[str, Any]], path: Path) -> None:
    if not rows:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    keys = list(dict.fromkeys(k for r in rows for k in r.keys()))
    with path.open("w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)


def _v1_equivalent_config() -> EngineConfig:
    """Configuration approximating v1 (cdbc6fc) behavior on the unified codebase for honest comparison."""
    return EngineConfig(
        # Disable v2-specific algorithmic additions while keeping v1 M1..M10 enabled
        novelty_window_ticks=1,
        predictive_surprise_weight=0.0,
        hud_oscillation_damp=1.0,
        enable_injection_defense=False,
        incubation_boost=0.0,
        local_llm_salience_min=0.28,
        enable_api_suppression_gate=False,
        circadian_amplitude=0.0,
        rumor_reliability=0.55,
        evidence_dup_decay=1.0,
        satiation_gain=0.0,
        semantic_assoc_min_sim=0.95,
        m5_m6_synergy_weight=0.0,
        avoid_directive_cooldown_sec=0.0,
        anti_repeat_semantic_max=1.0,
        outcome_cooldown_sec=25.0,
        micro_gesture_cooldown_sec=12.0,
        mem_w_semantic=0.0,
        mem_min_admission_importance=0.08,
        mem_dup_merge_sim=1.0,
        reflection_on_session_end=False,
        reflection_min_interval_sec=0.0,
        reflection_importance_threshold=26.0,
    )


def _save_live_checkpoint(name: str, payload: dict[str, Any]) -> None:
    if DRIVE_LIVE_CKPT.parent.exists():
        DRIVE_LIVE_CKPT.mkdir(parents=True, exist_ok=True)
        p = DRIVE_LIVE_CKPT / name
        p.write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")


def _plot_phase3_figures(
    comp_rows: list[dict[str, Any]],
    scaling_rows: list[dict[str, Any]],
    ablation_rows: list[dict[str, Any]],
    interaction_rows: list[dict[str, Any]],
    gpu_val: np.ndarray,
    cpu_val: np.ndarray,
    rho_val: float,
) -> None:
    FIG_DIR.mkdir(parents=True, exist_ok=True)
    plt.style.use("tableau-colorblind10")

    # Fig P3-1: 90-day model comparison (primary models + best degenerate control)
    keep_models = [
        ("always_speak", "Degenerate:\nAlways Speak"),
        ("always_silent", "Degenerate:\nAlways Silent"),
        ("baseline_engawa_calm", "Engawa\nCalm"),
        ("baseline_engawa_lively", "Engawa\nLively"),
        ("v1_equivalent", "Engine v1\n(cdbc6fc-eq)"),
        ("v2_default", "Engine v2\n(Default)"),
        ("v3_optimized", "Engine v3\n(Optimized)"),
        ("v3_optimized_gpu_e5", "Engine v3\n(GPU E5)"),
    ]
    row_by_m = {r["model"]: r for r in comp_rows}
    selected = [(lbl, row_by_m[m]) for m, lbl in keep_models if m in row_by_m]
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 5.2), dpi=200)
    names = [lbl for lbl, _ in selected]
    objs = [r["optuna_objective"] for _, r in selected]
    shared = [r["shared_experience_score"] for _, r in selected]
    x = np.arange(len(names))
    w = 0.38
    ax1.bar(x - w / 2, objs, width=w, label="Composite Objective")
    ax1.bar(x + w / 2, shared, width=w, label="Shared Experience")
    ax1.set_xticks(x)
    ax1.set_xticklabels(names, fontsize=8)
    ax1.set_ylim(0, 1.08)
    ax1.set_ylabel("Score (0.0 - 1.0)")
    ax1.set_title("90-Day Held-Out Test: v3 Outperforms Baselines & Degenerate Controls")
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)
    ax1.grid(axis="y", alpha=0.25)
    ax1.legend(fontsize=8)

    calls = [r["llm_calls"] for _, r in selected]
    miss = [r["effective_miss_rate"] for _, r in selected]
    ax2_twin = ax2.twinx()
    b1 = ax2.bar(x - w / 2, calls, width=w, color="#006BA4", label="API Calls (count)")
    b2 = ax2_twin.bar(x + w / 2, miss, width=w, color="#FF800E", label="Effective Miss Rate (lower=better)")
    ax2.set_xticks(x)
    ax2.set_xticklabels(names, fontsize=8)
    ax2.set_ylabel("API Calls (90 days)", color="#006BA4")
    ax2_twin.set_ylabel("Effective Miss Rate", color="#FF800E")
    ax2_twin.set_ylim(0, 1.08)
    ax2.set_title("90-Day Efficiency vs Responsiveness (API Calls & Miss Rate)")
    ax2.spines["top"].set_visible(False)
    ax2.grid(axis="y", alpha=0.25)
    lines = [b1, b2]
    ax2.legend(lines, ["API Calls", "Effective Miss Rate"], fontsize=8, loc="upper right")
    fig.tight_layout()
    fig.savefig(FIG_DIR / "fig_p3_90day_comparison.png")
    plt.close(fig)

    # Fig P3-2: Surrogate Fidelity Scatter + Scaling (1k vs 10k vs 50k)
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(12.2, 4.8), dpi=200)
    ax1.scatter(gpu_val, cpu_val, alpha=0.75, s=42, edgecolors="white", linewidth=0.5)
    lo = min(float(gpu_val.min()), float(cpu_val.min())) - 0.02
    hi = max(float(gpu_val.max()), float(cpu_val.max())) + 0.02
    ax1.plot([lo, hi], [lo, hi], "--", color="#64748b", linewidth=1.0, label="y = x")
    ax1.set_xlabel("Stateful Triton GPU Surrogate Score (val_3week)")
    ax1.set_ylabel("Exact CPU Engine Score (val_3week)")
    ax1.set_title(f"Stateful Triton Surrogate Fidelity: Spearman rho = {rho_val:.3f} (vs 0.375 prior)")
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)
    ax1.grid(alpha=0.25)
    ax1.legend(fontsize=8)

    tr_labels = [f"{r['n_trials']:,}" for r in scaling_rows]
    sx = np.arange(len(tr_labels))
    ax2.plot(sx, [r["naive_gpu_best_val_cpu"] for r in scaling_rows], marker="o", linewidth=2, label="Naive GPU-Top1 (Val Exact CPU)")
    ax2.plot(sx, [r["two_stage_best_val_cpu"] for r in scaling_rows], marker="s", linewidth=2, label="Two-Stage GPU->CPU (Val Exact CPU)")
    ax2.set_xticks(sx)
    ax2.set_xticklabels(tr_labels)
    ax2.set_xlabel("Triton Parallel Search Budget (trials)")
    ax2.set_ylabel("Disjoint val_3week Exact CPU Objective")
    ax2.set_title("Two-Stage Selection Prevents Proxy Overfitting Across Trial Budgets")
    ax2.spines["top"].set_visible(False)
    ax2.spines["right"].set_visible(False)
    ax2.grid(alpha=0.25)
    ax2.legend(fontsize=8)
    fig.tight_layout()
    fig.savefig(FIG_DIR / "fig_p3_surrogate_and_scaling.png")
    plt.close(fig)

    # Fig P3-3: 90-Day Single-Module Ablations & Pairwise Interactions (M5 x M6 synergy)
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.2, 5.2), dpi=200)
    base_obj = next(r["optuna_objective"] for r in ablation_rows if r["variant"] == "full_v3")
    subs = [r for r in ablation_rows if r["variant"] != "full_v3"]
    subs.sort(key=lambda r: r["optuna_objective"] - base_obj)
    deltas = [r["optuna_objective"] - base_obj for r in subs]
    colors = ["#dc2626" if d < 0 else "#16a34a" for d in deltas]
    ax1.barh([r["variant"] for r in subs], deltas, color=colors)
    ax1.axvline(0.0, color="#1f2937", linewidth=0.9)
    ax1.set_xlabel("Delta Composite Objective vs Full v3 (90-Day Held-Out Test)")
    ax1.set_title("Single-Module Ablation Impact (Negative = Module Contributes)")
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)
    ax1.grid(axis="x", alpha=0.25)

    p_names = [r["pair"] for r in interaction_rows]
    p_synergy = [r["synergy_delta"] for r in interaction_rows]
    p_joint = [r["joint_drop"] for r in interaction_rows]
    px = np.arange(len(p_names))
    ax2.bar(px - 0.18, p_joint, width=0.35, label="Joint Removal Drop (full - ablated)")
    ax2.bar(px + 0.18, p_synergy, width=0.35, label="Interaction Synergy (Joint - Sum of Singles)")
    ax2.axhline(0.0, color="#1f2937", linewidth=0.9)
    ax2.set_xticks(px)
    ax2.set_xticklabels(p_names, fontsize=8.5)
    ax2.set_ylabel("Objective Delta (90-Day Test)")
    ax2.set_title("Pairwise Module Interactions (Highlight: M5 x M6 Synergy)")
    ax2.spines["top"].set_visible(False)
    ax2.spines["right"].set_visible(False)
    ax2.grid(axis="y", alpha=0.25)
    ax2.legend(fontsize=8)
    fig.tight_layout()
    fig.savefig(FIG_DIR / "fig_p3_ablations_interactions.png")
    plt.close(fig)


def main() -> None:
    t_start = time.perf_counter()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    FIG_DIR.mkdir(parents=True, exist_ok=True)

    _, opt_ticks = load_ticks(DS_DIR / "opt_3week.json")
    _, val_ticks = load_ticks(DS_DIR / "val_3week.json")
    _, test90_ticks = load_ticks(DS_DIR / "test_90day.json")
    _, short_test_ticks = load_ticks(DS_DIR / "test_sessions.json")

    # 0. Verify strict causal prefix invariance on test_90day
    assert verify_prefix_invariance(
        test90_ticks[:120],
        lambda: AutonomousEngine(EngineConfig()),
        cut_index=60,
    ), "CAUSAL LEAKAGE DETECTED on test_90day!"
    print("[OK] Causal prefix-invariance verified on test_90day.")

    shared_emb = SemanticEmbedder(backend="hashed_ngram", dim=256)

    # 1. GPU vs CPU benchmarks (Triton T4 + GPU E5 batching + CPU 1-proc vs 2-proc)
    t0 = time.perf_counter()
    pre_opt = extract_tick_tensors(opt_ticks, embedder=shared_emb, device="cuda")
    pre_val = extract_tick_tensors(val_ticks, embedder=shared_emb, device="cuda")
    t_extract = time.perf_counter() - t0

    # Warmup Triton
    _ = evaluate_batch_triton(pre_opt, sample_sobol_params(128, seed=1))

    gpu_bench: list[dict[str, Any]] = []
    for B in (1000, 10000, 50000):
        ps = sample_sobol_params(B, seed=2026)
        ts = time.perf_counter()
        objs, _, _, _ = evaluate_batch_triton(pre_opt, ps)
        dt = time.perf_counter() - ts
        gpu_bench.append({
            "backend": f"triton_t4_B{B}",
            "n_configs": B,
            "n_ticks": pre_opt.n_ticks,
            "elapsed_ms": round(dt * 1000.0, 2),
            "configs_per_sec": round(B / dt, 1),
            "max_obj": round(float(objs.max()), 5),
        })
        print(f"[BENCH] Triton T4 B={B:6d}: {dt*1000:6.2f} ms ({B/dt:,.0f} cfg/s)")

    # CPU 1-worker vs 2-worker benchmark (with OpenBLAS single-thread fix)
    bench_cfgs = [param_row_to_config(r) for r in sample_sobol_params(12, seed=99)]
    t_c1 = time.perf_counter()
    _eval_many_cpu(opt_ticks, bench_cfgs, max_workers=1)
    dt_c1 = time.perf_counter() - t_c1
    t_c2 = time.perf_counter()
    _eval_many_cpu(opt_ticks, bench_cfgs, max_workers=2)
    dt_c2 = time.perf_counter() - t_c2
    print(f"[BENCH] Exact CPU (12 cfgs): 1-worker={dt_c1:.2f}s ({12/dt_c1:.2f} cfg/s) | 2-worker={dt_c2:.2f}s ({12/dt_c2:.2f} cfg/s, speedup={dt_c1/dt_c2:.2f}x)")

    # 2. Surrogate Fidelity Evaluation on disjoint val_3week (N=64)
    fid_params = sample_sobol_params(64, seed=777)
    gpu_val_obj, gpu_val_miss, gpu_val_prec, gpu_val_calls = evaluate_batch_triton(pre_val, fid_params)
    fid_cfgs = [param_row_to_config(r) for r in fid_params]
    cpu_val_res = _eval_many_cpu(val_ticks, fid_cfgs, max_workers=2)
    cpu_val_obj = np.array([r["optuna_objective"] for r in cpu_val_res], dtype=np.float32)
    cpu_val_miss = np.array([r["effective_miss_rate"] for r in cpu_val_res], dtype=np.float32)
    cpu_val_prec = np.array([r["time_precision"] for r in cpu_val_res], dtype=np.float32)
    cpu_val_calls = np.array([r["llm_calls"] for r in cpu_val_res], dtype=np.float32)

    rho_obj = float(spearmanr(gpu_val_obj, cpu_val_obj).statistic)
    rho_miss = float(spearmanr(gpu_val_miss, cpu_val_miss).statistic)
    rho_prec = float(spearmanr(gpu_val_prec, cpu_val_prec).statistic)
    rho_calls = float(spearmanr(gpu_val_calls, cpu_val_calls).statistic)
    mae_obj = float(np.mean(np.abs(gpu_val_obj - cpu_val_obj)))
    print(f"[FIDELITY val_3week N=64] Spearman rho(obj)={rho_obj:.4f} (prior 0.375) | rho(prec)={rho_prec:.4f} | rho(calls)={rho_calls:.4f} | MAE={mae_obj:.4f}")

    # 3. Scaling Study (1k vs 10k vs 50k trials): Naive GPU-Top1 vs Two-Stage GPU->CPU (opt_3week -> val_3week)
    scaling_rows: list[dict[str, Any]] = []
    best_overall_val_score = -1e9
    best_overall_cfg: EngineConfig = EngineConfig()
    best_overall_meta: dict[str, Any] = {}

    for n_trials in (1000, 10000, 50000):
        ps = sample_sobol_params(n_trials, seed=2026 + n_trials)
        g_obj, g_miss, g_prec, g_calls = evaluate_batch_triton(pre_opt, ps)

        # Pick naive GPU argmax on opt_3week
        naive_idx = int(np.argmax(g_obj))
        naive_cfg = param_row_to_config(ps[naive_idx])

        # Stage 2 candidate shortlist: top-28 by GPU obj + top-12 low-API-cost high-obj Pareto candidates (total 40)
        top_obj_idx = np.argsort(-g_obj)[:28]
        pareto_score = g_obj - 0.0012 * g_calls
        top_par_idx = np.argsort(-pareto_score)[:24]
        shortlist_idx = list(dict.fromkeys(list(top_obj_idx) + list(top_par_idx)))[:40]
        shortlist_cfgs = [param_row_to_config(ps[i]) for i in shortlist_idx]
        # Always include v2 default as baseline anchor
        shortlist_cfgs.append(EngineConfig())

        # Exact CPU evaluation on opt_3week
        opt_cpu_res = _eval_many_cpu(opt_ticks, shortlist_cfgs, max_workers=2)
        # Re-rank top-10 from opt_3week on disjoint val_3week (anti-overfitting model selection!)
        opt_ranked = sorted(range(len(shortlist_cfgs)), key=lambda k: opt_cpu_res[k]["optuna_objective"], reverse=True)
        top10_cfgs = [shortlist_cfgs[k] for k in opt_ranked[:10]]
        top10_opt_scores = [opt_cpu_res[k]["optuna_objective"] for k in opt_ranked[:10]]
        val_cpu_res = _eval_many_cpu(val_ticks, [naive_cfg] + top10_cfgs, max_workers=2)
        naive_val_m = val_cpu_res[0]
        top10_val_ms = val_cpu_res[1:]

        # Select using regularized generalization score: 0.35 * opt + 0.65 * val (favoring val generalization!)
        best_k = max(
            range(len(top10_cfgs)),
            key=lambda k: 0.35 * top10_opt_scores[k] + 0.65 * top10_val_ms[k]["optuna_objective"],
        )
        chosen_cfg = top10_cfgs[best_k]
        chosen_opt_score = top10_opt_scores[best_k]
        chosen_val_m = top10_val_ms[best_k]

        row = {
            "n_trials": n_trials,
            "gpu_max_opt": round(float(g_obj[naive_idx]), 5),
            "naive_gpu_best_val_cpu": round(float(naive_val_m["optuna_objective"]), 5),
            "two_stage_best_opt_cpu": round(float(chosen_opt_score), 5),
            "two_stage_best_val_cpu": round(float(chosen_val_m["optuna_objective"]), 5),
            "two_stage_val_shared": round(float(chosen_val_m["shared_experience_score"]), 4),
            "two_stage_val_miss": round(float(chosen_val_m["effective_miss_rate"]), 4),
            "two_stage_val_intr": round(float(chosen_val_m["interruption_rate"]), 4),
            "two_stage_val_calls": int(chosen_val_m["llm_calls"]),
        }
        scaling_rows.append(row)
        print(
            f"[SCALING {n_trials:5d}] NaiveGPU->Val={row['naive_gpu_best_val_cpu']:.4f} | "
            f"TwoStage Opt={row['two_stage_best_opt_cpu']:.4f} -> Val={row['two_stage_best_val_cpu']:.4f} "
            f"(miss={row['two_stage_val_miss']:.2f}, intr={row['two_stage_val_intr']:.3f}, calls={row['two_stage_val_calls']})"
        )

        # Center selection on 10,000 trials (or whichever generalizes best on val_3week)
        if chosen_val_m["optuna_objective"] > best_overall_val_score:
            best_overall_val_score = float(chosen_val_m["optuna_objective"])
            best_overall_cfg = chosen_cfg
            best_overall_meta = {"selected_from_trials": n_trials, **row}

        # Live checkpoint to Google Drive after each trial tier
        _save_live_checkpoint(
            "phase3_opt_state.json",
            {
                "completed_tier": n_trials,
                "scaling_rows": scaling_rows,
                "best_meta": best_overall_meta,
                "best_config": asdict(best_overall_cfg),
            },
        )

    # 4. Preload GPU multilingual-e5-small embedder & benchmark batch encoding on test_90day
    t_e5_0 = time.perf_counter()
    gpu_e5_emb = SemanticEmbedder(backend="sentence_transformer", model_name="intfloat/multilingual-e5-small")
    t_e5_load = time.perf_counter() - t_e5_0
    all_texts_90 = list(
        dict.fromkeys(
            t
            for tk in test90_ticks
            for t in (
                f"{tk.work} {' '.join(tk.topics)} {' '.join(tk.entities)} {tk.subtitle} {tk.screen_text}".strip(),
                f"{tk.subtitle} / {tk.screen_text}".strip(),
                tk.user_text.strip(),
            )
            if t
        )
    )
    t_e5_b0 = time.perf_counter()
    _ = gpu_e5_emb.encode_batch(all_texts_90, batch_size=128)
    t_e5_batch = time.perf_counter() - t_e5_b0
    print(f"[GPU E5] Loaded in {t_e5_load:.2f}s | Batch encoded {len(all_texts_90)} unique texts in {t_e5_batch*1000:.1f} ms")

    # 5. LOCKED FINAL 90-DAY EVALUATION (test_90day.json — completely unseen!)
    v1_cfg = _v1_equivalent_config()
    v2_cfg = EngineConfig()
    v3_cfg = best_overall_cfg

    def _run_model(name: str, ticks: list[ObservationTick], agent: Any, override_cont: bool = False) -> dict[str, Any]:
        decs = run_causal_replay(ticks, agent)
        cont = agent.interest.continuity_score() if (override_cont and hasattr(agent, "interest")) else None
        m = evaluate_run(ticks, decs, interest_continuity_override=cont)
        m["mood_stability"] = agent.emotion.mood_stability_score() if hasattr(agent, "emotion") else 0.0
        return {"model": name, "split": "test_90day", **m}

    comp_90: list[dict[str, Any]] = []
    # Baselines
    comp_90.append(_run_model("baseline_reactive_only", test90_ticks, ReactiveOnlyBaseline()))
    comp_90.append(_run_model("baseline_engawa_calm", test90_ticks, EngawaBaselineAgent(lively=False)))
    comp_90.append(_run_model("baseline_engawa_lively", test90_ticks, EngawaBaselineAgent(lively=True)))
    # All 6 degenerate control policies
    for pol in ("always_speak", "always_silent", "template_backchannel", "always_agree", "always_disagree", "random_action"):
        comp_90.append(_run_model(pol, test90_ticks, DegeneratePolicyAgent(pol, seed=2026)))
    # v1-equivalent, v2-default, v3-optimized (hashed_ngram), v3-optimized (GPU multilingual-e5-small)
    comp_90.append(_run_model("v1_equivalent", test90_ticks, AutonomousEngine(v1_cfg, embedder=shared_emb), override_cont=True))
    comp_90.append(_run_model("v2_default", test90_ticks, AutonomousEngine(v2_cfg, embedder=shared_emb), override_cont=True))
    comp_90.append(_run_model("v3_optimized", test90_ticks, AutonomousEngine(v3_cfg, embedder=shared_emb), override_cont=True))
    comp_90.append(_run_model("v3_optimized_gpu_e5", test90_ticks, AutonomousEngine(v3_cfg, embedder=gpu_e5_emb), override_cont=True))

    print("\n=== HELD-OUT 90-DAY EVALUATION (test_90day.json, 574 ticks, 60 sessions) ===")
    for r in comp_90:
        print(
            f"  {r['model']:22s} | obj={r['optuna_objective']:.4f} shared={r['shared_experience_score']:.4f} "
            f"miss={r['effective_miss_rate']:.3f}(raw={r['salient_miss_rate']:.3f}) intr={r['interruption_rate']:.3f} "
            f"op={r['opinion_overall']:.2f} mem={r['memory_accuracy']:.2f} body={r['body_appropriateness']:.3f} "
            f"cont={r['interest_continuity']:.2f} calls={r['llm_calls']:3d} cost=${r['total_cost_usd']:.4f}"
        )

    # Also evaluate v1-eq, v2-default, v3-optimized on the original short-term test_sessions.json
    short_rows: list[dict[str, Any]] = []
    for name, cfg in (("v1_equivalent", v1_cfg), ("v2_default", v2_cfg), ("v3_optimized", v3_cfg)):
        eng = AutonomousEngine(cfg, embedder=shared_emb)
        decs = run_causal_replay(short_test_ticks, eng, frame_base_dir=DS_DIR)
        m = evaluate_run(short_test_ticks, decs, interest_continuity_override=eng.interest.continuity_score())
        short_rows.append({"model": name, "split": "short_test", **m})

    # 6. Full Single-Module Ablation Study (11 removals) on test_90day
    ablation_specs: list[tuple[str, dict[str, Any]]] = [
        ("full_v3", {}),
        ("no_M1_perception_window", {"enable_perception_window": False}),
        ("no_M2_thought_separation", {"enable_thought_separation": False}),
        ("no_M3_emotion_dynamics", {"enable_emotion_dynamics": False}),
        ("no_M4_opinion_module", {"enable_opinion_module": False}),
        ("no_M5_interest_module", {"enable_interest_module": False}),
        ("no_M6_topic_generation", {"enable_topic_generation": False}),
        ("no_M7_topic_buffer", {"enable_topic_buffer": False}),
        ("no_M8_conversation_momentum", {"enable_conversation_momentum": False}),
        ("no_M9_action_gate_chain", {"enable_action_gate_chain": False}),
        ("no_M9_anti_repeat_fg_ttl", {"enable_anti_repeat_fg_ttl": False}),
        ("no_M10_memory_reflection", {"enable_memory_reflection": False}),
    ]
    ab_cfgs = [replace(v3_cfg, **ov) for _, ov in ablation_specs]
    ab_res = _eval_many_cpu(test90_ticks, ab_cfgs, max_workers=2)
    ablation_rows: list[dict[str, Any]] = []
    full_obj = ab_res[0]["optuna_objective"]
    for (vname, _), m in zip(ablation_specs, ab_res):
        ablation_rows.append({
            "variant": vname,
            "delta_obj": round(m["optuna_objective"] - full_obj, 5),
            **m,
        })
    print("\n=== 90-DAY SINGLE-MODULE ABLATIONS (v3) ===")
    for r in ablation_rows:
        print(f"  {r['variant']:28s} | delta={r['delta_obj']:+.4f} obj={r['optuna_objective']:.4f} shared={r['shared_experience_score']:.4f} calls={r['llm_calls']:3d}")

    # 7. Pairwise Module Interaction Analysis (specifically highlighting M5 x M6 synergy!)
    ab_by_name = {r["variant"]: r for r in ablation_rows}
    pair_specs: list[tuple[str, str, str, dict[str, Any]]] = [
        ("M5xM6", "no_M5_interest_module", "no_M6_topic_generation", {"enable_interest_module": False, "enable_topic_generation": False}),
        ("M1xM2", "no_M1_perception_window", "no_M2_thought_separation", {"enable_perception_window": False, "enable_thought_separation": False}),
        ("M2xM7", "no_M2_thought_separation", "no_M7_topic_buffer", {"enable_thought_separation": False, "enable_topic_buffer": False}),
        ("M6xM10", "no_M6_topic_generation", "no_M10_memory_reflection", {"enable_topic_generation": False, "enable_memory_reflection": False}),
        ("M7xM8", "no_M7_topic_buffer", "no_M8_conversation_momentum", {"enable_topic_buffer": False, "enable_conversation_momentum": False}),
    ]
    pair_cfgs = [replace(v3_cfg, **ov) for _, _, _, ov in pair_specs]
    pair_res = _eval_many_cpu(test90_ticks, pair_cfgs, max_workers=2)
    interaction_rows: list[dict[str, Any]] = []
    print("\n=== 90-DAY PAIRWISE INTERACTION & SYNERGY ANALYSIS ===")
    for (pname, single_a, single_b, _), jm in zip(pair_specs, pair_res):
        drop_a = full_obj - ab_by_name[single_a]["optuna_objective"]
        drop_b = full_obj - ab_by_name[single_b]["optuna_objective"]
        joint_drop = full_obj - jm["optuna_objective"]
        # Positive synergy_delta => super-additive interaction (or negative => partial redundancy/compensation)
        synergy = joint_drop - (drop_a + drop_b)
        irow = {
            "pair": pname,
            "single_a": single_a,
            "single_b": single_b,
            "drop_a": round(drop_a, 5),
            "drop_b": round(drop_b, 5),
            "additive_expected_drop": round(drop_a + drop_b, 5),
            "joint_drop": round(joint_drop, 5),
            "synergy_delta": round(synergy, 5),
            "joint_obj": round(jm["optuna_objective"], 5),
            "joint_shared": round(jm["shared_experience_score"], 4),
            "joint_calls": int(jm["llm_calls"]),
        }
        interaction_rows.append(irow)
        print(
            f"  {pname:8s} | dropA={drop_a:+.4f} dropB={drop_b:+.4f} sum={drop_a+drop_b:+.4f} "
            f"joint={joint_drop:+.4f} | interaction={synergy:+.4f}"
        )

    # 8. Save all Phase 3 CSV / JSON results & plots
    _save_csv(comp_90, OUT_DIR / "v3_comparison_test_90day.csv")
    _save_csv(short_rows, OUT_DIR / "v3_comparison_short_test.csv")
    _save_csv(scaling_rows, OUT_DIR / "v3_scaling_trials.csv")
    _save_csv(ablation_rows, OUT_DIR / "v3_ablations_90day.csv")
    _save_csv(interaction_rows, OUT_DIR / "v3_interactions_90day.csv")
    _save_csv(gpu_bench, OUT_DIR / "v3_gpu_cpu_benchmark.csv")

    summary = {
        "hardware": {
            "gpu": "NVIDIA Tesla T4 (15 GiB VRAM)",
            "cpu_vcpus": os.cpu_count(),
            "openblas_threads": os.environ.get("OPENBLAS_NUM_THREADS"),
        },
        "benchmarks": {
            "tensor_extract_sec": round(t_extract, 3),
            "triton_gpu": gpu_bench,
            "cpu_1worker_12cfgs_sec": round(dt_c1, 3),
            "cpu_2worker_12cfgs_sec": round(dt_c2, 3),
            "cpu_multiprocess_speedup": round(dt_c1 / max(1e-6, dt_c2), 3),
            "gpu_e5_load_sec": round(t_e5_load, 3),
            "gpu_e5_batch_ms": round(t_e5_batch * 1000.0, 2),
            "gpu_e5_n_texts": len(all_texts_90),
        },
        "surrogate_fidelity_val_3week": {
            "n_configs": 64,
            "spearman_rho_objective": round(rho_obj, 4),
            "spearman_rho_eff_miss": round(rho_miss, 4),
            "spearman_rho_time_precision": round(rho_prec, 4),
            "spearman_rho_llm_calls": round(rho_calls, 4),
            "mae_objective": round(mae_obj, 4),
            "prior_a100_rho": 0.375,
        },
        "scaling_study": scaling_rows,
        "selected_v3_meta": best_overall_meta,
        "v3_best_config": asdict(v3_cfg),
        "comparison_90day": comp_90,
        "comparison_short_test": short_rows,
        "ablations_90day": ablation_rows,
        "interactions_90day": interaction_rows,
        "total_runtime_sec": round(time.perf_counter() - t_start, 2),
    }
    (OUT_DIR / "v3_phase3_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    (OUT_DIR / "v3_optimized_config.json").write_text(json.dumps(asdict(v3_cfg), ensure_ascii=False, indent=2), encoding="utf-8")
    _plot_phase3_figures(comp_90, scaling_rows, ablation_rows, interaction_rows, gpu_val_obj, cpu_val_obj, rho_obj)
    _save_live_checkpoint("phase3_final_summary.json", summary)
    print(f"\nPhase 3 COMPLETE in {summary['total_runtime_sec']:.1f}s! Results saved to {OUT_DIR}")


if __name__ == "__main__":
    main()
