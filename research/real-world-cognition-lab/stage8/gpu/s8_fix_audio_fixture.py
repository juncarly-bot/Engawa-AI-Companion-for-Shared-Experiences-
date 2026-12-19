"""Fix audio_fixture.npz: fsd_expected was originally computed from different clips (fsd_test_wavs) than the stored
mel (ESC clean test clips), so weight reload verification failed on FSD head (max diff 0.868). Recompute both ESC and FSD
expected from the SAME stored mels (cast float16->float32 as verify does) and update the fixture. Also updates the android copy."""
import numpy as np, torch
from pathlib import Path
AUD = Path("/content/s8_outputs/audio"); assert (AUD / "audio_fixture.npz").exists()
class ConformerLite(torch.nn.Module):
    def __init__(self, n_classes=250, d=128, n_heads=4, layers=2, ffn=256, drop=0.1, n_frames=125):
        super().__init__()
        def cbr(i, o): return torch.nn.Sequential(torch.nn.Conv2d(i, o, 3, padding=1), torch.nn.BatchNorm2d(o), torch.nn.ReLU(inplace=True))
        self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = torch.nn.Dropout(0.2); self.proj = torch.nn.Linear(128, d); self.pos = torch.nn.Parameter(torch.zeros(1, n_frames, d))
        self.blocks = torch.nn.ModuleList([torch.nn.ModuleDict({"n1": torch.nn.LayerNorm(d), "attn": torch.nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": torch.nn.Dropout(drop), "n2": torch.nn.LayerNorm(d), "pw1": torch.nn.Conv1d(d, 2 * d, 1), "dw": torch.nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": torch.nn.BatchNorm1d(d), "pw2": torch.nn.Conv1d(d, d, 1), "d2": torch.nn.Dropout(drop), "n3": torch.nn.LayerNorm(d), "ff": torch.nn.Sequential(torch.nn.Linear(d, ffn), torch.nn.SiLU(), torch.nn.Dropout(drop), torch.nn.Linear(ffn, d)), "d3": torch.nn.Dropout(drop)}) for _ in range(layers)])
        self.norm = torch.nn.LayerNorm(d); self.head = torch.nn.Linear(d, n_classes)
    def forward(self, x):
        x = torch.nn.functional.max_pool2d(self.c1(x), (2, 2)); x = torch.nn.functional.max_pool2d(self.c2(x), (2, 2)); x = torch.nn.functional.max_pool2d(self.c3(x), (2, 1)); x = torch.nn.functional.max_pool2d(self.c4(x), (2, 1))
        x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
        for blk in self.blocks:
            h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = torch.nn.functional.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = torch.nn.functional.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2)); x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))
ck = torch.load(AUD / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False); m = ConformerLite(ck["n_classes"]); m.load_state_dict(ck["state_dict"]); m.eval()
z = np.load(AUD / "audio_fixture.npz", allow_pickle=True); mel = z["mel"].astype(np.float32)
with torch.no_grad(): p = torch.sigmoid(m(torch.from_numpy(mel))).numpy()
out = {k: z[k] for k in z.files}
out["esc_expected"] = p[:, :, :50].astype(np.float32); out["fsd_expected"] = p[:, :, 50:].astype(np.float32)
np.savez_compressed(AUD / "audio_fixture.npz", **out)
for extra in [Path("/content/s8_outputs/android/models/audio_fixture.npz")]:
    if extra.exists(): np.savez_compressed(extra, **out)
print("FIXED_AUDIO_FIXTURE", {k: (out[k].shape, str(out[k].dtype)) for k in out})
print("MAX_ESC_DIFF", float(np.max(np.abs(p[:, :, :50] - z["esc_expected"]))), "MAX_FSD_DIFF", float(np.max(np.abs(p[:, :, 50:] - z["fsd_expected"]))))
