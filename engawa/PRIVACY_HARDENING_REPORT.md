# Phase 15 Privacy Hardening Report (PS-01 / PS-05 / PS-06 and related boundaries)

- **Branch:** `fix/phase14-privacy-persistence`
- **Base:** `integration/phase14-unified-companion` @ `9b9745e96f0a9539ba8987e569b0092eb11f888f`
- **Implementation commits:** `2dc02ad` (central sanitizer + persistence/deletion guards + tests), `4112641` (empty-archive wipe fix), `e6c5a8d` (opt-in device kill/restart test); documentation commit follows.
- **Scope:** product-only fixes under `engawa/app/src/main`; the read-only research branches (`research/continuous-independent-audit` @ `505e3eb`, `research/runtime-reliability-replay` @ `23bd0be`, `research/personality-shared-memory-lab` @ `83cbfe0`) were not modified.
- **Constraints observed:** 0 paid API calls, 0 GPU training, 0 personal/Astra sealed data, no new external dependencies, no normal user settings added, `LEGACY` default and `DISTILLED` disabled, `main` and other research branches untouched.

## 1. Summary

The audit's PS-01 claim — `Rules.confidential` was keyword-only and raw structured PII/secrets could be persisted or sent to a cloud API — is fixed with a single central sanitizer, `dev.engawa.policy.PrivacySanitizer`, shared by `Rules`, `DeepSeekContextBridge`, storage/import, diary, prompt context, diagnostics and the external API payload boundary.

| Before (9b9745e) | After |
| --- | --- |
| `Rules.confidential("4111 1111 1111 1111")` → `false` (also email, phone, 12-digit MyNumber-like, bare 6-digit OTP) | all true; full-width variants also detected |
| Automatic `source="ai"` memory with raw email/phone/card persisted (`id > 0`) | rejected (`-1`) before persistence; `source="import"` is redacted for every source label |
| `com.android.dialer`, WhatsApp, Telegram, LINE permitted under wildcard `*` | always denied (PS-05) |
| User/chat/imported context concatenated raw into prompt/API `context_data` | prompt renderers redact and the API payload builder sanitizes screen/context/autonomy/derived-memory input |
| `DeepSeekContextBridge` had a separate narrow regex redactor | delegates to the same central sanitizer; remains unwired from production per RR-03 |

## 2. Central sanitizer (`dev.engawa.policy.PrivacySanitizer`)

Implemented as a pure Java, on-device utility with no Android/network dependency. Findings expose only `(kind, start, end)` — matched secret text is never returned, logged or retained.

### 2.1 Detection rules

| Kind | Rule |
| --- | --- |
| `CARD` | 13–19 digits with optional `space . -` separators; requires a valid network/IIN shape (Visa, Mastercard, Amex, Diners, JCB, Discover/UnionPay) and either Luhn validity or explicit card grouping. Contiguous runs glued directly to letters/digits are not treated as PANs. |
| `PHONE` | Explicit shapes so a following year/score token is never swallowed: `0X…-…-…` / spaced Japanese domestic 3-group formats, `(0X) …-…`, compact 10–11 digit Japanese numbers, and `+` international numbers with up to 15 digits. Dots are not phone separators (decimals are preserved); the second digit of domestic numbers must be non-zero (zero-padded IDs are preserved). |
| `EMAIL` | Standard ASCII email plus full-width characters after NFKC (including full-width `@`). |
| `MY_NUMBER` | 12-digit sequence with optional spaces/hyphens, with negative look-behind/ahead so it cannot fire on a 12-digit window inside a longer number or 4-4-4-4 16-digit value. |
| `OTP` | Contextual 4–8 digit codes near auth keywords (`OTP`, `one-time code`, `verification code`, `auth code`, `security code`, `2FA`, `PIN`, `認証コード`, `確認コード`, `ワンタイム…`, etc.), plus a bare standalone 6–8 digit line (valid `YYYYMMDD` dates are exempt). Generic programming word `code` and ordinary sentence numbers are avoided. |
| `API_KEY` / `BEARER` / `PRIVATE_KEY` | OpenAI/Stripe/AWS/GitHub/Google/Slack/HuggingFace prefixes, JWT triples, `Bearer`/`Basic` tokens, PEM private-key blocks and headers. |
| `SECRET` | Keyword/assignment patterns (`password:`, `api_key =`, Japanese `パスワード：`, card/account keywords, etc.). Existing legacy keywords used by Phase 10 are retained. |

Text is NFKC-normalized per code point with an offset map so full-width digits, hyphens, spaces, letters and `@` are detected, while redaction splices markers back into the original UTF-16 string without restyling unrelated full-width text. Existing redaction markers are protected against re-matching, and `redact()` is idempotent.

### 2.2 False-positive policy (explicitly measured)

The sanitizer leaves ordinary 4–8 digit numbers, years, game scores, episode timestamps, version strings, decimals/fractions and physics/math values untouched. Covered synthetic negatives include `2026`, `4829`, `1234 5678`, `score 123456 points`, `2026-12-20`, `20261220`, `3.141592653589793`, `0.123456789`, `E = mc^2`, `299792458 m/s`, `sqrt(2) = 1.41421356`, `score: 12 - 7`, `第3話 24:00 / 24:00`, `12345678点を獲得した`, `postal code 123-4567`, `spinning top`, `pineapple juice`, `turn:1234567890123456789`, and a 64-hex SHA-256 string.

### 2.3 Measured synthetic results

Vectors live in `engawa/app/src/test/resources/privacy/synthetic_vectors.json` (46 positive vectors across all kinds, 28 negative vectors). `PrivacySanitizerTest#detectionFalsePositiveAndLatencyMetrics` runs detection/false-positive checks and 2,000 timed redaction passes over the 1,597-char mixed corpus, writing `engawa/app/build/phase15/privacy_benchmark.json`.

| Metric | Result |
| --- | --- |
| Positive detection | **46 / 46 = 100%** (all expected kinds matched) |
| Negative false positives | **0 / 28 = 0%** (redaction output byte-identical to input) |
| Processing time (final run, 1,597-char corpus, host JVM) | mean **4.79 ms**, p95 **7.53 ms**, max 54.18 ms (one GC pause; earlier clean runs: mean 3.15–3.78 ms, p95 4.30–4.62 ms, max 8.4–9.7 ms) |
| Short-line behavior | typical chat line is one pass of precompiled regexes + NFKC map; no network/disk I/O |

Host JVM numbers are not device latency measurements; short chat text is far smaller than the benchmark corpus.

## 3. Boundary coverage

| Boundary | Change |
| --- | --- |
| `Rules.confidential` / `Rules.redact` | Delegate to `PrivacySanitizer`. `Rules.permittedPackage` always denies dialer/telephony/contacts and non-SMS IM packages under wildcard (WhatsApp, Telegram, LINE, Messenger, Instagram, Google/Samsung Messages, `com.android.phone`, `telecom`, etc.). Existing system/authenticator/password-manager/financial-class behavior is preserved; finance remains blocked by wildcard but explicitly allow-listable as tested by existing Phase 10 tests. |
| Storage (`Store.write`) | Automatic non-user rows (logs, observations, AI memories, proactive assistant chat) are rejected when `Rules.confidential` is true. `source="import"` rows are redacted before storage. User-authored notes/chat remain as typed (explicit product behavior) and are covered at prompt/API boundaries. Sanitization happens before the 4,000-char cap so truncated secrets cannot slip through. |
| Import (`Store.importMemories`) | Every imported body is redacted regardless of its JSON `source` label (a backup claiming `"user"`/`"ai"` cannot bypass); blank results are skipped. `Store.add` archives the stored/normalized body, never the raw input. |
| Prompt assembly | `ContextData.recentRows/memories/diary`, `CompanionMemory.legacyPrompt/renderForPrompt`, `EventTimeline.promptContext`, `WorldModelSession.promptContext`, `KnowledgeGateway.promptContext` and `Diary.Book.recall` redact before returning prompt text. `ContextData` keeps its row-list helper pure for JVM tests. |
| Diary | `Diary.Book.save` redacts body/items/lines (covers device, model and user edits); `Diary.write` returns the redacted entry; `Diary.rewritePrompt` redacts device text before model rewrite. |
| Memory extraction / observation | `CompanionMemory.observeTurn`/`remember` redact before episodic ingestion; `ChatPanel.extract` redacts conversation content before the extraction request; `AutonomyHost.recordObservationMemory` already rejected confidential text and now benefits from structured detection. |
| External API boundary | New pure `ApiPayload.build` (used by `Ai.online`) redacts `external_screen_data`, `context_data`, observation preferences (`user` field of non-chat tasks), autonomy `think`/`reflect` context and tool-selection request/labels; live chat `user_input` is intentionally not silently rewritten (see residual/spec-change note). DeepSeek image consent/gates, budget/single-flight/usage logic are unchanged. |
| Diagnostics / logs / SHADOW | `DecisionTrace.redact` uses central redaction (email/card/phone/OTP/API keys) while preserving ordinary numbers and the historical 9+ digit mask. Only two benign `Log.w` calls exist; SHADOW log is numeric allowlist only (no text). |
| `DeepSeekContextBridge` | `redactAndClip` delegates to `PrivacySanitizer`; no production wiring (RR-03 contract test asserts absence from `Ai`/`MuseOverlay`). |

## 4. Verification and evidence

- **Product JVM suite:** 623 pre-existing tests preserved and passing; **645 tests / 123 classes / 0 failures / 0 errors / 0 skipped** after adding 22 tests:
  - `dev.engawa.policy.PrivacySanitizerTest` (8 tests: vector metrics, idempotence, full-width, OTP/date exemption, structured IDs, bridge delegation, null/tiny inputs)
  - `dev.muse.plus.Phase15PrivacyIntegrationTest` (5 tests: Rules/packages, DecisionTrace, ContextData, Diary, EventTimeline)
  - `dev.muse.plus.Phase15ApiReliabilityContractTest` (4 tests: payload boundary, prefix determinism, CallBudget, existing API path/bridge-unwired contract)
  - `dev.muse.plus.AppWipeTest` (4 tests: step isolation/data-first/retry)
  - `ShadowEvaluationLogTest.wipedEpochFailsClosedAndOldInstanceNeverAppendsAgain` (+1)
  - Total new JVM tests: 8 + 5 + 4 + 4 + 1 = **22** (623 → 645).
- **Independent audit probes (read-only originals):**
  - Pre-fix `9b9745e`: stock `AuditPrivacyProbeTest` **4/4 pass** (assertions document the defects, including raw PII persistence and wildcard-allowed dialer/IM).
  - Post-fix `4112641`: stock probes **4/4 fail** as expected because the old residual behavior no longer exists.
  - Adapted throw-away copy asserting desired behavior: **12/12 pass** (`probe_rulesConfidentialDetectsStructuredPiiAndWildcardBlocksDialerOrMessaging`, `probe_rawPiiBlockedForAutomaticSources…`, delete-all kill/restart, work-delete kill/restart, DB-write-failure fail-closed, startup recovery + erase-failure failure reporting, double delete/startup reconciliation, stale narrative save + screen-off receiver, `prepareForWipe`, narrative consent withdrawal, overlay consent withdrawal, store import sanitization).
- **Runtime reliability adapted suite:** 28/28 tests, 25/25 fault probes PASS (see `PERSISTENCE_RECOVERY_REPORT.md`), including API route/loopback checks; no external network calls.

## 5. Residual risks and larger spec changes (not silently changed)

1. **Current chat `user_input`:** `ApiPayload.build` leaves the live chat message as typed so the user's current message is not silently altered; historical screen/context/autonomy fields are redacted. The audit recommended a UI warning/confirmation for current input containing secrets — this is a UI/spec change tracked separately (not added as a new setting).
2. **User-authored storage:** user memory notes/chat remain stored as typed by design; they are redacted at every prompt/API boundary. If product wants storage-time redaction for user notes too, that changes editing/backup semantics and needs a separate decision.
3. **Phone coverage:** explicit Japanese domestic shapes and `+` international numbers are covered; foreign local-format numbers without `+` (e.g. `415-555-2671`) and dot-separated phone numbers are not detected to protect decimals/scores. Add per-locale formats only with a spec/vector update.
4. **Generic words:** bare `code 123456` without an auth keyword is not treated as OTP; standalone 6–8 digit lines (non-`YYYYMMDD`) are. Over-removal of ordinary numbers was prioritized per task constraints.
5. **Non-text payloads:** images and audio are governed by existing consent/gates; the sanitizer does not OCR/redact images client-side before an explicitly consented image upload.
6. **Export:** explicit user JSON export (`Store.exportMemories`) exports stored rows as-is for user backup; imported backups are always redacted. Redacting exports would be a separate product decision.
7. **Device coverage:** synthetic JVM/Robolectric coverage only for sanitizer latency; no physical Motorola edge 40 measurement and no real API capture (0 paid calls). Dedicated-emulator verification covered process-kill/restart deletion and existing Phase 14 device checks, not all locale/device vendor variants.

## 6. Files

- New: `engawa/app/src/main/java/dev/engawa/policy/PrivacySanitizer.java`, `engawa/app/src/main/java/dev/muse/plus/ApiPayload.java`
- Modified: `Rules.java`, `DeepSeekContextBridge.java`, `DecisionTrace.java`, `Store.java`, `CompanionMemory.java`, `ContextData.java`, `Diary.java`, `EventTimeline.java`, `WorldModelSession.java`, `KnowledgeGateway.java`, `Ai.java`, `ChatPanel.java`, `MuseOverlay.java`, `MainActivity.java`, `Mood.java`, `ShadowEvaluationLog.java`
- Tests/fixtures: `engawa/app/src/test/java/dev/engawa/policy/PrivacySanitizerTest.java`, `engawa/app/src/test/java/dev/muse/plus/Phase15PrivacyIntegrationTest.java`, `engawa/app/src/test/java/dev/muse/plus/Phase15ApiReliabilityContractTest.java`, `engawa/app/src/test/java/dev/muse/plus/AppWipeTest.java`, `engawa/app/src/test/resources/privacy/synthetic_vectors.json`, `ShadowEvaluationLogTest.java`
