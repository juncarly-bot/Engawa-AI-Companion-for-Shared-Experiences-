"""Stage-4 memory core: non-destructive gzip archive + selective rehydration with
salient-token (numeric/proper-noun/katakana) inverted index and time-bias-free archive search.
Also builds a real-book (public-domain Botchan / Kokoro) long-term reading-memory benchmark.
"""
from __future__ import annotations
import copy, gzip, hashlib, json, math, re, sys, unicodedata
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
ROOT = HERE.parents[4]
STAGE3 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage3"
STAGE2 = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "stage2"
COG_SCRIPTS = ROOT / "Engawa-research-stage3" / "research" / "continuous-cognition-lab" / "scripts"
sys.path.insert(0, str(STAGE2 / "scripts")); sys.path.insert(0, str(COG_SCRIPTS)); sys.path.insert(0, str(STAGE3 / "scripts"))
from engawa_memory import Record, DAY_MS, valid_at, terms  # noqa: E402
from stage2_memory import M_v1, QueryInput, infer_intent  # noqa: E402
try:
    from stage2_memory import _order_direction, _STATE_RE  # noqa: E402
except Exception:
    def _order_direction(text): return "late" if re.search(r"後|後半|最後", text) else "early"
    _STATE_RE = re.compile(r"現在|今|時点|状態|目標")

NUM_RE = re.compile(r"[0-9０-９]+|[一二三四五六七八九十百千万億〇零]+")
KATA_RE = re.compile(r"[ァ-ヶー]{2,}")
KANJI_RE = re.compile(r"[一-龥]{2,}")


def salient_tokens(text, record=None):
    toks = set(NUM_RE.findall(text or ""))
    if record is not None:
        toks |= {str(x) for x in (record.numbers or [])}
        toks |= {str(x) for x in (record.proper_nouns or [])}
    toks |= set(KATA_RE.findall(text or ""))
    # drop pure generic single-kanji numerals that are too common? keep numeric tokens length>=1
    return {t for t in toks if t}


def build_archive_index(archived):
    idx = defaultdict(list)
    for r in archived:
        for t in salient_tokens(r.text, r):
            idx[t].append(r.id)
    return idx


def select_index_candidates(qtext, archive_index, archived_ids, k=5):
    toks = salient_tokens(qtext)
    hits = []
    for t in toks:
        for rid in archive_index.get(t, []):
            if rid not in hits: hits.append(rid)
    return hits[:k]


def ser(r): return json.dumps(r.to_public(), ensure_ascii=False, separators=(",", ":"))


def stats_storage(records, active, archived):
    arch_raw = "\n".join(ser(r) for r in archived).encode("utf-8")
    gz = gzip.compress(arch_raw, compresslevel=9)
    act_raw = len("\n".join(ser(r) for r in active).encode("utf-8"))
    all_raw = len("\n".join(ser(r) for r in records).encode("utf-8"))
    return {"active_records": len(active), "archived_records": len(archived), "active_json_bytes": act_raw,
            "archive_raw_json_bytes": len(arch_raw), "archive_gzip_bytes": len(gz),
            "total_gzip_storage_bytes": act_raw + len(gz), "raw_all_json_bytes": all_raw,
            "storage_ratio_vs_raw": round((act_raw + len(gz)) / max(1, all_raw), 3),
            "archive_compression_vs_raw": round(1 - len(gz) / max(1, len(arch_raw)), 3)}


def build_real_active_archive(records, now, hard_archive=True):
    """Real-book policy: keep recent (<45d), approved/high-importance, reinforced 1/7 active;
    archive the rest; create per-scene digest from top-2 importance chunks in that scene."""
    active, archived = [], []
    by_ep = defaultdict(list)
    for r in records:
        if r.kind != "episode":
            active.append(r); continue
        age_days = max(0.0, (now - r.recorded_at) / DAY_MS)
        pinned = r.approved or r.importance >= 65 or ((int(hashlib.sha256(r.id.encode()).hexdigest()[:8], 16) % 7) == 0) or age_days < 45
        (active if pinned else archived).append(r)
        by_ep[(r.work, r.episode)].append(r)
    aset = {r.id for r in archived}
    digests = []
    for (work, ep), rows in by_ep.items():
        if not any(r.id in aset for r in rows): continue
        top = sorted(rows, key=lambda r: (-r.importance, r.id))[:2]
        d = Record(id=f"{work}/r_digest{ep}", text=f"[要約 scene{ep}] " + "。".join(r.text[:70] for r in top),
                   kind="summary", work=work, episode=int(ep) if str(ep).isdigit() else 0, pos=max(r.pos for r in rows),
                   recorded_at=min(r.recorded_at for r in rows), importance=max(r.importance for r in rows),
                   confidence=75, source="ai", summary_of=[r.id for r in rows])
        digests.append(d)
    active_all = active + digests
    return active_all, archived


def clean_book(path):
    t = Path(path).read_text(encoding="utf-8-sig").replace("\r", "")
    t = t.replace('class="main_text">', "")
    # remove Aozora-ish notes / separator lines
    t = re.sub(r"^[０-９一二三四五六七八九十]+$", "", t, flags=re.M)
    return t


def chunk_book(text, work, chunk_chars=150, t0_ms=1_800_000_000_000, span_days=730):
    # sentence split keeping punctuation
    sents = [s.strip() for s in re.split(r"(?<=[。！？])|\n+", text) if s.strip()]
    chunks = []; cur = ""
    for s in sents:
        if len(cur) + len(s) > chunk_chars and cur:
            chunks.append(cur); cur = s
        else:
            cur += s
    if cur: chunks.append(cur)
    # merge very short fragments
    merged = []
    for c in chunks:
        if merged and len(c) < 40: merged[-1] += c
        else: merged.append(c)
    chunks = merged
    n = len(chunks)
    recs = []
    for i, c in enumerate(chunks):
        rec_ts = t0_ms + int(i / max(1, n - 1) * span_days * DAY_MS)
        nums = NUM_RE.findall(c); katas = KATA_RE.findall(c)
        # heuristic importance: numerals + rare katakana + dialogue + length
        imp = 35
        if nums: imp += 15
        if katas: imp += 10
        if any(k in c for k in ("「", "」")): imp += 5
        if len(c) > 110: imp += 5
        rec = Record(id=f"{work}/c{i:04d}", text=c, kind="episode", work=work, episode=i // 10, pos=i * 1000,
                     recorded_at=rec_ts, valid_from=i * 1000, importance=min(95, imp), confidence=90,
                     source="text", modality="text", numbers=nums, proper_nouns=katas)
        recs.append(rec)
    return recs


def build_real_queries(records, seed=404):
    """Auto-generated verifiable queries from real book text: unique numeric tokens,
    unique katakana keywords, and order queries from pairs of distant unique keywords."""
    import random
    rng = random.Random(seed)
    by_work = defaultdict(list)
    for r in records: by_work[r.work].append(r)
    queries = []
    for work, rs in by_work.items():
        tok2ids = defaultdict(set)
        for r in rs:
            for t in set(NUM_RE.findall(r.text)) | set(KATA_RE.findall(r.text)):
                tok2ids[t].add(r.id)
        # numeric queries
        num_unique = [(t, next(iter(ids))) for t, ids in tok2ids.items() if len(ids) == 1 and NUM_RE.fullmatch(t) and len(t) >= 1]
        rng.shuffle(num_unique)
        for t, rid in num_unique[:120]:
            queries.append({"id": f"{work}/num/{t}", "qtype": "number_span", "text": f"「{t}」を含む場面は？", "work": work,
                            "correct": [rid], "span": t, "pos_target": next(r.pos for r in rs if r.id == rid)})
        # keyword (katakana unique) queries
        kw_unique = [(t, next(iter(ids))) for t, ids in tok2ids.items() if len(ids) == 1 and KATA_RE.fullmatch(t) and 2 <= len(t) <= 8]
        rng.shuffle(kw_unique)
        for t, rid in kw_unique[:120]:
            queries.append({"id": f"{work}/kw/{t}", "qtype": "keyword_lookup", "text": f"「{t}」について書かれた場面は？", "work": work,
                            "correct": [rid], "span": t, "pos_target": next(r.pos for r in rs if r.id == rid)})
        # order queries from pairs of unique keywords in distant chunks
        by_id = {r.id: r for r in rs}
        kws = [(t, next(iter(ids))) for t, ids in tok2ids.items() if len(ids) == 1 and (KATA_RE.fullmatch(t) or NUM_RE.fullmatch(t)) and 2 <= len(t) <= 8]
        rng.shuffle(kws)
        used = 0
        for i in range(0, min(len(kws) - 1, 400), 2):
            (a, ra), (b, rb) = kws[i], kws[i + 1]
            if ra == rb: continue
            pa, pb = by_id[ra].pos, by_id[rb].pos
            if abs(pa - pb) < 50000: continue
            earlier = ra if pa < pb else rb
            queries.append({"id": f"{work}/order/{a}_{b}", "qtype": "order", "text": f"「{a}」と「{b}」の場面はどちらが先に起きた？",
                            "work": work, "a": a, "b": b, "a_id": ra, "b_id": rb, "correct": [earlier],
                            "span": "", "pos_target": min(pa, pb)})
            used += 1
            if used >= 80: break
    return queries


def q_input(q, now_ms):
    return QueryInput(id=q["id"], text=q["text"], work=q.get("work", ""), cap_pos=10**15, now_ms=now_ms, top_k=10)


def rank_with_m1(recs, q, now_ms, use_time=True, include_summary=False, top_k=10):
    m = M_v1(copy.deepcopy(recs), use_time=use_time, include_summary=include_summary)
    return m.rank(q_input(q, now_ms), top_k)


class FastRanker:
    """Fast re-implementation of M_v1 scoring with per-record tokenization cached once.
    Avoids rebuilding a token index for every query; same BM25/type/time/AV scoring formula."""
    def __init__(self, records):
        self.records = {r.id: r for r in records if not r.deleted}
        self.tf = {}; self.dlen = {};
        for rid, r in self.records.items():
            cnt = {}
            for t in terms(r.text):
                cnt[t] = cnt.get(t, 0) + 1
            self.tf[rid] = cnt; self.dlen[rid] = sum(cnt.values())
        self.max_pos = max((r.pos for r in self.records.values() if r.pos >= 0), default=0)

    def _bm25(self, qtext, cand_ids):
        if not cand_ids: return {}
        qterms = list(dict.fromkeys(terms(qtext)))
        if not qterms: return {}
        n = len(cand_ids)
        avgdl = sum(self.dlen[i] for i in cand_ids) / n
        if avgdl <= 0: return {}
        df = {}
        for t in qterms:
            df[t] = sum(1 for i in cand_ids if t in self.tf[i])
        k1, b = 1.2, 0.75
        out = {}
        for i in cand_ids:
            tf = self.tf[i]; dl = self.dlen[i]; s = 0.0
            for t in qterms:
                f = tf.get(t, 0)
                if f:
                    idf = math.log(1 + (n - df[t] + 0.5) / (df[t] + 0.5))
                    s += idf * f * (k1 + 1) / (f + k1 * (1 - b + b * dl / avgdl))
            if s > 0: out[i] = s
        return out

    def _match_span(self, span, cand_ids, work):
        raw = self._bm25(span, [i for i in cand_ids if (not work or self.records[i].work == work)])
        if not raw:
            # exact substring fallback
            for i in cand_ids:
                if span and span in self.records[i].text: raw[i] = 1.0
        if not raw: return None
        best = sorted(raw.items(), key=lambda kv: (-kv[1], kv[0]))[0][0]
        return best

    def rank(self, qtext, pool_ids, now_ms, work="", cap_pos=10**15, use_time=True, include_summary=True, type_filter=True, top_k=10):
        intent = infer_intent(qtext)
        recs = self.records
        cand_ids = [i for i in pool_ids if i in recs and not recs[i].deleted and (include_summary or recs[i].kind != "summary")
                    and (not work or not recs[i].work or recs[i].work == work)
                    and (now_ms <= 0 or recs[i].recorded_at <= now_ms or not use_time)]
        if not cand_ids: return []
        if intent == "order":
            spans = re.findall(r"「([^」]*)」", qtext)
            if len(spans) >= 2:
                a = self._match_span(spans[0], cand_ids, work); b = self._match_span(spans[1], cand_ids, work)
                if a and b and a != b:
                    ra, rb = recs[a], recs[b]
                    early, late = (a, b) if ra.pos <= rb.pos else (b, a)
                    picked = early if _order_direction(qtext) == "early" else late
                    other = late if picked == early else early
                    return [picked, other] + [x for x in cand_ids if x not in (picked, other)][:max(0, top_k - 2)][:top_k - 2]
            return []
        if type_filter:
            if intent == "fact": cand_ids = [i for i in cand_ids if recs[i].kind != "prediction"]
            elif intent == "prediction": cand_ids = [i for i in cand_ids if recs[i].kind == "prediction"]
            elif intent == "opinion": cand_ids = [i for i in cand_ids if recs[i].kind == "opinion"]
        state = bool(_STATE_RE.search(qtext)) or intent in ("fact", "prediction")
        if state:
            as_of = cap_pos if cap_pos >= 0 else self.max_pos
            cand_ids = [i for i in cand_ids if not (recs[i].kind == "fact" and recs[i].pos >= 0 and not valid_at(recs[i], as_of))]
        raw = self._bm25(qtext, cand_ids)
        if not raw: return []
        maxraw = max(raw.values())
        scored = []
        for i in cand_ids:
            bm = raw.get(i, 0.0)
            if bm <= 0: continue
            r = recs[i]
            ratio = bm / maxraw
            conf = max(0, min(100, r.confidence)) / 100.0
            tm = 0.7
            if type_filter:
                if intent == "fact": tm = 1.0 if r.kind != "prediction" else 0.0
                elif intent == "prediction": tm = 1.0 if r.kind == "prediction" else 0.0
                elif intent == "opinion": tm = 1.0 if r.kind == "opinion" else 0.0
                elif intent == "order": tm = 1.0 if r.kind == "episode" else 0.0
            if use_time and r.recorded_at > 0 and now_ms >= r.recorded_at:
                recency = math.pow(2.0, -max(0.0, (now_ms - r.recorded_at) / 1000.0) / 600.0)
            else:
                recency = 0.0
            s = 0.60 * ratio + 0.20 * conf + 0.10 * tm + 0.10 * recency
            if r.modality in ("visual", "audio"):
                for j in cand_ids:
                    o = recs[j]
                    if j != i and o.modality != r.modality and o.modality in ("visual", "audio") and o.work == r.work and abs(o.pos - r.pos) <= 2000 and (set(r.entities) & set(o.entities)):
                        s += 0.05; break
            scored.append((s, i))
        scored.sort(key=lambda x: (-x[0], x[1]))
        return [i for _, i in scored[:top_k]]


def rank_order_query(q, active, hydrated, qtext, now_ms):
    """Retrieve the two quoted spans separately from the available memory and decide earlier."""
    spans = re.findall(r"「([^」]+)」", qtext)
    if len(spans) < 2: return None
    out = []
    pool = active + hydrated
    m = M_v1(copy.deepcopy(pool), use_time=False, include_summary=True)
    for sp in spans[:2]:
        top = m.rank(QueryInput(id=q["id"] + sp, text=sp, work=q.get("work", ""), cap_pos=10**15, now_ms=now_ms, top_k=10), 10)
        if not top: out.append(None); continue
        # choose highest-ranked record that contains the span text (exact keyword)
        recmap = {r.id: r for r in pool}
        hit = next((rid for rid in top if sp in recmap[rid].text), top[0])
        out.append(hit)
    if None in out: return None
    recmap = {r.id: r for r in pool}
    a, b = out
    if a == b: return None
    return a if recmap[a].pos <= recmap[b].pos else b
