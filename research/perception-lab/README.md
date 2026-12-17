# Engawa Perception Lab (`research/perception-lab`)

- **Base Branch:** `feature/phase8-memory` (`7b798e6`)
- **Scope:** Isolated GPU perception research artifacts, benchmarks, handoff specifications, and reproduction scripts. **Zero changes to `main` or Android application source (`engawa/`).**
- **Drive Persistent Backup:** `/content/drive/MyDrive/Engawa_Perception_Lab` (verified against `SHA256_MANIFEST.json`)
- **Paid API Spend:** `$0.00` (100% OSS models & open datasets)

---

## Quick Start for DeepSeek & Astra (Android Integration Handoff)

Start by reading [`reports/ANDROID_PERCEPTION_HANDOFF.md`](reports/ANDROID_PERCEPTION_HANDOFF.md) and [`configs/PERCEPTION_PACKET_SCHEMA.json`](configs/PERCEPTION_PACKET_SCHEMA.json).

### Recommended Incremental PR Order (All Hook Paths Under `engawa/app/src/main/java/dev/muse/plus/`)

1. **PR-A — Silero VAD v5 Gate & Phrase Segmentation (MIT, ~2 MB ONNX)**
   - Hooks: `SoundModel.java`, `PlaybackService.java`, `PhraseBuffer.java`, `SoundWindow.java`
   - Uses `sherpa-onnx` (`VoiceActivityDetector` / `SileroVadModelConfig`) already bundled in `sherpa-onnx-1.12.14.aar` (no new runtime dependency).
   - Recovers +3 dB BGM speaker-turn gap detection from `0.20 → 1.00` and cuts non-speech ASR hallucination from `46.7% → 6.7%`.
   - Must keep transparent fallback to `SoundWindow (-49 dB)` if `silero_vad.onnx` is missing/corrupt/OOM.
2. **PR-B — SenseVoice Multilingual Auto-Language & Emotion Guard**
   - Hook: `PlaybackWords.java` (`setLanguage("ja")` → `"auto"`).
   - Keep SenseVoice emotion tags strictly non-factual (RAVDESS OOD Macro-F1 = `0.078`).
3. **PR-C — Visual Hygiene, `frame.motionScore`, & Regex Blind-Spot Fixes**
   - Hooks: `ScreenAccess.java`, `AutonomyBridge.java`, `AutonomyPerception.java`, `Cognition.java` (`L76`: `dHash >= 8` → `>= 20` for hard scene-cut triggers).
   - Populate `AutonomyTypes.Frame.motionScore` from pure-Java bitmap stats (~1 ms, 0 MB extra model) instead of hardcoded `0.0`.
   - Fix `\bwin\b` regex blind spots while strictly separating `observed_facts` from uncertain inferences (`PerceptionPacket v1`).
4. **PR-D — Adaptive Turbo Observation Interval & Shared-PCM Subscription**
   - Hooks: `Cognition.java`, `MuseOverlay.java`, `ScreenAccess.java`, `PlaybackService.java`
   - 3s base / 1.1–1.5s audio-or-delta burst / 10–20s static backoff (cuts short-event miss rate `86.0% → 13.3%`) with mandatory battery (≤20%), thermal, and `captureInFlight`/`AutonomyHost.busy` downgrade.
   - Decouple `AudioRecord` capture from slow ASR decoding using bounded per-consumer ring buffers (AIRI v3.2 pattern).
5. **PR-E (Conditional / Later) — Conflict Abstention & Selective DeepSeek Vision Escalation**
   - Hooks: `AutonomyHost.java`, `DeepSeekProtocol.java`
   - Only attach images on high-importance or `abstain_due_to_conflict` triggers (~15–30% of sampled ticks; **never** every frame). Only append OCR text to Vision prompts when `ocr.length >= 6` and non-gibberish.

### Non-Negotiable Guardrails
- **Do NOT** reintroduce on-device general LLMs (Qwen / MiniCPM).
- **Do NOT** add a separate ONNX Runtime AAR (`sherpa-onnx` already embeds ONNX Runtime 1.17.1).
- **Do NOT** integrate `ultralytics` / YOLO11 (AGPL-3.0 copyleft) or Demucs (`htdemucs`, empirically degraded SenseVoice under 0 dB BGM).
- **Do NOT** ship the Drive-only Phase 5 `.tflite` / `.pt` / gate-weight checkpoints in production/commercial builds (trained using CC-BY-NC-3.0 ESC-50 stems on a single simulated game).
- Preserve **275/275 JVM unit tests** (`AutonomyParityTest` 1,676-tick v3 parity, `Phase8EvalTest`, `ApiUsageTest`) and **40/40 Android 15 emulator tests**.

---

## Pre-Publication Security, License & Redistribution Audit

Before pushing `research/perception-lab` to GitHub, all 49 lab artifacts were audited:
- **API Keys / Credentials / PII:** None present (verified across all scripts, configs, metrics, and reports).
- **Unlicensed / Restricted Datasets:** Raw videos, audio clips, and images live strictly in ephemeral local cache (`/content/perception_lab_cache/`) and are never committed. `results/reading_ocr_cache.json` (containing OCR text from CC-BY-SA-4.0 `ScienceQA` and `DocVQA`) is excluded via `.gitignore` and kept in Drive backup only.
- **Redistribution-Restricted Models & Checkpoints:** All `checkpoints/` (`.pt`, `.tflite`, `engawa_pure_java_gate_weights.json`, trained with CC-BY-NC-3.0 ESC-50 stems) and binary feature caches (`*.npy`, `*.npz`, `*.onnx`, `*.tflite`) are excluded via `.gitignore` and retained exclusively in the private Google Drive backup.
- Full license matrix: [`reports/LICENSE_AUDIT.md`](reports/LICENSE_AUDIT.md).

---

## Deliverables Index

| File | Purpose |
|---|---|
| [`reports/PERCEPTION_LAB_REPORT.md`](reports/PERCEPTION_LAB_REPORT.md) | Executive summary, adoption/research/rejection classification, limitations |
| [`reports/ANDROID_PERCEPTION_HANDOFF.md`](reports/ANDROID_PERCEPTION_HANDOFF.md) | Detailed Android integration spec, exact Java hooks, fallbacks, required tests |
| [`reports/REPRODUCE.md`](reports/REPRODUCE.md) | End-to-end reproduction steps, pinned versions/revisions, Drive SHA-256 verification |
| [`reports/MODEL_COMPARISON.md`](reports/MODEL_COMPARISON.md) | Cross-phase Vision / Audio / Multimodal / Distillation comparison matrix |
| [`reports/LICENSE_AUDIT.md`](reports/LICENSE_AUDIT.md) | Model/dataset licenses, revisions, distillation & commercial compliance rules |
| [`reports/PHASE0_AUDIT.md`](reports/PHASE0_AUDIT.md) | Hardware specs & existing Android perception architecture audit |
| [`reports/DATASET_AUDIT.md`](reports/DATASET_AUDIT.md) | Frozen split definitions (`data/FROZEN_MANIFEST.json`) & leakage checks |
| [`reports/VISION_BENCHMARK.csv`](reports/VISION_BENCHMARK.csv) | 39 measured Vision & observation-interval rows |
| [`reports/AUDIO_BENCHMARK.csv`](reports/AUDIO_BENCHMARK.csv) | 40 measured ASR, Demucs A/B, VAD, ESC-50, RAVDESS rows |
| [`reports/MULTIMODAL_BENCHMARK.csv`](reports/MULTIMODAL_BENCHMARK.csv) | 20 measured 5-seed multimodal ablation & architecture rows |
| [`configs/PERCEPTION_PACKET_SCHEMA.json`](configs/PERCEPTION_PACKET_SCHEMA.json) | Formal JSON Schema for `PerceptionPacket v1` |
| [`results/sample_perception_packets_v3.jsonl`](results/sample_perception_packets_v3.jsonl) | 20 verified sample `PerceptionPacket` outputs (incl. conflict abstention) |
| [`src/baseline_engawa.py`](src/baseline_engawa.py) & [`tests/test_baseline_parity.py`](tests/test_baseline_parity.py) | Python mirror of Engawa Java Layer-1 rules & 5/5 parity tests |
| [`SHA256_MANIFEST.json`](SHA256_MANIFEST.json) | SHA-256 checksums for all lab & Drive backup files |

---

## Unverified Items (Require Real-Device / Follow-Up Verification)

1. **Motorola edge 40 Real-Device Validation:** ARM64 latency, concurrent RAM/PSS (Silero VAD + YAMNet + SenseVoice + ML Kit), 60-minute thermal throttling, battery drain (%/hr), and live `AudioPlaybackCapture` compatibility across real Android games & video apps.
2. **Commercial Real-Game Footage Domain Gap:** Controlled game benchmarks used `simulated_game_aux`; real 3D/AAA Android gameplay requires user-consented device testing.
3. **Live DeepSeek Flash Vision Escalation Cost & Latency:** No paid API calls were executed in this lab (`$0.00`); real Vision escalation hit rate and end-to-end latency need live measurement under existing hourly budget caps.
4. **Commercial-Clean Neural Gate Retraining:** Any future learned escalation/conflict gate requires multi-genre real gameplay/media training data using strictly CC0 / CC-BY / Apache-2.0 / owned audio (zero ESC-50 CC-BY-NC stems).
5. **Japanese Conversational / Anime Emotional Prosody:** Emotion upper-bound was benchmarked on English studio speech (RAVDESS); Japanese prosody remains follow-up work.
