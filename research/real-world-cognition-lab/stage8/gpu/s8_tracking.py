"""Stage-8 Phase 4: tracking improvements + dynamic scene graph (T4).
Inputs: MOT17 FRCNN data in /content/s8_work/mot17 (from s8_reid_train.py), clean ReID weights /content/s8_outputs/reid/s8_reid_mobilenet.pt,
        Stage7 weights uploaded to /content/s8_prev (s7_reid_mobilenet.pt, s7_yolo11s_mot17_best.pt).
- Detectors: public_frcnn, yolo11s_ft_s7 (uploaded), fused_frcnn_s7yolo (WBF-like merge). Detector sweep on dev 10/13; test 11 held out.
- Tracker S8Tracker: CMC (phase correlation), velocity damping, appearance-fused association, multi-prototype ReID gallery.
  Compared against Stage6-equivalent ByteTrack baseline; grid searched on dev only; selected config evaluated once on test 11.
- Dynamic scene graph: YOLO11s COCO + IoU tracker on 4 real video segments (2 films, 2 games); relations (person-person near/approach/separate,
  person-object interact, enter/exit/reenter, conversation-subject proxy inferred) -> Common Event-like JSONL + human-review candidates.
Outputs -> /content/s8_outputs/tracking/
"""
import concurrent.futures as cf, csv, gc, json, math, os, random, subprocess, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
from torchvision import models
from PIL import Image
from scipy.optimize import linear_sum_assignment
OUT = Path("/content/s8_outputs/tracking"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work"); ROOT = WORK / "mot17"; PREV = Path("/content/s8_prev"); REID_DIR = Path("/content/s8_outputs/reid")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
device = "cuda" if torch.cuda.is_available() else "cpu"
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
DEV_SEQS = ["MOT17-10-FRCNN", "MOT17-13-FRCNN"]; TEST_SEQ = "MOT17-11-FRCNN"; EVAL_SEQS = DEV_SEQS + [TEST_SEQ]
SEQ_FRAMES = {"MOT17-10-FRCNN": 654, "MOT17-13-FRCNN": 750, "MOT17-11-FRCNN": 900}
def seq_img(seq, fr): return ROOT / "train" / seq / "img1" / f"{fr:06d}.jpg"
def load_gt(seq):
    out = defaultdict(list); p = ROOT / "train" / seq / "gt" / "gt.txt"
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 8: continue
        fr = int(float(c[0])); i = int(float(c[1])); x, y, w, h = [float(v) for v in c[2:6]]; conf = float(c[6]); cls = int(float(c[7])); vis = float(c[8]) if len(c) > 8 else 1.0
        if cls != 1 or conf <= 0 or w <= 1 or h <= 1: continue
        out[fr].append((i, x, y, w, h, vis))
    return out
def load_det_txt(seq):
    out = defaultdict(list); p = ROOT / "train" / seq / "det" / "det.txt"
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 7: continue
        fr = int(float(c[0])); x, y, w, h = [float(v) for v in c[2:6]]; score = float(c[6])
        if w <= 1 or h <= 1: continue
        out[fr].append((x, y, w, h, score))
    return out
def packs_from_per_frame(per_frame, frames):
    boxes = []; scores = []; offsets = [0]
    for fr in frames:
        rows = per_frame.get(fr, []); boxes += [(r[0], r[1], r[2], r[3]) for r in rows]; scores += [float(r[4]) for r in rows]; offsets.append(len(boxes))
    return {"frames": np.asarray(frames, dtype=np.int32), "offsets": np.asarray(offsets, dtype=np.int64), "boxes": np.asarray(boxes, dtype=np.float32).reshape(-1, 4), "scores": np.asarray(scores, dtype=np.float32)}
def save_pack(path, pack): np.savez(path, frames=pack["frames"], offsets=pack["offsets"], boxes=pack["boxes"], scores=pack["scores"])
def load_pack(path):
    z = np.load(path); return {"frames": z["frames"], "offsets": z["offsets"], "boxes": z["boxes"], "scores": z["scores"]}
def pack_todict(pack):
    d = {}; fr = pack["frames"]; off = pack["offsets"]; b = pack["boxes"]; s = pack["scores"]
    for k in range(len(fr)): d[int(fr[k])] = (b[off[k]:off[k + 1]], s[off[k]:off[k + 1]])
    return d
def iou_mat(A, B):
    if len(A) == 0 or len(B) == 0: return np.zeros((len(A), len(B)), dtype=np.float32)
    A = np.asarray(A, dtype=np.float32); B = np.asarray(B, dtype=np.float32)
    ax2 = A[:, 0] + A[:, 2]; ay2 = A[:, 1] + A[:, 3]; bx2 = B[:, 0] + B[:, 2]; by2 = B[:, 1] + B[:, 3]
    iw = np.maximum(0, np.minimum(ax2[:, None], bx2[None, :]) - np.maximum(A[:, 0][:, None], B[:, 0][None, :])); ih = np.maximum(0, np.minimum(ay2[:, None], by2[None, :]) - np.maximum(A[:, 1][:, None], B[:, 1][None, :]))
    inter = iw * ih; ua = A[:, 2][:, None] * A[:, 3][:, None] + B[:, 2][None, :] * B[:, 3][None, :] - inter
    return inter / np.maximum(1e-9, ua)

# ---------------- ReID models ----------------
MEAN = torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1); STD = torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1)
class ReIDNet(nn.Module):
    def __init__(self, n_ids=100, embed_dim=128, neck_dim=256):
        super().__init__(); bb = models.mobilenet_v3_small(weights=None); self.backbone = nn.Sequential(bb.features, bb.avgpool, nn.Flatten()); self.fc = nn.Linear(576, neck_dim); self.bn = nn.BatchNorm1d(neck_dim); self.emb = nn.Linear(neck_dim, embed_dim); self.cls = nn.Linear(neck_dim, n_ids)
    def embed(self, x):
        f = self.backbone(x); n = self.bn(self.fc(f)); return F.normalize(self.emb(n), dim=-1)
    def forward(self, x): return self.embed(x)
def load_reid():
    ms = {}
    for name, path in [("s8_reid_clean", REID_DIR / "s8_reid_mobilenet.pt"), ("s7_reid", PREV / "s7_reid_mobilenet.pt")]:
        if path.exists():
            ck = torch.load(path, map_location="cpu", weights_only=False); m = ReIDNet(n_ids=int(ck.get("n_train_ids", 300)), embed_dim=128); m.load_state_dict(ck["state_dict"], strict=True); m = m.to(device).eval()
            for p in m.parameters(): p.requires_grad_(False)
            ms[name] = {"model": m, "dim": 128}; log(f"loaded reid {name} epoch {ck.get('epoch')} val {ck.get('val')}")
    return ms
@torch.no_grad()
def extract_emb(ms, etype, pils, batch=256):
    if not pils: return np.zeros((0, ms[etype]["dim"]), np.float32)
    outs = []
    for i in range(0, len(pils), batch):
        arr = np.stack([np.asarray(im.resize((64, 128), Image.BILINEAR), dtype=np.uint8) for im in pils[i:i + batch]])
        x = ((torch.from_numpy(arr).float().permute(0, 3, 1, 2) / 255.0 - MEAN) / STD).to(device); outs.append(F.normalize(ms[etype]["model"](x).float(), dim=-1).cpu().numpy())
    return np.concatenate(outs, 0)

# ---------------- detectors ----------------
def ensure_public_frcnn():
    for seq in EVAL_SEQS:
        p = WORK / f"det_public_frcnn_{seq}.npz"
        if not p.exists(): save_pack(p, packs_from_per_frame(load_det_txt(seq), list(range(1, SEQ_FRAMES[seq] + 1))))
    return {"source": "MOT17 public FRCNN det.txt", "license": "MOT17 research only"}
def run_yolo(weight, seq, imgsz=896, conf=0.01, classes=[0]):
    from ultralytics import YOLO
    m = YOLO(str(weight)); frames = list(range(1, SEQ_FRAMES[seq] + 1)); per_frame = {}; times = []
    for fr in frames:
        p = seq_img(seq, fr)
        if not p.exists(): continue
        im = np.asarray(Image.open(p).convert("RGB"))
        if device == "cuda": torch.cuda.synchronize()
        t0 = time.perf_counter(); res = m.predict(source=im, imgsz=imgsz, conf=conf, iou=0.7, classes=classes, max_det=300, verbose=False, device=0 if device == "cuda" else "cpu")[0]
        if device == "cuda": torch.cuda.synchronize()
        times.append(time.perf_counter() - t0)
        if res.boxes is None: per_frame[fr] = []; continue
        xyxy = res.boxes.xyxy.cpu().numpy(); sc = res.boxes.conf.cpu().numpy(); rows = []
        for bb, ss in zip(xyxy, sc):
            x1, y1, x2, y2 = bb; rows.append((float(x1), float(y1), float(max(1.0, x2 - x1)), float(max(1.0, y2 - y1)), float(ss)))
        per_frame[fr] = rows
    return packs_from_per_frame(per_frame, frames), times
def fuse_packs(packA, packB, iou_thr=0.55, bonus=0.03):
    n = len(packA["frames"]); per_frame = {}
    for k in range(n):
        fr = int(packA["frames"][k]); a = packA["boxes"][packA["offsets"][k]:packA["offsets"][k + 1]]; sa = packA["scores"][packA["offsets"][k]:packA["offsets"][k + 1]]
        b = packB["boxes"][packB["offsets"][k]:packB["offsets"][k + 1]]; sb = packB["scores"][packB["offsets"][k]:packB["offsets"][k + 1]]
        items = [(float(sa[i]), a[i], 0) for i in range(len(a))] + [(float(sb[i]), b[i], 1) for i in range(len(b))]
        items.sort(key=lambda x: -x[0]); clusters = []
        for s, box, src in items:
            placed = False
            for cl in clusters:
                iou = iou_mat(box[None], cl["box"][None])[0, 0]
                if iou >= iou_thr:
                    w0 = cl["wsum"]; cl["box"] = (cl["box"] * w0 + box * max(s, 1e-3)) / (w0 + max(s, 1e-3)); cl["wsum"] += max(s, 1e-3); cl["smax"] = max(cl["smax"], s); cl["srcs"].add(src); cl["n"] += 1; placed = True; break
            if not placed: clusters.append({"box": box.copy(), "wsum": max(s, 1e-3), "smax": s, "srcs": {src}, "n": 1})
        rows = []
        for cl in clusters:
            sc = min(1.0, cl["smax"] + bonus * (len(cl["srcs"]) - 1)); rows.append((float(cl["box"][0]), float(cl["box"][1]), float(cl["box"][2]), float(cl["box"][3]), float(sc)))
        per_frame[fr] = rows
    return packs_from_per_frame(per_frame, list(packA["frames"]))
def det_eval_seq(pack, gt, thr, iou_thr=0.5):
    tp = fp = fn = 0; d = pack_todict(pack)
    for fr, g in gt.items():
        b, s = d.get(fr, (np.zeros((0, 4)), np.zeros(0))); keep = s >= thr; P = b[keep]
        if len(P) and len(g):
            G = np.array([(r[1], r[2], r[3], r[4]) for r in g], dtype=np.float32); M = iou_mat(G, P); rr, cc = linear_sum_assignment(-M); m = int((M[rr, cc] >= iou_thr).sum()); tp += m; fp += len(P) - m; fn += len(g) - m
        else: fp += len(P); fn += len(g)
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "tp": tp, "fp": fp, "fn": fn, "detA": round(tp / max(1, tp + fn + fp), 4), "threshold": thr}
def det_ap50(pack, gt, iou_thr=0.5):
    d = pack_todict(pack); all_det = []
    for fr in sorted(gt.keys()):
        b, s = d.get(fr, (np.zeros((0, 4)), np.zeros(0))); all_det += [(float(s[k]), fr, k) for k in range(len(s))]
    all_det.sort(key=lambda x: -x[0]); gt_used = defaultdict(set); tp = np.zeros(len(all_det), np.float32); fp = np.zeros(len(all_det), np.float32); npos = sum(len(v) for v in gt.values())
    garr = {fr: np.array([(r[1], r[2], r[3], r[4]) for r in g], dtype=np.float32) for fr, g in gt.items()}
    for i, (s, fr, k) in enumerate(all_det):
        P = d[fr][0][k:k + 1]; G = garr.get(fr, np.zeros((0, 4), np.float32))
        if len(G) == 0: fp[i] = 1; continue
        M = iou_mat(G, P)[:, 0]; best = int(np.argmax(M))
        if M[best] >= iou_thr and best not in gt_used[fr]: gt_used[fr].add(best); tp[i] = 1
        else: fp[i] = 1
    tp_c = np.cumsum(tp); fp_c = np.cumsum(fp); rec = tp_c / max(1, npos); prec = tp_c / np.maximum(1e-9, tp_c + fp_c)
    mrec = np.concatenate([[0], rec, [1]]); mpre = np.concatenate([[0], prec, [0]]); mpre = np.maximum.accumulate(mpre[::-1])[::-1]
    return round(float(np.sum((mrec[1:] - mrec[:-1]) * mpre[1:])), 4)

def ensure_emb(ms, det_name, seq, etype):
    path = WORK / f"emb8_{det_name}_{seq}_{etype}.npy"; dim = ms[etype]["dim"]
    if path.exists(): return np.load(path, mmap_mode="r")
    pack = load_pack(WORK / f"det_{det_name}_{seq}.npz"); frames = pack["frames"]; off = pack["offsets"]; b = pack["boxes"]; sc = pack["scores"]; outs = []
    for k, fr in enumerate(frames):
        nb = int(off[k + 1] - off[k])
        if nb == 0: continue
        boxes = b[off[k]:off[k + 1]]; scores = sc[off[k]:off[k + 1]]; block = np.zeros((nb, dim), np.float32); sel = np.where(scores >= 0.05)[0]; p = seq_img(seq, int(fr))
        if len(sel) and p.exists():
            im = Image.open(p).convert("RGB"); W, H = im.size; pils = []
            for j in sel:
                x, y, w, h = boxes[j]; x1 = max(0, int(x)); y1 = max(0, int(y)); x2 = min(W, max(x1 + 2, int(x + w))); y2 = min(H, max(y1 + 2, int(y + h))); pils.append(im.crop((x1, y1, x2, y2)))
            block[sel] = extract_emb(ms, etype, pils)
        outs.append(block)
    E = np.concatenate(outs, 0) if outs else np.zeros((0, dim), np.float32)
    if len(E) != len(b):
        E2 = np.zeros((len(b), dim), np.float32); n = min(len(E), len(b)); E2[:n] = E[:n]; E = E2
    np.save(path, E.astype(np.float16)); return np.load(path, mmap_mode="r")

# ---------------- CMC (global translation estimate) ----------------
def compute_cmc(seq):
    path = WORK / f"cmc_{seq}.npy"
    if path.exists(): return np.load(path)
    import cv2
    frames = list(range(1, SEQ_FRAMES[seq] + 1)); prev = None; mot = []
    for fr in frames:
        p = seq_img(seq, fr)
        if not p.exists(): mot.append([0.0, 0.0]); continue
        im = cv2.imread(str(p), cv2.IMREAD_GRAYSCALE)
        g = cv2.resize(im, (320, 180), interpolation=cv2.INTER_AREA).astype(np.float32)
        if prev is None: mot.append([0.0, 0.0])
        else:
            try:
                (dx, dy), resp = cv2.phaseCorrelate(prev, g); dx *= 6.0; dy *= 6.0  # scale back to 1920x1080
                if resp < 0.05 or abs(dx) > 60 or abs(dy) > 60: dx, dy = 0.0, 0.0
                mot.append([float(dx), float(dy)])
            except Exception: mot.append([0.0, 0.0])
        prev = g
    M = np.array(mot, np.float32); np.save(path, M); return M

# ---------------- S8 tracker ----------------
def assign(scores, gate):
    if scores.size == 0: return []
    S = np.where(gate, scores, -1e6); rr, cc = linear_sum_assignment(-S); return [(int(a), int(b)) for a, b in zip(rr, cc) if gate[a, b]]
class S8Tracker:
    def __init__(self, kind="bytetrack", score_high=0.5, score_low=0.1, max_age=30, iou_thr=0.3, app_w=0.0, cos_gate=0.5, iou_floor=0.0, reid=False, reid_thr=0.6, reid_max_age=300, min_hits_reid=3, ema=0.9, gallery=1, vel_damp=1.0, cmc=True, stage6_compat=False, margin=0.05):
        self.__dict__.update(locals()); self.tracks = []; self.next_id = 1; self.frame = 0
    def _new(self, box, feat, fr):
        f = None
        if feat is not None:
            f = feat.astype(np.float32); f = f / max(1e-9, float(np.linalg.norm(f)))
        t = {"id": self.next_id, "box": np.asarray(box, np.float64).copy(), "vel": np.zeros(4), "last": fr, "hits": 1, "feat": f, "bank": [f] if f is not None else [], "missed": 0}; self.next_id += 1; self.tracks.append(t); return t
    @staticmethod
    def _upd(t, box, feat, fr, ema, gallery):
        box = np.asarray(box, np.float64); vel = box - t["box"]; t["vel"] = 0.5 * t["vel"] + 0.5 * vel; t["box"] = box; t["last"] = fr; t["hits"] += 1; t["missed"] = 0
        if feat is not None:
            f = feat.astype(np.float32); f = f / max(1e-9, float(np.linalg.norm(f))); t["feat"] = f if t["feat"] is None else ema * t["feat"] + (1 - ema) * f; t["feat"] /= max(1e-9, float(np.linalg.norm(t["feat"])))
            if gallery > 1: t["bank"] = (t["bank"] + [f])[-gallery:]
            else: t["bank"] = [t["feat"]]
    @staticmethod
    def _protos(t, gallery):
        if t["feat"] is None: return None
        if gallery > 1 and t["bank"]: return np.stack(t["bank"], 0)
        return t["feat"][None]
    @staticmethod
    def _pred(t, vel_damp=1.0):
        if t["missed"] == 0: return t["box"] + t["vel"]
        return t["box"] + t["vel"] * (vel_damp ** t["missed"])
    def _match(self, active, det_idx, boxes, feats, mode, th, vel_damp, gallery):
        if not active or len(det_idx) == 0: return []
        A = np.stack([self._pred(t, vel_damp) for t in active]); B = boxes[det_idx]; iou = iou_mat(A, B); sim = None
        if feats is not None and (self.app_w > 0 or mode == "app"):
            Fd = feats[det_idx]; D = Fd.shape[1]; sims = []
            for t in active:
                pr = self._protos(t, gallery)
                sims.append(np.full(len(det_idx), -1.0) if pr is None else (Fd @ pr.T).max(1))
            sim = np.stack(sims, 0)
        if mode == "iou" or sim is None:
            gate = iou >= th; sc = iou + (self.app_w * np.maximum(sim, 0.0) if sim is not None else 0.0)
        else:
            gate = (iou >= th) | ((sim >= self.cos_gate) & (iou >= self.iou_floor)); sc = iou + self.app_w * np.maximum(sim, 0.0)
        return assign(sc, gate)
    def update(self, dets, scores, feats, motion=(0.0, 0.0)):
        self.frame += 1; fr = self.frame; dets = np.asarray(dets, np.float64).reshape(-1, 4); scores = np.asarray(scores, np.float64).reshape(-1); N = len(dets); assigned = [None] * N
        if self.cmc and (motion[0] != 0 or motion[1] != 0):
            dx, dy = float(motion[0]), float(motion[1])
            for t in self.tracks: t["box"] = t["box"] + np.array([dx, dy, 0.0, 0.0])
        feats_u = None
        if feats is not None and len(feats) == N and N > 0:
            feats_u = feats.astype(np.float32); feats_u = feats_u / np.maximum(1e-9, np.linalg.norm(feats_u, axis=1, keepdims=True))
        if self.stage6_compat:
            active = [t for t in self.tracks if fr - t["last"] <= self.max_age]; high = [j for j in range(N) if scores[j] >= 0.5]; low = [j for j in range(N) if scores[j] < 0.5]
            pairs = self._match(active, high, dets, feats_u, "iou", 0.3, 1.0, 1) if high else []
            used = set()
            for a, b in pairs:
                t = active[a]; j = high[b]; self._upd(t, dets[j], None, fr, self.ema, 1); assigned[j] = t["id"]; used.add(id(t))
            rem = [t for t in active if id(t) not in used]
            if rem and low:
                for a, b in self._match(rem, low, dets, None, "iou", 0.5, 1.0, 1):
                    t = rem[a]; j = low[b]; self._upd(t, dets[j], None, fr, self.ema, 1); assigned[j] = t["id"]
            for j in high:
                if assigned[j] is None: assigned[j] = self._new(dets[j], None, fr)["id"]
            self.tracks = [t for t in self.tracks if fr - t["last"] <= self.max_age]; return assigned
        valid = [j for j in range(N) if scores[j] >= self.score_low]; high = [j for j in valid if scores[j] >= self.score_high]; low = [j for j in valid if scores[j] < self.score_high]
        active = [t for t in self.tracks if fr - t["last"] <= self.max_age]
        if self.kind == "kalman_iou":
            pairs = self._match(active, valid, dets, feats_u, "iou", self.iou_thr, self.vel_damp, self.gallery)
            for a, b in pairs:
                t = active[a]; j = valid[b]; self._upd(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema, self.gallery); assigned[j] = t["id"]
            for j in valid:
                if assigned[j] is None: assigned[j] = self._new(dets[j], feats_u[j] if feats_u is not None else None, fr)["id"]
        else:
            mode = "app" if self.kind == "botsort" else "iou"
            pairs = self._match(active, high, dets, feats_u, mode, self.iou_thr, self.vel_damp, self.gallery)
            matched = set()
            for a, b in pairs:
                t = active[a]; j = high[b]; self._upd(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema, self.gallery); assigned[j] = t["id"]; matched.add(id(t))
            rem = [t for t in active if id(t) not in matched]
            if rem and low:
                for a, b in self._match(rem, low, dets, None, "iou", 0.5, self.vel_damp, self.gallery):
                    t = rem[a]; j = low[b]; self._upd(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema, self.gallery); assigned[j] = t["id"]; matched.add(id(t))
            unmatched_high = [j for j in high if assigned[j] is None]
            if self.reid and feats_u is not None and unmatched_high:
                cand = [t for t in self.tracks if t["last"] < fr and (fr - t["last"]) <= self.reid_max_age and t["hits"] >= self.min_hits_reid and t["feat"] is not None]
                if cand:
                    Fd = feats_u[unmatched_high]; sims = []
                    for t in cand:
                        pr = self._protos(t, self.gallery); sims.append((Fd @ pr.T).max(1))
                    sim = np.stack(sims, 1); gate = sim >= self.reid_thr
                    if sim.shape[1] > 1:
                        srt = np.sort(sim, axis=1); gate = gate & ((srt[:, -1] - srt[:, -2]) >= self.margin)[:, None]
                    for a, b in assign(sim, gate):
                        j = unmatched_high[a]; t = cand[b]; t["box"] = dets[j].copy(); t["vel"] = np.zeros(4); self._upd(t, dets[j], feats_u[j], fr, self.ema, self.gallery); assigned[j] = t["id"]; matched.add(id(t)); t["revived"] = t.get("revived", 0) + 1
            for j in unmatched_high:
                if assigned[j] is None: assigned[j] = self._new(dets[j], feats_u[j] if feats_u is not None else None, fr)["id"]
        for t in self.tracks:
            if fr - t["last"] > 0: t["missed"] = t["missed"] + 1; t["vel"] = t["vel"] * self.vel_damp
        self.tracks = [t for t in self.tracks if fr - t["last"] <= (self.reid_max_age if self.reid else self.max_age)]
        return assigned
def evaluate_tracks(seq, frame_ids, pred_by_frame, gt_by_frame):
    tp = fp = fn = 0; gt_total = 0; pred_total = 0; co = defaultdict(int); seq_ref = defaultdict(list)
    for fr in frame_ids:
        g = gt_by_frame.get(fr, []); p = pred_by_frame.get(fr, []); gt_total += len(g); pred_total += len(p)
        if len(g) and len(p):
            G = [(r[1], r[2], r[3], r[4]) for r in g]; P = [(x[1], x[2], x[3], x[4]) for x in p]; M = iou_mat(G, P); rr, cc = linear_sum_assignment(-M); matched = 0
            for a, b in zip(rr, cc):
                if M[a, b] >= 0.5: matched += 1; gid = g[a][0]; pid = p[b][0]; co[(pid, gid)] += 1; seq_ref[gid].append((fr, pid))
            tp += matched; fp += len(p) - matched; fn += len(g) - matched
        else: fp += len(p); fn += len(g)
    if co:
        pids = sorted({a for a, b in co}); gids = sorted({b for a, b in co}); Mx = np.zeros((len(pids), len(gids)))
        for (pid, gid), c in co.items(): Mx[pids.index(pid), gids.index(gid)] = c
        rr, cc = linear_sum_assignment(-Mx); idtp = int(Mx[rr, cc].sum())
    else: idtp = 0
    idf1 = 2 * idtp / max(1, (pred_total + gt_total)) if (gt_total + pred_total) else 0.0
    idsw = 0; re_total = re_same = re_total30 = re_same30 = 0
    for gid, seqs in seq_ref.items():
        ids = [p for _, p in seqs]; frs = [f for f, _ in seqs]; idsw += sum(1 for i in range(1, len(ids)) if ids[i] != ids[i - 1])
        for i in range(1, len(frs)):
            gap = frs[i] - frs[i - 1]
            if gap >= 10: re_total += 1; re_same += int(ids[i] == ids[i - 1])
            if gap >= 30: re_total30 += 1; re_same30 += int(ids[i] == ids[i - 1])
    mota = 1 - (fn + fp + idsw) / max(1, gt_total); deta = tp / max(1, tp + fn + fp); hota_approx = math.sqrt(max(0.0, deta * idf1))
    return {"gt_total": int(gt_total), "pred_total": int(pred_total), "tp": int(tp), "fp": int(fp), "fn": int(fn), "idtp": int(idtp), "idf1": round(float(idf1), 4), "mota": round(float(mota), 4), "id_switches": int(idsw), "detA": round(float(deta), 4), "hota_approx": round(float(hota_approx), 4), "reentry_events": int(re_total), "reentry_same_id_rate": round(re_same / re_total, 4) if re_total else None, "reentry_events_gap30": int(re_total30), "reentry_same_id_rate_gap30": round(re_same30 / re_total30, 4) if re_total30 else None}
CFG_KEYS = ["kind", "score_high", "score_low", "max_age", "iou_thr", "app_w", "cos_gate", "iou_floor", "reid", "reid_thr", "reid_max_age", "min_hits_reid", "ema", "gallery", "vel_damp", "cmc", "stage6_compat", "margin"]
def run_tracker(seq, det_pack, gt, emb, cmc_motion, cfg):
    tr = S8Tracker(**{k: cfg[k] for k in CFG_KEYS if k in cfg}); frames = list(range(1, SEQ_FRAMES[seq] + 1)); pred = {}; times = []; pos = {int(fr): k for k, fr in enumerate(det_pack["frames"])}; off = det_pack["offsets"]
    for fr in frames:
        k = pos.get(fr)
        if k is None: pred[fr] = []; continue
        b = det_pack["boxes"][off[k]:off[k + 1]].astype(np.float64); s = det_pack["scores"][off[k]:off[k + 1]].astype(np.float64); e = emb[off[k]:off[k + 1]].astype(np.float32) if emb is not None else None
        m = cmc_motion[fr - 1] if cmc_motion is not None else (0.0, 0.0)
        t0 = time.perf_counter(); ids = tr.update(b, s, e, motion=m); times.append(time.perf_counter() - t0)
        pred[fr] = [(ids[j], float(b[j, 0]), float(b[j, 1]), float(b[j, 2]), float(b[j, 3])) for j in range(len(ids)) if ids[j] is not None]
    met = evaluate_tracks(seq, frames, pred, gt); met["tracker_ms_per_frame_mean"] = round(1000 * float(np.mean(times)), 3); met["tracker_ms_per_frame_p95"] = round(1000 * float(np.percentile(times, 95)), 3); return met

if __name__ == "__main__":
    t_all = time.time()
    log("loading GT and ReID models")
    GT = {seq: load_gt(seq) for seq in EVAL_SEQS}; ms = load_reid()
    det_info = {"public_frcnn": ensure_public_frcnn()}
    # ultralytics yolo11s_ft (Stage7 weights; test 11 was excluded from its training; dev 10/13 were included -> documented leakage)
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "ultralytics"], check=False, timeout=600)
        ft = PREV / "s7_yolo11s_mot17_best.pt"
        if ft.exists():
            t_all_ms = []
            for seq in EVAL_SEQS:
                p = WORK / f"det_yolo11s_ft_{seq}.npz"
                if p.exists(): det_info["yolo11s_ft"] = {"source": "s7_yolo11s_mot17_best.pt (fine-tuned on 02,04,05,09,10,13; 11 held out)", "license": "Ultralytics AGPL-3.0; MOT17 research only"}; continue
                pack, times = run_yolo(ft, seq, 896, conf=0.01); save_pack(p, pack); t_all_ms += times; log(f"det yolo11s_ft {seq} dets {len(pack['boxes'])} ms/frame {1000*np.mean(times):.1f}")
            det_info["yolo11s_ft"] = {"source": "s7_yolo11s_mot17_best.pt (fine-tuned on 02,04,05,09,10,13; 11 held out)", "license": "Ultralytics AGPL-3.0; MOT17 research only", "mean_ms": round(1000 * float(np.mean(t_all_ms)), 2) if t_all_ms else None}
            # fused detector packs
            for seq in EVAL_SEQS:
                pf = WORK / f"det_fused_frcnn_yolo_{seq}.npz"
                if not pf.exists():
                    pa = load_pack(WORK / f"det_public_frcnn_{seq}.npz"); pb = load_pack(WORK / f"det_yolo11s_ft_{seq}.npz"); save_pack(pf, fuse_packs(pa, pb))
            det_info["fused_frcnn_yolo"] = {"source": "WBF-like fuse (IoU>=0.55) of public FRCNN + yolo11s_ft", "license": "MOT17 research only + AGPL-3.0 weights (research)"}
    except Exception as e:
        import traceback; log("yolo/fusion setup ERR " + repr(e)[:200] + traceback.format_exc()[-400:])
    # detector evaluation
    det_results = {"detectors": {}, "threshold_grid": {}}
    for name in list(det_info.keys()):
        if any(not (WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS): det_results["detectors"][name] = {"error": "missing pack"}; continue
        packs = {seq: load_pack(WORK / f"det_{name}_{seq}.npz") for seq in EVAL_SEQS}
        grid = [0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.35, 0.4, 0.45, 0.5, 0.6, 0.7]; best = None; curve = []
        for th in grid:
            vals = [det_eval_seq(packs[s], GT[s], th) for s in DEV_SEQS]; f1 = float(np.mean([v["f1"] for v in vals])); rec = float(np.mean([v["recall"] for v in vals])); prec = float(np.mean([v["precision"] for v in vals]))
            curve.append({"thr": th, "dev_f1": round(f1, 4), "dev_precision": round(prec, 4), "dev_recall": round(rec, 4), "dev_detA": round(float(np.mean([v["detA"] for v in vals])), 4)})
            if best is None or f1 > best[0]: best = (f1, th)
        thr = best[1]; row = {**det_info[name], "chosen_threshold_devF1": thr, "dev": {}, "test": {}}
        for seq in EVAL_SEQS:
            m = det_eval_seq(packs[seq], GT[seq], thr); m["ap50"] = det_ap50(packs[seq], GT[seq]); row["dev" if seq in DEV_SEQS else "test"][seq] = m
        det_results["detectors"][name] = row; det_results["threshold_grid"][name] = curve
        log(f"DET {name} thr {thr} devF1 {best[0]:.4f} test11 " + json.dumps(row["test"].get(TEST_SEQ, {})))
    sj("detector_eval_s8.json", det_results)
    # choose best detector on dev by f1
    det_names = [n for n, r in det_results["detectors"].items() if "error" not in r]
    best_det = max(det_names, key=lambda n: float(np.mean([det_results["detectors"][n]["dev"][s]["f1"] for s in DEV_SEQS])))
    log("best dev detector: " + best_det)
    # embeddings & CMC for eval seqs (best detector + public_frcnn if different) & ReID variants
    etypes = list(ms.keys()); cmc = {seq: compute_cmc(seq) for seq in EVAL_SEQS}
    det_use = sorted(set([best_det, "public_frcnn"])); emb_cache = {}
    for dn in det_use:
        for seq in EVAL_SEQS:
            for et in etypes: emb_cache[(dn, seq, et)] = ensure_emb(ms, dn, seq, et)
        log(f"embeddings ready for {dn}")
    # tracking grid on dev
    def eval_cfg(seq, cfg, det_name=None, et="s8_reid_clean"):
        dn = det_name or best_det; pack = load_pack(WORK / f"det_{dn}_{seq}.npz"); emb = emb_cache.get((dn, seq, et)); return run_tracker(seq, pack, GT[seq], emb, cmc[seq], cfg)
    base_b0 = {"stage6_compat": True, "cmc": False, "reid": False}
    base_s7like = {"kind": "bytetrack", "score_high": 0.65, "score_low": 0.0, "max_age": 300, "iou_thr": 0.3, "app_w": 0.0, "reid": True, "reid_thr": 0.65, "reid_max_age": 300, "min_hits_reid": 3, "ema": 0.9, "gallery": 1, "vel_damp": 1.0, "cmc": False, "reid_max_age": 300}
    rows = []; dev_frames = sum(SEQ_FRAMES[s] for s in DEV_SEQS)
    def score_cfg(name, cfg, det_name=None, et="s8_reid_clean", eval_test=False):
        met = {s: eval_cfg(s, cfg, det_name, et) for s in DEV_SEQS}; dev_idf1 = float(np.mean([met[s]["idf1"] for s in DEV_SEQS])); dev_re = float(np.mean([met[s]["reentry_same_id_rate"] or 0 for s in DEV_SEQS])); dev_idsw = sum(met[s]["id_switches"] for s in DEV_SEQS)
        rec = {"name": name, "config": cfg, "detector": det_name or best_det, "embedding": et, "dev_mean_idf1": round(dev_idf1, 4), "dev_mean_reentry": round(dev_re, 4), "dev_idsw_sum": int(dev_idsw), "dev": met}
        if eval_test:
            t = eval_cfg(TEST_SEQ, cfg, det_name, et); rec["test11"] = t; log(f"TEST {name} idf1 {t['idf1']} reentry {t['reentry_same_id_rate']} idsw {t['id_switches']}")
        rows.append(rec); log(f"CFG {name} det {rec['detector']} emb {et} dev_idf1 {dev_idf1:.4f} reentry {dev_re:.4f} idsw {dev_idsw}")
        return rec
    # baselines (dev & test)
    score_cfg("B0_stage6_bytetrack_public_frcnn", base_b0, "public_frcnn", et="s8_reid_clean", eval_test=True)
    score_cfg("S7like_public_frcnn_s7reid", base_s7like, "public_frcnn", et="s7_reid", eval_test=True)
    score_cfg("S7like_bestdet_s8reid", base_s7like, best_det, et="s8_reid_clean", eval_test=True)
    # staged search on dev
    chosen = dict(base_s7like)
    best_rec = max([r for r in rows if r["detector"] == best_det and r["embedding"] == "s8_reid_clean"], key=lambda r: r["dev_mean_idf1"])
    cur = dict(chosen)
    # one-factor variations around cur
    variations = [
        ("cmc_on", {"cmc": True}), ("vel_damp0.6", {"vel_damp": 0.6}), ("gallery5", {"gallery": 5}), ("iou0.25", {"iou_thr": 0.25}), ("iou0.4", {"iou_thr": 0.4}),
        ("score_high0.5", {"score_high": 0.5}), ("score_high0.35", {"score_high": 0.35}), ("score_low0.1", {"score_low": 0.1}), ("reid_thr0.55", {"reid_thr": 0.55}), ("reid_thr0.75", {"reid_thr": 0.75}),
        ("reid_age150", {"reid_max_age": 150}), ("margin0.02", {"margin": 0.02}), ("max_age60", {"max_age": 60}),
    ]
    for nm, patch in variations:
        cfg = {**cur, **patch}; r = score_cfg("v_" + nm, cfg, best_det, "s8_reid_clean")
        if r["dev_mean_idf1"] > best_rec["dev_mean_idf1"]: best_rec = r
    cur = dict(best_rec["config"])
    # joint combos around best single changes
    combos = [
        ("combo_a", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5}),
        ("combo_b", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5, "score_low": 0.1}),
        ("combo_c", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5, "score_low": 0.1, "score_high": 0.5}),
        ("combo_botsort", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5, "score_low": 0.1, "kind": "botsort", "app_w": 0.5, "cos_gate": 0.4, "iou_floor": 0.0}),
        ("combo_botsort2", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5, "score_low": 0.1, "kind": "botsort", "app_w": 1.0, "cos_gate": 0.45, "iou_floor": 0.0}),
        ("combo_botsort_noreid", {**cur, "cmc": True, "vel_damp": 0.6, "gallery": 5, "score_low": 0.1, "kind": "botsort", "app_w": 0.5, "cos_gate": 0.4, "iou_floor": 0.0, "reid": False}),
    ]
    for nm, cfg in combos:
        r = score_cfg(nm, cfg, best_det, "s8_reid_clean")
        if r["dev_mean_idf1"] > best_rec["dev_mean_idf1"]: best_rec = r
    # select primary config on dev only
    selected = max([r for r in rows if r["name"].startswith(("S7like_bestdet", "v_", "combo_"))], key=lambda r: r["dev_mean_idf1"])
    sel_cfg = selected["config"]
    log(f"SELECTED on dev: {selected['name']} dev_idf1 {selected['dev_mean_idf1']}")
    # test once for selected config & top-3 dev configs (report stability)
    ranked = sorted([r for r in rows if r["name"].startswith(("S7like_bestdet", "v_", "combo_"))], key=lambda r: -r["dev_mean_idf1"])
    for r in ranked[:4]:
        if "test11" not in r:
            t = eval_cfg(TEST_SEQ, r["config"], r["detector"], r["embedding"]); r["test11"] = t; log(f"TEST top {r['name']} idf1 {t['idf1']} reentry {t['reentry_same_id_rate']} idsw {t['id_switches']}")
    # selected at best detector vs public_frcnn detector (ablation already covered by baselines)
    sj("tracking_s8.json", {"schema": "engawa-stage8-tracking-v1", "note": "MOT17 human GT boxes class1 IoU.5. Dev 10,13 used only for config/threshold selection; test 11 evaluated after selection (no tuning on test). ReID s8_reid_clean trained on 02,04,05,09 only (dev/test unseen); s7_reid saw 10,13 during training (leakage noted) but not 11. Detector yolo11s_ft is Stage7 weights trained on 02,04,05,09,10,13 (11 unseen) => dev results optimistic for that detector; public_frcnn is clean for dev.",
                           "detectors": det_results["detectors"], "best_dev_detector": best_det, "selected_config_name": selected["name"], "selected_on_dev": selected, "configs": rows, "test_evaluated_top_dev_configs": [r["name"] for r in ranked[:4]]})
    log("TRACKING EVAL DONE")
    # ================= Dynamic scene graph on real videos =================
    sg = None
    try:
        import cv2
        from ultralytics import YOLO
        res_sg = {"schema": "engawa-stage8-scene-graph-v1", "note": "Relations are geometric/visual heuristics on COCO detections + IoU tracker; no human-annotated relation GT exists here -> relation Precision/Recall NOT evaluated (review candidates exported). All geometric relations marked observed; conversation/subject-change proxies marked inferred. Raw frames are ephemeral (not committed)."}
        yolo = YOLO("yolo11s.pt"); yolo.to(device) if hasattr(yolo, "to") else None
        VIDEOS = [("night", "/content/s8_work/media/night.mp4", "film_live_action", 30.0, 90.0), ("sintel", "/content/s8_work/media/sintel.mp4", "animation_3d", 30.0, 90.0), ("0ad_test", "/content/s8_work/games/0ad_test.webm", "game_rts", 0.0, 90.0), ("supertux", "/content/s8_work/games/supertux.webm", "game_platformer", 0.0, 90.0)]
        COCO = yolo.names; KEY_OBJ = {"bottle", "cup", "cell phone", "laptop", "book", "backpack", "handbag", "suitcase", "keyboard", "mouse", "remote", "knife", "fork", "spoon", "banana", "apple", "chair", "couch", "bed", "dining table", "tv", "clock", "umbrella", "tie", "scissors", "teddy bear", "sports ball", "cat", "dog"}; person_cls = next((i for i, n in COCO.items() if n == "person"), 0)
        events = []; video_stats = {}; review_rows = []
        import itertools; gid_counter = itertools.count(1)
        for vid, path, domain, t0s, t1s in VIDEOS:
            if not Path(path).exists(): log("SG missing " + path); continue
            t_start = time.time(); fps = 2.0; W, H = 640, 360
            cmd = ["ffmpeg", "-loglevel", "error", "-ss", str(t0s), "-t", str(t1s - t0s), "-i", path, "-vf", f"fps={fps},scale={W}:{H}", "-f", "rawvideo", "-pix_fmt", "rgb24", "-"]
            proc = subprocess.Popen(cmd, stdout=subprocess.PIPE); nb = W * H * 3; frames = []
            while True:
                buf = proc.stdout.read(nb)
                if len(buf) < nb: break
                frames.append(np.frombuffer(buf, dtype=np.uint8).reshape(H, W, 3).copy())
            proc.wait(); T = len(frames); log(f"SG {vid} frames {T}")
            tr = S8Tracker(kind="bytetrack", score_high=0.25, score_low=0.1, max_age=6, iou_thr=0.3, reid=False, cmc=False)
            tracks_hist = {}; prev_rel = {}; n_tracks = set(); det_ms = []; tr_ms = []; nframes_det = []
            for ti, fr in enumerate(frames):
                t = t0s + ti / fps; tt0 = time.perf_counter()
                res = yolo.predict(source=fr, imgsz=640, conf=0.25, iou=0.7, max_det=60, verbose=False, device=0 if device == "cuda" else "cpu")[0]
                det_ms.append(time.perf_counter() - tt0)
                if res.boxes is None: boxes = np.zeros((0, 4)); scs = np.zeros(0); clss = np.zeros(0, int)
                else:
                    xyxy = res.boxes.xyxy.cpu().numpy(); boxes = np.stack([xyxy[:, 0], xyxy[:, 1], xyxy[:, 2] - xyxy[:, 0], xyxy[:, 3] - xyxy[:, 1]], 1) if len(xyxy) else np.zeros((0, 4)); scs = res.boxes.conf.cpu().numpy(); clss = res.boxes.cls.cpu().numpy().astype(int)
                idxs = [j for j in range(len(boxes)) if clss[j] == person_cls or COCO.get(int(clss[j])) in KEY_OBJ]
                boxes = boxes[idxs]; scs = scs[idxs]; clss = clss[idxs] if len(idxs) else np.zeros(0, int)
                tt1 = time.perf_counter(); ids = tr.update(boxes, scs, None); tr_ms.append(time.perf_counter() - tt1)
                persons = []; objs = []
                for j, tid in enumerate(ids):
                    if tid is None: continue
                    n_tracks.add(tid); rec = {"tid": int(tid), "box": boxes[j].tolist(), "cls": COCO.get(int(clss[j])) if j < len(clss) else "?", "score": float(scs[j]) if j < len(scs) else 0.0}
                    (persons if rec["cls"] == "person" else objs).append(rec)
                    tracks_hist.setdefault(int(tid), []).append((ti, rec["box"], rec["cls"]))
                # emit presence events
                diag = math.hypot(W, H)
                def center(b): return (b[0] + b[2] / 2, b[1] + b[3] / 2)
                # person-person relations
                for a, b in itertools.combinations(persons, 2):
                    ca, cb = center(a["box"]), center(b["box"]); dist = math.hypot(ca[0] - cb[0], ca[1] - cb[1]) / diag
                    key = ("pp_near", min(a["tid"], b["tid"]), max(a["tid"], b["tid"]))
                    if dist < 0.18 and not prev_rel.get(key, False):
                        events.append({"event_id": f"{vid}_{next(gid_counter)}", "video_id": vid, "domain": domain, "type": "scene_graph_relation", "t_start": round(t, 2), "t_end": round(t + 0.5, 2), "provenance": "observed", "confidence": round(float(min(0.95, 0.5 + (0.18 - dist) * 2)), 3), "subject": {"id": f"person_{a['tid']}", "type": "person"}, "predicate": "near", "object": {"id": f"person_{b['tid']}", "type": "person"}, "evidence": {"frame_index": ti, "distance_frac_diag": round(dist, 3)}})
                        review_rows.append({"candidate_id": f"rev_{vid}_{ti}_{a['tid']}_{b['tid']}", "video_id": vid, "t_s": round(t, 2), "claim": f"person_{a['tid']} near person_{b['tid']} (dist={dist:.3f} diag)", "status": "pending_human_review"})
                    prev_rel[key] = dist < 0.18
                # person-object interaction
                for p in persons:
                    px, py, pw, ph = p["box"]; pexp = [px - 0.1 * pw, py - 0.1 * ph, pw * 1.2, ph * 1.2]
                    for o in objs:
                        i = iou_mat(np.array([o["box"]]), np.array([pexp]))[0, 0]; cx, cy = center(o["box"])
                        inside = pexp[0] <= cx <= pexp[0] + pexp[2] and pexp[1] <= cy <= pexp[1] + pexp[3]
                        if i >= 0.08 or inside:
                            key = ("po_interact", p["tid"], o["tid"])
                            if not prev_rel.get(key, False):
                                events.append({"event_id": f"{vid}_{next(gid_counter)}", "video_id": vid, "domain": domain, "type": "scene_graph_relation", "t_start": round(t, 2), "t_end": round(t + 0.5, 2), "provenance": "observed", "confidence": round(float(min(0.9, 0.45 + max(i, 0.2) if not inside else 0.6)), 3), "subject": {"id": f"person_{p['tid']}", "type": "person"}, "predicate": "interacts_with", "object": {"id": f"{o['cls']}_{o['tid']}", "type": o["cls"]}, "evidence": {"frame_index": ti, "iou_person_expanded": round(float(i), 3), "center_inside": bool(inside)}})
                                review_rows.append({"candidate_id": f"rev_{vid}_{ti}_{p['tid']}_{o['tid']}", "video_id": vid, "t_s": round(t, 2), "claim": f"person_{p['tid']} interacts with {o['cls']}_{o['tid']} (iou={i:.2f}, inside={bool(inside)})", "status": "pending_human_review"})
                            prev_rel[key] = True
                # conversation-subject proxy (inferred): most central person changed
                if len(persons) >= 2:
                    central = max(persons, key=lambda p: -math.hypot(center(p["box"])[0] - W / 2, center(p["box"])[1] - H / 2))
                    key = ("conv_subj",); prevc = prev_rel.get(key)
                    if prevc != central["tid"]:
                        if prevc is not None:
                            events.append({"event_id": f"{vid}_{next(gid_counter)}", "video_id": vid, "domain": domain, "type": "scene_graph_relation", "t_start": round(t, 2), "t_end": round(t + 0.5, 2), "provenance": "inferred", "confidence": 0.35, "subject": {"id": f"person_{central['tid']}", "type": "person"}, "predicate": "conversation_subject_proxy_changed", "object": {"id": f"person_{prevc}", "type": "person"}, "evidence": {"frame_index": ti, "method": "most-central-person proxy; no diarization/audio evidence"}})
                        prev_rel[key] = central["tid"]
            # enter/exit/reentry events from tracks_hist
            for tid, hist in tracks_hist.items():
                frs = [h[0] for h in hist]; clsname = hist[0][2]
                events.append({"event_id": f"{vid}_{next(gid_counter)}", "video_id": vid, "domain": domain, "type": "track_presence", "t_start": round(t0s + frs[0] / fps, 2), "t_end": round(t0s + frs[-1] / fps, 2), "provenance": "observed", "confidence": 0.7, "subject": {"id": f"{clsname}_{tid}", "type": clsname}, "predicate": "present_in_segment", "object": None, "evidence": {"frames_visible": len(frs), "span_gaps": int(sum(1 for a, b in zip(frs[:-1], frs[1:]) if b - a > 1))}})
            video_stats[vid] = {"domain": domain, "duration_s": t1s - t0s, "frames": T, "unique_tracks": len(n_tracks), "events_total": sum(1 for e in events if e["video_id"] == vid), "yolo_ms_per_frame_mean": round(1000 * float(np.mean(det_ms)), 1), "tracker_ms_per_frame_mean": round(1000 * float(np.mean(tr_ms)), 3), "total_processing_ms_per_frame": round(1000 * (sum(det_ms) + sum(tr_ms)) / max(1, T), 1), "wall_s": round(time.time() - t_start, 1)}
            log(f"SG {vid} tracks {len(n_tracks)} events {video_stats[vid]['events_total']} ms/frame {video_stats[vid]['total_processing_ms_per_frame']}")
        res_sg["videos"] = video_stats; res_sg["event_counts_by_type"] = dict(sorted(defaultdict(int, {k: sum(1 for e in events if e["predicate"] == k) for k in sorted({e["predicate"] for e in events})}).items()))
        res_sg["provenance_counts"] = {p: sum(1 for e in events if e["provenance"] == p) for p in sorted({e["provenance"] for e in events})}
        res_sg["n_events"] = len(events); res_sg["relation_eval"] = {"status": "not_evaluated_no_human_relation_gt", "human_review_candidates": len(review_rows)}
        (OUT / "scene_graph_events.jsonl").write_text("\n".join(json.dumps(e, ensure_ascii=False) for e in events[:400]), encoding="utf-8")
        with open(OUT / "relation_review_candidates.csv", "w", newline="", encoding="utf-8") as f:
            w = csv.DictWriter(f, fieldnames=["candidate_id", "video_id", "t_s", "claim", "status"]); w.writeheader(); rn = random.Random(808); rn.shuffle(review_rows); w.writerows(review_rows[:60])
        sj("scene_graph_s8.json", res_sg); log("SCENE GRAPH DONE " + json.dumps({k: res_sg[k] for k in ["n_events", "provenance_counts", "event_counts_by_type"]})[:400])
    except Exception as e:
        import traceback; log("SCENE GRAPH ERR " + repr(e)[:200] + traceback.format_exc()[-500:]); sj("scene_graph_s8.json", {"error": repr(e), "traceback": traceback.format_exc()[-1500:]})
    results_elapsed = round(time.time() - t_all, 1); log("TRACKING PHASE DONE " + str(results_elapsed))
    print("FINAL_TRACKING=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))})[:800])
