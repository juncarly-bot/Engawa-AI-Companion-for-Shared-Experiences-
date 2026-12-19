# Reproduce — Independent Continuous Audit (Phase 10/11 Baseline)

Audit branch: `research/continuous-independent-audit` (base `origin/main` at `4a61653`; audit-only additions under
`research/continuous-independent-audit/`; **no product code, `main`, other research branches, or frozen E2E harness
files were modified**). Product baseline audited: `10dacab1c21eeefdd93588145cfb9955988f88e0` (Phase 10) with
product sources byte-identical to `7eb2ffc` (`git diff 10dacab 7eb2ffc -- engawa/app/src/main` is empty).

All audit work is CPU-only, offline, synthetic-data-only where probes are involved; **no paid API**, no GPU, no
Astra sealed access, and no edits to other divisions' worktrees/sessions. Phase 13 work in another division's
`Engawa-phase13` worktree was not touched by this audit.

## 1. Required deliverables checklist

| Deliverable | Status | Location |
| --- | --- | --- |
| `PROGRESS.md` | present | `PROGRESS.md` |
| `AUDIT_REPORT.md` | present | `AUDIT_REPORT.md` |
| `REGRESSION_REPORT.md` | present | `REGRESSION_REPORT.md` |
| `PRIVACY_AUDIT.md` | present | `PRIVACY_AUDIT.md` |
| `RESEARCH_ADOPTION_MATRIX.csv` (+ survey) | present | `RESEARCH_ADOPTION_MATRIX.csv`, `RESEARCH_SURVEY.md` |
| `API_COST_AUDIT.md` | present | `API_COST_AUDIT.md` |
| `DEVICE_TEST_PROTOCOL.md` (+ scripts/template) | present | `DEVICE_TEST_PROTOCOL.md`, `device/` |
| `FAILURE_CASES.json` | present (13 cases: PS-01..08, SRC-01..05) | `FAILURE_CASES.json` |
| `RESEARCH_STATE.json` | present | `RESEARCH_STATE.json` |
| `REPRODUCE.md` | present | this file |
| Audit code/tests/logs | present | `probes/`, `evidence/`, `device/` |

## 2. Environment used

- Windows 11, JDK 17 (`C:\Program Files\Microsoft\jdk-17.0.20.101-hotspot\`), Python 3.15 (audit helper scripts use
  standard library; 3.10+ should work), Git, GitHub CLI `gh`, Android SDK at `C:\Users\junca\AppData\Local\Android\Sdk`
  (API 35 / build-tools 35.0.0), Gradle 8.10.2 wrapper from the product repo.
- Offline caches: `~/.gradle/caches/modules-2/files-2.1` and Robolectric
  `~/.m2/repository/org/robolectric/android-all-instrumented/15-robolectric-12650502-i7/android-all-instrumented-15-robolectric-12650502-i7.jar`.
- Clean product extractions used in the audit (read-only copies, not repo worktrees):
  `audit-probe/pre/engawa` (`6091577`), `audit-probe/post/engawa` (`10dacab`), `audit-probe/latest/engawa` (`7eb2ffc`).
  Only `local.properties` and `app/build.gradle` (Robolectric test dependency/offline `testOptions`) were added to
  those throw-away copies; product sources were never edited.

## 3. Result summary (what a reproducer should see)

| Item | Expected result | Evidence / command |
| --- | --- | --- |
| A1 frozen lab rerun | Clean frozen lab `aab28ba` at `10dacab`: **41/43** hard checks (148.0 s); committed `aab28ba` report was 34/43 at older `aa70e5e`; harness `E2EHarness.java` SHA-256 `3e47d43f…e5d9` unchanged; remaining 2 reds are adapter hardcodes | `REGRESSION_REPORT.md` A1; `evidence/frozen-lab-rerun-10dacab/README.md` |
| A2 E2E-001/E2E-003 probes | Pre-fix `6091577`: **4 failures/0 errors**; post-fix `10dacab`: **4 pass**; latest `7eb2ffc`: **4 pass** | `probes/run_e2e_probes.py`; `evidence/e2e-probes/SUMMARY.json` |
| A3 privacy probes | On `10dacab`: **4 tests, 4 pass** documenting residuals PS-01..PS-08 (tests assert current undesired behavior; passing = reproduced) | `probes/run_privacy_probes.py`; `evidence/privacy-probes/SUMMARY.json` |
| A4 product JVM suite | Clean `7eb2ffc` extraction: **471 tests / 93 classes, 0 failures, 0 errors, 0 skipped** (BUILD SUCCESSFUL 1m46s); this equals baseline 467 + 4 tests added by `828cc70` (`Phase10CoViewingDiagnosticsTest` 1 + `Phase10LongHorizonTest` 3) | `evidence/jvm-tests/SUMMARY.json`; `latest-jvm-tests.log` |
| A4 CI status | `Engawa APK` run `50449448237` at `7eb2ffc`: conclusion `success`, 4/4 jobs (`upgrade-from-051`, `android-tests`, `debug-apk`, `release-signed-apk`) | `gh run view 50449448237 --repo kizoku777/Engawa-AI-Companion-for-Shared-Experiences- --json conclusion,jobs` |
| A5 research matrix | `RESEARCH_ADOPTION_MATRIX.csv`: 29 rows × 23 columns (25 research branches + Phase 10/11/12 baselines + independent cognition audit); summary in `RESEARCH_SURVEY.md` | `RESEARCH_ADOPTION_MATRIX.csv`, `RESEARCH_SURVEY.md` |
| A6 API cost audit | Measured audit/Phase 12 paid calls **0 / $0**; mock 10-turn token counts labeled mock; monthly 1h/3h/6h estimates separate from measured; no quality-ignoring cuts recommended | `API_COST_AUDIT.md` |
| A7 device protocol | `DEVICE_TEST_PROTOCOL.md` + read-only `device/measure_session.py`, `device/summarize_session.py`, `device/RUN_SHEET_TEMPLATE.csv`; scripts `--help`/compile/synthetic-CSV tested; physical Motorola edge 40 run **not performed** | `DEVICE_TEST_PROTOCOL.md`, `device/` |

## 4. Reproduce the probe runs (A2 and A3)

Run from the audit branch checkout (any directory); the runners resolve the product repository read-only and use
`git archive` into fresh temporary directories. No network, paid API, or GPU is used.

```powershell
# A2 — E2E-001 / E2E-003 product-path probes (pre, post, latest)
python -X utf8 research/continuous-independent-audit/probes/run_e2e_probes.py `
  --repo "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" `
  --out research/continuous-independent-audit/evidence/e2e-probes `
  --require pre=fail --require post=pass --require latest=pass

# A3 — synthetic privacy probes (post 10dacab; product sources identical at 7eb2ffc)
python -X utf8 research/continuous-independent-audit/probes/run_privacy_probes.py `
  --repo "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" `
  --out research/continuous-independent-audit/evidence/privacy-probes `
  --require post=pass
```

Runner behavior (`probes/run_e2e_probes.py` and `probes/run_privacy_probes.py`):
1. `git rev-parse <ref>^{commit}` and `git archive --format=tar <sha> engawa` into a temp directory.
2. Writes only the temp copy's `local.properties` (`sdk.dir=...`) and appends to the temp copy's `app/build.gradle`:
   `testOptions` with `unitTests.includeAndroidResources = true` + `robolectric.offline=true` +
   `robolectric.dependency.dir=<cached SDK dir>`, and `testImplementation 'org.robolectric:robolectric:4.14.1'`.
3. Copies `AuditE2EProbeTest.java` or `AuditPrivacyProbeTest.java` into the temp test source set.
4. Runs `cmd /c <temp>\engawa\gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest --tests <probe>`.
5. Copies JUnit XML + Gradle log into the evidence directory and writes `SUMMARY.json` with probe SHA-256.

Expected probe SHA-256 values: `AuditE2EProbeTest.java` =
`1732b86eb464af56a42e87862e6974312ae011c6a2d0fdc3ccfee5eb4217442c`; `AuditPrivacyProbeTest.java` =
`c5cd9fd57863c1669dac0f398eb0b9b3cbe02e0d986185b90be58da7ff5362e3` (also recorded in the corresponding
`SUMMARY.json` files). Probe tests must be read as
regression/documentation of behavior: the E2E tests assert desired post-fix behavior (fail pre-fix, pass post-fix);
the privacy tests assert the *observed residual* behavior on `10dacab` (pass = residual reproduced).

## 5. Reproduce the frozen E2E lab rerun (A1)

Follow `evidence/frozen-lab-rerun-10dacab/README.md`; summary:
- Create a detached worktree of `research/end-to-end-experience-lab` at `aab28ba` (do not run in place: the runner
  overwrites tracked outputs in the lab).
- Run `python -X utf8 RUNNER\run_e2e_lab.py --phase10-ref 10dacab --workdir <isolated-dir>` from that worktree; the
  lab extracts product sources at `10dacab` itself. Expected: 41/43 hard checks, elapsed ≈148 s, CR-01..04 probes
  `behavior_ok`, S8 residual adapter artifact; `E2EHarness.java` hash stays
  `3e47d43fe6b923fc7e5ef0a810147662d23fab16022fd16fb880ba984130e5d9`.
- The committed lab report at `aab28ba` reports 34/43 because it evaluated older `aa70e5e`; 41/43 is the clean rerun at
  `10dacab`. Neither number alone decides E2E-001/E2E-003 — use A2 product-path probes.

## 6. Reproduce the full product JVM suite (A4)

```powershell
$tmp = Join-Path $env:TEMP ("engawa-jvm-" + [guid]::NewGuid().ToString("N"))
New-Item -ItemType Directory -Path $tmp | Out-Null
git -C "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" archive --format=tar 7eb2ffc engawa | tar -x -C $tmp
Set-Content -Encoding ASCII (Join-Path $tmp "engawa\local.properties") "sdk.dir=C\:\\Users\\junca\\AppData\\Local\\Android\\Sdk"
cmd /c "$tmp\engawa\gradlew.bat" --offline --no-daemon --console=plain :app:testDebugUnitTest
```

- Expected: `BUILD SUCCESSFUL`; JUnit XMLs under `$tmp\engawa\app\build\test-results\testDebugUnitTest\TEST-*.xml`
  total 471 tests / 0 failures / 0 errors / 0 skipped across 93 classes. The audit's `evidence/jvm-tests/SUMMARY.json`
  was generated from a `7eb2ffc` extraction whose test source set also had two audit probe files (5 tests) added;
  those two classes (`AuditE2EProbeTest` 4, `AuditProbeExplore2Test` 1) are excluded from the 471 count. Product test
  sources need no Robolectric dependency; only the audit probe tests do.
- Baseline reconciliation: `git diff --stat 10dacab 7eb2ffc -- engawa/app/src/test` shows only
  `Phase10CoViewingDiagnosticsTest.java` (1 test) and `Phase10LongHorizonTest.java` (3 tests) added by `828cc70`;
  471 − 4 = 467 = the claimed Phase 10 baseline JVM count.
- CI: `gh run view 50449448237 --repo kizoku777/Engawa-AI-Companion-for-Shared-Experiences- --json conclusion,headSha,jobs`
  → head `7eb2ffc…`, conclusion `success`, all four jobs `success`.

## 7. Reproduce the research matrix (A5)

```powershell
git -C "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" fetch origin --prune
git -C "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" for-each-ref `
  --sort=-committerdate --format="%(refname:short)|%(objectname:short)|%(committerdate:iso8601)|%(subject)" `
  refs/remotes/origin/research refs/remotes/origin/feature refs/remotes/origin/audit
```

- Read each branch's reports with `git show <ref>:<path>` / `git ls-tree -r --name-only <ref>` from clean git objects,
  never from another division's dirty worktree. Columns in `RESEARCH_ADOPTION_MATRIX.csv`: id, branch, latest_commit,
  date, scope, status_classification, verdict_A_E, component_verdicts, real_data_accuracy, synthetic_accuracy,
  unknown_environment_generalization, inference_speed, ram, model_size, license, reproducibility,
  android_portability, overlap_with_existing_features, implementation_risk, api_cost_reduction,
  measurement_conditions, caveats, evidence_refs.
- Verdict key: `A` adopted/verified; `B` integration candidate; `C` more research needed; `D` reject now; `E`
  pending/unfinished. Every metric in the CSV keeps its measurement condition; do not compare numbers produced under
  different datasets/hardware/harnesses. Synthetic/controlled 100% scores are labelled generated-world upper bounds,
  never real-world performance.
- Branch tips observed on 2026-12-19 include: `research/active-perception-stage8` `89138cc` (WIP; local paused worktree
  older `f183dfc`), `research/cognitive-intelligence-lab` `7f4e7ff` (B; EMA adaptation adopted opt-in in Phase 12;
  graph memory D — 100k 150.36 MB/p95 146.58 ms; full knowledge expansion D; other modules C synthetic-only),
  `research/cognitive-context-compiler` `6fe3699` (C; 30% input-reduction target missed; proxy +47.16% cost vs A),
  `research/embodied-intelligence-lab` `d186021` (B conflict arbitration), character-visual-consistency lab/stage2/3
  (`ea30874`/`0e66a13`/`c68478f`, C static-only), `research/episodic-memory-stage2` `785f42f` (B),
  `research/dynamic-world-belief-lab` `9d1a17d` (A structured core), `research/multimodal-stage7` `3c7b114`
  (A contracts / D models), `research/long-video-teacher-lab` `669436f` (B), `research/personality-conversation-lab`
  `251edd1` (A), `research/android-runtime-efficiency` `73e3a1c` (A), `research/independent-quality-lab` `a355cb5` (A),
  `research/end-to-end-experience-lab` `aab28ba` (A), `research/autonomous-engine` / `phase7-restore` `c312ee4` (A);
  product baselines `feature/phase10-integrated-companion` (`594d01b`/`10dacab`/`7eb2ffc`),
  `feature/phase11-research-integration` `1c91ef1`, `feature/phase12-personal-companion` `7389280` (reported context;
  Phase 12 not independently re-executed by this baseline audit), `audit/cognition-stage3-independent` `a41dd2d`.

## 8. Reproduce the API cost estimates (A6)

- Read product constants from `10dacab`: `ApiUsage.java:27,56-83,95-108,147-210`, `UsageBudget.java:16-122`,
  `Ai.java:112-292`, `DeepSeekProtocol.java:12-53`, `ApiCostGate.java`, `CallBudget.java`. No paid calls needed.
- Formula (all estimates): peak cost USD = `(miss_in × $0.30 + hit_in × $0.006 + out × $1.20) / 1,000,000`; off-peak
  is half; JPY = USD × 150. Monthly = 30 days × daily hours × per-hour units; `API_COST_AUDIT.md` §6.1 lists the
  assumptions and per-call/per-unit costs so any reviewer can rescale using measured `api_usage` rows.
- Measured evidence: zero paid calls in this audit and Phase 12; Phase 12 mock loopback 10-turn counts
  (`12,260 in / 612 out / cache 10,070 / $0.001452`) are mock, not provider measurements. Real tokenizer/cache/bill
  remain unmeasured; use the Phase 12 `DeepSeekApiEvaluationPhase12Test` approval path with explicit approval and caps
  before making cost cuts.

## 9. Reproduce device QA (A7)

```powershell
python -X utf8 research/continuous-independent-audit/device/measure_session.py --help
python -X utf8 research/continuous-independent-audit/device/measure_session.py --serial <SERIAL> `
  --duration-min 30 --interval-s 30 --package dev.muse.plus --label D1-anime-30min `
  --out runs/D1-anime-30min.csv
python -X utf8 research/continuous-independent-audit/device/summarize_session.py "runs\*.csv" `
  --json-out runs/summary.json
```

Follow `DEVICE_TEST_PROTOCOL.md` for the session matrix, baseline conditions, manual rating scales, safety stop rules,
regression R1 and report template. These scripts are read-only (`dumpsys`/`/proc/loadavg`) and do not collect screen
text, audio, keys or databases. **No physical Motorola edge 40 session was run in this audit**; the device QA report
remains pending. `device/measure_session.py` requires exactly one explicit `--serial` and validates `adb get-state`;
it aborts cleanly on Ctrl+C and writes a summary JSON. `summarize_session.py` was verified on a synthetic CSV;
`--help`/`py_compile` pass for both scripts.

## 10. Known limits and interpretation rules

- Phase 10 baseline (`10dacab`/`7eb2ffc`) is the source-audit target. Phase 11 `1c91ef1`, Phase 12 `7389280`, newer
  research tips (`7f4e7ff`, `c68478f`, `6fe3699`, `d186021`, Stage 8 `89138cc`) and in-progress Phase 13
  (`Engawa-phase13`, untouched by this audit) are newer; their report claims are recorded as report-sourced context
  in A5/P11–P12 rows, not as independently re-executed audits.
- Findings PS-01..PS-08 and SRC-01..SRC-05 apply to `10dacab` and source-identical `7eb2ffc`; later Phase 12 commits
  were not re-probed, so do not assume fixes or persistence without re-running probes against the desired SHA.
- The frozen E2E lab was never modified; 34/43 (committed at older SHA) and 41/43 (clean rerun at `10dacab`) are both
  genuine measurements at different SHAs, and the two frozen reds are adapter artifacts per A2.
- Synthetic 100% / generated-world / mocked / proxy / estimated values are never real-world/real-device/real-API
  performance; monthly costs are estimates, not invoices; device QA metrics must be labeled measured on device only
  after a physical run.
