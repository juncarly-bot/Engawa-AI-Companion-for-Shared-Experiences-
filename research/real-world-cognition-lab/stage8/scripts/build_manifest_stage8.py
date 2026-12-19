#!/usr/bin/env python3
"""Build DATASET_MANIFEST.json for Stage 8 from Phase-1 acquisition metadata (results/data/*) and Stage7 audit."""
import csv, hashlib, json
from pathlib import Path
S8 = Path(__file__).resolve().parents[1]
DATA = S8 / "results" / "data"; RES = S8 / "results"
def load(p, default=None):
    try: return json.loads(Path(p).read_text(encoding="utf-8"))
    except Exception: return default
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
vm = load(DATA / "videos_meta.json", {}); gm = load(DATA / "games_meta.json", {}); qa = load(DATA / "qa520_manifest.json", {}); fsd = load(DATA / "fsd50k_summary.json", {})
audit = load(RES / "phase0_audit_stage8.json", {})
man = {"schema": "engawa-stage8-dataset-manifest-v1", "stage": 8, "date": "2026-12-19", "branch": "research/active-perception-stage8",
       "base": {"stage7_commit": "3c7b11402918d754f870baec31c1290b8d9d4330", "long_video_lab_commit": "669436f50eaf28488fe5e989f98cbc404ee7902d", "episodic_memory_commit": "49727d0", "personality_lab_commit": "251edd1"},
       "raw_media_committed": False, "raw_media_note": "All raw video/audio live only in ephemeral Colab /content/s8_work. Repository stores metadata, SHA256 lists, derived features/weights/metrics/fixtures only.",
       "external_paid_api": False, "astra_sealed_data_accessed": False}
# films / videos
films = []
if vm:
    for k, v in vm.get("videos", {}).items():
        films.append({"key": k, "title": v.get("title"), "domain": v.get("domain"), "url": v.get("url"), "page": v.get("page"), "license": v.get("license"), "sha256": v.get("sha256"), "bytes": v.get("bytes"), "duration_s": v.get("duration_s"), "has_audio": v.get("has_audio"), "downloaded": v.get("downloaded"), "stage7_usage": v.get("used_in_stage7")})
    man["real_videos"] = {"summary": vm.get("summary"), "works": films}
# games
games = []
if gm:
    for k, v in gm.get("videos", {}).items():
        games.append({"key": k, "game": v.get("game"), "title": v.get("title"), "url": v.get("url"), "page": v.get("page"), "license_short": v.get("license_short"), "artist": v.get("artist"), "sha256": v.get("sha256"), "bytes": v.get("bytes"), "duration_s": v.get("duration_s"), "downloaded": v.get("downloaded"), "stage7_split": v.get("split_s7")})
    man["real_games"] = {"summary": gm.get("summary"), "videos": games}
# QA-520
if qa:
    man["semantic_qa_520"] = {k: qa.get(k) for k in ["schema", "source", "dataset_url", "mirror_annotation", "subtitle_mirror", "selection_rule", "n_questions", "n_videos", "n_videos_with_subtitles", "total_video_bytes", "by_duration_group", "excluded_long_video_lab_ids"]}
    man["semantic_qa_520"]["annotation_file"] = "results/data/qa520_questions.json"
    man["semantic_qa_520"]["manifest_file"] = "results/data/qa520_manifest.json"
# FSD50K
if fsd:
    man["fsd50k_subset"] = {k: fsd.get(k) for k in ["dataset", "source", "total_dataset_clips", "license_counts_full", "downloaded_commercial_friendly_only", "selected", "downloaded_ok", "failed", "total_bytes", "total_duration_h", "class_coverage_selected", "note"]}
    man["fsd50k_subset"]["per_clip_manifest"] = "results/data/fsd50k_selected_manifest.csv (split,fname,labels,mids,license,bytes,sr,duration_s,sha256,url)"
    p = DATA / "fsd50k_selected_manifest.csv"
    if p.exists():
        rows = list(csv.DictReader(p.open(encoding="utf-8")))
        man["fsd50k_subset"]["manifest_rows"] = len(rows); man["fsd50k_subset"]["manifest_sha256"] = sha256_file(p)
        lic = {}
        for r in rows: lic[r["license"]] = lic.get(r["license"], 0) + 1
        man["fsd50k_subset"]["selected_license_counts"] = lic
# VMME fusion
vmf = load(RES / "longvideo_prep" / "vmme_fusion_questions.json")
if vmf:
    man["vmme_fusion_subset"] = {"schema": vmf.get("schema"), "source": vmf.get("source"), "selection_rule": vmf.get("selection_rule"), "n_videos": vmf.get("n_videos"), "n_questions": vmf.get("n_questions"), "license": "Video-MME public evaluation set (research use)"}
    vids = []
    for v in vmf.get("videos", []): vids.append({"videoID": v.get("videoID"), "duration_s": v.get("duration_s"), "domain": v.get("domain"), "duration_cat": v.get("duration_cat"), "sha256": v.get("sha256"), "bytes": v.get("bytes"), "has_audio": v.get("has_audio")})
    man["vmme_fusion_subset"]["videos"] = vids
# ESC-50 / FLEURS / TOS srt / etc reference
man["reference_datasets"] = [
    {"name": "ESC-50", "url": "https://github.com/karoldvl/ESC-50", "license": "CC BY-NC 4.0 (non-commercial research only)", "purpose": "Stage7-comparable audio evaluation & frame-distillation training (2000 real clips, 50 classes)"},
    {"name": "FLEURS test split", "url": "https://huggingface.co/datasets/google/fleurs", "license": "CC-BY-4.0", "purpose": "ASR re-evaluation: 64 new clips/lang disjoint from Stage7 (ja/en/zh), BGM and real FSD noise mixtures"},
    {"name": "Tears of Steel official SRT", "url": "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt", "license": "CC-BY-3.0 (Blender Foundation)", "purpose": "Film audio ASR evaluation + narrative suite subtitles"},
    {"name": "Night of the Living Dead ASR SRT (archive.org)", "url": "https://archive.org/download/night_of_the_living_dead_dvd/Night.asr.srt", "license": "Public domain film; SRT is machine-ASR generated (not human-verified transcript)", "purpose": "Narrative suite subtitles + teacher event extraction subtitles"},
    {"name": "MOT17 (FRCNN)", "url": "https://huggingface.co/datasets/Lekim89/MOT17", "license": "MOT17 research/non-commercial only", "purpose": "Tracking/ReID (train 02,04,05,09; dev 10,13; independent test 11)"},
    {"name": "LongVideoBench validation", "url": "https://huggingface.co/datasets/longvideobench/LongVideoBench", "license": "CC-BY-NC-SA-4.0 research/non-commercial", "purpose": "QA-520 semantic long-video QA and teacher event extraction (mirrors Jialuo21/LongVideoBench, lccshunli/LongVideoBench subtitles.tar)"},
    {"name": "Video-MME public eval", "url": "https://huggingface.co/datasets/lmms-eval/Video-MME", "license": "research use (public evaluation set)", "purpose": "Audio-capable fusion subset (15 videos / 45 questions actually acquired with audio+SRT; mirror vid-modeling/videomme)"},
    {"name": "FSD50K", "url": "https://zenodo.org/records/4060432", "license": "Per-clip CC0 / CC-BY 3.0 / CC-BY-NC 3.0 / Sampling+ (only CC0 & CC-BY 3.0 downloaded)", "purpose": "5,576 real recorded clips, 200-class multi-label audio training/eval + per-clip license manifest"},
    {"name": "Wikimedia Commons gameplay videos", "url": "https://commons.wikimedia.org/", "license": "Per-file GPL / CC BY 3.0 / CC BY-SA 3.0-4.0 / Public Domain (recorded via API extmetadata)", "purpose": "Real game screen understanding (11 titles, 13 videos)"},
]
# derived / constructed benchmarks
man["derived_benchmarks"] = [
    {"name": "Stage8 controlled visual events (S7 protocol + extended)", "file": "results/visual/visual_results.json", "type": "programmatic overlays/motions on real film frames (synthetic animation events, NOT human GT)", "n_clips": (load(RES / "visual" / "visual_results.json", {}) or {}).get("artifacts", {}).get("n_clips"), "clip_counts": (load(RES / "visual" / "visual_results.json", {}) or {}).get("artifacts", {}).get("clip_counts"), "important_types": 8, "benign_types": 9},
    {"name": "Stage8 multimodal fusion simulation", "file": "results/fusion/fusion_sim_s8.json", "type": "constructed simulation from real per-modality model outputs (not human multimodal GT)"},
    {"name": "Stage8 integrated instrumented timelines", "file": "results/integrated/integrated_s8.json", "type": "real films + injected controlled visual/audio events (instrumented benchmark; injected events are exact GT for injected events only)"},
    {"name": "Stage8 narrative suite (AI-authored)", "file": "results/teacher/narrative_s8.json", "type": "AI-authored questions on famous public films; NOT human GT; contamination controls included"},
    {"name": "Stage8 teacher structured events", "file": "results/teacher/teacher_events_s8.json", "type": "Qwen3-VL-4B generated events (model output, not human GT); human-review candidates CSV separated"},
    {"name": "Stage8 relation review candidates", "file": "results/tracking/relation_review_candidates.csv", "type": "heuristic scene-graph geometric relations; pending human review (no relation GT)"},
]
man["stage7_audit"] = {"sha256_verified_files": 157, "sha256_entries": 157, "phase0_audit_file": "results/phase0_audit_stage8.json", "long_video_lab_sha256_verified": 136, "long_video_commit": "669436f50eaf28488fe5e989f98cbc404ee7902d"}
man["leakage_controls"] = {"stage8_new_films": ["sintel", "spring", "cosmos", "spritefright", "agent327"], "extra_domain_eval": ["sita", "night", "hgf"], "visual_train_films": ["bbb", "tos"], "visual_calibration_film": ["ed"], "reid_train_sequences": ["02", "04", "05", "09"], "tracking_dev_sequences": ["10", "13"], "tracking_independent_test": ["11"], "qa520_excluded_long_video_lab_ids": 15, "flEURS_disjoint_from_stage7": True, "fsd50k_official_dev_eval_split": "uploader-disjoint official split (train dev subset / test eval subset)"}
(S8 / "DATASET_MANIFEST.json").write_text(json.dumps(man, ensure_ascii=False, indent=2), encoding="utf-8")
print("manifest written", (S8 / "DATASET_MANIFEST.json").stat().st_size, "bytes; videos", len(films), "games", len(games))
