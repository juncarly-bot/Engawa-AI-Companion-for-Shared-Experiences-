#!/usr/bin/env python3
"""Aggregates results/synthetic/*.json and results/public/*.json into CSV and Markdown tables."""
from __future__ import annotations

import csv
import glob
import json
import os
import statistics
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RES = ROOT / "results"
HORIZONS = ["1", "7", "30", "90", "365", "730"]
VARIANT_ORDER = ["full", "baseline", "hot_only", "no_salient", "no_counter_scope", "no_slot", "no_abstention", "no_merge", "all_hot"]


def load_synthetic():
    runs = []
    for p in sorted(glob.glob(str(RES / "synthetic" / "synthetic_*.json"))):
        name = os.path.basename(p)
        if name.startswith("synthetic_batch_"):
            continue
        d = json.load(open(p, encoding="utf-8"))
        runs.append(d)
    return runs


def pick(d, h, keys, default=None):
    cur = d["horizons"][str(h)]["metrics"]
    for k in keys:
        if isinstance(cur, dict) and k in cur:
            cur = cur[k]
        else:
            return default
    return cur


def horizon_row(run, h):
    d = run
    hz = d["horizons"][str(h)]
    st = hz["stats"]
    base = d["variant"] == "baseline"
    o = hz["metrics"]["overall"]
    row = {
        "variant": d["variant"], "seed": d["seed"], "size": d["size"], "horizon": int(h),
        "events": hz.get("events_ingested_cumulative", hz.get("queries")),
        "queries": hz.get("queries"),
        "important_n": pick(d, h, ["important", "all", "n"], 0),
        "important_recall@10": pick(d, h, ["important", "all", "recall@10"], 0.0),
        "impr_episodic_recall@10": pick(d, h, ["important", "episodic", "recall@10"], 0.0),
        "impr_shared_recall@10": pick(d, h, ["important", "shared_emotional", "recall@10"], 0.0),
        "impr_person_recall@10": pick(d, h, ["important", "person_semantic", "recall@10"], 0.0),
        "counter_recall@10": pick(d, h, ["counter", "recall@10"], 0.0),
        "counter_distractor_hit_rate": pick(d, h, ["counter", "distractor_hit_rate"], 0.0),
        "same_name_recall@10": pick(d, h, ["same_name", "recall@10"], 0.0),
        "same_name_cross_scope_hit_rate": pick(d, h, ["same_name", "cross_scope_hit_rate"], 0.0),
        "scope_trap_wrong_scope_hit_rate": pick(d, h, ["scope_trap", "wrong_scope_hit_rate"], 0.0),
        "order_pair_recall@10": pick(d, h, ["order_pair", "pair_recall@10"], 0.0),
        "update_current_top10_rate": pick(d, h, ["update_current", "gold_top10_rate"], 0.0),
        "update_current_top1_rate": pick(d, h, ["update_current", "gold_top1_rate"], 0.0),
        "stale_adoption_rate": o.get("stale_adoption_rate", 0.0),
        "update_history_recall@10": pick(d, h, ["update_history", "gold_recall@10"], 0.0),
        "abstention_rate_on_nonexistent": pick(d, h, ["abstain", "abstention_rate"], 0.0),
        "deleted_reappearance_count": o.get("deleted_reappearance_count", 0),
        "false_memory_rate": o.get("false_memory_rate", 0.0),
        "false_memory_instances": o.get("false_memory_instances", 0),
        "answerable_instances": o.get("answerable_query_instances", 0),
        "spontaneous_relevant_hit@3": pick(d, h, ["spontaneous_relevant", "hit@3"], 0.0),
        "spontaneous_relevant_hit@1": pick(d, h, ["spontaneous_relevant", "hit@1"], 0.0),
        "spontaneous_irrelevant_false_trigger_rate": pick(d, h, ["spontaneous_irrelevant", "false_trigger_rate"], 0.0),
        "topic_n": pick(d, h, ["topic", "n"], 0),
        "topic_hit@3": (pick(d, h, ["topic", "hit@3"], 0.0) if pick(d, h, ["topic", "n"], 0) > 0 else None),
        "topic_duplicate_mentions": pick(d, h, ["topic", "duplicate_mentions"], 0),
        "recall_p50_ms": o.get("recall_latency", {}).get("p50_ms", 0.0),
        "recall_p95_ms": o.get("recall_latency", {}).get("p95_ms", 0.0),
        "recall_p99_ms": o.get("recall_latency", {}).get("p99_ms", 0.0),
        "recall_max_ms": o.get("recall_latency", {}).get("max_ms", 0.0),
        "hot": st.get("hot", 0), "cold": st.get("cold", 0),
        "cold_chunks": st.get("cold_chunks", 0),
        "cold_blob_bytes": st.get("cold_chunk_blob_bytes", 0),
        "cold_raw_bytes": st.get("cold_chunk_raw_bytes", 0),
        "store_bytes": st.get("store_bytes", st.get("blob_base64_bytes", 0)),
        "heap_mb": round(st.get("heap_used_bytes", 0) / 1e6, 2),
        "rss_mb": round(st.get("rss_kb", 0) / 1024.0, 1),
        "merges": st.get("merges", 0), "supersedes": st.get("supersedes", 0),
        "cold_rehydrations": st.get("cold_rehydrations", 0),
        "baseline_active": st.get("active"), "baseline_all": st.get("all"),
        "baseline_salient_index_est_bytes": st.get("salient_index_est_bytes"),
        "errors": d.get("errors", 0),
    }
    return row


def write_csv(path, rows, fields):
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)


def agg(vals):
    vals = [v for v in vals if v is not None]
    if not vals:
        return None
    return {"n": len(vals), "mean": statistics.mean(vals), "min": min(vals), "max": max(vals)}


def fmt(mean, mn, mx, digits=3, pct=False):
    if mean is None:
        return "n/a"
    f = (lambda x: f"{x*100:.1f}%") if pct else (lambda x: f"{x:.{digits}f}")
    if abs(mx - mn) < 1e-12:
        return f(mean)
    return f"{f(mean)} ({f(mn)}–{f(mx)})"


def main():
    runs = load_synthetic()
    rows = []
    for d in runs:
        for h in HORIZONS:
            rows.append(horizon_row(d, h))
    fields = list(rows[0].keys()) if rows else []
    write_csv(RES / "synthetic_runs.csv", rows, fields)

    # aggregate by variant,size,horizon
    groups = defaultdict(list)
    for r in rows:
        groups[(r["variant"], r["size"], r["horizon"])].append(r)
    agg_rows = []
    metrics = ["important_recall@10", "false_memory_rate", "stale_adoption_rate", "deleted_reappearance_count",
               "update_current_top10_rate", "counter_recall@10", "same_name_recall@10", "order_pair_recall@10",
               "abstention_rate_on_nonexistent", "spontaneous_relevant_hit@3", "spontaneous_irrelevant_false_trigger_rate",
               "topic_hit@3", "topic_duplicate_mentions", "update_history_recall@10",
               "recall_p50_ms", "recall_p95_ms", "recall_max_ms", "store_bytes", "heap_mb", "rss_mb", "hot", "cold"]
    for (variant, size, h), rs in sorted(groups.items()):
        ar = {"variant": variant, "size": size, "horizon": h, "seeds": len(rs)}
        for m in metrics:
            a = agg([x[m] for x in rs if x[m] is not None])
            if a:
                ar[m + "_mean"] = round(a["mean"], 4)
                ar[m + "_min"] = round(a["min"], 4) if isinstance(a["min"], (int, float)) else a["min"]
                ar[m + "_max"] = round(a["max"], 4) if isinstance(a["max"], (int, float)) else a["max"]
        agg_rows.append(ar)
    if agg_rows:
        write_csv(RES / "synthetic_summary_by_variant.csv", agg_rows, list(agg_rows[0].keys()))

    # Markdown
    md = []
    md.append("# 計測結果サマリー（自動集計）\n")
    md.append("数値は `results/synthetic/`・`results/public/` の JSON から `scripts/summarize.py` が生成。合成評価と公開実データ評価は分離している。\n")

    md.append("## 1. 合成評価: full（5 seeds、平均（最小–最大））\n")
    for size in sorted({r["size"] for r in rows if r["variant"] == "full"}):
        md.append(f"### {size:,} 件\n")
        md.append("| 日数 | 重要記憶 Recall@10 | 誤記憶率 | 旧情報誤採用率 | 削除再出現 | 更新 top10 | 話題 hit@3 | 自発関連 hit@3 | 自発無関係 誤発火 | 棄権率 | p50 ms | p95 ms | 最大 ms | DB bytes | hot/cold |")
        md.append("|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for h in HORIZONS:
            rs = [r for r in rows if r["variant"] == "full" and r["size"] == size and r["horizon"] == int(h)]
            if not rs:
                continue
            def c(m, pct=False, digits=3):
                a = agg([x[m] for x in rs if x[m] is not None])
                return fmt(a["mean"], a["min"], a["max"], digits, pct) if a else "n/a"
            md.append("| {h} | {imp} | {fm} | {st} | {dl} | {up} | {tp} | {sr} | {si} | {ab} | {p50} | {p95} | {mx} | {db} | {hot}/{cold} |".format(
                h=h, imp=c("important_recall@10", True), fm=c("false_memory_rate", True), st=c("stale_adoption_rate", True),
                dl=c("deleted_reappearance_count", False, 0), up=c("update_current_top10_rate", True), tp=c("topic_hit@3", True),
                sr=c("spontaneous_relevant_hit@3", True), si=c("spontaneous_irrelevant_false_trigger_rate", True),
                ab=c("abstention_rate_on_nonexistent", True), p50=c("recall_p50_ms", False, 2), p95=c("recall_p95_ms", False, 2),
                mx=c("recall_max_ms", False, 2), db=c("store_bytes", False, 0), hot=c("hot", False, 0), cold=c("cold", False, 0)))
        md.append("")

    md.append("## 2. B0（Phase 9 相当フラットアーカイブ）との比較（日数 730）\n")
    for size in sorted({r["size"] for r in rows}):
        md.append(f"### {size:,} 件\n")
        md.append("| 方式 | 重要記憶 Recall@10 | 旧情報誤採用率 | 更新 top10 | 履歴想起 | 誤記憶率 | 削除再出現 | 話題 hit@3 | 自発関連 hit@3 | 自発無関係 誤発火 | 棄権率 | p95 ms | DB/ blob bytes | heap MB | RSS MB |")
        md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
        for variant in VARIANT_ORDER:
            rs = [r for r in rows if r["variant"] == variant and r["size"] == size and r["horizon"] == 730]
            if not rs:
                continue
            def c(m, pct=False, digits=3):
                a = agg([x[m] for x in rs if x[m] is not None])
                return fmt(a["mean"], a["min"], a["max"], digits, pct) if a else "n/a"
            md.append("| {v} | {imp} | {st} | {up} | {hi} | {fm} | {dl} | {tp} | {sr} | {si} | {ab} | {p95} | {db} | {hp} | {rss} |".format(
                v=variant, imp=c("important_recall@10", True), st=c("stale_adoption_rate", True), up=c("update_current_top10_rate", True),
                hi=c("update_history_recall@10", True), fm=c("false_memory_rate", True), dl=c("deleted_reappearance_count", False, 0),
                tp=c("topic_hit@3", True), sr=c("spontaneous_relevant_hit@3", True), si=c("spontaneous_irrelevant_false_trigger_rate", True),
                ab=c("abstention_rate_on_nonexistent", True), p95=c("recall_p95_ms", False, 2), db=c("store_bytes", False, 0),
                hp=c("heap_mb", False, 1), rss=c("rss_mb", False, 1)))
        md.append("")

    md.append("## 3. アブレーション詳細（seed 42、各日数）\n")
    md.append("| 方式 | 件数 | 日数 | 重要記憶 Recall@10 | 数値/助数詞 Recall@10 | 同姓同名 Recall@10 | 順序 pair Recall@10 | 更新 top10 | 旧情報誤採用率 | 誤記憶率 | 棄権率 | 話題 hit@3 | p95 ms |")
    md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
    for variant in [v for v in VARIANT_ORDER if v not in ("full",)]:
        for size in sorted({r["size"] for r in rows if r["variant"] == variant}):
            for h in ["1", "7", "30", "90", "365", "730"]:
                rs = [r for r in rows if r["variant"] == variant and r["size"] == size and r["horizon"] == int(h)]
                if not rs:
                    continue
                r = rs[0]
                md.append("| {v} | {s} | {h} | {imp:.3f} | {cn:.3f} | {sn:.3f} | {op:.3f} | {up:.3f} | {st:.3f} | {fm:.3f} | {ab:.3f} | {tp} | {p95:.2f} |".format(
                    v=variant, s=size, h=h, imp=r["important_recall@10"], cn=r["counter_recall@10"], sn=r["same_name_recall@10"],
                    op=r["order_pair_recall@10"], up=r["update_current_top10_rate"], st=r["stale_adoption_rate"],
                    fm=r["false_memory_rate"], ab=r["abstention_rate_on_nonexistent"],
                    tp=("n/a" if r["topic_hit@3"] is None else f"{r['topic_hit@3']:.3f}"), p95=r["recall_p95_ms"]))
    md.append("")

    # public
    pub = []
    for p in sorted(glob.glob(str(RES / "public" / "*.json"))):
        try:
            pub.append((os.path.basename(p), json.load(open(p, encoding="utf-8"))))
        except Exception:
            pass
    if pub:
        md.append("## 4. 公開実データ評価（zero-shot、合成で固定した設定のまま）\n")
        for name, d in pub:
            if name.startswith("longmemeval") and "summary" in d:
                s = d["summary"]; b = d.get("baseline_phase9_flat", {})
                md.append(f"### {name}（n={d.get('questions')}、{d.get('evaluation_kind')}）\n")
                md.append("| 方式 | answerable session hit@1 | @5 | @10 | answerable evidence turn hit@10 | answerable 全 answer session hit@10 | KU 最新 session hit@10 | KU stale-only | 棄権質問の棄権率 | 回答可能の過剰棄権率 | p50 ms | p95 ms |")
                md.append("|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|")
                for label, x in (("本研究 full", s), ("B0 Phase 9 相当", b)):
                    if not x:
                        continue
                    md.append("| {l} | {h1:.3f} | {h5:.3f} | {h10:.3f} | {ev:.3f} | {al:.3f} | {ku:.3f} | {ks:.3f} | {ab:.3f} | {oa:.3f} | {p50:.2f} | {p95:.2f} |".format(
                        l=label, h1=x.get("answerable_session_hit@1", x.get("session_hit@1", 0)), h5=x.get("answerable_session_hit@5", x.get("session_hit@5", 0)),
                        h10=x.get("answerable_session_hit@10", x.get("session_hit@10", 0)),
                        ev=x.get("answerable_evidence_turn_hit@10", x.get("evidence_turn_hit@10", 0)),
                        al=x.get("answerable_all_sessions_hit@10", x.get("all_answer_sessions_hit@10", 0)),
                        ku=x.get("knowledge_update_latest_session_hit@10", 0), ks=x.get("knowledge_update_stale_only_rate", 0),
                        ab=x.get("abstention_rate_on_abstention_questions", 0), oa=x.get("over_abstention_rate_on_answerable", 0),
                        p50=x.get("latency_ms", {}).get("p50_ms", 0), p95=x.get("latency_ms", {}).get("p95_ms", 0)))
                md.append("")
                md.append("| 質問種別 | n | session hit@1 | session hit@10 | evidence turn hit@10 | 棄権率 | 過剰棄権率 |")
                md.append("|---|---:|---:|---:|---:|---:|---:|")
                for k, x in d.get("by_question_type", {}).items():
                    md.append(f"| {k} | {x.get('n')} | {x.get('session_hit@1', 0):.3f} | {x.get('session_hit@10', 0):.3f} | {x.get('evidence_turn_hit@10', 0):.3f} | {x.get('abstention_rate', 0) if x.get('abstention_n', 0) else 0:.3f} | {x.get('over_abstention_rate', 0):.3f} |")
                md.append("")
            elif name.startswith("aozora") and "engine" in d:
                e = d["engine"]; b = d.get("baseline_phase9_flat", {})
                md.append(f"### {name}（chunks={d.get('chunks')}, queries={d.get('queries')}, {d.get('evaluation_kind')}）\n")
                md.append("| 方式 | Recall@1 | Recall@5 | Recall@10 | MRR@10 | p50 ms | p95 ms |")
                md.append("|---|---:|---:|---:|---:|---:|---:|")
                md.append(f"| 本研究 full | {e.get('recall@1', 0):.3f} | {e.get('recall@5', 0):.3f} | {e.get('recall@10', 0):.3f} | {e.get('mrr@10', 0):.3f} | {e.get('latency_ms', {}).get('p50_ms', 0):.2f} | {e.get('latency_ms', {}).get('p95_ms', 0):.2f} |")
                if b:
                    md.append(f"| B0 Phase 9 相当 | {b.get('recall@1', 0):.3f} | n/a | {b.get('recall@10', 0):.3f} | {b.get('mrr@10', 0):.3f} | {b.get('latency_ms', {}).get('p50_ms', 0):.2f} | {b.get('latency_ms', {}).get('p95_ms', 0):.2f} |")
                md.append("")
                if e.get("by_type"):
                    md.append("| 種別 | n | Recall@1 | Recall@10 | MRR@10 |")
                    md.append("|---|---:|---:|---:|---:|")
                    for k, x in e["by_type"].items():
                        md.append(f"| {k} | {x.get('n')} | {x.get('recall@1', 0):.3f} | {x.get('recall@10', 0):.3f} | {x.get('mrr@10', 0):.3f} |")
                    md.append("")
    (RES / "BENCHMARK_TABLES.md").write_text("\n".join(md) + "\n", encoding="utf-8")
    print("wrote", RES / "synthetic_runs.csv", RES / "synthetic_summary_by_variant.csv", RES / "BENCHMARK_TABLES.md")


if __name__ == "__main__":
    main()
