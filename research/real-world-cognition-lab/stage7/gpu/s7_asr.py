"""Stage-7 Phase 6 (T4/GPU): ASR under BGM on NEW independent FLEURS test split (ja_jp, en_us, cmn_hans_cn).
16 evenly-spaced test clips per language (never used in Stage6, which used dev split).
Conditions: clean, BGM SNR10/5/0 dB (BBB film audio, artificial mixture, deterministic offsets).
Methods: whisper-small (HF), faster-whisper-small, SenseVoiceSmall (funasr if available),
         spectral subtraction, DeepFilterNet3, Demucs htdemucs vocals (ja), selective (original vs DeepFilterNet by ASR avg_logprob).
All methods evaluated on identical audio. Raw audio ephemeral (not committed). Outputs -> /content/s7_outputs/asr_s7.json (+ per-method incremental saves).
"""
import gc, json, math, os, random, re, subprocess, sys, tarfile, time, unicodedata
from pathlib import Path
import numpy as np
import requests
import torch
device = "cuda" if torch.cuda.is_available() else "cpu"
fw_run = None

OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s7_work/asr"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED)
SR = 16000; LANGS = ["ja_jp", "en_us", "cmn_hans_cn"]; NLANG16 = 16; CONDS = ["clean", "snr10", "snr5", "snr0"]
WCODES = {"ja_jp": "ja", "en_us": "en", "cmn_hans_cn": "zh"}; LCODE_SV = {"ja_jp": "ja", "en_us": "en", "cmn_hans_cn": "zh"}
ENH_LANGS = ["ja_jp"]  # enhancement/selective full comparisons on Japanese (primary target); base models cover ja/en/zh
results = {"dataset": "FLEURS test split (new independent; Stage6 used dev). 16 evenly-spaced clips/language; BBB film audio BGM artificial mixtures SNR10/5/0, deterministic offsets.",
           "selection": "16 evenly spaced row indices in test.tsv (rows sorted as released); no cherry-pick", "n_clips_per_lang": NLANG16, "conditions": CONDS, "data": {}, "methods": {}, "errors": {}, "env_path": {"environmental_recognition_uses_original_audio": True, "note": "enhancement applied ONLY to ASR path; environmental audio path keeps original audio -> no retention loss by construction"}}

# ---------- downloads ----------
import soundfile as sf, librosa
from scipy.signal import resample_poly
def maybe_pip(*pkgs, timeout=600):
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", *pkgs], check=False, timeout=timeout); return True
    except Exception as e:
        log("pip failed " + str(pkgs) + " " + repr(e)); return False
# core packages
maybe_pip("faster-whisper", "soundfile", timeout=300)

wavs_by_lang = {}; refs_by_lang = {}
for lang in LANGS:
    tsv_p = WORK / f"{lang}_test.tsv"
    if not tsv_p.exists():
        r = requests.get(f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/test.tsv", timeout=120); tsv_p.write_bytes(r.content)
    rows = [l.split("\t") for l in tsv_p.read_text(encoding="utf-8").splitlines() if l.strip()]
    rows = [r for r in rows if len(r) >= 3 and r[2].strip()]
    n = len(rows); idxs = [int(round(k * (n - 1) / (NLANG16 - 1))) for k in range(NLANG16)]
    sel = [rows[i] for i in idxs]; want = {r[1] for r in sel}
    tdir = WORK / "wavs" / lang; tdir.mkdir(parents=True, exist_ok=True)
    if any(not (tdir / w).exists() for w in want):
        tar_p = WORK / f"{lang}_test.tar.gz"
        if not tar_p.exists():
            t0 = time.time(); log(f"downloading FLEURS {lang} test tar")
            with requests.get(f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/audio/test.tar.gz", stream=True, timeout=300) as r:
                r.raise_for_status()
                with open(tar_p, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"downloaded {tar_p.stat().st_size/1e6:.0f}MB in {time.time()-t0:.1f}s")
        t0 = time.time()
        with tarfile.open(tar_p, "r:gz") as tf:
            for m in tf:
                base = os.path.basename(m.name)
                if base in want and m.isfile():
                    (tdir / base).write_bytes(tf.extractfile(m).read())
        tar_p.unlink(missing_ok=True); log(f"extracted {lang} {time.time()-t0:.1f}s")
    ws = []; refs = []; files = []
    for r in sel:
        w, sr = librosa.load(str(tdir / r[1]), sr=SR, mono=True); ws.append(w.astype(np.float32)); refs.append(r[2].strip()); files.append(r[1])
    wavs_by_lang[lang] = ws; refs_by_lang[lang] = refs
    results["data"][lang] = {"n": len(ws), "total_dur_s": round(float(sum(len(w) / SR for w in ws)), 1), "mean_dur_s": round(float(np.mean([len(w) / SR for w in ws])), 2), "selected_row_indices": idxs, "n_rows": n,
                             "license": "CC-BY-4.0 (FLEURS)", "example_ref": refs[0][:60]}

# BGM: BBB film audio
bbbw = WORK / "bbb.wav"; bbb = WORK / "bbb.mp4"
if not bbbw.exists():
    if not bbb.exists():
        log("downloading BBB audio source")
        with requests.get("https://media.w3.org/2010/05/bunny/movie.mp4", stream=True, timeout=300) as r:
            r.raise_for_status()
            with open(bbb, "wb") as f:
                for ch in r.iter_content(1 << 20): f.write(ch)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(bbb), "-vn", "-ac", "1", "-ar", str(SR), str(bbbw)], check=True)
bg, _ = sf.read(str(bbbw), dtype="float32"); bg = bg.reshape(-1) if bg.ndim == 1 else bg.mean(1)
log(f"BGM {len(bg)/SR:.1f}s")

def rms(x): return float(np.sqrt(np.mean(x.astype(np.float64) ** 2)) + 1e-9)
mixes = {}
for lang in LANGS:
    mixes[lang] = {"clean": list(wavs_by_lang[lang])}
    for cond in CONDS[1:]:
        snr = float(cond[3:]); arr = []
        for i, w in enumerate(wavs_by_lang[lang]):
            off = (i * 7919 * (100 + int(snr))) % max(1, len(bg) - len(w) - 1); b = bg[off:off + len(w)].copy()
            if len(b) < len(w): b = np.pad(b, (0, len(w) - len(b)))
            b = b / rms(b) * rms(w) / (10.0 ** (snr / 20.0)); m = (w + b).astype(np.float32)
            mx = float(np.max(np.abs(m)));  m = (m / mx * 0.95).astype(np.float32) if mx > 0.98 else m
            arr.append(m)
        mixes[lang][cond] = arr
log("mixes ready")

# ---------- text normalization & CER/WER ----------
def norm_text(s, lang):
    s = unicodedata.normalize("NFKC", s).lower()
    if lang == "en_us":
        s = re.sub(r"[^a-z0-9\s]", " ", s); return re.sub(r"\s+", " ", s).strip()
    out = []
    for ch in s:
        cat = unicodedata.category(ch)
        if cat[0] in ("L", "N") or ch.isdigit() or ("\u4e00" <= ch <= "\u9fff") or ("\u3040" <= ch <= "\u30ff") or ("\uac00" <= ch <= "\ud7af") or ("\u3400" <= ch <= "\u4dbf"):
            out.append(ch)
    return "".join(out)
def edit_dist(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i] + [0] * len(b)
        for j, cb in enumerate(b, 1):
            cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb))
        prev = cur
    return prev[-1]
def score_texts(hyps, refs, lang):
    if lang == "en_us":
        d = [edit_dist(norm_text(h, lang).split(), norm_text(r, lang).split()) for h, r in zip(hyps, refs)]; nref = [max(1, len(norm_text(r, lang).split())) for r in refs]; metric = "wer"
    else:
        d = [edit_dist(norm_text(h, lang), norm_text(r, lang)) for h, r in zip(hyps, refs)]; nref = [max(1, len(norm_text(r, lang))) for r in refs]; metric = "cer"
    per = [round(float(x) / n, 4) for x, n in zip(d, nref)]
    return {metric: round(float(sum(d)) / max(1, sum(nref)), 4), "per_clip_" + metric: per, "mean_clip_" + metric: round(float(np.mean(per)), 4), "metric": metric}

def record(method, lang, cond, hyps, lat, extra=None):
    sc = score_texts(hyps, refs_by_lang[lang], lang)
    rec = {"n": len(hyps), **sc, "latency_mean_s": round(float(np.mean(lat)), 3) if lat else None, "hyp_example": hyps[0][:80]}
    if extra: rec.update(extra)
    results["methods"].setdefault(method, {}).setdefault(lang, {})[cond] = rec
    sj("asr_s7.json", results)
    log(f"ASR {method} {lang} {cond} {sc['metric']} {sc[sc['metric']]:.4f} lat {rec['latency_mean_s']}")

# ---------- Whisper-small HF ----------
try:
    import torch
    from transformers import WhisperProcessor, WhisperForConditionalGeneration
    device = "cuda" if torch.cuda.is_available() else "cpu"
    t0 = time.time(); wproc = WhisperProcessor.from_pretrained("openai/whisper-small"); wmodel = WhisperForConditionalGeneration.from_pretrained("openai/whisper-small").to(device).eval(); log(f"whisper-small loaded {time.time()-t0:.1f}s")
    @torch.no_grad()
    def whisper_hf(w):
        inp = wproc(w, sampling_rate=SR, return_tensors="pt"); feats = inp.input_features.to(device)
        if device == "cuda": torch.cuda.synchronize()
        t0 = time.perf_counter(); ids = wmodel.generate(feats, language=WCODES[lang], task="transcribe", max_new_tokens=200, num_beams=1); dt = time.perf_counter() - t0
        if device == "cuda": torch.cuda.synchronize()
        return wproc.batch_decode(ids, skip_special_tokens=True)[0].strip(), dt
    for lang in LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = whisper_hf(w); hyps.append(h); lat.append(dt)
            record("whisper_small_hf", lang, cond, hyps, lat)
    results["model_load_s"] = results.get("model_load_s", {}); results["model_load_s"]["whisper_small_hf"] = round(time.time() - t0, 1)
except Exception as e:
    import traceback; log("whisper_hf ERROR " + repr(e) + traceback.format_exc()[-800:]); results["errors"]["whisper_small_hf"] = repr(e); sj("asr_s7.json", results)

# ---------- faster-whisper ----------
try:
    from faster_whisper import WhisperModel
    t0 = time.time(); fw = WhisperModel("small", device="cuda" if torch.cuda.is_available() else "cpu", compute_type="float16" if torch.cuda.is_available() else "int8", download_root=str(WORK / "fw")); log(f"faster-whisper loaded {time.time()-t0:.1f}s")
    def fw_run(w, lang, return_conf=False):
        t0 = time.perf_counter(); segs, info = fw.transcribe(w, language=WCODES[lang], beam_size=1, condition_on_previous_text=False, vad_filter=False); segs = list(segs); dt = time.perf_counter() - t0
        text = "".join(s.text for s in segs).strip(); conf = float(np.mean([s.avg_logprob for s in segs])) if segs else -99.0
        return (text, dt, conf) if return_conf else (text, dt)
    for lang in LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = fw_run(w, lang); hyps.append(h); lat.append(dt)
            record("faster_whisper_small", lang, cond, hyps, lat)
    results["model_load_s"]["faster_whisper_small"] = round(time.time() - t0, 1)
except Exception as e:
    import traceback; log("faster_whisper ERROR " + repr(e) + traceback.format_exc()[-800:]); results["errors"]["faster_whisper_small"] = repr(e); sj("asr_s7.json", results)
    fw_run = None

# ---------- enhancement functions ----------
def spectral_sub(w, alpha=1.2, floor=0.08, n_fft=512, hop=128):
    S = librosa.stft(w, n_fft=n_fft, hop_length=hop); mag = np.abs(S); phase = np.angle(S)
    noise = np.percentile(mag, 20, axis=1, keepdims=True); mask = np.clip(1.0 - alpha * noise / (mag + 1e-8), floor, 1.0)
    y = librosa.istft(mag * mask * np.exp(1j * phase), hop_length=hop, length=len(w)); return y.astype(np.float32)
def enhance_all(fn, method, langs):
    for lang in langs:
        for cond in CONDS:
            try:
                enh = [fn(w) for w in mixes[lang][cond]]
            except Exception as e:
                import traceback; log(f"enhance {method} {lang} {cond} ERROR " + repr(e) + traceback.format_exc()[-500:]); results["errors"][f"{method}:{lang}:{cond}"] = repr(e); sj("asr_s7.json", results); return False
            mixes.setdefault(f"_enh_{method}", {}).setdefault(lang, {})[cond] = enh
    return True
# spectral subtraction always
if enhance_all(spectral_sub, "spectral_sub", ENH_LANGS):
    for lang in ENH_LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes["_enh_spectral_sub"][lang][cond]:
                h, dt = whisper_hf(w); hyps.append(h); lat.append(dt)
            record("whisper_small_hf+spectral_sub", lang, cond, hyps, lat)
    # faster-whisper on spectral sub ja only (for comparison)
    if fw_run:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes["_enh_spectral_sub"]["ja_jp"][cond]:
                h, dt = fw_run(w, "ja_jp"); hyps.append(h); lat.append(dt)
            record("faster_whisper_small+spectral_sub", "ja_jp", cond, hyps, lat)
# DeepFilterNet3
dfn_ok = False
try:
    maybe_pip("deepfilternet", timeout=420)
    t0 = time.time(); from df.enhance import init_df, enhance
    df_model, df_state, _ = init_df(); DFSR = int(df_state.sr()) if hasattr(df_state, "sr") else 48000; log(f"deepfilternet loaded sr={DFSR} {time.time()-t0:.1f}s")
    def dfn_enh(w):
        w48 = resample_poly(w, DFSR, SR).astype(np.float32); x = torch.from_numpy(w48).float()[None, :]
        with torch.no_grad(): y = enhance(df_model, df_state, x, pad=True)
        y = y.detach().cpu().numpy().reshape(-1); y16 = resample_poly(y, SR, DFSR).astype(np.float32)
        if len(y16) < len(w): y16 = np.pad(y16, (0, len(w) - len(y16)))
        return y16[:len(w)]
    dfn_ok = enhance_all(dfn_enh, "deepfilternet", ENH_LANGS)
    results["model_load_s"]["deepfilternet"] = round(time.time() - t0, 1); results["dfn_sr"] = DFSR
except Exception as e:
    import traceback; log("deepfilternet ERROR " + repr(e) + traceback.format_exc()[-900:]); results["errors"]["deepfilternet"] = repr(e); sj("asr_s7.json", results)
if dfn_ok:
    for lang in ENH_LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes["_enh_deepfilternet"][lang][cond]:
                h, dt = whisper_hf(w); hyps.append(h); lat.append(dt)
            record("whisper_small_hf+deepfilternet", lang, cond, hyps, lat)
    if fw_run:
        for lang in ENH_LANGS:
            for cond in CONDS:
                hyps = []; lat = []; orig_conf = []; enh_conf = []
                for i, w in enumerate(mixes[lang][cond]):
                    ho, dto, co = fw_run(w, lang, return_conf=True); he, dte, ce = fw_run(mixes["_enh_deepfilternet"][lang][cond][i], lang, return_conf=True)
                    lat.append(dto + dte); orig_conf.append(co); enh_conf.append(ce)
                    hyps.append(he if ce > co else ho)
                record("selective_faster_whisper_conf(orig_vs_dfn)", lang, cond, hyps, lat, {"note": "per-clip choose original or DeepFilterNet transcript by higher mean segment avg_logprob (no labels used)"})
# Demucs htdemucs vocals (ja only)
demucs_ok = False
try:
    maybe_pip("demucs", timeout=420)
    t0 = time.time(); from demucs.pretrained import get_model; from demucs.apply import apply_model
    dmodel = get_model("htdemucs").to(device).eval(); DSR = int(dmodel.samplerate); VIdx = dmodel.sources.index("vocals"); log(f"demucs loaded sr={DSR} {time.time()-t0:.1f}s")
    def demucs_vocal(w):
        w44 = resample_poly(w, DSR, SR).astype(np.float32); x = torch.from_numpy(w44).float()[None, None, :].to(device)
        with torch.no_grad(): out = apply_model(dmodel, x, device=device, shifts=0, split=True, overlap=0.25, progress=False)
        v = out[0, VIdx, 0].detach().cpu().numpy(); y16 = resample_poly(v, SR, DSR).astype(np.float32)
        if len(y16) < len(w): y16 = np.pad(y16, (0, len(w) - len(y16)))
        return y16[:len(w)]
    demucs_ok = enhance_all(demucs_vocal, "demucs_vocals", ["ja_jp"])
    results["model_load_s"]["demucs"] = round(time.time() - t0, 1); results["demucs_sr"] = DSR
except Exception as e:
    import traceback; log("demucs ERROR " + repr(e) + traceback.format_exc()[-900:]); results["errors"]["demucs_vocals"] = repr(e); sj("asr_s7.json", results)
if demucs_ok:
    for cond in CONDS:
        hyps = []; lat = []
        for w in mixes["_enh_demucs_vocals"]["ja_jp"][cond]:
            h, dt = whisper_hf(w); hyps.append(h); lat.append(dt)
        record("whisper_small_hf+demucs_vocals", "ja_jp", cond, hyps, lat)
    if fw_run:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes["_enh_demucs_vocals"]["ja_jp"][cond]:
                h, dt = fw_run(w, "ja_jp"); hyps.append(h); lat.append(dt)
            record("faster_whisper_small+demucs_vocals", "ja_jp", cond, hyps, lat)
# SenseVoice (funasr) - last because heavy install
try:
    maybe_pip("funasr", "modelscope", timeout=480)
    t0 = time.time(); from funasr import AutoModel
    sv = AutoModel(model="iic/SenseVoiceSmall", device="cuda" if torch.cuda.is_available() else "cpu", disable_update=True, disable_pbar=True, disable_log=True)
    try:
        from funasr.utils.postprocess_utils import rich_transcription_postprocess
    except Exception: rich_transcription_postprocess = None
    def sv_run(w, lang):
        t0 = time.perf_counter(); res = sv.generate(input=w, cache={}, language=LCODE_SV[lang], use_itn=False, batch_size_s=60, merge_vad=False)
        dt = time.perf_counter() - t0
        r0 = res[0] if isinstance(res, list) else res; txt = r0.get("text", "") if isinstance(r0, dict) else str(r0)
        if rich_transcription_postprocess: txt = rich_transcription_postprocess(txt)
        else: txt = re.sub(r"<\|[^|]+\|>", "", txt)
        return txt.strip(), dt
    test_h, _ = sv_run(mixes["ja_jp"]["clean"][0], "ja_jp"); log("sensevoice sample out: " + test_h[:80])
    for lang in LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = sv_run(w, lang); hyps.append(h); lat.append(dt)
            record("sensevoice_small_funasr", lang, cond, hyps, lat)
    results["model_load_s"]["sensevoice"] = round(time.time() - t0, 1)
except Exception as e:
    import traceback; log("sensevoice ERROR " + repr(e) + traceback.format_exc()[-900:]); results["errors"]["sensevoice_small_funasr"] = repr(e); sj("asr_s7.json", results)

# summary table helper
res = {}
for m, langs in results["methods"].items():
    res[m] = {l: {c: langs[l][c][langs[l][c]["metric"]] for c in langs[l]} for l in langs}
results["summary_metric_by_method_lang_cond"] = res
sj("asr_s7.json", results)
log("ASR PHASE DONE")
print("FINAL_ASR=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('asr_*'))}))
