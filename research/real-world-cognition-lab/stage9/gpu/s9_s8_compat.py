"""Stage-8 compatible visual primitives (copied logic from Stage-8 s8_visual.py for Phase-0 HGB8 full-precision fixture
re-verification and for evaluating the frozen Stage-8 S8-CNN on Stage-9 hard benchmarks)."""
import cv2, numpy as np, torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw
from skimage.metrics import structural_similarity as _ssim

W, H, FPS = 160, 90, 2
CNN_H, CNN_W = 54, 96

# ---------- MobileNet frame embeddings (same backbone as Stage7) ----------
def make_embedder(device):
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
        return np.concatenate(outs, 0) if outs else np.zeros((0, 576), np.float32)
    return frame_embeddings

def ssim_fn(a, b): return float(_ssim(a.mean(2), b.mean(2), data_range=1.0))
def region_mat(diff, gy, gx):
    Hh, Ww = diff.shape; return max(float(np.mean(diff[iy * Hh // gy:(iy + 1) * Hh // gy, ix * Ww // gx:(ix + 1) * Ww // gx])) for iy in range(gy) for ix in range(gx))

SIG7 = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA7 = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
SIG8_EXTRA = ["changed_frac_04", "changed_frac_15", "corner_tr_change", "corner_tl_change", "corner_br_change", "corner_bl_change", "corner_tr_edge", "corner_tl_edge", "hf_top_change", "hf_bottom_change", "hf_corner_change", "hf_global_change",
              "bbox_area_10", "bbox_w_10", "bbox_h_10", "bbox_fill_10", "bbox_cx_10", "bbox_cy_10", "bbox_area_20", "bbox_fill_20", "pan_comp_mae_v", "flow_hf_p95", "diff_p90", "diff_p99", "brightness_delta", "saturation_delta", "changed_pixel_bright", "changed_pixel_colorful"]
SIG8 = SIG7 + EXTRA7 + SIG8_EXTRA
S8_NAMES = [f"{n}::{c}" for n in SIG8 for c in ["v", "max1", "max2", "diff"]]
D8 = len(S8_NAMES)

def cnn_input_pair(prev_u8, cur_u8):
    pg = cv2.cvtColor(prev_u8, cv2.COLOR_RGB2GRAY); cg = cv2.cvtColor(cur_u8, cv2.COLOR_RGB2GRAY)
    diff = np.abs(cur_u8.astype(np.int16) - prev_u8.astype(np.int16)).max(2).astype(np.float32) / 255.0
    c0 = cv2.resize(cg, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    c1 = cv2.resize(pg, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    c2 = cv2.resize(np.sqrt(np.clip(diff, 0, 1)), (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    e1 = cv2.Canny(cg, 80, 160); e2 = cv2.Canny(pg, 80, 160)
    ed = np.abs((e1 > 0).astype(np.float32) - (e2 > 0).astype(np.float32))
    c3 = cv2.resize(ed, (CNN_W, CNN_H), interpolation=cv2.INTER_AREA)
    return np.stack([c0, c1, (c2 * 255).astype(np.uint8), (c3 * 255).astype(np.uint8)], 0)

def extract_all(frames_u8, embs):
    T = len(frames_u8)
    if T == 0: return np.zeros((0, 80), np.float32), np.zeros((0, D8), np.float32), np.zeros((0, 4, CNN_H, CNN_W), np.uint8)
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

# ---------- Stage-8 style drawing (exact) ----------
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
def draw_sub_change_a(img): return draw_subtitle(img, "Where are you going now?")
def draw_sub_change_b(img): return draw_subtitle(img, "Wait for me at the old bridge!")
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

def make_clip_s8(frames_u8, alt_frames_u8, start, event):
    onset = 10; clip = frames_u8[start:start + 24].astype(np.float32) / 255.0; T = len(clip)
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

class FrameCNN(nn.Module):
    def __init__(self):
        super().__init__()
        def cbr(i, o, s=1): return nn.Sequential(nn.Conv2d(i, o, 3, s, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(cbr(4, 16, 2), cbr(16, 32, 2), cbr(32, 64, 2), cbr(64, 64, 1)); self.head = nn.Sequential(nn.Flatten(), nn.Linear(64 * 2 * 3, 48), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(48, 1))
    def forward(self, x):
        x = self.f(x); x = F.adaptive_avg_pool2d(x, (2, 3)); return self.head(x).squeeze(-1)
