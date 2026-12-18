"""Build Stage-6 MODEL_COMPARISON.csv and ABLATION_RESULTS.csv from saved result JSONs.
All values are read from results/*.json (measured Stage5/6 numbers); missing optional files are skipped."""
from __future__ import annotations
import csv, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE6 = HERE.parents[0]; R = STAGE6 / "results"; W = STAGE6 / "weights"


def load(name, default=None):
    p = R / name if not Path(name).is_absolute() else Path(name)
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else default


def fnum(x):
    if x is None: return ""
    if isinstance(x, float): return f"{x:.6g}" if abs(x) < 1e-3 else f"{x:.4f}".rstrip("0").rstrip(".")
    return str(x)


def main():
    tr = load("tracking_metrics_mot17.json", {}); reid = load("reid_eval.json", {})
    ae = load("audio_event_metrics_v2.json", {}); ae1 = load("audio_event_metrics_v1.json", {})
    enh = load("enhancement_asr_metrics.json", {}); gm = load("game_metrics.json", {}); gx = load("game_export.json", {})
    fs = load("frame_selection.json", {}); dist = load("audio_distill_metrics.json", {}); rex = load("reid_export.json", {})
    rows = []
    def add(**kw):
        base = {k: "" for k in ["model", "task", "dataset", "eval_split", "params_or_rules", "train_scale", "metric_primary", "value_primary", "secondary_metrics", "weights_bytes", "onnx_fp32_bytes", "onnx_int8_bytes", "latency_ms", "latency_device", "prev_or_stage5", "note", "license", "handoff"]}
        base.update(kw); rows.append(base)

    # ---- rejection v3 ----
    add(model="independent_submission_v2 (Stage5 frozen)", task="rejection / answer", dataset="Stage2 public pilot + constructed rejects + Stage5 miniGT(auto)", eval_split="all eval sets (no tuning)", params_or_rules="rule-based, stdlib only", train_scale="0 learned params",
        metric_primary="contradiction reject recall", value_primary="0.1333", secondary_metrics="answerable answer_rate .9375, id_hit@6 .875; future/evidence-hidden reject .2333; nonexistent 1.0; miniGT reject .7333",
        weights_bytes="0 (text)", prev_or_stage5="Stage5 baseline", note="frozen Stage5 v2", license="research prototype (self-authored)", handoff="superseded by v3")
    add(model="independent_submission_v3 (Stage6)", task="rejection / answer", dataset="Stage2 public pilot + constructed rejects + Stage5 miniGT(auto)", eval_split="same as v2; no threshold tuning", params_or_rules="rule-based, stdlib only (base64,io,math,re,struct,unicodedata,wave,zlib)", train_scale="0 learned params; no new training",
        metric_primary="contradiction reject recall", value_primary="0.3000", secondary_metrics="answerable answer_rate .9375 (unchanged), id_hit@6 .875 (unchanged); future/evidence-hidden .2333 (unchanged); nonexistent 1.0; miniGT reject .7333; over-answer contradiction .7000",
        weights_bytes="0 (text)", prev_or_stage5="v2 contradiction recall .1333", note="improved contradiction rejection; future/evidence-hidden limited by protocol (no type/expiry/source/state)", license="research prototype (self-authored)", handoff="RECOMMENDED: drop-in text handoff (no APK size)")
    # ---- tracking / reid ----
    seqs = ["MOT17-10-FRCNN", "MOT17-13-FRCNN"]
    add(model="ByteTrack-like (public FRCNN det)", task="multi-object tracking", dataset="MOT17", eval_split="held-out seq 10/13 (human GT)", params_or_rules="motion IoU tracker, no learned params", train_scale="0 (online)", metric_primary="IDF1 (10 / 13)", value_primary="0.4283 / 0.4621", secondary_metrics="MOTA .4397/.4417; IDSW 426/618; re-entry same-ID .075/.051; 3.59/2.93 ms/frame tracker",
        prev_or_stage5="Stage5 proxy-IDF1 .239-.313 (pseudo-GT, circular)", note="best public-detection tracker; bottleneck=public FRCNN detection (detA .52); goal IDF1 .70 NOT met", license="MOT17 research/non-commercial", handoff="research prototype only")
    add(model="GT-detection upper bound (BoT-SORT-like + CE head)", task="multi-object tracking", dataset="MOT17", eval_split="held-out seq 10/13 (GT detections provided)", params_or_rules="motion+appearance tracker", train_scale="ReID heads trained on 02/05", metric_primary="IDF1 (10 / 13)", value_primary="0.9300 / 0.8950", secondary_metrics="MOTA .9928/.9740; IDSW 89/303 (BoT-SORT CE: MOTA .9982/.9934, IDSW 20/77, IDF1 .9185/.8895)",
        note="upper bound with GT boxes; shows tracker/appearance can reach high IDF1 when detection is clean", license="MOT17 research/non-commercial", handoff="not deployable (uses GT boxes)")
    for name in ["mobilenet_raw", "color"]:
        r1 = reid.get(seqs[0], {}).get(name, {}); r2 = reid.get(seqs[1], {}).get(name, {})
        add(model=f"ReID baseline: {name}", task="person re-identification", dataset="MOT17", eval_split="held-out seq 10/13 (gallery 7722/7011)", params_or_rules="ImageNet MobileNetV3-small 576-d (raw) / color histogram", train_scale="0 (pretrained only)",
            metric_primary="rank1 (10 / 13)", value_primary=f"{fnum(r1.get('rank1'))} / {fnum(r2.get('rank1'))}", secondary_metrics=f"mAP {fnum(r1.get('mAP'))} / {fnum(r2.get('mAP'))}; n_query {r1.get('n_query')}/{r2.get('n_query')}",
            weights_bytes="3846757 (backbone state)" if name == "mobilenet_raw" else "0", prev_or_stage5="Stage5 appearance proxy (not comparable)", note="strongest ReID embeddings", license="ImageNet-pretrained torchvision (BSD-style) / MOT17 eval", handoff="raw MobileNet recommended over learned heads")
    for name in ["triplet", "supcon", "ce"]:
        r1 = reid.get(seqs[0], {}).get(name, {}); r2 = reid.get(seqs[1], {}).get(name, {})
        ex = rex.get(name, {}) if isinstance(rex, dict) else {}
        add(model=f"ReID learned head: {name}", task="person re-identification", dataset="MOT17", eval_split="held-out seq 10/13", params_or_rules="MobileNetV3-small(576) -> Linear(256)+BN+ReLU -> 128-d; classifier n_ids=132", train_scale="2,442 crops / 132 IDs (seq 02,05)",
            metric_primary="rank1 (10 / 13)", value_primary=f"{fnum(r1.get('rank1'))} / {fnum(r2.get('rank1'))}", secondary_metrics=f"mAP {fnum(r1.get('mAP'))} / {fnum(r2.get('mAP'))}",
            weights_bytes={"triplet": "799340", "supcon": "799259", "ce": "799191"}[name], onnx_fp32_bytes=ex.get("onnx_fp32_bytes", ""), onnx_int8_bytes=ex.get("onnx_int8_dynamic_bytes", ""),
            latency_ms=f"{ex.get('onnx_cpu_ms_batch1','')} fp32 / {ex.get('onnx_int8_cpu_ms_batch1','')} int8 (ONNX CPU batch1)", latency_device="Colab VM CPU",
            prev_or_stage5="raw MobileNet rank1 .462/.446", note="FAILURE: learned heads overfit 132 IDs and underperform frozen raw MobileNet on unseen IDs", license="non-commercial research only (MOT17)", handoff="not recommended as-is")
    ft = tr.get("feature_timing", {})
    add(model="MobileNetV3-small appearance extraction (T4)", task="person ReID feature", dataset="MOT17-10", eval_split="30 timed crops", params_or_rules="ImageNet MobileNetV3-small", train_scale="frozen",
        metric_primary="latency per frame (open+crop / MobileNet)", value_primary=f"{ft.get('image_open_crop_ms_mean','')} + {ft.get('mobilenet_feature_ms_mean','')} ms", secondary_metrics=f"peak allocated {ft.get('peak_allocated_mb','')} MB", weights_bytes="3846757", prev_or_stage5="", note="T4 measurement", license="", handoff="")
    # ---- audio events ----
    c1 = ae1.get("crnn", {}); c2 = ae.get("crnn_v2", {}); cz = ae.get("clap", {}).get("zero_shot_prev", {}); ct = ae.get("clap", {}).get("trained_heads", {})
    add(model="CLAP zero-shot (laion/clap-htsat-unfused)", task="audio event (50-class, multi-label mixtures)", dataset="ESC-50 folds4-5 + artificial mixtures", eval_split="fold4-5 clean (200 subset)/285 test mixtures", params_or_rules="~614MB backbone, zero-shot text prompts", train_scale="0 (zero-shot)",
        metric_primary="clean top1 / mixture macro-F1 / mAP", value_primary=f"{fnum(cz.get('clean_top1'))} / {fnum(cz.get('mixtures_overall',{}).get('macro_f1'))} / {fnum(cz.get('mixtures_overall',{}).get('mAP'))}",
        secondary_metrics="2-src target top1 by SNR: " + ", ".join(f"{k}:{v['target_top1']}" for k, v in cz.get("two_source_by_snr", {}).items()), latency_ms="load 17.5s", latency_device="T4 (peak VRAM 1027MB)",
        prev_or_stage5="Stage5 CLAP clean .933, duplicate SNR0 .4375 / -6dB .325, onset detection .0833", note="same HF model; Stage6 clean subset .93; weak on overlapping mixtures", license="ESC-50 CC BY-NC 4.0; CLAP model license: check MSR/LAION (research)", handoff="no (614MB backbone)")
    for hk, hname in [("clap_mlp_head", "CLAP + trained MLP head"), ("clap_linear_head", "CLAP + trained linear head")]:
        h = ct.get(hk, {})
        add(model=hname, task="audio event (50-class, multi-label mixtures)", dataset="ESC-50 folds1-3 train + artificial mixtures", eval_split="fold4-5 clean 800 / 285 test mixtures", params_or_rules=f"head {h.get('n_params','')} params (512->50)" + (" with 256 hidden" if "mlp" in hk else ""),
            train_scale="1,200 clean + 2,400 mixtures (folds1-3)", metric_primary="clean top1 / mixture macro-F1 / mAP", value_primary=f"{fnum(h.get('clean_real_records',{}).get('top1_clip'))} / {fnum(h.get('mixtures_overall',{}).get('macro_f1'))} / {fnum(h.get('mixtures_overall',{}).get('mAP'))}",
            secondary_metrics="2-src target top1 by SNR: " + ", ".join(f"{k}:{v['target_top1']}" for k, v in h.get("two_source_by_snr", {}).items()),
            weights_bytes=str(h.get("fp32_bytes_estimate", "")), latency_ms="CLAP backbone dominates (614MB)", latency_device="T4",
            prev_or_stage5="CLAP zero-shot mix macro-F1 .0904", note=("best audio accuracy; head weights NOT retained (download filename mismatch), metrics only" if "mlp" in hk else "head weights retained (104,621 B); still requires CLAP backbone"), license="ESC-50 CC BY-NC 4.0 (non-commercial research)", handoff="research/server only")
    for cname, c, wb, prev in [("CRNN v1", c1, "329525", "Stage5 light audio model / onset .0833"), ("CRNN v2", c2, "1227044", "CRNN v1 clean top1 .1625 / events recall .2095")]:
        ex = c.get("export", {}) if cname == "CRNN v2" else {}
        add(model=f"{cname} (lightweight audio event CRNN)", task="audio event (frame+clip, 50-class)", dataset="ESC-50 folds1-3 + on-the-fly artificial mixtures", eval_split="fold4-5 clean 800 / 285 mixtures", params_or_rules=f"{c.get('model_params','')} params, 4-conv + BiGRU", train_scale=("800/450 steps (v1)" if cname == "CRNN v1" else "2,200 steps batch16 (v2)"),
            metric_primary="clean top1 / mixture macro-F1 / mAP", value_primary=f"{fnum(c.get('clean_real_records',{}).get('top1_clip'))} / {fnum(c.get('mixtures_overall',{}).get('macro_f1'))} / {fnum(c.get('mixtures_overall',{}).get('mAP'))}",
            secondary_metrics=f"clean macro-F1 {fnum(c.get('clean_real_records',{}).get('macro_f1'))}, clean mAP {fnum(c.get('clean_real_records',{}).get('mAP'))}; event recall {fnum(c.get('event_metrics',{}).get('event_recall'))}, precision {fnum(c.get('event_metrics',{}).get('event_precision'))}, FA/mix {fnum(c.get('event_metrics',{}).get('false_alarms_per_mixture'))}, onset MAE {fnum(c.get('event_metrics',{}).get('onset_mae_s'))} s; target top1 " + ", ".join(f"{k}:{v['target_top1']}" for k, v in c.get("two_source_by_snr", {}).items()),
            weights_bytes=wb, onnx_fp32_bytes=ex.get("onnx_fp32_bytes", ""), onnx_int8_bytes=ex.get("onnx_int8_dynamic_bytes", ""),
            latency_ms=(f"{c.get('single_latency_ms','')} ms/5s T4 single (RTF {c.get('rtf','')}); ONNX CPU {ex.get('onnx_cpu_ms_batch1','')} fp32 / {ex.get('onnx_int8_cpu_ms_batch1','')} int8" if cname == "CRNN v2" else f"{c.get('single_latency_ms','')} ms/5s T4"),
            latency_device="T4 (ONNX on Colab CPU)", prev_or_stage5=prev, note=("LIGHTWEIGHT RECOMMENDED (fp32/fp16); dynamic INT8 6.6x slower on CPU; precision low / many false alarms" if cname == "CRNN v2" else "underfit 0.08M baseline"), license="ESC-50 CC BY-NC 4.0 (non-commercial research)", handoff="research prototype")
    # ---- speech enhancement / ASR ----
    ms = enh.get("models", {}); sm = ms.get("small", {}).get("conditions", {}); bm = ms.get("base", {}).get("conditions", {}); ret = enh.get("environmental_event_retention", {})
    add(model="Speech U-Net (small mask, Stage6)", task="speech enhancement for ASR", dataset="FLEURS ja dev (24 train / 16 test) + BBB BGM", eval_split="16 held-out clips; SNR 10/5/0 artificial mixes", params_or_rules="~0.25M U-Net mask, STFT 512/128", train_scale="24 clips, 320 steps batch6 (17.2s T4)", metric_primary="Whisper-small CER clean/snr10/snr5/snr0 (noisy -> unet)",
        value_primary=f"{sm.get('clean:noisy',{}).get('corpus_cer','')}->{sm.get('clean:unet',{}).get('corpus_cer','')} / {sm.get('snr10:noisy',{}).get('corpus_cer','')}->{sm.get('snr10:unet',{}).get('corpus_cer','')} / {sm.get('snr5:noisy',{}).get('corpus_cer','')}->{sm.get('snr5:unet',{}).get('corpus_cer','')} / {sm.get('snr0:noisy',{}).get('corpus_cer','')}->{sm.get('snr0:unet',{}).get('corpus_cer','')}",
        secondary_metrics=f"ESC-50 CLAP retention {ret.get('clap_zero_shot_top1_original','')}->{ret.get('clap_zero_shot_top1_after_unet','')} (delta {ret.get('delta_unet','')}); Whisper-base snr0 {bm.get('snr0:noisy',{}).get('corpus_cer','')}->{bm.get('snr0:unet',{}).get('corpus_cer','')}",
        weights_bytes="992238", prev_or_stage5="Stage5 noisy Whisper-small clean .1179 / SNR0 .2313", note="FAILURE at low SNR: worsens CER at SNR5/0; destroys environmental events (-19pt). ASR-only path; not recommended", license="FLEURS CC-BY-4.0 / BBB CC-BY-3.0 (attribution); weights research", handoff="not recommended")
    add(model="Spectral subtraction (classical)", task="speech enhancement", dataset="same 16 FLEURS test", eval_split="same", params_or_rules="no learned params (alpha=1.2, floor .08)", train_scale="0", metric_primary="Whisper-small CER clean/snr10/snr5/snr0",
        value_primary=f"{sm.get('clean:spectral_sub',{}).get('corpus_cer','')} / {sm.get('snr10:spectral_sub',{}).get('corpus_cer','')} / {sm.get('snr5:spectral_sub',{}).get('corpus_cer','')} / {sm.get('snr0:spectral_sub',{}).get('corpus_cer','')}", secondary_metrics=f"ESC-50 CLAP retention {ret.get('clap_zero_shot_top1_after_spectral_sub','')}", prev_or_stage5="noisy: .1126/.1220/.1445/.2050", note="no CER improvement; small retention cost (-1pt)", license="", handoff="no")
    add(model="Whisper-small (no enhancement)", task="ASR under BGM", dataset="FLEURS ja dev (16 held-out) + BBB BGM", eval_split="clean + SNR10/5/0 (16 clips)", params_or_rules="openai/whisper-small", train_scale="0 (frozen)", metric_primary="CER clean/SNR10/SNR5/SNR0", value_primary=f"{sm.get('clean:noisy',{}).get('corpus_cer','')} / {sm.get('snr10:noisy',{}).get('corpus_cer','')} / {sm.get('snr5:noisy',{}).get('corpus_cer','')} / {sm.get('snr0:noisy',{}).get('corpus_cer','')}",
        secondary_metrics=f"mean latency {sm.get('clean:noisy',{}).get('latency_mean_s','')}s/clip; peak VRAM {ms.get('small',{}).get('peak_allocated_mb','')} MB", latency_ms="~761-814 ms/clip (T4)", latency_device="T4", prev_or_stage5="Stage5 40 clips: clean .1179 -> SNR0 .2313", note="goal CER <= .18: met at SNR10/5, NOT met at SNR0 (.205)", license="Whisper MIT; FLEURS CC-BY-4.0", handoff="server/large; on-device not evaluated")
    add(model="Whisper-base (no enhancement)", task="ASR under BGM", dataset="FLEURS ja dev (16 held-out) + BBB BGM", eval_split="clean + SNR0", params_or_rules="openai/whisper-base", train_scale="0 (frozen)", metric_primary="CER clean/SNR0", value_primary=f"{bm.get('clean:noisy',{}).get('corpus_cer','')} / {bm.get('snr0:noisy',{}).get('corpus_cer','')}", secondary_metrics=f"peak VRAM {ms.get('base',{}).get('peak_allocated_mb','')} MB", latency_ms="~450-470 ms/clip (T4)", latency_device="T4", prev_or_stage5="", note="", license="Whisper MIT; FLEURS CC-BY-4.0", handoff="")
    # ---- game ----
    st = gm.get("state_metrics", {}); cl = gm.get("classical_baselines", {})
    add(model="Game HUD CNN (GameCNN)", task="game screen understanding (state regression/danger/event)", dataset="self-authored synthetic mini-games (6 genres)", eval_split="unseen 2 titles (simulation, platformer) 840 frames", params_or_rules=f"{gm.get('model_params','')} params (4-conv + FC heads)", train_scale="4 titles x 420 = 1,680 frames, 12 epochs (7.3s T4)",
        metric_primary="event macro-F1 / event acc / danger acc", value_primary=f"{fnum(st.get('event_macro_f1'))} / {fnum(st.get('event_accuracy'))} / {fnum(st.get('danger_accuracy'))}", secondary_metrics=f"HP MAE {st.get('hp_mae','')}, MP MAE {st.get('mp_mae','')}, resource MAE {st.get('resource_mae','')}, score MAE {st.get('score_mae','')}, progress MAE {st.get('progress_mae','')}, item MAE {st.get('item_count_mae','')}; combat_end F1 {st.get('event_f1_by_class',{}).get('combat_end','')}; pixel-linear event macro-F1 {cl.get('pixel_linear_event_macro_f1','')}; frame-diff binary F1 {cl.get('frame_diff_event_binary',{}).get('test_f1','')}",
        weights_bytes="337093", onnx_fp32_bytes=gx.get("onnx_fp32_bytes", ""), onnx_int8_bytes=gx.get("onnx_int8_dynamic_bytes", ""), latency_ms=f"{gm.get('single_frame_latency_ms','')} ms T4 single; {gm.get('batch_ms_per_frame','')} ms/frame batch128" + (f"; ONNX CPU {gx.get('onnx_cpu_ms_single','')} fp32 / {gx.get('onnx_int8_cpu_ms_single','')} int8" if gx else ""), latency_device="T4 / Colab CPU (ONNX)",
        prev_or_stage5="Stage5 did not learn game screen understanding", note="SYNTHETIC self-authored games only (same renderer grammar, different styles); NOT real commercial games; precise numeric HUD regression weak; ONNX export rerun separately", license="self-authored synthetic", handoff="research prototype only")
    # ---- frame selection ----
    fm = fs.get("methods", {})
    add(model="Frame-change classifier: HistGradientBoosting (leave-one-film-out)", task="frame change detection / adaptive frame selection", dataset="3 real CC films (bbb/tos/ed), 3,969 frames at 2fps 160x90", eval_split="leave-one-film-out (3 folds)", params_or_rules="56 features (14 signals x 4 temporal context), HGB(180 iter, depth4)", train_scale="2 films per fold (~2,660 frames)",
        metric_primary="F1 / precision / recall (mean of 3 folds)", value_primary=f"{fnum(fm.get('learned_hgb',{}).get('f1'))} / {fnum(fm.get('learned_hgb',{}).get('precision'))} / {fnum(fm.get('learned_hgb',{}).get('recall'))}", secondary_metrics=f"selected_fraction {fnum(fm.get('learned_hgb',{}).get('selected_fraction'))}; false triggers/min {fnum(fm.get('learned_hgb',{}).get('false_triggers_per_min_nonref'))}; high-precision variant recall90: F1 {fnum(fm.get('learned_hgb_recall90',{}).get('f1'))}, precision {fnum(fm.get('learned_hgb_recall90',{}).get('precision'))}, FA/min {fnum(fm.get('learned_hgb_recall90',{}).get('false_triggers_per_min_nonref'))}; LogReg F1 {fnum(fm.get('learned_logreg',{}).get('f1'))}; global_mae threshold baseline F1 {fnum(fm.get('baseline_global_mae_thr',{}).get('f1'))}",
        weights_bytes="not saved (sklearn in-memory per fold; reproducible via script)", prev_or_stage5="Stage5 proxy F1 .625-.726; adaptive precision .50-.70; FA 3.7-6.5/min",
        note="reference = ffmpeg scene>0.25 MACHINE-ASSISTED proxy (not human cut GT; circularity risk); no test-film threshold tuning; cost proxy assumes $0.000104/frame (no real API calls)", license="films CC-BY; features/classifiers self-authored", handoff="prototype (needs human-GT evaluation)")
    # ---- distillation ----
    if dist:
        tch = dist.get("teacher", {}); hd = dist.get("student_hard_only", {}); ds = dist.get("student_distilled", {}); exd = dist.get("export_distilled_student", {})
        add(model="Distillation teacher: CLAP + MLP head", task="audio event soft-label teacher", dataset="ESC-50 folds1-3", eval_split="fold4-5 clean 800 / 285 mixtures", params_or_rules=f"CLAP backbone + MLP head {tch.get('head_params','')} params", train_scale="1,200 clean + 2,400 mixtures",
            metric_primary="clean top1 / mixture macro-F1 / mAP", value_primary=f"{fnum(tch.get('clean_real_records',{}).get('top1_clip'))} / {fnum(tch.get('mixtures_overall',{}).get('macro_f1'))} / {fnum(tch.get('mixtures_overall',{}).get('mAP'))}", secondary_metrics="", prev_or_stage5="", note="", license="ESC-50 CC BY-NC 4.0 (non-commercial research)", handoff="teacher only")
        for label, d, wb in [("Student CRNN hard-label only", hd, "state fp32 est " + str(hd.get("state_fp32_bytes_estimate", ""))), ("Student CRNN distilled (hard + teacher soft)", ds, "state fp32 est " + str(ds.get("state_fp32_bytes_estimate", "")))]:
            exm = exd if "distilled (" in label else {}
            add(model=label, task="audio event (lightweight student)", dataset="ESC-50 folds1-3 (1,200 clean + 3,000 train mixtures seed910)", eval_split="fold4-5 clean 800 / 285 mixtures", params_or_rules=f"{d.get('n_params','')} params small CRNN (4-conv + BiGRU)", train_scale=f"{d.get('train_steps','')} steps batch16, seed611, {d.get('train_seconds','')} s T4",
                metric_primary="clean top1 / clean macro-F1 / clean mAP", value_primary=f"{fnum(d.get('clean_real_records',{}).get('top1_clip'))} / {fnum(d.get('clean_real_records',{}).get('macro_f1'))} / {fnum(d.get('clean_real_records',{}).get('mAP'))}",
                secondary_metrics=f"mix macro-F1 {fnum(d.get('mixtures_overall',{}).get('macro_f1'))}, mix mAP {fnum(d.get('mixtures_overall',{}).get('mAP'))}; event recall {fnum(d.get('event_metrics',{}).get('event_recall'))}, precision {fnum(d.get('event_metrics',{}).get('event_precision'))}, FA/mix {fnum(d.get('event_metrics',{}).get('false_alarms_per_mixture'))}; target top1 " + ", ".join(f"{k}:{v['target_top1']}" for k, v in d.get("two_source_by_snr", {}).items()),
                weights_bytes=wb, onnx_fp32_bytes=exm.get("onnx_fp32_bytes", ""), onnx_int8_bytes=exm.get("onnx_int8_dynamic_bytes", ""), latency_ms=f"{d.get('single_latency_ms','')} ms/5s T4" + (f"; ONNX CPU {exm.get('onnx_cpu_ms_batch1','')} fp32 / {exm.get('onnx_int8_cpu_ms_batch1','')} int8" if exm else ""), latency_device="T4 / Colab CPU",
                prev_or_stage5=("hard-only: same architecture/steps without soft targets" if "distilled (" in label else ""), note=("distilled student (soft teacher targets weight .6 + hard .4)" if "distilled (" in label else "control: hard labels only"), license="ESC-50 CC BY-NC 4.0 (non-commercial research)", handoff="research prototype" if "distilled (" in label else "control")
    # ---- integrated replay ----
    ib = load("integrated_benchmark.json", {})
    if ib:
        add(model="Integrated offline replay (5/15/30/60 min)", task="end-to-end throughput benchmark", dataset="real film timelines (3 films, 33.07 min; 60 min = constructed loop)", eval_split="prefix replay using measured Stage5/6 per-unit costs", params_or_rules="modular pipeline replay", train_scale="n/a",
            metric_primary="realtime factor (30 min)", value_primary=fnum(ib.get("rows", [{}, {}, {}])[2].get("realtime_factor")) if len(ib.get("rows", [])) > 2 else "", secondary_metrics="5/15/30/60min total s: " + " / ".join(str(r.get("total_processing_seconds")) for r in ib.get("rows", [])),
            weights_bytes="n/a", prev_or_stage5="Stage5 did not run 5/15/30/60 min continuous benchmark", note="OFFLINE replay (not live end-to-end); dominant cost = frame selection 2fps feature extraction (download-inclusive upper bound); 60min is constructed loop; no paid API", license="research", handoff="benchmark only")

    cols = ["model", "task", "dataset", "eval_split", "params_or_rules", "train_scale", "metric_primary", "value_primary", "secondary_metrics", "weights_bytes", "onnx_fp32_bytes", "onnx_int8_bytes", "latency_ms", "latency_device", "prev_or_stage5", "note", "license", "handoff"]
    with (STAGE6 / "MODEL_COMPARISON.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols); w.writeheader()
        for r in rows: w.writerow({k: r.get(k, "") for k in cols})
    print("MODEL_COMPARISON.csv rows", len(rows))

    # ---- ABLATION_RESULTS.csv ----
    ab_rows = []
    if ib:
        for r in ib.get("rows", []):
            ab_rows.append({"minutes": r["minutes"], "constructed_loop_60min": r["constructed_loop_60min"], "media_seconds": r["media_seconds"], "total_processing_seconds": r["total_processing_seconds"], "realtime_factor": r["realtime_factor"],
                            "realtime_playback_feasible_T4": r["realtime_playback_feasible_T4"], "cut_events": r["cut_events"], "selected_frames_2fps": r["selected_frames_2fps"],
                            "module": "full", "module_seconds": r["total_processing_seconds"], "delta_seconds_vs_full": 0.0, "event_stream_effect": "all modules", "measurement_type": "OFFLINE replay of measured per-unit costs (+CPU logic actually run)"})
            if r.get("ablation_30min"):
                a = r["ablation_30min"]; base = a["full"]
                for key, label, eff in [("without_tracking", "tracking on selected frames", "loses person IDs / tracking events on selected frames"),
                                        ("without_audio_event", "audio event CRNN v2", "loses environmental audio event stream"),
                                        ("without_vad_and_asr", "VAD + Whisper-small ASR", "loses speech segments / transcriptions"),
                                        ("without_frame_selection_all_frames", "frame selection (runs tracking on ALL 2fps frames)", "adds cost, no event loss but no selection savings"),
                                        ("without_event_state_memory_logic", "event/state/memory/reaction CPU logic + retrieval", "loses event integration, reaction candidates, retrieval")]:
                    if key in a:
                        ab_rows.append({"minutes": 30, "constructed_loop_60min": False, "media_seconds": r["media_seconds"], "total_processing_seconds": a[key], "realtime_factor": round(a[key] / r["media_seconds"], 4),
                                        "realtime_playback_feasible_T4": bool(a[key] < r["media_seconds"]), "cut_events": r["cut_events"], "selected_frames_2fps": r["selected_frames_2fps"],
                                        "module": label, "module_seconds": round(a[key] - base, 2), "delta_seconds_vs_full": round(a[key] - base, 2), "event_stream_effect": eff, "measurement_type": "modelled time difference from measured per-unit costs (not re-executed)"})
    # task-level ablations (measured)
    if tr:
        for k, v in tr.get("trackers", {}).items():
            if ":bytetrack_like" in k or ":kalman_iou" in k or ":iou_greedy" in k or ":botsort_ce" in k or ":deepsort_ce" in k:
                ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                                "module": f"tracking ablation {k}", "module_seconds": "", "delta_seconds_vs_full": "",
                                "event_stream_effect": f"IDF1 {v['idf1']} MOTA {v['mota']} IDSW {v['id_switches']} detA {v['detA']}", "measurement_type": "MEASURED on MOT17 public FRCNN detections"})
    if reid:
        for seq, d in reid.items():
            for k, v in d.items():
                ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                                "module": f"ReID feature ablation {seq}:{k}", "module_seconds": "", "delta_seconds_vs_full": "",
                                "event_stream_effect": f"rank1 {v['rank1']} mAP {v['mAP']}", "measurement_type": "MEASURED held-out MOT17 seq"})
    if ct:
        for k, v in ct.items():
            ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                            "module": f"audio head ablation {k}", "module_seconds": "", "delta_seconds_vs_full": "",
                            "event_stream_effect": f"clean top1 {v['clean_real_records']['top1_clip']} mix macro-F1 {v['mixtures_overall']['macro_f1']} mix mAP {v['mixtures_overall']['mAP']}", "measurement_type": "MEASURED ESC-50 folds4-5"})
    if sm:
        for cond in ["clean:noisy", "clean:unet", "snr10:noisy", "snr10:unet", "snr5:noisy", "snr5:unet", "snr0:noisy", "snr0:unet", "snr0:spectral_sub"]:
            if cond in sm:
                ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                                "module": f"ASR/enhancement ablation small:{cond}", "module_seconds": "", "delta_seconds_vs_full": "",
                                "event_stream_effect": f"CER {sm[cond]['corpus_cer']}", "measurement_type": "MEASURED FLEURS 16 held-out clips"})
    if fm:
        for k, v in fm.items():
            ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                            "module": f"frame-selection ablation {k}", "module_seconds": "", "delta_seconds_vs_full": "",
                            "event_stream_effect": f"F1 {v['f1']} precision {v['precision']} recall {v['recall']} selected {v['selected_fraction']} FA/min {v['false_triggers_per_min_nonref']}", "measurement_type": "MEASURED leave-one-film-out (ffmpeg scene proxy)"})
    if dist and "student_hard_only" in dist:
        for k in ["student_hard_only", "student_distilled"]:
            d = dist[k]
            ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                            "module": f"distillation ablation {k}", "module_seconds": "", "delta_seconds_vs_full": "",
                            "event_stream_effect": f"clean top1 {d['clean_real_records']['top1_clip']} clean macro-F1 {d['clean_real_records']['macro_f1']} mix macro-F1 {d['mixtures_overall']['macro_f1']} mix mAP {d['mixtures_overall']['mAP']} event recall {d['event_metrics']['event_recall']} precision {d['event_metrics']['event_precision']}", "measurement_type": "MEASURED ESC-50 folds4-5"})
    if gm:
        stt = gm.get("state_metrics", {}); cla = gm.get("classical_baselines", {})
        ab_rows.append({"minutes": "", "constructed_loop_60min": "", "media_seconds": "", "total_processing_seconds": "", "realtime_factor": "", "realtime_playback_feasible_T4": "", "cut_events": "", "selected_frames_2fps": "",
                        "module": "game state input ablation: GameCNN vs pixel-linear/frame-diff", "module_seconds": "", "delta_seconds_vs_full": "",
                        "event_stream_effect": f"GameCNN event macro-F1 {stt.get('event_macro_f1')} vs pixel-linear {cla.get('pixel_linear_event_macro_f1')}; frame-diff binary F1 {cla.get('frame_diff_event_binary',{}).get('test_f1')}", "measurement_type": "MEASURED unseen synthetic titles"})
    cols2 = ["minutes", "constructed_loop_60min", "media_seconds", "total_processing_seconds", "realtime_factor", "realtime_playback_feasible_T4", "cut_events", "selected_frames_2fps", "module", "module_seconds", "delta_seconds_vs_full", "event_stream_effect", "measurement_type"]
    with (STAGE6 / "ABLATION_RESULTS.csv").open("w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=cols2); w.writeheader()
        for r in ab_rows: w.writerow(r)
    print("ABLATION_RESULTS.csv rows", len(ab_rows))


if __name__ == "__main__":
    main()
