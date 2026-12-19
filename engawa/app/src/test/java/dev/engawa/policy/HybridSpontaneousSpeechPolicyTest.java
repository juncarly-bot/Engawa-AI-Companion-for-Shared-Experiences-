package dev.engawa.policy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 parity and contract tests for {@link HybridSpontaneousSpeechPolicy} against the frozen Python
 * reference (engawa/tools/phase14/phase14_policy_lib.py#apply_hybrid + pick_hint_v2).
 *
 * <p>Vectors: 48 fixed final-eval samples (56 after phase14_parity_extend.py) covering base classes,
 * quiet_suppress, narrative_preserve and ambivalent_downgrade. Parameters were tuned only on tuning_eval +
 * teacher seeds 7001/7101; these vectors are evaluation-only. Pure JVM, no network.</p>
 */
public class HybridSpontaneousSpeechPolicyTest {
    private static final int IGNORE = 0, SILENT = 1, SPEAK = 2;

    private static JSONObject load() throws Exception {
        try (InputStream in = HybridSpontaneousSpeechPolicyTest.class.getClassLoader()
                .getResourceAsStream("phase14/hybrid_parity_vectors.json")) {
            assertNotNull("phase14/hybrid_parity_vectors.json must be on the test classpath", in);
            return new JSONObject(new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    private static float[] floats(JSONArray a, int expected) throws Exception {
        assertEquals(expected, a.length());
        float[] out = new float[expected];
        for (int i = 0; i < expected; i++) out[i] = (float) a.getDouble(i);
        return out;
    }

    private static SpontaneousSpeechGate.Features vector(float... values) {
        float[] x = new float[22];
        System.arraycopy(values, 0, x, 0, Math.min(values.length, 22));
        return SpontaneousSpeechGate.Features.fromVector(x);
    }

    @Test public void paramsMatchFrozenPythonTuning() throws Exception {
        JSONObject p = load().getJSONObject("params");
        assertEquals(11, p.length());
        assertEquals(p.getDouble("qv"), (double) HybridSpontaneousSpeechPolicy.QUIET_VISUAL_MAX, 1e-6);
        assertEquals(p.getDouble("qi"), (double) HybridSpontaneousSpeechPolicy.QUIET_OCC_INTENSITY_MAX, 1e-6);
        assertEquals(p.getDouble("qr"), (double) HybridSpontaneousSpeechPolicy.QUIET_OCC_AROUSAL_MAX, 1e-6);
        assertEquals(p.getDouble("qe"), (double) HybridSpontaneousSpeechPolicy.QUIET_EXPECTATION_MAX, 1e-6);
        assertEquals(p.getDouble("qd"), (double) HybridSpontaneousSpeechPolicy.QUIET_MEDIA_DIALOGUE_MAX, 1e-6);
        assertEquals(p.getDouble("qt"), (double) HybridSpontaneousSpeechPolicy.QUIET_TENSE_MAX, 1e-6);
        assertEquals(p.getDouble("nt"), (double) HybridSpontaneousSpeechPolicy.NARRATIVE_TENSE_MAX, 1e-6);
        assertEquals(p.getDouble("nd"), (double) HybridSpontaneousSpeechPolicy.NARRATIVE_DIALOGUE_MAX, 1e-6);
        assertEquals(p.getDouble("ci"), (double) HybridSpontaneousSpeechPolicy.AMBIVALENT_INTENSITY_MIN, 1e-6);
        assertEquals(p.getDouble("cv"), (double) HybridSpontaneousSpeechPolicy.AMBIVALENT_VALENCE_MIN, 1e-6);
        assertEquals(p.getDouble("ca"), (double) HybridSpontaneousSpeechPolicy.AMBIVALENT_AROUSAL_MAX, 1e-6);
    }

    @Test public void javaMatchesPythonReferenceForAllParityVectors() throws Exception {
        JSONArray vectors = load().getJSONArray("vectors");
        assertTrue("expected at least 48 parity vectors, got " + vectors.length(), vectors.length() >= 48);
        int[] rules = new int[4]; // 0 base, 1 quiet_suppress, 2 narrative_preserve, 3 ambivalent_downgrade
        int[] decisions = new int[3];
        for (int n = 0; n < vectors.length(); n++) {
            JSONObject v = vectors.getJSONObject(n);
            String id = v.getString("case_id");
            float[] x = floats(v.getJSONArray("x"), 22);
            var f = SpontaneousSpeechGate.Features.fromVector(x);
            var base = SpontaneousSpeechGate.inferDistilled(f);
            var result = HybridSpontaneousSpeechPolicy.infer(f);

            assertEquals(id + ": base pytest prediction", v.getInt("base_pred"), result.baseDecision().ordinal());
            assertEquals(id + ": hybrid pytest prediction", v.getInt("hybrid_pred"), result.decision().ordinal());
            assertEquals(id + ": rule trace", v.getString("rule"), result.rule());
            assertEquals(id + ": base decision mirrors SpontaneousSpeechGate.inferDistilled", base.decision(),
                    result.baseDecision());
            assertEquals(id + ": guard flag mirrors base", base.guardTriggered(), result.guardTriggered());
            assertNotNull(result.baseProbs());
            assertEquals(3, result.baseProbs().length);
            double sum = 0.0;
            for (int k = 0; k < 3; k++) {
                assertTrue(id + ": finite prob", Float.isFinite(result.baseProbs()[k]));
                assertEquals(id + ": probs equal base", base.probs()[k], result.baseProbs()[k], 1e-6f);
                sum += result.baseProbs()[k];
            }
            assertEquals(id + ": probs normalized", 1.0, sum, 1e-4);
            assertEquals(id + ": shouldCallApi", result.decision() == SpontaneousSpeechGate.Decision.SPEAK,
                    result.shouldCallApi());
            if (result.decision() == SpontaneousSpeechGate.Decision.SILENT_EMBODIED) {
                assertNotNull(result.hint());
                assertNotEquals(id + ": SILENT must carry a hint", SpontaneousSpeechGate.EmbodiedHint.NONE, result.hint());
                assertEquals(id + ": hint uses v2 context order", HybridSpontaneousSpeechPolicy.selectHint(f),
                        result.hint());
            } else {
                assertEquals(id + ": non-SILENT hint must be NONE", SpontaneousSpeechGate.EmbodiedHint.NONE,
                        result.hint());
            }
            decisions[result.decision().ordinal()]++;
            switch (result.rule()) {
                case "base" -> rules[0]++;
                case "quiet_suppress" -> rules[1]++;
                case "narrative_preserve" -> rules[2]++;
                case "ambivalent_downgrade" -> rules[3]++;
                default -> fail(id + ": unknown rule " + result.rule());
            }
        }
        assertTrue("base vectors", rules[0] >= 30);
        assertTrue("quiet_suppress vectors", rules[1] >= 10);
        assertTrue("narrative_preserve vectors", rules[2] >= 5);
        assertTrue("ambivalent_downgrade vectors", rules[3] >= 2);
        assertTrue("IGNORE decisions covered", decisions[IGNORE] > 0);
        assertTrue("SILENT_EMBODIED decisions covered", decisions[SILENT] > 0);
        assertTrue("SPEAK decisions covered", decisions[SPEAK] > 0);
    }

    @Test public void quietSuppressionIgnoresQuietStreamsButNarrativeWinsOverQuietRule() throws Exception {
        JSONArray vectors = load().getJSONArray("vectors");
        int checked = 0;
        for (int n = 0; n < vectors.length(); n++) {
            JSONObject v = vectors.getJSONObject(n);
            if (!"quiet_suppress".equals(v.getString("rule"))) continue;
            float[] x = floats(v.getJSONArray("x"), 22);
            var f = SpontaneousSpeechGate.Features.fromVector(x);
            var r = HybridSpontaneousSpeechPolicy.infer(f);
            assertEquals("quiet stream must be IGNORE", SpontaneousSpeechGate.Decision.IGNORE, r.decision());
            checked++;
        }
        assertTrue(checked >= 10);

        // Use a fixture vector produced by the Python reference with rule "narrative_preserve":
        // explicit payoff/prediction/correction in a clear window that the base MLP did not SPEAK on.
        float[] narrative = null;
        for (int n = 0; n < vectors.length(); n++) {
            JSONObject v = vectors.getJSONObject(n);
            if ("narrative_preserve".equals(v.getString("rule"))) {
                narrative = floats(v.getJSONArray("x"), 22);
                break;
            }
        }
        assertNotNull("fixture must contain a narrative_preserve vector", narrative);
        var f = SpontaneousSpeechGate.Features.fromVector(narrative);
        var spoken = HybridSpontaneousSpeechPolicy.infer(f);
        assertEquals("narrative payoff with clear window must SPEAK", SpontaneousSpeechGate.Decision.SPEAK,
                spoken.decision());
        assertEquals("narrative_preserve", spoken.rule());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, spoken.hint());
        assertTrue(spoken.shouldCallApi());
        assertNotEquals("base MLP did not SPEAK", SpontaneousSpeechGate.Decision.SPEAK, spoken.baseDecision());
        // Removing the narrative flag removes the override (rule falls back to base).
        float[] noNarrative = narrative.clone();
        noNarrative[9] = 0f; noNarrative[10] = 0f; noNarrative[11] = 0f;
        assertNotEquals("without narrative the hybrid must not use narrative_preserve", "narrative_preserve",
                HybridSpontaneousSpeechPolicy.infer(SpontaneousSpeechGate.Features.fromVector(noNarrative)).rule());
    }

    @Test public void hardSafetyBlocksAreNeverConvertedToSpeakByHybridRules() throws Exception {
        JSONArray vectors = load().getJSONArray("vectors");
        for (int n = 0; n < vectors.length(); n++) {
            float[] x = floats(vectors.getJSONObject(n).getJSONArray("x"), 22);
            var f = SpontaneousSpeechGate.Features.fromVector(x);
            var r = HybridSpontaneousSpeechPolicy.infer(f);
            if (x[20] > 0.5f) {
                assertEquals("duplicate evidence must stay IGNORE", SpontaneousSpeechGate.Decision.IGNORE, r.decision());
            }
            if (x[12] > 0.5f || x[20] > 0.5f || x[21] < 0.15f) {
                assertNotEquals("hard-blocked scene must never become SPEAK", SpontaneousSpeechGate.Decision.SPEAK,
                        r.decision());
                assertFalse(r.shouldCallApi());
            }
        }
        // Even an explicit narrative payoff cannot become SPEAK while the user is speaking, duplicate or out of budget.
        for (int blocked = 0; blocked < 3; blocked++) {
            float user = blocked == 0 ? 1f : 0f, dup = blocked == 1 ? 1f : 0f, budget = blocked == 2 ? 0.1f : 0.85f;
            var f = vector(0.1f, 0.05f, 0f, 0f, 0f, 0.5f, 0.3f, 0.4f, 0.2f, 1f, 0f, 0f,
                    user, 0.05f, 1f, 0f, 0f, 0.9f, 0f, 1f, dup, budget);
            var r = HybridSpontaneousSpeechPolicy.infer(f);
            assertNotEquals("blocked narrative must not SPEAK (case " + blocked + ")", SpontaneousSpeechGate.Decision.SPEAK,
                    r.decision());
            if (dup > 0.5f) assertEquals("duplicate guard precedence", SpontaneousSpeechGate.Decision.IGNORE, r.decision());
        }
    }

    @Test public void ambivalentDowngradeNeverSpeaksAndDependsOnEmbodiedReady() throws Exception {
        JSONArray vectors = load().getJSONArray("vectors");
        boolean sawSilent = false, sawIgnore = false;
        for (int n = 0; n < vectors.length(); n++) {
            JSONObject v = vectors.getJSONObject(n);
            if (!"ambivalent_downgrade".equals(v.getString("rule"))) continue;
            float[] x = floats(v.getJSONArray("x"), 22);
            var f = SpontaneousSpeechGate.Features.fromVector(x);
            var r = HybridSpontaneousSpeechPolicy.infer(f);
            assertNotEquals("ambivalent high-valence must not SPEAK", SpontaneousSpeechGate.Decision.SPEAK, r.decision());
            if (x[19] > 0.5f) {
                assertEquals("embodiedReady=1 downgrades to SILENT_EMBODIED", SpontaneousSpeechGate.Decision.SILENT_EMBODIED,
                        r.decision());
                assertNotEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, r.hint());
                sawSilent = true;
            } else {
                assertEquals("embodiedReady=0 downgrades to IGNORE", SpontaneousSpeechGate.Decision.IGNORE, r.decision());
                assertEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, r.hint());
                sawIgnore = true;
            }
            // Flipping embodiedReady must never make the candidate SPEAK (base MLP also reads the feature,
            // so the resulting rule may legitimately fall back to "base").
            float[] flipped = x.clone();
            flipped[19] = flipped[19] > 0.5f ? 0f : 1f;
            var rf = HybridSpontaneousSpeechPolicy.infer(SpontaneousSpeechGate.Features.fromVector(flipped));
            assertNotEquals(SpontaneousSpeechGate.Decision.SPEAK, rf.decision());
            assertTrue("flipped rule is either base or ambivalent_downgrade",
                    "base".equals(rf.rule()) || "ambivalent_downgrade".equals(rf.rule()));
        }
        assertTrue("fixture must cover the SILENT variant", sawSilent);
        assertTrue("fixture must cover the IGNORE variant", sawIgnore);
    }

    @Test public void selectHintUsesContextOrderTenseDialogueReadingSurpriseEmpathyPresence() {
        // tense > everything
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.9f, 0.9f, 0.9f, 0.9f, 0.9f,
                        0f, 0f, 0f, 0f, 0.6f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)));
        // dialogue listening beats reading and surprise
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.6f, 0.9f, 0.9f, 0.9f, 0.9f,
                        0f, 0f, 0f, 0f, 0.1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)));
        // reading beats surprise (Phase 4 fix for QUIET_EMPATHY misassignment / surprise bias)
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.1f, 0.9f, 0.9f, 0.9f, 0.9f,
                        0f, 0f, 0f, 0f, 0.1f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)));
        // surprise on high expectation gap / arousal
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.1f, 0.4f, 0.8f, 0.3f, 0.2f,
                        0f, 0f, 0f, 0f, 0.1f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 1f)));
        // strong empathic emotion -> quiet empathy
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.1f, 0.6f, 0.3f, 0.6f, 0.2f,
                        0f, 0f, 0f, 0f, 0.1f, 0f, 1f, 0f, 0f, 0f, 1f, 0f, 1f)));
        // otherwise quiet presence (no visible clip; idle path owns blink/breath/gaze)
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE,
                HybridSpontaneousSpeechPolicy.selectHint(vector(0f, 0f, 0f, 0f, 0.1f, 0.2f, 0.3f, 0.2f, 0.2f,
                        0f, 0f, 0f, 0f, 0.1f, 0f, 0f, 0f, 0f, 0f, 1f, 0f, 1f)));
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, HybridSpontaneousSpeechPolicy.selectHint(null));
    }

    @Test public void nullFeaturesFailClosedToIgnore() {
        var r = HybridSpontaneousSpeechPolicy.infer(null);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, r.decision());
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, r.baseDecision());
        assertEquals("null_input", r.rule());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.NONE, r.hint());
        assertFalse(r.shouldCallApi());
        assertNotNull(r.baseProbs());
        assertEquals(3, r.baseProbs().length);
    }
}
