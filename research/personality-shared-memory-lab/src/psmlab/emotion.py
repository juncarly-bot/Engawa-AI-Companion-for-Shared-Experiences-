"""Bounded multi-timescale emotion dynamics compared with simple exponential decay.

Models:
  - exponential: one 45-minute half-life per emotion (OCC-like) + slow mood.
  - multi_tau:   fast (per-emotion 3-20 min) and slow (6-24 h) layers with
                 saturation and afterglow; never diverges.
  - bounded_ode: clamped mean-reverting dynamics with mild interaction
                 (joy <-> distress, tension -> arousal) and tanh saturation.

All state stays finite and bounded; unused emotions decay to baseline, not
permanent fixation. Embodied cues use existing animation-like labels only.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import math
from typing import Any

from .schema import clamp

EMOTIONS = ("joy", "distress", "tension", "interest", "warmth", "surprise", "sadness", "calm")
FAST_TAU_MIN = {"joy": 9.0, "distress": 18.0, "tension": 6.0, "interest": 12.0,
                "warmth": 24.0, "surprise": 3.0, "sadness": 40.0, "calm": 20.0}
SLOW_TAU_MIN = {"joy": 420.0, "distress": 720.0, "tension": 180.0, "interest": 480.0,
                "warmth": 900.0, "surprise": 240.0, "sadness": 1440.0, "calm": 600.0}
BASE_EMOTIONS = {"joy": 0.12, "distress": 0.04, "tension": 0.03, "interest": 0.22,
                 "warmth": 0.28, "surprise": 0.02, "sadness": 0.02, "calm": 0.42}
BASE_MOOD = {"valence": 0.10, "arousal": 0.25}


@dataclass(slots=True)
class EmotionSnapshot:
    at: float
    emotions: dict[str, float]
    mood_valence: float
    mood_arousal: float
    model: str

    def dominant(self) -> str:
        return max(self.emotions, key=lambda k: (self.emotions[k] - BASE_EMOTIONS[k], k))

    def embodied_cue(self) -> str:
        """Map to existing expression/body vocabulary (no new assets)."""
        if self.emotions["tension"] > 0.55:
            return "tense"
        if self.emotions["joy"] > 0.58:
            return "win" if self.emotions["surprise"] > 0.35 else "interesting"
        if self.emotions["sadness"] > 0.5 or self.emotions["distress"] > 0.55:
            return "emotional_silence"
        if self.emotions["surprise"] > 0.5:
            return "surprise"
        if self.emotions["interest"] > 0.42:
            return "curious_lean"
        if self.emotions["calm"] > 0.55:
            return "rest"
        return "idle_alive"


class EmotionModel:
    """Event-driven bounded emotion dynamics; callers pass absolute time in seconds."""

    def __init__(self, model: str = "bounded_ode") -> None:
        if model not in ("exponential", "multi_tau", "bounded_ode"):
            raise ValueError(model)
        self.model = model
        self.at = 0.0
        self.fast: dict[str, float] = dict(BASE_EMOTIONS)
        self.slow: dict[str, float] = dict(BASE_EMOTIONS)
        self.mood_valence = BASE_MOOD["valence"]
        self.mood_arousal = BASE_MOOD["arousal"]
        self.last_event_at = 0.0
        self.history: list[dict[str, Any]] = []
        self.stats = {"impulses": 0, "clamped": 0, "nan_prevented": 0}

    @staticmethod
    def _decay(current: float, baseline: float, dt_min: float, tau_min: float) -> float:
        if dt_min <= 0 or tau_min <= 0:
            return current
        return baseline + (current - baseline) * math.exp(-dt_min / tau_min)

    def advance(self, now: float) -> None:
        dt_min = max(0.0, (now - self.at) / 60.0)
        if dt_min == 0.0:
            return
        for e in EMOTIONS:
            if self.model == "exponential":
                # single 45-minute half-life (same as OccAppraisal) with mild saturation.
                self.fast[e] = self._decay(self.fast[e], BASE_EMOTIONS[e], dt_min, 65.0)
                self.slow[e] = self._decay(self.slow[e], BASE_EMOTIONS[e], dt_min, 65.0 * 6)
            elif self.model == "multi_tau":
                self.fast[e] = self._decay(self.fast[e], BASE_EMOTIONS[e], dt_min, FAST_TAU_MIN[e])
                self.slow[e] = self._decay(self.slow[e], BASE_EMOTIONS[e], dt_min, SLOW_TAU_MIN[e])
            else:
                # bounded ODE: decay slow layer first, then fast layer relaxes
                # toward the updated slow layer; dt may be arbitrarily large.
                k_fast = 1.0 / max(1.0, FAST_TAU_MIN[e])
                k_slow = 1.0 / max(1.0, SLOW_TAU_MIN[e])
                self.slow[e] = self._decay(self.slow[e], BASE_EMOTIONS[e], dt_min, 1.0 / k_slow)
                target = BASE_EMOTIONS[e] + (self.slow[e] - BASE_EMOTIONS[e])
                step = (target - self.fast[e]) * (1.0 - math.exp(-k_fast * dt_min))
                self.fast[e] = clamp(self.fast[e] + step, 0.0, 1.0)
                # mild interaction terms (bounded)
                self.fast["joy"] = clamp(self.fast["joy"] - 0.02 * (self.fast["distress"] - BASE_EMOTIONS["distress"]) * min(1.0, dt_min), 0.0, 1.0)
                self.fast["tension"] = clamp(self.fast["tension"] + 0.01 * (self.fast["surprise"] - BASE_EMOTIONS["surprise"]) * min(1.0, dt_min), 0.0, 1.0)
        # mood
        if self.model == "exponential":
            self.mood_valence = self._decay(self.mood_valence, BASE_MOOD["valence"], dt_min, 180.0)
            self.mood_arousal = self._decay(self.mood_arousal, BASE_MOOD["arousal"], dt_min, 120.0)
        elif self.model == "multi_tau":
            self.mood_valence = self._decay(self.mood_valence, BASE_MOOD["valence"], dt_min, 720.0)
            self.mood_arousal = self._decay(self.mood_arousal, BASE_MOOD["arousal"], dt_min, 360.0)
        else:
            self.mood_valence = clamp(self._decay(self.mood_valence, BASE_MOOD["valence"], dt_min, 900.0), -1.0, 1.0)
            self.mood_arousal = clamp(self._decay(self.mood_arousal, BASE_MOOD["arousal"], dt_min, 480.0), 0.0, 1.0)
        self.at = now

    def appraise(self, now: float, *, joy: float = 0.0, distress: float = 0.0, tension: float = 0.0,
                 interest: float = 0.0, warmth: float = 0.0, surprise: float = 0.0,
                 sadness: float = 0.0, calm: float = 0.0, valence: float | None = None,
                 arousal: float | None = None, person: str = "") -> EmotionSnapshot:
        self.advance(now)
        self.last_event_at = now
        self.stats["impulses"] += 1
        impulses = {"joy": joy, "distress": distress, "tension": tension, "interest": interest,
                    "warmth": warmth, "surprise": surprise, "sadness": sadness, "calm": calm}
        for e, v in impulses.items():
            if not math.isfinite(v):
                v = 0.0
                self.stats["nan_prevented"] += 1
            if v == 0.0:
                continue
            if self.model == "bounded_ode":
                # saturating response (tanh) so repeated events never leave [0,1]
                gained = math.tanh(0.95 * v)
                self.fast[e] = clamp(self.fast[e] + gained * (0.42 + 0.58 * (1.0 - self.fast[e])), 0.0, 1.0)
                self.slow[e] = clamp(self.slow[e] + 0.22 * gained * (1.0 - self.slow[e]), 0.0, 1.0)
            else:
                self.fast[e] = clamp(self.fast[e] + max(0.0, v), 0.0, 1.0)
                self.slow[e] = clamp(self.slow[e] + 0.30 * max(0.0, v), 0.0, 1.0)
        if valence is not None and math.isfinite(valence):
            self.mood_valence = clamp(self.mood_valence + 0.22 * valence, -1.0, 1.0)
        if arousal is not None and math.isfinite(arousal):
            self.mood_arousal = clamp(self.mood_arousal + 0.18 * (arousal - BASE_MOOD["arousal"]), 0.0, 1.0)
        return self.snapshot(now)

    def snapshot(self, now: float) -> EmotionSnapshot:
        self.advance(now)
        emotions = {}
        for e in EMOTIONS:
            if self.model == "multi_tau":
                # slow layer contributes as bounded afterglow
                emotions[e] = clamp(0.65 * self.fast[e] + 0.35 * self.slow[e], 0.0, 1.0)
            elif self.model == "bounded_ode":
                emotions[e] = clamp(0.75 * self.fast[e] + 0.25 * self.slow[e], 0.0, 1.0)
            else:
                emotions[e] = clamp(0.8 * self.fast[e] + 0.2 * self.slow[e], 0.0, 1.0)
        return EmotionSnapshot(now, emotions, round(clamp(self.mood_valence, -1.0, 1.0), 5),
                               round(self.mood_arousal, 5), self.model)

    def bounds_ok(self) -> bool:
        vals = list(self.fast.values()) + list(self.slow.values()) + [self.mood_valence, self.mood_arousal]
        return all(math.isfinite(v) for v in vals)


def baseline_distance(snap: EmotionSnapshot) -> float:
    emo = sum(abs(snap.emotions[e] - BASE_EMOTIONS[e]) for e in EMOTIONS) / len(EMOTIONS)
    return round(emo + abs(snap.mood_valence - BASE_MOOD["valence"]) * 0.5
                 + abs(snap.mood_arousal - BASE_MOOD["arousal"]) * 0.5, 6)


def compare_models(seed_events: list[dict[str, Any]] | None = None) -> dict[str, Any]:
    """Deterministic synthetic comparison of the three dynamics models."""
    if seed_events is None:
        # (minutes, emotion impulses) repeated co-viewing beats over ~24 h
        seed_events = []
        t = 0.0
        for cycle in range(40):
            t += 15.0
            seed_events.append({"at": t * 60.0, "joy": 0.8 if cycle % 5 == 0 else 0.15,
                                "tension": 0.85 if cycle % 7 == 3 else 0.05,
                                "interest": 0.35, "surprise": 0.55 if cycle % 4 == 0 else 0.0,
                                "valence": 0.35 if cycle % 5 == 0 else 0.02,
                                "arousal": 0.65 if cycle % 7 == 3 else 0.25})
    out: dict[str, Any] = {}
    for model in ("exponential", "multi_tau", "bounded_ode"):
        m = EmotionModel(model)
        max_abs = 0.0
        bounds_violation = 0
        distances_after_event = []
        for ev in seed_events:
            snap = m.appraise(ev["at"], joy=ev.get("joy", 0.0), tension=ev.get("tension", 0.0),
                              interest=ev.get("interest", 0.0), surprise=ev.get("surprise", 0.0),
                              valence=ev.get("valence"), arousal=ev.get("arousal"))
            for v in list(snap.emotions.values()) + [snap.mood_valence, snap.mood_arousal]:
                if not math.isfinite(v) or v < -1.0 or v > 1.0:
                    bounds_violation += 1
                max_abs = max(max_abs, abs(v))
            distances_after_event.append(baseline_distance(snap))
        last_at = seed_events[-1]["at"]
        # 1 h after last event (afterglow) and 48 h after (recovery)
        after_1h = m.snapshot(last_at + 3600.0)
        after_48h = m.snapshot(last_at + 48 * 3600.0)
        out[model] = {
            "bounds_violations": bounds_violation, "nan_prevented": m.stats["nan_prevented"],
            "max_abs_state": round(max_abs, 4),
            "mean_event_distance": round(sum(distances_after_event) / len(distances_after_event), 4),
            "afterglow_1h_distance": baseline_distance(after_1h),
            "recovery_48h_distance": baseline_distance(after_48h),
            "final_dominant": after_1h.dominant(), "final_cue": after_1h.embodied_cue(),
        }
    return out
