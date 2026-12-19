"""Run all CPU-first experiments and write reproducible JSON results.

Usage:
  python scripts/run_cpu_experiments.py [--skip-scale] [--scales 1000,10000,30000,100000]
Outputs are written under research/personality-shared-memory-lab/{data,results,models}.
"""
from __future__ import annotations

import argparse
import json
import os
import sys
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "src"))

import numpy as np

from engawa_psm.data_gen import build_dataset
from engawa_psm.retrieval import (MemoryStore, Embedder, EMBED_CACHE_DEFAULT, index_dataset, evaluate_queries,
                                  build_candidate_pool, persistence_and_deletion_test)
from engawa_psm.forgetting import run_forgetting_experiment, build_consolidation_demo
from engawa_psm.humor import run_humor_experiments
from engawa_psm.inside_joke import run_inside_joke_experiment
from engawa_psm.reflection import run_reflection_experiment
from engawa_psm.personality import run_personality_experiment
from engawa_psm.long_term import scale_benchmark, run_long_term_simulation, build_conversation_comparison
from engawa_psm.tiny_models import train_and_export
from engawa_psm.schema import jdump

DATA = ROOT / "data" / "synthetic"
RESULTS = ROOT / "results"
MODELS = ROOT / "models" / "exported"
for d in (DATA, RESULTS, MODELS):
    d.mkdir(parents=True, exist_ok=True)


def save(name: str, obj) -> None:
    (RESULTS / name).write_text(json.dumps(obj, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    print("saved", name, flush=True)


def write_jsonl(path: Path, rows):
    with path.open("w", encoding="utf-8", newline="\n") as f:
        for r in rows:
            f.write(json.dumps(r, ensure_ascii=False) + "\n")


def run_retrieval(use_model2vec: bool = True) -> dict:
    t0 = time.perf_counter()
    mems, queries, personas = build_dataset(seed=20261220)
    write_jsonl(DATA / "memories.jsonl", mems)
    write_jsonl(DATA / "queries.jsonl", queries)
    (DATA / "personas.json").write_text(json.dumps(personas, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    emb = Embedder(EMBED_CACHE_DEFAULT if use_model2vec else None)
    store = MemoryStore(":memory:")
    idx = index_dataset(store, mems, emb)
    dev = [q for q in queries if q["split"] == "dev"]
    test = [q for q in queries if q["split"] == "test"]
    methods = ["A_current_engawa_proxy", "B_bm25_fts", "C_semantic", "D_hybrid_rrf", "G_time_person_evidence_fusion"]
    covs = [0.10, 0.15, 0.20, 0.25, 0.30, 0.35, 0.40, 0.50]
    results = {}
    for m in methods:
        by_cov = {}
        for cov in covs:
            r = evaluate_queries(store, dev, emb, m, split="dev", abstain_cov=cov)
            by_cov[cov] = {k: v for k, v in r.items() if k != "_rows"}
        # choose cov maximizing reject_recall - 1.2*over_abstention, tie-break closest to 0.25
        best_cov = max(covs, key=lambda c: ((by_cov[c]["reject_recall"] or 0.0) - 1.2 * (by_cov[c]["over_abstention"] or 0.0), -abs(c - 0.25)))
        dev_res = evaluate_queries(store, dev, emb, m, split="dev", abstain_cov=best_cov)
        test_res = evaluate_queries(store, test, emb, m, split="test", abstain_cov=best_cov)
        results[m] = {
            "tuned_coverage": best_cov,
            "dev": {k: v for k, v in dev_res.items() if k != "_rows"},
            "test": {k: v for k, v in test_res.items() if k != "_rows"},
            "test_rows": [{k: r[k] for k in ("qid", "persona_id", "kind", "unanswerable", "gold_hit@1", "gold_hit@10", "session_hit@10", "evidence_hit@10", "abstained", "forbidden_leak", "deleted_leak", "latency_ms")} for r in test_res["_rows"]],
        }
    # Train distilled reranker (F) on dev candidate pool and evaluate test with/without abstention
    from sklearn.linear_model import LogisticRegression
    Xr, yr = [], []
    for q in dev:
        hist = bool(q.get("meta", {}).get("historical"))
        pool = build_candidate_pool(store, q["query"], q["persona_id"], emb, historical=hist)
        gold = set(q["gold_ids"])
        for c in pool:
            Xr.append(c["features"] + [c["rrf"]])
            yr.append(1 if c["id"] in gold else 0)
    Xr = np.asarray(Xr, dtype=np.float64); yr = np.asarray(yr, dtype=np.int32)
    if len(set(yr.tolist())) >= 2:
        rer = LogisticRegression(max_iter=1000, C=0.5, random_state=17, class_weight="balanced").fit(Xr, yr)
        by_cov = {}
        for cov in covs:
            r = evaluate_queries(store, dev, emb, "F_distilled_reranker", reranker=rer, split="dev", abstain_cov=cov)
            by_cov[cov] = {k: v for k, v in r.items() if k != "_rows"}
        best_cov = max(covs, key=lambda c: ((by_cov[c]["reject_recall"] or 0.0) - 1.2 * (by_cov[c]["over_abstention"] or 0.0), -abs(c - 0.25)))
        dev_res = evaluate_queries(store, dev, emb, "F_distilled_reranker", reranker=rer, split="dev", abstain_cov=best_cov)
        test_res = evaluate_queries(store, test, emb, "F_distilled_reranker", reranker=rer, split="test", abstain_cov=best_cov)
        results["F_distilled_reranker"] = {
            "tuned_coverage": best_cov, "n_train_candidates": int(len(yr)), "positive_rate_train": round(float(yr.mean()), 4),
            "dev": {k: v for k, v in dev_res.items() if k != "_rows"},
            "test": {k: v for k, v in test_res.items() if k != "_rows"},
            "test_rows": [{k: r[k] for k in ("qid", "persona_id", "kind", "unanswerable", "gold_hit@1", "gold_hit@10", "session_hit@10", "evidence_hit@10", "abstained", "forbidden_leak", "deleted_leak", "latency_ms")} for r in test_res["_rows"]],
        }
    else:
        results["F_distilled_reranker"] = {"status": "skipped_single_class"}
    # oracle upper bound (diagnostic only)
    oracle = evaluate_queries(store, test, emb, "E_oracle_upper_bound", split="test")
    results["E_oracle_upper_bound_diagnostic"] = {"test": {k: v for k, v in oracle.items() if k != "_rows"}}
    pers = persistence_and_deletion_test()
    out = {"index": idx, "embed_kind": emb.kind, "embed_dim": emb.dim, "n_memories": len(mems), "n_queries": len(queries),
           "methods": results, "persistence_deletion": pers, "elapsed_s": round(time.perf_counter() - t0, 2),
           "note": "Synthetic Japanese shared-experience corpus; all splits by persona; no public/human data."}
    save("memory_retrieval.json", out)
    store.close()
    return out


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--skip-scale", action="store_true")
    ap.add_argument("--skip-tiny", action="store_true")
    ap.add_argument("--skip-model2vec", action="store_true")
    ap.add_argument("--scales", default="1000,10000,30000,100000")
    args = ap.parse_args()
    use_m2v = not args.skip_model2vec
    t_all = time.perf_counter()
    ret = run_retrieval(use_m2v)
    print("retrieval done", ret["elapsed_s"], flush=True)
    forg = run_forgetting_experiment()
    save("forgetting.json", forg)
    save("consolidation.json", build_consolidation_demo())
    hum = run_humor_experiments()
    save("humor.json", hum)
    ij = run_inside_joke_experiment()
    save("inside_joke.json", ij)
    ref = run_reflection_experiment()
    save("reflection.json", ref)
    pers = run_personality_experiment()
    save("personality.json", pers)
    comp = build_conversation_comparison()
    save("conversation_comparison.json", comp)
    lt = run_long_term_simulation()
    save("long_term.json", lt)
    if not args.skip_scale:
        scales = [int(x) for x in args.scales.split(",") if x.strip()]
        sb = scale_benchmark(scales, use_model2vec=use_m2v)
        save("scale_benchmark.json", sb)
    if not args.skip_tiny:
        tiny = train_and_export(MODELS, seed=20261220, use_model2vec=use_m2v)
        save("tiny_models.json", tiny)
    print("ALL DONE", round(time.perf_counter() - t_all, 2), flush=True)


if __name__ == "__main__":
    main()
