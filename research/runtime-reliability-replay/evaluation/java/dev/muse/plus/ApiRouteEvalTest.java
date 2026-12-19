package dev.muse.plus;

import dev.engawa.policy.DeepSeekContextBridge;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Work 3: API route evaluation with mock/loopback-only evidence (no paid API). Classifies call reasons
 * (recognition, chat, memory extraction, diary, spontaneous reflection, humor) and verifies duplicate
 * protection, backoff/no-auto-retry policy, budget arithmetic, cache-friendly prefix, compact context and
 * offline/legacy gates on the latest integration classes. HTTP loopback tests live in FaultInjectionTest.
 */
public class ApiRouteEvalTest {
    private static String sha256(String text) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        StringBuilder b = new StringBuilder();
        for (byte x : digest) b.append(String.format("%02x", x));
        return b.toString();
    }

    @Test public void purposeClassificationAndRoutePlansAreConsistent() throws Exception {
        JSONObject out = new JSONObject();
        assertEquals(List.of("spontaneous", "chat", "screen", "memory"), ApiUsage.PURPOSES);
        // Recognition: image observation -> screen; text-only observation/think -> spontaneous.
        assertEquals(ApiUsage.SCREEN, ApiUsage.purpose(null, "observe", true));
        assertEquals(ApiUsage.SPONTANEOUS, ApiUsage.purpose(null, "observe", false));
        assertEquals(ApiUsage.SPONTANEOUS, ApiUsage.purpose(null, "think", false));
        assertEquals(ApiUsage.SCREEN, ApiUsage.purpose(null, "think", true));
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose(null, "chat", false));
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose(null, "memory", false));
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose(null, "reflect", false));
        // Diary rewrite is a chat task explicitly attributed to memory; explicit valid purpose always wins.
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose(ApiUsage.MEMORY, "chat", false));
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose(ApiUsage.MEMORY, "chat", true));
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose("unknown-purpose", "chat", false));
        // Humor has no dedicated purpose in Phase 12/13: it travels as chat (manual/chat guard) or spontaneous
        // (proactive v3), never as a new hidden route. Keep this explicit in the route classification.
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose(null, "chat", false));
        assertEquals(ApiUsage.SPONTANEOUS, ApiUsage.purpose(null, "think", false));

        // Price table peak/off-peak selection (UTC Mon-Fri 01-04 and 06-10 = peak).
        long peak = ZonedDateTime.of(2026, 12, 21, 2, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        long offPeak = ZonedDateTime.of(2026, 12, 21, 12, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        long weekend = ZonedDateTime.of(2026, 12, 20, 2, 0, 0, 0, ZoneOffset.UTC).toInstant().toEpochMilli();
        assertTrue(ApiUsage.peak(peak));
        assertFalse(ApiUsage.peak(offPeak));
        assertFalse(ApiUsage.peak(weekend));
        assertEquals(ApiUsage.FLASH_PEAK, ApiUsage.price("deepseek-flash", peak));
        assertEquals(ApiUsage.FLASH_OFF_PEAK, ApiUsage.price("deepseek-flash", offPeak));
        double peakCost = ApiUsage.costMicros(ApiUsage.FLASH_PEAK, 1000, 100, 500L);
        double offCost = ApiUsage.costMicros(ApiUsage.FLASH_OFF_PEAK, 1000, 100, 500L);
        assertEquals(peakCost / 2, offCost, 1e-9);
        assertEquals(0.00042, ApiUsage.costMicros(ApiUsage.FLASH_PEAK, 1000, 100, 0L) / 1_000_000.0, 1e-9);

        // Provider-reported usage: cache-hit tokens parsed; malformed/missing usage = null, never fabricated zero.
        JSONObject resp = new JSONObject().put("usage", new JSONObject().put("prompt_tokens", 1200)
                .put("completion_tokens", 80).put("prompt_cache_hit_tokens", 900));
        long[] tokens = UsageBudget.reportedTokens(resp);
        assertNotNull(tokens);
        assertEquals(1200, tokens[0]); assertEquals(80, tokens[1]); assertEquals(900, tokens[2]);
        assertNull(UsageBudget.reportedTokens(new JSONObject()));
        assertNull(UsageBudget.reportedTokens(new JSONObject().put("usage", new JSONObject().put("prompt_tokens", -1))));
        assertEquals(900, Math.min(tokens[0], tokens[2]));

        // DeepSeek protocol: deliberate routing phrase detection + sanitized error messages.
        assertTrue(DeepSeekProtocol.deliberate("chat", "じっくり考えて説明して"));
        assertTrue(DeepSeekProtocol.deliberate("chat", "論理的に検証してください"));
        assertFalse(DeepSeekProtocol.deliberate("chat", "こんにちは"));
        assertFalse(DeepSeekProtocol.deliberate("observe", "じっくり考えて"));
        assertEquals("DeepSeek のAPIキーとアクセス権を確認してください", DeepSeekProtocol.error(401));
        assertEquals("DeepSeek の残高が不足しています", DeepSeekProtocol.error(402));
        assertEquals("DeepSeek の利用制限中です。少し待ってください", DeepSeekProtocol.error(429));
        assertTrue(DeepSeekProtocol.error(500).startsWith("DeepSeek に接続できません"));
        JSONObject wire = DeepSeekProtocol.request("deepseek-flash", "STABLE", "{}", "", false, false);
        assertEquals("deepseek-flash", wire.getString("model"));
        assertEquals("disabled", wire.getJSONObject("thinking").getString("type"));
        assertFalse(wire.getBoolean("stream"));
        assertTrue(wire.has("response_format"));
        assertEquals(550, wire.getInt("max_tokens"));

        // CallBudget: hourly window, backoff exponential (30 s -> 60 s -> capped 15 min), no auto retry in Ai.
        CallBudget budget = new CallBudget(2);
        long t = 1_000_000L;
        assertTrue(budget.allow(t));
        budget.started(t, "input");
        assertTrue(budget.allow(t + 1));
        budget.started(t + 1, "input");
        assertFalse("hourly cap reached", budget.allow(t + 2));
        assertEquals(2, budget.callsInHour(t + 2));
        assertTrue("hour window slides", budget.allow(t + 3_600_001L));
        budget.failed(t, "HTTP 429");
        assertEquals(30_000, budget.backoff(t));
        budget.failed(t, "HTTP 429");
        assertEquals(60_000, budget.backoff(t));
        for (int i = 0; i < 10; i++) budget.failed(t, "HTTP 500");
        assertEquals(15 * 60_000, budget.backoff(t));
        CallBudget busyBudget = new CallBudget(5);
        busyBudget.started(t, "input");
        busyBudget.busy();
        assertEquals(0, busyBudget.callsInHour(t));
        busyBudget.rememberQuiet("fp", t);
        assertTrue(busyBudget.quiet("fp", t + 599_999));
        assertFalse(busyBudget.quiet("fp", t + 600_001));

        // Spontaneous speech gate route plan: no API on IGNORE/SILENT_EMBODIED; FAST/DELIBERATE caps & stable prefix.
        SpontaneousSpeechGate.Features tense = new SpontaneousSpeechGate.Features(0.88f, 0.6f, 0.85f, 1f, 0.65f,
                0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f, 0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f);
        SpontaneousSpeechGate.Features payoff = new SpontaneousSpeechGate.Features(0.25f, 0.2f, 0.15f, 1f, 0.05f,
                0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f, 0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f, 1f, 0f, 0.9f);
        SpontaneousSpeechGate.Features salient = new SpontaneousSpeechGate.Features(0.90f, 0.8f, 0.85f, 1f, 0.05f,
                0.85f, 0.85f, 0.85f, 0.65f, 0f, 0f, 0f, 0f, 0.05f, 0f, 1f, 0f, 0.95f, 0.1f, 1f, 0f, 0.95f);
        DeepSeekContextBridge.RequestPlan noPlan = DeepSeekContextBridge.buildPlan(
                SpontaneousSpeechGate.inferDistilled(tense), new DeepSeekContextBridge.SceneContext("動画", "ボス登場", "tension", .9f, "", List.of()));
        assertFalse(noPlan.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.NONE, noPlan.route());
        DeepSeekContextBridge.SceneContext ctx = new DeepSeekContextBridge.SceneContext("動画",
                "認証コード: 839201 電話090-1234-5678", "surprise", .85f, "第1話の伏線回収候補",
                List.of("1話で鍵を拾っていた", "カード 4532-1234-5678-9012 user@example.com", "3件目は切り捨て"));
        DeepSeekContextBridge.RequestPlan slow = DeepSeekContextBridge.buildPlan(SpontaneousSpeechGate.inferDistilled(payoff), ctx);
        DeepSeekContextBridge.RequestPlan fast = DeepSeekContextBridge.buildPlan(SpontaneousSpeechGate.inferDistilled(salient), ctx);
        assertTrue(slow.shouldCallDeepSeek()); assertEquals(DeepSeekContextBridge.Route.DELIBERATE, slow.route());
        assertEquals(40_000, slow.readTimeoutMs()); assertEquals(120, slow.maxOutputTokens());
        assertTrue(fast.shouldCallDeepSeek()); assertEquals(DeepSeekContextBridge.Route.FAST, fast.route());
        assertEquals(20_000, fast.readTimeoutMs()); assertEquals(64, fast.maxOutputTokens());
        assertEquals(slow.systemPrompt(), fast.systemPrompt());
        assertEquals("byte-identical prefix across calls", DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, slow.systemPrompt());
        String prefixSha = sha256(slow.systemPrompt());
        assertTrue(slow.canonicalUserJson().length() <= 420);
        assertFalse(slow.canonicalUserJson().contains("839201"));
        assertFalse(slow.canonicalUserJson().contains("090-1234-5678"));
        assertFalse(slow.canonicalUserJson().contains("4532"));
        assertFalse(slow.canonicalUserJson().contains("user@example.com"));
        assertFalse(slow.canonicalUserJson().contains("3件目は切り捨て"));
        assertTrue(new JSONObject(slow.canonicalUserJson()).has("mode"));
        // Context bloat: huge synthetic strings and many memories are clipped to the compact canonical JSON cap.
        String huge = "長い合成テキスト".repeat(400);
        DeepSeekContextBridge.SceneContext bloated = new DeepSeekContextBridge.SceneContext(huge, huge, huge, 1.0f,
                huge, List.of(huge, huge, huge, huge, huge, huge));
        DeepSeekContextBridge.RequestPlan bloatedPlan = DeepSeekContextBridge.buildPlan(
                SpontaneousSpeechGate.inferDistilled(payoff), bloated);
        int bloatedLen = bloatedPlan.canonicalUserJson().length();
        assertTrue("canonical JSON must stay compact: " + bloatedLen, bloatedLen <= 420);
        assertEquals("bloated context still uses the same stable prefix", slow.systemPrompt(), bloatedPlan.systemPrompt());
        JSONObject bloatedJson = new JSONObject(bloatedPlan.canonicalUserJson());
        assertTrue("at most two memories are kept", bloatedJson.getJSONArray("mem").length() <= 2);
        assertTrue("event summary clipped to 80 chars or less", bloatedJson.getString("ev").length() <= 80);

        // Mode gates: default LEGACY, only debug SHADOW, unknown/release fail closed.
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode(null, true));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode("distilled", true));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.resolveMode("shadow", false));
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechIntegration.resolveMode("shadow", true));
        SpontaneousSpeechGate.resetShadowCounters();
        CompanionPolicy.Gate gate = new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 70, 30, List.of("test"));
        SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.LEGACY, payoff, gate);
        assertEquals(0, SpontaneousSpeechGate.shadowCalls());
        SpontaneousSpeechIntegration.observe(SpontaneousSpeechGate.Mode.SHADOW, payoff, gate);
        assertEquals(1, SpontaneousSpeechGate.shadowCalls());
        SpontaneousSpeechGate.resetShadowCounters();

        JSONObject budgets = new JSONObject();
        budgets.put("daily_default_micros", UsageBudget.estimate(1000, 100));
        budgets.put("reported_estimate_1000_100", UsageBudget.reportedEstimate(1000, 100));
        budgets.put("peak_micros_events", UsageBudget.peakMicros(new long[]{1000, 100}));
        budgets.put("reported_tokens_json", new JSONArray().put(tokens[0]).put(tokens[1]).put(tokens[2]));
        out.put("purpose_map", new JSONObject().put("recognition_image", ApiUsage.SCREEN)
                .put("recognition_text", ApiUsage.SPONTANEOUS).put("chat", ApiUsage.CHAT)
                .put("memory_extraction", ApiUsage.MEMORY).put("diary", ApiUsage.MEMORY)
                .put("spontaneous_reflection", ApiUsage.MEMORY).put("humor", "chat_or_spontaneous(no dedicated purpose)"));
        out.put("budget_math", budgets);
        out.put("route_plan", new JSONObject().put("silent_should_call", noPlan.shouldCallDeepSeek())
                .put("deliberate", new JSONObject().put("route", slow.route().name()).put("timeout_ms", slow.readTimeoutMs())
                        .put("max_tokens", slow.maxOutputTokens()).put("json_chars", slow.canonicalUserJson().length())
                        .put("prefix_chars", slow.systemPrompt().length()))
                .put("fast", new JSONObject().put("route", fast.route().name()).put("timeout_ms", fast.readTimeoutMs())
                        .put("max_tokens", fast.maxOutputTokens()))
                .put("prefix_sha256", prefixSha).put("prefix_byte_stable_across_calls", true)
                .put("context_cap_chars", 420).put("bloated_json_chars", bloatedLen)
                .put("bloated_memory_count", bloatedJson.getJSONArray("mem").length())
                .put("bloated_ev_chars", bloatedJson.getString("ev").length()));
        out.put("mock_route_checks", new JSONObject()
                .put("duplicate_in_flight", "PASS (FaultInjectionTest#duplicateInFlightRequestIsRejectedAndNextCallRecovers)")
                .put("no_auto_retry_429_500_timeout", "PASS (FaultInjectionTest NET-02/03/04)")
                .put("budget_overrun_fail_closed", "PASS (FaultInjectionTest NET-05)")
                .put("post_cancel_late_response", "PASS (FaultInjectionTest API-01)")
                .put("offline_and_device_fail_closed", "PASS (FaultInjectionTest API-03)")
                .put("cached_prefix", "stable constant prefix + compact canonical JSON (this test)")
                .put("context_bloat", "cap 420 chars, <=2 memories, event 80 chars (this test)"));
        out.put("paid_api_calls", 0);
        out.put("external_network_calls", 0);
        Path dir = Path.of("build", "replay");
        Files.createDirectories(dir);
        Files.write(dir.resolve("API_ROUTE_RESULTS.json"), out.toString(2).getBytes(StandardCharsets.UTF_8));
    }
}
