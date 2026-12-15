"""M5: Autonomous interest & goal formation.

Seeded from Tohoku Itako's `CharacterProfile.ITAKO.interests` and dynamically updated
from recurring topics, unresolved questions (information gaps), and M10 reflections.
Multi-session interests decay more slowly, encouraging authentic continuity.
"""
from __future__ import annotations

import math

from ..persona import ITAKO_PERSONA
from ..types import AutonomousGoal, EngineConfig, InterestNode, PerceptionPacket, clamp


class InterestModule:
    """M5: Tracks persistent interests and spawns/completes lightweight autonomous goals."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.interests: dict[str, InterestNode] = {}
        self.goals: list[AutonomousGoal] = []
        self._next_goal_id = 1
        self._last_t: float | None = None
        for topic in ITAKO_PERSONA.seed_interests:
            self.interests[topic] = InterestNode(
                topic=topic,
                strength=0.45,
                info_gap=0.15,
                first_seen_ts=0.0,
                last_seen_ts=0.0,
                sessions_seen={"seed"},
                mentions=1,
                seeded=True,
            )

    def _new_goal_id(self) -> str:
        gid = f"goal_{self._next_goal_id:04d}"
        self._next_goal_id += 1
        return gid

    def active_topic_set(self, min_strength: float = 0.35) -> set[str]:
        if not self.config.enable_interest_module:
            return set()
        return {k for k, v in self.interests.items() if v.strength >= min_strength}

    def top_interests(self, limit: int = 5) -> list[InterestNode]:
        if not self.config.enable_interest_module:
            return []
        return sorted(self.interests.values(), key=lambda n: n.strength + 0.3 * n.info_gap, reverse=True)[:limit]

    def active_goals(self) -> list[AutonomousGoal]:
        if not self.config.enable_interest_module:
            return []
        return [g for g in self.goals if g.status == "ACTIVE"]

    def update(
        self,
        packet: PerceptionPacket,
        *,
        session_id: str,
        open_question: str,
        resolved_question: str,
        reflection_topics: list[str] | None = None,
    ) -> list[AutonomousGoal]:
        t = packet.t_sec
        if not self.config.enable_interest_module:
            self._last_t = t
            return []

        if self._last_t is not None and t > self._last_t:
            dt_hr = min((t - self._last_t) / 3600.0, 168.0)
            for node in self.interests.values():
                # Multi-session interests decay much more slowly (continuity)
                n_sessions = max(1, len(node.sessions_seen - {"seed"}))
                rate = self.config.interest_decay_per_hour / math.sqrt(n_sessions)
                floor = 0.25 if node.seeded else 0.05
                node.strength = max(floor, node.strength - rate * dt_hr)
                node.info_gap = max(0.0, node.info_gap - 0.03 * dt_hr)
        self._last_t = t

        # Expire old goals
        for g in self.goals:
            if g.status == "ACTIVE" and t > g.expires_ts:
                g.status = "EXPIRED"

        if packet.privacy_blocked:
            return []

        observed_keys = list(dict.fromkeys(packet.topics + packet.entities + (reflection_topics or [])))
        for key in observed_keys:
            if not key:
                continue
            node = self.interests.get(key)
            if node is None:
                node = InterestNode(
                    topic=key,
                    strength=clamp(0.32 + 0.25 * packet.importance),
                    info_gap=0.45 if open_question else 0.15,
                    first_seen_ts=t,
                    last_seen_ts=t,
                    sessions_seen={session_id},
                    mentions=1,
                )
                self.interests[key] = node
            else:
                cross_bonus = 0.10 if session_id not in node.sessions_seen else 0.0
                node.strength = clamp(node.strength + self.config.interest_boost + cross_bonus)
                if open_question:
                    node.info_gap = clamp(node.info_gap + 0.28)
                node.last_seen_ts = t
                node.sessions_seen.add(session_id)
                node.mentions += 1

        new_goals: list[AutonomousGoal] = []
        if open_question:
            anchor = observed_keys[0] if observed_keys else (packet.work or "shared")
            if not any(g.status == "ACTIVE" and g.topic == anchor and g.kind == "watch_for_resolution" for g in self.goals):
                g = AutonomousGoal(
                    goal_id=self._new_goal_id(),
                    kind="watch_for_resolution",
                    topic=anchor,
                    description=f"疑問「{open_question[:32]}」の答えを見届ける",
                    priority=0.78,
                    created_ts=t,
                    expires_ts=t + 86400.0 * 3,
                )
                self.goals.append(g)
                new_goals.append(g)

        if resolved_question:
            for g in self.goals:
                if g.status == "ACTIVE" and g.kind == "watch_for_resolution":
                    if g.topic in resolved_question or g.topic in observed_keys:
                        g.status = "COMPLETED"
                        if g.topic in self.interests:
                            self.interests[g.topic].info_gap = 0.05

        return new_goals

    def continuity_score(self) -> float:
        """Fraction of non-seed interests that persisted across >= 2 distinct sessions."""
        if not self.config.enable_interest_module:
            return 0.0
        learned = [n for n in self.interests.values() if not n.seeded and n.mentions >= 2]
        if not learned:
            return 0.0
        multi = sum(1 for n in learned if len(n.sessions_seen - {"seed"}) >= 2)
        return round(multi / len(learned), 4)
