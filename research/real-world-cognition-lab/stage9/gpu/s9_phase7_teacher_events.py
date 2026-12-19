"""Stage-9 Phase 2/7: Qwen3-VL-4B-Instruct structured teacher events for Stage-9 timelines (Sintel 15min, Night of the Living Dead 60min).
Frames-only (no subtitles) streaming 5-minute chunks; same event schema as Stage 8. Real model outputs, NOT human GT.
Outputs -> /content/s9_outputs/phase7/teacher_events_s9.jsonl + teacher_events_s9_summary.json"""
import gc, json, math, os, random, re, subprocess, sys, time, zlib
from collections import defaultdict
from pathlib import Path
import numpy as np, torch
from PIL import Image
sys.path.insert(0, "/content/s9_code")
import s9_common as C
OUT7 = C.OUT / "phase7"; OUT7.mkdir(parents=True, exist_ok=True)
FR = C.WORK / "film_frames_s9"; FR.mkdir(parents=True, exist_ok=True)
EVENT_TYPES = {"person", "scene", "action", "dialogue", "audio_event", "state_change", "relation", "causal", "foreshadow", "prediction"}
C.seed_all(909); t0_all = time.time()

def sample_frames(key, path, dur_s, n=64):
    d = FR / key; d.mkdir(parents=True, exist_ok=True)
    if (d / f"{n-1:02d}.jpg").exists():
        return [round(i * dur_s / (n - 1), 3) for i in range(n)]
    try:
        import decord
        reader = decord.VideoReader(str(path), ctx=decord.cpu(0)); fps = float(reader.get_avg_fps()); nt = len(reader)
        idxs = np.linspace(0, max(0, min(nt - 1, int(round(dur_s * fps)) - 1)), n).astype(int); batch = reader.get_batch(idxs.tolist()).asnumpy(); times = [round(float(i) / fps, 3) for i in idxs]
        for i, arr in enumerate(batch):
            img = Image.fromarray(arr); w, h = img.size
            if max(w, h) > 448:
                img = img.resize((448, max(1, int(round(h * 448 / w)))), Image.BILINEAR) if w >= h else img.resize((max(1, int(round(w * 448 / h))), 448), Image.BILINEAR)
            img.save(d / f"{i:02d}.jpg", quality=88)
    except Exception as e:
        C.log(f"decord failed {e!r}; ffmpeg fallback")
        cmd = ["ffmpeg", "-loglevel", "error", "-i", str(path), "-t", str(dur_s), "-vf", f"fps={n / dur_s},scale=448:-2", "-q:v", "3", "-start_number", "0", str(d / "%02d.jpg")]; subprocess.run(cmd, check=False)
        times = [round(i * dur_s / (n - 1), 3) for i in range(n)]
    return times

def parse_ts(v):
    if v is None: return None
    if isinstance(v, (int, float)): return float(v)
    s = str(v).strip()
    try: return float(s)
    except Exception: pass
    m = re.match(r"(?:(\d+):)?(\d+):(\d+(?:\.\d+)?)", s)
    if m: return int(m.group(1) or 0) * 3600 + int(m.group(2)) * 60 + float(m.group(3))
    m = re.search(r"(\d+(?:\.\d+)?)", s); return float(m.group(1)) if m else None

def extract_json_events(raw, t0, t1):
    s = re.sub(r"```(?:json)?", "", raw.strip()).replace("```", "")
    def repl(m):
        a = parse_ts(m.group(1)); b = parse_ts(m.group(2)); return f'"t": [{a}, {b}]' if a is not None and b is not None else m.group(0)
    s = re.sub(r'"t"\s*:\s*\[\s*"?([0-9:.]+)"?\s*,\s*"?([0-9:.]+)"?\s*\]', repl, s)
    objs = []
    try:
        arr = json.loads(s)
        if isinstance(arr, dict): arr = arr.get("events", [arr])
        objs = [o for o in arr if isinstance(o, dict)]
    except Exception:
        for m in re.finditer(r"\{[^{}]*\}", s):
            try:
                o = json.loads(m.group(0)); objs.append(o) if isinstance(o, dict) else None
            except Exception: pass
    out = []
    for o in objs:
        typ = str(o.get("type", "")).strip().lower().replace("-", "_"); typ = {"object": "person", "visual_object": "person", "speech": "dialogue", "hud": "state_change", "event": "action"}.get(typ, typ)
        if typ not in EVENT_TYPES: continue
        ts = parse_ts(o.get("t_start", o.get("t", [None, None])[0] if isinstance(o.get("t"), list) else o.get("t")))
        te = parse_ts(o.get("t_end", o.get("t", [None, None])[1] if isinstance(o.get("t"), list) and len(o.get("t")) > 1 else o.get("t_end", o.get("t"))))
        if ts is None: continue
        if te is None or te < ts: te = ts + 2.0
        if t0 > 0 and te <= (t1 - t0) + 10 and ts < t0: ts += t0; te += t0
        desc = str(o.get("description", o.get("text", o.get("desc", ""))))[:240]
        if not desc: continue
        ents = o.get("entities", []); ents = [str(e)[:40] for e in ents][:5] if isinstance(ents, list) else []
        state = str(o.get("state", "observed")).lower(); state = "inferred" if state in ("inferred", "infer", "hypothesis", "speculative") else "observed"
        out.append({"type": typ, "t_start": round(max(t0 - 5, min(t1 + 5, float(ts))), 2), "t_end": round(max(t0 - 5, min(t1 + 5, float(te))), 2), "description": desc, "entities": ents, "state": state, "evidence": str(o.get("evidence", ""))[:160], "chunk_start_s": t0, "chunk_end_s": t1})
    return out

# ---------------- load Qwen3-VL-4B-Instruct ----------------
from transformers import AutoProcessor
hf_id = "Qwen/Qwen3-VL-4B-Instruct"
try: processor = AutoProcessor.from_pretrained(hf_id)
except Exception:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "num2words"], check=False, timeout=240); processor = AutoProcessor.from_pretrained(hf_id)
from transformers import Qwen3VLForConditionalGeneration as Cls
model = None; last_err = None
for kw in ({"attn_implementation": "sdpa", "dtype": torch.float16}, {"attn_implementation": "sdpa", "torch_dtype": torch.float16}):
    try: model = Cls.from_pretrained(hf_id, device_map={"": "cuda"}, low_cpu_mem_usage=True, **kw); last_err = None; break
    except Exception as e: last_err = e
if model is None: model = Cls.from_pretrained(hf_id, attn_implementation="sdpa", torch_dtype=torch.float16).to("cuda")
model.eval(); C.log(f"Qwen3-VL-4B loaded vram {torch.cuda.memory_allocated()/1e9:.2f}GB")

def generate(blocks, max_new_tokens=650):
    content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "image": b["image"]}) for b in blocks]
    messages = [{"role": "user", "content": content}]
    try:
        inputs = processor.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt").to("cuda")
    except Exception:
        c2 = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image"}) for b in blocks]; imgs = [b["image"] for b in blocks if b["kind"] == "image"]
        text = processor.apply_chat_template([{"role": "user", "content": c2}], tokenize=False, add_generation_prompt=True)
        inputs = processor(text=[text], images=imgs if imgs else None, padding=True, return_tensors="pt").to("cuda")
    n_in = int(inputs["input_ids"].shape[1]); t0 = time.time()
    with torch.inference_mode(): out = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    lat = time.time() - t0; raw = processor.decode(out[0, n_in:], skip_special_tokens=True)
    return raw, {"input_tokens": n_in, "new_tokens": int(out.shape[1] - n_in), "latency_s": round(lat, 3)}

videos = [("sintel_15min", str(C.MEDIA / "sintel.mp4"), 888.0), ("night_60min", str(C.MEDIA / "night.mp4"), 3600.0)]
videos = [v for v in videos if Path(v[1]).exists()]
all_events = []; summary = {"schema": "engawa-stage9-teacher-events-v1", "model": {"hf_id": hf_id, "license": "Apache-2.0", "quant": "fp16"}, "note": "Qwen3-VL-4B model outputs on sampled frames only (no subtitles), NOT human GT; 5-min chunks, max 8 events/chunk", "videos": {}}
for key, path, dur in videos:
    ftimes = sample_frames(key, path, dur, 64); fd = FR / key
    n_chunks = max(1, int(math.ceil(dur / 300.0))); vid_events = []; chunk_log = []
    for ci in range(n_chunks):
        t0 = ci * 300.0; t1 = min(dur, t0 + 300.0)
        idxs = [i for i, t in enumerate(ftimes) if t0 <= t < t1][:8]
        if len(idxs) < 4:
            idxs = sorted(sorted(range(len(ftimes)), key=lambda i: abs(ftimes[i] - (t0 + t1) / 2))[:6])
        blocks = [{"kind": "text", "text": f"Extract structured events from the video chunk [{t0:.0f}s, {t1:.0f}s] of a longer video. Use ABSOLUTE integer/float seconds from the start of the whole video (never MM:SS). Output ONLY a JSON array (max 8 objects), each: {{\"type\": one of {sorted(EVENT_TYPES)}, \"t_start\": seconds, \"t_end\": seconds, \"description\": short factual description, \"entities\": [names], \"state\": \"observed\" or \"inferred\", \"evidence\": short basis}}. Prefer observed facts; mark guesses inferred.\n"}, {"kind": "text", "text": "Frames sampled in this chunk (chronological):\n"}]
        for i in idxs:
            blocks.append({"kind": "text", "text": f"[{ftimes[i]:.1f}s] "}); blocks.append({"kind": "image", "image": Image.open(fd / f"{i:02d}.jpg").convert("RGB")})
        blocks.append({"kind": "text", "text": f"Chunk range: {t0:.0f} to {t1:.0f} seconds. Return only the JSON array of events (max 8)."})
        try:
            raw, gs = generate(blocks, 650); evs = extract_json_events(raw, t0, t1)
            for e in evs: e["video_id"] = key; e["source"] = "s9_teacher_qwen3vl4b"
            vid_events += evs; chunk_log.append({"chunk": ci, "t0": t0, "t1": t1, "n_events": len(evs), "raw_chars": len(raw), "latency_s": gs["latency_s"], "new_tokens": gs["new_tokens"], "truncated": gs["new_tokens"] >= 649})
            C.log(f"EVENT {key} chunk {ci+1}/{n_chunks} [{t0:.0f},{t1:.0f}] events {len(evs)} newtok {gs['new_tokens']} lat {gs['latency_s']}s")
        except Exception as e:
            chunk_log.append({"chunk": ci, "t0": t0, "error": repr(e)[:160]}); C.log(f"ERR {key} chunk {ci}: {repr(e)[:140]}")
        if (ci + 1) % 4 == 0: gc.collect(); torch.cuda.empty_cache()
    js = "\n".join(json.dumps(e, ensure_ascii=False) for e in vid_events)
    summary["videos"][key] = {"duration_s": dur, "n_chunks": n_chunks, "n_events": len(vid_events), "events_per_min": round(len(vid_events) / max(1e-9, dur / 60), 3), "type_counts": {t: sum(1 for e in vid_events if e["type"] == t) for t in sorted({e["type"] for e in vid_events})}, "state_counts": {s: sum(1 for e in vid_events if e["state"] == s) for s in ("observed", "inferred")}, "events_jsonl_bytes": len(js.encode()), "events_zlib_bytes": len(zlib.compress(js.encode())), "chunks": chunk_log}
    all_events += vid_events
    (OUT7 / "teacher_events_s9.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in all_events), encoding="utf-8")
    C.sj(OUT7 / "teacher_events_s9_summary.json", summary)
summary["validation"] = {"n_events": len(all_events), "schema_ok": sum(1 for e in all_events if all(k in e for k in ("type", "t_start", "t_end", "description", "video_id")) and e["type"] in EVENT_TYPES and e["t_end"] >= e["t_start"]), "elapsed_s": round(time.time() - t0_all, 1), "vram_peak_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2)}
C.sj(OUT7 / "teacher_events_s9_summary.json", summary)
print("PHASE7_TEACHER_DONE=" + json.dumps({"n_events": len(all_events), "videos": {k: v["n_events"] for k, v in summary["videos"].items()}, "elapsed": summary["validation"]["elapsed_s"]}))
