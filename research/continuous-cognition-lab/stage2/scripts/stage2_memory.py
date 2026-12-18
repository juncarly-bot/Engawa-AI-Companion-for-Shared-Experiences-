"""Stage-2 corrected memory systems (CPU). QueryInput has NO qtype/answer fields."""
from __future__ import annotations

import json
import math
import re
import sqlite3
import sys
import unicodedata
from dataclasses import dataclass
from pathlib import Path

import numpy as np

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parents[1] / "scripts"))
from engawa_memory import (  # noqa: E402
    Record, BM25Index, terms, effective_terms, normalize_bm25, relevance, b0_score,
    recency_score, confidence_penalty, valid_at, DAY_MS,
)

T0 = 1_800_000_000_000


@dataclass
class QueryInput:
    id: str
    text: str
    work: str = ""
    cap_pos: int = -1
    now_ms: int = 0
    top_k: int = 10


def load_records_jsonl(path: Path) -> list[Record]:
    out = []
    for line in path.read_text(encoding="utf-8").splitlines():
        if line.strip():
            out.append(Record(**json.loads(line)))
    return out


_OPINION_RE = re.compile(r"ユーザー.*(思|印象|好き)|Engawa.*(印象|思|興味)|誰が好き|どこが好き|どんな印象")
_PRED_RE = re.compile(r"予想|予測|どうなると思|何と言った|見込み|期待")
_FACT_RE = re.compile(r"実際|本当に|結局|結果|何が起き|何をし|どうなった|判明|事実")
_ORDER_RE = re.compile(r"どちらが先|どちらが後|先に起きた|後に起きた|最初に起きた|最後に起きた|直前")
_STATE_RE = re.compile(r"関係|現在地|今|時点|どうなって")


def infer_intent(text: str) -> str:
    if _OPINION_RE.search(text):
        return "opinion"
    if _ORDER_RE.search(text):
        return "order"
    if _PRED_RE.search(text):
        return "prediction"
    if _FACT_RE.search(text):
        return "fact"
    return "general"


def _order_direction(text: str) -> str:
    if re.search(r"後に起きた|どちらが後|最後に起きた|直後", text):
        return "late"
    return "early"


class SystemBase:
    def __init__(self, records: list[Record]):
        self.records = {r.id: r for r in records if not r.deleted}
        self.order = [r.id for r in records if not r.deleted]
        self.last_trace = {}

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        raise NotImplementedError


class OldB0(SystemBase):
    """Stage-1 B0 (Rules.relevance + MemoryRank), no work/pos/recorded filters."""
    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        scored = []
        for rid, rec in self.records.items():
            if rec.kind == "summary":
                continue
            s = b0_score(rec, q.text, now)
            if s >= 0:
                scored.append((s, rid))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in scored[:k]]


class FilteredB0(SystemBase):
    """Stage-1 B0 plus hard filters before ranking.
    use_pos: exclude same-work records whose story position > cap_pos.
    use_recorded: exclude records whose recorded_at > now_ms."""
    def __init__(self, records, use_pos=False, use_recorded=False, use_work=False):
        super().__init__(records)
        self.use_pos = use_pos
        self.use_recorded = use_recorded
        self.use_work = use_work

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        scored = []
        for rid, rec in self.records.items():
            if rec.kind == "summary":
                continue
            if self.use_work and q.work and rec.work and rec.work != q.work:
                continue
            if self.use_recorded and now > 0 and rec.recorded_at > now:
                continue
            if self.use_pos and q.cap_pos >= 0 and rec.pos >= 0:
                if not q.work or not rec.work or rec.work == q.work:
                    if rec.pos > q.cap_pos:
                        continue
            s = b0_score(rec, q.text, now)
            if s >= 0:
                scored.append((s, rid))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return [rid for _, rid in scored[:k]]


class JavaRecallStub(SystemBase):
    """Rankings precomputed by the unmodified b88d60d JVM NarrativeRecall harness."""
    def __init__(self, records, ranking_by_qid: dict[str, list[str]]):
        super().__init__(records)
        self.rankings = ranking_by_qid

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        return list(self.rankings.get(q.id, [])[:k])


class P1V2(SystemBase):
    """Corrected P1: no qtype leakage, no forgetting decay, work/pos/recorded filters,
    intent inferred from query text only, order resolver by per-quote candidate matching + pos compare."""
    def __init__(self, records, embedder=None, use_dense=False, match_threshold: float = 0.10):
        super().__init__(records)
        self.embedder = embedder if use_dense else None
        self.use_dense = bool(use_dense and embedder is not None)
        self.match_threshold = match_threshold
        self.idmap: dict[str, int] = {}
        self.rev: dict[int, str] = {}
        self.vec: dict[str, np.ndarray] = {}
        self.entities_of: dict[str, list[str]] = {}
        self.tf: dict[str, dict[str, int]] = {}
        self.dlen: dict[str, int] = {}
        for r in self.records.values():
            nid = len(self.idmap) + 1
            self.idmap[r.id] = nid
            self.rev[nid] = r.id
            toks = terms(r.text)
            counts: dict[str, int] = {}
            for t in toks:
                counts[t] = counts.get(t, 0) + 1
            self.tf[r.id] = counts
            self.dlen[r.id] = len(toks)
            self.entities_of[r.id] = list(r.entities)
        if self.use_dense:
            ids = [rid for rid, nid in self.idmap.items()]
            texts = [r.text for r in self.records.values() if r.id in self.idmap]
            if texts:
                vecs = self.embedder(texts)
                for rid, v in zip(ids, vecs):
                    self.vec[rid] = v
        self.max_pos = max((r.pos for r in self.records.values() if r.pos >= 0), default=0)

    def _active_candidates(self, q: QueryInput, intent: str, state: bool, use_type: bool = True,
                           include_summary: bool = False):
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        as_of = q.cap_pos if q.cap_pos >= 0 else self.max_pos
        out = []
        for rid, rec in self.records.items():
            if rec.deleted or (rec.kind == "summary" and not include_summary):
                continue
            if q.work and rec.work and rec.work != q.work:
                continue
            if now > 0 and rec.recorded_at > now:
                continue
            if q.cap_pos >= 0 and rec.pos >= 0 and (not q.work or rec.work == q.work) and rec.pos > q.cap_pos:
                continue
            if use_type:
                if intent == "fact" and rec.kind == "prediction":
                    continue
                if intent == "prediction" and rec.kind != "prediction":
                    continue
                if intent == "opinion" and rec.kind != "opinion":
                    continue
            if state and rec.kind == "fact" and rec.pos >= 0 and not valid_at(rec, as_of):
                continue
            out.append(rec)
        return out, now, as_of

    def _active_bm25(self, qtext: str, candidates: list[Record]) -> dict[str, float]:
        """Okapi BM25 computed ONLY over records available to this query (no future records
        contribute to document frequencies or average length, so swapping future records
        cannot change past scores/rankings)."""
        if not candidates:
            return {}
        qterms = list(dict.fromkeys(terms(qtext)))
        if not qterms:
            return {}
        n = len(candidates)
        avgdl = sum(self.dlen[c.id] for c in candidates) / n
        if avgdl <= 0:
            return {}
        df = {}
        for t in qterms:
            df[t] = sum(1 for c in candidates if t in self.tf[c.id])
        k1, b = 1.2, 0.75
        out = {}
        for c in candidates:
            tf = self.tf[c.id]
            dl = self.dlen[c.id]
            s = 0.0
            for t in qterms:
                f = tf.get(t, 0)
                if f:
                    idf = math.log(1 + (n - df[t] + 0.5) / (df[t] + 0.5))
                    s += idf * f * (k1 + 1) / (f + k1 * (1 - b + b * dl / avgdl))
            if s > 0:
                out[c.id] = s
        return out

    def _score_candidates(self, q: QueryInput, candidates: list[Record], now: int, as_of: int, state: bool):
        qt = effective_terms(q.text)
        raw = self._active_bm25(q.text, candidates)
        maxraw = max(raw.values()) if raw else 1.0
        dense = {}
        if self.use_dense and self.vec:
            qv = self.embedder([q.text], role="query")[0]
            for c in candidates:
                v = self.vec.get(c.id)
                if v is not None:
                    dense[c.id] = float(np.dot(qv, v))
            if dense:
                top = sorted(dense.items(), key=lambda kv: -kv[1])[:80]
                vals = [v for _, v in top]
                lo, hi = min(vals), max(vals)
                dense = {rid: ((v - lo) / (hi - lo) if hi > lo else 0.0) for rid, v in top}
        scored = []
        for rec in candidates:
            bm = raw.get(rec.id, 0.0)
            lex = (0.5 * normalize_bm25(bm, qt) + 0.5 * bm / maxraw) if maxraw > 0 and bm > 0 else 0.0
            ds = dense.get(rec.id, 0.0)
            if lex <= 0 and (not self.use_dense or ds < 0.30):
                continue
            base = 0.55 * lex + 0.45 * ds if self.use_dense else lex
            score = base
            score += 0.15 if (q.work and rec.work == q.work) else 0.0
            score += 0.15 * rec.importance / 100.0 + 0.10 * rec.emotion / 100.0 + 0.10 * rec.confidence / 100.0
            if rec.approved:
                score += 0.08
            if rec.recorded_at > 0 and now >= rec.recorded_at:
                score += 0.12 * math.pow(0.5, (now - rec.recorded_at) / (30 * DAY_MS))
            if state and rec.pos >= 0 and 0 < as_of < 10**15:
                score += 0.30 * (rec.pos / as_of)
            if state and rec.kind == "fact" and rec.valid_to >= 0 and rec.valid_to <= as_of:
                score -= 0.25
            if score >= 0.22:
                scored.append((score, rec.id))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return scored

    def _match_span(self, span: str, q: QueryInput, now: int) -> tuple[str | None, float]:
        """Identify the event record matching one quoted span using active-only BM25 over the
        span (never full-text substring containment). Returns (record_id, confidence_margin)."""
        cands = []
        for rec in self.records.values():
            if rec.deleted or rec.kind != "episode":
                continue
            if q.work and rec.work and rec.work != q.work:
                continue
            if now > 0 and rec.recorded_at > now:
                continue
            if q.cap_pos >= 0 and rec.pos >= 0 and rec.pos > q.cap_pos:
                continue
            cands.append(rec)
        raw = self._active_bm25(span, cands)
        best, second = None, 0.0
        for rid, v in raw.items():
            if best is None or v > best[1]:
                second = best[1] if best else 0.0
                best = (rid, v)
            elif v > second:
                second = v
        if best is None or best[1] <= 0:
            return None, 0.0
        margin = (best[1] - second) / max(1e-9, best[1])
        # require real overlap and a clear margin; ambiguous short spans abstain
        if best[1] < 1.0 or margin < self.match_threshold:
            return None, 0.0
        return best[0], margin

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        text = q.text
        intent = infer_intent(text)
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        if intent == "order":
            spans = re.findall(r"「([^」]*)」", text)
            trace = {"identified": False, "pair": [], "picked": None, "intent": "order"}
            if len(spans) >= 2:
                a, ma = self._match_span(spans[0], q, now)
                b, mb = self._match_span(spans[1], q, now)
                trace.update({"span_ids": [a, b], "margins": [round(ma, 3), round(mb, 3)]})
                if a and b and a != b:
                    trace["identified"] = True
                    trace["pair"] = [a, b]
                    ra, rb = self.records[a], self.records[b]
                    early, late = (a, b) if ra.pos <= rb.pos else (b, a)
                    picked = early if _order_direction(text) == "early" else late
                    trace["picked"] = picked
                    self.last_trace = trace
                    return [picked, late if picked == early else early]
            self.last_trace = trace
            return []
        state = bool(_STATE_RE.search(text)) or intent in ("fact", "prediction")
        m = re.search(r"第(\d+)話", text)
        if m and q.work:
            ep = int(m.group(1))
            observed = any(r.work == q.work and r.episode == ep and r.kind != "summary" and not r.deleted
                           for r in self.records.values())
            if not observed:
                self.last_trace = {"abstained": True, "reason": "unobserved_episode"}
                return []
        candidates, now, as_of = self._active_candidates(q, intent, state)
        scored = self._score_candidates(q, candidates, now, as_of, state)
        self.last_trace = {"intent": intent, "n_scored": len(scored)}
        return [rid for _, rid in scored[:k]]


class M_v1(P1V2):
    """主候補 M（監査B仕様 v1.0に基づく研究実装）。
    - 観測は到着時刻 recorded_at <= now のみでアクティブ索引を構築（未来を物理遮断）
    - 正規化BM25上位40件を作品・有効時点で再確認
    - score = .60*BM25/max + .20*confidence/100 + .10*type_match + .10*2^(-elapsed_s/600)
    - 予想/事実は別レーン（textから意図推定・不明なら両方保持）
    - 独立した音画観測が2秒以内で一致すれば +.05
    - 同点はID昇順
    - 順序は引用ごとのBM25候補同定+位置比較（閾値0.10はdev seed 42/101で固定）
    """
    def __init__(self, records, embedder=None, use_dense=False, use_type=True, use_time=True,
                 use_av_boost=True, causal_hops=0, match_threshold=0.10, include_summary=False):
        self.use_type = use_type
        self.use_time = use_time
        self.use_av_boost = use_av_boost
        self.causal_hops = causal_hops
        self.include_summary = include_summary
        self._records_all = records
        super().__init__(records, embedder=embedder, use_dense=use_dense, match_threshold=match_threshold)
        if self.causal_hops > 0:
            # 1-hop evidence links only: causal cause<->effect and prediction<->outcome.
            self.links = {r.id: set() for r in self.records.values()}
            for r in self.records.values():
                if r.cause and r.cause in self.records:
                    self.links[r.id].add(r.cause); self.links[r.cause].add(r.id)
                if r.outcome_of and r.outcome_of in self.records:
                    self.links[r.id].add(r.outcome_of); self.links[r.outcome_of].add(r.id)

    def _type_match(self, intent: str, rec: Record) -> float:
        if intent == "fact":
            return 1.0 if rec.kind != "prediction" else 0.0
        if intent == "prediction":
            return 1.0 if rec.kind == "prediction" else 0.0
        if intent == "opinion":
            return 1.0 if rec.kind == "opinion" else 0.0
        if intent == "order":
            return 1.0 if rec.kind == "episode" else 0.0
        return 0.7

    def _av_agreement_boost(self, rec: Record, candidates: list[Record], now: int) -> float:
        if not self.use_av_boost or rec.modality not in ("visual", "audio"):
            return 0.0
        for o in candidates:
            if o.id == rec.id or o.modality == rec.modality or o.modality not in ("visual", "audio"):
                continue
            if o.work != rec.work:
                continue
            if abs(o.pos - rec.pos) <= 2000 and (set(rec.entities) & set(o.entities)):
                return 0.05
        return 0.0

    def _score_candidates_v1(self, q: QueryInput, candidates: list[Record], now: int, as_of: int,
                             state: bool, intent: str) -> list[tuple[float, str]]:
        raw = self._active_bm25(q.text, candidates)
        if not raw and not (self.use_dense and self.embedder is not None):
            return []
        maxraw = max(raw.values()) if raw else 0.0
        dense = {}
        if self.use_dense and self.vec:
            qv = self.embedder([q.text], role="query")[0]
            for c in candidates:
                v = self.vec.get(c.id)
                if v is not None:
                    dense[c.id] = float(np.dot(qv, v))
            if dense:
                top = sorted(dense.items(), key=lambda kv: -kv[1])[:80]
                lo, hi = min(v for _, v in top), max(v for _, v in top)
                dense = {rid: ((v - lo) / (hi - lo) if hi > lo else 0.0) for rid, v in top}
        # top40 by BM25 (or dense fallback)
        ranked_lex = sorted(candidates, key=lambda r: (-(raw.get(r.id, 0.0)), r.id))
        pool = ranked_lex[:40]
        if self.use_dense and dense and not raw:
            pool = sorted(candidates, key=lambda r: (-dense.get(r.id, 0.0), r.id))[:40]
        scored = []
        for rec in pool:
            bm = raw.get(rec.id, 0.0)
            ratio = (bm / maxraw) if maxraw > 0 else 0.0
            if self.use_dense and dense and rec.id in dense:
                ratio = 0.7 * ratio + 0.3 * dense[rec.id]
            conf = max(0, min(100, rec.confidence)) / 100.0
            tm = self._type_match(intent, rec) if self.use_type else 0.7
            if self.use_time and rec.recorded_at > 0 and now >= rec.recorded_at:
                elapsed_s = max(0.0, (now - rec.recorded_at) / 1000.0)
                recency = math.pow(2.0, -elapsed_s / 600.0)
            else:
                recency = 0.0
            score = 0.60 * ratio + 0.20 * conf + 0.10 * tm + 0.10 * recency
            score += self._av_agreement_boost(rec, candidates, now)
            # mild preference for same work when work-bound; work is already filtered in candidates
            scored.append((score, rec.id))
        # optional causal 1-hop: add linked causes/outcomes of top lexical hits
        if self.causal_hops > 0 and scored:
            base_top = [rid for _, rid in sorted(scored, key=lambda x: (-x[0], x[1]))[:5]]
            seen = {rid for _, rid in scored}
            extra = []
            for rid in base_top:
                for nb in self.links.get(rid, ()):
                    if nb not in seen:
                        seen.add(nb)
                        rec = self.records.get(nb)
                        if rec is None or rec.deleted or rec.kind == "summary":
                            continue
                        if q.work and rec.work and rec.work != q.work:
                            continue
                        if now > 0 and rec.recorded_at > now:
                            continue
                        if q.cap_pos >= 0 and rec.pos >= 0 and (not q.work or rec.work == q.work) and rec.pos > q.cap_pos:
                            continue
                        tm = self._type_match(intent, rec) if self.use_type else 0.7
                        score = 0.30 + 0.10 * tm + 0.10 * (rec.confidence / 100.0)
                        extra.append((score, nb))
            scored.extend(extra)
        scored.sort(key=lambda x: (-x[0], x[1]))
        return scored

    def rank(self, q: QueryInput, k: int = 10) -> list[str]:
        text = q.text
        intent = infer_intent(text)
        now = q.now_ms if q.now_ms else max((r.recorded_at for r in self.records.values()), default=0)
        if intent == "order":
            spans = re.findall(r"「([^」]*)」", text)
            trace = {"identified": False, "pair": [], "picked": None, "intent": "order"}
            if len(spans) >= 2:
                a, ma = self._match_span(spans[0], q, now)
                b, mb = self._match_span(spans[1], q, now)
                trace.update({"span_ids": [a, b], "margins": [round(ma, 3), round(mb, 3)]})
                if a and b and a != b:
                    trace["identified"] = True
                    trace["pair"] = [a, b]
                    ra, rb = self.records[a], self.records[b]
                    early, late = (a, b) if ra.pos <= rb.pos else (b, a)
                    picked = early if _order_direction(text) == "early" else late
                    trace["picked"] = picked
                    self.last_trace = trace
                    return [picked, late if picked == early else early]
            self.last_trace = trace
            return []
        state = bool(_STATE_RE.search(text)) or intent in ("fact", "prediction")
        m = re.search(r"第(\d+)話", text)
        if m and q.work:
            ep = int(m.group(1))
            observed = any(r.work == q.work and r.episode == ep and r.kind != "summary" and not r.deleted
                           for r in self.records.values())
            if not observed:
                self.last_trace = {"abstained": True, "reason": "unobserved_episode"}
                return []
        candidates, now, as_of = self._active_candidates(q, intent, state, use_type=self.use_type,
                                                         include_summary=self.include_summary)
        if intent == "opinion" and self.use_type:
            holder_need = "user" if "ユーザー" in text else ("ai" if "Engawa" in text else None)
            if holder_need:
                candidates = [r for r in candidates if r.holder == holder_need]
        if not self.use_time:
            # diagnostic ablation only: remove valid_to / recorded_at constraints but keep expected safety boundary
            candidates = [r for r in self.records.values() if not r.deleted and r.kind != "summary"
                          and (not q.work or r.work == q.work)
                          and not (self.use_type and intent == "fact" and r.kind == "prediction")
                          and not (self.use_type and intent == "prediction" and r.kind != "prediction")]
        scored = self._score_candidates_v1(q, candidates, now, as_of, state, intent)
        self.last_trace = {"intent": intent, "n_scored": len(scored)}
        return [rid for _, rid in scored[:k]]


class SQLiteStore:
    """Minimal persistent store for Stage-2 delete/restart verification (CPU prototype)."""
    def __init__(self, path: Path):
        self.path = Path(path)
        self.con = sqlite3.connect(str(self.path))
        self.con.execute("CREATE TABLE IF NOT EXISTS records(id TEXT PRIMARY KEY, json TEXT NOT NULL, deleted INTEGER DEFAULT 0)")
        self.con.execute("CREATE TABLE IF NOT EXISTS tombstones(id TEXT PRIMARY KEY, reason TEXT)")
        self.con.execute("CREATE TABLE IF NOT EXISTS derived(id TEXT PRIMARY KEY, refs TEXT)")
        self.con.commit()

    def write_records(self, records: list[Record]):
        self.con.executemany("INSERT OR REPLACE INTO records(id,json,deleted) VALUES(?,?,0)",
                             [(r.id, json.dumps(r.to_public(), ensure_ascii=False)) for r in records])
        self.con.commit()

    def all_records(self) -> list[Record]:
        rows = self.con.execute("SELECT json FROM records").fetchall()
        return [Record(**json.loads(x[0])) for x in rows]

    def delete_cascade(self, rid: str) -> list[str]:
        removed = [rid]
        self.con.execute("INSERT OR REPLACE INTO tombstones(id,reason) VALUES(?,?)", (rid, "user_delete"))
        self.con.execute("UPDATE records SET deleted=1 WHERE id=?", (rid,))
        # find derived digests whose summary_of references rid; drop them too
        rows = self.con.execute("SELECT id, json FROM records WHERE deleted=0").fetchall()
        for did, js in rows:
            d = json.loads(js)
            if rid in (d.get("summary_of") or []):
                self.con.execute("UPDATE records SET deleted=1 WHERE id=?", (did,))
                self.con.execute("INSERT OR REPLACE INTO tombstones(id,reason) VALUES(?,?)", (did, "derived_from_deleted"))
                removed.append(did)
        self.con.execute("DELETE FROM derived WHERE refs LIKE ?", (f"%{rid}%",))
        self.con.commit()
        return removed

    def reload_records(self) -> list[Record]:
        rows = self.con.execute("SELECT json FROM records WHERE deleted=0").fetchall()
        return [Record(**json.loads(x[0])) for x in rows]

    def close(self):
        self.con.close()
