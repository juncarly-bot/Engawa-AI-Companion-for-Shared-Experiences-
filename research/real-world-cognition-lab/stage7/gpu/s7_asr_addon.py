"""Stage-7 ASR add-on (run after main s7_asr.py in same session; merges into /content/s7_outputs/asr_s7.json):
 - faster-whisper small on CPU int8 (CUDA libcublas.so.12 missing in Colab -> CPU int8) for ja/en/zh x 4 conditions
 - Demucs htdemucs vocals (stereo input fix) + whisper-small HF on ja x 4 conditions
 - DeepFilterNet3 attempt (pip install; if succeeds run whisper-small HF ja x 4 conditions)
Rebuilds identical deterministic FLEURS test mixes from cached wavs + BBB.
"""
import gc, json, math, os, random, re, subprocess, sys, time, unicodedata
from pathlib import Path
import numpy as np, requests, torch, soundfile as sf, librosa
from scipy.signal import resample_poly
OUT = Path("/content/s7_outputs"); WORK = Path("/content/s7_work/asr")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
resultsp = OUT / "asr_s7.json"; results = json.loads(resultsp.read_text(encoding="utf-8"))
def sj(): resultsp.write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
SR = 16000; LANGS = ["ja_jp", "en_us", "cmn_hans_cn"]; NLANG16 = 16; CONDS = ["clean", "snr10", "snr5", "snr0"]; WCODES = {"ja_jp": "ja", "en_us": "en", "cmn_hans_cn": "zh"}
device = "cuda" if torch.cuda.is_available() else "cpu"
def maybe_pip(*pkgs, timeout=420):
    try: return subprocess.run([sys.executable, "-m", "pip", "install", "-q", *pkgs], check=False, timeout=timeout).returncode == 0
    except Exception as e: log("pip err " + str(pkgs) + " " + repr(e)); return False

# rebuild wavs and refs exactly as main
wavs_by_lang = {}; refs_by_lang = {}
for lang in LANGS:
    tsv_p = WORK / f"{lang}_test.tsv"; rows = [l.split("\t") for l in tsv_p.read_text(encoding="utf-8").splitlines() if l.strip()]; rows = [r for r in rows if len(r) >= 3 and r[2].strip()]
    n = len(rows); idxs = [int(round(k * (n - 1) / (NLANG16 - 1))) for k in range(NLANG16)]; sel = [rows[i] for i in idxs]
    ws = []; refs = []
    for r in sel:
        w, sr = librosa.load(str(WORK / "wavs" / lang / r[1]), sr=SR, mono=True); ws.append(w.astype(np.float32)); refs.append(r[2].strip())
    wavs_by_lang[lang] = ws; refs_by_lang[lang] = refs
bg, _ = sf.read(str(WORK / "bbb.wav"), dtype="float32"); bg = bg.reshape(-1) if bg.ndim == 1 else bg.mean(1)
def rms(x): return float(np.sqrt(np.mean(x.astype(np.float64) ** 2)) + 1e-9)
mixes = {}
for lang in LANGS:
    mixes[lang] = {"clean": list(wavs_by_lang[lang])}
    for cond in CONDS[1:]:
        snr = float(cond[3:]); arr = []
        for i, w in enumerate(wavs_by_lang[lang]):
            off = (i * 7919 * (100 + int(snr))) % max(1, len(bg) - len(w) - 1); b = bg[off:off + len(w)].copy()
            if len(b) < len(w): b = np.pad(b, (0, len(w) - len(b)))
            b = b / rms(b) * rms(w) / (10.0 ** (snr / 20.0)); m = (w + b).astype(np.float32); mx = float(np.max(np.abs(m))); arr.append((m / mx * 0.95).astype(np.float32) if mx > 0.98 else m)
        mixes[lang][cond] = arr
log("mixes ready (addon)")

def norm_text(s, lang):
    s = unicodedata.normalize("NFKC", s).lower()
    if lang == "en_us":
        s = re.sub(r"[^a-z0-9\s]", " ", s); return re.sub(r"\s+", " ", s).strip()
    return "".join(ch for ch in s if unicodedata.category(ch)[0] in ("L", "N") or ("\u4e00" <= ch <= "\u9fff") or ("\u3040" <= ch <= "\u30ff"))
def edit_dist(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i] + [0] * len(b)
        for j, cb in enumerate(b, 1): cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb))
        prev = cur
    return prev[-1]
def score_texts(hyps, refs, lang):
    if lang == "en_us":
        d = [edit_dist(norm_text(h, lang).split(), norm_text(r, lang).split()) for h, r in zip(hyps, refs)]; nref = [max(1, len(norm_text(r, lang).split())) for r in refs]; metric = "wer"
    else:
        d = [edit_dist(norm_text(h, lang), norm_text(r, lang)) for h, r in zip(hyps, refs)]; nref = [max(1, len(norm_text(r, lang))) for r in refs]; metric = "cer"
    return {metric: round(float(sum(d)) / max(1, sum(nref)), 4), "mean_clip": round(float(np.mean([x / n for x, n in zip(d, nref)])), 4), "per_clip": [round(float(x) / n, 4) for x, n in zip(d, nref)], "metric": metric}
def record(method, lang, cond, hyps, lat, extra=None):
    sc = score_texts(hyps, refs_by_lang[lang], lang); rec = {"n": len(hyps), **{k: v for k, v in sc.items() if k != "per_clip"}, "latency_mean_s": round(float(np.mean(lat)), 3) if lat else None, "hyp_example": hyps[0][:80]}
    if extra: rec.update(extra)
    results["methods"].setdefault(method, {}).setdefault(lang, {})[cond] = rec; sj(); log(f"ASR+ {method} {lang} {cond} {sc['metric']} {sc[sc['metric']]:.4f} lat {rec['latency_mean_s']}")

# ---------- 1) faster-whisper small CPU int8 ----------
try:
    from faster_whisper import WhisperModel
    t0 = time.time(); fw = WhisperModel("small", device="cpu", compute_type="int8", cpu_threads=4, download_root=str(WORK / "fw")); log(f"faster-whisper CPU int8 loaded {time.time()-t0:.1f}s")
    def fw_run(w, lang):
        t0 = time.perf_counter(); segs, info = fw.transcribe(w, language=WCODES[lang], beam_size=1, condition_on_previous_text=False, vad_filter=False); text = "".join(s.text for s in segs).strip(); return text, time.perf_counter() - t0
    done_fw = results.get("methods", {}).get("faster_whisper_small_cpu_int8", {})
    for lang in ["ja_jp"]:
        for cond in CONDS:
            if cond in done_fw.get(lang, {}):
                log(f"skip existing fw {lang} {cond}"); continue
            t0 = time.time(); hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = fw_run(w, lang); hyps.append(h); lat.append(dt)
            record("faster_whisper_small_cpu_int8", lang, cond, hyps, lat, {"note": "CPU int8 (device cpu, 4 threads) because CTranslate2 CUDA failed: libcublas.so.12 not found on this Colab image; compared on ja_jp only (time constraint)"})
            log(f"  fw {lang} {cond} took {time.time()-t0:.1f}s")
except Exception as e:
    import traceback; log("faster-whisper CPU ERROR " + repr(e) + traceback.format_exc()[-600:]); results["errors"]["faster_whisper_cpu"] = repr(e)[:300]; sj()

# ---------- whisper HF loader (cached) ----------
try:
    from transformers import WhisperProcessor, WhisperForConditionalGeneration
    t0 = time.time(); wproc = WhisperProcessor.from_pretrained("openai/whisper-small"); wmodel = WhisperForConditionalGeneration.from_pretrained("openai/whisper-small").to(device).eval(); log(f"whisper-small HF loaded {time.time()-t0:.1f}s")
    @torch.no_grad()
    def whisper_hf(w, lang):
        inp = wproc(w, sampling_rate=SR, return_tensors="pt"); feats = inp.input_features.to(device)
        if device == "cuda": torch.cuda.synchronize()
        t0 = time.perf_counter(); ids = wmodel.generate(feats, language=WCODES[lang], task="transcribe", max_new_tokens=200, num_beams=1); dt = time.perf_counter() - t0
        if device == "cuda": torch.cuda.synchronize()
        return wproc.batch_decode(ids, skip_special_tokens=True)[0].strip(), dt
except Exception as e:
    import traceback; log("whisper HF ERROR " + repr(e) + traceback.format_exc()[-600:]); whisper_hf = None; results["errors"]["whisper_hf_addon"] = repr(e)[:200]; sj()

# ---------- 2) Demucs htdemucs vocals (stereo fix) + whisper-small HF ja ----------
try:
    maybe_pip("demucs", timeout=420)
    t0 = time.time(); from demucs.pretrained import get_model; from demucs.apply import apply_model
    dmodel = get_model("htdemucs").to(device).eval(); DSR = int(dmodel.samplerate); VIdx = dmodel.sources.index("vocals"); log(f"demucs loaded sr={DSR} {time.time()-t0:.1f}s")
    def demucs_vocal(w):
        w44 = resample_poly(w, DSR, SR).astype(np.float32); x = torch.from_numpy(w44).float()[None].repeat(1, 2, 1).to(device)  # [1,2,T]
        with torch.no_grad(): out = apply_model(dmodel, x, device=device, shifts=0, split=True, overlap=0.25, progress=False)
        v = out[0, VIdx].mean(0).detach().cpu().numpy(); y16 = resample_poly(v, SR, DSR).astype(np.float32)
        if len(y16) < len(w): y16 = np.pad(y16, (0, len(w) - len(y16)))
        return y16[:len(w)]
    if whisper_hf is not None:
        for cond in CONDS:
            t0 = time.time(); hyps = []; lat = []; enh = []
            for w in mixes["ja_jp"][cond]:
                e = demucs_vocal(w); enh.append(e); h, dt = whisper_hf(e, "ja_jp"); hyps.append(h); lat.append(dt)
            record("whisper_small_hf+demucs_vocals", "ja_jp", cond, hyps, lat, {"note": "htdemucs vocals stem (stereo input replicated) as speech pre-processing; ja_jp only; enhancement pass excluded from latency"})
            log(f"  demucs {cond} took {time.time()-t0:.1f}s")
        mixes["_enh_demucs"] = {"ja_jp": {}}
        for cond in CONDS: mixes["_enh_demucs"]["ja_jp"][cond] = [demucs_vocal(w) for w in mixes["ja_jp"][cond]]
except Exception as e:
    import traceback; log("demucs addon ERROR " + repr(e) + traceback.format_exc()[-800:]); results["errors"]["demucs_addon"] = repr(e)[:300]; sj()

# ---------- 3) DeepFilterNet3 attempt + whisper-small HF ja ----------
try:
    ok_pip = maybe_pip("deepfilternet", timeout=420)
    from df.enhance import init_df, enhance
    t0 = time.time(); df_model, df_state, _ = init_df(); DFSR = int(df_state.sr()) if hasattr(df_state, "sr") else 48000; log(f"deepfilternet loaded sr={DFSR} {time.time()-t0:.1f}s")
    def dfn_enh(w):
        w48 = resample_poly(w, DFSR, SR).astype(np.float32); x = torch.from_numpy(w48).float()[None, :]
        with torch.no_grad(): y = enhance(df_model, df_state, x, pad=True)
        y = y.detach().cpu().numpy().reshape(-1); y16 = resample_poly(y, SR, DFSR).astype(np.float32)
        if len(y16) < len(w): y16 = np.pad(y16, (0, len(w) - len(y16)))
        return y16[:len(w)]
    if whisper_hf is not None:
        for cond in CONDS:
            t0 = time.time(); hyps = []; lat = []
            for w in mixes["ja_jp"][cond]:
                e = dfn_enh(w); h, dt = whisper_hf(e, "ja_jp"); hyps.append(h); lat.append(dt)
            record("whisper_small_hf+deepfilternet", "ja_jp", cond, hyps, lat, {"note": "DeepFilterNet3 (CPU/GPU via torch) as speech pre-processing; ja_jp only; enhancement pass excluded from latency"})
            log(f"  dfn {cond} took {time.time()-t0:.1f}s")
except Exception as e:
    import traceback; log("deepfilternet addon ERROR " + repr(e)[:400]); results["errors"]["deepfilternet_addon"] = repr(e)[:400]; sj()

# update summary
res = {}
for m, langs in results.get("methods", {}).items():
    res[m] = {l: {c: langs[l][c][langs[l][c]["metric"]] for c in langs[l]} for l in langs}
results["summary_metric_by_method_lang_cond"] = res; sj()
log("ASR ADDON DONE")
print("FINAL_ASR_ADDON=" + json.dumps({"methods": sorted(results.get("methods", {}).keys()), "errors": list(results.get("errors", {}).keys())}, ensure_ascii=False))
