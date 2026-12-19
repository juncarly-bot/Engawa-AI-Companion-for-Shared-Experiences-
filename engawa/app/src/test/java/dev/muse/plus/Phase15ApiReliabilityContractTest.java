package dev.muse.plus;

import dev.engawa.policy.DeepSeekContextBridge;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * RR-03 contract tests for the EXISTING product API path (Ai -> DeepSeekProtocol -> UsageBudget/ApiUsage and
 * CallBudget). DeepSeekContextBridge stays unwired; these tests pin prefix-cache determinism, single-flight,
 * budget reservation/settlement, usage logging and the privacy boundary of the path that is actually active.
 */
public class Phase15ApiReliabilityContractTest {

    @Test public void outboundPayloadRedactsContextAtBoundaryAndKeepsShareConsent() throws Exception {
        String email = "audit-synthetic@example.invalid";
        String phone = "090-1234-5678";
        String card = "4111 1111 1111 1111";
        JSONObject noShare = new JSONObject(ApiPayload.build("chat", "password: current-user-input",
                email + " " + phone, "remember " + card + " 2026年 1234円", false, false));
        assertEquals("password: current-user-input", noShare.getString("user_input"));
        assertEquals("", noShare.getString("external_screen_data"));
        assertEquals("", noShare.getString("context_data"));

        JSONObject shared = new JSONObject(ApiPayload.build("chat", "password: current-user-input",
                email + " " + phone, "remember " + card + " 2026年 1234円", true, false));
        assertEquals("live chat input is not silently rewritten", "password: current-user-input", shared.getString("user_input"));
        String screen = shared.getString("external_screen_data");
        String context = shared.getString("context_data");
        assertFalse(screen.contains(email));
        assertFalse(screen.contains(phone));
        assertFalse(context.contains(card));
        assertTrue(screen.contains("[REDACTED_EMAIL]"));
        assertTrue(screen.contains("[REDACTED_PHONE]"));
        assertTrue(context.contains("[REDACTED_CARD]"));
        assertTrue(context.contains("2026年 1234円"));

        // Observation preferences (user field of task=observe) and derive-memory input are redacted too.
        JSONObject observePayload = new JSONObject(ApiPayload.build("observe", "prefs card " + card,
                "screen " + phone, "ctx", true, false));
        assertFalse(observePayload.getString("user_input").contains(card));
        assertTrue(observePayload.getString("user_input").contains("[REDACTED_CARD]"));

        String autonomyPayload = ApiPayload.build("think", "{\"screen\":\"" + email + "\"}", "", "", true, true);
        assertFalse(autonomyPayload.contains(email));
        assertTrue(autonomyPayload.contains("[REDACTED_EMAIL]"));
    }

    @Test public void stablePrefixAndDeepSeekRequestAreDeterministicAndCacheFriendly() throws Exception {
        String prefix = DeepSeekContextBridge.STABLE_SYSTEM_PREFIX;
        String sha = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(prefix.getBytes(StandardCharsets.UTF_8)));
        assertEquals("stable 208-char prefix contract", "5cb13c10b1d5058bc3525a07dac2ad568dc85cb1d8658ef8406a1f3659db4c2c", sha);
        assertEquals(208, prefix.length());

        JSONObject reqA = DeepSeekProtocol.request("deepseek-flash", prefix, "{\"a\":1}", "", false);
        JSONObject reqB = DeepSeekProtocol.request("deepseek-flash", prefix, "{\"a\":1}", "", false);
        assertEquals("same inputs produce byte-identical wire JSON", reqA.toString(), reqB.toString());
        JSONArray messages = reqA.getJSONArray("messages");
        assertEquals(2, messages.length());
        assertEquals("system", messages.getJSONObject(0).getString("role"));
        assertEquals(prefix, messages.getJSONObject(0).getString("content"));
        assertEquals("user", messages.getJSONObject(1).getString("role"));
        assertEquals("disabled", reqA.getJSONObject("thinking").getString("type"));
        assertEquals(550, reqA.getInt("max_tokens"));

        JSONObject stream = DeepSeekProtocol.request("deepseek-flash", prefix, "p", "", true);
        assertEquals(1200, stream.getInt("max_tokens"));
        assertTrue(stream.getJSONObject("stream_options").getBoolean("include_usage"));
        JSONObject think = DeepSeekProtocol.request("deepseek-flash", prefix, "p", "", false, true);
        assertEquals(4096, think.getInt("max_tokens"));
        assertEquals("enabled", think.getJSONObject("thinking").getString("type"));
        assertTrue(DeepSeekProtocol.deliberate("chat", "じっくり考えて説明して"));
        assertFalse(DeepSeekProtocol.deliberate("observe", "じっくり考えて説明して"));
    }

    @Test public void callBudgetEnforcesHourlyLimitBackoffAndQuietCache() {
        CallBudget budget = new CallBudget(2);
        long t0 = 1_700_000_000_000L;
        assertTrue(budget.allow(t0));
        budget.started(t0, "hello world");
        budget.finished(t0 + 120, "ok response");
        assertTrue(budget.allow(t0 + 1000));
        budget.started(t0 + 1000, "second");
        assertFalse("third call within the rolling hour is gated", budget.allow(t0 + 2000));
        assertEquals(2, budget.callsInHour(t0 + 2000));
        assertEquals("rolling window expires after one hour", 1, budget.callsInHour(t0 + 3_600_001));

        CallBudget failing = new CallBudget(10);
        long now = 50_000L;
        assertTrue(failing.allow(now));
        failing.started(now, "x");
        failing.failed(now, "network down");
        assertEquals(30_000L, failing.backoff(now));
        assertFalse(failing.allow(now));
        long later = now + 30_000L;
        assertTrue(failing.allow(later));
        failing.started(later, "x");
        failing.busy();
        assertEquals("busy requests do not count as calls", 1, failing.total());
        assertEquals(1, failing.failures());
        failing.started(later, "x");
        failing.failed(later, "still down");
        assertEquals(60_000L, failing.backoff(later));

        failing.rememberQuiet("screen-hash", later);
        assertTrue(failing.quiet("screen-hash", later + 1000));
        assertFalse("expired quiet cache re-allows", failing.quiet("screen-hash", later + 11 * 60 * 1000L));
        assertEquals(3, CallBudget.estimateTokens("abc日本"));
    }

    @Test public void existingAiPathKeepsSingleFlightBudgetUsageLoggingAndBridgeUnwired() throws Exception {
        Path base = EvalLineEndingsTest.engawaDir().resolve("app/src/main/java/dev/muse/plus");
        String ai = read(base.resolve("Ai.java"));
        assertTrue("single-flight gate present", ai.contains("private static Job current;"));
        assertTrue("single-flight rejects concurrent call", ai.contains("if (current != null)"));
        assertTrue("single-flight stores active job", ai.contains("current = job;"));
        assertTrue("stale callbacks dropped", ai.contains("if (current != job) return;"));
        assertTrue("only one HTTP connection type used", ai.contains("HttpURLConnection connection ="));
        assertFalse("no second HTTP client", ai.contains("HttpClient") || ai.contains("OkHttp"));
        assertTrue("budget is constructed from the Store", ai.contains("UsageBudget budget=new UsageBudget(store);"));
        assertTrue("budget reserved before request", ai.contains("budget.reserve("));
        assertTrue("budget settled in finally", ai.contains("} finally {") && ai.contains("budget.settle(reportedUsage, rejected, sent,"));
        assertTrue("existing DeepSeek wire path kept", ai.contains("DeepSeekProtocol.request("));
        assertFalse("RR-03: bridge is not wired unconditionally into Ai", ai.contains("DeepSeekContextBridge"));

        String usageBudget = read(base.resolve("UsageBudget.java"));
        assertTrue("usage rows use the store log", usageBudget.contains("this(store, store.usageLog());"));
        assertTrue("settled calls write an ApiUsage row", usageBudget.contains("log.insert(ApiUsage.call("));
        assertTrue("unreported usage keeps the reservation", usageBudget.contains("tokens==null?0:peakMicros(tokens)-hold"));

        String overlay = read(base.resolve("MuseOverlay.java"));
        assertFalse("RR-03: bridge is not wired into the overlay network path", overlay.contains("DeepSeekContextBridge"));
        String store = read(base.resolve("Store.java"));
        assertTrue("usage rows persisted in api_usage", store.contains("CREATE TABLE IF NOT EXISTS api_usage"));
    }

    private static String read(Path file) throws Exception {
        return new String(Files.readAllBytes(file), StandardCharsets.UTF_8);
    }
}
