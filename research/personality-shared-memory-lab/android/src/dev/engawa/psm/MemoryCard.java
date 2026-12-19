package dev.engawa.psm;

/** Android-portable research prototype (pure Java 17, no Android/third-party dependencies). */
public final class MemoryCard {
    public enum Layer { L0_OBSERVATION, L1_WORKING, L2_SESSION, L3_DAILY_EPISODIC,
                        L4_LONG_TERM_EPISODIC, L5_SEMANTIC, L6_PINNED }
    public final String memoryId;
    public final String eventId;
    public final long timestampMs;
    public final String source; // observed|user_said|user_confirmed|ai_opinion|ai_inference|prediction|summary
    public double confidence;
    public double emotionalSalience;
    public double importance;
    public double novelty;
    public Layer layer;
    public String text;
    public int retrievalCount;
    public long lastRetrievedAtMs;
    public boolean userConfirmation;
    public boolean archived;
    public boolean forgotten;
    public boolean pinned;
    public int deletionGeneration;

    public MemoryCard(String memoryId, String eventId, long timestampMs, String source, double confidence,
                      double emotionalSalience, double importance, double novelty, Layer layer, String text) {
        this.memoryId = memoryId == null ? "" : memoryId;
        this.eventId = eventId == null ? "" : eventId;
        this.timestampMs = timestampMs;
        this.source = source == null ? "observed" : source;
        this.confidence = clamp01(confidence);
        this.emotionalSalience = clamp01(emotionalSalience);
        this.importance = clamp01(importance);
        this.novelty = clamp01(novelty);
        this.layer = layer == null ? Layer.L3_DAILY_EPISODIC : layer;
        this.text = text == null ? "" : text;
        if (this.layer == Layer.L6_PINNED) {
            this.pinned = true;
            this.userConfirmation = true;
        }
    }

    public static double clamp01(double v) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        return Math.max(0.0, Math.min(1.0, v));
    }

    public boolean active() { return !archived && !forgotten; }

    public boolean isFactual() {
        return source.equals("observed") || source.equals("user_said") || source.equals("user_confirmed");
    }
}
