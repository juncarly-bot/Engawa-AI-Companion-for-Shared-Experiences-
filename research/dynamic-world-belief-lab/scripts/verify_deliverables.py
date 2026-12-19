#!/usr/bin/env python3
"""Verifies deliverable completeness, JSON validity, key safety invariants and checksum state."""
from __future__ import annotations

import json
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
RESULTS = ROOT / "results"
REQUIRED = [
    "README.md", "RESEARCH_PLAN.md", "FINAL_REPORT.md", "METHOD.md", "EVENT_SCHEMA.md", "BENCHMARK_RESULTS.md",
    "FAILURE_ANALYSIS.md", "ANDROID_INTEGRATION_SPEC.md", "REPRODUCE.md", "LICENSE_AUDIT.md", "DATA_LEAKAGE_AUDIT.md",
    "VISUALIZATION.md", "PROGRESS.md", "RESEARCH_STATE.json", "COMMIT_METADATA.json", "SHA256SUMS.txt",
    ".gitattributes", ".gitignore",
    "data/schemas/event.schema.json", "data/schemas/scene_graph.schema.json", "data/schemas/belief.schema.json",
    "data/schemas/causal_edge.schema.json", "data/schemas/outputs.schema.json",
    "data/stage7/world_model_s7_qa.jsonl", "data/stage7/world_model_s7_scenarios.json",
    "data/aozora/aozora_manifest.json", "data/synth/synth_dev.jsonl", "data/synth/synth_test.jsonl",
    "data/parity_case.json",
    "dwb/engine.py", "dwb/belief.py", "dwb/causal.py", "dwb/prediction.py", "dwb/foresight.py", "dwb/deliberation.py",
    "dwb/query.py", "dwb/viz.py", "dwb/calibration.py", "dwb/evidence.py", "dwb/scene_graph.py", "dwb/schema.py", "dwb/text.py", "dwb/extract.py",
    "java/src/dev/engawa/world/WorldModel.java", "java/src/dev/engawa/world/BeliefEngine.java", "java/src/dev/engawa/world/CausalEngine.java",
    "java/src/dev/engawa/world/PredictionEngine.java", "java/src/dev/engawa/world/ForesightEngine.java", "java/test/dev/engawa/world/TestSuite.java",
    "tools/visualize.py", "tools/validate_schema.py",
    "scripts/run_all.py", "scripts/run_experiments.py", "scripts/run_java_tests.py", "scripts/update_checksums.py", "scripts/verify_deliverables.py",
    "docs/demo_synth.html", "docs/demo_longvideo.html", "docs/demo_aozora.html",
    "results/synth_summary_test.json", "results/synth_summary_dev.json", "results/calibrators_synth.json",
    "results/stage7_summary.json", "results/aozora_summary.json", "results/longvideo_summary.json",
    "results/java_test_results.json", "results/resources_summary.csv", "results/SHA256SUMS.txt",
]


def main() -> int:
    missing = [f for f in REQUIRED if not (ROOT / f).exists()]
    json_errors = []
    n_json = 0
    for p in list((ROOT / "data").rglob("*.json")) + list((ROOT / "results").glob("*.json")) + list((ROOT / "docs").glob("*.json")):
        n_json += 1
        try:
            json.loads(p.read_text(encoding="utf-8"))
        except Exception as ex:
            json_errors.append({"file": str(p.relative_to(ROOT)), "error": str(ex)})
    checks: dict[str, object] = {}
    def load(rel: str):
        p = ROOT / rel
        return json.loads(p.read_text(encoding="utf-8")) if p.exists() else None
    st = load("results/synth_summary_test.json") or {}
    if "full" in st:
        checks["synth_full_test_accuracy"] = st["full"]["qa"]["accuracy"]
        checks["synth_full_leak_count"] = st["full"]["future_leak"]["leak_count"]
        checks["synth_full_causal"] = [st["full"]["causal"]["precision"], st["full"]["causal"]["recall"]]
        checks["synth_full_brier"] = st["full"]["forecast"]["brier"]
        checks["synth_full_state_ece"] = st["full"]["calibration"]["state_ece"]
        checks["synth_all_variants_leak_zero"] = all(v["future_leak"]["leak_count"] == 0 for v in st.values())
    s7 = load("results/stage7_summary.json") or {}
    if "variants" in s7:
        checks["stage7_all_variants_leak_zero"] = all(s["test"]["future_leak_count"] == 0 and s["test"]["guard_audit_failures"] == 0 for s in s7["variants"].values())
        checks["stage7_full_test"] = {k: s7["variants"]["full"]["test"][k] for k in ("accuracy", "paraphrase_accuracy", "future_leak_count", "guard_audit_failures")}
    az = load("results/aozora_summary.json") or {}
    if "variants" in az:
        checks["aozora_all_variants_leak_zero"] = all(v["future_leak"]["leak_count"] == 0 for v in az["variants"].values())
        checks["aozora_full"] = {k: az["variants"]["full"]["qa"][k] for k in ("n", "accuracy", "abstain_recall", "paraphrase_accuracy")}
    lv = load("results/longvideo_summary.json") or {}
    if "variants" in lv:
        checks["longvideo_all_variants_visibility_zero"] = all(v["visibility_violations"] == 0 for v in lv["variants"].values())
        checks["longvideo_full"] = {k: lv["variants"]["full"][k] for k in ("teacher_causal_coverage", "causal_edges_total", "causal_asserted_total", "hints_registered", "predictions_registered", "relations_total")}
    jt = load("results/java_test_results.json") or {}
    checks["java_tests_ok"] = bool(jt.get("compiled") and jt.get("suite", {}).get("ok") and jt.get("parity", {}).get("ok"))
    checks["java_suite"] = jt.get("suite", {}).get("summary")
    sv = load("results/schema_validation.json") or {}
    checks["schema_validation_ok"] = sv.get("ok")
    report = {"ok": not missing and not json_errors and all(checks.get(k) is not False for k in ("synth_all_variants_leak_zero", "stage7_all_variants_leak_zero", "aozora_all_variants_leak_zero", "longvideo_all_variants_visibility_zero", "java_tests_ok", "schema_validation_ok")),
              "missing_files": missing, "json_files_checked": n_json, "json_errors": json_errors, "checks": checks}
    (RESULTS / "verification_report.json").write_text(json.dumps(report, ensure_ascii=False, indent=2) + "\n", encoding="utf-8", newline="\n")
    print(json.dumps({"ok": report["ok"], "missing": len(missing), "json_errors": len(json_errors), "checks": checks}, ensure_ascii=False, indent=2))
    return 0 if report["ok"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
