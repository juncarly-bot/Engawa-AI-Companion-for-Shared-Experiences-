package dev.engawa.episodic;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Persistence contract for the episodic memory engine. Stage 2 adds compressed chunk-level postings and compact
 * chunk centroid vectors; the legacy per-memory row-posting methods are retained for API compatibility and
 * storage comparisons but are not used by the Stage 2 recall path.
 */
public interface MemoryStore extends AutoCloseable {
    void open();
    @Override void close();
    boolean persistent();

    // transactions (no-ops allowed for in-memory)
    void begin();
    void commit();
    void rollback();
    /** True while an external transaction (e.g. the Phase 10 legacy migration) is open on this store. */
    default boolean inTransaction() { return false; }

    // hot tier rows
    void putHot(MemoryRecord r);
    MemoryRecord getHot(long id);
    List<MemoryRecord> allHot();
    void removeHot(long id);
    long countHot();

    // cold tier: metadata + gzip chunks
    void putColdMeta(ColdMeta m);
    ColdMeta getColdMeta(long id);
    List<ColdMeta> allColdMeta();
    List<ColdMeta> coldMetaByWork(String work);
    void removeColdMeta(long id);
    long countCold();
    Set<String> coldWorks();
    long countColdByLayer(MemoryRecord.Layer layer);
    Map<Long, MemoryRecord> readChunk(int chunkId);
    void writeChunk(int chunkId, Collection<MemoryRecord> records);
    void deleteChunk(int chunkId);
    List<Integer> chunkIds();
    long chunkBlobBytes();
    long chunkRawBytes();

    // Stage 2 compact chunk-level postings
    default void putChunkPostingsBatch(Map<Integer, ChunkTokenUpdate> batch) {}
    default void flushPostings() {}
    default Map<String, ColdTokenStat> coldTokenStats(Collection<String> tokens) { return Map.of(); }
    default List<ColdChunkHit> searchColdChunks(List<String> tokens, Map<String, Double> queryWeights, int limit) { return List.of(); }
    default long coldChunkPostingPairs() { return 0; }
    default long coldChunkPostingTokens() { return 0; }
    default long coldChunkPostingBytes() { return 0; }

    // Stage 2 compact chunk centroid vectors (encoded by the store; int8 by default)
    default void putChunkVector(int chunkId, float[] vec) {}
    default float[] getChunkVector(int chunkId) { return new float[0]; }
    default Map<Integer, float[]> allChunkVectors() { return Map.of(); }
    default void deleteChunkVector(int chunkId) {}

    // legacy per-memory row postings (Stage 1 API compatibility / capacity benchmark uses its own tables)
    void putPostings(long memoryId, Map<String, Double> weightedTokens);
    void putPostingsBatch(Map<Long, Map<String, Double>> batch);
    void removePostings(long memoryId);
    List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter filter, int limit);
    Map<String, TokenStat> tokenStats(Collection<String> tokens);
    long tokenDf(String token);
    long coldTokenRows();

    // active slot pointer table
    void putSlot(String slotKey, long memoryId, long updatedAt);
    Long getSlot(String slotKey);
    void removeSlot(String slotKey, long memoryId);
    Map<String, Long> allSlots();

    // tombstones and links (merged_into / derived_from)
    void addTombstone(long id, long at, String reason);
    boolean isTombstoned(long id);
    Set<Long> tombstoneIds();
    void putLink(long srcId, long dstId, String relation);
    Long linkTarget(long srcId, String relation);
    String linkRelation(long srcId);
    List<Long> linkSourcesTo(long dstId, String relation);
    void removeLink(long srcId);

    // mention ledger (persisted cooldown)
    void putMention(String key, long lastAt, int count);
    long[] getMention(String key);
    void clearMentions();

    // meta
    String getMeta(String key);
    void putMeta(String key, String value);

    // maintenance / measurement
    void checkpoint();
    void vacuum();
    void eraseAll();
    long storageBytes();
    long checkpointChanges();
}
