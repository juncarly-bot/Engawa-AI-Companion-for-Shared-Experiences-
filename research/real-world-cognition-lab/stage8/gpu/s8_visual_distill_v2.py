"""Stage-8 visual distillation v2 (fix): the v1 students failed because (a) raw 200-dim features have wildly different scales and
(b) soft targets were an average of a strong CNN and weak HGB. v2 standardizes features (train mean/std stored in checkpoint),
trains on OLD train clip sequences (hard event-window labels + soft teacher), selects thresholds on a held-out OLD sequence split,
and evaluates on NEW clips + NEW films (X8 cached). Saves v2 weights separately; does NOT overwrite v1.
Outputs -> /content/s8_outputs/visual/s8_vis_{kind}_v2.pt and visual_distill_v2.json
"""
import json, math, random, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
VIS = Path("/content/s8_outputs/visual"); WORK = Path("/content/s8_work")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED); device = "cuda" if torch.cuda.is_available() else "cpu"
D8 = 200
IMPORTANT = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]
BENIGN = ["pan", "zoom", "scroll", "flash", "fade", "blur", "wipe", "cut", "natural"]
class MLPSeq(nn.Module):
    def __init__(self, din=D8, win=8, hid=96):
        super().__init__(); self.win = win; self.net = nn.Sequential(nn.Linear(din * win, hid), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(hid, hid // 2), nn.ReLU(inplace=True), nn.Linear(hid // 2, 1))
    def forward(self, x):
        B, T, D = x.shape; xp = F.pad(x, (0, 0, self.win - 1, 0)); xs = torch.stack([xp[:, i:i + T] for i in range(self.win)], 2); return self.net(xs.reshape(B, T, -1)).squeeze(-1)
class TCN(nn.Module):
    def __init__(self, din=D8, ch=64):
        super().__init__(); self.inp = nn.Conv1d(din, ch, 1); self.dils = [1, 2, 4, 8]; self.convs = nn.ModuleList([nn.Conv1d(ch, ch, 3, dilation=d) for d in self.dils]); self.bns = nn.ModuleList([nn.BatchNorm1d(ch) for _ in self.dils]); self.drop = nn.Dropout(0.1); self.head = nn.Conv1d(ch, 1, 1)
    def forward(self, x):
        h = self.inp(x.transpose(1, 2))
        for conv, bn, d in zip(self.convs, self.bns, self.dils): h = h + self.drop(F.relu(bn(conv(F.pad(h, (2 * d, 0))))))
        return self.head(h).squeeze(1)
class GRUModel(nn.Module):
    def __init__(self, din=D8, hid=64):
        super().__init__(); self.gru = nn.GRU(din, hid, batch_first=True); self.head = nn.Linear(hid, 1)
    def forward(self, x): return self.head(self.gru(x)[0]).squeeze(-1)
class SmallTransformer(nn.Module):
    def __init__(self, din=D8, d=64, nh=4, ff=128, layers=1):
        super().__init__(); self.inp = nn.Linear(din, d); self.pos = nn.Parameter(torch.zeros(1, 256, d)); self.layers = nn.TransformerEncoderLayer(d, nh, ff, dropout=0.1, batch_first=True, norm_first=True); self.enc = nn.TransformerEncoder(self.layers, num_layers=layers); self.head = nn.Linear(d, 1)
    def forward(self, x):
        T = x.shape[1]; pos = self.pos if T <= self.pos.shape[1] else F.pad(self.pos, (0, 0, 0, T - self.pos.shape[1])); h = self.inp(x) + pos[:, :T]; mask = torch.triu(torch.ones(T, T, device=x.device, dtype=torch.bool), diagonal=1); return self.head(self.enc(h, mask=mask)).squeeze(-1)
def nparams(m): return int(sum(p.numel() for p in m.parameters()))

vd = np.load(VIS / "visual_eval_data.npz", allow_pickle=True)
Xtr_all = vd["train_seq_X8"].astype(np.float32); Ytr_all = vd["train_seq_y"].astype(np.float32); Str_all = vd["train_seq_soft"].astype(np.float32)
new_X8 = vd["new_X8"].astype(np.float32); new_event = vd["new_event"]; new_imp = vd["new_important"]; new_onset = vd["new_onset"]
# split 160 train sequences: 128 train / 32 val (stratified positive/negative)
pos_idx = [i for i in range(len(Ytr_all)) if Ytr_all[i].sum() > 0]; neg_idx = [i for i in range(len(Ytr_all)) if Ytr_all[i].sum() == 0]
rng = random.Random(SEED); rng.shuffle(pos_idx); rng.shuffle(neg_idx)
val_idx = sorted(pos_idx[:max(4, len(pos_idx) // 5)] + neg_idx[:max(4, len(neg_idx) // 5)]); tr_idx = [i for i in range(len(Ytr_all)) if i not in set(val_idx)]
# feature standardization from train frames
frames = Xtr_all[tr_idx].reshape(-1, D8); F_MEAN = frames.mean(0); F_STD = frames.std(0) + 1e-3
def norm_t(x): return torch.clamp((x - torch.tensor(F_MEAN, device=x.device)) / torch.tensor(F_STD, device=x.device), -8.0, 8.0)
def norm_np(x): return np.clip((x - F_MEAN) / F_STD, -8.0, 8.0).astype(np.float32)
log(f"train seqs {len(tr_idx)} (pos {sum(1 for i in tr_idx if Ytr_all[i].sum() > 0)}) val {len(val_idx)} (pos {sum(1 for i in val_idx if Ytr_all[i].sum() > 0)})")

def seq_prob(model, X):
    model.eval(); outs = []
    X = np.asarray(X)
    xs = [X] if X.ndim == 2 else [X[i] for i in range(len(X))]
    with torch.no_grad():
        for xi in xs:
            x = torch.from_numpy(norm_np(xi)).float()[None].to(device); lg = model(x)
            if lg.dim() == 1: lg = lg[None]
            outs.append(torch.sigmoid(lg)[0].cpu().numpy().astype(np.float32))
    return np.stack(outs, 0)

def train_v2(kind, epochs=70, lr=3e-3, bs=32, noise=0.05, fdrop=0.08):
    torch.manual_seed(SEED)
    model = {"mlp": lambda: MLPSeq(), "tcn": lambda: TCN(), "gru": lambda: GRUModel(), "transformer": lambda: SmallTransformer()}[kind]().to(device)
    opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4)
    steps = math.ceil(len(tr_idx) / bs) * epochs; sched = torch.optim.lr_scheduler.CosineAnnealingLR(opt, T_max=steps)
    Xt = torch.tensor(norm_np(Xtr_all[tr_idx])); Yt = torch.tensor(Ytr_all[tr_idx]); St = torch.tensor(Str_all[tr_idx])
    rngt = random.Random(SEED); t0 = time.time(); best = None
    for ep in range(epochs):
        model.train(); perm = torch.randperm(len(Xt))
        for i in range(0, len(Xt), bs):
            idx = perm[i:i + bs]; xb = Xt[idx].clone()
            if noise > 0: xb = xb + torch.randn_like(xb) * noise
            if fdrop > 0: xb = xb * (torch.rand_like(xb) > fdrop).float()
            xb = xb.to(device); yb = Yt[idx].to(device); sb = St[idx].to(device)
            opt.zero_grad(); lg = model(xb)
            loss = F.binary_cross_entropy_with_logits(lg, yb, pos_weight=torch.tensor(4.0, device=device)) + 0.3 * F.binary_cross_entropy_with_logits(lg, (sb > 0.5).float(), pos_weight=torch.tensor(4.0, device=device))
            loss.backward(); opt.step(); sched.step()
        if (ep + 1) % 10 == 0 or ep == epochs - 1:
            pv = seq_prob(model, Xtr_all[val_idx]); yv = Ytr_all[val_idx].max(1); best_th, best_f1 = 0.5, -1
            for th in np.linspace(0.05, 0.95, 37):
                pred = (pv.max(1) >= th).astype(int); tp = int(((pred == 1) & (yv == 1)).sum()); fp = int(((pred == 1) & (yv == 0)).sum()); fn = int(((pred == 0) & (yv == 1)).sum()); f1 = 2 * tp / max(1, 2 * tp + fp + fn)
                if f1 > best_f1: best_f1, best_th = float(f1), float(th)
            rec = {"ep": ep + 1, "val_f1": round(best_f1, 4), "thr": round(best_th, 3), "t": round(time.time() - t0, 1)}
            if best is None or best_f1 > best["val_f1"]:
                best = {**rec, "state": {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}}; log(f"{kind} ep{ep+1} valF1 {best_f1:.3f} thr {best_th:.2f} ({best['t']}s)")
    model.load_state_dict(best["state"]); model.eval()
    return model, float(best["thr"]), {k: v for k, v in best.items() if k != "state"}

def eval_vis_clips(probs, thr, strict=False):
    recs = {}
    for ev in IMPORTANT:
        idx = [i for i, e in enumerate(new_event) if e == ev]
        win = 3 if strict else {"notification": 5, "notif_left": 5, "badge": 5, "popup": 4, "subtitle": 14, "subtitle_change": 14, "hud_change": 6, "hud_number": 8}[ev]
        det = sum(1 for i in idx if probs[i, int(new_onset[i]):int(new_onset[i]) + win].max() >= thr); recs[ev] = det / max(1, len(idx))
    imp_idx = [i for i in range(len(new_event)) if new_imp[i] == 1]; ben_idx = [i for i in range(len(new_event)) if new_imp[i] == 0]
    tp = sum(1 for i in imp_idx if probs[i, int(new_onset[i]):int(new_onset[i]) + 3].max() >= thr); fp = sum(1 for i in ben_idx if probs[i, 10:17].max() >= thr)
    r3 = sum(1 for i in imp_idx if any(10 <= int(j) <= 12 for j in np.argsort(-probs[i])[:3])) / max(1, len(imp_idx))
    macro = float(np.mean(list(recs.values()))); prec = tp / max(1, tp + fp)
    return {"macro_recall_persistence_window": round(macro, 4), "event_precision": round(prec, 4), "event_f1": round(2 * prec * macro / max(1e-9, prec + macro), 4), "recall_at3": round(float(r3), 4), "recall_by_event": {k: round(v, 4) for k, v in recs.items()}, "triggered_benign": int(fp)}
def eval_film(probs_by_film, y_by_film, thr):
    fms = {}
    for k in probs_by_film:
        p = probs_by_film[k]; y = y_by_film[k]; pred = (p >= thr).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
        pr = tp / max(1, tp + fp); rc = tp / max(1, tp + fn); f1 = 2 * pr * rc / max(1e-9, pr + rc)
        dur_min = len(y) / 2 / 60.0; ep = 0; last = -10
        for i in np.where((pred == 1) & (y == 0))[0]:
            if i - last > 2: ep += 1
            last = i
        fms[k] = {"f1": round(f1, 4), "precision": round(pr, 4), "recall": round(rc, 4), "fp_episodes_per_min": round(ep / dur_min, 3), "selection": round(float(pred.mean()), 4)}
    return {"mean_f1": round(float(np.mean([v["f1"] for v in fms.values()])), 4), "mean_selection": round(float(np.mean([v["selection"] for v in fms.values()])), 4), "pooled_fp_episodes_per_min": round(sum(v["fp_episodes_per_min"] * len(y_by_film[k]) / 2 / 60 for k, v in fms.items()) / sum(len(y_by_film[k]) / 2 / 60 for k in fms), 3), "per_film": fms}
# load NEW films X8 & y
nf = np.load(VIS / "visual_new_films_probs.npz")
film_keys = ["sintel", "spring", "cosmos", "spritefright", "agent327"]; film_X = {k: nf[f"{k}__X8"].astype(np.float32) for k in film_keys if f"{k}__X8" in nf}; film_y = {k: nf[f"{k}__y"].astype(np.int8) for k in film_keys if f"{k}__y" in nf}
res = {"schema": "engawa-stage8-visual-distill-v2", "note": "v2 fixes feature standardization + hard event-window labels + val split threshold selection (OLD train clips); NEW clips/films untouched for training/threshold.", "val_split": {"train": len(tr_idx), "val": len(val_idx)}, "models": {}}
for kind, ep, lr in [("mlp", 80, 3e-3), ("tcn", 60, 2e-3), ("gru", 60, 2e-3), ("transformer", 50, 1.5e-3)]:
    try:
        model, thr, best = train_v2(kind, epochs=ep, lr=lr)
        p_new = seq_prob(model, new_X8); p_films = {k: seq_prob(model, film_X[k]) for k in film_X}
        r = {"n_params": nparams(model), "val_best": best, "threshold_from_old_val": thr, "new_clips_persistence_window": eval_vis_clips(p_new, thr), "new_clips_strict_onset_window": eval_vis_clips(p_new, thr, strict=True), "new_films_proxy": eval_film(p_films, film_y, thr)}
        # also best-threshold sweep on NEW clips (diagnostic)
        sw = [{"thr": round(float(t), 2), **eval_vis_clips(p_new, float(t))} for t in [0.1, 0.2, 0.3, 0.4, 0.5, 0.6, 0.7]]
        r["new_clip_threshold_sweep_diagnostic"] = sw
        res["models"][kind + "_v2"] = r
        torch.save({"state_dict": model.state_dict(), "kind": kind, "din": D8, "feature_mean": F_MEAN.tolist(), "feature_std": F_STD.tolist(), "threshold_old_val": thr, "n_params": nparams(model), "note": "v2 standardized inputs: x_std=clip((x-mean)/std,-8,8)"}, VIS / f"s8_vis_{kind}_v2.pt")
        log(f"V2 {kind} thr {thr} new clip macro {r['new_clips_persistence_window']['macro_recall_persistence_window']} prec {r['new_clips_persistence_window']['event_precision']} r@3 {r['new_clips_persistence_window']['recall_at3']} film {r['new_films_proxy']['mean_f1']} sel {r['new_films_proxy']['mean_selection']}")
        (VIS / "visual_distill_v2.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
    except Exception as e:
        import traceback; log(f"V2 {kind} ERR {e!r} {traceback.format_exc()[-400:]}"); res["models"][kind + "_v2"] = {"error": repr(e)}
log("DISTILL V2 DONE")
print("FINAL_V2=" + json.dumps({p.name: p.stat().st_size for p in sorted(VIS.glob("s8_vis_*_v2.pt"))}))
