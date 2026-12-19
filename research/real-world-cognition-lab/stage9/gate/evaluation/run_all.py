#!/usr/bin/env python3
"""Regenerate all offline evaluation reports on CPU (no GPU, no paid API)."""
from __future__ import annotations

import sys
import pathlib

EVAL_DIR = pathlib.Path(__file__).resolve().parent
if str(EVAL_DIR) not in sys.path:
    sys.path.insert(0, str(EVAL_DIR))

import api_cost_estimate  # noqa: E402
import baselines_eval  # noqa: E402
import independent_data  # noqa: E402
import leakage_audit  # noqa: E402
import opportunity_loss_eval  # noqa: E402
import silent_body_eval  # noqa: E402


def main():
    print("== 1/6 independent_data ==")
    independent_data.main()
    print("== 2/6 baselines_eval ==")
    baselines_eval.main()
    print("== 3/6 leakage_audit ==")
    leakage_audit.main()
    print("== 4/6 silent_body_eval ==")
    silent_body_eval.main()
    print("== 5/6 opportunity_loss_eval ==")
    opportunity_loss_eval.main()
    print("== 6/6 api_cost_estimate ==")
    api_cost_estimate.main()
    print("ALL EVALUATION REPORTS REGENERATED (CPU only, no paid API)")


if __name__ == "__main__":
    main()
