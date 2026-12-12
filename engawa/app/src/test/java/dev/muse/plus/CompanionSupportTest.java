package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class CompanionSupportTest {
    @Test public void budgetCapsCallsPerHourAndIgnoresLocalBusyReplies() {
        var budget = new CallBudget(2);
        assertTrue(budget.allow(0));
        budget.started(0, "a"); budget.finished(100, "b");
        budget.started(1000, "a"); budget.finished(1100, "b");
        assertFalse(budget.allow(2000));
        assertTrue(budget.allow(3600000));
        budget.started(3600000, "a");
        budget.busy();
        assertEquals(2, budget.total());
        assertTrue(budget.summary(3600001).contains("観察 AI 呼び出し 2回"));
    }

    @Test public void backoffDoublesAndIsCapped() {
        var budget = new CallBudget(100);
        long now = 0;
        long previous = 0;
        for (int i = 0; i < 8; i++) {
            budget.started(now, "x");
            budget.failed(now, "AI 接続エラー");
            long wait = budget.backoff(now);
            assertTrue(wait >= previous);
            assertTrue(wait <= 15 * 60000L);
            previous = wait;
            now += wait;
        }
        assertEquals(15 * 60000L, previous);
        assertTrue(budget.summary(now - 1).contains("再試行まで"));
    }

    @Test public void quietCacheExpires() {
        var budget = new CallBudget(10);
        budget.rememberQuiet("app:1:2", 0);
        assertTrue(budget.quiet("app:1:2", 60000));
        assertFalse(budget.quiet("app:1:2", 11 * 60000L));
        assertFalse(budget.quiet("app:9:9", 0));
    }

    @Test public void tokenEstimateTreatsJapaneseAndAsciiDifferently() {
        assertEquals(0, CallBudget.estimateTokens(""));
        assertEquals(5, CallBudget.estimateTokens("こんにちは"));
        assertEquals(3, CallBudget.estimateTokens("hello world"));
    }

    @Test public void traceMasksPersonalDataAndCollapsesQuietTicks() {
        var trace = new DecisionTrace();
        trace.add(new DecisionTrace.Entry(0, "app", "連絡先 a.b@example.com 09012345678", "", "平穏", "変化なし", "", "NONE", "", 0, 0, "", 1));
        var entry = trace.latest(1).get(0);
        assertFalse(entry.events().contains("example.com"));
        assertFalse(entry.events().contains("09012345678"));
        trace.add(new DecisionTrace.Entry(1, "app", "", "", "平穏", "変化なし", "", "NONE", "", 0, 0, "", 1));
        assertEquals(1, trace.size());
        assertEquals(2, trace.latest(1).get(0).repeats());
        trace.add(new DecisionTrace.Entry(2, "app", "", "", "平穏", "変化なし", "act", "SPEAK", "#1", 100, 900, "", 1));
        assertEquals(2, trace.size());
        String text = DecisionTrace.render(trace.latest(1).get(0));
        assertTrue(text, text.contains("推定トークン 100") && text.contains("参照記憶: #1"));
    }

    @Test public void memoryLayersRecencyAndConfidence() {
        assertEquals("エピソード記憶", MemoryRank.layer("episode"));
        assertEquals("意味記憶", MemoryRank.layer("long"));
        assertEquals("関係性記憶", MemoryRank.layer("open"));
        long now = 40L * 86400000L;
        int fresh = MemoryRank.score("episode", "ボス戦", "user", 3, now - 1000, 100, false, "ボス戦", now);
        int old = MemoryRank.score("episode", "ボス戦", "user", 3, now - 35L * 86400000L, 100, false, "ボス戦", now);
        assertTrue(fresh > old);
        int sure = MemoryRank.score("long", "辛い物が好き", "ai", 3, now, 100, false, "辛い物", now);
        int unsure = MemoryRank.score("long", "辛い物が好き", "ai", 3, now, 60, false, "辛い物", now);
        assertTrue(sure > unsure);
        assertEquals(-1, MemoryRank.score("long", "無関係", "user", 5, now, 100, false, "ボス戦", now));
        assertTrue(MemoryRank.score("open", "続きの話題", "user", 1, now, 100, false, "zzz", now) >= 0);
    }

    @Test public void moodLabelsPersistAndTransientEventsDominateBriefly() {
        float[] calm = {.48f, .62f, .68f, .52f, .24f, .48f, .48f, .15f, .25f, .55f};
        assertEquals("平穏", MoodMath.label(calm, null, 0));
        assertEquals("喜び", MoodMath.label(calm, "win", 0));
        assertEquals("集中", MoodMath.label(calm, "focus", 0));
        float[] focused = calm.clone();
        focused[5] = .7f;
        assertEquals("集中", MoodMath.label(focused, null, 0));
        float[] tired = calm.clone();
        tired[8] = .7f;
        assertEquals("眠気", MoodMath.label(tired, null, 0));
        float[] worried = calm.clone();
        worried[4] = .6f;
        assertEquals("心配", MoodMath.label(worried, null, 0));
        assertEquals("悲しみ", MoodMath.label(calm, null, -.6));
        assertTrue(MoodMath.LABELS.containsAll(List.of("平穏", "喜び", "興味", "驚き", "心配", "悲しみ", "集中", "眠気")));
    }

    @Test public void focusRaisesTheBarAndShortLinesAreShortReactions() {
        var engine = new ContextEngine();
        engine.activity("勉強", 100, true, 0);
        engine.frame(0, "notes", "ガウスの法則", 0L);
        var settings = new CompanionPolicy.Settings(45, 0, .5f, false, false);
        int base = CompanionPolicy.speechThreshold(settings);
        var study = CompanionPolicy.decide(engine.snapshot(0), new CompanionPolicy.Proposal("speak", base + 5,
                "電場の向きを一緒に確認しますか", "curious", "", 0, true, -1, "", List.of()), settings);
        assertFalse(study.describe(), study.speaks());
        var free = new ContextEngine();
        free.frame(0, "notes", "ガウスの法則", 0L);
        var reaction = CompanionPolicy.decide(free.snapshot(0), new CompanionPolicy.Proposal("speak", 95, "おお、いいですね",
                "happy", "", 0, true, -1, "", List.of()), settings);
        assertEquals(CompanionPolicy.Action.SHORT_REACTION, reaction.action());
        var question = CompanionPolicy.decide(free.snapshot(0), new CompanionPolicy.Proposal("question", 95,
                "どの部分を整理したいですか？", "none", "", 0, true, -1, "", List.of()), settings);
        assertEquals(CompanionPolicy.Action.QUESTION, question.action());
        var waiting = CompanionPolicy.decide(free.snapshot(0), new CompanionPolicy.Proposal("wait", 10, "", "none", "",
                0, true, -1, "", List.of()), settings);
        assertEquals(CompanionPolicy.Action.WAIT, waiting.action());
    }

    @Test public void sharedHistoryCountsSessionsAndSurvivesBadData() {
        long day = 86400000L;
        var v = SharedHistory.visit(SharedHistory.parse(""), 10 * day);
        assertEquals(1, v.count());
        assertEquals("", SharedHistory.describe(v, 10 * day));
        v = SharedHistory.visit(v, 10 * day + 60000);
        assertEquals("same session", 1, v.count());
        v = SharedHistory.visit(v, 13 * day);
        assertEquals(2, v.count());
        assertTrue(SharedHistory.describe(v, 13 * day).contains("2回目（最初は3日前）"));
        var restored = SharedHistory.parse(SharedHistory.format(v));
        assertEquals(v, restored);
        assertEquals("clock moved back", v, SharedHistory.visit(v, 5 * day));
        assertEquals(0, SharedHistory.parse("broken|x").count());
        assertEquals(0, SharedHistory.parse("3|50|10").count());
    }

    @Test public void staleOrPacedSpeechIsSuppressedButMayStillShowEmotion() {
        var engine = new ContextEngine();
        engine.frame(0, "game", "勝利", 0L);
        var settings = new CompanionPolicy.Settings(45, 0, .5f, false, false);
        var stale = CompanionPolicy.decide(engine.snapshot(0), new CompanionPolicy.Proposal("speak", 95, "やりましたね！勝利です",
                "happy", "", 13000, true, -1, "", List.of()), settings);
        assertFalse(stale.speaks());
        assertEquals("win", stale.emotion());
        var paced = CompanionPolicy.decide(engine.snapshot(0), new CompanionPolicy.Proposal("speak", 95, "やりましたね！勝利です",
                "happy", "", 0, false, 5000, "win", List.of()), settings);
        assertFalse(paced.speaks());
        assertEquals("emotion spacing still applies", "", paced.emotion());
    }
}
