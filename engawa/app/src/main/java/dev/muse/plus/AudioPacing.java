package dev.muse.plus;

/**
 * Observation pacing state shared by the legacy and v3 autonomous paths. A salient audio cue marks the next
 * observation as audio-triggered, but the mark must be consumed by exactly one evaluation; otherwise AdaptiveTurbo
 * stays in its 1.2 s burst forever (runtime efficiency research F1).
 */
final class AudioPacing {
    private boolean salientAudio;

    void markSalient(boolean enabled) {
        if (enabled) salientAudio = true;
    }

    boolean trigger(boolean salientRecently, boolean vadSpeech) {
        return salientRecently || salientAudio || vadSpeech;
    }

    boolean salient() {
        return salientAudio;
    }

    void reset() {
        salientAudio = false;
    }
}
