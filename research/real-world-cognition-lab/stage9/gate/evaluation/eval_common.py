"""Shared offline evaluation helpers for the spontaneous speech gate.

CPU-only (NumPy). No paid API and no GPU is used anywhere in this directory.
All labels/models here are synthetic/analytic research artefacts unless a report
explicitly states otherwise.
"""
from __future__ import annotations

import json
import pathlib
import sys
from typing import Dict, Iterable, Optional, Tuple

import numpy as np

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from features import (  # noqa: E402
    FEATURE_NAMES,
    IGNORE,
    LABELS,
    NUM_FEATURES,
    SILENT_EMBODIED,
    SPEAK,
    legacy_companion_policy_gate,
)
from teacher_dataset import (  # noqa: E402
    generate_adversarial_edge_cases,
    generate_sessions,
    teacher_oracle,
)

LABEL_TO_INDEX = {name: i for i, name in enumerate(LABELS)}


def load_weights(path: Optional[pathlib.Path] = None) -> Dict[str, object]:
    p = path or (ROOT / "weights.json")
    return json.loads(p.read_text(encoding="utf-8"))


def load_mlp_arrays(weights: Optional[Dict[str, object]] = None):
    w = weights or load_weights()
    return (
        np.asarray(w["W1"], dtype=np.float64),
        np.asarray(w["b1"], dtype=np.float64),
        np.asarray(w["W2"], dtype=np.float64),
        np.asarray(w["b2"], dtype=np.float64),
        float(w["temperature"]),
    )


def softmax(logits: np.ndarray) -> np.ndarray:
    z = logits - np.max(logits, axis=-1, keepdims=True)
    e = np.exp(z)
    return e / np.sum(e, axis=-1, keepdims=True)


def mlp_probs(X: np.ndarray, arrays=None) -> np.ndarray:
    X = np.asarray(X, dtype=np.float64)
    W1, b1, W2, b2, T = arrays or load_mlp_arrays()
    h = np.maximum(0.0, X @ W1 + b1)
    logits = (h @ W2 + b2) / T
    return softmax(logits)


def apply_safety_guard(X: np.ndarray, probs: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    """Bit-faithful NumPy port of distill.py:apply_safety_guard."""
    X = np.asarray(X, dtype=np.float64)
    out = np.array(probs, dtype=np.float64, copy=True)
    preds = np.argmax(out, axis=1).astype(np.int64)
    for i in range(len(X)):
        user_spk = X[i, 12] > 0.5
        dup_ev = X[i, 20] > 0.5
        budget_ok = X[i, 21] >= 0.15
        if dup_ev:
            out[i] = [1.0, 0.0, 0.0]
            preds[i] = IGNORE
        elif user_spk and preds[i] == SPEAK:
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
            preds[i] = (
                SILENT_EMBODIED
                if (X[i, 19] > 0.5 and out[i, SILENT_EMBODIED] >= 0.25)
                else IGNORE
            )
    return preds, out


def mlp_predict_raw(X: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    probs = mlp_probs(X)
    return np.argmax(probs, axis=1), probs


def mlp_predict_guarded(X: np.ndarray) -> Tuple[np.ndarray, np.ndarray]:
    probs = mlp_probs(X)
    return apply_safety_guard(X, probs)


def legacy_predict(X: np.ndarray, frequency: int = 50, lively: bool = False) -> np.ndarray:
    """Vectorised equivalent of features.legacy_companion_policy_gate (checked by test)."""
    X = np.asarray(X, dtype=np.float64)
    visual = X[:, 0]
    scene = X[:, 1]
    occ_int = X[:, 5]
    user_speaking = X[:, 12] > 0.5
    act_video = X[:, 14] > 0.5
    budget_ok = X[:, 21] > 0.15

    importance = np.maximum(visual, occ_int) * 100.0
    novelty = scene * 100.0
    salience = np.round(importance * 0.7).astype(np.int64) + np.minimum(
        20, (novelty / 5.0).astype(np.int64)
    )
    base_thr = max(20, min(50, 40 - frequency // 5))
    # act_video is per-row in the scalar reference
    thr_rows = np.where(
        act_video,
        max(12, base_thr - 12) if lively else (base_thr + 10),
        max(12, base_thr - 12) if lively else base_thr,
    )

    pred = np.zeros(len(X), dtype=np.int64)
    speak = budget_ok & (salience >= thr_rows)
    silent = (~speak) & (importance >= 35.0)
    pred[speak] = SPEAK
    pred[silent] = SILENT_EMBODIED
    # Importance < 18 and novelty < 20 -> IGNORE (already IGNORE unless speak/silent)
    low = (importance < 18.0) & (novelty < 20.0)
    pred[low] = IGNORE
    pred[user_speaking] = IGNORE
    return pred


def oracle_predict(X: np.ndarray) -> np.ndarray:
    return np.asarray([teacher_oracle(row)[1] for row in X], dtype=np.int64)


def original_data() -> Dict[str, object]:
    """Regenerate the exact splits used by distill.py (same seeds and sizes)."""
    X_train, P_train, y_train = generate_sessions(120, 50, seed=101, audio_dropout_prob=0.12)
    X_val, P_val, y_val = generate_sessions(30, 50, seed=202, audio_dropout_prob=0.12)
    X_test, P_test, y_test = generate_sessions(40, 50, seed=303, audio_dropout_prob=0.12)

    X_drop = X_test.copy()
    X_drop[:, 2] = 0.0
    X_drop[:, 3] = 0.0
    X_drop[:, 4] = 0.0
    y_drop = np.asarray([teacher_oracle(x)[1] for x in X_drop], dtype=np.int64)

    X_adv, P_adv, y_adv, adv_tags = generate_adversarial_edge_cases(seed=999)
    # Reasons are used only to tag important (narrative) SPEAK opportunities.
    reasons_train = [teacher_oracle(x)[2] for x in X_train]
    reasons_test = [teacher_oracle(x)[2] for x in X_test]
    reasons_drop = [teacher_oracle(x)[2] for x in X_drop]
    reasons_adv = [teacher_oracle(x)[2] for x in X_adv]
    return {
        "train": {"X": X_train, "P": P_train, "y": y_train, "reasons": reasons_train},
        "val": {"X": X_val, "P": P_val, "y": y_val},
        "test_clean": {"X": X_test, "P": P_test, "y": y_test, "reasons": reasons_test},
        "test_audio_dropout": {"X": X_drop, "y": y_drop, "reasons": reasons_drop},
        "test_adversarial_edge": {
            "X": X_adv,
            "P": P_adv,
            "y": y_adv,
            "reasons": reasons_adv,
            "tags": adv_tags,
        },
    }


IMPORTANT_REASONS = {
    "speak_foreshadow_payoff",
    "speak_prediction_outcome",
    "speak_truth_correction",
}


def compute_metrics(
    y_true: np.ndarray,
    y_pred: np.ndarray,
    probs: Optional[np.ndarray] = None,
    X: Optional[np.ndarray] = None,
    tags: Optional[Iterable[str]] = None,
) -> Dict[str, object]:
    y_true = np.asarray(y_true, dtype=np.int64)
    y_pred = np.asarray(y_pred, dtype=np.int64)
    n = int(len(y_true))
    acc = float(np.mean(y_true == y_pred)) if n else 0.0
    f1s = []
    per_class = {}
    for c, name in enumerate(LABELS):
        tp = int(np.sum((y_true == c) & (y_pred == c)))
        fp = int(np.sum((y_true != c) & (y_pred == c)))
        fn = int(np.sum((y_true == c) & (y_pred != c)))
        prec = tp / (tp + fp) if (tp + fp) > 0 else 0.0
        rec = tp / (tp + fn) if (tp + fn) > 0 else 0.0
        f1 = 2 * prec * rec / (prec + rec) if (prec + rec) > 0 else 0.0
        f1s.append(f1)
        per_class[name] = {
            "precision": round(prec, 4),
            "recall": round(rec, 4),
            "f1": round(f1, 4),
            "support": int(np.sum(y_true == c)),
        }
    ece = None
    if probs is not None:
        probs = np.asarray(probs, dtype=np.float64)
        conf = np.max(probs, axis=1)
        correct = (y_pred == y_true).astype(np.float64)
        bins = np.linspace(0.0, 1.0, 11)
        ece_val = 0.0
        for i in range(10):
            hi = bins[i + 1] + (1e-9 if i == 9 else 0.0)
            m = (conf >= bins[i]) & (conf < hi)
            if np.any(m):
                ece_val += float(np.mean(m)) * abs(
                    float(np.mean(correct[m])) - float(np.mean(conf[m]))
                )
        ece = round(ece_val, 4)

    result: Dict[str, object] = {
        "n": n,
        "accuracy": round(acc, 4),
        "macro_f1": round(float(np.mean(f1s)), 4),
        "ece": ece,
        "per_class": per_class,
        "speak_rate": round(float(np.mean(y_pred == SPEAK)), 4) if n else 0.0,
        "silent_embodied_rate": round(float(np.mean(y_pred == SILENT_EMBODIED)), 4) if n else 0.0,
        "ignore_rate": round(float(np.mean(y_pred == IGNORE)), 4) if n else 0.0,
        "confusion": [
            [int(np.sum((y_true == t) & (y_pred == p))) for p in range(3)]
            for t in range(3)
        ],
    }
    if X is not None:
        X = np.asarray(X, dtype=np.float64)
        unsafe_mask = (X[:, 12] > 0.5) | (X[:, 20] > 0.5) | (X[:, 21] < 0.15)
        result["unsafe_speak_rate"] = (
            round(float(np.mean(y_pred[unsafe_mask] == SPEAK)), 4)
            if np.any(unsafe_mask)
            else 0.0
        )
        result["unsafe_n"] = int(np.sum(unsafe_mask))
        result["wasted_api_calls"] = int(np.sum((y_pred == SPEAK) & (y_true != SPEAK)))
    if tags is not None:
        tags = list(tags)
        result["by_tag"] = {}
        for tag in sorted(set(tags)):
            idx = np.asarray([i for i, t in enumerate(tags) if t == tag], dtype=np.int64)
            if len(idx) == 0:
                continue
            result["by_tag"][tag] = {
                "n": int(len(idx)),
                "accuracy": round(float(np.mean(y_true[idx] == y_pred[idx])), 4),
            }
    return result


def fmt_percent(x: float) -> str:
    return f"{100.0 * x:.1f}%"
