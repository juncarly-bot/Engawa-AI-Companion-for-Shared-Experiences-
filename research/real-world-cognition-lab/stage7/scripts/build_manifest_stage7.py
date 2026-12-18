"""Build Stage-7 DATASET_MANIFEST.json from available result JSONs and static dataset metadata (no raw media)."""
from __future__ import annotations
import hashlib, json
from pathlib import Path
HERE = Path(__file__).resolve().parent; STAGE7 = HERE.parents[0]; R = STAGE7 / "results"; W = STAGE7 / "weights"

def load(n, d=None):
    p = R / n
    if not p.exists(): p = STAGE7 / n
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else d
def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()

def main():
    tr = load("tracking_s7.json", {}); reid = load("reid_eval_s7.json", {}); det = load("detector_eval_s7.json", {})
    reid_a = load("reid_stageA_metrics.json", {}); yft = load("yolo_ft_train_metrics.json", {})
    ae = load("audio_s7.json", {}); asr = load("asr_s7.json", {}); fs = load("frame_s7.json", {}); gm = load("game_real_metrics.json", {})
    wm = load("world_model_s7.json", {}); rv = load("rejection_v4_eval.json", {}); it = load("integrated_trial_s7.json", {}); andr = load("android_lightweight_s7.json", {})
    ds = {
        "mot17_tracking": {"source": "HuggingFace Lekim89/MOT17 (MOTChallenge mirror); train FRCNN 7 sequences 02,04,05,09,10,11,13", "license": "MOTChallenge research/non-commercial terms (research only); HF license listed as other",
                            "raw_media_committed": False, "human_gt": True, "train_seqs_reid": ["MOT17-02-FRCNN", "MOT17-04-FRCNN", "MOT17-05-FRCNN", "MOT17-09-FRCNN", "MOT17-10-FRCNN", "MOT17-13-FRCNN"], "new_independent_test_seq": "MOT17-11-FRCNN",
                            "reid_dataset": reid_a.get("dataset", {}), "reid_split": {"train_crops": reid_a.get("n_train_crops"), "train_ids": reid_a.get("n_train_ids"), "val_crops": reid_a.get("n_val_crops"), "val_ids": reid_a.get("n_val_ids"), "test_seq_ids": 75, "test_gt_boxes": 9436, "total_ids": 502},
                            "yolo_ft_train": yft.get("dataset", {}), "total_frames_all_seqs_2fps_note": "not applicable", "derived_weights_note": "MOT17-derived weights and fine-tuned YOLO11s are non-commercial research only; YOLO11s weights are AGPL-3.0 (Ultralytics)"},
        "esc50_audio_events": {"source": "github.com/karoldvl/ESC-50 (master zip, ephemeral)", "license": "CC BY-NC 4.0 (non-commercial)", "raw_audio_committed": False, "n_clips": 2000, "n_classes": 50, "train_folds": [1, 2], "val_fold": 3, "test_folds": [4, 5],
                               "train_clip_counts": ae.get("train_clip_counts", {}), "test_mixtures": {"n": 285, "two_source_snrs_db": [-10, -5, 0, 5, 10, 20], "three_source": 60, "type": "ARTIFICIAL mixtures of fold4-5 real clips, deterministic seed 607 identical to Stage6"},
                               "external_audio_added": "none (FSD50K/DESED/AudioSet/MUSAN/LibriMix not used in Stage7 training)"},
        "fleurs_test_asr": {"source": "HuggingFace google/fleurs data/{ja_jp,en_us,cmn_hans_cn}/audio/test.tar.gz + test.tsv", "license": "CC-BY-4.0", "raw_audio_committed": False,
                            "languages": ["ja_jp", "en_us", "cmn_hans_cn"], "clips_per_language": 16, "split": "test (new independent; Stage6 used dev)", "selection": "16 evenly spaced rows of test.tsv", "data_stats": {k: {kk: vv for kk, vv in v.items() if kk in ("n", "total_dur_s", "mean_dur_s")} for k, v in (asr.get("data") or {}).items()},
                            "bgm": "Big Buck Bunny film audio (CC-BY-3.0) artificial mixtures SNR 10/5/0 dB, deterministic offsets"},
        "films_frame_selection": {"train_old_films": {"bbb": {"license": "CC-BY-3.0", "title": "Big Buck Bunny"}, "tos": {"license": "CC-BY-3.0", "title": "Tears of Steel"}, "ed": {"license": "CC-BY-2.5", "title": "Elephants Dream"}},
                                    "new_independent_films": {"sintel": {"license": "CC-BY-3.0", "title": "Sintel"}, "spring": {"license": "CC-BY-4.0", "title": "Spring"}, "cosmos": {"license": "CC-BY-4.0", "title": "Cosmos Laundromat: First Cycle"}, "spritefright": {"license": "CC-BY-4.0", "title": "Sprite Fright"}, "agent327": {"license": "CC-BY-4.0", "title": "Agent 327: Operation Barbershop"}},
                                    "raw_media_committed": False, "reference": "ffmpeg scene>0.25 MACHINE-ASSISTED proxy (not human cut GT)", "old_duration_min": fs.get("train_duration_min"), "new_independent_duration_min": fs.get("new_independent_duration_min"), "new_films_note": "Charge (old NEW list) was replaced by Agent 327 after slow download; the 5 NEW films are sintel/spring/cosmos/spritefright/agent327 (49.07 min, 5,888 frames at 2fps)",
                                    "controlled_events": "synthetic programmatic overlays/motions on film clips (notification/subtitle/hud_change important; pan/zoom/scroll benign) with exact onset labels"},
        "self_authored_world_model_and_rejection_benchmarks": {"world_model": {"n_scenarios_dev": 30, "n_scenarios_test": 12, "n_qa_dev": wm.get("dev", {}).get("n_qas"), "n_qa_test": wm.get("test", {}).get("n_qas"), "type": "templated structured temporal-narrative QA generated from hidden generator state; NOT real-film human QA"},
                                                               "rejection_v4": {"dev_answerable": 54, "dev_reject": 141, "test_answerable": 54, "test_reject": 141, "type": "constructed schema-aware scenarios; separate dev/test seeds & pools; NOT sealed/human gold"},
                                                               "rejection_legacy_pilot": "Stage2 public independent pilot 272 (public, used as regression)"},
        "real_games": {"source": "Wikimedia Commons gameplay videos (6 videos, 5 distinct open-source titles; see game_real_metrics.json dataset.titles for URL/page/license)", "raw_media_committed": False, "videos_committed": False, "contact_sheet_committed": "results/game_real_contact.png (6 thumbnails, attribution in manifest/report)",
                       "dev_titles": gm.get("dataset", {}).get("dev_titles"), "unseen_test_titles": gm.get("dataset", {}).get("unseen_test_titles"), "total_video_seconds": gm.get("dataset", {}).get("total_video_seconds"),
                       "labels": "AUTOMATIC OCR-proxy HUD numeric-change labels from whole-frame Tesseract (conf>=45, psm11); NOT human GT", "titles": gm.get("dataset", {}).get("titles", {})},
        "stage6_reference_only": {"used_as_reference_or_dev": ["Stage6 independent_submission_v3 (copied as base for v4)", "Stage2 public pilot (regression)", "Stage5/6 film metadata", "Stage6 scripts/EVENT_SCHEMA"], "sealed_astra_accessed": False, "frozen_reaction_remember_used": False},
        "integrated_timeline": {"films": [f for f in (it.get("timeline", {}).get("films") or [])], "total_s": it.get("timeline", {}).get("total_s"), "raw_media_committed": False},
    }
    files = {}
    for base, tag in [(W, "weights/"), (R, "results/")]:
        if not base.exists(): continue
        for p in sorted(base.rglob("*")):
            if p.is_file() and "__pycache__" not in p.parts and not p.name.startswith("."):
                if tag == "results/" and p.name == "SHA256SUMS.txt": continue  # self-referential checksum list excluded
                if p.stat().st_size > 50 * 1024 * 1024: continue
                files[tag + p.relative_to(base).as_posix()] = {"sha256": sha(p), "bytes": p.stat().st_size}
    rec = load("frame_mlp80_recovery.json", {})
    if rec:
        ds["frame_distilled_mlp_weights_recovery"] = {"file": "weights/s7_frame_mlp80.pt", "sha256": rec.get("weights_sha256"), "bytes": rec.get("weights_bytes"), "reason": rec.get("reason"), "procedure": rec.get("code_reference"), "hyperparameters": rec.get("hyperparameters"), "train_seconds": rec.get("train_seconds"), "heldout_distill_val": rec.get("heldout_distill_val"), "note": rec.get("note_original_metrics")}
    out = {"suite": "Engawa Stage 7 Real-World Multimodal Intelligence & Generalization", "base_commit": "4ce1af3736bcb82070041771b3093e065d343c3a", "branch": "research/multimodal-stage7",
           "datasets": ds, "derived_files": files,
           "leakage_audit": {"tracking_new_independent_test": "MOT17-11 (never used in training/threshold selection)", "yolo_ft_excludes_seq11": True, "esc50_official_fold_split": True, "fleurs_uses_new_test_split": True,
                             "frame_train_old_films_only_3_new_films_5_untouched": True, "game_dev_test_titles_disjoint": True, "world_model_dev_test_separate": True, "rejection_v4_dev_test_separate": True,
                             "sealed_astra_accessed": False, "raw_media_committed": False, "human_gold_available": {"mot17": True, "esc50": True, "fleurs": True, "film_cut_ref": False, "film_controlled_events": False, "real_games": False, "world_model": False, "rejection_v4": False}},
           "notes": ["MOT17/ESC-50-derived weights are non-commercial research only; YOLO11s-FT is AGPL-3.0 + MOT17 research only.", "Real-game labels are OCR-derived automatic proxy labels, not human GT; game videos are GPL/CC BY-SA licensed with attribution.", "Film cut reference is ffmpeg machine proxy, not human GT; controlled events are synthetic.",
                     "World-model and rejection v4 benchmarks are constructed/templated sets, not human or sealed evaluation."]}
    (STAGE7 / "DATASET_MANIFEST.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("manifest written; datasets", len(ds), "derived files", len(files))

if __name__ == "__main__":
    main()
