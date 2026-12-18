package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 8 item 4: co-viewing speech review (body-only, repetition, interruption guard, shared memory). */
public class CoViewingDirectorTest {
    private static AutonomyTypes.Decision decision(String action, String text, String intent, String emotion, String animation,
                                                   double score, List<String> memory) {
        return new AutonomyTypes.Decision("t1", 100.0, "s1", action, true, "CHAT_DELIVERED", List.of("ok"), text, "",
                emotion, animation, intent, "topic", .7, .8, score, .5, .2, .3, 0, 0, false, false, "", memory, "",
                List.of(), false, false, "ENGAGED", false, false, List.of(), List.of(), List.of());
    }

    private static CoViewingDirector.Context ctx(String activity) {
        return new CoViewingDirector.Context(activity, "", false, false, false, false, false, false);
    }

    private static AutonomyTypes.Decision speak(String text) {
        return decision("SPEAK", text, "opinion_form", "happy", "explain", .82, List.of());
    }

    @Test public void repeatedOpeningAndNearDuplicateBecomeBodyOnly() {
        var director = new CoViewingDirector();
        director.record(1_000_000, "あら、ゲームオーバーですの", "ゲーム");
        var repeat = director.review(1_060_000, speak("あら、ゲームオーバーですの"), ctx("ゲーム"));
        assertEquals("COVIEW_REPEAT_OPENING", repeat.code());
        assertTrue(repeat.adjusted());
        assertEquals("BODY_GESTURE", repeat.decision().action());
        assertFalse(repeat.decision().voiceAllowed());
        assertTrue(repeat.decision().text().isEmpty());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(repeat.decision().animation()));

        director.reset();
        director.record(1_000_000, "前回と同じ12000点というのが悔しいですわ", "ゲーム");
        var similar = director.review(1_090_000, speak("前回と同じ12000点というのが悔しいですね"), ctx("ゲーム"));
        assertTrue("same opening or similarity: " + similar.code(),
                "COVIEW_REPEAT_OPENING".equals(similar.code()) || "COVIEW_REPEAT_TEXT".equals(similar.code()));
        assertEquals("BODY_GESTURE", similar.decision().action());

        var fresh = director.review(1_100_000, speak("今の連続技は見事でしたわ"), ctx("ゲーム"));
        assertEquals("COVIEW_KEEP", fresh.code());
        assertEquals("SPEAK", fresh.decision().action());
    }

    @Test public void repetitionExpiresAfterTheWindow() {
        var director = new CoViewingDirector();
        director.record(1_000, "あら、ゲームオーバーですの", "ゲーム");
        assertEquals("COVIEW_REPEAT_OPENING", director.review(2_000, speak("あら、ゲームオーバーですの"), ctx("ゲーム")).code());
        var later = director.review(1_000 + CoViewingDirector.REPEAT_WINDOW_MS + 1, speak("あら、ゲームオーバーですの"), ctx("ゲーム"));
        assertEquals("COVIEW_KEEP", later.code());
    }

    @Test public void interruptionGuardAndUserReplies() {
        var director = new CoViewingDirector();
        var d = speak("この展開は見事ですわ");
        var dialogue = new CoViewingDirector.Context("動画", "", false, true, false, false, false, false);
        var guarded = director.review(1000, d, dialogue);
        assertEquals("COVIEW_INTERRUPT_GUARD", guarded.code());
        assertEquals("BODY_GESTURE", guarded.decision().action());
        var outcome = new CoViewingDirector.Context("動画", "win", true, true, false, false, false, false);
        assertEquals("COVIEW_KEEP", director.review(1000, d, outcome).code());
        var tense = new CoViewingDirector.Context("動画", "", false, false, true, false, false, false);
        assertEquals("COVIEW_INTERRUPT_GUARD", director.review(1000, d, tense).code());
        var userSpeaking = new CoViewingDirector.Context("動画", "", false, false, false, true, false, false);
        assertEquals("COVIEW_INTERRUPT_GUARD", director.review(1000, d, userSpeaking).code());
        var reply = new CoViewingDirector.Context("動画", "", false, true, true, true, true, false);
        var kept = director.review(1000, d, reply);
        assertEquals("COVIEW_USER_REPLY", kept.code());
        assertFalse(kept.adjusted());
        assertSame(d, kept.decision());
        var quiet = new CoViewingDirector.Context("動画", "", false, false, false, false, false, true);
        assertEquals("COVIEW_QUIET_BODY", director.review(1000, d, quiet).code());
    }
    @Test public void readingAndStudyPreferTheBodyUnlessItIsAQuestionOrSharedMemory() {
        var director = new CoViewingDirector();
        var association = decision("SPEAK", "あの灯台の場面を思い出しますわ", "association", "curious", "explain", .9, List.of());
        assertEquals("COVIEW_BODY_ONLY", director.review(1000, association, ctx("読書")).code());
        assertEquals("COVIEW_BODY_ONLY", director.review(1000, association, ctx("勉強")).code());
        var question = decision("QUESTION", "この先はどうなるのでしょう", "question", "curious", "interesting", .75, List.of());
        assertEquals("COVIEW_KEEP", director.review(1000, question, ctx("読書")).code());
        var memory = decision("SPEAK", "前に見た港の場面と重なりますわ", "resurface", "curious", "explain", .8, List.of("mem_1"));
        var readingMemory = director.review(1000, memory, ctx("読書"));
        assertEquals("COVIEW_KEEP", readingMemory.code());
        assertTrue(readingMemory.memoryBacked());
        assertEquals("COVIEW_BODY_ONLY", director.review(1000, memory, ctx("勉強")).code());
        var outcome = new CoViewingDirector.Context("読書", "win", true, false, false, false, false, false);
        var keptOutcome = director.review(1000, speak("やった、勝ちましたわ"), outcome);
        assertEquals("COVIEW_KEEP", keptOutcome.code());
    }

    @Test public void shortReactionsWithoutMemoryAreBodyOnlyAndMemoryRemarksStay() {
        var director = new CoViewingDirector();
        var shortReaction = decision("SHORT_REACTION", "すごいですわ", "react", "happy", "nod", .70, List.of());
        var body = director.review(1000, shortReaction, ctx("ゲーム"));
        assertEquals("COVIEW_BODY_ONLY", body.code());
        assertEquals("BODY_GESTURE", body.decision().action());
        assertEquals("既存の有効なアニメーションを維持", "nod", body.decision().animation());
        var shortWithMemory = decision("SHORT_REACTION", "あの時の港口ですわ", "resurface", "happy", "nod", .70, List.of("mem_9"));
        var kept = director.review(1000, shortWithMemory, ctx("ゲーム"));
        assertEquals("COVIEW_KEEP", kept.code());
        assertTrue(kept.memoryBacked());
        assertTrue(kept.detail().contains("記憶"));
        var speak = speak("静かな夜の灯台がきれいですわ");
        assertEquals("COVIEW_KEEP", director.review(1000, speak, ctx("動画")).code());
    }

    @Test public void missingAnimationFallsBackToAShippedClipAndDisabledKeepsEverything() {
        var director = new CoViewingDirector();
        var blank = decision("SHORT_REACTION", "おお", "react", "sad", "", .5, List.of());
        var body = director.review(1000, blank, ctx("動画"));
        assertEquals("COVIEW_BODY_ONLY", body.code());
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(body.decision().animation()));
        var off = new CoViewingDirector(false);
        off.record(1, "あら、ゲームオーバーですの", "ゲーム");
        var kept = off.review(2000, speak("あら、ゲームオーバーですの"), ctx("ゲーム"));
        assertEquals("COVIEW_KEEP", kept.code());
        assertTrue(kept.decision().emitsText());
        off.record(1, "あら、ゲームオーバーですの", null);
        for (int i = 0; i < 40; i++) off.record(2 + i, "別の言葉" + i, "ゲーム");
        assertTrue("bounded history", off.spokenCount() <= CoViewingDirector.MAX_SPOKEN);
        assertNull(director.review(1000, null, ctx("動画")).decision());
    }

    @Test public void normalisationAndSimilarityHelpers() {
        assertEquals("あらゲームオーバーですの", CoViewingDirector.normalize("あら、ゲームオーバーですの！ "));
        assertEquals("あらゲームオーバ", CoViewingDirector.opening("あらゲームオーバーですの"));
        assertEquals(1.0, CoViewingDirector.similarity("あいうえお", "あいうえお"), 1e-9);
        assertTrue(CoViewingDirector.similarity("灯台の場面を思い出す", "灯台の場面を思い出した") >= CoViewingDirector.REPEAT_SIMILARITY);
        assertEquals(0.0, CoViewingDirector.similarity("", "x"), 1e-9);
    }
}
