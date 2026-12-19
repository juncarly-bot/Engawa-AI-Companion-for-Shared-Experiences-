#!/usr/bin/env python3
"""Phase 14 speech-policy tuning and locked final evaluation (CPU-only, offline).

Tuning uses ONLY the new tuning_eval.csv and new teacher seeds (7001, 7101).
The new final_eval.csv, teacher seed 7201, original test_clean/dropout and the
locked 5f7cd87 independent set are evaluated only after parameters are frozen.
No paid API and no GPU are used.
"""
from __future__ import annotations

import json
import pathlib
import sys
from dataclasses import replace

import numpy as np

HERE = pathlib.Path(__file__).resolve().parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))
import phase14_policy_lib as lib  # noqa: E402
from baselines_eval import DecisionTree  # noqa: E402

OUT_JSON = HERE / "phase14_policy_metrics.json"
PARITY_JSON = HERE.parents[1] / "app" / "src" / "test" / "resources" / "phase14" / "hybrid_parity_vectors.json"


def metrics(pred, y, probs=None, X=None, imp=None, quiet_stream=None):
    m = lib.ec.compute_metrics(y, pred, probs=probs, X=X)
    out = {
        "n": int(len(y)), "accuracy": m["accuracy"], "macro_f1": m["macro_f1"], "ece": m["ece"],
        "speak_count": int(np.sum(pred == lib.SPEAK)),
        "speak_rate": m["speak_rate"],
        "silent_rate": m["silent_embodied_rate"],
        "unsafe_speak_rate": m.get("unsafe_speak_rate"),
        "wasted_api_calls": m.get("wasted_api_calls"),
        "per_class": m["per_class"],
    }
    if imp is not None:
        tot = int(np.sum(imp)); miss = int(np.sum(imp & (pred != lib.SPEAK)))
        out["important_total"] = tot
        out["important_missed"] = miss
        out["important_miss_rate"] = round(miss / tot, 4) if tot else None
    if quiet_stream is not None:
        qs = int(np.sum(quiet_stream))
        out["quiet_stream_n"] = qs
        out["quiet_stream_false_speak"] = int(np.sum(quiet_stream & (pred == lib.SPEAK)))
        out["quiet_stream_false_speak_rate"] = round(out["quiet_stream_false_speak"] / qs, 4) if qs else None
    out["false_speak_count"] = int(np.sum((pred == lib.SPEAK) & (y != lib.SPEAK)))
    out["false_speak_rate_of_speaks"] = round(out["false_speak_count"] / max(1, out["speak_count"]), 4)
    return out


def objective(csv_m, teach_m):
    return (
        0.5 * csv_m["macro_f1"] + 0.5 * teach_m["macro_f1"]
        - 2.0 * (csv_m["quiet_stream_false_speak_rate"] or 0.0)
        - 1.5 * (csv_m["important_miss_rate"] or 0.0)
        - 1.5 * (teach_m["important_miss_rate"] or 0.0)
        - 0.5 * csv_m["false_speak_rate_of_speaks"]
    )


def eval_hybrid(X, base, params):
    pred, traces = lib.apply_hybrid(X, base, params)
    return pred, traces


def main():
    # ---- data -------------------------------------------------------------------------------------
    tuning_path = HERE / "data" / "tuning_eval.csv"
    final_path = HERE / "data" / "final_eval.csv"
    Xt, yt, rt, impt, qst = lib.load_dataset(tuning_path)
    Xf, yf, rf, impf, qsf = lib.load_dataset(final_path)
    Xtt, ytt, rtt, imptt, qstt = lib.teacher_slice((7001, 7101))
    Xtf, ytf, rtf, imptf, qstf = lib.teacher_slice((7201,))
    # locked 5f7 independent set (never used for tuning)
    old_csv = lib.SG / "evaluation" / "independent_eval.csv"
    Xo = []
    with old_csv.open(newline="", encoding="utf-8") as f:
        import csv
        ro = list(csv.DictReader(f))
    Xo = np.asarray([[float(r[n]) for n in lib.FEATURE_NAMES] for r in ro], dtype=np.float64)
    yo = np.asarray([int(r["expected_label"]) for r in ro], dtype=np.int64)
    impo = np.asarray([int(r["important_opportunity"]) == 1 for r in ro], dtype=bool)
    qso = np.asarray([r["scenario"] == "quiet_stream" for r in ro], dtype=bool)
    # original test_clean/dropout (read-only final evaluation)
    orig = lib.ec.original_data()
    Xtc, ytc, reastc = orig["test_clean"]["X"], orig["test_clean"]["y"], orig["test_clean"]["reasons"]
    imptc = np.asarray([ytc[i] == lib.SPEAK and reastc[i] in lib.ec.IMPORTANT_REASONS for i in range(len(ytc))], dtype=bool)
    Xtd, ytd, reasd = orig["test_audio_dropout"]["X"], orig["test_audio_dropout"]["y"], orig["test_audio_dropout"]["reasons"]
    impd = np.asarray([ytd[i] == lib.SPEAK and reasd[i] in lib.ec.IMPORTANT_REASONS for i in range(len(ytd))], dtype=bool)

    # ---- train CART baseline on original train split (same config as 5f7) -------------------------
    tree = DecisionTree(max_depth=7, min_samples_leaf=10).fit(orig["train"]["X"], orig["train"]["y"])
    print("CART trained: nodes", tree.n_nodes, "leaves", tree.n_leaves)

    # ---- tuning (ONLY tuning data) ----------------------------------------------------------------
    def preds_tuning(params):
        b_csv = lib.base_predictions(Xt, tree)["distilled_mlp_guarded"][0]
        b_teach = lib.base_predictions(Xtt, tree)["distilled_mlp_guarded"][0]
        p_csv, _ = eval_hybrid(Xt, b_csv, params)
        p_teach, _ = eval_hybrid(Xtt, b_teach, params)
        return (
            metrics(p_csv, yt, X=Xt, imp=impt, quiet_stream=qst),
            metrics(p_teach, ytt, X=Xtt, imp=imptt, quiet_stream=qstt),
        )

    base_csv = lib.base_predictions(Xt, tree)["distilled_mlp_guarded"][0]
    base_teach = lib.base_predictions(Xtt, tree)["distilled_mlp_guarded"][0]
    base_tune = (metrics(base_csv, yt, X=Xt, imp=impt, quiet_stream=qst),
                 metrics(base_teach, ytt, X=Xtt, imp=imptt, quiet_stream=qstt))
    print("tuning baseline objective", objective(*base_tune), "base quiet false", base_tune[0]["quiet_stream_false_speak"],
          "teacher miss", base_tune[1]["important_missed"])

    best = lib.DEFAULT_HYBRID
    best_obj = objective(*preds_tuning(best))
    tuning_stages = []

    # Stage A: quiet suppression thresholds
    for qv in (0.16, 0.20, 0.24):
        for qi in (0.18, 0.22):
            for qr in (0.16, 0.20):
                for qe in (0.10, 0.14):
                    for qd in (0.20, 0.30):
                        for qt in (0.15, 0.25):
                            cand = replace(best, qv=qv, qi=qi, qr=qr, qe=qe, qd=qd, qt=qt)
                            mc, mt_ = preds_tuning(cand)
                            obj = objective(mc, mt_)
                            if obj > best_obj + 1e-12:
                                best, best_obj = cand, obj
    tuning_stages.append({"stage": "quiet", "best_objective": round(best_obj, 6), "params": best.as_dict()})
    # Stage B: narrative preservation window
    for nt in (0.45, 0.55, 0.65):
        for nd in (0.45, 0.55, 0.65):
            cand = replace(best, nt=nt, nd=nd)
            mc, mt_ = preds_tuning(cand)
            obj = objective(mc, mt_)
            if obj > best_obj + 1e-12:
                best, best_obj = cand, obj
    tuning_stages.append({"stage": "narrative", "best_objective": round(best_obj, 6), "params": best.as_dict()})
    # Stage C: conflict downgrade thresholds
    for ci in (0.55, 0.65, 0.75):
        for cv in (0.55, 0.65, 0.75):
            for ca in (0.38, 0.48, 0.58):
                cand = replace(best, ci=ci, cv=cv, ca=ca)
                mc, mt_ = preds_tuning(cand)
                obj = objective(mc, mt_)
                if obj > best_obj + 1e-12:
                    best, best_obj = cand, obj
    tuning_stages.append({"stage": "conflict", "best_objective": round(best_obj, 6), "params": best.as_dict()})
    # Round-trip check: repeat stage A once after B/C so quiet params are not stale
    for qv in (0.16, 0.20, 0.24):
        for qi in (0.18, 0.22):
            for qr in (0.16, 0.20):
                for qe in (0.10, 0.14):
                    for qd in (0.20, 0.30):
                        for qt in (0.15, 0.25):
                            cand = replace(best, qv=qv, qi=qi, qr=qr, qe=qe, qd=qd, qt=qt)
                            mc, mt_ = preds_tuning(cand)
                            obj = objective(mc, mt_)
                            if obj > best_obj + 1e-12:
                                best, best_obj = cand, obj
    print("TUNED PARAMS", best.as_dict(), "objective", round(best_obj, 6))

    # ---- final evaluation -----------------------------------------------------------------------
    datasets = {
        "tuning_eval": (Xt, yt, rt, impt, qst),
        "final_eval": (Xf, yf, rf, impf, qsf),
        "final_eval_audio_dropped": (Xf.copy(), yf, rf, impf, qsf),
        "teacher_tuning": (Xtt, ytt, rtt, imptt, qstt),
        "teacher_final": (Xtf, ytf, rtf, imptf, qstf),
        "locked_5f7_independent": (Xo, yo, ro, impo, qso),
        "original_test_clean": (Xtc, ytc, None, imptc, np.zeros(len(ytc), dtype=bool)),
        "original_test_audio_dropout": (Xtd, ytd, None, impd, np.zeros(len(ytd), dtype=bool)),
    }
    # apply audio dropout to the final_eval copy
    Xfd = datasets["final_eval_audio_dropped"][0]
    Xfd[:, 2] = 0.0; Xfd[:, 3] = 0.0; Xfd[:, 4] = 0.0

    results = {}
    model_names = ["legacy_heuristic", "synthetic_oracle", "decision_tree_cart",
                   "distilled_mlp_raw", "distilled_mlp_guarded", "rule_mlp_hybrid"]
    for dname, (X, y, rows, imp, qs) in datasets.items():
        preds = lib.base_predictions(X, tree)
        base_guard = preds["distilled_mlp_guarded"][0]
        hyb, traces = eval_hybrid(X, base_guard, best)
        preds["rule_mlp_hybrid"] = (hyb, None)
        dres = {"n": int(len(y)), "models": {}}
        for mname in model_names:
            p, probs = preds[mname]
            m = metrics(p, y, probs=probs, X=X, imp=imp, quiet_stream=qs if np.any(qs) else None)
            if mname == "rule_mlp_hybrid":
                from collections import Counter
                m["rule_counts"] = dict(Counter(traces))
            dres["models"][mname] = m
        # per category accuracy for the two key policies
        if rows is not None and all("category" in r for r in rows):
            cats = sorted(set(r["category"] for r in rows))
            dres["by_category"] = {}
            for cat in cats:
                idx = np.asarray([i for i, r in enumerate(rows) if r["category"] == cat], dtype=np.int64)
                entry = {}
                for mname in ("legacy_heuristic", "synthetic_oracle", "decision_tree_cart",
                              "distilled_mlp_guarded", "rule_mlp_hybrid"):
                    p = preds[mname][0]
                    entry[mname] = {
                        "n": int(len(idx)),
                        "accuracy": round(float(np.mean(p[idx] == y[idx])), 4),
                        "speak_count": int(np.sum(p[idx] == lib.SPEAK)),
                    }
                dres["by_category"][cat] = entry
        results[dname] = dres
        print(f"\n[{dname}] n={len(y)}")
        for mname in model_names:
            m = dres["models"][mname]
            print(f"  {mname:22s} acc={m['accuracy']:.4f} f1={m['macro_f1']:.4f} "
                  f"speak={m['speak_count']:4d} quietFP={m.get('quiet_stream_false_speak','-')} "
                  f"impMiss={m.get('important_miss_rate','-')}")

    # ---- Java parity vectors (fixed sample across scenarios) --------------------------------------
    rng = np.random.default_rng(1414)
    indices = []
    rows_f = rf
    for scenario in sorted(set(r["scenario"] for r in rows_f)):
        idx = [i for i, r in enumerate(rows_f) if r["scenario"] == scenario]
        pick = idx[:2] if len(idx) >= 2 else idx
        indices.extend(pick)
    # add quiet, narrative clear, conflict, audio-drop examples deterministically
    extra = []
    for i, r in enumerate(rows_f):
        if r["scenario"] in ("quiet_stream", "narrative_subtle_clear", "narrative_reading_clear",
                             "ambivalent_no_resolution", "ambivalent_clear_payoff",
                             "comeback_clear"):
            extra.append(i)
    for i in extra[:: max(1, len(extra) // 16)][:16]:
        if i not in indices:
            indices.append(i)
    indices = sorted(set(indices))[:48]
    base_f = lib.base_predictions(Xf, tree)["distilled_mlp_guarded"][0]
    hyb_f, traces_f = eval_hybrid(Xf, base_f, best)
    vectors = []
    for i in indices:
        vectors.append({
            "case_id": f"final-{i}",
            "scenario": rows_f[i]["scenario"],
            "x": [round(float(v), 6) for v in Xf[i]],
            "base_pred": int(base_f[i]),
            "hybrid_pred": int(hyb_f[i]),
            "rule": traces_f[i],
        })
    PARITY_JSON.parent.mkdir(parents=True, exist_ok=True)
    PARITY_JSON.write_text(json.dumps({"params": best.as_dict(), "vectors": vectors}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")

    report = {
        "schema": "engawa-phase14-speech-policy-eval-v1",
        "note": "All datasets are synthetic/offline; no paid API or GPU. Tuning used only new tuning_eval and teacher seeds 7001/7101. Final/locked sets were evaluated after freezing parameters.",
        "tuned_params": best.as_dict(),
        "tuning_objective": round(best_obj, 6),
        "tuning_stages": tuning_stages,
        "tuning_baseline": {"csv": base_tune[0], "teacher": base_tune[1]},
        "datasets": results,
        "dataset_files": {
            "tuning_eval": "engawa/tools/phase14/data/tuning_eval.csv",
            "final_eval": "engawa/tools/phase14/data/final_eval.csv",
            "locked_5f7_independent": "spontaneous-speech-gate/evaluation/independent_eval.csv",
        },
        "hybrid_parity_vectors": str(PARITY_JSON.relative_to(lib.ROOT)).replace("\\", "/"),
        "hybrid_rule_descriptions": {
            "quiet_suppress": "no narrative marker and visual<qv and audio_eff<0.18 and occ_intensity<qi and occ_arousal<qr and expectation_gap<qe and tense<qt and media_dialogue<qd -> IGNORE",
            "narrative_preserve": "narrative marker (payoff/prediction/truth_correction) with no hard block and tense<nt and media_dialogue<nd and base!=SPEAK -> SPEAK",
            "ambivalent_downgrade": "no narrative, no hard block, base=SPEAK, occ_intensity>=ci and occ_valence_abs>=cv and occ_arousal<=ca and tense<=0.55 and media_dialogue<=0.55 -> SILENT_EMBODIED if embodied_ready else IGNORE",
        },
    }
    OUT_JSON.write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print("\nWrote", OUT_JSON, "and", PARITY_JSON)


if __name__ == "__main__":
    main()
