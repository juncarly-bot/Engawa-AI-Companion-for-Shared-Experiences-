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

## Development status

This overview is based on verified development records as of December 12, 2026.

| Area | Foundation on main | Integrated development build |
| --- | --- | --- |
| Persistent overlay and conversation | Implemented | Retained and extended |
| Screen recognition | ML Kit OCR and image differencing | Improved subtitle, score, and screen-change tracking |
| Voice and audio | Voice input and text-to-speech | Added SenseVoice / sherpa-onnx and YAMNet |
| Cognition and behavior | Observation decisions, quiet watching, and silent reactions | Event-driven context understanding, attention, and speech arbitration |
| Daily life and memory | Everyday behaviors and SQLite memory | Emotion intensity, bodily animation, and memory v2 |
| Character assets | Legacy PNG pack | Integration of finished 512px WebP assets is a next step |
| Local inference | llama.cpp / Qwen | Continued use; LiteRT-LM is at the comparative experiment stage |

For integrated development commit `301c1c4`, the reported results were 101 passing JVM unit tests and 20 passing Android 15 emulator tests, with zero failures and one skipped test. These results do not guarantee real-device usability or accurate understanding of movies and games.

- [Integrated development test results](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566)
- [Integrated development branch](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/feature/integrated-cognition)
- [Detailed development records (main; Japanese)](engawa/PROGRESS.md)

## Try it or build it

Engawa targets Android 14 and newer, with Android 15 as the primary test environment. Long-running operation, heat generation, and battery consumption on physical devices have not yet been verified.

1. Open [GitHub Actions](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions), choose a successful run for the desired branch, and download the Engawa-debug artifact.
2. Extract the ZIP file and install the APK. You can start in mock mode without an API key.
3. Grant overlay, notification, and screen observation permissions individually as needed.

The [verified integrated development APK (sign-in may be required)](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/48965017566/artifacts/16613123146) was built before the finished character assets were integrated. Export your memories before switching to an APK signed with a different signing key.

For detailed configuration and build instructions, see the [Android app README (Japanese)](engawa/README.md).

## Technical architecture

```mermaid
flowchart TD
    V["Screen / OCR"] --> C["Context understanding / Attention"]
    A["Voice / Audio"] --> C
    M["Memory / Personality / Emotion"] <--> C
    C --> P["Behavior selection"]
    P --> E["Expressions / Animation / Daily actions"]
    P --> S["Conversation / Quiet observation"]
    C -. When needed .-> L["Local AI / Authorized cloud AI"]
    L --> C
```

This diagram illustrates the intended integrated architecture. See the development records for the actual implementation and validation scope of each feature. Sources and usage of open-source software (OSS) are documented separately.

## Documentation

Most detailed technical documents are currently in Japanese.

| Document | Description |
| --- | --- |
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
