"""Stage-8 Phase 6/7: Qwen3-VL-4B-Instruct evaluation on QA-520 (LongVideoBench val) + VMME fusion subset (T4 fp16).
Conditions (resumable, saved after each prediction to /content/s8_outputs/longvideo/eval_predictions.json):
  LVB QA-520 (all): frames32, subs_only, frames32_subs
  LVB subset 100 (stratified): frames16, frames64, frames32_time, adaptive32, question_only
  VMME fusion (45 Q / 15 videos): frames32, subs_only_ideal, frames32_subs_ideal, asr_only, frames32_subs_asr, frames32_subs_ideal_audio_raw, frames32_subs_ideal_audio_gated, frames32_subs_ideal_audio_random (contradictory/noisy audio tags: random tags with low confidence, tests gating)
Env: S8_LV_JOBS=main,ablation,vmme ; S8_LV_LIMIT=N optional cap per job for smoke test.
"""
import gc, json, math, os, random, re, time
from collections import defaultdict
from pathlib import Path
import numpy as np, torch
from PIL import Image

OUT = Path("/content/s8_outputs/longvideo"); OUT.mkdir(parents=True, exist_ok=True)
PREP = Path("/content/s8_outputs/data_prep"); LVP = Path("/content/s8_outputs/longvideo_prep")
WORK = Path("/content/s8_work"); LVB_FRAMES = WORK / "lvb_frames"; VMME_FRAMES = WORK / "vmme_frames"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
RES_PATH = OUT / "eval_predictions.json"
SEED = 808
model = None; processor = None; image_token_id = None

def load_model():
    global model, processor, image_token_id
    if model is not None: return
    import subprocess as _sp, sys as _sys
    try:
        import accelerate  # noqa: F401
    except Exception:
        _sp.run([_sys.executable, "-m", "pip", "install", "-q", "accelerate"], check=False, timeout=240)
    from transformers import AutoProcessor
    hf_id = "Qwen/Qwen3-VL-4B-Instruct"
    try: processor = AutoProcessor.from_pretrained(hf_id)
    except ImportError as pe:
        if "num2words" in str(pe):
            _sp.run([_sys.executable, "-m", "pip", "install", "-q", "num2words"], check=False, timeout=240); processor = AutoProcessor.from_pretrained(hf_id)
        else: raise
    t0 = time.time()
    try:
        from transformers import Qwen3VLForConditionalGeneration as Cls
    except Exception:
        from transformers import AutoModelForImageTextToText as Cls
    gc.collect(); torch.cuda.empty_cache()
    last_err = None
    for kw in ({"attn_implementation": "sdpa", "dtype": torch.float16}, {"attn_implementation": "sdpa", "torch_dtype": torch.float16}):
        try:
            # device_map cuda: shard-by-shard load straight to GPU (avoids 8.9GB CPU RAM copy + cast peak that OOM-killed the kernel)
            model = Cls.from_pretrained(hf_id, device_map={"": "cuda"}, low_cpu_mem_usage=True, **kw); last_err = None; break
        except TypeError as e:
            last_err = e; log(f"load kw {list(kw)} TypeError {e!r}"); model = None
    if model is None:
        log(f"Qwen3VL device_map load failed {last_err!r}; fallback CPU load")
        model = Cls.from_pretrained(hf_id, attn_implementation="sdpa", torch_dtype=torch.float16).to("cuda")
    model.eval(); image_token_id = getattr(processor, "image_token_id", None) or getattr(getattr(processor, "tokenizer", None), "image_token_id", None)
    gc.collect(); torch.cuda.empty_cache()
    log(f"Qwen3-VL-4B loaded in {time.time()-t0:.0f}s vram {torch.cuda.memory_allocated()/1e9:.2f}GB")
    sz = OUT / "model_info.json"; sz.write_text(json.dumps({"hf_id": hf_id, "license": "Apache-2.0", "quant": "fp16", "gpu": torch.cuda.get_device_name(0), "torch": torch.__version__, "transformers": __import__("transformers").__version__, "load_s": round(time.time()-t0, 1), "loader": "device_map_cuda_low_cpu_mem"}, indent=2))

def parse_choice(text, n_options):
    s = (text or "").strip()
    if not s: return None, ""
    valid = [chr(65 + i) for i in range(n_options)]
    pats = [r"(?:answer|option|choice|correct answer)\s*(?:is|:|\-|=)?\s*\**\(?([A-Za-z])\)?\**", r"^\s*[\*\(\[]*([A-Za-z])[\*\)\]]*(?:[\.\):\s]|$)", r"\b([A-Z])[\.\)]\s", r"\b([A-Z])\b"]
    for pi, p in enumerate(pats):
        m = re.search(p, s, flags=re.I if pi == 0 else 0)
        if m:
            L = m.group(1).upper()
            if L in valid: return valid.index(L), L
    return None, ""

def uniform_idxs(n_total=64, n=32):
    if n <= 0: return []
    idxs = np.round(np.linspace(0, n_total - 1, n)).astype(int); out = []
    for i in idxs:
        if not out or int(i) != out[-1]: out.append(int(i))
    return out

_adaptive_cache = {}
def adaptive_idxs(key, frames_dir, n=32):
    if key in _adaptive_cache: return _adaptive_cache[key]
    # frame-diff score between consecutive cached frames (thumbnails), pick top half by score + uniform fill
    imgs = []
    for i in range(64):
        p = frames_dir / key / f"{i:02d}.jpg"
        im = Image.open(p).convert("L").resize((64, 36)); imgs.append(np.asarray(im, dtype=np.float32) / 255.0)
    diffs = np.array([0.0] + [float(np.mean(np.abs(imgs[i] - imgs[i - 1]))) for i in range(1, 64)])
    order = np.argsort(-diffs); chosen = []
    for i in order:
        if len(chosen) >= n // 2: break
        if all(abs(int(i) - c) >= 2 for c in chosen): chosen.append(int(i))
    for i in uniform_idxs(64, n):
        if len(chosen) >= n: break
        if i not in chosen: chosen.append(int(i))
    for i in range(64):
        if len(chosen) >= n: break
        if i not in chosen: chosen.append(i)
    out = sorted(chosen[:n]); _adaptive_cache[key] = out; return out

def fmt_ts(t): return f"{int(t // 60):02d}:{int(t % 60):02d}"

def build_blocks(meta, frames_dir, cond, question, candidates):
    key = meta["key"]; n = int(cond.get("frames", 0)); adaptive = bool(cond.get("adaptive", False))
    idxs = adaptive_idxs(key, frames_dir, n) if adaptive else uniform_idxs(len(meta["frame_times"]), n)
    use_time = bool(cond.get("time", False)); dur = meta.get("clip_end_s", meta.get("duration_s", 0)) or 0
    blocks = []
    if cond.get("question_only"):
        blocks.append({"kind": "text", "text": "You are given a multiple-choice question about a video. Answer from your own knowledge only; no video, audio or transcript is provided.\n"})
    elif n > 0:
        if use_time: blocks.append({"kind": "text", "text": f"Video duration: {dur:.1f} seconds ({dur/60.0:.1f} minutes). The {len(idxs)} frames below are sampled {'adaptively (scene-change peaks + uniform fill)' if adaptive else 'uniformly'} across the video; each frame is preceded by its timestamp [MM:SS].\n"})
        else: blocks.append({"kind": "text", "text": f"You are given {len(idxs)} frames sampled {'adaptively (high visual-change frames + uniform fill)' if adaptive else 'uniformly'} from a video.\n"})
    else:
        blocks.append({"kind": "text", "text": "You are given a transcript/subtitles of a video (no frames).\n"})
    sub_mode = cond.get("subs")
    if sub_mode:
        if sub_mode == "ideal_lvb": st = meta.get("subtitle_text", "")
        elif sub_mode == "ideal_vmme": st = meta.get("subtitle_text_ideal", "")
        elif sub_mode == "asr": st = meta.get("asr_text", "")
        elif sub_mode == "ocr": st = meta.get("ocr_text", "")
        else: st = ""
        if sub_mode == "asr": blocks.append({"kind": "text", "text": "ASR transcript (automatically recognized, may contain errors):\n" + (st.strip() or "(empty)") + "\n"})
        elif sub_mode == "ocr": blocks.append({"kind": "text", "text": "OCR text from sampled frames (automated, may be noisy/incomplete):\n" + (st.strip() or "(empty)") + "\n"})
        else: blocks.append({"kind": "text", "text": "Transcript/subtitles:\n" + (st.strip() or "(no transcript available)") + "\n"})
    audio_mode = cond.get("audio")
    if audio_mode:
        if audio_mode == "raw": at = meta.get("audio_event_text_raw", "")
        elif audio_mode == "gated": at = meta.get("audio_event_text_gated", "")
        elif audio_mode == "random":
            rng = random.Random(hash(key) & 0xffff)
            names = ["Laughter", "Speech", "Music", "Dog", "Vehicle", "Footsteps", "Rain", "Alarm", "Gunshot", "Applause", "Siren", "Explosion", "Bird", "Wind", "Door"]
            lines = []
            for b in range(0, int(dur) + 1, 30):
                sel = rng.sample(names, 3); lines.append(f"[{fmt_ts(b)}] " + ", ".join(f"{s}(conf 0.22)" for s in sel))
            at = "\n".join(lines); audio_mode_label = "unverified low-confidence audio tags (randomly perturbed / contradictory)"
        if audio_mode == "raw": blocks.append({"kind": "text", "text": "Automated audio event tags (noisy; top tags per 30-second block):\n" + (at.strip() or "(no events detected)") + "\n"})
        elif audio_mode == "gated": blocks.append({"kind": "text", "text": "Confidence-filtered audio event tags (only tags with confidence >= 0.5; top tags per 30-second block):\n" + (at.strip() or "(no high-confidence audio events)") + "\n"})
        else: blocks.append({"kind": "text", "text": f"Automated audio event tags (noisy; top tags per 30-second block):\n{at}\n"})
    for i in idxs:
        if use_time: blocks.append({"kind": "text", "text": f"[{fmt_ts(meta['frame_times'][i])}] "})
        im = Image.open(frames_dir / key / f"{i:02d}.jpg").convert("RGB")
        blocks.append({"kind": "image", "image": im})
    qtext = "\nQuestion: " + question + "\nOptions:\n"; letters = []
    for j, c in enumerate(candidates):
        L = chr(65 + j); letters.append(L); qtext += f"{L}. {c}\n"
    qtext += "\nAnswer with only the single letter (" + ", ".join(letters) + ") of the correct option."
    blocks.append({"kind": "text", "text": qtext})
    stats = {"n_frames": len(idxs), "frame_indices": idxs, "time": use_time, "subs": sub_mode or False, "audio": audio_mode or False, "question_only": bool(cond.get("question_only")),
             "subtitle_chars_used": sum(len(b["text"]) for b in blocks if b["kind"] == "text" and ("Transcript" in b["text"][:40] or "ASR transcript" in b["text"][:30] or "OCR text" in b["text"][:20])),
             "audio_chars_used": sum(len(b["text"]) for b in blocks if b["kind"] == "text" and "audio event tags" in b["text"][:70])}
    return blocks, stats

def generate(blocks, max_new_tokens=12):
    content = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image", "image": b["image"]}) for b in blocks]
    messages = [{"role": "user", "content": content}]
    try:
        inputs = processor.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt").to("cuda")
    except Exception:
        content2 = [({"type": "text", "text": b["text"]} if b["kind"] == "text" else {"type": "image"}) for b in blocks]; imgs = [b["image"] for b in blocks if b["kind"] == "image"]
        text = processor.apply_chat_template([{"role": "user", "content": content2}], tokenize=False, add_generation_prompt=True)
        inputs = processor(text=[text], images=imgs if imgs else None, padding=True, return_tensors="pt").to("cuda")
    n_in = int(inputs["input_ids"].shape[1]); vis = None
    try:
        if image_token_id is not None: vis = int((inputs["input_ids"] == image_token_id).sum().item())
    except Exception: pass
    t0 = time.time()
    with torch.inference_mode(): out = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    lat = time.time() - t0; new_ids = out[0, n_in:]; raw = processor.decode(new_ids, skip_special_tokens=True)
    return raw, {"input_tokens": n_in, "visual_tokens": vis, "new_tokens": int(new_ids.shape[0]), "latency_s": round(lat, 3), "vram_max_alloc_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2)}

# ---------------- load data ----------------
meta_all = json.loads((LVP / "media_meta.json").read_text(encoding="utf-8"))
qad = json.loads((PREP / "qa520_questions.json").read_text(encoding="utf-8")); lvb_q = qad["questions"]; lvb_v = qad["videos"]
vm = json.loads((LVP / "vmme_fusion_questions.json").read_text(encoding="utf-8")) if (LVP / "vmme_fusion_questions.json").exists() else {"questions": [], "videos": []}
lvb_meta = meta_all["lvb"]; vm_meta = meta_all["vmme"]
# stratified 100-Q subset for ablations (by duration_group x topic_category)
rng = random.Random(SEED); byg = defaultdict(list)
for q in lvb_q: byg[(q["duration_group"], q.get("topic_category"))].append(q)
sub = []
for k in sorted(byg):
    arr = byg[k][:]; rng.shuffle(arr); sub += arr[:max(1, int(round(100 * len(arr) / len(lvb_q))))]
rng.shuffle(sub); sub = sub[:100]
sub_ids = {q["qa_id"] for q in sub}

LVB_CONDS = {
    "frames32": {"frames": 32}, "subs_only": {"frames": 0, "subs": "ideal_lvb"}, "frames32_subs": {"frames": 32, "subs": "ideal_lvb"},
    "frames16": {"frames": 16}, "frames64": {"frames": 64}, "frames32_time": {"frames": 32, "time": True}, "adaptive32": {"frames": 32, "adaptive": True}, "question_only": {"frames": 0, "question_only": True},
}
VMME_CONDS = {
    "frames32": {"frames": 32}, "subs_only_ideal": {"frames": 0, "subs": "ideal_vmme"}, "frames32_subs_ideal": {"frames": 32, "subs": "ideal_vmme"},
    "asr_only": {"frames": 0, "subs": "asr"}, "frames32_subs_asr": {"frames": 32, "subs": "asr"},
    "frames32_subs_ideal_audio_raw": {"frames": 32, "subs": "ideal_vmme", "audio": "raw"}, "frames32_subs_ideal_audio_gated": {"frames": 32, "subs": "ideal_vmme", "audio": "gated"},
    "frames32_subs_ideal_audio_random": {"frames": 32, "subs": "ideal_vmme", "audio": "random"},
}

def tasks_for(job):
    out = []
    if job == "main":
        for cond in ["frames32", "subs_only", "frames32_subs"]:
            for q in lvb_q: out.append({"dataset": "lvb", "condition": cond, "qa_id": q["qa_id"], "video_id": q["video_id"], "question": q["question"], "candidates": q["candidates"], "correct_choice": q["correct_choice"], "question_category": q.get("question_category"), "topic_category": q.get("topic_category"), "duration_group": q.get("duration_group"), "duration_s": q.get("duration_s"), "level": q.get("level")})
    elif job == "ablation":
        for cond in ["frames16", "frames64", "frames32_time", "adaptive32", "question_only"]:
            for q in lvb_q:
                if q["qa_id"] not in sub_ids: continue
                out.append({"dataset": "lvb", "condition": cond, "qa_id": q["qa_id"], "video_id": q["video_id"], "question": q["question"], "candidates": q["candidates"], "correct_choice": q["correct_choice"], "question_category": q.get("question_category"), "topic_category": q.get("topic_category"), "duration_group": q.get("duration_group"), "duration_s": q.get("duration_s"), "level": q.get("level"), "ablation_subset": True})
    elif job == "vmme":
        for cond in VMME_CONDS:
            for q in vm["questions"]:
                out.append({"dataset": "vmme", "condition": cond, "qa_id": q["qa_id"], "video_id": q["video_id"], "question": q["question"], "candidates": q["candidates"], "correct_choice": q["correct_choice"], "question_category": q.get("task_type"), "topic_category": q.get("domain"), "duration_group": q.get("duration_cat"), "duration_s": (vm_meta.get(q["video_id"], {}) or {}).get("duration_s"), "level": q.get("sub_category")})
    return out

if __name__ == "__main__":
    jobs = os.environ.get("S8_LV_JOBS", "main,ablation,vmme").split(",")
    limit = int(os.environ.get("S8_LV_LIMIT", "0"))
    existing = {}
    if RES_PATH.exists():
        try:
            old = json.loads(RES_PATH.read_text(encoding="utf-8"))
            for p in old.get("predictions", []): existing[(p["dataset"], p["condition"], p["qa_id"])] = p
        except Exception as e: log("resume read failed " + repr(e)[:120])
    log(f"resume existing {len(existing)} predictions")
    tasks = []
    for j in jobs:
        ts = tasks_for(j)
        if limit > 0 and j == "main": ts = ts[:limit * 3]  # quick smoke
        elif limit > 0 and j == "ablation": ts = ts[:limit * 2]
        elif limit > 0 and j == "vmme": ts = ts[:limit]
        tasks += ts
    pending = [t for t in tasks if (t["dataset"], t["condition"], t["qa_id"]) not in existing]
    log(f"tasks {len(tasks)} pending {len(pending)} jobs {jobs}")
    preds = list(existing.values())
    result = {"schema": "engawa-stage8-longvideo-eval-v1", "model": {"hf_id": "Qwen/Qwen3-VL-4B-Instruct", "license": "Apache-2.0", "quant": "fp16"}, "gpu": torch.cuda.get_device_name(0) if torch.cuda.is_available() else "cpu", "predictions": []}
    def save():
        tmp = RES_PATH.with_suffix(".json.tmp"); result["predictions"] = preds; result["n_predictions"] = len(preds); tmp.write_text(json.dumps(result, ensure_ascii=False), encoding="utf-8"); os.replace(tmp, RES_PATH)
    save()
    if pending:
        load_model()
        t0 = time.time()
        for i, t in enumerate(pending):
            ds = t["dataset"]; vid = t["video_id"]
            if ds == "lvb":
                meta = lvb_meta.get(vid); fdir = LVB_FRAMES; cond = LVB_CONDS[t["condition"]]
            else:
                meta = vm_meta.get(vid); fdir = VMME_FRAMES; cond = VMME_CONDS[t["condition"]]
            if not meta or "error" in meta:
                log(f"missing meta {ds} {vid}"); continue
            try:
                blocks, stats = build_blocks(meta, fdir, cond, t["question"], t["candidates"])
                raw, gs = generate(blocks, 12); idx, letter = parse_choice(raw, len(t["candidates"]))
                pr = {**stats, **gs, "raw_output": raw[:300], "parsed_index": idx, "parsed_letter": letter}
            except Exception as e:
                import traceback; log(f"PRED ERR {ds} {t['condition']} {t['qa_id']}: {e!r} {traceback.format_exc()[-500:]}")
                pr = {"error": repr(e), "parsed_index": None, "raw_output": "", "latency_s": None}
                if torch.cuda.is_available(): torch.cuda.empty_cache()
            rec = {k: v for k, v in t.items() if k not in ("question", "candidates")}; rec.update({"question": t["question"], "candidates": t["candidates"], "parsed_index": pr.get("parsed_index"), "parsed_letter": pr.get("parsed_letter"), "correct": bool(pr.get("parsed_index") == t["correct_choice"]), **{k: v for k, v in pr.items() if k != "parsed_index"}})
            preds.append(rec); existing[(ds, t["condition"], t["qa_id"])] = rec
            if (i + 1) % 10 == 0 or i == len(pending) - 1:
                save()
                recent = preds[-20:]; acc = sum(1 for p in recent if p.get("correct")) / max(1, len(recent))
                log(f"progress {i+1}/{len(pending)} total {len(preds)} last20_acc {acc:.3f} elapsed {(time.time()-t0)/60:.1f}min")
            elif (i + 1) % 50 == 0: save()
        try:
            del model; gc.collect(); torch.cuda.empty_cache()
        except Exception: pass
    save()
    # summary
    def summ(preds_):
        g = defaultdict(lambda: [0, 0, 0])
        for p in preds_:
            keys = [(f"{p['dataset']}|{p['condition']}", "all"), (f"{p['dataset']}|{p['condition']}|bucket", str(p.get("duration_group"))), (f"{p['dataset']}|{p['condition']}|topic", str(p.get("topic_category")))]
            for k, vv in keys:
                g[(k, vv)][0] += 1; g[(k, vv)][1] += int(bool(p.get("correct"))); g[(k, vv)][2] += int(p.get("parsed_index") is None)
        return {f"{k[0]}::{k[1]}": {"n": v[0], "correct": v[1], "accuracy": round(v[1] / max(1, v[0]), 4), "invalid": v[2]} for k, v in sorted(g.items())}
    sj("eval_summary.json", {"n_predictions": len(preds), "summary": summ(preds), "note": "Qwen3-VL-4B-Instruct fp16 T4; LVB QA-520 independent of Long-Video Teacher Lab; VMME fusion subset new videos; resumable raw predictions in eval_predictions.json"})
    log("LONGVIDEO EVAL DONE " + str(len(preds)))
    print("FINAL_LVEVAL=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*")) if p.is_file()})[:800])
