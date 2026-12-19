package dev.engawa.psm;

/** Pure-Java hybrid adaptive forgetting score (mirrors the Python research prototype). */
public final class ForgettingPolicy {
    public static final long DAY_MS = 86_400_000L;
    private static final double[] LAYER_TAU = {0.002, 0.02, 0.12, 0.65, 1.35, 3.5, Double.POSITIVE_INFINITY};

    private ForgettingPolicy() {}

    public static double rehearsalStrength(int retrievalCount) {
        if (retrievalCount <= 0) return 1.0;
        return Math.min(1.65, 1.0 + 0.18 * Math.log1p(retrievalCount));
    }

    public static double retention(MemoryCard r, long nowMs) {
        if (r.pinned || r.layer == MemoryCard.Layer.L6_PINNED) return 1.0;
        double factor = LAYER_TAU[Math.max(0, Math.min(LAYER_TAU.length - 1, r.layer.ordinal()))];
        if (Double.isInfinite(factor)) return 1.0;
        double elapsedDays = Math.max(0L, nowMs - r.timestampMs) / (double) DAY_MS;
        double tau = 14.0 * factor * (0.55 + 1.65 * r.importance + 0.75 * r.emotionalSalience)
                * (0.75 + 0.45 * r.confidence);
        tau = Math.max(0.05, tau);
        double rec = Math.pow(1.0 + elapsedDays / tau, -0.7);
        return clamp01(rec * rehearsalStrength(r.retrievalCount));
    }

    /** Archives cold storage only; pinned L6 is never auto-forgotten; deletion is separate. */
    public static boolean shouldArchive(MemoryCard r, long nowMs) {
        if (r.pinned || r.layer == MemoryCard.Layer.L6_PINNED || r.archived || r.forgotten) return false;
        double ageDays = Math.max(0L, nowMs - r.timestampMs) / (double) DAY_MS;
        if (r.layer.ordinal() <= MemoryCard.Layer.L1_WORKING.ordinal()) return ageDays > 0.02;
        if (r.layer == MemoryCard.Layer.L2_SESSION) return ageDays > 0.5;
        double score = retention(r, nowMs);
        if (r.layer == MemoryCard.Layer.L3_DAILY_EPISODIC) return score < 0.22;
        if (r.layer == MemoryCard.Layer.L4_LONG_TERM_EPISODIC) return score < 0.16;
        return false;
    }

    public static void touch(MemoryCard r, long nowMs) {
        r.retrievalCount++;
        r.lastRetrievedAtMs = nowMs;
        // self-recall never changes confidence or truth; accessibility is derived.
    }

    private static double clamp01(double v) {
        return Double.isNaN(v) || Double.isInfinite(v) ? 0.0 : Math.max(0.0, Math.min(1.0, v));
    }
}
