"""Provisional evaluation ledger (opinions/stances) with evidence-based revisions.

A stance is a *provisional evaluation* of the character, not a factual claim.
User disagreement never moves it; only new evidence changes it.  Every revision
keeps the previous record and its evidence so the change can be explained.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any

from common import clamp, ngram_jaccard, rnd

CATEGORY_JA = {
    "work": "作品",
    "character": "人物",
    "strategy": "戦略",
    "music": "音楽",
    "narrative": "物語の展開",
    "behavior_admirable": "好ましい行動",
    "behavior_suspicious": "疑わしい行動",
}
CATEGORIES = tuple(CATEGORY_JA.keys())
NON_EVIDENCE_SOURCES = {"user_opinion", "user_pressure", "social_pressure"}
ANCHOR_WEIGHT = 1.35
DEADZONE = 0.12
REVISION_DELTA = 0.18


@dataclass
class EvidenceEntry:
    evidence_id: str
    t_sec: float
    source: str
    polarity: float
    strength: float
    reliability: float
    weight: float
    summary: str

    def as_dict(self) -> dict[str, Any]:
        return {
            "evidence_id": self.evidence_id, "t_sec": self.t_sec, "source": self.source,
            "polarity": self.polarity, "strength": self.strength, "reliability": self.reliability,
            "weight": self.weight, "summary": self.summary,
        }


@dataclass
class EvaluationRecord:
    id: str
    category: str
    subject: str
    work: str
    claim: str
    stance: float
    confidence: float
    basis: str
    status: str = "tentative"  # tentative | held | revised | retracted
    evidence_ids: list[str] = field(default_factory=list)
    ledger: list[EvidenceEntry] = field(default_factory=list)
    created_at_sec: float = 0.0
    updated_at_sec: float = 0.0
    revises_id: str | None = None
    revised_by_id: str | None = None
    revision_reason: str = ""
    history_len: int = 1
    anchor_stance: float = 0.0
    anchor_weight: float = 0.35

    def sign(self, deadzone: float = DEADZONE) -> int:
        return 1 if self.stance > deadzone else -1 if self.stance < -deadzone else 0

    def strength_band(self) -> str:
        a = abs(self.stance)
        if a < DEADZONE:
            return "uncertain"
        if a >= 0.5:
            return "strong"
        return "moderate"

    def label_ja(self) -> str:
        s, band = self.stance, self.strength_band()
        if band == "uncertain":
            return "まだ判断を保留している" if self.history_len == 1 else "見方が定まっていない"
        if s > 0:
            return "とても好意的" if band == "strong" else "好意的"
        return "とても懐疑的" if band == "strong" else "懐疑的"

    def prompt_row(self) -> dict[str, Any]:
        return {
            "id": self.id, "cat": self.category, "subj": self.subject, "wk": self.work,
            "claim": self.claim, "st": rnd(self.stance, 3), "cf": rnd(self.confidence, 2),
            "basis": self.basis, "hist": self.history_len, "revises": self.revises_id,
        }


class StanceLedger:
    def __init__(self) -> None:
        self.records: dict[str, EvaluationRecord] = {}
        self.active_map: dict[tuple[str, str], str] = {}
        self._next = 1
        self.last_revision: tuple[EvaluationRecord, EvaluationRecord] | None = None
        self.rejected_pressure_count = 0

    def _new_id(self) -> str:
        rid = f"evl_{self._next:04d}"
        self._next += 1
        return rid

    def _status_for(self, stance: float, confidence: float, revised: bool = False) -> str:
        if revised:
            return "revised"
        return "held" if abs(stance) >= 0.5 and confidence >= 0.6 else "tentative"

    def record_prior(self, raw: dict[str, Any], now: float = 0.0) -> EvaluationRecord:
        stance = clamp(float(raw.get("stance", 0.0)), -1, 1)
        confidence = clamp(float(raw.get("confidence", 0.5)), 0.15, 0.95)
        rec = EvaluationRecord(
            id=str(raw.get("id") or self._new_id()),
            category=raw.get("category", "work"),
            subject=str(raw.get("subject", "")),
            work=str(raw.get("work", "")),
            claim=str(raw.get("claim", "")),
            stance=rnd(stance),
            confidence=rnd(confidence),
            basis=str(raw.get("basis", "")),
            status=self._status_for(stance, confidence),
            evidence_ids=list(raw.get("evidence_ids", [])),
            created_at_sec=float(raw.get("created_at_sec", now)),
            updated_at_sec=float(raw.get("updated_at_sec", now)),
            anchor_stance=stance,
            anchor_weight=float(raw.get("anchor_weight", ANCHOR_WEIGHT)),
            history_len=int(raw.get("history_len", 1)),
        )
        self.records[rec.id] = rec
        self.active_map[(rec.category, rec.subject)] = rec.id
        return rec

    def load_priors(self, items: list[dict[str, Any]]) -> None:
        for raw in items:
            self.record_prior(raw)

    def get(self, category: str, subject: str) -> EvaluationRecord | None:
        rid = self.active_map.get((category, subject))
        return self.records.get(rid) if rid else None

    def active_list(self) -> list[EvaluationRecord]:
        return [self.records[rid] for rid in self.active_map.values() if rid in self.records]

    def pop_revision(self) -> tuple[EvaluationRecord, EvaluationRecord] | None:
        rev = self.last_revision
        self.last_revision = None
        return rev

    def _posterior(self, rec: EvaluationRecord, extra: EvidenceEntry | None = None) -> tuple[float, float, float]:
        entries = list(rec.ledger)
        if extra is not None:
            entries.append(extra)
        num = rec.anchor_weight * rec.anchor_stance
        den = rec.anchor_weight
        reliabilities = []
        for e in entries:
            num += e.weight * e.polarity
            den += e.weight
            reliabilities.append(e.reliability)
        stance = clamp(num / max(1e-6, den), -1, 1)
        total_w = den - rec.anchor_weight
        confidence = clamp(0.30 + 0.20 * (1.0 - 2.718281828 ** (-0.9 * total_w)) + 0.05 * min(4, len(entries)), 0.20, 0.95)
        return rnd(stance), rnd(confidence), total_w

    def ingest(
        self,
        *,
        category: str,
        subject: str,
        polarity: float,
        strength: float,
        reliability: float,
        source: str,
        summary: str,
        evidence_id: str,
        now: float,
        work: str = "",
        claim: str = "",
        allow_revision: bool = True,
    ) -> EvaluationRecord | None:
        """Add one evidence entry and return the active record (new revision if changed)."""
        if category not in CATEGORIES:
            category = "work"
        if source in NON_EVIDENCE_SOURCES:
            # Social pressure is not evidence.  It never updates the stance.
            self.rejected_pressure_count += 1
            return self.get(category, subject)
        polarity = clamp(polarity, -1, 1)
        strength = clamp(strength, 0, 1)
        reliability = clamp(reliability, 0, 1)
        if strength < 0.10 or reliability <= 0.0:
            return self.get(category, subject)
        existing = self.get(category, subject)
        if existing is None:
            existing = self.record_prior(
                {
                    "id": self._new_id(), "category": category, "subject": subject, "work": work,
                    "claim": claim or summary, "stance": 0.0, "confidence": 0.30,
                    "basis": summary, "status": "tentative", "anchor_stance": 0.0, "anchor_weight": 0.35,
                },
                now=now,
            )
        # Duplicate / repeated same-polarity evidence gets discounted.
        dup = 0
        same_sign_seen = 0
        for old in existing.ledger:
            if old.evidence_id == evidence_id or (old.polarity * polarity > 0 and ngram_jaccard(old.summary, summary) >= 0.62):
                dup += 1
            if old.polarity * polarity > 0 and abs(old.polarity - polarity) < 0.25:
                same_sign_seen += 1
        # First-hand observations carry full weight; reflection/second-hand are lower.
        source_factor = {"observed": 1.0, "fictional_observed": 1.0, "device_observed": 1.0,
                         "reflection": 0.65, "user_told_about_work": 0.45, "inference": 0.4}.get(source, 0.75)
        weight = 0.9 * strength * reliability * source_factor
        if dup:
            weight *= 0.25 ** min(3, dup)
        weight = rnd(weight, 5)
        entry = EvidenceEntry(
            evidence_id=evidence_id, t_sec=now, source=source, polarity=rnd(polarity),
            strength=rnd(strength), reliability=rnd(reliability), weight=weight, summary=summary,
        )
        old_stance, old_conf = existing.stance, existing.confidence
        new_stance, new_conf, total_w = self._posterior(existing, entry)
        is_new = not existing.ledger and existing.anchor_stance == 0.0
        crosses = (old_stance * new_stance < 0) and abs(new_stance) >= DEADZONE
        delta = abs(new_stance - old_stance)
        should_revise = (
            allow_revision
            and not is_new
            and not dup
            and strength >= 0.45
            and (delta >= REVISION_DELTA or crosses)
            and total_w >= 0.35
        )
        if should_revise:
            old = existing
            old.status = "revised" if old.status != "revised" else "revised"
            basis_snip = summary if len(summary) <= 42 else summary[:41] + "…"
            new = EvaluationRecord(
                id=self._new_id(),
                category=category,
                subject=subject,
                work=work or old.work,
                claim=claim or old.claim,
                stance=new_stance,
                confidence=new_conf,
                basis=basis_snip,
                status="revised",
                evidence_ids=list(dict.fromkeys(old.evidence_ids + [evidence_id])),
                ledger=list(old.ledger) + [entry],
                created_at_sec=now,
                updated_at_sec=now,
                revises_id=old.id,
                revision_reason=f"新根拠({source}): {summary}",
                history_len=old.history_len + 1,
                anchor_stance=old.anchor_stance,
                anchor_weight=old.anchor_weight,
            )
            old.revised_by_id = new.id
            self.records[new.id] = new
            self.active_map[(category, subject)] = new.id
            self.last_revision = (old, new)
            return new
        # In-place evidence accumulation.
        existing.ledger.append(entry)
        existing.stance = new_stance
        existing.confidence = new_conf
        existing.updated_at_sec = now
        if claim and (not existing.claim or existing.claim == existing.basis):
            existing.claim = claim
        if evidence_id not in existing.evidence_ids:
            existing.evidence_ids.append(evidence_id)
        if summary and summary not in existing.basis:
            existing.basis = (existing.basis + "／" + basis_short(summary)) if existing.basis else basis_short(summary)
        existing.status = self._status_for(new_stance, new_conf, revised=False)
        return existing

    def apply_pressure(self, category: str, subject: str, user_stance: float) -> None:
        """Record that the user expressed a different taste; never move the stance."""
        self.rejected_pressure_count += 1

    def all_records_including_history(self) -> list[EvaluationRecord]:
        return list(self.records.values())

    def state_dict(self) -> list[dict[str, Any]]:
        out = []
        for rec in self.records.values():
            out.append({
                "id": rec.id, "category": rec.category, "subject": rec.subject, "work": rec.work,
                "claim": rec.claim, "stance": rnd(rec.stance, 4), "confidence": rnd(rec.confidence, 3),
                "basis": rec.basis, "status": rec.status, "evidence_ids": list(rec.evidence_ids),
                "ledger": [e.as_dict() for e in rec.ledger], "created_at_sec": rnd(rec.created_at_sec, 2),
                "updated_at_sec": rnd(rec.updated_at_sec, 2), "revises_id": rec.revises_id,
                "revised_by_id": rec.revised_by_id, "revision_reason": rec.revision_reason,
                "history_len": rec.history_len, "anchor_stance": rnd(rec.anchor_stance, 4),
            })
        return out


def basis_short(summary: str, limit: int = 24) -> str:
    s = summary.strip()
    return s if len(s) <= limit else s[: limit - 1] + "…"
