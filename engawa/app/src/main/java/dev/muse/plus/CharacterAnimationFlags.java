package dev.muse.plus;

/**
 * Phase 2 staged rollout flags for the character animation engine (independent adapter).
 * Default is LEGACY. The new engine is reachable only in debug builds with the master preference enabled,
 * and sub-features are enabled one stage at a time. Turning the master off (or shipping a release build)
 * immediately rolls back to the existing CharacterPack/WebpMascot path; no product renderer or policy is
 * modified by these flags in this branch.
 */
final class CharacterAnimationFlags {
    enum Mode { LEGACY, V2 }

    static final String PREF_V2 = "characterAnimationV2";
    static final String PREF_LAYERED = "characterAnimationLayeredMotion";
    static final String PREF_EMOTION_DYNAMICS = "characterAnimationEmotionDynamics";
    static final String PREF_HUMOR = "characterAnimationHumor";

    private CharacterAnimationFlags() {}

    /** Pure resolver (unit-testable): release builds always fail closed to LEGACY. */
    static Mode resolve(boolean debugBuild, boolean masterPref) {
        return debugBuild && masterPref ? Mode.V2 : Mode.LEGACY;
    }

    static Mode mode(Store store) {
        if (store == null) return Mode.LEGACY;
        boolean master = false;
        try { master = store.prefs.getBoolean(PREF_V2, false); } catch (RuntimeException ignored) {}
        return resolve(BuildConfig.DEBUG, master);
    }

    static boolean layeredMotion(Store store) { return mode(store) == Mode.V2 && flag(store, PREF_LAYERED); }
    static boolean emotionDynamics(Store store) { return mode(store) == Mode.V2 && flag(store, PREF_EMOTION_DYNAMICS); }
    static boolean humor(Store store) { return mode(store) == Mode.V2 && flag(store, PREF_HUMOR); }

    private static boolean flag(Store store, String key) {
        if (store == null) return false;
        try { return store.prefs.getBoolean(key, false); } catch (RuntimeException ignored) { return false; }
    }
}
