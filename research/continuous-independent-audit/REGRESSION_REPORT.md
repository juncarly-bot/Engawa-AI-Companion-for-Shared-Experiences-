# Regression Report — Phase 10 Remaining E2E Items

Independent Audit & QA verification, 2026-12-19. Branch `research/continuous-independent-audit`.
No Android product files, frozen harness sources, or existing research branches were modified.

## Scope

1. Reconcile the reported Phase 10 E2E result (41/43) against the committed frozen E2E lab report (34/43).
2. Independently verify:
   - **E2E-001**: v3 path long-absence resume + narrative memory recall (and reappearance).
   - **E2E-003**: delayed save after delete-all + memory revival.
3. Fail on pre-fix commit, appropriately pass on post-fix commit, through product execution paths.
4. Keep the frozen `research/end-to-end-experience-lab` harness unmodified.

## Baseline references

| Item | Commit |
| --- | --- |
| Phase 10 baseline | `10dacab1c21eeefdd93588145cfb9955988f88e0` |
| Latest Phase 10 / Phase 11 research-integration | `7eb2ffc` (no main-source changes after `10dacab`; adds tests and CI soak workflow) |
| Frozen E2E lab | `aab28ba` (`research/end-to-end-experience-lab`) |
| Pre-fix candidate (before E2E-001/E2E-003 hardening) | `6091577` |
| Fix commits | `c86d4e2` (E2E-001/E2E-003 and others), `71587ab` (E2E-010) |

## A1. Frozen lab discrepancy reconciliation

### Evidence

Clean re-run of the frozen harness `aab28ba` in a detached worktree against Phase 10 `10dacab`:
[`evidence/frozen-lab-rerun-10dacab/`](evidence/frozen-lab-rerun-10dacab/README.md).

- Command: `python -X utf8 RUNNER\run_e2e_lab.py --phase10-ref 10dacab --workdir <isolated>`.
- Harness source hash unchanged during run: `E2EHarness.java` SHA-256
  `3e47d43fe6b923fc7e5ef0a810147662d23fab16022fd16fb880ba984130e5d9`.
- Frozen branch committed report (`aab28ba`) evaluated Phase 10 at `aa70e5e0fb30` -> **34/43**.
- Clean re-run at `10dacab` -> **41/43** (elapsed 148.0 s).

### Verdict

- **Both numbers are genuine measurements at different SHAs.**
- 41/43 is reproducible at `10dacab` under the unmodified frozen harness. It is not produced by the committed
  `aab28ba` report because that report predates the fixes.
- The 7 checks fixed between `aa70e5e` and `10dacab` are:
  S1 `unnecessary_reactions`; S2 `character_reappearance_in_v3_path`;
  S2 `outcome_expectations`; S2 `subtitle_audio_contradiction_flagged_or_withheld`;
  S2 `uncertainty_withholding_insufficient_evidence`;
  S8 `deletion_completeness:s8_after_delete_narrative`; S8 `memory_recall_consistency`.
- The remaining 2 failures at `10dacab` are:
  - S2 `long_absence_resume_delivered_in_v3_path` (resume_ready=true, delivered_by_v3_path=false)
  - S8 `delete_all_no_residual_state` (residual key `autonomy:v3`, 2539 bytes)

### Why the frozen harness still shows 2 reds at `10dacab`

The frozen harness's JVM host adapter hardcodes the pre-fix behavior:

1. `E2EHarness.attachResumeInfo()` line 750 unconditionally sets `resume_delivered_by_v3_path=false`; the metric
   requires it to be true. It never calls the post-fix v3 story-recall path.
2. `E2EHarness.processDeleteAll()` lines 682-689 unconditionally calls the old `AutonomyState.save(engine, Retention(false,false))`
   and writes `autonomy:v3`, ignoring `AutonomyHost.close()/discard()` and `Store.clearEpoch()`.
3. This also creates an internal inconsistency in the frozen lab: CR-04 (`REG-E2E07`) is reported
   `green_fixed_in_phase10`, yet scenario S8's delete-all hard check remains red.

**Conclusion:** 41/43 does not prove E2E-001/E2E-003 are fixed, and the two frozen reds do not prove they are still
broken. Separate probes executing the actual product paths at pre-fix and post-fix commits are required (A2).
The frozen harness was not edited to remove or bypass the hardcoded checks.

## A2. Independent probes for E2E-001 and E2E-003

Status: **done — both items independently verified through product execution paths.**

### Method

The frozen lab was left untouched. A separate, versioned Robolectric probe
([`probes/AuditE2EProbeTest.java`](probes/AuditE2EProbeTest.java)) was added only to throw-away
`git archive` extractions of `engawa/` from clean refs, using `probes/run_e2e_probes.py` (see
[`probes/README.md`](probes/README.md)). Product code, the frozen harness and other research branches
were not modified. Robolectric 4.14.1 / SDK 35 ran offline; no network or paid API was used.

All four probe tests compile unchanged against pre-fix and post-fix. The probe calls the real
`MuseOverlay.onCreate` / `render(false)` / private `rememberFrame(frame)` (E2E-001) and the real
`AutonomyHost`, `Store.clearAll()`, `LifeHost.reset()`, `MuseOverlay.onDestroy()` and
`NarrativeMemory.clearAll()` paths (E2E-003) — not the frozen adapter.

### Results (JUnit XML, reproduced by the runner)

| Ref | SHA | Tests | Result |
| --- | --- | --- | --- |
| pre-fix | `6091577` | 4 | **4 failures**, 0 errors |
| post-fix | `10dacab` | 4 | **4 pass**, 0 failures |
| latest Phase 10 / Phase 11 candidate | `7eb2ffc` | 4 | **4 pass**, 0 failures |

Evidence: [`evidence/e2e-probes/SUMMARY.json`](evidence/e2e-probes/SUMMARY.json),
`pre-6091577.xml`, `post-10dacab.xml`, `latest-7eb2ffc.xml` and the matching Gradle logs.

### E2E-001 — v3 long-absence resume + narrative recall

- Scenario: a synthetic work graph (`星降るアニメ 第3話`) with an entity, an event, an impression and an
  indexed memory row is seeded as last observed 15 days earlier; `rememberFrame` receives a frame from a
  permitted app while observation is eligible.
- Pre-fix (`6091577`): **fails**. `rememberFrame` leaves the pending resume unconsumed
  (`takeResume()` returns `Resume[title=星降るアニメ, awayMs=1296001770, …]`); the v3 path never calls
  `v3StoryNote`, so there is no resume bubble, no reappearance decision and no recalled story block.
- Post-fix (`10dacab`, `7eb2ffc`): **passes**. `takeResume()` is null; a non-blank memory-based bubble
  (e.g. `おかえりなさい。前回 第3話 0:10、「カイが海辺で過去を語った」のところまででしたね。…`) is delivered;
  decision trace contains `再登場（v3経路）` and `再開（v3経路）`; `v3StoryNote` contains
  `関連する物語記憶（v3想起・推測は未確認）` and the seeded event `カイが海辺で過去を語った`.
- Verdict: **E2E-001 independently verified fixed** at `10dacab` and still passing at `7eb2ffc`.

### E2E-003 — delayed save after delete-all + memory revival

- Scenario A (actual overlay destroy path): a real `AutonomyHost` loads a non-empty saved engine state;
  then `Store.clearAll()` → `LifeHost.reset()` → `MuseOverlay.onDestroy()` runs (the
  `MainActivity.confirmDelete` order), and the worker is drained.
- Scenario B (epoch guard): `AutonomyHost` with a loaded engine → `Store.clearAll()` → `close()`.
- Scenario C (narrative in-process state): `NarrativeMemory` binds across long gaps, queues a resume,
  indexes a synthetic row, then calls `clearAll()`.
- Pre-fix (`6091577`): **all three fail**:
  - `onDestroy` recreates `autonomy:v3` (full `{"version":1,…}` state, same `session=audit-probe`);
  - `close()` after `clearAll()` writes the old generation's state;
  - `clearAll()` leaves the pending resume (`Resume[title=星降るアニメ, …]`) alive.
- Post-fix (`10dacab`, `7eb2ffc`): **all three pass**:
  - no `autonomy:v3` row exists after wipe + `onDestroy`, and memory rows stay deleted;
  - `close()` fails closed by `Store.clearEpoch()`;
  - `clearAll()` drops the pending resume, works and recall index.
- Verdict: **E2E-003 independently verified fixed** at `10dacab` and still passing at `7eb2ffc`.

### Overall E2E verdict

Both remaining Phase 10 E2E items are fixed in product code; the two reds in the frozen lab at
`aab28ba` are adapter artifacts, not product regressions. The frozen harness was not modified and no
hardcoded check was removed. Residual concerns found during this audit (e.g. narrative save scheduling
after wipe, episodic DB erasure window) are tracked separately in the privacy audit (A3).

## Verification status legend

- Measured: executed in this audit session on the stated commit with synthetic inputs.
- Static: source inspection only.
- Pending: not yet executed.
