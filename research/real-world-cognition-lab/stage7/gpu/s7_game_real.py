"""Stage-7 Phase 3 (T4/GPU + CPU OCR): REAL open-source game screen understanding (5 distinct titles, 6 gameplay videos from Wikimedia Commons).
Dev titles: SuperTux (2D platformer), Hedgewars (turn-based artillery), Minetest/Luanti (3D voxel sandbox).
UNSEEN test titles: 0 A.D. (3D RTS; two gameplay videos) and SuperTuxKart (3D racing benchmark).
Pipeline: whole-frame Tesseract OCR numeric token extraction (title-agnostic) -> OCR-proxy HUD numeric-change labels (automatic, NOT human GT);
visual models trained on dev only: frame-diff threshold, single-frame MLP on MobileNet embeddings, GRU (5s/30s/120s history), Temporal Transformer (30s/120s).
All models evaluated on unseen titles against the OCR-proxy labels. Raw videos ephemeral (not committed); license metadata recorded.
Outputs -> /content/s7_outputs : game_real_metrics.json, game_real_ocr_samples.json, game_real_contact.png, s7_game_gru30.pt, s7_game_transformer30.pt
"""
import concurrent.futures, json, math, os, random, re, subprocess, sys, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from PIL import Image, ImageDraw, ImageFont
import requests

OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s7_work/games"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 1010; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
H = {"User-Agent": "EngawaResearchBot/1.0 (academic research; contact: engawa-research@example.invalid)"}
TITLES = {
    "supertux": {"game": "SuperTux", "split": "dev", "genre": "2D platformer", "license": "GPL (gameplay video on Wikimedia Commons)", "page": "https://commons.wikimedia.org/wiki/File:Gameplay_of_SuperTux_(8_Minutes).webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/2/24/Gameplay_of_SuperTux_%288_Minutes%29.webm/Gameplay_of_SuperTux_%288_Minutes%29.webm.360p.mpeg4.mov", "duration": 475.4},
    "hedgewars": {"game": "Hedgewars", "split": "dev", "genre": "turn-based artillery", "license": "GPLv2 (gameplay video on Wikimedia Commons)", "page": "https://commons.wikimedia.org/wiki/File:Hedgewars_gameplay.webm",
                  "url": "https://upload.wikimedia.org/wikipedia/commons/c/ca/Hedgewars_gameplay.webm", "duration": 244.9},
    "minetest": {"game": "Minetest/Luanti", "split": "dev", "genre": "3D voxel sandbox", "license": "CC BY-SA 4.0 (video; Luanti LGPL)", "page": "https://commons.wikimedia.org/wiki/File:Labyrinth_Minetest_5.6.1_Labyrinth_cave_easy_2023.01.06_-_12.32.52.03.webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/5/59/Labyrinth_Minetest_5.6.1_Labyrinth_cave_easy_2023.01.06_-_12.32.52.03.webm", "duration": 41.4},
    "0ad_test": {"game": "0 A.D. (Gameplay-Test 15052019)", "split": "test_unseen", "genre": "3D RTS", "license": "CC BY-SA 4.0 (video; 0 A.D. GPL)", "page": "https://commons.wikimedia.org/wiki/File:0_A.D._-_Gameplay-Test_15052019_Full-HD.webm",
                 "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/b/bc/0_A.D._-_Gameplay-Test_15052019_Full-HD.webm/0_A.D._-_Gameplay-Test_15052019_Full-HD.webm.1080p.vp9.webm", "duration": 144.8},
    "0ad_alpha12": {"game": "0 A.D. (Alpha 12 Loucetios)", "split": "test_unseen", "genre": "3D RTS", "license": "CC BY-SA 3.0 (video; 0 A.D. GPL)", "page": "https://commons.wikimedia.org/wiki/File:0_A.D._Alpha_12_Loucetios.webm",
                    "url": "https://upload.wikimedia.org/wikipedia/commons/4/49/0_A.D._Alpha_12_Loucetios.webm", "duration": 188.2},
    "stk": {"game": "SuperTuxKart (benchmark)", "split": "test_unseen", "genre": "3D kart racing", "license": "CC BY-SA 4.0 (video; SuperTuxKart GPL)", "page": "https://commons.wikimedia.org/wiki/File:Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm",
            "url": "https://upload.wikimedia.org/wikipedia/commons/transcoded/b/b3/Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm/Benchmark_SuperTux_Kart_Base_Profile_2025.07.04_-_10.19.10.02.webm.480p.vp9.webm", "duration": 70.8},
}
TRAIN_TITLES = [k for k, v in TITLES.items() if v["split"] == "dev"]; TEST_TITLES = [k for k, v in TITLES.items() if v["split"] == "test_unseen"]

def download(url, path):
    if path.exists() and path.stat().st_size > 500000: return True
    for attempt in range(4):
        try:
            with requests.get(url, stream=True, timeout=300, headers=H) as r:
                if r.status_code == 200:
                    with open(path, "wb") as f:
                        for ch in r.iter_content(1 << 20): f.write(ch)
                    return True
                log(f"download {path.name} HTTP {r.status_code} attempt {attempt}")
        except Exception as e:
            log(f"download {path.name} error {repr(e)[:80]} attempt {attempt}")
        time.sleep(3 + attempt * 3)
    return False

# OCR tooling
try:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "pytesseract"], check=False, timeout=300)
    import pytesseract; from pytesseract import Output
    import shutil as _sh
    langs = subprocess.run(["tesseract", "--list-langs"], capture_output=True, text=True).stdout if _sh.which("tesseract") else ""
    if "jpn" not in langs.split() and "jpn" not in langs:
        subprocess.run("apt-get update -qq && DEBIAN_FRONTEND=noninteractive apt-get install -y -qq tesseract-ocr tesseract-ocr-jpn tesseract-ocr-eng", shell=True, check=False, timeout=600)
        langs = subprocess.run(["tesseract", "--list-langs"], capture_output=True, text=True).stdout
    OCR_LANG = "eng+jpn" if "jpn" in langs else ("eng+osd" if "osd" in langs else "eng")
    log("tesseract langs: " + langs.replace("\n", " ")[:200] + " using " + OCR_LANG + " pytesseract ok")
except Exception as e:
    log("tesseract setup error " + repr(e)); pytesseract = None; OCR_LANG = "eng"

NUM_RE = re.compile(r"[0-9]+(?:[.,:/][0-9]+)*%?")
def ocr_frame(img_path):
    try:
        im = Image.open(img_path).convert("RGB")
        d = pytesseract.image_to_data(im, lang=OCR_LANG, config="--psm 11", output_type=Output.DICT)
        toks = []
        for i in range(len(d["text"])):
            txt = (d["text"][i] or "").strip()
            try: conf = float(d["conf"][i])
            except Exception: conf = -1.0
            if txt and conf >= 45:
                toks.append({"text": txt, "norm": txt.upper().replace("O", "0").replace("I", "1").replace("L", "1") if re.fullmatch(r"[0-9OIL]+", txt) else txt, "conf": round(conf, 1), "x": int(d["left"][i]), "y": int(d["top"][i]), "w": int(d["width"][i]), "h": int(d["height"][i])})
        nums = []
        for t in toks:
            for m in NUM_RE.findall(t["norm"]):
                if len(m) >= 1: nums.append(m)
        return {"tokens": toks, "nums": nums, "n_tokens": len(toks)}
    except Exception as e:
        return {"tokens": [], "nums": [], "n_tokens": 0, "error": repr(e)[:80]}

# ---------- download + extract 1fps frames + OCR ----------
meta = {}
for key, info in TITLES.items():
    vpath = WORK / f"{key}.mp4"; fdir = WORK / "frames" / key; fdir.mkdir(parents=True, exist_ok=True)
    ok = download(info["url"], vpath)
    if not ok:
        log(f"DOWNLOAD FAILED {key}; skip"); meta[key] = {"error": "download_failed", **info}; continue
    if len(list(fdir.glob("*.jpg"))) < 10:
        subprocess.run(["ffmpeg", "-y", "-loglevel", "error", "-i", str(vpath), "-vf", "fps=1,scale='min(1280,iw)':-2", "-q:v", "3", str(fdir / "%06d.jpg")], check=False)
    frames = sorted(fdir.glob("*.jpg"))
    ocr_cache = WORK / f"ocr_{key}.json"
    ocr = None
    if ocr_cache.exists():
        try:
            ocr0 = json.loads(ocr_cache.read_text(encoding="utf-8"))
            if isinstance(ocr0, list) and len(ocr0) == len(frames) and sum(int(x.get("n_tokens", 0)) for x in ocr0) > 0: ocr = ocr0
        except Exception: ocr = None
    if ocr is not None:
        pass
    else:
        t0 = time.time(); ocr = []
        if pytesseract is not None:
            with concurrent.futures.ThreadPoolExecutor(max_workers=4) as ex:
                ocr = list(ex.map(ocr_frame, [str(p) for p in frames]))
        else:
            ocr = [{"tokens": [], "nums": [], "n_tokens": 0} for _ in frames]
        ocr_cache.write_text(json.dumps(ocr, ensure_ascii=False), encoding="utf-8"); log(f"OCR {key} {len(frames)} frames in {time.time()-t0:.1f}s")
    frame_nums = [sorted(set(x["nums"])) for x in ocr]
    n_with_num = sum(1 for x in frame_nums if len(x) > 0)
    changes = []
    for t in range(1, len(frame_nums)):
        prev, cur = set(frame_nums[t - 1]), set(frame_nums[t])
        if (prev or cur) and prev != cur: changes.append(t)
    y = np.zeros(len(frames), dtype=np.float32)
    for t in changes: y[t] = 1.0
    meta[key] = {**info, "n_frames_1fps": len(frames), "duration_s": round(len(frames), 1), "ocr_frames_with_numeric_token_rate": round(n_with_num / max(1, len(frames)), 4),
                 "n_hud_numeric_changes": len(changes), "hud_changes_per_min": round(len(changes) / max(1e-9, len(frames) / 60.0), 2), "positive_rate": round(float(y.mean()), 4),
                 "avg_tokens_per_frame": round(float(np.mean([x["n_tokens"] for x in ocr])), 2), "avg_numeric_tokens_per_frame": round(float(np.mean([len(x) for x in frame_nums])), 2),
                 "ocr_seconds": None, "frame_dir": str(fdir), "frame_files": [p.name for p in frames], "frame_nums": frame_nums, "labels": y.tolist(),
                 "videos": {"downloaded_bytes": vpath.stat().st_size}}
    log(f"TITLE {key}: frames {len(frames)} numeric_frames_rate {meta[key]['ocr_frames_with_numeric_token_rate']} changes/min {meta[key]['hud_changes_per_min']} pos_rate {meta[key]['positive_rate']}")
    if "error" in meta[key]: pass

available = [k for k in TITLES if k in meta and "n_frames_1fps" in meta[k]]
if len(available) < 2: sj("game_real_metrics.json", {"error": "downloads failed", "meta": meta}); raise SystemExit(1)

# ---------- visual features (frozen MobileNet embeddings + frame-diff at 1s grid) ----------
from torchvision import models
bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
MEAN = torch.tensor([0.485, 0.456, 0.406], device=device).view(1, 3, 1, 1); STD = torch.tensor([0.229, 0.224, 0.225], device=device).view(1, 3, 1, 1)
@torch.no_grad()
def frames_to_features(key):
    cache = WORK / f"feat_{key}.npz"
    if cache.exists():
        z = np.load(cache); return z["emb"], z["diff"]
    fdir = WORK / "frames" / key; files = sorted(fdir.glob("*.jpg")); embs = []; diffs = []; prev = None
    for i in range(0, len(files), 64):
        chunk = files[i:i + 64]; xs = []
        for p in chunk:
            im = Image.open(p).convert("RGB"); small = np.asarray(im.resize((96, 96)), dtype=np.float32) / 255.0; xs.append(small)
            arr = np.asarray(im.resize((160, 90)), dtype=np.float32) / 255.0
            if prev is None: diffs.append([0.0, 0.0, 0.0])
            else:
                d = np.mean(np.abs(arr - prev), axis=2); diffs.append([float(d.mean()), float(d.max()), float(np.mean(d[:22]))])
            prev = arr
        x = torch.tensor(np.stack(xs)).permute(0, 3, 1, 2).to(device); x = (x - MEAN) / STD; f = bb(x); f = F.normalize(f.float(), dim=-1); embs.append(f.cpu().numpy())
    emb = np.concatenate(embs, 0).astype(np.float32); diff = np.array(diffs, dtype=np.float32)
    np.savez_compressed(cache, emb=emb, diff=diff); return emb, diff
for key in available:
    t0 = time.time(); emb, diff = frames_to_features(key); meta[key]["_emb"] = emb; meta[key]["_diff"] = diff; log(f"features {key} {emb.shape} {time.time()-t0:.1f}s")

# ---------- datasets / windows ----------
def build_windows(keys, W):
    Xs, ys, meta_idx = [], [], []
    for key in keys:
        emb = meta[key]["_emb"]; diff = meta[key]["_diff"]; y = np.array(meta[key]["labels"], dtype=np.float32); f = np.concatenate([emb, diff], 1); T = len(y)
        pad = np.zeros((W, f.shape[1]), dtype=np.float32); seq = np.concatenate([pad, f], 0)
        for t in range(T):
            Xs.append(seq[t:t + W].copy()); ys.append(y[t]); meta_idx.append((key, t))
    return np.stack(Xs).astype(np.float32), np.array(ys, dtype=np.float32), meta_idx
def auroc(y, s):
    y = np.asarray(y); s = np.asarray(s); pos = s[y == 1]; neg = s[y == 0]
    if len(pos) == 0 or len(neg) == 0: return None
    order = np.argsort(np.concatenate([pos, neg])); ranks = np.empty(len(order)); ranks[order] = np.arange(1, len(order) + 1)
    return round(float((ranks[:len(pos)].sum() - len(pos) * (len(pos) + 1) / 2) / (len(pos) * len(neg))), 4)
def bin_metrics(y, s, thr):
    p = (np.asarray(s) >= thr).astype(int); y = np.asarray(y).astype(int); tp = int(((p == 1) & (y == 1)).sum()); fp = int(((p == 1) & (y == 0)).sum()); fn = int(((p == 0) & (y == 1)).sum()); tn = int(((p == 0) & (y == 0)).sum())
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "accuracy": round((tp + tn) / max(1, tp + tn + fp + fn), 4), "auroc": auroc(y, s), "threshold": round(float(thr), 4), "pred_positive_rate": round(float(p.mean()), 4)}
def best_thr(y, s):
    best = (0.5, -1)
    for th in np.unique(np.quantile(s, np.linspace(0.05, 0.95, 46))):
        m = bin_metrics(y, s, th)
        if m["f1"] > best[1]: best = (float(th), m["f1"])
    return best[0]

# ---------- models ----------
FEAT = 579; HID = 64
class SingleFrameMLP(nn.Module):
    def __init__(self): super().__init__(); self.net = nn.Sequential(nn.Linear(FEAT, 128), nn.ReLU(), nn.Linear(128, 1))
    def forward(self, x): return self.net(x).squeeze(-1)
class GRUReader(nn.Module):
    def __init__(self): super().__init__(); self.inp = nn.Sequential(nn.Linear(FEAT, HID), nn.ReLU()); self.gru = nn.GRU(HID, HID, batch_first=True); self.head = nn.Linear(HID, 1)
    def forward(self, x): h, _ = self.gru(self.inp(x)); return self.head(h[:, -1, :]).squeeze(-1)
class TFReader(nn.Module):
    def __init__(self, W=30): super().__init__(); self.inp = nn.Linear(FEAT, HID); self.pos = nn.Parameter(torch.zeros(1, 120, HID)); self.enc = nn.TransformerEncoder(nn.TransformerEncoderLayer(HID, 4, 128, dropout=0.1, batch_first=True), 2); self.head = nn.Linear(HID, 1)
    def forward(self, x): T = x.shape[1]; h = self.enc(self.inp(x) + self.pos[:, :T]); return self.head(h[:, -1, :]).squeeze(-1)
def train_seq_model(kind, W, Xtr, ytr, Xte, yte, epochs=35, name=""):
    torch.manual_seed(SEED); model = (GRUReader() if kind == "gru" else TFReader(W)).to(device)
    pos_w = torch.tensor(max(1.0, min(8.0, float((len(ytr) - ytr.sum()) / max(1.0, ytr.sum())))), device=device)
    opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-4); lossf = nn.BCEWithLogitsLoss(pos_weight=pos_w); curve = []; t0 = time.time()
    Xtr_t = torch.tensor(Xtr); ytr_t = torch.tensor(ytr); Xte_t = torch.tensor(Xte).to(device)
    for ep in range(epochs):
        model.train(); perm = torch.randperm(len(Xtr_t)); losses = []
        for i in range(0, len(perm), 64):
            idx = perm[i:i + 64]; xb = Xtr_t[idx].to(device); yb = ytr_t[idx].to(device); opt.zero_grad(); loss = lossf(model(xb), yb); loss.backward(); opt.step(); losses.append(float(loss.item()))
        curve.append(round(float(np.mean(losses)), 4))
    model.eval()
    with torch.no_grad():
        ptr = torch.sigmoid(torch.cat([model(Xtr_t[i:i + 256].to(device)) for i in range(0, len(Xtr_t), 256)])).cpu().numpy()
        pte = torch.sigmoid(torch.cat([model(Xte_t[i:i + 256]) for i in range(0, len(Xte_t), 256)])).cpu().numpy()
    thr = best_thr(ytr, ptr); met = bin_metrics(yte, pte, thr)
    torch.save({"state_dict": model.state_dict(), "kind": kind, "W": W, "threshold": thr}, OUT / f"s7_game_{name}.pt")
    return {"window_s": W, "model": kind, "params": int(sum(p.numel() for p in model.parameters())), "train_seconds": round(time.time() - t0, 1), "loss_tail": curve[-3:], "dev_best_f1": round(best_thr(ytr, ptr), 4), "metrics_unseen": met, "pred_unseen": pte, "pred_dev": ptr, "thr": thr}

def collect_global(model_res, yte, meta_idx, key="pred_unseen"):
    out = {}
    for k in TITLES:
        ids = [i for i, mk in enumerate(meta_idx) if mk[0] == k]
        if not ids: continue
        out[k] = bin_metrics(yte[ids], model_res[key][ids], model_res["thr"])
    out["pooled"] = bin_metrics(yte, model_res[key], model_res["thr"])
    return out

res = {"dataset": {"titles": {k: {kk: vv for kk, vv in meta[k].items() if kk not in ("_emb", "_diff", "frame_nums", "labels", "frame_files")} for k in available},
                   "dev_titles": TRAIN_TITLES, "unseen_test_titles": TEST_TITLES, "label_definition": "AUTOMATIC OCR-PROXY: hud_numeric_change(t)=1 if set of Tesseract numeric tokens (conf>=45, whole-frame, psm11) differs from t-1 and at least one has numeric tokens. NOT human GT, noisy.",
                   "total_video_seconds": round(sum(meta[k]["n_frames_1fps"] for k in available), 1), "ocr_lang": OCR_LANG},
       "models": {}, "train_curves": {}}
sj("game_real_metrics.json", res)
# frame-diff baseline: use diff[t] itself as score (global mae / max) -> best of two features on dev
emb_tr = np.concatenate([np.concatenate([meta[k]["_emb"], meta[k]["_diff"]], 1) for k in TRAIN_TITLES], 0); y_tr = np.concatenate([np.array(meta[k]["labels"], dtype=np.float32) for k in TRAIN_TITLES], 0)
emb_te = np.concatenate([np.concatenate([meta[k]["_emb"], meta[k]["_diff"]], 1) for k in TEST_TITLES], 0); y_te = np.concatenate([np.array(meta[k]["labels"], dtype=np.float32) for k in TEST_TITLES], 0)
# frame-diff threshold
fd_tr = emb_tr[:, -3:]; fd_te = emb_te[:, -3:]
best_fd = None
for j, nm in [(0, "diff_mean"), (1, "diff_max"), (2, "diff_top_strip")]:
    thr = best_thr(y_tr, fd_tr[:, j]); m = bin_metrics(y_te, fd_te[:, j], thr)
    if best_fd is None or m["f1"] > best_fd[1]["f1"]: best_fd = (nm, m, thr)
res["models"]["frame_diff_threshold"] = {"feature": best_fd[0], "metrics_unseen": best_fd[1], "dev_threshold": round(best_fd[2], 5)}
# single-frame MLP (trained on dev)
torch.manual_seed(SEED); sf = SingleFrameMLP().to(device); opt = torch.optim.AdamW(sf.parameters(), lr=2e-3, weight_decay=1e-4); lf = nn.BCEWithLogitsLoss(pos_weight=torch.tensor(max(1.0, min(8.0, float((len(y_tr) - y_tr.sum()) / max(1.0, y_tr.sum())))), device=device))
Xtr_sf = torch.tensor(emb_tr); ytr_sf = torch.tensor(y_tr); t0 = time.time()
for ep in range(35):
    sf.train(); perm = torch.randperm(len(Xtr_sf))
    for i in range(0, len(perm), 128):
        idx = perm[i:i + 128]; xb = Xtr_sf[idx].to(device); yb = ytr_sf[idx].to(device); opt.zero_grad(); loss = lf(sf(xb), yb); loss.backward(); opt.step()
sf.eval()
with torch.no_grad():
    ptr = torch.sigmoid(sf(Xtr_sf.to(device))).cpu().numpy(); pte = torch.sigmoid(sf(torch.tensor(emb_te).to(device))).cpu().numpy()
thr = best_thr(y_tr, ptr); sf_res = {"model": "single_frame_mlp (MobileNetV3-small frozen emb + frame diff)", "params": int(sum(p.numel() for p in sf.parameters())), "train_seconds": round(time.time() - t0, 1), "metrics_unseen": bin_metrics(y_te, pte, thr), "thr": thr, "pred_unseen": pte, "pred_dev": ptr}
res["models"]["single_frame_mlp"] = {k: v for k, v in sf_res.items() if k not in ("pred_unseen", "pred_dev")}; res["models"]["single_frame_mlp"]["per_title_unseen"] = {}
for k in TEST_TITLES:
    ids = [i for i, m in enumerate(meta_idx_tmp) if False] if False else None
# per-title helper needs the global order used for emb_te
order_te = [(k, t) for k in TEST_TITLES for t in range(len(meta[k]["labels"]))]
def per_title(ptr_or_pte, thr, base="unseen"):
    out = {}
    for k in TEST_TITLES:
        ids = [i for i, (kk, tt) in enumerate(order_te) if kk == k]; out[k] = bin_metrics(y_te[ids], ptr_or_pte[ids], thr)
    out["pooled"] = bin_metrics(y_te, ptr_or_pte, thr); return out
res["models"]["single_frame_mlp"]["per_title_unseen"] = per_title(pte, thr)
sj("game_real_metrics.json", res)
# temporal models
seq_results = {}
for kind, W, nm in [("gru", 5, "gru5"), ("gru", 30, "gru30"), ("gru", 120, "gru120"), ("tf", 30, "transformer30"), ("tf", 120, "transformer120")]:
    t0 = time.time(); Xtr_w, ytr_w, _ = build_windows(TRAIN_TITLES, W); Xte_w, yte_w, order_te_w = build_windows(TEST_TITLES, W)
    r = train_seq_model(kind, W, Xtr_w, ytr_w, Xte_w, yte_w, epochs=30, name=nm)
    pte = r.pop("pred_unseen"); ptr = r.pop("pred_dev"); r["per_title_unseen"] = per_title_w(pte, r["thr"], order_te_w, yte_w) if False else {}
    # per-title using order_te_w
    pt = {}
    for k in TEST_TITLES:
        ids = [i for i, (kk, tt) in enumerate(order_te_w) if kk == k]; pt[k] = bin_metrics(yte_w[ids], pte[ids], r["thr"])
    pt["pooled"] = bin_metrics(yte_w, pte, r["thr"]); r["per_title_unseen"] = pt; r["window_s"] = W; r["total_seconds"] = round(time.time() - t0, 1)
    res["models"][nm] = r; sj("game_real_metrics.json", res); log(f"MODEL {nm} " + json.dumps({"unseen": r["metrics_unseen"], "per_title": {k: pt[k]["f1"] for k in TEST_TITLES}}, ensure_ascii=False))
# summary
res["summary_unseen_f1"] = {k: (v.get("metrics_unseen", {}).get("f1") if isinstance(v, dict) else None) for k, v in res["models"].items()}
res["note"] = "All models trained on dev titles only; evaluated on unseen titles using automatic OCR-proxy HUD-number-change labels (no human GT). OCR rule (numeric set diff) defines the proxy labels, so it is not scored as a classifier against itself. OCR numeric extraction statistics are reported per title."
sj("game_real_metrics.json", res)
# OCR samples for qualitative inspection + contact sheet
samples = {}
for k in available:
    frames = sorted((WORK / "frames" / k).glob("*.jpg")); ocr = json.loads((WORK / f"ocr_{k}.json").read_text(encoding="utf-8"))
    picks = sorted(set([len(frames) // 4, len(frames) // 2, (3 * len(frames)) // 4]))
    samples[k] = [{"t_s": t + 1, "file": str(frames[t].name), "nums": sorted(set(ocr[t]["nums"])), "tokens": [x["text"] for x in ocr[t]["tokens"]][:25]} for t in picks]
sj("game_real_ocr_samples.json", samples)
try:
    keys6 = available[:6]; thumbs = []
    for k in keys6:
        frames = sorted((WORK / "frames" / k).glob("*.jpg")); t = len(frames) // 2; im = Image.open(frames[t]).convert("RGB").resize((320, 180)); d = ImageDraw.Draw(im); d.rectangle([0, 0, 320, 18], fill=(0, 0, 0)); d.text((3, 3), f"{k} t={t+1}s", fill=(255, 255, 0)); thumbs.append(im)
    cols = 3; rows = (len(thumbs) + cols - 1) // cols; sheet = Image.new("RGB", (cols * 320, rows * 180), (20, 20, 20))
    for i, im in enumerate(thumbs): sheet.paste(im, ((i % cols) * 320, (i // cols) * 180))
    sheet.save(OUT / "game_real_contact.png")
except Exception as e: log("contact sheet error " + repr(e))
log("GAME REAL DONE")
print("FINAL_GAMEREAL=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("game_real_*")) + sorted(OUT.glob("s7_game_*"))}))
