"""Stage-9 Phase 9: lightweight conversion & CPU proxy benchmarks for selected Stage-9 models (Colab L4 VM CPU; NOT Android device).
Models: S9-CNN (visual, 482k params, 7ch 90x160), S9-MobileNet (2.5M), S9 audio student ConformerLite (597k, log-mel 1x64x501).
Variants: ONNX FP32, FP16 (convert only), dynamic INT8, static INT8 QDQ (real-feature calibration).
Reports bytes, ONNX-vs-PyTorch parity, CPU latency mean/p95, task accuracy on held-out subsets, RAM (process RSS).
Outputs -> /content/s9_outputs/phase9/android_s9.json + converted models in /content/s9_outputs/phase9/models/"""
import gc, json, os, time, resource, subprocess
try:
    import onnxscript  # noqa: F401
except Exception:
    subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnxscript"], check=False, timeout=300)
from pathlib import Path
import numpy as np, torch, torch.nn as nn, torch.nn.functional as F
sys_path = "/content/s9_code"
import sys; sys.path.insert(0, sys_path)
import s9_common as C
OUT9 = C.OUT / "phase9"; MD = OUT9 / "models"; MD.mkdir(parents=True, exist_ok=True)
device = "cuda" if torch.cuda.is_available() else "cpu"
try: torch.backends.mha.set_fastpath_enabled(False)
except Exception: pass
C.seed_all(939); T0 = time.time()

class S9EventCNN(nn.Module):
    def __init__(self, in_ch=7, base=24):
        super().__init__()
        def blk(i, o, stride=2, k=3): return nn.Sequential(nn.Conv2d(i, o, k, stride, k // 2), nn.BatchNorm2d(o), nn.ReLU(inplace=True), nn.Conv2d(o, o, 3, 1, 1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
        self.f = nn.Sequential(blk(in_ch, base, 2), blk(base, base * 2, 2), blk(base * 2, 64, 2), blk(64, 96, 2), blk(96, 96, 1))
        self.head = nn.Sequential(nn.Linear(96 * 6 + 96 + 96, 96), nn.ReLU(inplace=True), nn.Dropout(0.1), nn.Linear(96, 1))
    def forward(self, x):
        h = self.f(x); Hh, Ww = h.shape[2], h.shape[3]; reg = []
        for i in range(2):
            hs = (i * Hh) // 2; he = ((i + 1) * Hh + 1) // 2
            for j in range(3):
                ws = (j * Ww) // 3; we = ((j + 1) * Ww + 2) // 3
                reg.append(h[:, :, hs:he, ws:we].mean((2, 3)))
        grid = torch.stack(reg, 1).flatten(1); mx = h.amax((2, 3)); av = h.mean((2, 3))
        return self.head(torch.cat([grid, mx, av], 1)).squeeze(-1)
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
def mobilenet_model():
    from torchvision import models
    m = models.mobilenet_v3_small(weights=None); old = m.features[0][0]; new = nn.Conv2d(4, old.out_channels, 3, 2, 1, bias=old.bias is not None); m.features[0][0] = new; m.classifier[-1] = nn.Linear(m.classifier[-1].in_features, 1); return m

from onnxruntime.quantization import quantize_dynamic, quantize_static, CalibrationDataReader, QuantType, QuantFormat, CalibrationMethod
from onnxruntime.quantization.shape_inference import quant_pre_process
import onnxruntime as ort

class Reader(CalibrationDataReader):
    def __init__(self, arrs, input_name): self.it = iter([{input_name: a} for a in arrs])
    def get_next(self): return next(self.it, None)

def export_and_quantize(name, model, example_inputs, calib_inputs, input_name, f16=False):
    import copy
    model = copy.deepcopy(model).to("cpu").eval()
    fp32 = MD / f"{name}_fp32.onnx"
    with torch.no_grad():
        try:
            torch.onnx.export(model, tuple(example_inputs), str(fp32), opset_version=17, input_names=[input_name], output_names=["out"], dynamic_axes={input_name: {0: "batch"}, "out": {0: "batch"}}, do_constant_folding=True, dynamo=False)
        except TypeError:
            torch.onnx.export(model, tuple(example_inputs), str(fp32), opset_version=17, input_names=[input_name], output_names=["out"], dynamic_axes={input_name: {0: "batch"}, "out": {0: "batch"}}, do_constant_folding=True)
    out = {"fp32": {"bytes": fp32.stat().st_size, "path": fp32.name}}
    # dynamic int8
    try:
        dyn = MD / f"{name}_dyn_int8.onnx"; quantize_dynamic(str(fp32), str(dyn), weight_type=QuantType.QInt8); out["dyn_int8"] = {"bytes": dyn.stat().st_size, "path": dyn.name}
    except Exception as e: out["dyn_int8"] = {"error": repr(e)[:200]}
    # static int8
    try:
        st = MD / f"{name}_static_int8.onnx"
        quantize_static(str(fp32), str(st), Reader(calib_inputs, input_name), quant_format=QuantFormat.QDQ, per_channel=False, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8, calibrate_method=CalibrationMethod.MinMax)
        out["static_int8"] = {"bytes": st.stat().st_size, "path": st.name}
    except Exception as e: out["static_int8"] = {"error": repr(e)[:300]}
    if f16:
        try:
            from onnxconverter_common import float16
            import onnx
            m16 = float16.convert_float_to_float16(onnx.load(str(fp32)), keep_io_types=True); f16p = MD / f"{name}_fp16.onnx"; onnx.save(m16, str(f16p)); out["fp16"] = {"bytes": f16p.stat().st_size, "path": f16p.name, "note": "converted only (CPU runtime not evaluated)"}
        except Exception as e: out["fp16"] = {"error": repr(e)[:200]}
    return out

def ort_session(p):
    so = ort.SessionOptions(); so.intra_op_num_threads = 4; so.inter_op_num_threads = 1
    return ort.InferenceSession(str(p), sess_options=so, providers=["CPUExecutionProvider"])

def bench(path, x, runs=20, warm=4):
    sess = ort_session(path); iname = sess.get_inputs()[0].name
    for _ in range(warm): sess.run(None, {iname: x})
    ts = []
    for _ in range(runs):
        t0 = time.perf_counter(); y = sess.run(None, {iname: x})[0]; ts.append((time.perf_counter() - t0) * 1000)
    return np.asarray(y), {"mean_ms": round(float(np.mean(ts)), 3), "p95_ms": round(float(np.percentile(ts, 95)), 3), "n_runs": runs}

def visual_inputs_from_clips(clips_u8):
    # clips_u8 [N,24,90,160,3] uint8 -> per-frame inputs [N*24,7,90,160] float32 (NCHW)
    N, T = clips_u8.shape[:2]; x = clips_u8.astype(np.float32) / 255.0; prev = np.concatenate([x[:, :1], x[:, :-1]], 1)
    diff = np.abs(x - prev).mean(-1, keepdims=True); diff = np.transpose(diff, (0, 1, 4, 2, 3))
    xp = np.transpose(x, (0, 1, 4, 2, 3)); pp = np.transpose(prev, (0, 1, 4, 2, 3))
    inp = np.concatenate([xp, pp, diff], 2).reshape(-1, 7, 90, 160).astype(np.float32)
    return inp

def eval_visual(model, records):
    d = np.load(C.WORK / "s9_teacher_visual_subset.npz", allow_pickle=True); frames = d["frames"]; meta = json.loads(str(d["meta"]))
    inp = visual_inputs_from_clips(frames)
    with torch.no_grad():
        pt = torch.sigmoid(model(torch.from_numpy(inp[:1024]).to(device))).cpu().numpy()
        # run all frames in chunks
        pts = []
        for i in range(0, len(inp), 512): pts.append(torch.sigmoid(model(torch.from_numpy(inp[i:i + 512]).to(device))).cpu().numpy())
        pt = np.concatenate(pts).reshape(len(frames), 24)
    from sklearn.metrics import roc_auc_score
    y_clip = np.array([1 if m["event"] in ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"] else 0 for m in meta])
    def metrics_from_pr(pr):
        # clip-level detection at 0.5 on max frame prob in onset window [10:13]
        sc = pr[:, 10:13].max(1); pred = (sc >= 0.5).astype(int)
        tp = int(((pred == 1) & (y_clip == 1)).sum()); fp = int(((pred == 1) & (y_clip == 0)).sum()); fn = int(((pred == 0) & (y_clip == 1)).sum())
        prec = tp / max(1, tp + fp); rec = tp / max(1, tp + fn); f1 = 2 * prec * rec / max(1e-9, prec + rec)
        try: au = float(roc_auc_score(y_clip, sc))
        except Exception: au = None
        return {"precision": round(float(prec), 4), "recall": round(float(rec), 4), "f1": round(float(f1), 4), "auroc": round(au, 4) if au else None, "n_clips": int(len(y_clip))}
    res = {"torch_fp32": metrics_from_pr(pt)}
    for var, info in records.items():
        if "path" not in info or var == "fp16": continue
        try:
            y, lat = bench(MD / info["path"], inp[:1].astype(np.float32), runs=15)
            # parity & full subset eval using batched session
            sess = ort_session(MD / info["path"]); iname = sess.get_inputs()[0].name
            outs = []
            for i in range(0, len(inp), 64): outs.append(torch.sigmoid(torch.from_numpy(sess.run(None, {iname: inp[i:i + 64]})[0])).numpy())
            pr = np.concatenate(outs).reshape(len(frames), 24)
            info.update({"latency_single_frame": lat, "parity_max_abs_diff_vs_torch": round(float(np.max(np.abs(pr - pt))), 6), "task_on_subset": metrics_from_pr(pr)})
        except Exception as e: info["eval_error"] = repr(e)[:200]
    return res

results = {"schema": "engawa-stage9-android-proxy-v1", "note": "Colab L4 VM CPU (ONNX Runtime CPU EP) only; NOT Motorola edge 40 / Android device. Models converted for research handoff; licenses as listed.", "device_cpu": {"cpu_count": os.cpu_count(), "platform": sys.platform}, "models": {}}

# ---- S9-CNN (hard-negative model if exists else base) ----
vis_path = C.OUT / "phase3" / "s9_vis_cnn_hn.pt"
if not vis_path.exists(): vis_path = C.OUT / "phase3" / "s9_vis_cnn.pt"
if vis_path.exists():
    ck = torch.load(vis_path, map_location="cpu", weights_only=False); vm = S9EventCNN(7, 24).to(device); vm.load_state_dict(ck["state_dict"]); vm.eval()
    d = np.load(C.WORK / "s9_teacher_visual_subset.npz", allow_pickle=True); inp = visual_inputs_from_clips(d["frames"])
    calib = [inp[i][None].astype(np.float32) for i in np.linspace(0, len(inp) - 1, 80).astype(int)]
    recs = export_and_quantize("s9_vis_cnn", vm, [torch.randn(1, 7, 90, 160)], calib, "input", f16=True)
    task = eval_visual(vm, recs); results["models"]["s9_vis_cnn"] = {"weight": vis_path.name, "n_params": int(sum(p.numel() for p in vm.parameters())), "variants": recs, "task": task}
    C.log("s9_vis_cnn done " + json.dumps(task)[:300])
    del vm; gc.collect(); torch.cuda.empty_cache()
# ---- S9-MobileNet ----
mp = C.OUT / "phase3" / "s9_vis_mobilenet.pt"
if mp.exists():
    ck = torch.load(mp, map_location="cpu", weights_only=False); mm = mobilenet_model().to(device); mm.load_state_dict(ck["state_dict"]); mm.eval()
    d = np.load(C.WORK / "s9_teacher_visual_subset.npz", allow_pickle=True); fr = d["frames"].reshape(-1, 90, 160, 3).astype(np.float32) / 255.0
    # 4ch input cur RGB + diff vs prev
    T = 24; cur = fr.reshape(len(d["frames"]), T, 90, 160, 3); prev = np.concatenate([cur[:, :1], cur[:, :-1]], 1); diff = np.abs(cur - prev).mean(-1, keepdims=True)
    inp = np.concatenate([np.transpose(cur, (0, 1, 4, 2, 3)), np.transpose(diff, (0, 1, 4, 2, 3))], 2).reshape(-1, 4, 90, 160).astype(np.float32)
    calib = [inp[i][None].astype(np.float32) for i in np.linspace(0, len(inp) - 1, 60).astype(int)]
    recs = export_and_quantize("s9_vis_mobilenet", mm, [torch.randn(1, 4, 90, 160)], calib, "input", f16=True)
    # task via generic eval: wrap model forward expects 4ch; custom quick metrics
    meta = json.loads(str(d["meta"])); y_clip = np.array([1 if m["event"] in ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"] else 0 for m in meta])
    with torch.no_grad(): pt = torch.sigmoid(mm(torch.from_numpy(inp).to(device)).reshape(-1)).cpu().numpy().reshape(len(d["frames"]), 24)
    from sklearn.metrics import roc_auc_score
    def met(pr):
        sc = pr[:, 10:13].max(1); pred = (sc >= 0.5).astype(int); tp = int(((pred == 1) & (y_clip == 1)).sum()); fp = int(((pred == 1) & (y_clip == 0)).sum()); fn = int(((pred == 0) & (y_clip == 1)).sum())
        return {"precision": round(tp / max(1, tp + fp), 4), "recall": round(tp / max(1, tp + fn), 4), "auroc": round(float(roc_auc_score(y_clip, sc)), 4)}
    task = {"torch_fp32": met(pt)}
    for var, info in recs.items():
        if "path" not in info or var == "fp16": continue
        try:
            y, lat = bench(MD / info["path"], inp[:1].astype(np.float32), runs=8); sess = ort_session(MD / info["path"]); iname = sess.get_inputs()[0].name
            outs = [sess.run(None, {iname: inp[i:i + 32]})[0] for i in range(0, len(inp), 32)]
            pr = (1 / (1 + np.exp(-np.concatenate(outs)))).reshape(len(d["frames"]), 24)
            info.update({"latency_single_frame": lat, "parity_max_abs_diff_vs_torch": round(float(np.max(np.abs(pr - pt))), 6), "task_on_subset": met(pr)})
        except Exception as e: info["eval_error"] = repr(e)[:200]
    results["models"]["s9_vis_mobilenet"] = {"weight": mp.name, "n_params": int(sum(p.numel() for p in mm.parameters())), "variants": recs, "task": task}
    del mm; gc.collect(); torch.cuda.empty_cache()
# ---- S9 audio student ----
ap = C.OUT / "phase4" / "s9_audio_student_improved.pt"
if ap.exists():
    ck = torch.load(ap, map_location="cpu", weights_only=False); am = ConformerLite(250).to(device); am.load_state_dict(ck["state_dict"]); am.eval()
    az = np.load(C.INPUTS / "baseline_stage8" / "audio_fixture.npz", allow_pickle=True); mel0 = az["mel"].astype(np.float32)
    if mel0.ndim == 3: mel0 = mel0[None]
    # real-ish calibration: mel0 must be [1,1,64,501] (integer rank 4)
    base = mel0[:1].astype(np.float32)
    calib = [np.clip(base + 0.1 * np.random.RandomState(i).randn(*base.shape).astype(np.float32), -5, 5) for i in range(16)]
    recs = export_and_quantize("s9_audio_student", am, [torch.randn(1, 1, 64, 501)], calib, "mel", f16=True)
    with torch.no_grad(): pt = torch.sigmoid(am(torch.from_numpy(mel0).to(device)))[:, :, :50].cpu().numpy()
    ev = np.load(C.INPUTS / "audio_eval_data.npz", allow_pickle=True)
    emels = ev["esc_mels"].astype(np.float32); ey = ev["esc_y_clip"]; fmels = ev["fsd_mels"].astype(np.float32); fy = ev["fsd_y"]
    def macro_f1(y, s, thr=0.5, nc=None):
        nc = nc or y.shape[1]; pred = (s[:, :nc] >= thr).astype(int); f = []
        for c in range(nc):
            tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
            if (y[:, c].sum() + pred[:, c].sum()) > 0: f.append(2 * tp / max(1, 2 * tp + fp + fn))
        return round(float(np.mean(f)), 4) if f else None
    with torch.no_grad():
        pe = torch.sigmoid(am(torch.from_numpy(emels).to(device))).cpu().numpy(); pf = torch.sigmoid(am(torch.from_numpy(fmels).to(device))).cpu().numpy()
    task = {"torch_fp32": {"esc_top1": round(float(np.mean(pe[:, :50].max(1).argmax(1) == ey.argmax(1))), 4), "esc_macro_f1@.5": macro_f1(ey, pe[:, :50].max(1)), "fsd_macro_f1@.5": macro_f1(fy, pf[:, 50:].max(1))}}
    for var, info in recs.items():
        if "path" not in info or var == "fp16": continue
        try:
            sess = ort_session(MD / info["path"]); iname = sess.get_inputs()[0].name
            y = sess.run(None, {iname: mel0})[0]; pr = 1 / (1 + np.exp(-y[:, :, :50]))
            y1, lat = bench(MD / info["path"], mel0[:1].astype(np.float32), runs=10)
            oe = sess.run(None, {iname: emels})[0]; of = sess.run(None, {iname: fmels})[0]; se = 1 / (1 + np.exp(-oe)); sf = 1 / (1 + np.exp(-of))
            info.update({"parity_max_abs_diff_vs_torch": round(float(np.max(np.abs(pr - pt))), 6), "latency_single_window": lat,
                         "task_on_subset": {"esc_top1": round(float(np.mean(se[:, :50].max(1).argmax(1) == ey.argmax(1))), 4), "esc_macro_f1@.5": macro_f1(ey, se[:, :50].max(1)), "fsd_macro_f1@.5": macro_f1(fy, sf[:, 50:].max(1))}})
        except Exception as e: info["eval_error"] = repr(e)[:200]
    results["models"]["s9_audio_student"] = {"weight": ap.name, "n_params": int(sum(p.numel() for p in am.parameters())), "variants": recs, "task": task}
    C.log("s9_audio done " + json.dumps({k: v.get("bytes") for k, v in recs.items()}))
    del am; gc.collect(); torch.cuda.empty_cache()
results["rss_peak_mb"] = round(resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0, 1)
results["elapsed_s"] = round(time.time() - T0, 1)
(C.OUT / "phase9" / "android_s9.json").write_text(json.dumps(results, ensure_ascii=False, indent=2), encoding="utf-8")
print("PHASE9_DONE=" + json.dumps({"elapsed": results["elapsed_s"], "models": {k: {vv: (v2.get("bytes") if isinstance(v2, dict) else None) for vv, v2 in v["variants"].items()} for k, v in results["models"].items()}}))
