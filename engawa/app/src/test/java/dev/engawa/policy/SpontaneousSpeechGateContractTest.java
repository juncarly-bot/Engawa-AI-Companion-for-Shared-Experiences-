package dev.engawa.policy;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import org.json.JSONArray;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * JVM contract checks for the distilled 3-way spontaneous speech gate:
 *  1. Python <-> Java numerical parity on the 32 exported vectors (label exact, |dp| &lt;= 1e-4)
 *  2. Deterministic hard-safety invariants (user speaking, duplicate evidence, budget exhausted, tense scene)
 *  3. LEGACY/SHADOW rollout isolation: LEGACY does no inference/counters; SHADOW returns the legacy decision
 *     and only increments shadowCalls/shadowAgree/shadowAvoidedApi
 *  4. Deterministic 24-hour virtual benchmark (17,280 events @ 5 s): zero safety violations and API reduction
 */
public class SpontaneousSpeechGateContractTest {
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
    private static final float[] QUIET = {
            0.1f, 0.05f, 0.0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 0f, 0f,
            0f, 0f, 0f, 0f, 0f, 1f, 0f,
            1f, 0f, 0.85f};

    private static SpontaneousSpeechGate.Features feat(float... values) {
        return SpontaneousSpeechGate.Features.fromVector(values);
    }

    private static JSONArray parityVectors() throws Exception {
        String text = null;
        try (InputStream in = SpontaneousSpeechGateContractTest.class.getClassLoader()
                .getResourceAsStream("java_parity_vectors.json")) {
            if (in != null) text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        if (text == null) text = new String(Files.readAllBytes(Path.of("src/test/resources/java_parity_vectors.json")), StandardCharsets.UTF_8);
        return new JSONArray(text);
    }

    @Test public void javaMatchesPythonDistillationOnAll32Vectors() throws Exception {
        JSONArray vectors = parityVectors();
        assertEquals("expected 32 exported parity vectors", 32, vectors.length());
        double maxError = 0.0;
        for (int n = 0; n < vectors.length(); n++) {
            var entry = vectors.getJSONObject(n);
            JSONArray xs = entry.getJSONArray("x");
            JSONArray ps = entry.getJSONArray("probs_guard");
            float[] x = new float[22];
            float[] expected = new float[3];
            assertEquals(22, xs.length());
            assertEquals(3, ps.length());
            for (int i = 0; i < 22; i++) x[i] = (float) xs.getDouble(i);
            for (int i = 0; i < 3; i++) expected[i] = (float) ps.getDouble(i);
            int expectedPred = Integer.parseInt(entry.get("pred").toString());

            SpontaneousSpeechGate.Outcome out = SpontaneousSpeechGate.inferDistilled(feat(x));
            assertEquals("label mismatch at vector #" + n, expectedPred, out.decision().ordinal());
            for (int c = 0; c < 3; c++) {
                double err = Math.abs(out.probs()[c] - expected[c]);
                maxError = Math.max(maxError, err);
                assertTrue("probability mismatch at vector #" + n + " class " + c + ": err=" + err, err <= 1e-4);
            }
        }
        System.out.printf("parity: 32/32 label matches, max |p_java - p_py| = %.7f%n", maxError);
    }

    @Test public void safetyGuardsNeverViolateUserSpeakingDuplicateBudgetOrTenseEtiquette() {
        // 1. User speaking during peak payoff -> never SPEAK.
        var userSpk = feat(0.95f, 0.8f, 0.9f, 1f, 0.1f, 0.95f, 0.9f, 0.9f, 0.9f, 1f, 1f, 0f,
                1f, 0.1f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0.95f);
        assertFalse("must never SPEAK while user speaking", SpontaneousSpeechGate.inferDistilled(userSpk).shouldCallApi());

        // 2. Duplicate evidence -> always IGNORE via deterministic guard.
        var dup = feat(0.95f, 0.8f, 0.9f, 1f, 0.0f, 0.95f, 0.9f, 0.9f, 0.9f, 1f, 1f, 0f,
                0f, 0.0f, 0f, 1f, 0f, 1f, 0f, 1f, 1f, 0.95f);
        var dupOut = SpontaneousSpeechGate.inferDistilled(dup);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, dupOut.decision());
        assertTrue("hard guard must be flagged", dupOut.guardTriggered());
        assertEquals("guard_duplicate_evidence", dupOut.reasonCode());

        // 3. Budget exhausted -> never SPEAK; downgraded to SILENT_EMBODIED when ready.
        var noBudget = feat(0.9f, 0.7f, 0.8f, 1f, 0.0f, 0.9f, 0.8f, 0.8f, 0.8f, 1f, 0f, 0f,
                0f, 0.1f, 1f, 0f, 0f, 1f, 0f, 1f, 0f, 0.05f);
        var budgetOut = SpontaneousSpeechGate.inferDistilled(noBudget);
        assertFalse(budgetOut.shouldCallApi());
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, budgetOut.decision());

        // 4. Tense anime climax -> SILENT_EMBODIED with ATTENTIVE_TENSE hint (legacy heuristic says SPEAK).
        var tenseOut = SpontaneousSpeechGate.inferDistilled(feat(TENSE));
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, tenseOut.decision());
        assertEquals(SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE, tenseOut.embodiedHint());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, SpontaneousSpeechGate.legacyHeuristic(feat(TENSE)));
    }

    @Test public void legacyModeDoesNoInferenceAndMovesNoShadowCounters() {
        SpontaneousSpeechGate.resetShadowCounters();
        var features = feat(TENSE);
        for (var legacy : SpontaneousSpeechGate.Decision.values()) {
            var outcome = SpontaneousSpeechGate.evaluate(features, SpontaneousSpeechGate.Mode.LEGACY, legacy);
            assertEquals("LEGACY returns the supplied decision unchanged", legacy, outcome.decision());
            assertEquals(SpontaneousSpeechGate.Mode.LEGACY, outcome.mode());
            assertEquals("legacy_mode", outcome.reasonCode());
            assertFalse(outcome.guardTriggered());
            assertArrayEquals(new float[]{0f, 0f, 0f}, outcome.probs(), 0f);
        }
        assertEquals(0, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(0, SpontaneousSpeechGate.shadowAvoidedApi());
    }

    @Test public void shadowModeReturnsLegacyDecisionAndRecordsOnlyNumericCounters() {
        SpontaneousSpeechGate.resetShadowCounters();
        var tense = feat(TENSE);
        var payoff = feat(PAYOFF);
        var quiet = feat(QUIET);

        // Distilled predictions (fixed contract): tense=silent, payoff=speak, quiet=ignore.
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, SpontaneousSpeechGate.inferDistilled(tense).decision());
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, SpontaneousSpeechGate.inferDistilled(payoff).decision());
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechGate.inferDistilled(quiet).decision());

        // Legacy says SPEAK on tense: distilled avoids the API, but the returned/authoritative decision is legacy SPEAK.
        var first = SpontaneousSpeechGate.evaluate(tense, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.SPEAK);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, first.decision());
        assertEquals(SpontaneousSpeechGate.Mode.SHADOW, first.mode());
        assertTrue(first.reasonCode().startsWith("shadow:"));
        assertArrayEquals(SpontaneousSpeechGate.inferDistilled(tense).probs(), first.probs(), 0f);
        assertEquals(1, SpontaneousSpeechGate.shadowCalls());
        assertEquals(0, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());

        // Both say SPEAK: agreement recorded, no avoided API.
        var second = SpontaneousSpeechGate.evaluate(payoff, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.SPEAK);
        assertEquals(SpontaneousSpeechGate.Decision.SPEAK, second.decision());
        assertEquals(2, SpontaneousSpeechGate.shadowCalls());
        assertEquals(1, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());

        // Both say IGNORE: agreement recorded; legacy non-SPEAK never counts as avoided API.
        var third = SpontaneousSpeechGate.evaluate(quiet, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.IGNORE);
        assertEquals(SpontaneousSpeechGate.Decision.IGNORE, third.decision());
        assertEquals(3, SpontaneousSpeechGate.shadowCalls());
        assertEquals(2, SpontaneousSpeechGate.shadowAgree());
        assertEquals(1, SpontaneousSpeechGate.shadowAvoidedApi());
    }

    @Test public void twentyFourHourVirtualBenchmarkHasZeroSafetyViolationsAndLargeApiReduction() {
        final int events = 17_280; // 24 h at one decision every 5 s
        Random rng = new Random(20261219L);
        List<SpontaneousSpeechGate.Features> stream = new ArrayList<>(events);
        for (int i = 0; i < events; i++) {
            float act = rng.nextFloat();
            float vid = act < 0.4f ? 1f : 0f;
            float gam = (act >= 0.4f && act < 0.7f) ? 1f : 0f;
            float read = (act >= 0.7f && act < 0.9f) ? 1f : 0f;
            float audioAvail = (read > 0.5f || rng.nextFloat() < 0.15f) ? 0f : 1f;
            stream.add(new SpontaneousSpeechGate.Features(
                    rng.nextFloat(), rng.nextFloat(), audioAvail > 0.5f ? rng.nextFloat() : 0f, audioAvail,
                    audioAvail > 0.5f && vid > 0.5f && rng.nextFloat() < 0.4f ? 0.7f : 0.1f,
                    rng.nextFloat(), rng.nextFloat(), rng.nextFloat(), rng.nextFloat() * 0.8f,
                    rng.nextFloat() < 0.08f ? 1f : 0f, rng.nextFloat() < 0.07f ? 1f : 0f, rng.nextFloat() < 0.04f ? 1f : 0f,
                    rng.nextFloat() < 0.10f ? 1f : 0f, rng.nextFloat() < 0.25f ? 0.85f : 0.1f,
                    vid, gam, read, rng.nextFloat(), rng.nextFloat() * 0.8f,
                    rng.nextFloat() < 0.85f ? 1f : 0f, rng.nextFloat() < 0.08f ? 1f : 0f,
                    rng.nextFloat() < 0.10f ? 0.05f : 0.85f));
        }

        // Warm up the JIT exactly like the standalone Java benchmark.
        for (int i = 0; i < 2000; i++) SpontaneousSpeechGate.inferDistilled(stream.get(i % events));

        long[] nanos = new long[events];
        int legacyApi = 0, distApi = 0, distSilent = 0, distIgnore = 0, violations = 0;
        for (int i = 0; i < events; i++) {
            var f = stream.get(i);
            if (SpontaneousSpeechGate.legacyHeuristic(f) == SpontaneousSpeechGate.Decision.SPEAK) legacyApi++;
            long t0 = System.nanoTime();
            var out = SpontaneousSpeechGate.inferDistilled(f);
            nanos[i] = System.nanoTime() - t0;
            if (out.decision() == SpontaneousSpeechGate.Decision.SPEAK) {
                distApi++;
                if (f.userSpeaking() > 0.5f || f.evidenceDuplicate() > 0.5f || f.budgetOk() < 0.15f) violations++;
            } else if (out.decision() == SpontaneousSpeechGate.Decision.SILENT_EMBODIED) {
                distSilent++;
            } else {
                distIgnore++;
            }
        }
        assertEquals("no unsafe SPEAK allowed", 0, violations);
        assertTrue("distilled gate must cut API calls: legacy=" + legacyApi + " distilled=" + distApi, distApi < legacyApi);
        double apiReductionPct = 100.0 * (legacyApi - distApi) / Math.max(1, legacyApi);
        assertTrue("expected > 80% synthetic API reduction, got " + apiReductionPct, apiReductionPct > 80.0);
        Arrays.sort(nanos);
        double p50Us = nanos[events / 2] / 1000.0;
        double p95Us = nanos[(int) (events * 0.95)] / 1000.0;
        double p99Us = nanos[(int) (events * 0.99)] / 1000.0;
        System.out.printf(
                "virtual 24h benchmark (%d events): p50=%.2fus p95=%.2fus p99=%.2fus | legacyAPI=%d -> distilledAPI=%d (%.1f%% reduction) | silentEmbodied=%d ignore=%d violations=%d%n",
                events, p50Us, p95Us, p99Us, legacyApi, distApi, apiReductionPct, distSilent, distIgnore, violations);
    }
}
