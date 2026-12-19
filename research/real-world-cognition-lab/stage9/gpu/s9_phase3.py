"""Stage-9 Phase 3: improved visual important-event detection & partial distillation on L4.

Benchmark: real-film frames (2fps, 160x90) with controlled overlay injections (NOT human GT):
  - Stage-8-compatible style (S8) and Stage-9 randomized style (S9: scale/font/colour/position/opacity/box/text)
  - hard corruptions (JPEG30 / blur / dark / noise / downsample)
  - train films bbb/tos/ed; val films spring/cosmos/spritefright/agent327; test Sintel (clean S8/S9/hard) and Night/HGF windows (cross-domain)
Models:
  - Stage-8 frozen baselines: S8-CNN (per-frame), S8-HGB8 (on Sintel S8 subset)
  - S9-CNN-v2 (multi-scale 7ch CNN + region pooling)
  - S9-MobileNet (ImageNet-pretrained MobileNetV3-small adapted 4ch)
  - S9-CNN-v2 + hard-negative mining
  - S9-CNN-v2 + partial distillation from frozen DINOv2-small embedding-change teacher on benign/natural frames
Outputs -> /content/s9_outputs/phase3/
"""
import json, math, os, pickle, random, sys, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
import cv2
from PIL import Image, ImageDraw, ImageFont
sys.path.insert(0, "/content/s9_code")
import s9_common as C, s9_s8_compat as S8
cv2.setNumThreads(2)
OUT3 = C.OUT / "phase3"; OUT3.mkdir(parents=True, exist_ok=True)
C.seed_all(909)
device = "cuda" if torch.cuda.is_available() else "cpu"
IMPORTANT, BENIGN, ALL_EVENTS, EVENT_WINDOW = S8.IMPORTANT, S8.BENIGN, S8.ALL_EVENTS, S8.EVENT_WINDOW
T0 = time.time()

# ---------------- Stage-9 style drawing ----------------
TEXTS_NOTIF = ["NEW MSG", "ALERT", "MESSAGE", "UPDATE", "New Mail", "通知", "新着"]
TEXTS_SUB = ["Where are you going now?", "Wait for me at the old bridge!", "The train leaves at midnight.", "Nobody saw what happened here.", "We have to hurry!", "Look out!", "It is not over yet.", "Do you hear that?"]
TEXTS_POPUP = ["+100", "+250", "LEVEL UP", "ACHIEVEMENT", "CRITICAL!", "-50", "COMBO x3"]
TEXTS_BADGE = ["!", "3", "NEW", "1", "!"]
GAME_BANNERS = ["VICTORY", "DEFEAT", "PAUSED", "GAME OVER", "STAGE CLEAR", "WAVE 2", "YOU WIN", "YOU LOSE"]
FONT_PATHS = ["/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf", "/usr/share/fonts/truetype/dejavu/DejaVuSans.ttf"]

def get_font(sz):
    for p in FONT_PATHS:
        if os.path.exists(p):
            try: return ImageFont.truetype(p, sz)
            except Exception: pass
    try: return ImageFont.load_default(size=sz)
    except Exception: return ImageFont.load_default()

PALETTE = [((245, 245, 245), (25, 25, 25), (220, 65, 55)), ((28, 32, 44), (245, 245, 240), (80, 170, 250)), ((250, 225, 80), (20, 20, 20), (200, 50, 40)),
           ((46, 160, 90), (250, 250, 250), (250, 220, 60)), ((240, 240, 250), (30, 60, 140), (250, 160, 40)), ((70, 30, 90), (255, 235, 120), (255, 120, 180))]

def draw_layer(base_f32, fn, opacity=1.0):
    im = Image.fromarray((np.clip(base_f32, 0, 1) * 255).astype(np.uint8)).convert("RGBA")
    layer = Image.new("RGBA", (C.W, C.H), (0, 0, 0, 0)); d = ImageDraw.Draw(layer)
    fn(d, layer)
    if opacity < 0.999:
        a = layer.split()[3].point(lambda v: int(v * opacity)); layer.putalpha(a)
    out = Image.alpha_composite(im, layer).convert("RGB")
    return np.asarray(out).astype(np.float32) / 255.0

def _box(d, x0, y0, x1, y1, bg, outline, w=1, r=2):
    try: d.rounded_rectangle([x0, y0, x1, y1], radius=r, fill=bg + (255,), outline=outline + (255,), width=w)
    except Exception: d.rectangle([x0, y0, x1, y1], fill=bg + (255,), outline=outline + (255,), width=w)

def draw_event_s9(clip, event, rng, game_style=False):
    """clip: float32 [24,90,160,3] in 0..1 modified in place. onset=10."""
    onset = 10; T = len(clip)
    bg, fg, ac = rng.choice(PALETTE)
    if rng.random() < 0.5: bg, fg = fg, bg  # invert
    fs = rng.randint(10, 16) if game_style else rng.randint(7, 11)
    if game_style: fs = rng.randint(11, 17)
    jx = rng.randint(-4, 4); jy = rng.randint(-3, 3)
    opacity = rng.uniform(0.78, 1.0)
    font = get_font(fs)
    def put_text_center(d, cx, cy, text, fill):
        bb = d.textbbox((0, 0), text, font=font); tw, th = bb[2] - bb[0], bb[3] - bb[1]
        d.text((cx - tw / 2, cy - th / 2 - 1), text, font=font, fill=fill + (255,))
    if event == "notification":
        text = rng.choice(GAME_BANNERS if game_style else TEXTS_NOTIF)
        bw = max(46, int(len(text) * fs * 0.62) + 18) if not game_style else max(64, int(len(text) * fs * 0.62) + 22)
        x1 = C.W - 3 if rng.random() < 0.5 else 3 + bw; x0 = x1 - bw; y0 = 3 + max(0, jy); y1 = y0 + fs + 9
        x0 = max(2, min(C.W - bw - 2, x0 + jx)); x1 = x0 + bw; y0 = max(2, min(C.H - fs - 12, y0)); y1 = y0 + fs + 9
        def fn(d, _):
            _box(d, x0, y0, x1, y1, bg, ac, w=1, r=3)
            d.rectangle([x0 + 2, y0 + 2, x0 + 8, y1 - 2], fill=ac + (255,))
            if game_style: put_text_center(d, (x0 + x1) / 2 + 2, (y0 + y1) / 2, text, fg)
            else: d.text((x0 + 11, y0 + 3), text, font=font, fill=fg + (255,))
        f = lambda im: draw_layer(im, fn, opacity)
        rng_frames = range(onset, min(T, onset + rng.randint(4, 7)))
    elif event == "notif_left":
        text = rng.choice(GAME_BANNERS if game_style else ["ALERT", "NOTICE", "INFO", "WARNING", "SYSTEM", "注意"])
        bw = max(40, int(len(text) * fs * 0.62) + 20); x0 = 2 + max(0, jx); y0 = (C.H - fs - 14) // 2 if rng.random() < 0.25 else (2 + max(0, jy)); y0 = max(2, min(C.H - fs - 14, y0)); x1 = min(C.W - 2, x0 + bw); y1 = y0 + fs + 9
        def fn(d, _):
            _box(d, x0, y0, x1, y1, bg, ac, w=1, r=2); d.rectangle([x0 + 2, y0 + 2, x0 + 7, y1 - 2], fill=ac + (255,))
            if game_style: put_text_center(d, (x0 + x1) / 2 + 2, (y0 + y1) / 2, text, fg)
            else: d.text((x0 + 10, y0 + 3), text, font=font, fill=fg + (255,))
        f = lambda im: draw_layer(im, fn, opacity); rng_frames = range(onset, min(T, onset + rng.randint(4, 7)))
    elif event == "badge":
        text = rng.choice(TEXTS_BADGE); r = rng.randint(5, 8) if not game_style else rng.randint(7, 10)
        x0 = rng.choice([C.W - 3 - 2 * r, 3, C.W - 3 - 3 * r]); y0 = rng.choice([3 + max(0, jy), C.H - 3 - 2 * r, C.H // 2 - r])
        x0 = max(2, min(C.W - 2 * r - 2, x0)); y0 = max(2, min(C.H - 2 * r - 2, y0))
        def fn(d, _):
            d.ellipse([x0, y0, x0 + 2 * r, y0 + 2 * r], fill=ac + (255,), outline=(255, 255, 255, 255))
            if not game_style: put_text_center(d, x0 + r, y0 + r, text[:1], (255, 255, 255))
            else: put_text_center(d, x0 + r, y0 + r, text[:1], (255, 255, 255))
        f = lambda im: draw_layer(im, fn, opacity); rng_frames = range(onset, min(T, onset + rng.randint(4, 7)))
    elif event == "popup":
        text = rng.choice(GAME_BANNERS if game_style else TEXTS_POPUP)
        bw = max(34, int(len(text) * fs * 0.62) + 14); x0 = rng.randint(8, max(9, C.W - bw - 8)); y0 = rng.choice([max(2, 6 + jy), C.H - fs - 16, C.H // 2 - fs]); y1 = y0 + fs + 9; x1 = x0 + bw
        def fn(d, _):
            _box(d, x0, y0, x1, y1, bg, ac, w=2, r=3); put_text_center(d, (x0 + x1) / 2, (y0 + y1) / 2, text, fg)
        f = lambda im: draw_layer(im, fn, opacity); rng_frames = range(onset, min(T, onset + rng.randint(3, 6)))
    elif event in ("subtitle", "subtitle_change"):
        text = rng.choice(TEXTS_SUB); bw = C.W - 12; x0 = 6; y0 = C.H - fs - 12; x1 = C.W - 6; y1 = C.H - 3
        def fn(d, _):
            _box(d, x0, y0, x1, y1, (0, 0, 0) if rng.random() < 0.8 else bg, (0, 0, 0), w=0, r=1)
            d.text((x0 + 4, y0 + 2), text[:int((x1 - x0) / max(4, fs * 0.52))], font=font, fill=(255, 255, 255) if bg[0] < 128 else fg + (255,))
        f = lambda im: draw_layer(im, fn, 1.0); rng_frames = range(onset, T)
    elif event == "subtitle_change":
        pass
    elif event == "hud_change":
        lab0, lab1 = rng.choice([("HP 60", "HP 30"), ("MP 80", "MP 45"), ("ARMOR 50", "ARMOR 20"), ("LIFE 3", "LIFE 1")])
        barw = rng.randint(56, 96) if game_style else rng.randint(46, 74); x0 = rng.randint(3, 8) if rng.random() < 0.6 else C.W - barw - rng.randint(3, 8); y0 = rng.choice([3, 12, C.H - 12]) + (0 if jy >= 0 else -1); y0 = max(2, min(C.H - 14, y0))
        c1 = rng.choice([(60, 210, 80), (70, 150, 240), (250, 200, 50)]); c0 = (230, 60, 60) if rng.random() < 0.7 else (240, 140, 40)
        def fn_a(d, layer):
            _box(d, x0, y0, x0 + barw, y0 + 6, (48, 48, 54), (18, 18, 18), w=1, r=1); d.rectangle([x0 + 1, y0 + 1, x0 + int((barw - 2) * 0.62), y0 + 5], fill=c1 + (255,)); d.text((x0, y0 + 6), lab0, font=get_font(max(6, fs - 2)), fill=(250, 245, 80, 255))
        def fn_b(d, layer):
            _box(d, x0, y0, x0 + barw, y0 + 6, (48, 48, 54), (18, 18, 18), w=1, r=1); d.rectangle([x0 + 1, y0 + 1, x0 + int((barw - 2) * 0.27), y0 + 5], fill=c0 + (255,)); d.text((x0, y0 + 6), lab1, font=get_font(max(6, fs - 2)), fill=(250, 245, 80, 255))
        for t in range(max(0, onset - 3), onset): clip[t] = draw_layer(clip[t], fn_a, opacity)
        for t in range(onset, min(T, onset + rng.randint(5, 8))): clip[t] = draw_layer(clip[t], fn_b, opacity)
        return 10
    elif event == "hud_number":
        v0, v1 = rng.choice([("120", "130"), ("SCORE 120", "SCORE 130"), ("+100", "+130"), ("1200", "1250"), ("HP 100", "HP 70")])
        use_text = rng.random() < 0.4; x0 = rng.randint(3, 10) if rng.random() < 0.6 else C.W - 52; y0 = rng.choice([3, C.H - 14]); y0 = max(2, y0 + max(0, jy) // 2)
        def fn_a(d, layer):
            if use_text: _box(d, x0, y0, x0 + 46, y0 + 11, bg, fg, w=1, r=2)
            d.text((x0 + 3, y0 + 1), v0, font=get_font(max(7, fs - 1)), fill=(fg if use_text else (255, 240, 90)) + (255,))
        def fn_b(d, layer):
            if use_text: _box(d, x0, y0, x0 + 50, y0 + 11, bg, fg, w=1, r=2)
            d.text((x0 + 3, y0 + 1), v1, font=get_font(max(7, fs - 1)), fill=(fg if use_text else (255, 240, 90)) + (255,))
        for t in range(0, onset): clip[t] = draw_layer(clip[t], fn_a, opacity)
        for t in range(onset, min(T, onset + rng.randint(6, 9))): clip[t] = draw_layer(clip[t], fn_b, opacity)
        return 10
    elif event == "pan":
        dx = rng.choice([-1, 1]) * rng.uniform(4.5, 7.5); dy = rng.choice([0, 0, 1, -1]) * rng.uniform(0.5, 1.5)
        for t in range(onset, min(T, onset + rng.randint(6, 8))):
            k = (t - onset + 1) * 0.7; clip[t] = S8.tr_shift(clip[t], dx * k, dy * k)
        return 10
    elif event == "zoom":
        step = rng.choice([1, -1]) * rng.uniform(0.018, 0.032)
        for t in range(onset, min(T, onset + rng.randint(6, 8))):
            z = 1.0 + step * (t - onset + 1); clip[t] = S8.tr_zoom(clip[t], z if z > 0.85 else 0.85)
        return 10
    elif event == "scroll":
        dy = rng.choice([-1, 1]) * rng.uniform(4.5, 7.5)
        for t in range(onset, min(T, onset + rng.randint(6, 8))):
            k = (t - onset + 1) * 0.7; clip[t] = S8.tr_shift(clip[t], 0, dy * k)
        return 10
    elif event == "flash":
        add = rng.uniform(0.12, 0.35); dur = rng.randint(1, 3)
        for t in range(onset, min(T, onset + dur)): clip[t] = np.clip(clip[t] * (1 - add) + add, 0, 1)
        return 10
    elif event == "fade":
        step = rng.uniform(0.1, 0.2); dur = rng.randint(4, 7)
        for t in range(onset, min(T, onset + dur)): clip[t] = clip[t] * max(0.1, 1.0 - step * (t - onset + 1))
        return 10
    elif event == "blur":
        ksize = rng.choice([5, 7, 9])
        for t in range(onset, min(T, onset + rng.randint(4, 7))): clip[t] = cv2.GaussianBlur(clip[t], (ksize, ksize), 0)
        return 10
    elif event == "wipe":
        width = rng.randint(14, 30); col = rng.uniform(0.72, 0.95); right = rng.random() < 0.5; dur = rng.randint(4, 7)
        for j, t in enumerate(range(onset, min(T, onset + dur))):
            x = int((j + 1) * C.W / max(1, dur)); c = clip[t].copy()
            if right: x = C.W - x
            x0 = max(0, x - width // 2); x1 = min(C.W, x + width // 2); c[:, x0:x1] = col; clip[t] = c
        return 10
    elif event == "cut":
        alt_shift = rng.randint(0, 6)
        for t in range(onset, min(T, onset + rng.randint(4, 7))):
            if GLOBAL_ALT_CACHE is not None and len(GLOBAL_ALT_CACHE) > 0:
                idx = (t - onset + alt_shift) % len(GLOBAL_ALT_CACHE)
                clip[t] = GLOBAL_ALT_CACHE[idx].astype(np.float32) / 255.0
        return 10
    elif event == "natural":
        return 10
    for t in rng_frames: clip[t] = f(clip[t])
    return 10

GLOBAL_ALT_CACHE = None  # set during generation to alt film frames for 'cut'

# ---------------- corruptions ----------------
def corrupt_clip(clip_u8, kinds, rng):
    x = clip_u8.copy()
    for kind in kinds:
        if kind == "jpeg":
            q = int(rng.choice([25, 30, 40])); out = []
            for fr in x:
                ok, enc = cv2.imencode(".jpg", fr, [int(cv2.IMWRITE_JPEG_QUALITY), q]); out.append(cv2.imdecode(enc, cv2.IMREAD_COLOR)[:, :, ::-1])
            x = np.stack(out).astype(np.uint8)
        elif kind == "blur":
            sig = rng.uniform(0.6, 1.1); x = np.stack([cv2.GaussianBlur(f, (3, 3), sig) for f in x]).astype(np.uint8)
        elif kind == "dark":
            m = rng.uniform(0.55, 0.78); x = np.clip(x.astype(np.float32) * m, 0, 255).astype(np.uint8)
        elif kind == "noise":
            s = rng.uniform(4, 9); nrng = np.random.RandomState(rng.randint(0, 10**9)); x = np.clip(x.astype(np.float32) + nrng.normal(0, s, x.shape), 0, 255).astype(np.uint8)
        elif kind == "downsample":
            f = rng.uniform(0.55, 0.75); out = []
            for fr in x:
                sm = cv2.resize(fr, (max(16, int(C.W * f)), max(9, int(C.H * f))), interpolation=cv2.INTER_AREA); out.append(cv2.resize(sm, (C.W, C.H), interpolation=cv2.INTER_LINEAR))
            x = np.stack(out).astype(np.uint8)
    return x

def make_clip_dispatch(base, alt, start, event, style, rng, game_style=False):
    global GLOBAL_ALT_CACHE
    if style == "s8":
        return S8.make_clip_s8(base, alt, start, event)
    clip_f = base[start:start + 24].astype(np.float32) / 255.0
    if len(clip_f) < 24:
        clip_f = np.concatenate([clip_f, np.repeat(clip_f[-1:], 24 - len(clip_f), axis=0)], 0) if len(clip_f) else np.zeros((24, C.H, C.W, 3), np.float32)
    GLOBAL_ALT_CACHE = alt
    if event == "cut" and alt is not None:
        if len(alt) >= start + 80: alt_win = alt[start + 50:start + 80]
        else: alt_win = alt
        GLOBAL_ALT_CACHE = alt_win
    else:
        GLOBAL_ALT_CACHE = alt
    draw_event_s9(clip_f, event, rng, game_style=game_style)
    return (np.clip(clip_f, 0, 1) * 255).astype(np.uint8), 10

# ---------------- model defs ----------------
class S9EventCNN(nn.Module):
    def __init__(self, in_ch=7, base=24):
        super().__init__()
        def blk(i, o, stride=2, k=3):
            return nn.Sequential(nn.Conv2d(i, o, k, stride, k // 2), nn.BatchNorm2d(o), nn.ReLU(inplace=True),
                                 nn.Conv2d(o, o, 3, 1, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(blk(in_ch, base, 2), blk(base, base * 2, 2), blk(base * 2, 64, 2), blk(64, 96, 2), blk(96, 96, 1))
        self.head = nn.Sequential(nn.Linear(96 * 6 + 96 + 96, 96), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(96, 1))
    def forward(self, x):
        h = self.f(x)  # B,C,6,10
        B, C_, Hh, Ww = h.shape
        grid = F.adaptive_avg_pool2d(h, (2, 3)).flatten(1)
        mx = F.adaptive_max_pool2d(h, 1).flatten(1); av = F.adaptive_avg_pool2d(h, 1).flatten(1)
        return self.head(torch.cat([grid, mx, av], 1)).squeeze(-1)

def build_model(kind):
    if kind == "s9cnn":
        return S9EventCNN(7, 24)
    if kind == "mobilenet":
        from torchvision import models
        m = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1)
        old = m.features[0][0]
        new = nn.Conv2d(4, old.out_channels, 3, 2, 1, bias=old.bias is not None)
        with torch.no_grad():
            new.weight[:, :3] = old.weight; new.weight[:, 3:] = old.weight.mean(1, keepdim=True) * 0.1
            if old.bias is not None: new.bias.copy_(old.bias)
        m.features[0][0] = new; m.classifier[-1] = nn.Linear(m.classifier[-1].in_features, 1)
        return m
    raise ValueError(kind)

def input_from_frames(cur_u8, prev_u8, kind):
    """cur_u8/prev_u8 float tensors [B,3,H,W] in 0..1 (already .float()/255)."""
    diff = (cur_u8 - prev_u8).abs().mean(1, keepdim=True)
    if kind == "mobilenet":
        return torch.cat([cur_u8, diff], 1)
    return torch.cat([cur_u8, prev_u8, diff], 1)

# ---------------- data loading ----------------
C.log("loading films (2fps 160x90)")
FILMS_TRAIN = ["bbb", "tos", "ed"]; FILMS_VAL = ["spring", "cosmos", "spritefright", "agent327"]; FILMS_IND = ["sintel"]
FILMS_DOM = [k for k in ["night", "hgf"] if C.find_media(k) is not None]
C.log(f"domain test films available: {FILMS_DOM}")
film_frames = {}
for k in FILMS_TRAIN + FILMS_VAL + FILMS_IND:
    p = C.find_media(k); assert p is not None, k
    film_frames[k] = C.frames_ffmpeg(p); C.log(f"film {k}: {film_frames[k].shape}")

def choose_starts(n, n_starts, rng):
    cand = list(range(8, max(9, n - 30)))
    if len(cand) <= n_starts: return cand
    return sorted(rng.sample(cand, n_starts))

def build_split(films_list, n_starts_map, style, seed, corrupt_p=0.0, window_films=None, game_style=False):
    rng = random.Random(seed)
    clips = []; meta = []
    for k in films_list:
        if k in film_frames:
            fr = film_frames[k]; starts = choose_starts(len(fr), n_starts_map[k], rng)
            for st in starts:
                alt_key = {"bbb": "tos", "tos": "bbb", "ed": "tos", "spring": "cosmos", "cosmos": "spring", "spritefright": "agent327", "agent327": "spritefright", "sintel": "spring"}.get(k)
                alt = film_frames.get(alt_key) if alt_key in film_frames else fr
                for ev in ALL_EVENTS:
                    r = rng.randint(0, 10**9)
                    clip, onset = make_clip_dispatch(fr, alt, st, ev, style, random.Random(r), game_style=game_style)
                    if corrupt_p > 0 and rng.random() < corrupt_p:
                        kinds = rng.sample(["jpeg", "blur", "dark", "noise", "downsample"], rng.choice([1, 1, 2]))
                        clip = corrupt_clip(clip, kinds, rng)
                    clips.append(clip); meta.append({"film": k, "start": int(st), "event": ev, "style": style, "game_style": game_style, "split": "clip"})
        elif window_films and k in window_films:
            # window_films[k] = list of (start_s, alt_start_s)
            p = C.find_media(k)
            for (ts, tas) in window_films[k]:
                base = C.frames_clip(p, ts, 24); alt = C.frames_clip(p, tas, 24)
                for ev in ALL_EVENTS:
                    r = rng.randint(0, 10**9)
                    alt_long = np.concatenate([base, base, alt, alt, alt], 0)
                    clip, onset = make_clip_dispatch(base, alt_long, 0, ev, style, random.Random(r), game_style=game_style)
                    clips.append(clip); meta.append({"film": k, "start": round(ts, 2), "event": ev, "style": style, "game_style": game_style, "split": "window"})
    return np.stack(clips).astype(np.uint8), meta

C.log("building train/val/test clip sets")
tr_s8, mt_s8 = build_split(FILMS_TRAIN, {"bbb": 8, "tos": 8, "ed": 6}, style="s8", seed=911, corrupt_p=0.0)
tr_s9, mt_s9 = build_split(FILMS_TRAIN, {"bbb": 12, "tos": 12, "ed": 9}, style="s9", seed=912, corrupt_p=0.45)
train_u8 = np.concatenate([tr_s8, tr_s9], 0); train_meta = mt_s8 + mt_s9
del tr_s8, tr_s9
C.log(f"train clips {train_u8.shape}")
val_u8, val_meta = build_split(FILMS_VAL, {k: 7 for k in FILMS_VAL}, style="s9", seed=913)
val_s8_u8, val_s8_meta = build_split(FILMS_VAL, {k: 4 for k in FILMS_VAL}, style="s8", seed=914)
val_u8 = np.concatenate([val_u8, val_s8_u8], 0); val_meta = val_meta + val_s8_meta
del val_s8_u8
C.log(f"val clips {val_u8.shape}")
SINTEL_STARTS = {"sintel": 12}
test_sintel_s8, mt_ss8 = build_split(FILMS_IND, SINTEL_STARTS, style="s8", seed=915)
test_sintel_s9, mt_ss9 = build_split(FILMS_IND, SINTEL_STARTS, style="s9", seed=916)
test_sintel_hard, mt_sh = build_split(FILMS_IND, SINTEL_STARTS, style="s9", seed=917, corrupt_p=1.0)
rngw = random.Random(918); win = {k: [] for k in FILMS_DOM}
for k in FILMS_DOM:
    dur = C.ffprobe_dur(C.find_media(k)); ts_list = sorted(rngw.uniform(30, max(60, dur - 170)) for _ in range(7))
    win[k] = [(round(t, 1), round(min(dur - 30, t + 15), 1)) for t in ts_list]
if FILMS_DOM:
    test_dom_s8, mt_ds8 = build_split([], {}, style="s8", seed=919, window_films=win)
    test_dom_s9, mt_ds9 = build_split([], {}, style="s9", seed=920, window_films=win)
else:
    test_dom_s8 = np.zeros((0, 24, C.H, C.W, 3), dtype=np.uint8); mt_ds8 = []; test_dom_s9 = test_dom_s8; mt_ds9 = []
C.log(f"test clips sintel s8/s9/hard {len(test_sintel_s8)}/{len(test_sintel_s9)}/{len(test_sintel_hard)}, domain s8/s9 {len(test_dom_s8)}/{len(test_dom_s9)}")
# save compact teacher-eval subset (first 3 starts x 17 = 51 clips from sintel s9 + s8) for Phase-2 teacher evaluation
sub_idx = [i for i, m in enumerate(mt_ss9) if m["start"] in sorted({m2["start"] for m2 in mt_ss9})[:6]]
np.savez_compressed(C.WORK / "s9_teacher_visual_subset.npz", frames=test_sintel_s9[sub_idx], meta=json.dumps([mt_ss9[i] for i in sub_idx]))
val_starts = {}
for m in val_meta:
    if m["style"] == "s9": val_starts.setdefault(m["film"], set()).add(m["start"])
chosen_v = {(film, sorted(st)[0]) for film, st in val_starts.items()}
val_sub_idx = [i for i, m in enumerate(val_meta) if m["style"] == "s9" and (m["film"], m["start"]) in chosen_v]
np.savez_compressed(C.WORK / "s9_teacher_visual_val.npz", frames=val_u8[val_sub_idx], meta=json.dumps([val_meta[i] for i in val_sub_idx]))
C.log(f"saved teacher subset test {len(sub_idx)} val {len(val_sub_idx)} clips")

def labels_weights(meta):
    N = len(meta); y = np.zeros((N, 24), dtype=np.float32); w = np.ones((N, 24), dtype=np.float32)
    for i, m in enumerate(meta):
        ev = m["event"]
        if ev in IMPORTANT:
            L = min(24 - 10, max(3, EVENT_WINDOW[ev])); y[i, 10:10 + L] = 1.0; w[i, :] = 1.0; w[i, 10:10 + L] = 3.0
        else:
            w[i, :] = 1.2 if ev != "natural" else 0.8
    return y, w
train_y, train_w = labels_weights(train_meta)

# natural film negatives (train films)
rngN = np.random.RandomState(921); nat_pairs = []
for k in FILMS_TRAIN:
    fr = film_frames[k]; n_fr = len(fr)
    idxs = rngN.randint(1, n_fr - 1, size=4000)
    for i in idxs: nat_pairs.append((fr[i - 1], fr[i]))
nat_u8 = np.stack([np.stack([a, b]) for a, b in nat_pairs]).astype(np.uint8)  # [N,2,3,H,W]
C.log(f"natural train pairs {nat_u8.shape}")

# ---------------- evaluation helpers ----------------
@torch.no_grad()
def predict_clips(model, clips_u8, kind, bs=64):
    model.eval(); N = len(clips_u8); out = np.zeros((N, 24), np.float32)
    for i in range(0, N, bs):
        cb = torch.from_numpy(clips_u8[i:i + bs]).to(device).permute(0, 1, 4, 2, 3).float() / 255.0  # B,T,3,H,W
        B, T = cb.shape[:2]
        prev = torch.cat([cb[:, :1], cb[:, :-1]], 1)
        flat_c = cb.reshape(B * T, 3, C.H, C.W); flat_p = prev.reshape(B * T, 3, C.H, C.W)
        probs = []
        for j in range(0, B * T, 512):
            xin = input_from_frames(flat_c[j:j + 512], flat_p[j:j + 512], kind)
            probs.append(torch.sigmoid(model(xin)).float().cpu().numpy())
        out[i:i + bs] = np.concatenate(probs).reshape(B, T)
    return out

def postprocess(pr, mode):
    pr = np.asarray(pr, dtype=np.float32)
    if mode == "raw": return pr
    if mode == "max2":
        out = pr.copy(); out[:, 1:] = np.maximum(pr[:, 1:], 0.6 * pr[:, :-1] + 0.4 * pr[:, 1:]); return out
    if mode == "ema3":
        out = pr.copy(); out[:, 1:] = np.maximum(out[:, 1:], 0.5 * pr[:, 1:] + 0.5 * pr[:, :-1]); out[:, 2:] = np.maximum(out[:, 2:], 0.34 * pr[:, 2:] + 0.33 * pr[:, 1:-1] + 0.33 * pr[:, :-2]); return out
    return pr

def probs_by_event(pr, meta, imp=True, ben=False):
    d = {ev: [] for ev in ALL_EVENTS}
    for p, m in zip(pr, meta): d[m["event"]].append(p)
    return d

def tune_threshold(pr, meta):
    best = None
    for mode in ["raw", "max2", "ema3"]:
        pm = postprocess(pr, mode); pb = probs_by_event(pm, meta)
        for th in np.linspace(0.05, 0.95, 37):
            cm = C.clip_metrics(pb, float(th), IMPORTANT, BENIGN); s = cm["summary"]
            R = s["important_macro_recall"]; P = s["event_precision"]; F1 = 2 * P * R / max(1e-9, P + R)
            cand = {"threshold": round(float(th), 4), "post": mode, "val_f1": round(float(F1), 4), "val_recall": R, "val_precision": P, "val_benign_trigger": s["benign_macro_trigger_rate"], "val_recall_at3": s["important_macro_recall_at3"]}
            if best is None or cand["val_f1"] > best["val_f1"]: best = cand
    return best

def eval_set(model, kind, clips_u8, meta, thr, post):
    pr = postprocess(predict_clips(model, clips_u8, kind), post)
    pb = probs_by_event(pr, meta); cm = C.clip_metrics(pb, float(thr), IMPORTANT, BENIGN)
    return {"summary": cm["summary"], "important": cm["important"], "benign": cm["benign"]}, pr

# ---------------- training ----------------
def train_s9(kind="s9cnn", epochs=8, bs=256, lr=2e-3, seed=930, init_state=None, extra_neg_u8=None, extra_neg_w=1.0, distill=None, distill_w=0.0, tag="base"):
    C.seed_all(seed); torch.manual_seed(seed)
    model = build_model(kind).to(device)
    if init_state is not None: model.load_state_dict(init_state)
    opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
    N = len(train_u8); n_steps = (N * 24 + 8000) // bs + 1
    sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=max(1, n_steps * epochs))
    # sample list: (clip_idx, t) all frames + natural pairs
    samples = [(i, t) for i in range(N) for t in range(24)]
    n_nat = len(nat_u8); samples += [("nat", i) for i in range(n_nat)]
    if extra_neg_u8 is not None:
        n_ex = len(extra_neg_u8); samples += [("ex", i) for i in range(n_ex)]
    rng = np.random.RandomState(seed); t0 = time.time()
    for ep in range(epochs):
        model.train(); rng.shuffle(samples); tot_loss = 0.0; nb = 0
        for i in range(0, len(samples), bs):
            batch = samples[i:i + bs]
            cur_list = []; prev_list = []; yb = []; wb = []; db = []
            for s in batch:
                if s[0] == "nat":
                    a = nat_u8[s[1]]; prev_list.append(a[0]); cur_list.append(a[1]); yb.append(0.0); wb.append(0.8); db.append(-1)
                elif s[0] == "ex":
                    a = extra_neg_u8[s[1]]; prev_list.append(a[0]); cur_list.append(a[1]); yb.append(0.0); wb.append(extra_neg_w); db.append(-1)
                else:
                    ci, t = s
                    cur_list.append(train_u8[ci, t]); prev_list.append(train_u8[ci, t - 1] if t > 0 else train_u8[ci, 0]); yb.append(float(train_y[ci, t])); wb.append(float(train_w[ci, t]))
                    db.append(int(round(train_w[ci, t] * 1000)) if distill_w > 0 and train_y[ci, t] < 0.5 else -1)
            cur_t = torch.from_numpy(np.stack(cur_list)).to(device, non_blocking=True).permute(0, 3, 1, 2).float() / 255.0
            prev_t = torch.from_numpy(np.stack(prev_list)).to(device, non_blocking=True).permute(0, 3, 1, 2).float() / 255.0
            xin = input_from_frames(cur_t, prev_t, kind)
            yt = torch.tensor(yb, dtype=torch.float32, device=device); wt = torch.tensor(wb, dtype=torch.float32, device=device)
            opt.zero_grad(); logits = model(xin)
            if logits.ndim > 1: logits = logits.squeeze(-1)
            loss = (F.binary_cross_entropy_with_logits(logits, yt, reduction="none") * wt).mean()
            if distill is not None and distill_w > 0:
                mask = torch.tensor([d >= 0 for d in db], dtype=torch.bool, device=device)
                if mask.any():
                    dvals = torch.tensor([max(d, 0) / 1000.0 for d in db], dtype=torch.float32, device=device)
                    tgt = distill(dvals) if callable(distill) else dvals
                    loss = loss + distill_w * (((torch.sigmoid(logits) - tgt) ** 2) * mask.float()).sum() / mask.float().sum().clamp_min(1.0)
            loss.backward(); opt.step(); sched.step(); tot_loss += float(loss); nb += 1
        C.log(f"[{tag}] epoch {ep+1}/{epochs} loss {tot_loss / max(1, nb):.4f} elapsed {time.time() - t0:.0f}s")
    model.eval()
    return model

# ---------------- Stage-8 baselines ----------------
C.log("evaluating Stage-8 frozen baselines")
def cnn_in_from_clips(clips_u8):
    N = len(clips_u8); res = np.zeros((N, 24, 4, S8.CNN_H, S8.CNN_W), dtype=np.uint8)
    for i in range(N):
        cl = clips_u8[i]
        for t in range(1, 24): res[i, t] = S8.cnn_input_pair(cl[t - 1], cl[t])
    return res

def load_s8_cnn():
    ck = torch.load(C.INPUTS / "weights_baseline_s8" / "s8_vis_cnn.pt", map_location="cpu", weights_only=False)
    m = S8.FrameCNN(); m.load_state_dict(ck["state_dict"]); return m.to(device).eval()
s8cnn = load_s8_cnn()
@torch.no_grad()
def s8cnn_probs(clips_u8, bs=128):
    N = len(clips_u8); out = np.zeros((N, 24), np.float32)
    for i in range(0, N, bs):
        cin = cnn_in_from_clips(clips_u8[i:i + bs])  # B,24,4,54,96
        B = len(cin); flat = torch.from_numpy(cin.reshape(B * 24, 4, S8.CNN_H, S8.CNN_W)).to(device).float() / 255.0
        pr = torch.sigmoid(s8cnn(flat)).cpu().numpy().reshape(B, 24); out[i:i + B] = pr
        C.log(f"s8cnn probs {i + B}/{N}")
    return out

# HGB8 baseline on sintel s8 subset (full precision X8)
def hgb8_probs(clips_u8, meta, max_clips=None):
    hgb = pickle.load(open(C.INPUTS / "weights_baseline_s8" / "s8_vis_hgb.pkl", "rb"))
    embedder = S8.make_embedder(device)
    n = len(clips_u8) if max_clips is None else min(max_clips, len(clips_u8))
    out = np.zeros((n, 24), np.float32); t0 = time.time()
    for i in range(n):
        cl = clips_u8[i]; embs = embedder(cl); X7, X8, cn = S8.extract_all(cl, embs)
        out[i] = hgb.predict_proba(X8)[:, 1]
        if (i + 1) % 25 == 0: C.log(f"hgb8 {i + 1}/{n} elapsed {time.time() - t0:.0f}s")
    return out

baseline = {}
# S8-CNN on test sets (and val for calibration of our threshold? use its own Stage-8 threshold .38 known; also tune on val for fair comparison)
pr_val_s8 = s8cnn_probs(val_u8); tb_s8 = tune_threshold(pr_val_s8, val_meta)
baseline["s8_cnn"] = {"val_tuned": tb_s8, "threshold": tb_s8["threshold"], "post": tb_s8["post"]}
s8_preds_sintel = {}
_sets = [("sintel_s8", test_sintel_s8, mt_ss8), ("sintel_s9", test_sintel_s9, mt_ss9), ("sintel_hard", test_sintel_hard, mt_sh)] + ([("domain_s8", test_dom_s8, mt_ds8), ("domain_s9", test_dom_s9, mt_ds9)] if FILMS_DOM else [])
for name, cl, mt in _sets:
    rawp = s8cnn_probs(cl)
    if name == "sintel_s8": s8_preds_sintel["s8_cnn"] = rawp
    prm = postprocess(rawp, tb_s8["post"]); pb = probs_by_event(prm, mt); cm = C.clip_metrics(pb, tb_s8["threshold"], IMPORTANT, BENIGN)
    res = {"summary": cm["summary"], "important": cm["important"], "benign": cm["benign"]}
    baseline["s8_cnn"][name] = res
    C.log(f"S8-CNN {name}: R {res['summary']['important_macro_recall']} P {res['summary']['event_precision']} benign {res['summary']['benign_macro_trigger_rate']}")
# HGB8 on Sintel S8 (204 clips) for direct comparison (Stage-8 threshold .38, also tuned)
pr_hgb = hgb8_probs(test_sintel_s8, mt_ss8)
hgb = pickle.load(open(C.INPUTS / "weights_baseline_s8" / "s8_vis_hgb.pkl", "rb"))
for th in [0.38]:
    pb = probs_by_event(pr_hgb, mt_ss8); cm = C.clip_metrics(pb, th, IMPORTANT, BENIGN)
    baseline["s8_hgb8"] = {"threshold": th, "post": "raw", "sintel_s8": {"summary": cm["summary"], "important": cm["important"], "benign": cm["benign"]}}
    C.log(f"HGB8 sintel_s8 @.38: R {cm['summary']['important_macro_recall']} P {cm['summary']['event_precision']}")
# S8-CNN .38 fixed (Stage-8 threshold) also record
pb = probs_by_event(s8cnn_probs(test_sintel_s8), mt_ss8); cmf = C.clip_metrics(pb, 0.38, IMPORTANT, BENIGN)
baseline["s8_cnn"]["sintel_s8_thr0.38"] = cmf["summary"]
C.sj(OUT3 / "visual_s9_baselines.json", baseline)

# ---------------- train S9-CNN-v2 base ----------------
C.log("training S9-CNN-v2 base")
m_cnn = train_s9("s9cnn", epochs=8, lr=2e-3, seed=931, tag="s9cnn_base")
torch.save({"state_dict": m_cnn.state_dict(), "arch": "S9EventCNN", "in_ch": 7, "base": 24, "n_params": C.param_count(m_cnn)}, OUT3 / "s9_vis_cnn.pt")
pr_val_cnn = predict_clips(m_cnn, val_u8, "s9cnn"); tb_cnn = tune_threshold(pr_val_cnn, val_meta)
C.log(f"S9-CNN val tuned {tb_cnn} params {C.param_count(m_cnn)}")

# ---------------- hard negative mining variant ----------------
C.log("hard-negative mining: selecting top train false positives")
# score benign/natural train samples with base model
pr_tr_ben = predict_clips(m_cnn, train_u8[[i for i, m in enumerate(train_meta) if m["event"] not in IMPORTANT]], "s9cnn")
ben_meta = [m for m in train_meta if m["event"] not in IMPORTANT]
ben_clips_idx = [i for i, m in enumerate(train_meta) if m["event"] not in IMPORTANT]
hn_u8 = []
# collect top (clip, frame) pairs from benign clips + natural pairs
cand = []
for bi, (p, m) in enumerate(zip(pr_tr_ben, ben_meta)):
    ci = ben_clips_idx[bi]
    for t in range(10, 17):
        cand.append((float(p[t]), ci, t))
cand.sort(reverse=True)
for score, ci, t in cand[:4000]:
    hn_u8.append(np.stack([train_u8[ci, t - 1], train_u8[ci, t]]))
# natural pairs scored by quick sampling of 4000 pairs
nat_score = []
for i in range(0, min(len(nat_u8), 8000), 2):
    a = nat_u8[i]; ct = torch.from_numpy(a[1:2]).to(device).permute(0, 3, 1, 2).float() / 255.0; pt = torch.from_numpy(a[0:1]).to(device).permute(0, 3, 1, 2).float() / 255.0
    with torch.no_grad(): s = torch.sigmoid(m_cnn(input_from_frames(ct, pt, "s9cnn"))).item()
    nat_score.append((s, i))
nat_score.sort(reverse=True)
for s, i in nat_score[:3000]: hn_u8.append(nat_u8[i])
hn_u8 = np.stack(hn_u8).astype(np.uint8)
C.log(f"hard negative pairs {hn_u8.shape}")
m_cnn_hn = train_s9("s9cnn", epochs=4, lr=1e-3, seed=932, init_state=m_cnn.state_dict(), extra_neg_u8=hn_u8, extra_neg_w=2.0, tag="s9cnn_hn")
torch.save({"state_dict": m_cnn_hn.state_dict(), "arch": "S9EventCNN", "in_ch": 7, "base": 24, "n_params": C.param_count(m_cnn_hn), "hard_negative_mining": True}, OUT3 / "s9_vis_cnn_hn.pt")
pr_val_hn = predict_clips(m_cnn_hn, val_u8, "s9cnn"); tb_hn = tune_threshold(pr_val_hn, val_meta); C.log(f"S9-CNN-HN val tuned {tb_hn}")

# ---------------- pretrained MobileNetV3-small variant ----------------
C.log("training S9-MobileNet (ImageNet MobileNetV3-small, 4ch input)")
m_mb = train_s9("mobilenet", epochs=5, lr=1e-3, seed=933, tag="s9mobilenet")
torch.save({"state_dict": m_mb.state_dict(), "arch": "mobilenet_v3_small_4ch", "n_params": C.param_count(m_mb)}, OUT3 / "s9_vis_mobilenet.pt")
pr_val_mb = predict_clips(m_mb, val_u8, "mobilenet"); tb_mb = tune_threshold(pr_val_mb, val_meta); C.log(f"S9-MobileNet val tuned {tb_mb} params {C.param_count(m_mb)}")

# ---------------- partial distillation from DINOv2-small change score ----------------
C.log("DINOv2-small teacher embeddings for partial distillation")
from transformers import Dinov2Model
dino = Dinov2Model.from_pretrained("facebook/dinov2-small").to(device).eval()
for p in dino.parameters(): p.requires_grad_(False)
mean = torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]; std = torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
@torch.no_grad()
def dino_embs(u8, bs=128):
    outs = []
    for i in range(0, len(u8), bs):
        x = torch.from_numpy(u8[i:i + bs]).to(device).permute(0, 3, 1, 2).float() / 255.0
        x = F.interpolate(x, size=(224, 224), mode="bilinear", align_corners=False)
        x = (x - mean) / std
        o = dino(pixel_values=x).last_hidden_state[:, 0]; outs.append(F.normalize(o.float(), dim=-1).cpu().numpy())
    return np.concatenate(outs, 0) if outs else np.zeros((0, 384), np.float32)
# compute change score on sampled natural pairs (6000) + benign train clips' window frames (subsample ~6000)
rngD = np.random.RandomState(934)
nat_idx = rngD.choice(len(nat_u8), size=min(6000, len(nat_u8)), replace=False); nat_sub = nat_u8[nat_idx]
# flatten pairs as [prev, cur] for embeddings
flat = nat_sub.reshape(-1, C.H, C.W, 3); embs = dino_embs(flat).reshape(len(nat_sub), 2, -1)
scores_nat = 1.0 - (embs[:, 0] * embs[:, 1]).sum(1)
med = float(np.median(scores_nat)); q95 = float(np.percentile(scores_nat, 95)); scale = max(1e-4, q95 - med)
def teacher_soft(x): return torch.sigmoid((x - (med + 1.5 * scale)) / (0.6 * scale + 1e-6)) * 0.5
C.log(f"DINOv2 natural change score median {med:.4f} q95 {q95:.4f}")
# store teacher scores for natural pairs in dict indexed by nat index via dense array (only nat_sub; align extra with nat_u8 indices)
dino_scores_full = np.zeros(len(nat_u8), np.float32); dino_scores_full[nat_idx] = np.clip((scores_nat - med) / (q95 - med + 1e-6), 0, 2.0)
# distill: continue training from base with teacher soft targets on natural negatives (db encodes nat index later via override below)
# train_s9's distill receives dvals = w*1000/1000 = w; for natural frames train_w=0.8 -> need map index -> teacher score; simpler pass custom training loop below reusing train_s9 by pre-encoding distill values via train_w hack is messy -> implement short custom loop:
def train_distill(model, epochs=4, bs=256, lr=8e-4, seed=935, lam=0.6):
    C.seed_all(seed); opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
    # build sample list: clips frames + nat frames with index; negative-only teacher target
    samples = [(i, t) for i in range(len(train_u8)) for t in range(24)] + [("nat", i) for i in range(len(nat_u8))]
    rng = np.random.RandomState(seed); t0 = time.time()
    for ep in range(epochs):
        model.train(); rng.shuffle(samples); tl = 0.0; nb = 0
        for i in range(0, len(samples), bs):
            batch = samples[i:i + bs]; cl = []; pl = []; yb = []; wb = []; tb = []; tm = []
            for s in batch:
                if s[0] == "nat":
                    a = nat_u8[s[1]]; pl.append(a[0]); cl.append(a[1]); yb.append(0.0); wb.append(0.8); tb.append(float(dino_scores_full[s[1]])); tm.append(1)
                else:
                    ci, t = s; cl.append(train_u8[ci, t]); pl.append(train_u8[ci, t - 1] if t > 0 else train_u8[ci, 0]); yb.append(float(train_y[ci, t])); wb.append(float(train_w[ci, t])); tb.append(0.0); tm.append(0)
            ct = torch.from_numpy(np.stack(cl)).to(device).permute(0, 3, 1, 2).float() / 255.0; pt = torch.from_numpy(np.stack(pl)).to(device).permute(0, 3, 1, 2).float() / 255.0
            xin = input_from_frames(ct, pt, "s9cnn")
            yt = torch.tensor(yb, dtype=torch.float32, device=device); wt = torch.tensor(wb, dtype=torch.float32, device=device)
            opt.zero_grad(); lg = model(xin)
            loss = (F.binary_cross_entropy_with_logits(lg, yt, reduction="none") * wt).mean()
            mt = torch.tensor(tm, dtype=torch.bool, device=device)
            if mt.any():
                tsoft = teacher_soft(torch.tensor(tb, dtype=torch.float32, device=device))
                loss = loss + lam * (((torch.sigmoid(lg) - tsoft) ** 2) * mt.float()).sum() / mt.float().sum().clamp_min(1.0)
            loss.backward(); opt.step(); tl += float(loss); nb += 1
        C.log(f"[distill] epoch {ep+1}/{epochs} loss {tl / max(1, nb):.4f} elapsed {time.time() - t0:.0f}s")
    return model
m_dist = build_model("s9cnn").to(device); m_dist.load_state_dict(m_cnn.state_dict())
m_dist = train_distill(m_dist, epochs=4)
torch.save({"state_dict": m_dist.state_dict(), "arch": "S9EventCNN", "in_ch": 7, "base": 24, "n_params": C.param_count(m_dist), "partial_distill": "dinov2_small_change_soft_on_negatives"}, OUT3 / "s9_vis_cnn_distill.pt")
pr_val_dist = predict_clips(m_dist, val_u8, "s9cnn"); tb_dist = tune_threshold(pr_val_dist, val_meta); C.log(f"S9-CNN-Distill val tuned {tb_dist}")

# free DINO
del dino; torch.cuda.empty_cache()

# ---------------- evaluate all models ----------------
models = [("s9_cnn", m_cnn, "s9cnn", tb_cnn), ("s9_cnn_hn", m_cnn_hn, "s9cnn", tb_hn), ("s9_mobilenet", m_mb, "mobilenet", tb_mb), ("s9_cnn_distill", m_dist, "s9cnn", tb_dist)]
res = {"schema": "engawa-stage9-visual-v1", "dataset": {"train_clips": int(len(train_u8)), "val_clips": int(len(val_u8)), "test": {"sintel_s8": len(test_sintel_s8), "sintel_s9": len(test_sintel_s9), "sintel_hard": len(test_sintel_hard), "domain_s8": len(test_dom_s8), "domain_s9": len(test_dom_s9)},
                                                    "note": "controlled injected overlay events on real film frames; NOT human GT; S8-compatible style vs S9 randomized style vs hard corruptions"},
       "baselines": baseline, "models": {}}
preds_sintel = dict(s8_preds_sintel)
for name, model, kind, tb in models:
    mr = {"val_tuned": tb, "n_params": C.param_count(model), "sets": {}}
    for sname, cl, mt in _sets:
        r2, pr = eval_set(model, kind, cl, mt, tb["threshold"], tb["post"])
        mr["sets"][sname] = r2; C.log(f"{name} {sname}: R {r2['summary']['important_macro_recall']} P {r2['summary']['event_precision']} R@3 {r2['summary']['important_macro_recall_at3']} benign {r2['summary']['benign_macro_trigger_rate']}")
        if sname == "sintel_s8": preds_sintel[name] = pr
    res["models"][name] = mr
res["elapsed_s"] = round(time.time() - T0, 1)
C.sj(OUT3 / "visual_s9_results.json", res)
np.savez_compressed(OUT3 / "visual_s9_sintel_preds.npz", events=np.array([m["event"] for m in mt_ss8]), meta=json.dumps(mt_ss8), **preds_sintel)
print("PHASE3_DONE=" + json.dumps({"elapsed": res["elapsed_s"], "models": list(res["models"].keys())}))
