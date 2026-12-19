# Integration Handoff — Runtime Reliability & Replay Evaluation

- **Evaluation branch:** `research/runtime-reliability-replay`
- **Target build:** `origin/integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14; earlier Phase 13 `eb378c5` baseline retained under `evidence/phase13-eb378c5-*`)
- **Product changes made by this task:** **none.** This branch adds only `research/runtime-reliability-replay/`.
- **Audience:** product integration owners for `MuseOverlay` / `Store` / `CompanionMemory` / `Ai` / policy integration.

## 1. Priority summary

| Priority | Case | Severity | Owner area | Action |
| --- | --- | --- | --- | --- |
| P0 | RR-01 (PS-02) | High | `Store.clearAll` + `CompanionMemory` + episodic store | Make delete-all durable across process kill; startup reconciliation; regression test |
| P0 | RR-02 (PS-03) | High | `MuseOverlay.saveNarrative` + `NarrativeMemory` + `Store` | Guard async narrative saves with `clearEpoch`; cancel callbacks; regression test |
| P1 | RR-03 | Medium | `DeepSeekContextBridge` + `Ai` + `SpontaneousSpeechIntegration` | Unify prefix with `Ai.java`; route through `Ai.run` budgets/single-flight; keep SHADOW network-free |
| P2 | Validation gaps | Info | Device/QA | Dedicated 2 h soak, real OCR/ASR/AudioPlaybackCapture/WebP, thermal/battery/RAM/PSS |

## 2. Required product fixes

<a id="rr-01"></a>
### 2.1 RR-01 — Durable delete-all for episodic memory (High)

**Observed at Phase 14 `9b9745e`:** `FaultInjectionTest` row MEM-02: after a blocked `CompanionMemory` worker, `Store.clearAll()`, and simulated restart with the same episodic DB, `recall("海辺")` returns the deleted memory containing the synthetic email (`recalled_after_restart=true; store_rows_after_clear=0; queued_erase_lost_on_kill=true; resurrected_pii=true`). Phase 14's own integration report also lists PS-02 as unfixed.

**Relevant code:**
- `engawa/app/src/main/java/dev/muse/plus/Store.java:406-423` — `clearAll()` increments `clearEpoch`, wipes `entries/narrative/api_usage`, then calls `sink.onCleared()`; it does not commit a durable episodic-wipe marker or await the worker.
- `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java:55-63` — registers `onCleared() -> worker.execute(eraseAllInternal)` (in-memory queue only).
- `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java:102-145` — `ensureEngine()` opens `AndroidSqliteStore`, constructs `EpisodicMemoryEngine` (loads hot/cold rows), then runs `LegacyMemoryMigrator.migrate(...)`; empty Store means nothing to add/delete.
- `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java:318-328` — `eraseAllInternal()`.
- `LegacyMemoryMigrator`, `EpisodicMemoryEngine`, `AndroidSqliteStore` in `dev.engawa.episodic`.

**Required behavior:** deletion is durable and fail-closed; no background queue survival assumption.

**Suggested implementation (choose one or combine):**
1. Add a durable wipe marker (e.g., preference key or dedicated file) set **before/atomically with** clearing data; ensure `prefs.edit().clear()` does not erase the marker unintentionally (write marker after clear or store outside cleared prefs) and commit it synchronously. Record a pending state that survives process death.
2. In `CompanionMemory.ensureEngine()` / startup before migration or any recall, check the marker and synchronously `eraseAll()` the episodic DB; clear the marker only after success. If erase fails, keep the marker and fail closed (no recall, retry on next init).
3. For in-process delete-all, either await/complete `eraseAllInternal()` synchronously before `clearAll()` reports completion (while avoiding deadlock with the single worker) or capture `store.clearEpoch()` at enqueue and drop/retry stale queued tasks in `mirrorEntry/removeEntry/eraseAllInternal` when the epoch changed.
4. Add startup reconciliation for rows mapped to missing Store rows (or clear episodic rows under the marker). Apply the same durable pending-delete mechanism to `forgetWork`/text deletion, which also run on the single async worker.

**Do not:** relax existing product tests or remove episodic mirroring; keep single-writer access to `EpisodicMemoryEngine`.

**Acceptance checks:**
- Re-run `research/runtime-reliability-replay` suite at the fixed ref; row MEM-02 must become **PASS** after flipping the characterization assertion at `FaultInjectionTest#forcedProcessKillBeforeAsyncEpisodicEraseDoesNotReviveMemory` from `assertFalse(desired)` to `assertTrue(desired)`.
- Add a product regression test for blocked worker + `clearAll` + restart with empty Store: `recall` must return no hits and synthetic PII must be absent.
- Full product clean suite must pass.

<a id="rr-02"></a>
### 2.2 RR-02 — Guard stale narrative saves after delete-all (High)

**Observed at Phase 14 `9b9745e`:** `FaultInjectionTest` row MEM-03: after `narrative.bind(...)` made `NarrativeMemory` dirty, `Store.clearAll()` + `LifeHost.reset()`, running `MuseOverlay.saveNarrative` recreated keys `bond`, `predictions`, `work:星降るアニメ` (`resurrected_work=true; resurrected_bond=true; resurrected_predictions=true`). Phase 14's own integration report also lists PS-03 as unfixed.

**Relevant code:**
- `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java:316-320` — `saveNarrative = () -> { if (narrative != null && narrative.dirty()) narrative.save(); ... }` has no `store.clearEpoch()` guard. It is invoked by screen-off receiver, 30 s delayed save, `refreshSettings`, and `onDestroy`.
- `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java:326-336` — `worldModel()` already checks `store.clearEpoch()`; use the same generation pattern for narrative.
- `engawa/app/src/main/java/dev/muse/plus/Store.java:406-423` — `clearAll()` increments `clearEpoch` and deletes `narrative` rows.
- `engawa/app/src/main/java/dev/muse/plus/NarrativeMemory.java` — `save()` writes work graph, bond, predictions unconditionally.

**Required behavior:** after delete-all, any queued/early `saveNarrative` (or other narrative writer) for the cleared generation fails closed and writes nothing.

**Suggested implementation:**
1. Track the `clearEpoch` used to open/bind `NarrativeMemory` in `MuseOverlay`; in `saveNarrative`, return immediately when `store == null || epoch != store.clearEpoch()`.
2. Add a generation guard/fail-closed save to `NarrativeMemory` (e.g., construct with a `LongSupplier clearEpoch`/epoch or check before `save()`), so `refreshSettings`, `onDestroy`, delayed 30 s save and screen-off paths cannot bypass the guard.
3. Remove pending narrative-save callbacks/notifications on `Store.clearAll()` or epoch change (`main.removeCallbacks(saveNarrative)` and any delayed saves owned by overlay); avoid writing unguarded data from `onDestroy` after delete-all.
4. Optionally clear the overlay's in-memory `NarrativeMemory` state on clear-epoch change so later legitimate writes for a new generation start empty.

**Acceptance checks:**
- Flip MEM-03 characterization assertions to `assertTrue(keys.isEmpty())`; row must become **PASS**.
- Add product regression test covering screen-off/queued/delayed save + clear-all + onDestroy, asserting no work/bond/predictions/autonomy keys return.
- Keep existing E2E-003/AutonomyHost async-save regression coverage green.

<a id="rr-03"></a>
### 2.3 RR-03 — DeepSeek bridge production wiring and prefix alignment (Medium integration risk)

**Observed at Phase 14 `9b9745e`:** `ApiRouteEvalTest` confirms `DeepSeekContextBridge` produces a stable 208-char prefix (SHA-256 `5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c`), FAST/DELIBERATE plan caps, 420-char canonical JSON cap and bridge-level PII redaction. Source search shows **no production caller** outside the bridge/contract tests; `MuseOverlay` calls `SpontaneousSpeechIntegration.observe` (SHADOW telemetry fed by `Stage8GateSignalState`) only. Phase 14 adds sealed `HybridSpontaneousSpeechPolicy`, `EmbodiedReactionScheduler` and opt-in `ShadowEvaluationLog`, but no bridge network path. `Ai.java:163` builds its DeepSeek chat system prompt from `PersonalityPromptAssembler.chatSystem` + tools/observe notices + DeepSeek guard.

**Risk if wired naively:**
- Two different system prompts split DeepSeek prefix-cache hits.
- A separate HTTP path would bypass `Ai.current` single-flight, `CallBudget`, `UsageBudget.reserve/settle`, `ApiUsage` rows and `Ai` watchdog/error mapping.

**Required integration before enabling DISTILLED network calls:**
1. Unify the stable system prompt: use the existing `PersonalityPromptAssembler.chatSystem`/`thinkSystem` composition (or make `Ai.java` consume the same constant) for the target route. Add a contract test comparing exact bytes of the system message in `Ai`'s DeepSeek request and `DeepSeekContextBridge.buildPlan().systemPrompt()`.
2. Route all bridge calls through `Ai.run`/`Ai.online` with explicit purpose (`spontaneous` or `screen`), keeping `UsageBudget`, `CallBudget`, `Ai.current` and `ApiUsage` authoritative. Do not add a second HTTP client.
3. Keep `SHADOW` debug-only and network-free; default stays `LEGACY`. `DeepSeekProtocol.deliberate` and bridge DELIBERATE/FAST routing must agree or be derived from one source.
4. Re-run `ApiRouteEvalTest`, `DeepSeekApiEvaluationPhase12Test` mock loopback, all loopback fault probes, and the full product suite. Real API evaluation still requires explicit approval + cost cap.

## 3. Conflict-prone files and ownership notes

These files were **not modified** here but are likely to conflict with other active product work; coordinate before editing:

- `engawa/app/src/main/java/dev/muse/plus/Store.java` — clear-all, `clearEpoch`, deletion sinks, prefs.
- `engawa/app/src/main/java/dev/muse/plus/CompanionMemory.java` — single worker, init/migration, erase, mirror.
- `engawa/app/src/main/java/dev/muse/plus/LegacyMemoryMigrator.java` — startup migration/reconciliation.
- `engawa/app/src/main/java/dev/engawa/episodic/EpisodicMemoryEngine.java` / `AndroidSqliteStore.java` — persistence/erase semantics.
- `engawa/app/src/main/java/dev/muse/plus/MuseOverlay.java` — `saveNarrative`, `onDestroy`, screen-off receiver, overlay lifecycle, `MuseOverlay.active`.
- `engawa/app/src/main/java/dev/muse/plus/NarrativeMemory.java` — narrative persistence and `save()`.
- `engawa/app/src/main/java/dev/muse/plus/AutonomyHost.java` / `NarrativeMemory` — existing clearEpoch guards; keep consistent.
- `engawa/app/src/main/java/dev/engawa/policy/DeepSeekContextBridge.java`, `SpontaneousSpeechGate.java`, `SpontaneousSpeechIntegration.java`, `SpontaneousEmbodiedBridge.java`.
- `engawa/app/src/main/java/dev/muse/plus/Ai.java`, `PersonalityPromptAssembler.java`, `UsageBudget.java`, `ApiUsage.java`.
- Phase 14 additions: `Stage8GateSignalState.java`, `Stage8GateSignals.java`, `Stage8RuntimePolicy.java`, `SpontaneousSpeechIntegration.java`, `ShadowEvaluationLog.java`, `EmbodiedReactionScheduler.java`, `dev/engawa/policy/HybridSpontaneousSpeechPolicy.java`, `SpontaneousEmbodiedBridge.java` (new sealed/scheduler/SHADOW code; keep bridge network-free and SHADOW debug-only until RR-03 is resolved).

Keep `research/runtime-reliability-replay/` out of `engawa/app` source sets/APK packaging; it is evaluation-only.

## 4. Re-run / integration workflow for product owners

1. Fix RR-01/RR-02 (and RR-03 before any DISTILLED network enablement) on the product integration branch; do not merge this research branch into `main` directly.
2. Re-run the evaluation at the fixed SHA from a clean archive (read-only product repo):
   ```powershell
   python -X utf8 research/runtime-reliability-replay/runner/run_replay_suite.py `
     --repo "<product-repo>" --ref <fixed-sha> `
     --out research/runtime-reliability-replay/evidence/replay
   ```
   Default ref is Phase 14 `9b9745e`; the adapter requires `Stage8GateSignalState` (Phase 14 or newer).
3. Flip characterization assertions for any fixed defect:
   - `MEM-02`: assert `desired` true (no recall after kill) and update `FAILURE_CASES.json` status.
   - `MEM-03`: assert `keys.isEmpty()` and update `FAILURE_CASES.json` status.
4. Run full product suite cleanly:
   `python -X utf8 research/runtime-reliability-replay/runner/run_product_suite.py --repo "<product-repo>" --ref <fixed-sha> --out <out>`
5. Refresh `FAULT_INJECTION_RESULTS.csv` (copy from `evidence/replay/replay/`), update `PROGRESS.md` / `RESEARCH_STATE.json` / reports, commit and push on the evaluation/research branch only.
6. No paid API calls in default verification. Only after explicit user approval, use the Phase 12 cap procedure in `API_ROUTE_REPORT.md`.
7. Phase 14 follow-up: re-check `ShadowEvaluationLog`/SHADOW counters cleanup on `Store.clearAll`/destroy (Phase 14 tests report coverage, but this runtime evaluation did not independently probe filesDir JSONL deletion on device); ensure new Phase 14 classes do not reintroduce a `saveNarrative` or episodic erase bypass.

## 5. Rollback / safety notes

- RR-01/RR-02 fixes affect deletion integrity and should be always-on, not experimental flags. Keep default behavior fail-closed if storage erase fails; never silently report delete-all success while stale episodic rows remain.
- Do not fix these by disabling episodic memory, removing mirroring, or weakening tests/assertions.
- RR-03 changes should remain opt-in until prefix/budget parity tests pass; SHADOW remains diagnostic and network-free; LEGACY remains default.

## 6. Device / QA follow-ups (not product code fixes)

- Run the 2-hour real-time soak on a **dedicated** device/emulator (not shared `emulator-5556`): see `REPRODUCE.md` §4 for the existing `EmbodiedBodyDeviceTest` 120-minute invocation and recording requirements.
- Validate real ML Kit OCR failure/backoff, SenseVoice native failure/memory pressure, AudioPlaybackCapture + RECORD_AUDIO revocation, screen-off/on receiver timing, WebP rendering/lip-sync/FPS, thermal/battery/PSS and real process-kill persistence on the target device.
- Record measured device values separately from JVM/Robolectric/virtual-time evidence; never cite host proxy numbers as device measurements.
