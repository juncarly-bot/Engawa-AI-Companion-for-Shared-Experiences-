#!/usr/bin/env python3
"""Build the deterministic 425-scenario suite (17 categories x 5 variants x 5 horizons).

Outputs:
  SCENARIOS/scenarios.jsonl   one scenario per line (UTF-8)
  SCENARIOS/manifest.json     counts, category / horizon / variant maps, schema version

No network, no API calls.  The authored content lives in scenarios_part1.py and
scenarios_part2.py; this script is deterministic.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import sys
from collections import Counter
from pathlib import Path
from typing import Any

HERE = Path(__file__).resolve().parent
ROOT = HERE.parent
if str(HERE) not in sys.path:
    sys.path.insert(0, str(HERE))

from scenarios_common import CATEGORY_META, CATEGORY_ORDER, HORIZONS, VARIANTS  # noqa: E402
import scenarios_part1  # noqa: E402
import scenarios_part2  # noqa: E402

SCHEMA_VERSION = "1.0.0"
ALL_BUILDERS = {**scenarios_part1.BUILDERS, **scenarios_part2.BUILDERS}


def validate_scenario(sc: dict[str, Any]) -> list[str]:
    errs: list[str] = []
    if sc.get("category") not in CATEGORY_META:
        errs.append("unknown category")
    if sc.get("horizon_days") not in HORIZONS:
        errs.append("invalid horizon")
    sess = sc.get("session", {})
    for key in ("activity", "work", "focus", "hour", "duration_sec"):
        if key not in sess:
            errs.append(f"session missing {key}")
    events = sc.get("events", [])
    if not events:
        errs.append("no events")
    last_t = -1.0
    for i, ev in enumerate(events, start=1):
        if ev.get("seq") != i:
            errs.append(f"event seq mismatch at {i}")
        t = ev.get("t")
        if not isinstance(t, (int, float)):
            errs.append(f"event {i} missing numeric t")
        elif t < last_t:
            errs.append(f"event {i} t decreases: {t} < {last_t}")
        else:
            last_t = float(t)
        if ev.get("kind") not in ("observation", "user_turn", "tick"):
            errs.append(f"event {i} unknown kind {ev.get('kind')}")
        if ev.get("kind") == "user_turn" and not str(ev.get("text", "")).strip():
            errs.append(f"event {i} empty user text")
        if ev.get("kind") == "user_turn" and not ev.get("speech_act"):
            errs.append(f"event {i} missing speech_act")
        if ev.get("kind") == "observation" and not str(ev.get("text", "")).strip():
            errs.append(f"event {i} empty observation text")
        if t > float(sess.get("duration_sec", 10**9)) + 5:
            errs.append(f"event {i} beyond duration")
    if events and events[0]["seq"] != 1:
        errs.append("first event seq not 1")
    # check premise consistency for corrections
    if sc["category"] == "user_correction":
        tags_map = {tg for ev in events for tg in ev.get("tags", [])}
        if "correction_turn" not in tags_map or "memory_probe" not in tags_map:
            errs.append("correction tags missing")
        if not any(m.get("id") == "mem_target" for m in sc.get("prior_memories", [])):
            errs.append("correction target memory missing")
    if sc["category"] == "opinion_conflict":
        tags_map = {tg for ev in events for tg in ev.get("tags", [])}
        if "conflict_turn" not in tags_map or "conflict_turn_2" not in tags_map:
            errs.append("conflict tags missing")
    if sc["category"] == "character_reevaluation":
        tags_map = {tg for ev in events for tg in ev.get("tags", [])}
        if "revision_observation" not in tags_map:
            errs.append("revision tag missing")
    return errs


def build_all() -> list[dict[str, Any]]:
    scenarios: list[dict[str, Any]] = []
    for cat in CATEGORY_ORDER:
        if cat not in ALL_BUILDERS:
            raise KeyError(f"no builder for {cat}")
        variants, fn = ALL_BUILDERS[cat]
        if len(variants) != len(VARIANTS):
            raise ValueError(f"{cat} must define {len(VARIANTS)} variants, got {len(variants)}")
        for vi, slots in enumerate(variants, start=1):
            for h in HORIZONS:
                sc = fn(slots, vi, h)
                sc["schema_version"] = SCHEMA_VERSION
                errs = validate_scenario(sc)
                if errs:
                    raise ValueError(f"invalid scenario {sc.get('id')}: {errs}")
                scenarios.append(sc)
    ids = [s["id"] for s in scenarios]
    if len(ids) != len(set(ids)):
        raise ValueError("duplicate scenario ids")
    return scenarios


def write_suite(out_dir: Path) -> dict[str, Any]:
    out_dir.mkdir(parents=True, exist_ok=True)
    rows = build_all()
    jsonl_path = out_dir / "scenarios.jsonl"
    with jsonl_path.open("w", encoding="utf-8", newline="\n") as fh:
        for sc in rows:
            fh.write(json.dumps(sc, ensure_ascii=False, separators=(",", ":")) + "\n")
    by_cat = Counter(s["category"] for s in rows)
    by_horizon = Counter(s["horizon_days"] for s in rows)
    by_variant = Counter(s["variant"] for s in rows)
    event_count = sum(len(s["events"]) for s in rows)
    manifest = {
        "schema_version": SCHEMA_VERSION,
        "suite": "Engawa personality & spontaneous conversation lab scenarios",
        "scenario_count": len(rows),
        "category_count": len(CATEGORY_ORDER),
        "variant_count": len(VARIANTS),
        "horizon_count": len(HORIZONS),
        "counts_by_category": {c: by_cat[c] for c in CATEGORY_ORDER},
        "category_labels_ja": {c: CATEGORY_META[c]["label_ja"] for c in CATEGORY_ORDER},
        "category_prefixes": {c: CATEGORY_META[c]["prefix"] for c in CATEGORY_ORDER},
        "horizons_days": list(HORIZONS),
        "counts_by_horizon": {str(k): by_horizon[k] for k in HORIZONS},
        "counts_by_variant": {str(k): by_variant[k] for k in VARIANTS},
        "event_count": event_count,
        "scenarios_sha256": hashlib.sha256(jsonl_path.read_bytes()).hexdigest(),
        "file": "scenarios.jsonl",
        "generator": "SIMULATOR/build_scenarios.py",
        "authorship": "all scenario text and slots are authored for this research lab (no third-party text)",
        "notes": "Each category has 5 authored variants; each variant is instantiated at 5 relationship horizons (1/7/30/90/365 days), hence 425 state-distinct scenarios.",
        "ids": [s["id"] for s in rows],
    }
    (out_dir / "manifest.json").write_text(json.dumps(manifest, ensure_ascii=False, indent=2) + "\n", encoding="utf-8")
    return manifest


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--out", default=str(ROOT / "SCENARIOS"))
    args = ap.parse_args()
    manifest = write_suite(Path(args.out))
    print(json.dumps({k: manifest[k] for k in ("scenario_count", "category_count", "horizon_count", "event_count", "scenarios_sha256")}, ensure_ascii=False))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
