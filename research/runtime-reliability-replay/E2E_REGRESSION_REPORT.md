# E2E Regression & Replay Report — Phase 14

- **Target:** `origin/integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14 unified integration)
- **Adapter:** `evaluation/java/dev/muse/plus/RuntimeReplayTest.java`
- **Fixture:** `fixtures/scenarios.json` (synthetic; documented in `fixtures/README.md`)
- **Raw evidence:** `evidence/replay/replay/REPLAY_TRACE.json`, `evidence/replay/replay/REPLAY_METRICS.csv`, `evidence/replay/dev.muse.plus.RuntimeReplayTest.xml`
- **Baseline archive:** earlier Phase 13 `eb378c5` run is retained under `evidence/phase13-eb378c5-replay/` for traceability (it used the pre-Stage8 adapter without the `stage8_signals` stage).
- **No network, no paid API, no GPU, no device/emulator.**

## 1. Objective and reuse decision

This adapter evaluates whether the latest integrated build carries each of the six shared-experience families (game, anime, reading, study, casual chat, idle) through the integrated pipeline:

> recognition → (Phase 14 Stage 8 gate signals) → world model → memory retrieval → emotion appraisal → speech decision → body expression → API consultation

It reuses the existing E2E lab's scenario taxonomy and evidence-labeling discipline (product processing vs simulated/mock inputs), and calls real product classes at Phase 14. The frozen E2E lab runner itself (older ref `aab28ba`) was **not** executed against the new classes because it predates Phase 13/14 and targets an older class layout; this branch provides a runnable adapter for the latest integrated build instead. Media-pack OCR/ASR proxy evaluation from the old lab is not recreated here.

## 2. Stage contract: what is real product code vs simulated / stubbed

Every trace entry carries a `source` label. Exact boundary in this adapter:

| # | Stage | Product code executed | Input / boundary | Source label |
| --- | --- | --- | --- | --- |
| 1 | Recognition | `ContextEngine.activity/frame/sound/words/userChat/snapshot` | Synthetic OCR text, audio labels, dialogue and user-chat text are injected as **simulated perception inputs**; no ML Kit/SenseVoice/YAMNet inference | `PRODUCT+SIMULATED_INPUT` |
| 2 | Stage 8 gate signals (Phase 14) | `Stage8GateSignalState.acceptLegacySceneCut/recordVadEvidence/recordAsrDialogue/acceptYamnet/snapshot` + `Stage8RuntimePolicy` | **Synthetic numeric/text cues** feed product state: new text = legacy scene cut 0.75; salient fixture audio = YAMNet-like hit; dialogue = ASR interval; non-empty audio = VAD evidence. No S8-CNN/HGB8 model is bundled/enabled, so snapshots report `degraded=true`; values are not real model outputs | `PRODUCT+SIMULATED_INPUT` |
| 3 | World model | `WorldModelSession.observeScreen/recordForeshadow/recordPrediction/resolvePrediction/drainHighlights/promptContext/statsJson` plus `CognitiveCompanion` on the shared `Ev` log | Synthetic screen/audio/person text; no real media | `PRODUCT` |
| 4 | Memory retrieval | `MemoryArchive.add/search` | Synthetic memory rows seeded into an in-memory `NarrativeMemory.Persistence`; no SQLite/device store | `PRODUCT` |
| 5 | Emotion appraisal | `CognitiveCompanion.appraisal().appraise(OccAppraisal.Input, now)` | Fixture supplies explicit synthetic OCC variables (actual/expected/agency/person/history/intensity/certainty/payoff/hit); it is **not** inferred from pixels/audio | `PRODUCT` |
| 6 | Speech decision | `CompanionPolicy.dispatchGate`, `SpontaneousSpeechIntegration.features(...Stage8GateSignals...)`, `SpontaneousSpeechIntegration.observe`, `SpontaneousSpeechGate.inferDistilled` | Phase 14 canonical 22-feature mapper with Stage8 snapshot + OCC `peek`; legacy gate authoritative; SHADOW observation diagnostic; distilled outcome is evaluation-only policy input | `PRODUCT` |
| 7 | Body expression | `EmbodiedBody.event/tick`, `SpontaneousEmbodiedBridge.deliver` | Product arbitration/engine; test `Presenter` stub accepts/reports clips; no WebP/Canvas rendering | `PRODUCT` |
| 8 | API consultation | `DeepSeekContextBridge.buildPlan`, `DeepSeekProtocol.request` | Request plan and wire JSON only; **no HTTP client, no endpoint contact, no paid call** | `PRODUCT_PLAN+NO_NETWORK` |

Test-only pieces: `MapPersistence` (in-memory `NarrativeMemory.Persistence`), the presenter lambda inside `RuntimeReplayTest`, and `ReplayHooks` variants. They are explicitly **not** product behavior.

## 3. Scenario fixtures

All strings, work titles, people (`ミナ`), apps (`com.example.*`) and memories are synthetic. Each scenario has 1–3 events; app/activity are seeded with `ContextEngine.activity(..., manual=true)`.

| Scenario | Family | Events | Synthetic content summary |
| --- | --- | ---: | --- |
| `game_action` | game | 3 | STAGE CLEAR / HP pinch / comeback; audio cues; prediction resolution; silent ATTENTIVE_TENSE hint |
| `anime_emotional` | anime | 3 | Episode 3 dialogue, foreshadow/payoff, quiet parting; prediction resolution; DELIBERATE plan |
| `reading_quiet` | reading | 3 | Repeated static reading passage then new chapter; quiet book moments |
| `study_focus` | study | 3 | Gauss-law notes, problem 4, STAGE CLEAR understanding |
| `chat_consult` | casual chat | 1 | User asks how to enjoy the work; one user-chat event |
| `idle_static` | idle | 3 | Empty screen/audio frames; quiet idle |

## 4. Results — Phase 14 baseline vs hook variant

Two `ReplayHooks` implementations run the exact same six scenarios:

- `baseline-product`: existing product behavior; `Stage9ModelContract.decide(false, CHAT)` resolves to `existing_ai_mode`; `guardProposal` is identity; `allowSpontaneous` is true.
- `personality-guard-variant`: a **demonstration** future personality/Stage 9-style hook; it invokes `PersonalityLayer.guardChatAnswer` on API proposal JSON (null-checked; plan is rebuilt unchanged because no real personality transform exists yet), suppresses all silent embodied hints (`allowSpontaneous=false`), and verifies `Stage9ModelContract.decide(true, CHAT)` fails closed when no candidate is bundled/registered. It does not replace a real Stage 9 model.

### 4.1 Baseline run metrics (Phase 14)

| Scenario | Recognition events | World ops | Memory hits (max) | Appraisal (dominant / intensity) | Legacy gate (consult / local) | SHADOW decision | Policy eval decision / hint | Body sequence | API plans offered | Last API route / JSON chars |
| --- | ---: | ---: | ---: | --- | --- | --- | --- | --- | ---: | --- |
| `game_action` | 10 | 8 | 2 | joy / 0.5544 | true / NONE | SPEAK | SILENT_EMBODIED / ATTENTIVE_TENSE | `win;nod;tense` | 0 | NONE / 0 |
| `anime_emotional` | 9 | 9 | 2 | joy / 0.3614 | true / NONE | SPEAK | SPEAK / NONE | `tense;tense;interesting` | 1 | DELIBERATE / 241 |
| `reading_quiet` | 4 | 8 | 2 | satisfaction / 0.1197 | true / NONE | SPEAK | SPEAK / NONE | `interesting;interesting;interesting` | 3 | DELIBERATE / 175 |
| `study_focus` | 5 | 8 | 2 | joy / 0.1563 | true / NONE | SPEAK | SPEAK / NONE | `interesting;interesting;win` | 3 | DELIBERATE / 192 |
| `chat_consult` | 2 | 4 | 2 | neutral / 0.0248 | false / WAIT | IGNORE | IGNORE / NONE | `interesting` | 0 | NONE / 0 |
| `idle_static` | 3 | 8 | 1 | neutral / 0.0000 | true / NONE | SPEAK | IGNORE / NONE | `interesting;interesting;interesting` | 0 | NONE / 0 |

Phase 14 note: `idle_static` now evaluates to `IGNORE` (no API plans) under the canonical feature mapping, whereas the earlier Phase 13 adapter mapped legacy features and offered 3 FAST plans. `chat_consult` remains IGNORE. `game_action` remains SILENT_EMBODIED/ATTENTIVE_TENSE. All runs report `stage8_degraded_last=true` because the opt-in Stage 8 CNN/HGB8 models are not bundled/enabled; legacy scene/audio/ASR/VAD evidence still feeds the product snapshot.

### 4.2 Variant comparison

| Scenario | Baseline body sequence | Variant body sequence | Difference cause |
| --- | --- | --- | --- |
| `game_action` | `win;nod;tense` | `win;nod;interesting` | Variant suppresses the silent ATTENTIVE_TENSE hint, so the fallback flash body event (`interesting`) runs instead |
| `anime_emotional` | `tense;tense;interesting` | `interesting;interesting;interesting` | Variant suppresses silent embodied hints on early events |
| `reading_quiet`, `study_focus`, `chat_consult`, `idle_static` | same | same | No silent embodied hint in these runs; API decision/body path unchanged |

This demonstrates the comparison extension point for future Stage 9 models or personality modules without changing fixtures, harness stages or product code. The variant is only a harness demonstration, not an evaluation of a real Stage 9 model (none is bundled/eligible at `9b9745e`; `Stage9ModelContract.decide` fails closed).

### 4.3 Aggregate replay metrics (final Phase 14 run)

- Runs: **12** (6 scenarios × 2 variants).
- Trace entries: 8 for single-event `chat_consult`; 24 for 3-event scenarios; 25 for `anime_emotional` (extra foreshadow/prediction world op). Every run contains all 7 required stages plus the Phase 14 `stage8_signals` stage.
- Body clips presented (sum of `EmbodiedBody.stats().starts`): **32**.
- API plans offered (product `DeepSeekContextBridge.buildPlan` with `shouldCallDeepSeek=true`): **14** (7 per variant: anime 1 + reading 3 + study 3).
- Shadow telemetry: `calls=32`, `agree=16`, `avoidedApi=16` (numbers only; SHADOW is diagnostic and does not drive legacy decisions).
- Network calls: **0**; paid API calls: **0**.
- Prefix SHA-256 for all offered plans: `5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c` (208-character constant system prompt).

## 5. Regression interpretation / gaps

- The adapter is a **regression harness for the latest build**: if any required stage stops being reachable, drops a source label, produces an invalid/unknown animation id, produces a body clip for an inferred result, or loses the Stage8 signal stage, the JUnit assertions fail.
- `RuntimeReplayTest` records emotion/animation/API plan outcomes as comparison metrics; it does not impose a desired emotion label or animation choice beyond product validity.
- The replay proves product-path wiring and feature-mapping behavior in the JVM, not real-device rendering, real Stage 7/8 perception models, or real perception accuracy. Real-media replay with actual PNG/WAV/OCR/ASR from the older frozen lab was not rerun here; that remains a separate device/media validation item.
- Memory retrieval uses `MemoryArchive` (legacy archive path) with in-memory persistence; it does not exercise the opt-in Stage 2 episodic engine or real SQLite. Separate fault probes (`MEM-02`, `MEM-03`) cover the episodic/delete paths where the two confirmed defects exist.
- `Stage8GateSignals` inputs are synthetic numeric/text proxies, not S8-CNN/HGB8 outputs; `degraded=true` is expected in this environment.

## 6. How to add a future Stage 9 / personality variant

1. Add a new `RuntimeReplayTest.ReplayHooks` implementation (name, model id resolution through `Stage9ModelContract.decide`, optional proposal guard and spontaneous policy).
2. Add it to the `ReplayHooks[]` array in `sixScenarioReplayTracesProductStagesAndComparesHookVariants`.
3. Keep `fixtures/scenarios.json`; do not edit product code or harness stages.
4. Run `runner/run_replay_suite.py` (default target `9b9745e`) and compare `REPLAY_METRICS.csv` / `REPLAY_TRACE.json` across variants. A real Stage 9 candidate must be registered, bundled, license-cleared, versioned and SHA-256 pinned per `Stage9ModelContract`; otherwise the contract must fail closed to the existing path.
