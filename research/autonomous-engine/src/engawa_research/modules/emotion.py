"""M3: Emotion, tonic mood, and homeostatic drive accumulation & decay.

Clean-room design references:
  - Existing Engawa `MiruEmotionDynamics.java` (Apache-2.0): VA inertia & resting-arousal decay.
  - kairos-agent `backend/companion_awakening/engine.py` (MIT, 9cbf47b8): deterministic time-driven
    drives & partial satisfaction (multiplicative pressure release, NOT zero reset).
  - N.E.K.O `master_emotion.py` (Apache-2.0, c16203a3): strict separation of instantaneous user VA
    from character outward emotion (1-tick lag, None when absent).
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


class EmotionModule:
    """M3: Maintains fast affect, slow tonic mood, 6 homeostatic drives, and separate user VA."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.state = DriveAndMoodState()
        self._pending_user_va: tuple[float | None, float | None] = (None, None)

    def advance_time(self, t_sec: float) -> None:
        s = self.state
        if not self.config.enable_emotion_dynamics:
            s.updated_ts = t_sec
            return
        if s.updated_ts <= 0.0:
            s.updated_ts = t_sec
            return
        dt_sec = max(0.0, t_sec - s.updated_ts)
        dt_min = min(dt_sec / 60.0, 24.0 * 60.0)
        dt_hr = dt_min / 60.0

        # Exponential decay toward resting baseline
        aff_f = math.pow(0.5, dt_min / max(1.0, self.config.affect_half_life_min))
        mood_f = math.pow(0.5, dt_min / max(5.0, self.config.mood_half_life_min))
        s.valence = clamp(RESTING_VALENCE + (s.valence - RESTING_VALENCE) * aff_f, -1.0, 1.0)
        s.arousal = clamp(RESTING_AROUSAL + (s.arousal - RESTING_AROUSAL) * aff_f, 0.0, 1.0)
        s.mood_valence = clamp(RESTING_VALENCE + (s.mood_valence - RESTING_VALENCE) * mood_f, -1.0, 1.0)
        s.mood_arousal = clamp(RESTING_AROUSAL + (s.mood_arousal - RESTING_AROUSAL) * mood_f, 0.0, 1.0)

        # Gentle deterministic homeostatic drift (clean-room rates)
        s.curiosity = clamp(s.curiosity + 0.04 * dt_hr)
        s.affinity = clamp(s.affinity + 0.03 * dt_hr)
        s.expression = clamp(s.expression + 0.025 * dt_hr)
        s.reflection = clamp(s.reflection + 0.02 * dt_hr)
        s.serenity = clamp(s.serenity + 0.03 * dt_hr)
        s.fatigue = clamp(s.fatigue - 0.14 * dt_hr)  # quiet time restores conversational energy
        s.updated_ts = t_sec

    def update(
        self,
        packet: PerceptionPacket,
        *,
        user_valence: float | None,
        user_arousal: float | None,
        has_user_text: bool,
        opinion_revised: bool,
    ) -> DriveAndMoodState:
        self.advance_time(packet.t_sec)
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

        if not packet.privacy_blocked and packet.dominant_cue != "none":
            tv, ta = _CUE_VA.get(packet.dominant_cue, (RESTING_VALENCE, RESTING_AROUSAL))
            w = self.config.affect_new_weight * (0.45 + 0.55 * packet.importance)
            s.valence = clamp((1.0 - w) * s.valence + w * tv, -1.0, 1.0)
            s.arousal = clamp((1.0 - w) * s.arousal + w * ta, 0.0, 1.0)
            ma = self.config.mood_alpha
            s.mood_valence = clamp((1.0 - ma) * s.mood_valence + ma * s.valence, -1.0, 1.0)
            s.mood_arousal = clamp((1.0 - ma) * s.mood_arousal + ma * s.arousal, 0.0, 1.0)

        if packet.is_meaningful and not packet.privacy_blocked:
            s.curiosity = clamp(s.curiosity + 0.14 * packet.novelty)
            s.expression = clamp(s.expression + 0.16 * packet.importance)
            if packet.evidence_signals:
                s.reflection = clamp(s.reflection + 0.16)

        if opinion_revised:
            s.curiosity = clamp(s.curiosity + 0.12)
            s.reflection = clamp(s.reflection + 0.22)
            s.arousal = clamp(s.arousal + 0.18)

        if has_user_text:
            s.affinity = clamp(s.affinity + 0.10)
            s.expression = clamp(s.expression + 0.12)
            s.fatigue = clamp(s.fatigue + 0.02)

        return s

    def satisfy_after_speech(self) -> None:
        if not self.config.enable_emotion_dynamics:
            return
        s = self.state
        r = clamp(self.config.drive_satisfy_ratio, 0.3, 0.9)
        s.expression = clamp(s.expression * r)
        s.curiosity = clamp(s.curiosity * (r + 0.08))
        s.affinity = clamp(s.affinity * (r + 0.10))
        s.reflection = clamp(s.reflection * (r + 0.12))
        s.fatigue = clamp(s.fatigue + 0.09)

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
