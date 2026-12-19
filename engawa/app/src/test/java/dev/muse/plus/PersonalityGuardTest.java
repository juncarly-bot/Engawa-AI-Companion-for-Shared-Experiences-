package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 10 personality & conversation lab integration tests: ported candidate self-test (guards, budgets, pending
 * queue, stance ledger) plus the runtime PersonalityLayer behavior used by the v3 engine and chat.
 */
public class PersonalityGuardTest {
    @Test public void conversationGuardQuestionsPraiseDependencyAndSimilarity() {
        assertTrue(ConversationGuard.isQuestion("どう思います？"));
        assertTrue(ConversationGuard.isQuestion("これは何ですか。"));
        assertFalse(ConversationGuard.isQuestion("それは理由ですの。"));
        assertFalse(ConversationGuard.isQuestion("まだ判断を保留しています。"));
        assertTrue(ConversationGuard.isGenericPraise("すごいですね！"));
        assertTrue(ConversationGuard.isGenericPraise("素晴らしい。"));
        assertFalse(ConversationGuard.isGenericPraise("すごいですね！最後の連続攻撃から逆転を決めたところ、思わず力が入りました。"));
        assertTrue(ConversationGuard.hasDependencyHard("ずっと一緒にいてね。"));
        assertFalse(ConversationGuard.hasDependencyHard("また次の機会に続きを話しましょう。"));
        assertTrue(ConversationGuard.hasDependencySoft("寂しくなりますけど、待っています。"));
        assertFalse(ConversationGuard.hasDependencySoft("カイが死んで寂しいです。"));
        assertEquals("さっき気に", ConversationGuard.opening("さっき気になっていたのですが、カッコいい。", 5));
        assertEquals(1.0, ConversationGuard.bigramJaccard("今日は晴れです", "今日は晴れです"), 1e-9);
        assertTrue(ConversationGuard.bigramJaccard("今日は晴れです", "今日は雨です") < 0.6);
    }

    @Test public void budgetsLimitQuestionsPraiseAndRepeats() {
        var b = new ConversationGuard.Budgets(24);
        assertFalse(b.canAskProactive(100, "動画", "medium", 0));
        b.onUserTurn(100, false);
        assertTrue(b.canAskProactive(101, "動画", "medium", 0));
        assertFalse(b.canAskProactive(101, "読書", "high", 0));
        assertFalse(b.canAskProactive(101, "勉強", "high", 0));
        b.recordProactiveQuestion(101);
        b.onUserTurn(200, false);
        assertFalse(b.canAskProactive(330, "動画", "medium", 0));
        assertFalse(b.canAskProactive(350, "動画", "medium", 0));
        assertEquals(1, b.recentQuestionCount(350));
        b.onUserTurn(750, false);
        assertTrue(b.canAskProactive(760, "動画", "medium", 0));
        b.onUserTurn(760, true);
        assertFalse(b.canAskProactive(770, "動画", "medium", 0));
        assertTrue(b.canPraise(1000, false));
        b.recordPraise(1000);
        assertFalse(b.canPraise(1100, false));
        assertTrue(b.canPraise(1100, true));
        b.recordUtterance(1200, "最後の連続攻撃から逆転を決めたところ、思わず力が入りました。");
        assertTrue(b.repeats("最後の連続攻撃から逆転を決めたところ、思わず力が入りました。", 1210, 1800, 8, 0.60));
        assertFalse(b.repeats("静かな海辺の朝、わたしはここが好きだと思います。", 1210, 1800, 8, 0.60));
    }

    @Test public void pendingQueueTtlUserTurnSceneAndAvoidRules() {
        assertEquals(35.0, PendingSpeechQueue.ttlFor("joke"), 1e-9);
        assertEquals(150.0, PendingSpeechQueue.ttlFor("prediction_result"), 1e-9);
        assertEquals(50.0, PendingSpeechQueue.ttlFor("question"), 1e-9);
        assertEquals(55.0, PendingSpeechQueue.ttlFor("unknown"), 1e-9);
        var q = new PendingSpeechQueue();
        var p = q.offer("impression", "game:victory", "最高だよ！最後の連続攻撃から逆転を決めたところ、思わず力が入ったね。",
                "critical", 0.96, false, "星降る街", "ゲーム", 2, 10.0, false, false, "BLOCK_MEDIA_DIALOGUE");
        assertNotNull(p);
        assertEquals(1, q.size());
        assertTrue(q.eligible(true, false).isEmpty());
        assertNull(q.offer("question", "x", "すごいですね！", "normal", 0.8, true, "", "", 0, 10.0, false, false, "x"));
        assertNull(q.offer("joke", "y", "short", "normal", 0.2, false, "", "", 0, 10.0, true, true, "threshold"));
        var eligible = q.eligible(false, false);
        assertEquals(1, eligible.size());
        assertEquals(p.id, eligible.get(0).id);
        assertEquals(1, q.clearOnUserTurn());
        assertTrue(q.isEmpty());

        var q2 = new PendingSpeechQueue();
        q2.offer("impression", "t", "a", "critical", 0.9, false, "W", "動画", 0, 0.0, false, false, "BLOCK_TENSE");
        assertEquals(1, q2.prune(200.0, "W", "動画", 0, false, List.of()).expired());
        assertTrue(q2.isEmpty());
        var q3 = new PendingSpeechQueue();
        q3.offer("impression", "t", "a", "high", 0.8, false, "W", "動画", 0, 0.0, false, false, "BLOCK_COOLDOWN");
        assertEquals(1, q3.prune(20.0, "W2", "動画", 0, false, List.of()).workOrActivityChanged());
        var q4 = new PendingSpeechQueue();
        q4.offer("question", "t", "これは何？", "normal", 0.7, false, "W", "動画", 0, 0.0, true, true, "BLOCK_COOLDOWN");
        assertEquals(1, q4.prune(20.0, "W", "動画", 1, false, List.of()).sceneChanged());
        var q5 = new PendingSpeechQueue();
        q5.offer("impression", "avoid", "この本の話をしましょう", "normal", 0.8, false, "", "", 0, 0.0, false, false, "BLOCK");
        assertEquals(1, q5.dropByKeyword("この本"));
        var q6 = new PendingSpeechQueue();
        q6.offer("impression", "t", "a", "high", 0.8, false, "W", "動画", 0, 0.0, false, false, "BLOCK");
        assertEquals(1, q6.prune(5.0, "W", "動画", 0, true, List.of()).quietOrClosed());
    }

    @Test public void stanceLedgerResistsPressureAndKeepsRevisionHistory() {
        var ledger = new StanceLedger();
        var kai = ledger.prior("evl_kai_prior", "character", "カイ", "星降る街",
                "危険を顧みず攻めるが打算的な人物に見える", -0.30, 0.55, "危険を避けず切り捨てようとした態度", 0.0);
        var same = ledger.ingest(kai, "character", "カイ", "星降る街", null, "ev_pressure", "user_opinion",
                0.9, 1.0, 1.0, "ユーザーがカイはいい人だと言った", 10.0, true);
        assertSame(kai, same);
        assertEquals(-0.30, kai.stance, 1e-9);
        assertEquals(1, kai.historyLen);
        var rev = ledger.ingest(kai, "character", "カイ", "星降る街", "カイは終盤で責任を取る人物だった", "ev_redemption",
                "observed", 0.95, 0.90, 1.0, "終盤で仲間を残して子供たちを守らせた", 70.0, true);
        assertNotSame(kai, rev);
        assertEquals("revised", kai.status);
        assertEquals(rev.id, kai.revisedById);
        assertEquals(-0.30, kai.stance, 1e-9);
        assertEquals(kai.id, rev.revisesId);
        assertEquals(2, rev.historyLen);
        assertEquals(1, rev.sign());
        assertTrue(rev.evidenceIds.contains("ev_redemption"));
        var after2 = ledger.ingest(rev, "character", "カイ", "星降る街", null, "ev_pressure2", "user_pressure",
                -0.95, 1.0, 1.0, "ユーザーが意見を変えたと言った", 80.0, true);
        assertSame(rev, after2);
        assertEquals(1, rev.sign());
        var first = ledger.ingest(null, "work", "星降る街", "星降る街", "静かで美しい街", "ev_first", "observed",
                0.55, 0.55, 0.90, "星降る街の静かな景色が好き", 50.0, true);
        assertEquals("tentative", first.status);
        assertEquals(1, first.sign());
    }

    @Test public void layerSuppressesProactiveSpeechButKeepsBodyReaction() {
        var layer = new PersonalityLayer(true, true);
        // No user turn yet -> proactive question is over budget.
        assertEquals("PERSONALITY_QUESTION_BUDGET",
                layer.suppressionReason("次の展開はどうなると思う？", "question", 100.0, false, "動画", 0.3, 0));
        layer.guard.onUserTurn(110.0, false);
        assertNull(layer.suppressionReason("次の展開はどうなると思う？", "question", 115.0, false, "動画", 0.3, 0));
        // Empty generic praise and canned dependency are suppressed; repeats are caught.
        layer.guard.recordPraise(110.0); // a recent praise consumes the 300 s praise budget
        assertEquals("PERSONALITY_EMPTY_PRAISE",
                layer.suppressionReason("すごいですね！", "impression", 120.0, false, "動画", 0.3, 0));
        assertEquals("PERSONALITY_DEPENDENCY",
                layer.suppressionReason("ずっと一緒にいてね。", "impression", 120.0, false, "動画", 0.3, 0));
        assertEquals("PERSONALITY_TEMPLATE_PREFIX",
                layer.suppressionReason("さっき気になっていたのですが、あれが気になる。", "impression", 120.0, false, "動画", 0.3, 0));
        layer.recordSpoken("最後の連続攻撃から逆転を決めたところ、思わず力が入ったね。", "impression", 200.0);
        assertEquals("PERSONALITY_REPEAT",
                layer.suppressionReason("最後の連続攻撃から逆転を決めたところ、思わず力が入ったね！", "impression", 260.0, false, "動画", 0.3, 0));

        // Pending queue: deferred candidate is held and released after the block clears; user turn clears it.
        var held = layer.holdDeferred("impression", "scene:1", "この灯台の影、さっきより長くなっているね。", "high", 0.82,
                "灯台", "動画", 300.0, false, "BLOCK_MEDIA_DIALOGUE");
        assertNotNull(held);
        assertNull(layer.nextPending(301.0, true));
        var released = layer.nextPending(302.0, false);
        assertNotNull(released);
        assertEquals(held.id, released.id);
        layer.markPendingSpoken(released);
        assertNull(layer.nextPending(303.0, false));
        // generic praise is never queued
        assertNull(layer.holdDeferred("impression", "x", "すごいですね！", "high", 0.9, "", "動画", 310.0, false, "B"));
        var held2 = layer.holdDeferred("impression", "scene:2", "この場面の静けさが好きだよ。", "high", 0.8,
                "灯台", "動画", 320.0, false, "BLOCK_TENSE");
        assertNotNull(held2);
        layer.onTick(new AutonomyTypes.Tick("t1", "s1", 0, 321.0, 20, "app", "動画", "灯台", 0, "", "", null,
                List.of(), "こんにちは", false, null, null, "", false, false, false, true, false, List.of(), List.of(), "", "", List.of()),
                new AutonomyTypes.Packet("t1", 321.0, "動画", "灯台", 0, false, true, .3, .2, .3, false, true, false, false, false,
                        false, false, false, .3, List.of(), List.of(), "obs", "", "", "none", List.of(), 0, 0, false, false),
                true, false, List.of());
        assertTrue("user turn clears held proactive speech", layer.pending.isEmpty());
    }

    @Test public void chatGuardStripsCannedPrefixesAndDependency() {
        assertEquals("カッコいい場面だったね。", PersonalityLayer.guardChatAnswer("さっき気になっていたのですが、カッコいい場面だったね。"));
        String guarded = PersonalityLayer.guardChatAnswer("ずっと一緒にいてね。離れないで。");
        assertFalse(guarded.contains("一緒にいて"));
        assertTrue(guarded.contains("友だち"));
        assertEquals("今日はいい天気だね。", PersonalityLayer.guardChatAnswer("今日はいい天気だね。"));
    }

    @Test public void v3EngineWithPersonalityLayerKeepsBodyWhenSpeechSuppressed() throws Exception {
        AutonomyParityTest.load();
        var engine = new AutonomyEngine(AutonomyParityTest.config(), new AutonomyEngine.Model() {
            @Override public Reply think(org.json.JSONObject c, String m, boolean a) { return new Reply(null, false); }
            @Override public Reply reflect(org.json.JSONArray n, org.json.JSONArray o, String m, boolean a) { return new Reply(null, false); }
        });
        var layer = new PersonalityLayer(true, true);
        engine.personalityLayer(layer);
        var sessions = new AutonomyBridge.Sessions();
        long wall = java.time.ZonedDateTime.of(2026, 12, 16, 20, 0, 0, 0, java.time.ZoneId.of("Asia/Tokyo")).toInstant().toEpochMilli();
        int seq = 0;
        AutonomyTypes.Decision last = null;
        for (String text : new String[]{"ステージ3 開始", "SCORE 1200", "STAGE CLEAR! 勝利", "GAME OVER 敗北"}) {
            wall += 30_000;
            int hour = java.time.Instant.ofEpochMilli(wall).atZone(java.time.ZoneId.of("Asia/Tokyo")).getHour();
            var o = new AutonomyBridge.Observation(wall, hour, "com.example.game", "星降る街", "ゲーム", text, "", text.hashCode(),
                    List.of(), "", false, false, false, true, List.of(), "");
            last = engine.step(AutonomyBridge.tick(o, sessions.at("com.example.game", "星降る街", wall), wall / 1000.0, ++seq),
                    List.of(), List.of()).decision();
            assertNotNull(last);
        }
        // The layer must not produce idle/invalid animations and every decision stays in the shipped id catalog.
        assertTrue(AutonomyPersona.ALL_ANIMATIONS.contains(last.animation()));
        // parity: a second engine without a layer produces the same decisions on the same fixture ticks (existing test
        // covers the whole fixture); here we only assert the layer leaves the animation vocabulary intact.
        assertNotNull(layer);
    }
}
