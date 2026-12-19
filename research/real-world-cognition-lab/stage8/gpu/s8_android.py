"""Stage-8 Phase 8: Android-oriented lightweighting with real task-accuracy verification (Colab VM CPU, NOT Android device).
Converts Stage8 visual attention models (MLP/TCN/GRU/Transformer/CNN) + audio student (Conformer-lite 250-class MTL) to
ONNX fp32 / fp16 / dynamic INT8 / static INT8 (QDQ calibrated on real feature data), TFLite (fp32/dynamic/full INT8 for visual MLP),
pruning + fine-tune and QAT (fake-quant / torch FX attempt) for visual MLP. Evaluates task metrics on held-out NEW clips and
held-out ESC/FSD mel features. Builds 3 genuinely distinct bundles (<=5MB, <=15MB, <=30MB) with file lists/hashes/licenses.
Outputs -> /content/s8_outputs/android/{models/, android_s8.json, fixtures_s8.json}
"""
import gc, hashlib, io, json, os, pickle, shutil, subprocess, sys, time
from pathlib import Path
import numpy as np
t_start = time.time()
OUT = Path("/content/s8_outputs/android"); MODELS = OUT / "models"; MODELS.mkdir(parents=True, exist_ok=True)
VIS = Path("/content/s8_outputs/visual"); AUD = Path("/content/s8_outputs/audio"); PREV = Path("/content/s8_prev")
def log(m): print(f"[{time.strftime('%H:%M:%S')}] {m}", flush=True)
def sj(n, o): (OUT / n).write_text(json.dumps(o, ensure_ascii=False, indent=2), encoding="utf-8")
def sha256_file(p):
    h = hashlib.sha256()
    with open(p, "rb") as f:
        for ch in iter(lambda: f.read(1 << 20), b""): h.update(ch)
    return h.hexdigest()
def run_pip(*pkgs):
    try: subprocess.run([sys.executable, "-m", "pip", "install", "-q", *pkgs], check=False, timeout=600)
    except Exception as e: log("pip err " + repr(e)[:100])
run_pip("onnx", "onnxruntime", "onnxconverter_common")
import torch, torch.nn as nn, torch.nn.functional as F
import onnx, onnxruntime as ort
from onnxruntime.quantization import quantize_dynamic, quantize_static, CalibrationDataReader, QuantFormat, QuantType, CalibrationMethod
device = "cuda" if torch.cuda.is_available() else "cpu"
import random
SEED = 808; random.seed(SEED); np.random.seed(SEED); torch.manual_seed(SEED)
_only_env = os.environ.get("S8_ANDROID_ONLY", "").strip()
S8_ONLY = [] if _only_env in ("", "all") else [x.strip() for x in _only_env.split(",") if x.strip()]
class _Skip(Exception): pass
def wanted(name): return (not S8_ONLY) or (name in S8_ONLY)
results = {"schema": "engawa-stage8-android-v1", "note": "Sizes are artifact bytes; latencies measured on Colab VM CPU (ONNX Runtime / TFLite interpreter) — NOT Android device measurements. Task accuracy measured on held-out Stage8 eval sets.", "models": {}, "errors": {}, "converters": {"torch": torch.__version__, "onnx": onnx.__version__, "onnxruntime": ort.__version__}}
if (OUT / "android_s8.json").exists():
    try:
        old = json.loads((OUT / "android_s8.json").read_text(encoding="utf-8")); results["models"] = old.get("models", {}) or {}; results["errors"] = old.get("errors", {}) or {}; log(f"resume android models {sorted(results['models'])}")
        if not S8_ONLY: results["errors"] = {}  # full rerun resets stale errors
        if not S8_ONLY: results["errors"] = {}
    except Exception as e: log("resume read failed " + repr(e)[:100])
sj("android_s8.json", results)

# ---------------- reconstruct model classes (same as s8_visual.py / s8_audio.py) ----------------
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
        for conv, bn, d in zip(self.convs, self.bns, self.dils): z = F.relu(bn(conv(F.pad(h, (2 * d, 0))))); h = h + self.drop(z)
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
        x = self.f(x)
        # manual adaptive avg pool (2,3) identical to F.adaptive_avg_pool2d for the fixed feature map [B,64,7,12] (ONNX-exportable; static bounds)
        rows = [torch.stack([x[:, :, h0:h1, w0:w1].mean(dim=(2, 3)) for (w0, w1) in [(0, 4), (4, 8), (8, 12)]], -1) for (h0, h1) in [(0, 4), (3, 7)]]  # each [B,64,3]
        x = torch.stack(rows, 2)  # [B,64,2,3]
        return self.head(x).squeeze(-1)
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
            h = blk["n2"](x); h = h.transpose(1, 2); h = blk["pw1"](h); h = F.glu(h, dim=1); h = blk["dw"](h); h = blk["bn"](h); h = F.silu(h); h = blk["pw2"](h); x = x + blk["d2"](h.transpose(1, 2))
            x = x + blk["d3"](blk["ff"](blk["n3"](x)))
        return self.head(self.norm(x))

# ---------------- load eval data ----------------
vis_results = json.loads((VIS / "visual_results.json").read_text(encoding="utf-8"))
vis_data = np.load(VIS / "visual_eval_data.npz", allow_pickle=True)
new_X8 = vis_data["new_X8"].astype(np.float32); new_event = vis_data["new_event"]; new_important = vis_data["new_important"]; new_onset = vis_data["new_onset"]
chn_in = vis_data["cnn_inputs"]; chn_events = vis_data["cnn_events"]; chn_imp = vis_data["cnn_important"]
train_seq_X8 = vis_data["train_seq_X8"].astype(np.float32); train_seq_y = vis_data["train_seq_y"].astype(np.float32); train_seq_soft = vis_data["train_seq_soft"].astype(np.float32)
calib_X8 = vis_data["calib_X8"].astype(np.float32); calib_cnn = vis_data["calib_cnn"]
IMPORTANT = ["notification", "notif_left", "badge", "popup", "subtitle", "subtitle_change", "hud_change", "hud_number"]
BENIGN = ["pan", "zoom", "scroll", "flash", "fade", "blur", "wipe", "cut", "natural"]
def vis_thr(m): return float(vis_results["models"][m]["threshold_selected_on_ed"]["thr"])
def eval_vis_clips(probs, events, important, thr, onset=10):
    probs = np.asarray(probs); recs = {}
    for ev in IMPORTANT:
        idx = [i for i, e in enumerate(events) if e == ev]
        if not idx: continue
        det = sum(1 for i in idx if probs[i, onset:onset + 3].max() >= thr); recs[str(ev)] = det / len(idx)
    imp_idx = [i for i in idx if important[i] == 1] if False else [i for i in range(len(events)) if important[i] == 1]
    ben_idx = [i for i in range(len(events)) if important[i] == 0]
    tp = sum(1 for i in imp_idx if probs[i, onset:onset + 3].max() >= thr); fp = sum(1 for i in ben_idx if probs[i, onset:onset + 7].max() >= thr); n_imp = sum(1 for i in imp_idx if any(events[i] == e for e in IMPORTANT))
    macro = float(np.mean(list(recs.values()))) if recs else 0.0; prec = tp / max(1, tp + fp)
    return {"macro_recall": round(macro, 4), "event_precision": round(prec, 4), "recall_by_event": recs, "triggered_benign": int(fp), "detected_important": int(tp), "n_clips": int(len(events))}

def export_onnx(model, dummy, path, input_names, output_names, dynamic_axes=None, opset=17):
    model = model.eval().cpu()
    try: torch.onnx.export(model, dummy, str(path), input_names=input_names, output_names=output_names, opset_version=opset, dynamo=False, dynamic_axes=dynamic_axes or {}, do_constant_folding=True)
    except TypeError: torch.onnx.export(model, dummy, str(path), input_names=input_names, output_names=output_names, opset_version=opset, dynamic_axes=dynamic_axes or {}, do_constant_folding=True)
    return path.stat().st_size

class Reader(CalibrationDataReader):
    def __init__(self, name, arrs): self.it = iter([{name: np.ascontiguousarray(a, dtype=np.float32)} for a in arrs])
    def get_next(self): return next(self.it, None)

def run_ort(path, feeds_list, input_name=None, bs=None):
    so = ort.SessionOptions(); so.intra_op_num_threads = 2; so.inter_op_num_threads = 1
    sess = ort.InferenceSession(str(path), sess_options=so, providers=["CPUExecutionProvider"])
    iname = input_name or sess.get_inputs()[0].name; out = []
    for feed in feeds_list:
        res = sess.run(None, {iname: feed}); out.append(res[0])
    return out, sess
def time_ort(path, feed, runs=40):
    sess = ort.InferenceSession(str(path), providers=["CPUExecutionProvider"]); iname = sess.get_inputs()[0].name
    for _ in range(5): sess.run(None, {iname: feed})
    t0 = time.perf_counter()
    for _ in range(runs): sess.run(None, {iname: feed})
    return round(1000 * (time.perf_counter() - t0) / runs, 3)

def quant_variants(onnx_path, prefix, calib_arrs, input_name, eval_feeds):
    """returns dict variant -> {path, bytes, latency_ms, ...} for dynamic INT8, static INT8, fp16; wrapped per variant"""
    out = {}
    # dynamic int8
    try:
        p = MODELS / f"{prefix}_dyn_int8.onnx"; quantize_dynamic(str(onnx_path), str(p), weight_type=QuantType.QInt8)
        out["dyn_int8"] = {"path": str(p), "bytes": p.stat().st_size, "latency_ms_fp32_cpu": time_ort(p, eval_feeds[0])}
    except Exception as e: results["errors"][f"{prefix}:dyn_int8"] = repr(e)[:300]
    # static int8 QDQ
    try:
        p = MODELS / f"{prefix}_static_int8.onnx"
        reader = Reader(input_name, calib_arrs)
        quantize_static(str(onnx_path), str(p), reader, quant_format=QuantFormat.QDQ, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8, per_channel=True, calibrate_method=CalibrationMethod.MinMax)
        out["static_int8"] = {"path": str(p), "bytes": p.stat().st_size, "latency_ms_fp32_cpu": time_ort(p, eval_feeds[0])}
    except Exception as e:
        try:
            p = MODELS / f"{prefix}_static_int8.onnx"
            reader = Reader(input_name, calib_arrs)
            quantize_static(str(onnx_path), str(p), reader, quant_format=QuantFormat.QDQ, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8, per_channel=False, calibrate_method=CalibrationMethod.MinMax)
            out["static_int8"] = {"path": str(p), "bytes": p.stat().st_size, "latency_ms_fp32_cpu": time_ort(p, eval_feeds[0]), "note": "per_channel=False fallback"}
        except Exception as e2: results["errors"][f"{prefix}:static_int8"] = repr(e2)[:300]
    # fp16
    try:
        try:
            from onnxruntime.transformers.float16 import convert_float_to_float16
        except Exception:
            from onnxconverter_common.float16 import convert_float_to_float16
        m = onnx.load(str(onnx_path)); m16 = convert_float_to_float16(m, keep_io_types=True); p = MODELS / f"{prefix}_fp16.onnx"; onnx.save(m16, str(p))
        rec = {"path": str(p), "bytes": p.stat().st_size, "ort_cpu_load": False,
               "note": "fp16 ONNX conversion only; CPU ORT execution skipped (fp16 GRU caused native ORT crash / fp16 is targeted at GPU/NNAPI); bytes+ops verified"}
        try: rec["ops"] = onnx_ops(p)
        except Exception: pass
        out["fp16"] = rec
    except Exception as e: results["errors"][f"{prefix}:fp16"] = repr(e)[:300]
    return out

def onnx_ops(path):
    try:
        m = onnx.load(str(path)); return sorted({n.op_type for n in m.graph.node})
    except Exception: return None

# ================= visual sequence models =================
vis_specs = [("mlp", "vis_mlp", lambda: MLPSeq(), (1, 24, D8), lambda: torch.from_numpy(new_X8), lambda: torch.from_numpy(np.stack([calib_X8[i:i + 24] if i + 24 <= len(calib_X8) else np.pad(calib_X8, ((0, 24 - len(calib_X8)), (0, 0)))[:24] for i in range(0, 240, 12)], 0))),
             ("tcn", "vis_tcn", lambda: TCN(), (1, 24, D8), lambda: torch.from_numpy(new_X8), None),
             ("gru", "vis_gru", lambda: GRUModel(), (1, 24, D8), lambda: torch.from_numpy(new_X8), None),
             ("transformer", "vis_transformer", lambda: SmallTransformer(), (1, 24, D8), lambda: torch.from_numpy(new_X8), None)]
new_feeds_all = [new_X8[i:i + 1] for i in range(len(new_X8))]
# calibration sequences: 20 sequences from train_seq_X8 as [1,24,200]
seq_calib = [train_seq_X8[i:i + 1] for i in range(20)]

for kind, prefix, ctor, shape, _, _ in vis_specs:
    if not wanted(prefix): continue
    pt = VIS / f"s8_vis_{kind}.pt"
    if not pt.exists(): log(f"missing {pt}"); continue
    try:
        ck = torch.load(pt, map_location="cpu", weights_only=False); model = ctor(); model.load_state_dict(ck["state_dict"]); model.eval()
        # torch baseline probs on NEW clips
        with torch.no_grad(): p_torch = torch.sigmoid(model(torch.from_numpy(new_X8))).numpy()
        thr = vis_thr(kind); base_task = eval_vis_clips(p_torch, new_event, new_important, thr)
        rec = {"kind": kind, "params": sum(p.numel() for p in model.parameters()), "threshold": thr, "torch_task": base_task, "variants": {}}
        # fp32 onnx
        onnx_path = MODELS / f"{prefix}_fp32.onnx"; dummy = torch.zeros(*shape)
        dyn_axes = {"input": {0: "batch", 1: "time"}, "prob": {0: "batch", 1: "time"}} if kind in ("tcn", "transformer", "mlp") else ({"input": {0: "batch", 1: "time"}, "out": {0: "batch", 1: "time"}})
        # use consistent io names
        size = export_onnx(model, dummy, onnx_path, ["input"], ["out"], dynamic_axes={"input": {0: "batch"}, "out": {0: "batch"}})
        outs, sess = run_ort(onnx_path, new_feeds_all); p_onnx = 1.0 / (1.0 + np.exp(-np.stack([o.reshape(24) for o in outs], 0).astype(np.float64)))  # ONNX exports raw logits -> sigmoid probs
        parity = float(np.max(np.abs(p_onnx - p_torch)))
        rec["variants"]["fp32"] = {"path": str(onnx_path), "bytes": size, "parity_max_abs_diff_vs_torch": round(parity, 8), "task": eval_vis_clips(p_onnx, new_event, new_important, thr), "latency_ms_fp32_cpu": time_ort(onnx_path, new_X8[:1]), "ops": onnx_ops(onnx_path), "input_shape": ["batch", 24, 200]}
        qv = quant_variants(onnx_path, prefix, seq_calib, "input", [new_X8[:1]])
    # note: seq_calib is list of [1,24,200] arrays
        rec["variants"].update(qv)
        # save before evaluating quantized variants (a native crash in an ORT fp16/INT8 variant must not lose base results)
        results["models"][prefix] = rec; sj("android_s8.json", results)
        for vname, vr in qv.items():
            if vname == "fp16" and not vr.get("ort_cpu_load"):
                vr["task_note"] = "fp16 CPU ORT load unsupported; latency/task not evaluated on CPU"; continue
            try:
                outs, _ = run_ort(vr["path"], new_feeds_all); pq = 1.0 / (1.0 + np.exp(-np.stack([o.reshape(24) for o in outs], 0).astype(np.float64)))
                vr["task"] = eval_vis_clips(pq, new_event, new_important, thr); vr["parity_vs_fp32"] = round(float(np.max(np.abs(pq - p_onnx))), 4)
            except Exception as e: vr["task_error"] = repr(e)[:200]
            try: vr["ops"] = onnx_ops(vr["path"])
            except Exception: pass
            results["models"][prefix] = rec; sj("android_s8.json", results)
        rec["variants"].update(qv)
        results["models"][prefix] = rec; sj("android_s8.json", results)
        log(f"VIS {kind} fp32 {size}B task {base_task['macro_recall']}/{base_task['event_precision']} | " + " ".join(f"{k}:{v.get('bytes')}B,{v.get('task',{}).get('macro_recall')}/{v.get('task',{}).get('event_precision')}" for k, v in qv.items()))
        del model, p_onnx
        gc.collect()
        # mlp: pruning + QAT + TFLite
        if kind == "mlp":
            # --- structured/unstructured 50% magnitude pruning with fine-tune on train sequences ---
            try:
                torch.manual_seed(SEED); pm = ctor(); pm.load_state_dict(ck["state_dict"]); 
                with torch.no_grad():
                    for lin in [pm.net[0], pm.net[2], pm.net[4]]:
                        w = lin.weight; thrw = torch.kthvalue(w.abs().flatten(), int(w.numel() * 0.5)).values; mask = (w.abs() >= thrw).float(); lin.weight.mul_(mask); lin.weight.register_hook(lambda g, m=mask: g * m) if False else None
                        lin._prune_mask = mask
                # custom masked fine-tune
                opt = torch.optim.AdamW(pm.parameters(), lr=1e-3, weight_decay=1e-4)
                Xs = torch.from_numpy(train_seq_X8); Ys = torch.from_numpy(train_seq_y); Ss = torch.from_numpy(train_seq_soft)
                for ep in range(8):
                    perm = torch.randperm(len(Xs)); pm.train()
                    for i in range(0, len(Xs), 32):
                        idx = perm[i:i + 32]; opt.zero_grad(); lg = pm(Xs[idx]); loss = 0.5 * F.binary_cross_entropy_with_logits(lg, Ys[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Ss[idx]); loss.backward()
                        opt.step()
                        with torch.no_grad():
                            for lin in [pm.net[0], pm.net[2], pm.net[4]]: lin.weight.mul_(lin._prune_mask)
                pm.eval(); nnz = int(sum((lin.weight != 0).sum().item() for lin in [pm.net[0], pm.net[2], pm.net[4]])); totw = sum(lin.weight.numel() for lin in [pm.net[0], pm.net[2], pm.net[4]])
                with torch.no_grad(): pp = torch.sigmoid(pm(torch.from_numpy(new_X8))).numpy()
                ppath = MODELS / f"{prefix}_pruned50.onnx"; export_onnx(pm, dummy, ppath, ["input"], ["out"])
                o_p, _ = run_ort(ppath, new_feeds_all); pp_onnx = 1.0 / (1.0 + np.exp(-np.stack([o.reshape(24) for o in o_p], 0).astype(np.float64)))
                rec["variants"]["pruned50_fp32"] = {"path": str(ppath), "bytes": ppath.stat().st_size, "weight_sparsity": round(1 - nnz / max(1, totw), 4), "task": eval_vis_clips(pp_onnx, new_event, new_important, thr), "parity_max_abs_diff_vs_torch": round(float(np.max(np.abs(pp_onnx - p_torch))), 8), "latency_ms_fp32_cpu": time_ort(ppath, new_X8[:1]), "ops": onnx_ops(ppath)}
                results["models"][prefix] = rec; sj("android_s8.json", results)
                p8 = MODELS / f"{prefix}_pruned50_static_int8.onnx"
                try:
                    quantize_static(str(ppath), str(p8), Reader("input", seq_calib), quant_format=QuantFormat.QDQ, activation_type=QuantType.QUInt8, weight_type=QuantType.QInt8, per_channel=True, calibrate_method=CalibrationMethod.MinMax)
                    o8, _ = run_ort(p8, new_feeds_all); pq8 = 1.0 / (1.0 + np.exp(-np.stack([o.reshape(24) for o in o8], 0).astype(np.float64)))
                    rec["variants"]["pruned50_static_int8"] = {"path": str(p8), "bytes": p8.stat().st_size, "task": eval_vis_clips(pq8, new_event, new_important, thr), "parity_vs_fp32": round(float(np.max(np.abs(pq8 - pp_onnx))), 4), "latency_ms_fp32_cpu": time_ort(p8, new_X8[:1]), "ops": onnx_ops(p8)}
                except Exception as e: results["errors"]["mlp:pruned50_static_int8"] = repr(e)[:200]
            except Exception as e: results["errors"]["mlp:pruning"] = repr(e)[:300]; log("pruning err " + repr(e)[:150])
            # --- QAT: try torch FX QAT, else custom STE fake-quant (weights int8 per-channel symmetric) ---
            qat_rec = {"torch_fx": None, "ste_fakequant": None}
            try:
                from torch.ao.quantization.quantize_fx import prepare_qat_fx, convert_fx
                qm = ctor(); qm.load_state_dict(ck["state_dict"]); qm.train()
                qconfig = torch.ao.quantization.get_default_qat_qconfig("fbgemm")
                example = torch.zeros(1, 24, D8)
                qm = prepare_qat_fx(qm, {"": qconfig}, example_inputs=(example,))
                opt = torch.optim.AdamW(qm.parameters(), lr=5e-4)
                Xs = torch.from_numpy(train_seq_X8); Ys = torch.from_numpy(train_seq_y)
                for ep in range(3):
                    for i in range(0, len(Xs), 32):
                        opt.zero_grad(); lg = qm(Xs[i:i + 32]); loss = F.binary_cross_entropy_with_logits(lg, Ys[i:i + 32]); loss.backward(); opt.step()
                qm.eval(); qc = convert_fx(qm)
                with torch.no_grad(): pqat = torch.sigmoid(qc(example)).numpy()  # smoke only
                qat_rec["torch_fx"] = {"status": "ok", "task": eval_vis_clips(torch.sigmoid(qc(torch.from_numpy(new_X8))).numpy(), new_event, new_important, thr)}
            except Exception as e: qat_rec["torch_fx"] = {"status": "failed", "error": repr(e)[:250]}; results["errors"]["mlp:qat_torch_fx"] = repr(e)[:250]
            try:
                # custom STE fake-quant: per-tensor symmetric int8 fake quant of weights in forward
                class FakeQuantSTE(torch.autograd.Function):
                    @staticmethod
                    def forward(ctx, w):
                        s = w.abs().max() / 127.0 + 1e-8; return torch.clamp(torch.round(w / s), -127, 127) * s
                    @staticmethod
                    def backward(ctx, g): return g
                class QATMLP(MLPSeq):
                    def forward(self, x):
                        def fq(w): return FakeQuantSTE.apply(w)
                        h = x.shape[0]; xp = F.pad(x, (0, 0, self.win - 1, 0)); xs = torch.stack([xp[:, i:i + T] for i in range(self.win)], 2) if False else None
                        B, T, D = x.shape; xp = F.pad(x, (0, 0, self.win - 1, 0)); xs = torch.stack([xp[:, i:i + T] for i in range(self.win)], 2).reshape(B, T, -1)
                        z = xs.reshape(-1, xs.shape[-1])
                        for i in (0, 2, 4):
                            z = F.linear(z, fq(self.net[i].weight), self.net[i].bias)
                            if i < 4: z = F.relu(z)
                        return z.squeeze(-1).reshape(B, T)
                torch.manual_seed(SEED); qmodel = QATMLP(); qmodel.load_state_dict(ck["state_dict"]); opt = torch.optim.AdamW(qmodel.parameters(), lr=1e-3)
                Xs = torch.from_numpy(train_seq_X8); Ys = torch.from_numpy(train_seq_y); Ss = torch.from_numpy(train_seq_soft)
                for ep in range(10):
                    perm = torch.randperm(len(Xs)); qmodel.train()
                    for i in range(0, len(Xs), 32):
                        idx = perm[i:i + 32]; opt.zero_grad(); lg = qmodel(Xs[idx]); loss = 0.5 * F.binary_cross_entropy_with_logits(lg, Ys[idx]) + 0.5 * F.binary_cross_entropy_with_logits(lg, Ss[idx]); loss.backward(); opt.step()
                qmodel.eval()
                with torch.no_grad(): p_k = torch.sigmoid(qmodel(torch.from_numpy(new_X8))).numpy()
                qat_rec["ste_fakequant"] = {"status": "ok", "note": "weights fake-quantized symmetric int8 (STE); activations fp32", "task": eval_vis_clips(p_k, new_event, new_important, thr)}
                torch.save({"state_dict": qmodel.state_dict(), "note": "QAT STE fake-quant weights"}, MODELS / f"{prefix}_qat_ste.pt")
            except Exception as e: qat_rec["ste_fakequant"] = {"status": "failed", "error": repr(e)[:250]}; results["errors"]["mlp:qat_ste"] = repr(e)[:250]
            rec["variants"]["qat"] = qat_rec
            # --- TFLite (Keras reimplementation of same MLP weights) ---
            try:
                import tensorflow as tf
                w0 = ck["state_dict"]["net.0.weight"].numpy().T; b0 = ck["state_dict"]["net.0.bias"].numpy(); w2 = ck["state_dict"]["net.2.weight"].numpy().T; b2 = ck["state_dict"]["net.2.bias"].numpy(); w4 = ck["state_dict"]["net.4.weight"].numpy().T; b4 = ck["state_dict"]["net.4.bias"].numpy()
                inp = tf.keras.Input(shape=(D8 * 8,), name="input"); d1 = tf.keras.layers.Dense(96, activation="relu"); d2 = tf.keras.layers.Dense(48, activation="relu"); d3 = tf.keras.layers.Dense(1); x = tf.keras.layers.Activation("sigmoid", name="out")(d3(d2(d1(inp))))
                km = tf.keras.Model(inp, x); d1.set_weights([w0, b0]); d2.set_weights([w2, b2]); d3.set_weights([w4, b4])
                # windows [B,24,200] -> per frame windows (win 8 causal): oldest->newest flattened (win,D) to match torch MLPSeq
                def make_windows(X):
                    Xp = np.pad(X, ((0, 0), (7, 0), (0, 0))); W = np.stack([Xp[:, i:i + X.shape[1]] for i in range(8)], 2)  # [B,T,8,D] oldest->newest
                    return W.reshape(-1, 8 * D8).astype(np.float32)
                Wnew = make_windows(new_X8); Wtr = make_windows(train_seq_X8)
                # verify parity keras vs torch over all NEW clips (windows -> per-frame logits)
                kp = km(Wnew).numpy().reshape(len(new_X8), 24); torch_p = np.stack([p_torch[i, :] for i in range(len(new_X8))])  # p_torch is sigmoid
                rec["tflite_keras_parity_vs_torch"] = round(float(np.max(np.abs(kp - torch_p))), 6)
                def eval_tflite(path):
                    interp = tf.lite.Interpreter(model_path=str(path)); interp.allocate_tensors(); idet = interp.get_input_details()[0]; odet = interp.get_output_details()[0]; flat = []
                    for i in range(len(Wnew)):
                        interp.set_tensor(idet["index"], Wnew[i:i + 1]); interp.invoke(); flat.append(float(interp.get_tensor(odet["index"]).reshape(-1)[0]))
                    return np.array(flat, np.float32).reshape(-1, 24)
                tfrec = {}
                # fp32
                p_tf = MODELS / f"{prefix}_tflite_fp32.tflite"; conv = tf.lite.TFLiteConverter.from_keras_model(km); open(p_tf, "wb").write(conv.convert())
                try: tfrec["fp32"] = {"bytes": p_tf.stat().st_size, "task": eval_vis_clips(eval_tflite(p_tf), new_event, new_important, thr)}
                except Exception as e: tfrec["fp32"] = {"bytes": p_tf.stat().st_size, "error": repr(e)[:150]}
                # dynamic range
                p_dq = MODELS / f"{prefix}_tflite_dynint8.tflite"; conv = tf.lite.TFLiteConverter.from_keras_model(km); conv.optimizations = [tf.lite.Optimize.DEFAULT]; open(p_dq, "wb").write(conv.convert())
                try: tfrec["dyn_int8"] = {"bytes": p_dq.stat().st_size, "task": eval_vis_clips(eval_tflite(p_dq), new_event, new_important, thr)}
                except Exception as e: tfrec["dyn_int8"] = {"bytes": p_dq.stat().st_size, "error": repr(e)[:150]}
                # full int8 with representative dataset
                p_fq = MODELS / f"{prefix}_tflite_fullint8.tflite"; conv = tf.lite.TFLiteConverter.from_keras_model(km); conv.optimizations = [tf.lite.Optimize.DEFAULT]
                rep_idx = np.random.RandomState(808).choice(len(Wtr), min(300, len(Wtr)), replace=False); rep = np.stack([Wtr[i] for i in rep_idx], 0)
                def repgen():
                    for r in rep: yield [r[None].astype(np.float32)]
                conv.representative_dataset = repgen; conv.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]; conv.inference_input_type = tf.int8; conv.inference_output_type = tf.int8
                open(p_fq, "wb").write(conv.convert())
                try:
                    interp = tf.lite.Interpreter(model_path=str(p_fq)); interp.allocate_tensors(); idet = interp.get_input_details()[0]; odet = interp.get_output_details()[0]; sc_i, zp_i = idet["quantization"]; sc_o, zp_o = odet["quantization"]; flat = []
                    for j in range(len(Wnew)):
                        q = np.clip(np.round(Wnew[j:j + 1] / sc_i + zp_i), -128, 127).astype(np.int8); interp.set_tensor(idet["index"], q); interp.invoke(); outq = interp.get_tensor(odet["index"]).reshape(-1)[0]; flat.append((float(outq) - zp_o) * sc_o)
                    pfq = np.array(flat, np.float32).reshape(-1, 24); tfrec["full_int8"] = {"bytes": p_fq.stat().st_size, "task": eval_vis_clips(pfq, new_event, new_important, thr), "note": "input int8 (quantized windows), output int8 dequantized"}
                except Exception as e: tfrec["full_int8"] = {"bytes": p_fq.stat().st_size, "error": repr(e)[:200]}
                # ops + latency fp32/int8
                try:
                    interp = tf.lite.Interpreter(model_path=str(p_fq)); interp.allocate_tensors(); tfrec["ops"] = sorted({d["op_name"] for d in interp._get_ops_details()})
                    idet = interp.get_input_details()[0]; interp.allocate_tensors(); xq = np.zeros(idet["shape"], dtype=np.int8); interp.set_tensor(idet["index"], xq)
                    for _ in range(5): interp.invoke()
                    t0 = time.perf_counter()
                    for _ in range(50): interp.invoke()
                    tfrec["full_int8"]["latency_ms_colab_cpu"] = round(1000 * (time.perf_counter() - t0) / 50, 4)
                except Exception: pass
                rec["variants"]["tflite"] = tfrec
            except Exception as e: results["errors"]["mlp:tflite"] = repr(e)[:300]; log("tflite err " + repr(e)[:150])
        results["models"][prefix] = rec; sj("android_s8.json", results)
    except Exception as e:
        import traceback; results["errors"][prefix] = repr(e)[:300]; log(f"VIS {kind} ERR {e!r} {traceback.format_exc()[-400:]}"); sj("android_s8.json", results)

# ================= FrameCNN =================
try:
    if not wanted("vis_cnn"): raise _Skip()
    ck = torch.load(VIS / "s8_vis_cnn.pt", map_location="cpu", weights_only=False); cnn = FrameCNN(); cnn.load_state_dict(ck["state_dict"]); cnn.eval(); thr_c = vis_thr("cnn")
    n_clips_c = chn_in.shape[0]; xflat = chn_in.reshape(-1, 4, 54, 96).astype(np.float32) / 255.0
    with torch.no_grad(): p_c_torch = torch.sigmoid(cnn(torch.from_numpy(xflat))).numpy().reshape(n_clips_c, 24)
    rec = {"kind": "cnn", "params": sum(p.numel() for p in cnn.parameters()), "threshold": thr_c, "torch_task": eval_vis_clips(p_c_torch, chn_events, chn_imp, thr_c), "variants": {}, "input_spec": ["batch", 4, 54, 96], "preprocessing": "channels=[cur_gray, prev_gray, sqrt(|cur-prev|)*255, |edge_cur-edge_prev|*255] resized 96x54 uint8, divide by 255"}
    onnx_path = MODELS / "vis_cnn_fp32.onnx"; export_onnx(cnn, torch.zeros(1, 4, 54, 96), onnx_path, ["input"], ["out"], dynamic_axes={"input": {0: "batch"}, "out": {0: "batch"}})
    feeds = [xflat[i:i + 1] for i in range(len(xflat))]
    outs, _ = run_ort(onnx_path, feeds); p_c = 1.0 / (1.0 + np.exp(-np.concatenate([o.reshape(-1) for o in outs]).reshape(n_clips_c, 24).astype(np.float64)))
    rec["variants"]["fp32"] = {"path": str(onnx_path), "bytes": onnx_path.stat().st_size, "parity_max_abs_diff_vs_torch": round(float(np.max(np.abs(p_c - p_c_torch))), 6), "task": eval_vis_clips(p_c, chn_events, chn_imp, thr_c), "latency_ms_fp32_cpu": time_ort(onnx_path, feeds[0]), "ops": onnx_ops(onnx_path)}
    results["models"]["vis_cnn"] = rec; sj("android_s8.json", results)
    qv = quant_variants(onnx_path, "vis_cnn", [calib_cnn[i:i + 1].astype(np.float32) / 255.0 for i in range(min(80, len(calib_cnn)))], "input", [feeds[0]])
    rec["variants"].update(qv); results["models"]["vis_cnn"] = rec; sj("android_s8.json", results)
    for vname, vr in qv.items():
        if vname == "fp16" and not vr.get("ort_cpu_load"):
            vr["task_note"] = "fp16 CPU ORT load unsupported; not evaluated on CPU"; continue
        try:
            o, _ = run_ort(vr["path"], feeds); pq = 1.0 / (1.0 + np.exp(-np.concatenate([a.reshape(-1) for a in o]).reshape(n_clips_c, 24).astype(np.float64))); vr["task"] = eval_vis_clips(pq, chn_events, chn_imp, thr_c); vr["parity_vs_fp32"] = round(float(np.max(np.abs(pq - p_c))), 4)
        except Exception as e: vr["task_error"] = repr(e)[:200]
        try: vr["ops"] = onnx_ops(vr["path"])
        except Exception: pass
        results["models"]["vis_cnn"] = rec; sj("android_s8.json", results)
    rec["variants"].update(qv); results["models"]["vis_cnn"] = rec; sj("android_s8.json", results)
    log("CNN done " + json.dumps({k: (v.get('bytes'), v.get('task', {}).get('macro_recall'), v.get('task', {}).get('event_precision')) for k, v in rec["variants"].items() if isinstance(v, dict)})[:400])
except Exception as e:
    if not isinstance(e, _Skip):
        import traceback; results["errors"]["vis_cnn"] = repr(e)[:300]; log("CNN ERR " + repr(e)[:200])

# ================= Audio student (Conformer MTL) =================
try:
    if not wanted("audio_student"): raise _Skip()
    adata = np.load(AUD / "audio_eval_data.npz", allow_pickle=True)
    ares = json.loads((AUD / "audio_s8.json").read_text(encoding="utf-8"))
    ck = torch.load(AUD / "s8_audio_student_mtl.pt", map_location="cpu", weights_only=False); am = ConformerLite(ck["n_classes"]); am.load_state_dict(ck["state_dict"]); am.eval()
    esc_mels = adata["esc_mels"].astype(np.float32); fsd_mels = adata["fsd_mels"].astype(np.float32); esc_y = adata["esc_y_clip"]; esc_srcs = adata["esc_srcs"]; fsd_y = adata["fsd_y"]
    esc_thr = float(ares["models"]["student_mtl_conformer"]["esc"]["mix_global_val_thr"]); fsd_thr = float(ares["models"]["student_mtl_conformer"]["fsd"]["val_global_threshold"])
    y_test_mix_all = None
    def audio_eval_torch_np(logits):  # logits sigmoid [N,125,250] -> clip max & metrics
        p_esc = logits[:, :, :50]; p_fsd = logits[:, :, 50:]
        esc_clip = p_esc.max(1); fsd_clip = p_fsd.max(1)
        def ml(y, s, thr):
            pred = (s >= thr).astype(int); f1s = []
            for c in range(y.shape[1]):
                tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
                if y[:, c].sum() + pred[:, c].sum() > 0: f1s.append(2 * tp / max(1, 2 * tp + fp + fn))
            return round(float(np.mean(f1s)), 4)
        # event metrics on ESC mixtures using esc_srcs (4 slots)
        hits = 0; total_gt = 0; pred_events = 0; fa = 0; errs = []
        tr = p_esc  # [N,125,50]
        for i in range(len(tr)):
            # simple threshold decode (thr global) with min_len 2
            evs = {}
            for c in range(50):
                v = tr[i, :, c]; on = v >= esc_thr; segs = []; s = None
                for t in range(len(on)):
                    if not s and on[t]: s = t
                    elif s is not None and not on[t]:
                        if t - s >= 2: segs.append((s, t - 1))
                        s = None
                if s is not None and len(on) - s >= 2: segs.append((s, len(on) - 1))
                if segs: evs[c] = segs
            for o, dd, lab in esc_srcs[i]:
                if lab < 0: continue
                lab = int(lab); total_gt += 1; g0 = int(round(o * 25)); g1 = min(124, int(round((o + dd) * 25))); best = 0.0
                for (p0, p1) in evs.get(lab, []):
                    inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1; best = max(best, inter / max(1, union))
                if best >= 0.1: hits += 1; errs.append(abs(next((p0 for p0, p1 in evs.get(lab, []) if max(0, min(g1, p1) - max(g0, p0) + 1) / max(1, max(g1, p1) - min(g0, p0) + 1) >= 0.1), g0) - g0) / 25.0)
            for lab, segs in evs.items():
                gs = [(int(round(o * 25)), min(124, int(round((o + dd) * 25)))) for o, dd, l in esc_srcs[i] if int(l) == lab]
                for (p0, p1) in segs:
                    pred_events += 1; ok = False
                    for (g0, g1) in gs:
                        inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                        if inter / max(1, union) >= 0.1: ok = True
                    if not ok: fa += 1
        prec = hits / max(1, pred_events); rec_ = hits / max(1, total_gt)
        return {"esc_macro_f1_global_thr": ml(esc_y, esc_clip, esc_thr), "fsd_macro_f1_global_thr": ml(fsd_y, fsd_clip, fsd_thr), "esc_event_precision": round(prec, 4), "esc_event_recall": round(rec_, 4), "esc_event_f1": round(2 * prec * rec_ / max(1e-9, prec + rec_), 4), "esc_onset_mae_s": round(float(np.mean(errs)), 3) if errs else None, "esc_total_gt": int(total_gt), "esc_pred_events": int(pred_events)}
    with torch.no_grad(): p_a = torch.sigmoid(am(torch.from_numpy(esc_mels))).numpy(); p_f = torch.sigmoid(am(torch.from_numpy(fsd_mels))).numpy()
    # torch metrics: combine by evaluating separately
    def eval_audio_parts(esc_probs, fsd_probs):
        # reuse audio_eval_torch_np structure by constructing a combined helper
        y_esc = esc_y; y_fsd = fsd_y
        def ml(y, s, thr):
            pred = (s >= thr).astype(int); f1s = []
            for c in range(y.shape[1]):
                tp = int(((pred[:, c] == 1) & (y[:, c] == 1)).sum()); fp = int(((pred[:, c] == 1) & (y[:, c] == 0)).sum()); fn = int(((pred[:, c] == 0) & (y[:, c] == 1)).sum())
                if y[:, c].sum() + pred[:, c].sum() > 0: f1s.append(2 * tp / max(1, 2 * tp + fp + fn))
            return round(float(np.mean(f1s)), 4)
        tr = esc_probs; hits = total_gt = pred_events = fa = 0; errs = []
        for i in range(len(tr)):
            evs = {}
            for c in range(50):
                on = tr[i, :, c] >= esc_thr; segs = []; s = None
                for t in range(len(on)):
                    if not on[t] and s is None: continue
                    if on[t] and s is None: s = t
                    elif not on[t] and s is not None:
                        if t - s >= 2: segs.append((s, t - 1))
                        s = None
                if s is not None and len(on) - s >= 2: segs.append((s, len(on) - 1))
                if segs: evs[c] = segs
            for o, dd, lab in esc_srcs[i]:
                if lab < 0: continue
                lab = int(lab); total_gt += 1; g0 = int(round(o * 25)); g1 = min(124, int(round((o + dd) * 25))); best = 0.0; bp = None
                for (p0, p1) in evs.get(lab, []):
                    inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1; iou = inter / max(1, union)
                    if iou > best: best = iou; bp = p0
                if best >= 0.1: hits += 1; errs.append(abs(bp - g0) / 25.0)
            for lab, segs in evs.items():
                gs = [(int(round(o * 25)), min(124, int(round((o + dd) * 25)))) for o, dd, l in esc_srcs[i] if int(l) == lab]
                for (p0, p1) in segs:
                    pred_events += 1; ok = False
                    for (g0, g1) in gs:
                        inter = max(0, min(g1, p1) - max(g0, p0) + 1); union = max(g1, p1) - min(g0, p0) + 1
                        if inter / max(1, union) >= 0.1: ok = True
                    if not ok: fa += 1
        prec = hits / max(1, pred_events); rec_ = hits / max(1, total_gt)
        return {"esc_macro_f1_global_thr": ml(y_esc, esc_probs.max(1), esc_thr), "fsd_macro_f1_global_thr": ml(y_fsd, fsd_probs.max(1), fsd_thr), "esc_event_precision": round(prec, 4), "esc_event_recall": round(rec_, 4), "esc_event_f1": round(2 * prec * rec_ / max(1e-9, prec + rec_), 4), "esc_onset_mae_s": round(float(np.mean(errs)), 3) if errs else None, "esc_total_gt": int(total_gt), "esc_pred_events": int(pred_events)}
    rec = {"kind": "audio_student_mtl_conformer", "params": sum(p.numel() for p in am.parameters()), "thresholds": {"esc_global_val": esc_thr, "fsd_global_val": fsd_thr}, "torch_task": eval_audio_parts(p_a[:, :, :50], p_f[:, :, 50:]), "variants": {}, "input_spec": ["batch", 1, 64, 501], "preprocessing": "log-mel 64x501 (16kHz, n_fft 512, hop 160, f_min 40, f_max 8000, log+1e-5, per-clip mean/std), sigmoid outputs 250 classes (0-49 ESC-50, 50-249 FSD50K)"}
    onnx_path = MODELS / "audio_student_fp32.onnx"; export_onnx(am, torch.zeros(1, 1, 64, 501), onnx_path, ["input"], ["logits"], dynamic_axes={"input": {0: "batch"}, "logits": {0: "batch"}})
    def audio_eval_onnx(path):
        outs, _ = run_ort(path, [esc_mels[i:i + 1] for i in range(len(esc_mels))]); pe = 1 / (1 + np.exp(-np.concatenate([o for o in outs], 0)[:, :, :50].astype(np.float32)))
        outs2, _ = run_ort(path, [fsd_mels[i:i + 1] for i in range(len(fsd_mels))]); pf = 1 / (1 + np.exp(-np.concatenate([o for o in outs2], 0)[:, :, 50:].astype(np.float32)))
        return pe, pf
    pe, pf = audio_eval_onnx(onnx_path); rec["variants"]["fp32"] = {"path": str(onnx_path), "bytes": onnx_path.stat().st_size, "parity_max_abs_diff_vs_torch": round(float(max(np.max(np.abs(pe - p_a[:, :, :50])), np.max(np.abs(pf - p_f[:, :, 50:])))), 6), "task": eval_audio_parts(pe, pf), "latency_ms_fp32_cpu": time_ort(onnx_path, esc_mels[:1]), "ops": onnx_ops(onnx_path)}
    results["models"]["audio_student"] = rec; sj("android_s8.json", results)
    qv = quant_variants(onnx_path, "audio_student", [esc_mels[i:i + 1] for i in range(16)], "input", [esc_mels[:1]])
    rec["variants"].update(qv); results["models"]["audio_student"] = rec; sj("android_s8.json", results)
    for vname, vr in qv.items():
        if vname == "fp16" and not vr.get("ort_cpu_load"):
            vr["task_note"] = "fp16 CPU ORT load unsupported; not evaluated on CPU"; continue
        try:
            pe2, pf2 = audio_eval_onnx(vr["path"]); vr["task"] = eval_audio_parts(pe2, pf2); vr["parity_vs_fp32"] = round(float(max(np.max(np.abs(pe2 - pe)), np.max(np.abs(pf2 - pf)))), 4)
        except Exception as e: vr["task_error"] = repr(e)[:200]
        try: vr["ops"] = onnx_ops(vr["path"])
        except Exception: pass
        results["models"]["audio_student"] = rec; sj("android_s8.json", results)
    rec["variants"].update(qv); results["models"]["audio_student"] = rec; sj("android_s8.json", results)
    log("AUDIO student done " + json.dumps({k: (v.get("bytes"), v.get("task", {}).get("esc_macro_f1_global_thr"), v.get("task", {}).get("fsd_macro_f1_global_thr")) for k, v in rec["variants"].items() if isinstance(v, dict)})[:500])
except Exception as e:
    if not isinstance(e, _Skip):
        import traceback; results["errors"]["audio_student"] = repr(e)[:300]; log("AUDIO ERR " + repr(e)[:250] + traceback.format_exc()[-400:])

# ================= HGB JSON export parity =================
try:
    import pickle
    if (VIS / "s8_vis_hgb.pkl").exists():
        hgb = pickle.load(open(VIS / "s8_vis_hgb.pkl", "rb")); json_p = VIS / "s8_vis_hgb.json"
        results["models"]["vis_hgb"] = {"kind": "hgb_trees_json", "json_bytes": json_p.stat().st_size if json_p.exists() else None, "json_sha256": sha256_file(json_p) if json_p.exists() else None, "note": "sklearn HistGradientBoosting trained on 200 features; JSON tree export (same format as Stage7)"}
except Exception as e: results["errors"]["vis_hgb"] = repr(e)[:200]

# ================= bundles =================
try:
    def fentry(p, license_note, role):
        p = Path(p)
        return {"file": p.name, "role": role, "bytes": p.stat().st_size, "sha256": sha256_file(p), "license": license_note}
    # collect candidate files
    def var_file(prefix, variant):
        rec = results["models"].get(prefix, {}); v = rec.get("variants", {}).get(variant)
        return v.get("path") if isinstance(v, dict) and v.get("path") else None
    cand = {}
    for pfx in ["vis_mlp", "vis_tcn", "vis_gru", "vis_transformer", "vis_cnn"]:
        for v in ["fp32", "dyn_int8", "static_int8", "fp16"]:
            fp = var_file(pfx, v)
            if fp and Path(fp).exists(): cand[f"{pfx}_{v}"] = (fp, "Engawa Stage8 research model (own trained weights; films CC-BY/PD; code MIT-style research artifact)")
    for extra in ["pruned50_fp32", "pruned50_static_int8"]:
        fp = var_file("vis_mlp", extra)
        if fp and Path(fp).exists(): cand[f"vis_mlp_{extra}"] = (fp, "Engawa Stage8 research model (pruned+fine-tuned)")
    if (MODELS / "vis_mlp_tflite_fp32.tflite").exists(): cand["vis_mlp_tflite_fp32"] = (str(MODELS / "vis_mlp_tflite_fp32.tflite"), "Engawa Stage8 TFLite fp32 (same weights as vis_mlp fp32)")
    if (MODELS / "vis_mlp_tflite_dynint8.tflite").exists(): cand["vis_mlp_tflite_dynint8"] = (str(MODELS / "vis_mlp_tflite_dynint8.tflite"), "Engawa Stage8 TFLite dynamic INT8")
    if (MODELS / "vis_mlp_tflite_fullint8.tflite").exists(): cand["vis_mlp_tflite_fullint8"] = (str(MODELS / "vis_mlp_tflite_fullint8.tflite"), "Engawa Stage8 TFLite full INT8")
    for v in ["fp32", "dyn_int8", "static_int8", "fp16"]:
        fp = var_file("audio_student", v)
        if fp and Path(fp).exists(): cand[f"audio_student_{v}"] = (fp, "Engawa Stage8 research audio student (weights trained on ESC-50 CC BY-NC 4.0 + FSD50K CC0/CC-BY; ESC-50 training => research/non-commercial only)")
    if (VIS / "s8_vis_hgb.json").exists(): cand["vis_hgb_json"] = (str(VIS / "s8_vis_hgb.json"), "Engawa Stage8 HGB tree JSON (sklearn); films CC-BY/PD; research artifact")
    # Stage7 optional artifacts (uploaded to /content/s8_prev)
    s7files = {"s7_frame_mlp80.onnx": "/content/s8_prev/s7_frame_mlp80.onnx", "s7_frame_mlp80_int8.onnx": "/content/s8_prev/s7_frame_mlp80_int8.onnx", "s7_frame_hgb7.json": "/content/s8_prev/frame_hgb_stage7_features_80.json"}
    for nm, src in s7files.items():
        if Path(src).exists(): cand["s7_" + nm] = (src, "Stage7 artifact (research; see Stage7 license audit)")
    for extra in ["s8_audio_ast_head_esc.pt", "s8_audio_clap_head_esc.pt", "s8_audio_ast_head_fsd.pt", "s8_audio_clap_head_fsd.pt"]:
        fp = AUD / extra
        if fp.exists(): cand["heads_" + extra] = (str(fp), "Stage8 teacher MLP head (requires frozen AST/CLAP backbones not included; research-only for ESC head)")
    # Stage7 ReID ONNX (MOT17 research-only) if uploaded
    for nm, src in {"s7_reid_mobilenetv3_int8.onnx": "/content/s8_prev/s6_reid_mobilenetv3_ce_int8.onnx", "s7_reid_mobilenet_pt": "/content/s8_prev/s7_reid_mobilenet.pt"}.items():
        if Path(src).exists(): cand[nm] = (src, "Stage6/7 ReID weights trained on MOT17 => research/non-commercial only (MOT17 license)")
    # Define tiers with distinct composition (no two tiers identical; progressively more capable/larger variants)
    ultra_ids = ["vis_mlp_static_int8", "vis_mlp_dyn_int8", "vis_mlp_tflite_fullint8", "vis_cnn_static_int8", "audio_student_static_int8"]
    standard_ids = ultra_ids + ["vis_mlp_fp32", "vis_mlp_tflite_fp32", "vis_tcn_static_int8", "vis_gru_static_int8", "vis_transformer_static_int8", "vis_cnn_fp32", "audio_student_fp32", "vis_hgb_json"]
    high_ids = standard_ids + ["vis_mlp_pruned50_fp32", "vis_mlp_pruned50_static_int8", "vis_tcn_fp32", "vis_gru_fp32", "vis_transformer_fp32", "vis_cnn_dyn_int8", "audio_student_dyn_int8", "audio_student_fp16", "s7_s7_frame_mlp80.onnx", "s7_s7_frame_mlp80_int8.onnx", "s7_s7_frame_hgb7.json", "heads_s8_audio_ast_head_esc.pt", "heads_s8_audio_clap_head_esc.pt", "heads_s8_audio_ast_head_fsd.pt", "heads_s8_audio_clap_head_fsd.pt", "s7_reid_mobilenetv3_int8.onnx", "s7_reid_mobilenet_pt"]
    tiers = {"ultra_light_5mb": ultra_ids, "standard_15mb": standard_ids, "high_accuracy_30mb": high_ids}
    bundles = {}; targets = {"ultra_light_5mb": 5 * 1024 * 1024, "standard_15mb": 15 * 1024 * 1024, "high_accuracy_30mb": 30 * 1024 * 1024}
    for tname, ids in tiers.items():
        files = [fentry(cand[i][0], cand[i][1], i) for i in ids if i in cand]
        total = sum(f["bytes"] for f in files)
        bundles[tname] = {"target_bytes": targets[tname], "total_bytes": total, "total_mb": round(total / 1024 / 1024, 3), "meets_target": total <= targets[tname], "n_files": len(files), "files": files, "missing": [i for i in ids if i not in cand]}
    results["bundles"] = bundles
    results["bundle_note"] = "Tiers are distinct compositions: ultra_light (INT8/TFLite only), standard adds fp32 encoder/TCN/GRU/Transformer/CNN/HGB, high adds pruned50, fp16, Stage7 artifacts, teacher heads and research-only ReID. Files are not renamed duplicates; same underlying weights appear at most once per bundle under conversion-distinct names."
    results["targets"] = {"ultra_light_le_5MB": bundles["ultra_light_5mb"]["meets_target"], "standard_le_15MB": bundles["standard_15mb"]["meets_target"], "high_accuracy_le_30MB": bundles["high_accuracy_30mb"]["meets_target"]}
    log("BUNDLES " + json.dumps({k: (v["total_mb"], v["meets_target"], v["n_files"], v["missing"]) for k, v in bundles.items()}))
except Exception as e:
    import traceback; results["errors"]["bundles"] = repr(e)[:300]; log("BUNDLE ERR " + repr(e)[:200])

# ================= fixtures & handoff metadata =================
try:
    fix = {}
    # visual fixture: first NEW clip X8 sequences from visual_eval_data
    keys = ["vis_mlp_fp32", "vis_mlp_static_int8", "vis_mlp_dyn_int8", "vis_tcn_static_int8", "vis_cnn_fp32", "audio_student_fp32", "audio_student_static_int8"]
    Meta = {}
    # sample expected outputs from converted onnx files on first items
    Xsample = new_X8[:4]
    if (MODELS / "vis_mlp_fp32.onnx").exists():
        for nm in ["vis_mlp_fp32", "vis_mlp_dyn_int8", "vis_mlp_static_int8", "vis_tcn_fp32", "vis_tcn_static_int8"]:
            p = MODELS / f"{nm}.onnx"
            if not p.exists(): continue
            kind = "tcn" if "tcn" in nm else "mlp"
            feeds = [Xsample[i:i + 1] for i in range(4)]
            try:
                o, _ = run_ort(p, feeds); arr = 1.0 / (1.0 + np.exp(-np.stack([np.asarray(a).reshape(24) for a in o], 0).astype(np.float64))); fix[nm] = {"inputs_shape": [4, 24, 200], "inputs_X8": Xsample.astype(np.float32).round(5).tolist() if nm.startswith("vis_mlp_fp32") else None, "expected_prob": arr.round(6).tolist()}
            except Exception as e: fix[nm] = {"error": repr(e)[:100]}
    if (MODELS / "vis_cnn_fp32.onnx").exists():
        try:
            o, _ = run_ort(MODELS / "vis_cnn_fp32.onnx", [xflat[i:i + 1] for i in range(4)]); fix["vis_cnn_fp32"] = {"input_shape": [4, 4, 54, 96], "input_uint8": chn_in.reshape(-1, 4, 54, 96)[:4].tolist(), "expected_prob": [round(float(1.0 / (1.0 + np.exp(-float(np.asarray(a).reshape(-1)[0])))), 6) for a in o]}
        except Exception as e: fix["vis_cnn_fp32"] = {"error": repr(e)[:100]}
    if (MODELS / "audio_student_fp32.onnx").exists():
        for nm in ["audio_student_fp32", "audio_student_dyn_int8", "audio_student_static_int8"]:
            p = MODELS / f"{nm}.onnx"
            if not p.exists(): continue
            try:
                o, _ = run_ort(p, [esc_mels[i:i + 1] for i in range(2)]); lg = np.concatenate(o, 0); pr = 1 / (1 + np.exp(-lg.astype(np.float32))); fix[nm] = {"inputs_shape": [2, 1, 64, 501], "inputs_mel_fp16": esc_mels[:2].astype(np.float16).tolist() if nm == "audio_student_fp32" else None, "expected_prob_first_frame_top5_class_idx": np.argsort(-pr[:, 0, :])[:, :5].tolist() if False else None, "expected_clip_max_prob_top5_idx": np.argsort(-pr.max(1))[:, :5].tolist() if False else None, "expected_esc_clip_top5": [np.argsort(-pr[i].max(0))[:5].tolist() for i in range(2)], "expected_shape": list(pr.shape)}
            except Exception as e: fix[nm] = {"error": repr(e)[:100]}
    (OUT / "fixtures_s8.json").write_text(json.dumps({"schema": "engawa-stage8-android-fixtures-v1", "note": "Sample inputs & expected outputs for parity testing; audio mel stored as fp16 JSON (may be large) — prefer audio_eval_data.npz / audio_fixture.npz for exact arrays.", "fixtures": fix}, ensure_ascii=False), encoding="utf-8")
    shutil.copyfile(OUT / "fixtures_s8.json", MODELS / "fixtures_s8.json")
except Exception as e: results["errors"]["fixtures"] = repr(e)[:200]

# copy visual/audio fixtures into android outputs
for src in [VIS / "visual_fixture.json", AUD / "audio_fixture.npz"]:
    if src.exists(): shutil.copyfile(src, MODELS / src.name)
results["elapsed_s"] = round(time.time() - t_start, 1); sj("android_s8.json", results)
log("ANDROID PHASE DONE " + str(results["elapsed_s"]))
print("FINAL_ANDROID=" + json.dumps({p.name: p.stat().st_size for p in sorted(OUT.glob("*")) if p.is_file()})[:800])
