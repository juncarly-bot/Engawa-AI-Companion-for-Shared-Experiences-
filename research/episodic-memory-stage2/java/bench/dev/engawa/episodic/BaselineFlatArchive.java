package dev.engawa.episodic;

import java.nio.charset.StandardCharsets;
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

/**
 * Benchmark baseline B0: a faithful re-implementation of Phase 9 MemoryArchive's strategy (flat active pool of 500,
 * salient-token index over all rows, gzip archive, top-8 selective rehydration, Phase 9 scoring, delete/correct).
 * It intentionally does NOT include this research's hierarchy, slot supersede, consolidation, coverage gate,
 * abstention, mention control, or SQLite cold postings. Used only inside the benchmark for comparison.
 */
public final class BaselineFlatArchive {
    static final int ACTIVE_LIMIT = 500, REHYDRATE_TOP = 8;

    public static final class Item {
        public long id;
        public String kind = "episode";
        public String body = "";
        public String source = "user";
        public String work = "";
        public String person = "";
        public String personId = "";
        public long updated;
        public long eventAt;
        public int weight = 3;
        public int confidence = 100;
        public int importance = 60;
        public int emotion = 0;
        public boolean deleted;
        public long validTo;
        public String slotKey = "";
        public String slotValue = "";
        public String sourceRef = "";

        public Map<String, Object> toJson() {
            return Json.obj("id", id, "kind", kind, "body", body, "source", source, "work", work, "person", person,
                    "person_id", personId, "updated", updated, "event_at", eventAt, "weight", weight,
                    "confidence", confidence, "importance", importance, "emotion", emotion, "deleted", deleted,
                    "valid_to", validTo, "slot_key", slotKey, "slot_value", slotValue, "source_ref", sourceRef);
        }
        String key() { return kind + "|" + body + "|" + source; }
    }

    public static final class Hit {
        public Item item; public double score; public boolean rehydrated;
    }

    private final LinkedHashMap<Long, Item> all = new LinkedHashMap<>();
    private final LinkedHashMap<Long, Item> active = new LinkedHashMap<>();
    private final Map<String, Long> keys = new LinkedHashMap<>();
    private final Set<Long> tombstones = new HashSet<>();
    private final Map<String, Set<Long>> salientPostings = new LinkedHashMap<>();
    private final Map<Long, Set<String>> docSalient = new HashMap<>();
    private final Map<Long, Set<String>> docCounters = new HashMap<>();
    private final Set<String> knownWorks = new LinkedHashSet<>();
    private final Set<String> knownPersons = new LinkedHashSet<>();
    private long nextId = 1;
    private String blobBase64 = "";
    public long rehydrations, cacheHits;
    private Map<Long, Item> lastCache = new LinkedHashMap<>();

    public long add(Item raw, long now) {
        if (raw == null || raw.body == null || raw.body.isBlank() || raw.deleted) return -1;
        Long existing = keys.get(raw.key());
        if (existing != null && existing != raw.id) return existing;
        if (raw.id <= 0) raw.id = nextId++;
        else nextId = Math.max(nextId, raw.id + 1);
        if (tombstones.contains(raw.id)) return -1;
        all.put(raw.id, raw);
        keys.put(raw.key(), raw.id);
        if (!raw.work.isBlank()) knownWorks.add(raw.work);
        if (!raw.person.isBlank()) knownPersons.add(raw.person);
        indexSalient(raw);
        if (shouldActivate(raw)) addActive(raw);
        return raw.id;
    }

    private static boolean shouldActivate(Item item) {
        return item.importance >= 60 || !"episode".equals(item.kind) || item.weight >= 4 || !item.person.isEmpty();
    }
    private static double activeScore(Item item) {
        return item.importance / 100.0 + item.weight / 10.0 + (item.confidence / 100.0) * .3
                + ("user".equals(item.source) ? .3 : 0);
    }
    private void addActive(Item item) {
        active.put(item.id, item);
        while (active.size() > ACTIVE_LIMIT) {
            Item worst = null; double low = Double.MAX_VALUE;
            for (Item c : active.values()) { double s = activeScore(c); if (s < low) { low = s; worst = c; } }
            if (worst == null) break;
            active.remove(worst.id);
        }
    }
    private static List<String> entitiesOf(Item item) {
        List<String> out = new ArrayList<>();
        if (!item.person.isBlank()) out.add(item.person);
        if (!item.work.isBlank()) out.add(item.work);
        return out;
    }
    private void indexSalient(Item item) {
        String doc = item.body + " " + item.work + " " + item.person;
        Map<String, Double> sal = Tokens.salient(doc, entitiesOf(item));
        Set<String> toks = new LinkedHashSet<>(sal.keySet());
        Set<String> counters = new HashSet<>();
        for (String t : toks) if (t.startsWith("counter:")) counters.add(t);
        docSalient.put(item.id, toks);
        docCounters.put(item.id, counters);
        for (String t : toks) salientPostings.computeIfAbsent(t, k -> new LinkedHashSet<>()).add(item.id);
    }
    private void removeStructures(long id) {
        Item old = all.remove(id);
        active.remove(id);
        if (old != null) keys.remove(old.key(), old.id);
        Set<String> toks = docSalient.remove(id);
        if (toks != null) for (String t : toks) {
            Set<Long> s = salientPostings.get(t);
            if (s != null) { s.remove(id); if (s.isEmpty()) salientPostings.remove(t); }
        }
        docCounters.remove(id);
    }
    public boolean delete(long id) {
        if (!all.containsKey(id)) { if (!tombstones.add(id)) return false; return true; }
        removeStructures(id);
        tombstones.add(id);
        return true;
    }
    public long correct(long oldId, Item replacement, long now) {
        if (!all.containsKey(oldId)) return -1;
        delete(oldId);
        replacement.id = 0;
        return add(replacement, now);
    }

    private boolean scopeOk(Item item, String work, String personId, long now) {
        if (item.deleted || tombstones.contains(item.id)) return false;
        if (item.validTo > 0 && item.validTo <= now) return false;
        if (work != null && !work.isBlank() && !item.work.equals(work) && !item.work.isEmpty()) return false;
        if (personId != null && !personId.isBlank() && !item.personId.equals(personId) && !item.personId.isEmpty()) return false;
        return true;
    }

    private Map<Long, Double> salientSearch(String query, List<String> entities) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        for (Map.Entry<String, Double> e : Tokens.salient(query, entities).entrySet()) {
            Set<Long> docs = salientPostings.get(e.getKey());
            if (docs == null) continue;
            double w = e.getValue();
            for (long id : docs) scores.merge(id, w, Double::sum);
        }
        return scores;
    }

    public List<Hit> search(String query, String work, String personId, String person, long now, int limit) {
        q = query == null ? "" : query.strip();
        LinkedHashMap<Long, Item> pool = new LinkedHashMap<>();
        for (Item item : active.values()) if (scopeOk(item, work, personId, now)) pool.put(item.id, item);

        List<String> entities = new ArrayList<>();
        if (work != null && !work.isBlank()) entities.add(work);
        if (person != null && !person.isBlank()) entities.add(person);
        for (String w : knownWorks) if (!w.isBlank() && Tokens.normalize(q).contains(Tokens.normalize(w))) entities.add(w);
        for (String p : knownPersons) if (!p.isBlank() && Tokens.normalize(q).contains(Tokens.normalize(p))) entities.add(p);

        Map<Long, Double> salientScores = salientSearch(q, entities);
        List<Long> candidates = new ArrayList<>();
        for (Map.Entry<Long, Double> e : salientScores.entrySet()) {
            Item it = all.get(e.getKey());
            if (it != null && scopeOk(it, work, personId, now)) candidates.add(e.getKey());
        }
        candidates.sort((a, b) -> Double.compare(salientScores.getOrDefault(b, 0.0), salientScores.getOrDefault(a, 0.0)));
        boolean fallback = candidates.isEmpty();
        if (fallback) {
            String needle = q;
            List<String> words = prefilterWords(q);
            if (!needle.isEmpty()) for (Item item : all.values()) {
                if (!scopeOk(item, work, personId, now) || pool.containsKey(item.id)) continue;
                boolean hit = item.body.contains(needle);
                if (!hit) for (String w : words) if (!w.isEmpty() && item.body.contains(w)) { hit = true; break; }
                if (hit) { pool.put(item.id, item); if (pool.size() > ACTIVE_LIMIT + REHYDRATE_TOP) break; }
            }
        }
        int hydrated = 0;
        for (Long id : candidates) {
            if (hydrated >= REHYDRATE_TOP) break;
            Item it = all.get(id);
            if (it == null || pool.containsKey(id)) continue;
            if (lastCache.containsKey(id)) cacheHits++;
            lastCache.put(id, it);
            if (lastCache.size() > 32) { var itr = lastCache.keySet().iterator(); if (itr.hasNext()) { itr.next(); itr.remove(); } }
            pool.put(id, it); hydrated++; rehydrations++;
        }
        if (pool.isEmpty()) return List.of();
        if (q.isEmpty()) {
            List<Hit> hits = new ArrayList<>();
            for (Item it : pool.values()) { Hit h = new Hit(); h.item = it; h.score = activeScore(it); h.rehydrated = !active.containsKey(it.id); hits.add(h); }
            hits.sort((a, b) -> { int c = Double.compare(b.score, a.score); return c != 0 ? c : Long.compare(b.item.id, a.item.id); });
            return new ArrayList<>(hits.subList(0, Math.min(limit, hits.size())));
        }
        // BM25 over pool (same as Phase 9 MemoryArchive.search)
        int n = pool.size();
        Map<String, Integer> qTerms = Tokens.lexicalCountsPhase9(q);
        int queryTerms = Math.max(1, new LinkedHashSet<>(qTerms.keySet()).size() / 2);
        Map<Long, Integer> lengths = new HashMap<>();
        Map<Long, Map<String, Integer>> counts = new HashMap<>();
        long totalLen = 0;
        for (Item it : pool.values()) {
            Map<String, Integer> c = Tokens.lexicalCountsPhase9(it.body + " " + it.work + " " + it.person);
            counts.put(it.id, c);
            int len = 0; for (int v : c.values()) len += v;
            lengths.put(it.id, len); totalLen += len;
        }
        double avgLen = Math.max(1e-9, (double) totalLen / n);
        Map<String, Double> idf = new HashMap<>();
        for (String term : qTerms.keySet()) {
            int df = 0;
            for (Map<String, Integer> c : counts.values()) if (c.containsKey(term)) df++;
            idf.put(term, Math.log(1 + (n - df + 0.5) / (df + 0.5)));
        }
        Map<Long, Double> raw = new HashMap<>();
        double maxRaw = 0;
        for (Item it : pool.values()) {
            Map<String, Integer> c = counts.get(it.id);
            double len = lengths.get(it.id);
            double score = 0;
            for (String term : idf.keySet()) {
                Integer tf = c.get(term);
                if (tf == null) continue;
                score += idf.get(term) * tf * (1.2 + 1) / (tf + 1.2 * (1 - 0.75 + 0.75 * len / avgLen));
            }
            raw.put(it.id, score);
            if (score > maxRaw) maxRaw = score;
        }
        Set<String> qCounters = new HashSet<>();
        for (String t : Tokens.salient(q, entities).keySet()) if (t.startsWith("counter:")) qCounters.add(t);
        double normMax = Math.max(1e-9, maxRaw);
        List<Hit> hits = new ArrayList<>();
        for (Item it : pool.values()) {
            if (!qCounters.isEmpty()) {
                Set<String> dc = docCounters.getOrDefault(it.id, Set.of());
                boolean any = false; for (String c : qCounters) if (dc.contains(c)) { any = true; break; }
                if (!any) continue;
            }
            double bm25 = raw.getOrDefault(it.id, 0.0);
            double lex = bm25 > 0 ? 0.5 * sigmoid(bm25, queryTerms) + 0.5 * bm25 / normMax : 0;
            double salRaw = salientScores.getOrDefault(it.id, 0.0);
            double sal = Math.min(1.0, salRaw / 4.0);
            if (lex == 0 && sal == 0) continue;
            double score = lex + 0.35 * sal + 0.15 * it.importance / 100.0 + 0.10 * it.confidence / 100.0;
            if ("user".equals(it.source)) score += 0.08;
            if (work != null && !work.isBlank() && work.equals(it.work)) score += 0.15;
            if (personId != null && !personId.isBlank() && personId.equals(it.personId)) score += 0.15;
            if (it.updated > 0 && now >= it.updated)
                score += 0.12 * Math.pow(0.5, (now - it.updated) / (30 * 86_400_000.0));
            if (score <= 0) continue;
            Hit h = new Hit(); h.item = it; h.score = score; h.rehydrated = !active.containsKey(it.id);
            hits.add(h);
        }
        hits.sort((a, b) -> { int c = Double.compare(b.score, a.score); return c != 0 ? c : Long.compare(b.item.id, a.item.id); });
        return new ArrayList<>(hits.subList(0, Math.min(limit, hits.size())));
    }
    private String q = "";

    private static double sigmoid(double raw, int queryTerms) {
        double mid, slope;
        if (queryTerms <= 3) { mid = 5; slope = .7; }
        else if (queryTerms <= 6) { mid = 7; slope = .6; }
        else if (queryTerms <= 9) { mid = 9; slope = .5; }
        else if (queryTerms <= 15) { mid = 10; slope = .5; }
        else { mid = 12; slope = .5; }
        return 1 / (1 + Math.exp(-slope * (raw - mid)));
    }
    private static List<String> prefilterWords(String query) {
        List<String> words = new ArrayList<>();
        if (query == null) return words;
        for (String w : java.text.Normalizer.normalize(query, java.text.Normalizer.Form.NFKC).split("[\\s、。,.!?！？「」]+"))
            if (w.codePointCount(0, w.length()) >= 2 && !words.contains(w)) words.add(w);
        words.sort((a, b) -> b.length() - a.length());
        return words.subList(0, Math.min(2, words.size()));
    }

    /** Serializes the whole archive to JSON -> gzip -> Base64 like Phase 9's archive:blob flush. */
    public long flushBlob() {
        List<Object> rows = new ArrayList<>();
        for (Item it : all.values()) if (!it.deleted && !tombstones.contains(it.id)) rows.add(it.toJson());
        byte[] raw = Json.stringify(rows).getBytes(StandardCharsets.UTF_8);
        byte[] gz = GzipCodec.gzip(raw);
        blobBase64 = Base64.getEncoder().encodeToString(gz);
        return raw.length;
    }
    public long blobBytes() { return blobBase64.length(); }
    public int size() { return all.size(); }
    public int activeSize() { return active.size(); }
    public int tombstoneCount() { return tombstones.size(); }
    public long rawTextBytes() {
        long n = 0;
        for (Item it : all.values()) n += it.body.getBytes(StandardCharsets.UTF_8).length + 120L;
        return n;
    }
    public long salientIndexBytes() {
        long n = 0;
        for (var e : salientPostings.entrySet()) n += 40L + e.getKey().length() * 2L + e.getValue().size() * 8L;
        for (var e : docSalient.entrySet()) n += 24L + e.getValue().size() * 24L;
        return n;
    }
    public long nextId() { return nextId; }
    public Map<Long, Item> allItems() { return all; }
}
