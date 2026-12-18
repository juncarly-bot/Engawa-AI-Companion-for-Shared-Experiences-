"""Build Stage-4 DATASET_MANIFEST.json and leakage audit from actual files/results."""
from __future__ import annotations
import hashlib, json, re, unicodedata
from collections import Counter
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
ROOT = HERE.parents[4]
STAGE3 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
RES = STAGE4 / "results"


def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()


def main():
    st3_clips = {x["filename"] for x in json.loads((STAGE3 / "data" / "audio_clips.json").read_text(encoding="utf-8"))}
    w = json.loads((STAGE4 / "data" / "fleurs_whisper_40.json").read_text(encoding="utf-8"))
    q = json.loads((STAGE4 / "data" / "fleurs_qwen_10.json").read_text(encoding="utf-8"))
    fw = {x["filename"] for x in w}; fq = {x["filename"] for x in q}
    m = {"suite": "Engawa Stage 4 Real-World Continuous Cognition", "base_commit": "4d00f9d1a2c5de7ef3b4d8bbfa7a356363af548a", "branch": "research/real-world-cognition-stage4",
         "target_vs_achieved": {"target_development_real_works": 32, "achieved_development_real_sources": "4 datasets/sources (FLEURS ja dev real speech, ESC-50 real environmental audio, COCO val2017 real images, 2 public-domain books) - NOT 32 real works",
                                 "target_independent_sources": 32, "achieved_independent_sources": 0, "target_questions": 1280, "achieved_verifiable_questions": {"real_books": 121, "audio_events_esc50": 800, "speech_clips": 50, "coco_images": 120, "note": "not a single unified 1280-question real-work QA benchmark; only real-book auto-generated QA is a question set"},
                                 "target_long_sessions": "10/30/60/120 min not performed", "target_audio_events": 500, "achieved_audio_events_esc50_clips": 2000,
                                 "target_causal_100": "real-text auto-labelled causal probe 160 queries (linguistic connective labels, not human gold); foreshadow/prediction real-work eval not done"},
         "real_datasets": {
             "fleurs_ja_dev_speech": {"source": "google/fleurs ja_jp dev (HuggingFace)", "license": "CC-BY-4.0", "raw_audio_committed": False,
                                      "n_whisper_clips": len(w), "n_qwen_clips": len(q), "overlap_with_stage3_audio_clips": len(st3_clips & (fw | fq)),
                                      "whisper_gender": dict(Counter(c["gender"] for c in w)), "mean_chars": round(sum(len(c["text"]) for c in w) / max(1, len(w)), 1),
                                      "files": {n: sha(STAGE4 / "data" / n) for n in ["fleurs_whisper_40.json", "fleurs_qwen_10.json"]}},
             "esc50_real_audio_events": {"source": "ESC-50 (Karol Piczak / github.com/karoldvl/ESC-50)", "license": "CC-BY-NC-4.0 (non-commercial research; audio not committed)",
                                         "n_clips": 2000, "n_classes": 50, "official_folds": "1-3 train (1200) / 4-5 test (800); 5-fold CV also reported",
                                         "raw_audio_committed": False, "metadata_sha256": sha(STAGE4 / "data" / "esc50_meta.csv"),
                                         "derived_embeddings": "results/esc50_embeddings.npz (if downloaded from Colab); no audio samples"},
             "coco_val2017_subset": {"source": "COCO val2017 (images.cocodataset.org)", "license": "COCO annotations CC-BY-4.0; images Flickr CC licenses per-image; images not committed",
                                     "n_selected_images": 120, "selection": "deterministic seed 404, images with >=2 GT annotations excluding id%97==0, sorted by image_id",
                                     "raw_images_committed": False, "note": "COCO-pretrained models evaluated on held-out COCO val subset: in-domain real-image benchmark, not unseen-domain"},
             "public_domain_books": {"source": "data_raw/botchan.txt, kokoro.txt (Natsume Soseki, public domain; Project Gutenberg/Aozora-derived, copied from Stage1 data_raw)", "license": "public domain",
                                     "chars_raw": {"botchan.txt": (STAGE4 / "data_raw" / "botchan.txt").stat().st_size, "kokoro.txt": (STAGE4 / "data_raw" / "kokoro.txt").stat().st_size},
                                     "used_for": "real-book long-term memory 90/180/365/730d benchmark + auto-extracted causal-connective probe"}},
         "reused_reference_datasets_not_real_new": {
             "stage2_independent_pilot": {"n_records": 297, "n_queries": 272, "note": "public exploratory pilot, reused only for Phase-0 reproduction audit"},
             "stage3_dev_worlds": {"works": 32, "genres": 16, "note": "SYNTHETIC, not used as real-world evidence in Stage 4"},
             "stage3_teacher_v2_labels": {"n": 500, "note": "model-generated teacher labels reused for Stage-4 distillation reanalysis; not human gold"}},
         "leakage_audit": {
             "fleurs_stage3_overlap_clips": len(st3_clips & (fw | fq)),
             "fleurs_whisper_qwen_overlap": len(fw & fq),
             "esc50_train_test": "official folds 1-3 train vs 4-5 test; zero-shot uses no labels",
             "coco_pretrained_note": "YOLOS/DETR were pretrained on COCO train2017; val2017 subset is held out from training but same dataset/domain",
             "books_not_in_stage2_or_stage3_eval": True,
             "raw_restricted_media_committed": False,
             "notes": ["No sealed test/answers/private Astra materials accessed.", "Auto-generated real-book queries are verifiable string/keyword/order probes, not human-written comprehension gold.",
                       "FLEURS whisper selection includes 2 clips also present in the Stage-3 10-clip Qwen subset; Qwen10 selection is disjoint from Stage 3."]}}
    (STAGE4 / "DATASET_MANIFEST.json").write_text(json.dumps(m, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(m["leakage_audit"], ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
