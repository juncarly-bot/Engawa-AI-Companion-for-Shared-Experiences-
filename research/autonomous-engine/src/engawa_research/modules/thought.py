"""M2: Separation of spontaneous inner thought and overt speech.

Clean-room design references:
  - kairos-agent `backend/companion_awakening/heartbeat.py` & `engine.py` (MIT, 9cbf47b8):
    dual `think_threshold` / `speak_threshold`, 8-dim candidate scoring, fatigue damping,
    and private unspoken thought buffer.
"""
from __future__ import annotations

from collections import deque
from dataclasses import dataclass

from ..types import (
    DriveAndMoodState,
    EngineConfig,
    PerceptionPacket,
    ThoughtCandidate,
    clamp,
    jaccard_similarity,
)


@dataclass(frozen=True)
class PrivateThoughtEntry:
    t_sec: float
    thought_id: str
    source: str
    topic_key: str
    text: str
    score: float
    spoken: bool
    reason_code: str


class ThoughtModule:
    """M2: Decides when to think, scores candidate thoughts, and logs unspoken inner thoughts."""

    def __init__(self, config: EngineConfig, max_private_log: int = 200) -> None:
        self.config = config
        self.private_thoughts: deque[PrivateThoughtEntry] = deque(maxlen=max_private_log)

    def thinking_strength(
        self,
        packet: PerceptionPacket,
        emotion: DriveAndMoodState,
        *,
        has_user_text: bool,
        opinion_revised: bool,
        has_ready_staged: bool,
        has_active_goal: bool,
        reflection_triggered: bool,
    ) -> float:
        if has_user_text:
            return 1.0
        if packet.privacy_blocked:
            return 0.0
        drive_pressure = (
            0.30 * emotion.curiosity
            + 0.25 * emotion.expression
            + 0.20 * emotion.affinity
            + 0.25 * emotion.reflection
        )
        raw = (
            0.52 * packet.salience
            + 0.24 * drive_pressure
            + (0.10 if packet.burst_fired else 0.0)
            + (0.28 if opinion_revised else 0.0)
            + (0.14 if has_ready_staged else 0.0)
            + (0.06 if has_active_goal else 0.0)
            + (0.10 if reflection_triggered else 0.0)
        )
        damped = raw * (1.0 - self.config.fatigue_think_damp * emotion.fatigue)
        return round(clamp(damped, 0.0, 1.0), 4)

    def should_think(self, strength: float, has_user_text: bool) -> bool:
        if has_user_text:
            return True
        if not self.config.enable_thought_separation:
            # Ablated: skip think gate and trigger LLM on every minimal non-zero signal
            return strength > 0.08
        return strength >= self.config.think_threshold

    def score_candidate(
        self,
        candidate: ThoughtCandidate,
        emotion: DriveAndMoodState,
        recent_spoken_texts: list[str],
    ) -> float:
        if candidate.source == "user_reply":
            return 0.99
        repetition = max(
            (jaccard_similarity(candidate.text, old) for old in recent_spoken_texts[-16:]),
            default=0.0,
        )
        eff_novelty = min(clamp(candidate.novelty), clamp(1.0 - repetition))
        c = self.config
        w_sum = max(
            1e-6,
            c.w_urge + c.w_memory + c.w_novelty + c.w_timing
            + c.w_info_gap + c.w_impact + c.w_urgency + c.w_coherence,
        )
        raw = (
            c.w_urge * clamp(candidate.urge)
            + c.w_memory * clamp(candidate.memory_relevance)
            + c.w_novelty * eff_novelty
            + c.w_timing * clamp(candidate.timing)
            + c.w_info_gap * clamp(candidate.information_gap)
            + c.w_impact * clamp(candidate.expected_impact)
            + c.w_urgency * clamp(candidate.urgency)
            + c.w_coherence * clamp(candidate.coherence)
        ) / w_sum
        if c.enable_emotion_dynamics:
            raw *= 1.0 - c.fatigue_speak_damp * emotion.fatigue
        return round(clamp(raw, 0.0, 1.0), 4)

    def rank(
        self,
        candidates: list[ThoughtCandidate],
        emotion: DriveAndMoodState,
        recent_spoken_texts: list[str],
    ) -> list[tuple[ThoughtCandidate, float]]:
        scored = [
            (cand, self.score_candidate(cand, emotion, recent_spoken_texts))
            for cand in candidates
            if cand.text.strip()
        ]
        scored.sort(key=lambda pair: pair[1], reverse=True)
        return scored

    def record_private(self, candidate: ThoughtCandidate, t_sec: float, score: float, spoken: bool, reason_code: str) -> None:
        self.private_thoughts.append(
            PrivateThoughtEntry(
                t_sec=t_sec,
                thought_id=candidate.thought_id,
                source=candidate.source,
                topic_key=candidate.topic_key,
                text=candidate.text,
                score=score,
                spoken=spoken,
                reason_code=reason_code,
            )
        )
