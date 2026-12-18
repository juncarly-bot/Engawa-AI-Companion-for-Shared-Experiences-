"""Stage-2 L4 pilot (100 intervals): 30 authored visual-QA items + 100 caption intervals
(30 QA frames + 70 extra). Measures real GPU util / VRAM / latency / accuracy before scale-up.
All questions/hashes were frozen before this script produced any output.
"""
import gc, json, os, subprocess, threading, time, zipfile
from pathlib import Path
import numpy as np
from PIL import Image
import torch

OUT = Path("/content/stage2_outputs"); OUT.mkdir(exist_ok=True)
INP = Path("/content/stage2_input"); INP.mkdir(exist_ok=True)
SESSION_START = time.time()


def log(m):
    print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)


# unzip uploaded input
if not (INP / "teacher_visual_qa.jsonl").exists():
    with zipfile.ZipFile("/content/stage2_trial_input.zip") as z:
        z.extractall(INP)
log("input ready")


class Sampler(threading.Thread):
    def __init__(self):
        super().__init__(daemon=True); self.stop = False; self.samples = []
    def run(self):
        while not self.stop:
            try:
                out = subprocess.check_output(["nvidia-smi", "--query-gpu=utilization.gpu,memory.used,power.draw", "--format=csv,noheader,nounits"], text=True, timeout=5).strip().splitlines()[0]
                u, m, p = [x.strip() for x in out.split(",")]
                self.samples.append({"t": time.time(), "util": float(u), "mem_mib": float(m), "power_w": float(p)})
            except Exception:
                pass
            time.sleep(1.0)


sampler = Sampler(); sampler.start()
from transformers import AutoProcessor, Qwen3VLForConditionalGeneration
mid = "Qwen/Qwen3-VL-8B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = Qwen3VLForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map="auto").eval()
load_s = time.time() - t0
log(f"loaded in {load_s:.1f}s")
if torch.cuda.is_available():
    torch.cuda.reset_peak_memory_stats()


def resolve_image(p):
    p = Path(p)
    if p.exists():
        return p
    cand = INP / "media" / p
    if cand.exists():
        return cand
    return p


def gen(image_path, prompt, max_new_tokens):
    img = Image.open(resolve_image(image_path)).convert("RGB")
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
    text = proc.decode(out[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
    return text, dt, ntok


qa = [json.loads(l) for l in (INP / "teacher_visual_qa.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
extra = [json.loads(l) for l in (INP / "extra_intervals.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]

# ---------------- Section 1: 30 visual QA items
qa_out = []
qa_lat, qa_tok = [], []
for i, item in enumerate(qa):
    opts = "\n".join(f"{'ABCD'[k]}. {o}" for k, o in enumerate(item["options"]))
    prompt = ("画像を見て次の4択問題に答えてください。答えはA/B/C/Dの1文字だけを出力し、説明は書かないでください。\n"
              f"問題: {item['question']}\n選択肢:\n{opts}")
    try:
        text, dt, ntok = gen(str(INP / item["image"]), prompt, 6)
        pred = next((ch for ch in text if ch in "ABCD"), "?")
        rec = {"id": item["id"], "work": item["work"], "work_key": item["work_key"], "t_ms": item["t_ms"],
               "question": item["question"], "options": item["options"], "gold_label": item["answer_label"],
               "pred_label": pred, "correct": int(pred == item["answer_label"]), "raw": text,
               "latency_s": round(dt, 2), "new_tokens": ntok}
        qa_out.append(rec); qa_lat.append(dt); qa_tok.append(ntok)
        if i % 5 == 0:
            log(f"QA {i+1}/{len(qa)} {item['id']} gold={item['answer_label']} pred={pred} dt={dt:.2f}s")
    except Exception as e:
        log(f"QA error {item['id']}: {e!r}")
        qa_out.append({"id": item["id"], "work": item["work"], "work_key": item["work_key"], "t_ms": item["t_ms"],
                       "gold_label": item["answer_label"], "pred_label": "?", "correct": 0, "error": repr(e), "latency_s": 0})
with open(OUT / "qa_results.jsonl", "w", encoding="utf-8") as f:
    for r in qa_out:
        f.write(json.dumps(r, ensure_ascii=False) + "\n")
qa_acc = float(np.mean([r["correct"] for r in qa_out])) if qa_out else 0.0
log(f"QA done accuracy={qa_acc:.3f} n={len(qa_out)}")

# ---------------- Section 2: 100 caption intervals
intervals = []
for it in qa:
    intervals.append({"id": f"qa/{it['id']}", "work_key": it["work_key"], "work": it["work"], "t_ms": it["t_ms"], "image": it["image"]})
for it in extra:
    intervals.append({"id": it["id"], "work_key": it["work_key"], "work": it.get("work", it["work_key"]), "t_ms": it["t_ms"], "image": it["image"]})
cap_out = []
cap_lat, cap_tok = [], []
obs_path = OUT / "teacher_obs_raw.jsonl"
with open(obs_path, "w", encoding="utf-8") as f:
    for i, it in enumerate(intervals):
        prompt = ("この画面を日本語で1〜2文、見えている事実だけ具体的に説明してください。"
                  "画面内の文字・数値・ボタン・バー・人物・物体・状態表示を具体的に含め、見えないものは推測しないでください。")
        try:
            text, dt, ntok = gen(str(INP / it["image"]), prompt, 70)
            rec = {"id": it["id"], "work_key": it["work_key"], "t_ms": it["t_ms"], "image": it["image"],
                   "text": text, "latency_s": round(dt, 2), "new_tokens": ntok}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush()
            cap_out.append(rec); cap_lat.append(dt); cap_tok.append(ntok)
            if i % 10 == 0:
                log(f"CAP {i+1}/{len(intervals)} {it['id']} dt={dt:.2f}s tok/s={ntok/max(1e-6,dt):.1f} vram={torch.cuda.memory_allocated()/1024**2:.0f}MB")
        except Exception as e:
            log(f"CAP error {it['id']}: {e!r}")
            torch.cuda.empty_cache()

sampler.stop = True; time.sleep(1.2)
samples = [s for s in sampler.samples if s["t"] >= SESSION_START + 5]
by_work = {}
for r in qa_out:
    by_work.setdefault(r["work"], []).append(r["correct"])
metrics = {
    "model": mid, "gpu_name": torch.cuda.get_device_name(0) if torch.cuda.is_available() else None,
    "load_s": round(load_s, 1), "qa_n": len(qa_out), "qa_accuracy": qa_acc,
    "qa_by_work": {w: {"n": len(v), "acc": float(np.mean(v))} for w, v in by_work.items()},
    "qa_latency_mean_s": round(float(np.mean(qa_lat)), 2) if qa_lat else 0,
    "qa_latency_p95_s": round(float(np.percentile(qa_lat, 95)), 2) if qa_lat else 0,
    "qa_tokens_per_s": round(float(np.sum(qa_tok) / max(1e-6, np.sum(qa_lat))), 2) if qa_lat else 0,
    "caption_intervals": len(intervals), "caption_done": len(cap_out),
    "caption_latency_mean_s": round(float(np.mean(cap_lat)), 2) if cap_lat else 0,
    "caption_latency_p95_s": round(float(np.percentile(cap_lat, 95)), 2) if cap_lat else 0,
    "caption_tokens_per_s": round(float(np.sum(cap_tok) / max(1e-6, np.sum(cap_lat))), 2) if cap_lat else 0,
    "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024 ** 2, 1),
    "peak_reserved_mb": round(torch.cuda.max_memory_reserved() / 1024 ** 2, 1),
    "gpu_samples": {"n": len(samples), "util_mean": round(float(np.mean([s["util"] for s in samples])), 1) if samples else 0,
                    "util_p95": round(float(np.percentile([s["util"] for s in samples], 95)), 1) if samples else 0,
                    "mem_mib_max": round(float(np.max([s["mem_mib"] for s in samples])), 0) if samples else 0,
                    "power_w_mean": round(float(np.mean([s["power_w"] for s in samples])), 1) if samples else 0},
    "total_wall_s": round(time.time() - SESSION_START, 1),
    "teacher_outputs_after_freeze": True,
}
(OUT / "metrics.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
log("DONE " + json.dumps(metrics, ensure_ascii=False))
print("FINAL_S2_JSON=" + json.dumps(metrics, ensure_ascii=False))
