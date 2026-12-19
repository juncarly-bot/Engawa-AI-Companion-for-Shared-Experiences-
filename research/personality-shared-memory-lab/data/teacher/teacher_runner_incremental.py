import json, os, sys, time, platform, subprocess, re
os.environ.setdefault("TOKENIZERS_PARALLELISM", "false")
import torch
torch.set_num_threads(max(1, min(2, os.cpu_count() or 1)))
from transformers import AutoModelForCausalLM, AutoTokenizer

BASE = "/content/psm_teacher"
PROMPT_PATH = os.path.join(BASE, "pilot_prompts.jsonl")
OUT = os.path.join(BASE, "outputs")
os.makedirs(OUT, exist_ok=True)
PROMPTS = [json.loads(l) for l in open(PROMPT_PATH, encoding="utf-8") if l.strip()]
MODELS = [m for m in sys.argv[1:] if m]
USE_CUDA = torch.cuda.is_available()
print("ENV", platform.platform(), "cuda", USE_CUDA, "torch", torch.__version__, "threads", torch.get_num_threads(), flush=True)
if USE_CUDA:
    p = torch.cuda.get_device_properties(0)
    print("GPU", torch.cuda.get_device_name(0), "vram_gb", round(p.total_memory/1e9, 2), flush=True)


def gen_one(model, tok, system, user, max_new=80):
    messages = [{"role": "system", "content": system}, {"role": "user", "content": user}]
    text = tok.apply_chat_template(messages, tokenize=False, add_generation_prompt=True, enable_thinking=False)
    inputs = tok(text, return_tensors="pt")
    if USE_CUDA:
        inputs = {k: v.cuda() for k, v in inputs.items()}
    t0 = time.perf_counter()
    with torch.no_grad():
        out = model.generate(**inputs, max_new_tokens=max_new, do_sample=False, pad_token_id=tok.eos_token_id)
    dt = time.perf_counter() - t0
    n_new = int(out.shape[1] - inputs["input_ids"].shape[1])
    resp = tok.decode(out[0][inputs["input_ids"].shape[1]:], skip_special_tokens=True).strip()
    return resp, dt, n_new


for model_id in MODELS:
    tag = re.sub(r"[^A-Za-z0-9_.-]+", "_", model_id)
    out_path = os.path.join(OUT, tag + ".json")
    tload = time.perf_counter()
    result = {"model_id": model_id, "load_s": None, "gpu": USE_CUDA, "peak_cuda_gb": 0.0,
              "status": "loading", "rows": []}
    try:
        tok = AutoTokenizer.from_pretrained(model_id, trust_remote_code=True)
        dtype = torch.bfloat16 if USE_CUDA else torch.float32
        kwargs = {"dtype": dtype, "trust_remote_code": True}
        if USE_CUDA:
            kwargs["device_map"] = "auto"
        model = AutoModelForCausalLM.from_pretrained(model_id, **kwargs)
        if not USE_CUDA:
            model = model.to("cpu")
        model.eval()
        result["load_s"] = round(time.perf_counter() - tload, 2)
        result["status"] = "running"
        json.dump(result, open(out_path, "w", encoding="utf-8"), ensure_ascii=False)
        print("MODEL_LOADED", model_id, "load_s", result["load_s"], flush=True)
        for p in PROMPTS:
            try:
                resp, dt, nnew = gen_one(model, tok, p["system"], p["user"])
                result["rows"].append({"id": p["id"], "task": p["task"], "response": resp,
                                       "latency_s": round(dt, 3), "new_tokens": nnew,
                                       "tok_per_s": round(nnew / max(1e-6, dt), 2), "meta": p["meta"]})
            except Exception as e:
                result["rows"].append({"id": p["id"], "task": p["task"], "response": "",
                                       "error": repr(e)[:200], "meta": p["meta"]})
            result["peak_cuda_gb"] = round(torch.cuda.max_memory_allocated() / 1e9, 3) if USE_CUDA else 0.0
            json.dump(result, open(out_path, "w", encoding="utf-8"), ensure_ascii=False)
            print("DONE_PROMPT", model_id, p["id"], result["rows"][-1].get("tok_per_s"), flush=True)
        result["status"] = "done"
        result["total_s"] = round(time.perf_counter() - tload, 2)
        json.dump(result, open(out_path, "w", encoding="utf-8"), ensure_ascii=False)
        print("MODEL_DONE", model_id, result["total_s"], flush=True)
        del model
        if USE_CUDA:
            torch.cuda.empty_cache()
    except Exception as e:
        result["status"] = "load_failed"
        result["error"] = repr(e)[:400]
        json.dump(result, open(out_path, "w", encoding="utf-8"), ensure_ascii=False)
        print("MODEL_FAIL", model_id, repr(e)[:300], flush=True)
print("ALL_MODELS_DONE", flush=True)
