package dev.muse.plus;

/**
 * Immutable numeric-only Stage 8 perception snapshot consumed by the spontaneous-speech gate
 * feature mapper (Phase 14, STAGE8_ANDROID_INTEGRATION_SPEC.md §6.2).
 *
 * <p>All scores are finite and clamped to [0,1]. When {@code audioAvailable < 0.5}, both
 * {@code audioCueConf} and {@code mediaDialogue} are forced to 0 (Gated Fusion fail-closed rule).
 * Unknown/null source labels are normalised to "none". No raw screen text, ASR text, image or audio
 * is retained in this record.</p>
 */
record Stage8GateSignals(
        float visualEventScore,
        float sceneTransition,
        float audioCueConf,
        float audioAvailable,
        float mediaDialogue,
        String visualSource,
        String sceneSource,
        String audioSource,
        long capturedAtMs,
        long sampledAtMs,
        boolean degraded
) {
    static final String SRC_NONE = "none";
    static final String SRC_VISUAL_CNN = "s8_cnn_fp32";
    static final String SRC_SCENE_HGB8 = "s8_hgb8";
    static final String SRC_SCENE_LEGACY = "legacy_screen_change";
    static final String SRC_AUDIO_YAMNET = "yamnet_v1";

    Stage8GateSignals {
        visualEventScore = clamp01(visualEventScore);
        sceneTransition = clamp01(sceneTransition);
        float avail = clamp01(audioAvailable) >= 0.5f ? 1f : 0f;
        audioAvailable = avail;
        if (avail < 0.5f) {
            audioCueConf = 0f;
            mediaDialogue = 0f;
        } else {
            audioCueConf = clamp01(audioCueConf);
            mediaDialogue = clamp01(mediaDialogue);
        }
        visualSource = oneOf(visualSource, SRC_VISUAL_CNN);
        sceneSource = oneOf(sceneSource, SRC_SCENE_HGB8, SRC_SCENE_LEGACY);
        audioSource = oneOf(audioSource, SRC_AUDIO_YAMNET);
        capturedAtMs = Math.max(0L, capturedAtMs);
        sampledAtMs = Math.max(0L, sampledAtMs);
    }

    static Stage8GateSignals empty(long nowMs) {
        return new Stage8GateSignals(0f, 0f, 0f, 0f, 0f,
                SRC_NONE, SRC_NONE, SRC_NONE, nowMs, nowMs, true);
    }

    private static float clamp01(float v) {
        return Float.isFinite(v) ? Math.max(0f, Math.min(1f, v)) : 0f;
    }

    private static String oneOf(String raw, String... allowed) {
        if (raw == null) return SRC_NONE;
        String s = raw.trim();
        for (String a : allowed) if (a.equals(s)) return s;
        return SRC_NONE;
    }
}
