package dev.engawa.cognitive.emotion;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * RESEARCH RE-IMPLEMENTATION of the existing Engawa Android emotion baseline. Not Android code,
 * and Android is not modified.
 *
 * <p>Two read-only Android sources are mirrored here in pure Java so the lab can compare the
 * legacy behaviour against the new OCC model on the same synthetic scenarios:</p>
 * <ul>
 *   <li>{@code engawa/app/src/main/java/dev/muse/plus/MiruEmotionDynamics.java} (lines 9-31):
 *       valence/arousal inertia with NEW_WEIGHT = .6, OLD_WEIGHT = .4, RESTING_AROUSAL = .2,
 *       no decay for the first 6 minutes, then factor 0.9^(elapsed hours, capped at 24*365);
 *       values rounded to 3 decimals.</li>
 *   <li>{@code engawa/app/src/main/java/dev/muse/plus/Appraisal.java} (lines 16-110) and
 *       {@code Mood.java} (lines 52-99): an edge-cue appraisal that maps one detected cue
 *       (win / sad / angry / disappointed / surprise / worry / relief ...) to a single Feeling
 *       with valence/arousal formulas (.25 + .7*intensity etc.). Relationship impressions
 *       (trust, like, anger, wary) feed the betrayal/harm/kind cue thresholds.</li>
 * </ul>
 *
 * <p>The legacy pipeline has no expectation-contrast resolution (satisfaction / disappointment /
 * relief / fear_confirmed from prior probability x outcome), no OCC attribution compounds
 * (pride/shame/admiration/reproach/gratitude), no love/hate, no shared-history resonance, and no
 * foreshadow/prediction payoff signals. The cue -> OCC-name mapping below is a research choice
 * so both models can be scored with the same vocabulary.</p>
 */
public final class LegacyMiruBaseline implements EmotionModel {
    public static final double NEW_WEIGHT = 0.6, OLD_WEIGHT = 0.4, RESTING_AROUSAL = 0.2;
    public static final long MIN_DECAY_ELAPSED_MS = 6 * 60_000L;

    /** Mirrors {@code MiruEmotionDynamics.State}. */
    public record State(double valence, double arousal, long updatedAt) {}

    private double valence = 0.0;
    private double arousal = RESTING_AROUSAL;
    private long updatedAt = Long.MIN_VALUE;

    @Override public String name() { return "legacy_miru_cue_baseline"; }

    @Override public void reset() {
        valence = 0.0; arousal = RESTING_AROUSAL; updatedAt = Long.MIN_VALUE;
    }

    public State state() { return new State(valence, arousal, updatedAt); }
    public State stateAt(long now) { State s = decay(new State(valence, arousal, updatedAt), now); return s; }

    // ------------------------------------------------------------------ MiruEmotionDynamics port

    /** Port of MiruEmotionDynamics.decay (read-only reference, Android lines 13-20). */
    public static State decay(State state, long now) {
        if (state == null || state.updatedAt() == Long.MIN_VALUE) return new State(0.0, RESTING_AROUSAL, Long.MIN_VALUE);
        double v = finiteClamp(state.valence(), 0, -1, 1);
        double a = finiteClamp(state.arousal(), RESTING_AROUSAL, 0, 1);
        long elapsed = Math.max(0, now - state.updatedAt());
        if (elapsed < MIN_DECAY_ELAPSED_MS) return new State(v, a, state.updatedAt());
        double factor = Math.pow(0.9, Math.min(elapsed / 3_600_000.0, 24.0 * 365));
        return new State(round3(v * factor), round3(RESTING_AROUSAL + (a - RESTING_AROUSAL) * factor), now);
    }

    /** Port of MiruEmotionDynamics.update (read-only reference, Android lines 22-27). */
    public static State update(State state, double targetValence, double targetArousal, long now) {
        State previous = decay(state, now);
        double nextValence = NEW_WEIGHT * finiteClamp(targetValence, 0, -1, 1) + OLD_WEIGHT * previous.valence();
        double nextArousal = NEW_WEIGHT * finiteClamp(targetArousal, RESTING_AROUSAL, 0, 1) + OLD_WEIGHT * previous.arousal();
        return new State(round3(finiteClamp(nextValence, 0, -1, 1)), round3(finiteClamp(nextArousal, RESTING_AROUSAL, 0, 1)), now);
    }

    private static double round3(double value) { return Math.rint(value * 1000) / 1000; }
    private static double finiteClamp(double value, double fallback, double low, double high) {
        return Double.isFinite(value) ? Math.max(low, Math.min(high, value)) : fallback;
    }

    // ------------------------------------------------------------------ legacy edge-cue appraisal

    @Override
    public EmotionReading appraise(AppraisalInput in, long now) {
        if (in == null) in = new AppraisalInput();
        double[] em = new double[EmotionReading.DIM];
        List<String> factors = new ArrayList<>();
        String cue = "none";
        double intensity = 0.0;
        double[] target = null; // {valence, arousal} fed to MiruEmotionDynamics.update

        double d = clamp(in.desirability, -1, 1);
        // Impressions as used by Android Appraisal (trust = TRUST + LIKE, care from LIKE/SYMPATHY).
        double trustSum = Math.max(0, clamp(in.trust, -1, 1)) + Math.max(0, clamp(in.liking, -1, 1));
        double care = Math.max(0, clamp(in.liking, -1, 1) + 0.5 * Math.max(0, clamp(in.trust, -1, 1)));
        double angerBefore = Math.max(0, clamp01(in.priorAnger));
        double wary = Math.max(0, clamp01(in.wary));

        if (!in.outcomeObserved) {
            double E = clamp(in.expectedDesirability, -1, 1), P = clamp01(in.expectationProbability);
            double g = clamp01(in.goalRelevance);
            if (P > 0 && E > 0) {
                cue = "interesting(hope)";
                intensity = clamp01((0.20 + 0.60 * P * E) * (0.6 + 0.4 * g));
                em[EmotionReading.idx(EmotionReading.HOPE)] = intensity;
                target = new double[]{0.25, 0.55}; // Android "interesting" target (Mood lines 77)
            } else if (P > 0 && E < 0) {
                cue = "worry(fear)";
                intensity = clamp01((0.20 + 0.60 * P * (-E)) * (0.6 + 0.4 * g));
                em[EmotionReading.idx(EmotionReading.FEAR)] = intensity;
                target = new double[]{-0.20, 0.50}; // Android "worry" target (Mood line 83)
            }
        } else {
            boolean other = in.agentAction && !"self".equalsIgnoreCase(in.agent == null ? "" : in.agent.trim());
            boolean self = in.agentAction && !other;
            double praise = Double.isNaN(in.praiseworthiness)
                    ? clamp(0.5 * clamp(in.actionValence, -1, 1) + 0.5 * clamp(in.normCompatibility, -1, 1), -1, 1)
                    : clamp(in.praiseworthiness, -1, 1);
            if (other && praise <= -0.3) {
                // Android Appraisal BETRAY/HARM branches (lines 64-68): angry always, disappointed if trust > .25.
                double angryI = clamp01(0.30 + 0.45 * care + 0.30 * angerBefore + 0.15 * trustSum);
                em[EmotionReading.idx(EmotionReading.ANGER)] = angryI;
                intensity = angryI; cue = "angry";
                target = new double[]{-(0.25 + 0.70 * angryI), 0.55 + 0.40 * angryI};
                if (trustSum > 0.25) {
                    double disI = clamp01(0.35 + 0.35 * trustSum + 0.20 * care);
                    em[EmotionReading.idx(EmotionReading.DISAPPOINTMENT)] = disI;
                    if (disI > intensity) {
                        intensity = disI; cue = "disappointed";
                        target = new double[]{-(0.25 + 0.70 * disI), 0.20 + 0.20 * disI};
                    }
                }
                factors.add(String.format(Locale.ROOT, "legacy betrayal/harm cue: trustSum=%.2f care=%.2f angerBefore=%.2f -> %s %.3f", trustSum, care, angerBefore, cue, intensity));
            } else if (other && praise >= 0.3) {
                // Android Appraisal KIND branch (lines 69-75): grudge > .3 -> surprise, else win (joy).
                double grudge = angerBefore + wary;
                if (grudge > 0.3) {
                    intensity = clamp01(0.35 + 0.50 * grudge); cue = "surprise";
                    em[EmotionReading.idx(EmotionReading.SURPRISE)] = intensity;
                    target = new double[]{0.2 * (0.25 + 0.70 * intensity), 0.55 + 0.40 * intensity};
                } else {
                    intensity = clamp01(0.25 + 0.50 * care + 0.30 * Math.max(0, clamp(in.liking, -1, 1))); cue = "win";
                    em[EmotionReading.idx(EmotionReading.JOY)] = intensity;
                    target = new double[]{0.25 + 0.70 * intensity, 0.45 + 0.40 * intensity};
                }
                factors.add(String.format(Locale.ROOT, "legacy kind-act cue: grudge=%.2f care=%.2f -> %s %.3f", grudge, care, cue, intensity));
            } else if (self && praise >= 0.3) {
                intensity = clamp01(0.25 + 0.60 * Math.abs(praise)); cue = "win(self)";
                em[EmotionReading.idx(EmotionReading.JOY)] = intensity;
                target = new double[]{0.25 + 0.70 * intensity, 0.45 + 0.40 * intensity};
            } else if (self && praise <= -0.3) {
                intensity = clamp01(0.30 + 0.50 * Math.abs(praise)); cue = "angry(self)";
                em[EmotionReading.idx(EmotionReading.ANGER)] = intensity;
                target = new double[]{-(0.25 + 0.70 * intensity), 0.55 + 0.40 * intensity};
            }

            if ("none".equals(cue)) {
                double g = clamp01(in.goalRelevance);
                if (d > 0.08) {
                    // Appraisal.Feeling.valence()/arousal(): win = .25+.7i valence, .45+.4i arousal
                    double i = clamp01(0.25 + 0.70 * Math.abs(d));
                    em[EmotionReading.idx(EmotionReading.JOY)] = i * (0.5 + 0.5 * g);
                    intensity = em[EmotionReading.idx(EmotionReading.JOY)]; cue = "win";
                    target = new double[]{0.25 + 0.70 * intensity, 0.45 + 0.40 * intensity};
                } else if (d < -0.08) {
                    double i = clamp01(0.25 + 0.70 * Math.abs(d));
                    em[EmotionReading.idx(EmotionReading.DISTRESS)] = i * (0.5 + 0.5 * g);
                    intensity = em[EmotionReading.idx(EmotionReading.DISTRESS)]; cue = "sad";
                    target = new double[]{-(0.25 + 0.70 * intensity), 0.20 + 0.20 * intensity};
                } else if (in.novelty >= 0.25) {
                    double i = clamp01(0.25 + 0.50 * in.novelty);
                    em[EmotionReading.idx(EmotionReading.SURPRISE)] = i;
                    intensity = i; cue = "surprise";
                    target = new double[]{0.2 * (0.25 + 0.70 * i), 0.55 + 0.40 * i};
                }
            }
            factors.add("legacy cue=" + cue + " intensity=" + String.format(Locale.ROOT, "%.3f", intensity));
        }

        if (target != null) {
            State next = update(new State(valence, arousal, updatedAt), target[0], target[1], now);
            valence = next.valence(); arousal = next.arousal(); updatedAt = next.updatedAt();
            factors.add(String.format(Locale.ROOT, "MiruEmotionDynamics.update target=(%+.2f, %.2f) -> state=(%+.3f, %.3f)", target[0], target[1], valence, arousal));
        } else {
            State next = decay(new State(valence, arousal, updatedAt), now);
            valence = next.valence(); arousal = next.arousal(); updatedAt = next.updatedAt();
        }

        double max = 0;
        for (double v : em) max = Math.max(max, v);
        double conf = max <= 0 ? 0.25 : clamp01(clamp01(in.evidenceConfidence) * (0.40 + 0.60 * Math.min(1.0, max / 0.40)));
        String explanation = String.format(Locale.ROOT, "legacy Miru EMA + edge cue '%s' intensity=%.3f; valence=%+.3f arousal=%.3f", cue, intensity, valence, arousal);
        return new EmotionReading(name(), now, em, valence, arousal, conf, null, explanation, factors, true);
    }

    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double clamp01(double v) { return clamp(v, 0, 1); }
}
