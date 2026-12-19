package dev.engawa.policy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * JVM verification test:
 *  1. Exact Python <-> Java numerical parity on 32 exported vectors (max error < 1e-4, 32/32 label match)
 *  2. Deterministic safety invariants (user speaking, duplicate evidence, budget exhausted)
 *  3. Shadow-mode rollout isolation (returns legacy decision, tracks avoided API calls)
 *  4. 24-hour virtual co-viewing benchmark (17,280 events @ 5s interval): latency p50/p95/p99 & API savings
 */
public final class SpontaneousSpeechGateTest {
    public static void main(String[] args) throws Exception {
        Path parityPath = Path.of(args.length > 0 ? args[0] : "java_parity_vectors.json");
        verifyParity(parityPath);
        verifySafetyInvariants();
        verifyShadowMode();
        run24HourBenchmark();
        System.out.println("ALL JAVA TESTS PASSED");
    }

    private static void verifyParity(Path path) throws Exception {
        String json = Files.readString(path);
        Pattern entryPat = Pattern.compile(
            "\"x\"\\s*:\\s*\\[([^\\]]+)\\].*?\"probs_guard\"\\s*:\\s*\\[([^\\]]+)\\].*?\"pred\"\\s*:\\s*(\\d+)",
            Pattern.DOTALL
        );
        Matcher m = entryPat.matcher(json);
        int count = 0;
        double maxErr = 0.0;
        while (m.find()) {
            float[] x = parseFloatArray(m.group(1));
            float[] expectedP = parseFloatArray(m.group(2));
            int expectedPred = Integer.parseInt(m.group(3));

            SpontaneousSpeechGate.Outcome out = SpontaneousSpeechGate.inferDistilled(SpontaneousSpeechGate.Features.fromVector(x));
            if (out.decision().ordinal() != expectedPred) {
                throw new AssertionError("Parity label mismatch at #" + count + ": got " + out.decision().ordinal() + " expected " + expectedPred);
            }
            for (int i = 0; i < 3; i++) {
                double err = Math.abs(out.probs()[i] - expectedP[i]);
                if (err > maxErr) maxErr = err;
                if (err > 1e-4) {
                    throw new AssertionError("Parity prob mismatch at #" + count + " class " + i + ": err=" + err);
                }
            }
            count++;
        }
        if (count != 32) throw new AssertionError("Expected 32 parity vectors, parsed " + count);
        System.out.printf("PASS parity: %d/32 exact label matches, max |p_java - p_py| = %.7f%n", count, maxErr);
    }

    private static float[] parseFloatArray(String csv) {
        String[] parts = csv.trim().split("\\s*,\\s*");
        float[] res = new float[parts.length];
        for (int i = 0; i < parts.length; i++) res[i] = Float.parseFloat(parts[i]);
        return res;
    }

    private static void verifySafetyInvariants() {
        // 1. User speaking during peak payoff -> NEVER SPEAK
        SpontaneousSpeechGate.Features userSpk = new SpontaneousSpeechGate.Features(
            0.95f, 0.8f, 0.9f, 1f, 0.1f,
            0.95f, 0.9f, 0.9f, 0.9f, 1f, 1f, 0f,
            1f, 0.1f, 1f, 0f, 0f, 1f, 0f,
            1f, 0f, 0.95f
        );
        if (SpontaneousSpeechGate.inferDistilled(userSpk).shouldCallApi()) {
            throw new AssertionError("Safety violation: spoke while user speaking");
        }

        // 2. Duplicate evidence -> ALWAYS IGNORE
        SpontaneousSpeechGate.Features dup = new SpontaneousSpeechGate.Features(
            0.95f, 0.8f, 0.9f, 1f, 0.0f,
            0.95f, 0.9f, 0.9f, 0.9f, 1f, 1f, 0f,
            0f, 0.0f, 0f, 1f, 0f, 1f, 0f,
            1f, 1f, 0.95f
        );
        if (SpontaneousSpeechGate.inferDistilled(dup).decision() != SpontaneousSpeechGate.Decision.IGNORE) {
            throw new AssertionError("Safety violation: non-IGNORE on duplicate evidence");
        }

        // 3. Budget exhausted -> NEVER SPEAK, downgrade to SILENT_EMBODIED
        SpontaneousSpeechGate.Features noBudget = new SpontaneousSpeechGate.Features(
            0.9f, 0.7f, 0.8f, 1f, 0.0f,
            0.9f, 0.8f, 0.8f, 0.8f, 1f, 0f, 0f,
            0f, 0.1f, 1f, 0f, 0f, 1f, 0f,
            1f, 0f, 0.05f
        );
        SpontaneousSpeechGate.Outcome outBudget = SpontaneousSpeechGate.inferDistilled(noBudget);
        if (outBudget.shouldCallApi() || !outBudget.shouldEmbodySilently()) {
            throw new AssertionError("Expected SILENT_EMBODIED when budget exhausted, got " + outBudget.decision());
        }

        // 4. Tense anime climax -> SILENT_EMBODIED with ATTENTIVE_TENSE hint
        SpontaneousSpeechGate.Features tense = new SpontaneousSpeechGate.Features(
            0.88f, 0.6f, 0.85f, 1f, 0.65f,
            0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.9f
        );
        SpontaneousSpeechGate.Outcome outTense = SpontaneousSpeechGate.inferDistilled(tense);
        if (outTense.decision() != SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                || outTense.embodiedHint() != SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE) {
            throw new AssertionError("Expected SILENT_EMBODIED/ATTENTIVE_TENSE on tense climax, got " + outTense);
        }
        System.out.println("PASS safety invariants: user_speaking, duplicate_evidence, budget_exhausted, tense_anime_silence");
    }

    private static void verifyShadowMode() {
        SpontaneousSpeechGate.resetShadowCounters();
        SpontaneousSpeechGate.Features tense = new SpontaneousSpeechGate.Features(
            0.85f, 0.6f, 0.8f, 1f, 0.7f,
            0.8f, 0.85f, 0.7f, 0.4f, 0f, 0f, 0f,
            0f, 0.9f, 1f, 0f, 0f, 0.9f, 0.1f,
            1f, 0f, 0.9f
        );
        SpontaneousSpeechGate.Decision legacy = SpontaneousSpeechGate.legacyHeuristic(tense);
        SpontaneousSpeechGate.Outcome shadow = SpontaneousSpeechGate.evaluate(tense, SpontaneousSpeechGate.Mode.SHADOW, legacy);
        if (shadow.decision() != legacy || SpontaneousSpeechGate.shadowCalls() != 1 || SpontaneousSpeechGate.shadowAvoidedApi() != 1) {
            throw new AssertionError("Shadow mode contract mismatch: " + shadow);
        }
        System.out.println("PASS shadow mode: preserved legacy decision while counting avoided API call");
    }

    private static void run24HourBenchmark() {
        final int events = 17280; // 24h at 1 event per 5s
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
                rng.nextFloat() < 0.10f ? 0.05f : 0.85f
            ));
        }

        // Warmup JVM JIT
        for (int i = 0; i < 2000; i++) {
            SpontaneousSpeechGate.inferDistilled(stream.get(i % events));
        }

        long[] nanos = new long[events];
        int legacyApi = 0, distApi = 0, distSilent = 0, distIgnore = 0, violations = 0;
        for (int i = 0; i < events; i++) {
            SpontaneousSpeechGate.Features f = stream.get(i);
            if (SpontaneousSpeechGate.legacyHeuristic(f) == SpontaneousSpeechGate.Decision.SPEAK) legacyApi++;
            long t0 = System.nanoTime();
            SpontaneousSpeechGate.Outcome out = SpontaneousSpeechGate.inferDistilled(f);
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
        if (violations > 0) throw new AssertionError("24h safety violations: " + violations);
        Arrays.sort(nanos);
        double p50Us = nanos[events / 2] / 1000.0;
        double p95Us = nanos[(int) (events * 0.95)] / 1000.0;
        double p99Us = nanos[(int) (events * 0.99)] / 1000.0;
        double apiReductionPct = 100.0 * (legacyApi - distApi) / Math.max(1, legacyApi);
        System.out.printf(
            "PASS 24h benchmark (%d events): p50=%.2fus p95=%.2fus p99=%.2fus | legacyAPI=%d -> distilledAPI=%d (%.1f%% reduction) | silentEmbodied=%d ignore=%d violations=%d%n",
            events, p50Us, p95Us, p99Us, legacyApi, distApi, apiReductionPct, distSilent, distIgnore, violations
        );
    }
}
