# API Cost Audit — Phase 10/11 Baseline

Independent Audit & QA, 2026-12-19. Branch `research/continuous-independent-audit`.
Product baseline: `10dacab` (sources identical at `7eb2ffc`). This audit used **no paid API**: every measured
value below is from offline/mock/loopback tests, code constants, and clean evidence in this branch. All monetary
amounts are estimates unless explicitly marked otherwise. Monthly figures are **estimates**, not invoices.

## 1. Evidence basis (measured vs estimated)

| Item | Class | Value | Evidence |
| --- | --- | --- | --- |
| Paid DeepSeek/external API calls during this audit (A1–A5 probes, full JVM suite, CI evidence used) | **Measured** | **0 calls / $0 / ¥0** | JVM 471/471 pass offline (`evidence/jvm-tests/`); privacy/E2E probes offline Robolectric (`evidence/privacy-probes/`, `evidence/e2e-probes/`); frozen lab clean rerun offline (`evidence/frozen-lab-rerun-10dacab/`); CI `Engawa APK` run `50449448237` (tests/offline) |
| Product `api_usage` real rows from audit runs | **Measured** | 0 (all test modes `mock`/`device`/offline/loopback; `Ai.online` never reached DeepSeek host) | Source tests + audit evidence; no product DB from a real run exists in this audit |
| Phase 12 report: paid API calls | Reported measured | 0 calls / $0; real API evaluation gate `SKIPPED (NO_API_KEY)` | `PHASE12_ANDROID_REPORT.md` §3.4 (from `7389280`, context) |
| Phase 12 `DeepSeekApiEvaluationPhase12Test`: 10-turn mock loopback | **Harness-measured (mock, NOT real provider)** | input **12,260 tokens**, output **612 tokens**, cache-hit **10,070 (0.8214)**, estimated **$0.001452**, mock latency avg 5.755 ms / max 22.785 ms | `PHASE12_ANDROID_REPORT.md` §3.4; mock/loopback only, not real DeepSeek billing or real tokenizer |
| Phase 9 virtual-time proxy (offline count model) | **Estimated / proxy** | 30/60/120 min: ask **10/19/37**, local 590/1,181/2,363; `savedTokens` **284,380 / 569,242 / 1,138,966** (hypothetical avoided tokens) | `API_COST_REPORT.md` §3 (from `7389280`); explicitly not real API cost |
| Phase 9 emulator 120-min proxy | Simulated proxy | asks 67 / locals 2,333 | same report §3 |
| Real provider cache-hit rate / real DeepSeek bill after Phase 10/11/12 | **Not measured** | unknown; all labs state 0 paid calls | `API_COST_REPORT.md` §6 (7389280), Phase 12 report |
| Monthly tables in §6 | **Estimated** (transparent assumptions in §6.1) | range tables below | computed from product price table + token/call assumptions |

No real product API logs exist to analyze because no approved paid run was executed in this audit. The product's
`ApiUsage` layer is designed to capture per-attempt provider-reported tokens/cache hits and estimated cost when a
real run is approved (`ApiUsage.java`, `UsageBudget.java`).

## 2. Product API call inventory (code at `10dacab`)

All external generative calls go through `Ai.run` → `Ai.online` (`Ai.java:47-292`). `Ai.current` allows one in-flight
call app-wide; a second caller receives "別の応答を処理中です" without a network request (`Ai.java:47-54`).

| Call site | Task / `purpose` | Trigger and consent gates | Frequency / budget controls | Prompt inputs and caps | Max output tokens |
| --- | --- | --- | --- | --- | --- |
| `AutonomyHost.model().think` → `AutonomyHost.call` (`AutonomyHost.java:336-368,412-425`) | `think` / `spontaneous` (no image) or `screen` (image sent) | v3 autonomous path only (`!mock`); `AutonomyEngine` decides to think; `cloudAllowed` (generative + not offline + `shareContext` + DeepSeek Flash key present); `ApiCostGate.decide` must return ASK_API; user turn is not answered by v3 think (chat panel handles it) | `stage.mayCall()`: `CallBudget.allow` default **40 calls/hour** (`SettingsMigration.java:96`; fallback lively 60/calm 40 if unset; clamp max 600 in `CallBudget.limit`), no concurrent `observationJob`, not answering/tool running, not power-save/low battery; `ApiCostGate` local rules + periodic ask after 5 locals and ≥60 s; `UsageBudget` default **$1/day, $10/month**; `Ai` 45 s timeout | System: `PersonalityPromptAssembler.thinkSystem(..., "")` = `base_persona` (376 chars/940 B) + `co_viewing` module (339 chars/977 B) + `THOUGHT_SCHEMA` (~literal 702 source chars). Prompt: canonical engine context JSON + prediction note + memory note (up to 4 recalls, clipped 450 chars) + timeline note (up to 6 lines, each text clipped **120 chars**, `EventTimeline.java:164-194`) + story note. Image only if `deepseekImages`/cloud image consent and `observeVision`; one JPEG ≤1280 px edge, quality 72 (`ScreenAccess.java:405-441,687-689`). | **420** (`Ai.java:185`) |
| `AutonomyHost.model().reflect` (`AutonomyHost.java:370-376`; called from `AutonomyEngine.java:134-150`) | `reflect` / `memory` | v3 engine `memory.shouldReflect`: `enable_memory_reflection=true`, `sinceReflect >= 4` external nodes, importance ≥ `26` (or session change ≥ 26×.72), 600 s minimum interval on session-end condition; `cloudAllowed` | Runs inside the same `call()`/`Ai` single-job path; subject to `CallBudget`/budget when it reaches `mayCall` | System `base_persona` + `co_viewing` + `REFLECTION_SCHEMA`; payload = up to 12 recent episode/chat nodes (text clipped 90 chars) + active opinions (subject/stance/basis) | **768** (`Ai.java:185`) |
| Legacy observe (`MuseOverlay.evaluate` → `Ai.run` `MuseOverlay.java:2671`) | `observe` / `screen` if image, else `spontaneous` | Only when `!autonomous()` (e.g., developer `legacyCompanion` flag; `mock` mode uses canned mock, no network); `Ai.generative`; `CompanionPolicy.dispatchGate` + `CallBudget`; screen/image requires `shareContext` + vision; same-screen gate skips AI for 10 min; `Ai.flash`/cloud image only with consent | `CallBudget` same per-hour/backoff; sameScreen skip; `CompanionPolicy` quiet fingerprints (10 min); image re-capture throttle 30 s direct / 45–120 s otherwise (`MuseOverlay.java:2408-2425`); `CallBudget.started/finished` around call | System `Prompts` observe prompt + DeepSeek guard; prompt = `preferences` (viewing rules, diary/prediction/avoid, mood/time, signals, feedback) + `screenInput` (`facts` + frame text without clock, up to 4,500 chars) + `contextInput` (`recent` 6×500 chars + `memories` up to 6×450 + `history` timeline/scene; `ContextData.java`, `MuseOverlay.java:2431-2476`) + optional image | **550** (non-stream default `DeepSeekProtocol.java:36`) |
| `ChatPanel.request` → `Ai.run` (`ChatPanel.java:219-254`) | `chat` / `chat` | User presses Send (or quick chat); message ≤4,000 chars. Works in configured mode; DeepSeek cloud requires provider/mode/key; user_input is always sent; screen/image/context only with `shareContext` and vision switches | One in-flight chat call replaces previous (`send()` calls `stop()`, generation++)—not rate-limited to 40/h; no per-turn token cap beyond budgets; `UsageBudget` daily/monthly caps apply (if reserve fails, error message, no network) | System `chatSystem` (base 376 + chat 261 chars) + tools/observe availability notices + DeepSeek guard; payload JSON `user_input` (message ≤4,000), `external_screen_data` (frame text if screen switch on; ≤4,500 chars), `context_data` (LifeHost turn + session/recent chat 6×500 + relation summary + diary recall up to 2×160 preview + related memories up to 6×450 + timeline 8 lines×120 + v4 candidate); optional image | **270** from `assets/personality/prompts/chat.json` via `PersonalityPromptAssembler.maxTokens` (`Ai.java:186-187`) |
| `ChatPanel.extract` → `Ai.run` (`ChatPanel.java:293-305`) | `memory` / `memory` | After a successful chat reply only when "会話を残す" (`remember`) is on **and** `frame == null` (no screen attached) **and** `extract` opt-in toggle is on **and** not mock and `Ai.generative` | One extra call per remembered non-screen chat turn; not capped separately (counts against global single job and UsageBudget); no call if screen attached | `user + "\n" + answer` clipped to **4,500 chars**, JSON response format | **550** |
| `MuseOverlay.polishDiary` → `Ai.run` (`MuseOverlay.java:430-445`) | `chat` / `memory` (explicit purpose) | Once per day after writing yesterday's diary (`lifeTick`/diary write, `MuseOverlay.java:410-411`); allowed when `mode=local` or (`cloud`/`auto` + `shareContext` + not offline); requires `callBudget.allow` and no observationJob | Max 1/day; also consumes a CallBudget slot (`callBudget.started/finished`) | `Diary.rewritePrompt(entry.body)` = instruction + device diary body | **550** |
| `PhoneTools.suggest` → `Ai.run` (`PhoneTools.java:29-49`) | `selectTool` / `chat` (derived) | Only when user asks to press a named button and no exact match; `maySuggest`: DeepSeek Flash cloud + not offline + `shareContext` + `tools` + `observe`; `Ai.online` rechecks selecting gates | On-demand only, one proposal per request; captured snapshot revalidated before pressing | System selection instruction; payload `request` (user phrase) + candidate button `labels` (≤16 labels, each safe/≤36 chars, `ScreenAccess.buttonLabels`); tool schema `propose_button` JSON | **100** (`DeepSeekProtocol.java:52`) |

`ApiUsage.purpose` derivation (`ApiUsage.java:44-51`): explicit purpose wins; `observe`/`think` → `screen` if an
image was actually sent else `spontaneous`; `memory`/`reflect` → `memory`; default `chat`. `ApiUsage.PURPOSES` are
`spontaneous`, `chat`, `screen`, `memory`.

**DeepSeek-specific payload rules (`Ai.java`):**
- Model: `deepseek-flash` whenever provider is DeepSeek and the route is not local (`Ai.java:119,129`); the v3 config's
  `model_deep = deepseek-v4-pro` is not used because `use_deep_for_reflection=false` and think uses `model_fast`.
- Thinking on DeepSeek: disabled by default; `DeepSeekProtocol.deliberate(task,user)` enables thinking when a
  `chat` user message matches phrases like じっくり考え/深く考え/詳しく推理/厳密に証明/論理的に検証/段階的に分析
  (`DeepSeekProtocol.java:12-14,26-36`); in that case `DeepSeekProtocol.request` sets `max_tokens=4096`, but
  `Ai.java:186-187` then overrides `max_tokens` back to `PersonalityPromptAssembler.maxTokens(..., "chat")` (=270) for
  non-autonomy deepseek chat! This is a **code-level cap observation**: the deliberate-thinking flag still sends
  `thinking: {"type":"enabled"}` but `max_tokens` is overridden to 270 for labPrompts chat. Worth re-checking in a
  future cost/quality pass (not changed by this audit).
- Response caps: non-stream response read capped 65,536 chars; stream capped 16,000 chars (`Ai.java:254,272`);
  redirects disabled; connect 10 s / read 20 s or 40 s for deliberate; outer 45 s watchdog (`Ai.java:38-59,225-228`).
- Image: only sent when `image` non-empty after `(localMode ? localVision : cloudImage)` selection (`Ai.java:142`);
  `cloudImage` requires not offline + `shareContext` + (`deepseekImages` for DeepSeek or `cloudVision` otherwise)
  (`Ai.java:88-91`); prompt payload includes `data:image/jpeg;base64,...`; reservation adds 1,024 input tokens when
  image present (`Ai.java:218`).
- Share gating: `shareContext` off blocks observe/think and blocks screen/image payload; `user_input` (chat message) is
  always sent when the user chats in a cloud mode; context/screen included only when `share` (`Ai.java:127-147`).

## 3. Price table, currency, and budget mechanics (code)

- **Stored DeepSeek Flash price** (`ApiUsage.java:56-76`, comment says checked 2026-12-16; provisional, not fetched at
  runtime): cache-hit **$0.006 / 1M**, cache-miss **$0.30 / 1M**, output **$1.20 / 1M** at peak; off-peak is **half**
  (hit $0.003, miss $0.15, output $0.60). Peak = **01:00–04:00 and 06:00–10:00 UTC Mon–Fri**; weekends and other hours
  off-peak; Chinese holidays not known on device (priced at peak = overestimate, never underestimate). Only
  `deepseek-flash` is requested by the app; unknown models fall back to the higher peak table (`ApiUsage.java:73-77`).
- **JPY conversion** = **150 JPY/USD** provisional (`ApiUsage.JPY_PER_USD`, line 27), stored per row so later rate
  changes do not rewrite past estimates.
- **Reservation (`UsageBudget.reserve`, `UsageBudget.java:86-110`)**: input token estimate = UTF-8 bytes of
  `system+payload` + 512 + (image ? 1,024 : 0) (`Ai.java:218`); output token estimate = request `max_tokens`
  (`body.getInt("max_tokens")`); cost = input×0.30 + output×1.20 micro-dollars (peak miss + peak output). No cache
  discount in the reservation (conservative). Default limits: `dailyBudgetCents=100` → **$1/day (~¥150)**, and
  `monthlyBudgetCents=1000` → **$10/month (~¥1,500)**; user-editable in the DeepSeek dialog in **US cents** ("米セント",
  `MainActivity.java:1115-1117,1144-1145`). A failed reservation throws "DeepSeek の日額または月額上限です" before any
  network connection (`Ai.java:219-221`), leaving device/local behavior. Budget is conservative and can reject
  earlier than a real invoice would (input bytes over-count tokens; output reserved at max_tokens).
- **Settlement (`UsageBudget.settle`, `UsageBudget.java:31-54`)**: `sent=false` or 4xx rejection refunds the
  reservation (4xx recorded as `REJECTED` with cost 0); if provider usage reported, `reportedTokens` reads
  `prompt_tokens`, `completion_tokens`, `prompt_cache_hit_tokens` (`UsageBudget.java:59-72`) and `peakMicros` computes
  miss×0.30 + hit×0.006 + output×1.20; if usage is not reported (network error/5xx/cancel/stream without usage chunk)
  the reservation stays held and a row is recorded as `UNREPORTED` with **null cost (unknown, never zero)**. Actual
  `ApiUsage` rows (`ApiUsage.call`, lines 95-108) price each row at peak/off-peak by attempt timestamp and store the
  price id + JPY rate; `ApiUsage.costMicros` prices missing cache split as all misses (overestimate).
- **Usage tab** (`MainActivity.apiUsage`/`renderUsage`, `MainActivity.java:1651+`; `ApiUsage.detail/summarize`):
  read-only per-month aggregates; measured fields = provider-reported token counts/cache-hit tokens/call counts/
  rejected/unreported/imageCalls (purpose SCREEN count, not a per-call image flag — documented limitation);
  estimated fields = yen cost, month projection, per-purpose split. `api_usage` retains 13 months; `Store.clearAll()`
  deletes it with all other data. `UsageBudget.summary()` (preference dialog) intentionally uses peak-price
  estimates for reported tokens and is labeled "概算".
- **Only DeepSeek is logged per call**: OpenAI/Gemini/local endpoint calls are not written to `api_usage`; the app's
  product UI is built around DeepSeek Flash (`provider=deepseek`). This audit therefore prices DeepSeek Flash only.

## 4. Cost-lever audit (code + available evidence)

| Lever | Current behavior (evidence) | Assessment / recommendation |
| --- | --- | --- |
| Duplicate screen sends | `ScreenAccess.capture` throttles 1100 ms and rejects in-flight (`ScreenAccess.java:369-386`); `MuseOverlay.schedule` debounces by 1–3.5 s with leading-edge option (`1641-1691`); v3 `ApiCostGate` returns LOCAL_ONLY for duplicate image, same caption, known event (10-min window), clear nonverbal, simple change (`ApiCostGate.java:55-81`); legacy `sameScreen` skips AI for 10 min (`MuseOverlay.java:2333-2341`); v3 drops frames while busy (`AutonomyHost.observe`). | Good structural control; no duplicate-send defect found. `ApiCostGate` local decisions avoided ~96–98% of proxy frames in Phase 9 virtual runs (10/19/37 asks vs 590/1181/2363 local over 30/60/120 min). Real reduction unmeasured (0 paid calls). |
| Repeated memory sends | Think sends memory note (up to 4 recalls, 450-char clip) + timeline note (6 lines ×120-char clips) on every call; legacy observe sends up to 6 memories + timeline/scene history. No cross-call prompt cache of memory blocks; `EventTimeline.promptContext` dedupes overlapping text and drops low-confidence audio tags (`EventTimeline.java:164-194`); `CompanionMemory` dedupes/tombstones local index. | Bounded and modest, but repeated identical blocks are re-billed as input tokens on each call. Options: dedupe repeated memory/timeline sentences across consecutive calls or cap to changed items; measure with real `api_usage` first and keep recall quality tests; do not drop user-stated memory without evaluation. |
| Prompt cache | `PersonalityPromptAssembler` fixes `base_persona` at byte 0 so provider prefix cache can hit; `Ai` think uses `thinkSystem(..., "")` (always co_viewing module, independent of activity) + schema → stable prefix; chat uses `chatSystem` + notices → a different prefix; DeepSeek automatic prefix caching is assumed (no explicit cache API); `UsageBudget.reportedTokens` captures `prompt_cache_hit_tokens` into `hit` and prices hit at 0.006 vs miss 0.30/M. Mock eval cache hit 0.8214 (not real provider). | Keep base persona byte-stable; avoid per-user/time-varying text before the mode module (current design keeps time/mood in user payload, good). Real hit rate/cost effect is **unmeasured**; run approved Phase 12 API eval protocol and read `hit` columns before claiming savings. Switching between chat and think prefixes loses cross-mode cache. |
| Context compression | Local caps only: recent chat 6×500 chars (`ContextData.java:8-18`); related memories 4–6 rows ×450 chars; diary previews 160 chars ×≤2–3; timeline 6/8 lines ×120-char text; relation summary 4 preferences etc.; `AutonomyState` retention gates screen text by `narrativeMemory` and chat by `history`; `WorldModelSession` cap 600 events; no LLM summarization call. `cognitive-context-compiler` research was not adopted (30% input-reduction target missed; comparison-only; proxy cost at 1024 was 47.16% higher than A). | Current caps are lightweight and quality-preserving. Further LLM compression would itself add API calls/cost and risk memory loss; not recommended without real-bill evidence. |
| Calls without speech / unnecessary calls | v3 think gated by `ApiCostGate` + `CallBudget` + `cloudAllowed`; periodic opportunity after 5 locals & ≥60 s prevents total silence; `CallBudget.quiet` remembers silent fingerprints 10 min (`CallBudget.java:74-85`); legacy uses `CompanionPolicy.dispatchGate` quiet/frequency; offline/device/no consent never call; auto mode observe is local (`Ai.java:116-117`); no paid calls in tests. `ApiCostGate.savedTokens` is only an estimate (caption/2 + 220 input, 260/420 output per skipped frame), **not invoice savings**; a think call can still return silent (foreground cost of potential silence). | Reasonable; if real bills need reduction, tune periodic ask interval/known-event window only after measuring speech-yield per call via `api_usage` + decision trace. Keep the anti-silence periodic ask to avoid quality collapse. |
| Long-term-memory retrieval | Local only: default search legacy `Store.related` + `MemoryArchive`; episodic search opt-in (`memorySearchMode=episodic/shadow`) runs in `CompanionMemory` worker with 250 ms fallback; recall limits 4–6 rows; no API call per query. Chat `extract` is a separate paid call only when `remember && frame==null && extract` opt-in and generative; diary polish 1/day conditional. | No unnecessary memory-search API calls. Watch `extract` (opt-in) because it adds a second call per remembered text-only chat turn: central estimate ~¥0.162/turn (see §6), potentially +¥29/¥88/¥175 per month at 6 turns/h for 1/3/6 h daily. Keep opt-in and measure value. |
| Image resolution/count | One image max per request; `ScreenAccess` downscales max edge to 1280 px and compresses JPEG quality 72 (`ScreenAccess.java:405-441,687-689`); cloud image requires `shareContext` + `deepseekImages`/`cloudVision` + `observeVision`; legacy direct visual recapture ≥30 s, other visual 45–120 s; reservation adds 1,024 input tokens per image (`Ai.java:218`); actual image tokenizer cost not measured. | Keep images off by default (they are opt-in). If enabled, cost rises by at least the 1,024-token reservation allowance per call (table in §6: +~37% on central 2,000-input think call); measure provider `prompt_tokens` with images before enabling broadly; avoid raising resolution without evidence. |
| Output-token cap | Explicit caps: `think` 420, `reflect` 768, `observe`/`memory`/diary 550, `selectTool` 100, chat 270 (chat module `max_tokens`), non-DeepSeek/Gemini `maxOutputTokens` 550 non-stream/1200 stream or 1200/550 in Gemini (`Ai.java:180,185-187`; `DeepSeekProtocol.java:36,52`). Note deliberate-thinking chat phrase sets `thinking=enabled` in `DeepSeekProtocol.request` but DeepSeek labPrompts chat then overrides `max_tokens` to 270 (`Ai.java:186-187`) — verify expected behavior in a future quality/cost test. | Caps already limit worst-case output; do **not** cut them further without quality evaluation (short replies are product behavior; truncation would hurt). Fix/verify deliberate-thinking override consistent with intended behavior. |
| Local-rule substitution | `ApiCostGate` local decisions; `ReflectionTiming`/`WorldModelSession` deliberates on-device with templates; `sayFromMemory`/`NarrativeMemory` resume lines and `LifeSupport`/PersonalityLayer run on device; `mode=auto` observe + short text chat (<100 chars, no image) local; `offline` forces local (`Rules.endpoint` blocks non-local); default `mode=device` has no generative API (`Ai.DEFAULT_MODE`, `Ai.generative`). | Good: preserves zero-cost default and device-only behavior. Do not remove local-gate periodic ask or memory recall to chase cost; real bill reduction beyond 0 (default) needs opt-in measurement. |
| Model choice / call frequency | App requests `deepseek-flash` only; `model_fast` used for think/reflect (`use_deep_for_reflection=false`); `deepseek-v4-pro` not requested; user chat is not answered by v3 (prevents double replies/cost); automatic call cap 40/h default (user-set up to 600; `CallBudget.limit`); daily $1 / monthly $10 default caps; `Ai` one in-flight call; model/provider/key only from settings. | Sensible. Real usage/cost should be measured under approved Phase 12 API eval protocol with per-purpose logs; revisit only if real calls show high silent-call ratio or cache misses. |

## 5. Cost-observability & control gaps (non-blocking)

1. **No real API logs exist yet.** All usage is code-modeled or mock/loopback; actual provider tokenization (Japanese,
   images, reasoning/thinking), cache hit rate, and DeepSeek peak/off-peak behavior are unverified. The app already logs
   what is needed (`api_usage` rows: purpose, model, outcome, input/output/hit tokens, cost estimate, price id, rate);
   run the Phase 12 `DeepSeekApiEvaluationPhase12Test` approval path and inspect `ApiUsage.detail` before making cuts.
2. **Reservation conservatism:** input estimate uses UTF-8 bytes + 512 (over-counts Japanese relative to tokens) and
   output uses full `max_tokens`; budgets ($1/day/$10/month) can block before actual spend reaches the cap. This is
   safe for cost control, but users may see "利用上限" while the provider bill is lower; document/measure.
3. **Deliberate-thinking override (code observation):** `DeepSeekProtocol.deliberate` enables thinking with
   `max_tokens=4096`, then DeepSeek labPrompts chat overrides to 270. Verify intended output length/quality and whether
   thinking tokens are billed within completion tokens (unmeasured here).
4. **`ApiUsage.detail.imageCalls`** is a purpose=SCREEN count, not a per-call image flag (schema has no image column);
   image cost estimation relies on the 1,024-token reservation allowance, not measured image tokens.
5. **Only DeepSeek is logged**: other providers (OpenAI/Gemini/local) do not write `api_usage`; acceptable for the
   current DeepSeek-oriented UI, but note if other providers are enabled later.
6. **No real-time speech-yield metric**: `ApiCostGate` counts ask/local and `savedTokens` estimate, not whether an
   automatic call produced a spoken/visible reaction vs silence. Add a numeric-only outcome counter if optimizing calls.

## 6. Monthly cost estimates for 1h / 3h / 6h daily use

### 6.1 Assumptions (all estimates, not invoices)

- DeepSeek Flash product price table: peak cache-hit **$0.006/M**, cache-miss **$0.30/M**, output **$1.20/M**;
  off-peak half; **150 JPY/USD** (`ApiUsage.java:27,56-77`). All tables assume **peak** unless stated; off-peak halves
  the USD/JPY amounts. Exchange rate and prices are provisional app constants, not live quotes.
- Month = **30 days**. Daily use = **1 h, 3 h, or 6 h** of active co-viewing/use, scaled linearly per hour.
- **Automatic v3 think calls** (`think`): central **20 calls per active hour** from the Phase 9 virtual-time proxy
  (10/19/37 asks in 30/60/120 min, ≈18.5–20/h; proxy with offline count model, not real API); default hourly cap is
  40 calls/h; a low/high input sensitivity is shown because the full prompt size (system + canonical context + up to 4
  memory recalls + timeline) is not measured with a real tokenizer. Images **off** in the main table (one 1,024-token
  image reservation add-on shown in §6.3). Output central 200 tokens, with the hard cap 420 shown separately.
- **Manual chat** (`chat`, DeepSeek cloud, text-only): central **6 turns per active hour** (one every 10 min — an
  assumption; scale linearly). Per-turn input 1,226 tokens / output 61.2 tokens come from the Phase 12 **mock loopback**
  10-turn average (12,260 input, 612 output over 10 turns) — a harness token-count scenario, not a real provider
  measurement. No-cache is the central price; a mock-cache row is shown but real cache is unmeasured; a
  12,000-input-token "max context" sensitivity is shown.
- **Memory extraction (`extract`)** is **off unless the user opts in and `remember` is on** and no screen frame is
  attached; when on it adds one call per text-only chat turn (central 3,000 input / 150 output; cap scenario 4,500
  input / 550 output).
- **Diary polish** at most once/day (assumed 1,500 input / 150 output); **reflect** assumed 4 calls/day (1,500 input /
  300 output) as a small sensitivity row; neither is a measured call count in production.
- Chat/image/reflect/diary assumptions are illustrative; use the per-turn/per-call costs to rescale for actual usage.

### 6.2 Table 1 — Automatic v3 `think` only (20 calls/h central; 600 / 1,800 / 3,600 calls per month at 1/3/6 h/day)

| Scenario (peak price unless noted) | Input / output tokens per call | Cost per call (USD / JPY) | 1 h/day monthly | 3 h/day monthly | 6 h/day monthly |
| --- | --- | --- | --- | --- | --- |
| Low sensitivity | 1,200 / 100 | $0.00048 / ¥0.072 | $0.288 / **¥43** | $0.864 / **¥130** | $1.728 / **¥259** |
| **Central (no cache)** | **2,000 / 200** | **$0.00084 / ¥0.126** | **$0.504 / ¥76** | **$1.512 / ¥227** | **$3.024 / ¥454** |
| Central at output cap 420 | 2,000 / 420 | $0.001104 / ¥0.166 | $0.662 / ¥99 | $1.987 / ¥298 | $3.974 / ¥596 |
| High sensitivity | 3,500 / 420 | $0.001554 / ¥0.233 | $0.932 / ¥140 | $2.797 / ¥420 | $5.594 / ¥839 |
| Central, assumed 50% cache hit (not measured) | 2,000 / 200 (1,000 hit) | $0.000546 / ¥0.082 | $0.328 / ¥49 | $0.983 / ¥147 | $1.966 / ¥295 |
| Central, off-peak (half price) | 2,000 / 200 | $0.00042 / ¥0.063 | $0.252 / ¥38 | $0.756 / ¥113 | $1.512 / ¥227 |
| Rate-cap bound: 40 calls/h central | 2,000 / 200 | $0.00084 / ¥0.126 | $1.008 / ¥151 | $3.024 / ¥454 | $6.048 / ¥907 |

Notes: default daily budget $1 (¥150) and monthly budget $10 (¥1,500) are enforced before each call; the central and
high 6 h/day estimates stay under the default $10/month cap (high 6 h ≈ $5.59), but cap-40 plus heavy input or images
can reach/exceed it earlier (budget rejections then fall back to local). All rows are **estimates**.

### 6.3 Table 2 — Manual chat, optional extraction, combined scenario, and image sensitivity (estimates)

| Scenario | Tokens per call/turn | Cost per unit (peak, USD / JPY) | 1 h/day monthly | 3 h/day monthly | 6 h/day monthly |
| --- | --- | --- | --- | --- | --- |
| Chat, 6 turns/h, no cache | 1,226 in / 61.2 out | $0.000441 / ¥0.066 | $0.079 / **¥12** | $0.238 / **¥36** | $0.477 / **¥72** |
| Chat, mock-cache 82.14% (harness number, not real) | 1,226 in (hit 1,007) / 61.2 out | $0.000145 / ¥0.022 | $0.026 / ¥4 | $0.078 / ¥12 | $0.157 / ¥24 |
| Chat worst context sensitivity | 12,000 in / 61.2 out | $0.003673 / ¥0.551 | $0.661 / ¥99 | $1.984 / ¥298 | $3.967 / ¥595 |
| Memory `extract` add-on (if opt-in), central | 3,000 in / 150 out | $0.00108 / ¥0.162 | $0.194 / ¥29 | $0.583 / ¥88 | $1.166 / ¥175 |
| Memory `extract` add-on, cap scenario | 4,500 in / 550 out | $0.00201 / ¥0.302 | $0.362 / ¥54 | $1.085 / ¥163 | $2.171 / ¥326 |
| **Combined central** (auto central 20/h + chat no-cache 6/h + extract central 6/h + diary 1/day ¥2.8 + reflect 4/day ¥14.6) | — | — | $0.894 / **¥134** | $2.450 / **¥367** | $4.783 / **¥718** |
| Combined central without `extract` | — | — | $0.700 / **¥105** | $1.866 / **¥280** | $3.617 / **¥543** |
| Auto think with image on every call (reservation +1,024 input tokens) | 3,024 in / 200 out | $0.001147 / ¥0.172 | $0.688 / ¥103 | $2.065 / ¥310 | $4.130 / ¥620 |

- Daily/monthly default budget caps in JPY at the provisional 150/USD rate: **$1/day = ¥150**, **$10/month = ¥1,500**
  (user-editable in US cents, `0` stops cloud calls). The combined central 6 h/day month (~¥718 = $4.78) is below the
  default $10/month cap; the combined estimate is a scenario, not a prediction of actual usage.
- **Image calls**: the +1,024-token row is only the product's reservation allowance; actual DeepSeek image tokenization
  can differ and is unmeasured. Images require explicit `deepseekImages`/`cloudVision` + `observeVision` + `shareContext`
  consent and are off by default.
- **Off-peak** (all hours outside 01:00–04:00 and 06:00–10:00 UTC Mon–Fri) halves the peak amounts in both tables (for
  example, combined central 6 h/day ≈ ¥359 off-peak).
- **Zero-cost default**: `mode=device` (first-run default) and `offline` make no paid API calls; mock mode uses local
  canned replies. All non-cloud configurations are **$0** by construction.

## 7. Quality-preserving recommendations

1. **Measure before cutting.** Run the Phase 12 `DeepSeekApiEvaluationPhase12Test` approval path with a small cap
   (explicit user approval + key; default protocol cap $0.25) and export `api_usage` rows to get real input/output/cache
   hits/cost per purpose. All current monthly figures are estimates.
2. **Keep speech/memory quality guards.** Do not lower `think` 420, chat 270, reflect 768, observe/memory 550 caps,
   memory recall counts (4–6), timeline context, or the periodic ask rule without a quality eval; those directly shape
   replies, recall and anti-silence behavior. No "quality-ignoring" cuts are recommended.
3. **Low-risk cost wins already present:** keep `base_persona` prefix stable (prompt-cache friendly), keep v3 think on
   `deepseek-flash` (`use_deep_for_reflection=false`), keep single in-flight AI job, keep local gates (`ApiCostGate`,
   `CallBudget`, `CompanionPolicy`, offline/device mode), keep images opt-in and downscaled (1280 px / JPEG 72).
4. **Verify two code details:** (a) deliberate-thinking chat sets `thinking=enabled` in `DeepSeekProtocol` but DeepSeek
   labPrompts overrides `max_tokens` to 270 — align with intended thinking budget/quality before production; (b) consider
   adding a numeric "spoken vs silent after automatic call" counter to assess whether any gate threshold can be tuned
   using real evidence rather than `savedTokens` estimates.
5. **Prompt/cache hygiene:** if real hit rate is low, keep time/mood/feedback out of the system prefix (already in user
   payload) and avoid switching modules inside the same prefix; do not insert per-call changing text at the top of the
   system message.

## 8. Limitations

- No paid API calls were made; no real `api_usage` rows exist. Mock/loopback token counts (Phase 12) are not provider
  measurements; proxy figures (Phase 9 virtual-time, context compiler UTF-8 units, cognitive-lab character counts,
  Stage 4/8 estimates) are not comparable to each other or to invoices.
- Price table and JPY rate are product constants documented as checked 2026-12-16/provisional; real DeepSeek prices,
  peak/off-peak hours, tokenization, image token accounting, cache behavior and taxes can differ. Monthly tables are
  linear scenarios under explicit assumptions in §6.1.
- `ApiUsage` logging covers DeepSeek only; non-DeepSeek providers/local endpoints are outside the app's cost ledger.
