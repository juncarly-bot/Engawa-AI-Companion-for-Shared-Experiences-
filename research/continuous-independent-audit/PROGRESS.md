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
| A2 | Independent probes for E2E-001 (v3 long-absence resume + narrative recall) and E2E-003 (delayed save after delete-all) | done | `REGRESSION_REPORT.md`, `probes/`, `evidence/e2e-probes/` |
| A3 | Critical privacy/safety re-verification with synthetic data | done | `PRIVACY_AUDIT.md`, `FAILURE_CASES.json`, `probes/AuditPrivacyProbeTest.java`, `probes/run_privacy_probes.py`, `evidence/privacy-probes/` |
| A4 | Source audit: async races, thread safety, leaks, SQLite integrity, memory resurrection, duplicates, mis-speech, emotion/animation, loops, background work, lifecycle, process-kill, timeout/offline/missing key | done | `AUDIT_REPORT.md`, `FAILURE_CASES.json`, `evidence/jvm-tests/` |
| A5 | Cross-research audit matrix (branches, evidence quality, adoption A–E) | done | `RESEARCH_ADOPTION_MATRIX.csv`, `RESEARCH_SURVEY.md` |
| A6 | API cost audit (code + logs; measured vs estimated; 1h/3h/6h monthly) | done | `API_COST_AUDIT.md` |
| A7 | Motorola edge 40 device QA protocol for 30/60/120 min sessions | done | `DEVICE_TEST_PROTOCOL.md`, `device/measure_session.py`, `device/summarize_session.py`, `device/RUN_SHEET_TEMPLATE.csv` |
| A8 | Final state, reproduction instructions, review pass | done | `RESEARCH_STATE.json`, `REPRODUCE.md` |

## Current notes

- Baseline Phase 10 SHA: `10dacab1c21eeefdd93588145cfb9955988f88e0`.
- Latest Phase 10 / Phase 11 research-integration SHA observed: `7eb2ffc` (commits `828cc70`, `7eb2ffc` after baseline).
- Frozen E2E lab (`research/end-to-end-experience-lab` @ `aab28ba`) committed report says Phase 10 checks are 34/43 at `aa70e5e`; clean rerun at `10dacab` gives 41/43. The 2 remaining reds are caused by frozen-adapter hardcodes (`resume_delivered_by_v3_path=false`; simulated old `AutonomyState.save` on delete-all), so separate product-path probes are needed. Evidence: `evidence/frozen-lab-rerun-10dacab/`.
- Fixed candidates: E2E-001 and E2E-003 were addressed after `6091577` in `c86d4e2`; `71587ab` addressed E2E-010.
- Prior Stage 8 branch `research/active-perception-stage8` is paused and untouched.
- A2 done: `probes/AuditE2EProbeTest.java` + `probes/run_e2e_probes.py` + `evidence/e2e-probes/`
  show 4/4 failures at pre-fix `6091577` and 4/4 pass at post-fix `10dacab` and latest `7eb2ffc`.
  E2E-001 and E2E-003 are independently verified through product execution paths; frozen harness
  remains untouched. Evidence: `evidence/e2e-probes/SUMMARY.json`.

- A3 done: `PRIVACY_AUDIT.md`, `FAILURE_CASES.json`, synthetic Robolectric probes
  `probes/AuditPrivacyProbeTest.java` + `probes/run_privacy_probes.py` + `evidence/privacy-probes/`.
  On `10dacab` (sources identical at `7eb2ffc`) 4/4 probes pass by reproducing confirmed residuals:
  PS-01 keyword-only PII filter (High), PS-02 async episodic erase lost on process death + no startup
  reconciliation (High), PS-03 stale `saveNarrative` resurrects work/bond/predictions after wipe (High),
  PS-04 non-atomic `confirmDelete` ordering (Medium), PS-05 wildcard-allowed dialer/WhatsApp/Telegram/LINE
  (Medium), PS-06 unfiltered recalled user/chat/import secrets at prompt assembly (Medium), PS-07 screen-off
  prefs/timeline rewrite in wipe window (Low), PS-08 work-deletion title heuristic/legacy async residue (Low).
  No secret logging or cleartext external endpoint found; `AutonomyHost` clearEpoch guard holds.
- Note: Phase 12 final commit `7389280` and `research/cognitive-intelligence-lab` @ `7f4e7ff` now exist;
  A5 research matrix will include them. Phase 13 development is active in another division's worktree
  (`Engawa-phase13`); this audit session does not modify it.

- A4 done: `AUDIT_REPORT.md` covers all requested source-audit categories with file:line, repro, severity,
  fix; `FAILURE_CASES.json` now has PS-01..08 + SRC-01..05. Full product JVM suite on clean `7eb2ffc`
  extraction: **471/471 pass** (93 classes, 0 failures/errors/skipped; 1m46s; evidence `evidence/jvm-tests/`).
  This reconciles the claimed 467 at `10dacab` (`828cc70` added 4 tests: 471-4=467). CI run 50449448237 at
  `7eb2ffc` re-checked: 4/4 jobs success. Confirmed new source findings: SRC-01 AI-extracted memory confidence
  hardcoded 100 (Medium), SRC-02 narrative save debounce starvation/process-kill loss (Medium), SRC-03
  non-transactional multi-step deletion (Medium), SRC-04 PhoneTools Activity leak (Low), SRC-05 Ai.current
  latent thread-safety (Low). No unbounded loops/static growth, secret logging, duplicate-response or
  emotion/animation allowlist defect found.

- A5 done: `RESEARCH_ADOPTION_MATRIX.csv` (29 rows x 23 columns: 25 research branches + Phase 10/11/12 baselines +
  independent cognition audit; required fields incl. real/synthetic accuracy, generalization, speed, RAM, model size,
  license, reproducibility, Android portability, overlap, risk, API-cost reduction, measurement conditions, caveats)
  and `RESEARCH_SURVEY.md`. Fetched origin; newest remote tips recorded incl. `research/active-perception-stage8`
  `89138cc` (WIP), `research/cognitive-intelligence-lab` `7f4e7ff`, new character-visual-consistency-lab/stage2/3,
  `research/cognitive-context-compiler`, `research/embodied-intelligence-lab`, Phase 12 `7389280`/Phase 11 `1c91ef1`.
  Key matrix calls: cognitive-intelligence-lab = B (EMA adaptation adopted opt-in; graph memory D due 100k
  150.36MB/146.58ms; full knowledge expansion D; other modules C synthetic-only); Stage 8 = E pending (WIP) with
  components C/D; context compiler = C (30% input-reduction target missed, proxy cost +47.16%); embodied =
  B (conflict arbitration first candidate, synthetic-only); character visual consistency = C (static-only, 0 humans);
  Stage 2 episodic = B; dynamic world = A structured core; Stage 7 = A contracts / D models; runtime efficiency = A;
  personality = A; quality/E2E labs = A evaluation infra; long-video teacher = B (contracts adopted, model not runtime).

- A6 done: `API_COST_AUDIT.md` — full call inventory (v3 think/reflect, legacy observe, chat, memory extract, diary
  polish, selectTool), price/budget mechanics (stored DeepSeek Flash peak/off-peak table, 150 JPY/USD, reserve/settle,
  default $1/day & $10/month caps, UsageBudget/ api_usage), cost-lever audit (duplicate screens, memory resend, prompt
  cache, context caps, unnecessary calls, memory retrieval, image resolution/count, output caps, local substitution,
  model/call frequency), measured-vs-estimated separation (measured: 0 paid calls/$0 in audit; mock harness 10-turn
  numbers labeled mock; all monthly numbers estimated), and 1h/3h/6h daily-use monthly range tables (central
  auto+v3 ~¥76/¥227/¥454; combined central incl chat/extract/diary/reflect ~¥134/¥367/¥718 at peak; off-peak halves;
  images +1,024-token allowance shown). Findings include deliberate-thinking max_tokens override code observation and
  reservation conservatism. No quality-ignoring cut recommended.

- A7 done: `DEVICE_TEST_PROTOCOL.md` (D1 anime 30, D2 action game 30, D3 study/reading 30, D4 120-min endurance,
  D5 game 60, D6 long idle 30–60, D7 voice/speech, R1 privacy/deletion/offline/process-kill; baseline conditions,
  telemetry capture, anchored rating scales for speech naturalness/emotion/user annoyance, safety abort rules,
  report template, third-party checklist) + read-only `device/measure_session.py` (adb dumpsys battery/thermal/meminfo/
  gfxinfo/window/power/cpuinfo/loadavg → CSV + summary JSON), `device/summarize_session.py` (Markdown/JSON),
  `device/RUN_SHEET_TEMPLATE.csv`. Scripts compile and help/output tested locally without a device; no physical
  Motorola edge 40 run was performed in this audit.

- A8 done: `REPRODUCE.md` (required-deliverables checklist, environment, A1–A7 reproduction commands, probe hashes,
  JVM 471 vs 467 reconciliation, frozen lab rerun summary, research matrix method, API cost formula/assumptions,
  device QA commands, scope/limitations) and final state reconciliation in `RESEARCH_STATE.json`; removed stray
  `device/__pycache__` and added `device/.gitignore`. Required deliverables all present.

## Final status

- All work items A0–A8 **done**; branch `research/continuous-independent-audit` is audit-only on top of `origin/main`
  (`4a61653`) and contains no product code changes. All completed items were committed and pushed after completion.
- Verified claims: clean frozen lab at `10dacab` = 41/43 (committed lab report 34/43 at older `aa70e5e`); E2E-001 and
  E2E-003 pass product-path probes at `10dacab`/`7eb2ffc` and fail at pre-fix `6091577`; product JVM suite at `7eb2ffc`
  = 471/471 pass (467 baseline + 4 tests added by `828cc70`); CR-01..04 behavior_ok with CR-04 adapter inconsistency
  explained by A2; CI run `50449448237` at `7eb2ffc` 4/4 jobs success.
- Residual risk: `FAILURE_CASES.json` has 13 confirmed cases (3 High PS-01/PS-02/PS-03; 6 Medium PS-04/PS-05/PS-06/
  SRC-01/SRC-02/SRC-03; 4 Low PS-07/PS-08/SRC-04/SRC-05). "Privacy violations 0" holds only within the frozen lab's
  checks. A7 device QA on a physical Motorola edge 40 remains for a future run; no paid API/GPU/Astra data used.
- Scope note: Phase 12 (`7389280`), newer research tips (`7f4e7ff`, character-visual-consistency, context compiler,
  embodied intelligence) and in-progress Phase 13 (`Engawa-phase13`) were observed/read for A5 context only; this
  audit's independent source/probe verification targets the Phase 10/11 baseline (`10dacab`/`7eb2ffc`). Re-run probes
  against any newer SHA before claiming fixes there.

## Next action

None for this audit cycle. Resume with `REPRODUCE.md`; if continuing later, target a newer SHA explicitly and follow
the same clean-extraction/probe method (do not reuse old results for new commits).
