package dev.muse.research.runtime;

/** Collapses accessibility event bursts to at most one schedule evaluation per window. */
public final class EventCoalescer {
    private final long windowMs;
    private long lastFireMs = Long.MIN_VALUE / 2;
    private boolean pending;
    private long pendingDueMs;
    private String pendingPkg = "";

    public EventCoalescer(long windowMs) { this.windowMs = windowMs; }

    /** True when schedule() should run now; false when the event was coalesced. */
    public boolean onEvent(long nowMs, String pkg) {
        if (lastFireMs < 0 || nowMs - lastFireMs >= windowMs) {
            lastFireMs = nowMs;
            pending = false;
            return true;
        }
        pending = true;
        pendingDueMs = lastFireMs + windowMs;
        pendingPkg = pkg;
        return false;
    }

    public boolean fireDue(long nowMs) {
        if (pending && nowMs >= pendingDueMs) {
            pending = false;
            lastFireMs = nowMs;
            return true;
        }
        return false;
    }

    public String pendingPackage() { return pendingPkg; }
    public long lateByMs(long nowMs) { return 0; }
}
