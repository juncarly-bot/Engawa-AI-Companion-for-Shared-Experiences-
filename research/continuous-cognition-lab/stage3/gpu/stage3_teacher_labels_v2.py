"""Stage-3 teacher quality pass v2: improved rubric, confidence, abstention and strict
remember criteria on 500 development items (314 existing unique texts + 186 diverse
synthetic dev-world observations across 16 genres; no sealed test data)."""
import json, time
from pathlib import Path
import numpy as np
import torch

OUT = Path("/content/stage3_outputs"); OUT.mkdir(parents=True, exist_ok=True)
SESSION_START = time.time()
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
from transformers import AutoProcessor, Qwen3VLForConditionalGeneration
mid = "Qwen/Qwen3-VL-8B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = Qwen3VLForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map={"": 0}).eval()
load_s = time.time() - t0
torch.cuda.reset_peak_memory_stats()
log(f"loaded in {load_s:.1f}s")
items = [json.loads(l) for l in Path("/content/teacher_quality_items.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
outp = OUT / "stage3_teacher_labels_v2.jsonl"
done = set()
if outp.exists():
    for l in outp.read_text(encoding="utf-8").splitlines():
        try: done.add(json.loads(l)["id"])
        except Exception: pass
PROMPT = ("あなたは映画・ゲーム・会話を一緒に視聴するAIコンパニオンの観測記録を評価します。\n"
          "記録: {text}\n\n"
          "次の厳格な基準でJSONだけを出力してください（説明文禁止）。\n"
          "- importance: 0-100。物語/ゲームの状態・目標・関係・危険・伏線・結果・重要な数値を変える観測は高く、日常移動・環境説明・定型的な画面更新は低く。\n"
          "- emotion: 0-100。感情の強さ。\n"
          "- reaction: silent / gesture / short_comment / question / recall / abstain（判断に必要な情報が不足ならabstain）。\n"
          "- remember: true は後で役立つ永続的事実（人物の同一性・目標・約束・手がかり・伏線・結果・ユーザーの明示的嗜好）だけ。挨拶・環境説明・一時的UI・定型的な観測は false。\n"
          "- confidence: 0-100（出力の確信度）。\n"
          '{{"importance":0,"emotion":0,"reaction":"silent","remember":false,"confidence":60}}')
def gen(prompt):
    messages = [{"role": "user", "content": [{"type": "text", "text": prompt}]}]
    inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
    inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
    torch.cuda.synchronize(); tt = time.time()
    with torch.no_grad(): gens = model.generate(**inputs, max_new_tokens=100, do_sample=False)
    torch.cuda.synchronize(); dt = time.time() - tt
    raw = proc.decode(gens[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
    return raw, dt, int(gens.shape[1] - inputs["input_ids"].shape[1])
lat, toks, valid = [], [], 0
with open(outp, "a", encoding="utf-8") as f:
    for i, it in enumerate(items):
        if it["id"] in done: continue
        try:
            raw, dt, ntok = gen(PROMPT.format(text=it["text"]))
            s = raw[raw.find("{"):raw.rfind("}") + 1] if "{" in raw and "}" in raw else "{}"
            try: obj = json.loads(s)
            except Exception: obj = {}
            ok = all(k in obj for k in ("importance", "emotion", "reaction", "remember", "confidence"))
            if ok: valid += 1
            rec = {"id": it["id"], "text": it["text"], "kind": it.get("kind"), "source": it.get("source"),
                   "v1_label": it.get("v1_label"), "raw": raw, "valid_json": ok,
                   "importance": obj.get("importance"), "emotion": obj.get("emotion"),
                   "reaction": obj.get("reaction"), "remember": obj.get("remember"), "confidence": obj.get("confidence"),
                   "latency_s": round(dt, 2), "new_tokens": ntok}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush()
            lat.append(dt); toks.append(ntok)
            if i < 20 and i % 5 == 0:
                log(f"TRIAL {i+1}/20 valid={ok} dt={dt:.2f}s raw={raw[:80]}")
            if i == 19:
                log(f"TRIAL summary first20: mean_dt={np.mean(lat):.2f}s valid_rate={valid/max(1,len(lat)):.2f}")
            if i % 20 == 0:
                log(f"{i+1}/{len(items)} {it['id']} dt={dt:.2f}s raw={raw[:70]}")
        except Exception as e:
            log(f"error {it['id']} {e!r}"); torch.cuda.empty_cache()
metrics = {"model": mid, "load_s": round(load_s, 1), "n_items": len(items), "done": len(done) + len(lat), "valid_json_new": valid,
           "latency_mean_s": round(float(np.mean(lat)), 2) if lat else 0,
           "latency_p95_s": round(float(np.percentile(lat, 95)), 2) if lat else 0,
           "tokens_per_s_mean": round(float(np.mean(np.array(toks) / np.array(lat))), 2) if lat else 0,
           "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1),
           "total_wall_s": round(time.time() - SESSION_START, 1)}
(OUT / "stage3_teacher_v2_metrics.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
log("DONE " + json.dumps(metrics, ensure_ascii=False))
print("FINAL_TEACHER_V2_JSON=" + json.dumps(metrics, ensure_ascii=False))
