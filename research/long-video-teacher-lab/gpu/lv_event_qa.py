"""Text-only QA over structured events vs raw transcript (consumer proxy).

Reads /content/lv_event_qa_job.json:
  {"job_id": "...", "model": "qwen3_4b", "prompt_version": "evq1",
   "items": [{"video_id":..., "question_id":..., "question":..., "candidates":[...],
              "correct_choice":..., "context_text": "...", "context_kind": "events_single|events_chunked|events_compact|subtitles"}]}
Writes resumable /content/lv_out/eventqa_{job_id}.json.
No images are passed: this tests whether the structured event context (or raw
subtitles baseline) preserves the information needed to answer.
"""
import json
import os
import time
from pathlib import Path

import torch

from lv_core import LVModel, MODEL_REGISTRY, parse_choice, log

OUT = Path("/content/lv_out")
OUT.mkdir(exist_ok=True)


def build_prompt(it):
    kind = it["context_kind"]
    ctx = it["context_text"]
    letters = [chr(65 + i) for i in range(len(it["candidates"]))]
    if kind == "subtitles":
        header = "You are given the full transcript/subtitles of a video.\n"
        body = "Transcript/subtitles:\n" + ctx + "\n"
    else:
        header = ("You are given structured event records extracted from a video by a teacher model. "
                  "Each JSON line is one event with media_ms (start time in milliseconds), event_type, state, confidence, entity_ids and attributes.text; "
                  "attributes.links may point to related event_ids. Events with state=inferred are hypotheses, not observed facts.\n")
        body = "Structured events (JSON Lines):\n" + ctx + "\n"
    q = "\nQuestion: " + it["question"] + "\nOptions:\n"
    for i, c in enumerate(it["candidates"]):
        q += f"{letters[i]}. {c}\n"
    q += "\nAnswer with only the single letter (" + ", ".join(letters) + ") of the correct option."
    return [{"kind": "text", "text": header + body + q}], ctx


def main():
    job = json.loads(Path("/content/lv_event_qa_job.json").read_text(encoding="utf-8"))
    job_id = job["job_id"]
    out_path = OUT / f"eventqa_{job_id}.json"
    result = {
        "schema": "engawa-long-video-eventqa-v1",
        "job_id": job_id,
        "model": {"tag": job["model"], **MODEL_REGISTRY.get(job["model"], {})},
        "prompt_version": job.get("prompt_version", "evq1"),
        "gpu_name": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu",
        "predictions": [],
    }
    if out_path.exists():
        old = json.loads(out_path.read_text(encoding="utf-8"))
        result["predictions"] = old.get("predictions", [])
    done = {(p["video_id"], p["question_id"], p["context_kind"]) for p in result["predictions"]}
    items = [it for it in job["items"] if (it["video_id"], it["question_id"], it["context_kind"]) not in done]
    log(f"EVENTQA JOB {job_id}: total={len(job['items'])} pending={len(items)}")
    if not items:
        log("EVENTQA_DONE nothing pending")
        return
    model = LVModel(job["model"], quant=job.get("quant"))
    t0 = time.time()
    try:
        for i, it in enumerate(items):
            blocks, ctx = build_prompt(it)
            try:
                raw, stats = model.generate_blocks(blocks, max_new_tokens=12)
            except Exception as e:
                raw, stats = "", {"error": repr(e), "input_tokens": None, "new_tokens": 0, "latency_s": None, "vram_max_alloc_gb": None}
                log(f"EVENTQA ERROR {it['video_id']} {it['question_id']} {it['context_kind']}: {e!r}")
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
            idx, letter = parse_choice(raw, len(it["candidates"]))
            rec = {
                "video_id": it["video_id"], "dataset": it.get("dataset"), "bucket": it.get("bucket"),
                "question_id": it["question_id"], "context_kind": it["context_kind"],
                "context_chars": len(ctx), "n_events": it.get("n_events"),
                "correct_choice": it["correct_choice"], "parsed_index": idx, "parsed_letter": letter,
                "correct": bool(idx == it["correct_choice"]), "raw_output": raw,
                "input_tokens": stats.get("input_tokens"), "new_tokens": stats.get("new_tokens"),
                "latency_s": stats.get("latency_s"), "vram_max_alloc_gb": stats.get("vram_max_alloc_gb"),
                "error": stats.get("error"),
            }
            result["predictions"].append(rec)
            tmp = out_path.with_suffix(".json.tmp")
            tmp.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
            os.replace(tmp, out_path)
            if (i + 1) % 10 == 0 or i == len(items) - 1:
                acc = sum(1 for p in result["predictions"] if p["correct"]) / max(1, len(result["predictions"]))
                log(f"eventqa progress {i+1}/{len(items)} acc={acc:.3f} elapsed={time.time()-t0:.1f}s")
    finally:
        tmp = out_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, out_path)
        try:
            model.unload()
        except Exception:
            pass
    log("EVENTQA_DONE " + json.dumps({"job_id": job_id, "n_predictions": len(result["predictions"]), "elapsed_s": round(time.time() - t0, 1)}))


if __name__ == "__main__":
    main()
