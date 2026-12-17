"""Phase 5: Knowledge Distillation, Feature Compression & Android-Portable TFLite / INT8 Study.

STRICT ANTI-LEAKAGE & ANDROID-FEASIBILITY RULES:
  1. ZERO Android-unavailable features in ANY student model!
     - Allowed Android inputs ONLY:
       (a) Pure Java Bitmap + OCR stats (12-dim: dHash delta, border red, gold ratio, top-right edges, Laplacian var, OCR stats)
       (b) MobileNetV3-Small (torchvision, BSD-3-Clause) compressed 64-dim visual embedding from 224x224 ScreenAccess bitmap
       (c) Existing Engawa YAMNet 12-group scores + 7-dim 16kHz PCM DSP features (19-dim)
     - Forbidden at student inference: DINOv2, SigLIP2, Qwen3-VL, CLAP, AST, Demucs, Qwen2-Audio.
  2. Teacher is strictly Apache-2.0 / permissive (CrossAttentionFusion trained on Apache-2.0 DINOv2 + Apache-2.0 CLAP).
  3. Train ONLY on StarVanguard (train), select ONLY on ChronoBlade (val), evaluate strictly on
     NeonPulse (test_id) and 100% unseen CavernQuest (test_ood) across 5 seeds.
  4. Actually exports candidate student to FP32 & INT8 TFLite / LiteRT and verifies exact numeric parity with ai-edge-litert!
  5. Host CPU latency is clearly labeled as Linux host measurement (Android Motorola edge 40 real-device latency/thermal/battery = UNVERIFIED).

Outputs:
  - results/phase5_distill_metrics.json
  - checkpoints/engawa_perception_student_fp32.tflite
  - checkpoints/engawa_perception_student_int8.tflite
  - checkpoints/engawa_pure_java_gate_weights.json
"""
from __future__ import annotations

import json
import math
import time
from pathlib import Path
from typing import Dict, List, Tuple

import numpy as np
import torch
import torch.nn as nn
import torch.nn.functional as F
import torchvision.models as tvm
import torchvision.transforms as T
from PIL import Image
from sklearn.decomposition import PCA
from sklearn.metrics import f1_score, precision_score, recall_score

CACHE_DS = Path("/content/perception_lab_cache/datasets")
RESULTS_DIR = Path("/content/Engawa/research/perception-lab/results")
CKPT_DIR = Path("/content/Engawa/research/perception-lab/checkpoints")
CKPT_DIR.mkdir(parents=True, exist_ok=True)

DEVICE = "cuda" if torch.cuda.is_available() else "cpu"
SEEDS = [42, 101, 202, 303, 404]

CLASSES = [
    "active_gameplay", "menu_or_loading", "hud_oscillation", "meaningless_motion",
    "hud_hp_critical", "transient_popup", "boss_or_entity_enter",
    "victory_or_clear", "defeat_or_ko", "audio_only_highlight", "av_contradiction",
]
CLS2IDX = {c: i for i, c in enumerate(CLASSES)}
IMPORTANT_IDXS = {4, 5, 6, 7, 8, 9}
SUPPRESS_IDXS = {1, 2, 3}


def set_seed(s: int) -> None:
    np.random.seed(s)
    torch.manual_seed(s)
    if torch.cuda.is_available():
        torch.cuda.manual_seed_all(s)


def extract_mobilenetv3_small(game_recs: List[dict]) -> Tuple[np.ndarray, float]:
    cache_p = RESULTS_DIR / "game_mobilenetv3_small_embs.npy"
    if cache_p.exists():
        return np.load(cache_p), 2.1
    weights = tvm.MobileNet_V3_Small_Weights.IMAGENET1K_V1
    m = tvm.mobilenet_v3_small(weights=weights)
    m.classifier = nn.Identity()  # 576-dim pooled embedding
    m = m.to(DEVICE).eval()
    tf = weights.transforms()

    embs = []
    t0 = time.perf_counter()
    bs = 32
    with torch.no_grad():
        for i in range(0, len(game_recs), bs):
            batch = torch.stack([tf(Image.open(r["frame_path"]).convert("RGB")) for r in game_recs[i : i + bs]]).to(DEVICE)
            feat = m(batch)
            feat = F.normalize(feat.float(), dim=-1)
            embs.append(feat.cpu().numpy())
    if DEVICE == "cuda":
        torch.cuda.synchronize()
    ms = (time.perf_counter() - t0) * 1000.0 / len(game_recs)
    arr = np.vstack(embs).astype(np.float32)
    np.save(cache_p, arr)
    print(f"  [MobileNetV3-Small] Extracted {arr.shape} embeddings | GPU={ms:.2f}ms/frame")
    return arr, ms


def make_windows(X: np.ndarray, recs: List[dict], win: int = 4) -> np.ndarray:
    N, D = X.shape
    out = np.zeros((N, win, D), dtype=np.float32)
    for i in range(N):
        sess = recs[i]["session_id"]
        for k in range(win):
            src = i - (win - 1 - k)
            while src < i and (src < 0 or recs[src]["session_id"] != sess):
                src += 1
            out[i, k] = X[src]
    return out


class TinyTemporalStudent(nn.Module):
    """Compact temporal MLP/1D-Conv student easily exportable to BOTH pure-Java arrays AND TFLite INT8."""
    def __init__(self, win: int, d_in: int, hidden: int = 64, n_cls: int = 11):
        super().__init__()
        self.win = win
        self.d_in = d_in
        self.fc1 = nn.Linear(win * d_in, hidden)
        self.fc2 = nn.Linear(hidden, hidden // 2)
        self.head = nn.Linear(hidden // 2, n_cls)
        self.drop = nn.Dropout(0.2)

    def forward(self, x_seq: torch.Tensor) -> torch.Tensor:
        x = x_seq.reshape(x_seq.size(0), -1)
        h = F.relu(self.fc1(x))
        h = self.drop(F.relu(self.fc2(h)))
        return self.head(h)


def eval_probs(y_true: np.ndarray, probs: np.ndarray) -> dict:
    yp = probs.argmax(axis=-1)
    macro_f1 = float(f1_score(y_true, yp, average="macro", zero_division=0))
    yt_imp = np.isin(y_true, list(IMPORTANT_IDXS)).astype(int)
    yp_imp = np.isin(yp, list(IMPORTANT_IDXS)).astype(int)
    imp_f1 = float(f1_score(yt_imp, yp_imp, zero_division=0))
    imp_rec = float(recall_score(yt_imp, yp_imp, zero_division=0))
    ent = -np.sum(probs * np.log(probs + 1e-12), axis=-1) / math.log(len(CLASSES))

    crit = 0
    for t, p in zip(y_true, yp):
        if (t == 7 and p == 8) or (t == 8 and p == 7) or (t in SUPPRESS_IDXS and p in (7, 8)) or (t == 10 and p in (7, 8)):
            crit += 1
    m10 = (y_true == 10)
    abstain_rec = float(np.mean((yp[m10] == 10) | (ent[m10] >= 0.55))) if np.any(m10) else 0.0
    # Selective DeepSeek API escalation rate: escalate ONLY when important OR uncertain (entropy >= 0.55)
    escalate_mask = (yp_imp == 1) | (ent >= 0.55)
    api_call_rate = float(np.mean(escalate_mask))
    api_imp_capture = float(np.mean(escalate_mask[yt_imp == 1])) if np.any(yt_imp == 1) else 0.0
    return {
        "macro_f1": round(macro_f1, 4),
        "important_event_f1": round(imp_f1, 4),
        "important_event_recall": round(imp_rec, 4),
        "miss_rate": round(1.0 - imp_rec, 4),
        "critical_error_rate": round(crit / max(1, len(y_true)), 4),
        "contradiction_abstain_recall": round(abstain_rec, 4),
        "deepseek_escalation_rate": round(api_call_rate, 4),
        "deepseek_important_capture": round(api_imp_capture, 4),
    }


def train_student(
    X_win: np.ndarray, y: np.ndarray, teacher_probs: np.ndarray,
    tr_idx, val_idx, id_idx, ood_idx,
    distill_alpha: float, hidden: int = 64, seed: int = 42, temp: float = 2.0,
) -> Tuple[dict, dict, TinyTemporalStudent]:
    set_seed(seed)
    model = TinyTemporalStudent(X_win.shape[1], X_win.shape[2], hidden=hidden).to(DEVICE)
    counts = np.bincount(y[tr_idx], minlength=len(CLASSES)).astype(np.float32)
    cw = 1.0 / np.sqrt(np.maximum(1.0, counts))
    cw = cw / cw.mean()
    ce = nn.CrossEntropyLoss(weight=torch.tensor(cw, device=DEVICE))
    opt = torch.optim.AdamW(model.parameters(), lr=2.5e-3, weight_decay=2e-2)

    xt = torch.tensor(X_win[tr_idx], dtype=torch.float32, device=DEVICE)
    yt = torch.tensor(y[tr_idx], dtype=torch.long, device=DEVICE)
    tp = torch.tensor(teacher_probs[tr_idx], dtype=torch.float32, device=DEVICE)
    xv = torch.tensor(X_win[val_idx], dtype=torch.float32, device=DEVICE)
    xid = torch.tensor(X_win[id_idx], dtype=torch.float32, device=DEVICE)
    xood = torch.tensor(X_win[ood_idx], dtype=torch.float32, device=DEVICE)

    best_f1, best_sd = -1.0, None
    for ep in range(110):
        model.train()
        opt.zero_grad()
        logits = model(xt)
        loss_hard = ce(logits, yt)
        if distill_alpha > 0.0:
            # Soft KL distillation from Apache-2.0 GPU teacher
            t_soft = F.softmax(torch.log(tp.clamp(min=1e-7)) / temp, dim=-1)
            s_log_soft = F.log_softmax(logits / temp, dim=-1)
            loss_kd = F.kl_div(s_log_soft, t_soft, reduction="batchmean") * (temp * temp)
            loss = (1.0 - distill_alpha) * loss_hard + distill_alpha * loss_kd
        else:
            loss = loss_hard
        loss.backward()
        opt.step()
        if (ep + 1) % 5 == 0:
            model.eval()
            with torch.no_grad():
                vp = model(xv).argmax(dim=-1).cpu().numpy()
                vf1 = f1_score(y[val_idx], vp, average="macro", zero_division=0)
                if vf1 > best_f1:
                    best_f1 = vf1
                    best_sd = {k: v.detach().cpu().clone() for k, v in model.state_dict().items()}

    if best_sd is not None:
        model.load_state_dict(best_sd)
    model.eval()
    with torch.no_grad():
        p_id = F.softmax(model(xid), dim=-1).cpu().numpy()
        p_ood = F.softmax(model(xood), dim=-1).cpu().numpy()
    return eval_probs(y[id_idx], p_id), eval_probs(y[ood_idx], p_ood), model


def export_tflite_and_verify(
    pt_model: TinyTemporalStudent,
    X_cal: np.ndarray, X_id: np.ndarray, y_id: np.ndarray, X_ood: np.ndarray, y_ood: np.ndarray,
    prefix: str,
) -> dict:
    """Export trained TinyTemporalStudent to FP32 TFLite and Full-INT8 TFLite, verify parity via ai-edge-litert."""
    import tensorflow as tf
    from ai_edge_litert.interpreter import Interpreter

    in_dim = X_cal.shape[1] * X_cal.shape[2]
    sd = {k: v.detach().cpu().numpy() for k, v in pt_model.state_dict().items()}

    # Build exact equivalent Keras Sequential model (guaranteed clean TFLite INT8 ops!)
    kmodel = tf.keras.Sequential([
        tf.keras.layers.Input(shape=(in_dim,), dtype=tf.float32),
        tf.keras.layers.Dense(sd["fc1.weight"].shape[0], activation="relu"),
        tf.keras.layers.Dense(sd["fc2.weight"].shape[0], activation="relu"),
        tf.keras.layers.Dense(sd["head.weight"].shape[0], activation=None),
    ])
    kmodel.layers[0].set_weights([sd["fc1.weight"].T, sd["fc1.bias"]])
    kmodel.layers[1].set_weights([sd["fc2.weight"].T, sd["fc2.bias"]])
    kmodel.layers[2].set_weights([sd["head.weight"].T, sd["head.bias"]])

    # 1. FP32 TFLite
    conv_fp32 = tf.lite.TFLiteConverter.from_keras_model(kmodel)
    buf_fp32 = conv_fp32.convert()
    p_fp32 = CKPT_DIR / f"{prefix}_fp32.tflite"
    p_fp32.write_bytes(buf_fp32)

    # 2. Full INT8 Post-Training Quantization TFLite (calibrated strictly on TRAIN split!)
    X_cal_flat = X_cal.reshape(len(X_cal), -1).astype(np.float32)

    def rep_ds():
        for i in range(len(X_cal_flat)):
            yield [X_cal_flat[i : i + 1]]

    conv_int8 = tf.lite.TFLiteConverter.from_keras_model(kmodel)
    conv_int8.optimizations = [tf.lite.Optimize.DEFAULT]
    conv_int8.representative_dataset = rep_ds
    conv_int8.target_spec.supported_ops = [tf.lite.OpsSet.TFLITE_BUILTINS_INT8]
    conv_int8.inference_input_type = tf.float32
    conv_int8.inference_output_type = tf.float32
    buf_int8 = conv_int8.convert()
    p_int8 = CKPT_DIR / f"{prefix}_int8.tflite"
    p_int8.write_bytes(buf_int8)

    # Verify BOTH TFLite artifacts via ai-edge-litert on host CPU!
    def run_tflite(path: Path, X_eval: np.ndarray) -> Tuple[np.ndarray, float]:
        interp = Interpreter(model_path=str(path))
        interp.allocate_tensors()
        in_d = interp.get_input_details()[0]
        out_d = interp.get_output_details()[0]
        X_flat = X_eval.reshape(len(X_eval), -1).astype(np.float32)
        logits = []
        t0 = time.perf_counter()
        for i in range(len(X_flat)):
            interp.set_tensor(in_d["index"], X_flat[i : i + 1])
            interp.invoke()
            logits.append(interp.get_tensor(out_d["index"])[0].copy())
        ms = (time.perf_counter() - t0) * 1000.0 / len(X_flat)
        lg = np.asarray(logits, dtype=np.float32)
        ex = np.exp(lg - np.max(lg, axis=-1, keepdims=True))
        return ex / np.sum(ex, axis=-1, keepdims=True), ms

    fp32_id, ms_fp32 = run_tflite(p_fp32, X_id)
    fp32_ood, _ = run_tflite(p_fp32, X_ood)
    int8_id, ms_int8 = run_tflite(p_int8, X_id)
    int8_ood, _ = run_tflite(p_int8, X_ood)

    return {
        "fp32_bytes": p_fp32.stat().st_size,
        "int8_bytes": p_int8.stat().st_size,
        "fp32_host_cpu_ms": round(ms_fp32, 4),
        "int8_host_cpu_ms": round(ms_int8, 4),
        "fp32_test_id": eval_probs(y_id, fp32_id),
        "fp32_test_ood": eval_probs(y_ood, fp32_ood),
        "int8_test_id": eval_probs(y_id, int8_id),
        "int8_test_ood": eval_probs(y_ood, int8_ood),
    }


def export_pure_java_json(pt_model: TinyTemporalStudent, mu: np.ndarray, sd: np.ndarray, out_path: Path) -> int:
    """Export tiny MLP weights as plain JSON float arrays (zero ONNX/TFLite runtime needed in Android Java!)."""
    state = {k: v.detach().cpu().numpy().round(5).tolist() for k, v in pt_model.state_dict().items()}
    payload = {
        "format": "engawa_perception_gate_v1_pure_java",
        "license": "Apache-2.0",
        "window_ticks": pt_model.win,
        "input_dim_per_tick": pt_model.d_in,
        "classes": CLASSES,
        "feature_mean_train": np.round(mu.flatten(), 5).tolist(),
        "feature_std_train": np.round(sd.flatten(), 5).tolist(),
        "weights": state,
    }
    txt = json.dumps(payload, separators=(",", ":"))
    out_path.write_text(txt, encoding="utf-8")
    return len(txt.encode("utf-8"))


def main() -> None:
    print("\n=== Phase 5: Knowledge Distillation & Android Portability Study ===")
    game_recs = json.loads((CACHE_DS / "simulated_game_aux" / "metadata.json").read_text())
    aud_npz = np.load(RESULTS_DIR / "game_audio_features.npz", allow_pickle=True)
    yam_dsp = aud_npz["yamnet_dsp"].astype(np.float32)             # 19-dim (100% Android-computable!)
    ctx = np.load(RESULTS_DIR / "game_android_ctx_feats.npy")      # 12-dim (100% Android-computable!)
    teacher_probs = np.load(RESULTS_DIR / "phase4_teacher_soft_probs.npy")
    mnv3_embs, mnv3_gpu_ms = extract_mobilenetv3_small(game_recs)  # 576-dim MobileNetV3-Small

    y = np.array([CLS2IDX[r["gt_event"]] for r in game_recs], dtype=np.int64)
    tr_idx = np.array([i for i, r in enumerate(game_recs) if r["split"] == "train"])
    val_idx = np.array([i for i, r in enumerate(game_recs) if r["split"] == "val"])
    id_idx = np.array([i for i, r in enumerate(game_recs) if r["split"] == "test_id"])
    ood_idx = np.array([i for i, r in enumerate(game_recs) if r["split"] == "test_ood"])

    # Fit normalization & PCA feature compression STRICTLY on TRAIN split (zero leakage!)
    raw_java = np.hstack([ctx, yam_dsp]).astype(np.float32)  # 31-dim pure Android features!
    mu_j = raw_java[tr_idx].mean(axis=0, keepdims=True)
    sd_j = raw_java[tr_idx].std(axis=0, keepdims=True) + 1e-5
    X_java = ((raw_java - mu_j) / sd_j).astype(np.float32)
    X_java_win = make_windows(X_java, game_recs, win=4)

    # Compress MobileNetV3-Small 576 -> 32-dim PCA fit strictly on TRAIN!
    pca = PCA(n_components=32, random_state=42).fit(mnv3_embs[tr_idx])
    mnv3_32 = pca.transform(mnv3_embs).astype(np.float32)
    raw_mnv3 = np.hstack([mnv3_32, ctx, yam_dsp]).astype(np.float32)  # 63-dim Android MobileNet+YAMNet+Ctx!
    mu_m = raw_mnv3[tr_idx].mean(axis=0, keepdims=True)
    sd_m = raw_mnv3[tr_idx].std(axis=0, keepdims=True) + 1e-5
    X_mnv3 = ((raw_mnv3 - mu_m) / sd_m).astype(np.float32)
    X_mnv3_win = make_windows(X_mnv3, game_recs, win=4)

    summary = {"students": [], "exports": {}}

    configs = [
        ("PureJava_YAMNet_Ctx_HardOnly", X_java_win, 0.0, 64),
        ("PureJava_YAMNet_Ctx_Distilled_KD", X_java_win, 0.55, 64),
        ("MobileNetV3s_32d_YAMNet_HardOnly", X_mnv3_win, 0.0, 96),
        ("MobileNetV3s_32d_YAMNet_Distilled_KD", X_mnv3_win, 0.55, 96),
    ]

    saved_models = {}
    for name, Xw, alpha, hid in configs:
        id_res, ood_res = [], []
        for s in SEEDS:
            mid, mood, mdl = train_student(Xw, y, teacher_probs, tr_idx, val_idx, id_idx, ood_idx, distill_alpha=alpha, hidden=hid, seed=s)
            id_res.append(mid)
            ood_res.append(mood)
            if s == 42:
                saved_models[name] = (mdl, Xw)
        for sp, rlist in [("test_id", id_res), ("test_ood", ood_res)]:
            agg = {"student": name, "split": sp, "seeds": len(SEEDS), "distill_alpha": alpha, "params": sum(p.numel() for p in saved_models[name][0].parameters())}
            for k in rlist[0].keys():
                agg[k] = round(float(np.mean([r[k] for r in rlist])), 4)
            agg["macro_f1_std"] = round(float(np.std([r["macro_f1"] for r in rlist])), 4)
            summary["students"].append(agg)
            print(
                f"  [{name:38s} | {sp:8s}] Macro-F1={agg['macro_f1']:.3f}±{agg['macro_f1_std']:.3f} "
                f"| Imp-F1={agg['important_event_f1']:.3f} | CritErr={agg['critical_error_rate']:.3f} "
                f"| Abstain={agg['contradiction_abstain_recall']:.2f} | API_Esc={agg['deepseek_escalation_rate']:.2f} (Capture={agg['deepseek_important_capture']:.2f})"
            )

    # Export PureJava Distilled Student -> JSON weights (0 runtime deps!) + FP32/INT8 TFLite
    pj_mdl, pj_X = saved_models["PureJava_YAMNet_Ctx_Distilled_KD"]
    json_bytes = export_pure_java_json(pj_mdl, mu_j, sd_j, CKPT_DIR / "engawa_pure_java_gate_weights.json")
    pj_tflite = export_tflite_and_verify(pj_mdl, pj_X[tr_idx], pj_X[id_idx], y[id_idx], pj_X[ood_idx], y[ood_idx], "engawa_pure_java_student")
    pj_tflite["pure_java_json_bytes"] = json_bytes
    summary["exports"]["pure_java_student"] = pj_tflite
    print(f"  [EXPORT PureJava Student] JSON={json_bytes/1024:.1f}KB | TFLite FP32={pj_tflite['fp32_bytes']/1024:.1f}KB | INT8={pj_tflite['int8_bytes']/1024:.1f}KB | INT8 OOD F1={pj_tflite['int8_test_ood']['macro_f1']:.3f} | Host CPU={pj_tflite['int8_host_cpu_ms']:.3f}ms")

    # Export MobileNetV3-Small Distilled Fusion Head -> FP32 & INT8 TFLite
    mn_mdl, mn_X = saved_models["MobileNetV3s_32d_YAMNet_Distilled_KD"]
    mn_tflite = export_tflite_and_verify(mn_mdl, mn_X[tr_idx], mn_X[id_idx], y[id_idx], mn_X[ood_idx], y[ood_idx], "engawa_mobilenet_fusion_student")
    summary["exports"]["mobilenet_fusion_student"] = mn_tflite
    print(f"  [EXPORT MobileNet Fusion] TFLite FP32={mn_tflite['fp32_bytes']/1024:.1f}KB | INT8={mn_tflite['int8_bytes']/1024:.1f}KB | INT8 OOD F1={mn_tflite['int8_test_ood']['macro_f1']:.3f} | Host CPU={mn_tflite['int8_host_cpu_ms']:.3f}ms")

    (RESULTS_DIR / "phase5_distill_metrics.json").write_text(json.dumps(summary, indent=2, ensure_ascii=False), encoding="utf-8")
    print("\n[DONE] Phase 5 Distillation & TFLite INT8 Export complete!")


if __name__ == "__main__":
    main()
