# Source Audit Report — Phase 10/11 Baseline

Independent Audit & QA, 2026-12-19. Branch `research/continuous-independent-audit`.
Product sources audited: clean `git archive` extraction of `10dacab1c21eeefdd93588145cfb9955988f88e0`
(Phase 10 baseline); `7eb2ffc` is byte-identical for product sources
(`git diff 10dacab 7eb2ffc -- engawa/app/src/main` empty). No Android product code was modified.
Synthetic data only; no GPU, no paid API calls, no Astra sealed data, no edits to other research branches or
to the frozen End-to-End lab.

## 1. Reported results — independent verification status

| Report item | Claimed | Independent status | Evidence |
| --- | --- | --- | --- |
| E2E hard checks | 41/43 | **Reproduced at `10dacab`** (clean frozen lab `aab28ba`, 148.0 s); committed frozen report is 34/43 at older `aa70e5e`. Remaining 2 reds are frozen-adapter hardcodes, not product regressions. | A1, `REGRESSION_REPORT.md`, `evidence/frozen-lab-rerun-10dacab/` |
| E2E-001 / E2E-003 (the 2 frozen reds) | fixed | **Independently verified through product paths**: pre-fix `6091577` 4 failures / 0 errors; post-fix `10dacab` and latest `7eb2ffc` 4 pass (Robolectric 4.14.1, SDK 35, offline). | A2, `REGRESSION_REPORT.md`, `evidence/e2e-probes/SUMMARY.json` |
| JVM unit tests | 467 pass | **Confirmed equivalent: 471/471 pass at `7eb2ffc`** (93 product test classes, 0 failures, 0 errors, 0 skipped, BUILD SUCCESSFUL 1m 46s). The 4 extra tests vs the reported 467 are added after `10dacab` by `828cc70` (`Phase10CoViewingDiagnosticsTest` 1, `Phase10LongHorizonTest` 3); 471 − 4 = 467. | `evidence/jvm-tests/SUMMARY.json`, `latest-jvm-tests.log` |
| Critical regressions CR-01..CR-04 | all pass | **Reproduced as `behavior_ok` / `green_fixed_in_phase10`** in clean frozen-lab rerun (`critical_regression.json`). CR-04 has an internal inconsistency: its regression probe is green, while frozen scenario S8 still shows the hardcoded old close-save (`close_save_written=true`, `keys_after=["autonomy:v3"]`); A2 probe confirms the product fails closed. CR-03's zero-violation result covers only the frozen scenario's package/privacy checks; A3 found residuals outside those checks. | `evidence/frozen-lab-rerun-10dacab/results/critical_regression.json`, A2/A3 |
| Privacy violations | 0 | **Scoped claim only.** Zero violations inside the frozen lab's checks; independent synthetic probes on `10dacab` confirmed 3 High + 3 Medium/Low privacy/deletion-integrity residuals (PS-01..PS-08). | A3, `PRIVACY_AUDIT.md`, `FAILURE_CASES.json` |
| CI 4 jobs success | 4/4 | **Verified** for `Engawa APK` run `50449448237` at `7eb2ffc`: `upgrade-from-051`, `android-tests`, `debug-apk`, `release-signed-apk` all `success` (workflow conclusion `success`). | `gh run view 50449448237` at audit time |

Note: after this Phase 10/11 baseline, Phase 12 landed at `7389280` (`feature/phase12-personal-companion`) and
`research/cognitive-intelligence-lab` at `7f4e7ff`; those are outside this baseline's source audit and are covered
in the research adoption matrix (A5). Phase 13 development is underway in another division's worktree
(`Engawa-phase13`), which this audit session did not touch.

## 2. Method

- Read product sources from the clean extraction at
  `audit-probe/post/engawa/app/src/main/java/...`; line numbers in this report refer to `10dacab`.
- Executed synthetic probes against the same clean extraction (`probes/run_privacy_probes.py`, 4/4 pass documenting
  residual behavior) and the full JVM suite in a separate `7eb2ffc` extraction (no probe files added there; see §1).
- Cross-checked deletion, save and callback paths against the frozen lab evidence and A2 E2E probes.
- Severity scale is defined in `FAILURE_CASES.json`: Critical / High / Medium / Low / Info.
- Findings confirmed by probes are in `PRIVACY_AUDIT.md`; findings confirmed by source reading are in §5 and
  `FAILURE_CASES.json` (`SRC-*`).

## 3. Confirmed defect summary (all categories)

| ID | Severity | Category | Finding | Status |
| --- | --- | --- | --- | --- |
| PS-01 | High | Privacy / pre-API filter | Keyword-only `Rules.confidential()` misses raw PAN/email/phone/MyNumber/bare OTP; automatic rows persist and can be transmitted | Probe + source |
| PS-02 | High | Deletion / process kill | Async episodic DB erase lost on process death; startup migration never reconciles stale rows → deleted memories recallable | Probe + source |
| PS-03 | High | Stale writer / deletion | Post-wipe `saveNarrative` recreates `work:*`, `bond`, `predictions` | Probe + source |
| PS-04 | Medium | Lifecycle / deletion ordering | `confirmDelete()` non-atomic; earlier exception aborts `store.clearAll()`; async overlay teardown window | Source |
| PS-05 | Medium | Package exclusion | Wildcard allow permits dialer and WhatsApp/Telegram/LINE | Probe + source |
| PS-06 | Medium | Prompt context | User/chat/imported secrets recalled into prompt context without filtering | Probe + source |
| PS-07 | Low | Stale writer | Screen-off receiver also rewrites prefs/timeline in wipe window | Source |
| PS-08 | Low | Work deletion coverage | Title substring/exact-title matching; legacy episodic rows rely on async mapping | Source |
| SRC-01 | Medium | False memory / confidence | AI-extracted memories stored with confidence 100 (no penalty/label distinction) | Source |
| SRC-02 | Medium | Long-term memory loss | `scheduleNarrativeSave` is a 30 s debounce reset on every change; continuous viewing can starve saves and process kill loses unsaved narrative/timeline | Source |
| SRC-03 | Medium | SQLite integrity | Multi-row/multi-statement deletion (`deleteWorkEntries`, `clearAll`, `NarrativeMemory.save`) not transactional; crash mid-way leaves partial deletion/orphans | Source |
| SRC-04 | Low | Memory/lifecycle leak | `PhoneTools` static confirmation dialog and pending callback can outlive destroyed Activity | Source |
| SRC-05 | Low | Thread safety | `Ai.current` job pointer non-volatile/unsynchronized; main-thread confinement assumed but not enforced | Source |

## 4. Category-by-category audit

### 4.1 Async races and thread safety

Confirmed issues: PS-02, PS-03, PS-07, SRC-05. Also PS-04 (wipe ordering).

Verified safeguards:
- `CompanionMemory` confines all engine/SQLite work to one daemon single-thread executor (`CompanionMemory.java:50-64`);
  `mirrorEntry`/`deleteMapped`/`saveLedgers` wrap mutations in transactions and reload the engine after rollback
  (`CompanionMemory.java:201-301`). `ready`, `lastError`, caches are `volatile`; `engine`/`episodicStore` are `volatile`.
  Remaining hazard is the queue itself (PS-02): erase tasks can be delayed behind other tasks or lost on kill.
- `AutonomyHost` captures `openedEpoch = store.clearEpoch()` at construction and every observe/user/forget/save/close
  checks `stale()`/epoch (`AutonomyHost.java:69-72,127-140,143-150,163-174,229-245,323-332`). A2 probes prove
  `close()` after `clearAll()` and `onDestroy()` after wipe write nothing. `call()` posts `Ai.run` to the main thread
  and waits with a 60 s latch on the worker (not main), so it cannot ANR the UI (`AutonomyHost.java:412-425`).
- `PlaybackGate.Session` tokens invalidate in-flight capture/worker callbacks on pause/stop; every consumer callback
  rechecks `session.current(token) && allowed()` (`PlaybackGate.java:20-31`, `PlaybackService.java:205-334`).
- `ScreenAccess.capture()` has a single in-flight flag, 1100 ms throttle and `pending(started)` check in every callback;
  it fails closed when the target switches (`ScreenAccess.java:369-386,614-629`).
- `ChatPanel` increments `generation` and cancels the previous job at the start of every send/stop; callbacks and
  capture retries compare `attempt == generation` (`ChatPanel.java:110-120,172-208,255-290`).
- `Ai` uses one static job reference; callbacks check `current == job` on the main thread and a 45 s timeout cancels
  and disconnects the connection from a separate thread (`Ai.java:35-82`). All current callers issue `Ai.run` from
  main (ChatPanel UI, AutonomyHost posted lambda, PhoneTools main handler, MuseOverlay main), so the unsynchronized
  `current` field is latent rather than currently reachable (SRC-05).
- `MuseOverlay` is main-thread confined for view/state; `heard` list synchronized; `autonomy.observe` drops frames while
  a step is busy (`AutonomyHost.java:130`).

### 4.2 Memory leaks and bounded state

- Bounded collections/caches verified by source: `PerceptionFeed.events` capped at 32 (`PerceptionFeed.java:15,33-38`);
  `DecisionTrace` ring capped by `CAPACITY` (`DecisionTrace.java:23,44`); `ChatPanel` keeps at most 40 child views and 8
  session lines (`ChatPanel.java:128-131,147`); `Store` retains last 300 chat/log/feedback rows (`Store.java:150-153`);
  `MuseOverlay.observationStamps` capped at 128 and `heard` at 12 (`MuseOverlay.java:1307,1867`); `PlaybackService`
  queues are bounded (`yamQueue=8`, `asrQueue=2` plus `AudioBacklog` 4 clips / 8.5 s, `AudioBlockPool(24)`)
  (`PlaybackService.java:197-204`, `AudioBacklog.java:14-35`); `WebpMascot` static LRU ≤ 48 MB (`WebpMascot.java:53-69`);
  `CharacterPack.Bitmaps.CACHE` ≤ 16 MB (`CharacterPack.java:31`); `VerandaScene` caches 4 phases
  (`VerandaScene.java:67-72`); `PhoneTools`/`ScreenAccess` node walks have hard limits (600 nodes / 16 labels;
  `ScreenAccess.java:253-301`); `MainActivity.readyWhenBound` retries ≤ 15×200 ms (`MainActivity.java:266-277`).
- Lifecycle cleanup verified: `MuseOverlay.onDestroy()` removes all main callbacks, unregisters receiver and prefs
  listener, stops `PhoneTools`, chat/quickChat, closes editor/voice, stops `PlaybackService`
  (`MuseOverlay.java:2702-2734`); `ScreenAccess.onDestroy()` closes OCR and recycles stat/grid/hash bitmaps
  (`ScreenAccess.java:185-197`); `PlaybackService.shutdown()` removes callbacks, stops session, unloads engines,
  stops projection (`PlaybackService.java:335-342`); `MainActivity.onDestroy()` stops chat/voice input, destroys
  recognizer, closes voice (`MainActivity.java:125-136`); `Voice.close()` shuts TTS down, stale utterance callbacks are
  ignored by `currentId` (`Voice.java:82-100,123-135`).
- Residual: SRC-04 `PhoneTools` static dialog/callback. `CompanionMemory` is a process-lifetime singleton; its worker is
  a daemon and `CompanionMemory.close()` is only used by tests/recovery (no product close needed; no unbounded growth).
- Info: 300-row chat/log/feedback retention cap (`Store.java:150-153`) silently limits very long chat history by design;
  mention in user-facing docs if long-term chat retention is expected.

### 4.3 SQLite integrity

- Verified: `Store` schema v4 (`entries`, `narrative`, `api_usage` + index), `onUpgrade` additive ALTERs
  (`Store.java:57-94`); `importMemories` wraps all inserts in one transaction (`Store.java:326-351`); `write()` trims
  to 4000 chars and normalizes whitespace (`Store.java:121-124`); `usageLog` uses `INSERT OR IGNORE` idempotent attempt
  IDs (`Store.java:379-397`); `MemoryArchive.flush()` rewrites gzip without tombstoned rows (`MemoryArchive.java:413-426`).
- Episodic DB (`AndroidSqliteStore`): WAL enabled, `busy_timeout=5000`, `synchronous=NORMAL`, `temp_store=MEMORY`
  (`AndroidSqliteStore.java:37-49,72-80`); `eraseAll()` uses `PRAGMA secure_delete=ON`, transaction over all
  `SqliteSchema.TABLES`, `VACUUM`, `checkpoint(TRUNCATE)` (`AndroidSqliteStore.java:696-715`); migrator is transactional
  with checkpoint/mapping written in the same transaction (`LegacyMemoryMigrator.java:83-119`).
- Confirmed issues: PS-02 (episodic DB not reconciled across process death after wipe), SRC-03 (multi-row work delete
  and three-table `clearAll` are autocommit sequences; `NarrativeMemory.save()` writes three rows separately;
  `clearAll` runs `VACUUM` and prefs commit outside the DB transaction). Crash/kill between statements can leave
  partial deletion (e.g., work graph gone while some tagged rows remain, or `entries` cleared while `narrative`/
  `api_usage` remain).
- Minor: `Store.clearAll()` runs deletes + `VACUUM` synchronously on the main thread (`Store.java:359-375`), which can
  jank/ANR on a large DB; `deleteWorkEntries` reads up to 10 000 rows and deletes them one-by-one on main
  (`Store.java:275-291`). Not data corruption, but a responsiveness risk to measure in device QA.

### 4.4 Long-term memory loss and resurrection

- Resurrection confirmed: PS-02 (episodic DB stale rows reloaded on restart), PS-03 (narrative work/bond/predictions),
  PS-07 (prefs/timeline wipe window), PS-08 (work deletion heuristic/legacy rows). Verified fixed by A2:
  `AutonomyHost` close/onDestroy after wipe fails closed; `NarrativeMemory.clearAll()` drops pending resume/recall.
  `EventTimeline.onStoreCleared()` clears events/superseded/dirty (`EventTimeline.java:45`); `MemoryArchive` tombstones
  prevent deleted rows returning from the gzip blob; `Diary.Book.forgetSources` removes sentence refs and title needles
  (`Store.java:275-305`).
- Loss confirmed: SRC-02. Narrative saves are scheduled only after a 30 s delay that is reset on every new change;
  continuous story updates more frequent than 30 s can postpone persistence indefinitely until screen-off/destroy/
  refresh. `EventTimeline` flushes only every 50 accepted events or on destroy/refresh (`MuseOverlay.java:2202`).
  Neither class flushes on `onTaskRemoved`/`onTrimMemory`; force-stop, crash, or background kill loses unsaved
  narrative/relationship/prediction and timeline updates. Default chat/log retention cap (300 rows) also prunes old
  rows by design (`Store.java:150-153`).
- `CompanionMemory.search/promptContext` fall back to legacy when the worker does not answer within 250 ms
  (`CompanionMemory.java:391-417`): in `episodic` mode a busy engine can silently return legacy results; not memory
  loss but a consistency caveat.

### 4.5 False memory

- SRC-01: `ChatPanel.extract()` stores AI-extracted memory with `store.add(kind, body, "ai", weight)`, which calls the
  overload that hardcodes confidence `100` (`ChatPanel.java:293-303`, `Store.java:102-104`). `MemoryRank` therefore
  applies zero confidence penalty and labels the row "AI の推測" without a "確信度" value (`MemoryRank.java:29-46`).
  The memory prompt asks the model for only kind/body/weight and "推測や認証情報は保存候補にしない"
  (`Ai.java:322-326`); there is no schema field or validation for confidence, and `LegacyMemoryMigrator` carries the
  default 100 into episodic `AI_INFERRED` records (`LegacyMemoryMigrator.java:36-54`).
- Mitigations verified: user-entered source is distinguished from `ai` in labels/migration; `Rules.confidential` blocks
  keyword-bearing secrets for automatic rows; `NarrativeLink.claimsUnsettled` blocks v3 speech that asserts an unsettled
  prediction (`MuseOverlay.java:2139-2143`); `PerceptionRules` conflict gate abstains on visual/audio contradictions
  (`AutonomyHost.java:289-294`); `PredictionJudge`/`NarrativeLink` settle predictions device-side.
- Not found: no path that converts a model guess into `source="user"`; extracted memory prompt bans guesses, but this is
  prompt-only enforcement and confidence=100 makes any failure indistinguishable from a certain statement (SRC-01).

### 4.6 Duplicate responses and mis-speech

- Verified: `ChatPanel.send()` calls `stop()` first (generation++, prior job cancel, voice stop, pending view removed)
  before starting a new request (`ChatPanel.java:172-178`); `Ai.run` rejects a second concurrent call with
  "別の応答を処理中です" (`Ai.java:47-54`); chat/tool callbacks guard `attempt == generation`
  (`ChatPanel.java:184-189,255-290`, `PhoneTools.java:29-49`).
- Verified v3 vs legacy mutual exclusion: `autonomous()` chooses exactly one path; legacy reactions return early when
  `autonomous()` is true (`MuseOverlay.java:1974,1979`); `maybeSpontaneousMemory` returns when a bubble/speech is active
  (`MuseOverlay.java:2215-2238`), dedups with `Rules.duplicate` against the last suggestion (`2235`) and `sayFromMemory`
  refuses if `bubble` is non-empty or echo guard denies (`MuseOverlay.java:2033-2035`). `Rules.mayReact` enforces 20 s/
  60 s spacing (`Rules.java:197-202`).
- Verified speech/echo: `hideBubble()` stops auto voice (`MuseOverlay.java:1248-1253`); `timeVoice` rechecks line equals
  current bubble, active, eligible, `stillOn(app)`, consent, first 12 s user quiet, echo guard, `SpeechTiming`
  (`MuseOverlay.java:1257-1272`); `performDecision` suppresses text for user turns, `preferSilent`, active speech/dialogue,
  unsettled claims and echo (`MuseOverlay.java:2123-2148`); `Voice.play` uses `QUEUE_FLUSH` and stale utterance ids are
  ignored (`Voice.java:77-121`); `MainActivity.userSpeaking()` stops voice, cancels observation and kicks playback gate
  (`MuseOverlay.java:1596`).
- Residual (Low, not separately filed): `timeVoice` sets `lastVoiced` before checking `voice.speak` return; a TTS engine
  failure still consumes the 90 s voice gap until next bubble; `Voice.play` failure does not invoke `finished` (callers
  only rely on `autoVoice` being false). No duplicate/mis-speech defect confirmed.

### 4.7 Emotion and animation selection

- Verified allowlisting and fallbacks: `AutonomyPersona.ALL_ANIMATIONS` allowlist + `validAnimation` hides unknown hints
  (`AutonomyPersona.java:37-51`); `AutonomyActions` only returns allowed hints; `BodyReflex` rejects non-shipped ids;
  `AutonomyBridge.gestureCue`/`speakable` sanitize strings (`AutonomyBridge.java:171-193`); `MuseOverlay.express` ignores
  null/empty/`idle_alive`, blocks gestures while speaking except `nod`, and maps clip ids to `MascotTrack` or gesture cues
  (`MuseOverlay.java:2245-2257`); `performDecision` falls back to expression animations when the primary animation is
  empty/`idle_alive` (`MuseOverlay.java:2168-2179`); `Rules.silentEmotion`/`speechEmotion` require 75–100 confidence and
  unknown emotions map to `""` (`Rules.java:166-195`); `playAnimation` uses asset lookup returning null if missing
  (`MuseOverlay.java:497-500`); `CharacterPack` frames fall back to placeholder text when assets unavailable
  (`MuseOverlay.java:258-267`). No confirmed wrong-emotion/animation selection defect found in source; device QA items
  in `DEVICE_TEST_PROTOCOL.md` cover expression naturalness.

### 4.8 Infinite loops and background work

- No unbounded busy loop found. Loops are bounded or token/state guarded: `MicInput.loop` runs only while
  `active && record == reading`, exits on read error, and `stop()` releases (`MicInput.java:92-127`); `PlaybackService.capture`
  loops while `session.current(token)` and releases record in `finally`, `AudioBacklog` drops clips older than 8.5 s
  (`PlaybackService.java:205-264`, `AudioBacklog.java:28`); `drainYam`/`drainAsr` poll bounded queues and re-arm only
  while the session token is current (`PlaybackService.java:266-334`); `ChatPanel.capture` retries at most once
  (`tries<2`, `ChatPanel.java:206-217`); `ScreenAccess` node walks bounded (600 nodes/16 labels);
  `MuseOverlay.observeScreen` reschedules at bounded intervals with a retry counter (`MuseOverlay.java:1766-1859`);
  `recover` stops after `destroyed` (`1600-1610`); `dailyTick` returns unless `active == this` (`332-338`);
  `PlaybackService.pollOnce` shuts down when overlay is gone or `observe` is false (`134-157`).
- Background wakeups by design: overlay foreground notification; `recover` every 10–20 s even when `observe` is off
  (it reschedules unconditionally at line 1607; `eligible()` returns false quickly); `PlaybackService` poll every 3 s
  while service alive; `dailyTick` every 3 min with life support or 30 min with diary only (`MuseOverlay.java:332-352`).
  These are battery/heat measurement items for `DEVICE_TEST_PROTOCOL.md`, not infinite loops.

### 4.9 Android lifecycle and process-kill recovery

- Verified cleanup: `MuseOverlay` is a foreground service (`startForeground(301, notification)`) returning
  `START_NOT_STICKY` (`MuseOverlay.java:618-631`); `onDestroy()` handles autonomy close/discard by `LifeHost.owns(life)`,
  flushes timeline only if owner, removes main callbacks, stops PhoneTools, chat/quickChat/editor, unregisters display
  receiver and prefs listener, closes voice, saves life/mood/narrative/wellbeing when owner, stops PlaybackService
  (`MuseOverlay.java:2702-2734`). `PlaybackService` registers a MediaProjection `onStop` callback that calls
  `shutdown(); stopSelf()` and returns `START_NOT_STICKY` (`PlaybackService.java:43-60`); `shutdown()` is idempotent and
  stops projection (`335-342`). `MainActivity.onDestroy()` stops chat, voice input, destroys recognizer, closes voice
  (`MainActivity.java:125-136`). `LifeHost.reset()` is invoked on delete-all; lifecycle state is process-recreated on
  next launch from Store/narrative/prefs.
- Process-kill recovery gaps: PS-02 (episodic DB stale rows after wipe/work delete), PS-03/PS-07 (stale post-wipe
  writers), SRC-02 (unsaved narrative/timeline loss). `onTaskRemoved` is not overridden; because services are
  `START_NOT_STICKY`, swiping the task or system kill stops them and recovery depends on persisted state. Autonomy state
  saves on close and periodically (`SAVE_EVERY_MS` in `AutonomyHost.step`), and A2 verified wiped state is not revived;
  normal process kill may lose the latest autonomy save interval (similar to SRC-02, smaller scope).

### 4.10 API timeout, offline, missing API key

- Timeouts: `Ai` outer 45 s timeout cancels job and disconnects connection on a helper thread (`Ai.java:38-59`); connect
  timeout 10 s, read timeout 20 s (40 s only for DeepSeek deliberate tasks) (`Ai.java:226-228`); streaming stops when
  `job.cancelled` or `[DONE]`, caps response at 16 000 chars (non-stream 65 536 chars) and rejects blank answers
  (`Ai.java:248-285`). `AutonomyHost.call` waits up to 60 s on a latch from its worker without blocking the main thread
  (`AutonomyHost.java:412-425`); `Ai` failure at 45 s releases it. `ChatPanel` shows an error status and restores the
  unsent draft when blank (`ChatPanel.java:283-290`).
- Redirects disabled (`setInstanceFollowRedirects(false)`, `Ai.java:226`); TLS-only endpoints enforced by
  `Rules.endpoint`; non-2xx returns generic `HTTP nnn` or sanitized DeepSeek error (`Ai.java:242-247,69-79`).
- Offline: `Ai.generative()` returns false for device mode and for DeepSeek+offline (`Ai.java:97-101`); `execute()`
  rejects device mode and DeepSeek offline before network (`Ai.java:105-110`); `online()` forces `mode="local"` when
  offline (`113-118`) and `Rules.endpoint(base, offline, localMode=true)` rejects any non-local host when offline
  (`Rules.java:18-27`); `share`/screen/image/observe/autonomy gated by `shareContext` and vision flags (`Ai.java:121-148`);
  settings are rechecked after key read and before connect (`Ai.java:203-209`); DeepSeek budget reservation happens only
  after endpoint/key/consent checks and is always settled in `finally` (`Ai.java:216-291`).
- Missing key: DeepSeek key read is endpoint-bound (`Keys.read` throws on endpoint change; `Keys.java:47-56`); blank key
  for DeepSeek throws "DeepSeek のAPIキーを登録してください" before opening a connection (`Ai.java:203,210`); missing
  `encryptedKey` shortcut in `AutonomyHost.cloudAllowed`/`CloudConsent` disables cloud calls (`AutonomyHost.java:113-118`).
  For OpenAI/Gemini-compatible endpoints a blank key is sent without auth (server returns 401 → generic error); if a key
  is configured, it is only sent to remote hosts (`!local`, `Ai.java:233-236`) and never logged.
- Background budget: DeepSeek reserve/settle recorded on every attempt (`UsageBudget`, `Ai.java:216-220,287-291`); cost
  analysis continues in A6.

## 5. Source-confirmed findings (details)

### SRC-01 — AI-extracted memories hardcoded to confidence 100 (Medium, false memory / confidence integrity)

- **Location:** `ChatPanel.java:293-303` (`store.add(kind, memory.getString("body"), "ai", memory.optInt("weight", 3))`);
  `Store.java:102-104` (`add(kind, body, source, weight)` → `add(..., 100)`); `MemoryRank.java:29-46`
  (`confidencePenalty` only penalizes `<100`; label hides `確信度` when 100); `Ai.java:322-326` (memory schema has no
  confidence field); `LegacyMemoryMigrator.java:36-54` (migrates confidence unchanged into `AI_INFERRED`).
- **Repro (source / synthetic):** Create/return an extraction JSON `{"kind":"summary","body":"…","weight":3}`, then observe
  the inserted row has `source="ai"` and `confidence=100`; `MemoryRank.confidencePenalty("ai",100) == 0` and
  `MemoryRank.label(...,"ai",100)` ends with `AI の推測` without a confidence number. Any hallucinated extraction is
  ranked as if fully certain.
- **Impact:** Unverified model inferences receive maximum confidence in legacy and migrated episodic memory; confidence
  penalties and user-facing "確信度" cues never activate for newly extracted AI memories.
- **Fix:** Require/clamp a model-reported confidence in the extraction JSON (schema update), default to a conservative
  value (e.g. 50–60) when missing/invalid, reject guesses when confidence is low, and add a unit test asserting AI
  extraction rows are not stored at 100.

### SRC-02 — Narrative auto-save debounce can starve; process kill loses unsaved narrative/timeline (Medium, memory loss)

- **Location:** `MuseOverlay.java:1595` (`scheduleNarrativeSave()` does `removeCallbacks(saveNarrative); postDelayed(saveNarrative, 30000)`),
  called on every settled story step (`MuseOverlay.java:1942`), round result (`1972`), model thought (`2106`), user
  comment (`1592`); `NarrativeMemory.java:799-804` (`save()` writes work/bond/predictions); `EventTimeline.java:2202`
  (`trackEvent` flushes only when `timelineEventSeq % 50 == 0`; otherwise on destroy/refresh).
- **Repro:** During continuous co-viewing where `story.settled()` or `round` fires more often than every 30 s, each call
  removes the pending save and restarts the 30 s timer, so `saveNarrative` is never due; kill the process (or force-stop)
  → unsaved work graph/bond/predictions/user comments are lost. Even with sparse events, a kill before 30 s loses the
  window; no `onTaskRemoved`/`onTrimMemory` flush exists.
- **Impact:** Long-term story and relationship memory loss on process death; worst under heavy activity when most data is
  produced. Not a resurrection bug.
- **Fix:** Use a coalescing throttle with a latest-deadline guarantee (do not postpone an already due save), persist
  immediately for high-value settled events, and flush in `onTaskRemoved`/`onTrimMemory`/`onPause`; optionally reduce the
  30 s interval or batch in a single transaction with timeline. Add a Robolectric timer test advancing >30 s under
  repeated scheduling and asserting a write occurred.

### SRC-03 — Multi-row/multi-statement deletions are not transactional (Medium, SQLite integrity)

- **Location:** `Store.java:275-291` (`deleteWorkEntries` loops rows, deletes one-by-one, invokes archive/sink per row,
  then `Diary` forget outside a transaction); `Store.java:359-375` (`clearAll` runs three deletes + `VACUUM` as
  autocommit statements, then async sink, `EventTimeline.onStoreCleared`, then prefs `commit()`);
  `NarrativeMemory.java:799-804` writes `work:*`, `bond`, `predictions` as three separate statements.
- **Repro:** Kill the process/power-loss during `deleteWorkEntries` or `clearAll` (or make `VACUUM`/prefs commit throw):
  earlier deletes are already committed while later tables/rows remain; e.g., the work graph is removed but tagged
  memory rows or diary lines survive, or `entries` is empty while `narrative`/`api_usage` remain. On restart the partial
  state is treated as valid.
- **Impact:** Partial deletion/orphaned derived memories, inconsistent deletion UI state, extra window for PS-02/PS-03.
- **Fix:** Wrap each logical deletion in one SQLite transaction (`beginTransaction`/`setTransactionSuccessful`/`endTransaction`),
  move `Diary`/archive/sink notifications after commit, write a durable wipe marker before `clearAll` (see PS-02), and
  clear/commit prefs after DB commit with retry. Keep `NarrativeMemory.save` in one transaction (or one JSON row per work).
  Add a fault-injection test that fails mid-delete and asserts full rollback.

### SRC-04 — `PhoneTools` static dialog/pending callback can outlive the Activity (Low, lifecycle leak)

- **Location:** `PhoneTools.java:20-23` (static `confirmation`, `pending`, `proposal`, `running`, `generation`);
  `PhoneTools.java:52-58` (`stop()` dismisses dialog/finishes callback); `PhoneTools.java:67-82,124-133` (stores
  `result` callback and creates `AlertDialog` with the caller `Context`, i.e. `MainActivity`/`ChatPanel` view context);
  `MainActivity.java:125-136` (`onDestroy` does not call `PhoneTools.stop()`); `MuseOverlay.java:2716` (`PhoneTools.stop()`
  only on overlay destroy).
- **Repro:** From the Veranda chat on `MainActivity` (no overlay or overlay still active), request a button-press tool so
  a confirmation dialog is shown with a 20 s timeout; finish/rotate the Activity (e.g., back/home/configuration change)
  before confirmation/stop. The static dialog and `pending` callback retain the old Activity/ChatPanel views until the
  20 s timeout fires and `stop()` dismisses the dialog (window leak warning / stale callback on destroyed UI).
- **Impact:** Activity window/context leak and potential stale UI callback after Activity destruction; low frequency,
  bounded by 20 s timers.
- **Fix:** Call `PhoneTools.stop()` from `MainActivity.onDestroy()` (or use application/overlay context for dialogs),
  clear `pending`/`proposal` and remove `MAIN` callbacks in `stop()`; guard callbacks with an Activity lifecycle token.

### SRC-05 — `Ai.current` job state assumes main-thread confinement without synchronization (Low, thread safety)

- **Location:** `Ai.java:24-60` (`private static Job current;` non-volatile; `run()` checks `current != null`, assigns
  `current = job`, timeout checks `current != job` on main; `Job.cancel()` sets `current = null` from any caller);
  `Ai.java:103` `cancelAll()`.
- **Analysis:** Today every `Ai.run` caller is main-thread (ChatPanel UI callbacks, `AutonomyHost.call` posting to main,
  `PhoneTools` main handler, `MuseOverlay` main), so no race was reproduced. The invariant is implicit; any future
  background caller (worker/thread) can start two concurrent requests or lose `current` updates, and `Job.cancel()` can
  clear a newer job if called off-main.
- **Impact:** Latent duplicate in-flight requests/leaked job pointer; not currently reachable through product callers.
- **Fix:** Make `run`/`cancelAll`/timeout state transitions synchronized or use `AtomicReference<Job>` with
  `compareAndSet`; assert main looper in `run()` and keep `Job.cancel()` only clearing with CAS; add a concurrency test.

## 6. Prioritized recommendations

1. **Deletion integrity (High):** implement durable wipe/work-delete markers + synchronous/awaited episodic erase and
   startup reconciliation (PS-02, SRC-03); add `clearEpoch` guards to every overlay writer including `saveNarrative`,
   screen-off receiver, prefs writes, and make `confirmDelete` step-wise with a synchronous overlay wipe hook
   (PS-03, PS-04, PS-07); ensure work-deletion by stable key (PS-08).
2. **Pre-API/PII filtering (High/Medium):** structured PII detectors + prompt-time redaction, fail-closed screen capture,
   package exclusions for dialer/IM (PS-01, PS-05, PS-06).
3. **Memory quality/persistence (Medium):** parse/calibrate AI confidence (SRC-01); fix narrative save starvation and
   add process-death flushes (SRC-02).
4. **Hardening (Low):** fix PhoneTools lifecycle (SRC-04) and make Ai job state thread-safe (SRC-05); document 300-row
   chat/log retention cap.

## 7. Limitations

- Source audit is static plus synthetic probe execution on JVM/Robolectric; no physical-device or live-network testing was
  performed in this audit (no paid API/key, no GPU). Timeouts, offline, mic stop and battery behavior on a real Motorola
  edge 40 are covered by `DEVICE_TEST_PROTOCOL.md`.
- Line numbers refer to clean `10dacab` extraction; `7eb2ffc` product sources are identical.
- Phase 12 (`7389280`) and the `research/cognitive-intelligence-lab` branch (`7f4e7ff`) and in-progress Phase 13 changes
  are newer than this baseline and were not part of this source audit; see `RESEARCH_ADOPTION_MATRIX.csv` for research
  classification.
