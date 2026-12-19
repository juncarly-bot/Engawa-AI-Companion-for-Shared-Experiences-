"""Structured autonomous reflection / hypothesis engine (offline, no network).

Internal state is explicit evidence, hypotheses, counter-evidence, confidence and
revision history. It never uses future events (`time > now` or
`available_at > now`), never asserts causation from coincidence, never inflates
confidence on repeated reflection without new evidence, and can delegate complex
hypotheses only through an injected mock/offline client.
"""
from __future__ import annotations

from dataclasses import dataclass, field
import hashlib
import json
import math
from typing import Any, Callable, Iterable

from .schema import clamp


@dataclass(slots=True)
class Evidence:
    evidence_id: str
    event_id: str
    subject: str
    attribute: str
    value: str
    source: str
    confidence: float
    polarity: int = 1                 # +1 supports, -1 refutes
    time: float = 0.0
    available_at: float = 0.0
    text: str = ""
    explicit_causal: bool = False     # only explicit causal evidence can assert causation
    cause: str = ""
    effect: str = ""
    work: str = ""
    person: str = ""
    memory_id: str = ""


@dataclass(slots=True)
class Hypothesis:
    hypothesis_id: str
    question: str
    claim: str
    subject: str
    attribute: str
    expected_value: str = ""
    status: str = "open"              # open / supported / refuted / corrected
    confidence: float = 0.35
    prior: float = 0.35
    evidence_ids: list[str] = field(default_factory=list)
    counter_ids: list[str] = field(default_factory=list)
    created_at: float = 0.0
    updated_at: float = 0.0
    revisions: list[dict[str, Any]] = field(default_factory=list)
    prediction: bool = False
    resolved_at: float = -1.0
    work: str = ""
    person: str = ""

    def grounded(self) -> bool:
        return bool(self.evidence_ids or self.counter_ids)

    def to_dict(self) -> dict[str, Any]:
        return {k: getattr(self, k) for k in self.__dataclass_fields__}


@dataclass(slots=True)
class ReflectionPass:
    now: float
    hypotheses: list[Hypothesis]
    grounded_claims: int
    total_claims: int
    specificity: float


class ReflectionEngine:
    def __init__(self) -> None:
        self.evidence: dict[str, Evidence] = {}
        self.by_key: dict[tuple[str, str], list[str]] = {}
        self.hypotheses: dict[str, Hypothesis] = {}
        self.by_memory: dict[str, list[str]] = {}
        self._seq = 0
        self.stats: dict[str, int] = {
            "evidence_added": 0, "evidence_rejected_future": 0, "hypotheses_opened": 0,
            "reevaluations": 0, "revisions": 0, "self_corrections": 0,
            "prediction_hits": 0, "prediction_misses": 0, "delegations_mock": 0,
            "causal_asserted": 0, "association_only": 0, "deleted_evidence": 0,
            "evaluated_claims": 0, "grounded_claims": 0,
        }

    def _next_id(self, prefix: str) -> str:
        self._seq += 1
        return f"{prefix}:{self._seq}"

    def add_evidence(self, ev: Evidence, now: float) -> bool:
        """Store evidence only if it is not from the future and not deleted."""
        if ev is None:
            return False
        if ev.time > now + 1e-9 or ev.available_at > now + 1e-9:
            self.stats["evidence_rejected_future"] += 1
            return False
        if not ev.evidence_id:
            ev.evidence_id = self._next_id("ev")
        if ev.available_at == 0.0:
            ev.available_at = ev.time
        if ev.evidence_id in self.evidence:
            return False
        ev.confidence = clamp(ev.confidence)
        ev.polarity = 1 if ev.polarity >= 0 else -1
        self.evidence[ev.evidence_id] = ev
        self.by_key.setdefault((ev.subject, ev.attribute), []).append(ev.evidence_id)
        self.stats["evidence_added"] += 1
        if ev.memory_id:
            self.by_memory.setdefault(ev.memory_id, []).append(ev.evidence_id)
        self.reevaluate(now, subject=ev.subject, attribute=ev.attribute)
        return True

    def open_hypothesis(self, question: str, claim: str, subject: str, attribute: str,
                        now: float, expected_value: str = "", prediction: bool = False,
                        work: str = "", person: str = "") -> Hypothesis:
        hid = self._next_id("hyp")
        prior = 0.35
        h = Hypothesis(hid, question, claim, subject, attribute, expected_value,
                       status="open", confidence=prior, prior=prior,
                       created_at=now, updated_at=now, prediction=prediction,
                       work=work, person=person)
        self.hypotheses[hid] = h
        self.stats["hypotheses_opened"] += 1
        self.reevaluate(now, only=hid)
        return h

    def _matching(self, h: Hypothesis, now: float) -> tuple[list[Evidence], list[Evidence]]:
        sup: list[Evidence] = []
        ref: list[Evidence] = []
        for eid in self.by_key.get((h.subject, h.attribute), ()):
            ev = self.evidence.get(eid)
            if ev is None or ev.time > now + 1e-9 or ev.available_at > now + 1e-9:
                continue
            if h.expected_value and ev.value and ev.value != h.expected_value and ev.polarity > 0:
                # evidence with another value counts against the expected value
                ref.append(ev)
                continue
            (sup if ev.polarity > 0 else ref).append(ev)
        return sup, ref

    def reevaluate(self, now: float, only: str | None = None,
                   subject: str | None = None, attribute: str | None = None) -> None:
        if only and only in self.hypotheses:
            targets = [self.hypotheses[only]]
        elif subject is not None and attribute is not None:
            targets = [h for h in self.hypotheses.values()
                       if h.subject == subject and h.attribute == attribute]
        else:
            targets = list(self.hypotheses.values())
        for h in targets:
            if h.status not in ("open", "supported", "refuted", "corrected"):
                continue
            sup, ref = self._matching(h, now)
            old_status, old_conf = h.status, h.confidence
            sup_ids = [e.evidence_id for e in sup]
            ref_ids = [e.evidence_id for e in ref]
            if not sup and not ref:
                # Idempotent when nothing changed; if evidence was removed (e.g.
                # deletion), fall back to prior/open with no residual confidence.
                if h.evidence_ids or h.counter_ids or old_status != "open" or abs(old_conf - h.prior) > 1e-12:
                    h.revisions.append({"at": now, "from_status": old_status, "to_status": "open",
                                        "from_conf": round(old_conf, 4), "to_conf": round(h.prior, 4),
                                        "evidence_ids": [], "counter_ids": []})
                    self.stats["revisions"] += 1
                    h.status = "open"
                    h.confidence = round(h.prior, 4)
                    h.updated_at = now
                h.evidence_ids, h.counter_ids = [], []
                continue
            # Evidence-weighted log-odds update; depends only on current evidence
            # set, so repeated reevaluation is idempotent (no self-inflation).
            logit = math.log(h.prior / max(1e-6, 1.0 - h.prior))
            for e in sup:
                w = (0.85 + 0.55 * e.confidence) * (1.25 if e.explicit_causal else 1.0)
                logit += w
            for e in ref:
                w = (0.95 + 0.60 * e.confidence) * (1.15 if e.explicit_causal else 1.0)
                logit -= w
            conf = round(clamp(1.0 / (1.0 + math.exp(-max(-12.0, min(12.0, logit)))), 0.01, 0.99), 4)
            if not sup and ref:
                status = "refuted"
            elif sup and not ref:
                status = "supported"
            elif sup and ref:
                # Conflicting evidence: a previously supported claim that now
                # falls below 0.5 is explicitly marked corrected (self-error),
                # otherwise very strong support stands, else stay open.
                if old_status == "supported" and conf < 0.5:
                    status = "corrected"
                elif conf >= 0.78:
                    status = "supported"
                elif conf < 0.2:
                    status = "refuted"
                else:
                    status = "open"
            else:
                status = "open"
            # Prediction hit/miss verdict using explicit expected value.
            if h.prediction and h.expected_value and ref and not sup:
                status = "corrected" if old_status in ("supported", "open", "corrected") else status
                if h.resolved_at < 0:
                    self.stats["prediction_misses"] += 1
                    h.resolved_at = now
            elif h.prediction and h.expected_value and sup and not ref and h.resolved_at < 0:
                self.stats["prediction_hits"] += 1
                h.resolved_at = now
            if old_status == "supported" and status in ("refuted", "corrected"):
                self.stats["self_corrections"] += 1
            if status != old_status or abs(conf - old_conf) >= 1e-9:
                h.revisions.append({
                    "at": now, "from_status": old_status, "to_status": status,
                    "from_conf": round(old_conf, 4), "to_conf": round(conf, 4),
                    "evidence_ids": list(sup_ids), "counter_ids": list(ref_ids),
                })
                self.stats["revisions"] += 1
            h.status = status
            h.confidence = round(conf, 4)
            h.evidence_ids = sup_ids
            h.counter_ids = ref_ids
            h.updated_at = now
            self.stats["reevaluations"] += 1

    def reflect(self, now: float) -> ReflectionPass:
        """One reflection pass. No new evidence => no confidence change."""
        self.reevaluate(now)
        hs = self.open_questions(now)
        grounded = sum(1 for h in hs if h.grounded())
        total = len(hs)
        self.stats["evaluated_claims"] += total
        self.stats["grounded_claims"] += grounded
        specificity = (grounded / total) if total else 1.0
        return ReflectionPass(now, hs, grounded, total, round(specificity, 4))

    def open_questions(self, now: float, include_resolved: bool = False) -> list[Hypothesis]:
        out = []
        for h in self.hypotheses.values():
            # never leak hypotheses built only from future events
            if h.created_at > now + 1e-9:
                continue
            if include_resolved or h.status in ("open", "supported", "corrected"):
                ids = h.evidence_ids + h.counter_ids
                if not ids or any(
                        (ev := self.evidence.get(eid)) is not None
                        and ev.available_at <= now + 1e-9 and ev.time <= now + 1e-9
                        for eid in ids):
                    out.append(h)
        return out

    def causal_candidates(self, now: float) -> list[dict[str, Any]]:
        """Only explicit causal evidence may assert causation; co-occurrence is association."""
        out: list[dict[str, Any]] = []
        for e in self.evidence.values():
            if e.time > now + 1e-9 or e.available_at > now + 1e-9:
                continue
            if e.explicit_causal and e.cause and e.effect:
                self.stats["causal_asserted"] += 1
                out.append({"cause": e.cause, "effect": e.effect, "asserted_causal": True,
                            "confidence": round(0.55 + 0.4 * e.confidence, 4),
                            "evidence_ids": [e.evidence_id]})
            else:
                self.stats["association_only"] += 1
        # Co-occurrence pairs are surfaced only as unasserted associations.
        seen_subjects: dict[str, list[Evidence]] = {}
        for e in self.evidence.values():
            if e.time <= now and e.available_at <= now:
                seen_subjects.setdefault(e.subject, []).append(e)
        for subj, items in seen_subjects.items():
            if len(items) >= 2 and not any(e.explicit_causal for e in items):
                out.append({"cause": items[0].attribute, "effect": items[1].attribute,
                            "asserted_causal": False, "confidence": 0.15,
                            "evidence_ids": [items[0].evidence_id, items[1].evidence_id],
                            "label": "association_candidate"})
        return out

    def prompt_context(self, now: float, max_items: int = 8) -> str:
        lines = []
        for h in self.open_questions(now)[:max_items]:
            ev = ",".join(h.evidence_ids[:4]) or "-"
            ce = ",".join(h.counter_ids[:4]) or "-"
            lines.append(f"[{h.hypothesis_id}] {h.question} | status={h.status} conf={h.confidence:.2f} "
                         f"claim={h.claim} evidence={ev} counter={ce}")
        return "\n".join(lines)

    def delegate_complex(self, hypothesis_ids: list[str], now: float,
                         client: Callable[[dict[str, Any]], dict[str, Any]] | None = None
                         ) -> dict[str, Any]:
        """Delegate complex reasoning to an injected mock client; never network."""
        payload_h = []
        for hid in hypothesis_ids:
            h = self.hypotheses.get(hid)
            if h is None:
                continue
            sup, ref = self._matching(h, now)
            payload_h.append({
                "id": h.hypothesis_id, "question": h.question, "claim": h.claim,
                "evidence": [{"id": e.evidence_id, "value": e.value, "source": e.source,
                              "polarity": e.polarity, "confidence": e.confidence}
                             for e in sup + ref if e.time <= now and e.available_at <= now],
            })
        request = {"now": now, "hypotheses": payload_h, "offline": True}
        if client is not None:
            res = client(request)
        else:
            res = {
                "mock": True, "summary": " / ".join(
                    f"{x['id']}: {len(x['evidence'])}件の根拠から要約" for x in payload_h),
                "grounded_evidence_ids": [e["id"] for x in payload_h for e in x["evidence"]],
            }
        self.stats["delegations_mock"] += 1
        return res

    # ---------------------------------------------------------- deletion hook
    def forget_evidence(self, evidence_id: str = "", memory_id: str = "", now: float = 0.0) -> int:
        ids = set()
        if evidence_id and evidence_id in self.evidence:
            ids.add(evidence_id)
        if memory_id:
            ids.update(self.by_memory.pop(memory_id, []))
        removed = 0
        for eid in ids:
            ev = self.evidence.pop(eid, None)
            if ev is None:
                continue
            removed += 1
            self.stats["deleted_evidence"] += 1
            key = (ev.subject, ev.attribute)
            if key in self.by_key:
                self.by_key[key] = [x for x in self.by_key[key] if x != eid]
                if not self.by_key[key]:
                    self.by_key.pop(key, None)
        if removed:
            for h in self.hypotheses.values():
                h.evidence_ids = [x for x in h.evidence_ids if x not in ids]
                h.counter_ids = [x for x in h.counter_ids if x not in ids]
            # Recompute affected hypotheses without deleted evidence.
            self.reevaluate(now)
        return removed

    def summary(self) -> dict[str, Any]:
        states: dict[str, int] = {}
        for h in self.hypotheses.values():
            states[h.status] = states.get(h.status, 0) + 1
        return {"evidence": len(self.evidence), "hypotheses": len(self.hypotheses),
                "states": states, "stats": dict(self.stats)}
