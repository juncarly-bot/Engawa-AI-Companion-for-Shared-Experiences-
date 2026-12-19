# Synthetic replay fixtures

`scenarios.json` is the fixed, reproducible input set for the six E2E replay families:

| scenario id | activity | family | purpose |
| --- | --- | --- | --- |
| `game_action` | ゲーム | game | win/loss HUD text, audio cue, prediction resolution, silent body hint path |
| `anime_emotional` | 動画 | anime | dialogue subtitle, foreshadow/payoff, memory recall, DELIBERATE consult plan |
| `reading_quiet` | 読書 | reading | repeated static text, quiet reading, FAST/DELIBERATE plan checks |
| `study_focus` | 勉強 | study | notes/quiz text, "STAGE CLEAR" style text, memory recall |
| `chat_consult` | 自動 | casual chat | user chat event, IGNORE legacy gate, no API plan |
| `idle_static` | 自動 | idle | empty/static frames, idle fallback, FAST plan |

Every screen/ASR/chat string, work title, person, app package and memory is synthetic. No real user data, media
files, API keys, Astra sealed data or paid API calls are used. The fixture contains only input text/audio labels and
explicit OCC appraisal variables for the product OccAppraisal input; it does not claim real perception accuracy.

## Consumption

- `runner/run_replay_suite.py` copies `fixtures/*` into the throw-away archive's `app/src/test/resources/replay/`.
- `RuntimeReplayTest` loads `/replay/scenarios.json`, drives product classes in-process (Phase 14 target:
  `ContextEngine`, `Stage8GateSignalState`, `WorldModelSession`, `CognitiveCompanion`, `MemoryArchive`,
  `CompanionPolicy`, `SpontaneousSpeechIntegration`, `EmbodiedBody`, `DeepSeekContextBridge`), and writes
  `build/replay/REPLAY_TRACE.json` and `build/replay/REPLAY_METRICS.csv`.
- Fixture text/audio labels are converted to synthetic numeric Stage 8 cues (legacy scene cut, salient audio hit,
  ASR dialogue interval, VAD evidence) for `Stage8GateSignalState`; no S8-CNN/HGB8 model inference is implied and
  snapshots report `degraded=true` when those optional models are absent.
- Adding future Stage 9/personality comparison hooks does not require changing these fixtures: implement another
  `RuntimeReplayTest.ReplayHooks` variant and compare the same scenario rows.

## Evidence labels

- `PRODUCT+SIMULATED_INPUT`: synthetic screen/audio/user text and numeric Stage 8 cue inputs fed to product recognition/signal classes (`recognition`, `stage8_signals`).
- `PRODUCT`: product code executed in the JVM test process.
- `TEST_STUB`: in-memory persistence or display presenter used only to observe product decisions.
- `NO_NETWORK`: request planning / wire-format construction only; no HTTP client or API endpoint is called.
