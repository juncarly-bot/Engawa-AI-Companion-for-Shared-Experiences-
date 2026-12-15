# Third-Party Notices & Design Attribution

`research/autonomous-engine/` is implemented cleanly in Python for Engawa research.
No verbatim source files, model weights, prompts, or binary assets from the external repositories
below are bundled here. In accordance with MIT and Apache-2.0 attribution conventions (and
matching `engawa/app/src/main/assets/notices/`), the notices and exact commit references for
all design-referenced repositories are listed below.

Note: `olise366oi/kairos-agent/backend/drivesoid/` is licensed under CC BY-NC-SA 4.0 (v2.1.0+)
and was **strictly excluded** from all reading, adaptation, and reuse.

---

## 1. kairos-agent (MIT License)
- Repository: https://github.com/olise366oi/kairos-agent
- Commit: `9cbf47b86e1b2fbf5b2f984d94ee70e86e8310ed` (excluding `backend/drivesoid/`)
- Design references: `backend/companion_awakening/heartbeat.py`, `backend/companion_awakening/engine.py`, `backend/api_usage.py`, `docs/DESIGN_DECISIONS.md`
- Copyright (c) 2026 Kairos Project
- License: MIT (see `engawa/app/src/main/assets/notices/AIRI-MIT.txt` for full MIT text)

## 2. Project N.E.K.O. (Apache License 2.0)
- Repository: https://github.com/Project-N-E-K-O/N.E.K.O
- Commit: `c16203a3b1254c0d6787f6770cf91dc101e17a95`
- Design references: `.agent/skills/proactive-chat/references/{gate-chain,anti-repeat,focus}.md`, `main_logic/proactive_chat/decisions.py`, `docs/design/deep-topic-hooks.md`, `main_logic/topic/delivery.py`, `main_logic/activity/master_emotion.py`
- Copyright 2025-2026 Project N.E.K.O. Team; Copyright (c) 2025 Hongzhi Wen
- License: Apache License 2.0 (see `engawa/app/src/main/assets/notices/Miru-Apache-2.0-LICENSE.txt` for full Apache-2.0 text)

## 3. AIRI (MIT License)
- Repository: https://github.com/moeru-ai/airi
- Commit: `1dc6837763e784f5a2071eef6a52766c3da33ca0`
- Design references: `integrations/minecraft/src/cognitive/perception/rules/temporal-detector.ts`, `integrations/telegram-bot/src/bots/telegram/agent/attention-handler.ts`, `packages/core-agent/src/agents/spark-notify/schema.ts`
- Copyright (c) 2024-PRESENT Neko Ayaka
- License: MIT (see `engawa/app/src/main/assets/notices/AIRI-MIT.txt` for full MIT text)

## 4. Generative Agents (Apache License 2.0)
- Repository: https://github.com/joonspk-research/generative_agents
- Commit: `fe05a71d3e4ed7d10bf68aa4eda6dd995ec070f4`
- Design references: `reverie/backend_server/persona/cognitive_modules/retrieve.py`, `reverie/backend_server/persona/cognitive_modules/reflect.py`
- Copyright 2023 Joon Sung Park
- License: Apache License 2.0 (see `engawa/app/src/main/assets/notices/Miru-Apache-2.0-LICENSE.txt` for full Apache-2.0 text)

## 5. OmniPro (MIT License)
- Repository: https://github.com/RuixiangZhao/OmniPro
- Commit: `7c72e8117f180bf9a22320c1dc2c005bbe4c4a0f`
- Paper: Zhao et al., "OmniPro: A Comprehensive Benchmark for Omni-Proactive Streaming Video Understanding", arXiv:2605.18577 (2026)
- Design references: `evaluators/online_evaluator.py`, `metrics/online/scorer.py`, `metrics/probe/aggregator.py`
- Copyright (c) 2026 OmniProact-Bench Authors
- License: MIT (see `engawa/app/src/main/assets/notices/AIRI-MIT.txt` for full MIT text)
