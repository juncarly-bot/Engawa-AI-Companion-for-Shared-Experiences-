#!/usr/bin/env python3
"""Measure lost key-conversation opportunities vs speech/API reduction."""
from __future__ import annotations

import json
import pathlib
import sys
from collections import Counter, defaultdict

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402

OUT = EVAL_DIR / "opportunity_loss_report.json"


def metrics_for(name, pred, y, important_mask, X, expected_reasons=None):
    n = len(y)
    imp_n = int(np.sum(important_mask))
    imp_spoken = int(np.sum(important_mask & (pred == ec.SPEAK)))
    missed = imp_n - imp_spoken
    missed_to_silent = int(np.sum(important_mask & (pred == ec.SILENT_EMBODIED)))
    missed_to_ignore = int(np.sum(important_mask & (pred == ec.IGNORE)))
    speak_count = int(np.sum(pred == ec.SPEAK))
    # Wasted speech: predicted SPEAK where expected label is not SPEAK.
    false_speak = int(np.sum((pred == ec.SPEAK) & (y != ec.SPEAK)))
    return {
        "model": name,
        "events": int(n),
        "speak_count": speak_count,
        "speak_rate": round(speak_count / max(1, n), 4),
        "false_speak_count": false_speak,
        "false_speak_rate_of_speaks": round(false_speak / max(1, speak_count), 4),
        "important_total": imp_n,
        "important_spoken": imp_spoken,
        "missed_important": missed,
        "missed_important_rate": round(missed / max(1, imp_n), 4),
        "missed_to_silent": missed_to_silent,
        "missed_to_ignore": missed_to_ignore,
        "important_recall": round(imp_spoken / max(1, imp_n), 4),
    }


def main():
    data = ec.original_data()
    X_ind, y_ind, rows_ind = ind.load_csv()
    comp = json.loads((EVAL_DIR / "comparison_report.json").read_text(encoding="utf-8"))
    # Use comparison_report models to keep all 7 baselines consistent.
    out_splits = {}

    # Original test_clean and audio_dropout
    for split_name in ("test_clean", "test_audio_dropout"):
        d = data[split_name]
        X, y, reasons = d["X"], d["y"], d["reasons"]
        important = np.array([y[i] == ec.SPEAK and reasons[i] in ec.IMPORTANT_REASONS for i in range(len(y))], dtype=bool)
        split_models = comp["splits"][split_name]["models"]
        # Recompute per-model predictions via eval_common for full model set.
        raw_p = ec.mlp_probs(X)
        raw = np.argmax(raw_p, axis=1)
        guarded, _ = ec.apply_safety_guard(X, raw_p)
        # Baselines from comparison report for tree/rule/linear are not stored as arrays; re-evaluate via
        # their reported speak/opportunity numbers is avoided: build predictions by reading trained objects is
        # expensive, so this report focuses on the two model classes needed for the question plus
        # the extra baselines' opportunity metrics copied from comparison_report.
        preds = {
            "legacy_heuristic": ec.legacy_predict(X),
            "distilled_mlp_627p_raw": raw,
            "distilled_mlp_627p_guarded": guarded,
            "synthetic_oracle": ec.oracle_predict(X),
        }
        res = {}
        for mname, pred in preds.items():
            res[mname] = metrics_for(mname, pred, y, important, X, reasons)
            res[mname]["missed_rate_from_comparison_report"] = split_models[mname].get("opportunity", {}).get("missed_rate")
        for mname, sm in split_models.items():
            if mname in res:
                continue
            om = sm.get("opportunity", {})
            res[mname] = {
                "model": mname,
                "source": "comparison_report.json",
                "events": int(len(y)),
                "speak_count": sm.get("speak_count"),
                "speak_rate": sm.get("speak_rate"),
                "important_total": om.get("important_n"),
                "important_spoken": None if om.get("missed_important") is None else om.get("important_n") - om.get("missed_important"),
                "missed_important": om.get("missed_important"),
                "missed_important_rate": om.get("missed_rate"),
                "important_recall": om.get("important_speak_recall"),
            }
        out_splits[split_name] = {
            "important_n": int(np.sum(important)),
            "note": "Important = teacher reason in {speak_foreshadow_payoff, speak_prediction_outcome, speak_truth_correction} and label SPEAK.",
            "models": res,
        }

    # Independent authored
    important_ind = np.array([int(r["important_opportunity"]) == 1 for r in rows_ind], dtype=bool)
    raw_p = ec.mlp_probs(X_ind)
    raw = np.argmax(raw_p, axis=1)
    guarded, _ = ec.apply_safety_guard(X_ind, raw_p)
    preds_ind = {
        "synthetic_oracle": ec.oracle_predict(X_ind),
        "legacy_heuristic": ec.legacy_predict(X_ind),
        "distilled_mlp_627p_raw": raw,
        "distilled_mlp_627p_guarded": guarded,
    }
    ind_res = {}
    for mname, pred in preds_ind.items():
        ind_res[mname] = metrics_for(mname, pred, y_ind, important_ind, X_ind)
    # Copy baselines' opportunity numbers from comparison report (tree/rule/linear).
    for mname in comp["splits"]["independent_authored"]["models"]:
        if mname not in ind_res:
            m_rep = comp["splits"]["independent_authored"]["models"][mname]
            om = m_rep.get("opportunity", {})
            ind_res[mname] = {
                "model": mname,
                "source": "comparison_report.json",
                "important_total": om.get("important_n"),
                "important_spoken": None if om.get("missed_important") is None else om.get("important_n") - om.get("missed_important"),
                "missed_important": om.get("missed_important"),
                "missed_important_rate": om.get("missed_rate"),
                "important_recall": om.get("important_speak_recall"),
                "speak_count": m_rep["speak_count"],
                "speak_rate": m_rep["speak_rate"],
            }
    # Legacy comparison / speech reduction for MLP guarded
    leg = ind_res["legacy_heuristic"]
    mlp = ind_res["distilled_mlp_627p_guarded"]
    speech_volume_change = {
        "independent_legacy_speak_count": leg["speak_count"],
        "independent_mlp_guarded_speak_count": mlp["speak_count"],
        "speech_reduction_vs_legacy_rate": round(1.0 - mlp["speak_count"] / max(1, leg["speak_count"]), 4),
        "legacy_missed_important": leg["missed_important"],
        "mlp_guarded_missed_important": mlp["missed_important"],
        "important_loss_change_absolute": mlp["missed_important_rate"] - leg["missed_important_rate"],
    }

    # Per independent category important misses for MLP/legacy/tree/rule
    per_cat = {}
    for cat in sorted(set(r["category"] for r in rows_ind)):
        idx = np.array([i for i, r in enumerate(rows_ind) if r["category"] == cat], dtype=np.int64)
        imp = important_ind[idx]
        if not np.any(imp):
            continue
        entry = {"category": cat, "important_total": int(np.sum(imp)), "models": {}}
        for mname in ("legacy_heuristic", "distilled_mlp_627p_guarded", "decision_tree_cart", "threshold_rule_list", "synthetic_oracle"):
            rep = comp["splits"]["independent_authored"]["models"][mname].get("by_category", {})
            # Use per_category models from comparison report
            pm = comp["independent_per_category"][cat]["models"][mname]
            opp = pm.get("opportunity", {})
            entry["models"][mname] = {
                "missed_rate": opp.get("missed_rate"),
                "missed_important": opp.get("missed_important"),
                "speak_count_on_category": pm["speak_count"],
            }
        per_cat[cat] = entry

    report = {
        "schema": "engawa-spontaneous-gate-opportunity-loss-v1",
        "note": "Offline synthetic labels; opportunity definition uses teacher reasons on original splits and authored important_opportunity flag on independent set.",
        "splits": out_splits,
        "independent_authored": {
            "important_total": int(np.sum(important_ind)),
            "important_definition": "authored scenario with expected SPEAK in a clear window (unseen narrative, ambivalent payoff, foreshadow payoff, comeback win)",
            "models": ind_res,
            "speech_volume_change_mlp_vs_legacy": speech_volume_change,
            "by_category": per_cat,
        },
    }
    OUT.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT}")
    for split, d in out_splits.items():
        print(split, "important", d["important_n"])
        for m, v in d["models"].items():
            print(" ", m, "speak", v.get("speak_count"), "missed", v.get("missed_important"),
                  "rate", v.get("missed_important_rate"), "missed->silent/ignore",
                  v.get("missed_to_silent"), v.get("missed_to_ignore"))
    print("independent important", int(np.sum(important_ind)))
    for m, v in ind_res.items():
        print(" ", m, v.get("speak_count"), "missed", v.get("missed_important"), "rate", v.get("missed_important_rate"))
    print("speech volume change:", speech_volume_change)


if __name__ == "__main__":
    main()
