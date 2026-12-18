"""Evaluate memory systems on real-source Japanese suites (ToS, FLEURS ja_jp, Aozora)."""
from __future__ import annotations

import argparse
import copy
import csv
import json
import sys
import time
from pathlib import Path

import numpy as np

from engawa_memory import (
    B0System, C1VectorSystem, C2LogSystem, C3TemporalSystem, C4GraphSystem,
    C5AVSystem, P1IntegratedSystem, Record, Query,
)
from run_memory_eval import Embedder, evaluate_system

ROOT = Path(__file__).resolve().parents[1]
SUITES = ROOT / "data" / "suites"
RESULTS = ROOT / "results"


def load_suite(name: str):
    payload = json.loads((SUITES / f"{name}.json").read_text(encoding="utf-8"))
    recs = [Record(**d) for d in payload["records"]]
    qs = [Query(**d) for d in payload["queries"]]
    return recs, qs, payload["meta"]


def make_system(name, recs, embedder):
    if name == "B0_baseline":
        return B0System(recs, None)
    if name == "C2_append_only_log_bm25":
        return C2LogSystem(recs, None)
    if name == "C3_temporal_state":
        return C3TemporalSystem(recs, None)
    if name == "C4_relational_graph":
        return C4GraphSystem(recs, None)
    if name == "C1_vector_summary_only":
        return C1VectorSystem(recs, embedder, mode="summary_only")
    if name == "C1_vector_raw":
        return C1VectorSystem(recs, embedder, mode="raw")
    if name == "P1_integrated":
        return P1IntegratedSystem(recs, embedder)
    if name == "P1_no_av":
        return P1IntegratedSystem(recs, embedder, include_av=False)
    if name == "P1_no_dense":
        return P1IntegratedSystem(recs, embedder, use_dense=False)
    if name == "P1_no_graph":
        return P1IntegratedSystem(recs, embedder, use_graph=False)
    if name == "P1_no_valid":
        return P1IntegratedSystem(recs, embedder, use_valid=False)
    if name == "P1_no_type":
        return P1IntegratedSystem(recs, embedder, use_type=False)
    if name == "P1_no_forgetting":
        return P1IntegratedSystem(recs, embedder, use_forgetting=False)
    if name == "P1_no_rerank":
        return P1IntegratedSystem(recs, embedder, use_rerank=False)
    if name == "C5_subtitle_only":
        return C5AVSystem(recs, embedder, include_av=False)
    if name == "C5_av":
        return C5AVSystem(recs, embedder, include_av=True)
    raise ValueError(name)


SYSTEMS = ["B0_baseline", "C1_vector_summary_only", "C1_vector_raw", "C2_append_only_log_bm25",
           "C3_temporal_state", "C4_relational_graph", "P1_integrated", "P1_no_dense", "P1_no_graph",
           "P1_no_valid", "P1_no_type", "P1_no_forgetting", "P1_no_rerank"]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--suites", default="tos,fleurs,aozora")
    ap.add_argument("--embed-model", default="cl-nagoya/ruri-v3-30m")
    ap.add_argument("--device", default="cpu")
    ap.add_argument("--output", default="real_memory_eval")
    args = ap.parse_args()
    embedder = Embedder(args.embed_model, device=args.device)
    RESULTS.mkdir(exist_ok=True)
    combined = {}
    for suite in [s.strip() for s in args.suites.split(",") if s.strip()]:
        recs, qs, meta = load_suite(suite)
        recmap = {r.id: r for r in recs}
        systems = list(SYSTEMS)
        if suite == "tos":
            systems += ["P1_no_av", "C5_subtitle_only", "C5_av"]
        # AV-only subset
        av_qs = [q for q in qs if q.meta.get("av_only")]
        t0 = time.time()
        suite_out = {"meta": meta, "n_records": len(recs), "n_queries": len(qs),
                     "n_av_queries": len(av_qs), "systems": {}}
        for name in systems:
            system = make_system(name, copy.deepcopy(recs), embedder)
            summary, per_q = evaluate_system(system, qs, recmap)
            if av_qs:
                av_summary, _ = evaluate_system(system, av_qs, recmap)
                summary["av_only_recall@5"] = av_summary["recall@5"]
                summary["av_only_recall@10"] = av_summary["recall@10"]
                summary["av_only_ndcg@10"] = av_summary["ndcg@10"]
            suite_out["systems"][name] = summary
            # keep concise per-query top10 for failure analysis
            suite_out.setdefault("details", {})[name] = [
                {k: r[k] for k in ("qid", "qtype", "intent", "hit@1", "hit@5", "hit@10", "recall@10",
                                   "ndcg@10", "wrong_above", "wrong_in_top10", "top10")} for r in per_q
            ]
            print(f"[{suite}] {name:26s} R@5={summary['recall@5']:.3f} R@10={summary['recall@10']:.3f} "
                  f"nDCG={summary['ndcg@10']:.3f} stale={summary['stale_state_error_rate']:.3f} "
                  f"PFconf={summary['prediction_fact_confusion_rate']:.3f} order={summary['order_accuracy']:.3f} "
                  f"misrec={summary['misrecall_rate']:.3f} span10={summary['span_retention@10']:.3f} "
                  f"num10={summary['number_span_retention@10']:.3f} "
                  f"p95={summary['latency_p95_ms']:.2f}ms", flush=True)
        combined[suite] = suite_out
        (RESULTS / f"{args.output}_{suite}.json").write_text(json.dumps(suite_out, ensure_ascii=False, indent=2),
                                                             encoding="utf-8")
        print(f"[{suite}] done in {time.time() - t0:.1f}s")
    (RESULTS / f"{args.output}_combined.json").write_text(json.dumps(combined, ensure_ascii=False, indent=2),
                                                           encoding="utf-8")


if __name__ == "__main__":
    main()
