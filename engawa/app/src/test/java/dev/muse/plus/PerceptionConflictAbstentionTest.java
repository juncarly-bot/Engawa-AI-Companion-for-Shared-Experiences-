package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * PerceptionConflictAbstentionTest (required by reports/ANDROID_PERCEPTION_HANDOFF.md §3): a visual win with
 * crying/defeat audio sets abstain_due_to_conflict, suppresses decisive win speech, returns only a neutral attentive
 * body reaction and never settles predictions or writes memory (the overlay skips NarrativeLink and the host skips
 * engine.step on abstaining frames).
 */
public class PerceptionConflictAbstentionTest {
    private static final SileroVadGate.State VAD = new SileroVadGate.State(true, false, false, false, false, false, 0.05f, 0, 0);

    private static PerceptionPacket.Packet packet(String text, String audioCategory) {
        var audio = audioCategory == null ? List.<AutonomyTypes.AudioEvent>of()
                : List.of(new AutonomyTypes.AudioEvent(audioCategory, 0.85, 1.2));
        return PerceptionPacket.build(1_000_000, "game", "ゲーム", text, null, 0, 0, VisualStats.Stats.EMPTY, audio, VAD,
                "", List.of(), "win", -40, false);
    }

    private static AutonomyTypes.Decision speakDecision() {
        return new AutonomyTypes.Decision("dev_1", 12.5, "s1", "SPEAK", true, "WIN_CELEBRATE", List.of("win"),
                "やったね、勝ったよ！", "うれしい", "joy", "victory", "react", "topic", .8, .7, .7, .5, .4, .3, 0, 1,
                false, false, "", List.of("m1"), null, List.of(), false, false, "OPENING", false, false, List.of(),
                List.of(), List.of("m1"));
    }

    @Test public void conflictPacketWithholdsDecisiveSpeechAndKeepsPredictionsUnsettled() {
        var packet = packet("STAGE CLEAR! WINNER / GAME OVER", "泣き声");
        assertTrue(packet.abstainDueToConflict());
        assertFalse(PerceptionIntegration.allowsObservedFacts(packet));
        assertFalse(PerceptionIntegration.allowsMemory(packet));
        assertFalse(PerceptionIntegration.allowsModelCall(packet));
        var decision = speakDecision();
        assertTrue(PerceptionIntegration.suppressSpeech(decision, packet));
        var adjusted = PerceptionIntegration.abstain(decision, packet);
        assertEquals("BODY_GESTURE", adjusted.action());
        assertEquals("curious_lean", adjusted.animation());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(adjusted.animation()));
        assertFalse(adjusted.voiceAllowed());
        assertFalse(adjusted.emitsText());
        assertEquals("", adjusted.text());
        assertEquals("PERCEPTION_CONFLICT_ABSTAIN", adjusted.reasonCode());
        assertTrue(adjusted.usedMemoryIds().isEmpty());
        assertFalse(adjusted.delegated());
        assertEquals(decision.tickId(), adjusted.tickId());
        assertEquals(decision.momentum(), adjusted.momentum(), 1e-9);
        // The minimal decision used when the engine is not stepped at all also keeps every safety field neutral.
        var absten = PerceptionIntegration.abstainDecision(new PerceptionIntegration.PacketContext("abstain_1", 12.5, "s1",
                .5, .4, .3, "OPENING"), packet);
        assertEquals("BODY_GESTURE", absten.action());
        assertEquals("curious_lean", absten.animation());
        assertFalse(absten.emitsText());
        assertEquals("", absten.text());
        assertTrue(absten.usedMemoryIds().isEmpty());
        assertTrue(absten.llmCalls().isEmpty());
        assertFalse(absten.delegated());
        assertNull(absten.surfacedTopicId());
    }

    @Test public void tearsOfJoyKeepsTheNormalReactionPath() {
        // Phase 7: victory + crying (no cheering) is not a hard conflict; it is only a moved hypothesis.
        var packet = packet("STAGE CLEAR! WINNER", "泣き声");
        assertFalse(packet.abstainDueToConflict());
        assertEquals("victory_or_clear", packet.eventType());
        assertEquals("moved", packet.emotionEstimate().label());
        assertTrue(packet.emotionEstimate().isUncertainHypothesis());
        assertTrue(PerceptionIntegration.allowsObservedFacts(packet));
        assertTrue(PerceptionIntegration.allowsMemory(packet));
        assertTrue(PerceptionIntegration.allowsModelCall(packet));
        var decision = speakDecision();
        assertSame(decision, PerceptionIntegration.abstain(decision, packet));
        assertFalse(PerceptionIntegration.suppressSpeech(decision, packet));
    }

    @Test public void consistentPacketIsNotAltered() {
        var packet = packet("STAGE CLEAR! WINNER", "歓声");
        assertFalse(packet.abstainDueToConflict());
        assertTrue(PerceptionIntegration.allowsObservedFacts(packet));
        assertTrue(PerceptionIntegration.allowsMemory(packet));
        assertTrue(PerceptionIntegration.allowsModelCall(packet));
        var decision = speakDecision();
        assertFalse(PerceptionIntegration.suppressSpeech(decision, packet));
        assertSame(decision, PerceptionIntegration.abstain(decision, packet));
    }

    @Test public void lowConfidenceFrameIsNotTreatedAsAMemoryFact() {
        var weak = PerceptionPacket.build(1, "s", "", "", null, 0, 0, VisualStats.Stats.EMPTY, List.of(), null, "", List.of(),
                "none", 0, false);
        assertTrue("weak confidence " + weak.confidence(), weak.confidence() < 0.25);
        assertFalse(PerceptionIntegration.allowsMemory(weak));
        assertTrue(PerceptionIntegration.allowsModelCall(weak));
        assertTrue(PerceptionIntegration.allowsObservedFacts(weak));
    }

    @Test public void researchParityConfigKeepsHygieneOffUntilAndroidEnablesIt() throws Exception {
        AutonomyParityTest.load();
        assertFalse("the research fixture config must not enable Android hygiene",
                AutonomyParityTest.config().perception_hygiene);
        assertFalse("new config defaults keep parity", new AutonomyConfig().perception_hygiene);
    }
}
