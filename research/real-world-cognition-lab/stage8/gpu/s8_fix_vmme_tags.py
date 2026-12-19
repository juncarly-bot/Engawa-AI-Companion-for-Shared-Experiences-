"""Fix VMME audio event tags in media_meta.json: audio student outputs were frame-level [T,200] and must be clip-level max over frames."""
import json, time
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F, torchaudio, soundfile as sf
OUT = Path("/content/s8_outputs/longvideo_prep/media_meta.json"); AUD = Path("/content/s8_outputs/audio"); WORK = Path("/content/s8_work")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
device = "cuda" if torch.cuda.is_available() else "cpu"; SR = 16000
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
ck = torch.load(AUD / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False); am = ConformerLite(ck["n_classes"]); am.load_state_dict(ck["state_dict"]); am = am.to(device).eval()
fsd_names = ck["fsd_classes"]; mel_tf = torchaudio.transforms.MelSpectrogram(sample_rate=SR, n_fft=512, hop_length=160, n_mels=64, f_min=40, f_max=8000).to(device)
@torch.no_grad()
def tag(wavs, bs=32):
    outs = []
    for i in range(0, len(wavs), bs):
        x = torch.tensor(np.stack(wavs[i:i + bs]), dtype=torch.float32).to(device); m = mel_tf(x); m = torch.log(m + 1e-5); m = (m - m.mean(dim=(1, 2), keepdim=True)) / (m.std(dim=(1, 2), keepdim=True) + 1e-5)
        probs = torch.sigmoid(am(m.unsqueeze(1))[..., 50:]).max(dim=1).values.cpu().numpy()  # [B,200] clip-level max
        outs.append(probs)
    return np.concatenate(outs, 0)
def fmt_ts(t): return f"{int(t // 60):02d}:{int(t % 60):02d}"
d = json.loads(OUT.read_text(encoding="utf-8")); vm = d["vmme"]; gating_thr = 0.5
for vi, (vid, m) in enumerate(vm.items()):
    wav_p = WORK / "vmme" / f"{vid}.wav"
    if not wav_p.exists(): log("missing wav " + vid); continue
    wav, sr = sf.read(str(wav_p), dtype="float32"); wav = wav.reshape(-1); win = 5 * SR; wins = []; wt = []
    for a in range(0, max(1, len(wav) - win + 1), win):
        seg = wav[a:a + win]
        if len(seg) < win: seg = np.pad(seg, (0, win - len(seg)))
        wins.append(seg.astype(np.float32)); wt.append(a / SR)
    probs = tag(wins) if wins else np.zeros((0, len(fsd_names)), np.float32)
    blocks = {}
    for t, pv in zip(wt, probs):
        b = int(t // 30) * 30; top = np.argsort(-pv)[:5]; blocks.setdefault(b, []).append([(fsd_names[int(j)], round(float(pv[int(j)]), 3)) for j in top])
    raw_lines = []; gated_lines = []
    for b in sorted(blocks):
        agg = {}
        for top in blocks[b]:
            for name, pr in top:
                if name not in agg: agg[name] = {"max": 0.0, "sum": 0.0, "n": 0}
                agg[name]["max"] = max(agg[name]["max"], pr); agg[name]["sum"] += pr; agg[name]["n"] += 1
        items = sorted(agg.items(), key=lambda kv: -kv[1]["max"])[:3]; raw_lines.append(f"[{fmt_ts(b)}] " + ", ".join(f"{k}({v['max']:.2f})" for k, v in items))
        gi = sorted([(k, v) for k, v in agg.items() if v["max"] >= gating_thr], key=lambda kv: -kv[1]["max"])[:3]
        if gi: gated_lines.append(f"[{fmt_ts(b)}] " + ", ".join(f"{k}({v['max']:.2f})" for k, v in gi))
    m["audio_event_text_raw"] = "\n".join(raw_lines); m["audio_event_text_gated"] = "\n".join(gated_lines) or "(no high-confidence audio events)"; m["gating_threshold"] = gating_thr; m.pop("audio_tag_error", None)
    m["audio_tag_windows"] = [{"t": round(float(t), 1), "tags": [(fsd_names[int(j)], round(float(pv[int(j)]), 3)) for j in np.argsort(-pv)[:5]]} for t, pv in zip(wt, probs)]
    log(f"TAGS {vi+1}/{len(vm)} {vid} wins {len(wins)} raw_chars {len(m['audio_event_text_raw'])} gated_chars {len(m['audio_event_text_gated'])}")
OUT.write_text(json.dumps(d, ensure_ascii=False, indent=2), encoding="utf-8"); log("VMME TAGS FIXED")
# compact copy of tags for local report
Path("/content/s8_outputs/longvideo_prep/vmme_audio_tags_fixed.json").write_text(json.dumps({k: {"raw": v.get("audio_event_text_raw"), "gated": v.get("audio_event_text_gated")} for k, v in vm.items()}, ensure_ascii=False, indent=2), encoding="utf-8")
