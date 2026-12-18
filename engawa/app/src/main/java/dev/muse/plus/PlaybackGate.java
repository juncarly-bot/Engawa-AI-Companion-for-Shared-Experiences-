package dev.muse.plus;

/**
 * Permission and generation gate for playback analysis (Phase 7 item 9). Pure Java so the rules can be verified
 * without Android: a queued audio item or a delayed callback from the VAD/YAMNet/SenseVoice consumers is delivered
 * only when its capture generation is still current, recording permission is held, the observation consent and
 * audio-context consent are on, the overlay is alive, the app is still the permitted foreground app, and no stop
 * (user stop, app change, screen lock, excluded app) has paused the session. Stopping advances the generation, so
 * everything already in flight (bounded queues, posted callback, worker results) is discarded.
 */
final class PlaybackGate {
    record Inputs(boolean closed, String app, boolean audioContext, boolean overlayActive, boolean overlayAllowed,
                  boolean recordPermission) {}

    static boolean allowed(Inputs in) {
        return in != null && !in.closed() && in.app() != null && !in.app().isEmpty() && in.audioContext()
                && in.overlayActive() && in.overlayAllowed() && in.recordPermission();
    }

    /** Capture generations: start() begins a session, stop() invalidates every item and callback of the old one. */
    static final class Session {
        private int token;

        synchronized int start() { return ++token; }
        synchronized void stop() { token++; }
        synchronized int token() { return token; }
        synchronized boolean current(int candidate) { return candidate == token; }

        /** A delivery (queue drain, worker callback) is valid only while the generation matches and the gate is open. */
        synchronized boolean valid(int candidate, Inputs in) { return candidate == token && allowed(in); }
    }

    private PlaybackGate() {}
}
