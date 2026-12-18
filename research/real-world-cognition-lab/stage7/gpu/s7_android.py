"""Stage-7 Phase 9 (Colab CPU/GPU): Android lightweighting study for Stage7 models.
For each model: ONNX fp32 export, dynamic INT8, static INT8 (calibrated), FP16, latency on Colab VM CPU (ONNX Runtime), parity vs PyTorch/fp32.
Frame MLP: QAT (PyTorch), structured pruning + fine-tune, TFLite fp32/dynamic-INT8/full-INT8 conversion, evaluated on held-out distill-val split.
Bundles: artifact size configurations for 5/10/25/50 MB (NOT real APK sizes; no Android device measurement). Model cards + fixtures + SHA256.
Outputs -> /content/s7_outputs/android_lightweight_s7.json, /content/s7_outputs/android/ (weights, cards, fixtures), tar.gz
"""
import hashlib, json, os, shutil, subprocess, sys, tarfile, time
from pathlib import Path
import numpy as np
import torch, torch.nn as nn, torch.nn.functional as F
OUT = Path("/content/s7_outputs"); AND = OUT / "android"; AND.mkdir(exist_ok=True)
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def sha(p): return hashlib.sha256(Path(p).read_bytes()).hexdigest()
def mbsz(n): return round(n / 1024 / 1024, 3)
subprocess.run([sys.executable, "-m", "pip", "install", "-q", "onnx", "onnxruntime", "onnxconverter-common"], check=False, timeout=420)
import onnx, onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, quantize_static, QuantType, CalibrationDataReader, QuantFormat
import warnings; warnings.filterwarnings("ignore")
res = {"note": "Sizes are artifact file sizes; latencies measured on Colab VM CPU via ONNX Runtime (or PyTorch for QAT/pruned MLP) -> NOT Android device measurements. FP16 ORT CPU support may fail (recorded). Static INT8 calibrated with random/real calibration samples; quantized accuracy on random inputs only (except frame MLP evaluated on held-out distill rows).", "models": {}, "frame_mlp_eval": {}, "bundles": {}, "errors": {}}
def bench(sess, feed, n=40, warm=8):
    for _ in range(warm): sess.run(None, feed)
    t0 = time.perf_counter()
    for _ in range(n): out = sess.run(None, feed)
    return round(1000 * (time.perf_counter() - t0) / n, 3), out
def convert_fp16(src, dst):
    try:
        from onnxconverter_common import float16
        m = onnx.load(str(src)); m16 = float16.convert_float_to_float16(m, keep_io_types=True); onnx.save(m16, str(dst)); return True
    except Exception as e:
        res["errors"][f"fp16:{Path(dst).name}"] = repr(e)[:200]; return False
class RandReader(CalibrationDataReader):
    def __init__(self, name, shape, n=24, seed=0, data_iter=None):
        self.name = name; self.n = n; self.i = 0; self.data = data_iter
        rs = np.random.RandomState(seed); self.samples = [rs.randn(*shape).astype(np.float32) for _ in range(n)] if data_iter is None else [np.asarray(x[None], dtype=np.float32) for x in data_iter[:n]]
    def get_next(self):
        if self.i >= len(self.samples): return None
        d = {self.name: self.samples[self.i]}; self.i += 1; return d
def export_onnx(model, dummy, dst, input_names, output_names):
    model = model.eval().cpu()
    try: torch.onnx.export(model, dummy, str(dst), input_names=input_names, output_names=output_names, opset_version=17, dynamo=False)
    except TypeError: torch.onnx.export(model, dummy, str(dst), input_names=input_names, output_names=output_names, opset_version=17)
    except Exception: torch.onnx.export(model, dummy, str(dst), input_names=input_names, output_names=output_names, opset_version=17, do_constant_folding=True)

def quantize_variants(name, src_fp32, input_name, input_shape, seed=0, calib_iter=None):
    info = {"fp32_bytes": Path(src_fp32).stat().st_size}
    # dynamic int8
    dpath = AND / f"{name}_int8_dynamic.onnx"
    try:
        quantize_dynamic(str(src_fp32), str(dpath), weight_type=QuantType.QInt8); info["int8_dynamic_bytes"] = dpath.stat().st_size
    except Exception as e: res["errors"][f"dyn:{name}"] = repr(e)[:200]; dpath = None
    # static int8
    spath = AND / f"{name}_int8_static.onnx"
    try:
        reader = RandReader(input_name, input_shape, seed=seed, data_iter=calib_iter)
        quantize_static(str(src_fp32), str(spath), reader, quant_format=QuantFormat.QOperator, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8); info["int8_static_bytes"] = spath.stat().st_size
    except Exception as e: res["errors"][f"static:{name}"] = repr(e)[:240]; spath = None
    # fp16
    hpath = AND / f"{name}_fp16.onnx"
    if convert_fp16(src_fp32, hpath): info["fp16_bytes"] = hpath.stat().st_size
    return info, dpath, spath, hpath

fixtures = {}
# ================= 1) frame-change MLP (80 features) =================
try:
    fr_s7 = json.loads((OUT / "frame_s7.json").read_text(encoding="utf-8")); mm = fr_s7["models"]["distilled_mlp_80"]; THR_MLP = float(mm["threshold"])
    dd = np.load(OUT / "frame_distill_data.npz"); X = dd["X"].astype(np.float32); y = dd["y"].astype(np.float32)
    perm = np.random.RandomState(3).permutation(len(X)); n_val = int(len(X) * 0.15); va = perm[:n_val]; tr = perm[n_val:]
    try:
        class _FMLP(nn.Module):
            def __init__(self): super().__init__(); self.net = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1))
            def forward(self, x): return self.net(x).squeeze(-1)
        class _PMLP(nn.Module):
            def __init__(self, m): super().__init__(); self.m = m
            def forward(self, x): return torch.sigmoid(self.m(x))
        _fm = _FMLP(); _fm.load_state_dict(torch.load(OUT / "frame_mlp80.pt", map_location="cpu", weights_only=True)); _pm = _PMLP(_fm).eval(); _dum = torch.randn(1, 80)
        try: torch.onnx.export(_pm, _dum, str(OUT / "frame_mlp80.onnx"), input_names=["features"], output_names=["prob"], opset_version=17, dynamo=False, dynamic_axes={"features": {0: "b"}, "prob": {0: "b"}})
        except TypeError: torch.onnx.export(_pm, _dum, str(OUT / "frame_mlp80.onnx"), input_names=["features"], output_names=["prob"], opset_version=17, dynamic_axes={"features": {0: "b"}, "prob": {0: "b"}})
        quantize_dynamic(str(OUT / "frame_mlp80.onnx"), str(OUT / "frame_mlp80_int8.onnx"), weight_type=QuantType.QInt8)
    except Exception as e: res["errors"]["frame_mlp_reexport"] = repr(e)[:240]
    src = OUT / "frame_mlp80.onnx"
    s32 = ort.InferenceSession(str(src), providers=["CPUExecutionProvider"]); lat32, _b32 = bench(s32, {"features": X[va[:200]]}); o32 = np.asarray(s32.run(None, {"features": X[va]})[0]).reshape(-1)
    def f1_of(yy, pp, thr):
        p = (pp >= thr).astype(int); yy = yy.astype(int); tp = int(((p == 1) & (yy == 1)).sum()); fp = int(((p == 1) & (yy == 0)).sum()); fn = int(((p == 0) & (yy == 1)).sum()); pr = tp / max(1, tp + fp); rc = tp / max(1, tp + fn); return round(2 * pr * rc / max(1e-9, pr + rc), 4), round(pr, 4), round(rc, 4)
    f1_32 = f1_of(y[va], o32, THR_MLP)
    try:
        with torch.no_grad(): _t32 = torch.sigmoid(_fm(torch.tensor(X[va]))).numpy().reshape(-1)
        _parity = round(float(np.abs(o32 - _t32).max()), 8)
    except Exception: _parity = None
    fme = {"onnx_fp32": {"bytes": src.stat().st_size, "latency_ms_b1": lat32, "val_f1": f1_32[0], "val_precision": f1_32[1], "val_recall": f1_32[2], "threshold": THR_MLP, "max_abs_diff_vs_torch": _parity}, "n_val_rows": int(len(va))}
    for tag, pth in [("int8_dynamic", OUT / "frame_mlp80_int8.onnx"), ("int8_static", AND / "frame_mlp80_int8_static.onnx")]:
        if tag == "int8_static":
            try:
                reader = RandReader("features", (1, 80), data_iter=X[tr[:200]]); quantize_static(str(src), str(pth), reader, quant_format=QuantFormat.QOperator, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8)
            except Exception as e: res["errors"]["static:frame_mlp80"] = repr(e)[:200]; pth = None
        if pth and pth.exists():
            ss = ort.InferenceSession(str(pth), providers=["CPUExecutionProvider"]); lat, _bo = bench(ss, {"features": X[va[:200]]}); oo = np.asarray(ss.run(None, {"features": X[va]})[0]).reshape(-1); f1 = f1_of(y[va], oo, THR_MLP)
            fme[tag] = {"bytes": pth.stat().st_size, "latency_ms_b1": lat, "val_f1": f1[0], "val_precision": f1[1], "val_recall": f1[2], "max_abs_diff_vs_fp32": round(float(np.abs(oo - o32).max()), 6)}
    hpath = AND / "frame_mlp80_fp16.onnx"
    if convert_fp16(src, hpath): fme["fp16"] = {"bytes": hpath.stat().st_size}
    # QAT (PyTorch eager)
    try:
        from torch.ao.quantization import QuantStub, DeQuantStub, get_default_qat_qconfig, prepare_qat, convert as qconvert
        class QMLP(nn.Module):
            def __init__(self):
                super().__init__(); self.quant = QuantStub(); self.dequant = DeQuantStub(); self.net = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1))
            def forward(self, x): return self.net(self.dequant(self.quant(x))).squeeze(-1)
        torch.manual_seed(7); qm = QMLP(); sd = torch.load(OUT / "frame_mlp80.pt", map_location="cpu", weights_only=True); qm.net.load_state_dict({k[4:] if k.startswith("net.") else k: v for k, v in sd.items()})
        qm.qconfig = get_default_qat_qconfig("fbgemm"); qm.train(); prepare_qat(qm, inplace=True)
        opt = torch.optim.Adam(qm.parameters(), lr=5e-4); Xt = torch.tensor(X[tr[:4000]]); Yt = torch.tensor(y[tr[:4000]]); Pt = torch.tensor(dd["prob"][tr[:4000]].astype(np.float32))
        for ep in range(8):
            pm = torch.randperm(len(Xt))
            for i in range(0, len(pm), 256):
                idx = pm[i:i + 256]; opt.zero_grad(); lg = qm(Xt[idx]); loss = F.binary_cross_entropy_with_logits(lg, Pt[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Yt[idx], pos_weight=torch.tensor(3.0)); loss.backward(); opt.step()
        qm.eval(); qi = qconvert(qm, inplace=False); qbytes = sum(v.numel() * v.element_size() for v in qi.state_dict().values() if torch.is_tensor(v))
        with torch.no_grad(): qo = torch.sigmoid(qi(torch.tensor(X[va]))).numpy()
        t0 = time.perf_counter()
        with torch.no_grad():
            for _ in range(200): qi(torch.tensor(X[va[:1]]))
        qlat = round(1000 * (time.perf_counter() - t0) / 200, 4); f1q = f1_of(y[va], qo, THR_MLP)
        fme["qat_pytorch"] = {"state_dict_bytes": int(qbytes), "latency_ms_b1_pytorch_cpu": qlat, "val_f1": f1q[0], "val_precision": f1q[1], "val_recall": f1q[2], "max_abs_diff_vs_fp32": round(float(np.abs(qo - o32).max()), 6), "note": "eager-mode QAT on Linear layers; weights/activations int8 packed; runtime latency PyTorch CPU (not ORT)"}
    except Exception as e:
        import traceback; res["errors"]["qat:frame_mlp80"] = repr(e)[:300] + traceback.format_exc()[-300:]
    # structured pruning 50% hidden + fine-tune
    try:
        mlp = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1)); mlp.load_state_dict({k[4:] if k.startswith("net.") else k: v for k, v in torch.load(OUT / "frame_mlp80.pt", map_location="cpu", weights_only=True).items()})
        W1 = mlp[0].weight.detach(); b1 = mlp[0].bias.detach(); W2 = mlp[2].weight.detach(); b2 = mlp[2].bias.detach(); W3 = mlp[4].weight.detach(); b3 = mlp[4].bias.detach()
        # importance of hidden unit j = ||incoming weights (column of W1)|| * ||outgoing weights (row of W2)||
        imp1 = W1.norm(dim=1) * W2.norm(dim=0); k1 = 32; keep1 = torch.topk(imp1, k1).indices.sort().values
        W2p = W2[:, keep1]; imp2 = W2p.norm(dim=1) * W3[0].abs(); k2 = 16; keep2 = torch.topk(imp2, k2).indices.sort().values
        pm = nn.Sequential(nn.Linear(80, k1), nn.ReLU(), nn.Linear(k1, k2), nn.ReLU(), nn.Linear(k2, 1))
        with torch.no_grad():
            pm[0].weight.copy_(W1[keep1]); pm[0].bias.copy_(b1[keep1]); pm[2].weight.copy_(W2p[keep2]); pm[2].bias.copy_(b2[keep2]); pm[4].weight.copy_(W3[:, keep2]); pm[4].bias.copy_(b3)
        opt = torch.optim.AdamW(pm.parameters(), lr=1e-3, weight_decay=1e-4); Xt = torch.tensor(X[tr]); Yt = torch.tensor(y[tr]); Pt = torch.tensor(dd["prob"][tr].astype(np.float32))
        for ep in range(20):
            p = torch.randperm(len(Xt))
            for i in range(0, len(p), 512):
                idx = p[i:i + 512]; opt.zero_grad(); lg = pm(Xt[idx]).squeeze(-1); loss = F.binary_cross_entropy_with_logits(lg, Pt[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Yt[idx], pos_weight=torch.tensor(3.0)); loss.backward(); opt.step()
        pm.eval()
        class _POutP(nn.Module):
            def __init__(self, m): super().__init__(); self.m = m
            def forward(self, x): return torch.sigmoid(self.m(x))
        pwrap = _POutP(pm).eval(); p32 = AND / "frame_mlp80_pruned50.onnx"
        try: torch.onnx.export(pwrap, torch.randn(1, 80), str(p32), input_names=["features"], output_names=["prob"], opset_version=17, dynamo=False, dynamic_axes={"features": {0: "b"}, "prob": {0: "b"}})
        except TypeError: torch.onnx.export(pwrap, torch.randn(1, 80), str(p32), input_names=["features"], output_names=["prob"], opset_version=17, dynamic_axes={"features": {0: "b"}, "prob": {0: "b"}})
        p8 = AND / "frame_mlp80_pruned50_int8.onnx"; quantize_dynamic(str(p32), str(p8), weight_type=QuantType.QInt8)
        ps = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); plat, _bp = bench(ps, {"features": X[va[:200]]}); po = np.asarray(ps.run(None, {"features": X[va]})[0]).reshape(-1); f1p = f1_of(y[va], po, THR_MLP)
        with torch.no_grad(): _tp = torch.sigmoid(pm(torch.tensor(X[va]))).numpy().reshape(-1)
        torch.save(pm.state_dict(), OUT / "frame_mlp80_pruned50.pt")
        fme["pruned50_structured"] = {"params": int(sum(x.numel() for x in pm.parameters())), "onnx_fp32_bytes": p32.stat().st_size, "onnx_int8_dynamic_bytes": p8.stat().st_size, "latency_ms_b1": plat, "val_f1": f1p[0], "val_precision": f1p[1], "val_recall": f1p[2], "max_abs_diff_vs_torch": round(float(np.abs(po - _tp).max()), 8), "onnx_output": "sigmoid probability (wrapper)", "note": "hidden 64->32 and 32->16 pruned by weight-norm importance (50% units per hidden layer), then fine-tuned 20 epochs (distillation soft labels + hard BCE)"}
    except Exception as e:
        import traceback; res["errors"]["prune:frame_mlp80"] = repr(e)[:300] + traceback.format_exc()[-300:]
    # TFLite (tensorflow-cpu)
    try:
        subprocess.run([sys.executable, "-m", "pip", "install", "-q", "tensorflow-cpu"], check=False, timeout=600)
        import tensorflow as tf
        mlp = nn.Sequential(nn.Linear(80, 64), nn.ReLU(), nn.Linear(64, 32), nn.ReLU(), nn.Linear(32, 1)); mlp.load_state_dict({k[4:] if k.startswith("net.") else k: v for k, v in torch.load(OUT / "frame_mlp80.pt", map_location="cpu", weights_only=True).items()})
        km = tf.keras.Sequential([tf.keras.Input(shape=(80,)), tf.keras.layers.Dense(64, activation="relu"), tf.keras.layers.Dense(32, activation="relu"), tf.keras.layers.Dense(1)])
        km.get_layer(index=0).set_weights([mlp[0].weight.detach().numpy().T, mlp[0].bias.detach().numpy()]); km.get_layer(index=1).set_weights([mlp[2].weight.detach().numpy().T, mlp[2].bias.detach().numpy()]); km.get_layer(index=2).set_weights([mlp[4].weight.detach().numpy().T, mlp[4].bias.detach().numpy()])
        tfl = {}
        cv = tf.lite.TFLiteConverter.from_keras_model(km); mfp32 = cv.convert(); (AND / "frame_mlp80_fp32.tflite").write_bytes(mfp32); tfl["fp32_bytes"] = len(mfp32)
        cv = tf.lite.TFLiteConverter.from_keras_model(km); cv.optimizations = [tf.lite.Optimize.DEFAULT]
        try: mdyn = cv.convert(); (AND / "frame_mlp80_dynamic_int8.tflite").write_bytes(mdyn); tfl["dynamic_int8_bytes"] = len(mdyn)
        except Exception as e: res["errors"]["tflite_dyn"] = repr(e)[:160]
        try:
            cv = tf.lite.TFLiteConverter.from_keras_model(km); cv.optimizations = [tf.lite.Optimize.DEFAULT]
            def rep():
                for i in range(200): yield [X[tr[i]][None].astype(np.float32)]
            cv.representative_dataset = rep; cv.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]; cv.inference_input_type = tf.int8; cv.inference_output_type = tf.int8
            mint = cv.convert(); (AND / "frame_mlp80_full_int8.tflite").write_bytes(mint); tfl["full_int8_bytes"] = len(mint)
        except Exception as e: res["errors"]["tflite_fullint8"] = repr(e)[:200]
        interp = tf.lite.Interpreter(model_content=mfp32); interp.allocate_tensors(); inp = interp.get_input_details()[0]; outp = interp.get_output_details()[0]
        for _ in range(5): interp.set_tensor(inp["index"], X[va[:1]].astype(np.float32)); interp.invoke()
        t0 = time.perf_counter()
        for i in range(100): interp.set_tensor(inp["index"], X[va[:1]].astype(np.float32)); interp.invoke(); _ = interp.get_tensor(outp["index"])
        tfl["fp32_cpu_interpreter_ms_b1"] = round(1000 * (time.perf_counter() - t0) / 100, 4)
        tv = []
        for _i in range(8):
            interp.set_tensor(inp["index"], X[va[_i:_i + 1]].astype(np.float32)); interp.invoke(); _logit = float(np.asarray(interp.get_tensor(outp["index"])).reshape(-1)[0]); tv.append(1.0 / (1.0 + np.exp(-_logit)))
        tfl["tflite_vs_onnx_max_abs_diff"] = round(float(np.abs(np.array(tv) - o32[:8]).max()), 6)
        fme["tflite"] = tfl
    except Exception as e:
        import traceback; res["errors"]["tflite:frame_mlp80"] = repr(e)[:240] + traceback.format_exc()[-300:]
    res["frame_mlp_eval"] = fme; sj("android_lightweight_s7.json", res); log("frame MLP lightweight done " + json.dumps({k: (v.get("bytes") if isinstance(v, dict) else None) for k, v in fme.items()})[:250])
    # fixture
    fx_in = X[va[:4]].astype(np.float32); fixtures["frame_mlp80"] = {"input_shape": [1, 80], "input_names": ["features"], "output_names": ["prob"], "threshold": THR_MLP, "normalization": "raw 80 features (Stage7 feature spec; no extra norm)", "inputs": [row.tolist() for row in fx_in], "expected_prob_fp32": [float(v) for v in o32[:4]]}
    np.savez_compressed(AND / "fixture_frame_mlp80.npz", inputs=fx_in, expected_prob_fp32=o32[:4].astype(np.float32))
except Exception as e:
    import traceback; res["errors"]["frame_mlp"] = repr(e)[:400] + traceback.format_exc()[-600:]; sj("android_lightweight_s7.json", res)

# ================= generic model exporter =================
def process_model(name, model, dummy, input_names, output_names, fixture_seed=0, notes=""):
    try:
        model = model.eval().cpu(); p32 = AND / f"{name}.onnx"; export_onnx(model, dummy, p32, input_names, output_names)
        s32 = ort.InferenceSession(str(p32), providers=["CPUExecutionProvider"]); feed = {input_names[0]: dummy.numpy()}; lat, oo = bench(s32, feed, n=20, warm=5)
        with torch.no_grad(): to = model(dummy)
        if isinstance(to, (tuple, list)): to = to[0]
        diff = float(np.abs(oo[0] - to.numpy()).max()) if oo[0].shape == to.numpy().shape else None
        info = {"onnx_fp32_bytes": p32.stat().st_size, "params": int(sum(p.numel() for p in model.parameters())), "latency_ms_b1_colab_cpu": lat, "onnx_fp32_vs_torch_max_abs_diff": round(diff, 8) if diff is not None else None}
        qinfo, dpath, spath, hpath = quantize_variants(name, p32, input_names[0], tuple(dummy.shape), seed=fixture_seed)
        info.update(qinfo)
        rs = np.random.RandomState(fixture_seed); xf = torch.tensor(rs.randn(*dummy.shape).astype(np.float32))
        o32_x = np.asarray(s32.run(None, {input_names[0]: xf.numpy()})[0]).reshape(-1)  # fp32 ORT output on the SAME xf input
        for tag, path in [("int8_dynamic", dpath), ("int8_static", spath)]:
            if path and path.exists():
                try:
                    ss = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"]); l2, o2 = bench(ss, {input_names[0]: xf.numpy()}, n=15, warm=4)
                    a = o32_x; b = np.asarray(o2[0]).reshape(-1); info[f"{tag}_latency_ms_b1"] = l2; info[f"{tag}_max_abs_diff_vs_fp32"] = round(float(np.abs(a[:len(b)] - b[:len(a)]).max()), 6) if len(a) == len(b) else None
                except Exception as e: res["errors"][f"bench:{name}:{tag}"] = repr(e)[:160]
        if hpath.exists():
            try:
                hs = ort.InferenceSession(str(hpath), providers=["CPUExecutionProvider"]); lh, _ = bench(hs, {input_names[0]: xf.numpy()}, n=10, warm=3); info["fp16_latency_ms_b1"] = lh
            except Exception as e: info["fp16_inference_error"] = repr(e)[:120]
        with torch.no_grad(): exp = model(xf); exp = exp[0] if isinstance(exp, (tuple, list)) else exp
        fixtures[name] = {"input_shape": list(dummy.shape), "input_names": input_names, "output_names": output_names, "input_seed": fixture_seed, "inputs": xf.numpy().astype(np.float32).reshape(-1)[:24].round(5).tolist(), "expected_output_shape": list(exp.numpy().shape), "expected_output_head": exp.numpy().astype(np.float32).reshape(-1)[:16].round(5).tolist(), "notes": notes}
        np.savez_compressed(AND / f"fixture_{name}.npz", input=xf.numpy().astype(np.float32), expected=exp.numpy().astype(np.float32))
        res["models"][name] = info; sj("android_lightweight_s7.json", res); log(f"MODEL {name} " + json.dumps({k: v for k, v in info.items() if k.endswith("bytes") or "latency" in k})[:260])
    except Exception as e:
        import traceback; res["errors"][f"model:{name}"] = repr(e)[:300] + traceback.format_exc()[-400:]; sj("android_lightweight_s7.json", res); log(f"MODEL {name} ERROR " + repr(e)[:200])

# ================= 2) ReID MobileNetV3-small (Stage7) =================
try:
    from torchvision import models
    class ReIDNet(nn.Module):
        def __init__(self, n_ids=363, embed_dim=128, neck_dim=256):
            super().__init__(); bb = models.mobilenet_v3_small(weights=None); self.backbone = nn.Sequential(bb.features, bb.avgpool, nn.Flatten()); self.fc = nn.Linear(576, neck_dim); self.bn = nn.BatchNorm1d(neck_dim); self.emb = nn.Linear(neck_dim, embed_dim); self.cls = nn.Linear(neck_dim, n_ids)
        def forward(self, x):
            f = self.backbone(x); n = self.bn(self.fc(f)); return F.normalize(self.emb(n), dim=-1)
    ck = torch.load(OUT / "s7_reid_mobilenet.pt", map_location="cpu", weights_only=False); m = ReIDNet(n_ids=int(ck.get("n_train_ids", 363)), embed_dim=128); m.load_state_dict(ck["state_dict"], strict=True)
    process_model("reid_mobilenetv3_s7", m, torch.randn(1, 3, 128, 64), ["image"], ["embedding"], fixture_seed=3, notes="input RGB 64(W)x128(H) normalized ImageNet mean/std, [0,1]; output 128-d L2-normalized embedding; Stage7 trained on MOT17 train GT crops (non-commercial research only)")
except Exception as e:
    res["errors"]["reid"] = repr(e)[:300]; sj("android_lightweight_s7.json", res)

# ================= 3) Audio Conformer (Stage7) =================
try:
    ckA = torch.load(OUT / "s7_audio_conformer.pt", map_location="cpu", weights_only=False)
    class ConformerLite(nn.Module):
        def __init__(self, n_classes=50, d=128, n_heads=4, layers=2, ffn=256, drop=0.1):
            super().__init__()
            def cbr(i, o): return nn.Sequential(nn.Conv2d(i, o, 3, padding=1), nn.BatchNorm2d(o), nn.ReLU(inplace=True))
            self.c1 = cbr(1, 24); self.c2 = cbr(24, 48); self.c3 = cbr(48, 96); self.c4 = cbr(96, 128); self.drop = nn.Dropout(0.2)
            self.proj = nn.Linear(128, d); self.pos = nn.Parameter(torch.zeros(1, 125, d))
            self.blocks = nn.ModuleList([nn.ModuleDict({"n1": nn.LayerNorm(d), "attn": nn.MultiheadAttention(d, n_heads, batch_first=True, dropout=drop), "d1": nn.Dropout(drop),
                "n2": nn.LayerNorm(d), "pw1": nn.Conv1d(d, 2 * d, 1), "dw": nn.Conv1d(d, d, 15, padding=7, groups=d), "bn": nn.BatchNorm1d(d), "pw2": nn.Conv1d(d, d, 1), "d2": nn.Dropout(drop),
                "n3": nn.LayerNorm(d), "ff": nn.Sequential(nn.Linear(d, ffn), nn.SiLU(), nn.Dropout(drop), nn.Linear(ffn, d)), "d3": nn.Dropout(drop)}) for _ in range(layers)])
            self.norm = nn.LayerNorm(d); self.head = nn.Linear(d, n_classes)
        def forward(self, x):
            x = F.max_pool2d(self.c1(x), (2, 2)); x = F.max_pool2d(self.c2(x), (2, 2)); x = F.max_pool2d(self.c3(x), (2, 1)); x = F.max_pool2d(self.c4(x), (2, 1))
            x = self.drop(x.mean(dim=2)).permute(0, 2, 1); x = self.proj(x) + self.pos[:, :x.shape[1], :]
            for blk in self.blocks:
                h = blk["n1"](x); a, _ = blk["attn"](h, h, h, need_weights=False); x = x + blk["d1"](a)
                h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
                x = x + blk["d3"](blk["ff"](blk["n3"](x)))
            return self.head(self.norm(x))
    ma = ConformerLite(); ma.load_state_dict(ckA["state_dict"], strict=True)
    process_model("audio_conformer_s7", ma, torch.randn(1, 1, 64, 501), ["mel"], ["logits"], fixture_seed=5, notes="input log-mel [B,1,64,501] 16kHz fft512 hop160 64 mels, log, per-sample mean/std norm; output [B,125,50] class logits (sigmoid); ESC-50 CC BY-NC 4.0 research only")
except Exception as e:
    res["errors"]["audio_conformer"] = repr(e)[:260]; sj("android_lightweight_s7.json", res)

# ================= 4) Game temporal models (GRU/Temporal Transformer) =================
try:
    from pathlib import Path as _P
    HID = 64; FEAT = 579
    class GReader(nn.Module):
        def __init__(self): super().__init__(); self.inp = nn.Sequential(nn.Linear(FEAT, HID), nn.ReLU()); self.gru = nn.GRU(HID, HID, batch_first=True); self.head = nn.Linear(HID, 1)
        def forward(self, x): h, _ = self.gru(self.inp(x)); return self.head(h[:, -1, :]).squeeze(-1)
    class TReader(nn.Module):
        def __init__(self): super().__init__(); self.inp = nn.Linear(FEAT, HID); self.pos = nn.Parameter(torch.zeros(1, 120, HID)); self.enc = nn.TransformerEncoder(nn.TransformerEncoderLayer(HID, 4, 128, dropout=0.1, batch_first=True), 2); self.head = nn.Linear(HID, 1)
        def forward(self, x): T = x.shape[1]; h = self.enc(self.inp(x) + self.pos[:, :T]); return self.head(h[:, -1, :]).squeeze(-1)
    for nm, cls in [("gru5", GReader), ("gru30", GReader), ("gru120", GReader), ("transformer30", TReader), ("transformer120", TReader)]:
        p = OUT / f"s7_game_{nm}.pt"
        if not p.exists(): continue
        ck = torch.load(p, map_location="cpu", weights_only=False); m = cls(); m.load_state_dict(ck["state_dict"], strict=True); W = int(ck["W"])
        process_model(f"game_{nm}", m, torch.randn(1, W, FEAT), ["window_features"], ["logits"], fixture_seed=9, notes=f"input sequence of {W} steps x 579 features (MobileNetV3-small 576 + 3 frame-diff), 1fps samples; output per-step logits hud_numeric_change proxy; threshold {ck.get('threshold')}; trained on 3 real open-source dev titles")
except Exception as e:
    res["errors"]["game_models"] = repr(e)[:260]; sj("android_lightweight_s7.json", res)

# ================= 5) bundles 5/10/25/50 MB =================
try:
    def sz_bytes(name, key="onnx_fp32_bytes"):
        v = res["models"].get(name, {}).get(key); return int(v) if v else 0
    cand = []
    fm = res.get("frame_mlp_eval", {})
    if fm.get("int8_dynamic", {}).get("bytes"): cand.append(("frame_mlp80_int8_dynamic", fm["int8_dynamic"]["bytes"], "frame change HGB distilled MLP (int8)"))
    if fm.get("onnx_fp32", {}).get("bytes"): cand.append(("frame_mlp80_fp32", fm["onnx_fp32"]["bytes"], "frame change MLP (fp32)"))
    for nm, label in [("game_gru30", "game temporal GRU (30s window)"), ("game_transformer30", "game temporal Transformer (30s)"), ("reid_mobilenetv3_s7", "ReID MobileNetV3-small"), ("audio_conformer_s7", "audio event Conformer")]:
        if nm in res["models"]:
            mi = res["models"][nm]
            if mi.get("int8_dynamic_bytes"): cand.append((nm + "_int8_dynamic", mi["int8_dynamic_bytes"], label + " (dynamic int8)"))
            if mi.get("onnx_fp32_bytes"): cand.append((nm + "_fp32", mi["onnx_fp32_bytes"], label + " (fp32)"))
    order = ["frame_mlp80_int8_dynamic", "game_gru30_int8_dynamic", "reid_mobilenetv3_s7_int8_dynamic", "audio_conformer_s7_int8_dynamic", "game_transformer30_int8_dynamic", "frame_mlp80_fp32", "game_gru30_fp32", "reid_mobilenetv3_s7_fp32", "audio_conformer_s7_fp32", "game_transformer30_fp32"]
    cdict = {c[0]: c for c in cand}
    bundles = {"note": "artifact bundle sizes (not APK); v4 text submission adds ~0 MB; packs greedily include priority models while <= target MB"}
    for target in [5, 10, 25, 50]:
        chosen = []; tot = 0
        for k in order:
            if k in cdict and tot + cdict[k][1] <= target * 1024 * 1024: chosen.append({"name": k, "bytes": cdict[k][1], "desc": cdict[k][2]}); tot += cdict[k][1]
        bundles[f"{target}MB"] = {"total_bytes": tot, "total_mb": mbsz(tot), "within_budget": tot <= target * 1024 * 1024, "items": chosen}
    summaries = {"v4_text_submission": {"bytes": 0, "note": "pure Python stdlib rules; no weights"}, "artifact_sizes": {c[0]: c[1] for c in cand}}
    summaries["priority_order_used"] = order; bundles["available_artifacts"] = summaries
    res["bundles"] = bundles
except Exception as e:
    res["errors"]["bundles"] = repr(e)[:200]
res["fixtures"] = fixtures; sj("android_lightweight_s7.json", res)
# copy all android artifacts into tar.gz
try:
    with tarfile.open(OUT / "android_bundle.tar.gz", "w:gz") as tf: tf.add(AND, arcname="android")
except Exception as e: log("tar error " + repr(e))
log("ANDROID PHASE DONE models " + json.dumps({k: (v.get("onnx_fp32_bytes"), v.get("int8_dynamic_bytes")) for k, v in res["models"].items()}))
print("FINAL_ANDROID=" + json.dumps({"android_json": (OUT / "android_lightweight_s7.json").stat().st_size, "tar": (OUT / "android_bundle.tar.gz").stat().st_size if (OUT / "android_bundle.tar.gz").exists() else 0}))
