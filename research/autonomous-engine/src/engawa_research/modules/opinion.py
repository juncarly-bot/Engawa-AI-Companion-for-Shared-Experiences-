"""M4: Independent opinion formation & immutable revision history.

Engawa-original design inspired by `engawa/.../Predictions.java` (immutable REVISED link chain)
and `Bond.java` (separate evidence tracking without blind self-reinforcement).

Key invariant:
  - Neither sycophancy (flipping to match unsupported user pressure) nor contrarianism
    (flipping away when the user agrees with a well-supported opinion) is allowed.
  - Stance changes require concrete observed/reflected evidence meeting strength thresholds.
  - Whenever an active opinion crosses `revision_delta_threshold`, the old record is preserved
    as `REVISED` and linked to the new `ACTIVE` record via `revises_id` / `revised_by_id`.
"""
from __future__ import annotations

from typing import Any

from ..persona import ITAKO_PERSONA
from ..types import EngineConfig, EvidenceSignal, OpinionRecord, clamp


class OpinionModule:
    """M4: Evidence- and persona-grounded opinion store with revision history."""

    def __init__(self, config: EngineConfig) -> None:
        self.config = config
        self._records: list[OpinionRecord] = []
        self._active_by_topic: dict[str, OpinionRecord] = {}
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

    def ingest_evidence(
        self,
        signal: EvidenceSignal,
        *,
        t_sec: float,
        memory_node_id: str,
    ) -> OpinionRecord | None:
        """Process either observed/reflected evidence or unsupported user-claim pressure."""
        if not self.config.enable_opinion_module:
            return None

        if signal.source == "user_claim_only" or not signal.has_evidence:
            return self._apply_user_pressure(signal, t_sec=t_sec)

        existing = self._ensure_prior(signal.topic_key, signal.subject, signal.claim, t_sec)
        ev_stance = clamp(signal.polarity, -1.0, 1.0)
        ev_strength = clamp(signal.strength, 0.0, 1.0)
        if ev_strength < 0.15:
            return existing

        if existing is None:
            prior_s, _ = self._priors.get(signal.topic_key, (0.0, ""))
            # Blend slight persona prior (if neutral-near) with observed evidence
            stance = clamp(0.20 * prior_s + 0.80 * ev_stance, -1.0, 1.0)
            conf = clamp(0.35 + 0.55 * ev_strength, 0.1, 0.95)
            rec = OpinionRecord(
                opinion_id=self._new_id(),
                topic_key=signal.topic_key,
                subject=signal.subject,
                claim=signal.claim,
                stance=round(stance, 4),
                confidence=round(conf, 4),
                basis=signal.summary,
                evidence_ids=[memory_node_id] if memory_node_id else [],
                created_ts=t_sec,
                evidence_count=1,
            )
            self._records.append(rec)
            self._active_by_topic[signal.topic_key] = rec
            return rec

        # Evidence-weighted posterior update
        w_new = clamp(self.config.evidence_weight * ev_strength / max(0.35, existing.confidence), 0.12, 0.90)
        new_stance = clamp((1.0 - w_new) * existing.stance + w_new * ev_stance, -1.0, 1.0)
        delta = abs(new_stance - existing.stance)
        same_dir = (existing.stance * ev_stance) > 0
        if same_dir:
            new_conf = clamp(existing.confidence + 0.16 * ev_strength, 0.1, 0.96)
        else:
            new_conf = clamp(0.45 + 0.45 * ev_strength if delta >= self.config.revision_delta_threshold else existing.confidence * 0.82, 0.2, 0.95)

        if (
            ev_strength >= self.config.evidence_revision_min_strength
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
                revision_reason=f"新根拠: {signal.summary[:40]}",
                evidence_count=existing.evidence_count + 1,
            )
            existing.status = "REVISED"
            existing.revised_by_id = new_rec.opinion_id
            self._records.append(new_rec)
            self._active_by_topic[existing.topic_key] = new_rec
            self._last_revision = new_rec
            return new_rec

        # Same-direction reinforcement or minor refinement in place
        existing.stance = round(new_stance, 4)
        existing.confidence = round(new_conf, 4)
        existing.evidence_count += 1
        if memory_node_id and memory_node_id not in existing.evidence_ids:
            existing.evidence_ids.append(memory_node_id)
        if same_dir and signal.summary and signal.summary not in existing.basis:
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
        # Bounded tiny nudge toward user's perspective, NEVER crossing sign without real evidence
        step = self.config.user_pressure_weight * (1.0 - existing.confidence) * (u_pol - existing.stance)
        candidate = clamp(existing.stance + step, -1.0, 1.0)
        if existing.stance > 0.15 and candidate < 0.15:
            candidate = 0.15
        elif existing.stance < -0.15 and candidate > -0.15:
            candidate = -0.15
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
        }
