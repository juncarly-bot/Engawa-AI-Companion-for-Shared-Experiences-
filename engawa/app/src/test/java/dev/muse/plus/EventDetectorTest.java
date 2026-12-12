package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class EventDetectorTest {
    private static boolean has(List<SceneEvent> events, SceneEvent.Kind kind) {
        return events.stream().anyMatch(e -> e.kind() == kind);
    }

    @Test public void firstFrameEntersAppAndUnchangedFrameIsStatic() {
        var d = new EventDetector();
        assertTrue(has(d.frame(0, "game", "スコア 10", 0L), SceneEvent.Kind.APP_ENTER));
        List<SceneEvent> same = d.frame(35000, "game", "スコア  10", 0L);
        assertEquals(1, same.size());
        assertEquals(SceneEvent.Kind.STATIC, same.get(0).kind());
    }

    @Test public void numbersInSameLayoutAreEventsButPlayerClocksAreNot() {
        var d = new EventDetector();
        d.frame(0, "game", "スコア 120 残り 3", 0L);
        var score = d.frame(1000, "game", "スコア 150 残り 3", 0L);
        assertTrue(has(score, SceneEvent.Kind.NUMBER_CHANGE));
        assertEquals("数値 120→150", score.stream().filter(e -> e.kind() == SceneEvent.Kind.NUMBER_CHANGE).findFirst().orElseThrow().detail());
        var video = new EventDetector();
        video.frame(0, "player", "再生中 12:34 / 45:00", 0L);
        var clock = video.frame(1000, "player", "再生中 12:35 / 45:00", 0L);
        assertFalse(has(clock, SceneEvent.Kind.NUMBER_CHANGE));
        assertTrue(clock.stream().allMatch(e -> e.importance() <= 10));
    }

    @Test public void outcomeWordIsObservedOnceAndItsMeaningIsNotCertain() {
        var d = new EventDetector();
        d.frame(0, "game", "バトル中", 0L);
        var win = d.frame(1000, "game", "勝利！ 報酬を受け取る", 0xFFFFFL);
        SceneEvent outcome = win.stream().filter(e -> e.kind() == SceneEvent.Kind.OUTCOME).findFirst().orElseThrow();
        assertTrue(outcome.observed());
        assertTrue(outcome.confidence() < 75);
        assertTrue(outcome.importance() >= 70);
        assertFalse(has(d.frame(2000, "game", "勝利！ 報酬を受け取った", 0xFFFFFL), SceneEvent.Kind.OUTCOME));
        assertTrue(has(win, SceneEvent.Kind.SCENE_CHANGE));
    }

    @Test public void longDwellIsReportedOnceUntilTheScreenChanges() {
        var d = new EventDetector();
        d.frame(0, "reader", "第1章", 0L);
        int dwell = 0;
        for (long t = 35000; t <= 30 * 60000L; t += 35000)
            if (has(d.frame(t, "reader", "第1章", 0L), SceneEvent.Kind.LONG_DWELL)) dwell++;
        assertEquals(1, dwell);
    }

    @Test public void audioCuesAndRecognitionAreSeparatedAndUncertain() {
        var d = new EventDetector();
        assertTrue(has(d.sound(0, "音量急増（効果音等の可能性）", true, true), SceneEvent.Kind.AUDIO_SPIKE));
        assertTrue(has(d.sound(0, "音量低下（無音または取得不能）", false, false), SceneEvent.Kind.AUDIO_SILENCE));
        var speech = d.words(0, "こんにちは", "会話");
        assertTrue(has(speech, SceneEvent.Kind.MEDIA_DIALOGUE));
        assertFalse(speech.get(0).observed());
        var laugh = d.words(0, "", "笑い声");
        assertTrue(has(laugh, SceneEvent.Kind.AUDIO_EVENT));
        assertFalse(has(laugh, SceneEvent.Kind.MEDIA_DIALOGUE));
        assertTrue(d.words(0, "", "").isEmpty());
        assertTrue(has(d.words(0, "", "音楽"), SceneEvent.Kind.MUSIC));
    }
}
