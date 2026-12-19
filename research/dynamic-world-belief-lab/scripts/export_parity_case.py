#!/usr/bin/env python3
"""Exports the Python/Java parity fixture (synthetic test000, variant=full) and Python expected outputs."""
from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.engine import WorldModelEngine

RESULTS = ROOT / "results"


def norm_target(tk: str) -> str:
    return "cannot_judge_causal|*" if tk.startswith("cannot_judge_causal|") else tk


def main() -> int:
    sc = json.loads(open(ROOT / "data" / "synth" / "synth_test.jsonl", encoding="utf-8").readline())
    A, B, C, D = sc["entities"]["persons"]
    places = sc["entities"]["places"]
    objects = sc["entities"]["objects"]
    topics = sc["entities"]["topics"]  # T1,T2,T3,T_INFER,T_RETRACT,T_DEDUP,T_RO,T_SA,T_CONC
    T1, T2, T3, T_INF, T_RET, T_DED, T_RO, T_SA, T_CONC = topics
    events = sc["events"]
    eng = WorldModelEngine("full", auto_extract_origins=())
    eng.ingest_all(events)
    INF = 10 ** 15
    variants = list(dict.fromkeys(topics))
    probes = []
    def add(var: str, now: int) -> None:
        probes.append({"variable": var, "now_ms": int(now)})
    for tm in (220000, 400000): add(f"topic:{T3}", tm)
    for tm in (151000, 159000, 180000, 260000): add(f"topic:{T_DED}", tm)
    for tm in (180000, 220000, 400000): add(f"topic:{T_RET}", tm)
    for tm in (260000, 400000):
        add(f"topic:{T1}", tm); add(f"topic:{T2}", tm); add(f"topic:{T_INF}", tm); add(f"topic:{T_RO}", tm)
    for tm in (400000,): add(f"topic:{T_SA}", tm); add(f"topic:{T_CONC}", tm)
    add(f"location:{A}", 130000); add(f"location:{B}", 260000); add(f"location:{B}", 370000)
    add(f"location:{C}", 320000); add(f"location:{C}", 380000); add(f"location:{D}", 860000)
    add(f"emotion:{A}", 250000); add(f"possession:{objects[0]}", 250000); add(f"member_of:{A}", 250000)
    pair = sorted([A, B])
    add(f"relation:{pair[0]}|{pair[1]}", 200000); add(f"relation:{pair[0]}|{pair[1]}", 420000)
    # dedupe probe list keeping order
    seen = set(); uniq = []
    for p in probes:
        k = (p["variable"], p["now_ms"])
        if k not in seen:
            seen.add(k); uniq.append(p)
    probes = uniq

    # ---- expected outputs ----
    belief_rows = []
    for p in probes:
        r = eng.beliefs.current(p["variable"], p["now_ms"], INF)
        post = {k: round(v, 8) for k, v in sorted(r.posterior.items())}
        belief_rows.append({"variable": p["variable"], "now_ms": p["now_ms"], "value": r.value, "status": r.status.value,
                            "confidence": round(r.confidence, 8), "duplicate_count": len(r.duplicate_evidence_ids),
                            "map_value": r.map_value, "posterior": post})
    cev = eng.causal.evaluate(300000, INF, eng.retracted(300000))
    causal_rows = []
    for e in cev["edges"]:
        causal_rows.append({"cause": e["cause_label"], "effect": e["effect_label"], "status": e["status"],
                            "posterior": round(e["posterior"], 8), "asserted": bool(e["status"] in ("supported", "stated_goal") and e["posterior"] >= eng.causal_config.assert_threshold),
                            "confounded": bool(e["confounded_by"]), "necessary": e["necessary"], "sufficient": e["sufficient"]})
    causal_rows.sort(key=lambda r: (r["cause"], r["effect"]))
    forecast_rows = []
    fc_probes = [{"pid": f["proposition_id"], "now_ms": 480000} for f in sc["forecast_items"]]
    fc_probes.append({"pid": sc["forecast_items"][0]["proposition_id"], "now_ms": 20000})
    for p in fc_probes:
        fr = eng.forecast(p["pid"], p["now_ms"])
        forecast_rows.append({"pid": p["pid"], "now_ms": p["now_ms"], "prob": round(fr.probability, 8), "raw_prob": round(fr.raw_probability, 8),
                              "resolved": fr.resolved, "revision_count": fr.revision_count, "independent_n": len(fr.independent_evidence_ids)})
    pred_rows = []
    for who, now, which in [("A", 300000, "initial"), ("A", 300000, "latest"), ("B", 300000, "initial"), ("B", 300000, "latest"), ("B", 400000, "latest")]:
        r = eng.ledger.initial(who, now, INF) if which == "initial" else eng.ledger.latest(who, now, INF)
        pred_rows.append({"predictor": who, "now_ms": now, "which": which,
                          "prediction_id": None if r is None else r.prediction_id, "proposition": None if r is None else r.proposition,
                          "status": None if r is None else r.status, "actual": None if r is None else r.actual,
                          "brier": None if r is None or r.brier is None else round(r.brier, 8), "probability": None if r is None else round(r.probability, 8)})
    open_hints = sorted(q.text for q in eng.foresight.open_questions(300000, "hint"))
    res = eng.foresight.resolved(sc["entities"]["hint"], 700000)
    foresight = {"open_hint_texts": open_hints, "resolved_text": None if res is None else res["resolution_text"]}
    delib = sorted(f"{c['type']} :: {norm_target(c['target_key'])}" for c in eng.deliberation_candidates(400000))
    ri = sc["retrieval_items"][0]
    ranked = eng.retrieve_foreshadow(ri["query_text"], 700000, 10, entities=ri["query_entities"])
    retrieval = {"top1": ranked[0]["event_id"] if ranked else None, "gold_in_top10": any(h["event_id"] == ri["gold_setup_event_id"] for h in ranked)}
    summary = {"error_count_400000": len(eng.ledger.recent_errors(400000, 50)), "event_count": len(eng.events), "graph_nodes": len(eng.graph.nodes)}
    expected = {"variant": "full", "belief_probes": belief_rows, "causal_edges": causal_rows, "forecasts": forecast_rows,
                "predictions": pred_rows, "foresight": foresight, "deliberation_targets": delib, "retrieval": retrieval, "summary": summary}
    case = {"variant": "full", "scenario_id": sc["scenario_id"], "events": events,
            "belief_probes": probes, "causal_now_ms": 300000, "forecast_probes": fc_probes, "prediction_probes": [
                {"predictor": who, "now_ms": now, "which": which} for who, now, which in [("A", 300000, "initial"), ("A", 300000, "latest"), ("B", 300000, "initial"), ("B", 300000, "latest"), ("B", 400000, "latest")]],
            "foresight_open_now_ms": 300000, "foresight_resolve_now_ms": 700000, "foresight_resolve_label": sc["entities"]["hint"],
            "deliberation_now_ms": 400000, "retrieval_now_ms": 700000, "retrieval_query": ri["query_text"], "retrieval_entities": ri["query_entities"],
            "retrieval_gold": ri["gold_setup_event_id"]}
    (ROOT / "data" / "parity_case.json").write_text(json.dumps(case, ensure_ascii=False, indent=1) + "\n", encoding="utf-8", newline="\n")
    RESULTS.mkdir(exist_ok=True)
    (RESULTS / "parity_expected.json").write_text(json.dumps(expected, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print("parity case exported: events", len(events), "belief probes", len(probes), "causal edges", len(causal_rows), "forecasts", len(forecast_rows), "delib", len(delib))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
