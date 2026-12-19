# Continuous Independent Audit — Progress

- Branch: `research/continuous-independent-audit`
- Role: independent Audit & QA (separate from Android Development HQ, Intelligence Research Institute, GPU Research Institute)
- Base branch: `origin/main` at `4a61653` (audit-only branch; no product code changes)
- Last updated: 2026-12-19

## Constraints honored

- No changes to `main`, Android app code, existing research branches, or the frozen `research/end-to-end-experience-lab` harness.
- No GPU use, no paid API calls, no Astra sealed evaluation data, no PC Companion Bridge / VOICEVOX work.
- Synthetic data only. Other divisions' processes, sessions, and worktrees are left untouched.
- Small commits pushed after each completed item. Resume from this file and `RESEARCH_STATE.json`.

## Work items

| ID | Scope | Status | Deliverable |
| --- | --- | --- | --- |
| A0 | Branch bootstrap, state tracking, baseline inventory | done | `PROGRESS.md`, `RESEARCH_STATE.json` |
| A1 | Reconcile Phase 10 report discrepancy (41/43 vs frozen 34/43) and capture baseline evidence | done | `REGRESSION_REPORT.md`, `evidence/frozen-lab-rerun-10dacab/` |
| A2 | Independent probes for E2E-001 (v3 long-absence resume + narrative recall) and E2E-003 (delayed save after delete-all) | pending | `REGRESSION_REPORT.md`, probes/tests |
| A3 | Critical privacy/safety re-verification with synthetic data | pending | `PRIVACY_AUDIT.md`, `FAILURE_CASES.json` |
| A4 | Source audit: async races, thread safety, leaks, SQLite integrity, memory resurrection, duplicates, mis-speech, emotion/animation, loops, background work, lifecycle, process-kill, timeout/offline/missing key | pending | `AUDIT_REPORT.md`, `FAILURE_CASES.json` |
| A5 | Cross-research audit matrix (branches, evidence quality, adoption A–E) | pending | `RESEARCH_ADOPTION_MATRIX.csv` |
| A6 | API cost audit (code + logs; measured vs estimated; 1h/3h/6h monthly) | pending | `API_COST_AUDIT.md` |
| A7 | Motorola edge 40 device QA protocol for 30/60/120 min sessions | pending | `DEVICE_TEST_PROTOCOL.md` |
| A8 | Final state, reproduction instructions, review pass | pending | `RESEARCH_STATE.json`, `REPRODUCE.md` |

## Current notes

- Baseline Phase 10 SHA: `10dacab1c21eeefdd93588145cfb9955988f88e0`.
- Latest Phase 10 / Phase 11 research-integration SHA observed: `7eb2ffc` (commits `828cc70`, `7eb2ffc` after baseline).
- Frozen E2E lab (`research/end-to-end-experience-lab` @ `aab28ba`) committed report says Phase 10 checks are 34/43 at `aa70e5e`; clean rerun at `10dacab` gives 41/43. The 2 remaining reds are caused by frozen-adapter hardcodes (`resume_delivered_by_v3_path=false`; simulated old `AutonomyState.save` on delete-all), so separate product-path probes are needed. Evidence: `evidence/frozen-lab-rerun-10dacab/`.
- Fixed candidates: E2E-001 and E2E-003 were addressed after `6091577` in `c86d4e2`; `71587ab` addressed E2E-010.
- Prior Stage 8 branch `research/active-perception-stage8` is paused and untouched.

## Next action

1. Build separate audit-only probes that exercise product execution paths for E2E-001 and E2E-003.
2. Prove red on pre-fix `6091577` and green on post-fix `10dacab`/`7eb2ffc`.
3. Record outputs under `probes/` and `evidence/`, then finish `REGRESSION_REPORT.md` and commit/push A2.
