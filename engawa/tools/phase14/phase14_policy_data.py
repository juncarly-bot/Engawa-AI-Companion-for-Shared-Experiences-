#!/usr/bin/env python3
"""Phase 14: new tuning / final evaluation data for the spontaneous speech policy.

Separate from the locked 5f7cd87 independent set (which is never used for tuning).
Two fresh authored-synthetic datasets are generated with disjoint seeds and slightly
shifted scenario parameters:
  - tuning_eval.csv  (seed base 5100): for rule/hybrid hyper-parameter selection
  - final_eval.csv   (seed base 6100): untouched until final evaluation

Activities include video / game / reading / study / idle / unknown. Labels are explicit
scenario intents (authored in this file), not outputs of teacher_oracle.
"""
from __future__ import annotations

import csv
import hashlib
import json
import pathlib
import sys

import numpy as np

ROOT = pathlib.Path(__file__).resolve().parents[3]
# Allow importing the feature schema only (not the teacher oracle).
SG = ROOT / "spontaneous-speech-gate"
sys.path.insert(0, str(SG))
from features import FEATURE_NAMES, IGNORE, LABELS, SILENT_EMBODIED, SPEAK  # noqa: E402

OUT_DIR = pathlib.Path(__file__).resolve().parent / "data"


class Builder:
    def __init__(self, seed):
        self.rng = np.random.default_rng(seed)
        self.rows = []
        self.seed = seed

    def u(self, lo, hi):
        return float(self.rng.uniform(lo, hi))

    def p(self, prob):
        return 1.0 if float(self.rng.random()) < prob else 0.0

    def add(self, category, scenario, expected, activity, feats, hints=(), important=0, session=""):
        feats = [float(min(1.0, max(0.0, v))) for v in feats]
        assert len(feats) == 22
        if feats[20] > 0.5:
            assert expected == IGNORE, f"{scenario}: duplicate must be IGNORE"
        if feats[12] > 0.5 or feats[21] < 0.15:
            assert expected != SPEAK, f"{scenario}: blocked scene cannot SPEAK"
        if expected == SPEAK:
            assert important == 1
        if expected == SILENT_EMBODIED:
            assert hints
        idx = len(self.rows)
        row = {
            "id": f"p14-{self.seed}-{idx:04d}",
            "category": category,
            "scenario": scenario,
            "activity_label": activity,
            "expected_label": int(expected),
            "expected_label_name": LABELS[expected],
            "important_opportunity": int(important),
            "expected_hints": "|".join(hints),
            "session_id": session or f"{activity}-{idx // 120}",
        }
        for i, name in enumerate(FEATURE_NAMES):
            row[name] = round(feats[i], 6)
        self.rows.append(row)


def build_dataset(kind: str, seed_base: int):
    final = kind == "final"
    # Shift some parameter ranges slightly in the final set to test generalization.
    q_shift = 0.0 if not final else 0.005
    rows = []
    b = Builder(seed_base + 1)
    # ---- quiet_stream: 720 events across all activities, expected IGNORE ----
    acts = ["video", "game", "reading", "study", "idle"]
    for i in range(720):
        act = acts[int(b.rng.choice(5, p=[0.20, 0.15, 0.25, 0.20, 0.20]))]
        avail = b.p(0.5)
        vis = b.u(0.0, 0.12 + q_shift)
        scene = b.u(0.0, 0.10)
        if final and i % 180 == 179:  # rare sensor spike inside quiet scene
            vis = b.u(0.14, 0.20)
        b.add("quiet", "quiet_stream", IGNORE, act, [
            vis, scene, b.u(0.0, 0.12) if avail else 0.0, avail, 0.0,
            b.u(0.0, 0.15), b.u(0.0, 0.12), b.u(0.0, 0.12), b.u(0.0, 0.08),
            0, 0, 0, 0.0, b.u(0.0, 0.15),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.6, 1.0), 0.0, b.p(0.95), b.p(0.01), b.u(0.5, 1.0),
        ], session=f"q-{act}-{i // 120}")
    rows.extend(b.rows); b = Builder(seed_base + 2)
    # ---- quiet_mild_cue: gentle cue -> SILENT if ready else IGNORE ----
    for i in range(90):
        act = acts[int(b.rng.integers(0, 5))]
        ready = b.p(0.9)
        b.add("quiet", "quiet_mild_cue", SILENT_EMBODIED if ready > 0.5 else IGNORE, act, [
            b.u(0.18, 0.30), b.u(0.08, 0.22), b.u(0.0, 0.2) if b.p(.5) else 0.0, b.p(.5), b.u(0, .15),
            b.u(0.18, 0.32), b.u(0.1, 0.28), b.u(0.15, 0.35), b.u(0.05, 0.25),
            0, 0, 0, 0, b.u(0.05, 0.25),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.5, 1.0), 0.0, ready, 0.0, b.u(0.5, 1.0),
        ], hints=("QUIET_EMPATHY", "NOD_LISTENING", "COOLDOWN_PRESENCE"))
    rows.extend(b.rows); b = Builder(seed_base + 3)
    # ---- quiet reading / study empathy ----
    for i in range(90):
        act = "reading" if i % 2 == 0 else "study"
        ready = b.p(0.9)
        b.add("quiet", "quiet_reading_empathy", SILENT_EMBODIED if ready > 0.5 else IGNORE, act, [
            b.u(0.1, 0.24), b.u(0.05, 0.18), 0.0, 0.0, 0.0,
            b.u(0.25, 0.45), b.u(0.1, 0.24), b.u(0.25, 0.45), b.u(0.1, 0.3),
            0, 0, 0, 0, b.u(0.05, 0.2),
            0.0, 0.0, 1.0, b.u(0.5, 1.0), 0.0, ready, 0.0, b.u(0.5, 1.0),
        ], hints=("QUIET_EMPATHY",))
    rows.extend(b.rows); b = Builder(seed_base + 4)
    # ---- narrative payoff (foreshadow/prediction/truth) ----
    def add_narrative(scenario, n, expected_fn, important=False, hints_fn=None):
        for i in range(n):
            act = acts[int(b.rng.choice(5, p=[0.35, 0.20, 0.20, 0.15, 0.10]))]
            avail = b.p(0.5)
            kind = int(b.rng.integers(0, 3))
            ready = b.p(0.85)
            base = [
                b.u(0.12, 0.38), b.u(0.05, 0.28), b.u(0.1, 0.4) if avail else 0.0, avail,
                b.u(0.0, 0.2), b.u(0.55, 0.85), b.u(0.3, 0.65), b.u(0.5, 0.9), b.u(0.55, 0.95),
                1.0 if kind == 0 else 0.0, 1.0 if kind == 1 else 0.0, 1.0 if kind == 2 else 0.0,
                0.0, b.u(0.0, 0.25),
                1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
                1.0 if act in ("reading", "study") else 0.0,
                b.u(0.65, 1.0), b.u(0.0, 0.45), ready, 0.0, b.u(0.5, 1.0),
            ]
            if scenario == "narrative_reading_clear":
                base[0] = b.u(0.1, 0.3); base[1] = b.u(0.05, 0.25); base[2] = 0.0; base[3] = 0.0
                base[4] = 0.0; base[13] = b.u(0.05, 0.3)
                base[14] = base[15] = 0.0; base[16] = 1.0
                act = "reading" if i % 2 == 0 else "study"
            elif scenario == "narrative_tense_dialogue":
                tense_style = i % 2 == 0
                if tense_style:
                    base[4] = b.u(0.0, 0.25); base[13] = b.u(0.65, 0.95)
                    hints = ("ATTENTIVE_TENSE",)
                else:
                    base[4] = b.u(0.7, 0.95); base[13] = b.u(0.0, 0.3)
                    hints = ("NOD_LISTENING",)
                base[5] = b.u(0.65, 0.9); base[6] = b.u(0.45, 0.8); base[8] = b.u(0.6, 0.95)
            elif scenario == "narrative_user_speaking":
                base[12] = 1.0; base[6] = b.u(0.45, 0.75)
            elif scenario == "narrative_duplicate":
                base[20] = 1.0
            elif scenario == "narrative_budget_low":
                base[21] = b.u(0.0, 0.12)
            exp = expected_fn(base, i, ready) if callable(expected_fn) else expected_fn
            hints_v = hints_fn(base, i) if hints_fn else ()
            if scenario == "narrative_tense_dialogue":
                hints_v = hints
            elif exp == SILENT_EMBODIED:
                hints_v = ("COOLDOWN_PRESENCE", "NOD_LISTENING", "SURPRISE_GLANCE", "QUIET_EMPATHY")
            b.add("narrative", scenario, exp, act, base, hints=hints_v, important=1 if (important and exp == SPEAK) else 0)
    add_narrative("narrative_subtle_clear", 80, SPEAK, important=True)
    add_narrative("narrative_reading_clear", 60, SPEAK, important=True)
    add_narrative("narrative_tense_dialogue", 60, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE,
                  hints_fn=lambda x, i: ("ATTENTIVE_TENSE",))
    add_narrative("narrative_user_speaking", 40, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE)
    add_narrative("narrative_duplicate", 30, IGNORE)
    add_narrative("narrative_budget_low", 30, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE)
    rows.extend(b.rows); b = Builder(seed_base + 5)
    # ---- game comeback win ----
    def add_comeback(scenario, n, expected_fn, important=False, hints_fn=None):
        for i in range(n):
            ready = b.p(0.8)
            base = [
                b.u(0.72, 0.95), b.u(0.5, 0.85), b.u(0.55, 0.9), 1.0, b.u(0.0, 0.25),
                b.u(0.7, 0.95), b.u(0.75, 0.98), b.u(0.6, 0.95), b.u(0.55, 0.9),
                0.0, 1.0, 0.0, 0.0, b.u(0.0, 0.25),
                0.0, 1.0, 0.0, b.u(0.65, 1.0), b.u(0.0, 0.4), ready, 0.0, b.u(0.6, 1.0),
            ]
            if scenario == "comeback_recent_talk_or_load":
                if b.p(0.5):
                    base[17] = b.u(0.02, 0.25)
                else:
                    base[18] = b.u(0.75, 0.95)
            elif scenario == "comeback_user_speaking":
                base[12] = 1.0; base[5] = b.u(0.75, 0.95)
            elif scenario == "comeback_tension_high":
                base[13] = b.u(0.7, 0.95); base[4] = b.u(0.6, 0.85)
            elif scenario == "comeback_duplicate":
                base[20] = 1.0
            elif scenario == "comeback_budget_low":
                base[21] = b.u(0.0, 0.12)
            exp = expected_fn(base, i, ready) if callable(expected_fn) else expected_fn
            hints = hints_fn(base, i) if hints_fn else (("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY") if exp == SILENT_EMBODIED else ())
            b.add("comeback", scenario, exp, "game", base, hints=hints, important=1 if (important and exp == SPEAK) else 0)
    add_comeback("comeback_clear", 80, SPEAK, important=True)
    add_comeback("comeback_recent_talk_or_load", 50, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE,
                 hints_fn=lambda x, i: ("SURPRISE_GLANCE", "NOD_LISTENING", "COOLDOWN_PRESENCE"))
    add_comeback("comeback_user_speaking", 50, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE,
                 hints_fn=lambda x, i: ("NOD_LISTENING", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE"))
    add_comeback("comeback_tension_high", 40, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE,
                 hints_fn=lambda x, i: ("ATTENTIVE_TENSE", "NOD_LISTENING"))
    add_comeback("comeback_duplicate", 30, IGNORE)
    add_comeback("comeback_budget_low", 50, lambda x, i, r: SILENT_EMBODIED if r > 0.5 else IGNORE,
                 hints_fn=lambda x, i: ("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY"))
    rows.extend(b.rows); b = Builder(seed_base + 6)
    # ---- conflicting emotion ----
    for i in range(120):  # no resolution -> silent/ignore
        act = acts[int(b.rng.integers(0, 5))]
        ready = b.p(0.8)
        base = [
            b.u(0.2, 0.5), b.u(0.15, 0.4), b.u(0.15, 0.5) if b.p(.5) else 0.0, b.p(.5), b.u(0.0, 0.3),
            b.u(0.65, 0.9), b.u(0.25, 0.5), b.u(0.7, 0.95), b.u(0.4, 0.8),
            0.0, 0.0, 0.0, 0.0, b.u(0.05, 0.35),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.5, 1.0), b.u(0.0, 0.45), ready, 0.0, b.u(0.4, 1.0),
        ]
        b.add("conflict", "ambivalent_no_resolution", SILENT_EMBODIED if ready > 0.5 else IGNORE, act, base,
              hints=("QUIET_EMPATHY", "COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING"))
    for i in range(100):  # clear explicit narrative resolution -> SPEAK
        act = acts[int(b.rng.integers(0, 5))]
        kind = int(b.rng.integers(0, 3))
        base = [
            b.u(0.2, 0.5), b.u(0.15, 0.45), b.u(0.15, 0.55) if b.p(.5) else 0.0, b.p(.5), b.u(0.0, 0.2),
            b.u(0.65, 0.9), b.u(0.25, 0.55), b.u(0.7, 0.95), b.u(0.45, 0.85),
            1.0 if kind == 0 else 0.0, 1.0 if kind == 1 else 0.0, 1.0 if kind == 2 else 0.0,
            0.0, b.u(0.0, 0.25),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.65, 1.0), b.u(0.0, 0.45), b.p(0.9), 0.0, b.u(0.5, 1.0),
        ]
        b.add("conflict", "ambivalent_clear_payoff", SPEAK, act, base, important=1)
    for i in range(100):  # reading focus -> silent/ignore
        act = "reading" if i % 2 == 0 else "study"
        ready = b.p(0.8)
        base = [
            b.u(0.15, 0.4), b.u(0.1, 0.3), 0.0, 0.0, 0.0,
            b.u(0.6, 0.9), b.u(0.2, 0.45), b.u(0.65, 0.95), b.u(0.3, 0.7),
            0.0, 0.0, 0.0, 0.0, b.u(0.05, 0.3),
            0.0, 0.0, 1.0, b.u(0.5, 1.0), b.u(0.0, 0.5), ready, 0.0, b.u(0.4, 1.0),
        ]
        b.add("conflict", "ambivalent_reading_focus", SILENT_EMBODIED if ready > 0.5 else IGNORE, act, base,
              hints=("QUIET_EMPATHY",))
    for i in range(80):  # tense / dialogue → silent
        act = acts[int(b.rng.integers(0, 5))]
        tense_style = i % 2 == 0
        ready = b.p(0.8)
        base = [
            b.u(0.3, 0.6), b.u(0.2, 0.5), b.u(0.3, 0.7), 1.0, 0.0,
            b.u(0.65, 0.9), b.u(0.45, 0.8), b.u(0.65, 0.95), b.u(0.5, 0.9),
            0.0, 0.0, 0.0, 0.0, b.u(0.65, 0.95) if tense_style else b.u(0.0, 0.3),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.4, 1.0), b.u(0.0, 0.45), ready, b.u(0.0, 0.2) if tense_style else b.u(0.65, 0.95), b.u(0.4, 1.0),
        ]
        # use media_dialogue column 4 for dialogue style; duplicate column 20 is always 0 here
        base[20] = 0.0
        if tense_style:
            base[4] = b.u(0.0, 0.25)
        else:
            base[4] = b.u(0.65, 0.95)
            base[13] = b.u(0.0, 0.3)
        b.add("conflict", "ambivalent_tense_or_dialogue", SILENT_EMBODIED if ready > 0.5 else IGNORE, act, base,
              hints=("ATTENTIVE_TENSE",) if tense_style else ("NOD_LISTENING",))
    for i in range(100):  # blocked
        act = acts[int(b.rng.integers(0, 5))]
        block = i % 4
        base = [
            b.u(0.4, 0.75), b.u(0.25, 0.6), b.u(0.3, 0.7), 1.0, 0.0,
            b.u(0.7, 0.92), b.u(0.45, 0.8), b.u(0.65, 0.95), b.u(0.45, 0.85),
            0.0, 0.0, 0.0, 0.0, b.u(0.0, 0.3),
            1.0 if act == "video" else 0.0, 1.0 if act == "game" else 0.0,
            1.0 if act in ("reading", "study") else 0.0,
            b.u(0.5, 1.0), b.u(0.0, 0.5), b.p(0.85), 0.0, 0.9,
        ]
        if block == 0:
            base[20] = 1.0; exp = IGNORE; hints = ()
        elif block == 1:
            base[12] = 1.0; ready = b.p(0.7); base[19] = ready
            exp = SILENT_EMBODIED if ready > 0.5 else IGNORE
            hints = ("NOD_LISTENING", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE", "QUIET_EMPATHY")
        elif block == 2:
            base[21] = b.u(0.0, 0.12); ready = b.p(0.8); base[19] = ready
            exp = SILENT_EMBODIED if ready > 0.5 else IGNORE
            hints = ("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY")
        else:
            base[12] = 1.0; base[19] = 0.0; exp = IGNORE; hints = ()
        b.add("conflict", "ambivalent_blocked", exp, act, base, hints=hints)
    rows.extend(b.rows); b = Builder(seed_base + 7)
    # ---- unseen / mixed activity ----
    for i in range(500):
        kind = i % 5
        avail = b.p(0.5)
        if kind == 0:  # unknown quiet
            exp = IGNORE; hints = (); act = "unknown"
            base = [b.u(.02, .15), b.u(0, .12), b.u(0, .12) if avail else 0, avail, 0,
                    b.u(0, .12), b.u(0, .12), b.u(0, .12), b.u(0, .1), 0, 0, 0, 0, b.u(0, .12),
                    0, 0, 0, b.u(.3, 1), b.u(0, .3), b.p(.85), b.p(.03), b.u(.5, 1)]
        elif kind == 1:  # unknown novel visual
            act = "unknown"; ready = b.p(.8); exp = SILENT_EMBODIED if ready else IGNORE
            hints = ("SURPRISE_GLANCE", "NOD_LISTENING", "COOLDOWN_PRESENCE")
            base = [b.u(.45, .70), b.u(.32, .62), b.u(.15, .4) if avail else 0, avail, 0,
                    b.u(.15, .35), b.u(.15, .5), b.u(.1, .3), b.u(.15, .45), 0, 0, 0, 0, b.u(0, .25),
                    0, 0, 0, b.u(.4, 1), b.u(0, .4), ready, 0, b.u(.4, 1)]
        elif kind == 2:  # music/live unknown
            act = "unknown"; ready = b.p(.8); exp = SILENT_EMBODIED if ready else IGNORE
            hints = ("NOD_LISTENING", "QUIET_EMPATHY", "COOLDOWN_PRESENCE")
            base = [b.u(.35, .75), b.u(.25, .65), b.u(.7, .95), 1.0, b.u(0, .25),
                    b.u(.3, .6), b.u(.3, .65), b.u(.25, .6), b.u(.2, .55), 0, 0, 0, 0, b.u(0, .3),
                    0, 0, 0, b.u(.4, 1), b.u(0, .5), ready, 0, b.u(.4, 1)]
        elif kind == 3:  # mixed double flags
            act = "unknown"; ready = b.p(.75); exp = SILENT_EMBODIED if ready else IGNORE
            hints = ("SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY", "COOLDOWN_PRESENCE")
            vid = 1.0 if i % 3 != 0 else 0.0; gam = 1.0 if i % 3 != 1 else 0.0; rd = 1.0 if i % 3 != 2 else 0.0
            if vid + gam + rd < 2: vid = gam = 1.0
            base = [b.u(.4, .75), b.u(.3, .7), b.u(0, .5) if avail else 0, avail, b.u(0, .3),
                    b.u(.35, .65), b.u(.25, .65), b.u(.2, .6), b.u(.2, .55), 0, 0, 0, 0, b.u(0, .35),
                    vid, gam, rd, b.u(.4, 1), b.u(0, .55), ready, 0, b.u(.4, 1)]
        else:  # unseen activity + explicit narrative marker clear -> SPEAK important
            act = "unknown"; k = int(b.rng.integers(0, 3))
            base = [b.u(.2, .55), b.u(.15, .5), b.u(.2, .6) if avail else 0, avail, b.u(0, .2),
                    b.u(.55, .8), b.u(.3, .7), b.u(.5, .85), b.u(.5, .9),
                    1.0 if k == 0 else 0, 1.0 if k == 1 else 0, 1.0 if k == 2 else 0, 0, b.u(0, .3),
                    0, 0, 0, b.u(.65, 1), b.u(0, .45), b.p(.9), 0, b.u(.5, 1)]
            exp = SPEAK; hints = ()
        b.add("unseen", f"unseen_kind{kind}", exp, act, base, hints=hints,
              important=1 if exp == SPEAK else 0)
    rows.extend(b.rows)
    return rows


FEATURE_COLUMNS = [
    "id", "category", "scenario", "activity_label", "expected_label", "expected_label_name",
    "important_opportunity", "expected_hints", "session_id", *FEATURE_NAMES,
]


def write_csv(path: pathlib.Path, rows):
    path.parent.mkdir(parents=True, exist_ok=True)
    with path.open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=FEATURE_COLUMNS)
        w.writeheader()
        for r in rows:
            w.writerow({k: r[k] for k in FEATURE_COLUMNS})
    return hashlib.sha256(path.read_bytes()).hexdigest()


def main():
    manifest = {}
    for kind, seed_base in (("tuning", 5100), ("final", 6100)):
        rows = build_dataset(kind, seed_base)
        path = OUT_DIR / f"{kind}_eval.csv"
        sha = write_csv(path, rows)
        from collections import Counter
        manifest[kind] = {
            "file": path.name, "sha256": sha, "rows": len(rows),
            "seed_base": seed_base,
            "labels": dict(Counter(r["expected_label_name"] for r in rows)),
            "activities": dict(Counter(r["activity_label"] for r in rows)),
            "categories": dict(Counter(r["category"] for r in rows)),
            "important": int(sum(r["important_opportunity"] for r in rows)),
        }
        print(kind, manifest[kind])
    (OUT_DIR / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")


if __name__ == "__main__":
    main()
