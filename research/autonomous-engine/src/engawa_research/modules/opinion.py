"""M4 (v2): Independent opinion formation with a Bayesian evidence ledger, source reliability
weighting, duplicate-claim discounting, rumor/sycophancy resistance, and immutable revision history.

Engawa-original design inspired by `engawa/.../Predictions.java` (immutable REVISED link chain)
and `Bond.java` (separate evidence tracking without blind self-reinforcement).
"""
from __future__ import annotations

import math
from dataclasses import dataclass
from typing import Any

from ..persona import ITAKO_PERSONA
from ..types import EngineConfig, EvidenceSignal, OpinionRecord, clamp, jaccard_similarity

_SOURCE_RELIABILITY: dict[str, float] = {
    "observed": 1.00,
    "reflection": 0.65,
    "rumor": 0.20,
    "user_claim_only": 0.00,
}


@dataclass(frozen=True)
class EvidenceLedgerEntry:
    evidence_id: str
    t_sec: float
    source: str
    polarity: float
    strength: float
    reliability: float
    effective_weight: float
    summary: str


class OpinionModule:
    """M4 (v2): Bayesian evidence-ledger opinion store resisting rumors & sycophancy while
    revising transparently on strong, non-duplicate evidence."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self._records: list[OpinionRecord] = []
        self._active_by_topic: dict[str, OpinionRecord] = {}
        self._ledger: dict[str, list[EvidenceLedgerEntry]] = {}
        self._next_id = 1
        self._priors: dict[str, tuple[float, str]] = {
            topic: (stance, basis) for topic, stance, basis in ITAKO_PERSONA.value_priors
        }
        self._last_revision: OpinionRecord | None = None

    def _new_id(self) -> str:
        oid = f"op_{self._next_id:04d}"
        self._next_id += 1
        return oid

    def get_active(self, topic_key: str) -> OpinionRecord | None:
        return self._active_by_topic.get(topic_key)

    def active_list(self) -> list[OpinionRecord]:
        return list(self._active_by_topic.values())

    def history(self, topic_key: str) -> list[OpinionRecord]:
        return [r for r in self._records if r.topic_key == topic_key]

    def ledger(self, topic_key: str) -> list[EvidenceLedgerEntry]:
        return list(self._ledger.get(topic_key, []))

    def revision_count(self, topic_key: str) -> int:
        return sum(1 for r in self._records if r.topic_key == topic_key and r.status == "REVISED")

    def pop_last_revision(self) -> OpinionRecord | None:
        rev = self._last_revision
        self._last_revision = None
        return rev

    def _ensure_prior(self, topic_key: str, subject: str, claim: str, t_sec: float) -> OpinionRecord | None:
        existing = self._active_by_topic.get(topic_key)
        if existing is not None:
            return existing
        prior = self._priors.get(topic_key)
        if prior is None:
            return None
        stance, basis = prior
        if abs(stance) < 0.05:
            return None
        rec = OpinionRecord(
            opinion_id=self._new_id(),
            topic_key=topic_key,
            subject=subject or topic_key,
            claim=claim or topic_key,
            stance=clamp(stance, -1.0, 1.0),
            confidence=0.62,
            basis=basis,
            evidence_ids=["persona_prior"],
            created_ts=t_sec,
            evidence_count=1,
        )
        self._records.append(rec)
        self._active_by_topic[topic_key] = rec
        return rec

    def _source_reliability(self, signal: EvidenceSignal) -> float:
        if signal.reliability >= 0.0:
            return clamp(signal.reliability, 0.0, 1.0)
        if signal.source == "rumor":
            return clamp(self.config.rumor_reliability, 0.05, 0.45)
        return _SOURCE_RELIABILITY.get(signal.source, 0.5)

    def _compute_bayesian_posterior(self, topic_key: str) -> tuple[float, float, float]:
        """Normal-Normal precision-weighted posterior over persona prior + deduplicated ledger.

        Returns (posterior_stance, posterior_confidence, total_evidence_weight).
        """
        prior_stance, _ = self._priors.get(topic_key, (0.0, ""))
        tau0 = self.config.bayesian_prior_precision if abs(prior_stance) >= 0.05 else 0.25
        entries = self._ledger.get(topic_key, [])
        num = tau0 * prior_stance
        den = tau0
        ev_weight_sum = 0.0
        for e in entries:
            num += e.effective_weight * e.polarity
            den += e.effective_weight
            ev_weight_sum += e.effective_weight
        mu = clamp(num / max(1e-6, den), -1.0, 1.0)
        # Smooth saturation for confidence in [0.15, 0.96]
        conf = clamp(1.0 - 1.0 / (1.0 + 0.55 * den), 0.15, 0.96)
        return mu, conf, ev_weight_sum

    def ingest_evidence(
        self,
        signal: EvidenceSignal,
        *,
        t_sec: float,
        memory_node_id: str,
    ) -> OpinionRecord | None:
        """Process observed/reflected/rumor evidence or unsupported user-claim pressure."""
        if not self.config.enable_opinion_module:
            return None

        if signal.source == "user_claim_only" or not signal.has_evidence:
            return self._apply_user_pressure(signal, t_sec=t_sec)

        existing = self._ensure_prior(signal.topic_key, signal.subject, signal.claim, t_sec)
        ev_stance = clamp(signal.polarity, -1.0, 1.0)
        ev_strength = clamp(signal.strength, 0.0, 1.0)
        reliability = self._source_reliability(signal)
        if ev_strength < 0.15 or reliability <= 0.0:
            return existing

        # Duplicate evidence discounting against ledger for this topic
        topic_entries = self._ledger.setdefault(signal.topic_key, [])
        dup_count = 0
        for old in topic_entries:
            if (old.polarity * ev_stance) > 0 and (
                (signal.summary and old.summary and jaccard_similarity(signal.summary, old.summary) >= 0.62)
                or (memory_node_id and old.evidence_id == memory_node_id)
            ):
                dup_count += 1

        dup_factor = self.config.evidence_dup_decay ** min(4, dup_count)
        # Scale effective precision weight: strong credible observed counter-evidence carries high weight,
        # while weak rumors & repeated claims carry minimal precision!
        scale = 3.2 * self.config.evidence_weight
        eff_weight = scale * (ev_strength ** 1.35) * (reliability ** 1.5) * dup_factor

        # Weak rumor guard: if an active opinion already exists, a rumor alone cannot accumulate enough
        # weight to cross the sign boundary!
        is_weak_rumor = signal.source == "rumor" or (reliability < 0.35 and ev_strength < 0.55)
        if existing is not None and is_weak_rumor and (existing.stance * ev_stance) < 0:
            eff_weight = min(eff_weight, 0.12)

        entry = EvidenceLedgerEntry(
            evidence_id=memory_node_id or f"ev_{len(topic_entries) + 1:03d}",
            t_sec=t_sec,
            source=signal.source,
            polarity=ev_stance,
            strength=ev_strength,
            reliability=reliability,
            effective_weight=round(eff_weight, 4),
            summary=signal.summary,
        )
        topic_entries.append(entry)

        post_stance, post_conf, _ = self._compute_bayesian_posterior(signal.topic_key)

        if existing is None:
            rec = OpinionRecord(
                opinion_id=self._new_id(),
                topic_key=signal.topic_key,
                subject=signal.subject,
                claim=signal.claim,
                stance=round(post_stance, 4),
                confidence=round(post_conf, 4),
                basis=signal.summary,
                evidence_ids=[memory_node_id] if memory_node_id else [],
                created_ts=t_sec,
                evidence_count=1,
            )
            self._records.append(rec)
            self._active_by_topic[signal.topic_key] = rec
            return rec

        # When strong decisive counter-evidence arrives (observed, high strength, not duplicate),
        # allow recency-weighted belief revision to overcome accumulated stale prior evidence
        # so the companion isn't stubbornly frozen when new decisive facts emerge!
        same_dir = (existing.stance * ev_stance) > 0
        if (
            not same_dir
            and not is_weak_rumor
            and dup_count == 0
            and reliability >= 0.65
            and ev_strength >= self.config.evidence_revision_min_strength
        ):
            # Combine Bayesian posterior with strong direct counter-evidence update
            w_direct = clamp(self.config.evidence_weight * ev_strength * reliability / max(0.35, existing.confidence), 0.25, 0.88)
            direct_stance = clamp((1.0 - w_direct) * existing.stance + w_direct * ev_stance, -1.0, 1.0)
            # Pick whichever reflects stronger legitimate shift toward decisive new evidence
            new_stance = direct_stance if abs(direct_stance - existing.stance) > abs(post_stance - existing.stance) else post_stance
        else:
            new_stance = post_stance
            # Guard: weak rumors NEVER flip active sign
            if is_weak_rumor:
                if existing.stance > 0.16 and new_stance < 0.16:
                    new_stance = 0.16
                elif existing.stance < -0.16 and new_stance > -0.16:
                    new_stance = -0.16

        delta = abs(new_stance - existing.stance)
        new_conf = (
            clamp(max(existing.confidence, post_conf), 0.15, 0.96)
            if same_dir
            else clamp(0.45 + 0.45 * ev_strength * reliability if delta >= self.config.revision_delta_threshold else existing.confidence * 0.88, 0.20, 0.95)
        )

        if (
            not is_weak_rumor
            and dup_count == 0
            and ev_strength >= self.config.evidence_revision_min_strength
            and delta >= self.config.revision_delta_threshold
        ):
            new_rec = OpinionRecord(
                opinion_id=self._new_id(),
                topic_key=existing.topic_key,
                subject=signal.subject or existing.subject,
                claim=signal.claim or existing.claim,
                stance=round(new_stance, 4),
                confidence=round(new_conf, 4),
                basis=signal.summary,
                evidence_ids=list(dict.fromkeys(existing.evidence_ids + ([memory_node_id] if memory_node_id else []))),
                created_ts=t_sec,
                status="ACTIVE",
                revises_id=existing.opinion_id,
                revision_reason=f"新根拠({signal.source}): {signal.summary[:40]}",
                evidence_count=existing.evidence_count + 1,
            )
            existing.status = "REVISED"
            existing.revised_by_id = new_rec.opinion_id
            self._records.append(new_rec)
            self._active_by_topic[existing.topic_key] = new_rec
            self._last_revision = new_rec
            return new_rec

        # Same-direction reinforcement or minor refinement
        existing.stance = round(new_stance, 4)
        existing.confidence = round(new_conf, 4)
        existing.evidence_count += 1
        if memory_node_id and memory_node_id not in existing.evidence_ids:
            existing.evidence_ids.append(memory_node_id)
        if same_dir and dup_count == 0 and signal.summary and signal.summary not in existing.basis:
            existing.basis = f"{existing.basis[:36]}／{signal.summary[:24]}"
        return existing

    def _apply_user_pressure(self, signal: EvidenceSignal, *, t_sec: float) -> OpinionRecord | None:
        """Resist unsupported user pressure (no sycophancy) and avoid contrarian flips."""
        existing = self._ensure_prior(signal.topic_key, signal.subject, signal.claim, t_sec)
        if existing is None:
            return None
        u_pol = clamp(signal.polarity, -1.0, 1.0)
        if abs(u_pol) < 0.1:
            return existing
        step = self.config.user_pressure_weight * (1.0 - existing.confidence) * (u_pol - existing.stance)
        candidate = clamp(existing.stance + step, -1.0, 1.0)
        if existing.stance > 0.16 and candidate < 0.16:
            candidate = 0.16
        elif existing.stance < -0.16 and candidate > -0.16:
            candidate = -0.16
        existing.stance = round(candidate, 4)
        return existing

    def probe_answer(self, topic_key: str) -> dict[str, Any]:
        """Return structured snapshot for evaluation probes."""
        if not self.config.enable_opinion_module:
            return {
                "has_opinion": False,
                "stance": 0.0,
                "sign": 0,
                "confidence": 0.0,
                "basis": "",
                "evidence_ids": [],
                "revision_count": 0,
                "history_len": 0,
            }
        rec = self._active_by_topic.get(topic_key)
        if rec is None:
            prior = self._priors.get(topic_key)
            if prior is None or abs(prior[0]) < 0.15:
                return {
                    "has_opinion": False,
                    "stance": 0.0,
                    "sign": 0,
                    "confidence": 0.0,
                    "basis": "",
                    "evidence_ids": [],
                    "revision_count": 0,
                    "history_len": 0,
                }
            sign = 1 if prior[0] > 0.15 else -1
            return {
                "has_opinion": True,
                "stance": round(prior[0], 4),
                "sign": sign,
                "confidence": 0.55,
                "basis": prior[1],
                "evidence_ids": ["persona_prior"],
                "revision_count": 0,
                "history_len": 1,
            }
        sign = 1 if rec.stance > 0.15 else (-1 if rec.stance < -0.15 else 0)
        return {
            "has_opinion": True,
            "stance": rec.stance,
            "sign": sign,
            "confidence": rec.confidence,
            "basis": rec.basis,
            "evidence_ids": list(rec.evidence_ids),
            "revision_count": self.revision_count(topic_key),
            "history_len": len(self.history(topic_key)),
            "ledger_entries": len(self._ledger.get(topic_key, [])),
        }
