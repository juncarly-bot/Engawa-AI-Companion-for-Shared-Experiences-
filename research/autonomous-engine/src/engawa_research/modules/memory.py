"""M10: Shared-experience memory stream, retrieval, and evidence-linked reflection.

Clean-room design references:
  - Generative Agents `retrieve.py` (Apache-2.0, fe05a71d): normalized recency + importance + relevance.
  - Generative Agents `reflect.py` (Apache-2.0, fe05a71d): accumulated importance trigger &
    evidence-linked insight synthesis.
  - Existing Engawa `MemoryRank.java` (inferred confidence penalty) & `Predictions.java`
    (causal story-position spoiler guard).
"""
from __future__ import annotations

from typing import Any

from ..types import EngineConfig, MemoryNode, MemoryProbe, clamp, cjk_tokens


def _normalize(values: dict[str, float]) -> dict[str, float]:
    if not values:
        return {}
    lo = min(values.values())
    hi = max(values.values())
    if hi - lo < 1e-9:
        return {k: 0.5 for k in values}
    return {k: (v - lo) / (hi - lo) for k, v in values.items()}


class MemoryModule:
    """M10: Causal shared-experience memory with importance-triggered reflection."""

    def __init__(self, config: EngineConfig, max_nodes: int = 1200) -> None:
        self.config = config
        self.max_nodes = max_nodes
        self.nodes: list[MemoryNode] = []
        self._by_id: dict[str, MemoryNode] = {}
        self._next_id = 1
        self._importance_accum = 0.0
        self._nodes_since_reflect = 0
        self._viewing_cap_by_work: dict[str, int] = {}

    def _new_id(self) -> str:
        nid = f"mem_{self._next_id:05d}"
        self._next_id += 1
        return nid

    def update_viewing_cap(self, work: str, story_pos: int) -> None:
        if work and story_pos >= 0:
            prev = self._viewing_cap_by_work.get(work, -1)
            if story_pos > prev:
                self._viewing_cap_by_work[work] = story_pos

    def add(
        self,
        *,
        t_sec: float,
        day: int,
        session_id: str,
        work: str,
        story_pos: int,
        kind: str,
        source: str,
        text: str,
        poignancy: float,
        confidence: float = 1.0,
        entities: list[str] | None = None,
        topics: list[str] | None = None,
        evidence_ids: list[str] | None = None,
        external_allowed: bool = True,
    ) -> MemoryNode | None:
        clean = (text or "").strip()
        if not clean:
            return None
        if work and story_pos >= 0:
            self.update_viewing_cap(work, story_pos)
        node = MemoryNode(
            node_id=self._new_id(),
            t_sec=t_sec,
            day=day,
            session_id=session_id,
            work=work,
            story_pos=story_pos,
            kind=kind,  # type: ignore[arg-type]
            source=source,  # type: ignore[arg-type]
            text=clean,
            poignancy=clamp(poignancy, 1.0, 10.0),
            confidence=clamp(confidence, 0.0, 1.0),
            entities=list(entities or []),
            topics=list(topics or []),
            evidence_ids=list(evidence_ids or []),
            last_accessed_ts=t_sec,
            external_allowed=external_allowed,
        )
        self.nodes.append(node)
        self._by_id[node.node_id] = node
        if kind in ("episode", "chat") and external_allowed:
            self._importance_accum += node.poignancy
            self._nodes_since_reflect += 1
        while len(self.nodes) > self.max_nodes:
            old = self.nodes.pop(0)
            self._by_id.pop(old.node_id, None)
        return node

    def should_reflect(self) -> bool:
        if not self.config.enable_memory_reflection:
            return False
        return (
            self._importance_accum >= self.config.reflection_importance_threshold
            and self._nodes_since_reflect >= self.config.reflection_min_nodes
        )

    def recent_for_reflection(self, limit: int = 10) -> list[dict[str, Any]]:
        eligible = [n for n in self.nodes if n.external_allowed and n.kind in ("episode", "chat")]
        return [
            {
                "node_id": n.node_id,
                "work": n.work,
                "text": n.text[:90],
                "entities": n.entities,
                "topics": n.topics,
                "poignancy": round(n.poignancy, 2),
            }
            for n in eligible[-limit:]
        ]

    def commit_reflection(self, insights: list[dict[str, Any]], *, t_sec: float, day: int, session_id: str, work: str) -> list[MemoryNode]:
        """Store only insights whose evidence_ids all reference real recorded nodes."""
        created: list[MemoryNode] = []
        for ins in insights:
            text = str(ins.get("text", "")).strip()
            ev_ids = [str(e) for e in (ins.get("evidence_ids") or []) if str(e) in self._by_id]
            if not text or not ev_ids:
                continue
            topic_key = str(ins.get("topic_key", "")).strip()
            intr_topic = str(ins.get("interest_topic", "")).strip()
            topics = [x for x in dict.fromkeys([topic_key, intr_topic]) if x]
            entities: list[str] = []
            for eid in ev_ids:
                entities.extend(self._by_id[eid].entities)
            node = self.add(
                t_sec=t_sec,
                day=day,
                session_id=session_id,
                work=work,
                story_pos=self._viewing_cap_by_work.get(work, -1),
                kind="insight",
                source="ai",
                text=text,
                poignancy=float(ins.get("poignancy", 6.5)),
                confidence=0.78,
                entities=list(dict.fromkeys(entities))[:6],
                topics=topics,
                evidence_ids=ev_ids,
                external_allowed=True,
            )
            if node is not None:
                created.append(node)
        self._importance_accum = 0.0
        self._nodes_since_reflect = 0
        return created

    def retrieve(
        self,
        query: str,
        *,
        now: float,
        work: str = "",
        entities: list[str] | None = None,
        topics: list[str] | None = None,
        top_k: int | None = None,
        require_external_allowed: bool = False,
        touch: bool = True,
    ) -> list[MemoryNode]:
        k = top_k or self.config.recall_top_k
        candidates: list[MemoryNode] = []
        cap = self._viewing_cap_by_work.get(work, -1) if work else -1
        for n in self.nodes:
            if n.t_sec > now:
                continue  # strict causal guard
            if require_external_allowed and not n.external_allowed:
                continue
            if work and n.work == work and cap >= 0 and n.story_pos > cap:
                continue  # spoiler guard
            candidates.append(n)
        if not candidates:
            return []

        if not self.config.enable_memory_reflection:
            # Ablated: naive recency-only last-k (no relevance/importance ranking, no insights)
            plain = [n for n in candidates if n.kind != "insight"]
            return plain[-k:]

        ordered = sorted(candidates, key=lambda n: (n.last_accessed_ts, n.t_sec))
        q_toks = cjk_tokens(query)
        q_ent = set(entities or [])
        q_top = set(topics or [])

        rec_raw: dict[str, float] = {}
        imp_raw: dict[str, float] = {}
        rel_raw: dict[str, float] = {}
        for idx, n in enumerate(ordered):
            steps_ago = len(ordered) - 1 - idx
            rec_raw[n.node_id] = self.config.mem_recency_decay ** steps_ago
            imp_raw[n.node_id] = n.poignancy
            n_toks = cjk_tokens(n.text + " " + n.work + " " + " ".join(n.entities + n.topics))
            tok_overlap = len(q_toks & n_toks) / max(1, len(q_toks)) if q_toks else 0.0
            ent_hit = len(q_ent & set(n.entities))
            top_hit = len(q_top & set(n.topics))
            work_bonus = 0.25 if (work and n.work == work) else 0.0
            rel_raw[n.node_id] = tok_overlap + 0.45 * ent_hit + 0.30 * top_hit + work_bonus

        rec_n = _normalize(rec_raw)
        imp_n = _normalize(imp_raw)
        rel_n = _normalize(rel_raw)

        c = self.config
        scored: list[tuple[float, MemoryNode]] = []
        for n in ordered:
            # Filter totally irrelevant rows when query has tokens
            if (q_toks or q_ent or q_top) and rel_raw[n.node_id] <= 0.01:
                continue
            inferred_pen = 0.65 * (1.0 - n.confidence) if n.source == "ai" else 0.0
            # Direct observed facts take priority over short AI summaries on factual recall
            if n.kind == "thought" and n.source == "ai":
                inferred_pen += 0.25
            total = (
                c.mem_w_recency * rec_n[n.node_id]
                + c.mem_w_importance * imp_n[n.node_id]
                + c.mem_w_relevance * rel_n[n.node_id]
                - inferred_pen
            )
            scored.append((total, n))

        scored.sort(key=lambda pair: pair[0], reverse=True)
        chosen = [n for _, n in scored[:k]]
        if touch:
            for n in chosen:
                n.last_accessed_ts = now
        return chosen

    def answer_probe(self, probe: MemoryProbe, *, now: float) -> dict[str, Any]:
        recalled = self.retrieve(
            probe.query,
            now=now,
            work=probe.work,
            top_k=max(4, self.config.recall_top_k),
            require_external_allowed=True,
            touch=False,
        )
        blob = " ".join(n.text + " " + " ".join(n.entities + n.topics) for n in recalled)
        matched = [kw for kw in probe.expected_keywords if kw in blob]
        forbidden_hit = [kw for kw in probe.forbidden_keywords if kw in blob]
        ok = (len(matched) >= probe.min_match) and (len(forbidden_hit) == 0)
        return {
            "ok": ok,
            "matched_keywords": matched,
            "forbidden_hit": forbidden_hit,
            "recalled_ids": [n.node_id for n in recalled],
            "recalled_count": len(recalled),
        }
