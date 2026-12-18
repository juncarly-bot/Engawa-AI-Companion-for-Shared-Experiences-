package dev.muse.plus;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 9 item 1: bounded, single-threaded event queue joining visual, acoustic, speech, memory, conversation and
 * emotion events. It merges duplicate reports, orders by media time, keeps late ASR/API results at content time,
 * expires stale events, detects contradictions, applies retractions, rejects future/unavailable data and caps
 * capacity so a long session cannot grow without bound. Pure Java, deterministic.
 */
final class CognitionEventBus {
    enum Offer { ACCEPTED, MERGED, DUPLICATE, RETRACTION, REJECTED_FUTURE, REJECTED_FUTURE_MEDIA, REJECTED_EXPIRED, REJECTED_INVALID }

    record Stats(int offered, int accepted, int merged, int duplicates, int retractions, int contradictions,
                 int late, int expired, int evicted, int rejectedFuture, int rejectedExpired, int active, int capacity,
                 int stateObserved, int stateInferred, int stateUncertain) {
        String summary() {
            return "events offered=" + offered + " active=" + active + "/" + capacity + " merged=" + merged
                    + " dup=" + duplicates + " late=" + late + " expired=" + expired + " evicted=" + evicted
                    + " retracted=" + retractions + " contradictions=" + contradictions
                    + " rejectedFuture=" + rejectedFuture + " rejectedExpired=" + rejectedExpired
                    + " observed=" + stateObserved + " inferred=" + stateInferred + " uncertain=" + stateUncertain;
        }
    }

    static final int DEFAULT_CAPACITY = 512;
    static final long FUTURE_TOLERANCE_MS = 1000, LATE_THRESHOLD_MS = 2000, CONTRADICTION_WINDOW_MS = 1500;

    private final int capacity;
    private final LinkedHashMap<String, CognitionEvent.Event> events = new LinkedHashMap<>();
    private final Map<Long, String> byId = new LinkedHashMap<>();
    private long nextId = 1;
    private int offered, accepted, merged, duplicates, retractions, contradictions, late, expired, evicted;
    private int rejectedFuture, rejectedExpired;

    CognitionEventBus() { this(DEFAULT_CAPACITY); }
    CognitionEventBus(int capacity) { this.capacity = Math.max(8, capacity); }

    synchronized Offer offer(CognitionEvent.Event raw, long nowMs) { return offer(raw, nowMs, nowMs); }

    /** mediaCapMs prevents referencing information later than the shared playback position. */
    synchronized Offer offer(CognitionEvent.Event raw, long nowMs, long mediaCapMs) {
        if (raw == null) return Offer.REJECTED_INVALID;
        offered++;
        long available = raw.availableMs() <= 0 ? nowMs : raw.availableMs();
        if (available > nowMs + FUTURE_TOLERANCE_MS) { rejectedFuture++; return Offer.REJECTED_FUTURE; }
        if (raw.mediaMs() > mediaCapMs + FUTURE_TOLERANCE_MS) { rejectedFuture++; return Offer.REJECTED_FUTURE_MEDIA; }
        if (raw.expiresAt() > 0 && raw.expiresAt() <= nowMs) { rejectedExpired++; return Offer.REJECTED_EXPIRED; }
        long id = raw.eventId() > 0 ? raw.eventId() : nextId++;
        CognitionEvent.Event e = new CognitionEvent.Event(id, raw.sessionId(), raw.eventType(), raw.mediaMs(), available,
                raw.source(), raw.confidence(), raw.entityIds(), raw.attributes(), raw.evidenceIds(), raw.expiresAt(),
                raw.modelVersion(), raw.state());
        nextId = Math.max(nextId, id + 1);
        if (e.state() == CognitionEvent.State.RETRACTED) return retract(e);
        if (e.availableMs() - e.mediaMs() >= LATE_THRESHOLD_MS) late++;
        String key = e.dedupeKey();
        CognitionEvent.Event old = events.get(key);
        if (old != null) {
            if (old.state() == e.state() && old.evidenceIds().containsAll(e.evidenceIds())
                    && old.entityIds().containsAll(e.entityIds()) && old.attributes().equals(e.attributes())) {
                duplicates++;
                return Offer.DUPLICATE;
            }
            put(key, old.merge(e));
            merged++;
            return Offer.MERGED;
        }
        if (detectContradictions(e)) e = e.withState(CognitionEvent.State.UNCERTAIN);
        put(key, e);
        accepted++;
        return Offer.ACCEPTED;
    }
    private Offer retract(CognitionEvent.Event marker) {
        long target = parseLong(marker.attribute("target_event_id"));
        boolean changed = false;
        for (var entry : new ArrayList<>(events.entrySet())) {
            var e = entry.getValue();
            boolean hit = target > 0 ? e.eventId() == target
                    : e.sessionId().equals(marker.sessionId()) && e.eventType().equals(marker.eventType())
                    && Math.abs(e.mediaMs() - marker.mediaMs()) <= CONTRADICTION_WINDOW_MS;
            if (!hit) continue;
            if (e.state() != CognitionEvent.State.RETRACTED) {
                entry.setValue(e.withState(CognitionEvent.State.RETRACTED));
                changed = true;
            }
        }
        put(marker.dedupeKey() + "|retract|" + marker.eventId(), marker);
        if (changed || target <= 0) retractions++;
        return Offer.RETRACTION;
    }

    private boolean detectContradictions(CognitionEvent.Event e) {
        String claim = e.attribute("claim"), value = e.attribute("claim_value");
        boolean outcome = "victory_or_clear".equals(e.eventType()) || "defeat_or_ko".equals(e.eventType());
        boolean contradicted = false;
        for (var entry : new ArrayList<>(events.entrySet())) {
            var o = entry.getValue();
            if (o.state() == CognitionEvent.State.RETRACTED || !o.sessionId().equals(e.sessionId())) continue;
            if (Math.abs(o.mediaMs() - e.mediaMs()) > CONTRADICTION_WINDOW_MS) continue;
            boolean sameClaim = !claim.isEmpty() && claim.equals(o.attribute("claim"))
                    && !o.attribute("claim_value").isEmpty() && !value.isEmpty()
                    && !value.equals(o.attribute("claim_value"));
            boolean opposite = outcome && !o.eventType().equals(e.eventType())
                    && ("victory_or_clear".equals(o.eventType()) || "defeat_or_ko".equals(o.eventType()));
            if (!sameClaim && !opposite) continue;
            entry.setValue(o.withState(CognitionEvent.State.UNCERTAIN));
            contradictions++;
            contradicted = true;
        }
        return contradicted;
    }

    private void put(String key, CognitionEvent.Event e) {
        String previous = byId.put(e.eventId(), key);
        if (previous != null && !previous.equals(key)) events.remove(previous);
        events.put(key, e);
        while (events.size() > capacity) {
            var first = events.entrySet().iterator().next();
            events.remove(first.getKey());
            byId.values().removeIf(first.getKey()::equals);
            evicted++;
        }
    }

    /** Events visible to the present moment, ordered by media time; expired/retracted/future items are excluded. */
    synchronized List<CognitionEvent.Event> active(long nowMs, long mediaCapMs) {
        List<CognitionEvent.Event> out = new ArrayList<>();
        for (var e : events.values()) if (e.visible(nowMs, mediaCapMs)) out.add(e);
        out.sort(Comparator.comparingLong(CognitionEvent.Event::mediaMs)
                .thenComparingLong(CognitionEvent.Event::availableMs).thenComparingLong(CognitionEvent.Event::eventId));
        return out;
    }

    synchronized List<CognitionEvent.Event> active(long nowMs) { return active(nowMs, nowMs); }

    /** Drops expired events from memory; retracted tombstones remain briefly for auditability. */
    synchronized int expire(long nowMs) {
        int before = events.size();
        events.entrySet().removeIf(entry -> {
            var e = entry.getValue();
            boolean dead = e.expiresAt() > 0 && e.expiresAt() <= nowMs;
            if (dead) byId.values().removeIf(entry.getKey()::equals);
            return dead;
        });
        int removed = before - events.size();
        expired += removed;
        return removed;
    }

    synchronized boolean retract(long eventId) {
        String key = byId.get(eventId);
        var e = key == null ? null : events.get(key);
        if (e == null || e.state() == CognitionEvent.State.RETRACTED) return false;
        events.put(key, e.withState(CognitionEvent.State.RETRACTED));
        retractions++;
        return true;
    }

    synchronized int size() { return events.size(); }
    synchronized int capacity() { return capacity; }
    synchronized void clear() {
        events.clear(); byId.clear(); nextId = 1;
        offered = accepted = merged = duplicates = retractions = contradictions = late = expired = evicted = 0;
        rejectedFuture = rejectedExpired = 0;
    }

    synchronized Stats stats(long nowMs, long mediaCapMs) {
        int ob = 0, inf = 0, unc = 0;
        for (var e : events.values()) {
            if (!e.visible(nowMs, mediaCapMs)) continue;
            if (e.state() == CognitionEvent.State.OBSERVED) ob++;
            else if (e.state() == CognitionEvent.State.UNCERTAIN) unc++;
            else inf++;
        }
        return new Stats(offered, accepted, merged, duplicates, retractions, contradictions, late, expired, evicted,
                rejectedFuture, rejectedExpired, ob + inf + unc, capacity, ob, inf, unc);
    }
    synchronized Stats stats(long nowMs) { return stats(nowMs, nowMs); }

    private static long parseLong(String value) {
        try { return Long.parseLong(value == null ? "" : value.strip()); } catch (NumberFormatException bad) { return -1; }
    }

    /** Retraction marker for callers (a late correction removes a previous event from every future query). */
    static CognitionEvent.Event retraction(String sessionId, long targetEventId, long mediaMs, long availableMs,
                                           String reason, String modelVersion) {
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("target_event_id", Long.toString(targetEventId));
        attrs.put("reason", reason == null ? "" : reason);
        return CognitionEvent.of(mediaMs, availableMs, sessionId, "retraction", "review", 0, List.of(), attrs, List.of(),
                mediaMs + 60000, modelVersion, CognitionEvent.State.RETRACTED);
    }
}
