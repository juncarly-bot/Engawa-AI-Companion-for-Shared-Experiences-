package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Phase 8 item 4: Android-only co-viewing speech judge layered AFTER the v3 engine's decision. The research engine
 * (M9 gate chain, 1,676-tick parity) is not changed: this director reviews only proactive decisions near delivery,
 * converts insufficiently informative or interrupting remarks into a body gesture (the engine's chosen animation),
 * suppresses repeated openings/text, and lets shared-memory-backed remarks through. User replies are never changed.
 */
final class CoViewingDirector {
    record Context(String activity, String cue, boolean outcome, boolean mediaDialogue, boolean tense,
                   boolean userSpeaking, boolean userReply, boolean preferSilent) {}

    /** code: COVIEW_KEEP / COVIEW_USER_REPLY / COVIEW_INTERRUPT_GUARD / COVIEW_REPEAT_OPENING / COVIEW_REPEAT_TEXT / COVIEW_BODY_ONLY / COVIEW_QUIET_BODY */
    record Review(AutonomyTypes.Decision decision, String code, String detail, boolean memoryBacked) {
        boolean adjusted() { return !"COVIEW_KEEP".equals(code) && !"COVIEW_USER_REPLY".equals(code); }
    }

    private record Spoken(long atMs, String opening, String normalized, String activity) {}

    static final long REPEAT_WINDOW_MS = 15 * 60_000L;
    static final int MAX_SPOKEN = 24;
    static final double REPEAT_SIMILARITY = 0.62;

    private final ArrayDeque<Spoken> spoken = new ArrayDeque<>();
    private final boolean enabled;

    CoViewingDirector() { this(true); }
    CoViewingDirector(boolean enabled) { this.enabled = enabled; }

    /** Characters without letters/digits (punctuation, spaces, symbols) are dropped before comparison. */
    static String normalize(String text) {
        return text == null ? "" : text.replaceAll("[\\s\\p{P}\\p{S}]+", "").toLowerCase(Locale.ROOT);
    }

    /** First 8 code points of the normalised text: catches repeated openings such as repeated "ゲームオーバー". */
    static String opening(String normalized) {
        if (normalized == null) return "";
        int count = normalized.codePointCount(0, normalized.length());
        if (count <= 8) return normalized;
        return normalized.substring(0, normalized.offsetByCodePoints(0, 8));
    }

    static double similarity(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        if (a.equals(b)) return 1;
        Set<String> x = bigrams(a), y = bigrams(b);
        if (x.isEmpty() || y.isEmpty()) return 0;
        int common = 0;
        for (String g : x) if (y.contains(g)) common++;
        return common / (double) (x.size() + y.size() - common);
    }

    private static Set<String> bigrams(String s) {
        Set<String> out = new HashSet<>();
        int[] cp = s.codePoints().toArray();
        if (cp.length == 1) out.add(new String(cp, 0, 1));
        for (int i = 0; i + 1 < cp.length; i++) out.add(new String(cp, i, 2));
        return out;
    }

    void reset() { spoken.clear(); }
    int spokenCount() { return spoken.size(); }

    /** Remember a line that was actually shown (proactive) or a conversation-panel reply, for repeat suppression. */
    void record(long nowMs, String text, String activity) {
        String normalized = normalize(text);
        if (normalized.isEmpty()) return;
        spoken.addLast(new Spoken(nowMs, opening(normalized), normalized, activity == null ? "" : activity));
        while (spoken.size() > MAX_SPOKEN) spoken.removeFirst();
        while (!spoken.isEmpty() && nowMs - spoken.peekFirst().atMs() > REPEAT_WINDOW_MS) spoken.removeFirst();
    }

    Review review(long nowMs, AutonomyTypes.Decision d, Context c) {
        if (d == null) return new Review(null, "COVIEW_KEEP", "", false);
        boolean memoryBacked = d.usedMemoryIds() != null && !d.usedMemoryIds().isEmpty();
        if (!enabled || !d.emitsText()) return new Review(d, "COVIEW_KEEP", "", memoryBacked);
        if (c != null && c.userReply()) return new Review(d, "COVIEW_USER_REPLY", "利用者への返答は変更しない", memoryBacked);
        if (c == null) c = new Context("", "", false, false, false, false, false, false);
        String activity = c.activity() == null ? "" : c.activity();
        boolean read = "読書".equals(activity) || "勉強".equals(activity);
        String normalized = normalize(d.text());
        String opening = opening(normalized);

        // 1. Interruption guard at delivery time (a delayed answer must not cut through dialogue / tension).
        if (!c.outcome() && (c.mediaDialogue() || c.tense() || c.userSpeaking())) {
            return body(d, "COVIEW_INTERRUPT_GUARD", "台詞・緊迫・利用者発話中の割り込みを身体表現へ", activity, memoryBacked);
        }
        // 2. Quiet mode ("静かに過ごす") keeps spontaneous remarks to the body.
        if (c.preferSilent()) {
            return body(d, "COVIEW_QUIET_BODY", "静かに過ごす設定のため身体表現のみ", activity, memoryBacked);
        }
        // 3. Repetition: same opening or near-identical text within the window.
        for (var entry : spoken) {
            if (nowMs - entry.atMs() > REPEAT_WINDOW_MS) continue;
            if (normalized.length() >= 4 && entry.opening().equals(opening)) {
                return body(d, "COVIEW_REPEAT_OPENING", "同じ書き出しの連続を身体表現へ", activity, memoryBacked);
            }
            if (similarity(normalized, entry.normalized()) >= REPEAT_SIMILARITY) {
                return body(d, "COVIEW_REPEAT_TEXT", "ほぼ同じ内容の連続を身体表現へ", activity, memoryBacked);
            }
        }
        // 4. Study/reading focus: only a real question or a well-grounded shared-memory remark may interrupt.
        boolean wellGroundedMemory = memoryBacked && d.thoughtScore() >= 0.75;
        if (read && !c.outcome() && !"QUESTION".equals(d.action())
                && !(wellGroundedMemory && !"勉強".equals(activity))) {
            return body(d, "COVIEW_BODY_ONLY", "読書・勉強中の自発発言は身体表現を優先", activity, memoryBacked);
        }
        // 5. Short reactions / low-information remarks without shared memory: a body gesture is enough.
        boolean shortReaction = "SHORT_REACTION".equals(d.action());
        boolean lowInformation = shortReaction && !memoryBacked && d.thoughtScore() < 0.78
                || "react".equals(d.intent()) && !memoryBacked && d.thoughtScore() < 0.76;
        if (lowInformation && !"QUESTION".equals(d.action())) {
            return body(d, "COVIEW_BODY_ONLY", "短い反応は身体表現だけでも十分", activity, memoryBacked);
        }
        // Kept speech: memory-backed remarks pass with their used memory ids visible in the trace/decision.
        return new Review(d, "COVIEW_KEEP", memoryBacked ? "過去の共同体験の記憶を参照" : "", memoryBacked);
    }

    private static Review body(AutonomyTypes.Decision d, String code, String detail, String activity, boolean memoryBacked) {
        String animation = bodyAnimation(d, activity);
        return new Review(silentBody(d, code, detail, animation), code, detail, memoryBacked);
    }

    private static String bodyAnimation(AutonomyTypes.Decision d, String activity) {
        String current = d.animation() == null ? "" : d.animation();
        if (AutonomyPersona.ALL_ANIMATIONS.contains(current) && !"idle_alive".equals(current)) return current;
        boolean read = "読書".equals(activity) || "勉強".equals(activity);
        String emo = d.emotion() == null ? "" : d.emotion();
        return switch (emo) {
            case "happy", "joy", "win", "funny" -> "nod";
            case "sad", "moved" -> read ? "book_sad" : "emotional_silence";
            case "angry", "frustrated" -> "head_shake";
            case "surprise" -> "surprise";
            case "scared", "worry", "tense" -> "nervous";
            case "curious" -> read ? "book_react" : "curious_lean";
            case "music" -> "head_bob";
            default -> read ? "book_react" : "nod";
        };
    }

    private static AutonomyTypes.Decision silentBody(AutonomyTypes.Decision d, String code, String detail, String animation) {
        return new AutonomyTypes.Decision(d.tickId(), d.tSec(), d.sessionId(), "BODY_GESTURE", false, code,
                List.of(detail), "", d.innerThought(), d.emotion(), animation, d.intent(), d.topicKey(), d.salience(),
                d.thinkStrength(), d.thoughtScore(), d.momentum(), d.moodValence(), d.moodArousal(), d.stagedCount(),
                d.activeOpinions(), d.reflected(), d.opinionRevised(), d.opinionTopicRevised(), d.usedMemoryIds(),
                d.surfacedTopicId(), d.llmCalls(), d.injection(), d.hudOscillation(), d.arc(), d.apiSaved(), d.delegated(),
                d.expressions(), d.topicSummary(), d.recalled());
    }
}
