# Engawa

[日本語](README.md) · **English** · [Development status (JA)](engawa/DEVELOPMENT_STATUS.md) · [Technical guide (JA)](engawa/TECHNOLOGY.md)

**An Android companion for games, films, reading and study.** Engawa aims to celebrate a comeback, watch quietly during dialogue and remember a prediction when the story picks up again.

## Choose a version

December 20, 2026 · Android 14 or later · In development

| Version | What to expect |
| --- | --- |
| [Public preview v0.5.1](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) | Earlier design and inference pipeline. Development features below may be absent. |
| [Integration source 4e84057](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa) | Phase 12 body control, Phase 13 cognition and a speech policy comparison. [Integration report](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4e840575fdbb6b5bd3e72ede9ccd37a805daac21/engawa/PHASE13_EMBODIED_SPEECH_GATE_INTEGRATION.md) records 566 JVM tests passing and lint with 0 errors and 40 warnings. |
| [Stage 8 research](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/20198ca56bd0b8b09fb4507a07b44ff3a95b390a/research/real-world-cognition-lab/stage8/FINAL_REPORT.md) · [Android specification](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/71f58dffa4d2f5cd8f6394070f66847debb4702e/engawa/STAGE8_ANDROID_INTEGRATION_SPEC.md) | Candidate selection and feature mapping. The new visual models have yet to ship. |

> **Before testing** — The [independent audit](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/505e3eb48a43009d98877da9b41d97902bb932ca/research/continuous-independent-audit/PRIVACY_AUDIT.md) found gaps in sensitive data filtering and deletion. Fixes remain unverified in this integration. Use non-sensitive test media, allow individual apps and review screen, playback audio and cloud permissions separately. Back up data before switching APKs. Different signing keys can prevent in-place upgrades.

## How a reaction works

1. **Observe.** On-device screen differences and ML Kit OCR in Japanese or Chinese mode, both supporting Latin text such as English provide visual clues. SenseVoiceSmall via sherpa-onnx transcribes playback speech. YAMNet classifies sound events separately.
2. **Remember.** SQLite stores shared episodes. Optional [Phase 13 cognition](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/70581056cbc60aff52919bf7e546b9afe5d3bd6c/engawa/PHASE13_ANDROID_REPORT.md) tracks evidence, open questions and predictions so later corrections can change an interpretation.
3. **Decide.** The existing policy controls actual responses. A 627-parameter model compares three choices using 22 features. In debug-only `SHADOW` mode it only updates counters. Release builds use `LEGACY`.
4. **React.** Local gestures can run without cloud calls. DeepSeek requests depend on permissions and budget and may incur charges. The [Phase 12 trial](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/b7cb0f60e0e334beb173037961c72da8a6b9b2ed/engawa/EMBODIED_INTELLIGENCE_INTEGRATION.md) recorded no missed mouth drawings across 1,259 speaking frames in 30 minutes on an Android 15 emulator.

## What remains open

Real-device battery, heat, perceived timing and billed cost remain unmeasured for this integration. Controlled visual tests scored much higher than long-stream event detection. The simulated 83.2% drop in consultation decisions does not establish savings for users.

[Android build guide](engawa/README.md) · [Earlier English research and design notes](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/4a61653882805e7526fa840fd94554c04d16cf7c/README.en.md) · [Rights and distribution](RIGHTS_AND_DISTRIBUTION.md) · [Third-party notices](engawa/THIRD_PARTY_NOTICES.md)

Engawa is an independent, unofficial project. Third-party characters, assets and models remain subject to their respective terms.
