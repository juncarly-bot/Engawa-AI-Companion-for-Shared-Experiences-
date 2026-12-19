#!/usr/bin/env python3
"""Audit shared-generator leakage / optimism between training and original evaluation."""
from __future__ import annotations

import json
import pathlib
import sys
import time

import numpy as np

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import eval_common as ec  # noqa: E402
import independent_data as ind  # noqa: E402

OUT = EVAL_DIR / "leakage_audit.json"


def nearest_neighbor_stats(A: np.ndarray, B: np.ndarray, chunk: int = 250) -> dict:
    """For each row in A, compute min L2 distance to any row in B."""
    B2 = np.sum(B * B, axis=1)
    mins = []
    for start in range(0, len(A), chunk):
        a = A[start:start + chunk]
        # (m, n) squared distances via dot product
        d2 = np.sum(a * a, axis=1)[:, None] + B2[None, :] - 2.0 * (a @ B.T)
        d2 = np.maximum(0.0, d2)
        mins.append(np.sqrt(np.min(d2, axis=1)))
    mins = np.concatenate(mins)
    return {
        "min": round(float(np.min(mins)), 4),
        "p05": round(float(np.percentile(mins, 5)), 4),
        "median": round(float(np.median(mins)), 4),
        "p95": round(float(np.percentile(mins, 95)), 4),
        "max": round(float(np.max(mins)), 4),
        "fraction_le_0_25": round(float(np.mean(mins <= 0.25)), 4),
        "fraction_le_0_50": round(float(np.mean(mins <= 0.50)), 4),
    }


def rounded_duplicates(A: np.ndarray, B: np.ndarray, decimals: int = 2) -> int:
    key = lambda x: np.round(x, decimals)
    setB = set(map(tuple, key(B)))
    return int(sum(tuple(r) in setB for r in key(A)))


def distribution_audit(X_train: np.ndarray, X_test: np.ndarray, X_ind: np.ndarray) -> dict:
    def stats(X):
        return {
            "mean": np.mean(X, axis=0),
            "std": np.std(X, axis=0),
            "min": np.min(X, axis=0),
            "max": np.max(X, axis=0),
        }

    tr, te, ii = stats(X_train), stats(X_test), stats(X_ind)

    def smd(a, b):
        pooled = np.sqrt((a["std"] ** 2 + b["std"] ** 2) / 2.0) + 1e-12
        return np.abs(a["mean"] - b["mean"]) / pooled

    def inside_range(A, st):
        mask = (A >= st["min"][None, :]) & (A <= st["max"][None, :])
        return mask.mean(axis=0)

    smd_test = smd(tr, te)
    smd_ind = smd(tr, ii)
    inside_test = inside_range(X_test, tr)
    inside_ind = inside_range(X_ind, tr)
    per_feature = {}
    for j, name in enumerate(ec.FEATURE_NAMES):
        per_feature[name] = {
            "train_mean": round(float(tr["mean"][j]), 4),
            "train_std": round(float(tr["std"][j]), 4),
            "test_mean": round(float(te["mean"][j]), 4),
            "test_std": round(float(te["std"][j]), 4),
            "ind_mean": round(float(ii["mean"][j]), 4),
            "ind_std": round(float(ii["std"][j]), 4),
            "abs_smd_test_vs_train": round(float(smd_test[j]), 4),
            "abs_smd_ind_vs_train": round(float(smd_ind[j]), 4),
            "test_inside_train_minmax_rate": round(float(inside_test[j]), 4),
            "ind_inside_train_minmax_rate": round(float(inside_ind[j]), 4),
        }
    return {
        "n_train": int(len(X_train)),
        "n_test_clean": int(len(X_test)),
        "n_independent": int(len(X_ind)),
        "mean_abs_smd_test_vs_train": round(float(np.mean(smd_test)), 4),
        "max_abs_smd_test_vs_train": round(float(np.max(smd_test)), 4),
        "mean_abs_smd_ind_vs_train": round(float(np.mean(smd_ind)), 4),
        "max_abs_smd_ind_vs_train": round(float(np.max(smd_ind)), 4),
        "mean_inside_train_minmax_rate_test": round(float(np.mean(inside_test)), 4),
        "mean_inside_train_minmax_rate_ind": round(float(np.mean(inside_ind)), 4),
        "per_feature": per_feature,
    }


def activity_pattern_stats(X: np.ndarray) -> dict:
    vid = X[:, 14] > 0.5
    gam = X[:, 15] > 0.5
    rd = X[:, 16] > 0.5
    n_active = vid.astype(int) + gam.astype(int) + rd.astype(int)
    return {
        "single_video": int(np.sum(vid & ~gam & ~rd)),
        "single_game": int(np.sum(~vid & gam & ~rd)),
        "single_reading": int(np.sum(~vid & ~gam & rd)),
        "no_activity_flag": int(np.sum(n_active == 0)),
        "multi_activity_flag": int(np.sum(n_active > 1)),
        "unknown_or_multi_rate": round(float(np.mean((n_active == 0) | (n_active > 1))), 4),
    }


def main():
    t0 = time.time()
    data = ec.original_data()
    X_tr, y_tr = data["train"]["X"], data["train"]["y"]
    X_te, y_te = data["test_clean"]["X"], data["test_clean"]["y"]
    X_adv, y_adv = data["test_adversarial_edge"]["X"], data["test_adversarial_edge"]["y"]
    X_ind, y_ind, rows_ind = ind.load_csv()

    # Label-function identity
    y_te_oracle = ec.oracle_predict(X_te)
    y_ind_oracle = ec.oracle_predict(X_ind)
    label_identity = {
        "test_clean_label_equals_teacher_oracle_rate": round(float(np.mean(y_te_oracle == y_te)), 4),
        "adversarial_label_equals_teacher_oracle_rate": round(float(np.mean(ec.oracle_predict(X_adv) == y_adv)), 4),
        "independent_label_equals_teacher_oracle_rate": round(float(np.mean(y_ind_oracle == y_ind)), 4),
        "note": "Independent labels were authored in independent_data.py, which does not import or call teacher_oracle.",
    }

    dist = distribution_audit(X_tr, X_te, X_ind)
    patterns = {
        "train": activity_pattern_stats(X_tr),
        "test_clean": activity_pattern_stats(X_te),
        "independent": activity_pattern_stats(X_ind),
        "independent_category_unknown_or_multi": {
            "unseen_scene": round(float(np.mean([
                (int(r["activity_video"] == "1") + int(r["activity_game"] == "1") + int(r["activity_reading"] == "1")) != 1
                for r in rows_ind if r["category"] == "unseen_scene"
            ])), 4),
            "all": round(float(activity_pattern_stats(X_ind)["unknown_or_multi_rate"]), 4),
        },
    }

    # Row-level overlap (seeds differ, so rows should not duplicate; quantify).
    overlap = {
        "test_exact_duplicates_train_rounded2dp": rounded_duplicates(X_te, X_tr),
        "independent_exact_duplicates_train_rounded2dp": rounded_duplicates(X_ind, X_tr),
        "test_nearest_train_l2": nearest_neighbor_stats(X_te, X_tr),
        "independent_nearest_train_l2": nearest_neighbor_stats(X_ind, X_tr),
    }

    # Recompute model comparison gaps from comparison_report (single source of numbers).
    comp_path = EVAL_DIR / "comparison_report.json"
    comp = json.loads(comp_path.read_text(encoding="utf-8"))
    gaps = {}
    for mname in comp["splits"]["test_clean"]["models"]:
        same = comp["splits"]["test_clean"]["models"][mname]
        indm = comp["splits"]["independent_authored"]["models"][mname]
        gaps[mname] = {
            "test_clean_accuracy": same["accuracy"],
            "independent_accuracy": indm["accuracy"],
            "accuracy_gap": round(same["accuracy"] - indm["accuracy"], 4),
            "test_clean_macro_f1": same["macro_f1"],
            "independent_macro_f1": indm["macro_f1"],
            "macro_f1_gap": round(same["macro_f1"] - indm["macro_f1"], 4),
            "adversarial_accuracy": comp["splits"]["test_adversarial_edge"]["models"][mname]["accuracy"],
        }

    # Noise stress: original protocol vs same noise on independent authored labels.
    noisy_cols = [0, 1, 2, 4, 5, 6, 7, 8, 13]
    noise_results = {}
    rng = np.random.default_rng(777)
    arrays = ec.load_mlp_arrays()
    for sigma in (0.0, 0.05, 0.10, 0.15):
        Xn = X_ind.copy()
        if sigma > 0:
            noise = rng.normal(0.0, sigma, size=(len(Xn), len(noisy_cols)))
            Xn[:, noisy_cols] = np.clip(Xn[:, noisy_cols] + noise, 0.0, 1.0)
            Xn[Xn[:, 3] < 0.5, 2] = 0.0
        probs = ec.mlp_probs(Xn, arrays)
        pred, gprobs = ec.apply_safety_guard(Xn, probs)
        m = ec.compute_metrics(y_ind, pred, probs=gprobs, X=Xn)
        noise_results[f"sigma_{sigma:.2f}"] = {
            "accuracy": m["accuracy"],
            "macro_f1": m["macro_f1"],
            "unsafe_speak_rate": m["unsafe_speak_rate"],
            "n": m["n"],
        }
    orig_noise = json.loads((ec.ROOT / "noise_stress_report.json").read_text(encoding="utf-8"))
    orig_compact = {
        k: {"accuracy": v.get("accuracy"), "macro_f1": v.get("macro_f1"), "unsafe_speak_rate": v.get("unsafe_speak_rate")}
        for k, v in orig_noise.items()
    }

    audit = {
        "schema": "engawa-spontaneous-gate-leakage-audit-v1",
        "summary": {
            "shared_generator_functions": [
                "teacher_dataset.generate_sessions (train/val/test_clean; same regimes and ranges, seeds 101/202/303)",
                "teacher_dataset.teacher_oracle (labels for train/val/test_clean/test_audio_dropout and adversarial cases)",
                "teacher_dataset.generate_adversarial_edge_cases (handcrafted feature ranges targeting oracle rules; labels still from teacher_oracle)",
            ],
            "row_level_duplication": "none material (different RNG seeds); see overlap",
            "overestimation_evidence": {
                m: {"accuracy_gap": g["accuracy_gap"], "macro_f1_gap": g["macro_f1_gap"]}
                for m, g in gaps.items()
            },
            "interpretation": (
                "High same-generator scores (e.g. MLP test_clean 0.9750) measure interpolation on the teacher's own "
                "analytic distribution, not real-device performance. The independent authored set is also synthetic, "
                "but its scenarios and label rule were written separately; the gap is a leakage/optimism warning, not a "
                "real-world error estimate."
            ),
        },
        "label_identity": label_identity,
        "distribution": dist,
        "activity_patterns": patterns,
        "row_overlap": overlap,
        "model_generalization_gap": gaps,
        "noise_stress_audit": {
            "note": "Original noise_stress_report.json labels come from the un-noised oracle; independent noise applies the same feature perturbation but scores against authored labels.",
            "original_same_generator": orig_compact,
            "independent_authored": noise_results,
        },
        "adversarial_circularity": {
            "description": "600 adversarial cases are grouped into 6 handcrafted tags aligned with teacher_oracle branches; labels are generated by the same oracle. Perfect 1.0 accuracy on this split is circular.",
            "same_generator_by_tag": comp["splits"]["test_adversarial_edge"]["models"]["distilled_mlp_627p_guarded"].get("by_tag"),
            "independent_conflicting_emotion": comp["independent_per_category"]["conflicting_emotion"]["models"]["distilled_mlp_627p_guarded"]["accuracy"],
            "independent_foreshadow_payoff": comp["independent_per_category"]["foreshadow_payoff"]["models"]["distilled_mlp_627p_guarded"]["accuracy"],
            "independent_game_comeback_win": comp["independent_per_category"]["game_comeback_win"]["models"]["distilled_mlp_627p_guarded"]["accuracy"],
        },
        "runtime_seconds": round(time.time() - t0, 2),
    }
    OUT.write_text(json.dumps(audit, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    print(f"Wrote {OUT} in {audit['runtime_seconds']}s")
    print("label identity:", label_identity)
    print("mean abs SMD test vs train:", dist["mean_abs_smd_test_vs_train"],
          "independent vs train:", dist["mean_abs_smd_ind_vs_train"])
    print("inside range test:", dist["mean_inside_train_minmax_rate_test"],
          "ind:", dist["mean_inside_train_minmax_rate_ind"])
    print("nearest train L2 median test:", overlap["test_nearest_train_l2"]["median"],
          "ind:", overlap["independent_nearest_train_l2"]["median"])
    print("gaps:", {k: (v["accuracy_gap"], v["macro_f1_gap"]) for k, v in gaps.items()})
    print("independent noise:", noise_results)


if __name__ == "__main__":
    main()
