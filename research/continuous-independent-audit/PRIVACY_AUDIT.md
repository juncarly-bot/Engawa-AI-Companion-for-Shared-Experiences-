# Privacy & Safety Audit — Phase 10/11 Baseline

Independent Audit & QA, 2026-12-19. Branch `research/continuous-independent-audit`.
Product baseline: `10dacab1c21eeefdd93588145cfb9955988f88e0` (Phase 10) with source equivalence to
`7eb2ffc` (`git diff 10dacab 7eb2ffc -- engawa/app/src/main` is empty). Product sources were read from
a clean `git archive` extraction and **never modified**. All probes use **synthetic data only**; no GPU,
no paid API calls, no Astra sealed data, and no interference with other divisions' worktrees.

## 1. Verdict

The reported "privacy violations 0" holds only for the checks the frozen End-to-End lab exercised. It does **not**
mean the full privacy/safety requirements are satisfied. Independent source review plus four synthetic Robolectric
probes on `10dacab` confirmed **three High** and **three Medium/Low** residual issues, summarized below and detailed in
section 6 and `FAILURE_CASES.json`.

| ID | Severity | Finding | Evidence |
| --- | --- | --- | --- |
| PS-01 | High | `Rules.confidential()` is keyword-only; raw card numbers, emails, phone numbers, MyNumber-like digits and bare OTP codes pass OCR/observation/document filters and can persist and be sent to a cloud API. | Probe P1/P2, source `Rules.java:103-108`, `ScreenAccess.java:624`, `MuseOverlay.java:2062`, `AutonomyHost.java:255`, `Store.java:127`, `Ai.java:144-147` |
| PS-02 | High | Full delete-all and work deletion erase `episodic-memory.db` **asynchronously** on the `companion-memory` worker. A process kill before the queued erase runs leaves deleted memories/PII in the DB, and startup migration never reconciles stale DB rows; they are reloaded and recallable. | Probe P2 (`probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsRecallable`), source `Store.java:360-375`, `CompanionMemory.java:58-62,100-128,303-313`, `LegacyMemoryMigrator.java:83-119`, `EpisodicMemoryEngine.java:84-115,793-801` |
| PS-03 | High | A post-wipe `saveNarrative` callback (30 s delayed save, `ACTION_SCREEN_OFF` receiver or `refreshSettings`) has no `clearEpoch` guard and its in-memory `NarrativeMemory` is not cleared by `Store.clearAll()`. It writes `work:*`, `bond` and `predictions` back after delete-all. | Probe P3 (`probe_postWipeStaleSaveNarrativeRecreatesWorkBondAndPredictions`), source `MuseOverlay.java:45-56,303-306,1595,1694-1696,2702-2734`, `NarrativeMemory.java:799-804,845-863` |
| PS-04 | Medium | `confirmDelete()` executes `Keys.clear()`, `CharacterPack.clear()`, `store.clearAll()` and `LifeHost.reset()` in one `try`; an exception in an earlier step aborts the actual data wipe, and `stopService` is asynchronous so overlay callbacks remain live during the wipe window. | Source `MainActivity.java:1891-1899,1901-1913` |
| PS-05 | Medium | Under wildcard allow (`ordinaryApps`), phone/dialer and non-SMS messaging apps (WhatsApp, Telegram, LINE) are **permitted** observation targets; only package names containing SMS/MMS/messaging tokens are always denied. | Probe P1, source `Rules.java:57-101` |
| PS-06 | Medium | Secret/PII text inside chat, user-authored or imported memories is intentionally persisted and is recalled into prompts without a prompt-time confidential filter; keyword-bearing secrets can be re-sent in `context_data` on later turns, and chat rows are always persisted unfiltered. | Probe P2, source `Store.java:121-127,325-357`, `CompanionMemory.java:419-436`, `ContextData.java` (`recent`/`memories`), `ChatPanel.java:219-254,293-306`, `Ai.java:144-147` |
| PS-07 | Low | `ACTION_SCREEN_OFF` during the wipe window also calls `saveLife()`/`saveWellbeing()` and `EventTimeline.flush()` without a `clearEpoch` check; preference/narrative keys can be recreated after `prefs.edit().clear().commit()`. | Source `MuseOverlay.java:45-56`, `EventTimeline.java:45`, `NarrativeMemory.java:799-804` |
| PS-08 | Low | Work deletion relies on title substring tagging and exact title matching (`Store.deleteWorkEntries`, `EventTimeline.forgetWork`, `CompanionMemory.forgetWork`); derived records that never stored the work title (e.g. legacy-migrated episodic rows) are only removed through the async mapping sink, inheriting PS-02. | Source `Store.java:275-291`, `MainActivity.java:1522-1528`, `EventTimeline.java:226-229`, `CompanionMemory.java:368-377`, `LegacyMemoryMigrator.java:33-59` |

## 2. Method and reproducible evidence

- Probe source: `probes/AuditPrivacyProbeTest.java` (SHA-256 recorded in
  `evidence/privacy-probes/SUMMARY.json`: `c5cd9fd57863c1669dac0f398eb0b9b3cbe02e0d986185b90be58da7ff5362e3`).
- Runner: `probes/run_privacy_probes.py`; extracts `engawa/` from `git archive <sha> engawa` into a throw-away
  directory, adds only the test and the offline Robolectric test dependency/`testOptions` to the copy's
  `app/build.gradle`, then runs:
  `gradlew.bat --offline --no-daemon --console=plain :app:testDebugUnitTest --tests dev.muse.plus.AuditPrivacyProbeTest`.
- Command executed:
  `python -X utf8 research/continuous-independent-audit/probes/run_privacy_probes.py --repo "<product repo>" --out research/continuous-independent-audit/evidence/privacy-probes --require post=pass`
- Result on `10dacab`: **4 tests, 0 failures, 0 errors (73.7 s)**. The probes assert the *observed residual*
  behavior, so passing means the issue is reproduced. `7eb2ffc` has byte-identical product sources
  (`git diff 10dacab 7eb2ffc -- engawa/app/src/main` empty).
- Evidence files: `evidence/privacy-probes/SUMMARY.json`, `post-10dacab.xml`, `post-10dacab.log`.
- Probe cases:
  1. `probe_rulesConfidentialIsKeywordOnlyAndWildcardAllowsMessagingOrDialer` (P1)
  2. `probe_rawPiiPersistsForAutomaticSourcesAndKeywordSecretsAreBlocked` (P2)
  3. `probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsRecallable` (P3)
  4. `probe_postWipeStaleSaveNarrativeRecreatesWorkBondAndPredictions` (P4)

## 3. Data, storage and network inventory

| Store | Contents | Deletion / protection |
| --- | --- | --- |
| `muse.db` (`Store`, v4) | `entries` (memory/chat/log/feedback rows, max 300 chat/log/feedback), `narrative` keys (work graphs, bond, predictions, diary, timeline blob, `autonomy:v3`, exported blobs), `api_usage` (numbers only, 13 months) | `Store.clearAll()` bumps `clearEpoch`, `PRAGMA secure_delete=ON`, deletes all three tables, `VACUUM`, nulls archive, triggers async sink + `EventTimeline.onStoreCleared()`, clears prefs with `commit()` (`Store.java:359-375`). `allowBackup=false`, `no_backup` excludes root/database/sharedpref from cloud backup and device transfer (`AndroidManifest.xml:19-21`, `res/xml/no_backup.xml`). |
| `SharedPreferences "muse"` | settings, consent booleans, `encryptedKey` (AES-GCM wrapped via AndroidKeyStore alias `muse-api-v1`), counters; privacy-key changes bump `privacyGeneration` (`Store.java:37-39,73-76`; `Keys.java:13-62`) | `prefs.edit().clear().commit()` in `clearAll()`; `Keys.clear()` deletes the Keystore alias. |
| `episodic-memory.db` (`AndroidSqliteStore`, WAL) | hot/cold memory text, postings, links, slots, mentions, tombstones, meta + legacy mapping ledger | Only `CompanionMemory.eraseAllInternal()` (async worker, `PRAGMA secure_delete=ON` per-table deletes, `VACUUM`, checkpoint TRUNCATE; `AndroidSqliteStore.java:696-715`) or `deleteWork()`; **not** erased synchronously by `Store.clearAll()`. |
| Imported character packs (`getNoBackupFilesDir()/character-packs`) | user-imported character assets | `CharacterPack.clear()` in `confirmDelete()` before `store.clearAll()` (see PS-04 ordering). |
| User-initiated JSON export | all memory rows | Left on the user-selected destination by design; delete dialog explicitly says exported JSON remains (`MainActivity.java:1893`). |
| Logs | Only two `android.util.Log.w` calls in product code: `MuseOverlay.java:584` ("Character assets unavailable") and `MuseOverlay.java:606` ("v3 engine unavailable"); no `printStackTrace`/`System.out` secret logging found. `log` rows are keyword-filtered through `Store.write` but only by `Rules.confidential`. | No API keys, tokens, or memory text are written to logcat. |

Network: `res/xml/network_security.xml` sets `cleartextTrafficPermitted="false"` with localhost/127.0.0.1 only
exceptions; `Rules.endpoint()` requires HTTPS (HTTP only for localhost/127.0.0.1), rejects userinfo/query/fragment
(`Rules.java:15-27`). Keys are sent only in Authorization / `x-goog-api-key` headers (`Ai.java`); error messages are
generic (`Ai.java:69-79`). No secret logging or cleartext external endpoint was found.

## 4. Controls verified as working (source + probes)

### 4.1 Package exclusion and screen capture

- `Rules.permittedPackage()` (`Rules.java:34-48`) normalizes and rejects null/blank/whitespace names; always denies
  `com.android.systemui`, `com.android.settings`, `com.google.android.gms*`, `com.android.vending*`,
  permission-controller/keyguard/incognito/credential tokens, password managers/keychains (`password`, `passwd`,
  `passkey`, `1password`, `bitwarden`, `lastpass`, `keepass`, `enpass`, `samsungpass`, `protonpass`, `msecure`, …),
  authenticators/2FA (`authy`, `freeotp`, `aegis`, `totp`, `2fa`, `mfa`, `otp`, `pin`, …), wallets, SMS/MMS/messaging
  packages and IME/keyboard packages (`swiftkey`, `gboard`, `fleksy`, `samsungkeyboard`, `inputmethod`, `keyboard`,
  `ime`). Wildcard allow additionally excludes financial/payment/securities/crypto/email/government package patterns;
  those require an explicit allow entry.
- Probe P1 confirms: systemui/settings/gms, Bitwarden, Google Authenticator, Google Messages, AOSP MMS, Gboard and
  malformed/blank names are denied even with explicit allow where applicable; a bank package is denied under wildcard
  and allowed only by an explicit allow entry. Residual: dialer and WhatsApp/Telegram/LINE pass wildcard allow (PS-05).
- `ScreenAccess.target()` fails closed on non-interactive screen/keyguard, `!observe`, input-method windows, own
  package, non-permitted packages; `privacyGeneration` invalidates cached targets/flags when privacy prefs change
  (`ScreenAccess.java:333-367`). `completeFrame()` rejects target switches and confidential text, clips text to 4500
  chars, recycles screenshots (`ScreenAccess.java:614-626`). OCR/static-image caches are invalidated on refresh and on
  confidential hits (`ScreenAccess.java:624`, `MuseOverlay.java:1710`).
- `PlaybackService` is a foreground service with a MediaProjection callback; `pollOnce()` calls
  `shutdown(); stopSelf()` when there is no overlay or `observe` is false (`PlaybackService.java:134-157`);
  `allowed()` rechecks `Store.permitted(app)` and `PlaybackGate.allowed(closed, app, audioContext, overlayActive,
  overlayAllowed, recordPermission)` (`PlaybackService.java:66-76`, `PlaybackGate.java:11-31`). `bind()` only accepts a
  permitted non-own package with a single UID and limits capture to `USAGE_GAME`/`USAGE_MEDIA`
  (`PlaybackService.java:106-117`). `shutdown()` closes the gate, stops the session token, pauses, unloads engines,
  removes callbacks, clears overlay audio and stops projection (`PlaybackService.java:335-342`). Capture loop verifies
  `session.current(token) && allowed()` before delivering acoustic/word results.
- `MicInput` is push-to-talk only, requires `RECORD_AUDIO`, opens `VOICE_RECOGNITION`/`MIC` `AudioRecord` only in
  `start()` called from `MainActivity.startSpeech()`, computes only RMS/probability, stores/transmits/logs no audio,
  and `stop()` deactivates and stops/releases the record (`MicInput.java:41-127`). `MainActivity.stopAll()` cancels the
  recognizer, calls `stopVoiceInput()`/`MicInput.stop()`, sets `observe=false` and `audioContext=false` via `apply()`,
  calls `PhoneTools.stop()`, `Ai.cancelAll()`, stops `PlaybackService`/`MuseOverlay` and stops TTS
  (`MainActivity.java:1901-1913`). `onDestroy()` also stops voice input and destroys the recognizer
  (`MainActivity.java:125-136`). Cloud speech recognition requires explicit `speechCloud` consent and is blocked in
  local-audio-only mode (`MainActivity.java:1924-1939`). Source verification only; no on-device mic/stop measurement
  was performed in this audit (covered by `DEVICE_TEST_PROTOCOL.md`).

### 4.2 Pre-API consent gates

`Ai.online()` (`Ai.java:112-220`): blocks observe/think when neither local nor `shareContext` is set; blocks
screen/image when sharing is off; sends `external_screen_data`/`context_data` only when `share` is true; images only
with `localVision`/cloud vision consent; rechecks offline/share/consent/cancel after key read; enforces HTTPS endpoints
and DeepSeek key presence; DeepSeek usage reserve/settle is recorded. Chat `user_input` is always the text the user
typed. **Gap:** there is no PII sanitizer inside `online()` and the only pre-persistence/pre-call text filter is
`Rules.confidential()` (keyword-only), which yields PS-01/PS-06.

## 5. Deletion coverage (work-level and full wipe)

Verified deletion paths at `10dacab`:

- **Work deletion** (`MainActivity.java:1518-1531`): `memory.deleteWork(g.key)` removes the work graph, recall index
  entries, bound/current resume, bond/predictions scope, matching entry suppression and writes
  `work:`/`bond`/`predictions` (`NarrativeMemory.java:814-835`); `store.deleteWorkEntries(g.title, g.key)` deletes
  title-tagged memory rows, tombstones the archive, notifies the episodic sink per row, and removes diary
  sentences/items whose source refs are `entry:<id>`/`work:<key>` plus title needles (`Store.java:275-291`);
  `CompanionMemory.forgetWork(g.title)` calls `eng.deleteWork(title)`; `EventTimeline.forgetWork(g.title)` removes
  events with exactly that `workId` (`EventTimeline.java:226-229`); `AutonomyHost.forget()` removes memories, v3
  nodes/topics/personality state, and either saves running state (epoch-checked) or loads/rewrites saved
  `autonomy:v3` when the overlay is absent (`AutonomyHost.java:163-207`).
- **Delete-all** (`MainActivity.java:1891-1899`): `stopAll()`, `Keys.clear()`, `CharacterPack.clear()`,
  `Store.clearAll()` (entries/narrative/api_usage/prefs + `VACUUM`), `LifeHost.reset()`, then async service teardown.
  `AutonomyHost` discard/epoch guard (`AutonomyHost.java:229-245`, E2E-003 verified in A2) prevents its queued save
  from recreating `autonomy:v3`.

Confirmed gaps: PS-02 (episodic DB/window and work deletion kill window), PS-03/PS-07 (narrative/prefs resurrection via
stale overlay callbacks), PS-04 (non-atomic wipe ordering), PS-08 (title-heuristic/legacy episodic work rows).

## 6. Confirmed findings (details, repro, fix)

### PS-01 — Keyword-only confidential filter misses raw PII (High)

- **Location:** `Rules.java:103-108` (`PRIVATE` regex only matches keywords such as `パスワード`, `認証コード`,
  `カード番号`, `password`, `credit card number`, `2fa code`, `totp`, …); applied at `ScreenAccess.java:624`,
  `MuseOverlay.java:2062`, `AutonomyHost.java:255`, `Store.java:127`. `Ai.online()` has no sanitizer
  (`Ai.java:144-147`).
- **Observed (synthetic):** `Rules.confidential("4111 1111 1111 1111")`, `"contact audit-synthetic@example.invalid"`,
  `"090-1234-5678"`, `"1234 5678 9012"` and `"482913"` all return `false`. `Store.add("episode", "連絡先
  audit-synthetic@example.invalid 090-1234-5678 カード 4111 1111 1111 1111", "ai", 3, 80)` returns a positive row id
  and the row is present in `store.rows("memory", …)`. Keyword-bearing text (`カード番号 …`, `password: …`,
  `認証コード …`) returns `true` and an automatic `"ai"` row with `password: synthetic-secret-value` is rejected
  (`-1`).
- **Impact:** If the user has enabled co-viewing/OCR sharing (`observe` + `shareContext`) and a permitted screen shows
  a card number, contact email/phone, MyNumber or a bare one-time code, the text is neither blocked at capture nor
  sanitized before persistence or prompt/API transmission. The same weakness governs automatic memory extraction and
  imported/user rows recalled into prompts.
- **Repro:** Probe P1/P2 via `run_privacy_probes.py`; or directly call `Rules.confidential` / `Store.add` as above.
- **Recommended fix:** Add structured detectors run in addition to keywords: Luhn-valid 13–19 digit PAN with optional
  separators/spaces; email address; phone-number patterns (JP domestic/international); 12-digit MyNumber-like sequences
  (with/without spaces); long digit runs and OTP-like numeric tokens when near auth/verification UI text. For screen
  capture, fail closed (drop frame/observation) on any hit; for memory writes and prompt context, redact tokens before
  persistence/transmission. Add synthetic regression vectors including the five values above and full-width digits.

### PS-02 — Async episodic erase can be lost on process death; startup never reconciles stale rows (High)

- **Location:** `Store.java:360-375` (`clearAll()` calls `sink.onCleared()` at line 371-372 then returns);
  `CompanionMemory.java:58-62` (`onCleared() { worker.execute(this::eraseAllInternal); }`);
  `CompanionMemory.java:100-128` (`ensureEngine()` loads `new EpisodicMemoryEngine(st, cfg)` from the existing DB,
  then `LegacyMemoryMigrator.migrate(...)`); `LegacyMemoryMigrator.java:83-119` (only inserts rows with
  `entryId > upto`; never deletes episodic rows absent from `Store`); `EpisodicMemoryEngine.java:76-115` (constructor
  `loadState()` reads `store.allHot()`/`allColdMeta()`), `793-801` (`eraseAll()`); `AndroidSqliteStore.java:27,696-715`
  (separate `episodic-memory.db`).
- **Observed (synthetic, probe P3):** Seed `Store` row `"監査用の合成記憶: 海辺で audit-synthetic@example.invalid
  について話した"` with `CompanionMemory(store, "audit-episodic-kill.db")`; wait for mirror; confirm episodic recall
  returns it. Block the single worker with a latch, call `store.clearAll()` (erase is queued behind the blocker),
  confirm `Store` memory rows and narrative keys are empty. Simulate a new process: open `AndroidSqliteStore` on the
  same DB, construct a fresh `EpisodicMemoryEngine`, run `LegacyMemoryMigrator.migrate(..., store.rows("memory",
  10_000), ...)`, then recall `"海辺"`. Probe asserts: Store empty; recall hits non-empty; first hit text still
  contains `audit-synthetic@example.invalid`.
- **Impact:** A user who deletes all data (or deletes a work) and the process dies or is killed before the single
  background worker finishes can have deleted memories and PII recalled on the next launch. `CompanionMemory.forgetWork`
  (`CompanionMemory.java:368-377`) and `onEntryDeleted`/`removeEntry` (`CompanionMemory.java:250-263`) are queued on the
  same worker and have the same window. Startup migration cannot repair this because the Store ledger is already gone
  while the episodic DB still contains rows; even if the migration checkpoint (`legacy_entry_map`) survives, stale rows
  are loaded by the constructor before any reconciliation.
- **Repro:** Probe P3 (`probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsRecallable`). Deterministic:
  latch blocks the worker; no timing luck required.
- **Recommended fix:** Make wipe durable and fail-closed across process death. Options: (a) in `Store.clearAll()`
  write a durable `pendingEpisodeWipe` generation marker into prefs (committed) before clearing, and have
  `CompanionMemory.ensureEngine()` check it synchronously on startup and call `eng.eraseAll()` on the worker **before**
  any recall/migration, clearing the marker only after success; (b) for normal in-process delete-all, perform/await
  `eraseAllInternal()` before reporting completion (`CompanionMemory.eraseAllBlocking(timeout)`), so queued mirror tasks
  cannot run after wipe; also guard queued tasks with the Store `clearEpoch` captured before enqueue (tasks enqueued
  before the wipe must be dropped). Add a reconciliation pass at startup that deletes episodic hot/cold rows whose
  legacy mapping points to a missing Store row (or clears all rows when the wipe marker is set). For work deletion,
  enqueue a durable `pendingWorkDeletes` record or make the deletion synchronous; never rely on title matching alone
  for legacy rows. Add a Robolectric regression test based on probe P3 that passes only after restart recall is empty.

### PS-03 — Post-wipe stale `saveNarrative` resurrects `work:*`, `bond`, `predictions` (High)

- **Location:** `MuseOverlay.java:303-306` (`saveNarrative = () -> { if (narrative != null && narrative.dirty())
  narrative.save(); try { EventTimeline.get(this).flush(); } ... }`); invoked unguarded by the `ACTION_SCREEN_OFF`
  receiver (`MuseOverlay.java:45-56`), `scheduleNarrativeSave()` 30 s delayed post (`MuseOverlay.java:1595`),
  `refreshSettings()` (`MuseOverlay.java:1694-1696`), and `onDestroy()` only when `ownsState` (`MuseOverlay.java:2726-2731`). `NarrativeMemory.save()`
  (`NarrativeMemory.java:799-804`) unconditionally writes `work:<current.key>`, `bond`, `predictions`;
  `Store.clearAll()` does not reset the overlay's `NarrativeMemory` (`NarrativeMemory.clearAll()` exists at
  `NarrativeMemory.java:845-863` but is not wired to `Store.onStoreCleared`/`MuseOverlay`).
- **Observed (synthetic, probe P4):** Create `MuseOverlay` with `narrativeMemory=true`, `workTitle="星降るアニメ
  第3話"`, bind the synthetic work and advance it so `narrative.dirty()` is true. Execute the synchronous prefix of
  `confirmDelete()` (`store.clearAll()` then `LifeHost.reset()`); narrative table is empty but in-memory
  `narrative.works()` is still non-empty. Run the overlay's `saveNarrative` runnable (same object used by the
  screen-off receiver / delayed save / refreshSettings). Probe asserts narrative keys now contain `work:<key>`,
  `bond`, `predictions` and the resurrected work JSON parses with title `星降るアニメ`. Before `onDestroy()` runs
  (it is triggered asynchronously by `stopService`), these callbacks can execute in the wipe window. Unlike
  `AutonomyHost`, `saveNarrative` has no `clearEpoch` check.
- **Impact:** Deleted of a long-term story/relationship profile (work graph, bond, predictions) can reappear after a
  full wipe; combined with PS-02 and the legacy `Store.narrative` keys this violates "削除後に派生記憶・キャッシュが残らない".
- **Repro:** Probe P4 (`probe_postWipeStaleSaveNarrativeRecreatesWorkBondAndPredictions`).
- **Recommended fix:** Capture `clearEpoch` (or piggyback on a `Store` lifecycle listener) in `MuseOverlay`; make
  `saveNarrative` and `EventTimeline.flush()` no-ops when `store.clearEpoch() != openedEpoch` or overlay is
  destroyed/not active; in `confirmDelete`/`stopAll()` remove pending main-thread callbacks immediately (e.g. a
  synchronous `MuseOverlay.prepareForWipe()` that cancels handlers, unregisters receiver and clears in-memory
  `NarrativeMemory` via `clearAll()`), and have `Store.clearAll()` notify registered in-memory holders (or make
  `NarrativeMemory.save()` refuse to write while its owning epoch is stale). Add probe P4 as regression test expecting
  empty narrative keys after invoking `saveNarrative` post-wipe.

### PS-04 — `confirmDelete()` ordering is not atomic; async overlay teardown leaves a wipe window (Medium)

- **Location:** `MainActivity.java:1891-1899`:
  `stopAll(); try { Keys.clear(); CharacterPack.clear(this); store.clearAll(); LifeHost.reset(); home(); } catch ...`.
  `stopAll()` at `1901-1913` uses `stopService(...)` (async) and `prefs.edit()...apply()` (async disk write), and shows
  its toast immediately.
- **Analysis:** If `Keys.clear()` throws (Keystore/provider failure), `store.clearAll()` never runs and the user gets
  only "データの削除に失敗しました" while all app data remains. If `CharacterPack.clear()` throws `IOException`
  (file lock/permission), the Keystore alias was already deleted while DB/prefs/character packs remain; encrypted API
  key in prefs is undecryptable/unusable but personal data is still present. Because `stopService` only schedules
  `MuseOverlay.onDestroy()`, the overlay service can continue handling `ACTION_SCREEN_OFF`, delayed `saveNarrative`
  (`PS-03`/`PS-07`), and observation callbacks between `stopAll()` and its actual `onDestroy()`.
- **Impact:** Misleading partial failure state; no deterministic guarantee that observation/overlay callbacks are
  stopped before the data is cleared. Privacy/robustness defect, not direct data exfiltration.
- **Recommended fix:** Split into explicit steps with independent error handling and durable wipe-first order: stop
  observation/cancel callbacks + synchronously disable consent flags (commit or at least await), clear entries/prefs/
  narrative/episodic first (or set a persisted wipe marker first), then character packs, then Keystore alias, each in
  its own try/catch that reports which step failed and permits retry. Never abort `store.clearAll()` because of key or
  asset deletion errors. Add an instrumentation/Robolectric test injecting a failure into `Keys.clear()`/character
  pack clear and asserting the DB is still wiped.

### PS-05 — Wildcard allow permits dialer and non-SMS messaging apps (Medium)

- **Location:** `Rules.java:57-81` (`alwaysDenied`), `Rules.java:84-101` (`wildcardSensitive`).
- **Observed (probe P1):** `Rules.permittedPackage("com.android.dialer", "*", "") == true`,
  `Rules.permittedPackage("com.whatsapp", "*", "") == true`,
  `Rules.permittedPackage("org.telegram.messenger", "*", "") == true`,
  `Rules.permittedPackage("jp.naver.line.android", "*", "") == true`. `alwaysDenied` checks tokens `sms`, `mms`,
  `messaging`, `.messages`, `com.android.mms`; `wildcardSensitive` has no dialer/phone or IM/messenger patterns.
- **Impact:** In `ordinaryApps` wildcard mode, call screens (phone numbers, recent calls, contacts) and chat apps can
  be captured/OCR'd and shared when observation consent is on; combined with PS-01's keyword-only filter this is a
  realistic PII exposure path. (SMS/MMS system apps and IMEs are correctly excluded.)
- **Recommended fix:** Always deny telephony/dialer/contacts packages (e.g. `com.android.dialer`,
  `com.google.android.dialer`, `com.samsung.android.dialer`, `com.android.contacts`, `.telecom`, `mms`/`sms`/`messaging`
  tokens, `com.whatsapp`, `org.telegram.messenger`, `jp.naver.line.android`, `com.facebook.orca`, `com.instagram.android`,
  `com.google.android.apps.messaging`, etc.), and/or require explicit allow for all messaging/telephony classes.
  Add synthetic package matrix tests to the JVM test suite.

### PS-06 — Recalled chat/user/imported secrets are not filtered at prompt assembly (Medium)

- **Location:** `Store.write()` (`Store.java:121-127`) deliberately skips the confidential filter for `kind=="chat"`,
  `source=="user"` and `source=="import"`; `Store.exportMemories()` exports all memory rows (`Store.java:325`) and
  import restores them; `CompanionMemory.promptContext()`/`legacyPrompt()` (`CompanionMemory.java:401-436`) and
  `ContextData.recent()/memories()/diary()` return text unchanged; `ChatPanel.request()` builds `context` from
  recent chat, journal, related memories, timeline and relation summary and passes it to
  `Ai.Request("chat", message, frameText, context, frameImage)` (`ChatPanel.java:221-254`); `Ai.online()` puts
  `context` in `context_data` whenever `share` is true (`Ai.java:144-147`). Chat rows are also persisted with
  `"user"` source for every remembered turn (`ChatPanel.java:277-278`), and memory extraction sends user+answer to the
  API (`ChatPanel.java:293-302`).
- **Observed (synthetic, probe P2):** `store.add("chat", "password: synthetic-chat-secret", "user", 3, 100)` returns a
  positive id (intentional user-authored persistence). Keyword-containing secret text is therefore present in
  `entries`, eligible for `ContextData.recent`/`Store.related` and recall. `Rules.confidential` is not consulted when
  assembling prompts. (Raw PII from user/import rows is likewise never filtered.)
- **Impact:** A secret the user typed in chat or imported (e.g. notes/password reminders) can be re-transmitted to the
  cloud provider as part of `context_data` on later turns while `shareContext` is on, and can be echoed into
  observation/autonomy prompts. This is lower likelihood than PS-01 (requires user-entered/imported secret), but the
  requirement asks for pre-API PII/secret prevention.
- **Recommended fix:** Apply a prompt-time redaction/filter in `ContextData`/`CompanionMemory.promptContext`/timeline
  and chat request assembly (redact keyword+structured detectors from historical chat/memory/diary/timeline context;
  never redact the current `user_input` silently without warning—show a warning/confirmation instead). Consider
  not persisting chat rows whose content matches secret patterns unless the user explicitly opts in, or at least mark
  them "do not include in context". Add a test that a synthetic secret chat row does not appear in the request payload.

### PS-07 — Screen-off receiver also rewrites prefs/timeline after wipe (Low)

- **Location:** `MuseOverlay.java:45-56` (`ACTION_SCREEN_OFF` calls `saveLife()`, `saveNarrative.run()`,
  `saveWellbeing()`), `MuseOverlay.java:303-306` (timeline flush); `saveLife()` → `LifeHost.save` writes prefs;
  `saveWellbeing()` → `store.prefs.edit().putString("wellbeing", …).apply()` (`MuseOverlay.java:331`).
- **Analysis:** Same wipe-window race as PS-03: after `store.clearAll()` cleared prefs and narrative, a delivered
  `ACTION_SCREEN_OFF` broadcast (or queued delayed save) can write `life`/`wellbeing` keys and flush the timeline blob
  back into the cleared database during the async teardown. Probe P4 covers the narrative/timeline path; pref writes
  follow directly from the same receiver.
- **Recommended fix:** Same epoch/active guard + synchronous receiver unregistration during wipe; ensure
  `saveLife`/`saveWellbeing`/`mood.save` check the overlay's wipe/destroy state.

### PS-08 — Work-deletion heuristic & async residue (Low)

- **Location:** `Store.deleteWorkEntries()` matches rows by `NarrativeMemory.tagged(title, body)` (substring/tag
  heuristic) and deletes diary refs; `CompanionMemory.forgetWork(g.title)` passes title, but
  `LegacyMemoryMigrator.toRequest()` (`LegacyMemoryMigrator.java:33-59`) never sets `.work(...)`, so migrated rows have
  empty work and rely on the async per-id mapping deletion (`sink.onEntryDeleted` → `removeEntry`). `EventTimeline.forgetWork`
  matches exact `workId` only; `AutonomyHost.forgetWork` relies on exact `work` matches in v3 nodes.
- **Impact:** Rows derived from a work but not containing its title/tag, events with blank/mismatched `workId`, and any
  queued episodic deletion lost on process death (PS-02) can survive work deletion. The main work graph, tagged shared
  memories, diary lines and v3 state were verified to be removed by the product path.
- **Recommended fix:** Store a stable work key/id on every derived episodic/event/memory record (including migrated rows
  via mapping lookup), use id-based deletion rather than title substring matching, and make work deletion durable and
  synchronous on the worker as in PS-02.

## 7. Requirement checklist

| Requirement | Verdict | Notes |
| --- | --- | --- |
| Password manager / banking / payment exclusion | **Pass for password managers/authenticators/wallets; partial for banking/payment** | Always-denied classes verified; financial patterns blocked under wildcard but explicit allow can enable (documented design). Dialer/messaging residual PS-05. |
| SMS / auth-code / IME exclusion | **Partial** | SMS/MMS/messaging-token apps and IME/keyboard packages denied even explicitly; non-SMS IM apps and dialer allowed under wildcard (PS-05); bare OTP/auth codes missed by keyword filter (PS-01). |
| PII external-transmission prevention | **Fail** | No sanitizer in `Ai.online`; keyword-only filter misses raw PAN/email/phone/MyNumber/OTP; prompt-time context includes unfiltered user/imported/chat text (PS-01, PS-06). |
| Data access after screen/mic stop | **Pass (source-verified)** | `stopAll` flags, `PlaybackGate` + session tokens, `PlaybackService.pollOnce` shutdown, `MicInput.stop` release, recognizer cancel; not device-measured here. |
| Work-level memory deletion | **Pass for main graph/tagged entries/diary/timeline/v3; residual** | See PS-08; async kill window PS-02. |
| Derived memory/cache after delete-all | **Fail (partial)** | Episodic DB rows survive kill window (PS-02); stale narrative save recreates `work:*`/`bond`/`predictions` (PS-03); prefs/timeline can be rewritten in wipe window (PS-07). |
| Stale async memory revival | **Fail** | PS-02 (episodic engine reload + migration), PS-03 (narrative), PS-07 (prefs/timeline). `AutonomyHost` itself fails closed via clearEpoch/discard (A2 verified). |
| Secrets in logs | **Pass** | Only two benign `Log.w` calls; no printStackTrace/System.out/http/key logging found. |
| Pre-API filtering | **Fail** | Keyword-only text filter + no prompt sanitizer (PS-01, PS-06). |

## 8. Limitations

- Probes run on Robolectric (host JVM, SDK 35), not a physical Motorola edge 40; they exercise the product classes
  and SQLite behavior but not Android Keystore, MediaProjection or real speech services.
- No live network capture was performed (no paid API, no key available); API payload conclusions come from reading
  `Ai.online` and request assembly plus probe-verified filter behavior.
- Source line numbers refer to the clean `10dacab` extraction; `7eb2ffc` product sources are identical.
- The frozen End-to-End lab was not modified; its "privacy violations 0" result remains scoped to its own checks.
