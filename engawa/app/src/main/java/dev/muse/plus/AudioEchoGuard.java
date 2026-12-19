package dev.muse.plus;

/**
 * Phase 9 item 4: separates playback audio, the user's microphone, Engawa's own voice and ambient sound, and keeps
 * speaker playback from being mistaken for user speech. Stage 5 showed that a 3 s speaker echo tail can suppress every
 * speech reaction while nonverbal reactions should stay; this guard therefore uses an echo tail, playback/mic
 * correlation, a level ratio, route (speaker/headset/Bluetooth/unknown), hysteresis and AEC availability, and always
 * keeps body reactions allowed. Pure Java; when the mic is unavailable it never claims user speech.
 */
final class AudioEchoGuard {
    enum Route { SPEAKER, HEADSET, BLUETOOTH, UNKNOWN }
    enum Source { PLAYBACK, USER_MIC, ENGAWA_VOICE, AMBIENT }

    record Inputs(boolean micAvailable, boolean aecAvailable, Route route, boolean playbackActive,
                  double playbackSpeechProb, double playbackRmsDb, double micSpeechProb, double micRmsDb,
                  boolean engawaSpeaking, double correlation, boolean micOnset) {}

    record Decision(Source source, boolean userSpeaking, boolean allowSpeechOutput, boolean suppressForEcho,
                    boolean keepBodyReaction, double echoProbability, String reason) {
        String describe() {
            return source + " user=" + userSpeaking + " speechOut=" + allowSpeechOutput + " echoSuppress="
                    + suppressForEcho + " body=" + keepBodyReaction
                    + String.format(java.util.Locale.ROOT, " echoP=%.2f ", echoProbability) + reason;
        }
    }

    static final long SPEAKER_TAIL_MS = 3000, HEADSET_TAIL_MS = 250, BLUETOOTH_TAIL_MS = 1200;
    static final double ENTER_MIC = 0.55, EXIT_MIC = 0.32, ECHO_CORRELATION = 0.55, ECHO_LEVEL_MARGIN_DB = -3.0;

    private long echoUntil = Long.MIN_VALUE;
    private long userUntil = Long.MIN_VALUE;
    private boolean userActive;
    private Source lastSource = Source.AMBIENT;

    void reset() { echoUntil = Long.MIN_VALUE; userUntil = Long.MIN_VALUE; userActive = false; lastSource = Source.AMBIENT; }

    Decision observe(long nowMs, Inputs in) {
        if (in == null) return new Decision(Source.AMBIENT, false, true, false, true, 0, "入力なし");
        Route route = in.route() == null ? Route.UNKNOWN : in.route();
        long tail = route == Route.SPEAKER ? SPEAKER_TAIL_MS : route == Route.HEADSET ? HEADSET_TAIL_MS
                : route == Route.BLUETOOTH ? BLUETOOTH_TAIL_MS : 0;
        if (in.playbackActive() && in.playbackSpeechProb() >= 0.35 || in.playbackSpeechProb() >= 0.6)
            echoUntil = Math.max(echoUntil, nowMs + tail);
        if (in.engawaSpeaking()) {
            lastSource = Source.ENGAWA_VOICE;
            return new Decision(Source.ENGAWA_VOICE, false, false, true, true, .85, "Engawa自身の音声");
        }
        if (!in.micAvailable()) {
            // F-001: losing the microphone must clear any stale user-speech hysteresis so it cannot resurrect later.
            userActive = false;
            userUntil = Long.MIN_VALUE;
            Source source = in.playbackActive() || in.playbackSpeechProb() >= .35 ? Source.PLAYBACK : Source.AMBIENT;
            lastSource = source;
            return new Decision(source, false, true, false, true, 0, "マイク未取得（再生音のみ）");
        }
        boolean tailActive = nowMs <= echoUntil;
        double ratioDb = in.micRmsDb() - in.playbackRmsDb();
        boolean levelSuggestsEcho = in.playbackActive() && ratioDb >= ECHO_LEVEL_MARGIN_DB;
        double echoProb = 0;
        if (in.playbackActive() || tailActive) {
            echoProb = Math.max(tailActive ? .45 : 0, Math.max(0, in.correlation()) * .5);
            if (levelSuggestsEcho) echoProb = Math.max(echoProb, .65);
            if (in.micSpeechProb() >= .4 && (tailActive || levelSuggestsEcho)) echoProb = Math.max(echoProb, .85);
            echoProb = Math.min(1, echoProb);
        }
        boolean echoLikely = echoProb >= .55 && (!in.aecAvailable() || in.correlation() >= ECHO_CORRELATION
                || route == Route.SPEAKER);
        // F-001: the 900 ms hold must actually expire even when the microphone probability stays between EXIT and ENTER.
        if (userActive && nowMs > userUntil) userActive = false;
        if (in.micSpeechProb() >= ENTER_MIC && !echoLikely) {
            userActive = true;
            userUntil = nowMs + 900;
        } else if (in.micSpeechProb() <= EXIT_MIC || echoLikely || tailActive && in.micSpeechProb() < .75) {
            userActive = false;
            userUntil = Long.MIN_VALUE;
        }
        boolean userSpeaking = userActive && nowMs <= userUntil && !echoLikely;
        if (userSpeaking) {
            lastSource = Source.USER_MIC;
            return new Decision(Source.USER_MIC, true, false, false, true, echoProb,
                    "マイク発話（ヒステリシス）");
        }
        if (echoLikely || (tailActive && in.playbackSpeechProb() >= .35)) {
            lastSource = Source.PLAYBACK;
            return new Decision(Source.PLAYBACK, false, true, true, true, echoProb,
                    tailActive ? "スピーカー再生音の残響テール" : "再生音との相関・音量比から回り込みと判定");
        }
        if (in.micSpeechProb() >= .25 && route == Route.HEADSET && !in.playbackActive()) {
            userActive = true;
            userUntil = nowMs + 600;
            lastSource = Source.USER_MIC;
            return new Decision(Source.USER_MIC, true, false, false, true, echoProb, "イヤホン経路のマイク発話");
        }
        Source source = in.playbackActive() ? Source.PLAYBACK : Source.AMBIENT;
        lastSource = source;
        return new Decision(source, false, true, false, true, echoProb,
                in.playbackActive() ? "再生音を内容音声として処理" : "環境音（発話として断定しない）");
    }

    Source lastSource() { return lastSource; }
    boolean userActive() { return userActive; }
    long echoUntil() { return echoUntil; }
    static Route routeOf(boolean speaker, boolean headset, boolean bluetooth) {
        return headset ? Route.HEADSET : bluetooth ? Route.BLUETOOTH : speaker ? Route.SPEAKER : Route.UNKNOWN;
    }
}
