package dev.engawa.psm;

/**
 * Pure-Java bounded multi-timescale emotion core (fast + slow layers, tanh saturating impulses).
 * All state stays in [0,1]; decays toward baseline; no permanent fixation. Existing body cue labels only.
 */
public final class BoundedEmotion {
    public static final String[] NAMES = {"joy", "distress", "tension", "interest", "warmth", "surprise", "sadness", "calm"};
    private static final double[] BASE = {0.12, 0.04, 0.03, 0.22, 0.28, 0.02, 0.02, 0.42};
    private static final double[] FAST_TAU_MIN = {9, 18, 6, 12, 24, 3, 40, 20};
    private static final double[] SLOW_TAU_MIN = {420, 720, 180, 480, 900, 240, 1440, 600};
    private double[] fast = BASE.clone(), slow = BASE.clone();
    private double moodValence = 0.10, moodArousal = 0.25;
    private long atMs = 0L;

    private static double clamp(double v, double lo, double hi) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return lo;
        return Math.max(lo, Math.min(hi, v));
    }

    public void advance(long nowMs) {
        double dtMin = Math.max(0.0, (nowMs - atMs) / 60000.0);
        if (dtMin <= 0) return;
        for (int i = 0; i < NAMES.length; i++) {
            slow[i] = BASE[i] + (slow[i] - BASE[i]) * Math.exp(-dtMin / SLOW_TAU_MIN[i]);
            double target = BASE[i] + (slow[i] - BASE[i]);
            double step = (target - fast[i]) * (1.0 - Math.exp(-dtMin / FAST_TAU_MIN[i]));
            fast[i] = clamp(fast[i] + step, 0.0, 1.0);
        }
        moodValence = clamp(0.10 + (moodValence - 0.10) * Math.exp(-dtMin / 900.0), -1.0, 1.0);
        moodArousal = clamp(0.25 + (moodArousal - 0.25) * Math.exp(-dtMin / 480.0), 0.0, 1.0);
        atMs = nowMs;
    }

    public void impulse(long nowMs, int emotionIndex, double value) {
        advance(nowMs);
        if (emotionIndex < 0 || emotionIndex >= NAMES.length) return;
        double v = (Double.isNaN(value) || Double.isInfinite(value)) ? 0.0 : value;
        double gained = Math.tanh(0.95 * v);
        fast[emotionIndex] = clamp(fast[emotionIndex] + gained * (0.42 + 0.58 * (1.0 - fast[emotionIndex])), 0.0, 1.0);
        slow[emotionIndex] = clamp(slow[emotionIndex] + 0.22 * gained * (1.0 - slow[emotionIndex]), 0.0, 1.0);
    }

    public double emotion(int index) {
        return clamp(0.75 * fast[index] + 0.25 * slow[index], 0.0, 1.0);
    }

    public double moodValence() { return moodValence; }
    public double moodArousal() { return moodArousal; }

    public String embodiedCue() {
        if (emotion(2) > 0.55) return "tense";
        if (emotion(0) > 0.58) return emotion(5) > 0.35 ? "win" : "interesting";
        if (emotion(6) > 0.5 || emotion(1) > 0.55) return "emotional_silence";
        if (emotion(5) > 0.5) return "surprise";
        if (emotion(3) > 0.42) return "curious_lean";
        if (emotion(7) > 0.55) return "rest";
        return "idle_alive";
    }
}
