"""Teacher VLM structured-event extraction on Colab (single-pass and 5-min chunked).

Reads /content/lv_event_job.json, writes resumable raw outputs to
/content/lv_out/events_{job_id}.json. Raw teacher text is later converted on CPU
by scripts/convert_teacher_events.py (deterministic converter).
"""
import json
import math
import os
import re
import time
import traceback
from pathlib import Path

import torch

from lv_core import LVModel, MODEL_REGISTRY, WORK, load_frame, load_meta, fmt_ts, log

OUT = Path("/content/lv_out")
OUT.mkdir(exist_ok=True)
NARRATIVE_TYPES = "person_appearance|scene_state|action_event|dialogue_event|past_reference|causal_link|foreshadow_hint|prediction|payoff_event|summary"


def slice_lines_by_time(text, start_s, end_s):
    out = []
    for ln in (text or "").split("\n"):
        m = re.match(r"\[(\d+):(\d+)\]", ln)
        if not m:
            continue
        t = int(m.group(1)) * 60 + int(m.group(2))
        if start_s - 1 <= t < end_s:
            out.append(ln)
    return "\n".join(out)


def build_blocks(meta, start_s, end_s, max_frames, chunked=False, duration_s=None):
    key = meta["key"]
    dur = float(duration_s or meta["clip_end_s"])
    ft = meta["frame_times"]
    cand = [i for i, t in enumerate(ft) if start_s - 1e-6 <= t <= end_s + 1e-6]
    if not cand:
        cand = list(range(len(ft)))
    if len(cand) > max_frames:
        pos = [int(round(x)) for x in __import__("numpy").linspace(0, len(cand) - 1, max_frames)]
        cand = [cand[p] for p in pos]
    blocks = []
    head = f"Full video duration: {dur:.1f} seconds ({dur/60.0:.1f} minutes). "
    if chunked:
        head += f"This is chunk [{start_s:.0f}, {end_s:.0f}] seconds of the longer video. The {len(cand)} frames below are sampled within this chunk; each frame is preceded by its timestamp in the full-video timeline [MM:SS].\n"
    else:
        head += f"The {len(cand)} frames below are sampled uniformly across the video; each frame is preceded by its timestamp [MM:SS].\n"
    blocks.append({"kind": "text", "text": head})
    st = slice_lines_by_time(meta.get("subtitle_text", ""), start_s, end_s)
    if st.strip():
        blocks.append({"kind": "text", "text": "Transcript/subtitles (time-filtered):\n" + st + "\n"})
    at = slice_lines_by_time(meta.get("audio_event_text", ""), start_s, end_s)
    if at.strip():
        blocks.append({"kind": "text", "text": "Automated audio event tags (noisy):\n" + at + "\n"})
    for i in cand:
        blocks.append({"kind": "text", "text": f"[{fmt_ts(ft[i])}] "})
        blocks.append({"kind": "image", "path": str(Path("/content/lv_work/frames") / key / f"{i:02d}.jpg"), "image": load_frame(key, i)})
    if chunked:
        n_ev = "4 to 10"
        scope = "for THIS CHUNK only"
        extra = f"This chunk covers [{start_s:.0f}, {end_s:.0f}] seconds of the full video. All timestamps must be absolute full-video seconds between 0 and {dur:.1f} (within this chunk's range)."
    else:
        n_ev = "12 to 28" if dur > 600 else "8 to 18"
        scope = "covering the whole video"
        extra = f"All timestamps must be full-video seconds between 0 and {dur:.1f}."
    instr = (
        "You convert video understanding into structured narrative events for Engawa's lightweight Android timeline memory.\n"
        "Return ONLY a valid JSON array (no markdown fences, no commentary). Each element must be an object with keys:\n"
        '{"type": "one of ' + NARRATIVE_TYPES + '", "t": [start_seconds, end_seconds], "text": "concise self-contained sentence", '
        '"entities": ["person/place/object names"], "confidence": 0.0-1.0, "evidence": "brief visual/subtitle/audio evidence"}\n'
        f"Rules: {extra} Output {n_ev} important events {scope}, in chronological order. "
        "Include people (person_appearance), scenes (scene_state), actions (action_event), key dialogue (dialogue_event), past events (past_reference), "
        "cause-effect relations (causal_link), foreshadowing clues (foreshadow_hint), predictions (prediction), and payoffs (payoff_event) only when supported by the frames, transcript, or audio tags. "
        "Do not invent details. Keep every text concise (<= 25 words). Output JSON only."
    )
    blocks.append({"kind": "text", "text": instr})
    return blocks, {"n_frames": len(cand), "frame_indices": cand, "chunk_start_s": start_s, "chunk_end_s": end_s}


def main():
    job = json.loads(Path("/content/lv_event_job.json").read_text(encoding="utf-8"))
    job_id = job["job_id"]
    out_path = OUT / f"events_{job_id}.json"
    result = {
        "schema": "engawa-long-video-event-extract-v1",
        "job_id": job_id,
        "model": {"tag": job["model"], **MODEL_REGISTRY.get(job["model"], {})},
        "prompt_version": job.get("prompt_version", "evp1"),
        "chunk_s": int(job.get("chunk_s", 300)),
        "max_frames_single": int(job.get("max_frames_single", 64)),
        "max_frames_chunk": int(job.get("max_frames_chunk", 16)),
        "max_new_tokens_single": int(job.get("max_new_tokens_single", 1100)),
        "max_new_tokens_chunk": int(job.get("max_new_tokens_chunk", 600)),
        "gpu_name": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu",
        "items": [],
    }
    if out_path.exists():
        old = json.loads(out_path.read_text(encoding="utf-8"))
        result["items"] = old.get("items", [])
        result["load_time_s"] = old.get("load_time_s")
        log(f"resume events file with {len(result['items'])} items")
    by_key = {(it["video_id"], it["dataset"]): it for it in result["items"]}

    def save():
        tmp = out_path.with_suffix(".json.tmp")
        tmp.write_text(json.dumps(result, ensure_ascii=False, indent=2), encoding="utf-8")
        os.replace(tmp, out_path)

    items = job["items"]
    # determine pending work
    pending = 0
    for spec in items:
        k = (spec["video_id"], spec["dataset"])
        it = by_key.get(k)
        if it is None:
            pending += 1
            continue
        for mode in spec.get("modes", ["single", "chunked"]):
            if mode == "single" and not it.get("single"):
                pending += 1
            if mode == "chunked" and len(it.get("chunks") or []) == 0:
                pending += 1
    log(f"EVENT JOB {job_id}: model={job['model']} items={len(items)} pending_units={pending}")
    if pending == 0:
        log("EXTRACT_DONE nothing pending")
        return
    model = LVModel(job["model"], quant=job.get("quant"))
    result["load_time_s"] = model.load_time_s
    result["model"]["hf_id"] = model.hf_id
    result["model"]["family"] = model.family
    save()
    t_all = time.time()
    try:
        for spec in items:
            vid, ds = spec["video_id"], spec["dataset"]
            meta_key = spec.get("media_key", vid)
            meta = load_meta(meta_key)
            dur = float(meta["clip_end_s"])
            k = (vid, ds)
            if k not in by_key:
                it = {"video_id": vid, "dataset": ds, "bucket": spec.get("bucket"), "duration_s": dur,
                      "media_key": meta_key, "single": None, "chunks": [],
                      "subtitle_text": meta.get("subtitle_text", ""),
                      "audio_event_text": meta.get("audio_event_text", ""),
                      "has_audio": meta.get("has_audio")}
                result["items"].append(it)
                by_key[k] = it
            it = by_key[k]
            modes = spec.get("modes", ["single", "chunked"])
            if "single" in modes and not it.get("single"):
                blocks, bstats = build_blocks(meta, 0.0, dur, int(job.get("max_frames_single", 64)), chunked=False, duration_s=dur)
                t0 = time.time()
                try:
                    raw, stats = model.generate_blocks(blocks, max_new_tokens=int(job.get("max_new_tokens_single", 1100)))
                    it["single"] = {"raw_output": raw, **stats, **bstats, "elapsed_s": round(time.time() - t0, 2)}
                except Exception as e:
                    it["single"] = {"raw_output": "", "error": repr(e), "elapsed_s": round(time.time() - t0, 2), **bstats}
                    log(f"SINGLE ERROR {vid}: {e!r}")
                    if torch.cuda.is_available():
                        torch.cuda.empty_cache()
                save()
                log(f"single {vid} ({dur:.0f}s): chars={len(it['single'].get('raw_output',''))} tokens={it['single'].get('new_tokens')} elapsed={it['single'].get('elapsed_s')}s")
            if "chunked" in modes and len(it.get("chunks") or []) == 0:
                chunk_s = float(job.get("chunk_s", 300))
                n_chunks = int(math.ceil(dur / chunk_s))
                it["chunks"] = []
                for ci in range(n_chunks):
                    cst = ci * chunk_s
                    cen = min(dur, (ci + 1) * chunk_s)
                    blocks, bstats = build_blocks(meta, cst, cen, int(job.get("max_frames_chunk", 16)), chunked=True, duration_s=dur)
                    t0 = time.time()
                    try:
                        raw, stats = model.generate_blocks(blocks, max_new_tokens=int(job.get("max_new_tokens_chunk", 600)))
                        rec = {"chunk_idx": ci, "chunk_start_s": cst, "chunk_end_s": cen, "raw_output": raw, **stats, **bstats, "elapsed_s": round(time.time() - t0, 2)}
                    except Exception as e:
                        rec = {"chunk_idx": ci, "chunk_start_s": cst, "chunk_end_s": cen, "raw_output": "", "error": repr(e), "elapsed_s": round(time.time() - t0, 2), **bstats}
                        log(f"CHUNK ERROR {vid} {ci}: {e!r}")
                        if torch.cuda.is_available():
                            torch.cuda.empty_cache()
                    it["chunks"].append(rec)
                    save()
                    log(f"chunk {vid} [{cst:.0f}-{cen:.0f}]: frames={bstats['n_frames']} chars={len(rec.get('raw_output',''))} tokens={rec.get('new_tokens')} elapsed={rec.get('elapsed_s')}s")
            save()
    finally:
        save()
        try:
            model.unload()
        except Exception:
            pass
    log("EXTRACT_DONE " + json.dumps({"job_id": job_id, "items": len(result["items"]), "elapsed_s": round(time.time() - t_all, 1)}))
    for it in result["items"]:
        log(f" summary {it['video_id']}: single_chars={len((it.get('single') or {}).get('raw_output',''))} chunks={len(it.get('chunks') or [])} chunk_chars={sum(len(c.get('raw_output','')) for c in (it.get('chunks') or []))}")


if __name__ == "__main__":
    main()
