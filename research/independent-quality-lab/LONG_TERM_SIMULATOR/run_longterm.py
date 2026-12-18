#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Engawa Independent Quality Lab - virtual-time long-term simulator entry point.

Runs 1h / 10h / 100h / 30d / 90d / 365d virtual horizons against product code of the selected
refs (default: mid=Phase 8, new=Phase 9; main has no pure-JVM memory classes and is reported N/A).
Afterwards merges the results into results/evaluation_results.json and re-renders reports and
dashboard data (if a prior benchmark run exists).

Everything here is virtual-time JVM execution. Device heat, battery, rendering load, real Android
SQLite size, real API cost/latency remain UNVERIFIED. DB sizes are a desktop SQLite proxy.
"""
from __future__ import annotations

import argparse
import json
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAB = HERE.parent
sys.path.insert(0, str(LAB / "BENCHMARK_RUNNER"))

from engawa_qa import config, java_runner, longterm as lt_mod, refs as refs_mod, reporting, util  # noqa: E402

LT_CONFIG = {
    "horizons": [
        {"key": "1h", "label": "1時間", "seconds": 3600, "daily": False, "active_hours": 1, "days": 0, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
        {"key": "10h", "label": "10時間", "seconds": 36000, "daily": False, "active_hours": 10, "days": 0, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
        {"key": "100h", "label": "100時間", "seconds": 360000, "daily": False, "active_hours": 100, "days": 0, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
        {"key": "30d", "label": "30日", "seconds": 2592000, "daily": True, "active_hours": 90, "days": 30, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
        {"key": "90d", "label": "90日", "seconds": 7776000, "daily": True, "active_hours": 270, "days": 90, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
        {"key": "365d", "label": "365日", "seconds": 31536000, "daily": True, "active_hours": 1095, "days": 365, "frames_per_hour": 300, "memory_items_per_hour": 10, "story_notes_per_hour": 4},
    ],
    "seed": 20261219,
}


def main(argv=None):
    ap = argparse.ArgumentParser()
    ap.add_argument("--mid-ref", default=None)
    ap.add_argument("--new-ref", default=None)
    ap.add_argument("--workdir", default=None)
    ap.add_argument("--timeout-longterm", type=int, default=1200)
    args = ap.parse_args(argv)
    t0 = time.time()
    previous = util.read_json(LAB / "results" / "evaluation_results.json") if (LAB / "results" / "evaluation_results.json").exists() else None
    env_refs = (previous or {}).get("environment", {}).get("refs", {})
    mid_ref = args.mid_ref or (env_refs.get("mid", {}) or {}).get("commit") or config.DEFAULT_REFS["mid"]["ref"]
    new_ref = args.new_ref or (env_refs.get("new", {}) or {}).get("commit") or config.DEFAULT_REFS["new"]["ref"]
    workdir = Path(args.workdir) if args.workdir else refs_mod.default_workdir("longterm")
    workdir.mkdir(parents=True, exist_ok=True)
    cfg_path = workdir / "longterm_config.json"
    util.write_json(cfg_path, LT_CONFIG)
    json_jar, jar_src = java_runner.find_json_jar(workdir)
    if json_jar is None:
        raise SystemExit("org.json jar unavailable: " + jar_src)
    raw_by_role = {}
    for role, ref in (("mid", mid_ref), ("new", new_ref)):
        try:
            meta = refs_mod.resolve_ref(ref)
        except Exception as e:
            print(f"skip {role}: {e}")
            raw_by_role[role] = None
            continue
        meta["role"] = role
        meta["role_label"] = "Phase 8 (中間)" if role == "mid" else "Phase 9 (新)"
        dest = workdir / "refs" / role
        refs_mod.extract_ref(meta["commit"], dest)
        t = time.time()
        res = java_runner.evaluate_ref(role, meta, dest, workdir, scenarios_path=None, longterm_cfg=cfg_path, json_jar=json_jar,
                                       timeout_lt=args.timeout_longterm)
        raw_by_role[role] = res.get("longterm")
        print(f"  {role}: {meta['ref']} -> {meta['commit'][:12]} longterm={'ok' if res.get('longterm') else 'unavailable/failed'} ({time.time()-t:.1f}s)", flush=True)
        if res.get("longterm") is None:
            print("    ", res.get("build", {}).get("quality_harness", {}).get("longterm_run_error", "")[:400])
    raw_by_role.setdefault("old", None)
    section = lt_mod.build_longterm_section(raw_by_role)
    section["roles"]["old"] = {"available": False, "reason": "main には純Javaの長期記憶クラス (NarrativeMemory/MemoryArchive) が無い"}
    util.write_json(LAB / "results" / "longterm_results.json", section)
    if previous is not None:
        previous["longterm"] = section
        previous["longterm_markdown"] = reporting.longterm_markdown(section)
        reporting.write_all(LAB, previous)
        # refresh evaluation_results copy with longterm (write_all rewrites both)
        print("  merged into results/evaluation_results.json and re-rendered reports/dashboard data")
    else:
        print("  no previous evaluation_results.json: wrote results/longterm_results.json only")
    print(f"done in {time.time()-t0:.1f}s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
