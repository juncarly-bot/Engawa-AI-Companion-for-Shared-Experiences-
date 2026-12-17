package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Tolerant outcome / conflict rules (research Phase 2). The Phase 8 regexes missed "K.O. WINNER", "LOW HP!",
 * "WARNING:BOSS" and "STAGE CLEAR" (Recall = 0.000 on unseen game UI); these rules close the blind spots while
 * keeping win/loss as observed screen markers only.
 */
public class PerceptionRulesTest {
    @Test public void stylizedWinAndLossMarkersAreDetected() {
        for (String win : new String[]{"K.O. WINNER", "WINNER!", "YOU WIN", "STAGE CLEAR!", "ステージクリア", "勝利",
                "VICTORY", "mission complete", "Knockout", "NEW RECORD", "LEVEL UP", "フルコンボ 撃破"})
            assertEquals(win, PerceptionRules.Outcome.WIN, PerceptionRules.outcome(win));
        for (String loss : new String[]{"GAME OVER", "DEFEAT!", "YOU LOSE", "敗北", "ゲームオーバー", "全滅", "やられた…", "FAILED"})
            assertEquals(loss, PerceptionRules.Outcome.LOSS, PerceptionRules.outcome(loss));
    }

    @Test public void unrelatedWordsAreNotOutcomes() {
        for (String text : new String[]{"WINDOW", "WINTER STORY", "clear sky", "lost in the city map", "方法を変える",
                "winning smile", "derailed train", "yellow light"})
            assertEquals(text, PerceptionRules.Outcome.NONE, PerceptionRules.outcome(text));
    }

    @Test public void lowHealthAndBossWarningAreTensionNotOutcome() {
        assertTrue(PerceptionRules.lowHealth("LOW HP!"));
        assertTrue(PerceptionRules.lowHealth("HP 危険"));
        assertTrue(PerceptionRules.bossWarning("WARNING:BOSS"));
        assertTrue(PerceptionRules.bossWarning("ボス出現"));
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("LOW HP! WARNING:BOSS"));
        assertFalse(PerceptionRules.lowHealth("STAGE CLEAR!"));
    }

    @Test public void bothMarkersOnOneScreenAreAmbiguous() {
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("WINNER ... GAME OVER"));
        assertTrue(PerceptionRules.audioConflict("WINNER / GAME OVER", List.of()));
    }

    @Test public void audioConflictFollowsResearchExamples() {
        // Visual trophy + crying (defeat-like) audio, without cheering: conflict.
        assertTrue(PerceptionRules.audioConflict("STAGE CLEAR! WINNER", List.of("泣き声")));
        // Win with cheering/applause is consistent.
        assertFalse(PerceptionRules.audioConflict("STAGE CLEAR! WINNER", List.of("歓声", "拍手")));
        // Defeat screen with cheering is a contradiction; defeat with crying is consistent.
        assertTrue(PerceptionRules.audioConflict("GAME OVER", List.of("歓声")));
        assertFalse(PerceptionRules.audioConflict("GAME OVER", List.of("泣き声")));
        // Non-outcome screens never conflict.
        assertFalse(PerceptionRules.audioConflict("今日の天気 晴れ", List.of("泣き声", "歓声")));
    }

    @Test public void compactNormalisesWidthSpacingAndPunctuation() {
        assertEquals("STAGECLEAR", PerceptionRules.compact(" stage  clear! "));
        assertEquals("KO", PerceptionRules.compact("Ｋ．Ｏ．"));
        assertEquals("STAGE CLEAR", PerceptionRules.spaced(" stage  clear! "));
        assertEquals(PerceptionRules.Outcome.WIN, PerceptionRules.outcome("Ｋ．Ｏ． ＷＩＮＮＥＲ"));
    }
}
