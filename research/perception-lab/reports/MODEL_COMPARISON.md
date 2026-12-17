# Model Comparison Matrix (`MODEL_COMPARISON.md`)

All metrics below were measured directly on NVIDIA A100-SXM4-80GB (or Linux x86_64 CPU where noted) on the SHA-256 frozen Phase 1 evaluation splits (`data/FROZEN_MANIFEST.json`). Real media and auxiliary simulated games (`simulated_game_aux`) are listed in separate sections.

---

## 1. Vision Recognition Models (Phase 2)

| Model | License | Benchmark / Split (`data_origin`) | Key Quality Metric | Latency / Frame | Peak VRAM | Verdict |
|---|---|---|---|---:|---:|---|
| **Engawa `dHash` (≥8)** | Apache-2.0 (in-house) | Real Film Shot Cut (`real_film`, ID / OOD) | F1 **0.367 / 0.298** (Prec 0.225 / 0.175) | 1.1 ms CPU | 0 MB | Too noisy on camera motion; raise threshold or pair with semantic/motion filter |
| **Engawa `dHash` (≥20)** | Apache-2.0 (in-house) | Real Film Shot Cut (`real_film`, ID / OOD) | F1 **0.636 / 0.370** (Rec 0.921 / 0.714) | 1.1 ms CPU | 0 MB | **Keep as fast Layer-1 pre-filter** |
| **DINOv2-base** (`f9e44c814b77`) | Apache-2.0 | Real Film Shot Cut (`real_film`, ID / OOD) | F1 **0.717 / 0.387** (Rec 1.000 / 0.857) | 4.9 ms GPU | 744 MB | **Strong GPU teacher/encoder** (+8.1 pt F1 over dHash ≥20) |
| **DINOv2-base Temporal Probe** | Apache-2.0 | Multi-Game 8-Class (`simulated_game_aux`, ID / OOD) | 8-cls Macro-F1 **0.917 / 0.940**; Dist FP **0.00 / 0.33** | 4.8 ms GPU | 420 MB | **Best fast GPU visual feature extractor** |
| **SigLIP2-base-384** (`f775b65a7976`) | Apache-2.0 | Real Film Shot Cut / Game Zero-Shot | Film F1 0.589 / 0.359; Game 8-cls 0.574 / 0.324 | 5.9–9.5 ms GPU | 2,137 MB | Inferior to DINOv2 (cuts) and Qwen3-VL (zero-shot semantics); **Not adopted** |
| **YOLO11n** (`ultralytics`) | **AGPL-3.0** | Real Film Entity Det (`real_film`, ID / OOD) | Person cov 0.40 / 0.38; 0.84–1.05 objs/fr | 11.8–25.0 ms GPU | 33 MB | **Rejected for Android** due to **AGPL-3.0** copyleft license (use Apache-2.0 RT-DETR if detector needed) |
| **SAM 2.1 Hiera-Small** (`ee5bba1d82bb`) | Apache-2.0 | Real Film Masking (`real_film`, ID) | Mean predicted IoU 0.458 | 84.2 ms GPU | 507 MB | Too heavy for continuous co-viewing; **Offline/research only** |
| **RapidOCR Heuristic** (ML Kit Linux proxy) | Apache-2.0 | Real Reading/Study (`real_document`, 56 imgs) | Overall Macro-F1 **0.805** (Math/Diag **0.480**) | 18.0 ms CPU | 0 MB | Strong on dense text (DocVQA 1.0), weak on formulas & diagrams |
| **Engawa M1 Baseline (OCR + dHash)** | Apache-2.0 | Multi-Game Important (`simulated_game_aux`, ID / OOD) | Important Recall **0.000 / 0.000** (Macro-F1 0.415) | 1.2 ms CPU | 0 MB | **Critical gap exposed:** rigid regex (`\bwin\b`) misses `WINNER`, `LOW HP!`, `WARNING:BOSS`, and visual-only frames |
| **Qwen3-VL-8B (`image_only`)** (`0c351dd01ed8`) | **Apache-2.0** | Multi-Game (`simulated_game_aux`) & Reading (`real_document`) | Game Bin-F1 **0.947 / 0.947**, 8-cls **0.820 / 0.820**, Dist FP **0.000**; Reading **0.965** | 1,177–2,451 ms GPU | 16,907 MB | **Visual Upper-Bound Teacher** (zero-shot OOD parity, strong real-film temporal narration on Sintel) |
| **Qwen3-VL-8B (`image_plus_ocr`)** | Apache-2.0 | Multi-Game (`simulated_game_aux`, ID / OOD) | Bin-F1 0.919 / 0.919; Vis-Only Rec 0.400 (↓ from 0.600) | 2,447–2,622 ms GPU | 16,912 MB | Unfiltered OCR prompt degraded visual-only recall — pass OCR only when non-empty & high-confidence |
| **Qwen3-VL-8B (`3frame_plus_ocr`)** | Apache-2.0 | Multi-Game (`simulated_game_aux`, ID / OOD) | Bin-F1 0.708 / 0.758; OOD Vis-Only Rec **0.800**, Dist FP 0.167 | 2,829–2,858 ms GPU | 17,068 MB | Naive 3-frame prompt suffers frame-bleed on distractors; needs explicit current-frame grounding |

---

## 2. Audio Recognition Models (Phase 3)

| Model | License | Task / Split (`data_origin`) | Key Metric | Latency | Peak VRAM | Verdict |
|---|---|---|---|---:|---:|---|
| **SenseVoice int8 (`lang="ja"`)** (Engawa baseline) | FunASR MODEL_LICENSE | FLEURS Clean (`real_speech`, JA/EN/ZH) | JA CER **0.103**, EN WER **0.092**, ZH CER **0.057** | 542–636 ms CPU | 0 MB | Solid on-device baseline; unlock `"auto"` |
| **SenseVoice int8 (`lang="auto"`)** | FunASR MODEL_LICENSE | FLEURS Clean + BGM Overlap + Stress | JA **0.104**, EN **0.091**, ZH **0.056**; BGM 0dB **0.088**; Halluc **46.7%** | 539–637 ms CPU | 0 MB | **Adopt `language="auto"`** + pair with Silero VAD v5 |
| **Whisper-large-v3-turbo** (`41f01f3fe87f`) | **MIT** | FLEURS Clean + BGM Overlap + Stress | JA CER **0.050**, EN WER **0.063**, ZH CER **0.047**; BGM 0dB **0.076**; Halluc **100% (no VAD!)** | 263–425 ms GPU | 1,756 MB | **GPU ASR Upper Bound** (halves JA CER vs SenseVoice; MUST have VAD gate!) |
| **Demucs `htdemucs` + ASR** | MIT | FLEURS + Blender BGM (`+10/+3/0 dB`) | SenseVoice 0dB **0.088 → 0.106 (worse!)**; Whisper 0dB 0.076 → 0.078 | +180–253 ms GPU | 600 MB | **Rejected** — hurts or barely changes modern ASR while adding large cost |
| **Engawa `SoundWindow (-49 dB)`** | Apache-2.0 | Multi-Speaker VAD (`clean` / `+3dB BGM`) | Turn Gap **1.00 → 0.20 (collapses under BGM!)**; F1 0.577 / 0.524 | 2.3 ms CPU | 0 MB | **Replace/gate with Silero VAD v5** for speech segmentation |
| **Silero VAD v5** | **MIT** | Multi-Speaker VAD + Nonspeech Stress | Turn Gap **1.00 / 1.00** (even at +3dB BGM!); Nonspeech FP **6.7%** (vs 46.7%/100%!) | ~2.0 ms/block ONNX | 0 MB | **Top Priority Android Adoption Candidate** (~2 MB ONNX via existing `sherpa-onnx`) |
| **Engawa YAMNet TFLite** (`4d8b4a53...`) | Apache-2.0 | ESC-50 8-Class (`real_sfx`, Fold 4 ID / Fold 5 OOD) | Macro-F1 **0.906 / 0.808** | 10.0 ms CPU | 0 MB | **Keep on Android** (4.1 MB, strong ID, fast) |
| **AST-AudioSet** (`f826b80d2822`) | BSD-3-Clause | ESC-50 8-Class (`real_sfx`, ID / OOD) | Macro-F1 **0.904 / 0.875** (+6.7 pt OOD) | 25.8 ms GPU | 383 MB | Strong GPU middle tier; too large (~345 MB) for Android |
| **CLAP-general ZeroShot** (`ada0c23a36c4`) | **Apache-2.0** | ESC-50 8-Class (`real_sfx`, ID / OOD) | Macro-F1 **0.966 / 0.946** (+13.8 pt OOD over YAMNet!) | 74–85 ms GPU | 786 MB | **GPU Acoustic Event Upper-Bound Teacher** |
| **SenseVoice Emotion Tag** | FunASR MODEL_LICENSE | RAVDESS 6-Class (`real_emotion_speech`, ID / OOD) | Macro-F1 **0.177 / 0.078** | 239 ms CPU | 0 MB | **Do NOT use as factual emotion!** |
| **CLAP-general ZeroShot Emotion** | Apache-2.0 | RAVDESS 6-Class (ID / OOD) | Macro-F1 **0.154 / 0.364** (Mean Entropy 0.82 / 0.79) | 85 ms GPU | 786 MB | Weak zero-shot vocal emotion; correctly reports high uncertainty |
| **Qwen2-Audio-7B-Instruct** (`0a095220c30b`) | **Apache-2.0** | RAVDESS 6-Class (ID / OOD unseen actors) | Macro-F1 **0.909 / 0.864** | 603–658 ms GPU | 16,180 MB | **Audio Emotion / Prosody Upper-Bound Teacher** |

---

## 3. Temporal Multimodal Fusion & Distilled Android Students (Phases 4 & 5, 5-Seed Mean ± Std)

| Model / Condition | Input Modalities (Runtime) | `test_id` Macro-F1 | `test_ood` Macro-F1 | `test_ood` Imp-F1 | `test_ood` CritErr | `test_ood` Abstain | Size / Host Speed | Verdict |
|---|---|---:|---:|---:|---:|---:|---|---|
| **Rule Multimodal Fusion** | Java dHash + OCR + YAMNet + Conflict Rule | 0.406 | 0.421 | 0.889 | 0.062 | 0.50 | ~0 KB / 1.3 ms | Strong simple binary gate; weak 11-class & conflict handling |
| **A. Vision Only (`ConcatMLP`)** | DINOv2 (GPU) | 0.529 ± 0.047 | 0.469 ± 0.058 | 0.549 | 0.025 | 0.80 | GPU | Blind to audio-only highlights (`AudComp=0.00`) |
| **B. Audio Only (`ConcatMLP`)** | CLAP + YAMNet (GPU) | 0.278 ± 0.014 | 0.358 ± 0.021 | 0.551 | 0.062 | 0.50 | GPU | Blind to visual-only events & distractors |
| **C. Vision+Audio Single (`ConcatMLP`)** | DINOv2 + CLAP + YAMNet | 0.336 ± 0.016 | 0.536 ± 0.041 | 0.589 | 0.052 | 0.90 | GPU | +6.7 pt OOD over Vision-only, +17.8 pt over Audio-only |
| **D. Vision+Audio+Temp (`GRU`, no ctx)** | DINOv2 + CLAP + YAMNet (t-3..t) | 0.151 ± 0.022 | 0.313 ± 0.038 | 0.617 | 0.019 | 1.00 | GPU | **Overfits** high-dim inputs on 1-game train set |
| **E. `TCN` (Vis+Aud+Temp+Ctx)** | DINOv2 + CLAP + YAMNet + Ctx | **0.625 ± 0.076** | 0.638 ± 0.010 | 0.690 | **0.008** | 0.90 | GPU | Best low-variance temporal fusion (`AudComp=0.90`) |
| **E. `CrossAttentionFusion` (Teacher)** | DINOv2 + CLAP + YAMNet + Ctx | 0.597 ± 0.052 | **0.655 ± 0.055** | 0.714 | **0.008** | **1.00** | 1.5 MB PT / GPU | **Best Multimodal Teacher** (100% conflict abstention!) |
| **E. `Qwen3-VL + CLAP` Teacher** | Qwen3-VL 3-fr + CLAP + Conflict Gate | 0.545 | 0.623 | 0.722 | **0.000** | **1.00** | GPU (~420ms+VLM) | **Zero critical errors** (0.000 ID & OOD) |
| **Student: PureJava+YAMNet (Hard Only)** | **100% Android-observable** (31-d × 4) | 0.282 ± 0.104 | 0.596 ± 0.123 | 0.826 | **0.000** | 0.75 | 10.4k params | High variance across seeds |
| **Student: PureJava+YAMNet (KD Distilled)** | **100% Android-observable** (31-d × 4) | 0.336 ± 0.167 | **0.662 ± 0.028** | **0.898** | **0.000** | 0.70 | **15.6 KB INT8 TFLite** / 0.005 ms host | KD cuts OOD variance **4.4×**; **Auxiliary escalation gate only** (needs multi-game training for ID palette shift!) |
| **Student: PureJava KD (Exported INT8, s42)** | **100% Android-observable** (`ai-edge-litert`) | 0.841 | 0.745 | 0.902 | 0.000 | 0.75 | **15.6 KB INT8** / 0.005 ms host | Zero INT8 quantization loss vs FP32; escalates 32–36% frames catching 89–96% important events |
| **Student: MobileNetV3-s 32d + YAMNet (KD)** | **100% Android-observable** (63-d × 4) | 0.349 ± 0.101 | 0.451 ± 0.072 | 0.685 | 0.006 | 0.45 | **35.5 KB INT8** (+9.8 MB MNv3) | Overfit 1-game PCA features; **Needs diverse training data before adoption** |
