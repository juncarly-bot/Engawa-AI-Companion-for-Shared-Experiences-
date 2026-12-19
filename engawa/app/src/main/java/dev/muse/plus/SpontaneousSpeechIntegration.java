package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * Phase 13/14 integration glue for the distilled spontaneous-speech policy.
 *
 * <p>Roll-out contract:</p>
 * <ul>
 *   <li>{@link SpontaneousSpeechGate.Mode#LEGACY} is the default and the only mode reachable in release builds.
 *       Nothing is inferred and no counters move; the existing {@link CompanionPolicy.Gate} is untouched.</li>
 *   <li>{@link SpontaneousSpeechGate.Mode#SHADOW} is reachable only from debug builds via the developer
 *       preference {@code spontaneousSpeechGateMode=shadow}. It evaluates the distilled gate for telemetry and
 *       increments only the numeric counters {@code shadowCalls}, {@code shadowAgree}, {@code shadowAvoidedApi};
 *       the returned outcome is diagnostic only and must never feed the pipeline, body, API, memory, OCC state,
 *       budget or cooldowns.</li>
 *   <li>{@code DISTILLED} is deliberately unreachable from preferences; an unknown or unsupported value fails
 *       closed to LEGACY.</li>
 * </ul>
 *
 * <p>Phase 14 canonical 22-feature mapping (STAGE8_ANDROID_INTEGRATION_SPEC.md §6, Python
 * {@code features.py} as source of truth): Stage 8 signals supply the five perception features; Phase 13
 * {@link OccAppraisal#peek(long)} (read-only decay) supplies OCC features; {@link ContextEngine.Situation}
 * supplies user/tense/activity/pacing features; safety/budget flags are injected. Missing Stage 8 signals or
 * null situation degrade fail-closed to zero features; all values are clamped to [0,1], NaN/Inf -> 0.
 * In particular {@code recency_norm = sinceUtterance < 0 ? 1 : clamp(sinceUtterance / 90000 ms)} and
 * {@code activity_reading} covers both "読書" and "勉強". No raw screen/ASR/memory text is read here.</p>
 *
 * <p>State / thread safety: evaluation is stateless (local arrays only) and allocation-bounded; the static
 * shadow counters are AtomicLong. The developer preference read is thread-safe. {@link #resetSession()}
 * resets shadow counters at observation-session boundaries. Output is a diagnostic outcome only (in SHADOW).</p>
 */
final class SpontaneousSpeechIntegration {
    static final String PREF_MODE = "spontaneousSpeechGateMode";
    static final String LEGACY = "legacy", SHADOW = "shadow";

    private SpontaneousSpeechIntegration() {}

    /** Pure mode resolver (also used by JVM tests without Android). Release always fails closed to LEGACY. */
    static SpontaneousSpeechGate.Mode resolveMode(String raw, boolean debugBuild) {
        if (!debugBuild || raw == null) return SpontaneousSpeechGate.Mode.LEGACY;
        return SHADOW.equalsIgnoreCase(raw.strip()) ? SpontaneousSpeechGate.Mode.SHADOW
                : SpontaneousSpeechGate.Mode.LEGACY;
    }

    static SpontaneousSpeechGate.Mode mode(Store store) {
        if (store == null) return SpontaneousSpeechGate.Mode.LEGACY;
        String raw = null;
        try { raw = store.prefs.getString(PREF_MODE, LEGACY); } catch (RuntimeException ignored) {}
        return resolveMode(raw, BuildConfig.DEBUG);
    }

    /** Developer-only switch: debug builds may opt into SHADOW; release builds remain LEGACY. */
    static boolean setDeveloperMode(Store store, SpontaneousSpeechGate.Mode mode) {
        if (store == null || !BuildConfig.DEBUG) return false;
        SpontaneousSpeechGate.Mode next = mode == SpontaneousSpeechGate.Mode.SHADOW
                ? SpontaneousSpeechGate.Mode.SHADOW : SpontaneousSpeechGate.Mode.LEGACY;
        store.prefs.edit().putString(PREF_MODE, next == SpontaneousSpeechGate.Mode.SHADOW ? SHADOW : LEGACY).apply();
        resetSession();
        ShadowEvaluationLog.bumpEpoch();
        try { ShadowEvaluationLog.clearAll(ShadowEvaluationLog.dirFor(store.context())); } catch (RuntimeException ignored) {}
        return true;
    }

    /** Per-observation-session reset (Phase 14): counters return to zero; call on service create/destroy/stop. */
    static void resetSession() {
        SpontaneousSpeechGate.resetShadowCounters();
    }

    /** Existing gate decision mapped to the distilled gate's three-way vocabulary. */
    static SpontaneousSpeechGate.Decision legacyDecision(CompanionPolicy.Gate gate) {
        if (gate == null) return SpontaneousSpeechGate.Decision.IGNORE;
        if (gate.consult()) return SpontaneousSpeechGate.Decision.SPEAK;
        if (gate.local() == CompanionPolicy.Action.EXPRESSION) return SpontaneousSpeechGate.Decision.SILENT_EMBODIED;
        return SpontaneousSpeechGate.Decision.IGNORE;
    }

    /** UT-10: conflict-abstaining frames never allow an API consult from the spontaneous gate. */
    static boolean apiAllowed(SpontaneousSpeechGate.Outcome outcome, PerceptionPacket.Packet packet) {
        return outcome != null && packet != null && outcome.shouldCallApi()
                && !PerceptionIntegration.abstains(packet);
    }

    /** Read-only readiness input for the distilled gate's {@code embodied_ready} feature (unknown -> 0, fail-closed). */
    static boolean embodiedReady(boolean embodiedEnabled, EmbodiedBody engine) {
        if (!embodiedEnabled || engine == null) return false;
        return !engine.isStopped() && !engine.isPaused() && !engine.isHot();
    }

    /**
     * Legacy signature retained for callers/tests. quietCached is NOT folded into budget_ok in the canonical
     * mapping (API budget/preferSilent are the source of truth); mood is not a feature source (OCC reading only).
     */
    static SpontaneousSpeechGate.Features features(ContextEngine.Situation s, boolean budgetAvailable,
                                                   boolean quietCached, boolean quietPreferred, boolean embodiedReady,
                                                   Mood mood, CognitiveCompanion companion, long nowMs) {
        return features(s, null, budgetAvailable, -1f, quietPreferred, embodiedReady, false, companion, nowMs);
    }

    /** Canonical feature mapping with companion snapshot read (read-only OccAppraisal.peek). */
    static SpontaneousSpeechGate.Features features(ContextEngine.Situation s, Stage8GateSignals stage8,
                                                   boolean budgetAvailable, float remainingBudgetFraction,
                                                   boolean quietPreferred, boolean embodiedReady,
                                                   boolean duplicateEvidence, CognitiveCompanion companion,
                                                   long nowMs) {
        OccAppraisal.Reading r = null;
        if (companion != null) {
            try { r = companion.appraisal().peek(nowMs); } catch (RuntimeException ignored) {}
        }
        return features(s, stage8, budgetAvailable, remainingBudgetFraction, quietPreferred, embodiedReady,
                duplicateEvidence, r, nowMs);
    }

    /**
     * Core Phase 14 mapping. Must stay identical to the Python reference
     * (engawa/tools/phase14/feature_parity_reference.py, fixture feature_parity_vectors.json).
     */
    static SpontaneousSpeechGate.Features features(ContextEngine.Situation s, Stage8GateSignals stage8,
                                                   boolean budgetAvailable, float remainingBudgetFraction,
                                                   boolean quietPreferred, boolean embodiedReady,
                                                   boolean duplicateEvidence, OccAppraisal.Reading occ,
                                                   long nowMs) {
        if (s == null) {
            // Fail-closed: all-zero features (hard guard budget_ok<0.15 + embodied_ready=0 -> IGNORE).
            return new SpontaneousSpeechGate.Features(0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f);
        }
        Stage8GateSignals sig = stage8 == null ? Stage8GateSignals.empty(nowMs) : stage8;
        float visual = sig.visualEventScore();
        float scene = sig.sceneTransition();
        float audioAvail = sig.audioAvailable() >= 0.5f ? 1f : 0f;
        float audioConf = audioAvail < 0.5f ? 0f : sig.audioCueConf();
        if (audioAvail >= 0.5f && audioConf < 0.20f) audioConf = 0f; // Gated Fusion low-trust tau
        float mediaDialogue = audioAvail < 0.5f ? 0f : sig.mediaDialogue();

        float occIntensity = occ == null ? 0f : clamp01(occ.intensity);
        float occArousal = occ == null ? 0f : clamp01(occ.arousal);
        float occValenceAbs = occ == null ? 0f : clamp01(Math.abs(occ.valence));
        float expectationGap = occ == null ? 0f : clamp01(Math.abs(occ.expectationGap));
        float payoff = occ != null && occ.foreshadowPayoff ? 1f : 0f;
        float prediction = occ != null && (occ.predictionHit || occ.predictionMiss) ? 1f : 0f;
        float correction = occ != null && occ.correction ? 1f : 0f;

        String activity = s.activity() == null ? "" : s.activity();
        float video = "動画".equals(activity) ? 1f : 0f;
        float game = "ゲーム".equals(activity) ? 1f : 0f;
        float reading = "読書".equals(activity) || "勉強".equals(activity) ? 1f : 0f;
        float recency = s.sinceUtterance() < 0 ? 1f : clamp01(s.sinceUtterance() / 90000f);
        float load = clamp01(s.recentUtterances() / 8f);
        float embReady = embodiedReady ? 1f : 0f;
        float duplicate = duplicateEvidence ? 1f : 0f;
        float budgetOk;
        if (!budgetAvailable) {
            budgetOk = 0f;
        } else {
            float base = Float.isNaN(remainingBudgetFraction) ? 0f
                    : (remainingBudgetFraction < 0f ? 1f : clamp01(remainingBudgetFraction));
            if (quietPreferred) base = Math.min(base, 0.1f);
            budgetOk = base;
        }
        return new SpontaneousSpeechGate.Features(
                clamp01(visual), clamp01(scene), audioConf, audioAvail, clamp01(mediaDialogue),
                occIntensity, occArousal, occValenceAbs, expectationGap, payoff, prediction, correction,
                s.userSpeaking() ? 1f : 0f, s.tense() ? 1f : 0f,
                video, game, reading, recency, load, embReady, duplicate, budgetOk);
    }

    /** Feature-group presence bits used only by the privacy-minimized SHADOW numeric log. */
    static int featurePresenceBits(ContextEngine.Situation s, Stage8GateSignals sig, OccAppraisal.Reading occ,
                                   boolean budgetAvailable, boolean embodiedReady, boolean duplicateEvidence) {
        int bits = 0;
        if (sig != null && !Stage8GateSignals.SRC_NONE.equals(sig.visualSource())) bits |= 1;       // bit0 S8 visual
        if (sig != null && sig.audioAvailable() >= 0.5f) bits |= 2;                                // bit1 S8 audio
        if (occ != null) bits |= 4;                                                                 // bit2 Phase 13
        if (s != null) bits |= 8;                                                                   // bit3 Phase 12 context
        if (s != null || budgetAvailable || embodiedReady || duplicateEvidence) bits |= 16;        // bit4 safety/budget
        return bits;
    }

    static String activityCoarse(ContextEngine.Situation s) {
        String act = s == null || s.activity() == null ? "" : s.activity();
        return switch (act) {
            case "動画" -> "video";
            case "ゲーム" -> "game";
            case "読書", "勉強" -> "reading";
            case "", "自動", "待機" -> "idle";
            default -> "unknown";
        };
    }

    /**
     * Pure sealed projection of a DISTILLED outcome onto the legacy gate vocabulary (from the 4e84057
     * bridge, retained for future opt-in tests only). It is never called by the product path: LEGACY and
     * SHADOW always keep the original {@link CompanionPolicy.Gate} object untouched.
     */
    static CompanionPolicy.Gate projectForDistilled(CompanionPolicy.Gate legacy, SpontaneousSpeechGate.Outcome outcome) {
        if (legacy == null || outcome == null) return legacy;
        List<String> reasons = new ArrayList<>(legacy.reasons());
        reasons.add("自発発話ゲート " + outcome.decision() + " / " + outcome.reasonCode());
        return switch (outcome.decision()) {
            case SPEAK -> new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, legacy.salience(),
                    legacy.threshold(), reasons);
            case SILENT_EMBODIED -> new CompanionPolicy.Gate(false, CompanionPolicy.Action.EXPRESSION,
                    legacy.salience(), legacy.threshold(), reasons);
            case IGNORE -> new CompanionPolicy.Gate(false, CompanionPolicy.Action.NONE, legacy.salience(),
                    legacy.threshold(), reasons);
        };
    }

    /**
     * Evaluates the gate in the requested mode without ever changing the supplied legacy gate.
     * In LEGACY it returns a diagnostic outcome carrying the legacy decision with no counters and no
     * inference; in SHADOW it increments only the numeric comparison counters. Never throws.
     */
    static SpontaneousSpeechGate.Outcome observe(SpontaneousSpeechGate.Mode mode, SpontaneousSpeechGate.Features features,
                                                 CompanionPolicy.Gate legacyGate) {
        SpontaneousSpeechGate.Mode m = mode == null ? SpontaneousSpeechGate.Mode.LEGACY : mode;
        SpontaneousSpeechGate.Decision legacy = legacyDecision(legacyGate);
        if (m == SpontaneousSpeechGate.Mode.LEGACY || features == null) {
            return new SpontaneousSpeechGate.Outcome(legacy, new float[]{0f, 0f, 0f}, "legacy_mode",
                    legacy == SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                            ? SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE : SpontaneousSpeechGate.EmbodiedHint.NONE,
                    SpontaneousSpeechGate.Mode.LEGACY, false);
        }
        try {
            return SpontaneousSpeechGate.evaluate(features, m, legacy);
        } catch (RuntimeException ignored) {
            // Fail closed: the caller's legacy gate is never derived from this diagnostic result.
            return new SpontaneousSpeechGate.Outcome(legacy, new float[]{0f, 0f, 0f}, "observe_failed",
                    SpontaneousSpeechGate.EmbodiedHint.NONE, m, false);
        }
    }

    /** Existing store-based observe signature (no Stage 8 signals / numeric log). */
    static SpontaneousSpeechGate.Outcome observe(Store store, ContextEngine.Situation s,
                                                 CompanionPolicy.Gate legacyGate, boolean budgetAvailable,
                                                 boolean quietCached, boolean quietPreferred, boolean embodiedReady,
                                                 Mood mood, CognitiveCompanion companion, long nowMs) {
        return observe(store, s, null, legacyGate, budgetAvailable, quietCached, quietPreferred, embodiedReady,
                false, companion, nowMs, -1f, null);
    }

    /**
     * Production hook with Phase 14 canonical features and optional privacy-minimized SHADOW numeric log.
     * The log is written only for debug builds, mode SHADOW, and explicit opt-in preference; failures are
     * swallowed and never affect the legacy gate. The legacy Gate instance is never replaced or mutated.
     */
    static SpontaneousSpeechGate.Outcome observe(Store store, ContextEngine.Situation s, Stage8GateSignals stage8,
                                                 CompanionPolicy.Gate legacyGate, boolean budgetAvailable,
                                                 boolean quietCached, boolean quietPreferred, boolean embodiedReady,
                                                 boolean duplicateEvidence, CognitiveCompanion companion,
                                                 long nowMs, float remainingBudgetFraction,
                                                 ShadowEvaluationLog shadowLog) {
        SpontaneousSpeechGate.Mode m = mode(store);
        if (m == SpontaneousSpeechGate.Mode.LEGACY) return observe(m, null, legacyGate);
        OccAppraisal.Reading reading = null;
        if (companion != null) {
            try { reading = companion.appraisal().peek(nowMs); } catch (RuntimeException ignored) {}
        }
        SpontaneousSpeechGate.Features f = null;
        try {
            f = features(s, stage8, budgetAvailable, remainingBudgetFraction, quietPreferred, embodiedReady,
                    duplicateEvidence, reading, nowMs);
        } catch (RuntimeException ignored) {}
        SpontaneousSpeechGate.Outcome outcome = observe(m, f, legacyGate);
        if (m == SpontaneousSpeechGate.Mode.SHADOW && shadowLog != null && f != null && numericLogEnabled(store)) {
            try {
                SpontaneousSpeechGate.Outcome distilled = SpontaneousSpeechGate.inferDistilled(f);
                int bits = featurePresenceBits(s, stage8, reading, budgetAvailable, embodiedReady, duplicateEvidence);
                shadowLog.append(outcome, distilled, bits, activityCoarse(s), nowMs);
            } catch (RuntimeException ignored) {}
        }
        return outcome;
    }

    static boolean numericLogEnabled(Store store) {
        if (store == null || !BuildConfig.DEBUG || mode(store) != SpontaneousSpeechGate.Mode.SHADOW) return false;
        try { return store.prefs.getBoolean(ShadowEvaluationLog.PREF_ENABLED, false); }
        catch (RuntimeException ignored) { return false; }
    }

    /** Numbers only; safe for developer diagnostics. */
    static String shadowSummary() {
        return "calls=" + SpontaneousSpeechGate.shadowCalls()
                + " agree=" + SpontaneousSpeechGate.shadowAgree()
                + " avoidedApi=" + SpontaneousSpeechGate.shadowAvoidedApi();
    }

    private static float clamp01(float v) { return !Float.isFinite(v) ? 0f : Math.max(0f, Math.min(1f, v)); }
    private static float clamp01(double v) { return !Double.isFinite(v) ? 0f : (float) Math.max(0.0, Math.min(1.0, v)); }
}
