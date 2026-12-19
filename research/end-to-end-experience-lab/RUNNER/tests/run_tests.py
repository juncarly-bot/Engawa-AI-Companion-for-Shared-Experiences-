#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""Run lab self-tests and write results/self_tests.json."""
from __future__ import annotations

import sys
import time
import traceback
from pathlib import Path

HERE = Path(__file__).resolve().parent
LAB = HERE.parents[1]
sys.path.insert(0, str(HERE))
sys.path.insert(0, str(LAB / "RUNNER"))

from test_lab import ALL_TESTS  # noqa: E402
from e2e_qa import util  # noqa: E402


def main() -> int:
    results = []
    passed = 0
    t0 = time.time()
    for name, fn in ALL_TESTS:
        ts = time.time()
        try:
            detail = fn()
            results.append({"name": name, "passed": True, "detail": detail, "elapsed_ms": round((time.time() - ts) * 1000, 1)})
            passed += 1
            print(f"PASS {name} {detail if detail is not None else ''}")
        except Exception as e:
            results.append({"name": name, "passed": False, "error": f"{type(e).__name__}: {e}",
                            "trace": traceback.format_exc()[-1200:], "elapsed_ms": round((time.time() - ts) * 1000, 1)})
            print(f"FAIL {name}: {e}")
    out = {
        "schema": "engawa-e2e-self-tests/1.0",
        "generated_at": "2026-12-19 (JST)",
        "status": "pass" if passed == len(results) else "fail",
        "passed": passed, "total": len(results),
        "elapsed_ms": round((time.time() - t0) * 1000, 1),
        "tests": results,
    }
    util.write_json(LAB / "results" / "self_tests.json", out)
    print(f"self-tests: {passed}/{len(results)} passed -> results/self_tests.json")
    return 0 if passed == len(results) else 1


if __name__ == "__main__":
    sys.exit(main())
