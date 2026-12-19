"""Stage-8 Phase 6 (representation-level fusion study; controlled simulation built from REAL model outputs, T4/CPU):
Visual stream: Stage8 visual model per-frame probs on OLD train -> train fusion; NEW clips -> test (real NEW film clips).
Subtitle/OCR stream: real bottom/top region-change evidence from same clips mapped via logistic (fit on OLD train).
Audio stream: Stage8 audio student ESC-50 50-class frame-prob traces from real ESC test mixtures (audio_eval_data.npz), aligned to
  visual event onset for informative cases; paired randomly otherwise.
Scenarios (test): clean, missing_audio, noisy_audio (unrelated high-conf audio), contradictory_audio (inverted audio on 30% cases),
  noisy_subtitle (30% corrupted region evidence). Compares visual-only, subtitle-only, audio-only, visual+subtitle, naive concat all 3,
  confidence-thresholded audio, confidence-gated fusion, small cross-attention fusion, temporal-consistency gated fusion.
NOTE: this is a constructed simulation using real per-modality model outputs (not human multimodal GT, not VLM QA).
Outputs -> /content/s8_outputs/fusion/fusion_sim_s8.json (+fusion_results.csv)
"""
import csv, json, math, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
OUT = Path("/content/s8_outputs/fusion"); OUT.mkdir(parents=True, exist_ok=True)
VIS = Path("/content/s8_outputs/visual"); AUD = Path("/content/s8_outputs/audio")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
SEED = 808; np.random.seed(SEED); torch.manual_seed(SEED); device = "cuda" if torch.cuda.is_available() else "cpu"
def _rr(rng, n): return int(rng.randint(n))
def _rf(rng): return float(rng.random_sample())
IMPORTANT = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]
vis_results = json.loads((VIS / "visual_results.json").read_text(encoding="utf-8"))
# choose visual model: hgb8 unless unavailable
vm = "hgb8" if "hgb8" in vis_results["models"] else list(vis_results["models"].keys())[0]
vthr = float(vis_results["models"][vm]["threshold_selected_on_ed"]["thr"])
clips = json.loads((VIS / "visual_clips.json").read_text(encoding="utf-8"))["clips"]
adata = np.load(AUD / "audio_eval_data.npz", allow_pickle=True)
audio_fp = adata["esc_frame_probs"].astype(np.float32)  # [M,125,50]
# audio traces reduced to 24 frames: sliding max over ~5 audio frames per visual frame
def aud_trace(fp):
    T = 125; t1 = fp.max(1)  # [125]
    out = []
    for i in range(24):
        a = int(i * T / 24); b = max(a + 1, int((i + 1) * T / 24)); out.append(float(t1[a:b].max()) if b <= T else float(t1[a:].max()))
    return np.array(out, np.float32)
AUD_TR = np.stack([aud_trace(audio_fp[i]) for i in range(len(audio_fp))], 0)  # [M,24]
ONSET = 10
def build_set(split):
    items = []
    for key, c in clips.items():
        if c.get("split") != split or vm not in c: continue
        ev = c["event"]; y = 1 if ev in IMPORTANT else 0
        p = np.asarray(c[vm], np.float32); reg = np.asarray(c.get("regions", [[0, 0, 0, 0]] * len(p)), np.float32)
        sub_sig = reg[:, 2] * 1.5 + reg[:, 3] * 0.8 + reg[:, 0] * 0.5 + reg[:, 1] * 0.5  # bottom + hf_top + corners
        items.append({"p": p, "sub_sig": sub_sig, "y": y, "event": ev, "film": c["film"], "onset": c.get("onset", ONSET)})
    return items
train_items = build_set("train") + build_set("calib"); test_items = build_set("new")
log(f"fusion sim items train {len(train_items)} test {len(test_items)} vis_model {vm}")
# logistic map for subtitle signal fit on train
xs = np.concatenate([it["sub_sig"] for it in train_items]); ys = []
for it in train_items: ys.append(np.zeros(24) if it["y"] == 0 else (np.arange(24) >= it["onset"]) & (np.arange(24) <= it["onset"] + 2))
ys = np.concatenate(ys).astype(np.float32)
X1 = np.stack([np.ones_like(xs), xs], 1); w = np.linalg.lstsq(X1, ys, rcond=None)[0]; sub_w, sub_b = float(w[1]), float(w[0])
def sub_prob(sig): return 1.0 / (1.0 + np.exp(-(sub_w * sig + sub_b)))
# calibrate global thresholds per modality on training (clip-level trigger metric)
def clip_metrics(probs, thr, y, onset=ONSET):
    pred = (probs[:, onset:onset + 3].max(1) >= thr).astype(int); tp = int(((pred == 1) & (y == 1)).sum()); fp = int(((pred == 1) & (y == 0)).sum()); fn = int(((pred == 0) & (y == 1)).sum())
    prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
    return {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "tp": tp, "fp": fp, "fn": fn}
def best_thr(probs, y):
    b = (0.5, -1)
    for th in np.linspace(0.05, 0.95, 37):
        m = clip_metrics(probs, th, y)["f1"]
        if m > b[1]: b = (float(th), m)
    return b[0]

def make_episodes(items, scenario, rng, n_audio=len(AUD_TR)):
    """returns dict modality arrays [N,24] (vis, sub, aud, aud_conf) and y [N]"""
    V = []; S = []; A = []; C = []; Y = []; ONS = []
    for it in items:
        p = it["p"].copy(); sp = sub_prob(it["sub_sig"]); y = it["y"]; onset = it["onset"]
        # audio pairing: pick real ESC trace; align peak to onset if y=1 & 'informative' coin flip (so audio is only partially informative even in clean)
        ai = _rr(rng, n_audio); at = AUD_TR[ai].copy()
        peak = int(np.argmax(at));
        if y == 1 and _rf(rng) < 0.65:
            shift = onset - peak; at = np.roll(at, shift)
        # ensure normalized confidence-like amplitude
        aud_conf = float(at.max())
        if scenario == "missing_audio": at = np.zeros(24); aud_conf = 0.0
        elif scenario == "noisy_audio":
            ai = _rr(rng, n_audio); at = AUD_TR[ai].copy(); at = np.roll(at, _rr(rng, 24)); aud_conf = float(at.max())
            if _rf(rng) < 0.5: at = np.zeros(24)
        elif scenario == "contradictory_audio":
            # 30% episodes get inverted/flipped audio evidence relative to label
            if _rf(rng) < 0.30:
                ai = _rr(rng, n_audio); at = AUD_TR[ai].copy(); peak2 = int(np.argmax(at))
                if y == 1: at = np.roll(at, (_rr(rng, 24) - peak2) % 24)  # misaligned -> low at onset
                else: at = np.roll(at, (onset - peak2) % 24)  # false alarm aligned at onset
                aud_conf = float(at.max())
        if scenario == "noisy_subtitle" and _rf(rng) < 0.30:
            sp = np.roll(sp, _rr(rng, 24))
        V.append(p); S.append(sp); A.append(at); C.append(aud_conf); Y.append(y); ONS.append(onset)
    return {"vis": np.stack(V), "sub": np.stack(S), "aud": np.stack(A), "conf": np.array(C, np.float32), "y": np.array(Y, np.float32), "onset": np.array(ONS)}

rng_sc = np.random.RandomState(SEED)
def scenario_sets(sc):
    rng_tr = np.random.RandomState(SEED + 11); rng_te = np.random.RandomState(SEED + 22)
    tr = make_episodes(train_items, sc, rng_tr); te = make_episodes(test_items, sc, rng_te); return tr, te
# scenario "clean" training data (models trained on clean, tested across scenarios)
tr_clean, _ = scenario_sets("clean")
def tensorize(d):
    return torch.tensor(d["vis"], device=device), torch.tensor(d["sub"], device=device), torch.tensor(d["aud"], device=device), torch.tensor(d["conf"], device=device)
# feature builders per frame: [B,24,F]
def feat_vis(d): return d["vis"][..., None]
def feat_sub(d): return d["sub"][..., None]
def feat_aud(d): return np.stack([d["aud"], d["conf"][:, None] * np.ones_like(d["aud"])], -1)
def feat_all(include_audio=True, include_sub=True):
    def f(d):
        fs = [d["vis"][..., None]]
        if include_sub: fs.append(d["sub"][..., None])
        if include_audio: fs += [d["aud"][..., None], (d["conf"][:, None] * np.ones_like(d["aud"]))[..., None]]
        return np.concatenate(fs, -1)
    return f
class MLPFuse(nn.Module):
    def __init__(self, fin, hid=48, seq=False, gate=False):
        super().__init__(); self.seq = seq; self.gate = gate
        if gate:
            # modality channels: vis(1), sub(1), aud(2); gate each channel by sigmoid(linear on channel mean/max/conf)
            self.enc = nn.ModuleList([nn.Sequential(nn.Linear(c, 24), nn.ReLU()) for c in [1, 1, 2]])
            self.gates = nn.ModuleList([nn.Linear(c * 2, 1) for c in [1, 1, 2]])  # channel mean + max -> gate
            self.gnet = nn.Sequential(nn.Linear(72, hid), nn.ReLU(), nn.Linear(hid, hid), nn.ReLU(), nn.Linear(hid, 1))
        self.net = nn.Sequential(nn.Linear(fin, hid), nn.ReLU(), nn.Linear(hid, hid), nn.ReLU(), nn.Linear(hid, 1)) if not seq else nn.GRU(fin, hid, batch_first=True)
        if seq: self.head = nn.Linear(hid, 1)
        self.fin = fin
    def forward(self, x):
        # x [B,T,F]
        if self.seq:
            h, _ = self.net(x); return self.head(h).squeeze(-1)  # [B,T]
        if self.gate:
            chans = [x[..., 0:1], x[..., 1:2], x[..., 2:4]]; outs = []
            for ch, enc, g in zip(chans, self.enc, self.gates):
                pooled = ch.mean(1); mx = ch.max(1).values; gv = torch.sigmoid(g(torch.cat([pooled, mx], 1))); outs.append(enc(pooled) * gv)
            z = torch.cat(outs, 1); return self.gnet(z).squeeze(-1)[:, None].expand(-1, 24)
        return self.net(x).squeeze(-1)  # [B,T]
class CrossAttnFuse(nn.Module):
    def __init__(self):
        super().__init__(); self.proj = nn.ModuleList([nn.Linear(c, 32) for c in [1, 1, 2]]); self.conf_gate = nn.Linear(2, 32); self.attn = nn.MultiheadAttention(32, 4, batch_first=True); self.head = nn.Sequential(nn.Linear(32, 24), nn.ReLU(), nn.Linear(24, 1))
    def forward(self, x):
        v = self.proj[0](x[..., 0:1]); s = self.proj[1](x[..., 1:2]); a = self.proj[2](x[..., 2:4]); B, T, _ = v.shape
        tokens = torch.stack([v, s, a], 2).reshape(B * T, 3, 32)  # per-frame cross-modality attention over 3 modality tokens
        out, _ = self.attn(tokens, tokens, tokens); out = out.mean(1).reshape(B, T, 32); return self.head(out).squeeze(-1)
def train_model(model, feat_fn, d, steps=220, lr=3e-3, bs=64, bce_soft_targets=False):
    x = torch.tensor(feat_fn(d), dtype=torch.float32, device=device)
    y_t = torch.tensor(d["y"], dtype=torch.float32, device=device); onset = torch.tensor(d["onset"], device=device)
    # frame-level labels: positive frames onset..onset+2 for positives, 0 elsewhere
    t_idx = torch.arange(24, device=device)[None, :]; yf = ((t_idx >= onset[:, None]) & (t_idx <= onset[:, None] + 2)).float() * y_t[:, None]
    opt = torch.optim.AdamW(model.parameters(), lr=lr, weight_decay=1e-4); rng = np.random.RandomState(SEED)
    model.train()
    for st in range(steps):
        idx = torch.tensor(rng.randint(0, len(x), bs), device=device); out = model(x[idx])
        if out.dim() == 1: out = out[:, None]
        loss = F.binary_cross_entropy_with_logits(out, yf[idx], pos_weight=torch.tensor(3.0, device=device)); opt.zero_grad(); loss.backward(); opt.step()
    model.eval(); return model
@torch.no_grad()
def predict(model, feat_fn, d):
    x = torch.tensor(feat_fn(d), dtype=torch.float32, device=device); out = model(x)
    if out.dim() == 1: out = out[:, None]
    pr = torch.sigmoid(out).cpu().numpy()
    if pr.shape[1] == 1: return np.repeat(pr, 24, 1)
    return pr
def eval_probs(pr, d, thr):
    return clip_metrics(pr, thr, d["y"], onset=10)

# train fusion variants on clean train
schemes = {}
trainers = {
    "visual_only": (feat_vis, lambda: MLPFuse(1, 32)),
    "subtitle_only": (feat_sub, lambda: MLPFuse(1, 32)),
    "audio_only": (feat_aud, lambda: MLPFuse(2, 32)),
    "visual+subtitle": (feat_all(False, True), lambda: MLPFuse(2, 48)),
    "visual+subtitle+audio_naive": (feat_all(True, True), lambda: MLPFuse(4, 48)),
    "confidence_gated_fusion": (feat_all(True, True), lambda: MLPFuse(4, 48, gate=True)),
    "cross_attention_fusion": (feat_all(True, True), lambda: CrossAttnFuse()),
}
# threshold calibration for each scheme on its own training probs? use val-like held-out 20% of train_items? simpler: calibrate threshold on train clean probs maximizing F1 (may overfit slightly; report)
for name, (ffn, ctor) in trainers.items():
    m = train_model(ctor().to(device), ffn, tr_clean)
    pr_tr = predict(m, ffn, tr_clean); thr = best_thr(pr_tr, tr_clean["y"])
    schemes[name] = {"model": m, "feat": ffn, "thr": thr}
    log(f"trained {name} thr {thr:.2f}")
# confidence-thresholded audio: visual+subtitle model; add audio features only when conf >= tau; tune tau on clean train by trying gating thresholds and evaluating visual+sub model (audio included only if high conf AND its own label output mostly harmless?)
# implement post-hoc score-level gated combination: use visual+subtitle model probs + audio-only model probs weighted by gate(conf) where gate=sigmoid((conf - tau)*20)
res = {"schema": "engawa-stage8-fusion-sim-v1", "note": "Constructed simulation using real Stage8 visual model probs & region evidence on NEW clips + real Stage8 audio student frame traces on ESC test mixtures; audio alignment/labels controlled. Not human multimodal GT, not VLM QA.", "visual_model": vm, "n_train_episodes": len(train_items), "n_test_episodes": len(test_items), "models": {}, "scenarios": {}}
# tune tau for confidence-thresholded audio on clean train: gate = 1 if aud_conf >= tau else 0 applied to audio-only probs blended with vis+sub probs
vs = schemes["visual+subtitle"]; ao = schemes["audio_only"]
p_vs_tr = predict(vs["model"], vs["feat"], tr_clean); p_ao_tr = predict(ao["model"], ao["feat"], tr_clean)
best_tau, best_f1 = 0.5, -1
for tau in [0.2, 0.3, 0.4, 0.5, 0.6, 0.7, 0.8]:
    gate = (tr_clean["conf"] >= tau).astype(np.float32)[:, None]; pr = np.where(gate > 0, 0.5 * p_vs_tr + 0.5 * p_ao_tr, p_vs_tr); f1 = clip_metrics(pr, best_thr(pr, tr_clean["y"]), tr_clean["y"])["f1"]
    if f1 > best_f1: best_f1, best_tau = f1, tau
res["confidence_threshold_audio_tau"] = best_tau
for sc in ["clean", "missing_audio", "noisy_audio", "contradictory_audio", "noisy_subtitle", "missing_audio_noisy_subtitle"]:
    if sc == "missing_audio_noisy_subtitle":
        tr_d, te_d = scenario_sets("noisy_subtitle")  # audio present; derive missing by zeroing
        te_d = {**te_d, "aud": np.zeros_like(te_d["aud"]), "conf": np.zeros_like(te_d["conf"])}
    else:
        tr_d, te_d = scenario_sets(sc)
    sc_res = {}
    for name, sch in schemes.items():
        pr_te = predict(sch["model"], sch["feat"], te_d); sc_res[name] = eval_probs(pr_te, te_d, sch["thr"])
    # post-hoc thresholded audio = vis+sub score with audio-only score included only when audio confidence >= tau (score-level gated)
    p_vs = predict(vs["model"], vs["feat"], te_d); p_ao = predict(ao["model"], ao["feat"], te_d); gate = (te_d["conf"] >= best_tau).astype(np.float32)[:, None]
    pr_thr = np.where(gate > 0, 0.5 * p_vs + 0.5 * p_ao, p_vs); sc_res["confidence_threshold_audio"] = eval_probs(pr_thr, te_d, best_thr(pr_thr, te_d["y"]) if False else vs["thr"])
    # temporal consistency: median/mean smoothing of gated fusion probs over 3 frames (causal rolling mean)
    gname = "confidence_gated_fusion"; pr_g = predict(schemes[gname]["model"], schemes[gname]["feat"], te_d)
    pr_sm = np.stack([np.convolve(np.pad(pr_g[i], (1, 0), mode="edge"), np.ones(2) / 2, mode="valid")[:24] for i in range(len(pr_g))], 0)
    sc_res["gated+temporal_smoothing"] = eval_probs(pr_sm, te_d, schemes[gname]["thr"])
    res["scenarios"][sc] = sc_res
    log(f"SCENARIO {sc}: " + " | ".join(f"{k} f1={v['f1']} p={v['precision']} r={v['recall']}" for k, v in sc_res.items()))
# summary: degradation of naive vs vis+sub under harmful scenarios, gated advantage
def get(sc, name): return res["scenarios"][sc][name]["f1"]
res["summary"] = {}
for sc in res["scenarios"]:
    res["summary"][sc] = {"naive_minus_vis_sub": round(get(sc, "visual+subtitle+audio_naive") - get(sc, "visual+subtitle"), 4), "gated_minus_vis_sub": round(get(sc, "confidence_gated_fusion") - get(sc, "visual+subtitle"), 4), "threshold_audio_minus_vis_sub": round(get(sc, "confidence_threshold_audio") - get(sc, "visual+subtitle"), 4), "cross_attn_minus_vis_sub": round(get(sc, "cross_attention_fusion") - get(sc, "visual+subtitle"), 4)}
(OUT / "fusion_sim_s8.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
with open(OUT / "fusion_results.csv", "w", newline="", encoding="utf-8") as f:
    w = csv.writer(f); w.writerow(["scenario", "method", "precision", "recall", "f1", "tp", "fp", "fn"])
    for sc, d in res["scenarios"].items():
        for name, m in d.items(): w.writerow([sc, name, m["precision"], m["recall"], m["f1"], m["tp"], m["fp"], m["fn"]])
log("FUSION SIM DONE")
