"""Stage-2 scaled teacher-label pass on the TRAINING pool (300 texts from regression/dev
materials, never independent_v2 sealed test). Text-only Qwen3-VL-8B, same JSON schema as
stage 1, saved incrementally."""
import json, os, time
from pathlib import Path
import torch

OUT = Path("/content/stage2_outputs"); OUT.mkdir(exist_ok=True)
INP = Path("/content/distill_train_pool.jsonl")
SESSION_START = time.time()

def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)

from transformers import AutoProcessor, Qwen3VLForConditionalGeneration
mid = "Qwen/Qwen3-VL-8B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = Qwen3VLForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map={"": 0}).eval()
load_s = time.time() - t0
log(f"loaded {load_s:.1f}s")
items = [json.loads(l) for l in INP.read_text(encoding="utf-8").splitlines() if l.strip()]
outp = OUT / "distill_labels.jsonl"
done = set()
if outp.exists():
    for l in outp.read_text(encoding="utf-8").splitlines():
        try: done.add(json.loads(l)["id"])
        except Exception: pass
PROMPT = ("以下は映画・ゲーム・会話を一緒に視聴中のAIコンパニオンが観測した日本語の記録です。\n"
          "記録: {text}\n\n"
          "この観測について、次の4項目をJSONだけで答えてください。説明文は不要です。\n"
          '{{"importance": 0から100の整数, "emotion": 0から100の整数, '
          '"speak_or_silent": "silent" または "gesture" または "short_comment" または "question" または "recall", '
          '"remember": true または false}}')
lat, toks = [], []
with open(outp, "a", encoding="utf-8") as f:
    for i, it in enumerate(items):
        if it["id"] in done: continue
        prompt = PROMPT.format(text=it["text"])
        messages = [{"role": "user", "content": [{"type": "text", "text": prompt}]}]
        try:
            inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
            inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad():
                gens = model.generate(**inputs, max_new_tokens=70, do_sample=False)
            torch.cuda.synchronize(); dt = time.time() - tt
            raw = proc.decode(gens[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
            s = raw[raw.find("{"):raw.rfind("}") + 1] if "{" in raw and "}" in raw else "{}"
            try: obj = json.loads(s)
            except Exception: obj = {}
            rec = {"id": it["id"], "text": it["text"], "kind": it.get("kind", "text"), "source": it.get("source", ""),
                   "pos_ms": it.get("pos_ms", 0), "raw": raw, "importance": obj.get("importance"),
                   "emotion": obj.get("emotion"), "speak_or_silent": obj.get("speak_or_silent"),
                   "remember": obj.get("remember"), "latency_s": round(dt, 2),
                   "new_tokens": int(gens.shape[1] - inputs["input_ids"].shape[1])}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush()
            lat.append(dt); toks.append(rec["new_tokens"])
            if i % 20 == 0: log(f"{i+1}/{len(items)} {it['id']} dt={dt:.2f}s raw={raw[:70]}")
        except Exception as e:
            log(f"error {it['id']} {e!r}")
            torch.cuda.empty_cache()
metrics = {"model": mid, "load_s": round(load_s, 1), "n_items": len(items),
           "done": len(done) + len(lat), "latency_mean_s": round(sum(lat) / len(lat), 2) if lat else 0,
           "latency_p95_s": round(sorted(lat)[int(0.95 * (len(lat) - 1))], 2) if lat else 0,
           "tokens_per_s_mean": round(sum(t / d for t, d in zip(toks, lat)) / len(lat), 2) if lat else 0,
           "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1),
           "total_wall_s": round(time.time() - SESSION_START, 1)}
(OUT / "distill_label_metrics.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
log("DONE " + json.dumps(metrics, ensure_ascii=False))
print("FINAL_DISTILL_LABEL_JSON=" + json.dumps(metrics, ensure_ascii=False))
