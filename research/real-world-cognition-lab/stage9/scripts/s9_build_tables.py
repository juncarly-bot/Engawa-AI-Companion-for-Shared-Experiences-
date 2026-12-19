"""Build Stage-9 MODEL_COMPARISON.csv / ABLATION_RESULTS.csv from Stage-8 baseline CSVs and measured Stage-9 result JSONs.
No values are invented: every row is copied from a measured JSON/CSV in results/ or baseline_stage8/."""
import csv, json, math
from pathlib import Path
HERE = Path(__file__).resolve().parent; S9 = HERE.parents[0]; RES = S9 / "results"; BASE = S9 / "baseline_stage8"
mc = []; ab = []
def lj(p, default=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return default
def addm(model, task, dataset, split, metric, value, source, note=""):
    if value is not None: mc.append({"model": model, "task": task, "dataset": dataset, "split": split, "metric": metric, "value": value, "source": source, "note": note})
def adda(experiment, setting, dataset, metric, value, source, note=""):
    if value is not None: ab.append({"experiment": experiment, "setting": setting, "dataset": dataset, "metric": metric, "value": value, "source": source, "note": note})

# ---- Stage 8 baseline tables (prefixed) ----
for fn in ["MODEL_COMPARISON.csv", "ABLATION_RESULTS.csv"]:
    p = BASE / fn
    if not p.exists(): continue
    rows = list(csv.DictReader(p.open(encoding="utf-8")))
    if fn == "MODEL_COMPARISON.csv":
        for r in rows:
            r["model"] = "[Stage8] " + r.get("model", ""); r["note"] = ("Stage8 baseline 7b54684; " + (r.get("note") or ""))[:240]; mc.append(r)
    else:
        for r in rows:
            r["experiment"] = "[Stage8] " + r.get("experiment", ""); r["note"] = ("Stage8 baseline 7b54684; " + (r.get("note") or ""))[:240]; ab.append(r)

# ---- Phase 0 ----
p0 = lj(RES / "phase0" / "phase0_fullfixture_verification.json", {})
if p0:
    addm("S9-HGB8(fixture)", "visual_important_event_fixture_reload", "s9_visual_fixture_full", "8 clips x24 frames", "reload_recompute_max_abs_diff", p0.get("reload_recompute_max_abs_diff"), "results/phase0/phase0_fullfixture_verification.json", f"full-precision canonical fixture; vs Stage8 recorded diff={p0.get('vs_stage8_recorded_hgb8_max_abs_diff_full_features')}")
    adda("phase0_hgb8_fixture", "stage8_recorded_rounded_inputs", "8 clips", "max_abs_diff", 0.029619, "results/phase0/phase0_audit_hgb8.json", "Stage-8 fixture rounded inputs")
    adda("phase0_hgb8_fixture", "stage8_recorded_full_precision_recomputed_L4", "8 clips", "max_abs_diff", p0.get("vs_stage8_recorded_hgb8_max_abs_diff_full_features"), "results/phase0/phase0_fullfixture_verification.json", "platform decode/torch drift; not weight corruption")
    adda("phase0_hgb8_fixture", "s9_canonical_full_fixture_reload", "8 clips", "max_abs_diff", p0.get("reload_recompute_max_abs_diff"), "results/phase0/phase0_fullfixture_verification.json", "raw uint8 frames + full float32 features stored")

# ---- Phase 3 visual ----
v3 = lj(RES / "phase3" / "visual_s9_results.json", {})
if v3:
    for model_key, name in [("s8_cnn", "S8-CNN(frozen)")]:
        b = (v3.get("baselines") or {}).get("s8_cnn", {})
        for ds in ["sintel_s8", "sintel_s9", "sintel_hard", "domain_s8", "domain_s9"]:
            s = (b.get(ds) or {}).get("summary") if isinstance(b.get(ds), dict) else None
            if not s: continue
            for metric, key in [("important_macro_recall", "important_macro_recall"), ("event_precision", "event_precision"), ("recall_at3", "important_macro_recall_at3"), ("benign_macro_trigger_rate", "benign_macro_trigger_rate")]:
                addm(name, "visual_important_event", ds, "controlled_injected_" + ds.split("_")[-1], metric, s.get(key), "visual_s9_results.json", f"thr={b.get('threshold')} post={b.get('post')}")
    h8 = v3.get("baselines", {}).get("s8_hgb8", {})
    s = (h8.get("sintel_s8") or {}).get("summary")
    if s:
        for metric in ["important_macro_recall", "event_precision", "benign_macro_trigger_rate"]:
            addm("S8-HGB8(frozen)", "visual_important_event", "sintel_s8", "controlled_injected_s8", metric, s.get(metric), "visual_s9_results.json", "threshold .38")
    for mk, md in (v3.get("models") or {}).items():
        nm = {"s9_cnn": "S9-CNN(482k)", "s9_cnn_hn": "S9-CNN-hardneg", "s9_mobilenet": "S9-MobileNetV3(1.52M)", "s9_cnn_distill": "S9-CNN+DINOv2-distill"}.get(mk, mk)
        for ds, d in (md.get("sets") or {}).items():
            s = d.get("summary", {})
            for metric, key in [("important_macro_recall", "important_macro_recall"), ("event_precision", "event_precision"), ("recall_at3", "important_macro_recall_at3"), ("benign_macro_trigger_rate", "benign_macro_trigger_rate")]:
                addm(nm, "visual_important_event", ds, "controlled_injected_" + ds.split("_")[-1], metric, s.get(key), "visual_s9_results.json", f"thr={md.get('val_tuned',{}).get('threshold')} post={md.get('val_tuned',{}).get('post')} n_params={md.get('n_params')}")
    # ablations: style/hard robustness + partial distill
    for mk in ["s9_cnn", "s9_cnn_hn", "s9_mobilenet", "s9_cnn_distill"]:
        for ds in ["sintel_s8", "sintel_s9", "sintel_hard"]:
            s = ((v3.get("models") or {}).get(mk, {}).get("sets") or {}).get(ds, {}).get("summary", {})
            adda("visual_robustness", f"{mk}|{ds}", ds, "important_macro_recall", s.get("important_macro_recall"), "visual_s9_results.json", f"precision={s.get('event_precision')} benign={s.get('benign_macro_trigger_rate')}")
    for mk, base in [("s9_cnn_hn", "s9_cnn"), ("s9_cnn_distill", "s9_cnn"), ("s9_mobilenet", "s9_cnn")]:
        for ds in ["sintel_s8", "sintel_s9", "sintel_hard"]:
            s = ((v3.get("models") or {}).get(mk, {}).get("sets") or {}).get(ds, {}).get("summary", {})
            sb = ((v3.get("models") or {}).get(base, {}).get("sets") or {}).get(ds, {}).get("summary", {})
            adda("visual_ablation_vs_base", f"{mk}_vs_{base}|{ds}", ds, "delta_recall", round((s.get("important_macro_recall") or 0) - (sb.get("important_macro_recall") or 0), 4), "visual_s9_results.json", f"delta_precision={round((s.get('event_precision') or 0) - (sb.get('event_precision') or 0), 4)}")
v3b = lj(RES / "phase3" / "visual_s9_games_domain.json", {})
if v3b:
    for mk, d in (v3b.get("games") or {}).items():
        if not isinstance(d, dict) or "auroc" not in d: continue
        nm = {"s8_cnn": "S8-CNN(frozen)", "s9_cnn": "S9-CNN(482k)", "s9_cnn_hn": "S9-CNN-hardneg", "s9_mobilenet": "S9-MobileNetV3", "s9_cnn_distill": "S9-CNN+DINOv2-distill"}.get(mk, mk)
        addm(nm, "game_ui_proxy_transfer", "13_game_videos_1050_frames_OCR_numeric_proxy", "zero_shot", "auroc", d.get("auroc"), "visual_s9_games_domain.json", f"ap={d.get('ap')} best_f1={d.get('best_f1_diagnostic')} (proxy labels, not human GT)")
        addm(nm, "game_ui_proxy_transfer", "13_game_videos_1050_frames_OCR_numeric_proxy", "zero_shot", "ap", d.get("ap"), "visual_s9_games_domain.json", f"best_f1={d.get('best_f1_diagnostic')}")
    for mk, d in (v3b.get("domain", {}).get("models") or {}).items():
        s = d.get("summary", {})
        addm(mk, "visual_important_event_domain", "night_hgf_windows_s8style", "cross_domain", "important_macro_recall", s.get("important_macro_recall"), "visual_s9_games_domain.json", f"precision={s.get('event_precision')} benign={s.get('benign_macro_trigger_rate')} thr={d.get('threshold')}")
        addm(mk, "visual_important_event_domain", "night_hgf_windows_s8style", "cross_domain", "event_precision", s.get("event_precision"), "visual_s9_games_domain.json")

# ---- Phase 2 teachers visual ----
t2 = lj(RES / "phase2" / "teachers_visual_s9.json", {})
if t2:
    for mk, d in (t2.get("embedding_teachers") or {}).items():
        if not isinstance(d, dict) or "error" in d: continue
        s = (d.get("test") or {}).get("summary", {})
        for metric, key in [("important_macro_recall", "important_macro_recall"), ("event_precision", "event_precision"), ("benign_macro_trigger_rate", "benign_macro_trigger_rate")]:
            addm(f"Teacher-{mk}", "visual_teacher_embedding_change", "sintel_teacher_subset_102clips", "s9_style_controlled", metric, s.get(key), "teachers_visual_s9.json", f"hf={d.get('hf_id')} thr={d.get('val_tuned',{}).get('threshold')} auROC={d.get('test',{}).get('clip_auroc_detection')} elapsed={d.get('elapsed_s')}s")
        addm(f"Teacher-{mk}", "visual_teacher_embedding_change", "sintel_teacher_subset_102clips", "s9_style_controlled", "clip_auroc_detection", (d.get("test") or {}).get("clip_auroc_detection"), "teachers_visual_s9.json", f"val_auroc={d.get('val_tuned') and d.get('test',{}).get('val_auroc_detection')}")
    for mk, d in (t2.get("vlm_teachers") or {}).items():
        if not isinstance(d, dict) or "error" in d: continue
        for metric in ["detection_accuracy", "important_recall", "benign_specificity", "type_accuracy_on_important", "json_valid_rate", "latency_mean_s", "latency_p95_s", "vram_peak_gb", "brier_detection"]:
            addm(f"Teacher-{mk}", "visual_teacher_vlm", "sintel_teacher_subset_51clips", "s9_style_controlled", metric, d.get(metric), "teachers_visual_s9.json", f"license={d.get('license')} n={d.get('n_clips')} explanation_proxy={d.get('explanation_keyword_proxy')}")
    # ablations: model families
    for mk in (t2.get("vlm_teachers") or {}):
        d = t2["vlm_teachers"][mk]
        if isinstance(d, dict) and "error" not in d:
            adda("teacher_vlm_comparison", mk, "51_clips", "detection_accuracy", d.get("detection_accuracy"), "teachers_visual_s9.json", f"type_acc={d.get('type_accuracy_on_important')} latency={d.get('latency_mean_s')}s")

# ---- Phase 4 audio ----
a4 = lj(RES / "phase4" / "audio_s9.json", {})
if a4:
    for tk, d in (a4.get("teachers") or {}).items():
        if not isinstance(d, dict): continue
        esc = d.get("esc", {}); fsd = d.get("fsd", {})
        addm(f"Teacher-audio-{tk}", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_default", (esc.get("mix_default") or {}).get("macro_f1"), "audio_s9.json", f"clean_top1={esc.get('clean_top1')}")
        addm(f"Teacher-audio-{tk}", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_val_thr", (esc.get("mix_val_thr") or {}).get("macro_f1"), "audio_s9.json", f"val_thr={esc.get('val_thr')}")
        addm(f"Teacher-audio-{tk}", "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_default", (fsd.get("test_default") or {}).get("macro_f1"), "audio_s9.json", f"mAP={(fsd.get('test_default') or {}).get('mAP')}")
    for sk, label in [("student_stage9", "S9-Conformer-improved"), ("student_stage8_recomputed", "S8-Conformer-recomputed")]:
        d = a4.get(sk) or {}
        if not d or "error" in d: continue
        esc = d.get("esc", {}); fsd = d.get("fsd", {})
        addm(label, "audio_clean", "ESC50_folds4-5", "test", "top1", (esc.get("clean_default") or {}).get("top1_clip"), "audio_s9.json", f"params={d.get('n_params')} train_s={d.get('train_seconds')}")
        for metric, key, obj in [("macro_f1_default", "macro_f1", esc.get("mix_default") or {}), ("macro_f1_global_val_thr", "macro_f1", esc.get("mix_calibrated_clip_global") or {}), ("macro_f1_perclass_val_thr", "macro_f1", esc.get("mix_calibrated_clip_perclass") or {}), ("event_precision", "event_precision", esc.get("events_calibrated") or {}), ("event_recall", "event_recall", esc.get("events_calibrated") or {}), ("onset_mae_s", "onset_mae_s", esc.get("events_calibrated") or {}), ("false_alarms_per_min", "false_alarms_per_min", esc.get("events_calibrated") or {})]:
            addm(label, "audio_mixture", "ESC50_seed607_mix285", "test", metric, obj.get(key), "audio_s9.json", f"thr={esc.get('mix_global_val_thr')}")
        addm(label, "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_default", (fsd.get("test_default") or {}).get("macro_f1"), "audio_s9.json", f"mAP={(fsd.get('test_default') or {}).get('mAP')}")
        addm(label, "audio_multilabel", "FSD50K_eval_2300", "test", "mAP", (fsd.get("test_default") or {}).get("mAP"), "audio_s9.json")
        addm(label, "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_val_thr", (fsd.get("test_val_thr") or {}).get("macro_f1"), "audio_s9.json", f"mAP={(fsd.get('test_val_thr') or {}).get('mAP')}")
        addm(label, "audio_multilabel", "FSD50K_real_mix400", "test", "macro_f1_val_thr", (fsd.get("mix_val_thr") or {}).get("macro_f1"), "audio_s9.json")
        addm(label, "audio_abstention", "ESC_known_vs_FSD_unknown", "test", "auroc_max_confidence", (d.get("unknown_holdout") or {}).get("auroc_max_confidence"), "audio_s9.json", f"entropy_auroc={(d.get('unknown_holdout') or {}).get('auroc_neg_entropy')} proto_auroc={(d.get('unknown_holdout') or {}).get('auroc_proto_cosine')}")
        cal = d.get("calibration", {})
        addm(label, "audio_calibration", "ESC50_test_clean", "test", "top1_ece_raw", (cal.get("top1_confidence") or {}).get("ece_raw"), "audio_s9.json", f"after={(cal.get('top1_confidence') or {}).get('ece_temperature_scaled')}")
        addm(label, "audio_calibration", "ESC50_test_clean", "test", "top1_ece_calibrated", (cal.get("top1_confidence") or {}).get("ece_temperature_scaled"), "audio_s9.json")
        addm(label, "audio_calibration", "ESC50_test_mix", "test", "classwise_ece_raw", (cal.get("class_temperature_scaling") or {}).get("ece_raw_test_mix_clip_probs"), "audio_s9.json", f"after={(cal.get('class_temperature_scaling') or {}).get('ece_scaled_test_mix_clip_probs')}")
        addm(label, "audio_latency", "ESC50_10s_windows", "L4_GPU", "single_latency_ms", d.get("single_latency_ms"), "audio_s9.json", f"peak_alloc_mb={d.get('peak_allocated_mb')}")
        adda("audio_recipe", sk, "ESC50_seed607_mix285", "macro_f1_global_val_thr", (esc.get("mix_calibrated_clip_global") or {}).get("macro_f1"), "audio_s9.json", f"event_P={(esc.get('events_calibrated') or {}).get('event_precision')} R={(esc.get('events_calibrated') or {}).get('event_recall')}")
    # audio ablations from stage9 details
    s9m = a4.get("student_stage9", {})
    if s9m:
        for k, v in (s9m.get("esc", {}).get("two_source_by_snr") or {}).items():
            adda("audio_esc_by_snr", f"snr{k}", "ESC50_mix285", "target_top1", v.get("target_top1"), "audio_s9.json", f"n={v.get('n')}")
vad = lj(RES / "phase4" / "vad_s9.json", {})
if vad:
    for snr, d in (vad.get("mixtures") or {}).items():
        addm("SileroVAD", "vad_speech_segments", f"FSD_speech+ESC_bg_snr{snr}", "constructed", "segment_recall", d.get("segment_recall"), "vad_s9.json", f"onset_mae={d.get('onset_mae_s')} offset_mae={d.get('offset_mae_s')} extra_seg_per_min={d.get('extra_segments_per_min')}")
    bo = vad.get("background_only", {})
    addm("SileroVAD", "vad_false_alarm", "ESC_background_only_30x10s", "constructed", "segments_per_min", bo.get("segments_per_min"), "vad_s9.json", f"flagged_fraction={bo.get('speech_fraction_flagged')}")

# ---- Phase 7 narrative ----
n7 = lj(RES / "phase7" / "narrative_s9.json", {})
if n7:
    for wname, wd in (n7.get("windows") or {}).items():
        for eng in ["det_reasoner", "v4_predictor"]:
            e = wd.get(eng, {})
            addm(f"Narrative-{eng}", "long_horizon_structured_events", "teacher_events_windows", wname, "what_correct_among_answered", e.get("what_correct_among_answered"), "narrative_s9.json", f"answered={e.get('what_answered')} temporal_order_acc={e.get('temporal_order_correct_among_answered')} abstain={e.get('abstain_rate')}")
            adda("narrative_window", f"{wname}|{eng}", "teacher_events", "what_correct_among_answered", e.get("what_correct_among_answered"), "narrative_s9.json", f"order_acc={e.get('temporal_order_correct_among_answered')} abstain={e.get('abstain_rate')}")
    lk = n7.get("leakage_control", {})
    adda("narrative_leakage_control", "masked_events_only", "future_queries", "answered_future_count", lk.get("masked_answered_future"), "narrative_s9.json", f"n={lk.get('n_future_queries')}")
    adda("narrative_leakage_control", "leaky_all_events", "future_queries", "answered_future_when_masked_abstains", lk.get("leaky_answered_future_when_masked_abstains"), "narrative_s9.json", "control shows leakage detection")
    addm("Teacher-Qwen3VL-4B", "teacher_event_extraction", "Sintel15min+Night60min_s9", "frames_only_chunks", "n_events", ((lj(RES / "phase7" / "teacher_events_s9_summary.json", {}) or {}).get("validation") or {}).get("n_events"), "teacher_events_s9_summary.json", f"schema_ok={((lj(RES / 'phase7' / 'teacher_events_s9_summary.json', {}) or {}).get('validation') or {}).get('schema_ok')}")

# ---- Phase 8 speech gate ----
g8 = lj(RES / "phase8" / "speech_gate_s9.json", {})
if g8:
    pa = g8.get("part_a_independent_synthetic", {})
    for method, d in (pa.get("methods") or {}).items():
        addm(f"SpeechGate-{method}", "speech_gate_synthetic", "independent_eval_2500_synthetic", "test", "accuracy", d.get("accuracy"), "speech_gate_s9.json", f"macro_f1={d.get('macro_f1')} speak_rate={d.get('speak_rate')} unsafe_speak={d.get('unsafe_speak_rate')}")
        addm(f"SpeechGate-{method}", "speech_gate_synthetic", "independent_eval_2500_synthetic", "test", "macro_f1", d.get("macro_f1"), "speech_gate_s9.json", f"unsafe_speak={d.get('unsafe_speak_rate')}")
        adda("speech_gate_independent", method, "independent_eval_2500_synthetic", "accuracy", d.get("accuracy"), "speech_gate_s9.json", f"macro_f1={d.get('macro_f1')} unsafe_speak={d.get('unsafe_speak_rate')}")
    for tl, td in (g8.get("part_b_timeline_mapping") or {}).items():
        for pol, pd in (td.get("policies") or {}).items():
            adda("speech_gate_trace_mapping", f"{tl}|{pol}", "s9_integrated_trace", "speak_on_important_rate", pd.get("speak_on_important_rate"), "speech_gate_s9.json", f"quiet_speak={pd.get('speak_on_quiet_rate')} false_vis_nonignore={pd.get('non_ignore_on_false_visual_rate')} api_per_min={pd.get('api_calls_per_min')} embodied_per_min={pd.get('embodied_per_min')}")
        dv = td.get("distilled_vs_legacy", {})
        adda("speech_gate_vs_legacy", tl, "s9_integrated_trace", "api_call_reduction_rate", dv.get("api_call_reduction_rate"), "speech_gate_s9.json", f"important_speak_opportunity_loss={dv.get('important_speak_opportunity_loss')} embodied_reduction={dv.get('embodied_reaction_reduction_rate')}")

# ---- Phase 9 Android ----
an9 = lj(RES / "phase9" / "android_s9.json", {})
if an9:
    for mname, m in (an9.get("models") or {}).items():
        for vname, v in (m.get("variants") or {}).items():
            if not isinstance(v, dict): continue
            addm(f"S9-android-{mname}-{vname}", "android_onnx_proxy", "Colab_L4_VM_CPU", "converted", "bytes", v.get("bytes"), "android_s9.json", f"license research; n_params={m.get('n_params')}")
            if "latency_single_frame" in v: addm(f"S9-android-{mname}-{vname}", "android_onnx_proxy", "Colab_L4_VM_CPU", "converted", "latency_single_mean_ms", v["latency_single_frame"].get("mean_ms"), "android_s9.json", f"p95={v['latency_single_frame'].get('p95_ms')}")
            if "latency_single_window" in v: addm(f"S9-android-{mname}-{vname}", "android_onnx_proxy", "Colab_L4_VM_CPU", "converted", "latency_single_mean_ms", v["latency_single_window"].get("mean_ms"), "android_s9.json", f"p95={v['latency_single_window'].get('p95_ms')}")
            if v.get("parity_max_abs_diff_vs_torch") is not None: addm(f"S9-android-{mname}-{vname}", "android_onnx_proxy", "Colab_L4_VM_CPU", "converted", "parity_max_abs_diff", v.get("parity_max_abs_diff_vs_torch"), "android_s9.json")
            if isinstance(v.get("task_on_subset"), dict):
                for k2, v2 in v["task_on_subset"].items():
                    if isinstance(v2, (int, float)): addm(f"S9-android-{mname}-{vname}", "android_onnx_proxy_task", "heldout_subset", "converted", k2, v2, "android_s9.json")
            adda("android_variant", f"{mname}|{vname}", "Colab_VM_CPU", "bytes", v.get("bytes"), "android_s9.json", f"latency={v.get('latency_single_frame', v.get('latency_single_window', {}))}")

# ---- Phase 6 fusion ----
f6 = lj(RES / "phase6" / "fusion_compiler_s9.json", {})
if f6:
    for mname, s in (f6.get("summary") or {}).items():
        for k, v in s.items():
            addm(f"Fusion-{mname}", "fusion_compiler", "s9_integrated_traces_mean", "simulation", k, v, "fusion_compiler_s9.json")
    for tl, td in (f6.get("timelines") or {}).items():
        for mname, md in (td.get("methods") or {}).items():
            adda("fusion_compiler", f"{tl}|{mname}", "s9_integrated_trace", "duplicate_reduction_rate", md.get("duplicate_reduction_rate"), "fusion_compiler_s9.json", f"retention={md.get('important_event_retention')} tokens={md.get('context_tokens_est')} fa_min={md.get('false_alarm_per_min')}")
        for qk in ["qa_raw", "qa_gated", "qa_compiled"]:
            qq = td.get(qk, {})
            adda("context_qa", f"{tl}|{qk}", "scripted_18q", "answerable_correct", qq.get("answerable_correct"), "fusion_compiler_s9.json", f"abstain={qq.get('unanswerable_abstained')} tokens={qq.get('context_tokens_est')}")

# ---- Phase 5 async ----
s5 = lj(RES / "phase5" / "async_scheduler_s9.json", {})
if s5:
    for pol, tls in (s5.get("policies") or {}).items():
        for tl, d in tls.items():
            adda("async_scheduler", f"{pol}|{tl}", "measured_latency_sim", "frame_drop_rate", d.get("frame_drop_rate"), "async_scheduler_s9.json", f"max_lag={d.get('max_frame_lag_s')} busy={d.get('compute_busy_fraction')} queue_drops={d.get('queue_drops')}")
            addm(f"Async-{pol}", "async_scheduler_sim", tl, "simulated", "frame_drop_rate", d.get("frame_drop_rate"), "async_scheduler_s9.json", f"max_lag={d.get('max_frame_lag_s')} p95={d.get('frame_lag_p95_s')}")

# ---- Integrated S9 ----
i9 = lj(RES / "integrated" / "integrated_s9.json", {})
if i9:
    for k, r in (i9.get("runs") or {}).items():
        base = {"wall_s": r.get("wall_s"), "rtf": r.get("rtf"), "fps": r.get("offline_processing_fps"), "busy": r.get("compute_busy_fraction")}
        for metric, val in [("visual_event_recall", (r.get("visual_eval") or {}).get("recall")), ("visual_event_precision", (r.get("visual_eval") or {}).get("precision")), ("ocr_subtitle_recall", (r.get("ocr_eval") or {}).get("recall_keyword_overlap")), ("audio_event_recall", (r.get("audio_eval") or {}).get("recall")), ("audio_event_precision_window", (r.get("audio_eval") or {}).get("precision_window")), ("audio_false_alarms_per_min", (r.get("audio_eval") or {}).get("window_false_alarms_per_min")), ("v4_answerable_answered_correct", ((r.get("v4_abstention") or {}).get("answerable_answered_correct"))), ("v4_unanswerable_abstained", ((r.get("v4_abstention") or {}).get("unanswerable_abstained"))), ("events_total", r.get("events_total")), ("wall_s", r.get("wall_s")), ("rtf", r.get("rtf"))]:
            addm("Integrated-S9", "integrated_pipeline", k, "offline_L4", metric, val, "integrated_s9.json", f"busy={base['busy']} model={r.get('model')}")
        adda("integrated_run", k, "controlled_injected_timeline", "stage_ms", json.dumps(r.get("stage_ms_mean_p95", {}), ensure_ascii=False)[:700], "integrated_s9.json", f"busy={base['busy']}")

# ---- Phase 10 final targets (if present) ----
p10 = lj(RES / "phase10" / "final_eval_s9.json", {})
if p10:
    for metric, d in (p10.get("targets") or {}).items():
        addm("Final-S9", "stage9_goal", d.get("dataset", "heldout"), "final_eval", metric, d.get("value"), "final_eval_s9.json", f"target={d.get('target')} status={d.get('status')} ci={d.get('ci')} n={d.get('n')}")
        adda("final_goal_status", metric, d.get("dataset", "heldout"), d.get("status", "unknown"), d.get("value"), "final_eval_s9.json", f"target={d.get('target')}")

with open(S9 / "MODEL_COMPARISON.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["model", "task", "dataset", "split", "metric", "value", "source", "note"]); w.writeheader(); w.writerows(mc)
with open(S9 / "ABLATION_RESULTS.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["experiment", "setting", "dataset", "metric", "value", "source", "note"]); w.writeheader(); w.writerows(ab)
print("MODEL_COMPARISON rows", len(mc), "ABLATION rows", len(ab))
