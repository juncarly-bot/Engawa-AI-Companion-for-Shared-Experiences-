# Independent Audit probes — E2E-001 and E2E-003

These probes exist because the frozen End-to-End lab (`research/end-to-end-experience-lab` at
`aab28ba`) cannot decide the two remaining Phase 10 items by itself:

- `E2EHarness.attachResumeInfo()` hardcodes `resume_delivered_by_v3_path=false`.
- `E2EHarness.processDeleteAll()` calls the old `AutonomyState.save(engine, Retention(false,false))`
  directly and writes `autonomy:v3`, simulating a save that the product no longer performs.

The audit therefore runs a **separate, versioned probe** through the product execution path, in a
throw-away extraction of `engawa/` from a clean commit. Product sources, the frozen lab and other
research branches are never modified.

## Probe tests (`AuditE2EProbeTest.java`)

All tests run under Robolectric 4.14.1 (SDK 35) in an offline Gradle unit-test JVM.

| Test | Product path exercised | Requirement |
| --- | --- | --- |
| `e2e001_v3PathConsumesLongAbsenceResumeReappearanceAndRecall` | `MuseOverlay.onCreate` → `render(false)` → private `rememberFrame(frame)` on the v3 path. Seeds a synthetic work graph 15 days old with an entity, an event, an impression and an indexed memory row. | The pending long-absence resume is consumed (`takeResume()` null), a non-blank bubble line is shown, decision trace records `再開（v3経路）` and `再登場（v3経路）`, and the story note handed to the engine (`v3StoryNote`) contains the recalled memory (`関連する物語記憶` + the seeded event). |
| `e2e003_fullWipeThenOverlayOnDestroyLeavesNoAutonomyState` | `Store.clearAll()` → `LifeHost.reset()` → `MuseOverlay.onDestroy()` (the `MainActivity.confirmDelete` order), with a real `AutonomyHost` holding a non-empty loaded engine. | `autonomy:v3` is absent afterwards, no residual `autonomy:v3` row exists, and memory rows remain deleted. |
| `e2e003_autonomyCloseAfterClearAllFailsClosedByEpoch` | `AutonomyHost` constructed with a seeded saved state → `Store.clearAll()` → `AutonomyHost.close()`. | `close()` after the deletion generation changed fails closed and writes nothing. |
| `e2e003_narrativeClearAllDropsPendingResumeAndRecall` | `NarrativeMemory.bind(...)` across long gaps, `indexEntries(...)`, then `clearAll()`. | `clearAll()` drops the pending resume, works and the in-process recall index. |

Every assertion that observes an absent pre-fix helper (for example `v3StoryNote`) runs only after
the behaviour-specific assertions, so the pre-fix failure is the missing product behaviour, not a
reflection error. The same test source compiles unchanged against all three refs.

## Expected matrix

| Ref | SHA | Expected |
| --- | --- | --- |
| pre-fix | `6091577` | 4 tests, 4 failures (all four assertions fail for the pre-fix behaviour) |
| post-fix | `10dacab` | 4 tests, 0 failures |
| latest Phase 10/11 candidate | `7eb2ffc` | 4 tests, 0 failures |

## Reproduce

From the audit worktree (or any checkout of `research/continuous-independent-audit`):

```powershell
python -X utf8 research/continuous-independent-audit/probes/run_e2e_probes.py `
  --repo "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" `
  --out research/continuous-independent-audit/evidence/e2e-probes `
  --require pre=fail --require post=pass --require latest=pass
```

The runner:

1. resolves each ref with `git rev-parse <ref>^{commit}`;
2. extracts only `engawa/` with `git archive` into a fresh temp directory;
3. writes a temp `local.properties` and patches only that copy's `app/build.gradle` to add
   `testImplementation 'org.robolectric:robolectric:4.14.1'` and offline Robolectric properties;
4. copies `AuditE2EProbeTest.java` into that copy's test source set;
5. runs `gradlew.bat --offline --no-daemon :app:testDebugUnitTest --tests dev.muse.plus.AuditE2EProbeTest`;
6. copies the JUnit XML and Gradle log into the evidence directory and writes `SUMMARY.json`.

Requirements: Windows, JDK 17, Android SDK, Gradle 8.10.2 wrapper (in the repo), and the cached
artifacts under `~/.gradle` plus Robolectric's
`android-all-instrumented-15-robolectric-12650502-i7.jar` in
`~/.m2/repository/org/robolectric/android-all-instrumented/15-robolectric-12650502-i7/`.
No network, paid API, GPU or sealed evaluation access is used.

---

# Independent Audit synthetic privacy probes (A3)

`AuditPrivacyProbeTest.java` + `run_privacy_probes.py` exercise the product classes on the clean `10dacab`
extraction with synthetic data only. Unlike the E2E probes, these tests assert the **observed residual behavior**
(keyword-only PII filter, wildcard-allowed dialer/messaging packages, async episodic erase lost on process death,
stale `saveNarrative` resurrecting narrative rows after delete-all), so a passing run documents confirmed findings.

| Test | Product path exercised | Residual documented |
| --- | --- | --- |
| `probe_rulesConfidentialIsKeywordOnlyAndWildcardAllowsMessagingOrDialer` | `Rules.confidential`, `Rules.permittedPackage` | PS-01, PS-05 |
| `probe_rawPiiPersistsForAutomaticSourcesAndKeywordSecretsAreBlocked` | `Store.add` / `Store.write` | PS-01, PS-06 |
| `probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsRecallable` | `Store.clearAll` → queued `CompanionMemory.onCleared` (blocked worker) → restart-simulated `AndroidSqliteStore` + `EpisodicMemoryEngine` + `LegacyMemoryMigrator` → `recall` | PS-02 |
| `probe_postWipeStaleSaveNarrativeRecreatesWorkBondAndPredictions` | `MuseOverlay` `narrative.bind` → `Store.clearAll` + `LifeHost.reset` → `saveNarrative.run()` | PS-03 (shared with PS-07) |

Expected on `10dacab` (and `7eb2ffc`, whose product sources are byte-identical): **4 tests, 0 failures, 0 errors**.
Evidence: `evidence/privacy-probes/` (`SUMMARY.json`, `post-10dacab.xml`, `post-10dacab.log`).
Full findings and recommended fixes: `PRIVACY_AUDIT.md`, `FAILURE_CASES.json`.

```powershell
python -X utf8 research/continuous-independent-audit/probes/run_privacy_probes.py `
  --repo "C:\path\to\Engawa-AI-Companion-for-Shared-Experiences-" `
  --out research/continuous-independent-audit/evidence/privacy-probes `
  --require post=pass
```
