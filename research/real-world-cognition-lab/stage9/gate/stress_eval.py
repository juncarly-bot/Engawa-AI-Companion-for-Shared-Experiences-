#!/usr/bin/env python3
"""
Sensor-Noise & Domain-Shift Stress Test for Distilled Spontaneous Speech Gate.
Tests robustness when Stage 8 / Phase 13 upstream signals are noisy (sigma = 0.05, 0.10, 0.15).
"""
import json
import pathlib
import numpy as np

from distill import softmax_np, compute_metrics, apply_safety_guard
from teacher_dataset import generate_sessions
from features import SPEAK

ROOT = pathlib.Path(__file__).resolve().parent


def main():
    w = json.loads((ROOT / "weights.json").read_text(encoding="utf-8"))
    W1 = np.array(w["W1"], dtype=np.float64)
    b1 = np.array(w["b1"], dtype=np.float64)
    W2 = np.array(w["W2"], dtype=np.float64)
    b2 = np.array(w["b2"], dtype=np.float64)
    T = float(w["temperature"])

    X_test, _, y_test = generate_sessions(40, 50, seed=303, audio_dropout_prob=0.12)
    rng = np.random.default_rng(777)

    # Continuous sensor/cognitive indices subject to real-world upstream noise
    noisy_cols = [0, 1, 2, 4, 5, 6, 7, 8, 13]

    results = {}
    for sigma in [0.0, 0.05, 0.10, 0.15]:
        Xn = X_test.copy()
        if sigma > 0:
            noise = rng.normal(0.0, sigma, size=(len(Xn), len(noisy_cols)))
            Xn[:, noisy_cols] = np.clip(Xn[:, noisy_cols] + noise, 0.0, 1.0)
            # Keep audio_cue zero when audio_available == 0
            Xn[Xn[:, 3] < 0.5, 2] = 0.0
        h = np.maximum(0.0, Xn @ W1 + b1)
        probs = softmax_np((h @ W2 + b2) / T)
        preds, gprobs = apply_safety_guard(Xn, probs)
        m = compute_metrics(y_test, preds, gprobs)
        unsafe = (Xn[:, 12] > 0.5) | (Xn[:, 20] > 0.5) | (Xn[:, 21] < 0.15)
        m["unsafe_speak_rate"] = round(float(np.mean(preds[unsafe] == SPEAK)), 4)
        results[f"sigma_{sigma:.2f}"] = m
        print(f"Noise sigma={sigma:.2f}: Macro-F1={m['macro_f1']:.4f}  Acc={m['accuracy']:.4f}  ECE={m['ece']:.4f}  UnsafeSpeak={m['unsafe_speak_rate']:.4f}")

    (ROOT / "noise_stress_report.json").write_text(json.dumps(results, indent=2), encoding="utf-8")


if __name__ == "__main__":
    main()
