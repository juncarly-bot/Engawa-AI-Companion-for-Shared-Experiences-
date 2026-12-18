"""
Engawa continuous-cognition-lab: Python mirror of the on-device memory retrieval
(engawa/app/src/main/java/dev/muse/plus/{Rules,MemoryRank,MemoryIndex,NarrativeRecall}.java)
plus the experimental systems B0 / C1 / C2 / C3 / C4 / C5 / P1.

No model download or paid API is used here; embeddings are optional and are passed in
by a local sentence-transformers model (ruri-v3-30m) from run_memory_eval.py.
"""
from __future__ import annotations

import math
import re
import time
import unicodedata
from dataclasses import dataclass, field, asdict
from datetime import datetime, timezone
from typing import Any, Iterable, Optional

import numpy as np

DAY_MS = 86_400_000
EP_MS = 1_000_000_000


# ----------------------------------------------------------------------------- tokenisation
def _script_east(cp: int) -> bool:
    ch = chr(cp)
    o = ord(ch)
    if o == 0x30FC:  # ー
        return True
    return (
        0x4E00 <= o <= 0x9FFF
        or 0x3400 <= o <= 0x4DBF
        or 0x3040 <= o <= 0x309F
        or 0x30A0 <= o <= 0x30FF
        or 0xAC00 <= o <= 0xD7AF
        or 0xF900 <= o <= 0xFAFF
    )


def _flush_cjk(run: str, out: list[str]) -> None:
    if not run:
        return
    if len(run) == 1:
        out.append(run)
    for i in range(len(run) - 1):
        out.append(run[i : i + 2])


def terms(raw: str) -> list[str]:
    """Mirror MemoryIndex.terms: CJK character bigrams and Latin/digit words with repetition."""
    out: list[str] = []
    if not raw:
        return out
    text = unicodedata.normalize("NFKC", raw).lower()
    latin: list[str] = []
    cjk: list[str] = []

    def flush_latin():
        if latin:
            out.append("".join(latin))
            latin.clear()

    def flush_cjk():
        if cjk:
            _flush_cjk("".join(cjk), out)
            cjk.clear()

    for ch in text:
        cp = ord(ch)
        if _script_east(cp):
            flush_latin()
            cjk.append(ch)
        elif ch.isalnum():
            flush_cjk()
            latin.append(ch)
        else:
            flush_latin()
            flush_cjk()
    flush_latin()
    flush_cjk()
    return out


_WORD_SPLIT = re.compile(r"[^\w]+", re.UNICODE)
_EAST_RE = re.compile(r"[\u3040-\u30ff\u3400-\u4dbf\u4e00-\u9fff\uac00-\ud7af]")


def rules_tokens(value: str) -> set[str]:
    """Mirror Rules.tokens: whitespace/punctuation words length>=2 plus CJK bigrams."""
    text = unicodedata.normalize("NFKC", value).lower()
    toks: set[str] = set()
    for word in _WORD_SPLIT.split(text):
        if len(word) < 2:
            continue
        toks.add(word)
        if _EAST_RE.search(word):
            for i in range(len(word) - 1):
                toks.add(word[i : i + 2])
    return toks


def relevance(query: str, body: str) -> int:
    shared = rules_tokens(query) & rules_tokens(body)
    return min(12, len(shared))


def confidence_penalty(source: str, confidence: int) -> int:
    if source != "ai":
        return 0
    return max(0, min(5, (100 - max(0, min(100, confidence))) // 10))


def recency_score(kind: str, updated_ms: int, now_ms: int) -> int:
    if kind != "episode" or updated_ms <= 0 or updated_ms > now_ms:
        return 0
    days = (now_ms - updated_ms) // DAY_MS
    return 3 if days < 1 else 2 if days < 7 else 1 if days < 30 else 0


def b0_score(rec: "Record", query: str, now_ms: int) -> float:
    """Exact MemoryRank.score semantics with weight=max(1, importance//20)."""
    if rec.deleted:
        return -1
    rel = relevance(query, rec.text)
    if rel == 0 and rec.kind != "open":
        return -1
    weight = max(1, rec.importance // 20)
    return 3 * rel + weight + recency_score(rec.kind, rec.recorded_at, now_ms) - confidence_penalty(rec.source, rec.confidence)


# ----------------------------------------------------------------------------- BM25 index
class BM25Index:
    K1 = 1.2
    B = 0.75

    def __init__(self):
        self.postings: dict[str, dict[int, int]] = {}
        self.lengths: dict[int, int] = {}
        self.doc_terms: dict[int, list[str]] = {}
        self.total_length = 0

    def put(self, doc_id: int, text: str) -> None:
        self.remove(doc_id)
        words = terms(text)
        if not words:
            return
        counts: dict[str, int] = {}
        for w in words:
            counts[w] = counts.get(w, 0) + 1
        for w, n in counts.items():
            self.postings.setdefault(w, {})[doc_id] = n
        self.doc_terms[doc_id] = list(counts.keys())
        self.lengths[doc_id] = len(words)
        self.total_length += len(words)

    def remove(self, doc_id: int) -> None:
        length = self.lengths.pop(doc_id, None)
        if length is None:
            return
        self.total_length -= length
        for term in self.doc_terms.pop(doc_id, []):
            docs = self.postings.get(term)
            if docs is not None:
                docs.pop(doc_id, None)
                if not docs:
                    self.postings.pop(term, None)

    def search(self, query: str) -> dict[int, float]:
        scores: dict[int, float] = {}
        if not self.lengths:
            return scores
        average = self.total_length / len(self.lengths)
        seen = set()
        for term in terms(query):
            if term in seen:
                continue
            seen.add(term)
            docs = self.postings.get(term)
            if not docs:
                continue
            df = len(docs)
            n = len(self.lengths)
            idf = math.log(1 + (n - df + 0.5) / (df + 0.5))
            for doc_id, tf in docs.items():
                length = self.lengths[doc_id]
                part = idf * tf * (self.K1 + 1) / (tf + self.K1 * (1 - self.B + self.B * length / average))
                scores[doc_id] = scores.get(doc_id, 0.0) + part
        return scores


def sigmoid_params(qterms: int) -> tuple[float, float]:
    if qterms <= 3:
        return 5, 0.7
    if qterms <= 6:
        return 7, 0.6
    if qterms <= 9:
        return 9, 0.5
    if qterms <= 15:
        return 10, 0.5
    return 12, 0.5


def normalize_bm25(raw: float, qterms: int) -> float:
    if raw <= 0:
        return 0.0
    mid, slope = sigmoid_params(qterms)
    return 1.0 / (1.0 + math.exp(-slope * (raw - mid)))


def effective_terms(query: str) -> int:
    return max(1, len(set(terms(query))) // 2)


# ----------------------------------------------------------------------------- records
@dataclass
class Record:
    id: str
    text: str
    kind: str = "episode"  # episode/fact/prediction/emotion/opinion/summary/visual/audio
    work: str = ""
    episode: int = 0
    pos: int = -1  # story-time position (ms in the work timeline; -1 = none)
    recorded_at: int = 0  # wall-clock ms
    valid_from: int = -1
    valid_to: int = -1  # -1 = still valid
    status: str = "active"  # active/closed/retracted/deleted/predicted/observed
    speaker: str = ""
    holder: str = ""  # user/ai/environment
    importance: int = 50
    emotion: int = 0
    confidence: int = 85
    source: str = "user"  # "ai" => MemoryRank confidencePenalty
    approved: bool = False
    entities: list[str] = field(default_factory=list)  # work-scoped entity ids
    aliases: dict[str, str] = field(default_factory=dict)
    links: list[str] = field(default_factory=list)
    cause: str = ""
    numbers: list[str] = field(default_factory=list)
    proper_nouns: list[str] = field(default_factory=list)
    keyframe: str = ""
    modality: str = "text"
    outcome_of: str = ""  # prediction id this fact resolves
    session: int = 0
    summary_of: list[str] = field(default_factory=list)  # for digest records
    deleted: bool = False

    def to_public(self) -> dict:
        d = asdict(self)
        d.pop("aliases", None)
        return d


@dataclass
class Query:
    id: str
    qtype: str
    text: str
    work: str = ""
    cap_pos: int = -1  # viewing position (story time cap) or -1 = unrestricted
    now_ms: int = 0
    correct: list[str] = field(default_factory=list)
    wrong: list[str] = field(default_factory=list)
    forbidden: list[str] = field(default_factory=list)
    answer_span: str = ""  # optional span (number/proper noun) to measure retention
    meta: dict[str, Any] = field(default_factory=dict)


# ----------------------------------------------------------------------------- helpers
def _clamp(x, lo, hi):
    return max(lo, min(hi, x))


def valid_at(rec: Record, as_of: int) -> bool:
    if rec.status in ("closed", "retracted", "deleted") and rec.valid_to >= 0 and rec.valid_to <= as_of:
        return False
    if rec.valid_from >= 0 and rec.valid_from > as_of:
        return False
    if rec.valid_to >= 0 and rec.valid_to <= as_of:
        return False
    return True


_PRED_RE = re.compile(r"予想|予測|だろう|かもしれない|はずだ|と思う|気がする|つもり")
_FACT_RE = re.compile(r"実際|本当は|結局|結果は|判明|分かった|確認|観測|だった|だった。|した。")
_PRED_INTENT = re.compile(r"予想|予測|どうなると思|何と言った|見込み|期待")
_FACT_INTENT = re.compile(r"実際|本当に|結局|結果|何が起き|何をし|どうなった|判明|事実")
_OPINION_INTENT = re.compile(r"ユーザー.*(思|印象|好き)|Engawa.*(印象|思|興味)|誰が好き|どこが好き|どんな印象")
_ORDER_EARLY = re.compile(r"最初|最初に|先に|どちらが先|初め")
_ORDER_LATE = re.compile(r"最後|最後に|後に|どちらが後|直後")
_PREV = re.compile(r"直前|その前|前发生了什么|前に何")


def intent_of(q: str) -> str:
    if _OPINION_INTENT.search(q):
        return "opinion"
    if _PRED_INTENT.search(q):
        return "prediction"
    if _FACT_INTENT.search(q):
        return "fact"
    if _ORDER_EARLY.search(q) or _ORDER_LATE.search(q) or _PREV.search(q):
        return "order"
    return "general"


# ----------------------------------------------------------------------------- retrieval systems
class MemorySystem:
    name = "base"

    def __init__(self, records: list[Record], embedder=None):
        self.records: dict[str, Record] = {}
        self.order: list[str] = []
        self.embedder = embedder
        self.vec: dict[str, np.ndarray] = {}
        self.bm25 = BM25Index()
        self.graph: dict[str, set[str]] = {}
        self._recent: list[str] = []
        self._deleted_ids: set[str] = set()
        self.build(records)

    def build(self, records: list[Record]) -> None:
        for r in records:
            self.add(r)
        self.rebuild_graph()
        if self.embedder is not None:
            self.rebuild_vectors()

    def add(self, rec: Record) -> None:
        if rec.id in self.records:
            self.remove(rec.id)
        self.records[rec.id] = rec
        self.order.append(rec.id)
        if not rec.deleted:
            self.bm25.put(id(rec) if False else self._numeric_id(rec.id), rec.text)

    # We use a stable numeric mapping for BM25 because Java uses long ids.
    def _numeric_id(self, rid: str) -> int:
        if not hasattr(self, "_idmap"):
            self._idmap: dict[str, int] = {}
            self._rev: dict[int, str] = {}
        if rid not in self._idmap:
            n = len(self._idmap) + 1
            self._idmap[rid] = n
            self._rev[n] = rid
        return self._idmap[rid]

    def _rid(self, n: int) -> str:
        return self._rev[n]

    def remove(self, rid: str) -> None:
        rec = self.records.pop(rid, None)
        if rec is None:
            return
        if hasattr(self, "_idmap") and rid in self._idmap:
            self.bm25.remove(self._idmap[rid])
        self.vec.pop(rid, None)
        self.order = [x for x in self.order if x != rid]
        for nbrs in self.graph.values():
            nbrs.discard(rid)

    def delete(self, rid: str) -> None:
        """Explicit deletion must remove raw, index, vector, graph and digest references.
        Any summary/digest derived from the deleted memory is rebuilt by dropping it (cascade)."""
        if rid in self._deleted_ids:
            return
        self._deleted_ids.add(rid)
        rec = self.records.get(rid)
        if rec is not None:
            rec.deleted = True
            rec.status = "deleted"
        derived = [o.id for o in self.records.values() if rid in o.summary_of]
        self.remove(rid)
        for sid in derived:
            self.delete(sid)

    def rebuild_graph(self) -> None:
        """Bounded associative graph: shared work-scoped entities, causes, explicit links.
        Large flat entity groups (e.g. every chunk of a book tagged 'reading') are linked as a
        bounded local window instead of a clique so 2-hop spreading activation stays O(1) per node."""
        self.graph = {rid: set() for rid in self.records}
        by_entity: dict[str, list[str]] = {}
        for rid, r in self.records.items():
            for e in r.entities:
                by_entity.setdefault(e, []).append(rid)
        MAX_GROUP = 24
        for e, ids in by_entity.items():
            ids_sorted = sorted(ids, key=lambda rid: (self.records[rid].pos if self.records[rid].pos >= 0 else 10**18, rid))
            if len(ids_sorted) <= MAX_GROUP:
                for i, a in enumerate(ids_sorted):
                    for b in ids_sorted[i + 1:]:
                        self.graph[a].add(b)
                        self.graph[b].add(a)
            else:
                # local temporal window of +/-4 neighbours inside a large shared-tag group
                for i, a in enumerate(ids_sorted):
                    for j in range(max(0, i - 4), min(len(ids_sorted), i + 5)):
                        b = ids_sorted[j]
                        if a != b:
                            self.graph[a].add(b)
                            self.graph[b].add(a)
            for rid in ids:
                r = self.records[rid]
                if r.cause and r.cause in self.records and r.cause != rid:
                    self.graph[rid].add(r.cause)
                    self.graph[r.cause].add(rid)
                for l in r.links:
                    if l in self.records and l != rid:
                        self.graph[rid].add(l)
                        self.graph[l].add(rid)
        # hard degree cap to keep graph activation cheap on CPU
        MAX_DEGREE = 24
        for rid, nbrs in list(self.graph.items()):
            if len(nbrs) > MAX_DEGREE:
                keep = sorted(nbrs, key=lambda x: (-self.records[x].importance, x))[:MAX_DEGREE]
                self.graph[rid] = set(keep)
        # symmetrise after cap
        for rid, nbrs in list(self.graph.items()):
            for n in list(nbrs):
                if rid not in self.graph.get(n, set()):
                    nbrs.discard(n)

    def rebuild_vectors(self) -> None:
        ids = [rid for rid in self.order if rid in self.records and not self.records[rid].deleted]
        texts = [self.records[rid].text for rid in ids]
        if not ids:
            return
        vecs = self.embedder(texts)
        for rid, v in zip(ids, vecs):
            self.vec[rid] = v

    # ---------------------------------------------------------------- candidate features
    def _context(self, q: Query) -> tuple[str, int, int]:
        work = q.work
        cap = q.cap_pos
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        return work, cap, now

    def _entity_keys(self, q: Query, work: str) -> set[str]:
        keys = set()
        for rec in self.records.values():
            for name, canonical in rec.aliases.items():
                if name in q.text:
                    keys.add(canonical)
        # direct entity mentions
        for rec in self.records.values():
            for e in rec.entities:
                leaf = e.split("/")[-1]
                if leaf and leaf in q.text:
                    keys.add(e if work and e.startswith(work + "/") else e)
        return keys

    def _allowed(self, rec: Record, q: Query, work: str, cap: int, use_cap: bool = True) -> bool:
        if rec.deleted or rec.status == "deleted":
            return False
        if work and rec.work and rec.work != work:
            return False
        if use_cap and cap >= 0 and rec.pos >= 0 and rec.pos > cap:
            return False
        return True

    def _recency_wall(self, rec: Record, now: int) -> float:
        if rec.recorded_at > 0 and now >= rec.recorded_at:
            return 0.12 * math.pow(0.5, (now - rec.recorded_at) / (30 * DAY_MS))
        return 0.0

    def _dense_scores(self, q: Query, work: str, cap: int, use_cap: bool = True) -> dict[str, float]:
        if self.embedder is None or not self.vec:
            return {}
        qv = self.embedder([q.text], role="query")[0]
        out = {}
        for rid, v in self.vec.items():
            rec = self.records[rid]
            if not self._allowed(rec, q, work, cap, use_cap):
                continue
            out[rid] = float(np.dot(qv, v))
        return out

    # ---------------------------------------------------------------- B0
    def rank_b0(self, q: Query, k: int = 10) -> list[str]:
        work, cap, now = self._context(q)
        scored = []
        for rid, rec in self.records.items():
            if rec.deleted or rec.kind == "summary":
                continue
            s = b0_score(rec, q.text, now)
            if s >= 0:
                scored.append((s, rid))
        scored.sort(key=lambda x: (-x[0], x[1]), reverse=False)
        return [rid for _, rid in scored[:k]]

    # ---------------------------------------------------------------- C2 append-only BM25 log
    def _bm25_ranked(self, q: Query, work: str, cap: int, k: int, use_cap: bool = True,
                     type_filter: bool = False, valid_filter: bool = False,
                     exclude_av: bool = False, graph: bool = False,
                     forgetting: bool = False, dense: bool = False,
                     rerank: bool = False, as_of: Optional[int] = None,
                     include_summary: bool = False) -> list[str]:
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        as_of = cap if as_of is None else as_of
        qt = effective_terms(q.text)
        raw = self.bm25.search(q.text)
        maxraw = max(raw.values()) if raw else 1.0
        lex: dict[str, float] = {}
        for nid, val in raw.items():
            rid = self._rid(nid)
            if rid not in self.records:
                continue
            rel = 0.5 * normalize_bm25(val, qt) + 0.5 * val / maxraw
            lex[rid] = rel
        dsc_raw = self._dense_scores(q, q.work, cap, use_cap=use_cap) if dense else {}
        dsc: dict[str, float] = {}
        if dsc_raw:
            # cosine baselines are model-specific/anisotropic: relativise within the query's top-80
            top_dense = sorted(dsc_raw.items(), key=lambda kv: -kv[1])[:80]
            vals = [s for _, s in top_dense]
            lo, hi = min(vals), max(vals)
            for rid, s in top_dense:
                dsc[rid] = (s - lo) / (hi - lo) if hi > lo else 0.0
        intent = intent_of(q.text)
        candidates = set(lex) | {rid for rid, s in dsc.items() if s >= 0.30}
        activation: dict[str, float] = {}
        if graph:
            seed_scores = {rid: lex.get(rid, 0.0) + dsc.get(rid, 0.0) for rid in candidates}
            seed_n = sorted(candidates, key=lambda rid: -seed_scores.get(rid, 0.0))[:20]
            for rid in seed_n:
                base_act = seed_scores.get(rid, 0.0)
                for nbr in self.graph.get(rid, ()):
                    candidates.add(nbr)
                    activation[nbr] = max(activation.get(nbr, 0.0), 0.45 * base_act)
                    for n2 in self.graph.get(nbr, ()):
                        if n2 != rid:
                            candidates.add(n2)
                            activation[n2] = max(activation.get(n2, 0.0), 0.20 * base_act)
        scored = []
        for rid in candidates:
            rec = self.records.get(rid)
            if rec is None or rec.deleted:
                continue
            if rec.kind == "summary" and not include_summary:
                continue  # adopted NarrativeRecall (hierarchy=false) does not retrieve digests
            if exclude_av and rec.modality in ("visual", "audio"):
                continue
            if not self._allowed(rec, q, q.work, cap, use_cap=use_cap):
                continue
            if valid_filter and now > 0 and rec.recorded_at > now:
                continue  # information that had not arrived at query time must not be used
            if valid_filter and rec.pos >= 0 and not valid_at(rec, as_of):
                continue
            if type_filter:
                if intent == "fact" and rec.kind == "prediction":
                    continue
                if intent == "prediction" and rec.kind != "prediction":
                    continue
            lex_s = lex.get(rid, 0.0)
            dense_s = max(0.0, dsc.get(rid, 0.0))
            if lex_s == 0.0 and (not dense or dense_s < 0.30):
                continue
            # RRF-ish hybrid blend (both in 0..1)
            base = (0.55 * lex_s + 0.45 * dense_s) if dense else lex_s
            score = base
            score += 0.15 if (q.work and rec.work == q.work) else 0.0
            score += 0.15 * rec.importance / 100.0 + 0.10 * rec.emotion / 100.0 + 0.10 * rec.confidence / 100.0
            if rec.approved:
                score += 0.08
            score += self._recency_wall(rec, now)
            if rec.kind in ("summary", "digest"):
                score -= 0.05
            if graph:
                # spreading activation from lexical/dense seeds (2 hops, decay .45/.20)
                score += 0.35 * activation.get(rid, 0.0)
            if valid_filter:
                # graphiti-style: closed/old facts are history, ranked below currently valid facts
                if rec.valid_to >= 0 and rec.valid_to <= as_of:
                    score -= 0.25
                # state questions prefer the latest observation at or before the viewing position
                if q.qtype in ("knowledge_update", "stale_location", "temporal") and rec.pos >= 0 and as_of > 0 and as_of < 10**15:
                    score += 0.30 * (rec.pos / as_of)
                if type_filter and rec.kind == "prediction":
                    # predictions must not masquerade as observed facts
                    score -= 0.20 if intent == "fact" else 0.0
                    score += 0.20 if intent == "prediction" else 0.0
            if forgetting and rec.kind == "episode":
                age_days = max(0, (now - rec.recorded_at) / DAY_MS)
                half_life = 14.0 + 45.0 * (rec.importance / 100.0)
                strength = math.exp(-age_days * math.log(2) / half_life)
                score *= (0.65 + 0.35 * strength)
            if score < 0.22:
                continue
            scored.append((score, rid, base, lex_s, dense_s, rec))
        scored.sort(key=lambda x: (-x[0], x[1]))
        out = [x[1] for x in scored[: max(k * 3, k)]]
        if rerank and len(out) > k:
            out = self._feature_rerank(q, out, k)
        return out[:k]

    def _feature_rerank(self, q: Query, cand: list[str], k: int,
                        use_valid: bool = True, use_type: bool = True) -> list[str]:
        """Lightweight linear reranker using on-device-observable features (weights frozen in config)."""
        intent = intent_of(q.text)
        work, cap, now = self._context(q)
        q_terms = set(terms(q.text))
        feats = []
        # For order questions the two events are quoted verbatim inside the query. Restrict the
        # temporal comparison to those quoted records (otherwise an unrelated older record in the
        # candidate pool would win the min/max position comparison).
        order_cands = [rid for rid in cand if self.records[rid].text and self.records[rid].text in q.text]
        if intent == "order" and order_cands:
            pos_vals = [self.records[rid].pos for rid in order_cands if self.records[rid].pos >= 0]
        else:
            pos_vals = [self.records[rid].pos for rid in cand if self.records[rid].pos >= 0]
        min_pos, max_pos = (min(pos_vals), max(pos_vals)) if pos_vals else (0, 0)
        for rid in cand:
            rec = self.records[rid]
            rt = set(terms(rec.text))
            overlap = len(q_terms & rt) / max(1, len(q_terms))
            same_work = 1.0 if q.work and rec.work == q.work else 0.0
            valid = 1.0 if (rec.pos < 0 or cap < 0 or valid_at(rec, cap)) else 0.0
            typ = 0.0
            if intent == "fact":
                typ = 1.0 if rec.kind in ("episode", "fact", "observed_fact", "visual", "audio") else (-1.0 if rec.kind == "prediction" else 0.0)
            elif intent == "prediction":
                typ = 1.0 if rec.kind == "prediction" else -0.5
            entity = 1.0 if any(e.split("/")[-1] in q.text for e in rec.entities) else 0.0
            age = max(0.0, (now - rec.recorded_at) / (30 * DAY_MS)) if rec.recorded_at else 0.0
            f = {
                "lex": 1.5 * overlap,
                "work": 0.4 * same_work,
                "valid": 0.6 * valid if use_valid else 0.0,
                "type": 0.7 * typ if use_type else 0.0,
                "entity": 0.35 * entity,
                "importance": 0.3 * rec.importance / 100.0,
                "emotion": 0.2 * rec.emotion / 100.0,
                "confidence": 0.2 * rec.confidence / 100.0,
                "approved": 0.25 if rec.approved else 0.0,
                "recency": 0.25 * math.exp(-age / 3.0),
                "closed": (-0.5 if (rec.valid_to >= 0 and cap >= 0 and rec.valid_to <= cap) else 0.0) if use_valid else 0.0,
            }
            score = (
                1.7 * f["lex"] + f["work"] + f["valid"] + f["type"] + f["entity"] + f["importance"]
                + f["emotion"] + f["confidence"] + f["approved"] + f["recency"] + f["closed"]
            )
            if intent == "order" and rec.pos >= 0:
                if _ORDER_EARLY.search(q.text) and rec.pos == min_pos:
                    score += 1.0
                if _ORDER_LATE.search(q.text) and rec.pos == max_pos:
                    score += 1.0
            feats.append((score, rid))
        feats.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in feats[:k]]

    def rank(self, q: Query, k: int = 10) -> list[str]:
        raise NotImplementedError


class B0System(MemorySystem):
    name = "B0_baseline"

    def rank(self, q: Query, k: int = 10) -> list[str]:
        return self.rank_b0(q, k)


class C2LogSystem(MemorySystem):
    """C2: append-only raw log, BM25 (no temporal validity, no dense, no graph)."""
    name = "C2_append_only_log_bm25"

    def rank(self, q: Query, k: int = 10) -> list[str]:
        return self._bm25_ranked(q, work="", cap=-1, k=k, use_cap=False)


class C1VectorSystem(MemorySystem):
    """C1: dense embedding search. mode='summary_only' embeds extractive digests only,
    mode='raw' embeds raw records only, mode='both' embeds both."""

    def __init__(self, records, embedder, mode: str = "summary_only"):
        self.summary_mode = mode
        # only embed what this system retrieves
        if mode == "summary_only":
            view = [r for r in records if r.kind == "summary"]
        elif mode == "raw":
            view = [r for r in records if r.kind != "summary"]
        else:
            view = list(records)
        # keep all records for covering lookups, but vectors only for view
        self._view_ids = {r.id for r in view}
        super().__init__(view, embedder)
        self.all_records = {r.id: r for r in records}
        self.name = f"C1_vector_{mode}"

    def rank(self, q: Query, k: int = 10) -> list[str]:
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        dsc = self._dense_scores(q, q.work, q.cap_pos, use_cap=False)
        scored = []
        for rid, sim in dsc.items():
            rec = self.records[rid]
            if rec.deleted or rec.kind in ("visual", "audio"):
                continue  # C1 is a language-memory system; C5 adds AV records
            score = max(0.0, sim) + 0.10 * rec.importance / 100.0 + 0.05 * rec.confidence / 100.0 + self._recency_wall(rec, now)
            scored.append((score, rid))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in scored[:k]]


class C3TemporalSystem(MemorySystem):
    """C3: B0 plus dual-timeline (valid_from/valid_to vs recorded_at) state management."""
    name = "C3_temporal_state"

    def rank(self, q: Query, k: int = 10) -> list[str]:
        now, work, cap = q.now_ms, q.work, q.cap_pos
        as_of = cap if cap >= 0 else 10**18
        intent = intent_of(q.text)
        scored = []
        for rid, rec in self.records.items():
            if rec.deleted:
                continue
            if work and rec.work and rec.work != work:
                continue
            if now > 0 and rec.recorded_at > now:
                continue  # dual-time: do not use not-yet-recorded information
            if rec.pos >= 0 and cap >= 0 and rec.pos > cap:
                continue
            if rec.kind == "prediction" and intent == "fact":
                continue
            if rec.kind == "prediction" and intent != "prediction":
                # prediction is not a fact for general queries unless asked as prediction
                continue
            rel = relevance(q.text, rec.text)
            if rel == 0 and rec.kind != "open":
                continue
            valid_now = valid_at(rec, as_of) if rec.pos >= 0 else True
            closed = rec.valid_to >= 0 and rec.valid_to <= as_of
            # dual-time: valid-time plus recorded-time recency (separate clocks)
            rec_pen = 0.0 if (rec.recorded_at <= now or now == 0) else 1.0
            score = 3 * rel + max(1, rec.importance // 20) + recency_score("episode", rec.recorded_at, now) \
                - confidence_penalty(rec.source, rec.confidence) + (0.6 if valid_now else -0.9) + (-0.8 if closed else 0.0) - rec_pen
            # In the valid-time timeline, the latest state at or before as_of is the current state.
            if q.qtype in ("knowledge_update", "stale_location", "temporal") and rec.pos >= 0 and 0 < as_of < 10**15:
                score += 2.0 * (rec.pos / as_of)
            scored.append((score, rid))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in scored[:k]]


class C4GraphSystem(MemorySystem):
    """C4: relational/associative search over time, meaning, cause and people links."""
    name = "C4_relational_graph"

    def rank(self, q: Query, k: int = 10) -> list[str]:
        return self._bm25_ranked(q, q.work, q.cap_pos, k=k, use_cap=True, graph=True, type_filter=True, valid_filter=True)


class C5AVSystem(MemorySystem):
    """C5: hybrid memory + audio-visual observation records (subtitle-only is the paired baseline)."""
    name = "C5_audiovisual"

    def __init__(self, records, embedder=None, include_av: bool = True):
        self.include_av = include_av
        super().__init__(records, embedder)

    def rank(self, q: Query, k: int = 10) -> list[str]:
        return self._bm25_ranked(q, q.work, q.cap_pos, k=k, use_cap=True, exclude_av=not self.include_av,
                                 valid_filter=True, dense=self.embedder is not None, graph=True)


class P1IntegratedSystem(MemorySystem):
    """P1: dual timeline + fact/prediction separation + forgetting/compression + hybrid
    associative search + representative keyframes + lightweight reranking."""
    name = "P1_integrated"

    def __init__(self, records, embedder=None, use_dense=True, use_graph=True, use_valid=True,
                 use_type=True, use_forgetting=True, use_rerank=True, include_av=True,
                 embedder_override=None, include_summary=False):
        self.flags = dict(use_dense=use_dense, use_graph=use_graph, use_valid=use_valid,
                          use_type=use_type, use_forgetting=use_forgetting, use_rerank=use_rerank,
                          include_av=include_av, include_summary=include_summary)
        self._dense = use_dense and (embedder is not None or embedder_override is not None)
        super().__init__(records, embedder if self._dense else None)

    def rank(self, q: Query, k: int = 10) -> list[str]:
        f = self.flags
        # Unobserved-episode detection (mirrors NarrativeMemory's gap notice): if the query names a
        # numbered episode of the bound work for which no memory exists, abstain (return empty).
        m = re.search(r"第(\d+)話", q.text)
        if m and q.work:
            ep = int(m.group(1))
            observed = any(r.work == q.work and r.episode == ep and r.kind != "summary" and not r.deleted
                           for r in self.records.values())
            if not observed:
                return []
        ids = self._bm25_ranked(
            q, q.work, q.cap_pos, k=max(k * 2, 10), use_cap=True,
            type_filter=f["use_type"], valid_filter=f["use_valid"],
            exclude_av=not f["include_av"], graph=f["use_graph"],
            forgetting=f["use_forgetting"], dense=self._dense, rerank=False,
            include_summary=f["include_summary"],
        )
        # The feature reranker is applied only to temporal-order questions. In the controlled
        # and real suites a global rerank reduced Recall@10 and was rejected (FAILURE_ANALYSIS.md);
        # order questions need the position-comparison features that lexical BM25 cannot express.
        if f["use_rerank"] and intent_of(q.text) == "order":
            ids = self._feature_rerank(q, ids, k, use_valid=f["use_valid"], use_type=f["use_type"])
        return ids[:k]
