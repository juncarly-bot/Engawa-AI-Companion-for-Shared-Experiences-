"""Stage-6 export of game HUD CNN (trained self-authored synthetic games) to ONNX / dynamic INT8.
Runs on Colab CPU/GPU; measures ONNX Runtime CPU latency (not Android device)."""
import json, subprocess, sys, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
EVENTS = ["none", "damage", "heal", "item_get", "victory", "defeat", "combat_start", "combat_end"]
class GameCNN(nn.Module):
    def __init__(self):
        super().__init__()
        def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True), nn.MaxPool2d(2))
        self.features = nn.Sequential(cbr(3, 16), cbr(16, 32), cbr(32, 64), cbr(64, 96), nn.AdaptiveAvgPool2d(1), nn.Flatten())
        self.reg = nn.Linear(96, 6); self.danger = nn.Linear(96, 1); self.event = nn.Linear(96, len(EVENTS))
    def forward(self, x):
        f = self.features(x); return self.reg(f), self.danger(f), self.event(f)
class Wrap(nn.Module):
    def __init__(self, m): super().__init__(); self.m = m
    def forward(self, x):
        r, d, e = self.m(x); return torch.sigmoid(r), torch.sigmoid(d), e

subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime", "onnxscript"], check=True, timeout=300)
import onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, QuantType
m = GameCNN(); m.load_state_dict(torch.load("/content/game_hud_cnn.pt", map_location="cpu")); m.eval()
wrap = Wrap(m).eval().cpu(); dummy = torch.randn(1, 3, 96, 96)
p32 = OUT / "game_hud_cnn.onnx"
try:
    torch.onnx.export(wrap, dummy, str(p32), input_names=["image"], output_names=["reg", "danger", "event"], opset_version=17, dynamo=False)
except TypeError:
    torch.onnx.export(wrap, dummy, str(p32), input_names=["image"], output_names=["reg", "danger", "event"], opset_version=17)
p8 = OUT / "game_hud_cnn_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
for _ in range(5): sess.run(None, {"image": xin})
t0 = time.perf_counter()
for _ in range(50): sess.run(None, {"image": xin})
fp32_ms = 1000 * (time.perf_counter() - t0) / 50
sess8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"]); t0 = time.perf_counter()
for _ in range(50): sess8.run(None, {"image": xin})
i8_ms = 1000 * (time.perf_counter() - t0) / 50
# parity check fp32 ONNX vs torch
with torch.no_grad(): tr = [t.numpy() for t in wrap(dummy)]
on = sess.run(None, {"image": xin})
max_diff = max(float(np.abs(a - b).max()) for a, b in zip(tr, on))
res = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_single": round(fp32_ms, 3), "onnx_int8_cpu_ms_single": round(i8_ms, 3),
       "param_count": int(sum(p.numel() for p in m.parameters())), "onnx_fp32_vs_torch_max_abs_diff": round(max_diff, 6), "state_fp32_bytes": int(sum(p.numel() * 4 for p in m.parameters())),
       "state_fp16_bytes_estimate": int(sum(p.numel() * 2 for p in m.parameters()))}
(OUT / "game_export.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print("GAME_EXPORT " + json.dumps(res))
print("FINAL_GAME_EXPORT=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("game_hud_cnn*"))}))
