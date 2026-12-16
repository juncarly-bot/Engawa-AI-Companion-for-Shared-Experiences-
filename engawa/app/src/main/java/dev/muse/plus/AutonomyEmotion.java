package dev.muse.plus;

import java.util.Map;
import static dev.muse.plus.AutonomyText.clamp;

/**
 * M3 emotion, mood and drives (research modules/emotion.py): fast affect and slow mood decaying toward a circadian
 * resting point, saturating homeostatic drives, partial satisfaction after speech, and the user's valence/arousal
 * kept separately with a one-tick lag. It sits above the existing {@link MiruEmotionDynamics} / {@link Mood}, which
 * keep driving the visible expression.
 */
final class AutonomyEmotion {
    static final Map<String, double[]> CUE_VA = Map.ofEntries(
            Map.entry("win", new double[]{.80, .78}), Map.entry("loss", new double[]{-.52, .62}),
            Map.entry("surprise", new double[]{.08, .80}), Map.entry("funny", new double[]{.72, .68}),
            Map.entry("sad", new double[]{-.65, .34}), Map.entry("moved", new double[]{.70, .48}),
            Map.entry("angry", new double[]{-.68, .74}), Map.entry("scared", new double[]{-.58, .78}),
            Map.entry("tense", new double[]{-.18, .66}), Map.entry("interesting", new double[]{.28, .50}),
            Map.entry("music", new double[]{.42, .42}), Map.entry("none", new double[]{.10, .22}));
    static final double RESTING_VALENCE = .12, RESTING_AROUSAL = .22;

    private final AutonomyConfig c;
    final AutonomyTypes.DriveState state = new AutonomyTypes.DriveState();
    Double pendingUserValence, pendingUserArousal;

    AutonomyEmotion(AutonomyConfig config) { c = config; }

    static double circadian(int hour) { return Math.cos(2.0 * Math.PI * (Math.floorMod(hour, 24) - 15.0) / 24.0); }

    void advance(double t, int hour) {
        var s = state;
        if (!c.enable_emotion_dynamics) { s.updatedTs = t; return; }
        if (s.updatedTs <= 0.0) { s.updatedTs = t; return; }
        double dtSec = Math.max(0.0, t - s.updatedTs);
        double dtMin = Math.min(dtSec / 60.0, 24.0 * 60.0 * 14.0), dtHr = dtMin / 60.0;
        double circ = circadian(hour), amp = c.circadian_amplitude;
        double restV = clamp(RESTING_VALENCE + .03 * circ, -.5, .5), restA = clamp(RESTING_AROUSAL + amp * circ, .08, .48);
        double aff = Math.pow(.5, dtMin / Math.max(1.0, c.affect_half_life_min));
        double mood = Math.pow(.5, dtMin / Math.max(5.0, c.mood_half_life_min));
        s.valence = clamp(restV + (s.valence - restV) * aff, -1, 1);
        s.arousal = clamp(restA + (s.arousal - restA) * aff, 0, 1);
        s.moodValence = clamp(restV + (s.moodValence - restV) * mood, -1, 1);
        s.moodArousal = clamp(restA + (s.moodArousal - restA) * mood, 0, 1);
        double keep = Math.exp(-Math.max(.01, c.homeostasis_rate_per_hr) * dtHr), fatKeep = Math.exp(-.35 * dtHr);
        double cur = clamp(.56 + .06 * circ, .25, .78), affSp = clamp(.50 + .04 * circ, .25, .75);
        double exp = clamp(.44 + amp * circ, .18, .70), ref = clamp(.36 - .04 * circ, .20, .65);
        double ser = clamp(.72 - .05 * circ, .45, .88), fat = clamp(.08 - .03 * circ, .02, .25);
        s.curiosity = clamp(cur + (s.curiosity - cur) * keep);
        s.affinity = clamp(affSp + (s.affinity - affSp) * keep);
        s.expression = clamp(exp + (s.expression - exp) * keep);
        s.reflection = clamp(ref + (s.reflection - ref) * keep);
        s.serenity = clamp(ser + (s.serenity - ser) * keep);
        s.fatigue = clamp(fat + (s.fatigue - fat) * fatKeep);
        s.updatedTs = t;
    }

    AutonomyTypes.DriveState update(AutonomyTypes.Packet p, Double userValence, Double userArousal, boolean userText,
                                    boolean revised, int hour) {
        advance(p.tSec(), hour);
        var s = state;
        s.userValence = pendingUserValence;
        s.userArousal = pendingUserArousal;
        s.userDistress = s.userValence != null && s.userArousal != null ? clamp(Math.max(0.0, -s.userValence) * s.userArousal) : 0.0;
        pendingUserValence = userValence;
        pendingUserArousal = userArousal;
        if (!c.enable_emotion_dynamics) return s;
        if (!p.privacyBlocked() && !p.hudOscillation() && !"none".equals(p.cue())) {
            double[] va = CUE_VA.getOrDefault(p.cue(), new double[]{RESTING_VALENCE, RESTING_AROUSAL});
            double w = c.affect_new_weight * (.45 + .55 * p.importance());
            s.valence = clamp(s.valence + Math.tanh(w * (va[0] - s.valence)), -1, 1);
            s.arousal = clamp(s.arousal + Math.tanh(w * (va[1] - s.arousal)), 0, 1);
            double ma = c.mood_alpha;
            s.moodValence = clamp((1.0 - ma) * s.moodValence + ma * s.valence, -.85, .85);
            s.moodArousal = clamp((1.0 - ma) * s.moodArousal + ma * s.arousal, .05, .88);
        }
        if (p.meaningful() && !p.privacyBlocked()) {
            s.curiosity = clamp(s.curiosity + .16 * p.novelty() * (1.0 - .5 * s.curiosity));
            s.expression = clamp(s.expression + .18 * p.importance() * (1.0 - .5 * s.expression));
            if (!p.evidence().isEmpty()) s.reflection = clamp(s.reflection + .16 * (1.0 - .4 * s.reflection));
        }
        if (revised) {
            s.curiosity = clamp(s.curiosity + .12 * (1.0 - .4 * s.curiosity));
            s.reflection = clamp(s.reflection + .22 * (1.0 - .4 * s.reflection));
            s.arousal = clamp(s.arousal + .16);
        }
        if (userText) {
            s.affinity = clamp(s.affinity + .12 * (1.0 - .4 * s.affinity));
            s.expression = clamp(s.expression + .12 * (1.0 - .4 * s.expression));
            s.fatigue = clamp(s.fatigue + .02);
        }
        return s;
    }

    void satisfyAfterSpeech() {
        if (!c.enable_emotion_dynamics) return;
        var s = state;
        double r = clamp(c.drive_satisfy_ratio, .3, .9);
        s.expression = clamp(s.expression * r);
        s.curiosity = clamp(s.curiosity * (r + .08));
        s.affinity = clamp(s.affinity * (r + .10));
        s.reflection = clamp(s.reflection * (r + .12));
        s.fatigue = clamp(s.fatigue + .085 * (1.0 - .3 * s.fatigue));
    }

    void satisfyAfterReflection() {
        if (!c.enable_emotion_dynamics) return;
        state.reflection = clamp(state.reflection * .45);
    }

    String dominant(String cue) {
        if (CUE_VA.containsKey(cue) && !"none".equals(cue)) {
            return switch (cue) { case "win" -> "happy"; case "loss" -> "frustrated"; case "interesting" -> "curious"; case "tense" -> "worry"; default -> cue; };
        }
        var s = state;
        if (s.valence >= .45 && s.arousal >= .50) return "happy";
        if (s.valence <= -.45 && s.arousal >= .55) return s.arousal > .72 ? "angry" : "frustrated";
        if (s.valence <= -.35) return "sad";
        if (s.curiosity >= .62) return "curious";
        return "none";
    }
}
