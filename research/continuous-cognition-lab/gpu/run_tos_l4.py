"""L4 GPU teacher extraction for Tears of Steel (Blender, CC-BY 3.0).
Measures real GPU utilisation, VRAM, latency and throughput while producing
Japanese visual/audio observations used by the C5 / P1 memory experiments.

Run on Colab L4 via colab-cli. Outputs stay in /content/tos_outputs and are
downloaded to the local research directory afterwards.
"""
import gc
import json
import os
import subprocess
import sys
import threading
import time
import urllib.request
import wave

import numpy as np
from PIL import Image

OUT = "/content/tos_outputs"
os.makedirs(OUT, exist_ok=True)
SESSION_START = time.time()


def log(msg):
    print(f"[{time.strftime('%H:%M:%S')}] {msg}", flush=True)


def pip_install(*pkgs):
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", *pkgs], check=False)


def run(cmd, **kw):
    return subprocess.run(cmd, check=True, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, **kw)


import torch

DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
DEVPROPS = torch.cuda.get_device_properties(0) if torch.cuda.is_available() else None
INFO = {
    "torch": torch.__version__,
    "gpu_name": DEVPROPS.name if DEVPROPS else None,
    "vram_gb": round(DEVPROPS.total_memory / 1024**3, 2) if DEVPROPS else None,
    "session_start_unix": SESSION_START,
    "events": [],
}


def event(name, **kw):
    kw.update({"event": name, "t_unix": time.time(), "elapsed_s": round(time.time() - SESSION_START, 1)})
    INFO["events"].append(kw)
    log(json.dumps(kw, ensure_ascii=False))


# ------------------------------------------------------------------ GPU sampler
class Sampler(threading.Thread):
    def __init__(self):
        super().__init__(daemon=True)
        self.stop = False
        self.samples = []

    def run(self):
        while not self.stop:
            try:
                out = subprocess.check_output(
                    ["nvidia-smi", "--query-gpu=utilization.gpu,memory.used,power.draw",
                     "--format=csv,noheader,nounits"], text=True, timeout=5).strip().splitlines()[0]
                u, m, p = [x.strip() for x in out.split(",")]
                self.samples.append({"t": time.time(), "util": float(u), "mem_mib": float(m), "power_w": float(p)})
            except Exception:
                pass
            time.sleep(1.0)


sampler = Sampler()
sampler.start()

# ------------------------------------------------------------------ dependencies & video
log("installing qwen-vl-utils / accelerate")
pip_install("qwen-vl-utils", "accelerate", "pillow")
try:
    import requests
except Exception:
    pip_install("requests")
    import requests

VIDEO_URL = "https://download.blender.org/demo/movies/ToS/tears_of_steel_720p.mov"
video = os.path.join(OUT, "tos.mov")
if not os.path.exists(video):
    t0 = time.time()
    log("downloading ToS 720p")
    with requests.get(VIDEO_URL, stream=True, timeout=120) as r:
        r.raise_for_status()
        with open(video, "wb") as f:
            for chunk in r.iter_content(1 << 20):
                f.write(chunk)
    event("video_downloaded", seconds=round(time.time() - t0, 1), bytes=os.path.getsize(video))
else:
    log("video already present")

ffmpeg = subprocess.run(["which", "ffmpeg"], stdout=subprocess.PIPE, text=True).stdout.strip() or "ffmpeg"
probe = json.loads(subprocess.check_output(
    ["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "json", video], text=True))
DURATION = float(probe["format"]["duration"])
INFO["duration_s"] = DURATION
log(f"video duration {DURATION:.1f}s, ffmpeg={ffmpeg}")

# frames every 15s + key moments (memory sync / overwrite)
key_times = [50, 296, 504, 538]
times = sorted(set([round(t, 1) for t in np.arange(5, DURATION - 3, 15.0)] + [float(t) for t in key_times if t < DURATION]))
frames = {}
for t in times:
    p = os.path.join(OUT, f"frame_{int(t):04d}.jpg")
    if not os.path.exists(p):
        subprocess.run([ffmpeg, "-y", "-loglevel", "error", "-ss", f"{t:.2f}", "-i", video, "-frames:v", "1",
                        "-vf", "scale=640:-2", "-q:v", "3", p], check=True)
    frames[t] = p
event("frames_extracted", n=len(frames))
audio_wav = os.path.join(OUT, "tos_16k.wav")
if not os.path.exists(audio_wav):
    subprocess.run([ffmpeg, "-y", "-loglevel", "error", "-i", video, "-vn", "-ac", "1", "-ar", "16000", "-sample_fmt", "s16", audio_wav], check=True)
event("audio_extracted", bytes=os.path.getsize(audio_wav))

# ------------------------------------------------------------------ model loader
from transformers import AutoProcessor
model_cls = None
for cname in ("Qwen3VLForConditionalGeneration", "AutoModelForImageTextToText", "AutoModelForVision2Seq"):
    try:
        mod = __import__("transformers", fromlist=[cname])
        model_cls = getattr(mod, cname)
        break
    except Exception:
        continue
log(f"vision model class: {model_cls}")


def load_vision(quant=None):
    mid = "Qwen/Qwen3-VL-8B-Instruct"
    proc = AutoProcessor.from_pretrained(mid)
    kw = {"torch_dtype": torch.bfloat16, "device_map": "auto"}
    if quant == "4bit":
        from transformers import BitsAndBytesConfig
        kw["quantization_config"] = BitsAndBytesConfig(load_in_4bit=True, bnb_4bit_compute_dtype=torch.bfloat16)
    model = model_cls.from_pretrained(mid, **kw)
    model.eval()
    return proc, model


def generate_vl(proc, model, images, prompt, max_new_tokens=120):
    # Qwen3-VL processor accepts PIL images; passing them directly avoids URL/base64 parsing issues.
    content = [{"type": "image", "image": Image.open(p).convert("RGB")} for p in images]
    content.append({"type": "text", "text": prompt})
    messages = [{"role": "user", "content": content}]
    inputs = proc.apply_chat_template(messages, tokenize=True, add_generation_prompt=True, return_dict=True, return_tensors="pt")
    inputs = {k: (v.to(model.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
    if "pixel_values" in inputs:
        inputs["pixel_values"] = inputs["pixel_values"].to(dtype=torch.bfloat16)
    torch.cuda.synchronize()
    t0 = time.time()
    with torch.no_grad():
        out = model.generate(**inputs, max_new_tokens=max_new_tokens, do_sample=False)
    torch.cuda.synchronize()
    dt = time.time() - t0
    prompt_len = int(inputs["input_ids"].shape[1])
    new_tokens = int(out.shape[1] - prompt_len)
    text = proc.decode(out[0][prompt_len:], skip_special_tokens=True).strip()
    return text, dt, new_tokens


# ------------------------------------------------------------------ vision pass
vision_path = os.path.join(OUT, "vision_obs.jsonl")
done_ids = set()
if os.path.exists(vision_path):
    for line in open(vision_path, encoding="utf-8"):
        try:
            done_ids.add(json.loads(line)["pos_ms"])
        except Exception:
            pass
t0 = time.time()
try:
    vproc, vmodel = load_vision()
    VINFO = {"quant": "bf16", "load_s": round(time.time() - t0, 1)}
except torch.cuda.OutOfMemoryError:
    log("bf16 OOM, retrying 4-bit")
    gc.collect(); torch.cuda.empty_cache()
    pip_install("bitsandbytes")
    t0 = time.time()
    vproc, vmodel = load_vision("4bit")
    VINFO = {"quant": "4bit", "load_s": round(time.time() - t0, 1)}
torch.cuda.reset_peak_memory_stats()
event("vision_loaded", **VINFO)
vision_lat, vision_tokens = [], []
vf = open(vision_path, "a", encoding="utf-8")
for i, t in enumerate(times):
    pos_ms = int(round(t * 1000))
    if pos_ms in done_ids:
        continue
    prompt = (f"映画の{t:.0f}秒付近の画面です。見えている事実だけを日本語で2〜3文で具体的に説明してください。"
              "人物の外見や行動、ロボット・機械・武器・炎や爆発、背景の場所や建物、画面内の文字があれば含めてください。"
              "見えないものや筋書きは推測しないでください。")
    try:
        text, dt, ntok = generate_vl(vproc, vmodel, [frames[t]], prompt)
    except Exception as e:
        log(f"frame {t} error {e!r}")
        torch.cuda.empty_cache()
        continue
    mm, ss = divmod(int(t), 60)
    rec = {"id": f"tos/vis{pos_ms:05d}", "pos_ms": pos_ms, "modality": "visual",
           "text": f"【映像 {mm:02d}:{ss:02d}】{text}", "keyframe": os.path.basename(frames[t]),
           "latency_s": round(dt, 2), "new_tokens": ntok, "tokens_per_s": round(ntok / dt, 2)}
    vf.write(json.dumps(rec, ensure_ascii=False) + "\n"); vf.flush()
    vision_lat.append(dt); vision_tokens.append(ntok)
    if i % 5 == 0:
        log(f"vision {i+1}/{len(times)} t={t}s dt={dt:.1f}s tok/s={ntok/dt:.1f} vram={torch.cuda.memory_allocated()/1024**2:.0f}MB")
vf.close()
VINFO.update({
    "frames_done": len(times), "latency_mean_s": round(float(np.mean(vision_lat)), 2) if vision_lat else 0,
    "latency_p50_s": round(float(np.percentile(vision_lat, 50)), 2) if vision_lat else 0,
    "latency_p95_s": round(float(np.percentile(vision_lat, 95)), 2) if vision_lat else 0,
    "tokens_per_s_mean": round(float(np.mean(np.array(vision_tokens) / np.array(vision_lat))), 2) if vision_lat else 0,
    "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1),
    "peak_reserved_mb": round(torch.cuda.max_memory_reserved() / 1024**2, 1),
})
INFO["vision"] = VINFO
event("vision_done", **VINFO)

# multi-frame temporal comparison (10 clips, 3 frames each with explicit time markers)
temporal_path = os.path.join(OUT, "temporal_obs.jsonl")
temp_times = [60, 180, 290, 340, 400, 460, 500, 530, 600, 680]
if not os.path.exists(temporal_path):
    tf = open(temporal_path, "w", encoding="utf-8")
    t_lat = []
    for center in temp_times:
        past2 = max(0, center - 12); past1 = max(0, center - 6)
        imgs = []
        for tt in (past2, past1, center):
            p = os.path.join(OUT, f"frame_{int(tt):04d}.jpg")
            if not os.path.exists(p):
                subprocess.run([ffmpeg, "-y", "-loglevel", "error", "-ss", f"{tt:.2f}", "-i", video, "-frames:v", "1",
                                "-vf", "scale=640:-2", "-q:v", "3", p], check=True)
            imgs.append(p)
        prompt = (f"3枚の時系列フレームです。[PAST {-12}s] [PAST {-6}s] [CURRENT 0s]。"
                  "現在（3枚目）の画面で見えている事実だけを日本語で2文で説明してください。"
                  "過去のフレームにしか写っていないものを現在の出来事として書かないでください。")
        try:
            text, dt, ntok = generate_vl(vproc, vmodel, imgs, prompt, max_new_tokens=110)
            tf.write(json.dumps({"center_s": center, "text": text, "latency_s": round(dt, 2), "new_tokens": ntok}, ensure_ascii=False) + "\n")
            tf.flush(); t_lat.append(dt)
        except Exception as e:
            log(f"temporal {center} error {e!r}")
    tf.close()
    INFO["temporal"] = {"clips": len(temp_times), "latency_mean_s": round(float(np.mean(t_lat)), 2) if t_lat else 0,
                        "latency_p50_s": round(float(np.percentile(t_lat, 50)), 2) if t_lat else 0,
                        "latency_p95_s": round(float(np.percentile(t_lat, 95)), 2) if t_lat else 0}
    event("temporal_done", **INFO["temporal"])

# free vision model before audio model
del vmodel, vproc
gc.collect(); torch.cuda.empty_cache()
log("vision model freed")

# ------------------------------------------------------------------ audio pass (Qwen2-Audio)
wav_path = audio_wav
with wave.open(wav_path, "rb") as w:
    sr = w.getframerate(); nframes = w.getnframes()
    raw = w.readframes(nframes)
full_audio = np.frombuffer(raw, dtype=np.int16).astype(np.float32) / 32768.0
AUDIO = {"model": "Qwen/Qwen2-Audio-7B-Instruct", "segments": []}
audio_path = os.path.join(OUT, "audio_obs.jsonl")
segments = [(20, 35), (170, 30), (285, 35), (375, 30), (470, 35), (515, 35), (560, 30), (640, 30)]
if not os.path.exists(audio_path):
    t0 = time.time()
    try:
        from transformers import Qwen2AudioForConditionalGeneration
        amid = "Qwen/Qwen2-Audio-7B-Instruct"
        aproc = AutoProcessor.from_pretrained(amid)
        amodel = Qwen2AudioForConditionalGeneration.from_pretrained(amid, torch_dtype=torch.bfloat16, device_map="auto")
        amodel.eval()
        AUDIO["load_s"] = round(time.time() - t0, 1)
        torch.cuda.reset_peak_memory_stats()
        event("audio_loaded", load_s=AUDIO["load_s"], peak_mb=round(torch.cuda.memory_allocated() / 1024**2, 1))
        af = open(audio_path, "w", encoding="utf-8")
        alat, atok = [], []
        for start, dur in segments:
            a = full_audio[int(start * sr): int((start + dur) * sr)]
            # trim leading/trailing near-silence
            if len(a) == 0:
                continue
            prompt_text = ("この音声クリップで聞こえる音を、事実だけ日本語で2文以内に説明してください。"
                           "効果音、音楽、機械音、爆発、悲鳴、泣き声、歓声、人の会話（言語と内容）を含め、"
                           "聞こえないものは書かないでください。")
            conversation = [{"role": "user", "content": [{"type": "audio", "audio_url": "placeholder"},
                                                           {"type": "text", "text": prompt_text}]}]
            try:
                chat = aproc.apply_chat_template(conversation, add_generation_prompt=True, tokenize=False)
                inputs = aproc(text=chat, audio=[a], sampling_rate=sr, return_tensors="pt", padding=True)
                inputs = {k: (v.to(amodel.device) if hasattr(v, "to") else v) for k, v in inputs.items()}
                if "input_features" in inputs:
                    inputs["input_features"] = inputs["input_features"].to(dtype=torch.bfloat16)
                tt = time.time()
                with torch.no_grad():
                    out = amodel.generate(**inputs, max_new_tokens=100, do_sample=False)
                dt = time.time() - tt
                new_tokens = int(out.shape[1] - inputs["input_ids"].shape[1])
                text = aproc.batch_decode(out[:, inputs["input_ids"].shape[1]:], skip_special_tokens=True)[0].strip()
                mm, ss = divmod(start, 60)
                rec = {"id": f"tos/aud{int(start*1000):05d}", "pos_ms": int((start + dur / 2) * 1000), "modality": "audio",
                       "text": f"【音声 {mm:02d}:{ss:02d}〜】{text}", "latency_s": round(dt, 2), "new_tokens": new_tokens}
                af.write(json.dumps(rec, ensure_ascii=False) + "\n"); af.flush()
                AUDIO["segments"].append({"start_s": start, "dur_s": dur, "latency_s": round(dt, 2), "new_tokens": new_tokens})
                alat.append(dt); atok.append(new_tokens)
                log(f"audio {start}s-{start+dur}s dt={dt:.1f}s text={text[:50]}")
            except Exception as e:
                log(f"audio segment {start} error {e!r}")
                torch.cuda.empty_cache()
        af.close()
        AUDIO.update({"latency_mean_s": round(float(np.mean(alat)), 2) if alat else 0,
                      "latency_p95_s": round(float(np.percentile(alat, 95)), 2) if alat else 0,
                      "tokens_per_s_mean": round(float(np.mean(np.array(atok) / np.array(alat))), 2) if alat else 0,
                      "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1),
                      "peak_reserved_mb": round(torch.cuda.max_memory_reserved() / 1024**2, 1)})
        event("audio_done", **{k: v for k, v in AUDIO.items() if k != "segments"})
        del amodel, aproc
        gc.collect(); torch.cuda.empty_cache()
    except Exception as e:
        AUDIO["error"] = repr(e)
        event("audio_error", error=repr(e))
        # RMS fallback: loudness peaks only
        try:
            af = open(audio_path, "w", encoding="utf-8")
            hop = sr * 2
            for start in range(0, len(full_audio) - hop, hop):
                rms = float(np.sqrt(np.mean(full_audio[start:start + hop] ** 2)))
                if rms > 0.12:
                    rec = {"id": f"tos/audrms{int(start/sr*1000):05d}", "pos_ms": int((start / sr + 1) * 1000),
                           "modality": "audio", "text": f"【音声】大きな音（RMS {rms:.2f}）が検出された"}
                    af.write(json.dumps(rec, ensure_ascii=False) + "\n")
            af.close()
        except Exception as e2:
            AUDIO["fallback_error"] = repr(e2)
INFO["audio"] = AUDIO

# ------------------------------------------------------------------ final metrics
sampler.stop = True
time.sleep(1.2)
samples = sampler.samples
# keep samples from the window after model loaded (idle before load excluded)
first_event = INFO["events"][0]["t_unix"] if INFO["events"] else SESSION_START
active = [s for s in samples if s["t"] >= first_event]
INFO["gpu_samples"] = {
    "n": len(active),
    "util_mean": round(float(np.mean([s["util"] for s in active])), 1) if active else 0,
    "util_p95": round(float(np.percentile([s["util"] for s in active], 95)), 1) if active else 0,
    "mem_mib_mean": round(float(np.mean([s["mem_mib"] for s in active])), 0) if active else 0,
    "mem_mib_max": round(float(np.max([s["mem_mib"] for s in active])), 0) if active else 0,
    "power_w_mean": round(float(np.mean([s["power_w"] for s in active])), 1) if active else 0,
}
INFO["total_wall_s"] = round(time.time() - SESSION_START, 1)
with open(os.path.join(OUT, "metrics.json"), "w", encoding="utf-8") as f:
    json.dump(INFO, f, ensure_ascii=False, indent=2)
event("all_done", total_wall_s=INFO["total_wall_s"], gpu=INFO["gpu_samples"])
print("FINAL_JSON=" + json.dumps(INFO, ensure_ascii=False), flush=True)
