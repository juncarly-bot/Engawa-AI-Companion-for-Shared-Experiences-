#!/usr/bin/env python3
"""Runs the synthetic Dynamic World benchmark comparisons and writes result artifacts.

Stages:
  1. Fit confidence calibrators on the DEV split using the uncalibrated `contradiction` variant
     (never on test labels).  Saved to results/calibrators_synth.json.
  2. Evaluate the incremental variant chain (+ ablations) on dev and test, sequentially so that
     CPU-time measurements are not polluted by parallel runs.

Usage: python scripts/run_experiments.py [--only test] [--variants full,bayes] [--refit]
"""
from __future__ import annotations

import argparse
import csv
import json
import sys
import time
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
if str(ROOT / "bench") not in sys.path:
    sys.path.insert(0, str(ROOT / "bench"))

from dwb.calibration import Calibrator, brier, ece, reliability_bins
from dwb.engine import KNOWN_VARIANTS
from evaluate_synth import (
    collect_calibration_pairs, evaluate_split, fit_calibrators_from_pairs, load_calibrators,
    save_calibrators,
)

RESULTS = ROOT / "results"
LOGS = RESULTS / "logs"
SYNTH = ROOT / "data" / "synth"

MAIN_VARIANTS = ["rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph", "contradiction", "calibrated", "full"]
EXTRA_TEST_VARIANTS = ["bm25", "full_without_causal_guard"]


def load_split(split: str) -> list[dict[str, Any]]:
    with open(SYNTH / f"synth_{split}.jsonl", encoding="utf-8") as f:
        return [json.loads(l) for l in f if l.strip()]


def log(msg: str, split: str | None = None) -> None:
    LOGS.mkdir(parents=True, exist_ok=True)
    line = f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {msg}"
    print(line, flush=True)
    with open(LOGS / "run_experiments.log", "a", encoding="utf-8", newline="\n") as f:
        f.write(line + "\n")


def write_csv(path: Path, rows: list[dict[str, Any]], fields: list[str]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=fields, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)


def comparison_row(s: dict[str, Any]) -> dict[str, Any]:
    q, c, f, ca, r, co, d, du, fl, rs = (s["qa"], s["calibration"], s["forecast"], s["causal"], s["retrieval"],
                                          s["contradiction"], s["deliberation"], s["duplicate_evidence"], s["future_leak"], s["resources"])
    rv = s.get("recovery", {})
    return {
        "variant": s["variant"], "split": s["split"],
        "state_acc": q["accuracy"], "answerable_acc": q["answerable_accuracy"], "answered_acc": q["answered_accuracy"],
        "paraphrase_acc": q["paraphrase_accuracy"], "abstain_recall": q["abstention_recall"],
        "abstain_precision": q["abstention_precision"], "false_abstention_rate": q["false_abstention_rate"],
        "state_ece": c["state_ece"], "pred_ece": c["prediction_ece"], "pred_brier": f["brier"], "pred_brier_raw": f["brier_raw"],
        "pred_brier_prior": c["prediction_brier_prior_baseline"], "pred_bss_prior": c["prediction_bss_vs_prior"],
        "causal_precision": ca["precision"], "causal_recall": ca["recall"], "causal_f1": ca["f1"],
        "causal_held_abstention": ca["held_decoy_abstention_rate"], "causal_refuted_correct": ca["refuted_correct_rate"],
        "causal_ece": c["causal_ece"],
        "foreshadow_recall@10": r["recall@10"], "foreshadow_entity_recall@10": r["by_kind"].get("entity_link", {}).get("recall@10", 0.0),
        "foreshadow_lexical_recall@10": r["by_kind"].get("lexical", {}).get("recall@10", 0.0),
        "contradiction_detection": co["detection_rate"], "contradiction_false_alarm": co["false_alarm_rate"],
        "recovery_rate": rv.get("recovery_rate_among_wrong"), "recovery_mean_ms": rv.get("mean_recovery_ms"),
        "recovery_mean_steps": rv.get("mean_recovery_steps"), "recovery_final_correct": rv.get("final_correct_rate_all"),
        "dup_inflation": du["mean_p_wrong_inflation"],
        "delib_recall": d["recall"], "delib_precision_strict": d["precision_strict"], "delib_precision_lenient": d["precision_lenient"],
        "delib_channel_completeness": d["channel_completeness"], "delib_spoiler_unsafe": d["spoiler_unsafe"],
        "leak_count": fl["leak_count"], "cpu_time_s": rs["cpu_time_s"], "cpu_ms_per_query": rs["cpu_ms_per_query"],
        "tracemalloc_peak_mb": rs.get("tracemalloc_peak_mb"), "peak_rss_mb": rs.get("peak_rss_mb"),
        "snapshot_json_bytes": rs.get("snapshot_json_bytes_mean"), "snapshot_gzip_bytes": rs.get("snapshot_gzip_bytes_mean"),
        "events": rs.get("events"), "queries": rs.get("queries"),
    }


def write_tables(all_summaries: dict[str, dict[str, Any]]) -> None:
    rows = []
    for split in ("test", "dev"):
        for v, s in all_summaries.get(split, {}).items():
            rows.append(comparison_row(s))
    if rows:
        write_csv(RESULTS / "synth_variant_comparison.csv", rows, list(rows[0].keys()))
    # per-qtype / genre / tag for test (and dev) summaries
    for split in ("test", "dev"):
        ss = all_summaries.get(split, {})
        if not ss:
            continue
        qtypes = sorted({k for s in ss.values() for k in s["qa"]["by_qtype"]})
        variants = list(ss.keys())
        write_csv(RESULTS / f"synth_by_qtype_{split}.csv",
                  [{"qtype": k, **{v: ss[v]["qa"]["by_qtype"].get(k) for v in variants}} for k in qtypes],
                  ["qtype"] + variants)
        genres = sorted({k for s in ss.values() for k in s["qa"]["by_genre"]})
        write_csv(RESULTS / f"synth_by_genre_{split}.csv",
                  [{"genre": k, **{v: ss[v]["qa"]["by_genre"].get(k) for v in variants}} for k in genres],
                  ["genre"] + variants)
        tags = sorted({k for s in ss.values() for k in s["qa"]["by_tag"]})
        write_csv(RESULTS / f"synth_by_tag_{split}.csv",
                  [{"tag": k, **{v: ss[v]["qa"]["by_tag"].get(k) for v in variants}} for k in tags],
                  ["tag"] + variants)


def trim_full_details(raw: dict[str, Any]) -> dict[str, Any]:
    qa_rows = []
    for r in raw["scenarios"]:
        for q in r["qa"]:
            if not q["correct"] or not q["alt_correct"]:
                qa_rows.append({k: q[k] for k in ("qid", "qtype", "genre", "tags", "now_ms", "correct", "alt_correct", "pred", "gold_index",
                                                  "abstained", "gold_answer", "answer_text", "raw_confidence", "confidence", "status",
                                                  "query_kind", "abstain_reason", "evidence_ids")})
    scenarios = []
    for r in raw["scenarios"]:
        ce = r["causal_edges"] or {}
        scenarios.append({
            "scenario_id": ce.get("scenario_id"), "genre": ce.get("genre"),
            "causal_asserted": [list(x) for x in ce.get("asserted", [])],
            "causal_edges": ce.get("edges", []),
            "forecast": [{k: f[k] for k in ("qid", "stress", "prob", "raw_prob", "prior", "y", "true_prob", "brier")} for f in r["forecast"]],
            "forecast_early": r["forecast_early"],
            "retrieval": [{k: x[k] for k in ("qid", "kind", "hit@10", "rank", "mrr")} for x in r["retrieval"]],
            "contradictions": (r["contradictions"] or {}).get("records", []),
            "dup": r["dup"],
            "leak_probes": r["leak_probes"],
            "deliberation": [{"scenario_id": d["scenario_id"], "n_candidates": len(d["candidates"]),
                              "candidates": [{"type": c["type"], "target_key": c["target_key"], "conversation": c["conversation"]["text"],
                                              "nonverbal": c["nonverbal"], "memory_summary": c["memory"]["summary"],
                                              "importance": c["memory"]["importance"], "confidence": c["confidence"]} for c in d["candidates"]]}
                             for d in r["deliberation"]],
        })
    return {"mistakes": qa_rows, "n_mistakes": len(qa_rows), "scenarios": scenarios,
            "recovery": [{k: x[k] for k in ("qid", "scenario_id", "kind", "wrong_onset", "recovered", "recover_ms", "recover_steps", "final_correct", "final_value", "truth")} for x in raw["recovery"]]}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--only", default="dev,test")
    ap.add_argument("--variants", default="")
    ap.add_argument("--refit", action="store_true")
    ap.add_argument("--skip-calibrators", action="store_true")
    args = ap.parse_args()
    splits = [s.strip() for s in args.only.split(",") if s.strip()]
    custom_variants = [v.strip() for v in args.variants.split(",") if v.strip()]
    RESULTS.mkdir(exist_ok=True)
    cal_path = RESULTS / "calibrators_synth.json"
    dev_scs = load_split("dev")
    test_scs = load_split("test")
    # ---- stage 1: calibrators ----
    if not args.skip_calibrators:
        if args.refit or not cal_path.exists():
            log("fitting calibrators on dev (raw variant=contradiction)")
            t0 = time.process_time()
            pairs = collect_calibration_pairs(dev_scs, "contradiction")
            cals = fit_calibrators_from_pairs(pairs)
            save_calibrators(cals, cal_path)
            report = {}
            for k, c in cals.items():
                ps = pairs[k]
                cal_pairs = [(c.apply(p), y) for p, y in ps]
                from dwb.calibration import _cv_brier
                cv = {m: round(_cv_brier(ps, m), 5) for m in ("identity", "platt", "isotonic")} if len(ps) >= 5 else {}
                report[k] = {"n": len(ps), "calibrator": c.to_dict(), "cv5_oof_brier": cv, "raw_ece": round(ece(ps), 4), "calibrated_ece": round(ece(cal_pairs), 4),
                             "raw_brier": round(brier(ps), 5), "calibrated_brier": round(brier(cal_pairs), 5),
                             "raw_reliability": reliability_bins(ps), "calibrated_reliability": reliability_bins(cal_pairs),
                             "mean_raw_conf": round(sum(p for p, _ in ps) / len(ps), 4),
                             "mean_accuracy": round(sum(y for _, y in ps) / len(ps), 4) if k != "prediction" else round(sum(y for _, y in ps) / len(ps), 4)}
            (RESULTS / "calibration_fit_synth.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
            log(f"calibrators fitted in {time.process_time() - t0:.1f}s cpu: " + ", ".join(f"{k}={c.method}" for k, c in cals.items()))
    cals = load_calibrators(cal_path) if cal_path.exists() else {}

    # load existing summaries for incremental updates
    summaries: dict[str, dict[str, Any]] = {}
    for split in ("dev", "test"):
        p = RESULTS / f"synth_summary_{split}.json"
        if p.exists():
            try:
                summaries[split] = json.loads(p.read_text(encoding="utf-8"))
            except Exception:
                summaries[split] = {}
        else:
            summaries[split] = {}

    for split in splits:
        scs = dev_scs if split == "dev" else test_scs
        if custom_variants:
            variants = custom_variants
        elif split == "test":
            variants = MAIN_VARIANTS + EXTRA_TEST_VARIANTS
        else:
            variants = MAIN_VARIANTS
        for v in variants:
            if v not in KNOWN_VARIANTS and v != "full_without_causal_guard":
                log(f"skip unknown variant {v}")
                continue
            use_cals = cals if (v in ("calibrated", "full", "full_without_causal_guard") and cals) else None
            log(f"evaluate synth split={split} variant={v} calibrators={'yes' if use_cals else 'no'}")
            summary, raw = evaluate_split(scs, v, split, use_cals)
            summaries.setdefault(split, {})[v] = summary
            (RESULTS / f"synth_summary_{split}.json").write_text(json.dumps(summaries[split], ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
            write_tables(summaries)
            log(f"  -> acc={summary['qa']['accuracy']} causalP/R={summary['causal']['precision']}/{summary['causal']['recall']} "
                f"brier={summary['forecast']['brier']} stateECE={summary['calibration']['state_ece']} "
                f"retr@10={summary['retrieval']['recall@10']} delib={summary['deliberation']['recall']} "
                f"leak={summary['future_leak']['leak_count']} cpu={summary['resources']['cpu_time_s']}s")
            if split == "test" and v == "full":
                (RESULTS / "synth_full_test_details.json").write_text(json.dumps(trim_full_details(raw), ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    write_tables(summaries)
    log("done")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
