"""Shared utilities for Stage-9 L4 scripts (paths, video decode, metrics, I/O)."""
import json, os, random, re, subprocess, time, math
from pathlib import Path
import numpy as np

WORK = Path("/content/s9_work"); MEDIA = WORK / "media"; AUDIO = WORK / "audio"
INPUTS = Path("/content/s9_inputs"); OUT = Path("/content/s9_outputs")
for _d in (WORK, MEDIA, AUDIO, INPUTS, OUT): _d.mkdir(parents=True, exist_ok=True)

def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)

def sj(path, obj):
    p = Path(path); p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")

def lj(path, default=None):
    try: return json.loads(Path(path).read_text(encoding="utf-8"))
    except Exception: return default

def seed_all(seed=909):
    random.seed(seed); np.random.seed(seed)
    try:
        import torch; torch.manual_seed(seed)
        if torch.cuda.is_available(): torch.cuda.manual_seed_all(seed)
    except Exception: pass

W, H, FPS = 160, 90, 2
def find_media(k):
    for ext in (".mp4", ".mov", ".ogv", ".webm", ".mkv"):
        p = MEDIA / f"{k}{ext}"
        if p.exists() and p.stat().st_size > 10000: return p
    return None

def ffprobe_dur(p):
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(p)], capture_output=True, text=True, timeout=60)
        return float(r.stdout.strip())
    except Exception: return 0.0

def frames_ffmpeg(video, fps=FPS, W_=W, H_=H):
    """Decode full video at fps -> uint8 [T,H,W,3]."""
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video), "-vf", f"fps={fps},scale={W_}:{H_}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W_ * H_ * 3; fr = []
    while True:
        buf = p.stdout.read(nb)
        if len(buf) < nb: break
        fr.append(np.frombuffer(buf, dtype=np.uint8).reshape(H_, W_, 3).copy())
    p.wait()
    return np.stack(fr) if fr else np.zeros((0, H_, W_, 3), dtype=np.uint8)

def frames_clip(video, start_s, n_frames=24, fps=FPS, W_=W, H_=H):
    """Extract n_frames starting at start_s via -ss input seek (fast). Pads by repeating last frame if short."""
    dur = n_frames / fps + 0.6
    cmd = ["ffmpeg", "-loglevel", "error", "-ss", f"{max(0.0, float(start_s)):.2f}", "-t", f"{dur:.2f}", "-i", str(video), "-vf", f"fps={fps},scale={W_}:{H_}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W_ * H_ * 3; fr = []
    while True:
        buf = p.stdout.read(nb)
        if len(buf) < nb: break
        fr.append(np.frombuffer(buf, dtype=np.uint8).reshape(H_, W_, 3).copy())
        if len(fr) >= n_frames: break
    try: p.kill()
    except Exception: pass
    while len(fr) < n_frames: fr.append(fr[-1].copy() if fr else np.zeros((H_, W_, 3), np.uint8))
    return np.stack(fr[:n_frames])

def episode_count(mask, min_gap=2):
    idx = np.where(mask)[0]
    if len(idx) == 0: return 0
    ep = 1
    for a, b in zip(idx[:-1], idx[1:]):
        if b - a > min_gap: ep += 1
    return ep

def film_metrics(prob, y, thr, fps=FPS):
    prob = np.asarray(prob); y = np.asarray(y).astype(int)
    pred = (prob >= thr).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    dur_min = len(y) / fps / 60.0; fp_ep = episode_count((pred == 1) & (y == 0))
    return {"precision": round(float(prec), 4), "recall": round(float(rec), 4), "f1": round(float(f1), 4), "selected_fraction": round(float(pred.mean()), 4),
            "fp_frames_per_min": round(fp / max(1e-9, dur_min), 3), "fp_episodes_per_min": round(fp_ep / max(1e-9, dur_min), 3), "tp": tp, "fp": fp, "fn": fn, "n_episodes": fp_ep, "duration_min": round(dur_min, 2)}

def clip_metrics(probs_by_event, thr, important, benign, onset=10, window=3):
    """probs_by_event: {event: [prob array len 24, ...]}."""
    out = {"important": {}, "benign": {}}; tp = 0; n_imp = 0; r3_hits = 0
    for ev in important:
        arr = probs_by_event.get(ev, []); det = 0; r3 = 0
        for pr in arr:
            pr = np.asarray(pr); win = pr[onset:onset + window]
            if len(win) and win.max() >= thr: det += 1
            top3 = np.argsort(-pr)[:3]
            if any(onset <= int(i) <= onset + window - 1 for i in top3): r3 += 1
        n = len(arr); tp += det; n_imp += n; r3_hits += r3
        out["important"][ev] = {"n": n, "detected": det, "recall": round(det / max(1, n), 4), "recall_at3": round(r3 / max(1, n), 4)}
    fp = 0; n_ben = 0
    for ev in benign:
        arr = probs_by_event.get(ev, []); trig = 0; flagged = 0; frames = 0
        for pr in arr:
            pr = np.asarray(pr); w = pr[onset:onset + 7]; hits = w >= thr
            trig += int(hits.any()); flagged += int(hits.sum()); frames += len(hits)
        n = len(arr); fp += trig; n_ben += n
        out["benign"][ev] = {"n": n, "triggered_clips": trig, "trigger_rate": round(trig / max(1, n), 4), "flagged_window_fraction": round(flagged / max(1, frames), 4)}
    imp_rec = round(float(np.mean([v["recall"] for v in out["important"].values()])), 4) if out["important"] else 0.0
    imp_r3 = round(float(np.mean([v["recall_at3"] for v in out["important"].values()])), 4) if out["important"] else 0.0
    ben_rate = round(float(np.mean([v["trigger_rate"] for v in out["benign"].values()])), 4) if out["benign"] else 0.0
    prec = tp / max(1, tp + fp)
    out["summary"] = {"important_macro_recall": imp_rec, "important_macro_recall_at3": imp_r3, "important_events": n_imp, "important_detected": tp,
                      "benign_triggered_clips": fp, "benign_clips": n_ben, "benign_macro_trigger_rate": ben_rate,
                      "event_precision": round(float(prec), 4), "event_f1": round(float(2 * prec * imp_rec / max(1e-9, prec + imp_rec)), 4)}
    return out

def auroc(y, s):
    y = np.asarray(y).astype(int); s = np.asarray(s, dtype=np.float64)
    if len(np.unique(y)) < 2: return None
    order = np.argsort(s); ranks = np.empty(len(s), np.float64); i = 0
    while i < len(s):
        j = i
        while j + 1 < len(s) and s[order[j + 1]] == s[order[i]]: j += 1
        ranks[order[i:j + 1]] = (i + j) / 2.0 + 1.0; i = j + 1
    n1 = int(y.sum()); n0 = len(y) - n1
    return float((ranks[y == 1].sum() - n1 * (n1 + 1) / 2.0) / (n1 * n0))

def ap_score(y, s):
    y = np.asarray(y).astype(int); s = np.asarray(s, dtype=np.float64)
    if y.sum() == 0: return None
    order = np.argsort(-s); y = y[order]; tp = np.cumsum(y); prec = tp / np.arange(1, len(y) + 1)
    return float((prec * y).sum() / y.sum())

def wilson_ci(k, n, z=1.96):
    if n <= 0: return [None, None]
    p = k / n; den = 1 + z * z / n; c = (p + z * z / (2 * n)) / den
    h = z * math.sqrt(p * (1 - p) / n + z * z / (4 * n * n)) / den
    return [round(max(0.0, c - h), 4), round(min(1.0, c + h), 4)]

def param_count(m):
    return int(sum(p.numel() for p in m.parameters()))
