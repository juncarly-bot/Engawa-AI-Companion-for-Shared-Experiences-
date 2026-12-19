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
 * In-memory reference store. Cold chunks, compressed-posting-equivalent chunk token maps and chunk centroid
 * vectors follow the same contracts as {@link JdbcSqliteStore}; not persistent across restarts.
 */
public final class InMemoryStore implements MemoryStore {
    private final Map<Long, MemoryRecord> hot = new LinkedHashMap<>();
    private final Map<Long, ColdMeta> coldMeta = new LinkedHashMap<>();
    private final Map<Integer, byte[]> chunks = new LinkedHashMap<>();
    private final Map<Integer, Long> chunkRaw = new HashMap<>();
    private final Map<Integer, float[]> chunkVec = new LinkedHashMap<>();

    private final Map<String, Map<Integer, Double>> chunkPostings = new LinkedHashMap<>();
    private final Map<String, Long> coldDf = new HashMap<>();
    private final Map<Long, Map<String, Double>> docTokens = new LinkedHashMap<>(); // legacy

    private final Map<String, Long> slots = new LinkedHashMap<>();
    private final Map<Long, Long> tombstones = new LinkedHashMap<>();
    private final Map<Long, String> tombReason = new HashMap<>();
    private final Map<Long, long[]> links = new LinkedHashMap<>();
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

    /** Test/preview transaction support (from Phase 10): snapshots all tables so rollback is real, not a no-op. */
    private static final class Snapshot {
        Map<Long, MemoryRecord> hot;
        Map<Long, ColdMeta> coldMeta;
        Map<Integer, byte[]> chunks;
        Map<Integer, Long> chunkRaw;
        Map<Integer, float[]> chunkVec;
        Map<String, Map<Integer, Double>> chunkPostings;
        Map<String, Long> coldDf;
        Map<Long, Map<String, Double>> docTokens;
        Map<String, Long> slots;
        Map<Long, Long> tombstones;
        Map<Long, String> tombReason;
        Map<Long, long[]> links;
        Map<Long, String> linkRelation;
        Map<String, long[]> mentions;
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
        s.chunkVec = new LinkedHashMap<>();
        for (var e : chunkVec.entrySet()) s.chunkVec.put(e.getKey(), e.getValue().clone());
        s.chunkPostings = new LinkedHashMap<>();
        for (var e : chunkPostings.entrySet()) s.chunkPostings.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
        s.coldDf = new LinkedHashMap<>(coldDf);
        s.docTokens = new LinkedHashMap<>();
        for (var e : docTokens.entrySet()) s.docTokens.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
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

    @SuppressWarnings({"unchecked", "rawtypes"})
    private void restore(Snapshot s) {
        for (Map map : new Map[]{hot, coldMeta, chunks, chunkRaw, chunkVec, chunkPostings, coldDf, docTokens, slots,
                tombstones, tombReason, links, linkRelation, mentions, meta}) map.clear();
        hot.putAll(s.hot); coldMeta.putAll(s.coldMeta); chunks.putAll(s.chunks); chunkRaw.putAll(s.chunkRaw);
        chunkVec.putAll(s.chunkVec); chunkPostings.putAll(s.chunkPostings); coldDf.putAll(s.coldDf);
        docTokens.putAll(s.docTokens); slots.putAll(s.slots); tombstones.putAll(s.tombstones);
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
    @Override public void deleteChunk(int chunkId) { chunks.remove(chunkId); chunkRaw.remove(chunkId); chunkVec.remove(chunkId); }
    @Override public List<Integer> chunkIds() { return new ArrayList<>(chunks.keySet()); }
    @Override public long chunkBlobBytes() { long n = 0; for (byte[] b : chunks.values()) n += b.length; return n; }
    @Override public long chunkRawBytes() { long n = 0; for (long v : chunkRaw.values()) n += v; return n; }

    @Override public void putChunkPostingsBatch(Map<Integer, ChunkTokenUpdate> batch) {
        if (batch == null) return;
        for (Map.Entry<Integer, ChunkTokenUpdate> ce : batch.entrySet()) {
            int chunkId = ce.getKey();
            ChunkTokenUpdate u = ce.getValue();
            for (Map.Entry<String, Double> we : u.weights.entrySet()) {
                String token = we.getKey();
                double delta = we.getValue();
                Map<Integer, Double> per = chunkPostings.computeIfAbsent(token, k -> new LinkedHashMap<>());
                double nv = per.getOrDefault(chunkId, 0.0) + delta;
                if (nv <= 1e-9) per.remove(chunkId); else per.put(chunkId, nv);
                if (per.isEmpty()) chunkPostings.remove(token);
            }
            for (Map.Entry<String, Integer> de : u.dfCounts.entrySet()) {
                long nv = coldDf.getOrDefault(de.getKey(), 0L) + de.getValue();
                if (nv <= 0) coldDf.remove(de.getKey()); else coldDf.put(de.getKey(), nv);
            }
        }
    }
    @Override public void flushPostings() {}
    @Override public Map<String, ColdTokenStat> coldTokenStats(Collection<String> tokens) {
        Map<String, ColdTokenStat> out = new HashMap<>();
        if (tokens == null) return out;
        for (String t : tokens) {
            long df = coldDf.getOrDefault(t, 0L);
            Map<Integer, Double> per = chunkPostings.get(t);
            long cf = per == null ? 0 : per.size();
            if (df > 0 || cf > 0) out.put(t, new ColdTokenStat(t, df, cf));
        }
        return out;
    }
    @Override public List<ColdChunkHit> searchColdChunks(List<String> tokens, Map<String, Double> queryWeights, int limit) {
        Map<Integer, Double> scores = new HashMap<>();
        if (tokens != null) for (String t : tokens) {
            Map<Integer, Double> per = chunkPostings.get(t);
            if (per == null) continue;
            double qw = queryWeights != null ? queryWeights.getOrDefault(t, 1.0) : 1.0;
            for (Map.Entry<Integer, Double> e : per.entrySet()) scores.merge(e.getKey(), qw * e.getValue(), Double::sum);
        }
        List<Map.Entry<Integer, Double>> list = new ArrayList<>(scores.entrySet());
        list.sort(Comparator.<Map.Entry<Integer, Double>>comparingDouble(e -> -e.getValue()).thenComparingInt(Map.Entry::getKey));
        List<ColdChunkHit> out = new ArrayList<>();
        for (Map.Entry<Integer, Double> e : list) { if (out.size() >= limit) break; out.add(new ColdChunkHit(e.getKey(), e.getValue())); }
        return out;
    }
    @Override public long coldChunkPostingPairs() {
        long n = 0; for (Map<Integer, Double> m : chunkPostings.values()) n += m.size(); return n;
    }
    @Override public long coldChunkPostingTokens() { return chunkPostings.size(); }
    @Override public long coldChunkPostingBytes() { return coldChunkPostingPairs() * 4L + chunkPostings.size() * 16L; }

    @Override public void putChunkVector(int chunkId, float[] vec) { chunkVec.put(chunkId, vec == null ? new float[0] : vec.clone()); }
    @Override public float[] getChunkVector(int chunkId) { float[] v = chunkVec.get(chunkId); return v == null ? new float[0] : v.clone(); }
    @Override public Map<Integer, float[]> allChunkVectors() {
        Map<Integer, float[]> out = new LinkedHashMap<>();
        for (Map.Entry<Integer, float[]> e : chunkVec.entrySet()) out.put(e.getKey(), e.getValue().clone());
        return out;
    }
    @Override public void deleteChunkVector(int chunkId) { chunkVec.remove(chunkId); }

    // Legacy row-posting methods: retained so legacy tests/API users still compile; engine uses chunk postings.
    @Override public void putPostings(long memoryId, Map<String, Double> weightedTokens) { docTokens.put(memoryId, new LinkedHashMap<>(weightedTokens)); }
    @Override public void putPostingsBatch(Map<Long, Map<String, Double>> batch) {
        for (Map.Entry<Long, Map<String, Double>> e : batch.entrySet()) docTokens.put(e.getKey(), new LinkedHashMap<>(e.getValue()));
    }
    @Override public void removePostings(long memoryId) { docTokens.remove(memoryId); }
    @Override public List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter filter, int limit) { return List.of(); }
    @Override public Map<String, TokenStat> tokenStats(Collection<String> tokens) { return Map.of(); }
    @Override public long tokenDf(String token) { return coldDf.getOrDefault(token, 0L); }
    @Override public long coldTokenRows() { long n = 0; for (Map<String, Double> m : docTokens.values()) n += m.size(); return n; }

    @Override public void putSlot(String slotKey, long memoryId, long updatedAt) { slots.put(slotKey, memoryId); }
    @Override public Long getSlot(String slotKey) { return slots.get(slotKey); }
    @Override public void removeSlot(String slotKey, long memoryId) { slots.remove(slotKey, memoryId); }
    @Override public Map<String, Long> allSlots() { return new LinkedHashMap<>(slots); }

    @Override public void addTombstone(long id, long at, String reason) { tombstones.put(id, at); tombReason.put(id, reason); }
    @Override public boolean isTombstoned(long id) { return tombstones.containsKey(id); }
    @Override public Set<Long> tombstoneIds() { return new LinkedHashSet<>(tombstones.keySet()); }
    @Override public void putLink(long srcId, long dstId, String relation) { links.put(srcId, new long[]{dstId}); linkRelation.put(srcId, relation); }
    @Override public Long linkTarget(long srcId, String relation) {
        if (!relation.equals(linkRelation.get(srcId))) return null;
        long[] t = links.get(srcId); return t == null ? null : t[0];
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
        hot.clear(); coldMeta.clear(); chunks.clear(); chunkRaw.clear(); chunkVec.clear();
        chunkPostings.clear(); coldDf.clear(); docTokens.clear();
        slots.clear(); tombstones.clear(); tombReason.clear(); links.clear(); linkRelation.clear(); mentions.clear(); meta.clear();
    }
    @Override public long storageBytes() { return chunkBlobBytes() + coldChunkPostingBytes() + (long) chunkVec.size() * 264L; }
    @Override public long checkpointChanges() { return 0; }
}
