package dev.engawa.psm;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Pure-Java humor safety + inside-joke lifecycle core for Android handoff.
 * No Android types, no assets, no network. Explicit rejection is permanent;
 * silence/no_response increments unknown only and never counts as success/failure.
 */
public final class HumorGuard {
    public enum Status { NEW, SHARED, ESTABLISHED, OVERUSED, DORMANT, REVIVED, PAUSED, RETIRED }
    public enum Feedback { EXPLICIT_POSITIVE, EXPLICIT_NEGATIVE, EXPLICIT_REJECT, NO_RESPONSE }

    public static final Set<String> HARD_BLOCK_SITUATIONS = Set.of(
            "serious_consult", "strong_distress", "distress", "health_issue",
            "personal_secret", "bereavement", "crisis", "tense_scene", "user_speaking");

    public static final class Joke {
        public final String jokeId, memoryId, topicKey;
        public Status status = Status.NEW;
        public int useCount, successCount, negativeCount, unknownCount, revivalCount;
        public long lastUsedAtMs = -1L;

        public Joke(String jokeId, String memoryId, String topicKey) {
            this.jokeId = jokeId; this.memoryId = memoryId; this.topicKey = topicKey;
        }
    }

    private final Map<String, Joke> jokes = new HashMap<>();
    private final Set<String> rejectedJokes = new HashSet<>();
    private final Set<String> rejectedTopics = new HashSet<>();
    private final Set<String> deletedMemories = new HashSet<>();
    public static final long DAY_MS = 86_400_000L;
    public static final long COOLDOWN_MS = 7L * DAY_MS;
    public static final long DORMANCY_MS = 14L * DAY_MS;

    public Joke seed(String jokeId, String memoryId, String topicKey) {
        Joke j = new Joke(jokeId, memoryId, topicKey);
        jokes.put(jokeId, j);
        return j;
    }

    public static String blockReason(String situation, boolean userSpeaking, double sensitivity,
                                     boolean userAverse, double receptivity) {
        if (userAverse) return "explicit_preference_humor_averse";
        if (receptivity < 0.18) return "low_humor_receptivity";
        if (userSpeaking || (situation != null && HARD_BLOCK_SITUATIONS.contains(situation))) {
            return "serious_or_interrupting_context";
        }
        if (sensitivity > 0.55) return "sensitivity_high";
        return "";
    }

    /** Returns null when no grounded, eligible, safe joke should be told (always an option). */
    public Joke consider(String topic, long nowMs, String situation, boolean userSpeaking, double sensitivity,
                         boolean userAverse, double receptivity, String memoryIdIfMemoryBased, boolean memoryActive) {
        if (!blockReason(situation, userSpeaking, sensitivity, userAverse, receptivity).isEmpty()) return null;
        if (memoryIdIfMemoryBased != null && (!memoryActive || deletedMemories.contains(memoryIdIfMemoryBased))) return null;
        Joke best = null;
        for (Joke j : jokes.values()) {
            if (rejectedJokes.contains(j.jokeId) || rejectedTopics.contains(j.topicKey) || j.status == Status.RETIRED) continue;
            if (!j.topicKey.equals(topic)) continue;
            if (deletedMemories.contains(j.memoryId)) continue;
            if (j.lastUsedAtMs >= 0 && nowMs - j.lastUsedAtMs < COOLDOWN_MS && j.status != Status.DORMANT) continue;
            if (j.status == Status.OVERUSED && j.lastUsedAtMs >= 0 && nowMs - j.lastUsedAtMs < DORMANCY_MS * 3 / 2) continue;
            if (j.status == Status.PAUSED) continue;
            if (best == null || j.useCount < best.useCount) best = j;
        }
        return best;
    }

    public void markUsed(Joke j, long nowMs) {
        if (j == null) return;
        boolean wasDormantOrOverused = j.status == Status.DORMANT
                || (j.status == Status.OVERUSED && j.lastUsedAtMs >= 0 && nowMs - j.lastUsedAtMs >= DORMANCY_MS * 3 / 2);
        j.useCount++;
        j.lastUsedAtMs = nowMs;
        if (wasDormantOrOverused) {
            j.status = Status.REVIVED;
            j.revivalCount++;
        }
    }

    public Status feedback(Joke j, Feedback signal, long nowMs) {
        if (j == null) return null;
        if (signal == Feedback.NO_RESPONSE) {
            j.unknownCount++;
            return j.status; // ambiguous: never success or failure
        }
        if (signal == Feedback.EXPLICIT_POSITIVE) {
            j.successCount++;
            if (j.status == Status.NEW) j.status = Status.SHARED;
            else if (j.status == Status.SHARED) j.status = Status.ESTABLISHED;
            else if (j.status == Status.DORMANT || j.status == Status.PAUSED || j.status == Status.REVIVED) j.status = Status.REVIVED;
            return j.status;
        }
        if (signal == Feedback.EXPLICIT_NEGATIVE) {
            j.negativeCount++;
            if (j.status != Status.RETIRED) j.status = Status.PAUSED;
            return j.status;
        }
        j.status = Status.RETIRED;
        rejectedJokes.add(j.jokeId);
        if (j.topicKey != null) rejectedTopics.add(j.topicKey);
        return j.status;
    }

    /** Advances overuse/dormancy based on elapsed time; call periodically. */
    public void advance(long nowMs) {
        for (Joke j : jokes.values()) {
            if (j.lastUsedAtMs < 0 || j.status == Status.RETIRED) continue;
            if (j.status == Status.OVERUSED && j.useCount >= 4 && nowMs - j.lastUsedAtMs >= DORMANCY_MS * 3 / 2) {
                j.status = Status.DORMANT;
            } else if (nowMs - j.lastUsedAtMs >= DORMANCY_MS
                    && (j.status == Status.SHARED || j.status == Status.ESTABLISHED
                    || j.status == Status.REVIVED || j.status == Status.PAUSED)) {
                j.status = Status.DORMANT;
            }
        }
    }

    public void onMemoryDeleted(String memoryId) {
        deletedMemories.add(memoryId);
        jokes.values().removeIf(j -> j.memoryId.equals(memoryId));
    }

    public int jokeCount() { return jokes.size(); }
    public boolean isRejectedTopic(String topic) { return rejectedTopics.contains(topic); }
    public Joke joke(String id) { return jokes.get(id); }
}
