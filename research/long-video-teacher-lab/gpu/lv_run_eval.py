"""Run VLM multiple-choice evaluation jobs on Colab.

Reads /content/lv_job.json (uploaded per job), writes resumable results to
/content/lv_out/eval_{job_id}.json, saves after every prediction.
Datasets: "lvb" (LongVideoBench subset), "vmme" (Video-MME audio-capable subset),
"dev" (narrative dev films). "public" is accepted as an alias of "lvb".
"""
import json
import os
import time
import traceback
from collections import defaultdict
from pathlib import Path

import torch

from lv_core import CONDITIONS, LVModel, MODEL_REGISTRY, WORK, load_meta, log

OUT = Path("/content/lv_out")
OUT.mkdir(exist_ok=True)


def load_inputs():
    manifest = json.loads((WORK / "public_eval_manifest.json").read_text(encoding="utf-8"))
    vmme = json.loads((WORK / "vmme_public_manifest.json").read_text(encoding="utf-8"))
    dev = json.loads((WORK / "dev_narrative_suite.json").read_text(encoding="utf-8"))
    return manifest, vmme, dev


def _add_public_tasks(tasks, ds_name, manifest, conds, vid_filter, q_filter):
    for cond in conds:
        for bucket, items in manifest["buckets"].items():
            for it in items:
                if vid_filter and it["video_id"] not in vid_filter:
                    continue
                for q in it["questions"]:
                    if q_filter and q["question_id"] not in q_filter:
                        continue
                    tasks.append({
                        "dataset": ds_name, "condition": cond, "media_key": it["video_id"],
                        "video_id": it["video_id"], "bucket": bucket, "duration_s": it["duration_s"],
                        "question_id": q["question_id"], "question": q["question"], "candidates": q["candidates"],
                        "correct_choice": q["correct_choice"], "correct_text": q["correct_text"],
                        "question_category": q["question_category"], "ability_proxy": q["ability_proxy"],
                        "level": q["level"], "prefix": False,
                    })


def make_tasks(job, manifest, vmme, dev):
    tasks = []
    datasets = [("lvb" if d == "public" else d) for d in job.get("datasets", ["lvb"])]
    conds = job["conditions"]
    vid_filter = job.get("video_ids")
    q_filter = job.get("question_ids")
    if "lvb" in datasets:
        _add_public_tasks(tasks, "lvb", manifest, conds, vid_filter, q_filter)
    if "vmme" in datasets:
        _add_public_tasks(tasks, "vmme", vmme, conds, vid_filter, q_filter)
    if "dev" in datasets:
        for cond in conds:
            for film in dev["films"]:
                for q in film["questions"]:
                    if vid_filter and film["film_id"] not in vid_filter:
                        continue
                    if q_filter and q["question_id"] not in q_filter:
                        continue
                    media_key = film["film_id"] + ("__prefix" if q.get("prefix") else "__full")
                    tasks.append({
                        "dataset": "dev", "condition": cond, "media_key": media_key,
                        "video_id": film["film_id"], "bucket": film["bucket"], "duration_s": film["duration_s"],
                        "question_id": q["question_id"], "question": q["question"], "candidates": q["candidates"],
                        "correct_choice": q["correct_choice"], "correct_text": q["candidates"][q["correct_choice"]],
                        "ability_proxy": q["ability"], "ability": q["ability"], "question_category": "dev_narrative",
                        "level": "dev", "prefix": bool(q.get("prefix")), "evidence": q.get("evidence", ""),
                    })
    return tasks


def summarize(preds):
    groups = defaultdict(lambda: {"n": 0, "correct": 0, "invalid": 0})
    for p in preds:
        keys = [
            ("all", "all"),
            ("condition", p["condition"]),
            ("bucket", f"{p['condition']}|{p['bucket']}"),
            ("dataset", f"{p['dataset']}|{p['condition']}"),
            ("dataset_bucket", f"{p['dataset']}|{p['condition']}|{p['bucket']}"),
            ("dataset_ability", f"{p['dataset']}|{p['condition']}|{p.get('ability_proxy')}"),
            ("dataset_category", f"{p['dataset']}|{p['condition']}|{p.get('question_category')}"),
        ]
        for dim, val in keys:
            g = groups[(dim, val)]
            g["n"] += 1
            g["correct"] += int(bool(p.get("correct")))
            g["invalid"] += int(p.get("parsed_index") is None)
    out = {}
    for (dim, val), g in groups.items():
        out.setdefault(dim, {})[val] = {
            "n": g["n"], "correct": g["correct"], "invalid": g["invalid"],
            "accuracy": round(g["correct"] / max(1, g["n"]), 4),
        }
    return out


def main():
    job = json.loads(Path("/content/lv_job.json").read_text(encoding="utf-8-sig"))
    job_id = job["job_id"]
    out_path = OUT / f"eval_{job_id}.json"
    manifest, vmme, dev = load_inputs()
    tasks = make_tasks(job, manifest, vmme, dev)
    log(f"JOB {job_id}: model={job['model']} tasks={len(tasks)} conditions={job['conditions']} datasets={job.get('datasets', ['lvb'])}")

    existing = {}
    if out_path.exists():
        try:
            old = json.loads(out_path.read_text(encoding="utf-8"))
            for p in old.get("predictions", []):
                existing[(p["dataset"], p["condition"], p["question_id"])] = p
            log(f"resume: found {len(existing)} existing predictions")
        except Exception as e:
            log(f"resume read failed ({e!r}); starting fresh")

    pending = []
    for t in tasks:
        k = (t["dataset"], t["condition"], t["question_id"])
        if k in existing:
            continue
        try:
            meta = load_meta(t["media_key"])
            if "error" in meta:
                raise RuntimeError(meta["error"])
        except Exception as e:
            log(f"missing meta {t['media_key']} for {t['question_id']}: {e!r}")
            continue
        pending.append(t)
    log(f"pending tasks: {len(pending)} (already done {len(existing)})")

    result = {
        "schema": "engawa-long-video-eval-v1",
        "job": job,
        "model": {"tag": job["model"], **MODEL_REGISTRY.get(job["model"], {})},
        "gpu_name": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu",
        "torch_version": torch.__version__,
    }
    if out_path.exists():
        try:
            old = json.loads(out_path.read_text(encoding="utf-8"))
            result["load_time_s"] = old.get("load_time_s")
            result["model_extra"] = old.get("model_extra")
        except Exception:
            pass
    preds = list(existing.values())

    def save():
        tmp = out_path.with_suffix(".json.tmp")
        result["predictions"] = preds
        result["n_predictions"] = len(preds)
        result["summary"] = summarize(preds)
        tmp.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, out_path)

    if not pending:
        save()
        log("EVAL_DONE all tasks already complete")
        return

    model = LVModel(job["model"], quant=job.get("quant"))
    result["load_time_s"] = model.load_time_s
    result["model_extra"] = {"hf_id": model.hf_id, "family": model.family, "quant": job.get("quant"),
                             "load_time_s": model.load_time_s,
                             "gpu_name": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu"}
    save()

    t0 = time.time()
    try:
        for i, t in enumerate(pending):
            meta = load_meta(t["media_key"])
            cond = CONDITIONS[t["condition"]]
            try:
                pr = model.predict_choice(meta, cond, t["question"], t["candidates"], max_new_tokens=int(job.get("max_new_tokens", 12)))
            except Exception as e:
                log(f"PRED ERROR {t['question_id']} {t['condition']}: {e!r}\n{traceback.format_exc()[-800:]}")
                pr = {"raw_output": "", "parsed_index": None, "parsed_letter": "", "answer_text": None,
                      "error": repr(e), "n_frames": cond["frames"], "input_tokens": None, "visual_tokens": None,
                      "new_tokens": 0, "latency_s": None, "vram_max_alloc_gb": None}
                if torch.cuda.is_available():
                    torch.cuda.empty_cache()
            correct = (pr.get("parsed_index") == t["correct_choice"])
            rec = {**{k: v for k, v in t.items() if k not in ("question", "candidates")},
                   "question": t["question"], "candidates": t["candidates"],
                   "parsed_index": pr.get("parsed_index"), "parsed_letter": pr.get("parsed_letter"),
                   "answer_text": pr.get("answer_text"), "correct": bool(correct),
                   "raw_output": pr.get("raw_output", ""),
                   "n_frames": pr.get("n_frames"), "frame_indices": pr.get("frame_indices"),
                   "time": pr.get("time"), "subs": pr.get("subs"), "audio": pr.get("audio"),
                   "subtitle_chars_used": pr.get("subtitle_chars_used"), "audio_chars_used": pr.get("audio_chars_used"),
                   "prompt_text_chars": pr.get("prompt_text_chars"),
                   "input_tokens": pr.get("input_tokens"), "visual_tokens": pr.get("visual_tokens"),
                   "new_tokens": pr.get("new_tokens"), "latency_s": pr.get("latency_s"),
                   "vram_max_alloc_gb": pr.get("vram_max_alloc_gb"), "error": pr.get("error")}
            preds.append(rec)
            save()
            if (i + 1) % 10 == 0 or i == len(pending) - 1:
                recent = preds[-min(len(preds), 10):]
                acc = sum(1 for p in preds if p.get("correct")) / max(1, len(preds))
                log(f"progress {i+1}/{len(pending)} total={len(preds)} acc={acc:.3f} last10_acc={sum(1 for p in recent if p.get('correct'))/len(recent):.3f} elapsed={time.time()-t0:.1f}s")
    finally:
        save()
        try:
            model.unload()
        except Exception:
            pass
    log("EVAL_DONE " + json.dumps({"job_id": job_id, "n_predictions": len(preds), "elapsed_s": round(time.time() - t0, 1),
                                   "summary_all": result["summary"].get("all", {})}, ensure_ascii=False))


if __name__ == "__main__":
    main()
