# Android Perception Handoff Specification (`ANDROID_PERCEPTION_HANDOFF.md`)

**Target Integrators:** DeepSeek / Astra / Android maintainers  
**Baseline Codebase Audited:** `feature/phase8-memory` (`7b798e6`, PR #19 tip)  
**Design Principle:** Reuse existing `ScreenAccess`, `PlaybackService`, `YamNet`, `PlaybackWords` (`sherpa-onnx 1.12.14`), `tensorflow-lite 2.16.1`, `Cognition`, `AutonomyPerception`, `AutonomyBridge`, `AutonomyHost`, and `DeepSeekProtocol`. **Do NOT reintroduce any on-device general LLM. Do NOT add ONNX Runtime separately (`sherpa-onnx` already embeds ONNX Runtime 1.17.1). Do NOT send every frame to DeepSeek API.**

---

## 1. Priority Integration Roadmap (Ordered by Proven Impact / Risk Ratio)

### Tier 1 — Immediate Adoption Candidates (High Impact, Zero New Runtime Dependencies)

| # | Upgrade | Exact Android Hook Points | Concrete Change | Failure Fallback |
|---|---|---|---|---|
| **1A** | **Silero VAD v5 Gate & Phrase Segmentation (MIT, ~2 MB ONNX)** | `SoundModel.java` (L10–44), `PlaybackService.java` (L94–131), `PhraseBuffer.java` (L6–25), `SoundWindow.java` (L24–41) | Download SHA-256 pinned `silero_vad.onnx` alongside SenseVoice in `SoundModel.java`. Run via `sherpa-onnx` (`VoiceActivityDetector` / `SileroVadModelConfig` already in `sherpa-onnx-1.12.14.aar`!). Use neural speech probability (`threshold=0.45`) instead of `-49 dB` energy gate to open/close `PhraseBuffer` utterances and gate `PlaybackWords` ASR calls. | If `silero_vad.onnx` is missing, corrupt, or throws `RuntimeException`/`OutOfMemoryError`: log reason in `DecisionTrace`, release VAD handle, and fall back transparently to existing `SoundWindow (-49 dB)` + `PhraseBuffer`. |
| **1B** | **Unlock SenseVoice Multilingual Auto-Language** | `PlaybackWords.java` (L50: `model.getSenseVoice().setLanguage("ja")`) | Change `"ja"` → `"auto"` (or expose optional setting defaulting to `"auto"`). Verified on FLEURS: JA CER unchanged (`0.103 → 0.104`) while EN/ZH work seamlessly on mixed-language games/films. **Never** promote `out.getEmotion()` to factual state (RAVDESS OOD Macro-F1 = `0.078`). | Revert to `"ja"` via config flag if regression observed on Japanese real-device streams. |
| **1C** | **Fix `AutonomyPerception.java` Regex Blind Spots & `frame.motionScore` / Visual Stats** | `ScreenAccess.java` (L215–223, L308–321), `AutonomyBridge.java` (L19–29, L67–74), `AutonomyPerception.java` (L27–39, L116–130, L155–160), `Cognition.java` (L76) | 1. Fix `WIN`/`LOSS` regexes (`\bwin\b` missed `WINNER`! Add `winner|low\s*hp|warning\s*[:：]?\s*boss|k\.o\.|knockout|stage\s*clear` cautiously, keeping observed-fact vs inference separation).<br>2. In `ScreenAccess.java`, compute lightweight pure-Java Bitmap stats on the already-captured `scaled` bitmap (~1ms, 0 MB extra model): `dhashHamming`, `borderRedRatio`, `laplacianMotionVar` (populates `AutonomyTypes.Frame.motionScore` instead of hardcoded `0.0` in `AutonomyBridge.tick` L68!).<br>3. Raise `Cognition.java` L76 `dHash` scene-cut gate from `>= 8` (real-film Precision 0.225!) to `>= 20` (Precision 0.486, F1 0.636) for hard cut triggers, while using `>= 8` only with corroborating audio/OCR/border-red cues. | If bitmap stats fail or bitmap is null: pass `motionScore = 0.0`, `borderRedRatio = 0.0` (identical to current Phase 8 behavior; preserves 1,676-tick v3 parity when stats are disabled). |
| **1D** | **Adaptive Turbo Sampling (3s Base / 1s Audio-or-Delta Burst / 10–20s Static)** | `Cognition.java` (L9–25, L53–73), `MuseOverlay.java` (L1430, L1466, L1549), `ScreenAccess.java` (L182: 1100ms min gap) | Extend `Cognition.interval()` with a `"Turbo"` preset: 3,000ms base, 1,100–1,500ms burst for 4–6s triggered immediately by Silero VAD speech onset, YAMNet salient hit, `+12 dB` spike, or visual delta; back off to 10,000–20,000ms after 3 unchanged frames. **Never** call DeepSeek every tick—only escalate on Layer-1/2 event triggers under existing hourly budget & thermal/battery throttling (`conserveObservationPower()`). | Under thermal throttling, low battery (≤20%), PowerSaveMode, or frame backpressure (`captureInFlight` / `AutonomyHost.busy`): drop automatically to 10s/20s slow mode. |
| **1E** | **Shared PCM Subscription Architecture (AIRI v3.2 Pattern)** | `PlaybackService.java` (L86–135) | Decouple `AudioRecord` capture thread from `YamNet`, `SileroVAD`, and `PlaybackWords` via bounded per-consumer ring queues (`maxBufferedMs`: VAD 1s, YAMNet 2s, ASR 8.5s) so slow ASR decoding never starves VAD or YAMNet triggers. | Retain existing generation counter (`token == generation`), single-UID filter, and `allowed()` recheck on every delivery. |

### Tier 2 — Conditional / Auxiliary Adoption (After Multi-Domain Non-NC Retraining)

| # | Upgrade | Integration Role | Strict Preconditions Before Production |
|---|---|---|---|
| **2A** | **Lightweight Temporal Multimodal Escalation & Conflict Gate (~16 KB INT8 TFLite or Pure-Java JSON)** | Runs in `AutonomyHost` worker thread right before `engine.step()` using ONLY Android-observable 31-dim features (12 Java visual/OCR stats + 19 YAMNet/DSP features × 4 ticks). Outputs `event_type`, `importance`, `uncertainty`, and `abstain_due_to_conflict`. | **DO NOT ship the Phase 5 research `.tflite` checkpoint in commercial releases** (trained on 1 simulated game + CC-BY-NC-3.0 ESC-50 stems, and showed cross-palette variance `0.336 ± 0.167` on `test_id` across 5 seeds). Retrain on diverse real multi-game / anime / reading captures with strictly CC0/CC-BY/owned audio first, and use strictly as an **auxiliary escalation/abstention signal** alongside deterministic rules! |
| **2B** | **Selective DeepSeek Flash Vision Escalation with Clean OCR Gating** | `AutonomyHost.java` (L200–209), `DeepSeekProtocol.java` (L26–40) | Attach image ONLY when Layer-1/2 flags high `importance` OR `abstain_due_to_conflict` (targets ~15–30% of sampled ticks, NEVER every frame). **Phase 2 Lesson:** Do NOT inject noisy/empty OCR text into a Vision prompt (`Qwen3-VL` visual-only recall dropped `0.600 → 0.400` when raw empty/noisy OCR was appended!). Only include OCR string if `ocr.length >= 6` and non-gibberish. |

---

## 2. Model Input / Output Contract (`PerceptionPacket v1`)

Formal JSON Schema: `configs/PERCEPTION_PACKET_SCHEMA.json`  
Sample verified outputs: `results/sample_perception_packets_v3.jsonl`

### Mapping `PerceptionPacket` → Existing v3 `AutonomyBridge.Observation`
| `PerceptionPacket` Field | Target in `AutonomyBridge.Observation` / `AutonomyTypes.Tick` | Invariant |
|---|---|---|
| `timestamp` | `wallMs` / `tSec` | Monotonic; never mix `elapsedRealtime` and `uptimeMillis` |
| `observed_facts` | `screenText` / `frame.sceneDescription` (sanitized) | **Facts only** (e.g., `"YAMNet:applause(0.82)"`, `"OCR:'STAGE CLEAR'"`); never speculation |
| `speech_text` | `subtitle` (when lower-OCR empty) or speech channel | Always VAD-gated; passed through `AutonomyPerception.sanitize()` prompt-injection defense |
| `audio_evidence.yamnet_top_hits` | `audio` (`List<AutonomyTypes.AudioEvent>`) | Existing 12 categories + duration |
| `emotion_estimate` | Advisory metadata ONLY (`is_uncertain_hypothesis: true`) | **Never** overwrite confirmed `PredictionJudge` or `StoryGraph` facts! |
| `abstain_due_to_conflict` & `uncertainty` | New boolean/double gate in `AutonomyHost` before `think` / `perform` | When `abstain_due_to_conflict == true` (e.g., visual trophy + defeat/crying audio): suppress decisive win/loss speech; either escalate to DeepSeek with `"visual and audio cues conflict"` OR emit neutral curious/attentive non-verbal look (`curious_lean`) |

---

## 3. Required Regression Tests Before Merging Any Android Perception PR

1. **JVM Unit Tests (`./gradlew :app:testDebugUnitTest`):**
   - Preserve 100% pass rate on all existing **275 JVM tests**, including `AutonomyParityTest` (1,676-tick v3 parity!), `Phase8EvalTest` (frozen `phase8c` / `phase8n` SHA-256 check), and `ApiUsageTest`.
   - Add `SileroVadGateTest`: clean multi-speaker turn gap, +3 dB BGM turn gap, digital silence, white noise, fallback when `silero_vad.onnx` missing.
   - Add `PerceptionConflictAbstentionTest`: visual win + audio crying/defeat sets `abstain_due_to_conflict=true`, suppresses win speech, does not falsely settle `Predictions`.
   - Add `AdaptiveTurboIntervalTest`: verify 3s base → 1.1s burst on audio spike → 10s/20s backoff on static dwell → forced slow mode at battery ≤20% or thermal warning.
2. **Android 15 Emulator Tests (`connectedDebugAndroidTest`):**
   - Preserve 40/40 Android 15 tests (`ScreenObservationTest`, `PlaybackTest`, `AutonomyDeviceParityTest`, `UpgradeFrom051Test`).
   - Add `PlaybackTest.sileroVadRejectsSilenceAndSegmentsSpeechUnderBgm`.
3. **Real-Device Validation Checklist (Motorola edge 40 — CURRENTLY UNVERIFIED!):**
   - Measure 60-minute continuous Turbo co-viewing (`dumpsys meminfo`, `dumpsys thermalservice`, `dumpsys battery`, `dumpsys gfxinfo`).
   - Verify actual `AudioPlaybackCapture` latency, RAM/PSS delta of Silero VAD + YAMNet + SenseVoice running concurrently, and DeepSeek API hourly cost/cache hit rate under real games & anime apps.
   - Verify privacy boundaries: IME open, Keyguard locked, excluded/unpermitted apps, and `observeVision=false` immediately halt capture and cancel in-flight callbacks.

---

## 4. Integration Kickoff Checklist for DeepSeek & Astra

- **Android Source Base Path:** `engawa/app/src/main/java/dev/muse/plus/` (audited against `feature/phase8-memory` @ `7b798e6`).
- **Branch Discipline:** Do **not** merge `research/perception-lab` into `main`. Create small, independently testable Android feature PRs (recommended order: **1A Silero VAD v5** → **1B SenseVoice `"auto"`** → **1C Visual Stats / `dHash >= 20` / Regex fixes** → **1D Adaptive Turbo + 1E Shared-PCM** → **2B Selective Vision Escalation**).
- **Pre-PR Verification Commands (inside `engawa/`):**
  ```bash
  ./gradlew :app:testDebugUnitTest
  ./gradlew :app:lintDebug
  ./gradlew :app:connectedDebugAndroidTest   # Android 15 emulator (40+ tests)
  ```
- **Excluded Non-Commercial Artifacts:** Phase 5 `.tflite` / `.pt` / gate-weight checkpoints (`checkpoints/`) and `results/reading_ocr_cache.json` are intentionally excluded from Git via `.gitignore` (CC-BY-NC-3.0 ESC-50 / CC-BY-SA-4.0 ScienceQA boundaries) and stored only in Google Drive (`/content/drive/MyDrive/Engawa_Perception_Lab`). Tier-1 upgrades (1A–1E) require **zero** Phase 5 checkpoints.
- **License Notices to Add/Retain (`engawa/app/src/main/assets/notices/`):**
  - Add Silero VAD v5 MIT license notice when landing PR 1A.
  - Retain existing `AIRI-MIT.txt`, YAMNet Apache-2.0, and FunASR `MODEL_LICENSE` user-consent download flow.

