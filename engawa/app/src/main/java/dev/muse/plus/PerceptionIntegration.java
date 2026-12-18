package dev.muse.plus;

import java.util.List;

/**
 * Where PerceptionPacket v1 meets the v3 persona engine and the shared story memory (Phase 4):
 *
 * - A visual/audio conflict ({@code abstain_due_to_conflict}) withholds a decisive remark: the engine is not stepped
 *   with contradictory facts (no memory node from a misread screen), no model call is made, and the companion shows a
 *   neutral attentive look instead ("curious_lean"). Predictions are not settled on that frame (the caller keeps
 *   NarrativeLink/NarrativeMemory untouched), so answer checks stay consistent with what the screen established.
 * - Emotion estimates never enter the engine as facts: they stay in the packet with is_uncertain_hypothesis = true.
 * - Low-confidence observations (no OCR, no speech, weak audio) are marked so memory admission does not treat them as
 *   observed facts.
 */
final class PerceptionIntegration {
    static boolean abstains(PerceptionPacket.Packet packet) {
        return packet != null && packet.abstainDueToConflict();
    }

    /** Movement memories and prediction settlement are allowed only when the frame is not a contradiction. */
    static boolean allowsObservedFacts(PerceptionPacket.Packet packet) {
        return !abstains(packet);
    }

    static boolean allowsMemory(PerceptionPacket.Packet packet) {
        return packet == null || (!packet.abstainDueToConflict() && packet.confidence() >= 0.25);
    }

    /** The model is never asked to interpret a frame whose visual and audio cues contradict each other. */
    static boolean allowsModelCall(PerceptionPacket.Packet packet) {
        return !abstains(packet);
    }

    /**
     * Neutral, non-verbal reaction for an abstaining frame: no text, no voice, no memory ids, no delegation.
     * The animation id is a shipped clip (AutonomyPersona.ALL_ANIMATIONS).
     */
    static AutonomyTypes.Decision abstain(AutonomyTypes.Decision d, PerceptionPacket.Packet packet) {
        if (!abstains(packet) || d == null) return d;
        return new AutonomyTypes.Decision(d.tickId(), d.tSec(), d.sessionId(), "BODY_GESTURE", false,
                "PERCEPTION_CONFLICT_ABSTAIN", List.of("視覚と聴覚の情報が一致しないため断定を保留"), "", d.innerThought(),
                "curious", "curious_lean", "silent", "", d.salience(), d.thinkStrength(), d.thoughtScore(), d.momentum(),
                d.moodValence(), d.moodArousal(), d.stagedCount(), d.activeOpinions(), false, false, "", List.of(), null,
                List.of(), d.injection(), d.hudOscillation(), d.arc(), d.apiSaved(), false, List.of(), d.topicSummary(),
                List.of());
    }

    /** A speech decision on an abstaining frame is suppressed (belt and braces; the engine is not stepped anyway). */
    static boolean suppressSpeech(AutonomyTypes.Decision d, PerceptionPacket.Packet packet) {
        return abstains(packet) && d != null && d.emitsText();
    }

    /** Minimal decision for an abstaining frame when the engine was skipped entirely. */
    static AutonomyTypes.Decision abstainDecision(PacketContext context, PerceptionPacket.Packet packet) {
        return new AutonomyTypes.Decision(context.tickId(), context.tSec(), context.sessionId(), "BODY_GESTURE", false,
                "PERCEPTION_CONFLICT_ABSTAIN", List.of("視覚と聴覚の情報が一致しないため断定を保留"), "", "",
                "curious", "curious_lean", "silent", "", packet.importance(), 0, 0, context.momentum(), context.moodValence(),
                context.moodArousal(), 0, 0, false, false, "", List.of(), null, List.of(), false, false, context.arc(),
                false, false, List.of(), List.of(), List.of());
    }

    /** Phase 9 item 8: uncertainty assessment shared with the common event bus and memory admission. */
    static UncertaintyPolicy.Assessment uncertainty(PerceptionPacket.Packet packet, boolean screenAvailable,
                                                    boolean audioAvailable, boolean apiStale) {
        return UncertaintyPolicy.assess(UncertaintyPolicy.fromPacket(packet, screenAvailable, audioAvailable, apiStale));
    }

    /** The few engine values echoed into an abstention trace (no screen text, no memory ids). */
    record PacketContext(String tickId, double tSec, String sessionId, double momentum, double moodValence,
                         double moodArousal, String arc) {}

    private PerceptionIntegration() {}
}
