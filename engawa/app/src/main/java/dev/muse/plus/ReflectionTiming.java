package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.Locale;

/**
 * Phase 11 non-intrusive timing gate for spontaneous world-model reflections: never while the user or media is
 * speaking, during tense scenes, while a bubble/answer is active, or under power saving; minimum gap between
 * reflections, longer gap for the same target key, and a rolling-window rate limit. Pure Java and bounded.
 */
final class ReflectionTiming {
    static final long DEFAULT_MIN_GAP_MS = 90_000;
    static final long DEFAULT_REPEAT_GAP_MS = 300_000;
    static final long DEFAULT_WINDOW_MS = 600_000;
    static final int DEFAULT_MAX_PER_WINDOW = 2;

    private final long minGapMs, repeatGapMs, windowMs;
    private final int maxPerWindow;
    private final ArrayDeque<Long> recent = new ArrayDeque<>();
    private long lastAt = Long.MIN_VALUE / 4;
    private String lastKey = "";
    private String lastReason = "";
    private long blockedCount, spokenCount;

    ReflectionTiming() { this(DEFAULT_MIN_GAP_MS, DEFAULT_REPEAT_GAP_MS, DEFAULT_WINDOW_MS, DEFAULT_MAX_PER_WINDOW); }

    ReflectionTiming(long minGapMs, long repeatGapMs, long windowMs, int maxPerWindow) {
        this.minGapMs = Math.max(0, minGapMs);
        this.repeatGapMs = Math.max(this.minGapMs, repeatGapMs);
        this.windowMs = Math.max(1, windowMs);
        this.maxPerWindow = Math.max(1, maxPerWindow);
    }

    /** Empty string when allowed; otherwise a stable reason code (numbers/state only, safe for traces). */
    String blockReason(long nowMs, String targetKey, boolean speaking, boolean answering, boolean bubbleVisible,
                       boolean userSpeaking, boolean mediaDialogue, boolean tense, boolean conservePower,
                       PersonalAdaptationPort adaptation) {
        if (speaking || answering || bubbleVisible) return block("BUSY");
        if (userSpeaking) return block("USER_SPEAKING");
        if (mediaDialogue) return block("MEDIA_DIALOGUE");
        if (tense) return block("TENSE");
        if (conservePower) return block("POWER_SAVE");
        double scale = adaptation == null ? 1.0 : clamp(adaptation.timingScale());
        long minGap = (long) (minGapMs * scale);
        if (nowMs - lastAt < minGap) return block("COOLDOWN");
        String key = targetKey == null ? "" : targetKey;
        if (!key.isEmpty() && key.equals(lastKey) && nowMs - lastAt < (long) (repeatGapMs * scale)) return block("REPEAT");
        prune(nowMs);
        if (recent.size() >= maxPerWindow) return block("RATE_LIMIT");
        lastReason = "";
        return "";
    }

    private String block(String reason) { blockedCount++; lastReason = reason; return reason; }

    /** Records that a reflection was actually spoken/shown. */
    void spoken(long nowMs, String targetKey) {
        lastAt = nowMs;
        lastKey = targetKey == null ? "" : targetKey;
        recent.addLast(nowMs);
        spokenCount++;
        prune(nowMs);
    }

    void reset() {
        recent.clear();
        lastAt = Long.MIN_VALUE / 4;
        lastKey = "";
        lastReason = "";
    }

    private void prune(long nowMs) {
        while (!recent.isEmpty() && nowMs - recent.peekFirst() >= windowMs) recent.removeFirst();
    }

    private static double clamp(double v) {
        if (Double.isNaN(v)) return 1.0;
        return Math.max(0.5, Math.min(2.0, v));
    }

    int recentCount() { return recent.size(); }
    String lastReason() { return lastReason; }
    long blockedCount() { return blockedCount; }
    long spokenCount() { return spokenCount; }

    String summaryJson() {
        return String.format(Locale.ROOT, "{\"spoken\":%d,\"blocked\":%d,\"recent\":%d,\"lastReason\":\"%s\"}",
                spokenCount, blockedCount, recent.size(), lastReason);
    }
}
