# PROGRESS — Runtime Reliability & Replay Evaluation

- **Status:** COMPLETE (evaluation scope finished; product defects handed off, not fixed)
- **Branch:** `research/runtime-reliability-replay`
- **Final target:** `origin/integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14)
- **Baseline archive:** Phase 13 `eb378c5` run retained under `evidence/phase13-eb378c5-*`
- **Updated:** 2026-12-20

## Work items

- [x] **Work 1 — Fault injection/recovery evaluation.** `FaultInjectionTest.java`, 25 probes (individual + 3 combined sequences): **23 PASS / 2 FAIL** (RR-01 MEM-02, RR-02 MEM-03) at Phase 14. Covers network disconnect/reconnect, API timeout, HTTP 429/500, balance/budget exhaustion, stale async response/cancel, duplicate in-flight requests, service stop/restart, forced process kill, rapid app switching, screen off/on, permission revocation, memory deletion/revival, thermal/power-save, speech-recognition failure, consecutive OCR/capture failures, stale screen/audio/emotion/body state, post-stop speech.
- [x] **Work 2 — E2E replay adapter on latest integrated build.** `RuntimeReplayTest.java` + `fixtures/scenarios.json`: game, anime, reading, study, casual chat, idle × baseline/variant hooks; all 7 required stages plus Phase 14 `stage8_signals`; product vs simulated/stub boundaries in `E2E_REGRESSION_REPORT.md`; raw trace/metrics in `evidence/replay/replay/`.
- [x] **Work 3 — API route/mock/cost evaluation.** `ApiRouteEvalTest.java` + loopback probes; purpose classification, duplicate/retry/budget/cancel/offline/cached-prefix/context-bloat checks, cost arithmetic; **0 paid API calls / 0 external network calls**; fixed test set and budget-capped future procedure in `API_ROUTE_REPORT.md`. Confirmed integration risk RR-03.
- [x] **Work 4 — Long-run virtual evaluation.** `LongRunStressTest.java` at Phase 14: 24 h virtual co-viewing (17,280 events) and 72 h virtual fault stress (51,840 events, 1,887 injected fault ticks, 11 stop/resume cycles). Bounded queue ≤1, gate ≤6, 0 safety violations, 0 post-stop queue/active; max recovery 65,000 ms (115 samples); host CPU/heap recorded with explicit proxy labels. **2 h real-time device test not run** (only shared `emulator-5556` attached; no dedicated device/emulator; no device thermal/battery/RAM claims).
- [x] **Work 5 — Failure classification and integration handoff.** `FAILURE_CASES.json` (RR-01 High, RR-02 High, RR-03 Medium), `INTEGRATION_HANDOFF.md` with fix instructions, conflict-prone files, acceptance tests and rollout notes. No product files changed.

## Final verification (Phase 14 `9b9745e`)

| Check | Result |
| --- | --- |
| Clean product suite at `9b9745e` | **623/623 tests, 119 classes, 0 failures/errors/skipped** (Gradle 172.8 s) |
| Evaluation suite at `9b9745e` | **28/28 JUnit tests, 0 failures/errors/skipped** (Gradle 83.8 s) |
| Fault probe rows | 25 total: 23 PASS, 2 FAIL (MEM-02, MEM-03) |
| Replay runs | 12 (6 scenarios × 2 variants); 32 body clips; 14 API plans; 0 network/paid calls; `stage8_signals` included |
| Long-run virtual | 24 h + 72 h complete; 0 safety violations; settled heap delta −1.74 MiB / +0.60 MiB; max recovery 65 s |
| Paid API calls | 0 |
| External network calls | 0 |
| Product/main/other branches modified | none |
| Commit / push | recorded in final completion report |

## Phase 13 baseline archive (`eb378c5`)

- Evaluation suite before the Phase 14 adapter update: 28/28 tests pass; 25 fault probes = 23 PASS + 2 FAIL (same MEM-02/MEM-03); replay 32 body clips / 20 API plans (pre-Stage8 legacy feature mapping); product suite 579/579, 113 classes.
- Retained only for traceability under `evidence/phase13-eb378c5-replay/` and `evidence/phase13-eb378c5-product-suite/`; final reports target Phase 14.

## Known residuals

1. RR-01 / PS-02: episodic erase still async/queue-dependent; confirmed High at Phase 14; product fix required.
2. RR-02 / PS-03: stale `saveNarrative` still lacks clearEpoch guard; confirmed High at Phase 14; product fix required.
3. RR-03: `DeepSeekContextBridge` prefix/routing not aligned with production `Ai`; confirmed Medium integration risk; keep SHADOW/debug-only and LEGACY default until unified.
4. Device validation items pending: 2 h real-time soak, real ML Kit OCR/backoff, native SenseVoice failure, AudioPlaybackCapture/RECORD_AUDIO, WebP rendering/lip sync/FPS, thermal/battery/PSS, real process kill, Phase 14 SHADOW log real-device cleanup.
5. Inherited audit PS-01 (keyword-only `Rules.confidential`) not re-probed here; bridge-level redaction does not imply product-wide PII safety.
6. Stage 8 CNN/HGB8 models are not bundled; replay signals are synthetic and `degraded=true`.

## Next steps for product owners / next session

1. Apply RR-01/RR-02 fixes and add regression tests per `INTEGRATION_HANDOFF.md`.
2. Re-run `runner/run_replay_suite.py` + `runner/run_product_suite.py` at the fixed SHA; flip MEM-02/MEM-03 characterization assertions and update FAILURE_CASES/results.
3. Before enabling DISTILLED network calls, align RR-03 prefix and route through `Ai.run`; validate with mock loopback.
4. Run the dedicated-device 2 h test and device protocols; record device values separately.
