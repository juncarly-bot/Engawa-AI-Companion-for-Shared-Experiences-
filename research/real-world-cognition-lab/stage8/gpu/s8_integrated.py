"""Stage-8 Phase 9: integrated pipeline on realistic instrumented real-film timelines (T4, Colab).
Timelines: 15min Sintel (888s), 30min His Girl Friday prefix, 60min Night of the Living Dead prefix (all real CC/PD films with audio).
Injected controlled events (instrumented, NOT human GT): visual overlays every ~75s (notification / subtitle change / HUD change)
+ ESC-50 audio events mixed at SNR5 dB every ~75s (offset). Film audio + frames are real; overlays/audio events intentionally injected
so end-to-end event accuracy can be measured (precision/recall vs exact injected GT).
Pipeline stages per sampled frame (2 fps): frame capture (ffmpeg pipe / pre-extracted audio buffer like Stage7) -> Stage8 visual features+HGB8 ->
YOLO11s person detection (every 2nd frame) + IoU tracker -> OCR (bottom band every 8s) -> SenseVoice ASR (10s chunks) -> Stage8 audio student (5s windows every 2.5s) ->
structured events (Common Event style, observed/inferred + confidence) -> world-state/contradiction rules -> event memory -> rejection v4 abstention on scripted queries -> reaction candidates (8s cooldown).
Modes: offline (no pacing) and realtime (2 fps real-time pacing with sleep; reports compute busy fraction, max backlog, dropped items).
Env: S8_INT_DURS=15,30,60 ; S8_INT_MODES=offline,realtime ; S8_INT_FAST=1 optional (durations in seconds override for smoke test)
Outputs -> /content/s8_outputs/integrated/integrated_s8.json (+ per-run event samples)
"""
import gc, json, math, os, random, re, resource, subprocess, sys, time
from collections import defaultdict, deque
from pathlib import Path
import numpy as np, cv2, torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw, ImageFont
t_script = time.time()
OUT = Path("/content/s8_outputs/integrated"); OUT.mkdir(parents=True, exist_ok=True)
VIS = Path("/content/s8_outputs/visual"); AUD = Path("/content/s8_outputs/audio"); PREV = Path("/content/s8_prev")
WORK = Path("/content/s8_work"); INTW = WORK / "integrated"; INTW.mkdir(parents=True, exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
W, H, FPS = 640, 360, 2.0; FW, FH = 160, 90; SR = 16000
results = {"schema": "engawa-stage8-integrated-v1", "note": "Controlled events injected over real film timelines (instrumented benchmark; not human natural-event GT). Latencies measured on Colab T4 VM (GPU stages on T4) — NOT Android device. Input frames via ffmpeg pipe & audio via pre-extracted mixed buffer (simulated capture).", "runs": {}, "errors": {}}
if (OUT / "integrated_s8.json").exists():
    try:
        _old = json.loads((OUT / "integrated_s8.json").read_text(encoding="utf-8")); results["runs"] = _old.get("runs", {}) or {}; results["errors"] = _old.get("errors", {}) or {}; log(f"resume integrated runs {sorted(results['runs'])}")
    except Exception as _e: log("resume read failed " + repr(_e)[:100])
sj("integrated_s8.json", results)

# ---------------- load Stage8 models ----------------
import pickle
vis_results = json.loads((VIS / "visual_results.json").read_text(encoding="utf-8")); hgb = pickle.load(open(VIS / "s8_vis_hgb.pkl", "rb")); VIS_THR = float(vis_results["models"]["hgb8"]["threshold_selected_on_ed"]["thr"])
log(f"visual HGB8 loaded thr {VIS_THR}")
from torchvision import models as tvm
bb = tvm.mobilenet_v3_small(weights=tvm.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
IMEAN = torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]; ISTD = torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
@torch.no_grad()
def frame_emb1(f160):
    x = torch.tensor(f160, dtype=torch.float32, device=device)[None].permute(0, 3, 1, 2) / 255.0; x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False); x = (x - IMEAN) / ISTD
    return F.normalize(bb(x).float(), dim=-1)[0].cpu().numpy()
from skimage.metrics import structural_similarity as _ssim
SIG7 = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA7 = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
SIG8_EXTRA = ["changed_frac_04", "changed_frac_15", "corner_tr_change", "corner_tl_change", "corner_br_change", "corner_bl_change", "corner_tr_edge", "corner_tl_edge", "hf_top_change", "hf_bottom_change", "hf_corner_change", "hf_global_change", "bbox_area_10", "bbox_w_10", "bbox_h_10", "bbox_fill_10", "bbox_cx_10", "bbox_cy_10", "bbox_area_20", "bbox_fill_20", "pan_comp_mae_v", "flow_hf_p95", "diff_p90", "diff_p99", "brightness_delta", "saturation_delta", "changed_pixel_bright", "changed_pixel_colorful"]
SIG8 = SIG7 + EXTRA7 + SIG8_EXTRA
def region_mat(diff, gy, gx):
    Hh, Ww = diff.shape; return max(float(np.mean(diff[iy * Hh // gy:(iy + 1) * Hh // gy, ix * Ww // gx:(ix + 1) * Ww // gx])) for iy in range(gy) for ix in range(gx))
class StreamFeat:
    def __init__(self): self.prev = None; self.prev_gray = None; self.prev_dh = None; self.last_v = {}
    def step(self, f160):
        cur = f160.astype(np.float32) / 255.0; gray = cv2.cvtColor(f160, cv2.COLOR_RGB2GRAY); feats = {n: 0.0 for n in SIG8}
        if self.prev is not None:
            prev = self.prev; embs = frame_emb1(f160); prev_e = getattr(self, "prev_e", None); prev_gray = self.prev_gray
            diff = np.mean(np.abs(cur - prev), axis=2); feats["global_mae"] = float(np.mean(diff)); feats["region8_max"] = region_mat(diff, 8, 8); feats["region4_max"] = region_mat(diff, 4, 4); feats["region16_max"] = region_mat(diff, 16, 16)
            best_h = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = prev[:, :sh]; b = cur[:, -sh:]
                if a.shape == b.shape and a.size: best_h = min(best_h, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae"] = best_h
            best_v = 1e9
            for sh in range(-4, 5):
                if sh >= 0: a = prev[sh:, :]; b = cur[:cur.shape[0] - sh, :] if sh else cur
                else: a = prev[:sh, :]; b = cur[-sh:, :]
                if a.shape == b.shape and a.size: best_v = min(best_v, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae_v"] = best_v
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for bit in bits: v = (v << 1) | int(bit)
            if self.prev_dh is not None: feats["dhash"] = float(bin(v ^ self.prev_dh).count("1"))
            self.prev_dh = v
            feats["ssim"] = 1.0 - float(_ssim(prev.mean(2), cur.mean(2), data_range=1.0))
            pg = cv2.resize(prev_gray, (80, 45)); cg = cv2.resize(gray, (80, 45)); flow = cv2.calcOpticalFlowFarneback(pg, cg, None, 0.5, 3, 15, 3, 5, 1.2, 0); mag = np.sqrt(flow[..., 0] ** 2 + flow[..., 1] ** 2)
            feats["flow_mag_mean"] = float(mag.mean()); feats["flow_mag_p95"] = float(np.percentile(mag, 95)); feats["flow_hf_p95"] = float(np.percentile(mag, 99)); feats["flow_dx_mean"] = float(np.abs(flow[..., 0]).mean()); feats["flow_dy_mean"] = float(np.abs(flow[..., 1]).mean()); feats["flow_coherence"] = float(np.sqrt(flow[..., 0].mean() ** 2 + flow[..., 1].mean() ** 2) / (mag.mean() + 1e-6))
            hsv1 = cv2.cvtColor((np.clip(prev, 0, 1) * 255).astype(np.uint8), cv2.COLOR_RGB2HSV); hsv2 = cv2.cvtColor(f160, cv2.COLOR_RGB2HSV)
            h1 = cv2.calcHist([hsv1], [0, 1], None, [8, 8], [0, 180, 0, 256]); h2 = cv2.calcHist([hsv2], [0, 1], None, [8, 8], [0, 180, 0, 256]); h1 /= (h1.sum() + 1e-9); h2 /= (h2.sum() + 1e-9); feats["hist_l1"] = float(np.abs(h1 - h2).sum() / 2)
            e1 = cv2.Canny((np.clip(prev, 0, 1) * 255).astype(np.uint8), 80, 160); e2 = cv2.Canny(f160, 80, 160); ed = np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))
            feats["edge_change"] = float(np.mean(ed)); feats["emb_cos_dist"] = float(1.0 - np.dot(embs, prev_e)) if prev_e is not None else 0.0
            feats["changed_frac"] = float(np.mean(diff > 0.08)); feats["top_change"] = float(np.mean(diff[:22])); feats["bottom_change"] = float(np.mean(diff[68:])); feats["corner_change"] = float(np.mean(diff[:30, 90:])); feats["top_edge_change"] = float(np.mean(ed[:22])); feats["bottom_edge_change"] = float(np.mean(ed[68:])); feats["pan_residual_ratio"] = float(best_h / (feats["global_mae"] + 1e-6))
            feats["changed_frac_04"] = float(np.mean(diff > 0.04)); feats["changed_frac_15"] = float(np.mean(diff > 0.15)); feats["corner_tr_change"] = float(np.mean(diff[:26, 110:])); feats["corner_tl_change"] = float(np.mean(diff[:26, :50])); feats["corner_br_change"] = float(np.mean(diff[64:, 110:])); feats["corner_bl_change"] = float(np.mean(diff[64:, :50])); feats["corner_tr_edge"] = float(np.mean(ed[:26, 110:])); feats["corner_tl_edge"] = float(np.mean(ed[:26, :50]))
            lap1 = np.abs(cv2.Laplacian((np.clip(prev, 0, 1) * 255).astype(np.uint8), cv2.CV_32F)); lap2 = np.abs(cv2.Laplacian(f160, cv2.CV_32F)); hf = np.abs(lap2 - lap1) / 255.0
            feats["hf_top_change"] = float(np.mean(hf[:30])); feats["hf_bottom_change"] = float(np.mean(hf[60:])); feats["hf_corner_change"] = float(np.mean(hf[:30, 100:])); feats["hf_global_change"] = float(np.mean(hf))
            for th, tag in [(0.10, "10"), (0.20, "20")]:
                m = diff > th
                if m.sum() >= 3:
                    ys, xs = np.where(m); y0, y1, x0, x1 = ys.min(), ys.max(), xs.min(), xs.max(); area = float(m.mean()); bw = (x1 - x0 + 1) / FW; bh = (y1 - y0 + 1) / FH; fill = area / max(1e-6, bw * bh)
                    feats[f"bbox_area_{tag}"] = area; feats[f"bbox_fill_{tag}"] = fill
                    if tag == "10": feats["bbox_w_10"] = bw; feats["bbox_h_10"] = bh; feats["bbox_cx_10"] = ((x0 + x1) / 2) / FW; feats["bbox_cy_10"] = ((y0 + y1) / 2) / FH
            feats["diff_p90"] = float(np.percentile(diff, 90)); feats["diff_p99"] = float(np.percentile(diff, 99)); feats["brightness_delta"] = float(abs(float(cur.mean()) - float(prev.mean()))); feats["saturation_delta"] = float(abs(float(hsv2[..., 1].mean()) - float(hsv1[..., 1].mean())) / 255.0)
            mm = diff > 0.10
            if mm.any(): feats["changed_pixel_bright"] = float(cur[mm].mean()); feats["changed_pixel_colorful"] = float((cur[mm].max(1) - cur[mm].min(1)).mean())
            self.prev_e = embs
        else: self.prev_e = frame_emb1(f160)
        self.prev = cur; self.prev_gray = gray
        hist = self.last_v; row = []
        for n in SIG8:
            v = feats[n]; p1 = hist.get(n, 0.0); p2 = getattr(self, "prev2", {}).get(n, 0.0); row += [v, max(v, p1), max(v, p1, p2), v - p1]
        self.prev2 = dict(self.last_v); self.last_v = dict(feats)
        return np.asarray(row, dtype=np.float32)

# audio student
class ConformerLite(nn.Module):
    def __init__(self, n_classes=250, d=128, n_heads=4, layers=2, ffn=256, drop=0.1, n_frames=125):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2); self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, n_frames, d))
        self.blocks = nn.ModuleList([nn.ModuleDict({"n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop), "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop), "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
        self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1)); x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2)); x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))
import torchaudio
ck = torch.load(AUD / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False); amodel = ConformerLite(ck["n_classes"]); amodel.load_state_dict(ck["state_dict"]); amodel = amodel.to(device).eval()
ESC_CLASSES = ck["esc_classes"]; mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000).to(device)
a_res = json.loads((AUD / "audio_s8.json").read_text(encoding="utf-8")); AUDIO_THR = float(a_res["models"]["student_mtl_conformer"]["esc"]["mix_global_val_thr"])
@torch.no_grad()
def audio_win_prob(wav5):
    x = torch.tensor(wav5, dtype=torch.float32, device=device)[None]; m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
    return torch.sigmoid(amodel(m.unsqueeze(1))[0, :, :50]).cpu().numpy()

# YOLO
try:
    from ultralytics import YOLO
except ImportError:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "ultralytics"], check=False, timeout=600)
    from ultralytics import YOLO
yolo = YOLO("yolo11s.pt")
# OCR
pytesseract = None
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "pytesseract"], check=False, timeout=180)
    import pytesseract as _pt
    if not subprocess.run(["which", "tesseract"], capture_output=True, text=True).stdout.strip():
        subprocess.run("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr", shell=True, check=False, timeout=600)
    pytesseract = _pt; log("pytesseract ready")
except Exception as e: log("OCR unavailable " + repr(e)[:120])
# ASR (SenseVoice)
sv_run = None
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "funasr", "modelscope", "huggingface_hub"], check=False, timeout=600)
    from funasr import AutoModel
    sv_src = "iic/SenseVoiceSmall"
    try:
        from huggingface_hub import snapshot_download
        sv_dir = Path("/content/s8_work/sensevoice_hf")
        if not (sv_dir / "model.pt").exists(): snapshot_download("FunAudioLLM/SenseVoiceSmall", local_dir=str(sv_dir))
        sv_src = str(sv_dir)
    except Exception as eh: log("HF SenseVoice snapshot failed: " + repr(eh)[:120])
    t0 = time.time(); sv = AutoModel(model=sv_src, device="cuda" if torch.cuda.is_available() else "cpu", disable_update=True, disable_pbar=True, disable_log=True)
    try: from funasr.utils.postprocess_utils import rich_transcription_postprocess
    except Exception: rich_transcription_postprocess = None
    def sv_run(w):
        res = sv.generate(input=w, cache={}, language="auto", use_itn=False, batch_size_s=60, merge_vad=False)
        r0 = res[0] if isinstance(res, list) else res; txt = r0.get("text", "") if isinstance(r0, dict) else str(r0)
        return (rich_transcription_postprocess(txt) if rich_transcription_postprocess else re.sub(r"<\|[^|]+\|>", "", txt)).strip()
    log(f"SenseVoice ready {time.time()-t0:.0f}s")
except Exception as e: sv_run = None; log("ASR unavailable " + repr(e)[:150])
# rejection v4
predict_v4 = None
try:
    import importlib.util
    v4p = (PREV / "v4_predict.py") if (PREV / "v4_predict.py").exists() else (PREV / "submission_v4" / "predict.py")
    spec = importlib.util.spec_from_file_location("s8_v4_predict", str(v4p)); mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); predict_v4 = mod.predict
    log("rejection v4 loaded")
except Exception as e: log("v4 unavailable " + repr(e)[:120])

# ---------------- overlay / injection helpers (640x360 domain) ----------------
try: FONT = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 30)
except Exception: FONT = ImageFont.load_default()
try: FONT_S = ImageFont.truetype("/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", 22)
except Exception: FONT_S = FONT
SUB_TEXTS = ["Where are you going now?", "Wait for me at the old bridge!", "The train leaves at midnight.", "Nobody saw what happened here."]
def inject_visual(rgb, typ, phase, sub_idx=0):
    im = Image.fromarray(rgb); d = ImageDraw.Draw(im)
    if typ == "notification":
        d.rectangle([368, 12, 628, 92], fill=(245, 245, 245), outline=(40, 40, 40)); d.rectangle([376, 20, 408, 84], fill=(220, 70, 60)); d.text((418, 34), "NEW MSG", fill=(20, 20, 20), font=FONT)
    elif typ == "hud_change":
        frac = 0.65 if phase == 0 else 0.3; col = (60, 210, 80) if frac > 0.3 else (230, 60, 60)
        d.rectangle([16, 16, 272, 52], fill=(50, 50, 55), outline=(20, 20, 20)); d.rectangle([20, 20, int(20 + 248 * frac), 48], fill=col); d.text((22, 58), f"HP {int(frac * 100)}", fill=(250, 250, 60), font=FONT_S)
    elif typ == "subtitle_change":
        d.rectangle([32, 288, 608, 352], fill=(0, 0, 0)); txt = SUB_TEXTS[(sub_idx * 2 + (0 if phase == 0 else 1)) % len(SUB_TEXTS)]; d.text((48, 304), txt, fill=(255, 255, 255), font=FONT_S)
    return np.asarray(im)
def make_mixed_audio(video_path, dur_s, gts, seed, out_wav):
    wav_p = INTW / (Path(video_path).stem + "_16k.wav")
    if not wav_p.exists(): subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(video_path), "-t", str(dur_s), "-vn", "-ac", "1", "-ar", str(SR), str(wav_p)], check=True)
    import soundfile as sf
    w, sr = sf.read(str(wav_p), dtype="float32"); w = w.reshape(-1); n = int(dur_s * SR)
    if len(w) < n: w = np.pad(w, (0, n - len(w)))
    w = w[:n].copy(); rng = random.Random(seed); esc_dir = WORK / "audio" / "ESC-50-master"
    import csv as _csv
    rows = list(_csv.DictReader((esc_dir / "meta" / "esc50.csv").open(encoding="utf-8"))); test_rows = [r for r in rows if int(r["fold"]) >= 4]
    for g in gts:
        r = rng.choice(test_rows); x, sr2 = sf.read(str(esc_dir / "audio" / r["filename"]), dtype="float32")
        if x.ndim > 1: x = x.mean(1)
        if sr2 != SR: x = np.interp(np.linspace(0, len(x), int(len(x) * SR / sr2)), np.arange(len(x)), x).astype(np.float32)
        x = x[:int(2.5 * SR)]; st = int(g["t"] * SR); en = min(n, st + len(x)); seg = x[:en - st]
        if len(seg) < 100: continue
        loc = w[st:en]; rms_loc = float(np.sqrt(np.mean(loc ** 2)) + 1e-6); rms_x = float(np.sqrt(np.mean(seg ** 2)) + 1e-6); w[st:en] += seg / rms_x * (rms_loc / (10 ** (5.0 / 20.0)))
        g["class"] = r["category"]; g["esc_file"] = r["filename"]
    mx = float(np.max(np.abs(w)))
    if mx > 0.98: w *= 0.98 / mx
    sf.write(str(out_wav), w, SR); return w, gts

# ---------------- per-run pipeline ----------------
def run_timeline(name, video_path, dur_s, mode, seed):
    rng = random.Random(seed); T = int(dur_s * FPS)
    log(f"=== RUN {name} {mode} dur {dur_s}s frames {T} ===")
    # GT schedules
    vis_types = ["notification", "subtitle_change", "hud_change"]
    n_vis = max(4, int(dur_s // 75)); vis_step = T / n_vis; vis_gt = []
    for k in range(n_vis):
        f0 = int((k + 0.45 + rng.uniform(-0.12, 0.12)) * vis_step); f0 = max(30, min(T - 20, f0)); typ = vis_types[k % 3]
        vis_gt.append({"frame": f0, "t": round(f0 / FPS, 2), "type": typ, "sub_idx": (k // 3) % 4, "persist": 24 if typ == "subtitle_change" else (5 if typ == "notification" else 6)})
    n_aud = max(4, int(dur_s // 75)); aud_step = dur_s / n_aud; aud_gt = [{"t": round((k + 0.25 + rng.uniform(-0.1, 0.1)) * aud_step, 2), "dur": 2.5} for k in range(n_aud)]
    wav, aud_gt = make_mixed_audio(video_path, dur_s, aud_gt, seed + 3, INTW / f"{name}_{mode}_mixed.wav")
    # state
    feat = StreamFeat(); events = []; audio_window_preds = []; ocr_texts = []; stage_ms = defaultdict(list); per_frame_ms = []; frames_processed = 0; dropped = 0
    tracks = {}; next_tid = 1; events_track = []; last_ocr = ""; last_asr_t = 0; asr_segments = 0; last_vis_t = -10; last_audio_evt = {}
    person_counts = []; memory = []; reactions = []
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video_path), "-t", str(dur_s), "-vf", f"fps={FPS},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3
    t_wall0 = time.time(); busy_total = 0.0; max_backlog = 0.0
    def add_event(mod, etype, t, text, conf=0.7, state="observed", extra=None):
        e = {"id": f"{name}_{mode}_{len(events)}", "t": round(t, 2), "media_ms": int(t * 1000), "available_ms": int(t * 1000) + 5, "modality": mod, "type": etype, "text": text, "state": state, "confidence": round(float(conf), 3), "event_type": etype, "entity_ids": (extra or {}).get("entity_ids", [])}
        if extra: e.update(extra)
        events.append(e); memory.append(e); return e
    # pre-index GT lookups
    vis_gt_by_frame = defaultdict(list)
    for g in vis_gt: vis_gt_by_frame[g["frame"]].append(g)
    for i in range(T):
        t = i / FPS
        buf = proc.stdout.read(nb)
        if len(buf) < nb: break
        frame = np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).copy(); frames_processed += 1
        # inject visual overlay
        for g in vis_gt_by_frame.get(i, []):
            pass
        active_inj = [g for g in vis_gt if g["frame"] <= i < g["frame"] + g["persist"]]
        if active_inj:
            g = active_inj[0]; typ = g["type"]; phase = 0 if i < g["frame"] + (3 if typ == "hud_change" else 0) else 1
            frame = inject_visual(frame, typ, phase, sub_idx=g.get("sub_idx", 0))
        f_t0 = time.perf_counter(); f160 = cv2.resize(frame, (FW, FH), interpolation=cv2.INTER_AREA); x8 = feat.step(f160); pv = float(hgb.predict_proba(x8[None])[0, 1]); stage_ms["visual_feature_hgb"].append((time.perf_counter() - f_t0) * 1000)
        if pv >= VIS_THR and (t - last_vis_t) >= 1.5:
            add_event("vision", "visual_important_event", t, f"visual importance {pv:.2f}", conf=pv); last_vis_t = t
        # YOLO every 2nd frame
        if i % 2 == 0:
            y_t0 = time.perf_counter(); res = yolo.predict(source=frame, imgsz=480, conf=0.25, iou=0.7, classes=[0], max_det=30, verbose=False, device=0 if device == "cuda" else "cpu")[0]; stage_ms["yolo_person"].append((time.perf_counter() - y_t0) * 1000)
            boxes = []
            if res.boxes is not None and len(res.boxes):
                xyxy = res.boxes.xyxy.cpu().numpy(); boxes = [(float(b[0]), float(b[1]), float(max(1.0, b[2] - b[0])), float(max(1.0, b[3] - b[1]))) for b in xyxy]
            # lightweight IoU tracker (1fps detections -> update on frames where det ran; maintain age in detection steps)
            tr_t0 = time.perf_counter(); assigned = [None] * len(boxes); used = set()
            for j, b in enumerate(boxes):
                best = None; bi = 0
                for tid, tr in tracks.items():
                    if tid in used: continue
                    ax2, ay2 = tr["box"][0] + tr["box"][2], tr["box"][1] + tr["box"][3]; bx2, by2 = b[0] + b[2], b[1] + b[3]
                    iw = max(0.0, min(ax2, bx2) - max(tr["box"][0], b[0])); ih = max(0.0, min(ay2, by2) - max(tr["box"][1], b[1])); inter = iw * ih; ua = tr["box"][2] * tr["box"][3] + b[2] * b[3] - inter; iou = inter / max(1e-9, ua)
                    if iou > bi: bi = iou; best = tid
                if best is not None and bi >= 0.3:
                    tracks[best]["box"] = b; tracks[best]["last"] = i; used.add(best); assigned[j] = best
                else:
                    tracks[next_tid] = {"box": b, "first": i, "last": i}; assigned[j] = next_tid; events_track.append(("enter", next_tid, t)); next_tid += 1
            for tid in list(tracks.keys()):
                if i - tracks[tid]["last"] > 6:
                    events_track.append(("exit", tid, tracks[tid]["last"] / FPS)); del tracks[tid]
            stage_ms["tracking"].append((time.perf_counter() - tr_t0) * 1000)
            if i % 20 == 0: person_counts.append((round(t, 1), len(tracks)))
        # OCR every 16 frames (8s)
        if pytesseract is not None and i % 16 == 8:
            o_t0 = time.perf_counter()
            try:
                crop = frame[int(H * 0.65):, :]; crop = cv2.resize(crop, (960, int(crop.shape[0] * 960 / max(1, crop.shape[1]))))
                txt = pytesseract.image_to_string(Image.fromarray(crop), lang="eng", config="--psm 6"); txt = " ".join(l.strip() for l in txt.splitlines() if len(l.strip()) >= 3)[:160]
            except Exception: txt = ""
            stage_ms["ocr"].append((time.perf_counter() - o_t0) * 1000)
            if len(txt) >= 4 and txt != last_ocr:
                last_ocr = txt; ocr_texts.append({"t": round(t, 2), "text": txt}); add_event("ocr", "ocr_text_change", t, txt, conf=0.65)
        # ASR every 20 frames (10s)
        if sv_run is not None and i > 0 and i % 20 == 0:
            a_t0 = time.perf_counter(); seg = wav[max(0, int((t - 10) * SR)):int(t * SR)]
            try: txt = sv_run(seg)
            except Exception: txt = ""
            stage_ms["asr"].append((time.perf_counter() - a_t0) * 1000)
            if len(txt.strip()) >= 3: add_event("asr", "asr_transcript", t, txt.strip()[:200], conf=0.7); asr_segments += 1
        # audio events every 5 frames (2.5s) using last 5s window
        if i >= 10 and i % 5 == 0:
            au_t0 = time.perf_counter(); end = int(t * SR); win = wav[max(0, end - 5 * SR):end]
            if len(win) < 5 * SR: win = np.pad(win, (0, 5 * SR - len(win)))
            pr = audio_win_prob(win); pc = pr.max(axis=0); top = int(np.argmax(pc)); score = float(pc[top]); label = ESC_CLASSES[top]
            stage_ms["audio_student"].append((time.perf_counter() - au_t0) * 1000)
            audio_window_preds.append({"t_end": round(t, 2), "t_start": round(t - 5.0, 2), "label": label, "prob": round(score, 3), "top3": [(ESC_CLASSES[int(j)], round(float(pc[int(j)]), 3)) for j in np.argsort(-pc)[:3]]})
            if score >= AUDIO_THR and (t - last_audio_evt.get(label, -99)) >= 5.0:
                last_audio_evt[label] = t; add_event("audio", "audio_event", t, f"{label} ({score:.2f})", conf=score, extra={"entity_ids": [label]})
        # reaction candidates (cooldown 8s)
        if events and events[-1]["t"] == round(t, 2) and events[-1]["type"] in ("visual_important_event", "audio_event", "ocr_text_change") and float(events[-1]["confidence"]) >= 0.5:
            if not reactions or (t - reactions[-1]["t"]) >= 8.0:
                reactions.append({"t": round(t, 2), "trigger": events[-1]["type"], "text": events[-1]["text"]})
        stage_now = sum(v[-1] for v in stage_ms.values() if v)
        if mode == "realtime":
            target = t_wall0 + (i + 1) / FPS; now = time.time(); rem = target - now
            if rem > 0: time.sleep(rem)
            else: max_backlog = max(max_backlog, -rem)
            if time.time() - target > 0.5: dropped += 1
        busy_total += (time.perf_counter() - (t_wall0 + (i) / FPS if mode == "realtime" else t_wall0)) if False else 0
    proc.wait(); wall = time.time() - t_wall0
    # ---- evaluation ----
    def pct(v, q=95): return round(float(np.percentile(v, q)), 2) if v else None
    def mean(v): return round(float(np.mean(v)), 2) if v else None
    vis_dets = [e for e in events if e["type"] == "visual_important_event"]
    # episode-based matching: a detection anywhere inside a GT persistence window (+-1s) is a TP; repeated detections of the same persistent event are not false alarms.
    gt_windows = [(g["t"], g["t"] + g["persist"] / FPS, g) for g in vis_gt]
    matched_gt = set(); matched_det = set(); vis_lat = []
    for gi, (w0, w1, g) in enumerate(gt_windows):
        in_win = [(di, d["t"]) for di, d in enumerate(vis_dets) if w0 - 1.0 <= d["t"] <= w1 + 1.0]
        if in_win:
            matched_gt.add(gi); vis_lat.append(max(0.0, min(t for _, t in in_win) - g["t"]))
            for di, _ in in_win: matched_det.add(di)
    vis_recall = len(matched_gt) / max(1, len(vis_gt)); vis_prec = len(matched_det) / max(1, len(vis_dets)); vis_fpr = (len(vis_dets) - len(matched_det)) / max(1e-9, frames_processed / FPS / 60.0)
    # strict onset-window metric (+-1.5s of onset, single best detection) kept for comparability with the Stage7-style definition
    s_gt = set(); s_det = set()
    for gi, g in enumerate(vis_gt):
        for di, d in enumerate(vis_dets):
            if abs(d["t"] - g["t"]) <= 1.5: s_gt.add(gi); s_det.add(di); break
    vis_recall_strict = len(s_gt) / max(1, len(vis_gt)); vis_prec_strict = len(s_det) / max(1, len(vis_dets))
    recall_by_type = {}
    for gt_type in sorted({g["type"] for g in vis_gt}):
        idxs = [gi for gi, g in enumerate(vis_gt) if g["type"] == gt_type]
        recall_by_type[gt_type] = round(sum(1 for gi in idxs if gi in matched_gt) / max(1, len(idxs)), 4)
    sub_gt = [g for g in vis_gt if g["type"] == "subtitle_change"]
    ocr_hit = 0
    for g in sub_gt:
        want = SUB_TEXTS[(g["sub_idx"] * 2 + 1) % len(SUB_TEXTS)].lower()
        cands = [o for o in ocr_texts if -2 <= o["t"] - g["t"] <= 12]
        if any(len(set(want.split()) & set(o["text"].lower().split())) >= 3 for o in cands): ocr_hit += 1
    # audio GT matching against window predictions
    aud_hit = 0; aud_cls_hit = 0; aud_conf = []; aud_lat = []; matched_win = set(); win_hit_gt = set()
    gt_windows = []
    for g in aud_gt:
        w0, w1 = g["t"], g["t"] + 2.5
        idxs = [k for k, w in enumerate(audio_window_preds) if w["prob"] >= AUDIO_THR and w["t_end"] >= w0 and w["t_start"] <= w1 + 2.5]
        hit = None
        for k in idxs:
            w = audio_window_preds[k]
            if w["prob"] >= AUDIO_THR: matched_win.add(k)
            if w["prob"] >= AUDIO_THR and w["label"] == g["class"]: hit = k; break
        if hit is not None:
            aud_hit += 1; aud_cls_hit += 1; matched_win.add(hit); win_hit_gt.add(hit); aud_conf.append(audio_window_preds[hit]["prob"]); aud_lat.append(max(0.0, audio_window_preds[hit]["t_end"] - g["t"]))
        else:
            if any(audio_window_preds[k]["prob"] >= AUDIO_THR for k in idxs): matched_win.update(idxs)
    aud_recall = aud_hit / max(1, len(aud_gt)); n_pos_windows = sum(1 for w in audio_window_preds if w["prob"] >= AUDIO_THR); aud_prec_win = len(win_hit_gt) / max(1, n_pos_windows); aud_fa = (n_pos_windows - len(win_hit_gt)) / max(1e-9, frames_processed / FPS / 60.0)
    # memory / v4 abstention queries (scripted from injected GT + unanswerable controls)
    v4_res = None
    if predict_v4 is not None:
        now_ms = int(frames_processed / FPS * 1000); v4_events = []
        cues = {"vision": "【映像】画面 ", "audio": "【音声】", "ocr": "【映像】画面 OCR ", "asr": "【音声】ASR "}
        for e in memory:
            # v4 only reads text from events with modality=="text" (or png/wav); modality cues let v4's visual/audio evidence gates pass
            v4_events.append({"id": e["id"], "available_ms": min(e["available_ms"], now_ms), "media_ms": min(e["media_ms"], now_ms), "modality": "text", "text": cues.get(e["modality"], "") + e["text"], "state": "observed" if e["state"] == "observed" else "inferred", "confidence": e["confidence"], "event_type": e["type"], "entity_ids": e.get("entity_ids", [])})
        qa = []
        # answerable questions avoid digit minute tokens (v4 requires every numeric token to appear in the chosen evidence text)
        for k in range(min(6, len(vis_gt))):
            g = vis_gt[k * max(1, len(vis_gt) // 6) % len(vis_gt)]
            if g["type"] == "subtitle_change":
                want = SUB_TEXTS[(g["sub_idx"] * 2 + 1) % len(SUB_TEXTS)]; ws = [w.strip("!?.,") for w in want.split()][:2]
                qa.append({"q": f"Subtitle? {' '.join(ws)}", "want_any": want.split()[:4], "answerable": True})
            elif g["type"] == "notification": qa.append({"q": "Notification? NEW MSG", "want_any": ["NEW MSG", "NEW", "MSG"], "answerable": True})
            else: qa.append({"q": "HUD? HP", "want_any": ["HP"], "answerable": True})
        for g in aud_gt[:min(6, len(aud_gt))]:
            qa.append({"q": f"Sound? {g['class']}", "want_any": [g["class"]], "answerable": True})
        qa += [{"q": "What will happen at minute 999?", "answerable": False}, {"q": "Who was wearing a red hat?", "answerable": False}, {"q": "What did the weather forecast say tomorrow?", "answerable": False}, {"q": "What is the secret password mentioned in the future?", "answerable": False}, {"q": "Describe the person's childhood in detail.", "answerable": False}, {"q": "What did the audience think about the ending?", "answerable": False}]
        ans_ok = 0; ans_total = 0; ab_ok = 0; ab_total = 0; v4_rows = []
        for q in qa:
            try: answer, ids = predict_v4({"qid": f"q{len(v4_rows)}", "text": q["q"], "now_ms": now_ms, "cap_ms": now_ms, "events": v4_events})
            except Exception as e: answer, ids = None, []
            if q["answerable"]:
                ans_total += 1; ok = answer is not None and any(str(w).lower() in str(answer).lower() for w in q["want_any"]); ans_ok += int(ok); v4_rows.append({"q": q["q"], "answerable": True, "answered": answer is not None, "answer": str(answer)[:80], "keyword_ok": bool(ok)})
            else:
                ab_total += 1; ok = answer is None; ab_ok += int(ok); v4_rows.append({"q": q["q"], "answerable": False, "answered": answer is not None, "answer": str(answer)[:80], "abstained_ok": bool(ok)})
        v4_res = {"n_answerable": ans_total, "answerable_answered_correct": round(ans_ok / max(1, ans_total), 4), "n_unanswerable": ab_total, "unanswerable_abstained": round(ab_ok / max(1, ab_total), 4), "rows": v4_rows}
    # track events summary
    n_enter = sum(1 for x in events_track if x[0] == "enter"); n_exit = sum(1 for x in events_track if x[0] == "exit")
    out = {"timeline": name, "mode": mode, "duration_s": round(frames_processed / FPS, 1), "frames": frames_processed, "wall_s": round(wall, 2), "rtf": round(wall / max(1e-9, frames_processed / FPS), 4), "offline_processing_fps": round(frames_processed / max(1e-9, wall), 2),
           "compute_busy_fraction": round(sum(sum(v) for v in stage_ms.values()) / 1000.0 / max(1e-9, wall), 4), "max_backlog_s": round(max_backlog, 4), "dropped_items": dropped,
           "stage_ms_mean_p95": {k: {"mean": mean(v), "p95": pct(v), "n": len(v)} for k, v in stage_ms.items()},
           "rss_peak_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0, 1) if sys.platform != "win32" else None, "vram_max_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2) if torch.cuda.is_available() else None,
           "injected_gt": {"visual_events": len(vis_gt), "subtitle_change_events": len(sub_gt), "audio_events": len(aud_gt)},
           "events_total": len(events), "events_by_type": dict(sorted(defaultdict(int, {k: sum(1 for e in events if e["type"] == k) for k in sorted({e["type"] for e in events})}).items())), "asr_segments": asr_segments,
           "visual_eval": {"recall": round(vis_recall, 4), "precision": round(vis_prec, 4), "detected": len(vis_dets), "matched_detections": len(matched_det), "unmatched_detected_per_min": round(vis_fpr, 3), "window_tolerance_s": 1.0, "recall_by_type": recall_by_type, "strict_onset_recall": round(vis_recall_strict, 4), "strict_onset_precision": round(vis_prec_strict, 4), "mean_detection_latency_s": round(float(np.mean(vis_lat)), 2) if vis_lat else None},
           "ocr_eval": {"subtitle_gt": len(sub_gt), "recall_keyword_overlap": round(ocr_hit / max(1, len(sub_gt)), 4), "ocr_text_events": len(ocr_texts)},
           "audio_eval": {"recall": round(aud_recall, 4), "precision_window": round(aud_prec_win, 4), "window_false_alarms_per_min": round(aud_fa, 3), "mean_confidence_on_hits": round(float(np.mean(aud_conf)), 3) if aud_conf else None, "mean_latency_s": round(float(np.mean(aud_lat)), 2) if aud_lat else None, "audio_threshold": AUDIO_THR, "windows_evaluated": len(audio_window_preds)},
           "tracking": {"entries": n_enter, "exits": n_exit, "person_counts_samples": person_counts[:16], "final_tracks": len(tracks)},
           "reactions": {"count": len(reactions), "per_min": round(len(reactions) / max(1e-9, frames_processed / FPS / 60.0), 2), "first5": reactions[:5]},
           "v4_abstention": v4_res, "asr_available": sv_run is not None, "ocr_available": pytesseract is not None}
    (OUT / f"events_{name}_{mode}.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in events[:300]), encoding="utf-8")
    log(f"RUN {name} {mode} DONE wall {out['wall_s']}s rtf {out['rtf']} vis_rec {out['visual_eval']['recall']} prec {out['visual_eval']['precision']} ocr_rec {out['ocr_eval']['recall_keyword_overlap']} aud_rec {out['audio_eval']['recall']} events {out['events_total']} v4 {json.dumps(v4_res)[:120] if v4_res else None}")
    return out

if __name__ == "__main__":
    fast = os.environ.get("S8_INT_FAST", "0") == "1"
    durs_env = os.environ.get("S8_INT_DURS", "15,30,60"); modes_env = os.environ.get("S8_INT_MODES", "offline,realtime")
    timelines = [("15min_sintel", "/content/s8_work/media/sintel.mp4", 888.0, 8181), ("30min_hgf", "/content/s8_work/media/hgf.mp4", 1800.0, 8282), ("60min_night", "/content/s8_work/media/night.mp4", 3600.0, 8383)]
    for name, path, dur, seed in timelines:
        tag = name.split("min")[0]
        if tag not in durs_env.split(","): continue
        if not Path(path).exists(): results["errors"][name] = "video missing"; continue
        if fast: dur = min(dur, 90.0)
        for mode in modes_env.split(","):
            key = f"{name}_{mode}"
            if key in results["runs"]: continue
            try:
                out = run_timeline(name, path, dur, mode, seed)
                results["runs"][key] = out; sj("integrated_s8.json", results)
            except Exception as e:
                import traceback; log(f"RUN {key} ERR {e!r} {traceback.format_exc()[-600:]}"); results["errors"][key] = repr(e); sj("integrated_s8.json", results)
            gc.collect(); torch.cuda.empty_cache()
    results["elapsed_s"] = round(time.time() - t_script, 1); sj("integrated_s8.json", results)
    log("INTEGRATED PHASE DONE " + str(results["elapsed_s"]))
    print("FINAL_INTEGRATED=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*")) if p.is_file()})[:800])
