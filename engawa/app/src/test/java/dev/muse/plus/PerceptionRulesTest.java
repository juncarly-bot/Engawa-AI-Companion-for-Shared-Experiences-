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
                "VICTORY", "mission complete", "KNOCKOUT WINNER", "NEW RECORD", "LEVEL UP", "フルコンボ 撃破"})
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

    @Test public void bothMarkersOnOneScreenAreContradictory() {
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("WINNER ... GAME OVER"));
        assertTrue(PerceptionRules.conflict("WINNER / GAME OVER", ""));
    }

    @Test public void speechOppositeToTheScreenIsAConflict() {
        assertTrue(PerceptionRules.conflict("STAGE CLEAR! WINNER", "ああ、負けた…"));
        assertTrue(PerceptionRules.conflict("GAME OVER 敗北", "やった、勝った！"));
        assertFalse(PerceptionRules.conflict("STAGE CLEAR! WINNER", "やった、勝った！"));
        assertFalse(PerceptionRules.conflict("GAME OVER 敗北", "負けちゃった"));
        assertFalse(PerceptionRules.conflict("今日の天気 晴れ", "負けた 勝った"));
    }

    @Test public void tearsOfJoyIsNotAHardConflict() {
        // Phase 7: victory + crying (no cheering) is a plausible "moved / tears of joy" moment, not a contradiction.
        assertTrue(PerceptionRules.tearsOfJoy("STAGE CLEAR! WINNER", List.of("泣き声")));
        assertFalse("win with cheering is a plain win", PerceptionRules.tearsOfJoy("STAGE CLEAR! WINNER", List.of("歓声", "拍手")));
        assertFalse("win with crying and cheering is not isolated crying",
                PerceptionRules.tearsOfJoy("STAGE CLEAR! WINNER", List.of("泣き声", "歓声")));
        assertFalse("defeat with crying is consistent sadness", PerceptionRules.tearsOfJoy("GAME OVER", List.of("泣き声")));
        assertFalse(PerceptionRules.tearsOfJoy("今日の天気 晴れ", List.of("泣き声")));
        assertFalse("audio alone never makes a conflict", PerceptionRules.conflict("STAGE CLEAR! WINNER", ""));
        assertFalse("loss with ambient cheering is not a hard contradiction", PerceptionRules.conflict("GAME OVER", ""));
    }

    @Test public void compactNormalisesWidthSpacingAndPunctuation() {
        assertEquals("STAGECLEAR", PerceptionRules.compact(" stage  clear! "));
        assertEquals("KO", PerceptionRules.compact("Ｋ．Ｏ．"));
        assertEquals("STAGE CLEAR", PerceptionRules.spaced(" stage  clear! "));
        assertEquals(PerceptionRules.Outcome.WIN, PerceptionRules.outcome("Ｋ．Ｏ． ＷＩＮＮＥＲ"));
    }
}
