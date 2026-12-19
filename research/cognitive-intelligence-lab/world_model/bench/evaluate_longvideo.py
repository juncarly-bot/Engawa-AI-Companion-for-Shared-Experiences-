"""Evaluation on the Long-Video Teacher Lab structured narrative events (12 fixtures, 215 events).

Teacher-VLM labels are used as a weak proxy (no human ground truth): teacher `causal_link`,
`foreshadow_hint` and `prediction` events are compared with what the world-model engine extracts
and holds.  All fixture events are availability-filtered at prefix audit times to verify spoiler safety.
"""
from __future__ import annotations

import gzip
import json
import sys
import time
from collections import Counter, defaultdict
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))
if str(ROOT / "bench") not in sys.path:
    sys.path.insert(0, str(ROOT / "bench"))

from dwb.engine import WorldModelEngine
from dwb.schema import from_narrative_event
from dwb.text import normalize

LV_DIR = ROOT / "data" / "long_video"


def load_fixtures() -> list[dict[str, Any]]:
    out = []
    for p in sorted(LV_DIR.glob("*.narrative.jsonl")):
        evs = [json.loads(l) for l in open(p, encoding="utf-8") if l.strip()]
        video = p.name.split("__")[0]
        mode = "chunked" if "__chunked" in p.name else "single"
        out.append({"file": p.name, "video_id": video, "mode": mode, "events": evs})
    return out


def run_fixture(fx: dict[str, Any], variant: str) -> dict[str, Any]:
    eng = WorldModelEngine(variant, auto_extract_origins=("long_video",))
    originals = [from_narrative_event(e) for e in fx["events"]]
    originals.sort(key=lambda e: e.key())
    for ev in originals:
        eng.ingest(ev)
    now = max((e.available_time for e in originals), default=0)
    cap = 10 ** 15
    snap = eng.snapshot(now, cap, include_deliberation=True)
    snap_json = json.dumps(snap, ensure_ascii=False)
    cev = eng.causal.evaluate(now, cap, eng.retracted(now))
    teacher_causal = [e for e in fx["events"] if e["event_type"] == "causal_link"]
    teacher_hint = [e for e in fx["events"] if e["event_type"] == "foreshadow_hint"]
    teacher_pred = [e for e in fx["events"] if e["event_type"] == "prediction"]
    teacher_ids = {e["event_id"] for e in teacher_causal}
    cue_events = [ev for ev in eng.all_events.values() if "~cue" in ev.event_id]
    cue_parent = {ev.event_id: (ev.derived_from[0] if ev.derived_from else "") for ev in cue_events}
    # teacher causal links covered by any parsed edge (original teacher event is evidence of an edge)
    covered_teacher = []
    edge_rows = []
    for e in cev["edges"]:
        ev_ids = set(e["evidence_ids"])
        t_support = sorted(ev_ids & teacher_ids)
        cue_support = sorted(eid for eid in ev_ids if "~cue" in eid)
        if t_support:
            covered_teacher.extend(t_support)
        edge_rows.append({
            "candidate_id": e["candidate_id"], "cause": e["cause_label"], "effect": e["effect_label"], "status": e["status"],
            "posterior": e["posterior"], "asserted": e["status"] in ("supported", "stated_goal") and e["posterior"] >= eng.causal_config.assert_threshold,
            "teacher_causal_event_ids": t_support,
            "cue_events": [{"cue_id": cid, "parent_event_id": cue_parent.get(cid, ""), "parent_narrative_type": next((x["event_type"] for x in fx["events"] if x["event_id"] == cue_parent.get(cid)), "")} for cid in cue_support],
            "evidence_ids": sorted(ev_ids), "root_count": e["root_count"],
            "duplicate_evidence_ids": e["duplicate_evidence_ids"],
        })
    # visibility audit at prefix times: ingest all events first, then snapshot at earlier times
    leaks = []
    eng_all = WorldModelEngine(variant, auto_extract_origins=("long_video",))
    for ev in originals:
        eng_all.ingest(ev)
    prefix_audits = []
    medias = sorted({e.media_ms for e in originals})
    for frac in (0.34, 0.67, 0.9):
        t = medias[min(len(medias) - 1, int(frac * (len(medias) - 1)))]
        # visible set by availability
        visible_ids = {e.event_id for e in originals if e.available_time <= t}
        s = eng_all.snapshot(t, cap, include_deliberation=True)
        viol = 0
        viol += sum(1 for ev in s["events"] if ev["available_ms"] > t)
        for r in s["scene_graph"]["relations"]:
            if r["available_ms"] > t or any(eid in eng_all.all_events and eng_all.all_events[eid].available_time > t for eid in r["evidence_event_ids"]):
                viol += 1
        for ce in s["causal"]["edges"]:
            if any(eid in eng_all.all_events and eng_all.all_events[eid].available_time > t for eid in ce["evidence_ids"]):
                viol += 1
        for p in s["predictions"]["predictions"]:
            if p["available_ms"] > t:
                viol += 1
        for q in s["foresight"]["questions"]:
            if q["available_ms"] > t or (q.get("resolved_ms") is not None and q["resolved_ms"] > t):
                viol += 1
        for c in s["deliberation"]:
            if any(eid in eng_all.all_events and eng_all.all_events[eid].available_time > t for eid in c["evidence_ids"]):
                viol += 1
        prefix_audits.append({"now_ms": t, "visible_events": len(visible_ids), "violations": viol,
                              "open_questions": len(s["foresight"]["open"]), "deliberation": len(s["deliberation"])})
        leaks.append(viol)
    hints_registered = [q.opened_event_id for q in eng.foresight.questions.values() if q.kind == "hint"]
    return {
        "file": fx["file"], "video_id": fx["video_id"], "mode": fx["mode"], "events": len(fx["events"]),
        "nodes": Counter(n["type"] for n in snap["scene_graph"]["nodes"]),
        "relations": Counter(r["type"] for r in snap["scene_graph"]["relations"]),
        "relations_total": len(snap["scene_graph"]["relations"]),
        "causal_edges": edge_rows, "teacher_causal_ids": sorted(teacher_ids), "covered_teacher_causal_ids": sorted(set(covered_teacher)),
        "teacher_causal_coverage": f"{len(set(covered_teacher))}/{len(teacher_ids)}",
        "cue_events": [{"cue_id": ev.event_id, "parent_event_id": cue_parent.get(ev.event_id, ""), "cause": ev.attrs.get("cause"), "effect": ev.attrs.get("effect"), "pattern": ev.attrs.get("cue_pattern")} for ev in cue_events],
        "hints_registered": hints_registered, "teacher_hints": [e["event_id"] for e in teacher_hint],
        "predictions_registered": len(eng.prediction_snapshot(now)["predictions"]), "teacher_predictions": [e["event_id"] for e in teacher_pred],
        "open_questions": [q.text for q in eng.foresight.open_questions(now)],
        "deliberation": snap["deliberation"],
        "belief_variables": len(eng.beliefs.items), "contradictions": len(eng.beliefs.contradictions),
        "prefix_audits": prefix_audits, "visibility_violations": sum(leaks),
        "snapshot_json_bytes": len(snap_json.encode("utf-8")), "snapshot_gzip_bytes": len(gzip.compress(snap_json.encode("utf-8"))),
        "final_now_ms": now,
    }


def evaluate_longvideo(variant: str) -> dict[str, Any]:
    fixtures = load_fixtures()
    t0 = time.process_time()
    rows = [run_fixture(fx, variant) for fx in fixtures]
    cpu = time.process_time() - t0
    node_totals: Counter = Counter()
    rel_totals: Counter = Counter()
    for r in rows:
        node_totals.update(r["nodes"]); rel_totals.update(r["relations"])
    teacher_causal = sum(len(r["teacher_causal_ids"]) for r in rows)
    covered = sum(len(r["covered_teacher_causal_ids"]) for r in rows)
    edges = [e for r in rows for e in r["causal_edges"]]
    asserted = [e for e in edges if e["asserted"]]
    teacher_edges = [e for e in edges if e["teacher_causal_event_ids"]]
    cue_edges = [e for e in edges if e["cue_events"]]
    chunked = [r for r in rows if r["mode"] == "chunked"]
    single = [r for r in rows if r["mode"] == "single"]
    # teacher-label precision proxy: among candidate edges anchored to teacher causal_link events,
    # how many have >=2 independent evidence or co-occurrence support? (weak proxy only)
    teacher_edges_supported_or_held = [e for e in teacher_edges if e["status"] in ("supported", "candidate")]
    return {
        "variant": variant, "fixtures": len(rows), "events": sum(r["events"] for r in rows),
        "teacher_causal_events": teacher_causal, "teacher_causal_covered": covered,
        "teacher_causal_coverage": round(covered / max(1, teacher_causal), 4),
        "causal_edges_total": len(edges), "causal_asserted_total": len(asserted),
        "causal_candidate_held_total": sum(1 for e in edges if e["status"] == "candidate"),
        "teacher_anchored_edges": len(teacher_edges),
        "teacher_anchored_edges_supported_or_candidate": len(teacher_edges_supported_or_held),
        "cue_derived_edges": len(cue_edges), "cue_derived_asserted": sum(1 for e in cue_edges if e["asserted"]),
        "teacher_anchored_asserted": sum(1 for e in teacher_edges if e["asserted"]),
        "hints_registered": sum(len(r["hints_registered"]) for r in rows),
        "teacher_hints": sum(len(r["teacher_hints"]) for r in rows),
        "predictions_registered": sum(r["predictions_registered"] for r in rows),
        "teacher_predictions": sum(len(r["teacher_predictions"]) for r in rows),
        "open_questions_total": sum(len(r["open_questions"]) for r in rows),
        "deliberation_candidates_total": sum(len(r["deliberation"]) for r in rows),
        "deliberation_types": dict(sorted(Counter(c["type"] for r in rows for c in r["deliberation"]).items())),
        "nodes_by_type": dict(sorted(node_totals.items())),
        "relations_by_type": dict(sorted(rel_totals.items())),
        "relations_total": sum(r["relations_total"] for r in rows),
        "visibility_violations": sum(r["visibility_violations"] for r in rows),
        "chunked": {"fixtures": len(chunked), "events": sum(r["events"] for r in chunked), "relations": sum(r["relations_total"] for r in chunked),
                    "teacher_covered": sum(len(r["covered_teacher_causal_ids"]) for r in chunked), "teacher_causal": sum(len(r["teacher_causal_ids"]) for r in chunked),
                    "causal_edges": sum(len(r["causal_edges"]) for r in chunked)},
        "single": {"fixtures": len(single), "events": sum(r["events"] for r in single), "relations": sum(r["relations_total"] for r in single),
                   "teacher_covered": sum(len(r["covered_teacher_causal_ids"]) for r in single), "teacher_causal": sum(len(r["teacher_causal_ids"]) for r in single),
                   "causal_edges": sum(len(r["causal_edges"]) for r in single)},
        "resources": {"cpu_time_s": round(cpu, 4), "cpu_ms_per_event": round(1000.0 * cpu / max(1, sum(r["events"] for r in rows)), 4),
                      "events_per_sec": round(sum(r["events"] for r in rows) / max(1e-6, cpu), 1),
                      "snapshot_json_bytes_total": sum(r["snapshot_json_bytes"] for r in rows),
                      "snapshot_gzip_bytes_total": sum(r["snapshot_gzip_bytes"] for r in rows)},
        "fixtures_detail": [{k: v for k, v in r.items() if k not in ("nodes", "relations")} | {"nodes": dict(r["nodes"]), "relations": dict(r["relations"])} for r in rows],
    }


if __name__ == "__main__":
    import argparse
    ap = argparse.ArgumentParser()
    ap.add_argument("--variant", default="full")
    args = ap.parse_args()
    s = evaluate_longvideo(args.variant)
    print(json.dumps({k: s[k] for k in s if k not in ("fixtures_detail",)}, ensure_ascii=False, indent=2))
    for d in s["fixtures_detail"]:
        if "__chunked" in d["file"]:
            print("--", d["file"], "cov", d["teacher_causal_coverage"], "edges", [(e["status"], round(e["posterior"], 2), e["cause"][:30], "->", e["effect"][:30]) for e in d["causal_edges"]], "cues", [(c["pattern"], c["parent_event_id"]) for c in d["cue_events"]], "hints", d["hints_registered"], "openQ", d["open_questions"], "delib", [c["type"] for c in d["deliberation"]])
