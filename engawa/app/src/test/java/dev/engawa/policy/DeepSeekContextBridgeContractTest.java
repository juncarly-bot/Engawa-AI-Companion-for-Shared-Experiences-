package dev.engawa.policy;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * JVM contract checks for {@link DeepSeekContextBridge} against the {@code deepseek-flash} prefix-cache path
 * in {@code Ai.java}:
 *  - IGNORE / SILENT_EMBODIED never build an API request (0 calls, empty payload/system)
 *  - SPEAK is the only path that produces a plan; FAST (20 s / 64 tokens) and DELIBERATE (40 s / 120 tokens)
 *    route by reason code and carry the same immutable system prompt prefix
 *  - Canonical user JSON is compact, single-line, deterministic, ordered, bounded and structurally valid
 *  - PII (card, phone, OTP, email) and long/newline-bearing text are redacted/clipped before serialization
 *  - Only at most two short memories are included
 */
public class DeepSeekContextBridgeContractTest {
    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f,
            0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.9f};
    private static final float[] PAYOFF = {
            0.25f, 0.2f, 0.15f, 1f, 0.05f,
            0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
            0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f,
            1f, 0f, 0.9f};
    private static final float[] SALIENT = {
            0.90f, 0.8f, 0.85f, 1f, 0.05f,
            0.85f, 0.85f, 0.85f, 0.65f, 0f, 0f, 0f,
            0f, 0.05f, 0f, 1f, 0f, 0.95f, 0.1f,
            1f, 0f, 0.95f};
    private static final float[] QUIET = {
            0.1f, 0.05f, 0.0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 1f, 0f,
            1f, 0f, 0.85f};

    private static SpontaneousSpeechGate.Outcome distilled(float[] x) {
        return SpontaneousSpeechGate.inferDistilled(SpontaneousSpeechGate.Features.fromVector(x));
    }

    @Test public void ignoreAndSilentEmbodiedProduceNoApiPlanOrPayload() throws Exception {
        var silentOutcome = distilled(TENSE);
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, silentOutcome.decision());
        var silent = DeepSeekContextBridge.buildPlan(silentOutcome,
                new DeepSeekContextBridge.SceneContext("動画", "ボス登場", "tension", 0.9f, "", List.of()));
        assertFalse(silent.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.NONE, silent.route());
        assertEquals(0, silent.readTimeoutMs());
        assertEquals(0, silent.maxOutputTokens());
        assertEquals("", silent.systemPrompt());
        assertEquals("", silent.canonicalUserJson());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, silent.fallbackEmbodiedHint());

        var ignoreOutcome = distilled(QUIET);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, ignoreOutcome.decision());
        var ignore = DeepSeekContextBridge.buildPlan(ignoreOutcome,
                new DeepSeekContextBridge.SceneContext("動画", "静かな場面", "calm", 0.1f, "", List.of("memory")));
        assertFalse(ignore.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.NONE, ignore.route());
        assertEquals("", ignore.canonicalUserJson());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, ignore.fallbackEmbodiedHint());
    }

    @Test public void speakRoutesFastVsDeliberateWithStablePrefixAndCompactCanonicalJson() throws Exception {
        var deliberateOutcome = distilled(PAYOFF);
        var fastOutcome = distilled(SALIENT);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, deliberateOutcome.decision());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, fastOutcome.decision());

        var deliberateContext = new DeepSeekContextBridge.SceneContext(
                "動画", "第1話の鍵が再登場した", "surprise", 0.85f, "第1話の伏線回収候補",
                List.of("1話で鍵を拾っていた", "2話で予想が当たった", "3件目は切り捨て"));
        var fastContext = new DeepSeekContextBridge.SceneContext(
                "ゲーム", "ボス撃破で勝利画面", "joy", 0.9f, "", List.of("前回は惜敗"));

        var deliberate = DeepSeekContextBridge.buildPlan(deliberateOutcome, deliberateContext);
        var fast = DeepSeekContextBridge.buildPlan(fastOutcome, fastContext);

        assertTrue(deliberate.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.DELIBERATE, deliberate.route());
        assertEquals(40_000, deliberate.readTimeoutMs());
        assertEquals(120, deliberate.maxOutputTokens());
        assertTrue(fast.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.FAST, fast.route());
        assertEquals(20_000, fast.readTimeoutMs());
        assertEquals(64, fast.maxOutputTokens());

        // Immutable, volatile-free system prefix shared by FAST/DELIBERATE and identical across rebuilds.
        assertEquals(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, deliberate.systemPrompt());
        assertEquals(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, fast.systemPrompt());
        assertEquals(deliberate.systemPrompt(), DeepSeekContextBridge.buildPlan(deliberateOutcome, fastContext).systemPrompt());
        assertFalse(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX.contains("%s"));
        assertFalse(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX.contains("{"));
        assertTrue(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX.startsWith("あなたは縁側で"));

        // Canonical JSON: deterministic, single-line, fixed key order, valid JSON, compact.
        assertEquals(deliberate.canonicalUserJson(), DeepSeekContextBridge.buildPlan(deliberateOutcome, deliberateContext).canonicalUserJson());
        for (var plan : List.of(deliberate, fast)) {
            String json = plan.canonicalUserJson();
            assertFalse("canonical JSON must be single-line", json.contains("\n") || json.contains("\r"));
            assertTrue(json.startsWith("{\"mode\":\"" + plan.route().name() + "\",\"reason\":\""));
            int mode = json.indexOf("\"mode\":");
            int reason = json.indexOf("\"reason\":");
            int act = json.indexOf("\"act\":");
            int ev = json.indexOf("\"ev\":");
            int emo = json.indexOf("\"emo\":");
            int intensity = json.indexOf("\"int\":");
            int nar = json.indexOf("\"nar\":");
            int mem = json.indexOf("\"mem\":");
            assertTrue("fixed key order mode<reason<act<ev<emo<int<nar<mem",
                    mode >= 0 && mode < reason && reason < act && act < ev && ev < emo && emo < intensity
                            && intensity < nar && nar < mem);
            assertEquals("no pretty-print whitespace after colons/commas",
                    -1, json.replace("[REDACTED_OTP]", "").indexOf("\": "));
            JSONObject parsed = new JSONObject(json);
            assertEquals(plan.route().name(), parsed.getString("mode"));
            assertTrue(parsed.has("reason"));
            assertTrue(parsed.has("act"));
            assertTrue(parsed.has("ev"));
            assertTrue(parsed.has("emo"));
            assertTrue(parsed.getDouble("int") >= 0.0 && parsed.getDouble("int") <= 1.0);
            assertTrue(parsed.has("nar"));
            JSONArray memories = parsed.getJSONArray("mem");
            assertTrue("memory list at most 2", memories.length() <= 2);
            assertTrue("payload stays compact (chars=" + json.length() + ")", json.length() <= 420);
        }
        JSONArray deliberateMem = new JSONObject(deliberate.canonicalUserJson()).getJSONArray("mem");
        assertEquals(2, deliberateMem.length());
        assertFalse(deliberate.canonicalUserJson().contains("3件目は切り捨て"));
        JSONArray fastMemories = new JSONObject(fast.canonicalUserJson()).getJSONArray("mem");
        assertEquals(1, fastMemories.length());
    }

    @Test public void redactsCardPhoneOtpEmailAndClipsLongOrMultilineText() throws Exception {
        var outcome = distilled(PAYOFF);
        var ctx = new DeepSeekContextBridge.SceneContext(
                "動画",
                "1話の鍵が再登場 認証コード: 839201 電話090-1234-5678\n改行も含む長い説明 \"quote\"",
                "surprise",
                0.85f,
                "カード 4532-1234-5678-9012 user@example.com",
                List.of("1話で鍵を拾っていた", "カード 4532-1234-5678-9012 user@example.com", "3件目は切り捨て"));
        var plan = DeepSeekContextBridge.buildPlan(outcome, ctx);
        String json = plan.canonicalUserJson();
        JSONObject parsed = new JSONObject(json);
        for (String secret : List.of("839201", "090-1234-5678", "4532-1234-5678-9012", "user@example.com")) {
            assertFalse("PII leaked: " + secret, json.contains(secret));
            assertFalse("PII leaked in ev: " + secret, parsed.getString("ev").contains(secret));
            assertFalse("PII leaked in nar: " + secret, parsed.getString("nar").contains(secret));
        }
        assertTrue(json.contains("[REDACTED"));
        assertTrue("ev keeps original line break out of JSON", parsed.getString("ev").contains("改行も含む"));
        JSONArray memories = parsed.getJSONArray("mem");
        assertEquals(2, memories.length());
        assertFalse(json.contains("3件目は切り捨て"));
        assertTrue(parsed.getString("ev").length() <= 80);
        assertTrue(parsed.getString("nar").length() <= 70);

        // Direct redaction helper contract.
        assertEquals("", DeepSeekContextBridge.redactAndClip(null, 10));
        assertEquals("", DeepSeekContextBridge.redactAndClip("   ", 10));
        assertTrue(DeepSeekContextBridge.redactAndClip("0123456789", 4).length() <= 4);
    }

    @Test public void nullContextStillProducesValidCanonicalJson() throws Exception {
        var plan = DeepSeekContextBridge.buildPlan(distilled(PAYOFF), null);
        assertTrue(plan.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.DELIBERATE, plan.route());
        assertEquals(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, plan.systemPrompt());
        JSONObject parsed = new JSONObject(plan.canonicalUserJson());
        assertEquals("DELIBERATE", parsed.getString("mode"));
        assertEquals("", parsed.getString("act"));
        assertEquals("", parsed.getString("ev"));
        assertEquals("", parsed.getString("emo"));
        assertEquals(0.0, parsed.getDouble("int"), 0.0);
        assertEquals(0, parsed.getJSONArray("mem").length());
        // Null outcome never asks for DeepSeek.
        var none = DeepSeekContextBridge.buildPlan(null, null);
        assertFalse(none.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.NONE, none.route());
    }
}
