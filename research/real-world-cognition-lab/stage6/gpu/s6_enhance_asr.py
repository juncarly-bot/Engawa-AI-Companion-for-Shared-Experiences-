"""Stage-6 GPU Task C (T4): BGM-robust ASR via learned spectral-mask enhancement.
FLEURS dev 40 real clips split 24 train / 16 test (same clip -> no leak); real film audio (BBB)
as background at SNR 10/5/0 dB. Trains small U-Net mask on train clips; compares noisy,
spectral-subtraction and U-Net before Whisper-small/base. Also measures environmental sound
retention (ESC-50 test clips before/after U-Net via CLAP zero-shot). Saves checkpoints/metrics."""
import csv, gc, io, json, math, os, random, re, subprocess, sys, tarfile, time, unicodedata, zipfile
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
import requests

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s6_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
SEED = 606; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
SR = 16000; NFFT = 512; HOP = 128

# ---------- media downloads ----------
WHISPER_CLIPS = json.loads(Path("/content/fleurs_whisper_40.json").read_text(encoding="utf-8"))
TAR = WORK / "fleurs_dev_audio.tar.gz"
if not TAR.exists():
    with requests.get("https://huggingface.co/datasets/google/fleurs/resolve/main/data/ja_jp/audio/dev.tar.gz", stream=True, timeout=180) as r:
        r.raise_for_status()
        with open(TAR, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
wavdir = WORK / "fleurs_wavs"; wavdir.mkdir(exist_ok=True)
want = {c["filename"] for c in WHISPER_CLIPS}
with tarfile.open(TAR, "r:gz") as tf:
    for m in tf:
        base = os.path.basename(m.name)
        if base in want and m.isfile() and not (wavdir / base).exists(): (wavdir / base).write_bytes(tf.extractfile(m).read())
import librosa, soundfile as sf
from scipy.signal import resample_poly
# film background (BBB) download/extract once
bbb = WORK / "bbb.mp4"; bbbw = WORK / "bbb.wav"
if not bbb.exists():
    log("downloading BBB for real BGM background")
    with requests.get("https://media.w3.org/2010/05/bunny/movie.mp4", stream=True, timeout=180) as r:
        r.raise_for_status()
        with open(bbb, "wb") as f:
            for ch in r.iter_content(1 << 20): f.write(ch)
if not bbbw.exists(): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(bbb), "-vn", "-ac", "1", "-ar", "16000", str(bbbw)], check=True)
bg, _ = sf.read(str(bbbw), dtype="float32")
if bg.ndim > 1: bg = bg.mean(1)
log(f"background {len(bg)/SR:.1f}s; fleurs wavs {len(list(wavdir.glob('*.wav')))}")
# load fleurs train/test split
clips = []
for c in WHISPER_CLIPS:
    w, sr = librosa.load(str(wavdir / c["filename"]), sr=SR, mono=True); clips.append((w.astype(np.float32), c, c["filename"]))
train_clips = clips[:24]; test_clips = clips[24:]
log(f"split train={len(train_clips)} test={len(test_clips)}")

# ---------- U-Net magnitude mask ----------
class UNet(nn.Module):
    def __init__(self):
        super().__init__()
        def blk(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.e1 = blk(1, 16); self.e2 = blk(16, 32); self.e3 = blk(32, 64)
        self.b = blk(64, 128)
        self.d3 = blk(128 + 64, 64); self.d2 = blk(64 + 32, 32); self.d1 = blk(32 + 16, 16); self.out = nn.Conv2d(16, 1, 1)
    def forward(self, x):
        H, W = x.shape[2], x.shape[3]
        h1 = self.e1(x); p1 = F.max_pool2d(h1, 2); h2 = self.e2(p1); p2 = F.max_pool2d(h2, 2); h3 = self.e3(p2); p3 = F.max_pool2d(h3, 2)
        b = self.b(p3)
        u3 = F.interpolate(b, size=h3.shape[2:], mode="bilinear", align_corners=False); u3 = self.d3(torch.cat([u3, h3], 1))
        u2 = F.interpolate(u3, size=h2.shape[2:], mode="bilinear", align_corners=False); u2 = self.d2(torch.cat([u2, h2], 1))
        u1 = F.interpolate(u2, size=h1.shape[2:], mode="bilinear", align_corners=False); u1 = self.d1(torch.cat([u1, h1], 1))
        return torch.sigmoid(self.out(u1))

def stft_mag(wav):
    s = torch.stft(wav, n_fft=NFFT, hop_length=HOP, win_length=NFFT, window=torch.hann_window(NFFT, device=wav.device), return_complex=True)
    return s, torch.abs(s)

def make_bg(seg_len, rng):
    st = rng.randint(0, max(0, len(bg) - seg_len - 1)); b = bg[st:st + seg_len].copy()
    if len(b) < seg_len: b = np.pad(b, (0, seg_len - len(b)))
    return b

def mix_snr(speech, rng, snr_db):
    b = make_bg(len(speech), rng); ps = float(np.mean(speech ** 2)) + 1e-9; pb = float(np.mean(b ** 2)) + 1e-9
    b = b * math.sqrt(ps / (10 ** (snr_db / 10.0)) / pb)
    return (speech + b).astype(np.float32)

unet = UNet().to(device); params = sum(p.numel() for p in unet.parameters()); log(f"UNet params {params/1e6:.2f}M")
opt = torch.optim.AdamW(unet.parameters(), lr=2e-3, weight_decay=1e-4)
AR = 32000; rng = random.Random(606)
t0 = time.time(); losses = []
for step in range(320):
    batch_m = []; batch_c = []
    for k in range(6):
        w, meta, fn = rng.choice(train_clips)
        if len(w) <= AR: crop = np.pad(w, (0, AR - len(w)))
        else: st = rng.randint(0, len(w) - AR); crop = w[st:st + AR]
        snr = rng.choice([-5.0, 0.0, 5.0, 10.0])
        mix = mix_snr(crop, rng, snr); rms = float(np.sqrt(np.mean(mix ** 2))) + 1e-6
        batch_m.append(mix / rms); batch_c.append(crop / rms)
    wm = torch.tensor(np.stack(batch_m), device=device); wc = torch.tensor(np.stack(batch_c), device=device)
    sm, mm = stft_mag(wm); sc, mc = stft_mag(wc)
    mask = unet(mm.unsqueeze(1)).squeeze(1)[:, :mm.shape[1], :mm.shape[2]]
    enh_mag = mask * mm
    loss_mag = F.l1_loss(enh_mag, mc)
    enh_spec = sm * mask; enh_w = torch.istft(enh_spec, n_fft=NFFT, hop_length=HOP, win_length=NFFT, window=torch.hann_window(NFFT, device=device), length=wm.shape[1])
    loss_w = F.l1_loss(enh_w, wc)
    loss = loss_mag + 0.1 * loss_w
    opt.zero_grad(); loss.backward(); opt.step(); losses.append(float(loss.item()))
    if step % 40 == 0: log(f"unet step {step} loss {np.mean(losses[-40:]):.4f} elapsed {time.time()-t0:.1f}s")
unet.eval(); torch.save(unet.state_dict(), OUT / "speech_unet.pt"); log(f"trained UNet {time.time()-t0:.1f}s final {np.mean(losses[-30:]):.4f}")

# spectral subtraction baseline
def spectral_sub(wav, alpha=1.2, floor=0.08):
    with torch.no_grad():
        s, m = stft_mag(torch.tensor(wav, device=device)[None])
        noise = torch.quantile(m, 0.20, dim=2, keepdim=True)
        gain = torch.clamp(1 - alpha * noise / (m + 1e-8), min=floor, max=1.0)
        w = torch.istft(s * gain, n_fft=NFFT, hop_length=HOP, win_length=NFFT, window=torch.hann_window(NFFT, device=device), length=len(wav))
        return w[0].cpu().numpy()

@torch.no_grad()
def enhance_unet(wav):
    rms = float(np.sqrt(np.mean(wav ** 2))) + 1e-6; w = torch.tensor(wav / rms, device=device, dtype=torch.float32)
    s, m = stft_mag(w[None]); mask = unet(m.unsqueeze(1)).squeeze(1)[:, :m.shape[1], :m.shape[2]]
    out = torch.istft(s * mask, n_fft=NFFT, hop_length=HOP, win_length=NFFT, window=torch.hann_window(NFFT, device=device), length=len(wav))
    return (out[0].cpu().numpy() * rms).astype(np.float32)

# ---------- Whisper evaluation ----------
def norm_ja(s):
    s = unicodedata.normalize("NFKC", s or ""); return re.sub(r"[\s、。，．,.!?！？「」『』（）()・ー\-—…:;\"']", "", s).lower()
def edit_distance(a, b):
    if len(a) < len(b): a, b = b, a
    prev = list(range(len(b) + 1))
    for i, ca in enumerate(a, 1):
        cur = [i]
        for j, cb in enumerate(b, 1): cur.append(min(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + (ca != cb)))
        prev = cur
    return prev[-1]

from transformers import WhisperProcessor, WhisperForConditionalGeneration
WHISPER_MODELS = [("small", "openai/whisper-small"), ("base", "openai/whisper-base")]
# build test condition audio once: 16 clips × conditions clean,snr10,snr5,snr0 stored
test_cond = {}
rng_t = random.Random(707)
for cond in ["clean", "snr10", "snr5", "snr0"]:
    arr = []
    for w, meta, fn in test_clips:
        if cond == "clean": arr.append(w.copy())
        else:
            snr = float(cond.replace("snr", "")); arr.append(mix_snr(w, rng_t, snr))
    test_cond[cond] = arr
# precompute noisy/ss/unet enhanced audio for each condition
methods_audio = {}
for cond, arr in test_cond.items():
    methods_audio[(cond, "noisy")] = arr
    methods_audio[(cond, "spectral_sub")] = [spectral_sub(w) for w in arr]
    methods_audio[(cond, "unet")] = [enhance_unet(w) for w in arr]
# optional SNR -5 for noisy vs unet only? include extra for small? keep 4 conditions.

asr_out = {"dataset": "FLEURS dev 40 real clips split train 24 (enhancement training) / test 16 (held-out); background = real Big Buck Bunny film audio; mixtures artificial real+real; Whisper T4", "models": {}}
for short, mid in WHISPER_MODELS:
    t0 = time.time(); proc = WhisperProcessor.from_pretrained(mid); model = WhisperForConditionalGeneration.from_pretrained(mid, torch_dtype=torch.float16).to(device).eval(); load_s = time.time() - t0
    torch.cuda.reset_peak_memory_stats(); mres = {}
    conds = ["clean", "snr10", "snr5", "snr0"] if short == "small" else ["clean", "snr0"]
    meths = ["noisy", "spectral_sub", "unet"]
    for cond in conds:
        for meth in meths:
            arr = methods_audio[(cond, meth)]; errs = 0; chars = 0; lat = []
            for j, wav in enumerate(arr):
                ref = test_clips[j][1]["text"]
                inp = proc(wav, sampling_rate=SR, return_tensors="pt"); feats = inp["input_features"].to(device, dtype=torch.float16)
                torch.cuda.synchronize(); tt = time.time()
                with torch.no_grad(): ids = model.generate(feats, language="ja", task="transcribe", max_new_tokens=128)
                torch.cuda.synchronize(); lat.append(time.time() - tt)
                hyp = proc.batch_decode(ids, skip_special_tokens=True)[0].strip(); nr, nh = norm_ja(ref), norm_ja(hyp)
                errs += edit_distance(nr, nh); chars += len(nr)
            mres[f"{cond}:{meth}"] = {"corpus_cer": round(errs / max(1, chars), 4), "latency_mean_s": round(float(np.mean(lat)), 3)}
            log(f"whisper-{short} {cond}:{meth} cer={mres[f'{cond}:{meth}']['corpus_cer']} lat={mres[f'{cond}:{meth}']['latency_mean_s']}")
    asr_out["models"][short] = {"model_id": mid, "load_s": round(load_s, 1), "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1), "conditions": mres, "total_wall_s": round(time.time() - t0, 1)}
    sj("enhancement_asr_metrics.json", asr_out)
    del model, proc; cleanup()

# ---------- environmental sound retention (ESC-50 test clips before/after U-Net; CLAP zero-shot) ----------
try:
    esc_dir = WORK / "ESC-50-master"
    if not (esc_dir / "meta" / "esc50.csv").exists():
        z = WORK / "esc50.zip"
        if not z.exists():
            log("downloading ESC-50 zip")
            with requests.get("https://codeload.github.com/karoldvl/ESC-50/zip/refs/heads/master", stream=True, timeout=180) as r:
                r.raise_for_status()
                with open(z, "wb") as f:
                    for ch in r.iter_content(1 << 20): f.write(ch)
        with zipfile.ZipFile(z) as zf: zf.extractall(WORK)
    rows = list(csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8")))
    classes = sorted({r["category"] for r in rows}); c2i = {c: i for i, c in enumerate(classes)}
    test_rows = [r for r in rows if int(r["fold"]) >= 4]
    rng_e = np.random.RandomState(808); pick = [test_rows[i] for i in rng_e.permutation(len(test_rows))[:100]]
    esc_wavs = [librosa.load(str(esc_dir / "audio" / r["filename"]), sr=SR, mono=True)[0].astype(np.float32) for r in pick]
    label_ids = np.array([c2i[r["category"]] for r in pick])
    from transformers import AutoProcessor, ClapModel
    mid = "laion/clap-htsat-unfused"; cp = AutoProcessor.from_pretrained(mid); cm = ClapModel.from_pretrained(mid).to(device).eval()
    def cemb(o):
        if hasattr(o, "pooler_output") and o.pooler_output is not None: return o.pooler_output
        if hasattr(o, "last_hidden_state"): return o.last_hidden_state.mean(1)
        return o
    prompts = [f"This is a sound of {c}." for c in classes]
    tin = cp(text=prompts, return_tensors="pt", padding=True); tin = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in tin.items()}
    with torch.no_grad(): t = cemb(cm.get_text_features(**tin)).float(); t = t / t.norm(dim=-1, keepdim=True); t_np = t.cpu().numpy()
    def clap_preds(wavs):
        outs = []
        for i in range(0, len(wavs), 16):
            arrs = [resample_poly(w, 3, 1).astype(np.float32) for w in wavs[i:i + 16]]
            inp = cp(audio=arrs, sampling_rate=48000, return_tensors="pt", padding=True); inp = {k: (v.to(device) if hasattr(v, "to") else v) for k, v in inp.items()}
            with torch.no_grad(): a = cemb(cm.get_audio_features(**inp)).float(); a = a / a.norm(dim=-1, keepdim=True); outs.append(a.cpu().numpy())
        return np.concatenate(outs, 0) @ t_np.T
    orig_logits = clap_preds(esc_wavs)
    enh_wavs = [enhance_unet(w) for w in esc_wavs]
    enh_logits = clap_preds(enh_wavs)
    top1_orig = float(np.mean(orig_logits.argmax(1) == label_ids)); top1_enh = float(np.mean(enh_logits.argmax(1) == label_ids))
    # also SS
    ss_logits = clap_preds([spectral_sub(w) for w in esc_wavs]); top1_ss = float(np.mean(ss_logits.argmax(1) == label_ids))
    retention = {"n_clips": len(esc_wavs), "clap_zero_shot_top1_original": round(top1_orig, 4), "clap_zero_shot_top1_after_unet": round(top1_enh, 4), "clap_zero_shot_top1_after_spectral_sub": round(top1_ss, 4),
                 "delta_unet": round(top1_enh - top1_orig, 4), "delta_ss": round(top1_ss - top1_orig, 4), "note": "ESC-50 real environmental clips passed through speech enhancement (no background added); tests whether speech-denoising destroys non-speech events"}
    asr_out["environmental_event_retention"] = retention
    sj("enhancement_asr_metrics.json", asr_out); log("RETENTION " + json.dumps(retention))
    del cm, cp, t; cleanup()
except Exception as e:
    import traceback; log("RETENTION ERROR " + repr(e) + traceback.format_exc()[-1200:])

log("ENHANCE SCRIPT FINISHED")
print("FINAL_ENHANCE=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}, ensure_ascii=False))
