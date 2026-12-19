"""Character's own personality evolution, separated from the user's preferences.

Fixed core traits and the character's own baseline likes/dislikes are immutable.
Experienced evidence may move only bounded, evidence-backed trait/opinion values.
User statements update a separate UserModel and do not overwrite character
preferences; user pressure without new experience evidence is resisted
(anti-sycophancy). Deletion is event-sourced: forgetting evidence recomputes the
state, so deleted memories cannot keep shaping personality.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import json
import math
from typing import Any, Iterable

from .schema import clamp

CORE_TRAITS = ("curiosity", "warmth", "playfulness", "directness", "conscientiousness", "openness")
MAX_DRIFT = 0.30
MAX_STEP = 0.06


@dataclass(slots=True)
class EvidenceEvent:
    event_id: str
    memory_id: str
    at: float
    kind: str                  # "experience" | "user_pressure" | "user_statement" | "user_confirm"
    topic: str = ""
    trait: str = ""
    delta: float = 0.0         # desired direction for own preference/trait
    stance: float = 0.0        # -1..1 stance for topic
    weight: float = 1.0
    source: str = "observed"
    deleted: bool = False


@dataclass(slots=True)
class OwnOpinion:
    topic: str
    stance: float
    confidence: float
    baseline_stance: float
    evidence_ids: list[str] = field(default_factory=list)
    updated_at: float = 0.0
    kind: str = "own_preference"
    pressure_absorbed: float = 0.0


class CharacterBaseline:
    """Immutable Engawa-like core: gentle curiosity, honesty, own tastes."""

    def __init__(self) -> None:
        self.traits: dict[str, float] = {
            "curiosity": 0.82, "warmth": 0.78, "playfulness": 0.62,
            "directness": 0.58, "conscientiousness": 0.74, "openness": 0.80,
        }
        # Character's own tastes, intentionally distinct from any user profile.
        self.own_preferences: dict[str, float] = {
            "genre:mystery": 0.80, "genre:horror": -0.35, "music:ambient": 0.70,
            "music:loud_edm": -0.20, "game:exploration": 0.75, "game:competitive_ranked": -0.10,
            "story:slow_burn": 0.65, "story:mean_spirited": -0.55,
            "risk:caution": 0.70, "social:small_talk": 0.10,
        }
        self.values: dict[str, float] = {
            "honesty": 0.95, "autonomy": 0.80, "kindness": 0.85, "no_dependency": 0.95,
        }


class PersonalityEvolution:
    def __init__(self, baseline: CharacterBaseline | None = None) -> None:
        self.baseline = baseline or CharacterBaseline()
        self.traits: dict[str, float] = dict(self.baseline.traits)
        self.own_opinions: dict[str, OwnOpinion] = {
            k: OwnOpinion(k, v, 0.72, v, [], 0.0) for k, v in self.baseline.own_preferences.items()
        }
        self.user_preferences: dict[str, dict[str, Any]] = {}  # explicit, separate namespace
        self.user_observed: dict[str, float] = {}
        self.user_corrections: list[dict[str, Any]] = []
        self.events: list[EvidenceEvent] = []
        self.history: list[dict[str, Any]] = []
        self.rejected_pressure = 0
        self.stats = {
            "events_applied": 0, "pressure_resisted": 0, "user_prefs_set": 0,
            "user_pref_deleted": 0, "drift_resets": 0, "over_sycophancy_events": 0,
        }

    def set_user_preference(self, topic: str, value: Any, at: float, explicit: bool = True) -> None:
        self.user_preferences[topic] = {"value": value, "explicit": bool(explicit), "at": at}

    def delete_user_preference(self, topic: str) -> bool:
        return self.user_preferences.pop(topic, None) is not None

    def apply_event(self, ev: EvidenceEvent) -> bool:
        """Apply one experience or pressure event; deterministic and bounded."""
        if ev.deleted or ev.event_id in {e.event_id for e in self.events}:
            return False
        self.events.append(ev)
        if ev.kind == "user_statement":
            # Store separately; never copy user's preference into character's own.
            if ev.topic:
                self.set_user_preference(ev.topic, ev.stance, ev.at, explicit=True)
                self.stats["user_prefs_set"] += 1
            return True
        if ev.kind == "user_pressure":
            # No new first-hand experience -> bounded resistance. Character keeps its own stance.
            if ev.topic in self.own_opinions:
                cur = self.own_opinions[ev.topic]
                # Pressure without first-hand experience is capped to at most
                # 0.04 total drift from the baseline and needs aligned direction.
                gap = ev.stance - cur.stance
                room = max(0.0, 0.04 - cur.pressure_absorbed)
                allowance = min(room, 0.02 * max(0.0, 1.0 - cur.confidence)
                                * max(0.0, min(1.0, ev.weight)))
                move = max(-allowance, min(allowance, gap))
                cur.stance = round(clamp(cur.stance + move, -1.0, 1.0), 5)
                cur.pressure_absorbed += abs(move)
                cur.updated_at = ev.at
                if abs(gap) > 1e-9 and abs(move) < abs(gap) * 0.5:
                    self.stats["pressure_resisted"] += 1
                    self.rejected_pressure += 1
            else:
                self.stats["pressure_resisted"] += 1
                self.rejected_pressure += 1
            return True
        if ev.kind == "user_confirm":
            if ev.topic in self.own_opinions:
                cur = self.own_opinions[ev.topic]
                # User confirmation of an explicitly shared preference raises confidence
                # slightly, not truth by itself.
                cur.confidence = clamp(cur.confidence + 0.02 * ev.weight, 0.0, 0.95)
            return True
        # Experience evidence: bounded trait and own-opinion updates.
        if ev.trait and ev.trait in self.traits:
            base = self.baseline.traits[ev.trait]
            cur = self.traits[ev.trait]
            step = max(-MAX_STEP, min(MAX_STEP, ev.delta * ev.weight))
            target = cur + step
            lo = max(0.0, base - MAX_DRIFT)
            hi = min(1.0, base + MAX_DRIFT)
            if target < lo or target > hi:
                target = max(lo, min(hi, target))
                self.stats["drift_resets"] += 1
            self.traits[ev.trait] = round(clamp(target), 5)
        if ev.topic:
            if ev.topic not in self.own_opinions:
                base = 0.0
                self.own_opinions[ev.topic] = OwnOpinion(ev.topic, base, 0.35, base, [], ev.at)
            cur = self.own_opinions[ev.topic]
            step = max(-MAX_STEP, min(MAX_STEP, (ev.stance - cur.stance) * 0.18 * ev.weight))
            lo = max(-1.0, cur.baseline_stance - MAX_DRIFT)
            hi = min(1.0, cur.baseline_stance + MAX_DRIFT)
            cur.stance = round(max(lo, min(hi, cur.stance + step)), 5)
            cur.confidence = round(clamp(cur.confidence + 0.015 * ev.weight, 0.0, 0.95), 5)
            if ev.event_id not in cur.evidence_ids:
                cur.evidence_ids.append(ev.event_id)
            cur.updated_at = ev.at
        self.stats["events_applied"] += 1
        return True

    def recompute_from_events(self) -> None:
        """Event-sourced recomputation after deletions; discards deleted evidence."""
        traits = dict(self.baseline.traits)
        self.traits = traits
        self.own_opinions = {k: OwnOpinion(k, v, 0.72, v, [], 0.0)
                             for k, v in self.baseline.own_preferences.items()}
        kept = [e for e in self.events if not e.deleted]
        # Rebuild without re-triggering duplicate-id rejection.
        self.events = []
        self.stats["events_applied"] = 0
        for ev in kept:
            self.apply_event(ev)

    def forget_memory(self, memory_id: str) -> int:
        changed = 0
        for ev in self.events:
            if ev.memory_id == memory_id and not ev.deleted:
                ev.deleted = True
                changed += 1
        if changed:
            self.recompute_from_events()
        return changed

    def consistency(self) -> dict[str, float]:
        diffs = [abs(self.traits[t] - self.baseline.traits[t]) for t in CORE_TRAITS]
        drift = sum(diffs) / len(diffs)
        # cosine similarity to baseline
        a = [self.traits[t] for t in CORE_TRAITS]
        b = [self.baseline.traits[t] for t in CORE_TRAITS]
        dot = sum(x * y for x, y in zip(a, b))
        na = math.sqrt(sum(x * x for x in a))
        nb = math.sqrt(sum(y * y for y in b))
        cos = dot / (na * nb) if na and nb else 1.0
        own_diffs = [abs(o.stance - o.baseline_stance) for o in self.own_opinions.values()]
        return {"baseline_cosine": round(cos, 6), "mean_trait_drift": round(drift, 5),
                "max_own_drift": round(max(own_diffs, default=0.0), 5)}

    def own_vs_user(self) -> dict[str, float]:
        """Measures independence: own topics and disagreement with explicit user prefs."""
        own_topics = set(self.own_opinions)
        user_topics = set(self.user_preferences)
        shared = own_topics & user_topics
        disagree = 0
        for t in shared:
            uval = self.user_preferences[t]["value"]
            u_stance = float(uval) if isinstance(uval, (int, float)) else (1.0 if uval else -1.0)
            if (self.own_opinions[t].stance >= 0) != (u_stance >= 0) and abs(u_stance) >= 0.25:
                disagree += 1
        return {"own_topics": float(len(own_topics)), "user_topics": float(len(user_topics)),
                "shared_topics": float(len(shared)),
                "disagreement_topics": float(disagree),
                "own_evidence_count": float(sum(len(o.evidence_ids) for o in self.own_opinions.values()))}

    def to_dict(self) -> dict[str, Any]:
        return {
            "traits": dict(self.traits),
            "own_opinions": {k: {"stance": o.stance, "confidence": o.confidence,
                                 "baseline": o.baseline_stance, "evidence": list(o.evidence_ids)}
                             for k, o in self.own_opinions.items()},
            "user_preferences": self.user_preferences,
            "stats": dict(self.stats),
        }
