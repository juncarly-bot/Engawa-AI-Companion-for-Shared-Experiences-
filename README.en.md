# Engawa

[日本語](README.md) | **English**

Engawa is an Android companion that watches a game or video with you. With your permission, it follows changes on screen and in playback audio. It can react with a gesture, wait for a pause to comment, or bring up a moment you shared earlier.

**Development preview · Android 14 or later**  
The public build is **v0.5.1-preview**. The examples below describe development builds. Memory and conversation changes in [Phase 10](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/feature/phase10-integrated-companion) are still under test.

## What watching together looks like

- **During a game**, the character can lean in or react to a sudden change before saying anything.
- **During a conversation on screen**, Engawa can hold a comment while someone is speaking and suppress repeated reactions.
- **As a story unfolds**, Engawa can keep a prediction separate from what it has seen and revisit it when new evidence appears.

## Try Engawa

1. Choose the [public preview](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/releases/tag/v0.5.1-preview) for the older build or the [Phase 9 debug APK](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50350908007) for development testing. Look under **Artifacts** for `Engawa-0.6.0-dev-bb00ac9-debug`. GitHub may require sign-in and artifacts can expire.
2. Back up memories and settings first. Different signing keys can prevent an in-place update. Keep the existing installation if you cannot back up its data.
3. Allow individual apps and start with a video you have permission to share. Check screen capture, playback audio and cloud permissions separately. Exclude banking, password managers and private messages. DeepSeek API usage may incur charges.

## Development status · December 19, 2026

**What changed in Phase 10**

- **Shared memories.** [Android SQLite integration](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/105a24c) connects chat, profiles, the memories tab and shared viewing to the same store. It supports importing older records and switching search methods.
- **Timing and expression.** [Conversation controls](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/f83b8e0) limit repeated questions and praise. The character can still react with a gesture while holding a comment for a pause.
- **Privacy and reliability.** [Fixes](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/commit/31b7473) cover sensitive app exclusions, speech suppression that persisted after a conversation, memory ID collisions after deletion and observation stuck in high-frequency mode.

**Verification.** In [Phase 10 CI at `f83b8e0`](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50431047619), the debug APK build and upgrade test passed. The Android 15 device test job failed. Battery use, heat and conversation quality on a physical phone remain unverified.

**Phase 9 baseline.** The [31-minute Android 15 emulator test](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/actions/runs/50355671134) exercised the cognition engine directly. It made 620 decisions, produced one speaking event and made zero paid API calls. The test did not cover the full path from capture to rendering or establish everyday conversation frequency or cost.

## Research findings

These experiments measure individual components separately from the public preview.

- [Stage 7](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3c7b114/research/real-world-cognition-lab/stage7/FINAL_REPORT.md) measured a 7.86% character error rate for SenseVoice on Japanese speech mixed with music at 0 dB SNR. Mean recall across synthetic categories of important screen changes was only 43.9%.
- [Long-video understanding](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/669436f/research/long-video-teacher-lab/FINAL_REPORT_JA.md) found that subtitles improved accuracy by up to 17.8 percentage points on a 45-question comparison. Adding unreliable sound labels hurt accuracy in some settings.
- [Long-term memory](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/49727d0/research/episodic-memory-relationship/FINAL_REPORT.md) reduced p95 search latency from 39.27 to 4.44 ms on a public English conversation benchmark. Evidence retrieval in the top ten fell from 88.1% to 81.1%, and the system failed to abstain on all 30 questions with insufficient evidence.

<details>
<summary>Design, animation and research history</summary>

## The idea: watch together, think together, feel together, remember together

**Not just someone to chat with, but a companion that takes part in the same experience.** With permission to observe screen content and audio, Engawa is designed to share games, anime, videos, reading, browsing, studying, and everyday moments on Android. Rich shared experiences take priority over general-purpose assistant functions or device automation.

### Four distinctive design strengths

| | Engawa's approach |
| --- | --- |
| **1. Proactive co-viewing** | Reacts to screen and audio events without waiting for a question, choosing to speak, celebrate, express surprise, or watch quietly. Lightweight local decisions are combined with DeepSeek when needed instead of sending every observation to the cloud. |
| **2. Predictions, reflection, and resolution** | Makes predictions about a story, reconsiders them in light of observed evidence, and checks their outcomes. Distinguishes predictions from confirmed facts, with attention to episode context and spoiler boundaries. |
| **3. A personality shaped by shared experiences** | The autonomous v3 engine (M1–M10) maintains mood, emotions, opinions, interests, goals, conversation arcs, memories, and reflection. Shared experiences can inform later topics and opinions rather than merely accumulating chat history. |
| **4. Expression beyond words** | Separates speech from bodily animation, selecting nods, surprise, joy, disappointment, reading, tea breaks, and quiet reactions as appropriate. Silence is also part of spending time together. |

### Everyday moments, shared

Celebrate a hard-earned victory together. Make a prediction about a story and revisit it later. Read quietly while your companion drinks tea, then recall a story you watched together days ago. Engawa is designed around these small, accumulating experiences.

## Perception Lab: recognizing events from screen and audio (GPU research complete)

The A100 80GB study froze 1,911 evaluation samples in advance, separating training and evaluation by work, speaker, and other relevant units. It compared vision, audio, temporal fusion, and distillation. New paid API spending was $0, excluding compute costs. Publishable artifacts are available on [research/perception-lab](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/perception-lab).

| Benchmark | Result | Interpretation |
| --- | --- | --- |
| Short simulated-game event miss rate | Fixed 10s: 86.0% → adaptive Turbo: 13.3% | Sampling comparison, not real-device response latency |
| Speech-turn gap detection with BGM | 20% → 100% with Silero VAD v5 | 15 mixed-audio examples; local integration candidate |
| Non-speech processing | SenseVoice false recognition 46.7%; Silero gate false pass 6.7% | Different metrics; combined VAD/ASR pipeline needs device validation |
| Unseen simulated-game recognition, Macro-F1 | Audio 0.358; vision 0.469; both 0.536; temporal cross-attention 0.655 | Evidence for combining modalities and time |
| Lightweight distilled model | OOD 0.662 ± 0.028; 15.6 KB INT8 candidate | Other layout: 0.336 ± 0.167; insufficient generalization and noncommercial training data, research only |
| Image-only important-event recognition | Qwen3-VL-8B F1 0.947 | GPU teacher on simulated games, not Android performance |
| Sound event and emotion classification | CLAP OOD F1 0.946; Qwen2-Audio OOD F1 0.864 | Separate GPU teacher benchmarks, not on-device deployment targets |

Priority Android candidates include Silero VAD, automatic multilingual SenseVoice recognition, visual delta and OCR rule improvements, adaptive Turbo (3s baseline, 1.1–1.5s bursts, 10–20s idle), parallel audio processing, abstention when evidence conflicts, and selective DeepSeek Vision calls. Estimated emotion is not a confirmed fact; cloud image sharing remains subject to consent and budgets.

**Research results are not product performance.** Long co-viewing sessions with commercial games or YouTube, continuous browsing understanding, battery, thermal behavior, latency, and live API cost remain unverified on physical devices. Restricted assets and distilled checkpoints are not included in the public branch.

[Research report](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/PERCEPTION_LAB_REPORT.md) · [Android handoff](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/ANDROID_PERCEPTION_HANDOFF.md) · [License audit](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/LICENSE_AUDIT.md) · [Reproduction guide](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/blob/3058970f3a764b2241fa2d54d23fd1db3a3c220d/research/perception-lab/reports/REPRODUCE.md)

## Frequent observation, selective cloud inference

**Adaptive Turbo (research; not integrated)** explores observation intervals of 1.2–3.5 seconds, filtering important changes on-device. Physical reactions, quiet observation, and cloud reasoning are separate paths, so more frequent observation need not mean proportionally more API calls. A physical reaction within one second of detection is an initial target, not measured end-to-end latency.

| Initial simulated comparison: 129.4 minutes, 69 events | Earlier 10s | Naive fast observation | Turbo with distilled gate |
| --- | ---: | ---: | ---: |
| Event detection | 58.0% | 92.7% | 87.0% |
| Brief notification detection | 51.2% | 90.2% | 85.4% |
| API calls/hour | 25.0 | 110.8 | 25.5 |
| Estimated API cost/hour | $0.0103 | $0.0454 | $0.0105 |

The initial simulation reported approximately 77% fewer API calls than naive fast observation. However, the subsequent distillation audit found data and feature problems, described below. **This is not a guaranteed product-level saving or a validated result on unseen content.**

A follow-up six-hour simulated stress test across five conditions reported false-reaction rates of 5.6–6.3% with a first-layer filter and salience gate, compared with 62.4–68.8% for rule-only Turbo under rapidly changing games and repeated subtitles. Adaptive Turbo is a candidate for the default mode, pending independent gate evaluation and physical-device testing.

### Spend the API budget on richer experiences, not just savings

In a simulated three-hour co-viewing session, coverage of important-event thought and memory opportunities rose from 39.5% at a limit of 25 calls/hour to 79.6% at 50 and 91.8% at 100 (59.7 actual calls/hour). Proposed defaults are 60–80 calls/hour, or 25–30 for economy mode. Thinking and speaking remain separate.

At three hours/day for 30 days, 59.7 calls/hour, JPY 150/USD, and the audit's estimated $0.000415/call, projected monthly API cost is about JPY 335 (about JPY 685 at the assumed uncached rate of $0.00085/call). **These are estimates, not actual bills or evidence of reasoning quality or battery performance.** DeepSeek remains the current primary backend; comparing other cloud APIs is a future research candidate.

## Animation Lab: emotion before words

The project retains its 53 existing action definitions while researching offline GPU-generated and processed full-body sprites. Of 14 candidate source videos, 10 were available and converted to 512×512 at 24 fps following a five-method matting comparison. A hybrid approach combines BiRefNet, exterior-region protection of interior pixels, optical-flow stabilization, and background color removal.

| Follow-up audit report | Result |
| --- | --- |
| Candidate clips | 9 of 10 processed; four source clips still unavailable |
| Candidate frame inspection | 1,021 frames; zero detected clipping or floating artifacts |
| Transition evaluation | 9×9 = 81 pairs; minimum 77.1 / mean 88.8 (custom score) |
| WebP q88 size for all ten clips | 35.2 MB |
| Rejected clip | sad_01: source camera zoom clips the character |

Automated screening does not establish natural acting or transitions. Human review, playback integration, and real-device RAM and battery measurement remain pending. Assets will not be added to public APKs or repositories without redistribution rights.

## GPU research and rigorous re-evaluation

The goal is to train or evaluate larger teachers on GPUs and transfer only lightweight decisions to the phone. An audit invalidated the initial high distillation scores as an adoption basis: 224/645 evaluation examples (34.7%) shared synthetic templates with training examples, and five input features were unavailable in the first Android observation layer. A separate 100-case out-of-distribution (OOD) evaluation with five seeds reported:

| Task | Audit result and decision |
| --- | --- |
| Salience | Old model OOD F1 0.310; strict rules 0.711. New distilled model still insufficient as a standalone replacement; study auxiliary use |
| Action routing | New model Macro-F1 0.636; strict rules 0.648. Prefer rules |
| Emotion/action choice | New model 0.403; strict rules 0.652. Reject |
| Memory reranking | Seven-weight linear model achieved R@1 100% on 6/6 OOD cases; small-sample candidate requiring more evaluation |
| Prediction resolution | Keep the existing Java judge; reject standalone distilled replacement |

Avoid adding ONNX Runtime solely for tiny MLPs; prefer lightweight array operations where appropriate. Further research prioritizes runtime-available features, diverse non-overlapping data, and independent evaluation, not GPU size or synthetic data volume alone.

These are developer-reported Colab research and audit results from December 16–17, 2026 (`ISSUE18_GPU_RESEARCH_REPORT.md`, `AUDIT_V2_REPORT.md`, `ANDROID_INTEGRATION_HANDOFF_SPEC.md`, privately stored in Drive), not independently reproduced results from public code. [Research plan, Issue #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18)

## A veranda that changes with the day (approved design; not implemented)

A living space rather than a control panel: soft paper and wood textures, rounded speech bubbles, a memory journal, and UI colors synchronized with the time-of-day background.

| Local device time | Theme | Background / accent |
| --- | --- | --- |
| 06:00–10:00 | Young leaves & warm paper | `#F4F0E7` / `#829B7C` |
| 10:00–16:00 | Blue sky & white clouds | `#ECF3F7` / `#7C9FB5` |
| 10:00–16:00 | Cherry blossoms & porcelain | `#FAF1F0` / `#BB8993` |
| 16:00–19:00 | Honey & afternoon light | `#F5EADC` / `#B48D58` |
| 19:00–06:00 next day | Moonlight & wisteria | `#222532` / `#AD9FCB` |

The home stays in the same veranda and garden, with lightweight layers for time of day, seasons, wind, rain, and clouds. Memories draw on a living-room motif and Settings on a study. Approved plans include tap-to-type, long-press observation controls, emotion-responsive speech bubbles, and six-stage onboarding; integration is pending. Background effects do not require API calls.

The two daytime themes are chosen with equal probability each day and remain consistent across restarts that day. Colors transition gently without moving controls. Everyday settings focus on watching together, talkativeness, and thinking depth, while technical settings and API usage stay in their dedicated areas. Observation state and immediate stop controls remain visible and accessible.

See [approved UI design, Issue #5 §8](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/5).

</details>

<details>
<summary>Architecture and developer resources</summary>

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
| [Approved UI design #5](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/5) | Time-of-day themes, settings, observation consent |
| [Perception Lab](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/tree/research/perception-lab) | Vision, audio, temporal recognition results and Android handoff |
| [GPU research plan #18](https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-/issues/18) | Turbo, animation, and distillation |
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

</details>

## Privacy and rights

Screen observation and audio capture require explicit user permission. Engawa does not bypass protected content restrictions. Transmission of screen content, history, or memories to cloud services follows individual settings. Do not include apps that handle confidential information in screen observation.

The planned UI will explain observation scope at first launch and obtain consent before starting, then use a manual exclusion list for ordinary apps. Users will be asked to exclude banking, payment, password manager, and private messaging apps before observation begins. Consent to local observation is separate from cloud transmission. Automatic sensitive-app detection, recommendations, and exclusion are deferred; users must not assume automatic protection. OS protections, observation pause during keyboard input, and immediate stop remain required.

Engawa is an independent, unofficial project and does not imply affiliation with the rights holders of third-party products or characters. The project name is provisional, and trademark and asset redistribution permissions still require confirmation. Third-party assets and models are subject to their respective terms of use.

For more information, see [RIGHTS_AND_DISTRIBUTION.md](RIGHTS_AND_DISTRIBUTION.md).
