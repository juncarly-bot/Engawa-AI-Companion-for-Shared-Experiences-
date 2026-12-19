package dev.muse.plus;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Stage 4/5 long-term memory integration: lossless gzip archive, salient-number/proper-noun index, selective
 * rehydration back into the normal ranking, correction/invalidation, tombstones that prevent resurrection on reload,
 * and safe migration of existing Store rows. Pure Java over {@link NarrativeMemory.Persistence}; no raw media.
 */
final class MemoryArchive {
    record Item(long id, String kind, String body, String source, String work, String person, long updated,
                int weight, int confidence, long mediaMs, int importance, boolean deleted, long validTo) {
        Item {
            kind = kind == null ? "episode" : kind;
            body = body == null ? "" : body.strip();
            source = source == null ? "" : source;
            work = work == null ? "" : work.strip();
            person = person == null ? "" : person.strip();
            weight = Math.max(1, Math.min(5, weight));
            confidence = Math.max(0, Math.min(100, confidence));
            importance = importance <= 0 ? weight * 20 : Math.max(0, Math.min(100, importance));
        }
        boolean historical(long now) { return validTo > 0 && validTo <= now; }
        String key() { return kind + "|" + body + "|" + source; }
        JSONObject toJson() {
            try {
                return new JSONObject().put("id", id).put("kind", kind).put("body", body).put("source", source)
                        .put("work", work).put("person", person).put("updated", updated).put("weight", weight)
                        .put("confidence", confidence).put("media_ms", mediaMs).put("importance", importance)
                        .put("deleted", deleted).put("valid_to", validTo);
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
        static Item fromJson(JSONObject o) {
            return new Item(o.optLong("id"), o.optString("kind", "episode"), o.optString("body", ""),
                    o.optString("source", ""), o.optString("work", ""), o.optString("person", ""),
                    o.optLong("updated", 0), o.optInt("weight", 3), o.optInt("confidence", 100),
                    o.optLong("media_ms", o.optLong("updated", 0)), o.optInt("importance", 0),
                    o.optBoolean("deleted", false), o.optLong("valid_to", 0));
        }
        /** Adapter for an existing `entries` row (user data is kept with its id/kind/body/weight/confidence). */
        static Item fromStoreRow(JSONObject row) {
            return new Item(row.optLong("id"), row.optString("kind", "episode"), row.optString("body", ""),
                    row.optString("source", "user"), "", row.optString("person", ""), row.optLong("updated", 0),
                    row.optInt("weight", 3), row.optInt("confidence", 100), row.optLong("media_ms", row.optLong("updated", 0)),
                    row.optInt("importance", row.optInt("weight", 3) * 20), row.optLong("disabled", 0) != 0, 0);
        }
    }

    record Filter(String work, String person, long now, long mediaCapMs, boolean includeHistorical) {
        static Filter all(long now) { return new Filter("", "", now, Long.MAX_VALUE, false); }
        boolean accepts(Item item) {
            if (item.deleted()) return false;
            if (!includeHistorical && item.historical(now)) return false;
            if (item.mediaMs() > mediaCapMs) return false;
            if (!work.isEmpty() && !work.equals(item.work())) return false;
            if (!person.isEmpty() && !person.equals(item.person())) return false;
            return true;
        }
    }

    record Hit(Item item, double score, boolean rehydrated) {}

    record Stats(int active, int archived, int tombstones, int rehydrated, int cacheHits, int searches,
                 long indexBytes, long ramBytes, long compressedBytes, long lastSearchNanos, long maxSearchNanos) {
        String summary() {
            return "memory active=" + active + " archived=" + archived + " tombstones=" + tombstones + " rehydrated="
                    + rehydrated + " cacheHits=" + cacheHits + " searches=" + searches + " indexBytes=" + indexBytes
                    + " ramBytes=" + ramBytes + " compressedBytes=" + compressedBytes + " lastSearchUs="
                    + String.format(java.util.Locale.ROOT, "%.1f", lastSearchNanos / 1000.0) + " maxSearchUs="
                    + String.format(java.util.Locale.ROOT, "%.1f", maxSearchNanos / 1000.0);
        }
    }

    static final int ACTIVE_LIMIT = 500, REHYDRATE_TOP = 8, CACHE_LIMIT = 32;
    static final String BLOB = "archive:blob", META = "archive:meta", TOMBS = "archive:tomb";

    private final NarrativeMemory.Persistence store;
    private final LinkedHashMap<Long, Item> all = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Item> active = new LinkedHashMap<>();
    private final Set<Long> tombstones = new HashSet<>();
    private final LinkedHashMap<Long, Item> cache = new LinkedHashMap<>(16, .75f, true);
    private final Map<String, Long> keys = new LinkedHashMap<>();
    private final MemorySalientIndex salient = new MemorySalientIndex();
    private MemoryIndex activeIndex = new MemoryIndex();
    private int rehydrated, cacheHits, searches;
    private long nextId = 1;
    private long indexBytes, compressedBytes, lastSearchNanos, maxSearchNanos;
    private boolean dirty;

    MemoryArchive(NarrativeMemory.Persistence store) {
        this.store = store;
        load();
    }
    private void load() {
        Set<Long> saved = new HashSet<>();
        long maxTombstone = 0;
        for (String id : parseIds(store.read(TOMBS))) try {
            long parsed = Long.parseLong(id);
            saved.add(parsed);
            maxTombstone = Math.max(maxTombstone, parsed);
        } catch (NumberFormatException ignored) {}
        tombstones.addAll(saved);
        // F-002: nextId is monotonic. It must never fall back to the highest live id, because the newest rows may have
        // been tombstoned. Old archives without next_id remain compatible: tombstone ids give the same lower bound.
        nextId = Math.max(nextId, maxTombstone + 1);
        String meta = store.read(META);
        if (meta != null && !meta.isBlank()) try {
            nextId = Math.max(nextId, new JSONObject(meta).optLong("next_id", 1));
        } catch (Exception ignored) {}
        String blob = store.read(BLOB);
        if (blob == null || blob.isBlank()) return;
        try {
            byte[] raw = gunzip(Base64.getDecoder().decode(blob));
            JSONArray rows = new JSONArray(new String(raw, StandardCharsets.UTF_8));
            for (int i = 0; i < rows.length(); i++) {
                Item item = Item.fromJson(rows.getJSONObject(i));
                if (item.deleted() || tombstones.contains(item.id()) || item.body().isBlank()) continue;
                all.put(item.id(), item);
                keys.put(item.key(), item.id());
                salient.put(item.id(), item.body() + " " + item.work() + " " + item.person(), entities(item));
                nextId = Math.max(nextId, item.id() + 1);
            }
            nextId = Math.max(nextId, maxTombstone + 1);
            rebuildActive();
            compressedBytes = blob.length();
        } catch (Exception broken) {
            // A corrupt archive must never crash the app; existing Store rows remain the source of truth.
            all.clear(); keys.clear(); active.clear(); salient.clear(); activeIndex = new MemoryIndex();
        }
    }

    private static List<String> entities(Item item) {
        List<String> out = new ArrayList<>();
        if (!item.person().isBlank()) for (String p : item.person().split("[,、/]")) if (!p.isBlank()) out.add(p.strip());
        if (!item.work().isBlank()) out.add(item.work());
        return out;
    }

    private static String ids(Set<Long> ids) {
        StringBuilder b = new StringBuilder();
        for (long id : ids) { if (b.length() > 0) b.append(','); b.append(id); }
        return b.toString();
    }
    private static List<String> parseIds(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null) return out;
        for (String p : raw.split(",")) if (!p.isBlank()) out.add(p.strip());
        return out;
    }

    private void writeTombstones() { store.write(TOMBS, ids(tombstones)); writeMeta(all.size()); }

    private void writeMeta(int count) {
        try {
            store.write(META, new JSONObject().put("version", 1).put("count", count).put("next_id", nextId)
                    .put("updated", System.currentTimeMillis()).toString());
        } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Deletes a row by id at the persistence layer without loading the archive; reload filters it out. */
    static void markDeleted(NarrativeMemory.Persistence store, long id) {
        Set<Long> ids = new HashSet<>();
        for (String p : parseIds(store.read(TOMBS))) try { ids.add(Long.parseLong(p)); } catch (NumberFormatException ignored) {}
        ids.add(id);
        store.write(TOMBS, ids(ids));
    }

    synchronized long add(Item raw) {
        if (raw == null || raw.body().isBlank() || raw.deleted()) return -1;
        Item item;
        if (raw.id() > 0) {
            item = raw;
            if (tombstones.contains(item.id())) return -1;
        } else {
            // Auto-assigned ids skip tombstones and live rows, so a deletion can never block the next save.
            long id;
            do { id = nextId++; } while (tombstones.contains(id) || all.containsKey(id));
            item = new Item(id, raw.kind(), raw.body(), raw.source(), raw.work(), raw.person(), raw.updated(),
                    raw.weight(), raw.confidence(), raw.mediaMs(), raw.importance(), false, raw.validTo());
        }
        nextId = Math.max(nextId, item.id() + 1);
        if (tombstones.contains(item.id())) return -1;
        Long existing = keys.get(item.key());
        if (existing != null && existing != item.id()) return existing;
        removeFromStructures(item.id());
        all.put(item.id(), item);
        keys.put(item.key(), item.id());
        salient.put(item.id(), item.body() + " " + item.work() + " " + item.person(), entities(item));
        if (shouldActivate(item)) addActive(item);
        dirty = true;
        return item.id();
    }

    private static boolean shouldActivate(Item item) {
        return item.importance() >= 60 || !"episode".equals(item.kind()) || item.weight() >= 4
                || !item.person().isEmpty();
    }

    private void addActive(Item item) {
        active.put(item.id(), item);
        activeIndex.put(item.id(), item.body() + " " + item.work() + " " + item.person());
        while (active.size() > ACTIVE_LIMIT) {
            Item worst = null;
            double low = Double.MAX_VALUE;
            for (Item candidate : active.values()) {
                double score = activeScore(candidate);
                if (score < low) { low = score; worst = candidate; }
            }
            if (worst == null) break;
            removeActive(worst.id());
        }
    }

    private static double activeScore(Item item) {
        return item.importance() / 100.0 + item.weight() / 10.0 + (item.confidence() / 100.0) * .3
                + ("user".equals(item.source()) ? .3 : 0);
    }

    private void removeActive(long id) {
        if (active.remove(id) != null) activeIndex.remove(id);
    }

    private void removeFromStructures(long id) {
        removeActive(id);
        Item old = all.remove(id);
        if (old != null) keys.remove(old.key(), id);
        salient.remove(id);
        cache.remove(id);
    }

    private void rebuildActive() {
        active.clear();
        activeIndex = new MemoryIndex();
        List<Item> sorted = new ArrayList<>(all.values());
        sorted.sort((a, b) -> Double.compare(activeScore(b), activeScore(a)));
        for (int i = 0; i < Math.min(ACTIVE_LIMIT, sorted.size()); i++) addActive(sorted.get(i));
    }
    synchronized boolean delete(long id) {
        if (!all.containsKey(id)) {
            if (!tombstones.add(id)) return false;
            writeTombstones();
            return true;
        }
        removeFromStructures(id);
        tombstones.add(id);
        writeTombstones();
        dirty = true;
        return true;
    }

    /** Marks an old fact as history (kept for timeline questions, excluded from current retrieval by default). */
    synchronized boolean invalidate(long id, long nowMs) {
        Item old = all.get(id);
        if (old == null) return false;
        Item next = new Item(old.id(), old.kind(), old.body(), old.source(), old.work(), old.person(), nowMs,
                old.weight(), old.confidence(), old.mediaMs(), old.importance(), old.deleted(), Math.max(1, nowMs));
        removeActive(id);
        all.put(id, next);
        dirty = true;
        return true;
    }

    /** Replaces an old memory with a corrected one; the old row is tombstoned and cannot be rehydrated again. */
    synchronized long correct(long oldId, Item replacement) {
        Item old = all.get(oldId);
        if (old == null) return -1;
        String work = replacement.work().isEmpty() ? old.work() : replacement.work();
        String person = replacement.person().isEmpty() ? old.person() : replacement.person();
        Item fresh = new Item(0, replacement.kind(), replacement.body(), replacement.source(), work, person,
                replacement.updated(), replacement.weight(), replacement.confidence(), replacement.mediaMs(),
                replacement.importance(), false, 0);
        delete(oldId);
        return add(fresh);
    }

    synchronized int deleteWork(String work) {
        if (work == null || work.isBlank()) return 0;
        int count = 0;
        for (Item item : new ArrayList<>(all.values())) if (work.equals(item.work()) && delete(item.id())) count++;
        return count;
    }

    synchronized int migrate(List<JSONObject> rows, long nowMs) {
        if (rows == null) return 0;
        int imported = 0;
        for (JSONObject row : rows) {
            Item item = Item.fromStoreRow(row);
            if (item.deleted() || tombstones.contains(item.id()) || item.body().isBlank()) continue;
            if (add(item) > 0) imported++;
        }
        if (imported > 0) dirty = true;
        return imported;
    }
    /** Ranking: active BM25 pool plus selectively rehydrated archive candidates, then normal re-ranking. */
    synchronized List<Hit> search(String query, Filter filter, int limit) {
        long start = System.nanoTime();
        searches++;
        Filter f = filter == null ? Filter.all(System.currentTimeMillis()) : filter;
        int max = Math.max(1, limit);
        LinkedHashMap<Long, Item> pool = new LinkedHashMap<>();
        List<String> entities = new ArrayList<>();
        for (Item item : active.values()) if (f.accepts(item)) pool.put(item.id(), item);
        List<Long> candidates = new ArrayList<>();
        // F-011: only candidates that survive the work/person/media filter can be rehydrated; if every salient
        // candidate belongs to another work, the fallback scan must still run for archived rows of the requested work.
        for (long id : salient.candidates(query, entities, REHYDRATE_TOP * 3)) {
            Item item = all.get(id);
            if (item != null && f.accepts(item) && !pool.containsKey(id)) candidates.add(id);
        }
        boolean fallbackScan = candidates.isEmpty();
        if (fallbackScan) {
            String[] words = NarrativeMemory.prefilterWords(query).toArray(new String[0]);
            String needle = query == null ? "" : query.strip();
            if (!needle.isEmpty()) for (Item item : all.values()) {
                if (!f.accepts(item) || pool.containsKey(item.id())) continue;
                boolean hit = item.body().contains(needle);
                if (!hit) for (String w : words) if (!w.isEmpty() && item.body().contains(w)) { hit = true; break; }
                if (hit) { pool.put(item.id(), item); if (pool.size() > ACTIVE_LIMIT + REHYDRATE_TOP) break; }
            }
        }
        int hydrated = 0;
        for (long id : candidates) {
            if (hydrated >= REHYDRATE_TOP) break;
            Item item = all.get(id);
            if (item == null || !f.accepts(item) || pool.containsKey(id)) continue;
            Item cached = cache.get(id);
            if (cached != null) cacheHits++; else {
                if (cache.size() >= CACHE_LIMIT) {
                    var eldest = cache.keySet().iterator();
                    if (eldest.hasNext()) { eldest.next(); eldest.remove(); }
                }
                cache.put(id, item);
            }
            pool.put(id, item);
            hydrated++;
            rehydrated++;
        }
        if (pool.isEmpty()) { recordTiming(start); return List.of(); }
        if (query == null || query.isBlank()) {
            List<Hit> hits = new ArrayList<>();
            for (Item item : pool.values()) hits.add(new Hit(item, activeScore(item), !active.containsKey(item.id())));
            hits.sort((a, b) -> Double.compare(b.score(), a.score()));
            recordTiming(start);
            return new ArrayList<>(hits.subList(0, Math.min(max, hits.size())));
        }
        MemoryIndex index = new MemoryIndex();
        for (Item item : pool.values()) index.put(item.id(), item.body() + " " + item.work() + " " + item.person());
        Map<Long, Double> raw = index.search(query);
        Map<Long, Double> salientHits = salient.search(query, entities);
        java.util.Set<String> counterTokens = new java.util.HashSet<>();
        for (String token : MemorySalientIndex.tokens(query, entities))
            if (token.startsWith("counter:")) counterTokens.add(token);
        // F-011: the counter hard-gate applies to counter/number-only queries ("3人", "千年前"). A mixed query that
        // also carries ordinary content words ("千年前 海辺 手紙") must not discard rows matching those words.
        boolean counterConstraint = !counterTokens.isEmpty() && counterOnlyQuery(query);
        double maxRaw = raw.values().stream().mapToDouble(Double::doubleValue).max().orElse(1);
        int terms = MemoryIndex.effectiveTerms(query);
        List<Hit> hits = new ArrayList<>();
        for (Item item : pool.values()) {
            if (counterConstraint && !salient.hasAny(item.id(), counterTokens)) continue;
            double bm25 = raw.getOrDefault(item.id(), 0.0);
            double lex = bm25 > 0 ? .5 * MemoryIndex.normalize(bm25, terms) + .5 * bm25 / Math.max(1e-9, maxRaw) : 0;
            double sal = Math.min(1.0, salientHits.getOrDefault(item.id(), 0.0) / 4.0);
            if (lex == 0 && sal == 0) continue;
            double score = lex + .35 * sal + .15 * item.importance() / 100.0 + .1 * item.confidence() / 100.0;
            if ("user".equals(item.source())) score += .08;
            if (!f.work().isBlank() && f.work().equals(item.work())) score += .15;
            if (!f.person().isBlank() && f.person().equals(item.person())) score += .15;
            if (item.updated() > 0 && f.now() >= item.updated())
                score += .12 * Math.pow(.5, (f.now() - item.updated()) / (30 * 86400000.0));
            if (score <= 0) continue;
            hits.add(new Hit(item, score, !active.containsKey(item.id())));
        }
        hits.sort(Comparator.comparingDouble((Hit h) -> -h.score()).thenComparingLong(h -> -h.item().id()));
        recordTiming(start);
        return new ArrayList<>(hits.subList(0, Math.min(max, hits.size())));
    }

    /** True when the query consists only of digits/kanji numerals, counters and separators. */
    private static boolean counterOnlyQuery(String query) {
        if (query == null) return true;
        String s = java.text.Normalizer.normalize(query, java.text.Normalizer.Form.NFKC);
        String kanji = "零〇一二三四五六七八九十百千万億";
        String counters = "人個回話章円秒分年度匹枚本冊時歳台件つ割倍階点文字羽頭着杯ページ";
        for (int i = 0; i < s.length(); ) {
            int cp = s.codePointAt(i);
            i += Character.charCount(cp);
            if (Character.isDigit(cp) || Character.isWhitespace(cp) || !Character.isLetterOrDigit(cp)) continue;
            if (cp <= 0xFFFF && (kanji.indexOf((char) cp) >= 0 || counters.indexOf((char) cp) >= 0)) continue;
            return false;
        }
        return true;
    }

    private void recordTiming(long start) {
        lastSearchNanos = System.nanoTime() - start;
        maxSearchNanos = Math.max(maxSearchNanos, lastSearchNanos);
    }
    /** Gzip archive is rewritten without tombstoned rows, so deleted information cannot return from the blob. */
    synchronized boolean flush() {
        if (!dirty && store.read(BLOB) != null) return true;
        try {
            JSONArray rows = new JSONArray();
            for (Item item : all.values()) if (!item.deleted() && !tombstones.contains(item.id())) rows.put(item.toJson());
            byte[] compressed = gzip(rows.toString().getBytes(StandardCharsets.UTF_8));
            String blob = Base64.getEncoder().encodeToString(compressed);
            store.write(BLOB, blob);
            writeMeta(rows.length());
            compressedBytes = blob.length();
            dirty = false;
            return true;
        } catch (Exception failed) { return false; }
    }

    synchronized Item get(long id) { return all.get(id); }
    synchronized int size() { return all.size(); }
    synchronized int activeSize() { return active.size(); }
    synchronized int cacheSize() { return cache.size(); }
    synchronized int tombstoneCount() { return tombstones.size(); }
    synchronized boolean isDirty() { return dirty; }

    synchronized Stats stats() {
        long itemBytes = 0;
        for (Item item : all.values()) itemBytes += 160L + item.body().length() * 2L + item.work().length() * 2L
                + item.person().length() * 2L;
        long index = salient.estimatedBytes() + active.size() * 512L;
        return new Stats(active.size(), all.size(), tombstones.size(), rehydrated, cacheHits, searches, index,
                itemBytes + index, compressedBytes, lastSearchNanos, maxSearchNanos);
    }

    private static byte[] gzip(byte[] raw) throws java.io.IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (GZIPOutputStream gz = new GZIPOutputStream(out)) { gz.write(raw); }
        return out.toByteArray();
    }
    private static byte[] gunzip(byte[] raw) throws java.io.IOException {
        try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(raw))) {
            return gz.readAllBytes();
        }
    }
}
