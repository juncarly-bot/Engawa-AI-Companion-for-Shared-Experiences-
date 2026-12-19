# Research Branch Survey — Adoption Matrix Companion (A5)

Independent Audit & QA, 2026-12-19. Branch `research/continuous-independent-audit`.
Matrix: [`RESEARCH_ADOPTION_MATRIX.csv`](RESEARCH_ADOPTION_MATRIX.csv) (29 rows: 25 research branches + Phase 10/11/12
product baselines + one independent audit branch). Branch tips were read from `origin` after a read-only
`git fetch origin --prune`; reports were read from clean `git show <ref>:<path>` output, never from other divisions'
dirty worktrees. No paid API, no GPU, no Astra sealed data, no edits to research branches.

## 1. Verdict key and scope

- **Verdict A–E (per row, one primary letter):** `A` adopted/verified in product or independently reproduced;
  `B` integration candidate (partly adopted/opt-in, or ready for a bounded trial); `C` more research needed;
  `D` reject now; `E` pending/unfinished. Component-level nuance is in `component_verdicts` so a branch with an adopted
  contract and rejected models is not flattened into one misleading label.
- **Status vocabulary:** implemented, research prototype, adoption candidate, unverified, rejected (in
  `status_classification` / `component_verdicts`).
- **Measurement discipline:** every number in the matrix carries its condition (dataset, hardware, harness) in
  `real_data_accuracy`/`synthetic_accuracy`/`inference_speed`/`measurement_conditions`/`caveats`. Values measured
  under different conditions are never presented as a head-to-head ranking. Synthetic/controlled 100% scores are
  labelled as generated-world upper bounds, never as real-world performance.

## 2. Branch inventory (latest remote tips at survey time)

| Theme | Branch | Latest commit | Primary verdict | Notable status |
| --- | --- | --- | --- | --- |
| Memory | `research/episodic-memory-relationship` | `49727d0` | A | Stage 1 engine/SQLite ported, opt-in/core mirror; default search legacy |
| Memory | `research/episodic-memory-stage2` | `785f42f` | B | Stage 2 retrieval/grounding opt-in, public-data weakness + 100k p95 miss |
| Memory | `research/cognitive-intelligence-lab` (Stage 3, graph, knowledge, adaptation, truth/narrative/OCC, learning) | `7f4e7ff` | B (mixed) | EMA personal adaptation adopted opt-in in Phase 12; Graph Memory **D** (100k 150.36 MB / p95 146.58 ms); full knowledge expansion **D**; Stage 3/public/raw extraction/others **C**; synthetic-only components not to be defaulted |
| World/narrative | `research/dynamic-world-belief-lab` | `9d1a17d` | A | Structured core + `WorldModelSession` adopted Phase 11; raw extraction/calibration research-only |
| World/narrative | `research/continuous-cognition-lab` / `-stage2` / `-stage3` | `b88d60d` / `33580f3` / `4d00f9d` | C | Teacher/distillation/fusion proxies; not product-wired; real-data targets generally unmet |
| Real-world stages | `research/real-world-cognition-stage4` | `c40e1ae` | C | Real single-task probes + assumption-based API cost estimates; heavy teachers not device-viable |
| Real-world stages | `research/integrated-real-world-stage5` | `6246f84` | C | Distillation reaction/remember weights **frozen/D** after source-group CV ~.47 vs .70 |
| Real-world stages | `research/perception-stage6` | `4ce1af3` | C | Tracking/audio/ASR goals missed; research/non-commercial data; not ported |
| Real-world stages | `research/multimodal-stage7` | `3c7b114` | A (mixed) | CommonEvent/NarrativeEventProfile/EventTimeline/JudgementV4 gate adopted; HGB7 shadow opt-in; distilled/ReID/Conformer/HUD/YOLO models **D** |
| Real-world stages | `research/long-video-teacher-lab` | `669436f` | B | Event schema/projection adopted; teacher VLM pipeline research-only, not runtime |
| Perception | `research/perception-lab` | `3058970` | C | Historical baseline, superseded by later stages; models not newly approved |
| Perception | `research/active-perception-stage8` | `89138cc` | E | WIP/unfinished latest remote commit (local worktree older `f183dfc`); S8-CNN/fixed-6 policy **C**, HGB8/ActiveGaze/audio MTL/AV heads/YOLO+ReID **D** or held; do not default-enable |
| Embodied/visual | `research/embodied-intelligence-lab` | `d186021` | B | Synthetic 30 scenes; conflict arbitration B first candidate, compound D series slow; no device/human validation; no asset changes |
| Embodied/visual | `research/character-visual-consistency-lab` / `-stage2` / `-stage3` | `ea30874` / `0e66a13` / `c68478f` | C | Static still-image calibration only; 0 human ratings; continuous video/device/lip-gaze-body control incomplete; product adoption pending |
| Personality | `research/personality-conversation-lab` | `251edd1` | A | Guards/pending queue/prompt assembler/chat guard adopted; StanceLedger research; real LLM quality unverified (0 paid calls) |
| Efficiency | `research/android-runtime-efficiency` | `73e3a1c` | A | Default-ON device-load optimizations adopted; `optScreenBufferReuse` OFF; battery/heat/FPS not measured ("43%" is not a battery claim) |
| Evaluation | `research/independent-quality-lab` | `a355cb5` | A | Findings/regression probes adopted; 561 artificial scenarios; LLM proxy rubric is not real-LLM quality |
| Evaluation | `research/end-to-end-experience-lab` | `aab28ba` | A | Findings/fixes adopted (A1/A2 verified); frozen adapter has 2 hardcodes; harness not runtime feature |
| Context/cost | `research/cognitive-context-compiler` | `6fe3699` | C | Comparison-only; 30% API input reduction target missed (proxy E +47.16% cost vs A at 1024); no default replacement |
| Engine | `research/autonomous-engine` / `research/phase7-restore` | `c312ee4` | A | v3 engine + parity fixture adopted; restore is identical-tip mirror, not duplicate evidence |

New research branches observed after the Phase 11/12 matrices: `research/character-visual-consistency-lab` + stage2/3,
`research/cognitive-context-compiler`, `research/embodied-intelligence-lab`, and the newer
`research/cognitive-intelligence-lab` tip `7f4e7ff` (adds external-tech adoption + existing-knowledge integration on
top of the `6b18f76` commit referenced by Phase 12). `research/active-perception-stage8` moved forward remotely to
`89138cc` (WIP); the paused Stage 8 worktree in this workspace was left untouched.

## 3. Product baselines checked (not research branches)

- `feature/phase10-integrated-companion` / `feature/phase10-e2e-fixes` (`10dacab`, `7eb2ffc`): independently verified in
  A1–A4 (E2E 41/43 clean rerun; E2E-001/003 probes; JVM 471/471 at `7eb2ffc` = 467 baseline + 4 added tests; CI
  `Engawa APK` run `50449448237` 4/4 jobs success); residual findings PS-01..08, SRC-01..05 are in
  `PRIVACY_AUDIT.md` / `AUDIT_REPORT.md`.
- `feature/phase11-research-integration` (`1c91ef1`) and `feature/phase12-personal-companion` (`7389280`): latest
  product reports (Phase 12: JVM 538 tests, CI run `50477435966` 4/4 jobs success, Android 15 emulator 56 pass/0 fail/
  7 skip, paid API 0/$0, Motorola edge 40 untested) were read for context but not re-executed by this Phase 10/11
  baseline audit session. Phase 13 development started from `7389280` in another division's worktree
  (`Engawa-phase13`, feature/phase13-cognitive-companion) and was not touched here.

## 4. Key conclusions for integration planning

1. **Do not default-adopt Graph Memory or full knowledge-base expansion.** Graph Memory 100k synthetic DB is
   150.36 MB and p95 146.58 ms (PPR 130.43 ms), missing the stated target; full ConceptNet/ATOMIC/etc. expansion is
   large and ConceptNet expansion degraded CSQA (per branch report) — per Phase 13 constraints these stay out of
   default search / full expansion.
2. **Real-data evidence is decisive.** Stage 3 memory achieves 100k file 15.78 MB / p95 6.86 ms on a synthetic corpus
   but misses public LongMemEval targets (session .844, evidence .780, reject .300, over-abstention .130) and reports
   284–465 MB desktop heap at 100k — keep research/shadow or opt-in, not default. Raw world extraction is low on public
   texts (Aozora .346/.231, long-video .333). Synthetic 1.0 scores are upper bounds only.
3. **Reuse existing cognitive anchors.** Product already has EventTimeline/CommonEvent/NarrativeEventProfile
   (Stage 7/long-video), `WorldModelSession`/world:v1 (dynamic-world), `NarrativeMemory`/`Predictions`, `Appraisal`/
   `MiruEmotionDynamics`, `PersonalityLayer`/prompt assembler, and opt-in `PersonalAdaptation` EMA (Phase 12). New
   Phase 13 work should connect via shared event/evidence IDs rather than build parallel world models; keep
   unproven components shadow/opt-in.
4. **Cost claims need measurement.** No lab measured real DeepSeek billing (all 0 paid calls). Token counts in the
   cognitive lab are character approximations, the context compiler's units are UTF-8 proxy units, and Stage 8 /
   Stage 4 cost figures are simulation/assumption-based. See `API_COST_AUDIT.md` for the measured-vs-estimated split.
5. **Open research lanes:** Stage 8 (WIP; GPU session paused), embodied conflict arbitration, character static
   calibration to continuous-video/device validation, and Phase 13's cognitive integration only after real-data
   validation or behind opt-in/shadow flags.
