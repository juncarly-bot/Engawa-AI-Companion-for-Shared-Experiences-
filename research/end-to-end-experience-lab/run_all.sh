#!/usr/bin/env bash
# Engawa End-to-End Experience Lab one-shot runner (Linux/macOS/Git Bash).
# Usage: ./run_all.sh [phase10_ref]
set -euo pipefail
cd "$(dirname "$0")"
export PYTHONIOENCODING=utf-8
python3 RUNNER/tests/run_tests.py
if [ $# -ge 1 ] && [ -n "${1:-}" ]; then
  python3 RUNNER/run_e2e_lab.py --phase10-ref "$1"
else
  python3 RUNNER/run_e2e_lab.py
fi
