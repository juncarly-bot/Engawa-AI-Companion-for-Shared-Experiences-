# Engawa Perception Lab: Comprehensive Research Report (`PERCEPTION_LAB_REPORT.md`)

- **Date (UTC):** 2026-12-17
- **Repository / Branch:** `kizoku777/Engawa-AI-Companion-for-Shared-Experiences-` · `research/perception-lab` (branched from `feature/phase8-memory` @ `7b798e6`, zero changes to `main` or existing branches)
- **Compute Environment:** NVIDIA A100-SXM4-80GB (81,920 MiB VRAM, CUDA 13.0), 12-core Xeon, 167 GiB RAM, Python 3.13.18, PyTorch 2.14.1+cu130, Transformers 5.24.1
- **Paid API Spend:** **$0.00** (100% OSS GPU research; no new paid API calls executed)
- **Drive Persistence:** `/content/drive/MyDrive/Engawa_Perception_Lab` (verified with `SHA256_MANIFEST.json`)

---

## 1. Executive Summary

Engawa aims to be a shared-experience AI companion that watches games, anime, movies, books, and study screens alongside the user—understanding what is happening continuously from **eyes (vision)**, **ears (audio)**, and **time (temporal sequence)**, rather than merely running OCR or ASR.

Following a strict anti-leakage protocol (freezing 1,911 evaluation samples across film-disjoint, game-disjoint, speaker-disjoint, actor-disjoint, and fold/`src_file`-disjoint splits **before** running any experiments), we measured both the **GPU performance upper bound** and **Android portability** across Vision (Phase 2), Audio (Phase 3), Temporal Multimodal Fusion (Phase 4), and Knowledge Distillation / INT8 Quantization (Phase 5).

### Key Empirical Discoveries
1. **Vision Upper Bound vs. Current Android Gap:**
   - Current Engawa Layer-1 visual perception (`ScreenAccess` dHash + ML Kit OCR + `AutonomyPerception` regexes) **failed completely (`Recall = 0.000`)** on stylized/unseen game UI events even when OCR read the text accurately (`"K.O. WINNER"`, `"LOW HP!"`, `"WARNING:BOSS"`, `"CROWN CLAIMED"`), because rigid regex boundaries (`\bwin\b`) and OCR-only triggers cannot generalize to unseen wording or visual-only graphics.
   - **Qwen3-VL-8B-Instruct (Apache-2.0)** achieved **0.947 important-event Macro-F1** and **0.000 distractor false-positive rate** on BOTH `test_id` (*NeonPulse*) and 100% unseen `test_ood` (*CavernQuest*) zero-shot, improved real reading/study understanding from **0.805 → 0.965** (cutting error by 81% on math equations & science diagrams), and narrated unseen real cinema (*Sintel*) actions/characters/moods without subtitles.
   - **DINOv2-base** improved real-film shot-cut F1 by **+8.1 pts** over Engawa's `dHash ≥ 20` (**0.717 vs 0.636**), while exposing that Engawa's `dHash ≥ 8` threshold has **0.225 precision** (77.5% false triggers on camera motion!).
   - **Observation Interval Law:** Engawa's current 10s sampling misses **86.0%** of short game events (`1s popup recall = 0.100`). **Adaptive Turbo (3s base / 1s audio-triggered burst)** slashes miss rate by **75%** (**86.0% → 13.3%**, P95 latency **0.0s** for audio-backed events), while revealing that silent visual-only 1s popups still require fast on-device visual delta monitoring.
2. **Audio Upper Bound & Highest-ROI Android Breakthrough (`Silero VAD v5`):**
   - **Whisper-large-v3-turbo (MIT)** cuts multilingual ASR error roughly in half on real FLEURS speech vs. Engawa's `SenseVoiceSmall int8` (JA CER **0.050 vs 0.103**, EN WER **0.063 vs 0.092**, ZH CER **0.047 vs 0.057**).
   - **Silero VAD v5 (MIT, ~2 MB ONNX)** is the **#1 immediate Android upgrade**: under +3 dB real BGM, Engawa's `-49 dB` `SoundWindow` collapses on speaker-turn gap detection (**1.00 → 0.20**), whereas **Silero VAD v5 maintains 1.00 (100%)** AND cuts non-speech ASR hallucination from **46.7% (SenseVoice) / 100% (Whisper)** down to **6.7%**—using the `sherpa-onnx` AAR already bundled in Engawa's APK!
   - **Demucs (`htdemucs`) Source Separation Refuted:** Inserting Demucs vocal separation before ASR **worsened** SenseVoice on 0 dB BGM overlap (`0.088 → 0.106`) and yielded negligible change on Whisper (`0.076 → 0.078`) at +180–253 ms GPU latency. **Rejected.**
   - **Acoustic Events & Uncertain Emotions:** Zero-shot **CLAP (Apache-2.0)** reached **0.966 ID / 0.946 OOD** on ESC-50 (+13.8 pts OOD over YAMNet's `0.808`). On actor-disjoint RAVDESS emotion estimation, **Qwen2-Audio-7B-Instruct (Apache-2.0)** reached **0.909 ID / 0.864 OOD**, whereas **SenseVoice's built-in emotion tag scored only 0.177 ID / 0.078 OOD**—proving emotion tags must NEVER be treated as fact.
3. **Temporal Multimodal Fusion & Contradiction Abstention (5-Seed Verified):**
   - On unseen OOD game *CavernQuest*, combining modalities + time + context lifted Macro-F1 monotonically: **Audio-Only (`0.358`) < Vision-Only (`0.469`) < Vision+Audio (`0.536`) < TCN (`0.638 ± 0.010`, audio-complement recall `0.90`) < Cross-Attention (`0.655 ± 0.055`, contradiction abstention `1.00`, critical error `0.008`)**.
   - **Qwen3-VL + CLAP + Conflict Gate** achieved **0.000 critical errors** and **1.00 contradiction abstention** on both ID and OOD splits.
4. **Distillation & INT8 TFLite Reality Check (Honest Audit):**
   - Strictly restricting student inputs to **100% Android-observable features** (12-dim Java Bitmap/OCR stats + 19-dim YAMNet/DSP × 4 ticks) and distilling from the Apache-2.0 GPU teacher cut OOD 5-seed variance by **4.4×** (`0.596 ± 0.123 → 0.662 ± 0.028`, Imp-F1 `0.898`, CritErr `0.000`) and exported cleanly to a **15.6 KB Full-INT8 TFLite model** (`0.005 ms` host CPU, **0.841 ID / 0.745 OOD** on exported seed 42, zero quantization degradation, escalating only 32–36% of frames to DeepSeek while capturing 89–96% of important events!).
   - **HOWEVER**, across 5 random seeds on a cross-palette unseen layout (`test_id` *NeonPulse*), the 1-game-trained student still averaged **0.336 ± 0.167** (and MobileNetV3-Small PCA-32 overfit to `0.349` ID / `0.451` OOD). **Therefore, distilled neural gates are NOT yet ready to replace rules or VLM standalone**—they require diverse multi-work, non-NC training data first and should only be used as an auxiliary escalation/abstention signal.

---

## 2. Explicit Classification of All Evaluated Technologies

### A. Officially Recommended for Adoption (正式採用に適する技術)
1. **Silero VAD v5 (MIT, ~2 MB ONNX via existing `sherpa-onnx` AAR):** Replaces `-49 dB` energy-only phrase cutting; 100% BGM turn-gap recovery (vs. 20%), cuts ASR non-speech hallucinations by 86%.
2. **SenseVoice `language="auto"` + Strict Non-Factual Emotion Tag Suppression:** Zero-cost switch in `PlaybackWords.java` enabling JA/EN/ZH without degrading Japanese CER (`0.103 → 0.104`).
3. **Adaptive Turbo Observation Interval (3s base / 1.1–1.5s audio-or-delta burst / 10–20s static):** Cuts short-event miss rate from 86.0% (10s) to 13.3% while avoiding per-frame API calls.
4. **Pure-Java Visual Delta & Scene-Cut Hygiene (`dHash ≥ 20` cut gate + `borderRed`/`motionVar` stats + expanded `AutonomyPerception` rules):** Eliminates 77.5% false scene-cut noise (`dHash ≥ 8`) and fixes `AutonomyBridge`'s hardcoded `motionScore = 0.0` and `\bwin\b` regex blind spots.
5. **AIRI v3.2 Shared-PCM Subscription Pattern (`PlaybackService` decoupling):** Prevents slow SenseVoice decoding from stalling fast VAD/YAMNet triggers.
6. **Structured `PerceptionPacket v1` Contract with Explicit Conflict Abstention (`observed_facts` ≠ `emotion_estimate`):** Prevents win/loss hallucination when visual and audio cues contradict.
7. **Selective DeepSeek Flash Vision Escalation (Layer 3, ~15–30% triggered ticks only, clean-OCR gating):** Preserves existing consent/budget controls while supplying true visual semantics where Layer 1/2 cannot.

### B. Requires Additional Research (追加研究が必要な技術)
1. **Distilled Temporal Escalation / Conflict Gate (`PureJava+YAMNet` 15.6 KB INT8 TFLite):** Promising on OOD (`0.662 ± 0.028` 5-seed, `0.745` INT8) and zero critical errors, **but** trained on only 1 simulated game + CC-BY-NC ESC-50 stems, causing cross-palette instability (`0.336 ± 0.167` ID). Needs multi-genre real gameplay/anime training data with strictly CC0/CC-BY/owned audio before production adoption.
2. **MobileNetV3-Small On-Device Visual Embeddings:** Needs multi-domain contrastive/distillation pretraining (not 1-game PCA) to beat pure-Java visual stats on unseen palettes.
3. **Multi-Frame VLM Prompting (e.g., Qwen3-VL / DeepSeek Vision multi-frame):** Raw 3-frame concatenation caused temporal frame-bleed (`dist_FP 0.000 → 0.167` even though OOD visual-only recall rose `0.600 → 0.800`). Needs explicit timestamped frame-diff markers (`[PAST t-2]`, `[PAST t-1]`, `[CURRENT t - CLASSIFY ONLY THIS]`).
4. **On-Device Speaker Diarization / Anonymous Speaker Turn Embeddings:** Silero VAD detects turn gaps cleanly, but overlapping continuous multi-speaker turns need lightweight speaker-embedding clustering (e.g., `sherpa-onnx` speaker ID embeddings) tested on real anime dialogue.
5. **Lightweight Apache-2.0 Object/UI Detection (RT-DETR v2 / MediaPipe EfficientDet):** Needed if Engawa later pursues real-time entity/character tracking or coordinate-grounded pointing (Issue #5 low-priority candidate).

### C. Rejected Technologies (不採用とする技術)
1. **Demucs (`htdemucs`) Source Separation Before ASR:** Empirically degraded SenseVoice at 0 dB BGM (`0.088 → 0.106`), added +180–253 ms GPU latency & 600 MB VRAM, and offered ≤0.005 gain on Whisper.
2. **YOLO11 / Ultralytics Family for Android:** **AGPL-3.0 copyleft license** is incompatible with permissive/closed Android app distribution without AGPL source disclosure or commercial license.
3. **SAM 2.1 for Continuous Real-Time Co-Viewing:** 84.2 ms/frame & 507 MB VRAM on A100 — impractical for continuous mobile background execution.
4. **SigLIP2-base-384:** Outperformed by DINOv2 on real-film shot cuts (`0.589 vs 0.717`) and vastly outperformed by Qwen3-VL-8B on zero-shot visual semantics (`0.324 vs 0.820` OOD 8-class) at 2.1 GB VRAM.
5. **Naive 2-Layer GRU on Uncompressed High-Dimensional Features (Condition D):** Overfit severely (`0.151` ID / `0.313` OOD) compared to residual `TCN` (`0.625 / 0.638`) and `CrossAttentionFusion` (`0.597 / 0.655`).
6. **Treating SenseVoice Emotion Tags as Ground Truth:** Scored `0.177` ID / `0.078` OOD on real actor-disjoint emotional speech.
7. **On-Device General LLM Reintroduction (Qwen/MiniCPM) & Per-Frame Cloud API Calls:** Explicitly rejected per Phase 8 & Issue #18.

---

## 3. Verified on GPU vs. Unverified on Real Android Hardware

| Category | Status | Details |
|---|---|---|
| **Verified on Colab A100-80GB & Linux Host CPU** | **MEASURED** | All 39 Vision rows (`VISION_BENCHMARK.csv`), 40 Audio rows (`AUDIO_BENCHMARK.csv`), 20 Multimodal 5-seed rows (`MULTIMODAL_BENCHMARK.csv`), Phase 5 distillation & `ai-edge-litert` FP32/INT8 TFLite parity (`phase5_distill_metrics.json`), and 5/5 Engawa baseline parity unit tests. |
| **Android Real Device (Motorola edge 40)** | **UNVERIFIED** | Real-device inference latency (ARM64 CPU/NNAPI/GPU delegate), RAM/PSS footprint under concurrent Silero VAD + YAMNet + SenseVoice + ML Kit, thermal throttling during 60-min Turbo sessions, battery drain (%/hr), live `AudioPlaybackCapture` compatibility across commercial Android games/video apps, and human-rated companion naturalness. **Host CPU latency (e.g., 0.005 ms TFLite, 10 ms YAMNet) MUST NOT be conflated with Android real-device speed.** |

---

## 4. Current Technical Limitations
1. **Commercial Real-Game Footage Coverage:** Because commercial game recordings are copyrighted, controlled game event evaluation used a 4-game pixel-rendered auxiliary suite (`simulated_game_aux`) explicitly separated from real cinema (`real_film`), real reading/study (`real_document`), and real speech/SFX (`fleurs`, `esc50`, `ravdess`). Visual domain gap to 3D photorealistic/AAA mobile games remains unmeasured until user-consented real-device testing.
2. **Single-Game Student Training Diversity:** Training distilled students strictly on 1 game (*StarVanguard*, 96 ticks) prevented leakage but caused cross-palette variance across seeds (`test_id` ±0.167). Scaling to ≥10 diverse CC0/owned game & media sessions is required before deploying neural gating weights.
3. **CC-BY-NC Dataset Boundary:** ESC-50 (CC-BY-NC-3.0) stems inside `simulated_game_aux` restrict the exported Phase 5 `.tflite` checkpoints to **non-commercial research only**.
4. **Silent Visual-Only Sub-Second Events:** Audio-triggered Adaptive Turbo catches audio-backed events with 0.0s P95 latency, but completely silent 1-second visual popups still drop to 33.3% recall at a 3s base interval; catching them requires 1–2s lightweight Java pixel/region-diff polling.
5. **Japanese Real Emotional Speech:** RAVDESS is English studio emotional speech; Japanese anime/conversational emotional prosody (e.g., JVNV or real Japanese drama) remains a follow-up benchmark once gated/licensed access is arranged.

---

## 5. Complete Deliverables Index

| Artifact | Path (under `research/perception-lab/`) | Description |
|---|---|---|
| Main Report | `reports/PERCEPTION_LAB_REPORT.md` | This document |
| Phase 0 Audit | `reports/PHASE0_AUDIT.md` | Hardware & existing codebase audit |
| Dataset Audit | `reports/DATASET_AUDIT.md` & `data/FROZEN_MANIFEST.json` | Frozen SHA-256 splits & zero-leakage verification |
| Vision Benchmark | `reports/VISION_BENCHMARK.csv` | 39 measured vision & observation-interval rows |
| Audio Benchmark | `reports/AUDIO_BENCHMARK.csv` | 40 measured ASR, Demucs A/B, VAD, ESC-50, RAVDESS rows |
| Multimodal Benchmark | `reports/MULTIMODAL_BENCHMARK.csv` | 20 measured 5-seed ablation & architecture rows |
| Model Comparison | `reports/MODEL_COMPARISON.md` | Unified cross-phase comparison matrix |
| Android Handoff | `reports/ANDROID_PERCEPTION_HANDOFF.md` | Exact Java hooks, tests, fallbacks for DeepSeek/Astra |
| License Audit | `reports/LICENSE_AUDIT.md` | Revisions, licenses, distillation & commercial rules |
| Reproduction Guide | `reports/REPRODUCE.md` | End-to-end commands, versions, seeds, Drive verify |
| I/O Schema & Samples | `configs/PERCEPTION_PACKET_SCHEMA.json`, `results/sample_perception_packets_v3.jsonl` | v3-compatible structured perception contract |
| Candidate Artifacts | `checkpoints/engawa_pure_java_student_int8.tflite` (15.6 KB), `checkpoints/engawa_pure_java_gate_weights.json`, `checkpoints/engawa_mobilenet_fusion_student_int8.tflite` | Research-only exported quantized/Java artifacts (non-commercial due to ESC-50 stems) |
| Integrity Manifest | `SHA256_MANIFEST.json` | SHA-256 checksums for all lab files & Drive backup |
