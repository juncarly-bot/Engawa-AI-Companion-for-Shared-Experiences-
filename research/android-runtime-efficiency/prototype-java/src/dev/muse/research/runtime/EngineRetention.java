package dev.muse.research.runtime;

/** Keeps YAMNet / SenseVoice loaded across short pauses; unloads after an idle TTL. */
public final class EngineRetention {
    private final long idleUnloadMs;
    private boolean loaded;
    private long pausedSinceMs = Long.MIN_VALUE;
    private int loads, reusedResumes, unloads;

    public EngineRetention(long idleUnloadMs) { this.idleUnloadMs = idleUnloadMs; }
    public EngineRetention() { this(300_000L); }

    public boolean startSession(long nowMs) {
        tick(nowMs);
        pausedSinceMs = Long.MIN_VALUE;
        if (loaded) { reusedResumes++; return false; }
        loaded = true;
        loads++;
        return true;
    }

    public void pause(long nowMs) {
        if (loaded && pausedSinceMs == Long.MIN_VALUE) pausedSinceMs = nowMs;
    }

    public void tick(long nowMs) {
        if (loaded && pausedSinceMs != Long.MIN_VALUE && nowMs - pausedSinceMs >= idleUnloadMs) {
            loaded = false;
            pausedSinceMs = Long.MIN_VALUE;
            unloads++;
        }
    }

    public boolean loaded() { return loaded; }
    public int loads() { return loads; }
    public int reusedResumes() { return reusedResumes; }
    public int unloads() { return unloads; }
}
