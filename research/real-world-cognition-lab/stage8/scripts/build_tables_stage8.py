#!/usr/bin/env python3
"""Build Stage8 MODEL_COMPARISON.csv and ABLATION_RESULTS.csv from result JSON files (all values copied from measured JSONs; no fabrication)."""
import csv, json
from pathlib import Path
S8 = Path(__file__).resolve().parents[1]; RES = S8 / "results"
def load(rel, default=None):
    try: return json.loads((RES / rel).read_text(encoding="utf-8"))
    except Exception: return default
mc = []; ab = []
def addm(model, task, dataset, split, metric, value, source, note=""):
    if value is not None: mc.append({"model": model, "task": task, "dataset": dataset, "split": split, "metric": metric, "value": value, "source": source, "note": note})
def adda(experiment, setting, dataset, metric, value, source, note=""):
    if value is not None: ab.append({"experiment": experiment, "setting": setting, "dataset": dataset, "metric": metric, "value": value, "source": source, "note": note})
# Stage7 baselines (from Phase0 audit)
p0 = load("phase0_audit_stage8.json", {}) or {}
sb = p0.get("stage7_baseline", {})
if sb:
    fr = sb.get("frame", {}); tr = sb.get("tracking", {}); au = sb.get("audio", {}); asr = sb.get("asr", {}); rj = sb.get("rejection_v4", {})
    addm("S7-HGB7", "visual_important_event", "controlled_events_s7protocol", "new5_films", "macro_recall", fr.get("hgb7_important_macro_recall"), "stage7 frame_s7.json (Phase0 audit)")
    addm("S7-HGB7", "visual_scene_change", "NEW5_films_ffmpeg_proxy", "new5_films", "mean_f1", fr.get("hgb7_mean_new_f1"), "stage7 frame_s7.json")
    addm("S7-HGB6", "visual_scene_change", "NEW5_films_ffmpeg_proxy", "new5_films", "mean_f1", fr.get("hgb6_mean_new_f1"), "stage7 frame_s7.json")
    addm("S7-ByteTrack+ReID", "tracking", "MOT17-11-FRCNN", "test11", "idf1", tr.get("test11_idf1"), "stage7 tracking_s7.json")
    addm("S7-ByteTrack+ReID", "tracking", "MOT17-11-FRCNN", "test11", "reentry_same_id_rate", tr.get("test11_reentry"), "stage7 tracking_s7.json")
    addm("S7-ByteTrack+ReID", "tracking", "MOT17-11-FRCNN", "test11", "id_switches", tr.get("test11_idsw"), "stage7 tracking_s7.json")
    addm("S7-AST+CLAP ensemble", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_calibrated", au.get("ensemble_mix_macro_f1_val_thr"), "stage7 audio_s7.json")
    addm("S7-Conformer-lite", "audio_event", "ESC50_seed607_mix285", "test", "event_precision", au.get("conformer_event_precision"), "stage7 audio_s7.json")
    addm("S7-Conformer-lite", "audio_event", "ESC50_seed607_mix285", "test", "event_recall", au.get("conformer_event_recall"), "stage7 audio_s7.json")
    addm("S7-Conformer-lite", "audio_event", "ESC50_seed607_mix285", "test", "onset_mae_s", au.get("conformer_onset_mae_s"), "stage7 audio_s7.json")
    addm("S7-SenseVoiceSmall", "asr", "FLEURS_test_16_ja", "snr0", "cer", asr.get("sensevoice_ja", {}).get("snr0"), "stage7 asr_s7.json")
    addm("S7-Rejection-v4", "abstention", "constructed_v4_test_195", "test", "reject_micro", rj.get("test_reject_micro"), "stage7 rejection_v4_eval.json")
    addm("S7-Rejection-v4", "abstention", "constructed_v4_test_195", "test", "reject_macro", rj.get("test_reject_macro"), "stage7 rejection_v4_eval.json")
# Visual Stage8
v = load("visual/visual_results.json", {}) or {}
for m, r in v.get("models", {}).items():
    if "error" in r: continue
    thr = r.get("threshold_selected_on_ed", {}).get("thr")
    s = r.get("new_clips_extended", {}).get("summary", {}); nf = r.get("new_films", {}); s7 = r.get("new_clips_s7protocol", {}).get("summary", {}); ex = r.get("extra_domain_clips", {}).get("summary", {})
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_new5", "new5_films_tuned_on_ed", "macro_recall", s.get("important_macro_recall"), "visual_results.json", f"thr={thr}")
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_new5", "new5_films_tuned_on_ed", "event_precision", s.get("event_precision"), "visual_results.json", f"thr={thr}")
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_new5", "new5_films_tuned_on_ed", "recall_at3", s.get("important_macro_recall_at3"), "visual_results.json")
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_new5", "new5_films_tuned_on_ed", "benign_trigger_rate", s.get("benign_macro_trigger_rate"), "visual_results.json")
    addm(f"S8-{m}", "visual_important_event", "controlled_s7protocol_new5", "new5_films_tuned_on_ed", "macro_recall", s7.get("important_macro_recall"), "visual_results.json")
    addm(f"S8-{m}", "visual_scene_change", "NEW5_films_ffmpeg_proxy", "new5_films", "mean_f1", nf.get("mean_f1"), "visual_results.json")
    addm(f"S8-{m}", "visual_scene_change", "NEW5_films_ffmpeg_proxy", "new5_films", "fp_episodes_per_min", nf.get("pooled_fp_episodes_per_min"), "visual_results.json")
    addm(f"S8-{m}", "visual_scene_change", "NEW5_films_ffmpeg_proxy", "new5_films", "selection_rate", nf.get("mean_selection_rate"), "visual_results.json")
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_extra3(DOMAIN)", "sita/night/hgf", "macro_recall", ex.get("important_macro_recall"), "visual_results.json")
    addm(f"S8-{m}", "visual_important_event", "controlled_extended_extra3(DOMAIN)", "sita/night/hgf", "event_precision", ex.get("event_precision"), "visual_results.json")
    for row in r.get("threshold_sweep_new", []):
        adda("visual_threshold_sweep", f"{m}@thr{row['thr']}", "NEW5_extended_clips", "macro_recall", row.get("new_clip_macro_recall"), "visual_results.json", f"prec={row.get('new_clip_precision')} f1={row.get('new_film_f1')} fa_ep={row.get('new_film_fa_ep_per_min')} sel={row.get('new_film_selection_rate')}")
# Active perception
ap = load("active/active_perception_s8.json", {}) or {}
for p, r in ap.get("new_clips", {}).items():
    fm = ap.get("new_films", {}).get(p, {})
    addm(f"Active-{p}", "active_perception_clip", "controlled_extended_new5", "new5", "macro_recall", r.get("macro_recall"), "active_perception_s8.json", f"obs/clip={r.get('mean_observations_per_clip')}")
    addm(f"Active-{p}", "active_perception_clip", "controlled_extended_new5", "new5", "miss_rate", r.get("miss_rate"), "active_perception_s8.json")
    addm(f"Active-{p}", "active_perception_clip", "controlled_extended_new5", "new5", "event_precision", r.get("event_precision"), "active_perception_s8.json")
    addm(f"Active-{p}", "active_perception_clip", "controlled_extended_new5", "new5", "mean_observations_per_clip", r.get("mean_observations_per_clip"), "active_perception_s8.json")
    addm(f"Active-{p}", "active_perception_film", "NEW5_films_ffmpeg_proxy", "new5", "proxy_cut_recall", fm.get("mean_proxy_cut_recall"), "active_perception_s8.json")
    addm(f"Active-{p}", "active_perception_film", "NEW5_films_ffmpeg_proxy", "new5", "fp_episodes_per_min", fm.get("pooled_fp_episodes_per_min"), "active_perception_s8.json")
    addm(f"Active-{p}", "active_perception_film", "NEW5_films_ffmpeg_proxy", "new5", "selection_rate", fm.get("mean_selection_rate"), "active_perception_s8.json")
    adda("active_perception", p, "NEW5_clips+films", "est_api_reduction_vs_2fps", fm.get("mean_est_api_reduction_vs_2fps"), "active_perception_s8.json", f"recall={r.get('macro_recall')} obs={r.get('mean_observations_per_clip')}")
# Tracking
tr = load("tracking/tracking_s8.json", {}) or {}
for name, r in tr.get("detectors", {}).items():
    t = r.get("test", {}).get("MOT17-11-FRCNN", {})
    addm(f"Det-{name}", "detection", "MOT17-11-FRCNN", "test11", "f1", t.get("f1"), "tracking_s8.json", f"thr={r.get('chosen_threshold_devF1')}")
    addm(f"Det-{name}", "detection", "MOT17-11-FRCNN", "test11", "ap50", t.get("ap50"), "tracking_s8.json")
for cfg in tr.get("configs", []):
    t = cfg.get("test11")
    addm(f"Tracker-{cfg['name']}", "tracking", "MOT17-11-FRCNN", "test11" if t else "dev_only", "idf1", (t or {}).get("idf1", cfg.get("dev_mean_idf1")), "tracking_s8.json", f"det={cfg.get('detector')} emb={cfg.get('embedding')}")
    addm(f"Tracker-{cfg['name']}", "tracking", "MOT17-11-FRCNN", "test11" if t else "dev_only", "reentry_same_id_rate", (t or {}).get("reentry_same_id_rate", cfg.get("dev_mean_reentry")), "tracking_s8.json")
    if t: addm(f"Tracker-{cfg['name']}", "tracking", "MOT17-11-FRCNN", "test11", "id_switches", t.get("id_switches"), "tracking_s8.json")
    addm(f"Tracker-{cfg['name']}", "tracking_dev", "MOT17_dev_10_13", "dev", "mean_idf1", cfg.get("dev_mean_idf1"), "tracking_s8.json")
reid = load("reid/reid_s8_metrics.json", {}) or {}
for seq, r in reid.get("heldout_gt", {}).items():
    addm("S8-ReID-clean", "reid", seq, "heldout_unseen", "rank1", r.get("rank1"), "reid_s8_metrics.json")
    addm("S8-ReID-clean", "reid", seq, "heldout_unseen", "mAP", r.get("mAP"), "reid_s8_metrics.json")
# Games
gm = load("games/games_s8.json", {}) or {}
if gm.get("aggregate"):
    a = gm["aggregate"]
    addm("S8-HGB8 zero-shot", "game_ui_proxy", "13 games 11 titles OCR-proxy", "zero-shot_films_model", "auroc", a["hgb8"].get("auroc"), "games_s8.json")
    addm("S8-HGB8 zero-shot", "game_ui_proxy", "13 games 11 titles OCR-proxy", "zero-shot_films_model", "f1_at_universal_thr", a["hgb8"].get("f1_at_universal_thr", {}).get("f1"), "games_s8.json")
    addm("FrameDiff", "game_ui_proxy", "13 games 11 titles OCR-proxy", "baseline", "auroc", a["frame_diff_baseline"].get("auroc"), "games_s8.json")
# Audio
au = load("audio/audio_s8.json", {}) or {}
am = au.get("models", {})
for name, r in am.items():
    if not isinstance(r, dict) or "error" in r: continue
    if name == "esc_teacher_ensemble":
        addm("S8-ESC-AST+CLAP-ens", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_val_thr", r.get("mix_at_val_thr", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-ESC-AST+CLAP-ens", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_default", r.get("mix_default", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-ESC-AST+CLAP-ens", "audio_clean", "ESC50_folds4-5", "test", "top1", r.get("clean_default", {}).get("top1_clip"), "audio_s8.json")
    if name == "fsd_teacher_ensemble":
        addm("S8-FSD-AST+CLAP-ens", "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_val_thr", r.get("test_val_thr", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-FSD-AST+CLAP-ens", "audio_multilabel", "FSD50K_eval_2300", "test", "mAP", r.get("test_default", {}).get("mAP"), "audio_s8.json")
        addm("S8-FSD-AST+CLAP-ens", "audio_mixture", "FSD50K_eval_real_mix400", "test", "macro_f1_default", r.get("test_mix_default", {}).get("macro_f1"), "audio_s8.json")
    if name == "student_mtl_conformer":
        esc = r.get("esc", {}); fsd = r.get("fsd", {})
        addm("S8-Conformer-MTL-student", "audio_mixture", "ESC50_seed607_mix285", "test", "macro_f1_global_val_thr", esc.get("mix_global_val_thr") and esc.get("mix_calibrated_clip_global", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_mixture", "ESC50_seed607_mix285", "test", "event_precision", esc.get("events_calibrated", {}).get("event_precision"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_mixture", "ESC50_seed607_mix285", "test", "event_recall", esc.get("events_calibrated", {}).get("event_recall"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_mixture", "ESC50_seed607_mix285", "test", "onset_mae_s", esc.get("events_calibrated", {}).get("onset_mae_s"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_clean", "ESC50_folds4-5", "test", "top1", esc.get("clean_default", {}).get("top1_clip"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_default", fsd.get("test_default", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_multilabel", "FSD50K_eval_2300", "test", "mAP", fsd.get("test_default", {}).get("mAP"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_multilabel", "FSD50K_eval_2300", "test", "macro_f1_val_thr", fsd.get("test_val_thr", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "audio_mixture", "FSD50K_eval_real_mix400", "test", "macro_f1_default", fsd.get("mix_default", {}).get("macro_f1"), "audio_s8.json")
        addm("S8-Conformer-MTL-student", "unknown_holdout", "ESC_known_vs_FSD_unknown", "test", "auroc_max_conf", r.get("unknown_holdout", {}).get("auroc_max_confidence"), "audio_s8.json")
        adda("audio_calibration", "top1_confidence", "ESC50_test_clean", "ece_raw", r.get("calibration", {}).get("top1_confidence", {}).get("ece_raw"), "audio_s8.json", f"after={r.get('calibration', {}).get('top1_confidence', {}).get('ece_temperature_scaled')}")
# ASR
asr = load("asr/asr_s8.json", {}) or {}
for m, langs in asr.get("methods", {}).items():
    for lang, conds in langs.items():
        for cond, r in conds.items():
            if lang == "film_en_tos":
                addm(f"S8-{m}", "asr_film", "TOS_official_SRT_40seg", "film", r.get("metric", "wer"), r.get("wer", r.get("cer")), "asr_s8.json", f"lat={r.get('latency_mean_s')}")
            elif cond in ("clean", "snr0", "realnoise0"):
                addm(f"S8-{m}", "asr", f"FLEURS_new64_{lang}", cond, r.get("cer", r.get("wer")), r.get("cer", r.get("wer")), "asr_s8.json")
if asr.get("ambient_preservation"):
    a = asr["ambient_preservation"]
    addm("S8-audio-student-path", "ambient_preservation", "speech+FSD_event_mix80", "orig_vs_spectral_sub", "top1_orig", a.get("original_top1_mean"), "asr_s8.json")
    addm("S8-audio-student-path", "ambient_preservation", "speech+FSD_event_mix80", "orig_vs_spectral_sub", "top1_spectral_sub", a.get("spectral_sub_top1_mean"), "asr_s8.json")
# Fusion sim
fs = load("fusion/fusion_sim_s8.json", {}) or {}
for sc, d in fs.get("scenarios", {}).items():
    for name, r in d.items():
        addm(f"Fusion-{name}", "fusion_sim", f"scenario:{sc}", "new_clips_sim", "f1", r.get("f1"), "fusion_sim_s8.json", f"P={r.get('precision')} R={r.get('recall')}")
# Long-video
lv = load("longvideo/longvideo_summary.json", {}) or {}
for key, dims in lv.get("summary", {}).items():
    a = dims.get("all", {}).get("all")
    if a: addm("Qwen3-VL-4B-Instruct", f"longvideo_qa:{key.split('|')[0]}", key.split("|")[1], "eval", "accuracy", a["accuracy"], "longvideo_summary.json", f"n={a['n']} invalid={a['invalid']} CI=[{a['wilson_low']},{a['wilson_high']}]")
narr = load("teacher/narrative_s8.json", {}) or {}
for k, r in narr.get("mc_overall", {}).items():
    addm("Qwen3-VL-4B-Instruct", "narrative_mc(AI-authored)", k, "exploratory", "accuracy", r.get("accuracy"), "narrative_s8.json", f"n={r.get('n')} contamination control included")
for k, r in narr.get("free_keyword", {}).items():
    addm("Qwen3-VL-4B-Instruct", "narrative_free", k, "exploratory", "keyword_ok_rate", r.get("rate"), "narrative_s8.json", f"n={r.get('n')}")
te = load("teacher/teacher_events_s8.json", {}) or {}
if te:
    addm("Qwen3-VL-4B-Instruct", "teacher_event_extraction", "6 videos chunks", "teacher_output", "common_event_v1_valid_rate", te.get("validation", {}).get("common_event_v1_valid_rate"), "teacher_events_s8.json", f"n_events={te.get('validation', {}).get('n_events')}")
# Android
an = load("android/android_s8.json", {}) or {}
for mname, r in an.get("models", {}).items():
    for vname, vr in r.get("variants", {}).items():
        if not isinstance(vr, dict): continue
        task = vr.get("task", {})
        if mname.startswith("vis_"):
            if "macro_recall" in task: addm(f"S8-{mname}-{vname}", "android_conversion_visual", "NEW_clips_heldout", "converted", "macro_recall", task.get("macro_recall"), "android_s8.json", f"bytes={vr.get('bytes')} prec={task.get('event_precision')} TFLiteBytes={vr.get('bytes')}")
            if vname == "tflite":
                for tv, tr_ in vr.items():
                    if isinstance(tr_, dict) and "task" in tr_: addm(f"S8-{mname}-tflite-{tv}", "android_conversion_visual_tflite", "NEW_clips_heldout", "converted", "macro_recall", tr_["task"].get("macro_recall"), "android_s8.json", f"bytes={tr_.get('bytes')} prec={tr_['task'].get('event_precision')}")
        elif mname == "audio_student":
            if "esc_macro_f1_global_thr" in task: addm(f"S8-audio_student-{vname}", "android_conversion_audio", "ESC90mix+FSD160_heldout_mels", "converted", "esc_macro_f1", task.get("esc_macro_f1_global_thr"), "android_s8.json", f"bytes={vr.get('bytes')} fsd_f1={task.get('fsd_macro_f1_global_thr')} esc_event_f1={task.get('esc_event_f1')}")
if an.get("bundles"):
    for tn, b in an["bundles"].items():
        adda("android_bundle", tn, "files", "total_bytes", b.get("total_bytes"), "android_s8.json", f"meets_target={b.get('meets_target')} n_files={b.get('n_files')}")
# Integrated
ig = load("integrated/integrated_s8.json", {}) or {}
for k, r in ig.get("runs", {}).items():
    addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "visual_event_recall", r.get("visual_eval", {}).get("recall"), "integrated_s8.json", f"RTF={r.get('rtf')} wall={r.get('wall_s')}s")
    addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "visual_event_precision", r.get("visual_eval", {}).get("precision"), "integrated_s8.json")
    addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "ocr_subtitle_recall", r.get("ocr_eval", {}).get("recall_keyword_overlap"), "integrated_s8.json")
    addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "audio_event_recall", r.get("audio_eval", {}).get("recall"), "integrated_s8.json")
    addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "audio_event_precision_window", r.get("audio_eval", {}).get("precision_window"), "integrated_s8.json")
    if r.get("v4_abstention"):
        addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "v4_answerable_answered_correct", r["v4_abstention"].get("answerable_answered_correct"), "integrated_s8.json")
        addm(f"Integrated-{r.get('mode')}", "integrated_pipeline", k, r.get("mode"), "v4_unanswerable_abstained", r["v4_abstention"].get("unanswerable_abstained"), "integrated_s8.json")
    adda("integrated_latency", k, "pipeline", "stage_ms", json.dumps(r.get("stage_ms_mean_p95", {}), ensure_ascii=False)[:800], "integrated_s8.json", f"busy={r.get('compute_busy_fraction')}")
with open(S8 / "MODEL_COMPARISON.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["model", "task", "dataset", "split", "metric", "value", "source", "note"]); w.writeheader(); w.writerows(mc)
with open(S8 / "ABLATION_RESULTS.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["experiment", "setting", "dataset", "metric", "value", "source", "note"]); w.writeheader(); w.writerows(ab)
print("MODEL_COMPARISON rows", len(mc), "ABLATION rows", len(ab))
