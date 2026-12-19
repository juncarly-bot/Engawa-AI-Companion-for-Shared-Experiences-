package dev.engawa.cognitive.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Configuration for the SQLite graph memory (HippoRAG-style entity-passage graph + PPR + RRF + bi-temporal store).
 * Defaults are chosen on the synthetic dev split only; public LongMemEval is previously viewed and is not used for
 * tuning.
 */
public final class GraphConfig {
    // BM25
    public double bm25K1 = 1.2;
    public double bm25B = 0.75;

    // Personalized PageRank on the passage-entity bipartite graph
    public double pprAlpha = 0.5;
    public int pprMaxIter = 20;
    public double pprTol = 1e-4;

    // retrieval candidate pool + Reciprocal Rank Fusion
    public int candidateLimit = 60;
    public int rrfK = 60;
    public double rrfWBm25 = 1.0;
    public double rrfWDense = 1.0;
    // PPR weight 3.0 selected on the synthetic dev split only (PPR alone was strongest there; weighting PPR keeps
    // lexical/dense channels without letting consensus lexical distractors dominate). Public LME is not used for tuning.
    public double rrfWPpr = 3.0;
    public double rrfWRecency = 0.0; // optional recency prior list (event time descending)
    public long recencyHalfLifeMs = 30L * 86_400_000L;
    public int defaultLimit = 10;

    // indexing limits (0 = unlimited)
    public int maxIndexChars = 0;
    public int maxContentChars = 0;
    public int maxMentionsPerPassage = 32;
    public int hashDim = 128;
    public boolean cooccurrenceEdges = true;
    public int maxCooccurrenceEntities = 8;
    public boolean autoSupersedeBySlot = false;
    public boolean storeEmbeddings = true;
    public boolean quantizeEmbeddings = false; // store vectors as int8 BLOB (per-row symmetric scale) instead of float32

    // SQLite: unsafe-but-fast settings for throw-away benchmark databases
    public boolean fastSqlite = false;

    public GraphConfig copy() {
        GraphConfig c = new GraphConfig();
        c.bm25K1 = bm25K1; c.bm25B = bm25B;
        c.pprAlpha = pprAlpha; c.pprMaxIter = pprMaxIter; c.pprTol = pprTol;
        c.candidateLimit = candidateLimit; c.rrfK = rrfK;
        c.rrfWBm25 = rrfWBm25; c.rrfWDense = rrfWDense; c.rrfWPpr = rrfWPpr; c.rrfWRecency = rrfWRecency;
        c.recencyHalfLifeMs = recencyHalfLifeMs; c.defaultLimit = defaultLimit;
        c.maxIndexChars = maxIndexChars; c.maxContentChars = maxContentChars;
        c.maxMentionsPerPassage = maxMentionsPerPassage; c.hashDim = hashDim;
        c.cooccurrenceEdges = cooccurrenceEdges; c.maxCooccurrenceEntities = maxCooccurrenceEntities;
        c.autoSupersedeBySlot = autoSupersedeBySlot; c.storeEmbeddings = storeEmbeddings; c.quantizeEmbeddings = quantizeEmbeddings;
        c.fastSqlite = fastSqlite;
        return c;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("bm25K1", bm25K1); m.put("bm25B", bm25B);
        m.put("pprAlpha", pprAlpha); m.put("pprMaxIter", pprMaxIter); m.put("pprTol", pprTol);
        m.put("candidateLimit", candidateLimit); m.put("rrfK", rrfK);
        m.put("rrfWBm25", rrfWBm25); m.put("rrfWDense", rrfWDense); m.put("rrfWPpr", rrfWPpr); m.put("rrfWRecency", rrfWRecency);
        m.put("recencyHalfLifeMs", recencyHalfLifeMs);
        m.put("maxIndexChars", maxIndexChars); m.put("maxContentChars", maxContentChars);
        m.put("maxMentionsPerPassage", maxMentionsPerPassage); m.put("hashDim", hashDim);
        m.put("cooccurrenceEdges", cooccurrenceEdges); m.put("autoSupersedeBySlot", autoSupersedeBySlot);
        m.put("storeEmbeddings", storeEmbeddings); m.put("quantizeEmbeddings", quantizeEmbeddings); m.put("fastSqlite", fastSqlite);
        return m;
    }
}
