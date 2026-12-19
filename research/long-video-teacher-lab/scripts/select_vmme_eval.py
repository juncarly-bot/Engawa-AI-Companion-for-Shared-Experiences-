#!/usr/bin/env python3
"""Select the audio-capable Video-MME public evaluation subset (5/15/30-min buckets).

Why: the public LongVideoBench mirror files used in this lab have no audio track, so
the audio-event channel ablation needs a public dataset whose videos retain audio.
Video-MME (LMUData/Video-MME, research use) mirror `vid-modeling/videome` provides
individual MP4s (with AAC audio), SRT subtitles, and 3 questions per video.

Deterministic selection (durations probed on 2026-12-19 via ffprobe on the mirror URLs):
  5min bucket  (270-390s): 5 videos
  15min bucket (660-1080s, 11-18 min, 2 videos at 14.7 min + 3 nearby): 5 videos
  30min bucket (1500-2100s): 5 videos
Total 15 videos x 3 questions = 45 questions.

Requires pandas+pyarrow to read the parquet annotations (locally via uv):
  uv run --with pandas --with pyarrow python scripts/select_vmme_eval.py \
      --annotations-parquet /path/to/videomme_test.parquet
The generated manifest is committed, so reproduction of GPU experiments only needs the manifest.
"""
import argparse
import json
import os
import re

VIDEO_BASE = "https://huggingface.co/datasets/vid-modeling/videomme/resolve/main/data/{vid}.mp4"
SUBTITLE_BASE = "https://huggingface.co/datasets/vid-modeling/videomme/resolve/main/subtitle/{vid}.srt"

SELECTED = {
    "5min": [
        ("7fnVcXfPe5c", 276.1), ("V6ui161NyTg", 356.1), ("s_TGkDcjBqI", 309.3),
        ("e-P5IFTqB98", 355.9), ("r-ySDrO4uf4", 353.6),
    ],
    "15min": [
        ("sf4qRY3h_eo", 881.5), ("MZdvZBy1bE8", 879.3), ("ZCFkWDdmXG8", 1053.7),
        ("QopYbLq-zIQ", 773.6), ("hjNX33W-99I", 668.6),
    ],
    "30min": [
        ("lAgwMGRvJrM", 1803.0), ("H8fGd3fCJbg", 1805.0), ("eqJPDJr_irE", 1996.3),
        ("P69idA8JO98", 2002.4), ("5LU_XY0z2ZY", 1955.9),
    ],
}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--annotations-parquet", required=True)
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    import pandas as pd
    df = pd.read_parquet(args.annotations_parquet)
    here = os.path.dirname(os.path.abspath(__file__))
    out = args.out or os.path.join(here, "..", "data", "vmme_public_manifest.json")
    manifest = {
        "schema": "engawa-long-video-public-eval-vmme-v1",
        "dataset": "Video-MME (public evaluation; 900 YouTube videos, 3 questions/video; research use via vid-modeling/videomme mirror)",
        "dataset_url": "https://huggingface.co/datasets/lmms-eval/Video-MME",
        "video_mirror": "https://huggingface.co/datasets/vid-modeling/videomme",
        "subtitle_mirror": "https://huggingface.co/datasets/vid-modeling/videomme/tree/main/subtitle",
        "selection_rule": "15 videos (5 per 5/15/30-min bucket), 3 questions each; all probed to contain AAC audio + H.264 video; held-out from prompt tuning",
        "duration_probe": "ffprobe on mirror URLs, 2026-12-19; 15min bucket spans 11.1-17.6 min (two videos at ~14.7 min)",
        "buckets": {},
    }
    total_q = 0
    for bucket, items in SELECTED.items():
        bucket_items = []
        for vid, dur in items:
            rows = df[df["videoID"] == vid]
            if len(rows) == 0:
                raise SystemExit(f"missing videoID {vid}")
            dur_cat = str(rows.iloc[0]["duration"])
            qs = []
            for _, r in rows.iterrows():
                opts = list(r["options"])
                cleaned = [re.sub(r"^[A-D][\.\):]\s*", "", str(o)).strip() for o in opts]
                ans = str(r["answer"]).strip().upper()
                ans_idx = ord(ans[0]) - 65
                if not (0 <= ans_idx < len(cleaned)):
                    raise SystemExit(f"bad answer {ans} for {r['question_id']}")
                qs.append({
                    "question_id": str(r["question_id"]),
                    "question": str(r["question"]),
                    "candidates": cleaned,
                    "correct_choice": ans_idx,
                    "correct_text": cleaned[ans_idx],
                    "question_category": str(r["task_type"]),
                    "ability_proxy": _map_task(str(r["task_type"])),
                    "level": "vmme_" + dur_cat,
                    "domain": str(r["domain"]),
                    "sub_category": str(r["sub_category"]),
                })
            total_q += len(qs)
            bucket_items.append({
                "video_id": vid, "bucket": bucket, "duration_s": float(dur),
                "duration_category": dur_cat, "video_url": VIDEO_BASE.format(vid=vid),
                "subtitle_url": SUBTITLE_BASE.format(vid=vid),
                "subtitle_path": f"subtitle/{vid}.srt",
                "domain": str(rows.iloc[0]["domain"]), "sub_category": str(rows.iloc[0]["sub_category"]),
                "question_categories": sorted(set(q["question_category"] for q in qs)),
                "questions": qs,
            })
        manifest["buckets"][bucket] = bucket_items
    from collections import Counter
    manifest["summary"] = {
        "n_videos": sum(len(v) for v in manifest["buckets"].values()),
        "n_questions": total_q,
        "questions_per_bucket": {b: sum(len(v["questions"]) for v in items) for b, items in manifest["buckets"].items()},
        "question_categories": dict(Counter(q["question_category"] for items in manifest["buckets"].values() for v in items for q in v["questions"])),
        "ability_proxy": dict(Counter(q["ability_proxy"] for items in manifest["buckets"].values() for v in items for q in v["questions"])),
    }
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps(manifest["summary"], ensure_ascii=False, indent=2))
    print("wrote", out)


def _map_task(task):
    t = task.lower()
    if "action reasoning" in t or "temporal reasoning" in t:
        return "causal_past_proxy"
    if "information synopsis" in t:
        return "scene_past_proxy"
    if "action recognition" in t or "attribute" in t:
        return "person_scene_proxy"
    if "object" in t or "spatial" in t or "ocr" in t or "counting" in t:
        return "scene_proxy"
    return "other"


if __name__ == "__main__":
    main()
