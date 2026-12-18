# PROGRESS — Android Runtime Efficiency & Reliability

- **Branch:** `research/android-runtime-efficiency`
- **Worktree:** `../Engawa-android-runtime-efficiency`
- **Baseline:** `feature/phase9-cognition` @ `19bef4615dfadc61d0ce61494bfcbe2c0b885066` (`19bef46`)
- **References:** Stage 5 `6246f84`, Stage 6 `4ce1af3` (read-only), Issue #20 (PC Companion Bridge deferred / out of scope), Stage 4 `c40e1ae`, Stage 3 `4d00f9d`, Stage 2 `33580f3`, Stage 1 `b88d60d`
- **Phase 10 / Stage 7:** no remote branch/commit exists on origin (local `research/multimodal-stage7` == `4ce1af3`). Not available; other workers' worktrees untouched.
- **Constraints honored:** no edits to `main`, `engawa/` app source, existing research branches or other workers' files. No Android integration (patches unapplied). No paid API, no on-device LLM, no VOICEVOX, no PC bridge, no Astra sealed data, no PII/secrets/raw media. No Gradle or emulator started (shared `emulator-5556` and another worker's long-running Java/Gradle process observed and left untouched).

## Final status

| Step | State | Artifact |
|---|---|---|
| Baseline / reference audit | done | this file, `RESEARCH_STATE.json` |
| Static analysis of Phase 9 runtime paths | done | `reports/01_STATIC_ANALYSIS.md` (F1–F12) |
| Virtual-time replay simulator | done | `simulator/` (16 unit tests OK) |
| 30/60/120 min + 8 h replay matrix (6 bundles, 5-seed sensitivity) | done | `results/replay_results.json`, `.csv`, `summary_table.md` |
| Standalone Java prototype + JVM proxy microbenchmarks | done | `prototype-java/`, `results/jvm_proxy_bench.txt` |
| Unapplied porting patches 01–05 | done | `patches/*.patch` |
| Patch apply + javac main/test + selected JUnit tests | done | `results/patches_apply_check.txt`, `results/patch_verification.txt` |
| ADB measurement scripts | done | `tools/adb_measure.sh`, `tools/adb_measure.ps1` (bash `-n` OK; PS no-device path verified) |
| Real-device checklist | done (procedure only, not executed) | `reports/04_DEVICE_TEST_CHECKLIST.md` |
| Experiment report, porting guide, failure analysis, README | done | `reports/02_*`, `03_*`, `05_*`, `README.md` |
| SHA256SUMS | done | `SHA256SUMS` |
| Commit & push branch, remote hash check | done | see final report |

## Key findings (abbreviated)

- F1 (critical): v3 autonomous `evaluate()` never clears `salientAudio`; `turboDelay()` then keeps AdaptiveTurbo in the 1.2 s burst until the scene resets. Existing Phase 9 soak/device tests bypass the MuseOverlay loop (and AdaptiveTurboDeviceTest uses `mode=mock` → legacy path), so it was untested.
- F2/F3: every accessibility event calls `schedule()` (callback re-post; regex/HashSet check; reschedule-only wakes mutate AdaptiveTurbo state and read battery/thermal), and trailing debounce starves captures during event bursts (sim detection 46 % game / 65 % video / 38.5 % thermal baseline; 100 / 100 / 87 % after lead-edge + turbo purity).
- F4/F5/F6: 8 KB audio block allocated every 250 ms; VAD runs 31.25 windows/s even in digital silence; pause closes YAMNet/SenseVoice/VAD and reloads on every screen-on; `playbackSafe()` does a 600-node tree walk ~9–10 times/s on the audio path.
- F7/F8/F9: mascot self-draws forever at 72/38 ms and ignores thermal; thermal shedding only slows observation (YAMNet/ASR/render keep full rate); each capture allocates ~12.72 MiB of transient bitmaps (full-res ARGB copy + 4 scaled bitmaps) and OCR runs even on unchanged screens.
- F10/F11/F12: screen-on resume via 10 s recover poll; notification updates 2/capture; SQLite/log bounded (300 rows, 13 months); `Store.memoryArchive()` is not wired into any runtime path.

## Results summary (evidence: `simulated` unless noted)

- 30 min baseline → ALL (`proxy_index` relative to baseline; arbitrary weighted counters, NOT mJ):
  - game: 100 % → 86.3 % (detection 21/40 → 40/40; captures 679 → 1,192)
  - video: 100 % → 63.2 % (13/20 → 20/20)
  - study: 100 % → 33.7 % (OCR 334 → 114)
  - idle: 100 % → 23.4 % (draws 25,349 → 13,856)
- 120 min ALL: game 85.5 %, video 63.4 %, study 33.8 %, idle 23.4 %.
- 8 h `mixed_8h` ALL vs baseline: proxy -43.0 %, detection 105/213 → 193/213, OCR -20.1 %, draws -24.8 %, tree scans -91.6 %, engine loads 19 → 9, transient alloc 95.1 GB → 0.098 GB (remaining = 643 cloud-image JPEG/Base64 estimates ≈ 98 MB).
- `thermal_ramp_60m` ALL: proxy 57.5 %, draws -55.2 %, YAMNet -49.2 %, ASR -55.8 % (134 non-priority phrases dropped — quality trade-off), detection 23/80 → 48/80.
- A alone raises proxy (game +31 %) while fixing detection; not adopted alone. `ALL` combines A with B/C/D/04.
- JVM proxy (`jvm_proxy`, desktop OpenJDK 17): event coalescing -93.33 %, idle draw -54.32 %, audio pool 7.45 vs 112.9 ns/op, permit memoization ~266x.
- Patch verification: 5 patches apply cleanly to `19bef46`; `javac` main 140 sources + test 85 sources exit 0; 26 selected pure-JVM tests OK. **Gradle/lint/APK/emulator instrumentation/real device NOT run.**

## Real-device status

- Motorola edge 40 (Android 14+) **not connected**. Battery, thermal, CPU, real PSS/fps, OCR/VAD/ASR latency are **not measured** here and must not be reported as measured. Procedure and read-only ADB tooling are saved; all checklist items are open.

## Log

- 2026-12-19: Created worktree + branch from `origin/feature/phase9-cognition` (`19bef46`). Checked repo (main `99254f9`), issue #20 (PC bridge deferred), Stage 5/6 heads, no Phase 10 / Stage 7 on origin. No remote branch `research/android-runtime-efficiency` existed.
- 2026-12-19: Static audit of Phase 9 runtime (`MuseOverlay`, `ScreenAccess`, `AdaptiveTurbo`, `Cognition`, `PlaybackService`, `SileroVadGate`, `PhraseBuffer`, `AudioFanout`, `PlaybackWords`, `YamNet`, `WebpMascot`, `MascotTrack`, `BodyPresence`, `ScreenChangeAnalyzer`, `Store`, `Rules`, `PlaybackGate`, `ContextEngine`, `AutonomyHost`, `Veranda`, `MainActivity`, manifest, existing tests/workflows/reports).
- 2026-12-19: Built simulator (`cost_model.py`, `policies.py`, `runtime_replay.py`, `run_experiments.py`, `test_simulator.py`); ran 30/60/120 min + 8 h matrix with 6 bundles and 5-seed detection sensitivity. Fixed a simulator bug where `firstChangeAt` was not reset at observe entry (baseline had appeared to wake 11/s instead of the source-faithful behavior).
- 2026-12-19: Built standalone Java prototype (`prototype-java/`) and ran JVM proxy microbenchmarks on OpenJDK 17 (saved to `results/jvm_proxy_bench.txt`).
- 2026-12-19: Authored 5 unapplied patches in a temporary scratch worktree, javac-checked after each; invalid intermediate designs rejected (30 fps continuous, single render cap, pool for async OCR bitmap, LIGHT audio stop, no safety poll). Detected and fixed RuntimeBudget screen-on hysteresis flaw (screen-off→on now resumes immediately); updated simulator, Java prototype, patch 03 and re-ran experiments.
- 2026-12-19: Verified fresh `git apply --check/--apply` of 01→05 on `19bef46`, `javac` main/test compile (stubs + cached jars), 26 selected JUnit tests OK; removed temp worktrees.
- 2026-12-19: Wrote ADB scripts (`adb_measure.sh` bash -n OK, `adb_measure.ps1` no-device path verified), reports 01–05, prototype README, research README; generated `SHA256SUMS`; committed and pushed `research/android-runtime-efficiency`; verified remote HEAD equals local HEAD (see final chat report).
