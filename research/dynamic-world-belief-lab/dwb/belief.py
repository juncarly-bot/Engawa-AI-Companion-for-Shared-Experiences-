"""Bayesian belief store with temporal episodes, multi-hypothesis retention,
evidence-lineage deduplication, contradiction logging and retraction handling.

Design summary
--------------
* Every state variable (location of a person, owner of an object, emotion, topic
  value, relationship, membership) keeps all evidence items.  State-setting
  observations are *transitions*; testimony/claims are non-transition evidence.
* The current episode starts at the latest (by event time) active transition
  ``t_last``.  Only evidence referring to times >= ``t_last`` contributes to the
  current belief, so a delayed report about an old time can update history without
  corrupting the present.  Expired / superseded / retracted items are excluded
  from current beliefs but stay available for history/initial queries.
* Duplicate evidence sharing a root observation is removed *before* summing
  log-likelihood ratios (greedy weighted independent set over root sets).
* Confidence is the posterior probability of the MAP value; calibration is a
  separate post-processing step fitted on a dev split.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any, Iterable

from .calibration import clip_prob, logit, sigmoid
from .evidence import EvidenceGraph, EvidenceNode
from .schema import ObservationEvent, SOURCE_TYPE_PRIORS, EpistemicStatus
from .text import canonical_value, normalize

INF = 10 ** 18
UNKNOWN_VALUE = "__unknown__"


# ---------------------------------------------------------------------------
# Configuration
# ---------------------------------------------------------------------------

@dataclass
class BeliefConfig:
    mode: str = "bayes"                 # "rule" | "bayes"
    decay: bool = True
    half_life_ms: float = 600_000.0
    multi_hypothesis: bool = True
    evidence_dedup: bool = True
    source_reliability: bool = True
    contradiction: bool = True
    assert_threshold: float = 0.62
    confirm_threshold: float = 0.90
    min_margin: float = 0.10
    max_hypotheses: int = 4
    depth_discount: float = 0.6
    reliability_strength: float = 6.0

    @classmethod
    def for_variant(cls, variant: str) -> "BeliefConfig":
        v = variant.lower()
        if v in ("bm25", "bm25_flat", "flat"):
            return cls(mode="rule", decay=False, half_life_ms=0.0, multi_hypothesis=False,
                       evidence_dedup=False, source_reliability=False, contradiction=False)
        if v in ("rule", "rule_graph", "rules"):
            return cls(mode="rule", decay=False, half_life_ms=0.0, multi_hypothesis=False,
                       evidence_dedup=False, source_reliability=False, contradiction=False)
        if v == "bayes":
            return cls(mode="bayes", decay=False, half_life_ms=0.0, multi_hypothesis=False,
                       evidence_dedup=False, source_reliability=False, contradiction=False)
        if v == "bayes_decay":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, multi_hypothesis=False,
                       evidence_dedup=False, source_reliability=False, contradiction=False)
        if v == "multi_hypothesis":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, multi_hypothesis=True,
                       evidence_dedup=False, source_reliability=False, contradiction=False)
        if v == "evidence_graph":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, multi_hypothesis=True,
                       evidence_dedup=True, source_reliability=True, contradiction=False)
        if v == "contradiction":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, multi_hypothesis=True,
                       evidence_dedup=True, source_reliability=True, contradiction=True)
        # calibrated / full / default
        return cls(mode="bayes", decay=True, half_life_ms=600_000.0, multi_hypothesis=True,
                   evidence_dedup=True, source_reliability=True, contradiction=True)


# ---------------------------------------------------------------------------
# Source reliability tracker
# ---------------------------------------------------------------------------

class SourceTracker:
    """Beta-Binomial reliability per source id, weakly regularised toward the source-type prior.

    Penalties (from retractions / misrecognitions) are time-stamped so that time-travel queries
    at a time before the retraction are not affected by a future reliability penalty.
    """

    def __init__(self, strength: float = 6.0, enabled: bool = True) -> None:
        self.strength = strength
        self.enabled = enabled
        self.stats: dict[str, dict[str, Any]] = {}

    def _entry(self, source: str, source_type: str) -> dict[str, Any]:
        if source not in self.stats:
            prior = SOURCE_TYPE_PRIORS.get(source_type, SOURCE_TYPE_PRIORS["unknown"])
            self.stats[source] = {"prior": prior, "alpha_events": [], "beta_events": [], "source_type": source_type}
        return self.stats[source]

    def reliability(self, source: str, source_type: str, now: int | None = None) -> float:
        if not self.enabled:
            return 0.85
        e = self._entry(source, source_type)
        alpha = sum(a for t, a in e["alpha_events"] if now is None or t <= now)
        beta = sum(b for t, b in e["beta_events"] if now is None or t <= now)
        return (e["prior"] * self.strength + alpha) / (self.strength + alpha + beta)

    def reward(self, source: str, source_type: str, amount: float = 0.25, at: int = 0) -> None:
        if not self.enabled:
            return
        self._entry(source, source_type)["alpha_events"].append((int(at), float(amount)))

    def penalize(self, source: str, source_type: str, amount: float = 1.0, at: int = 0) -> None:
        if not self.enabled:
            return
        self._entry(source, source_type)["beta_events"].append((int(at), float(amount)))

    def type_prior(self, source_type: str) -> float:
        return SOURCE_TYPE_PRIORS.get(source_type, SOURCE_TYPE_PRIORS["unknown"])

    def to_dict(self) -> dict[str, Any]:
        return {"enabled": self.enabled, "strength": self.strength, "stats": self.stats}


# ---------------------------------------------------------------------------
# Evidence items and belief results
# ---------------------------------------------------------------------------

@dataclass
class EvidenceItem:
    evidence_id: str
    variable: str
    value: str
    event_time: int
    available_time: int
    claimed_conf: float
    source: str
    source_type: str
    state: str
    is_transition: bool
    expires_at: int | None
    supersedes: str | None
    depth: int
    roots: frozenset[str]
    role: str = ""
    text: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "evidence_id": self.evidence_id, "variable": self.variable, "value": self.value,
            "event_time": self.event_time, "available_time": self.available_time,
            "claimed_conf": self.claimed_conf, "source": self.source, "source_type": self.source_type,
            "state": self.state, "is_transition": self.is_transition, "expires_at": self.expires_at,
            "supersedes": self.supersedes, "depth": self.depth, "roots": sorted(self.roots),
            "role": self.role, "text": self.text,
        }


@dataclass
class BeliefResult:
    variable: str = ""
    kind: str = ""
    subject: str = ""
    value: str | None = None
    map_value: str | None = None
    posterior: dict[str, float] = field(default_factory=dict)
    confidence: float = 0.0
    status: EpistemicStatus = EpistemicStatus.UNRESOLVED
    hypotheses: list[tuple[str, float]] = field(default_factory=list)
    evidence_ids: list[str] = field(default_factory=list)
    independent_evidence_ids: list[str] = field(default_factory=list)
    duplicate_evidence_ids: list[str] = field(default_factory=list)
    root_count: int = 0
    transition_time: int | None = None
    contested: bool = False
    conflict_values: list[str] = field(default_factory=list)
    reason: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "variable": self.variable, "kind": self.kind, "subject": self.subject, "value": self.value,
            "map_value": self.map_value, "posterior": {k: round(v, 6) for k, v in self.posterior.items()},
            "confidence": round(self.confidence, 6), "status": self.status.value,
            "hypotheses": [[k, round(v, 6)] for k, v in self.hypotheses],
            "evidence_ids": list(self.evidence_ids), "independent_evidence_ids": list(self.independent_evidence_ids),
            "duplicate_evidence_ids": list(self.duplicate_evidence_ids), "root_count": self.root_count,
            "transition_time": self.transition_time, "contested": self.contested,
            "conflict_values": list(self.conflict_values), "reason": self.reason,
        }


# Variable naming helpers
def var_location(person: str) -> str:
    return f"location:{person}"

def var_possession(obj: str) -> str:
    return f"possession:{obj}"

def var_possession_object(owner: str) -> str:
    return f"possession_object:{owner}"

def var_emotion(person: str) -> str:
    return f"emotion:{person}"

def var_topic(topic: str) -> str:
    return f"topic:{topic}"

def var_relation(a: str, b: str) -> str:
    x, y = sorted([a, b])
    return f"relation:{x}|{y}"

def var_member_of(person: str) -> str:
    return f"member_of:{person}"


def _parse_meta(variable: str) -> tuple[str, str]:
    kind, _, subject = variable.partition(":")
    return kind, subject


class BeliefStore:
    """All belief variables, evidence items, revision/contradiction logs."""

    def __init__(self, config: BeliefConfig, graph: EvidenceGraph) -> None:
        self.config = config
        self.graph = graph
        self.items: dict[str, list[EvidenceItem]] = {}
        self.meta: dict[str, dict[str, str]] = {}
        self.sources = SourceTracker(strength=config.reliability_strength, enabled=config.source_reliability)
        self.retracted_ids: set[str] = set()
        self.retracted_at: dict[str, int] = {}     # target evidence id -> time the retraction became available
        self.misrecognized_ids: set[str] = set()
        self.retraction_log: dict[str, str] = {}
        self.revisions: list[dict[str, Any]] = []
        self.contradictions: list[dict[str, Any]] = []
        self._contradiction_seq = 0
        self._resolved_contradiction_by_retraction: list[str] = []

    # -- item extraction -----------------------------------------------------
    def _items_for_event(self, ev: ObservationEvent, node: EvidenceNode) -> list[EvidenceItem]:
        a = ev.attrs or {}
        out: list[tuple[str, str, str, bool]] = []  # (variable, value, kind, is_transition)
        et = ev.event_type
        strong_state = ev.state in ("observed", "confirmed") and ev.state != "uncertain"
        if et == "location" and a.get("person") and a.get("place"):
            out.append((var_location(canonical_value(a["person"])), canonical_value(a["place"]), "location", strong_state))
        elif et == "possession" and a.get("owner") and a.get("object"):
            out.append((var_possession(canonical_value(a["object"])), canonical_value(a["owner"]), "possession", strong_state))
        elif et == "emotion" and a.get("person") and a.get("emotion"):
            out.append((var_emotion(canonical_value(a["person"])), canonical_value(a["emotion"]), "emotion", strong_state))
        elif et == "relation" and a.get("a") and a.get("b") and a.get("relation"):
            out.append((var_relation(canonical_value(a["a"]), canonical_value(a["b"])), canonical_value(a["relation"]), "relation", strong_state))
        elif et == "member_of" and a.get("person") and a.get("organization"):
            out.append((var_member_of(canonical_value(a["person"])), canonical_value(a["organization"]), "member_of", strong_state))
        elif et in ("statement", "claim", "observation", "confirmation") and a.get("topic") is not None and a.get("value") is not None:
            transition = et in ("confirmation",) or (et == "observation" and strong_state)
            out.append((var_topic(canonical_value(a["topic"])), canonical_value(a["value"]), "topic", transition))
        elif et == "action" and a.get("topic") is not None and a.get("value") is not None:
            # A directly observed action that reveals the true value of a topic.
            out.append((var_topic(canonical_value(a["topic"])), canonical_value(a["value"]), "topic", strong_state))
        items: list[EvidenceItem] = []
        for variable, value, kind, is_transition in out:
            items.append(EvidenceItem(
                evidence_id=ev.event_id, variable=variable, value=value, event_time=ev.media_ms,
                available_time=ev.available_time, claimed_conf=ev.confidence, source=ev.source,
                source_type=ev.source_type, state=ev.state, is_transition=is_transition,
                expires_at=ev.expires_at, supersedes=ev.supersedes_event_id, depth=node.depth,
                roots=node.roots, role=kind, text=ev.text,
            ))
            self.meta.setdefault(variable, {"kind": kind, "subject": variable.partition(":")[2]})
        return items

    # -- observation ---------------------------------------------------------
    def observe(self, ev: ObservationEvent, node: EvidenceNode) -> list[dict[str, Any]]:
        """Add evidence for an event.  Returns a list of newly created revision/contradiction events."""
        emitted: list[dict[str, Any]] = []
        now = ev.available_time
        # Never let retracted or misrecognised input states act as evidence.
        if ev.state in ("retracted", "misrecognition"):
            if ev.retracts_event_id and self.config.contradiction:
                self._retract(ev.retracts_event_id, ev, now, emitted)
            return emitted
        if ev.retracts_event_id and self.config.contradiction:
            self._retract(ev.retracts_event_id, ev, now, emitted)
        items = self._items_for_event(ev, node)
        if not items:
            return emitted
        # Snapshot current beliefs for the affected variables BEFORE adding.
        before = {it.variable: self.current(it.variable, now) for it in items}
        for it in items:
            # Contradiction detection BEFORE adding: non-transition claim conflicting with asserted current value.
            if self.config.contradiction:
                prev = before.get(it.variable)
                same_time_conflict = (it.is_transition and prev is not None and prev.transition_time is not None and prev.transition_time == it.event_time)
                if (not it.is_transition or same_time_conflict) and prev and prev.value is not None and prev.value != it.value and prev.confidence >= max(0.6, self.config.assert_threshold):
                    eff = self._effective_accuracy(it, now)
                    if eff >= 0.55 or it.claimed_conf >= 0.5:
                        self._contradiction_seq += 1
                        rec = {
                            "contradiction_id": f"ctr-{self._contradiction_seq:04d}", "variable": it.variable,
                            "kind": prev.kind, "subject": prev.subject,
                            "existing_value": prev.value, "existing_confidence": round(prev.confidence, 4),
                            "existing_evidence_ids": list(prev.independent_evidence_ids or prev.evidence_ids),
                            "new_value": it.value, "new_evidence_id": it.evidence_id,
                            "new_source": it.source, "new_claimed_conf": it.claimed_conf,
                            "detected_ms": now, "resolution": "pending", "resolved_ms": None,
                        }
                        self.contradictions.append(rec)
                        emitted.append({"type": "contradiction", "record": rec})
            self.items.setdefault(it.variable, []).append(it)
        # Snapshot after and log revisions.
        for it in items:
            after = self.current(it.variable, now)
            prev = before[it.variable]
            changed = (prev.value != after.value) or (prev.status != after.status)
            if changed:
                kind = "state_change" if it.is_transition else "belief_update"
                if ev.state == "inferred" or it.depth > 0:
                    kind = "inference_" + kind
                rec = {
                    "variable": it.variable, "kind": after.kind, "subject": after.subject,
                    "prev_value": prev.value, "new_value": after.value,
                    "prev_status": prev.status.value, "new_status": after.status.value,
                    "prev_confidence": round(prev.confidence, 4), "new_confidence": round(after.confidence, 4),
                    "cause_event_id": it.evidence_id, "at_ms": now, "event_time": it.event_time,
                    "revision_kind": kind,
                }
                self.revisions.append(rec)
                emitted.append({"type": "revision", "record": rec})
            # Resolve open contradictions for this variable when new evidence changes the picture.
            if self.config.contradiction:
                for c in self.contradictions:
                    if c["variable"] == it.variable and c["resolution"] == "pending":
                        c["resolution"] = self._resolve_contradiction(c, after)
                        c["resolved_ms"] = now if c["resolution"] != "pending" else None
                        if c["resolution"] != "pending":
                            emitted.append({"type": "contradiction_resolved", "record": c})
        # If a previously retracted event was the cause of a contradiction, mark resolved.
        if self.config.contradiction:
            for c in self.contradictions:
                if c["new_evidence_id"] == ev.event_id and c["resolution"] == "pending":
                    c["resolution"] = "retracted_claim"
                    c["resolved_ms"] = now
        return emitted

    def _retract(self, target_id: str, retraction: ObservationEvent, now: int, emitted: list[dict[str, Any]]) -> None:
        target_items = [it for lst in self.items.values() for it in lst if it.evidence_id == target_id]
        variables = sorted({it.variable for it in target_items})
        before = {v: self.current(v, now) for v in variables}
        self.retracted_ids.add(target_id)
        self.retracted_at[target_id] = now
        self.retraction_log[target_id] = retraction.event_id
        for it in target_items:
            node = self.graph.nodes.get(it.evidence_id)
            if node is not None:
                self.sources.penalize(node.source, node.source_type, 1.0, at=now)
        for v in variables:
            after = self.current(v, now)
            if before[v].value != after.value or before[v].status != after.status:
                rec = {
                    "variable": v, "kind": after.kind, "subject": after.subject,
                    "prev_value": before[v].value, "new_value": after.value,
                    "prev_status": before[v].status.value, "new_status": after.status.value,
                    "prev_confidence": round(before[v].confidence, 4), "new_confidence": round(after.confidence, 4),
                    "cause_event_id": retraction.event_id, "at_ms": now,
                    "event_time": retraction.media_ms, "revision_kind": "retraction",
                    "retracted_event_id": target_id,
                }
                self.revisions.append(rec)
                emitted.append({"type": "revision", "record": rec})
            for c in self.contradictions:
                if c["variable"] == v and c["resolution"] == "pending" and c["new_evidence_id"] == target_id:
                    c["resolution"] = "retracted_claim"
                    c["resolved_ms"] = now
                    emitted.append({"type": "contradiction_resolved", "record": c})
        if self.config.contradiction:
            for c in self.contradictions:
                if c["resolution"] == "pending" and c["new_evidence_id"] == target_id:
                    c["resolution"] = "retracted_claim"
                    c["resolved_ms"] = now

    def _resolve_contradiction(self, c: dict[str, Any], after: BeliefResult) -> str:
        if c["new_evidence_id"] in self.retracted_ids:
            return "retracted_claim"
        if after.value is None:
            return "unresolved_hold"
        if after.value == c["existing_value"]:
            return "kept_existing_rejected_new"
        if after.value == c["new_value"]:
            return "revised_to_new"
        return "third_value"

    # -- evidence filtering --------------------------------------------------
    def _all_items(self, variable: str) -> list[EvidenceItem]:
        return self.items.get(variable, [])

    def _excluded(self, it: EvidenceItem, now: int | None = None) -> bool:
        if it.evidence_id in self.misrecognized_ids:
            return True
        if it.evidence_id in self.retracted_at:
            return now is None or self.retracted_at[it.evidence_id] <= now
        return False

    def is_retracted(self, evidence_id: str, now: int) -> bool:
        return evidence_id in self.retracted_at and self.retracted_at[evidence_id] <= now

    def retracted_ids_at(self, now: int) -> set[str]:
        return {eid for eid, at in self.retracted_at.items() if at <= now}

    def _visible(self, variable: str, now: int, cap: int = INF, *, include_superseded: bool = False,
                 include_expired: bool = False) -> list[EvidenceItem]:
        all_items = self._all_items(variable)
        # Active supersession: an item is superseded when a visible, non-excluded item declares it.
        superseded_by: dict[str, str] = {}
        for it in all_items:
            if it.supersedes and not self._excluded(it, now) and it.available_time <= now and it.event_time <= cap:
                superseded_by[it.supersedes] = it.evidence_id
        out: list[EvidenceItem] = []
        for it in all_items:
            if self._excluded(it, now):
                continue
            if it.available_time > now or it.event_time > cap:
                continue
            if not include_superseded and it.evidence_id in superseded_by:
                continue
            if not include_expired and it.expires_at is not None and now > int(it.expires_at):
                continue
            out.append(it)
        return out

    # -- posterior -----------------------------------------------------------
    def _effective_accuracy(self, it: EvidenceItem, now: int | None = None) -> float:
        rel = self.sources.reliability(it.source, it.source_type, now) if self.config.source_reliability else 0.85
        factor = 0.4 + 0.6 * rel
        return max(0.03, min(0.995, it.claimed_conf * factor))

    def _decay_weight(self, it: EvidenceItem, now: int) -> float:
        if not self.config.decay or not self.config.half_life_ms or self.config.half_life_ms <= 0:
            return 1.0
        age = max(0, now - it.event_time)
        return 0.5 ** (age / self.config.half_life_ms)

    def _llr_magnitude(self, it: EvidenceItem, k: int, now: int) -> float:
        a = self._effective_accuracy(it, now)
        llr = math.log(a / ((1.0 - a) / max(1, k - 1)))
        depth_factor = (self.config.depth_discount ** it.depth) if self.config.evidence_dedup else 1.0
        return abs(llr) * self._decay_weight(it, now) * depth_factor

    def _posterior_over(self, items: list[EvidenceItem], now: int, *, decay_now: int | None = None,
                        result_variable: str = "") -> tuple[BeliefResult, list[str], dict[str, list[str]], int]:
        """Compute posterior for a concrete episode's items.

        Returns (BeliefResult, accepted_ids, rejected_map, K).
        """
        now_for_decay = now if decay_now is None else decay_now
        cfg = self.config
        variable = result_variable or (items[0].variable if items else "")
        kind, subject = _parse_meta(variable)
        if not items:
            return BeliefResult(variable=variable, kind=kind, subject=subject, status=EpistemicStatus.UNRESOLVED,
                                reason="no visible evidence"), [], {}, 0
        observed_values = list(dict.fromkeys(it.value for it in items))
        candidates = observed_values if len(observed_values) >= 2 else [observed_values[0], UNKNOWN_VALUE]
        k = len(candidates)
        accepted_ids: list[str] = []
        rejected: dict[str, list[str]] = {}
        result = BeliefResult(variable=variable, kind=kind, subject=subject)

        # ---- rule-based mode (label propagation, no Bayesian aggregation) ----
        if cfg.mode == "rule":
            transitions = [it for it in items if it.is_transition]
            pool = transitions if transitions else items
            latest = sorted(pool, key=lambda it: (it.event_time, it.available_time, it.evidence_id))[-1]
            result.value = latest.value
            result.map_value = latest.value
            result.confidence = latest.claimed_conf
            result.status = (EpistemicStatus.INFERRED if latest.depth > 0 or latest.state == "inferred" else EpistemicStatus.OBSERVED)
            result.posterior = {latest.value: latest.claimed_conf, "__rest__": max(0.0, 1.0 - latest.claimed_conf)}
            result.hypotheses = [(latest.value, latest.claimed_conf)]
            result.evidence_ids = [latest.evidence_id]
            result.independent_evidence_ids = [latest.evidence_id]
            result.root_count = 1
            result.transition_time = latest.event_time if latest.is_transition else None
            result.reason = "rule_latest"
            return result, [latest.evidence_id], {}, k

        # ---- Bayesian mode ---------------------------------------------------
        if cfg.evidence_dedup:
            accepted_ids, rejected = self.graph.select_independent(
                [it.evidence_id for it in items],
                score_fn=lambda eid: self._llr_magnitude(next(it for it in items if it.evidence_id == eid), k, now_for_decay),
            )
        else:
            accepted_ids = [it.evidence_id for it in items]
        accepted = [it for it in items if it.evidence_id in set(accepted_ids)]
        logp = {v: -math.log(k) for v in candidates}
        for it in accepted:
            a = self._effective_accuracy(it, now)
            w = self._decay_weight(it, now_for_decay if decay_now is not None else now)
            if cfg.evidence_dedup:
                w *= cfg.depth_discount ** it.depth
            # Weighted Bayesian update: temper the log-likelihood by decay & depth.
            lv_true = w * math.log(a)
            lv_false = w * math.log((1.0 - a) / max(1, k - 1))
            for v in candidates:
                logp[v] += lv_true if v == it.value else lv_false
        m = max(logp.values())
        exps = {v: math.exp(lp - m) for v, lp in logp.items()}
        z = sum(exps.values())
        posterior = {v: exps[v] / z for v in candidates}
        ordered = sorted(posterior.items(), key=lambda kv: (-kv[1], kv[0]))
        map_value, top_p = ordered[0]
        second_p = ordered[1][1] if len(ordered) > 1 else 0.0
        result.posterior = posterior
        result.hypotheses = ordered[: max(2, cfg.max_hypotheses)]
        result.map_value = map_value
        result.evidence_ids = [it.evidence_id for it in items]
        result.independent_evidence_ids = list(accepted_ids)
        result.duplicate_evidence_ids = sorted(rejected.keys())
        result.root_count = len(accepted)
        result.confidence = top_p
        # Supporting independent evidence for the MAP value.
        support = [it for it in accepted if it.value == map_value]
        derived_only = bool(accepted) and all((it.depth > 0 or it.state == "inferred") for it in accepted)
        # Contested: a losing value still has non-trivial effective support.
        strong_other = [it for it in accepted if it.value != map_value and self._effective_accuracy(it, now) * self._decay_weight(it, now) >= 0.62]
        result.contested = bool(strong_other) and map_value != UNKNOWN_VALUE
        result.conflict_values = sorted({it.value for it in strong_other})
        # Status decisions use the uncalibrated posterior (decision probability).
        if map_value == UNKNOWN_VALUE:
            result.value = None
            result.status = EpistemicStatus.UNRESOLVED
            result.reason = "unknown_dominates"
        elif cfg.multi_hypothesis and (top_p < cfg.assert_threshold or (top_p - second_p) < cfg.min_margin):
            result.value = None
            result.status = EpistemicStatus.UNRESOLVED
            result.reason = "low_confidence_or_margin"
        elif derived_only and not (top_p >= cfg.confirm_threshold and len(support) >= 2):
            result.value = map_value
            result.status = EpistemicStatus.INFERRED
            result.reason = "derived_evidence_only"
        elif top_p >= cfg.confirm_threshold and len(support) >= 2:
            result.value = map_value
            result.status = EpistemicStatus.CONFIRMED_FACT
            result.reason = "independent_corroboration"
        else:
            result.value = map_value
            result.status = EpistemicStatus.OBSERVED
            result.reason = "single_or_uncorroborated"
        return result, accepted_ids, rejected, k

    # -- public queries ------------------------------------------------------
    def current(self, variable: str, now: int, cap: int = INF) -> BeliefResult:
        items = self._visible(variable, now, cap, include_superseded=False, include_expired=False)
        kind, subject = _parse_meta(variable)
        if not items:
            return BeliefResult(variable=variable, kind=kind, subject=subject, status=EpistemicStatus.UNRESOLVED, reason="no_visible_evidence")
        transitions = [it for it in items if it.is_transition]
        if transitions:
            t_last = max(it.event_time for it in transitions)
            episode = [it for it in items if it.event_time >= t_last]
        else:
            t_last = None
            episode = list(items)
        res, _, _, _ = self._posterior_over(episode, now, result_variable=variable)
        res.transition_time = t_last
        return res

    def initial(self, variable: str, now: int, cap: int = INF) -> BeliefResult:
        items = self._visible(variable, now, cap, include_superseded=True, include_expired=True)
        kind, subject = _parse_meta(variable)
        if not items:
            return BeliefResult(variable=variable, kind=kind, subject=subject, status=EpistemicStatus.UNRESOLVED, reason="no_visible_evidence")
        transitions = [it for it in items if it.is_transition]
        pool = transitions if transitions else items
        t0 = min(it.event_time for it in pool)
        episode = [it for it in pool if it.event_time == t0]
        res, _, _, _ = self._posterior_over(episode, min(now, t0), decay_now=t0, result_variable=variable)
        res.transition_time = t0
        res.reason = "initial:" + res.reason
        return res

    def previous(self, variable: str, now: int, cap: int = INF) -> BeliefResult:
        """Belief for the episode immediately before the latest transition."""
        items = self._visible(variable, now, cap, include_superseded=False, include_expired=False)
        transitions = sorted({it.event_time for it in items if it.is_transition})
        if len(transitions) < 2:
            return BeliefResult(variable=variable, kind=_parse_meta(variable)[0], subject=_parse_meta(variable)[1],
                                status=EpistemicStatus.UNRESOLVED, reason="no_previous_episode")
        prev_start = transitions[-2]
        cutoff = transitions[-1]
        episode = [it for it in items if prev_start <= it.event_time < cutoff]
        res, _, _, _ = self._posterior_over(episode, min(now, cutoff), decay_now=prev_start, result_variable=variable)
        res.transition_time = prev_start
        res.reason = "previous:" + res.reason
        return res

    def episodes(self, variable: str, now: int, cap: int = INF) -> list[BeliefResult]:
        items = self._visible(variable, now, cap, include_superseded=True, include_expired=True)
        if not items:
            return []
        kind, subject = _parse_meta(variable)
        times = sorted({it.event_time for it in items if it.is_transition})
        if not times:
            res, _, _, _ = self._posterior_over(items, now, result_variable=variable)
            return [res]
        out: list[BeliefResult] = []
        for i, t in enumerate(times):
            nxt = times[i + 1] if i + 1 < len(times) else INF
            episode = [it for it in items if t <= it.event_time < nxt]
            # non-transition statements in [t, nxt) are attached to this episode
            res, _, _, _ = self._posterior_over(episode, min(now, max(t, now if nxt == INF else nxt - 1)), decay_now=t, result_variable=variable)
            res.transition_time = t
            res.reason = "episode:" + res.reason
            out.append(res)
        return out

    # -- helpers used by scene graph / queries -------------------------------
    def active_variables(self, now: int, cap: int = INF, kinds: Iterable[str] | None = None) -> list[str]:
        want = set(kinds) if kinds else None
        out = []
        for v in self.items:
            kind, _ = _parse_meta(v)
            if want and kind not in want:
                continue
            out.append(v)
        return sorted(out)

    def snapshot(self, now: int, cap: int = INF) -> dict[str, Any]:
        beliefs = {}
        for v in sorted(self.items):
            res = self.current(v, now, cap)
            beliefs[v] = res.to_dict()
        return {
            "now_ms": now, "beliefs": beliefs, "revisions": list(self.revisions),
            "contradictions": list(self.contradictions), "retracted_ids": sorted(self.retracted_ids_at(now)),
            "sources": self.sources.to_dict(),
        }
