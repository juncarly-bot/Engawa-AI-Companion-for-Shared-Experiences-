package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 7 item 7: the earlier conflict rule treated any win screen with crying audio as a contradiction and
 * suppressed the reaction. That misreads tears of joy and ambient crowd sound. The reviewed policy: hard conflict
 * only for contradictory sight or opposite VAD-gated speech; victory + crying is a "moved" hypothesis (never a fact).
 */
public class VictoryTearsPolicyTest {
    private static final SileroVadGate.State VAD = new SileroVadGate.State(true, false, false, false, false, false, 0.05f, 0, 0);

    private static PerceptionPacket.Packet packet(String screen, String speech, String audioCategory) {
        var audio = audioCategory == null ? List.<AutonomyTypes.AudioEvent>of()
                : List.of(new AutonomyTypes.AudioEvent(audioCategory, 0.85, 1.2));
        var outcome = PerceptionRules.outcome(screen);
        String cue = outcome == PerceptionRules.Outcome.WIN ? "win" : outcome == PerceptionRules.Outcome.LOSS ? "loss" : "none";
        return PerceptionPacket.build(1_000, "s1", "ゲーム", screen, null, 0, 0, VisualStats.Stats.EMPTY, audio, VAD,
                speech, List.of(), cue, -40, false);
    }

    @Test public void theReviewedScenarioMatrix() {
        // (screen, speech, audio, conflict, event, emotion)
        String[][] cases = {
                {"STAGE CLEAR! WINNER", "", "泣き声", "false", "victory_or_clear", "moved"},
                {"STAGE CLEAR! WINNER", "", "歓声", "false", "victory_or_clear", "joy"},
                {"STAGE CLEAR! WINNER", "ああ、負けた…", "泣き声", "true", "av_contradiction", "uncertain_abstain"},
                {"GAME OVER 敗北", "やった、勝った！", "歓声", "true", "av_contradiction", "uncertain_abstain"},
                {"GAME OVER 敗北", "", "泣き声", "false", "defeat_or_ko", "frustrated"},
                {"GAME OVER 敗北", "", "歓声", "false", "defeat_or_ko", "frustrated"},
                {"STAGE CLEAR! WINNER / GAME OVER", "", "", "true", "av_contradiction", "uncertain_abstain"},
                {"今日の天気 晴れ", "", "泣き声", "false", "audio_only_highlight", "neutral"},
        };
        for (String[] c : cases) {
            var p = packet(c[0], c[1], c[2].isEmpty() ? null : c[2]);
            String where = c[0] + " | " + c[1] + " | " + c[2];
            assertEquals(where, Boolean.parseBoolean(c[3]), p.abstainDueToConflict());
            assertEquals(where, c[4], p.eventType());
            assertEquals(where, c[5], p.emotionEstimate().label());
        }
    }

    @Test public void tearsOfJoyStillKeepsObservedFactsAndUncertaintySeparate() {
        var p = packet("STAGE CLEAR! WINNER", "", "泣き声");
        assertFalse(p.abstainDueToConflict());
        assertTrue(p.emotionEstimate().isUncertainHypothesis());
        assertTrue("moved stays a hypothesis (confidence " + p.emotionEstimate().confidence() + ")",
                p.emotionEstimate().confidence() <= 0.3);
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("YAMNet:泣き声")));
        assertTrue(p.observedFacts().stream().anyMatch(f -> f.startsWith("OCR:")));
        assertTrue("no emotion label leaks into observed facts",
                p.observedFacts().stream().noneMatch(f -> f.contains("moved") || f.contains("joy")));
        assertTrue("a moved win is a real event with reasonable confidence", p.confidence() > 0.5);
        // Without crying the same screen is an ordinary win.
        assertEquals("joy", packet("STAGE CLEAR! WINNER", "", "歓声").emotionEstimate().label());
    }

    @Test public void conflictOnlyWhenSightOrSpeechActuallyDisagrees() {
        assertFalse(PerceptionRules.conflict("STAGE CLEAR! WINNER", ""));
        assertFalse(PerceptionRules.conflict("GAME OVER", ""));
        assertTrue(PerceptionRules.conflict("STAGE CLEAR! WINNER", "負けた"));
        assertTrue(PerceptionRules.conflict("GAME OVER", "勝った"));
        assertTrue(PerceptionRules.conflict("WINNER", "DEFEAT"));
    }
}
