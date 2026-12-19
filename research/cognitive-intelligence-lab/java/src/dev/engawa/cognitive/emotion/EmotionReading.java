package dev.engawa.cognitive.emotion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Output of an emotion model: OCC/Appraisal emotion intensities plus derived core affect.
 * A reading is a feeling estimate only; it never carries authority to mutate facts or confidences.
 */
public final class EmotionReading {
    // fixed OCC emotion vocabulary (order defines deterministic tie-breaking)
    public static final String JOY = "joy";
    public static final String DISTRESS = "distress";
    public static final String HOPE = "hope";
    public static final String FEAR = "fear";
    public static final String SATISFACTION = "satisfaction";
    public static final String DISAPPOINTMENT = "disappointment";
    public static final String RELIEF = "relief";
    public static final String FEAR_CONFIRMED = "fear_confirmed";
    public static final String GRATITUDE = "gratitude";
    public static final String ANGER = "anger";
    public static final String PRIDE = "pride";
    public static final String SHAME = "shame";
    public static final String ADMIRATION = "admiration";
    public static final String REPROACH = "reproach";
    public static final String LOVE = "love";
    public static final String HATE = "hate";
    public static final String SURPRISE = "surprise";

    public static final String[] NAMES = {
            JOY, DISTRESS, HOPE, FEAR, SATISFACTION, DISAPPOINTMENT, RELIEF, FEAR_CONFIRMED,
            GRATITUDE, ANGER, PRIDE, SHAME, ADMIRATION, REPROACH, LOVE, HATE, SURPRISE
    };
    public static final int DIM = NAMES.length;

    /** Core-affect valence weights (+). */
    static final double[] POS_WEIGHT = new double[DIM];
    /** Core-affect valence weights (-). */
    static final double[] NEG_WEIGHT = new double[DIM];

    static {
        POS_WEIGHT[idx(JOY)] = 1.0; POS_WEIGHT[idx(HOPE)] = 0.7; POS_WEIGHT[idx(SATISFACTION)] = 0.9;
        POS_WEIGHT[idx(RELIEF)] = 0.9; POS_WEIGHT[idx(GRATITUDE)] = 0.8; POS_WEIGHT[idx(PRIDE)] = 0.8;
        POS_WEIGHT[idx(ADMIRATION)] = 0.6; POS_WEIGHT[idx(LOVE)] = 0.9;
        NEG_WEIGHT[idx(DISTRESS)] = 1.0; NEG_WEIGHT[idx(FEAR)] = 0.7; NEG_WEIGHT[idx(DISAPPOINTMENT)] = 0.9;
        NEG_WEIGHT[idx(FEAR_CONFIRMED)] = 0.9; NEG_WEIGHT[idx(ANGER)] = 0.85; NEG_WEIGHT[idx(SHAME)] = 0.85;
        NEG_WEIGHT[idx(REPROACH)] = 0.6; NEG_WEIGHT[idx(HATE)] = 0.9;
    }

    public static int idx(String emotion) {
        for (int i = 0; i < NAMES.length; i++) if (NAMES[i].equals(emotion)) return i;
        return -1;
    }

    public final String model;
    public final long at;
    public final String dominant;
    public final boolean neutral;
    public final double intensity;
    public final double margin;
    public final String runnerUp;
    public final double valence;
    public final double arousal;
    public final double confidence;
    public final String coreAffect;
    public final String explanation;
    public final List<String> contributingFactors;
    /** Unmodifiable map of all 17 OCC emotion intensities (0..1). */
    public final Map<String, Double> emotions;
    /** true only for the clearly-labelled research re-implementation of the legacy Engawa cue baseline. */
    public final boolean legacyBaseline;

    EmotionReading(String model, long at, double[] levels, double valence, double arousal, double confidence,
                   String coreAffect, String explanation, List<String> factors, boolean legacyBaseline) {
        this.model = model;
        this.at = at;
        this.legacyBaseline = legacyBaseline;
        LinkedHashMap<String, Double> m = new LinkedHashMap<>();
        double max = -1, second = -1; int best = 0, secondIdx = -1;
        for (int i = 0; i < DIM; i++) {
            double v = clamp01(levels[i]);
            m.put(NAMES[i], round4(v));
            if (v > max) { second = max; secondIdx = best; max = v; best = i; }
            else if (v > second) { second = v; secondIdx = i; }
        }
        this.emotions = Collections.unmodifiableMap(m);
        this.intensity = round4(Math.max(0, max));
        this.margin = round4(Math.max(0, max - Math.max(0, second)));
        this.neutral = max < 0.08;
        if (this.neutral) {
            this.dominant = "neutral";
            this.runnerUp = NAMES[best];
        } else {
            this.dominant = NAMES[best];
            this.runnerUp = secondIdx >= 0 ? NAMES[secondIdx] : "none";
        }
        this.valence = round4(clamp(valence, -1, 1));
        this.arousal = round4(clamp01(arousal));
        this.confidence = round4(clamp01(confidence));
        this.coreAffect = coreAffect == null ? coreAffect(this.valence, this.arousal) : coreAffect;
        this.explanation = explanation == null ? "" : explanation;
        this.contributingFactors = Collections.unmodifiableList(new ArrayList<>(factors == null ? List.of() : factors));
    }

    public double emotion(String name) {
        Double v = emotions.get(name);
        return v == null ? 0.0 : v;
    }

    public static String coreAffect(double valence, double arousal) {
        if (valence > 0.15) return arousal >= 0.45 ? "pleasant_activated" : "pleasant_deactivated";
        if (valence < -0.15) return arousal >= 0.45 ? "unpleasant_activated" : "unpleasant_deactivated";
        return "neutral";
    }

    public Map<String, Object> toJson() {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        m.put("model", model); m.put("at", at); m.put("dominant", dominant); m.put("neutral", neutral);
        m.put("intensity", intensity); m.put("margin", margin); m.put("runner_up", runnerUp);
        m.put("valence", valence); m.put("arousal", arousal); m.put("confidence", confidence);
        m.put("core_affect", coreAffect); m.put("legacy_baseline", legacyBaseline);
        m.put("explanation", explanation);
        m.put("contributing_factors", new ArrayList<>(contributingFactors));
        m.put("emotions", new LinkedHashMap<>(emotions));
        return m;
    }

    /** Narrative summary suitable for an explanation string or a report row. */
    public String summary() {
        return String.format(Locale.ROOT, "%s dominant=%s intensity=%.3f valence=%+.3f arousal=%.3f confidence=%.3f",
                model, dominant, intensity, valence, arousal, confidence);
    }

    static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    static double clamp01(double v) { return clamp(v, 0, 1); }
    static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }
}
