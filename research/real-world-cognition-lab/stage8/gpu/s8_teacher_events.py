"""Stage-8 Phase 7 teacher distillation & narrative evaluation (T4, Qwen3-VL-4B-Instruct fp16):
 A) Structured event extraction on 5-min chunks (numeric-second prompt, compact JSON, max 8 events/chunk, max_new_tokens 650) for 6 videos:
    QA-520 LVB videos (10/15/30/60min class, with subtitles) + TOS (official SRT) + Night of the Living Dead 0-30min (public SRT).
    -> schema validation (own event schema + projected Common Event v1 via Stage6 EVENT_SCHEMA), events/min, compression vs subtitles,
       subtitle grounding proxy (content-word overlap with subtitles near event time), human-review candidate CSV.
 B) Narrative evaluation suite (AI-authored, NOT human GT; contamination controls): 16 MC + 4 free-text questions on Tears of Steel /
    Night of the Living Dead (0-60min) / Sintel; conditions frames32, frames32+subs, frames32+subs+events, question_only.
Outputs -> /content/s8_outputs/teacher/
"""
import gc, io, json, math, os, random, re, subprocess, sys, time, zlib
from pathlib import Path
from collections import defaultdict
import numpy as np, torch, requests
from PIL import Image
OUT = Path("/content/s8_outputs/teacher"); OUT.mkdir(parents=True, exist_ok=True)
LV = Path("/content/s8_outputs/longvideo"); LVP = Path("/content/s8_outputs/longvideo_prep"); PREV = Path("/content/s8_prev"); WORK = Path("/content/s8_work")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
t_all = time.time()

# ---------------- VL model wrapper ----------------
model = None; processor = None; image_token_id = None
def load_model():
    global model, processor, image_token_id
    if model is not None: return
    try:
        import accelerate  # noqa: F401
    except Exception:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "accelerate"], check=False, timeout=240)
    from transformers import AutoProcessor
    hf_id = "Qwen/Qwen3-VL-4B-Instruct"
    try: processor = AutoProcessor.from_pretrained(hf_id)
    except ImportError:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "num2words"], check=False, timeout=240); processor = AutoProcessor.from_pretrained(hf_id)
    try:
        from transformers import Qwen3VLForConditionalGeneration as Cls
    except Exception:
        from transformers import AutoModelForImageTextToText as Cls
    gc.collect(); torch.cuda.empty_cache()
    model = None; last_err = None
    for kw in ({"attn_implementation": "sdpa", "dtype": torch.float16}, {"attn_implementation": "sdpa", "torch_dtype": torch.float16}):
        try:
            model = Cls.from_pretrained(hf_id, device_map={"": "cuda"}, low_cpu_mem_usage=True, **kw); last_err = None; break
        except TypeError as e:
            last_err = e; log(f"load kw {list(kw)} TypeError {e!r}"); model = None
    if model is None:
        log(f"Qwen3VL device_map load failed {last_err!r}; fallback CPU load")
        model = Cls.from_pretrained(hf_id, attn_implementation="sdpa", torch_dtype=torch.float16).to("cuda")
    model.eval(); image_token_id = getattr(processor, "image_token_id", None) or getattr(getattr(processor, "tokenizer", None), "image_token_id", None); gc.collect(); torch.cuda.empty_cache(); log(f"Qwen3-VL-4B loaded vram {torch.cuda.memory_allocated()/1e9:.2f}GB")
def generate(blocks, max_new_tokens=12):
    content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "image": b["image"]}) for b in blocks]
    messages = [{"role": "user", "content": content}]
    try: inputs = processor.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt").to("cuda")
    except Exception:
        content2 = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image"}) for b in blocks]; imgs = [b["image"] for b in blocks if b["kind"] == "image"]
        text = processor.apply_chat_template([{"role": "user", "content": content2}], tokenize=False, add_generation_prompt=True); inputs = processor(text=[text], images=imgs if imgs else None, padding=True, return_tensors="pt").to("cuda")
    n_in = int(inputs["input_ids"].shape[1]); t0 = time.time()
    with torch.inference_mode(): out = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    raw = processor.decode(out[0, n_in:], skip_special_tokens=True)
    return raw, {"input_tokens": n_in, "visual_tokens": int((inputs["input_ids"] == image_token_id).sum().item()) if image_token_id else None, "new_tokens": int(out.shape[1] - n_in), "latency_s": round(time.time() - t0, 2)}
def fmt_ts(t): return f"{int(t // 60):02d}:{int(t % 60):02d}"
def parse_choice(text, n_options):
    s = (text or "").strip(); valid = [chr(65 + i) for i in range(n_options)]
    if not s: return None
    for pi, p in enumerate([r"(?:answer|option|choice|correct answer)\s*(?:is|:|\-|=)?\s*\**\(?([A-Za-z])\)?\**", r"^\s*[\*\(\[]*([A-Za-z])[\*\)\]]*(?:[\.\):\s]|$)", r"\b([A-Z])[\.\)]\s", r"\b([A-Z])\b"]):
        m = re.search(p, s, flags=re.I if pi == 0 else 0)
        if m and m.group(1).upper() in valid: return valid.index(m.group(1).upper())
    return None
def parse_ts(v):
    if isinstance(v, (int, float)): return float(v)
    if isinstance(v, str):
        s = v.strip().strip("[]()")
        try: return float(s)
        except Exception: pass
        parts = s.split(":"); 
        try:
            if len(parts) == 2: return int(parts[0]) * 60 + float(parts[1])
            if len(parts) == 3: return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
        except Exception: return None
    return None

# ---------------- prepare film frames/subtitles ----------------
FILM_FRAMES = WORK / "film_frames"
def sample_frames(key, path, dur_s, n=64):
    d = FILM_FRAMES / key; d.mkdir(parents=True, exist_ok=True)
    if (d / f"{n-1:02d}.jpg").exists():
        times = [round(i * dur_s / (n - 1), 3) for i in range(n)]; return times
    try:
        import decord
        reader = decord.VideoReader(str(path), ctx=decord.cpu(0)); fps = float(reader.get_avg_fps()); nt = len(reader); idxs = np.linspace(0, max(0, min(nt - 1, int(round(dur_s * fps)) - 1)), n).astype(int); batch = reader.get_batch(idxs.tolist()).asnumpy(); times = [round(float(i) / fps, 3) for i in idxs]
    except Exception:
        cmd = ["ffmpeg", "-loglevel", "error", "-i", str(path), "-t", str(dur_s), "-vf", f"fps={n / dur_s},scale=448:-2", "-q:v", "3", "-start_number", "0", str(d / "%02d.jpg")]; subprocess.run(cmd, check=False); batch = None; times = [round(i * dur_s / (n - 1), 3) for i in range(n)]
    if batch is not None:
        for i, arr in enumerate(batch):
            img = Image.fromarray(arr); w, h = img.size
            if max(w, h) > 448:
                img = img.resize((448, max(1, int(round(h * 448 / w)))), Image.BILINEAR) if w >= h else img.resize((max(1, int(round(w * 448 / h))), 448), Image.BILINEAR)
            img.save(d / f"{i:02d}.jpg", quality=88)
    return times
def fmt_sub_lines(lines, t0, t1):
    out = []
    for ln in lines:
        m = re.match(r"\[(\d\d):(\d\d)\]\s*(.*)", ln.strip())
        if not m: continue
        tt = int(m.group(1)) * 60 + int(m.group(2))
        if t0 - 1 <= tt < t1: out.append(ln.strip())
    return "\n".join(out)
def parse_srt(text, max_chars=15000):
    blocks = re.split(r"\n\s*\n", text.replace("\r\n", "\n").strip()); out = []
    def ts(s):
        s = s.strip().replace(",", "."); h, m, rest = s.split(":"); return int(h) * 3600 + int(m) * 60 + float(rest)
    for b in blocks:
        m = re.search(r"(\d\d:\d\d:\d\d[,.]\d+)\s*-->\s*(\d\d:\d\d:\d\d[,.]\d+)", b)
        if not m: continue
        ls = [l.strip() for l in b.split("\n") if l.strip() and "-->" not in l and not l.strip().isdigit()]; txt = " ".join(ls); txt = re.sub(r"<[^>]+>", "", txt).strip()
        if txt: out.append(f"[{fmt_ts(ts(m.group(1)))}] {txt}")
    t = "\n".join(out); return (t[:max_chars].rsplit("\n", 1)[0] + "\n...[transcript truncated]") if len(t) > max_chars else t, len(out)

# ---------------- A) event extraction ----------------
def select_lvb_videos():
    qad = json.loads((Path("/content/s8_outputs/data_prep") / "qa520_questions.json").read_text(encoding="utf-8")); meta = json.loads((LVP / "media_meta.json").read_text(encoding="utf-8"))["lvb"]
    cands = []
    for v in qad["videos"]:
        m = meta.get(v["video_id"])
        if not m or "error" in m or not m.get("subtitle_text"): continue
        dur = float(m.get("clip_end_s") or 0); cands.append((v["video_id"], dur, v["n_questions"]))
    # choose one per duration class: <=10min, 10-25min, 25-45min, >=45min (prefer cheaper shorter)
    picks = []
    for lo, hi in [(300, 620), (620, 1500), (1500, 2700), (2700, 3600.1)]:
        c = sorted([x for x in cands if lo <= x[1] < hi], key=lambda x: (x[1], x[0]))
        if c: picks.append(c[0][0])
    return picks
sel_vids = select_lvb_videos(); meta_all = json.loads((LVP / "media_meta.json").read_text(encoding="utf-8"))
EV_VIDEOS = []
for vid in sel_vids: EV_VIDEOS.append({"key": vid, "source": "lvb", "frames_dir": WORK / "lvb_frames", "meta": meta_all["lvb"][vid], "subs": meta_all["lvb"][vid].get("subtitle_text", ""), "dur": meta_all["lvb"][vid]["clip_end_s"]})
# films: TOS (official SRT) + Night 0-30min (public asr srt from archive.org, NOT human-verified)
for key, path, dur_cap, srt_url in [("tos", next((p for p in [WORK / "media" / "tos.mp4", WORK / "media" / "tos.mov"] if p.exists()), WORK / "media" / "tos.mp4"), 734.0, "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt"), ("night", WORK / "media" / "night.mp4", 1800.0, "https://archive.org/download/night_of_the_living_dead_dvd/Night.asr.srt")]:
    try:
        if not path.exists(): continue
        times = sample_frames(key, path, dur_cap); sp = WORK / f"{key}_subs.srt"
        if not sp.exists():
            r = requests.get(srt_url, timeout=120, headers={"User-Agent": "EngawaStage8Research/1.0"}); sp.write_bytes(r.content)
        sub_txt, nsub = parse_srt(sp.read_text(encoding="utf-8", errors="ignore")[:400000]); meta = {"key": key, "frame_times": times, "clip_end_s": dur_cap, "title": key}
        EV_VIDEOS.append({"key": key, "source": "film", "frames_dir": FILM_FRAMES, "meta": meta, "subs": sub_txt, "dur": dur_cap}); log(f"film event video {key} dur {dur_cap}s subs {nsub}")
    except Exception as e: log(f"film prep err {key}: {repr(e)[:150]}")
log("event extraction videos: " + str([(v["key"], round(v["dur"] / 60, 1)) for v in EV_VIDEOS]))

EVENT_TYPES = {"person", "scene", "action", "dialogue", "audio_event", "state_change", "relation", "causal", "foreshadow", "prediction"}
COMMON_MAP = {"person": "visual_object", "scene": "scene_cut", "action": "importance_event", "dialogue": "speech_segment", "audio_event": "audio_event", "state_change": "hud_value", "relation": "person_track", "causal": "importance_event", "foreshadow": "importance_event", "prediction": "importance_event"}
def extract_json_events(raw, chunk_t0, chunk_t1):
    s = raw.strip(); s2 = re.sub(r"```(?:json)?", "", s).replace("```", "")
    # replace [MM:SS, MM:SS] style tokens in "t" fields
    def repl(m):
        a = parse_ts(m.group(1)); b = parse_ts(m.group(2)); return f'"t": [{a}, {b}]' if a is not None and b is not None else m.group(0)
    s2 = re.sub(r'"t"\s*:\s*\[\s*"?([0-9:.]+)"?\s*,\s*"?([0-9:.]+)"?\s*\]', repl, s2)
    objs = []
    try:
        arr = json.loads(s2)
        if isinstance(arr, dict): arr = arr.get("events", [arr])
        objs = [o for o in arr if isinstance(o, dict)]
    except Exception:
        for m in re.finditer(r"\{[^{}]*\}", s2):
            try:
                o = json.loads(m.group(0)); 
                if isinstance(o, dict): objs.append(o)
            except Exception: pass
    out = []
    for o in objs:
        typ = str(o.get("type", "")).strip().lower().replace("-", "_"); typ = {"object": "person", "visual_object": "person", "speech": "dialogue", "hud": "state_change", "event": "action"}.get(typ, typ)
        if typ not in EVENT_TYPES: continue
        ts = parse_ts(o.get("t_start", o.get("t", [None, None])[0] if isinstance(o.get("t"), list) else o.get("t")))
        te = parse_ts(o.get("t_end", o.get("t", [None, None])[1] if isinstance(o.get("t"), list) and len(o.get("t")) > 1 else o.get("t_end", o.get("t"))))
        if ts is None: continue
        if te is None or te < ts: te = ts + 2.0
        # chunk-relative correction heuristic (prompt asks absolute seconds; if clearly relative, add offset)
        if chunk_t0 > 0 and te <= (chunk_t1 - chunk_t0) + 10 and ts < chunk_t0: ts += chunk_t0; te += chunk_t0
        desc = str(o.get("description", o.get("text", o.get("desc", ""))))[:240]
        if not desc: continue
        ents = o.get("entities", []); ents = [str(e)[:40] for e in ents][:5] if isinstance(ents, list) else []
        state = str(o.get("state", "observed")).lower(); state = "inferred" if state in ("inferred", "infer", "hypothesis", "speculative") else "observed"
        out.append({"type": typ, "t_start": round(max(chunk_t0 - 5, min(chunk_t1 + 5, float(ts))), 2), "t_end": round(max(chunk_t0 - 5, min(chunk_t1 + 5, float(te))), 2), "description": desc, "entities": ents, "state": state,
                    "evidence": str(o.get("evidence", ""))[:160], "chunk_start_s": chunk_t0, "chunk_end_s": chunk_t1})
    return out
STOP = set("the a an and or of to in on at for with from by is are was were be been this that it its as at into over after before while then when what who which his her their he she they you your i we our not no but have has had will would can could about there here up down out off".split())
def words(s): return {w for w in re.findall(r"[a-z0-9]{3,}", (s or "").lower()) if w not in STOP}
def ground_event(ev, sub_entries):
    if not sub_entries: return None
    ws = words(ev["description"]); 
    if not ws: return None
    for t, txt in sub_entries:
        if ev["t_start"] - 5 <= t <= ev["t_end"] + 5 and (ws & words(txt)): return True
    return False

def run_event_extraction():
    random.seed(SEED)
    cache_p = OUT / "event_chunks_cache.json"
    try: cache = json.loads(cache_p.read_text(encoding="utf-8")) if cache_p.exists() else {}
    except Exception: cache = {}
    def save_cache():
        tmp = cache_p.with_suffix(".json.tmp"); tmp.write_text(json.dumps(cache, ensure_ascii=False), encoding="utf-8"); os.replace(tmp, cache_p)
    all_events = []; summary = {"schema": "engawa-stage8-teacher-events-v1", "videos": {}, "chunk_prompt_version": "s8_chunk5min_numeric_seconds_v1", "max_new_tokens": 650, "max_frames_per_chunk": 8}
    for vi, v in enumerate(EV_VIDEOS):
        key = v["key"]; meta = v["meta"]; dur = min(float(v["dur"]), 3600.0); ftimes = meta["frame_times"] if "frame_times" in meta else [round(i * dur / 8, 1) for i in range(8)]
        fd = v["frames_dir"]; sub_entries = []
        for ln in (v["subs"] or "").splitlines():
            m = re.match(r"\[(\d\d):(\d\d)\]\s*(.*)", ln.strip())
            if m: sub_entries.append((int(m.group(1)) * 60 + int(m.group(2)), m.group(3)))
        tot_sub_chars = len(v["subs"] or ""); vid_events = []; chunk_log = []
        n_chunks = max(1, int(math.ceil(dur / 300.0)))
        for ci in range(n_chunks):
            t0 = ci * 300.0; t1 = min(dur, t0 + 300.0)
            ck = f"{key}|{ci}"
            if ck in cache and isinstance(cache[ck].get("events"), list):
                vid_events += cache[ck]["events"]
                if cache[ck].get("chunk_log"): chunk_log.append(cache[ck]["chunk_log"])
                continue
            # pick up to 8 cached frames in chunk (if fewer, pick nearest frames)
            idxs = [i for i, t in enumerate(ftimes) if t0 <= t < t1][:8]
            if len(idxs) < 4:
                cand = sorted(range(len(ftimes)), key=lambda i: abs(ftimes[i] - (t0 + t1) / 2))[:min(6, len(ftimes))]; idxs = sorted(cand)
            sub_txt = fmt_sub_lines(v["subs"].splitlines(), t0, t1)[:2200]
            blocks = [{"kind": "text", "text": f"Extract structured events from the video chunk [{t0:.0f}s, {t1:.0f}s] of a longer video. Use ABSOLUTE integer/float seconds from the start of the whole video (never MM:SS). Output ONLY a JSON array (max 8 objects), each: {{\"type\": one of {sorted(EVENT_TYPES)}, \"t_start\": seconds, \"t_end\": seconds, \"description\": short factual description, \"entities\": [names], \"state\": \"observed\" or \"inferred\", \"evidence\": short basis}}. Prefer observed facts; mark guesses inferred.\n"}]
            if sub_txt.strip(): blocks.append({"kind": "text", "text": "Subtitles in this chunk:\n" + sub_txt + "\n"})
            blocks.append({"kind": "text", "text": "Frames sampled in this chunk (chronological):\n"})
            for i in idxs:
                blocks.append({"kind": "text", "text": f"[{ftimes[i]:.1f}s] "}); blocks.append({"kind": "image", "image": Image.open(fd / key / f"{i:02d}.jpg").convert("RGB")})
            blocks.append({"kind": "text", "text": f"Chunk range: {t0:.0f} to {t1:.0f} seconds. Return only the JSON array of events (max 8)."})
            try:
                load_model()
                raw, gs = generate(blocks, 650); evs = extract_json_events(raw, t0, t1)
                for e in evs: e["video_id"] = key; e["source"] = v["source"]
                vid_events += evs
                chunk_log.append({"chunk": ci, "t0": t0, "t1": t1, "n_events": len(evs), "raw_chars": len(raw), "new_tokens": gs["new_tokens"], "latency_s": gs["latency_s"], "truncated": gs["new_tokens"] >= 649})
                cache[ck] = {"events": evs, "chunk_log": chunk_log[-1]}; save_cache()
                log(f"EVENT {key} chunk {ci+1}/{n_chunks} [{t0:.0f},{t1:.0f}] events {len(evs)} tok {gs['new_tokens']} lat {gs['latency_s']}s (cached {len(cache)})")
            except Exception as e:
                log(f"EVENT ERR {key} chunk {ci}: {repr(e)[:150]}"); chunk_log.append({"chunk": ci, "error": repr(e)[:150]})
            if (ci + 1) % 4 == 0: gc.collect(); torch.cuda.empty_cache()
        # validate & grounding & compression
        grounded = [ground_event(e, sub_entries) for e in vid_events]; g_ok = sum(1 for g in grounded if g is True); g_eval = sum(1 for g in grounded if g is not None)
        js = "\n".join(json.dumps(e, ensure_ascii=False) for e in vid_events); comp = len(zlib.compress(js.encode("utf-8")))
        summary["videos"][key] = {"source": v["source"], "duration_s": round(dur, 1), "n_chunks": n_chunks, "n_events": len(vid_events), "events_per_min": round(len(vid_events) / max(1e-9, dur / 60), 3),
                                    "type_counts": dict(sorted(defaultdict(int, {t: sum(1 for e in vid_events if e["type"] == t) for t in sorted({e["type"] for e in vid_events})}).items())),
                                    "state_counts": {s: sum(1 for e in vid_events if e["state"] == s) for s in ("observed", "inferred")},
                                    "subtitle_chars": tot_sub_chars, "events_jsonl_bytes": len(js.encode("utf-8")), "events_zlib_bytes": comp, "compression_ratio_vs_subtitle_chars": round(comp / max(1, tot_sub_chars), 3), "events_per_min_expected_note": "chunk cap 8 events / 5min",
                                    "grounding_proxy_checked": g_eval, "grounding_proxy_hits": g_ok, "grounding_proxy_rate": round(g_ok / max(1, g_eval), 4) if g_eval else None, "chunks": chunk_log}
        all_events += vid_events; sj("teacher_events_s8.json", summary)
    # schema validation: own + projected Common Event v1
    schema = json.loads((PREV / "EVENT_SCHEMA.json").read_text(encoding="utf-8"))
    try:
        import jsonschema
    except ImportError:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "jsonschema"], check=False, timeout=240); import jsonschema
    valid_common = 0; valid_own = 0; invalid_examples = []
    for i, e in enumerate(all_events):
        ok_own = all(k in e for k in ("type", "t_start", "t_end", "description")) and e["type"] in EVENT_TYPES and isinstance(e["t_start"], (int, float)) and e["t_end"] >= e["t_start"]
        valid_own += int(ok_own)
        ce = {"event_id": f"teacher_{i}", "session_id": "stage8_teacher", "event_type": COMMON_MAP[e["type"]], "media_ms": int(e["t_start"] * 1000), "available_ms": int(e["t_end"] * 1000) + 1000, "source": "teacher_model", "confidence": 0.6 if e["state"] == "observed" else 0.35,
              "entity_ids": [re.sub(r"[^a-zA-Z0-9_]+", "_", x)[:32] or "entity" for x in (e.get("entities") or [])][:5] or ["scene"], "attributes": {"description": e["description"], "kind": e["type"], "t_end_ms": int(e["t_end"] * 1000), "evidence": e.get("evidence", ""), "video_id": e["video_id"]}, "evidence_ids": [], "expires_at": None, "model_version": "Qwen3-VL-4B-Instruct", "state": "observed" if e["state"] == "observed" else "inferred"}
        try: jsonschema.validate(ce, schema); valid_common += 1
        except Exception as ex:
            if len(invalid_examples) < 8: invalid_examples.append({"event": e, "error": str(ex)[:160]})
    summary["validation"] = {"n_events": len(all_events), "own_schema_valid": valid_own, "own_schema_valid_rate": round(valid_own / max(1, len(all_events)), 4), "common_event_v1_projected_valid": valid_common, "common_event_v1_valid_rate": round(valid_common / max(1, len(all_events)), 4), "invalid_examples": invalid_examples[:4]}
    summary["totals"] = {"n_events": len(all_events), "type_counts": dict(sorted(defaultdict(int, {t: sum(1 for e in all_events if e["type"] == t) for t in sorted({e["type"] for e in all_events})}).items())), "state_counts": {s: sum(1 for e in all_events if e["state"] == s) for s in ("observed", "inferred")}}
    sj("teacher_events_s8.json", summary)
    (OUT / "teacher_events_all.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in all_events), encoding="utf-8")
    # human review candidates CSV (40 events stratified)
    import csv
    rng = random.Random(SEED); samp = rng.sample(all_events, min(40, len(all_events)))
    with open(OUT / "teacher_event_review_candidates.csv", "w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=["video_id", "t_start", "t_end", "type", "state", "description", "evidence", "review_status", "human_verdict", "notes"]); w.writeheader()
        for e in samp: w.writerow({"video_id": e["video_id"], "t_start": e["t_start"], "t_end": e["t_end"], "type": e["type"], "state": e["state"], "description": e["description"], "evidence": e.get("evidence", ""), "review_status": "pending_human_review", "human_verdict": "", "notes": ""})
    log("EVENT EXTRACTION DONE " + json.dumps(summary["totals"]) + " valid_rate " + str(summary["validation"]["common_event_v1_valid_rate"]))
    return summary, all_events

# ---------------- B) narrative evaluation (AI-authored; NOT human GT; contamination controls) ----------------
NARR_MC = [
 {"id": "tos_1", "film": "tos", "ability": "causal", "q": "Why does the robot army attack the group in Tears of Steel?", "opts": ["It was ordered to stop the experiment", "A virus corrupted its command", "It mistook them for intruders", "It wanted the time machine"], "ans": 0},
 {"id": "tos_2", "film": "tos", "ability": "person_relation", "q": "What is the relationship between Celia and Thom in Tears of Steel?", "opts": ["Siblings", "Former romantic partners", "Doctor and patient", "Strangers who just met"], "ans": 1},
 {"id": "tos_3", "film": "tos", "ability": "temporal", "q": "In Tears of Steel, which event happens first chronologically in the film's story?", "opts": ["The robot attack on the lab", "Thom's failed attempt to recreate Celia", "The future team arrives in the past", "Celia loses her arm"], "ans": 1},
 {"id": "tos_4", "film": "tos", "ability": "foreshadow", "q": "Which earlier detail foreshadows the danger of the memory reconstruction experiment?", "opts": ["The warning about repeating the past", "The broken coffee machine", "The missing cat poster", "The radio broadcast"], "ans": 0},
 {"id": "tos_5", "film": "tos", "ability": "prediction", "q": "What do the future soldiers intend to do after arriving in the past?", "opts": ["Destroy the city", "Retrieve Thom and prevent the disaster", "Rescue Celia from the hospital", "Steal the robot army"], "ans": 1},
 {"id": "tos_6", "film": "tos", "ability": "contradiction", "q": "Which statement best describes Celia's arm in Tears of Steel?", "opts": ["She has two healthy arms throughout", "She is missing an arm in the reconstructed scenes", "She has a robotic arm in the past", "Her arm is healed by the robots"], "ans": 1},
 {"id": "night_1", "film": "night", "ability": "causal", "q": "Why does Ben want to stay in the farmhouse during the early part of Night of the Living Dead?", "opts": ["He believes the house is the safest shelter", "He owns the house", "He is waiting for his family", "He wants to trap the ghouls"], "ans": 0},
 {"id": "night_2", "film": "night", "ability": "person_relation", "q": "How are Barbra and Johnny related in Night of the Living Dead?", "opts": ["Husband and wife", "Brother and sister", "Father and daughter", "Neighbors"], "ans": 1},
 {"id": "night_3", "film": "night", "ability": "temporal", "q": "In the opening sequence of Night of the Living Dead, what happens to Johnny?", "opts": ["He is killed by a ghoul and falls", "He runs to get help and returns", "He stays in the car until morning", "He hides in the attic"], "ans": 0},
 {"id": "night_4", "film": "night", "ability": "important_event", "q": "What event turns the group's plan at the farmhouse from defense into chaos?", "opts": ["The truck catches fire", "The ghouls break through the barricade and the house is overrun", "The radio stops working", "Harry locks everyone in the cellar"], "ans": 1},
 {"id": "night_5", "film": "night", "ability": "foreshadow", "q": "Which detail early in the film hints at how the farmhouse survivors will be overwhelmed?", "opts": ["The boarded windows and doors are makeshift and weak", "The cellar is full of food", "The telephone keeps ringing", "The ghouls are afraid of fire"], "ans": 0},
 {"id": "night_6", "film": "night", "ability": "prediction", "q": "What does the radio report suggest about the ghouls in Night of the Living Dead?", "opts": ["They can be cured with medicine", "They are dead bodies that have risen and can be stopped by destroying the brain", "They only attack at night", "They are concentrated in one city"], "ans": 1},
 {"id": "sintel_1", "film": "sintel", "ability": "causal", "q": "Why does Sintel leave the city to search for the dragon Scales?", "opts": ["Scales was captured by a larger dragon", "Scales was taken by raiders after she left it", "Scales flew away on its own to migrate", "A hunter bought Scales from her"], "ans": 1},
 {"id": "sintel_2", "film": "sintel", "ability": "temporal", "q": "In Sintel, what happens to Sintel during her long search?", "opts": ["She grows older and her appearance changes", "She stays the same age", "She forgets her name", "She returns home immediately"], "ans": 0},
 {"id": "sintel_3", "film": "sintel", "ability": "foreshadow", "q": "What earlier injury foreshadows the scar Sintel carries later in life?", "opts": ["A burn from a campfire", "A wound to her shoulder from the dragon attack", "A fall from a cliff", "A fight in the city arena"], "ans": 1},
 {"id": "sintel_4", "film": "sintel", "ability": "prediction", "q": "What is the tragic outcome when Sintel finally finds the grown dragon?", "opts": ["She kills him without realizing who he is", "He takes her back to the city", "They defeat the larger dragon together", "She gives up and leaves"], "ans": 0},
]
NARR_FREE = [
 {"id": "free_tos_1", "film": "tos", "q": "In 2-3 sentences, explain the central conflict of Tears of Steel and how it is resolved.", "keywords": ["thom", "celia", "robot", "past", "future", "memory", "destroy"]},
 {"id": "free_night_1", "film": "night", "q": "In 2-3 sentences, describe how the survivors in Night of the Living Dead organize themselves and what goes wrong.", "keywords": ["ben", "harry", "cellar", "windows", "boards", "ghouls", "overrun", "fire"]},
 {"id": "free_sintel_1", "film": "sintel", "q": "In 2-3 sentences, explain the relationship between Sintel and the dragon and its tragic consequence.", "keywords": ["scales", "dragon", "search", "grown", "kills", "dies", "old", "finds"]},
 {"id": "free_general_ane", "film": "tos", "q": "What visual or dialogue evidence in the film shows that the future mission is urgent?", "keywords": ["robot", "attack", "future", "time", "warning", "army", "destroy"]},
]
def run_narrative():
    ncache_p = OUT / "narrative_rows_cache.json"
    try: ncache = json.loads(ncache_p.read_text(encoding="utf-8")) if ncache_p.exists() else {}
    except Exception: ncache = {}
    def save_ncache():
        tmp = ncache_p.with_suffix(".json.tmp"); tmp.write_text(json.dumps(ncache, ensure_ascii=False), encoding="utf-8"); os.replace(tmp, ncache_p)
    # build film frames & subtitle/events for films (TOS full, Night 0-60min, Sintel full)
    films = {}
    for key, path, dur, srt in [("tos", next((p for p in [WORK / "media" / "tos.mp4", WORK / "media" / "tos.mov"] if p.exists()), WORK / "media" / "tos.mp4"), 734.0, "https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt"), ("night", WORK / "media" / "night.mp4", 3600.0, "https://archive.org/download/night_of_the_living_dead_dvd/Night.asr.srt"), ("sintel", WORK / "media" / "sintel.mp4", 888.0, None)]:
        if not path.exists(): continue
        times = sample_frames(key, path, dur); fd = FILM_FRAMES / key
        subs = ""
        if srt:
            sp = WORK / f"{key}_full.srt"
            if not sp.exists():
                r = requests.get(srt, timeout=120, headers={"User-Agent": "EngawaStage8Research/1.0"}); sp.write_bytes(r.content)
            sub_txt, _ = parse_srt(sp.read_text(encoding="utf-8", errors="ignore")[:600000]); subs = sub_txt
        films[key] = {"times": times, "dir": fd, "subs": subs, "dur": dur}
    # events per film from extraction output if available
    ev_path = OUT / "teacher_events_all.jsonl"; events_by_film = defaultdict(list)
    if ev_path.exists():
        for ln in ev_path.read_text(encoding="utf-8").splitlines():
            try: e = json.loads(ln); events_by_film[e["video_id"]].append(e)
            except Exception: pass
    def events_text(film):
        evs = events_by_film.get(film, [])
        return "\n".join(f"[{e['t_start']:.0f}-{e['t_end']:.0f}s] ({e['type']},{e['state']}) {e['description']}" for e in evs[:80])[:5000]
    # build task list: each MC/free x conditions applicable
    conds = ["frames32", "frames32_subs", "frames32_subs_events", "question_only"]
    tasks = []
    for item in NARR_MC:
        film = item["film"]
        if film not in films: continue
        for cond in conds:
            if cond == "frames32_subs_events" and film not in events_by_film: continue
            tasks.append({"kind": "mc", "item": item, "cond": cond, "film": film})
    for item in NARR_FREE:
        film = item["film"]
        if film not in films: continue
        for cond in ["frames32", "frames32_subs"]:
            tasks.append({"kind": "free", "item": item, "cond": cond, "film": film})
    log(f"narrative tasks {len(tasks)}")
    rows = []
    for ti, t in enumerate(tasks):
        film = t["film"]; f = films[film]; item = t["item"]; cond = t["cond"]
        nkey = f"{t['kind']}|{item['id']}|{cond}"
        if nkey in ncache:
            rows.append(ncache[nkey]); continue
        blocks = []
        if cond == "question_only":
            blocks.append({"kind": "text", "text": "Answer the following multiple-choice question about a film from your own knowledge only; no video or transcript is provided.\n"})
        else:
            blocks.append({"kind": "text", "text": f"You are given 32 frames sampled uniformly from the film ({f['dur']/60:.1f} minutes).\n"})
            if cond in ("frames32_subs", "frames32_subs_events") and f["subs"].strip():
                blocks.append({"kind": "text", "text": "Transcript/subtitles:\n" + f["subs"] + "\n"})
            if cond == "frames32_subs_events":
                blocks.append({"kind": "text", "text": "Structured event notes (teacher-extracted; may contain errors):\n" + events_text(film) + "\n"})
            idxs = np.round(np.linspace(0, len(f["times"]) - 1, 32)).astype(int)
            for i in idxs: blocks.append({"kind": "image", "image": Image.open(f["dir"] / f"{int(i):02d}.jpg").convert("RGB")})
        if t["kind"] == "mc":
            qtext = "\nQuestion: " + item["q"] + "\nOptions:\n" + "".join(f"{chr(65+j)}. {o}\n" for j, o in enumerate(item["opts"])) + "\nAnswer with only the single letter (A, B, C, D) of the correct option."
            blocks.append({"kind": "text", "text": qtext})
            try:
                load_model()
                raw, gs = generate(blocks, 10); pi = parse_choice(raw, 4); correct = (pi == item["ans"])
                row = {"kind": "mc", "id": item["id"], "film": film, "ability": item["ability"], "cond": cond, "correct": bool(correct), "parsed": pi, "answer": item["ans"], "raw": raw[:80], "latency_s": gs["latency_s"]}; rows.append(row); ncache[nkey] = row; save_ncache()
            except Exception as e: rows.append({"kind": "mc", "id": item["id"], "film": film, "ability": item["ability"], "cond": cond, "correct": False, "error": repr(e)[:120]})
        else:
            blocks.append({"kind": "text", "text": "\n" + item["q"] + "\nAnswer in at most 35 words."})
            try:
                load_model()
                raw, gs = generate(blocks, 56); low = raw.lower(); hit = sum(1 for k in item["keywords"] if k.lower() in low); ok = hit >= max(2, len(item["keywords"]) // 4)
                row = {"kind": "free", "id": item["id"], "film": film, "cond": cond, "keyword_hits": hit, "keywords": item["keywords"], "keyword_ok": bool(ok), "answer": raw.strip()[:300], "latency_s": gs["latency_s"]}; rows.append(row); ncache[nkey] = row; save_ncache()
            except Exception as e: rows.append({"kind": "free", "id": item["id"], "film": film, "cond": cond, "keyword_ok": False, "error": repr(e)[:120]})
        if (ti + 1) % 10 == 0 or ti == len(tasks) - 1:
            log(f"narr {ti+1}/{len(tasks)} last {rows[-1].get('cond')} {rows[-1].get('correct', rows[-1].get('keyword_ok'))}")
            gc.collect(); torch.cuda.empty_cache()
    # aggregate
    agg = defaultdict(lambda: {"n": 0, "correct": 0}); free_agg = defaultdict(lambda: {"n": 0, "ok": 0})
    for r in rows:
        if r["kind"] == "mc": k = f"{r['cond']}|{r.get('ability', 'all')}"; agg[k]["n"] += 1; agg[k]["correct"] += int(bool(r.get("correct")))
        else: free_agg[r["cond"]]["n"] += 1; free_agg[r["cond"]]["ok"] += int(bool(r.get("keyword_ok")))
    out = {"schema": "engawa-stage8-narrative-v1", "note": "AI-authored questions (NOT human GT) on famous public films; question_only control detects memorization/contamination. Treat as exploratory with contamination warning.", "n_items_mc": len(NARR_MC), "n_items_free": len(NARR_FREE), "mc_overall": {k: {"n": v["n"], "correct": v["correct"], "accuracy": round(v["correct"] / max(1, v["n"]), 4)} for k, v in sorted(agg.items())}, "free_keyword": {k: {"n": v["n"], "ok": v["ok"], "rate": round(v["ok"] / max(1, v["n"]), 4)} for k, v in sorted(free_agg.items())}, "rows": rows}
    sj("narrative_s8.json", out); log("NARRATIVE DONE " + json.dumps(out["mc_overall"])[:500])
    return out

if __name__ == "__main__":
    # upload schema requirement: /content/s8_prev/EVENT_SCHEMA.json (ensure exists; else copy from local not possible here)
    try:
        ev_sum, ev_all = run_event_extraction()
    except Exception as e:
        import traceback; log("EVENT EXTRACTION ERR " + repr(e)[:200] + traceback.format_exc()[-600:])
    try:
        narr = run_narrative()
    except Exception as e:
        import traceback; log("NARRATIVE ERR " + repr(e)[:200] + traceback.format_exc()[-600:]); sj("narrative_s8.json", {"error": repr(e)})
    log("TEACHER PHASE DONE " + str(round(time.time() - t_all, 1)))
    print("FINAL_TEACHER=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*")) if p.is_file()})[:800])
