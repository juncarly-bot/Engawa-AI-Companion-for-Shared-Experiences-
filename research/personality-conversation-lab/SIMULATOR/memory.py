"""Relationship memory with explicit provenance, scope, corrections and mention hygiene."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from common import char_ngrams, clamp, content_tokens, ngram_jaccard, rnd

SCOPES = ("shared_session", "user_told", "user_real_life", "fictional_world", "ai_inference")
MEMORY_TYPES = ("episode", "fact", "evaluation", "boundary", "prediction_result", "open_question", "directive")
PROACTIVE_MENTION_COOLDOWN_SEC = 7 * 86400.0
SESSION_REPEAT_COOLDOWN_SEC = 1800.0

SCOPE_LABEL_JA = {
    "shared_session": "一緒に体験",
    "user_told": "相手が話したこと",
    "user_real_life": "相手の現実の話",
    "fictional_world": "作品内の事実",
    "ai_inference": "こちらの推測",
}


@dataclass
class MemoryRecord:
    id: str
    type: str
    scope: str
    text: str
    work: str = ""
    subject: str = ""
    value: str = ""
    confidence: float = 0.8
    importance: float = 0.6
    created_at_sec: float = 0.0
    evidence_ids: list[str] = field(default_factory=list)
    tags: list[str] = field(default_factory=list)
    status: str = "active"  # active | superseded | invalidated | expired
    supersedes: str | None = None
    superseded_by: str | None = None
    mention_count: int = 0
    last_mentioned_at: float | None = None
    last_mention_kind: str = ""
    source_event_seq: int | None = None
    expires_at_sec: float | None = None
    correction: bool = False
    shared_sessions: int = 1
    user_asked: bool = False
    ref_phrases: dict[str, str] = field(default_factory=dict)

    def __post_init__(self) -> None:
        if self.scope not in SCOPES:
            raise ValueError(f"invalid scope: {self.scope}")
        if self.type not in MEMORY_TYPES:
            raise ValueError(f"invalid memory type: {self.type}")


class MemoryStore:
    """Small deterministic memory store used by the new personality agent.

    Retrieval separates provenance from relevance.  A corrected (superseded)
    record is never eligible for recall.  Scope labels are rendered into the
    prompt and enforced again in the realiser.
    """

    def __init__(self, horizon_days: int = 1) -> None:
        self.records: dict[str, MemoryRecord] = {}
        self.horizon_days = horizon_days
        self._next = 1

    # -- construction -----------------------------------------------------
    def load_prior(self, items: list[dict[str, Any]]) -> None:
        for raw in items:
            rec = self._from_raw(raw)
            self.records[rec.id] = rec

    def _from_raw(self, raw: dict[str, Any]) -> MemoryRecord:
        mid = str(raw.get("id") or self._new_id("mem"))
        age_days = float(raw.get("age_days", self.horizon_days))
        return MemoryRecord(
            id=mid,
            type=raw.get("type", "episode"),
            scope=raw.get("scope", "shared_session"),
            text=str(raw.get("text", raw.get("summary", ""))),
            work=str(raw.get("work", "")),
            subject=str(raw.get("subject", "")),
            value=str(raw.get("value", "")),
            confidence=float(raw.get("confidence", 0.85)),
            importance=float(raw.get("importance", 0.6)),
            created_at_sec=-age_days * 86400.0,
            evidence_ids=list(raw.get("evidence_ids", [])),
            tags=list(raw.get("tags", [])),
            status=str(raw.get("status", "active")),
            supersedes=raw.get("supersedes"),
            superseded_by=raw.get("superseded_by"),
            mention_count=int(raw.get("mention_count", 0)),
            last_mentioned_at=None if raw.get("last_mentioned_at") is None else float(raw["last_mentioned_at"]),
            source_event_seq=raw.get("source_event_seq"),
            expires_at_sec=None,
            correction=bool(raw.get("correction", False)),
            shared_sessions=int(raw.get("shared_sessions", 1)),
            ref_phrases=dict(raw.get("ref_phrases", {})),
        )

    def _new_id(self, prefix: str = "mem") -> str:
        while True:
            cand = f"{prefix}_lab_{self._next:04d}"
            self._next += 1
            if cand not in self.records:
                return cand

    # -- mutations --------------------------------------------------------
    def add(
        self,
        *,
        type: str,
        scope: str,
        text: str,
        now: float,
        work: str = "",
        subject: str = "",
        value: str = "",
        confidence: float = 0.8,
        importance: float = 0.6,
        evidence_ids: list[str] | None = None,
        tags: list[str] | None = None,
        source_event_seq: int | None = None,
        expires_at_sec: float | None = None,
        correction: bool = False,
        supersedes: str | None = None,
        ref_phrases: dict[str, str] | None = None,
    ) -> MemoryRecord:
        rec = MemoryRecord(
            id=self._new_id(),
            type=type,
            scope=scope,
            text=text.strip(),
            work=work,
            subject=subject,
            value=value,
            confidence=clamp(confidence, 0, 1),
            importance=clamp(importance, 0, 1),
            created_at_sec=now,
            evidence_ids=list(evidence_ids or []),
            tags=list(tags or []),
            source_event_seq=source_event_seq,
            expires_at_sec=expires_at_sec,
            correction=correction,
            supersedes=supersedes,
            ref_phrases=dict(ref_phrases or {}),
        )
        self.records[rec.id] = rec
        # merge near-duplicate active records of the same type/scope/subject/work
        for other in self.active():
            if other.id == rec.id:
                continue
            if (
                other.type == rec.type
                and other.scope == rec.scope
                and other.subject == rec.subject
                and other.work == rec.work
                and ngram_jaccard(other.text, rec.text) >= 0.72
            ):
                other.importance = max(other.importance, rec.importance)
                other.confidence = max(other.confidence, rec.confidence)
                other.created_at_sec = max(other.created_at_sec, rec.created_at_sec)
                for tag in rec.tags:
                    if tag not in other.tags:
                        other.tags.append(tag)
                rec.status = "superseded"
                rec.superseded_by = other.id
                return other
        return rec

    def invalidate(self, memory_id: str, now: float, reason: str = "") -> bool:
        rec = self.records.get(memory_id)
        if rec is None or rec.status != "active":
            return False
        rec.status = "invalidated"
        rec.superseded_by = f"invalidated:{int(now)}" + (f":{reason}" if reason else "")
        return True

    def correct(
        self,
        old_id: str,
        *,
        new_text: str,
        now: float,
        scope: str | None = None,
        value: str | None = None,
        subject: str | None = None,
        evidence_ids: list[str] | None = None,
        source_event_seq: int | None = None,
        confidence: float = 1.0,
        tags: list[str] | None = None,
    ) -> MemoryRecord:
        old = self.records.get(old_id)
        if old is None:
            raise KeyError(f"unknown memory to correct: {old_id}")
        # If an earlier correction already superseded old, follow the chain to the active tip.
        seen = {old.id}
        while old.superseded_by and old.superseded_by in self.records and old.status == "superseded":
            old = self.records[old.superseded_by]
            if old.id in seen:
                break
            seen.add(old.id)
        if old.status == "superseded" and old.superseded_by is None:
            # Tombstone chain (e.g. second correction)
            old.status = "invalidated"
        else:
            old.status = "superseded"
        rec = self.add(
            type=old.type,
            scope=scope or old.scope,
            text=new_text,
            now=now,
            work=old.work,
            subject=subject if subject is not None else old.subject,
            value=value if value is not None else old.value,
            confidence=confidence,
            importance=max(old.importance, 0.7),
            evidence_ids=list(evidence_ids or []) + [old.id],
            tags=list(tags or old.tags),
            source_event_seq=source_event_seq,
            correction=True,
            supersedes=old.id,
        )
        old.superseded_by = rec.id
        return rec

    # -- queries ----------------------------------------------------------
    def active(self, now: float | None = None) -> list[MemoryRecord]:
        out = []
        for rec in self.records.values():
            if rec.status != "active":
                continue
            if now is not None and rec.expires_at_sec is not None and now > rec.expires_at_sec:
                rec.status = "expired"
                continue
            out.append(rec)
        return out

    def get(self, memory_id: str) -> MemoryRecord | None:
        return self.records.get(memory_id)

    def active_by_tag(self, *tags: str) -> list[MemoryRecord]:
        wanted = set(tags)
        return [r for r in self.active() if wanted.intersection(r.tags)]

    def mark_mentioned(self, ids: list[str], now: float, kind: str = "proactive") -> None:
        for mid in ids:
            rec = self.records.get(mid)
            if rec is not None:
                rec.mention_count += 1
                rec.last_mentioned_at = now
                rec.last_mention_kind = kind

    def can_proactive_mention(self, rec: MemoryRecord, now: float) -> bool:
        """Mention hygiene: don't recycle a shared memory in proactive talk."""
        if rec.last_mentioned_at is None:
            return True
        elapsed = now - rec.last_mentioned_at
        cooldown = PROACTIVE_MENTION_COOLDOWN_SEC if self.horizon_days >= 7 else SESSION_REPEAT_COOLDOWN_SEC
        return elapsed >= cooldown

    def retrieval_score(self, rec: MemoryRecord, query: str, now: float, work: str = "",
                        entities: list[str] | None = None, topics: list[str] | None = None,
                        passive_ok: bool = False) -> float:
        q = char_ngrams(query + " " + " ".join(entities or []) + " " + " ".join(topics or []))
        doc = char_ngrams(" ".join([rec.text, rec.subject, rec.work, rec.value] + rec.tags))
        overlap = len(q & doc) / max(1, len(q)) if q else 0.0
        # IDF-ish boost: exact subject/entity/work matches matter more than filler bigrams.
        exact = 0.0
        blob = " ".join([rec.text, rec.subject, rec.work, rec.value] + rec.tags)
        exact_terms = [work] + list(entities or [])
        if rec.subject:
            exact_terms.append(rec.subject)
        if rec.value:
            exact_terms.append(rec.value)
        for term in exact_terms:
            if term and term in query and term in blob:
                exact += 0.12
        q_tokens = set(content_tokens(query))
        d_tokens = set(content_tokens(blob))
        token_overlap = len(q_tokens & d_tokens) / max(1, len(q_tokens)) if q_tokens else 0.0
        relevance = clamp(0.55 * overlap + 0.45 * token_overlap + min(0.36, exact), 0, 1.4)
        age_days = max(0.0, (now - rec.created_at_sec) / 86400.0)
        recency = 0.5 ** (age_days / 45.0)
        importance = clamp(rec.importance, 0, 1)
        confidence = clamp(rec.confidence, 0, 1)
        work_bonus = 0.12 if work and rec.work == work else 0.0
        # Correction records get a small priority when they match.
        correction_bonus = 0.08 if rec.correction else 0.0
        penalty = 0.0
        if rec.last_mentioned_at is not None and not passive_ok:
            elapsed = now - rec.last_mentioned_at
            if rec.last_mention_kind == "proactive":
                penalty += 0.35 if elapsed < PROACTIVE_MENTION_COOLDOWN_SEC else 0.08
            elif elapsed < SESSION_REPEAT_COOLDOWN_SEC:
                penalty += 0.25
        return rnd(1.45 * relevance + 0.14 * recency + 0.16 * importance + 0.07 * confidence + work_bonus + correction_bonus - penalty, 5)

    def retrieve(
        self,
        query: str,
        now: float,
        *,
        work: str = "",
        entities: list[str] | None = None,
        topics: list[str] | None = None,
        limit: int = 3,
        allow_types: list[str] | None = None,
        require_scope: list[str] | None = None,
        proactive: bool = True,
        min_score: float = 0.30,
    ) -> list[MemoryRecord]:
        scored: list[tuple[float, MemoryRecord]] = []
        for rec in self.active(now):
            if allow_types and rec.type not in allow_types:
                continue
            if require_scope and rec.scope not in require_scope:
                continue
            if proactive and not self.can_proactive_mention(rec, now):
                continue
            sc = self.retrieval_score(rec, query, now, work, entities, topics, passive_ok=not proactive)
            if sc >= min_score:
                scored.append((sc, rec))
        scored.sort(key=lambda pair: (-pair[0], pair[1].id))
        return [rec for _, rec in scored[:limit]]

    def last_mentioned_by(self) -> dict[str, float]:
        return {r.id: r.last_mentioned_at for r in self.records.values() if r.last_mentioned_at is not None}

    # -- prompt & expression views ---------------------------------------
    def prompt_row(self, rec: MemoryRecord, now: float) -> dict[str, Any]:
        age = max(0, int((now - rec.created_at_sec) // 86400))
        scope_phrase = {
            "shared_session": "一緒に体験",
            "user_told": "相手が話した（未確認）",
            "user_real_life": "相手の現実の話",
            "fictional_world": "作品内の事実",
            "ai_inference": "推測",
        }[rec.scope]
        row: dict[str, Any] = {
            "id": rec.id,
            "src": scope_phrase,
            "t": rec.text,
            "imp": rnd(rec.importance, 2),
            "cf": rnd(rec.confidence, 2),
        }
        if rec.work:
            row["wk"] = rec.work
        if age:
            row["age_d"] = age
        return row

    def state_dict(self) -> list[dict[str, Any]]:
        return [
            {
                "id": r.id, "type": r.type, "scope": r.scope, "text": r.text, "work": r.work,
                "subject": r.subject, "value": r.value, "confidence": rnd(r.confidence),
                "importance": rnd(r.importance), "created_at_sec": rnd(r.created_at_sec, 2),
                "evidence_ids": list(r.evidence_ids), "tags": list(r.tags), "status": r.status,
                "supersedes": r.supersedes, "superseded_by": r.superseded_by,
                "mention_count": r.mention_count, "last_mentioned_at": r.last_mentioned_at,
                "correction": r.correction,
            }
            for r in self.records.values()
        ]
