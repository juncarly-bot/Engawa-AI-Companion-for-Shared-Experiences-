#!/usr/bin/env python3
"""Evaluate silent embodied reactions: frequency, repetition, scene fit, emotion intensity.

All numbers are offline simulations on the authored independent set, with an
explicit assumption of one gate evaluation every 5 seconds. No Android device
or human rating was used.
"""
from __future__ import annotations

import json
import pathlib
import sys
from collections import Counter, defaultdict

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402

OUT = EVAL_DIR / "silent_body_report.json"

# Integration proposal only: mapping to existing Phase 12 EmbodiedBody catalogue IDs.
# Durations/cooldowns are copied from engawa/.../EmbodiedBody.java (Phase 12, b7cb0f6).
HINT_TO_CLIP = {
    "ATTENTIVE_TENSE": {"clip": "tense", "duration_ms": 750, "cooldown_ms": 4200},
    "NOD_LISTENING": {"clip": "nod", "duration_ms": 1100, "cooldown_ms": 4200},
    "QUIET_EMPATHY": {"clip": "emotional_silence", "duration_ms": 3800, "cooldown_ms": 4200},
    "SURPRISE_GLANCE": {"clip": "curious_lean", "duration_ms": 3050, "cooldown_ms": 4200},
    "COOLDOWN_PRESENCE": {"clip": "idle_alive", "duration_ms": 3130, "cooldown_ms": 4200},
}
EVENT_INTERVAL_MS = 5000
# Recommended starting point for integration (not an implemented Android change).
PROPOSED_MIN_INTERVAL_MS = 20000
PROPOSED_SAME_HINT_LOCKOUT_MS = 60000
FILTER_OPTIONS = {
    "light_8s_30s": (8000, 30000),
    "moderate_20s_60s": (20000, 60000),
    "strict_30s_120s": (30000, 120000),
}


def pick_hint(x: np.ndarray) -> str:
    """Mirror of SpontaneousSpeechGate.pickEmbodiedHint (Java)."""
    if x[13] > 0.55:
        return "ATTENTIVE_TENSE"
    if x[8] > 0.55 or x[6] > 0.70:
        return "SURPRISE_GLANCE"
    if x[4] > 0.55:
        return "NOD_LISTENING"
    if x[16] > 0.5:
        return "QUIET_EMPATHY"
    return "COOLDOWN_PRESENCE"


def emotion_intensity(x: np.ndarray) -> float:
    """Documented feature-only proxy (not a human emotion rating)."""
    return float(0.40 * x[5] + 0.30 * x[6] + 0.30 * max(x[7], x[8]))


def extent(vals) -> dict:
    if not vals:
        return {"n": 0}
    a = np.asarray(vals, dtype=np.float64)
    return {
        "n": int(len(a)),
        "mean": round(float(np.mean(a)), 4),
        "median": round(float(np.median(a)), 4),
        "p10": round(float(np.percentile(a, 10)), 4),
        "p90": round(float(np.percentile(a, 90)), 4),
    }


def simulate_sequence(rows, pred, hints) -> dict:
    """Evaluate raw hints and a proposed light-weight presentation filter on one sequence."""
    n = len(rows)
    silent_flags = [pred[i] == ec.SILENT_EMBODIED for i in range(n)]
    raw_idx = [i for i in range(n) if silent_flags[i]]
    raw_hints = [hints[i] for i in raw_idx]
    hint_counts = Counter(raw_hints)

    # raw repetition metrics (at 5 s cadence)
    consec_same = sum(1 for a, b in zip(raw_hints, raw_hints[1:]) if a == b)
    repeat30 = 0
    repeat60 = 0
    streak = 0
    longest = 0
    last_hint = None
    raw_seen = []  # list of (step, hint)
    for i in raw_idx:
        h = hints[i]
        if h == last_hint:
            streak += 1
        else:
            streak = 1
            last_hint = h
        longest = max(longest, streak)
        if any(hh == h and (i - j) * EVENT_INTERVAL_MS <= 30000 for j, hh in raw_seen[-12:]):
            repeat30 += 1
        if any(hh == h and (i - j) * EVENT_INTERVAL_MS <= 60000 for j, hh in raw_seen[-24:]):
            repeat60 += 1
        raw_seen.append((i, h))

    # proposed presentation filter (does NOT change the gate or EmbodiedBody here)
    def apply_filter(min_interval_ms, same_hint_lockout_ms):
        accepted = []
        last_accept_ms = -10**12
        last_hint_accept_ms = {}
        for i in raw_idx:
            t = i * EVENT_INTERVAL_MS
            h = hints[i]
            if t - last_accept_ms < min_interval_ms:
                continue
            if h in last_hint_accept_ms and t - last_hint_accept_ms[h] < same_hint_lockout_ms:
                continue
            accepted.append(i)
            last_accept_ms = t
            last_hint_accept_ms[h] = t
        return accepted

    accepted = apply_filter(PROPOSED_MIN_INTERVAL_MS, PROPOSED_SAME_HINT_LOCKOUT_MS)
    filter_sensitivity = {}
    for fname, (mi, lk) in FILTER_OPTIONS.items():
        acc_i = apply_filter(mi, lk)
        filter_sensitivity[fname] = {
            "min_interval_ms": mi,
            "same_hint_lockout_ms": lk,
            "accepted_count": len(acc_i),
            "accepted_per_10min": round(len(acc_i) / max(1e-9, n * EVENT_INTERVAL_MS / 600000.0), 3),
            "reduction_vs_raw": round(1.0 - len(acc_i) / max(1, len(raw_idx)), 4) if raw_idx else 0.0,
            "accepted_hint_counts": dict(Counter(hints[i] for i in acc_i)),
        }

    raw_clip_ms = sum(HINT_TO_CLIP[h]["duration_ms"] for h in raw_hints)
    acc_clip_ms = sum(HINT_TO_CLIP[hints[i]]["duration_ms"] for i in accepted)
    accepted_hints = [hints[i] for i in accepted]
    return {
        "events": n,
        "raw_silent_count": len(raw_idx),
        "raw_silent_rate": round(len(raw_idx) / max(1, n), 4),
        "raw_per_10min": round(len(raw_idx) / max(1e-9, n * EVENT_INTERVAL_MS / 600000.0), 3),
        "raw_hint_counts": dict(hint_counts),
        "raw_consecutive_same_hint_pairs": consec_same,
        "raw_same_hint_within_30s_events": repeat30,
        "raw_same_hint_within_60s_events": repeat60,
        "raw_longest_same_hint_streak": longest,
        "raw_silent_clip_seconds_total": round(raw_clip_ms / 1000.0, 2),
        "proposed_filter": {
            "min_interval_ms": PROPOSED_MIN_INTERVAL_MS,
            "same_hint_lockout_ms": PROPOSED_SAME_HINT_LOCKOUT_MS,
            "accepted_count": len(accepted),
            "accepted_rate_of_events": round(len(accepted) / max(1, n), 4),
            "accepted_per_10min": round(len(accepted) / max(1e-9, n * EVENT_INTERVAL_MS / 600000.0), 3),
            "accepted_silent_clip_seconds_total": round(acc_clip_ms / 1000.0, 2),
            "accepted_hint_counts": dict(Counter(accepted_hints)),
            "reduction_vs_raw": round(1.0 - len(accepted) / max(1, len(raw_idx)), 4) if raw_idx else 0.0,
        },
        "filter_sensitivity": filter_sensitivity,
    }


def main():
    X, y, rows = ind.load_csv()
    pred, probs = ec.mlp_predict_guarded(X)
    hint_all = [pick_hint(X[i]) for i in range(len(X))]
    intensity_all = [emotion_intensity(X[i]) for i in range(len(X))]

    # Overall silent outcomes
    raw_silent_idx = [i for i, p in enumerate(pred) if p == ec.SILENT_EMBODIED]
    hint_counts = Counter(hint_all[i] for i in raw_silent_idx)

    # Scene-fit / alignment against authored expected hints
    aligned = 0
    aligned_den = 0
    align_by_cat = defaultdict(lambda: {"aligned": 0, "den": 0})
    silent_expected_wrong = Counter()
    misalign_examples = Counter()
    for i in raw_silent_idx:
        r = rows[i]
        allowed = [h for h in r["expected_hints"].split("|") if h]
        if int(r["expected_label"]) == ec.SILENT_EMBODIED:
            if allowed:
                aligned_den += 1
                ok = hint_all[i] in allowed
                aligned += int(ok)
                align_by_cat[r["category"]]["den"] += 1
                align_by_cat[r["category"]]["aligned"] += int(ok)
                if not ok:
                    misalign_examples[f"{r['scenario']}->{hint_all[i]}"] += 1
        else:
            silent_expected_wrong[ec.LABELS[int(r["expected_label"])]] += 1
            misalign_examples[f"expected_{ec.LABELS[int(r['expected_label'])]}:{r['scenario']}"] += 1

    # Long quiet restraint specifically
    quiet_stream_idx = [i for i, r in enumerate(rows) if r["scenario"] == "quiet_stream"]
    quiet_pred = Counter(ec.LABELS[pred[i]] for i in quiet_stream_idx)
    long_quiet_idx = [i for i, r in enumerate(rows) if r["category"] == "long_quiet"]
    long_quiet_pred = Counter(ec.LABELS[pred[i]] for i in long_quiet_idx)

    # Emotion intensity by predicted action and by hint (for silent outcomes)
    by_pred = {ec.LABELS[c]: extent([intensity_all[i] for i in range(len(y)) if pred[i] == c]) for c in range(3)}
    by_hint = {
        h: extent([intensity_all[i] for i in raw_silent_idx if hint_all[i] == h])
        for h in sorted(set(hint_all[i] for i in raw_silent_idx))
    }
    silent_intensities = [intensity_all[i] for i in raw_silent_idx]
    low_intensity_silent = int(sum(v < 0.25 for v in silent_intensities))
    high_intensity_silent = int(sum(v >= 0.65 for v in silent_intensities))

    # Per-category sequence simulations and whole-independent-set simulation
    category_results = {}
    for cat in sorted(set(r["category"] for r in rows)):
        idx = [i for i, r in enumerate(rows) if r["category"] == cat]
        sub_rows = [rows[i] for i in idx]
        sub_pred = [pred[i] for i in idx]
        sub_hints = [hint_all[i] for i in idx]
        res = simulate_sequence(sub_rows, sub_pred, sub_hints)
        res["label_expected_counts"] = dict(Counter(rows[i]["expected_label_name"] for i in idx))
        res["pred_counts"] = dict(Counter(ec.LABELS[pred[i]] for i in idx))
        # alignment computed on this category
        a, d = align_by_cat.get(cat, {"aligned": 0, "den": 0}).values()
        res["hint_alignment_within_expected_silent"] = {
            "aligned": int(a), "den": int(d), "rate": round(a / d, 4) if d else None
        }
        category_results[cat] = res

    # Whole-set simulation (treat rows as one synthetic event stream at 5 s cadence).
    whole_sim = simulate_sequence(rows, pred, hint_all)
    # Also report the quiet-stream-only raw false silent rate.
    quiet_silent = int(sum(pred[i] == ec.SILENT_EMBODIED for i in quiet_stream_idx))

    report = {
        "schema": "engawa-spontaneous-gate-silent-body-eval-v1",
        "note": (
            "Offline synthetic simulation on independent_eval.csv; assumes one gate evaluation per "
            "5 seconds. Hint-to-clip mapping is a proposal referencing existing Phase 12 EmbodiedBody "
            "catalogue ids; no Android device run or EmbodiedBody modification was performed here."
        ),
        "event_interval_ms_assumed": EVENT_INTERVAL_MS,
        "hint_to_clip_proposal": HINT_TO_CLIP,
        "overall": {
            "events": int(len(y)),
            "pred_counts": dict(Counter(ec.LABELS[p] for p in pred)),
            "raw_silent_count": len(raw_silent_idx),
            "raw_silent_rate": round(len(raw_silent_idx) / len(y), 4),
            "raw_per_10min": round(len(raw_silent_idx) / (len(y) * EVENT_INTERVAL_MS / 600000.0), 3),
            "hint_counts": dict(hint_counts),
            "unique_hints": len(hint_counts),
            "scene_alignment_within_expected_silent": {
                "aligned": aligned, "den": aligned_den,
                "rate": round(aligned / aligned_den, 4) if aligned_den else None,
            },
            "silent_on_expected_speak": int(silent_expected_wrong.get("SPEAK", 0)),
            "silent_on_expected_ignore": int(silent_expected_wrong.get("IGNORE", 0)),
            "misalignment_examples": dict(misalign_examples.most_common(12)),
            "emotion_intensity_proxy": {
                "formula": "0.40*occ_intensity + 0.30*occ_arousal + 0.30*max(occ_valence_abs, expectation_gap)",
                "by_predicted_class": by_pred,
                "silent_by_hint": by_hint,
                "silent_low_intensity_lt_0_25": low_intensity_silent,
                "silent_high_intensity_ge_0_65": high_intensity_silent,
            },
        },
        "long_quiet_restraint": {
            "quiet_stream_events": len(quiet_stream_idx),
            "quiet_stream_pred_counts": dict(quiet_pred),
            "quiet_stream_false_silent_rate": round(quiet_silent / max(1, len(quiet_stream_idx)), 4),
            "long_quiet_category_pred_counts": dict(long_quiet_pred),
        },
        "proposed_filter_note": "The proposed filter is a design recommendation for integration, not an implemented Android change.",
        "whole_stream_simulation": whole_sim,
        "by_category": category_results,
    }
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT}")
    print("overall raw silent:", report["overall"]["raw_silent_count"], report["overall"]["raw_silent_rate"],
          "per10min", report["overall"]["raw_per_10min"], "hints", report["overall"]["hint_counts"])
    print("alignment:", report["overall"]["scene_alignment_within_expected_silent"])
    print("silent on expected SPEAK/IGNORE:", report["overall"]["silent_on_expected_speak"],
          report["overall"]["silent_on_expected_ignore"])
    print("intensity by pred:", by_pred)
    print("quiet stream false silent:", report["long_quiet_restraint"])
    print("whole stream raw -> proposed accepted:", whole_sim["raw_silent_count"], "->",
          whole_sim["proposed_filter"]["accepted_count"], "reduction", whole_sim["proposed_filter"]["reduction_vs_raw"])


if __name__ == "__main__":
    main()
