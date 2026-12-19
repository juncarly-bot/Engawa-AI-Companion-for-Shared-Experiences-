"""Stage-9 Phase 3b: real game-UI OCR-proxy transfer (1,050 frames, 13 games, NOT human GT) and cross-domain Night/HGF windows.
Uses frozen Stage-8 S8-CNN and Stage-9 visual weights. Outputs -> /content/s9_outputs/phase3/visual_s9_games_domain.json"""
import json, random, sys, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
sys.path.insert(0, "/content/s9_code")
import s9_common as C, s9_s8_compat as S8
from torchvision import models as tvm
OUT3 = C.OUT / "phase3"; OUT3.mkdir(parents=True, exist_ok=True)
device = "cuda" if torch.cuda.is_available() else "cpu"
C.seed_all(959); T0 = time.time()

class S9EventCNN(nn.Module):
    def __init__(self, in_ch=7, base=24):
        super().__init__()
        def blk(i, o, stride=2, k=3): return nn.Sequential(nn.Conv2d(i, o, k, stride, k // 2), nn.BatchNorm2d(o), nn.ReLU(inplace=True), nn.Conv2d(o, o, 3, 1, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(blk(in_ch, base, 2), blk(base, base * 2, 2), blk(base * 2, 64, 2), blk(64, 96, 2), blk(96, 96, 1))
        self.head = nn.Sequential(nn.Linear(96 * 6 + 96 + 96, 96), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(96, 1))
    def forward(self, x):
        h = self.f(x); grid = F.adaptive_avg_pool2d(h, (2, 3)).flatten(1); mx = F.adaptive_max_pool2d(h, 1).flatten(1); av = F.adaptive_avg_pool2d(h, 1).flatten(1)
        return self.head(torch.cat([grid, mx, av], 1)).squeeze(-1)
def mobilenet_model():
    m = tvm.mobilenet_v3_small(weights=None); old = m.features[0][0]; new = nn.Conv2d(4, old.out_channels, 3, 2, 1, bias=old.bias is not None); m.features[0][0] = new; m.classifier[-1] = nn.Linear(m.classifier[-1].in_features, 1); return m

def load_s9(name):
    p = OUT3 / f"s9_vis_{name}.pt"
    if not p.exists(): return None, None
    ck = torch.load(p, map_location="cpu", weights_only=False)
    if name == "mobilenet": m = mobilenet_model()
    else: m = S9EventCNN(int(ck.get("in_ch", 7)), int(ck.get("base", 24)))
    m.load_state_dict(ck["state_dict"]); m.to(device).eval(); return m, ("mobilenet" if name == "mobilenet" else "s9cnn")
def load_s8():
    ck = torch.load(C.INPUTS / "weights_baseline_s8" / "s8_vis_cnn.pt", map_location="cpu", weights_only=False); m = S8.FrameCNN(); m.load_state_dict(ck["state_dict"]); m.to(device).eval(); return m

@torch.no_grad()
def probs_seq_s9(m, kind, frames_u8, prev_u8):
    cur = torch.from_numpy(frames_u8).to(device).permute(0, 3, 1, 2).float() / 255.0; prev = torch.from_numpy(prev_u8).to(device).permute(0, 3, 1, 2).float() / 255.0
    diff = (cur - prev).abs().mean(1, keepdim=True)
    x = torch.cat([cur, diff], 1) if kind == "mobilenet" else torch.cat([cur, prev, diff], 1)
    outs = []
    for i in range(0, len(x), 128): outs.append(torch.sigmoid(m(x[i:i + 128])).reshape(-1).cpu().numpy())
    return np.concatenate(outs)

@torch.no_grad()
def probs_seq_s8(m, frames_u8, prev_u8):
    outs = []
    for i in range(0, len(frames_u8), 128):
        cin = np.stack([S8.cnn_input_pair(prev_u8[j], frames_u8[j]) for j in range(i, min(len(frames_u8), i + 128))]).astype(np.float32) / 255.0
        outs.append(torch.sigmoid(m(torch.from_numpy(cin).to(device))).reshape(-1).cpu().numpy())
    return np.concatenate(outs)

res = {"schema": "engawa-stage9-visual-games-domain-v1", "note": "Game UI labels are Stage-8 OCR numeric-token change proxy (automatic, NOT human GT). Cross-domain Night/HGF use controlled injected overlays (Stage-8 style) on real films.", "games": {}, "domain": {}}
# ---------------- games OCR-proxy ----------------
gp = C.INPUTS / "games_s9_frames.npz"
if gp.exists():
    z = np.load(gp, allow_pickle=True); frames = z["frames"]; y = z["y_proxy"].astype(int); keys = z["keys"].tolist()
    prev = np.concatenate([frames[:1], frames[:-1]], 0)
    # first frame of each video prev=self
    offs = json.loads(str(z["offsets"])) if "offsets" in z.files else {}
    for k, (o, n) in offs.items():
        if n > 0: prev[o] = frames[o]
    diff0 = np.abs(frames.astype(np.float32) - prev.astype(np.float32)).mean((1, 2, 3)) / 255.0
    res["games"] = {"n_frames": int(len(frames)), "n_videos": int(len(keys)), "positive_rate": round(float(y.mean()), 4), "frame_diff_baseline": {"auroc": round(C.auroc(y, diff0), 4), "ap": round(C.ap_score(y, diff0), 4)}}
    s8m = load_s8(); p8 = probs_seq_s8(s8m, frames, prev)
    res["games"]["s8_cnn"] = {"auroc": round(C.auroc(y, p8), 4), "ap": round(C.ap_score(y, p8), 4), "mean_prob": round(float(p8.mean()), 4)}
    del s8m
    for name in ["cnn", "cnn_hn", "mobilenet", "cnn_distill"]:
        m, kind = load_s9(name)
        if m is None: continue
        p = probs_seq_s9(m, kind, frames, prev)
        # best diagnostic F1 over thresholds, and F1 at 0.5
        best = max(((2 * ((p >= th) & (y == 1)).sum() / max(1, ((p >= th) & (y == 1)).sum() * 2 + ((p >= th) & (y == 0)).sum() + ((p < th) & (y == 1)).sum()), th) for th in np.linspace(0.05, 0.95, 37)))
        pred = (p >= 0.5).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
        res["games"][f"s9_{name}"] = {"auroc": round(C.auroc(y, p), 4), "ap": round(C.ap_score(y, p), 4), "f1_at_0.5": round(2 * tp / max(1, 2 * tp + fp + fn), 4), "best_f1_diagnostic": round(float(best[0]), 4), "best_thr": round(float(best[1]), 3), "mean_prob": round(float(p.mean()), 4)}
        C.log(f"GAMES s9_{name}: AUROC {C.auroc(y, p):.4f} AP {C.ap_score(y, p):.4f} bestF1 {best[0]:.3f}@{best[1]:.2f}")
        del m; torch.cuda.empty_cache()
res["games"]["s8_hgb8_reference"] = json.loads((C.INPUTS / "baseline_stage8" / "games_s8.json").read_text(encoding="utf-8"))["aggregate"]["hgb8"]
# ---------------- domain Night/HGF windows (Stage-8 style overlays) ----------------
domain_res = {}
videos = [k for k in ["night", "hgf"] if C.find_media(k) is not None]
if videos:
    rng = random.Random(918); ALL = S8.ALL_EVENTS; clips = []; meta = []
    for k in videos:
        p = C.find_media(k); dur = C.ffprobe_dur(p); ts_list = sorted(rng.uniform(30, max(60, dur - 170)) for _ in range(7))
        for ts in ts_list:
            base = C.frames_clip(p, ts, 80); alt = C.frames_clip(p, ts + 20.0, 80)
            for ev in ALL:
                clip, onset = S8.make_clip_s8(base, alt, 0, ev); clips.append(clip); meta.append({"film": k, "start": round(float(ts), 1), "event": ev})
    clips = np.stack(clips).astype(np.uint8); C.log(f"domain clips {clips.shape} videos {videos}")
    for name, loader in [("s8_cnn", "s8")] + [(f"s9_{n}", n) for n in ["cnn", "cnn_hn", "mobilenet", "cnn_distill"]]:
        if loader == "s8":
            m = load_s8(); pr = np.zeros((len(clips), 24), np.float32)
            for i, cl in enumerate(clips):
                cin = np.stack([S8.cnn_input_pair(cl[t - 1] if t > 0 else cl[t], cl[t]) for t in range(24)]).astype(np.float32) / 255.0
                with torch.no_grad(): pr[i] = torch.sigmoid(m(torch.from_numpy(cin).to(device))).reshape(-1).cpu().numpy()
            thr = 0.38
        else:
            m, kind = load_s9(loader)
            if m is None: continue
            prev = np.concatenate([clips[:, :1], clips[:, :-1]], 1); pr = probs_seq_s9(m, kind, clips.reshape(-1, 90, 160, 3), prev.reshape(-1, 90, 160, 3)).reshape(len(clips), 24)
            vr = json.loads((OUT3 / "visual_s9_results.json").read_text(encoding="utf-8")) if (OUT3 / "visual_s9_results.json").exists() else {}
            thr = float((((vr.get("models") or {}).get(f"s9_{loader}") or {}).get("val_tuned") or {}).get("threshold", 0.5))
        pb = {ev: [pr[i] for i, mt in enumerate(meta) if mt["event"] == ev] for ev in ALL}
        KEY = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]; BEN = [e for e in ALL if e not in KEY]
        cm = C.clip_metrics(pb, thr, KEY, BEN)
        domain_res[name] = {"threshold": thr, "summary": cm["summary"], "important": cm["important"], "benign": cm["benign"]}
        C.log(f"DOMAIN {name}: R {cm['summary']['important_macro_recall']} P {cm['summary']['event_precision']} benign {cm['summary']['benign_macro_trigger_rate']}")
        del m; torch.cuda.empty_cache()
    res["domain"] = {"videos": videos, "n_clips": int(len(clips)), "models": domain_res}
res["elapsed_s"] = round(time.time() - T0, 1)
(OUT3 / "visual_s9_games_domain.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print("PHASE3B_DONE=" + json.dumps({"games": {k: v.get("auroc") if isinstance(v, dict) else v for k, v in res["games"].items() if k not in ("n_frames", "n_videos", "positive_rate")}, "domain_models": list(domain_res.keys())})[:500])
