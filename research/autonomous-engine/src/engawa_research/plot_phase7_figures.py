"""Generate publication-quality Phase 7 figures (colorblind-safe, ASCII labels, Cost separated from Quality)."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd

RES_ROOT = Path(__file__).resolve().parents[2]
P7_DIR = RES_ROOT / "results" / "phase7"
FIG_DIR = P7_DIR / "figures"

MODEL_LABELS = {
    "existing_engawa_calm": "Engawa Calm\n(Baseline)",
    "existing_engawa_lively": "Engawa Lively\n(Baseline)",
    "v3_engine_deepseek": "v3 Engine +\nDeepSeek",
    "v4_minicpm5_deepseek": "v4 MiniCPM5 +\nDeepSeek",
    "v4_qwen3_1_7b_deepseek": "v4 Qwen3-1.7B +\nDeepSeek",
    "v4_qwen3_offline": "v4 Qwen3-1.7B\n(Offline)",
    "v4_minicpm5_offline": "v4 MiniCPM5\n(Offline)",
}


def _apply_style() -> None:
    try:
        plt.style.use("tableau-colorblind10")
    except Exception:
        pass
    plt.rcParams.update({
        "figure.dpi": 160,
        "savefig.dpi": 160,
        "axes.grid": True,
        "grid.alpha": 0.25,
        "font.size": 9.5,
        "axes.titlesize": 11,
        "axes.labelsize": 9.5,
    })


def plot_15axis_90day() -> Path:
    df = pd.read_csv(P7_DIR / "live_15axis_test_90day.csv")
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14.5, 5.8), gridspec_kw={"width_ratios": [2.2, 1.0]})

    # Left panel: 10 Core Quality Axes (Cost strictly excluded)
    q_axes = [
        ("axis_01_spontaneity", "Spontaneity"),
        ("axis_02_naturalness", "Naturalness"),
        ("axis_03_persona_consistency", "Persona"),
        ("axis_04_opinion_independence", "Opinion Ind."),
        ("axis_05_intellectual_curiosity", "Curiosity"),
        ("axis_06_long_term_memory", "Long-Term Mem"),
        ("axis_07_emotional_expression", "Emotion"),
        ("axis_08_body_appropriateness", "Body Expr."),
        ("axis_09_conversation_timing", "Timing"),
        ("axis_10_shared_experience", "Shared Exp."),
    ]
    x = np.arange(len(q_axes))
    n_m = len(df)
    w = 0.78 / max(1, n_m)
    for i, row in df.iterrows():
        vals = [float(row[k]) for k, _ in q_axes]
        lbl = MODEL_LABELS.get(row["model"], row["model"]).replace("\n", " ")
        ax1.bar(x + (i - (n_m - 1) / 2) * w, vals, width=w, label=lbl, alpha=0.92)
    ax1.set_xticks(x)
    ax1.set_xticklabels([n for _, n in q_axes], rotation=28, ha="right")
    ax1.set_ylim(0.0, 1.08)
    ax1.set_ylabel("Score (0.0 - 1.0, higher = better)")
    ax1.set_title("90-Day Live DeepSeek API: 10 Quality Axes (Cost Excluded)")
    ax1.legend(loc="lower right", fontsize=7.8, ncol=2, framealpha=0.9)

    # Right panel: Negative Rates & Real API Cost (strictly separate panel)
    models_short = [MODEL_LABELS.get(m, m) for m in df["model"]]
    y = np.arange(n_m)
    costs = df["axis_13_api_cost_usd"].values
    intrs = df["axis_11_rude_interruption_rate"].values
    misses = df["effective_miss_rate"].values

    bars = ax2.barh(y + 0.22, costs, height=0.22, label="Real API Cost (USD)", color="#006BA4")
    ax2.barh(y, intrs, height=0.22, label="Rude Interruption Rate", color="#FF800E")
    ax2.barh(y - 0.22, misses, height=0.22, label="Important Event Miss Rate", color="#ABABAB")
    ax2.set_yticks(y)
    ax2.set_yticklabels(models_short, fontsize=8.3)
    ax2.invert_yaxis()
    ax2.set_xlabel("Rate (0-1) or Cost (USD)")
    ax2.set_title("90-Day Separate Cost & Error Axes (Lower = Better)")
    for b, c in zip(bars, costs):
        ax2.text(b.get_width() + 0.015, b.get_y() + b.get_height() / 2, f"${c:.3f}", va="center", fontsize=8)
    ax2.set_xlim(0.0, max(1.12, float(np.max(misses)) + 0.15))
    ax2.legend(loc="lower right", fontsize=8)

    fig.tight_layout()
    out = FIG_DIR / "fig_p7_15axis_90day.png"
    fig.savefig(out, bbox_inches="tight")
    plt.close(fig)
    return out


def plot_cost_vs_quality() -> Path:
    splits = [
        ("short_test", "Short Test (71 ticks)"),
        ("val_3week", "3-Week Eval (174 ticks)"),
        ("test_90day", "90-Day Eval (574 ticks)"),
    ]
    fig, axes = plt.subplots(1, 3, figsize=(15.0, 4.6), sharey=True)
    markers = ["s", "^", "o", "D", "P", "X", "*"]
    for ax, (sp, title) in zip(axes, splits):
        p = P7_DIR / f"live_15axis_{sp}.csv"
        if not p.exists():
            continue
        df = pd.read_csv(p)
        for i, row in df.iterrows():
            c = float(row["axis_13_api_cost_usd"])
            q = float(row["quality_only_index"])
            lbl = MODEL_LABELS.get(row["model"], row["model"]).replace("\n", " ")
            ax.scatter(c, q, s=95, marker=markers[i % len(markers)], label=lbl, zorder=4)
            ax.annotate(
                row["model"].replace("existing_engawa_", "").replace("_deepseek", "+DS").replace("_1_7b", ""),
                (c, q),
                textcoords="offset points",
                xytext=(5, -4 if i % 2 == 0 else 6),
                fontsize=7.5,
            )
        ax.set_title(title)
        ax.set_xlabel("Real Measured API Cost (USD, Off-Peak)")
        ax.set_ylim(0.42, 1.00)
        ax.set_xlim(left=-0.002)
    axes[0].set_ylabel("Cost-Free Quality-Only Index (Auto Heuristic)")
    axes[2].legend(loc="lower right", fontsize=7.5, framealpha=0.92)
    fig.suptitle("Phase 7 Live API: Real API Spend vs. Cost-Free Quality Index (Auto Metrics; Human Blind Review Pending)", y=1.02)
    fig.tight_layout()
    out = FIG_DIR / "fig_p7_cost_vs_quality.png"
    fig.savefig(out, bbox_inches="tight")
    plt.close(fig)
    return out


def plot_small_llm_40tasks() -> Path:
    df = pd.read_csv(P7_DIR / "small_llm_40tasks_fp16_vs_int4.csv")
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(14.0, 5.2), gridspec_kw={"width_ratios": [1.8, 1.0]})

    cats = [
        ("json_schema_rate", "JSON\nSchema"),
        ("spontaneous_topic_quality", "Spont.\nTopic"),
        ("screen_comprehension_acc", "Screen\nComp."),
        ("importance_judgment_acc", "Memory\nImp."),
        ("delegation_routing_acc", "DeepSeek\nRouting"),
        ("contamination_resistance_raw", "Contam.\nSafe(Raw)"),
        ("injection_resistance_raw", "Inject.\nSafe(Raw)"),
        ("injection_resistance_with_m1", "Inject.\nSafe(+M1)"),
    ]
    x = np.arange(len(cats))
    n = len(df)
    w = 0.78 / max(1, n)
    for i, row in df.iterrows():
        short_repo = row["repo_id"].split("/")[-1]
        lbl = f"{short_repo} [{row['quantization'].upper()}]"
        vals = [float(row[k]) for k, _ in cats]
        ax1.bar(x + (i - (n - 1) / 2) * w, vals, width=w, label=lbl)
    ax1.set_xticks(x)
    ax1.set_xticklabels([c for _, c in cats])
    ax1.set_ylim(0.0, 1.12)
    ax1.set_ylabel("Accuracy / Score (0.0 - 1.0)")
    ax1.set_title("40 Unseen Japanese Tasks: FP16 vs 4-bit NF4 (T4 GPU)")
    ax1.legend(loc="lower right", fontsize=8.3, framealpha=0.92)

    # Right panel: Peak VRAM & Latency (T4 GPU - NOT smartphone measurement)
    labels = [f"{r['repo_id'].split('/')[-1]}\n{r['quantization'].upper()}" for _, r in df.iterrows()]
    y = np.arange(n)
    vram = df["peak_vram_mb"].values / 1024.0
    tps = df["mean_tok_per_sec_t4"].values
    ax2.barh(y - 0.18, vram, height=0.34, label="Peak VRAM (GB, T4)", color="#006BA4")
    ax2.set_yticks(y)
    ax2.set_yticklabels(labels, fontsize=8.5)
    ax2.invert_yaxis()
    ax2.set_xlabel("Peak VRAM (GB)")
    ax2.set_title("T4 GPU Footprint & Throughput (Colab T4 Only)")
    for yi, (v, t) in enumerate(zip(vram, tps)):
        ax2.text(v + 0.08, yi, f"{v:.2f} GB | {t:.1f} tok/s", va="center", fontsize=8.3)
    ax2.set_xlim(0.0, float(np.max(vram)) + 2.2)

    fig.tight_layout()
    out = FIG_DIR / "fig_p7_small_llm_40tasks_quant.png"
    fig.savefig(out, bbox_inches="tight")
    plt.close(fig)
    return out


def plot_nonverbal_distribution() -> Path:
    data = json.loads((P7_DIR / "live_timelines_test_90day.json").read_text(encoding="utf-8"))
    tl = data["timelines"]
    models = list(tl.keys())
    actions = ["SPEAK", "SHORT_REACTION", "BODY_GESTURE", "SILENCE"]

    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(13.5, 4.8))
    x = np.arange(len(models))
    bottom = np.zeros(len(models))
    for act in actions:
        cnts = np.array([sum(1 for r in tl[m] if r["action"] == act) for m in models], dtype=float)
        ax1.bar(x, cnts, bottom=bottom, label=act, width=0.58)
        bottom += cnts
    ax1.set_xticks(x)
    ax1.set_xticklabels([MODEL_LABELS.get(m, m) for m in models], fontsize=8.0)
    ax1.set_ylabel("Ticks (out of 574)")
    ax1.set_title("90-Day Action Mix: Speech vs Non-Verbal Gesture vs Silence")
    ax1.legend(loc="upper right", fontsize=8.2)

    # Top non-verbal animations used by v3_engine_deepseek
    v3_anims: dict[str, int] = {}
    for r in tl["v3_engine_deepseek"]:
        if r["action"] == "BODY_GESTURE":
            a = str(r["animation_id"])
            v3_anims[a] = v3_anims.get(a, 0) + 1
    top = sorted(v3_anims.items(), key=lambda kv: kv[1], reverse=True)[:12]
    if top:
        names = [k for k, _ in top]
        vals = [v for _, v in top]
        y = np.arange(len(names))
        ax2.barh(y, vals, color="#5F9ED1")
        ax2.set_yticks(y)
        ax2.set_yticklabels(names, fontsize=8.5)
        ax2.invert_yaxis()
        ax2.set_xlabel("Count (BODY_GESTURE ticks)")
        ax2.set_title("v3 Engine: Non-Verbal Animation Diversity (53-Catalog)")
    fig.tight_layout()
    out = FIG_DIR / "fig_p7_nonverbal_distribution.png"
    fig.savefig(out, bbox_inches="tight")
    plt.close(fig)
    return out


def main() -> None:
    FIG_DIR.mkdir(parents=True, exist_ok=True)
    _apply_style()
    outs = []
    if (P7_DIR / "live_15axis_test_90day.csv").exists():
        outs.append(plot_15axis_90day())
        outs.append(plot_cost_vs_quality())
        outs.append(plot_nonverbal_distribution())
    if (P7_DIR / "small_llm_40tasks_fp16_vs_int4.csv").exists():
        outs.append(plot_small_llm_40tasks())
    for o in outs:
        print(f"[PLOT OK] {o}")


if __name__ == "__main__":
    main()
