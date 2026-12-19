#!/usr/bin/env python3
"""Trains the Stage 2 lightweight linear reranker on exported *dev-split* features only.

The exported JSONL comes from:
  IndependentSuiteBenchmark --split dev --variants full --export-features <jsonl>
Each row is one returned candidate: {"qid","lang","answerable","rank","label","score","features":{...}}.

We fit L2-regularized logistic regression with Newton-Raphson (IRLS) and write a small JSON file that
LightweightReranker loads via EngineConfig.rerankerWeightsFile. No test-split data is read here.
"""
from __future__ import annotations

import argparse
import json
from collections import defaultdict
from pathlib import Path

import numpy as np

FEATURES = [
    "hybrid", "bm25", "vector", "coverage", "salient", "strength", "recency",
    "scope", "phrase", "aspect", "answer_type", "slot_state",
]


def load_rows(path: Path, split: str | None) -> list[dict]:
    rows = []
    with open(path, encoding="utf-8") as f:
        for line in f:
            line = line.strip()
            if line:
                r = json.loads(line)
                if split is not None and r.get("split") not in (None, split):
                    continue
                rows.append(r)
    return rows


def design(rows: list[dict]) -> tuple[np.ndarray, np.ndarray]:
    x = np.ones((len(rows), len(FEATURES) + 1), dtype=np.float64)
    y = np.zeros(len(rows), dtype=np.float64)
    for i, r in enumerate(rows):
        f = r["features"]
        for j, name in enumerate(FEATURES):
            x[i, j + 1] = float(f.get(name, 0.0))
        y[i] = 1.0 if int(r.get("label", 0)) == 1 else 0.0
    return x, y


def fit_logistic(x: np.ndarray, y: np.ndarray, l2: float, iters: int = 40) -> np.ndarray:
    n, d = x.shape
    w = np.zeros(d, dtype=np.float64)
    reg = np.eye(d) * l2
    reg[0, 0] = 0.0  # do not regularize bias
    for _ in range(iters):
        z = np.clip(x @ w, -30, 30)
        p = 1.0 / (1.0 + np.exp(-z))
        grad = x.T @ (p - y) / n + reg @ w
        weights = np.maximum(p * (1.0 - p), 1e-6)
        hess = (x.T * weights) @ x / n + reg + np.eye(d) * 1e-8
        step = np.linalg.solve(hess, grad)
        w -= step
        if np.max(np.abs(step)) < 1e-8:
            break
    return w


def ranking_metrics(rows: list[dict], scores: np.ndarray, k: int = 10) -> dict:
    by_q: dict[str, list[tuple[int, float, int]]] = defaultdict(list)
    for i, r in enumerate(rows):
        by_q[r["qid"]].append((int(r["rank"]), float(scores[i]), int(r["label"])))
    hit1 = hitk = n = 0
    pos_ranks = []
    for qid, items in by_q.items():
        if not any(lbl == 1 for _, _, lbl in items):
            continue
        n += 1
        order = sorted(range(len(items)), key=lambda i: (-items[i][1], items[i][0]))
        ordered_labels = [items[i][2] for i in order]
        if ordered_labels and ordered_labels[0] == 1:
            hit1 += 1
        if any(lbl == 1 for lbl in ordered_labels[:k]):
            hitk += 1
        best = min(items[i][0] for i in range(len(items)) if items[i][2] == 1)
        pos_ranks.append(best)
    return {
        "queries_with_positive": n,
        "top1_hit_rate": round(hit1 / max(1, n), 4),
        "hit@10_rate": round(hitk / max(1, n), 4),
        "mean_original_best_positive_rank": round(float(np.mean(pos_ranks)) if pos_ranks else 0.0, 3),
    }


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--input", required=True, help="dev features JSONL exported by IndependentSuiteBenchmark")
    ap.add_argument("--out", required=True, help="output weights JSON")
    ap.add_argument("--l2", type=float, default=2.0)
    args = ap.parse_args()

    rows = load_rows(Path(args.input), None)
    if not rows:
        raise SystemExit("no rows loaded")
    x, y = design(rows)
    w = fit_logistic(x, y, args.l2)
    base_scores = x[:, 1:] @ w[1:] + w[0]
    pred = 1.0 / (1.0 + np.exp(-np.clip(base_scores, -30, 30)))
    weights = {name: round(float(w[j + 1]), 6) for j, name in enumerate(FEATURES)}
    out = {
        "model": "logistic_regression_linear",
        "trained_on": "constructed independent suite dev split (EN+JA), answerable queries only",
        "not_trained_on": ["constructed test split", "LoCoMo held-out", "LongMemEval", "synthetic benchmark"],
        "l2": args.l2,
        "features": FEATURES,
        "bias": round(float(w[0]), 6),
        "weights": weights,
        "training_rows": int(len(rows)),
        "training_positives": int(y.sum()),
        "training_queries": len({r["qid"] for r in rows}),
        "dev_train_fit": {
            "logloss": round(float(-np.mean(y * np.log(np.clip(pred, 1e-9, 1)) + (1 - y) * np.log(np.clip(1 - pred, 1e-9, 1)))), 4),
            "accuracy_at_0.5": round(float(np.mean((pred >= 0.5) == (y == 1))), 4),
            **ranking_metrics(rows, pred),
        },
        "note": "The Java reranker sorts candidates by reranker.score(features) = bias + sum(w_i * feature_i). "
                "Default weights in LightweightReranker.java are the fallback; this file is frozen after dev tuning "
                "and passed to the final evaluation with --reranker-weights.",
    }
    out_path = Path(args.out)
    out_path.parent.mkdir(parents=True, exist_ok=True)
    out_path.write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps(out, ensure_ascii=False, indent=2))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
