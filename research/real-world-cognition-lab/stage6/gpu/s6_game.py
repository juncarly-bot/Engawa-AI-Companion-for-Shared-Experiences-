"""Stage-6 GPU Task D (T4): self-authored validation mini-games (6 genres, synthetic renderer)
with exact internal-state ground truth. Trains a lightweight CNN for HUD state regression
(HP/MP/resource/score/progress/item_count), danger classification and event recognition;
evaluates on UNSEEN game titles; compares classical pixel-linear and frame-diff baselines.
IMPORTANT: self-authored synthetic game renders, NOT commercial/real game footage."""
import gc, json, math, os, random, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from torch.utils.data import Dataset, DataLoader, TensorDataset
from PIL import Image, ImageDraw, ImageFont

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
SEED = 606; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
W, H = 128, 128
EVENTS = ["none", "damage", "heal", "item_get", "victory", "defeat", "combat_start", "combat_end"]
EV2I = {e: i for i, e in enumerate(EVENTS)}

STYLES = {
    "rpg": {"bg": (18, 42, 28), "ground": (34, 70, 40), "accent": (190, 160, 80), "hud": "top_left", "font_col": (240, 230, 190), "scene": "field"},
    "strategy": {"bg": (35, 48, 70), "ground": (70, 90, 60), "accent": (220, 190, 100), "hud": "top_bar", "font_col": (235, 235, 220), "scene": "map"},
    "action": {"bg": (70, 30, 40), "ground": (40, 40, 50), "accent": (240, 110, 60), "hud": "top_center", "font_col": (250, 240, 230), "scene": "sidescroll"},
    "puzzle": {"bg": (235, 225, 245), "ground": (180, 200, 235), "accent": (120, 80, 180), "hud": "top_only", "font_col": (40, 30, 60), "scene": "grid"},
    "simulation": {"bg": (170, 205, 225), "ground": (120, 160, 90), "accent": (240, 160, 70), "hud": "left_stack", "font_col": (30, 40, 50), "scene": "city"},
    "platformer": {"bg": (120, 195, 245), "ground": (110, 80, 50), "accent": (250, 220, 70), "hud": "corners", "font_col": (30, 30, 40), "scene": "platform"},
}
GAMES = list(STYLES.keys())

def bar(d, x, y, w, h, frac, col, outline=(20, 20, 20)):
    frac = max(0.0, min(1.0, float(frac)))
    d.rectangle([x, y, x + w, y + h], fill=(45, 45, 50), outline=outline)
    d.rectangle([x + 1, y + 1, x + max(1, int((w - 2) * frac)), y + h - 1], fill=col)

def render(style_name, st):
    style = STYLES[style_name]; bg = style["bg"]; d0 = ImageDraw.Draw(Image.new("RGB", (W, H), bg))
    img = Image.new("RGB", (W, H), bg); d = ImageDraw.Draw(img)
    sc = style["scene"]
    # background scene
    if sc == "field":
        d.rectangle([0, 78, W, H], fill=style["ground"])
        for i in range(4): d.ellipse([18 + i * 30, 66, 32 + i * 30, 82], fill=(25, 80, 55))
    elif sc == "map":
        for gx in range(0, W, 16):
            for gy in range(18, 102, 16):
                c = tuple(min(255, bg[k] + ((gx + gy) // 16 % 3) * 8) for k in range(3)); d.rectangle([gx, gy, gx + 15, gy + 15], fill=c, outline=(45, 60, 60))
        for i in range(3): d.rectangle([20 + i * 24, 40 + i * 10, 30 + i * 24, 52 + i * 10], fill=style["accent"])
        d.rectangle([100, 88, 124, 108], fill=(20, 30, 45), outline=(200, 200, 200)); d.ellipse([108, 96, 114, 102], fill=(240, 80, 80))
    elif sc == "sidescroll":
        for i in range(5): d.rectangle([10 + i * 34, 30 + (i % 2) * 6, 32 + i * 34, 84], fill=(50, 35, 50))
        d.rectangle([0, 88, W, H], fill=style["ground"])
        d.polygon([(10, 102), (28, 88), (46, 102)], fill=style["accent"])
    elif sc == "grid":
        cols = [(250, 180, 190), (190, 220, 250), (220, 250, 190), (250, 240, 170)]
        for gy in range(4):
            for gx in range(4):
                d.rectangle([14 + gx * 25, 42 + gy * 18, 34 + gx * 25, 56 + gy * 18], fill=cols[(gx + gy) % 4], outline=(120, 100, 150))
    elif sc == "city":
        d.rectangle([0, 84, W, H], fill=style["ground"])
        for i in range(6):
            x = 8 + i * 19; hh = 20 + (i * 13) % 36; d.rectangle([x, 84 - hh, x + 14, 84], fill=(150 + i * 8, 140 + i * 5, 150), outline=(90, 90, 100))
            for wy in range(84 - hh + 4, 80, 8):
                if (wy + i) % 3: d.rectangle([x + 3, wy, x + 6, wy + 3], fill=(250, 230, 140))
        d.line([0, 100, W, 92], fill=(80, 80, 80), width=3)
    else:  # platform
        d.rectangle([0, 100, W, H], fill=style["ground"])
        for i in range(4): d.rectangle([i * 36, 72 + (i % 2) * 12, i * 36 + 26, 78 + (i % 2) * 12], fill=(140, 90, 50))
        for i in range(3): d.ellipse([24 + i * 38, 54 + (i % 2) * 10, 32 + i * 38, 62 + (i % 2) * 10], fill=style["accent"])
    # actor / enemy
    ax, ay = 34 + int(st["progress"] * 0.55), 88
    d.ellipse([ax, ay - 12, ax + 10, ay], fill=(240, 200, 160))
    if st["has_enemy"]:
        ex = 88 if style_name != "platformer" else 96
        d.rectangle([ex, ay - 13, ex + 12, ay], fill=(200, 60, 70)); d.rectangle([ex + 2, ay - 17, ex + 10, ay - 13], fill=(240, 240, 240))
    if st["item_count"] > 0:
        ix = 64; d.rectangle([ix, 26, ix + 6, 32], fill=(250, 220, 60), outline=(60, 60, 60))
    # HUD
    layout = style["hud"]; col = style["font_col"]
    if layout == "top_left":
        hx, hy, bw = 6, 6, 44
        bar(d, hx, hy, bw, 6, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, hx, hy + 9, bw, 5, st["mp"] / 100, (70, 130, 235)); bar(d, hx, hy + 17, bw, 5, st["resource"] / 100, (235, 200, 50))
        d.text((hx, hy + 25), f"{st['score']:04d}", fill=col)
    elif layout == "top_bar":
        bar(d, 6, 4, 50, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, 60, 4, 30, 5, st["mp"] / 100, (70, 130, 235)); bar(d, 94, 4, 28, 5, st["resource"] / 100, (235, 200, 50))
        d.text((8, 12), f"{st['score']:04d}", fill=col)
    elif layout == "top_center":
        bar(d, 34, 4, 60, 6, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, 34, 12, 36, 4, st["mp"] / 100, (70, 130, 235)); bar(d, 72, 12, 22, 4, st["resource"] / 100, (235, 200, 50))
        d.text((92, 18), f"{st['score']:04d}", fill=col)
    elif layout == "top_only":
        bar(d, 8, 5, 48, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, 60, 5, 28, 5, st["mp"] / 100, (70, 130, 235)); bar(d, 92, 5, 28, 5, st["resource"] / 100, (235, 200, 50))
        d.text((8, 13), f"{st['score']:04d}", fill=col)
    elif layout == "left_stack":
        bar(d, 5, 6, 46, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, 5, 13, 46, 4, st["mp"] / 100, (70, 130, 235)); bar(d, 5, 19, 46, 4, st["resource"] / 100, (235, 200, 50))
        d.text((5, 26), f"{st['score']:04d}", fill=col)
    else:  # corners
        bar(d, 5, 5, 40, 5, st["hp"] / 100, (60, 210, 80) if st["hp"] > 30 else (230, 60, 60)); bar(d, 5, 12, 26, 4, st["mp"] / 100, (70, 130, 235)); bar(d, 5, 18, 26, 4, st["resource"] / 100, (235, 200, 50))
        d.text((86, 5), f"{st['score']:04d}", fill=col)
    # progress bottom
    bar(d, 24, 120, 80, 5, st["progress"] / 100, (200, 120, 240), outline=(240, 240, 240))
    # danger icon
    if st["danger"]: d.polygon([(116, 30), (124, 42), (108, 42)], fill=(240, 40, 40), outline=(255, 255, 255))
    # event overlay
    ev = st["event"]
    if ev == "damage": d.rectangle([0, 0, W - 1, H - 1], outline=(255, 50, 50), width=4)
    elif ev == "heal": d.rectangle([0, 0, W - 1, H - 1], outline=(60, 230, 100), width=3); d.text((68, 104), "+", fill=(60, 230, 100))
    elif ev == "item_get": d.rectangle([0, 0, W - 1, H - 1], outline=(250, 230, 60), width=3); d.text((100, 108), "ITEM", fill=(250, 230, 60))
    elif ev == "victory": d.rectangle([24, 46, 104, 82], fill=(250, 220, 60), outline=(50, 50, 50)); d.text((46, 58), "WIN", fill=(20, 20, 20))
    elif ev == "defeat": d.rectangle([20, 46, 108, 82], fill=(20, 20, 25), outline=(120, 120, 120)); d.text((42, 58), "LOSE", fill=(220, 60, 60))
    elif ev == "combat_start": d.rectangle([0, 0, W - 1, H - 1], outline=(255, 120, 40), width=3); d.text((92, 100), "!", fill=(255, 120, 40))
    elif ev == "combat_end": d.text((92, 100), "OK", fill=(160, 230, 160))
    return img

def gen_game(style_name, n=420, seed=0):
    rng = random.Random(seed); st = {"hp": rng.randint(55, 95), "mp": rng.randint(40, 95), "resource": rng.randint(30, 90), "score": rng.randint(0, 300),
                                     "progress": 0.0, "danger": 0, "item_count": rng.randint(0, 1), "has_enemy": 0, "event": "none"}
    frames = []; labels = []; ev_seq = []
    # schedule events across sequence
    for t in range(n):
        st["progress"] = min(100.0, st["progress"] + 100.0 / n); ev = "none"
        # random events with probability
        r = rng.random()
        if r < 0.055 and st["hp"] > 22: st["hp"] = max(5, st["hp"] - rng.randint(6, 22)); ev = "damage"
        elif r < 0.085 and st["hp"] < 92: st["hp"] = min(100, st["hp"] + rng.randint(5, 16)); ev = "heal"
        elif r < 0.105: st["item_count"] = min(5, st["item_count"] + 1); st["resource"] = min(100, st["resource"] + rng.randint(5, 18)); ev = "item_get"
        elif r < 0.12 and not st["has_enemy"]: st["has_enemy"] = 1; ev = "combat_start"
        elif r < 0.14 and st["has_enemy"]: st["has_enemy"] = 0; ev = "combat_end"
        elif r < 0.148 and t > 60: st["hp"] = 0; ev = "defeat"
        elif r < 0.159 and t > 80: st["progress"] = 100; ev = "victory"
        # continuous drift
        st["mp"] = max(0, min(100, st["mp"] + rng.randint(-4, 4))); st["resource"] = max(0, min(100, st["resource"] + rng.randint(-3, 4)))
        st["score"] = min(9999, max(0, st["score"] + rng.randint(0, 25) + (50 if ev in ("item_get", "victory", "combat_end") else 0)))
        if st["hp"] <= 0 and ev != "defeat": st["hp"] = rng.randint(25, 60)  # respawn after defeat visual
        st["danger"] = int(st["hp"] < 32 or st["resource"] < 15 or (st["has_enemy"] and st["hp"] < 45))
        st["event"] = ev
        labels.append((st["hp"], st["mp"], st["resource"], st["score"], st["progress"], st["item_count"], st["danger"], EV2I[ev])); ev_seq.append(ev)
        frames.append(render(style_name, dict(st)))
    return frames, np.array(labels, dtype=np.float32), ev_seq

# generate datasets
t0 = time.time(); data = {}
all_images = []
for gi, g in enumerate(GAMES):
    fr, lab, evs = gen_game(g, n=420, seed=100 + gi); data[g] = (fr, lab); all_images += [np.asarray(im.resize((96, 96)), dtype=np.uint8) for im in fr]
    log(f"generated {g}: {len(fr)} frames events { {e: evs.count(e) for e in EVENTS} }")
log(f"game data generated {time.time()-t0:.1f}s")
TRAIN_GAMES = GAMES[:4]; TEST_GAMES = GAMES[4:]
def stack_games(gs):
    idx = []; X = []; Y = []
    for g in gs:
        fr, lab = data[g]; X += [np.asarray(im.resize((96, 96)), dtype=np.uint8) for im in fr]; Y.append(lab)
    return np.stack(X).astype(np.float32) / 255.0, np.concatenate(Y, 0)
Xtr, Ytr = stack_games(TRAIN_GAMES); Xte, Yte = stack_games(TEST_GAMES); log(f"train {Xtr.shape} test {Xte.shape}")
# sample contact sheet (self-authored; small, for evidence)
sheet = Image.new("RGB", (128 * 6, 128), (0, 0, 0))
for i, g in enumerate(GAMES): sheet.paste(data[g][0][100], (i * 128, 0))
sheet.save(OUT / "game_sample_frames.png")
# normalization
mean = np.array([0.5, 0.5, 0.5], dtype=np.float32); std = np.array([0.25, 0.25, 0.25], dtype=np.float32)
def to_tensor(X): return torch.tensor((X - mean) / std).permute(0, 3, 1, 2)
class GameCNN(nn.Module):
    def __init__(self):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True), nn.MaxPool2d(2))
        self.features = nn.Sequential(cbr(3, 16), cbr(16, 32), cbr(32, 64), cbr(64, 96), nn.AdaptiveAvgPool2d(1), nn.Flatten())
        self.reg = nn.Linear(96, 6)   # hp,mp,res,score_norm,progress,item_count
        self.danger = nn.Linear(96, 1); self.event = nn.Linear(96, len(EVENTS))
    def forward(self, x):
        f = self.features(x); return self.reg(f), self.danger(f), self.event(f)
model = GameCNN().to(device); nparams = sum(p.numel() for p in model.parameters()); log(f"GameCNN params {nparams}")
opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-4); EPOCHS = 12; bs = 64
# target scaling: hp/100, mp/100, res/100, score/9999, progress/100, item/5
def scale_y(Y):
    return np.stack([Y[:, 0] / 100, Y[:, 1] / 100, Y[:, 2] / 100, Y[:, 3] / 9999, Y[:, 4] / 100, Y[:, 5] / 5], 1).astype(np.float32)
Ytr_s = scale_y(Ytr); Yte_s = scale_y(Yte)
Xt = to_tensor(Xtr); Yt = torch.tensor(Ytr_s); danger_t = torch.tensor(Ytr[:, 6]); event_t = torch.tensor(Ytr[:, 7], dtype=torch.long)
Xt_test = to_tensor(Xte)
t0 = time.time()
for ep in range(EPOCHS):
    model.train(); perm = torch.randperm(len(Xt)); losses = []
    for i in range(0, len(Xt), bs):
        idx = perm[i:i + bs]; xb = Xt[idx].to(device)
        # light color jitter augmentation
        xb = xb + 0.05 * torch.randn_like(xb)
        reg, dan, ev = model(xb); yb = Yt[idx].to(device)
        loss = F.mse_loss(torch.sigmoid(reg), yb) * 6.0 + F.binary_cross_entropy_with_logits(dan.squeeze(1), danger_t[idx].to(device)) + F.cross_entropy(ev, event_t[idx].to(device))
        opt.zero_grad(); loss.backward(); opt.step(); losses.append(float(loss.item()))
    log(f"epoch {ep+1}/{EPOCHS} loss {np.mean(losses):.4f} elapsed {time.time()-t0:.1f}s")
model.eval(); torch.save(model.state_dict(), OUT / "game_hud_cnn.pt")

@torch.no_grad()
def predict_all(Xtensor, batch=128):
    outs_reg = []; outs_d = []; outs_e = []
    for i in range(0, len(Xtensor), batch):
        r, dn, ev = model(Xtensor[i:i + batch].to(device)); outs_reg.append(torch.sigmoid(r).cpu().numpy()); outs_d.append(torch.sigmoid(dn.squeeze(1)).cpu().numpy()); outs_e.append(ev.cpu().numpy())
    return np.concatenate(outs_reg, 0), np.concatenate(outs_d, 0), np.concatenate(outs_e, 0)
reg_p, dan_p, ev_logits = predict_all(Xt_test); pred6 = np.stack([reg_p[:, 0] * 100, reg_p[:, 1] * 100, reg_p[:, 2] * 100, reg_p[:, 3] * 9999, reg_p[:, 4] * 100, reg_p[:, 5] * 5], 1)
mae = {k: round(float(np.mean(np.abs(pred6[:, i] - Yte[:, i]))), 3) for i, k in enumerate(["hp", "mp", "resource", "score", "progress", "item_count"])}
dan_pred = (dan_p >= 0.5).astype(int); dan_acc = float(np.mean(dan_pred == Yte[:, 6])); tp = int(((dan_pred == 1) & (Yte[:, 6] == 1)).sum()); fp = int(((dan_pred == 1) & (Yte[:, 6] == 0)).sum()); fn = int(((dan_pred == 0) & (Yte[:, 6] == 1)).sum()); dan_f1 = 2 * tp / max(1, 2 * tp + fp + fn)
ev_pred = ev_logits.argmax(1); ev_acc = float(np.mean(ev_pred == Yte[:, 7])); f1s = []
for c in range(len(EVENTS)):
    tp = int(((ev_pred == c) & (Yte[:, 7] == c)).sum()); fp = int(((ev_pred == c) & (Yte[:, 7] != c)).sum()); fn = int(((ev_pred != c) & (Yte[:, 7] == c)).sum())
    f1s.append(2 * tp / max(1, 2 * tp + fp + fn) if (Yte[:, 7] == c).sum() > 0 else None)
ev_macro_f1 = float(np.mean([x for x in f1s if x is not None]))
state_metrics = {"hp_mae": mae["hp"], "mp_mae": mae["mp"], "resource_mae": mae["resource"], "score_mae": mae["score"], "progress_mae": mae["progress"], "item_count_mae": mae["item_count"],
                 "danger_accuracy": round(dan_acc, 4), "danger_f1": round(float(dan_f1), 4), "event_accuracy": round(ev_acc, 4), "event_macro_f1": round(ev_macro_f1, 4),
                 "event_f1_by_class": {EVENTS[i]: (round(float(f1s[i]), 4) if f1s[i] is not None else None) for i in range(len(EVENTS))}}
# per-game breakdown
per_game = {}
for g in TEST_GAMES:
    fr, lab = data[g]; X = np.stack([np.asarray(im.resize((96, 96)), dtype=np.float32) / 255.0 for im in fr]); r, dn, ev = predict_all(to_tensor(X)); p6 = np.stack([r[:, 0] * 100, r[:, 1] * 100, r[:, 2] * 100, r[:, 3] * 9999, r[:, 4] * 100, r[:, 5] * 5], 1)
    per_game[g] = {"hp_mae": round(float(np.mean(np.abs(p6[:, 0] - lab[:, 0]))), 2), "mp_mae": round(float(np.mean(np.abs(p6[:, 1] - lab[:, 1]))), 2), "score_mae": round(float(np.mean(np.abs(p6[:, 3] - lab[:, 3]))), 2),
                   "event_macro_f1": round(float(np.mean([2 * int(((ev.argmax(1) == c) & (lab[:, 7] == c)).sum()) / max(1, int((ev.argmax(1) == c).sum() + (lab[:, 7] == c).sum())) for c in range(len(EVENTS)) if (lab[:, 7] == c).sum() > 0])), 4)}
# classical baselines: pixel-linear (ridge/logistic on 16x16 RGB) for hp/danger/event; frame-diff event detector
classical = {}
try:
    from sklearn.linear_model import LogisticRegression, Ridge
    from sklearn.metrics import f1_score
    def small_pix(X): return np.array([np.asarray(im)[::6, ::6].reshape(-1) for im in X], dtype=np.float32) / 255.0
    Xp_tr = np.array([np.asarray(im)[::6, ::6].reshape(-1) for im in Xtr], dtype=np.float32) / 255.0; Xp_te = np.array([np.asarray(im)[::6, ::6].reshape(-1) for im in Xte], dtype=np.float32) / 255.0
    hp_lin = Ridge(alpha=100.0).fit(Xp_tr, Ytr[:, 0]); hp_pred = np.clip(hp_lin.predict(Xp_te), 0, 100)
    ev_lin = LogisticRegression(max_iter=400, C=0.1).fit(Xp_tr, Ytr[:, 7].astype(int)); ev_lp = ev_lin.predict(Xp_te)
    classical = {"pixel_linear_hp_mae": round(float(np.mean(np.abs(hp_pred - Yte[:, 0]))), 3), "pixel_linear_event_accuracy": round(float(np.mean(ev_lp == Yte[:, 7])), 4),
                 "pixel_linear_event_macro_f1": round(float(f1_score(Yte[:, 7].astype(int), ev_lp, average="macro", zero_division=0)), 4)}
except Exception as e:
    classical = {"error": repr(e)}
# frame-diff event baseline (difference between consecutive frames > threshold calibrated on train)
def diffs(X):
    return np.mean(np.abs(X[1:] - X[:-1]), axis=(1, 2, 3))
dtr = diffs(Xtr); ytr_ev = (Ytr[1:, 7] != 0).astype(int)
best_t = 0.02; best_f1 = -1
for th in np.linspace(0.005, 0.12, 40):
    yp = (dtr >= th).astype(int); tp = int(((yp == 1) & (ytr_ev == 1)).sum()); fp = int(((yp == 1) & (ytr_ev == 0)).sum()); fn = int(((yp == 0) & (ytr_ev == 1)).sum()); f1 = 2 * tp / max(1, 2 * tp + fp + fn)
    if f1 > best_f1: best_f1, best_t = f1, th
dte = diffs(Xte); yte_ev = (Yte[1:, 7] != 0).astype(int); yp = (dte >= best_t).astype(int); tp = int(((yp == 1) & (yte_ev == 1)).sum()); fp = int(((yp == 1) & (yte_ev == 0)).sum()); fn = int(((yp == 0) & (yte_ev == 1)).sum())
classical["frame_diff_event_binary"] = {"threshold_calibrated_train": round(float(best_t), 4), "test_precision": round(tp / max(1, tp + fp), 4), "test_recall": round(tp / max(1, tp + fn), 4), "test_f1": round(2 * tp / max(1, 2 * tp + fp + fn), 4),
                                         "note": "binary any-event vs none; cannot distinguish event type; no training on test"}
# latencies
t0 = time.time()
with torch.no_grad():
    for i in range(20): _ = model(Xt_test[i:i + 1].to(device))
torch.cuda.synchronize(); single_ms = 1000 * (time.time() - t0) / 20
t0 = time.time()
with torch.no_grad():
    for i in range(0, len(Xt_test), 128): _ = model(Xt_test[i:i + 128].to(device))
torch.cuda.synchronize(); batch_ms_per_frame = 1000 * (time.time() - t0) / len(Xt_test)
# ONNX export + quantization sizes
export = {}
try:
    import subprocess, sys
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime"], check=True, timeout=240)
    import onnxruntime as ort
    from onnxruntime.quantization import quantize_dynamic, QuantType
    class Wrap(nn.Module):
        def __init__(self, m): super().__init__(); self.m = m
        def forward(self, x): r, d, e = self.m(x); return torch.sigmoid(r), torch.sigmoid(d), e
    wrap = Wrap(model).eval().cpu(); dummy = torch.randn(1, 3, 96, 96)
    p32 = OUT / "game_hud_cnn.onnx"; torch.onnx.export(wrap, dummy, str(p32), input_names=["image"], output_names=["reg", "danger", "event"], opset_version=17)
    p8 = OUT / "game_hud_cnn_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
    sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
    for _ in range(5): sess.run(None, {"image": xin})
    t0 = time.perf_counter()
    for _ in range(50): sess.run(None, {"image": xin})
    fp32_ms = 1000 * (time.perf_counter() - t0) / 50
    sess8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"])
    t0 = time.perf_counter()
    for _ in range(50): sess8.run(None, {"image": xin})
    i8_ms = 1000 * (time.perf_counter() - t0) / 50
    export = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_single": round(fp32_ms, 3), "onnx_int8_cpu_ms_single": round(i8_ms, 3), "param_count": int(nparams)}
except Exception as e:
    export = {"error": repr(e)}
out = {"note": "SELF-AUTHORED synthetic validation mini-games (6 genres, 128x128 renders, exact internal state GT); NOT real/commercial game footage",
       "games_train": TRAIN_GAMES, "games_test_unseen": TEST_GAMES, "frames_per_game": 420, "train_frames": int(len(Xtr)), "test_frames": int(len(Xte)),
       "state_metrics": state_metrics, "per_unseen_game": per_game, "classical_baselines": classical, "single_frame_latency_ms": round(single_ms, 3), "batch_ms_per_frame": round(batch_ms_per_frame, 4),
       "model_params": int(nparams), "export": export, "events": EVENTS}
sj("game_metrics.json", out); log("DONE game " + json.dumps({"state": state_metrics, "classical": classical, "export": export}, ensure_ascii=False)[:600])
print("FINAL_GAME=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("game*"))}, ensure_ascii=False))
