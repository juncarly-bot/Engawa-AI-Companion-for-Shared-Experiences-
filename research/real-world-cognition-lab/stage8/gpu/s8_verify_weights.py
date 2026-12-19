"""Reload saved Stage8 weights and compare predictions with the fixture outputs recorded at save time (hash + parity)."""
import hashlib, json, pickle, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
OUT = Path("/content/s8_outputs/verify"); OUT.mkdir(parents=True, exist_ok=True)
VIS = Path("/content/s8_outputs/visual"); AUD = Path("/content/s8_outputs/audio"); REID = Path("/content/s8_outputs/reid")
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
D8 = 200
class MLPSeq(nn.Module):
    def __init__(self, din=D8, win=8, hid=96):
        super().__init__(); self.win = win; self.net = nn.Sequential(nn.Linear(din * win, hid), nn.ReLU(inplace=True), nn.Linear(hid, hid // 2), nn.ReLU(inplace=True), nn.Linear(hid // 2, 1))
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
        super().__init__(); self.inp = nn.Linear(din, d); self.pos = nn.Parameter(torch.zeros(1, 64, d)); self.layers = nn.TransformerEncoderLayer(d, nh, ff, dropout=0.1, batch_first=True, norm_first=True); self.enc = nn.TransformerEncoder(self.layers, num_layers=layers); self.head = nn.Linear(d, 1)
    def forward(self, x):
        T = x.shape[1]; h = self.inp(x) + self.pos[:, :T]; mask = torch.triu(torch.ones(T, T, device=x.device, dtype=torch.bool), diagonal=1); return self.head(self.enc(h, mask=mask)).squeeze(-1)
class FrameCNN(nn.Module):
    def __init__(self):
        super().__init__()
        def cbr(i, o, s=1): return nn.Sequential(nn.Conv2d(i, o, 3, s, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(cbr(4, 16, 2), cbr(16, 32, 2), cbr(32, 64, 2), cbr(64, 64, 1)); self.head = nn.Sequential(nn.Flatten(), nn.Linear(64 * 2 * 3, 48), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(48, 1))
    def forward(self, x):
        x = self.f(x); x = F.adaptive_avg_pool2d(x, (2, 3)); return self.head(x).squeeze(-1)
class ConformerLite(nn.Module):
    def __init__(self, n_classes=250, d=128, n_heads=4, layers=2, ffn=256, drop=0.1, n_frames=125):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2); self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, n_frames, d))
        self.blocks = nn.ModuleList([nn.ModuleDict({"n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop), "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop), "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
        self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
    def forward(self, x):
        x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1)); x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2)); x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))
res = {"schema": "engawa-stage8-weight-verification-v1", "checks": {}, "weights": {}}
def rec_weight(p):
    p = Path(p); res["weights"][p.name] = {"bytes": p.stat().st_size, "sha256": sha256_file(p)}
# visual fixture
try:
    fx = json.loads((VIS / "visual_fixture.json").read_text(encoding="utf-8")); keys = [tuple(k) for k in fx["keys"]]; X = np.asarray(fx["inputs_X8"], dtype=np.float32); exp = fx["expected"]
    for kind, ctor in [("mlp", MLPSeq), ("tcn", TCN), ("gru", GRUModel), ("transformer", SmallTransformer)]:
        p = VIS / f"s8_vis_{kind}.pt"
        if not p.exists(): continue
        ck = torch.load(p, map_location="cpu", weights_only=False); m = ctor(); m.load_state_dict(ck["state_dict"]); m.eval()
        with torch.no_grad(): pr = torch.sigmoid(m(torch.from_numpy(X))).numpy()
        e = np.asarray(exp.get(kind, []), dtype=np.float32)
        md = float(np.max(np.abs(pr - e))) if e.size else None
        res["checks"][f"vis_{kind}"] = {"reloaded": True, "fixture_keys": len(keys), "max_abs_diff": md, "pass": (md is not None and md < 1e-3)}; rec_weight(p)
    # CNN check first clip 4 frames vs fixture expected[cnn][0][:4]
    p = VIS / "s8_vis_cnn.pt"
    if p.exists() and "cnn_inputs_0_4" in fx and "cnn" in exp:
        ck = torch.load(p, map_location="cpu", weights_only=False); m = FrameCNN(); m.load_state_dict(ck["state_dict"]); m.eval()
        xin = torch.tensor(np.asarray(fx["cnn_inputs_0_4"], dtype=np.float32) / 255.0)
        with torch.no_grad(): pr = torch.sigmoid(m(xin)).numpy()
        e = np.asarray(exp["cnn"][0][:4], dtype=np.float32); md = float(np.max(np.abs(pr - e)))
        res["checks"]["vis_cnn"] = {"reloaded": True, "fixture_frames": 4, "max_abs_diff": md, "pass": md < 1e-3}; rec_weight(p)
    # HGB pickle vs fixture expected hgb8
    p = VIS / "s8_vis_hgb.pkl"
    if p.exists() and "hgb8" in exp:
        hgb = pickle.load(open(p, "rb")); rows = X.reshape(-1, D8); pr = hgb.predict_proba(rows)[:, 1].reshape(len(keys), 24); e = np.asarray(exp["hgb8"], dtype=np.float32); md = float(np.max(np.abs(pr - e)))
        res["checks"]["vis_hgb8"] = {"reloaded": True, "max_abs_diff": md, "pass": md < 1e-4}; rec_weight(p)
except Exception as e:
    res["checks"]["visual_error"] = repr(e)
# audio fixture
try:
    fz = np.load(AUD / "audio_fixture.npz", allow_pickle=True); ck = torch.load(AUD / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False)
    m = ConformerLite(ck["n_classes"]); m.load_state_dict(ck["state_dict"]); m.eval()
    with torch.no_grad(): pr = torch.sigmoid(m(torch.from_numpy(fz["mel"].astype(np.float32))))[..., :50].numpy()
    md_esc = float(np.max(np.abs(pr - fz["esc_expected"].astype(np.float32))))
    with torch.no_grad(): prf = torch.sigmoid(m(torch.from_numpy(fz["mel"].astype(np.float32))))[..., 50:].numpy()
    md_fsd = float(np.max(np.abs(prf - fz["fsd_expected"].astype(np.float32))))
    res["checks"]["audio_student_mtl"] = {"reloaded": True, "max_abs_diff_esc": md_esc, "max_abs_diff_fsd": md_fsd, "pass": max(md_esc, md_fsd) < 1e-3}; rec_weight(AUD / "s8_audio_student_mtl.pt")
    for p in sorted(AUD.glob("s8_audio_*head*.pt")): rec_weight(p)
except Exception as e: res["checks"]["audio_error"] = repr(e)
# ReID weights
for p in [REID / "s8_reid_mobilenet.pt", Path("/content/s8_prev/s7_yolo11s_mot17_best.pt")]:
    if p.exists(): rec_weight(p)
res["n_passed"] = sum(1 for v in res["checks"].values() if isinstance(v, dict) and v.get("pass")); res["n_failed"] = sum(1 for v in res["checks"].values() if isinstance(v, dict) and v.get("pass") is False)
(OUT / "weights_verification_s8.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print(json.dumps(res, ensure_ascii=False)[:1500])
