# Phase 0 Audit Report: Environment & Existing Perception Implementation

- **Audit Date (UTC):** 2026-12-17
- **Repository:** `https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-`
- **Research Branch:** `research/perception-lab` (branched from latest Phase 8 tip `origin/feature/phase8-memory` @ `7b798e6`, without modifying `main` or any existing branch)
- **Audited References:** Issue #18, Issue #5 (§1–§10), PR #16 (`feature/phase8-autonomous-engine`), PR #17 (`feature/phase8-integration`), PR #19 (`feature/phase8-memory`), `README.md`, `engawa/PROGRESS.md`, `engawa/PHASE8_REPORT.md`, `engawa/AUDIO_EVALUATION.md`, `engawa/CO_VIEWING_SYSTEM.md`, `engawa/ENGINE_INTERFACES.md`, `engawa/OSS_DEPENDENCIES.md`, `engawa/OSS_RESEARCH.md`.

---

## 1. Hardware & Software Environment (Measured)

| Resource | Measured Value |
|---|---|
| GPU | **NVIDIA A100-SXM4-80GB** (81,920 MiB VRAM, Driver 580.82.07, CUDA 13.0) |
| CPU | 12 × Intel Xeon @ 2.20 GHz |
| System RAM | 167 GiB (164 GiB available) |
| Disk (`/content`) | 236 GB available |
| Python / PyTorch | Python 3.13.18 · PyTorch 2.14.1+cu130 · torchvision 0.29.1 · torchaudio 2.11.0 |
| Core ML Libraries | `transformers 5.24.1`, `accelerate 1.16.0`, `timm 1.0.31`, `tensorflow 2.21.0`, `ai-edge-litert`, `sherpa-onnx`, `faster-whisper`, `demucs`, `ultralytics`, `rapidocr-onnxruntime`, `opencv 4.14.0`, `librosa 0.11.0`, `jiwer`, `imagehash` |
| Google Drive (`/content/drive/MyDrive/Engawa_Perception_Lab`) | Not yet mounted during autonomous start (OAuth approval required in Colab browser); local staging + SHA-256 manifest maintained at `/content/perception_lab_backup` and synced automatically as soon as Drive is mounted |

---

## 2. Existing Engawa Perception Architecture Audit

### 2.1 Visual Perception Stack (Current Android Code)
| Component | Implementation | Status | Key Gaps / Bottlenecks |
|---|---|---|---|
| Screen Capture & Privacy Gate | `ScreenAccess.java` (`takeScreenshotOfWindow`, max edge 1280px, JPEG q72, 1.1s min gap, Accessibility tree max 600 nodes, IME/Keyguard/Password/Confidential filter) | **Implemented & Emulator-tested** | Cannot see non-text graphics (characters, health bars without numbers, facial expressions, enemy positions, explosions, diagrams, formulas). |
| Perceptual Diff | `ScreenAccess.differenceHash` (9×8 grayscale 64-bit dHash; Hamming ≥8 partial, ≥20 large cut) | **Implemented & Tested** | Vulnerable to meaningless rapid camera motion / particle bursts; misses small transient UI popups / icons / HP bar depletion. |
| OCR & Subtitle Tracking | ML Kit Japanese & Chinese v2 (`16.0.1`), lower 40% bounding-box heuristic (`box.centerY()*5 >= height*3`) | **Implemented & Emulator-tested** | Lower-40% heuristic fails for top-banner toasts, game center notifications, RPG dialogue boxes, comic speech bubbles, equations, and non-text scenes. |
| Stage-1 Rule Events | `EventDetector.java` (19 outcome words, free-standing integer diff, Jaccard token diff, 10-min dwell) | **Implemented & JVM-tested** | Purely lexical; misses visual-only victories/defeats, character entrances/exits, visual foreshadowing, silent emotional scenes. |
| Temporal Burst & Sampling | `Cognition.java` (AIRI `5d6f9a0` 6-slot sliding window, 10s normal / 3s burst / 20s static; 3.5s audio-visual proximity link to YAMNet Cheer/Applause) | **Implemented & JVM-tested** | 10s normal interval misses 1–3s transient game events/subtitles; proximity link only joins 2 YAMNet categories (`歓声`, `拍手`). |
| M1 Perception & Attention (v3) | `AutonomyPerception.java` (multi-tick Jaccard novelty, HUD ticker oscillation dampener, EMA predictive surprise, prompt-injection sanitizer, regex emotion cues) | **Implemented & 1,676-tick Parity-tested** | `frame.sceneDescription` is empty `""` and `motionScore` is hardcoded `0.0` on Android (`AutonomyBridge.tick` L68)! Relies almost entirely on OCR text + regex keywords. |
| DeepSeek Flash Vision | `DeepSeekProtocol.java`, `AutonomyHost.java` (base64 JPEG attached only with explicit `deepseekImages` & `observeVision` consent, rate-limited 45–120s) | **Implemented; Mock-tested; Live Vision unverified** | High latency (~1.7–2.0s+); cannot run per-frame due to cost & latency; needs high-precision on-device visual gating. |

### 2.2 Audio Perception Stack (Current Android Code)
| Component | Implementation | Status | Key Gaps / Bottlenecks |
|---|---|---|---|
| Playback Capture | `PlaybackService.java` (`AudioPlaybackCapture`, single UID, 16 kHz mono PCM16, 4000-sample / 250ms blocks) | **Implemented; Live AudioPlaybackCapture unverified on real device** | Cannot distinguish silence from capture-blocked apps; single-threaded consumer coupling. |
| Energy Gate & Segmentation | `SoundWindow.java` (`-49 dB` busy gate, `+12 dB` spike, ZCR > 0.1625) + `PhraseBuffer.java` (500ms quiet tail, 8s/6s cap, 400ms overlap) | **Implemented & JVM-tested** | Energy-only segmentation fails completely when continuous BGM plays under speech (never hits `-49 dB`, causing arbitrary 6–8s hard cuts that break words). |
| Acoustic Event Classifier | `YamNet.java` + `AcousticEvents.java` (MediaPipe `yamnet.tflite`, 975ms window, 1.0–1.5s stride, 521→12 grouped categories, 0.68/0.32 EMA, 0.56/0.29 & 0.38/0.21 thresholds) | **Implemented; ESC-50 6-group host-tested (fold 1–3)** | Misses game-specific SFX (hit/KO/fanfare/level-up), confuses crying/laughing/animal, limited recall (68.5% on tuned 6-group ESC-50), no BGM-vs-SFX separation. |
| On-Device Speech Recognition | `PlaybackWords.java` (`sherpa-onnx` 1.12.14 + `SenseVoiceSmall` int8 ONNX, forced `language="ja"`, CPU 2 threads) | **Implemented; Small 4-sample TTS + 1 `ja.wav` tested** | Hardcoded `"ja"` hurts EN/ZH code-switching; untested on overlapping BGM+speech, multi-speaker dialogue, real noisy anime/game audio; no speaker diarization/turn detection. |
| Multimodal Fusion | `Cognition.java` (3.5s Cheer/Applause proximity) & `AutonomyPerception.java` (additive salience bonus) | **Minimal Rule-only** | No learned or temporal cross-modal fusion, no contradiction/uncertainty abstention between vision and audio, no cross-modal entity/event grounding. |

### 2.3 Audit Matrix: Implemented vs. Experimented vs. Missing vs. Unverified
- **Implemented & Verified (JVM / Emulator):** `ScreenAccess`, `EventDetector`, `Cognition`, `AutonomyPerception` (v3 parity 1,676 ticks), `YamNet` + `AcousticEvents`, `PlaybackWords` (SenseVoice int8), `NarrativeLink` + `PredictionJudge` (phase8c 0.80), `AutonomyMemory.grounded` (phase8n 3/3), `ApiUsage` SQLite v4.
- **Experimented Previously (Not Adopted / Audited):**
  - On-device Qwen3.5 (0.8B/2B/4B) & MiniCPM5-1B: **Retired** (PR #16; latency/RAM/recall inferior to v3 + DeepSeek).
  - Prior GPU distillation (Issue #18 Audit v2): **Invalidated** due to 34.7% synthetic template leakage (224/645) and 5 Android-unavailable features. Strict OOD re-eval showed rule baselines beating naive distilled MLPs on action routing (0.648 vs 0.636) and emotion (0.652 vs 0.403).
  - Animation Lab sprites (BiRefNet + optical flow): 9/10 WebP candidates passed auto-checks; human inspection & Android integration pending.
- **Not Implemented:** Visual scene/entity/HUD understanding without OCR; temporal multi-frame visual tracking; neural VAD; BGM/speech source separation; multilingual auto-ASR (JA/EN/ZH); speaker turn detection; calibrated multimodal temporal fusion with conflict abstention; structured `PerceptionPacket` with observed-fact vs. inference separation.
- **Unverified on Real Hardware (Motorola edge 40):** Real-device latency, RAM/PSS under continuous perception, thermal throttling, battery drain, live `AudioPlaybackCapture` across real games/video apps, real-world precision/recall.

### 2.4 Project AIRI Latest Inspection (`moeru-ai/airi` @ `132d1ef4eb`, MIT)
Beyond Engawa's earlier inspection of `5d6f9a0` (from which `Cognition.Window` was adapted), `moeru-ai/airi` v0.16.2 introduces:
1. **Shared-Source Subscription Audio Pipeline (`docs/ai/specs/audio-pipeline-api.md` v3.2):** A single physical PCM history (`AudioInput`) with per-consumer independent `maxBufferedMs` leases so slow ASR consumers can lag/drop without blocking fast VAD/event detectors. Directly applicable to Engawa's `PlaybackService`.
2. **Screen Ambient Light & Beat Sync (`use-screen-ambient-light.ts`, `beat-sync.main.ts`):** Lightweight color/luminance and audio beat extraction for low-cost presence/reaction cues without LLM calls.
3. **Structured Vision Capture Lifecycle (`use-vision-screen-capture.ts`):** Explicit stream lifecycle & revocation guards (already well-handled by Engawa's generation token + privacy gates).

---

## 3. Reproducible Baseline Mirror
Implemented in `src/baseline_engawa.py` and verified by `tests/test_baseline_parity.py` (5/5 parity tests pass).
Exact Engawa binary baseline models downloaded and SHA-256 verified:
- `yamnet.tflite`: `4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf` (4,126,810 bytes)
- `SenseVoiceSmall` `tokens.txt`: `f449eb28dc567533d7fa59be34e2abca8784f771850c78a47fb731a31429a1dc` (315,894 bytes)
- `SenseVoiceSmall` `model.int8.onnx`: `c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51` (239,233,841 bytes)
