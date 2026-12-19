#!/usr/bin/env python3
"""Shared offline Phase 14 policy helpers (CPU-only, no paid API)."""
from __future__ import annotations

import csv
import json
import pathlib
import sys
from dataclasses import dataclass

import numpy as np

THIS_DIR = pathlib.Path(__file__).resolve().parent
ROOT = THIS_DIR.parents[2]
SG = ROOT / "spontaneous-speech-gate"
EVAL_DIR = SG / "evaluation"
for p in (str(EVAL_DIR), str(SG)):
    if p not in sys.path:
        sys.path.insert(0, p)

import eval_common as ec  # noqa: E402
from teacher_dataset import generate_sessions, teacher_oracle  # noqa: E402

FEATURE_NAMES = ec.FEATURE_NAMES
LABELS = ec.LABELS
IGNORE, SILENT, SPEAK = ec.IGNORE, ec.SILENT_EMBODIED, ec.SPEAK


@dataclass(frozen=True)
class HybridParams:
    # Values selected only on tuning_eval + teacher seeds 7001/7101 (see phase14_policy_metrics.json).
    qv: float = 0.24
    qi: float = 0.22
    qr: float = 0.20
    qe: float = 0.14
    qd: float = 0.30
    qt: float = 0.25
    nt: float = 0.45
    nd: float = 0.65
    ci: float = 0.65
    cv: float = 0.55
    ca: float = 0.58

    def as_dict(self):
        return self.__dict__.copy()


DEFAULT_HYBRID = HybridParams()


def load_dataset(csv_path: pathlib.Path):
    with csv_path.open(newline="", encoding="utf-8") as f:
        rows = list(csv.DictReader(f))
    X = np.asarray([[float(r[n]) for n in FEATURE_NAMES] for r in rows], dtype=np.float64)
    y = np.asarray([int(r["expected_label"]) for r in rows], dtype=np.int64)
    imp = np.asarray([int(r["important_opportunity"]) == 1 for r in rows], dtype=bool)
    quiet_stream = np.asarray([r["scenario"] == "quiet_stream" for r in rows], dtype=bool)
    return X, y, rows, imp, quiet_stream


def teacher_slice(seeds):
    Xs, Ps, ys, reas, imps = [], [], [], [], []
    for seed in seeds:
        X, P, y = generate_sessions(40, 50, seed=seed, audio_dropout_prob=0.12)
        reasons = [teacher_oracle(x)[2] for x in X]
        Xs.append(X)
        ys.append(y)
        reas.extend(reasons)
        imps.append(np.asarray([y[i] == SPEAK and reasons[i] in ec.IMPORTANT_REASONS for i in range(len(y))], dtype=bool))
    X = np.vstack(Xs)
    y = np.concatenate(ys)
    imp = np.concatenate(imps)
    meta = [{"scenario": "teacher_session", "category": "teacher_session", "activity_label": "mixed",
             "expected_label": int(y[i]), "expected_label_name": LABELS[int(y[i])],
             "important_opportunity": int(imp[i]), "expected_hints": "", "note": reas[i]}
            for i in range(len(y))]
    return X, y, meta, imp, np.zeros(len(y), dtype=bool)


def base_predictions(X, tree=None):
    """Return dict name -> (pred, probs or None)."""
    raw_p = ec.mlp_probs(X)
    raw = np.argmax(raw_p, axis=1)
    guard, guard_p = ec.apply_safety_guard(X, raw_p)
    out = {
        "legacy_heuristic": (ec.legacy_predict(X), None),
        "synthetic_oracle": (ec.oracle_predict(X), None),
        "distilled_mlp_raw": (raw, raw_p),
        "distilled_mlp_guarded": (guard, guard_p),
    }
    if tree is not None:
        out["decision_tree_cart"] = (tree.predict(X), tree.predict_proba(X))
    return out


def apply_hybrid(features: np.ndarray, base_pred: np.ndarray, params: HybridParams = DEFAULT_HYBRID):
    """Deterministic rule + MLP hybrid. Returns (decision array, rule trace list)."""
    X = np.asarray(features, dtype=np.float64)
    p = np.asarray(base_pred, dtype=np.int64).copy()
    traces = []
    for i in range(len(X)):
        x = X[i]
        base = int(p[i])
        narrative = x[9] > 0.5 or x[10] > 0.5 or x[11] > 0.5
        audio = x[2] if x[3] > 0.5 else 0.0
        rule = "base"
        decision = base
        # 1) Quiet suppression: all salience / narrative / arousal / context evidence low.
        if (not narrative and x[0] < params.qv and audio < 0.18 and x[5] < params.qi
                and x[6] < params.qr and x[8] < params.qe and x[13] < params.qt and x[4] < params.qd):
            decision = IGNORE
            rule = "quiet_suppress"
        else:
            blocked = x[12] > 0.5 or x[20] > 0.5 or x[21] < 0.15
            # 2) Narrative preservation: explicit payoff/prediction/correction in a clear window.
            if narrative and not blocked and x[13] < params.nt and x[4] < params.nd and decision != SPEAK:
                decision = SPEAK
                rule = "narrative_preserve"
            # 3) Ambivalent high-valence emotion without narrative or hard block: no over-speaking.
            elif (not narrative and not blocked and decision == SPEAK and x[5] >= params.ci
                  and x[7] >= params.cv and x[6] <= params.ca and x[13] <= 0.55 and x[4] <= 0.55):
                decision = SILENT if x[19] > 0.5 else IGNORE
                rule = "ambivalent_downgrade"
        p[i] = decision
        traces.append(rule)
    return p, traces


# ---- embodied hint mapping (Phase 4) ---------------------------------------------------------------
def pick_hint_v1(x: np.ndarray) -> str:
    if x[13] > 0.55:
        return "ATTENTIVE_TENSE"
    if x[8] > 0.55 or x[6] > 0.70:
        return "SURPRISE_GLANCE"
    if x[4] > 0.55:
        return "NOD_LISTENING"
    if x[16] > 0.5:
        return "QUIET_EMPATHY"
    return "COOLDOWN_PRESENCE"


def pick_hint_v2(x: np.ndarray) -> str:
    """Context-ordered selection: tense > dialogue listening > reading/study > surprise."""
    if x[13] > 0.55:
        return "ATTENTIVE_TENSE"
    if x[4] > 0.55:
        return "NOD_LISTENING"
    if x[16] > 0.5:
        return "QUIET_EMPATHY"
    if x[8] > 0.55 or x[6] > 0.70:
        return "SURPRISE_GLANCE"
    if x[5] >= 0.55 and x[7] >= 0.55:
        return "QUIET_EMPATHY"
    return "COOLDOWN_PRESENCE"


# Only shipped Phase 12 EmbodiedBody ids are used.
HINT_CLIPS = {
    "ATTENTIVE_TENSE": ["tense", "nervous"],
    "NOD_LISTENING": ["nod", "curious_lean"],
    "QUIET_EMPATHY": ["book_react", "read", "emotional_silence"],
    "SURPRISE_GLANCE": ["surprise", "curious_lean"],
    "COOLDOWN_PRESENCE": ["idle_alive"],
}
VALID_CLIPS = {"tense", "nervous", "nod", "curious_lean", "book_react", "read", "emotional_silence",
               "surprise", "idle_alive"}


def clip_for_hint(hint: str, activity: str, intensity: float, variant: int = 0) -> str | None:
    """Semantic mapping to existing EmbodiedBody ids; COOLDOWN_PRESENCE uses no clip."""
    if hint == "ATTENTIVE_TENSE":
        choices = ["tense", "nervous"]
    elif hint == "NOD_LISTENING":
        choices = ["nod", "curious_lean"]
    elif hint == "QUIET_EMPATHY":
        if activity == "reading":
            choices = ["book_react", "emotional_silence"]
        elif activity == "study":
            choices = ["read", "book_react"]
        else:
            choices = ["emotional_silence", "book_react"]
    elif hint == "SURPRISE_GLANCE":
        choices = ["surprise", "curious_lean"] if intensity >= 0.65 else ["curious_lean", "surprise"]
    else:
        return None
    assert all(c in VALID_CLIPS for c in choices)
    return choices[variant % len(choices)]
