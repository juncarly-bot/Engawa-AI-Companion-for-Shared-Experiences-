package dev.engawa.policy;

/**
 * Phase 14 rule + distilled-MLP hybrid candidate. It wraps the untouched baseline
 * {@link SpontaneousSpeechGate#inferDistilled(SpontaneousSpeechGate.Features)} and adds three deterministic
 * corrections selected only on new Phase 14 tuning data (engawa/tools/phase14):
 *
 * <ol>
 *   <li><b>quiet_suppress</b>: no narrative marker and all perceptual/emotional/context evidence below the
 *       tuned low thresholds -&gt; IGNORE (fixes false SPEAK in long quiet scenes).</li>
 *   <li><b>narrative_preserve</b>: explicit foreshadow payoff / prediction outcome / truth correction with no
 *       hard safety block and a clear window (tense &lt; 0.45, media dialogue &lt; 0.65) -&gt; SPEAK (protects
 *       important conversation opportunities missed by the base MLP).</li>
 *   <li><b>ambivalent_downgrade</b>: no narrative, no hard block, high intensity/|valence| and low arousal with
 *       no tension/dialogue -&gt; SILENT_EMBODIED when ready, else IGNORE instead of over-speaking.</li>
 * </ol>
 *
 * <p>Hard safety invariants of {@link SpontaneousSpeechGate#inferDistilled} remain authoritative: the hybrid
 * never converts a blocked scene (user speaking, duplicate evidence, budget_ok &lt; 0.15) into SPEAK. This class
 * is a sealed candidate (not product-selectable); the shipped modes remain LEGACY (default) / debug SHADOW.</p>
 */
public final class HybridSpontaneousSpeechPolicy {
    // Tuned on tuning_eval.csv + teacher seeds 7001/7101 only (see phase14_policy_metrics.json).
    public static final float QUIET_VISUAL_MAX = 0.24f;
    public static final float QUIET_OCC_INTENSITY_MAX = 0.22f;
    public static final float QUIET_OCC_AROUSAL_MAX = 0.20f;
    public static final float QUIET_EXPECTATION_MAX = 0.14f;
    public static final float QUIET_MEDIA_DIALOGUE_MAX = 0.30f;
    public static final float QUIET_TENSE_MAX = 0.25f;
    public static final float NARRATIVE_TENSE_MAX = 0.45f;
    public static final float NARRATIVE_DIALOGUE_MAX = 0.65f;
    public static final float AMBIVALENT_INTENSITY_MIN = 0.65f;
    public static final float AMBIVALENT_VALENCE_MIN = 0.55f;
    public static final float AMBIVALENT_AROUSAL_MAX = 0.58f;

    public record Result(SpontaneousSpeechGate.Decision decision,
                         SpontaneousSpeechGate.Decision baseDecision,
                         String rule,
                         SpontaneousSpeechGate.EmbodiedHint hint,
                         float[] baseProbs,
                         boolean guardTriggered) {
        public boolean shouldCallApi() { return decision == SpontaneousSpeechGate.Decision.SPEAK; }
    }

    private HybridSpontaneousSpeechPolicy() {}

    public static Result infer(SpontaneousSpeechGate.Features f) {
        if (f == null) {
            return new Result(SpontaneousSpeechGate.Decision.IGNORE, SpontaneousSpeechGate.Decision.IGNORE,
                    "null_input", SpontaneousSpeechGate.EmbodiedHint.NONE, new float[]{0f, 0f, 0f}, false);
        }
        SpontaneousSpeechGate.Outcome base = SpontaneousSpeechGate.inferDistilled(f);
        SpontaneousSpeechGate.Decision baseDecision = base.decision();
        SpontaneousSpeechGate.Decision decision = baseDecision;
        String rule = "base";
        boolean narrative = f.foreshadowPayoff() > 0.5f || f.predictionEvent() > 0.5f
                || f.truthCorrection() > 0.5f;
        float audio = f.audioAvailable() > 0.5f ? f.audioCueConf() : 0f;
        if (!narrative && f.visualEventScore() < QUIET_VISUAL_MAX && audio < 0.18f
                && f.occIntensity() < QUIET_OCC_INTENSITY_MAX && f.occArousal() < QUIET_OCC_AROUSAL_MAX
                && f.expectationGap() < QUIET_EXPECTATION_MAX && f.tenseScene() < QUIET_TENSE_MAX
                && f.mediaDialogue() < QUIET_MEDIA_DIALOGUE_MAX) {
            decision = SpontaneousSpeechGate.Decision.IGNORE;
            rule = "quiet_suppress";
        } else {
            boolean blocked = f.userSpeaking() > 0.5f || f.evidenceDuplicate() > 0.5f || f.budgetOk() < 0.15f;
            if (narrative && !blocked && f.tenseScene() < NARRATIVE_TENSE_MAX
                    && f.mediaDialogue() < NARRATIVE_DIALOGUE_MAX
                    && decision != SpontaneousSpeechGate.Decision.SPEAK) {
                decision = SpontaneousSpeechGate.Decision.SPEAK;
                rule = "narrative_preserve";
            } else if (!narrative && !blocked && decision == SpontaneousSpeechGate.Decision.SPEAK
                    && f.occIntensity() >= AMBIVALENT_INTENSITY_MIN
                    && f.occValenceAbs() >= AMBIVALENT_VALENCE_MIN
                    && f.occArousal() <= AMBIVALENT_AROUSAL_MAX
                    && f.tenseScene() <= 0.55f && f.mediaDialogue() <= 0.55f) {
                decision = f.embodiedReady() > 0.5f ? SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                        : SpontaneousSpeechGate.Decision.IGNORE;
                rule = "ambivalent_downgrade";
            }
        }
        SpontaneousSpeechGate.EmbodiedHint hint = decision == SpontaneousSpeechGate.Decision.SILENT_EMBODIED
                ? selectHint(f) : SpontaneousSpeechGate.EmbodiedHint.NONE;
        return new Result(decision, baseDecision, rule, hint, base.probs(), base.guardTriggered());
    }

    /** Context-ordered hint selection (Phase 14 Phase 4: dialogue/reading before surprise). */
    public static SpontaneousSpeechGate.EmbodiedHint selectHint(SpontaneousSpeechGate.Features f) {
        if (f == null) return SpontaneousSpeechGate.EmbodiedHint.NONE;
        if (f.tenseScene() > 0.55f) return SpontaneousSpeechGate.EmbodiedHint.ATTENTIVE_TENSE;
        if (f.mediaDialogue() > 0.55f) return SpontaneousSpeechGate.EmbodiedHint.NOD_LISTENING;
        if (f.activityReading() > 0.5f) return SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY;
        if (f.expectationGap() > 0.55f || f.occArousal() > 0.70f) {
            return SpontaneousSpeechGate.EmbodiedHint.SURPRISE_GLANCE;
        }
        if (f.occIntensity() >= 0.55f && f.occValenceAbs() >= 0.55f) {
            return SpontaneousSpeechGate.EmbodiedHint.QUIET_EMPATHY;
        }
        return SpontaneousSpeechGate.EmbodiedHint.COOLDOWN_PRESENCE;
    }
}
