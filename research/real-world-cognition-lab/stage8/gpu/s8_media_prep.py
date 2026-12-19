"""Stage-8 media preparation for Phase 6/7 (T4/CPU):
  A) QA-520 LongVideoBench videos: 64 uniform frames (max side 448 jpg) + subtitle text (public subtitles tar).
  B) VMME fusion subset videos: 64 frames + SRT transcript + real ASR (SenseVoice on 30s chunks) + real OCR (Tesseract 16 frames)
     + audio event tags with confidences from Stage8 audio student (raw top-3 per 30s block; gated tags).
Outputs -> /content/s8_outputs/longvideo_prep/media_meta.json (+ per-video json under /content/s8_work/media_meta/). Frames stay ephemeral.
"""
import concurrent.futures as cf, gc, json, math, os, re, subprocess, sys, time
from pathlib import Path
import numpy as np, requests, torch
from PIL import Image
OUT = Path("/content/s8_outputs/longvideo_prep"); OUT.mkdir(parents=True, exist_ok=True)
PREPDIR = Path("/content/s8_outputs/data_prep"); LVBP = Path("/content/s8_outputs/longvideo_prep")
WORK = Path("/content/s8_work"); LVB_FRAMES = WORK / "lvb_frames"; VMME_FRAMES = WORK / "vmme_frames"; META = WORK / "media_meta"; META.mkdir(parents=True, exist_ok=True)
LVB_DIR = WORK / "lvb_videos"; VMME_DIR = WORK / "vmme"; LVB_SUBS = WORK / "lvb_subs" / "subtitles"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
N_FRAMES = 64; MAX_SIDE = 448; SR = 16000
t_all = time.time()

def ensure_decord():
    try:
        import decord; return decord
    except Exception:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "decord"], check=False, timeout=300)
        try:
            import decord; return decord
        except Exception as e:
            log("decord unavailable: " + repr(e)[:120]); return None
DECORD = ensure_decord()

def sample_frames_decord(video_path, out_dir):
    import decord, cv2
    out_dir.mkdir(parents=True, exist_ok=True)
    if (out_dir / "63.jpg").exists(): return None
    try:
        reader = decord.VideoReader(str(video_path), ctx=decord.cpu(0)); fps = float(reader.get_avg_fps()); n = len(reader); dur = n / fps if fps > 0 else 0
        idxs = np.linspace(0, max(0, n - 1), N_FRAMES); idxs = np.clip(np.round(idxs).astype(int), 0, n - 1)
        batch = reader.get_batch(idxs.tolist()).asnumpy(); times = [round(float(i) / fps, 3) for i in idxs]
        for i, arr in enumerate(batch):
            img = Image.fromarray(arr); w, h = img.size
            if max(w, h) > MAX_SIDE:
                if w >= h: img = img.resize((MAX_SIDE, max(1, int(round(h * MAX_SIDE / w)))), Image.BILINEAR)
                else: img = img.resize((max(1, int(round(w * MAX_SIDE / h))), MAX_SIDE), Image.BILINEAR)
            img.save(out_dir / f"{i:02d}.jpg", quality=88)
        return {"fps": round(fps, 3), "n_total_frames": int(n), "duration_s": round(dur, 2), "frame_times": times}
    except Exception as e:
        log(f"decord failed {video_path.name}: {repr(e)[:120]}; fallback ffmpeg input-seek per frame")
        # probe duration via ffprobe
        try:
            rr = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(video_path)], capture_output=True, text=True, timeout=60); dur = float(rr.stdout.strip())
        except Exception: dur = 0.0
        if dur <= 0: return None
        times = [round(i * dur / (N_FRAMES - 1), 3) for i in range(N_FRAMES)]
        def grab(i):
            t = max(0.0, min(dur - 0.05, times[i])); tmp = out_dir / f"t_{i:02d}.png"
            subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-ss", f"{t:.3f}", "-i", str(video_path), "-frames:v", "1", "-vf", f"scale='if(gt(iw,ih),{MAX_SIDE},-2)':'if(gt(iw,ih),-2,{MAX_SIDE})'", str(tmp)], check=False, timeout=120)
            if tmp.exists():
                img = Image.open(tmp).convert("RGB"); img.save(out_dir / f"{i:02d}.jpg", quality=88); tmp.unlink(missing_ok=True)
        with cf.ThreadPoolExecutor(max_workers=4) as ex: list(ex.map(grab, range(N_FRAMES)))
        # if some frames missing, fill duplicates
        last = None
        for i in range(N_FRAMES):
            p = out_dir / f"{i:02d}.jpg"
            if p.exists(): last = p
            elif last is not None: Image.open(last).save(p, quality=88)
        return {"fps": None, "n_total_frames": None, "duration_s": round(dur, 2), "frame_times": times}

def fmt_ts(t): return f"{int(t // 60):02d}:{int(t % 60):02d}"
def _parse_hms(s):
    s = str(s).strip().replace(",", "."); parts = s.split(":")
    try:
        if len(parts) == 3: return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
        if len(parts) == 2: return int(parts[0]) * 60 + float(parts[1])
        return float(parts[0])
    except Exception: return None
def fmt_lvb_subs(path, clip_end, max_chars=15000):
    # LongVideoBench subtitles tar JSON schema: [{"start": "HH:MM:SS", "end": ..., "line": "..."}] (also accepts legacy {"timestamp":[s,e],"text":...})
    if not path or not Path(path).exists(): return "", 0
    arr = json.loads(Path(path).read_text(encoding="utf-8")); lines = []
    for e in arr:
        if not isinstance(e, dict): continue
        if "timestamp" in e:
            ts = e.get("timestamp") or [0, 0]; st, en = float(ts[0]), float(ts[1]); txt = (e.get("text") or "").strip()
        else:
            st = _parse_hms(e.get("start")); en = _parse_hms(e.get("end", e.get("start"))); txt = (e.get("line") or e.get("text") or "").strip()
            if st is None or en is None: continue
            if en < st: en = st
        if not txt or en < 0 or st > clip_end: continue
        lines.append(f"[{fmt_ts(max(0.0, min(st, clip_end)))}] {txt}")
    text = "\n".join(lines)
    if len(text) > max_chars: text = text[:max_chars].rsplit("\n", 1)[0] + "\n...[transcript truncated]"
    return text, len(lines)

def parse_srt(text):
    lines = text.replace("\r\n", "\n").replace("\r", "\n").replace("\ufeff", "").split("\n"); out = []; i = 0
    def phms(s):
        s = s.strip().split(" ")[0].replace(",", "."); parts = s.split(":"); 
        try: return int(parts[0]) * 3600 + int(parts[1]) * 60 + float(parts[2])
        except Exception: return 0.0
    while i < len(lines):
        ln = lines[i].strip()
        if "-->" in ln:
            a, b = ln.split("-->"); st = phms(a); en = phms(b); txt = []; j = i + 1
            while j < len(lines) and lines[j].strip() != "":
                if "-->" not in lines[j] and not lines[j].strip().isdigit(): txt.append(lines[j].strip())
                j += 1
            s = " ".join(txt).strip()
            if s: out.append({"start_s": round(st, 3), "end_s": round(en, 3), "text": s})
            i = j
        else: i += 1
    return out
def fmt_srt(text, clip_end, max_chars=15000):
    subs = parse_srt(text); lines = []
    for e in subs:
        if e["end_s"] < 0 or e["start_s"] > clip_end: continue
        lines.append(f"[{fmt_ts(max(0.0, min(e['start_s'], clip_end)))}] {e['text']}")
    t = "\n".join(lines)
    if len(t) > max_chars: t = t[:max_chars].rsplit("\n", 1)[0] + "\n...[transcript truncated]"
    return t, len(subs)

# ============ A) LVB frames ============
qad = json.loads((PREPDIR / "qa520_questions.json").read_text(encoding="utf-8")); vmeta = json.loads((LVBP / "qa520_video_meta.json").read_text(encoding="utf-8"))["videos"]
sub_by_vid = {v["video_id"]: v for v in qad["videos"]}
def job_lvb(vid):
    mp = META / f"lvb_{vid}.json"
    if mp.exists():
        try:
            m = json.loads(mp.read_text(encoding="utf-8"))
            if (LVB_FRAMES / vid / "63.jpg").exists(): return m
        except Exception: pass
    rec = vmeta.get(vid, {}); p = Path(rec.get("path", str(LVB_DIR / f"{vid}.mp4")))
    if not p.exists(): return {"key": vid, "dataset": "lvb", "error": "video_missing"}
    finfo = sample_frames_decord(p, LVB_FRAMES / vid)
    if finfo is None:
        # reuse existing: construct times from duration
        dur = rec.get("duration_s") or 0; times = [round(i * dur / (N_FRAMES - 1), 3) for i in range(N_FRAMES)]; finfo = {"frame_times": times, "duration_s": dur}
    dur = finfo.get("duration_s") or rec.get("duration_s") or 0
    sp = LVB_SUBS / f"{vid}_en.json"
    stext, nsub = fmt_lvb_subs(str(sp) if sp.exists() else None, dur)
    m = {"key": vid, "dataset": "lvb", "duration_s": round(float(dur), 2), "clip_end_s": round(float(dur), 2), "frame_times": finfo["frame_times"], "n_frames": N_FRAMES,
         "n_subtitle_segments": nsub, "subtitle_chars": len(stext), "subtitle_text": stext, "has_audio": bool(rec.get("has_audio")), "topic_category": sub_by_vid.get(vid, {}).get("topic_category")}
    mp.write_text(json.dumps(m, ensure_ascii=False), encoding="utf-8"); return m
todo = [v["video_id"] for v in vmeta.values() if v.get("ok")]
t0 = time.time(); lvb_meta = {}
with cf.ThreadPoolExecutor(max_workers=4) as ex:
    futs = {ex.submit(job_lvb, vid): vid for vid in todo}
    for k, fu in enumerate(cf.as_completed(futs), 1):
        try: m = fu.result()
        except Exception as e: m = {"key": futs[fu], "error": repr(e)[:120]}
        lvb_meta[futs[fu]] = m
        if k % 20 == 0 or k == len(todo): log(f"LVB media {k}/{len(todo)} elapsed {time.time()-t0:.0f}s")
log(f"LVB media prep done {len([m for m in lvb_meta.values() if 'error' not in m])} ok / {len(todo)}, with subs {sum(1 for m in lvb_meta.values() if m.get('n_subtitle_segments', 0) > 0)}")

# ============ B) VMME fusion subset: frames, SRT, audio, ASR, OCR, audio tags ============
vm = json.loads((LVBP / "vmme_fusion_questions.json").read_text(encoding="utf-8")) if (LVBP / "vmme_fusion_questions.json").exists() else {"videos": [], "questions": []}
log(f"VMME fusion subset videos {len(vm['videos'])} questions {len(vm['questions'])}")

# audio student for audio event tags (if available)
tagger = None
try:
    ckpt = Path("/content/s8_outputs/audio/s8_audio_student_mtl.pt")
    if ckpt.exists():
        import torch.nn as nn, torch.nn.functional as F, torchaudio, soundfile as sf
        from scipy.signal import resample_poly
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
        device = "cuda" if torch.cuda.is_available() else "cpu"
        ck = torch.load(ckpt, map_location="cpu", weights_only=False); am = ConformerLite(ck["n_classes"]); am.load_state_dict(ck["state_dict"]); am = am.to(device).eval()
        mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000).to(device)
        fsd_names = ck.get("fsd_classes", []); esc_names = ck.get("esc_classes", [])
        @torch.no_grad()
        def tag_windows(wavs):
            outs = []
            for i in range(0, len(wavs), 32):
                x = torch.tensor(np.stack(wavs[i:i + 32]), dtype=torch.float32).to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
                lg = am(m.unsqueeze(1))[..., 50:]; outs.append(torch.sigmoid(lg).cpu().numpy())
            return np.concatenate(outs, 0)
        tagger = {"tag_windows": tag_windows, "fsd_names": fsd_names, "esc_names": esc_names}; log("audio tagger loaded for VMME")
except Exception as e:
    log("tagger load failed " + repr(e)[:160])

def extract_audio(video_path, wav16_path):
    if not wav16_path.exists():
        r = subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(video_path), "-vn", "-ac", "1", "-ar", str(SR), str(wav16_path)], capture_output=True, text=True, timeout=600)
        if r.returncode != 0: return False
    return wav16_path.exists() and wav16_path.stat().st_size > 1000

# ASR via SenseVoice (install once)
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
        txt = rich_transcription_postprocess(txt) if rich_transcription_postprocess else re.sub(r"<\|[^|]+\|>", "", txt)
        return txt.strip()
    log(f"SenseVoice loaded for VMME ASR {time.time()-t0:.0f}s")
except Exception as e:
    sv_run = None; log("ASR load failed " + repr(e)[:160])

# OCR via tesseract
pytesseract = None
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "pytesseract"], check=False, timeout=180)
    import pytesseract
    have = subprocess.run(["which", "tesseract"], capture_output=True, text=True).stdout.strip()
    if not have:
        subprocess.run("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr", shell=True, check=False, timeout=600)
    pytesseract = pytesseract
except Exception as e:
    log("tesseract setup failed " + repr(e)[:120])

def ocr_video(video_path, times):
    import cv2
    if pytesseract is None: return [], "pytesseract unavailable"
    cap = cv2.VideoCapture(str(video_path)); lines = []; sample_idx = np.linspace(0, len(times) - 1, 16).astype(int)
    for i in sample_idx:
        t = float(times[i]); cap.set(cv2.CAP_PROP_POS_MSEC, t * 1000.0); ok, fr = cap.read()
        if not ok: continue
        h, w = fr.shape[:2]; scale = 960.0 / max(1, w)
        if scale > 1: fr = cv2.resize(fr, (int(w * scale), int(h * scale)))
        try:
            txt = pytesseract.image_to_string(Image.fromarray(cv2.cvtColor(fr, cv2.COLOR_BGR2RGB)), lang="eng", config="--psm 6")
        except Exception: txt = ""
        txt = " ".join(l.strip() for l in txt.splitlines() if len(l.strip()) >= 3)
        if len(txt) >= 4: lines.append(f"[{fmt_ts(t)}] {txt[:200]}")
    cap.release(); return lines, None

import soundfile as sf
from scipy.signal import resample_poly
vmeta_out = {}
for vi, v in enumerate(vm.get("videos", [])):
    vid = v["videoID"]; mp = META / f"vmme_{vid}.json"
    if mp.exists():
        try:
            m = json.loads(mp.read_text(encoding="utf-8"))
            if "error" not in m and m.get("asr_done") is not None: vmeta_out[vid] = m; continue
        except Exception: pass
    p = Path(v["path"]); t0 = time.time()
    if not p.exists(): vmeta_out[vid] = {"key": vid, "dataset": "vmme", "error": "missing"}; continue
    finfo = sample_frames_decord(p, VMME_FRAMES / vid)
    if finfo is None: dur = v.get("duration_s") or 0; finfo = {"frame_times": [round(i * dur / (N_FRAMES - 1), 3) for i in range(N_FRAMES)], "duration_s": dur}
    dur = finfo.get("duration_s") or v.get("duration_s") or 0
    srt_text = Path(v["subtitle_path"]).read_text(encoding="utf-8", errors="ignore") if Path(v.get("subtitle_path", "")).exists() else ""
    sub_txt, nsub = fmt_srt(srt_text, dur)
    wav_p = VMME_DIR / f"{vid}.wav"; has_audio = extract_audio(p, wav_p)
    m = {"key": vid, "dataset": "vmme", "duration_s": round(float(dur), 2), "clip_end_s": round(float(dur), 2), "frame_times": finfo["frame_times"], "n_frames": N_FRAMES, "has_audio": bool(has_audio),
         "subtitle_text_ideal": sub_txt, "n_subtitle_segments": nsub, "domain": v.get("domain"), "task_types": sorted({q["task_type"] for q in vm["questions"] if q["video_id"] == vid})}
    # audio tags + ASR
    if has_audio:
        wav, sr = sf.read(str(wav_p), dtype="float32"); wav = wav.reshape(-1)
        # ASR in 30s chunks
        if sv_run is not None:
            try:
                lines = []; step = 30 * SR
                for a in range(0, len(wav), step):
                    seg = wav[a:a + step]
                    if len(seg) < SR // 2: continue
                    txt = sv_run(seg)
                    if txt.strip(): lines.append(f"[{fmt_ts(a / SR)}] {txt.strip()}")
                m["asr_text"] = "\n".join(lines)[:15000]; m["asr_done"] = True
            except Exception as e: m["asr_text"] = ""; m["asr_done"] = True; m["asr_error"] = repr(e)[:120]
        else: m["asr_done"] = False
        # audio tags
        if tagger is not None:
            try:
                win = 5 * SR; hop = 5 * SR; wins = []; wt = []
                for a in range(0, max(1, len(wav) - win + 1), hop):
                    seg = wav[a:a + win]
                    if len(seg) < win: seg = np.pad(seg, (0, win - len(seg)))
                    wins.append(seg.astype(np.float32)); wt.append(a / SR)
                probs = tagger["tag_windows"](wins) if wins else np.zeros((0, len(tagger["fsd_names"])), np.float32)
                blocks = {}
                for t, pv in zip(wt, probs):
                    b = int(t // 30) * 30; top = np.argsort(-pv)[:5]
                    blocks.setdefault(b, []).append([(tagger["fsd_names"][int(j)], round(float(pv[int(j)]), 3)) for j in top])
                raw_lines = []; gated_lines = []; gating_thr = 0.5
                for b in sorted(blocks):
                    agg = {}
                    for top in blocks[b]:
                        for name, pr in top:
                            if name not in agg: agg[name] = {"max": 0.0, "sum": 0.0, "n": 0}
                            agg[name]["max"] = max(agg[name]["max"], pr); agg[name]["sum"] += pr; agg[name]["n"] += 1
                    items = sorted(agg.items(), key=lambda kv: -kv[1]["max"])[:3]
                    raw_lines.append(f"[{fmt_ts(b)}] " + ", ".join(f"{k}({v['max']:.2f})" for k, v in items))
                    gi = [(k, v) for k, v in agg.items() if v["max"] >= gating_thr]
                    gi = sorted(gi, key=lambda kv: -kv[1]["max"])[:3]
                    if gi: gated_lines.append(f"[{fmt_ts(b)}] " + ", ".join(f"{k}({v['max']:.2f})" for k, v in gi))
                m["audio_event_text_raw"] = "\n".join(raw_lines); m["audio_event_text_gated"] = "\n".join(gated_lines) or "(no high-confidence audio events)"; m["gating_threshold"] = gating_thr
                m["audio_tag_windows"] = [{"t": round(t, 1), "tags": [(tagger["fsd_names"][int(j)], round(float(pv[int(j)]), 3)) for j in np.argsort(-pv)[:5]]} for t, pv in zip(wt, probs)]
            except Exception as e: m["audio_event_text_raw"] = ""; m["audio_event_text_gated"] = ""; m["audio_tag_error"] = repr(e)[:120]
        else: m["audio_event_text_raw"] = ""; m["audio_event_text_gated"] = ""
    else:
        m["asr_done"] = False; m["asr_text"] = ""; m["audio_event_text_raw"] = ""; m["audio_event_text_gated"] = ""
    # OCR
    try:
        ocr_lines, ocr_err = ocr_video(p, finfo["frame_times"])
        m["ocr_text"] = "\n".join(ocr_lines)[:8000]; m["ocr_lines"] = len(ocr_lines); m["ocr_error"] = ocr_err
    except Exception as e: m["ocr_text"] = ""; m["ocr_error"] = repr(e)[:120]
    mp.write_text(json.dumps(m, ensure_ascii=False), encoding="utf-8"); vmeta_out[vid] = m
    log(f"VMME media {vi+1}/{len(vm['videos'])} {vid} dur {dur:.0f}s audio {has_audio} subs {nsub} asr_chars {len(m.get('asr_text',''))} ocr_lines {m.get('ocr_lines')} tags {len(m.get('audio_event_text_raw',''))} elapsed {time.time()-t0:.0f}s")

med = {"schema": "engawa-stage8-media-meta-v1", "lvb": lvb_meta, "vmme": vmeta_out, "elapsed_s": round(time.time() - t_all, 1)}
sj("media_meta.json", med)
log("MEDIA PREP DONE " + str(med["elapsed_s"]))
print("FINAL_MEDIAPREP=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))})[:800])
