"""Stage-8 real game/UI understanding (T4 CPU/GPU; 11 titles, 13 Wikimedia Commons gameplay videos from Phase 1).
For each video: first 90s at 1fps (960x540) -> Tesseract OCR numeric tokens -> OCR-proxy HUD numeric-change labels (automatic proxy, NOT human GT).
Zero-shot evaluation of Stage8 visual attention features/HGB8 (trained on films+synthetic overlays, no game training) vs simple frame-diff baseline.
Also OCR numeric region distribution (top/bottom/corners) to inform UI-region OCR priority. Outputs -> /content/s8_outputs/games/
"""
import concurrent.futures as cf, csv, json, math, os, pickle, re, subprocess, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np, cv2, torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image
OUT = Path("/content/s8_outputs/games"); OUT.mkdir(parents=True, exist_ok=True)
VIS = Path("/content/s8_outputs/visual"); AUD = Path("/content/s8_outputs/audio"); PREV = Path("/content/s8_prev"); WORK = Path("/content/s8_work")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; np.random.seed(SEED); torch.manual_seed(SEED)
try:
    import pytesseract
    from pytesseract import Output
except ImportError:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "pytesseract"], check=False, timeout=240)
    import pytesseract
    from pytesseract import Output
if not subprocess.run(["which", "tesseract"], capture_output=True, text=True).stdout.strip():
    subprocess.run("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr", shell=True, check=False, timeout=600)
vres = json.loads((VIS / "visual_results.json").read_text(encoding="utf-8")); hgb = pickle.load(open(VIS / "s8_vis_hgb.pkl", "rb")); HGB_THR = float(vres["models"]["hgb8"]["threshold_selected_on_ed"]["thr"])
games_meta = json.loads(Path("/content/s8_outputs/data_prep/games_meta.json").read_text(encoding="utf-8"))["videos"]

# streaming feature extractor (same 200 features as s8_visual.py)
device = "cuda" if torch.cuda.is_available() else "cpu"
from torchvision import models as tvm
bb = tvm.mobilenet_v3_small(weights=tvm.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
IMEAN = torch.tensor([0.485, 0.456, 0.406], device=device)[None, :, None, None]; ISTD = torch.tensor([0.229, 0.224, 0.225], device=device)[None, :, None, None]
@torch.no_grad()
def emb1(f160):
    x = torch.tensor(f160, dtype=torch.float32, device=device)[None].permute(0, 3, 1, 2) / 255.0; x = F.interpolate(x, size=(96, 96), mode="bilinear", align_corners=False); return F.normalize(bb((x - IMEAN) / ISTD).float(), dim=-1)[0].cpu().numpy()
from skimage.metrics import structural_similarity as _ssim
SIG7 = ["global_mae", "region8_max", "region4_max", "region16_max", "pan_comp_mae", "dhash", "ssim", "flow_mag_mean", "flow_mag_p95", "flow_dx_mean", "flow_dy_mean", "hist_l1", "edge_change", "emb_cos_dist"]
EXTRA7 = ["changed_frac", "top_change", "bottom_change", "top_edge_change", "bottom_edge_change", "corner_change", "pan_residual_ratio", "flow_coherence"]
SIG8_EXTRA = ["changed_frac_04", "changed_frac_15", "corner_tr_change", "corner_tl_change", "corner_br_change", "corner_bl_change", "corner_tr_edge", "corner_tl_edge", "hf_top_change", "hf_bottom_change", "hf_corner_change", "hf_global_change", "bbox_area_10", "bbox_w_10", "bbox_h_10", "bbox_fill_10", "bbox_cx_10", "bbox_cy_10", "bbox_area_20", "bbox_fill_20", "pan_comp_mae_v", "flow_hf_p95", "diff_p90", "diff_p99", "brightness_delta", "saturation_delta", "changed_pixel_bright", "changed_pixel_colorful"]
SIG8 = SIG7 + EXTRA7 + SIG8_EXTRA; FW, FH = 160, 90
def region_mat(diff, gy, gx):
    Hh, Ww = diff.shape; return max(float(np.mean(diff[iy * Hh // gy:(iy + 1) * Hh // gy, ix * Ww // gx:(ix + 1) * Ww // gx])) for iy in range(gy) for ix in range(gx))
class StreamFeat:
    def __init__(self): self.prev = None; self.prev_gray = None; self.prev_dh = None; self.last_v = {}; self.prev2 = {}
    def step(self, f160):
        cur = f160.astype(np.float32) / 255.0; gray = cv2.cvtColor(f160, cv2.COLOR_RGB2GRAY); feats = {n: 0.0 for n in SIG8}
        if self.prev is not None:
            prev = self.prev; embs = emb1(f160); prev_e = getattr(self, "prev_e", None); prev_gray = self.prev_gray; diff = np.mean(np.abs(cur - prev), axis=2)
            feats["global_mae"] = float(np.mean(diff)); feats["region8_max"] = region_mat(diff, 8, 8); feats["region4_max"] = region_mat(diff, 4, 4); feats["region16_max"] = region_mat(diff, 16, 16)
            best_h = 1e9
            for sh in range(-3, 4):
                if sh >= 0: a = prev[:, sh:]; b = cur[:, :cur.shape[1] - sh] if sh else cur
                else: a = prev[:, :sh]; b = cur[:, -sh:]
                if a.shape == b.shape and a.size: best_h = min(best_h, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae"] = best_h; best_v = 1e9
            for sh in range(-4, 5):
                if sh >= 0: a = prev[sh:, :]; b = cur[:cur.shape[0] - sh, :] if sh else cur
                else: a = prev[:sh, :]; b = cur[-sh:, :]
                if a.shape == b.shape and a.size: best_v = min(best_v, float(np.mean(np.abs(a - b))))
            feats["pan_comp_mae_v"] = best_v
            g = cv2.resize(gray, (9, 8), interpolation=cv2.INTER_AREA); bits = (g[:, 1:] > g[:, :-1]).flatten(); v = 0
            for bit in bits: v = (v << 1) | int(bit)
            if self.prev_dh is not None: feats["dhash"] = float(bin(v ^ self.prev_dh).count("1"))
            self.prev_dh = v; feats["ssim"] = 1.0 - float(_ssim(prev.mean(2), cur.mean(2), data_range=1.0))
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
        else: self.prev_e = emb1(f160)
        self.prev = cur; self.prev_gray = gray; row = []
        for n in SIG8:
            v = feats[n]; p1 = self.last_v.get(n, 0.0); p2 = self.prev2.get(n, 0.0); row += [v, max(v, p1), max(v, p1, p2), v - p1]
        self.prev2 = dict(self.last_v); self.last_v = dict(feats); return np.asarray(row, np.float32)

NUM_RE = re.compile(r"[0-9]+(?:[.,:/][0-9]+)*%?")
def ocr_frame(rgb):
    try:
        d = pytesseract.image_to_data(Image.fromarray(rgb), lang="eng", config="--psm 11", output_type=Output.DICT); toks = []; nums = []; regions = []
        Hh, Ww = rgb.shape[:2]
        for i in range(len(d["text"])):
            txt = (d["text"][i] or "").strip()
            try: conf = float(d["conf"][i])
            except Exception: conf = -1.0
            if txt and conf >= 45:
                nm = txt.upper().replace("O", "0").replace("I", "1").replace("L", "1") if re.fullmatch(r"[0-9OIL]+", txt) else txt
                toks.append(nm)
                for m in NUM_RE.findall(nm):
                    nums.append(m); cx = (d["left"][i] + d["width"][i] / 2) / Ww; cy = (d["top"][i] + d["height"][i] / 2) / Hh; regions.append("top" if cy < 1 / 3 else ("middle" if cy < 2 / 3 else "bottom"))
        return {"tokens": toks, "nums": sorted(set(nums)), "regions": regions}
    except Exception as e: return {"tokens": [], "nums": [], "regions": []}
def auroc(y, s):
    y = np.asarray(y); s = np.asarray(s); pos = s[y == 1]; neg = s[y == 0]
    if len(pos) == 0 or len(neg) == 0: return None
    order = np.argsort(s); ranks = np.empty(len(s)); ranks[order] = np.arange(1, len(s) + 1); return round(float((ranks[y == 1].sum() - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg))), 4)
def ap_score(y, s):
    order = np.argsort(-s); yy = np.asarray(y)[order]; tp = np.cumsum(yy); prec = tp / (np.arange(len(yy)) + 1.0); npos = int(np.sum(yy)); return round(float((prec * yy).sum() / npos), 4) if npos else None
def best_f1(y, s, grid=None):
    best = (0.5, -1)
    for th in (grid if grid is not None else np.linspace(0.02, 0.95, 94)):
        pred = (s >= th).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum()); f1 = 2 * tp / max(1, 2 * tp + fp + fn)
        if f1 > best[1]: best = (float(th), float(f1))
    return best
def f1_at(y, s, th):
    pred = (s >= th).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum()); p = tp / max(1, tp + fp); r = tp / max(1, tp + fn); return {"precision": round(p, 4), "recall": round(r, 4), "f1": round(2 * p * r / max(1e-9, p + r), 4)}

results = {"schema": "engawa-stage8-games-v1", "note": "OCR numeric-token changes = automatic proxy labels (NOT human GT). Stage8 visual model HGB8 was trained on films+overlays only (no game data). Frames sampled at 1 fps for first 90s per video (up to 120 frames).", "hgb_threshold_universal": HGB_THR, "videos": {}, "aggregate": {}}
t_all = time.time(); rows_all = []; review = []
for k, info in games_meta.items():
    if not info.get("downloaded"): continue
    p = Path(info.get("local_path", str(WORK / "games" / f"{k}.webm")))
    if not p.exists(): p = WORK / "games" / f"{k}.webm"
    if not p.exists(): log("missing " + k); continue
    t0 = time.time(); cmd = ["ffmpeg", "-loglevel", "error", "-i", str(p), "-t", "90", "-vf", "fps=1,scale=960:540", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
    proc = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = 960 * 540 * 3; frames = []
    while True:
        b = proc.stdout.read(nb)
        if len(b) < nb: break
        frames.append(np.frombuffer(b, np.uint8).reshape(540, 960, 3).copy())
    proc.wait()
    if len(frames) < 10: continue
    with cf.ThreadPoolExecutor(max_workers=2) as ex: ocr = list(ex.map(ocr_frame, frames))
    nums = [set(o["nums"]) for o in ocr]; y = np.zeros(len(frames), np.float32)
    for t in range(1, len(nums)):
        if (nums[t - 1] or nums[t]) and nums[t] != nums[t - 1]: y[t] = 1.0
    feat = StreamFeat(); X = np.stack([feat.step(cv2.resize(fr, (FW, FH), interpolation=cv2.INTER_AREA)) for fr in frames], 0)
    p_hgb = hgb.predict_proba(X)[:, 1].astype(np.float32); p_diff = X[:, 0]  # global_mae::v baseline
    reg_counts = defaultdict(int)
    for o in ocr:
        for r in o["regions"]: reg_counts[r] += 1
    yv = y[1:]; hv = p_hgb[1:]; dv = p_diff[1:]
    th_best_h, f1_best_h = best_f1(yv, hv); th_best_d, f1_best_d = best_f1(yv, dv)
    rec = {"game": info.get("game"), "title": info.get("title"), "n_frames": len(frames), "positive_rate": round(float(yv.mean()), 4), "frames_with_numeric": round(float(np.mean([len(n) > 0 for n in nums])), 4), "avg_numeric_tokens": round(float(np.mean([len(n) for n in nums])), 2),
           "ocr_numeric_regions": dict(reg_counts), "hgb8": {"auroc": auroc(yv, hv), "ap": ap_score(yv, hv), "f1_at_universal_thr": f1_at(yv, hv, HGB_THR), "best_f1_on_proxy_diagnostic": round(f1_best_h, 4), "best_thr_diagnostic": round(th_best_h, 3)}, "frame_diff_baseline": {"auroc": auroc(yv, dv), "ap": ap_score(yv, dv), "best_f1_on_proxy_diagnostic": round(f1_best_d, 4), "best_thr_diagnostic": round(th_best_d, 3)}, "ocr_sec": None, "elapsed_s": round(time.time() - t0, 1)}
    results["videos"][k] = rec
    for t in range(len(frames)):
        rows_all.append({"key": k, "game": info.get("game"), "t": t, "y": int(y[t]), "p_hgb": float(p_hgb[t]), "diff": float(p_diff[t]), "nums": ";".join(ocr[t]["nums"])[:80]})
        if y[t] == 1: review.append({"video_key": k, "game": info.get("game"), "t_s": t, "ocr_numeric_tokens": ";".join(ocr[t]["nums"])[:120], "status": "pending_human_review"})
    log(f"GAME {k} ({info.get('game')}) frames {len(frames)} pos {rec['positive_rate']} HGB AUROC {rec['hgb8']['auroc']} AP {rec['hgb8']['ap']} bestF1 {rec['hgb8']['best_f1_on_proxy_diagnostic']} | diff AUROC {rec['frame_diff_baseline']['auroc']} bestF1 {rec['frame_diff_baseline']['best_f1_on_proxy_diagnostic']} elapsed {rec['elapsed_s']}s")
    sj("games_s8.json", results)
yv = np.array([r["y"] for r in rows_all]); hv = np.array([r["p_hgb"] for r in rows_all]); dv = np.array([r["diff"] for r in rows_all])
th_bh, f1_bh = best_f1(yv, hv); th_bd, f1_bd = best_f1(yv, dv)
results["aggregate"] = {"n_videos": len(results["videos"]), "n_titles": len({v["game"] for v in results["videos"].values()}), "n_frames": len(yv), "positive_rate": round(float(yv.mean()), 4),
                        "hgb8": {"auroc": auroc(yv, hv), "ap": ap_score(yv, hv), "f1_at_universal_thr": f1_at(yv, hv, HGB_THR), "best_f1_on_proxy_diagnostic": round(f1_bh, 4)},
                        "frame_diff_baseline": {"auroc": auroc(yv, dv), "ap": ap_score(yv, dv), "best_f1_on_proxy_diagnostic": round(f1_bd, 4)},
                        "region_distribution": {r: sum(v["ocr_numeric_regions"].get(r, 0) for v in results["videos"].values()) for r in ["top", "middle", "bottom"]},
                        "note": "Descriptive per-video metrics use only 90 frames (89 transitions); aggregate pools all frames. HGB8 universal threshold from film calibration; diagnostic best-F1 tuned on proxy labels is NOT a deployment estimate."}
with open(OUT / "game_proxy_frames.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["key", "game", "t", "y", "p_hgb", "diff", "nums"]); w.writeheader(); w.writerows(rows_all)
with open(OUT / "game_ui_review_candidates.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.DictWriter(f, fieldnames=["video_key", "game", "t_s", "ocr_numeric_tokens", "status"]); w.writeheader(); w.writerows(review[:200])
results["elapsed_s"] = round(time.time() - t_all, 1); sj("games_s8.json", results); log("GAMES DONE " + str(results["elapsed_s"]))
print("FINAL_GAMES=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))})[:500])
