package dev.engawa.episodic;

/** Tunable configuration. Defaults were fixed on the synthetic dev seed (42) and then frozen for held-out seeds. */
public final class EngineConfig {
    /** Maximum durable records kept in the in-memory hot tier. */
    public int hotLimit = 768;
    /** Number of cold candidates rehydrated from SQLite gzip chunks per query. */
    public int coldCandidateLimit = 24;
    /** Records per compressed cold chunk. */
    public int chunkSize = 128;
    /** Number of decompressed chunks kept in the LRU cache. */
    public int chunkCacheLimit = 48;
    public int defaultRecallLimit = 10;

    // cold candidate token selection
    public double coldMaxDfRatio = 0.02;
    public int coldMaxDfFloor = 24;
    public int coldMaxDfCap = 1200;
    public int coldQueryTokenLimit = 8;

    // recall thresholds (tuned on synthetic dev seed only)
    public double minRecallScore = 0.28;
    public double minSpontaneousScore = 0.32;
    public double minCoverage = 0.34;       // soft penalty threshold
    public double minCoverageGate = 0.22;   // hard coverage gate for queries with >= 4 content tokens
    public int minCoverageQueryTokens = 2;
    public double currentCueBoost = 0.22;
    public double recencyHalfLifeDays = 30.0;

    // consolidation
    public double mergeJaccard = 0.80;
    public long mergeNearWindowMs = 10 * 60_000L;
    public long mergeExactWindowMs = 24 * 3600_000L;

    // spontaneous recall / topic mention control
    public long mentionCooldownMs = 7L * 86400_000L;
    public long spontaneousGapMs = 45_000L;
    public int maxSpontaneousPerSession = 3;
    public int maxTopicSuggestionsPerSession = 3;

    // feature switches (used for ablations; all true = full engine)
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

    public EngineConfig copy() {
        EngineConfig c = new EngineConfig();
        c.hotLimit = hotLimit; c.coldCandidateLimit = coldCandidateLimit; c.chunkSize = chunkSize;
        c.chunkCacheLimit = chunkCacheLimit; c.defaultRecallLimit = defaultRecallLimit;
        c.coldMaxDfRatio = coldMaxDfRatio; c.coldMaxDfFloor = coldMaxDfFloor; c.coldMaxDfCap = coldMaxDfCap;
        c.coldQueryTokenLimit = coldQueryTokenLimit; c.minRecallScore = minRecallScore;
        c.minSpontaneousScore = minSpontaneousScore; c.minCoverage = minCoverage; c.minCoverageGate = minCoverageGate;
        c.minCoverageQueryTokens = minCoverageQueryTokens; c.currentCueBoost = currentCueBoost;
        c.recencyHalfLifeDays = recencyHalfLifeDays; c.mergeJaccard = mergeJaccard;
        c.mergeNearWindowMs = mergeNearWindowMs; c.mergeExactWindowMs = mergeExactWindowMs;
        c.mentionCooldownMs = mentionCooldownMs; c.spontaneousGapMs = spontaneousGapMs;
        c.maxSpontaneousPerSession = maxSpontaneousPerSession; c.maxTopicSuggestionsPerSession = maxTopicSuggestionsPerSession;
        c.enableTiering = enableTiering; c.enableRehydration = enableRehydration;
        c.enableSalient = enableSalient; c.enableCounterConstraint = enableCounterConstraint;
        c.enableScopeGuard = enableScopeGuard; c.enableAbstention = enableAbstention;
        c.enableConsolidation = enableConsolidation; c.enableSlotSupersede = enableSlotSupersede;
        c.enableMentionControl = enableMentionControl; c.enableProvenanceBoost = enableProvenanceBoost;
        return c;
    }
}
