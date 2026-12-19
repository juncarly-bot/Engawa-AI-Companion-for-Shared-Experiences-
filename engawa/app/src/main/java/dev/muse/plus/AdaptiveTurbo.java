package dev.muse.plus;

/**
 * Adaptive Turbo observation interval (research Phase 2/3 Observation Interval Law): a 3 s base misses 86.0% of
 * short game events at the old 10-35 s sampling, while 3 s base plus a 1.1-1.5 s burst on audio/visual triggers
 * cuts the miss rate to 13.3%. Static screens back off to 10-20 s, and power/thermal/backpressure conditions force
 * the slow mode automatically.
 *
 * This class decides only how often the screen is sampled. It never calls a model: thought, speech and body
 * reactions keep their own independent cadences (AutonomyHost call budget + engine thresholds, Mood/gesture
 * cooldowns), so a 3 s observation cadence never becomes a 3 s API cadence.
 */
final class AdaptiveTurbo {
    static final long BASE_MS = 3000;
    static final long BURST_MS = 1200;        // inside the researched 1.1-1.5 s window
    static final long BURST_HOLD_MS = 5000;   // 4-6 s of fast sampling after a trigger
    static final long STATIC_FIRST_MS = 10000;
    static final long STATIC_MAX_MS = 20000;
    static final long SLOW_MS = 20000;
    static final long MIN_GAP_MS = 1100;
    static final int STATIC_AFTER_FRAMES = 3;
    static final int STATIC_MAX_AFTER_FRAMES = 6;

    /** What happened since the last sample and what the device can afford. */
    record Signals(boolean audioTrigger, boolean visualTrigger, boolean importantEvent, boolean unchanged,
                   boolean conserve, boolean thermalWarning, boolean batteryLow, boolean backpressure) {
        static Signals quiet(boolean unchanged) { return new Signals(false, false, false, unchanged, false, false, false, false); }
        static Signals audio(boolean unchanged) { return new Signals(true, false, false, unchanged, false, false, false, false); }
        static Signals visual(boolean unchanged) { return new Signals(false, true, false, unchanged, false, false, false, false); }
        static Signals important(boolean unchanged) { return new Signals(false, false, true, unchanged, false, false, false, false); }
        Signals slow(boolean conserve, boolean thermalWarning, boolean batteryLow, boolean backpressure) {
            return new Signals(audioTrigger, visualTrigger, importantEvent, unchanged, conserve, thermalWarning, batteryLow, backpressure);
        }
    }

    private long burstUntil = Long.MIN_VALUE;
    private int unchangedStreak;
    private long lastAt = Long.MIN_VALUE;

    /** True when power saving, a battery at or below 20%, thermal warning or frame backpressure forces slow mode. */
    static boolean mustSlow(Signals s) {
        return s.conserve() || s.thermalWarning() || s.batteryLow() || s.backpressure();
    }

    /**
     * Next observation interval in ms. {@code configured}: the user's existing observe interval in ms (0 or negative
     * means the default). Turbo caps the normal cadence at {@link #BASE_MS}; a user choice below the research base is
     * still honoured down to {@link #MIN_GAP_MS}.
     */
    long next(long configured, Signals s, long atMs) { return decide(configured, s, atMs, true); }
    long next(Signals s, long atMs) { return next(0, s, atMs); }

    /**
     * Same decision as {@link #next} without changing burst/streak state. Reschedule-only wakes (accessibility
     * events, recover, replay) must not mutate the observation state machine; only a real capture commits.
     */
    long preview(long configured, Signals s, long atMs) { return decide(configured, s, atMs, false); }

    private long decide(long configured, Signals s, long atMs, boolean commit) {
        if (mustSlow(s)) {
            if (commit) {
                burstUntil = Long.MIN_VALUE;
                unchangedStreak = 0;
                lastAt = atMs;
            }
            return SLOW_MS;
        }
        boolean trigger = s.audioTrigger() || s.visualTrigger() || s.importantEvent();
        long burst = burstUntil;
        if (trigger) burst = Math.max(burst, atMs + BURST_HOLD_MS);
        int streak = s.unchanged() ? unchangedStreak + 1 : 0;
        long base = configured > 0 ? Math.min(BASE_MS, Math.max(MIN_GAP_MS, configured)) : BASE_MS;
        long interval;
        if (atMs < burst) interval = BURST_MS;
        else if (streak >= STATIC_MAX_AFTER_FRAMES) interval = STATIC_MAX_MS;
        else if (streak >= STATIC_AFTER_FRAMES) interval = STATIC_FIRST_MS;
        else interval = base;
        if (commit) {
            burstUntil = burst;
            unchangedStreak = streak;
            lastAt = atMs;
        }
        return Math.max(MIN_GAP_MS, interval);
    }

    boolean bursting(long atMs) { return atMs < burstUntil; }
    int unchangedStreak() { return unchangedStreak; }
    long lastAt() { return lastAt; }

    /** Observation mode exposed to Astra (never contains screen text). */
    static String mode(Signals s, long intervalMs) {
        if (mustSlow(s)) return "減速";
        if (intervalMs <= BURST_MS) return "重要場面";
        if (intervalMs >= STATIC_FIRST_MS) return "静止";
        return "通常観察";
    }

    void reset() {
        burstUntil = Long.MIN_VALUE;
        unchangedStreak = 0;
        lastAt = Long.MIN_VALUE;
    }
}
