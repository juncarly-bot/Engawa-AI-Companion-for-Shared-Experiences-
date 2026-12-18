"""Second L4 pass: ask Qwen3-VL-8B (text-only, same teacher) to score each ToS subtitle
line and GPU-generated visual/audio observation for importance / emotional salience /
recommended spontaneous reaction. Outputs teacher_labels.jsonl for CPU distillation.
"""
import gc, json, os, sys, time
import torch

OUT = "/content/tos_outputs"
SESSION_START = time.time()
DEV = "cuda" if torch.cuda.is_available() else "cpu"


def log(m):
    print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)


from transformers import AutoProcessor
cls = None
for cname in ("Qwen3VLForConditionalGeneration", "AutoModelForImageTextToText"):
    try:
        cls = getattr(__import__("transformers", fromlist=[cname]), cname); break
    except Exception:
        pass
mid = "Qwen/Qwen3-VL-8B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = cls.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map="auto").eval()
load_s = round(time.time() - t0, 1)
log(f"loaded in {load_s}s")

def gen_text(prompt, max_new_tokens=120):
    messages = [{"role": "user", "content": [{"type": "text", "text": prompt}]}]
    inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
    inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
    torch.cuda.synchronize(); tt = time.time()
    with torch.no_grad():
        gens = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    torch.cuda.synchronize(); dt = time.time() - tt
    raw = proc.decode(gens[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
    return raw, dt, int(gens.shape[1] - inputs["input_ids"].shape[1])


# Translate mixed Chinese/Japanese Qwen2-Audio captions into clean Japanese first.
audio_ja_path = os.path.join(OUT, "audio_obs_ja.jsonl")
if os.path.exists(os.path.join(OUT, "audio_obs.jsonl")) and not os.path.exists(audio_ja_path):
    af = open(audio_ja_path, "w", encoding="utf-8")
    for line in open(os.path.join(OUT, "audio_obs.jsonl"), encoding="utf-8"):
        try:
            d = json.loads(line)
        except Exception:
            continue
        prompt = ("次の中国語混じりの音声観測文を、内容を変えずに自然な日本語へ翻訳・整形してください。"
                  "観測文にない内容を足さず、1〜2文だけで出力してください。\n" + d["text"])
        try:
            tr, _, _ = gen_text(prompt, 110)
            prefix = d["text"].split("】")[0] + "】" if "】" in d["text"] else "【音声】"
            af.write(json.dumps({"id": d["id"], "pos_ms": d["pos_ms"], "modality": "audio",
                                 "text": prefix + tr}, ensure_ascii=False) + "\n"); af.flush()
            log(f"translated {d['id']}> {tr[:60]}")
        except Exception as e:
            log(f"translate error {d['id']} {e!r}")
    af.close()
elif os.path.exists(audio_ja_path):
    log("audio_ja already exists")

items = []
if os.path.exists(os.path.join(OUT, "tos_lines.json")):
    items += json.loads(open(os.path.join(OUT, "tos_lines.json"), encoding="utf-8").read())
for fn, kind in (("vision_obs.jsonl", "visual"), ("audio_obs_ja.jsonl", "audio")):
    p = os.path.join(OUT, fn)
    if os.path.exists(p):
        for line in open(p, encoding="utf-8"):
            try:
                d = json.loads(line)
            except Exception:
                continue
            items.append({"id": d["id"], "pos_ms": d["pos_ms"], "text": d["text"], "kind": kind})
log(f"items {len(items)}")

outp = os.path.join(OUT, "teacher_labels.jsonl")
done = set()
if os.path.exists(outp):
    for line in open(outp, encoding="utf-8"):
        try:
            done.add(json.loads(line)["id"])
        except Exception:
            pass

PROMPT = ("以下は映画を一緒に視聴中のAIコンパニオンが観測した日本語の記録です。\n"
          "記録: {text}\n\n"
          "この観測について、次の4項目をJSONだけで答えてください。説明文は不要です。\n"
          '{{"importance": 0から100の整数, "emotion": 0から100の整数, '
          '"speak_or_silent": "silent" または "gesture" または "short_comment" または "question" または "recall", '
          '"remember": true または false}}')

lat, toks = [], []
f = open(outp, "a", encoding="utf-8")
for i, it in enumerate(items):
    if it["id"] in done:
        continue
    prompt = PROMPT.format(text=it["text"])
    messages = [{"role": "user", "content": [{"type": "text", "text": prompt}]}]
    try:
        inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
        inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
        torch.cuda.synchronize(); tt = time.time()
        with torch.no_grad():
            gens = model.generate(**inputs, max_new_tokens=80, do_sample=False)
        torch.cuda.synchronize(); dt = time.time() - tt
        raw = proc.decode(gens[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
        s = raw[raw.find("{"): raw.rfind("}") + 1] if "{" in raw and "}" in raw else "{}"
        try:
            obj = json.loads(s)
        except Exception:
            obj = {}
        rec = {"id": it["id"], "pos_ms": it.get("pos_ms", 0), "kind": it.get("kind", "text"),
               "text": it["text"], "raw": raw, "importance": obj.get("importance"),
               "emotion": obj.get("emotion"), "speak_or_silent": obj.get("speak_or_silent"),
               "remember": obj.get("remember"), "latency_s": round(dt, 2),
               "new_tokens": int(gens.shape[1] - inputs["input_ids"].shape[1])}
        f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush()
        lat.append(dt); toks.append(rec["new_tokens"])
        if i % 10 == 0:
            log(f"{i+1}/{len(items)} {it['id']} dt={dt:.2f}s {raw[:80]}")
    except Exception as e:
        log(f"error {it['id']}: {e!r}")
        torch.cuda.empty_cache()
f.close()
metrics = {"model": mid, "load_s": load_s, "n_items": len(items),
           "done": sum(1 for _ in open(outp, encoding="utf-8")) if os.path.exists(outp) else 0,
           "latency_mean_s": round(sum(lat) / len(lat), 2) if lat else 0,
           "latency_p95_s": round(sorted(lat)[int(0.95 * (len(lat) - 1))], 2) if lat else 0,
           "tokens_per_s_mean": round(sum(t / d for t, d in zip(toks, lat)) / len(lat), 2) if lat else 0,
           "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1),
           "total_wall_s": round(time.time() - SESSION_START, 1)}
open(os.path.join(OUT, "teacher_label_metrics.json"), "w", encoding="utf-8").write(json.dumps(metrics, ensure_ascii=False, indent=2))
log("done " + json.dumps(metrics))
print("FINAL_LABEL_JSON=" + json.dumps(metrics))
