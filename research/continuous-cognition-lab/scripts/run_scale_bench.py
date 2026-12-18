"""Scale/latency benchmark at 1k / 10k / 50k / 100k records (host CPU, not Android device).
Dense ruri embeddings are evaluated at 1k/10k; larger dense sizes are reported as not run
because the 30M encoder takes ~13 min per 100k on this CPU and does not change the scaling law
of the matrix dot-product. Lexical B0 / C2 / P1 are measured at all four sizes.
"""
from __future__ import annotations

import csv
import json
import random
import sys
import time
from pathlib import Path

import numpy as np

from engawa_memory import B0System, C1VectorSystem, C2LogSystem, P1IntegratedSystem, Record, Query, DAY_MS
from synth_suite import PEOPLE, PLACES, ADJ, NOUNS, VERBS, T0

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "results"


def gen(n: int, seed: int = 123):
    rng = random.Random(seed + n)
    recs = []
    for i in range(n):
        text = f"{PEOPLE[rng.randrange(8)]}が{PLACES[rng.randrange(8)]}で{ADJ[rng.randrange(6)]}{NOUNS[rng.randrange(10)]}を{VERBS[rng.randrange(6)]} 記録{i}"
        wall = T0 - rng.randrange(90) * DAY_MS
        recs.append(Record(id=f"r{i}", text=text, kind="episode", work=f"w{i % 20}", episode=1, pos=i * 1000,
                           recorded_at=wall, importance=20 + (i * 37) % 80, emotion=0, confidence=85,
                           source="user", entities=[f"w{i % 20}/{PEOPLE[i % 8]}"]))
    return recs


def main():
    sizes = [1000, 10000, 50000, 100000]
    n_queries = 120
    rows = []
    embedder = None
    try:
        from run_memory_eval import Embedder
        embedder = Embedder("cl-nagoya/ruri-v3-30m", device="cpu")
    except Exception as e:
        print("embedder unavailable", e)

    for n in sizes:
        recs = gen(n)
        rng = random.Random(99 + n)
        targets = rng.sample(range(n), n_queries)
        qs = [Query(id=f"q{i}", qtype="single_hop", text=recs[t].text.replace("が", " ").replace("で", " ").replace("を", " "),
                    work="", cap_pos=-1, now_ms=T0, correct=[f"r{t}"]) for i, t in enumerate(targets)]
        recmap = {r.id: r for r in recs}
        systems = [("B0_baseline", lambda r, e: B0System(r, None)),
                   ("C2_append_only_log_bm25", lambda r, e: C2LogSystem(r, None)),
                   ("P1_integrated_lexical", lambda r, e: P1IntegratedSystem(r, e, use_dense=False))]
        if embedder is not None and n <= 10000:
            systems.append(("C1_vector_raw", lambda r, e: C1VectorSystem(r, e, mode="raw")))
        for name, factory in systems:
            t0 = time.perf_counter()
            sysm = factory(recs, embedder)
            build_ms = (time.perf_counter() - t0) * 1000
            lat = []
            hit5 = hit10 = 0
            rr = 0.0
            for q in qs:
                t1 = time.perf_counter()
                ranked = sysm.rank(q, 10)
                lat.append((time.perf_counter() - t1) * 1000)
                if q.correct[0] in ranked[:5]:
                    hit5 += 1
                if q.correct[0] in ranked[:10]:
                    hit10 += 1
                    rr += 1.0 / (ranked.index(q.correct[0]) + 1)
            row = {
                "n": n, "system": name, "n_queries": n_queries,
                "build_ms": round(build_ms, 1),
                "p50_ms": round(float(np.percentile(lat, 50)), 3),
                "p95_ms": round(float(np.percentile(lat, 95)), 3),
                "recall@5": round(hit5 / n_queries, 3),
                "recall@10": round(hit10 / n_queries, 3),
                "mrr@10": round(rr / n_queries, 3),
            }
            rows.append(row)
            print(row, flush=True)
    (RESULTS / "scale_bench.json").write_text(json.dumps(rows, ensure_ascii=False, indent=2), encoding="utf-8")
    with (RESULTS / "scale_bench.csv").open("w", newline="", encoding="utf-8-sig") as f:
        w = csv.DictWriter(f, fieldnames=list(rows[0].keys()))
        w.writeheader(); w.writerows(rows)
    if embedder is not None:
        print(f"embedding texts={embedder.encode_texts} seconds={embedder.encode_seconds:.1f}")


if __name__ == "__main__":
    main()
