"""Build Stage-5 MODEL_COMPARISON.csv and ABLATION_RESULTS.csv from results JSONs."""
from __future__ import annotations
import csv, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
R = STAGE5 / "results"


def load(n, d=None):
    p = R / n
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else d


def main():
    rows = []
    def add(benchmark, split, setting, system, n, metric, value, secondary=None, source=""):
        rows.append({"benchmark": benchmark, "split": split, "setting": setting, "system": system, "n": n, "primary_metric": metric, "primary_value": value,
                     "secondary_json": json.dumps(secondary or {}, ensure_ascii=False), "source_file": source})
    # video scene
    sc = load("video_scene_metrics.json", {})
    if sc:
        for m, v in sc.get("threshold_results", {}).items():
            for film, e in v.get("per_film", {}).items():
                add("real_film_scene_change", f"{film}_2fps_{e['n_ref_events']}refcuts", "threshold_calibrated_on_bbb", m, e["n_ref_events"] if "n_ref_events" in e else None,
                    "f1_vs_ffmpeg_ref", e["f1"], {k: e[k] for k in ("precision", "recall", "selected_fraction", "event_recall_within_1sample", "false_triggers_per_min_nonref", "threshold")}, "results/video_scene_metrics.json")
        for film, e in sc.get("adaptive_selection_region", {}).items():
            add("real_film_adaptive_selection", f"{film}_2fps", "region_max_cell_thr_from_bbb", "adaptive_region", e.get("n_ref_events"), "selected_fraction", e["selected_fraction"],
                {k: e[k] for k in ("event_recall_within_1sample", "false_triggers_per_min_nonref", "precision", "recall", "f1", "threshold")}, "results/video_scene_metrics.json")
    # tracking
    tr = load("tracking_metrics.json", {})
    if tr:
        for film, x in tr.get("cross_domain_yolos", {}).items():
            add("yolos_cross_domain_real_film", f"{film}_24frames", "COCO-pretrained_yolos_tiny_T4", "YOLOS-tiny", x.get("n_frames"), "mean_detections_per_frame", x.get("mean_detections_per_frame"),
                {k: x.get(k) for k in ("mean_person_detections_per_frame", "person_frames_fraction", "mean_confidence", "latency_ms_mean", "top5_label_ids")}, "results/tracking_metrics.json")
        for film in ["bbb", "tos", "ed"]:
            seg = tr.get("tracking_segments", {}).get(film, {})
            for k, v in seg.items():
                if k.startswith("_"): continue
                add("real_film_tracking_proxy", f"{film}_45s_4fps", "pseudo_GT_highconf_YOLOS_Hungarian", k, seg.get("_timing", {}).get("frames"), "proxy_idf1", v.get("proxy_idf1"),
                    {kk: v.get(kk) for kk in ("id_switches", "reentry_events", "reentry_same_id_rate", "tracker_detections", "ref_detections")}, "results/tracking_metrics.json")
            if "_timing" in seg:
                t = seg["_timing"]
                add("real_film_tracking_proxy_timing", f"{film}_45s_4fps", "YOLOS+CLIP_appearance_T4", "perception_cost", t.get("frames"), "total_perception_ms_per_frame", t.get("total_perception_plus_tracker_ms_mean_estimate"),
                    {kk: t.get(kk) for kk in ("yolos_ms_mean", "yolos_ms_p95", "clip_crop_feature_ms_per_frame_mean", "clip_crop_feature_ms_per_detection_mean", "detections_per_frame_mean", "person_det_per_frame_mean")}, "results/tracking_metrics.json")
    # VAD / audio
    vad = load("audio_vad.json", {})
    if vad:
        for film, v in vad.get("films", {}).items():
            if "speech_fraction" in v:
                add("vad_real_film_audio", film, "silero_vad_cpu_16k", "Silero-VAD", None, "speech_fraction", v["speech_fraction"],
                    {k: v[k] for k in ("non_speech_fraction", "n_speech_segments", "vad_realtime_factor", "duration_s")}, "results/audio_vad.json")
        add("vad_real_film_audio", "fleurs_40_real_speech", "silero_vad_cpu_16k", "Silero-VAD", 40, "mean_speech_fraction", vad.get("fleurs_40", {}).get("mean_speech_fraction"), vad.get("fleurs_40", {}), "results/audio_vad.json")
        c = vad.get("asr_cost_estimate_with_vad", {})
        add("asr_cost_estimate_hypothetical", "60min_session", "vad_speech_fraction_mean_films", "VAD_on_vs_off", None, "with_vad_usd", c.get("with_vad_60min_usd"),
            {"without_vad_usd": c.get("without_vad_60min_usd"), "cost_reduction_pct": c.get("cost_reduction_pct"), "assumed_usd_per_min": c.get("assumed_asr_usd_per_min"), "actual_paid_api": 0}, "results/audio_vad.json")
    wh = load("whisper_stress.json", {})
    if wh:
        for short, x in wh.get("models", {}).items():
            for cond, m in x.get("conditions", {}).items():
                add("whisper_real_speech_bgm_stress", f"fleurs40_{cond}", "T4_bf16_greedy", f"whisper-{short}", 40, "corpus_cer", m["corpus_cer"],
                    {k: m[k] for k in ("latency_mean_s", "latency_p95_s", "rtf")} | {"peak_allocated_mb": x.get("peak_allocated_mb"), "load_s": x.get("load_s")}, "results/whisper_stress.json")
    cl = load("clap_stream.json", {})
    if cl:
        add("clap_real_audio_stream", "esc50_test_60clips_5s", "zero_shot_50class_T4", "CLAP_HTSAT", 60, "clean_top1", cl.get("clean_test_subset_top1"),
            {k: cl.get(k) for k in ("single_clip_latency_ms_mean", "single_clip_latency_ms_p95", "batch_per_clip_ms_mean", "peak_vram_mb", "load_s")}, "results/clap_stream.json")
        for snr, v in cl.get("overlap_mixtures", {}).items():
            add("clap_real_audio_overlap", f"esc50_mixtures_snr{snr}dB", "zero_shot_50class_T4", "CLAP_HTSAT", v.get("n_mixtures"), "target_top1_acc", v.get("target_top1_acc"), {"target_top3_acc": v.get("target_top3_acc")}, "results/clap_stream.json")
        on = cl.get("onset_stream", {})
        add("clap_real_audio_onset", "esc50_60clips_concatenated", "2s_window_0.25hop_zero_shot", "CLAP_HTSAT", on.get("n_clips"), "detected_rate", on.get("detected_rate"),
            {"onset_mae_s": on.get("onset_mae_s"), "onset_bias_s": on.get("onset_bias_s"), "window_s": on.get("window_s"), "hop_s": on.get("hop_s")}, "results/clap_stream.json")
        for film, x in cl.get("film_excerpt_tags", {}).items():
            add("clap_film_audio_tags_no_gt", f"{film}_60s_excerpt", "5s_window_1s_hop_zero_shot", "CLAP_HTSAT", x.get("n_windows"), "single_window_latency_ms_mean", x.get("single_window_latency_ms_mean"),
                {"p95_ms": x.get("single_window_latency_ms_p95"), "top_tags": x.get("top_tags", [])[:4], "film_domain_gt": None}, "results/clap_stream.json")
    # mini GT
    mg = load("mini_gt_eval.json", {})
    if mg:
        qc = mg.get("query_counts", {})
        for pool, v in mg.get("modality_ablation", {}).items():
            add("mini_gt_modality_ablation", "real_films_3_auto_QA_87answer", pool, "FastRanker", v.get("n_answerable"), "top1_hit_rate", v.get("top1_hit_rate"), {"order_top1": v.get("order_top1_accuracy"), "order_n": v.get("order_n"), "query_counts": qc}, "results/mini_gt_eval.json")
        for k, v in mg.get("degradations", {}).items():
            add("mini_gt_degradation", "real_films_3_auto_QA", k, "FastRanker", v.get("n_answerable"), "top1_hit_rate", v.get("top1_hit_rate"), {"order_top1": v.get("order_top1_accuracy")}, "results/mini_gt_eval.json")
        v2 = mg.get("v2_protocol_mini_gt", {})
        if v2:
            add("submission_v2_mini_gt", "real_films_3_auto_QA_117", "text_protocol_conversion", "submission_v2", v2.get("n_answerable"), "answerable_id_hit@6", v2.get("answerable_id_hit@6_rate"),
                {"answerable_answered_rate": v2.get("answerable_answered_rate"), "reject_abstain_recall": v2.get("reject_abstain_recall"), "reject_over_answer_rate": v2.get("reject_over_answer_rate")}, "results/mini_gt_eval.json")
        for film, v in mg.get("event_timing_prediction_proxy", {}).get("leave_one_film_out", {}).items():
            add("event_timing_prediction_proxy", f"leave_one_film_out_{film}", "logreg_on_frame_change_signals", "next1s_cut", v.get("n_test"), "brier", v.get("brier"),
                {"accuracy": v.get("accuracy"), "majority_brier": v.get("baseline_brier_majority"), "ece_10bin": v.get("ece_10bin"), "positive_rate": v.get("positive_rate")}, "results/mini_gt_eval.json")
    # memory update/rejection
    mem = load("memory_update_rejection_eval.json", {})
    if mem:
        su = mem.get("state_update_correction", {})
        add("memory_update_correction", "real_books_constructed_updates52", "FastRanker_730d", "state_update", su.get("n_cases"), "new_fact_top1_rate", su.get("new_fact_top1_rate"), {"stale_old_above_new_rate": su.get("stale_old_above_new_rate")}, "results/memory_update_rejection_eval.json")
        sim = mem.get("similar_event_confusion", {})
        add("memory_similar_confusion", "real_books_shared_token_pairs44", "FastRanker_730d", "similar_event", sim.get("n_pairs"), "target_top1_rate", sim.get("target_top1_rate"), {"distractor_top1_confusion_rate": sim.get("similar_distractor_top1_confusion_rate")}, "results/memory_update_rejection_eval.json")
        add("memory_deletion", "real_books_730d_20deleted", "gzip_reload", "deletion_cascade", 20, "reemerged", mem.get("deletion_restart", {}).get("reemerged_after_gzip_reload"), {}, "results/memory_update_rejection_eval.json")
        rc = mem.get("rejection_calibration", {})
        for nm, vals in [("calibration_botchan", rc.get("calibration_botchan")), ("test_kokoro", rc.get("test_kokoro")), ("all_data", rc.get("all_data"))]:
            if vals:
                add("memory_reject_calibration", "real_books_answer121_reject60", nm, "coverage_threshold", vals.get("n_reject") or rc.get("total"), "reject_abstain_recall", vals.get("reject_abstain_recall"),
                    {k: vals.get(k) for k in ("answerable_answered_rate", "reject_over_answer_rate", "abstain_precision", "balanced_accuracy")}, "results/memory_update_rejection_eval.json")
    # lowdim distill
    ld = load("phase0_lowdim_distill.json", {})
    if ld:
        for task, tv in ld.get("tasks", {}).items():
            for mname, mv in tv.get("models", {}).items():
                add("distillation_lowdim30", "stage3_teacher_v2_500labels", task, mname, ld.get("n"), "source_grouped_cv_macro_f1", mv.get("source_grouped_cv_macro_f1"),
                    {"randomcv": mv.get("randomcv_macro_f1"), "old_to_new": mv.get("old_to_new"), "new_to_old": mv.get("new_to_old"), "loro_mean": mv.get("leave_one_genre_out_mean")}, "results/phase0_lowdim_distill.json")
    # android conversion
    av = load("android_conversion.json", {})
    if av:
        for task, v in av.get("tasks", {}).items():
            add("android_model_conversion", task, "colab_vm_cpu_not_device", "onnx_tflite", None, "onnx_int8_store_bytes", v.get("int8_store_onnx_bytes"),
                {k: v.get(k) for k in ("fp32_onnx_bytes", "onnxruntime_cpu_ms_per_sample", "tflite_fp32_bytes", "tflite_dynamic_range_int8_bytes", "tflite_cpu_ms_per_sample")}, "results/android_conversion.json")
    # submission v2 local
    s2 = load("independent_submission_v2_local_test.json", {})
    if s2:
        for nm, vals in [("calibration_3works", s2.get("calibration_best")), ("heldout_3works", s2.get("heldout_test")), ("all_data", s2.get("default_params_all_data"))]:
            if vals:
                add("submission_v2_local_public_pilot", "stage2_pilot_272ans_80pseudoreject", nm, "submission_v2", vals.get("n_answerable"), "answerable_id_hit@6_rate", vals.get("answerable_id_hit@6_rate"),
                    {k: vals.get(k) for k in ("answerable_answered_rate", "reject_abstain_recall", "reject_over_answer_rate", "abstain_precision", "schema_valid_rate")} | {"latency_ms_per_query": s2.get("latency_ms_per_query")}, "results/independent_submission_v2_local_test.json")
    with (STAGE5 / "MODEL_COMPARISON.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "split", "setting", "system", "n", "primary_metric", "primary_value", "secondary_json", "source_file"])
        w.writeheader(); w.writerows(rows)
    print("MODEL_COMPARISON rows", len(rows))
    # ---------------- ABLATIONS ----------------
    ar = []
    def ab(benchmark, ablation, variant, metric, value, full_value=None, note=""):
        delta = None
        if full_value is not None and value is not None:
            try: delta = round(float(value) - float(full_value), 4)
            except Exception: pass
        ar.append({"benchmark": benchmark, "ablation": ablation, "variant": variant, "metric": metric, "value": value, "full_value": full_value, "delta_vs_full": delta, "note": note})
    if sc:
        for film in ["bbb", "tos", "ed"]:
            g = sc["threshold_results"]["global_mae"]["per_film"][film]; r = sc["threshold_results"]["region_max_cell"]["per_film"][film]
            p = sc["threshold_results"]["pan_comp_mae"]["per_film"][film]; dh = sc["threshold_results"]["dhash_hamming"]["per_film"][film]
            ab(f"real_film_{film}", "scene_detector", "global_mae -> region_max_cell", "f1", r["f1"], g["f1"])
            ab(f"real_film_{film}", "scene_detector", "global_mae -> pan_comp_mae", "f1", p["f1"], g["f1"])
            ab(f"real_film_{film}", "scene_detector", "global_mae -> dhash_hamming", "f1", dh["f1"], g["f1"])
            ad = sc["adaptive_selection_region"][film]
            ab(f"real_film_{film}", "adaptive_frame_selection", "region threshold", "selected_fraction", ad["selected_fraction"], 1.0)
    if tr:
        for film in ["bbb", "tos", "ed"]:
            seg = tr["tracking_segments"].get(film, {})
            comb = seg.get("combined", {})
            for k in ["iou", "kalman_iou", "appearance"]:
                if k in seg and comb:
                    ab(f"real_film_tracking_{film}", "tracker_component", f"combined -> {k}", "proxy_idf1", seg[k].get("proxy_idf1"), comb.get("proxy_idf1"))
                    ab(f"real_film_tracking_{film}", "tracker_component", f"combined -> {k}", "id_switches", seg[k].get("id_switches"), comb.get("id_switches"))
    if wh:
        for short, x in wh.get("models", {}).items():
            c = x.get("conditions", {})
            if "clean" in c and "snr0" in c:
                ab("fleurs40_bgm_stress", "snr_degradation", f"whisper-{short}: clean -> snr0", "corpus_cer", c["snr0"]["corpus_cer"], c["clean"]["corpus_cer"], "lower is better; real film audio mixed at SNR0")
        xb = wh["models"]["base"]["conditions"]; xs = wh["models"]["small"]["conditions"]; xt = wh["models"]["tiny"]["conditions"]
        ab("fleurs40_clean", "whisper_size", "tiny -> base", "corpus_cer", xb["clean"]["corpus_cer"], xt["clean"]["corpus_cer"])
        ab("fleurs40_clean", "whisper_size", "base -> small", "corpus_cer", xs["clean"]["corpus_cer"], xb["clean"]["corpus_cer"])
        ab("fleurs40_clean", "whisper_size", "base -> small", "latency_mean_s", xs["clean"]["latency_mean_s"], xb["clean"]["latency_mean_s"])
        ab("fleurs40_clean", "whisper_size", "base -> small", "peak_allocated_mb", wh["models"]["small"]["peak_allocated_mb"], wh["models"]["base"]["peak_allocated_mb"])
    if cl:
        clean = cl.get("clean_test_subset_top1"); ov = cl.get("overlap_mixtures", {})
        ab("clap_esc50_stream", "overlapping_sources", "clean -> snr0 overlap", "top1_acc", ov.get("0.0", {}).get("target_top1_acc"), clean)
        ab("clap_esc50_stream", "overlapping_sources", "clean -> snr-6 overlap", "top1_acc", ov.get("-6.0", {}).get("target_top1_acc"), clean)
        ab("clap_esc50_stream", "latency_regime", "single call -> batch per clip", "latency_ms_mean", cl.get("batch_per_clip_ms_mean"), cl.get("single_clip_latency_ms_mean"), "batch includes cold start; single includes per-call preprocessing; both T4")
        ab("clap_esc50_stream", "onset_detection", "2s window zero-shot", "detected_rate", cl.get("onset_stream", {}).get("detected_rate"))
    if vad:
        c = vad.get("asr_cost_estimate_with_vad", {})
        ab("asr_cost_hypothetical", "vad", "no_vad -> vad", "usd_per_hour", c.get("with_vad_60min_usd"), c.get("without_vad_60min_usd"), "hypothetical $0.006/min; real films speech fraction mean .134")
    if mg:
        allv = mg["modality_ablation"]["all"]["top1_hit_rate"]
        for pool in ["text_only", "text_plus_visual", "text_plus_audio"]:
            ab("mini_gt_real_films", "modality_evidence", f"all -> {pool}", "top1_hit_rate", mg["modality_ablation"][pool]["top1_hit_rate"], allv)
        for k in ["drop_audio_30pct", "drop_visual_30pct"]:
            ab("mini_gt_real_films", "evidence_drop", f"all -> {k}", "top1_hit_rate", mg["degradations"][k]["top1_hit_rate"], allv)
        for film, v in mg.get("event_timing_prediction_proxy", {}).get("leave_one_film_out", {}).items():
            ab(f"event_timing_prediction_{film}", "vs_majority", "model -> majority", "brier", v.get("baseline_brier_majority"), v.get("brier"), "negative delta means model worse (higher Brier)")
    if mem:
        rc = mem["rejection_calibration"]
        for nm, key in [("calibration_botchan", "calibration_botchan"), ("test_kokoro", "test_kokoro")]:
            v = rc[key]
            ab("memory_reject_calibration", "abstention_threshold", "no_abstain -> coverage threshold", "reject_abstain_recall", v["reject_abstain_recall"], 0.0)
            ab("memory_reject_calibration", "abstention_threshold", "no_abstain -> coverage threshold", "answerable_answered_rate", v["answerable_answered_rate"], 1.0)
    if ld:
        import json as _j
        s4_path = STAGE5.parents[0] / "stage4" / "results" / "stage4_distill_eval.json"
        if s4_path.exists():
            s4 = _j.loads(s4_path.read_text(encoding="utf-8"))
            for task, tv in ld["tasks"].items():
                best = tv["best_by_source_grouped"]; best_src = tv["best_source_grouped_macro_f1"]
                for ref_name, ref_val in [("stage4_578d_linear", tv.get("stage4_578d_linear_reference", {}).get("source_grouped_cv_macro_f1")), ("stage4_best_model", tv.get("stage4_best_source_grouped_reference"))]:
                    ab("distillation_teacher_v2_500", "feature_dim", f"{ref_name} -> lowdim30_best({best})", "source_grouped_cv_macro_f1", best_src, ref_val)
                ab("distillation_teacher_v2_500", "old_to_new", f"lowdim30_best({best}) vs stage4_578d_linear", "old_to_new_macro_f1", tv["models"][best].get("old_to_new"), tv.get("stage4_578d_linear_reference", {}).get("old_to_new_macro_f1"))
    if av:
        for task, v in av.get("tasks", {}).items():
            ab(f"android_conversion_{task}", "quantization", "onnx fp32 -> int8_storage", "bytes", v.get("int8_store_onnx_bytes"), v.get("fp32_onnx_bytes"))
            ab(f"android_conversion_{task}", "quantization", "tflite fp32 -> dynamic_range_int8", "bytes", v.get("tflite_dynamic_range_int8_bytes"), v.get("tflite_fp32_bytes"))
    if s2:
        allv = s2.get("default_params_all_data", {}); hel = s2.get("heldout_test", {})
        ab("submission_v2_local", "abstention", "no_abstain(stage3 idhit .966) -> v2 heldout", "answerable_id_hit@6_rate", hel.get("answerable_id_hit@6_rate"), 0.9658, "Stage3 local conversion id-hit .9658; v2 heldout .8403 due abstention")
        ab("submission_v2_local", "abstention", "no_abstain(reject recall 0) -> v2 heldout", "reject_abstain_recall", hel.get("reject_abstain_recall"), 0.0)
    with (STAGE5 / "ABLATION_RESULTS.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "ablation", "variant", "metric", "value", "full_value", "delta_vs_full", "note"])
        w.writeheader(); w.writerows(ar)
    print("ABLATION_RESULTS rows", len(ar))


if __name__ == "__main__":
    main()
