#!/usr/bin/env python3
"""Builds Markdown tables from results/*.json into results/REPORT_TABLES.md for the reports."""
from __future__ import annotations

import json
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
R = ROOT / "results"


def load(name: str) -> Any:
    return json.loads((R / name).read_text(encoding="utf-8"))


def fmt(x: Any, nd: int = 4) -> str:
    if x is None:
        return "—"
    if isinstance(x, bool):
        return "yes" if x else "no"
    if isinstance(x, int):
        return str(x)
    if isinstance(x, float):
        return f"{x:.{nd}f}"
    return str(x)


def table(headers: list[str], rows: list[list[Any]]) -> str:
    out = ["| " + " | ".join(headers) + " |", "|" + "|".join(["---"] * len(headers)) + "|"]
    for r in rows:
        out.append("| " + " | ".join(fmt(c) for c in r) + " |")
    return "\n".join(out)


def main() -> int:
    lines: list[str] = ["# Auto-generated result tables (REPORT_TABLES)", ""]
    test = load("synth_summary_test.json")
    dev = load("synth_summary_dev.json")
    order = ["bm25", "rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph", "contradiction", "calibrated", "full", "full_without_causal_guard"]
    lines += ["## Synthetic test (30 scenarios, 1,620 QA; unseen genre `historical` included)", ""]
    rows = []
    for v in order:
        if v not in test:
            continue
        s = test[v]; q = s["qa"]; c = s["calibration"]; f = s["forecast"]; ca = s["causal"]; r = s["retrieval"]; co = s["contradiction"]; d = s["deliberation"]; du = s["duplicate_evidence"]; rv = s.get("recovery", {}); fl = s["future_leak"]; rs = s["resources"]
        rows.append([v, q["accuracy"], q["paraphrase_accuracy"], q["abstention_recall"], q["abstention_precision"], q["false_abstention_rate"], c["state_ece"], f["brier"], c["prediction_ece"], f"{ca['precision']:.3f}/{ca['recall']:.3f}", ca["held_decoy_abstention_rate"], ca["refuted_correct_rate"], r["recall@10"], r["by_kind"].get("entity_link", {}).get("recall@10", 0.0), co["detection_rate"], co["false_alarm_rate"], rv.get("recovery_rate_among_wrong"), rv.get("mean_recovery_steps"), rv.get("final_correct_rate_all"), du["mean_p_wrong_inflation"], d["recall"], d["precision_lenient"], fl["leak_count"], rs["cpu_ms_per_query"], rs.get("peak_rss_mb")])
    lines += [table(["variant", "state acc", "paraphrase acc", "abstain R", "abstain P", "false abstain", "state ECE", "Brier", "pred ECE", "causal P/R", "held/decoy abstain", "refuted correct", "foreshadow R@10", "entity R@10", "contradiction det.", "false alarm", "recovery rate", "recovery steps", "final correct", "dup inflation", "delib recall", "delib prec(lenient)", "leaks", "CPU ms/query", "peak RSS MB"], rows), ""]
    lines += ["## Synthetic dev (40 scenarios, 2,160 QA; calibrated rows are in-sample fits)", ""]
    rows = []
    for v in order:
        if v not in dev:
            continue
        s = dev[v]; q = s["qa"]; c = s["calibration"]; f = s["forecast"]; ca = s["causal"]; r = s["retrieval"]; co = s["contradiction"]; d = s["deliberation"]; fl = s["future_leak"]
        rows.append([v, q["accuracy"], q["paraphrase_accuracy"], c["state_ece"], f["brier"], c["prediction_ece"], f"{ca['precision']:.3f}/{ca['recall']:.3f}", r["recall@10"], co["detection_rate"], d["recall"], fl["leak_count"], s["resources"]["cpu_ms_per_query"]])
    lines += [table(["variant", "state acc", "paraphrase acc", "state ECE", "Brier", "pred ECE", "causal P/R", "foreshadow R@10", "contradiction det.", "delib recall", "leaks", "CPU ms/query"], rows), ""]
    # genre / tag tables (full)
    if "full" in test:
        lines += ["## Synthetic test by genre — full variant", ""]
        lines += [table(["genre", "accuracy"], [[k, v] for k, v in test["full"]["qa"]["by_genre"].items()]), ""]
        lines += ["## Synthetic test by tag — full variant", ""]
        lines += [table(["tag", "n", "accuracy"], [[k, sum(len(r["qa"]) for r in [test["full"]]) if False else "", v] for k, v in test["full"]["qa"]["by_tag"].items()]).replace("|  |", "| — |"), ""]
        # better tag table with counts from full test details
        det = R / "synth_full_test_details.json"
        lines += ["## Synthetic test forecasts by stress (full)", ""]
        lines += [table(["stress", "n", "Brier", "raw Brier", "mean P", "mean y"], [[k, v["n"], v["brier"], v["brier_raw"], v["mean_prob"], v["mean_y"]] for k, v in test["full"]["forecast"]["by_stress"].items()]), ""]
    # qtype comparison selected
    qt_types = ["topic_value_dedup", "topic_value_tied" if False else "topic_value_tie", "topic_value_retracted", "retracted_content", "topic_status", "location_delayed_before", "location_expired_missing", "causal_pair_held", "causal_pair_decoy", "causal_pair_refuted", "causal_common", "causal_indirect", "causal_necessary", "causal_sufficient_refuted", "foreshadow_payoff", "prediction_outcome", "prediction_initial", "prediction_latest"]
    vars_sel = [v for v in ["bm25", "rule_graph", "bayes", "bayes_decay", "multi_hypothesis", "evidence_graph", "contradiction", "calibrated", "full"] if v in test]
    lines += ["## Synthetic test selected qtypes (state accuracy)", ""]
    rows = []
    for qt in qt_types:
        rows.append([qt] + [test[v]["qa"]["by_qtype"].get(qt) for v in vars_sel])
    lines += [table(["qtype"] + vars_sel, rows), ""]
    # calibration fit
    if (R / "calibration_fit_synth.json").exists():
        cal = load("calibration_fit_synth.json")
        lines += ["## Calibration fit (dev only, CV-selected)", ""]
        rows = []
        for k, v in cal.items():
            rows.append([k, v["n"], v["calibrator"]["method"], v.get("cv5_oof_brier"), v["raw_ece"], v["calibrated_ece"], v["raw_brier"], v["calibrated_brier"], v["mean_raw_conf"], v["mean_accuracy"]])
        lines += [table(["target", "n", "method", "CV5 OOF Brier", "raw ECE(dev)", "cal ECE(dev)", "raw Brier(dev)", "cal Brier(dev)", "mean raw conf", "mean accuracy"], rows), ""]
    # stage7
    s7 = load("stage7_summary.json")
    lines += ["## Stage-7 840 QA replay (dev 600 / test 240)", ""]
    rows = []
    for v, s in s7["variants"].items():
        rows.append([v, s["dev"]["accuracy"], s["dev"]["paraphrase_accuracy"], s["test"]["accuracy"], s["test"]["paraphrase_accuracy"], s["test"]["ece"], s["test"]["ece_raw"], s["test"]["future_leak_count"], s["test"]["guard_audit_failures"], s["test"]["guard_audit_n"], s["test"]["resources"]["cpu_ms_per_qa"]])
    lines += [table(["variant", "dev acc", "dev paraphrase", "test acc", "test paraphrase", "test ECE", "test ECE(raw)", "leaks", "guard failures", "guard n", "CPU ms/QA"], rows), ""]
    lines += [f"Stage-7 calibrator: method={s7['calibrator']['calibrator']['method']}, n={s7['calibrator']['n']}, raw ECE={s7['calibrator']['raw_ece']}, calibrated ECE={s7['calibrator']['calibrated_ece']}", ""]
    # aozora
    az = load("aozora_summary.json")
    lines += ["## Aozora Bunko structured annotations (4 works, 60 QA; single annotator)", ""]
    rows = []
    for v, s in az["variants"].items():
        q = s["qa"]
        rows.append([v, q["accuracy"], q["answerable_accuracy"], q["abstain_recall"], q["abstention_precision"], q["false_abstention_rate"], q["paraphrase_accuracy"], q["by_work"]["kumo_no_ito"]["accuracy"], q["by_work"]["yabu_no_naka"]["accuracy"], q["by_work"]["hashire_melos"]["accuracy"], q["by_work"]["chumon_no_oi_ryoriten"]["accuracy"], s["retrieval"]["recall@10"], s["future_leak"]["leak_count"], s["resources"]["cpu_ms_per_qa"]])
    lines += [table(["variant", "accuracy", "answerable", "abstain R", "abstain P", "false abstain", "paraphrase", "蜘蛛の糸", "藪の中", "走れメロス", "注文の多い料理店", "retrieval R@10", "leaks", "CPU ms/QA"], rows), ""]
    # longvideo
    lv = load("longvideo_summary.json")
    lines += ["## Long-Video Teacher Lab events (12 fixtures, 215 events; teacher labels = weak proxy)", ""]
    rows = []
    for v, s in lv["variants"].items():
        rows.append([v, s["teacher_causal_coverage"], s["causal_edges_total"], s["causal_asserted_total"], s["causal_candidate_held_total"], s["teacher_anchored_edges"], s["cue_derived_edges"], s["hints_registered"], s["predictions_registered"], s["open_questions_total"], s["deliberation_candidates_total"], s["relations_total"], s["visibility_violations"], s["resources"]["cpu_ms_per_event"], s["resources"]["snapshot_json_bytes_total"], s["resources"]["snapshot_gzip_bytes_total"]])
    lines += [table(["variant", "teacher causal coverage", "causal edges", "asserted", "held candidates", "teacher-anchored edges", "cue-derived edges", "hints registered", "predictions registered", "open questions", "deliberation candidates", "relations", "visibility violations", "CPU ms/event", "snapshot JSON total B", "snapshot gzip total B"], rows), ""]
    # resources
    if (R / "resources_summary.csv").exists():
        import csv
        rows = list(csv.DictReader(open(R / "resources_summary.csv", encoding="utf-8")))
        lines += ["## Resource summary (selected rows)", ""]
        sel = [r for r in rows if (r["benchmark"] in ("synthetic_test", "stage7_test") and r["variant"] in ("full", "bm25", "bayes")) or (r["benchmark"] in ("aozora_4works", "longvideo_12fixtures") and r["variant"] in ("bm25", "full"))]
        lines += [table(["benchmark", "variant", "events", "queries", "cpu_s", "ms/unit", "tracemalloc MB", "peak RSS MB", "snapshot JSON B", "snapshot gzip B"], [[r["benchmark"], r["variant"], r["events"], r["queries"], r["cpu_time_s"], r["cpu_ms_per_unit"], r["tracemalloc_peak_mb"], r["peak_rss_mb"], r["snapshot_json_bytes"], r["snapshot_gzip_bytes"]] for r in sel]), ""]
    (R / "REPORT_TABLES.md").write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    print("wrote REPORT_TABLES.md", len(lines), "lines")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
