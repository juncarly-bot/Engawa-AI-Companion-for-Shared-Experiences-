package dev.muse.plus;

import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Phase 12 embodied-intelligence adoption: common-event-ID deduplication gate ported from
 * research/embodied-intelligence-lab/patches/evidence.patch (d186021).
 *
 * <p>Runs on the display thread only. An event key is attempted when an event is considered for display
 * (so a rejected/blocked event is never replayed later by a duplicate delivery), while {@link #commit} is
 * called only after the actual display accepted a reaction (handoff: commit after display acceptance, not
 * on proposal). Keys are opaque and bounded to {@value #CAPACITY} entries / {@value #TTL_MS} ms; empty IDs
 * are outside the gate. {@link #reset()} drops everything on stop / consent withdrawal / switch / clear.</p>
 */
final class BodyEvidenceGate {
    static final long TTL_MS = 30_000L;
    static final int CAPACITY = 64;

    private final LinkedHashMap<String, Long> accepted = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> attempted = new LinkedHashMap<>();

    private static boolean live(Long at, long now) {
        return at != null && now >= at && now - at < TTL_MS;
    }

    private void prune(long now) {
        prune(accepted, now);
        prune(attempted, now);
    }

    private static void prune(LinkedHashMap<String, Long> map, long now) {
        Iterator<Map.Entry<String, Long>> it = map.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, Long> e = it.next();
            if (!live(e.getValue(), now)) it.remove();
        }
    }

    private static void put(LinkedHashMap<String, Long> map, String key, long now) {
        map.remove(key);
        map.put(key, now);
        while (map.size() > CAPACITY) map.remove(map.keySet().iterator().next());
    }

    /** True when the key was attempted or accepted within the 30 s window. Empty keys always return false. */
    boolean contains(long now, String key) {
        if (key == null || key.isEmpty()) return false;
        prune(now);
        return live(attempted.get(key), now) || live(accepted.get(key), now);
    }

    /** True only when the display actually accepted this key recently (diagnostics / commit checks). */
    boolean acceptedContains(long now, String key) {
        if (key == null || key.isEmpty()) return false;
        prune(now);
        return live(accepted.get(key), now);
    }

    /** Record an attempted event ID before priority arbitration; bounds apply and old entries are dropped. */
    void markAttempt(long now, String key) {
        if (key == null || key.isEmpty()) return;
        prune(now);
        put(attempted, key, now);
    }

    /** Record display acceptance. Must be called only after the actual renderer accepted the reaction. */
    void commit(long now, String key) {
        if (key == null || key.isEmpty()) return;
        prune(now);
        put(accepted, key, now);
    }

    /** Correction removes the old key so the corrected event can be presented under the same evidence ID. */
    void remove(String key) {
        if (key == null || key.isEmpty()) return;
        accepted.remove(key);
        attempted.remove(key);
    }

    /** Drops accepted and attempted evidence on stop / switch / consent withdrawal / deletion / clearAll. */
    void reset() {
        accepted.clear();
        attempted.clear();
    }

    int size() { return Math.max(accepted.size(), attempted.size()); }
    int acceptedSize() { return accepted.size(); }
}
