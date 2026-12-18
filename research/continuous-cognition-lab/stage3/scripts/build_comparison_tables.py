"""Build MODEL_COMPARISON.csv and ABLATION_RESULTS.csv from saved Stage-2 and Stage-3 results."""
from __future__ import annotations
import csv, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]; COG = HERE.parents[1]; STAGE2 = COG / "stage2"
R = STAGE3 / "results"; R2 = STAGE2 / "results"


def load(p): return json.loads(Path(p).read_text(encoding="utf-8"))


def main():
    rows = []
    def add(benchmark, split, setting, system, n, metric, value, secondary=None, source=""):
        rows.append({"benchmark": benchmark, "split": split, "setting": setting, "system": system, "n": n,
                     "primary_metric": metric, "primary_value": value,
                     "secondary_json": json.dumps(secondary or {}, ensure_ascii=False), "source_file": source})
    # 1 retrieval Stage2 independent pilot
    s2 = load(R2 / "stage2_independent.json")
    for name, v in s2["systems"].items():
        add("retrieval_text_evidence", "stage2_independent_pilot_272q", "strict_budget_6ids_2400B", name, 272, "work_equal_success",
            round(v["work_equal_success"], 4), {"micro_all_query_success": round(v["micro_all_query_success"], 4), "answered_rate": round(v["micro_answered_rate"], 4),
                                                 "causal": round(v["by_qtype"].get("causal", {}).get("all_query_success", 0), 4),
                                                 "foreshadow": round(v["by_qtype"].get("foreshadow", {}).get("all_query_success", 0), 4),
                                                 "av_audio": round(v["by_qtype"].get("av_audio", {}).get("all_query_success", 0), 4)},
            "stage2/results/stage2_independent.json")
    s3 = load(R / "stage3_retrieval_eval.json")
    for name, v in s3["systems"].items():
        add("retrieval_text_evidence", "stage2_independent_pilot_272q", "strict_budget_6ids_2400B", name, 272, "work_equal_success",
            round(v["work_equal_success"], 4), {"micro_all_query_success": round(v["micro_all_query_success"], 4),
                                                 "causal": round(v["by_qtype"].get("causal", {}).get("all_query_success", 0), 4),
                                                 "foreshadow": round(v["by_qtype"].get("foreshadow", {}).get("all_query_success", 0), 4),
                                                 "av_audio": round(v["by_qtype"].get("av_audio", {}).get("all_query_success", 0), 4)},
            "stage3/results/stage3_retrieval_eval.json")
    for k, v in s2.get("modality_ablation", {}).items():
        add("retrieval_modality_oracle_evidence", "stage2_independent_pilot_272q", f"oracle_{k}", v.get("system", "M_v1_lex"), 272, "work_equal_success",
            round(v["work_equal_success"], 4), {"micro_all_query_success": round(v["micro_all_query_success"], 4), "answered_rate": round(v["micro_answered_rate"], 4)},
            "stage2/results/stage2_independent.json")
    # 2 controlled v2 5 seeds
    c = load(R2 / "stage2_controlled.json")
    for x in c["aggregate"]:
        add("retrieval_controlled", "stage2_controlled_v2_5seeds", "all_queries", x["system"], None, "all_query_accuracy_mean",
            round(x["all_query_accuracy_mean"], 4), {"std": round(x.get("all_query_accuracy_std", 0), 4), "hit@5_mean": round(x.get("hit@5_mean", 0), 4),
                                                     "answer_rate_answerable": round(x.get("answer_rate_answerable_mean", 0), 4)},
            "stage2/results/stage2_controlled.json")
    # 3 tracking
    tr = load(R / "tracking_eval.json")
    for x in tr["rows"]:
        add("object_tracking", "synthetic_mot_64seq_15360frames", x["description"], x["tracker"], 15360, "idf1", x["idf1"],
            {"hota_approx": x["hota_approx"], "id_switches": x["id_switches"], "reentry_id_accuracy": x["reentry_id_accuracy"],
             "track_loss_rate": x["track_loss_rate"], "id_theft_rate": x["id_theft_rate"], "latency_ms_per_frame": x["latency_ms_per_frame"], "peak_python_mb": x["peak_python_mb"]},
            "stage3/results/tracking_eval.json")
    # 4 world model
    wm = load(R / "world_model_eval.json")
    for x in wm["rows"]:
        add("world_model_prediction", "synthetic_latent_rule_worlds_32x240", "online", x["variant"], 7680, "accuracy", x["accuracy"],
            {"brier": x["brier"], "abstain_rate": x["abstain_rate"], "action_success": x["action_success"], "late_action_success": x["late_action_success"],
             "recovery_mean_steps": x["recovery_mean_steps"], "causal_identification": x["causal_identification"], "drift_detected_rate": x["drift_detected_rate"]},
            "stage3/results/world_model_eval.json")
    # 5 visual change
    vc = load(R / "visual_change_eval.json")
    for m in ["global_mae", "region_max_cell", "region_pan_compensated_mae", "dhash_threshold_8"]:
        x = vc[m]["test"]
        add("screen_change_detection", "synthetic_160x90_4seq_test_960frames", "threshold_from_4_train_seq", m, 960, "f1", x["f1"],
            {"precision": x["precision"], "recall": x["recall"], "threshold": x["threshold"]}, "stage3/results/visual_change_eval.json")
    # 6 memory
    mm = load(R / "memory_rehydration_eval.json")
    for cond, v in mm["aggregate"].items():
        add("long_term_memory", "controlled_v2_5seeds", cond, cond, None, "detail_hit@10", v.get("detail_hit@10"),
            {k: v[k] for k in ("gist_or_detail_hit@10", "important_detail_hit@10", "low_importance_detail_hit@10", "number_span_retention@10", "order_accuracy", "storage_ratio_vs_raw", "archive_compression") if v.get(k) is not None},
            "stage3/results/memory_rehydration_eval.json")
    # 7 autonomy
    au = load(R / "autonomy_emotion_eval.json")
    for k, v in au["summary"].items():
        add("autonomous_reaction", "stage2_autonomy_streams", k, k, None, "important_coverage", v["important_coverage"],
            {kk: v[kk] for kk in ("over_silence_rate", "interruption_rate", "repetition_violations", "overreaction_on_low_salience", "speech_n", "gesture_n", "median_delay_ms", "p95_delay_ms")},
            "stage3/results/autonomy_emotion_eval.json")
    # 8 teacher distill v2
    d3 = load(R / "stage3_distill_eval.json")
    for task, tv in d3["tasks"].items():
        for model, mv in tv["models"].items():
            if "macro_f1_randomcv" in mv:
                add("distillation_v2", "stage3_teacher_v2_500_items", task, model, d3["n"], "macro_f1_randomcv", mv["macro_f1_randomcv"],
                    {"macro_f1_source_grouped": mv.get("macro_f1_source_grouped"), "int8_macro_f1": mv.get("int8_macro_f1"), "size_bytes": mv.get("size_bytes")},
                    "stage3/results/stage3_distill_eval.json")
    # 9 teacher label quality
    tq = load(R / "teacher_quality_eval.json")
    add("teacher_quality", "stage3_teacher_v2_500_items", "v2_valid_json", "Qwen3-VL-8B-improved_prompt", 500, "valid_json_rate", tq["valid_rate"],
        {"remember_true_rate_all": tq["remember_true_rate_all"], "reaction_distribution": tq["reaction_distribution"],
         "v1_v2": tq["v1_v2_comparison_shared"]}, "stage3/results/teacher_quality_eval.json")
    # 10 audio teacher
    at = load(STAGE3 / "gpu" / "outputs" / "stage3_audio_teacher_metrics.json")
    add("audio_teacher_real_speech", "fleurs_ja_dev_10clips", "Qwen2-Audio-7B-Instruct_bf16_L4", "qwen2_audio_7b", 10, "mean_char_bigram_jaccard_with_ref", at["mean_char_bigram_jaccard_with_ref"],
        {"latency_mean_s": at["latency_mean_s"], "latency_p95_s": at["latency_p95_s"], "tokens_per_s": at["tokens_per_s"], "peak_allocated_mb": at["peak_allocated_mb"],
         "gpu_util_mean": at["gpu_samples"]["util_mean"], "load_s": at["load_s"]}, "stage3/gpu/outputs/stage3_audio_teacher_metrics.json")
    with (STAGE3 / "MODEL_COMPARISON.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "split", "setting", "system", "n", "primary_metric", "primary_value", "secondary_json", "source_file"])
        w.writeheader(); w.writerows(rows)
    print("MODEL_COMPARISON rows", len(rows))

    # ---- ABLATION_RESULTS.csv ----
    arows = []
    def ab(benchmark, ablation, variant, metric, value, full_value=None, note=""):
        delta = None
        if full_value is not None and value is not None:
            try: delta = round(float(value) - float(full_value), 4)
            except Exception: pass
        arows.append({"benchmark": benchmark, "ablation": ablation, "variant": variant, "metric": metric, "value": value, "full_value": full_value, "delta_vs_full": delta, "note": note})
    full = s3["systems"]["M_v3_full"]
    for k in ["M_v3_no_causal", "M_v3_no_foreshadow", "M_v3_no_goal", "M_v3_no_type"]:
        v = s3["systems"][k]
        ab("stage2_independent_272q", "retrieval_component_removal", k, "work_equal_success", round(v["work_equal_success"], 4), round(full["work_equal_success"], 4))
        ab("stage2_independent_272q", "retrieval_component_removal", k, "causal_success", round(v["by_qtype"]["causal"]["all_query_success"], 4), round(full["by_qtype"]["causal"]["all_query_success"], 4))
        ab("stage2_independent_272q", "retrieval_component_removal", k, "foreshadow_success", round(v["by_qtype"]["foreshadow"]["all_query_success"], 4), round(full["by_qtype"]["foreshadow"]["all_query_success"], 4))
    v1 = s3["systems"]["M_v1_lex_reproduced"]
    ab("stage2_independent_272q", "stage2_to_stage3", "M_v1_lex -> M_v3_full", "work_equal_success", round(full["work_equal_success"], 4), round(v1["work_equal_success"], 4))
    ab("stage2_independent_272q", "stage2_to_stage3", "M_v1_lex -> M_v3_full", "causal_success", round(full["by_qtype"]["causal"]["all_query_success"], 4), round(v1["by_qtype"]["causal"]["all_query_success"], 4))
    ab("stage2_independent_272q", "stage2_to_stage3", "M_v1_lex -> M_v3_full", "foreshadow_success", round(full["by_qtype"]["foreshadow"]["all_query_success"], 4), round(v1["by_qtype"]["foreshadow"]["all_query_success"], 4))
    oracle_full = s2.get("modality_ablation", {}).get("all_oracle", {}).get("work_equal_success")
    for k, v in s2.get("modality_ablation", {}).items():
        ab("stage2_independent_272q", "modality_oracle", k, "work_equal_success", round(v["work_equal_success"], 4), round(oracle_full, 4) if isinstance(oracle_full, (int, float)) else None)
    # audio drop
    at_ = load(R / "audio_timing_eval.json")
    base_av = at_["retrieval_drop_audio"]["drop_0pct"]["av_audio_success"]
    base_all = at_["retrieval_drop_audio"]["drop_0pct"]["work_equal_success"]
    for k, v in at_["retrieval_drop_audio"].items():
        ab("stage2_independent_272q", "audio_asr_drop", k, "work_equal_success", v["work_equal_success"], base_all)
        ab("stage2_independent_272q", "audio_asr_drop", k, "av_audio_success", v["av_audio_success"], base_av)
    # AV timing pair matching at win=1.0s and None
    for k, v in at_["av_pair_matching"].items():
        if ("drop0_win1.0" in k) or ("drop0_winNone" in k):
            ab("synthetic_av_pairs_39", "av_timing_skew", k, "pair_match_accuracy", v)
    # memory
    base_mem = mm["aggregate"]["active_only"]
    for k in ["detail_hit@10", "low_importance_detail_hit@10", "order_accuracy", "important_detail_hit@10"]:
        ab("controlled_v2_5seeds", "selective_rehydration", "active_only -> active_plus_rehydration", k, mm["aggregate"]["active_plus_rehydration"].get(k), base_mem.get(k))
    ab("controlled_v2_5seeds", "storage_compression", "gzip_archive", "archive_compression_vs_raw", mm["aggregate"]["active_only"].get("archive_compression"))
    ab("controlled_v2_5seeds", "storage_compression", "gzip_archive", "storage_ratio_vs_raw", mm["aggregate"]["active_only"].get("storage_ratio_vs_raw"), 1.0)
    # autonomy
    for cond in ["on_time", "delayed_drop_15pct"]:
        asr = au["summary"].get(f"{cond}:two_stage_asr", {}); vad = au["summary"].get(f"{cond}:two_stage_vad", {})
        ab("stage2_autonomy_streams", "vad_immediate_suppression", f"{cond}:two_stage_asr -> two_stage_vad", "interruption_rate", vad.get("interruption_rate"), asr.get("interruption_rate"))
        ab("stage2_autonomy_streams", "vad_immediate_suppression", f"{cond}:two_stage_asr -> two_stage_vad", "important_coverage", vad.get("important_coverage"), asr.get("important_coverage"))
        imm = au["summary"].get(f"{cond}:immediate_speech", {})
        ab("stage2_autonomy_streams", "policy", f"{cond}:immediate_speech -> two_stage_vad", "interruption_rate", vad.get("interruption_rate"), imm.get("interruption_rate"))
        ab("stage2_autonomy_streams", "policy", f"{cond}:immediate_speech -> two_stage_vad", "important_coverage", vad.get("important_coverage"), imm.get("important_coverage"))
    # memory 90/180/365
    for age in ["90", "180", "365"]:
        p = mm["per_age"][age]["active_plus_rehydration"]
        ab("controlled_v2_5seeds", "retention_age", f"age_{age}d", "detail_hit@10_rehydrated", p["detail_hit@10"])
        ab("controlled_v2_5seeds", "retention_age", f"age_{age}d", "order_accuracy_rehydrated", p["order_accuracy"])
    # tracking component removal
    trmap = {x["tracker"]: x for x in tr["rows"]}
    comb = trmap["combined"]
    for k in ["iou_greedy", "kalman_iou", "appearance", "bytetrack"]:
        x = trmap[k]
        ab("synthetic_mot_64seq", "tracker_component", k, "idf1", x["idf1"], comb["idf1"])
        ab("synthetic_mot_64seq", "tracker_component", k, "reentry_id_accuracy", x["reentry_id_accuracy"], comb["reentry_id_accuracy"])
        ab("synthetic_mot_64seq", "tracker_component", k, "id_switches", x["id_switches"], comb["id_switches"])
    # world model
    wmap = {x["variant"]: x for x in wm["rows"]}
    sw = wmap["structured_with_intervention"]
    for k in ["majority_markov_baseline", "observational_correlation", "structured_no_intervention", "structured_intervention_rule_change"]:
        x = wmap[k]
        ab("synthetic_latent_rule_worlds", "world_model_variant", k, "accuracy", x["accuracy"], sw["accuracy"])
        ab("synthetic_latent_rule_worlds", "world_model_variant", k, "brier", x["brier"], sw["brier"])
        ab("synthetic_latent_rule_worlds", "world_model_variant", k, "causal_identification", x["causal_identification"], sw["causal_identification"])
    # teacher v2 vs v1
    v = tq["v1_v2_comparison_shared"]
    ab("teacher_labels_shared_314", "teacher_rubric_v2", "v1 -> v2", "remember_true_rate", v["v2_remember_true_rate"], v["v1_remember_true_rate"])
    ab("teacher_labels_shared_314", "teacher_rubric_v2", "v1 -> v2", "non_silent_rate", v["v2_non_silent_rate_excl_abstain"], v["v1_non_silent_rate"])
    # visual change
    ab("synthetic_screen_change", "change_detector", "dhash_threshold_8", "test_f1", vc["dhash_threshold_8"]["test"]["f1"], vc["region_max_cell"]["test"]["f1"])
    ab("synthetic_screen_change", "change_detector", "global_mae", "test_f1", vc["global_mae"]["test"]["f1"], vc["region_max_cell"]["test"]["f1"])
    ab("synthetic_screen_change", "change_detector", "region_pan_compensated_mae", "test_f1", vc["region_pan_compensated_mae"]["test"]["f1"], vc["region_max_cell"]["test"]["f1"])
    with (STAGE3 / "ABLATION_RESULTS.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "ablation", "variant", "metric", "value", "full_value", "delta_vs_full", "note"])
        w.writeheader(); w.writerows(arows)
    print("ABLATION_RESULTS rows", len(arows))


if __name__ == "__main__":
    main()
