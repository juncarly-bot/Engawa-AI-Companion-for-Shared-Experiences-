"""End-to-end experiment runner: baselines, Optuna TPE, fANOVA sensitivity, ablations, & plots."""
from __future__ import annotations

import argparse
import csv
import json
from dataclasses import asdict, replace
from pathlib import Path
from typing import Any, Callable

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import optuna
import pandas as pd

from .baseline import EngawaBaselineAgent, ReactiveOnlyBaseline
from .engine import AutonomousEngine
from .human_eval import build_blinded_pack, save_blinded_pack
from .llm import DeepSeekCache, DeepSeekClient, DeepSeekClientConfig
from .metrics import evaluate_run
from .simulator import load_ticks, run_causal_replay, verify_prefix_invariance
from .types import EngineConfig, EngineDecision, ObservationTick

optuna.logging.set_verbosity(optuna.logging.WARNING)


def _configure_plot_font() -> None:
    plt.rcParams["font.sans-serif"] = ["Yu Gothic", "Meiryo", "MS Gothic", "Noto Sans CJK JP", "DejaVu Sans"]
    plt.rcParams["axes.unicode_minus"] = False


def _save_csv(rows: list[dict[str, Any]], path: Path) -> None:
    if not rows:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", encoding="utf-8-sig", newline="") as fh:
        writer = csv.DictWriter(fh, fieldnames=list(rows[0].keys()))
        writer.writeheader()
        writer.writerows(rows)


def _eval_autonomous(
    ticks: list[ObservationTick],
    cfg: EngineConfig,
    client: DeepSeekClient,
    frame_base_dir: Path | None,
) -> tuple[dict[str, Any], list[EngineDecision], AutonomousEngine]:
    engine = AutonomousEngine(config=cfg, llm_client=client)
    decisions = run_causal_replay(ticks, engine, frame_base_dir=frame_base_dir)
    summary = evaluate_run(
        ticks,
        decisions,
        interest_continuity_override=engine.interest.continuity_score(),
    )
    return summary, decisions, engine


def _suggest_config(trial: optuna.Trial) -> EngineConfig:
    return EngineConfig(
        think_threshold=trial.suggest_float("think_threshold", 0.16, 0.50),
        speak_threshold=trial.suggest_float("speak_threshold", 0.36, 0.72),
        defer_threshold=trial.suggest_float("defer_threshold", 0.22, 0.52),
        gesture_threshold=trial.suggest_float("gesture_threshold", 0.28, 0.62),
        base_cooldown_sec=trial.suggest_float("base_cooldown_sec", 18.0, 75.0),
        max_unanswered_proactive=trial.suggest_int("max_unanswered_proactive", 1, 5),
        utterances_per_10min_cap=trial.suggest_int("utterances_per_10min_cap", 3, 9),
        topic_ttl_sec=trial.suggest_float("topic_ttl_sec", 180.0, 1800.0),
        resurface_resonance_boost=trial.suggest_float("resurface_resonance_boost", 0.08, 0.42),
        user_pressure_weight=trial.suggest_float("user_pressure_weight", 0.02, 0.22),
        evidence_weight=trial.suggest_float("evidence_weight", 0.45, 0.90),
        revision_delta_threshold=trial.suggest_float("revision_delta_threshold", 0.20, 0.55),
        anti_repeat_fg_ttl_sec=trial.suggest_float("anti_repeat_fg_ttl_sec", 120.0, 900.0),
        reflection_importance_threshold=trial.suggest_float("reflection_importance_threshold", 16.0, 44.0),
        mem_w_relevance=trial.suggest_float("mem_w_relevance", 1.2, 4.0),
        w_timing=trial.suggest_float("w_timing", 0.08, 0.32),
        w_novelty=trial.suggest_float("w_novelty", 0.08, 0.30),
        study_focus_penalty=trial.suggest_float("study_focus_penalty", 0.06, 0.32),
        allow_bubble_during_dialogue=False,
    )


def _plot_figures(
    comp_test: list[dict[str, Any]],
    ablations: list[dict[str, Any]],
    importances: dict[str, float],
    test_ticks: list[ObservationTick],
    opt_decisions: list[EngineDecision],
    fig_dir: Path,
) -> None:
    _configure_plot_font()
    fig_dir.mkdir(parents=True, exist_ok=True)

    # Fig 1: Model comparison on held-out test split (key 8 normalized metrics)
    df = pd.DataFrame(comp_test)
    labels = {
        "baseline_reactive_only": "Reactive\nOnly",
        "baseline_engawa_calm": "Engawa\nCalm",
        "baseline_engawa_lively": "Engawa\nLively",
        "autonomous_default": "Autonomous\nDefault",
        "autonomous_optuna": "Autonomous\nOptuna",
    }
    metrics_cols = [
        ("spontaneous_naturalness", "自然さ"),
        ("time_recall", "重要場面\n捕捉率"),
        ("interruption_rate", "割り込み率\n(低=良)"),
        ("opinion_overall", "意見品質"),
        ("body_appropriateness", "身体表現"),
        ("memory_accuracy", "記憶正確性"),
        ("interest_continuity", "関心継続性"),
        ("topic_diversity", "話題多様性"),
    ]
    fig, ax = plt.subplots(figsize=(11.5, 4.8), dpi=150)
    x = list(range(len(metrics_cols)))
    width = 0.15
    colors = ["#94a3b8", "#64748b", "#f59e0b", "#ec4899", "#be185d"]
    for i, (_, row) in enumerate(df.iterrows()):
        vals = [float(row[c]) for c, _ in metrics_cols]
        offset = (i - (len(df) - 1) / 2.0) * width
        ax.bar([xi + offset for xi in x], vals, width=width, label=labels.get(row["model"], row["model"]), color=colors[i % len(colors)])
    ax.set_xticks(x)
    ax.set_xticklabels([t for _, t in metrics_cols], fontsize=9)
    ax.set_ylim(0, 1.24)
    ax.set_yticks([0.0, 0.2, 0.4, 0.6, 0.8, 1.0])
    ax.set_ylabel("Score (0.0 – 1.0)")
    ax.set_title("Held-Out Test Split: Engawa Baselines vs Autonomous Engine (Separated Metrics)")
    ax.grid(axis="y", alpha=0.25)
    ax.legend(ncol=5, fontsize=8, loc="upper center", bbox_to_anchor=(0.5, 0.99), frameon=True, facecolor="white", framealpha=0.92)
    fig.tight_layout()
    fig.savefig(fig_dir / "fig1_model_comparison.png")
    plt.close(fig)

    # Fig 2: Ablation delta on optuna_objective (held-out test)
    dfa = pd.DataFrame(ablations)
    base_obj = float(dfa.loc[dfa["variant"] == "full_optuna", "optuna_objective"].iloc[0])
    sub = dfa[dfa["variant"] != "full_optuna"].copy()
    sub["delta"] = sub["optuna_objective"] - base_obj
    sub = sub.sort_values("delta")
    fig, ax = plt.subplots(figsize=(9.5, 4.8), dpi=150)
    bar_colors = ["#dc2626" if v < 0 else "#16a34a" for v in sub["delta"]]
    ax.barh(sub["variant"], sub["delta"], color=bar_colors)
    ax.axvline(0.0, color="#1f2937", linewidth=0.9)
    ax.set_xlabel("Δ Composite Objective vs Full Optuna on Held-Out Test (negative = module helps)")
    ax.set_title("Ablation Study on Held-Out Test Split (11 Module/Feature Removals)")
    ax.grid(axis="x", alpha=0.25)
    fig.tight_layout()
    fig.savefig(fig_dir / "fig2_ablation_delta.png")
    plt.close(fig)

    # Fig 3: Optuna fANOVA parameter importance (top 12)
    top_imp = sorted(importances.items(), key=lambda kv: kv[1], reverse=True)[:12]
    top_imp.reverse()
    fig, ax = plt.subplots(figsize=(8.8, 4.4), dpi=150)
    ax.barh([k for k, _ in top_imp], [v for _, v in top_imp], color="#9333ea")
    ax.set_xlabel("fANOVA Importance (Dev Split Optuna Study)")
    ax.set_title("Hyperparameter Sensitivity Analysis (Top 12 Parameters)")
    ax.grid(axis="x", alpha=0.25)
    fig.tight_layout()
    fig.savefig(fig_dir / "fig3_optuna_sensitivity.png")
    plt.close(fig)

    # Fig 4: Timeline trace on Session 1-3 (test_s01_mystery_ep1)
    pairs = [(i, t, d) for i, (t, d) in enumerate(zip(test_ticks, opt_decisions)) if t.session_id == "test_s01_mystery_ep1"]
    if pairs:
        ts = [t.t_sec for _, t, _ in pairs]
        sal = [d.salience for _, _, d in pairs]
        mom = [d.momentum for _, _, d in pairs]
        fig, ax = plt.subplots(figsize=(10.2, 3.8), dpi=150)
        ax.plot(ts, sal, label="Salience (M1)", color="#2563eb", marker="o", markersize=4)
        ax.plot(ts, mom, label="Momentum (M8)", color="#ec4899", linestyle="--", marker="s", markersize=3)
        for _, t, d in pairs:
            if t.gt_forbid_interrupt:
                ax.axvspan(t.t_sec - 5, t.t_sec + 5, color="#fecaca", alpha=0.35)
            if d.emits_text:
                ax.scatter([t.t_sec], [d.salience], color="#16a34a", s=70, zorder=5)
                ax.annotate(d.action[:5], (t.t_sec, d.salience), textcoords="offset points", xytext=(0, 7), fontsize=7, ha="center")
            elif d.action == "BODY_GESTURE":
                ax.scatter([t.t_sec], [d.salience], color="#f59e0b", s=55, marker="^", zorder=5)
        ax.set_ylim(-0.05, 1.12)
        ax.set_xlabel("Time t_sec (test_s01_mystery_ep1: 時計塔の調律師 第1話)")
        ax.set_ylabel("Level (0–1)")
        ax.set_title("Causal Trace (Red band = forbid-interrupt, Green = text emit, Amber = silent gesture)")
        ax.grid(alpha=0.25)
        ax.legend(fontsize=8)
        fig.tight_layout()
        fig.savefig(fig_dir / "fig4_timeline_trace.png")
        plt.close(fig)


def run_all_experiments(
    *,
    dataset_dir: Path,
    results_dir: Path,
    mode: str = "offline_replay",
    cache_db: Path | None = None,
    n_trials: int = 60,
    seed: int = 2026,
    max_budget_usd: float = 2.0,
) -> dict[str, Any]:
    results_dir.mkdir(parents=True, exist_ok=True)
    _, dev_ticks = load_ticks(dataset_dir / "dev_sessions.json")
    _, test_ticks = load_ticks(dataset_dir / "test_sessions.json")

    cache = DeepSeekCache(cache_db or ":memory:")
    client_cfg = DeepSeekClientConfig(
        mode=mode,  # type: ignore[arg-type]
        max_budget_usd=max_budget_usd,
        cache_offline_responses=False,
    )
    client = DeepSeekClient(config=client_cfg, cache=cache)

    # 1. Verify strict causal prefix-invariance on test split before reporting any score
    causal_ok = verify_prefix_invariance(
        test_ticks,
        lambda: AutonomousEngine(EngineConfig(), DeepSeekClient(client_cfg, cache)),
        cut_index=len(test_ticks) // 2,
    )
    if not causal_ok:
        raise RuntimeError("CAUSAL LEAKAGE DETECTED: prefix invariance check failed!")

    # 2. Optuna TPE search strictly on dev split
    # Keep Optuna on offline_replay/cache_only if live mode has not pre-warmed cache to avoid surprise bills
    opt_mode = "cache_only" if (mode == "live_deepseek" and cache.count() > 0) else ("offline_replay" if mode == "live_deepseek" else mode)
    opt_client = DeepSeekClient(DeepSeekClientConfig(mode=opt_mode, cache_offline_responses=False), cache=cache)  # type: ignore[arg-type]

    def objective(trial: optuna.Trial) -> float:
        cfg = _suggest_config(trial)
        if cfg.speak_threshold < cfg.think_threshold:
            return -0.5
        if cfg.defer_threshold > cfg.speak_threshold:
            return -0.2
        metrics, _, _ = _eval_autonomous(dev_ticks, cfg, opt_client, dataset_dir)
        return float(metrics["optuna_objective"])

    sampler = optuna.samplers.TPESampler(seed=seed)
    study = optuna.create_study(direction="maximize", sampler=sampler, study_name="engawa_autonomous_dev")
    # Seed trial 0 with default config so Optuna always beats or matches default on dev
    default_cfg = EngineConfig()
    study.enqueue_trial({
        "think_threshold": default_cfg.think_threshold,
        "speak_threshold": default_cfg.speak_threshold,
        "defer_threshold": default_cfg.defer_threshold,
        "gesture_threshold": default_cfg.gesture_threshold,
        "base_cooldown_sec": default_cfg.base_cooldown_sec,
        "max_unanswered_proactive": default_cfg.max_unanswered_proactive,
        "utterances_per_10min_cap": default_cfg.utterances_per_10min_cap,
        "topic_ttl_sec": default_cfg.topic_ttl_sec,
        "resurface_resonance_boost": default_cfg.resurface_resonance_boost,
        "user_pressure_weight": default_cfg.user_pressure_weight,
        "evidence_weight": default_cfg.evidence_weight,
        "revision_delta_threshold": default_cfg.revision_delta_threshold,
        "anti_repeat_fg_ttl_sec": default_cfg.anti_repeat_fg_ttl_sec,
        "reflection_importance_threshold": default_cfg.reflection_importance_threshold,
        "mem_w_relevance": default_cfg.mem_w_relevance,
        "w_timing": default_cfg.w_timing,
        "w_novelty": default_cfg.w_novelty,
        "study_focus_penalty": default_cfg.study_focus_penalty,
    })
    study.optimize(objective, n_trials=n_trials, show_progress_bar=False)

    best_params = dict(study.best_params)
    best_cfg = replace(default_cfg, **best_params)

    # Save Optuna trials
    trial_rows = []
    for tr in study.trials:
        row = {"trial": tr.number, "value": tr.value, "state": tr.state.name}
        row.update(tr.params)
        trial_rows.append(row)
    _save_csv(trial_rows, results_dir / "optuna_trials.csv")
    (results_dir / "optuna_best_params.json").write_text(
        json.dumps({"best_value_dev": study.best_value, "n_trials": n_trials, "params": best_params}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    # 3. fANOVA sensitivity analysis
    completed_trials = [t for t in study.trials if t.state == optuna.trial.TrialState.COMPLETE and t.value is not None and t.value > -0.1]
    if len(completed_trials) >= 12:
        try:
            imp = optuna.importance.get_param_importances(
                study, evaluator=optuna.importance.FanovaImportanceEvaluator(seed=seed)
            )
            importances = {k: round(float(v), 5) for k, v in imp.items()}
            imp_method = "fANOVA"
        except Exception:
            importances = {k: round(float(v), 5) for k, v in optuna.importance.get_param_importances(study, evaluator=optuna.importance.PedAnovaImportanceEvaluator()).items()}
            imp_method = "PED-ANOVA"
    else:
        importances = {k: round(1.0 / max(1, len(best_params)), 5) for k in best_params}
        imp_method = "uniform_fallback"

    _save_csv(
        [{"parameter": k, "importance": v, "method": imp_method} for k, v in sorted(importances.items(), key=lambda kv: kv[1], reverse=True)],
        results_dir / "sensitivity_fanova.csv",
    )
    (results_dir / "sensitivity_fanova.json").write_text(
        json.dumps({"method": imp_method, "importances": importances}, ensure_ascii=False, indent=2),
        encoding="utf-8",
    )

    # 4. Evaluate all 5 primary models on BOTH dev and held-out test splits
    def _fresh_client() -> DeepSeekClient:
        # Each evaluated model gets its own client/prefix-miss counter (while sharing cache DB for live replay)
        local_cache = cache if mode != "offline_replay" else DeepSeekCache(":memory:")
        return DeepSeekClient(config=client_cfg, cache=local_cache)

    def make_models() -> list[tuple[str, Callable[[list[ObservationTick]], tuple[dict[str, Any], list[EngineDecision]]]]]:
        def run_reactive(ts: list[ObservationTick]):
            c = _fresh_client()
            ag = ReactiveOnlyBaseline(llm_client=c)
            dec = run_causal_replay(ts, ag, frame_base_dir=dataset_dir)
            return evaluate_run(ts, dec), dec

        def run_calm(ts: list[ObservationTick]):
            c = _fresh_client()
            ag = EngawaBaselineAgent(lively=False, llm_client=c)
            dec = run_causal_replay(ts, ag, frame_base_dir=dataset_dir)
            return evaluate_run(ts, dec), dec

        def run_lively(ts: list[ObservationTick]):
            c = _fresh_client()
            ag = EngawaBaselineAgent(lively=True, llm_client=c)
            dec = run_causal_replay(ts, ag, frame_base_dir=dataset_dir)
            return evaluate_run(ts, dec), dec

        def run_def(ts: list[ObservationTick]):
            m, dec, _ = _eval_autonomous(ts, default_cfg, _fresh_client(), dataset_dir)
            return m, dec

        def run_opt(ts: list[ObservationTick]):
            m, dec, _ = _eval_autonomous(ts, best_cfg, _fresh_client(), dataset_dir)
            return m, dec

        return [
            ("baseline_reactive_only", run_reactive),
            ("baseline_engawa_calm", run_calm),
            ("baseline_engawa_lively", run_lively),
            ("autonomous_default", run_def),
            ("autonomous_optuna", run_opt),
        ]

    comp_dev: list[dict[str, Any]] = []
    comp_test: list[dict[str, Any]] = []
    test_decisions_map: dict[str, list[EngineDecision]] = {}
    for name, fn in make_models():
        md, _ = fn(dev_ticks)
        comp_dev.append({"model": name, "split": "dev", **md})
        mt, dec_t = fn(test_ticks)
        comp_test.append({"model": name, "split": "test", **mt})
        test_decisions_map[name] = dec_t

    _save_csv(comp_dev, results_dir / "comparison_dev.csv")
    _save_csv(comp_test, results_dir / "comparison_test.csv")

    # 5. Ablation study on held-out test split (11 single-module removals)
    ablation_specs: list[tuple[str, dict[str, Any]]] = [
        ("full_optuna", {}),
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
    ablations: list[dict[str, Any]] = []
    for variant, overrides in ablation_specs:
        acfg = replace(best_cfg, **overrides)
        am, _, _ = _eval_autonomous(test_ticks, acfg, _fresh_client(), dataset_dir)
        ablations.append({"variant": variant, "split": "test", **am})
    _save_csv(ablations, results_dir / "ablations_test.csv")
    (results_dir / "ablations_test.json").write_text(json.dumps(ablations, ensure_ascii=False, indent=2), encoding="utf-8")

    # 6. Export sample decision traces (held-out test, autonomous_optuna)
    trace_path = results_dir / "decision_traces_sample.jsonl"
    with trace_path.open("w", encoding="utf-8") as fh:
        for d in test_decisions_map["autonomous_optuna"]:
            fh.write(json.dumps(d.to_dict(), ensure_ascii=False) + "\n")

    # 7. Generate blinded human evaluation A/B pack
    items, answer_key = build_blinded_pack(
        test_ticks,
        test_decisions_map,
        pairs=[
            ("baseline_engawa_calm", "autonomous_optuna"),
            ("baseline_engawa_lively", "autonomous_optuna"),
        ],
        seed=seed,
        window_size=6,
    )
    save_blinded_pack(items, answer_key, results_dir)

    # 8. Plot figures
    _plot_figures(
        comp_test,
        ablations,
        importances,
        test_ticks,
        test_decisions_map["autonomous_optuna"],
        results_dir / "figures",
    )

    summary = {
        "mode": mode,
        "is_live_deepseek": mode == "live_deepseek" and client.network_calls > 0,
        "causal_prefix_invariance_passed": causal_ok,
        "seed": seed,
        "optuna_trials": n_trials,
        "optuna_best_value_dev": study.best_value,
        "sensitivity_method": imp_method,
        "live_network_calls": client.network_calls,
        "live_spend_usd": round(client.live_spend_usd, 6),
        "best_config": asdict(best_cfg),
        "comparison_dev": comp_dev,
        "comparison_test": comp_test,
        "ablations_test": ablations,
        "human_eval_items": len(items),
    }
    (results_dir / "comparison_summary.json").write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    cache.close()
    return summary


def main() -> None:
    parser = argparse.ArgumentParser(description="Run Engawa autonomous-engine comparative experiments.")
    parser.add_argument("--dataset-dir", type=Path, default=Path(__file__).resolve().parents[2] / "datasets")
    parser.add_argument("--results-dir", type=Path, default=Path(__file__).resolve().parents[2] / "results")
    parser.add_argument("--mode", choices=["offline_replay", "cache_only", "live_deepseek"], default="offline_replay")
    parser.add_argument("--cache-db", type=Path, default=None)
    parser.add_argument("--trials", type=int, default=60)
    parser.add_argument("--seed", type=int, default=2026)
    parser.add_argument("--max-budget-usd", type=float, default=2.0)
    args = parser.parse_args()
    summary = run_all_experiments(
        dataset_dir=args.dataset_dir,
        results_dir=args.results_dir,
        mode=args.mode,
        cache_db=args.cache_db,
        n_trials=args.trials,
        seed=args.seed,
        max_budget_usd=args.max_budget_usd,
    )
    print(f"Done. mode={summary['mode']} causal_ok={summary['causal_prefix_invariance_passed']} best_dev={summary['optuna_best_value_dev']:.4f}")
    for row in summary["comparison_test"]:
        print(
            f"  [TEST] {row['model']:24s} obj={row['optuna_objective']:.4f} "
            f"nat={row['spontaneous_naturalness']:.2f} miss={row['salient_miss_rate']:.2f} "
            f"eff_miss={row['effective_miss_rate']:.2f} intr={row['interruption_rate']:.2f} "
            f"unn={row['unnecessary_rate']:.2f} op={row['opinion_overall']:.2f} "
            f"body={row['body_appropriateness']:.2f} mem={row['memory_accuracy']:.2f} "
            f"cont={row['interest_continuity']:.2f} calls={row['llm_calls']} cost=${row['total_cost_usd']:.5f} "
            f"priv_v={row['privacy_violations']} dir_v={row['directive_violations']}"
        )


if __name__ == "__main__":
    main()
