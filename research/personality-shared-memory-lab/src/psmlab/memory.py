"""Hierarchical on-device memory engine (pure Python research prototype).

Features:
  - layers L0-L6 with bounded working memory; pinned L6 never auto-forgotten;
  - linear-time inverted index retrieval (CJK bigrams + Latin words) with
    importance/emotion/recency/confidence/layer scoring;
  - consolidation: near-duplicate merge, repeated-fact semantic extraction,
    daily episodic -> long-term gist summaries; detail and gist separated;
  - explicit deletion propagates through summaries/derived records/index with
    monotonic deletion generations and tombstones preventing resurrection;
  - correction supersedes old facts without deleting history; self-recall updates
    retrieval counters/accessibility only, never confidence.
"""
from __future__ import annotations

from collections import deque
from hashlib import sha256
import json
import math
import re
import time
from typing import Any, Callable, Iterable

from .forgetting import ForgettingConfig, DAY_S, retention_score, should_archive
from .schema import (LAYER_LABELS, MemoryLayer, MemoryRecord, RetentionPolicy,
                     SourceType, clamp)

_WORD_RE = re.compile(r"[A-Za-z0-9_]+")
_CJK_RE = re.compile(r"[\u3040-\u30ff\u3400-\u9fff]+")


def tokenize(text: str) -> tuple[str, ...]:
    """CJK character bigrams plus lowercase Latin/digit words, deterministic."""
    if not text:
        return ()
    s = str(text).lower()
    out: list[str] = []
    for m in _WORD_RE.finditer(s):
        out.append(m.group(0))
    for m in _CJK_RE.finditer(s):
        run = m.group(0)
        if len(run) == 1:
            out.append(run)
        else:
            for i in range(len(run) - 1):
                out.append(run[i:i + 2])
    # dedupe preserve order
    return tuple(dict.fromkeys(out))


def _norm_text(text: str) -> str:
    return " ".join(str(text or "").split()).strip()


def _text_hash(text: str) -> str:
    return sha256(_norm_text(text).encode("utf-8")).hexdigest()[:16]


def _jaccard(a: set[str], b: set[str]) -> float:
    if not a or not b:
        return 0.0
    inter = len(a & b)
    if inter == 0:
        return 0.0
    return inter / (len(a | b))


class HierarchicalMemory:
    """In-process hierarchical memory with explicit deletion generations."""

    def __init__(self, working_cap: int = 64, cfg: ForgettingConfig | None = None,
                 now: float = 0.0) -> None:
        self.cfg = cfg or ForgettingConfig()
        self.working_cap = max(4, int(working_cap))
        self.deletion_generation: int = 0
        self.records: dict[str, MemoryRecord] = {}
        self.working: deque[MemoryRecord] = deque(maxlen=self.working_cap)
        self.index: dict[str, set[str]] = {}
        self.entity_index: dict[str, set[str]] = {}
        self.work_index: dict[str, set[str]] = {}
        self.tombstones: dict[str, dict[str, Any]] = {}
        self.deleted_events: set[str] = set()
        self.deleted_text_hashes: dict[str, str] = {}  # hash -> memory_id (no raw text)
        self._deleted_needles: list[str] = []  # only normalized deleted bodies for purge matching
        self.event_index: dict[str, str] = {}
        self.text_index: dict[str, str] = {}
        self._seq = 0
        self.deletion_hooks: list[Callable[[str, int, float], None]] = []
        self.stats: dict[str, int] = {
            "added": 0, "working_added": 0, "duplicates": 0, "merged": 0,
            "semantic_created": 0, "digests_created": 0, "archived": 0,
            "rehydrated": 0, "deleted": 0, "deletion_propagated": 0,
            "prevented_resurrections": 0, "retrieval_queries": 0,
            "retrieval_updates": 0, "corrections": 0,
        }
        self._now_hint = float(now)

    # ------------------------------------------------------------------ add
    def _next_seq(self) -> int:
        self._seq += 1
        return self._seq

    def _index_add(self, r: MemoryRecord) -> None:
        if r.archived or r.forgotten or r.merged_into:
            return
        for tok in r.tokens:
            self.index.setdefault(tok, set()).add(r.memory_id)
        for ent in r.entities:
            self.entity_index.setdefault(ent, set()).add(r.memory_id)
        if r.work:
            self.work_index.setdefault(r.work, set()).add(r.memory_id)

    def _index_remove(self, r: MemoryRecord) -> None:
        for tok in r.tokens:
            s = self.index.get(tok)
            if s is not None:
                s.discard(r.memory_id)
                if not s:
                    self.index.pop(tok, None)
        for ent in r.entities:
            s = self.entity_index.get(ent)
            if s is not None:
                s.discard(r.memory_id)
                if not s:
                    self.entity_index.pop(ent, None)
        if r.work:
            s = self.work_index.get(r.work)
            if s is not None:
                s.discard(r.memory_id)
                if not s:
                    self.work_index.pop(r.work, None)

    def _blocked_resurrection(self, r: MemoryRecord) -> bool:
        if r.memory_id in self.tombstones:
            return True
        if r.event_id in self.deleted_events:
            return True
        norm = _norm_text(r.text)
        if norm and _text_hash(norm) in self.deleted_text_hashes:
            return True
        if norm:
            for needle in self._deleted_needles:
                if len(needle) >= 6 and needle in norm:
                    return True
        return False

    def add(self, r: MemoryRecord, now: float | None = None) -> bool:
        """Add a record. Returns False for duplicates or blocked resurrections."""
        if r is None:
            return False
        if self._blocked_resurrection(r):
            self.stats["prevented_resurrections"] += 1
            return False
        # Default tokens derived from text and entities/tags.
        if not r.tokens:
            extra = " ".join(r.entities) + " " + " ".join(t.replace(":", " ") for t in r.tags)
            r.tokens = tokenize(r.text + " " + extra)
        norm = _norm_text(r.text)
        if r.layer <= int(MemoryLayer.L1_WORKING):
            r.creation_seq = self._next_seq()
            r.deletion_generation = self.deletion_generation
            r.tokens = tokenize(norm + " " + " ".join(r.entities))
            self.working.append(r)
            self.stats["working_added"] += 1
            return True
        if r.memory_id in self.records:
            self.stats["duplicates"] += 1
            return False
        # Exact/event duplicate: update evidence link instead of creating duplicates.
        norm = _norm_text(r.text)
        dup_id = self.event_index.get(r.event_id) if r.event_id else None
        if dup_id is None and norm:
            dup_id = self.text_index.get(f"{r.layer}|{r.kind}|{r.work}|{_text_hash(norm)}")
        existing = self.records.get(dup_id) if dup_id else None
        if existing is not None and not existing.merged_into and not existing.archived:
            if r.memory_id not in existing.supporting_evidence and r.memory_id != existing.memory_id:
                existing.supporting_evidence.append(r.memory_id)
            self.stats["duplicates"] += 1
            return False
        r.creation_seq = self._next_seq()
        r.deletion_generation = max(r.deletion_generation, self.deletion_generation)
        if r.layer == int(MemoryLayer.L6_PINNED) or r.pinned:
            r.pinned = True
            r.layer = int(MemoryLayer.L6_PINNED)
            r.retention_policy = RetentionPolicy.PINNED
            r.user_confirmation = True
            r.archived = False
            r.forgotten = False
        self.records[r.memory_id] = r
        if r.event_id:
            self.event_index[r.event_id] = r.memory_id
        if norm:
            self.text_index[f"{r.layer}|{r.kind}|{r.work}|{_text_hash(norm)}"] = r.memory_id
        self._index_add(r)
        self.stats["added"] += 1
        return True

    def pin(self, memory_id: str, now: float | None = None) -> bool:
        r = self.records.get(memory_id)
        if r is None or r.archived or r.forgotten:
            return False
        if r.pinned:
            return True
        self._index_remove(r)
        r.pinned = True
        r.layer = int(MemoryLayer.L6_PINNED)
        r.retention_policy = RetentionPolicy.PINNED
        r.user_confirmation = True
        r.archived = False
        r.forgotten = False
        r.accessibility = 1.0
        self._index_add(r)
        return True

    def rehydrate(self, memory_id: str) -> bool:
        """Explicit cold rehydration (never automatic); tombstones still block."""
        r = self.records.get(memory_id)
        if r is None or r.archived is False or r.merged_into or r.memory_id in self.tombstones:
            return False
        if r.deletion_generation < self.deletion_generation and r.memory_id in self.deleted_text_hashes.values():
            return False
        r.archived = False
        r.forgotten = False
        r.accessibility = min(1.0, max(r.accessibility, 0.35))
        self._index_add(r)
        self.stats["rehydrated"] += 1
        return True

    # ------------------------------------------------------------- retrieval
    def active_records(self) -> list[MemoryRecord]:
        return [r for r in self.records.values()
                if not r.archived and not r.forgotten and not r.merged_into]

    _LAYER_TAU = {0: 0.002, 1: 0.02, 2: 0.12, 3: 0.65, 4: 1.35, 5: 3.5, 6: float("inf")}
    _LAYER_BONUS = {2: 0.02, 3: 0.04, 4: 0.08, 5: 0.46, 6: 0.40}
    _SOURCE_W = {
        SourceType.USER_CONFIRMED: 1.0, SourceType.USER_SAID: 0.92, SourceType.OBSERVED: 0.88,
        SourceType.SIMULATED: 0.86, SourceType.SUMMARY: 0.78, SourceType.AI_OPINION: 0.68,
        SourceType.PREDICTION: 0.62, SourceType.AI_INFERENCE: 0.55, SourceType.SYSTEM: 0.5,
    }

    def _score(self, r: MemoryRecord, q_tokens: list[str], now: float,
               n_active: int, token_idf: dict[str, float]) -> float:
        r_tokens = r.tokens
        overlap = 0.0
        for t in q_tokens:
            if t in r_tokens:  # tuple membership is cheaper than building a set for <10 tokens
                overlap += token_idf.get(t, 1.0)
        if overlap <= 0.0 and not r.pinned:
            return 0.0
        norm = overlap / (1.0 + 0.025 * max(0, len(r_tokens) - len(q_tokens)))
        # Inlined hybrid retention score (hot path: avoids nested function calls per candidate).
        if r.pinned:
            ret = 1.0
        else:
            tau_factor = self._LAYER_TAU.get(r.layer, 1.0)
            if math.isinf(tau_factor):
                ret = 1.0
            else:
                age_s = now - r.timestamp
                elapsed_days = age_s / DAY_S if age_s > 0.0 else 0.0
                tau = self.cfg.half_life_days * tau_factor * (0.55 + 1.65 * r.importance
                                                               + 0.75 * r.emotional_salience) \
                    * (0.75 + 0.45 * r.confidence)
                if tau < 0.05:
                    tau = 0.05
                rec = (1.0 + elapsed_days / tau) ** (-self.cfg.power_beta)
                strength = 1.0
                if r.retrieval_count > 0:
                    strength = min(self.cfg.max_rehearsal_strength,
                                   1.0 + self.cfg.retrieval_boost * math.log1p(r.retrieval_count))
                ret = min(1.0, rec * strength)
        age_days = (now - r.timestamp) / DAY_S
        recency = math.exp(-age_days / 30.0) if age_days > 0.0 else 1.0
        source_bonus = (0.18 if r.user_confirmation else
                        (0.06 if (r.is_factual or (r.source == SourceType.SUMMARY and r.supporting_evidence))
                         else -0.10))
        layer_bonus = self._LAYER_BONUS.get(r.layer, 0.0)
        score = (2.4 * norm + 0.30 * r.importance + 0.20 * r.emotional_salience
                 + 0.12 * r.confidence + 0.18 * ret + 0.06 * recency
                 + source_bonus + layer_bonus
                 + 0.035 * math.log1p(r.retrieval_count))
        return score

    def retrieve_scored(self, query: str, now: float, limit: int = 10,
                        layers: Iterable[int] | None = None, work: str | None = None,
                        include_archived: bool = False, update_access: bool = True
                        ) -> list[tuple[MemoryRecord, float]]:
        self.stats["retrieval_queries"] += 1
        q_tokens = list(dict.fromkeys(tokenize(query)))
        layer_set = set(int(x) for x in layers) if layers is not None else None
        n_active = max(1, len(self.records))
        cand: set[str] = set()
        # Prefer rarer postings first for bounded candidate propagation.
        postings = [(len(self.index.get(t, ())), t) for t in q_tokens if t in self.index]
        postings.sort()
        cap_candidates = 500
        for _, t in postings:
            cand.update(self.index.get(t, ()))
            if len(cand) >= cap_candidates:
                break
        if not q_tokens:
            return []
        token_idf = {t: math.log(1.0 + n_active / (1.0 + len(self.index.get(t, ())))) for t in q_tokens}
        scored: list[tuple[MemoryRecord, float]] = []
        for mid in cand:
            r = self.records.get(mid)
            if r is None:
                continue
            if r.merged_into:
                continue
            if not include_archived and (r.archived or r.forgotten):
                continue
            if layer_set is not None and r.layer not in layer_set:
                continue
            if work is not None and r.work != work:
                continue
            sc = self._score(r, q_tokens, now, n_active, token_idf)
            if sc > 0.0:
                scored.append((r, sc))
        scored.sort(key=lambda x: (-x[1], x[0].memory_id))
        top = scored[:max(0, int(limit))]
        if update_access:
            for r, _ in top:
                r.retrieval_count += 1
                r.last_retrieved_at = now
                # accessibility is bounded priority, never confidence/truth.
                r.accessibility = clamp(min(1.5, max(r.accessibility, retention_score(r, now, "hybrid_adaptive", self.cfg))
                                             + 0.025), 0.0, 1.5)
                self.stats["retrieval_updates"] += 1
        return top

    def retrieve(self, query: str, now: float, limit: int = 10,
                 layers: Iterable[int] | None = None, work: str | None = None,
                 include_archived: bool = False, update_access: bool = True) -> list[MemoryRecord]:
        return [r for r, _ in self.retrieve_scored(query, now, limit, layers, work,
                                                   include_archived, update_access)]

    def reconstruct(self, memory_id: str, context_note: str, now: float) -> bool:
        """Recall in a new context: records context link, never raises confidence."""
        r = self.records.get(memory_id)
        if r is None or r.memory_id in self.tombstones or r.archived or r.merged_into:
            return False
        r.reconstruction_count += 1
        r.last_retrieved_at = now
        if context_note and context_note not in r.related_memories and len(r.related_memories) < 24:
            r.related_memories.append(context_note)
        return True

    # ---------------------------------------------------------- consolidation
    def consolidate(self, now: float, similarity_threshold: float = 0.86,
                    max_pairs_per_bucket: int = 80) -> dict[str, int]:
        """Merge duplicates, extract semantic facts, create daily gist summaries."""
        created_sem = 0
        merged = 0
        digests = 0
        active = self.active_records()
        # 1) semantic extraction: repeated explicit fact/pref tags -> L5 gist.
        fact_groups: dict[tuple[str, str, str], list[MemoryRecord]] = {}
        for r in active:
            if r.layer >= int(MemoryLayer.L5_SEMANTIC):
                continue
            for tag in r.tags:
                if tag.startswith("fact:") or tag.startswith("pref:"):
                    key = (r.work, r.person, tag)
                    fact_groups.setdefault(key, []).append(r)
        for (work, person, tag), group in fact_groups.items():
            if len(group) < 2:
                continue
            # already represented?
            existing = [r for r in self.records.values()
                        if r.layer == int(MemoryLayer.L5_SEMANTIC) and tag in r.tags
                        and r.work == work and r.person == person and not r.merged_into]
            if existing:
                # stitch any new evidence into existing gist
                ex = existing[0]
                for g in group:
                    if g.memory_id not in ex.supporting_evidence:
                        ex.supporting_evidence.append(g.memory_id)
                continue
            group_sorted = sorted(group, key=lambda r: r.timestamp)
            latest = group_sorted[-1]
            factual = [g for g in group_sorted if g.is_factual]
            value = tag.split("=", 1)[1] if "=" in tag else (tag.split(":", 1)[1] if ":" in tag else latest.text)
            conf = sum(g.confidence for g in group_sorted) / len(group_sorted)
            if factual:
                conf = min(0.98, max(g.confidence for g in factual) + 0.03)
            sem = MemoryRecord(
                memory_id=f"sem:{work}:{person}:{tag}:{len(self.records)}",
                event_id=f"sem-ev:{tag}:{latest.event_id}",
                timestamp=now,
                source=SourceType.SUMMARY,
                confidence=clamp(conf, 0.0, 0.98),
                emotional_salience=max(g.emotional_salience for g in group_sorted),
                importance=max(g.importance for g in group_sorted),
                novelty=0.2,
                layer=int(MemoryLayer.L5_SEMANTIC),
                text=f"{value}（{len(group_sorted)}件の根拠から要約）",
                kind="semantic",
                work=work, person=person,
                entities=tuple(sorted({e for g in group_sorted for e in g.entities})),
                supporting_evidence=[g.memory_id for g in group_sorted if g.memory_id in self.records],
                related_memories=[g.memory_id for g in group_sorted[:4]],
                tokens=tokenize(f"{value} {tag}"),
                user_confirmation=any(g.user_confirmation for g in group_sorted),
                retention_policy=RetentionPolicy.SEMANTIC,
                tags=(tag, "gist") + tuple(t for t in latest.tags if t.startswith("fact:") or t.startswith("pref:")),
                accessibility=0.9,
            )
            if self.add(sem):
                created_sem += 1
                for g in group_sorted:
                    if g.memory_id not in sem.related_memories and len(g.related_memories) < 24:
                        g.related_memories.append(sem.memory_id)
        # 2) near-duplicate merge within coarse buckets (work, layer, kind).
        buckets: dict[tuple[str, int, str], list[MemoryRecord]] = {}
        for r in self.active_records():
            if r.layer >= int(MemoryLayer.L5_SEMANTIC) or r.layer == int(MemoryLayer.L2_SESSION):
                continue
            buckets.setdefault((r.work, r.layer, r.kind), []).append(r)
        for key, items in buckets.items():
            if len(items) < 2:
                continue
            items = sorted(items, key=lambda r: (r.timestamp, r.memory_id))
            # cap comparisons in linear window to stay fast on large stores
            limit_items = items[-max_pairs_per_bucket:]
            sets = {r.memory_id: set(r.tokens) for r in limit_items}
            for i in range(len(limit_items)):
                a = limit_items[i]
                if a.merged_into:
                    continue
                for j in range(i + 1, len(limit_items)):
                    b = limit_items[j]
                    if b.merged_into:
                        continue
                    # Distinct explicitly labelled shared moments / facts are not
                    # duplicates even when boilerplate tokens overlap.
                    al, bl = a.get_tag("humor_label"), b.get_tag("humor_label")
                    if (al or bl) and al != bl:
                        continue
                    if a.user_confirmation != b.user_confirmation and a.source != b.source:
                        continue
                    if _jaccard(sets[a.memory_id], sets[b.memory_id]) >= similarity_threshold:
                        if b.memory_id not in a.supporting_evidence:
                            a.supporting_evidence.append(b.memory_id)
                        a.importance = max(a.importance, b.importance)
                        a.emotional_salience = max(a.emotional_salience, b.emotional_salience)
                        a.confidence = max(a.confidence, b.confidence)
                        b.merged_into = a.memory_id
                        b.archived = True
                        self._index_remove(b)
                        merged += 1
        # 3) daily digest: archive low-priority day episodes into a grounded summary.
        day_groups: dict[tuple[str, int], list[MemoryRecord]] = {}
        for r in self.active_records():
            if r.layer == int(MemoryLayer.L3_DAILY_EPISODIC) and r.kind == "episode":
                day = int(r.timestamp // DAY_S)
                day_groups.setdefault((r.work, day), []).append(r)
        for (work, day), group in day_groups.items():
            if len(group) < 3:
                continue
            tag = f"digest:day={work}:{day}"
            if any(tag in r.tags and not r.merged_into for r in self.records.values()):
                continue
            top = sorted(group, key=lambda r: (-(0.6 * r.importance + 0.4 * r.emotional_salience), r.memory_id))[:6]
            ids = [r.memory_id for r in top]
            text = " / ".join(_norm_text(r.text)[:48] for r in top)
            digest = MemoryRecord(
                memory_id=f"digest:{work}:{day}:{len(self.records)}",
                event_id=f"digest-ev:{work}:{day}",
                timestamp=min(now, (day + 1) * DAY_S),
                source=SourceType.SUMMARY,
                confidence=min(r.confidence for r in top) * 0.95,
                emotional_salience=max(r.emotional_salience for r in top),
                importance=max(r.importance for r in top),
                novelty=0.2,
                layer=int(MemoryLayer.L4_LONG_TERM_EPISODIC),
                text=text,
                kind="digest",
                work=work,
                supporting_evidence=ids,
                related_memories=ids[:4],
                retention_policy=RetentionPolicy.SEMANTIC if max(r.importance for r in top) >= 0.7 else RetentionPolicy.EPISODIC,
                tags=(tag, "gist"),
            )
            if self.add(digest):
                digests += 1
                for r in group:
                    if r.kind == "episode":
                        self._index_remove(r)
                        r.archived = True
                        r.merged_into = digest.memory_id
                        self.stats["archived"] += 1
        self.stats["merged"] += merged
        self.stats["semantic_created"] += created_sem
        self.stats["digests_created"] += digests
        return {"semantic_created": created_sem, "merged": merged, "digests_created": digests}

    # --------------------------------------------------------------- deletion
    def add_deletion_hook(self, hook: Callable[[str, int, float], None]) -> None:
        self.deletion_hooks.append(hook)

    def _tombstone(self, r: MemoryRecord, generation: int, reason: str, now: float) -> None:
        norm = _norm_text(r.text)
        self.tombstones[r.memory_id] = {
            "memory_id": r.memory_id, "event_id": r.event_id, "generation": generation,
            "deleted_at": now, "reason": reason, "text_hash": _text_hash(norm) if norm else "",
            "layer": r.layer, "pinned": r.pinned,
        }
        if r.event_id:
            self.deleted_events.add(r.event_id)
        if norm:
            self.deleted_text_hashes[_text_hash(norm)] = r.memory_id
            if len(norm) >= 6 and norm not in self._deleted_needles:
                self._deleted_needles.append(norm)
        self._index_remove(r)

    def delete(self, memory_id: str, now: float, reason: str = "user_delete") -> int:
        """Explicit delete; propagates to derived/summaries/mentions; bumps generation."""
        if memory_id not in self.records and memory_id not in self.tombstones:
            return 0
        self.deletion_generation += 1
        gen = self.deletion_generation
        closure: set[str] = set()
        queue: deque[str] = deque([memory_id])
        while queue:
            mid = queue.popleft()
            if mid in closure:
                continue
            r = self.records.get(mid)
            if r is None:
                continue
            closure.add(mid)
            # derived children referencing mid through any evidence/derivation/
            # related/supersedes/merged links, or repeating exact deleted body.
            needle = _norm_text(r.text)
            for other in list(self.records.values()):
                oid = other.memory_id
                if oid in closure:
                    continue
                if (mid in other.supporting_evidence or mid in other.derived_from
                        or mid in other.related_memories or other.supersedes == mid
                        or other.merged_into == mid):
                    queue.append(oid)
                elif needle and len(needle) >= 6 and other.layer >= int(MemoryLayer.L4_LONG_TERM_EPISODIC) \
                        and needle in _norm_text(other.text):
                    queue.append(oid)
        removed = 0
        for mid in list(closure):
            r = self.records.pop(mid, None)
            if r is None:
                continue
            # purge from working memory too
            for w in list(self.working):
                if w.memory_id == mid:
                    self.working.remove(w)
            self.event_index.pop(r.event_id, None)
            norm = _norm_text(r.text)
            norm_key_prefix = f"{r.layer}|{r.kind}|{r.work}|"
            if norm and norm_key_prefix + _text_hash(norm) in self.text_index:
                self.text_index.pop(norm_key_prefix + _text_hash(norm), None)
            self._tombstone(r, gen, reason, now)
            removed += 1
            self.stats["deleted"] += 1
        # Scrub references from surviving records so deleted ids do not linger.
        closure_set = set(closure)
        for r in self.records.values():
            r.related_memories = [x for x in r.related_memories if x not in closure_set]
            r.supporting_evidence = [x for x in r.supporting_evidence if x not in closure_set]
            r.derived_from = [x for x in r.derived_from if x not in closure_set]
            if r.supersedes in closure_set:
                r.supersedes = ""
            if r.merged_into in closure_set:
                r.merged_into = ""
        self.stats["deletion_propagated"] += max(0, removed - 1)
        for hook in list(self.deletion_hooks):
            try:
                hook(memory_id, gen, now)
            except Exception:
                pass
        return removed

    def delete_work(self, work: str, now: float, reason: str = "delete_work") -> int:
        ids = [r.memory_id for r in self.records.values() if r.work == work]
        total = 0
        for mid in ids:
            if mid in self.records:
                total += self.delete(mid, now, reason)
        return total

    def purge_text(self, text: str, now: float, reason: str = "purge_text") -> int:
        """Delete any active record whose body repeats the given text."""
        needle = _norm_text(text)
        if len(needle) < 3:
            return 0
        ids = [r.memory_id for r in self.records.values()
               if needle in _norm_text(r.text) or _text_hash(needle) == _text_hash(r.text)]
        total = 0
        for mid in ids:
            if mid in self.records:
                total += self.delete(mid, now, reason)
        return total

    # ---------------------------------------------------------------- correct
    def correct(self, old_id: str, replacement: MemoryRecord, now: float) -> bool:
        old = self.records.get(old_id)
        if old is None or old_id in self.tombstones:
            return False
        replacement.memory_id = replacement.memory_id or f"corr:{old_id}:{self._seq + 1}"
        replacement.event_id = replacement.event_id or f"corr-ev:{old.event_id}:{self._seq + 1}"
        replacement.timestamp = replacement.timestamp if replacement.timestamp else now
        replacement.contradiction = list(dict.fromkeys(replacement.contradiction + [old_id]))
        replacement.supersedes = old_id
        replacement.source = replacement.source or SourceType.USER_SAID
        replacement.user_confirmation = True
        replacement.confidence = max(replacement.confidence, 0.9)
        replacement.deletion_generation = self.deletion_generation
        replacement.tokens = replacement.tokens or tokenize(replacement.text + " " + " ".join(replacement.entities))
        if self._blocked_resurrection(replacement):
            self.stats["prevented_resurrections"] += 1
            return False
        self.records[replacement.memory_id] = replacement
        if replacement.event_id:
            self.event_index[replacement.event_id] = replacement.memory_id
        nrep = _norm_text(replacement.text)
        if nrep:
            self.text_index[f"{replacement.layer}|{replacement.kind}|{replacement.work}|{_text_hash(nrep)}"] = replacement.memory_id
        self._index_add(replacement)
        self.stats["added"] += 1
        self.stats["corrections"] += 1
        # old fact remains as contradicted history but is excluded from active retrieval
        old.contradiction = list(dict.fromkeys(old.contradiction + [replacement.memory_id]))
        old.archived = True
        old.merged_into = replacement.memory_id
        old.retention_policy = RetentionPolicy.EPISODIC
        self._index_remove(old)
        # any gist derived solely from old evidence gets archived for recomputation
        for r in self.records.values():
            if old_id in r.supporting_evidence and r.layer == int(MemoryLayer.L5_SEMANTIC):
                r.archived = True
                self._index_remove(r)
        return True

    # -------------------------------------------------------------- forgetting
    def apply_forgetting(self, now: float, model: str = "hybrid_adaptive") -> dict[str, int]:
        archived = 0
        updated = 0
        for r in list(self.records.values()):
            if r.merged_into or r.archived or r.forgotten:
                continue
            if r.pinned:
                r.accessibility = 1.0
                continue
            score = retention_score(r, now, model, self.cfg)
            r.accessibility = clamp(score, 0.0, 1.5)
            updated += 1
            if should_archive(r, now, model, self.cfg):
                r.archived = True
                r.forgotten = True
                self._index_remove(r)
                archived += 1
        self.stats["archived"] += archived
        return {"archived": archived, "updated": updated}

    def flush_working(self, now: float, session_key: str = "session") -> MemoryRecord | None:
        """Fold L0/L1 working items into one L2 session summary (grounded ids)."""
        if not self.working:
            return None
        items = list(self.working)
        self.working.clear()
        ids = [r.memory_id for r in items]
        text = " / ".join(_norm_text(r.text)[:40] for r in items if r.text)[:240]
        rec = MemoryRecord(
            memory_id=f"session:{session_key}:{self._seq + 1}",
            event_id=f"session-ev:{session_key}:{self._seq + 1}",
            timestamp=now, source=SourceType.SUMMARY,
            confidence=min(r.confidence for r in items) * 0.92,
            emotional_salience=max(r.emotional_salience for r in items),
            importance=max(r.importance for r in items), novelty=0.2,
            layer=int(MemoryLayer.L2_SESSION), text=text, kind="session",
            supporting_evidence=ids, retention_policy=RetentionPolicy.SESSION,
            tags=(f"session:{session_key}",),
        )
        self.add(rec, now)
        return rec

    # ---------------------------------------------------------------- metrics
    def counts(self) -> dict[str, Any]:
        active = archived = 0
        by_layer: dict[str, int] = {}
        for r in self.records.values():
            key = LAYER_LABELS.get(r.layer, str(r.layer))
            if not r.merged_into:
                by_layer[key] = by_layer.get(key, 0) + 1
            if r.merged_into or r.archived or r.forgotten:
                archived += 1
            else:
                active += 1
        return {
            "records": len(self.records), "active": active, "archived_or_merged": archived,
            "working": len(self.working), "tombstones": len(self.tombstones),
            "deletion_generation": self.deletion_generation,
            "by_layer": by_layer, "stats": dict(self.stats),
            "index_terms": len(self.index),
        }

    def estimate_storage_bytes(self) -> int:
        total = 0
        for r in self.records.values():
            total += 180 + len(r.text.encode("utf-8")) + 24 * len(r.tokens) + 8 * len(r.supporting_evidence)
            total += 16 * (len(r.related_memories) + len(r.entities) + len(r.tags))
        total += sum(len(s) * 8 + 64 for s in self.index.values())
        total += len(self.tombstones) * 120
        return total

    def export_ids(self) -> list[str]:
        return sorted(self.records.keys())

    def snapshot_digest(self) -> str:
        h = sha256()
        for mid in sorted(self.records):
            r = self.records[mid]
            h.update(f"{mid}|{r.layer}|{r.archived}|{r.merged_into}|{r.text}|{r.confidence:.6f}|{r.retrieval_count}".encode("utf-8"))
        return h.hexdigest()
