package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class ContextEngineTest {
    @Test public void separatesObservedFactsFromInferences() {
        var engine = new ContextEngine();
        engine.frame(0, "player", "オープニング", 0L);
        engine.words(500, 900, "こんにちは", "会話");
        engine.words(600, 900, "", "笑い声");
        String prompt = engine.snapshot(1000).prompt(true);
        String observed = prompt.substring(prompt.indexOf("観測:"), prompt.indexOf("推測:"));
        String inferred = prompt.substring(prompt.indexOf("推測:"));
        assertTrue(observed.contains("許可アプリを表示中"));
        assertFalse(observed.contains("笑い声"));
        assertTrue(inferred, inferred.contains("笑い声らしき音（確信度55）"));
        assertFalse("transcripts are never copied into the situation", prompt.contains("こんにちは"));
    }

    @Test public void holdsForUserSpeechDialogueAndTension() {
        var engine = new ContextEngine();
        engine.userSpeech(1000);
        assertTrue(engine.userSpeaking(1000 + ContextEngine.USER_HOLD_MS - 1));
        assertFalse(engine.userSpeaking(1000 + ContextEngine.USER_HOLD_MS));
        engine.words(5000, 9000, "", "会話");
        assertTrue(engine.mediaDialogue(9000 + ContextEngine.DIALOGUE_HOLD_MS - 1));
        assertFalse(engine.mediaDialogue(9000 + ContextEngine.DIALOGUE_HOLD_MS));
        engine.sound(20000, "音量急増", true, true);
        assertTrue(engine.tense(23000));
        assertFalse(engine.tense(24000));
    }

    @Test public void revisitedContentIsNotNovelAndAppSwitchStartsFresh() {
        var engine = new ContextEngine();
        engine.frame(0, "app", "画面A の内容です", 0L);
        engine.consumed(0);
        engine.frame(1000, "app", "まったく別の画面B", 0xFFFFFFFFL);
        assertEquals(100, engine.snapshot(1000).novelty());
        engine.consumed(1000);
        engine.frame(2000, "app", "画面A の内容です", 0L);
        var back = engine.snapshot(2000);
        assertTrue("A was already seen: " + back.novelty(), back.novelty() < 100);
        engine.frame(3000, "other", "別アプリ", 0L);
        var other = engine.snapshot(3000);
        assertEquals("other", other.app());
        assertTrue(other.has(SceneEvent.Kind.APP_ENTER));
        assertEquals(1, other.fresh().size());
    }

    @Test public void manualActivityIsAFactAndModelGuessesExpire() {
        var engine = new ContextEngine();
        engine.activity("ゲーム", 90, false, 0);
        assertEquals("ゲーム", engine.snapshot(1000).activity());
        assertEquals("自動", engine.snapshot(91001).activity());
        engine.activity("勉強", 100, true, 0);
        var s = engine.snapshot(500000);
        assertEquals("勉強", s.activity());
        assertTrue(s.activityManual());
        assertTrue(s.prompt(false).contains("利用者が指定"));
        engine.clearManual();
        assertEquals("自動", engine.snapshot(500001).activity());
    }

    @Test public void audioVisualCoincidenceRaisesImportance() {
        var alone = new ContextEngine();
        alone.frame(0, "game", "a", 0L);
        alone.consumed(0);
        alone.frame(5000, "game", "a", 0xFFFFFFFFFL);
        int visual = alone.snapshot(5000).importance();
        var both = new ContextEngine();
        both.frame(0, "game", "a", 0L);
        both.consumed(0);
        both.sound(4000, "", true, true);
        both.frame(5000, "game", "a", 0xFFFFFFFFFL);
        var s = both.snapshot(5000);
        assertTrue(s.audioVisual());
        assertTrue(s.importance() > visual);
    }

    @Test public void utteranceCountUsesTheWindow() {
        var engine = new ContextEngine();
        engine.spoke(0);
        engine.spoke(60000);
        assertEquals(2, engine.snapshot(60000).recentUtterances());
        assertEquals(1, engine.snapshot(ContextEngine.WINDOW_MS + 30000).recentUtterances());
        engine.reset();
        assertEquals("pacing survives an app switch", 1, engine.snapshot(ContextEngine.WINDOW_MS + 30000).recentUtterances());
    }
}
