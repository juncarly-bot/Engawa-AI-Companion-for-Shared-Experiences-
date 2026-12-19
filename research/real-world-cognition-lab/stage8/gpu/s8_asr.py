"""Stage-8 Phase 5 (ASR): independent re-evaluation of SenseVoiceSmall vs Whisper-small.
- FLEURS test split: 64 NEW clips/lang (ja/en/zh), explicitly disjoint from Stage7's 16 indices; clean / BBB BGM SNR5 / SNR0 / real FSD50K noise SNR0.
- Real film audio: Tears of Steel (CC-BY-3.0 Blender) audio aligned to official English SRT (40 segments, 2-12s) -> WER (en).
- Ambient-sound preservation: speech+FSD event mixtures; compare original audio path vs spectral-subtraction enhanced path using Stage8 audio student top-1 (ASR path does not enhance by design; quantifies separation).
Outputs -> /content/s8_outputs/asr/asr_s8.json
"""
import csv, gc, json, math, os, random, re, subprocess, sys, tarfile, time, unicodedata
from pathlib import Path
import numpy as np
import requests, torch, soundfile as sf, librosa
from scipy.signal import resample_poly
device = "cuda" if torch.cuda.is_available() else "cpu"
OUT = Path("/content/s8_outputs/asr"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work/asr"); WORK.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED)
SR = 16000; LANGS = ["ja_jp", "en_us", "cmn_hans_cn"]; NC = 64; CONDS = ["clean", "snr5", "snr0", "realnoise0"]
LCODE_SV = {"ja_jp": "ja", "en_us": "en", "cmn_hans_cn": "zh"}
t_start = time.time()
results = {"schema": "engawa-stage8-asr-v1", "dataset": "FLEURS test split (CC-BY-4.0) 64 new clips/lang disjoint from Stage7's 16; BBB BGM artificial mixtures; FSD50K CC0/CC-BY real noise mixture SNR0", "selection": "64 indices per language drawn uniformly (seed 808) from FLEURS test rows excluding the 16 Stage7 evenly-spaced indices",
           "conditions": CONDS, "errors": {}, "methods": {}, "data": {}}
if (OUT / "asr_s8.json").exists():
    try:
        old = json.loads((OUT / "asr_s8.json").read_text(encoding="utf-8"))
        for k in ("errors", "methods", "data", "film_audio", "ambient_preservation"): 
            if k in old: results[k] = old[k]
        log(f"resumed existing asr_s8.json: methods {list(results['methods'].keys())}")
    except Exception as e: log("resume failed " + repr(e)[:120])
sj("asr_s8.json", results)

# ---------- FLEURS new clips ----------
wavs = {}; refs = {}; files_by = {}
for lang in LANGS:
    tsv_p = WORK / f"{lang}_test.tsv"
    if not tsv_p.exists():
        r = requests.get(f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/test.tsv", timeout=120); tsv_p.write_bytes(r.content)
    rows = [l.split("\t") for l in tsv_p.read_text(encoding="utf-8").splitlines() if l.strip()]
    rows = [r for r in rows if len(r) >= 3 and r[2].strip()]
    n = len(rows); s7_idx = {int(round(k * (n - 1) / 15)) for k in range(16)}
    cand = [i for i in range(n) if i not in s7_idx]
    idxs = sorted(random.Random(SEED + len(lang)).sample(cand, min(NC, len(cand))))
    sel = [rows[i] for i in idxs]; want = {r[1] for r in sel}
    tdir = WORK / "wavs" / lang; tdir.mkdir(parents=True, exist_ok=True)
    if any(not (tdir / w).exists() for w in want):
        tar_p = WORK / f"{lang}_test.tar.gz"
        if not tar_p.exists():
            t0 = time.time(); log(f"downloading FLEURS {lang} test tar")
            with requests.get(f"https://huggingface.co/datasets/google/fleurs/resolve/main/data/{lang}/audio/test.tar.gz", stream=True, timeout=600) as r:
                r.raise_for_status()
                with open(tar_p, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
            log(f"downloaded {tar_p.stat().st_size/1e6:.0f}MB in {time.time()-t0:.1f}s")
        with tarfile.open(tar_p, "r:gz") as tf:
            for m in tf:
                base = os.path.basename(m.name)
                if base in want and m.isfile(): (tdir / base).write_bytes(tf.extractfile(m).read())
        tar_p.unlink(missing_ok=True)
    ws = []; rs = []; fs = []
    for r in sel:
        w, sr = librosa.load(str(tdir / r[1]), sr=SR, mono=True); ws.append(w.astype(np.float32)); rs.append(r[2].strip()); fs.append(r[1])
    wavs[lang] = ws; refs[lang] = rs; files_by[lang] = fs
    results["data"][lang] = {"n": len(ws), "n_rows": n, "total_dur_s": round(float(sum(len(w) / SR for w in ws)), 1), "row_indices": idxs, "disjoint_from_stage7": True, "license": "CC-BY-4.0 (FLEURS)"}
    log(f"FLEURS {lang} new clips {len(ws)} total_dur {results['data'][lang]['total_dur_s']}s")

# ---------- backgrounds ----------
bbbw = WORK / "bbb.wav"
if not bbbw.exists():
    bbb = Path("/content/s8_work/media/bbb.mp4"); tmp = WORK / "bbb.mp4"
    if not bbb.exists() and not tmp.exists():
        with requests.get("https://media.w3.org/2010/05/bunny/movie.mp4", stream=True, timeout=600) as r:
            r.raise_for_status(); tmp.write_bytes(r.content)
    subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(bbb if bbb.exists() else tmp), "-vn", "-ac", "1", "-ar", str(SR), str(bbbw)], check=True)
bg, _ = sf.read(str(bbbw), dtype="float32"); bg = bg.reshape(-1) if bg.ndim == 1 else bg.mean(1)
# real noise from FSD50K eval clips (CC0/CC-BY subset)
fsd_manifest = list(csv.DictReader(Path("/content/s8_outputs/data_prep/fsd50k_selected_manifest.csv").open(encoding="utf-8")))
eval_rows = [r for r in fsd_manifest if r["split"] == "eval"]
rn = random.Random(SEED + 5); real_bg = []
for r in rn.sample(eval_rows, 16):
    p = Path("/content/s8_work/audio/fsd50k/eval") / f"{r['fname']}.wav"
    try:
        w, sr = sf.read(str(p), dtype="float32");
        if w.ndim > 1: w = w.mean(1)
        if sr != SR: w = resample_poly(w, SR, sr).astype(np.float32)
        real_bg.append(w.astype(np.float32))
    except Exception: pass
if real_bg: real_bg_full = np.concatenate(real_bg)
else: real_bg_full = bg.copy()
log(f"backgrounds bbb {len(bg)/SR:.0f}s realnoise {len(real_bg_full)/SR:.0f}s")

def rms(x): return float(np.sqrt(np.mean(x.astype(np.float64) ** 2)) + 1e-9)
def mix_at(w, bgfull, snr, off):
    b = bgfull[off % max(1, len(bgfull) - len(w) - 1):][:len(w)].copy()
    if len(b) < len(w): b = np.pad(b, (0, len(w) - len(b)))
    b = b / rms(b) * rms(w) / (10.0 ** (snr / 20.0)); m = (w + b).astype(np.float32); mx = float(np.max(np.abs(m)))
    return (m / mx * 0.95).astype(np.float32) if mx > 0.98 else m
mixes = {}
for lang in LANGS:
    mixes[lang] = {"clean": list(wavs[lang])}
    for cond in ["snr5", "snr0"]:
        snr = float(cond[3:]); arr = []
        for i, w in enumerate(wavs[lang]):
            off = (i * 7919 * (100 + int(snr))) % max(1, len(bg) - len(w) - 1); arr.append(mix_at(w, bg, snr, off))
        mixes[lang][cond] = arr
    arr = []
    for i, w in enumerate(wavs[lang]):
        off = (i * 104729) % max(1, len(real_bg_full) - len(w) - 1); arr.append(mix_at(w, real_bg_full, 0.0, off))
    mixes[lang]["realnoise0"] = arr
log("mixes ready")

# ---------- metrics ----------
def norm_text(s, lang):
    s = unicodedata.normalize("NFKC", s).lower()
    if lang == "en_us":
        s = re.sub(r"[^a-z0-9\s']", " ", s); return re.sub(r"\s+", " ", s).strip()
    return "".join(ch for ch in s if unicodedata.category(ch)[0] in ("L", "N") or ch.isdigit() or ("\u4e00" <= ch <= "\u9fff") or ("\u3040" <= ch <= "\u30ff") or ("\u3400" <= ch <= "\u4dbf"))
def edit_dist(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i] + [0] * len(b)
        for j, cb in enumerate(b, 1): cur[j] = min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb))
        prev = cur
    return prev[-1]
def score_texts(hyps, refs_list, lang):
    if lang == "en_us":
        d = [edit_dist(norm_text(h, lang).split(), norm_text(r, lang).split()) for h, r in zip(hyps, refs_list)]; nref = [max(1, len(norm_text(r, lang).split())) for r in refs_list]; metric = "wer"
    else:
        d = [edit_dist(norm_text(h, lang), norm_text(r, lang)) for h, r in zip(hyps, refs_list)]; nref = [max(1, len(norm_text(r, lang))) for r in refs_list]; metric = "cer"
    per = [round(float(x) / n, 4) for x, n in zip(d, nref)]
    return {metric: round(float(sum(d)) / max(1, sum(nref)), 4), "mean_clip_" + metric: round(float(np.mean(per)), 4), "metric": metric, "n": len(hyps)}
def record(method, lang, cond, hyps, lat, refs_list=None):
    sc = score_texts(hyps, refs_list if refs_list is not None else refs[lang], lang)
    rec = {**sc, "latency_mean_s": round(float(np.mean(lat)), 3) if lat else None, "hyp_example": hyps[0][:70] if hyps else ""}
    results["methods"].setdefault(method, {}).setdefault(lang, {})[cond] = rec; sj("asr_s8.json", results)
    log(f"ASR {method} {lang} {cond} {sc['metric']} {sc[sc['metric']]:.4f} lat {rec['latency_mean_s']}")

# ---------- Whisper-small HF ----------
whisper_hf = None
try:
    from transformers import WhisperProcessor, WhisperForConditionalGeneration
    t0 = time.time(); wproc = WhisperProcessor.from_pretrained("openai/whisper-small"); wmodel = WhisperForConditionalGeneration.from_pretrained("openai/whisper-small").to(device).eval()
    logs = {}
    def whisper_hf(w, lang):
        wc = {"ja_jp": "ja", "en_us": "en", "cmn_hans_cn": "zh"}[lang]
        inp = wproc(w, sampling_rate=SR, return_tensors="pt"); feats = inp.input_features.to(device)
        t1 = time.perf_counter()
        with torch.no_grad(): ids = wmodel.generate(feats, language=wc, task="transcribe", max_new_tokens=200)
        dt = time.perf_counter() - t1
        return wproc.batch_decode(ids, skip_special_tokens=True)[0].strip(), dt
    log(f"whisper_small_hf loaded {time.time()-t0:.1f}s")
    for lang in LANGS:
        for cond in CONDS:
            if cond in results["methods"].get("whisper_small_hf", {}).get(lang, {}): continue
            hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = whisper_hf(w, lang); hyps.append(h); lat.append(dt)
            record("whisper_small_hf", lang, cond, hyps, lat)
except Exception as e:
    import traceback; log("whisper error " + repr(e)[:200]); results["errors"]["whisper_small_hf"] = repr(e); sj("asr_s8.json", results)

# ---------- SenseVoiceSmall ----------
sv_run = None
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "funasr", "modelscope", "huggingface_hub"], check=False, timeout=600)
    t0 = time.time(); from funasr import AutoModel
    # Use HuggingFace mirror local dir first (modelscope hub download stalled in this environment)
    sv_src = "iic/SenseVoiceSmall"
    try:
        from huggingface_hub import snapshot_download
        sv_dir = Path("/content/s8_work/sensevoice_hf")
        if not (sv_dir / "model.pt").exists(): snapshot_download("FunAudioLLM/SenseVoiceSmall", local_dir=str(sv_dir))
        sv_src = str(sv_dir); log(f"SenseVoice HF snapshot at {sv_src} ({time.time()-t0:.0f}s)")
    except Exception as eh:
        log("HF SenseVoice snapshot failed: " + repr(eh)[:160])
    sv = AutoModel(model=sv_src, device="cuda" if torch.cuda.is_available() else "cpu", disable_update=True, disable_pbar=True, disable_log=True)
    try:
        from funasr.utils.postprocess_utils import rich_transcription_postprocess
    except Exception: rich_transcription_postprocess = None
    def sv_run(w, lang):
        t1 = time.perf_counter(); res = sv.generate(input=w, cache={}, language=LCODE_SV[lang], use_itn=False, batch_size_s=60, merge_vad=False); dt = time.perf_counter() - t1
        r0 = res[0] if isinstance(res, list) else res; txt = r0.get("text", "") if isinstance(r0, dict) else str(r0)
        txt = rich_transcription_postprocess(txt) if rich_transcription_postprocess else re.sub(r"<\|[^|]+\|>", "", txt)
        return txt.strip(), dt
    log(f"sensevoice loaded {time.time()-t0:.1f}s sample: {sv_run(mixes['ja_jp']['clean'][0], 'ja_jp')[0][:60]}")
    for lang in LANGS:
        for cond in CONDS:
            hyps = []; lat = []
            for w in mixes[lang][cond]:
                h, dt = sv_run(w, lang); hyps.append(h); lat.append(dt)
            record("sensevoice_small_funasr", lang, cond, hyps, lat)
except Exception as e:
    import traceback; log("sensevoice error " + repr(e)[:300]); results["errors"]["sensevoice_small_funasr"] = repr(e); sj("asr_s8.json", results)

# ---------- real film audio: Tears of Steel official SRT (English) ----------
try:
    tos_wav = WORK / "tos16k.wav"; tos_mov = next((p for p in [Path("/content/s8_work/media/tos.mp4"), Path("/content/s8_work/media/tos.mov")] if p.exists()), Path("/content/s8_work/media/tos.mp4"))
    if not tos_wav.exists():
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(tos_mov), "-vn", "-ac", "1", "-ar", str(SR), str(tos_wav)], check=True)
    srt_p = WORK / "TOS-en.srt"
    if not srt_p.exists():
        r = requests.get("https://download.blender.org/demo/movies/ToS/subtitles/TOS-en.srt", timeout=120); srt_p.write_bytes(r.content)
    txt = srt_p.read_text(encoding="utf-8", errors="ignore").replace("\r\n", "\n")
    blocks = re.split(r"\n\s*\n", txt.strip()); segs = []
    def ts(s):
        h, m, rest = s.split(":"); sec, ms = rest.split(","); return int(h) * 3600 + int(m) * 60 + int(sec) + int(ms) / 1000.0
    for b in blocks:
        ls = [l for l in b.split("\n") if l.strip()]
        if len(ls) < 3: continue
        m = re.search(r"(\d\d:\d\d:\d\d,\d+)\s*-->\s*(\d\d:\d\d:\d\d,\d+)", b)
        if not m: continue
        st, en = ts(m.group(1)), ts(m.group(2)); text = " ".join(ls[2:]).strip()
        text = re.sub(r"<[^>]+>", "", text); text = re.sub(r"\[[^\]]*\]", "", text); text = re.sub(r"\{[^}]*\}", "", text).strip()
        dur = en - st
        if 2.0 <= dur <= 12.0 and len(text.split()) >= 3 and not text.startswith("("): segs.append({"start": st, "end": en, "text": text})
    rngs = random.Random(SEED + 9); sel = sorted(segs, key=lambda s: s["start"])
    if len(sel) > 40: step = len(sel) / 40.0; sel = [sel[int(i * step)] for i in range(40)]
    tos_audio, _ = sf.read(str(tos_wav), dtype="float32"); tos_audio = tos_audio.reshape(-1)
    film_refs = [s["text"] for s in sel]; film_wavs = []
    for s in sel:
        a = int(s["start"] * SR); b = min(len(tos_audio), int(s["end"] * SR)); w = tos_audio[a:b].copy()
        if len(w) < SR // 2: continue
        film_wavs.append(w.astype(np.float32))
    film_refs = film_refs[:len(film_wavs)]
    results["film_audio"] = {"source": "Tears of Steel (CC-BY-3.0 Blender Foundation) audio + official English SRT", "n_segments": len(film_wavs), "total_dur_s": round(float(sum(len(w) / SR for w in film_wavs)), 1), "note": "SRT segments 2-12s, 40 evenly spaced; subtitles may omit some on-screen speech -> WER is upper-bound noisy reference (not human-verified alignment)"}
    if whisper_hf is not None and "film" not in results["methods"].get("whisper_small_hf", {}).get("film_en_tos", {}):
        hyps = []; lat = []
        for w in film_wavs:
            h, dt = whisper_hf(w, "en_us"); hyps.append(h); lat.append(dt)
        record("whisper_small_hf", "film_en_tos", "film", hyps, lat, refs_list=film_refs)
    if sv_run is not None and "film" not in results["methods"].get("sensevoice_small_funasr", {}).get("film_en_tos", {}):
        hyps = []; lat = []
        for w in film_wavs:
            h, dt = sv_run(w, "en_us"); hyps.append(h); lat.append(dt)
        record("sensevoice_small_funasr", "film_en_tos", "film", hyps, lat, refs_list=film_refs)
except Exception as e:
    import traceback; log("film audio error " + repr(e)[:200]); results["errors"]["film_audio"] = repr(e); sj("asr_s8.json", results)

# ---------- ambient-sound preservation (ASR path separate from audio-event path) ----------
try:
    # load Stage8 audio student if available in same session
    ckpt = Path("/content/s8_outputs/audio/s8_audio_student_mtl.pt")
    if ckpt.exists():
        import torch.nn as nn, torch.nn.functional as F, torchaudio
        class ConformerLite(nn.Module):
            def __init__(self, n_classes=250, d=128, n_heads=4, layers=2, ffn=256, drop=0.1):
                super().__init__()
                def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
                self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2)
                self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, 125, d))
                self.blocks = nn.ModuleList([nn.ModuleDict({"n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop), "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop), "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
                self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
            def forward(self, x):
                x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
                x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
                for blk in self.blocks:
                    h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
                    h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
                    x = x + blk["d3"](blk["ff"](blk["n3"](x)))
                return self.head(self.norm(x))
        ck = torch.load(ckpt, map_location="cpu", weights_only=False); amodel = ConformerLite(ck["n_classes"]); amodel.load_state_dict(ck["state_dict"]); amodel = amodel.to(device).eval()
        mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000).to(device)
        def feat(w):
            x = torch.tensor(w, dtype=torch.float32)[None].to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5); return m.unsqueeze(1)
        @torch.no_grad()
        def aprob(w):
            return torch.sigmoid(amodel(feat(w))[..., 50:]).cpu().numpy()[0].max(0)
        def spectral_sub(w, alpha=1.2, floor=0.08, n_fft=512, hop=128):
            S = librosa.stft(w, n_fft=n_fft, hop_length=hop); mag, ph = np.abs(S), np.angle(S)
            noise = np.mean(mag[:, :max(2, mag.shape[1] // 20)], axis=1, keepdims=True); clean = np.maximum(mag - alpha * noise, floor * mag)
            y = librosa.istft(clean * np.exp(1j * ph), hop_length=hop, length=len(w)); return y.astype(np.float32)
        # speech (FLEURS en) + event (FSD50K eval real clip) mixtures at SNR0
        fsd_dir = Path("/content/s8_work/audio/fsd50k/eval"); rngp = random.Random(SEED + 11); top1_orig = []; top1_ss = []; agree = 0
        for i in range(80):
            r = rngp.choice(eval_rows); p = fsd_dir / f"{r['fname']}.wav"; w_ev, sr = sf.read(str(p), dtype="float32")
            if w_ev.ndim > 1: w_ev = w_ev.mean(1)
            if sr != SR: w_ev = resample_poly(w_ev, SR, sr).astype(np.float32)
            if len(w_ev) < 40000: w_ev = np.pad(w_ev, (0, 40000 - len(w_ev)))
            w_ev = w_ev[:min(80000, len(w_ev))]; sp = wavs["en_us"][i % len(wavs["en_us"])][:len(w_ev)]
            mix = np.zeros(80000, np.float32); mix[:len(w_ev)] += w_ev / (rms(w_ev) + 1e-9) * 0.1; mix[:len(sp)] += sp / (rms(sp) + 1e-9) * 0.1
            a = aprob(mix); b = aprob(spectral_sub(mix)); fa = int(a.argmax()); fb = int(b.argmax())
            top1_orig.append(float(a[fa])); top1_ss.append(float(b[fb])); agree += int(fa == fb)
        results["ambient_preservation"] = {"n_mixtures": 80, "note": "Stage8 audio student 200-class FSD head top-1 on speech+event mixtures; ASR path applies NO enhancement so environmental path input is identical (0 degradation by construction).",
                                            "original_top1_mean": round(float(np.mean(top1_orig)), 4), "spectral_sub_top1_mean": round(float(np.mean(top1_ss)), 4), "top1_agreement_orig_vs_spectral_sub": round(agree / 80.0, 4),
                                            "environmental_recognition_uses_original_audio": True, "asr_enhancement_used": False}
        log("ambient preservation " + json.dumps(results["ambient_preservation"]))
    else:
        results["ambient_preservation"] = {"error": "audio student checkpoint not found"}
except Exception as e:
    import traceback; log("preservation error " + repr(e)[:200]); results["errors"]["ambient_preservation"] = repr(e)

results["elapsed_s"] = round(time.time() - t_start, 1); sj("asr_s8.json", results)
log("ASR PHASE DONE " + str(results["elapsed_s"]))
print("FINAL_ASR=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob('*'))})[:800])
