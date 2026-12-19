#!/usr/bin/env python3
"""Extend phase14/hybrid_parity_vectors.json with targeted rule-coverage vectors.

The original 48 sampled vectors only exercised 'base' and 'quiet_suppress'. This script keeps those
vectors unchanged and appends deterministic examples of 'narrative_preserve' and
'ambivalent_downgrade' (including guard-triggered base cases) computed by the frozen Python reference
for the Java parity test. It never changes tuned parameters or any reported metrics.
"""
from __future__ import annotations

import json
import pathlib

import numpy as np

import phase14_policy_lib as lib

HERE = pathlib.Path(__file__).resolve().parent
PARITY = HERE.parents[1] / "app" / "src" / "test" / "resources" / "phase14" / "hybrid_parity_vectors.json"
PARAMS = lib.HybridParams(**json.loads(PARITY.read_text(encoding="utf-8"))["params"])
SOURCES = [
    ("final", HERE / "data" / "final_eval.csv"),
    ("tuning", HERE / "data" / "tuning_eval.csv"),
    ("locked", lib.SG / "evaluation" / "independent_eval.csv"),
]


def add_vectors(tag, X, rows, base, hyb, rules, added, per_rule_target, seen, vectors):
    for i, rule in enumerate(rules):
        if rule not in added or added[rule] >= per_rule_target:
            continue
        key = tuple(round(float(v), 6) for v in X[i])
        if key in seen:
            continue
        # balance SILENT vs IGNORE for ambivalent_downgrade
        if rule == "ambivalent_downgrade":
            has_silent = any(v["rule"] == rule and v["hybrid_pred"] == lib.SILENT for v in vectors)
            has_ignore = any(v["rule"] == rule and v["hybrid_pred"] == lib.IGNORE for v in vectors)
            if (int(hyb[i]) == lib.SILENT and has_silent) or (int(hyb[i]) == lib.IGNORE and has_ignore):
                continue
        seen.add(key)
        vectors.append({
            "case_id": f"targeted-{tag}-{i}",
            "scenario": rows[i].get("scenario", "targeted"),
            "x": [round(float(v), 6) for v in X[i]],
            "base_pred": int(base[i]),
            "hybrid_pred": int(hyb[i]),
            "rule": rule,
        })
        added[rule] += 1


def main():
    doc = json.loads(PARITY.read_text(encoding="utf-8"))
    params = lib.HybridParams(**doc["params"])
    assert params == PARAMS
    vectors = [v for v in doc["vectors"] if not v["case_id"].startswith("targeted-")]
    seen = {tuple(round(x, 6) for x in v["x"]) for v in vectors}

    wanted_rules = ["narrative_preserve", "ambivalent_downgrade"]
    per_rule_target = 6
    added = {r: 0 for r in wanted_rules}
    for tag, path in SOURCES:
        X, y, rows, imp, quiet = lib.load_dataset(path)
        base = lib.base_predictions(X)["distilled_mlp_guarded"][0]
        hyb, rules = lib.apply_hybrid(X, base, params)
        add_vectors(tag, X, rows, base, hyb, rules, added, per_rule_target, seen, vectors)
        if all(added[r] >= per_rule_target for r in wanted_rules):
            break
    # Teacher final seed (7201) is part of the final evaluation set only; it is used here solely to
    # select extra parity fixtures for the already-frozen parameters.
    if any(added[r] < per_rule_target for r in wanted_rules):
        Xt, yt, rt, impt, qt = lib.teacher_slice([7201])
        bt = lib.base_predictions(Xt)["distilled_mlp_guarded"][0]
        ht, rult = lib.apply_hybrid(Xt, bt, params)
        add_vectors("teacher7201", Xt, rt, bt, ht, rult, added, per_rule_target, seen, vectors)
    doc["vectors"] = vectors
    PARITY.write_text(json.dumps(doc, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    from collections import Counter
    print("vectors:", len(vectors), dict(Counter((v["rule"], v["base_pred"], v["hybrid_pred"]) for v in vectors)))
    print("added:", added)


if __name__ == "__main__":
    import sys
    sys.path.insert(0, str(HERE))
    main()
