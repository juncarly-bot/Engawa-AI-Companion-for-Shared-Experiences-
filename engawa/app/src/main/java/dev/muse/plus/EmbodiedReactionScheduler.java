package dev.muse.plus;

import dev.engawa.policy.HybridSpontaneousSpeechPolicy;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 14 natural-switching scheduler for SILENT_EMBODIED reactions (offline-tuned on
 * tuning_eval streams; see EMBODIED_DIVERSITY_REPORT.md / phase14_embodied_metrics.json).
 *
 * <p>Only existing Phase 12 EmbodiedBody ids are mapped. Context-ordered hint selection gives
 * dialogue/reading priority over surprise. Per-activity minimum intervals (game 5 s, video 5 s,
 * reading 30 s, study 45 s, idle 15 s, unknown 30 s) follow the design-hypothesis rate targets;
 * accepted hints rotate through semantically compatible existing clips so the same visible action
 * does not repeat back-to-back (tense/nervous, nod/curious_lean, book_react/book_sad/emotional_silence,
 * read/book_react, emotional_silence/moved/book_sad, surprise/curious_lean/look_around).
 * COOLDOWN_PRESENCE schedules no clip: blink, breathing, micro-gaze and idle_alive remain owned by
 * the existing EmbodiedBody idle path and are not replaced or generated here.</p>
 *
 * <p>State/thread safety: mutable session state; call only on the existing display/main thread or
 * synchronize externally. {@link #reset()} clears timers/variants on stop, consent withdrawal,
 * scene reset or deletion. Offer never generates an action from nothing: it only converts an existing
 * SILENT_EMBODIED outcome/features snapshot into at most one existing clip.</p>
 */
final class EmbodiedReactionScheduler {
    record Scheduled(SpontaneousSpeechGate.EmbodiedHint hint, String clip, String kind, String emotion,
                     String activityKey) {}

    static final long COOLDOWN_GAME_MS = 5_000L;
    static final long COOLDOWN_VIDEO_MS = 5_000L;
    static final long COOLDOWN_READING_MS = 30_000L;
    static final long COOLDOWN_STUDY_MS = 45_000L;
    static final long COOLDOWN_IDLE_MS = 15_000L;
    static final long COOLDOWN_UNKNOWN_MS = 30_000L;

    private final Map<String, Long> lastAcceptedByActivity = new HashMap<>();
    private final Map<SpontaneousSpeechGate.EmbodiedHint, Integer> variantCounter = new HashMap<>();

    void reset() {
        lastAcceptedByActivity.clear();
        variantCounter.clear();
    }

    static String activityKey(String activity) {
        if (activity == null) return "unknown";
        String a = activity.trim();
        return switch (a) {
            case "ゲーム", "game" -> "game";
            case "動画", "video", "アニメ", "anime" -> "video";
            case "読書", "reading" -> "reading";
            case "勉強", "study" -> "study";
            case "待機", "idle", "自動", "" -> "idle";
            default -> "unknown";
        };
    }

    static long cooldownMs(String activityKey) {
        return switch (activityKey) {
            case "game" -> COOLDOWN_GAME_MS;
            case "video" -> COOLDOWN_VIDEO_MS;
            case "reading" -> COOLDOWN_READING_MS;
            case "study" -> COOLDOWN_STUDY_MS;
            case "idle" -> COOLDOWN_IDLE_MS;
            default -> COOLDOWN_UNKNOWN_MS;
        };
    }

    static float intensity(SpontaneousSpeechGate.Features f) {
        if (f == null) return 0f;
        float base = 0.40f * f.occIntensity() + 0.30f * f.occArousal()
                + 0.30f * Math.max(f.occValenceAbs(), f.expectationGap());
        return Float.isFinite(base) ? Math.max(0f, Math.min(1f, base)) : 0f;
    }

    /** Existing clips compatible with each hint in context; empty for COOLDOWN_PRESENCE/NONE. */
    static List<String> clipOptions(SpontaneousSpeechGate.EmbodiedHint hint, String activityKey, float intensity) {
        if (hint == null) return List.of();
        return switch (hint) {
            case ATTENTIVE_TENSE -> List.of("tense", "nervous");
            case NOD_LISTENING -> List.of("nod", "curious_lean");
            case QUIET_EMPATHY -> switch (activityKey) {
                case "reading" -> List.of("book_react", "book_sad", "emotional_silence");
                case "study" -> List.of("read", "book_react");
                default -> List.of("emotional_silence", "moved", "book_sad");
            };
            case SURPRISE_GLANCE -> intensity >= 0.65f
                    ? List.of("surprise", "curious_lean", "look_around")
                    : List.of("curious_lean", "look_around", "surprise");
            case NONE, COOLDOWN_PRESENCE -> List.of();
        };
    }

    static String emotionFor(SpontaneousSpeechGate.EmbodiedHint hint) {
        if (hint == null) return "";
        return switch (hint) {
            case ATTENTIVE_TENSE -> "tense";
            case NOD_LISTENING -> "interest";
            case QUIET_EMPATHY -> "sad";
            case SURPRISE_GLANCE -> "surprise";
            default -> "";
        };
    }

    /**
     * Offer a silent reaction for an already SILENT_EMBODIED decision. Returns null when the scene
     * maps to no visible clip (COOLDOWN_PRESENCE/NONE) or the activity cooldown has not elapsed.
     */
    Scheduled offer(SpontaneousSpeechGate.Features f, String activity, long nowMs) {
        if (f == null || nowMs < 0) return null;
        SpontaneousSpeechGate.EmbodiedHint hint = HybridSpontaneousSpeechPolicy.selectHint(f);
        String act = activityKey(activity);
        List<String> options = clipOptions(hint, act, intensity(f));
        if (options.isEmpty()) return null;
        Long last = lastAcceptedByActivity.get(act);
        if (last != null && nowMs - last < cooldownMs(act)) return null;
        int n = variantCounter.getOrDefault(hint, 0);
        variantCounter.put(hint, n + 1);
        String clip = options.get(Math.floorMod(n, options.size()));
        if (!EmbodiedBody.known(clip)) return null;
        lastAcceptedByActivity.put(act, nowMs);
        return new Scheduled(hint, clip, "flash", emotionFor(hint), act);
    }
}
