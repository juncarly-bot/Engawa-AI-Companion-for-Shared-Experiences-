# Engawa

[日本語](README.md) | **English**

**AI Companion for Shared Experiences**

Games, movies, studying, and the little moments in between. Engawa is an independent Android AI companion designed to share everyday experiences, respond through expressive animation, and remember moments together.

> **Development preview**  
> Engawa is not yet available as a stable public release. The following sections distinguish the foundation on the main branch from work on experimental development branches.

## The idea: watch together, think together, feel together, remember together

**Not just someone to chat with, but a companion that takes part in the same experience.** With permission to observe screen content and audio, Engawa is designed to share games, anime, reading, studying, and everyday moments on Android. Rich shared experiences take priority over general-purpose assistant functions or device automation.

### Four distinctive design strengths

| | Engawa's approach |
| --- | --- |
| **1. Proactive co-viewing** | Reacts to screen and audio events without waiting for a question, choosing to speak, celebrate, express surprise, or watch quietly. Lightweight local decisions are combined with DeepSeek when needed instead of sending every observation to the cloud. |
| **2. Predictions, reflection, and resolution** | Makes predictions about a story, reconsiders them in light of observed evidence, and checks their outcomes. Distinguishes predictions from confirmed facts, with attention to episode context and spoiler boundaries. |
| **3. A personality shaped by shared experiences** | The autonomous v3 engine (M1–M10) maintains mood, emotions, opinions, interests, goals, conversation arcs, memories, and reflection. Shared experiences can inform later topics and opinions rather than merely accumulating chat history. |
| **4. Expression beyond words** | Separates speech from bodily animation, selecting nods, surprise, joy, disappointment, reading, tea breaks, and quiet reactions as appropriate. Silence is also part of spending time together. |

### Next focus: Turbo and a personality shaped by shared experiences

**Turbo (planned research and development)** explores screen observation every 1–3 seconds, with an initial target of a bodily reaction within one second of detection (observation wait time measured separately). Immediate local reactions are separated from deeper cloud understanding and speech when needed. API frequency, heat, and battery use must also be evaluated.

**Animation Lab (planned research and development)** builds on 53 existing action definitions and 14 candidate generated clips to improve full-body sprites, temporal consistency, transitions, and emotional expression. Severe visual artifacts disqualify a clip; human visual review is required.

**GPU distillation and lightweight inference (planned research)** investigates whether event salience, speech timing, emotion/action selection, and memory retrieval can be handled by lightweight local decision systems. Running a large generative model on a phone is not the goal.

These are goals documented in [the approved development plan, Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18). Claims of being faster than competing products or offering unique capabilities require comparable measurements.

## Development status (December 16, 2026)

**The main branch contains the earlier foundation and documentation; v0.5.1-preview is the latest published APK; the latest development series is Phase 8 (PRs #16 → #17 → #19, not merged).** Not all of the following features are included in the published APK.

| Area | Latest development status |
| --- | --- |
| Co-viewing and conversation | DeepSeek Flash Vision, screen/audio observation, proactive speech, opt-in image sharing (#15) |
| Autonomous personality | Java port of v3 modules M1–M10, connecting 53 action choices, memory/reflection, emotion, opinions, and interests (#16) |
| Predictions and shared memory | Local prediction checking linked to v3 (#17); grounded memory retrieval and suppression of unsupported claims about unresolved predictions (#19) |
| Inference | Embedded Qwen/llama.cpp removed in favor of a lightweight local personality engine and consent-based DeepSeek API. Device-only mode has no generative LLM or offline image understanding; OCR remains |
| UI | Five tabs: Veranda, Memories, Character, API, and Settings; API usage and estimated cost tracking (#16) |
| Physical expression | Earlier preview uses 159 WebP assets and 53 actions. Processing, evaluation, and runtime integration of 14 candidate video clips are research goals (#18) |
| Distribution | Development APKs are available through Actions artifacts. Persistent signing key registration and physical-device validation remain pending |

### Measured results

| Metric | Result and evaluation conditions |
| --- | --- |
| Personality engine parity | 1,676 ticks with matching research and Java decisions under identical inputs, responses, and configuration (JVM / Android 15, #16) |
| Memory retrieval | 3/3 in each of device-only, cross-story reflection, and live DeepSeek conditions on the independent phase8n set (small simulated evaluation, #19) |
| Live DeepSeek | Three runs, $0.067 estimated upper-bound total cost, 1.7–2.0 s mean response time, 55–63% cache hit rate (#19) |
| Quiet observation and prediction resolution | Zero speech on 43 designated quiet steps, zero disagreements with prediction resolution after correction (within the test scenarios, #19) |
| Regression testing | Zero failures across 275 JVM tests and 40 Android 15 cases (#19 report; total Android cases may include skipped tests) |

Continuous real-device co-viewing, perceived naturalness, battery/thermal behavior, Turbo latency targets, and new sprite quality are not yet validated. Small evaluation sets do not establish general performance guarantees.

- [Autonomous engine and API tracking PR #16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) · [Prediction and memory integration PR #17](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/17) · [Memory improvements and live API evaluation PR #19](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/19)
- [GPU research and approved direction Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18) · [Research branch](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/autonomous-engine) · [Development and branch index](engawa/DEVELOPMENT_STATUS.md)

## Try it or build it

Android 14 and newer are targeted; Android 15 emulator is the primary test environment.

- Published preview: [v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) uses the earlier character and inference architecture. Read its asset terms, signing and backup warnings. It is not a stable release.
- Latest development build: [Phase 8 Actions](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49783025270). Artifacts may require sign-in and access. Do not publicly distribute builds containing assets without confirming rights.
- Persistent signing key registration is pending. APKs signed with different keys cannot be installed over each other. Back up memories/settings and do not uninstall if irreplaceable data remains. [Signing guide](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)
- The [Android README (Japanese)](engawa/README.md) describes the older main foundation; consult the [Phase 8 report](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/feature/phase8-memory/engawa/PHASE8_REPORT.md) for the latest branch.

## Technical architecture

```mermaid
flowchart TD
    V["Screen / OCR"] --> C["Context understanding / Attention"]
    A["Voice / Audio"] --> C
    M["Memory / Personality / Emotion"] <--> C
    C --> P["Behavior selection"]
    P --> E["Expressions / Animation / Daily actions"]
    P --> S["Conversation / Quiet observation"]
    C -. When needed .-> L["DeepSeek API / Consent and budget"]
    L --> C
```

This diagram describes the Phase 8 development direction, not the older main architecture. See the development records for the actual implementation and validation scope of each feature. Sources and usage of open-source software (OSS) are documented separately.

## Documentation

Most detailed technical documents are currently in Japanese.

| Document | Description |
| --- | --- |
| [Current development and branch index](engawa/DEVELOPMENT_STATUS.md) | Status, PRs, releases and branch organization |
| [Video animation handoff](engawa/VIDEO_ANIMATION_HANDOFF.md) | Next asset conversion and playback integration |
| [Android README](engawa/README.md) | Setup, AI integration, building, and limitations |
| [Roadmap](engawa/ENGAWA_ROADMAP.md) | Development stages, upcoming priorities, and branch management |
| [Development records](engawa/PROGRESS.md) | Implementation and validation history |
| [Co-viewing system](engawa/CO_VIEWING_SYSTEM.md) | Screen observation and shared experiences |
| [Daily life system](engawa/LIFE_SYSTEM.md) | Autonomous character behavior |
| [Character specification](engawa/CHARACTER_SPEC.md) | Asset formats and animation |
| [Engine interfaces](engawa/ENGINE_INTERFACES.md) | Internal interfaces |
| [OSS dependencies](engawa/OSS_DEPENDENCIES.md) / [Research notes](engawa/OSS_RESEARCH.md) | Adopted technologies and sources |
| [Third-party notices](engawa/THIRD_PARTY_NOTICES.md) | OSS attribution and notices |
| [Rights and distribution](RIGHTS_AND_DISTRIBUTION.md) | Naming, assets, and pre-distribution checks |

## Privacy and rights

Screen observation and audio capture require explicit user permission. Engawa does not bypass protected content restrictions. Transmission of screen content, history, or memories to cloud services follows individual settings. Do not include apps that handle confidential information in screen observation.

Engawa is an independent, unofficial project and does not imply affiliation with the rights holders of third-party products or characters. The project name is provisional, and trademark and asset redistribution permissions still require confirmation. Third-party assets and models are subject to their respective terms of use.

For more information, see [RIGHTS_AND_DISTRIBUTION.md](RIGHTS_AND_DISTRIBUTION.md).
