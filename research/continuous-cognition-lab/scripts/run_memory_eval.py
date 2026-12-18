"""Run controlled memory-retrieval evaluation (B0, C1, C2, C3, C4, P1 + ablations)."""
from __future__ import annotations

import argparse
import copy
import csv
import json
import math
import os
import statistics
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

from engawa_memory import (
    B0System, C1VectorSystem, C2LogSystem, C3TemporalSystem, C4GraphSystem,
    P1IntegratedSystem, Record, Query, intent_of,
)
from synth_suite import build_corpus, build_queries, T0

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "results"


class Embedder:
    def __init__(self, model_name: str, device: str = "cpu", batch_size: int = 64):
        from sentence_transformers import SentenceTransformer
        self.model_name = model_name
        self.model = SentenceTransformer(model_name, device=device)
        self.batch_size = batch_size
        self.cache: dict[str, np.ndarray] = {}
        self.encode_calls = 0
        self.encode_texts = 0
        self.encode_seconds = 0.0
        # ruri-v3 uses the 1+3 prefix scheme; e5 uses query:/passage: prefixes.
        if "ruri" in model_name.lower():
            self.q_prefix, self.d_prefix = "検索クエリ: ", "検索文書: "
        elif "e5" in model_name.lower():
            self.q_prefix, self.d_prefix = "query: ", "passage: "
        else:
            self.q_prefix, self.d_prefix = "", ""

    def __call__(self, texts: list[str], role: str = "doc") -> np.ndarray:
        pref = self.q_prefix if role == "query" else self.d_prefix
        keys = [pref + t for t in texts]
        missing = [k for k in keys if k not in self.cache]
        uniq = list(dict.fromkeys(missing))
        if uniq:
            t0 = time.perf_counter()
            vecs = self.model.encode(uniq, batch_size=self.batch_size, normalize_embeddings=True,
                                     show_progress_bar=False, convert_to_numpy=True)
            self.encode_seconds += time.perf_counter() - t0
            self.encode_calls += 1
            self.encode_texts += len(uniq)
            for k, v in zip(uniq, vecs):
                self.cache[k] = np.asarray(v, dtype=np.float32)
        return np.stack([self.cache[k] for k in keys])


def ndcg_at_k(rels: list[int], k: int) -> float:
    dcg = sum(r / math.log2(i + 2) for i, r in enumerate(rels[:k]))
    ideal = sorted(rels, reverse=True)[:k]
    idcg = sum(r / math.log2(i + 2) for i, r in enumerate(ideal))
    return dcg / idcg if idcg > 0 else 0.0


def truth_matches(rid: str, q: Query, recmap: dict[str, Record]) -> bool:
    if rid in q.correct:
        return True
    rec = recmap.get(rid)
    if rec is not None and rec.summary_of:
        return any(s in q.correct for s in rec.summary_of)
    return False


def evaluate_system(system, queries: list[Query], recmap: dict[str, Record], topk: int = 10) -> tuple[dict, list[dict]]:
    per_q = []
    lat = []
    agg = defaultdict(list)
    for q in queries:
        t0 = time.perf_counter()
        ranked = system.rank(q, topk)
        ms = (time.perf_counter() - t0) * 1000
        lat.append(ms)
        rels = [1 if truth_matches(r, q, recmap) else 0 for r in ranked]
        rank_correct = next((i for i, v in enumerate(rels) if v), -1)
        hit5 = any(rels[:5])
        hit10 = any(rels[:10])
        # single-target relevance: a covering summary and the raw record are one answer
        r5 = 1.0 if hit5 else 0.0
        r10 = 1.0 if hit10 else 0.0
        mrr = 1.0 / (rank_correct + 1) if rank_correct >= 0 else 0.0
        ndcg = (1.0 / math.log2(rank_correct + 2)) if (rank_correct >= 0 and rank_correct < 10) else 0.0
        wrong_positions = [i for i, r in enumerate(ranked) if r in q.wrong]
        first_wrong = wrong_positions[0] if wrong_positions else -1
        wrong_above = first_wrong >= 0 and (rank_correct < 0 or first_wrong < rank_correct)
        wrong_in_top5 = any(r in q.wrong for r in ranked[:5])
        wrong_in_top10 = any(r in q.wrong for r in ranked[:10])
        span_hit = None
        if q.answer_span:
            span_hit = any(q.answer_span in recmap.get(r, Record(id="", text="")).text for r in ranked[:10])
        row = {
            "qid": q.id, "qtype": q.qtype, "intent": q.meta.get("intent", ""),
            "hit@1": int(rank_correct == 0), "hit@5": int(hit5), "hit@10": int(hit10),
            "recall@5": r5, "recall@10": r10, "mrr": mrr, "ndcg@10": ndcg,
            "wrong_above": int(wrong_above), "wrong_in_top5": int(wrong_in_top5),
            "wrong_in_top10": int(wrong_in_top10), "span_hit@10": None if span_hit is None else int(span_hit),
            "latency_ms": ms, "top10": ranked,
        }
        per_q.append(row)
        agg[q.qtype].append(row)

    def rate(rows, key):
        vals = [r[key] for r in rows if r[key] is not None]
        return (sum(vals) / len(vals)) if vals else 0.0

    answer_types = [t for t in agg if t not in ("order", "unobserved", "future_info")]
    ans_rows = [r for t in answer_types for r in agg[t]]
    summary = {
        "n_queries": len(queries),
        "recall@5": rate(ans_rows, "recall@5"),
        "recall@10": rate(ans_rows, "recall@10"),
        "hit@10": rate(ans_rows, "hit@10"),
        "ndcg@10": rate(ans_rows, "ndcg@10"),
        "mrr": rate(ans_rows, "mrr"),
        "latency_p50_ms": float(np.percentile(lat, 50)),
        "latency_p95_ms": float(np.percentile(lat, 95)),
    }
    # state error
    state_rows = agg["knowledge_update"] + agg["stale_location"] + agg["temporal"]
    summary["stale_state_error_rate"] = rate(state_rows, "wrong_above") if state_rows else 0.0
    summary["stale_state_n"] = len(state_rows)
    # order
    summary["order_accuracy"] = rate(agg["order"], "hit@1")
    summary["order_n"] = len(agg["order"])
    # prediction/fact confusion
    pf = agg["prediction_fact"]
    summary["prediction_fact_confusion_rate"] = rate(pf, "wrong_above")
    summary["prediction_fact_wrong_top5_rate"] = rate(pf, "wrong_in_top5")
    summary["prediction_fact_n"] = len(pf)
    for inten in ("fact", "prediction"):
        rows = [r for r in pf if r["intent"] == inten]
        summary[f"pf_confusion_{inten}"] = rate(rows, "wrong_above")
    # misrecall on same_name + unobserved
    mis_rows = agg["same_name"] + agg["unobserved"] + agg["future_info"]
    summary["misrecall_rate"] = rate(mis_rows, "wrong_in_top10")
    summary["same_name_confusion_rate"] = rate(agg["same_name"], "wrong_above")
    summary["unobserved_wrong_top10_rate"] = rate(agg["unobserved"], "wrong_in_top10")
    summary["future_information_leak_rate"] = rate(agg["future_info"], "wrong_in_top10")
    summary["revealed_fact_recall@10"] = rate(agg["revealed_fact"], "recall@10")
    # per-type
    summary["per_type"] = {}
    for t, rows in agg.items():
        summary["per_type"][t] = {
            "n": len(rows),
            "recall@5": rate(rows, "recall@5"),
            "recall@10": rate(rows, "recall@10"),
            "hit@1": rate(rows, "hit@1"),
            "ndcg@10": rate(rows, "ndcg@10"),
            "mrr": rate(rows, "mrr"),
            "wrong_above": rate(rows, "wrong_above"),
            "wrong_in_top10": rate(rows, "wrong_in_top10"),
        }
    ns = [r for r in agg["number_span"] if r["span_hit@10"] is not None]
    summary["number_span_retention@10"] = rate(ns, "span_hit@10")
    summary["number_span_n"] = len(ns)
    allspan = [r for t in agg for r in agg[t] if r["span_hit@10"] is not None]
    summary["span_retention@10"] = rate(allspan, "span_hit@10")
    summary["span_n"] = len(allspan)
    for t in ("proper_span", "keyword_lookup"):
        rows = [r for r in agg.get(t, []) if r["span_hit@10"] is not None]
        summary[f"{t}_retention@10"] = rate(rows, "span_hit@10")
    return summary, per_q


def deletion_test(make_system, records: list[Record], embedder) -> dict:
    """Delete 20 memories and check re-emergence in top-10 and derived summaries."""
    import random
    rng = random.Random(7)
    recs = copy.deepcopy(records)
    system = make_system(recs, embedder)
    candidates = [r for r in recs if r.kind in ("episode", "fact") and not r.deleted]
    chosen = rng.sample(candidates, min(20, len(candidates)))
    deleted_ids = {c.id for c in chosen}
    before_summaries = {r.id for r in recs if r.kind == "summary" and any(s in deleted_ids for s in r.summary_of)}
    for c in chosen:
        system.delete(c.id)
    reemerged = 0
    for c in chosen:
        ranked = system.rank(Query(id="del", qtype="deleted", text=c.text, work=c.work, cap_pos=-1, now_ms=T0,
                                   correct=[], wrong=[c.id]), 10)
        if c.id in ranked:
            reemerged += 1
        if any(system.records.get(r) is not None and any(s in deleted_ids for s in system.records[r].summary_of) for r in ranked):
            reemerged += 1
    leftover_derived = sum(1 for sid in before_summaries if sid in system.records)
    return {"n_deleted": len(chosen), "reemerged": reemerged,
            "derived_summaries_before": len(before_summaries), "derived_summaries_left": leftover_derived}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--seeds", default="42,101,202,303,404")
    ap.add_argument("--embed-model", default="")
    ap.add_argument("--device", default="cpu")
    ap.add_argument("--output", default="controlled_memory_eval")
    args = ap.parse_args()
    seeds = [int(x) for x in args.seeds.split(",")]
    embedder = Embedder(args.embed_model, device=args.device) if args.embed_model else None
    RESULTS.mkdir(exist_ok=True)
    all_rows = []
    all_detail = {}
    # add new metric names to summary: future info leak handled via misrecall-like diagnostic below
    sys_names = ["B0_baseline", "C2_append_only_log_bm25", "C3_temporal_state", "C4_relational_graph",
                 "P1_integrated", "P1_no_dense", "P1_no_graph", "P1_no_valid", "P1_no_type",
                 "P1_no_forgetting", "P1_no_rerank"]
    if embedder is not None:
        sys_names = ["B0_baseline", "C1_vector_summary_only", "C1_vector_raw", "C2_append_only_log_bm25",
                     "C3_temporal_state", "C4_relational_graph", "P1_integrated", "P1_no_dense",
                     "P1_no_graph", "P1_no_valid", "P1_no_type", "P1_no_forgetting", "P1_no_rerank"]

    for seed in seeds:
        recs, meta = build_corpus(seed)
        qs = build_queries(recs, meta, seed)
        recmap = {r.id: r for r in recs}

        def make(name, r, e):
            if name == "B0_baseline":
                return B0System(r, None)
            if name == "C2_append_only_log_bm25":
                return C2LogSystem(r, None)
            if name == "C3_temporal_state":
                return C3TemporalSystem(r, None)
            if name == "C4_relational_graph":
                return C4GraphSystem(r, None)
            if name == "C1_vector_summary_only":
                return C1VectorSystem(r, e, mode="summary_only")
            if name == "C1_vector_raw":
                return C1VectorSystem(r, e, mode="raw")
            if name == "P1_integrated":
                return P1IntegratedSystem(r, e)
            if name == "P1_no_dense":
                return P1IntegratedSystem(r, e, use_dense=False)
            if name == "P1_no_graph":
                return P1IntegratedSystem(r, e, use_graph=False)
            if name == "P1_no_valid":
                return P1IntegratedSystem(r, e, use_valid=False)
            if name == "P1_no_type":
                return P1IntegratedSystem(r, e, use_type=False)
            if name == "P1_no_forgetting":
                return P1IntegratedSystem(r, e, use_forgetting=False)
            if name == "P1_no_rerank":
                return P1IntegratedSystem(r, e, use_rerank=False)
            raise ValueError(name)

        for name in sys_names:
            system = make(name, copy.deepcopy(recs), embedder)
            summary, per_q = evaluate_system(system, qs, recmap)
            if seed == seeds[0]:
                deliv = deletion_test(lambda r, e, _n=name: make(_n, r, e), recs, embedder)
                summary["deletion_reemerged"] = deliv["reemerged"]
                summary["deletion_n"] = deliv["n_deleted"]
                summary["derived_summaries_left"] = deliv["derived_summaries_left"]
            summary.update({"system": name, "seed": seed, "suite": "controlled"})
            all_rows.append(summary)
            all_detail[f"{seed}:{name}"] = per_q
            print(f"[{seed}] {name:28s} R@5={summary['recall@5']:.3f} R@10={summary['recall@10']:.3f} "
                  f"nDCG={summary['ndcg@10']:.3f} stale={summary['stale_state_error_rate']:.3f} "
                  f"PFconf={summary['prediction_fact_confusion_rate']:.3f} order={summary['order_accuracy']:.3f} "
                  f"misrec={summary['misrecall_rate']:.3f} leak={summary['future_information_leak_rate']:.3f} "
                  f"span={summary['number_span_retention@10']:.3f} "
                  f"p95={summary['latency_p95_ms']:.2f}ms", flush=True)

    # aggregate across seeds
    agg_rows = []
    for name in sys_names:
        rows = [r for r in all_rows if r["system"] == name]
        if not rows:
            continue
        keys = ["recall@5", "recall@10", "ndcg@10", "mrr", "stale_state_error_rate",
                "prediction_fact_confusion_rate", "prediction_fact_wrong_top5_rate",
                "order_accuracy", "misrecall_rate", "same_name_confusion_rate",
                "future_information_leak_rate", "revealed_fact_recall@10",
                "number_span_retention@10", "latency_p50_ms", "latency_p95_ms"]
        agg = {"system": name, "seeds": len(rows)}
        for k in keys:
            vals = [r[k] for r in rows]
            agg[k + "_mean"] = float(np.mean(vals))
            agg[k + "_std"] = float(np.std(vals, ddof=1)) if len(vals) > 1 else 0.0
        # per type recall@5/@10 means
        types = set()
        for r in rows:
            types.update(r["per_type"].keys())
        for t in sorted(types):
            vals5 = [r["per_type"][t]["recall@5"] for r in rows if t in r["per_type"]]
            vals10 = [r["per_type"][t]["recall@10"] for r in rows if t in r["per_type"]]
            agg[f"type_{t}_r5"] = float(np.mean(vals5)) if vals5 else 0.0
            agg[f"type_{t}_r10"] = float(np.mean(vals10)) if vals10 else 0.0
        agg_rows.append(agg)

    out_json = RESULTS / f"{args.output}.json"
    out_csv = RESULTS / f"{args.output}.csv"
    out_json.write_text(json.dumps({"config": vars(args), "aggregate": agg_rows, "per_seed": all_rows},
                                   ensure_ascii=False, indent=2), encoding="utf-8")
    flat_keys = ["system", "seeds", "recall@5_mean", "recall@10_mean", "ndcg@10_mean", "mrr_mean",
                 "stale_state_error_rate_mean", "prediction_fact_confusion_rate_mean",
                 "prediction_fact_wrong_top5_rate_mean", "order_accuracy_mean", "misrecall_rate_mean",
                 "same_name_confusion_rate_mean", "future_information_leak_rate_mean",
                 "revealed_fact_recall@10_mean", "number_span_retention@10_mean",
                 "latency_p50_ms_mean", "latency_p95_ms_mean"]
    with out_csv.open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=flat_keys)
        w.writeheader()
        for r in agg_rows:
            w.writerow({k: (round(r[k], 5) if isinstance(r.get(k), float) else r.get(k, "")) for k in flat_keys})
    if embedder is not None:
        print(f"embedding model={embedder.model_name} texts={embedder.encode_texts} seconds={embedder.encode_seconds:.1f}")
    print(f"wrote {out_json} and {out_csv}")


if __name__ == "__main__":
    main()
