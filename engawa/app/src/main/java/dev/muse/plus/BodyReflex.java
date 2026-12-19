package dev.muse.plus;

/**
 * Phase 8 item 3: fast, pre-semantic body reactions. This is the quick reflex layer that reacts to recognised screen
 * changes, acoustic categories, speech onset and the current emotion BEFORE the v3 engine has understood the scene.
 * Meaning-understood responses stay in AutonomyActions / MascotTrack.perform; a fast reflex never speaks, writes
 * memory or calls the model. Reading and study keep the reaction small; dialogue/tense moments avoid big gestures.
 * Pure Java, deterministic, cooldown-guarded; outputs are shipped animation ids ({@link AutonomyPersona#ALL_ANIMATIONS}).
 */
final class BodyReflex {
    record Inputs(String activity, String cue, String acousticCategory, boolean sceneChanged, boolean numberChanged,
                  boolean speechOnset, String emotion, double salience, boolean dialogue, boolean tense,
                  boolean conserving, boolean sleeping) {}

    record Reaction(String animation, String motionEvent, boolean reflex, long holdMs, boolean peek, String reason) {}

    static final long DIFFERENT_GAP_MS = 450, SAME_GAP_MS = 1500, PEEK_GAP_MS = 2500;

    private long lastAt = Long.MIN_VALUE, lastPeek = Long.MIN_VALUE;
    private String lastAnimation = "";
    /** E2E-009: remember the last outcome cue so an unchanged static result screen does not re-fire win/lose. */
    private String lastOutcomeCue = "";

    void reset() { lastAt = Long.MIN_VALUE; lastPeek = Long.MIN_VALUE; lastAnimation = ""; lastOutcomeCue = ""; }

    private static String clean(String value) { return value == null ? "" : value; }
    private static boolean reading(String activity) { return "読書".equals(activity) || "勉強".equals(activity); }

    Reaction choose(long now, Inputs in) {
        if (in == null || in.conserving() || in.sleeping()) return null;
        String activity = clean(in.activity()), cue = clean(in.cue()), acoustic = clean(in.acousticCategory());
        String emotion = clean(in.emotion());
        boolean read = reading(activity), quiet = in.dialogue() || in.tense();
        String animation = "", motion = "", reason = "";
        long hold = 1200;
        boolean peek = false;
        boolean outcomeCue = "win".equals(cue) || "victory".equals(cue) || "loss".equals(cue) || "defeat".equals(cue);
        if (outcomeCue) {
            boolean fresh = !cue.equals(lastOutcomeCue) || in.sceneChanged() || in.numberChanged();
            // Do not consume the edge until the reaction is actually accepted below (cooldown rejections may retry).
            if (!fresh) return null;
        } else {
            lastOutcomeCue = "";
        }

        // 1. Outcome on the screen: visible before any semantic interpretation.
        if ("win".equals(cue) || "victory".equals(cue)) {
            animation = read ? "nod" : "win";
            motion = read ? "nod" : "win";
            reason = "画面の勝利表示への即時反応";
            hold = 1700;
        } else if ("loss".equals(cue) || "defeat".equals(cue)) {
            animation = read ? "book_sad" : "lose";
            motion = read ? "sad" : "loss";
            reason = "画面の敗北表示への即時反応";
            hold = 1700;
        } else if (!acoustic.isEmpty()) {
            // 2. Acoustic recognition (YAMNet / sound window categories).
            switch (acoustic) {
                case "歓声", "拍手" -> {
                    animation = read ? "book_react" : "nod";
                    motion = read ? "interesting" : "nod";
                    reason = "歓声・拍手への即時反応";
                }
                case "笑い声" -> {
                    animation = read ? "book_react" : quiet ? "nod" : "laugh_shoulder";
                    motion = read || quiet ? "interesting" : "funny";
                    reason = "笑い声への即時反応";
                }
                case "泣き声" -> {
                    animation = read ? "book_sad" : in.salience() >= .6 ? "moved" : "emotional_silence";
                    motion = "moved";
                    reason = "泣き声への即時反応";
                    hold = 1500;
                }
                case "爆発音", "警報音" -> {
                    animation = read || quiet ? "tense" : in.salience() >= .7 ? "startled" : "surprise";
                    motion = "surprise";
                    reason = "突発音への即時反応";
                    hold = 1400;
                }
                case "音楽", "楽器" -> {
                    animation = "音楽".equals(activity) || in.salience() >= .55 ? "head_bob" : "music";
                    motion = "music";
                    reason = "音楽への即時反応";
                }
                case "会話" -> {
                    animation = "nod";
                    motion = "nod";
                    reason = "会話音声への即時反応";
                    hold = 1000;
                }
                default -> { animation = ""; }
            }
        }
        // 3. Screen change / number change: lean in quickly without waiting for the engine.
        if (animation.isEmpty() && (in.sceneChanged() || in.numberChanged())) {
            animation = in.numberChanged() ? "nod" : read ? "book_react" : "curious_lean";
            motion = in.numberChanged() ? "nod" : "interesting";
            reason = in.numberChanged() ? "得点・数値変化への即時反応" : "画面転換への覗き込み";
            peek = !in.numberChanged() && !read;
            hold = 1200;
        }
        // 4. Speech onset: a small listening nod.
        if (animation.isEmpty() && in.speechOnset()) {
            animation = "nod";
            motion = "nod";
            reason = "発話開始への小さな相づち";
            hold = 900;
        }
        // 5. Current emotion state (already on the device; never a new inference).
        if (animation.isEmpty() && !emotion.isEmpty()) {
            animation = switch (emotion) {
                case "happy", "joy", "win", "funny", "laugh" -> read || quiet ? "nod" : "laugh_shoulder";
                case "surprise" -> quiet ? "curious_lean" : "surprise";
                case "sad", "moved", "tear" -> read ? "book_sad" : "emotional_silence";
                case "angry", "head_shake" -> "head_shake";
                case "scared" -> "scared_watch";
                case "frustrated", "pout" -> "frustrated";
                case "worry", "tense" -> "nervous";
                case "curious", "interesting", "think" -> read ? "book_react" : "curious_lean";
                case "shy" -> "pet_shy";
                case "music" -> "head_bob";
                default -> "";
            };
            if (!animation.isEmpty()) {
                motion = AutonomyBridge.gestureCue(animation);
                reason = "感情状態（" + emotion + "）への即時反応";
            }
        }
        if (animation.isEmpty() || !AutonomyPersona.ALL_ANIMATIONS.contains(animation)) return null;
        long gap = animation.equals(lastAnimation) ? SAME_GAP_MS : DIFFERENT_GAP_MS;
        if (lastAt != Long.MIN_VALUE && now - lastAt < gap) return null;
        if (peek) {
            if (lastPeek != Long.MIN_VALUE && now - lastPeek < PEEK_GAP_MS) peek = false;
            else lastPeek = now;
        }
        lastAt = now;
        lastAnimation = animation;
        if (outcomeCue) lastOutcomeCue = cue;
        return new Reaction(animation, motion, true, hold, peek, reason);
    }

    /**
     * Phase 12 embodied adoption (research patches/evidence.patch, d186021): shared-evidence overload.
     * Existing callers are unchanged; returns null when the same evidence key is already in the gate.
     */
    Reaction choose(long now, Inputs in, BodyEvidenceGate gate, String key) {
        return gate != null && gate.contains(now, key) ? null : choose(now, in);
    }
}
