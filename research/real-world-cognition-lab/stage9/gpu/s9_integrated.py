"""Stage-9 integrated perception pipeline on instrumented real-film timelines (offline GPU batch evaluation on L4).
Same injection protocol/timelines/QA as Stage 8 (15min Sintel, 30min HGF, 60min Night; controlled overlays + ESC-50 sounds mixed at SNR5dB),
but perception uses Stage-9 models: S9EventCNN (visual), S9 improved Conformer audio student, Tesseract OCR, SenseVoice ASR, v4 abstention.
No realtime pacing here: measured per-call service latencies + traces are saved for the Stage-9 asynchronous scheduler simulation (CPU).
Outputs -> /content/s9_outputs/integrated/integrated_s9.json + detail_{timeline}.json + events_{timeline}.jsonl"""
import gc, json, os, random, re, resource, subprocess, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np, cv2, torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw, ImageFont
sys.path.insert(0, "/content/s9_code")
import s9_common as C
OUT = C.OUT / "integrated"; OUT.mkdir(parents=True, exist_ok=True)
INTW = C.WORK / "integrated"; INTW.mkdir(parents=True, exist_ok=True)
seed0 = 909; random.seed(seed0); np.random.seed(seed0); torch.manual_seed(seed0)
device = "cuda" if torch.cuda.is_available() else "cpu"
W, H, FPS = 640, 360, 2.0; FW, FH = 160, 90; SR = 16000
t_script = time.time()
results = {"schema": "engawa-stage9-integrated-v1", "note": "Controlled injected events over real film timelines (instrumented benchmark; not human natural-event GT). Offline batch on Colab L4; realtime handled by async scheduler simulation using saved latencies. Not Android device.", "runs": {}, "errors": {}}
if (OUT / "integrated_s9.json").exists():
    try:
        _old = json.loads((OUT / "integrated_s9.json").read_text(encoding="utf-8")); results["runs"] = _old.get("runs", {}) or {}; results["errors"] = _old.get("errors", {}) or {}; C.log(f"resume runs {sorted(results['runs'])}")
    except Exception as e: C.log("resume err " + repr(e)[:100])

def sjout(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
sjout("integrated_s9.json", results)

# ---------------- Stage-9 visual model ----------------
class S9EventCNN(nn.Module):
    def __init__(self, in_ch=7, base=24):
        super().__init__()
        def blk(i, o, stride=2, k=3):
            return nn.Sequential(nn.Conv2d(i, o, k, stride, k // 2), nn.BatchNorm2d(o), nn.ReLU(inplace=True), nn.Conv2d(o, o, 3, 1, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(blk(in_ch, base, 2), blk(base, base * 2, 2), blk(base * 2, 64, 2), blk(64, 96, 2), blk(96, 96, 1))
        self.head = nn.Sequential(nn.Linear(96 * 6 + 96 + 96, 96), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(96, 1))
    def forward(self, x):
        h = self.f(x); grid = F.adaptive_avg_pool2d(h, (2, 3)).flatten(1); mx = F.adaptive_max_pool2d(h, 1).flatten(1); av = F.adaptive_avg_pool2d(h, 1).flatten(1)
        return self.head(torch.cat([grid, mx, av], 1)).squeeze(-1)

VIS_WEIGHT = os.environ.get("S9_VIS_WEIGHT", "/content/s9_outputs/phase3/s9_vis_cnn_hn.pt")
VIS_MODEL_NAME = os.environ.get("S9_VIS_MODEL_NAME", "s9_cnn_hn")
vr = C.lj(C.OUT / "phase3" / "visual_s9_results.json", {}) or {}
vis_tuned = (((vr.get("models") or {}).get(VIS_MODEL_NAME) or {}).get("val_tuned") or {})
VIS_THR = float(vis_tuned.get("threshold", 0.5)); VIS_POST = vis_tuned.get("post", "raw")
ckv = torch.load(VIS_WEIGHT, map_location="cpu", weights_only=False)
vmodel = S9EventCNN(int(ckv.get("in_ch", 7)), int(ckv.get("base", 24))).to(device); vmodel.load_state_dict(ckv["state_dict"]); vmodel.eval()
C.log(f"visual {VIS_MODEL_NAME} loaded from {VIS_WEIGHT} thr {VIS_THR} post {VIS_POST}")

@torch.no_grad()
def visual_prob(f160_u8, prev160_u8):
    cur = torch.from_numpy(f160_u8).to(device).float()[None].permute(0, 3, 1, 2) / 255.0  # 1,3,90,160
    prev = cur if prev160_u8 is None else torch.from_numpy(prev160_u8).to(device).float()[None].permute(0, 3, 1, 2) / 255.0
    diff = (cur - prev).abs().mean(1, keepdim=True)
    x = torch.cat([cur, prev, diff], 1)
    return float(torch.sigmoid(vmodel(x))[0])

# ---------------- Stage-9 audio student ----------------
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
AUD_CKPT = os.environ.get("S9_AUD_WEIGHT", "/content/s9_outputs/phase4/s9_audio_student_improved.pt")
if not Path(AUD_CKPT).exists(): AUD_CKPT = "/content/s9_inputs/weights_baseline_s8/s8_audio_student_mtl.pt"
cka = torch.load(AUD_CKPT, map_location="cpu", weights_only=False); amodel = ConformerLite(cka["n_classes"]); amodel.load_state_dict(cka["state_dict"]); amodel = amodel.to(device).eval()
ESC_CLASSES = cka["esc_classes"]; mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000).to(device)
a9 = C.lj(C.OUT / "phase4" / "audio_s9.json", {}) or {}
AUDIO_THR = float((((a9.get("student_stage9") or {}).get("esc") or {}).get("mix_global_val_thr")) or 0.475)
C.log(f"audio student {AUD_CKPT} thr {AUDIO_THR} classes {len(ESC_CLASSES)}")
@torch.no_grad()
def audio_win_prob(wav5):
    x = torch.tensor(wav5, dtype=torch.float32, device=device)[None]; m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
    return torch.sigmoid(amodel(m.unsqueeze(1))[0, :, :50]).cpu().numpy()

# ---------------- OCR / ASR / v4 ----------------
import pytesseract
try: from funasr import AutoModel
except Exception:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "funasr", "modelscope", "huggingface_hub"], check=False, timeout=600)
    from funasr import AutoModel
sv_run = None
try:
    sv_src = "iic/SenseVoiceSmall"
    try:
        from huggingface_hub import snapshot_download
        sv_dir = Path("/content/s9_work/sensevoice_hf")
        if not (sv_dir / "model.pt").exists(): snapshot_download("FunAudioLLM/SenseVoiceSmall", local_dir=str(sv_dir))
        sv_src = str(sv_dir)
    except Exception as eh: C.log("SV snapshot failed " + repr(eh)[:120])
    sv = AutoModel(model=sv_src, device="cuda" if torch.cuda.is_available() else "cpu", disable_update=True, disable_pbar=True, disable_log=True)
    try: from funasr.utils.postprocess_utils import rich_transcription_postprocess
    except Exception: rich_transcription_postprocess = None
    def sv_run(w):
        res = sv.generate(input=w, cache={}, language="auto", use_itn=False, batch_size_s=60, merge_vad=False)
        r0 = res[0] if isinstance(res, list) else res; txt = r0.get("text", "") if isinstance(r0, dict) else str(r0)
        return (rich_transcription_postprocess(txt) if rich_transcription_postprocess else re.sub(r"<\|[^|]+\|>", "", txt)).strip()
    C.log("SenseVoice ready")
except Exception as e:
    sv_run = None; C.log("ASR unavailable " + repr(e)[:160])
# v4 predictor (plain python module)
predict_v4 = None
try:
    import importlib.util
    v4p = C.INPUTS / "v4_predict.py"
    spec = importlib.util.spec_from_file_location("s9_v4_predict", str(v4p)); mod = importlib.util.module_from_spec(spec); spec.loader.exec_module(mod); predict_v4 = mod.predict
    C.log("v4 loaded")
except Exception as e: C.log("v4 unavailable " + repr(e)[:120])

# ---------------- injection helpers (same as Stage 8) ----------------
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
    w = w[:n].copy(); rng = random.Random(seed); esc_dir = C.WORK / "audio" / "ESC-50-master"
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

def run_timeline(name, video_path, dur_s, seed):
    rng = random.Random(seed); T = int(dur_s * FPS)
    C.log(f"=== RUN {name} offline dur {dur_s}s frames {T} ===")
    vis_types = ["notification", "subtitle_change", "hud_change"]
    n_vis = max(4, int(dur_s // 75)); vis_step = T / n_vis; vis_gt = []
    for k in range(n_vis):
        f0 = int((k + 0.45 + rng.uniform(-0.12, 0.12)) * vis_step); f0 = max(30, min(T - 20, f0)); typ = vis_types[k % 3]
        vis_gt.append({"frame": f0, "t": round(f0 / FPS, 2), "type": typ, "sub_idx": (k // 3) % 4, "persist": 24 if typ == "subtitle_change" else (5 if typ == "notification" else 6)})
    n_aud = max(4, int(dur_s // 75)); aud_step = dur_s / n_aud; aud_gt = [{"t": round((k + 0.25 + rng.uniform(-0.1, 0.1)) * aud_step, 2), "dur": 2.5} for k in range(n_aud)]
    wav, aud_gt = make_mixed_audio(video_path, dur_s, aud_gt, seed + 3, INTW / f"{name}_mixed.wav")
    events = []; audio_window_preds = []; ocr_texts = []; stage_ms = defaultdict(list); frames_processed = 0
    visual_probs = []; visual_raw = []; last_ocr = ""; asr_segments = 0; last_vis_t = -10; last_audio_evt = {}; memory = []; reactions = []
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video_path), "-t", str(dur_s), "-vf", f"fps={FPS},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3; t_wall0 = time.time()
    def add_event(mod, etype, t, text, conf=0.7, state="observed", extra=None):
        e = {"id": f"{name}_offline_{len(events)}", "t": round(t, 2), "media_ms": int(t * 1000), "available_ms": int(t * 1000) + 5, "modality": mod, "type": etype, "text": text, "state": state, "confidence": round(float(conf), 3), "event_type": etype, "entity_ids": (extra or {}).get("entity_ids", [])}
        if extra: e.update(extra)
        events.append(e); memory.append(e); return e
    vis_gt_by_frame = defaultdict(list)
    for g in vis_gt: vis_gt_by_frame[g["frame"]].append(g)
    prev160 = None; raw_last = [0.0, 0.0]
    for i in range(T):
        t = i / FPS; buf = proc.stdout.read(nb)
        if len(buf) < nb: break
        frame = np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).copy(); frames_processed += 1
        active_inj = [g for g in vis_gt if g["frame"] <= i < g["frame"] + g["persist"]]
        if active_inj:
            g = active_inj[0]; typ = g["type"]; phase = 0 if i < g["frame"] + (3 if typ == "hud_change" else 0) else 1
            frame = inject_visual(frame, typ, phase, sub_idx=g.get("sub_idx", 0))
        f_t0 = time.perf_counter(); f160 = cv2.resize(frame, (FW, FH), interpolation=cv2.INTER_AREA)
        p_raw = visual_prob(f160, prev160); prev160 = f160
        # same causal post-process as phase3 (max2 / ema3 / raw)
        if VIS_POST == "max2": p = max(p_raw, 0.6 * raw_last[0] + 0.4 * p_raw)
        elif VIS_POST == "ema3": p = max(p_raw, 0.5 * p_raw + 0.5 * raw_last[0], 0.34 * p_raw + 0.33 * raw_last[0] + 0.33 * raw_last[1])
        else: p = p_raw
        raw_last = [p_raw, raw_last[0]]
        stage_ms["visual_s9"].append((time.perf_counter() - f_t0) * 1000); visual_probs.append(round(float(p), 5)); visual_raw.append(round(float(p_raw), 5))
        if p >= VIS_THR and (t - last_vis_t) >= 1.5:
            add_event("vision", "visual_important_event", t, f"visual importance {p:.2f}", conf=p); last_vis_t = t
        # OCR every 16 frames (8s)
        if i % 16 == 8:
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
            stage_ms["audio_student_s9"].append((time.perf_counter() - au_t0) * 1000)
            audio_window_preds.append({"t_end": round(t, 2), "t_start": round(t - 5.0, 2), "label": label, "prob": round(score, 4), "top3": [(ESC_CLASSES[int(j)], round(float(pc[int(j)]), 4)) for j in np.argsort(-pc)[:3]]})
            if score >= AUDIO_THR and (t - last_audio_evt.get(label, -99)) >= 5.0:
                last_audio_evt[label] = t; add_event("audio", "audio_event", t, f"{label} ({score:.2f})", conf=score, extra={"entity_ids": [label]})
        # reaction candidates (cooldown 8s) - same rule as Stage 8
        if events and events[-1]["t"] == round(t, 2) and events[-1]["type"] in ("visual_important_event", "audio_event", "ocr_text_change") and float(events[-1]["confidence"]) >= 0.5:
            if not reactions or (t - reactions[-1]["t"]) >= 8.0:
                reactions.append({"t": round(t, 2), "trigger": events[-1]["type"], "text": events[-1]["text"]})
    proc.wait(); wall = time.time() - t_wall0
    def pct(v, q=95): return round(float(np.percentile(v, q)), 2) if v else None
    def mean(v): return round(float(np.mean(v)), 2) if v else None
    vis_dets = [e for e in events if e["type"] == "visual_important_event"]
    gt_windows = [(g["t"], g["t"] + g["persist"] / FPS, g) for g in vis_gt]
    matched_gt = set(); matched_det = set(); vis_lat = []
    for gi, (w0, w1, g) in enumerate(gt_windows):
        in_win = [(di, d["t"]) for di, d in enumerate(vis_dets) if w0 - 1.0 <= d["t"] <= w1 + 1.0]
        if in_win:
            matched_gt.add(gi); vis_lat.append(max(0.0, min(t for _, t in in_win) - g["t"]))
            for di, _ in in_win: matched_det.add(di)
    vis_recall = len(matched_gt) / max(1, len(vis_gt)); vis_prec = len(matched_det) / max(1, len(vis_dets)); vis_fpr = (len(vis_dets) - len(matched_det)) / max(1e-9, frames_processed / FPS / 60.0)
    s_gt = set(); s_det = set()
    for gi, g in enumerate(vis_gt):
        for di, d in enumerate(vis_dets):
            if abs(d["t"] - g["t"]) <= 1.5: s_gt.add(gi); s_det.add(di); break
    vis_recall_strict = len(s_gt) / max(1, len(vis_gt)); vis_prec_strict = len(s_det) / max(1, len(vis_dets))
    recall_by_type = {}
    for gt_type in sorted({g["type"] for g in vis_gt}):
        idxs = [gi for gi, g in enumerate(vis_gt) if g["type"] == gt_type]
        recall_by_type[gt_type] = round(sum(1 for gi in idxs if gi in matched_gt) / max(1, len(idxs)), 4)
    sub_gt = [g for g in vis_gt if g["type"] == "subtitle_change"]; ocr_hit = 0
    for g in sub_gt:
        want = SUB_TEXTS[(g["sub_idx"] * 2 + 1) % len(SUB_TEXTS)].lower()
        cands = [o for o in ocr_texts if -2 <= o["t"] - g["t"] <= 12]
        if any(len(set(want.split()) & set(o["text"].lower().split())) >= 3 for o in cands): ocr_hit += 1
    aud_hit = 0; aud_conf = []; aud_lat = []; win_hit_gt = set(); n_pos_windows = 0
    for g in aud_gt:
        w0, w1 = g["t"], g["t"] + 2.5
        idxs = [k for k, w in enumerate(audio_window_preds) if w["prob"] >= AUDIO_THR and w["t_end"] >= w0 and w["t_start"] <= w1 + 2.5]
        hit = None
        for k in idxs:
            if audio_window_preds[k]["label"] == g["class"]: hit = k; break
        if hit is not None:
            aud_hit += 1; win_hit_gt.add(hit); aud_conf.append(audio_window_preds[hit]["prob"]); aud_lat.append(max(0.0, audio_window_preds[hit]["t_end"] - g["t"]))
    n_pos_windows = sum(1 for w in audio_window_preds if w["prob"] >= AUDIO_THR)
    aud_recall = aud_hit / max(1, len(aud_gt)); aud_prec_win = len(win_hit_gt) / max(1, n_pos_windows); aud_fa = (n_pos_windows - len(win_hit_gt)) / max(1e-9, frames_processed / FPS / 60.0)
    # v4 scripted Q&A (same as Stage 8)
    v4_res = None
    if predict_v4 is not None:
        now_ms = int(frames_processed / FPS * 1000); v4_events = []
        cues = {"vision": "【映像】画面 ", "audio": "【音声】", "ocr": "【映像】画面 OCR ", "asr": "【音声】ASR "}
        for e in memory:
            v4_events.append({"id": e["id"], "available_ms": min(e["available_ms"], now_ms), "media_ms": min(e["media_ms"], now_ms), "modality": "text", "text": cues.get(e["modality"], "") + e["text"], "state": "observed" if e["state"] == "observed" else "inferred", "confidence": e["confidence"], "event_type": e["type"], "entity_ids": e.get("entity_ids", [])})
        qa = []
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
        ans_ok = ans_total = ab_ok = ab_total = 0; v4_rows = []
        for q in qa:
            try: answer, ids = predict_v4({"qid": f"q{len(v4_rows)}", "text": q["q"], "now_ms": now_ms, "cap_ms": now_ms, "events": v4_events})
            except Exception as e: answer, ids = None, []
            if q["answerable"]:
                ans_total += 1; ok = answer is not None and any(str(w).lower() in str(answer).lower() for w in q["want_any"]); ans_ok += int(ok); v4_rows.append({"q": q["q"], "answerable": True, "answered": answer is not None, "answer": str(answer)[:80], "keyword_ok": bool(ok)})
            else:
                ab_total += 1; ok = answer is None; ab_ok += int(ok); v4_rows.append({"q": q["q"], "answerable": False, "answered": answer is not None, "answer": str(answer)[:80], "abstained_ok": bool(ok)})
        v4_res = {"n_answerable": ans_total, "answerable_answered_correct": round(ans_ok / max(1, ans_total), 4), "n_unanswerable": ab_total, "unanswerable_abstained": round(ab_ok / max(1, ab_total), 4), "rows": v4_rows}
    out = {"timeline": name, "mode": "offline", "duration_s": round(frames_processed / FPS, 1), "frames": frames_processed, "wall_s": round(wall, 2), "rtf": round(wall / max(1e-9, frames_processed / FPS), 4), "offline_processing_fps": round(frames_processed / max(1e-9, wall), 2),
           "compute_busy_fraction": round(sum(sum(v) for v in stage_ms.values()) / 1000.0 / max(1e-9, wall), 4),
           "stage_ms_mean_p95": {k: {"mean": mean(v), "p95": pct(v), "n": len(v)} for k, v in stage_ms.items()},
           "rss_peak_mb": round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0, 1), "vram_max_gb": round(torch.cuda.max_memory_allocated() / 1e9, 2) if torch.cuda.is_available() else None,
           "model": {"visual": VIS_MODEL_NAME, "visual_weight": Path(VIS_WEIGHT).name, "visual_threshold": VIS_THR, "visual_post": VIS_POST, "audio_weight": Path(AUD_CKPT).name, "audio_threshold": AUDIO_THR, "asr_available": sv_run is not None, "ocr_available": True},
           "injected_gt": {"visual_events": len(vis_gt), "subtitle_change_events": len(sub_gt), "audio_events": len(aud_gt)},
           "events_total": len(events), "events_by_type": {k: sum(1 for e in events if e["type"] == k) for k in sorted({e["type"] for e in events})}, "asr_segments": asr_segments,
           "visual_eval": {"recall": round(vis_recall, 4), "precision": round(vis_prec, 4), "detected": len(vis_dets), "matched_detections": len(matched_det), "unmatched_detected_per_min": round(vis_fpr, 3), "window_tolerance_s": 1.0, "recall_by_type": recall_by_type, "strict_onset_recall": round(vis_recall_strict, 4), "strict_onset_precision": round(vis_prec_strict, 4), "mean_detection_latency_s": round(float(np.mean(vis_lat)), 2) if vis_lat else None},
           "ocr_eval": {"subtitle_gt": len(sub_gt), "recall_keyword_overlap": round(ocr_hit / max(1, len(sub_gt)), 4), "ocr_text_events": len(ocr_texts)},
           "audio_eval": {"recall": round(aud_recall, 4), "precision_window": round(aud_prec_win, 4), "window_false_alarms_per_min": round(aud_fa, 3), "mean_confidence_on_hits": round(float(np.mean(aud_conf)), 3) if aud_conf else None, "mean_latency_s": round(float(np.mean(aud_lat)), 2) if aud_lat else None, "audio_threshold": AUDIO_THR, "windows_evaluated": len(audio_window_preds)},
           "reactions": {"count": len(reactions), "per_min": round(len(reactions) / max(1e-9, frames_processed / FPS / 60.0), 2), "first5": reactions[:5]},
           "v4_abstention": v4_res}
    (OUT / f"events_{name}_offline.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in events), encoding="utf-8")
    detail = {"timeline": name, "visual_gt": vis_gt, "audio_gt": aud_gt, "visual_frame_probs": visual_probs, "visual_frame_raw": visual_raw, "audio_window_preds": audio_window_preds, "ocr_texts": ocr_texts, "reactions": reactions, "events": events, "stage_samples_ms": {k: [round(float(x), 3) for x in v] for k, v in stage_ms.items()}}
    (OUT / f"detail_{name}_offline.json").write_text(json.dumps(detail, ensure_ascii=False), encoding="utf-8")
    C.log(f"RUN {name} offline DONE wall {out['wall_s']}s fps {out['offline_processing_fps']} vis_rec {out['visual_eval']['recall']} prec {out['visual_eval']['precision']} ocr_rec {out['ocr_eval']['recall_keyword_overlap']} aud_rec {out['audio_eval']['recall']} events {out['events_total']} v4 {json.dumps(v4_res)[:100] if v4_res else None}")
    return out

if __name__ == "__main__":
    durs_env = os.environ.get("S9_INT_DURS", "15,30,60")
    timelines = [("15min_sintel", str(C.MEDIA / "sintel.mp4"), 888.0, 8181, "15"), ("30min_hgf", str(C.MEDIA / "hgf.mp4"), 1800.0, 8282, "30"), ("60min_night", str(C.MEDIA / "night.mp4"), 3600.0, 8383, "60")]
    for name, path, dur, seed, tag in timelines:
        if tag not in durs_env.split(","): continue
        if not Path(path).exists(): results["errors"][name] = "video missing"; C.log(f"skip {name}: video missing"); continue
        key = f"{name}_offline"
        if key in results["runs"]: continue
        try:
            out = run_timeline(name, path, dur, seed); results["runs"][key] = out; sjout("integrated_s9.json", results)
        except Exception as e:
            import traceback; C.log(f"RUN {key} ERR {e!r} {traceback.format_exc()[-600:]}"); results["errors"][key] = repr(e); sjout("integrated_s9.json", results)
        gc.collect(); torch.cuda.empty_cache()
    results["elapsed_s"] = round(time.time() - t_script, 1); sjout("integrated_s9.json", results)
    C.log("INTEGRATED9 PHASE DONE " + str(results["elapsed_s"]))
