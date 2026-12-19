#!/usr/bin/env python3
"""Build the text-only event-context QA job for Colab from converted event files.

For each selected video (public LvB subset + dev films) and its questions, create items for:
  - events_single   : Narrative Event Profile v1 JSONL from single-pass teacher extraction
  - events_chunked  : Narrative Event Profile v1 JSONL from 5-min chunked extraction
  - subtitles       : raw subtitle/transcript baseline (empty text marked unavailable)
Also computes local deterministic answer-word coverage proxies (NOT accuracy).
"""
import argparse
import json
import re
from pathlib import Path

STOP = set("""the a an and or but to of in on at for with by from is are was were be been being it its this that these those as he she they his her their him them then than after before into over while when where who which will would can could has have had not no so up out about there here do does did what which who whom whose why how many much does name""".split())


def content_words(s):
    return {w for w in re.findall(r"[a-z0-9]+", str(s).lower()) if len(w) >= 3 and w not in STOP}


def load_selected(manifest_path, video_ids):
    m = json.loads(Path(manifest_path).read_text(encoding="utf-8"))
    out = []
    for bucket, items in m["buckets"].items():
        for it in items:
            if it["video_id"] in video_ids:
                for q in it["questions"]:
                    out.append({
                        "dataset": "lvb", "video_id": it["video_id"], "bucket": bucket, "duration_s": it["duration_s"],
                        "question_id": q["question_id"], "question": q["question"], "candidates": q["candidates"],
                        "correct_choice": q["correct_choice"], "correct_text": q["correct_text"],
                        "question_category": q["question_category"], "ability_proxy": q["ability_proxy"],
                    })
    return out


def load_dev(dev_path, film_ids):
    d = json.loads(Path(dev_path).read_text(encoding="utf-8"))
    out = []
    for film in d["films"]:
        if film["film_id"] not in film_ids:
            continue
        for q in film["questions"]:
            out.append({
                "dataset": "dev", "video_id": film["film_id"], "bucket": film["bucket"], "duration_s": film["duration_s"],
                "question_id": q["question_id"], "question": q["question"], "candidates": q["candidates"],
                "correct_choice": q["correct_choice"], "correct_text": q["candidates"][q["correct_choice"]],
                "question_category": "dev_narrative", "ability_proxy": q["ability"],
            })
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--events-raw", required=True, help="events_{job_id}.json raw from Colab (contains subtitle_text)")
    ap.add_argument("--conv-dir", required=True, help="converted event directory from convert_teacher_events.py")
    ap.add_argument("--lvb-manifest", required=True)
    ap.add_argument("--dev-suite", required=True)
    ap.add_argument("--out", required=True)
    ap.add_argument("--summary-out", default="")
    args = ap.parse_args()
    raw = json.loads(Path(args.events_raw).read_text(encoding="utf-8-sig"))
    conv_dir = Path(args.conv_dir)
    lvb_ids = {it["video_id"] for it in raw["items"] if it["dataset"] == "lvb"}
    dev_ids = {it["video_id"] for it in raw["items"] if it["dataset"] == "dev"}
    qs = load_selected(args.lvb_manifest, lvb_ids) + load_dev(args.dev_suite, dev_ids)
    events_raw_by = {(it["video_id"], it["dataset"]): it for it in raw["items"]}
    job = {
        "job_id": "evqa_" + raw.get("job_id", "x"),
        "model": raw["model"]["tag"],
        "prompt_version": "evq1",
        "items": [],
    }
    local_rows = []
    for q in qs:
        key = (q["video_id"], q["dataset"])
        raw_item = events_raw_by.get(key, {})
        for ctx_kind, fname in (("events_single", "narrative_single"), ("events_chunked", "narrative_chunked")):
            p = conv_dir / f"{q['video_id']}__{fname.split('_', 1)[1]}.narrative.jsonl"
            if not p.exists():
                continue
            ctx = p.read_text(encoding="utf-8").strip()
            n_events = sum(1 for ln in ctx.split("\n") if ln.strip())
            job["items"].append({
                **q, "context_kind": ctx_kind, "context_text": ctx, "n_events": n_events,
                "context_chars": len(ctx),
            })
        subs = (raw_item.get("subtitle_text") or "").strip()
        if subs:
            job["items"].append({
                **q, "context_kind": "subtitles", "context_text": subs, "n_events": None,
                "context_chars": len(subs),
            })
        # local proxy coverage metrics per context
        cw = content_words(q["question"] + " " + q["correct_text"])
        for ctx_kind, ctx in (("events_single", (conv_dir / f"{q['video_id']}__single.compact.txt").read_text(encoding="utf-8") if (conv_dir / f"{q['video_id']}__single.compact.txt").exists() else ""),
                              ("events_chunked", (conv_dir / f"{q['video_id']}__chunked.compact.txt").read_text(encoding="utf-8") if (conv_dir / f"{q['video_id']}__chunked.compact.txt").exists() else ""),
                              ("subtitles", subs)):
            ctx_words = content_words(ctx)
            hit = len(cw & ctx_words)
            local_rows.append({
                "video_id": q["video_id"], "dataset": q["dataset"], "question_id": q["question_id"],
                "ability_proxy": q["ability_proxy"], "context_kind": ctx_kind,
                "n_questions_words": len(cw), "answer_question_word_hit": hit,
                "word_coverage": round(hit / max(1, len(cw)), 4),
                "context_chars": len(ctx),
            })
    Path(args.out).parent.mkdir(parents=True, exist_ok=True)
    Path(args.out).write_text(json.dumps(job, ensure_ascii=False, indent=2), encoding="utf-8")
    summary = {
        "schema": "engawa-event-qa-prep-v1",
        "n_questions": len(qs),
        "n_job_items": len(job["items"]),
        "by_context_kind": {},
        "local_word_coverage_proxy": {},
    }
    for item in job["items"]:
        k = item["context_kind"]
        d = summary["by_context_kind"].setdefault(k, {"n": 0, "mean_context_chars": 0, "mean_n_events": 0})
        d["n"] += 1
        d["mean_context_chars"] += item["context_chars"]
        d["mean_n_events"] += item["n_events"] or 0
    for d in summary["by_context_kind"].values():
        d["mean_context_chars"] = round(d["mean_context_chars"] / max(1, d["n"]), 1)
        d["mean_n_events"] = round(d["mean_n_events"] / max(1, d["n"]), 1)
    for r in local_rows:
        k = r["context_kind"]
        d = summary["local_word_coverage_proxy"].setdefault(k, {"n": 0, "sum_cov": 0.0, "sum_chars": 0})
        d["n"] += 1
        d["sum_cov"] += r["word_coverage"]
        d["sum_chars"] += r["context_chars"]
    for k, d in summary["local_word_coverage_proxy"].items():
        summary["local_word_coverage_proxy"][k] = {
            "n": d["n"], "mean_word_coverage": round(d["sum_cov"] / max(1, d["n"]), 4),
            "mean_context_chars": round(d["sum_chars"] / max(1, d["n"]), 1),
        }
    summary["per_item"] = local_rows
    if args.summary_out:
        Path(args.summary_out).parent.mkdir(parents=True, exist_ok=True)
        Path(args.summary_out).write_text(json.dumps(summary, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps({k: summary[k] for k in ("n_questions", "n_job_items", "by_context_kind", "local_word_coverage_proxy")}, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
