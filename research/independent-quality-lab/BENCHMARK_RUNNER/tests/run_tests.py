#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Run the lab self-tests and write results/regression_tests.json."""
from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
sys.path.insert(0, str(ROOT / "BENCHMARK_RUNNER"))
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(ROOT / "SCENARIOS"))

from engawa_qa.util import now_iso, read_json, write_json  # noqa: E402


def main():
    loader = unittest.TestLoader()
    suite = loader.discover(str(HERE), pattern="test_*.py")
    runner = unittest.TextTestRunner(verbosity=1)
    result = runner.run(suite)
    cases = []
    for test, tb in result.failures + result.errors:
        cases.append({"name": str(test), "ok": False, "detail": tb.splitlines()[-1][:300]})
    failed_names = {c["name"] for c in cases}
    # collect passed test names by re-walking suite
    def walk(s):
        for t in s:
            if isinstance(t, unittest.TestSuite):
                yield from walk(t)
            else:
                yield str(t)

    all_names = list(walk(loader.discover(str(HERE), pattern="test_*.py")))
    for n in all_names:
        if n not in failed_names:
            cases.append({"name": n, "ok": True, "detail": ""})
    passed = sum(1 for c in cases if c["ok"])
    total = len(cases)
    out = {
        "generated_at": now_iso(),
        "lab_self_tests": {"passed": passed, "total": total, "all_passed": passed == total and total > 0},
        "existing_suite_status": "未実施（Gradle/Android SDK/エミュレータでの既存テスト再実行は本ランナー対象外。既存テストの変更・実行は行っていない）",
        "cases": cases,
        "note": "BENCHMARK_RUNNER/tests の自己テスト。製品テストの再実行ではない。",
    }
    # add benchmark invariants if a benchmark run exists
    res_p = ROOT / "results" / "evaluation_results.json"
    if res_p.exists():
        res = read_json(res_p)
        inv = []
        for role, v in res.get("versions", {}).items():
            sc = v.get("scenario") or {}
            if sc.get("available"):
                inv.append({"name": f"invariant.{role}.all_scenarios_completed", "ok": sc.get("scenarios_completed") == sc.get("scenarios_total") and sc.get("scenarios_total", 0) >= 500,
                            "detail": f"{sc.get('scenarios_completed')}/{sc.get('scenarios_total')} scenarios"})
                inv.append({"name": f"invariant.{role}.zero_uncaught_exceptions", "ok": sc.get("stability", {}).get("exceptions") == 0,
                            "detail": f"exceptions={sc.get('stability', {}).get('exceptions')}"})
            pf = (v.get("build") or {}).get("product") or {}
            inv.append({"name": f"invariant.{role}.jvm_compile_ok", "ok": bool(pf.get("ok")), "detail": f"compiled={pf.get('compiled_files')} excluded={pf.get('excluded_jvm_incompatible')}"})
        out["benchmark_invariants"] = inv
        out["cases"] = inv + cases
        out["total_with_invariants"] = len(out["cases"])
    write_json(ROOT / "results" / "regression_tests.json", out)
    print(f"self-tests: {passed}/{total} passed; invariants: {len(out.get('benchmark_invariants', []))}")
    for c in out["cases"]:
        if not c["ok"]:
            print("  FAIL:", c["name"], c.get("detail", "")[:160])
    return 0 if passed == total else 1


if __name__ == "__main__":
    sys.exit(main())
