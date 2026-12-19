package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * In-memory reference store. Cold chunks are still gzip-encoded/decoded and postings are still kept separately,
 * so the engine exercises the same tiering and rehydration code paths as with SQLite. Not persistent across restarts.
 */
public final class InMemoryStore implements MemoryStore {
    private final Map<Long, MemoryRecord> hot = new LinkedHashMap<>();
    private final Map<Long, ColdMeta> coldMeta = new LinkedHashMap<>();
    private final Map<Integer, byte[]> chunks = new LinkedHashMap<>();
    private final Map<Integer, Long> chunkRaw = new HashMap<>();
    private final Map<String, Map<Long, Double>> postings = new LinkedHashMap<>();
    private final Map<Long, Map<String, Double>> docTokens = new LinkedHashMap<>();
    private final Map<String, Long> df = new HashMap<>();
    private final Map<String, Integer> tokenIds = new LinkedHashMap<>();
    private final Map<Integer, String> tokenById = new HashMap<>();
    private final Map<String, Long> slots = new LinkedHashMap<>();
    private final Map<Long, Long> tombstones = new LinkedHashMap<>();
    private final Map<Long, String> tombReason = new HashMap<>();
    private final Map<Long, long[]> links = new LinkedHashMap<>(); // src -> {dst, relationOrdinal?}
    private final Map<Long, String> linkRelation = new HashMap<>();
    private final Map<String, long[]> mentions = new LinkedHashMap<>();
    private final Map<String, String> meta = new LinkedHashMap<>();

    private Snapshot snapshot;

    @Override public void open() {}
    @Override public void close() { snapshot = null; }
    @Override public boolean persistent() { return false; }
    @Override public void begin() { if (snapshot == null) snapshot = snapshot(); }
    @Override public void commit() { snapshot = null; }
    @Override public void rollback() { if (snapshot != null) { restore(snapshot); snapshot = null; } }
    @Override public boolean inTransaction() { return snapshot != null; }

    /** Test/preview transaction support: snapshots all in-memory tables so rollback is real (not a no-op). */
    private static final class Snapshot {
        Map<Long, MemoryRecord> hot; Map<Long, ColdMeta> coldMeta; Map<Integer, byte[]> chunks; Map<Integer, Long> chunkRaw;
        Map<String, Map<Long, Double>> postings; Map<Long, Map<String, Double>> docTokens; Map<String, Long> df;
        Map<String, Integer> tokenIds; Map<Integer, String> tokenById; Map<String, Long> slots; Map<Long, Long> tombstones;
        Map<Long, String> tombReason; Map<Long, long[]> links; Map<Long, String> linkRelation; Map<String, long[]> mentions;
        Map<String, String> meta;
    }

    private static ColdMeta copyMeta(ColdMeta m) {
        ColdMeta c = new ColdMeta();
        c.id = m.id; c.layer = m.layer; c.provenance = m.provenance; c.work = m.work; c.person = m.person;
        c.personId = m.personId; c.slotKey = m.slotKey; c.importance = m.importance; c.confidence = m.confidence;
        c.eventAt = m.eventAt; c.createdAt = m.createdAt; c.validTo = m.validTo; c.status = m.status;
        c.chunkId = m.chunkId; c.outcome = m.outcome; c.pinned = m.pinned;
        return c;
    }

    private Snapshot snapshot() {
        Snapshot s = new Snapshot();
        s.hot = new LinkedHashMap<>();
        for (var e : hot.entrySet()) s.hot.put(e.getKey(), e.getValue().copy());
        s.coldMeta = new LinkedHashMap<>();
        for (var e : coldMeta.entrySet()) s.coldMeta.put(e.getKey(), copyMeta(e.getValue()));
        s.chunks = new LinkedHashMap<>();
        for (var e : chunks.entrySet()) s.chunks.put(e.getKey(), e.getValue().clone());
        s.chunkRaw = new LinkedHashMap<>(chunkRaw);
        s.postings = new LinkedHashMap<>();
        for (var e : postings.entrySet()) s.postings.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        s.docTokens = new LinkedHashMap<>();
        for (var e : docTokens.entrySet()) s.docTokens.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        s.df = new LinkedHashMap<>(df);
        s.tokenIds = new LinkedHashMap<>(tokenIds);
        s.tokenById = new LinkedHashMap<>(tokenById);
        s.slots = new LinkedHashMap<>(slots);
        s.tombstones = new LinkedHashMap<>(tombstones);
        s.tombReason = new LinkedHashMap<>(tombReason);
        s.links = new LinkedHashMap<>();
        for (var e : links.entrySet()) s.links.put(e.getKey(), e.getValue().clone());
        s.linkRelation = new LinkedHashMap<>(linkRelation);
        s.mentions = new LinkedHashMap<>();
        for (var e : mentions.entrySet()) s.mentions.put(e.getKey(), e.getValue().clone());
        s.meta = new LinkedHashMap<>(meta);
        return s;
    }

    private void restore(Snapshot s) {
        for (var map : new Map[]{hot, coldMeta, chunks, chunkRaw, postings, docTokens, df, tokenIds, tokenById, slots,
                tombstones, tombReason, links, linkRelation, mentions, meta}) map.clear();
        hot.putAll(s.hot); coldMeta.putAll(s.coldMeta); chunks.putAll(s.chunks); chunkRaw.putAll(s.chunkRaw);
        postings.putAll(s.postings); docTokens.putAll(s.docTokens); df.putAll(s.df); tokenIds.putAll(s.tokenIds);
        tokenById.putAll(s.tokenById); slots.putAll(s.slots); tombstones.putAll(s.tombstones);
        tombReason.putAll(s.tombReason); links.putAll(s.links); linkRelation.putAll(s.linkRelation);
        mentions.putAll(s.mentions); meta.putAll(s.meta);
    }

    @Override public void putHot(MemoryRecord r) { hot.put(r.id, r.copy()); }
    @Override public MemoryRecord getHot(long id) { MemoryRecord r = hot.get(id); return r == null ? null : r.copy(); }
    @Override public List<MemoryRecord> allHot() {
        List<MemoryRecord> out = new ArrayList<>(hot.size());
        for (MemoryRecord r : hot.values()) out.add(r.copy());
        return out;
    }
    @Override public void removeHot(long id) { hot.remove(id); }
    @Override public long countHot() { return hot.size(); }

    @Override public void putColdMeta(ColdMeta m) {
        ColdMeta c = new ColdMeta();
        c.id = m.id; c.layer = m.layer; c.provenance = m.provenance; c.work = m.work; c.person = m.person;
        c.personId = m.personId; c.slotKey = m.slotKey; c.importance = m.importance; c.confidence = m.confidence;
        c.eventAt = m.eventAt; c.createdAt = m.createdAt; c.validTo = m.validTo; c.status = m.status;
        c.chunkId = m.chunkId; c.outcome = m.outcome; c.pinned = m.pinned;
        coldMeta.put(c.id, c);
    }
    @Override public ColdMeta getColdMeta(long id) {
        ColdMeta m = coldMeta.get(id);
        if (m == null) return null;
        ColdMeta c = new ColdMeta();
        c.id = m.id; c.layer = m.layer; c.provenance = m.provenance; c.work = m.work; c.person = m.person;
        c.personId = m.personId; c.slotKey = m.slotKey; c.importance = m.importance; c.confidence = m.confidence;
        c.eventAt = m.eventAt; c.createdAt = m.createdAt; c.validTo = m.validTo; c.status = m.status;
        c.chunkId = m.chunkId; c.outcome = m.outcome; c.pinned = m.pinned;
        return c;
    }
    @Override public List<ColdMeta> allColdMeta() {
        List<ColdMeta> out = new ArrayList<>();
        for (Long id : coldMeta.keySet()) out.add(getColdMeta(id));
        return out;
    }
    @Override public List<ColdMeta> coldMetaByWork(String work) {
        List<ColdMeta> out = new ArrayList<>();
        String w = work == null ? "" : work;
        for (ColdMeta m : coldMeta.values()) if (w.equals(m.work)) out.add(getColdMeta(m.id));
        return out;
    }
    @Override public void removeColdMeta(long id) { coldMeta.remove(id); }
    @Override public long countCold() { return coldMeta.size(); }
    @Override public Set<String> coldWorks() {
        Set<String> out = new LinkedHashSet<>();
        for (ColdMeta m : coldMeta.values()) if (!m.work.isEmpty()) out.add(m.work);
        return out;
    }
    @Override public long countColdByLayer(MemoryRecord.Layer layer) {
        long n = 0;
        for (ColdMeta m : coldMeta.values()) if (m.layer == layer) n++;
        return n;
    }
    @Override public Map<Long, MemoryRecord> readChunk(int chunkId) {
        byte[] blob = chunks.get(chunkId);
        return blob == null ? new LinkedHashMap<>() : GzipCodec.decodeChunk(blob);
    }
    @Override public void writeChunk(int chunkId, Collection<MemoryRecord> records) {
        chunks.put(chunkId, GzipCodec.encodeChunk(records));
        long raw = 0;
        for (MemoryRecord r : records) raw += r.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 160L;
        chunkRaw.put(chunkId, raw);
    }
    @Override public void deleteChunk(int chunkId) { chunks.remove(chunkId); chunkRaw.remove(chunkId); }
    @Override public List<Integer> chunkIds() { return new ArrayList<>(chunks.keySet()); }
    @Override public long chunkBlobBytes() { long n = 0; for (byte[] b : chunks.values()) n += b.length; return n; }
    @Override public long chunkRawBytes() { long n = 0; for (long v : chunkRaw.values()) n += v; return n; }

    @Override public void putPostings(long memoryId, Map<String, Double> weightedTokens) {
        removePostings(memoryId);
        putPostingsBatch(Map.of(memoryId, weightedTokens));
    }
    @Override public void putPostingsBatch(Map<Long, Map<String, Double>> batch) {
        for (Map.Entry<Long, Map<String, Double>> e : batch.entrySet()) {
            Map<String, Double> tokens = new LinkedHashMap<>(e.getValue());
            docTokens.put(e.getKey(), tokens);
            for (Map.Entry<String, Double> t : tokens.entrySet()) {
                postings.computeIfAbsent(t.getKey(), k -> new LinkedHashMap<>()).put(e.getKey(), t.getValue());
                df.merge(t.getKey(), 1L, Long::sum);
            }
        }
    }
    @Override public void removePostings(long memoryId) {
        Map<String, Double> old = docTokens.remove(memoryId);
        if (old == null) return;
        for (String t : old.keySet()) {
            Map<Long, Double> docs = postings.get(t);
            if (docs != null) {
                docs.remove(memoryId);
                if (docs.isEmpty()) postings.remove(t);
            }
            long d = df.getOrDefault(t, 0L) - 1;
            if (d <= 0) df.remove(t); else df.put(t, d);
        }
    }
    @Override public List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter f, int limit) {
        if (tokenIds == null || tokenIds.isEmpty() || limit <= 0) return List.of();
        Map<Long, Double> scores = new HashMap<>();
        for (int tid : tokenIds) {
            String token = tokenById.get(tid);
            Map<Long, Double> docs = token == null ? null : postings.get(token);
            if (docs == null) continue;
            for (Map.Entry<Long, Double> e : docs.entrySet()) scores.merge(e.getKey(), e.getValue(), Double::sum);
        }
        List<Map.Entry<Long, Double>> ranked = new ArrayList<>();
        for (Map.Entry<Long, Double> e : scores.entrySet()) {
            ColdMeta m = coldMeta.get(e.getKey());
            if (m == null) continue;
            if (f != null) {
                if (!f.work.isEmpty() && !(f.work.equals(m.work) || (f.allowGlobalWork && m.work.isEmpty()))) continue;
                if (!f.personId.isEmpty() && !(f.personId.equals(m.personId) || (f.allowGlobalPerson && m.personId.isEmpty()))) continue;
                if (!f.includeHistory) {
                    if (m.status != MemoryRecord.Status.ACTIVE) continue;
                    if (m.validTo != 0 && m.validTo <= f.now) continue;
                } else if (m.status == MemoryRecord.Status.RETRACTED) continue;
            }
            ranked.add(e);
        }
        ranked.sort(Comparator.<Map.Entry<Long, Double>>comparingDouble(e -> -e.getValue()).thenComparingLong(e -> -e.getKey()));
        List<ColdHit> out = new ArrayList<>();
        for (Map.Entry<Long, Double> e : ranked) {
            if (out.size() >= limit) break;
            ColdMeta m = coldMeta.get(e.getKey());
            out.add(new ColdHit(e.getKey(), m == null ? 0 : m.chunkId, e.getValue()));
        }
        return out;
    }
    @Override public Map<String, TokenStat> tokenStats(java.util.Collection<String> tokens) {
        Map<String, TokenStat> out = new HashMap<>();
        if (tokens != null) for (String t : tokens) {
            Long d = df.get(t);
            if (d == null || d <= 0) continue;
            int tid = tokenIds.computeIfAbsent(t, k -> { int id = tokenIds.size() + 1; tokenById.put(id, k); return id; });
            out.put(t, new TokenStat(tid, d));
        }
        return out;
    }
    @Override public long tokenDf(String token) { return df.getOrDefault(token, 0L); }
    @Override public long coldTokenRows() { long n = 0; for (Map<String, Double> m : docTokens.values()) n += m.size(); return n; }

    @Override public void putSlot(String slotKey, long memoryId, long updatedAt) { slots.put(slotKey, memoryId); }
    @Override public Long getSlot(String slotKey) { return slots.get(slotKey); }
    @Override public void removeSlot(String slotKey, long memoryId) { slots.remove(slotKey, memoryId); }
    @Override public Map<String, Long> allSlots() { return new LinkedHashMap<>(slots); }

    @Override public void addTombstone(long id, long at, String reason) { tombstones.put(id, at); tombReason.put(id, reason); }
    @Override public boolean isTombstoned(long id) { return tombstones.containsKey(id); }
    @Override public Set<Long> tombstoneIds() { return new LinkedHashSet<>(tombstones.keySet()); }
    @Override public void putLink(long srcId, long dstId, String relation) {
        links.put(srcId, new long[]{dstId}); linkRelation.put(srcId, relation);
    }
    @Override public Long linkTarget(long srcId, String relation) {
        if (!relation.equals(linkRelation.get(srcId))) return null;
        long[] t = links.get(srcId);
        return t == null ? null : t[0];
    }
    @Override public String linkRelation(long srcId) { return linkRelation.get(srcId); }
    @Override public List<Long> linkSourcesTo(long dstId, String relation) {
        List<Long> out = new ArrayList<>();
        for (Map.Entry<Long, long[]> e : links.entrySet())
            if (e.getValue()[0] == dstId && relation.equals(linkRelation.get(e.getKey()))) out.add(e.getKey());
        out.sort(Long::compareTo);
        return out;
    }
    @Override public void removeLink(long srcId) { links.remove(srcId); linkRelation.remove(srcId); }

    @Override public void putMention(String key, long lastAt, int count) { mentions.put(key, new long[]{lastAt, count}); }
    @Override public long[] getMention(String key) { long[] v = mentions.get(key); return v == null ? null : new long[]{v[0], v[1]}; }
    @Override public void clearMentions() { mentions.clear(); }
    @Override public String getMeta(String key) { return meta.get(key); }
    @Override public void putMeta(String key, String value) { meta.put(key, value == null ? "" : value); }

    @Override public void checkpoint() {}
    @Override public void vacuum() {}
    @Override public void eraseAll() {
        hot.clear(); coldMeta.clear(); chunks.clear(); chunkRaw.clear(); postings.clear(); docTokens.clear(); df.clear();
        tokenIds.clear(); tokenById.clear();
        slots.clear(); tombstones.clear(); tombReason.clear(); links.clear(); linkRelation.clear(); mentions.clear(); meta.clear();
    }
    @Override public long storageBytes() { return chunkBlobBytes() + coldTokenRows() * 18L; }
    @Override public long checkpointChanges() { return 0; }
}
