package dev.muse.plus;

/** Phase 13 opt-in feature gates. All new cognitive models are shadow/opt-in only until real-data validation. */
final class CognitiveCompanionFlags {
    static final String MASTER = "cognitiveCompanion";
    static final String TRUTH = "cognitiveTruth";
    static final String NARRATIVE = "cognitiveNarrative";
    static final String APPRAISAL = "cognitiveAppraisal";
    static final String KNOWLEDGE = "cognitiveKnowledge";
    static final String REVERSIBLE = "cognitiveReversibleAdaptation";

    private CognitiveCompanionFlags() {}

    static boolean enabled(Store store) {
        return store != null && store.prefs.getBoolean(MASTER, false);
    }

    static boolean flag(Store store, String key) {
        return enabled(store) && store.prefs.getBoolean(key, true);
    }

    static void setEnabled(Store store, boolean on) {
        if (store != null) store.prefs.edit().putBoolean(MASTER, on).apply();
    }
}
