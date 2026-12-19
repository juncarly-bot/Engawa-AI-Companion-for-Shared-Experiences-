# Reproduce the Phase 15 Privacy & Persistence Fix

All commands are for Windows PowerShell 5.1 from a checkout of `fix/phase14-privacy-persistence` (base `integration/phase14-unified-companion` @ `9b9745e`). The product Gradle build is offline; `engawa/local.properties` is needed with the local Android SDK (it is gitignored):

```powershell
Set-Content -Path engawa\local.properties -Value 'sdk.dir=C\:\\Users\\junca\\AppData\\Local\\Android\\Sdk' -Encoding ASCII
```

No paid API calls, GPU training, personal data or changes to `main`/research branches are needed. Product sources are only under `engawa/`; the read-only references are `research/continuous-independent-audit` @ `505e3eb`, `research/runtime-reliability-replay` @ `23bd0be`, and `research/personality-shared-memory-lab` @ `83cbfe0`.

## 1. Product JVM tests, benchmark, lint and builds

Run from the `engawa/` directory:

```powershell
cmd /c "gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest :app:lintDebug :app:assembleDebug :app:assembleDebugAndroidTest :app:compileReleaseJavaWithJavac"
```

Expected results:

- `:app:testDebugUnitTest`: **123 classes / 645 tests / 0 failures / 0 errors / 0 skipped** (623 pre-existing preserved + 22 new).
- `lintDebug`: **0 errors / 40 warnings**.
- `assembleDebug`, `assembleDebugAndroidTest`, `compileReleaseJavaWithJavac`: all successful.
- The synthetic sanitizer benchmark is written to `engawa/app/build/phase15/privacy_benchmark.json` by `PrivacySanitizerTest#detectionFalsePositiveAndLatencyMetrics`. Expected: 46/46 positives detected, 0/28 false positives, latency reported on the host JVM.
- Feature flags/defaults remain: `LEGACY` default, `DISTILLED` disabled/not selectable, SHADOW debug-only/network-free.

Focused test reruns:

```powershell
cmd /c "gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest --tests dev.engawa.policy.PrivacySanitizerTest --tests dev.muse.plus.Phase15PrivacyIntegrationTest --tests dev.muse.plus.Phase15ApiReliabilityContractTest --tests dev.muse.plus.AppWipeTest --tests dev.muse.plus.ShadowEvaluationLogTest --tests dev.muse.plus.Phase14LongRunTest"
```

## 2. Independent audit privacy probes (read-only originals + throw-away adapted copy)

Use a worktree/checkout of `research/continuous-independent-audit` @ `505e3eb` as `<audit>`. The runner extracts `engawa/` from a git ref into a temporary directory and never modifies product/research sources.

### 2a. Stock probes (characterization of pre-fix defects)

```powershell
# Pre-fix baseline: 4/4 pass because assertions describe the old residual behavior.
python -B -X utf8 <audit>\probes\run_privacy_probes.py `
  --repo "<product-worktree>" --ref pre=9b9745e `
  --out "<out-dir>\pre" --require pre=pass

# Post-fix: 4/4 fail because the old residual behavior is gone (expected).
python -B -X utf8 <audit>\probes\run_privacy_probes.py `
  --repo "<product-worktree>" --ref post=e6c5a8d `
  --out "<out-dir>\stock-post" --require post=fail
```

### 2b. Adapted desired-behavior probes (12 tests)

Copy the audit `probes/` directory to a temp location, replace its `AuditPrivacyProbeTest.java` with the Phase 15 adapted probe checked into `engawa/tools/phase15/AuditPrivacyProbeTest.java`, then run:

```powershell
$adapted = "C:\Users\junca\AppData\Local\Temp\opencode\phase15-audit-adapted"
Copy-Item -Recurse -Force <audit>\probes $adapted
Copy-Item -Force "engawa\tools\phase15\AuditPrivacyProbeTest.java" "$adapted\AuditPrivacyProbeTest.java"
python -B -X utf8 "$adapted\run_privacy_probes.py" `
  --repo "<product-worktree>" --ref fix=e6c5a8d `
  --out "<out-dir>\adapted" --require fix=pass
```

Expected: **12 tests, 0 failures, 0 errors** covering structured PII/full-width detection, wildcard package blocking, automatic PII rejection, delete-all/work-delete kill+restart, DB-write/erase failure fail-closed, startup recovery, double delete/reconciliation, stale narrative save/screen-off/onDestroy, `prepareForWipe`, narrative consent withdrawal, overlay consent withdrawal, and import sanitization for all source labels.

## 3. Runtime reliability & replay evaluation (adapted MEM-02/MEM-03 flip)

Copy the runtime research evaluation into a temp directory (the research branch stays read-only):

```powershell
$runtime = "C:\Users\junca\AppData\Local\Temp\opencode\phase15-runtime"
New-Item -ItemType Directory -Force $runtime | Out-Null
Copy-Item -Recurse -Force <runtime-worktree>\research\runtime-reliability-replay\runner "$runtime\runner"
Copy-Item -Recurse -Force <runtime-worktree>\research\runtime-reliability-replay\evaluation "$runtime\evaluation"
Copy-Item -Recurse -Force <runtime-worktree>\research\runtime-reliability-replay\fixtures "$runtime\fixtures"
python -X utf8 "engawa\tools\phase15\apply_runtime_flip.py" "$runtime\evaluation\java\dev\muse\plus\FaultInjectionTest.java"
python -B -X utf8 "$runtime\runner\run_replay_suite.py" `
  --repo "<product-worktree>" --ref e6c5a8d `
  --out "<out-dir>\runtime-adapted" --timeout 1800
```

`apply_runtime_flip.py` only flips the two Phase 14 characterization assertions (`assertFalse(desired)` → `assertTrue(desired)` and removes the resurrected-state assertions) in the throw-away copy. Expected from `<out-dir>\runtime-adapted`:

- 28/28 JUnit tests pass (RuntimeReplayTest 1, LongRunStressTest 1, ApiRouteEvalTest 1, FaultInjectionTest 25).
- `replay\FAULT_INJECTION_RESULTS.json`: `total=25, pass=25, fail=0, desired_behavior_pass_rate=1.0`; `MEM-02` and `MEM-03` PASS.
- `replay\LONGRUN_RESULTS.json`: 24h virtual (`events=17280, safety_violations=0`) and 72h virtual (`events=51840, safety_violations=0, stop_resume_cycles=11`) pass.
- `replay\API_ROUTE_RESULTS.json` / loopback probes pass with 0 external/paid calls.

## 4. Dedicated emulator process-kill/restart test (PS-02 / RR-01)

Use a **dedicated** emulator only (never the shared `emulator-5556`). Phase 15 used AVD `MuseCI10` on port `5582`:

```powershell
$adb = "C:\Users\junca\AppData\Local\Android\Sdk\platform-tools\adb.exe"
$emu = "C:\Users\junca\AppData\Local\Android\Sdk\emulator\emulator.exe"
Start-Process $emu -ArgumentList @("-avd","MuseCI10","-port","5582","-no-window","-no-audio","-no-boot-anim","-gpu","swiftshader_indirect","-no-snapshot-save") -WindowStyle Hidden
& $adb -s emulator-5582 wait-for-device
& $adb -s emulator-5582 install -r -t engawa\app\build\outputs\apk\debug\app-debug.apk
& $adb -s emulator-5582 install -r -t engawa\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
& $adb -s emulator-5582 shell pm clear dev.muse.plus

# Phase 1: seeds episodic memory, blocks the worker, Store.clearAll(), then Runtime.halt(0).
# Expected: INSTRUMENTATION_RESULT shortMsg=Process crashed; pidof dev.muse.plus is empty.
& $adb -s emulator-5582 shell am instrument -w -e phase15Kill 1 -e class "dev.muse.plus.Phase15DeletionRestartDeviceTest#phase1_deleteAllThenAbruptProcessKill" dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner

# Phase 2: new process; startup recovery must erase the episodic DB before ready.
# Expected: OK (1 test).
& $adb -s emulator-5582 shell am instrument -w -e phase15Kill 1 -e class "dev.muse.plus.Phase15DeletionRestartDeviceTest#phase2_restartRecoveryLeavesNoRecallableMemory" dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner
```

Without `-e phase15Kill 1` both device tests are skipped via JUnit `Assume`, so ordinary instrumentation runs are unaffected. Existing Phase 14 device checks can be rerun with `-e class dev.muse.plus.Phase14DeviceTest` (Phase 15 measured 3/3 OK). Stop the dedicated emulator afterwards with `adb -s emulator-5582 emu kill`.

## 5. Review checklist

1. Confirm `git diff 9b9745e..HEAD -- engawa/app/src/main` only contains Phase 15 product changes; research branches are unchanged; `main` is untouched.
2. Confirm `PRIVACY_HARDENING_REPORT.md`, `PERSISTENCE_RECOVERY_REPORT.md`, `PRIVACY_REGRESSION_MATRIX.csv`, `PHASE15_MEMORY_DELETION_CONTRACT.md`, `FAILURE_CASES_AFTER_FIX.json`, `PROGRESS.md`, `RESEARCH_STATE.json` and `engawa/tools/phase15/` are present.
3. Confirm 0 new external dependencies, 0 paid API calls, no new normal-user setting, `LEGACY` default and `DISTILLED` unreachable.
4. Residual risks/spec changes are listed in `PRIVACY_HARDENING_REPORT.md` §5 and `PERSISTENCE_RECOVERY_REPORT.md` §8 (current chat `user_input` warning UI, per-locale phone formats, stable work_key schema v6, future derived-data deletion contract, RR-03 bridge prefix/budget integration gate before DISTILLED network enablement).
