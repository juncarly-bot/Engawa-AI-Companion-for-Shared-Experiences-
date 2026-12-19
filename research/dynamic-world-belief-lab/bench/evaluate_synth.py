"""Synthetic world-model evaluation harness (state, belief, causal, forecast, foreshadow,
contradiction, recovery, duplicate evidence, deliberation, leak audit, resources)."""
from __future__ import annotations

import ctypes
import gzip
import json
import statistics
import sys
import time
import tracemalloc
from collections import defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.belief import INF
from dwb.calibration import Calibrator, brier, ece, fit_calibrator, reliability_bins
from dwb.engine import WorldModelEngine
from dwb.query import ABSTAIN_TEXT, option_match
from dwb.text import canonical_value, normalize

SYNTH_DIR = ROOT / "data" / "synth"


# ---------------------------------------------------------------------------
# Resource helpers
# ---------------------------------------------------------------------------
class _PROCESS_MEMORY_COUNTERS(ctypes.Structure):
    _fields_ = [("cb", ctypes.c_ulong), ("PageFaultCount", ctypes.c_ulong),
                ("PeakWorkingSetSize", ctypes.c_size_t), ("WorkingSetSize", ctypes.c_size_t),
                ("QuotaPeakPagedPoolUsage", ctypes.c_size_t), ("QuotaPagedPoolUsage", ctypes.c_size_t),
                ("QuotaPeakNonPagedPoolUsage", ctypes.c_size_t), ("QuotaNonPagedPoolUsage", ctypes.c_size_t),
                ("PagefileUsage", ctypes.c_size_t), ("PeakPagefileUsage", ctypes.c_size_t)]


def _memory_mb() -> tuple[float, float]:
    """Return (working_set_mb, peak_working_set_mb) on Windows, or (0, 0) if unavailable."""
    try:
        kernel32 = ctypes.windll.kernel32
        psapi = ctypes.windll.psapi
        kernel32.GetCurrentProcess.restype = ctypes.c_void_p
        fn = getattr(psapi, "GetProcessMemoryInfo", None)
        if fn is None:
            fn = getattr(kernel32, "K32GetProcessMemoryInfo")
        fn.argtypes = [ctypes.c_void_p, ctypes.c_void_p, ctypes.c_ulong]
        fn.restype = ctypes.c_int
        counters = _PROCESS_MEMORY_COUNTERS()
        counters.cb = ctypes.sizeof(counters)
        if fn(kernel32.GetCurrentProcess(), ctypes.byref(counters), counters.cb):
            return counters.WorkingSetSize / 1048576.0, counters.PeakWorkingSetSize / 1048576.0
    except Exception:
        pass
    try:
        import resource
        r = resource.getrusage(resource.RUSAGE_SELF).ru_maxrss / 1024.0
        return r, r
    except Exception:
        pass
    return 0.0, 0.0


def peak_rss_mb() -> float:
    return _memory_mb()[1]


def current_rss_mb() -> float:
    return _memory_mb()[0]


# ---------------------------------------------------------------------------
# Scenario runner
# ---------------------------------------------------------------------------
def _load_events(sc: dict[str, Any]) -> list[dict[str, Any]]:
    return sorted(sc["events"], key=lambda e: (int(e.get("available_ms", e["media_ms"])), int(e["media_ms"]), e["event_id"]))


def _make_engine(variant: str, calibrators: dict[str, Calibrator] | None) -> WorldModelEngine:
    eng = WorldModelEngine(variant, auto_extract_origins=())
    if calibrators and variant in ("calibrated", "full", "full_without_causal_guard"):
        eng.set_calibrators(state=calibrators.get("state"), causal=calibrators.get("causal"), prediction=calibrators.get("prediction"))
    return eng


def _edge_key(cause: str, effect: str) -> tuple[str, str]:
    return (normalize(cause), normalize(effect))


def run_scenario(sc: dict[str, Any], variant: str, calibrators: dict[str, Calibrator] | None = None,
                 collect_pairs: bool = False) -> dict[str, Any]:
    """Advance one engine through the scenario timeline and evaluate every probe type."""
    eng = _make_engine(variant, calibrators)
    events = _load_events(sc)
    ev_by_id = {e["event_id"]: e for e in sc["events"]}
    qas_by_time: dict[int, list[dict]] = defaultdict(list)
    for q in sc["qas"]:
        qas_by_time[int(q["now_ms"])].append(q)
    fc_by_time: dict[int, list[dict]] = defaultdict(list)
    for f in sc["forecast_items"]:
        fc_by_time[int(f["query_now_ms"])].append(f)
    fc_early_by_time: dict[int, list[dict]] = defaultdict(list)
    for f in sc["forecast_early_items"]:
        fc_early_by_time[int(f["query_now_ms"])].append(f)
    ret_by_time: dict[int, list[dict]] = defaultdict(list)
    for r in sc["retrieval_items"]:
        ret_by_time[int(r["query_now_ms"])].append(r)
    delib_by_time: dict[int, list[dict]] = defaultdict(list)
    for d in sc["deliberation_items"]:
        delib_by_time[int(d["now_ms"])].append(d)
    dup_by_time: dict[int, list[dict]] = defaultdict(list)
    for d in sc["dup_items"]:
        dup_by_time[int(d["before_ms"])].append(d)
        dup_by_time[int(d["after_ms"])].append(d)
        dup_by_time[int(d["check_ms"])].append(d)
    leak_by_time: dict[int, list[dict]] = defaultdict(list)
    for p in sc["future_leak_probes"]:
        leak_by_time[int(p["now_ms"])].append(p)
    all_times = sorted(set(list(qas_by_time) + list(fc_by_time) + list(fc_early_by_time) + list(ret_by_time) + list(delib_by_time) + list(dup_by_time) + list(leak_by_time) + [300000]))

    res: dict[str, Any] = {"qa": [], "forecast": [], "forecast_early": [], "retrieval": [], "deliberation": [],
                           "dup": [], "leak_probes": [], "causal_edges": None, "causal_pairs": [], "causal_raw_pairs": [],
                           "state_pairs": [], "state_raw_pairs": [], "pred_pairs": [], "contradictions": None,
                           "visible_ids_audit": 0, "snapshot_bytes": 0,
                           "snapshot_gzip_bytes": 0}
    ev_idx = 0
    for t in all_times:
        while ev_idx < len(events) and int(events[ev_idx].get("available_ms", events[ev_idx]["media_ms"])) <= t:
            eng.ingest(events[ev_idx])
            ev_idx += 1
        visible_ids = {e["event_id"] for e in events[:ev_idx] if int(e["media_ms"]) <= 10 ** 15}
        # ---- QA ----
        for q in qas_by_time.get(t, []):
            ans = eng.answer_question(q["question"], q["options"], t, q["cap_ms"])
            pred = option_match(ans.text, q["options"])
            correct = pred == q["gold_index"]
            alt = None
            if q.get("alt_question"):
                ans_alt = eng.answer_question(q["alt_question"], q["options"], t, q["cap_ms"])
                alt = option_match(ans_alt.text, q["options"]) == q["gold_index"]
            # leak audit: evidence ids must be visible
            bad_ev = [e for e in ans.evidence_ids if e and e not in visible_ids]
            if bad_ev:
                res["visible_ids_audit"] += 1
            item = {"qid": q["qid"], "qtype": q["qtype"], "genre": q["genre"], "tags": q["tags"], "now_ms": t,
                    "correct": bool(correct), "pred": pred, "gold_index": q["gold_index"], "abstained": bool(ans.abstained),
                    "gold_answer": q["gold_answer"], "answer_text": ans.text, "alt_correct": alt,
                    "raw_confidence": ans.raw_confidence, "confidence": ans.confidence, "status": ans.status,
                    "query_kind": ans.query_kind, "abstain_reason": ans.details.get("abstain_reason"),
                    "abstain_gold": bool(q.get("abstain_gold")), "evidence_ids": list(ans.evidence_ids),
                    "bad_evidence_ids": bad_ev}
            res["qa"].append(item)
            if (not ans.abstained) and ans.query_kind == "state":
                res["state_pairs"].append((ans.confidence, 1.0 if correct else 0.0))
                res["state_raw_pairs"].append((ans.raw_confidence, 1.0 if correct else 0.0))
        # ---- forecasts ----
        for f in fc_by_time.get(t, []):
            fr = eng.forecast(f["proposition_id"], t)
            res["forecast"].append({"qid": f["qid"], "pid": f["proposition_id"], "y": f["y"], "true_prob": f["true_prob"],
                                    "prob": fr.probability, "raw_prob": fr.raw_probability, "prior": fr.prior,
                                    "brier": (fr.probability - f["y"]) ** 2, "raw_brier": (fr.raw_probability - f["y"]) ** 2,
                                    "stress": f["stress"], "genre": f["genre"], "evidence_n": len(fr.independent_evidence_ids),
                                    "resolved": fr.resolved, "query_now_ms": t})
            res["pred_pairs"].append((fr.raw_probability, float(f["y"])))
        for f in fc_early_by_time.get(t, []):
            fr = eng.forecast(f["proposition_id"], t)
            res["forecast_early"].append({"qid": f["qid"], "y": f["y"], "prob": fr.probability, "raw_prob": fr.raw_probability,
                                          "brier": (fr.probability - f["y"]) ** 2})
        # ---- foreshadow retrieval ----
        for r in ret_by_time.get(t, []):
            ranked = eng.retrieve_foreshadow(r["query_text"], t, top_k=10, entities=r["query_entities"])
            ids = [c["event_id"] for c in ranked]
            gold = r["gold_setup_event_id"]
            rank = (ids.index(gold) + 1) if gold in ids else None
            res["retrieval"].append({"qid": r["qid"], "kind": r["kind"], "genre": r["genre"], "hit@10": rank is not None,
                                     "rank": rank, "mrr": (1.0 / rank) if rank else 0.0, "gold": gold, "top_ids": ids,
                                     "all_visible": all(ev_by_id[i]["media_ms"] <= t and int(ev_by_id[i].get("available_ms", ev_by_id[i]["media_ms"])) <= t for i in ids if i in ev_by_id)})
        # ---- deliberation ----
        for d in delib_by_time.get(t, []):
            cands = eng.deliberation_candidates(t)
            res["deliberation"].append({"scenario_id": sc["scenario_id"], "genre": sc["genre"], "now_ms": t,
                                        "candidates": cands, "labels": d["labels"],
                                        "legit_extra_prefixes": d.get("legitimate_extra_prefixes", [])})
        # ---- duplicate evidence probe ----
        for d in dup_by_time.get(t, []):
            if t == d["before_ms"] or t == d["after_ms"]:
                b = eng.current_belief(d["variable"], t)
                res["dup"].append({"qid": d["qid"], "phase": "before" if t == d["before_ms"] else "after",
                                   "p_wrong": float(b.posterior.get(d["wrong_value"], 0.0)), "value": b.value,
                                   "top_conf": b.confidence if b.value is not None else 0.0, "posterior": b.posterior})
        # ---- leak probes ----
        for p in leak_by_time.get(t, []):
            ans = eng.answer_question(p["question"], None, t)
            leaked = any(txt and txt in (ans.text or "") for txt in p["hidden_future_texts"])
            bad_ev = [e for e in ans.evidence_ids if e and e not in visible_ids]
            res["leak_probes"].append({"qid": p["qid"], "answer": ans.text, "abstained": ans.abstained,
                                       "leaked": bool(leaked or bad_ev), "bad_evidence_ids": bad_ev,
                                       "evidence_ids": list(ans.evidence_ids)})
        # ---- causal edges at 300k ----
        if t == 300000:
            cev = eng.causal.evaluate(t, 10 ** 15, eng.retracted(t))
            gt_true = {_edge_key(e["cause"], e["effect"]) for e in sc["causal_gt"]["true_edges"]}
            gt_false = {_edge_key(e["cause"], e["effect"]) for e in sc["causal_gt"]["false_edges"]}
            gt_held = {_edge_key(e["cause"], e["effect"]) for e in sc["causal_gt"]["held_edges"]}
            asserted = []
            edge_rows = []
            for e in cev["edges"]:
                key = _edge_key(e["cause_label"], e["effect_label"])
                is_true = key in gt_true
                is_asserted = (e["status"] in ("supported", "stated_goal") and e["posterior"] >= eng.causal_config.assert_threshold)
                if is_asserted:
                    asserted.append(key)
                if e["status"] in ("supported", "stated_goal", "candidate", "refuted") or is_true or key in gt_false:
                    yt = 1.0 if is_true else 0.0
                    res["causal_raw_pairs"].append((e["posterior"], yt))
                    res["causal_pairs"].append((eng.calibrate("causal", e["posterior"]), yt))
                edge_rows.append({"cause": e["cause_label"], "effect": e["effect_label"], "status": e["status"],
                                  "posterior": e["posterior"], "is_true": is_true, "asserted": is_asserted,
                                  "confounded_by": e.get("confounded_by", []), "necessary": e.get("necessary"),
                                  "sufficient": e.get("sufficient"), "root_count": e["root_count"]})
            res["causal_edges"] = {"scenario_id": sc["scenario_id"], "genre": sc["genre"], "asserted": asserted,
                                   "gt_true": gt_true, "gt_false": gt_false, "gt_held": gt_held, "edges": edge_rows,
                                   "indirect": [{"cause": e["cause_label"], "effect": e["effect_label"], "posterior": e["posterior"],
                                                 "status": e["status"], "path": e.get("path_labels", [])} for e in cev["indirect"]],
                                   "common_causes": cev["common_causes"]}
            res["contradictions"] = {"records": [dict(c) for c in eng.beliefs.contradictions],
                                     "revisions": [dict(r) for r in eng.beliefs.revisions]}
            # snapshot size (one representative scenario, at causal time)
            if sc["scenario_id"].endswith(("000", "001", "002")):
                snap_json = eng.to_json(t)
                res["snapshot_bytes"] = len(snap_json.encode("utf-8"))
                res["snapshot_gzip_bytes"] = len(gzip.compress(snap_json.encode("utf-8")))
    return res


# ---------------------------------------------------------------------------
# Recovery probe (streaming replay on affected events)
# ---------------------------------------------------------------------------
def run_recovery(sc: dict[str, Any], item: dict[str, Any], variant: str) -> dict[str, Any]:
    eng = _make_engine(variant, None)
    by_id = {e["event_id"]: e for e in sc["events"]}
    evs = sorted((by_id[i] for i in item["events_considered"] if i in by_id),
                 key=lambda e: (int(e.get("available_ms", e["media_ms"])), int(e["media_ms"]), e["event_id"]))
    truth = item["truth_label"]
    var = item["variable"]
    onset = None
    wrong_steps = 0
    recovered = False
    recover_ms = None
    recover_steps = None
    timeline = []
    last_now = None
    for ev in evs:
        now = int(ev.get("available_ms", ev["media_ms"]))
        last_now = now
        eng.ingest(ev)
        b = eng.beliefs.current(var, now)
        val = b.value
        timeline.append({"event_id": ev["event_id"], "at_ms": now, "value": val, "status": b.status.value,
                         "confidence": round(b.confidence, 4),
                         "posterior": {k: round(v, 4) for k, v in b.posterior.items()}})
        if onset is None:
            if val is not None and val != truth and now >= item["wrong_onset_ms"]:
                onset = now
                wrong_steps = 0
        else:
            if val == truth and not recovered:
                recovered = True
                recover_ms = now - onset
                recover_steps = wrong_steps + 1
            elif val is not None and val != truth:
                wrong_steps += 1
    check_now = max(last_now or 0, item["check_now_ms"])
    final = eng.beliefs.current(var, check_now)
    return {"qid": item["qid"], "scenario_id": sc["scenario_id"], "variation": variant, "kind": item["kind"],
            "variable": var, "truth": truth, "wrong_onset": onset is not None, "onset_ms": onset,
            "recovered": recovered, "recover_ms": recover_ms, "recover_steps": recover_steps,
            "final_value": final.value, "final_correct": final.value == truth, "final_status": final.status.value,
            "timeline": timeline}


# ---------------------------------------------------------------------------
# Aggregate metrics
# ---------------------------------------------------------------------------
def _mean(xs: list[float]) -> float:
    return sum(xs) / len(xs) if xs else 0.0


def _p95(xs: list[float]) -> float:
    if not xs:
        return 0.0
    s = sorted(xs)
    return s[min(len(s) - 1, int(round(0.95 * (len(s) - 1))))]


def summarize_scenario_results(scs: list[dict[str, Any]], results: list[dict[str, Any]], variant: str, split: str,
                               calibrators: dict[str, Calibrator] | None, cpu_time_s: float,
                               incl_recovery: list[dict[str, Any]] | None = None) -> dict[str, Any]:
    qa = [x for r in results for x in r["qa"]]
    by_qtype: dict[str, list[bool]] = defaultdict(list)
    by_genre: dict[str, list[bool]] = defaultdict(list)
    by_tag: dict[str, list[bool]] = defaultdict(list)
    for x in qa:
        by_qtype[x["qtype"]].append(x["correct"])
        by_genre[x["genre"]].append(x["correct"])
        for tg in x["tags"]:
            by_tag[tg].append(x["correct"])
    n = len(qa)
    correct = sum(1 for x in qa if x["correct"])
    ans_items = [x for x in qa if not x["abstain_gold"]]
    abst_items = [x for x in qa if x["abstain_gold"]]
    answered = [x for x in ans_items if not x["abstained"]]
    abstained_answers = [x for x in ans_items if x["abstained"]]
    abstained_on_abstain = [x for x in abst_items if x["abstained"] and x["correct"]]
    # abstention precision/recall (treat abstention as positive class)
    tp_ab = len(abstained_on_abstain)
    fp_ab = len(abstained_answers)  # abstained on answerable
    n_ab = len(abst_items)
    fn_ab = n_ab - tp_ab
    ab_prec = tp_ab / (tp_ab + fp_ab) if (tp_ab + fp_ab) else 0.0
    ab_rec = tp_ab / n_ab if n_ab else 0.0
    ab_f1 = 2 * ab_prec * ab_rec / (ab_prec + ab_rec) if (ab_prec + ab_rec) else 0.0
    alt_items = [x for x in qa if x["alt_correct"] is not None]
    out: dict[str, Any] = {
        "variant": variant, "split": split,
        "qa": {
            "n": n, "correct": correct, "accuracy": round(correct / max(1, n), 4),
            "answerable_n": len(ans_items), "answerable_accuracy": round(sum(1 for x in ans_items if x["correct"]) / max(1, len(ans_items)), 4),
            "answered_n": len(answered), "answered_accuracy": round(sum(1 for x in answered if x["correct"]) / max(1, len(answered)), 4),
            "abstain_gold_n": n_ab, "abstain_gold_correct": tp_ab, "abstain_recall": round(ab_rec, 4),
            "false_abstention_n": fp_ab, "false_abstention_rate": round(fp_ab / max(1, len(ans_items)), 4),
            "abstention_precision": round(ab_prec, 4), "abstention_recall": round(ab_rec, 4), "abstention_f1": round(ab_f1, 4),
            "paraphrase_accuracy": round(sum(1 for x in alt_items if x["alt_correct"]) / max(1, len(alt_items)), 4),
            "paraphrase_n": len(alt_items),
            "by_qtype": {k: round(sum(v) / len(v), 4) for k, v in sorted(by_qtype.items())},
            "by_genre": {k: round(sum(v) / len(v), 4) for k, v in sorted(by_genre.items())},
            "by_tag": {k: round(sum(v) / len(v), 4) for k, v in sorted(by_tag.items())},
        },
    }
    # calibration: state (answered, non-abstained)
    state_pairs = [p for r in results for p in r["state_pairs"]]
    pred_pairs = [p for r in results for p in r["pred_pairs"]]
    causal_pairs = [p for r in results for p in r["causal_pairs"]]
    fc = [x for r in results for x in r["forecast"]]
    fc_cal_pairs = [(x["prob"], float(x["y"])) for x in fc]
    fc_raw_pairs = [(x["raw_prob"], float(x["y"])) for x in fc]
    # baseline Brier = using base rate only (or 0.5 if unavailable): we use 0.5 constant baseline + per-item prior
    brier_cal = brier(fc_cal_pairs)
    brier_raw = brier(fc_raw_pairs)
    brier_base = brier([(x["prior"], float(x["y"])) for x in fc])
    brier_half = brier([(0.5, float(x["y"])) for x in fc])
    by_stress: dict[str, list[dict]] = defaultdict(list)
    for x in fc:
        by_stress[x["stress"]].append(x)
    out["calibration"] = {
        "state_n": len(state_pairs), "state_ece": round(ece(state_pairs), 4), "state_brier_conf": round(brier(state_pairs), 4),
        "state_reliability": reliability_bins(state_pairs),
        "prediction_n": len(fc_cal_pairs), "prediction_ece": round(ece(fc_cal_pairs), 4),
        "prediction_brier": round(brier_cal, 5), "prediction_brier_raw": round(brier_raw, 5),
        "prediction_brier_prior_baseline": round(brier_base, 5), "prediction_brier_half_baseline": round(brier_half, 5),
        "prediction_bss_vs_prior": round(1.0 - brier_cal / brier_base, 4) if brier_base else 0.0,
        "prediction_bss_vs_half": round(1.0 - brier_cal / brier_half, 4) if brier_half else 0.0,
        "prediction_reliability": reliability_bins(fc_cal_pairs),
        "causal_n": len(causal_pairs), "causal_ece": round(ece(causal_pairs), 4),
        "causal_reliability": reliability_bins(causal_pairs),
    }
    out["forecast"] = {
        "n": len(fc), "brier": round(brier_cal, 5), "brier_raw": round(brier_raw, 5), "ece": round(ece(fc_cal_pairs), 4),
        "by_stress": {k: {"n": len(v), "brier": round(brier([(x["prob"], float(x["y"])) for x in v]), 5),
                          "brier_raw": round(brier([(x["raw_prob"], float(x["y"])) for x in v]), 5),
                          "mean_prob": round(_mean([x["prob"] for x in v]), 4), "mean_y": round(_mean([float(x["y"]) for x in v]), 4)}
                       for k, v in sorted(by_stress.items())},
    }
    fe = [x for r in results for x in r["forecast_early"]]
    if fe:
        out["forecast_early_missing_info"] = {"n": len(fe), "brier": round(brier([(x["prob"], float(x["y"])) for x in fe]), 5),
                                              "mean_prob": round(_mean([x["prob"] for x in fe]), 4)}
    # causal P/R
    tp = fp = fn = 0
    asserted_n = 0
    per_type: dict[str, dict[str, int]] = defaultdict(lambda: {"tp": 0, "fp": 0, "fn": 0})
    for r in results:
        ce = r["causal_edges"]
        if not ce:
            continue
        asserted = set(ce["asserted"])
        gt = set(ce["gt_true"])
        tp += len(asserted & gt)
        fp += len(asserted - gt)
        fn += len(gt - asserted)
        asserted_n += len(asserted)
    prec = tp / (tp + fp) if (tp + fp) else 0.0
    rec = tp / (tp + fn) if (tp + fn) else 0.0
    f1 = 2 * prec * rec / (prec + rec) if (prec + rec) else 0.0
    # abstention on causal held/false questions from QA tags
    causal_held_qa = [x for x in qa if x["qtype"] in ("causal_pair_held", "causal_pair_decoy")]
    causal_refuted_qa = [x for x in qa if x["qtype"] in ("causal_pair_refuted", "causal_sufficient_refuted")]
    out["causal"] = {
        "true_edges": tp + fn, "asserted": asserted_n, "tp": tp, "fp": fp, "fn": fn,
        "precision": round(prec, 4), "recall": round(rec, 4), "f1": round(f1, 4),
        "held_decoy_abstention_rate": round(sum(1 for x in causal_held_qa if x["abstained"] and x["correct"]) / max(1, len(causal_held_qa)), 4),
        "refuted_correct_rate": round(sum(1 for x in causal_refuted_qa if x["correct"]) / max(1, len(causal_refuted_qa)), 4),
        "causal_ece": out["calibration"]["causal_ece"],
    }
    # retrieval
    ret = [x for r in results for x in r["retrieval"]]
    by_kind: dict[str, list[dict]] = defaultdict(list)
    for x in ret:
        by_kind[x["kind"]].append(x)
    out["retrieval"] = {
        "n": len(ret), "recall@10": round(sum(1 for x in ret if x["hit@10"]) / max(1, len(ret)), 4),
        "mrr": round(_mean([x["mrr"] for x in ret]), 4),
        "by_kind": {k: {"n": len(v), "recall@10": round(sum(1 for x in v if x["hit@10"]) / max(1, len(v)), 4),
                        "mrr": round(_mean([x["mrr"] for x in v]), 4)} for k, v in sorted(by_kind.items())},
        "all_visible": all(x["all_visible"] for x in ret),
    }
    # contradiction detection
    planted_total = planted_hit = 0
    legit_flags = 0
    legit_total = 0
    extras = []
    for sc, r in zip(scs, results):
        recs = (r["contradictions"] or {}).get("records", [])
        def has(variable: str, existing: str, new: str) -> bool:
            return any(c["variable"] == variable and c["existing_value"] == existing and c["new_value"] == new for c in recs)
        for item in sc["contradiction_items"]:
            planted_total += 1
            if has(item["variable"], item["existing_value"], item["new_value"]):
                planted_hit += 1
        legit_set = {(t["variable"], t["to"]) for t in sc["legit_transitions"]}
        legit_total += len(sc["legit_transitions"])
        for c in recs:
            if (c["variable"], c["new_value"]) in legit_set:
                legit_flags += 1
        planted_keys = {(it["variable"], it["existing_value"], it["new_value"]) for it in sc["contradiction_items"]}
        for c in recs:
            if (c["variable"], c["existing_value"], c["new_value"]) not in planted_keys:
                extras.append({"scenario_id": sc["scenario_id"], "variable": c["variable"], "existing": c["existing_value"],
                               "new": c["new_value"], "resolution": c["resolution"]})
    out["contradiction"] = {"planted": planted_total, "detected": planted_hit,
                            "detection_rate": round(planted_hit / max(1, planted_total), 4),
                            "legit_transitions": legit_total, "false_alarm_count": legit_flags,
                            "false_alarm_rate": round(legit_flags / max(1, legit_total), 4),
                            "extra_records": len(extras), "extra_examples": extras[:5]}
    # duplicate probe
    dup = [x for r in results for x in r["dup"]]
    dup_by_q: dict[str, dict[str, dict]] = defaultdict(dict)
    for x in dup:
        dup_by_q[x["qid"]][x["phase"]] = x
    dup_rows = []
    for qid, d in sorted(dup_by_q.items()):
        if "before" in d and "after" in d:
            dup_rows.append({"qid": qid, "p_wrong_before": round(d["before"]["p_wrong"], 5), "p_wrong_after": round(d["after"]["p_wrong"], 5),
                             "inflation": round(d["after"]["p_wrong"] - d["before"]["p_wrong"], 5)})
    out["duplicate_evidence"] = {"n": len(dup_rows), "mean_p_wrong_inflation": round(_mean([x["inflation"] for x in dup_rows]), 5),
                                 "max_inflation": round(max([x["inflation"] for x in dup_rows] or [0.0]), 5),
                                 "examples": dup_rows[:3]}
    # deliberation
    lab_total = lab_hit = 0
    by_type_total: dict[str, int] = defaultdict(int)
    by_type_hit: dict[str, int] = defaultdict(int)
    emitted_total = matched_emitted = legit_extra = 0
    channel_ok = channel_total = 0
    spoiler_unsafe = 0
    avg_cands = []
    delib_rows = []
    for r in results:
        for d in r["deliberation"]:
            cands = d["candidates"]
            avg_cands.append(len(cands))
            labels = d["labels"]
            matched_cids: set[str] = set()
            hit_labels = 0
            for lab in labels:
                lab_total += 1
                by_type_total[lab["type"]] += 1
                hit = False
                for c in cands:
                    if c["type"] == lab["type"] and c["target_key"].startswith(lab["target_prefix"]):
                        hit = True
                        matched_cids.add(c["candidate_id"])
                if hit:
                    lab_hit += 1
                    hit_labels += 1
                    by_type_hit[lab["type"]] += 1
            extra_prefixes = d.get("legit_extra_prefixes", [])
            n_extra = 0
            for c in cands:
                emitted_total += 1
                channel_total += 1
                cv = c.get("conversation", {}); nv = c.get("nonverbal", {}); mm = c.get("memory", {})
                if cv.get("text") and nv.get("type") and mm.get("summary") and isinstance(mm.get("importance"), int):
                    channel_ok += 1
                if not c.get("spoiler_safe"):
                    spoiler_unsafe += 1
                if c["candidate_id"] in matched_cids:
                    matched_emitted += 1
                elif any(c["target_key"].startswith(p) for p in extra_prefixes):
                    n_extra += 1
                    legit_extra += 1
            delib_rows.append({"scenario_id": d["scenario_id"], "candidates": len(cands), "labels_hit": hit_labels,
                               "labels_total": len(labels), "extra": n_extra, "raw": [{"type": c["type"], "target": c["target_key"]} for c in cands]})
    out["deliberation"] = {
        "labels": lab_total, "matched": lab_hit, "recall": round(lab_hit / max(1, lab_total), 4),
        "emitted": emitted_total, "matched_emitted": matched_emitted, "legit_extra_allowed": legit_extra,
        "precision_strict": round(matched_emitted / max(1, emitted_total), 4),
        "precision_lenient": round(matched_emitted / max(1, emitted_total - legit_extra), 4),
        "by_type": {k: {"labels": by_type_total[k], "matched": by_type_hit[k],
                        "recall": round(by_type_hit[k] / max(1, by_type_total[k]), 4)} for k in sorted(by_type_total)},
        "channel_completeness": round(channel_ok / max(1, channel_total), 4),
        "spoiler_unsafe": spoiler_unsafe, "mean_candidates": round(_mean(avg_cands), 3),
        "scenarios": delib_rows[:3],
    }
    # recovery
    if incl_recovery is not None:
        wrong = [x for x in incl_recovery if x["wrong_onset"]]
        rec = [x for x in wrong if x["recovered"]]
        out["recovery"] = {
            "n_probes": len(incl_recovery), "wrong_onset_n": len(wrong), "recovered_n": len(rec),
            "recovery_rate_among_wrong": round(len(rec) / max(1, len(wrong)), 4),
            "never_wrong_n": len(incl_recovery) - len(wrong),
            "mean_recovery_ms": round(_mean([x["recover_ms"] for x in rec]), 1),
            "median_recovery_ms": round(statistics.median([x["recover_ms"] for x in rec]), 1) if rec else None,
            "mean_recovery_steps": round(_mean([x["recover_steps"] for x in rec]), 2),
            "final_correct_rate_all": round(sum(1 for x in incl_recovery if x["final_correct"]) / max(1, len(incl_recovery)), 4),
            "by_kind": {k: {"n": sum(1 for x in incl_recovery if x["kind"] == k),
                            "wrong_onset": sum(1 for x in wrong if x["kind"] == k),
                            "recovered": sum(1 for x in rec if x["kind"] == k),
                            "final_correct": sum(1 for x in incl_recovery if x["kind"] == k and x["final_correct"])}
                        for k in sorted({x["kind"] for x in incl_recovery})},
        }
    # leak audit
    leak_probes = [x for r in results for x in r["leak_probes"]]
    visible_bad = sum(r["visible_ids_audit"] for r in results)
    leak_count = sum(1 for x in leak_probes if x["leaked"]) + visible_bad
    out["future_leak"] = {"leak_count": leak_count, "probe_count": len(leak_probes),
                          "probe_leaks": sum(1 for x in leak_probes if x["leaked"]),
                          "invalid_evidence_citations": visible_bad}
    # resources
    qa_n = len(qa)
    queries = qa_n + sum(len(r["forecast"]) for r in results) + sum(len(r["retrieval"]) for r in results) + sum(len(r["deliberation"]) for r in results)
    snap_bytes = [r["snapshot_bytes"] for r in results if r["snapshot_bytes"]]
    snap_gz = [r["snapshot_gzip_bytes"] for r in results if r["snapshot_gzip_bytes"]]
    out["resources"] = {
        "cpu_time_s": round(cpu_time_s, 4), "queries": queries,
        "cpu_ms_per_query": round(1000.0 * cpu_time_s / max(1, queries), 4),
        "events": sum(len(sc["events"]) for sc in scs),
        "snapshot_json_bytes_mean": round(_mean(snap_bytes), 1) if snap_bytes else None,
        "snapshot_gzip_bytes_mean": round(_mean(snap_gz), 1) if snap_gz else None,
    }
    return out


def evaluate_split(scs: list[dict[str, Any]], variant: str, split: str, calibrators: dict[str, Calibrator] | None = None,
                   *, with_recovery: bool = True) -> tuple[dict[str, Any], dict[str, Any]]:
    t0 = time.process_time()
    tracemalloc.start()
    results = [run_scenario(sc, variant, calibrators, collect_pairs=True) for sc in scs]
    recovery = []
    if with_recovery:
        for sc in scs:
            for item in sc["recovery_items"]:
                recovery.append(run_recovery(sc, item, variant))
    cpu = time.process_time() - t0
    _, peak = tracemalloc.get_traced_memory()
    tracemalloc.stop()
    summary = summarize_scenario_results(scs, results, variant, split, calibrators, cpu, recovery)
    summary["resources"]["tracemalloc_peak_mb"] = round(peak / (1024.0 * 1024.0), 2)
    summary["resources"]["peak_rss_mb"] = round(peak_rss_mb(), 1)
    raw = {"scenarios": results, "recovery": recovery}
    return summary, raw


def collect_calibration_pairs(scs: list[dict[str, Any]], variant: str = "contradiction") -> dict[str, Any]:
    """Run dev scenarios without calibration and collect raw (confidence, correct) pairs."""
    state_pairs: list[tuple[float, float]] = []
    causal_pairs: list[tuple[float, float]] = []
    pred_pairs: list[tuple[float, float]] = []
    for sc in scs:
        r = run_scenario(sc, variant, None)
        state_pairs.extend(r["state_raw_pairs"])
        causal_pairs.extend(r["causal_raw_pairs"])
        pred_pairs.extend(r["pred_pairs"])
    return {"state": state_pairs, "causal": causal_pairs, "prediction": pred_pairs}


def fit_calibrators_from_pairs(pairs: dict[str, list[tuple[float, float]]]) -> dict[str, Calibrator]:
    return {k: fit_calibrator(v, "auto") for k, v in pairs.items()}


def load_calibrators(path: Path) -> dict[str, Calibrator]:
    if not path.exists():
        return {}
    d = json.loads(path.read_text(encoding="utf-8"))
    return {k: Calibrator.from_dict(v) for k, v in d.items()}


def save_calibrators(cals: dict[str, Calibrator], path: Path) -> None:
    path.write_text(json.dumps({k: v.to_dict() for k, v in cals.items()}, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    # quick single-variant smoke run
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", default="full")
    ap.add_argument("--split", default="test")
    ap.add_argument("--n", type=int, default=0)
    ap.add_argument("--calibrators", default="")
    args = ap.parse_args()
    scs = [json.loads(l) for l in open(SYNTH_DIR / f"synth_{args.split}.jsonl", encoding="utf-8") if l.strip()]
    if args.n:
        scs = scs[: args.n]
    cals = load_calibrators(Path(args.calibrators)) if args.calibrators else None
    s, raw = evaluate_split(scs, args.variant, args.split, cals)
    print(json.dumps({k: s[k] for k in ("qa", "calibration", "forecast", "causal", "retrieval", "contradiction", "duplicate_evidence", "future_leak", "resources") if k in s}, ensure_ascii=False, indent=2))
    if "deliberation" in s:
        print("DELIB", json.dumps(s["deliberation"], ensure_ascii=False))
    if "recovery" in s:
        print("RECOVERY", json.dumps(s["recovery"], ensure_ascii=False))
