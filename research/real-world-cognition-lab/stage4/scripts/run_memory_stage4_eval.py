"""Stage-4 long-term memory evaluation (CPU, fast re-implementation of M_v1 scoring):
 (A) Controlled Stage-2 synthetic corpus 5 seeds, 90/180/365 days: active-only vs
     lex5-time (Stage-3 baseline) vs lex5-notime vs salient-token indexed rehydration.
 (B) Real public-domain books (Botchan, Kokoro) reading-memory benchmark:
     progressive corpus growth at 90/180/365/730 days, auto-generated verifiable
     numeric/keyword/order queries, archive gzip storage, selective rehydration.
"""
from __future__ import annotations
import copy, csv, json, re, sys, time
from collections import defaultdict
from pathlib import Path
import numpy as np

HERE = Path(__file__).resolve().parent
STAGE4 = HERE.parents[0]
sys.path.insert(0, str(HERE))
from stage4_memory import (DAY_MS, Record, FastRanker, QueryInput,
                           build_archive_index, select_index_candidates, stats_storage,
                           build_real_active_archive, clean_book, chunk_book, build_real_queries)
RESULTS = STAGE4 / "results"; RESULTS.mkdir(exist_ok=True)
RAW = STAGE4 / "data_raw"


def synth_conditions(seed, recs, qs0, answers, age, active, archived):
    all_ids = [r.id for r in recs]; active_ids = [r.id for r in active]; arch_ids = [r.id for r in archived]
    fr = FastRanker(recs)
    amap = {r.id: r for r in active}; rmap = {r.id: r for r in recs}
    arch_index = build_archive_index(archived)
    archived_set = set(arch_ids)
    tops = {c: {} for c in ["full_raw", "active_only", "rehyd_lex5_time", "rehyd_lex5_notime", "rehyd_indexed_union"]}
    hyd_hits = {"lex_time": [], "lex_notime": [], "indexed_union": []}
    for q in qs0:
        common = dict(work=q.work, cap_pos=q.cap_pos, now_ms=q.now_ms, include_summary=True, top_k=10)
        tops["full_raw"][q.id] = fr.rank(q.text, all_ids, **common)
        tops["active_only"][q.id] = fr.rank(q.text, active_ids, **common)
        lex_time = fr.rank(q.text, arch_ids, use_time=True, type_filter=False, **common)[:5]
        lex_nt = fr.rank(q.text, arch_ids, use_time=False, type_filter=False, **common)[:5]
        idx = select_index_candidates(q.text, arch_index, archived_set, k=5)
        union = []
        for rid in idx[:5] + lex_nt[:3]:
            if rid not in union: union.append(rid)
        union = union[:8]
        correct = set(answers[q.id]["correct"])
        hyd_hits["lex_time"].append(int(bool(correct & set(lex_time))))
        hyd_hits["lex_notime"].append(int(bool(correct & set(lex_nt))))
        hyd_hits["indexed_union"].append(int(bool(correct & (set(idx[:5]) | set(lex_nt[:3])))))
        for cname, hyd in [("rehyd_lex5_time", lex_time), ("rehyd_lex5_notime", lex_nt), ("rehyd_indexed_union", union)]:
            pool = active_ids + [i for i in hyd if i in amap or i in archived_set]
            # dedupe
            seen = set(); pool2 = []
            for i in pool:
                if i not in seen: seen.add(i); pool2.append(i)
            tops[cname][q.id] = fr.rank(q.text, pool2, **common)
    out = {}
    for cname, perq in tops.items():
        met = defaultdict(list)
        for q in qs0:
            a = answers[q.id]; top = perq[q.id]
            correct = a["correct"]
            if q.qtype == "order":
                met["order"].append(int(bool(top[:1]) and top[0] in correct)); continue
            hit = any(c in top[:10] for c in correct)
            met["detail"].append(int(hit))
            if q.qtype == "number_span":
                span = a.get("answer_span") or ""
                hitn = False
                if span:
                    for rid in top[:10]:
                        rr = rmap.get(rid)
                        if rr is not None and span in rr.text: hitn = True; break
                met["number"].append(int(hitn))
            target = next((c for c in correct if c in rmap), None)
            if target in archived_set:
                met["low_hit"].append(int(hit))
            elif target:
                met["imp_hit"].append(int(hit))
        def mean(k):
            v = met.get(k, []); return round(float(np.mean(v)), 4) if v else None
        out[cname] = {"detail_hit@10": mean("detail"), "important_detail_hit@10": mean("imp_hit"),
                      "low_importance_detail_hit@10": mean("low_hit"), "number_span_retention@10": mean("number"), "order_accuracy": mean("order")}
    out["_hydration_hit"] = {k: round(float(np.mean(v)), 4) for k, v in hyd_hits.items()}
    return out


def run_synthetic():
    from synth_suite import build_corpus, build_queries, T0
    from run_memory_rehydration_eval import build_active_and_archive
    rows = []; agg_rows = []
    for seed in [42, 101, 202, 303, 404]:
        recs, meta = build_corpus(seed)
        qs0 = build_queries(recs, meta, seed)
        base_now = max(r.recorded_at for r in recs)
        answers = {q.id: {"qtype": q.qtype, "correct": list(q.correct), "answer_span": q.answer_span} for q in qs0}
        for age in (0, 90, 180, 365):
            qs = copy.deepcopy(qs0)
            if age == 0:
                active, archived = recs, []
                st = stats_storage(recs, recs, [])
                now = base_now
            else:
                now = base_now + age * DAY_MS
                dd = (now - T0) / DAY_MS
                for q in qs: q.now_ms = int(q.now_ms + dd * DAY_MS)
                active, archived, s3stats = build_active_and_archive(recs, now)
                st = stats_storage(recs, active, archived)
            res = synth_conditions(seed, recs, qs, answers, age, active, archived)
            if age == 0:
                res = {k: v for k, v in res.items() if k in ("full_raw", "_hydration_hit")}
            for cname, vals in res.items():
                if cname == "_hydration_hit":
                    rows.append({"seed": seed, "age_days": age, "condition": "_hydration_hit", **vals, "n_active": len(active), "n_archived": len(archived)})
                else:
                    rows.append({"seed": seed, "age_days": age, "condition": cname, **vals,
                                 "storage_ratio_vs_raw": st["storage_ratio_vs_raw"], "archive_compression_vs_raw": st["archive_compression_vs_raw"],
                                 "n_active": len(active), "n_archived": len(archived)})
        print("synthetic seed", seed, "done", flush=True)
    # aggregate
    agg = {}
    for age in (0, 90, 180, 365):
        agg[str(age)] = {}
        for c in ["full_raw", "active_only", "rehyd_lex5_time", "rehyd_lex5_notime", "rehyd_indexed_union"]:
            rr = [r for r in rows if r["age_days"] == age and r["condition"] == c and r.get("detail_hit@10") is not None]
            if rr:
                keys = ["detail_hit@10", "important_detail_hit@10", "low_importance_detail_hit@10", "number_span_retention@10", "order_accuracy"]
                agg[str(age)][c] = {k: round(float(np.mean([r[k] for r in rr if r.get(k) is not None])), 4) if any(r.get(k) is not None for r in rr) else None for k in keys}
    return rows, agg


def run_real_books():
    t0 = time.time()
    all_recs = []
    for work, fn in [("botchan", "botchan.txt"), ("kokoro", "kokoro.txt")]:
        txt = clean_book(RAW / fn)
        rs = chunk_book(txt, work, chunk_chars=220)
        all_recs.extend(rs)
        print(work, "chunks", len(rs), "chars", sum(len(r.text) for r in rs), flush=True)
    queries = build_real_queries(all_recs, seed=404)
    print("real queries", len(queries), {qt: sum(1 for q in queries if q["qtype"] == qt) for qt in ("number_span", "keyword_lookup", "order")}, flush=True)
    base_t0 = min(r.recorded_at for r in all_recs)
    rows = []
    for age in (90, 180, 365, 730):
        now = base_t0 + age * DAY_MS
        corpus = [r for r in all_recs if r.recorded_at <= now]
        cmap = {r.id: r for r in corpus}
        def present(q):
            if q["qtype"] == "order": return q["a_id"] in cmap and q["b_id"] in cmap
            return q["correct"][0] in cmap
        qs = [q for q in queries if present(q)]
        active, archived = build_real_active_archive(corpus, now)
        active_ids = [r.id for r in active]; arch_ids = [r.id for r in archived]; corpus_ids = [r.id for r in corpus]
        amap = {r.id: r for r in active}; arch_map = {r.id: r for r in archived}
        arch_set = set(arch_ids)
        st = stats_storage(corpus, active, archived)
        fr = FastRanker(corpus)
        arch_index = build_archive_index(archived)
        conds = ["full_raw", "active_only", "rehyd_lex5_notime", "rehyd_indexed_union"]
        met = {c: defaultdict(list) for c in conds}
        hyd_hits = {"lex_notime": [], "indexed_union": []}
        for q in qs:
            common = dict(work=q["work"], cap_pos=10**15, now_ms=now, include_summary=True, top_k=10)
            target = q["correct"][0]
            if q["qtype"] == "order":
                for cname, pool in [("full_raw", corpus_ids), ("active_only", active_ids)]:
                    top = fr.rank(q["text"], pool, **common)
                    met[cname]["order"].append(int(bool(top[:1]) and top[0] == target))
                lex = fr.rank(q["text"], arch_ids, use_time=False, type_filter=False, **common)[:5]
                idx = select_index_candidates(q["text"], arch_index, arch_set, k=5)
                union = []
                for rid in idx + lex[:3]:
                    if rid not in union: union.append(rid)
                union = union[:8]
                for cname, hyd in [("rehyd_lex5_notime", lex), ("rehyd_indexed_union", union)]:
                    pool = active_ids + [i for i in hyd if i in arch_set]
                    seen = set(); pool2 = []
                    for i in pool:
                        if i not in seen: seen.add(i); pool2.append(i)
                    top = fr.rank(q["text"], pool2, **common)
                    met[cname]["order"].append(int(bool(top[:1]) and top[0] == target))
                continue
            top_full = fr.rank(q["text"], corpus_ids, **common)
            top_act = fr.rank(q["text"], active_ids, **common)
            lex = fr.rank(q["text"], arch_ids, use_time=False, type_filter=False, **common)[:5]
            idx = select_index_candidates(q["text"], arch_index, arch_set, k=5)
            union = []
            for rid in idx + lex[:3]:
                if rid not in union: union.append(rid)
            union = union[:8]
            hyd_hits["lex_notime"].append(int(target in set(lex)))
            hyd_hits["indexed_union"].append(int(target in set(union)))
            for cname, top in [("full_raw", top_full), ("active_only", top_act)]:
                met[cname][q["qtype"]].append(int(target in top[:10])); met[cname]["detail"].append(int(target in top[:10]))
            for cname, hyd in [("rehyd_lex5_notime", lex), ("rehyd_indexed_union", union)]:
                pool = active_ids + [i for i in hyd if i in arch_set]
                seen = set(); pool2 = []
                for i in pool:
                    if i not in seen: seen.add(i); pool2.append(i)
                top = fr.rank(q["text"], pool2, **common)
                met[cname][q["qtype"]].append(int(target in top[:10])); met[cname]["detail"].append(int(target in top[:10]))
        def mval(c, k):
            v = met[c].get(k, []); return round(float(np.mean(v)), 4) if v else None
        for c in conds:
            rows.append({"age_days": age, "condition": c, "n_corpus": len(corpus), "n_active": len(active), "n_archived": len(archived), "n_queries": len(qs),
                         "number_span_hit@10": mval(c, "number_span"), "keyword_lookup_hit@10": mval(c, "keyword_lookup"),
                         "detail_hit@10": mval(c, "detail"), "order_accuracy": mval(c, "order"),
                         "storage_ratio_vs_raw": st["storage_ratio_vs_raw"], "archive_compression_vs_raw": st["archive_compression_vs_raw"],
                         "total_gzip_storage_bytes": st["total_gzip_storage_bytes"], "raw_all_json_bytes": st["raw_all_json_bytes"]})
        rows.append({"age_days": age, "condition": "_hydration_hit", "lex_notime": round(float(np.mean(hyd_hits["lex_notime"])), 4) if hyd_hits["lex_notime"] else None,
                     "indexed_union": round(float(np.mean(hyd_hits["indexed_union"])), 4) if hyd_hits["indexed_union"] else None})
        print("real age", age, "corpus", len(corpus), "queries", len(qs), "ratio", st["storage_ratio_vs_raw"], "t", round(time.time() - t0, 1), flush=True)
    agg = {}
    for age in (90, 180, 365, 730):
        agg[str(age)] = {}
        for c in ["full_raw", "active_only", "rehyd_lex5_notime", "rehyd_indexed_union"]:
            rr = [r for r in rows if r.get("age_days") == age and r.get("condition") == c]
            if rr:
                agg[str(age)][c] = {k: rr[0].get(k) for k in ("n_corpus", "n_active", "n_archived", "n_queries", "number_span_hit@10", "keyword_lookup_hit@10", "detail_hit@10", "order_accuracy", "storage_ratio_vs_raw", "archive_compression_vs_raw")}
    return {"rows": rows, "agg": agg, "n_total_records": len(all_recs), "n_total_queries": len(queries),
            "qtype_total": {qt: sum(1 for q in queries if q["qtype"] == qt) for qt in ("number_span", "keyword_lookup", "order")},
            "source": "public-domain Japanese books in data_raw (botchan.txt, kokoro.txt) chunked 220 chars; timestamps progressive over 730 days", "elapsed_s": round(time.time() - t0, 1)}


def main():
    syn_rows, syn_agg = run_synthetic()
    real = run_real_books()
    out = {"synthetic": {"attribute": "Stage-2 controlled_v2 synthetic (5 seeds); same corpus as Stage-3", "aggregate": syn_agg, "rows": syn_rows},
           "real_books": real}
    (RESULTS / "memory_stage4_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    with (RESULTS / "memory_stage4_eval.csv").open("w", newline="", encoding="utf-8-sig") as f:
        keys = sorted({k for r in syn_rows + real["rows"] for k in r} | {"benchmark"})
        w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore"); w.writeheader()
        w.writerows([{"benchmark": "synthetic_controlled_v2", **r} for r in syn_rows] + [{"benchmark": "real_books_botchan_kokoro", **r} for r in real["rows"]])
    print("SYN", json.dumps(syn_agg, ensure_ascii=False, indent=1))
    print("REAL", json.dumps(real["agg"], ensure_ascii=False, indent=1))


if __name__ == "__main__":
    main()
