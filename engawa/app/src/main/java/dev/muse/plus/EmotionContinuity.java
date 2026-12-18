package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Phase 9 item 5: continuous multi-emotion state. Ten dimensions persist, decay and coexist; intensity depends on
 * immediately preceding experience (a win after a long tense battle leaves joy + relief and a longer afterglow than
 * an easy win). It never invents a user's emotion: only observed device/story events feed it. Pure Java, virtual-time
 * friendly.
 */
final class EmotionContinuity {
    static final int JOY = 0, SADNESS = 1, SURPRISE = 2, TENSE = 3, RELIEF = 4, CURIOSITY = 5, ANTICIPATION = 6,
            CONFUSION = 7, EMPATHY = 8, EXCITEMENT = 9;
    static final String[] NAMES = {"joy", "sadness", "surprise", "tense", "relief", "curiosity", "anticipation",
            "confusion", "empathy", "excitement"};
    static final String[] LABELS = {"喜び", "悲しみ", "驚き", "緊張", "安心", "好奇心", "期待", "困惑", "共感", "興奮"};
    static final long[] HALF_LIFE = {18_000, 24_000, 3_500, 12_000, 16_000, 14_000, 10_000, 6_000, 16_000, 12_000};

    record Snapshot(double[] values, String dominant, double intensity, String expression, String label,
                    double afterglow, long updatedAt) {
        public double value(int dimension) { return dimension < 0 || dimension >= values.length ? 0 : values[dimension]; }
        String summary() {
            StringBuilder b = new StringBuilder();
            for (int i = 0; i < values.length; i++) if (values[i] >= .05) {
                if (b.length() > 0) b.append(' ');
                b.append(String.format(Locale.ROOT, "%s=%.2f", NAMES[i], values[i]));
            }
            return b.append(String.format(Locale.ROOT, " dominant=%s intensity=%.2f afterglow=%.2f expr=%s",
                    dominant, intensity, afterglow, expression)).toString();
        }
    }

    record Peak(String event, double base, double priorTension, long at) {}

    private final double[] level = new double[NAMES.length];
    private final long[] updated = new long[NAMES.length];
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private final ArrayDeque<Long> historyAt = new ArrayDeque<>();
    private long lastWinAt = Long.MIN_VALUE, lastTensionAt = Long.MIN_VALUE, last = Long.MIN_VALUE;
    private double lastWinJoy, lastWinRelief;
    private Peak lastPeak;

    private void decay(long now) {
        if (last == Long.MIN_VALUE) { last = now; return; }
        for (int i = 0; i < level.length; i++) {
            long from = updated[i] == 0 ? last : updated[i];
            long elapsed = Math.max(0, now - from);
            if (elapsed > 0 && level[i] > 0) level[i] *= Math.pow(.5, elapsed / (double) HALF_LIFE[i]);
            if (level[i] < .005) level[i] = 0;
            updated[i] = now;
        }
        last = now;
    }

    private void add(int dim, double amount) { level[dim] = clamp(level[dim] + amount); }

    /** event is one of the existing Mood/Appraisal cues; intensity is 0..1 (missing -> 0.6). */
    synchronized Snapshot observe(long nowMs, String event, double intensity) {
        decay(nowMs);
        String e = event == null ? "" : event;
        double i = Double.isFinite(intensity) ? clamp(intensity) : .6;
        history.addLast(e + ":" + String.format(Locale.ROOT, "%.2f", i));
        historyAt.addLast(nowMs);
        while (history.size() > 12) { history.removeFirst(); historyAt.removeFirst(); }
        switch (e) {
            case "win", "victory" -> {
                double priorTension = clamp(level[TENSE] * .75 + level[CONFUSION] * .25 + recentTension(nowMs) * .35);
                double joy = clamp((.42 + .5 * priorTension) * i);
                double relief = clamp((.16 + .48 * priorTension) * i);
                double excite = clamp((.28 + .42 * priorTension) * i);
                add(JOY, joy);
                add(RELIEF, relief);
                add(EXCITEMENT, excite);
                if (priorTension > .3) add(SURPRISE, .12 * priorTension);
                level[TENSE] *= .45;
                level[SADNESS] *= .6;
                lastWinAt = nowMs;
                lastWinJoy = joy;
                lastWinRelief = relief;
                lastPeak = new Peak(e, joy, priorTension, nowMs);
            }
            case "loss", "defeat", "lose" -> {
                add(SADNESS, .48 * i); add(TENSE, .16 * i); add(SURPRISE, .12 * i);
                level[JOY] *= .45; level[EXCITEMENT] *= .5; level[RELIEF] *= .4;
            }
            case "sad", "moved" -> {
                add(SADNESS, ("moved".equals(e) ? .28 : .42) * i);
                add(EMPATHY, ("moved".equals(e) ? .45 : .2) * i);
                if ("moved".equals(e)) add(JOY, .12 * i);
                level[JOY] *= .75; level[EXCITEMENT] *= .7;
            }
            case "tense", "scared", "worry", "nervous" -> {
                add(TENSE, .52 * i); add(ANTICIPATION, .12 * i);
                level[JOY] *= .7; level[RELIEF] *= .5;
                lastTensionAt = nowMs;
            }
            case "relief" -> {
                add(RELIEF, .5 * i); add(JOY, .16 * i);
                level[TENSE] *= .55; level[CONFUSION] *= .7;
                lastPeak = new Peak("relief", .5 * i, 0, nowMs);
            }
            case "surprise" -> { add(SURPRISE, .55 * i); add(CURIOSITY, .16 * i); level[CONFUSION] *= .8; }
            case "interesting", "curious", "focus" -> {
                add(CURIOSITY, ("focus".equals(e) ? .2 : .42) * i);
                add(ANTICIPATION, ("focus".equals(e) ? .14 : .16) * i);
                if ("focus".equals(e)) add(TENSE, .06 * i);
            }
            case "funny", "laugh" -> { add(JOY, .42 * i); add(EXCITEMENT, .24 * i); add(EMPATHY, .08 * i); }
            case "angry", "frustrated", "pout" -> {
                add(TENSE, .42 * i); add(CONFUSION, .08 * i);
                level[JOY] *= .7; level[EXCITEMENT] *= .75;
            }
            case "confused", "uncertain" -> { add(CONFUSION, .45 * i); add(CURIOSITY, .15 * i); }
            case "music" -> { add(JOY, .18 * i); add(EXCITEMENT, .2 * i); }
            case "talk" -> { add(EMPATHY, .1 * i); add(JOY, .05 * i); add(CURIOSITY, .04 * i); }
            case "night", "sleep" -> { level[EXCITEMENT] *= .5; level[TENSE] *= .7; add(RELIEF, .12 * i); }
            case "rest", "tea" -> { add(RELIEF, .2 * i); level[TENSE] *= .65; }
            default -> { if (!e.isEmpty()) add(CURIOSITY, .05 * i); }
        }
        updated[JOY] = nowMs;
        last = nowMs;
        return snapshot(nowMs);
    }
    private double recentTension(long nowMs) {
        return lastTensionAt != Long.MIN_VALUE && nowMs >= lastTensionAt && nowMs - lastTensionAt <= 30_000 ? .7 : 0;
    }

    synchronized Snapshot snapshot(long nowMs) {
        decay(nowMs);
        double[] copy = new double[level.length];
        System.arraycopy(level, 0, copy, 0, level.length);
        int best = 0;
        for (int i = 1; i < copy.length; i++) if (copy[i] > copy[best]) best = i;
        double max = copy[best];
        double afterglow = lastWinAt != Long.MIN_VALUE && nowMs >= lastWinAt && nowMs - lastWinAt <= 45_000
                ? clamp(afterglowWeight(nowMs, copy)) : 0;
        return new Snapshot(copy, max < .08 ? "neutral" : NAMES[best], max, expression(copy, best, max, afterglow),
                max < .08 ? "穏やか" : LABELS[best], afterglow, nowMs);
    }

    private double afterglowWeight(long nowMs, double[] values) {
        double age = (nowMs - lastWinAt) / 45_000.0;
        double fade = Math.max(0, 1 - age);
        return (values[JOY] * .6 + values[RELIEF] * .5 + values[EXCITEMENT] * .2) * fade
                + (lastWinRelief > .25 ? .12 : 0) * fade;
    }

    private static String expression(double[] v, int best, double max, double afterglow) {
        if (max < .12) return afterglow > .15 ? "happy" : "idle";
        if (v[TENSE] >= .45 && v[TENSE] >= v[JOY] * .8) return v[SURPRISE] >= .35 ? "surprise" : "worry";
        if (v[SURPRISE] >= .45) return "surprise";
        if (v[JOY] >= .38 || v[EXCITEMENT] >= .5) return v[JOY] >= .7 && v[EXCITEMENT] >= .45 ? "laugh" : "happy";
        if (v[RELIEF] >= .42) return v[JOY] >= .28 ? "happy" : "relaxed";
        if (v[EMPATHY] >= .34 && v[SADNESS] >= .18) return "tear";
        if (v[SADNESS] >= .32) return "sad";
        if (v[CURIOSITY] >= .38 || v[CONFUSION] >= .38) return "think";
        if (v[ANTICIPATION] >= .3) return "happy";
        return best == JOY ? "happy" : "idle";
    }

    synchronized String expression(long nowMs) { return snapshot(nowMs).expression(); }
    synchronized String label(long nowMs) { return snapshot(nowMs).label(); }
    synchronized double intensity(long nowMs) { return snapshot(nowMs).intensity(); }
    synchronized String dominant(long nowMs) { return snapshot(nowMs).dominant(); }
    synchronized double value(int dimension, long nowMs) { return snapshot(nowMs).value(dimension); }
    synchronized Peak lastPeak() { return lastPeak; }
    synchronized String summary(long nowMs) { return snapshot(nowMs).summary(); }
    synchronized void reset() {
        java.util.Arrays.fill(level, 0); java.util.Arrays.fill(updated, 0);
        history.clear(); historyAt.clear(); last = Long.MIN_VALUE; lastWinAt = Long.MIN_VALUE;
        lastTensionAt = Long.MIN_VALUE; lastWinJoy = 0; lastWinRelief = 0; lastPeak = null;
    }
    synchronized java.util.List<String> history() { return java.util.List.copyOf(history); }
    private static double clamp(double v) { return Double.isFinite(v) ? Math.max(0, Math.min(1, v)) : 0; }
}
