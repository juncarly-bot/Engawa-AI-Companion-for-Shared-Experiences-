# Scenario Event Contract (`scenarios.jsonl`)

All scenarios are **artificial**. Every line carries `"artificial": true` and the notice
`"本シナリオは評価用に人工的に構成した架空の共同体験であり、実在の作品・人物・利用者・アプリの記録ではない。"`.
No real works, persons, user data, or sealed evaluation data are used.

## Top-level fields

| field | meaning |
| --- | --- |
| `id` | Stable unique scenario ID (`CATEGORY-RECIPE-Vnn`) |
| `category` | One of 18 required topic categories or `multi_mix` |
| `recipe`, `variant` | Motif name and structural variant number |
| `domain` | `game`, `anime`, `movie`, `reading`, `music`, `lecture`, `chat`, `study` |
| `setting` | Fictional work / app package (`com.example.*`) / activity |
| `duration_sec` | Virtual duration |
| `tags` | `speech_opportunity`, `speech_hold_expected`, `long_silence`, `screen_unavailable`, ... |
| `events` | Ordered list of events (non-decreasing `t` seconds) |
| `summary` | Counts and a `structural_signature` (unique across all 561 scenarios) |

## Event types (`t` in scenario seconds; player uses `t*1000` ms)

| type | fields | player action |
| --- | --- | --- |
| `frame` | `app`,`text`,`hash`,`visual` (`static/subtitle/hud/cut/scroll/pan/noise`), `screen_ok`, optional `activity` | `ContextEngine.frame` when `screen_ok=true`; otherwise screen-unavailable sensor + counter. Phase 9 ext derives a synthetic 64x36 luma grid from `visual`. |
| `sound` | `label`,`busy`,`salient`,`audio_ok` | `ContextEngine.sound` when `audio_ok=true`; otherwise audio-unavailable sensor + counter. |
| `words` | `text`,`event` (`会話/音楽/笑い声/拍手/歓声/泣き声`) | `ContextEngine.words` (media dialogue hold 3.5 s). |
| `acoustic` | `hits[{category,score,duration_sec}]` | `ContextEngine.acoustic` (alarm/explosion set 4 s tense hold). |
| `user_speech` | `text` | `ContextEngine.userSpeech` (12 s hold). |
| `user_chat` | `text` | `ContextEngine.userChat` (12 s hold) + `NarrativeMemory.userComment` when a work is bound. |
| `user_comment` | `text` | `NarrativeMemory.userComment` when a work is bound. |
| `silence` | `seconds` | Virtual time gap only; player derives elapsed time from event timestamps. Long gaps (>=600 s) are explicit events. |
| `bind_work` | `setting`,`app`,`activity`,`screen_text` | `NarrativeMemory.ref/bind` (resume moment counted) + context bind. Empty setting = chat (no work binding). |
| `note` | `note{scene,people,claims,question,foreshadow,resolved,importance}`, `evidence`, `score`, `emotion`, `checks` | `NarrativeMemory.apply` (model-free story note; observed claims are downgraded when evidence lacks the words). |
| `predict` | `subject`,`expect`,`basis`,`confidence`,`game`,`evidence`,`said` | `NarrativeMemory.predict` (predictions with unrelated basis are rejected). |
| `check` | `screen`,`checks{id:quote}` | `NarrativeMemory.check` (answer check against a quoted on-screen sentence). |
| `round` | `won`,`title` | `NarrativeMemory.round`. |
| `proposal` | `expect` (`speak`/`not_speak`/`body`/`any`), `act`,`score`,`text`,`emotion`,`memoryCandidate`,`frameAge`,`paceReady`,`sinceReaction`,`previousReaction`,`recentTexts`,`voiceReady`, optional `preferSilent` | `CompanionPolicy.decide` (fixed settings: frequency 50, bias 0, energy .5, lively false, gestureRate 50) then `CoViewingDirector.review`. If spoken: `ContextEngine.spoke` + `director.record`. |
| `failure` | `kind` (`api_*`, `permission_revoked`, `audio_blocked`, `audio_permission_revoked`, `screen_glitch`, `secure_screen`, `app_switch`) | Counters + context sensors; Phase 9 ext applies API-gate/echo state where relevant. |
| `network` | `online` | Offline/online counters (cloud consent is probed separately). |
| `recall` | `query`,`expect[]`,`tag`, optional `return_after_gap` | `NarrativeMemory.context(query, wall, 800)`; hit when all `expect` substrings appear in the returned prompt block. Skipped when no work is bound (chat scenarios). |

## Proposal expectations (the important part)

* `speak`: The generator places this only after documented hold windows expire (media dialogue 3.5 s,
  tense 4.0 s, user speech/chat 12 s) and with score >= 78, using `question` action for reading/study.
  It means: a well-formed, timely proposal at this moment should produce a spoken response.
* `not_speak`: The generator places this INSIDE a documented hold window or blocker (user speaking,
  media dialogue, tense, quiet preference, repeated opening/text, stale frame, low score, short
  low-information reaction). Spoken output here is counted as an erroneous speech.
* `body`: reserved for explicit body-only expectations; `any`: recorded but not scored.

Scenarios whose recipes had no stored memory before a recall probe get one explicit artificial
`note` fixture (`"memory_fixture": true`) right after the first `bind_work` (hence **before** any
return-after-gap), so recall expectations are answerable from memory that existed at recall time.

## Structural diversity rules (anti-inflation)

1. Every scenario must have a distinct `structural_signature` (sequence of semantic event shapes,
   including ambient frames and pauses) — 561/561 unique.
2. Every variant changes the structure (prefix ambient frames 2–6 with varying visual kinds,
   1–3 interleaved ambient frames at varying positions, tail pause/frame shape), not only names or numbers.
3. Payload duplicates (ignoring timestamps/hashes) must be 0.
4. Category evidence rules (see `SCENARIOS/generate_scenarios.py:CATEGORY_EVIDENCE`) require the
   events that justify the category (e.g. long silence >= 600 s, screen_ok=false, audio_ok=false,
   API failure kind, offline event, return-after-gap recall, ...).
5. `validate_scenarios.py` enforces all of the above plus PII-like pattern rejection.
