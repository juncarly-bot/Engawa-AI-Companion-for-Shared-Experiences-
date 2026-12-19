"""Open-question registry (foreshadow hints / unresolved issues) and payoff retrieval.

All operations are availability-filtered (``available_ms <= now``); retrieval never
touches events that have not been observed yet, which is the basis of the spoiler guard.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from .schema import ObservationEvent
from .text import canonical_value, normalize, similarity, tokens, strip_quotes

INF = 10 ** 18


@dataclass
class OpenQuestion:
    question_id: str
    kind: str                        # "hint" | "issue"
    text: str
    opened_ms: int
    available_ms: int
    opened_event_id: str
    status: str = "open"             # "open" | "resolved"
    resolution_text: str | None = None
    resolution_event_id: str | None = None
    resolved_ms: int | None = None
    related_event_ids: list[str] = field(default_factory=list)
    entity_ids: list[str] = field(default_factory=list)
    confidence: float = 0.8

    def to_dict(self) -> dict[str, Any]:
        return {
            "question_id": self.question_id, "kind": self.kind, "text": self.text,
            "opened_ms": self.opened_ms, "available_ms": self.available_ms, "opened_event_id": self.opened_event_id,
            "status": self.status, "resolution_text": self.resolution_text,
            "resolution_event_id": self.resolution_event_id, "resolved_ms": self.resolved_ms,
            "related_event_ids": list(self.related_event_ids), "entity_ids": list(self.entity_ids),
            "confidence": round(self.confidence, 4),
        }


def _clean_hint(text: str) -> str:
    t = canonical_value(text)
    for prefix in ("【伏線】", "【未解決】", "【疑問】", "【予想】"):
        if t.startswith(prefix):
            t = t[len(prefix):]
    return strip_quotes(t).strip()


class ForesightStore:
    def __init__(self) -> None:
        self.questions: dict[str, OpenQuestion] = {}
        self.order: list[str] = []
        self.events: dict[str, ObservationEvent] = {}
        self.resolutions: list[dict[str, Any]] = []
        self._seq = 0

    def _add(self, q: OpenQuestion) -> OpenQuestion:
        self.questions[q.question_id] = q
        self.order.append(q.question_id)
        return q

    # -- ingestion -----------------------------------------------------------
    def observe(self, ev: ObservationEvent) -> list[dict[str, Any]]:
        emitted: list[dict[str, Any]] = []
        a = ev.attrs or {}
        self.events[ev.event_id] = ev
        et = ev.event_type
        if ev.state in ("retracted", "misrecognition"):
            return emitted
        if et == "foreshadow_hint":
            hint = _clean_hint(str(a.get("hint") or ev.text or ev.event_id))
            q = OpenQuestion(question_id="q:" + ev.event_id, kind="hint", text=hint, opened_ms=ev.media_ms,
                             available_ms=ev.available_time, opened_event_id=ev.event_id,
                             related_event_ids=[ev.event_id], entity_ids=list(ev.entity_ids), confidence=ev.confidence)
            self._add(q)
            emitted.append({"type": "question_opened", "record": q.to_dict()})
        elif et == "issue":
            issue = _clean_hint(str(a.get("issue") or ev.text or ev.event_id))
            q = OpenQuestion(question_id="q:" + ev.event_id, kind="issue", text=issue, opened_ms=ev.media_ms,
                             available_ms=ev.available_time, opened_event_id=ev.event_id,
                             related_event_ids=[ev.event_id], entity_ids=list(ev.entity_ids), confidence=ev.confidence)
            self._add(q)
            emitted.append({"type": "question_opened", "record": q.to_dict()})
        elif et == "payoff":
            if a.get("kind") == "prediction_outcome" or ("occurs" in a and not a.get("hint")):
                # prediction outcome, not a foreshadow payoff
                return emitted
            hint = _clean_hint(str(a.get("hint") or ""))
            outcome = _clean_hint(str(a.get("outcome") or ev.text or ""))
            target = self._match_open(kind="hint", label=hint, event=ev)
            if target is not None:
                self._resolve(target, outcome, ev, emitted)
        elif et == "resolution":
            issue = _clean_hint(str(a.get("resolves") or a.get("issue") or ""))
            resolution = _clean_hint(str(a.get("resolution") or ev.text or ""))
            target = self._match_open(kind="issue", label=issue, event=ev)
            if target is not None:
                self._resolve(target, resolution, ev, emitted)
        return emitted

    def _match_open(self, *, kind: str, label: str, event: ObservationEvent) -> OpenQuestion | None:
        if event.supersedes_event_id and event.supersedes_event_id in self.questions:
            return self.questions[event.supersedes_event_id]
        # explicit reference in attrs.links or resolves_question_id
        ref = (event.attrs or {}).get("resolves_question_id")
        if ref and ref in self.questions:
            return self.questions[ref]
        opened = [self.questions[qid] for qid in self.order if self.questions[qid].kind == kind and self.questions[qid].status == "open"]
        if not opened:
            return None
        if label:
            for q in opened:
                if normalize(q.text) == normalize(label) or q.text in label or label in q.text:
                    return q
            best = max(opened, key=lambda q: similarity(q.text, label))
            if similarity(best.text, label) >= 0.62:
                return best
        # fall back to shared entity / overlap in text
        best_q, best_s = None, 0.0
        for q in opened:
            s = similarity(q.text, event.text)
            if s > best_s:
                best_q, best_s = q, s
        if best_s >= 0.66:
            return best_q
        return None

    def _resolve(self, q: OpenQuestion, resolution_text: str, ev: ObservationEvent, emitted: list[dict[str, Any]]) -> None:
        q.status = "resolved"
        q.resolution_text = resolution_text
        q.resolution_event_id = ev.event_id
        q.resolved_ms = ev.available_time
        if ev.event_id not in q.related_event_ids:
            q.related_event_ids.append(ev.event_id)
        rec = {"question_id": q.question_id, "kind": q.kind, "question": q.text, "resolution": resolution_text,
               "resolution_event_id": ev.event_id, "resolved_ms": ev.available_time, "opened_event_id": q.opened_event_id}
        self.resolutions.append(rec)
        emitted.append({"type": "question_resolved", "record": rec})

    # -- queries -------------------------------------------------------------
    def open_questions(self, now: int, kind: str | None = None) -> list[OpenQuestion]:
        """Questions open *as of* ``now``.  A question resolved later is still open at earlier times."""
        out = []
        for qid in self.order:
            q = self.questions[qid]
            if q.available_ms > now:
                continue
            resolved_by_now = q.resolved_ms is not None and q.resolved_ms <= now
            if resolved_by_now:
                continue
            if q.status == "abandoned":
                continue
            if kind and q.kind != kind:
                continue
            out.append(q)
        return sorted(out, key=lambda q: (q.opened_ms, q.question_id))

    def resolved(self, qid_or_event: str, now: int) -> dict[str, Any] | None:
        q = self.questions.get(qid_or_event)
        if q is None:
            # lookup by opened event id or by hint text
            for cand in self.questions.values():
                if cand.opened_event_id == qid_or_event:
                    q = cand
                    break
        if q is None:
            for cand in self.questions.values():
                if normalize(cand.text) == normalize(qid_or_event):
                    q = cand
                    break
        if q is None or q.status != "resolved":
            return None
        if q.resolved_ms is not None and q.resolved_ms > now:
            return None
        return q.to_dict()

    def find_question(self, label: str, now: int, kind: str | None = None) -> OpenQuestion | None:
        best, bs = None, 0.0
        for q in self.questions.values():
            if q.available_ms > now:
                continue
            if kind and q.kind != kind:
                continue
            lab = _clean_hint(label)
            if normalize(q.text) == normalize(lab):
                return q
            s = similarity(q.text, lab)
            if s > bs:
                best, bs = q, s
        return best if bs >= 0.6 else None

    # -- foreshadow retrieval ------------------------------------------------
    def retrieve_payoff(self, query_text: str, now: int, top_k: int = 10, *, entities: list[str] | None = None,
                        hint: str | None = None, structured: bool = True) -> list[dict[str, Any]]:
        """Rank *previously observed* events as candidate setups/hints for a payoff description."""
        q_text = canonical_value(query_text)
        q_hint = _clean_hint(hint or "")
        q_tokens = set(tokens(q_text + " " + q_hint))
        q_entities = {canonical_value(e) for e in (entities or []) if e}
        open_hint_ids = {q.opened_event_id for q in self.open_questions(now, kind="hint")}
        open_questions = [q for q in self.questions.values() if q.available_ms <= now and q.kind == "hint"]
        cands: list[dict[str, Any]] = []
        for eid, ev in self.events.items():
            if ev.available_time > now:
                continue
            if ev.state == "retracted":
                continue
            if query_text and ev.text and normalize(ev.text) == normalize(query_text) and q_hint and normalize(ev.text) == normalize(q_hint):
                continue
            lexical = similarity(q_text + " " + q_hint, ev.text)
            if hint:
                lexical = max(lexical, similarity(q_hint, ev.text))
            # token overlap (BM25-like saturation) to break ties among distractor hints
            ev_tokens = set(tokens(ev.text))
            tok_ov = len(q_tokens & ev_tokens) / max(1, len(q_tokens)) if q_tokens else 0.0
            ev_entities = {canonical_value(e) for e in ev.entity_ids}
            a = ev.attrs or {}
            for key in ("hint", "issue", "outcome", "place", "object", "person"):
                if a.get(key):
                    ev_entities.add(canonical_value(a[key]))
            ent_ov = len(q_entities & ev_entities) / max(1, len(q_entities)) if q_entities else 0.0
            type_bonus = 0.0
            if ev.event_type == "foreshadow_hint":
                type_bonus = 1.0
            elif ev.event_type == "issue":
                type_bonus = 0.7
            elif ev.event_type in ("observation", "statement", "claim"):
                type_bonus = 0.25
            open_bonus = 0.0
            if structured:
                # Open hint registry: if an open hint question shares tokens/entities with the query, boost its event.
                for q in open_questions:
                    if q.opened_event_id == eid and q.status == "open":
                        s = similarity(q.text, q_text + " " + q_hint)
                        qt = set(tokens(q.text))
                        s = max(s, len(qt & q_tokens) / max(1, len(qt)) if qt and q_tokens else 0.0)
                        open_bonus = max(open_bonus, s)
            if structured:
                # Entity- and question-registry-aware ranking: entity continuity is the main signal
                # for linking a payoff to a setup when the wording is paraphrased.
                score = 0.25 * lexical + 0.10 * tok_ov + 0.45 * ent_ov + 0.15 * type_bonus + 0.05 * open_bonus
                reason = {"lexical": round(lexical, 4), "token_overlap": round(tok_ov, 4), "entity_overlap": round(ent_ov, 4),
                          "type_bonus": type_bonus, "open_question_bonus": round(open_bonus, 4)}
            else:
                score = 0.70 * lexical + 0.30 * tok_ov
                reason = {"lexical": round(lexical, 4), "token_overlap": round(tok_ov, 4)}
            if score <= 0:
                continue
            cands.append({"event_id": eid, "text": ev.text, "event_type": ev.event_type, "media_ms": ev.media_ms,
                          "available_ms": ev.available_time, "score": round(score, 6), "reason": reason,
                          "is_open_hint": eid in open_hint_ids})
        cands.sort(key=lambda c: (-c["score"], c["available_ms"], c["event_id"]))
        return cands[:top_k]

    def to_dict(self, now: int) -> dict[str, Any]:
        return {
            "now_ms": now,
            "questions": [self.questions[qid].to_dict() for qid in self.order if self.questions[qid].available_ms <= now],
            "open": [q.to_dict() for q in self.open_questions(now)],
            "resolutions": [r for r in self.resolutions if r["resolved_ms"] <= now],
        }
