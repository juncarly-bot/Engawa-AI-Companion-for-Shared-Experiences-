package dev.muse.plus;

import java.util.Arrays;

/**
 * Silero VAD v5 speech gate for mono 16 kHz PCM (research Phase 3: threshold 0.45).
 *
 * Pure Java on purpose: the ONNX model is reached through {@link Provider}, so windowing (512 samples), speech
 * thresholds, turn-gap detection and the fallback when the model is missing or fails can be unit-tested on the JVM.
 * Research result (reports/AUDIO_BENCHMARK.csv): under +3 dB BGM the energy gate's speaker-turn gap falls to 0.20,
 * while Silero VAD keeps 1.00 and cuts non-speech ASR hallucination from 46.7% to 6.7%.
 *
 * When the model cannot run, {@link #accept} returns {@link State#unavailable()} once and never throws; the caller then
 * keeps the existing SoundWindow (-49 dB) energy gate (transparent fallback, no ASR outage).
 */
final class SileroVadGate {
    static final int RATE = 16000, WINDOW = 512, WINDOW_MS = WINDOW * 1000 / RATE;
    static final float THRESHOLD = 0.45f;
    static final int MIN_SPEECH_MS = 250, MIN_SILENCE_MS = 500, TURN_GAP_MS = 350;

    /** Speech probability of one 512-sample mono 16 kHz window (0..1). */
    interface Provider {
        float probability(float[] window);
        void close();
    }

    record State(boolean available, boolean speech, boolean onset, boolean offset, boolean turnGap,
                 boolean gapArmed, float probability, int speechMs, int silenceMs) {
        static State unavailable() { return new State(false, false, false, false, false, false, 0f, 0, 0); }
        /** The model was skipped on digital silence by VadSilenceGate: treated as available silence. */
        static State quiet() { return new State(true, false, false, false, false, false, 0f, 0, 0); }
        /** Speech active for phrase segmentation (short pauses below minSilence are bridged). */
        boolean active() { return available && speech; }
        /** A speaker turn gap happened within the last closed phrase (persists until speech resumes). */
        boolean speakerGap() { return gapArmed || turnGap; }
    }

    private final Provider provider;
    private final float[] window = new float[WINDOW];
    private final float[] work = new float[WINDOW];
    private int filled, pendingSpeechMs, speechMs, silenceMs;
    private boolean speech, spoke, gapArmed, failed;
    private float probability, peak;

    SileroVadGate(Provider provider) { this.provider = provider; }

    /** Null-safe: a missing provider behaves exactly like a model that failed to load. */
    static SileroVadGate of(Provider provider) { return new SileroVadGate(provider); }

    boolean available() { return provider != null && !failed; }
    float probability() { return probability; }
    boolean speech() { return speech; }
    boolean turnGap() { return gapArmed; }

    synchronized State accept(short[] pcm) {
        if (!available()) return State.unavailable();
        boolean onset = false, offset = false, turnGap = false;
        int start = 0;
        while (start < pcm.length) {
            int take = Math.min(WINDOW - filled, pcm.length - start);
            for (int i = 0; i < take; i++) window[filled + i] = pcm[start + i] / 32768f;
            filled += take;
            start += take;
            if (filled < WINDOW) break;
            filled = 0;
            float p;
            try {
                p = provider.probability(window);
            } catch (RuntimeException | LinkageError | OutOfMemoryError unavailable) {
                failed = true;
                clearState();
                return State.unavailable();
            }
            if (!Float.isFinite(p)) p = 0f;
            probability = Math.max(0f, Math.min(1f, p));
            peak = Math.max(peak, probability);
            boolean voiced = probability >= THRESHOLD;
            if (voiced) {
                if (speech) {
                    speechMs += WINDOW_MS;
                    silenceMs = 0;
                } else {
                    pendingSpeechMs += WINDOW_MS;
                    if (pendingSpeechMs >= MIN_SPEECH_MS) {
                        speech = true;
                        onset = true;
                        spoke = true;
                        gapArmed = false;
                        speechMs = pendingSpeechMs;
                        silenceMs = 0;
                        pendingSpeechMs = 0;
                    }
                }
            } else {
                pendingSpeechMs = 0;
                if (speech) {
                    silenceMs += WINDOW_MS;
                    if (silenceMs >= MIN_SILENCE_MS) {
                        speech = false;
                        offset = true;
                        speechMs = 0;
                        gapArmed = spoke;
                        // Keep counting silence from 0 once the phrase is closed so the turn gap is measured
                        // after the offset, not after the first quiet window.
                        silenceMs = 0;
                        spoke = false;
                    }
                } else if (gapArmed) {
                    silenceMs += WINDOW_MS;
                    if (silenceMs >= TURN_GAP_MS) {
                        turnGap = true;
                        gapArmed = false;
                    }
                }
            }
        }
        return new State(true, speech, onset, offset, turnGap, gapArmed, probability, speechMs, silenceMs);
    }

    /** Forgets the current utterance (new app or new permission): the loaded model stays usable. */
    synchronized void reset() { clearState(); }

    private void clearState() {
        Arrays.fill(window, 0f);
        filled = pendingSpeechMs = speechMs = silenceMs = 0;
        speech = spoke = gapArmed = false;
        probability = peak = 0f;
    }

    /** Releases the native VAD handle. Safe to call more than once. */
    synchronized void close() {
        if (provider == null) return;
        try { provider.close(); } catch (RuntimeException ignored) { /* best effort */ }
        failed = true;
        clearState();
    }
}
