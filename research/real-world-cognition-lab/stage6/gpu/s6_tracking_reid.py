"""Stage-6 GPU Task A (T4): real MOT17 pedestrian tracking + lightweight ReID learning.
Uses MOT17 train sequences 02/05 for ReID training and 10/13 as held-out evaluation.
Compares Kalman+IoU / ByteTrack-like / BoT-SORT-like / OC-SORT-like / DeepSORT-like
trackers and ReID embeddings (color, ImageNet MobileNetV3, triplet/SupCon/CE heads).
Saves checkpoints/metrics to /content/s6_outputs for immediate download. Raw MOT17 media
ephemeral (not committed)."""
import gc, json, math, os, random, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from torchvision import models, transforms
from PIL import Image
from scipy.optimize import linear_sum_assignment

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s6_work"); WORK.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(name, obj): (OUT / name).write_text(json.dumps(obj, ensure_ascii=False, indent=2), encoding="utf-8")
def cleanup(): gc.collect(); torch.cuda.empty_cache() if torch.cuda.is_available() else None
rng = random.Random(606); np.random.seed(606); torch.manual_seed(606)

TRAIN_SEQS = ["MOT17-02-FRCNN", "MOT17-05-FRCNN"]
TEST_SEQS = ["MOT17-10-FRCNN", "MOT17-13-FRCNN"]
try:
    from huggingface_hub import snapshot_download
    patterns = []
    for seq in TRAIN_SEQS + TEST_SEQS:
        patterns += [f"train/{seq}/img1/*", f"train/{seq}/gt/*", f"train/{seq}/det/*", f"train/{seq}/seqinfo.ini"]
    t0 = time.time(); root = snapshot_download(repo_id="Lekim89/MOT17", repo_type="dataset", allow_patterns=patterns, local_dir=str(WORK / "mot17"))
    log(f"MOT17 snapshot ready {time.time()-t0:.1f}s -> {root}")
except Exception as e:
    import traceback; log("DOWNLOAD ERROR " + repr(e) + traceback.format_exc()[-1000:]); raise

def load_gt(seq):
    p = WORK / "mot17" / "train" / seq / "gt" / "gt.txt"
    out = defaultdict(list)  # frame -> (id,x,y,w,h)
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 8: continue
        fr = int(float(c[0])); i = int(float(c[1])); x, y, w, h = [float(v) for v in c[2:6]]; conf = float(c[6]); cls = int(float(c[7])); vis = float(c[8]) if len(c) > 8 else 1.0
        if cls != 1 or conf <= 0 or w <= 1 or h <= 1: continue
        out[fr].append((i, x, y, w, h, vis))
    return out

def load_det(seq):
    p = WORK / "mot17" / "train" / seq / "det" / "det.txt"
    out = defaultdict(list)
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 7: continue
        fr = int(float(c[0])); x, y, w, h = [float(v) for v in c[2:6]]; score = float(c[6])
        if w <= 1 or h <= 1: continue
        out[fr].append((x, y, w, h, score))
    return out

def seq_img(seq, fr):
    return WORK / "mot17" / "train" / seq / "img1" / f"{fr:06d}.jpg"

# ---------------- backbone (ImageNet MobileNetV3 small) ----------------
device = "cuda" if torch.cuda.is_available() else "cpu"
bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1)
bb.classifier = nn.Identity(); bb = bb.to(device).eval()
for p in bb.parameters(): p.requires_grad_(False)
feature_dim = None
tf = transforms.Compose([transforms.Resize((128, 64)), transforms.ToTensor(), transforms.Normalize([0.485, 0.456, 0.406], [0.229, 0.224, 0.225])])
def extract_batches(imgs_pils, batch=96):
    """returns L2-normalized raw MobileNetV3 features (float32 numpy)"""
    global feature_dim
    out = []
    with torch.no_grad():
        for i in range(0, len(imgs_pils), batch):
            x = torch.stack([tf(im) for im in imgs_pils[i:i + batch]]).to(device)
            f = bb(x)
            if feature_dim is None: feature_dim = int(f.shape[1])
            f = F.normalize(f.float(), dim=-1)
            out.append(f.cpu().numpy())
    return np.concatenate(out, 0) if out else np.zeros((0, feature_dim or 576), dtype=np.float32)

def color_hist(pils):
    out = []
    for im in pils:
        a = np.asarray(im.resize((32, 64)), dtype=np.float32) / 255.0
        h = []
        for ch in range(3):
            hist, _ = np.histogram(a[:, :, ch], bins=16, range=(0, 1)); h.append(hist.astype(np.float32) / max(1, hist.sum()))
        v = np.concatenate(h); v = v / max(1e-9, np.linalg.norm(v)); out.append(v)
    return np.array(out, dtype=np.float32) if out else np.zeros((0, 48), dtype=np.float32)

def crop_pil(pil, box):
    W, H = pil.size; x, y, w, h = box; x1 = int(max(0, x)); y1 = int(max(0, y)); x2 = int(min(W, x + w)); y2 = int(min(H, y + h))
    if x2 - x1 < 2 or y2 - y1 < 2: return None
    return pil.crop((x1, y1, x2, y2))

# ---------------- build training embedding dataset from train seqs ----------------
log("extracting training GT crop embeddings")
train_feats = []; train_ids = []; train_colors = []
id_global = {}; next_gid = 0
for seq in TRAIN_SEQS:
    gt = load_gt(seq); id_frames = defaultdict(list)
    for fr, rows in gt.items():
        for (i, x, y, w, h, vis) in rows: id_frames[i].append(fr)
    # limit crops per identity
    selected = {}
    for i, frames in id_frames.items():
        if len(frames) < 3: continue
        if i not in id_global: id_global[i] = next_gid; next_gid += 1
        pick = sorted(rng.sample(frames, min(14, len(frames))))
        selected[i] = pick
    # loop frames
    frames_needed = sorted(set(f for p in selected.values() for f in p))
    for fr in frames_needed:
        p = seq_img(seq, fr)
        if not p.exists(): continue
        pil = Image.open(p).convert("RGB"); rows = {r[0]: r for r in gt.get(fr, [])}
        pils = []; ids = []
        for i, fl in selected.items():
            if fr in fl and i in rows:
                c = crop_pil(pil, rows[i][1:5])
                if c is not None: pils.append(c); ids.append(id_global[i])
        if pils:
            feats = extract_batches(pils); cols = color_hist(pils)
            train_feats.append(feats); train_colors.append(cols); train_ids += ids
    log(f"train seq {seq} crops so far {sum(len(x) for x in train_feats)}")
train_feats = np.concatenate(train_feats, 0); train_colors = np.concatenate(train_colors, 0); train_ids = np.array(train_ids)
n_ids = len(id_global); log(f"training crops {len(train_ids)} ids {n_ids} dim {train_feats.shape[1]}")
# save raw features for reuse
np.savez_compressed(OUT / "reid_train_features.npz", feats=train_feats, colors=train_colors, ids=train_ids, n_ids=n_ids)

class Head(nn.Module):
    def __init__(self, in_dim, n_ids, hid=256, out=128):
        super().__init__(); self.net = nn.Sequential(nn.Linear(in_dim, hid), nn.BatchNorm1d(hid), nn.ReLU(), nn.Linear(hid, out)); self.cls = nn.Linear(out, n_ids)
    def forward(self, x, classify=False):
        z = self.net(x); zn = F.normalize(z, dim=-1)
        return (self.cls(z), zn) if classify else zn

def batch_hard_triplet(emb, labels, margin=0.3):
    D = torch.cdist(emb, emb); same = labels[:, None] == labels[None, :]; eye = torch.eye(len(labels), dtype=torch.bool, device=emb.device)
    pos = D.masked_fill(~same | eye, -1e9).max(1).values
    neg = D.masked_fill(same | eye, 1e9).min(1).values
    loss = F.relu(pos - neg + margin); valid = (neg < 1e8) & (pos > -1e8)
    return loss[valid].mean() if valid.any() else emb.sum() * 0.0

def supcon_loss(emb, labels, temp=0.1):
    sim = emb @ emb.T / temp; n = len(emb); eye = torch.eye(n, dtype=torch.bool, device=emb.device)
    sim = sim.masked_fill(eye, -1e9); logp = sim - torch.logsumexp(sim, dim=1, keepdim=True)
    pos = (labels[:, None] == labels[None, :]) & (~eye)
    return (-(logp * pos).sum(1) / pos.sum(1).clamp(min=1)).mean()

def sample_batch(P=16, K=4):
    ids = np.unique(train_ids); chosen = np.random.choice(ids, size=min(P, len(ids)), replace=False); idx = []
    for i in chosen:
        ci = np.where(train_ids == i)[0]; idx += list(np.random.choice(ci, size=K, replace=len(ci) < K))
    return torch.tensor(train_feats[idx], device=device), torch.tensor(train_ids[idx], device=device)

def train_head(mode, steps=900):
    model = Head(train_feats.shape[1], n_ids).to(device); opt = torch.optim.AdamW(model.parameters(), lr=2e-3, weight_decay=1e-3)
    lossf = nn.CrossEntropyLoss()
    model.train(); losses = []
    for st in range(steps):
        x, y = sample_batch(); opt.zero_grad()
        if mode == "triplet":
            z = model(x); loss = batch_hard_triplet(z, y)
        elif mode == "supcon":
            z = model(x); loss = supcon_loss(z, y)
        else:
            logits, z = model(x, classify=True); loss = lossf(logits, y) + 0.1 * batch_hard_triplet(z, y)
        loss.backward(); opt.step(); losses.append(float(loss.item()))
        if st % 300 == 0: log(f"train {mode} step {st} loss {np.mean(losses[-50:]):.4f}")
    model.eval(); return model.state_dict(), round(float(np.mean(losses[-50:])), 4)

heads = {}; head_bytes = {}
for mode in ["triplet", "supcon", "ce"]:
    t0 = time.time(); sd, loss = train_head(mode, steps=900); heads[mode] = sd
    path = OUT / f"reid_head_{mode}.pt"; torch.save(sd, path); head_bytes[mode] = path.stat().st_size
    log(f"trained {mode} loss {loss:.4f} {time.time()-t0:.1f}s bytes {head_bytes[mode]}")
# also save backbone bytes
try:
    bb_path = OUT / "mobilenetv3_small_backbone_state.pt"; torch.save(bb.state_dict(), bb_path); bb_bytes = bb_path.stat().st_size
except Exception as e:
    log("backbone save error " + repr(e)); bb_bytes = None

def transform_heads(raw, color, name):
    if name == "color": return color / np.maximum(1e-9, np.linalg.norm(color, axis=1, keepdims=True))
    if name == "mobilenet_raw": return raw
    sd = heads[name]; m = Head(raw.shape[1], n_ids).to(device); m.load_state_dict(sd); m.eval()
    outs = []
    with torch.no_grad():
        for i in range(0, len(raw), 512): outs.append(m(torch.tensor(raw[i:i + 512], device=device)).cpu().numpy())
    return np.concatenate(outs, 0)

# ---------------- feature extraction for eval sequences: detections + GT boxes ----------------
log("extracting detections & GT features for eval sequences")
eval_data = {}
for seq in TEST_SEQS:
    t0 = time.time(); det = load_det(seq); gt = load_gt(seq)
    frames = sorted(set(det.keys()) | set(gt.keys()))
    per_frame = {}; det_crops_total = 0; gt_crops_total = 0
    det_feats_raw = []; det_feats_color = []; gt_feats_raw = []; gt_feats_color = []; gt_feat_offsets = {}
    for fr in frames:
        p = seq_img(seq, fr)
        if not p.exists(): continue
        pil = Image.open(p).convert("RGB")
        drows = det.get(fr, []); gdrows = gt.get(fr, [])
        dpils = []; dvalid = []
        for r in drows:
            c = crop_pil(pil, r[:4])
            if c is not None: dpils.append(c); dvalid.append(r)
        gpils = []; gvalid = []
        for r in gdrows:
            c = crop_pil(pil, r[1:5])
            if c is not None: gpils.append(c); gvalid.append(r)
        dfr = extract_batches(dpils) if dpils else np.zeros((0, feature_dim), dtype=np.float32)
        dcol = color_hist(dpils) if dpils else np.zeros((0, 48), dtype=np.float32)
        gfr = extract_batches(gpils) if gpils else np.zeros((0, feature_dim), dtype=np.float32)
        gcol = color_hist(gpils) if gpils else np.zeros((0, 48), dtype=np.float32)
        det_feats_raw.append(dfr); det_feats_color.append(dcol); det_crops_total += len(dpils)
        gt_feats_raw.append(gfr); gt_feats_color.append(gcol); gt_crops_total += len(gpils)
        per_frame[fr] = {"det": [(r[0], r[1], r[2], r[3]) for r in dvalid], "det_scores": [r[4] for r in dvalid], "det_slices": (len(dfr),), "gt": [(int(g[0]), g[1], g[2], g[3], g[4], g[5]) for g in gvalid],
                         "det_idx": None}
    # store arrays + frame index boundaries
    det_raw = np.concatenate(det_feats_raw, 0) if det_feats_raw else np.zeros((0, feature_dim), dtype=np.float32)
    det_col = np.concatenate(det_feats_color, 0) if det_feats_color else np.zeros((0, 48), dtype=np.float32)
    gt_raw = np.concatenate(gt_feats_raw, 0) if gt_feats_raw else np.zeros((0, feature_dim), dtype=np.float32)
    gt_col = np.concatenate(gt_feats_color, 0) if gt_feats_color else np.zeros((0, 48), dtype=np.float32)
    # build per-frame offsets in flat arrays
    off_d = 0; off_g = 0
    for fr in frames:
        if fr not in per_frame: continue
        nd = len(per_frame[fr]["det"]); ng = len(per_frame[fr]["gt"])
        per_frame[fr]["det_idx"] = off_d; off_d += nd; per_frame[fr]["gt_idx"] = off_g; off_g += ng
    eval_data[seq] = {"frames": frames, "per_frame": per_frame, "det_raw": det_raw, "det_col": det_col, "gt_raw": gt_raw, "gt_col": gt_col}
    log(f"eval seq {seq} frames {len(frames)} dets {det_crops_total} gt {gt_crops_total} {time.time()-t0:.1f}s")
    # save per-seq features compact
    np.savez_compressed(OUT / f"eval_feats_{seq}.npz", det_raw=det_raw.astype(np.float16), det_col=det_col.astype(np.float16), gt_raw=gt_raw.astype(np.float16), gt_col=gt_col.astype(np.float16))

# ---------------- ReID embedding quality on held-out GT crops (rank1/mAP within sequence) ----------------
def reid_rank_metrics(seq, emb_name):
    d = eval_data[seq]; raw = d["gt_raw"]; col = d["gt_col"]; embs = transform_heads(raw, col, emb_name)
    # collect id -> list of (frame, idx)
    by_id = defaultdict(list)
    for fr in d["frames"]:
        pf = d["per_frame"].get(fr)
        if not pf: continue
        for j, g in enumerate(pf["gt"]): by_id[g[0]].append((fr, pf["gt_idx"] + j))
    queries = []; gallery = []; q_ids = []
    for i, items in by_id.items():
        if len(items) < 8: continue
        cut = max(1, int(len(items) * 0.4))
        for fr, idx in items[:cut]:
            if rng.random() < 0.34: queries.append(idx); q_ids.append(i)
        for fr, idx in items[cut:]: gallery.append(idx)
    if not queries or not gallery: return {"rank1": None, "mAP": None, "n_query": len(queries)}
    q = embs[queries]; g = embs[gallery]; sim = q @ g.T
    # gallery ids
    g_ids = []
    for i, items in by_id.items():
        if len(items) < 8: continue
        cut = max(1, int(len(items) * 0.4)); g_ids += [i] * len(items[cut:])
    g_ids = np.array(g_ids); q_ids = np.array(q_ids)
    order = np.argsort(-sim, axis=1); rank1 = 0; aps = []
    for qi in range(len(q_ids)):
        ranked = g_ids[order[qi]]; rel = ranked == q_ids[qi]
        rank1 += int(rel[0])
        if rel.any():
            idxs = np.where(rel)[0]; prec = np.cumsum(rel)[idxs] / (idxs + 1.0); aps.append(float(prec.mean()))
    return {"rank1": round(rank1 / len(q_ids), 4), "mAP": round(float(np.mean(aps)), 4) if aps else 0.0, "n_query": len(q_ids), "gallery": len(gallery)}

reid_eval = {}
for seq in TEST_SEQS:
    reid_eval[seq] = {}
    for name in ["color", "mobilenet_raw", "triplet", "supcon", "ce"]:
        reid_eval[seq][name] = reid_rank_metrics(seq, name)
        log(f"reid {seq} {name} {reid_eval[seq][name]}")
sj("reid_eval.json", reid_eval)

# ---------------- trackers ----------------
def iou(a, b):
    x1 = max(a[0], b[0]); y1 = max(a[1], b[1]); x2 = min(a[0] + a[2], b[0] + b[2]); y2 = min(a[1] + a[3], b[1] + b[3])
    inter = max(0, x2 - x1) * max(0, y2 - y1); ua = a[2] * a[3] + b[2] * b[3] - inter
    return inter / max(1e-9, ua)
def iou_mat(A, B):
    if len(A) == 0 or len(B) == 0: return np.zeros((len(A), len(B)))
    return np.array([[iou(a, b) for b in B] for a in A])
def kalman_predict(tr, dt=1):
    # simple constant velocity state x,y,w,h,vx,vy,vw,vh
    s = tr["state"]; s[:4] = s[:4] + s[4:] * dt; return s[:4]
def kalman_update(tr, box):
    old = tr["state"][:4].copy(); v = tr["state"][4:]
    meas_v = box - old; v = meas_v if np.all(v == 0) else 0.5 * v + 0.5 * meas_v
    tr["state"] = np.concatenate([box, v])

class Tracker:
    def __init__(self, kind, feat_name=None, max_age=30, emb=None):
        self.kind = kind; self.max_age = max_age; self.tracks = []; self.next_id = 1; self.feat_name = feat_name; self.emb = emb if emb is not None else None; self.frame = 0
    def _get_feat(self, idx):
        return self.emb[idx] if (self.emb is not None and idx is not None) else None
    def update(self, dets, feats, scores, det_indices):
        """dets: list [x,y,w,h]; feats: np array (N,D) already in embedding space or None; scores: np array; det_indices: global idx"""
        self.frame += 1; fr = self.frame
        preds = [kalman_predict(t) if t["kind"] in ("kalman_iou", "bytetrack", "botsort", "ocsort", "deepsort") else t["state"][:4] for t in self.tracks]
        outputs = []  # matched track id per input detection
        assigned = [None] * len(dets)
        active_idx = [i for i, t in enumerate(self.tracks) if fr - t["last"] <= self.max_age]
        def match(active_sub, det_sub, cost_mode, thresh):
            if not active_sub or not det_sub: return []
            A = [t["pred"] for t in active_sub]; B = [dets[j] for j in det_sub]
            iom = iou_mat(A, B)
            cos = np.zeros_like(iom)
            if cost_mode in ("botsort", "deepsort") and features is not None:
                Fd = feats[det_sub] if feats is not None else None
                Ft = np.stack([t["feat"] for t in active_sub])
                if Fd is not None and len(Fd): cos = (Fd @ Ft.T).T
            pairs = []
            for a in range(len(active_sub)):
                for b in range(len(det_sub)):
                    ok = False; score = 0.0
                    if cost_mode == "iou":
                        ok = iom[a, b] >= thresh; score = iom[a, b]
                    elif cost_mode == "kalman_iou":
                        ok = iom[a, b] >= thresh; score = iom[a, b]
                    elif cost_mode == "botsort":
                        ok = (iom[a, b] >= 0.05 and cos[a, b] >= 0.35) or iom[a, b] >= 0.5
                        score = iom[a, b] + 0.4 * max(0.0, cos[a, b])
                    elif cost_mode == "ocsort":
                        ok = iom[a, b] >= thresh; score = iom[a, b] + 0.1 * max(0.0, cos[a, b]) if features is not None else iom[a, b]
                    elif cost_mode == "deepsort":
                        ok = (iom[a, b] >= 0.05 and cos[a, b] >= 0.55) or iom[a, b] >= 0.55
                        score = 0.5 * iom[a, b] + 0.5 * max(0.0, cos[a, b])
                    if ok: pairs.append((score, a, b))
            # greedy by score (equivalent for small; deterministic) or Hungarian on cost
            if not pairs: return []
            # build score matrix and use Hungarian
            Sm = np.full((len(active_sub), len(det_sub)), -1e6)
            for sc, a, b in pairs: Sm[a, b] = sc
            rows, cols = linear_sum_assignment(-Sm); out = []
            for a, b in zip(rows, cols):
                if Sm[a, b] > -1e5: out.append((a, b))
            return out
        features = feats
        if self.kind == "bytetrack":
            # stage 1 high score dets >= 0.5
            high = [j for j in range(len(dets)) if scores[j] >= 0.5]; low = [j for j in range(len(dets)) if scores[j] < 0.5]
            active = [self.tracks[i] for i in active_idx]
            # recompute preds for all tracks
            for t in self.tracks:
                t["pred"] = kalman_predict(t) if t["kind"] in ("kalman_iou", "bytetrack", "botsort", "ocsort", "deepsort") else t["state"][:4]
            pairs = match(active, high, "kalman_iou", 0.3) if high else []
            used_t = set(); used_d = set()
            for a, b in pairs:
                t = active[a]; j = high[b]; kalman_update(t, np.array(dets[j], dtype=float)); t["feat"] = feats[j] if feats is not None else None; t["last"] = fr; assigned[j] = t["id"]; used_t.add(id(t)); used_d.add(j)
            # stage 2 low with unmatched active
            rem_t = [t for t in active if id(t) not in used_t]; low2 = [j for j in low]
            # for simplicity match low with kalman_iou threshold .5
            if rem_t and low2:
                old_kind = self.kind; # match uses pred and iou; reuse with active param
                # temporarily use match with "kalman_iou" threshold .5
                pairs2 = match(rem_t, low2, "kalman_iou", 0.5)
                for a, b in pairs2:
                    t = rem_t[a]; j = low2[b]; kalman_update(t, np.array(dets[j], dtype=float)); t["feat"] = feats[j] if feats is not None else None; t["last"] = fr; assigned[j] = t["id"]; used_d.add(j)
            for j in high:
                if assigned[j] is None:
                    tr = {"id": self.next_id, "state": np.concatenate([np.array(dets[j], dtype=float), np.zeros(4)]), "last": fr, "kind": "bytetrack", "feat": feats[j] if feats is not None else None, "pred": np.array(dets[j], dtype=float)}; self.next_id += 1; self.tracks.append(tr); assigned[j] = tr["id"]
        else:
            for t in self.tracks:
                t["pred"] = kalman_predict(t) if t["kind"] in ("kalman_iou", "bytetrack", "botsort", "ocsort", "deepsort") else t["state"][:4]
            active = [self.tracks[i] for i in active_idx]
            mode = {"iou": "iou", "kalman_iou": "kalman_iou", "botsort": "botsort", "ocsort": "ocsort", "deepsort": "deepsort"}[self.kind]
            thresh = 0.3 if self.kind in ("iou", "kalman_iou", "ocsort") else 0.05
            pairs = match(active, list(range(len(dets))), mode, thresh) if dets else []
            for a, b in pairs:
                t = active[a]; j = b
                if t["kind"] == "iou": pass
                else: kalman_update(t, np.array(dets[j], dtype=float))
                t["state"][:4] = np.array(dets[j], dtype=float) if t["kind"] == "iou" else t["state"][:4]
                t["feat"] = feats[j] if feats is not None else None; t["last"] = fr; assigned[j] = t["id"]
            for j in range(len(dets)):
                if assigned[j] is None:
                    tr = {"id": self.next_id, "state": np.concatenate([np.array(dets[j], dtype=float), np.zeros(4)]), "last": fr, "kind": self.kind, "feat": feats[j] if feats is not None else None, "pred": np.array(dets[j], dtype=float)}
                    self.next_id += 1; self.tracks.append(tr); assigned[j] = tr["id"]
        # remove stale
        self.tracks = [t for t in self.tracks if fr - t["last"] <= self.max_age]
        return assigned

def evaluate_tracks(seq, frame_ids, pred_by_frame, gt_by_frame, dets_count_by_frame, timing=None):
    # pred_by_frame: frame -> list of (pred_id, x,y,w,h)
    tp = fp = fn = 0; gt_total = 0; pred_total = 0
    co = defaultdict(int); seq_ref = defaultdict(list)
    for fr in frame_ids:
        g = gt_by_frame.get(fr, []); p = pred_by_frame.get(fr, [])
        gt_total += len(g); pred_total += len(p)
        if len(g) and len(p):
            G = [(r[1], r[2], r[3], r[4]) for r in g]; P = [(x[1], x[2], x[3], x[4]) for x in p]
            iom = iou_mat(G, P); rows, cols = linear_sum_assignment(-iom); matched = 0
            for a, b in zip(rows, cols):
                if iom[a, b] >= 0.5:
                    matched += 1; gid = g[a][0]; pid = p[b][0]; co[(pid, gid)] += 1; seq_ref[gid].append((fr, pid))
            tp += matched; fp += len(p) - matched; fn += len(g) - matched
        else:
            fp += len(p); fn += len(g)
    if co:
        pids = sorted({a for a, b in co}); gids = sorted({b for a, b in co}); M = np.zeros((len(pids), len(gids)))
        for (pid, gid), c in co.items(): M[pids.index(pid), gids.index(gid)] = c
        rr, cc = linear_sum_assignment(-M); idtp = int(M[rr, cc].sum())
    else: idtp = 0
    idf1 = 2 * idtp / max(1, 2 * idtp + (pred_total - idtp) + (gt_total - idtp)) if (gt_total + pred_total) else None
    idsw = 0; re_total = 0; re_same = 0
    for gid, seqs in seq_ref.items():
        ids = [p for _, p in seqs]; frs = [f for f, _ in seqs]
        idsw += sum(1 for i in range(1, len(ids)) if ids[i] != ids[i - 1])
        for i in range(1, len(frs)):
            if frs[i] - frs[i - 1] >= 10:
                re_total += 1; re_same += int(ids[i] == ids[i - 1])
    mota = 1 - (fn + fp + idsw) / max(1, gt_total)
    deta = tp / max(1, tp + fn + fp); hota_approx = math.sqrt(max(0.0, deta * (idf1 or 0.0)))
    return {"gt_total": gt_total, "pred_total": pred_total, "tp": tp, "fp": fp, "fn": fn, "idtp": idtp, "idf1": round(float(idf1), 4) if idf1 is not None else None,
            "mota": round(float(mota), 4), "id_switches": int(idsw), "detA": round(float(deta), 4), "hota_approx": round(float(hota_approx), 4),
            "reentry_events": re_total, "reentry_same_id_rate": round(re_same / re_total, 4) if re_total else None}

# precompute embeddings for all eval sequences for each embedding name
def emb_for_seq(seq, name):
    d = eval_data[seq]; det_emb = transform_heads(d["det_raw"], d["det_col"], name); gt_emb = transform_heads(d["gt_raw"], d["gt_col"], name)
    return det_emb, gt_emb
configs = [
    ("iou_greedy", "iou", "mobilenet_raw"), ("kalman_iou", "kalman_iou", "mobilenet_raw"),
    ("bytetrack_like", "bytetrack", "mobilenet_raw"),
    ("ocsort_like_triplet", "ocsort", "triplet"), ("ocsort_like_supcon", "ocsort", "supcon"), ("ocsort_like_ce", "ocsort", "ce"),
    ("botsort_color", "botsort", "color"), ("botsort_mobilenet", "botsort", "mobilenet_raw"), ("botsort_triplet", "botsort", "triplet"), ("botsort_supcon", "botsort", "supcon"), ("botsort_ce", "botsort", "ce"),
    ("deepsort_triplet", "deepsort", "triplet"), ("deepsort_supcon", "deepsort", "supcon"), ("deepsort_ce", "deepsort", "ce"),
]
emb_cache = {}
for seq in TEST_SEQS:
    for name in ["color", "mobilenet_raw", "triplet", "supcon", "ce"]:
        emb_cache[(seq, name)] = emb_for_seq(seq, name)

tracking_out = {"sequences": TEST_SEQS, "trackers": {}, "gt_detection_upper_bound": {}, "note": "MOT17 real human GT boxes (class1) and public FRCNN detections; IDF1/MOTA/IDSW standard-like; HOTA_approx = sqrt(DetA*IDF1) approximate; not HOTA official"}
for seq in TEST_SEQS:
    d = eval_data[seq]; gt = load_gt(seq)
    # frame list in det or gt
    frame_ids = sorted(set(gt.keys()))
    dets_by_frame = {}
    for fr in frame_ids:
        pf = d["per_frame"].get(fr)
        if not pf: dets_by_frame[fr] = []; continue
        dets_by_frame[fr] = pf
    tracker_time = {}
    for cname, kind, ename in configs:
        det_emb, gt_emb = emb_cache[(seq, ename)]
        results = {}; times = []
        t0 = time.time()
        tr = Tracker(kind, feat_name=ename)
        pred_by_frame = {}
        for fr in frame_ids:
            pf = d["per_frame"].get(fr)
            if not pf: pred_by_frame[fr] = []; continue
            nd = len(pf["det"]); boxes = [np.array(x, dtype=float) for x in pf["det"]]
            feats = det_emb[pf["det_idx"]:pf["det_idx"] + nd] if nd else None
            scores = np.array(pf["det_scores"], dtype=float) if nd else np.zeros(0)
            t1 = time.time(); assigned = tr.update(boxes, feats, scores, list(range(nd))) if nd else []; times.append(time.time() - t1)
            pred_by_frame[fr] = [(assigned[j], *pf["det"][j][:4]) for j in range(nd) if assigned[j] is not None]
        met = evaluate_tracks(seq, frame_ids, pred_by_frame, gt, None)
        met["tracker_ms_per_frame_mean"] = round(1000 * float(np.mean(times)), 3); met["tracker_ms_per_frame_p95"] = round(1000 * float(np.percentile(times, 95)), 3)
        tracking_out["trackers"][f"{seq}:{cname}"] = met
        log(f"{seq} {cname} idf1={met['idf1']} mota={met['mota']} idsw={met['id_switches']} reentry={met['reentry_same_id_rate']} ms={met['tracker_ms_per_frame_mean']}")
    # GT-detection upper bound for selected trackers (botsort_supcon / botsort_ce / kalman_iou / ocsort_ce)
    for cname, kind, ename in [("kalman_iou", "kalman_iou", "mobilenet_raw"), ("bytetrack_like", "bytetrack", "mobilenet_raw"), ("botsort_ce", "botsort", "ce"), ("ocsort_ce", "ocsort", "ce")]:
        det_emb, gt_emb = emb_cache[(seq, ename)]
        tr = Tracker(kind, feat_name=ename); pred_by_frame = {}
        prev_gt_ids = None
        for fr in frame_ids:
            pf = d["per_frame"].get(fr)
            if not pf or len(pf["gt"]) == 0: pred_by_frame[fr] = []; continue
            boxes = [np.array(g[1:5], dtype=float) for g in pf["gt"]]
            feats = gt_emb[pf["gt_idx"]:pf["gt_idx"] + len(pf["gt"])]
            scores = np.ones(len(boxes), dtype=float)
            assigned = tr.update(boxes, feats, scores, list(range(len(boxes))))
            pred_by_frame[fr] = [(assigned[j], *pf["gt"][j][1:5]) for j in range(len(boxes)) if assigned[j] is not None]
        met = evaluate_tracks(seq, frame_ids, pred_by_frame, gt, None)
        tracking_out["gt_detection_upper_bound"][f"{seq}:{cname}"] = met
        log(f"GTDET {seq} {cname} idf1={met['idf1']} mota={met['mota']} idsw={met['id_switches']}")

# timing/feature extraction measurement (already measured extraction time per seq during eval extraction? record approximation from log? compute separately below from stored times not available; do a timing run on 30 frames for feature extraction)
timing = {}
try:
    seq = TEST_SEQS[0]; d = eval_data[seq]
    sample_frames = d["frames"][:30]; pil_times = []; emb_times = []
    for fr in sample_frames:
        pf = d["per_frame"].get(fr)
        if not pf or not pf["det"]: continue
        p = seq_img(seq, fr); t0 = time.time(); pil = Image.open(p).convert("RGB"); rows = pf["det"]; pils = [crop_pil(pil, r[:4]) for r in rows]; pils = [c for c in pils if c is not None]
        t1 = time.time(); torch.cuda.synchronize(); _ = extract_batches(pils); torch.cuda.synchronize(); t2 = time.time()
        pil_times.append(t1 - t0); emb_times.append(t2 - t1)
    timing = {"seq": seq, "frames_timed": len(pil_times), "image_open_crop_ms_mean": round(1000 * float(np.mean(pil_times)), 2), "mobilenet_feature_ms_mean": round(1000 * float(np.mean(emb_times)), 2),
              "peak_allocated_mb": round(torch.cuda.max_memory_allocated() / 1024**2, 1)}
except Exception as e:
    timing = {"error": repr(e)}
tracking_out["feature_timing"] = timing
tracking_out["model_sizes"] = {"mobilenetv3_small_backbone_state_pt_bytes": bb_bytes, "reid_head_pt_bytes": head_bytes, "feature_dim": feature_dim, "n_train_ids": n_ids, "train_crops": int(len(train_ids))}
sj("tracking_metrics.json", tracking_out)
log("DONE tracking; final files " + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}))
