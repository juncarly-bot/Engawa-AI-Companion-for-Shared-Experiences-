package dev.engawa.episodic;

import java.util.LinkedHashMap;
import java.util.Map;

/** Operational counters and resource estimates. Heap/RSS values are measurements when sampled by bench utilities. */
public final class EngineStats {
    public int hot;
    public int cold;
    public int tombstones;
    public int slots;
    public int coldChunks;
    public long coldChunkBlobBytes;
    public long coldChunkRawBytes;
    public long coldPostingRows;
    public long coldPostingTokens;
    public long coldPostingBytes;
    public long coldVectorBytes;
    public int chunkVectors;
    public long storeBytes;
    public Map<String, Integer> hotByLayer = new LinkedHashMap<>();
    public Map<String, Integer> coldByLayer = new LinkedHashMap<>();
    public long searches;
    public long spontaneousCalls;
    public long topicCalls;
    public long abstentions;
    public long groundingAbstentions;
    public long merges;
    public long confirmations;
    public long supersedes;
    public long conflictRejections;
    public long corrections;
    public long deletes;
    public long cascadedDeletes;
    public long coldRehydrations;
    public long chunkCacheHits;
    public long chunkCacheMisses;
    public long vectorChunksSelected;
    public long lexicalChunksSelected;
    public long lastSearchNanos;
    public long maxSearchNanos;
    public double coldTokenMs;
    public double coldSqlMs;
    public double coldHydrateMs;
    public double hotPoolMs;
    public double scoreMs;
    public double groundingMs;
    public long coldLookups;
    public long heapUsedBytes;
    public long rssKb;

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hot", hot); m.put("cold", cold); m.put("tombstones", tombstones); m.put("slots", slots);
        m.put("cold_chunks", coldChunks); m.put("cold_chunk_blob_bytes", coldChunkBlobBytes);
        m.put("cold_chunk_raw_bytes", coldChunkRawBytes); m.put("cold_posting_rows", coldPostingRows);
        m.put("cold_posting_pairs", coldPostingRows); m.put("cold_posting_tokens", coldPostingTokens);
        m.put("cold_posting_bytes", coldPostingBytes); m.put("cold_vector_bytes", coldVectorBytes);
        m.put("chunk_vectors", chunkVectors);
        m.put("store_bytes", storeBytes); m.put("hot_by_layer", hotByLayer); m.put("cold_by_layer", coldByLayer);
        m.put("searches", searches); m.put("spontaneous_calls", spontaneousCalls); m.put("topic_calls", topicCalls);
        m.put("abstentions", abstentions); m.put("grounding_abstentions", groundingAbstentions);
        m.put("merges", merges); m.put("confirmations", confirmations);
        m.put("supersedes", supersedes); m.put("conflict_rejections", conflictRejections);
        m.put("corrections", corrections); m.put("deletes", deletes); m.put("cascaded_deletes", cascadedDeletes);
        m.put("cold_rehydrations", coldRehydrations); m.put("chunk_cache_hits", chunkCacheHits);
        m.put("chunk_cache_misses", chunkCacheMisses);
        m.put("vector_chunks_selected", vectorChunksSelected); m.put("lexical_chunks_selected", lexicalChunksSelected);
        m.put("last_search_ms", RecallHit.round(lastSearchNanos / 1e6, 4));
        m.put("max_search_ms", RecallHit.round(maxSearchNanos / 1e6, 4));
        m.put("cold_token_ms", RecallHit.round(coldTokenMs, 2)); m.put("cold_sql_ms", RecallHit.round(coldSqlMs, 2));
        m.put("cold_hydrate_ms", RecallHit.round(coldHydrateMs, 2)); m.put("hot_pool_ms", RecallHit.round(hotPoolMs, 2));
        m.put("score_ms", RecallHit.round(scoreMs, 2)); m.put("grounding_ms", RecallHit.round(groundingMs, 2));
        m.put("cold_lookups", coldLookups);
        m.put("heap_used_bytes", heapUsedBytes); m.put("rss_kb", rssKb);
        return m;
    }
}
