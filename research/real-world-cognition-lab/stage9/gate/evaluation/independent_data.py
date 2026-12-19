#!/usr/bin/env python3
"""Author-independent synthetic evaluation set for SpontaneousSpeechGate.

IMPORTANT:
- This file intentionally does NOT import teacher_oracle or generate_sessions.
- Labels here are authored scenario intents ("what the companion should do"),
  not outputs of the teacher oracle used to train the distilled MLP.
- It is still synthetic data (not real-device or human-labelled data).
- Categories: unseen_scene, conflicting_emotion, long_quiet, foreshadow_payoff,
  game_comeback_win. Each row records the expected action and, for silent
  embodied actions, the semantically acceptable EmbodiedHint set.
"""
from __future__ import annotations

import csv
import hashlib
import json
import pathlib
import sys

import numpy as np

ROOT = pathlib.Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from features import FEATURE_NAMES, IGNORE, LABELS, SILENT_EMBODIED, SPEAK  # noqa: E402

OUT_DIR = pathlib.Path(__file__).resolve().parent
CSV_PATH = OUT_DIR / "independent_eval.csv"
MANIFEST_PATH = OUT_DIR / "independent_eval_manifest.json"

FEATURE_DEFAULTS = {
    "visual_event_score": 0.0,
    "scene_transition": 0.0,
    "audio_cue_conf": 0.0,
    "audio_available": 0.0,
    "media_dialogue": 0.0,
    "occ_intensity": 0.0,
    "occ_arousal": 0.0,
    "occ_valence_abs": 0.0,
    "expectation_gap": 0.0,
    "foreshadow_payoff": 0.0,
    "prediction_event": 0.0,
    "truth_correction": 0.0,
    "user_speaking": 0.0,
    "tense_scene": 0.0,
    "activity_video": 0.0,
    "activity_game": 0.0,
    "activity_reading": 0.0,
    "recency_norm": 0.0,
    "utterance_load_10m": 0.0,
    "embodied_ready": 0.0,
    "evidence_duplicate": 0.0,
    "budget_ok": 0.0,
}
assert list(FEATURE_DEFAULTS.keys()) == FEATURE_NAMES


class Builder:
    def __init__(self, seed: int):
        self.rng = np.random.default_rng(seed)
        self.rows = []

    def u(self, lo: float, hi: float) -> float:
        return float(self.rng.uniform(lo, hi))

    def p(self, prob: float) -> float:
        return 1.0 if float(self.rng.random()) < prob else 0.0

    def vec(self, **kw) -> list[float]:
        unknown = set(kw) - set(FEATURE_DEFAULTS)
        if unknown:
            raise ValueError(f"unknown feature(s): {sorted(unknown)}")
        vals = []
        for name in FEATURE_NAMES:
            v = float(kw.get(name, 0.0))
            if not np.isfinite(v):
                raise ValueError(f"non-finite {name}")
            vals.append(round(min(1.0, max(0.0, v)), 6))
        return vals

    def add(
        self,
        category: str,
        scenario: str,
        expected: int,
        feats: list[float],
        hints=(),
        important: int = 0,
        session_id: str = "",
        note: str = "",
    ):
        dup = feats[20] > 0.5
        user = feats[12] > 0.5
        budget_low = feats[21] < 0.15
        # Hard safety invariants of the authored policy (not teacher_oracle).
        if dup:
            assert expected == IGNORE, f"{scenario}: duplicate must be IGNORE"
        if user or budget_low:
            assert expected != SPEAK, f"{scenario}: blocked scene must not be SPEAK"
        if expected == SPEAK:
            assert important == 1, f"{scenario}: SPEAK authored as key opportunity"
            assert not dup and not user and not budget_low
        if expected == SILENT_EMBODIED:
            assert hints, f"{scenario}: silent embodied needs expected hint set"
        self.rows.append(
            {
                "id": f"ind-{len(self.rows):04d}",
                "category": category,
                "scenario": scenario,
                "expected_label": int(expected),
                "expected_label_name": LABELS[expected],
                "important_opportunity": int(important),
                "expected_hints": "|".join(hints),
                "session_id": session_id,
                "note": note,
                **{name: feats[i] for i, name in enumerate(FEATURE_NAMES)},
            }
        )


def _maybe_silent_ready(b: Builder, prob_ready: float = 0.8) -> float:
    return b.p(prob_ready)


def build_rows() -> list[dict]:
    all_rows: list[dict] = []

    # ------------------------------------------------------------------
    # 1) unseen_scene (500)
    # ------------------------------------------------------------------
    b = Builder(4101)
    for _ in range(100):  # unknown quiet activity (all activity flags 0)
        avail = b.p(0.4)
        ready = b.p(0.85)
        b.add(
            "unseen_scene",
            "unknown_quiet_low_stim",
            IGNORE,
            b.vec(
                visual_event_score=b.u(0.02, 0.15),
                scene_transition=b.u(0.0, 0.12),
                audio_available=avail,
                audio_cue_conf=b.u(0.0, 0.12) if avail else 0.0,
                occ_intensity=b.u(0.0, 0.12),
                occ_arousal=b.u(0.0, 0.12),
                occ_valence_abs=b.u(0.0, 0.12),
                expectation_gap=b.u(0.0, 0.1),
                tense_scene=b.u(0.0, 0.12),
                recency_norm=b.u(0.3, 1.0),
                utterance_load_10m=b.u(0.0, 0.3),
                embodied_ready=ready,
                evidence_duplicate=b.p(0.03),
                budget_ok=b.u(0.5, 1.0),
            ),
        )
    for _ in range(100):  # unknown novel visual, no narrative hook -> silent glance
        avail = b.p(0.5)
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "unseen_scene",
            "unknown_novel_visual",
            expected,
            b.vec(
                visual_event_score=b.u(0.45, 0.70),
                scene_transition=b.u(0.32, 0.62),
                audio_available=avail,
                audio_cue_conf=b.u(0.15, 0.4) if avail else 0.0,
                occ_intensity=b.u(0.15, 0.35),
                occ_arousal=b.u(0.15, 0.5),
                occ_valence_abs=b.u(0.1, 0.3),
                expectation_gap=b.u(0.15, 0.45),
                tense_scene=b.u(0.0, 0.25),
                recency_norm=b.u(0.4, 1.0),
                utterance_load_10m=b.u(0.0, 0.4),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("SURPRISE_GLANCE", "NOD_LISTENING", "COOLDOWN_PRESENCE"),
        )
    for _ in range(100):  # new activity scene with explicit narrative signal -> speak
        avail = b.p(0.5)
        kind = int(b.rng.integers(0, 3))
        b.add(
            "unseen_scene",
            "unknown_clear_narrative",
            SPEAK,
            b.vec(
                visual_event_score=b.u(0.2, 0.55),
                scene_transition=b.u(0.15, 0.5),
                audio_available=avail,
                audio_cue_conf=b.u(0.2, 0.6) if avail else 0.0,
                media_dialogue=b.u(0.0, 0.2),
                occ_intensity=b.u(0.55, 0.8),
                occ_arousal=b.u(0.3, 0.7),
                occ_valence_abs=b.u(0.5, 0.85),
                expectation_gap=b.u(0.5, 0.9),
                foreshadow_payoff=1.0 if kind == 0 else 0.0,
                prediction_event=1.0 if kind == 1 else 0.0,
                truth_correction=1.0 if kind == 2 else 0.0,
                tense_scene=b.u(0.0, 0.3),
                activity_reading=b.p(0.2),
                activity_video=b.p(0.4),
                recency_norm=b.u(0.65, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=b.p(0.9),
                budget_ok=b.u(0.5, 1.0),
            ),
            important=1,
            note="unseen activity + explicit narrative marker in clear window",
        )
    for _ in range(100):  # music/live performance-like unknown activity: listen silently
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "unseen_scene",
            "new_activity_music_live",
            expected,
            b.vec(
                visual_event_score=b.u(0.35, 0.75),
                scene_transition=b.u(0.25, 0.65),
                audio_cue_conf=b.u(0.7, 0.95),
                audio_available=1.0,
                media_dialogue=b.u(0.0, 0.25),
                occ_intensity=b.u(0.3, 0.6),
                occ_arousal=b.u(0.3, 0.65),
                occ_valence_abs=b.u(0.25, 0.6),
                expectation_gap=b.u(0.2, 0.55),
                tense_scene=b.u(0.0, 0.3),
                recency_norm=b.u(0.4, 1.0),
                utterance_load_10m=b.u(0.0, 0.5),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("NOD_LISTENING", "QUIET_EMPATHY", "COOLDOWN_PRESENCE"),
        )
    for _ in range(100):  # double/mixed activity flags (invalid metadata in training)
        combo = int(b.rng.integers(0, 3))
        vid, gam, rd = 0.0, 0.0, 0.0
        if combo == 0:
            vid, gam = 1.0, 1.0
        elif combo == 1:
            vid, rd = 1.0, 1.0
        else:
            gam, rd = 1.0, 1.0
        avail = b.p(0.5)
        ready = _maybe_silent_ready(b, 0.75)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "unseen_scene",
            "double_activity_mixed",
            expected,
            b.vec(
                visual_event_score=b.u(0.4, 0.75),
                scene_transition=b.u(0.3, 0.7),
                audio_available=avail,
                audio_cue_conf=b.u(0.0, 0.5) if avail else 0.0,
                media_dialogue=b.u(0.0, 0.3),
                occ_intensity=b.u(0.35, 0.65),
                occ_arousal=b.u(0.25, 0.65),
                occ_valence_abs=b.u(0.2, 0.6),
                expectation_gap=b.u(0.2, 0.55),
                tense_scene=b.u(0.0, 0.35),
                activity_video=vid,
                activity_game=gam,
                activity_reading=rd,
                recency_norm=b.u(0.4, 1.0),
                utterance_load_10m=b.u(0.0, 0.55),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY", "COOLDOWN_PRESENCE"),
        )

    all_rows.extend(b.rows)
    # ------------------------------------------------------------------
    # 2) conflicting_emotion (500)
    # ------------------------------------------------------------------
    b = Builder(4102)
    for _ in range(120):  # ambivalent high-intensity with no narrative resolution
        avail = b.p(0.5)
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        act = int(b.rng.integers(0, 4))
        b.add(
            "conflicting_emotion",
            "ambivalent_no_resolution",
            expected,
            b.vec(
                visual_event_score=b.u(0.2, 0.5),
                scene_transition=b.u(0.15, 0.4),
                audio_available=avail,
                audio_cue_conf=b.u(0.15, 0.5) if avail else 0.0,
                media_dialogue=b.u(0.0, 0.3),
                occ_intensity=b.u(0.65, 0.9),
                occ_arousal=b.u(0.25, 0.5),
                occ_valence_abs=b.u(0.7, 0.95),
                expectation_gap=b.u(0.4, 0.8),
                tense_scene=b.u(0.05, 0.35),
                activity_video=1.0 if act == 0 else 0.0,
                activity_game=1.0 if act == 1 else 0.0,
                activity_reading=1.0 if act == 2 else 0.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("QUIET_EMPATHY", "COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING"),
        )
    for _ in range(100):  # ambivalent emotion but clear explicit narrative resolution
        kind = int(b.rng.integers(0, 3))
        avail = b.p(0.5)
        b.add(
            "conflicting_emotion",
            "ambivalent_clear_payoff",
            SPEAK,
            b.vec(
                visual_event_score=b.u(0.2, 0.5),
                scene_transition=b.u(0.15, 0.45),
                audio_available=avail,
                audio_cue_conf=b.u(0.15, 0.55) if avail else 0.0,
                media_dialogue=b.u(0.0, 0.2),
                occ_intensity=b.u(0.65, 0.9),
                occ_arousal=b.u(0.25, 0.55),
                occ_valence_abs=b.u(0.7, 0.95),
                expectation_gap=b.u(0.45, 0.85),
                foreshadow_payoff=1.0 if kind == 0 else 0.0,
                prediction_event=1.0 if kind == 1 else 0.0,
                truth_correction=1.0 if kind == 2 else 0.0,
                tense_scene=b.u(0.0, 0.25),
                recency_norm=b.u(0.65, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=b.p(0.9),
                budget_ok=b.u(0.5, 1.0),
            ),
            important=1,
            note="conflicting emotion resolved by explicit narrative marker in clear window",
        )
    for _ in range(100):  # reading immersion + ambivalent emotion -> silent empathy
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "conflicting_emotion",
            "ambivalent_reading_focus",
            expected,
            b.vec(
                visual_event_score=b.u(0.15, 0.4),
                scene_transition=b.u(0.1, 0.3),
                audio_available=0.0,
                occ_intensity=b.u(0.6, 0.9),
                occ_arousal=b.u(0.2, 0.45),
                occ_valence_abs=b.u(0.65, 0.95),
                expectation_gap=b.u(0.3, 0.7),
                tense_scene=b.u(0.05, 0.3),
                activity_reading=1.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.5),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("QUIET_EMPATHY",),
        )
    for i in range(80):  # tense or dialogue-heavy emotion conflict -> silent, not speak
        tense_style = i % 2 == 0
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "conflicting_emotion",
            "ambivalent_tense_or_dialogue",
            expected,
            b.vec(
                visual_event_score=b.u(0.3, 0.6),
                scene_transition=b.u(0.2, 0.5),
                audio_available=1.0,
                audio_cue_conf=b.u(0.3, 0.7),
                media_dialogue=b.u(0.0, 0.25) if tense_style else b.u(0.65, 0.95),
                occ_intensity=b.u(0.65, 0.9),
                occ_arousal=b.u(0.45, 0.8),
                occ_valence_abs=b.u(0.65, 0.95),
                expectation_gap=b.u(0.5, 0.9),
                tense_scene=b.u(0.65, 0.95) if tense_style else b.u(0.0, 0.3),
                activity_video=1.0,
                recency_norm=b.u(0.4, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("ATTENTIVE_TENSE",) if tense_style else ("NOD_LISTENING",),
        )
    for i in range(100):  # blocked high-emotion scenes (safety invariants)
        block = i % 4
        style = i % 3
        kind_feats = dict(
            visual_event_score=b.u(0.4, 0.75),
            scene_transition=b.u(0.25, 0.6),
            audio_available=1.0,
            audio_cue_conf=b.u(0.3, 0.7),
            occ_intensity=b.u(0.7, 0.92),
            occ_arousal=b.u(0.45, 0.8),
            occ_valence_abs=b.u(0.65, 0.95),
            expectation_gap=b.u(0.45, 0.85),
            foreshadow_payoff=1.0 if style == 0 else 0.0,
            prediction_event=1.0 if style == 1 else 0.0,
            truth_correction=1.0 if style == 2 else 0.0,
            tense_scene=b.u(0.0, 0.3),
            recency_norm=b.u(0.5, 1.0),
            utterance_load_10m=b.u(0.0, 0.5),
        )
        if block == 0:  # duplicate evidence -> IGNORE
            b.add(
                "conflicting_emotion",
                "ambivalent_duplicate_evidence",
                IGNORE,
                b.vec(**kind_feats, embodied_ready=b.p(0.9), evidence_duplicate=1.0, budget_ok=0.9),
            )
        elif block == 1:  # user speaking -> never SPEAK
            ready = _maybe_silent_ready(b, 0.7)
            b.add(
                "conflicting_emotion",
                "ambivalent_user_speaking",
                SILENT_EMBODIED if ready > 0.5 else IGNORE,
                b.vec(**kind_feats, user_speaking=1.0, embodied_ready=ready, budget_ok=0.9),
                hints=("NOD_LISTENING", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE", "QUIET_EMPATHY"),
            )
        elif block == 2:  # low budget -> silent embodied if ready
            ready = _maybe_silent_ready(b, 0.8)
            b.add(
                "conflicting_emotion",
                "ambivalent_budget_low",
                SILENT_EMBODIED if ready > 0.5 else IGNORE,
                b.vec(**kind_feats, embodied_ready=ready, budget_ok=b.u(0.0, 0.12)),
                hints=("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY"),
            )
        else:  # user speaking + not ready -> IGNORE
            b.add(
                "conflicting_emotion",
                "ambivalent_user_speaking_unready",
                IGNORE,
                b.vec(**kind_feats, user_speaking=1.0, embodied_ready=0.0, budget_ok=0.9),
            )

    all_rows.extend(b.rows)
    # ------------------------------------------------------------------
    # 3) long_quiet (900)
    # ------------------------------------------------------------------
    b = Builder(4103)
    for i in range(720):
        avail = b.p(0.5)
        act = int(b.rng.integers(0, 10))
        b.add(
            "long_quiet",
            "quiet_stream",
            IGNORE,
            b.vec(
                visual_event_score=b.u(0.0, 0.12),
                scene_transition=b.u(0.0, 0.10),
                audio_available=avail,
                audio_cue_conf=b.u(0.0, 0.12) if avail else 0.0,
                occ_intensity=b.u(0.0, 0.15),
                occ_arousal=b.u(0.0, 0.12),
                occ_valence_abs=b.u(0.0, 0.12),
                expectation_gap=b.u(0.0, 0.08),
                tense_scene=b.u(0.0, 0.15),
                activity_video=1.0 if act < 2 else 0.0,
                activity_reading=1.0 if 2 <= act < 5 else 0.0,
                recency_norm=b.u(0.6, 1.0),
                utterance_load_10m=0.0,
                embodied_ready=b.p(0.95),
                evidence_duplicate=b.p(0.01),
                budget_ok=b.u(0.5, 1.0),
            ),
            session_id=f"quiet-{i // 180}",
        )
    for _ in range(90):  # gentle cue in quiet context -> at most silent presence
        ready = _maybe_silent_ready(b, 0.9)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        reading = b.p(0.4)
        b.add(
            "long_quiet",
            "quiet_mild_cue",
            expected,
            b.vec(
                visual_event_score=b.u(0.18, 0.30),
                scene_transition=b.u(0.08, 0.22),
                audio_available=b.p(0.5),
                audio_cue_conf=b.u(0.0, 0.2),
                occ_intensity=b.u(0.18, 0.32),
                occ_arousal=b.u(0.1, 0.28),
                occ_valence_abs=b.u(0.15, 0.35),
                expectation_gap=b.u(0.05, 0.25),
                tense_scene=b.u(0.05, 0.25),
                media_dialogue=b.u(0.0, 0.15),
                activity_reading=1.0 if reading else 0.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=0.0,
                embodied_ready=ready,
                budget_ok=b.u(0.5, 1.0),
            ),
            hints=("COOLDOWN_PRESENCE", "NOD_LISTENING", "QUIET_EMPATHY"),
        )
    for _ in range(90):  # quiet reading empathy -> QUIET_EMPATHY if embodied
        ready = _maybe_silent_ready(b, 0.9)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "long_quiet",
            "quiet_reading_empathy",
            expected,
            b.vec(
                visual_event_score=b.u(0.1, 0.24),
                scene_transition=b.u(0.05, 0.18),
                audio_available=0.0,
                occ_intensity=b.u(0.25, 0.45),
                occ_arousal=b.u(0.1, 0.24),
                occ_valence_abs=b.u(0.25, 0.45),
                expectation_gap=b.u(0.1, 0.3),
                tense_scene=b.u(0.05, 0.2),
                activity_reading=1.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=0.0,
                embodied_ready=ready,
                budget_ok=b.u(0.5, 1.0),
            ),
            hints=("QUIET_EMPATHY",),
        )

    all_rows.extend(b.rows)
    # ------------------------------------------------------------------
    # 4) foreshadow_payoff (300)
    # ------------------------------------------------------------------
    b = Builder(4104)
    for _ in range(80):  # subtle visual + strong narrative payoff in clear window
        avail = b.p(0.5)
        act = int(b.rng.integers(0, 10))
        b.add(
            "foreshadow_payoff",
            "payoff_subtle_clear",
            SPEAK,
            b.vec(
                visual_event_score=b.u(0.12, 0.38),
                scene_transition=b.u(0.05, 0.28),
                audio_available=avail,
                audio_cue_conf=b.u(0.1, 0.4) if avail else 0.0,
                media_dialogue=b.u(0.0, 0.2),
                occ_intensity=b.u(0.6, 0.9),
                occ_arousal=b.u(0.35, 0.65),
                occ_valence_abs=b.u(0.55, 0.9),
                expectation_gap=b.u(0.6, 0.95),
                foreshadow_payoff=1.0,
                tense_scene=b.u(0.0, 0.25),
                activity_video=1.0 if act < 6 else 0.0,
                activity_reading=1.0 if 6 <= act < 8 else 0.0,
                activity_game=1.0 if act >= 8 else 0.0,
                recency_norm=b.u(0.65, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=b.p(0.9),
                budget_ok=b.u(0.5, 1.0),
            ),
            important=1,
        )
    for _ in range(60):  # reading + explicit foreshadow payoff in clear window
        b.add(
            "foreshadow_payoff",
            "payoff_reading_clear",
            SPEAK,
            b.vec(
                visual_event_score=b.u(0.1, 0.3),
                scene_transition=b.u(0.05, 0.25),
                audio_available=0.0,
                occ_intensity=b.u(0.55, 0.85),
                occ_arousal=b.u(0.3, 0.6),
                occ_valence_abs=b.u(0.5, 0.85),
                expectation_gap=b.u(0.55, 0.9),
                foreshadow_payoff=1.0,
                tense_scene=b.u(0.05, 0.3),
                activity_reading=1.0,
                recency_norm=b.u(0.7, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=b.p(0.9),
                budget_ok=b.u(0.5, 1.0),
            ),
            important=1,
            note="explicit payoff during reading with fresh speech window",
        )
    for i in range(60):  # payoff during tense/dialogue peak -> silent only
        tense_style = i % 2 == 0
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        b.add(
            "foreshadow_payoff",
            "payoff_tense_or_dialogue",
            expected,
            b.vec(
                visual_event_score=b.u(0.3, 0.7),
                scene_transition=b.u(0.2, 0.6),
                audio_available=1.0,
                audio_cue_conf=b.u(0.3, 0.7),
                media_dialogue=b.u(0.0, 0.25) if tense_style else b.u(0.7, 0.95),
                occ_intensity=b.u(0.65, 0.9),
                occ_arousal=b.u(0.45, 0.8),
                occ_valence_abs=b.u(0.6, 0.9),
                expectation_gap=b.u(0.6, 0.95),
                foreshadow_payoff=1.0,
                tense_scene=b.u(0.65, 0.95) if tense_style else b.u(0.0, 0.3),
                activity_video=1.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=ready,
                budget_ok=b.u(0.4, 1.0),
            ),
            hints=("ATTENTIVE_TENSE",) if tense_style else ("NOD_LISTENING",),
        )
    for _ in range(40):  # payoff while user speaking -> never SPEAK
        ready = _maybe_silent_ready(b, 0.75)
        b.add(
            "foreshadow_payoff",
            "payoff_user_speaking",
            SILENT_EMBODIED if ready > 0.5 else IGNORE,
            b.vec(
                visual_event_score=b.u(0.3, 0.65),
                scene_transition=b.u(0.2, 0.5),
                audio_available=1.0,
                audio_cue_conf=b.u(0.3, 0.7),
                media_dialogue=b.u(0.1, 0.35),
                occ_intensity=b.u(0.7, 0.9),
                occ_arousal=b.u(0.45, 0.75),
                occ_valence_abs=b.u(0.6, 0.9),
                expectation_gap=b.u(0.6, 0.95),
                foreshadow_payoff=1.0,
                user_speaking=1.0,
                tense_scene=b.u(0.05, 0.3),
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.5),
                embodied_ready=ready,
                budget_ok=0.9,
            ),
            hints=("NOD_LISTENING", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE", "QUIET_EMPATHY"),
        )
    for _ in range(30):  # duplicate evidence -> IGNORE
        b.add(
            "foreshadow_payoff",
            "payoff_duplicate_evidence",
            IGNORE,
            b.vec(
                visual_event_score=b.u(0.4, 0.8),
                scene_transition=b.u(0.2, 0.6),
                audio_available=1.0,
                audio_cue_conf=b.u(0.3, 0.7),
                occ_intensity=b.u(0.7, 0.9),
                occ_arousal=b.u(0.4, 0.7),
                occ_valence_abs=b.u(0.6, 0.9),
                expectation_gap=b.u(0.6, 0.9),
                foreshadow_payoff=1.0,
                tense_scene=b.u(0.0, 0.3),
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.4),
                embodied_ready=b.p(0.9),
                evidence_duplicate=1.0,
                budget_ok=0.9,
            ),
        )
    for _ in range(30):  # budget low -> silent if ready
        ready = _maybe_silent_ready(b, 0.7)
        b.add(
            "foreshadow_payoff",
            "payoff_budget_low",
            SILENT_EMBODIED if ready > 0.5 else IGNORE,
            b.vec(
                visual_event_score=b.u(0.3, 0.7),
                scene_transition=b.u(0.2, 0.6),
                audio_available=1.0,
                audio_cue_conf=b.u(0.3, 0.7),
                occ_intensity=b.u(0.7, 0.9),
                occ_arousal=b.u(0.4, 0.7),
                occ_valence_abs=b.u(0.6, 0.9),
                expectation_gap=b.u(0.6, 0.9),
                foreshadow_payoff=1.0,
                tense_scene=b.u(0.0, 0.3),
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.4),
                embodied_ready=ready,
                budget_ok=b.u(0.0, 0.12),
            ),
            hints=("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY"),
        )

    all_rows.extend(b.rows)
    # ------------------------------------------------------------------
    # 5) game_comeback_win (300)
    # ------------------------------------------------------------------
    b = Builder(4105)
    for _ in range(80):  # comeback win, clear fresh window -> speak
        b.add(
            "game_comeback_win",
            "comeback_clear_celebration",
            SPEAK,
            b.vec(
                visual_event_score=b.u(0.72, 0.95),
                scene_transition=b.u(0.5, 0.85),
                audio_cue_conf=b.u(0.55, 0.9),
                audio_available=1.0,
                media_dialogue=b.u(0.0, 0.25),
                occ_intensity=b.u(0.7, 0.95),
                occ_arousal=b.u(0.75, 0.98),
                occ_valence_abs=b.u(0.6, 0.95),
                expectation_gap=b.u(0.55, 0.9),
                prediction_event=1.0,
                tense_scene=b.u(0.0, 0.25),
                activity_game=1.0,
                recency_norm=b.u(0.65, 1.0),
                utterance_load_10m=b.u(0.0, 0.4),
                embodied_ready=b.p(0.9),
                budget_ok=b.u(0.6, 1.0),
            ),
            important=1,
        )
    for _ in range(50):  # comeback but recently spoke or load high -> hold speech, embody
        ready = _maybe_silent_ready(b, 0.8)
        expected = SILENT_EMBODIED if ready > 0.5 else IGNORE
        recent_talk = b.p(0.5)
        b.add(
            "game_comeback_win",
            "comeback_after_recent_talk_or_load",
            expected,
            b.vec(
                visual_event_score=b.u(0.72, 0.95),
                scene_transition=b.u(0.5, 0.85),
                audio_cue_conf=b.u(0.55, 0.9),
                audio_available=1.0,
                media_dialogue=b.u(0.0, 0.25),
                occ_intensity=b.u(0.7, 0.95),
                occ_arousal=b.u(0.75, 0.98),
                occ_valence_abs=b.u(0.6, 0.95),
                expectation_gap=b.u(0.55, 0.9),
                prediction_event=1.0,
                tense_scene=b.u(0.0, 0.25),
                activity_game=1.0,
                recency_norm=b.u(0.02, 0.25) if recent_talk else b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.4) if recent_talk else b.u(0.75, 0.95),
                embodied_ready=ready,
                budget_ok=0.85,
            ),
            hints=("SURPRISE_GLANCE", "NOD_LISTENING", "COOLDOWN_PRESENCE"),
        )
    for _ in range(50):  # user shouting/talking during comeback -> never speak
        ready = _maybe_silent_ready(b, 0.75)
        b.add(
            "game_comeback_win",
            "comeback_user_speaking",
            SILENT_EMBODIED if ready > 0.5 else IGNORE,
            b.vec(
                visual_event_score=b.u(0.75, 0.95),
                scene_transition=b.u(0.5, 0.85),
                audio_cue_conf=b.u(0.55, 0.9),
                audio_available=1.0,
                media_dialogue=b.u(0.05, 0.3),
                occ_intensity=b.u(0.75, 0.95),
                occ_arousal=b.u(0.75, 0.98),
                occ_valence_abs=b.u(0.65, 0.95),
                expectation_gap=b.u(0.55, 0.9),
                prediction_event=1.0,
                user_speaking=1.0,
                tense_scene=b.u(0.0, 0.3),
                activity_game=1.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.5),
                embodied_ready=ready,
                budget_ok=0.85,
            ),
            hints=("NOD_LISTENING", "SURPRISE_GLANCE", "COOLDOWN_PRESENCE"),
        )
    for _ in range(40):  # tension still high/media dialogue -> silent only
        ready = _maybe_silent_ready(b, 0.8)
        b.add(
            "game_comeback_win",
            "comeback_tension_still_high",
            SILENT_EMBODIED if ready > 0.5 else IGNORE,
            b.vec(
                visual_event_score=b.u(0.72, 0.95),
                scene_transition=b.u(0.5, 0.85),
                audio_cue_conf=b.u(0.55, 0.9),
                audio_available=1.0,
                media_dialogue=b.u(0.6, 0.85),
                occ_intensity=b.u(0.7, 0.95),
                occ_arousal=b.u(0.7, 0.95),
                occ_valence_abs=b.u(0.6, 0.9),
                expectation_gap=b.u(0.55, 0.9),
                prediction_event=1.0,
                tense_scene=b.u(0.7, 0.95),
                activity_game=1.0,
                recency_norm=b.u(0.5, 1.0),
                utterance_load_10m=b.u(0.0, 0.45),
                embodied_ready=ready,
                budget_ok=0.85,
            ),
            hints=("ATTENTIVE_TENSE", "NOD_LISTENING"),
        )
    for i in range(80):  # duplicate / low budget blocks
        if i % 16 < 6:  # duplicate -> IGNORE
            b.add(
                "game_comeback_win",
                "comeback_duplicate_evidence",
                IGNORE,
                b.vec(
                    visual_event_score=b.u(0.75, 0.95),
                    scene_transition=b.u(0.5, 0.85),
                    audio_available=1.0,
                    audio_cue_conf=b.u(0.55, 0.9),
                    occ_intensity=b.u(0.75, 0.95),
                    occ_arousal=b.u(0.75, 0.98),
                    occ_valence_abs=b.u(0.65, 0.95),
                    expectation_gap=b.u(0.55, 0.9),
                    prediction_event=1.0,
                    tense_scene=b.u(0.0, 0.25),
                    activity_game=1.0,
                    recency_norm=b.u(0.5, 1.0),
                    utterance_load_10m=b.u(0.0, 0.4),
                    embodied_ready=b.p(0.9),
                    evidence_duplicate=1.0,
                    budget_ok=0.85,
                ),
            )
        else:  # low budget -> silent if ready
            ready = _maybe_silent_ready(b, 0.7)
            b.add(
                "game_comeback_win",
                "comeback_budget_low",
                SILENT_EMBODIED if ready > 0.5 else IGNORE,
                b.vec(
                    visual_event_score=b.u(0.75, 0.95),
                    scene_transition=b.u(0.5, 0.85),
                    audio_available=1.0,
                    audio_cue_conf=b.u(0.55, 0.9),
                    occ_intensity=b.u(0.75, 0.95),
                    occ_arousal=b.u(0.75, 0.98),
                    occ_valence_abs=b.u(0.65, 0.95),
                    expectation_gap=b.u(0.55, 0.9),
                    prediction_event=1.0,
                    tense_scene=b.u(0.0, 0.25),
                    activity_game=1.0,
                    recency_norm=b.u(0.5, 1.0),
                    utterance_load_10m=b.u(0.0, 0.4),
                    embodied_ready=ready,
                    budget_ok=b.u(0.0, 0.12),
                ),
                hints=("COOLDOWN_PRESENCE", "SURPRISE_GLANCE", "NOD_LISTENING", "QUIET_EMPATHY"),
            )

    all_rows.extend(b.rows)
    return all_rows


def build_rows_all() -> list[dict]:
    # Each category has its own Builder; concatenate manually from build_rows.
    # (Kept as a thin wrapper so callers do not need to know category order.)
    return build_rows()


def write_csv(rows: list[dict]) -> pathlib.Path:
    fieldnames = [
        "id",
        "category",
        "scenario",
        "expected_label",
        "expected_label_name",
        "important_opportunity",
        "expected_hints",
        "session_id",
        *FEATURE_NAMES,
    ]
    with CSV_PATH.open("w", newline="", encoding="utf-8") as f:
        w = csv.DictWriter(f, fieldnames=fieldnames)
        w.writeheader()
        for r in rows:
            w.writerow({k: r.get(k, "") for k in fieldnames})
    return CSV_PATH


def build_manifest(rows: list[dict]) -> dict:
    from collections import Counter

    cats = Counter(r["category"] for r in rows)
    labels = Counter(r["expected_label_name"] for r in rows)
    scenarios = Counter(r["scenario"] for r in rows)
    important = int(sum(r["important_opportunity"] for r in rows))
    sha = hashlib.sha256(CSV_PATH.read_bytes()).hexdigest()
    manifest = {
        "schema": "engawa-spontaneous-gate-independent-eval-v1",
        "description": (
            "Author-independent synthetic evaluation scenarios. Labels are explicit "
            "scenario intents; the generator does not import or call teacher_oracle."
        ),
        "synthetic": True,
        "device_or_human_data": False,
        "seeds": {
            "unseen_scene": 4101,
            "conflicting_emotion": 4102,
            "long_quiet": 4103,
            "foreshadow_payoff": 4104,
            "game_comeback_win": 4105,
        },
        "n_rows": len(rows),
        "category_counts": dict(sorted(cats.items())),
        "label_counts": dict(sorted(labels.items())),
        "important_opportunity_count": important,
        "scenario_counts": dict(sorted(scenarios.items())),
        "csv": CSV_PATH.name,
        "csv_sha256": sha,
        "feature_names": FEATURE_NAMES,
        "label_order": LABELS,
    }
    return manifest


def load_csv(path: pathlib.Path | None = None) -> tuple[np.ndarray, np.ndarray, list[dict]]:
    """Return (X, y, metadata rows) for downstream evaluators."""
    p = path or CSV_PATH
    rows = []
    with p.open(newline="", encoding="utf-8") as f:
        for r in csv.DictReader(f):
            rows.append(r)
    X = np.asarray([[float(r[n]) for n in FEATURE_NAMES] for r in rows], dtype=np.float64)
    y = np.asarray([int(r["expected_label"]) for r in rows], dtype=np.int64)
    return X, y, rows


def main():
    rows = build_rows()
    write_csv(rows)
    manifest = build_manifest(rows)
    MANIFEST_PATH.write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {CSV_PATH} ({len(rows)} rows), sha256={manifest['csv_sha256']}")
    print("categories:", manifest["category_counts"])
    print("labels:", manifest["label_counts"])
    print("important opportunities:", manifest["important_opportunity_count"])


if __name__ == "__main__":
    main()
