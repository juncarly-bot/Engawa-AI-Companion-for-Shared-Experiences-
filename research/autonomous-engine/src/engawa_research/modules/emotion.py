"""M3 (v2): Emotion, tonic mood, saturating homeostasis, and circadian rhythm.

Clean-room design references:
  - Existing Engawa `MiruEmotionDynamics.java` (Apache-2.0): VA inertia & resting-arousal decay.
  - kairos-agent `backend/companion_awakening/engine.py` (MIT, 9cbf47b8): deterministic time-driven
    drives & partial satisfaction (multiplicative pressure release, NOT zero reset).
  - N.E.K.O `master_emotion.py` (Apache-2.0, c16203a3): strict separation of instantaneous user VA
    from character outward emotion (1-tick lag, None when absent).
  - Engawa v2 original: asymptotic saturating homeostasis (prevents 90-day / multi-week runaway),
    24h circadian rhythm modulation, and tanh-compressed shock stability.
  - Strictly excludes `kairos-agent/backend/drivesoid/` (CC BY-NC-SA 4.0).
"""
from __future__ import annotations

import math

from ..types import DriveAndMoodState, EngineConfig, PerceptionPacket, clamp

_CUE_VA: dict[str, tuple[float, float]] = {
    "win": (0.80, 0.78),
    "loss": (-0.52, 0.62),
    "surprise": (0.08, 0.80),
    "funny": (0.72, 0.68),
    "sad": (-0.65, 0.34),
    "moved": (0.70, 0.48),
    "angry": (-0.68, 0.74),
    "scared": (-0.58, 0.78),
    "tense": (-0.18, 0.66),
    "interesting": (0.28, 0.50),
    "music": (0.42, 0.42),
    "none": (0.10, 0.22),
}

RESTING_VALENCE = 0.12
RESTING_AROUSAL = 0.22

# Healthy homeostatic setpoints (drives relax asymptotically toward these, never pinning at 1.0)
_DRIVE_SETPOINTS: dict[str, float] = {
    "curiosity": 0.56,
    "affinity": 0.50,
    "expression": 0.44,
    "reflection": 0.36,
    "serenity": 0.72,
    "fatigue": 0.08,
}


def circadian_phase(local_hour: int) -> float:
    """Smooth circadian oscillation in [-1, +1]: peaks around 15:00, lowest around 03:00."""
    return math.cos(2.0 * math.pi * ((local_hour % 24) - 15.0) / 24.0)


class EmotionModule:
    """M3 (v2): Maintains fast affect, slow tonic mood, saturating homeostatic drives,
    circadian rhythm modulation, and lagged separate user VA."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.state = DriveAndMoodState()
        self._pending_user_va: tuple[float | None, float | None] = (None, None)
        self._mood_history: list[tuple[float, float]] = []

    def advance_time(self, t_sec: float, local_hour: int = 14) -> None:
        s = self.state
        if not self.config.enable_emotion_dynamics:
            s.updated_ts = t_sec
            return
        if s.updated_ts <= 0.0:
            s.updated_ts = t_sec
            return
        dt_sec = max(0.0, t_sec - s.updated_ts)
        dt_min = min(dt_sec / 60.0, 24.0 * 60.0 * 14.0)
        dt_hr = dt_min / 60.0

        circ = circadian_phase(local_hour)
        amp = self.config.circadian_amplitude
        rest_v = clamp(RESTING_VALENCE + 0.03 * circ, -0.5, 0.5)
        rest_a = clamp(RESTING_AROUSAL + amp * circ, 0.08, 0.48)

        # Exponential decay toward circadian resting baseline
        aff_f = math.pow(0.5, dt_min / max(1.0, self.config.affect_half_life_min))
        mood_f = math.pow(0.5, dt_min / max(5.0, self.config.mood_half_life_min))
        s.valence = clamp(rest_v + (s.valence - rest_v) * aff_f, -1.0, 1.0)
        s.arousal = clamp(rest_a + (s.arousal - rest_a) * aff_f, 0.0, 1.0)
        s.mood_valence = clamp(rest_v + (s.mood_valence - rest_v) * mood_f, -1.0, 1.0)
        s.mood_arousal = clamp(rest_a + (s.mood_arousal - rest_a) * mood_f, 0.0, 1.0)

        # v2: Saturating homeostasis (asymptotic exponential approach toward circadian-modulated setpoints)
        lam = max(0.01, self.config.homeostasis_rate_per_hr)
        keep = math.exp(-lam * dt_hr)
        fat_keep = math.exp(-0.35 * dt_hr)

        cur_sp = clamp(_DRIVE_SETPOINTS["curiosity"] + 0.06 * circ, 0.25, 0.78)
        aff_sp = clamp(_DRIVE_SETPOINTS["affinity"] + 0.04 * circ, 0.25, 0.75)
        exp_sp = clamp(_DRIVE_SETPOINTS["expression"] + amp * circ, 0.18, 0.70)
        ref_sp = clamp(_DRIVE_SETPOINTS["reflection"] - 0.04 * circ, 0.20, 0.65)
        ser_sp = clamp(_DRIVE_SETPOINTS["serenity"] - 0.05 * circ, 0.45, 0.88)
        fat_sp = clamp(_DRIVE_SETPOINTS["fatigue"] - 0.03 * circ, 0.02, 0.25)

        s.curiosity = clamp(cur_sp + (s.curiosity - cur_sp) * keep)
        s.affinity = clamp(aff_sp + (s.affinity - aff_sp) * keep)
        s.expression = clamp(exp_sp + (s.expression - exp_sp) * keep)
        s.reflection = clamp(ref_sp + (s.reflection - ref_sp) * keep)
        s.serenity = clamp(ser_sp + (s.serenity - ser_sp) * keep)
        s.fatigue = clamp(fat_sp + (s.fatigue - fat_sp) * fat_keep)
        s.updated_ts = t_sec

    def update(
        self,
        packet: PerceptionPacket,
        *,
        user_valence: float | None,
        user_arousal: float | None,
        has_user_text: bool,
        opinion_revised: bool,
        local_hour: int = 14,
    ) -> DriveAndMoodState:
        self.advance_time(packet.t_sec, local_hour=local_hour)
        s = self.state

        # Apply 1-tick lagged user VA (N.E.K.O master_emotion determinism)
        s.user_valence, s.user_arousal = self._pending_user_va
        if s.user_valence is not None and s.user_arousal is not None:
            s.user_distress = clamp(max(0.0, -s.user_valence) * s.user_arousal)
        else:
            s.user_distress = 0.0
        self._pending_user_va = (user_valence, user_arousal)

        if not self.config.enable_emotion_dynamics:
            return s

        if not packet.privacy_blocked and not packet.is_hud_oscillation and packet.dominant_cue != "none":
            tv, ta = _CUE_VA.get(packet.dominant_cue, (RESTING_VALENCE, RESTING_AROUSAL))
            w = self.config.affect_new_weight * (0.45 + 0.55 * packet.importance)
            # Soft tanh compression prevents extreme mood drift over 90-day runs
            dv = math.tanh(w * (tv - s.valence))
            da = math.tanh(w * (ta - s.arousal))
            s.valence = clamp(s.valence + dv, -1.0, 1.0)
            s.arousal = clamp(s.arousal + da, 0.0, 1.0)
            ma = self.config.mood_alpha
            s.mood_valence = clamp((1.0 - ma) * s.mood_valence + ma * s.valence, -0.85, 0.85)
            s.mood_arousal = clamp((1.0 - ma) * s.mood_arousal + ma * s.arousal, 0.05, 0.88)

        if packet.is_meaningful and not packet.privacy_blocked:
            # Diminishing returns as drive approaches saturation (1 - d)
            s.curiosity = clamp(s.curiosity + 0.16 * packet.novelty * (1.0 - 0.5 * s.curiosity))
            s.expression = clamp(s.expression + 0.18 * packet.importance * (1.0 - 0.5 * s.expression))
            if packet.evidence_signals:
                s.reflection = clamp(s.reflection + 0.16 * (1.0 - 0.4 * s.reflection))

        if opinion_revised:
            s.curiosity = clamp(s.curiosity + 0.12 * (1.0 - 0.4 * s.curiosity))
            s.reflection = clamp(s.reflection + 0.22 * (1.0 - 0.4 * s.reflection))
            s.arousal = clamp(s.arousal + 0.16)

        if has_user_text:
            s.affinity = clamp(s.affinity + 0.12 * (1.0 - 0.4 * s.affinity))
            s.expression = clamp(s.expression + 0.12 * (1.0 - 0.4 * s.expression))
            s.fatigue = clamp(s.fatigue + 0.02)

        self._mood_history.append((s.mood_valence, s.mood_arousal))
        if len(self._mood_history) > 512:
            self._mood_history = self._mood_history[-512:]
        return s

    def mood_stability_score(self) -> float:
        """Diagnostic in [0, 1]: high when mood stays bounded and non-chaotic over long horizons."""
        if len(self._mood_history) < 2:
            return 1.0
        extreme_frac = sum(1 for v, a in self._mood_history if abs(v) > 0.82 or a > 0.86) / len(self._mood_history)
        diffs = [
            abs(self._mood_history[i][0] - self._mood_history[i - 1][0])
            + abs(self._mood_history[i][1] - self._mood_history[i - 1][1])
            for i in range(1, len(self._mood_history))
        ]
        mean_jump = sum(diffs) / len(diffs)
        return round(clamp(1.0 - 0.6 * extreme_frac - 0.8 * max(0.0, mean_jump - 0.12)), 4)

    def satisfy_after_speech(self) -> None:
        if not self.config.enable_emotion_dynamics:
            return
        s = self.state
        r = clamp(self.config.drive_satisfy_ratio, 0.3, 0.9)
        s.expression = clamp(s.expression * r)
        s.curiosity = clamp(s.curiosity * (r + 0.08))
        s.affinity = clamp(s.affinity * (r + 0.10))
        s.reflection = clamp(s.reflection * (r + 0.12))
        s.fatigue = clamp(s.fatigue + 0.085 * (1.0 - 0.3 * s.fatigue))

    def satisfy_after_reflection(self) -> None:
        if not self.config.enable_emotion_dynamics:
            return
        self.state.reflection = clamp(self.state.reflection * 0.45)

    def dominant_emotion_label(self, cue: str) -> str:
        if cue in _CUE_VA and cue != "none":
            if cue == "win":
                return "happy"
            if cue == "loss":
                return "frustrated"
            if cue == "interesting":
                return "curious"
            if cue == "tense":
                return "worry"
            return cue
        s = self.state
        if s.valence >= 0.45 and s.arousal >= 0.50:
            return "happy"
        if s.valence <= -0.45 and s.arousal >= 0.55:
            return "angry" if s.arousal > 0.72 else "frustrated"
        if s.valence <= -0.35:
            return "sad"
        if s.curiosity >= 0.62:
            return "curious"
        return "none"
