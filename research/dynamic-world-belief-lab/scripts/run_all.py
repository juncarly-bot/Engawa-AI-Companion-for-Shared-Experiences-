#!/usr/bin/env python3
"""Runs the complete Dynamic World Model evaluation suite sequentially and writes result artifacts.

Order:
  1. Synthetic benchmark (dev + test, incremental variant chain + ablations, dev-fitted calibrators)
  2. Stage-7 840 QA replay (+ paraphrases + future-event guard audit, Stage-7-dev fitted calibrator)
  3. Aozora Bunko structured annotations (4 works, 60 QA; synthetic-dev calibrators transferred)
  4. Long-Video Teacher Lab events (12 fixtures, 215 events; teacher-label proxies + availability audit)
  5. Java core tests + Python/Java parity check
  6. Visualization demo HTML files
  7. Resource summary CSV

Usage: python scripts/run_all.py [--skip-synth] [--skip-java] [--only-synth]
"""
from __future__ import annotations

import argparse
import csv
import json
import subprocess
import sys
import time
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
if str(ROOT / "bench") not in sys.path:
    sys.path.insert(0, str(ROOT / "bench"))
if str(ROOT / "scripts") not in sys.path:
    sys.path.insert(0, str(ROOT / "scripts"))

RESULTS = ROOT / "results"
LOGS = RESULTS / "logs"
VARIANTS = ["bm25", "rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph", "contradiction", "calibrated", "full"]
STAGE7_VARIANTS = ["rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph", "contradiction", "calibrated", "full"]


def log(msg: str) -> None:
    LOGS.mkdir(parents=True, exist_ok=True)
    line = f"[{time.strftime('%Y-%m-%d %H:%M:%S')}] {msg}"
    print(line, flush=True)
    with open(LOGS / "run_all.log", "a", encoding="utf-8", newline="\n") as f:
        f.write(line + "\n")


def write_csv(path: Path, rows: list[dict[str, Any]]) -> None:
    if not rows:
        return
    keys: list[str] = []
    for r in rows:
        for k in r:
            if k not in keys:
                keys.append(k)
    with open(path, "w", encoding="utf-8", newline="") as f:
        w = csv.DictWriter(f, fieldnames=keys, extrasaction="ignore")
        w.writeheader()
        for r in rows:
            w.writerow(r)


def run_stage7(synth_cal_path: Path) -> dict[str, Any]:
    from evaluate_stage7 import evaluate_stage7_variant, fit_stage7_calibrator
    from dwb.calibration import Calibrator

    log("stage7: fitting calibrator on Stage-7 dev (raw contradiction variant)")
    cal, cal_report = fit_stage7_calibrator()
    (RESULTS / "calibrators_stage7.json").write_text(json.dumps({"state": cal.to_dict()}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    variants: dict[str, Any] = {}
    for v in STAGE7_VARIANTS:
        use = cal if v in ("calibrated", "full") else None
        r = evaluate_stage7_variant(v, use, guard_audit=True)
        variants[v] = {"dev": r["dev"], "test": r["test"]}
        log(f"stage7: {v} test acc={r['test']['accuracy']} paraphrase={r['test']['paraphrase_accuracy']} ece={r['test']['ece']} leaks={r['test']['future_leak_count']} guard={r['test']['guard_audit_failures']}")
        if v == "full":
            with open(RESULTS / "stage7_full_test_rows.jsonl", "w", encoding="utf-8", newline="\n") as f:
                for row in r["test_rows_compact"]:
                    f.write(json.dumps(row, ensure_ascii=False) + "\n")
    ref = json.loads((ROOT / "data" / "stage7" / "world_model_s7.json").read_text(encoding="utf-8"))
    out = {"calibrator": cal_report, "reference_stage7_published": ref, "variants": variants,
           "note": "Stage-7 questions were replayed through the DWB engine and NL parser; numbers on the official 840 QA are saturated (all structured solvers 1.0), so paraphrases and the full-scenario future-ingestion guard audit are reported alongside."}
    (RESULTS / "stage7_summary.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    rows = []
    for v, s in variants.items():
        for split in ("dev", "test"):
            q = s[split]
            rows.append({"variant": v, "split": split, "accuracy": q["accuracy"], "paraphrase_accuracy": q["paraphrase_accuracy"],
                         "ece": q["ece"], "ece_raw": q["ece_raw"], "future_leak_count": q["future_leak_count"],
                         "guard_audit_n": q["guard_audit_n"], "guard_audit_failures": q["guard_audit_failures"],
                         "cpu_ms_per_qa": q["resources"]["cpu_ms_per_qa"]})
    write_csv(RESULTS / "stage7_variant_comparison.csv", rows)
    return out


def run_aozora(synth_cal_path: Path) -> dict[str, Any]:
    from evaluate_aozora import evaluate_aozora
    from evaluate_synth import load_calibrators
    cals = load_calibrators(synth_cal_path)
    variants: dict[str, Any] = {}
    for v in VARIANTS:
        s, wr = evaluate_aozora(v, cals if v in ("calibrated", "full") else None)
        variants[v] = s
        log(f"aozora: {v} acc={s['qa']['accuracy']} abstainR={s['qa']['abstain_recall']} paraphrase={s['qa']['paraphrase_accuracy']} leaks={s['future_leak']['leak_count']} cpu_ms={s['resources']['cpu_ms_per_qa']}")
        if v == "full":
            (RESULTS / "aozora_full_details.json").write_text(json.dumps({"summary": s, "works": wr}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    out = {"calibrator_source": "results/calibrators_synth.json (dev-fitted, transferred to Aozora for calibrated/full)", "variants": variants,
           "note": "Single annotator (AI researcher) authored structured events/QA from four public-domain Aozora Bunko texts; not human-verified."}
    (RESULTS / "aozora_summary.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    rows = []
    for v, s in variants.items():
        q = s["qa"]
        rows.append({"variant": v, "accuracy": q["accuracy"], "answerable_accuracy": q["answerable_accuracy"], "abstain_recall": q["abstain_recall"],
                     "abstention_precision": q["abstention_precision"], "false_abstention_rate": q["false_abstention_rate"], "paraphrase_accuracy": q["paraphrase_accuracy"],
                     "retrieval_recall@10": s["retrieval"]["recall@10"], "future_leak_count": s["future_leak"]["leak_count"],
                     "cpu_time_s": s["resources"]["cpu_time_s"], "cpu_ms_per_qa": s["resources"]["cpu_ms_per_qa"],
                     "peak_rss_mb": s["resources"]["peak_rss_mb"]})
        for wk, ws in q["by_work"].items():
            rows[-1][f"acc_{wk}"] = ws["accuracy"]
    write_csv(RESULTS / "aozora_variant_comparison.csv", rows)
    return out


def run_longvideo() -> dict[str, Any]:
    from evaluate_longvideo import evaluate_longvideo
    variants: dict[str, Any] = {}
    for v in VARIANTS:
        s = evaluate_longvideo(v)
        variants[v] = s
        log(f"longvideo: {v} teacher_cov={s['teacher_causal_coverage']} asserted={s['causal_asserted_total']} held={s['causal_candidate_held_total']} hints={s['hints_registered']} leaks={s['visibility_violations']} cpu_ms/event={s['resources']['cpu_ms_per_event']}")
        if v == "full":
            (RESULTS / "longvideo_full_details.json").write_text(json.dumps(s, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    compact = {}
    for v, s in variants.items():
        compact[v] = {k: val for k, val in s.items() if k != "fixtures_detail"}
    out = {"variants": variants, "compact": compact,
           "note": "Teacher-VLM labels (causal_link 4 events, foreshadow_hint 1, prediction 1) are used as weak proxies only; there is no human ground truth for these events."}
    (RESULTS / "longvideo_summary.json").write_text(json.dumps(out, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    rows = []
    for v, s in variants.items():
        rows.append({"variant": v, "fixtures": s["fixtures"], "events": s["events"], "teacher_causal_events": s["teacher_causal_events"],
                     "teacher_causal_covered": s["teacher_causal_covered"], "teacher_causal_coverage": s["teacher_causal_coverage"],
                     "causal_edges_total": s["causal_edges_total"], "causal_asserted_total": s["causal_asserted_total"],
                     "causal_candidate_held_total": s["causal_candidate_held_total"], "teacher_anchored_edges": s["teacher_anchored_edges"],
                     "teacher_anchored_asserted": s["teacher_anchored_asserted"], "cue_derived_edges": s["cue_derived_edges"], "cue_derived_asserted": s["cue_derived_asserted"],
                     "hints_registered": s["hints_registered"], "predictions_registered": s["predictions_registered"], "open_questions_total": s["open_questions_total"],
                     "deliberation_candidates_total": s["deliberation_candidates_total"], "relations_total": s["relations_total"], "visibility_violations": s["visibility_violations"],
                     "cpu_time_s": s["resources"]["cpu_time_s"], "cpu_ms_per_event": s["resources"]["cpu_ms_per_event"],
                     "events_per_sec": s["resources"]["events_per_sec"], "snapshot_json_bytes_total": s["resources"]["snapshot_json_bytes_total"],
                     "snapshot_gzip_bytes_total": s["resources"]["snapshot_gzip_bytes_total"]})
    write_csv(RESULTS / "longvideo_variant_comparison.csv", rows)
    return out


def write_resources(synth: dict[str, Any], aozora: dict[str, Any], lv: dict[str, Any], s7: dict[str, Any]) -> None:
    rows = []
    for v, s in synth.get("test", {}).items():
        r = s["resources"]
        rows.append({"benchmark": "synthetic_test", "variant": v, "events": r.get("events"), "queries": r.get("queries"),
                     "cpu_time_s": r.get("cpu_time_s"), "cpu_ms_per_unit": r.get("cpu_ms_per_query"), "tracemalloc_peak_mb": r.get("tracemalloc_peak_mb"),
                     "peak_rss_mb": r.get("peak_rss_mb"), "snapshot_json_bytes": r.get("snapshot_json_bytes_mean"), "snapshot_gzip_bytes": r.get("snapshot_gzip_bytes_mean")})
    for v, s in synth.get("dev", {}).items():
        r = s["resources"]
        rows.append({"benchmark": "synthetic_dev", "variant": v, "events": r.get("events"), "queries": r.get("queries"),
                     "cpu_time_s": r.get("cpu_time_s"), "cpu_ms_per_unit": r.get("cpu_ms_per_query"), "tracemalloc_peak_mb": r.get("tracemalloc_peak_mb"),
                     "peak_rss_mb": r.get("peak_rss_mb"), "snapshot_json_bytes": r.get("snapshot_json_bytes_mean"), "snapshot_gzip_bytes": r.get("snapshot_gzip_bytes_mean")})
    for v, s in s7["variants"].items():
        t = s["test"]
        rows.append({"benchmark": "stage7_test", "variant": v, "events": 42 * 27, "queries": 240, "cpu_time_s": t["resources"]["cpu_time_s"],
                     "cpu_ms_per_unit": t["resources"]["cpu_ms_per_qa"], "tracemalloc_peak_mb": None, "peak_rss_mb": None, "snapshot_json_bytes": None, "snapshot_gzip_bytes": None})
    for v, s in aozora["variants"].items():
        r = s["resources"]
        rows.append({"benchmark": "aozora_4works", "variant": v, "events": 125, "queries": 60, "cpu_time_s": r["cpu_time_s"],
                     "cpu_ms_per_unit": r["cpu_ms_per_qa"], "tracemalloc_peak_mb": None, "peak_rss_mb": r["peak_rss_mb"],
                     "snapshot_json_bytes": r["snapshot_json_bytes_total"], "snapshot_gzip_bytes": r["snapshot_gzip_bytes_total"]})
    for v, s in lv["variants"].items():
        r = s["resources"]
        rows.append({"benchmark": "longvideo_12fixtures", "variant": v, "events": 215, "queries": 215, "cpu_time_s": r["cpu_time_s"],
                     "cpu_ms_per_unit": r["cpu_ms_per_event"], "tracemalloc_peak_mb": None, "peak_rss_mb": None,
                     "snapshot_json_bytes": r["snapshot_json_bytes_total"], "snapshot_gzip_bytes": r["snapshot_gzip_bytes_total"]})
    write_csv(RESULTS / "resources_summary.csv", rows)


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--skip-synth", action="store_true")
    ap.add_argument("--skip-java", action="store_true")
    ap.add_argument("--only-synth", action="store_true")
    args = ap.parse_args()
    RESULTS.mkdir(exist_ok=True)
    LOGS.mkdir(exist_ok=True)
    t_all = time.time()
    cal_path = RESULTS / "calibrators_synth.json"
    if not args.skip_synth:
        log("=== synthetic benchmark start ===")
        r = subprocess.run([sys.executable, "-X", "utf8", str(ROOT / "scripts" / "run_experiments.py"), "--refit"], cwd=str(ROOT))
        if r.returncode != 0:
            log("synthetic benchmark FAILED")
            return 1
        log("=== synthetic benchmark done ===")
    if args.only_synth:
        # still refresh viz + java + checksums externally
        return 0
    synth_summaries = {split: json.loads((RESULTS / f"synth_summary_{split}.json").read_text(encoding="utf-8")) for split in ("dev", "test")}
    log("=== stage7 replay start ===")
    s7 = run_stage7(cal_path)
    log("=== aozora start ===")
    az = run_aozora(cal_path)
    log("=== long-video start ===")
    lv = run_longvideo()
    write_resources(synth_summaries, az, lv, s7)
    if not args.skip_java:
        log("=== java tests + parity start ===")
        rj = subprocess.run([sys.executable, "-X", "utf8", str(ROOT / "scripts" / "run_java_tests.py")], cwd=str(ROOT))
        log(f"java tests rc={rj.returncode}")
    log("=== visualization demo start ===")
    rv = subprocess.run([sys.executable, "-X", "utf8", str(ROOT / "tools" / "visualize.py"), "demo"], cwd=str(ROOT))
    log(f"visualize rc={rv.returncode}")
    manifest = {
        "generated_at": time.strftime("%Y-%m-%d %H:%M:%S"), "elapsed_s": round(time.time() - t_all, 1),
        "python": sys.version.split()[0], "platform": sys.platform,
        "datasets": {"synth": json.loads((ROOT / "data" / "synth" / "synth_stats.json").read_text(encoding="utf-8")),
                     "stage7_qas": 840, "aozora_works": 4, "longvideo_fixtures": 12},
        "variants": VARIANTS,
        "result_files": sorted(p.name for p in RESULTS.glob("*") if p.is_file() and p.name != "SHA256SUMS.txt"),
        "note": "All measurements are CPU-only on the local desktop (no paid API, no Colab, no sealed data).",
    }
    (RESULTS / "run_manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    log(f"=== all done in {time.time() - t_all:.1f}s ===")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
