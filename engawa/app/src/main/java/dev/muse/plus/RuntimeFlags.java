package dev.muse.plus;

/**
 * Individually disableable feature flags for the Phase 6 runtime optimizations (SharedPreferences keys, all read on
 * the device; defaults match the staged rollout described in RUNTIME_OPTIMIZATION_REPORT.md).
 */
final class RuntimeFlags {
    static final String A11Y_COALESCING = "optA11yCoalescing";
    static final String LEAD_EDGE_DEBOUNCE = "optLeadEdgeDebounce";
    static final String TURBO_PREVIEW = "optTurboPreview";
    static final String RENDER_CADENCE = "optRenderCadence";
    static final String NOTIFY_DEDUPE = "optNotificationDedupe";
    static final String THERMAL_BUDGET = "optThermalBudget";
    static final String OCR_REUSE = "optOcrReuse";
    static final String SCREEN_BUFFER_REUSE = "optScreenBufferReuse";
    static final String AUDIO_BLOCK_POOL = "optAudioBlockPool";
    static final String VAD_SILENCE_GATE = "optVadSilenceGate";
    static final String AUDIO_RETENTION = "optAudioRetention";
    static final String POLL_KICK = "optPollKick";
    static final String PLAYBACK_SAFE_CACHE = "optPlaybackSafeCache";
    static final String SCREEN_ON_IMMEDIATE = "optScreenOnImmediate";

    private RuntimeFlags() {}

    static boolean on(Store store, String key, boolean fallback) {
        if (store == null) return fallback;
        return store.prefs.getBoolean(key, fallback);
    }

    static boolean defaultOn(Store store, String key) { return on(store, key, true); }
    static boolean defaultOff(Store store, String key) { return on(store, key, false); }
}
