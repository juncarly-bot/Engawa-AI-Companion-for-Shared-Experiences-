#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Engawa End-to-End Shared Experience Evaluation Lab — independent runner.

Runs, against arbitrary git refs from the repository (default: origin/main, Phase 8, Phase 9;
Phase 10 is auto-detected from local refs when present, or pinned explicitly via --phase10-ref <SHA>):
  1. read-only git archive extraction + source snapshot hash
  2. static execution-path / call-graph / flag-UI / privacy-wiring audit
  3. JVM regression harness (old 15 findings + new E2E probes, reflection-based, any ref)
  4. real-media E2E harness (decoded PNG pixels + real 16kHz WAV + authored OCR/ASR proxy + scripted LLM proxy)
  5. independent oracle comparison & metrics aggregation
  6. Markdown reports, FAILURE_CASES.json, comparison CSV, dashboard data, SHA256SUMS

No Gradle, no Android SDK/emulator, no paid API, no sealed data, no PC bridge.
"""
from __future__ import annotations

import argparse
import json
import platform
import sys
import time
from pathlib import Path

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))

from e2e_qa import __version__, config, e2e_metrics, findings, java_runner, refs as refs_mod, reporting, source_audit, util  # noqa: E402

ROLES = ["old", "mid", "new", "phase10"]


def parse_args(argv=None):
    ap = argparse.ArgumentParser(description="Engawa End-to-End Shared Experience Evaluation Lab runner")
    ap.add_argument("--old-ref", default=config.DEFAULT_REFS["old"]["ref"])
    ap.add_argument("--mid-ref", default=config.DEFAULT_REFS["mid"]["ref"])
    ap.add_argument("--new-ref", default=config.DEFAULT_REFS["new"]["ref"])
    ap.add_argument("--phase10-ref", default=None, help="explicit ref/SHA for Phase 10 (optional)")
    ap.add_argument("--workdir", default=None)
    ap.add_argument("--skip-e2e", action="store_true")
    ap.add_argument("--skip-regression", action="store_true")
    ap.add_argument("--timeout-e2e", type=int, default=300)
    return ap.parse_args(argv)


def write_sha256sums(root: Path) -> Path:
    lines = []
    for p in sorted(root.rglob("*")):
        if not p.is_file():
            continue
        rel = p.relative_to(root).as_posix()
        if rel == "SHA256SUMS":
            continue
        if "/_archive" in rel or rel.endswith(".pyc") or "__pycache__" in rel:
            continue
        lines.append(f"{util.sha256_file(p)}  {rel}")
    out = root / "SHA256SUMS"
    out.write_text("\n".join(lines) + "\n", encoding="utf-8")
    return out


def main(argv=None) -> int:
    args = parse_args(argv)
    t_start = time.time()
    root = refs_mod.lab_root()
    workdir = Path(args.workdir) if args.workdir else refs_mod.default_workdir("run")
    workdir.mkdir(parents=True, exist_ok=True)
    out_dir = root / "results"
    out_dir.mkdir(parents=True, exist_ok=True)

    scenario_inputs_path = root / "SCENARIOS" / "scenario_inputs.json"
    scenarios_oracle_path = root / "SCENARIOS" / "scenarios.json"
    media_manifest_path = root / "MEDIA" / "media_manifest.json"
    for p in (scenario_inputs_path, scenarios_oracle_path, media_manifest_path):
        if not p.exists():
            raise SystemExit(f"missing lab input {p}; run MEDIA/generate_media.py and SCENARIOS/generate_scenarios.py first")
    scenario_inputs = util.read_json(scenario_inputs_path)
    oracle_data = util.read_json(scenarios_oracle_path)
    media_manifest = util.read_json(media_manifest_path)

    # ---- 1. refs ------------------------------------------------------------------
    print("[1/7] resolving refs and extracting snapshots ...", flush=True)
    role_cfg = {
        "old": {"ref": args.old_ref, "label": "main (旧)"},
        "mid": {"ref": args.mid_ref, "label": "Phase 8 (中間)"} if args.mid_ref and args.mid_ref.lower() != "none" else None,
        "new": {"ref": args.new_ref, "label": "Phase 9 (新)"},
    }
    phase10 = refs_mod.detect_phase10()
    if args.phase10_ref:
        role_cfg["phase10"] = {"ref": args.phase10_ref, "label": "Phase 10"}
        phase10 = {"exists": True, "manual_ref": args.phase10_ref, "branches": [args.phase10_ref],
                   "selected_ref": args.phase10_ref,
                   "log_matches": phase10.get("log_matches", []), "method": "manual --phase10-ref"}
    elif phase10.get("exists") and phase10.get("branches"):
        branch = phase10["branches"][0]
        selected = None
        for cand in (f"origin/{branch}", branch):
            try:
                refs_mod.resolve_ref(cand)
                selected = cand
                break
            except Exception:
                continue
        if selected:
            role_cfg["phase10"] = {"ref": selected, "label": "Phase 10"}
            phase10["selected_ref"] = selected
            phase10["method"] = (phase10.get("method") or "") + f"; auto-selected {selected} when --phase10-ref not specified"
    refs_meta, extracted = {}, {}
    for role, cfg in role_cfg.items():
        if not cfg:
            continue
        try:
            meta = refs_mod.resolve_ref(cfg["ref"])
        except Exception as e:
            if role == "mid":
                print(f"  mid ref skipped: {e}", flush=True)
                continue
            raise
        meta["role"] = role
        meta["role_label"] = cfg["label"]
        dest = workdir / "refs" / role
        refs_mod.extract_ref(meta["commit"], dest)
        meta["snapshot_source_sha256"] = refs_mod.snapshot_hash(dest)
        refs_meta[role] = meta
        extracted[role] = dest
        print(f"  {role}: {meta['ref']} -> {meta['commit'][:12]} ({meta['role_label']})", flush=True)

    # ---- 2. static audit ----------------------------------------------------------
    print("[2/7] static execution-path audit ...", flush=True)
    static_by_role = {}
    for role, dest in extracted.items():
        static_by_role[role] = source_audit.analyze_ref(dest, role, refs_meta[role]["role_label"])
        print(f"  {role}: classes={static_by_role[role]['facts']['java_files']} loc={static_by_role[role]['facts']['loc']} "
              f"mode={static_by_role[role]['facts']['default_mode']}", flush=True)

    # ---- 3. Java harnesses --------------------------------------------------------
    print("[3/7] building/running JVM regression + real-media E2E harnesses ...", flush=True)
    json_jar, jar_src = java_runner.find_json_jar(workdir)
    if json_jar is None:
        raise SystemExit("org.json jar unavailable: " + jar_src)
    role_results = {}
    for role, dest in extracted.items():
        t0 = time.time()
        has_v3 = (dest / "engawa" / "app" / "src" / "main" / "java" / "dev" / "muse" / "plus" / "ContextEngine.java").exists()
        e2e_log, reg_log = {}, {}
        trace = None
        reg_probes = None
        if not args.skip_e2e and has_v3:
            try:
                e2e_res = java_runner.run_e2e_harness(dest, workdir / "build" / role / "e2e", json_jar,
                                                      scenario_inputs_path, e2e_log)
                trace = e2e_res.get("trace")
                e2e_log = e2e_res.get("build", {})
                e2e_log["run"] = e2e_log.get("run") or {}
            except Exception as e:
                e2e_log = {"error": f"{type(e).__name__}: {e}"}
        elif not has_v3:
            e2e_log = {"skipped": "ContextEngine/CompanionPolicy v3 pipeline absent (legacy main ref)"}
        if not args.skip_regression:
            try:
                reg_res = java_runner.run_regression_harness(dest, workdir / "build" / role / "regression", json_jar, reg_log)
                reg_probes = (reg_res.get("probes") or {}).get("probes")
                reg_log = reg_res.get("build", {}) | {"run": reg_log.get("run", {})}
            except Exception as e:
                reg_log = {"error": f"{type(e).__name__}: {e}"}
        ev = e2e_metrics.evaluate_role(role, scenario_inputs, oracle_data, trace, static_by_role[role])
        role_results[role] = {
            "role": role,
            "ref": refs_meta[role],
            "label": refs_meta[role]["role_label"],
            "commit": refs_meta[role]["commit"],
            "profile": ("extended_phase9" if (trace or {}).get("harness_features", {}).get("phase9_ext")
                        else "extended_phase8" if has_v3 else "legacy_only"),
            "build": {"e2e": e2e_log, "regression": reg_log},
            "static": static_by_role[role],
            "execution_path": static_by_role[role]["feature_statuses"],
            "regression": {"probes": reg_probes or [], "log": reg_log},
            "e2e": ev,
            "e2e_trace": trace,
        }
        if trace:
            util.write_json(out_dir / f"e2e_trace_{role}.json", trace)
        print(f"  {role}: e2e={'yes' if trace else 'no'} scenarios={len((trace or {}).get('scenarios', []))} "
              f"hard={ev.get('aggregate', {}).get('hard_checks_passed')}/{ev.get('aggregate', {}).get('hard_checks_total')} "
              f"regression_probes={len(reg_probes or [])} ({time.time() - t0:.1f}s)", flush=True)

    # ---- 4. findings & results ----------------------------------------------------
    print("[4/7] re-evaluating old findings and building failure cases ...", flush=True)
    failures = findings.build_failure_cases(role_results, phase10, refs_meta)
    order = {"high": 0, "medium": 1, "low": 2, "info": 3}
    failures["new_findings"].sort(key=lambda x: (order.get(x["severity"], 9), x["id"]))

    media_summary = {
        "clips": len(media_manifest.get("clips", {})),
        "pngs": sum(len(c.get("keyframes", [])) for c in media_manifest.get("clips", {}).values()) + len(media_manifest.get("extra_frames", {})),
        "wavs": len(media_manifest.get("clips", {})),
        "subtitle_files": sum(len(c.get("subtitles", {})) for c in media_manifest.get("clips", {}).values()),
        "license": media_manifest.get("license"),
        "notes": media_manifest.get("notes"),
        "manifest_sha256": util.sha256_file(media_manifest_path),
        "scenarios_sha256": util.sha256_file(scenarios_oracle_path),
        "scenario_inputs_sha256": util.sha256_file(scenario_inputs_path),
        "scenario_count": len(scenario_inputs.get("scenarios", [])),
        "oracle_note": oracle_data.get("oracle_source_note"),
    }
    self_tests_path = out_dir / "self_tests.json"
    self_tests = util.read_json(self_tests_path) if self_tests_path.exists() else {"status": "not_run"}
    environment = {
        "evaluated_at": "2026-12-19 (JST)",
        "lab_version": config.LAB_VERSION,
        "runner_version": __version__,
        "artificial_notice": config.ARTIFICIAL_NOTICE,
        "refs": refs_meta,
        "phase10": phase10,
        "tools": {"python": sys.version.split()[0], "platform": platform.platform(),
                  "java": "OpenJDK 17 (javac/java via PATH)", "json_jar": json_jar.name, "json_jar_source": jar_src,
                  "json_jar_sha256": util.sha256_file(json_jar)},
        "media": media_summary,
        "evidence_labels": config.EVIDENCE_LABELS,
        "status_labels": config.STATUS_LABELS,
        "unverified_items": [{"item": a, "reason": b, "evidence_type": c} for a, b, c in config.UNVERIFIED_DEVICE_ITEMS],
        "scoring_note": "単一の総合点は使用しない。重大4件の回帰、現行到達可能な高重要度、ハードチェック、証拠区分を別々に表示する。詳細は SCORING_RATIONALE.md。",
        "workdir": str(workdir),
        "no_external_api_calls": True,
        "no_gradle_or_emulator": True,
    }
    # comparison summary
    feature_names = []
    for r in role_results.values():
        for k in r["execution_path"]:
            if k not in feature_names:
                feature_names.append(k)
    comparison = {
        "feature_status_matrix": {f: {r: (role_results[r]["execution_path"].get(f) or {}).get("status")
                                      for r in role_results} for f in feature_names},
        "e2e_hard_checks": {r: {"passed": role_results[r]["e2e"]["aggregate"].get("hard_checks_passed"),
                                "total": role_results[r]["e2e"]["aggregate"].get("hard_checks_total"),
                                "available": role_results[r]["e2e"].get("evaluation_available")} for r in role_results},
        "critical_regression": failures["critical_regression_targets"],
        "current_reachable_high_ids": failures["current_reachable_high_ids"],
        "old_finding_status": {c["id"]: c["status"] for c in failures["old_findings"]},
        "new_finding_status": {c["id"]: {"severity": c["severity"], "status": c["status"]} for c in failures["new_findings"]},
        "note": "総合点なし。重大・到達可能・潜在・未検証を分離。mainのE2Eはv3パイプライン未実装のためN/A。",
    }
    results = {
        "schema": config.RESULTS_SCHEMA,
        "lab_version": config.LAB_VERSION,
        "environment": environment,
        "roles": role_results,
        "comparison": comparison,
        "failures": failures,
        "e2e_inputs_summary": media_summary,
        "self_tests": self_tests,
    }
    # strip bulky trace from main results JSON? keep role traces in results/e2e_trace_*.json; keep compact summary only
    for r in role_results.values():
        r.pop("e2e_trace", None)

    print("[5/7] writing additional result slices ...", flush=True)
    util.write_json(out_dir / "execution_path_inventory.json", {
        "schema": "engawa-e2e-execution-path/1.0",
        "roles": {r: {"ref": refs_meta[r], "feature_statuses": static_by_role[r]["feature_statuses"],
                      "flags": static_by_role[r]["flags"], "facts": static_by_role[r]["facts"],
                      "call_graph": static_by_role[r]["call_graph"]} for r in extracted},
    })
    util.write_json(out_dir / "old_findings_reevaluation.json", {
        "old_summary": failures["old_summary"], "old_findings": failures["old_findings"],
    })
    util.write_json(out_dir / "critical_regression.json", {
        "targets": failures["critical_regression_targets"],
    })
    util.write_json(out_dir / "regression_probes.json",
                    {r: (role_results[r].get("regression") or {}).get("probes", []) for r in role_results})
    util.write_json(out_dir / "harness_build_logs.json", {r: role_results[r].get("build", {}) for r in role_results})

    print("[6/7] writing reports / dashboard / CSV / SHA256SUMS ...", flush=True)
    reporting.write_all(root, results)
    sha = write_sha256sums(root)

    print("[7/7] done\n", flush=True)
    print("== current reachable high-severity findings ==")
    for fid in failures["current_reachable_high_ids"]:
        title = next((c["title"] for c in failures["new_findings"] if c["id"] == fid), None) or \
                next((c["title"] for c in failures["old_findings"] if c["id"] == fid), "")
        print(f"  {fid}: {title}")
    print("\n== critical regression targets (4) ==")
    for c in failures["critical_regression_targets"]:
        print(f"  {c['id']} {c['finding_id']}: {c['regression_test_state']} {c['per_role_probe_status']}")
    latest_role = failures.get("latest_role", "new")
    print(f"\n== E2E ({latest_role}) ==")
    for role in [r for r in ("new", "phase10") if r in role_results]:
        r_e2e = role_results.get(role, {}).get("e2e", {})
        ag = r_e2e.get("aggregate", {})
        print(f"  [{role}] hard checks {ag.get('hard_checks_passed')}/{ag.get('hard_checks_total')}; "
              f"outcome capture {ag.get('important_event_outcome', {}).get('capture_rate')}; "
              f"unnecessary windows violated {ag.get('unnecessary_reactions', {}).get('windows_violated')}/{ag.get('unnecessary_reactions', {}).get('windows')}; "
              f"privacy violations {len(ag.get('privacy', {}).get('violations', []))}; "
              f"deletion {ag.get('deletion', {}).get('checks_passed')}/{ag.get('deletion', {}).get('checks_total')}")
    old_fixed = [c["id"] for c in failures["old_findings"] if c["status"] == "fixed_in_phase10"]
    print(f"  old findings fixed in phase10: {len(old_fixed)} ({', '.join(old_fixed)})")
    print(f"\noutputs: {root / 'FINAL_REPORT.md'}, EXECUTION_PATH_AUDIT.md, E2E_SCENARIO_REPORT.md, REGRESSION_REPORT.md, "
          f"FAILURE_CASES.json, MODEL_COMPARISON.csv, DASHBOARD/index.html, results/, SHA256SUMS")
    print(f"elapsed: {time.time() - t_start:.1f}s  workdir: {workdir}  sha: {sha}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
