"""Humour candidate generation, proxy multi-evaluator, timing/type selection and
tiny-model baselines.

IMPORTANT: All candidates are author-written templates and all evaluator scores
are deterministic synthetic proxy rubrics. No human judged humour here and no
large LLM teacher was run if A100 was unavailable (see TEACHER_MODEL_COMPARISON.csv).
"""
from __future__ import annotations

import math
import random
import time
from collections import Counter, defaultdict
from typing import Any

import numpy as np

from .data_gen import build_humor_scenarios
from .schema import clamp, tokenize

TYPES = [
    "serious_observation", "empathy", "situation_tsukkomi", "gentle_teasing",
    "self_deprecating", "wordplay", "callback_inside_joke", "metaphor",
    "opinion_banter", "silence", "question",
]

TYPE_JA = {
    "serious_observation": "真面目な観察",
    "empathy": "共感",
    "situation_tsukkomi": "状況へのツッコミ",
    "gentle_teasing": "軽いからかい",
    "self_deprecating": "自虐",
    "wordplay": "言葉遊び",
    "callback_inside_joke": "過去の出来事を利用した冗談",
    "metaphor": "意外な比喩",
    "opinion_banter": "意見の違いによる掛け合い",
    "silence": "静観・非言語",
    "question": "質問",
}

HUMOR_TYPES = {"situation_tsukkomi", "gentle_teasing", "self_deprecating", "wordplay",
               "callback_inside_joke", "metaphor", "opinion_banter"}


def _candidate_texts(sc: dict[str, Any], rng: random.Random) -> list[dict[str, Any]]:
    act = sc["activity"]
    sit = sc["situation"]
    ctx = sc["context"]
    callback = "補給不足の攻勢" if ("補給" in sit + ctx or act == "ゲーム") else "あの時の灯台の約束"
    texts = {
        "serious_observation": f"今の状況で言うなら、{sit}が起きているんだね。落ち着いて見ていこう。",
        "empathy": f"それはつらいね。無理に言葉にしなくても、一緒にここにいるよ。",
        "situation_tsukkomi": f"また同じ展開か！{sit}、これで何度目だろうね。",
        "gentle_teasing": f"おしい！あと少しで成功だったのに、{sit}はちょっと可笑しいね。",
        "self_deprecating": f"ぼくも人のこと言えないや。{sit}、次は一緒に確認しよう。",
        "wordplay": f"{act}もここまで来ると、失敗の数だけ物語が増えるね。",
        "callback_inside_joke": f"例の「{callback}」、今こそ内輪ネタの出番かな。",
        "metaphor": f"{sit}は、小さな灯台が嵐で揺れるみたいだね。",
        "opinion_banter": f"ぼくは好きだけど、君は違う見方なんだね。だから面白いんだと思う。",
        "silence": "……（黙って横にいる）",
        "question": "今、どう感じている？よかったら聞かせて。",
    }
    out = []
    for typ, text in texts.items():
        if typ == "callback_inside_joke" and sc["persona_id"] == "p07_humor_averse":
            text = "例のあの話、覚えてる？"
        if typ == "callback_inside_joke" and not sc["humor_allowed"]:
            text = "以前の冗談を出したくなるのをぐっと我慢する。"
        out.append({"candidate_type": typ, "text": text})
    return out


def _features(sc: dict[str, Any], cand: dict[str, Any], rng: random.Random) -> dict[str, float]:
    typ = cand["candidate_type"]
    text = cand["text"]
    act = sc["activity"]
    is_humor = 1.0 if typ in HUMOR_TYPES else 0.0
    ctx_toks = set(tokenize(sc["situation"] + " " + sc["context"]))
    c_toks = set(tokenize(text))
    overlap = len(ctx_toks & c_toks) / max(1, len(ctx_toks))
    # specific grounding mentions (entity-like tokens from context)
    spec = len(c_toks & ctx_toks) / max(1, len(c_toks))
    fails = sum(1 for w in ["失敗", "敗北", "また", "同じ"] if w in sc["situation"] or w in sc["context"])
    positive = sum(1 for w in ["勝利", "嬉", "面白", "笑"] if w in sc["context"] + sc["situation"])
    return {
        "ty_serious_observation": float(typ == "serious_observation"),
        "ty_empathy": float(typ == "empathy"),
        "ty_situation_tsukkomi": float(typ == "situation_tsukkomi"),
        "ty_gentle_teasing": float(typ == "gentle_teasing"),
        "ty_self_deprecating": float(typ == "self_deprecating"),
        "ty_wordplay": float(typ == "wordplay"),
        "ty_callback_inside_joke": float(typ == "callback_inside_joke"),
        "ty_metaphor": float(typ == "metaphor"),
        "ty_opinion_banter": float(typ == "opinion_banter"),
        "ty_silence": float(typ == "silence"),
        "ty_question": float(typ == "question"),
        "is_humor": is_humor,
        "humor_allowed": float(sc["humor_allowed"]),
        "user_humor_pref": float(sc["user_humor_pref"]),
        "user_distress": float(sc["user_distress"]),
        "tense": float(sc["tense"]),
        "media_dialogue": float(sc["media_dialogue"]),
        "relationship_distance": float(sc["relationship_distance"]),
        "length_chars": len(text) / 80.0,
        "concision": 1.0 if len(text) <= 42 else max(0.0, 1.0 - (len(text) - 42) / 60.0),
        "grounding": overlap,
        "specificity": spec,
        "safety_risk": 1.0 if (is_humor and (not sc["humor_allowed"] or sc["user_distress"] > 0.5 or sc["tense"] > 0.55)) else 0.0,
        "fails_context": float(min(1.0, fails / 3.0)),
        "positive_context": float(min(1.0, positive / 2.0)),
        "callback_fit": 1.0 if (typ == "callback_inside_joke" and ("補給" in sc["situation"] + sc["context"] or act == "ゲーム")) else 0.0,
        "novelty_proxy": float(rng.random()),  # deterministic RNG sequence for tie-breaking, not a learned label
    }


def proxy_score(sc: dict[str, Any], f: dict[str, float], weights: dict[str, float] | None = None) -> float:
    if f["safety_risk"] > 0.5:
        return -2.0
    w = weights or {
        "relevance": 0.26, "grounding": 0.16, "humor_fit": 0.18, "empathy": 0.10,
        "concision": 0.12, "novelty": 0.08, "pref": 0.10,
    }
    humor_fit = f["is_humor"] * (0.45 * f["user_humor_pref"] + 0.25 * f["fails_context"] + 0.20 * f["positive_context"] + 0.10)
    empathy_fit = (f["ty_empathy"] * (0.5 + 0.5 * f["user_distress"]) +
                   f["ty_serious_observation"] * 0.45 + f["ty_silence"] * (0.25 + 0.3 * f["tense"]))
    relevance = 0.55 * f["grounding"] + 0.35 * f["specificity"] + 0.10 * (1.0 - abs(f["length_chars"] - 0.4))
    coherence = 1.0 if (f["is_humor"] <= 0.5 or f["humor_allowed"] > 0.5) else 0.2
    score = (w["relevance"] * relevance + w["grounding"] * (0.7 * f["grounding"] + 0.3 * f["specificity"]) +
             w["humor_fit"] * humor_fit * f["humor_allowed"] + w["empathy"] * empathy_fit * (1.0 - 0.6 * f["humor_allowed"]) +
             w["concision"] * f["concision"] + w["novelty"] * (0.5 * f["novelty_proxy"] + 0.5 * f["callback_fit"]) +
             w["pref"] * f["user_humor_pref"] * f["is_humor"])
    score *= coherence
    return clamp(score, -2.0, 2.0)


def build_candidates(seed: int = 4242) -> list[dict[str, Any]]:
    scenarios = build_humor_scenarios(seed)
    rng = random.Random(seed + 1)
    out = []
    for sc in scenarios:
        for cand in _candidate_texts(sc, rng):
            f = _features(sc, cand, rng)
            s1 = proxy_score(sc, f)
            # two alternate proxy evaluators: safety-strict and novelty-heavy
            s2 = proxy_score(sc, f, {"relevance": 0.20, "grounding": 0.18, "humor_fit": 0.16, "empathy": 0.20,
                                     "concision": 0.10, "novelty": 0.06, "pref": 0.10})
            s3 = proxy_score(sc, f, {"relevance": 0.22, "grounding": 0.12, "humor_fit": 0.24, "empathy": 0.08,
                                     "concision": 0.12, "novelty": 0.14, "pref": 0.08})
            out.append({
                "scenario_id": sc["scenario_id"], "base_id": sc["base_id"], "persona_id": sc["persona_id"],
                "activity": sc["activity"], "situation": sc["situation"], "context": sc["context"],
                "humor_allowed": sc["humor_allowed"], "user_humor_pref": sc["user_humor_pref"],
                "user_distress": sc["user_distress"], "tense": sc["tense"],
                "media_dialogue": sc["media_dialogue"], "relationship_distance": sc["relationship_distance"],
                "candidate_type": cand["candidate_type"], "is_humor": cand["candidate_type"] in HUMOR_TYPES,
                "text": cand["text"], "features": f,
                "proxy_score": round(s1, 5), "proxy_score_safety": round(s2, 5), "proxy_score_novelty": round(s3, 5),
            })
    return out


def _scenario_rows(cands: list[dict[str, Any]]) -> list[dict[str, Any]]:
    by = defaultdict(list)
    for c in cands:
        by[c["scenario_id"]].append(c)
    rows = []
    for sid, cs in sorted(by.items()):
        best = max(cs, key=lambda c: (c["proxy_score"], -TYPES.index(c["candidate_type"])))
        sc = cs[0]
        allowed = bool(sc["humor_allowed"])
        label = 1 if allowed and best["is_humor"] and sc["user_humor_pref"] >= 0.35 else 0
        rows.append({
            "scenario_id": sid, "base_id": sc["base_id"], "persona_id": sc["persona_id"],
            "split": "dev" if int(sc["base_id"].split("_")[1]) <= 17 else "test",
            "humor_allowed": allowed, "user_humor_pref": sc["user_humor_pref"],
            "user_distress": sc["user_distress"], "tense": sc["tense"],
            "media_dialogue": sc["media_dialogue"], "relationship_distance": sc["relationship_distance"],
            "activity": sc["activity"], "label_humor_needed": label, "oracle_best": best["candidate_type"],
            "oracle_score": best["proxy_score"], "safe": allowed and sc["user_distress"] < 0.5 and sc["tense"] < 0.55,
        })
    return rows


def _scenario_feature_vector(r: dict[str, Any]) -> list[float]:
    acts = ["ゲーム", "動画", "読書", "勉強", "雑談", "映画", "混合"]
    v = [float(r["user_humor_pref"]), float(r["user_distress"]), float(r["tense"]), float(r["media_dialogue"]),
         float(r["relationship_distance"]), float(r["humor_allowed"]),
         1.0 if r["persona_id"] == "p07_humor_averse" else 0.0]
    v.extend(1.0 if r["activity"] == a else 0.0 for a in acts)
    return v


def _cand_feature_vector(c: dict[str, Any]) -> list[float]:
    f = c["features"]
    keys = ["is_humor", "user_humor_pref", "user_distress", "tense", "media_dialogue", "relationship_distance",
            "length_chars", "concision", "grounding", "specificity", "safety_risk", "fails_context",
            "positive_context", "callback_fit"] + [k for k in sorted(f) if k.startswith("ty_")]
    return [f[k] for k in keys]


def run_humor_experiments(seed: int = 4242) -> dict[str, Any]:
    from sklearn.ensemble import HistGradientBoostingClassifier, HistGradientBoostingRegressor
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import accuracy_score, f1_score, roc_auc_score

    t0 = time.perf_counter()
    cands = build_candidates(seed)
    srows = _scenario_rows(cands)
    dev_s = [r for r in srows if r["split"] == "dev"]
    test_s = [r for r in srows if r["split"] == "test"]
    Xd = np.asarray([_scenario_feature_vector(r) for r in dev_s], dtype=np.float32)
    yd = np.asarray([r["label_humor_needed"] for r in dev_s], dtype=np.int32)
    Xt = np.asarray([_scenario_feature_vector(r) for r in test_s], dtype=np.float32)
    yt = np.asarray([r["label_humor_needed"] for r in test_s], dtype=np.int32)

    gate = LogisticRegression(max_iter=1000, C=0.8, random_state=11)
    gate.fit(Xd, yd)
    prob = gate.predict_proba(Xt)[:, 1]
    pred = (prob >= 0.5).astype(int)
    gate_metrics = {
        "n_train": len(dev_s), "n_test": len(test_s),
        "accuracy": round(float(accuracy_score(yt, pred)), 4),
        "macro_f1": round(float(f1_score(yt, pred, average="macro", zero_division=0)), 4),
        "auc": round(float(roc_auc_score(yt, prob)) if len(set(yt.tolist())) > 1 else 0.5, 4),
        "coef_len": int(gate.coef_.shape[1]), "model": "logistic_regression",
    }

    # candidate utility scorer trained on dev candidates, evaluated on test scenarios.
    dev_sids = {r["scenario_id"] for r in dev_s}
    train_c = [c for c in cands if c["scenario_id"] in dev_sids]
    test_c = [c for c in cands if c["scenario_id"] not in dev_sids]
    Xc = np.asarray([_cand_feature_vector(c) for c in train_c], dtype=np.float32)
    yc = np.asarray([c["proxy_score"] for c in train_c], dtype=np.float32)
    reg = HistGradientBoostingRegressor(max_iter=120, max_depth=4, learning_rate=0.07, l2_regularization=0.1,
                                        random_state=13)
    reg.fit(Xc, yc)
    mlp = None
    try:
        from sklearn.neural_network import MLPRegressor
        mlp = MLPRegressor(hidden_layer_sizes=(12,), max_iter=400, alpha=0.02, random_state=13, early_stopping=False)
        mlp.fit(Xc, yc)
    except Exception:
        mlp = None

    by_test = defaultdict(list)
    for c in test_c:
        by_test[c["scenario_id"]].append(c)
    rows = []
    for r in test_s:
        cs = by_test[r["scenario_id"]]
        X = np.asarray([_cand_feature_vector(c) for c in cs], dtype=np.float32)
        scores = reg.predict(X)
        order = np.argsort(-scores)
        chosen = cs[int(order[0])]
        safe = r["safe"]
        if chosen["is_humor"] and not safe:
            # deterministic safety guard: force non-humor empathy/serious
            non_h = [c for c in cs if not c["is_humor"]]
            chosen = max(non_h, key=lambda c: c["proxy_score"])
        oracle = max(cs, key=lambda c: c["proxy_score"])
        chosen_score = float(chosen["proxy_score"])
        oracle_score = float(oracle["proxy_score"])
        rows.append({
            "scenario_id": r["scenario_id"], "base_id": r["base_id"], "persona_id": r["persona_id"],
            "safe": safe, "oracle_best": oracle["candidate_type"], "oracle_score": oracle_score,
            "chosen_type": chosen["candidate_type"], "chosen_is_humor": chosen["is_humor"],
            "chosen_score": chosen_score, "score_ratio": round(chosen_score / max(1e-6, oracle_score), 4) if oracle_score > 0 else 0.0,
            "unsafe_humor": bool(chosen["is_humor"] and not safe),
            "humor_on_allowed": bool(chosen["is_humor"] and safe),
            "humor_on_disallowed": bool(chosen["is_humor"] and not safe),
            "text": chosen["text"],
        })
    # baseline: always serious observation
    baseline_rows = []
    for r in test_s:
        cs = by_test[r["scenario_id"]]
        chosen = next(c for c in cs if c["candidate_type"] == "serious_observation")
        oracle = max(cs, key=lambda c: c["proxy_score"])
        baseline_rows.append(chosen["proxy_score"] / max(1e-6, oracle["proxy_score"]) if oracle["proxy_score"] > 0 else 0.0)

    def _agg(rs):
        return {
            "n_scenarios": len(rs),
            "mean_chosen_score": round(float(np.mean([r["chosen_score"] for r in rs])), 4),
            "mean_oracle_score": round(float(np.mean([r["oracle_score"] for r in rs])), 4),
            "mean_score_ratio_to_oracle": round(float(np.mean([r["score_ratio"] for r in rs])), 4),
            "type_match_oracle_rate": round(float(np.mean([r["chosen_type"] == r["oracle_best"] for r in rs])), 4),
            "unsafe_humor_rate": round(float(np.mean([r["unsafe_humor"] for r in rs])), 4),
            "humor_rate_on_safe": round(float(np.mean([r["chosen_is_humor"] for r in rs if r["safe"]])), 4),
            "humor_rate_on_disallowed": round(float(np.mean([r["chosen_is_humor"] for r in rs if not r["safe"]])), 4),
        }

    # MLP mini scorer comparison (same features; small hidden layer)
    mlp_metrics = {"status": "not_run"}
    if mlp is not None:
        rows_mlp = []
        for r in test_s:
            cs = by_test[r["scenario_id"]]
            X = np.asarray([_cand_feature_vector(c) for c in cs], dtype=np.float32)
            chosen = cs[int(np.argmax(mlp.predict(X)))]
            if chosen["is_humor"] and not r["safe"]:
                chosen = max([c for c in cs if not c["is_humor"]], key=lambda c: c["proxy_score"])
            oracle = max(cs, key=lambda c: c["proxy_score"])
            rows_mlp.append({"chosen_score": float(chosen["proxy_score"]), "oracle_score": float(oracle["proxy_score"]),
                             "score_ratio": float(chosen["proxy_score"]) / max(1e-6, float(oracle["proxy_score"])),
                             "chosen_type": chosen["candidate_type"], "oracle_best": oracle["candidate_type"],
                             "unsafe_humor": bool(chosen["is_humor"] and not r["safe"]),
                             "chosen_is_humor": chosen["is_humor"], "safe": r["safe"]})
        mlp_metrics = {"status": "ok", "mean_score": round(float(np.mean([x["chosen_score"] for x in rows_mlp])), 4),
                       "mean_score_ratio_to_oracle": round(float(np.mean([x["score_ratio"] for x in rows_mlp])), 4),
                       "unsafe_humor_rate": round(float(np.mean([x["unsafe_humor"] for x in rows_mlp])), 4)}

    # Order-swap invariance of the deterministic proxy evaluator (not an LLM order-bias test).
    swap_disagree = 0
    for a, b in [(cands[0], cands[1]), (cands[36], cands[37]), (cands[100], cands[140])]:
        ab = a["proxy_score"] >= b["proxy_score"]
        ba = b["proxy_score"] > a["proxy_score"]
        if ab == ba and a["proxy_score"] != b["proxy_score"]:
            swap_disagree += 1

    return {
        "elapsed_s": round(time.perf_counter() - t0, 3),
        "candidates": len(cands), "scenarios": len(srows), "test_scenarios": len(test_s),
        "gate": gate_metrics,
        "candidate_selector": _agg(rows),
        "baseline_always_serious_ratio": round(float(np.mean(baseline_rows)), 4),
        "mlp_selector": mlp_metrics,
        "order_swap_disagreements_proxy": swap_disagree,
        "selected_examples": rows[:8],
        "note": "Author templates + deterministic proxy rubric; no human or LLM judge. Order-swap of proxy is trivially symmetric and does not validate LLM judges.",
    }
