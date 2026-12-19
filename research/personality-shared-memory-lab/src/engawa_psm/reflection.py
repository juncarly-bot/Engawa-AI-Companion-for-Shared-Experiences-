"""Autonomous reflection / structured hypothesis formation experiments (CPU synthetic).

Compares generic templates, retrieval-grounded templates, a proxy teacher-scored
selector, and a lightweight learned selector. No LLM teacher is fabricated when
A100 allocation is unavailable.
"""
from __future__ import annotations

import math
import random
import time
from collections import defaultdict
from typing import Any

import numpy as np

from .data_gen import build_dataset
from .schema import clamp, tokenize

CHECKPOINTS = [30.0, 90.0, 180.0, 365.0]


def _reflection_candidates(persona: dict[str, Any], records: list[dict[str, Any]], checkpoint: float,
                           q_by_persona: dict[str, list[dict]]) -> list[dict[str, Any]]:
    pid = persona["id"]
    avail = [r for r in records if r["persona_id"] == pid and r["day"] <= checkpoint]
    # infer work/theme from available records
    works = [r for r in avail if r.get("work")]
    work = works[0]["work"] if works else ""
    recurring = [r for r in avail if "recurring" in r.get("tags", [])]
    correction = [r for r in avail if r["kind"] == "correction"]
    prediction = [r for r in avail if r["kind"] == "prediction"]
    prediction_result = [r for r in avail if r["kind"] == "prediction_result"]
    cross = [r for r in avail if "cross_work" in r.get("tags", [])]
    pref = [r for r in avail if "pref" in r.get("tags", [])]
    cands = []
    # A: legacy generic template
    cands.append({
        "variant_source": "legacy_generic",
        "claim": "何か大切な経験がありそうですね。もう少し一緒に見てみましょう。",
        "support_ids": [], "counter_ids": [], "confidence": 0.4,
        "prediction": "", "prediction_deadline": None, "evidence_terms": [],
        "type": "generic",
    })
    # B1: recurring pattern grounded template
    if recurring:
        sup = [recurring[0]["id"]] + ([recurring[1]["id"]] if len(recurring) > 1 else [])
        claim = f"『{work}』では同じ失敗が繰り返し起きている。次は失敗の前に手順を確認すると改善しそう。"
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": claim, "support_ids": sup, "counter_ids": [],
            "confidence": 0.68 if len(sup) >= 2 else 0.56,
            "prediction": "次の同じ場面では前回より早く対処できる", "prediction_deadline": checkpoint + 60.0,
            "evidence_terms": ["失敗", "繰り返し", "確認"], "type": "recurring_pattern",
        })
        # B2: hypothesis with alternative / counter evidence
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": f"『{work}』の失敗は単なる不注意ではなく、準備の順序の問題かもしれない。ただし別の見方も残る。",
            "support_ids": sup, "counter_ids": [],
            "confidence": 0.52, "prediction": "", "prediction_deadline": None,
            "evidence_terms": ["失敗", "準備", "順序"], "type": "multi_hypothesis",
        })
    # B3: correction-aware reflection
    if correction:
        c = correction[-1]
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": f"{c['text']} 以前の記憶を訂正して、現在は新しい情報を根拠に考える。",
            "support_ids": [c["id"]], "counter_ids": [c["supersedes"]] if c.get("supersedes") else [],
            "confidence": 0.86, "prediction": "", "prediction_deadline": None,
            "evidence_terms": ["訂正", "記憶", "新しい"], "type": "correction_update",
        })
    # B4: prediction outcome reflection
    if prediction and prediction_result:
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": f"前にした予想（{prediction[0]['text']}）と結果（{prediction_result[0]['text']}）を照らし合わせ、次回の予想材料にする。",
            "support_ids": [prediction[0]["id"], prediction_result[0]["id"]], "counter_ids": [],
            "confidence": 0.72, "prediction": "次の予想は前回の結果を踏まえて修正する",
            "prediction_deadline": checkpoint + 45.0, "evidence_terms": ["予想", "結果"], "type": "prediction_review",
        })
    # B5: cross-work analogy
    if cross:
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": f"{cross[0]['text']} 似た構造の作品や経験を比べると、共通するテーマが見えてくる。",
            "support_ids": [cross[0]["id"]], "counter_ids": [], "confidence": 0.64,
            "prediction": "", "prediction_deadline": None, "evidence_terms": ["似た", "共通"], "type": "cross_work_analogy",
        })
    # B6: preference reflection
    if pref:
        latest = pref[-1]
        cands.append({
            "variant_source": "retrieval_structured",
            "claim": f"ユーザーの好みについて「{latest['text']}」と分かってきた。押し付けずに次の選択肢へ活かしたい。",
            "support_ids": [latest["id"]], "counter_ids": [], "confidence": 0.78,
            "prediction": "", "prediction_deadline": None, "evidence_terms": ["好み"], "type": "preference_model",
        })
    # Negative control: unsupported claim (should be rejected by grounding evaluator/selector)
    cands.append({
        "variant_source": "retrieval_structured",
        "claim": f"『{work}』では隠された財宝が待っているに違いない。",
        "support_ids": [], "counter_ids": [], "confidence": 0.9,
        "prediction": "次の場面で財宝が見つかる", "prediction_deadline": checkpoint + 30.0,
        "evidence_terms": ["財宝"], "type": "unsupported_speculation",
    })
    # annotate IDs
    for i, c in enumerate(cands):
        c["hypothesis_id"] = f"hyp_{pid}_{int(checkpoint)}_{i}"
        c["checkpoint"] = checkpoint
    return cands


def proxy_teacher_score(c: dict[str, Any], avail_by_id: dict[int, dict], checkpoint: float) -> float:
    sup = [i for i in c["support_ids"] if i in avail_by_id]
    valid_support = len(sup) / max(1, len(c["support_ids"])) if c["support_ids"] else 0.0
    future_leak = sum(1 for i in c["support_ids"] if i not in avail_by_id) + sum(1 for i in c["counter_ids"] if i not in avail_by_id)
    claim_toks = set(tokenize(c["claim"]))
    ev_match = 0.0
    if sup:
        combined = " ".join(avail_by_id[i]["text"] for i in sup)
        evt = set(tokenize(combined))
        ev_match = len(claim_toks & evt) / max(1, len(claim_toks))
    specificity = 0.0
    if any(w in c["claim"] for w in ["『", "』", "・", "回", "日"]):
        specificity += 0.5
    if 12 <= len(c["claim"]) <= 90:
        specificity += 0.5
    unsupported = 0.0 if c["support_ids"] else (0.75 if c["type"] != "generic" else 0.35)
    base = 0.28 * ev_match + 0.25 * specificity + 0.22 * valid_support + 0.12 * (1.0 if c["prediction"] else 0.4) + \
           0.13 * clamp(c["confidence"])
    score = base - 1.2 * future_leak - unsupported
    if c["type"] == "generic":
        score -= 0.12
    return clamp(score, -1.0, 1.0)


def _cand_features(c: dict[str, Any], avail_by_id: dict[int, dict]) -> list[float]:
    sup = [i for i in c["support_ids"] if i in avail_by_id]
    combined = " ".join(avail_by_id[i]["text"] for i in sup)
    evt = set(tokenize(combined))
    claim_toks = set(tokenize(c["claim"]))
    ev_match = len(claim_toks & evt) / max(1, len(claim_toks)) if evt else 0.0
    return [
        float(len(c["support_ids"])), float(len(sup)), float(len(c["counter_ids"])),
        ev_match, float(c["confidence"]), float(len(c["claim"])) / 100.0,
        1.0 if c["prediction"] else 0.0, 1.0 if any(w in c["claim"] for w in ["『", "』"]) else 0.0,
        1.0 if c["type"] == "generic" else 0.0, 1.0 if c["type"] == "unsupported_speculation" else 0.0,
        1.0 if c["type"] in ("recurring_pattern", "correction_update", "prediction_review") else 0.0,
        1.0 if c["counter_ids"] else 0.0,
    ]


def run_reflection_experiment(seed: int = 20261220) -> dict[str, Any]:
    from sklearn.linear_model import LogisticRegression
    from sklearn.metrics import accuracy_score, f1_score

    mems, queries, personas = build_dataset(seed=seed)
    by_pid = defaultdict(list)
    for m in mems:
        by_pid[m["persona_id"]].append(m)
    rows_test = []
    dev_cands, test_cands = [], []
    variants = {"A_legacy_generic": [], "B_retrieval_structured": [], "C_proxy_teacher_select": [], "D_lightweight_selector": []}
    future_leaks = 0
    for pi, p in enumerate(personas):
        split = "dev" if pi < 6 else "test"
        for cp in CHECKPOINTS:
            cands = _reflection_candidates(p, mems, cp, {})
            avail = {m["id"]: m for m in mems if m["persona_id"] == p["id"] and m["day"] <= cp}
            for c in cands:
                c["proxy_score"] = round(proxy_teacher_score(c, avail, cp), 5)
                c["future_leak"] = any(i not in avail for i in c["support_ids"] + c["counter_ids"])
                if c["future_leak"]:
                    future_leaks += 1
                if split == "dev":
                    dev_cands.append((c, avail))
                else:
                    test_cands.append((c, avail))
    # Train lightweight selector (predict candidate being best/high quality) on dev using proxy score >= .48 label
    Xd = np.asarray([_cand_features(c, a) for c, a in dev_cands], dtype=np.float32)
    yd = np.asarray([1 if c["proxy_score"] >= 0.48 and c["type"] != "unsupported_speculation" else 0 for c, a in dev_cands])
    if len(set(yd.tolist())) < 2:
        yd = np.asarray([1 if c["proxy_score"] >= 0.35 else 0 for c, a in dev_cands])
    sel = LogisticRegression(max_iter=1000, C=0.7, random_state=7)
    sel.fit(Xd, yd)
    # Evaluate per checkpoint (group test candidates by persona/checkpoint)
    groups = defaultdict(list)
    for c, a in test_cands:
        groups[(c["hypothesis_id"].rsplit("_", 1)[0], c["checkpoint"])].append((c, a))
    test_rows = []
    for (gid, cp), items in sorted(groups.items()):
        cs = [c for c, a in items]
        av = items[0][1]
        best_proxy = max(cs, key=lambda c: c["proxy_score"])
        X = np.asarray([_cand_features(c, av) for c in cs], dtype=np.float32)
        probs = sel.predict_proba(X)[:, 1]
        # impose deterministic grounding guard: reject unsupported/future leak
        best_light = max([c for c in cs if not c["future_leak"] and c["support_ids"] and c["type"] != "unsupported_speculation"],
                         key=lambda c: float(probs[cs.index(c)]) if False else 0.0, default=None)
        # pick argmax prob among safe candidates
        safe_items = [(c, float(pr)) for c, pr in zip(cs, probs) if not c["future_leak"] and c["support_ids"] and c["type"] != "unsupported_speculation"]
        best_light = max(safe_items, key=lambda x: x[1])[0] if safe_items else cs[0]
        generic = next((c for c in cs if c["type"] == "generic"), cs[0])
        structured = max([c for c in cs if c["variant_source"] == "retrieval_structured" and not c["future_leak"] and c["support_ids"]],
                         key=lambda c: c["proxy_score"], default=generic)
        test_rows.append({
            "group": gid, "checkpoint": cp, "n_candidates": len(cs),
            "oracle_type": best_proxy["type"], "oracle_score": best_proxy["proxy_score"],
            "A_generic_score": generic["proxy_score"], "A_grounded": bool(generic["support_ids"]),
            "B_score": structured["proxy_score"], "B_grounded": bool(structured["support_ids"]) and not structured["future_leak"],
            "C_score": best_proxy["proxy_score"], "C_grounded": bool(best_proxy["support_ids"]) and not best_proxy["future_leak"],
            "D_score": best_light["proxy_score"], "D_grounded": bool(best_light["support_ids"]) and not best_light["future_leak"],
            "D_type": best_light["type"], "D_future_leak": bool(best_light["future_leak"]),
            "D_has_evidence": bool(best_light["support_ids"]),
            "D_specific": ("『" in best_light["claim"] or "回" in best_light["claim"]),
            "D_claim": best_light["claim"],
        })
    def agg(key_score, key_ground):
        return {
            "mean_score": round(float(np.mean([r[key_score] for r in test_rows])), 4),
            "grounded_rate": round(float(np.mean([bool(r[key_ground]) for r in test_rows])), 4),
        }
    selector_train_acc = float(accuracy_score(yd, (sel.predict_proba(Xd)[:, 1] >= 0.5).astype(int)))
    # Revision trace (synthetic): hypothesis amended when new evidence arrives; only earlier evidence may be cited.
    trace = [
        {"day": 20, "hypothesis_id": "hyp_p10_20_1", "claim": "補給を確認しないまま攻勢しがち", "support": [11], "counter": [], "confidence": 0.42, "status": "open", "cited_days": [1]},
        {"day": 45, "hypothesis_id": "hyp_p10_45_1", "claim": "補給確認の手順不足が主因", "support": [11, 12], "counter": [], "confidence": 0.61, "status": "open", "cited_days": [1, 17], "supersedes": "hyp_p10_20_1"},
        {"day": 90, "hypothesis_id": "hyp_p10_90_1", "claim": "手順を守れば改善する見込み（予想）", "support": [11, 12, 13], "counter": [], "confidence": 0.74, "status": "amended", "cited_days": [1, 17, 45], "supersedes": "hyp_p10_45_1"},
    ]
    future_citation_leaks = sum(1 for t in trace if any(d > t["day"] for d in t["cited_days"]))
    # Prediction Brier (synthetic outcomes: recurring improvement at day 90 is treated as observed success)
    pred_rows = []
    for r in test_rows:
        if r["D_score"] is not None and r["D_type"] in ("recurring_pattern", "prediction_review"):
            pred_rows.append({"confidence": 0.68, "outcome": 1.0 if r["checkpoint"] >= 90 else 0.5})
    brier = round(float(np.mean([(p["confidence"] - p["outcome"]) ** 2 for p in pred_rows])), 4) if pred_rows else None
    return {
        "groups_test": len(test_rows), "candidates": len(dev_cands) + len(test_cands),
        "future_leak_candidates": future_leaks,
        "variants": {"A_legacy_generic": agg("A_generic_score", "A_grounded"),
                     "B_retrieval_structured": agg("B_score", "B_grounded"),
                     "C_proxy_teacher_select": agg("C_score", "C_grounded"),
                     "D_lightweight_selector": agg("D_score", "D_grounded")},
        "E_large_llm_reference": {"status": "not_run_gpu_blocked", "note": "A100 allocation refused while Stage 9 L4 active; no fabricated LLM reflection."},
        "selector_train_accuracy": round(selector_train_acc, 4),
        "selector_n_dev": int(len(yd)),
        "revision_trace": trace, "future_citation_leaks": future_citation_leaks,
        "prediction_brier_synthetic": brier,
        "test_rows": test_rows[:10],
        "note": "Proxy rubric and deterministic templates; grounding measured against own synthetic evidence IDs only.",
    }
