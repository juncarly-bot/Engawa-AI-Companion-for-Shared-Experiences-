"""Phase 8/9: cross-source OOD generalization of Stage-3 distilled small models
(train old314 -> test new186 and reverse; leave-one-genre-out on new186)."""
from __future__ import annotations
import json, sys
from pathlib import Path
import numpy as np
from sklearn.linear_model import LogisticRegression
from sklearn.tree import DecisionTreeClassifier
from sklearn.ensemble import GradientBoostingClassifier
from sklearn.neural_network import MLPClassifier
from sklearn.metrics import f1_score

HERE = Path(__file__).resolve().parent
STAGE3 = HERE.parents[0]
sys.path.insert(0, str(HERE))
from run_teacher_quality_distill import featurize, rule_pred, quant_int8  # noqa: E402

R = STAGE3 / "results"


def main():
    rows = [json.loads(l) for l in (STAGE3 / "gpu" / "outputs" / "stage3_teacher_labels_v2.jsonl").read_text(encoding="utf-8").splitlines() if l.strip()]
    valid = [r for r in rows if r.get("valid_json")]
    X = np.array([featurize(r["text"], r.get("kind") or "text") for r in valid], dtype=np.float64)
    is_old = np.array([str(r.get("source", "")).startswith("stage2") for r in valid])
    genre = np.array([str(r.get("source", "")).replace("stage3_dev_synthetic_", "") if not str(r.get("source", "")).startswith("stage2") else "old" for r in valid])
    tasks = {
        "reaction_non_silent": np.array([0 if r.get("reaction") in ("silent", "abstain") else 1 for r in valid], dtype=int),
        "remember_true": np.array([1 if r.get("remember") else 0 for r in valid], dtype=int),
    }
    out = {"n": len(valid), "n_old": int(is_old.sum()), "n_new": int((~is_old).sum()), "tasks": {}}
    factories = {
        "LogisticRegression": lambda: LogisticRegression(C=0.5, max_iter=2000, class_weight="balanced"),
        "DecisionTree": lambda: DecisionTreeClassifier(max_depth=4, class_weight="balanced", random_state=0),
        "GBDT": lambda: GradientBoostingClassifier(n_estimators=80, max_depth=2, learning_rate=0.05, random_state=0),
        "MLP": lambda: MLPClassifier(hidden_layer_sizes=(32,), alpha=1e-2, max_iter=800, random_state=0),
    }
    for task, y in tasks.items():
        t = {"rule_old_to_new": None, "rule_new_to_old": None, "models": {}}
        # rule baseline cross-source
        pred_all = np.array([rule_pred(r["text"]) for r in valid])
        t["rule_old_to_new"] = round(float(f1_score(y[~is_old], pred_all[~is_old], average="macro", zero_division=0)), 4)
        t["rule_new_to_old"] = round(float(f1_score(y[is_old], pred_all[is_old], average="macro", zero_division=0)), 4)
        # also majority baseline
        maj = np.full((~is_old).sum(), int(round(y[is_old].mean())))
        t["majority_old_to_new"] = round(float(f1_score(y[~is_old], maj, average="macro", zero_division=0)), 4)
        for name, factory in factories.items():
            res = {}
            for label, tr, te in [("old_to_new", is_old, ~is_old), ("new_to_old", ~is_old, is_old)]:
                m = factory(); m.fit(X[tr], y[tr])
                p = m.predict(X[te])
                res[label] = round(float(f1_score(y[te], p, average="macro", zero_division=0)), 4)
                res[label + "_acc"] = round(float(np.mean(p == y[te])), 4)
            # leave-one-genre-out on new186 (17 groups incl old? restrict to new genres)
            new_idx = np.where(~is_old)[0]
            gs = genre[new_idx]
            lgo = []
            for g in sorted(set(gs)):
                te_mask = np.zeros(len(valid), dtype=bool); te_mask[new_idx[gs == g]] = True
                if len(set(y[~te_mask])) < 2 or len(set(y[te_mask])) < 2: continue
                m = factory(); m.fit(X[~te_mask], y[~te_mask]); p = m.predict(X[te_mask])
                lgo.append((g, len(y[te_mask]), round(float(f1_score(y[te_mask], p, average="macro", zero_division=0)), 4)))
            res["leave_one_genre_out_macro_f1_mean"] = round(float(np.mean([x[2] for x in lgo])), 4) if lgo else None
            res["leave_one_genre_out"] = lgo
            t["models"][name] = res
        out["tasks"][task] = t
        print(task, {n: {k: v for k, v in mv.items() if k != "leave_one_genre_out"} for n, mv in t["models"].items()}, flush=True)
    (R / "ood_generalization_eval.json").write_text(json.dumps(out, ensure_ascii=False, indent=2), encoding="utf-8")
    print(json.dumps(out, ensure_ascii=False, indent=1)[:3000])


if __name__ == "__main__":
    main()
