"""Stage-6 export of MobileNetV3-small ReID backbone + trained heads to ONNX/INT8 (CPU/GPU Colab)."""
import json, subprocess, sys, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
from torchvision import models

OUT = Path("/content/s6_outputs"); OUT.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime", "onnxscript"], check=True, timeout=300)
import onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, QuantType

class Head(nn.Module):
    def __init__(self, in_dim=576, n_ids=132, hid=256, out=128):
        super().__init__(); self.net = nn.Sequential(nn.Linear(in_dim, hid), nn.BatchNorm1d(hid), nn.ReLU(), nn.Linear(hid, out)); self.cls = nn.Linear(out, n_ids)
    def forward(self, x):
        return F.normalize(self.net(x), dim=-1)
class Wrap(nn.Module):
    def __init__(self, head):
        super().__init__(); self.backbone = models.mobilenet_v3_small(weights=None); self.backbone.classifier = nn.Identity(); self.head = head
    def forward(self, x): return self.head(self.backbone(x))

res = {"note": "MobileNetV3-small(ImageNet pretrained, 3.85MB state) + trained ReID head (799KB); MOT17 non-commercial research weights; ONNX/INT8 storage measured on Colab VM CPU, not Android device"}
for name in ["triplet", "supcon", "ce"]:
    sd = torch.load(f"/content/s6_reid_head_{name}.pt", map_location="cpu")
    h = Head(); h.load_state_dict(sd); h.eval()
    # use random backbone init for shape-compatible export? Need actual ImageNet backbone state: download via torchvision (small, cached maybe)
    try:
        w = Wrap(h).eval()
    except Exception as e:
        log("wrap error " + repr(e)); continue
    # download ImageNet weights into backbone
    try:
        bb = models.mobilenet_v3_small(weights=models.MobileNet_V3_Small_Weights.IMAGENET1K_V1); bb.classifier = nn.Identity(); w.backbone.load_state_dict(bb.state_dict()); w.eval()
    except Exception as e:
        log("backbone weights download unavailable, export uses initialized weights (sizes/latency valid, feature values not): " + repr(e))
    dummy = torch.randn(1, 3, 128, 64)
    p32 = OUT / f"reid_mobilenetv3_{name}.onnx"
    try:
        torch.onnx.export(w, dummy, str(p32), input_names=["image"], output_names=["embedding"], opset_version=17, dynamo=False)
    except TypeError:
        torch.onnx.export(w, dummy, str(p32), input_names=["image"], output_names=["embedding"], opset_version=17)
    p8 = OUT / f"reid_mobilenetv3_{name}_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
    sess = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); xin = dummy.numpy()
    for _ in range(3): sess.run(None, {"image": xin})
    t0 = time.perf_counter()
    for _ in range(20): sess.run(None, {"image": xin})
    ms32 = 1000 * (time.perf_counter() - t0) / 20
    s8 = ort.InferenceSession(str(p8), providers=["CPUExecutionProvider"]); t0 = time.perf_counter()
    for _ in range(20): s8.run(None, {"image": xin})
    ms8 = 1000 * (time.perf_counter() - t0) / 20
    res[name] = {"onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "onnx_cpu_ms_batch1": round(ms32, 2), "onnx_int8_cpu_ms_batch1": round(ms8, 2)}
    log(name + " " + json.dumps(res[name]))
(OUT / "reid_export.json").write_text(json.dumps(res, ensure_ascii=False, indent=2), encoding="utf-8")
print("FINAL_REID_EXPORT=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("reid_*"))}, ensure_ascii=False))
