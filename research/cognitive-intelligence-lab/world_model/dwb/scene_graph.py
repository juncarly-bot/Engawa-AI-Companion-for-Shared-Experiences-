"""Dynamic scene graph: people, objects, places, organizations and events as nodes;
ownership, location, movement, conversation, cooperation, conflict, affiliation,
state change, agent/patient, temporal and causal-candidate relations as edges.

Every edge carries validity interval, observation time, availability, confidence,
source and the evidence event ids that support it.
"""
from __future__ import annotations

import hashlib
from dataclasses import dataclass, field
from typing import Any, Iterable

from .belief import (
    BeliefStore, INF, var_emotion, var_location, var_member_of, var_possession, var_relation,
    _parse_meta,
)
from .schema import ObservationEvent, RELATION_TYPES
from .text import canonical_value

ENTITY_PREFIX_TYPES = {
    "person": "person", "object": "object", "place": "place", "organization": "organization",
    "org": "organization", "event": "event", "topic": "concept", "entity": "entity",
}
TYPE_UPGRADE = {"entity": 0, "concept": 0, "object": 1, "place": 2, "organization": 2, "person": 3, "event": 4}

RELATION_VALUE_TO_TYPE = {
    "cooperates": "cooperates_with", "cooperate": "cooperates_with", "cooperates_with": "cooperates_with",
    "conflicts": "conflicts_with", "conflict": "conflicts_with", "conflicts_with": "conflicts_with",
    "talks_to": "talks_to", "talk": "talks_to", "conversation": "talks_to", "converses": "talks_to",
    "near": "near", "nearby": "near", "approaches": "near", "beside": "near",
}

RELATION_LABELS_JA = {
    "owns": "所有", "located_at": "位置", "near": "接近", "moves_to": "移動", "talks_to": "会話",
    "cooperates_with": "協力", "conflicts_with": "対立", "member_of": "所属", "state_change": "状態変化",
    "agent": "行動主体", "patient": "対象", "before": "時間的先行", "causal_candidate": "因果候補",
    "confounded_by": "共通原因", "indirect_causal_candidate": "間接因果候補",
    "necessary_for": "必要条件候補", "sufficient_for": "十分条件候補",
}


def node_id(etype: str, name: str) -> str:
    return f"{etype}:{canonical_value(name)}"


def split_node_id(nid: str) -> tuple[str, str]:
    a, _, b = nid.partition(":")
    return (a, b) if b else ("concept", a)


@dataclass
class SceneNode:
    id: str
    type: str
    name: str
    aliases: set[str] = field(default_factory=set)
    first_event_ms: int = 0
    first_available_ms: int = 0
    last_event_ms: int = 0
    last_available_ms: int = 0
    mention_count: int = 0
    evidence_event_ids: list[str] = field(default_factory=list)
    attributes: dict[str, Any] = field(default_factory=dict)

    def to_dict(self) -> dict[str, Any]:
        return {
            "id": self.id, "type": self.type, "name": self.name, "aliases": sorted(self.aliases),
            "first_event_ms": self.first_event_ms, "first_available_ms": self.first_available_ms,
            "last_event_ms": self.last_event_ms, "last_available_ms": self.last_available_ms,
            "mention_count": self.mention_count, "evidence_event_ids": list(self.evidence_event_ids),
            "attributes": dict(self.attributes),
        }


@dataclass
class Relation:
    rel_id: str
    type: str
    src: str
    dst: str
    valid_from_ms: int
    valid_to_ms: int | None
    observed_at_ms: int
    available_ms: int
    confidence: float
    source: str
    evidence_event_ids: list[str]
    status: str = "active"
    attributes: dict[str, Any] = field(default_factory=dict)
    label_ja: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "rel_id": self.rel_id, "type": self.type, "label_ja": self.label_ja or RELATION_LABELS_JA.get(self.type, self.type),
            "src": self.src, "dst": self.dst, "valid_from_ms": self.valid_from_ms,
            "valid_to_ms": self.valid_to_ms, "observed_at_ms": self.observed_at_ms,
            "available_ms": self.available_ms, "confidence": round(self.confidence, 4),
            "source": self.source, "evidence_event_ids": list(self.evidence_event_ids),
            "status": self.status, "attributes": dict(self.attributes),
        }


class SceneGraph:
    def __init__(self) -> None:
        self.nodes: dict[str, SceneNode] = {}
        self.event_nodes: dict[str, str] = {}
        self.event_entities: dict[str, list[str]] = {}
        self.entity_events: dict[str, list[str]] = {}
        self.relation_seq = 0
        self.relation_seen: set[str] = set()

    # -- nodes ---------------------------------------------------------------
    def _infer_entity_type(self, raw_id: str) -> tuple[str, str]:
        if ":" in raw_id:
            p, _, name = raw_id.partition(":")
            return ENTITY_PREFIX_TYPES.get(p.lower(), "entity"), canonical_value(name)
        return "entity", canonical_value(raw_id)

    def register_entity(self, raw_id: str, ev: ObservationEvent, *, etype: str | None = None, name: str | None = None) -> str:
        inferred_type, inferred_name = self._infer_entity_type(raw_id)
        et = etype or inferred_type
        nm = canonical_value(name or inferred_name)
        if not nm:
            return ""
        nid = node_id(et, nm)
        node = self.nodes.get(nid)
        if node is None:
            # Try to upgrade a previously generic node with the same name.
            for cand in list(self.nodes.values()):
                if cand.name == nm and TYPE_UPGRADE.get(et, 0) > TYPE_UPGRADE.get(cand.type, 0) and cand.type in ("entity", "concept"):
                    del self.nodes[cand.id]
                    cand.type = et
                    cand.id = nid
                    self.nodes[nid] = cand
                    node = cand
                    break
        if node is None:
            node = SceneNode(id=nid, type=et, name=nm, first_event_ms=ev.media_ms, first_available_ms=ev.available_time,
                             last_event_ms=ev.media_ms, last_available_ms=ev.available_time)
            self.nodes[nid] = node
        node.first_event_ms = min(node.first_event_ms, ev.media_ms)
        node.first_available_ms = min(node.first_available_ms, ev.available_time)
        node.last_event_ms = max(node.last_event_ms, ev.media_ms)
        node.last_available_ms = max(node.last_available_ms, ev.available_time)
        node.mention_count += 1
        if ev.event_id not in node.evidence_event_ids:
            node.evidence_event_ids.append(ev.event_id)
        return nid

    def register_event(self, ev: ObservationEvent) -> str:
        """Create the event node and register entities mentioned by the event."""
        a = ev.attrs or {}
        eid = "event:" + ev.event_id
        self.event_nodes[ev.event_id] = eid
        node = SceneNode(
            id=eid, type="event", name=ev.event_id, first_event_ms=ev.media_ms, first_available_ms=ev.available_time,
            last_event_ms=ev.media_ms, last_available_ms=ev.available_time, mention_count=1,
            evidence_event_ids=[ev.event_id],
            attributes={"event_type": ev.event_type, "text": ev.text, "source": ev.source,
                        "state": ev.state, "confidence": ev.confidence},
        )
        self.nodes[eid] = node
        entity_nodes: list[str] = []
        # explicit entity_ids
        for raw in ev.entity_ids:
            nid = self.register_entity(str(raw), ev)
            if nid:
                entity_nodes.append(nid)
        # structured attribute entities
        type_hints = {
            "person": "person", "owner": "person", "a": "person", "b": "person", "claimant": "person",
            "actor": "person", "predictor": "person", "target_person": "person",
            "place": "place", "location": "place",
            "object": "object", "organization": "organization", "org": "organization",
        }
        for key, typ in type_hints.items():
            val = a.get(key)
            if isinstance(val, str) and val and not val.startswith("http"):
                # Only register values that are not obviously free text
                if key in ("a", "b") and not (ev.event_type in ("relation", "causal_claim", "causal_evidence")):
                    continue
                if key == "location" and ev.event_type not in ("location", "action", "relation", "causal_goal", "scene"):
                    continue
                nid = self.register_entity(f"{typ}:{val}", ev, etype=typ, name=val)
                if nid:
                    entity_nodes.append(nid)
        # participants (dialogue / appearance participants are treated as persons; others stay generic entities)
        for p in a.get("participants") or []:
            if isinstance(p, str) and p.strip():
                if ev.event_type in ("dialogue", "appearance"):
                    nid = self.register_entity("person:" + p, ev, etype="person", name=p)
                else:
                    nid = self.register_entity("entity:" + p, ev, etype="entity", name=p)
                if nid:
                    entity_nodes.append(nid)
        # Ensure any existing entity node with same name upgrades when seen as person.
        entity_nodes = list(dict.fromkeys(entity_nodes))
        self.event_entities[ev.event_id] = entity_nodes
        for nid in entity_nodes:
            self.entity_events.setdefault(nid, []).append(ev.event_id)
        return eid

    # -- relations -----------------------------------------------------------
    def _add(self, out: list[Relation], seen: set[str], *, rtype: str, src: str, dst: str,
             valid_from: int, valid_to: int | None, observed_at: int, available_at: int, confidence: float,
             source: str, evidence_ids: Iterable[str], status: str = "active", attributes: dict[str, Any] | None = None,
             dedupe_key: str | None = None) -> None:
        if rtype not in RELATION_TYPES:
            raise ValueError(f"unknown relation type {rtype}")
        eids = [e for e in dict.fromkeys(evidence_ids) if e]
        dk = dedupe_key or "|".join(map(str, [rtype, src, dst, valid_from, status]))
        if dk in seen:
            return
        seen.add(dk)
        self.relation_seq += 1
        rid = "rel-" + hashlib.sha1(dk.encode("utf-8")).hexdigest()[:12]
        out.append(Relation(
            rel_id=rid, type=rtype, src=src, dst=dst, valid_from_ms=int(valid_from), valid_to_ms=None if valid_to is None else int(valid_to),
            observed_at_ms=int(observed_at), available_ms=int(available_at), confidence=float(confidence), source=source,
            evidence_event_ids=eids, status=status, attributes=attributes or {}, label_ja=RELATION_LABELS_JA.get(rtype, rtype),
        ))

    def _event_evidence(self, beliefs: BeliefStore, evidence_ids: Iterable[str]) -> tuple[int, str]:
        """observed/available/source summary from the newest evidence id."""
        best = None
        for eid in evidence_ids:
            n = beliefs.graph.nodes.get(eid)
            if n is None:
                continue
            if best is None or (n.available_time, n.event_time) >= (best.available_time, best.event_time):
                best = n
        if best is None:
            return 0, "unknown"
        return best.available_time, best.source

    def relations_at(
        self, beliefs: BeliefStore, now: int, cap: int = INF, *, causal_edges: list[dict[str, Any]] | None = None,
        include_history: bool = True,
    ) -> list[Relation]:
        out: list[Relation] = []
        seen: set[str] = set()

        # 1) State-derived relations from belief episodes: location, ownership, emotion, relations, membership.
        for variable in beliefs.active_variables(now, cap):
            kind, subject = _parse_meta(variable)
            if kind == "location":
                eps = beliefs.episodes(variable, now, cap)
                active = beliefs.current(variable, now, cap)
                prev_place = None
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    is_current = (i == len(eps) - 1) and (ep.transition_time == active.transition_time)
                    valid_to = None if is_current else nxt
                    status = "active" if is_current else "ended"
                    src = node_id("person", subject)
                    dst = node_id("place", ep.value)
                    if src in self.nodes and dst not in self.nodes:
                        self.nodes[dst] = SceneNode(id=dst, type="place", name=ep.value, first_event_ms=ep.transition_time or 0,
                                                    first_available_ms=ep.transition_time or 0, last_event_ms=ep.transition_time or 0,
                                                    last_available_ms=ep.transition_time or 0)
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    self._add(out, seen, rtype="located_at", src=src, dst=dst, valid_from=ep.transition_time or 0, valid_to=valid_to,
                              observed_at=avail, available_at=avail, confidence=ep.confidence, source=source,
                              evidence_ids=ep.evidence_ids, status=status,
                              attributes={"belief_status": ep.status.value, "variable": variable, "valid_from_estimated": True},
                              dedupe_key="located_at|%s|%s|%s" % (subject, ep.value, ep.transition_time))
                    if ep.value != prev_place and ep.transition_time is not None and i > 0:
                        self._add(out, seen, rtype="moves_to", src=src, dst=dst, valid_from=ep.transition_time, valid_to=None,
                                  observed_at=avail, available_at=avail, confidence=ep.confidence * 0.9, source=source,
                                  evidence_ids=ep.evidence_ids, status="active" if is_current else "ended",
                                  attributes={"from_place": prev_place, "to_place": ep.value, "event": "movement"},
                                  dedupe_key="moves_to|%s|%s|%s|%s" % (subject, prev_place, ep.value, ep.transition_time))
                    prev_place = ep.value
            elif kind == "possession":
                eps = beliefs.episodes(variable, now, cap)
                active = beliefs.current(variable, now, cap)
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    is_current = (i == len(eps) - 1) and (ep.transition_time == active.transition_time)
                    valid_to = None if is_current else nxt
                    src = node_id("person", ep.value)
                    dst = node_id("object", subject)
                    if src not in self.nodes:
                        self.nodes[src] = SceneNode(id=src, type="person", name=ep.value, first_event_ms=ep.transition_time or 0,
                                                    first_available_ms=ep.transition_time or 0, last_event_ms=ep.transition_time or 0,
                                                    last_available_ms=ep.transition_time or 0)
                    if dst not in self.nodes:
                        self.nodes[dst] = SceneNode(id=dst, type="object", name=subject, first_event_ms=ep.transition_time or 0,
                                                    first_available_ms=ep.transition_time or 0, last_event_ms=ep.transition_time or 0,
                                                    last_available_ms=ep.transition_time or 0)
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    self._add(out, seen, rtype="owns", src=src, dst=dst, valid_from=ep.transition_time or 0, valid_to=valid_to,
                              observed_at=avail, available_at=avail, confidence=ep.confidence, source=source,
                              evidence_ids=ep.evidence_ids, status="active" if is_current else "ended",
                              attributes={"belief_status": ep.status.value, "variable": variable},
                              dedupe_key="owns|%s|%s|%s" % (ep.value, subject, ep.transition_time))
            elif kind == "relation":
                eps = beliefs.episodes(variable, now, cap)
                active = beliefs.current(variable, now, cap)
                a, _, b = subject.partition("|")
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    rtype = RELATION_VALUE_TO_TYPE.get(ep.value)
                    if not rtype:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    is_current = (i == len(eps) - 1) and (ep.transition_time == active.transition_time)
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    self._add(out, seen, rtype=rtype, src=node_id("person", a), dst=node_id("person", b),
                              valid_from=ep.transition_time or 0, valid_to=None if is_current else nxt,
                              observed_at=avail, available_at=avail, confidence=ep.confidence, source=source,
                              evidence_ids=ep.evidence_ids, status="active" if is_current else "ended",
                              attributes={"belief_status": ep.status.value, "variable": variable},
                              dedupe_key="%s|%s|%s|%s" % (rtype, a, b, ep.transition_time))
            elif kind == "member_of":
                eps = beliefs.episodes(variable, now, cap)
                active = beliefs.current(variable, now, cap)
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    is_current = (i == len(eps) - 1) and (ep.transition_time == active.transition_time)
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    self._add(out, seen, rtype="member_of", src=node_id("person", subject), dst=node_id("organization", ep.value),
                              valid_from=ep.transition_time or 0, valid_to=None if is_current else nxt,
                              observed_at=avail, available_at=avail, confidence=ep.confidence, source=source,
                              evidence_ids=ep.evidence_ids, status="active" if is_current else "ended",
                              attributes={"belief_status": ep.status.value, "variable": variable},
                              dedupe_key="member_of|%s|%s|%s" % (subject, ep.value, ep.transition_time))
            elif kind == "emotion":
                eps = beliefs.episodes(variable, now, cap)
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    prev_val = eps[i - 1].value if i > 0 else None
                    self._add(out, seen, rtype="state_change", src=node_id("person", subject), dst=node_id("event", ep.evidence_ids[-1] if ep.evidence_ids else variable),
                              valid_from=ep.transition_time or 0, valid_to=nxt, observed_at=avail, available_at=avail,
                              confidence=ep.confidence, source=source, evidence_ids=ep.evidence_ids,
                              status="ended" if nxt is not None else "active",
                              attributes={"variable": variable, "prev_value": prev_val, "new_value": ep.value, "state_kind": "emotion"},
                              dedupe_key="state_change|%s|%s|%s" % (variable, ep.transition_time, ep.value))
            elif kind == "topic":
                eps = beliefs.episodes(variable, now, cap)
                for i, ep in enumerate(eps):
                    if ep.value is None:
                        continue
                    nxt = eps[i + 1].transition_time if i + 1 < len(eps) else None
                    avail, source = self._event_evidence(beliefs, ep.evidence_ids)
                    prev_val = eps[i - 1].value if i > 0 else None
                    self._add(out, seen, rtype="state_change", src=node_id("concept", subject), dst=node_id("event", ep.evidence_ids[-1] if ep.evidence_ids else variable),
                              valid_from=ep.transition_time or 0, valid_to=nxt, observed_at=avail, available_at=avail,
                              confidence=ep.confidence, source=source, evidence_ids=ep.evidence_ids,
                              status="ended" if nxt is not None else "active",
                              attributes={"variable": variable, "prev_value": prev_val, "new_value": ep.value, "state_kind": "topic", "belief_status": ep.status.value},
                              dedupe_key="state_change|%s|%s|%s" % (variable, ep.transition_time, ep.value))

        # 2) Event-centric relations (agent/patient/before) only for events visible at now.
        visible_events: list[str] = []
        for eid, nid in self.event_nodes.items():
            enode = self.nodes.get(nid)
            if enode is None or enode.first_available_ms > now or enode.first_event_ms > cap:
                continue
            visible_events.append(eid)
        visible_events.sort(key=lambda e: (self.nodes[self.event_nodes[e]].first_event_ms, e))
        # Map evidence ids -> event type for agent/patient annotations
        for eid in visible_events:
            enid = self.event_nodes[eid]
            enode = self.nodes[enid]
            attrs = enode.attributes
            avail = enode.first_available_ms
            et = attrs.get("event_type")
            src_event = attrs.get("source", "unknown")
            entities = self.event_entities.get(eid, [])
            # agent: from person nodes attached to structured events
            for n in entities:
                node = self.nodes.get(n)
                if node is None:
                    continue
                if node.type == "person" and et in ("action", "dialogue", "causal_goal", "location", "possession", "prediction"):
                    if et == "dialogue":
                        self._add(out, seen, rtype="talks_to", src=n, dst=enid, valid_from=enode.first_event_ms, valid_to=enode.first_event_ms + 1,
                                  observed_at=avail, available_at=avail, confidence=attrs.get("confidence", 0.8), source=src_event,
                                  evidence_ids=[eid], status="active", attributes={"via": "dialogue_event"},
                                  dedupe_key="talks_to|%s|%s" % (n, eid))
                    self._add(out, seen, rtype="agent", src=enid, dst=n, valid_from=enode.first_event_ms, valid_to=None,
                              observed_at=avail, available_at=avail, confidence=attrs.get("confidence", 0.8), source=src_event,
                              evidence_ids=[eid], status="active", attributes={"event_type": et},
                              dedupe_key="agent|%s|%s" % (eid, n))
                elif node.type == "object" and et in ("action", "possession", "scene"):
                    self._add(out, seen, rtype="patient", src=enid, dst=n, valid_from=enode.first_event_ms, valid_to=None,
                              observed_at=avail, available_at=avail, confidence=attrs.get("confidence", 0.8), source=src_event,
                              evidence_ids=[eid], status="active", attributes={"event_type": et},
                              dedupe_key="patient|%s|%s" % (eid, n))

        # 2b) Temporal precedence edges between consecutive events sharing an entity (max 2 predecessors each).
        last_by_entity: dict[str, list[str]] = {}
        for eid in visible_events:
            cur_node = self.nodes[self.event_nodes[eid]]
            preds: list[str] = []
            for ent in self.event_entities.get(eid, []):
                for prev in last_by_entity.get(ent, [])[-2:]:
                    if prev != eid and prev not in preds:
                        pid = self.event_nodes[prev]
                        if self.nodes[pid].first_event_ms <= cur_node.first_event_ms:
                            preds.append(prev)
            for prev in preds:
                pid = self.event_nodes[prev]
                self._add(out, seen, rtype="before", src=pid, dst=self.event_nodes[eid],
                          valid_from=cur_node.first_event_ms, valid_to=None, observed_at=cur_node.first_available_ms,
                          available_at=cur_node.first_available_ms, confidence=1.0, source="temporal_order",
                          evidence_ids=[prev, eid], status="active",
                          attributes={"note": "temporal precedence only; not a causal claim"},
                          dedupe_key="before|%s|%s" % (prev, eid))
            for ent in self.event_entities.get(eid, []):
                lst = last_by_entity.setdefault(ent, [])
                if eid not in lst:
                    lst.append(eid)
                    if len(lst) > 4:
                        del lst[0]
            # dialogue events imply talks_to among co-participants
            if attrs.get("event_type") == "dialogue":
                persons = [n for n in self.event_entities.get(eid, []) if self.nodes.get(n) and self.nodes[n].type == "person"]
                for i in range(len(persons)):
                    for j in range(i + 1, len(persons)):
                        a, b = sorted([persons[i], persons[j]])
                        self._add(out, seen, rtype="talks_to", src=a, dst=b, valid_from=cur_node.first_event_ms, valid_to=None,
                                  observed_at=cur_node.first_available_ms, available_at=cur_node.first_available_ms,
                                  confidence=attrs.get("confidence", 0.8), source=src_event, evidence_ids=[eid],
                                  status="active", attributes={"via": "dialogue_event"},
                                  dedupe_key="talks_to_pair|%s|%s|%s" % (a, b, eid))

        # 3) Causal relations supplied by the causal engine (candidates; never confirmed fact).
        for c in causal_edges or []:
            src = c.get("cause_node") or ("event:" + str(c.get("cause_id", "")))
            dst = c.get("effect_node") or ("event:" + str(c.get("effect_id", "")))
            rtype = c.get("relation_type", "causal_candidate")
            if rtype not in RELATION_TYPES:
                rtype = "causal_candidate"
            self._add(out, seen, rtype=rtype, src=src, dst=dst, valid_from=int(c.get("cause_time") or c.get("available_ms") or 0),
                      valid_to=None, observed_at=int(c.get("available_ms", now)), available_at=int(c.get("available_ms", now)),
                      confidence=float(c.get("posterior", 0.0)), source="causal_inference",
                      evidence_ids=c.get("evidence_ids", []), status=str(c.get("status", "candidate")),
                      attributes={"causal_status": c.get("status"), "cause_label": c.get("cause_label", ""),
                                  "effect_label": c.get("effect_label", ""), "confounded_by": c.get("confounded_by", []),
                                  "posterior": round(float(c.get("posterior", 0.0)), 4),
                                  "never_confirmed_fact": True, "necessary": c.get("necessary"), "sufficient": c.get("sufficient")},
                      dedupe_key="causal|%s|%s|%s|%s" % (rtype, src, dst, c.get("candidate_id", "")))
        return out

    # -- snapshots ------------------------------------------------------------
    def nodes_at(self, now: int, cap: int = INF) -> list[dict[str, Any]]:
        out = []
        for node in self.nodes.values():
            if node.first_available_ms <= now and node.first_event_ms <= cap:
                out.append(node.to_dict())
        out.sort(key=lambda n: (n["type"], n["id"]))
        return out

    def to_dict(self, beliefs: BeliefStore, now: int, cap: int = INF, causal_edges: list[dict[str, Any]] | None = None) -> dict[str, Any]:
        rels = self.relations_at(beliefs, now, cap, causal_edges=causal_edges, include_history=True)
        return {
            "now_ms": now,
            "nodes": self.nodes_at(now, cap),
            "relations": [r.to_dict() for r in rels if r.available_ms <= now],
            "legend": {"node_types": ["person", "object", "place", "organization", "event", "concept", "entity"],
                       "relation_types": {k: RELATION_LABELS_JA.get(k, k) for k in sorted(RELATION_TYPES)}},
        }
