"""Stage-8 ReID clean-split retrain (T4): MOT17 train seqs 02,04,05,09 ONLY; DEV 10,13 and TEST 11 completely unseen.
Fixes Stage7 leakage where dev 10/13 were included in ReID fine-tuning. Same architecture/recipe as Stage7 (MobileNetV3-small, BNNeck 256->128, CE+triplet).
Outputs -> /content/s8_outputs/reid/{s8_reid_mobilenet.pt, reid_s8_metrics.json}; MOT17 raw media ephemeral.
"""
import gc, json, math, os, random, time
from collections import defaultdict
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
from torchvision import models
from PIL import Image
OUT = Path("/content/s8_outputs/reid"); OUT.mkdir(parents=True, exist_ok=True)
WORK = Path("/content/s8_work"); ROOT = WORK / "mot17"
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
device = "cuda" if torch.cuda.is_available() else "cpu"
TRAIN_SEQS = ["MOT17-02-FRCNN", "MOT17-04-FRCNN", "MOT17-05-FRCNN", "MOT17-09-FRCNN"]
DEV_SEQS = ["MOT17-10-FRCNN", "MOT17-13-FRCNN"]; TEST_SEQ = "MOT17-11-FRCNN"; ALL_SEQS = TRAIN_SEQS + DEV_SEQS + [TEST_SEQ]
MAX_PER_ID = 70
if not (ROOT / "train" / ALL_SEQS[-1] / "img1").exists():
    from huggingface_hub import snapshot_download
    patterns = []
    for seq in ALL_SEQS: patterns += [f"train/{seq}/img1/*", f"train/{seq}/gt/*", f"train/{seq}/det/*", f"train/{seq}/seqinfo.ini"]
    t0 = time.time(); snapshot_download(repo_id="Lekim89/MOT17", repo_type="dataset", allow_patterns=patterns, local_dir=str(ROOT)); log(f"MOT17 ready {time.time()-t0:.0f}s")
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
meta_path = WORK / "clean_crops_meta.npz"; crops_path = WORK / "clean_crops_u8.npy"
stats = {}
if meta_path.exists() and crops_path.exists():
    m = np.load(meta_path); ids_all = m["ids"]; N = len(ids_all); stats = json.loads(str(m["stats"])); log(f"crops cached N={N}")
else:
    records = []; all_ids = {}; gid = 0; per_seq = {}
    for si, seq in enumerate(TRAIN_SEQS):
        gt = load_gt(seq); by_id = defaultdict(list)
        for fr, rows in gt.items():
            for (i, x, y, w, h, vis) in rows:
                if vis >= 0.3 and w >= 12 and h >= 24 and 1.2 <= h / w <= 5.5: by_id[i].append((fr, x, y, w, h))
        kept_ids = kept = 0
        for lid, items in by_id.items():
            if len(items) < 4: continue
            items = sorted(items)
            if len(items) > MAX_PER_ID:
                idx = np.linspace(0, len(items) - 1, MAX_PER_ID).astype(int); items = [items[k] for k in idx]
            for (fr, x, y, w, h) in items: records.append((si, fr, gid, x, y, w, h))
            gid += 1; kept_ids += 1; kept += len(items)
        per_seq[seq] = {"crops": kept, "ids": kept_ids}; log(f"{seq} crops {kept} ids {kept_ids}")
    random.Random(SEED).shuffle(records); N = len(records)
    crops = np.lib.format.open_memmap(crops_path, mode="w+", dtype=np.uint8, shape=(N, 128, 64, 3)); ids_arr = np.zeros(N, np.int32)
    by_sf = defaultdict(list)
    for k, (si, fr, g, x, y, w, h) in enumerate(records): by_sf[(si, fr)].append((k, g, x, y, w, h))
    t0 = time.time(); done = 0
    for (si, fr), lst in by_sf.items():
        p = seq_img(TRAIN_SEQS[si], fr)
        if not p.exists(): continue
        im = Image.open(p).convert("RGB")
        for (k, g, x, y, w, h) in lst:
            c = im.crop((int(x), int(y), int(x + w), int(y + h))).resize((64, 128), Image.BILINEAR); crops[k] = np.asarray(c, dtype=np.uint8); ids_arr[k] = g; done += 1
        if done % 5000 < len(lst): log(f"crops {done}/{N} {time.time()-t0:.0f}s")
    crops.flush(); del crops; ids_all = ids_arr
    stats = {"n_crops": int(N), "n_ids": int(len(set(ids_all.tolist()))), "train_sequences": TRAIN_SEQS, "dev_unseen": DEV_SEQS, "test_unseen": TEST_SEQ, "max_per_id": MAX_PER_ID, "per_sequence": per_seq, "filters": "GT class=1, vis>=0.3, w>=12,h>=24, 1.2<=h/w<=5.5, >=4 crops/id, resized 64x128"}
    np.savez(meta_path, ids=ids_all, stats=np.array(json.dumps(stats))); log(f"built clean crops N={N} ids={stats['n_ids']}")
ids_all = np.asarray(np.load(meta_path)["ids"]); unique_ids = np.unique(ids_all)
rng = random.Random(SEED + 1); val_ids = set(rng.sample([int(x) for x in unique_ids], max(1, int(len(unique_ids) * 0.15))))
train_ids_set = set(int(x) for x in unique_ids) - val_ids
train_idx = np.array([i for i, y in enumerate(ids_all) if int(y) in train_ids_set]); val_idx = np.array([i for i, y in enumerate(ids_all) if int(y) in val_ids])
id2label = {int(y): k for k, y in enumerate(sorted(train_ids_set))}; y_train = np.array([id2label[int(ids_all[i])] for i in train_idx], dtype=np.int64)
log(f"train crops {len(train_idx)} ids {len(train_ids_set)} | val crops {len(val_idx)} ids {len(val_ids)}")
class ReIDNet(nn.Module):
    def __init__(self, n_ids, embed_dim=128, neck_dim=256):
        super().__init__(); bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1)
        self.backbone = nn.Sequential(bb.features, bb.avgpool, nn.Flatten()); self.fc = nn.Linear(576, neck_dim); self.bn = nn.BatchNorm1d(neck_dim); self.emb = nn.Linear(neck_dim, embed_dim); self.cls = nn.Linear(neck_dim, n_ids)
    def forward(self, x):
        f = self.backbone(x); n = self.bn(self.fc(f)); e = F.normalize(self.emb(n), dim=-1); return self.cls(n), e
    def embed(self, x): return self.forward(x)[1]
def batch_hard_triplet(emb, labels, margin=0.3):
    D = torch.cdist(emb, emb); same = labels[:, None] == labels[None, :]; eye = torch.eye(len(labels), dtype=torch.bool, device=emb.device)
    pos = D.masked_fill(~same | eye, -1e9).max(1).values; neg = D.masked_fill(same | eye, 1e9).min(1).values; loss = F.relu(pos - neg + margin); valid = (neg < 1e8) & (pos > -1e8)
    return loss[valid].mean() if valid.any() else emb.sum() * 0.0
MEAN = torch.tensor([0.485, 0.456, 0.406]).view(1, 3, 1, 1); STD = torch.tensor([0.229, 0.224, 0.225]).view(1, 3, 1, 1)
crops_mm = np.load(crops_path, mmap_mode="r")
def norm(x): return (x - MEAN.to(x.device)) / STD.to(x.device)
def augment(x):
    B = x.shape[0]; flip = torch.rand(B) < 0.5; x[flip] = torch.flip(x[flip], dims=[3]); b = (torch.rand(B, 1, 1, 1) - 0.5) * 0.3; c = 1.0 + (torch.rand(B, 1, 1, 1) - 0.5) * 0.3; x = (x * c + b).clamp(0, 1)
    for i in range(B):
        if random.random() < 0.3:
            eh = random.randint(8, 32); ew = random.randint(6, 20); y0 = random.randint(0, 128 - eh); x0 = random.randint(0, 64 - ew); x[i, :, y0:y0 + eh, x0:x0 + ew] = 0.0
    return x
train_by_label = defaultdict(list)
for j, i in enumerate(train_idx): train_by_label[int(y_train[j])].append(int(i))
labels_list = sorted(train_by_label.keys())
@torch.no_grad()
def eval_val(model):
    model.eval(); by_id = defaultdict(list)
    for i in val_idx: by_id[int(ids_all[i])].append(int(i))
    embs = {}; r2 = random.Random(1)
    for vid, items in by_id.items():
        items = items if len(items) <= 40 else r2.sample(items, 40)
        xs = [model.embed(norm(torch.from_numpy(np.ascontiguousarray(crops_mm[items[k:k + 128]])).float().permute(0, 3, 1, 2) / 255.0).to(device)).cpu().numpy() for k in range(0, len(items), 128)]
        embs[vid] = np.concatenate(xs, 0); by_id[vid] = items
    q = []; g = []; qid = []; gid = []
    for vid, items in by_id.items():
        if len(items) < 4: continue
        cut = max(1, int(len(items) * 0.4)); E = embs[vid]
        for k in range(cut):
            if k % 2 == 0: q.append(E[k]); qid.append(vid)
        for k in range(cut, len(items)): g.append(E[k]); gid.append(vid)
    if not q: return {"rank1": 0.0, "mAP": 0.0, "n_query": 0}
    Q = np.stack(q); G = np.stack(g); gid = np.array(gid); qid = np.array(qid); sim = Q @ G.T; order = np.argsort(-sim, axis=1); rank1 = 0; aps = []
    for i in range(len(qid)):
        rel = gid[order[i]] == qid[i]; rank1 += int(rel[0])
        if rel.any():
            idxs = np.where(rel)[0]; prec = np.cumsum(rel)[idxs] / (idxs + 1.0); aps.append(float(prec.mean()))
    return {"rank1": round(rank1 / len(qid), 4), "mAP": round(float(np.mean(aps)), 4) if aps else 0.0, "n_query": int(len(qid))}

EPOCHS = 26; BS_IDS = 32; K = 4; STEPS_PER_EPOCH = max(1, len(train_idx) // (BS_IDS * K)); TOTAL_STEPS = EPOCHS * STEPS_PER_EPOCH
best_path = OUT / "s8_reid_mobilenet.pt"; last_path = OUT / "s8_reid_mobilenet_last.pt"
torch.manual_seed(SEED); model = ReIDNet(len(labels_list)).to(device); nparams = sum(p.numel() for p in model.parameters()); log(f"ReIDNet params {nparams}")
backbone_params = list(model.backbone.parameters()); new_params = [p for n, p in model.named_parameters() if not n.startswith("backbone.")]
opt = torch.optim.AdamW([{"params": backbone_params, "lr": 1.5e-4}, {"params": new_params, "lr": 1.5e-3}], weight_decay=5e-4); ce = nn.CrossEntropyLoss(label_smoothing=0.1)
t0 = time.time(); best = {"rank1": -1}; step = 0; curve = []
for ep in range(EPOCHS):
    for g in opt.param_groups:
        base = 1.5e-4 if g["params"] is backbone_params else 1.5e-3; g["lr"] = base * min(1.0, (step + 1) / 120) * 0.5 * (1 + math.cos(math.pi * step / TOTAL_STEPS))
    model.train(); losses = []; accs = []
    for it in range(STEPS_PER_EPOCH):
        chosen = random.sample(labels_list, min(BS_IDS, len(labels_list))); idxs = []
        for lb in chosen: idxs += [random.choice(train_by_label[lb]) for _ in range(K)]
        batch = crops_mm[np.array(idxs)]; x = torch.from_numpy(np.ascontiguousarray(batch)).float().permute(0, 3, 1, 2) / 255.0; y = torch.tensor([id2label[int(ids_all[i])] for i in idxs], dtype=torch.long)
        x = norm(augment(x)).to(device); y = y.to(device); logits, emb = model(x); loss = ce(logits, y) + 0.5 * batch_hard_triplet(emb, y, margin=0.3)
        opt.zero_grad(); loss.backward(); opt.step(); losses.append(float(loss.item())); accs.append(float((logits.argmax(1) == y).float().mean().item())); step += 1
    rec = {"epoch": ep + 1, "loss": round(float(np.mean(losses[-50:])), 4), "train_id_acc": round(float(np.mean(accs[-50:])), 4), "elapsed_s": round(time.time() - t0, 1)}
    if (ep + 1) % 5 == 0 or ep == EPOCHS - 1:
        vm = eval_val(model); rec["val"] = vm
        if vm["rank1"] + vm["mAP"] > best["rank1"] + best.get("mAP", 0):
            best = dict(vm); torch.save({"state_dict": model.state_dict(), "n_train_ids": len(labels_list), "embed_dim": 128, "val": vm, "epoch": ep + 1}, best_path); log(f"new best ep {ep+1} val {vm}")
    curve.append(rec)
    if (ep + 1) % 5 == 0: log(json.dumps(rec))
    torch.save({"state_dict": model.state_dict(), "n_train_ids": len(labels_list), "embed_dim": 128, "epoch": ep + 1}, last_path)
ck = torch.load(best_path, map_location="cpu", weights_only=False); model.load_state_dict(ck["state_dict"]); model.eval()
# held-out GT ReID eval on DEV 10,13 and TEST 11 (not used in any training)
def reid_gt_seq(seq):
    gt = load_gt(seq); pils = []; ids = []; frs = []
    for fr in sorted(gt.keys()):
        p = seq_img(seq, fr)
        if not p.exists(): continue
        im = Image.open(p).convert("RGB")
        for (i, x, y, w, h, vis) in gt[fr]:
            x1 = max(0, int(x)); y1 = max(0, int(y)); x2 = min(im.size[0], int(x + w)); y2 = min(im.size[1], int(y + h))
            if x2 - x1 < 2 or y2 - y1 < 2: continue
            pils.append(im.crop((x1, y1, x2, y2))); ids.append(int(i)); frs.append(int(fr))
    embs = []
    with torch.no_grad():
        for k in range(0, len(pils), 256):
            arr = np.stack([np.asarray(im.resize((64, 128), Image.BILINEAR), dtype=np.uint8) for im in pils[k:k + 256]])
            x = norm(torch.from_numpy(arr).float().permute(0, 3, 1, 2) / 255.0).to(device); embs.append(model.embed(x).cpu().numpy())
    E = np.concatenate(embs, 0); by_id = defaultdict(list)
    for k, i in enumerate(ids): by_id[i].append((frs[k], k))
    q = []; g = []; qid = []; gid = []; r = random.Random(1)
    for i, items in by_id.items():
        if len(items) < 8: continue
        items = sorted(items); cut = max(1, int(len(items) * 0.4)); qs = [k for fr, k in items[:cut] if r.random() < 0.34]
        q += qs; qid += [i] * len(qs); gl = [k for fr, k in items[cut:]]; g += gl; gid += [i] * len(gl)
    Q = E[np.array(q)]; G = E[np.array(g)]; qid = np.array(qid); gid = np.array(gid); sim = Q @ G.T; order = np.argsort(-sim, axis=1); rank1 = 0; aps = []
    for i in range(len(qid)):
        rel = gid[order[i]] == qid[i]; rank1 += int(rel[0])
        if rel.any():
            idxs = np.where(rel)[0]; prec = np.cumsum(rel)[idxs] / (idxs + 1.0); aps.append(float(prec.mean()))
    return {"rank1": round(rank1 / max(1, len(qid)), 4), "mAP": round(float(np.mean(aps)), 4) if aps else 0.0, "n_query": int(len(qid)), "gallery": int(len(g))}
heldout = {}
for seq in DEV_SEQS + [TEST_SEQ]:
    heldout[seq] = reid_gt_seq(seq); log(f"heldout reid {seq} {heldout[seq]}")
sj("reid_s8_metrics.json", {"dataset": stats, "model": "MobileNetV3-small full fine-tune (clean split: train 02,04,05,09 only; dev 10,13 & test 11 unseen)", "n_train_crops": int(len(train_idx)), "n_train_ids": len(train_ids_set), "epochs": EPOCHS, "total_steps": TOTAL_STEPS, "params": int(nparams), "train_seconds": round(time.time() - t0, 1), "best_val": best, "heldout_gt": heldout, "weights_bytes": best_path.stat().st_size, "curve": curve[-8:]})
log("REID CLEAN DONE " + json.dumps(heldout))
print("FINAL_REID=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("s8_reid*"))}))
