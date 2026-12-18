"""Build Stage-4 MODEL_COMPARISON.csv and ABLATION_RESULTS.csv from saved result JSONs."""
from __future__ import annotations
import csv, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
ROOT = HERE.parents[4]
STAGE3 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
R = STAGE4 / "results"


def load(p, default=None):
    p = Path(p)
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else default


def main():
    rows = []
    def add(benchmark, split, setting, system, n, metric, value, secondary=None, source=""):
        rows.append({"benchmark": benchmark, "split": split, "setting": setting, "system": system, "n": n, "primary_metric": metric,
                     "primary_value": value, "secondary_json": json.dumps(secondary or {}, ensure_ascii=False), "source_file": source})
    # real speech
    wb = load(R / "whisper_base_s4_metrics.json"); ws = load(R / "whisper_small_s4_metrics.json"); qa = load(R / "qwen2_audio_s4_metrics.json")
    if wb: add("speech_recognition_real", "fleurs_ja_dev_40clips", "greedy_bf16_GPU", "openai/whisper-base", 40, "corpus_cer", wb["corpus_cer"],
               {k: wb[k] for k in ("latency_mean_s", "latency_p95_s", "rtf_mean", "peak_allocated_mb", "exact_match_rate")}, "results/whisper_base_s4_metrics.json")
    if ws: add("speech_recognition_real", "fleurs_ja_dev_40clips", "greedy_bf16_GPU", "openai/whisper-small", 40, "corpus_cer", ws["corpus_cer"],
               {k: ws[k] for k in ("latency_mean_s", "latency_p95_s", "rtf_mean", "peak_allocated_mb", "exact_match_rate")}, "results/whisper_small_s4_metrics.json")
    if qa: add("audio_caption_real", "fleurs_ja_dev_10clips_disjoint_stage3", "bf16_L4_greedy", "Qwen/Qwen2-Audio-7B-Instruct", 10, "mean_char_bigram_jaccard_with_ref", qa["mean_char_bigram_jaccard_with_ref"],
               {k: qa[k] for k in ("latency_mean_s", "latency_p95_s", "tokens_per_s", "peak_allocated_mb")}, "results/qwen2_audio_s4_metrics.json")
    esc = load(R / "esc50_metrics.json")
    if esc:
        for k, v in esc["probes"].items():
            add("audio_event_classification_real", "esc50_folds1-3train_folds4-5test", "frozen_embedding_linear_probe", k, esc["n_clips"], "macro_f1", v["macro_f1"],
                {"accuracy": v["accuracy"], "dim": v["dim"], "train_n": v["train_n"], "test_n": v["test_n"]}, "results/esc50_metrics.json")
        zs = esc.get("clap_zero_shot", {})
        if zs: add("audio_event_classification_real", "esc50_folds4-5_test_800", "zero_shot_text_prompt", "CLAP_zero_shot", zs.get("n_test"), "macro_f1", zs.get("zero_shot_macro_f1"),
                   {"top1": zs.get("zero_shot_top1")}, "results/esc50_metrics.json")
        add("audio_event_classification_real", "esc50_2000clips", "embedding_extraction_T4", "CLAP_HTSAT", 2000, "latency_s_per_clip", esc["latency_s_per_clip"].get("clap_mean"),
            {"clap_p95": esc["latency_s_per_clip"].get("clap_p95"), "clap_peak_vram_mb": esc["peak_vram_mb"].get("clap"), "ast_logged_approx_s_per_clip": 0.089}, "results/esc50_metrics.json")
    # real COCO detection
    for fn, tag in [("coco_yolos_tiny_metrics.json", "YOLOS-tiny"), ("coco_detr_resnet50_metrics.json", "DETR-ResNet50")]:
        m = load(R / fn)
        if m:
            add("object_detection_real", "coco_val2017_subset_120imgs_920ann_77cats", "COCO-pretrained_in-domain_T4", tag, 120, "coco_ap50_95", m["coco_ap50_95"],
                {"ap50": m["coco_ap50"], "ar100": m["coco_ar100"], "params_m": m["params_m"], "latency_mean_ms": round(m["latency_mean_s"] * 1000, 2),
                 "latency_p95_ms": round(m["latency_p95_s"] * 1000, 2), "fps": m["fps"], "peak_vram_mb": m["peak_allocated_mb"], "mean_det_per_image": m["mean_detections_per_image"]}, f"results/{fn}")
    # real book memory
    mem = load(R / "memory_stage4_eval.json")
    if mem:
        real = mem["real_books"]
        for age in ("90", "180", "365", "730"):
            for cond, v in real["agg"][age].items():
                add("long_term_memory_real_books", f"progressive_corpus_age{age}d", cond, "FastRanker", v["n_queries"], "detail_hit@10", v["detail_hit@10"],
                    {"number_hit@10": v["number_span_hit@10"], "keyword_hit@10": v["keyword_lookup_hit@10"], "order_accuracy": v["order_accuracy"],
                     "corpus_n": v["n_corpus"], "active_n": v["n_active"], "archived_n": v["n_archived"], "storage_ratio_vs_raw": v["storage_ratio_vs_raw"],
                     "archive_compression_vs_raw": v["archive_compression_vs_raw"]}, "results/memory_stage4_eval.json")
        syn = mem["synthetic"]["aggregate"].get("90", {})
        for cond, v in syn.items():
            add("long_term_memory_synthetic", "controlled_v2_5seeds_90d", cond, "FastRanker", None, "detail_hit@10", v["detail_hit@10"],
                {"number_hit@10": v["number_span_retention@10"], "order_accuracy": v["order_accuracy"], "important": v["important_detail_hit@10"], "low_importance": v["low_importance_detail_hit@10"]},
                "results/memory_stage4_eval.json")
    # causal real text
    cz = load(R / "causal_real_text_eval.json")
    if cz:
        for name, v in cz["systems"].items():
            add("causal_retrieval_real_books_autolabel", "botchan_kokoro_explicit_connectives_160q", "cause_edge_injected", name, cz["n_queries"], "cause_hit@1", v["cause_hit@1"],
                {"cause_hit@10": v["cause_hit@10"]}, "results/causal_real_text_eval.json")
    # distill stage4
    ds = load(R / "stage4_distill_eval.json")
    if ds:
        for task, tv in ds["tasks"].items():
            for model, mv in tv["models"].items():
                if "randomcv_macro_f1" in mv:
                    add("distillation_stage4", "stage3_teacher_v2_500labels", task, model, ds["n"], "randomcv_macro_f1", mv["randomcv_macro_f1"],
                        {k: mv.get(k) for k in ("source_grouped_cv_macro_f1", "old_to_new_macro_f1", "new_to_old_macro_f1", "leave_one_genre_out_mean", "int8_macro_f1", "json_bytes", "int8_size_bytes")},
                        "results/stage4_distill_eval.json")
            add("teacher_rule_agreement", "stage3_teacher_v2_500labels", task, "Rule_vs_teacher_v2", ds["n"], "macro_f1", tv["rule_agreement_with_teacher_macro_f1"], {}, "results/stage4_distill_eval.json")
    with (STAGE4 / "MODEL_COMPARISON.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "split", "setting", "system", "n", "primary_metric", "primary_value", "secondary_json", "source_file"])
        w.writeheader(); w.writerows(rows)
    print("MODEL_COMPARISON rows", len(rows))

    # ablations
    ar = []
    def ab(benchmark, ablation, variant, metric, value, full_value=None, note=""):
        delta = None
        if full_value is not None and value is not None:
            try: delta = round(float(value) - float(full_value), 4)
            except Exception: pass
        ar.append({"benchmark": benchmark, "ablation": ablation, "variant": variant, "metric": metric, "value": value, "full_value": full_value, "delta_vs_full": delta, "note": note})
    if wb and ws:
        ab("fleurs_ja_dev_40", "whisper_size", "whisper-base -> whisper-small", "corpus_cer", ws["corpus_cer"], wb["corpus_cer"], "lower is better")
        ab("fleurs_ja_dev_40", "whisper_size", "whisper-base -> whisper-small", "latency_mean_s", ws["latency_mean_s"], wb["latency_mean_s"])
        ab("fleurs_ja_dev_40", "whisper_size", "whisper-base -> whisper-small", "peak_allocated_mb", ws["peak_allocated_mb"], wb["peak_allocated_mb"])
    if qa:
        ab("fleurs_ja_dev_10_disjoint", "audio_teacher_recheck", "Stage3 Qwen2Audio 10 clips (Jaccard .1394) -> Stage4 10 clips", "mean_char_bigram_jaccard", qa["mean_char_bigram_jaccard_with_ref"], 0.1394, "different 10 clips; clip sampling variance")
    if esc:
        p = esc["probes"]; zs = esc.get("clap_zero_shot", {})
        ab("esc50_real", "audio_embedding", "log_mel -> ast", "macro_f1", p["ast_embedding_768d"]["macro_f1"], p["log_mel_mean_std_128d"]["macro_f1"])
        ab("esc50_real", "audio_embedding", "ast -> clap", "macro_f1", p["clap_embedding_512d"]["macro_f1"], p["ast_embedding_768d"]["macro_f1"])
        ab("esc50_real", "clap_label_supervision", "clap_zero_shot -> clap_linear_probe", "macro_f1", p["clap_embedding_512d"]["macro_f1"], zs.get("zero_shot_macro_f1"))
    for fn, tag in [("coco_yolos_tiny_metrics.json", "YOLOS-tiny"), ("coco_detr_resnet50_metrics.json", "DETR-ResNet50")]:
        m = load(R / fn)
        if m and tag == "YOLOS-tiny": y = m
        if m and tag == "DETR-ResNet50": d = m
    if 'y' in dir() and 'd' in dir():
        ab("coco_val2017_120imgs", "detector_size", "YOLOS-tiny -> DETR-R50", "coco_ap50_95", d["coco_ap50_95"], y["coco_ap50_95"])
        ab("coco_val2017_120imgs", "detector_size", "YOLOS-tiny -> DETR-R50", "latency_ms", round(d["latency_mean_s"] * 1000, 2), round(y["latency_mean_s"] * 1000, 2))
        ab("coco_val2017_120imgs", "detector_size", "YOLOS-tiny -> DETR-R50", "params_m", d["params_m"], y["params_m"])
    if mem:
        syn = mem["synthetic"]["aggregate"].get("90", {})
        for cname in ("active_only", "rehyd_lex5_notime", "rehyd_indexed_union"):
            v = syn.get(cname, {})
            for k, mk in (("detail_hit@10", "detail_hit@10"), ("number_span_retention@10", "number_hit@10"), ("order_accuracy", "order_accuracy")):
                if cname != "active_only":
                    ab("controlled_v2_5seeds_90d", "memory_rehydration", f"active_only -> {cname}", k, v.get(k), syn.get("active_only", {}).get(k))
        ab("controlled_v2_5seeds_90d", "memory_rehydration", "lex5_notime -> indexed_union", "number_hit@10", syn.get("rehyd_indexed_union", {}).get("number_span_retention@10"), syn.get("rehyd_lex5_notime", {}).get("number_span_retention@10"))
        real = mem["real_books"]["agg"]["730"]
        for cname in ("rehyd_lex5_notime", "rehyd_indexed_union"):
            for k in ("number_span_hit@10", "keyword_lookup_hit@10", "detail_hit@10", "order_accuracy"):
                ab("real_books_730d_121q", "memory_rehydration", f"active_only -> {cname}", k, real[cname].get(k), real["active_only"].get(k))
        ab("real_books_730d_121q", "memory_rehydration", "lex5_notime -> indexed_union", "order_accuracy", real["rehyd_indexed_union"]["order_accuracy"], real["rehyd_lex5_notime"]["order_accuracy"])
        ab("real_books_730d_121q", "archive_storage", "raw -> gzip archive + active", "storage_ratio_vs_raw", real["full_raw"]["storage_ratio_vs_raw"], 1.0)
        ab("real_books_730d_121q", "archive_storage", "raw -> gzip archive + active", "archive_compression_vs_raw", real["full_raw"]["archive_compression_vs_raw"], 0.0)
    if cz:
        sy = cz["systems"]
        ab("real_books_causal_160q_autolabel", "cause_resolver", "M_v1_lex -> M_v3_causal", "cause_hit@1", sy["M_v3_causal"]["cause_hit@1"], sy["M_v1_lex"]["cause_hit@1"], "cause edges injected; auto-labelled explicit connectives; not causal understanding")
        ab("real_books_causal_160q_autolabel", "cause_resolver", "M_v3_no_causal -> M_v3_causal", "cause_hit@10", sy["M_v3_causal"]["cause_hit@10"], sy["M_v3_no_causal"]["cause_hit@10"], "cause edges injected")
    if ds:
        s3d = load(STAGE3 / "results" / "stage3_distill_eval.json")
        for task, tv in ds["tasks"].items():
            lr = tv["models"].get("LogisticRegression", {})
            if s3d and task in s3d["tasks"]:
                old = s3d["tasks"][task]["models"]["LogisticRegression"]
                ab("teacher_v2_500labels", "feature_set_stage3_to_stage4", "289d -> 578d LogisticRegression", "randomcv_macro_f1", lr.get("randomcv_macro_f1"), old.get("macro_f1_randomcv"))
                ab("teacher_v2_500labels", "feature_set_stage3_to_stage4", "289d -> 578d LogisticRegression", "source_grouped_cv_macro_f1", lr.get("source_grouped_cv_macro_f1"), old.get("macro_f1_source_grouped"))
            dt = tv["models"].get("DecisionTree", {})
            ab("teacher_v2_500labels", "model_family", "LogisticRegression -> DecisionTree", "source_grouped_cv_macro_f1", dt.get("source_grouped_cv_macro_f1"), lr.get("source_grouped_cv_macro_f1"))
            if lr.get("old_to_new_macro_f1") is not None:
                ab("teacher_v2_500labels", "model_family", "LogisticRegression -> GBDT", "old_to_new_macro_f1", tv["models"]["GBDT"].get("old_to_new_macro_f1"), lr.get("old_to_new_macro_f1"))
    with (STAGE4 / "ABLATION_RESULTS.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=["benchmark", "ablation", "variant", "metric", "value", "full_value", "delta_vs_full", "note"])
        w.writeheader(); w.writerows(ar)
    print("ABLATION_RESULTS rows", len(ar))


if __name__ == "__main__":
    main()
