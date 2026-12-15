"""M7: Topic staging buffer, TTL/lifespan, and contextual resurfacing.

Clean-room design references:
  - N.E.K.O `docs/design/deep-topic-hooks.md` & `main_logic/topic/delivery.py`
    (Apache-2.0, c16203a3): hook is a signal, not a forced send command; `is_ready` != ok to
    interrupt now; defer/ack semantics; only mark surfaced once actually emitted; exclude private sources.
"""
from __future__ import annotations

from ..types import EngineConfig, StagedTopic, ThoughtCandidate, clamp, cjk_tokens


class TopicBufferModule:
    """M7: Holds deferred thoughts until a natural quiet opening or contextual resonance."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self._topics: list[StagedTopic] = []
        self._surfaced_keys: dict[str, float] = {}
        self._next_id = 1

    def _new_id(self) -> str:
        tid = f"stg_{self._next_id:04d}"
        self._next_id += 1
        return tid

    def active_count(self) -> int:
        return sum(1 for t in self._topics if t.status == "STAGED")

    def staged_list(self) -> list[StagedTopic]:
        return [t for t in self._topics if t.status == "STAGED"]

    def expire(self, now: float, session_id: str) -> int:
        if not self.config.enable_topic_buffer:
            return 0
        count = 0
        for item in self._topics:
            if item.status != "STAGED":
                continue
            cross_expired = (item.session_id != session_id) and (not item.allow_cross_session)
            ttl_expired = now > item.expires_ts
            if cross_expired or ttl_expired:
                item.status = "EXPIRED"
                count += 1
        return count

    def stage(
        self,
        candidate: ThoughtCandidate,
        *,
        now: float,
        session_id: str,
        work: str,
        priority: float,
        privacy_blocked: bool,
        allow_cross_session: bool = False,
    ) -> StagedTopic | None:
        if not self.config.enable_topic_buffer or privacy_blocked:
            return None
        if not candidate.text.strip():
            return None

        # Deduplicate against currently staged topics
        new_kw = cjk_tokens(candidate.topic_key + " " + " ".join(candidate.entities))
        for existing in self._topics:
            if existing.status != "STAGED":
                continue
            if existing.topic_key == candidate.topic_key:
                existing.priority = max(existing.priority, clamp(priority))
                existing.defer_count += 1
                existing.last_deferred_ts = now
                if priority >= existing.priority:
                    existing.text = candidate.text
                return existing
            old_kw = set(existing.keywords)
            if new_kw and old_kw and len(new_kw & old_kw) / max(1, len(new_kw | old_kw)) >= 0.72:
                existing.priority = max(existing.priority, clamp(priority))
                existing.defer_count += 1
                existing.last_deferred_ts = now
                return existing

        # Do not re-stage a topic that was surfaced very recently
        last_surf = self._surfaced_keys.get(candidate.topic_key)
        if last_surf is not None and now - last_surf < self.config.anti_repeat_fg_ttl_sec:
            return None

        ttl = self.config.topic_cross_session_ttl_sec if allow_cross_session else self.config.topic_ttl_sec
        item = StagedTopic(
            topic_id=self._new_id(),
            topic_key=candidate.topic_key,
            text=candidate.text,
            intent="resurface",
            entities=list(candidate.entities),
            keywords=sorted(new_kw)[:24],
            priority=clamp(priority),
            created_ts=now,
            expires_ts=now + ttl,
            session_id=session_id,
            work=work,
            allow_cross_session=allow_cross_session,
            emotion=candidate.emotion,
            animation_id=candidate.animation_hint or "explain",
            opinion_topic=candidate.opinion_topic,
            memory_ids=list(candidate.memory_ids),
            defer_count=1,
            last_deferred_ts=now,
        )
        self._topics.append(item)
        # Bound capacity by dropping lowest-priority oldest staged item
        staged = self.staged_list()
        if len(staged) > self.config.max_staged_topics:
            staged.sort(key=lambda x: (x.priority, x.created_ts))
            staged[0].status = "DROPPED"
        return item

    def resurface_candidates(
        self,
        *,
        now: float,
        session_id: str,
        work: str,
        active_entities: set[str],
        quiet_gap_sec: float,
        is_busy: bool,
    ) -> list[ThoughtCandidate]:
        """Return candidate thoughts from ready staged topics (respecting age decay & resonance)."""
        if not self.config.enable_topic_buffer or is_busy:
            return []
        self.expire(now, session_id)
        out: list[ThoughtCandidate] = []
        for item in self.staged_list():
            # Give at least a short beat after deferral before resurfacing
            if now - item.last_deferred_ts < 15.0:
                continue
            same_work = bool(work and item.work == work)
            resonance = len(active_entities & set(item.entities)) > 0
            quiet_opening = quiet_gap_sec >= self.config.resurface_quiet_gap_sec
            if not (resonance or quiet_opening or (same_work and item.priority >= 0.62)):
                continue
            life_frac = clamp((item.expires_ts - now) / max(1.0, item.expires_ts - item.created_ts))
            boost = self.config.resurface_resonance_boost if resonance else (0.14 if quiet_opening else 0.0)
            urge = clamp(item.priority * (0.65 + 0.35 * life_frac) + boost)
            prefix = "さっき気になっていたのですが、" if item.session_id == session_id else "ふと思い出したのですが、"
            text = item.text if item.text.startswith(("さっき", "ふと", "そういえば", "前に")) else (prefix + item.text)
            out.append(
                ThoughtCandidate(
                    thought_id=f"th_res_{item.topic_id}",
                    source="staged_resurface",
                    topic_key=item.topic_key,
                    text=text[:82],
                    intent="resurface",
                    emotion=item.emotion or "curious",
                    animation_hint=item.animation_id or "explain",
                    interrupt="false",
                    priority="normal",
                    urge=urge,
                    memory_relevance=0.80 if resonance else 0.62,
                    novelty=clamp(0.75 * life_frac + 0.15),
                    timing=0.88 if quiet_opening else 0.72,
                    information_gap=0.45,
                    expected_impact=clamp(item.priority + 0.10),
                    urgency=clamp(0.30 + (1.0 - life_frac) * 0.35),
                    coherence=0.84 if (resonance or same_work) else 0.62,
                    entities=list(item.entities),
                    memory_ids=list(item.memory_ids),
                    staged_topic_id=item.topic_id,
                    opinion_topic=item.opinion_topic,
                )
            )
        out.sort(key=lambda c: c.urge, reverse=True)
        return out[:2]

    def ack_surfaced(self, topic_id: str | None, now: float) -> bool:
        """Mark a staged topic as surfaced ONLY after it was genuinely emitted to the user."""
        if not topic_id:
            return False
        for item in self._topics:
            if item.topic_id == topic_id and item.status == "STAGED":
                item.status = "SURFACED"
                item.surfaced_ts = now
                self._surfaced_keys[item.topic_key] = now
                return True
        return False

    def drop_by_keyword(self, keyword: str) -> int:
        if not keyword:
            return 0
        dropped = 0
        for item in self._topics:
            if item.status == "STAGED" and (keyword in item.text or keyword in item.topic_key or keyword in item.entities):
                item.status = "DROPPED"
                dropped += 1
        return dropped
