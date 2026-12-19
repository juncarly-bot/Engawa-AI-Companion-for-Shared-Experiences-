package dev.engawa.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Phase C temporal emotion model (pure Java, zero Android dependency).
 * An emotion episode progresses through onset -> peak -> sustain -> release -> afterglow -> baseline.
 * Numeric inputs (OCC-compatible intensity / valence / arousal / expectation gap / payoff / prediction / correction)
 * are mapped to one of 20 authored scenarios. Residues decay over time and modulate the amplitude of later body
 * reactions (same event yields different intensity depending on sustained emotion).
 */
public final class EmotionDynamics {
    public record Posture(double sway, double bob, double tilt, double turn, double nod, double ear,
                          double gazeX, double gazeY, double browLift, double browAngle) {}

    public record Spec(String id, String label, String family, String style, double stylePower,
                       double valence, double arousal, double attack, double peak, double sustain,
                       double release, double afterglow, double afterglowLevel, Posture posture) {
        public double totalDuration() { return attack + peak + sustain + release + afterglow; }
    }

    public record Output(boolean active, boolean done, String phase, String specId, String style, double weight,
                         double stylePower, double effectivePower, double intensity, double valence, double arousal,
                         double afterglow, double localTime, double totalDuration, Spec spec, double intensityScale) {
        public double emotionWeight() { return weight; }
    }

    private static final int R_POSITIVE = 0, R_NEGATIVE = 1, R_TENSION = 2, R_SURPRISE = 3, R_CALM = 4;
    private static final double[] RESIDUE_DECAY_SEC = {10.0, 12.0, 9.0, 5.0, 14.0};

    public static final Map<String, Spec> SPECS;
    static {
        Map<String, Spec> m = new LinkedHashMap<>();
        put(m, "joy_small", "小さな喜び", "positive", "happy", 0.75, 0.55, 0.45,
                0.18, 0.15, 1.20, 0.70, 0.80, 0.25,
                post(0.4, -1.5, 1.5, 0.3, 0.4, 0.25, 0.2, 0.0, 0.6, 0.2));
        put(m, "joy_big", "大きな喜び", "positive", "excited", 0.95, 0.85, 0.80,
                0.14, 0.20, 2.00, 0.90, 1.20, 0.30,
                post(1.5, -4.0, 2.0, 0.5, 0.8, 0.5, 0.3, -0.2, 1.0, 0.4));
        put(m, "comeback_victory", "逆転勝利", "positive", "laugh_big", 1.0, 0.90, 0.95,
                0.10, 0.35, 2.40, 1.00, 1.50, 0.32,
                post(2.2, -6.0, 3.0, -1.5, 1.0, 0.7, 0.2, -1.0, 1.2, 0.6));
        put(m, "unexpected_defeat", "予想外の敗北", "negative", "sad", 0.95, -0.80, 0.35,
                0.35, 0.20, 1.80, 1.10, 1.40, 0.28,
                post(-0.4, 2.5, -2.5, -0.4, 2.5, -0.45, -0.4, 1.4, -1.0, -1.2));
        put(m, "anger", "怒り", "negative", "angry", 0.92, -0.70, 0.80,
                0.12, 0.15, 1.10, 0.80, 0.70, 0.20,
                post(-0.8, -1.2, 1.0, 0.4, -0.8, -0.3, 0.0, 0.0, -0.8, 1.5));
        put(m, "disappointment", "落胆", "negative", "sad", 0.75, -0.60, 0.30,
                0.45, 0.15, 1.50, 1.00, 1.20, 0.26,
                post(-0.2, 1.5, -1.5, -0.2, 1.8, -0.35, 0.0, 1.0, -0.6, -0.8));
        put(m, "surprise", "驚き", "surprise", "surprise", 1.0, 0.10, 0.90,
                0.06, 0.18, 0.45, 0.55, 0.70, 0.22,
                post(0.0, -3.0, 0.5, -0.4, -0.8, 0.7, 0.0, -0.8, 1.2, 0.0));
        put(m, "tension", "緊張", "tension", "serious", 0.90, -0.15, 0.75,
                0.20, 0.20, 2.80, 0.90, 0.80, 0.20,
                post(-0.2, -1.5, 0.8, 0.5, -0.5, 0.2, 0.0, -0.2, -0.6, 1.0));
        put(m, "relief", "安堵", "calm", "relaxed", 0.82, 0.40, 0.25,
                0.28, 0.15, 1.20, 0.90, 1.10, 0.24,
                post(0.3, 1.4, 0.8, 0.2, 0.8, 0.1, 0.0, 0.4, 0.2, -0.3));
        put(m, "moved", "感動", "negative", "tear", 0.90, 0.20, 0.45,
                0.55, 0.25, 2.40, 1.30, 1.80, 0.30,
                post(0.2, 0.8, 1.2, 0.2, 1.8, -0.15, 0.0, 0.8, 0.4, -0.8));
        put(m, "confusion", "困惑", "curious", "confused", 0.85, -0.10, 0.45,
                0.25, 0.15, 1.30, 0.85, 0.80, 0.22,
                post(0.2, 0.2, 2.0, 1.5, 0.3, 0.2, 1.8, 0.6, 0.8, -0.8));
        put(m, "curiosity", "好奇心", "curious", "curious", 0.88, 0.25, 0.55,
                0.25, 0.20, 1.80, 0.80, 0.90, 0.22,
                post(0.3, -1.2, 2.4, 1.8, 0.2, 0.4, 1.5, -0.2, 1.0, 0.2));
        put(m, "shyness", "照れ", "calm", "shy", 0.92, 0.10, 0.45,
                0.35, 0.18, 1.20, 0.90, 1.00, 0.24,
                post(-0.2, 0.4, -1.8, -1.2, 0.6, -0.2, -2.0, 1.0, 0.3, -0.6));
        put(m, "suspicion", "疑い", "tension", "think", 0.86, -0.15, 0.50,
                0.30, 0.20, 1.80, 0.90, 0.90, 0.20,
                post(0.0, 0.2, 1.2, 0.8, 0.0, 0.15, -1.8, 0.4, 0.4, 1.0));
        put(m, "joke_idea", "冗談を思いつく", "positive", "surprise_mild", 0.82, 0.50, 0.70,
                0.08, 0.15, 0.35, 0.55, 0.70, 0.20,
                post(0.2, -2.0, 0.8, 0.3, -0.4, 0.5, 0.3, -1.0, 1.4, 0.3));
        put(m, "mischievous_smile", "いたずらっぽい笑顔", "positive", "smug", 0.90, 0.45, 0.50,
                0.30, 0.20, 1.60, 0.85, 1.00, 0.24,
                post(0.4, -0.4, 1.8, 0.8, 0.2, 0.35, 1.8, 0.0, 0.8, 0.8));
        put(m, "exasperated", "呆れた反応", "tension", "pout", 0.90, -0.30, 0.50,
                0.20, 0.15, 1.20, 0.80, 0.80, 0.20,
                post(-0.2, 0.3, -1.5, -1.2, 0.6, -0.25, -1.2, 0.2, -0.4, 0.6));
        put(m, "prediction_miss", "過去の予想が外れた反応", "negative", "confused", 0.90, -0.25, 0.55,
                0.14, 0.18, 1.10, 0.95, 1.00, 0.24,
                post(-0.2, 0.8, -1.2, -0.8, 0.5, -0.2, -1.5, 0.6, 1.0, -1.0));
        put(m, "focus", "集中", "calm", "focus", 0.90, 0.10, 0.30,
                0.45, 0.25, 3.20, 1.00, 1.00, 0.22,
                post(0.0, -1.2, 0.6, 0.0, -0.3, 0.15, 0.0, 0.2, -0.4, 0.6));
        put(m, "quiet_empathy", "静かな共感", "calm", "relaxed", 0.80, 0.25, 0.25,
                0.65, 0.25, 3.00, 1.40, 1.60, 0.26,
                post(0.2, 0.9, 1.0, 0.2, 1.3, -0.1, 0.4, 0.7, 0.2, -0.5));
        SPECS = Collections.unmodifiableMap(m);
    }

    private static Posture post(double sway, double bob, double tilt, double turn, double nod, double ear,
                                double gazeX, double gazeY, double browLift, double browAngle) {
        return new Posture(sway, bob, tilt, turn, nod, ear, gazeX, gazeY, browLift, browAngle);
    }

    private static void put(Map<String, Spec> m, String id, String label, String family, String style,
                            double stylePower, double valence, double arousal,
                            double attack, double peak, double sustain, double release, double afterglow,
                            double afterglowLevel, Posture posture) {
        m.put(id, new Spec(id, label, family, style, stylePower, valence, arousal,
                attack, peak, sustain, release, afterglow, afterglowLevel, posture));
    }

    private Spec activeSpec;
    private double activeStart;
    private double activeIntensity = 1.0;
    private double activeDuration = 1.0;
    private final double[] residue = new double[5];
    private double lastReactionScale = 1.0;

    public static Spec spec(String id) { return id == null ? null : SPECS.get(id); }
    public static Map<String, Spec> specs() { return SPECS; }
    public static boolean known(String id) { return id != null && SPECS.containsKey(id); }

    public boolean isActive() { return activeSpec != null; }
    public Spec activeSpec() { return activeSpec; }
    public double lastReactionScale() { return lastReactionScale; }
    public double positiveResidue() { return residue[R_POSITIVE]; }
    public double negativeResidue() { return residue[R_NEGATIVE]; }
    public double tensionResidue() { return residue[R_TENSION]; }
    public double surpriseResidue() { return residue[R_SURPRISE]; }
    public double calmResidue() { return residue[R_CALM]; }

    public void clear() { activeSpec = null; }

    public Spec trigger(String specId, double nowSec, double intensityScale, double durationScale) {
        Spec spec = spec(specId);
        if (spec == null) return null;
        activeSpec = spec;
        activeStart = finite(nowSec, 0);
        activeIntensity = clamp(finite(intensityScale, 1.0), 0.05, 1.5);
        activeDuration = clamp(finite(durationScale, 1.0), 0.25, 3.0);
        int idx = residueIndex(spec.family());
        if (idx >= 0) residue[idx] = clamp(residue[idx] + 0.55 * activeIntensity, 0, 1);
        return spec;
    }

    /** Numeric OCC-compatible interface: maps cognitive/appraisal numbers to one authored episode. */
    public Spec triggerFromOcc(double intensity, double valence, double arousal, double expectationGap,
                               boolean payoff, boolean hit, boolean miss, boolean correction, double nowSec) {
        double i = clamp(finite(intensity, 0), 0, 1);
        double v = clamp(finite(valence, 0), -1, 1);
        double a = clamp(finite(arousal, 0), 0, 1);
        double g = clamp(finite(expectationGap, 0), 0, 1);
        String id;
        if (correction) id = "surprise";
        else if (payoff) id = v < -0.15 ? "moved" : (a >= 0.65 || i >= 0.75 ? "comeback_victory" : "joy_big");
        else if (hit) id = v >= 0.2 ? "joy_big" : "relief";
        else if (miss) id = "prediction_miss";
        else if (v <= -0.4 && a >= 0.55) id = "anger";
        else if (v <= -0.25) id = i >= 0.65 ? "unexpected_defeat" : "disappointment";
        else if (v >= 0.45 && a >= 0.65) id = "joy_big";
        else if (g >= 0.6 && a >= 0.55) id = "surprise";
        else if (g >= 0.5) id = "confusion";
        else if (a >= 0.7 && i >= 0.55) id = "surprise";
        else if (v >= 0.2) id = "joy_small";
        else if (i <= 0.35 && a <= 0.45) id = "focus";
        else id = "curiosity";
        return trigger(id, nowSec, 0.75 + 0.35 * i, 1.0);
    }

    public void step(double dt) {
        dt = clamp(finite(dt, 0), 0, 0.1);
        for (int i = 0; i < residue.length; i++) {
            residue[i] = clamp(residue[i] * Math.exp(-dt / RESIDUE_DECAY_SEC[i]), 0, 1);
            if (residue[i] < 0.0005) residue[i] = 0;
        }
    }

    public Output evaluate(double nowSec) {
        Spec spec = activeSpec;
        if (spec == null) return baseline("", 0);
        double a = spec.attack(), p = spec.peak(), su = spec.sustain(), r = spec.release(), ag = spec.afterglow();
        double total = (a + p + su + r + ag) * activeDuration;
        if (finite(nowSec, 0) < activeStart) {
            return new Output(false, false, "baseline", spec.id(), "idle", 0, 0, 0, 0, 0, 0, 0,
                    0, total, spec, activeIntensity);
        }
        double local = Math.max(0, finite(nowSec, 0) - activeStart);
        if (local >= total) {
            activeSpec = null;
            return new Output(false, true, "baseline", spec.id(), "idle", 0, 0, 0, 0, 0, 0, 0,
                    total, total, spec, activeIntensity);
        }
        String phase;
        double weight, afterglow = 0;
        if (local < a * activeDuration) {
            phase = "onset";
            weight = easeOutCubic(local / (a * activeDuration));
        } else if (local < (a + p) * activeDuration) {
            phase = "peak";
            weight = 1.0;
        } else if (local < (a + p + su) * activeDuration) {
            phase = "sustain";
            double u = (local - (a + p) * activeDuration) / (su * activeDuration);
            weight = lerp(1.0, 0.82, smoothstep(u));
        } else if (local < (a + p + su + r) * activeDuration) {
            phase = "release";
            double u = (local - (a + p + su) * activeDuration) / (r * activeDuration);
            weight = lerp(0.82, spec.afterglowLevel(), smoothstep(u));
            afterglow = weight / Math.max(0.001, spec.afterglowLevel());
        } else {
            phase = "afterglow";
            double u = (local - (a + p + su + r) * activeDuration) / (ag * activeDuration);
            weight = spec.afterglowLevel() * (1 - smoothstep(u));
            afterglow = 1 - smoothstep(u);
        }
        double stylePower = clamp(spec.stylePower() * weight, 0, 1.2);
        double effectivePower = clamp(spec.stylePower() * activeIntensity * weight, 0, 1.5);
        double intensity = clamp(activeIntensity * weight, 0, 1.5);
        return new Output(true, false, phase, spec.id(), spec.style(), weight, stylePower, effectivePower,
                intensity, spec.valence(), spec.arousal(), afterglow, local, total, spec, activeIntensity);
    }

    private static Output baseline(String specId, double intensityScale) {
        return new Output(false, true, "baseline", specId, "idle", 0, 0, 0, 0, 0, 0, 0, 0, 0, null, intensityScale);
    }

    /** Residue-modulated reaction amplitude for the next body action (0.65..1.25). */
    public double reactionScale(String actionId, String emotion) {
        String e = emotion == null ? "" : emotion;
        double scale = 1.0;
        if (e.equals("happy") || e.equals("laugh") || e.equals("laugh_big") || e.equals("excited")) {
            scale += 0.18 * residue[R_POSITIVE] - 0.22 * residue[R_NEGATIVE] - 0.08 * residue[R_TENSION];
        } else if (e.equals("surprise") || e.equals("worry") || e.equals("serious")) {
            scale += 0.12 * residue[R_TENSION] + 0.06 * residue[R_POSITIVE] - 0.05 * residue[R_NEGATIVE];
        } else if (e.equals("sad") || e.equals("tear") || e.equals("relaxed") || e.equals("sleep")) {
            scale += 0.10 * residue[R_NEGATIVE] + 0.04 * residue[R_CALM] - 0.08 * residue[R_POSITIVE];
        } else {
            scale += 0.05 * residue[R_POSITIVE] + 0.04 * residue[R_CALM];
        }
        lastReactionScale = clamp(scale, 0.65, 1.25);
        return lastReactionScale;
    }

    /** Adds a small residue for manual (non-episodic) emotions, mirroring the JS engine. */
    public void noteManualEmotion(String emotion, double power) {
        int idx;
        if (emotion == null) return;
        idx = switch (emotion) {
            case "happy", "excited", "laugh", "laugh_big" -> R_POSITIVE;
            case "sad", "tear", "cry", "angry", "pout" -> R_NEGATIVE;
            case "serious", "worry" -> R_TENSION;
            case "shy", "relaxed", "focus" -> R_CALM;
            default -> -1;
        };
        if (idx >= 0) residue[idx] = clamp(residue[idx] + 0.15 * clamp(power, 0, 1.5), 0, 1);
    }

    private static int residueIndex(String family) {
        if (family == null) return -1;
        return switch (family) {
            case "positive" -> R_POSITIVE;
            case "negative" -> R_NEGATIVE;
            case "tension" -> R_TENSION;
            case "surprise" -> R_SURPRISE;
            case "calm" -> R_CALM;
            default -> -1;
        };
    }

    static double clamp(double v, double lo, double hi) { return v < lo ? lo : Math.min(v, hi); }
    static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    static double smoothstep(double t) { t = clamp(t, 0, 1); return t * t * (3 - 2 * t); }
    static double easeOutCubic(double t) { t = clamp(t, 0, 1); double u = 1 - t; return 1 - u * u * u; }
    static double finite(double v, double fallback) { return Double.isFinite(v) ? v : fallback; }
}
