# Reproduce — Runtime Reliability & Replay Evaluation

All commands run on Windows PowerShell 5.1 from the worktree root (`<worktree>`), with the final target commit
`9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14, `origin/integration/phase14-unified-companion`) available in
the repository. The earlier Phase 13 `eb378c5` baseline evidence is retained under `evidence/phase13-eb378c5-*`.
The evaluation is read-only against product code: `git archive` extracts the target ref to a temporary directory,
modifies only that throw-away copy (`local.properties`, plus test-only Robolectric settings for the replay runner),
runs offline Gradle, and deletes the copy unless `--keep-work` is given.

## 1. Prerequisites

- JDK 17 (`java`/`javac` on PATH); Python 3.10+ (`python -X utf8`); Git.
- Android SDK with platform 35 at `%LOCALAPPDATA%\Android\Sdk` (or set `ANDROID_HOME` / pass `--sdk`).
- Offline Gradle caches populated for the product build (AGP 8.8.2, dependencies, `engawa/sherpa-onnx-1.12.14.aar`,
  TFLite AARs, etc.) — the product suite requires the same offline caches as a normal `:app:testDebugUnitTest`.
- Offline Robolectric 4.14.1 + `android-all-instrumented-15-robolectric-12650502-i7` in:
  `%USERPROFILE%\.m2\repository\org\robolectric\android-all-instrumented\15-robolectric-12650502-i7\android-all-instrumented-15-robolectric-12650502-i7.jar`
  (the runner checks this file and fails with a clear message if missing; pass `--robolectric-dir` to override).
- No network access is required for the default evaluation. **0 paid API calls; no API keys needed.**

## 2. Run the evaluation suite (fault matrix + replay + API + long-run)

```powershell
cd <worktree>
python -X utf8 research/runtime-reliability-replay/runner/run_replay_suite.py `
  --repo "<worktree>" `
  --ref 9b9745e `
  --out research/runtime-reliability-replay/evidence/replay
```

Default `--ref` is `9b9745e`. The adapter now uses Phase 14 `Stage8GateSignalState` / canonical feature mapping; to
re-run on another commit, pass `--ref <phase14-or-newer-sha>`.

Expected result (final Phase 14 evaluated run):

- Gradle exit 0; **28 tests, 0 failures, 0 errors, 0 skipped** across:
  - `dev.muse.plus.RuntimeReplayTest` (1 test)
  - `dev.muse.plus.LongRunStressTest` (1 test)
  - `dev.muse.plus.ApiRouteEvalTest` (1 test)
  - `dev.muse.plus.FaultInjectionTest` (25 tests)
- `evidence/replay/SUMMARY.json` records the resolved target SHA, timings and per-test cases.
- `evidence/replay/replay/FAULT_INJECTION_RESULTS.csv` / `.json`: **25 rows = 23 PASS + 2 FAIL** (MEM-02/RR-01 and
  MEM-03/RR-02). `FAIL` rows are confirmed product defects pinned with characterization assertions so the JUnit
  suite itself stays green; see `FAILURE_CASES.json`.
- `evidence/replay/replay/REPLAY_TRACE.json`, `REPLAY_METRICS.csv`: 12 runs, all 7 required stages plus the Phase 14 `stage8_signals` stage; 32 body clips, 14 API plans, 0 network/paid calls.
- `evidence/replay/replay/API_ROUTE_RESULTS.json`: purpose map, route plan, prefix SHA, budget math.
- `evidence/replay/replay/LONGRUN_RESULTS.json`: 24 h and 72 h virtual stream metrics.

Copy the canonical fault CSV deliverable after a fresh run:

```powershell
Copy-Item research/runtime-reliability-replay/evidence/replay/replay/FAULT_INJECTION_RESULTS.csv `
          research/runtime-reliability-replay/FAULT_INJECTION_RESULTS.csv -Force
```

Notes:

- `--keep-work` keeps the temporary archive directory and prints it in `SUMMARY.json` for debugging; the committed
  final evidence was generated without `--keep-work`.
- `--timeout` changes the Gradle timeout (default 1800 s). The full suite takes ~80–90 s on the evaluation host,
  including the real 20 s timeout probe (NET-02).
- Stage8 replay inputs are synthetic numeric scene/audio/ASR/VAD cues; `degraded=true` is expected because S8-CNN/HGB8
  models are not bundled/enabled. No Stage 8 accuracy or device claim is made.
- Running all four test classes in one Gradle invocation lets host `ProcessHandle` CPU accounting include background
  JVM/JIT/GC threads and other test-class threads; treat `host_process_cpu_percent_of_wall` as a host proxy only.

## 3. Run the unmodified product suite at the same target

```powershell
python -X utf8 research/runtime-reliability-replay/runner/run_product_suite.py `
  --repo "<worktree>" `
  --ref 9b9745e `
  --out research/runtime-reliability-replay/evidence/product-suite
```

Expected (verified at Phase 14): **623 tests, 0 failures, 0 errors, 0 skipped, 119 classes**, Gradle exit 0
(~173 s). The earlier Phase 13 `eb378c5` baseline was 579 tests / 113 classes (~161 s) and is retained under
`evidence/phase13-eb378c5-product-suite/`. This runner does not add Robolectric or modify `app/build.gradle`; it
only writes `local.properties` in the temporary copy.

If you want to initialise `local.properties` manually in a throw-away extraction:
`sdk.dir=C\:\\Users\\junca\\AppData\\Local\\Android\\Sdk` (gitignored; never commit it).

## 4. Optional 2-hour real-time device test (NOT run in this evaluation)

The environment only exposed a shared `emulator-5556` used by other sessions, so no instrumentation/device test was
started. On a **dedicated** device or exclusive emulator, reuse the existing product real-time test
`dev.muse.plus.EmbodiedBodyDeviceTest#thirtyMinuteEmbodiedRealtimeTrial`, which accepts a minutes argument:

```powershell
# After an exclusive, dedicated device/emulator is attached and the debug/test APKs are built:
.\gradlew.bat :app:connectedDebugAndroidTest `
  -Pandroid.testInstrumentationRunnerArguments.class=dev.muse.plus.EmbodiedBodyDeviceTest#thirtyMinuteEmbodiedRealtimeTrial `
  -Pandroid.testInstrumentationRunnerArguments.engawaEmbodiedTrial=true `
  -Pandroid.testInstrumentationRunnerArguments.engawaEmbodiedMinutes=120
```

Check the actual instrumentation argument names in `EmbodiedBodyDeviceTest` at the target ref before running; the
test writes per-minute PSS/heap/metrics to `Download/engawa-phase7/embodied_*.txt` and requires real WebP assets.
Record separately: device model/build, APK SHA-256, start/end battery, thermal status/time series, PSS/Java/native/
graphics, CPU, FPS/jank, recovery after stop/clear, and any test output. Do not claim device thermal/battery/RAM
values from the JVM/Robolectric evidence in this branch.

## 5. Future approved small real-API evaluation (NOT run; explicit approval required)

Reuse `engawa/app/src/test/java/dev/muse/plus/DeepSeekApiEvaluationPhase12Test.java` and
`engawa/API_EVALUATION_PROTOCOL.md`; the full procedure is in `API_ROUTE_REPORT.md` §5. Summary:

1. Get explicit user approval; record date, approver, max calls 12, cap (default `$0.25 USD`).
2. Set `ENGAWA_DEEPSEEK_EVAL_APPROVED=1`, `ENGAWA_DEEPSEEK_API_KEY=<session-only secret>`, and optionally
   `ENGAWA_DEEPSEEK_EVAL_COST_CAP_USD=0.25` in the environment; never commit/log the key.
3. Run the mock check first (always safe), then the approval-gated real test; stop on cap/error/privacy concern.
   The harness aborts before a call if worst-case peak cost would exceed the cap (max 12 calls, fixed synthetic
   10-turn set). Never use real user data or Astra sealed data.
4. Report provider-reported tokens/cache hits, estimated USD/JPY, latency, spoken turns, aspect pass counts, guard
   repair and adaptation separately from mock/estimate numbers.

Default `ENGAWA_DEEPSEEK_EVAL_APPROVED` unset → test writes `SKIPPED`/`paidCalls=0`; no network.

## 6. Attach a future Stage 9 / personality variant

1. Edit only the throw-away test class source in this research directory:
   `evaluation/java/dev/muse/plus/RuntimeReplayTest.java`.
2. Add a new `ReplayHooks` implementation (unique `name()`, Stage 9 model decision through
   `Stage9ModelContract.decide(...)`, optional guard/spontaneous policy). Keep `fixtures/scenarios.json` unchanged.
3. Add it to the `ReplayHooks[]` array; re-run §2.
4. Compare `REPLAY_METRICS.csv` / `REPLAY_TRACE.json` rows across `variant` values. A Stage 9 candidate that is not
   bundled, registered, license-cleared, versioned and SHA-256 pinned must still fail closed to the existing path;
   do not bypass `Stage9ModelContract`.

## 7. How to update the two confirmed-defect probes after product fixes

- RR-01 (MEM-02): in `FaultInjectionTest#forcedProcessKillBeforeAsyncEpisodicEraseDoesNotReviveMemory`, change the
  characterization `assertFalse(... desired)` to `assertTrue(... desired)` and keep the no-PII assertion. Row MEM-02
  must become PASS.
- RR-02 (MEM-03): in `FaultInjectionTest#staleOverlaySaveAfterDeleteAllDoesNotResurrectNarrativeState`, replace the
  "resurrected" assertions with `assertTrue("... must stay empty", desired)` (and keep checking no work/bond/
  predictions keys). Row MEM-03 must become PASS.
- Update `FAILURE_CASES.json`, `FAULT_INJECTION_RESULTS.csv` (fresh run), `RUNTIME_RELIABILITY_REPORT.md`,
  `PROGRESS.md`, `RESEARCH_STATE.json`; commit/push on the research branch.

## 8. Expected file map

```text
research/runtime-reliability-replay/
  RUNTIME_RELIABILITY_REPORT.md
  FAULT_INJECTION_RESULTS.csv
  E2E_REGRESSION_REPORT.md
  API_ROUTE_REPORT.md
  FAILURE_CASES.json
  INTEGRATION_HANDOFF.md
  REPRODUCE.md
  PROGRESS.md
  RESEARCH_STATE.json
  fixtures/
    README.md
    scenarios.json
  runner/
    run_replay_suite.py
    run_product_suite.py
  evaluation/java/dev/muse/plus/
    RuntimeReplayTest.java
    LongRunStressTest.java
    ApiRouteEvalTest.java
    FaultInjectionTest.java
  evidence/
    replay/...                    # Phase 14 final
    product-suite/...             # Phase 14 final
    phase13-eb378c5-replay/...    # earlier Phase 13 baseline archive
    phase13-eb378c5-product-suite/...
```

## 9. Verification checklist

- [x] Clean-archive product suite 623/623 at Phase 14 `9b9745e` (Phase 13 `eb378c5` baseline 579/579 retained).
- [x] Evaluation suite 28/28 JUnit tests at Phase 14 `9b9745e`; 25 fault probes = 23 PASS + 2 FAIL.
- [x] 0 paid API calls / 0 external network calls / no API key.
- [x] No product files, `main`, integration branches or other worktrees modified.
- [x] Synthetic fixtures only; no Astra sealed data; no GPU.
- [ ] 2 h real-time device test — not run (shared emulator only; dedicated device needed).
- [ ] Real ML Kit OCR / SenseVoice / AudioPlaybackCapture / WebP rendering / thermal-battery-RAM — device validation pending.
