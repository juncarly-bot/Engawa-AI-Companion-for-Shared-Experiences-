package dev.engawa.cognitive.truth;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * Bi-temporal Event Calculus layer (JDK/Android-portable).
 *
 * <p>Events are {@code initiate(fluent)} / {@code terminate(fluent)} with an {@code eventTime}
 * (when it happened in the world) and a {@code recordedTime} (when the reasoner learned it).
 * {@link #holdsAt(String, long, long)} implements inertia: the latest event for the fluent at or
 * before the query time among events known at {@code asKnownAt} decides the truth value.
 * Retroactive insertions and retractions are recorded immutably, so old as-known-at queries keep
 * their historical answer and {@link #beliefHistory(String, long)} exposes old vs new belief.</p>
 *
 * <p>{@link #bitemporal} is switched off only for the no-bitemporal ablation: corrections overwrite
 * in place and queries ignore {@code asKnownAt}.</p>
 */
public final class EventCalculusLayer {
    public static final String INITIATE = "initiate", TERMINATE = "terminate";

    /** When false: in-place overwrite/removal and asKnownAt is ignored (ablation only). */
    public boolean bitemporal = true;

    public static final class Event {
        public final String eventId, fluent, kind;
        public final long eventTime, recordedTime;
        public final double confidence;
        public final int seq;

        Event(String eventId, String fluent, String kind, long eventTime, long recordedTime, double confidence, int seq) {
            this.eventId = eventId;
            this.fluent = fluent;
            this.kind = kind;
            this.eventTime = eventTime;
            this.recordedTime = recordedTime;
            this.confidence = confidence;
            this.seq = seq;
        }
    }

    public static final class Retraction {
        public final String correctionId, targetEventId;
        public final long recordedTime;

        Retraction(String correctionId, String targetEventId, long recordedTime) {
            this.correctionId = correctionId;
            this.targetEventId = targetEventId;
            this.recordedTime = recordedTime;
        }
    }

    public static final class Snapshot {
        public final String fluent, decisiveEventId;
        public final long eventTime, asKnownAt;
        public final boolean holds;
        public final double confidence;

        Snapshot(String fluent, long eventTime, long asKnownAt, boolean holds, double confidence, String decisiveEventId) {
            this.fluent = fluent;
            this.eventTime = eventTime;
            this.asKnownAt = asKnownAt;
            this.holds = holds;
            this.confidence = confidence;
            this.decisiveEventId = decisiveEventId;
        }
    }

    private final Map<String, Event> events = new LinkedHashMap<>();
    private final List<Retraction> retractions = new ArrayList<>();
    private final Map<String, List<Retraction>> retractionsByTarget = new LinkedHashMap<>();
    private final List<Map<String, Object>> versionLog = new ArrayList<>();
    private int seqCounter = 0, versionCounter = 0;

    private static void requireKind(String kind) {
        if (!INITIATE.equals(kind) && !TERMINATE.equals(kind)) {
            throw new IllegalArgumentException("kind must be initiate or terminate: " + kind);
        }
    }

    public boolean addEvent(String eventId, String fluent, String kind, long eventTime, long recordedTime, double confidence) {
        requireKind(kind);
        if (events.containsKey(eventId)) {
            if (bitemporal) return false;
            events.remove(eventId); // in-place overwrite in the non-bitemporal ablation
            events.put(eventId, new Event(eventId, fluent, kind, eventTime, recordedTime, confidence, ++seqCounter));
            log("overwrite_event", eventId, fluent, kind, eventTime, recordedTime, confidence);
            return true;
        }
        events.put(eventId, new Event(eventId, fluent, kind, eventTime, recordedTime, confidence, ++seqCounter));
        log(bitemporal ? "add_event" : "add_event_in_place", eventId, fluent, kind, eventTime, recordedTime, confidence);
        return true;
    }

    /**
     * Records that {@code targetEventId} is retracted from knowledge time {@code recordedTime} onward.
     * With bitemporal=true the event stays visible for earlier as-known-at queries.
     */
    public boolean retractEvent(String targetEventId, long recordedTime, String correctionId) {
        if (!events.containsKey(targetEventId)) return false;
        if (!bitemporal) {
            events.remove(targetEventId);
            log("retract_event_in_place", targetEventId, null, null, 0, recordedTime, 0);
            return true;
        }
        String cid = correctionId == null ? "retract:" + targetEventId + "@" + recordedTime : correctionId;
        Retraction r = new Retraction(cid, targetEventId, recordedTime);
        retractions.add(r);
        retractionsByTarget.computeIfAbsent(targetEventId, k -> new ArrayList<>()).add(r);
        log("retract_event", targetEventId, null, null, 0, recordedTime, 0);
        return true;
    }

    private boolean retractedAsKnown(String eventId, long asKnownAt) {
        for (Retraction r : retractionsByTarget.getOrDefault(eventId, List.of())) {
            if (r.recordedTime <= asKnownAt) return true;
        }
        return false;
    }

    /** Resolves the latest applicable event for {@code fluent} up to {@code eventTime} as known at {@code asKnownAt}. */
    public Snapshot snapshotAt(String fluent, long eventTime, long asKnownAt) {
        Event best = null;
        for (Event e : events.values()) {
            if (!e.fluent.equals(fluent)) continue;
            if (bitemporal) {
                if (e.recordedTime > asKnownAt) continue;
                if (retractedAsKnown(e.eventId, asKnownAt)) continue;
            }
            if (e.eventTime > eventTime) continue;
            if (best == null || later(e, best)) best = e;
        }
        if (best == null) {
            return new Snapshot(fluent, eventTime, asKnownAt, false, 0.0, null);
        }
        return new Snapshot(fluent, eventTime, asKnownAt, INITIATE.equals(best.kind), best.confidence, best.eventId);
    }

    private static boolean later(Event a, Event b) {
        if (a.eventTime != b.eventTime) return a.eventTime > b.eventTime;
        if (a.recordedTime != b.recordedTime) return a.recordedTime > b.recordedTime;
        return a.seq > b.seq;
    }

    public boolean holdsAt(String fluent, long eventTime, long asKnownAt) {
        return snapshotAt(fluent, eventTime, asKnownAt).holds;
    }

    public double confidenceAt(String fluent, long eventTime, long asKnownAt) {
        return snapshotAt(fluent, eventTime, asKnownAt).confidence;
    }

    /**
     * Belief-change history for (fluent, eventTime): snapshots at each knowledge time where the
     * fluent's truth value changes. With bitemporal=false only the current in-place belief is returned.
     */
    public List<Snapshot> beliefHistory(String fluent, long eventTime) {
        List<Snapshot> out = new ArrayList<>();
        if (!bitemporal) {
            out.add(snapshotAt(fluent, eventTime, Long.MAX_VALUE));
            return out;
        }
        TreeSet<Long> times = new TreeSet<>();
        for (Event e : events.values()) if (e.fluent.equals(fluent)) times.add(e.recordedTime);
        for (Retraction r : retractions) {
            Event t = events.get(r.targetEventId);
            if (t != null && t.fluent.equals(fluent)) times.add(r.recordedTime);
        }
        Boolean last = null;
        for (long t : times) {
            Snapshot s = snapshotAt(fluent, eventTime, t);
            if (last == null || s.holds != last) {
                out.add(s);
                last = s.holds;
            }
        }
        if (out.isEmpty()) out.add(snapshotAt(fluent, eventTime, Long.MAX_VALUE));
        return out;
    }

    public List<Event> events() { return new ArrayList<>(events.values()); }
    public List<Retraction> retractions() { return new ArrayList<>(retractions); }
    public List<Map<String, Object>> versionLog() { return new ArrayList<>(versionLog); }
    public int versionCount() { return versionLog.size(); }

    private void log(String action, String eventId, String fluent, String kind, long eventTime, long recordedTime, double confidence) {
        versionCounter++;
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("version", versionCounter);
        m.put("action", action);
        m.put("event_id", eventId);
        if (fluent != null) m.put("fluent", fluent);
        if (kind != null) m.put("kind", kind);
        if (eventTime != 0) m.put("event_time", eventTime);
        m.put("recorded_time", recordedTime);
        if (confidence != 0) m.put("confidence", confidence);
        versionLog.add(m);
    }
}
