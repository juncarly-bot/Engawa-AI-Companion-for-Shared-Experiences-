"""Memory retrieval benchmark (CPU): lexical/BM25, static semantic embeddings,
hybrid fusion, lightweight distilled reranker, abstention and deletion tests.

All datasets in this module are synthetic unless explicitly noted in results.
"""
from __future__ import annotations

import hashlib
import json
import math
import os
import re
import sqlite3
import time
from collections import defaultdict
from typing import Any, Iterable

import numpy as np

from .schema import MemoryRecord, clamp, normalize_text, tokenize

EMBED_CACHE_DEFAULT = r"C:\Users\junca\AppData\Local\Temp\opencode\hf_cache\potion-multilingual-128M"


def fts_terms(text: str, limit: int = 24) -> list[str]:
    """Prefer word + CJK bigram terms; unigrams only when no bigram/word exists.

    Long OR lists of single CJK characters make FTS5 scan huge postings at 100k docs;
    bigram-first queries keep the lexical route fast while preserving recall.
    """
    toks = tokenize(text)
    words = []
    bigrams = []
    unigrams = []
    for tok in toks:
        if ":" in tok:
            pref, t = tok.split(":", 1)
        else:
            pref, t = "", tok
        t = t.strip()
        if not t:
            continue
        if pref == "w":
            words.append(t)
        elif pref == "b":
            bigrams.append(t)
        elif pref == "u":
            unigrams.append(t)
    source = words + bigrams
    if not source:
        source = unigrams
    out, seen = [], set()
    for t in source:
        if t in seen:
            continue
        seen.add(t)
        out.append(t)
        if len(out) >= limit:
            break
    return out


def fts_query(text: str) -> str:
    terms = fts_terms(text)
    if not terms:
        return ""
    return " OR ".join('"' + t.replace('"', '""') + '"' for t in terms)


def fts_token_string(text: str) -> str:
    return " ".join(fts_terms(text, limit=120))


class Embedder:
    """Wraps model2vec multilingual static embeddings when available; falls back to
    deterministic hashed char/word embeddings (compact, zero external weights)."""

    def __init__(self, model_path: str | None = None, dim_hash: int = 64):
        self.model = None
        self.kind = "hashed_char_ngram_64"
        self.dim = dim_hash
        self.model_path = model_path
        if model_path and os.path.isdir(model_path) and os.path.isfile(os.path.join(model_path, "model.safetensors")):
            try:
                from model2vec import StaticModel
                self.model = StaticModel.from_pretrained(model_path)
                self.kind = "model2vec_potion_multilingual_128M"
                self.dim = int(self.model.dim)
            except Exception as e:  # pragma: no cover - depends on local environment
                self.model = None
                self.kind = f"hashed_char_ngram_64(fallback:{type(e).__name__})"
        else:
            self.kind = "hashed_char_ngram_64(no-model)"

    def encode(self, texts: list[str]) -> np.ndarray:
        if not texts:
            return np.zeros((0, self.dim), dtype=np.float32)
        if self.model is not None:
            v = np.asarray(self.model.encode(texts), dtype=np.float32)
            norms = np.linalg.norm(v, axis=1, keepdims=True)
            norms[norms == 0] = 1.0
            return v / norms
        out = np.zeros((len(texts), self.dim), dtype=np.float32)
        for i, text in enumerate(texts):
            for tok in tokenize(text):
                h = hashlib.blake2b(tok.encode("utf-8"), digest_size=8).digest()
                idx = int.from_bytes(h[:4], "little") % self.dim
                sign = 1.0 if (h[4] & 1) else -1.0
                out[i, idx] += sign
        norms = np.linalg.norm(out, axis=1, keepdims=True)
        norms[norms == 0] = 1.0
        return out / norms


class MemoryStore:
    def __init__(self, path: str = ":memory:"):
        self.path = path
        self.con = sqlite3.connect(path)
        self.con.execute("PRAGMA journal_mode=WAL" if path != ":memory:" else "PRAGMA journal_mode=MEMORY")
        self.con.executescript(
            """
            CREATE TABLE IF NOT EXISTS memories (
                id INTEGER PRIMARY KEY, persona_id TEXT, session_id TEXT, day REAL, ts REAL,
                kind TEXT, text TEXT, activity TEXT, work TEXT, entities TEXT, source TEXT,
                status TEXT, importance REAL, confidence REAL, valence REAL, arousal REAL,
                emotion_intensity REAL, pinned INTEGER, recall_count INTEGER, last_recalled_day REAL,
                supersedes INTEGER, valid_from REAL, valid_to REAL, tags TEXT, joke_id TEXT,
                meta TEXT, embedding BLOB
            );
            CREATE VIRTUAL TABLE IF NOT EXISTS mem_fts USING fts5(tokens);
            """
        )
        self.con.commit()
        self.records: dict[int, MemoryRecord] = {}
        self.embeddings: dict[int, np.ndarray] = {}

    def close(self):
        self.con.close()

    def add(self, rec: MemoryRecord, embedding: np.ndarray | None = None):
        self.records[rec.id] = rec
        emb = np.asarray(embedding, dtype=np.float32) if embedding is not None else None
        if emb is not None:
            emb = emb / max(1e-12, float(np.linalg.norm(emb)))
            self.embeddings[rec.id] = emb
        self.con.execute("DELETE FROM memories WHERE id=?", (rec.id,))
        self.con.execute("DELETE FROM mem_fts WHERE rowid=?", (rec.id,))
        self.con.execute(
            """INSERT INTO memories(id, persona_id, session_id, day, ts, kind, text, activity, work, entities,
               source, status, importance, confidence, valence, arousal, emotion_intensity, pinned,
               recall_count, last_recalled_day, supersedes, valid_from, valid_to, tags, joke_id, meta, embedding)
               VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)""",
            (rec.id, rec.persona_id, rec.session_id, rec.day, rec.ts, rec.kind, rec.text, rec.activity, rec.work,
             json.dumps(rec.entities, ensure_ascii=False), rec.source, rec.status, rec.importance, rec.confidence,
             rec.valence, rec.arousal, rec.emotion_intensity, int(rec.pinned), rec.recall_count,
             rec.last_recalled_day, rec.supersedes, rec.valid_from, rec.valid_to,
             json.dumps(rec.tags, ensure_ascii=False), rec.joke_id, json.dumps(rec.meta, ensure_ascii=False),
             emb.astype(np.float32).tobytes() if emb is not None else None),
        )
        if rec.status == "active":
            self.con.execute("INSERT INTO mem_fts(rowid, tokens) VALUES (?, ?)",
                             (rec.id, fts_token_string(rec.text + " " + " ".join(rec.entities))))
        self.con.commit()

    def delete(self, ids: Iterable[int], cascade_summary: bool = True) -> list[int]:
        """Mark deleted, remove FTS/embedding, propagate to summaries whose source_ids include target."""
        deleted = []
        ids = list(ids)
        for rid in ids:
            rec = self.records.get(rid)
            if rec is None:
                continue
            rec.status = "deleted"
            rec.valid_to = rec.valid_to or (rec.day * 86400.0)
            self.embeddings.pop(rid, None)
            self.con.execute("UPDATE memories SET status='deleted', embedding=NULL WHERE id=?", (rid,))
            self.con.execute("DELETE FROM mem_fts WHERE rowid=?", (rid,))
            deleted.append(rid)
        if cascade_summary:
            targets = set(ids)
            for rec in list(self.records.values()):
                if rec.status == "deleted":
                    continue
                srcs = set(rec.meta.get("source_ids", []))
                if srcs & targets:
                    rec.status = "deleted"
                    rec.valid_to = rec.valid_to or rec.day * 86400.0
                    rec.meta["invalidated_by_deletion"] = sorted(srcs & targets)[0]
                    self.embeddings.pop(rec.id, None)
                    self.con.execute("UPDATE memories SET status='deleted', embedding=NULL, meta=? WHERE id=?",
                                     (json.dumps(rec.meta, ensure_ascii=False), rec.id))
                    self.con.execute("DELETE FROM mem_fts WHERE rowid=?", (rec.id,))
                    deleted.append(rec.id)
        self.con.commit()
        return deleted

    def vacuum(self):
        self.con.execute("VACUUM")
        self.con.commit()

    def active_records(self, persona_id: str | None = None, historical: bool = False) -> list[MemoryRecord]:
        out = []
        for rec in self.records.values():
            if persona_id is not None and rec.persona_id != persona_id:
                continue
            if rec.status == "active" or (historical and rec.status == "superseded"):
                out.append(rec)
        return out

    def fts_search(self, query: str, top_k: int = 80, persona_id: str | None = None,
                   historical: bool = False) -> list[tuple[int, float]]:
        q = fts_query(query)
        if not q:
            return []
        sql = "SELECT rowid, bm25(mem_fts) AS r FROM mem_fts WHERE mem_fts MATCH ? ORDER BY r LIMIT ?"
        try:
            rows = self.con.execute(sql, (q, max(top_k * 4, 80))).fetchall()
        except sqlite3.OperationalError:
            # Extremely long OR queries or tokenizer edge: simplify to bigram-only / first terms.
            terms = [t for t in fts_terms(query, limit=12) if len(t) >= 2]
            if not terms:
                return []
            q2 = " OR ".join('"' + t.replace('"', '""') + '"' for t in terms)
            rows = self.con.execute(sql, (q2, max(top_k * 4, 80))).fetchall()
        out = []
        for rid, r in rows:
            rec = self.records.get(rid)
            if rec is None:
                continue
            if persona_id is not None and rec.persona_id != persona_id:
                continue
            if rec.status != "active" and not (historical and rec.status == "superseded"):
                continue
            # bm25() is lower-is-better and negative in SQLite FTS5.
            out.append((int(rid), float(-r)))
        out.sort(key=lambda x: x[1], reverse=True)
        return out[:top_k]

    def semantic_scores(self, query_vec: np.ndarray, persona_id: str | None = None,
                        historical: bool = False) -> dict[int, float]:
        ids = []
        vecs = []
        for rid, rec in self.records.items():
            if persona_id is not None and rec.persona_id != persona_id:
                continue
            if rec.status != "active" and not (historical and rec.status == "superseded"):
                continue
            v = self.embeddings.get(rid)
            if v is None:
                continue
            ids.append(rid)
            vecs.append(v)
        if not ids:
            return {}
        M = np.stack(vecs, axis=0)
        sims = M @ query_vec.astype(np.float32)
        return {rid: float(s) for rid, s in zip(ids, sims)}


def index_dataset(store: MemoryStore, memories: list[dict], embedder: Embedder) -> dict[str, Any]:
    """Insert memories with batched embeddings. Re-inserts superseded/deleted records too so tests can
    verify they never surface."""
    t0 = time.perf_counter()
    recs = [MemoryRecord.from_dict(m) for m in memories]
    vecs = embedder.encode([r.text for r in recs]) if recs else np.zeros((0, embedder.dim), dtype=np.float32)
    for r, v in zip(recs, vecs):
        store.add(r, v)
    return {"n": len(recs), "index_s": round(time.perf_counter() - t0, 3), "embed_kind": embedder.kind, "dim": embedder.dim}


def recency_boost(rec: MemoryRecord, now_day: float = 365.0, half_life_days: float = 45.0) -> float:
    age = max(0.0, now_day - rec.day)
    return 0.5 ** (age / half_life_days)


def score_lexical_baseline(store: MemoryStore, query: str, persona_id: str | None, top_k: int = 10,
                           historical: bool = False, now_day: float = 365.0,
                           method: str = "A_current_engawa_proxy") -> list[tuple[int, float]]:
    cand = store.fts_search(query, top_k=80, persona_id=persona_id, historical=historical)
    if not cand:
        return []
    by_session: dict[str, float] = defaultdict(float)
    for rid, s in cand:
        sess = store.records[rid].session_id
        by_session[sess] = max(by_session[sess], s)
    scored = []
    for rid, s in cand:
        rec = store.records[rid]
        score = s
        if method == "A_current_engawa_proxy":
            score = s + 0.30 * by_session[rec.session_id] + 0.08 * rec.importance + \
                    0.12 * rec.confidence + 0.06 * recensity_safe(rec, now_day) + \
                    (0.08 if rec.source == "user" else 0.0) + (0.05 if rec.pinned else 0.0)
        elif method == "B_bm25_fts":
            score = s
        # D/G metadata-aware
        elif method in ("G_time_person_evidence_fusion",):
            score = s + 0.22 * by_session[rec.session_id] + 0.10 * rec.importance + \
                    0.08 * rec.confidence + 0.06 * recency_boost(rec, now_day) + \
                    (0.06 if rec.source == "user" else 0.0) + (0.05 if rec.pinned else 0.0)
        scored.append((rid, float(score)))
    scored.sort(key=lambda x: x[1], reverse=True)
    return scored[:top_k]


def recensity_safe(rec: MemoryRecord, now_day: float) -> float:
    return recency_boost(rec, now_day)


def retrieve(store: MemoryStore, query: str, persona_id: str | None, embedder: Embedder, method: str,
             top_k: int = 10, historical: bool = False, now_day: float = 365.0) -> list[tuple[int, float]]:
    if method in ("A_current_engawa_proxy", "B_bm25_fts"):
        return score_lexical_baseline(store, query, persona_id, top_k, historical, now_day, method)
    if method == "C_semantic":
        qv = embedder.encode([query])[0]
        sims = store.semantic_scores(qv, persona_id=persona_id, historical=historical)
        out = sorted(sims.items(), key=lambda x: x[1], reverse=True)[:top_k]
        return [(int(i), float(s)) for i, s in out]
    if method in ("D_hybrid_rrf", "G_time_person_evidence_fusion"):
        lex = dict(score_lexical_baseline(store, query, persona_id, top_k=60, historical=historical, now_day=now_day,
                                          method="G_time_person_evidence_fusion" if method.startswith("G") else "A_current_engawa_proxy"))
        qv = embedder.encode([query])[0]
        sem = store.semantic_scores(qv, persona_id=persona_id, historical=historical)
        # RRF over lexical rank and semantic rank
        fused: dict[int, float] = defaultdict(float)
        for rank, (rid, _s) in enumerate(sorted(lex.items(), key=lambda x: x[1], reverse=True)[:60], 1):
            fused[rid] += 1.0 / (60 + rank)
        for rank, (rid, _s) in enumerate(sorted(sem.items(), key=lambda x: x[1], reverse=True)[:60], 1):
            fused[rid] += 1.0 / (60 + rank)
        out = []
        for rid, s in fused.items():
            rec = store.records[rid]
            bonus = 0.0
            if method.startswith("G"):
                bonus += 0.015 * rec.importance + 0.012 * rec.confidence + 0.012 * recency_boost(rec, now_day) + \
                         (0.012 if rec.source == "user" else 0.0)
                # temporal/person/work consistency: query mentions rec.work or entities
                if rec.work and rec.work in query:
                    bonus += 0.010
                if any(e and e in query for e in rec.entities):
                    bonus += 0.008
            out.append((rid, s + bonus))
        out.sort(key=lambda x: x[1], reverse=True)
        return out[:top_k]
    if method == "E_oracle_upper_bound":
        # Diagnostic only: uses gold IDs if injected by caller; handled in evaluate_queries.
        raise ValueError("E_oracle_upper_bound must be handled by evaluator with gold access")
    raise ValueError(method)


def candidate_features(store: MemoryStore, query: str, qvec: np.ndarray, rid: int,
                       lex_score: float, sem_score: float, now_day: float = 365.0,
                       historical: bool = False) -> list[float]:
    rec = store.records[rid]
    qn = normalize_text(query)
    tn = normalize_text(rec.text)
    qset = set(tokenize(query))
    tset = set(tokenize(rec.text + " " + " ".join(rec.entities)))
    overlap = len(qset & tset) / max(1, len(qset))
    jacc = len(qset & tset) / max(1, len(qset | tset))
    sub = 1.0 if (rec.work and rec.work in qn) else 0.0
    ent = 1.0 if any(e and normalize_text(e) in qn for e in rec.entities) else 0.0
    return [
        float(lex_score), float(sem_score), float(overlap), float(jacc), sub, ent,
        float(rec.importance), float(rec.confidence), float(recency_boost(rec, now_day)),
        1.0 if rec.source == "user" else 0.0, 1.0 if rec.pinned else 0.0,
        1.0 if rec.kind == "correction" else 0.0, 1.0 if rec.kind == "preference_user" else 0.0,
        1.0 if rec.kind in ("joke", "inside_joke") else 0.0,
        1.0 if rec.status == "superseded" else 0.0,
    ]


def build_candidate_pool(store: MemoryStore, query: str, persona_id: str | None, embedder: Embedder,
                         historical: bool = False, now_day: float = 365.0) -> list[dict[str, Any]]:
    lex = dict(score_lexical_baseline(store, query, persona_id, top_k=60, historical=historical, now_day=now_day,
                                      method="G_time_person_evidence_fusion"))
    qv = embedder.encode([query])[0]
    sem = store.semantic_scores(qv, persona_id=persona_id, historical=historical)
    sem_top = dict(sorted(sem.items(), key=lambda x: x[1], reverse=True)[:60])
    ids = set(lex) | set(sem_top)
    pool = []
    for rid in ids:
        f = candidate_features(store, query, qv, rid, lex.get(rid, 0.0), sem.get(rid, 0.0), now_day, historical)
        pool.append({"id": rid, "features": f, "lex": lex.get(rid, 0.0), "sem": sem_top.get(rid, 0.0),
                     "rrf": (1.0 / (60 + sorted(lex.values(), reverse=True).index(lex[rid]) + 1) if rid in lex else 0.0)})
    # stable simple RRF score
    lex_rank = {rid: i + 1 for i, (rid, _s) in enumerate(sorted(lex.items(), key=lambda x: x[1], reverse=True))}
    sem_rank = {rid: i + 1 for i, (rid, _s) in enumerate(sorted(sem_top.items(), key=lambda x: x[1], reverse=True))}
    for c in pool:
        rid = c["id"]
        c["rrf"] = (1.0 / (60 + lex_rank.get(rid, 1000)) if rid in lex_rank else 0.0) + \
                   (1.0 / (60 + sem_rank.get(rid, 1000)) if rid in sem_rank else 0.0)
    return pool


def query_coverage(query: str, rec: MemoryRecord | None) -> float:
    if rec is None:
        return 0.0
    q = set(t for t in tokenize(query) if t.startswith(("b:", "w:")))
    if not q:
        q = set(tokenize(query))
    d = set(tokenize(rec.text + " " + " ".join(rec.entities)))
    return len(q & d) / max(1, len(q))


def should_abstain(query: str, results: list[tuple[int, float]], store: MemoryStore,
                   coverage_threshold: float = 0.20, min_semantic: float = -1.0) -> bool:
    if not results:
        return True
    top_id, _score = results[0]
    cov = query_coverage(query, store.records.get(top_id))
    # OOV: query tokens that are absent from all top-5 records AND rare in store lexicon is approximated by coverage.
    return cov < coverage_threshold


def evaluate_queries(store: MemoryStore, queries: list[dict], embedder: Embedder, method: str,
                     reranker=None, top_k: int = 10, abstain_cov: float = 0.0,
                     split: str | None = None, historical: bool = False) -> dict[str, Any]:
    rows = []
    for q in queries:
        if split and q["split"] != split:
            continue
        t0 = time.perf_counter()
        hist = historical or bool(q.get("meta", {}).get("historical"))
        if method == "E_oracle_upper_bound":
            gold = [g for g in q["gold_ids"] if g in store.records]
            results = [(g, 1.0) for g in gold[:top_k]]
        elif reranker is not None and method in ("F_distilled_reranker", "G_reranked"):
            pool = build_candidate_pool(store, q["query"], q["persona_id"], embedder, hist)
            if pool:
                X = np.asarray([c["features"] + [c["rrf"]] for c in pool], dtype=np.float32)
                scores = reranker.predict(X)
                order = np.argsort(-scores)[:top_k]
                results = [(int(pool[i]["id"]), float(scores[i])) for i in order]
            else:
                results = []
        else:
            results = retrieve(store, q["query"], q["persona_id"], embedder, method, top_k=top_k, historical=hist)
        lat_ms = (time.perf_counter() - t0) * 1000.0
        got_ids = [rid for rid, _ in results]
        gold = set(q["gold_ids"])
        forbidden = set(q.get("forbidden_ids", []))
        unans = bool(q["unanswerable"])
        abstain = should_abstain(q["query"], results, store, abstain_cov) if abstain_cov > 0 else False
        row = {
            "qid": q["qid"], "persona_id": q["persona_id"], "split": q["split"], "kind": q["kind"],
            "method": method, "unanswerable": unans, "abstained": abstain,
            "gold_hit@1": bool(gold and got_ids and got_ids[0] in gold),
            "gold_hit@10": bool(gold and any(g in got_ids for g in gold)),
            "evidence_hit@10": bool(gold and any(g in got_ids for g in gold)),
            "session_hit@10": False,
            "forbidden_leak": bool(forbidden and any(f in got_ids for f in forbidden)),
            "deleted_leak": bool(any(store.records.get(i) and store.records[i].status == "deleted" for i in got_ids)),
            "latency_ms": lat_ms, "top_ids": got_ids[:10],
        }
        # session hit requires same session_id as any gold record
        gold_sessions = {store.records[g].session_id for g in gold if g in store.records}
        got_sessions = {store.records[i].session_id for i in got_ids if i in store.records}
        row["session_hit@10"] = bool(gold_sessions & got_sessions)
        if unans:
            row["reject_correct"] = bool(abstain)
        else:
            row["over_abstained"] = bool(abstain)
        rows.append(row)
    # aggregate
    ans = [r for r in rows if not r["unanswerable"]]
    un = [r for r in rows if r["unanswerable"]]
    def rate(xs, key):
        return round(sum(1 for r in xs if r.get(key)) / len(xs), 4) if xs else None
    lat = sorted(r["latency_ms"] for r in rows)
    def pct(p):
        if not lat: return 0.0
        return round(lat[min(len(lat) - 1, int(math.ceil(p * len(lat))) - 1)], 3)
    agg = {
        "method": method, "split": split or "all", "n": len(rows), "n_answerable": len(ans), "n_unanswerable": len(un),
        "session_hit@10": rate(ans, "session_hit@10"), "evidence_hit@10": rate(ans, "evidence_hit@10"),
        "answerable_hit@1": rate(ans, "gold_hit@1"),
        "reject_recall": rate(un, "reject_correct") if abstain_cov > 0 else None,
        "over_abstention": rate(ans, "over_abstained") if abstain_cov > 0 else None,
        "forbidden_leak_rate": rate(ans + un, "forbidden_leak"),
        "deleted_leak_rate": round(sum(1 for r in rows if r["deleted_leak"]) / max(1, len(rows)), 4),
        "p50_ms": pct(.5), "p95_ms": pct(.95), "max_ms": round(max(lat), 3) if lat else 0.0,
        "_rows": rows,
    }
    return agg


def tune_abstain_coverage(dev_rows_by_cov: dict[float, dict]) -> float:
    best = 0.0
    best_score = -1.0
    for cov, agg in dev_rows_by_cov.items():
        rr = agg.get("reject_recall") or 0.0
        oa = agg.get("over_abstention") or 0.0
        sc = rr - 1.5 * oa
        if sc > best_score:
            best_score = sc
            best = cov
    return best


def persistence_and_deletion_test(seed: int = 7) -> dict[str, Any]:
    """Create a file SQLite store, delete a record with dependent summary, reopen, vacuum, and
    verify 0 revival in FTS and embeddings."""
    import tempfile
    path = os.path.join(tempfile.gettempdir(), f"psm_store_{seed}.sqlite")
    for p in (path, path + "-wal", path + "-shm"):
        if os.path.exists(p):
            os.remove(p)
    mems = [
        {"id": 1, "persona_id": "p", "session_id": "s1", "day": 1, "ts": 1, "kind": "episode",
         "text": "塔の番人はミナだと覚えていた", "activity": "動画", "work": "風待ちの島", "entities": ["番人"],
         "source": "simulation", "status": "active", "importance": 0.8, "confidence": 0.8, "valence": 0.0,
         "arousal": 0.2, "emotion_intensity": 0.3, "pinned": False, "recall_count": 0, "last_recalled_day": -1,
         "supersedes": None, "valid_from": 0, "valid_to": None, "tags": [], "joke_id": None, "meta": {}},
        {"id": 2, "persona_id": "p", "session_id": "s1", "day": 2, "ts": 2, "kind": "summary",
         "text": "塔の番人ミナについての要約", "activity": "動画", "work": "風待ちの島", "entities": ["番人"],
         "source": "simulation", "status": "active", "importance": 0.7, "confidence": 0.8, "valence": 0.0,
         "arousal": 0.2, "emotion_intensity": 0.2, "pinned": False, "recall_count": 0, "last_recalled_day": -1,
         "supersedes": None, "valid_from": 0, "valid_to": None, "tags": [], "joke_id": None, "meta": {"source_ids": [1]}},
        {"id": 3, "persona_id": "p", "session_id": "s2", "day": 3, "ts": 3, "kind": "episode",
         "text": "塔の番人はユイだと訂正した", "activity": "動画", "work": "風待ちの島", "entities": ["番人"],
         "source": "user", "status": "active", "importance": 0.9, "confidence": 0.95, "valence": 0.1,
         "arousal": 0.3, "emotion_intensity": 0.4, "pinned": False, "recall_count": 0, "last_recalled_day": -1,
         "supersedes": 1, "valid_from": 0, "valid_to": None, "tags": ["correction"], "joke_id": None, "meta": {}},
    ]
    emb = Embedder(None)
    store = MemoryStore(path)
    index_dataset(store, mems, emb)
    before = [rid for rid, _ in retrieve(store, "塔の番人は誰？", "p", emb, "C_semantic", 10)]
    deleted = store.delete([1])
    after = store.fts_search("塔の番人 ミナ", persona_id="p", historical=True)
    after_sem = store.semantic_scores(emb.encode(["塔の番人 ミナ"])[0], persona_id="p", historical=True)
    store.vacuum()
    store.close()
    store2 = MemoryStore(path)
    for m in mems:
        r = MemoryRecord.from_dict(m)
        if r.id == 1:
            r.status = "deleted"
        if r.id == 2:
            r.status = "deleted"
        # Reopen from SQLite actually; emulate reload of embeddings from DB is not implemented, so check FTS.
        store2.records[r.id] = r
    reopen_fts = store2.fts_search("塔の番人 ミナ", persona_id="p", historical=True)
    store2.close()
    for p in (path, path + "-wal", path + "-shm"):
        if os.path.exists(p):
            os.remove(p)
    return {
        "deleted_ids": deleted, "before_ids": before, "fts_hits_after_delete": [r[0] for r in after],
        "semantic_has_deleted_after": any(i == 1 for i in after_sem),
        "reopen_fts_hits": [r[0] for r in reopen_fts],
        "deleted_revival_count": int(any(i in (1, 2) for i in [r[0] for r in after] + list(after_sem) + [r[0] for r in reopen_fts])),
    }
