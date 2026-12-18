package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * PerceptionPacket v1 (research configs/PERCEPTION_PACKET_SCHEMA.json): observed facts stay facts, emotion stays an
 * uncertain hypothesis, and a visual/audio contradiction sets abstain_due_to_conflict with high uncertainty.
 */
public class PerceptionPacketTest {
    private static final SileroVadGate.State SILENCE = new SileroVadGate.State(true, false, false, false, false, false, 0.05f, 0, 100);
    private static final SileroVadGate.State SPEECH = new SileroVadGate.State(true, true, false, false, false, false, 0.91f, 400, 0);

    private static PerceptionPacket.Packet packet(String text, List<AutonomyTypes.AudioEvent> audio, String cue,
                                                  VisualStats.Stats stats, long prevHash, long hash) {
        return PerceptionPacket.build(1_000_000, "game|作品", "ゲーム", text, "STAGE CLEAR", hash, prevHash, stats, audio,
                SILENCE, "", List.of("ミナ", "灯台", "a", "b", "c"), cue, -42.5, false);
    }

    private static List<AutonomyTypes.AudioEvent> audio(String category, double score) {
        return List.of(new AutonomyTypes.AudioEvent(category, score, 1.2));
    }

    @Test public void victoryWithCryingIsTearsOfJoyNotAHardConflict() {
        // Phase 7: win + crying (no cheering) must not be treated as a plain contradiction.
        var p = packet("STAGE CLEAR! WINNER", audio("泣き声", 0.82), "win", VisualStats.Stats.EMPTY, 0, 0);
        assertFalse("tears of joy stay an uncertain moment, not a hard conflict", p.abstainDueToConflict());
        assertEquals("victory_or_clear", p.eventType());
        assertEquals("moved", p.emotionEstimate().label());
        assertTrue(p.emotionEstimate().isUncertainHypothesis());
        assertTrue(p.emotionEstimate().confidence() <= 0.3);
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("OCR:'STAGE CLEAR! WINNER'")));
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("YAMNet:泣き声(0.82)")));
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("VAD:silence(0.05)")));
        assertTrue("facts never carry the emotion estimate", p.observedFacts().stream().noneMatch(f -> f.contains("moved") || f.contains("joy")));
        assertEquals(4, p.detectedEntities().size());
        assertEquals(-42.5, p.audio().rmsDbfs(), 1e-9);
        assertEquals(0, p.visual().dhashHamming());
    }

    @Test public void contradictoryOutcomesAbstainAndKeepFactsSeparate() {
        var p = packet("STAGE CLEAR! WINNER / GAME OVER 敗北", audio("泣き声", 0.82), "win", VisualStats.Stats.EMPTY, 0, 0);
        assertTrue(p.abstainDueToConflict());
        assertEquals("av_contradiction", p.eventType());
        assertEquals("uncertain_abstain", p.emotionEstimate().label());
        assertTrue(p.emotionEstimate().isUncertainHypothesis());
        assertTrue("confidence " + p.confidence(), p.confidence() <= 0.35);
        assertTrue("uncertainty " + p.uncertainty(), p.uncertainty() >= 0.75);
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("OCR:'")));
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("YAMNet:泣き声(0.82)")));
        assertTrue("facts never carry the emotion estimate", p.observedFacts().stream().noneMatch(f -> f.contains("joy")));
    }

    @Test public void winWithCheeringIsConsistentAndEmotionRemainsAHypothesis() {
        var p = packet("STAGE CLEAR! 勝利", audio("歓声", 0.9), "win", VisualStats.Stats.EMPTY, 0, 0);
        assertFalse(p.abstainDueToConflict());
        assertEquals("victory_or_clear", p.eventType());
        assertEquals("joy", p.emotionEstimate().label());
        assertTrue("emotion is never a fact", p.emotionEstimate().isUncertainHypothesis());
        assertTrue(p.emotionEstimate().confidence() <= 0.3);
        assertTrue("confidence " + p.confidence(), p.confidence() > 0.5);
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("字幕:'STAGE CLEAR'")));
    }

    @Test public void everyEmotionCueIsAnUncertainHypothesisInsideTheSchemaEnum() {
        for (String cue : new String[]{"win", "sad", "moved", "angry", "scared", "surprise", "funny", "tense", "loss", "none", ""}) {
            var p = packet("ただの画面", List.of(), cue, VisualStats.Stats.EMPTY, 0, 0);
            assertTrue(cue, p.emotionEstimate().isUncertainHypothesis());
            assertTrue(cue + " -> " + p.emotionEstimate().label(), PerceptionPacket.EMOTIONS.contains(p.emotionEstimate().label()));
            assertTrue(p.emotionEstimate().confidence() <= 0.3);
            assertTrue(PerceptionPacket.EVENT_TYPES.contains(p.eventType()));
        }
    }
}
