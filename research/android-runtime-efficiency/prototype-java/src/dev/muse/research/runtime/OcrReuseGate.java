package dev.muse.research.runtime;

/** Skips OCR on visually unchanged frames with bounded staleness. */
public final class OcrReuseGate {
    public static final int MAX_SKIP_STREAK = 4;
    public static final long MAX_STALE_MS = 60_000L;
    private int skipsInRow;
    private long lastOcrMs = Long.MIN_VALUE / 2;

    public boolean shouldRunOcr(long nowMs, boolean visualChanged, boolean reuseEnabled) {
        if (!reuseEnabled || visualChanged) {
            skipsInRow = 0;
            lastOcrMs = nowMs;
            return true;
        }
        if (skipsInRow >= MAX_SKIP_STREAK || nowMs - lastOcrMs >= MAX_STALE_MS) {
            skipsInRow = 0;
            lastOcrMs = nowMs;
            return true;
        }
        skipsInRow++;
        return false;
    }
}
