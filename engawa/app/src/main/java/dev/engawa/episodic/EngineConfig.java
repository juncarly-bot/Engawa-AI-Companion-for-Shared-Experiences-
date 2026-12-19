package dev.engawa.episodic;

/**
 * Tunable configuration. Stage 1 defaults were fixed on synthetic dev seed 42. Stage 2 adds semantic-search,
 * grounding, session-diversity and compact-index switches. Stage 2 defaults are tuned only on the constructed
 * development split (see research/episodic-memory-stage2/scripts/tune_stage2.py) and frozen before final evaluation.
 */
public final class EngineConfig {
    /** Maximum durable records kept in the in-memory hot tier. */
    public int hotLimit = 768;
    /** Legacy row-posting candidate limit (kept for API compatibility / fallback). */
    public int coldCandidateLimit = 24;
    /** Records per compressed cold chunk. */
    public int chunkSize = 128;
    /** Number of decompressed chunks kept in the LRU cache. */
    public int chunkCacheLimit = 48;
    public int defaultRecallLimit = 10;

    // cold candidate token selection (legacy row postings)
    public double coldMaxDfRatio = 0.02;
    public int coldMaxDfFloor = 24;
    public int coldMaxDfCap = 1200;
    public int coldQueryTokenLimit = 8;

    // Stage 2 compact chunk index + vector candidate retrieval
    public int coldLexChunkLimit = 8;
    public int coldVectorChunkLimit = 6;
    public int coldMaxChunks = 10;

    // recall thresholds (tuned on dev only)
    public double minRecallScore = 0.28;
    public double minSpontaneousScore = 0.32;
    public double minCoverage = 0.34;       // soft penalty threshold
    public double minCoverageGate = 0.22;   // legacy hard coverage gate
    public int minCoverageQueryTokens = 2;
    public double currentCueBoost = 0.22;
    public double recencyHalfLifeDays = 30.0;

    // Stage 2 semantic search switches
    public boolean enableJapaneseNormalization = true;
    public boolean enableStemming = true;
    public boolean enableMorphology = true;
    public boolean enableSynonyms = true;
    public boolean enableVectorSearch = true;
    /** "bm25" | "vector" | "convex" | "rrf" */
    public String fusionMode = "rrf";
    public double vectorWeight = 0.42;      // convex fusion weight for vector (bm25 = 1 - vectorWeight)
    public double rrfK = 20.0;
    public double rrfBm25Weight = 1.0;
    public double rrfVectorWeight = 1.0;
    public double queryStemWeight = 0.85;
    public double queryMorphWeight = 0.75;
    public double queryLooseWeight = 0.55;
    public double querySynWeight = 1.15;

    // Stage 2 reranker / decomposition / diversity
    public boolean enableReranker = true;
    public String rerankerWeightsFile = "";
    public boolean enableQuestionDecomposition = true;
    public boolean enableSessionDiversity = true;
    public int maxPerSessionSingle = 3;
    public int maxPerSessionMulti = 2;
    public int diversitySessionTarget = 8;

    // Stage 2 grounding / answerability
    public boolean enableGrounding = true;
    public boolean enableCoverageGate = false; // replaced by IDF-aware grounding
    public int groundingPool = 32;
    public double groundingMinCoverage = 0.58;   // weighted focus coverage threshold
    public double groundingMinCoverageSpontaneous = 0.32; // noisier screen/audio context queries
    public double groundingMinCoverageMulti = 0.30;      // aggregation/count/comparison questions
    public double groundingMinCoverageAssistant = 0.26;  // questions about prior assistant content
    public double groundingMinSoftCoverage = 0.30;
    public double groundingHardIdfRatio = 1.25;  // term IDF above mean*ratio is a hard anchor (or proper/number)
    public double groundingAmbiguityMargin = 0.12;
    public int groundingLowConfidence = 35;

    // consolidation
    public double mergeJaccard = 0.80;
    public long mergeNearWindowMs = 10 * 60_000L;
    public long mergeExactWindowMs = 24 * 3600_000L;

    // spontaneous recall / topic mention control
    public long mentionCooldownMs = 7L * 86400_000L;
    public long spontaneousGapMs = 45_000L;
    public int maxSpontaneousPerSession = 3;
    public int maxTopicSuggestionsPerSession = 3;

    // feature switches (all true = full engine; used for ablations)
    public boolean enableTiering = true;
    public boolean enableRehydration = true;
    public boolean enableSalient = true;
    public boolean enableCounterConstraint = true;
    public boolean enableScopeGuard = true;
    public boolean enableAbstention = true;
    public boolean enableConsolidation = true;
    public boolean enableSlotSupersede = true;
    public boolean enableMentionControl = true;
    public boolean enableProvenanceBoost = true;

    public Stage2Text.Config textConfig() {
        Stage2Text.Config t = Stage2Text.Config.full();
        t.jpNormalize = enableJapaneseNormalization;
        t.stemming = enableStemming;
        t.morphology = enableMorphology;
        t.synonyms = enableSynonyms;
        return t;
    }

    public EngineConfig copy() {
        EngineConfig c = new EngineConfig();
        c.hotLimit = hotLimit; c.coldCandidateLimit = coldCandidateLimit; c.chunkSize = chunkSize;
        c.chunkCacheLimit = chunkCacheLimit; c.defaultRecallLimit = defaultRecallLimit;
        c.coldMaxDfRatio = coldMaxDfRatio; c.coldMaxDfFloor = coldMaxDfFloor; c.coldMaxDfCap = coldMaxDfCap;
        c.coldQueryTokenLimit = coldQueryTokenLimit;
        c.coldLexChunkLimit = coldLexChunkLimit; c.coldVectorChunkLimit = coldVectorChunkLimit; c.coldMaxChunks = coldMaxChunks;
        c.minRecallScore = minRecallScore; c.minSpontaneousScore = minSpontaneousScore; c.minCoverage = minCoverage;
        c.minCoverageGate = minCoverageGate; c.minCoverageQueryTokens = minCoverageQueryTokens;
        c.currentCueBoost = currentCueBoost; c.recencyHalfLifeDays = recencyHalfLifeDays;
        c.enableJapaneseNormalization = enableJapaneseNormalization; c.enableStemming = enableStemming;
        c.enableMorphology = enableMorphology; c.enableSynonyms = enableSynonyms;
        c.enableVectorSearch = enableVectorSearch; c.fusionMode = fusionMode; c.vectorWeight = vectorWeight;
        c.rrfK = rrfK; c.rrfBm25Weight = rrfBm25Weight; c.rrfVectorWeight = rrfVectorWeight;
        c.queryStemWeight = queryStemWeight; c.queryMorphWeight = queryMorphWeight; c.queryLooseWeight = queryLooseWeight;
        c.querySynWeight = querySynWeight;
        c.enableReranker = enableReranker; c.rerankerWeightsFile = rerankerWeightsFile;
        c.enableQuestionDecomposition = enableQuestionDecomposition; c.enableSessionDiversity = enableSessionDiversity;
        c.maxPerSessionSingle = maxPerSessionSingle; c.maxPerSessionMulti = maxPerSessionMulti;
        c.diversitySessionTarget = diversitySessionTarget;
        c.enableGrounding = enableGrounding; c.enableCoverageGate = enableCoverageGate; c.groundingPool = groundingPool;
        c.groundingMinCoverage = groundingMinCoverage; c.groundingMinSoftCoverage = groundingMinSoftCoverage;
        c.groundingMinCoverageSpontaneous = groundingMinCoverageSpontaneous;
        c.groundingMinCoverageMulti = groundingMinCoverageMulti; c.groundingMinCoverageAssistant = groundingMinCoverageAssistant;
        c.groundingHardIdfRatio = groundingHardIdfRatio; c.groundingAmbiguityMargin = groundingAmbiguityMargin;
        c.groundingLowConfidence = groundingLowConfidence;
        c.mergeJaccard = mergeJaccard; c.mergeNearWindowMs = mergeNearWindowMs; c.mergeExactWindowMs = mergeExactWindowMs;
        c.mentionCooldownMs = mentionCooldownMs; c.spontaneousGapMs = spontaneousGapMs;
        c.maxSpontaneousPerSession = maxSpontaneousPerSession; c.maxTopicSuggestionsPerSession = maxTopicSuggestionsPerSession;
        c.enableTiering = enableTiering; c.enableRehydration = enableRehydration; c.enableSalient = enableSalient;
        c.enableCounterConstraint = enableCounterConstraint; c.enableScopeGuard = enableScopeGuard;
        c.enableAbstention = enableAbstention; c.enableConsolidation = enableConsolidation;
        c.enableSlotSupersede = enableSlotSupersede; c.enableMentionControl = enableMentionControl;
        c.enableProvenanceBoost = enableProvenanceBoost;
        return c;
    }
}
