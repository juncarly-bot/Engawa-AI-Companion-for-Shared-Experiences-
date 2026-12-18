"""Stage-7 Phase 2B (T4/GPU): detector comparison + tracker comparison on MOT17.
Dev sequences (seen in Stage6): MOT17-10-FRCNN, MOT17-13-FRCNN. NEW independent test: MOT17-11-FRCNN.
Detectors: public FRCNN det (Stage6 baseline), torchvision SSDLite320-MV3L, torchvision FasterRCNN-MV3L-FPN (COCO V2),
           ultralytics YOLO11s (COCO), ultralytics RT-DETR-l (COCO). Same tracker attached to each detector for separation.
Trackers: Stage6-equivalent ByteTrack, Kalman+IoU, ByteTrack-v2, OC-SORT-like, BoT-SORT-like (IoU+appearance),
           ByteTrack/BoT-SORT + ReID gallery re-association (lost-track re-identification).
ReID embeddings: raw ImageNet MobileNetV3-small, Stage6 heads (optional), OSNet x0.25 MSMT17 (pretrained), Stage7 trained MobileNetV3.
Outputs -> /content/s7_outputs : tracking_s7.json, reid_eval_s7.json, detector_eval_s7.json
Caches -> /content/s7_work : det_<name>_<seq>.npz, emb_<name>_<seq>_<etype>.npy, gtreid_<seq>.npz
"""
import gc, json, math, os, random, subprocess, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from torchvision import models
from PIL import Image
from scipy.optimize import linear_sum_assignment

OUT = Path("/content/s7_outputs"); OUT.mkdir(exist_ok=True)
WORK = Path("/content/s7_work"); WORK.mkdir(exist_ok=True)
ROOT = WORK / "mot17"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
rng = random.Random(707); np.random.seed(707); torch.manual_seed(707)
device = "cuda" if torch.cuda.is_available() else "cpu"

TRAIN_SEQS = ["MOT17-02-FRCNN", "MOT17-04-FRCNN", "MOT17-05-FRCNN", "MOT17-09-FRCNN", "MOT17-10-FRCNN", "MOT17-13-FRCNN"]
DEV_SEQS = ["MOT17-10-FRCNN", "MOT17-13-FRCNN"]; TEST_SEQ = "MOT17-11-FRCNN"; EVAL_SEQS = DEV_SEQS + [TEST_SEQ]
SEQ_FRAMES = {"MOT17-10-FRCNN": 654, "MOT17-13-FRCNN": 750, "MOT17-11-FRCNN": 900}
SEQ_WH = {"MOT17-10-FRCNN": (1920, 1080), "MOT17-13-FRCNN": (1920, 1080), "MOT17-11-FRCNN": (1920, 1080)}
def seq_img(seq, fr): return ROOT / "train" / seq / "img1" / f"{fr:06d}.jpg"

def load_gt(seq):
    p = ROOT / "train" / seq / "gt" / "gt.txt"; out = defaultdict(list)
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 8: continue
        fr = int(float(c[0])); i = int(float(c[1])); x, y, w, h = [float(v) for v in c[2:6]]; conf = float(c[6]); cls = int(float(c[7])); vis = float(c[8]) if len(c) > 8 else 1.0
        if cls != 1 or conf <= 0 or w <= 1 or h <= 1: continue
        out[fr].append((i, x, y, w, h, vis))
    return out

def load_det_txt(seq):
    p = ROOT / "train" / seq / "det" / "det.txt"; out = defaultdict(list)
    for line in p.read_text().splitlines():
        c = line.split(",")
        if len(c) < 7: continue
        fr = int(float(c[0])); x, y, w, h = [float(v) for v in c[2:6]]; score = float(c[6])
        if w <= 1 or h <= 1: continue
        out[fr].append((x, y, w, h, score))
    return out

def packs_from_per_frame(per_frame, frames):
    """per_frame: dict fr -> list (x,y,w,h,score) -> packed dict"""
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

# ============ ReID embedding models ============
MEAN = torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1); STD = torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1)

class ReIDNet(nn.Module):
    """same architecture as stage A: MobileNetV3-small + BNNeck 256 -> 128 emb"""
    def __init__(self, n_ids=100, embed_dim=128, neck_dim=256):
        super().__init__(); bb = models.mobilenet_v3_small(weights=None)
        self.backbone = nn.Sequential(bb.features, bb.avgpool, nn.Flatten())
        self.fc = nn.Linear(576, neck_dim); self.bn = nn.BatchNorm1d(neck_dim); self.emb = nn.Linear(neck_dim, embed_dim); self.cls = nn.Linear(neck_dim, n_ids)
    def embed(self, x):
        f = self.backbone(x); n = self.bn(self.fc(f)); return F.normalize(self.emb(n), dim=-1)
    def forward(self, x):
        return self.embed(x)

# OSNet x0.25 (torchreid compatible, MSMT17 pretrained weights from HF paulosantiago/osnet_x0_25_msmt17)
class ConvLayer(nn.Module):
    def __init__(self, c_in, c_out, k, s=1, p=0, g=1):
        super().__init__(); self.conv = nn.Conv2d(c_in, c_out, k, s, p, groups=g, bias=False); self.bn = nn.BatchNorm2d(c_out); self.relu = nn.ReLU(inplace=True)
    def forward(self, x): return self.relu(self.bn(self.conv(x)))
class Conv1x1(nn.Module):
    def __init__(self, c_in, c_out):
        super().__init__(); self.conv = nn.Conv2d(c_in, c_out, 1, 1, 0, bias=False); self.bn = nn.BatchNorm2d(c_out); self.relu = nn.ReLU(inplace=True)
    def forward(self, x): return self.relu(self.bn(self.conv(x)))
class Conv1x1Linear(nn.Module):
    def __init__(self, c_in, c_out):
        super().__init__(); self.conv = nn.Conv2d(c_in, c_out, 1, 1, 0, bias=False); self.bn = nn.BatchNorm2d(c_out)
    def forward(self, x): return self.bn(self.conv(x))
class LightConv3x3(nn.Module):
    def __init__(self, c_in, c_out):
        super().__init__(); self.conv1 = nn.Conv2d(c_in, c_out, 1, 1, 0, bias=False); self.conv2 = nn.Conv2d(c_out, c_out, 3, 1, 1, groups=c_out, bias=False); self.bn = nn.BatchNorm2d(c_out); self.relu = nn.ReLU(inplace=True)
    def forward(self, x): return self.relu(self.bn(self.conv2(self.conv1(x))))
class ChannelGate(nn.Module):
    def __init__(self, c_in, reduction=16):
        super().__init__(); self.global_avgpool = nn.AdaptiveAvgPool2d(1); self.fc1 = nn.Conv2d(c_in, c_in // reduction, 1, bias=True); self.relu = nn.ReLU(inplace=True); self.fc2 = nn.Conv2d(c_in // reduction, c_in, 1, bias=True); self.sigmoid = nn.Sigmoid()
    def forward(self, x):
        x = self.global_avgpool(x); return self.sigmoid(self.fc2(self.relu(self.fc1(x)))) * x
class OSBlock(nn.Module):
    def __init__(self, c_in, c_out, bottleneck_reduction=4):
        super().__init__(); mid = c_out // bottleneck_reduction
        self.conv1 = Conv1x1(c_in, mid); self.conv2a = LightConv3x3(mid, mid)
        self.conv2b = nn.Sequential(LightConv3x3(mid, mid), LightConv3x3(mid, mid))
        self.conv2c = nn.Sequential(*[LightConv3x3(mid, mid) for _ in range(3)]); self.conv2d = nn.Sequential(*[LightConv3x3(mid, mid) for _ in range(4)])
        self.gate = ChannelGate(mid); self.conv3 = Conv1x1Linear(mid, c_out); self.downsample = Conv1x1Linear(c_in, c_out) if c_in != c_out else None
    def forward(self, x):
        identity = x; x1 = self.conv1(x)
        x2 = self.gate(self.conv2a(x1)) + self.gate(self.conv2b(x1)) + self.gate(self.conv2c(x1)) + self.gate(self.conv2d(x1)); x3 = self.conv3(x2)
        if self.downsample is not None: identity = self.downsample(x)
        return F.relu(x3 + identity)
class OSNet(nn.Module):
    def __init__(self, num_classes=1041, feature_dim=512):
        super().__init__(); channels = [16, 64, 96, 128]
        self.conv1 = ConvLayer(3, channels[0], 7, s=2, p=3)
        self.conv2 = self._make(2, channels[0], channels[1], True); self.conv3 = self._make(2, channels[1], channels[2], True); self.conv4 = self._make(2, channels[2], channels[3], False)
        self.conv5 = Conv1x1(channels[3], channels[3]); self.global_avgpool = nn.AdaptiveAvgPool2d(1)
        self.fc = nn.Sequential(nn.Linear(channels[3], feature_dim), nn.BatchNorm1d(feature_dim), nn.ReLU()); self.classifier = nn.Linear(feature_dim, num_classes)
    def _make(self, layer, cin, cout, reduce):
        ls = [OSBlock(cin, cout)] + [OSBlock(cout, cout) for _ in range(1, layer)]
        if reduce: ls.append(nn.Sequential(Conv1x1(cout, cout), nn.AvgPool2d(2, stride=2)))
        return nn.Sequential(*ls)
    def forward(self, x):
        x = self.conv5(self.conv4(self.conv3(self.conv2(self.conv1(x))))); v = self.global_avgpool(x).view(x.size(0), -1); v = self.fc(v); return F.normalize(v, dim=-1)

def load_models():
    ms = {}
    # 1) raw ImageNet MobileNetV3-small
    try:
        bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); bb = bb.to(device).eval()
        for p in bb.parameters(): p.requires_grad_(False)
        ms["mobilenet_raw"] = {"model": bb, "dim": 576, "size": 128, "kind": "mobilenet"}
    except Exception as e: log("raw mobilenet load error " + repr(e))
    # 2) OSNet x0.25 MSMT17
    try:
        import requests
        op = WORK / "osnet_x0_25_msmt17.pt"
        if not op.exists():
            r = requests.get("https://huggingface.co/paulosantiago/osnet_x0_25_msmt17/resolve/main/osnet_x0_25_msmt17.pt", timeout=120); op.write_bytes(r.content)
        sd = torch.load(op, map_location="cpu", weights_only=False); m = OSNet(); m.load_state_dict(sd, strict=True); m = m.to(device).eval()
        for p in m.parameters(): p.requires_grad_(False)
        ms["osnet_msmt17"] = {"model": m, "dim": 512, "size": 128, "kind": "osnet"}
    except Exception as e: log("osnet load error " + repr(e))
    # 3) Stage7 trained MobileNet ReID
    try:
        ck = torch.load(OUT / "s7_reid_mobilenet.pt", map_location="cpu", weights_only=False)
        m = ReIDNet(n_ids=int(ck.get("n_train_ids", 471)), embed_dim=128); m.load_state_dict(ck["state_dict"], strict=True); m = m.to(device).eval()
        for p in m.parameters(): p.requires_grad_(False)
        ms["s7_mobilenet"] = {"model": m, "dim": 128, "size": 128, "kind": "mobilenet", "val": ck.get("val")}
    except Exception as e: log("s7 mobilenet load error " + repr(e))
    # 4) optional Stage6 heads (need raw 576 feature)
    if "mobilenet_raw" in ms:
        for name in ["triplet", "supcon", "ce"]:
            p = Path(f"/content/s6_reid_head_{name}.pt")
            if p.exists():
                try:
                    from_types = {"in_dim": 576, "n_ids": 132, "hid": 256, "out": 128}
                    sd = torch.load(p, map_location="cpu", weights_only=False)
                    class H(nn.Module):
                        def __init__(self):
                            super().__init__(); self.net = nn.Sequential(nn.Linear(576, 256), nn.BatchNorm1d(256), nn.ReLU(), nn.Linear(256, 128)); self.cls = nn.Linear(128, 132)
                        def forward(self, x): return F.normalize(self.net(x), dim=-1)
                    h = H();
                    # heads saved state dict keys: net.*, cls.*? load strict if matches
                    h.load_state_dict(sd, strict=True); h = h.to(device).eval(); ms["s6_" + name] = {"model": h, "dim": 128, "size": 128, "kind": "head", "raw": True}
                except Exception as e: log("s6 head load error " + name + " " + repr(e))
    log("loaded embedding models: " + json.dumps({k: v["dim"] for k, v in ms.items()}))
    return ms

@torch.no_grad()
def extract_crops_emb(ms, crops_pil, etypes, batch=256):
    """returns dict etype -> float32 normalized [N,dim]"""
    if not crops_pil: return {e: np.zeros((0, ms[e]["dim"]), dtype=np.float32) for e in etypes}
    out = {e: [] for e in etypes}
    raw_cache = {}
    def to_tensor(pils, size):
        arr = np.stack([np.asarray(im.resize((64, size), Image.BILINEAR), dtype=np.uint8) for im in pils])  # (N,size,64,3)
        x = torch.from_numpy(arr).float().permute(0, 3, 1, 2) / 255.0; return x
    for i in range(0, len(crops_pil), batch):
        chunk = crops_pil[i:i + batch]
        for e in etypes:
            spec = ms[e]; x = to_tensor(chunk, 128); x = ((x - MEAN) / STD).to(device)
            if spec["kind"] == "head":
                rawf = F.normalize(ms["mobilenet_raw"]["model"](x).float(), dim=-1); f = spec["model"](rawf)
            else:
                f = spec["model"](x)
            out[e].append(F.normalize(f.float(), dim=-1).cpu().numpy())
    return {e: np.concatenate(out[e], 0) for e in etypes}

# ============ detectors ============
def run_torchvision(name, model, seq, batch=1):
    frames = list(range(1, SEQ_FRAMES[seq] + 1)); per_frame = {}; times = []
    with torch.no_grad():
        for fr in frames:
            p = seq_img(seq, fr)
            if not p.exists(): continue
            im = Image.open(p).convert("RGB"); x = torch.from_numpy(np.asarray(im)).permute(2, 0, 1).float() / 255.0
            if device == "cuda": torch.cuda.synchronize()
            t0 = time.perf_counter(); out = model([x.to(device)])[0]
            if device == "cuda": torch.cuda.synchronize()
            times.append(time.perf_counter() - t0)
            b = out["boxes"].cpu().numpy(); s = out["scores"].cpu().numpy(); l = out["labels"].cpu().numpy()
            keep = (l == 1) & (s >= 0.005)
            b = b[keep]; s = s[keep]
            if len(s) > 300: idx = np.argsort(-s)[:300]; b = b[idx]; s = s[idx]
            rows = []
            for bb, ss in zip(b, s):
                x1, y1, x2, y2 = bb; w = max(1.0, x2 - x1); h = max(1.0, y2 - y1); rows.append((float(x1), float(y1), float(w), float(h), float(ss)))
            per_frame[fr] = rows
    return packs_from_per_frame(per_frame, frames), times

def run_ultralytics(name, weight, seq, imgsz, conf=0.02, iou=0.7):
    from ultralytics import YOLO
    m = YOLO(weight); frames = list(range(1, SEQ_FRAMES[seq] + 1)); per_frame = {}; times = []
    for fr in frames:
        p = seq_img(seq, fr)
        if not p.exists(): continue
        im = np.asarray(Image.open(p).convert("RGB"))
        if device == "cuda": torch.cuda.synchronize()
        t0 = time.perf_counter(); res = m.predict(source=im, imgsz=imgsz, conf=conf, iou=iou, classes=[0], max_det=300, verbose=False, device=0 if device == "cuda" else "cpu")[0]
        if device == "cuda": torch.cuda.synchronize()
        times.append(time.perf_counter() - t0)
        if res.boxes is None: per_frame[fr] = []; continue
        xyxy = res.boxes.xyxy.cpu().numpy(); sc = res.boxes.conf.cpu().numpy(); rows = []
        for bb, ss in zip(xyxy, sc):
            x1, y1, x2, y2 = bb; rows.append((float(x1), float(y1), float(max(1.0, x2 - x1)), float(max(1.0, y2 - y1)), float(ss)))
        per_frame[fr] = rows
    return packs_from_per_frame(per_frame, frames), times

def ensure_detectors():
    det_info = {}
    # public FRCNN (Stage6 baseline)
    for seq in EVAL_SEQS:
        p = WORK / f"det_public_frcnn_{seq}.npz"
        if not p.exists():
            d = load_det_txt(seq); pack = packs_from_per_frame(d, list(range(1, SEQ_FRAMES[seq] + 1))); save_pack(p, pack)
    det_info["public_frcnn"] = {"source": "MOT17 public FRCNN det.txt (Stage6 baseline)", "license": "MOT17 research"}
    # torchvision
    tv = [("ssdlite320", "ssdlite"), ("fasterrcnn_mv3", "fasterrcnn")]
    for name, kind in tv:
        if all((WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS):
            det_info.setdefault(name, {"source": f"torchvision {name} COCO_V1 (cached)", "weights": "torchvision COCO_V1", "license": "BSD-3-Clause (torchvision), COCO annotations", "mean_ms": None}); continue
        try:
            if kind == "ssdlite":
                w = models.detection.SSDLite320_MobileNet_V3_Large_Weights.COCO_V1; model = models.detection.ssdlite320_mobilenet_v3_large(weights=w)
                if hasattr(model, "score_thresh"): model.score_thresh = 0.01
            else:
                w = models.detection.FasterRCNN_MobileNet_V3_Large_FPN_Weights.COCO_V1; model = models.detection.fasterrcnn_mobilenet_v3_large_fpn(weights=w, box_score_thresh=0.01, rpn_pre_nms_top_n_test=1000, rpn_post_nms_top_n_test=300)
            model = model.to(device).eval(); t_all = []
            for seq in EVAL_SEQS:
                t0 = time.time(); pack, times = run_torchvision(name, model, seq); save_pack(WORK / f"det_{name}_{seq}.npz", pack); t_all += times
                log(f"detector {name} {seq} dets {len(pack['boxes'])} mean_ms {1000*np.mean(times):.1f} total {time.time()-t0:.1f}s")
            det_info[name] = {"source": str(w), "weights": "torchvision COCO_V1", "license": "BSD-3-Clause (torchvision), COCO annotations", "mean_ms": round(1000 * float(np.mean(t_all)), 2)}
            del model; gc.collect(); torch.cuda.empty_cache()
        except Exception as e:
            import traceback; log(f"detector {name} FAILED " + repr(e) + traceback.format_exc()[-800:]); det_info[name] = {"error": repr(e)}
    # ultralytics
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "ultralytics"], check=True, timeout=600); log("ultralytics installed")
    except Exception as e: log("ultralytics pip failed " + repr(e))
    for name, weight, imgsz in [("yolo11s", "yolo11s.pt", 960), ("rtdetr_l", "rtdetr-l.pt", 640)]:
        if all((WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS):
            det_info.setdefault(name, {"source": weight + " (cached; ms unknown)", "weights": "COCO pretrained (Ultralytics)", "license": "ultralytics AGPL-3.0 / weights research use; RT-DETR Apache-2.0 origin", "imgsz": imgsz, "mean_ms": None}); continue
        try:
            t_all = []
            for seq in EVAL_SEQS:
                t0 = time.time(); pack, times = run_ultralytics(name, weight, seq, imgsz); save_pack(WORK / f"det_{name}_{seq}.npz", pack); t_all += times
                log(f"detector {name} {seq} dets {len(pack['boxes'])} mean_ms {1000*np.mean(times):.1f} total {time.time()-t0:.1f}s")
            det_info[name] = {"source": weight, "weights": "COCO pretrained (Ultralytics)", "license": "ultralytics AGPL-3.0 / model weights research use; RT-DETR Apache-2.0 origin", "imgsz": imgsz, "mean_ms": round(1000 * float(np.mean(t_all)), 2)}
            gc.collect(); torch.cuda.empty_cache()
        except Exception as e:
            import traceback; log(f"detector {name} FAILED " + repr(e) + traceback.format_exc()[-800:]); det_info[name] = {"error": repr(e)}
    # Stage7 fine-tuned YOLO11s on MOT17 train (held-out 11 excluded)
    ft = Path("/content/s7_outputs/s7_yolo11s_mot17_best.pt")
    try:
        if ft.exists():
            name = "yolo11s_ft"; imgsz = 896
            if all((WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS):
                det_info.setdefault(name, {"source": "s7_yolo11s_mot17_best.pt (fine-tuned on MOT17 train 02/04/05/09/10/13; 11 held out)", "weights": "YOLO11s fine-tuned", "license": "Ultralytics AGPL-3.0; MOT17 research -> research use only", "imgsz": imgsz, "mean_ms": None})
            else:
                t_all = []
                for seq in EVAL_SEQS:
                    t0 = time.time(); pack, times = run_ultralytics(name, str(ft), seq, imgsz, conf=0.01); save_pack(WORK / f"det_{name}_{seq}.npz", pack); t_all += times
                    log(f"detector {name} {seq} dets {len(pack['boxes'])} mean_ms {1000*np.mean(times):.1f} total {time.time()-t0:.1f}s")
                det_info[name] = {"source": "s7_yolo11s_mot17_best.pt (fine-tuned on MOT17 train 02/04/05/09/10/13; 11 held out)", "weights": "YOLO11s fine-tuned", "license": "Ultralytics AGPL-3.0; MOT17 research -> research use only", "imgsz": imgsz, "mean_ms": round(1000 * float(np.mean(t_all)), 2)}
                gc.collect(); torch.cuda.empty_cache()
        else: log("no fine-tuned yolo weights found (skip yolo11s_ft)")
    except Exception as e:
        import traceback; log("detector yolo11s_ft FAILED " + repr(e) + traceback.format_exc()[-800:]); det_info["yolo11s_ft"] = {"error": repr(e)}
    return det_info

# ============ detection metrics ============
def iou_mat(A, B):
    if len(A) == 0 or len(B) == 0: return np.zeros((len(A), len(B)), dtype=np.float32)
    A = np.asarray(A, dtype=np.float32); B = np.asarray(B, dtype=np.float32)
    ax2 = A[:, 0] + A[:, 2]; ay2 = A[:, 1] + A[:, 3]; bx2 = B[:, 0] + B[:, 2]; by2 = B[:, 1] + B[:, 3]
    iw = np.maximum(0, np.minimum(ax2[:, None], bx2[None, :]) - np.maximum(A[:, 0][:, None], B[:, 0][None, :])); ih = np.maximum(0, np.minimum(ay2[:, None], by2[None, :]) - np.maximum(A[:, 1][:, None], B[:, 1][None, :]))
    inter = iw * ih; ua = A[:, 2][:, None] * A[:, 3][:, None] + B[:, 2][None, :] * B[:, 3][None, :] - inter
    return inter / np.maximum(1e-9, ua)

def det_eval_seq(pack, gt, thr, iou_thr=0.5):
    tp = fp = fn = 0; d = pack_todict(pack)
    for fr, g in gt.items():
        b, s = d.get(fr, (np.zeros((0, 4)), np.zeros(0)))
        keep = s >= thr; P = b[keep]
        if len(P) and len(g):
            G = np.array([(r[1], r[2], r[3], r[4]) for r in g], dtype=np.float32); M = iou_mat(G, P); rr, cc = linear_sum_assignment(-M); m = int((M[rr, cc] >= iou_thr).sum()); tp += m; fp += len(P) - m; fn += len(g) - m
        else: fp += len(P); fn += len(g)
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "tp": tp, "fp": fp, "fn": fn, "detA": round(tp / max(1, tp + fn + fp), 4), "threshold": thr}

def det_ap50(pack, gt, iou_thr=0.5):
    d = pack_todict(pack); all_det = []
    for fr in sorted(gt.keys()):
        b, s = d.get(fr, (np.zeros((0, 4)), np.zeros(0))); all_det += [(float(s[k]), fr, k) for k in range(len(s))]
    all_det.sort(key=lambda x: -x[0]); gt_used = defaultdict(set); tp = np.zeros(len(all_det), dtype=np.float32); fp = np.zeros(len(all_det), dtype=np.float32); npos = sum(len(v) for v in gt.values())
    # precompute per-frame GT arrays
    garr = {fr: np.array([(r[1], r[2], r[3], r[4]) for r in g], dtype=np.float32) for fr, g in gt.items()}
    for i, (s, fr, k) in enumerate(all_det):
        P = d[fr][0][k:k + 1]; G = garr.get(fr, np.zeros((0, 4), dtype=np.float32))
        if len(G) == 0: fp[i] = 1; continue
        M = iou_mat(G, P)[:, 0]; best = int(np.argmax(M))
        if M[best] >= iou_thr and best not in gt_used[fr]: gt_used[fr].add(best); tp[i] = 1
        else: fp[i] = 1
    tp_c = np.cumsum(tp); fp_c = np.cumsum(fp); rec = tp_c / max(1, npos); prec = tp_c / np.maximum(1e-9, tp_c + fp_c)
    mrec = np.concatenate([[0], rec, [1]]); mpre = np.concatenate([[0], prec, [0]]); mpre = np.maximum.accumulate(mpre[::-1])[::-1]
    ap = float(np.sum((mrec[1:] - mrec[:-1]) * mpre[1:]))
    return round(ap, 4)

# ============ ReID evaluation on GT crops (same protocol as Stage6) ============
def reid_gt_eval(ms):
    res = {}
    for seq in EVAL_SEQS:
        cache = WORK / f"gtreid_{seq}.npz"
        cached_ok = False
        if cache.exists():
            try:
                z = np.load(cache, allow_pickle=True); emb0 = {k: z[k] for k in z.files if k != "meta"}; meta = json.loads(str(z["meta"]))
                if all(e in emb0 for e in ms.keys()): emb = emb0; cached_ok = True
            except Exception: cached_ok = False
        if cached_ok:
            pass
        else:
            gt = load_gt(seq); meta_items = []; pils = []; ids = []; frs = []
            for fr in sorted(gt.keys()):
                p = seq_img(seq, fr)
                if not p.exists(): continue
                im = Image.open(p).convert("RGB")
                for r in gt[fr]:
                    i, x, y, w, h, vis = r; x1 = max(0, int(x)); y1 = max(0, int(y)); x2 = min(im.size[0], int(x + w)); y2 = min(im.size[1], int(y + h))
                    if x2 - x1 < 2 or y2 - y1 < 2: continue
                    pils.append(im.crop((x1, y1, x2, y2))); ids.append(int(i)); frs.append(int(fr))
            etypes = [e for e in ms.keys()]
            emb = {}
            for e in etypes: emb[e] = []
            for k in range(0, len(pils), 256):
                r = extract_crops_emb(ms, pils[k:k + 256], etypes, batch=256)
                for e in etypes: emb[e].append(r[e])
            emb = {e: np.concatenate(emb[e], 0) for e in etypes}; meta = {"ids": ids, "frs": frs}
            np.savez(cache, meta=np.array(json.dumps(meta)), **{e: emb[e].astype(np.float16) for e in emb})
            log(f"gtreid cache built {seq} n={len(ids)}")
        ids = meta["ids"]; frs = meta["frs"]; by_id = defaultdict(list)
        for k, i in enumerate(ids): by_id[i].append((frs[k], k))
        queries = []; q_ids = []; gallery = []; g_ids = []
        r = random.Random(1)
        for i, items in by_id.items():
            if len(items) < 8: continue
            items = sorted(items); cut = max(1, int(len(items) * 0.4))
            qs = [k for fr, k in items[:cut] if r.random() < 0.34]
            queries += qs; q_ids += [i] * len(qs)
            gl = [k for fr, k in items[cut:]]; gallery += gl; g_ids += [i] * len(gl)
        queries = np.array(queries); gallery = np.array(gallery); q_ids = np.array(q_ids); g_ids = np.array(g_ids)
        res[seq] = {}
        for e in emb:
            E = emb[e].astype(np.float32); Q = E[queries]; G = E[gallery]; sim = Q @ G.T; order = np.argsort(-sim, axis=1); rank1 = 0; aps = []
            for qi in range(len(q_ids)):
                rel = g_ids[order[qi]] == q_ids[qi]; rank1 += int(rel[0])
                if rel.any():
                    idxs = np.where(rel)[0]; prec = np.cumsum(rel)[idxs] / (idxs + 1.0); aps.append(float(prec.mean()))
            res[seq][e] = {"rank1": round(rank1 / max(1, len(q_ids)), 4), "mAP": round(float(np.mean(aps)), 4) if aps else 0.0, "n_query": int(len(q_ids)), "gallery": int(len(gallery))}
            log(f"reid {seq} {e} {res[seq][e]}")
    return res

# ============ features for detections ============
def ensure_det_emb(ms, det_name, seq, etype):
    path = WORK / f"emb_{det_name}_{seq}_{etype}.npy"
    if path.exists(): return np.load(path, mmap_mode="r")
    pack = load_pack(WORK / f"det_{det_name}_{seq}.npz"); d = pack_todict(pack); outs = []
    for fr in range(1, SEQ_FRAMES[seq] + 1):
        b, s = d.get(fr, (np.zeros((0, 4)), np.zeros(0)))
        if len(b) == 0: continue
        p = seq_img(seq, fr)
        if not p.exists(): outs.append(np.zeros((len(b), ms[etype]["dim"]), dtype=np.float32)); continue
        im = Image.open(p).convert("RGB"); W, H = im.size; pils = []
        for (x, y, w, h) in b:
            x1 = max(0, int(x)); y1 = max(0, int(y)); x2 = min(W, int(x + w)); y2 = min(H, int(y + h))
            pils.append(im.crop((max(0, x1), max(0, y1), max(x1 + 2, x2), max(y1 + 2, y2))))
        rr = extract_crops_emb(ms, pils, [etype], batch=256)[etype]; outs.append(rr.astype(np.float32))
    E = np.concatenate(outs, 0) if outs else np.zeros((0, ms[etype]["dim"]), dtype=np.float32)
    # align length to pack boxes (frames with missing image get zeros)
    n = len(pack["boxes"])
    if len(E) != n:
        E2 = np.zeros((n, ms[etype]["dim"]), dtype=np.float32); k = 0
        off = pack["offsets"]
        chunks = []; idx = 0
        # recompute per-frame with all frames to align
        E2 = None
    np.save(path, E.astype(np.float16)); return np.load(path, mmap_mode="r")

def ensure_det_emb_full(ms, det_name, seq, etype):
    """robust version: embeddings for detections with score >= 0.05; zeros for lower-score boxes (unused by tracker at HIGH/LOW thresholds)."""
    path = WORK / f"emb_{det_name}_{seq}_{etype}.npy"
    if path.exists(): return np.load(path, mmap_mode="r")
    pack = load_pack(WORK / f"det_{det_name}_{seq}.npz"); frames = pack["frames"]; off = pack["offsets"]; b = pack["boxes"]; sc = pack["scores"]
    outs = []; dim = ms[etype]["dim"]
    for k, fr in enumerate(frames):
        nb = int(off[k + 1] - off[k])
        if nb == 0: continue
        boxes = b[off[k]:off[k + 1]]; scores = sc[off[k]:off[k + 1]]
        block = np.zeros((nb, dim), dtype=np.float32); sel = np.where(scores >= 0.05)[0]
        p = seq_img(seq, int(fr))
        if len(sel) and p.exists():
            im = Image.open(p).convert("RGB"); W, H = im.size; pils = []
            for j in sel:
                x, y, w, h = boxes[j]; x1 = max(0, int(x)); y1 = max(0, int(y)); x2 = min(W, max(x1 + 2, int(x + w))); y2 = min(H, max(y1 + 2, int(y + h)))
                pils.append(im.crop((x1, y1, x2, y2)))
            block[sel] = extract_crops_emb(ms, pils, [etype], batch=256)[etype].astype(np.float32)
        outs.append(block)
    E = np.concatenate(outs, 0) if outs else np.zeros((0, dim), dtype=np.float32)
    if len(E) != len(b):
        E2 = np.zeros((len(b), dim), dtype=np.float32); n = min(len(E), len(b)); E2[:n] = E[:n]; E = E2
    np.save(path, E.astype(np.float16)); return np.load(path, mmap_mode="r")

# ============ tracker ============
def pred_pos(t): return t["box"] + t["vel"]
def update_trk(t, box, feat=None, fr=None, ema=0.9, hits=True):
    box = np.asarray(box, dtype=np.float64); vel = box - t["box"]; t["vel"] = 0.5 * t["vel"] + 0.5 * vel; t["box"] = box
    if feat is not None:
        f = feat.astype(np.float32); f = f / max(1e-9, float(np.linalg.norm(f))); t["feat"] = f if t["feat"] is None else ema * t["feat"] + (1 - ema) * f; t["feat"] = t["feat"] / max(1e-9, float(np.linalg.norm(t["feat"])))
    if fr is not None: t["last"] = fr
    if hits: t["hits"] += 1

def assign(scores, gate):
    """scores [A,B], gate bool [A,B]; maximize score; returns list (a,b)"""
    if scores.size == 0: return []
    S = np.where(gate, scores, -1e6); rr, cc = linear_sum_assignment(-S); return [(int(a), int(b)) for a, b in zip(rr, cc) if gate[a, b]]

class S7Tracker:
    def __init__(self, kind, score_high=0.5, score_low=0.0, max_age=30, iou_thr=0.3, app_w=0.0, cos_gate=0.5, reid=False, reid_thr=0.6, reid_max_age=300, min_hits_reid=3, ema=0.9, stage6_compat=False):
        self.kind = kind; self.score_high = score_high; self.score_low = score_low; self.max_age = max_age; self.iou_thr = iou_thr; self.app_w = app_w
        self.cos_gate = cos_gate; self.reid = reid; self.reid_thr = reid_thr; self.reid_max_age = reid_max_age if reid else max_age; self.min_hits_reid = min_hits_reid; self.ema = ema; self.stage6_compat = stage6_compat
        self.tracks = []; self.next_id = 1; self.frame = 0
    def _new(self, box, feat, fr, score_high=True):
        t = {"id": self.next_id, "box": np.asarray(box, dtype=np.float64), "vel": np.zeros(4), "last": fr, "hits": 1, "feat": None}
        if feat is not None:
            f = feat.astype(np.float32); t["feat"] = f / max(1e-9, float(np.linalg.norm(f)))
        self.next_id += 1; self.tracks.append(t); return t
    def _match_active(self, active, det_idx, boxes, feats, scores, mode, th):
        if not active or len(det_idx) == 0: return []
        A = np.stack([pred_pos(t) for t in active]); B = boxes[det_idx]; iou = iou_mat(A, B); sim = None
        if feats is not None and (self.app_w > 0 or mode == "app"):
            Fd = feats[det_idx]; D = Fd.shape[1]
            Ft = np.stack([t["feat"] if t["feat"] is not None else np.zeros(D, dtype=np.float32) for t in active]); sim = Ft @ Fd.T
            has = np.array([t["feat"] is not None for t in active], dtype=np.bool_)
            sim[~has, :] = -1.0
        if mode == "iou" or sim is None:
            gate = iou >= th; sc = iou + (self.app_w * np.maximum(sim, 0.0) if sim is not None else 0.0)
        else:  # app
            gate = (iou >= th) | ((sim >= self.cos_gate) & (iou >= 0.0)); sc = iou + self.app_w * np.maximum(sim, 0.0)
        return assign(sc, gate)
    def update(self, dets, scores, feats, use_reid=True):
        """dets [N,4], scores [N], feats [N,D] or None; returns ids per det (None if not output)"""
        self.frame += 1; fr = self.frame
        dets = np.asarray(dets, dtype=np.float64).reshape(-1, 4); scores = np.asarray(scores, dtype=np.float64).reshape(-1); N = len(dets); assigned = [None] * N
        feats_u = None
        if feats is not None and len(feats) == N and N > 0:
            feats_u = feats.astype(np.float32); feats_u = feats_u / np.maximum(1e-9, np.linalg.norm(feats_u, axis=1, keepdims=True))
        if self.stage6_compat:
            # exact Stage6 ByteTrack-like semantics: high>=.5, low<.5; new tracks only high; max_age 30
            active = [t for t in self.tracks if fr - t["last"] <= self.max_age]
            high = [j for j in range(N) if scores[j] >= 0.5]; low = [j for j in range(N) if scores[j] < 0.5]
            pairs = self._match_active(active, high, dets, feats_u, scores, "iou", 0.3) if high else []
            used_t = set(); used_d = set()
            for a, b in pairs:
                t = active[a]; j = high[b]; update_trk(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema); assigned[j] = t["id"]; used_t.add(id(t)); used_d.add(j)
            rem_t = [t for t in active if id(t) not in used_t]
            if rem_t and low:
                pairs2 = self._match_active(rem_t, low, dets, feats_u, scores, "iou", 0.5)
                for a, b in pairs2:
                    t = rem_t[a]; j = low[b]; update_trk(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema); assigned[j] = t["id"]; used_d.add(j)
            for j in high:
                if assigned[j] is None:
                    t = self._new(dets[j], feats_u[j] if feats_u is not None else None, fr); assigned[j] = t["id"]
            self.tracks = [t for t in self.tracks if fr - t["last"] <= self.max_age]
            return assigned
        # generic: filter by score_low
        valid = [j for j in range(N) if scores[j] >= self.score_low]
        high = [j for j in valid if scores[j] >= self.score_high]; low = [j for j in valid if scores[j] < self.score_high]
        active = [t for t in self.tracks if fr - t["last"] <= self.max_age]
        matched_tr = set()
        if self.kind in ("kalman_iou", "ocsort"):
            mode = "iou" if self.kind == "kalman_iou" else "app"
            pairs = self._match_active(active, valid, dets, feats_u, scores, mode, self.iou_thr)
            for a, b in pairs:
                t = active[a]; j = valid[b]; update_trk(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema); assigned[j] = t["id"]; matched_tr.add(id(t))
            for j in valid:
                if assigned[j] is None:
                    t = self._new(dets[j], feats_u[j] if feats_u is not None else None, fr); assigned[j] = t["id"]; matched_tr.add(id(t))
        else:
            # stage 1 high
            pairs = self._match_active(active, high, dets, feats_u, scores, "app" if self.kind == "botsort" else "iou", self.iou_thr)
            for a, b in pairs:
                t = active[a]; j = high[b]; update_trk(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema); assigned[j] = t["id"]; matched_tr.add(id(t))
            rem_active = [t for t in active if id(t) not in matched_tr]
            if rem_active and low:
                pairs2 = self._match_active(rem_active, low, dets, feats_u, scores, "iou", 0.5)
                for a, b in pairs2:
                    t = rem_active[a]; j = low[b]; update_trk(t, dets[j], feats_u[j] if feats_u is not None else None, fr, self.ema); assigned[j] = t["id"]; matched_tr.add(id(t))
            # re-id gallery before spawning new tracks
            unmatched_high = [j for j in high if assigned[j] is None]
            if self.reid and use_reid and feats_u is not None and unmatched_high:
                cand = [t for t in self.tracks if t["last"] < fr and (fr - t["last"]) <= self.reid_max_age and t["hits"] >= self.min_hits_reid and t["feat"] is not None]
                if cand:
                    Ft = np.stack([t["feat"] for t in cand]); Fd = feats_u[unmatched_high]; sim = Fd @ Ft.T
                    gate = sim >= self.reid_thr
                    # avoid ambiguous matches: require margin over second best candidate for each det
                    if sim.shape[1] > 1:
                        srt = np.sort(sim, axis=1); margin = srt[:, -1] - srt[:, -2]; gate = gate & (margin >= 0.05)[:, None]
                    pairs3 = assign(sim, gate)
                    for a, b in pairs3:
                        j = unmatched_high[a]; t = cand[b]
                        # revive: position reset, velocity zero
                        t["box"] = dets[j].copy(); t["vel"] = np.zeros(4); update_trk(t, dets[j], feats_u[j], fr, self.ema); assigned[j] = t["id"]; matched_tr.add(id(t)); t["revived"] = t.get("revived", 0) + 1
            for j in unmatched_high:
                if assigned[j] is None:
                    t = self._new(dets[j], feats_u[j] if feats_u is not None else None, fr); assigned[j] = t["id"]; matched_tr.add(id(t))
            # note: low-score unmatched dets are NOT output (ByteTrack semantics) -> return None for them
            for j in low:
                if assigned[j] is None and self.kind in ("bytetrack", "botsort"):
                    pass
        self.tracks = [t for t in self.tracks if fr - t["last"] <= self.reid_max_age]
        return assigned

def evaluate_tracks(seq, frame_ids, pred_by_frame, gt_by_frame):
    tp = fp = fn = 0; gt_total = 0; pred_total = 0; co = defaultdict(int); seq_ref = defaultdict(list)
    for fr in frame_ids:
        g = gt_by_frame.get(fr, []); p = pred_by_frame.get(fr, [])
        gt_total += len(g); pred_total += len(p)
        if len(g) and len(p):
            G = [(r[1], r[2], r[3], r[4]) for r in g]; P = [(x[1], x[2], x[3], x[4]) for x in p]
            M = iou_mat(G, P); rr, cc = linear_sum_assignment(-M); matched = 0
            for a, b in zip(rr, cc):
                if M[a, b] >= 0.5:
                    matched += 1; gid = g[a][0]; pid = p[b][0]; co[(pid, gid)] += 1; seq_ref[gid].append((fr, pid))
            tp += matched; fp += len(p) - matched; fn += len(g) - matched
        else: fp += len(p); fn += len(g)
    if co:
        pids = sorted({a for a, b in co}); gids = sorted({b for a, b in co}); Mx = np.zeros((len(pids), len(gids)))
        for (pid, gid), c in co.items(): Mx[pids.index(pid), gids.index(gid)] = c
        rr, cc = linear_sum_assignment(-Mx); idtp = int(Mx[rr, cc].sum())
    else: idtp = 0
    idf1 = 2 * idtp / max(1, (pred_total + gt_total)) if (gt_total + pred_total) else 0.0
    idsw = 0; re_total = 0; re_same = 0; re_total30 = 0; re_same30 = 0
    for gid, seqs in seq_ref.items():
        ids = [p for _, p in seqs]; frs = [f for f, _ in seqs]
        idsw += sum(1 for i in range(1, len(ids)) if ids[i] != ids[i - 1])
        for i in range(1, len(frs)):
            gap = frs[i] - frs[i - 1]
            if gap >= 10: re_total += 1; re_same += int(ids[i] == ids[i - 1])
            if gap >= 30: re_total30 += 1; re_same30 += int(ids[i] == ids[i - 1])
    mota = 1 - (fn + fp + idsw) / max(1, gt_total); deta = tp / max(1, tp + fn + fp); hota_approx = math.sqrt(max(0.0, deta * idf1))
    return {"gt_total": int(gt_total), "pred_total": int(pred_total), "tp": int(tp), "fp": int(fp), "fn": int(fn), "idtp": int(idtp), "idf1": round(float(idf1), 4), "mota": round(float(mota), 4),
            "id_switches": int(idsw), "detA": round(float(deta), 4), "hota_approx": round(float(hota_approx), 4), "reentry_events": int(re_total), "reentry_same_id_rate": round(re_same / re_total, 4) if re_total else None,
            "reentry_events_gap30": int(re_total30), "reentry_same_id_rate_gap30": round(re_same30 / re_total30, 4) if re_total30 else None}

def run_tracker_on(seq, det_pack, gt, emb=None, **kw):
    d = pack_todict(det_pack); tr = S7Tracker(**kw); frames = list(range(1, SEQ_FRAMES[seq] + 1)); pred = {}; times = []; idx_off = 0; off = det_pack["offsets"]; fr_arr = det_pack["frames"]
    # map frame -> index position
    pos = {int(fr): k for k, fr in enumerate(fr_arr)}
    for fr in frames:
        k = pos.get(fr)
        if k is None: pred[fr] = []; continue
        b = det_pack["boxes"][off[k]:off[k + 1]].astype(np.float64); s = det_pack["scores"][off[k]:off[k + 1]].astype(np.float64)
        e = emb[off[k]:off[k + 1]].astype(np.float32) if emb is not None else None
        t0 = time.perf_counter(); ids = tr.update(b, s, e); times.append(time.perf_counter() - t0)
        pred[fr] = [(ids[j], float(b[j, 0]), float(b[j, 1]), float(b[j, 2]), float(b[j, 3])) for j in range(len(ids)) if ids[j] is not None]
    met = evaluate_tracks(seq, frames, pred, gt); met["tracker_ms_per_frame_mean"] = round(1000 * float(np.mean(times)), 3); met["tracker_ms_per_frame_p95"] = round(1000 * float(np.percentile(times, 95)), 3)
    return met, tr

# ================= MAIN =================
log("loading GT")
GT = {seq: load_gt(seq) for seq in EVAL_SEQS}
ms = load_models()
log("ensuring detectors")
det_info = ensure_detectors()
log("detector info " + json.dumps(det_info, ensure_ascii=False))
# detector evaluation: threshold sweep on dev; F1-best per detector per dev combined
det_results = {"detectors": {}, "thresholds_grid": {}}
for name in det_info:
    if any(not (WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS):
        det_results["detectors"][name] = {"error": "missing detections"}; continue
    packs = {seq: load_pack(WORK / f"det_{name}_{seq}.npz") for seq in EVAL_SEQS}
    mean_s = float(np.mean([packs[seq]["scores"].mean() if len(packs[seq]["scores"]) else 0 for seq in EVAL_SEQS]))
    grid = [0.05, 0.1, 0.15, 0.2, 0.25, 0.3, 0.35, 0.4, 0.45, 0.5, 0.6, 0.7, 0.8]
    best = None; curve = []
    for th in grid:
        vals = [det_eval_seq(packs[s], GT[s], th) for s in DEV_SEQS]
        f1 = float(np.mean([v["f1"] for v in vals])); rec = float(np.mean([v["recall"] for v in vals])); prec = float(np.mean([v["precision"] for v in vals]))
        curve.append({"thr": th, "dev_f1": round(f1, 4), "dev_precision": round(prec, 4), "dev_recall": round(rec, 4), "dev_detA": round(float(np.mean([v["detA"] for v in vals])), 4)})
        if best is None or f1 > best[0]: best = (f1, th)
    thr = best[1]; row = {"chosen_threshold_devF1": thr, "source": det_info.get(name, {}).get("source", ""), "license": det_info.get(name, {}).get("license", ""), "dev": {}, "test": {}, "ap50_dev": {}, "ap50_test": {}, "detector_ms_per_frame_mean": det_info.get(name, {}).get("mean_ms"), "n_dets_raw": {s: int(len(packs[s]["boxes"])) for s in EVAL_SEQS}}
    for seq in EVAL_SEQS:
        m = det_eval_seq(packs[seq], GT[seq], thr); m["ap50"] = det_ap50(packs[seq], GT[seq]); row["dev" if seq in DEV_SEQS else "test"][seq] = m; row["ap50_dev" if seq in DEV_SEQS else "ap50_test"][seq] = m["ap50"]
        log(f"DET {name} {seq} thr {thr} P {m['precision']} R {m['recall']} F1 {m['f1']} AP50 {m['ap50']} detA {m['detA']}")
    det_results["detectors"][name] = row; det_results["thresholds_grid"][name] = curve
det_results["note"] = "MOT17 human GT boxes (class 1, IoU .5). Dev=10/13 (used for threshold selection), NEW independent test=11. Detector ms on T4/Colab GPU per frame, excluding JPEG decode (torchvision) / including ultralytics pre+post."
sj("detector_eval_s7.json", det_results)
log("detector evaluation saved")
# ReID GT eval
try:
    reid_eval = reid_gt_eval(ms); sj("reid_eval_s7.json", reid_eval)
except Exception as e:
    import traceback; log("reid_gt_eval ERROR " + repr(e) + traceback.format_exc()[-1200:]); reid_eval = {}

# Tracker comparison: first choose detections threshold per detector = chosen_threshold
def best_thr(name): return det_results["detectors"].get(name, {}).get("chosen_threshold_devF1", 0.5)
# Stage6-equivalent baseline reproduction check on 10/13 using public FRCNN
trk_res = {"note": "Dev=10/13, NEW independent test=11. Tracker ms/frame excludes detection & ReID feature extraction (measured separately). Stage6-equivalent reproduces Stage6 tracker on public FRCNN dets.",
           "stage6_equivalent": {}, "detector_separation": {}, "tracker_comparison_best_detector": {}, "reid_params_dev_grid": {}, "reentry_diagnostics": {}}
for seq in EVAL_SEQS:
    pack = load_pack(WORK / f"det_public_frcnn_{seq}.npz")
    m, tr = run_tracker_on(seq, pack, GT[seq], emb=None, kind="bytetrack", stage6_compat=True)
    trk_res["stage6_equivalent"][seq] = m; log(f"STAGE6EQ {seq} idf1 {m['idf1']} mota {m['mota']} idsw {m['id_switches']} reentry {m['reentry_same_id_rate']}")
sj("tracking_s7.json", trk_res)

# Per-detector tracker score_high sweep on DEV (motion ByteTrack); select best detector by tuned dev mean IDF1; freeze threshold for test 11.
def _sweep_sh(name, base_thr):
    cands = sorted(set([round(max(0.02, v), 2) for v in [base_thr, base_thr + 0.05, base_thr + 0.1, base_thr + 0.15, base_thr + 0.2, base_thr + 0.3, 0.4, 0.5, 0.65, 0.8, 0.9] if v <= 0.95]))
    sweep = {}
    for sh in cands:
        sl = max(0.01, min(sh * 0.3, sh - 0.05)); idfs = []; metr = {}
        for seq in DEV_SEQS:
            pack = load_pack(WORK / f"det_{name}_{seq}.npz"); m, _ = run_tracker_on(seq, pack, GT[seq], emb=None, kind="bytetrack", score_high=sh, score_low=sl, max_age=30, iou_thr=0.3); idfs.append(m["idf1"]); metr[seq] = {"idf1": m["idf1"], "idsw": m["id_switches"], "mota": m["mota"], "detA": m["detA"]}
        sweep[str(sh)] = {"score_low": round(sl, 3), "dev_mean_idf1": round(float(np.mean(idfs)), 4), "per_dev": metr}
    bk = max(sweep.items(), key=lambda kv: (kv[1]["dev_mean_idf1"], -float(kv[0])))[0]
    return float(bk), sweep[bk], sweep
trk_res["score_high_sweep_dev"] = {"by_detector": {}}
best_det = "public_frcnn"; best_dev = -1.0; best_high = 0.5
for name in det_info:
    if any(not (WORK / f"det_{name}_{seq}.npz").exists() for seq in EVAL_SEQS): continue
    try:
        base_t = float(best_thr(name)); sh_sel, info_sel, sw = _sweep_sh(name, base_t)
        per = {}
        for seq in EVAL_SEQS:
            pack = load_pack(WORK / f"det_{name}_{seq}.npz"); m, _ = run_tracker_on(seq, pack, GT[seq], emb=None, kind="bytetrack", score_high=sh_sel, score_low=info_sel["score_low"], max_age=30, iou_thr=0.3); per[seq] = m
        devm = round(float(np.mean([per[x]["idf1"] for x in DEV_SEQS])), 4)
        trk_res["detector_separation"][f"{name}:bytetrack_tuned"] = {"per_seq": per, "dev_mean_idf1": devm, "cfg": {"kind": "bytetrack", "score_high": sh_sel, "score_low": info_sel["score_low"], "max_age": 30, "iou_thr": 0.3}}
        trk_res["score_high_sweep_dev"]["by_detector"][name] = {"base_f1_threshold": base_t, "selected_score_high": sh_sel, "selected_score_low": info_sel["score_low"], "sweep": sw}
        log(f"SEP-TUNED {name} score_high {sh_sel} dev_idf1 {devm} test11 idf1 {per[TEST_SEQ]['idf1']} idsw {per[TEST_SEQ]['id_switches']} mota {per[TEST_SEQ]['mota']} reentry {per[TEST_SEQ]['reentry_same_id_rate']}")
        if devm > best_dev: best_dev, best_det, best_high = devm, name, sh_sel
    except Exception as e:
        import traceback; log(f"SEP {name} ERROR " + repr(e) + traceback.format_exc()[-400:])
    sj("tracking_s7.json", trk_res)
HIGH = float(best_high); LOW = max(0.01, min(HIGH * 0.3, HIGH - 0.05))
trk_res["best_detector"] = best_det; trk_res["best_detector_dev_mean_idf1"] = round(float(best_dev), 4); trk_res["selected_score_high"] = HIGH; trk_res["selected_score_low"] = LOW
log(f"best detector on dev (tuned score_high): {best_det} dev_idf1 {best_dev} score_high {HIGH}")
_orig_best_thr = best_thr
def best_thr(name, _H=HIGH, _bd=best_det, _orig=_orig_best_thr):
    return _H if name == _bd else _orig(name)
# Features for best detector for all embedding types (except maybe heavy heads)
etypes = [e for e in ms.keys()]
log("embedding types: " + str(etypes))
for e in etypes:
    for seq in EVAL_SEQS:
        t0 = time.time(); E = ensure_det_emb_full(ms, best_det, seq, e); log(f"det emb {best_det} {seq} {e} shape {E.shape} {time.time()-t0:.1f}s")
# base motion trackers on best detector
for kind in ["kalman_iou", "bytetrack", "ocsort"]:
    per = {}
    for seq in EVAL_SEQS:
        pack = load_pack(WORK / f"det_{best_det}_{seq}.npz"); cfg = tracker_cfg_for(best_det, kind); m, _ = run_tracker_on(seq, pack, GT[seq], emb=None, **cfg); per[seq] = m
        log(f"TRK {best_det}:{kind} {seq} idf1 {m['idf1']} mota {m['mota']} idsw {m['id_switches']} reentry {m['reentry_same_id_rate']}")
    trk_res["tracker_comparison_best_detector"][f"{kind}:motion_only"] = {"per_seq": per, "cfg": tracker_cfg_for(best_det, kind), "dev_mean_idf1": round(float(np.mean([per[s]["idf1"] for s in DEV_SEQS])), 4)}
sj("tracking_s7.json", trk_res)

# appearance trackers & gallery reid on best detector
def eval_cfg(cname, cfg, etype=None, use_reid=False, out_key="tracker_comparison_best_detector", grid_dev=False):
    per = {}
    for seq in EVAL_SEQS:
        pack = load_pack(WORK / f"det_{best_det}_{seq}.npz"); emb = np.load(WORK / f"emb_{best_det}_{seq}_{etype}.npy") if etype else None
        m, tr = run_tracker_on(seq, pack, GT[seq], emb=emb, **{**cfg, "reid": use_reid}); per[seq] = m
    dev_idf1 = round(float(np.mean([per[s]["idf1"] for s in DEV_SEQS])), 4)
    entry = {"per_seq": per, "cfg": {**cfg, "reid": use_reid, "etype": etype}, "dev_mean_idf1": dev_idf1}
    if grid_dev: trk_res["reid_params_dev_grid"][cname] = entry
    else: trk_res[out_key][cname] = entry
    log(f"TRKCFG {cname} dev_idf1 {dev_idf1} | 11 idf1 {per[TEST_SEQ]['idf1']} idsw {per[TEST_SEQ]['id_switches']} reentry {per[TEST_SEQ]['reentry_same_id_rate']} gap30 {per[TEST_SEQ]['reentry_same_id_rate_gap30']}")
    return entry

for e in etypes:
    # BoT-SORT-like with appearance (single-stage IoU+app)
    eval_cfg(f"botsort_app:{e}", {"kind": "botsort", "score_low": max(0.01, min(best_thr(best_det) * 0.3, best_thr(best_det) - 0.05)), "score_high": best_thr(best_det), "max_age": 30, "iou_thr": 0.3, "app_w": 0.6, "cos_gate": 0.45}, etype=e)
    # byte track + reid gallery linear probe (first with default thr on dev)
    eval_cfg(f"bytetrack_reid:{e}", {"kind": "bytetrack", "score_low": max(0.01, min(best_thr(best_det) * 0.3, best_thr(best_det) - 0.05)), "score_high": best_thr(best_det), "max_age": 30, "iou_thr": 0.3}, etype=e, use_reid=True, grid_dev=True)

# choose best embedding & reid threshold from dev grid for bytetrack_reid
grid = trk_res["reid_params_dev_grid"]
ranked = sorted([(v["dev_mean_idf1"], k) for k, v in grid.items()], reverse=True)
log("dev grid top: " + str(ranked[:6]))
best_key = ranked[0][1] if ranked else None
if best_key:
    be = best_key.split(":")[-1]
    best_cfg = grid[best_key]["cfg"]
    trk_res["tracker_comparison_best_detector"]["bytetrack_reid_best:" + be] = grid[best_key]
    # grid reid thresholds on dev for chosen embedding (and others quickly): vary reid_thr and max age
    for e in etypes:
        for rthr in [0.45, 0.55, 0.65, 0.75]:
            for rmax in [60, 300]:
                eval_cfg(f"grid:{e}:thr{rthr}:age{rmax}", {"kind": "bytetrack", "score_low": max(0.01, min(best_thr(best_det) * 0.3, best_thr(best_det) - 0.05)), "score_high": best_thr(best_det), "max_age": 30, "iou_thr": 0.3, "reid_thr": rthr, "reid_max_age": rmax}, etype=e, use_reid=True, grid_dev=True)
        # BoT-SORT + reid best config per e
        eval_cfg(f"botsort_reid:{e}", {"kind": "botsort", "score_low": max(0.01, min(best_thr(best_det) * 0.3, best_thr(best_det) - 0.05)), "score_high": best_thr(best_det), "max_age": 30, "iou_thr": 0.3, "app_w": 0.6, "cos_gate": 0.45, "reid_thr": 0.55, "reid_max_age": 300}, etype=e, use_reid=True, grid_dev=True)
    # choose final best config on dev over the grid
    allgrid = trk_res["reid_params_dev_grid"]
    ranked2 = sorted([(v["dev_mean_idf1"], k) for k, v in allgrid.items()], reverse=True)
    trk_res["dev_grid_top10"] = [(k, v) for v, k in ranked2[:10]]
    top_key = ranked2[0][1]; trk_res["selected_config_on_dev"] = {"name": top_key, **allgrid[top_key]}
    log(f"SELECTED dev config {top_key} dev_idf1 {ranked2[0][0]} -> test11 {allgrid[top_key]['per_seq'][TEST_SEQ]}")
# timing summary
trk_res["timing"] = {"note": "T4/Colab GPU timings; detector excludes JPEG decode; ReID feature ms/frame measured from embedding extraction elapsed (see logs); tracker excludes features."}
sj("tracking_s7.json", trk_res)
log("STAGE B DONE")
print("FINAL_TRACK_B=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*"))}))
