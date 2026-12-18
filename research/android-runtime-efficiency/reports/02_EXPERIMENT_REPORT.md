# 02 Experiment Report — Runtime Efficiency & Reliability Replay (Virtual Time) + JVM Proxy

- **Evidence classes in this report** (strictly separated):
  - `simulated`: deterministic virtual-time replay of the Phase 9 control flow with an analytical cost model. **Not a device measurement.**
  - `jvm_proxy`: desktop OpenJDK 17 microbenchmarks of the standalone candidate logic. **Not ART/device.**
  - `emulator_reference`: values quoted from the existing Phase 7/8/9 reports (Android 15 x86_64 emulator).
  - `device_measured`: **none** (Motorola edge 40 not connected).
  - `estimate`: analytical rates derived from source constants (flagged as such).
- **Baseline:** `feature/phase9-cognition` @ `19bef46`.
- **No paid API, no device/emulator launch, no Gradle build** (a shared emulator `emulator-5556` and another worker's long-running Java/Gradle process were active; left untouched to avoid contention).

## 1. Method

### 1.1 Virtual-time replay (`simulator/`)

- 100 ms tick loop; handler delays below a tick are rounded up. Cadence-sensitive loops (mascot draws, expression ticks, poll, 250 ms audio blocks, VAD windows, YAMNet inference) are scheduled on a millisecond clock so 38/72/84/160/750 ms periods are represented accurately.
- Deterministic RNG seeded from profile name + seed (5-seed sensitivity run: seeds 20261219 + 7919·k).
- The baseline reproduces documented Phase 9 behaviour including the **sticky `salientAudio`** (F1), `turboDelay()` mutating state on reschedule-only wakes (F2), trailing debounce (F3), fixed 15 s `scheduleReplay` fallback for reading/study/auto, engine close on pause, 750 ms poll, 72/38 ms mascot draws, 160/120/400 ms expression ticks, 2 notifications per capture, 4 audio blocks/s with 7.8125 VAD windows each and per-inference 62.4 KB clone.
- Cost model constants/provenance: `simulator/cost_model.py` (source-derived constants vs modelling assumptions are labelled inline). Key assumptions:
  - device frame 1080×2400 (Motorola edge 40 display assumption); 1280-edge scaled frame 576×1280.
  - JPEG q72 ≈ 120 KB → Base64 ≈ 160 KB per included image.
  - one "tree scan" = 600-node `treeText()` BFS; "light scan" = window/root enumeration (`stillOn`/`target`).
  - `proxy_index` = weighted sum of counters with arbitrary relative weights (`cost_model.PROXY_WEIGHTS`), **not joules or mW**. Raw counters are always reported alongside.

### 1.2 Bundles

| Bundle | Patch | What changes |
|---|---|---|
| `baseline` | — | Phase 9 behaviour |
| `A_a11y_turbo` | 01 | 250 ms accessibility event coalescing; leading-edge debounce; pure `AdaptiveTurbo.preview` (commit once per capture); `salientAudio` cleared after v3 evaluation |
| `B_render` | 02 | mascot dirty-update + idle backoff (84 ms, 160 ms after 10 s static, action 38 ms); expression tick to 300 ms idle with blink timing; notification dedupe/1 s throttle |
| `C_thermal_ocr` | 03 | `RuntimeBudget` tiers/hysteresis; render caps per tier; YAMNet stride 2.0/2.5 s/off; ASR all/priority/off; OCR static reuse (4-streak / 60 s, invalidated on change) |
| `D_audio_lifecycle` | 05 | block pool (no per-block alloc), YAMNet double-buffer, PlaybackWords float scratch, VAD silence bypass, engine retention 300 s TTL, 3 s poll + event kick, `playbackSafe` 1 s cache, recover 20 s, event resume |
| `ALL` | 01–05 (+04 buffer reuse in bitmap model) | all of the above; bitmap bytes/capture 12.72 MiB → 0 (reused buffers) |

Patch 04 (screen buffer reuse) is included in `ALL` bitmap accounting (candidate captures allocate 0 transient bitmap bytes; JPEG/Base64 still counted). Bundles `A`–`D` individually do not model patch 04.

### 1.3 Scenarios (`simulator/runtime_replay.py:build_scenario`)

| Profile | Description (synthetic, not recorded data) |
|---|---|
| `game` | screen on, 45 s outcome events visible 2.5 s, speech bursts 8 s/60 s, HUD a11y storms 8/s for 3.5 s every 18 s (0.6/s otherwise), 25 % motion |
| `video` | subtitles 28 s/40 s cycle, cuts, 90 s important reveals visible 3 s, sparse fullscreen a11y (0.3/s + brief 5/s skip bursts), audio busy 90 % |
| `study` | static reading, page turn every 30 s, 60 s swipe bursts, audio busy 15 % |
| `idle` | screen on, no events, 1.6 % motion pulses |
| `thermal_ramp` | `game` + thermal NONE→LIGHT→MODERATE→SEVERE→CRITICAL→SEVERE→MODERATE→LIGHT→NONE over 60 min |
| `mixed_8h` | 8 h: screen off 12 min/hour, app switches to a second permitted app/home every hour, excluded app (bank) intervals, two thermal episodes (hour 2 incl. CRITICAL, hour 6), battery 70→18 % with power-save ≤20 %, observe permission revoke, RECORD_AUDIO revoke, process death 30 s + user reopen, 4 rotations, cloud-vision image eligibility |

### 1.4 Reproduce

```powershell
cd research/android-runtime-efficiency
python -m unittest discover -s simulator -p "test_*.py"
python simulator/run_experiments.py          # ~90 s, writes results/
```

Raw results: `results/replay_results.json`, `results/replay_results.csv`, `results/summary_table.md`.

---

## 2. Results

### 2.1 30 / 60 / 120 minute matrix and 8 h (simulated)

Selected rows; full tables in `results/summary_table.md`. Numbers are simulated counts, not device measurements.

#### 30 min

| Scenario | Bundle | captures | OCR | a11y sched | draws | wakeups | YAMNet | ASR | engine loads | alloc MB | important det. | proxy vs base |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| game | baseline | 679 | 679 | 3,698 | 29,099 | 26,775 | 1,144 | 120 | 1 | 8,780 | 21/40 | 100.0 % |
| game | ALL | 1,192 | 1,192 | 1,904 | 26,157 | 18,636 | 1,144 | 120 | 1 | 0.0 | 40/40 | **86.3 %** |
| video | baseline | 1,053 | 1,053 | 3,531 | 27,082 | 28,002 | 1,708 | 630 | 1 | 13,639 | 13/20 | 100.0 % |
| video | ALL | 1,364 | 612 | 719 | 23,754 | 18,449 | 1,703 | 630 | 1 | 0.0 | 20/20 | **63.2 %** |
| study | baseline | 334 | 334 | 9,882 | 25,887 | 31,710 | 260 | 0 | 1 | 4,320 | — | 100.0 % |
| study | ALL | 400 | 114 | 1,026 | 18,862 | 15,957 | 260 | 0 | 1 | 0.0 | — | **33.7 %** |
| idle | baseline | 92 | 92 | 0 | 25,349 | 21,243 | 36 | 0 | 1 | 1,228 | — | 100.0 % |
| idle | ALL | 92 | 30 | 0 | 13,856 | 14,103 | 36 | 0 | 1 | 0.0 | — | **23.4 %** |

#### 120 min

| Scenario | Bundle | captures | OCR | a11y sched | draws | wakeups | YAMNet | ASR | alloc MB | important det. | proxy |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| game | baseline | 2,771 | 2,771 | 14,699 | 116,418 | 107,085 | 4,601 | 480 | 35,823 | 80/160 | 100.0 % |
| game | ALL | 4,761 | 4,761 | 7,524 | 104,643 | 74,488 | 4,601 | 480 | 0.0 | 160/160 | **85.5 %** |
| video | baseline | 4,156 | 4,156 | 14,235 | 108,329 | 112,065 | 6,834 | 2,520 | 53,840 | 52/80 | 100.0 % |
| video | ALL | 5,417 | 2,442 | 2,989 | 95,011 | 73,877 | 6,809 | 2,520 | 0.0 | 80/80 | **63.4 %** |
| study | baseline | 1,339 | 1,339 | 39,562 | 103,539 | 126,831 | 1,030 | 0 | 17,319 | — | 100.0 % |
| study | ALL | 1,605 | 466 | 4,175 | 75,412 | 63,867 | 1,030 | 0 | 0.0 | — | **33.8 %** |
| idle | baseline | 362 | 362 | 0 | 101,394 | 84,981 | 144 | 0 | 4,835 | — | 100.0 % |
| idle | ALL | 362 | 120 | 0 | 55,424 | 56,421 | 144 | 0 | 0.0 | — | **23.4 %** |

#### 8 h (480 min) — endurance / lifecycle

| Scenario | Bundle | captures | OCR | draws | wakeups | tree scans | VAD windows | YAMNet | ASR | thermal ASR drops | engine loads | alloc MB | important det. | proxy |
|---|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| mixed_8h | baseline | 7,328 | 7,328 | 328,165 | 360,574 | 233,868 | 684,375 | 11,750 | 3,062 | 0 | 19 | 95,114 | 105/213 | 100.0 % |
| mixed_8h | ALL | 9,787 | 5,854 | 246,818 | 214,571 | 19,574 | 414,734 | 10,677 | 2,733 | 329 | 9 | 98.1 | 193/213 | **57.0 %** |
| game_8h | baseline | 11,055 | 11,055 | 465,659 | 428,287 | 311,258 | 900,000 | 18,428 | 1,920 | 0 | 1 | 142,924 | 313/640 | 100.0 % |
| game_8h | ALL | 19,030 | 19,030 | 418,559 | 297,959 | 38,060 | 831,617 | 18,428 | 1,920 | 0 | 1 | 0.0 | 640/640 | **85.5 %** |
| study_8h | baseline | 5,331 | 5,331 | 414,147 | 507,651 | 283,582 | 900,000 | 4,120 | 0 | 0 | 1 | 68,958 | — | 100.0 % |
| study_8h | ALL | 6,418 | 1,854 | 301,600 | 255,859 | 12,836 | 131,969 | 4,120 | 0 | 0 | 1 | 0.0 | — | **33.8 %** |

Notes:
- `mixed_8h` ALL: OCR -20.1 %, draws -24.8 %, wakeups -40.5 %, tree scans -91.6 %, VAD -39.4 %, YAMNet -9.1 %, ASR -10.7 %, engine loads -52.6 % (19→9), proxy -43.0 %, important events 105→193 of 213 (the remaining 20 are inside SEVERE/CRITICAL periods or excluded/permission intervals where observation is intentionally off).
- `mixed_8h` ALL still contains 643 JPEG/Base64 image preparations (≈98 MB Base64 estimate) because the cloud-vision consent was enabled in this scenario; patch 03/04 do not eliminate image uploads (only observation-time OCR reuse and buffer churn).
- `game` ALL keeps captures higher than baseline (+75.6 % at 30 min) because bundle A restores the intended 3 s/burst cadence and catches events baseline lost. The energy proxy still drops 13.7–14.5 % in game and 36.6–36.8 % in video, 66.2–66.3 % in study, 76.6 % in idle, because the other bundles remove more work than A adds.
- In `thermal_ramp_60m` (60 min): draws -55.2 %, YAMNet -49.2 %, ASR -55.8 %, proxy **-42.5 %**; detection 23/80 → 48/80. 134 phrases were dropped by the thermal priority gate (not counted as detected events; a quality trade-off to validate on device).

### 2.2 Seed sensitivity (30 min, 5 seeds; simulated)

| Scenario::bundle | important detection mean (min–max %) | captures mean | proxy mean |
|---|---|---|---:|
| game::baseline | 46.0 (40.0–52.5) | 694.0 | 387,621 |
| game::A_a11y_turbo | 100.0 (100–100) | 1,187.2 | 506,814 |
| game::ALL | 100.0 (100–100) | 1,187.2 | 330,459 |
| video::baseline | 65.0 (50.0–75.0) | 1,057.4 | 574,514 |
| video::A_a11y_turbo | 100.0 (100–100) | 1,350.2 | 641,458 |
| video::ALL | 100.0 (100–100) | 1,350.2 | 360,593 |
| thermal_ramp::baseline | 38.5 (30.0–45.0) | 551.0 | 352,661 |
| thermal_ramp::A_a11y_turbo | 87.0 (85.0–90.0) | 881.0 | 432,159 |
| thermal_ramp::ALL | 87.0 (85.0–90.0) | 881.0 | 251,748 |

Detection differences are driven by the leading-edge debounce (A) and are stable across seeds; the remaining thermal misses are the SEVERE/CRITICAL observation pause (baseline also pauses there).

### 2.3 JVM proxy microbenchmarks (desktop JVM, NOT device)

From `results/jvm_proxy_bench.txt` (OpenJDK 17.0.20.1, Windows x64):

| Case | Result |
|---|---|
| RuntimeBudget | 19.0 ns/step; trace `FULL,LIGHT,MODERATE,SEVERE,SEVERE,SEVERE,FULL` |
| EventCoalescer | 1,728,000 → 115,201 evaluations (-93.33 %), 11.7 ns/event |
| RenderCadence | 8 h 3 s-change profile: -13.75 % draws; 10 min pure idle: -54.32 %; thermal capsules 160/250/333/500 ms |
| AudioBlockPool | 7.45 ns/op (4 M cycles, 0 overflow) vs `new short[4000]` 112.91 ns/op; 8 h blocks 115,200 = 921.6 MB |
| OcrReuseGate | 5.98 ns/decision; 80 % skip on 1-in-5 change stream |
| VadSilenceGate | 5.27 ns/block; 80 % bypass in 90 %-silence stream; 25.6 M Silero windows skipped per 4 M blocks |
| EngineRetention | 19 sessions → 10 loads, 9 reuses, 9 unloads |
| PermitCheck | 13,371 ns/call baseline → 5,279 regex-cached → 50 ns memoized (~266x) |

Absolute timings are desktop proxies and vary between runs; the state-machine traces and relative ratios are the intended evidence.

### 2.4 Patch series verification (not a Gradle/AGP build)

- `results/patches_apply_check.txt`: patches 01→05 apply with `git apply --check` and `git apply` in order on a fresh detached worktree at `19bef46` (exit 0 each).
- `results/patch_verification.txt`: cumulative diff 11 files, +616/−89; `javac --release 17` (Android 35 `android.jar` + cached dependency jars + generated `R`/`BuildConfig` stub) compiles **140 main sources, exit 0**, and **85 test sources, exit 0**.
- Selected pure-JVM tests on the patched classes: `AdaptiveTurboIntervalTest` (8), `SileroVadGateTest`, `AudioFanoutTest`, `ScreenChangeAnalyzerTest` → **26 tests OK**.
- **Not run:** full Gradle `:app:testDebugUnitTest`, `lintDebug`, APK build, Android emulator instrumentation — skipped intentionally to avoid Gradle/emulator contention with other workers. The javac check uses a stub `R` and does not validate resources, Kotlin/AGP tasks or lint.

---

## 3. Failure / trade-off analysis (summary; details in `05_FAILURE_ANALYSIS.md`)

1. **A alone increases simulated energy proxy** (+31 % game 30 min, +12.7 % video, +17.1 % thermal) because it restores accurate observation frequency (captures +30–76 %). Detection improved from 46 %→100 % (game), 65 %→100 % (video), 38.5 %→87 % (thermal). Thus A is not adopted alone; it is the correctness fix that makes other savings valid.
2. **Thermal ASR gating drops non-priority phrases** (134 in 60 min thermal ramp; 329 in 8 h mixed). This may be acceptable for energy but is a functional quality change requiring real-device evaluation against user expectations.
3. **OCR static reuse** saves 65.9 % OCR calls in study/idle but could miss subtle text changes below the dHash/grid thresholds; bounded by 4 frames / 60 s. Needs device calibration.
4. **Bitmap downsample path change** (`Canvas.drawBitmap` bilinear vs `createScaledBitmap(..., true)`) may alter dHash bits and screen-change classifications; must be validated against the existing `ScreenChangeAnalyzerTest` thresholds and real devicedata before adoption.
5. **Sensor reads rise in ALL** in game/thermal (baseline 4,115 → 7,708 in game 30 min) because A adds observations and each observe wake calls `turboSignals` (battery/thermal reads). Caching those reads (1–5 s) is identified as a follow-up, not done in this series.
6. No real device measurement exists for CPU/PSS/battery/thermal/fps; no battery%/temperature claims are made.

---

## 4. Adoption candidates / not adopted

- **Adopt for Android porting + device validation (candidate):** 01 (a11y coalescing + lead-edge + turbo purity + salientAudio reset), 02 (render dirty/backoff + notification dedupe), 03 (RuntimeBudget thermal shedding + OCR reuse), 04 (buffer reuse), 05 (audio pool/engine retention/VAD gate/gate cache/polling). Recommended order: 01 → 02 → 03 → 04 → 05 with device A/B after each.
- **Do not adopt as-is / rejected:** 60 fps continuous rendering; lowering active-action cadence below 38 ms (increases draws); full stop of YAMNet/VAD in LIGHT tier; removing `recover` safety poll entirely; SQLite schema/VACUUM changes; enabling `MemoryArchive` wiring as part of this theme (feature work, not efficiency).

## 5. Remaining unverified items

- Real-device Motorola edge 40 (Android 14+) battery drain, thermal rise, CPU time, PSS/GPU memory, actual fps/jank, OCR/VAD/ASR latency, AudioPlaybackCapture/DRM/FLAG_SECURE behaviour, AEC, vendor background limits.
- ART/JIT/GC behaviour of the buffer reuse and pool changes.
- Actual `dumpsys` values (tools provided in `tools/adb_measure.*`, checklist in `reports/04_DEVICE_TEST_CHECKLIST.md`).
