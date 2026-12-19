# Stage 7 lightweight models in the Android app

## Included

- `frame_hgb_stage7_features_80.json` — HistGradientBoosting screen-change model (220 trees, 80 features,
  threshold 0.28) exported by `research/real-world-cognition-lab/stage7/gpu/s7_frame.py`.
  - Source commit: `research/multimodal-stage7` @ `3c7b11402918d754f870baec31c1290b8d9d4330`.
  - Training signal: CC-BY Blender open movies (Big Buck Bunny, Tears of Steel, Elephants Dream) with synthetic
    controlled events; the model weights are self-trained research artifacts (research use; see the Stage 7 handoff).
  - Runtime policy: **shadow mode only** (`hgb7Shadow` preference, default off). Existing `ScreenChangeAnalyzer`
    remains authoritative; the HGB7 probability is logged for comparison until independent validation passes.

## Deliberately NOT bundled (license / quality restrictions)

- ESC-50 Conformer-lite audio model (CC BY-NC 4.0, non-commercial research only)
- MOT17 ReID MobileNetV3 (MOT17 research-only, non-commercial)
- Game HUD GRU/Transformer weights (GPL/CC BY-SA-derived training data, low AUROC research prototypes)
- Any static-INT8 weights (frame MLP static INT8 F1 = 0.0; forbidden by project policy)
- Dynamic-INT8 variants (not adopted by default until on-device speed is measured)

See `engawa/STAGE7_INTEGRATION_REPORT.md` and `engawa/RESEARCH_ADOPTION_MATRIX.md`.
