package dev.engawa.policy;

import java.util.List;

/**
 * Verifies DeepSeekContextBridge:
 *  1. SILENT_EMBODIED & IGNORE never emit an API request
 *  2. SPEAK routes cleanly to FAST vs DELIBERATE
 *  3. System prompt prefix stays byte-identical across calls (DeepSeek prefix cache)
 *  4. PII (card, phone, OTP, email) is strictly redacted before JSON serialization
 *  5. Canonical JSON stays compact (<= 420 chars)
 */
public final class DeepSeekContextBridgeTest {
    public static void main(String[] args) {
        // 1. Tense anime -> SILENT_EMBODIED -> zero DeepSeek call
        SpontaneousSpeechGate.Features tense = new SpontaneousSpeechGate.Features(
            0.88f, 0.6f, 0.85f, 1f, 0.65f,
            0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.9f
        );
        DeepSeekContextBridge.RequestPlan silentPlan = DeepSeekContextBridge.buildPlan(
            SpontaneousSpeechGate.inferDistilled(tense),
            new DeepSeekContextBridge.SceneContext("動画", "ボス登場", "tension", 0.9f, "", List.of())
        );
        if (silentPlan.shouldCallDeepSeek() || silentPlan.route() != DeepSeekContextBridge.Route.NONE
                || silentPlan.fallbackEmbodiedHint() != SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE) {
            throw new AssertionError("Expected zero-API silent embodied plan: " + silentPlan);
        }

        // 2. Subtle foreshadow payoff -> SPEAK -> DELIBERATE route
        SpontaneousSpeechGate.Features payoff = new SpontaneousSpeechGate.Features(
            0.25f, 0.2f, 0.15f, 1f, 0.05f,
            0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
            0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f,
            1f, 0f, 0.9f
        );
        DeepSeekContextBridge.RequestPlan delibPlan = DeepSeekContextBridge.buildPlan(
            SpontaneousSpeechGate.inferDistilled(payoff),
            new DeepSeekContextBridge.SceneContext(
                "動画",
                "1話の鍵が再登場 認証コード: 839201 電話090-1234-5678",
                "surprise",
                0.85f,
                "第1話の伏線回収候補",
                List.of("1話で鍵を拾っていた", "カード 4532-1234-5678-9012 user@example.com", "3件目は切り捨て")
            )
        );
        if (!delibPlan.shouldCallDeepSeek() || delibPlan.route() != DeepSeekContextBridge.Route.DELIBERATE
                || delibPlan.readTimeoutMs() != 40_000) {
            throw new AssertionError("Expected DELIBERATE route: " + delibPlan);
        }
        String json = delibPlan.canonicalUserJson();
        if (json.contains("839201") || json.contains("090-1234-5678") || json.contains("4532") || json.contains("user@example.com")) {
            throw new AssertionError("PII leak in payload: " + json);
        }
        if (json.contains("3件目は切り捨て")) {
            throw new AssertionError("Memory list exceeded max 2 items: " + json);
        }
        if (json.length() > 420) {
            throw new AssertionError("Payload not compact: len=" + json.length());
        }

        // 3. Clear salient game win -> SPEAK -> FAST route + identical prefix-cache system prompt
        SpontaneousSpeechGate.Features salient = new SpontaneousSpeechGate.Features(
            0.90f, 0.8f, 0.85f, 1f, 0.05f,
            0.85f, 0.85f, 0.85f, 0.65f, 0f, 0f, 0f,
            0f, 0.05f, 0f, 1f, 0f, 0.95f, 0.1f,
            1f, 0f, 0.95f
        );
        DeepSeekContextBridge.RequestPlan fastPlan = DeepSeekContextBridge.buildPlan(
            SpontaneousSpeechGate.inferDistilled(salient),
            new DeepSeekContextBridge.SceneContext("ゲーム", "ボス撃破で勝利画面", "joy", 0.9f, "", List.of("前回は惜敗"))
        );
        if (!fastPlan.shouldCallDeepSeek() || fastPlan.route() != DeepSeekContextBridge.Route.FAST
                || !fastPlan.systemPrompt().equals(delibPlan.systemPrompt())) {
            throw new AssertionError("Expected FAST route with identical prefix-cache prompt: " + fastPlan);
        }

        System.out.println("PASS DeepSeekContextBridgeTest:");
        System.out.println("  DELIBERATE json (" + json.length() + " chars): " + json);
        System.out.println("  FAST json (" + fastPlan.canonicalUserJson().length() + " chars): " + fastPlan.canonicalUserJson());
    }
}
