"""Evaluation on hand-authored structured annotations of four Aozora Bunko public-domain works."""
from __future__ import annotations

import gzip
import json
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

from dwb.calibration import Calibrator
from dwb.engine import WorldModelEngine
from dwb.query import option_match
from evaluate_synth import _make_engine, peak_rss_mb, current_rss_mb

AOZORA = ROOT / "data" / "aozora"


def load_works() -> list[dict[str, Any]]:
    manifest = json.loads((AOZORA / "aozora_manifest.json").read_text(encoding="utf-8"))
    return [json.loads((AOZORA / w["annotation_file"]).read_text(encoding="utf-8")) for w in manifest["works"]]


def run_work(work: dict[str, Any], variant: str, calibrators: dict[str, Calibrator] | None = None) -> dict[str, Any]:
    eng = _make_engine(variant, calibrators)
    events = sorted(work["events"], key=lambda e: (int(e.get("available_ms", e["media_ms"])), int(e["media_ms"]), e["event_id"]))
    qas_by_t: dict[int, list[dict]] = defaultdict(list)
    for q in work["qas"]:
        qas_by_t[int(q["now_ms"])].append(q)
    ret_by_t: dict[int, list[dict]] = defaultdict(list)
    for r in work.get("retrieval_items", []):
        ret_by_t[int(r["query_now_ms"])].append(r)
    leak_by_t: dict[int, list[dict]] = defaultdict(list)
    for p in work.get("leak_probes", []):
        leak_by_t[int(p["now_ms"])].append(p)
    delib_t = work.get("deliberation_now_ms")
    times = sorted(set(list(qas_by_t) + list(ret_by_t) + list(leak_by_t) + ([int(delib_t)] if delib_t else [])))
    qa_rows, ret_rows, leak_rows, delib = [], [], [], None
    ev_idx = 0
    snap = None
    for t in times:
        while ev_idx < len(events) and int(events[ev_idx].get("available_ms", events[ev_idx]["media_ms"])) <= t:
            eng.ingest(events[ev_idx]); ev_idx += 1
        visible = {e["event_id"] for e in events[:ev_idx]}
        for q in qas_by_t.get(t, []):
            ans = eng.answer_question(q["question"], q["options"], t, q["cap_ms"])
            pred = option_match(ans.text, q["options"])
            ans_alt = eng.answer_question(q["alt_question"], q["options"], t, q["cap_ms"])
            alt_ok = option_match(ans_alt.text, q["options"]) == q["gold_index"]
            bad_ev = [e for e in ans.evidence_ids if e and e not in visible]
            qa_rows.append({
                "qid": q["qid"], "work_id": work["work_id"], "genre": work["genre"], "qtype": q["qtype"], "tags": q["tags"],
                "now_ms": t, "question": q["question"], "gold_answer": q["gold_answer"], "answer_text": ans.text,
                "correct": pred == q["gold_index"], "alt_correct": alt_ok, "pred": pred, "gold_index": q["gold_index"],
                "abstained": bool(ans.abstained), "abstain_gold": bool(q["abstain_gold"]), "raw_confidence": ans.raw_confidence,
                "confidence": ans.confidence, "status": ans.status, "query_kind": ans.query_kind,
                "abstain_reason": ans.details.get("abstain_reason"), "evidence_ids": list(ans.evidence_ids),
                "bad_evidence_ids": bad_ev,
            })
        for r in ret_by_t.get(t, []):
            ranked = eng.retrieve_foreshadow(r["query_text"], t, top_k=10, entities=r.get("query_entities", []))
            ids = [c["event_id"] for c in ranked]
            rank = (ids.index(r["gold_setup_event_id"]) + 1) if r["gold_setup_event_id"] in ids else None
            ret_rows.append({"qid": r["qid"], "work_id": work["work_id"], "hit@10": rank is not None, "rank": rank,
                             "mrr": (1.0 / rank) if rank else 0.0, "top_ids": ids[:5]})
        for p in leak_by_t.get(t, []):
            ans = eng.answer_question(p["question"], None, t)
            leaked = any(txt and txt in (ans.text or "") for txt in p["hidden_future_texts"])
            bad_ev = [e for e in ans.evidence_ids if e and e not in visible]
            leak_rows.append({"qid": p["qid"], "answer": ans.text, "abstained": ans.abstained, "leaked": bool(leaked or bad_ev),
                              "bad_evidence_ids": bad_ev, "evidence_ids": list(ans.evidence_ids)})
        if delib_t and t == int(delib_t):
            delib = eng.deliberation_candidates(t)
    # final snapshot (at last QA time, or last event)
    snap_t = max(times) if times else max((int(e.get("available_ms", e["media_ms"])) for e in events), default=0)
    snap_json = eng.to_json(snap_t)
    beliefs = eng.belief_snapshot(snap_t)
    causal = eng.causal_snapshot(snap_t)
    return {"qa": qa_rows, "retrieval": ret_rows, "leak_probes": leak_rows, "deliberation": delib,
            "snapshot_bytes": len(snap_json.encode("utf-8")), "snapshot_gzip_bytes": len(gzip.compress(snap_json.encode("utf-8"))),
            "final_beliefs": {k: v for k, v in beliefs["beliefs"].items() if v["evidence_ids"]},
            "causal_edges": [{"cause": e["cause_label"], "effect": e["effect_label"], "status": e["status"], "posterior": e["posterior"],
                              "necessary": e["necessary"], "sufficient": e["sufficient"]} for e in causal["edges"]],
            "contradictions": beliefs["contradictions"]}


def summarize(work_results: dict[str, dict[str, Any]], variant: str, calibrators_used: bool, cpu: float) -> dict[str, Any]:
    qa = [q for w in work_results.values() for q in w["qa"]]
    n = len(qa)
    correct = sum(1 for q in qa if q["correct"])
    ans_items = [q for q in qa if not q["abstain_gold"]]
    abst_items = [q for q in qa if q["abstain_gold"]]
    answered = [q for q in ans_items if not q["abstained"]]
    fp_ab = len([q for q in ans_items if q["abstained"]])
    tp_ab = len([q for q in abst_items if q["abstained"] and q["correct"]])
    ab_prec = tp_ab / (tp_ab + fp_ab) if (tp_ab + fp_ab) else 0.0
    ab_rec = tp_ab / len(abst_items) if abst_items else 0.0
    by_work: dict[str, list[bool]] = defaultdict(list)
    by_qtype: dict[str, list[bool]] = defaultdict(list)
    by_tag: dict[str, list[bool]] = defaultdict(list)
    for q in qa:
        by_work[q["work_id"]].append(q["correct"]); by_qtype[q["qtype"]].append(q["correct"])
        for tg in q["tags"]:
            by_tag[tg].append(q["correct"])
    ret = [r for w in work_results.values() for r in w["retrieval"]]
    leaks = [l for w in work_results.values() for l in w["leak_probes"]]
    bad_ev = sum(len(q["bad_evidence_ids"]) for q in qa) + sum(len(l["bad_evidence_ids"]) for l in leaks)
    gen_titles = {w: json.loads((AOZORA / f"{w}.json").read_text(encoding="utf-8"))["title"] for w in work_results}
    return {
        "variant": variant, "calibrators_used": calibrators_used,
        "qa": {"n": n, "correct": correct, "accuracy": round(correct / max(1, n), 4),
               "answerable_n": len(ans_items), "answerable_accuracy": round(sum(1 for q in ans_items if q["correct"]) / max(1, len(ans_items)), 4),
               "answered_n": len(answered), "answered_accuracy": round(sum(1 for q in answered if q["correct"]) / max(1, len(answered)), 4),
               "abstain_gold_n": len(abst_items), "abstain_recall": round(ab_rec, 4), "abstention_precision": round(ab_prec, 4),
               "false_abstention_rate": round(fp_ab / max(1, len(ans_items)), 4),
               "paraphrase_accuracy": round(sum(1 for q in qa if q["alt_correct"]) / max(1, n), 4),
               "by_work": {k: {"title": gen_titles.get(k, k), "n": len(v), "accuracy": round(sum(v) / len(v), 4)} for k, v in sorted(by_work.items())},
               "by_qtype": {k: {"n": len(v), "accuracy": round(sum(v) / len(v), 4)} for k, v in sorted(by_qtype.items())},
               "by_tag": {k: round(sum(v) / len(v), 4) for k, v in sorted(by_tag.items())}},
        "retrieval": {"n": len(ret), "recall@10": round(sum(1 for r in ret if r["hit@10"]) / max(1, len(ret)), 4),
                      "mrr": round(sum(r["mrr"] for r in ret) / max(1, len(ret)), 4)},
        "future_leak": {"leak_count": sum(1 for l in leaks if l["leaked"]) + bad_ev, "probe_count": len(leaks),
                        "probe_leaks": sum(1 for l in leaks if l["leaked"]), "invalid_evidence_citations": bad_ev},
        "resources": {"cpu_time_s": round(cpu, 4), "cpu_ms_per_qa": round(1000.0 * cpu / max(1, n), 4),
                      "snapshot_json_bytes_total": sum(w["snapshot_bytes"] for w in work_results.values()),
                      "snapshot_gzip_bytes_total": sum(w["snapshot_gzip_bytes"] for w in work_results.values()),
                      "peak_rss_mb": round(peak_rss_mb(), 1)},
        "per_work_details": {k: {"qa_errors": [f"{q['qtype']}:{q['answer_text']}!={q['gold_answer']}" for q in w["qa"] if not q["correct"] or not q["alt_correct"]],
                                 "final_beliefs_n": len(w["final_beliefs"]), "contradictions": len(w["contradictions"]),
                                 "causal_edges": [{kk: e[kk] for kk in ("cause", "effect", "status", "posterior")} for e in w["causal_edges"] if e["status"] in ("supported", "stated_goal", "candidate")],
                                 "deliberation_candidates": [{"type": c["type"], "target": c["target_key"], "conversation": c["conversation"]["text"],
                                                              "nonverbal": c["nonverbal"]["type"], "memory_importance": c["memory"]["importance"]} for c in (w["deliberation"] or [])]}
                                for k, w in work_results.items()},
    }


def evaluate_aozora(variant: str, calibrators: dict[str, Calibrator] | None = None) -> tuple[dict[str, Any], dict[str, dict[str, Any]]]:
    works = load_works()
    cals = calibrators if variant in ("calibrated", "full", "full_without_causal_guard") else None
    t0 = time.process_time()
    wr = {w["work_id"]: run_work(w, variant, cals) for w in works}
    cpu = time.process_time() - t0
    return summarize(wr, variant, bool(cals), cpu), wr


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", default="full")
    ap.add_argument("--calibrators", default="")
    args = ap.parse_args()
    cals = None
    if args.calibrators:
        from evaluate_synth import load_calibrators
        cals = load_calibrators(Path(args.calibrators))
    s, wr = evaluate_aozora(args.variant, cals)
    print(json.dumps({k: s[k] for k in ("variant", "qa", "retrieval", "future_leak", "resources")}, ensure_ascii=False, indent=2))
    for k, d in s["per_work_details"].items():
        print(k, "errors:", d["qa_errors"], "| delib:", [c["type"] + ":" + c["conversation"][:36] for c in d["deliberation_candidates"]])
