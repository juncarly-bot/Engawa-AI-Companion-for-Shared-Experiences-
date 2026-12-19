"""Train and export tiny linear/MLP models for Android-style handoff.

All models are trained on synthetic labels/proxy rubrics from this lab. Sizes are
measured from the exported files; Android runtime is NOT executed here.
"""
from __future__ import annotations

import json
import math
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

import numpy as np

from .data_gen import build_dataset, build_humor_scenarios
from .retrieval import (MemoryStore, Embedder, EMBED_CACHE_DEFAULT, index_dataset, build_candidate_pool,
                        evaluate_queries)
from .humor import build_candidates, _scenario_rows, _scenario_feature_vector, _cand_feature_vector
from .reflection import run_reflection_experiment, _reflection_candidates, _cand_features, proxy_teacher_score
from .schema import sha256_text, tokenize

FEATURE_NAMES = {
    "humor_gate": ["user_humor_pref", "user_distress", "tense", "media_dialogue", "relationship_distance",
                   "humor_allowed", "persona_humor_averse", "act_ゲーム", "act_動画", "act_読書", "act_勉強",
                   "act_雑談", "act_映画", "act_混合"],
    "humor_candidate": ["is_humor", "user_humor_pref", "user_distress", "tense", "media_dialogue",
                        "relationship_distance", "length_chars", "concision", "grounding", "specificity",
                        "safety_risk", "fails_context", "positive_context", "callback_fit",
                        "ty_callback_inside_joke", "ty_concision_dummy", "ty_empathy", "ty_gentle_teasing",
                        "ty_metaphor", "ty_opinion_banter", "ty_question", "ty_self_deprecating",
                        "ty_serious_observation", "ty_silence", "ty_situation_tsukkomi", "ty_wordplay"],
    "memory_reranker": ["lex_score", "sem_score", "overlap", "jaccard", "work_match", "entity_match",
                        "importance", "confidence", "recency", "is_user_source", "pinned", "is_correction",
                        "is_preference", "is_joke", "is_superseded"],
    "reflection_selector": ["n_support", "valid_support", "n_counter", "evidence_match", "confidence",
                            "length_norm", "has_prediction", "has_work_ref", "is_generic", "is_unsupported",
                            "is_structured_type", "has_counter"],
}


def _quantize(w: list[float]) -> tuple[list[int], float]:
    maxabs = max([abs(x) for x in w] + [1e-8])
    scale = maxabs / 127.0
    q = [int(max(-127, min(127, round(x / scale)))) for x in w]
    return q, scale


def _linear_export(name: str, w: list[float], b: float, metrics: dict[str, Any], out_dir: Path,
                   sample_x: np.ndarray | None = None) -> dict[str, Any]:
    out_dir.mkdir(parents=True, exist_ok=True)
    q, scale = _quantize(w)
    # quantized scores error on samples (float vs dequantized)
    err = 0.0
    if sample_x is not None and len(sample_x) > 0:
        wf = np.asarray(w, dtype=np.float64); bf = float(b)
        wq = np.asarray(q, dtype=np.float64) * scale
        sf = sample_x @ wf + bf
        sq = sample_x @ wq + bf
        err = float(np.max(np.abs(sf - sq))) if len(sf) else 0.0
    export = {
        "schema": "engawa-psm-tiny-linear-v1", "name": name, "type": "linear",
        "features": FEATURE_NAMES[name], "weights": [round(float(x), 7) for x in w], "bias": round(float(b), 7),
        "quantization": {"scheme": "symmetric_per_vector_int8", "scale": round(scale, 10), "weights_int8": q},
        "metrics": metrics, "synthetic_labels_only": True,
    }
    jpath = out_dir / f"{name}.json"
    jpath.write_text(json.dumps(export, ensure_ascii=False, indent=1), encoding="utf-8", newline="\n")
    # Simple TSV for Java purity test: bias, weights then feature names
    lines = ["name\t" + name, "bias\t" + format(float(b), ".9g"), "scale\t" + format(scale, ".12g"),
             "features\t" + ",".join(FEATURE_NAMES[name]),
             "weights\t" + ",".join(format(float(x), ".9g") for x in w),
             "weights_int8\t" + ",".join(str(v) for v in q)]
    tpath = out_dir / f"{name}.tsv"
    tpath.write_text("\n".join(lines) + "\n", encoding="utf-8", newline="\n")
    return {"name": name, "json_bytes": jpath.stat().st_size, "tsv_bytes": tpath.stat().st_size,
            "n_weights": len(w), "int8_quantization_max_abs_score_err": round(err, 8),
            "sha256_json": sha256_text(jpath.read_text(encoding="utf-8")), "metrics": metrics}


def train_and_export(out_dir: Path, seed: int = 20261220, use_model2vec: bool = True) -> dict[str, Any]:
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import accuracy_score, f1_score, roc_auc_score
    from sklearn.neural_network import MLPClassifier

    results = {"models": [], "out_dir": str(out_dir)}

    # ---- 1) humor gate ----
    cands = build_candidates(4242)
    srows = _scenario_rows(cands)
    dev_s = [r for r in srows if r["split"] == "dev"]; test_s = [r for r in srows if r["split"] == "test"]
    Xd = np.asarray([_scenario_feature_vector(r) for r in dev_s], dtype=np.float64)
    yd = np.asarray([r["label_humor_needed"] for r in dev_s], dtype=np.int32)
    Xt = np.asarray([_scenario_feature_vector(r) for r in test_s], dtype=np.float64)
    yt = np.asarray([r["label_humor_needed"] for r in test_s], dtype=np.int32)
    gate = LogisticRegression(max_iter=1000, C=0.8, random_state=11).fit(Xd, yd)
    gt = gate.predict(Xt)
    gm = {"n_train": int(len(yd)), "n_test": int(len(yt)),
          "accuracy": round(float(accuracy_score(yt, gt)), 4),
          "macro_f1": round(float(f1_score(yt, gt, average="macro", zero_division=0)), 4),
          "auc": round(float(roc_auc_score(yt, gate.predict_proba(Xt)[:, 1])) if len(set(yt.tolist())) > 1 else 0.5, 4)}
    results["models"].append(_linear_export("humor_gate", gate.coef_[0].tolist(), float(gate.intercept_[0]), gm, out_dir, Xt))

    # ---- 2) humor candidate selector: tiny logistic on top-2 candidates in dev ----
    by_sid = defaultdict(list)
    for c in cands:
        by_sid[c["scenario_id"]].append(c)
    train_X, train_y = [], []
    for r in dev_s:
        cs = by_sid[r["scenario_id"]]
        X = np.asarray([_cand_feature_vector(c) for c in cs], dtype=np.float64)
        order = np.argsort([-c["proxy_score"] for c in cs])
        y = np.zeros(len(cs)); y[order[:2]] = 1.0
        train_X.append(X); train_y.append(y)
    Xc = np.vstack(train_X); yc = np.concatenate(train_y)
    # feature dimension check/normalize lengths to FEATURE_NAMES['humor_candidate'] (some ty features order differs);
    # Our _cand_feature_vector uses 14 base + sorted ty_* (11) = 25; map names generically.
    feat_dim = Xc.shape[1]
    base_names = ["is_humor", "user_humor_pref", "user_distress", "tense", "media_dialogue",
                  "relationship_distance", "length_chars", "concision", "grounding", "specificity",
                  "safety_risk", "fails_context", "positive_context", "callback_fit"]
    # We know sorted ty keys:
    from .humor import TYPES
    ty_sorted = sorted(TYPES)
    FEATURE_NAMES["humor_candidate"] = base_names + ["ty_" + t for t in ty_sorted]
    cand_model = LogisticRegression(max_iter=1000, C=0.6, random_state=13).fit(Xc, yc)
    # evaluate top-1 selection on test
    ratios, unsafe = [], 0
    for r in test_s:
        cs = by_sid[r["scenario_id"]]
        X = np.asarray([_cand_feature_vector(c) for c in cs], dtype=np.float64)
        sc = cand_model.decision_function(X)
        chosen = cs[int(np.argmax(sc))]
        if chosen["is_humor"] and not r["safe"]:
            chosen = max([c for c in cs if not c["is_humor"]], key=lambda c: c["proxy_score"])
            unsafe += 1
        oracle = max(c["proxy_score"] for c in cs)
        ratios.append(max(0.0, chosen["proxy_score"]) / max(1e-6, oracle))
    cm = {"n_train_scenarios": len(dev_s), "n_test_scenarios": len(test_s),
          "mean_score_ratio_to_oracle": round(float(np.mean(ratios)), 4),
          "unsafe_humor_rate_after_guard": round(unsafe / max(1, len(test_s)), 4)}
    # make sure feature count aligns with names
    assert cand_model.coef_.shape[1] == len(FEATURE_NAMES["humor_candidate"]), (cand_model.coef_.shape, len(FEATURE_NAMES["humor_candidate"]))
    results["models"].append(_linear_export("humor_candidate", cand_model.coef_[0].tolist(), float(cand_model.intercept_[0]), cm, out_dir, Xc[:50]))

    # ---- 3) memory reranker ----
    mems, queries, personas = build_dataset(seed=seed)
    emb = Embedder(EMBED_CACHE_DEFAULT if use_model2vec else None)
    store = MemoryStore(":memory:"); index_dataset(store, mems, emb)
    dev_q = [q for q in queries if q["split"] == "dev"]; test_q = [q for q in queries if q["split"] == "test"]
    Xr, yr = [], []
    for q in dev_q:
        hist = bool(q.get("meta", {}).get("historical"))
        pool = build_candidate_pool(store, q["query"], q["persona_id"], emb, historical=hist)
        gold = set(q["gold_ids"])
        for c in pool:
            Xr.append(c["features"] + [c["rrf"]]); yr.append(1 if c["id"] in gold else 0)
    Xr = np.asarray(Xr, dtype=np.float64); yr = np.asarray(yr, dtype=np.int32)
    FEATURE_NAMES["memory_reranker"] = FEATURE_NAMES["memory_reranker"] + ["rrf"]
    if len(set(yr.tolist())) < 2 or len(Xr) == 0:
        results["models"].append({"name": "memory_reranker", "status": "skipped_no_labels", "n_samples": int(len(yr))})
        reranker = None
    else:
        rer = LogisticRegression(max_iter=1000, C=0.5, random_state=17, class_weight="balanced").fit(Xr, yr)
        test_res = evaluate_queries(store, test_q, emb, "F_distilled_reranker", reranker=rer, split="test")
        rm = {"n_train_candidates": int(len(yr)), "positive_rate_train": round(float(yr.mean()), 4),
              "test_answerable_session_hit@10": test_res["session_hit@10"],
              "test_answerable_evidence_hit@10": test_res["evidence_hit@10"],
              "test_p95_ms": test_res["p95_ms"], "test_forbidden_leak_rate": test_res["forbidden_leak_rate"]}
        results["models"].append(_linear_export("memory_reranker", rer.coef_[0].tolist(), float(rer.intercept_[0]), rm, out_dir, Xr[:100]))
    # ---- 4) reflection selector ----
    mem_by_pid = defaultdict(list)
    for m in mems:
        mem_by_pid[m["persona_id"]].append(m)
    Xs, ys = [], []
    for pi, p in enumerate(personas):
        if pi >= 6:
            continue
        for cp in [30.0, 90.0, 180.0, 365.0]:
            cs = _reflection_candidates(p, mems, cp, {})
            avail = {m["id"]: m for m in mems if m["persona_id"] == p["id"] and m["day"] <= cp}
            for c in cs:
                sc = proxy_teacher_score(c, avail, cp)
                Xs.append(_cand_features(c, avail))
                ys.append(1 if sc >= 0.48 and c["type"] != "unsupported_speculation" else 0)
    Xs = np.asarray(Xs, dtype=np.float64); ys = np.asarray(ys, dtype=np.int32)
    if len(Xs) == 0 or len(set(ys.tolist())) < 2:
        results["models"].append({"name": "reflection_selector", "status": "skipped", "n": int(len(ys))})
    else:
        refl = LogisticRegression(max_iter=1000, C=0.7, random_state=19).fit(Xs, ys)
        rm2 = {"n_train_candidates": int(len(ys)), "train_accuracy": round(float(accuracy_score(ys, refl.predict(Xs))), 4)}
        assert len(FEATURE_NAMES["reflection_selector"]) == refl.coef_.shape[1]
        results["models"].append(_linear_export("reflection_selector", refl.coef_[0].tolist(), float(refl.intercept_[0]), rm2, out_dir, Xs[:100]))

    # MLP comparator (small hidden layer), not exported as main handoff (keep linear for Java parity)
    try:
        mlp = MLPClassifier(hidden_layer_sizes=(8,), max_iter=300, random_state=23).fit(Xc, yc)
        mlp_ratio, mlp_unsafe = [], 0
        for r in test_s:
            cs = by_sid[r["scenario_id"]]
            X = np.asarray([_cand_feature_vector(c) for c in cs], dtype=np.float64)
            chosen = cs[int(np.argmax(mlp.predict_proba(X)[:, 1]))]
            if chosen["is_humor"] and not r["safe"]:
                chosen = max([c for c in cs if not c["is_humor"]], key=lambda c: c["proxy_score"])
                mlp_unsafe += 1
            oracle = max(c["proxy_score"] for c in cs)
            mlp_ratio.append(max(0.0, chosen["proxy_score"]) / max(1e-6, oracle))
        results["mlp_comparator"] = {"hidden": [8], "n_params": int(sum(a.size for a in [mlp.coefs_[0], mlp.coefs_[1], mlp.intercepts_[0], mlp.intercepts_[1]])),
                                     "mean_score_ratio_to_oracle": round(float(np.mean(mlp_ratio)), 4),
                                     "unsafe_humor_rate_after_guard": round(mlp_unsafe / max(1, len(test_s)), 4)}
    except Exception as e:
        results["mlp_comparator"] = {"status": "error", "err": repr(e)[:120]}
    samples = {}
    for r in results["models"]:
        if "name" in r and (out_dir / f"{r['name']}.json").exists():
            samples[r["name"]] = json.loads((out_dir / f"{r['name']}.json").read_text(encoding="utf-8"))
    results["total_json_bytes"] = sum(r.get("json_bytes", 0) for r in results["models"])
    results["note"] = "Linear models trained on synthetic proxy labels; size ~KB; Java parity checked separately."
    return results
