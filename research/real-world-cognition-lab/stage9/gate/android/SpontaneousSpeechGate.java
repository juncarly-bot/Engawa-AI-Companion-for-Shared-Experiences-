package dev.engawa.policy;

import java.util.concurrent.atomic.AtomicLong;

/**
 * Distilled 3-way Spontaneous Speech Gate (Android-portable, zero external dependencies).
 *
 * <p>Decides on-device BEFORE calling DeepSeek whether an event should:
 * <ul>
 *   <li>{@link Decision#IGNORE}: stay completely quiet (low salience, duplicate evidence, cooldown).</li>
 *   <li>{@link Decision#SILENT_EMBODIED}: $0 / 0ms non-verbal embodied reaction via EmbodiedBody
 *       (tense anime immersion, media dialogue, reading focus, pacing/budget guard).</li>
 *   <li>{@link Decision#SPEAK}: consult DeepSeek for spontaneous speech (narrative payoff, prediction,
 *       truth correction, or salient clear window).</li>
 * </ul>
 *
 * <p>Supports {@link Mode#LEGACY}, {@link Mode#SHADOW} (comparison counters only, mirroring
 * {@code JudgementV4Gate}), and {@link Mode#DISTILLED}.</p>
 */
public final class SpontaneousSpeechGate {
    public enum Mode { LEGACY, SHADOW, DISTILLED }
    public enum Decision { IGNORE, SILENT_EMBODIED, SPEAK }
    public enum EmbodiedHint { NONE, ATTENTIVE_TENSE, NOD_LISTENING, QUIET_EMPATHY, SURPRISE_GLANCE, COOLDOWN_PRESENCE }

    public record Features(
        float visualEventScore,
        float sceneTransition,
        float audioCueConf,
        float audioAvailable,
        float mediaDialogue,
        float occIntensity,
        float occArousal,
        float occValenceAbs,
        float expectationGap,
        float foreshadowPayoff,
        float predictionEvent,
        float truthCorrection,
        float userSpeaking,
        float tenseScene,
        float activityVideo,
        float activityGame,
        float activityReading,
        float recencyNorm,
        float utteranceLoad10m,
        float embodiedReady,
        float evidenceDuplicate,
        float budgetOk
    ) {
        public float[] toVector() {
            return new float[] {
                visualEventScore, sceneTransition, audioCueConf, audioAvailable, mediaDialogue,
                occIntensity, occArousal, occValenceAbs, expectationGap, foreshadowPayoff, predictionEvent, truthCorrection,
                userSpeaking, tenseScene, activityVideo, activityGame, activityReading, recencyNorm, utteranceLoad10m,
                embodiedReady, evidenceDuplicate, budgetOk
            };
        }

        public static Features fromVector(float[] v) {
            if (v == null || v.length != SpontaneousSpeechGateWeights.IN_DIM) {
                throw new IllegalArgumentException("Expected " + SpontaneousSpeechGateWeights.IN_DIM + " features");
            }
            return new Features(
                v[0], v[1], v[2], v[3], v[4],
                v[5], v[6], v[7], v[8], v[9], v[10], v[11],
                v[12], v[13], v[14], v[15], v[16], v[17], v[18],
                v[19], v[20], v[21]
            );
        }
    }

    public record Outcome(
        Decision decision,
        float[] probs,
        String reasonCode,
        EmbodiedHint embodiedHint,
        Mode mode,
        boolean guardTriggered
    ) {
        public boolean shouldCallApi() { return decision == Decision.SPEAK; }
        public boolean shouldEmbodySilently() { return decision == Decision.SILENT_EMBODIED; }
    }

    // Shadow-mode telemetry counters (numbers-only, privacy-safe)
    private static final AtomicLong shadowCalls = new AtomicLong();
    private static final AtomicLong shadowAgree = new AtomicLong();
    private static final AtomicLong shadowAvoidedApi = new AtomicLong();

    private SpontaneousSpeechGate() {}

    public static void resetShadowCounters() {
        shadowCalls.set(0);
        shadowAgree.set(0);
        shadowAvoidedApi.set(0);
    }

    public static long shadowCalls() { return shadowCalls.get(); }
    public static long shadowAgree() { return shadowAgree.get(); }
    public static long shadowAvoidedApi() { return shadowAvoidedApi.get(); }

    /**
     * Evaluate gate under requested rollout mode.
     * In {@link Mode#LEGACY} and {@link Mode#SHADOW}, returns {@code legacyDecision} so existing behavior is preserved.
     */
    public static Outcome evaluate(Features f, Mode mode, Decision legacyDecision) {
        Mode m = mode == null ? Mode.LEGACY : mode;
        if (m == Mode.LEGACY) {
            return new Outcome(legacyDecision, new float[]{0f, 0f, 0f}, "legacy_mode",
                legacyDecision == Decision.SILENT_EMBODIED ? EmbodiedHint.COOLDOWN_PRESENCE : EmbodiedHint.NONE,
                Mode.LEGACY, false);
        }
        Outcome distilled = inferDistilled(f);
        if (m == Mode.SHADOW) {
            shadowCalls.incrementAndGet();
            if (distilled.decision == legacyDecision) shadowAgree.incrementAndGet();
            if (legacyDecision == Decision.SPEAK && distilled.decision != Decision.SPEAK) {
                shadowAvoidedApi.incrementAndGet();
            }
            return new Outcome(legacyDecision, distilled.probs, "shadow:" + distilled.reasonCode,
                distilled.embodiedHint, Mode.SHADOW, distilled.guardTriggered);
        }
        return distilled;
    }

    /** Direct distilled inference (627-param 2-layer MLP + temperature scaling + deterministic safety guard). */
    public static Outcome inferDistilled(Features f) {
        float[] x = f.toVector();
        float[] probs = forwardMlp(x);

        int pred = argmax(probs);
        boolean guardTriggered = false;
        String reason;

        // Deterministic Hard Safety Guard (zero-violation guarantee)
        if (f.evidenceDuplicate > 0.5f) {
            probs[0] = 1.0f; probs[1] = 0.0f; probs[2] = 0.0f;
            pred = 0;
            guardTriggered = true;
            reason = "guard_duplicate_evidence";
        } else if (f.userSpeaking > 0.5f && pred == 2) {
            probs[2] = 0.0f;
            float s = probs[0] + probs[1];
            if (s > 0f) { probs[0] /= s; probs[1] /= s; }
            pred = probs[1] >= probs[0] ? 1 : 0;
            guardTriggered = true;
            reason = "guard_user_speaking";
        } else if (f.budgetOk < 0.15f && pred == 2) {
            probs[2] = 0.0f;
            float s = probs[0] + probs[1];
            if (s > 0f) { probs[0] /= s; probs[1] /= s; }
            pred = (f.embodiedReady > 0.5f && probs[1] >= 0.25f) ? 1 : 0;
            guardTriggered = true;
            reason = "guard_budget_or_quiet";
        } else {
            reason = classifyReason(f, pred);
        }

        Decision decision = Decision.values()[pred];
        EmbodiedHint hint = decision == Decision.SILENT_EMBODIED ? pickEmbodiedHint(f) : EmbodiedHint.NONE;
        return new Outcome(decision, probs, reason, hint, Mode.DISTILLED, guardTriggered);
    }

    private static float[] forwardMlp(float[] x) {
        final int inDim = SpontaneousSpeechGateWeights.IN_DIM;
        final int hidDim = SpontaneousSpeechGateWeights.HIDDEN_DIM;
        final int outDim = SpontaneousSpeechGateWeights.OUT_DIM;

        float[] h = new float[hidDim];
        for (int j = 0; j < hidDim; j++) {
            double acc = SpontaneousSpeechGateWeights.B1[j];
            for (int i = 0; i < inDim; i++) {
                acc += (double) x[i] * SpontaneousSpeechGateWeights.W1[i][j];
            }
            h[j] = acc > 0.0 ? (float) acc : 0.0f;
        }

        double[] logits = new double[outDim];
        double maxL = Double.NEGATIVE_INFINITY;
        double invT = 1.0 / SpontaneousSpeechGateWeights.TEMPERATURE;
        for (int k = 0; k < outDim; k++) {
            double acc = SpontaneousSpeechGateWeights.B2[k];
            for (int j = 0; j < hidDim; j++) {
                acc += (double) h[j] * SpontaneousSpeechGateWeights.W2[j][k];
            }
            logits[k] = acc * invT;
            if (logits[k] > maxL) maxL = logits[k];
        }

        float[] probs = new float[outDim];
        double sum = 0.0;
        for (int k = 0; k < outDim; k++) {
            double e = Math.exp(logits[k] - maxL);
            logits[k] = e;
            sum += e;
        }
        for (int k = 0; k < outDim; k++) {
            probs[k] = (float) (logits[k] / sum);
        }
        return probs;
    }

    private static int argmax(float[] p) {
        int best = 0;
        for (int i = 1; i < p.length; i++) {
            if (p[i] > p[best]) best = i;
        }
        return best;
    }

    private static String classifyReason(Features f, int pred) {
        if (pred == 2) {
            if (f.foreshadowPayoff > 0.5f) return "speak_foreshadow_payoff";
            if (f.predictionEvent > 0.5f) return "speak_prediction_outcome";
            if (f.truthCorrection > 0.5f) return "speak_truth_correction";
            return "speak_salient_clear_window";
        }
        if (pred == 1) {
            if (f.tenseScene > 0.55f) return "silent_tense_immersion";
            if (f.mediaDialogue > 0.55f) return "silent_media_dialogue";
            if (f.activityReading > 0.5f) return "silent_reading_focus";
            return "silent_pacing_presence";
        }
        return "ignore_low_salience_or_cooldown";
    }

    private static EmbodiedHint pickEmbodiedHint(Features f) {
        if (f.tenseScene > 0.55f) return EmbodiedHint.ATTENTIVE_TENSE;
        if (f.expectationGap > 0.55f || f.occArousal > 0.70f) return EmbodiedHint.SURPRISE_GLANCE;
        if (f.mediaDialogue > 0.55f) return EmbodiedHint.NOD_LISTENING;
        if (f.activityReading > 0.5f) return EmbodiedHint.QUIET_EMPATHY;
        return EmbodiedHint.COOLDOWN_PRESENCE;
    }

    /** Legacy heuristic reference for shadow/benchmark comparison. */
    public static Decision legacyHeuristic(Features f) {
        if (f.userSpeaking > 0.5f) return Decision.IGNORE;
        float importance = Math.max(f.visualEventScore, f.occIntensity) * 100.0f;
        float novelty = f.sceneTransition * 100.0f;
        int salience = Math.round(importance * 0.7f) + Math.min(20, (int) (novelty / 5.0f));
        int thr = 30 + (f.activityVideo > 0.5f ? 10 : 0);
        if (importance < 18.0f && novelty < 20.0f) return Decision.IGNORE;
        if (f.budgetOk > 0.15f && salience >= thr) return Decision.SPEAK;
        if (importance >= 35.0f) return Decision.SILENT_EMBODIED;
        return Decision.IGNORE;
    }
}
