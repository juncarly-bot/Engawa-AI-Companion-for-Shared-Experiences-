# Phase 15 Persistence & Deletion Recovery Report (PS-02 / PS-03 / PS-04 / PS-07 / PS-08, RR-01 / RR-02)

- **Branch:** `fix/phase14-privacy-persistence` from `integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f`
- **Implementation commits:** `2dc02ad`, `4112641`, `e6c5a8d`
- **Scope:** product-only changes under `engawa/app/src/main`; audit/runtime/personality research branches read-only.
- **Evidence:** pre-fix probe output (`phase14-privacy-pre/audit-privacy-probes`, 4/4 stock probes pass documenting defects; runtime branch @ `23bd0be` had MEM-02/MEM-03 FAIL, 23/25 fault probes), post-fix adapted probes @ `4112641` (12/12 audit privacy probes PASS), adapted runtime suite (28/28 tests, 25/25 fault probes PASS), dedicated emulator `emulator-5582` (AVD `MuseCI10`, API 35) process-kill/restart test PASS.

## 1. Problem before the fix

| Case | Confirmed behavior at `9b9745e` |
| --- | --- |
| PS-02 / RR-01 | `Store.clearAll()` cleared `muse.db`/prefs synchronously but only queued `CompanionMemory.eraseAllInternal()` on the single worker. A process kill before the queued erase left deleted memories/PII in `episodic-memory.db`; startup loaded/migrated them and they were recallable. Work deletion and single-row deletion shared the same async-only window. |
| PS-03 / RR-02 | `MuseOverlay.saveNarrative` (30 s debounce, screen-off receiver, `refreshSettings`, `onDestroy`) had no generation guard and `NarrativeMemory.save()` wrote `work:*`, `bond`, `predictions` unconditionally. A queued callback after `Store.clearAll()` recreated deleted narrative state; in addition a stale startup `CompanionMemory` worker could materialize `archive:meta`/`archive:blob` rows after a wipe. |
| PS-04 | `MainActivity.confirmDelete` wrapped `Keys.clear()`, `CharacterPack.clear()`, `store.clearAll()`, `LifeHost.reset()` in one `try`; an earlier Keystore/asset failure skipped the data wipe, and `stopService()` teardown is asynchronous. |
| PS-07 | Screen-off receiver could rewrite `lifeState`/`wellbeing`/mood prefs and flush the timeline during the wipe window. |
| PS-08 | Work deletion relied on title-tag heuristics plus async per-entry mapping deletion; a kill could lose the episodic deletion. `EventTimeline`/`WorldModelSession`/`AutonomyHost` only matched one of work title/key in several paths. |

## 2. Durable deletion state (Store schema v5)

`Store.VERSION` is now **5**. A new `deletion_state(key TEXT PRIMARY KEY, value TEXT NOT NULL)` table stores:

| Key | Value / meaning |
| --- | --- |
| `generation` | Monotonically increasing deletion generation; bumped by every committed deletion request. |
| `episode_wipe_pending` | Generation of a pending full wipe that must erase `episodic-memory.db` before any recall/write. |
| `work_delete:<gen>` | `{"title":"…","workKey":"…","entryIds":[…]}`, committed before tagged rows are removed. |
| `entry_delete:<gen>` | `{"entryId":123,"textHash":"<16-hex SHA-256>"}` — never the raw body (uses `PrivacySanitizer.textHash16`). |
| `consent_withdraw:<gen>` | `{"scope":"narrativeMemory"}` for durable consent withdrawal. |

`onCreate` creates the table and `onUpgrade` adds it for existing v1–v4 databases. No existing table or column is changed.

### 2.1 Commit-first ordering and failure semantics

- **`Store.clearAll()`**
  1. In one SQLite transaction (`beginDeletion`) bumps `generation`, clears superseded work/entry/consent markers, and writes `episode_wipe_pending=<gen>`. A test failpoint (`deletionFaultHook`) and real SQLite errors roll back and throw **before any data is deleted**; callers cannot report success.
  2. Bumps `clearEpoch`, clears adaptation/knowledge (`DROP TABLE IF EXISTS knowledge_index` even when the lazy gateway was never opened), runs `PRAGMA secure_delete=ON`, deletes `entries`, `narrative`, `api_usage`, `VACUUM`.
  3. Calls `sink.onClearedSynchronously(gen)`: `CompanionMemory.eraseAllDirect` physically erases the episodic SQLite DB synchronously (transaction + `secure_delete` + `VACUUM` + WAL checkpoint), even if the single worker is blocked.
  4. Also queues `onCleared` for in-memory engine cleanup/marker completion on the worker, clears timeline/SHADOW session (bumping SHADOW epoch), clears prefs with synchronous `commit()`.
  5. If the synchronous episodic erase throws, the durable marker remains and `clearAll()` throws; Store rows/prefs are already cleared but the app reports failure and startup recovery retries before recall.
- **`Store.deleteWorkEntries(title, workKey)`** commits `work_delete:<gen>` (with matched entry IDs) before deleting tagged rows, then removes diary/adaptation/knowledge/world-model/autonomy/timeline references by both title and work key, and notifies the episodic sink. If persistence fails, rows remain untouched. `Store.delete(id)` commits an `entry_delete:<gen>` tombstone (entry ID + 16-hex hash only) before deleting the row; deleting an already-absent row is an idempotent no-op with no extra generation bump.
- **`Store.withdrawNarrativeConsent()`** commits `consent_withdraw:<gen>` before deleting `work:*`, `bond`, `predictions`, `world:v1` and bumping a separate `narrativeConsentEpoch`. In-flight `Store.narrative()` handles from before withdrawal fail closed at write/delete (checked atomically under the Store lock), while unrelated diary/life/chat data remains. `Store.recoverPendingConsentWithdrawals()` completes a marker left by a crash/kill.

### 2.2 Startup recovery and fail-closed use (`CompanionMemory`)

- **`Store` constructor** checks pending full-wipe markers and consent-withdraw markers on open, completes Store-side wipe/prefs reset and bumps the generation before UI handles are created. (Errors during this opportunistic recovery are surfaced on explicit use rather than crashing process start.)
- **`CompanionMemory.ensureEngine()`** checks `episodeWipeGeneration()` before constructing `EpisodicMemoryEngine`; if pending, it calls `AndroidSqliteStore.eraseAll()` first, so no constructor warm-load/migration can expose deleted rows. After migration it re-checks for a wipe committed during construction and erases again if needed, completing the marker only after successful erase.
- **`applyPendingDeletions()`** applies entry/work markers (mapped episodic IDs, `deleteWork(title)`, `deleteWork(workKey)`), clears each marker only after physical deletion, and reconciles legacy mapping rows whose `Store` row is missing/disabled. It runs during startup and before recall/write via `engineForUse()`.
- **Worker task fences:** every queued task (`onEntryChanged`, `onEntryDeleted`, `onCleared`, `onDeletionPending`, `observeTurn`, `remember`, `focusWorking`, `flush`, `maintain`, `forgetWork`, `deleteMemory`, `retryMigration`, `close`) captures `store.clearEpoch()` at scheduling and checks it inside the worker before touching the engine/DB. Tasks from the cleared generation are dropped. Recall/prompt/topic/relationship/search paths fail closed (`null`/empty) while a wipe marker is pending; `eraseAllInternal`/`eraseAllDirect` clear caches and complete the marker when no newer epoch superseded them.
- **Empty archive guard:** `Store.memoryArchive()` does not flush empty archive metadata into a freshly wiped/empty store, closing a resurrection path from a stale startup worker (`archive:meta`/`archive:blob` previously reappeared after wipe).

## 3. Generation guards on delayed/async writers (PS-03/RR-02)

- **`Store.narrative()`** captures both `clearEpoch` and `narrativeConsentEpoch` when the persistence handle is created. Each `write`/`delete` checks both **and** performs SQLite mutation inside `synchronized (Store.this)` — the same monitor as `clearAll()` — so there is no check-vs-write window where a wipe can interleave between check and commit. Reads remain allowed.
- **`MuseOverlay`** captures `openedEpoch` in `onCreate`. `canPersist()` rejects destroyed/wiped/stale sessions and drops stale in-memory narrative/world/diary/SHADOW references without touching storage. Guards cover:
  - `saveNarrative` runnable (30 s debounce, screen-off, `refreshSettings`, manual runs), `saveLife`, `saveWellbeing`, `dailyTick`/`lifeTick`, `writeDiaryIfDue`/`writeDiary`/`writeTodayDiary`, `userText`, `refreshSettings`, `memoryDeleted`, `openNarrative`, observation decision callback (`attempt != generation || !canPersist()`), diary model-rewrite callback;
  - `prepareForWipe()` (called synchronously from `MainActivity.performDeleteAll` before `store.clearAll()`): marks wiped, removes all main-thread callbacks, increments observation generation, cancels in-flight AI job, unregisters screen receiver, discards autonomy workers, drops narrative/world/diary/wellbeing references — without deleting or writing storage, so a later wipe persistence failure remains recoverable;
  - `clearNarrativeConsent()` drops narrative/world state without wiping unrelated sessions;
  - `onDestroy()` computes `ownsState` before `destroyed=true`; after a wipe/epoch change it discards autonomy and skips all closing saves; only a still-current generation writes closing state.
- **`Mood`** captures `openedEpoch`; `save()`/`saveMiru()` refuse to write prefs from a stale generation.
- **`ShadowEvaluationLog`** captures `EPOCH` at construction; `append()` fails closed if the epoch changed (Store.clearAll, mode switch via `SpontaneousSpeechIntegration.setDeveloperMode`, stop/destroy, consent-withdrawal handlers in `MainActivity` bump the epoch and clear files). Old instances cannot append or recreate files; new-generation instances work. `Store.clearAll` still bumps the epoch as before.
- **`EventTimeline`** singleton is cleared by `Store.clearAll`; its per-instance persistence handle is also epoch-bound via `Store.narrative()`. `WorldModelSession` already had an open-epoch check and now also benefits from the epoch-bound persistence handle. `AutonomyHost` already had close/discard/stale guards.

## 4. PS-04 step isolation and ordering

- New pure-Java `AppWipe` runs four independent steps with separate try/catch: **data** (`Store.clearAll`), **life** (`LifeHost.reset`), **packs** (`CharacterPack.clear`), **keys** (`Keys.clear`). Every step is attempted regardless of earlier failures; `Result.failedSteps()` lists failures and `complete()` is true only when all succeeded.
- `MainActivity.performDeleteAll` synchronously calls `overlay.prepareForWipe()`, then `stopAll()` (now commits consent withdrawal `observe=false`/`audioContext=false` synchronously with `@SuppressLint("ApplySharedPref")`), then executes `AppWipe`. On incomplete wipe it shows the failed step names and a **Retry** dialog; it calls `home()`/success toast only when every step completed.
- Work deletion in `MainActivity.narrativeWork` now calls `Store.deleteWorkEntries` (durable marker + tagged row deletion) before local `memory.deleteWork`, then notifies both title and key to `CompanionMemory`, `EventTimeline`, `WorldModelSession`, and `AutonomyHost`.
- `addToggleTo` handles `narrativeMemory` withdrawal through `Store.withdrawNarrativeConsent()` + `MuseOverlay.clearNarrativeConsent()`, bumps `ShadowEvaluationLog` epoch/clears files on `observe` OFF and numeric-log OFF, and `MuseOverlay.onDestroy` bumps epoch/clears files.

## 5. Work deletion and legacy reconciliation (PS-08)

- Durable `work_delete`/`entry_delete` markers survive process death and are applied at next `CompanionMemory` startup before ready; this closes the kill window for work deletions and legacy-migrated episodic rows whose work ID is empty (mapping `entry:<id> -> episodic id` is removed/deleted).
- `applyPendingDeletions` calls `deleteWork` for both title and stable work key and reconciles mapping entries whose Store row is absent/disabled on startup.
- `Store.deleteWorkEntries` forgets EventTimeline events, world-model log, autonomy state, knowledge index and diary references using both title and key; `MainActivity` also calls all surfaces with both values.
- **Not changed (larger schema change, documented for Phase 15 contract):** Store `entries` has no dedicated `work_key` column and `LegacyMemoryMigrator.toRequest` still cannot assign a work ID to old rows that never stored one; those legacy rows rely on mapping/entry-ID tombstones and title tagging. Persisting stable work IDs on every derived record/index is specified in `PHASE15_MEMORY_DELETION_CONTRACT.md`.

## 6. RR-03 contract tests (existing API path kept)

No second HTTP client and no bridge wiring were added. `Phase15ApiReliabilityContractTest` pins the active path:

1. **Privacy boundary:** `ApiPayload.build` omits screen/context without share consent, redacts screen/context/observe-preferences/autonomy context on share, preserves the live chat `user_input` byte-for-byte.
2. **Prefix cache:** `DeepSeekContextBridge.STABLE_SYSTEM_PREFIX` is 208 chars with SHA-256 `5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c`; `DeepSeekProtocol.request` is deterministic for identical inputs, places the system message first with that exact content, disables thinking by default, and uses the documented caps (550 non-stream, 1200 stream, 4096 thinking). `DeepSeekProtocol.deliberate` routing remains chat-only.
3. **Single-flight / existing route:** source contract asserts one `current` gate (`if (current != null)`, `current = job`, stale callbacks dropped), one `HttpURLConnection` implementation, no HttpClient/OkHttp, existing `DeepSeekProtocol.request` path, and no `DeepSeekContextBridge` reference in `Ai.java` or `MuseOverlay.java`.
4. **Budget & usage logging:** `UsageBudget` is constructed from the Store, `reserve()` precedes the request, `settle(reportedUsage, rejected, sent, ApiUsage.purpose(...), model)` runs in `finally`, `UsageBudget` uses `store.usageLog()` and inserts an `ApiUsage.call` row; unreported usage keeps the reservation. `CallBudget` rolling limit/backoff/busy/quiet/token-estimate behaviors are covered. The adapted runtime `ApiRouteEvalTest` and loopback fault probes (NET-01..05, API-01..03) pass with zero external/paid calls.

**RR-03 remains an explicit release gate for DISTILLED network enablement:** the bridge’s stable prefix still differs from `Ai.java`’s `PersonalityPromptAssembler.chatSystem` prompt, so enabling bridge calls requires a separate spec decision to unify the prompt prefix and route through `Ai.run` budgets/single-flight; it was intentionally not wired here.

## 7. Verification results (before → after)

| Check | Before (`9b9745e` / runtime `23bd0be`) | After (`4112641` / `e6c5a8d`) |
| --- | --- | --- |
| JVM unit suite | 119 classes / 623 tests / 0 fail | **123 classes / 645 tests / 0 fail / 0 error / 0 skipped** |
| Stock audit privacy probes | 4/4 pass (documents defects) | 4/4 fail (old residual behavior gone) |
| Adapted audit privacy probes (desired) | n/a | **12/12 PASS** |
| Runtime replay/fault suite (adapted MEM-02/MEM-03) | 28 tests pass with MEM-02/MEM-03 FAIL; 23/25 fault probes PASS | **28/28 tests PASS; 25/25 fault probes PASS** |
| MEM-02 | `recalled_after_restart=true; resurrected_pii=true` | `recalled_after_restart=false; queued_erase_lost_on_kill=false; resurrected_pii=false` |
| MEM-03 | `resurrected_work=true; bond=true; predictions=true` | `resurrected_work=false; bond=false; predictions=false; narrative_keys=` (empty) |
| 24h virtual co-viewing | pass | **pass** (`events=17280`, `safety_violations=0`, `max_queue=1`, `max_gate=6`) |
| 72h virtual fault stress | pass | **pass** (`events=51840`, `safety_violations=0`, `stop_resume_cycles=11`, `max_queue=1`, `max_gate=6`) |
| Dedicated emulator process-kill/restart | not available in prior task | **PASS** on `emulator-5582` (AVD `MuseCI10`): phase1 `Runtime.halt(0)` leaves marker, `pidof` empty; phase2 restart recovery `OK (1 test)` with no recallable memory and marker cleared |
| Existing `Phase14DeviceTest` on dedicated emulator | 3/3 pass historically | **3/3 OK** (`emulator-5582`) |
| `lintDebug` | 0 errors / 40 warnings | **0 errors / 40 warnings** |
| `assembleDebug` | success, 108,870,533 bytes | **success, 110,671,858 bytes**, SHA-256 `1df94a257639bcddae92eb374dc5d49ce152adf0e663fc19205e54373b961f3d` |
| `assembleDebugAndroidTest` | success | **success, 2,246,474 bytes**, SHA-256 `528d2f127f123de63f2fdd16908bb8db66c72fd93445fe87b118bb14379b74d3` |
| `compileReleaseJavaWithJavac` | success | **success** (release packaging/signing not executed) |

The opt-in device test `Phase15DeletionRestartDeviceTest` skips unless instrumentation argument `phase15Kill=1` is passed, so normal CI runs are unaffected. Commands are in `REPRODUCE_PRIVACY_FIX.md`.

## 8. Residual risks and unexecuted items

1. **Multi-process / external DB writers:** `deletion_state` and epoch guards are in-process SQLite cooperative controls. Another process or adb/root writer bypassing `Store` is out of contract (SQLite file itself is app-private). `secure_delete`/`VACUUM`/WAL checkpoint reduce residual bytes but are not a cryptographic flash-erase guarantee.
2. **Erase failure path:** if synchronous episodic erase or prefs `commit()` fails, `clearAll()` throws and leaves the durable marker; recovery retries on next open/use. A permanently failing/broken filesystem will keep failing closed (no recall) until storage is repaired; UI retry reports the failure.
3. **Wipe marker lifetime when no sink is attached:** if `Store.clearAll()` runs without a `CompanionMemory` sink (e.g., tests or very early startup), `episode_wipe_pending` remains until the next `CompanionMemory` init; recall paths fail closed via `CompanionMemory`. This is intentional.
4. **Legacy migrator work IDs:** as above, old migrated rows rely on entry tombstones/mapping rather than a persisted work-key column; fully ID-based work deletion needs the schema change in the Phase 15 contract.
5. **Store work deletion heuristic:** `NarrativeMemory.tagged(title, body)` still controls which Store rows are deleted; arbitrary user notes that mention a work without the `作品指定「…」` tag are not automatically deleted by work deletion (unchanged product rule; stable IDs specified for future records).
6. **Narrative consent withdrawal scope:** only story/relationship/prediction/world rows are deleted; diary, event timeline, autonomy/persona state and adaptation profile remain separate scopes. Broader consent-scope cascade is specified in the contract.
7. **Real device / soak:** Motorola edge 40 physical validation, full instrumentation suite, real OCR/ASR/WebP and thermal/battery measurements were not executed. Dedicated emulator (`emulator-5582`) was used for the process-kill/restart and Phase 14 device checks; shared `emulator-5556` was not used. No paid API calls were made.
