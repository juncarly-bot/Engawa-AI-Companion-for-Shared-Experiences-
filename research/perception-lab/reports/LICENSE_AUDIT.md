# License & Distillation Legality Audit (`LICENSE_AUDIT.md`)

- **Audit Date (UTC):** 2026-12-17
- **Purpose:** Verify exact licenses, pinned revisions, redistribution rules, and **teacher-output distillation legality** for every OSS repository, model, and dataset used in Engawa Perception Lab.

---

## 1. Models Audited

| Model / Artifact | Exact Source & Pinned Revision / SHA-256 | License | Permissible for Teacher-Output Distillation? | Permissible for Android App / Optional Download? | Notes & Obligations |
|---|---|---|---|---|---|
| **Qwen/Qwen3-VL-8B-Instruct** | `0c351dd01ed8` (HF) | **Apache-2.0** | **YES** (Apache-2.0 imposes no output-training prohibition) | N/A (GPU research teacher only; never bundled on Android) | Include Apache-2.0 notice if code/derived weights redistributed |
| **Qwen/Qwen2-Audio-7B-Instruct** | `0a095220c30b` (HF) | **Apache-2.0** | **YES** | N/A (GPU research teacher only) | Same Apache-2.0 attribution |
| **facebook/dinov2-base** | `f9e44c814b77` (HF) | **Apache-2.0** | **YES** | GPU research only | Used as Apache-2.0 teacher feature extractor |
| **google/siglip2-base-patch16-384** | `f775b65a7976` (HF) | **Apache-2.0** | **YES** | GPU research only | Not adopted |
| **facebook/sam2.1-hiera-small** | `ee5bba1d82bb` (HF) | **Apache-2.0** | **YES** | GPU research only | Not adopted for continuous mobile |
| **laion/larger_clap_general** | `ada0c23a36c4` (HF) | **Apache-2.0** | **YES** | GPU research only | Used as Apache-2.0 audio teacher feature extractor |
| **openai/whisper-large-v3-turbo** | `41f01f3fe87f` (HF) | **MIT** | **YES** | GPU/server only (~1.6 GB) | Retain MIT copyright notice |
| **MIT/ast-finetuned-audioset-10-10-0.4593** | `f826b80d2822` (HF) | **BSD-3-Clause** | **YES** | GPU research only | Retain BSD-3 notice |
| **Silero VAD v5** (`snakers4/silero-vad`) | `v5.1.2` (GitHub) | **MIT** | **YES** | **YES** (~2 MB ONNX; runs inside existing `sherpa-onnx` AAR!) | Retain MIT copyright notice in `assets/notices/` |
| **Google YAMNet TFLite** | SHA-256 `4d8b4a53...4faf` | **Apache-2.0** | **YES** | **YES** (already optional runtime download in `SoundModel.java`) | Keep external download; retain Apache-2.0 notice |
| **SenseVoiceSmall int8 ONNX** (`csukuangfj/sherpa-onnx-...`) | `2365baeacb507f821a0c315e1317431b06b590a7` / SHA-256 `c71f0ce0...cd51` | **FunASR MODEL_LICENSE** (custom non-Apache model terms) | **CAUTION — Do NOT use SenseVoice outputs for commercial distillation without reviewing FunASR MODEL_LICENSE** | Already optional user-consented download (`SoundModel.java`); **NOT bundled in APK or Git** | Keep existing user consent & SHA-256 verification |
| **MobileNetV3-Small** (`torchvision`) | `IMAGENET1K_V1` (`047dcff4`) | **BSD-3-Clause** (torchvision) | **YES** | **YES** if converted to TFLite INT8 (~2.5 MB) with BSD-3 notice | Not yet recommended for immediate Android adoption until multi-domain training completes |
| **YOLO11n** (`ultralytics`) | PyPI `ultralytics` | **AGPL-3.0** | **BLOCKED for permissive/closed distribution** | **REJECTED for Android** | Copyleft AGPL-3.0 requires disclosing full app source under AGPL-3.0 or purchasing commercial license. Use Apache-2.0 alternatives (e.g., RT-DETR v2 / MediaPipe EfficientDet) if object detection is needed later. |
| **Demucs (`htdemucs`)** | GitHub `facebookresearch/demucs` | **MIT** | **YES** | **Rejected on empirical grounds** (hurt/stagnated ASR on BGM overlap + high latency) | Research benchmark only |
| **Project AIRI** (`moeru-ai/airi`) | `132d1ef4eb` (2026-12-17) | **MIT** | Design reference only (no weights used) | Architecture ideas (shared PCM ring/subscription) safe under MIT | Retain existing `AIRI-MIT.txt` notice |

---

## 2. Datasets Audited (NEVER Committed to Public Git or Bundled in APK)

| Dataset | Source | License | Commercial/Distillation Constraints | Handling in Perception Lab |
|---|---|---|---|---|
| **Blender Open Movies** (*Elephants Dream*, *Big Buck Bunny*, *Tears of Steel*, *Sintel*) | `download.blender.org` | **CC-BY-2.5 / CC-BY-3.0** | Attribution required (Blender Foundation) | Cached locally only (`/content/perception_lab_cache/`); **excluded from Git & APK** |
| **google/fleurs** (`ja_jp`, `en_us`, `cmn_hans_cn`) | Hugging Face | **CC-BY-4.0** | Attribution required | Cached locally only; **excluded from Git & APK** |
| **linxy/LaTeX_OCR** & **lmms-lab/DocVQA** | Hugging Face | **Apache-2.0** | Permissive with notice | Cached locally only; **excluded from Git & APK** |
| **derek-thomas/ScienceQA** | Hugging Face | **CC-BY-SA-4.0** | ShareAlike if redistributed | Evaluation only; cached locally; **never redistributed in Git/APK** |
| **ESC-50** | `karolpiczak/ESC-50` @ `33c8ce9eb` | **CC-BY-NC-3.0** (Non-Commercial!) | **Non-Commercial ONLY** | **CRITICAL:** Any student checkpoint trained using ESC-50 audio stems (`engawa_*_student_*.tflite` in this lab) is **RESEARCH / NON-COMMERCIAL ONLY** and MUST be retrained exclusively on CC0 / CC-BY / Apache-2.0 / owned audio before any commercial distribution! |
| **xbgoose/ravdess** | Hugging Face | **CC-BY-NC-SA-4.0** (Non-Commercial ShareAlike!) | **Non-Commercial ShareAlike** | Used strictly for **evaluation only** (zero training on RAVDESS); cached locally; **never redistributed** |
| **DeepSeek API** | Not called in this study ($0 spent) | Commercial API ToS | No new paid API calls made; no DeepSeek outputs used for distillation | Complies 100% with Issue #18 & user budget policy |

---

## 3. Critical Compliance Action Before Production Release
1. **Silero VAD v5 (MIT)** and **SenseVoice `language="auto"`** (already user-downloaded under FunASR terms) introduce **zero new license blockers**.
2. **Phase 5 exported student checkpoints (`checkpoints/engawa_*_student_*.tflite`)** were trained on `simulated_game_aux` which incorporates CC-BY-NC-3.0 ESC-50 audio stems. Therefore, these checkpoints are strictly **non-commercial research prototypes**. Before shipping any trained fusion weights in a commercial release, retrain exclusively on CC0 / CC-BY / Apache-2.0 audio + owned/licensed gameplay recordings.
3. **Never ship `ultralytics` YOLO weights/code** in Engawa due to AGPL-3.0.
