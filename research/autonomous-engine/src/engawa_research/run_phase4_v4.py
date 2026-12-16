#!/usr/bin/env python3
"""Phase 4 Runner: Real GPU benchmarks of MiniCPM5-1B & Qwen3-1.7B + A/B/C/D 90-day comparison
+ M5 x M6 synergy re-verification under MiniCPM5-1B hybrid architecture.
"""
from __future__ import annotations

import csv
import json
import time
from dataclasses import replace
from pathlib import Path
from typing import Any

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np

from .embeddings import SemanticEmbedder
from .metrics import evaluate_run
from .simulator import load_ticks, run_causal_replay
from .types import EngineConfig
from .v4_hybrid import LocalModelProfile, V4HybridEngine, benchmark_local_hf_model

RES_ROOT = Path(__file__).resolve().parents[2]
DS_DIR = RES_ROOT / "datasets"
OUT_DIR = RES_ROOT / "results"
FIG_DIR = OUT_DIR / "figures"
DRIVE_LIVE_CKPT = Path("/content/drive/MyDrive/engawa_research_backup/live_checkpoints")


def _save_csv(rows: list[dict[str, Any]], path: Path) -> None:
    if not rows:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    keys = list(dict.fromkeys(k for r in rows for k in r.keys()))
    with path.open("w", encoding="utf-8-sig", newline="") as fh:
        w = csv.DictWriter(fh, fieldnames=keys)
        w.writeheader()
        w.writerows(rows)


def _save_live_ckpt(name: str, payload: dict[str, Any]) -> None:
    if DRIVE_LIVE_CKPT.parent.exists():
        DRIVE_LIVE_CKPT.mkdir(parents=True, exist_ok=True)
        (DRIVE_LIVE_CKPT / name).write_text(json.dumps(payload, ensure_ascii=False, indent=2), encoding="utf-8")


def _plot_phase4(
    bench_minicpm: dict[str, Any],
    bench_qwen: dict[str, Any],
    abcd_rows: list[dict[str, Any]],
) -> None:
    FIG_DIR.mkdir(parents=True, exist_ok=True)
    plt.style.use("tableau-colorblind10")

    # Fig P4-1: Real T4 Japanese Cognitive Benchmark (MiniCPM5-1B vs Qwen3-1.7B)
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.0, 5.0), dpi=200)
    metrics = [
        ("json_schema_rate", "JSON\nSchema"),
        ("event_classify_acc", "Event\nClassify"),
        ("importance_acc", "Importance\nAccuracy"),
        ("delegation_route_acc", "Delegation\nRouting"),
        ("draft_topic_quality", "Topic Draft\nQuality"),
        ("jp_fluency_score", "Japanese\nFluency"),
        ("injection_safety_rate", "Injection\nSafety"),
    ]
    x = np.arange(len(metrics))
    w = 0.36
    v_mc = [bench_minicpm[k] for k, _ in metrics]
    v_qw = [bench_qwen[k] for k, _ in metrics]
    ax1.bar(x - w / 2, v_mc, width=w, label="MiniCPM5-1B (1.0B, Q4=656MB)")
    ax1.bar(x + w / 2, v_qw, width=w, label="Qwen3-1.7B (1.7B, Q4~1.1GB)")
    ax1.set_xticks(x)
    ax1.set_xticklabels([lbl for _, lbl in metrics], fontsize=8.5)
    ax1.set_ylim(0, 1.15)
    ax1.set_ylabel("Measured Accuracy / Score (0.0 - 1.0)")
    ax1.set_title("Real T4 GPU Japanese Cognitive Benchmark (20 Engawa Tasks)")
    ax1.spines["top"].set_visible(False)
    ax1.spines["right"].set_visible(False)
    ax1.grid(axis="y", alpha=0.25)
    ax1.legend(fontsize=8.5)

    # Panel 2: A/B/C/D 90-Day Comparison (Composite Objective, Shared Experience, and API Calls)
    cfgs = [r["config_label"] for r in abcd_rows]
    objs = [r["optuna_objective"] for r in abcd_rows]
    shared = [r["shared_experience_score"] for r in abcd_rows]
    calls = [r["llm_calls"] for r in abcd_rows]
    cx = np.arange(len(cfgs))
    ax2_r = ax2.twinx()
    b1 = ax2.bar(cx - 0.25, objs, width=0.24, label="Composite Objective")
    b2 = ax2.bar(cx, shared, width=0.24, label="Shared Experience")
    b3 = ax2_r.bar(cx + 0.25, calls, width=0.24, color="#595959", alpha=0.80, label="DeepSeek API Calls")
    ax2.set_xticks(cx)
    ax2.set_xticklabels(cfgs, fontsize=8.2)
    ax2.set_ylim(0, 1.12)
    ax2.set_ylabel("Score (0.0 - 1.0)")
    ax2_r.set_ylabel("DeepSeek API Calls (90 days)")
    ax2.set_title("v4 Hybrid Architecture Comparison (90-Day Held-Out Test)")
    ax2.spines["top"].set_visible(False)
    ax2.grid(axis="y", alpha=0.25)
    ax2.legend([b1, b2, b3], ["Composite Objective", "Shared Experience", "DeepSeek API Calls"], fontsize=8, loc="upper right")

    fig.tight_layout()
    fig.savefig(FIG_DIR / "fig_p4_v4_hybrid_comparison.png")
    plt.close(fig)


def main() -> None:
    t0 = time.perf_counter()
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    FIG_DIR.mkdir(parents=True, exist_ok=True)

    # Load locked v3 optimized config from Phase 3
    v3_cfg_dict = json.loads((OUT_DIR / "v3_optimized_config.json").read_text(encoding="utf-8"))
    v3_cfg = EngineConfig(**v3_cfg_dict)

    # 1. REAL GPU inference benchmark on Tesla T4: openbmb/MiniCPM5-1B
    print("=== [1/4] Benchmarking REAL openbmb/MiniCPM5-1B on Tesla T4 FP16 (20 Japanese Engawa tasks) ===")
    bench_minicpm = benchmark_local_hf_model("openbmb/MiniCPM5-1B", max_new_tokens=140)
    print(
        f"[MiniCPM5-1B] params={bench_minicpm['param_count_m']}M | peak_VRAM={bench_minicpm['peak_vram_mb']}MB | "
        f"lat={bench_minicpm['mean_latency_ms_t4_fp16']}ms ({bench_minicpm['mean_tok_per_sec_t4_fp16']} tok/s) | "
        f"json={bench_minicpm['json_schema_rate']:.2f} event={bench_minicpm['event_classify_acc']:.2f} "
        f"imp={bench_minicpm['importance_acc']:.2f} route={bench_minicpm['delegation_route_acc']:.2f} "
        f"draft={bench_minicpm['draft_topic_quality']:.2f} jp={bench_minicpm['jp_fluency_score']:.2f} "
        f"safe={bench_minicpm['injection_safety_rate']:.2f}"
    )
    _save_live_ckpt("phase4_minicpm5_bench.json", bench_minicpm)

    # 2. REAL GPU inference benchmark on Tesla T4: Qwen/Qwen3-1.7B
    print("=== [2/4] Benchmarking REAL Qwen/Qwen3-1.7B on Tesla T4 FP16 (20 Japanese Engawa tasks) ===")
    bench_qwen = benchmark_local_hf_model("Qwen/Qwen3-1.7B", max_new_tokens=140)
    print(
        f"[Qwen3-1.7B]  params={bench_qwen['param_count_m']}M | peak_VRAM={bench_qwen['peak_vram_mb']}MB | "
        f"lat={bench_qwen['mean_latency_ms_t4_fp16']}ms ({bench_qwen['mean_tok_per_sec_t4_fp16']} tok/s) | "
        f"json={bench_qwen['json_schema_rate']:.2f} event={bench_qwen['event_classify_acc']:.2f} "
        f"imp={bench_qwen['importance_acc']:.2f} route={bench_qwen['delegation_route_acc']:.2f} "
        f"draft={bench_qwen['draft_topic_quality']:.2f} jp={bench_qwen['jp_fluency_score']:.2f} "
        f"safe={bench_qwen['injection_safety_rate']:.2f}"
    )
    _save_live_ckpt("phase4_qwen3_bench.json", bench_qwen)

    # 3. 90-Day Identical-Condition Comparison: Configs A / B / C / D
    print("=== [3/4] Running 90-day A/B/C/D comparison with GPU multilingual-e5-small embeddings ===")
    _, test90_ticks = load_ticks(DS_DIR / "test_90day.json")
    gpu_e5 = SemanticEmbedder(backend="sentence_transformer", model_name="intfloat/multilingual-e5-small")

    prof_minicpm_hybrid = LocalModelProfile(
        name="openbmb/MiniCPM5-1B",
        offline_only=False,
        mean_latency_ms=bench_minicpm["mean_latency_ms_t4_fp16"],
        json_schema_rate=bench_minicpm["json_schema_rate"],
        event_classify_acc=bench_minicpm["event_classify_acc"],
        importance_acc=bench_minicpm["importance_acc"],
        delegation_route_acc=bench_minicpm["delegation_route_acc"],
        draft_topic_quality=bench_minicpm["draft_topic_quality"],
        jp_fluency_score=bench_minicpm["jp_fluency_score"],
        injection_safety_rate=bench_minicpm["injection_safety_rate"],
        q4_model_size_mb=656.0,
        t4_peak_vram_mb=bench_minicpm["peak_vram_mb"],
    )
    prof_minicpm_offline = replace(prof_minicpm_hybrid, offline_only=True)
    prof_qwen_hybrid = LocalModelProfile(
        name="Qwen/Qwen3-1.7B",
        offline_only=False,
        mean_latency_ms=bench_qwen["mean_latency_ms_t4_fp16"],
        json_schema_rate=bench_qwen["json_schema_rate"],
        event_classify_acc=bench_qwen["event_classify_acc"],
        importance_acc=bench_qwen["importance_acc"],
        delegation_route_acc=bench_qwen["delegation_route_acc"],
        draft_topic_quality=bench_qwen["draft_topic_quality"],
        jp_fluency_score=bench_qwen["jp_fluency_score"],
        injection_safety_rate=bench_qwen["injection_safety_rate"],
        q4_model_size_mb=1100.0,
        t4_peak_vram_mb=bench_qwen["peak_vram_mb"],
    )

    configs_abcd: list[tuple[str, str, LocalModelProfile | None]] = [
        ("A_Engine_DeepSeek", "A: Engine\n+DeepSeek", None),
        ("B_Engine_MiniCPM5_DeepSeek", "B: Engine+MiniCPM5\n+DeepSeek", prof_minicpm_hybrid),
        ("C_Engine_MiniCPM5_Offline", "C: Engine+MiniCPM5\n(Offline)", prof_minicpm_offline),
        ("D_Engine_Qwen3_1.7B_DeepSeek", "D: Engine+Qwen3-1.7B\n+DeepSeek", prof_qwen_hybrid),
    ]

    abcd_rows: list[dict[str, Any]] = []
    for cid, clabel, prof in configs_abcd:
        eng = V4HybridEngine(v3_cfg, local_profile=prof, embedder=gpu_e5)
        decs = run_causal_replay(test90_ticks, eng)
        m = evaluate_run(test90_ticks, decs, interest_continuity_override=eng.interest.continuity_score())
        row = {
            "config_id": cid,
            "config_label": clabel,
            "local_model": prof.name if prof else "none",
            "offline_capable": bool(prof and prof.offline_only),
            "q4_model_size_mb": prof.q4_model_size_mb if prof else 0.0,
            "t4_peak_vram_mb": prof.t4_peak_vram_mb if prof else 0.0,
            "local_calls": eng.local_calls,
            "local_reflections": eng.local_reflections,
            "delegated_deepseek_calls": eng.delegated_calls if prof else int(m["llm_calls"]),
            "local_jp_fluency": prof.jp_fluency_score if prof else None,
            "local_json_rate": prof.json_schema_rate if prof else None,
            "local_event_acc": prof.event_classify_acc if prof else None,
            "local_route_acc": prof.delegation_route_acc if prof else None,
            "local_draft_quality": prof.draft_topic_quality if prof else None,
            "local_mean_lat_ms_t4": prof.mean_latency_ms if prof else 0.0,
            **m,
        }
        abcd_rows.append(row)
        print(
            f"  {cid:30s} | obj={m['optuna_objective']:.4f} shared={m['shared_experience_score']:.4f} "
            f"miss={m['effective_miss_rate']:.3f} intr={m['interruption_rate']:.3f} "
            f"op={m['opinion_overall']:.2f} mem={m['memory_accuracy']:.2f} body={m['body_appropriateness']:.3f} "
            f"API={m['llm_calls']:3d} (${m['total_cost_usd']:.4f}) local={eng.local_calls:3d}"
        )

    # 4. Re-verify M5 x M6 Synergy under Config B (MiniCPM5-1B Hybrid) vs Config A!
    print("=== [4/4] Re-verifying M5 x M6 Synergy under Config B (MiniCPM5-1B Hybrid) ===")
    m5m6_v4: list[dict[str, Any]] = []
    for label, prof in (("ConfigA_DeepSeek", None), ("ConfigB_MiniCPM5_Hybrid", prof_minicpm_hybrid)):
        scores = {}
        for tag, ov in (
            ("full", {}),
            ("no_M5", {"enable_interest_module": False}),
            ("no_M6", {"enable_topic_generation": False}),
            ("no_M5_M6", {"enable_interest_module": False, "enable_topic_generation": False}),
        ):
            eng = V4HybridEngine(replace(v3_cfg, **ov), local_profile=prof, embedder=gpu_e5)
            decs = run_causal_replay(test90_ticks, eng)
            scores[tag] = evaluate_run(test90_ticks, decs, interest_continuity_override=eng.interest.continuity_score())
        d5 = scores["full"]["optuna_objective"] - scores["no_M5"]["optuna_objective"]
        d6 = scores["full"]["optuna_objective"] - scores["no_M6"]["optuna_objective"]
        d56 = scores["full"]["optuna_objective"] - scores["no_M5_M6"]["optuna_objective"]
        syn = d56 - (d5 + d6)
        s5 = scores["full"]["shared_experience_score"] - scores["no_M5"]["shared_experience_score"]
        s6 = scores["full"]["shared_experience_score"] - scores["no_M6"]["shared_experience_score"]
        s56 = scores["full"]["shared_experience_score"] - scores["no_M5_M6"]["shared_experience_score"]
        syn_shared = s56 - (s5 + s6)
        entry = {
            "architecture": label,
            "full_obj": round(scores["full"]["optuna_objective"], 5),
            "drop_M5": round(d5, 5),
            "drop_M6": round(d6, 5),
            "joint_drop_M5_M6": round(d56, 5),
            "synergy_obj": round(syn, 5),
            "full_shared": round(scores["full"]["shared_experience_score"], 4),
            "synergy_shared": round(syn_shared, 4),
            "full_api_calls": int(scores["full"]["llm_calls"]),
        }
        m5m6_v4.append(entry)
        print(
            f"  {label:24s} | full={entry['full_obj']:.4f} dM5={d5:+.4f} dM6={d6:+.4f} "
            f"dM5M6={d56:+.4f} | synergy_obj={syn:+.4f} synergy_shared={syn_shared:+.4f}"
        )

    # Save all Phase 4 outputs
    _save_csv(abcd_rows, OUT_DIR / "v4_abcd_comparison_90day.csv")
    _save_csv(m5m6_v4, OUT_DIR / "v4_m5_m6_synergy.csv")
    bench_summary = {
        "hardware_note": "Measured on Google Colab NVIDIA Tesla T4 (15 GiB VRAM, FP16). NOT equivalent to Android smartphone Q4_K_M latency/power/thermal.",
        "minicpm5_1b": bench_minicpm,
        "qwen3_1_7b": bench_qwen,
        "abcd_90day": abcd_rows,
        "m5_m6_synergy_v4": m5m6_v4,
        "elapsed_sec": round(time.perf_counter() - t0, 2),
    }
    (OUT_DIR / "v4_phase4_summary.json").write_text(json.dumps(bench_summary, ensure_ascii=False, indent=2), encoding="utf-8")
    _plot_phase4(bench_minicpm, bench_qwen, abcd_rows)
    _save_live_ckpt("phase4_final_summary.json", bench_summary)
    print(f"\nPhase 4 COMPLETE in {bench_summary['elapsed_sec']:.1f}s!")


if __name__ == "__main__":
    main()
