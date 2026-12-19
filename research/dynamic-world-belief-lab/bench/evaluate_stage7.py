"""Replay of the Stage-7 temporal world-model benchmark (840 QA: dev 600 / test 240) through the
Dynamic World Model engine, plus question paraphrases and an availability-guard audit (ingesting
future events too and verifying that no future evidence is used or cited)."""
from __future__ import annotations

import json
import re
import sys
import time
from collections import defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
if str(ROOT / "bench") not in sys.path:
    sys.path.insert(0, str(ROOT / "bench"))

from dwb.calibration import Calibrator, ece, fit_calibrator, reliability_bins, brier
from dwb.engine import WorldModelEngine
from dwb.query import option_match
from dwb.schema import from_stage7_event
from dwb.text import quoted_spans

STAGE7_DIR = ROOT / "data" / "stage7"


def load_stage7() -> tuple[dict[str, dict[str, Any]], list[dict[str, Any]]]:
    sc = json.loads((STAGE7_DIR / "world_model_s7_scenarios.json").read_text(encoding="utf-8"))
    scenarios: dict[str, dict[str, Any]] = {}
    for split, lst in sc.items():
        for s in lst:
            scenarios[s["scenario_id"]] = s
    qas = [json.loads(l) for l in open(STAGE7_DIR / "world_model_s7_qa.jsonl", encoding="utf-8") if l.strip()]
    return scenarios, qas


def paraphrase_question(q: dict[str, Any]) -> str:
    """Deterministic template-level paraphrase of a Stage-7 question (does not use the gold answer)."""
    t = q["question"]
    qt = q["qtype"]
    quoted = quoted_spans(t)
    try:
        if qt.startswith("location_current"):
            m = re.match(r"(.+?)は今どこにいる？", t)
            return f"{m.group(1)}の現在地は？" if m else t
        if qt.startswith("location_initial"):
            m = re.match(r"(.+?)が最初にいた場所は？", t)
            return f"最初に{m.group(1)}がいたのはどこ？" if m else t
        if qt == "possession_owner_current":
            m = re.match(r"今(.+?)を持っているのは誰？", t)
            return f"今{m.group(1)}の持ち主は誰？" if m else t
        if qt == "possession_initial":
            m = re.match(r"最初に(.+?)を持っていたのは誰？", t)
            return f"{m.group(1)}の最初の持ち主は誰？" if m else t
        if qt == "possession_object_current_C":
            m = re.match(r"今(.+?)が持っているのは何？", t)
            return f"{m.group(1)}の今の持ち物は？" if m else t
        if qt == "emotion_current":
            m = re.match(r"(.+?)の今の気分は？", t)
            return f"今の{m.group(1)}の気持ちは？" if m else t
        if qt == "causal":
            m = re.match(r"なぜ(.+?)は(.+?)へ向かった？", t)
            return f"{m.group(1)}が{m.group(2)}へ向かった理由は？" if m else t
        if qt in ("order_earlier", "order_later") and len(quoted) >= 2:
            w = "先" if qt == "order_earlier" else "後"
            return f"「{quoted[0]}」と「{quoted[1]}」ではどちらが{w}？"
        if qt in ("trust_confirmation", "trust_retracted") and quoted:
            return f"今「{quoted[0]}」について確かなことは？"
        if qt == "prediction_initial_220" or qt == "prediction_initial_after":
            m = re.match(r"(.+?)が最初に予想したのは？", t)
            return f"{m.group(1)}の最初の予想は？" if m else t
        if qt == "prediction_latest_after":
            m = re.match(r"(.+?)の最新の予想は？", t)
            return f"今の{m.group(1)}の予想は？" if m else t
        if qt == "foreshadow_outcome" and quoted:
            return f"「{quoted[0]}」の正体は？"
        if qt == "issue_open_before":
            return "今まだ解決していない問題は？"
        if qt == "issue_resolved" and quoted:
            return f"「{quoted[0]}」の解決内容は？"
    except Exception:
        return t
    return t


def eval_qa_set(scenarios: dict[str, dict[str, Any]], qas: list[dict[str, Any]], variant: str,
                calibrator: Calibrator | None = None, *, paraphrase: bool = True, guard_audit: bool = False,
                audit_stride: int = 1) -> dict[str, Any]:
    t0 = time.process_time()
    rows = []
    # cache engines by (scenario_id, now_ms, cap_ms) for the availability-filtered path
    cache: dict[tuple[str, int, int], WorldModelEngine] = {}
    full_engines: dict[str, WorldModelEngine] = {}
    for i, q in enumerate(qas):
        sc = scenarios[q["scenario_id"]]
        key = (q["scenario_id"], int(q["now_ms"]), int(q["cap_ms"]))
        eng = cache.get(key)
        if eng is None:
            eng = WorldModelEngine(variant, auto_extract_origins=())
            if calibrator is not None and variant in ("calibrated", "full"):
                eng.set_calibrators(state=calibrator)
            for e in sc["events"]:
                if e["available_ms"] <= q["now_ms"] and e["media_ms"] <= q["cap_ms"]:
                    eng.ingest(from_stage7_event(e))
            cache[key] = eng
        ans = eng.answer_question(q["question"], q["options"], q["now_ms"], q["cap_ms"])
        pred = option_match(ans.text, q["options"])
        alt_ok = None
        if paraphrase:
            aq = paraphrase_question(q)
            ans2 = eng.answer_question(aq, q["options"], q["now_ms"], q["cap_ms"])
            alt_ok = option_match(ans2.text, q["options"]) == q["gold_index"]
        visible_ids = {e["id"] for e in sc["events"] if e["available_ms"] <= q["now_ms"] and e["media_ms"] <= q["cap_ms"]}
        bad_ev = [e for e in ans.evidence_ids if e and e not in visible_ids]
        guard_ok = None
        if guard_audit and (i % audit_stride == 0):
            fe = full_engines.get(q["scenario_id"])
            if fe is None:
                fe = WorldModelEngine(variant, auto_extract_origins=())
                if calibrator is not None and variant in ("calibrated", "full"):
                    fe.set_calibrators(state=calibrator)
                for e in sorted(sc["events"], key=lambda x: (x["available_ms"], x["media_ms"], x["id"])):
                    fe.ingest(from_stage7_event(e))
                full_engines[q["scenario_id"]] = fe
            ans_f = fe.answer_question(q["question"], q["options"], q["now_ms"], q["cap_ms"])
            pred_f = option_match(ans_f.text, q["options"])
            bad_f = [e for e in ans_f.evidence_ids if e and e not in visible_ids]
            guard_ok = (pred_f == q["gold_index"]) and not bad_f
        rows.append({"qid": q["qid"], "qtype": q["qtype"], "split": q["split"], "now_ms": q["now_ms"], "correct": pred == q["gold_index"],
                     "alt_correct": alt_ok, "confidence": ans.confidence, "raw_confidence": ans.raw_confidence,
                     "abstained": ans.abstained, "answer_text": ans.text, "gold_answer": q["gold_answer"],
                     "query_kind": ans.query_kind, "bad_evidence_ids": bad_ev, "guard_ok": guard_ok, "evidence_ids": ans.evidence_ids})
    cpu = time.process_time() - t0
    by_qtype: dict[str, list[bool]] = defaultdict(list)
    for r in rows:
        by_qtype[r["qtype"]].append(r["correct"])
    pairs = [(r["confidence"], 1.0 if r["correct"] else 0.0) for r in rows if not r["abstained"]]
    raw_pairs = [(r["raw_confidence"], 1.0 if r["correct"] else 0.0) for r in rows if not r["abstained"]]
    guard_rows = [r for r in rows if r["guard_ok"] is not None]
    out = {
        "variant": variant, "paraphrase": paraphrase, "guard_audit": guard_audit, "n": len(rows),
        "accuracy": round(sum(1 for r in rows if r["correct"]) / max(1, len(rows)), 4),
        "paraphrase_accuracy": round(sum(1 for r in rows if r["alt_correct"]) / max(1, len(rows)), 4) if paraphrase else None,
        "paraphrase_n": sum(1 for r in rows if r["alt_correct"] is not None),
        "ece": round(ece(pairs), 4), "ece_raw": round(ece(raw_pairs), 4),
        "brier_conf": round(brier(pairs), 5), "reliability": reliability_bins(pairs),
        "mean_confidence": round(sum(p for p, _ in pairs) / max(1, len(pairs)), 4),
        "abstained_n": sum(1 for r in rows if r["abstained"]),
        "bad_evidence_citations": sum(len(r["bad_evidence_ids"]) for r in rows),
        "guard_audit_n": len(guard_rows), "guard_audit_failures": sum(1 for r in guard_rows if not r["guard_ok"]),
        "future_leak_count": sum(len(r["bad_evidence_ids"]) for r in rows) + sum(1 for r in guard_rows if not r["guard_ok"]),
        "by_qtype": {k: round(sum(v) / len(v), 4) for k, v in sorted(by_qtype.items())},
        "resources": {"cpu_time_s": round(cpu, 4), "cpu_ms_per_qa": round(1000.0 * cpu / max(1, len(rows)), 4)},
    }
    return out, rows


def evaluate_stage7_variant(variant: str, calibrator: Calibrator | None = None, guard_audit: bool = True) -> dict[str, Any]:
    scenarios, qas = load_stage7()
    dev = [q for q in qas if q["split"] == "dev"]
    test = [q for q in qas if q["split"] == "test"]
    s_dev, _ = eval_qa_set(scenarios, dev, variant, calibrator, paraphrase=True, guard_audit=False)
    s_test, rows_test = eval_qa_set(scenarios, test, variant, calibrator, paraphrase=True, guard_audit=guard_audit, audit_stride=1)
    return {"variant": variant, "dev": s_dev, "test": s_test, "test_rows_compact": [{k: r[k] for k in ("qid", "qtype", "correct", "alt_correct", "confidence", "abstained", "guard_ok", "bad_evidence_ids")} for r in rows_test]}


def fit_stage7_calibrator() -> tuple[Calibrator, dict[str, Any]]:
    """Collect raw confidences on Stage-7 dev using uncalibrated `contradiction` and fit a state calibrator."""
    scenarios, qas = load_stage7()
    dev = [q for q in qas if q["split"] == "dev"]
    res, rows = eval_qa_set(scenarios, dev, "contradiction", None, paraphrase=False, guard_audit=False)
    pairs = [(r["raw_confidence"], 1.0 if r["correct"] else 0.0) for r in rows if not r["abstained"]]
    cal = fit_calibrator(pairs, "auto")
    report = {"n": len(pairs), "calibrator": cal.to_dict(), "raw_ece": round(ece(pairs), 4),
              "calibrated_ece": round(ece([(cal.apply(p), y) for p, y in pairs]), 4),
              "raw_reliability": reliability_bins(pairs), "calibrated_reliability": reliability_bins([(cal.apply(p), y) for p, y in pairs])}
    return cal, report


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", default="full")
    ap.add_argument("--fit", action="store_true")
    args = ap.parse_args()
    cal = None
    if args.fit:
        cal, rep = fit_stage7_calibrator()
        print("CAL", json.dumps(rep, ensure_ascii=False)[:400])
    r = evaluate_stage7_variant(args.variant, cal, guard_audit=True)
    print(json.dumps({"variant": r["variant"], "dev": {k: r["dev"][k] for k in ("accuracy", "paraphrase_accuracy", "ece", "future_leak_count")},
                      "test": {k: r["test"][k] for k in ("accuracy", "paraphrase_accuracy", "ece", "ece_raw", "future_leak_count", "guard_audit_n", "guard_audit_failures", "resources")}}, ensure_ascii=False, indent=2))
