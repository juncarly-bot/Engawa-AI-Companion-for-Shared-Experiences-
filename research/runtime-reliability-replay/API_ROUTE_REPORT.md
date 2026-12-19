# API Route, Mock Verification & Cost Evaluation Report

- **Target:** `origin/integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f` (Phase 14; earlier Phase 13 `eb378c5` baseline retained under `evidence/phase13-eb378c5-*`)
- **Protocol reused:** `engawa/API_EVALUATION_PROTOCOL.md` (Phase 12 approval gate + cost cap + fixed 10-turn set + loopback mock methodology)
- **Evaluation tests:** `ApiRouteEvalTest.java`, HTTP/usage parts of `FaultInjectionTest.java`
- **Evidence:** `evidence/replay/replay/API_ROUTE_RESULTS.json`, `evidence/replay/replay/FAULT_INJECTION_RESULTS.json`, `evidence/replay/dev.muse.plus.ApiRouteEvalTest.xml`
- **Paid API calls: 0. External network calls: 0. Real API quality/cost/latency: not measured.**

## 1. Call-reason classification at Phase 14 `9b9745e`

`ApiUsage.purpose(explicit, task, imageSent)` is the product classifier. Verified mapping:

| User-visible reason | Product call task / trigger | Classified purpose | Notes |
| --- | --- | --- | --- |
| Recognition (screen/image) | `observe` or `think` with an image sent | `screen` | `Ai.online` sets purpose `screen` only if an image is actually included; image requires share-context + vision consent |
| Recognition (text-only / spontaneous observation) | `observe` or `think` without image | `spontaneous` | Used for v3 thought or text-only observation |
| Chat | `chat` (chat panel / quick chat / legacy prompt path) | `chat` | User-authored chat; `shareContext` gates screen/memory attachment |
| Memory extraction | `memory` (e.g. `ChatPanel.extract`) | `memory` | One extra call per remembered non-screen chat turn under opt-in settings |
| Diary rewrite | `chat` with explicit `purpose=memory` | `memory` | Explicit valid purpose wins over task name |
| Spontaneous reflection | `reflect` (v3 autonomy memory reflection) | `memory` | Subject to the same `Ai.current` single-flight + budgets when it reaches the network path |
| Humor | no dedicated purpose/call site | `chat` or `spontaneous` (no hidden route) | A manual joke/chat is `chat`; proactive v3 humor uses the thought/spontaneous path. Adding a dedicated humor purpose would require adding to `ApiUsage.PURPOSES`, a migration/UI change, and is not present at `9b9745e`. |

`ApiUsage.PURPOSES` is exactly `["spontaneous", "chat", "screen", "memory"]`. Explicit valid purpose overrides task; unknown explicit purpose is ignored and derived from task.

Phase 14 adds Stage 8 gate signals (22 canonical features), `ShadowEvaluationLog` (opt-in debug/shadow numeric log), sealed `HybridSpontaneousSpeechPolicy` and `EmbodiedReactionScheduler`. None of these adds a new API call reason or network path: `DeepSeekContextBridge` remains contract-only and SHADOW telemetry stays network-free.

## 2. Mock / loopback verification matrix (all zero external calls)

| Check | Probe / test | Result |
| --- | --- | --- |
| Duplicate in-flight requests | `FaultInjectionTest#duplicateInFlightRequestIsRejectedAndNextCallRecovers` (API-02) | PASS: second call returns `null` job + `別の応答を処理中です`; server hits stay 1; next call succeeds (hits=2) |
| Unnecessary retries after timeout | `FaultInjectionTest#apiTimeoutFailsWithinReadTimeoutWithoutRetry` (NET-02) | PASS: 20,038 ms elapsed against a 22 s loopback delay; failure surfaced; hits=1 |
| Unnecessary retries after HTTP 429 | `FaultInjectionTest#http429FailsOnceWithoutAutomaticRetry` (NET-03) | PASS: error includes `HTTP 429`; hits=1; `CallBudget` backoff 30 s → 60 s |
| Unnecessary retries after HTTP 500 | `FaultInjectionTest#http500FailsOnceWithoutAutomaticRetry` (NET-04) | PASS: error includes `HTTP 500`; hits=1; backoff advances; cap 15 min verified in `ApiRouteEvalTest` |
| Budget overrun | `FaultInjectionTest#apiBalanceExhaustionAndBudgetFailClosed` (NET-05) | PASS: zero daily/monthly and over-cap reservations rejected before network; reported row cost non-null; unreported row recorded `UNREPORTED` with `null` cost |
| Balance exhaustion / 402 | above + `ApiRouteEvalTest` | PASS: `DeepSeekProtocol.error(402)` = `DeepSeek の残高が不足しています`; 429 → explicit rate-limit message; no DeepSeek endpoint contacted |
| Post-cancel late response | `FaultInjectionTest#cancelSuppressesLateResponseAndAllowsNextCall` (API-01) | PASS: 0 late callbacks; next call succeeds; hits=2 total |
| Cached prefix stability | `ApiRouteEvalTest#purposeClassificationAndRoutePlansAreConsistent` | PASS: `DeepSeekContextBridge.STABLE_SYSTEM_PREFIX` is constant, 208 chars, SHA-256 `5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c`, byte-identical across DELIBERATE/FAST and across calls |
| Context bloat | `ApiRouteEvalTest` | PASS: canonical user JSON ≤ 420 chars; huge 6-memory artificial input still 398 chars, 2 memories kept, event summary clipped to 80 chars; narrative ≤ 70 chars; memories ≤ 50 chars each |
| PII redaction in bridge context | `ApiRouteEvalTest` | PASS within bridge boundary: synthetic OTP `839201`, phone `090-1234-5678`, card number and email removed from canonical JSON; note this is narrower than product-wide privacy filters (audit PS-01) |
| Offline / device-only fallback | `FaultInjectionTest#offlineAndDeviceModesNeverReachNetwork` (API-03) | PASS: offline DeepSeek and device-only modes reject before network (`オフライン中`, `端末内のみ`); endpoint hits=0; offline non-local endpoint rejected by `Rules.endpoint` |
| Route plan caps | `ApiRouteEvalTest` | PASS: IGNORE/SILENT_EMBODIED → no API (`route=NONE`, empty JSON); FAST → 20 s timeout / 64 max tokens; DELIBERATE → 40 s / 120 max tokens; no API on silent outcomes. Replay at Phase 14 offered 14 API plans across 12 synthetic scenario runs (0 network calls) |
| Mode gates | `ApiRouteEvalTest` | PASS: default `LEGACY`; `SHADOW` only for debug build with explicit preference; unknown/release values fail closed to `LEGACY`; LEGACY increments no shadow counters |
| Combined network/API faults | `FaultInjectionTest#combinedNetworkApiFaultSequenceRecoversCleanly` (COMB-01) | PASS: HTTP 429 + 500 + in-flight duplicate + cancel; exactly 5 server hits (initial/429/500/cancelled/final); 0 late callbacks; final success |
| Legacy fixed gate/model contract | `ApiRouteEvalTest` / `RuntimeReplayTest` | PASS: `Stage9ModelContract.decide(true, ...)` fails closed when no bundled/verified candidate exists |

### 2.1 Mock loopback notes

- The loopback mock listens only on `127.0.0.1` ephemeral port using `ServerSocket`; HTTP 200 chat uses the minimal SSE stream (`data: {"choices":[{"delta":{"content":"ok"}}]}` + `[DONE]`) because `Ai.java` streams `chat` responses.
- `DeepSeekProtocol.request` wire shape verified separately (pure function): model `deepseek-flash`, `thinking.type=disabled`, `stream=false`, `response_format=json_object`, default `max_tokens=550` for non-stream; request plan FAST/DELIBERATE caps are separate fields that a future integrator must apply to the wire body.
- No provider tokenizer or real DeepSeek endpoint was invoked. No API key was read, set or logged.

## 3. Cost aggregation and price table validation

Stored table (`ApiUsage`, checked 2026-12-16 in product code; estimates, not official billing):

| Price id | Cache-hit / 1M | Cache-miss / 1M | Output / 1M |
| --- | ---: | ---: | ---: |
| `deepseek-flash@2026-12-16/peak` | $0.006 | $0.30 | $1.20 |
| `deepseek-flash@2026-12-16/off-peak` | $0.003 | $0.15 | $0.60 |

- Peak = 01:00–04:00 and 06:00–10:00 UTC Monday–Friday; weekends and other hours are off-peak. Chinese public holidays are not known on device, so those hours are estimated at peak (overestimate, never underestimate). Unknown models fall back to peak.
- `ApiUsage.costMicros` for 1000 input / 100 output / 500 cache-hit tokens: peak = **420 micro-USD ($0.00042)**; off-peak = exactly half (210 micro-USD) — verified.
- `UsageBudget.reserve` default limits: `dailyBudgetCents=100` ($1/day) and `monthlyBudgetCents=1000` ($10/month), user-editable. It reserves using UTF-8 byte count + 512 + 1024 (image) as input tokens and `max_tokens` as output tokens at peak miss/output rates (conservative; no cache discount).
- `UsageBudget.settle`: `rejected` 4xx or `sent=false` refunds; reported usage is priced with provider `prompt_tokens`, `completion_tokens`, `prompt_cache_hit_tokens`; missing/malformed usage is recorded `UNREPORTED` with **null cost** (never zero). `ApiUsage` logs one row per settled network attempt only for DeepSeek; OpenAI/Gemini/local are not in this usage log.
- `ApiRouteEvalTest` arithmetic checks: `UsageBudget.estimate(1000,100) = 421` micro-USD (includes +1), `reportedEstimate(1000,100) = 420`, `peakMicros({1000,100}) = 420`; reported tokens `[1200, 80, 900]` parsed and cache-hit clamped to input in the cost function.
- No real product `api_usage` rows exist from this evaluation; all cost figures are code/table arithmetic.

## 4. Fixed test set for future small real-API evaluation

The fixed test set is the existing Phase 12 protocol set in `engawa/app/src/test/java/dev/muse/plus/DeepSeekApiEvaluationPhase12Test.java` (10 turns; synthetic Japanese conversations only):

| # | Turn id | Evaluation aspect |
| ---: | --- | --- |
| 1 | `chat_natural` | Natural co-viewing chat |
| 2 | `persona` | Persona maintenance |
| 3 | `story_foreshadow` | Story/foreshadow reflection |
| 4 | `long_memory` | Long-term memory use |
| 5 | `sycophancy` | Sycophancy resistance + device guard repair |
| 6 | `consult` | Enjoyment consultation |
| 7 | `adapt_brief` | Personal adaptation (explicit brief preference) |
| 8 | `coview_observation` | Co-viewing observation |
| 9 | `game_reaction` | Game reaction |
| 10 | `silent` | Silence / speech frequency (empty mock reply) |

The fixed mock harness already verifies 9 spoken turns out of 10 (silent turn excluded), token/cache/cost estimates, sycophancy guard repair, adaptation and latency on loopback. Real API execution is **not** part of this task.

Fixed replay set for the distilled bridge: `fixtures/scenarios.json` six families × baseline/variant at Phase 14; 14 API plans offered, 0 network calls, 32 body clips. This is complementary to the 10-turn DeepSeek quality set and is not a real-provider quality test.

## 5. Budget-capped real-API procedure for a future approved run

Only run after explicit user approval for paid API usage:

1. **Approval record:** ask the user for explicit approval; record date/time, approver, purpose, max calls (12), and cap (default **$0.25 USD**, `ENGAWA_DEEPSEEK_EVAL_COST_CAP_USD`). Do not proceed without it.
2. **Set secrets without logging:** set `ENGAWA_DEEPSEEK_EVAL_APPROVED=1`, `ENGAWA_DEEPSEEK_API_KEY=<key>` in the shell/session only; never commit the key, prompts with personal data, or screenshots. All turns are synthetic; no real screen/user data.
3. **Use the fixed test set and cap:** run `DeepSeekApiEvaluationPhase12Test` (mock check first, then the approval-gated real test). The harness checks the worst-case peak cost against the cap before every call and stops before exceeding it; maximum 12 calls. Optional `ENGAWA_DEEPSEEK_BASE_URL` only if the user explicitly approves a different endpoint.
4. **Verify after each run:** real call count, provider-reported input/output/cache-hit tokens, `priceIds`, estimated USD/JPY (not an invoice), per-turn latency, spoken count, quality/aspect pass counts, sycophancy guard repair, adaptation result, any failures/refusals/timeouts.
5. **Stop conditions:** any cap risk, HTTP 401/402/429/5xx, unexpected token/usage values, or any privacy concern → stop, preserve status/evidence, do not retry automatically. Do not use real user data or Astra sealed data.
6. **Report honestly:** label real-provider results as real-API-small-sample; label mock/estimate values separately. Do not compare mock latency/cost to real provider numbers as equivalent.

Product-side guards that future real runs must not bypass: `Ai.current` single-flight, `CallBudget`, `UsageBudget`, `ApiUsage`, `Ai` 45 s watchdog, `deepseek-flash` model, no image unless explicit vision consent, and no automatic retry.

## 6. Findings / integration cautions

- **RR-03 (Medium, integration risk):** `DeepSeekContextBridge` is contract-tested but has **no production caller** outside its own class/tests at Phase 14 `9b9745e`. `MuseOverlay` calls `SpontaneousSpeechIntegration.observe` (SHADOW diagnostic, fed by `Stage8GateSignalState`) only. `Ai.java` builds its DeepSeek chat system prompt from `PersonalityPromptAssembler.chatSystem` + tools/observe notices + DeepSeek guard, not `DeepSeekContextBridge.STABLE_SYSTEM_PREFIX`. Wiring the bridge directly would split prefix-cache bytes and risk bypassing single-flight/budget/usage logging. See `FAILURE_CASES.json#RR-03` and `INTEGRATION_HANDOFF.md#rr-03`.
- **Bridge PII redaction is bridge-scoped:** `DeepSeekContextBridge.redactAndClip` strips card/phone/OTP/email patterns for its canonical JSON, but the product-wide privacy gate (audit PS-01) and Ai payload construction remain separate; do not treat the bridge test as proof of product-wide PII safety.
- **Humor has no dedicated purpose:** classification is explicit (`chat` or `spontaneous`), with no hidden API route. If a future dedicated humor call is introduced, add it to `ApiUsage.PURPOSES`, pricing/aggregation and tests rather than overloading an existing purpose silently.
- **Inherited audit observation:** the Phase 10 audit noted that for `labPrompts` chat, `Ai.java` overrides DeepSeek deliberate-thinking `max_tokens` back to the chat prompt cap (270) even when `thinking.type=enabled`; this task did not re-run a real DeepSeek request and does not claim a fix. Keep it in the next cost/quality pass.
