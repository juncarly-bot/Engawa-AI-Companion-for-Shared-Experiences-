package dev.muse.plus;

import android.content.Context;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.json.JSONObject;

/**
 * Phase 5: common timeline for subtitle / screen change / OCR / ASR / person / acoustic / game events, stored as
 * Common Event v1 envelopes and persisted as gzip-compressed JSONL (Base64 in NarrativeMemory.Persistence).
 * Future information is rejected at offer time (available_ms <= now and media_ms <= cap). Query/prompt context
 * excludes retracted/superseded/expired events, filters low-confidence acoustic tags, and de-duplicates overlapping
 * subtitle/OCR/ASR text. Inferred/prediction events are labelled as hypotheses and never asserted as facts.
 */
final class EventTimeline {
    static final String KEY = "events:v1";
    static final int MAX_EVENTS = 20_000;
    static final double AUDIO_PROMPT_MIN_CONFIDENCE = 0.45;

    enum Offer { ACCEPTED, REJECTED_INVALID, REJECTED_FUTURE, DUPLICATE }

    private static EventTimeline instance;

    static synchronized EventTimeline get(Context context) {
        if (instance == null) instance = new EventTimeline(Store.get(context).narrative());
        return instance;
    }

    /** E2E-003/E2E-010: clear the process singleton when the Store is wiped so a later onDestroy flush cannot refill it. */
    static synchronized void onStoreCleared() {
        if (instance != null) {
            instance.events.clear();
            instance.supersededBy.clear();
            instance.dirty = false;
        }
    }

    private final NarrativeMemory.Persistence store;
    private final LinkedHashMap<String, CommonEvent> events = new LinkedHashMap<>();
    private final Map<String, String> supersededBy = new HashMap<>();
    private boolean dirty;
    private long offered, rejectedInvalid, rejectedFuture, duplicates, retracted, corrections;
    private long promptSkippedLowConfidence, promptDeduped;

    EventTimeline(NarrativeMemory.Persistence store) {
        this.store = store;
        load();
    }

    synchronized Offer offer(CommonEvent e, long nowMs, long mediaCapMs) {
        offered++;
        if (e == null || e.validate() != null) { rejectedInvalid++; return Offer.REJECTED_INVALID; }
        if (e.availableMs > nowMs || e.mediaMs > mediaCapMs) { rejectedFuture++; return Offer.REJECTED_FUTURE; }
        if (events.containsKey(e.eventId)) { duplicates++; return Offer.DUPLICATE; }
        events.put(e.eventId, e);
        if (e.supersedesEventId != null) {
            supersededBy.put(e.supersedesEventId, e.eventId);
            if ("retracted".equals(e.state)) retracted++;
            else corrections++;
        } else if ("retracted".equals(e.state)) retracted++;
        while (events.size() > MAX_EVENTS) {
            String oldest = null;
            long oldestMedia = Long.MAX_VALUE;
            for (var en : events.entrySet()) {
                if (en.getValue().mediaMs < oldestMedia) { oldestMedia = en.getValue().mediaMs; oldest = en.getKey(); }
            }
            if (oldest == null) break;
            events.remove(oldest);
            supersededBy.remove(oldest);
        }
        dirty = true;
        return Offer.ACCEPTED;
    }

    synchronized CommonEvent retract(String originalId, String sessionId, long nowMs, String reason) {
        CommonEvent original = events.get(originalId);
        if (original == null) return null;
        JSONObject attrs = new JSONObject();
        try { attrs.put("text", reason == null ? "撤回" : reason).put("work_id", original.workId()); }
        catch (Exception ignored) {}
        CommonEvent retraction = new CommonEvent(originalId + ":retract:" + nowMs, sessionId, "retraction",
                original.mediaMs, nowMs, "heuristic", 1.0, original.entityIds, attrs, List.of(originalId), null,
                "client-retract-v1", "retracted", originalId, reason);
        offer(retraction, nowMs, Long.MAX_VALUE);
        return retraction;
    }

    synchronized boolean correct(String originalId, CommonEvent replacement, long nowMs, long mediaCapMs) {
        if (replacement == null || replacement.supersedesEventId == null
                || !replacement.supersedesEventId.equals(originalId)) return false;
        if (!events.containsKey(originalId)) return false;
        return offer(replacement, nowMs, mediaCapMs) == Offer.ACCEPTED;
    }

    /** Events that are currently usable facts/hypotheses (no future, retracted, superseded or expired rows). */
    synchronized List<CommonEvent> visible(long nowMs, long mediaCapMs) {
        return visible(nowMs, mediaCapMs, false);
    }

    synchronized List<CommonEvent> visible(long nowMs, long mediaCapMs, boolean includeExpired) {
        List<CommonEvent> out = new ArrayList<>();
        for (CommonEvent e : events.values()) {
            if (e.availableMs > nowMs || e.mediaMs > mediaCapMs) continue;
            if ("retracted".equals(e.state) || supersededBy.containsKey(e.eventId)) continue;
            if (!includeExpired && e.expiresAt != null && nowMs > e.expiresAt) continue;
            out.add(e);
        }
        out.sort(Comparator.comparingLong((CommonEvent e) -> e.mediaMs)
                .thenComparingLong(e -> e.availableMs).thenComparing(e -> e.eventId));
        return out;
    }

    /** All offered events visible by time (including retracted/expired/superseded) for JudgementV4 state handling. */
    synchronized List<CommonEvent> judgementVisible(long nowMs, long mediaCapMs, String workId) {
        List<CommonEvent> out = new ArrayList<>();
        for (CommonEvent e : events.values()) {
            if (e.availableMs > nowMs || e.mediaMs > mediaCapMs) continue;
            if (workId != null && !workId.isBlank() && !e.workId().isBlank() && !workId.equals(e.workId())) continue;
            out.add(e);
        }
        out.sort(Comparator.comparingLong((CommonEvent e) -> e.availableMs).thenComparing(e -> e.eventId));
        return out;
    }

    synchronized List<CommonEvent> search(String query, long nowMs, long mediaCapMs, int limit) {
        List<CommonEvent> pool = visible(nowMs, mediaCapMs);
        Set<String> q = new HashSet<>(JudgementV4.contentTerms(query == null ? "" : query));
        if (q.isEmpty()) q.addAll(JudgementV4.terms(query == null ? "" : query));
        List<Scored> ranked = new ArrayList<>();
        for (CommonEvent e : pool) {
            String text = e.text() + " " + e.eventType + " " + String.join(" ", e.entityIds);
            Set<String> t = new HashSet<>(JudgementV4.terms(text));
            int overlap = 0;
            for (String term : q) if (t.contains(term)) overlap++;
            if (overlap > 0) ranked.add(new Scored(e, overlap + 0.01 * e.confidence));
        }
        ranked.sort((a, b) -> a.score != b.score ? Double.compare(b.score, a.score) : a.event.eventId.compareTo(b.event.eventId));
        List<CommonEvent> out = new ArrayList<>();
        for (Scored s : ranked) { if (out.size() >= Math.max(1, limit)) break; out.add(s.event); }
        return out;
    }

    private record Scored(CommonEvent event, double score) {}

    /**
     * Compact prompt context. Drops low-confidence audio tags, de-duplicates overlapping OCR/subtitle/ASR text, caps
     * the number of lines and labels hypotheses. No raw media, images or audio are stored or returned.
     */
    synchronized String promptContext(long nowMs, long mediaCapMs, int limit) {
        List<CommonEvent> pool = visible(nowMs, mediaCapMs);
        List<String> acceptedTexts = new ArrayList<>();
        StringBuilder out = new StringBuilder();
        int lines = 0, maxLines = Math.max(1, limit);
        for (CommonEvent e : pool) {
            if (lines >= maxLines) break;
            if ("audio_event".equals(e.eventType) && ("audio_model".equals(e.source) || "yamnet".equals(e.source))
                    && e.confidence < AUDIO_PROMPT_MIN_CONFIDENCE) {
                promptSkippedLowConfidence++;
                continue;
            }
            String text = e.text();
            if (text.isBlank()) text = e.attributes.optString("label", e.attributes.optString("category", ""));
            String norm = normalizeForDedupe(text);
            if (norm.isBlank()) continue;
            if (isOverlapDuplicate(norm, acceptedTexts)) {
                promptDeduped++;
                continue;
            }
            acceptedTexts.add(norm);
            String clip = text.length() <= 120 ? text : text.substring(0, 120) + "…";
            out.append('[').append(e.eventId).append("] t=").append(e.mediaMs).append("ms ").append(e.eventType)
                    .append(e.isHypothesis() ? " 推測（未確認）" : "").append(" (").append(e.state)
                    .append(", conf=").append(String.format(Locale.ROOT, "%.2f", e.confidence)).append("): ")
                    .append(clip);
            if (!e.entityIds.isEmpty()) out.append(" / ").append(String.join(",", e.entityIds));
            out.append('\n');
            lines++;
        }
        return Rules.redact(out.toString().strip());
    }

    private static String normalizeForDedupe(String text) {
        String n = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder b = new StringBuilder();
        n.codePoints().filter(Character::isLetterOrDigit).forEach(b::appendCodePoint);
        return b.toString();
    }

    private static boolean isOverlapDuplicate(String norm, List<String> accepted) {
        for (String other : accepted) {
            if (norm.equals(other)) return true;
            int shorter = Math.min(norm.length(), other.length());
            if (shorter >= 4 && (norm.contains(other) || other.contains(norm))) return true;
            // High overlap for subtitle/OCR/ASR variants of the same line.
            if (norm.length() >= 6 && other.length() >= 6) {
                Set<String> a = bigrams(norm), b = bigrams(other);
                Set<String> inter = new HashSet<>(a); inter.retainAll(b);
                Set<String> union = new HashSet<>(a); union.addAll(b);
                if (!union.isEmpty() && inter.size() / (double) union.size() >= 0.82) return true;
            }
        }
        return false;
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
        return out;
    }

    synchronized boolean forgetWork(String work) {
        if (work == null || work.isBlank()) return false;
        List<String> remove = new ArrayList<>();
        for (CommonEvent e : events.values()) if (work.equals(e.workId())) remove.add(e.eventId);
        for (String id : remove) { events.remove(id); supersededBy.remove(id); }
        if (!remove.isEmpty()) dirty = true;
        return !remove.isEmpty();
    }

    synchronized void eraseAll() {
        events.clear(); supersededBy.clear(); dirty = false;
        if (store != null) store.delete(KEY);
    }

    synchronized void flush() {
        if (!dirty || store == null) return;
        try {
            StringBuilder jsonl = new StringBuilder();
            for (CommonEvent e : events.values()) jsonl.append(e.toJson().toString()).append('\n');
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            try (GZIPOutputStream gz = new GZIPOutputStream(raw)) {
                gz.write(jsonl.toString().getBytes(StandardCharsets.UTF_8));
            }
            store.write(KEY, Base64.getEncoder().encodeToString(raw.toByteArray()));
            dirty = false;
        } catch (Exception ignored) {}
    }

    private void load() {
        if (store == null) return;
        String blob = store.read(KEY);
        if (blob == null || blob.isBlank()) return;
        try {
            byte[] compressed = Base64.getDecoder().decode(blob);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(compressed))) {
                gz.transferTo(out);
            }
            for (String line : out.toString(StandardCharsets.UTF_8).split("\n")) {
                if (line.isBlank()) continue;
                try {
                    CommonEvent e = CommonEvent.fromJson(new JSONObject(line));
                    if (events.size() >= MAX_EVENTS) break;
                    events.put(e.eventId, e);
                    if (e.supersedesEventId != null) supersededBy.put(e.supersedesEventId, e.eventId);
                } catch (Exception invalidLine) { rejectedInvalid++; }
            }
        } catch (Exception corrupt) {
            events.clear(); supersededBy.clear();
        }
    }

    synchronized int size() { return events.size(); }
    synchronized boolean isDirty() { return dirty; }

    synchronized String stats() {
        return "timeline events=" + events.size() + " offered=" + offered + " invalid=" + rejectedInvalid
                + " futureRejected=" + rejectedFuture + " duplicates=" + duplicates + " retracted=" + retracted
                + " corrections=" + corrections + " promptLowConfSkipped=" + promptSkippedLowConfidence
                + " promptDeduped=" + promptDeduped;
    }

    synchronized long rejectedFuture() { return rejectedFuture; }
    synchronized long promptSkippedLowConfidence() { return promptSkippedLowConfidence; }
    synchronized long promptDeduped() { return promptDeduped; }
}
