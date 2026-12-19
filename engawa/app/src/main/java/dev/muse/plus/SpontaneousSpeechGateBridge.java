package dev.muse.plus;

import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.ArrayList;
import java.util.List;

/**
 * Integration bridge for the distilled Spontaneous Speech Gate
 * ({@code feature/spontaneous-speech-policy-distillation}) at the {@link CompanionPolicy} boundary.
 *
 * <p>Rollout modes exposed in the product:
 * <ul>
 *   <li>{@link SpontaneousSpeechGate.Mode#LEGACY}: default. The legacy gate result is returned unchanged.</li>
 *   <li>{@link SpontaneousSpeechGate.Mode#SHADOW}: debug-build developer preference only. The legacy gate result
 *       is returned unchanged and only the numeric counters ({@code shadowCalls}, {@code shadowAgree},
 *       {@code shadowAvoidedApi}) are recorded.</li>
 * </ul>
 * {@link SpontaneousSpeechGate.Mode#DISTILLED} is intentionally NOT selectable through product preferences; it is
 * kept only for pure tests/future rollout after real-device evaluation. Even there, SILENT_EMBODIED hints map to
 * existing {@link EmbodiedBody} animation ids, never to new assets or an API call.
 */
final class SpontaneousSpeechGateBridge {
    /** Developer-build preference; false = LEGACY. Never exposed in release settings. */
    static final String PREF_SHADOW = "spontaneousSpeechGateShadow";

    record Result(CompanionPolicy.Gate gate, SpontaneousSpeechGate.Outcome outcome) {}

    /** EmbodiedBody event fields (existing kind / shipped animation id / existing emotion cue). */
    record EmbodiedMapping(String kind, String semantic, String emotion) {}

    private SpontaneousSpeechGateBridge() {}

    /** Pure pref/debug resolver. SHADOW requires both the developer (debug) build and the explicit preference. */
    static SpontaneousSpeechGate.Mode modeFor(boolean debugBuild, boolean shadowPref) {
        return debugBuild && shadowPref ? SpontaneousSpeechGate.Mode.SHADOW : SpontaneousSpeechGate.Mode.LEGACY;
    }

    static SpontaneousSpeechGate.Mode mode(Store store) {
        if (store == null) return SpontaneousSpeechGate.Mode.LEGACY;
        return modeFor(BuildConfig.DEBUG, store.prefs.getBoolean(PREF_SHADOW, false));
    }

    /** Maps an existing CompanionPolicy gate result to the gate vocabulary used by the distilled policy. */
    static SpontaneousSpeechGate.Decision legacyDecision(CompanionPolicy.Gate gate) {
        if (gate == null) return SpontaneousSpeechGate.Decision.IGNORE;
        if (gate.consult()) return SpontaneousSpeechGate.Decision.SPEAK;
        return gate.local() == CompanionPolicy.Action.EXPRESSION
                ? SpontaneousSpeechGate.Decision.SILENT_EMBODIED : SpontaneousSpeechGate.Decision.IGNORE;
    }

    /**
     * Applies the gate under the requested mode. For LEGACY and SHADOW the exact legacy Gate object is returned
     * (no behavior change); SHADOW has already recorded counters inside {@link SpontaneousSpeechGate#evaluate}.
     * DISTILLED (not product-selectable) maps the distilled decision onto a new Gate.
     */
    static Result apply(SpontaneousSpeechGate.Mode mode, SpontaneousSpeechGate.Features features,
                        CompanionPolicy.Gate legacyGate) {
        SpontaneousSpeechGate.Mode m = mode == null ? SpontaneousSpeechGate.Mode.LEGACY : mode;
        SpontaneousSpeechGate.Outcome outcome = SpontaneousSpeechGate.evaluate(features, m, legacyDecision(legacyGate));
        if (m != SpontaneousSpeechGate.Mode.DISTILLED) return new Result(legacyGate, outcome);
        return new Result(distilledGate(legacyGate, outcome), outcome);
    }

    static Result apply(Store store, SpontaneousSpeechGate.Features features, CompanionPolicy.Gate legacyGate) {
        return apply(mode(store), features, legacyGate);
    }

    /** Distilled-only gate projection; unreachable from product prefs (kept for tests/future rollout). */
    static CompanionPolicy.Gate distilledGate(CompanionPolicy.Gate legacy, SpontaneousSpeechGate.Outcome outcome) {
        if (legacy == null) return null;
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
     * True only for a DISTILLED SILENT_EMBODIED outcome with a mapped hint. SHADOW/LEGACY outcomes must never
     * trigger body changes (SHADOW is comparison-counters only).
     */
    static boolean shouldUseEmbodied(SpontaneousSpeechGate.Outcome outcome) {
        return outcome != null && outcome.mode() == SpontaneousSpeechGate.Mode.DISTILLED
                && outcome.decision() == SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                && embodiedMapping(outcome.embodiedHint()) != null;
    }

    /**
     * Maps SILENT_EMBODIED hints to existing shipped EmbodiedBody animation ids. No new character asset is added.
     *  - ATTENTIVE_TENSE  -> tense        (kind "tense": attention/tense presence, existing clip)
     *  - NOD_LISTENING    -> nod          (kind "line": listening/nodding, existing clip)
     *  - QUIET_EMPATHY    -> read         (kind "flash", focus: quiet reading companionship, existing clip)
     *  - SURPRISE_GLANCE  -> surprise     (kind "flash": brief surprised glance, existing clip)
     *  - COOLDOWN_PRESENCE-> curious_lean (gentle attentive presence during cooldown, existing clip)
     *  - NONE             -> null (no reaction)
     */
    static EmbodiedMapping embodiedMapping(SpontaneousSpeechGate.EmbodiedHint hint) {
        if (hint == null) return null;
        return switch (hint) {
            case ATTENTIVE_TENSE -> new EmbodiedMapping("tense", "tense", "tense");
            case NOD_LISTENING -> new EmbodiedMapping("line", "nod", "talk");
            case QUIET_EMPATHY -> new EmbodiedMapping("flash", "read", "focus");
            case SURPRISE_GLANCE -> new EmbodiedMapping("flash", "surprise", "surprise");
            case COOLDOWN_PRESENCE -> new EmbodiedMapping("flash", "curious_lean", "focus");
            case NONE -> null;
        };
    }

    /**
     * Builds the 22-feature vector from existing device-side context only (no API, no extra sensors).
     * Values not yet produced by the current path stay at safe 0 defaults. Phase 13 OCC reading and the current
     * situation supply salience/emotion/pace; EmbodiedBody availability and CallBudget availability are passed in.
     */
    static SpontaneousSpeechGate.Features features(ContextEngine.Situation s, OccAppraisal.Reading occ,
                                                   boolean embodiedReady, boolean evidenceDuplicate, boolean budgetOk) {
        if (s == null) {
            return new SpontaneousSpeechGate.Features(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0,
                    embodiedReady ? 1f : 0f, evidenceDuplicate ? 1f : 0f, budgetOk ? 1f : 0f);
        }
        float visual = clamp(s.importance() / 100f);
        float scene = clamp(s.novelty() / 100f);
        int audioConfidence = 0;
        for (SceneEvent event : s.fresh()) {
            if (event.audio()) audioConfidence = Math.max(audioConfidence, event.confidence());
        }
        boolean audioAvailable = s.audioVisual();
        for (var sensor : s.sensors().entrySet()) {
            String name = sensor.getKey() == null ? "" : sensor.getKey();
            String state = sensor.getValue() == null ? "" : sensor.getValue();
            if ((name.contains("再生音") || "YAMNet".equals(name)) && state.startsWith("利用可")) audioAvailable = true;
        }
        float occIntensity = occ == null ? 0f : clamp((float) occ.intensity);
        float occArousal = occ == null ? 0f : clamp((float) occ.arousal);
        float occValenceAbs = occ == null ? 0f : clamp((float) Math.abs(occ.valence));
        float expectationGap = occ == null ? 0f : clamp((float) Math.abs(occ.expectationGap));
        float payoff = occ != null && occ.foreshadowPayoff ? 1f : 0f;
        float prediction = occ != null && (occ.predictionHit || occ.predictionMiss) ? 1f : 0f;
        float correction = occ != null && occ.correction ? 1f : 0f;
        String activity = s.activity() == null ? "" : s.activity();
        float video = "動画".equals(activity) ? 1f : 0f;
        float game = "ゲーム".equals(activity) ? 1f : 0f;
        float reading = "読書".equals(activity) || "勉強".equals(activity) ? 1f : 0f;
        float recency = s.sinceChange() < 0 ? 1f : clamp(1f - s.sinceChange() / 600_000f);
        float utteranceLoad = clamp(s.recentUtterances() / 8f);
        return new SpontaneousSpeechGate.Features(
                visual, scene, audioConfidence / 100f, audioAvailable ? 1f : 0f, s.mediaDialogue() ? 1f : 0f,
                occIntensity, occArousal, occValenceAbs, expectationGap, payoff, prediction, correction,
                s.userSpeaking() ? 1f : 0f, s.tense() ? 1f : 0f, video, game, reading, recency, utteranceLoad,
                embodiedReady ? 1f : 0f, evidenceDuplicate ? 1f : 0f, budgetOk ? 1f : 0f);
    }

    /** Numbers-only summary for the developer diagnostics screen. */
    static String summary(Store store) {
        return "自発発話ゲート " + mode(store).name() + " calls=" + SpontaneousSpeechGate.shadowCalls()
                + " agree=" + SpontaneousSpeechGate.shadowAgree()
                + " avoidedApi=" + SpontaneousSpeechGate.shadowAvoidedApi();
    }

    private static float clamp(float value) {
        if (!Float.isFinite(value)) return 0f;
        return Math.max(0f, Math.min(1f, value));
    }
}
