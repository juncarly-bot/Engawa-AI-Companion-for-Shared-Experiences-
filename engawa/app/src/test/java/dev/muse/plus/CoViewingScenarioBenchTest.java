package dev.muse.plus;

import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 8 items 4/5 (JVM, virtual 31 minutes): co-viewing director over game/video/reading/study scenes with
 * scripted proactive decisions (fresh, repeated opening, short reaction, memory-backed, interruption, quiet, user
 * reply). No API call is made; review latency and suppression counts are recorded. The real-time Android 15 trial is
 * CoViewingProductDeviceTest (same 31-minute scene cycle).
 */
public class CoViewingScenarioBenchTest {
    private static AutonomyTypes.Decision decision(String action, String text, String intent, String emotion,
                                                   double score, List<String> memory) {
        return new AutonomyTypes.Decision("t", 1.0, "s", action, true, "CHAT_DELIVERED", List.of("ok"), text, "",
                emotion, "nod", intent, "topic", .7, .8, score, .5, .2, .3, 0, 0, false, false, "", memory, "",
                List.of(), false, false, "ENGAGED", false, false, List.of(), List.of(), List.of());
    }

    private static final String[] TEXTS = {"静かな夜の灯台がきれいですわ", "ミナの決断に胸が熱くなりました",
            "この港の場面は忘れられません", "音楽の入り方がとても印象的でした", "次の話が待ち楽しみですわ",
            "トウマの選択は勇敢でしたね", "海の色が場面ごとに変わりますわ", "灯台の明かりが希望のように見えました"};

    @Test public void thirtyOneMinuteDirectorBench() {
        var director = new CoViewingDirector();
        long now = 1_000_000;
        int frames = 620, decisions = 0, spoken = 0, bodyOnly = 0, repeat = 0, interrupt = 0, memoryKept = 0;
        int userReplies = 0, quietKeep = 0;
        long totalNs = 0, maxNs = 0;
        for (int i = 0; i < frames; i++) {
            now += 3000;
            if (i % 2 != 0) continue;
            int phase = (i / 20) % 4;
            String activity = phase == 0 ? "ゲーム" : phase == 1 ? "動画" : phase == 2 ? "読書" : "勉強";
            boolean dialogue = phase == 1 && i % 20 == 2, tense = phase == 1 && i % 20 == 6;
            boolean outcome = phase == 0 && i % 20 == 4;
            decisions++;
            var ctx = new CoViewingDirector.Context(activity, outcome ? "win" : "none", outcome, dialogue, tense,
                    false, false, false);
            AutonomyTypes.Decision d;
            if (i % 40 == 0) d = decision("SPEAK", "あら、ゲームオーバーですの", "react", "happy", .82, List.of());
            else if (i % 40 == 4) d = decision("SPEAK", "あら、ゲームオーバーですの", "react", "happy", .82, List.of());
            else if (phase == 2 || phase == 3) {
                d = i % 16 == 0
                        ? decision("SPEAK", "前に見た港の場面と重なりますわ " + activity, "resurface", "curious", .8, List.of("mem_1"))
                        : decision("SPEAK", "静かな読書の時間もいいですわ " + i, "association", "curious", .72, List.of());
            } else if (i % 12 == 6) d = decision("SHORT_REACTION", "すごいですわ", "react", "happy", .70, List.of());
            else d = decision("SPEAK", TEXTS[(i / 2) % TEXTS.length], "opinion_form", "happy", .82, List.of());
            long t0 = System.nanoTime();
            var review = director.review(now, d, ctx);
            long ns = System.nanoTime() - t0;
            totalNs += ns;
            maxNs = Math.max(maxNs, ns);
            if (review.adjusted()) {
                switch (review.code()) {
                    case "COVIEW_REPEAT_OPENING", "COVIEW_REPEAT_TEXT" -> repeat++;
                    case "COVIEW_INTERRUPT_GUARD" -> interrupt++;
                    case "COVIEW_QUIET_BODY" -> { }
                    default -> bodyOnly++;
                }
            } else if (review.decision().emitsText()) {
                spoken++;
                director.record(now, review.decision().text(), activity);
                if (review.memoryBacked()) memoryKept++;
            }
            if (i % 100 == 0) {
                var reply = new CoViewingDirector.Context("動画", "", false, true, true, true, true, false);
                var kept = director.review(now, d, reply);
                assertEquals("COVIEW_USER_REPLY", kept.code());
                assertSame(d, kept.decision());
                userReplies++;
            }
            if (i % 120 == 60) {
                var silent = new CoViewingDirector.Context("動画", "", false, false, false, false, false, true);
                var kept = director.review(now, d, silent);
                if ("COVIEW_QUIET_BODY".equals(kept.code()) && "BODY_GESTURE".equals(kept.decision().action())) quietKeep++;
            }
        }
        double meanUs = totalNs / 1000.0 / Math.max(1, decisions), maxUs = maxNs / 1000.0;
        System.out.println(String.format(Locale.ROOT,
                "EngawaPhase8 coviewing_bench frames=%d decisions=%d spoken=%d bodyOnly=%d repeatSuppressed=%d interruptGuards=%d quietBody=%d memoryBackedKept=%d userRepliesUnchanged=%d meanUs=%.3f maxUs=%.3f modelCalls=0 apiCostUsd=0.0",
                frames, decisions, spoken, bodyOnly, repeat, interrupt, quietKeep, memoryKept, userReplies, meanUs, maxUs));
        assertTrue("some speech kept: " + spoken, spoken > 0);
        assertTrue("reading/study body-only: " + bodyOnly, bodyOnly > 0);
        assertTrue("repeated opening/text suppressed: " + repeat, repeat > 0);
        assertTrue("interruption guards: " + interrupt, interrupt > 0);
        assertTrue("memory-backed remarks kept: " + memoryKept, memoryKept > 0);
        assertEquals("user reply checks unchanged", 7, userReplies);
        assertEquals("every quiet check becomes body gesture", 5, quietKeep);
        assertTrue("review latency mean " + meanUs + " us", meanUs < 1000);
        assertTrue("review latency max " + maxUs + " us", maxUs < 20000);
        assertTrue("director history bounded", director.spokenCount() <= CoViewingDirector.MAX_SPOKEN);
    }
}
