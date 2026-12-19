"""Stage-8 Phase 2/3: visual attention & important-event detection (T4).
  - Regenerates Stage7-compatible controlled-event protocol (OLD train bbb/tos + ed calibration; NEW 5 films held out) with same generators.
  - Adds Stage8-extended events (small notifications, icon badge, score popup, subtitle change, HUD bar/number), benign hard negatives (flash/fade/blur/wipe/cut/natural), and 3 cross-domain eval works (Sita 2D animation, Night/HGF live-action).
  - Models: S7-HGB7 (committed JSON, evaluated on regenerated benchmark), S8-HGB (handcrafted ~180 features), S8-CNN (diff-map CNN, per-frame),
            S8-MLP / TCN / GRU / small Transformer (causal sequence models, distilled from S8-HGB+S8-CNN teacher).
  - Outputs: /content/s8_outputs/visual/{visual_results.json, visual_tradeoff.csv, visual_clips.json, ...}
Raw media only in /content/s8_work (ephemeral)."""
import csv, gc, json, math, os, random, re, subprocess, sys, time, pickle
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw
import cv2
cv2.setNumThreads(2)

OUT = Path("/content/s8_outputs/visual"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work"); MEDIA = WORK / "media"
PREV = Path("/content/s8_prev")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
W, H, FPS = 160, 90, 2

TRAIN_FILMS = ["bbb", "tos"]; CALIB_FILMS = ["ed"]
NEW_FILMS = ["sintel", "spring", "cosmos", "spritefright", "agent327"]
EXTRA_FILMS = ["sita", "night", "hgf"]

def find_media(k):
    for ext in (".mp4", ".ogv", ".webm", ".mov"):
        p = MEDIA / f"{k}{ext}"
        if p.exists() and p.stat().st_size > 100000: return p
    return None

def frames_ffmpeg(video):
    cmd = ["ffmpeg", "-loglevel", "error", "-i", str(video), "-vf", f"fps={FPS},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3; fr = []
    while True:
        buf = p.stdout.read(nb)
        if len(buf) < nb: break
        fr.append(np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).copy())
    p.wait(); return np.stack(fr) if fr else np.zeros((0, H, W, 3), dtype=np.uint8)

def ffmpeg_ref_times(video, thr=0.25):
    p = subprocess.run(["ffmpeg", "-hide_banner", "-i", str(video), "-filter:v", f"fps={FPS},select='gt(scene,{thr})',showinfo", "-an", "-f", "null", "-"], capture_output=True, text=True, errors="ignore")
    return sorted(set(round(float(x), 2) for x in re.findall(r"pts_time:([0-9]+\.?[0-9]*)", p.stderr)))

# ---------- MobileNet frame embeddings (same backbone as Stage7) ----------
from torchvision import models
bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
@torch.no_grad()
def frame_embeddings(frames):
    outs = []
    for i in range(0, len(frames), 256):
        x = torch.tensor(frames[i:i + 256], dtype=torch.float32, device=device).permute(0, 3, 1, 2) / 255.0
        x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False)
        x = (x - torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]) / torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
        f = F.normalize(bb(x).float(), dim=-1); outs.append(f.cpu().numpy())
    return np.concatenate(outs, 0)

from skimage.metrics import structural_similarity as _ssim
def ssim_fn(a, b): return float(_ssim(a.mean(2), b.mean(2), data_range=1.0))
def region_mat(diff, gy, gx):
    Hh, Ww = diff.shape; return max(float(np.mean(diff[iy * Hh // gy:(iy + 1) * Hh // gy, ix * Ww // gx:(ix + 1) * Ww // gx])) for iy in range(gy) for ix in range(gx))

SIG7 = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA7 = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
S6_NAMES = [f"{n}::{c}" for n in SIG7 for c in ["v", "max1", "max2", "diff"]]
S7_NAMES = S6_NAMES + [f"{n}::{c}" for n in EXTRA7 for c in ["v", "max1", "diff"]]

SIG8_EXTRA = ["changed_frac_04", "changed_frac_15", "corner_tr_change", "corner_tl_change", "corner_br_change", "corner_bl_change", "corner_tr_edge", "corner_tl_edge", "hf_top_change", "hf_bottom_change", "hf_corner_change", "hf_global_change",
              "bbox_area_10", "bbox_w_10", "bbox_h_10", "bbox_fill_10", "bbox_cx_10", "bbox_cy_10", "bbox_area_20", "bbox_fill_20", "pan_comp_mae_v", "flow_hf_p95", "diff_p90", "diff_p99", "brightness_delta", "saturation_delta", "changed_pixel_bright", "changed_pixel_colorful"]
SIG8 = SIG7 + EXTRA7 + SIG8_EXTRA
S8_NAMES = [f"{n}::{c}" for n in SIG8 for c in ["v", "max1", "max2", "diff"]]
D8 = len(S8_NAMES)   # (14+8+28)*4 = 200

# CNN input helpers
CNN_H, CNN_W = 54, 96
def cnn_input_pair(prev_u8, cur_u8):
    """prev_u8/cur_u8 [90,160,3] uint8 -> [4,54,96] uint8 (cur_gray, prev_gray, diff_sqrt, edge_diff)"""
    pg = cv2.cvtColor(prev_u8, cv2.COLOR_RGB2GRAY); cg = cv2.cvtColor(cur_u8, cv2.COLOR_RGB2GRAY)
    diff = np.abs(cur_u8.astype(np.int16) - prev_u8.astype(np.int16)).max(2).astype(np.float32) / 255.0
    c0 = cv2.resize(cg, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    c1 = cv2.resize(pg, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    c2 = cv2.resize(np.sqrt(np.clip(diff, 0, 1)), (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    e1 = cv2.Canny(cg, 80, 160); e2 = cv2.Canny(pg, 80, 160)
    ed = np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))
    c3 = cv2.resize(ed, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    return np.stack([c0, c1, (c2 * 255).astype(np.uint8), (c3 * 255).astype(np.uint8)], 0)

def extract_all(frames_u8, embs=None):
    """frames_u8 [T,90,160,3] uint8 -> (X7 [T,80], X8 [T,200], cnn_in [T,4,54,96] uint8)"""
    T = len(frames_u8)
    if T == 0: return np.zeros((0, 80), np.float32), np.zeros((0, D8), np.float32), np.zeros((0, 4, CNN_H, CNN_W), np.uint8)
    if embs is None: embs = frame_embeddings(frames_u8)
    feats = {n: np.zeros(T, dtype=np.float32) for n in SIG8}
    cnn_in = np.zeros((T, 4, CNN_H, CNN_W), dtype=np.uint8)
    prev = None; prev_gray = None; prev_dh = None
    for t in range(T):
        cur = frames_u8[t].astype(np.float32) / 255.0
        gray = cv2.cvtColor(frames_u8[t], cv2.COLOR_RGB2GRAY)
        if prev is not None:
            diff = np.mean(np.abs(cur - prev), axis=2)
            feats["global_mae"][t] = float(np.mean(diff)); feats["region8_max"][t] = region_mat(diff, 8, 8); feats["region4_max"][t] = region_mat(diff, 4, 4); feats["region16_max"][t] = region_mat(diff, 16, 16)
            best_h = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = prev[:, :sh]; b = cur[:, -sh:]
                if a.shape != b.shape or a.size == 0: continue
                best_h = min(best_h, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae"][t] = best_h
            best_v = 1e9
            for sh in range(-4, 5):
                if sh >= 0: a = prev[sh:, :]; b = cur[:cur.shape[0] - sh, :] if sh else cur
                else: a = prev[:sh, :]; b = cur[-sh:, :]
                if a.shape != b.shape or a.size == 0: continue
                best_v = min(best_v, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae_v"][t] = best_v
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for bit in bits: v = (v << 1) | int(bit)
            if prev_dh is not None: feats["dhash"][t] = bin(v ^ prev_dh).count("1")
            prev_dh = v
            feats["ssim"][t] = 1.0 - ssim_fn(prev, cur)
            pg = cv2.resize(prev_gray, (80, 45)); cg = cv2.resize(gray, (80, 45))
            flow = cv2.calcOpticalFlowFarneback(pg, cg, None, 0.5, 3, 15, 3, 5, 1.2, 0)
            mag = np.sqrt(flow[..., 0] ** 2 + flow[..., 1] ** 2)
            feats["flow_mag_mean"][t] = float(mag.mean()); feats["flow_mag_p95"][t] = float(np.percentile(mag, 95)); feats["flow_hf_p95"][t] = float(np.percentile(mag, 99))
            feats["flow_dx_mean"][t] = float(np.abs(flow[..., 0]).mean()); feats["flow_dy_mean"][t] = float(np.abs(flow[..., 1]).mean())
            feats["flow_coherence"][t] = float(np.sqrt(flow[..., 0].mean() ** 2 + flow[..., 1].mean() ** 2) / (mag.mean() + 1e-6))
            h1 = cv2.calcHist([cv2.cvtColor((np.clip(prev, 0, 1) * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256]); h2 = cv2.calcHist([cv2.cvtColor(frames_u8[t], cv2.COLOR_RGB2HSV)], [0, 1], None, [8, 8], [0, 180, 0, 256])
            h1 = h1 / (h1.sum() + 1e-9); h2 = h2 / (h2.sum() + 1e-9); feats["hist_l1"][t] = float(np.abs(h1 - h2).sum() / 2)
            e1 = cv2.Canny((np.clip(prev, 0, 1) * 255).astype(np.uint8), 80, 160); e2 = cv2.Canny(frames_u8[t], 80, 160)
            e1b = (e1 > 0).astype(np.float32); e2b = (e2 > 0).astype(np.float32); ed = np.abs(e1b - e2b)
            feats["edge_change"][t] = float(np.mean(ed))
            feats["emb_cos_dist"][t] = float(1.0 - np.dot(embs[t], embs[t - 1]))
            feats["changed_frac"][t] = float(np.mean(diff > 0.08)); feats["top_change"][t] = float(np.mean(diff[:22])); feats["bottom_change"][t] = float(np.mean(diff[68:]))
            feats["corner_change"][t] = float(np.mean(diff[:30, 90:]))
            feats["top_edge_change"][t] = float(np.mean(ed[:22])); feats["bottom_edge_change"][t] = float(np.mean(ed[68:]))
            feats["pan_residual_ratio"][t] = float(best_h / (feats["global_mae"][t] + 1e-6))
            # ---- S8 extras ----
            feats["changed_frac_04"][t] = float(np.mean(diff > 0.04)); feats["changed_frac_15"][t] = float(np.mean(diff > 0.15))
            feats["corner_tr_change"][t] = float(np.mean(diff[:26, 110:])); feats["corner_tl_change"][t] = float(np.mean(diff[:26, :50]))
            feats["corner_br_change"][t] = float(np.mean(diff[64:, 110:])); feats["corner_bl_change"][t] = float(np.mean(diff[64:, :50]))
            feats["corner_tr_edge"][t] = float(np.mean(ed[:26, 110:])); feats["corner_tl_edge"][t] = float(np.mean(ed[:26, :50]))
            lap1 = np.abs(cv2.Laplacian((np.clip(prev, 0, 1) * 255).astype(np.uint8), cv2.CV_32F)); lap2 = np.abs(cv2.Laplacian(frames_u8[t], cv2.CV_32F))
            hf = np.abs(lap2 - lap1) / 255.0
            feats["hf_top_change"][t] = float(np.mean(hf[:30])); feats["hf_bottom_change"][t] = float(np.mean(hf[60:])); feats["hf_corner_change"][t] = float(np.mean(hf[:30, 100:])); feats["hf_global_change"][t] = float(np.mean(hf))
            for th, tag in [(0.10, "10"), (0.20, "20")]:
                m = diff > th
                if m.sum() >= 3:
                    ys, xs = np.where(m); y0, y1, x0, x1 = ys.min(), ys.max(), xs.min(), xs.max()
                    area = float(m.mean()); bw = (x1 - x0 + 1) / W; bh = (y1 - y0 + 1) / H; fill = area / max(1e-6, bw * bh)
                    feats[f"bbox_area_{tag}"][t] = area; feats[f"bbox_fill_{tag}"][t] = fill
                    if tag == "10":
                        feats["bbox_w_10"][t] = bw; feats["bbox_h_10"][t] = bh; feats["bbox_cx_10"][t] = ((x0 + x1) / 2) / W; feats["bbox_cy_10"][t] = ((y0 + y1) / 2) / H
            feats["diff_p90"][t] = float(np.percentile(diff, 90)); feats["diff_p99"][t] = float(np.percentile(diff, 99))
            feats["brightness_delta"][t] = float(abs(float(cur.mean()) - float(prev.mean())))
            sat1 = cv2.cvtColor((np.clip(prev, 0, 1) * 255).astype(np.uint8), cv2.COLOR_RGB2HSV)[..., 1, None]; sat2 = cv2.cvtColor(frames_u8[t], cv2.COLOR_RGB2HSV)[..., 1, None]
            feats["saturation_delta"][t] = float(abs(float(np.mean(sat2)) - float(np.mean(sat1))) / 255.0)
            mm = diff > 0.10
            if mm.any():
                feats["changed_pixel_bright"][t] = float(cur[mm].mean()); feats["changed_pixel_colorful"][t] = float((cur[mm].max(1) - cur[mm].min(1)).mean())
            cnn_in[t] = cnn_input_pair(frames_u8[t - 1], frames_u8[t])
        prev = cur; prev_gray = gray
    def mat(signals, names_sig, ctx):
        X = []
        for t in range(T):
            row = []
            for n in names_sig:
                a = feats[n]; v = float(a[t]); p1 = float(a[t - 1]) if t > 0 else 0.0; p2 = float(a[t - 2]) if t > 1 else 0.0
                if ctx == 4: row += [v, max(v, p1), max(v, p1, p2), v - p1]
                else: row += [v, max(v, p1), v - p1]
            X.append(row)
        return np.array(X, dtype=np.float32)
    X7 = np.concatenate([mat(SIG7, SIG7, 4), mat(EXTRA7, EXTRA7, 3)], 1)
    X8 = mat(SIG8, SIG8, 4)
    return X7, X8, cnn_in

# ---------- Stage7-compatible event drawing ----------
def draw_notification(img, on=True):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([92, 3, 157, 23], fill=(245, 245, 245), outline=(40, 40, 40)); d.rectangle([94, 5, 101, 21], fill=(220, 70, 60)); d.text((104, 8), "NEW MSG", fill=(20, 20, 20))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_subtitle(img, text="Hello, this is a new subtitle line."):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([8, 72, 152, 88], fill=(0, 0, 0)); d.text((12, 75), text, fill=(255, 255, 255))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_hud(img, frac=0.6, label="HP 60"):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([4, 4, 60, 10], fill=(50, 50, 55), outline=(20, 20, 20)); d.rectangle([5, 5, 5 + int(54 * frac), 9], fill=(60, 210, 80) if frac > 0.3 else (230, 60, 60)); d.text((4, 12), label, fill=(250, 250, 60))
    return np.asarray(im).astype(np.float32) / 255.0
def tr_shift(img, dx, dy):
    M = np.float32([[1, 0, dx], [0, 1, dy]]); return cv2.warpAffine(img, M, (img.shape[1], img.shape[0]), borderMode=cv2.BORDER_REPLICATE)
def tr_zoom(img, z):
    Hh, Ww = img.shape[:2]; cw, ch = int(Ww / z), int(Hh / z); x0, y0 = (Ww - cw) // 2, (Hh - ch) // 2; crop = img[y0:y0 + ch, x0:x0 + cw]; return cv2.resize(crop, (Ww, Hh), interpolation=cv2.INTER_LINEAR)
def draw_notif_left(img):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([2, 2, 66, 20], fill=(30, 40, 70), outline=(230, 230, 235)); d.rectangle([4, 4, 10, 18], fill=(70, 160, 240)); d.text((13, 7), "ALERT", fill=(255, 255, 255))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_badge(img):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.ellipse([148, 4, 157, 13], fill=(235, 50, 45), outline=(255, 255, 255)); d.text((150, 5), "!", fill=(255, 255, 255))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_popup(img):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([116, 28, 156, 44], fill=(20, 20, 25), outline=(250, 210, 50)); d.text((120, 32), "+100", fill=(255, 230, 90))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_sub_change_a(img):
    return draw_subtitle(img, "Where are you going now?")
def draw_sub_change_b(img):
    return draw_subtitle(img, "Wait for me at the old bridge!")
def draw_hud_bar(img, frac=0.7):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([4, 78, 70, 86], fill=(40, 40, 44), outline=(15, 15, 15)); d.rectangle([5, 79, 5 + int(64 * frac), 85], fill=(245, 160, 40) if frac > 0.4 else (225, 55, 45))
    return np.asarray(im).astype(np.float32) / 255.0
def draw_hud_number(img, val="120"):
    im = Image.fromarray((np.clip(img, 0, 1) * 255).astype(np.uint8)); d = ImageDraw.Draw(im)
    d.rectangle([4, 4, 58, 17], fill=(20, 20, 26)); d.text((6, 6), "SCORE " + val, fill=(255, 255, 120))
    return np.asarray(im).astype(np.float32) / 255.0

IMPORTANT = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]
BENIGN = ["pan", "zoom", "scroll", "flash", "fade", "blur", "wipe", "cut", "natural"]
ALL_EVENTS = IMPORTANT + BENIGN
EVENT_WINDOW = {"notification": 5, "notif_left": 5, "badge": 5, "popup": 4, "subtitle": 14, "subtitle_change": 14, "hud_change": 6, "hud_number": 8,
                "pan": 7, "zoom": 7, "scroll": 7, "flash": 2, "fade": 6, "blur": 5, "wipe": 6, "cut": 6, "natural": 0}

def make_clip(frames_u8, alt_frames_u8, start, event):
    onset = 10; clip = frames_u8[start:start + 24].astype(np.float32) / 255.0
    T = len(clip)
    if event == "notification":
        for t in range(onset, min(T, onset + 5)): clip[t] = draw_notification(clip[t])
    elif event == "notif_left":
        for t in range(onset, min(T, onset + 5)): clip[t] = draw_notif_left(clip[t])
    elif event == "badge":
        for t in range(onset, min(T, onset + 5)): clip[t] = draw_badge(clip[t])
    elif event == "popup":
        for t in range(onset, min(T, onset + 4)): clip[t] = draw_popup(clip[t])
    elif event == "subtitle":
        for t in range(onset, T): clip[t] = draw_subtitle(clip[t])
    elif event == "subtitle_change":
        for t in range(0, onset): clip[t] = draw_sub_change_a(clip[t])
        for t in range(onset, T): clip[t] = draw_sub_change_b(clip[t])
    elif event == "hud_change":
        for t in range(max(0, onset - 3), onset): clip[t] = draw_hud(clip[t], 0.6, "HP 60")
        for t in range(onset, min(T, onset + 6)): clip[t] = draw_hud(clip[t], 0.3, "HP 30")
    elif event == "hud_number":
        for t in range(0, onset): clip[t] = draw_hud_number(clip[t], "120")
        for t in range(onset, min(T, onset + 8)): clip[t] = draw_hud_number(clip[t], "130")
    elif event == "pan":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_shift(clip[t], 6 * (t - onset + 1), 0)
    elif event == "zoom":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_zoom(clip[t], 1.0 + 0.025 * (t - onset + 1))
    elif event == "scroll":
        for t in range(onset, min(T, onset + 7)): clip[t] = tr_shift(clip[t], 0, -6 * (t - onset + 1))
    elif event == "flash":
        for t in range(onset, min(T, onset + 2)): clip[t] = np.clip(clip[t] * 0.75 + 0.25, 0, 1)
    elif event == "fade":
        mult = [0.85, 0.7, 0.55, 0.4, 0.28, 0.2]
        for t in range(onset, min(T, onset + 6)): clip[t] = clip[t] * mult[t - onset]
    elif event == "blur":
        for t in range(onset, min(T, onset + 5)): clip[t] = cv2.GaussianBlur(clip[t], (7, 7), 0)
    elif event == "wipe":
        for t in range(onset, min(T, onset + 6)):
            x = int((t - onset + 1) * W / 7); c = clip[t].copy(); c[:, x:x + 22] = 0.85; clip[t] = c
    elif event == "cut":
        for t in range(onset, min(T, onset + 6)):
            if alt_frames_u8 is not None and start + 50 + t < len(alt_frames_u8): clip[t] = alt_frames_u8[start + 50 + t].astype(np.float32) / 255.0
    return (np.clip(clip, 0, 1) * 255).astype(np.uint8), onset

def choose_starts(T, ref_times, n, rng):
    cands = [s for s in range(8, T - 30) if not any(abs(s / 2.0 - rt) < 13.0 for rt in ref_times)]
    if len(cands) > n: cands = sorted(rng.sample(cands, n))
    return cands

# ---------- metrics ----------
def episode_count(mask, min_gap=2):
    idx = np.where(mask)[0]
    if len(idx) == 0: return 0
    ep = 1
    for a, b in zip(idx[:-1], idx[1:]):
        if b - a > min_gap: ep += 1
    return ep

def film_metrics(prob, y, thr, fps=FPS):
    pred = (prob >= thr).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    dur_min = len(y) / fps / 60.0
    fp_ep = episode_count((pred == 1) & (y == 0))
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "selected_fraction": round(float(pred.mean()), 4), "fp_frames_per_min": round(fp / max(1e-9, dur_min), 3), "fp_episodes_per_min": round(fp_ep / max(1e-9, dur_min), 3), "tp": tp, "fp": fp, "fn": fn, "n_episodes": fp_ep, "duration_min": round(dur_min, 2)}

def clip_metrics(probs_by_event, thr, events=ALL_EVENTS, imp=IMPORTANT, ben=BENIGN, onset=10):
    out = {"important": {}, "benign": {}}
    tp = 0; n_imp = 0; r3_hits = 0
    for ev in imp:
        arr = probs_by_event.get(ev, [])
        det = 0; r3 = 0
        for pr in arr:
            pr = np.asarray(pr); win = pr[onset:onset + 3]
            if len(win) and win.max() >= thr: det += 1
            top3 = np.argsort(-pr)[:3]
            if any(onset <= int(i) <= onset + 2 for i in top3): r3 += 1
        n = len(arr); tp += det; n_imp += n; r3_hits += r3
        out["important"][ev] = {"n": n, "detected": det, "recall": round(det / max(1, n), 4), "recall_at3": round(r3 / max(1, n), 4)}
    fp = 0; n_ben = 0
    for ev in ben:
        arr = probs_by_event.get(ev, [])
        trig = 0; flagged = 0; frames = 0
        for pr in arr:
            pr = np.asarray(pr); w = pr[onset:onset + 7]; hits = w >= thr; trig += int(hits.any()); flagged += int(hits.sum()); frames += len(hits)
        n = len(arr); fp += trig; n_ben += n
        out["benign"][ev] = {"n": n, "triggered_clips": trig, "trigger_rate": round(trig / max(1, n), 4), "flagged_frame_fraction_in_window": round(flagged / max(1, frames), 4)}
    imp_rec = round(float(np.mean([v["recall"] for v in out["important"].values()])), 4) if out["important"] else 0.0
    imp_r3 = round(float(np.mean([v["recall_at3"] for v in out["important"].values()])), 4) if out["important"] else 0.0
    ben_rate = round(float(np.mean([v["trigger_rate"] for v in out["benign"].values()])), 4) if out["benign"] else 0.0
    prec = tp / max(1, tp + fp)
    out["summary"] = {"important_macro_recall": imp_rec, "important_macro_recall_at3": imp_r3, "important_events": n_imp, "important_detected": tp, "benign_triggered_clips": fp, "benign_clips": n_ben,
                      "benign_macro_trigger_rate": ben_rate, "event_precision": round(prec, 4), "event_f1": round(2 * prec * imp_rec / max(1e-9, prec + imp_rec), 4)}
    return out

# ---------- sequence model defs ----------
class FrameCNN(nn.Module):
    def __init__(self):
        super().__init__()
        def cbr(i, o, s=1): return nn.Sequential(nn.Conv2d(i, o, 3, s, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(cbr(4, 16, 2), cbr(16, 32, 2), cbr(32, 64, 2), cbr(64, 64, 1))
        self.head = nn.Sequential(nn.Flatten(), nn.Linear(64 * 2 * 3, 48), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(48, 1))
    def forward(self, x):
        x = self.f(x); x = F.adaptive_avg_pool2d(x, (2, 3)); return self.head(x).squeeze(-1)
class MLPSeq(nn.Module):
    def __init__(self, din, win=8, hid=96):
        super().__init__(); self.win = win; self.net = nn.Sequential(nn.Linear(din * win, hid), nn.ReLU(inplace=True), nn.Linear(hid, hid // 2), nn.ReLU(inplace=True), nn.Linear(hid // 2, 1))
    def forward(self, x):  # x [B,T,D] -> per-frame causal window
        B, T, D = x.shape; xp = F.pad(x, (0, 0, self.win - 1, 0)); xs = torch.stack([xp[:, i:i + T] for i in range(self.win)], 2)  # [B,T,win,D]
        return self.net(xs.reshape(B, T, -1)).squeeze(-1)
class TCN(nn.Module):
    def __init__(self, din, ch=64):
        super().__init__()
        self.inp = nn.Conv1d(din, ch, 1)
        self.dils = [1, 2, 4, 8]
        self.convs = nn.ModuleList([nn.Conv1d(ch, ch, 3, dilation=d) for d in self.dils])
        self.bns = nn.ModuleList([nn.BatchNorm1d(ch) for _ in self.dils])
        self.drop = nn.Dropout(0.1); self.head = nn.Conv1d(ch, 1, 1)
    def forward(self, x):  # [B,T,D] causal
        h = self.inp(x.transpose(1, 2))
        for conv, bn, d in zip(self.convs, self.bns, self.dils):
            z = F.relu(bn(conv(F.pad(h, (2 * d, 0)))))
            h = h + self.drop(z)
        return self.head(h).squeeze(1)
class GRUModel(nn.Module):
    def __init__(self, din, hid=64):
        super().__init__(); self.gru = nn.GRU(din, hid, batch_first=True, num_layers=1); self.head = nn.Linear(hid, 1)
    def forward(self, x): return self.head(self.gru(x)[0]).squeeze(-1)
class SmallTransformer(nn.Module):
    def __init__(self, din, d=64, nh=4, ff=128, layers=1):
        super().__init__(); self.inp = nn.Linear(din, d); self.pos = nn.Parameter(torch.zeros(1, 64, d)); self.layers = nn.TransformerEncoderLayer(d, nh, ff, dropout=0.1, batch_first=True, norm_first=True); self.enc = nn.TransformerEncoder(self.layers, num_layers=layers); self.head = nn.Linear(d, 1)
    def forward(self, x):
        T = x.shape[1]; pos = self.pos if T <= self.pos.shape[1] else F.pad(self.pos, (0, 0, 0, T - self.pos.shape[1])); h = self.inp(x) + pos[:, :T]; mask = torch.triu(torch.ones(T, T, device=x.device, dtype=torch.bool), diagonal=1)
        return self.head(self.enc(h, mask=mask)).squeeze(-1)

def nparams(m): return int(sum(p.numel() for p in m.parameters()))

# ======================= MAIN =======================
t_all = time.time()
results = {"schema": "engawa-stage8-visual-v1", "models": {}, "note": "Controlled events are programmatic overlays/motions on real CC/PD film frames (synthetic animation events, NOT human semantic labels). Real-film cut reference = ffmpeg scene>0.25 proxy (machine proxy, NOT human GT). Split: train films bbb+tos (+ synthetic clips); calibration film ed; NEW 5 films held out (same as Stage7); extra 3 new works (sita/night/hgf) only for cross-domain clip eval."}
sj("visual_results.json", results)

# ---- load films ----
def ffprobe_dur(p):
    try:
        r = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "format=duration", "-of", "default=nw=1:nk=1", str(p)], capture_output=True, text=True, timeout=60)
        return float(r.stdout.strip())
    except Exception: return 0.0
def frames_ffmpeg_clip(video, start_s, dur_s=12.5):
    cmd = ["ffmpeg", "-loglevel", "error", "-ss", f"{start_s:.2f}", "-t", f"{dur_s:.2f}", "-i", str(video), "-vf", f"fps={FPS},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    p = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3; fr = []
    while True:
        buf = p.stdout.read(nb)
        if len(buf) < nb: break
        fr.append(np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).copy())
    p.wait()
    while len(fr) < 24: fr.append(fr[-1] if fr else np.zeros((H, W, 3), np.uint8))
    return np.stack(fr[:24])
log("loading films")
films = {}; refs = {}; extra_starts = {}
for k in TRAIN_FILMS + CALIB_FILMS + NEW_FILMS + EXTRA_FILMS:
    p = find_media(k)
    if p is None: log(f"MISSING MEDIA {k}"); continue
    t0 = time.time()
    if k in EXTRA_FILMS:
        dur = ffprobe_dur(p); rng_ex = random.Random(SEED + 31 + EXTRA_FILMS.index(k))
        n_st = 7; lo = 20; hi = max(lo + 10, int(dur) - 20); starts_sec = sorted(rng_ex.sample(range(lo, hi), n_st))
        stack = [frames_ffmpeg_clip(p, s0) for s0 in starts_sec]
        fr = np.concatenate(stack, 0); refs[k] = []; extra_starts[k] = [i * 24 for i in range(n_st)]
        log(f"extra film {k} dur {dur:.0f}s -> {n_st} windows extracted")
    else:
        fr = frames_ffmpeg(p); refs[k] = ffmpeg_ref_times(p)
    films[k] = fr
    log(f"film {k} frames {len(fr)} refs {len(refs[k])} load_s {time.time()-t0:.1f}")
sj("film_meta.json", {k: {"n_frames": int(len(v)), "duration_min": round(len(v) / FPS / 60.0, 2), "n_ref_cuts": len(refs[k]), "extra_windows": bool(k in EXTRA_FILMS)} for k, v in films.items()})

# ---- extract features on base films (train/calib/new) ----
log("extracting base film features (old+calib+new)")
film_feat = {}
for k in [x for x in TRAIN_FILMS + CALIB_FILMS + NEW_FILMS if x in films]:
    t0 = time.time(); fr = films[k]
    embs = frame_embeddings(fr); X7, X8, cnn_in = extract_all(fr, embs)
    y = np.zeros(len(fr), dtype=np.int8)
    for rt in refs[k]:
        i = int(round(rt * FPS))
        if 0 <= i < len(fr): y[i] = 1
    film_feat[k] = {"X7": X7, "X8": X8, "cnn": cnn_in, "y": y, "n": len(fr), "refs": refs[k]}
    log(f"base features {k}: X8 {X8.shape} refs {int(y.sum())} in {time.time()-t0:.1f}s")
    gc.collect()

# ---- build clips ----
log("building controlled event clips")
rng = random.Random(SEED)
starts = {}
for k, n in [("bbb", 14), ("tos", 14), ("ed", 10), ("sintel", 9), ("spring", 9), ("cosmos", 9), ("spritefright", 9), ("agent327", 9), ("sita", 7), ("night", 7), ("hgf", 7)]:
    if k not in films: continue
    starts[k] = extra_starts.get(k) or choose_starts(len(films[k]), refs[k], n, rng)
    log(f"starts {k}: {len(starts[k])}")
clips = {}  # key -> dict(split,film,event,start, X7, X8, cnn, onset)
# To evaluate S7 baseline on regenerated NEW clips, keep S7 features separately in X7.
X8_clip_all = []; y_clip_all = []; w_clip_all = []; cnn_clip_all = []; meta_clip_all = []
t0 = time.time()
for k, slist in starts.items():
    alt_key = next((kk for kk in ["sintel", "spring", "cosmos", "spritefright", "agent327", "bbb", "tos"] if kk in films and kk != k), next((kk for kk in films if kk != k), None)); alt = films[alt_key] if alt_key else None
    for st in slist:
        for ev in ALL_EVENTS:
            clip_u8, onset = make_clip(films[k], alt if ev == "cut" else None, st, ev)
            embs = frame_embeddings(clip_u8); X7c, X8c, cn = extract_all(clip_u8, embs)
            split = "train" if k in TRAIN_FILMS else ("calib" if k in CALIB_FILMS else ("new" if k in NEW_FILMS else "extra"))
            clips[(k, st, ev)] = {"split": split, "film": k, "event": ev, "start": st, "X7": X7c.astype(np.float16), "X8": X8c.astype(np.float16), "cnn": cn, "onset": onset}
            if split in ("train",):
                ylab = np.zeros(24, dtype=np.float32); w = np.ones(24, dtype=np.float32)
                if ev in IMPORTANT:
                    L = min(24 - onset, max(3, EVENT_WINDOW[ev])); ylab[onset:onset + L] = 1.0; w[:] = 1.0; w[onset:onset + L] = 3.0
                else:
                    w[:] = 1.2 if ev != "natural" else 0.8
                X8_clip_all.append(X8c); y_clip_all.append(ylab); w_clip_all.append(w); cnn_clip_all.append(cn)
            meta_clip_all.append({"film": k, "start": st, "event": ev, "split": split})
    log(f"clips built {k}: {len(slist)*len(ALL_EVENTS)} elapsed {time.time()-t0:.0f}s")
for k in list(films.keys()): films.pop(k, None)
gc.collect()
log(f"total clips {len(clips)}")

# training matrices: old film base frames (bbb/tos) + old clips
y_film_tr = np.concatenate([film_feat[k]["y"] for k in TRAIN_FILMS if k in film_feat]); X8_film_tr = np.concatenate([film_feat[k]["X8"] for k in TRAIN_FILMS if k in film_feat]); X7_film_tr = np.concatenate([film_feat[k]["X7"] for k in TRAIN_FILMS if k in film_feat])
cnn_film_tr = np.concatenate([film_feat[k]["cnn"] for k in TRAIN_FILMS if k in film_feat])
y_clip_tr = np.concatenate(y_clip_all); X8_clip_tr = np.concatenate(X8_clip_all); w_clip_tr = np.concatenate(w_clip_all); cnn_clip_tr = np.concatenate(cnn_clip_all)
log(f"train rows film {len(X8_film_tr)} clips {len(X8_clip_tr)} pos_clips {int(y_clip_tr.sum())} film_pos {int(y_film_tr.sum())}")

# ============ Model A: S8-HGB (handcrafted 200 features) ============
from sklearn.ensemble import HistGradientBoostingClassifier
from sklearn.metrics import f1_score
hgb = HistGradientBoostingClassifier(max_iter=260, max_depth=5, learning_rate=0.06, random_state=0, l2_regularization=1.0)
Xtr = np.concatenate([X8_film_tr, X8_clip_tr], 0); ytr = np.concatenate([y_film_tr.astype(np.float32), y_clip_tr], 0); wtr = np.concatenate([np.ones(len(X8_film_tr), np.float32), w_clip_tr])
hgb.fit(Xtr, (ytr > 0.5).astype(int), sample_weight=wtr)
log("HGB8 trained")
with open(OUT / "s8_vis_hgb.pkl", "wb") as _f: pickle.dump(hgb, _f)

# ============ Model B: S8-CNN (per-frame diff-map CNN) ============
def train_cnn():
    torch.manual_seed(SEED)
    # negative film frames subsample (every 2nd) to balance + all clip frames
    cnn_tr_X = np.concatenate([cnn_film_tr, cnn_clip_tr], 0)
    cnn_tr_y = np.concatenate([y_film_tr.astype(np.float32), y_clip_tr], 0)
    cnn_tr_w = np.concatenate([np.ones(len(cnn_film_tr), np.float32), w_clip_tr])
    net = FrameCNN().to(device); opt = torch.optim.AdamW(net.parameters(), lr=3e-3, weight_decay=1e-4)
    n = len(cnn_tr_X); bs = 128; steps_per_ep = (n + bs - 1) // bs; epochs = 5
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=steps_per_ep * epochs)
    Xt = torch.from_numpy(cnn_tr_X); yt = torch.from_numpy(cnn_tr_y); wt = torch.from_numpy(cnn_tr_w)
    pw = torch.tensor(4.0, device=device); t0 = time.time()
    for ep in range(epochs):
        net.train(); perm = torch.randperm(n)
        for i in range(0, n, bs):
            idx = perm[i:i + bs]; xb = Xt[idx].to(device).float() / 255.0; yb = yt[idx].to(device); wb = wt[idx].to(device)
            opt.zero_grad(); lg = net(xb); loss = (F.binary_cross_entropy_with_logits(lg, yb, pos_weight=pw, reduction="none") * wb).mean(); loss.backward(); opt.step(); sched.step()
        log(f"CNN epoch {ep+1}/{epochs} loss {float(loss):.4f} elapsed {time.time()-t0:.0f}s")
    net.eval(); return net
cnn_net = train_cnn()
torch.save({"state_dict": cnn_net.state_dict(), "feature_names": ["cur_gray", "prev_gray", "diff_sqrt", "edge_diff"], "input_hw": [CNN_H, CNN_W], "n_params": nparams(cnn_net)}, OUT / "s8_vis_cnn.pt")
@torch.no_grad()
def cnn_prob(cnn_in, bs=256):
    outs = []
    for i in range(0, len(cnn_in), bs):
        xb = torch.from_numpy(np.ascontiguousarray(cnn_in[i:i + bs])).to(device).float() / 255.0; outs.append(torch.sigmoid(cnn_net(xb)).cpu().numpy())
    return np.concatenate(outs, 0) if outs else np.zeros(0, np.float32)

# compute per-frame HGB/CNN probs on films (train films needed for teacher; calib/new for eval)
for k in film_feat:
    d = film_feat[k]; d["p_hgb8"] = hgb.predict_proba(d["X8"])[:, 1].astype(np.float32); d["p_cnn"] = cnn_prob(d["cnn"]).astype(np.float32)
    log(f"film probs {k}: hgb8 {d['p_hgb8'].mean():.3f} cnn {d['p_cnn'].mean():.3f}")

# clip-level probs for HGB/CNN
for key, c in clips.items():
    c["p_hgb8"] = hgb.predict_proba(c["X8"].astype(np.float32))[:, 1].astype(np.float32)
    c["p_cnn"] = cnn_prob(c["cnn"]).astype(np.float32)

# ============ Teacher ensemble + threshold calibration on ed (OLD calib) ============
def collect_probs(model_name, split):
    by_ev = {ev: [] for ev in ALL_EVENTS}; per_clip = {}
    for key, c in clips.items():
        if c["split"] != split: continue
        pr = c[model_name]; per_clip[(c["film"], c["start"], c["event"])] = pr; by_ev[c["event"]].append(pr)
    return by_ev, per_clip

def film_tune_threshold(p_films, y_films, n_films, clip_by_ev, objective="f1_plus_recall", fa_limit_ep=1.0):
    best = None
    for th in np.linspace(0.03, 0.97, 95):
        fm = {k: film_metrics(p_films[k], y_films[k], th) for k in p_films}
        mean_f1 = float(np.mean([fm[k]["f1"] for k in p_films]))
        tot_fp_ep = sum(fm[k]["n_episodes"] for k in p_films); tot_min = sum(fm[k]["duration_min"] for k in p_films)
        fa_ep = tot_fp_ep / max(1e-9, tot_min)
        cm = clip_metrics(clip_by_ev, th)
        rec = cm["summary"]["important_macro_recall"]
        score = mean_f1 + 0.5 * rec
        cand = {"thr": round(float(th), 4), "calib_film_f1": round(mean_f1, 4), "calib_film_fa_ep_per_min": round(fa_ep, 3), "calib_clip_macro_recall": rec, "calib_clip_recall_at3": cm["summary"]["important_macro_recall_at3"], "calib_clip_precision": cm["summary"]["event_precision"], "score": round(score, 4)}
        if fa_ep <= fa_limit_ep:
            if best is None or cand["score"] > best["score"]: best = cand
    if best is None:
        # fallback: min FA threshold with decent recall
        for th in np.linspace(0.03, 0.97, 95):
            fm = {k: film_metrics(p_films[k], y_films[k], th) for k in p_films}; tot_fp_ep = sum(fm[k]["n_episodes"] for k in p_films); tot_min = sum(fm[k]["duration_min"] for k in p_films)
            cm = clip_metrics(clip_by_ev, th); rec = cm["summary"]["important_macro_recall"]
            cand = {"thr": round(float(th), 4), "calib_film_f1": round(float(np.mean([fm[k]["f1"] for k in p_films])), 4), "calib_film_fa_ep_per_min": round(tot_fp_ep / max(1e-9, tot_min), 3), "calib_clip_macro_recall": rec, "score": round(float(np.mean([fm[k]["f1"] for k in p_films])) + 0.5 * rec, 4)}
            if best is None or cand["calib_film_fa_ep_per_min"] < best["calib_film_fa_ep_per_min"]: best = cand
    return best

# teacher on old clips (train+calib) for distillation: average hgb8/cnn
for key, c in clips.items():
    c["p_teacher"] = (0.5 * c["p_hgb8"] + 0.5 * c["p_cnn"]).astype(np.float32)

# ============ Sequence students (MLP/TCN/GRU/Transformer) trained on OLD train clips + film sequences ============
# Build sequence tensors: for old film frames, contiguous sequences (chunk 64 frames) with soft teacher targets
seq_tr = []
for k in TRAIN_FILMS:
    d = film_feat[k]; T = d["n"]; soft = 0.5 * d["p_hgb8"] + 0.5 * d["p_cnn"]; X = d["X8"].astype(np.float32)
    for s in range(0, T - 64, 64): seq_tr.append((X[s:s + 64], d["y"][s:s + 64].astype(np.float32), soft[s:s + 64], "film"))
for key, c in clips.items():
    if c["split"] == "train": seq_tr.append((c["X8"].astype(np.float32), (c["p_teacher"] > 0.5).astype(np.float32) * 0, c["p_teacher"], "clip"))
# for clips use hard label vector too
clip_hard = {}
for key, c in clips.items():
    if c["split"] == "train":
        yl = np.zeros(24, dtype=np.float32)
        if c["event"] in IMPORTANT:
            L = min(24 - c["onset"], max(3, EVENT_WINDOW[c["event"]])); yl[c["onset"]:c["onset"] + L] = 1.0
        clip_hard[key] = yl

def train_seq_model(kind, epochs=12, bs=32, lr=2e-3):
    torch.manual_seed(SEED)
    if kind == "mlp": model = MLPSeq(D8, 8, 96)
    elif kind == "tcn": model = TCN(D8, 64)
    elif kind == "gru": model = GRUModel(D8, 64)
    elif kind == "transformer": model = SmallTransformer(D8, 64, 4, 128, 1)
    model = model.to(device); opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
    # build dataset list of (X [T,D], hard y, soft y)
    items = []
    for X, yfilm, soft, _ in seq_tr:
        if len(X) > 0: items.append((X, yfilm, soft))
    for key, c in clips.items():
        if c["split"] == "train": items.append((c["X8"].astype(np.float32), clip_hard[key], c["p_teacher"]))
    # drop very long? film chunks are 64; good
    steps = (len(items) + bs - 1) // bs * epochs
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=steps)
    t0 = time.time(); step = 0
    for ep in range(epochs):
        random.Random(SEED + ep).shuffle(items); tot = 0.0; nb = 0
        for i in range(0, len(items), bs):
            batch = items[i:i + bs]; L = max(len(x[0]) for x in batch)
            xb = torch.zeros(len(batch), L, D8); yb = torch.zeros(len(batch), L); sb = torch.zeros(len(batch), L); mb = torch.zeros(len(batch), L)
            for j, (X, y, s) in enumerate(batch):
                n = len(X); xb[j, :n] = torch.from_numpy(np.ascontiguousarray(X)); yb[j, :n] = torch.from_numpy(y); sb[j, :n] = torch.from_numpy(s); mb[j, :n] = 1.0
            xb = xb.to(device); yb = yb.to(device); sb = sb.to(device); mb = mb.to(device)
            opt.zero_grad(); lg = model(xb); loss_h = F.binary_cross_entropy_with_logits(lg, yb, reduction="none"); loss_s = F.binary_cross_entropy_with_logits(lg, sb, reduction="none")
            loss = (0.5 * loss_h + 0.5 * loss_s) * mb; loss = loss.sum() / mb.sum(); loss.backward(); opt.step(); sched.step(); step += 1; tot += float(loss); nb += 1
        log(f"{kind} epoch {ep+1}/{epochs} loss {tot/max(1,nb):.4f} elapsed {time.time()-t0:.0f}s")
    model.eval(); return model
@torch.no_grad()
def seq_prob(model, X):
    model.eval(); x = torch.from_numpy(np.ascontiguousarray(X.astype(np.float32)))[None].to(device); lg = model(x)[0]; return torch.sigmoid(lg).cpu().numpy().astype(np.float32)
@torch.no_grad()
def seq_prob_batch(model, X, lens, bs=64):
    outs = []
    for i in range(0, len(X), bs):
        chunk = X[i:i + bs]; ml = max(lens[i:i + bs]); xb = torch.zeros(len(chunk), ml, D8)
        for j, Xc in enumerate(chunk): xb[j, :len(Xc)] = torch.from_numpy(np.ascontiguousarray(Xc.astype(np.float32)))
        lg = model(xb.to(device)); 
        for j, Xc in enumerate(chunk): outs.append(torch.sigmoid(lg[j, :len(Xc)]).cpu().numpy().astype(np.float32))
    return outs

seq_models = {}
for kind in ["mlp", "tcn", "gru", "transformer"]:
    try:
        m = train_seq_model(kind); seq_models[kind] = m
        for k in film_feat: film_feat[k][f"p_{kind}"] = seq_prob(m, film_feat[k]["X8"])
        for key, c in clips.items(): c[f"p_{kind}"] = seq_prob(m, c["X8"].astype(np.float32))
        torch.save({"state_dict": m.state_dict(), "kind": kind, "din": D8, "n_params": nparams(m)}, OUT / f"s8_vis_{kind}.pt")
        log(f"seq model {kind} done params {nparams(m)}")
        gc.collect(); torch.cuda.empty_cache()
    except Exception as e:
        import traceback; log(f"SEQ {kind} ERROR {e!r} {traceback.format_exc()[-800:]}")

# ============ S7 baseline evaluation on regenerated benchmark (HGB7 JSON + MLP ONNX? use HGB7 only) ============
def load_s7_hgb():
    p = PREV / "frame_hgb_stage7_features_80.json"
    return json.loads(p.read_text(encoding="utf-8")) if p.exists() else None
def json_predict_hgb(dump, X):
    score = np.full(len(X), dump["baseline"], dtype=np.float64)
    for tn in dump["trees"]:
        f = np.array([n["feature_idx"] for n in tn]); thr = np.array([n["num_threshold"] for n in tn]); left = np.array([n["left"] for n in tn]); right = np.array([n["right"] for n in tn]); leaf = np.array([n["is_leaf"] for n in tn], dtype=bool); val = np.array([n["value"] for n in tn]); miss = np.array([n["missing_go_to_left"] for n in tn], dtype=bool)
        idx = np.zeros(len(X), dtype=np.int32)
        for _ in range(64):
            if leaf[idx].all(): break
            fi = f[idx]; th = thr[idx]; xv = X[np.arange(len(X)), np.clip(fi, 0, X.shape[1] - 1)]; isn = np.isnan(xv); gl = np.where(isn, miss[idx], xv <= th); nxt = np.where(gl, left[idx], right[idx]); idx = np.where(leaf[idx], idx, nxt)
        score += val[idx]
    return 1.0 / (1.0 + np.exp(-score))
s7_hgb = load_s7_hgb(); s7_thr = 0.28
if s7_hgb is not None:
    log("evaluating S7-HGB7 on regenerated films/clips")
    for k in film_feat:
        if "X7" in film_feat[k]: film_feat[k]["p_s7hgb"] = json_predict_hgb(s7_hgb, film_feat[k]["X7"].astype(np.float32)).astype(np.float32)
    for key, c in clips.items():
        c["p_s7hgb"] = json_predict_hgb(s7_hgb, c["X7"].astype(np.float32)).astype(np.float32)
else:
    log("S7 HGB JSON not found in /content/s8_prev")

# ============ Evaluation + threshold selection ============
model_names = ["s7hgb", "hgb8", "cnn", "mlp", "tcn", "gru", "transformer", "teacher"]
model_names = [m for m in model_names if all((f"p_{m}" in film_feat[k]) for k in CALIB_FILMS if k in film_feat) and any(("p_" + m) in c for c in clips.values())]
log("models to evaluate: " + str(model_names))

def eval_model(mname):
    pname = f"p_{mname}"
    # calibration on ed film + ed clips
    calib_films = {k: film_feat[k][pname] for k in CALIB_FILMS if k in film_feat}
    calib_y = {k: film_feat[k]["y"] for k in calib_films}
    calib_clip_by_ev = {ev: [] for ev in ALL_EVENTS}
    for key, c in clips.items():
        if c["split"] == "calib" and pname in c: calib_clip_by_ev[c["event"]].append(c[pname])
    sel = film_tune_threshold(calib_films, calib_y, None, calib_clip_by_ev)
    thr = sel["thr"]
    out = {"threshold_selected_on_ed": sel, "threshold_also_s7_reported": (s7_thr if mname == "s7hgb" else None)}
    # NEW films proxy
    new_films = {}
    p2 = {}; y2 = {}
    for k in NEW_FILMS:
        if k in film_feat and pname in film_feat[k]:
            new_films[k] = film_metrics(film_feat[k][pname], film_feat[k]["y"], thr)
            p2[k] = film_feat[k][pname]; y2[k] = film_feat[k]["y"]
    if new_films:
        tot_fp_ep = sum(v["n_episodes"] for v in new_films.values()); tot_min = sum(v["duration_min"] for v in new_films.values())
        out["new_films"] = {"per_film": new_films, "mean_f1": round(float(np.mean([v["f1"] for v in new_films.values()])), 4), "mean_precision": round(float(np.mean([v["precision"] for v in new_films.values()])), 4), "mean_recall": round(float(np.mean([v["recall"] for v in new_films.values()])), 4), "pooled_fp_episodes_per_min": round(tot_fp_ep / max(1e-9, tot_min), 3), "pooled_fp_frames_per_min": round(sum(v["fp"] for v in new_films.values()) / max(1e-9, tot_min), 3)}
    # NEW controlled clips (S8 extended) + S7 protocol subset
    new_by_ev = {ev: [] for ev in ALL_EVENTS}; extra_by_ev = {ev: [] for ev in ALL_EVENTS}
    for key, c in clips.items():
        if pname not in c: continue
        if c["split"] == "new": new_by_ev[c["event"]].append(c[pname])
        elif c["split"] == "extra": extra_by_ev[c["event"]].append(c[pname])
    out["new_clips_extended"] = clip_metrics(new_by_ev, thr)
    s7imp = ["notification", "subtitle", "hud_change"]; s7ben = ["pan", "zoom", "scroll"]
    out["new_clips_s7protocol"] = clip_metrics({k: v for k, v in new_by_ev.items() if k in s7imp + s7ben}, thr, events=s7imp + s7ben, imp=s7imp, ben=s7ben)
    if any(extra_by_ev.values()):
        out["extra_domain_clips"] = clip_metrics(extra_by_ev, thr)
        out["extra_domain_per_work"] = {}
        for w in EXTRA_FILMS:
            wb = {ev: [] for ev in ALL_EVENTS}
            for key, c in clips.items():
                if c["split"] == "extra" and c["film"] == w and pname in c: wb[c["event"]].append(c[pname])
            if any(wb.values()): out["extra_domain_per_work"][w] = clip_metrics(wb, thr)["summary"]
    # tradeoff sweep on NEW (for report, not selection)
    sweep = []
    for t in [0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8, 0.9]:
        cm = clip_metrics(new_by_ev, t); fm = {k: film_metrics(film_feat[k][pname], film_feat[k]["y"], t) for k in NEW_FILMS if k in film_feat and pname in film_feat[k]}
        fa_ep = sum(v["n_episodes"] for v in fm.values()) / max(1e-9, sum(v["duration_min"] for v in fm.values())) if fm else None
        sweep.append({"thr": t, "new_clip_macro_recall": cm["summary"]["important_macro_recall"], "new_clip_precision": cm["summary"]["event_precision"], "new_clip_recall_at3": cm["summary"]["important_macro_recall_at3"], "new_benign_trigger_rate": cm["summary"]["benign_macro_trigger_rate"], "new_film_f1": round(float(np.mean([v["f1"] for v in fm.values()])), 4) if fm else None, "new_film_selection_rate": round(float(np.mean([v["selected_fraction"] for v in fm.values()])), 4) if fm else None, "new_film_fa_ep_per_min": round(fa_ep, 3) if fa_ep is not None else None})
    out["threshold_sweep_new"] = sweep
    return out

for m in model_names:
    try:
        results["models"][m] = eval_model(m); sj("visual_results.json", results)
        log(f"EVAL {m} thr {results['models'][m]['threshold_selected_on_ed']['thr']} " + json.dumps(results["models"][m]["new_clips_extended"]["summary"]) + " film " + json.dumps({k: results["models"][m].get("new_films", {}).get(k) for k in ["mean_f1", "mean_precision", "mean_recall", "pooled_fp_episodes_per_min", "pooled_fp_frames_per_min"]}))
    except Exception as e:
        import traceback; log(f"EVAL {m} ERROR {e!r} {traceback.format_exc()[-800:]}"); results["models"][m] = {"error": repr(e)}; sj("visual_results.json", results)

# ---- Save tradeoff CSV ----
with open(OUT / "visual_tradeoff.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.writer(f); w.writerow(["model", "threshold", "new_clip_macro_recall", "new_clip_precision", "new_clip_recall_at3", "new_benign_trigger_rate", "new_film_f1", "new_film_selection_rate", "new_film_fa_ep_per_min"])
    for m in model_names:
        for row in results["models"].get(m, {}).get("threshold_sweep_new", []):
            w.writerow([m, row["thr"], row["new_clip_macro_recall"], row["new_clip_precision"], row["new_clip_recall_at3"], row["new_benign_trigger_rate"], row["new_film_f1"], row["new_film_selection_rate"], row["new_film_fa_ep_per_min"]])

# ---- Save per-clip preds for active perception & fusion (compact) ----
clipdump = {}
for key, c in clips.items():
    kk = f"{c['film']}|{c['start']}|{c['event']}"; rec = {"split": c["split"], "film": c["film"], "start": c["start"], "event": c["event"], "onset": c["onset"]}
    for m in model_names:
        if f"p_{m}" in c: rec[m] = [round(float(v), 5) for v in c[f"p_{m}"]]
    X8c = c["X8"].astype(np.float32)
    rec["diff"] = [round(float(v), 4) for v in X8c[:, 0]]
    # coarse region evidence for crop-priority simulation: [top_right, top_left, bottom, top]
    rec["regions"] = [[round(float(X8c[t, SIG8.index("corner_tr_change") * 4]), 4), round(float(X8c[t, SIG8.index("corner_tl_change") * 4]), 4), round(float(X8c[t, SIG8.index("bottom_change") * 4]), 4), round(float(X8c[t, SIG8.index("hf_top_change") * 4]), 4)] for t in range(len(X8c))]
    clipdump[kk] = rec
(OUT / "visual_clips.json").write_text(json.dumps({"note": "per-frame probabilities of each model for every controlled clip; onset=10 frames (2fps)", "clips": clipdump}, ensure_ascii=False), encoding="utf-8")

# ---- Save film-level arrays for active perception (NEW 5 films) ----
npz = {}
for k in NEW_FILMS:
    if k in film_feat:
        d = film_feat[k]
        for m in model_names:
            if f"p_{m}" in d: npz[f"{k}__{m}"] = d[f"p_{m}"].astype(np.float32)
        npz[f"{k}__y"] = d["y"].astype(np.int8)
        npz[f"{k}__X8"] = d["X8"].astype(np.float16)
np.savez_compressed(OUT / "visual_new_films_probs.npz", **npz)

# ---- Save model weights/fixtures ----
def save_state():
    for kind, m in seq_models.items():
        torch.save({"state_dict": m.state_dict(), "kind": kind, "din": D8, "feature_names": S8_NAMES, "n_params": nparams(m)}, OUT / f"s8_vis_{kind}.pt")
    torch.save({"state_dict": cnn_net.state_dict(), "feature_names": ["cur_gray", "prev_gray", "diff_sqrt", "edge_diff"], "input_hw": [CNN_H, CNN_W], "n_params": nparams(cnn_net)}, OUT / "s8_vis_cnn.pt")
    # fixture for MLP (first 8 windows from NEW clips) + HGB/CNN expected probabilities
    try:
        import pickle
        with open(OUT / "s8_vis_hgb.pkl", "wb") as f: pickle.dump(hgb, f)
        # JSON tree export for HGB (same format as Stage7)
        def export_hgb(model):
            try: baseline = float(model._baseline_prediction.reshape(-1)[0])
            except Exception: baseline = float(np.ravel(model._baseline_prediction)[0])
            trees = []
            for stage in model._predictors:
                for tp in stage:
                    tn = [{"value": float(nd["value"]), "count": float(nd["count"]), "feature_idx": int(nd["feature_idx"]), "num_threshold": float(nd["num_threshold"]), "missing_go_to_left": int(nd["missing_go_to_left"]), "left": int(nd["left"]), "right": int(nd["right"]), "is_leaf": int(nd["is_leaf"])} for nd in tp.nodes]
                    trees.append(tn)
            return {"format": "sklearn_hist_gradient_boosting_trees_v1", "baseline": baseline, "n_trees": len(trees), "trees": trees}
        if not (OUT / "s8_vis_hgb.json").exists():
            dump = export_hgb(hgb); (OUT / "s8_vis_hgb.json").write_text(json.dumps(dump), encoding="utf-8")
    except Exception as e: log(f"HGB export err {e!r}")
    fix = {}
    # pick 8 sample NEW clips windows: use first 8 clips (full 24-frame X8 for seq models) + frame-level feature vector
    keys = list([k for k, c in clips.items() if c["split"] == "new"])[:8]
    fx = {"keys": [list(k) for k in keys], "inputs_X8": [clips[k]["X8"].astype(np.float32).round(5).tolist() for k in keys],
          "expected": {}}
    for m in model_names:
        if all((f"p_{m}" in clips[k]) for k in keys): fx["expected"][m] = [clips[k][f"p_{m}"].round(6).tolist() for k in keys]
    # CNN input fixture (first clip cnn tensor small: store first 4 frames)
    k0 = keys[0] if keys else None
    if k0 is not None: fx["cnn_inputs_0_4"] = clips[k0]["cnn"][:4].tolist()
    (OUT / "visual_fixture.json").write_text(json.dumps(fx), encoding="utf-8")
save_state()

# ---- save compact eval/train data for Android conversion (task accuracy after quantization, QAT/pruning fine-tune, calibration) ----
try:
    new_keys = [k for k, c in clips.items() if c["split"] == "new" and "p_mlp" in c]
    npz = {"new_X8": np.stack([clips[k]["X8"] for k in new_keys], 0).astype(np.float16),
           "new_event": np.array([clips[k]["event"] for k in new_keys]),
           "new_film": np.array([clips[k]["film"] for k in new_keys]),
           "new_important": np.array([1 if clips[k]["event"] in IMPORTANT else 0 for k in new_keys], dtype=np.int8),
           "new_onset": np.array([clips[k]["onset"] for k in new_keys], dtype=np.int8)}
    for m in model_names:
        if all(f"p_{m}" in clips[k] for k in new_keys): npz[f"new_p_{m}"] = np.stack([clips[k][f"p_{m}"] for k in new_keys], 0).astype(np.float32)
    # CNN inputs: balanced 18 important clips (mix of types) + 18 benign clips = 36 clips x24 frames
    imp_keys = [k for k in new_keys if clips[k]["event"] in IMPORTANT][:18]; ben_keys = [k for k in new_keys if clips[k]["event"] in BENIGN][:18]
    cnn_keys = imp_keys + ben_keys
    npz["cnn_keys"] = np.array([f"{clips[k]['film']}|{clips[k]['start']}|{clips[k]['event']}" for k in cnn_keys])
    npz["cnn_events"] = np.array([clips[k]["event"] for k in cnn_keys]); npz["cnn_important"] = np.array([1 if clips[k]["event"] in IMPORTANT else 0 for k in cnn_keys], dtype=np.int8)
    npz["cnn_inputs"] = np.stack([clips[k]["cnn"] for k in cnn_keys], 0).astype(np.uint8)  # [36,24,4,54,96]
    if "p_cnn" in clips[cnn_keys[0]]: npz["cnn_p_cnn"] = np.stack([clips[k]["p_cnn"] for k in cnn_keys], 0).astype(np.float32)
    # train rows for QAT/pruning fine-tune (sample OLD train clip frames)
    tr_keys = [k for k, c in clips.items() if c["split"] == "train"]
    rng_s = np.random.RandomState(808); sel_rows = rng_s.choice(len(X8_clip_tr), size=min(2500, len(X8_clip_tr)), replace=False)
    npz["train_X8"] = X8_clip_tr[sel_rows].astype(np.float16); npz["train_y"] = (y_clip_tr[sel_rows] > 0.5).astype(np.int8)
    # soft teacher probs for those frame rows: recompute from hgb/cnn on sampled rows
    p_soft = 0.5 * hgb.predict_proba(X8_clip_tr[sel_rows].astype(np.float32))[:, 1] + 0.5 * cnn_prob(cnn_clip_tr[sel_rows]).astype(np.float32)
    npz["train_soft"] = p_soft.astype(np.float32)
    npz["calib_X8"] = X8_clip_tr[sel_rows[:600]].astype(np.float16); npz["calib_cnn"] = cnn_clip_tr[sel_rows[:200]].astype(np.uint8)
    # train sequences (160 OLD train clips) for QAT/pruning fine-tune of temporal models
    rng_q = random.Random(808); tr_seq_keys = rng_q.sample(tr_keys, min(160, len(tr_keys)))
    npz["train_seq_X8"] = np.stack([clips[k]["X8"] for k in tr_seq_keys], 0).astype(np.float16)
    npz["train_seq_y"] = np.stack([clip_hard[k] for k in tr_seq_keys], 0).astype(np.float32)
    npz["train_seq_soft"] = np.stack([clips[k].get("p_teacher", np.zeros(24, np.float32)) for k in tr_seq_keys], 0).astype(np.float32)
    np.savez_compressed(OUT / "visual_eval_data.npz", **npz)
    log("saved visual_eval_data.npz " + str((OUT / "visual_eval_data.npz").stat().st_size))
except Exception as e:
    import traceback; log("visual_eval_data err " + repr(e)[:200] + traceback.format_exc()[-500:])

results["artifacts"] = {"n_features_s8": D8, "feature_names": S8_NAMES, "n_clips": len(clips), "clip_counts": {s: sum(1 for c in clips.values() if c["split"] == s) for s in ["train", "calib", "new", "extra"]}, "model_params": {**{k: nparams(v) for k, v in seq_models.items()}, "cnn": nparams(cnn_net)}}
results["elapsed_s"] = round(time.time() - t_all, 1)
sj("visual_results.json", results)
log("VISUAL PHASE DONE elapsed " + str(results["elapsed_s"]))
print("FINAL_VISUAL=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*")) if p.is_file()})[:1500])
