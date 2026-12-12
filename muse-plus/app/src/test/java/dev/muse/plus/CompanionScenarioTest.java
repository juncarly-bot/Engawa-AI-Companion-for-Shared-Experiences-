package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Reproducible JVM scenarios for the observation pipeline (mock model, simulated clock). They replay
 * the same order as MuseOverlay: frame → ContextEngine → gate → model → policy. They do not exercise
 * Android capture, real models or a device.
 */
public class CompanionScenarioTest {
    /** Minimal model stand-in returning the validated fields of ObservationDecision. */
    record Reply(String act, int score, String text, String emotion, String memory) {}

    static final class Harness {
        final ContextEngine engine = new ContextEngine();
        final CallBudget budget = new CallBudget(40);
        final List<CompanionPolicy.Final> results = new ArrayList<>();
        final List<Long> speechTimes = new ArrayList<>();
        final List<String> recent = new ArrayList<>();
        int consults, frames;
        long lastSpokenAt = Long.MIN_VALUE, lastReactionAt = Long.MIN_VALUE;
        String lastReaction = "";
        long gapMs = 60000;
        boolean pastExperience;
        boolean networkDown;
        int frequency = 45;
        String mode = "自動";

        CompanionPolicy.Final frame(long at, String app, String text, long hash, Function<ContextEngine.Situation, Reply> model) {
            frames++;
            engine.frame(at, app, text, hash);
            if (!"自動".equals(mode)) engine.activity(mode, 100, true, at);
            var situation = engine.snapshot(at);
            var gate = CompanionPolicy.gate(situation, budget.allow(at), false, pastExperience, frequency);
            if (!gate.consult()) {
                if (gate.local() != CompanionPolicy.Action.WAIT) engine.consumed(at);
                return null;
            }
            consults++;
            engine.consulted(at);
            budget.started(at, "prompt");
            if (networkDown) { budget.failed(at + 500, "AI 接続エラー"); return null; }
            Reply reply = model.apply(situation);
            budget.finished(at + 500, "{}");
            long answered = at + 500;
            var current = engine.snapshot(answered);
            engine.consumed(answered);
            boolean paced = lastSpokenAt == Long.MIN_VALUE || answered - lastSpokenAt >= gapMs;
            var verdict = CompanionPolicy.decide(current, new CompanionPolicy.Proposal(reply.act(), reply.score(), reply.text(),
                    reply.emotion(), reply.memory(), 500, paced,
                    lastReactionAt == Long.MIN_VALUE ? -1 : answered - lastReactionAt, lastReaction, List.copyOf(recent)),
                    new CompanionPolicy.Settings(frequency, 0, .5f, false, true));
            results.add(verdict);
            if (verdict.speaks()) {
                engine.spoke(answered);
                lastSpokenAt = answered;
                speechTimes.add(answered);
                recent.add(reply.text());
            } else if (!verdict.emotion().isEmpty()) { lastReactionAt = answered; lastReaction = verdict.emotion(); }
            return verdict;
        }

        long spoken() { return results.stream().filter(CompanionPolicy.Final::speaks).count(); }
    }

    private static Reply talkative(ContextEngine.Situation s) {
        return new Reply("speak", 92, "今の展開、気になりますね。ここからどうなるでしょう", "curious", "");
    }

    @Test public void importantGameChangeGetsAReactionWithoutTalkingOverTheGame() {
        var h = new Harness();
        h.mode = "ゲーム";
        h.frame(0, "game", "バトル中 HP 100", 0L, s -> new Reply("wait", 10, "", "none", ""));
        var verdict = h.frame(40000, "game", "勝利！ リザルト", 0xFFFFFFL, s -> {
            assertTrue(s.has(SceneEvent.Kind.OUTCOME));
            assertTrue(s.prompt(false).contains("画面語「勝利」"));
            return new Reply("react", 90, "", "happy", "接戦の末に勝利画面が出た");
        });
        assertNotNull("an outcome must reach the model", verdict);
        assertEquals(CompanionPolicy.Action.EXPRESSION, verdict.action());
        assertEquals("win", verdict.emotion());
        assertTrue(verdict.memoryCandidate());
    }

    @Test public void unchangedScreenNeverCallsTheModelRepeatedlyOrSpeaks() {
        var h = new Harness();
        h.frame(0, "reader", "第3章 静かな朝", 0L, CompanionScenarioTest::talkative);
        int afterFirst = h.consults;
        for (long t = 35000; t <= 30 * 60000L; t += 35000) h.frame(t, "reader", "第3章 静かな朝", 0L, CompanionScenarioTest::talkative);
        // One revisit is allowed after ten minutes on the same screen (existing design); nothing else.
        assertTrue("consults: " + h.consults, h.consults - afterFirst <= 1);
        assertTrue(h.spoken() <= 2);
        assertTrue(h.frames > 50);
    }

    @Test public void neverInterruptsTheUserAndDefersEvidenceUntilTheyStop() {
        var h = new Harness();
        h.frame(0, "game", "ロビー", 0L, s -> new Reply("wait", 0, "", "none", ""));
        h.engine.userSpeech(39000);
        assertNull(h.frame(40000, "game", "ボス戦開始 大きな変化", 0xFFFFFFFFL, CompanionScenarioTest::talkative));
        assertEquals(0, h.spoken());
        // A model answer that arrives while the user talks is converted to silence.
        var situation = h.engine.snapshot(41000);
        var verdict = CompanionPolicy.decide(situation, new CompanionPolicy.Proposal("speak", 95, "がんばって！", "happy", "",
                500, true, -1, "", List.of()), new CompanionPolicy.Settings(45, 0, .5f, false, false));
        assertFalse(verdict.speaks());
        assertTrue(verdict.describe(), verdict.describe().contains("利用者が話している"));
        // After the hold the deferred change is still fresh and is evaluated.
        assertNotNull(h.frame(60000, "game", "ボス戦開始 大きな変化", 0xFFFFFFFFL, CompanionScenarioTest::talkative));
    }

    @Test public void videoWatchingStaysQuietDuringDialogueAndUnderTheCap() {
        var h = new Harness();
        h.mode = "動画";
        h.gapMs = 0;
        long hash = 1;
        for (long t = 0; t < 30 * 60000L; t += 35000) {
            if ((t / 35000) % 3 == 0) h.engine.words(t - 1000, t - 500, "それでどうするの", "会話");
            hash = hash * 6364136223846793005L + 1442695040888963407L;
            h.frame(t, "player", "字幕 " + t, hash, CompanionScenarioTest::talkative);
        }
        for (int i = 0; i < h.speechTimes.size(); i++) {
            long at = h.speechTimes.get(i);
            long inWindow = h.speechTimes.stream().filter(x -> x <= at && at - x <= ContextEngine.WINDOW_MS).count();
            assertTrue("utterances in ten minutes: " + inWindow, inWindow <= CompanionPolicy.utteranceCap("動画"));
        }
        assertTrue("spoke " + h.spoken() + " times in 30 minutes", h.spoken() <= 6);
        assertTrue("dialogue must lower model use: " + h.consults + "/" + h.frames, h.consults < h.frames);
        // A reply that arrives while a line is being spoken in the video becomes silent.
        h.engine.words(40 * 60000L, 40 * 60000L, "待って", "会話");
        var verdict = CompanionPolicy.decide(h.engine.snapshot(40 * 60000L + 500), new CompanionPolicy.Proposal("speak", 95,
                "ここ好きです", "happy", "", 500, true, -1, "", List.of()), new CompanionPolicy.Settings(45, 0, .5f, false, false));
        assertFalse(verdict.speaks());
        assertTrue(verdict.describe(), verdict.describe().contains("再生音の会話中"));
    }

    @Test public void pastSharedExperienceRaisesAttentionAndRanksFirst() {
        long now = 100L * 86400000L;
        String query = "com.example.game ボス 戦";
        int same = MemoryRank.score("episode", "共同体験 / com.example.game / ボス戦で三回目に勝てた", "ai", 2, now - 3600000, 90, false, query, now);
        int other = MemoryRank.score("episode", "共同体験 / com.example.other / ボス戦", "ai", 5, now - 3600000, 90, false, query, now);
        assertTrue(same > other);
        assertTrue(MemoryRank.score("episode", "com.example.game ボス", "ai", 5, now, 90, true, query, now) < 0);
        var base = new ContextEngine();
        base.frame(0, "com.example.game", "タイトル", 0L);
        int without = CompanionPolicy.gate(base.snapshot(0), true, false, false, 45).salience();
        int with = CompanionPolicy.gate(base.snapshot(0), true, false, true, 45).salience();
        assertEquals(without + 10, with);
    }

    @Test public void uncertainOrAutomaticObservationsAreNotProposedAsMemories() {
        var game = new ContextEngine();
        game.activity("ゲーム", 100, true, 0);
        game.frame(0, "game", "画面", 0L);
        var s = game.snapshot(0);
        var settings = new CompanionPolicy.Settings(45, 0, .5f, false, true);
        assertFalse(CompanionPolicy.decide(s, new CompanionPolicy.Proposal("react", 60, "", "happy", "勝ったらしい", 0, true, -1, "", List.of()), settings).memoryCandidate());
        assertTrue(CompanionPolicy.decide(s, new CompanionPolicy.Proposal("react", 88, "", "happy", "勝利画面が出た", 0, true, -1, "", List.of()), settings).memoryCandidate());
        var auto = new ContextEngine();
        auto.frame(0, "game", "画面", 0L);
        assertFalse(CompanionPolicy.decide(auto.snapshot(0), new CompanionPolicy.Proposal("react", 95, "", "happy", "勝利画面", 0, true, -1, "", List.of()), settings).memoryCandidate());
        assertTrue(MemoryRank.label("episode", "ai", 88).contains("AI の推測"));
        assertFalse(MemoryRank.label("long", "user", 100).contains("推測"));
    }

    @Test public void networkFailuresBackOffWithoutCrashingAndRecover() {
        var h = new Harness();
        h.networkDown = true;
        h.frame(0, "game", "開始", 0L, CompanionScenarioTest::talkative);
        assertEquals(1, h.budget.failures());
        assertFalse(h.budget.allow(10000));
        // Salient change during backoff is handled on the device only.
        h.engine.frame(20000, "game", "勝利 リザルト", 0xFFFFFFFFL);
        var gate = CompanionPolicy.gate(h.engine.snapshot(20000), h.budget.allow(20000), false, false, 45);
        assertFalse(gate.consult());
        assertEquals(CompanionPolicy.Action.EXPRESSION, gate.local());
        h.budget.started(40000, "x");
        h.budget.failed(40500, "HTTP 429");
        assertFalse(h.budget.allow(80000));
        assertTrue(h.budget.allow(40500 + 60000));
        h.networkDown = false;
        assertNotNull(h.frame(200000, "game", "次のステージ 新しい敵", 0x0F0F0F0FL, CompanionScenarioTest::talkative));
        assertEquals(0, h.budget.backoff(200600));
    }

    @Test public void missingScreenPermissionDegradesToAudioAndMarksUnknownSources() {
        var engine = new ContextEngine();
        engine.sensor("画面", false, "このウィンドウは撮影できません");
        engine.sound(1000, "再生音あり", true, false);
        engine.sound(2000, "音量急増（効果音等の可能性）", true, true);
        var s = engine.snapshot(2000);
        assertTrue(s.has(SceneEvent.Kind.AUDIO_SPIKE));
        assertTrue(s.tense());
        String prompt = s.prompt(false);
        assertTrue(prompt, prompt.contains("使えない情報源: 画面"));
        assertFalse("audio must not be shared without consent", prompt.contains("音量"));
        assertTrue(s.prompt(true).contains("音量"));
        var gate = CompanionPolicy.gate(s, true, false, false, 45);
        assertTrue(gate.describe(), gate.consult());
    }
}
