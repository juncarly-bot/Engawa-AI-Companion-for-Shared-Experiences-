package dev.muse.plus;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 14 Python <-> Java parity of the canonical 22-feature mapping (Python reference
 * engawa/tools/phase14/feature_parity_reference.py -> feature_parity_vectors.json).
 */
public class FeatureParityTest {
    private static JSONArray cases() throws Exception {
        String text = null;
        try (InputStream in = FeatureParityTest.class.getClassLoader()
                .getResourceAsStream("phase14/feature_parity_vectors.json")) {
            if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (text == null) {
            text = new String(Files.readAllBytes(Path.of("src/test/resources/phase14/feature_parity_vectors.json")),
                    StandardCharsets.UTF_8);
        }
        return new JSONObject(text).getJSONArray("cases");
    }

    private static OccAppraisal.Reading reading(JSONObject o, long now) {
        if (o == null) return null;
        return new OccAppraisal.Reading("e", "neutral", "", Map.of(),
                o.optDouble("intensity", 0.0), o.optDouble("valence", 0.0), o.optDouble("arousal", 0.0),
                0.0, o.optDouble("expectation_gap", 0.0), 0.0,
                o.optBoolean("foreshadow_payoff", false), o.optBoolean("prediction_hit", false),
                o.optBoolean("prediction_miss", false), o.optBoolean("correction", false), now);
    }

    private static Stage8GateSignals signals(JSONObject o, long now) {
        if (o == null) return null;
        return new Stage8GateSignals(
                (float) o.optDouble("visual_event_score", 0.0),
                (float) o.optDouble("scene_transition", 0.0),
                (float) o.optDouble("audio_cue_conf", 0.0),
                (float) o.optDouble("audio_available", 0.0),
                (float) o.optDouble("media_dialogue", 0.0),
                o.optString("visual_source", "none"), o.optString("scene_source", "none"),
                o.optString("audio_source", "none"), now, now, false);
    }

    @Test public void javaMatchesPythonReferenceForAllFeatureCases() throws Exception {
        JSONArray cases = cases();
        assertTrue("fixture must contain a thorough case set", cases.length() >= 20);
        double maxErr = 0.0;
        for (int n = 0; n < cases.length(); n++) {
            JSONObject c = cases.getJSONObject(n);
            String name = c.getString("name");
            JSONObject in = c.getJSONObject("input");
            JSONObject sj = in.optJSONObject("situation");
            ContextEngine.Situation situation = null;
            if (!in.isNull("situation") && sj != null) {
                situation = new ContextEngine.Situation(0L, "", sj.optString("activity", ""), 0, false,
                        List.of(), 0, 0, sj.optBoolean("user_speaking", false), false,
                        sj.optBoolean("tense", false), false, sj.optLong("since_utterance", -1L),
                        0L, -1L, sj.optInt("recent_utterances", 0), Map.of(), List.of());
            }
            Stage8GateSignals sig = in.isNull("stage8") ? null : signals(in.optJSONObject("stage8"), 1_000L);
            OccAppraisal.Reading occ = in.isNull("occ") ? null : reading(in.optJSONObject("occ"), 1_000L);
            var features = SpontaneousSpeechIntegration.features(situation, sig,
                    in.getBoolean("budget_available"), (float) in.optDouble("remaining_budget_fraction", -1.0),
                    in.optBoolean("prefer_silent", false), in.optBoolean("embodied_ready", false),
                    in.optBoolean("duplicate_evidence", false), occ, 1_000L);
            JSONArray expected = c.getJSONArray("expected");
            assertEquals(22, expected.length());
            float[] actual = features.toVector();
            for (int i = 0; i < 22; i++) {
                double err = Math.abs(actual[i] - expected.getDouble(i));
                maxErr = Math.max(maxErr, err);
                assertTrue(c.getString("name") + " feature #" + i + " expected=" + expected.getDouble(i)
                        + " actual=" + actual[i] + " err=" + err, err <= 1e-5);
                assertTrue(Float.isFinite(actual[i]) && actual[i] >= 0f && actual[i] <= 1f);
            }
        }
        System.out.printf("feature parity: %d/%d cases, max error %.7f%n", cases.length(), cases.length(), maxErr);
    }

    @Test public void nanAndInfinityAreSanitizedFailClosedInJava() {
        Stage8GateSignals sig = new Stage8GateSignals(Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY,
                1f, Float.NaN, "raw-text-not-a-source", null, "bogus", -9L, -3L, false);
        assertEquals(0f, sig.visualEventScore(), 0f);
        assertEquals(0f, sig.sceneTransition(), 0f);
        assertEquals(0f, sig.audioCueConf(), 0f);
        assertEquals(0f, sig.mediaDialogue(), 0f);
        assertEquals("none", sig.visualSource());
        assertEquals("none", sig.sceneSource());
        assertEquals("none", sig.audioSource());
        assertEquals(0L, sig.capturedAtMs());
        assertEquals(0L, sig.sampledAtMs());

        var s = new ContextEngine.Situation(0L, "", "動画", 0, false, List.of(), 0, 0,
                false, false, false, false, 10_000L, 0L, -1L, 1, Map.of(), List.of());
        var occNan = new OccAppraisal.Reading("e", "neutral", "", Map.of(), Double.NaN, Double.POSITIVE_INFINITY,
                Double.NEGATIVE_INFINITY, 0.0, Double.NaN, 0.0, false, false, false, false, 1_000L);
        var f = SpontaneousSpeechIntegration.features(s, sig, true, Float.NaN, false, true, false, occNan, 1_000L);
        for (float v : f.toVector()) {
            assertTrue("feature must be finite and clamped: " + v, Float.isFinite(v) && v >= 0f && v <= 1f);
        }
        assertEquals(0f, f.occIntensity(), 0f);
        assertEquals(0f, f.occArousal(), 0f);
        assertEquals(0f, f.occValenceAbs(), 0f);
        assertEquals(0f, f.expectationGap(), 0f);
        assertEquals("NaN budget fraction -> 0 (fail-closed clamp)", 0f, f.budgetOk(), 0f);
    }
}
