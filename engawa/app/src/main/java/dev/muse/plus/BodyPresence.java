package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.List;

/**
 * Phase 9 item 6: nonverbal presence in three tiers (low idle life, medium observation, high major reaction) with
 * afterglow, varied idle intervals, anti-repeat memory and only shipped animation ids. Complements BodyReflex.
 * Pure Java; no memory/API/speech side effects.
 */
final class BodyPresence {
    enum Tier { IDLE, OBSERVE, MAJOR }
    /** Explicit win/loss result. The legacy boolean {@link Inputs#outcome()} cannot tell them apart and is never guessed. */
    enum Result { NONE, WIN, LOSS }

    record Inputs(long nowMs, String activity, String emotion, boolean speaking, boolean sleeping, boolean conserving,
                  boolean coViewing, boolean staticScreen, boolean dialogue, boolean tense, boolean userSpeaking,
                  boolean outcome, boolean audioSalient, boolean screenChanged, boolean textChanged, boolean numberChanged) {}

    record Motion(String animation, Tier tier, long holdMs, boolean peek, double intensity, String reason) {
        String describe() { return tier + " " + animation + " hold=" + holdMs + (peek ? " peek" : "") + " " + reason; }
    }

    static final long IDLE_MIN_MS = 7000, IDLE_SPAN_MS = 6000, OBSERVE_GAP_MS = 1800, MAJOR_GAP_MS = 4500;
    static final long SAME_ANIMATION_GAP_MS = 4200, AFTERGLOW_MS = 30000;
    private static final List<String> IDLE = List.of("look_around", "nod", "curious_lean", "head_bob");

    private final ArrayDeque<String> recent = new ArrayDeque<>();
    private long lastAt = Long.MIN_VALUE, lastIdleAt = Long.MIN_VALUE, lastObserveAt = Long.MIN_VALUE;
    private long lastMajorAt = Long.MIN_VALUE, lastInputAt = Long.MIN_VALUE;
    private boolean lastMajorPositive;
    private int idleIndex, totalIdle, totalObserve, totalMajor;
    private Motion lastMotion;

    void reset() {
        recent.clear();
        lastAt = lastIdleAt = lastObserveAt = lastMajorAt = Long.MIN_VALUE;
        lastInputAt = Long.MIN_VALUE;
        lastMajorPositive = false;
        idleIndex = totalIdle = totalObserve = totalMajor = 0;
        lastMotion = null;
    }

    private static String clean(String value) { return value == null ? "" : value; }
    private static boolean reading(String activity) { return "読書".equals(activity) || "勉強".equals(activity); }

    /** Legacy call shape: a boolean outcome cannot distinguish win from loss, so it never plays a victory animation. */
    Motion tick(Inputs in) { return tick(in, Result.NONE); }

    /** Production call shape with an explicit result kind (WIN/LOSS). */
    Motion tick(Inputs in, Result result) {
        if (in == null) return null;
        if (result == null) result = Result.NONE;
        long now = in.nowMs();
        if (now < lastInputAt) reset();
        lastInputAt = now;
        if (in.speaking() || in.userSpeaking() || in.sleeping()) return null;
        String activity = clean(in.activity()), emotion = clean(in.emotion());
        boolean read = reading(activity), quiet = in.dialogue() || in.tense() || in.conserving();
        boolean legacyAmbiguous = in.outcome() && result == Result.NONE;

        // High tier: concrete outcome or a strong feeling. Do not cut through dialogue/tension unless it is the outcome.
        if (!quiet || result != Result.NONE) {
            String major = "";
            double intensity = .85, positive = 0;
            if (result == Result.WIN) {
                // Power-save / conserving suppresses the big victory animation; a small idle movement may remain.
                if (!in.conserving()) {
                    major = read ? "book_react" : "win"; intensity = 1.0; positive = 1;
                }
            } else if (result == Result.LOSS) {
                if (!in.conserving()) {
                    major = read ? "book_sad" : "lose"; intensity = .9;
                }
            } else if (legacyAmbiguous) {
                // Boolean-only callers do not reveal which result occurred: never guess "win" on a possible defeat.
            } else if ("win".equals(emotion) || "happy".equals(emotion)) {
                major = read ? "nod" : (in.audioSalient() ? "victory_comeback" : "win"); intensity = .72; positive = 1;
            } else if ("surprise".equals(emotion) || in.audioSalient()) {
                major = read ? "book_react" : in.audioSalient() ? "startled" : "surprise"; intensity = .78;
            } else if ("moved".equals(emotion) || "sad".equals(emotion)) {
                major = read ? "book_sad" : "moved"; intensity = .7;
            } else if ("angry".equals(emotion) || "frustrated".equals(emotion)) {
                major = "angry_big"; intensity = .75;
            } else if ("scared".equals(emotion) || "worry".equals(emotion) || "tense".equals(emotion)) {
                major = read ? "tense" : "nervous"; intensity = .62;
            }
            boolean allowMajor = result != Result.NONE || !quiet;
            if (!major.isEmpty() && allowMajor && eligible(now, major, MAJOR_GAP_MS) && allowed(major)) {
                record(major);
                lastMajorAt = now;
                lastMajorPositive = positive > 0;
                totalMajor++;
                lastAt = now;
                return lastMotion = new Motion(major, Tier.MAJOR, 1700, false, intensity,
                        result == Result.WIN ? "勝利への大きな反応" : result == Result.LOSS ? "敗北への反応"
                                : "強い感情への反応");
            }
        }
        // Medium tier: observation reactions on new text, numbers, scene changes and acoustic cues.
        if (!quiet) {
            String observe = "";
            double intensity = .55;
            if (in.numberChanged()) { observe = read ? "book_react" : "nod"; intensity = .6; }
            else if (in.textChanged() || in.screenChanged()) {
                observe = read ? "book_react" : in.screenChanged() ? "curious_lean" : "nod";
                intensity = in.screenChanged() ? .68 : .55;
            } else if (in.audioSalient() && !read) { observe = "look_around"; intensity = .58; }
            if (!observe.isEmpty() && eligible(now, observe, OBSERVE_GAP_MS) && allowed(observe)) {
                record(observe);
                lastObserveAt = now;
                totalObserve++;
                lastAt = now;
                return lastMotion = new Motion(observe, Tier.OBSERVE, 1150, "curious_lean".equals(observe),
                        intensity, in.numberChanged() ? "数値の変化を観察" : "画面の変化を観察");
            }
        }

        // Low tier: quiet life between events. Intervals vary so the character never looks like a metronome.
        long idleGap = IDLE_MIN_MS + (idleIndex % 4) * (IDLE_SPAN_MS / 4);
        if (lastIdleAt == Long.MIN_VALUE) lastIdleAt = now - idleGap + 2000;
        if (now - lastIdleAt < idleGap) return null;
        boolean afterglow = lastMajorAt != Long.MIN_VALUE && lastMajorPositive && now - lastMajorAt <= AFTERGLOW_MS;
        String idle;
        if (afterglow) idle = now - lastMajorAt < 6000 ? "nod" : "curious_lean";
        else if (in.staticScreen()) idle = IDLE.get(idleIndex % IDLE.size());
        else if (read) idle = (idleIndex & 1) == 0 ? "nod" : "look_around";
        else idle = IDLE.get((idleIndex + 2) % IDLE.size());
        if (!allowed(idle)) idle = "look_around".equals(idle) ? "nod" : "look_around";
        if (!allowed(idle) || !eligible(now, idle, SAME_ANIMATION_GAP_MS)) return null;
        idleIndex++;
        lastIdleAt = now;
        lastAt = now;
        totalIdle++;
        record(idle);
        return lastMotion = new Motion(idle, Tier.IDLE, 1500, "curious_lean".equals(idle), afterglow ? .45 : .38,
                afterglow ? "余韻の小さな仕草" : "待機中の小さな動き");
    }

    private boolean allowed(String animation) {
        return AutonomyPersona.ALL_ANIMATIONS.contains(animation) && !recent.contains(animation);
    }

    private boolean eligible(long now, String animation, long gap) {
        long base = animation.equals(lastAnimation()) ? Math.max(gap, SAME_ANIMATION_GAP_MS) : gap;
        return lastAt == Long.MIN_VALUE || now - lastAt >= base;
    }

    private String lastAnimation() { return lastMotion == null ? "" : lastMotion.animation(); }

    private void record(String animation) {
        recent.addFirst(animation);
        while (recent.size() > 3) recent.removeLast();
    }

    Motion last() { return lastMotion; }
    int[] counts() { return new int[]{totalIdle, totalObserve, totalMajor}; }
    /**
     * Phase 12 embodied adoption (research patches/evidence.patch, d186021): shared-evidence overload.
     * Existing callers are unchanged; returns null when the same evidence key is already in the gate.
     */
    Motion tick(Inputs in, Result result, BodyEvidenceGate gate, String key) {
        return in == null || gate != null && gate.contains(in.nowMs(), key) ? null : tick(in, result);
    }
    String summary() {
        return "presence idle=" + totalIdle + " observe=" + totalObserve + " major=" + totalMajor
                + " recent=" + recent + (lastMotion == null ? "" : " last=" + lastMotion.describe());
    }
}
