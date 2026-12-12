package dev.muse.plus;

/**
 * Adapted from Miru's miru_emotion.py at commit cbea20b436a255e3cd26d952aaf952c003990b65.
 * Copyright Miru contributors. Apache License 2.0; see assets/notices/Miru-Apache-2.0-LICENSE.txt.
 * This Java port retains Miru's valence/arousal inertia and time-decay rules. Persistence,
 * input validation and the eight Muse-specific mood dimensions remain independent.
 */
final class MiruEmotionDynamics {
    private static final double NEW_WEIGHT = .6, OLD_WEIGHT = .4, RESTING_AROUSAL = .2;
    record State(double valence, double arousal, long updatedAt) {}

    static State decay(State state, long now) {
        double valence = finiteClamp(state.valence(), 0, -1, 1);
        double arousal = finiteClamp(state.arousal(), RESTING_AROUSAL, 0, 1);
        long elapsed = Math.max(0, now - state.updatedAt());
        if (elapsed < 6 * 60000L) return new State(valence, arousal, state.updatedAt());
        double factor = Math.pow(.9, Math.min(elapsed / 3600000.0, 24.0 * 365));
        return new State(round3(valence * factor), round3(RESTING_AROUSAL + (arousal - RESTING_AROUSAL) * factor), now);
    }

    static State update(State state, double valence, double arousal, long now) {
        State previous = decay(state, now);
        double nextValence = NEW_WEIGHT * finiteClamp(valence, 0, -1, 1) + OLD_WEIGHT * previous.valence();
        double nextArousal = NEW_WEIGHT * finiteClamp(arousal, RESTING_AROUSAL, 0, 1) + OLD_WEIGHT * previous.arousal();
        return new State(round3(finiteClamp(nextValence, 0, -1, 1)), round3(finiteClamp(nextArousal, RESTING_AROUSAL, 0, 1)), now);
    }
    private static double round3(double value) { return Math.rint(value * 1000) / 1000; }
    private static double finiteClamp(double value, double fallback, double low, double high) {
        return Double.isFinite(value) ? Math.max(low, Math.min(high, value)) : fallback;
    }
}
