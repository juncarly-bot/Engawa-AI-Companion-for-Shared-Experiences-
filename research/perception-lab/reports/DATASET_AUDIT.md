# Phase 1 Dataset Audit & Frozen Manifest Report (`DATASET_AUDIT.md`)

- **Frozen Date (UTC):** 2026-12-17
- **Manifest File:** `data/FROZEN_MANIFEST.json`
- **Guiding Principle:** All evaluation splits were constructed, audited for duplicates and leakage, and SHA-256 frozen **before** running any vision, audio, or multimodal model comparisons. Real media (`real_film`, `real_document`, `real_speech`, `real_sfx`, `real_emotion_speech`, `real_mixed_audio`) and auxiliary controlled simulations (`simulated_game_aux`, `synthetic_aux`) are tagged with explicit `data_origin` fields and are **always reported separately**.

---

## 1. Frozen Corpus Summary (1,911 Total Items)

| Suite | `data_origin` | License | Splits (Count) | Disjoint Grouping Unit | Manifest SHA-256 (prefix) |
|---|---|---|---|---|---|
| **A. Real Cinema & Animation** (`real_film`) | `real_film` | CC-BY-2.5 / CC-BY-3.0 (Blender Foundation) | `train`: 180, `val`: 120, `test_id`: 212, `test_ood`: 50 (**562**) | **Entire Film** (`Elephants Dream` train/val with 50s gap; `Tears of Steel` + `Big Buck Bunny` test_id; unseen `Sintel` test_ood) | `17d59032e6a30da4...` |
| **B. Real Reading & Study** (`reading_study`) | `real_document` | Apache-2.0 (`LaTeX_OCR`, `DocVQA`) + CC-BY-SA-4.0 (`ScienceQA`) | `val`: 24, `test_id`: 36, `test_ood`: 20 (**80**) | **Document / Equation / Dataset Domain** (OOD = completely separate `DocVQA` dataset) | `61d043cb069a40b8...` |
| **C1. Real Multilingual Speech** (`fleurs`) | `real_speech` | CC-BY-4.0 (`google/fleurs`) | `val`: 60, `test_ood`: 75 (**135**; JA/EN/ZH balanced) | **Official FLEURS Split & Utterance/Speaker ID** | `fc20f0d2d2564eee...` |
| **C2. Real Acoustic Events** (`esc50_eval`) | `real_sfx` | CC-BY-NC-3.0 (`ESC-50` @ `33c8ce9eb`) | `train`: 192, `val`: 96, `test_id`: 96, `test_ood`: 96 (**480**) | **Official Fold (1–2 / 3 / 4 / 5) + verified 0 `src_file` overlap** | `5c361d900556733d...` |
| **C3. Real Emotional Speech** (`ravdess`) | `real_emotion_speech` | CC-BY-NC-SA-4.0 (`xbgoose/ravdess`) | `train`: 44, `test_id`: 53, `test_ood`: 53 (**150**) | **Actor ID** (`train`: actor 11; `test_id`: actors 16, 18; `test_ood`: unseen actors 20, 21) | `5a27416ec8acdc8e...` |
| **C4. Real BGM+Speech Overlap, Turns & Nonspeech Stress** (`real_mixed_audio`) | `real_mixed_audio` (105), `real_sfx` (12), `synthetic_aux` (3) | CC-BY-4.0 + CC-BY-3.0 + CC-BY-NC-3.0 + CC0 | `test_id`: 45, `test_ood`: 75 (**120**) | **Utterance ID + Disjoint Film BGM** (`ToS` BGM for test_id, `Sintel` BGM for test_ood; ESC-50 Fold 5 for stress) | `95cb91c1fd5ea192...` |
| **D. Auxiliary Controlled Multi-Game Sessions** (`simulated_game_aux`) | `simulated_game_aux` | Apache-2.0 renderer + CC-BY-NC-3.0 ESC-50 + CC-BY Blender BGM | `train`: 96, `val`: 96, `test_id`: 96, `test_ood`: 96 (**384**) | **Entire Game Engine, Palette, HUD Layout, Vocabulary, ESC-50 Fold & Film BGM** (`StarVanguard` / `ChronoBlade` / `NeonPulse` / unseen OOD `CavernQuest`) | `af904225ca2fcb7f...` |

---

## 2. Leakage, Duplicate & Contamination Audit Results

1. **Group / Source Disjointness Assertions:**
   - **Films:** `PASS` — Zero film overlap between `train/val` (*Elephants Dream*) and `test_id` (*Tears of Steel*, *Big Buck Bunny*) or `test_ood` (*Sintel*). Within *Elephants Dream*, `train` (30–210s) and `val` (260–380s) have a 50-second buffer gap.
   - **Games (`simulated_game_aux`):** `PASS` — 100% disjoint across all 4 splits (`StarVanguard`, `ChronoBlade`, `NeonPulse`, `CavernQuest`). OOD game *CavernQuest* uses heart icons instead of `"HP"` text and non-standard outcome text (`"CROWN CLAIMED"`, `"TORCH EXTINGUISHED"`) deliberately absent from Engawa's `OUTCOME_WORDS` regex list, plus 50% visual-only sessions with zero outcome text.
   - **ESC-50 `src_file` Check:** `PASS` — `0` shared Freesound `src_file` IDs across `train`/`val`/`test_id`/`test_ood`.
   - **RAVDESS Actor Disjointness:** `PASS` — Zero shared actor IDs across `train`/`test_id`/`test_ood`.

2. **Cross-Split Visual Near-Duplicate Audit (`dHash` Hamming Distance ≤ 4):**
   - `simulated_game_aux`: **0 / 36,864** cross-split pairs (0.00%).
   - `real_film`: **44 / 75,000** cross-split pairs (0.059%) — inspected and confirmed to be uniform dark/fade-to-black frames across films (inherent low-entropy dHash collisions, zero shared scenes).
   - `reading_study`: **8 / 1,344** cross-split pairs (0.595%) — inspected and confirmed to be short white-background equation crops in `LaTeX_OCR` sharing sparse horizontal gradients, zero identical formulas.

3. **Cross-Split Audio Similarity Audit (20-dim Mean MFCC Cosine ≥ 0.995):**
   - `esc50`: 101 / 14,400 pairs (0.70%) — stationary broadband sounds (rain/wind across different Freesound recordings with `src_file` overlap = 0).
   - `ravdess` & `fleurs`: Elevated mean-MFCC cosine occurs across distinct speakers/actors because RAVDESS records all actors in the same studio booth reading identical scripted sentences (`"Kids are talking by the door"`). Exact waveform/file/actor disjointness is strictly enforced; note that **this highlights why mean-MFCC alone is insufficient for speaker/emotion separation** and why actor-disjoint splits are essential.

4. **Known Limitations & Transparency Notes:**
   - Raw media files live strictly in `/content/perception_lab_cache/` and are **never committed** to the public Git repository (only scripts, frozen SHA-256 manifests, and benchmark outputs are committed).
   - `simulated_game_aux` is a controlled auxiliary benchmark designed to isolate exact millisecond ground-truth for 1s transient popups, visual-only victories/defeats, HUD oscillation, meaningless high-motion storms, and audio-visual contradictions. It is **not** a substitute for real commercial Android gameplay recordings; real-device validation on commercial games remains required before production claims.
