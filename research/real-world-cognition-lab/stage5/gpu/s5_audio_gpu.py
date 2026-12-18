"""Stage-5 GPU Task B (T4): real streaming audio/VAD/cost, Whisper CER under real-film BGM
stress, CLAP continuous onset/overlap, and ONNX/TFLite conversion measurements.
Reads film wavs produced by s5_video_gpu.py from /content/s5_work/media. Outputs to /content/s5_outputs."""
import csv, gc, io, json, math, os, re, subprocess, sys, tarfile, time, unicodedata, zipfile
from collections import Counter
from pathlib import Path
import numpy as np
import torch, requests

OUT = Path("/content/s5_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s5_work"); WORK.mkdir(exist_ok=True)
MEDIA = WORK / "media"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None

def norm_ja(s):
    s = unicodedata.normalize("NFKC", s or "")
    return re.sub(r"[\s、。，．,.!?！？「」『』（）()・ー\-—…:;\"']", "", s).lower()
def edit_distance(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1): cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]

# ---------------- FLEURS wavs ----------------
WHISPER_CLIPS = json.loads(Path("/content/fleurs_whisper_40.json").read_text(encoding="utf-8"))
TAR = WORK / "fleurs_dev_audio.tar.gz"
if not TAR.exists():
    t0 = time.time(); log("download FLEURS dev tar")
    with requests.get("https://huggingface.co/datasets/google/fleurs/resolve/main/data/ja_jp/audio/dev.tar.gz", stream=True, timeout=180) as r:
        r.raise_for_status()
        with open(TAR, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
    log(f"FLEURS downloaded {TAR.stat().st_size} in {time.time()-t0:.1f}s")
wavdir = WORK / "fleurs_wavs"; wavdir.mkdir(exist_ok=True)
want = {c["filename"] for c in WHISPER_CLIPS}
with tarfile.open(TAR, "r:gz") as tf:
    for m in tf:
        base = os.path.basename(m.name)
        if base in want and m.isfile() and not (wavdir / base).exists():
            (wavdir / base).write_bytes(tf.extractfile(m).read())
log(f"fleurs wavs {len(list(wavdir.glob('*.wav')))}/{len(want)}")

import librosa, soundfile as sf

# ---------------- Silero VAD on film audio + FLEURS ----------------
vad_out = {"note": "Silero VAD (pip silero-vad) on 16k mono real film audio and FLEURS clips; CPU model; speech fraction used for ASR cost reduction estimate"}
try:
    try:
        from silero_vad import load_silero_vad, get_speech_timestamps
    except Exception:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "silero-vad"], check=True, timeout=240)
        from silero_vad import load_silero_vad, get_speech_timestamps
    vad_model = load_silero_vad()
    def run_vad(wav, sr=16000):
        w = torch.tensor(wav, dtype=torch.float32)
        t0 = time.time(); ts = get_speech_timestamps(w, vad_model, sampling_rate=sr, return_seconds=False); dt = time.time() - t0
        speech = sum(x["end"] - x["start"] for x in ts) / sr
        return ts, speech, dt
    films = {}
    for key, meta in [("bbb", {"title": "Big Buck Bunny"}), ("tos", {"title": "Tears of Steel"}), ("ed", {"title": "Elephants Dream"})]:
        wavp = MEDIA / f"{key}.wav"
        if not wavp.exists(): films[key] = {"error": "missing wav"}; continue
        wav, sr = sf.read(str(wavp), dtype="float32")
        if wav.ndim > 1: wav = wav.mean(axis=1)
        if sr != 16000:
            n = int(len(wav) * 16000 / sr); wav = np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav).astype(np.float32); sr = 16000
        ts, speech, dt = run_vad(wav, sr)
        dur = len(wav) / sr
        films[key] = {"title": meta["title"], "duration_s": round(dur, 2), "speech_s": round(speech, 2), "speech_fraction": round(speech / max(1e-6, dur), 4),
                      "non_speech_fraction": round(1 - speech / max(1e-6, dur), 4), "n_speech_segments": len(ts),
                      "median_speech_segment_s": round(float(np.median([(x["end"] - x["start"]) / sr for x in ts])), 2) if ts else None,
                      "vad_processing_s": round(dt, 2), "vad_realtime_factor": round(dt / max(1e-6, dur), 4),
                      "speech_segments_first10": [(round(x["start"] / sr, 2), round(x["end"] / sr, 2)) for x in ts[:10]]}
        log(f"VAD {key} dur={dur:.1f}s speech_frac={films[key]['speech_fraction']} segs={len(ts)}")
    fleurs_fracs = []; fleurs_vad_dur = 0
    for c in WHISPER_CLIPS:
        wav, sr = librosa.load(str(wavdir / c["filename"]), sr=16000, mono=True)
        ts, speech, dt = run_vad(wav, sr); fleurs_vad_dur += len(wav) / sr
        fleurs_fracs.append(speech / max(1e-6, len(wav) / sr))
    vad_out["films"] = films
    vad_out["fleurs_40"] = {"n_clips": len(fleurs_fracs), "mean_speech_fraction": round(float(np.mean(fleurs_fracs)), 4),
                            "min": round(float(np.min(fleurs_fracs)), 4), "max": round(float(np.max(fleurs_fracs)), 4)}
    # cost estimate from VAD
    ASR_PER_MIN = 0.006
    film_avg = float(np.mean([v["speech_fraction"] for v in films.values() if "speech_fraction" in v]))
    vad_out["asr_cost_estimate_with_vad"] = {
        "assumed_asr_usd_per_min": ASR_PER_MIN,
        "without_vad_60min_usd": round(60 * ASR_PER_MIN, 4),
        "film_mean_speech_fraction": round(film_avg, 4),
        "with_vad_60min_usd": round(60 * film_avg * ASR_PER_MIN, 4),
        "cost_reduction_pct": round(100 * (1 - film_avg), 1),
        "per_film_speech_minutes_per_60min_and_cost_usd": {k: {"speech_minutes": round(60 * v["speech_fraction"], 2), "asr_cost_usd": round(60 * v["speech_fraction"] * ASR_PER_MIN, 4)} for k, v in films.items() if "speech_fraction" in v},
        "note": "HYPOTHETICAL unit price $0.006/min; VAD speech fraction measured on 3 CC films (different speech densities); no paid API used."}
    sj("audio_vad.json", vad_out)
    log("DONE VAD")
except Exception as e:
    import traceback; log("VAD ERROR " + repr(e) + traceback.format_exc()[-1500:])
    cleanup()

# ---------------- Whisper CER clean + real-film BGM/noise mixtures ----------------
try:
    from transformers import WhisperProcessor, WhisperForConditionalGeneration
    # build background pool from non-speech film audio (TOS + BBB) using VAD or fallback random
    bgs = []
    for key in ["tos", "bbb"]:
        wavp = MEDIA / f"{key}.wav"
        if not wavp.exists(): continue
        wav, sr = sf.read(str(wavp), dtype="float32")
        if wav.ndim > 1: wav = wav.mean(axis=1)
        if sr != 16000:
            n = int(len(wav) * 16000 / sr); wav = np.interp(np.linspace(0, len(wav) - 1, n), np.arange(len(wav)), wav).astype(np.float32)
        bgs.append(wav.astype(np.float32))
    rng = np.random.RandomState(505)
    def mix_at_snr(speech, snr_db, idx):
        bg_pool = bgs[idx % len(bgs)] if bgs else np.zeros_like(speech)
        if len(bg_pool) <= len(speech) + 10:
            reps = int(np.ceil((len(speech) + 10) / max(1, len(bg_pool)))); bg_pool = np.tile(bg_pool, reps)
        start = int(rng.randint(0, max(1, len(bg_pool) - len(speech) - 1))) if len(bg_pool) > len(speech) + 1 else 0
        bg = bg_pool[start:start + len(speech)].copy()
        if len(bg) < len(speech): bg = np.pad(bg, (0, len(speech) - len(bg)))
        ps = float(np.mean(speech ** 2)) + 1e-12; pb = float(np.mean(bg ** 2)) + 1e-12
        target_pb = ps / (10 ** (snr_db / 10.0)); bg *= math.sqrt(target_pb / pb)
        mix = speech + bg; mx = max(1.0, float(np.max(np.abs(mix))))
        return (mix / mx).astype(np.float32)
    conds_by_model = {"tiny": ["clean", "snr0"], "base": ["clean", "snr10", "snr5", "snr0"], "small": ["clean", "snr0"]}
    whisper_out = {"dataset": "FLEURS ja_jp dev 40 real clips (male24/female16) + real film audio (TOS/BBB) mixed at SNR; constructed mixtures", "note": "CER normalized chars; clean L4 values in Stage4; this is T4 run", "models": {}}
    for short, mid in [("tiny", "openai/whisper-tiny"), ("base", "openai/whisper-base"), ("small", "openai/whisper-small")]:
        t0 = time.time(); proc = WhisperProcessor.from_pretrained(mid); model = WhisperForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.float16).to("cuda").eval(); load_s = time.time() - t0
        torch.cuda.reset_peak_memory_stats(); mres = {}
        for cond in conds_by_model[short]:
            rows = []; lat = []
            for i, c in enumerate(WHISPER_CLIPS):
                audio, sr = librosa.load(str(wavdir / c["filename"]), sr=16000, mono=True)
                if cond != "clean":
                    snr = float(cond.replace("snr", "")); audio = mix_at_snr(audio.astype(np.float32), snr, i)
                inp = proc(audio, sampling_rate=16000, return_tensors="pt"); feats = inp["input_features"].to("cuda", dtype=torch.float16)
                torch.cuda.synchronize(); tt = time.time()
                with torch.no_grad(): ids = model.generate(feats, language="ja", task="transcribe", max_new_tokens=128)
                torch.cuda.synchronize(); dt = time.time() - tt; lat.append(dt)
                hyp = proc.batch_decode(ids, skip_special_tokens=True)[0].strip(); nr, nh = norm_ja(c["text"]), norm_ja(hyp)
                rows.append((len(nr), edit_distance(nr, nh), len(audio) / 16000.0))
            errs = sum(r[1] for r in rows); chars = sum(r[0] for r in rows); durs = sum(r[2] for r in rows)
            mres[cond] = {"corpus_cer": round(errs / max(1, chars), 4), "mean_utterance_cer": round(float(np.mean([r[1] / max(1, r[0]) for r in rows])), 4),
                          "latency_mean_s": round(float(np.mean(lat)), 3), "latency_p95_s": round(float(np.percentile(lat, 95)), 3), "rtf": round(sum(lat) / max(1e-6, durs), 4)}
            log(f"whisper-{short} {cond} cer={mres[cond]['corpus_cer']} lat={mres[cond]['latency_mean_s']}")
        whisper_out["models"][short] = {"model_id": mid, "load_s": round(load_s, 1), "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1), "conditions": mres, "total_wall_s": round(time.time() - t0, 1)}
        sj("whisper_stress.json", whisper_out)
        del model, proc; cleanup()
    log("DONE Whisper")
except Exception as e:
    import traceback; log("WHISPER ERROR " + repr(e) + traceback.format_exc()[-1800:]); cleanup()

# ---------------- CLAP: latency single vs batch, ESC onset stream, overlap, film tags ----------------
try:
    esc_dir = WORK / "ESC-50-master"
    if not (esc_dir / "meta" / "esc50.csv").exists():
        z = WORK / "esc50.zip"
        if not z.exists():
            t0 = time.time(); log("download ESC-50 zip")
            with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(z, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"ESC downloaded {z.stat().st_size} in {time.time()-t0:.1f}s")
        with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
    rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
    classes = sorted({r["category"] for r in rows}); c2i = {c: i for i, c in enumerate(classes)}
    test_rows = [r for r in rows if int(r["fold"]) >= 4]
    rng = np.random.RandomState(505); idx = rng.permutation(len(test_rows))[:60]
    sel = [test_rows[i] for i in idx]
    from transformers import AutoProcessor, ClapModel
    mid = "laion/clap-htsat-unfused"; t0 = time.time()
    cp = AutoProcessor.from_pretrained(mid); cm = ClapModel.from_pretrained(mid).to("cuda").eval(); load_clap = time.time() - t0
    def emb_out(o):
        if hasattr(o, "pooler_output") and o.pooler_output is not None: return o.pooler_output
        if hasattr(o, "last_hidden_state"): return o.last_hidden_state.mean(1)
        return o
    def audio_emb(list48):
        feats = []
        for i in range(0, len(list48), 32):
            batch = list48[i:i + 32]
            inp = cp(audio=batch, sampling_rate=48000, return_tensors="pt", padding=True)
            inp = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in inp.items()}
            with torch.no_grad(): a = emb_out(cm.get_audio_features(**inp))
            a = a.float(); a = a / a.norm(dim=-1, keepdim=True); feats.append(a.cpu().numpy())
        return np.concatenate(feats, 0)
    prompts = [f"This is a sound of {c}." for c in classes]
    tin = cp(text=prompts, return_tensors="pt", padding=True); tin = {k: (v.to("cuda") if hasattr(v, "to") else v) for k, v in tin.items()}
    with torch.no_grad(): t = emb_out(cm.get_text_features(**tin)).float()
    t = t / t.norm(dim=-1, keepdim=True); t_np = t.cpu().numpy()
    # load selected clips at 48k
    clips = [librosa.load(str(esc_dir / "audio" / r["filename"]), sr=48000, mono=True)[0].astype(np.float32) for r in sel]
    labels = np.array([c2i[r["category"]] for r in sel])
    # single latency
    single_lat = []
    for c in clips:
        torch.cuda.synchronize(); tt = time.time(); emb = audio_emb([c]); torch.cuda.synchronize(); single_lat.append(time.time() - tt)
    torch.cuda.synchronize(); tt = time.time(); emb_all = audio_emb(clips); batch_total = time.time() - tt
    pred_single = (emb_all @ t_np.T).argmax(1)
    single_acc = float(np.mean(pred_single == labels))
    # overlap mixtures 80 pairs at SNR 0 and -6 dB
    overlap = {}
    for snr in [0.0, -6.0]:
        mix_list = []; target_labels = []
        rng2 = np.random.RandomState(606 + int(abs(snr)))
        for k in range(80):
            i, j = rng2.choice(len(clips), 2, replace=False)
            a, b = clips[i], clips[j]; L = min(len(a), len(b)); a = a[:L].copy(); b = b[:L].copy()
            pa = float(np.mean(a ** 2)) + 1e-12; pb = float(np.mean(b ** 2)) + 1e-12
            b *= math.sqrt(pa / (10 ** (snr / 10.0)) / pb)
            mx = max(1.0, float(np.max(np.abs(a + b)))); mix_list.append(((a + b) / mx).astype(np.float32)); target_labels.append(labels[i])
        me = audio_emb(mix_list); logits = me @ t_np.T; order = np.argsort(-logits, axis=1)
        top1 = float(np.mean(order[:, 0] == np.array(target_labels))); top3 = float(np.mean([tl in order[k, :3] for k, tl in enumerate(target_labels)]))
        overlap[str(snr)] = {"n_mixtures": 80, "target_top1_acc": round(top1, 4), "target_top3_acc": round(top3, 4)}
        log(f"CLAP overlap snr={snr} top1={top1:.3f}")
    # onset stream: 60 clips with 1s silence gaps, 2s window hop 0.25
    stream = []; onsets = []
    gap = np.zeros(48000, dtype=np.float32)
    for c in clips:
        onsets.append(len(stream) / 48000.0); stream.extend([gap, c])
    stream = np.concatenate(stream); W = 2 * 48000; H = int(0.25 * 48000)
    starts = list(range(0, max(1, len(stream) - W), H))
    windows = [stream[s:s + W] for s in starts]
    we = audio_emb(windows); wl = we @ t_np.T; wp = wl.argmax(1)
    det = 0; errs = []; first_est = []
    for i, (r, onset) in enumerate(zip(sel, onsets)):
        true = c2i[r["category"]]; est = None
        for wi, ws in enumerate(starts):
            tsec = ws / 48000.0
            if tsec < onset - 0.5 or tsec > onset + 5.5: continue
            if wp[wi] == true and wi + 1 < len(wp) and wp[wi + 1] == true:
                est = tsec; break
        if est is not None:
            det += 1; errs.append(est - onset); first_est.append((onset, round(est, 2)))
    onset_metrics = {"n_clips": len(clips), "detected_rate": round(det / len(clips), 4), "window_s": 2.0, "hop_s": 0.25,
                     "onset_mae_s": round(float(np.mean(np.abs(errs))), 3) if errs else None, "onset_bias_s": round(float(np.mean(errs)), 3) if errs else None,
                     "note": "ESTIMATE = leading edge of first 2s window with 2 consecutive correct class predictions; real ESC-50 clips concatenated with 1s silence; machine-constructed stream, not film GT"}
    # film audio tags (no GT)
    film_tags = {}
    for key in ["bbb", "tos", "ed"]:
        wavp = MEDIA / f"{key}.wav"
        if not wavp.exists(): continue
        wav, sr = sf.read(str(wavp), dtype="float32")
        if wav.ndim > 1: wav = wav.mean(axis=1)
        if sr != 48000: wav = librosa.resample(wav.astype(np.float32), orig_sr=sr, target_sr=48000)
        start_s = 180; dur = 60
        seg = wav[start_s * 48000:(start_s + dur) * 48000]
        wlen = 5 * 48000; hop = 1 * 48000
        wins = [seg[s:s + wlen] for s in range(0, max(1, len(seg) - wlen), hop)]
        if not wins: continue
        lat_t = []; preds = []
        for w in wins:
            torch.cuda.synchronize(); tt = time.time(); e = audio_emb([w]); torch.cuda.synchronize(); lat_t.append(time.time() - tt)
            preds.append(int((e @ t_np.T).argmax(1)[0]))
        cnt = Counter(classes[p] for p in preds)
        film_tags[key] = {"excerpt_start_s": start_s, "duration_s": dur, "n_windows": len(wins), "single_window_latency_ms_mean": round(1000 * float(np.mean(lat_t)), 2),
                          "single_window_latency_ms_p95": round(1000 * float(np.percentile(lat_t, 95)), 2), "batch_window_latency_ms_mean": round(1000 * batch_total / len(clips), 2),
                          "top_tags": cnt.most_common(8), "note": "zero-shot ESC-50 50-class prompts on film audio; NO film-domain GT -> tag distribution is behavior probe only"}
    clap_out = {"model": mid, "load_s": round(load_clap, 1), "single_clip_latency_ms_mean": round(1000 * float(np.mean(single_lat)), 2), "single_clip_latency_ms_p95": round(1000 * float(np.percentile(single_lat, 95)), 2),
                "batch16_equivalent_total_ms_over_60": round(1000 * batch_total, 1), "batch_per_clip_ms_mean": round(1000 * batch_total / len(clips), 2), "clean_test_subset_top1": round(single_acc, 4),
                "overlap_mixtures": overlap, "onset_stream": onset_metrics, "film_excerpt_tags": film_tags, "peak_vram_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1)}
    sj("clap_stream.json", clap_out); log("DONE CLAP " + json.dumps({"single_ms": clap_out["single_clip_latency_ms_mean"], "onset_mae": onset_metrics["onset_mae_s"], "overlap": overlap}))
    del cm, cp, t; cleanup()
except Exception as e:
    import traceback; log("CLAP ERROR " + repr(e) + traceback.format_exc()[-1800:]); cleanup()

# ---------------- ONNX / TFLite conversion measurement (CPU) ----------------
conv = {"actual_gpu_or_paid_api": False, "notes": []}
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime"], check=True, timeout=240)
    import onnx, onnxruntime as ort
    from onnx import helper, TensorProto, numpy_helper
    conv["versions"] = {"onnx": onnx.__version__, "onnxruntime": ort.__version__}
    weights = {}
    for task in ["reaction_non_silent", "remember_true"]:
        wp = Path(f"/content/stage3_{task}_weights.json")
        if wp.exists(): weights[task] = json.loads(wp.read_text(encoding="utf-8"))
    conv["tasks"] = {}
    for task, w in weights.items():
        coef = np.array(w["coef"], dtype=np.float32).reshape(-1, 1); b = np.array([w["intercept"]], dtype=np.float32)
        d = coef.shape[0]
        # fp32 model
        X = helper.make_tensor_value_info("x", TensorProto.FLOAT, [1, d]); Y = helper.make_tensor_value_info("y", TensorProto.FLOAT, [1, 1])
        W0 = numpy_helper.from_array(coef, name="W"); B0 = numpy_helper.from_array(b, name="b")
        nodes = [helper.make_node("MatMul", ["x", "W"], ["mm"]), helper.make_node("Add", ["mm", "b"], ["y"])]
        g = helper.make_graph(nodes, task, [X], [Y], [W0, B0]); m = helper.make_model(g, opset_imports=[helper.make_opsetid("", 13)]); m.ir_version = 8
        p32 = OUT / f"{task}_linear_fp32.onnx"; onnx.save(m, str(p32))
        # int8-stored weights cast to float (storage quantization)
        q = np.clip(np.round(coef / (max(float(np.max(np.abs(coef))), 1e-9) / 127.0)), -127, 127).astype(np.int8); sc = np.array([max(float(np.max(np.abs(coef))), 1e-9) / 127.0], dtype=np.float32)
        Wq = numpy_helper.from_array(q, name="Wq"); S = numpy_helper.from_array(sc, name="sc")
        nodes2 = [helper.make_node("Cast", ["Wq"], ["Wf"], to=TensorProto.FLOAT), helper.make_node("Mul", ["Wf", "sc"], ["W"]),
                  helper.make_node("MatMul", ["x", "W"], ["mm"]), helper.make_node("Add", ["mm", "b"], ["y"])]
        g2 = helper.make_graph(nodes2, task + "_int8store", [X], [Y], [Wq, S, B0]); m2 = helper.make_model(g2, opset_imports=[helper.make_opsetid("", 13)]); m2.ir_version = 8
        p8 = OUT / f"{task}_linear_int8store.onnx"; onnx.save(m2, str(p8))
        sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = np.random.RandomState(0).randn(1, d).astype(np.float32)
        for _ in range(20): sess.run(None, {"x": xin})
        t0 = time.perf_counter()
        for _ in range(1000): sess.run(None, {"x": xin})
        ms = (time.perf_counter() - t0) * 1000 / 1000
        conv["tasks"][task] = {"dim": d, "fp32_onnx_bytes": p32.stat().st_size, "int8_store_onnx_bytes": p8.stat().st_size,
                               "onnxruntime_cpu_ms_per_sample": round(ms, 4), "note": "desktop VM CPU via onnxruntime; not Android device; int8_store graph casts int8 weights to float before MatMul (storage-only quantization, not integer kernel)"}
        log(f"ONNX {task} bytes {p32.stat().st_size}/{p8.stat().st_size} ms={ms:.4f}")
    # TFLite if tensorflow available or quick install
    try:
        import importlib.util as _u
        if not _u.find_spec("tensorflow"):
            subprocess.run([sys.executable, "-m", "pip", "install", "-q", "tensorflow-cpu"], check=True, timeout=300)
        import tensorflow as tf
        conv["tensorflow_version"] = tf.__version__
        for task, w in weights.items():
            coef = np.array(w["coef"], dtype=np.float32).reshape(-1, 1); b = np.array([w["intercept"]], dtype=np.float32); d = coef.shape[0]
            def make_model():
                inp = tf.keras.Input(shape=(d,), batch_size=1); out = tf.keras.layers.Dense(1, use_bias=True)(inp); mm = tf.keras.Model(inp, out)
                mm.get_layer(index=1).set_weights([coef, b]); return mm
            def rep():
                for _ in range(50): yield [np.random.RandomState(0).randn(1, d).astype(np.float32)]
            mm = make_model(); c32 = tf.lite.TFLiteConverter.from_keras_model(mm); tfl32 = c32.convert()
            cq = tf.lite.TFLiteConverter.from_keras_model(make_model()); cq.optimizations = [tf.lite.Optimize.DEFAULT]; cq.representative_dataset = rep; cq.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]; cq.inference_input_type = tf.float32; cq.inference_output_type = tf.float32
            tflq = cq.convert()
            (OUT / f"{task}_linear_fp32.tflite").write_bytes(tfl32); (OUT / f"{task}_linear_dynq.tflite").write_bytes(tflq)
            it = tf.lite.Interpreter(model_content=tflq); it.allocate_tensors(); xin = np.random.RandomState(0).randn(1, d).astype(np.float32)
            for _ in range(10): it.set_tensor(it.get_input_details()[0]["index"], xin); it.invoke()
            t0 = time.perf_counter()
            for _ in range(1000): it.set_tensor(it.get_input_details()[0]["index"], xin); it.invoke()
            ms = (time.perf_counter() - t0) * 1000 / 1000
            conv["tasks"][task]["tflite_fp32_bytes"] = len(tfl32); conv["tasks"][task]["tflite_dynamic_range_int8_bytes"] = len(tflq); conv["tasks"][task]["tflite_cpu_ms_per_sample"] = round(ms, 4)
            log(f"TFLITE {task} bytes {len(tfl32)}/{len(tflq)} ms={ms:.4f}")
    except Exception as e:
        conv["tflite_error"] = repr(e)[:500]; conv["notes"].append("TFLite conversion not measured or failed; see tflite_error")
except Exception as e:
    conv["onnx_error"] = repr(e)[:800]; conv["notes"].append("ONNX conversion not measured or failed; see onnx_error")
sj("android_conversion.json", conv)
log("AUDIO SCRIPT FINISHED")
print("FINAL_AUDIO=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}, ensure_ascii=False))
