"""Stage-3 L4 audio teacher (Qwen2-Audio-7B-Instruct, bf16) on 10 real FLEURS dev
Japanese speech clips. Downloads public CC-BY audio tar on Colab, evaluates latency/
VRAM and caption quality vs reference transcripts."""
import io, json, os, re, tarfile, threading, time, wave
from pathlib import Path
import numpy as np
import torch, requests

OUT = Path("/content/stage3_outputs"); OUT.mkdir(parents=True, exist_ok=True)
SESSION_START = time.time()
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)

# download FLEURS dev audio tar (public CC-BY 4.0) if missing
TAR = OUT / "fleurs_dev_audio.tar.gz"
URL = "https://huggingface.co/datasets/google/fleurs/resolve/main/data/ja_jp/audio/dev.tar.gz"
if not TAR.exists():
    t0 = time.time(); log("downloading FLEURS dev audio tar")
    with requests.get(URL, stream=True, timeout=120) as r:
        r.raise_for_status()
        with open(TAR, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
    log(f"downloaded {TAR.stat().st_size} bytes in {time.time()-t0:.1f}s")
clips = json.loads(Path("/content/audio_clips.json").read_text(encoding="utf-8"))
want = {c["filename"]: c for c in clips}
audio_dir = OUT / "wavs"; audio_dir.mkdir(exist_ok=True)
extracted = {}
with tarfile.open(TAR, "r:gz") as tf:
    for m in tf:
        base = os.path.basename(m.name)
        if base in want and m.isfile():
            fobj = tf.extractfile(m)
            if fobj is not None:
                p = audio_dir / base; p.write_bytes(fobj.read()); extracted[base] = p
log(f"extracted {len(extracted)}/{len(want)} clips")

class Sampler(threading.Thread):
    def __init__(self): super().__init__(daemon=True); self.stop=False; self.samples=[]
    def run(self):
        while not self.stop:
            try:
                out = os.popen("nvidia-smi --query-gpu=utilization.gpu,memory.used,power.draw --format=csv,noheader,nounits").read().strip().splitlines()[0]
                u,m,p = [x.strip() for x in out.split(",")]
                self.samples.append((float(u),float(m),float(p)))
            except Exception: pass
            time.sleep(1.0)

sampler = Sampler(); sampler.start()
from transformers import AutoProcessor, Qwen2AudioForConditionalGeneration
mid = "Qwen/Qwen2-Audio-7B-Instruct"
t0 = time.time()
proc = AutoProcessor.from_pretrained(mid)
model = Qwen2AudioForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.bfloat16, device_map={"": 0}).eval()
load_s = time.time() - t0
torch.cuda.reset_peak_memory_stats()
log(f"loaded {mid} in {load_s:.1f}s")
PROMPT = ("この音声クリップについて、聞こえる事実だけを日本語で3文以内で説明してください。"
          "1) 話されている言語と内容の要約、2) 聞こえる効果音・音楽・環境音、3) 話者の性別や感情の手がかり（確信がなければ不明と書く）。")
outp = OUT / "stage3_audio_teacher.jsonl"
lat, toks = [], []
def bigrams(s):
    s = re.sub(r"\s+", "", s)
    return {s[i:i+2] for i in range(max(0, len(s)-1))}
with open(outp, "w", encoding="utf-8") as f:
    for i, c in enumerate(clips):
        p = extracted.get(c["filename"])
        if p is None:
            log(f"missing {c['filename']}"); continue
        try:
            from scipy.io import wavfile
            sr, raw = wavfile.read(str(p))
            a = raw.astype(np.float32)
            if a.ndim > 1: a = a.mean(axis=1)
            mx = float(np.max(np.abs(a))) if len(a) else 1.0
            if raw.dtype.kind in ("i", "u"): a = a / (mx if mx > 0 else 1.0)
            target_sr = proc.feature_extractor.sampling_rate
            if sr != target_sr:
                # simple linear resample if needed
                n = int(len(a) * target_sr / sr); a = np.interp(np.linspace(0, len(a)-1, n), np.arange(len(a)), a); sr = target_sr
            conversation = [{"role": "user", "content": [{"type": "audio", "audio_url": "placeholder"}, {"type": "text", "text": PROMPT}]}]
            chat = proc.apply_chat_template(conversation, add_generation_prompt=True, tokenize=False)
            inputs = proc(text=chat, audio=[a], sampling_rate=sr, return_tensors="pt", padding=True)
            inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
            if "input_features" in inputs: inputs["input_features"] = inputs["input_features"].to(dtype=torch.bfloat16)
            torch.cuda.synchronize(); tt = time.time()
            with torch.no_grad(): gens = model.generate(**inputs, max_new_tokens=130, do_sample=False)
            torch.cuda.synchronize(); dt = time.time() - tt
            ntok = int(gens.shape[1] - inputs["input_ids"].shape[1])
            text = proc.batch_decode(gens[:, inputs["input_ids"].shape[1]:], skip_special_tokens=True)[0].strip()
            ref = c["text"]; bg = bigrams(ref); bgc = bigrams(text)
            jac = len(bg & bgc) / max(1, len(bg | bgc))
            rec = {"id": c["id"], "filename": c["filename"], "reference_text": ref, "gender": c["gender"],
                   "teacher_caption": text, "latency_s": round(dt, 2), "new_tokens": ntok,
                   "tokens_per_s": round(ntok / max(1e-6, dt), 2), "char_bigram_jaccard_with_ref": round(jac, 4),
                   "audio_duration_s": round(len(a) / sr, 2)}
            f.write(json.dumps(rec, ensure_ascii=False) + "\n"); f.flush()
            lat.append(dt); toks.append(ntok)
            log(f"{i+1}/{len(clips)} {c['filename']} dur={rec['audio_duration_s']}s dt={dt:.2f}s jac={jac:.3f} text={text[:70]}")
        except Exception as e:
            log(f"error {c['filename']}: {e!r}"); torch.cuda.empty_cache()
sampler.stop=True; time.sleep(1.2)
rows = [json.loads(l) for l in outp.read_text(encoding="utf-8").splitlines() if l.strip()]
samples = sampler.samples
metrics = {"model": mid, "load_s": round(load_s, 1), "n_clips": len(clips), "done": len(rows),
           "latency_mean_s": round(float(np.mean(lat)), 2) if lat else 0,
           "latency_p95_s": round(float(np.percentile(lat, 95)), 2) if lat else 0,
           "tokens_per_s": round(float(sum(toks) / max(1e-6, sum(lat))), 2) if lat else 0,
           "mean_char_bigram_jaccard_with_ref": round(float(np.mean([r["char_bigram_jaccard_with_ref"] for r in rows])), 4) if rows else None,
           "peak_allocated_mb": round(torch.cuda.max_memory_allocated()/1024**2, 1),
           "peak_reserved_mb": round(torch.cuda.max_memory_reserved()/1024**2, 1),
           "gpu_samples": {"n": len(samples), "util_mean": round(float(np.mean([s[0] for s in samples])), 1) if samples else 0,
                           "mem_mib_max": round(float(np.max([s[1] for s in samples])), 0) if samples else 0,
                           "power_w_mean": round(float(np.mean([s[2] for s in samples])), 1) if samples else 0},
           "total_wall_s": round(time.time()-SESSION_START, 1)}
(OUT / "stage3_audio_teacher_metrics.json").write_text(json.dumps(metrics, ensure_ascii=False, indent=2), encoding="utf-8")
log("DONE " + json.dumps(metrics, ensure_ascii=False))
print("FINAL_AUDIO_JSON=" + json.dumps(metrics, ensure_ascii=False))

