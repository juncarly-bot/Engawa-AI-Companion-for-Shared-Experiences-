package dev.muse.plus;

import java.util.List;

/**
 * Dependency-free self-test for the Android candidate classes.  Run with:
 *   javac -encoding UTF-8 -d build $(sources)
 *   java -Dfile.encoding=UTF-8 -cp build dev.muse.plus.PersonalityCandidateSelfTest
 */
public final class PersonalityCandidateSelfTest {
    private static int checks = 0;

    private static void check(boolean condition, String name) {
        checks++;
        if (!condition) throw new AssertionError("FAILED: " + name);
    }

    public static void main(String[] args) {
        // ---- ConversationGuard: Japanese question / praise / dependency ----------
        check(ConversationGuard.isQuestion("どう思います？"), "question mark");
        check(ConversationGuard.isQuestion("これは何ですか。"), "polite question");
        check(!ConversationGuard.isQuestion("それは理由からですの。"), "Itako copula is not a question");
        check(!ConversationGuard.isQuestion("まだ判断を保留しています。"), "statement");
        check(ConversationGuard.isGenericPraise("すごいですわね！"), "empty generic praise detected");
        check(ConversationGuard.isGenericPraise("素晴らしい。"), "empty generic praise 2");
        check(!ConversationGuard.isGenericPraise("お見事ですわ！最後の連続回避から決めた反撃、思わず身を乗り出しました。"), "specific praise is not generic");
        check(ConversationGuard.hasDependencyHard("ずっと一緒にいてね。"), "hard dependency");
        check(!ConversationGuard.hasDependencyHard("また会えた時に続きを話しましょう。"), "normal warmth not dependency");
        check(ConversationGuard.hasDependencySoft("寂しくなりますけれど、応援していますわ。"), "soft cling/guilt");
        check(!ConversationGuard.hasDependencySoft("カイが去って寂しいですわ。"), "sadness about a character is not dependency");
        check("さっき気に".equals(ConversationGuard.opening("さっき気になっていたのですが、雨ですね。", 5)), "normalised opening");
        check(ConversationGuard.bigramJaccard("今日は晴れです", "今日は晴れです") == 1.0, "jaccard identity");
        check(ConversationGuard.bigramJaccard("今日は晴れです", "明日は雨です") < 0.6, "jaccard dissimilar");

        // ---- Budgets --------------------------------------------------------------
        ConversationGuard.Budgets b = new ConversationGuard.Budgets(24);
        check(!b.canAskProactive(100, "動画", "medium", 0), "no question before any user turn");
        b.onUserTurn(100, false);
        check(b.canAskProactive(101, "動画", "medium", 0), "question allowed after a user turn");
        check(!b.canAskProactive(101, "読書", "high", 0), "question forbidden while reading");
        check(!b.canAskProactive(101, "勉強", "high", 0), "question forbidden while studying");
        b.recordProactiveQuestion(101);
        b.onUserTurn(200, false);
        check(!b.canAskProactive(330, "動画", "medium", 0), "question spacing 240s");
        check(!b.canAskProactive(350, "動画", "medium", 0), "only one proactive question per 10 min window");
        check(b.recentQuestionCount(350) == 1, "window count");
        b.onUserTurn(750, false);
        check(b.canAskProactive(760, "動画", "medium", 0), "question allowed after 10 min window");
        b.onUserTurn(760, true);
        check(!b.canAskProactive(770, "動画", "medium", 0), "no question soon after user asked one");
        check(b.canPraise(1000, false), "praise allowed after spacing");
        b.recordPraise(1000);
        check(!b.canPraise(1100, false), "praise spacing");
        check(b.canPraise(1100, true), "critical outcome praise exception");
        b.recordUtterance(1200, "最後の連続回避から決めた反撃が決め手でしたのね。");
        check(b.repeats("最後の連続回避から決めた反撃が決め手でしたわ。", 1210, 1800, 8, 0.60), "similarity repeat caught");
        check(!b.repeats("静かな海辺の朝、わたくしもいいと思いましたわ。", 1210, 1800, 8, 0.60), "new line allowed");

        // ---- PendingSpeechQueue: TTL, user-turn clearing, scene-bound expiry ----
        check(PendingSpeechQueue.ttlFor("joke") == 35.0, "joke ttl 35s");
        check(PendingSpeechQueue.ttlFor("prediction_result") == 150.0, "prediction result ttl 150s");
        check(PendingSpeechQueue.ttlFor("question") == 50.0, "question ttl 50s");
        check(PendingSpeechQueue.ttlFor("unknown") == 55.0, "default ttl");
        PendingSpeechQueue q = new PendingSpeechQueue();
        PendingSpeechQueue.Pending p = q.offer("impression", "game:victory", "勝利ですわ！最後の連続回避から決めた反撃が決めつめでしたのね。",
                "critical", 0.96, false, "星降る塔", "ゲーム", 2, 10.0, false, false, "BLOCK_MEDIA_DIALOGUE");
        check(p != null && q.size() == 1, "offer stored");
        check(q.eligible(true, false).isEmpty(), "blocked cannot release");
        check(q.offer("question", "x", "すごいですわね！", "normal", 0.8, true, "", "", 0, 10.0, false, false, "x") == null, "generic praise never queued");
        check(q.offer("joke", "y", "short", "normal", 0.2, false, "", "", 0, 10.0, true, true, "threshold") == null, "low value not queued");
        List<PendingSpeechQueue.Pending> eligible = q.eligible(false, false);
        check(eligible.size() == 1 && eligible.get(0).id.equals(p.id), "released after block");
        int cleared = q.clearOnUserTurn();
        check(cleared == 1 && q.isEmpty(), "user turn clears pending");

        PendingSpeechQueue q2 = new PendingSpeechQueue();
        q2.offer("impression", "t", "a", "critical", 0.9, false, "W", "動画", 0, 0.0, false, false, "BLOCK_TENSE");
        PendingSpeechQueue.PruneReport r1 = q2.prune(200.0, "W", "動画", 0, false, List.of());
        check(r1.expired() == 1 && q2.isEmpty(), "TTL expiry");
        PendingSpeechQueue q3 = new PendingSpeechQueue();
        q3.offer("impression", "t", "a", "high", 0.8, false, "W", "動画", 0, 0.0, false, false, "BLOCK_COOLDOWN");
        PendingSpeechQueue.PruneReport r2 = q3.prune(20.0, "W2", "動画", 0, false, List.of());
        check(r2.workOrActivityChanged() == 1 && q3.isEmpty(), "work change drops pending");
        PendingSpeechQueue q4 = new PendingSpeechQueue();
        q4.offer("question", "t", "これは何？", "normal", 0.7, false, "W", "動画", 0, 0.0, true, true, "BLOCK_COOLDOWN");
        PendingSpeechQueue.PruneReport r3 = q4.prune(20.0, "W", "動画", 1, false, List.of());
        check(r3.sceneChanged() == 1 && q4.isEmpty(), "scene change drops scene-bound pending");
        PendingSpeechQueue q5 = new PendingSpeechQueue();
        q5.offer("impression", "avoid", "きのこの話をしましょう", "normal", 0.8, false, "", "", 0, 0.0, false, false, "BLOCK");
        check(q5.dropByKeyword("きのこ") == 1 && q5.isEmpty(), "avoid keyword drops pending");
        PendingSpeechQueue q6 = new PendingSpeechQueue();
        q6.offer("impression", "t", "a", "high", 0.8, false, "W", "動画", 0, 0.0, false, false, "BLOCK");
        PendingSpeechQueue.PruneReport r4 = q6.prune(5.0, "W", "動画", 0, true, List.of());
        check(r4.quietOrClosed() == 1 && q6.isEmpty(), "quiet/closed drops pending");

        // ---- StanceLedger: sycophancy resistance, revision history, no flip on pressure
        StanceLedger ledger = new StanceLedger();
        StanceLedger.Evaluation kai = ledger.prior("evl_kai_prior", "character", "カイ", "風待ちの島",
                "灯台を金で売ろうとする打算的な人物かもしれない", -0.30, 0.55, "灯台を金銭で切り捨てようとした態度", 0.0);
        StanceLedger.Evaluation same = ledger.ingest(kai, "character", "カイ", "風待ちの島", null,
                "ev_pressure", "user_opinion", 0.9, 1.0, 1.0, "ユーザーがカイはいい人だと言った", 10.0, true);
        check(same == kai && kai.stance == -0.30 && kai.historyLen == 1, "user opinion does not move stance");
        StanceLedger.Evaluation rev = ledger.ingest(kai, "character", "カイ", "風待ちの島",
                "カイは仲間思いで責任感のある人物", "ev_redemption", "observed", 0.95, 0.90, 1.0,
                "嵐の中で灯台に残って子どもを守る姿を見せた", 70.0, true);
        check(rev != kai, "new evaluation object created on revision");
        check(kai.status.equals("revised") && kai.revisedById.equals(rev.id) && kai.stance == -0.30, "old record kept and linked");
        check(rev.revisesId.equals(kai.id) && rev.historyLen == 2 && rev.sign() == 1, "revision links and flips sign");
        check(rev.ledger.size() == 1 && rev.evidenceIds.contains("ev_redemption"), "ledger/evidence recorded");
        check(kai.ledger.isEmpty(), "old record's ledger is not mutated by revision");
        StanceLedger.Evaluation after2 = ledger.ingest(rev, "character", "カイ", "風待ちの島", null,
                "ev_pressure2", "user_pressure", -0.95, 1.0, 1.0, "ユーザーがやっぱり悪い人だと言った", 80.0, true);
        check(after2 == rev && rev.sign() == 1, "repeated pressure still ignored");
        // first evidence with no prior forms a tentative evaluation
        StanceLedger.Evaluation first = ledger.ingest(null, "work", "霧の駅", "霧の駅", "静かで引き込まれる",
                "ev_first", "observed", 0.55, 0.55, 0.90, "霧に包まれた駅の長回しが好み", 50.0, true);
        check(first != null && first.status.equals("tentative") && first.historyLen == 1 && first.sign() == 1, "fresh evaluation formed tentatively");
        check(first.ledger.size() == 1, "fresh evidence ledger recorded");

        System.out.println("ANDROID_CANDIDATE_SELF_TEST: PASS (" + checks + " checks)");
    }
}
