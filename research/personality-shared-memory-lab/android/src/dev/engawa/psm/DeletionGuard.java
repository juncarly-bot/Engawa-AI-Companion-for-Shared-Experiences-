package dev.engawa.psm;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Deletion generation + tombstones preventing resurrection across restarts/replays.
 * Only 16-hex SHA-256 text hashes are retained; deleted raw bodies are not stored.
 */
public final class DeletionGuard {
    public static final class Tombstone {
        public final String memoryId, eventId, textHash;
        public final int generation;
        public final long deletedAtMs;
        Tombstone(String memoryId, String eventId, String textHash, int generation, long deletedAtMs) {
            this.memoryId = memoryId; this.eventId = eventId; this.textHash = textHash;
            this.generation = generation; this.deletedAtMs = deletedAtMs;
        }
    }

    private int generation;
    private final Map<String, Tombstone> tombstones = new HashMap<>();
    private final Set<String> deletedEvents = new HashSet<>();
    private final Set<String> deletedTextHashes = new HashSet<>();

    public int generation() { return generation; }

    public static String norm(String text) {
        return text == null ? "" : text.trim().replaceAll("\\s+", " ");
    }

    public static String textHash(String text) {
        String n = norm(text);
        if (n.isEmpty()) return "";
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(n.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < 8; i++) sb.append(String.format("%02x", d[i]));
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public boolean blocked(MemoryCard candidate) {
        if (candidate == null) return true;
        if (tombstones.containsKey(candidate.memoryId)) return true;
        if (deletedEvents.contains(candidate.eventId)) return true;
        String h = textHash(candidate.text);
        return !h.isEmpty() && deletedTextHashes.contains(h);
    }

    /** Caller removes derived/summary records before calling; guard blocks any later replay. */
    public Tombstone delete(MemoryCard record, long nowMs) {
        generation++;
        String h = textHash(record.text);
        Tombstone t = new Tombstone(record.memoryId, record.eventId, h, generation, nowMs);
        tombstones.put(record.memoryId, t);
        deletedEvents.add(record.eventId);
        if (!h.isEmpty()) deletedTextHashes.add(h);
        record.archived = true;
        record.forgotten = true;
        record.text = "";
        record.deletionGeneration = generation;
        return t;
    }

    public boolean tryReplay(MemoryCard candidate) {
        return !blocked(candidate) && candidate.deletionGeneration <= generation;
    }

    public int tombstoneCount() { return tombstones.size(); }
}
