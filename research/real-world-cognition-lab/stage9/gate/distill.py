#!/usr/bin/env python3
"""
Knowledge Distillation Trainer & Evaluator (CPU-only, pure NumPy).
Compares:
  1. Legacy CompanionPolicy.gate heuristic
  2. Distilled Linear Softmax Gate (69 params)
  3. Distilled 2-Layer Gated MLP (22 -> 24 -> 3, 627 params = 2.5 KB)
  4. Distilled MLP + Hard Safety Guard + Temperature Calibration

Exports:
  - weights.json
  - eval_report.json
  - java_parity_vectors.json
  - android/SpontaneousSpeechGateWeights.java
"""
import json
import pathlib
import time
import numpy as np

from features import (
    FEATURE_NAMES, LABELS, IGNORE, SILENT_EMBODIED, SPEAK, NUM_FEATURES,
    legacy_companion_policy_gate,
)
from teacher_dataset import generate_sessions, generate_adversarial_edge_cases

ROOT = pathlib.Path(__file__).resolve().parent


def softmax_np(logits):
    z = logits - np.max(logits, axis=-1, keepdims=True)
    e = np.exp(z)
    return e / np.sum(e, axis=-1, keepdims=True)


def compute_metrics(y_true, y_pred, probs=None):
    acc = float(np.mean(y_true == y_pred))
    f1s = []
    per_class = {}
    for c, name in enumerate(LABELS):
        tp = int(np.sum((y_true == c) & (y_pred == c)))
        fp = int(np.sum((y_true != c) & (y_pred == c)))
        fn = int(np.sum((y_true == c) & (y_pred != c)))
        prec = tp / (tp + fp) if (tp + fp) > 0 else 0.0
        rec = tp / (tp + fn) if (tp + fn) > 0 else 0.0
        f1 = (2 * prec * rec / (prec + rec)) if (prec + rec) > 0 else 0.0
        f1s.append(f1)
        per_class[name] = {"precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4), "support": int(np.sum(y_true == c))}
    ece = None
    if probs is not None:
        conf = np.max(probs, axis=1)
        correct = (y_pred == y_true).astype(np.float64)
        bins = np.linspace(0.0, 1.0, 11)
        ece_val = 0.0
        for i in range(10):
            m = (conf >= bins[i]) & (conf < bins[i + 1] + (1e-9 if i == 9 else 0.0))
            if np.any(m):
                ece_val += float(np.mean(m)) * abs(float(np.mean(correct[m])) - float(np.mean(conf[m])))
        ece = round(ece_val, 4)
    return {
        "accuracy": round(acc, 4),
        "macro_f1": round(float(np.mean(f1s)), 4),
        "ece": ece,
        "per_class": per_class,
        "speak_rate": round(float(np.mean(y_pred == SPEAK)), 4),
        "silent_embodied_rate": round(float(np.mean(y_pred == SILENT_EMBODIED)), 4),
    }


def apply_safety_guard(X, probs):
    """Deterministic safety invariant layer matching Phase 12 zero-violation guarantee."""
    out = probs.copy()
    preds = np.argmax(out, axis=1)
    for i in range(len(X)):
        user_spk = X[i, 12] > 0.5
        dup_ev = X[i, 20] > 0.5
        budget_ok = X[i, 21] >= 0.15
        if dup_ev:
            out[i] = [1.0, 0.0, 0.0]
            preds[i] = IGNORE
        elif user_spk and preds[i] == SPEAK:
            # Never interrupt user speech; downgrade to SILENT_EMBODIED if strong, else IGNORE
            out[i, SPEAK] = 0.0
            s = out[i, IGNORE] + out[i, SILENT_EMBODIED]
            if s > 0:
                out[i] /= s
            preds[i] = int(np.argmax(out[i]))
        elif (not budget_ok) and preds[i] == SPEAK:
            out[i, SPEAK] = 0.0
            s = out[i, IGNORE] + out[i, SILENT_EMBODIED]
            if s > 0:
                out[i] /= s
            preds[i] = SILENT_EMBODIED if (X[i, 19] > 0.5 and out[i, SILENT_EMBODIED] >= 0.25) else IGNORE
    return preds, out


class DistilledMLP:
    def __init__(self, in_dim=NUM_FEATURES, hidden=24, out_dim=3, seed=42):
        rng = np.random.default_rng(seed)
        self.W1 = rng.normal(0, np.sqrt(2.0 / in_dim), (in_dim, hidden)).astype(np.float64)
        self.b1 = np.zeros(hidden, dtype=np.float64)
        self.W2 = rng.normal(0, np.sqrt(2.0 / hidden), (hidden, out_dim)).astype(np.float64)
        self.b2 = np.zeros(out_dim, dtype=np.float64)
        self.temperature = 1.0

    def param_count(self):
        return self.W1.size + self.b1.size + self.W2.size + self.b2.size

    def forward_logits(self, X):
        h = np.maximum(0.0, X @ self.W1 + self.b1)
        return h @ self.W2 + self.b2

    def predict_probs(self, X):
        return softmax_np(self.forward_logits(X) / self.temperature)

    def fit(self, X_train, P_teacher, y_train, X_val, y_val, epochs=160, batch_size=128, lr=0.015, wd=2e-4, T_kd=2.0, alpha_kd=0.75):
        rng = np.random.default_rng(7)
        # Adam state
        params = [self.W1, self.b1, self.W2, self.b2]
        m = [np.zeros_like(p) for p in params]
        v = [np.zeros_like(p) for p in params]
        step = 0

        # Teacher logits approx via log(P_teacher) for temperature KD
        teacher_logits = np.log(np.clip(P_teacher, 1e-6, 1.0))
        P_soft_T = softmax_np(teacher_logits / T_kd)

        n = len(X_train)
        best_val_f1 = -1.0
        best_weights = None

        for ep in range(epochs):
            perm = rng.permutation(n)
            # Cosine LR decay
            cur_lr = lr * 0.5 * (1.0 + np.cos(np.pi * ep / epochs))
            for start in range(0, n, batch_size):
                idx = perm[start:start + batch_size]
                xb = X_train[idx].copy()
                # Modality-dropout augmentation (15% chance drop audio during training for Stage 8 Gated robustness)
                drop_mask = rng.random(len(xb)) < 0.15
                xb[drop_mask, 2] = 0.0
                xb[drop_mask, 3] = 0.0

                pt = P_soft_T[idx]
                yb = y_train[idx]
                bsz = len(xb)

                # Forward
                z1 = xb @ self.W1 + self.b1
                h = np.maximum(0.0, z1)
                logits = h @ self.W2 + self.b2

                # KD loss grad (KL at T_kd) + hard CE loss grad
                p_T = softmax_np(logits / T_kd)
                p_1 = softmax_np(logits)
                y_oh = np.zeros_like(p_1)
                y_oh[np.arange(bsz), yb] = 1.0

                dlogits = (alpha_kd * T_kd * (p_T - pt) + (1.0 - alpha_kd) * (p_1 - y_oh)) / bsz

                gW2 = h.T @ dlogits + wd * self.W2
                gb2 = np.sum(dlogits, axis=0)
                dh = dlogits @ self.W2.T
                dz1 = dh * (z1 > 0.0)
                gW1 = xb.T @ dz1 + wd * self.W1
                gb1 = np.sum(dz1, axis=0)

                grads = [gW1, gb1, gW2, gb2]
                step += 1
                for i, (p, g) in enumerate(zip(params, grads)):
                    m[i] = 0.9 * m[i] + 0.1 * g
                    v[i] = 0.999 * v[i] + 0.001 * (g * g)
                    m_hat = m[i] / (1.0 - 0.9 ** step)
                    v_hat = v[i] / (1.0 - 0.999 ** step)
                    p -= cur_lr * m_hat / (np.sqrt(v_hat) + 1e-8)

            if (ep + 1) % 10 == 0 or ep == epochs - 1:
                pv = self.predict_probs(X_val)
                met = compute_metrics(y_val, np.argmax(pv, axis=1))
                if met["macro_f1"] > best_val_f1:
                    best_val_f1 = met["macro_f1"]
                    best_weights = [self.W1.copy(), self.b1.copy(), self.W2.copy(), self.b2.copy()]

        self.W1, self.b1, self.W2, self.b2 = best_weights
        # Post-hoc temperature calibration on validation NLL
        val_logits = self.forward_logits(X_val)
        best_T, best_nll = 1.0, 1e9
        for T in np.linspace(0.5, 2.5, 41):
            p = softmax_np(val_logits / T)
            nll = -float(np.mean(np.log(np.clip(p[np.arange(len(y_val)), y_val], 1e-9, 1.0))))
            if nll < best_nll:
                best_nll, best_T = nll, float(T)
        self.temperature = round(best_T, 4)


class DistilledLinear:
    def __init__(self, in_dim=NUM_FEATURES, out_dim=3, seed=42):
        self.W = np.zeros((in_dim, out_dim), dtype=np.float64)
        self.b = np.zeros(out_dim, dtype=np.float64)

    def fit(self, X_train, P_teacher, epochs=120, lr=0.08, wd=1e-3):
        n = len(X_train)
        for _ in range(epochs):
            p = softmax_np(X_train @ self.W + self.b)
            dz = (p - P_teacher) / n
            self.W -= lr * (X_train.T @ dz + wd * self.W)
            self.b -= lr * np.sum(dz, axis=0)

    def predict_probs(self, X):
        return softmax_np(X @ self.W + self.b)


def export_java_weights(model: DistilledMLP, path: pathlib.Path):
    def fmt_1d(arr):
        return "{ " + ", ".join(f"{float(v):.6f}f" for v in arr) + " }"

    def fmt_2d(arr):
        rows = ["        " + fmt_1d(row) for row in arr]
        return "{\n" + ",\n".join(rows) + "\n    }"

    code = f"""package dev.engawa.policy;

/**
 * Auto-generated by spontaneous-speech-gate/distill.py.
 * Distilled 2-layer Gated MLP ({model.W1.shape[0]} -> {model.W1.shape[1]} -> {model.W2.shape[1]}):
 * {model.param_count()} float32 parameters (~{model.param_count() * 4 / 1024:.2f} KB), temperature={model.temperature}.
 */
public final class SpontaneousSpeechGateWeights {{
    public static final int IN_DIM = {model.W1.shape[0]};
    public static final int HIDDEN_DIM = {model.W1.shape[1]};
    public static final int OUT_DIM = {model.W2.shape[1]};
    public static final float TEMPERATURE = {model.temperature:.6f}f;

    public static final float[][] W1 = {fmt_2d(model.W1)};
    public static final float[] B1 = {fmt_1d(model.b1)};
    public static final float[][] W2 = {fmt_2d(model.W2)};
    public static final float[] B2 = {fmt_1d(model.b2)};

    private SpontaneousSpeechGateWeights() {{}}
}}
"""
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text(code, encoding="utf-8")


def main():
    print("Generating strictly separated co-viewing datasets (train / val / test_clean / test_audio_dropout / adversarial)...")
    X_train, P_train, y_train = generate_sessions(120, 50, seed=101, audio_dropout_prob=0.12)
    X_val, P_val, y_val = generate_sessions(30, 50, seed=202, audio_dropout_prob=0.12)
    X_test, P_test, y_test = generate_sessions(40, 50, seed=303, audio_dropout_prob=0.12)

    # Audio-dropout stress test (100% audio missing on the exact same test scenes)
    X_drop = X_test.copy()
    X_drop[:, 2] = 0.0  # audio_cue_conf = 0
    X_drop[:, 3] = 0.0  # audio_available = 0
    X_drop[:, 4] = 0.0  # media_dialogue = 0
    from teacher_dataset import teacher_oracle
    y_drop = np.array([teacher_oracle(x)[1] for x in X_drop], dtype=np.int64)

    X_adv, P_adv, y_adv, adv_tags = generate_adversarial_edge_cases(seed=999)

    print(f"Dataset sizes: train={len(X_train)}, val={len(X_val)}, test_clean={len(X_test)}, test_audio_dropout={len(X_drop)}, adv_edge={len(X_adv)}")

    # 1. Baseline: Legacy CompanionPolicy.gate
    leg_clean = np.array([legacy_companion_policy_gate(x) for x in X_test])
    leg_drop = np.array([legacy_companion_policy_gate(x) for x in X_drop])
    leg_adv = np.array([legacy_companion_policy_gate(x) for x in X_adv])

    # 2. Student 1: Distilled Linear
    lin = DistilledLinear()
    lin.fit(X_train, P_train)

    # 3. Student 2: Distilled 2-Layer MLP (627 params)
    mlp = DistilledMLP(hidden=24, seed=42)
    mlp.fit(X_train, P_train, y_train, X_val, y_val)

    # Evaluate all models across splits
    def eval_split(name, X, y, leg_pred):
        lin_p = lin.predict_probs(X)
        mlp_p = mlp.predict_probs(X)
        guard_pred, guard_p = apply_safety_guard(X, mlp_p)

        # Safety violation rates: SPEAK when user_speaking==1 OR duplicate==1 OR budget<0.15
        unsafe_mask = (X[:, 12] > 0.5) | (X[:, 20] > 0.5) | (X[:, 21] < 0.15)
        def viol_rate(pred):
            return round(float(np.mean(pred[unsafe_mask] == SPEAK)), 4) if np.any(unsafe_mask) else 0.0

        # Wasted API calls: predicted SPEAK when true label != SPEAK
        def wasted_api(pred):
            return int(np.sum((pred == SPEAK) & (y != SPEAK)))

        leg_m = compute_metrics(y, leg_pred)
        lin_m = compute_metrics(y, np.argmax(lin_p, axis=1), lin_p)
        mlp_m = compute_metrics(y, np.argmax(mlp_p, axis=1), mlp_p)
        grd_m = compute_metrics(y, guard_pred, guard_p)

        leg_m["unsafe_speak_rate"] = viol_rate(leg_pred)
        leg_m["wasted_api_calls"] = wasted_api(leg_pred)
        lin_m["unsafe_speak_rate"] = viol_rate(np.argmax(lin_p, axis=1))
        lin_m["wasted_api_calls"] = wasted_api(np.argmax(lin_p, axis=1))
        mlp_m["unsafe_speak_rate"] = viol_rate(np.argmax(mlp_p, axis=1))
        mlp_m["wasted_api_calls"] = wasted_api(np.argmax(mlp_p, axis=1))
        grd_m["unsafe_speak_rate"] = viol_rate(guard_pred)
        grd_m["wasted_api_calls"] = wasted_api(guard_pred)

        return {
            "legacy_heuristic": leg_m,
            "distilled_linear_69p": lin_m,
            "distilled_mlp_627p_raw": mlp_m,
            "distilled_mlp_627p_guarded": grd_m,
        }

    # Measure Python CPU single-sample latency
    t0 = time.perf_counter()
    for i in range(1000):
        mlp.predict_probs(X_test[i:i + 1])
    py_latency_us = (time.perf_counter() - t0) * 1e6 / 1000.0

    # Per-category breakdown on adversarial edge cases
    adv_guard_pred, _ = apply_safety_guard(X_adv, mlp.predict_probs(X_adv))
    adv_breakdown = {}
    for tag in sorted(set(adv_tags)):
        idx = [i for i, t in enumerate(adv_tags) if t == tag]
        adv_breakdown[tag] = {
            "count": len(idx),
            "legacy_acc": round(float(np.mean(leg_adv[idx] == y_adv[idx])), 4),
            "distilled_guarded_acc": round(float(np.mean(adv_guard_pred[idx] == y_adv[idx])), 4),
        }

    report = {
        "model_spec": {
            "architecture": "MLP 22 -> 24 (ReLU) -> 3 + Hard Safety Guard",
            "param_count": mlp.param_count(),
            "weight_bytes_fp32": mlp.param_count() * 4,
            "calibrated_temperature": mlp.temperature,
            "python_single_infer_us": round(py_latency_us, 2),
        },
        "splits": {
            "test_clean": eval_split("test_clean", X_test, y_test, leg_clean),
            "test_audio_dropout": eval_split("test_audio_dropout", X_drop, y_drop, leg_drop),
            "test_adversarial_edge": eval_split("test_adversarial_edge", X_adv, y_adv, leg_adv),
        },
        "adversarial_breakdown": adv_breakdown,
    }

    # Save weights.json, eval_report.json, Java weights, and parity vectors
    (ROOT / "weights.json").write_text(json.dumps({
        "feature_names": FEATURE_NAMES,
        "labels": LABELS,
        "temperature": mlp.temperature,
        "W1": mlp.W1.tolist(),
        "b1": mlp.b1.tolist(),
        "W2": mlp.W2.tolist(),
        "b2": mlp.b2.tolist(),
    }, indent=2), encoding="utf-8")

    (ROOT / "eval_report.json").write_text(json.dumps(report, indent=2, ensure_ascii=False), encoding="utf-8")

    # Export 32 parity vectors for exact Python == Java verification
    parity_x = np.vstack([X_test[:16], X_adv[:16]])
    parity_p_raw = mlp.predict_probs(parity_x)
    parity_pred, parity_p_guard = apply_safety_guard(parity_x, parity_p_raw)
    parity_rows = [
        {
            "x": [round(float(v), 6) for v in parity_x[i]],
            "probs_guard": [round(float(v), 6) for v in parity_p_guard[i]],
            "pred": int(parity_pred[i]),
        }
        for i in range(len(parity_x))
    ]
    (ROOT / "java_parity_vectors.json").write_text(json.dumps(parity_rows, indent=2), encoding="utf-8")

    export_java_weights(mlp, ROOT / "android" / "SpontaneousSpeechGateWeights.java")

    # Print crisp summary table
    print("\n=== SUMMARY (Macro-F1 / Accuracy / Wasted API Calls / Unsafe Speak Rate) ===")
    for split_name, res in report["splits"].items():
        print(f"\n[{split_name}]")
        for mname, m in res.items():
            print(f"  {mname:28s}: F1={m['macro_f1']:.4f}  Acc={m['accuracy']:.4f}  ECE={str(m['ece']):6s}  WastedAPI={m['wasted_api_calls']:4d}  UnsafeSpeak={m['unsafe_speak_rate']:.4f}")
    print("\n=== ADVERSARIAL EDGE BREAKDOWN ===")
    for tag, d in adv_breakdown.items():
        print(f"  {tag:26s}: legacy={d['legacy_acc']:.4f} -> distilled+guard={d['distilled_guarded_acc']:.4f}")


if __name__ == "__main__":
    main()
