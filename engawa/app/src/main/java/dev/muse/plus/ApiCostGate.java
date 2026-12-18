package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Phase 9 item 7: decides whether a moment deserves a DeepSeek call or can stay local. Simple changes, repeated
 * captions/frames, already-seen events and clear nonverbal moments stay on-device; important scenes, new people or
 * information, contradictions, complex causality, user questions, memory links and high uncertainty go to the model.
 * A periodic opportunity prevents over-suppression. Pure Java.
 */
final class ApiCostGate {
    enum Decision { ASK_API, LOCAL_ONLY }

    record Inputs(long nowMs, String eventType, String screenText, long frameHash, List<String> entities,
                  double novelty, double importance, boolean screenChanged, boolean contradiction,
                  boolean complexCausality, boolean userQuestion, boolean memoryLink, boolean uncertain,
                  boolean clearNonverbal, boolean audioHighlight) {}

    record Result(Decision decision, String reason, int estimatedInputTokens, int estimatedOutputTokens) {
        boolean saved() { return decision == Decision.LOCAL_ONLY; }
    }

    record Stats(int frames, int asked, int local, int duplicates, int repeatedCaptions, int knownEvents,
                 int simpleChanges, int periodicAsks, int savedTokens) {
        String summary() {
            return "apiGate frames=" + frames + " ask=" + asked + " local=" + local + " saved=" + local
                    + " duplicateImage=" + duplicates + " repeatedCaption=" + repeatedCaptions + " knownEvent="
                    + knownEvents + " simpleChange=" + simpleChanges + " periodicAsk=" + periodicAsks
                    + " savedTokensEst=" + savedTokens;
        }
    }

    static final long KNOWN_EVENT_WINDOW_MS = 10 * 60_000L, PERIODIC_MIN_GAP_MS = 60_000L;
    static final int LOCAL_STREAK_FOR_PERIODIC = 5;
    private long lastFrameHash, lastAskAt = Long.MIN_VALUE, lastTime = Long.MIN_VALUE, lastEventAt = Long.MIN_VALUE;
    private String lastCaption = "", lastEventType = "";
    private final Set<String> knownEntities = new LinkedHashSet<>();
    private final ArrayDeque<Long> localTimes = new ArrayDeque<>();
    private int frames, asked, local, duplicates, captions, knownEvents, simpleChanges, periodicAsks, savedTokens;

    synchronized Result decide(Inputs in) {
        if (in == null) return new Result(Decision.LOCAL_ONLY, "no_input", 0, 0);
        long now = in.nowMs() > 0 ? in.nowMs() : lastTime;
        if (now < lastTime) reset();
        lastTime = now;
        frames++;
        String caption = in.screenText() == null ? "" : in.screenText().replaceAll("\\s+", " ").strip();
        String eventType = in.eventType() == null ? "" : in.eventType();
        List<String> entities = in.entities() == null ? List.of() : in.entities();
        boolean newEntity = false;
        for (String e : entities) if (e != null && !e.isBlank() && !knownEntities.contains(e)) { newEntity = true; break; }
        boolean duplicateImage = in.frameHash() != 0 && in.frameHash() == lastFrameHash;
        boolean repeatedCaption = !caption.isEmpty() && caption.equals(lastCaption);
        boolean changed = in.screenChanged() || (in.frameHash() != 0 && lastFrameHash != 0 && in.frameHash() != lastFrameHash)
                || (!lastCaption.isEmpty() && !caption.isEmpty() && !caption.equals(lastCaption));
        boolean knownEvent = !eventType.isEmpty() && eventType.equals(lastEventType) && lastEventAt != Long.MIN_VALUE
                && now >= lastEventAt && now - lastEventAt <= KNOWN_EVENT_WINDOW_MS && !"unknown".equals(eventType);
        boolean important = in.importance() >= .55 || isImportant(eventType) || in.userQuestion()
                || in.contradiction() || in.complexCausality() || in.memoryLink() || newEntity;
        int inTokens = estimateTokens(caption) + 220;
        int outTokens = important ? 420 : 260;
        Result result;
        if (important) result = ask("important_or_new_context", inTokens, outTokens);
        else if (in.uncertain() || in.novelty() >= .55 || caption.length() > 260) result = ask("uncertain_or_novel", inTokens, outTokens);
        else if (duplicateImage && !in.screenChanged()) { duplicates++; result = local("duplicate_image", inTokens, outTokens); }
        else if (repeatedCaption && !in.screenChanged()) { captions++; result = local("same_caption", inTokens, outTokens); }
        else if (knownEvent) { knownEvents++; result = local("known_event", inTokens, outTokens); }
        else if (in.clearNonverbal() || in.audioHighlight()) result = local("clear_nonverbal_reaction", inTokens, outTokens);
        else if (changed && in.novelty() < .35 && !newEntity && !in.contradiction()) {
            simpleChanges++;
            result = local("simple_screen_change", inTokens, outTokens);
        } else result = ask("default_semantic_check", inTokens, outTokens);
        if (result.saved() && localStreak() >= LOCAL_STREAK_FOR_PERIODIC
                && (lastAskAt == Long.MIN_VALUE || now - lastAskAt >= PERIODIC_MIN_GAP_MS)
                && !duplicateImage && !repeatedCaption && in.novelty() >= .25) {
            periodicAsks++;
            result = ask("periodic_shared_experience", inTokens, outTokens);
        }
        lastFrameHash = in.frameHash();
        if (!caption.isEmpty()) lastCaption = caption;
        if (!eventType.isEmpty()) { lastEventType = eventType; lastEventAt = now; }
        if (result.saved()) {
            local++;
            savedTokens += result.estimatedInputTokens() + result.estimatedOutputTokens();
            localTimes.addLast(now);
            while (localTimes.size() > 32) localTimes.removeFirst();
        } else {
            asked++;
            lastAskAt = now;
            localTimes.clear();
            for (String e : entities) if (e != null && !e.isBlank()) knownEntities.add(e);
            while (knownEntities.size() > 64) knownEntities.remove(knownEntities.iterator().next());
        }
        return result;
    }

    private int localStreak() { return localTimes.size(); }
    private Result ask(String reason, int inTokens, int outTokens) { return new Result(Decision.ASK_API, reason, inTokens, outTokens); }
    private Result local(String reason, int inTokens, int outTokens) { return new Result(Decision.LOCAL_ONLY, reason, inTokens, outTokens); }

    static boolean isImportant(String eventType) {
        if (eventType == null) return false;
        return switch (eventType) {
            case "victory_or_clear", "defeat_or_ko", "boss_or_entity_enter", "hud_hp_critical", "av_contradiction" -> true;
            default -> false;
        };
    }

    private static int estimateTokens(String text) {
        return Math.max(1, (text == null ? 0 : text.codePointCount(0, text.length())) / 2);
    }

    synchronized Stats stats() {
        return new Stats(frames, asked, local, duplicates, captions, knownEvents, simpleChanges, periodicAsks, savedTokens);
    }
    synchronized String summary() { return stats().summary(); }
    synchronized void reset() {
        lastFrameHash = 0; lastAskAt = lastTime = lastEventAt = Long.MIN_VALUE;
        lastCaption = lastEventType = "";
        knownEntities.clear(); localTimes.clear();
        frames = asked = local = duplicates = captions = knownEvents = simpleChanges = periodicAsks = savedTokens = 0;
    }
}
