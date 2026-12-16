"""M5 (v2): Autonomous interest & goal formation with Ebbinghaus power-law retention,
spaced-rehearsal stability growth, satiation/boredom damping, and reflection-driven goals.
"""
from __future__ import annotations

import math

from ..persona import ITAKO_PERSONA
from ..types import AutonomousGoal, EngineConfig, InterestNode, PerceptionPacket, clamp


class InterestModule:
    """M5 (v2): Tracks long-term interests with power-law retention, satiation damping,
    and reflection-driven autonomous goals."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self.interests: dict[str, InterestNode] = {}
        self.goals: list[AutonomousGoal] = []
        self._next_goal_id = 1
        self._last_t: float | None = None
        for topic in ITAKO_PERSONA.seed_interests:
            self.interests[topic] = InterestNode(
                topic=topic,
                strength=0.46,
                info_gap=0.15,
                first_seen_ts=0.0,
                last_seen_ts=0.0,
                sessions_seen={"seed"},
                mentions=1,
                seeded=True,
                stability_hr=72.0,
                satiation=0.0,
            )

    def _new_goal_id(self) -> str:
        gid = f"goal_{self._next_goal_id:04d}"
        self._next_goal_id += 1
        return gid

    def effective_interest(self, node: InterestNode) -> float:
        """Interest priority modulated by short-term satiation (prevents obsessive repetition)."""
        return clamp(node.strength * (1.0 - 0.55 * node.satiation) + 0.28 * node.info_gap)

    def active_topic_set(self, min_strength: float = 0.35) -> set[str]:
        if not self.config.enable_interest_module:
            return set()
        return {k for k, v in self.interests.items() if v.strength >= min_strength and v.satiation < 0.82}

    def top_interests(self, limit: int = 5) -> list[InterestNode]:
        if not self.config.enable_interest_module:
            return []
        return sorted(self.interests.values(), key=self.effective_interest, reverse=True)[:limit]

    def interest_weight(self, topic: str) -> float:
        if not self.config.enable_interest_module:
            return 0.0
        node = self.interests.get(topic)
        if node is None:
            return 0.0
        return self.effective_interest(node)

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
            dt_hr = min((t - self._last_t) / 3600.0, 24.0 * 90.0)
            sat_decay = math.pow(0.5, dt_hr / max(0.5, self.config.satiation_half_life_hr))
            alpha = max(1e-4, self.config.ebbinghaus_alpha)
            beta = clamp(self.config.ebbinghaus_beta, 0.10, 1.20)
            for node in self.interests.values():
                # v2: Ebbinghaus power-law retention (1 + alpha * dt / stability)^(-beta)
                # Preserves multi-session long-term interests across 90-day timelines & absences!
                retention = math.pow(1.0 + alpha * dt_hr / max(1.0, node.stability_hr), -beta)
                floor = 0.26 if node.seeded else (0.14 if len(node.sessions_seen - {"seed"}) >= 2 else 0.04)
                node.strength = max(floor, floor + (node.strength - floor) * retention)
                node.info_gap = max(0.0, node.info_gap * math.pow(0.5, dt_hr / 36.0))
                node.satiation = clamp(node.satiation * sat_decay)
        self._last_t = t

        # Expire old goals
        for g in self.goals:
            if g.status == "ACTIVE" and t > g.expires_ts:
                g.status = "EXPIRED"

        if packet.privacy_blocked or packet.is_hud_oscillation:
            return []

        refl_list = [r for r in (reflection_topics or []) if r]
        observed_keys = list(dict.fromkeys(packet.topics + packet.entities + refl_list))
        for key in observed_keys:
            if not key:
                continue
            node = self.interests.get(key)
            if node is None:
                node = InterestNode(
                    topic=key,
                    strength=clamp(0.34 + 0.25 * packet.importance),
                    info_gap=0.45 if open_question else 0.16,
                    first_seen_ts=t,
                    last_seen_ts=t,
                    sessions_seen={session_id},
                    mentions=1,
                    stability_hr=24.0,
                    satiation=0.10,
                )
                self.interests[key] = node
            else:
                gap_hr = max(0.0, (t - node.last_seen_ts) / 3600.0)
                is_new_session = session_id not in node.sessions_seen
                # Spacing effect: re-encountering after a meaningful gap grows Ebbinghaus stability
                if is_new_session or gap_hr >= 2.0:
                    node.stability_hr = min(24.0 * 180.0, node.stability_hr * (1.0 + 0.55 * math.log1p(gap_hr + (6.0 if is_new_session else 0.0))))
                    node.satiation = clamp(node.satiation * 0.45)
                else:
                    # Rapid repeated exposure within short window builds satiation (boredom damping)
                    node.satiation = clamp(node.satiation + self.config.satiation_gain * (1.0 - 0.3 * node.satiation))

                cross_bonus = 0.12 if is_new_session else 0.0
                gain = (self.config.interest_boost * (1.0 - 0.5 * node.satiation)) + cross_bonus
                node.strength = clamp(node.strength + gain)
                if open_question:
                    node.info_gap = clamp(node.info_gap + 0.28)
                node.last_seen_ts = t
                node.sessions_seen.add(session_id)
                node.mentions += 1

        new_goals: list[AutonomousGoal] = []
        active_now = self.active_goals()
        if open_question and len(active_now) < 8:
            anchor = observed_keys[0] if observed_keys else (packet.work or "shared")
            if not any(g.status == "ACTIVE" and g.topic == anchor and g.kind == "watch_for_resolution" for g in self.goals):
                g = AutonomousGoal(
                    goal_id=self._new_goal_id(),
                    kind="watch_for_resolution",
                    topic=anchor,
                    description=f"疑問「{open_question[:32]}」の答えを見届ける",
                    priority=0.78,
                    created_ts=t,
                    expires_ts=t + 86400.0 * 7,
                )
                self.goals.append(g)
                new_goals.append(g)

        # v2: Reflection-driven autonomous goal formation
        for rtopic in refl_list[:2]:
            if len(self.active_goals()) >= 8:
                break
            if not any(g.status == "ACTIVE" and g.topic == rtopic and g.kind == "share_association" for g in self.goals):
                g = AutonomousGoal(
                    goal_id=self._new_goal_id(),
                    kind="share_association",
                    topic=rtopic,
                    description=f"内省で深まった「{rtopic[:24]}」の気づきを自然な折に共有する",
                    priority=0.68,
                    created_ts=t,
                    expires_ts=t + 86400.0 * 14,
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
        """Fraction of non-seed interests that persisted across >= 2 distinct sessions with healthy strength."""
        if not self.config.enable_interest_module:
            return 0.0
        learned = [n for n in self.interests.values() if not n.seeded and n.mentions >= 2]
        if not learned:
            return 0.0
        multi = sum(1 for n in learned if len(n.sessions_seen - {"seed"}) >= 2 and n.strength >= 0.25)
        return round(multi / len(learned), 4)
