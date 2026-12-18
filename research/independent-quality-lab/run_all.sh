#!/usr/bin/env bash
# Engawa Independent Quality Lab - one-shot runner (Linux/macOS/Git Bash)
# 製品コードは変更しません。成果物は research/independent-quality-lab/ 配下に出力されます。
set -euo pipefail
cd "$(dirname "$0")"
export PYTHONIOENCODING=utf-8

echo "[1/5] Generate & validate artificial scenario corpus"
(cd SCENARIOS && python generate_scenarios.py && python validate_scenarios.py)

echo "[2/5] Lab self-tests"
python BENCHMARK_RUNNER/tests/run_tests.py

echo "[3/5] Independent benchmark (set NEW_REF=<sha> to re-evaluate a specific commit)"
ARGS=()
if [ -n "${NEW_REF:-}" ]; then ARGS+=(--new-ref "$NEW_REF"); fi
if [ "${SKIP_LONGTERM:-0}" = "1" ]; then ARGS+=(--skip-longterm); fi
python BENCHMARK_RUNNER/run_benchmark.py "${ARGS[@]}"

echo "[4/5] Refresh regression test results (with benchmark invariants)"
python BENCHMARK_RUNNER/tests/run_tests.py

echo "[5/5] Done. Open DASHBOARD/index.html (load results/evaluation_results.json to update)."
ls -1 REGRESSION_REPORT.md PRIVACY_TEST_REPORT.md FAILURE_CASES.json MODEL_COMPARISON.csv
