# Reproduction & Verification Guide (`REPRODUCE.md`)

This document enables bit-for-bit verification of frozen dataset splits, baseline parity tests, GPU upper-bound benchmarks, 5-seed multimodal fusion runs, and TFLite INT8 quantization exports.

---

## 1. Environment & Pinned Versions (Recorded 2026-12-17)

- **Hardware Measured:** NVIDIA A100-SXM4-80GB (81,920 MiB VRAM, CUDA 13.0, Driver 580.82.07), 12 × Intel Xeon @ 2.20 GHz, 167 GiB RAM.
- **OS / Python:** Linux (Google Colab), Python 3.13.18.
- **Exact Library Versions:** Recorded in `results/env_and_model_revisions.json` (`torch 2.14.1+cu130`, `transformers 5.24.1`, `tensorflow 2.21.0`, `timm 1.0.31`, `cv2 4.14.0`, `librosa 0.11.0`, `sklearn 1.6.1`, `datasets 5.0.1`, `ai-edge-litert`, `sherpa-onnx`, `demucs`, `ultralytics`, `rapidocr-onnxruntime`, `jiwer`).
- **Pinned Model Revisions:** Recorded in `results/env_and_model_revisions.json`:
  - `Qwen/Qwen3-VL-8B-Instruct`: `0c351dd01ed8`
  - `Qwen/Qwen2-Audio-7B-Instruct`: `0a095220c30b`
  - `facebook/dinov2-base`: `f9e44c814b77`
  - `google/siglip2-base-patch16-384`: `f775b65a7976`
  - `facebook/sam2.1-hiera-small`: `ee5bba1d82bb`
  - `laion/larger_clap_general`: `ada0c23a36c4`
  - `openai/whisper-large-v3-turbo`: `41f01f3fe87f`
  - `MIT/ast-finetuned-audioset-10-10-0.4593`: `f826b80d2822`
  - `SenseVoiceSmall int8`: `2365baeacb507f821a0c315e1317431b06b590a7` (`model.int8.onnx` SHA-256 `c71f0ce00bec95b07744e116345e33d8cbbe08cef896382cf907bf4b51a2cd51`)
  - `Google YAMNet TFLite`: SHA-256 `4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf`
- **Random Seeds (Phases 4 & 5):** `[42, 101, 202, 303, 404]` (5 independent runs; exported checkpoints use seed `42`).
- **Quantization Config (Phase 5):** TensorFlow Lite Post-Training Full-Integer (`OpsSet.TFLITE_BUILTINS_INT8`, `inference_input_type=float32`, `inference_output_type=float32`) calibrated exclusively on the `train` split (`StarVanguard`, 96 ticks).

---

## 2. Step-by-Step Execution

```bash
# 0. Checkout research branch & install dependencies
git clone https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git /content/Engawa
cd /content/Engawa
git checkout research/perception-lab
pip install -q sherpa-onnx faster-whisper qwen-vl-utils onnx onnxruntime rapidocr-onnxruntime jiwer imagehash demucs ultralytics av ai-edge-litert

# 1. Verify Phase 0 Engawa Java-to-Python baseline parity (5 unit tests)
python3 research/perception-lab/tests/test_baseline_parity.py

# 2. Download real open datasets & Blender films to local cache (never committed to git)
python3 research/perception-lab/scripts/download_real_sources.py
python3 research/perception-lab/scripts/download_hf_datasets.py

# 3. Build frozen Phase 1 suites & run leakage/near-duplicate audit
python3 research/perception-lab/scripts/build_film_suite.py
python3 research/perception-lab/scripts/build_game_suite.py
python3 research/perception-lab/scripts/build_audio_mixed_and_audit.py
# Verify SHA-256 against research/perception-lab/data/FROZEN_MANIFEST.json

# 4. Run Phase 2 Vision Upper-Bound & Observation Interval Benchmark (~18 min on A100-80GB)
python3 research/perception-lab/scripts/run_phase2_vision.py

# 5. Run Phase 3 Audio Upper-Bound, Demucs A/B & Silero VAD Benchmark (~9 min on A100-80GB)
python3 research/perception-lab/scripts/run_phase3_audio.py

# 6. Run Phase 4 Temporal Multimodal Fusion (5 seeds x 6 architectures x Conditions A..E, ~30s)
python3 research/perception-lab/scripts/run_phase4_multimodal.py

# 7. Run Phase 5 Knowledge Distillation & TFLite INT8 Export/Verification (~30s)
python3 research/perception-lab/scripts/run_phase5_distill.py

# 8. Persist & verify SHA-256 manifest to Google Drive
python3 research/perception-lab/scripts/persist_checkpoint.py --phase phase7_handoff_ready
```

> **Git vs. Drive Scope Note:** Binary caches (`*.npy`, `*.npz`, `*.pt`, `*.tflite`, `*.onnx`), non-commercial research checkpoints (`checkpoints/`, trained with CC-BY-NC-3.0 ESC-50 stems), and `results/reading_ocr_cache.json` (containing ScienceQA CC-BY-SA-4.0 / DocVQA OCR text) are excluded from Git via `research/perception-lab/.gitignore` and stored exclusively in Google Drive (`/content/drive/MyDrive/Engawa_Perception_Lab`). `SHA256_MANIFEST.json` records hashes for the complete Drive backup tree so both Git-tracked and Drive-only artifacts can be integrity-checked end-to-end.

---

## 3. Drive Backup & Restore Verification

Persistent mirror path: `/content/drive/MyDrive/Engawa_Perception_Lab`
To verify file integrity after a Colab runtime disconnect (checks both exact SHA-256 and zero extra/missing files):

```bash
python3 - << 'PY'
import hashlib, json
from pathlib import Path

root = Path("/content/drive/MyDrive/Engawa_Perception_Lab")
m = json.loads((root / "SHA256_MANIFEST.json").read_text())
ok, bad = 0, 0
for rel, info in m["files"].items():
    p = root / rel
    if not p.exists():
        print("MISSING:", rel); bad += 1; continue
    h = hashlib.sha256(p.read_bytes()).hexdigest()
    if h == info["sha256"] and p.stat().st_size == info["size_bytes"]:
        ok += 1
    else:
        print("MISMATCH:", rel); bad += 1
print(f"Verified {ok}/{ok+bad} files against SHA256_MANIFEST.json (bad={bad})")
assert bad == 0
PY
```

To verify only the Git-tracked subset inside a fresh checkout (`/content/Engawa/research/perception-lab`):

```bash
python3 - << 'PY'
import hashlib, json, subprocess
from pathlib import Path

root = Path("/content/Engawa/research/perception-lab")
m = json.loads((root / "SHA256_MANIFEST.json").read_text())
tracked = set(
    subprocess.check_output(["git", "-C", str(root), "ls-files"], text=True).splitlines()
)
ok, bad = 0, 0
for rel in sorted(tracked):
    if rel == "SHA256_MANIFEST.json":
        continue
    info = m["files"].get(rel)
    if not info:
        print("UNLISTED:", rel); bad += 1; continue
    h = hashlib.sha256((root / rel).read_bytes()).hexdigest()
    if h == info["sha256"]:
        ok += 1
    else:
        print("MISMATCH:", rel); bad += 1
print(f"Verified {ok}/{ok+bad} Git-tracked files against SHA256_MANIFEST.json (bad={bad})")
assert bad == 0
PY
```
