package dev.muse.plus;

/**
 * One cheap, device-side observation. {@code observed} is true only for directly measured signals
 * (pixel hash distance, text difference, an utterance start). Classifications such as music, laughter
 * or the meaning of an outcome word are inferences and carry their own confidence.
 */
record SceneEvent(long at, Kind kind, String detail, int importance, int confidence, boolean observed, String key) {
    SceneEvent(long at, Kind kind, String detail, int importance, int confidence, boolean observed) {
        this(at, kind, detail, importance, confidence, observed, "");
    }

    enum Kind {
        APP_ENTER, SCENE_CHANGE, TEXT_CHANGE, NUMBER_CHANGE, OUTCOME, DENSE_TEXT, LONG_DWELL, STATIC,
        AUDIO_ONSET, AUDIO_SPIKE, AUDIO_SILENCE, MEDIA_DIALOGUE, MUSIC, AUDIO_EVENT,
        USER_SPEECH, USER_CHAT, SENSOR
    }

    SceneEvent {
        detail = detail == null ? "" : detail.substring(0, Math.min(detail.length(), 80));
        importance = Math.max(0, Math.min(100, importance));
        confidence = Math.max(0, Math.min(100, confidence));
        key = key == null ? "" : key;
    }

    boolean audio() {
        return switch (kind) {
            case AUDIO_ONSET, AUDIO_SPIKE, AUDIO_SILENCE, MEDIA_DIALOGUE, MUSIC, AUDIO_EVENT -> true;
            default -> false;
        };
    }

    boolean visual() {
        return switch (kind) {
            case APP_ENTER, SCENE_CHANGE, TEXT_CHANGE, NUMBER_CHANGE, OUTCOME, DENSE_TEXT -> true;
            default -> false;
        };
    }

    /**
     * Identity used for novelty. Screen events carry a content key (text or image hash), so returning to
     * an already seen screen is not new whichever event reported it first.
     */
    String fingerprint() { return key.isEmpty() ? kind + ":" + detail : "content:" + key; }

    String describe() {
        return detail + (observed ? "" : "（推測" + confidence + "）");
    }
}
