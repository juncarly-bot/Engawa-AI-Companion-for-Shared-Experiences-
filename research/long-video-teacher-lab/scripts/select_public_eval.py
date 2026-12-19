#!/usr/bin/env python3
"""Deterministically select the LongVideoBench validation subset used by the
long-video teacher lab.

The videos/subtitles are NOT committed. This script records identifiers, QA
annotations, and source URLs so GPU workers can fetch media ephemerally.
Run locally (CPU only):
    python scripts/select_public_eval.py
Optional env/args:
    --lvb-val PATH    use a cached lvb_val.json
    --out PATH        output manifest path
"""
import argparse
import hashlib
import json
import os
import urllib.request
from collections import Counter

LVB_VAL_URL = "https://huggingface.co/datasets/Jialuo21/LongVideoBench/resolve/main/lvb_val.json"
VIDEO_BASE = "https://huggingface.co/datasets/Jialuo21/LongVideoBench/resolve/main/videos"
SUBTITLE_TAR_URL = "https://huggingface.co/datasets/lccshunli/LongVideoBench/resolve/main/subtitles.tar"

# 5 videos per duration bucket, 2-3 questions each => 40 questions total.
# Selection criteria: duration in bucket, small download size (tree listing),
# distinct LongVideoBench question_category and topic diversity, and a mix of
# L1-Perception / L2-Relation levels. Held-out: never used to tune prompts.
SELECTED = {
    "5min": ["60-ADf8OL9A", "TFbGLEZ4qt0", "JIoE18JYGcM", "9m4wi5gPdHg", "HAED3riiZkw"],
    "15min": ["JLBsG65WoVU", "T15Kv6dtYO0", "_Y1pW77M3Pg", "GuEptwLiAvs", "E7FSg22MdKE"],
    "30min": ["IGmuaY1jB1w", "QPth_xqBXGY", "51dUUxFOjDE", "LfUsGv-ESbc", "61SYvhojGvg"],
}

# Transparent proxy mapping from LongVideoBench relation codes to the six
# Engawa ability families. LongVideoBench has no explicit foreshadowing or
# prediction labels; those two are covered only by the dev narrative suite.
CATEGORY_TO_ABILITY = {
    "S2A": "person",       # attribute of a described person/subject
    "S2E": "person",       # action/event of a described person
    "T2A": "person",       # attribute when subtitle mentions something
    "SOS": "person",       # where else a described person/artwork appears
    "TOS": "person",       # subtitle co-occurring with a described person
    "SSS": "scene_past",   # correct scene/event sequence
    "SAA": "scene_causal", # change after an action/event
    "TAA": "scene",        # text/attribute change in scene
    "T2O": "scene",        # object at subtitle time
    "T2E": "scene",        # action/event at subtitle time
    "S2O": "scene",        # other objects in scene
    "O2E": "scene",        # action in described scene
    "O3O": "scene",        # compare two described entities/scenes
    "T3O": "past_causal",  # object after/before subtitle event
    "T3E": "past_causal",  # event after/before subtitle event
    "E3E": "past_causal",  # event after/before described event
    "E2O": "scene",        # object after/with described event
}


def fetch(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "engawa-long-video-lab/1.0"})
    with urllib.request.urlopen(req, timeout=120) as r:
        return r.read()


def main() -> None:
    ap = argparse.ArgumentParser()
    ap.add_argument("--lvb-val", default="")
    ap.add_argument("--out", default="")
    args = ap.parse_args()
    here = os.path.dirname(os.path.abspath(__file__))
    out = args.out or os.path.join(here, "..", "data", "public_eval_manifest.json")
    if args.lvb_val:
        raw = open(args.lvb_val, "rb").read()
    else:
        raw = fetch(LVB_VAL_URL)
    lvb = json.loads(raw.decode("utf-8"))
    by_vid = {}
    for x in lvb:
        by_vid.setdefault(x["video_id"], []).append(x)

    manifest = {
        "schema": "engawa-long-video-public-eval-v1",
        "dataset": "LongVideoBench validation subset (public, CC-BY-NC-SA-4.0, research/non-commercial)",
        "dataset_url": "https://huggingface.co/datasets/longvideobench/LongVideoBench",
        "annotation_mirror": LVB_VAL_URL,
        "video_mirror": "https://huggingface.co/datasets/Jialuo21/LongVideoBench",
        "subtitle_tar_url": SUBTITLE_TAR_URL,
        "annotation_sha256": hashlib.sha256(raw).hexdigest(),
        "selection_rule": "5 videos per 5/15/30-min bucket; small files; diverse question_category/topic; held out from prompt tuning",
        "category_to_ability_proxy": CATEGORY_TO_ABILITY,
        "buckets": {},
    }
    total_q = 0
    for bucket, vids in SELECTED.items():
        items = []
        for vid in vids:
            qs = by_vid.get(vid)
            if not qs:
                raise SystemExit(f"missing video_id {vid}")
            dur = float(qs[0]["duration"])
            questions = []
            for q in qs:
                cc = int(q["correct_choice"])
                cands = list(q["candidates"])
                if not (0 <= cc < len(cands)):
                    raise SystemExit(f"bad correct_choice for {q['id']}")
                questions.append({
                    "question_id": q["id"],
                    "question": q["question"],
                    "question_wo_referring_query": q.get("question_wo_referring_query", ""),
                    "candidates": cands,
                    "correct_choice": cc,
                    "correct_text": cands[cc],
                    "question_category": q["question_category"],
                    "ability_proxy": CATEGORY_TO_ABILITY.get(q["question_category"], "other"),
                    "level": q.get("level", ""),
                    "type": q.get("type", ""),
                    "subtitle_positions": q.get("position", []),
                })
            total_q += len(questions)
            items.append({
                "video_id": vid,
                "bucket": bucket,
                "duration_s": dur,
                "duration_group": qs[0].get("duration_group"),
                "topic_category": qs[0].get("topic_category"),
                "question_categories": sorted(set(q["question_category"] for q in qs)),
                "levels": sorted(set(q.get("level", "") for q in qs)),
                "video_path": qs[0].get("video_path", f"{vid}.mp4"),
                "subtitle_path": f"subtitles/{vid}_en.json",
                "subtitle_in_tar": f"subtitles/{qs[0].get('subtitle_path', vid + '_en.json')}",
                "video_url": f"{VIDEO_BASE}/{vid}.mp4",
                "questions": questions,
            })
        manifest["buckets"][bucket] = items

    n_videos = sum(len(v) for v in manifest["buckets"].values())
    manifest["summary"] = {
        "n_videos": n_videos,
        "n_questions": total_q,
        "questions_per_bucket": {b: sum(len(v["questions"]) for v in items) for b, items in manifest["buckets"].items()},
        "question_categories": dict(Counter(q["question_category"] for items in manifest["buckets"].values() for v in items for q in v["questions"])),
        "levels": dict(Counter(q["level"] for items in manifest["buckets"].values() for v in items for q in v["questions"])),
        "ability_proxy": dict(Counter(q["ability_proxy"] for items in manifest["buckets"].values() for v in items for q in v["questions"])),
    }
    os.makedirs(os.path.dirname(os.path.abspath(out)), exist_ok=True)
    with open(out, "w", encoding="utf-8", newline="\n") as f:
        json.dump(manifest, f, ensure_ascii=False, indent=2)
        f.write("\n")
    print(json.dumps(manifest["summary"], ensure_ascii=False, indent=2))
    print("wrote", os.path.abspath(out))


if __name__ == "__main__":
    main()
