"""WorldModelEngine: integrates scene graph, belief revision, causal candidates,
predictions / foreshadowing, deliberation and calibrated confidence.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Iterable
import json

from .belief import BeliefConfig, BeliefResult, BeliefStore, INF, var_emotion, var_location, var_member_of, var_possession, var_relation, var_topic
from .calibration import Calibrator
from .causal import CausalConfig, CausalEngine
from .deliberation import DeliberationEngine
from .evidence import EvidenceGraph
from .extract import extract_causal_candidates
from .foresight import ForesightStore
from .prediction import ForecastEngine, ForecastResult, PredictionConfig, PredictionLedger
from .scene_graph import SceneGraph
from .schema import EpistemicStatus, ObservationEvent, event_from_dict, from_narrative_event, from_stage7_event, validate_event_dict
from .text import canonical_value

KNOWN_VARIANTS = [
    "bm25", "rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph",
    "contradiction", "calibrated", "full",
]


@dataclass
class Answer:
    text: str | None
    value: Any
    confidence: float
    raw_confidence: float
    status: str
    abstained: bool
    evidence_ids: list[str] = field(default_factory=list)
    query_kind: str = ""
    distribution: dict[str, float] = field(default_factory=dict)
    details: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "text": self.text, "value": self.value, "confidence": round(self.confidence, 6),
            "raw_confidence": round(self.raw_confidence, 6), "status": self.status, "abstained": self.abstained,
            "evidence_ids": list(self.evidence_ids), "query_kind": self.query_kind,
            "distribution": {k: round(v, 6) for k, v in self.distribution.items()}, "details": self.details,
        }


class WorldModelEngine:
    def __init__(
        self, variant: str = "full", *, belief_config: BeliefConfig | None = None,
        causal_config: CausalConfig | None = None, prediction_config: PredictionConfig | None = None,
        auto_extract_origins: Iterable[str] | None = None, auto_extract: bool = False,
    ) -> None:
        self.variant = variant.lower()
        self.auto_extract_origins = set(auto_extract_origins or ())
        self.auto_extract = auto_extract
        self.belief_config = belief_config or BeliefConfig.for_variant(self.variant)
        self.causal_config = causal_config or CausalConfig.for_variant(self.variant)
        self.prediction_config = prediction_config or PredictionConfig.for_variant(self.variant)
        if self.variant == "full_without_causal_guard":
            self.causal_config.guard = False
        self.graph = EvidenceGraph()
        self.scene = SceneGraph()
        self.beliefs = BeliefStore(self.belief_config, self.graph)
        self.causal = CausalEngine(self.graph, self.causal_config, self.beliefs.sources)
        self.ledger = PredictionLedger(self.graph)
        self.forecast_engine = ForecastEngine(self.graph, self.prediction_config, self.ledger, self.beliefs.sources)
        self.foresight = ForesightStore()
        structured = self.variant not in ("bm25", "bm25_flat", "flat")
        self.structured_retrieval = structured
        self.deliberation = DeliberationEngine(
            structured_related=structured,
            error_memory=self.prediction_config.error_memory,
        )
        self.events: dict[str, ObservationEvent] = {}
        self.all_events: dict[str, ObservationEvent] = {}
        self.emitted: list[dict[str, Any]] = []
        self.use_calibration = self.variant in ("calibrated", "full", "full_without_causal_guard")
        self.calibrators: dict[str, Calibrator] = {k: Calibrator() for k in ("state", "causal", "prediction")}

    # -- calibration ---------------------------------------------------------
    def set_calibrators(self, state: Calibrator | None = None, causal: Calibrator | None = None,
                        prediction: Calibrator | None = None) -> None:
        if state is not None:
            self.calibrators["state"] = state
        if causal is not None:
            self.calibrators["causal"] = causal
        if prediction is not None:
            self.calibrators["prediction"] = prediction
            self.forecast_engine.calibrator = prediction if self.use_calibration else None

    def calibrate(self, kind: str, raw: float) -> float:
        if not self.use_calibration or kind not in self.calibrators:
            return max(0.0, min(1.0, raw))
        return self.calibrators[kind].apply(raw)

    # -- ingestion -----------------------------------------------------------
    def _preprocess(self, ev: ObservationEvent) -> None:
        a = ev.attrs
        et = ev.event_type
        if et == "foreshadow_hint" and not a.get("hint"):
            a["hint"] = ev.text or ev.event_id
        elif et == "prediction" and not (a.get("proposition") or a.get("prediction")):
            a["proposition"] = ev.text or ev.event_id
            a.setdefault("predictor", a.get("person") or "unknown")
            a.setdefault("probability", 0.5 + 0.5 * ev.confidence * 0.6)
        elif et == "issue" and not a.get("issue"):
            a["issue"] = ev.text or ev.event_id
        elif et == "payoff":
            if not a.get("outcome"):
                a["outcome"] = ev.text or ""
            if not a.get("hint"):
                # try Japanese/English "X の正体は Y" style; otherwise use attrs or whole text
                a["hint"] = a.get("hint_text") or a.get("subject") or ""
        elif et == "resolution":
            if not a.get("resolution"):
                a["resolution"] = ev.text or ""
            if not a.get("resolves") and not a.get("issue"):
                a["resolves"] = a.get("issue_text") or ""
        elif et == "causal_claim" and not (a.get("cause") and a.get("effect")):
            cues = extract_causal_candidates(ev.text)
            if cues:
                a["cause"] = cues[0]["cause"]; a["effect"] = cues[0]["effect"]
                a["claim_type"] = a.get("claim_type") or cues[0]["claim_type"]
                a["polarity"] = a.get("polarity") or cues[0]["polarity"]
                a["implicit"] = True if "implicit" not in a else a["implicit"]
                a["cue_pattern"] = cues[0]["cue_pattern"]

    def ingest(self, event: ObservationEvent | dict[str, Any]) -> list[dict[str, Any]]:
        if isinstance(event, dict):
            if "event_type" not in event and "attributes" in event:
                ev = from_narrative_event(event)
            else:
                errs = validate_event_dict(event)
                if errs:
                    raise ValueError(f"invalid event {event.get('event_id')}: {errs}")
                ev = event_from_dict(event)
        else:
            ev = event
        if ev.event_id in self.all_events:
            return []
        self._preprocess(ev)
        emitted: list[dict[str, Any]] = []
        gnode = self.graph.add(ev)
        self.events[ev.event_id] = ev
        self.all_events[ev.event_id] = ev
        self.scene.register_event(ev)
        out = self.beliefs.observe(ev, gnode)
        emitted.extend(out)
        self.causal.observe(ev)
        emitted.extend(self.ledger.observe(ev))
        emitted.extend(self.foresight.observe(ev))
        emitted.extend(self.forecast_engine.observe(ev))
        # Unstructured causal cue extraction (long-video events by default): each cue is a derived
        # pseudo-observation that shares the parent event's lineage root.
        do_extract = (ev.origin in self.auto_extract_origins) or self.auto_extract
        if do_extract and ev.state not in ("retracted", "misrecognition") and ev.event_type not in (
            "causal_claim", "causal_goal", "causal_evidence", "foreshadow_hint", "payoff", "prediction",
            "prediction_evidence", "issue", "resolution", "retraction",
        ):
            cues = extract_causal_candidates(ev.text)
            for i, cue in enumerate(cues[:1]):
                pid = f"{ev.event_id}~cue{i}"
                if pid in self.all_events:
                    continue
                pseudo = ObservationEvent(
                    event_id=pid, event_type="causal_claim", text=ev.text, media_ms=ev.media_ms,
                    available_ms=ev.available_time, source=ev.source, source_type=ev.source_type,
                    confidence=min(0.75, ev.confidence), state="inferred",
                    attrs={"cause": cue["cause"], "effect": cue["effect"], "claim_type": cue["claim_type"],
                           "polarity": cue["polarity"], "implicit": True, "cue_pattern": cue["cue_pattern"]},
                    derived_from=[ev.event_id], origin=(ev.origin or "") + "~cue",
                )
                pnode = self.graph.add(pseudo)
                self.all_events[pid] = pseudo
                self.causal.observe(pseudo)
                emitted.append({"type": "implicit_causal_cue", "event_id": pid, "parent_event_id": ev.event_id,
                                "cause": cue["cause"], "effect": cue["effect"], "pattern": cue["cue_pattern"]})
        self.emitted.extend(emitted)
        return emitted

    def ingest_all(self, events: Iterable[ObservationEvent | dict[str, Any]], *, now: int | None = None,
                   cap: int | None = None) -> None:
        evs: list[ObservationEvent] = []
        for e in events:
            if isinstance(e, ObservationEvent):
                ev = e
            elif "event_type" not in e and "attributes" in e:
                ev = from_narrative_event(e)
            else:
                ev = event_from_dict(e)
            if now is not None and ev.available_time > now:
                continue
            if cap is not None and ev.media_ms > cap:
                continue
            evs.append(ev)
        evs.sort(key=lambda e: e.key())
        for ev in evs:
            self.ingest(ev)

    # -- time-filtered accessors ---------------------------------------------
    def _visibility(self, now: int, cap: int = INF) -> tuple[set[str], set[str]]:
        visible = {eid for eid, ev in self.all_events.items() if ev.available_time <= now and ev.media_ms <= cap}
        return visible, visible

    def retracted(self, now: int | None = None) -> set[str]:
        if now is None:
            return set(self.beliefs.retracted_ids)
        return self.beliefs.retracted_ids_at(now)

    def current_belief(self, variable: str, now: int, cap: int = INF) -> BeliefResult:
        if variable not in self.beliefs.items:
            return BeliefResult(variable=variable, kind=variable.partition(":")[0], subject=variable.partition(":")[2],
                                status=EpistemicStatus.UNRESOLVED, reason="unknown_variable")
        return self.beliefs.current(variable, now, cap)

    def location(self, person: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_location(canonical_value(person)), now, cap)

    def owner(self, obj: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_possession(canonical_value(obj)), now, cap)

    def emotion(self, person: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_emotion(canonical_value(person)), now, cap)

    def relation(self, a: str, b: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_relation(canonical_value(a), canonical_value(b)), now, cap)

    def member_of(self, person: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_member_of(canonical_value(person)), now, cap)

    def topic(self, topic: str, now: int, cap: int = INF) -> BeliefResult:
        return self.current_belief(var_topic(canonical_value(topic)), now, cap)

    def objects_owned_by(self, person: str, now: int, cap: int = INF) -> list[tuple[str, BeliefResult]]:
        out = []
        person = canonical_value(person)
        for var in sorted(self.beliefs.items):
            if not var.startswith("possession:"):
                continue
            res = self.beliefs.current(var, now, cap)
            if res.value == person:
                out.append((var.partition(":")[2], res))
        out.sort(key=lambda x: (-(x[1].transition_time or 0), x[0]))
        return out

    def scenes_at(self, now: int, cap: int = INF) -> list[dict[str, Any]]:
        return [r.to_dict() for r in self.scene.relations_at(self.beliefs, now, cap,
                                                            causal_edges=self.causal.edges_for_graph(now, cap, self.retracted(now)))]

    def scene_snapshot(self, now: int, cap: int = INF) -> dict[str, Any]:
        edges = self.causal.edges_for_graph(now, cap, self.retracted(now))
        snap = self.scene.to_dict(self.beliefs, now, cap, causal_edges=edges)
        # Filter causal edge relations to visible causal contributions at now.
        ev = self.causal.evaluate(now, cap, self.retracted(now))
        keep_keys = set()
        for e in ev["edges"]:
            keep_keys.add((e["candidate_id"], e["relation_type"]))
        for e in ev["indirect"]:
            keep_keys.add((e["candidate_id"], e["relation_type"]))
        rels = []
        for r in snap["relations"]:
            if r["type"] in ("causal_candidate", "indirect_causal_candidate"):
                cid = (r["attributes"] or {}).get("candidate_id") or r["rel_id"]
                # causal edges may have been filtered by posterior; ensure they were evaluated at now
                if r["available_ms"] > now:
                    continue
            rels.append(r)
        snap["relations"] = rels
        return snap

    def belief_snapshot(self, now: int, cap: int = INF) -> dict[str, Any]:
        snap = self.beliefs.snapshot(now, cap)
        snap["revisions"] = [r for r in snap["revisions"] if r["at_ms"] <= now]
        snap["contradictions"] = [c for c in snap["contradictions"] if c["detected_ms"] <= now]
        return snap

    def causal_snapshot(self, now: int, cap: int = INF) -> dict[str, Any]:
        d = self.causal.to_dict(now, cap, self.retracted(now))
        d["nodes"] = [n for n in d["nodes"] if n["first_available_ms"] <= now]
        return d

    def prediction_snapshot(self, now: int, cap: int = INF) -> dict[str, Any]:
        preds = []
        for pid in self.ledger.order:
            r = self.ledger.predictions[pid]
            if r.available_ms <= now and r.created_ms <= cap:
                preds.append(r.to_dict())
        errs = [m for m in self.ledger.error_memory if m["resolved_ms"] is not None and m["resolved_ms"] <= now]
        return {"now_ms": now, "predictions": preds, "error_memory": errs,
                "forecasts": self.forecast_engine.to_dict(now)["forecasts"]}

    def forecast(self, proposition_id: str, now: int, cap: int = INF) -> ForecastResult:
        return self.forecast_engine.forecast(proposition_id, now, cap)

    def deliberation_candidates(self, now: int, cap: int = INF) -> list[dict[str, Any]]:
        cands = self.deliberation.generate(
            now, cap, beliefs=self.beliefs, ledger=self.ledger, foresight=self.foresight, causal=self.causal,
            graph=self.graph, events=self.events, source_tracker=self.beliefs.sources,
        )
        return [c.to_dict() for c in cands]

    def retrieve_foreshadow(self, query_text: str, now: int, top_k: int = 10, *, entities: list[str] | None = None,
                            hint: str | None = None) -> list[dict[str, Any]]:
        return self.foresight.retrieve_payoff(query_text, now, top_k, entities=entities, hint=hint, structured=self.structured_retrieval)

    def visible_events(self, now: int, cap: int = INF) -> list[ObservationEvent]:
        return [e for e in self.events.values() if e.available_time <= now and e.media_ms <= cap]

    # -- QA entry point ------------------------------------------------------
    def answer_question(self, question: str, options: list[str] | None = None, now_ms: int | None = None,
                        cap_ms: int = INF) -> Answer:
        from .query import answer_question as _answer
        if now_ms is None:
            now_ms = max((e.available_time for e in self.events.values()), default=0)
        return _answer(self, question, options, now_ms, cap_ms)

    # -- full snapshot -------------------------------------------------------
    def snapshot(self, now: int, cap: int = INF, include_deliberation: bool = True) -> dict[str, Any]:
        visible_events = [e.to_dict() for e in sorted(self.visible_events(now, cap), key=lambda e: (e.available_time, e.media_ms, e.event_id))]
        return {
            "variant": self.variant, "now_ms": now, "cap_ms": cap,
            "events": visible_events,
            "evidence_graph": {
                "nodes": [self.graph.nodes[e].to_dict() for e in self.graph.order if self.graph.nodes[e].available_time <= now and self.graph.nodes[e].event_time <= cap],
                "lineage_edges": [e for e in self.graph.lineage_edges() if e["to"] in {x.event_id for x in self.visible_events(now, cap)}],
            },
            "scene_graph": self.scene_snapshot(now, cap),
            "beliefs": self.belief_snapshot(now, cap),
            "causal": self.causal_snapshot(now, cap),
            "predictions": self.prediction_snapshot(now, cap),
            "foresight": self.foresight.to_dict(now),
            "deliberation": self.deliberation_candidates(now, cap) if include_deliberation else [],
        }

    def to_json(self, now: int, cap: int = INF) -> str:
        return json.dumps(self.snapshot(now, cap), ensure_ascii=False, indent=2)
