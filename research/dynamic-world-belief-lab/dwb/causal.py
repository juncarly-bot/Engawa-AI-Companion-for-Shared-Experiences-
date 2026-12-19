"""Causal candidate reasoning.

Key guarantees
--------------
* Temporal precedence (scene-graph ``before``) is never converted into a causal
  assertion.  Causal edges exist only as ``candidate`` / ``supported`` /
  ``refuted`` / ``unknown`` / ``stated_goal``; observations alone can never create
  a ``confirmed_fact`` causal relation.
* Evidence is deduplicated by source lineage before log-likelihood ratios are summed.
* Multiple causes (noisy-OR), indirect paths, common causes, counterevidence and
  necessary / sufficient condition evidence are tracked explicitly.  When evidence
  is insufficient the engine holds (``candidate`` / ``unknown``) and callers abstain.
"""
from __future__ import annotations

import hashlib
import math
from dataclasses import dataclass, field
from typing import Any, Iterable

from .calibration import clip_prob, logit, sigmoid
from .evidence import EvidenceGraph
from .schema import ObservationEvent
from .text import canonical_value, normalize

INF = 10 ** 18
CAUSAL_NEVER_CONFIRMED = True


def _cid(*parts: str) -> str:
    return "causal-" + hashlib.sha1("|".join(parts).encode("utf-8")).hexdigest()[:12]


@dataclass
class CausalConfig:
    assert_threshold: float = 0.72
    candidate_threshold: float = 0.35
    refute_threshold: float = 0.20
    prior_implicit: float = 0.12
    decay: bool = True
    half_life_ms: float = 600_000.0
    evidence_dedup: bool = True
    source_reliability: bool = True
    guard: bool = True          # if False, explicit mechanism/claim cues assert directly (ablation)
    mode: str = "bayes"         # "rule" for rule_graph variant

    @classmethod
    def for_variant(cls, variant: str) -> "CausalConfig":
        v = variant.lower()
        if v in ("bm25", "bm25_flat", "flat"):
            return cls(mode="rule", decay=False, evidence_dedup=False, source_reliability=False, guard=False)
        if v in ("rule", "rule_graph", "rules"):
            return cls(mode="rule", decay=False, half_life_ms=0.0, evidence_dedup=False, source_reliability=False, guard=False)
        if v == "bayes":
            return cls(mode="bayes", decay=False, half_life_ms=0.0, evidence_dedup=False, source_reliability=False)
        if v == "bayes_decay":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, evidence_dedup=False, source_reliability=False)
        if v == "multi_hypothesis":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, evidence_dedup=False, source_reliability=False)
        if v == "evidence_graph":
            return cls(mode="bayes", decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True)
        return cls(mode="bayes", decay=True, half_life_ms=600_000.0, evidence_dedup=True, source_reliability=True)


@dataclass
class CausalNode:
    id: str
    label: str
    time_ms: int | None = None
    event_id: str | None = None
    first_available_ms: int = 0
    mentions: int = 0

    def to_dict(self) -> dict[str, Any]:
        return {"id": self.id, "label": self.label, "time_ms": self.time_ms, "event_id": self.event_id,
                "first_available_ms": self.first_available_ms, "mentions": self.mentions}


@dataclass
class CausalContribution:
    evidence_id: str
    kind: str
    polarity: int          # +1 support, -1 refute/negative evidence
    llr: float
    available_ms: int
    root: str
    detail: dict[str, Any] = field(default_factory=dict)


@dataclass
class CausalEdge:
    cause_id: str
    effect_id: str
    contributions: list[CausalContribution] = field(default_factory=list)
    goal: bool = False
    goal_evidence_ids: list[str] = field(default_factory=list)
    necessary_claim_ids: list[str] = field(default_factory=list)
    sufficient_claim_ids: list[str] = field(default_factory=list)
    direct_claim: bool = False
    confounded_by: list[str] = field(default_factory=list)
    first_available_ms: int = 0

    @property
    def candidate_id(self) -> str:
        return _cid(self.cause_id, self.effect_id)


class CausalEngine:
    def __init__(self, graph: EvidenceGraph, config: CausalConfig, source_tracker: Any = None) -> None:
        self.graph = graph
        self.config = config
        self.sources = source_tracker
        self.nodes: dict[str, CausalNode] = {}
        self.edges: dict[tuple[str, str], CausalEdge] = {}
        self.goal_records: list[dict[str, Any]] = []
        self.event_to_edges: dict[str, list[tuple[str, str]]] = {}
        self._seq = 0

    # -- node registry -------------------------------------------------------
    def _resolve_node(self, *, event_id: str | None, label: str | None, time_ms: int | None = None,
                      available_ms: int = 0) -> CausalNode:
        if event_id:
            nid = "event:" + str(event_id)
            node = self.nodes.get(nid)
            if node is None:
                node = CausalNode(id=nid, label=canonical_value(label) or str(event_id), time_ms=time_ms,
                                  event_id=str(event_id), first_available_ms=available_ms)
                self.nodes[nid] = node
            if time_ms is not None and node.time_ms is None:
                node.time_ms = time_ms
            if label and (node.label == str(event_id) or not node.label):
                node.label = canonical_value(label)
            node.mentions += 1
            return node
        lab = canonical_value(label)
        nid = "concept:" + lab
        node = self.nodes.get(nid)
        if node is None:
            node = CausalNode(id=nid, label=lab, time_ms=time_ms, first_available_ms=available_ms, mentions=1)
            self.nodes[nid] = node
        else:
            node.mentions += 1
            if time_ms is not None and node.time_ms is None:
                node.time_ms = time_ms
        return node

    def _edge(self, cause: CausalNode, effect: CausalNode, available_ms: int) -> CausalEdge:
        key = (cause.id, effect.id)
        edge = self.edges.get(key)
        if edge is None:
            edge = CausalEdge(cause_id=cause.id, effect_id=effect.id, first_available_ms=available_ms)
            self.edges[key] = edge
        return edge

    def _add_contrib(self, edge: CausalEdge, ev: ObservationEvent, kind: str, polarity: int, llr: float,
                     detail: dict[str, Any] | None = None) -> None:
        node = self.graph.nodes.get(ev.event_id)
        root = sorted(node.roots)[0] if node and node.roots else f"evt:{ev.event_id}"
        edge.contributions.append(CausalContribution(
            evidence_id=ev.event_id, kind=kind, polarity=polarity, llr=float(llr), available_ms=ev.available_time,
            root=root, detail=detail or {},
        ))
        if ev.event_id not in self.event_to_edges:
            self.event_to_edges[ev.event_id] = []
        self.event_to_edges[ev.event_id].append((edge.cause_id, edge.effect_id))

    def _resolve_event_time(self, event_id: str | None, explicit_time: int | None) -> int | None:
        if explicit_time is not None:
            return int(explicit_time)
        if event_id:
            n = self.graph.nodes.get(str(event_id))
            if n is not None:
                return n.event_time
        return None

    # -- ingestion -----------------------------------------------------------
    def observe(self, ev: ObservationEvent) -> None:
        a = ev.attrs or {}
        et = ev.event_type
        if ev.state in ("retracted", "misrecognition"):
            return
        if et == "causal_goal":
            cause_label = canonical_value(a.get("cause") or a.get("reason") or "")
            effect_event_id = a.get("effect_event_id")
            effect_label = canonical_value(a.get("effect") or "")
            if not effect_label:
                if a.get("person") and a.get("place"):
                    effect_label = f"{a['person']}が{a['place']}へ向かった"
                else:
                    effect_label = ev.text or ev.event_id
            if not cause_label:
                return
            cause = self._resolve_node(event_id=a.get("cause_event_id"), label=cause_label,
                                       time_ms=a.get("cause_time_ms"), available_ms=ev.available_time)
            effect = self._resolve_node(event_id=effect_event_id, label=effect_label,
                                        time_ms=self._resolve_event_time(effect_event_id, a.get("effect_time_ms")),
                                        available_ms=ev.available_time)
            edge = self._edge(cause, effect, ev.available_time)
            edge.goal = True
            edge.goal_evidence_ids.append(ev.event_id)
            edge.direct_claim = True
            # Goal attribution is explicit testimony of the agent's reason; treated as its own feature.
            self._add_contrib(edge, ev, "goal", +1, 1.45, {"person": a.get("person"), "cause": cause_label})
            rec = {"goal_event_id": ev.event_id, "person": a.get("person"), "cause_id": cause.id, "cause": cause_label,
                   "effect_id": effect.id, "effect": effect_label, "available_ms": ev.available_time,
                   "media_ms": ev.media_ms, "text": ev.text}
            self.goal_records.append(rec)
            return
        if et == "causal_claim":
            cause_label = canonical_value(a.get("cause") or "")
            effect_label = canonical_value(a.get("effect") or "")
            cause_event_id = a.get("cause_event_id")
            effect_event_id = a.get("effect_event_id")
            if not cause_label and cause_event_id:
                n = self.graph.nodes.get(str(cause_event_id))
                cause_label = n.event_type if n else str(cause_event_id)
            if not effect_label and effect_event_id:
                n = self.graph.nodes.get(str(effect_event_id))
                effect_label = n.event_type if n else str(effect_event_id)
            if not cause_label or not effect_label:
                return
            cause = self._resolve_node(event_id=cause_event_id, label=cause_label,
                                       time_ms=self._resolve_event_time(cause_event_id, a.get("cause_time_ms")),
                                       available_ms=ev.available_time)
            effect = self._resolve_node(event_id=effect_event_id, label=effect_label,
                                        time_ms=self._resolve_event_time(effect_event_id, a.get("effect_time_ms")),
                                        available_ms=ev.available_time)
            edge = self._edge(cause, effect, ev.available_time)
            edge.direct_claim = True
            polarity = -1 if str(a.get("polarity", "support")).lower() in ("refute", "refutes", "oppose", "-1", "negative") else +1
            claim_type = str(a.get("claim_type") or a.get("kind") or "cause").lower()
            rel = self._source_reliability(ev)
            if claim_type == "mechanism":
                strength = 1.15
                kind = "mechanism"
            elif claim_type in ("sufficiency", "sufficient"):
                strength = 0.95
                kind = "sufficiency_claim"
                (edge.sufficient_claim_ids if polarity > 0 else edge.sufficient_claim_ids)  # tracked below
            elif claim_type in ("necessity", "necessary"):
                strength = 0.95
                kind = "necessity_claim"
            else:
                strength = 0.95 if not a.get("implicit") else 0.55
                kind = "claim_implicit" if a.get("implicit") or ev.source_type == "teacher" else "claim"
            # Signed LLR: reliability log-odds, discounted for implicit teacher/cue extraction.
            base_llr = logit(clip_prob(rel, 0.25, 0.95)) * strength
            llr = polarity * max(-2.2, min(2.2, base_llr))
            detail = {"reliability": round(rel, 4), "claim_type": claim_type, "polarity": polarity,
                      "implicit": bool(a.get("implicit") or ev.source_type == "teacher"), "text": ev.text[:160]}
            self._add_contrib(edge, ev, kind, polarity, llr, detail)
            if polarity > 0 and claim_type in ("necessity", "necessary"):
                edge.necessary_claim_ids.append(ev.event_id)
            if polarity > 0 and claim_type in ("sufficiency", "sufficient"):
                edge.sufficient_claim_ids.append(ev.event_id)
            return
        if et == "causal_evidence":
            cause_label = canonical_value(a.get("cause") or "")
            effect_label = canonical_value(a.get("effect") or "")
            cause_event_id = a.get("cause_event_id")
            effect_event_id = a.get("effect_event_id")
            if not cause_label or not effect_label:
                return
            cause = self._resolve_node(event_id=cause_event_id, label=cause_label,
                                       time_ms=self._resolve_event_time(cause_event_id, a.get("cause_time_ms")),
                                       available_ms=ev.available_time)
            effect = self._resolve_node(event_id=effect_event_id, label=effect_label,
                                        time_ms=self._resolve_event_time(effect_event_id, a.get("effect_time_ms")),
                                        available_ms=ev.available_time)
            edge = self._edge(cause, effect, ev.available_time)
            kind = str(a.get("kind") or "observation").lower()
            if kind == "covariation":
                n11 = float(a.get("n11", 0)); n10 = float(a.get("n10", 0)); n01 = float(a.get("n01", 0)); n00 = float(a.get("n00", 0))
                p1 = (n11 + 0.5) / (n11 + n10 + 1.0)
                p0 = (n01 + 0.5) / (n01 + n00 + 1.0)
                raw = math.log(p1 / p0)
                n = n11 + n10 + n01 + n00
                llr = max(-2.5, min(2.5, raw * (n / (n + 4.0))))
                self._add_contrib(edge, ev, "covariation", +1 if llr >= 0 else -1, llr,
                                  {"n11": n11, "n10": n10, "n01": n01, "n00": n00})
            elif kind in ("counterevidence", "cause_without_effect", "effect_without_cause"):
                blocked = bool(a.get("blocking") or a.get("blocked"))
                cause_present = a.get("cause_present")
                effect_present = a.get("effect_present")
                if kind == "cause_without_effect":
                    cause_present, effect_present = True, False
                elif kind == "effect_without_cause":
                    cause_present, effect_present = False, True
                if cause_present and not effect_present:
                    llr = -1.15 if not blocked else -0.10
                    detail = {"counterexample": "cause_without_effect", "blocking": blocked}
                    if not blocked:
                        edge.necessary_claim_ids = [x for x in edge.necessary_claim_ids]
                        # sufficiency is refuted by an unblocked cause-without-effect observation
                        self._add_contrib(edge, ev, "counter_sufficiency", -1, llr, detail)
                    else:
                        self._add_contrib(edge, ev, "counterevidence_blocked", +1, llr, detail)
                elif effect_present and not cause_present:
                    llr = -0.55
                    self._add_contrib(edge, ev, "counter_cause", -1, llr, {"counterexample": "effect_without_cause", "blocking": blocked})
                elif (not cause_present) and (not effect_present):
                    self._add_contrib(edge, ev, "absence", +1, 0.35, {"absence": "neither"})
                elif cause_present and effect_present:
                    self._add_contrib(edge, ev, "cooccurrence", +1, 0.65, {"cooccurrence": True})
            elif kind in ("absence",):
                self._add_contrib(edge, ev, "absence", +1, 0.35, dict(a))
            elif kind == "mechanism":
                rel = self._source_reliability(ev)
                llr = logit(clip_prob(rel, 0.25, 0.95)) * 1.15
                self._add_contrib(edge, ev, "mechanism", +1, max(-2.0, min(2.0, llr)), dict(a))
            elif kind in ("temporal", "precedence"):
                # Explicit temporal evidence must NOT create causal belief.
                self._add_contrib(edge, ev, "temporal_only", +1, 0.0, dict(a))
            else:
                rel = self._source_reliability(ev)
                llr = logit(clip_prob(rel, 0.25, 0.95)) * 0.8
                self._add_contrib(edge, ev, "claim", +1, llr, dict(a))

    def _source_reliability(self, ev: ObservationEvent) -> float:
        if not self.config.source_reliability or self.sources is None:
            return 0.80
        # Use the reliability known when the evidence became available (future penalties must not apply).
        return self.sources.reliability(ev.source, ev.source_type, ev.available_time)

    # -- posterior evaluation ------------------------------------------------
    def _evaluate_edge(self, edge: CausalEdge, now: int, cap: int, retracted: set[str]) -> dict[str, Any]:
        cfg = self.config
        cause = self.nodes[edge.cause_id]
        effect = self.nodes[edge.effect_id]
        active = []
        for c in edge.contributions:
            if c.available_ms > now or c.evidence_id in retracted:
                continue
            n = self.graph.nodes.get(c.evidence_id)
            if n is not None and n.event_time > cap:
                continue
            active.append(c)
        # lineange dedup: for each root take the strongest absolute non-zero contribution
        def weight(c: CausalContribution) -> float:
            w = abs(c.llr)
            if cfg.decay and cfg.half_life_ms > 0:
                age = max(0, now - c.available_ms)
                w *= 0.5 ** (age / cfg.half_life_ms)
            return w
        accepted: list[CausalContribution] = []
        rejected: list[CausalContribution] = []
        if cfg.evidence_dedup:
            scored = sorted(active, key=lambda c: (-weight(c), c.evidence_id, c.kind))
            used_roots: dict[str, str] = {}
            for c in scored:
                roots = self.graph.roots(c.evidence_id)
                overlaps = [used_roots[r] for r in roots if r in used_roots]
                if overlaps:
                    rejected.append(c)
                    continue
                accepted.append(c)
                for r in roots:
                    used_roots[r] = c.evidence_id
        else:
            accepted = sorted(active, key=lambda c: (c.evidence_id, c.kind))
        features: dict[str, float] = {}
        raw_features: dict[str, int] = {}
        if cfg.mode == "rule":
            # Label-propagating rule baseline: asserts on explicit supporting claim/mechanism/goal without
            # counterevidence handling, lineage dedup or calibrated priors.
            support = [c for c in active if c.llr > 0]
            refute = [c for c in active if c.llr < 0]
            if support and not refute:
                posterior = 0.85 if any(c.kind in ("mechanism", "claim", "goal") for c in support) else 0.6
                status = "stated_goal" if edge.goal and not any(c.kind in ("mechanism", "claim") for c in support) else "supported"
            elif support and refute:
                posterior = 0.55
                status = "candidate"
            elif refute:
                posterior = 0.2
                status = "refuted"
            else:
                posterior = cfg.prior_implicit
                status = "unknown"
            return self._pack(edge, cause, effect, posterior, status, active, accepted, rejected, features, raw_features, now)
        # Bayesian mode.  A stated goal is the agent's own reason attribution (not an inferred causal law),
        # so it starts from a moderate prior instead of the implicit-cue prior.
        prior_logit = logit(0.55) if edge.goal else logit(cfg.prior_implicit)
        temporal_ok = None
        temporal_violation = False
        if cause.time_ms is not None and effect.time_ms is not None:
            temporal_ok = cause.time_ms <= effect.time_ms
            temporal_violation = cause.time_ms > effect.time_ms
        llr_total = prior_logit
        per_kind: dict[str, float] = {}
        per_kind_count: dict[str, int] = {}
        for c in accepted:
            w = 1.0
            if cfg.decay and cfg.half_life_ms > 0:
                age = max(0, now - c.available_ms)
                w = 0.5 ** (age / cfg.half_life_ms)
            # Long cause->effect lag weakens claims/mechanisms (but not explicit counterevidence).
            if cfg.decay and cfg.half_life_ms > 0 and cause.time_ms is not None and effect.time_ms is not None and c.kind not in ("counter_sufficiency", "counter_cause", "absence", "cooccurrence"):
                lag = max(0, effect.time_ms - cause.time_ms)
                w *= 0.5 ** (lag / (4.0 * cfg.half_life_ms))
            contrib = c.llr * w
            # Diminishing returns per evidence kind (avoid stacking many weak cues of one kind).
            k = c.kind
            cap_count = {"mechanism": 2, "claim": 3, "claim_implicit": 2, "goal": 1, "covariation": 1}.get(k, 2)
            if per_kind_count.get(k, 0) >= cap_count and contrib > 0:
                continue
            per_kind[k] = per_kind.get(k, 0.0) + contrib
            per_kind_count[k] = per_kind_count.get(k, 0) + 1
            raw_features[k] = raw_features.get(k, 0) + 1
        for k, v in per_kind.items():
            features[k] = round(v, 4)
            llr_total += v
        # counter_sufficiency counts as negative evidence; rename for interpretability
        if temporal_violation:
            llr_total -= 3.0
            features["temporal_violation"] = -3.0
        elif temporal_ok:
            llr_total += 0.15
            features["temporal_ok"] = 0.15
        # Unblocked sufficiency counterexample also weakens general causal belief (already in counter_sufficiency).
        # Confounder discount is applied later in a second pass (see evaluate()).
        posterior = sigmoid(llr_total)
        has_support = any(c.llr > 0 and c.kind not in ("temporal_only",) for c in accepted)
        has_refute = any(c.llr < 0 for c in accepted)
        if temporal_violation or (has_refute and posterior < cfg.refute_threshold):
            status = "refuted"
        elif posterior >= cfg.assert_threshold and has_support and not temporal_violation:
            status = "supported"
        elif posterior >= cfg.candidate_threshold:
            status = "candidate"
        elif has_refute and posterior < cfg.candidate_threshold:
            status = "refuted" if posterior < cfg.refute_threshold else "unknown"
        else:
            status = "unknown"
        if edge.goal and status == "supported":
            status = "stated_goal"
        return self._pack(edge, cause, effect, posterior, status, active, accepted, rejected, features, raw_features, now)

    def _pack(self, edge: CausalEdge, cause: CausalNode, effect: CausalNode, posterior: float, status: str,
              active: list[CausalContribution], accepted: list[CausalContribution], rejected: list[CausalContribution],
              features: dict[str, float], raw_features: dict[str, int], now: int, confounded_by: list[str] | None = None,
              relation_type: str = "causal_candidate") -> dict[str, Any]:
        # necessity / sufficiency summaries
        kinds_neg = {c.kind for c in accepted if c.llr < 0}
        kinds_pos = {c.kind for c in accepted if c.llr > 0}
        necessary = "unknown"
        if "counter_cause" in kinds_neg:
            necessary = "refuted"
        elif edge.necessary_claim_ids and "effect_without_cause" not in kinds_neg:
            # explicit claim or supporting absences
            supporting_nec = [c for c in accepted if c.kind in ("necessity_claim", "absence")]
            necessary = "supported_candidate" if supporting_nec else "unknown"
        elif sum(1 for c in accepted if c.kind == "absence") >= 2:
            necessary = "supported_candidate"
        sufficient = "unknown"
        if "counter_sufficiency" in kinds_neg:
            sufficient = "refuted"
        elif edge.sufficient_claim_ids:
            supporting_suf = [c for c in accepted if c.kind in ("sufficiency_claim", "cooccurrence")]
            if supporting_suf and "counter_sufficiency" not in kinds_neg:
                sufficient = "supported_candidate"
        elif sum(1 for c in accepted if c.kind == "cooccurrence") >= 2:
            sufficient = "supported_candidate"
        evidence_ids = list(dict.fromkeys(c.evidence_id for c in active))
        return {
            "candidate_id": edge.candidate_id,
            "relation_type": relation_type,
            "cause_id": cause.id, "effect_id": effect.id,
            "cause_label": cause.label, "effect_label": effect.label,
            "cause_node": cause.id, "effect_node": effect.id,
            "cause_time": cause.time_ms, "effect_time": effect.time_ms,
            "evidence_ids": evidence_ids,
            "independent_evidence_ids": list(dict.fromkeys(c.evidence_id for c in accepted)),
            "duplicate_evidence_ids": list(dict.fromkeys(c.evidence_id for c in rejected)),
            "root_count": len({c.root for c in accepted}),
            "posterior": round(posterior, 6),
            "status": status,
            "features": features, "feature_counts": raw_features,
            "contributions": [{"evidence_id": c.evidence_id, "kind": c.kind, "polarity": c.polarity,
                               "llr": round(c.llr, 4), "root": c.root} for c in accepted],
            "goal": bool(edge.goal), "goal_evidence_ids": list(edge.goal_evidence_ids),
            "necessary": necessary, "sufficient": sufficient,
            "confounded_by": list(confounded_by or []),
            "first_available_ms": edge.first_available_ms,
            "available_ms": max([c.available_ms for c in active] or [edge.first_available_ms]),
            "never_confirmed_fact": CAUSAL_NEVER_CONFIRMED,
        }

    def evaluate(self, now: int, cap: int = INF, retracted: set[str] | None = None) -> dict[str, Any]:
        retracted = set(retracted or ())
        raw_edges = [self._evaluate_edge(e, now, cap, retracted) for e in self.edges.values()]
        # Second pass: confounder detection.  C -> A and C -> B supported/candidate, and A -> B exists:
        # mark A -> B as possibly confounded by C (discount its posterior).
        by_pair = {(e["cause_id"], e["effect_id"]): e for e in raw_edges}
        incoming: dict[str, list[dict[str, Any]]] = {}
        for e in raw_edges:
            if e["status"] in ("supported", "stated_goal", "candidate") and e["posterior"] >= 0.45:
                incoming.setdefault(e["effect_id"], []).append(e)
        for e in raw_edges:
            confounders: list[str] = []
            for a in incoming.get(e["cause_id"], []):
                c_id = a["cause_id"]
                c_to_b = by_pair.get((c_id, e["effect_id"]))
                if c_id == e["cause_id"] or c_id == e["effect_id"] or c_id == e["cause_id"]:
                    continue
                if c_to_b is not None and c_to_b["status"] in ("supported", "stated_goal", "candidate") and c_to_b["posterior"] >= 0.45:
                    confounders.append(c_id)
            if confounders:
                e["confounded_by"] = sorted(set(confounders))
                if self.config.mode != "rule" and self.config.guard and e["status"] in ("supported", "stated_goal"):
                    # A supported common cause explains both endpoints; discount the direct edge strongly enough
                    # that it is held as a candidate unless there is overwhelming direct evidence.
                    pen = 1.4 * min(2, len(confounders))
                    adjusted = sigmoid(logit(clip_prob(e["posterior"])) - pen)
                    e["posterior"] = round(adjusted, 6)
                    e["features"]["confounded_discount"] = round(-pen, 4)
                    if adjusted < self.config.assert_threshold and e["status"] == "supported":
                        e["status"] = "candidate"
        # Indirect paths (length 2..3) among edges with posterior >= 0.5.
        strong = [e for e in raw_edges if e["status"] in ("supported", "stated_goal", "candidate") and e["posterior"] >= 0.5]
        direct_pairs = {(e["cause_id"], e["effect_id"]) for e in raw_edges}
        adj: dict[str, list[dict[str, Any]]] = {}
        for e in strong:
            adj.setdefault(e["cause_id"], []).append(e)
        indirect: dict[tuple[str, str], dict[str, Any]] = {}
        for a_id in sorted(adj):
            # DFS up to depth 3
            stack: list[tuple[str, list[dict[str, Any]], set[str]]] = [(a_id, [], {a_id})]
            while stack:
                cur, path, visited = stack.pop()
                if path and cur != a_id and (a_id, cur) not in direct_pairs and 1 < len(path) <= 3:
                    key = (a_id, cur)
                    post = min(p["posterior"] for p in path) * (0.75 ** len(path)) * 1.0
                    if post >= 0.35:
                        if key not in indirect or post > indirect[key]["posterior"]:
                            indirect[key] = {
                                "candidate_id": _cid("indirect", a_id, cur), "relation_type": "indirect_causal_candidate",
                                "cause_id": a_id, "effect_id": cur, "cause_label": self.nodes[a_id].label, "effect_label": self.nodes[cur].label,
                                "cause_node": a_id, "effect_node": cur, "cause_time": self.nodes[a_id].time_ms, "effect_time": self.nodes[cur].time_ms,
                                "posterior": round(post, 6), "status": "candidate" if post < self.config.assert_threshold else "supported",
                                "path": [a_id] + [p["effect_id"] for p in path],
                                "evidence_ids": sorted({eid for p in path for eid in p["evidence_ids"]}),
                                "independent_evidence_ids": sorted({eid for p in path for eid in p["independent_evidence_ids"]}),
                                "duplicate_evidence_ids": [], "root_count": sum(p["root_count"] for p in path),
                                "features": {"indirect_chain": -len(path)}, "feature_counts": {"chain_len": len(path)},
                                "contributions": [], "goal": False, "goal_evidence_ids": [],
                                "necessary": "unknown", "sufficient": "unknown", "confounded_by": [],
                                "first_available_ms": max(p["first_available_ms"] for p in path), "available_ms": max(p["available_ms"] for p in path),
                                "never_confirmed_fact": True, "path_labels": [self.nodes[x].label for x in [a_id] + [p["effect_id"] for p in path]],
                            }
                if len(path) >= 3:
                    continue
                for edge in adj.get(cur, []):
                    nxt = edge["effect_id"]
                    if nxt in visited:
                        continue
                    stack.append((nxt, path + [edge], visited | {nxt}))
        # Common causes: a node with >=2 outgoing edges >= 0.45
        common: dict[str, list[list[str]]] = {}
        for c_id, outs in adj.items():
            effects = sorted({e["effect_id"] for e in outs if e["posterior"] >= 0.45})
            if len(effects) >= 2:
                common[c_id] = [[effects[i], effects[j]] for i in range(len(effects)) for j in range(i + 1, len(effects))]
        return {"now_ms": now, "edges": raw_edges, "indirect": sorted(indirect.values(), key=lambda x: (x["cause_id"], x["effect_id"])),
                "common_causes": common}

    # -- public helpers ------------------------------------------------------
    def asserted_edges(self, now: int, cap: int = INF, retracted: set[str] | None = None, *,
                       include_goals: bool = True, threshold: float | None = None) -> list[dict[str, Any]]:
        ev = self.evaluate(now, cap, retracted)
        thr = self.config.assert_threshold if threshold is None else threshold
        out = []
        for e in ev["edges"]:
            if e["posterior"] < thr:
                continue
            if e["status"] == "supported" or (include_goals and e["status"] == "stated_goal"):
                out.append(e)
        return out

    def edges_for_graph(self, now: int, cap: int = INF, retracted: set[str] | None = None) -> list[dict[str, Any]]:
        ev = self.evaluate(now, cap, retracted)
        out = []
        for e in ev["edges"]:
            if e["posterior"] < 0.25 and e["status"] != "refuted":
                continue
            item = dict(e)
            item.setdefault("available_ms", e.get("available_ms", now))
            out.append(item)
            if e["necessary"] == "refuted":
                n = dict(e); n["relation_type"] = "necessary_for"; n["status"] = "refuted"; out.append(n)
            if e["sufficient"] == "refuted":
                n = dict(e); n["relation_type"] = "sufficient_for"; n["status"] = "refuted"; out.append(n)
        for e in ev["indirect"]:
            out.append(dict(e))
        # confounded_by markers
        for e in ev["edges"]:
            for c in e["confounded_by"]:
                out.append({"candidate_id": _cid("conf", c, e["cause_id"], e["effect_id"]), "relation_type": "confounded_by",
                            "cause_id": c, "effect_id": e["effect_id"], "cause_node": c, "effect_node": e["effect_id"],
                            "posterior": 0.5, "status": "candidate", "evidence_ids": e["evidence_ids"], "available_ms": e["available_ms"],
                            "cause_label": self.nodes[c].label, "effect_label": self.nodes[e["effect_id"]].label,
                            "cause_time": self.nodes[c].time_ms, "effect_time": self.nodes[e["effect_id"]].time_ms})
        return out

    def to_dict(self, now: int, cap: int = INF, retracted: set[str] | None = None) -> dict[str, Any]:
        ev = self.evaluate(now, cap, retracted)
        return {"now_ms": now, "nodes": [n.to_dict() for n in sorted(self.nodes.values(), key=lambda n: n.id)],
                "edges": ev["edges"], "indirect": ev["indirect"], "common_causes": ev["common_causes"],
                "goal_records": self.goal_records}
