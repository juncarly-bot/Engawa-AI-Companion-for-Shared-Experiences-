"""Confidence calibration (Platt scaling / isotonic PAV) and proper scoring metrics."""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any, Iterable

EPS = 1e-6


def clip_prob(p: float, lo: float = 0.001, hi: float = 0.999) -> float:
    return max(lo, min(hi, float(p)))


def logit(p: float) -> float:
    p = clip_prob(p)
    return math.log(p / (1.0 - p))


def sigmoid(x: float) -> float:
    if x >= 0:
        z = math.exp(-x)
        return 1.0 / (1.0 + z)
    z = math.exp(x)
    return z / (1.0 + z)


@dataclass
class Calibrator:
    """Maps raw confidence / probability to an empirically calibrated one.

    Fitted ONLY on a calibration (dev) split; never on evaluation test labels.
    """

    method: str = "identity"
    a: float = 1.0
    b: float = 0.0
    blocks: list[list[float]] = field(default_factory=list)  # [x_upper, mean_y]
    n_fit: int = 0

    def apply(self, p: float) -> float:
        p = clip_prob(p)
        if self.method == "identity":
            out = p
        elif self.method == "platt":
            out = sigmoid(self.a * logit(p) + self.b)
        elif self.method == "isotonic":
            out = p
            for x_upper, mean_y in self.blocks:
                if p <= x_upper:
                    out = mean_y
                    break
            else:
                if self.blocks:
                    out = self.blocks[-1][1]
        else:
            out = p
        return clip_prob(out, 0.01, 0.99)

    def to_dict(self) -> dict[str, Any]:
        return {"method": self.method, "a": self.a, "b": self.b, "blocks": self.blocks, "n_fit": self.n_fit}

    @classmethod
    def from_dict(cls, d: dict[str, Any]) -> "Calibrator":
        return cls(method=d.get("method", "identity"), a=float(d.get("a", 1.0)), b=float(d.get("b", 0.0)),
                   blocks=[[float(x) for x in blk] for blk in d.get("blocks", [])], n_fit=int(d.get("n_fit", 0)))


def _fit_platt(pairs: list[tuple[float, float]]) -> Calibrator:
    # Logistic regression on logit(p) with L2 regularisation toward (1, 0).
    a, b = 1.0, 0.0
    xs = [(logit(clip_prob(p)), float(y)) for p, y in pairs]
    if not xs:
        return Calibrator()
    lr = 0.15
    l2 = 0.02
    for _ in range(1500):
        ga = l2 * (a - 1.0)
        gb = l2 * b
        for x, y in xs:
            q = sigmoid(a * x + b)
            ga += (q - y) * x / len(xs)
            gb += (q - y) / len(xs)
        a -= lr * ga
        b -= lr * gb
    # Keep monotonic direction (a > 0) and bounded.
    a = max(0.05, min(5.0, a))
    b = max(-4.0, min(4.0, b))
    return Calibrator(method="platt", a=a, b=b, n_fit=len(pairs))


def _fit_isotonic(pairs: list[tuple[float, float]]) -> Calibrator:
    # Pool-adjacent-violators on raw confidence.
    pts = sorted((clip_prob(p), float(y)) for p, y in pairs)
    if not pts:
        return Calibrator()
    blocks: list[list[float]] = []  # [sum_y, count, x_upper]
    for x, y in pts:
        blocks.append([y, 1.0, x])
        while len(blocks) >= 2 and (blocks[-2][0] / blocks[-2][1]) > (blocks[-1][0] / blocks[-1][1]):
            b2 = blocks.pop()
            b1 = blocks.pop()
            blocks.append([b1[0] + b2[0], b1[1] + b2[1], b2[2]])
    out = [[float(x_upper), float(sum_y / cnt)] for sum_y, cnt, x_upper in blocks]
    return Calibrator(method="isotonic", blocks=out, n_fit=len(pairs))


def _brier(pairs: Iterable[tuple[float, float]]) -> float:
    pairs = list(pairs)
    return sum((p - y) ** 2 for p, y in pairs) / max(1, len(pairs))


def _fit_method(pairs: list[tuple[float, float]], method: str) -> Calibrator:
    if method == "platt":
        return _fit_platt(pairs)
    if method == "isotonic":
        return _fit_isotonic(pairs)
    return Calibrator(method="identity", n_fit=len(pairs))


def _cv_brier(pairs: list[tuple[float, float]], method: str, folds: int = 5) -> float:
    """Deterministic stratified-by-confidence K-fold out-of-fold Brier score."""
    ordered = sorted(pairs, key=lambda t: (t[0], t[1]))
    oof: list[tuple[float, float]] = []
    for k in range(folds):
        test = [p for i, p in enumerate(ordered) if i % folds == k]
        train = [p for i, p in enumerate(ordered) if i % folds != k]
        if not test or not train:
            continue
        cal = _fit_method(train, method)
        oof.extend((cal.apply(p), y) for p, y in test)
    return _brier(oof) if oof else float("inf")


def fit_calibrator(pairs: list[tuple[float, float]], method: str = "auto") -> Calibrator:
    pairs = [(clip_prob(p), float(y)) for p, y in pairs if y in (0, 1, 0.0, 1.0)]
    if len(pairs) < 5:
        return Calibrator(n_fit=len(pairs))
    if method in ("identity", "none"):
        return Calibrator(method="identity", n_fit=len(pairs))
    if method in ("platt", "isotonic"):
        return _fit_method(pairs, method)
    # auto: select the calibration method by deterministic 5-fold out-of-fold Brier on the
    # calibration (dev) split, then refit the chosen method on the whole calibration split.
    # This avoids choosing an over-flexible isotonic fit just because it memorises dev points.
    candidates = ["identity", "platt"] + (["isotonic"] if len(pairs) >= 40 else [])
    scores = {m: _cv_brier(pairs, m) for m in candidates}
    # tie-break toward the simpler method
    order = {"identity": 0, "platt": 1, "isotonic": 2}
    best = min(candidates, key=lambda m: (round(scores[m], 6), order[m]))
    return _fit_method(pairs, best)


def ece(pairs: list[tuple[float, float]], n_bins: int = 10) -> float:
    """Expected Calibration Error with equal-width probability bins."""
    if not pairs:
        return 0.0
    bins: list[list[tuple[float, float]]] = [[] for _ in range(n_bins)]
    for p, y in pairs:
        idx = min(n_bins - 1, max(0, int(clip_prob(p, 0.0, 1.0) * n_bins)))
        bins[idx].append((p, float(y)))
    n = len(pairs)
    total = 0.0
    for b in bins:
        if not b:
            continue
        conf = sum(p for p, _ in b) / len(b)
        acc = sum(y for _, y in b) / len(b)
        total += (len(b) / n) * abs(acc - conf)
    return total


def brier(pairs: list[tuple[float, float]]) -> float:
    return _brier(pairs)


def reliability_bins(pairs: list[tuple[float, float]], n_bins: int = 10) -> list[dict[str, float]]:
    bins: list[list[tuple[float, float]]] = [[] for _ in range(n_bins)]
    for p, y in pairs:
        idx = min(n_bins - 1, max(0, int(clip_prob(p, 0.0, 1.0) * n_bins)))
        bins[idx].append((p, float(y)))
    out = []
    for i, b in enumerate(bins):
        if not b:
            out.append({"bin": i, "lo": i / n_bins, "hi": (i + 1) / n_bins, "count": 0, "mean_conf": 0.0, "accuracy": 0.0})
            continue
        out.append({"bin": i, "lo": i / n_bins, "hi": (i + 1) / n_bins, "count": len(b),
                    "mean_conf": sum(p for p, _ in b) / len(b), "accuracy": sum(y for _, y in b) / len(b)})
    return out


def negative_log_likelihood(pairs: list[tuple[float, float]]) -> float:
    if not pairs:
        return 0.0
    return -sum(y * math.log(clip_prob(p)) + (1 - y) * math.log(1 - clip_prob(p)) for p, y in pairs) / len(pairs)
