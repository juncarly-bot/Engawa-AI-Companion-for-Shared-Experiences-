package dev.engawa.cognitive.memory;

/** Frozen configuration for the Stage 3 long-term memory engine. Defaults are validated on dev suites only. */
public final class Stage3Config {
    // storage / capacity
    public int hotLimit = 800;
    public int chunkSize = 64;
    public int chunkCacheLimit = 48;
    public int defaultRecallLimit = 10;
    public int coldCandidateLimit = 48;
    public int verificationPool = 16;
    public double coldMaxDfRatio = 0.20;
    public int coldMaxDfFloor = 32;

    // retrieval routing: "s2" | "p9" | "hybrid" | "dynamic" | "char"
    public String routingMode = "s2";
    public double hybridP9Weight = 0.4;   // used by hybrid
    public double hybridS2Weight = 0.6;   // used by hybrid
    public boolean enableStemming = true;
    public boolean enableMorphology = true;
    public boolean enableSynonyms = true;
    public boolean enableJapaneseNormalization = true;
    public boolean enableDateTokens = true;
    public boolean enableSalient = true;
    public boolean enableSessionAggregation = true;
    public double sessionBoost = 0.30;
    public double salienceWeight = 0.35;
    public double recencyWeight = 0.12;
    public double recencyHalfLifeDays = 30.0;
    public double userBoost = 0.08;
    public double importanceWeight = 0.15;
    public double confidenceWeight = 0.10;
    public double bm25NormWeight = 0.5;
    public double bm25K1 = 1.2;
    public double bm25B = 0.75;

    // query understanding / constraints
    public boolean enableQuestionDecomposition = false;
    public boolean enableTemporalConstraints = true;
    public boolean enableNumericConstraints = true;
    public boolean enableStateConstraints = true;
    public boolean enablePersonScope = true;
    public boolean enableSessionDiversity = false;
    public int maxPerSessionSingle = 0;

    // evidence verification and abstention (separate from candidate extraction)
    public boolean enableVerification = true;
    public boolean enableAbstention = true;
    public double minAnswerScore = 0.0;
    public double abstainFocusCovTop10 = 0.44;
    public double abstainFocusCovTop1 = 0.10;
    public double abstainOovIdf = 0.58;
    public double abstainMissingRareCount = 99.0;
    public double abstainAnswerTypeCov = 0.0;
    public double abstainSentenceCov = 0.22;
    public boolean requireAnswerType = false;
    public boolean enableProperAbstention = false;
    public boolean enablePhraseAbstention = false;
    public double abstainMinTopScore = 0.0001;

    public Stage3Config copy() {
        Stage3Config c = new Stage3Config();
        c.hotLimit = hotLimit; c.chunkSize = chunkSize; c.chunkCacheLimit = chunkCacheLimit;
        c.defaultRecallLimit = defaultRecallLimit; c.coldCandidateLimit = coldCandidateLimit;
        c.verificationPool = verificationPool; c.coldMaxDfRatio = coldMaxDfRatio; c.coldMaxDfFloor = coldMaxDfFloor;
        c.routingMode = routingMode; c.hybridP9Weight = hybridP9Weight; c.hybridS2Weight = hybridS2Weight;
        c.enableStemming = enableStemming; c.enableMorphology = enableMorphology; c.enableSynonyms = enableSynonyms;
        c.enableJapaneseNormalization = enableJapaneseNormalization; c.enableDateTokens = enableDateTokens;
        c.enableSalient = enableSalient; c.enableSessionAggregation = enableSessionAggregation; c.sessionBoost = sessionBoost;
        c.salienceWeight = salienceWeight; c.recencyWeight = recencyWeight; c.recencyHalfLifeDays = recencyHalfLifeDays;
        c.userBoost = userBoost; c.importanceWeight = importanceWeight; c.confidenceWeight = confidenceWeight;
        c.bm25NormWeight = bm25NormWeight; c.bm25K1 = bm25K1; c.bm25B = bm25B;
        c.enableQuestionDecomposition = enableQuestionDecomposition; c.enableTemporalConstraints = enableTemporalConstraints;
        c.enableNumericConstraints = enableNumericConstraints; c.enableStateConstraints = enableStateConstraints;
        c.enablePersonScope = enablePersonScope; c.enableSessionDiversity = enableSessionDiversity;
        c.maxPerSessionSingle = maxPerSessionSingle;
        c.enableVerification = enableVerification; c.enableAbstention = enableAbstention; c.minAnswerScore = minAnswerScore;
        c.abstainFocusCovTop10 = abstainFocusCovTop10; c.abstainFocusCovTop1 = abstainFocusCovTop1;
        c.abstainOovIdf = abstainOovIdf; c.abstainMissingRareCount = abstainMissingRareCount;
        c.abstainAnswerTypeCov = abstainAnswerTypeCov; c.abstainSentenceCov = abstainSentenceCov;
        c.requireAnswerType = requireAnswerType; c.enableProperAbstention = enableProperAbstention;
        c.enablePhraseAbstention = enablePhraseAbstention; c.abstainMinTopScore = abstainMinTopScore;
        return c;
    }

    public java.util.Map<String, Object> toJson() {
        java.util.LinkedHashMap<String, Object> m = new java.util.LinkedHashMap<>();
        m.put("hotLimit", hotLimit); m.put("chunkSize", chunkSize); m.put("coldCandidateLimit", coldCandidateLimit);
        m.put("routingMode", routingMode); m.put("enableStemming", enableStemming); m.put("enableMorphology", enableMorphology);
        m.put("enableSynonyms", enableSynonyms); m.put("enableDateTokens", enableDateTokens);
        m.put("enableSalient", enableSalient); m.put("enableSessionAggregation", enableSessionAggregation);
        m.put("sessionBoost", sessionBoost); m.put("salienceWeight", salienceWeight);
        m.put("recencyWeight", recencyWeight); m.put("userBoost", userBoost);
        m.put("enableQuestionDecomposition", enableQuestionDecomposition);
        m.put("enableTemporalConstraints", enableTemporalConstraints); m.put("enableNumericConstraints", enableNumericConstraints);
        m.put("enableStateConstraints", enableStateConstraints); m.put("enablePersonScope", enablePersonScope);
        m.put("enableVerification", enableVerification); m.put("enableAbstention", enableAbstention);
        m.put("abstainFocusCovTop10", abstainFocusCovTop10); m.put("abstainFocusCovTop1", abstainFocusCovTop1);
        m.put("abstainOovIdf", abstainOovIdf); m.put("abstainMissingRareCount", abstainMissingRareCount);
        m.put("abstainAnswerTypeCov", abstainAnswerTypeCov); m.put("abstainSentenceCov", abstainSentenceCov);
        m.put("requireAnswerType", requireAnswerType); m.put("enableProperAbstention", enableProperAbstention);
        m.put("enablePhraseAbstention", enablePhraseAbstention);
        return m;
    }
}
