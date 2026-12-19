#!/usr/bin/env python3
"""Dependency-free semantic validation of datasets and engine snapshots against data/schemas/*.json.

(Full JSON-Schema validation with the `jsonschema` package is optional; this tool enforces the
enums / required fields / value ranges that matter for interoperability and CI without extra deps.)
"""
from __future__ import annotations

import json
import sys
from pathlib import Path
from typing import Any

ROOT = Path(__file__).resolve().parent.parent
if str(ROOT) not in sys.path:
    sys.path.insert(0, str(ROOT))

from dwb.engine import WorldModelEngine
from dwb.schema import NORMALIZED_EVENT_TYPES, RELATION_TYPES, SOURCE_TYPE_PRIORS, event_from_dict, from_narrative_event, from_stage7_event

SCHEMAS = ROOT / "data" / "schemas"
RESULTS = ROOT / "results"


def load_schema(name: str) -> dict[str, Any]:
    return json.loads((SCHEMAS / name).read_text(encoding="utf-8"))


def validate_event(e: dict[str, Any], allowed_types: set[str], errors: list[str], where: str) -> None:
    for req in ("event_id", "event_type", "media_ms"):
        if req not in e:
            errors.append(f"{where}: missing {req}")
    if e.get("event_type") not in allowed_types:
        errors.append(f"{where}: invalid event_type {e.get('event_type')!r}")
    st = e.get("state", "observed")
    if st not in ("observed", "inferred", "uncertain", "retracted", "confirmed", "misrecognition", "predicted"):
        errors.append(f"{where}: invalid state {st!r}")
    c = e.get("confidence", 0.9)
    if not isinstance(c, (int, float)) or not (0.0 <= float(c) <= 1.0):
        errors.append(f"{where}: bad confidence {c!r}")
    m, a = e.get("media_ms"), e.get("available_ms", e.get("media_ms"))
    if not isinstance(m, int) or m < 0:
        errors.append(f"{where}: bad media_ms {m!r}")
    if a is not None and (not isinstance(a, int) or a < 0 or (isinstance(m, int) and a < m)):
        errors.append(f"{where}: bad available_ms {a!r}")
    stype = e.get("source_type", "unknown")
    if stype not in SOURCE_TYPE_PRIORS:
        errors.append(f"{where}: invalid source_type {stype!r}")


def main() -> int:
    report: dict[str, Any] = {"schemas": {}, "datasets": {}, "snapshots": {}, "errors": []}
    errors: list[str] = report["errors"]
    # 1) schema JSON parses
    for p in sorted(SCHEMAS.glob("*.json")):
        try:
            s = json.loads(p.read_text(encoding="utf-8"))
            report["schemas"][p.name] = {"ok": True, "title": s.get("title", "")}
        except Exception as ex:
            report["schemas"][p.name] = {"ok": False, "error": str(ex)}
            errors.append(f"schema {p.name}: {ex}")
    ev_schema = load_schema("event.schema.json")
    allowed_events = set(ev_schema["properties"]["event_type"]["enum"])
    sg_schema = load_schema("scene_graph.schema.json")
    allowed_rel = set(sg_schema["properties"]["relations"]["items"]["properties"]["type"]["enum"])
    allowed_nodes = set(sg_schema["properties"]["nodes"]["items"]["properties"]["type"]["enum"])
    belief_schema = load_schema("belief.schema.json")
    allowed_status = set(belief_schema["$defs"]["status"]["enum"])
    ce_schema = load_schema("causal_edge.schema.json")
    allowed_causal = set(ce_schema["properties"]["status"]["enum"])
    out_schema = load_schema("outputs.schema.json")
    allowed_delib = set(out_schema["$defs"]["deliberation_candidate"]["properties"]["type"]["enum"])

    # 2) event datasets
    counts: dict[str, int] = {}
    for split in ("dev", "test"):
        n = 0
        for line in open(ROOT / "data" / "synth" / f"synth_{split}.jsonl", encoding="utf-8"):
            if not line.strip():
                continue
            sc = json.loads(line)
            for i, e in enumerate(sc["events"]):
                validate_event(e, allowed_events, errors, f"synth_{split}/{sc['scenario_id']}#{i}:{e.get('event_id')}")
                n += 1
        counts[f"synth_{split}_events"] = n
    for p in sorted((ROOT / "data" / "aozora").glob("*.json")):
        if p.name == "aozora_manifest.json":
            continue
        w = json.loads(p.read_text(encoding="utf-8"))
        for i, e in enumerate(w["events"]):
            validate_event(e, allowed_events, errors, f"aozora/{p.name}#{i}:{e.get('event_id')}")
        counts[f"aozora_{p.stem}_events"] = len(w["events"])
    n = 0
    for p in sorted((ROOT / "data" / "long_video").glob("*.narrative.jsonl")):
        for line in open(p, encoding="utf-8"):
            if not line.strip():
                continue
            d = from_narrative_event(json.loads(line)).to_dict()
            validate_event(d, allowed_events, errors, f"long_video/{p.name}:{d['event_id']}")
            n += 1
    counts["long_video_events"] = n
    n = 0
    s7 = json.loads((ROOT / "data" / "stage7" / "world_model_s7_scenarios.json").read_text(encoding="utf-8"))
    for split, scs in s7.items():
        for sc in scs:
            for e in sc["events"]:
                d = from_stage7_event(e).to_dict()
                validate_event(d, allowed_events, errors, f"stage7/{sc['scenario_id']}:{d['event_id']}")
                n += 1
    counts["stage7_events_converted"] = n
    report["datasets"] = counts

    # 3) snapshots from engine (synthetic test first 3 scenarios + aozora yabu)
    snap_checks = 0
    scs = [json.loads(l) for l in open(ROOT / "data" / "synth" / "synth_test.jsonl", encoding="utf-8") if l.strip()][:3]
    for sc in scs:
        eng = WorldModelEngine("full")
        evs = sorted(sc["events"], key=lambda e: (e["available_ms"], e["media_ms"], e["event_id"]))
        for t in (180000, 300000, 400000):
            for e in evs:
                if e["available_ms"] <= t:
                    eng.ingest(e)
            snap = eng.snapshot(t)
            where = f"snapshot/{sc['scenario_id']}@{t}"
            snap_checks += 1
            if any(ev["available_ms"] > t for ev in snap["events"]):
                errors.append(f"{where}: future event in snapshot")
            for n in snap["scene_graph"]["nodes"]:
                if n["type"] not in allowed_nodes:
                    errors.append(f"{where}: bad node type {n['type']}")
            for r in snap["scene_graph"]["relations"]:
                if r["type"] not in allowed_rel:
                    errors.append(f"{where}: bad relation type {r['type']}")
                if r["available_ms"] > t:
                    errors.append(f"{where}: future relation {r['rel_id']}")
                if not r["evidence_event_ids"]:
                    errors.append(f"{where}: relation without evidence {r['rel_id']}")
            for var, b in snap["beliefs"]["beliefs"].items():
                if b["status"] not in allowed_status:
                    errors.append(f"{where}: bad belief status {b['status']}")
                if abs(sum(b["posterior"].values()) - 1.0) > 1e-4:
                    errors.append(f"{where}: posterior does not sum to 1 for {var}")
                if b["value"] is not None and b["value"] not in b["posterior"]:
                    errors.append(f"{where}: value not in posterior for {var}")
                if b["value"] is not None and b["status"] == "unresolved":
                    errors.append(f"{where}: unresolved belief carries asserted value for {var}")
            for e in snap["causal"]["edges"]:
                if e["status"] not in allowed_causal:
                    errors.append(f"{where}: bad causal status {e['status']}")
                if e["status"] == "refuted" and e["posterior"] > 0.5:
                    errors.append(f"{where}: refuted edge with high posterior")
                if e.get("never_confirmed_fact") is not True:
                    errors.append(f"{where}: causal edge lacks never_confirmed_fact")
            for c in snap["deliberation"]:
                if c["type"] not in allowed_delib:
                    errors.append(f"{where}: bad deliberation type {c['type']}")
                if not (c.get("conversation", {}).get("text") and c.get("nonverbal", {}).get("type") and c.get("memory", {}).get("summary")):
                    errors.append(f"{where}: deliberation missing a channel")
                if not c.get("spoiler_safe"):
                    errors.append(f"{where}: deliberation not spoiler safe")
    report["snapshots"] = {"checked": snap_checks}
    report["ok"] = len(errors) == 0
    RESULTS.mkdir(exist_ok=True)
    (RESULTS / "schema_validation.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps({"ok": report["ok"], "datasets": counts, "snapshots": snap_checks, "n_errors": len(errors)}, ensure_ascii=False))
    for e in errors[:20]:
        print("ERR", e)
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
