package dev.muse.plus;

/**
 * Phase 8 item 2: alignment between audio spans and video observations on one monotonic clock (uptimeMillis).
 *
 * An audio event is an interval [startMs, endMs] (a 250 ms block or a VAD utterance), not a single instant: an ASR
 * result is delivered after its decode latency, but its content belongs to the utterance span. The nearest video
 * observation is therefore measured against the whole span (distance 0 when a video sample falls inside it), which
 * removes the late-shift caused by stamping a phrase at its delivery time. Pure Java, no Android dependency.
 */
final class AudioVideoClock {
    /** {@code distanceMs}: distance from the span to the nearest observation; {@code signedOffsetMs}: observation - span centre. */
    record Skew(int index, long distanceMs, long signedOffsetMs) {}

    private AudioVideoClock() {}

    static long nearestPoint(long at, long[] observations) {
        long best = Long.MAX_VALUE;
        if (observations == null) return best;
        for (long observation : observations) {
            if (observation == Long.MIN_VALUE) continue;
            best = Math.min(best, Math.abs(at - observation));
        }
        return best;
    }

    /** 0 when {@code at} is inside [start, end], otherwise the distance to the closer endpoint. */
    static long distanceToSpan(long start, long end, long at) {
        long lo = Math.min(start, end), hi = Math.max(start, end);
        if (at < lo) return lo - at;
        if (at > hi) return at - hi;
        return 0;
    }

    /** Nearest video observation to the audio span; distance 0 if any observation falls inside the span. */
    static Skew nearestSpan(long start, long end, long[] observations) {
        long lo = Math.min(start, end), hi = Math.max(start, end);
        long centre = lo + (hi - lo) / 2;
        Skew best = new Skew(-1, Long.MAX_VALUE, 0);
        if (observations == null) return best;
        for (int i = 0; i < observations.length; i++) {
            long observation = observations[i];
            if (observation == Long.MIN_VALUE) continue;
            long distance = distanceToSpan(lo, hi, observation);
            if (distance < best.distanceMs()) best = new Skew(i, distance, observation - centre);
        }
        return best;
    }

    static double mean(long[] values) {
        if (values == null || values.length == 0) return 0;
        double total = 0;
        for (long value : values) total += value;
        return total / values.length;
    }
}
