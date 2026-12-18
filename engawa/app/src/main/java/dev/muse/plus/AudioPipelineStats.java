package dev.muse.plus;

import java.util.Locale;

/**
 * Phase 8 item 2: counters of one bounded audio consumer (YAMNet or SenseVoice). The evidence flag keeps a real
 * on-device decode ({@link Evidence#REAL_DECODE}, SenseVoice) separate from the synthetic slow consumer used by the
 * timing device test ({@link Evidence#PSEUDO_LOAD}); the numbers are never mixed in reports. No Android dependency.
 */
final class AudioPipelineStats {
    enum Evidence { REAL_DECODE, PSEUDO_LOAD }

    record Snapshot(Evidence evidence, long offered, long delivered, long dropped, int maxDepth, int lastDepth,
                    long decodeCount, double decodeMeanMs, double decodeMaxMs, double latencyMeanMs,
                    double latencyMaxMs, long simulatedDecodeMs) {
        /** One line for the Phase 7/8 metrics files (numbers only, no audio or text). */
        String line(String name) {
            return String.format(Locale.ROOT,
                    "%s evidence=%s offered=%d delivered=%d dropped=%d maxDepth=%d lastDepth=%d decodeCount=%d decodeMeanMs=%.2f decodeMaxMs=%.2f latencyMeanMs=%.2f latencyMaxMs=%.2f simulatedDecodeMs=%d",
                    name, evidence.name().toLowerCase(Locale.ROOT), offered, delivered, dropped, maxDepth, lastDepth,
                    decodeCount, decodeMeanMs, decodeMaxMs, latencyMeanMs, latencyMaxMs, simulatedDecodeMs);
        }
    }

    private final Evidence evidence;
    private final long simulatedDecodeMs;
    private long offered, delivered, dropped, decodeCount;
    private int depth, maxDepth;
    private double decodeTotalMs, decodeMaxMs, latencyTotalMs, latencyMaxMs;

    AudioPipelineStats(Evidence evidence) { this(evidence, 0); }

    AudioPipelineStats(Evidence evidence, long simulatedDecodeMs) {
        this.evidence = evidence == null ? Evidence.REAL_DECODE : evidence;
        this.simulatedDecodeMs = Math.max(0, simulatedDecodeMs);
    }

    /** An item entered the consumer queue; {@code queueDepth} is the depth after the offer. */
    synchronized void offered(int queueDepth) {
        offered++;
        queueDepth(queueDepth);
    }

    /** Update the observed depth without counting an offer (e.g. idle poll). */
    synchronized void queueDepth(int queueDepth) {
        depth = Math.max(0, queueDepth);
        maxDepth = Math.max(maxDepth, depth);
    }

    /** Queue eviction or an item skipped before decode. Only queued/lost items are counted here. */
    synchronized void dropped(long count) {
        if (count > 0) dropped += count;
        depth = Math.max(0, depth - (int) Math.max(0, count));
    }

    /** A decoded result reached its delivery callback. */
    synchronized void delivered(long latencyMs, double decodeMs) {
        delivered++;
        depth = Math.max(0, depth - 1);
        if (decodeMs >= 0) {
            decodeCount++;
            decodeTotalMs += decodeMs;
            decodeMaxMs = Math.max(decodeMaxMs, decodeMs);
        }
        if (latencyMs >= 0) {
            latencyTotalMs += latencyMs;
            latencyMaxMs = Math.max(latencyMaxMs, latencyMs);
        }
    }

    synchronized Snapshot snapshot() {
        return new Snapshot(evidence, offered, delivered, dropped, maxDepth, depth, decodeCount,
                decodeCount == 0 ? 0 : decodeTotalMs / decodeCount, decodeMaxMs,
                delivered == 0 ? 0 : latencyTotalMs / delivered, latencyMaxMs, simulatedDecodeMs);
    }

    synchronized void reset() {
        offered = delivered = dropped = decodeCount = 0;
        depth = maxDepth = 0;
        decodeTotalMs = decodeMaxMs = latencyTotalMs = latencyMaxMs = 0;
    }
}
