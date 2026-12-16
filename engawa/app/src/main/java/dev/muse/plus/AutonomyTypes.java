package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Data contracts of the autonomous persona engine v3 (research types.py). Values that the research
 * engine mutates are small classes with fields; the rest are records.
 */
final class AutonomyTypes {
    record AudioEvent(String category, double score, double durationSec) {}

    record Frame(String hash, String sceneDescription, double brightness, double motionScore) {}

    /** Observed evidence. source: observed, reflection, user_claim_only, rumor. reliability below 0 means "by source". */
    record Evidence(String topicKey, String subject, String claim, double polarity, double strength, String summary,
                    String source, boolean hasEvidence, double reliability) {}

    /**
     * One chronological observation, holding only what is known at tSec (the research public_view).
     * externalAllowed means "this content may be processed" (the protected-screen gate); whether the cloud may
     * be called is decided separately by the model bridge.
     */
    record Tick(String tickId, String sessionId, int day, double tSec, int localHour, String app, String activity,
                String work, int storyPos, String subtitle, String screenText, Frame frame, List<AudioEvent> audio,
                String userText, boolean userSpeaking, Double userValence, Double userArousal, String userDirective,
                boolean preemptedDuringLatency, boolean mediaDialogue, boolean tense, boolean externalAllowed,
                boolean protectedScreen, List<String> entities, List<String> topics, String openQuestion,
                String resolvedQuestion, List<Evidence> evidence) {}

    record Packet(String tickId, double tSec, String activity, String work, int storyPos, boolean privacyBlocked,
                  boolean externalAllowed, double salience, double novelty, double importance, boolean burstFired,
                  boolean meaningful, boolean sceneCut, boolean outcome, boolean audioVisual, boolean userSpeaking,
                  boolean mediaDialogue, boolean tense, double attention, List<String> entities, List<String> topics,
                  String observation, String audioSummary, String sceneDescription, String cue, List<Evidence> evidence,
                  double surprise, double multiTickNovelty, boolean hudOscillation, boolean injection) {}

    static final class DriveState {
        double valence = .12, arousal = .24, moodValence = .12, moodArousal = .22;
        double curiosity = .36, affinity = .30, expression = .28, reflection = .20, serenity = .65, fatigue = .10;
        Double userValence, userArousal;
        double userDistress = 0;
        double updatedTs = 0;
    }

    static final class MemoryNode {
        String id; double tSec; int day; String sessionId; String work; int storyPos;
        String kind; String source; String text; double poignancy; double confidence;
        List<String> entities = new ArrayList<>(), topics = new ArrayList<>(), evidenceIds = new ArrayList<>();
        double lastAccessedTs; boolean externalAllowed = true;
        /** The text that was tokenised and embedded when the node was created (kept to rebuild the index exactly). */
        String indexText = "";
    }

    static final class Opinion {
        String id, topicKey, subject, claim; double stance, confidence; String basis;
        List<String> evidenceIds = new ArrayList<>(); double createdTs;
        String status = "ACTIVE"; String revisesId, revisedById; String revisionReason = ""; int evidenceCount = 1;
    }

    static final class Interest {
        String topic; double strength, infoGap, firstSeenTs, lastSeenTs;
        Set<String> sessions = new LinkedHashSet<>(); int mentions = 1; boolean seeded;
        double stabilityHr = 24.0, satiation = 0.0;
    }

    static final class Goal {
        String id, kind, topic, description; double priority, createdTs, expiresTs; String status = "ACTIVE";
    }

    static final class StagedTopic {
        String id, topicKey, text, intent; List<String> entities = new ArrayList<>(), keywords = new ArrayList<>();
        double priority, createdTs, expiresTs; String sessionId, work; boolean crossSession;
        String emotion, animation, opinionTopic = ""; List<String> memoryIds = new ArrayList<>();
        int deferCount; String status = "STAGED"; double lastDeferredTs; Double surfacedTs;
    }

    /** A thought that might be voiced. Copied, never shared between modules. */
    static final class Candidate {
        String id, source, topicKey, text, intent, emotion, animationHint;
        String interrupt = "soft", priority = "normal";
        double urge = .5, memoryRelevance = .5, novelty = .5, timing = .5, informationGap = .5, expectedImpact = .5,
                urgency = .5, coherence = .5;
        List<String> entities = new ArrayList<>(), memoryIds = new ArrayList<>();
        String stagedTopicId; String opinionTopic = ""; boolean usedLlm;

        Candidate copy() {
            Candidate c = new Candidate();
            c.id = id; c.source = source; c.topicKey = topicKey; c.text = text; c.intent = intent; c.emotion = emotion;
            c.animationHint = animationHint; c.interrupt = interrupt; c.priority = priority; c.urge = urge;
            c.memoryRelevance = memoryRelevance; c.novelty = novelty; c.timing = timing; c.informationGap = informationGap;
            c.expectedImpact = expectedImpact; c.urgency = urgency; c.coherence = coherence;
            c.entities = new ArrayList<>(entities); c.memoryIds = new ArrayList<>(memoryIds);
            c.stagedTopicId = stagedTopicId; c.opinionTopic = opinionTopic; c.usedLlm = usedLlm;
            return c;
        }
    }

    record Scored(Candidate candidate, double score) {}

    /** called=false: nothing was sent (privacy, no consent, offline or no key). */
    record LlmUsage(boolean called, String task, boolean blockedPrivacy) {}

    record Expression(String kind, String action, String animation, String emotion, double score, String rationale) {}

    record Decision(String tickId, double tSec, String sessionId, String action, boolean voiceAllowed, String reasonCode,
                    List<String> reasons, String text, String innerThought, String emotion, String animation, String intent,
                    String topicKey, double salience, double thinkStrength, double thoughtScore, double momentum,
                    double moodValence, double moodArousal, int stagedCount, int activeOpinions, boolean reflected,
                    boolean opinionRevised, String opinionTopicRevised, List<String> usedMemoryIds, String surfacedTopicId,
                    List<LlmUsage> llmCalls, boolean injection, boolean hudOscillation, String arc, boolean apiSaved,
                    boolean delegated, List<Expression> expressions, List<String> topicSummary, List<String> recalled) {
        boolean emitsText() {
            return switch (action) { case "SPEAK", "SHORT_REACTION", "QUESTION", "BUBBLE_ONLY" -> true; default -> false; };
        }
    }

    private AutonomyTypes() {}
}
