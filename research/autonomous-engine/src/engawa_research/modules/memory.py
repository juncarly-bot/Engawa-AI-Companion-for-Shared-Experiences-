"""M10 (v2): Hybrid semantic + lexical shared-experience memory stream with robust score
normalization, anti-pollution admission gating, token/embedding caching, cross-session
reflection, and salience-aware consolidation & forgetting.

Clean-room design references:
  - Generative Agents `retrieve.py` & `reflect.py` (Apache-2.0, fe05a71d).
  - Existing Engawa `MemoryRank.java` & `Predictions.java` (causal spoiler guard).
  - Engawa v2 original: hybrid semantic+lexical retrieval, robust median/IQR-sigmoid normalization,
    cached node tokens & embeddings, anti-pollution dedup/admission, salience-aware forgetting.
"""
from __future__ import annotations

import math
import statistics
from typing import Any

import numpy as np

from ..embeddings import SemanticEmbedder, get_default_embedder
from ..types import EngineConfig, MemoryNode, MemoryProbe, clamp, cjk_tokens


def _robust_normalize(values: dict[str, float]) -> dict[str, float]:
    """Robust quantile/IQR-sigmoid normalization resilient to single outliers or tiny pools."""
    if not values:
        return {}
    vals = list(values.values())
    if len(vals) == 1:
        return {k: 0.5 for k in values}
    lo, hi = min(vals), max(vals)
    if hi - lo < 1e-9:
        return {k: 0.5 for k in values}
    med = statistics.median(vals)
    sorted_vals = sorted(vals)
    q1 = sorted_vals[len(sorted_vals) // 4]
    q3 = sorted_vals[(3 * len(sorted_vals)) // 4]
    scale = max(q3 - q1, (hi - lo) * 0.25, 1e-6)
    out: dict[str, float] = {}
    for k, v in values.items():
        z = clamp((v - med) / scale, -4.0, 4.0)
        out[k] = 1.0 / (1.0 + math.exp(-1.2 * z))
    return out


class MemoryModule:
    """M10 (v2): Hybrid semantic/lexical causal memory with anti-pollution & consolidation."""

    def __init__(
        self,
        config: EngineConfig,
        max_nodes: int = 1200,
        embedder: SemanticEmbedder | None = None,
    ) -> None:
        self.config = config
        self.max_nodes = max_nodes
        self.embedder = embedder or get_default_embedder()
        self.nodes: list[MemoryNode] = []
        self._by_id: dict[str, MemoryNode] = {}
        self._tok_cache: dict[str, set[str]] = {}
        self._emb_cache: dict[str, np.ndarray] = {}
        self._access_counts: dict[str, int] = {}
        self._next_id = 1
        self._importance_accum = 0.0
        self._nodes_since_reflect = 0
        self._last_reflect_ts = -1e9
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

    def _evict_lowest_utility(self, now: float) -> None:
        """Salience-aware forgetting: prune low-poignancy, unaccessed old trivial episodes first,
        preserving high-poignancy shared memories, insights, and frequently recalled nodes."""
        if len(self.nodes) <= self.max_nodes:
            return
        worst_idx = 0
        worst_val = float("inf")
        for idx, n in enumerate(self.nodes):
            age_days = max(0.0, (now - n.last_accessed_ts) / 86400.0)
            access_bonus = 1.5 * math.log1p(self._access_counts.get(n.node_id, 0))
            kind_bonus = 3.0 if n.kind == "insight" else (1.5 if n.kind == "chat" else 0.0)
            ev_bonus = 1.2 if n.evidence_ids else 0.0
            utility = n.poignancy + access_bonus + kind_bonus + ev_bonus - 0.12 * math.log1p(age_days)
            if utility < worst_val:
                worst_val = utility
                worst_idx = idx
        old = self.nodes.pop(worst_idx)
        self._by_id.pop(old.node_id, None)
        self._tok_cache.pop(old.node_id, None)
        self._emb_cache.pop(old.node_id, None)
        self._access_counts.pop(old.node_id, None)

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

        # v2 anti-pollution admission gate: ignore very low poignancy trivial episodes
        min_poig = 1.5 + 8.5 * self.config.mem_min_admission_importance
        if kind == "episode" and poignancy < min_poig and not entities and not topics:
            return None

        ent_list = list(entities or [])
        top_list = list(topics or [])
        full_str = f"{clean} {work} {' '.join(ent_list + top_list)}"
        toks = cjk_tokens(full_str)
        emb = self.embedder.encode_one(full_str)

        # v2 near-duplicate episode consolidation (prevents memory pollution within same scene)
        if kind == "episode" and self.nodes:
            for prev in reversed(self.nodes[-8:]):
                if prev.kind != "episode" or prev.session_id != session_id:
                    continue
                if t_sec - prev.t_sec > 120.0:
                    break
                prev_emb = self._emb_cache.get(prev.node_id)
                if prev_emb is not None and float(np.dot(emb, prev_emb)) >= self.config.mem_dup_merge_sim:
                    prev.poignancy = max(prev.poignancy, clamp(poignancy, 1.0, 10.0))
                    prev.last_accessed_ts = t_sec
                    for e in ent_list:
                        if e not in prev.entities:
                            prev.entities.append(e)
                    for tp in top_list:
                        if tp not in prev.topics:
                            prev.topics.append(tp)
                    return prev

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
            entities=ent_list,
            topics=top_list,
            evidence_ids=list(evidence_ids or []),
            last_accessed_ts=t_sec,
            external_allowed=external_allowed,
        )
        self.nodes.append(node)
        self._by_id[node.node_id] = node
        self._tok_cache[node.node_id] = toks
        self._emb_cache[node.node_id] = emb
        self._access_counts[node.node_id] = 0
        if kind in ("episode", "chat") and external_allowed:
            self._importance_accum += node.poignancy
            self._nodes_since_reflect += 1
        while len(self.nodes) > self.max_nodes:
            self._evict_lowest_utility(t_sec)
        return node

    def should_reflect(self, now: float | None = None, session_changed: bool = False) -> bool:
        if not self.config.enable_memory_reflection:
            return False
        if self._nodes_since_reflect < self.config.reflection_min_nodes:
            return False
        # Cross-session reflection preference: trigger cleanly at session boundaries or on high accumulation
        if session_changed and self._importance_accum >= self.config.reflection_importance_threshold * 0.72:
            return True
        if self._importance_accum < self.config.reflection_importance_threshold:
            return False
        if now is not None and self.config.reflection_on_session_end:
            if (now - self._last_reflect_ts) < self.config.reflection_min_interval_sec:
                return False
        return True

    def recent_for_reflection(self, limit: int = 12) -> list[dict[str, Any]]:
        eligible = [n for n in self.nodes if n.external_allowed and n.kind in ("episode", "chat")]
        return [
            {
                "node_id": n.node_id,
                "work": n.work,
                "session_id": n.session_id,
                "text": n.text[:90],
                "entities": n.entities,
                "topics": n.topics,
                "poignancy": round(n.poignancy, 2),
            }
            for n in eligible[-limit:]
        ]

    def commit_reflection(
        self,
        insights: list[dict[str, Any]],
        *,
        t_sec: float,
        day: int,
        session_id: str,
        work: str,
    ) -> list[MemoryNode]:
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
                confidence=0.80,
                entities=list(dict.fromkeys(entities))[:6],
                topics=topics,
                evidence_ids=ev_ids,
                external_allowed=True,
            )
            if node is not None:
                created.append(node)
        self._importance_accum = 0.0
        self._nodes_since_reflect = 0
        self._last_reflect_ts = t_sec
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
            plain = [n for n in candidates if n.kind != "insight"]
            return plain[-k:]

        ordered = sorted(candidates, key=lambda n: (n.last_accessed_ts, n.t_sec))
        q_toks = cjk_tokens(query)
        q_ent = set(entities or [])
        q_top = set(topics or [])
        q_emb = self.embedder.encode_one(f"{query} {work} {' '.join(q_ent | q_top)}")

        rec_raw: dict[str, float] = {}
        imp_raw: dict[str, float] = {}
        lex_raw: dict[str, float] = {}
        sem_raw: dict[str, float] = {}

        # Batch dot-product for semantic similarity across all candidate nodes
        n_cands = len(ordered)
        emb_mat = np.stack([self._emb_cache[n.node_id] for n in ordered], axis=0)
        sem_dots = emb_mat @ q_emb

        for idx, n in enumerate(ordered):
            steps_ago = n_cands - 1 - idx
            rec_raw[n.node_id] = self.config.mem_recency_decay ** steps_ago
            imp_raw[n.node_id] = n.poignancy
            n_toks = self._tok_cache.get(n.node_id) or set()
            tok_overlap = len(q_toks & n_toks) / max(1, len(q_toks)) if q_toks else 0.0
            ent_hit = len(q_ent & set(n.entities))
            top_hit = len(q_top & set(n.topics))
            work_bonus = 0.25 if (work and n.work == work) else 0.0
            lex_raw[n.node_id] = tok_overlap + 0.48 * ent_hit + 0.32 * top_hit + work_bonus
            sem_raw[n.node_id] = max(0.0, float(sem_dots[idx]))

        rec_n = _robust_normalize(rec_raw)
        imp_n = _robust_normalize(imp_raw)
        lex_n = _robust_normalize(lex_raw)
        sem_n = _robust_normalize(sem_raw)

        c = self.config
        scored: list[tuple[float, MemoryNode]] = []
        for n in ordered:
            # Filter totally unrelated rows when query has semantic/lexical content
            if (q_toks or q_ent or q_top) and lex_raw[n.node_id] <= 0.01 and sem_raw[n.node_id] < 0.22:
                continue
            inferred_pen = 0.65 * (1.0 - n.confidence) if n.source == "ai" else 0.0
            if n.kind == "thought" and n.source == "ai":
                inferred_pen += 0.25
            total = (
                c.mem_w_recency * rec_n[n.node_id]
                + c.mem_w_importance * imp_n[n.node_id]
                + c.mem_w_relevance * lex_n[n.node_id]
                + c.mem_w_semantic * sem_n[n.node_id]
                - inferred_pen
            )
            scored.append((total, n))

        scored.sort(key=lambda pair: pair[0], reverse=True)
        chosen = [n for _, n in scored[:k]]
        if touch:
            for n in chosen:
                n.last_accessed_ts = now
                self._access_counts[n.node_id] = self._access_counts.get(n.node_id, 0) + 1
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
