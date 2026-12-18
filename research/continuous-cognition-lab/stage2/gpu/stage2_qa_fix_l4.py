"""Second short L4 pass: run the 30 authored visual-QA items (correct path resolution) and
captions for those 30 QA frames. Appends to stage2_outputs without overwriting."""
import json, time, zipfile
from pathlib import Path
import numpy as np
from PIL import Image
import torch

OUT = Path("/content/stage2_outputs"); INP = Path("/content/stage2_input")
if not (INP / "media").exists():
    with zipfile.ZipFile("/content/stage2_trial_input.zip") as z:
        z.extractall(INP)

def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)

from transformers import AutoProcessor, Qwen3VLForConditionalGeneration
mid = "Qwen/Qwen3-VL-8B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = Qwen3VLForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map="auto").eval()
load_s = time.time() - t0
torch.cuda.reset_peak_memory_stats()
log(f"loaded {load_s:.1f}s")

def gen(img_path, prompt, max_new_tokens):
    p = Path(img_path)
    if not p.exists(): p = INP / "media" / p
    img = Image.open(p).convert("RGB")
    messages = [{"role": "user", "content": [{"type": "image", "image": img}, {"type": "text", "text": prompt}]}]
    inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
    inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
    if "pixel_values" in inputs:
        inputs["pixel_values"] = inputs["pixel_values"].to(dtype=torch.bfloat16)
    torch.cuda.synchronize(); tt = time.time()
    with torch.no_grad():
        out = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    torch.cuda.synchronize(); dt = time.time() - tt
    ntok = int(out.shape[1] - inputs["input_ids"].shape[1])
    return proc.decode(out[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip(), dt, ntok

qa = [json.loads(l) for l in (INP / "teacher_visual_qa.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
qa_out = []; lat = []; tok = []
for i, item in enumerate(qa):
    opts = "\n".join(f"{'ABCD'[k]}. {o}" for k, o in enumerate(item["options"]))
    prompt = ("画像を見て次の4択問題に答えてください。答えはA/B/C/Dの1文字だけを出力し、説明は書かないでください。\n"
              f"問題: {item['question']}\n選択肢:\n{opts}")
    try:
        text, dt, ntok = gen(item["image"], prompt, 6)
        pred = next((ch for ch in text if ch in "ABCD"), "?")
        qa_out.append({"id": item["id"], "work": item["work"], "work_key": item["work_key"], "t_ms": item["t_ms"],
                       "question": item["question"], "gold_label": item["answer_label"], "pred_label": pred,
                       "correct": int(pred == item["answer_label"]), "raw": text,
                       "latency_s": round(dt, 2), "new_tokens": ntok})
        lat.append(dt); tok.append(ntok)
        if i % 5 == 0: log(f"QA {i+1}/{len(qa)} {item['id']} gold={item['answer_label']} pred={pred} dt={dt:.2f}s")
    except Exception as e:
        log(f"QA error {item['id']} {e!r}")
        qa_out.append({"id": item["id"], "work": item["work"], "work_key": item["work_key"], "t_ms": item["t_ms"],
                       "gold_label": item["answer_label"], "pred_label": "?", "correct": 0, "error": repr(e), "latency_s": 0})
with open(OUT / "qa_results.jsonl", "w", encoding="utf-8") as f:
    for r in qa_out: f.write(json.dumps(r, ensure_ascii=False) + "\n")
acc = float(np.mean([r["correct"] for r in qa_out])) if qa_out else 0
by_work = {}
for r in qa_out: by_work.setdefault(r["work"], []).append(r["correct"])
log(f"QA acc={acc:.3f} n={len(qa_out)} by_work={ {k: round(float(np.mean(v)),2) for k,v in by_work.items()} }")
# captions for the 30 QA frames (append to teacher_obs_raw_qa.jsonl to merge later)
cap_lat = []; cap_tok = []
with open(OUT / "teacher_obs_qa_frames.jsonl", "w", encoding="utf-8") as f:
    for i, item in enumerate(qa):
        prompt = ("この画面を日本語で1〜2文、見えている事実だけ具体的に説明してください。画面内の文字・数値・ボタン・バー・人物・物体・状態表示を具体的に含め、見えないものは推測しないでください。")
        try:
            text, dt, ntok = gen(item["image"], prompt, 70)
            f.write(json.dumps({"id": f"qa/{item['id']}", "work_key": item["work_key"], "work": item["work"], "t_ms": item["t_ms"],
                                "image": item["image"], "text": text, "latency_s": round(dt, 2), "new_tokens": ntok}, ensure_ascii=False) + "\n"); f.flush()
            cap_lat.append(dt); cap_tok.append(ntok)
        except Exception as e:
            log(f"CAP error {item['id']} {e!r}")
metrics = {"model": mid, "load_s": round(load_s, 1), "qa_n": len(qa_out), "qa_accuracy": acc,
           "qa_by_work": {w: {"n": len(v), "acc": float(np.mean(v))} for w, v in by_work.items()},
           "qa_latency_mean_s": round(float(np.mean(lat)), 2) if lat else 0,
           "qa_latency_p95_s": round(float(np.percentile(lat, 95)), 2) if lat else 0,
           "qa_tokens_per_s": round(float(np.sum(tok) / max(1e-6, np.sum(lat))), 2) if lat else 0,
           "qa_caption_n": len(cap_lat), "qa_caption_latency_mean_s": round(float(np.mean(cap_lat)), 2) if cap_lat else 0,
           "qa_caption_tokens_per_s": round(float(np.sum(cap_tok) / max(1e-6, np.sum(cap_lat))), 2) if cap_lat else 0,
           "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1),
           "peak_reserved_mb": round(torch.cuda.max_memory_reserved() / 1024 ** 2, 1)}
(OUT / "qa_metrics.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
log("DONE " + json.dumps(metrics, ensure_ascii=False))
print("FINAL_QA_JSON=" + json.dumps(metrics, ensure_ascii=False))
