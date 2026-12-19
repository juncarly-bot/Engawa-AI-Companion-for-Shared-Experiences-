"""Evidence graph with source-lineage tracking and independence-aware selection.

Two pieces of evidence are *independent* only if the sets of root observations they
derive from are disjoint.  A retelling, a summary, a duplicate sensor report derived
from the same root, or the same witness repeating a claim therefore cannot be added
up as if it were new, independent confirmation.
"""
from __future__ import annotations

from dataclasses import dataclass, field
from typing import Any, Callable, Iterable

from .schema import ObservationEvent
from .text import canonical_value


@dataclass
class EvidenceNode:
    event_id: str
    event_type: str
    source: str
    source_type: str
    state: str
    event_time: int
    available_time: int
    claimed_confidence: float
    roots: frozenset[str]
    depth: int
    derived_from: list[str] = field(default_factory=list)
    root_note: str = ""

    def to_dict(self) -> dict[str, Any]:
        return {
            "event_id": self.event_id, "event_type": self.event_type, "source": self.source,
            "source_type": self.source_type, "state": self.state, "event_time": self.event_time,
            "available_time": self.available_time, "claimed_confidence": self.claimed_confidence,
            "roots": sorted(self.roots), "depth": self.depth, "derived_from": list(self.derived_from),
            "root_note": self.root_note,
        }


class EvidenceGraph:
    """Stores evidence lineage.  Deterministic and dependency free."""

    def __init__(self) -> None:
        self.nodes: dict[str, EvidenceNode] = {}
        self.order: list[str] = []
        self.retractions: list[dict[str, Any]] = []
        self.supersessions: list[dict[str, Any]] = []

    # -- lineage computation -------------------------------------------------
    def _topic_key(self, ev: ObservationEvent) -> str:
        a = ev.attrs
        for key in ("claim_key", "topic", "proposition", "hint", "issue"):
            if a.get(key):
                return canonical_value(a[key])
        if a.get("cause") or a.get("effect"):
            return canonical_value(a.get("cause", "")) + "->" + canonical_value(a.get("effect", ""))
        if ev.event_type == "causal_claim" and ev.text:
            return canonical_value(ev.text)[:64]
        return ev.event_id

    def compute_lineage(self, ev: ObservationEvent) -> tuple[frozenset[str], int, str]:
        if ev.lineage_roots:
            depth = 1 if (ev.state == "inferred" or ev.derived_from) else 0
            return frozenset(str(r) for r in ev.lineage_roots), depth, "explicit_lineage_roots"
        if ev.independence_key:
            depth = 1 if ev.state == "inferred" else 0
            return frozenset({f"key:{ev.independence_key}"}), depth, "independence_key"
        if ev.derived_from:
            roots: set[str] = set()
            max_depth = 0
            for ref in ev.derived_from:
                node = self.nodes.get(ref)
                if node is not None:
                    roots |= set(node.roots)
                    max_depth = max(max_depth, node.depth)
                else:
                    roots.add(f"evt:{ref}")
            if not roots:
                roots = {f"evt:{ev.event_id}"}
            return frozenset(roots), max_depth + 1, "derived_from"
        # A witness/testimony source repeating a claim about the same topic is the same
        # underlying evidence, not independent corroboration.
        if ev.event_type in ("statement", "claim", "causal_claim", "prediction_evidence") and ev.source_type in ("testimony", "witness", "rumor"):
            # prediction_evidence is independent per target proposition only when an explicit
            # claim_key is absent: keep each cue separate; repeated claims by same witness dedup.
            if ev.event_type != "prediction_evidence":
                key = f"src:{ev.source}:{self._topic_key(ev)}"
                return frozenset({key}), 0, "same_source_same_topic"
        src_event = (ev.attrs or {}).get("source_event_id")
        if src_event and ev.event_type != "retraction":
            node = self.nodes.get(str(src_event))
            if node is not None:
                return frozenset(node.roots), node.depth + 1, "attrs.source_event_id"
            return frozenset({f"evt:{src_event}"}), 1, "attrs.source_event_id(missing)"
        depth = 1 if ev.state == "inferred" else 0
        return frozenset({f"evt:{ev.event_id}"}), depth, "own_root"

    def add(self, ev: ObservationEvent) -> EvidenceNode:
        if ev.event_id in self.nodes:
            raise ValueError(f"duplicate event_id {ev.event_id!r}")
        roots, depth, note = self.compute_lineage(ev)
        node = EvidenceNode(
            event_id=ev.event_id, event_type=ev.event_type, source=ev.source, source_type=ev.source_type,
            state=ev.state, event_time=ev.media_ms, available_time=ev.available_time,
            claimed_confidence=ev.confidence, roots=roots, depth=depth,
            derived_from=list(ev.derived_from), root_note=note,
        )
        self.nodes[ev.event_id] = node
        self.order.append(ev.event_id)
        if ev.retracts_event_id:
            self.retractions.append({"retraction_id": ev.event_id, "target_id": ev.retracts_event_id, "at_ms": ev.available_time})
        if ev.supersedes_event_id:
            self.supersessions.append({"new_id": ev.event_id, "old_id": ev.supersedes_event_id, "at_ms": ev.available_time})
        return node

    # -- queries -------------------------------------------------------------
    def roots(self, event_id: str) -> frozenset[str]:
        n = self.nodes.get(event_id)
        return n.roots if n else frozenset({f"evt:{event_id}"})

    def depth(self, event_id: str) -> int:
        n = self.nodes.get(event_id)
        return n.depth if n else 0

    def root_groups(self, event_ids: Iterable[str]) -> dict[str, list[str]]:
        """Map each individual root token to the evidence ids that depend on it."""
        groups: dict[str, list[str]] = {}
        for eid in event_ids:
            for r in self.roots(eid):
                groups.setdefault(r, []).append(eid)
        return {k: sorted(set(v)) for k, v in sorted(groups.items())}

    def select_independent(
        self,
        event_ids: Iterable[str],
        score_fn: Callable[[str], float],
    ) -> tuple[list[str], dict[str, list[str]]]:
        """Greedy weighted independent set over root sets.

        Returns (accepted_ids, rejected_map) where rejected_map maps a rejected evidence id
        to the accepted evidence ids whose root sets overlap it.
        """
        ids = list(dict.fromkeys(event_ids))
        scored = sorted(ids, key=lambda eid: (-score_fn(eid), eid))
        accepted: list[str] = []
        accepted_roots: dict[str, str] = {}  # root -> accepted id
        rejected: dict[str, list[str]] = {}
        for eid in scored:
            roots = self.roots(eid)
            overlaps = sorted({accepted_roots[r] for r in roots if r in accepted_roots})
            if overlaps:
                rejected[eid] = overlaps
                continue
            accepted.append(eid)
            for r in roots:
                accepted_roots[r] = eid
        return accepted, rejected

    def lineage_edges(self) -> list[dict[str, str]]:
        edges: list[dict[str, str]] = []
        for eid in self.order:
            n = self.nodes[eid]
            for ref in n.derived_from:
                edges.append({"from": ref, "to": eid, "kind": "derived_from"})
            for r in sorted(n.roots):
                if not r.startswith("evt:" + eid) and n.root_note in ("same_source_same_topic", "explicit_lineage_roots", "independence_key"):
                    edges.append({"from": r, "to": eid, "kind": "shares_root"})
        for r in self.retractions:
            edges.append({"from": r["target_id"], "to": r["retraction_id"], "kind": "retracted_by"})
        for s in self.supersessions:
            edges.append({"from": s["old_id"], "to": s["new_id"], "kind": "superseded_by"})
        return edges

    def to_dict(self) -> dict[str, Any]:
        return {
            "nodes": [self.nodes[e].to_dict() for e in self.order],
            "lineage_edges": self.lineage_edges(),
            "retractions": list(self.retractions),
            "supersessions": list(self.supersessions),
        }
