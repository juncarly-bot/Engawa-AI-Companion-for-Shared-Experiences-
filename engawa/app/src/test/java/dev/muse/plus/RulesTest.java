package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

public class RulesTest {
    @Test public void viewingSamplesHonorSettingsAndKeepAiIntervalSeparate() {
        assertEquals(10000, Rules.viewingSampleInterval(true, false, "ゲーム", 35000));
        assertEquals(10000, Rules.viewingSampleInterval(true, false, "動画", 35000));
        assertEquals(0, Rules.viewingSampleInterval(false, false, "動画", 35000));
        assertEquals(0, Rules.viewingSampleInterval(true, true, "動画", 90000));
        assertEquals(0, Rules.viewingSampleInterval(true, false, "自動", 35000));
        assertEquals(0, Rules.remainingInterval(12000, 2000, 10000));
        assertEquals(25000, Rules.remainingInterval(12000, 2000, 35000));
    }

    @Test public void idleMotionMovesTowardTheMiddleAndStaysInBounds() {
        assertEquals(38, Rules.restingPosition(20, 100, 18));
        assertEquals(72, Rules.restingPosition(90, 100, 18));
        assertEquals(7, Rules.restingPosition(0, 7, 18));
        assertEquals(0, Rules.restingPosition(7, 7, 18));
    }
    @Test public void offlineAndLocalRejectExternalUrls() {
        assertEquals("127.0.0.1", Rules.endpoint("http://127.0.0.1:8080/v1", true, true).getHost());
        assertThrows(IllegalArgumentException.class,
                () -> Rules.endpoint("https://api.openai.com/v1", true, false));
        assertThrows(IllegalArgumentException.class,
                () -> Rules.endpoint("http://localhost.evil.example/v1", false, true));
        assertThrows(IllegalArgumentException.class,
                () -> Rules.endpoint("http://192.168.1.2/v1", false, false));
        assertThrows(IllegalArgumentException.class,
                () -> Rules.endpoint("https://localhost@api.example.com/v1", true, true));
    }
    @Test public void allowlistIsExplicitAndDenyWins() {
        assertFalse(Rules.permittedPackage("dev.reader", "", ""));
        assertFalse(Rules.permittedPackage("dev.reader.extra", "dev.reader", ""));
        assertTrue(Rules.permittedPackage("dev.reader", "dev.notes, dev.reader", ""));
        assertFalse(Rules.permittedPackage("dev.reader", "dev.reader", "dev.reader"));
        assertFalse(Rules.permittedPackage("dev.wallet", "dev.wallet", ""));
    }
    @Test public void quietHoursWrapAtMidnight() {
        assertTrue(Rules.quiet(23, 22, 7));
        assertTrue(Rules.quiet(3, 22, 7));
        assertFalse(Rules.quiet(7, 22, 7));
        assertFalse(Rules.quiet(12, 22, 7));
        assertFalse(Rules.quiet(12, 0, 0));
    }
    @Test public void modelCanWaitAndDuplicatesAreSuppressed() {
        assertFalse(Rules.maySpeak("wait", 100, 60, "ガウスの法則を確認しますか？", ""));
        assertFalse(Rules.maySpeak("remember", 100, 60, "学習", ""));
        assertFalse(Rules.maySpeak("question", 55, 60, "ガウスの法則を確認しますか？", ""));
        assertFalse(Rules.maySpeak("question", 95, 60, "ガウスの法則を確認しますか？", "ガウスの法則を確認しますか"));
        assertTrue(Rules.maySpeak("question", 95, 60, "ガウスの法則を確認しますか？", "今日は外出しますか"));
    }
    @Test public void reasoningTagsStayHiddenDuringStreaming() {
        assertEquals("", Rules.visibleAnswer("<think>private incomplete"));
        assertEquals("回答", Rules.visibleAnswer("<think>private\nanalysis</think>回答"));
        assertEquals("回答", Rules.visibleAnswer("回答<analysis>private"));
    }
    @Test public void silentReactionsRequireValidActionAndConfidence() {
        assertEquals("surprise", Rules.silentEmotion("react", 80, "surprise"));
        assertEquals("", Rules.silentEmotion("react", 74, "surprise"));
        assertEquals("", Rules.silentEmotion("wait", 90, "surprise"));
        assertEquals("", Rules.silentEmotion("react", 100, "unexpected"));
        assertEquals("win", Rules.emotionEvent("happy"));
        assertEquals("", Rules.emotionEvent("unexpected"));
        assertEquals("win", Rules.speechEmotion(75, "happy"));
        assertEquals("", Rules.speechEmotion(74, "happy"));
    }
    @Test public void silentReactionsAvoidRapidAndRepeatedMotion() {
        assertTrue(Rules.mayReact(1000, 0, "", "win"));
        assertFalse(Rules.mayReact(21000, 1000, "win", "win"));
        assertTrue(Rules.mayReact(61000, 1000, "win", "win"));
        assertFalse(Rules.mayReact(20999, 1000, "win", "sad"));
        assertTrue(Rules.mayReact(21000, 1000, "win", "sad"));
        assertFalse(Rules.mayReact(21000, 1000, "win", ""));
    }
    @Test public void silentPreferenceOnlyAffectsGameAndVideoSpeech() {
        assertTrue(Rules.preferSilent(true, "ゲーム", "speak"));
        assertTrue(Rules.preferSilent(true, "動画", "question"));
        assertFalse(Rules.preferSilent(false, "ゲーム", "speak"));
        assertFalse(Rules.preferSilent(true, "読書", "speak"));
        assertFalse(Rules.preferSilent(true, "ゲーム", "remember"));
    }
    @Test public void automaticActivityNeedsConfidenceAndRespectsManualChoice() {
        assertEquals("ゲーム", Rules.activityMode("自動", "game", 80));
        assertEquals("自動", Rules.activityMode("自動", "video", 79));
        assertEquals("自動", Rules.activityMode("自動", "video", 101));
        assertEquals("自動", Rules.activityMode("自動", "invented", 99));
        assertEquals("読書", Rules.activityMode("読書", "game", 99));
    }
    @Test public void visualObservationRequiresPermissionAndSuitableModel() {
        assertTrue(Rules.visualObservationAllowed(true, "動画", "cloud", false, true, false, true, 10));
        assertFalse(Rules.visualObservationAllowed(false, "動画", "cloud", false, true, false, true, 10));
        assertFalse(Rules.visualObservationAllowed(true, "動画", "cloud", false, false, false, true, 10));
        assertFalse(Rules.visualObservationAllowed(true, "動画", "cloud", true, true, false, true, 10));
        assertTrue(Rules.visualObservationAllowed(true, "ゲーム", "local", true, false, true, false, 10));
        assertFalse(Rules.visualObservationAllowed(true, "勉強", "local", true, false, true, false, 10));
        assertFalse(Rules.visualObservationAllowed(true, "動画", "device", false, true, true, true, 10));
        // A stale pre-0.6 value never enables visual capture.
        assertFalse(Rules.visualObservationAllowed(true, "動画", "embedded", false, true, true, true, 10));
        assertFalse(Rules.visualObservationAllowed(true, "動画", "cloud", false, true, false, true, 120));
    }
    @Test public void continuouslyChangingScreensHaveBoundedDebounce() {
        assertEquals(3500, Rules.observationDelay(1000, 1000));
        assertEquals(2000, Rules.observationDelay(11000, 1000));
        assertEquals(0, Rules.observationDelay(14000, 1000));
    }
    @Test public void unchangedScreenIsRevisitedOnlyAfterDwellInterval() {
        assertFalse(Rules.mayRevisitScreen(599999));
        assertTrue(Rules.mayRevisitScreen(600000));
        assertFalse(Rules.mayRevisitScreen(-1));
    }
    @Test public void scoreChangesAreNotDiscardedAsDuplicateScreens() {
        assertNotEquals(Rules.sceneTextHash("SCORE 10"), Rules.sceneTextHash("SCORE 11"));
        assertEquals(Rules.sceneTextHash("SCORE   10"), Rules.sceneTextHash(" SCORE 10 "));
    }
    @Test public void japaneseMemorySearchUsesSharedFragments() {
        assertTrue(Rules.relevance("前に学んだガウスの法則", "ガウスの法則を復習") > 2);
        assertEquals(0, Rules.relevance("量子力学", "写真撮影"));
    }
    @Test public void sharedExperienceAppMatchIsExact() {
        assertEquals(20, Rules.sharedAppBonus("com.example.game 勝利", "共同体験 / com.example.game / 勝利"));
        assertEquals(0, Rules.sharedAppBonus("com.example.game 勝利", "com.example.game2 / 勝利"));
        assertEquals(0, Rules.sharedAppBonus("普通の会話", "普通の会話"));
    }
    @Test public void toolParserRejectsDangerousUnknownAndAmbiguousActions() throws Exception {
        assertEquals(1, Rules.checkedTools("{\"steps\":[{\"tool\":\"volume\",\"arg\":\"down\"}]}").length());
        for (String raw : new String[]{
                "{\"steps\":[{\"tool\":\"send_message\",\"arg\":\"hello\"}]}",
                "{\"steps\":[{\"tool\":\"click\",\"arg\":\"Pay\"}]}",
                "{\"steps\":[{\"tool\":\"launch\",\"arg\":\"YouTube or Chrome\"}]}",
                "{\"steps\":[{\"tool\":\"timer\",\"arg\":\"0\"}]}",
                "{\"steps\":[{\"tool\":\"home\"},{\"tool\":\"home\"},{\"tool\":\"home\"},{\"tool\":\"home\"},{\"tool\":\"home\"}]}"
        }) assertThrows(Exception.class, () -> Rules.checkedTools(raw));
    }
}
