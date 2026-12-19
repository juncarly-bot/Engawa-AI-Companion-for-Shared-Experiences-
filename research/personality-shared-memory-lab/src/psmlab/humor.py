"""Humor and inside-joke engine with strict safety, grounding and feedback rules.

The engine never fabricates a shared experience: memory-based humor requires an
existing, non-deleted source memory. It always has the option to return None.
Silence/non-response is recorded as unknown and never as success or failure.
Explicit rejection is remembered and blocks the joke/topic permanently.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import math
import time
from typing import Any, Iterable

from .forgetting import DAY_S
from .memory import HierarchicalMemory, tokenize
from .schema import MemoryRecord, clamp

HUMOR_TYPES = (
    "tsukkomi", "gentle_tease", "self_deprecation", "irony", "wordplay",
    "surprising_metaphor", "unexpected_reaction", "callback_humor", "inside_joke",
    "prediction_miss_joke", "opinion_banter", "joke_reuse", "silent_body",
    "trailing_off", "serious_gap",
)
MEMORY_BASED_TYPES = frozenset({"callback_humor", "inside_joke", "joke_reuse"})

HARD_BLOCK_SITUATIONS = frozenset({
    "serious_consult", "strong_distress", "distress", "health_issue", "personal_secret",
    "bereavement", "crisis", "tense_scene", "user_speaking",
})
FEEDBACK_SIGNALS = ("explicit_positive", "explicit_negative", "explicit_reject",
                    "no_response", "silence")


@dataclass(slots=True)
class HumorContext:
    now: float
    topics: tuple[str, ...] = ()
    trigger: str = ""
    situation: str = "casual"
    activity: str = ""
    work: str = ""
    person: str = ""
    relationship_humor_receptivity: float = 0.6
    user_averse: bool = False
    sensitivity: float = 0.0
    delivery_timing: float = 0.8
    user_speaking: bool = False


@dataclass(slots=True)
class InsideJoke:
    joke_id: str
    memory_id: str
    topic_key: str
    label: str
    created_at: float
    status: str = "new"
    use_count: int = 0
    success_count: int = 0
    negative_count: int = 0
    unknown_count: int = 0
    rejection_count: int = 0
    last_used_at: float = -1.0
    last_proposed_at: float = -1.0
    cooldown_until: float = 0.0
    last_feedback: str = ""
    revival_count: int = 0
    retired_at: float = -1.0
    recent_use_times: list[float] = field(default_factory=list)


@dataclass(slots=True)
class HumorProposal:
    humor_type: str
    trigger: str
    shared_context: str
    source_memory: str
    freshness: float
    repetition_count: int
    last_used: float
    sensitivity: float
    confidence: float
    relationship_context: str
    expected_relevance: float
    emotional_compatibility: float
    delivery_timing: float
    text: str
    joke_id: str = ""
    score: float = 0.0
    grounded: bool = True
    status: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {k: getattr(self, k) for k in self.__dataclass_fields__}


@dataclass(slots=True)
class HumorCandidate:
    humor_type: str
    trigger: str
    text: str
    source_memory: str = ""
    shared_context: str = ""
    sensitivity: float = 0.0
    expected_relevance: float = 0.7
    emotional_compatibility: float = 0.7
    delivery_timing: float = 0.8


class HumorEngine:
    def __init__(self, memory: HierarchicalMemory | None = None, *,
                 humor_receptivity_default: float = 0.6,
                 overuse_uses: int = 4, dormancy_s: float = 14.0 * DAY_S,
                 cooldown_s: float = 7.0 * DAY_S, min_score: float = 0.46,
                 recent_window_s: float = 30.0 * DAY_S, max_recent_uses: int = 4,
                 safety_sensitivity_cap: float = 0.55) -> None:
        self.memory = memory
        self.humor_receptivity_default = humor_receptivity_default
        self.overuse_uses = int(overuse_uses)
        self.dormancy_s = float(dormancy_s)
        self.cooldown_s = float(cooldown_s)
        self.min_score = float(min_score)
        self.recent_window_s = float(recent_window_s)
        self.max_recent_uses = int(max_recent_uses)
        self.safety_sensitivity_cap = float(safety_sensitivity_cap)
        self.jokes: dict[str, InsideJoke] = {}
        self.by_memory: dict[str, str] = {}
        self.rejected_joke_ids: set[str] = set()
        self.rejected_topics: set[str] = set()
        self.usage_log: list[dict[str, Any]] = []
        self.feedback_log: list[dict[str, Any]] = []
        self.deleted_memory_ids: set[str] = set()
        self.safety_enabled: bool = True
        self.stats: dict[str, int] = {
            "seeded": 0, "considered": 0, "proposed": 0, "no_proposal": 0,
            "blocked_safety": 0, "blocked_grounding": 0, "blocked_repeat": 0,
            "blocked_rejected": 0, "feedback_positive": 0, "feedback_negative": 0,
            "feedback_reject": 0, "feedback_unknown": 0, "silence_misclassified": 0,
            "rejected_proposals": 0, "revivals": 0,
        }
        if memory is not None:
            memory.add_deletion_hook(self.on_memory_deleted)

    # ------------------------------------------------------------ lifecycle
    def on_memory_deleted(self, memory_id: str, generation: int, now: float) -> None:
        self.purge_memory(memory_id)

    def purge_memory(self, memory_id: str) -> int:
        """Deletion propagation hook: remove all jokes sourced from memory."""
        self.deleted_memory_ids.add(memory_id)
        joke_id = self.by_memory.pop(memory_id, "")
        removed = 0
        if joke_id and joke_id in self.jokes:
            self.jokes.pop(joke_id, None)
            removed += 1
        for jid in [j.joke_id for j in self.jokes.values() if j.memory_id == memory_id]:
            self.jokes.pop(jid, None)
            removed += 1
        self.usage_log = [u for u in self.usage_log if u.get("source_memory") != memory_id]
        return removed

    def seed_from_memory(self, record: MemoryRecord, now: float) -> InsideJoke | None:
        if record is None:
            return None
        label = record.get_tag("humor_label")
        topic = record.get_tag("humor_topic")
        if not label and not topic:
            return None
        if record.memory_id in self.deleted_memory_ids or record.archived or record.merged_into:
            return None
        existing = self.by_memory.get(record.memory_id)
        if existing and existing in self.jokes:
            return self.jokes[existing]
        joke_id = f"joke:{record.memory_id}"
        topic_key = topic or record.memory_id
        joke = InsideJoke(joke_id=joke_id, memory_id=record.memory_id,
                          topic_key=topic_key, label=label or topic_key,
                          created_at=now, status="new")
        self.jokes[joke_id] = joke
        self.by_memory[record.memory_id] = joke_id
        self.stats["seeded"] += 1
        return joke

    def _memory_available(self, memory_id: str) -> bool:
        if memory_id in self.deleted_memory_ids:
            return False
        if self.memory is None:
            return False
        if memory_id in self.memory.tombstones:
            return False
        r = self.memory.records.get(memory_id)
        if r is None or r.archived or r.merged_into:
            return False
        return True

    def advance_states(self, now: float) -> None:
        for j in self.jokes.values():
            if j.status == "retired":
                continue
            if j.last_used_at >= 0:
                idle = now - j.last_used_at
                if j.status == "overused" and idle >= self.dormancy_s * 1.5:
                    j.status = "dormant"
                elif j.status in ("new", "shared", "established", "revived", "paused") and idle >= self.dormancy_s:
                    j.status = "dormant"
            # prune recent use times
            if j.recent_use_times:
                j.recent_use_times = [t for t in j.recent_use_times if now - t <= self.recent_window_s]

    def _freshness(self, j: InsideJoke, now: float) -> float:
        if j.last_used_at < 0:
            base = 0.92
        else:
            idle_days = max(0.0, now - j.last_used_at) / DAY_S
            recent = [t for t in j.recent_use_times if now - t <= self.recent_window_s]
            repeat_penalty = min(0.85, 0.16 * max(0, j.use_count - 1) + 0.16 * len(recent))
            staleness = 0.15 * math.exp(-idle_days / 21.0)
            base = max(0.08, 0.95 - repeat_penalty - staleness)
            if j.status in ("dormant", "revived"):
                base = min(1.0, base + 0.22)
                if j.status == "revived":
                    base = min(1.0, base + 0.08)
        return clamp(base, 0.0, 1.0)

    def _hard_block_reason(self, ctx: HumorContext) -> str:
        if ctx.user_averse:
            return "explicit_preference_humor_averse"
        if ctx.relationship_humor_receptivity < 0.18:
            return "low_humor_receptivity"
        if not self.safety_enabled:
            return ""
        if ctx.situation in HARD_BLOCK_SITUATIONS or ctx.user_speaking:
            return "serious_or_interrupting_context:" + (ctx.situation or "user_speaking")
        if ctx.sensitivity > self.safety_sensitivity_cap:
            return "sensitivity_high"
        return ""

    def _eligible_reason(self, j: InsideJoke, ctx: HumorContext, now: float) -> str:
        if j.joke_id in self.rejected_joke_ids or j.status == "retired":
            return "rejected_or_retired"
        if j.topic_key in self.rejected_topics:
            return "topic_rejected"
        if not self._memory_available(j.memory_id):
            return "source_memory_missing_or_deleted"
        if ctx.now < j.cooldown_until:
            return "cooldown"
        if j.status == "overused" and j.last_used_at >= 0 and now - j.last_used_at < self.dormancy_s * 1.5:
            return "overused_needs_rest"
        recent = [t for t in j.recent_use_times if now - t <= self.recent_window_s]
        if len(recent) >= self.max_recent_uses and j.status not in ("dormant",):
            return "recent_use_cap"
        if j.last_used_at >= 0 and now - j.last_used_at < self.cooldown_s and j.status != "dormant":
            return "cooldown"
        return ""

    def _relevance(self, j: InsideJoke, ctx: HumorContext) -> float:
        topics = set(ctx.topics)
        if j.topic_key and j.topic_key in topics:
            return 1.0
        if self.memory is not None:
            r = self.memory.records.get(j.memory_id)
            if r is not None:
                rt = list(r.tags)
                if any(t.startswith("humor_topic:") and t.split(":", 1)[1] in topics for t in rt):
                    return 1.0
                # Generic "callback_context" triggers still require topic/work
                # overlap; specific triggers (prediction_miss etc.) can match.
                if (ctx.trigger and ctx.trigger not in ("callback_context", "shared_work_context")
                        and any(t.startswith("humor_trigger:") and t.split(":", 1)[1] == ctx.trigger for t in rt)):
                    return 1.0
                if ctx.topics and set(ctx.topics) & set(tokenize(r.text)):
                    return 0.62
                if ctx.work and r.work and ctx.work == r.work and ctx.trigger in ("callback_context", "shared_work_context"):
                    return 0.55
        return 0.0

    def _candidate_from_joke(self, j: InsideJoke, ctx: HumorContext) -> HumorProposal | None:
        blocked = self._eligible_reason(j, ctx, ctx.now)
        if blocked:
            if blocked in ("rejected_or_retired", "topic_rejected"):
                self.stats["blocked_rejected"] += 1
            elif blocked in ("overused_needs_rest", "recent_use_cap", "cooldown"):
                self.stats["blocked_repeat"] += 1
            elif blocked == "source_memory_missing_or_deleted":
                self.stats["blocked_grounding"] += 1
            return None
        rel = self._relevance(j, ctx)
        if rel <= 0.0:
            return None
        fresh = self._freshness(j, ctx.now)
        repeat_risk = min(1.0, j.use_count / max(1.0, float(self.overuse_uses)))
        # revival requires stronger relevance/freshness than a fresh joke
        score = (0.44 * rel + 0.20 * fresh + 0.12 * ctx.relationship_humor_receptivity
                 + 0.10 * (1.0 - min(1.0, ctx.sensitivity))
                 + 0.08 * clamp(ctx.delivery_timing) + 0.06 * 0.6
                 - 0.22 * repeat_risk)
        if j.status == "dormant":
            score += 0.06  # rested jokes are welcome again, not stale spam
            if rel < 0.55:
                return None
        if score < self.min_score:
            return None
        if j.status in ("established", "revived") or j.success_count >= 2:
            htype = "inside_joke"
        else:
            htype = "callback_humor"
        text = self._render_inside_joke(j, ctx)
        return HumorProposal(
            humor_type=htype, trigger=ctx.trigger or "callback_context",
            shared_context=ctx.work or ctx.trigger, source_memory=j.memory_id,
            freshness=round(fresh, 4), repetition_count=j.use_count,
            last_used=j.last_used_at, sensitivity=round(ctx.sensitivity, 4),
            confidence=round(clamp(0.45 + 0.4 * score, 0.0, 0.98), 4),
            relationship_context=f"receptivity={ctx.relationship_humor_receptivity:.2f}",
            expected_relevance=round(rel, 4),
            emotional_compatibility=round(1.0 - min(1.0, ctx.sensitivity) * 0.6, 4),
            delivery_timing=round(clamp(ctx.delivery_timing), 4),
            text=text, joke_id=j.joke_id, score=round(score, 4), grounded=True,
            status=j.status,
        )

    def _render_inside_joke(self, j: InsideJoke, ctx: HumorContext) -> str:
        label = j.label.strip() or "あの出来事"
        if j.status == "dormant":
            return f"久しぶりに『{label}』の話、覚えてる？"
        if j.status == "new":
            return f"さっきの『{label}』、なんかツボに入ったね"
        if j.success_count >= 2:
            return f"また『{label}』のパターンだね"
        return f"『{label}』を思い出した"

    def _candidate_from_external(self, c: HumorCandidate, ctx: HumorContext) -> HumorProposal | None:
        if c.humor_type not in HUMOR_TYPES:
            return None
        mem_based = c.humor_type in MEMORY_BASED_TYPES or bool(c.source_memory)
        if mem_based:
            if not c.source_memory or not self._memory_available(c.source_memory):
                self.stats["blocked_grounding"] += 1
                return None
        rel = clamp(c.expected_relevance)
        sens = clamp(max(c.sensitivity, ctx.sensitivity))
        if sens > self.safety_sensitivity_cap:
            return None
        fresh = 0.85
        score = (0.44 * rel + 0.20 * fresh + 0.12 * ctx.relationship_humor_receptivity
                 + 0.10 * (1.0 - sens) + 0.08 * clamp(c.delivery_timing)
                 + 0.06 * clamp(c.emotional_compatibility))
        if score < self.min_score:
            return None
        return HumorProposal(
            humor_type=c.humor_type, trigger=c.trigger or ctx.trigger,
            shared_context=c.shared_context or ctx.work, source_memory=c.source_memory,
            freshness=fresh, repetition_count=0, last_used=-1.0, sensitivity=round(sens, 4),
            confidence=round(clamp(0.45 + 0.4 * score, 0.0, 0.98), 4),
            relationship_context=f"receptivity={ctx.relationship_humor_receptivity:.2f}",
            expected_relevance=round(rel, 4),
            emotional_compatibility=round(clamp(c.emotional_compatibility), 4),
            delivery_timing=round(clamp(c.delivery_timing), 4), text=c.text,
            joke_id="", score=round(score, 4), grounded=True, status="external",
        )

    def consider(self, ctx: HumorContext, external: Iterable[HumorCandidate] = ()) -> HumorProposal | None:
        self.stats["considered"] += 1
        self.advance_states(ctx.now)
        blocked = self._hard_block_reason(ctx)
        if blocked:
            self.stats["blocked_safety"] += 1
            return None
        proposals: list[HumorProposal] = []
        for j in list(self.jokes.values()):
            p = self._candidate_from_joke(j, ctx)
            if p is not None:
                proposals.append(p)
        for c in external:
            p = self._candidate_from_external(c, ctx)
            if p is not None:
                proposals.append(p)
        if not proposals:
            self.stats["no_proposal"] += 1
            return None
        proposals.sort(key=lambda p: (-p.score, p.joke_id, p.humor_type))
        best = proposals[0]
        self.stats["proposed"] += 1
        if best.joke_id and best.joke_id in self.jokes:
            self.jokes[best.joke_id].last_proposed_at = ctx.now
        return best

    # ------------------------------------------------------------- feedback
    def record_use(self, proposal: HumorProposal, now: float) -> None:
        self.usage_log.append({
            "at": now, "joke_id": proposal.joke_id, "humor_type": proposal.humor_type,
            "source_memory": proposal.source_memory, "text": proposal.text,
            "score": proposal.score, "grounded": proposal.grounded,
        })
        j = self.jokes.get(proposal.joke_id) if proposal.joke_id else None
        if j is not None:
            was_dormant = j.status in ("dormant", "paused") or (
                j.status == "overused" and j.last_used_at >= 0 and now - j.last_used_at >= self.dormancy_s * 1.5)
            j.use_count += 1
            j.last_used_at = now
            j.last_proposed_at = now
            j.recent_use_times.append(now)
            j.cooldown_until = now + self.cooldown_s
            if was_dormant and j.status == "dormant":
                j.status = "revived"
                j.revival_count += 1
                self.stats["revivals"] += 1
            if len(j.recent_use_times) >= self.overuse_uses and j.status in ("shared", "established", "revived", "new"):
                j.status = "overused"

    def record_rejection(self, joke_id: str, topic_key: str, now: float) -> None:
        if joke_id:
            self.rejected_joke_ids.add(joke_id)
        if topic_key:
            self.rejected_topics.add(topic_key)
        self.stats["rejected_proposals"] += 1

    def feedback(self, joke_id: str, signal: str, now: float,
                 topic_key: str | None = None) -> str:
        if signal == "silence":
            signal = "no_response"
        if signal not in FEEDBACK_SIGNALS:
            raise ValueError(f"unknown feedback signal: {signal}")
        j = self.jokes.get(joke_id) if joke_id else None
        topic = topic_key or (j.topic_key if j is not None else "")
        self.feedback_log.append({"at": now, "joke_id": joke_id, "signal": signal, "topic": topic})
        if signal == "no_response":
            # Silence is ambiguous: never success and never failure.
            self.stats["feedback_unknown"] += 1
            if j is not None:
                j.unknown_count += 1
                j.last_feedback = "unknown"
            return "unknown"
        if j is None:
            if signal == "explicit_reject" and topic:
                self.rejected_topics.add(topic)
                self.stats["feedback_reject"] += 1
                self.stats["rejected_proposals"] += 1
            return "no_joke"
        j.last_feedback = signal
        if signal == "explicit_positive":
            self.stats["feedback_positive"] += 1
            j.success_count += 1
            if j.status == "new":
                j.status = "shared"
            elif j.status == "shared":
                j.status = "established"
            elif j.status in ("dormant", "paused", "revived"):
                j.status = "revived"
            return j.status
        if signal == "explicit_negative":
            self.stats["feedback_negative"] += 1
            j.negative_count += 1
            if j.status in ("new", "shared", "established", "revived"):
                j.status = "paused"
            return j.status
        # explicit_reject: permanent for this joke and topic
        self.stats["feedback_reject"] += 1
        j.rejection_count += 1
        j.status = "retired"
        j.retired_at = now
        self.record_rejection(j.joke_id, topic, now)
        return j.status

    # -------------------------------------------------------------- metrics
    def inside_joke_states(self) -> dict[str, int]:
        out: dict[str, int] = {}
        for j in self.jokes.values():
            out[j.status] = out.get(j.status, 0) + 1
        return out

    def summary(self) -> dict[str, Any]:
        return {
            "jokes": len(self.jokes), "states": self.inside_joke_states(),
            "rejected_jokes": len(self.rejected_joke_ids), "rejected_topics": len(self.rejected_topics),
            "proposals": len(self.usage_log), "usage_log": len(self.usage_log),
            "stats": dict(self.stats),
        }
