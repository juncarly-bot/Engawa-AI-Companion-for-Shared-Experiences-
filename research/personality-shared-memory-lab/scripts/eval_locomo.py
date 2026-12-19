"""Evaluate retrieval on the public LoCoMo dataset (CC BY-NC 4.0, research/non-commercial).

Data is kept outside the repository (temp path); only aggregate metrics and a
license/data manifest are written to results/. LoCoMo is a public benchmark, not
human evaluation of this lab's own companion.
"""
from __future__ import annotations

import ast
import json
import sqlite3
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path

import numpy as np

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src"))
from engawa_psm.retrieval import Embedder, EMBED_CACHE_DEFAULT, fts_query, fts_token_string

DATA = Path(r"C:\Users\junca\AppData\Local\Temp\opencode\psm_raw_locomo10.json")
OUT = ROOT / "results"


def parse_turns(sample):
    conv = sample["conversation"]
    docs = []
    for k, v in conv.items():
        if not k.startswith("session_") or k.endswith("date_time"):
            continue
        try:
            turns = ast.literal_eval(v) if isinstance(v, str) else v
        except Exception:
            continue
        if not isinstance(turns, list):
            continue
        sess = k
        for t in turns:
            if not isinstance(t, dict):
                continue
            text = (t.get("text") or "") + (" " + t.get("blip_caption", "") if t.get("blip_caption") else "")
            docs.append({"dia_id": t.get("dia_id", ""), "session": sess, "speaker": t.get("speaker", ""),
                         "text": f"{t.get('speaker','')}: {text.strip()}"})
    return docs


def eval_sample(sample, emb, store_con, fts_table="f"):
    docs = parse_turns(sample)
    doc_by_id = {d["dia_id"]: d for d in docs}
    # insert into FTS + embeddings
    rows = [(i + 1, d["dia_id"], d["session"], fts_token_string(d["text"]), d["text"]) for i, d in enumerate(docs)]
    con = store_con
    con.execute(f"DELETE FROM {fts_table}")
    con.executemany(f"INSERT INTO {fts_table}(rowid, tokens) VALUES (?,?)", [(r[0], r[3]) for r in rows])
    id_by_row = {i + 1: d for i, d in enumerate(docs)}
    emb_docs = emb.encode([d["text"] for d in docs]) if docs else np.zeros((0, emb.dim), dtype=np.float32)
    res = []
    for q in sample.get("qa", []):
        question = q.get("question", "")
        ev = q.get("evidence", [])
        if isinstance(ev, str):
            ev = [x.strip() for x in ev.replace(";", ",").split(",") if x.strip()]
        elif isinstance(ev, list):
            ev = [str(x) for x in ev]
        else:
            ev = []
        gold = [x for x in ev if x in doc_by_id]
        unanswerable = (str(q.get("category")) in ("5", "5.0")) or len(ev) == 0
        # lexical
        out = {"sample_id": sample.get("sample_id"), "category": q.get("category"), "question": question,
               "gold": ev, "unanswerable": unanswerable, "gold_in_corpus": len(gold) > 0}
        lat = {}
        try:
            t0 = time.perf_counter()
            rr = con.execute(f"SELECT rowid FROM {fts_table} WHERE {fts_table} MATCH ? ORDER BY bm25({fts_table}) LIMIT 10",
                             (fts_query(question),)).fetchall()
            lat["lex_ms"] = (time.perf_counter() - t0) * 1000
            out["lex_ids"] = [id_by_row[r[0]]["dia_id"] for r in rr if r[0] in id_by_row]
        except Exception as e:
            out["lex_ids"] = []
            out["lex_err"] = repr(e)[:80]
        t0 = time.perf_counter()
        qv = emb.encode([question])[0]
        sims = emb_docs @ qv if len(emb_docs) else np.zeros(0)
        top = np.argsort(-sims)[:10] if len(sims) else []
        lat["sem_ms"] = (time.perf_counter() - t0) * 1000
        out["sem_ids"] = [docs[int(i)]["dia_id"] for i in top]
        # hybrid RRF
        rrf = defaultdict(float)
        for rank, did in enumerate(out["lex_ids"], 1):
            rrf[did] += 1.0 / (60 + rank)
        for rank, did in enumerate(out["sem_ids"], 1):
            rrf[did] += 1.0 / (60 + rank)
        out["hyb_ids"] = [d for d, _s in sorted(rrf.items(), key=lambda x: x[1], reverse=True)[:10]]
        out["lat"] = lat
        if not unanswerable and gold:
            gsess = {doc_by_id[g]["session"] for g in gold}
            for method in ("lex", "sem", "hyb"):
                ids = out[method + "_ids"]
                out[method + "_hit@10"] = any(g in ids for g in gold)
                out[method + "_hit@1"] = bool(ids and ids[0] in gold)
                out[method + "_session@10"] = any((next((d["session"] for d in docs if d["dia_id"] == i), None) in gsess) for i in ids)
        res.append(out)
    return res


def main():
    data = json.loads(DATA.read_text(encoding="utf-8"))
    emb = Embedder(EMBED_CACHE_DEFAULT)
    con = sqlite3.connect(":memory:")
    con.execute("CREATE VIRTUAL TABLE f USING fts5(tokens)")
    rows = []
    t0 = time.perf_counter()
    for s in data:
        rows.extend(eval_sample(s, emb, con))
    cat = defaultdict(list)
    for r in rows:
        if r.get("gold_in_corpus") and not r.get("unanswerable"):
            cat[str(r["category"])].append(r)
    def agg(rs):
        if not rs: return {}
        d = {"n": len(rs)}
        for m in ("lex", "sem", "hyb"):
            for k in ("hit@10", "hit@1", "session@10"):
                d[f"{m}_{k}"] = round(float(np.mean([bool(r.get(f"{m}_{k}")) for r in rs])), 4)
        return d
    ans = [r for r in rows if r.get("gold_in_corpus")]
    out = {
        "dataset": "LoCoMo (snap-research/LoCoMo data/locomo10.json; CC BY-NC 4.0; research/non-commercial)",
        "n_samples": len(data), "n_questions": len(rows), "n_with_evidence_in_corpus": len(ans),
        "gold_in_corpus_rate": round(len(ans) / max(1, len(rows)), 4),
        "overall": agg(ans),
        "by_category": {k: agg(v) for k, v in sorted(cat.items(), key=lambda kv: str(kv[0]))},
        "lexical_errors": sum(1 for r in rows if r.get("lex_err")),
        "elapsed_s": round(time.perf_counter() - t0, 2),
        "note": "Only retrieval evidence hit metrics on English public dialogues. No answer generation / LLM judge / human evaluation. Raw data is not committed.",
    }
    OUT.mkdir(parents=True, exist_ok=True)
    (OUT / "locomo_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    print(json.dumps({k: out[k] for k in ["n_questions", "n_with_evidence_in_corpus", "gold_in_corpus_rate", "overall", "elapsed_s"]}, indent=1))
    for k, v in out["by_category"].items():
        print("cat", k, v)


if __name__ == "__main__":
    main()
