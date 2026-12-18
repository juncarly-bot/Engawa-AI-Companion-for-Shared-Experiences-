"""Assemble MODEL_COMPARISON.csv from measured Stage-2 results."""
from __future__ import annotations
import csv, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE2 = HERE.parents[0]
R = STAGE2 / "results"
G = STAGE2 / "gpu" / "outputs"


def load(p, default=None):
    try:
        return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception:
        return default


def main():
    rows = []
    def add(system, family, dataset, metric, value, std="", unit="", status="measured", notes=""):
        rows.append({"system_or_model": system, "family": family, "dataset": dataset, "metric": metric,
                     "value": value, "std": std, "unit": unit, "status": status, "notes": notes})

    ctrl = load(R / "stage2_controlled.json")
    if ctrl:
        for r in ctrl["aggregate"]:
            add(r["system"], "memory_search_cpu", "controlled_v2_5seed", "all_query_accuracy", round(r.get("all_query_accuracy_mean", 0), 4), round(r.get("all_query_accuracy_std", 0), 4), "rate", "measured", f"n_answerable~464/seed, strict top10")
            add(r["system"], "memory_search_cpu", "controlled_v2_5seed", "stale_state_error_rate", round(r.get("stale_state_error_rate_mean", 0), 4), round(r.get("stale_state_error_rate_std", 0), 4), "rate", "measured", "")
            add(r["system"], "memory_search_cpu", "controlled_v2_5seed", "prediction_fact_confusion_rate", round(r.get("prediction_fact_confusion_rate_mean", 0), 4), round(r.get("prediction_fact_confusion_rate_std", 0), 4), "rate", "measured", "")
            add(r["system"], "memory_search_cpu", "controlled_v2_5seed", "order_top1_accuracy", round(r.get("order_top1_accuracy_mean", 0), 4), round(r.get("order_top1_accuracy_std", 0), 4), "rate", "measured", "")
            add(r["system"], "memory_search_cpu", "controlled_v2_5seed", "future_info_wrong_top10_rate", round(r.get("future_info_wrong_top10_rate_mean", 0), 4), round(r.get("future_info_wrong_top10_rate_std", 0), 4), "rate", "measured", "")
    ind = load(R / "stage2_independent.json")
    if ind:
        for n, s in ind["systems"].items():
            add(n, "memory_search_cpu", "independent_v2_pilot_6works", "work_equal_success_strict_budget6_2400B", round(s["work_equal_success"], 4), "", "rate", "measured_exploratory_pilot", f"all={s['micro_all_query_success']:.4f} answer_rate={s['micro_answered_rate']:.4f}")
        for v, s in ind["modality_ablation"].items():
            add(f"M_v1_lex+{v}", "memory_search_cpu", "independent_v2_pilot_6works", "work_equal_success", round(s["work_equal_success"], 4), "", "rate", "measured_exploratory_pilot",
                f"av_only={s['av_only']['micro_all_query_success']:.4f}")
    boot = load(R / "stage2_bootstrap.json")
    if boot:
        for k, v in boot["comparisons"].items():
            add(k, "memory_search_cpu", "independent_v2_pilot_6works", "paired_delta_mean", round(v["mean_delta"], 4), f"CI95[{v['bootstrap_ci95'][0]:.4f},{v['bootstrap_ci95'][1]:.4f}]", "rate", "measured_exploratory_pilot", f"min_genre_delta={min(v['genre_deltas'].values()):.4f} pass={v['passes_primary_gate_5pt']}")
    ret = load(R / "stage2_memory_retention.json")
    if ret:
        for cond, a in ret["aggregate"].items():
            add(f"non_destructive:{cond}", "memory_compression_cpu", "controlled_v2_5seed", "important_detail_hit@10", round(a.get("important_detail_hit@10", 0), 4), "", "rate", "measured", f"active_ratio={a.get('active_ratio')} number_span={a.get('number_span_retention@10')} recoverable={a.get('archived_recoverable_rate')}")
    aut = load(R / "stage2_autonomy_agg.json")
    if aut:
        for k, a in aut.items():
            add(f"autonomy:{k}", "autonomy_proxy_cpu", "independent_v2_6works", "important_coverage", a["important_coverage"], "", "rate", "proxy_measured", f"interruption={a['interruption_rate']} overreaction={a['overreaction_on_low_salience']} repetition={a['repetition_violations']}")
    teach = load(R / "teacher_eval.json")
    if teach:
        tq = teach.get("teacher_qa", {})
        add("Qwen3-VL-8B-Instruct", "visual_teacher_L4", "independent_v2_30_balanced_QA", "qa_accuracy", tq.get("accuracy"), "", "rate", "measured_teacher", f"n={tq.get('n_valid')} all-A bias removed")
        for label, v in teach.get("retrieval", {}).items():
            add(f"M_v1_lex:{label}", "memory_search_cpu", "independent_v2_pilot_6works", "work_equal_success", round(v["work_equal_success"], 4), "", "rate", "measured_exploratory_pilot", f"av_visual={v['av_visual_micro_success']:.4f}")
    dist = load(R / "stage2_distill_eval.json")
    if dist:
        for n, m in dist["models"].items():
            add(n, "distilled_gate", "stage2_distill_pool_unique_text", "macro_f1", round(m["macro_f1_mean"], 4), round(m.get("macro_f1_std", 0), 4), "f1", "measured_research_prototype", f"size_bytes={m.get('size_bytes')} int8_drop={m.get('int8_f1_drop')}")
    gpu = load(G / "metrics.json", {}) or {}
    add("Qwen3-VL-8B-Instruct (L4 trial)", "visual_teacher_L4", "independent_v2_100_intervals_trial", "caption_latency_mean_s", gpu.get("caption_latency_mean_s", ""), "", "s", "measured", f"70 extra captions; gpu_util_mean={gpu.get('gpu_samples',{}).get('util_mean')}; vram_peak_mb={gpu.get('peak_allocated_mb')}")
    with (STAGE2 / "MODEL_COMPARISON.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["system_or_model", "family", "dataset", "metric", "value", "std", "unit", "status", "notes"])
        w.writeheader(); w.writerows(rows)
    print("wrote", STAGE2 / "MODEL_COMPARISON.csv", "rows", len(rows))


if __name__ == "__main__":
    main()
