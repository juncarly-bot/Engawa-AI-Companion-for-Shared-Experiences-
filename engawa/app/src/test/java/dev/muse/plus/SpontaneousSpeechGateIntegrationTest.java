package dev.muse.plus;

import dev.engawa.policy.DeepSeekContextBridge;
import dev.engawa.policy.SpontaneousSpeechGate;
import dev.engawa.policy.SpontaneousSpeechGateWeights;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Integration tests for feature/spontaneous-speech-policy-distillation + Phase 12 embodied body +
 * Phase 13 cognitive companion:
 *  - LEGACY (default) and SHADOW return the exact legacy CompanionPolicy.Gate object; SHADOW only increments
 *    shadowCalls / shadowAgree / shadowAvoidedApi (no behavior change).
 *  - SILENT_EMBODIED EmbodiedHints map to existing shipped EmbodiedBody clips (no new assets, no API).
 *  - Python/Java parity vectors, safety invariants and 24h benchmark statistics.
 *  - DeepSeekContextBridge canonical JSON (PII redaction, compact, deterministic) and deepseek-flash stable
 *    system prefix / DeepSeekProtocol wire contract.
 * Pure JVM tests; no Android, no network, no paid API.
 */
public class SpontaneousSpeechGateIntegrationTest {
    private static final long T = 1_000_000L;

    @Before public void resetCounters() {
        SpontaneousSpeechGate.resetShadowCounters();
    }

    // ------------------------------------------------------------------ fixtures

    private static SpontaneousSpeechGate.Features features(float visual, float transition, float audioConf,
            float audioAvail, float mediaDialogue, float occIntensity, float occArousal, float occValenceAbs,
            float expectationGap, float payoff, float prediction, float correction, float userSpeaking,
            float tense, float video, float game, float reading, float recency, float load, float embodied,
            float duplicate, float budget) {
        return new SpontaneousSpeechGate.Features(visual, transition, audioConf, audioAvail, mediaDialogue,
                occIntensity, occArousal, occValenceAbs, expectationGap, payoff, prediction, correction,
                userSpeaking, tense, video, game, reading, recency, load, embodied, duplicate, budget);
    }

    private static SpontaneousSpeechGate.Features tenseFeatures() {
        return features(0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
                0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f);
    }

    private static SpontaneousSpeechGate.Features payoffFeatures() {
        return features(0.25f, 0.2f, 0.15f, 1f, 0.05f, 0.80f, 0.55f, 0.75f, 0.85f, 1f, 0f, 0f,
                0f, 0.05f, 1f, 0f, 0f, 0.95f, 0.1f, 1f, 0f, 0.9f);
    }

    private static SpontaneousSpeechGate.Features salientFeatures() {
        return features(0.90f, 0.8f, 0.85f, 1f, 0.05f, 0.85f, 0.85f, 0.85f, 0.65f, 0f, 0f, 0f,
                0f, 0.05f, 0f, 1f, 0f, 0.95f, 0.1f, 1f, 0f, 0.95f);
    }

    // ------------------------------------------------------------------ gate / shadow contract

    @Test public void legacyAndShadowReturnExactLegacyGateAndShadowOnlyCounts() {
        SpontaneousSpeechGate.Features f = tenseFeatures();
        CompanionPolicy.Gate consult = new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 72, 34, List.of("重要度"));
        CompanionPolicy.Gate expression = new CompanionPolicy.Gate(false, CompanionPolicy.Action.EXPRESSION, 55, 34, List.of("注目"));
        CompanionPolicy.Gate silent = new CompanionPolicy.Gate(false, CompanionPolicy.Action.NONE, 12, 34, List.of("低"));

        // Default/LEGACY: exact same Gate object, no counters.
        for (CompanionPolicy.Gate legacy : new CompanionPolicy.Gate[]{consult, expression, silent}) {
            SpontaneousSpeechGateBridge.Result r = SpontaneousSpeechGateBridge.apply(
                    SpontaneousSpeechGate.Mode.LEGACY, f, legacy);
            assertSame("LEGACY must return the exact legacy gate", legacy, r.gate());
            assertEquals(SpontaneousSpeechGate.Mode.LEGACY, r.outcome().mode());
            assertEquals(SpontaneousSpeechGateBridge.legacyDecision(legacy), r.outcome().decision());
        }
        assertEquals("LEGACY must not touch shadow counters", 0, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(0, SpontaneousSpeechGate.shadowAvoidedApi());

        // Developer pref resolution: SHADOW needs debug build + explicit pref; everything else is LEGACY.
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechGateBridge.modeFor(false, false));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechGateBridge.modeFor(false, true));
        assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechGateBridge.modeFor(true, false));
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGateBridge.modeFor(true, true));

        // SHADOW: same Gate object; legacy heuristic/dispatch is never replaced. Counters only.
        SpontaneousSpeechGateBridge.Result r1 = SpontaneousSpeechGateBridge.apply(
                SpontaneousSpeechGate.Mode.SHADOW, f, consult);
        assertSame("SHADOW must return the exact legacy gate", consult, r1.gate());
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, r1.outcome().mode());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, r1.outcome().decision());
        assertEquals(1, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals("distilled SILENT_EMBODIED vs legacy SPEAK counts one avoided API",
                1, SpontaneousSpeechGate.shadowAvoidedApi());
        assertFalse("SHADOW outcome must never drive EmbodiedBody", SpontaneousSpeechGateBridge.shouldUseEmbodied(r1.outcome()));

        SpontaneousSpeechGateBridge.Result r2 = SpontaneousSpeechGateBridge.apply(
                SpontaneousSpeechGate.Mode.SHADOW, f, expression);
        assertSame(expression, r2.gate());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, r2.outcome().decision());
        assertEquals(2, SpontaneousSpeechGate.shadowCalls());
        assertEquals("distilled SILENT_EMBODIED agrees with legacy expression", 1, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());
    }

    @Test public void shadowOutcomeDecisionAlwaysEqualsLegacyDecisionForAllModesOfLegacyGate() {
        SpontaneousSpeechGate.Features[] cases = {tenseFeatures(), payoffFeatures(), salientFeatures()};
        for (SpontaneousSpeechGate.Features f : cases) {
            for (CompanionPolicy.Gate legacy : new CompanionPolicy.Gate[]{
                    new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 70, 30, List.of()),
                    new CompanionPolicy.Gate(false, CompanionPolicy.Action.EXPRESSION, 50, 30, List.of()),
                    new CompanionPolicy.Gate(false, CompanionPolicy.Action.NONE, 10, 30, List.of())}) {
                SpontaneousSpeechGate.Decision expected = SpontaneousSpeechGateBridge.legacyDecision(legacy);
                SpontaneousSpeechGate.Outcome shadow = SpontaneousSpeechGate.evaluate(
                        f, SpontaneousSpeechGate.Mode.SHADOW, expected);
                assertEquals("SHADOW must return legacyDecision", expected, shadow.decision());
                assertEquals(SpontaneousSpeechGate.Mode.SHADOW, shadow.mode());
                SpontaneousSpeechGate.Outcome legacyOutcome = SpontaneousSpeechGate.evaluate(
                        f, SpontaneousSpeechGate.Mode.LEGACY, expected);
                assertEquals(expected, legacyOutcome.decision());
                assertEquals(SpontaneousSpeechGate.Mode.LEGACY, legacyOutcome.mode());
            }
        }
    }

    @Test public void distilledOnlyMappingProjectsGateAndMapsToEmbodiedBody() {
        // DISTILLED is not product-selectable (modeFor never returns it); pure hook for future rollout & tests.
        CompanionPolicy.Gate legacy = new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 72, 34, List.of("legacy"));
        SpontaneousSpeechGateBridge.Result r = SpontaneousSpeechGateBridge.apply(
                SpontaneousSpeechGate.Mode.DISTILLED, tenseFeatures(), legacy);
        assertEquals(SpontaneousSpeechGate.Mode.DISTILLED, r.outcome().mode());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, r.outcome().decision());
        assertFalse("distilled SILENT_EMBODIED must not consult API", r.gate().consult());
        assertEquals(CompanionPolicy.Action.EXPRESSION, r.gate().local());
        assertTrue(SpontaneousSpeechGateBridge.shouldUseEmbodied(r.outcome()));
        assertTrue(r.gate().reasons().stream().anyMatch(s -> s.contains("SILENT_EMBODIED")));
    }

    // ------------------------------------------------------------------ embodied hint mapping

    @Test public void silentEmbodiedHintsMapToExistingEmbodiedBodyClips() {
        SpontaneousSpeechGate.EmbodiedHint[] hints = {
                SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING,
                SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY,
                SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE};
        String[] expected = {"tense", "nod", "read", "surprise"};
        for (int i = 0; i < hints.length; i++) {
            SpontaneousSpeechGateBridge.EmbodiedMapping mapping = SpontaneousSpeechGateBridge.embodiedMapping(hints[i]);
            assertNotNull("hint must map: " + hints[i], mapping);
            assertEquals(expected[i], mapping.semantic());
            assertTrue("mapped clip must be a shipped EmbodiedBody id: " + mapping.semantic(),
                    EmbodiedBody.known(mapping.semantic()));
            List<String> presented = new ArrayList<>();
            EmbodiedBody body = new EmbodiedBody(EmbodiedBody.Mode.B, EmbodiedBody.Preference.NORMAL,
                    (animation, evidenceId, atMs, strength, interrupting) -> {
                        presented.add(animation);
                        return true;
                    });
            long at = T + i * 100_000L;
            body.event(new EmbodiedBody.Event(at, "test:spontaneous:" + hints[i].name(), mapping.kind(), "動画",
                    mapping.semantic(), mapping.emotion(), 1, 0));
            assertFalse("EmbodiedBody must present mapped clip for " + hints[i], presented.isEmpty());
            assertEquals(mapping.semantic(), presented.get(0));
            assertEquals(mapping.semantic(), body.activeId());
            assertEquals(0, body.stats().invalidId);
            assertEquals(0, body.stats().blockedInferred);
        }
        // Real gate outcome (tense) reaches SILENT_EMBODIED + ATTENTIVE_TENSE and maps to an EmbodiedBody clip.
        SpontaneousSpeechGate.Outcome tense = SpontaneousSpeechGate.inferDistilled(tenseFeatures());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, tense.decision());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, tense.embodiedHint());
        assertTrue(SpontaneousSpeechGateBridge.shouldUseEmbodied(tense));
        assertEquals("tense", SpontaneousSpeechGateBridge.embodiedMapping(tense.embodiedHint()).semantic());
        assertNull(SpontaneousSpeechGateBridge.embodiedMapping(SpontaneousSpeechGate.EmbodiedHint.NONE));
        assertFalse("SHADOW must not trigger embodied mapping", SpontaneousSpeechGateBridge.shouldUseEmbodied(
                SpontaneousSpeechGate.evaluate(tenseFeatures(), SpontaneousSpeechGate.Mode.SHADOW,
                        SpontaneousSpeechGate.Decision.SILENT_EMBODIED)));
    }

    // ------------------------------------------------------------------ parity / safety / benchmark

    @Test public void javaParityVectorsAndSafetyInvariantsMatchDistilledPolicy() throws Exception {
        String json;
        try (InputStream in = getClass().getResourceAsStream("/policy/java_parity_vectors.json")) {
            assertNotNull("test resource /policy/java_parity_vectors.json must exist", in);
            json = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Pattern entry = Pattern.compile(
                "\"x\"\\s*:\\s*\\[([^\\]]+)\\].*?\"probs_guard\"\\s*:\\s*\\[([^\\]]+)\\].*?\"pred\"\\s*:\\s*(\\d+)",
                Pattern.DOTALL);
        Matcher m = entry.matcher(json);
        int count = 0;
        double maxErr = 0.0;
        while (m.find()) {
            float[] x = parseFloats(m.group(1));
            float[] expectedProbs = parseFloats(m.group(2));
            int expectedPred = Integer.parseInt(m.group(3));
            SpontaneousSpeechGate.Outcome out = SpontaneousSpeechGate.inferDistilled(SpontaneousSpeechGate.Features.fromVector(x));
            assertEquals("parity label #" + count, expectedPred, out.decision().ordinal());
            for (int i = 0; i < 3; i++) {
                double err = Math.abs(out.probs()[i] - expectedProbs[i]);
                maxErr = Math.max(maxErr, err);
                assertTrue("parity prob error #" + count + " class " + i + " = " + err, err <= 1e-4);
            }
            count++;
        }
        assertEquals("expected 32 parity vectors", 32, count);

        // User speaking: never SPEAK.
        SpontaneousSpeechGate.Features userSpeaking = features(0.95f, 0.8f, 0.9f, 1f, 0.1f, 0.95f, 0.9f, 0.9f,
                0.9f, 1f, 1f, 0f, 1f, 0.1f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0.95f);
        assertFalse(SpontaneousSpeechGate.inferDistilled(userSpeaking).shouldCallApi());
        // Duplicate evidence: always IGNORE.
        SpontaneousSpeechGate.Features duplicate = features(0.95f, 0.8f, 0.9f, 1f, 0f, 0.95f, 0.9f, 0.9f,
                0.9f, 1f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 1f, 0f, 1f, 1f, 0.95f);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechGate.inferDistilled(duplicate).decision());
        // Budget exhausted: never SPEAK, downgrades to SILENT_EMBODIED.
        SpontaneousSpeechGate.Features noBudget = features(0.9f, 0.7f, 0.8f, 1f, 0f, 0.9f, 0.8f, 0.8f,
                0.8f, 1f, 0f, 0f, 0f, 0.1f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0.05f);
        SpontaneousSpeechGate.Outcome budget = SpontaneousSpeechGate.inferDistilled(noBudget);
        assertFalse(budget.shouldCallApi());
        assertTrue(budget.shouldEmbodySilently());
        // Tense anime climax: SILENT_EMBODIED / ATTENTIVE_TENSE.
        SpontaneousSpeechGate.Outcome tense = SpontaneousSpeechGate.inferDistilled(tenseFeatures());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, tense.decision());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, tense.embodiedHint());
    }

    private static float[] parseFloats(String csv) {
        String[] parts = csv.trim().split("\\s*,\\s*");
        float[] out = new float[parts.length];
        for (int i = 0; i < parts.length; i++) out[i] = Float.parseFloat(parts[i]);
        return out;
    }

    // ------------------------------------------------------------------ feature builder

    @Test public void featureBuilderReflectsSituationOccReadingAndCaps() {
        ContextEngine.Situation situation = new ContextEngine.Situation(
                T, "com.example.video", "動画", 90, false,
                List.of(new SceneEvent(T, SceneEvent.Kind.AUDIO_EVENT, "歓声", 30, 80, true)),
                70, 40, false, true, true, false, 1000, 60_000, 500, 2,
                Map.of("再生音", "利用可"), List.of());
        OccAppraisal.Reading reading = new OccAppraisal().appraise(new OccAppraisal.Input()
                .evidence("ev-1").actual(.8).expected(.2).payoff().correction().intensity(1.0), T);
        SpontaneousSpeechGate.Features f = SpontaneousSpeechGateBridge.features(situation, reading, true, false, true);
        assertEquals(SpontaneousSpeechGateWeights.IN_DIM, f.toVector().length);
        assertEquals(.7f, f.visualEventScore(), 1e-4);
        assertEquals(.4f, f.sceneTransition(), 1e-4);
        assertEquals(.8f, f.audioCueConf(), 1e-4);
        assertEquals(1f, f.audioAvailable(), 1e-4);
        assertEquals(1f, f.mediaDialogue(), 1e-4);
        assertTrue(f.occIntensity() > 0f);
        assertEquals(1f, f.foreshadowPayoff(), 1e-4);
        assertEquals(1f, f.truthCorrection(), 1e-4);
        assertEquals(1f, f.activityVideo(), 1e-4);
        assertEquals(0f, f.userSpeaking(), 1e-4);
        assertEquals(1f, f.tenseScene(), 1e-4);
        assertEquals(.9f, f.recencyNorm(), 1e-4);
        assertEquals(.25f, f.utteranceLoad10m(), 1e-4);
        assertEquals(1f, f.embodiedReady(), 1e-4);
        assertEquals(0f, f.evidenceDuplicate(), 1e-4);
        assertEquals(1f, f.budgetOk(), 1e-4);
        // Null-safe fail-closed defaults when no situation/reading yet.
        SpontaneousSpeechGate.Features empty = SpontaneousSpeechGateBridge.features(null, null, false, false, false);
        assertEquals(0f, empty.visualEventScore(), 1e-4);
        assertEquals(0f, empty.embodiedReady(), 1e-4);
        assertEquals(0f, empty.budgetOk(), 1e-4);
    }

    // ------------------------------------------------------------------ DeepSeekContextBridge

    @Test public void deepSeekBridgeCanonicalJsonRedactsPiiAndMatchesDeepSeekFlashPrefixContract() throws Exception {
        SpontaneousSpeechGate.Outcome tense = SpontaneousSpeechGate.inferDistilled(tenseFeatures());
        DeepSeekContextBridge.RequestPlan silentPlan = DeepSeekContextBridge.buildPlan(tense,
                new DeepSeekContextBridge.SceneContext("動画", "ボス登場", "tension", 0.9f, "", List.of()));
        assertFalse(silentPlan.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.NONE, silentPlan.route());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, silentPlan.fallbackEmbodiedHint());

        SpontaneousSpeechGate.Outcome payoff = SpontaneousSpeechGate.inferDistilled(payoffFeatures());
        DeepSeekContextBridge.SceneContext ctxDelib = new DeepSeekContextBridge.SceneContext(
                "動画", "1話の鍵が再登場 認証コード: 839201 電話090-1234-5678", "surprise", 0.85f,
                "第1話の伏線回収候補", List.of("1話で鍵を拾っていた", "カード 4532-1234-5678-9012 user@example.com", "3件目は切り捨て"));
        DeepSeekContextBridge.RequestPlan delib = DeepSeekContextBridge.buildPlan(payoff, ctxDelib);
        assertTrue(delib.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.DELIBERATE, delib.route());
        assertEquals(40_000, delib.readTimeoutMs());
        assertEquals(120, delib.maxOutputTokens());
        String json = delib.canonicalUserJson();
        assertFalse(json.contains("839201"));
        assertFalse(json.contains("090-1234-5678"));
        assertFalse(json.contains("4532"));
        assertFalse(json.contains("user@example.com"));
        assertFalse(json.contains("3件目は切り捨て"));
        assertTrue("payload must stay compact: " + json.length(), json.length() <= 420);
        JSONObject parsed = new JSONObject(json);
        assertEquals("DELIBERATE", parsed.getString("mode"));
        assertTrue("OTP must be redacted: " + parsed.getString("ev"), parsed.getString("ev").contains("[REDACTED_OTP]"));
        assertTrue("phone must be redacted: " + parsed.getString("ev"), parsed.getString("ev").contains("[REDACTED_PHONE]"));
        assertEquals(2, parsed.getJSONArray("mem").length());
        // Deterministic canonical JSON: same outcome + context gives byte-identical payload.
        assertEquals(json, DeepSeekContextBridge.buildPlan(payoff, ctxDelib).canonicalUserJson());

        SpontaneousSpeechGate.Outcome salient = SpontaneousSpeechGate.inferDistilled(salientFeatures());
        DeepSeekContextBridge.RequestPlan fast = DeepSeekContextBridge.buildPlan(salient,
                new DeepSeekContextBridge.SceneContext("ゲーム", "ボス撃破で勝利画面", "joy", 0.9f, "", List.of("前回は惜敗")));
        assertTrue(fast.shouldCallDeepSeek());
        assertEquals(DeepSeekContextBridge.Route.FAST, fast.route());
        assertEquals(20_000, fast.readTimeoutMs());
        assertEquals(64, fast.maxOutputTokens());
        assertEquals("stable prefix must be byte-identical across routes",
                delib.systemPrompt(), fast.systemPrompt());
        assertEquals(DeepSeekContextBridge.STABLE_SYSTEM_PREFIX, fast.systemPrompt());
        assertTrue("stable prefix carries no dynamic timestamp",
                !fast.systemPrompt().contains("2026-") && !fast.systemPrompt().contains("T0"));

        // Ai.java DeepSeek wire contract: model deepseek-flash, messages [system(stable prefix), user(canonical JSON)],
        // thinking disabled, stream=false. The bridge prefix must be the exact first message and canonical JSON the
        // exact user content for provider prefix-cache + deterministic payload contract.
        JSONObject reqFast = DeepSeekProtocol.request("deepseek-flash", fast.systemPrompt(),
                fast.canonicalUserJson(), "", false, false);
        JSONObject reqDelib = DeepSeekProtocol.request("deepseek-flash", delib.systemPrompt(),
                delib.canonicalUserJson(), "", false, false);
        for (JSONObject req : new JSONObject[]{reqFast, reqDelib}) {
            assertEquals("deepseek-flash", req.getString("model"));
            assertEquals("disabled", req.getJSONObject("thinking").getString("type"));
            assertFalse(req.getBoolean("stream"));
            assertEquals("byte-identical system prefix for cache",
                    DeepSeekContextBridge.STABLE_SYSTEM_PREFIX,
                    req.getJSONArray("messages").getJSONObject(0).getString("content"));
            assertEquals("system role first", "system",
                    req.getJSONArray("messages").getJSONObject(0).getString("role"));
            assertEquals("canonical JSON is the exact user content", "user",
                    req.getJSONArray("messages").getJSONObject(1).getString("role"));
            new JSONObject(req.getJSONArray("messages").getJSONObject(1).getString("content"));
        }
        assertEquals(fast.canonicalUserJson(),
                reqFast.getJSONArray("messages").getJSONObject(1).getString("content"));
        assertEquals(delib.canonicalUserJson(),
                reqDelib.getJSONArray("messages").getJSONObject(1).getString("content"));
    }
}
