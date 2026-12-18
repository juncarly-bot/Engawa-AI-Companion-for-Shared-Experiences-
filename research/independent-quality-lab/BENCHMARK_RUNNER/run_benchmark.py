#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Engawa Independent Quality Lab - one-shot independent benchmark runner.

Evaluates arbitrary git refs (default: old=origin/main, mid=origin/feature/perception-integration,
new=origin/feature/phase9-cognition) with fixed artificial scenarios, product pure-Java probes,
static checks and (optionally) virtual-time long-term simulation. Product code is never modified.

Usage:
  python run_benchmark.py [--old-ref REF] [--mid-ref REF|none] [--new-ref REF]
                          [--skip-longterm] [--workdir DIR] [--out DIR]
                          [--timeout-scenarios SEC] [--timeout-longterm SEC]
"""
from __future__ import annotations

import argparse
import json
import platform
import shutil
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from engawa_qa import __version__, config, java_runner, longterm as lt_mod, proxy_eval, quality, refs as refs_mod, reporting, static_analysis, util  # noqa: E402


def parse_args(argv=None):
    ap = argparse.ArgumentParser(description="Engawa Independent Quality Lab benchmark runner")
    ap.add_argument("--old-ref", default=config.DEFAULT_REFS["old"]["ref"])
    ap.add_argument("--mid-ref", default=config.DEFAULT_REFS["mid"]["ref"])
    ap.add_argument("--new-ref", default=config.DEFAULT_REFS["new"]["ref"])
    ap.add_argument("--skip-longterm", action="store_true")
    ap.add_argument("--skip-static", action="store_true")
    ap.add_argument("--workdir", default=None)
    ap.add_argument("--out", default=None)
    ap.add_argument("--timeout-scenarios", type=int, default=900)
    ap.add_argument("--timeout-longterm", type=int, default=1200)
    ap.add_argument("--phase10-ref", default=None, help="optional explicit ref to evaluate as Phase 10")
    return ap.parse_args(argv)


longterm_markdown = reporting.longterm_markdown


def main(argv=None):
    args = parse_args(argv)
    t_start = time.time()
    root = refs_mod.lab_root()
    out_dir = Path(args.out) if args.out else root / "results"
    out_dir.mkdir(parents=True, exist_ok=True)
    workdir = Path(args.workdir) if args.workdir else refs_mod.default_workdir("run")
    workdir.mkdir(parents=True, exist_ok=True)
    scenarios_path = root / "SCENARIOS" / "scenarios.jsonl"
    if not scenarios_path.exists():
        raise SystemExit("SCENARIOS/scenarios.jsonl がありません。先に SCENARIOS/generate_scenarios.py を実行してください。")
    corpus_manifest = util.read_json(root / "SCENARIOS" / "scenario_manifest.json")

    print("[1/7] refs 解決と抽出 ...", flush=True)
    role_cfg = {
        "old": {"ref": args.old_ref, "role_label": "main (旧)"},
        "mid": {"ref": args.mid_ref, "role_label": "Phase 8 (中間)"} if args.mid_ref and args.mid_ref.lower() != "none" else None,
        "new": {"ref": args.new_ref, "role_label": "Phase 9 (新)"},
    }
    if args.phase10_ref:
        role_cfg["phase10"] = {"ref": args.phase10_ref, "role_label": "Phase 10"}
    roles_meta, extracted = {}, {}
    for role, cfg in role_cfg.items():
        if not cfg:
            continue
        try:
            meta = refs_mod.resolve_ref(cfg["ref"])
        except Exception as e:
            if role == "mid":
                print(f"  mid ref skipped: {e}")
                continue
            raise
        meta["role"] = role
        meta["role_label"] = cfg["role_label"]
        meta["snapshot_source_sha256"] = ""
        dest = workdir / "refs" / role
        refs_mod.extract_ref(meta["commit"], dest)
        meta["snapshot_source_sha256"] = refs_mod.snapshot_hash(dest)
        roles_meta[role] = meta
        extracted[role] = dest
        print(f"  {role}: {meta['ref']} -> {meta['commit'][:12]} ({meta['role_label']})", flush=True)
    phase10 = refs_mod.detect_phase10()
    if args.phase10_ref:
        phase10 = {"exists": True, "manual_ref": args.phase10_ref, "branches": [args.phase10_ref], "log_matches": [], "tags": []}

    print("[2/7] 静的解析 ...", flush=True)
    static_by_role = {}
    if not args.skip_static:
        for role, dest in extracted.items():
            static_by_role[role] = static_analysis.analyze(dest)

    print("[3/7] Javaハーネスのビルドと評価 ...", flush=True)
    json_jar, jar_src = java_runner.find_json_jar(workdir)
    if json_jar is None:
        raise SystemExit("org.json jar を用意できません: " + jar_src)
    lt_cfg_path = workdir / "longterm_config.json"
    lt_cfg = {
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
    util.write_json(lt_cfg_path, lt_cfg)
    raw_by_role = {}
    for role, dest in extracted.items():
        t0 = time.time()
        res = java_runner.evaluate_ref(role, roles_meta[role], dest, workdir, scenarios_path,
                                       None if args.skip_longterm else lt_cfg_path, json_jar,
                                       timeout_scen=args.timeout_scenarios, timeout_lt=args.timeout_longterm)
        raw_by_role[role] = res
        print(f"  {role}: profile={res['build'].get('profile')} probes={len(res.get('probes', [])) + len((res.get('legacy') or {}).get('probes', []))} "
              f"scenarios={len(res.get('scenario_results', []))} longterm={'yes' if res.get('longterm') else 'no'} ({time.time()-t0:.1f}s)", flush=True)

    print("[4/7] 集計・比較 ...", flush=True)
    proxy = proxy_eval.evaluate(root)
    versions = {}
    for role, res in raw_by_role.items():
        static = static_by_role.get(role)
        probes = quality.collect_probes(res, static)
        scen = quality.scenario_aggregate(res.get("scenario_results") or [])
        caps = quality.aggregate_capabilities(probes, scen, proxy)
        versions[role] = {
            "role": role, "ref": roles_meta[role], "profile": res["build"].get("profile"),
            "build": res["build"], "errors": res.get("errors", []),
            "static_facts": (static or {}).get("facts", {}),
            "probes_all": probes,
            "capabilities": caps,
            "scenario": scen,
            "scenario_details": res.get("scenario_results") or [],
        }
    roles_for_compare = {r: {"capabilities": versions[r]["capabilities"], "scenario": versions[r]["scenario"]}
                         for r in versions if r in ("old", "mid", "new")}
    comparison = quality.compare_versions(roles_for_compare, roles_meta)
    failures = quality.collect_failures({r: {**raw_by_role[r], "probes_all": versions[r]["probes_all"], "ref": roles_meta[r]} for r in versions})

    print("[5/7] 長期シミュレーション集計 ...", flush=True)
    lt_section = lt_mod.build_longterm_section({r: raw_by_role[r].get("longterm") for r in versions})
    util.write_json(out_dir / "longterm_results.json", lt_section)

    tools = {"python": sys.version.split()[0], "java": "openjdk 17 (PATH)", "git": "2.x", "platform": platform.platform(),
             "json_jar": str(json_jar.name), "json_jar_source": jar_src, "json_jar_sha256": util.sha256_file(json_jar)}
    env = quality.build_environment_info(roles_meta, phase10, tools, corpus_manifest, lt_cfg)
    self_test_path = out_dir / "regression_tests.json"
    regression_tests = util.read_json(self_test_path) if self_test_path.exists() else {"lab_self_tests": {"passed": None, "total": None}, "existing_suite_status": "未実施（Gradle/Android SDK/エミュレータでの既存テスト再実行は本ランナー対象外）"}
    results = {
        "schema": config.RESULTS_SCHEMA, "lab_version": config.LAB_VERSION,
        "environment": env,
        "versions": versions,
        "comparison": comparison,
        "failures": failures,
        "conversation_quality_proxy": proxy,
        "longterm": lt_section,
        "longterm_markdown": longterm_markdown(lt_section),
        "regression_tests": regression_tests,
        "evidence_vocabulary": config.EVIDENCE_LABELS,
        "unverified_device_items": [{"item": a, "reason": b, "evidence_type": c} for a, b, c in config.UNVERIFIED_DEVICE_ITEMS],
    }

    print("[6/7] レポート・ダッシュボードデータ書き出し ...", flush=True)
    reporting.write_all(root, results)
    # extra raw outputs for reproducibility
    util.write_json(out_dir / "build_logs.json", {r: raw_by_role[r]["build"] for r in raw_by_role})
    util.write_json(out_dir / "proxy_quality_results.json", proxy)
    util.write_json(out_dir / "scenario_aggregate.json", {r: versions[r]["scenario"] for r in versions})
    # concise console summary
    print("[7/7] 完了\n")
    print("== capability scores (0-100) ==")
    for cap, label in config.CAPABILITIES:
        cells = []
        for role in ("old", "mid", "new"):
            if role in versions:
                c = versions[role]["capabilities"][cap]
                cells.append(f"{role}={c['score'] if c['score'] is not None else 'N/A'}({c['status']})")
        print(f"  {label:<10} " + "  ".join(cells))
    print(f"\nfailures: {failures['summary']}")
    print(f"outputs: {root / 'REGRESSION_REPORT.md'}, {root / 'PRIVACY_TEST_REPORT.md'}, {root / 'FAILURE_CASES.json'}, {root / 'MODEL_COMPARISON.csv'}, results/, DASHBOARD/data/")
    print(f"elapsed: {time.time() - t_start:.1f}s  workdir: {workdir}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
