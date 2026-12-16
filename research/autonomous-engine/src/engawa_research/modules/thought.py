"""M2 (v2): Separation of inner thought and overt speech with Value-of-Information (VoI),
thought incubation/maturation, unspoken thought logging, and local-first API suppression.

Clean-room design references:
  - kairos-agent `heartbeat.py` & `engine.py` (MIT, 9cbf47b8): dual think/speak thresholds,
    8-dim candidate scoring, fatigue damping, private unspoken thought buffer.
  - Engawa v2 original: VoI vs timing decomposition, inner thought incubation pool with
    asymptotic maturation, and local-first API suppression gate.
"""
from __future__ import annotations

import math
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


@dataclass
class IncubatingThought:
    topic_key: str
    candidate: ThoughtCandidate
    support_count: int
    maturation: float
    created_ts: float
    updated_ts: float
    expires_ts: float


class ThoughtModule:
    """M2 (v2): Separates thinking from speaking, incubates unspoken thoughts, and gates LLM calls."""

    def __init__(self, config: EngineConfig, max_private_log: int = 300, max_incubation: int = 16) -> None:
        self.config = config
        self.private_thoughts: deque[PrivateThoughtEntry] = deque(maxlen=max_private_log)
        self._incubation: dict[str, IncubatingThought] = {}
        self._max_incubation = max_incubation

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
        reunion_detected: bool = False,
    ) -> float:
        if has_user_text:
            return 1.0
        if packet.privacy_blocked or packet.is_hud_oscillation:
            return 0.0
        drive_pressure = (
            0.30 * emotion.curiosity
            + 0.25 * emotion.expression
            + 0.20 * emotion.affinity
            + 0.25 * emotion.reflection
        )
        raw = (
            0.46 * packet.salience
            + 0.12 * packet.surprise
            + 0.22 * drive_pressure
            + (0.10 if packet.burst_fired else 0.0)
            + (0.28 if opinion_revised else 0.0)
            + (0.26 if reunion_detected else 0.0)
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
            return strength > 0.08
        return strength >= self.config.think_threshold

    def should_invoke_llm(
        self,
        packet: PerceptionPacket,
        *,
        has_user_text: bool,
        opinion_revised: bool,
        in_cooldown: bool,
        is_interrupt_blocked: bool,
        has_local_candidates: bool,
        reunion_detected: bool = False,
    ) -> tuple[bool, bool]:
        """Local-first API suppression gate.

        Returns (call_llm, saved_by_gate).
        Suppresses low-VoI, HUD-oscillating, or guaranteed-silent proactive calls so
        the engine thinks locally without wasting DeepSeek API calls.
        """
        if has_user_text or opinion_revised or reunion_detected:
            return True, False
        if packet.privacy_blocked or packet.is_hud_oscillation or not packet.is_meaningful:
            return False, False
        if not self.config.enable_thought_separation or not self.config.enable_api_suppression_gate:
            return packet.salience >= 0.28, False

        # Outcome events (win/loss) and high-surprise / open-question events merit LLM phrasing
        high_voi = (
            packet.has_outcome
            or packet.salience >= self.config.local_llm_salience_min
            or (packet.surprise >= 0.45 and packet.importance >= 0.35)
            or bool(packet.evidence_signals)
        )
        if not high_voi:
            return False, packet.salience >= 0.28

        # During strict cooldown or interrupt-blocked non-outcome moments where we already have
        # local associative/staged/incubated thoughts or only need a body gesture, skip API call!
        if in_cooldown and not packet.has_outcome and packet.salience < 0.72:
            return False, True
        if is_interrupt_blocked and not packet.has_outcome and packet.salience < 0.62 and has_local_candidates:
            return False, True
        return True, False

    def incubate(self, candidate: ThoughtCandidate, now: float, ttl_sec: float = 1200.0) -> IncubatingThought:
        """Accumulate and mature an unspoken thought without forcing speech."""
        # Prune expired items first
        for k in [k for k, v in self._incubation.items() if now > v.expires_ts]:
            del self._incubation[k]

        existing = self._incubation.get(candidate.topic_key)
        if existing is not None:
            existing.support_count += 1
            existing.maturation = clamp(1.0 - math.exp(-0.65 * existing.support_count))
            existing.updated_ts = now
            existing.expires_ts = max(existing.expires_ts, now + ttl_sec)
            if candidate.urge >= existing.candidate.urge:
                existing.candidate = candidate
            return existing

        entry = IncubatingThought(
            topic_key=candidate.topic_key,
            candidate=candidate,
            support_count=1,
            maturation=clamp(1.0 - math.exp(-0.65)),
            created_ts=now,
            updated_ts=now,
            expires_ts=now + ttl_sec,
        )
        self._incubation[candidate.topic_key] = entry
        if len(self._incubation) > self._max_incubation:
            oldest_key = min(self._incubation, key=lambda k: self._incubation[k].updated_ts)
            del self._incubation[oldest_key]
        return entry

    def mature_candidates(self, now: float, active_keys: set[str]) -> list[ThoughtCandidate]:
        """Return matured incubated thoughts that resonate with current context."""
        if not self.config.enable_thought_separation:
            return []
        for k in [k for k, v in self._incubation.items() if now > v.expires_ts]:
            del self._incubation[k]
        out: list[ThoughtCandidate] = []
        for item in self._incubation.values():
            if item.support_count < 2 or now - item.updated_ts < 12.0:
                continue
            cand = item.candidate
            if active_keys and not (active_keys & (set(cand.entities) | {cand.topic_key})):
                continue
            boost = self.config.incubation_boost * item.maturation
            out.append(
                ThoughtCandidate(
                    thought_id=f"{cand.thought_id}_mat",
                    source=cand.source,
                    topic_key=cand.topic_key,
                    text=cand.text,
                    intent=cand.intent,
                    emotion=cand.emotion,
                    animation_hint=cand.animation_hint,
                    interrupt=cand.interrupt,
                    priority=cand.priority,
                    urge=clamp(cand.urge + boost),
                    memory_relevance=clamp(cand.memory_relevance + 0.5 * boost),
                    novelty=cand.novelty,
                    timing=clamp(cand.timing + 0.08),
                    information_gap=cand.information_gap,
                    expected_impact=clamp(cand.expected_impact + 0.5 * boost),
                    urgency=cand.urgency,
                    coherence=clamp(cand.coherence + 0.06),
                    entities=list(cand.entities),
                    memory_ids=list(cand.memory_ids),
                    staged_topic_id=cand.staged_topic_id,
                    opinion_topic=cand.opinion_topic,
                    used_llm=False,
                )
            )
        return out[:2]

    def value_of_information(self, candidate: ThoughtCandidate, eff_novelty: float) -> float:
        return clamp(
            0.32 * eff_novelty
            + 0.28 * clamp(candidate.expected_impact)
            + 0.22 * clamp(candidate.information_gap)
            + 0.18 * clamp(candidate.memory_relevance)
        )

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

        # v2: VoI × Timing synergy gently rewards high-information remarks in good windows
        voi = self.value_of_information(candidate, eff_novelty)
        timing_fit = clamp(candidate.timing)
        blended = 0.85 * raw + 0.15 * math.sqrt(max(0.0, voi * timing_fit))
        if c.enable_emotion_dynamics:
            blended *= 1.0 - c.fatigue_speak_damp * emotion.fatigue
        return round(clamp(blended, 0.0, 1.0), 4)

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
        if not spoken and score >= self.config.defer_threshold * 0.85:
            self.incubate(candidate, now=t_sec)
        elif spoken and candidate.topic_key in self._incubation:
            del self._incubation[candidate.topic_key]
