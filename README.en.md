# Engawa

[日本語](README.md) | **English**

**AI Companion for Shared Experiences**

Games, movies, studying, and the little moments in between. Engawa is an independent Android AI companion designed to share everyday experiences, respond through expressive animation, and remember moments together.

> **Development preview**  
> Engawa is not yet available as a stable public release. The following sections distinguish the foundation on the main branch from work on experimental development branches.

## Concept

Engawa aims to be more than a chatbot that answers questions. With the user's permission, it observes screen content and audio to understand the current situation and chooses whether to speak, express itself through facial or bodily animation, or simply watch quietly.

- **Shared experiences:** Enjoy games, videos, music, reading, and learning together.
- **Expressive animation:** Speech and movement are independent, allowing the character to react silently through expressions and everyday actions.
- **Memory:** Save shared experiences with user approval and recall them in later conversations.
- **On-device processing:** Prioritize lightweight local recognition and decision-making, consulting authorized AI models when needed.

## Development status (December 16, 2026)

**The main branch contains the earlier foundation and documentation; v0.5.1-preview is the latest published APK; Phase 8 (draft PR #16) is the latest development build and is not merged.** The features below are not all present in main or the published APK.

| Area | Latest development status |
| --- | --- |
| Shared experiences | DeepSeek Flash Vision, screen/audio observation, proactive conversation, opt-in image sharing and confirmed user-requested actions (#15) |
| Autonomous personality | Java port of v3 modules M1–M10, connecting attention, emotion, interests, opinions, conversation, memory/reflection and 53 animation choices (#16) |
| Inference | Phase 8 removes embedded Qwen/llama.cpp in favor of a lightweight local personality engine and authorized DeepSeek API. Device-only mode has no generative LLM or offline image understanding; OCR remains |
| Memory and daily life | Story memory, prediction checks, diary, lifestyle support and nonverbal reactions implemented in development branches |
| UI | Five tabs: Veranda, Memories, Character, API and Settings; API usage and estimated cost tracking (#16) |
| Character | Earlier preview uses 159 WebP assets and 53 actions. A new video-based animation direction and catalog of 11 clips are documented; source upload, conversion and runtime integration remain pending |
| Validation | Phase 8 report records 37 Android 15 emulator tests passing, zero failures; latest CI passed. Physical-device and real game/video experience remain unverified |

- [Phase 8 PR #16](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/16) · [Phase 8 report (Japanese)](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/PHASE8_REPORT.md) · [Latest CI (05fb596)](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049)
- [DeepSeek co-viewing PR #15](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/pull/15) · [Research branch](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/autonomous-engine)
- [Development and branch index (Japanese)](engawa/DEVELOPMENT_STATUS.md) · [Development history](engawa/PROGRESS.md)

## Try it or build it

Android 14 and newer are targeted; Android 15 emulator is the primary test environment.

- Published preview: [v0.5.1-preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) uses the earlier character and inference architecture. Read its asset terms, signing and backup warnings. It is not a stable release.
- Latest development build: [Phase 8 Actions](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/49746495049). Artifacts may require sign-in and access. Do not publicly distribute builds containing assets without confirming rights.
- Persistent signing key registration is pending. APKs signed with different keys cannot be installed over each other. Back up memories/settings and do not uninstall if irreplaceable data remains. [Signing guide](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/SIGNING.md)
- The [Android README (Japanese)](engawa/README.md) describes the older main foundation; consult the [Phase 8 report](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/05fb596bae5a89762397987e4c000bba32b634ed/engawa/PHASE8_REPORT.md) for the latest branch.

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
