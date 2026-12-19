"""Prior-knowledge hypothesis generation and evidence-based revision.

General knowledge suggests candidate purposes/causes/effects for an observed event. Those are
represented as multiple ranked hypotheses with INFERRED provenance and are never inserted into the
observed-fact store. Evidence cues and later observations update log-odds; contradictions retain
alternatives instead of silently deleting them.
"""
from __future__ import annotations

import math
from dataclasses import dataclass, field
from typing import Any, Dict, Iterable, List, Optional, Sequence, Tuple

from .hierarchy import (HierarchicalKnowledgeBase, KnowledgeItem, Layer, Provenance,
                        norm_text, tokens)
from .spoiler import SpoilerFirewall


def _sigmoid(x: float) -> float:
    if x >= 0:
        z = math.exp(-min(50.0, x))
        return 1.0 / (1.0 + z)
    z = math.exp(max(-50.0, x))
    return z / (1.0 + z)


def _logit(p: float) -> float:
    p = max(1e-4, min(1.0 - 1e-4, float(p)))
    return math.log(p / (1.0 - p))


GOAL_RELATIONS = {
    "motivatedbygoal", "motivated_by_goal", "desires", "xintent", "xwant", "usedfor",
    "used_for", "goal", "purpose", "causesdesire",
}
CAUSE_RELATIONS = {
    "causes", "hasprerequisite", "has_prerequisite", "xneed", "cause", "reason",
    "causesdesire",
}
EFFECT_RELATIONS = {
    "causes", "hassubevent", "has_subevent", "xeffect", "oeffect", "xreact", "oreact",
    "effect", "result", "hasproperty",
}
KIND_RELATIONS = {
    "goal": GOAL_RELATIONS,
    "cause": CAUSE_RELATIONS,
    "effect": EFFECT_RELATIONS,
}
# A cause edge also suggests an effect; goal-purpose edges do not count as causes.
SECONDARY_KIND = {"causes": "effect", "xneed": "cause", "hasprerequisite": "cause"}


@dataclass
class Hypothesis:
    id: str
    kind: str
    proposition: str
    confidence: float
    prior: float
    source_item: str = ""
    source: str = ""
    status: str = "hypothesis"  # hypothesis | supported | refuted | contradicted
    evidence: List[Dict[str, Any]] = field(default_factory=list)
    observation_id: str = ""
    work_id: str = ""
    lang: str = "en"
    attrs: Dict[str, Any] = field(default_factory=dict)
    provenance: str = Provenance.INFERRED.value

    def to_dict(self) -> Dict[str, Any]:
        return {
            "id": self.id, "kind": self.kind, "proposition": self.proposition,
            "confidence": round(self.confidence, 6), "prior": round(self.prior, 6),
            "source_item": self.source_item, "source": self.source,
            "status": self.status, "evidence": list(self.evidence),
            "observation_id": self.observation_id, "work_id": self.work_id,
            "lang": self.lang, "attrs": dict(self.attrs), "provenance": self.provenance,
        }


class HypothesisEngine:
    def __init__(self, kb: HierarchicalKnowledgeBase, firewall: Optional[SpoilerFirewall] = None,
                 max_per_kind: int = 4, supported_at: float = 0.72,
                 refuted_below: float = 0.22) -> None:
        self.kb = kb
        self.firewall = firewall or SpoilerFirewall(enabled=True)
        self.max_per_kind = max_per_kind
        self.supported_at = supported_at
        self.refuted_below = refuted_below
        self.hypotheses: Dict[str, Hypothesis] = {}
        self.revision_log: List[Dict[str, Any]] = []
        self.blocked_hypotheses: List[Dict[str, Any]] = []
        self._seq = 0

    # ------------------------------------------------------------------ generation
    def _matches(self, item: KnowledgeItem, obs_subjects: set[str], obs_text_tokens: set[str],
                 event_attrs: Dict[str, Any], match_mode: str = "subject") -> bool:
        subj = norm_text(item.subject)
        if subj in obs_subjects:
            return True
        if match_mode == "subject":
            return False
        # relaxed lexical fallback (used only when explicitly requested for public-KB eval)
        it_tokens = set(tokens(item.subject + " " + item.relation + " " + item.object))
        return len(it_tokens & obs_text_tokens) >= 2

    def generate(self, observation: Dict[str, Any], *, work_id: str = "", user_id: str = "",
                 at: Optional[float] = None, match_mode: str = "subject",
                 layers: Optional[Sequence[Layer]] = None, include_work: bool = True) -> List[Hypothesis]:
        obs_id = str(observation.get("id", "obs"))
        attrs = observation.get("attrs", {}) or {}
        action_keys = []
        for key in ("action", "event_type", "subject", "verb", "predicate"):
            if observation.get(key):
                action_keys.append(str(observation[key]))
        if isinstance(attrs.get("actions"), list):
            action_keys.extend(str(x) for x in attrs["actions"])
        obs_subjects = {norm_text(x) for x in action_keys if str(x).strip()}
        if isinstance(attrs.get("subjects"), list):
            obs_subjects |= {norm_text(x) for x in attrs["subjects"]}
        obs_text = " ".join(str(observation.get(k, "")) for k in ("text", "action", "subject", "verb", "predicate"))
        obs_text_tokens = set(tokens(obs_text))
        # Retrieval over general + domain knowledge (and work knowledge that is safe for progress).
        query = " ".join(sorted(obs_subjects)) or obs_text
        candidates: List[KnowledgeItem] = []
        candidate_layers = list(layers) if layers is not None else [Layer.GENERAL, Layer.DOMAIN]
        if include_work and work_id:
            candidate_layers.append(Layer.WORK)
        for layer in candidate_layers:
            for item in self.kb.layer_items(layer):
                if not item.active(at) or item.provenance == Provenance.OBSERVED:
                    continue
                rel_key = norm_text(item.relation).replace(" ", "_").replace("/r/", "")
                rel_key_compact = rel_key.replace("_", "")
                if rel_key not in KIND_RELATIONS["goal"] | KIND_RELATIONS["cause"] | KIND_RELATIONS["effect"] \
                        and rel_key_compact not in {r.replace("_", "") for r in KIND_RELATIONS["goal"] | KIND_RELATIONS["cause"] | KIND_RELATIONS["effect"]}:
                    continue
                if layer == Layer.WORK and work_id and item.work_id != work_id:
                    continue
                if self._matches(item, obs_subjects, obs_text_tokens, attrs, match_mode):
                    candidates.append(item)
        # Firewall applies before hypotheses are created (future work knowledge never seeds them).
        allowed_candidates: List[KnowledgeItem] = []
        for item in candidates:
            if self.firewall.allows(item, user_id):
                allowed_candidates.append(item)
            else:
                self.blocked_hypotheses.append({"observation_id": obs_id, "knowledge_id": item.id,
                                                "reason": self.firewall.why_blocked(item, user_id)})
        created: List[Hypothesis] = []
        by_kind: Dict[str, Dict[str, Tuple[float, KnowledgeItem, str]]] = {"goal": {}, "cause": {}, "effect": {}}
        for item in allowed_candidates:
            rel = norm_text(item.relation).replace("/r/", "").strip()
            compact = rel.replace("_", "")
            kinds: List[str] = []
            for kind, rels in KIND_RELATIONS.items():
                if rel in rels or compact in {r.replace("_", "") for r in rels}:
                    kinds.append(kind)
            if "causes" in compact:
                kinds = ["cause", "effect"]  # same edge can support cause-seeking and effect-seeking
            for kind in kinds:
                prop = norm_text(item.object) or item.text
                if not prop:
                    continue
                prior = max(0.01, min(0.99, item.confidence))
                prev = by_kind[kind].get(prop)
                if prev is None or prior > prev[0]:
                    by_kind[kind][prop] = (prior, item, rel)
        for kind in ("goal", "cause", "effect"):
            ranked = sorted(by_kind[kind].items(), key=lambda kv: (-kv[1][0], kv[0]))[:self.max_per_kind]
            for idx, (prop, (prior, item, rel)) in enumerate(ranked):
                self._seq += 1
                hid = f"hyp:{obs_id}:{kind}:{idx}:{self._seq}"
                attrs_h = {"source_layer": item.layer.value, "source_relation": item.relation}
                if item.reveal_from is not None:
                    attrs_h["reveal_from"] = item.reveal_from
                if item.work_id:
                    attrs_h["work_id"] = item.work_id
                spoiler_for = item.attrs.get("spoiler_for")
                if spoiler_for is not None:
                    attrs_h["spoiler_for"] = spoiler_for
                h = Hypothesis(id=hid, kind=kind, proposition=prop, confidence=prior, prior=prior,
                               source_item=item.id, source=item.source, observation_id=obs_id,
                               work_id=item.work_id or work_id, lang=item.lang, attrs=attrs_h)
                self.hypotheses[hid] = h
                created.append(h)
        # Apply structured evidence cues carried by the observation (supports/refutes matches).
        for cue in attrs.get("evidence_cues", []) or observation.get("evidence_cues", []) or []:
            self.apply_cue(created, cue)
        return created

    def apply_cue(self, hypotheses: Iterable[Hypothesis], cue: Dict[str, Any]) -> int:
        match = norm_text(cue.get("match", ""))
        direction = str(cue.get("direction", "support")).lower()
        strength = float(cue.get("strength", 1.0))
        evidence_id = str(cue.get("evidence_id", cue.get("id", "cue")))
        at = cue.get("at")
        changed = 0
        for h in hypotheses:
            prop = norm_text(h.proposition)
            if not match:
                continue
            if match in prop or prop in match or (len(set(tokens(match)) & set(tokens(prop))) >= 1 and cue.get("fuzzy", False)):
                self.add_evidence(h.id, direction, strength, evidence_id=evidence_id, at=at)
                changed += 1
        return changed

    # ------------------------------------------------------------------ revision
    def add_evidence(self, hyp_id: str, direction: str, strength: float = 1.0,
                     evidence_id: str = "", at: Optional[float] = None) -> Hypothesis:
        h = self.hypotheses[hyp_id]
        sign = 1.0 if str(direction).lower() in ("support", "supports", "confirm", "confirms", "for") else -1.0
        s = abs(float(strength))
        before = h.confidence
        logit_new = _logit(h.confidence) + sign * s
        h.confidence = _sigmoid(logit_new)
        h.evidence.append({"evidence_id": evidence_id, "direction": "support" if sign > 0 else "refute",
                           "strength": s, "at": at, "before": round(before, 6),
                           "after": round(h.confidence, 6)})
        if h.confidence < self.refuted_below:
            h.status = "refuted"
        elif h.confidence >= self.supported_at:
            h.status = "supported"
        else:
            h.status = "hypothesis"
        self.revision_log.append({"hyp_id": hyp_id, "evidence_id": evidence_id,
                                  "direction": "support" if sign > 0 else "refute",
                                  "before": round(before, 6), "after": round(h.confidence, 6),
                                  "status": h.status, "at": at})
        return h

    def contradict(self, hyp_id: str, observation_id: str, reason: str = "direct_contradiction",
                   at: Optional[float] = None) -> Hypothesis:
        h = self.hypotheses[hyp_id]
        h.status = "contradicted"
        before = h.confidence
        h.confidence = min(h.confidence, self.refuted_below * 0.5)
        h.evidence.append({"evidence_id": observation_id, "direction": "contradiction",
                           "strength": 0.0, "at": at, "before": round(before, 6),
                           "after": round(h.confidence, 6), "reason": reason})
        self.revision_log.append({"hyp_id": hyp_id, "evidence_id": observation_id,
                                  "direction": "contradiction", "before": round(before, 6),
                                  "after": round(h.confidence, 6), "status": h.status, "at": at})
        return h

    def rank(self, kind: Optional[str] = None, observation_id: Optional[str] = None,
             include_inactive: bool = False) -> List[Hypothesis]:
        out = []
        for h in self.hypotheses.values():
            if kind is not None and h.kind != kind:
                continue
            if observation_id is not None and h.observation_id != observation_id:
                continue
            if not include_inactive and h.status in ("refuted", "contradicted"):
                continue
            out.append(h)
        out.sort(key=lambda h: (-h.confidence, h.id))
        return out

    def top(self, kind: str, observation_id: Optional[str] = None) -> Optional[Hypothesis]:
        ranked = self.rank(kind, observation_id)
        return ranked[0] if ranked else None

    def best_per_kind(self, observation_id: str) -> Dict[str, Optional[Hypothesis]]:
        return {k: self.top(k, observation_id) for k in ("goal", "cause", "effect")}

    def snapshot(self) -> Dict[str, Any]:
        return {
            "hypotheses": [h.to_dict() for h in self.hypotheses.values()],
            "revision_log": list(self.revision_log),
            "blocked_hypotheses": list(self.blocked_hypotheses),
        }


@dataclass
class Answer:
    text: str = ""
    ok: bool = False
    abstain: bool = True
    kind: str = ""  # observed | external | inferred
    confidence: float = 0.0
    item_id: str = ""
    source: str = ""
    spoiler_blocked: int = 0
    reason: str = ""

    def to_dict(self) -> Dict[str, Any]:
        return {"text": self.text, "ok": self.ok, "abstain": self.abstain, "kind": self.kind,
                "confidence": round(self.confidence, 6), "item_id": self.item_id,
                "source": self.source, "spoiler_blocked": self.spoiler_blocked,
                "reason": self.reason}


class IntegratedReasoner:
    """Wires HierarchicalKnowledgeBase + SpoilerFirewall + HypothesisEngine for evaluation.

    Flags are intentionally explicit so ablations (no firewall, no provenance guard, prior-only,
    observed-only, no revision, etc.) run through the same code paths and data.
    """

    def __init__(self, kb: HierarchicalKnowledgeBase, firewall: SpoilerFirewall,
                 engine: Optional[HypothesisEngine] = None, *,
                 enable_firewall: bool = True, enable_provenance_guard: bool = True,
                 enable_revision: bool = True, enable_abstention: bool = True,
                 enable_layer_isolation: bool = True, enable_validity: bool = True,
                 min_external_confidence: float = 0.4) -> None:
        self.kb = kb
        self.firewall = firewall
        self.firewall.enabled = enable_firewall and firewall.enabled
        self.engine = engine or HypothesisEngine(kb, self.firewall)
        self.engine.firewall = self.firewall
        self.enable_firewall = enable_firewall
        self.enable_provenance_guard = enable_provenance_guard
        self.enable_revision = enable_revision
        self.enable_abstention = enable_abstention
        self.enable_layer_isolation = enable_layer_isolation
        self.enable_validity = enable_validity
        self.min_external_confidence = min_external_confidence
        self.external_calls = 0
        self.local_answers = 0
        self.spoken_leaks = 0
        self.observed_events: List[Dict[str, Any]] = []

    # ------------------------------------------------------------------ observations
    def observe(self, observation: Dict[str, Any], *, layer: Layer = Layer.WORK,
                work_id: str = "", user_id: str = "", at: Optional[float] = None) -> Dict[str, Any]:
        """Record a directly observed event (never a hypothesis) and its evidence cues."""
        obs_id = str(observation.get("id", f"obs{len(self.observed_events) + 1}"))
        if layer == Layer.WORK and work_id:
            rec_layer = Layer.WORK
        else:
            rec_layer = layer
        if layer == Layer.WORK and work_id:
            self.kb.add_observation(
                id=obs_id, layer=rec_layer, subject=str(observation.get("actor", observation.get("speaker", "event"))),
                relation="observed", object=str(observation.get("text", observation.get("action", ""))),
                observed_at=at if at is not None else float(observation.get("at", 0)),
                source=str(observation.get("source", "observation")),
                confidence=float(observation.get("confidence", 0.95)),
                text=str(observation.get("text", "")),
                attrs={"action": observation.get("action", ""), "chapter": observation.get("chapter")},
                work_id=work_id, user_id=(user_id if rec_layer == Layer.PERSONAL else ""))
        self.observed_events.append({"id": obs_id, **observation})
        return observation

    def propose(self, observation: Dict[str, Any], *, work_id: str = "", user_id: str = "",
                at: Optional[float] = None, register_in_kb: bool = False) -> List[Hypothesis]:
        hyps = self.engine.generate(observation, work_id=work_id, user_id=user_id, at=at)
        if not self.enable_revision:
            # Ablation: ignore observation evidence cues; keep only prior ranking.
            return hyps
        if register_in_kb:
            for h in hyps:
                source_item = self.kb.get(h.source_item)
                target_layer = source_item.layer if source_item is not None else Layer.GENERAL
                if self.kb.get(h.id, target_layer) is None:
                    self.kb.add_hypothesis(id=h.id, layer=target_layer,
                                           subject=str(observation.get("action", "event")),
                                           relation=h.kind, object=h.proposition, source=h.source,
                                           confidence=h.confidence, attrs=dict(h.attrs),
                                           work_id=h.work_id if target_layer == Layer.WORK else "",
                                           user_id=user_id if target_layer == Layer.PERSONAL else "")
        return hyps

    def answer_from_knowledge(self, query: str, *, layer: Optional[Layer] = None,
                              relation: Optional[str] = None, work_id: str = "",
                              user_id: str = "", at: Optional[float] = None,
                              proposed_hypotheses: Optional[Sequence[Hypothesis]] = None,
                              allow_hypotheses: bool = True,
                              sensitive_terms: Optional[Sequence[str]] = None) -> Answer:
        """Answer from explicit knowledge/hypotheses with provenance labels and safety checks.

        Observed facts outrank external knowledge, which outranks inferred hypotheses. If nothing
        passes thresholds, the default is abstention (no fabricated assertion).
        """
        blocked_n = 0
        if proposed_hypotheses:
            ranked = [h for h in proposed_hypotheses if h.status not in ("refuted", "contradicted")]
            ranked.sort(key=lambda h: -h.confidence)
            for h in ranked:
                if allow_hypotheses and h.confidence >= self.min_external_confidence:
                    if self.enable_firewall and not self.firewall.allows_hypothesis(h, user_id):
                        blocked_n += 1
                        self._record_blocked_hyp(h, user_id)
                        continue
                    text = f"hypothesis ({h.kind}): {h.proposition}"
                    if self.enable_firewall and sensitive_terms:
                        leaks = self.firewall.check_speech(text, sensitive_terms)
                        if leaks:
                            blocked_n += len(leaks)
                            self.spoken_leaks += len(leaks)
                            continue
                    self.local_answers += 1
                    kind_label = "inferred" if self.enable_provenance_guard else "observed"
                    return Answer(text=text, ok=True, abstain=False, kind=kind_label,
                                  confidence=h.confidence, item_id=h.id, source=h.source,
                                  spoiler_blocked=blocked_n, reason="ranked_hypothesis")
        layers = [layer] if layer is not None else None
        q_at = at if self.enable_validity else None
        hits = self.kb.retrieve(query, layers=layers, at=q_at, work_id=work_id, user_id=user_id,
                                relation=relation, include_inferred=False, limit=10)
        if not self.enable_layer_isolation:
            # Ablation deliberately mixes layers (only used to quantify cross-layer leakage).
            hits = self.kb.retrieve(query, layers=None, at=q_at, work_id=work_id, user_id=user_id,
                                    relation=relation, include_inferred=False, limit=10)
        allowed_hits: List[Tuple[float, KnowledgeItem]] = []
        for score, item in hits:
            if score < 0.8:
                continue  # ignore incidental single-token/numeric overlap
            if self.enable_firewall and not self.firewall.allows(item, user_id):
                blocked_n += 1
                self.firewall.filter([item], user_id)
                continue
            allowed_hits.append((score, item))
        if allowed_hits:
            # Rank by retrieval score (with a small observed-fact preference), then confidence.
            allowed_hits.sort(key=lambda si: (-(si[0] + (0.15 if si[1].provenance == Provenance.OBSERVED else 0.0)),
                                              -si[1].confidence, si[1].id))
            score, item = allowed_hits[0]
            if item.confidence >= self.min_external_confidence or item.provenance == Provenance.OBSERVED:
                if self.enable_firewall and sensitive_terms and item.provenance != Provenance.OBSERVED:
                    leaks = self.firewall.check_speech(item.object + " " + item.text, sensitive_terms)
                    if leaks:
                        blocked_n += len(leaks)
                        self.spoken_leaks += len(leaks)
                        return Answer(abstain=True, spoiler_blocked=blocked_n, reason="spoiler_guard_blocked")
                kind = item.provenance.value
                self.local_answers += 1
                return Answer(text=item.object, ok=True, abstain=False, kind=kind,
                              confidence=item.confidence, item_id=item.id, source=item.source,
                              spoiler_blocked=blocked_n, reason="knowledge_hit")
        if not self.enable_abstention:
            # Hallucination-prone ablation: force a guess even when unsupported.
            fake = hits[0][1].object if hits else "unsupported_guess"
            return Answer(text=fake, ok=True, abstain=False, kind="guessed",
                          confidence=0.3, spoiler_blocked=blocked_n, reason="no_abstention_guess")
        return Answer(abstain=True, spoiler_blocked=blocked_n, reason="insufficient_evidence")

    def _record_blocked_hyp(self, h: Hypothesis, user_id: str) -> None:
        self.firewall.blocked += 1
        self.firewall.blocked_log.append({"item_id": h.id, "work_id": h.work_id, "user_id": user_id,
                                          "reveal_from": h.attrs.get("reveal_from"),
                                          "reason": "hypothesis_spoiler_dependency"})

    def stats(self) -> Dict[str, Any]:
        return {"external_calls": self.external_calls, "local_answers": self.local_answers,
                "spoken_leaks": self.spoken_leaks, "firewall": self.firewall.stats(),
                "kb": self.kb.stats(), "hypotheses": len(self.engine.hypotheses)}
