"""Build Stage-6 DATASET_MANIFEST.json from results and known dataset metadata."""
from __future__ import annotations
import hashlib, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE6 = HERE.parents[0]; LAB = STAGE6.parents[0]; R = STAGE6 / "results"
def load(n, d=None):
    p = R / n
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else d
def sha(p):
    p = Path(p); return hashlib.sha256(p.read_bytes()).hexdigest() if p.exists() else None


def main():
    tr = load("tracking_metrics_mot17.json", {}); reid = load("reid_eval.json", {})
    ae = load("audio_event_metrics.json", {}); enh = load("enhancement_asr_metrics.json", {})
    fs = load("frame_selection.json", {}); gm = load("game_metrics.json", {})
    mg = load("mini_gt_eval.json") or {}
    ds = {
        "mot17_tracking": {
            "source": "MOTChallenge MOT17 via HuggingFace dataset mirror Lekim89/MOT17 (train/<seq>/{img1,gt,det}); original motchallenge.net",
            "license": "MOTChallenge research/non-commercial terms (CC BY-NC-SA-like; HF license 'other'); verify before use; trained ReID weights are non-commercial research only",
            "raw_media_committed": False,
            "train_sequences_for_reid": ["MOT17-02-FRCNN", "MOT17-05-FRCNN"], "eval_sequences_heldout": ["MOT17-10-FRCNN", "MOT17-13-FRCNN"],
            "n_train_ids": tr.get("model_sizes", {}).get("n_train_ids"), "n_train_crops": tr.get("model_sizes", {}).get("train_crops"),
            "eval_gt_detections": {"MOT17-10-FRCNN": 12836, "MOT17-13-FRCNN": 11642},
            "eval_public_detections": {"MOT17-10-FRCNN": 9701, "MOT17-13-FRCNN": 8442},
            "human_gt": True, "note": "GT boxes/IDs human-annotated by MOTChallenge; public FRCNN detections used for realistic evaluation; GT detections also used for upper bound"},
        "esc50_audio_events": {
            "source": "ESC-50 (github.com/karoldvl/ESC-50) zip ephemeral on Colab", "license": "CC BY-NC 4.0 (non-commercial); trained CRNN weights are non-commercial research only",
            "raw_audio_committed": False, "n_clips": 2000, "n_classes": 50, "train_folds": [1, 2, 3], "test_folds": [4, 5],
            "test_mixtures": {"n_mixtures": ae.get("crnn", {}).get("n_mixtures"), "two_source_snrs_db": [-10, -5, 0, 5, 10, 20], "three_source": 60, "type": "ARTIFICIAL mixtures of real ESC-50 fold4-5 clips with onsets/durations/SNR retained"}},
        "fleurs_ja_dev": {
            "source": "google/fleurs ja_jp dev tar (HuggingFace), descriptor Stage4 data/fleurs_whisper_40.json", "license": "CC-BY-4.0",
            "raw_audio_committed": False, "n_clips": 40, "enhancement_train_clips": 24, "enhancement_test_clips_heldout": 16,
            "test_background_bgm": "Big Buck Bunny film audio (real, CC-BY-3.0), mixed at SNR 10/5/0 dB (artificial mixture)"},
        "film_frame_selection": {
            "source": "Big Buck Bunny (media.w3.org), Tears of Steel (download.blender.org), Elephants Dream (archive.org)", "licenses": {"bbb": "CC-BY-3.0", "tos": "CC-BY-3.0", "ed": "CC-BY-2.5"},
            "raw_media_committed": False, "n_films": 3, "fps_eval": 2, "resize": "160x90",
            "reference": "ffmpeg scene>0.25 (MACHINE-ASSISTED proxy; not human cut GT); leave-one-film-out",
            "frames": fs.get("films")},
        "self_authored_games": {
            "source": "Stage6 gpu/s6_game.py procedural PIL renderer (self-authored)", "license": "self-authored synthetic (no third-party game content)",
            "raw_media_committed": False, "type": "SYNTHETIC validation mini-games, NOT real/commercial game footage", "n_games": 6, "frames_per_game": 420,
            "genres": ["rpg", "strategy", "action", "puzzle", "simulation", "platformer"], "train_games": gm.get("games_train"), "test_unseen_games": gm.get("games_test_unseen"),
            "ground_truth": "exact internal state (hp, mp, resource, score, progress, item_count, danger, event) used only for labels/eval; input is rendered image only"},
        "stage5_reference_not_stage6_training": {"frozen_teacher_v2_labels_500": "not used for training (frozen); inspected only in Stage5", "stage2_independent_pilot": "used only for v3 rejection local evaluation (public, not sealed)"}
    }
    files = {}
    for p in sorted((STAGE6 / "weights").glob("*")):
        files[p.name] = {"sha256": sha(p), "bytes": p.stat().st_size}
    for p in sorted(R.glob("*")):
        if p.suffix in (".json", ".onnx", ".pt", ".png") and p.name != "DATASET_MANIFEST.json":
            files["results/" + p.name] = {"sha256": sha(p), "bytes": p.stat().st_size}
    out = {"suite": "Engawa Stage 6 Real-World Perception Learning & Domain Adaptation", "base_commit": "6246f844a8d4f2cd05b63e2e687956ee94c67e3b",
           "branch": "research/perception-stage6", "datasets": ds, "derived_files": files,
           "leakage_audit": {"mot17_train_eval_sequence_disjoint": True, "esc50_official_fold_split": True, "fleurs_clip_split_24train_16test": True,
                             "frame_selection_leave_one_film_out": True, "game_train_test_titles_disjoint": True, "sealed_astra_accessed": False,
                             "raw_media_committed": False, "human_gold_available": {"mot17": True, "esc50": True, "fleurs": True, "self_games_internal_state": True, "film_cut_ref": False, "mini_gt_auto": False},
                             "notes": ["MOT17/ESC-50 derived weights are non-commercial research only.", "Film cut reference is ffmpeg machine-assisted, not human GT.", "Self-authored games are synthetic renders, not real commercial games."]}}
    (STAGE6 / "DATASET_MANIFEST.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print("manifest written; datasets", list(ds.keys()), "derived files", len(files))


if __name__ == "__main__":
    main()
