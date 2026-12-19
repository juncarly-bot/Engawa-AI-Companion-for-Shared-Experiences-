# Runtime Reliability & Replay Evaluation — Engawa (Phase 14)

- **Task:** Engawa — Runtime Reliability & Replay Evaluation
- **Branch / worktree:** `research/runtime-reliability-replay` (independent worktree; only `research/runtime-reliability-replay/` added)
- **Final target build:** `origin/integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14 unified integration)
- **Target note:** Phase 14 was published during this evaluation window (the initial reconnaissance found only the Phase 13 branch `eb378c5`). Final evaluation, evidence and reports target Phase 14 `9b9745e`. The earlier Phase 13 baseline run is retained under `evidence/phase13-eb378c5-*` for traceability.
- **Date:** 2026-12-20
- **Constraints:** product code, `main`, product integration branches and other research branches were not modified; no GPU; **0 paid API calls**; no external network calls; synthetic fixtures only; no Astra sealed data; shared `emulator-5556` was not touched.

## 1. Executive summary

| Evidence class | What was run | Result |
| --- | --- | --- |
| Product JVM suite (clean archive of `engawa` @ `9b9745e`) | `:app:testDebugUnitTest` | **623/623 tests pass, 0 failures/errors/skipped** (119 classes; Gradle 172.8 s) |
| Runtime evaluation suite (clean archive + evaluation tests) | 4 classes, Robolectric 4.14.1 SDK 35 offline | **28/28 JUnit tests pass** (83.8 s); 25 fault probes: **23 PASS / 2 FAIL** (92% desired-behavior pass rate) |
| E2E replay adapter | 6 scenario families × 2 hook variants = 12 runs | All 7 required stages + Phase 14 `stage8_signals` per event group; 32 body clips; 14 API plans; 0 network/API calls |
| API route / mock evaluation | loopback only + pure contract tests | Duplicate/retry/budget/cancel/offline/prefix/context checks pass; **0 paid calls** |
| 24 h virtual co-viewing stream | 17,280 events @ 5 s, CPU-only product classes | Bounded state, 0 safety violations, 0 queued/active after stop |
| 72 h virtual fault-stress stream | 51,840 events @ 5 s, 1,887 injected fault ticks | Bounded state, 0 safety violations, 0 queued/active after stop, 115 recovery samples |
| 2 h real-time test | **Not run** | Only shared `emulator-5556` was attached; no dedicated device/emulator available without interfering with other sessions |

**Confirmed high-severity reliability defects at Phase 14 `9b9745e`:**

1. **RR-01 / PS-02 (High) — Deleted episodic memory resurrects after process kill.** `Store.clearAll()` queues episodic erasure asynchronously on the `CompanionMemory` worker; if the process dies before the queued erase runs, restart migration does not purge stale episodic DB rows and deleted synthetic PII is recallable. Fault probe **MEM-02 = FAIL**.
2. **RR-02 / PS-03 (High) — Stale `MuseOverlay.saveNarrative` resurrects narrative state after delete-all.** The save callback has no `Store.clearEpoch()` guard; a queued/early screen-off/30 s/destroy save recreates `work:<key>`, `bond` and `predictions` after `Store.clearAll()`. Fault probe **MEM-03 = FAIL**.

The Phase 14 integration report itself also lists PS-01/PS-02/PS-03 as unfixed High residual risks; this evaluation independently re-confirmed PS-02 and PS-03 at `9b9745e`.

**Confirmed integration risk:**

3. **RR-03 (Medium) — `DeepSeekContextBridge` is not wired into the production DeepSeek path.** Its 208-character `STABLE_SYSTEM_PREFIX` differs from `Ai.java`'s `PersonalityPromptAssembler.chatSystem`-based prompt; direct wiring would split the prefix cache and could bypass `Ai.run` single-flight/`UsageBudget`/`ApiUsage` unless routed through `Ai`. Phase 14 adds sealed `HybridSpontaneousSpeechPolicy`, `EmbodiedReactionScheduler` and opt-in `ShadowEvaluationLog` helpers, but still does not call the bridge for network requests.

All other tested fault paths behaved as desired in JVM/Robolectric: network disconnect/reconnect, 20 s API timeout, HTTP 429/500, balance/402 and budget caps, late response cancellation, duplicate in-flight suppression, service stop/restart token invalidation, rapid app switching, screen off/on budget transitions, permission revocation, thermal/power-save gating with 60 s recovery hold, stale emotion decay, speech-recognition failure/clears, and consecutive unavailable screen-capture failures.

**No device-level claim is made** for thermal, battery, CPU, PSS/RAM, FPS, real ML Kit OCR, SenseVoice decode, MediaProjection/AudioPlaybackCapture, or real WebP rendering. Those remain device-validation items (see §8 and `REPRODUCE.md`).

## 2. Target, method and reuse

### 2.1 Target and clean-archive execution

The product repository is read-only during evaluation. `runner/run_replay_suite.py` and `runner/run_product_suite.py`:

1. resolve the target ref to a SHA (`9b9745e…`),
2. extract `engawa/` with `git archive` into a temporary directory,
3. write only the throw-away copy's `engawa/local.properties` and (for the replay runner) add a test-only Robolectric dependency/testOptions to the throw-away `app/build.gradle`,
4. copy the evaluation tests and `fixtures/*` into the throw-away test sources/resources,
5. run Gradle offline, parse JUnit XML, and save logs/results/artifacts under `evidence/`,
6. delete the temporary copy unless `--keep-work` is passed.

No product source, product Gradle file, branch or other worktree was changed. Committed final evidence is from clean runs at `9b9745e` (evaluation suite and product suite).

### 2.2 Reuse / new implementation / design-reference decisions

| Item | Decision | Notes |
| --- | --- | --- |
| Existing product JVM tests | **Direct reuse (executed)** | Full clean suite at `9b9745e`: 623/623, 119 classes. |
| Existing product classes (`Ai`, `PlaybackGate`, `RuntimeBudget`, `EmbodiedBody`, `ContextEngine`, `Stage8GateSignalState`, `WorldModelSession`, `MemoryArchive`, `NarrativeMemory`, `CompanionMemory`, `SpontaneousSpeechIntegration`, `SpontaneousSpeechGate`, `DeepSeekContextBridge`, etc.) | **Direct reuse (executed in-process)** | No product forks or modified copies. |
| `engawa/API_EVALUATION_PROTOCOL.md` (Phase 12) | **Direct reuse** | Approval gate, cost cap, fixed 10-turn set and mock-loopback methodology reused in `API_ROUTE_REPORT.md`. |
| Audit probes for PS-02/PS-03 (`research/continuous-independent-audit`, `505e3eb`) | **Distillation / adapted re-probe** | Same product failure mechanisms re-executed at Phase 14 inside `FaultInjectionTest` (MEM-02/MEM-03), recorded as fresh runtime evidence. |
| Existing E2E lab (`research/end-to-end-experience-lab`, `aab28ba`) | **Design reference + scenario taxonomy reuse** | Reused the six experience families and product-vs-simulated evidence distinction; did not run the frozen runner against new classes because it predates Phase 13/14 and targets older class layout. New adapter is in `evaluation/java/.../RuntimeReplayTest.java`. |
| Android runtime-efficiency research (`research/android-runtime-efficiency`, `73e3a1c`) | **Design reference** | Reused its distinction between simulated/proxy/device evidence and its warning not to report host proxy numbers as device battery/thermal/RAM. No simulator or patch was copied into the product. |
| Phase 14 additions (`Stage8GateSignalState`, canonical 22-feature mapping, SHADOW numeric log, sealed hybrid/scheduler helpers) | **Evaluated as target; not changed** | Replay adapter feeds synthetic numeric scene/audio/ASR/VAD cues into product `Stage8GateSignalState` to exercise Phase 14 mapping; no Stage 8 CNN/HGB8 model is bundled or claimed. |
| Evaluation runner, replay adapter, fault matrix, API/route checks, long-run stress | **New implementation** | All under `research/runtime-reliability-replay/`; no new product dependency or model weight. |

### 2.3 Robolectric / licensing note

- Robolectric 4.14.1 is **MIT licensed** and is used only as a **test-only** dependency in the throw-away archive copy; it is not added to the product APK or the committed `engawa/app/build.gradle`.
- `android-all-instrumented-15-robolectric-12650502-i7` is resolved from the local offline Maven cache; no network download was used during the final runs.
- No new third-party runtime library, asset, model weight or GPU workload was introduced. Existing repo/third-party asset terms are unchanged.

## 3. Work 1 — Fault injection and recovery

The fault matrix is implemented in `evaluation/java/dev/muse/plus/FaultInjectionTest.java`. Every row is written to `FAULT_INJECTION_RESULTS.csv` and `evidence/replay/replay/FAULT_INJECTION_RESULTS.json`.

- Status `PASS` = desired robustness behavior observed.
- Status `FAIL` = undesired behavior observed (confirmed defect); the JUnit probe uses a characterization assertion to pin the current defect so the evaluation suite stays runnable. When the product is fixed, the characterization assertion must be flipped to the desired-behavior assertion and the row must become `PASS`.

### 3.1 Matrix summary (25 probes: 23 PASS, 2 FAIL)

| ID | Fault / scenario | Desired check | Status |
| --- | --- | --- | --- |
| NET-01 | Network disconnect + reconnect | Call fails while server down; next call succeeds; no stuck job | PASS |
| NET-02 | API timeout (20 s read timeout) | Fails near 20 s, surfaces connection error once, no automatic retry | PASS (≈20.0 s, hits=1) |
| NET-03 | HTTP 429 | Surfaced once, no retry; backoff 30 s → 60 s | PASS |
| NET-04 | HTTP 500 | Surfaced once, no retry; backoff advances | PASS |
| NET-05 | API balance exhaustion / budget | 402 maps to explicit balance message; zero/over-cap budget rejects before network; unreported tokens = UNREPORTED + null cost | PASS (0 outbound calls) |
| API-01 | Stale async response after cancel | No late success/failure callback; next call succeeds | PASS (0 late callbacks) |
| API-02 | Duplicate in-flight API call | Second call rejected locally with error; server hit count stays 1; next call works | PASS |
| API-03 | Offline / device-only modes | Reject before network; offline non-local endpoint rejected | PASS (0 endpoint hits) |
| MEM-01 | Single memory deletion + reopen | Deleted item absent after tombstone reload; unrelated memory kept | PASS |
| MEM-02 | Forced process kill after delete-all before async episodic erase | Deleted memory/PII must not be recallable after restart | **FAIL (RR-01 / PS-02)** |
| MEM-03 | Stale `saveNarrative` after delete-all | No recreation of work/bond/predictions | **FAIL (RR-02 / PS-03)** |
| MEM-04 | World-model `forgetText` + reopen | Deleted text absent from world events and prompt context | PASS (1 event removed) |
| SVC-01 | Android service stop/restart (PlaybackGate + AudioFanout) | Stop invalidates 5 queued audio items; new token valid; old token never revives | PASS (0 stale deliveries) |
| SVC-02 | Rapid app switching (30 cycles, 150 queued items) | Old audio tokens invalid; `ContextEngine.bind` clears previous app scene | PASS (0 stale deliveries) |
| SVC-03 | Stale screen callback cancel (`MuseOverlay.cancelObservation`) | Generation increments; pending observe callback removed | PASS (0→1→2) |
| SYS-01 | Screen off / on | Off → SEVERE, pauses observation, OCR reuse off, YAMNet 0, ASR off, audio off; on → raw tier immediately (no 60 s hold) | PASS |
| PERM-01 | Permission / consent revocation + re-grant | Revoked gate fails closed; re-grant requires new session; old token stays invalid | PASS |
| RES-01 | Thermal / power-save body gating | Power-save/moderate/severe block or pause; severe clears active/queue; 60 s hold; fresh evidence resumes | PASS |
| RES-02 | Stale emotion state | OCC intensity decays on 45-min half-life; after 8 half-lives dominant = neutral | PASS (0.4739 → 0.2370 → 0.0019) |
| BODY-01 | Post-stop speech / lip protection | Stop drops active/queue, no delayed firing; win while speaking blocked; new evidence plays after speech ends | PASS (attemptsAfterStop=0) |
| ASR-01 | Speech-recognition failure | Mic loss clears stale user speech and does not resurrect; missing model drops work with counter and no fabricated callback | PASS (dropped=1, callbacks=0) |
| OCR-01 | Consecutive screen-capture failures | Five failures each invoke failure callback with no success/crash; overlay failure path degrades with bounded 1.5/4/8/15 s backoff (source review) | PASS (5 failures/0 successes) |
| COMB-01 | Combined: 429 + 500 + cancel + duplicate | 5 total server hits (initial/429/500/cancelled/final), 0 late callbacks, duplicate rejected, final success | PASS |
| COMB-02 | Combined: permission revoke + service stop + screen off/on | Old callbacks invalid, new session valid, screen on restores FULL | PASS |
| COMB-03 | Combined: deletion `clearPending` + power-save + severe thermal + stop/resume | No tails, blocked clips, recovery after hold, fresh resume plays, attemptsAfterStop=0, queue bounded | PASS |

### 3.2 Confirmed defects in detail

#### RR-01 / MEM-02 — delete-all durability across process kill (High)

- Observed: `recalled_after_restart=true; store_rows_after_clear=0; queued_erase_lost_on_kill=true; resurrected_pii=true`.
- Cause: `Store.clearAll()` (Store.java:406-423) calls `sink.onCleared()`; `CompanionMemory` (CompanionMemory.java:55-63) turns that into `worker.execute(eraseAllInternal)`. A kill before the worker runs loses the erase. On restart `ensureEngine()` loads the existing episodic DB and `LegacyMemoryMigrator.migrate()` has no Store rows to reconcile against, so stale rows survive.
- Detailed fix and verification: `FAILURE_CASES.json#RR-01`, `INTEGRATION_HANDOFF.md#rr-01`.

#### RR-02 / MEM-03 — stale narrative save after delete-all (High)

- Observed: `resurrected_work=true; resurrected_bond=true; resurrected_predictions=true; narrative_keys=bond|predictions|work:星降るアニメ`.
- Cause: `MuseOverlay.saveNarrative` (MuseOverlay.java:316-320) calls `narrative.save()` without checking `store.clearEpoch()`, unlike guarded writers (e.g. `worldModel()` at MuseOverlay.java:326-336). `Store.clearAll()` increments `clearEpoch` and clears the narrative table, but the overlay's dirty in-memory `NarrativeMemory` can still write through a queued/early callback.
- Detailed fix and verification: `FAILURE_CASES.json#RR-02`, `INTEGRATION_HANDOFF.md#rr-02`.

### 3.3 Individual vs combined

Every listed fault is reproduced individually as its own probe row. Three combined sequences (`COMB-01` network/API faults, `COMB-02` permission/service/screen faults, `COMB-03` deletion/thermal/stop/body faults) verify that combining faults does not create extra server hits, late callbacks, stale audio/scene delivery, delayed body clips, queue growth or a stuck job. The two confirmed memory-integrity defects are reproduced individually; they are not masked or fixed by any other fault combination.

## 4. Work 2 — E2E replay evaluation

Detailed adapter notes, per-scenario trace table and boundaries are in **`E2E_REGRESSION_REPORT.md`**. Key points:

- Fixture: `fixtures/scenarios.json` (synthetic; 6 families: `game_action`, `anime_emotional`, `reading_quiet`, `study_focus`, `chat_consult`, `idle_static`).
- Adapter: `evaluation/java/dev/muse/plus/RuntimeReplayTest.java`; hooks interface `ReplayHooks` allows future Stage 9/personality variants on identical fixtures.
- Stage coverage per run: recognition (`ContextEngine`) → Stage 8 gate signals (`Stage8GateSignalState`/`Stage8RuntimePolicy` with synthetic numeric cues) → world model (`WorldModelSession` + `CognitiveCompanion`) → memory retrieval (`MemoryArchive.search`) → emotion appraisal (`OccAppraisal` via `CognitiveCompanion`) → speech decision (`CompanionPolicy.dispatchGate` + Phase 14 `SpontaneousSpeechIntegration.features`/`observe` + `SpontaneousSpeechGate.inferDistilled`) → body expression (`EmbodiedBody` + `SpontaneousEmbodiedBridge`) → API consultation plan (`DeepSeekContextBridge.buildPlan` + `DeepSeekProtocol.request` wire construction, no network).
- All 12 runs cover every required stage plus `stage8_signals`. Final Phase 14 run summary: 32 body clips, 14 API plans offered, `network_calls=0`, `paid_api_calls=0`; shadow counters `calls=32, agree=16, avoidedApi=16`.
- Baseline vs variant demonstration: the `personality-guard-variant` suppresses silent embodied hints and applies `PersonalityLayer.guardChatAnswer`; under the same fixtures it changes `game_action` body tail from `tense` to `interesting` and `anime_emotional` early clips from `tense;tense;interesting` to `interesting;interesting;interesting`, while other scenarios remain identical.
- **Important boundary:** perception inputs (OCR text, audio labels, chat text) are simulated; Stage 8 signals are synthetic numeric cues fed to product `Stage8GateSignalState` (S8-CNN/HGB8 models are not bundled; `degraded=true`); OCC appraisal variables are explicit fixture inputs fed to product `OccAppraisal`, not inferred from pixels/audio; the presenter is a test stub; persistence is in-memory; API is plan/wire only and never sent. Real ML Kit OCR, SenseVoice decode, WebP rendering, Android services and network latency are **not** measured here.

## 5. Work 3 — API usage / mock route evaluation

Detailed report: **`API_ROUTE_REPORT.md`**. Summary:

- Purpose mapping verified: recognition with image → `screen`; text-only recognition/think → `spontaneous`; chat → `chat`; memory extraction → `memory`; diary rewrite → explicit `memory`; spontaneous reflection (`reflect`) → `memory`; humor has no dedicated purpose and travels as `chat` or `spontaneous` (no hidden route).
- Mock/loopback checks all pass: duplicate in-flight rejection, no automatic retry after 20 s timeout/429/500, exponential backoff 30 s→60 s→cap 15 min, zero/over-cap budget rejection, unreported usage recorded as `UNREPORTED` with `null` cost, stale post-cancel response suppressed, offline/device fail-closed.
- `DeepSeekContextBridge` stable prefix: 208 chars, SHA-256 `5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c`, byte-identical across calls; canonical JSON cap 420 chars (bloated input produced 398 chars, 2 memories, 80-char event); raw synthetic card/phone/OTP/email redacted in bridge context.
- Price table check: peak 1000 input / 100 output / 500 cache-hit tokens = 420 micro-USD ($0.00042); off-peak = half (210 micro-USD); default daily reservation estimate for 1000/100 = 421 micro-USD including +1 rounding. These are **estimates**, not a provider invoice.
- **0 paid API calls / 0 external network calls.** Future real-API evaluation stays behind the Phase 12 approval gate (`ENGAWA_DEEPSEEK_EVAL_APPROVED=1` + key + cost cap, default $0.25, max 12 calls) and was not executed.
- Integration risk **RR-03**: bridge is contract-evaluated but not wired into `Ai.java`; prefix differs from `PersonalityPromptAssembler.chatSystem` and direct use would bypass single-flight/usage/budget controls. Phase 14's new SHADOW log/hybrid/sealed scheduler helpers do not change this.

## 6. Work 4 — Long-run virtual tests

Implemented in `LongRunStressTest.java`; raw output in `evidence/replay/replay/LONGRUN_RESULTS.json`. Virtual time only: one event every 5 s of virtual time, processed as fast as the host JVM allows. No wall-clock waiting; no device thermal/battery/RAM claims.

| Metric | 24 h virtual co-viewing | 72 h virtual fault stress |
| --- | ---: | ---: |
| Virtual hours / events | 24 h / 17,280 | 72 h / 51,840 |
| Injected fault ticks (duplicate/user-speaking/budget) | 0 | 1,887 |
| Thermal fault ticks / power-save ticks | 0 / 0 | 4,440 / 2,350 |
| Stop/resume cycles | 0 | 11 |
| Speech candidates / silent embodied / ignore | 2,416 / 14,817 / 47 | 7,013 / 43,589 / 1,238 |
| Safety violations | 0 | 0 |
| Max queue (`EmbodiedBody` + stats) | 1 | 1 |
| Max gate entries | 6 | 6 |
| Body starts / accepted / blocked / duplicates | 14,221 / 13,448 / 0 / 494 | 35,822 / 33,668 / 21 / 1,211 |
| Lip-protected ticks (speech/body contention) | 0 | 709 |
| Invalid IDs / blocked inferred / attempts after stop | 0 / 0 / 0 | 0 / 0 / 0 |
| Queue/active after stop | 0 / none | 0 / none |
| Fault-window recovery samples / max | 0 / — | 115 / **65,000 ms** |
| Max fault window | — | 300,000 ms |
| Host wall time | 276 ms | 555 ms |
| Host process CPU time (all JVM threads) | 937 ms (≈339% of wall) | 2,157 ms (≈389% of wall) |
| Host CPU per virtual hour | 39.0 ms | 30.0 ms |
| Host JVM heap start → peak → end (settled) | 74.4 → 136.6 → 72.6 MiB | 71.8 → 161.8 → 72.4 MiB |
| Settled heap delta | −1.74 MiB | +0.60 MiB |

Notes on these measurements:

- **CPU:** `host_process_cpu_ms` uses host JVM `ProcessHandle.Info.totalCpuDuration` via reflection (not in Android bootclasspath). It includes all JVM threads/JIT/GC and can exceed 100% of wall; it is **not** single-thread app CPU or device CPU load. Wall time is dominated by a tight in-memory event loop, so per-virtual-hour CPU is a proxy of algorithmic work only.
- **Heap:** start/end are after `System.gc()` settle; peak is sampled every 128 events. Differences of ~1–2 MiB reflect host JVM/GC noise, not device PSS. No unbounded state was observed: queue ≤1, gate ≤6, end heap returned near start.
- **Recovery:** after thermal/power windows end, the first accepted body clip was tracked; max 65,000 ms is consistent with the product's 60 s `RuntimeBudget` recovery hold plus the 5 s tick grid. No post-stop firing was observed.
- **Speech/drawing contention proxy:** `body_lip_protected=709` counts ticks where speech/user-speaking held the lip channel and body expression was suppressed. There is no separate rendering thread in this JVM stream, so no GPU/draw-frame contention or FPS was measured.
- **2 h real-time test:** not executed. `adb devices` showed only `emulator-5556` (shared emulator already used by other sessions); no dedicated device/emulator was available. The existing product device test `EmbodiedBodyDeviceTest#thirtyMinuteEmbodiedRealtimeTrial` accepts `engawaEmbodiedMinutes` (set to 120 on a dedicated device) and is the recommended reuse path; see `REPRODUCE.md`.

## 7. Work 5 — Issue classification and handoff

- Confirmed defects/risks and fix instructions: `FAILURE_CASES.json` (RR-01 High, RR-02 High, RR-03 Medium).
- Product-owner integration steps, acceptance tests, conflict-prone files and rollback notes: `INTEGRATION_HANDOFF.md`.
- No product files were changed in this task.

## 8. Residual risks / unverified items

1. **Product defects remain open at Phase 14 `9b9745e`:** RR-01 (episodic erase durability) and RR-02 (stale narrative save). They are documented, reproduced and characterized, not fixed. Phase 14's own integration report also lists PS-02/PS-03 unfixed.
2. **RR-03** is an integration/contract risk; the distilled bridge is not active in the production network path today, so no current paid API behavior is affected.
3. **Device-only validation still required:** 2-hour real-time soak, real ML Kit OCR failures/backoff, SenseVoice native decode failure and memory pressure, PlaybackService/AudioPlaybackCapture with real permissions and AudioRecord, screen-off/on receiver timing, WebP rendering/lip sync/FPS, Android process kill/force-stop durability, thermal throttling and battery/RAM/PSS, plus Phase 14 Stage 8/SHADOW log real-device behavior.
4. **OCR-01** exercises `ScreenAccess.capture` failure callbacks in Robolectric (no accessible window); the `MuseOverlay` 1.5/4/8/15 s backoff sequence was verified by source review, not by wall-clock scheduling in this run.
5. **ASR-01** exercises mic-loss hysteresis and the missing-model drop path; it does not execute the native SenseVoice model failure path.
6. **Stage 8 models are not bundled/enabled** at Phase 14; replay uses synthetic numeric signals and reports `degraded=true`. No accuracy or real-device performance claim is made for Stage 8.
7. **Inherited audit findings not re-probed here:** audit PS-01 (keyword-only `Rules.confidential`) remains as reported on the audit branch; this runtime evaluation only re-confirmed PS-02/PS-03 as RR-01/RR-02 and did not claim PS-01 fixed. `DeepSeekContextBridge` redaction is narrower than the full product privacy filter and is only a bridge-level control.

## 9. Evidence map

| Path | Contents |
| --- | --- |
| `FAULT_INJECTION_RESULTS.csv` | Canonical 25-row fault matrix (same bytes as evidence copy) |
| `evidence/replay/replay/FAULT_INJECTION_RESULTS.csv` / `.json` | Raw fault matrix from final Phase 14 run |
| `evidence/replay/replay/REPLAY_TRACE.json` / `REPLAY_METRICS.csv` | Per-scenario, per-variant trace and metrics (includes `stage8_signals`) |
| `evidence/replay/replay/API_ROUTE_RESULTS.json` | API purpose/route/budget/context results |
| `evidence/replay/replay/LONGRUN_RESULTS.json` | 24 h and 72 h virtual results |
| `evidence/replay/SUMMARY.json`, `*.xml`, `gradle.log` | Evaluation suite JUnit results/timing/log at `9b9745e` |
| `evidence/product-suite/SUMMARY.json`, `gradle.log` | Clean product suite 623/623 result at `9b9745e` |
| `evidence/phase13-eb378c5-replay/` | Earlier Phase 13 baseline replay evidence (pre-Stage8 adapter), retained for traceability |
| `evidence/phase13-eb378c5-product-suite/` | Earlier Phase 13 baseline product suite 579/579 |
| `E2E_REGRESSION_REPORT.md` | Work 2 adapter, trace and comparison report |
| `API_ROUTE_REPORT.md` | Work 3 route/cost/future capped procedure |
| `FAILURE_CASES.json` | Classified failure cases + fix/verification |
| `INTEGRATION_HANDOFF.md` | Product-owner handoff |
| `REPRODUCE.md` | Exact commands and limitations |
| `PROGRESS.md`, `RESEARCH_STATE.json` | Completion state and status summary |
