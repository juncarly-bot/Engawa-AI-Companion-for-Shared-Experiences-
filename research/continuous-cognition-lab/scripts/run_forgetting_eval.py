"""Phase 5: forgetting / compression / contradiction evaluation on the controlled corpus.

Simulates 30 and 90 days of aging. Low-retention episodic details are compressed into
per-episode extractive digests (FadeMem/FSRS/ACT-R-inspired strength), while important,
emotional, approved or explicitly factual memories survive. Measures storage reduction,
retention of important memories and detail loss (number spans).
"""
from __future__ import annotations

import copy
import json
import math
import sys
import time
from collections import defaultdict
from pathlib import Path

import numpy as np

from engawa_memory import P1IntegratedSystem, Record, Query, DAY_MS
from run_memory_eval import evaluate_system
from synth_suite import build_corpus, build_queries, title, T0

ROOT = Path(__file__).resolve().parents[1]
RESULTS = ROOT / "results"


def strength(rec: Record, now: int) -> float:
    if rec.recorded_at <= 0:
        return 1.0
    age_days = max(0.0, (now - rec.recorded_at) / DAY_MS)
    half_life = 7.0 + 60.0 * (rec.importance / 100.0)
    base = (0.35 + 0.65 * rec.importance / 100.0 + 0.20 * rec.emotion / 100.0) * math.pow(2.0, -age_days / half_life)
    if rec.approved:
        base += 0.18
    return base


def compress_corpus(records: list[Record], now: int, threshold: float = 0.22) -> tuple[list[Record], dict]:
    recs = copy.deepcopy(records)
    raw_no_summary = [r for r in recs if r.kind not in ("episode", "summary")]
    non_ep = [r for r in recs if r.kind not in ("episode", "summary")]
    episodes = [r for r in recs if r.kind == "episode"]
    kept, dropped = [], []
    for r in episodes:
        if strength(r, now) >= threshold:
            kept.append(r)
        else:
            dropped.append(r)
    # rebuild one extractive digest per (work, episode) from the surviving/dropped events
    by_ep = defaultdict(list)
    for r in episodes:
        by_ep[(r.work, r.episode)].append(r)
    digests = []
    for (work, ep), rows in by_ep.items():
        rows_sorted = sorted(rows, key=lambda r: -strength(r, now))
        top = rows_sorted[:2]
        pos = max(r.pos for r in rows)
        w0 = rows_sorted[0]
        digests.append(Record(
            id=f"{work}/fade_digest{ep}", text=f"第{ep}話の要約: " + "。".join(r.text for r in top),
            kind="summary", work=work, episode=ep, pos=pos, recorded_at=w0.recorded_at,
            importance=max(r.importance for r in rows), emotion=10, confidence=75, source="ai",
            summary_of=[r.id for r in rows],
        ))
    out = non_ep + kept + digests
    stats = {
        "episodes_total": len(episodes), "episodes_kept_raw": len(kept), "episodes_compressed": len(dropped),
        "digests": len(digests),
        "raw_bytes": sum(len(r.text.encode("utf-8")) for r in records if r.kind != "summary"),
        "compressed_bytes": sum(len(r.text.encode("utf-8")) for r in out),
    }
    stats["compression_ratio"] = round(1 - stats["compressed_bytes"] / max(1, stats["raw_bytes"]), 3)
    return out, stats


def main():
    seeds = [42, 101, 202, 303, 404]
    rows = []
    details = {}
    for seed in seeds:
        recs, meta = build_corpus(seed)
        qs = build_queries(recs, meta, seed)
        recmap_all = {r.id: r for r in recs}
        # partition queries by target importance
        for q in qs:
            imp = [recmap_all[c].importance for c in q.correct if c in recmap_all]
            q.meta["target_importance"] = max(imp) if imp else -1
        for label, age_days, thr in [("no_forgetting", 0, 0.0), ("fade_30d", 30, 0.22), ("fade_90d", 90, 0.22)]:
            now = T0 + age_days * DAY_MS
            if label == "no_forgetting":
                corpus = copy.deepcopy([r for r in recs if r.kind != "summary"])
                stats = {"compression_ratio": 0.0, "episodes_kept_raw": sum(1 for r in corpus if r.kind == "episode"),
                         "episodes_compressed": 0, "raw_bytes": sum(len(r.text.encode()) for r in corpus),
                         "compressed_bytes": sum(len(r.text.encode()) for r in corpus)}
                include_summary = False
            else:
                corpus, stats = compress_corpus(recs, now, thr)
                include_summary = True
            # shift query now for decay scoring (viewer is at that future day)
            for q in qs:
                q.now_ms = now if q.now_ms == T0 else q.now_ms
            recmap = {r.id: r for r in corpus}
            sysm = P1IntegratedSystem(copy.deepcopy(corpus), None, use_dense=False, use_rerank=True,
                                      include_summary=include_summary)
            summary, per_q = evaluate_system(sysm, qs, recmap)
            # importance-stratified hit@10 on answerable non-order queries
            hi = [r for r in per_q if r["qtype"] not in ("order", "unobserved", "future_info") and r["intent"] != "prediction"
                  and next((qq.meta["target_importance"] for qq in qs if qq.id == r["qid"]), -1) >= 70]
            lo = [r for r in per_q if r["qtype"] not in ("order", "unobserved", "future_info") and r["intent"] != "prediction"
                  and 0 <= next((qq.meta["target_importance"] for qq in qs if qq.id == r["qid"]), -1) < 45]
            row = {"seed": seed, "condition": label, "age_days": age_days,
                   "compression_ratio": stats["compression_ratio"],
                   "episodes_kept_raw": stats["episodes_kept_raw"],
                   "episodes_compressed": stats["episodes_compressed"],
                   "recall@5": summary["recall@5"], "recall@10": summary["recall@10"],
                   "ndcg@10": summary["ndcg@10"], "stale_state_error_rate": summary["stale_state_error_rate"],
                   "prediction_fact_confusion_rate": summary["prediction_fact_confusion_rate"],
                   "order_accuracy": summary["order_accuracy"],
                   "number_span_retention@10": summary["number_span_retention@10"],
                   "important_event_hit@10": float(np.mean([r["hit@10"] for r in hi])) if hi else 0.0,
                   "important_event_n": len(hi),
                   "low_importance_detail_hit@10": float(np.mean([r["hit@10"] for r in lo])) if lo else 0.0,
                   "low_importance_n": len(lo)}
            rows.append(row)
            print(row, flush=True)
    agg = {}
    for cond in ["no_forgetting", "fade_30d", "fade_90d"]:
        cr = [r for r in rows if r["condition"] == cond]
        agg[cond] = {k: round(float(np.mean([r[k] for r in cr])), 4) for k in cr[0] if isinstance(cr[0][k], (int, float)) and k not in ("seed", "age_days")}
    out = {"aggregate": agg, "per_seed": rows}
    (RESULTS / "forgetting_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(agg, ensure_ascii=False, indent=2))


if __name__ == "__main__":
    main()
