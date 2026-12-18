"""Build Stage-5 DATASET_MANIFEST.json from actual results and metadata."""
from __future__ import annotations
import hashlib, json
from pathlib import Path

HERE = Path(__file__).resolve().parent
STAGE5 = HERE.parents[0]
STAGE4 = STAGE5.parents[0] / "stage4"
STAGE3 = STAGE5.parents[1] / "continuous-cognition-lab" / "stage3"
R = STAGE5 / "results"


def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def load(n, d=None):
    p = R / n
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else d


def main():
    media = load("media_info.json", {}); track = load("tracking_metrics.json", {}); mg = load("mini_gt_eval.json", {})
    hashes = track.get("media_hashes", {})
    films = {}
    for k, v in media.get("films", {}).items():
        films[k] = {**{kk: v.get(kk) for kk in ("title", "url", "license", "type", "duration_s", "fps", "width", "height", "wav_bytes")},
                    "sha256": hashes.get(k, {}).get("sha256"), "bytes": hashes.get(k, {}).get("bytes", None), "raw_media_committed": False,
                    "commercial_use": "allowed_with_attribution (CC-BY 2.5/3.0)"}
    m = {"suite": "Engawa Stage 5 Integrated Real-World Pipeline", "base_commit": "c40e1ae280a907b152b901c23eda1f1d2bd9ccea", "branch": "research/integrated-real-world-stage5",
         "real_media_mini_gt": {"n_films": len(films), "total_duration_s": round(sum(v.get("duration_s", 0) or 0 for v in films.values()), 1), "films": films,
                                "raw_media_committed": False, "human_verified_annotations": 0,
                                "annotation_types": ["ffmpeg scene reference cuts (machine-assisted)", "Silero VAD speech segments/fraction", "CLAP tag summary (no film GT)",
                                                     "YOLOS/CLIP tracking proxy (machine-assisted pseudo-GT)", "auto-generated answerable+reject QA"],
                                "qa_counts": mg.get("query_counts", {})},
         "reused_real_datasets_stage4": {
             "fleurs_ja_dev_audio": {"n_whisper_clips": 40, "source": "google/fleurs ja_jp dev", "license": "CC-BY-4.0", "raw_audio_committed": False,
                                     "descriptor_sha256": sha(STAGE4 / "data" / "fleurs_whisper_40.json")},
             "esc50_audio_events": {"n_clips": 2000, "n_classes": 50, "license": "CC BY-NC 4.0 (non-commercial)", "raw_audio_committed": False,
                                    "metadata_sha256_stage4": sha(STAGE4 / "data" / "esc50_meta.csv") if (STAGE4 / "data" / "esc50_meta.csv").exists() else None},
             "public_domain_books": {"botchan.txt_sha256": sha(STAGE4 / "data_raw" / "botchan.txt"), "kokoro.txt_sha256": sha(STAGE4 / "data_raw" / "kokoro.txt"),
                                     "license": "public domain", "used_for": "memory update/similar-confusion/rejection + real-book 730d audit"}},
         "teacher_distillation_data": {"stage3_teacher_v2_labels": {"n": 500, "source": "Stage3 Qwen3-VL-8B generated", "human_gold": False,
                                                                   "sha256": sha(STAGE3 / "gpu" / "outputs" / "stage3_teacher_labels_v2.jsonl") if (STAGE3 / "gpu" / "outputs" / "stage3_teacher_labels_v2.jsonl").exists() else None},
                                       "expansion": "stopped (not expanded beyond 500)", "lowdim_features": "30 structural features; weights frozen as auxiliary"},
         "leakage_audit": {"raw_media_committed": False, "sealed_astra_accessed": False, "stage3_independent_submission_modified": False,
                           "human_gold": "none; all mini-GT labels machine-assisted; review template provided",
                           "notes": ["ffmpeg scene cut reference is machine-assisted and derived from same video signal family as tested detectors (not independent human GT).",
                                     "Tracking proxy-GT uses high-confidence YOLOS detections + Hungarian(IoU+CLIP): detector-dependent, NOT human tracking GT.",
                                     "Mini-GT QA/reject queries are auto-generated from derived cut/VAD/CLAP records; reject fraction 25.6% (30/117).",
                                     "Memory update/correction records are constructed templates over real-book tokens.",
                                     "FLEURS/ESC-50 audio not committed; films (CC-BY) not committed."]}}
    (STAGE5 / "DATASET_MANIFEST.json").write_text(json.dumps(m, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(m["leakage_audit"], ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
