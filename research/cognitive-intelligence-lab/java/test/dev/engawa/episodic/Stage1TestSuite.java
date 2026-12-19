package dev.engawa.episodic;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Dependency-free test runner (no JUnit required). Run with:
 *   java -cp classes;<sqlite-jdbc.jar>;<slf4j jars> dev.engawa.episodic.TestSuite <temp-dir>
 */
public final class Stage1TestSuite {
    static final long T0 = 1_780_000_000_000L; // 2026-05-29 UTC-ish fixed base
    static int passed, failed;
    static final List<String> failures = new ArrayList<>();
    static Path tempDir;

    interface StoreFactory { MemoryStore create(String name); }

    public static void main(String[] args) throws Exception {
        Path baseDir = args.length > 0 ? Path.of(args[0]) : Files.createTempDirectory("engawa-episodic-tests");
        tempDir = baseDir.resolve("run-" + System.currentTimeMillis());
        Files.createDirectories(tempDir);
        System.out.println("== Engawa Episodic Memory test suite == (" + tempDir + ")");
        List<StoreFactory> stores = List.of(
                name -> new InMemoryStore(),
                name -> new JdbcSqliteStore(tempDir.resolve("t_" + name + ".db"))
        );
        for (StoreFactory sf : stores) {
            String tag = sf.create("probe") instanceof JdbcSqliteStore ? "sqlite" : "memory";
            run(tag + ".jsonAndTokens", Stage1TestSuite::testJsonAndTokens);
            run(tag + ".hierarchyTransient", () -> testHierarchyTransient(sf, tag));
            run(tag + ".salientNumbersAndCounters", () -> testSalientNumbers(sf, tag));
            run(tag + ".consolidationGuards", () -> testConsolidation(sf, tag));
            run(tag + ".slotUpdatesAndCorrection", () -> testSlotsAndCorrection(sf, tag));
            run(tag + ".predictionsAndPromises", () -> testPredictionsAndPromises(sf, tag));
            run(tag + ".relationshipAndMentionControl", () -> testRelationshipAndMentions(sf, tag));
            run(tag + ".spontaneousRecallAndGuards", () -> testSpontaneousAndGuards(sf, tag));
            run(tag + ".deleteColdHotAndErasure", () -> testDeleteAndErasure(sf, tag));
            run(tag + ".tieringRehydrationAndRestart", () -> testTieringRehydration(sf, tag));
            run(tag + ".snapshotExportRestore", () -> testSnapshot(sf, tag));
        }
        run("sqlite.reopenPersistenceAndTombstones", Stage1TestSuite::testReopenPersistence);
        run("sqlite.smallScaleLatencySmoke", Stage1TestSuite::testLatencySmoke);
        System.out.println("== RESULT passed=" + passed + " failed=" + failed + " ==");
        for (String f : failures) System.out.println("FAILED: " + f);
        if (failed > 0) System.exit(1);
    }

    static void run(String name, ThrowingRunnable r) {
        try {
            r.run();
            passed++;
            System.out.println("PASS " + name);
        } catch (Throwable t) {
            failed++;
            failures.add(name + " -> " + t);
            System.out.println("FAIL " + name + " -> " + t);
        }
    }
    interface ThrowingRunnable { void run() throws Exception; }

    static void check(boolean cond, String msg) { if (!cond) throw new AssertionError(msg); }
    static void eq(Object expected, Object actual, String msg) {
        if (expected == null ? actual != null : !expected.equals(actual)) throw new AssertionError(msg + " expected=" + expected + " actual=" + actual);
    }
    static long id(RememberResult r) { check(r.id > 0, "remember failed: " + r.toJson()); return r.id; }

    static RememberRequest ep(String text, String work, String personId, String person, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).person(person, personId).importance(importance).at(at, at).allowMerge(false);
    }

    // ------------------------------------------------------------------ tests

    static void testJsonAndTokens() {
        Map<String, Object> m = Json.obj("a", 1L, "b", "日本語 \"quote\" \\ \n", "c", List.of(1, 2.5, true), "d", null);
        String s = Json.stringify(m);
        Map<String, Object> back = Json.parseObject(s);
        eq("日本語 \"quote\" \\ \n", back.get("b"), "string round trip");
        eq(1L, back.get("a"), "long round trip");
        check(String.valueOf(back.get("c")).contains("2.5"), "list round trip");

        eq("1000", Tokens.normalizeNumber("千"), "kanji 1000");
        eq("0", Tokens.normalizeNumber("零"), "kanji 0");
        eq("300", Tokens.normalizeNumber("三百"), "kanji 300");
        eq("10000000", Tokens.normalizeNumber("千万"), "kanji 10M");
        Map<String, Double> t1 = Tokens.salient("城には千山の兵がいた", null);
        check(t1.containsKey("num:1000") && t1.containsKey("raw:千"), "千 token: " + t1.keySet());
        Map<String, Double> t2 = Tokens.salient("千年前の約束", null);
        check(t2.containsKey("counter:1000|年"), "千年 counter: " + t2.keySet());
        Map<String, Double> t3 = Tokens.salient("1000円の宝", null);
        check(t3.containsKey("counter:1000|円"), "1000円 counter: " + t3.keySet());
        check(!t3.containsKey("counter:1000|年"), "no 年 counter on 円");
        Map<String, Double> t4 = Tokens.salient("25 minutes and 50 seconds", null);
        check(t4.containsKey("counter:25|minutes") && t4.containsKey("counter:50|seconds"), "english counters: " + t4.keySet());
        check(Tokens.isCurrentCue("今の好きな飲み物は？"), "current cue ja");
        check(Tokens.isCurrentCue("What is my current address?"), "current cue en");
        check(Tokens.isPastCue("以前はどこに住んでいた？"), "past cue ja");
        check(!Tokens.isPastCue("今はどこに住んでいる？"), "not past when current");
        check(Tokens.hasNegation("コーヒーは好きじゃない"), "negation ja");
        check(!Tokens.hasNegation("コーヒーが好き"), "no negation");
        check(Tokens.contentTokens("ユウキは宇宙飛行士だった", null).contains("lex:宇宙"), "content token");
        check(!Tokens.contentTokens("これはテストです", null).contains("lex:これ"), "hiragana-only excluded from content");
        check(Tokens.contentTokens("Hello world, what did I do?", List.of()).contains("lex:hello"), "english content");
        check(!Tokens.contentTokens("What did I do?", List.of()).contains("lex:what"), "english stopword excluded");
    }

    static void testHierarchyTransient(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 128;
        String name = "hierarchy_" + tag;
        MemoryStore store = sf.create(name);
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(store, cfg);
        e.observeTurn("user", "今日は一緒に第3話を見た", T0, "W0", "p:W0:yuki");
        e.observeTurn("ai", "楽しかったね", T0 + 1000, "W0", "p:W0:yuki");
        eq(2, e.shortTerm().size(), "short-term turns");
        for (int i = 0; i < 40; i++) e.observeTurn("user", "turn " + i, T0 + i, "", "");
        eq(EpisodicMemoryEngine.SHORT_TERM_LIMIT, e.shortTerm().size(), "short-term bounded");
        long id = id(e.remember(RememberRequest.of(MemoryRecord.Layer.SHARED_EXPERIENCE, "W0第3話を一緒に見た", MemoryRecord.Provenance.OBSERVED)
                .work("W0").person("ユウキ", "p:W0:yuki").importance(80).tag("success").at(T0, T0), T0));
        e.focusWorking(id, T0 + 5000);
        e.noteWorking("thought", "次は第4話が楽しみ", T0 + 6000);
        eq(2, e.workingMemory().size(), "working items");
        Map<String, Object> hs = e.hierarchySummary();
        eq(2, hs.get("working"), "hierarchy working");
        check(((Map<?, ?>) hs.get("durable")).get("SHARED_EXPERIENCE").equals(1), "durable layer count");
        try {
            e.remember(RememberRequest.of(MemoryRecord.Layer.SHORT_TERM, "x", MemoryRecord.Provenance.USER_STATED), T0);
            throw new AssertionError("short-term durable remember must fail");
        } catch (IllegalArgumentException expected) {}
        try {
            e.remember(RememberRequest.of(MemoryRecord.Layer.WORKING, "x", MemoryRecord.Provenance.USER_STATED), T0);
            throw new AssertionError("working durable remember must fail");
        } catch (IllegalArgumentException expected) {}
        // durable rows of every remaining layer
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "エピソード", MemoryRecord.Provenance.OBSERVED).at(T0, T0), T0));
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "意味記憶").at(T0, T0), T0));
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.PERSON, "人物記憶").at(T0, T0), T0));
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.UNRESOLVED, "未解決の疑問").at(T0, T0), T0));
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.PREDICTION, "予想").at(T0, T0), T0));
        id(e.remember(RememberRequest.of(MemoryRecord.Layer.EMOTIONAL, "感動した記憶").emotion(0.8, 0.7, 80).at(T0, T0), T0));
        Map<?, ?> durable = (Map<?, ?>) e.hierarchySummary().get("durable");
        for (MemoryRecord.Layer l : MemoryRecord.Layer.values()) {
            if (l.durable()) check(((Number) durable.get(l.name())).intValue() == 1, "layer count " + l);
        }
        e.clearSession();
        eq(0, e.shortTerm().size(), "short-term cleared");
        eq(0, e.workingMemory().size(), "working cleared");
        e.close();
        if (store.persistent()) {
            EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(sf.create(name), cfg);
            eq(0, e2.shortTerm().size(), "short-term not persisted");
            eq(0, e2.workingMemory().size(), "working not persisted");
            check(e2.stats().hot + e2.stats().cold >= 7, "durable rows survived restart");
            e2.close();
        }
    }

    static void testSalientNumbers(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 500;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("salient_" + tag), cfg);
        long now = T0;
        long a = id(e.remember(ep("城には千山の兵がいた", "灯台", "p:a", "ミナ", 70, now), now));
        long b = id(e.remember(ep("残りは零個だった", "灯台", "p:b", "アキラ", 70, now), now));
        long c = id(e.remember(ep("3人の仲間と1000円の宝", "灯台", "p:a", "ミナ", 70, now), now));
        long d = id(e.remember(ep("ミナが港で別れを告げた", "灯台", "p:a", "ミナ", 70, now), now));
        long f = id(e.remember(ep("千年前の約束が古文書に書かれていた", "灯台", "p:b", "アキラ", 70, now), now));
        long g = id(e.remember(ep("4人の仲間が3個の宝を見つけた", "灯台", "p:c", "ユウキ", 70, now), now));
        RecallResult r = e.recall("千", now + 1000);
        check(!r.isEmpty() && r.ids().contains(a) && r.ids().contains(f), "千 matches 千山 and 千年: " + r.ids());
        RecallResult rExact = e.recall("千山", now + 1000);
        check(!rExact.isEmpty() && rExact.ids().get(0) == a, "千山 first for 千山: " + rExact.ids());
        eq(List.of(b), e.recall("零", now + 1000).ids(), "零 exact");
        check(e.recall("三人", now + 1000).ids().contains(c), "三人 matches 3人");
        check(!e.recall("三人", now + 1000).ids().contains(g), "三人 must not match 4人: " + e.recall("三人", now + 1000).ids());
        List<Long> yen = e.recall("千円", now + 1000).ids();
        check(yen.contains(c), "千円 matches 1000円");
        check(!yen.contains(f), "千円 must not match 千年: " + yen);
        check(e.recall("1000円", now + 1000).ids().contains(c), "1000円 matches 千円 record");
        check(e.recall("千年前", now + 1000).ids().contains(f), "千年前 matches");
        check(e.recall("港で別れ", now + 1000).ids().contains(d), "港で別れ matches");
        RecallResult scoped = e.recall(RecallQuery.of("港", now + 1000).scope("灯台", "アキラ", "p:b"));
        check(!scoped.ids().contains(d), "scope excludes ミナ memory for アキラ");
        RecallResult wrongWork = e.recall(RecallQuery.of("港で別れ", now + 1000).scope("別作品", "", ""));
        check(wrongWork.abstained || !wrongWork.ids().contains(d), "wrong work excluded");
        // Layer filter: predictions are not recalled as ordinary facts without cue
        long pred = id(e.remember(RememberRequest.of(MemoryRecord.Layer.PREDICTION, "港で別れを告げる予想").work("灯台").person("ミナ", "p:a").importance(90).at(now, now), now));
        RecallResult plain = e.recall("港で別れ", now + 2000);
        check(!plain.ids().contains(pred), "prediction row not returned for fact query");
        RecallResult withPred = e.recall(RecallQuery.of("港で別れの予想", now + 2000).layer(MemoryRecord.Layer.PREDICTION));
        check(withPred.ids().contains(pred), "explicit prediction layer includes prediction");
        e.close();
    }

    static void testConsolidation(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 200;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("merge_" + tag), cfg);
        long now = T0;
        RememberRequest base = RememberRequest.of(MemoryRecord.Layer.EPISODIC, "ミナが港で別れを告げた", MemoryRecord.Provenance.OBSERVED)
                .work("W1").person("ミナ", "p:W1:mina").importance(60).at(now, now);
        RememberResult r1 = e.remember(base, now);
        RememberResult r2 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "ミナが港で別れを告げた。再放送", MemoryRecord.Provenance.OBSERVED)
                .work("W1").person("ミナ", "p:W1:mina").importance(60).at(now + 60_000, now + 60_000), now + 60_000);
        check(r2.merged, "near duplicate merged");
        eq(r1.id, r2.id, "merged into canonical");
        check(r2.mergedFromId > 0, "mergedFromId assigned");
        MemoryRecord canon = null;
        for (RecallHit h : e.recall(RecallQuery.of("ミナが港で別れを告げた。再放送", now + 70_000).layer(MemoryRecord.Layer.EPISODIC)).hits) {
            if (h.record.id == r1.id) canon = h.record;
        }
        check(canon != null, "canonical recall found");
        eq(2, canon.repeatCount, "repeat count");
        eq(2, canon.variants.size(), "variants kept");
        // Number/counter mismatch must never merge
        RememberResult n1 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "3人の仲間と港へ行った", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now, now), now);
        RememberResult n2 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "4人の仲間と港へ行った", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now + 1000, now + 1000), now + 1000);
        check(!n2.merged && n2.id != n1.id, "different counters must not merge");
        RememberResult n3 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "3人の仲間と港へ行った。再放送", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now + 2000, now + 2000), now + 2000);
        check(n3.merged && n3.id == n1.id, "same counter near duplicate merges");
        // Different work scope must not merge even with identical text
        RememberResult w2 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "3人の仲間と港へ行った。再放送", MemoryRecord.Provenance.OBSERVED).work("W2").importance(50).at(now + 3000, now + 3000), now + 3000);
        check(!w2.merged && w2.id != n1.id, "cross-work must not merge");
        // Negation must not merge
        RememberResult p1 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "アキラは鍵を持っている", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now, now), now);
        RememberResult p2 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "アキラは鍵を持っている。再放送", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now + 1000, now + 1000), now + 1000);
        check(p2.merged, "positive duplicate merges");
        RememberResult p3 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "アキラは鍵を持っていない", MemoryRecord.Provenance.OBSERVED).work("W1").importance(50).at(now + 2000, now + 2000), now + 2000);
        check(!p3.merged && p3.id != p1.id, "negation must not merge");
        // AI_INFERRED never merges into user evidence
        RememberResult ai = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "ミナが港で別れを告げた", MemoryRecord.Provenance.AI_INFERRED).work("W1").person("ミナ", "p:W1:mina").importance(40).at(now + 5000, now + 5000), now + 5000);
        check(!ai.merged && ai.id != r1.id, "AI guess must not merge into observation");
        // Deleting a merged source erases the canonical merged record (privacy-conservative)
        check(e.delete(r2.mergedFromId, now + 80_000), "delete merged source");
        RecallResult after = e.recall("ミナが港で別れを告げた", now + 90_000);
        check(after.hits.stream().noneMatch(h -> h.record.id == r1.id), "canonical erased after deleting merged source: " + after.ids());
        check(after.hits.stream().noneMatch(h -> h.record.text.contains("再放送")), "merged variant text erased");
        e.close();
    }

    static void testSlotsAndCorrection(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 120;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("slots_" + tag), cfg);
        long now = T0;
        RememberResult like = e.setPreference("coffee", true, "コーヒーが好き", MemoryRecord.Provenance.USER_STATED, now);
        check(like.id > 0 && !like.confirmed, "initial preference");
        // AI guess cannot override user statement
        RememberResult ai = e.setPreference("coffee", false, "コーヒーは苦手らしい", MemoryRecord.Provenance.AI_INFERRED, now + 1000);
        check(ai.conflictRejected, "AI preference rejected");
        check(ai.id > 0 && ai.id != like.id, "conflict row stored separately");
        eq("like", e.relationship(now + 2000).currentSlots.get("pref:coffee").slotValue, "slot still like");
        RecallResult cur0 = e.recall("今のコーヒーの好みは？", now + 2000);
        check(cur0.hits.stream().anyMatch(h -> h.record.id == like.id), "user pref recalled");
        check(cur0.hits.stream().noneMatch(h -> h.record.id == ai.id), "unconfirmed AI conflict not top");
        // User changes preference -> old superseded
        RememberResult dislike = e.setPreference("coffee", false, "コーヒーは苦手になった", MemoryRecord.Provenance.USER_STATED, now + 10_000);
        check(dislike.supersededOld && dislike.id != like.id, "user change supersedes old");
        check(dislike.supersededIds.contains(like.id), "superseded id tracked");
        RelationshipProfile prof = e.relationship(now + 11_000);
        RelationshipProfile.PreferenceView pv = prof.preferences.stream().filter(p -> p.topic.equals("coffee")).findFirst().orElseThrow();
        check(pv.changed && pv.history.size() == 2 && pv.liked == false, "preference history tracked: " + pv.history.size());
        RecallResult cur = e.recall("今のコーヒーの好みは？", now + 12_000);
        check(cur.hits.stream().anyMatch(h -> h.record.id == dislike.id), "new pref recalled");
        check(cur.hits.stream().noneMatch(h -> h.record.id == like.id), "old superseded pref excluded from current recall: " + cur.ids());
        // same value confirms existing and upgrades AI to user confirmed
        RememberResult same = e.setPreference("coffee", false, "コーヒーは苦手になった", MemoryRecord.Provenance.USER_CONFIRMED, now + 13_000);
        check(same.confirmed, "same value confirms");
        eq(dislike.id, same.id, "confirmed existing id");
        // Historical cue can surface superseded value
        RecallResult past = e.recall("以前はコーヒーについてどう思っていた？", now + 14_000);
        check(past.ids().contains(like.id), "historical cue includes superseded value: " + past.ids());
        // Correction of a wrong AI guess retracts it (never returned, not even in history)
        RememberRequest wrongReq = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "W0のユウキの役職はスパイだった", MemoryRecord.Provenance.AI_INFERRED)
                .work("W0").person("ユウキ", "p:W0:yuki").slot("W0:yuki:role", "spy").importance(60).confidence(55).at(now, now);
        RememberResult wrong = e.remember(wrongReq, now);
        RememberResult fixed = e.correct(wrong.id, RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "W0のユウキの役職は刑事だった", MemoryRecord.Provenance.USER_CONFIRMED)
                .work("W0").person("ユウキ", "p:W0:yuki").slot("W0:yuki:role", "detective").importance(85).at(now + 20_000, now + 20_000), now + 20_000);
        check(fixed.id > 0 && fixed.supersededIds.contains(wrong.id), "correct retracts old");
        RecallResult roleCur = e.recall("W0のユウキの役職は？", now + 21_000);
        check(roleCur.ids().contains(fixed.id), "corrected fact recalled");
        check(!roleCur.ids().contains(wrong.id), "retracted guess excluded");
        RecallResult roleHist = e.recall(RecallQuery.of("以前のW0のユウキの役職は？", now + 21_000).history(RecallQuery.HistoryMode.INCLUDE_HISTORY));
        check(!roleHist.ids().contains(wrong.id), "retracted guess excluded even historically");
        // Deleting the current owner erases the slot history chain
        check(e.delete(dislike.id, now + 30_000), "delete current pref");
        RecallResult afterDel = e.recall(RecallQuery.of("以前はコーヒーについてどう思っていた？", now + 31_000).history(RecallQuery.HistoryMode.INCLUDE_HISTORY).limit(50));
        check(!afterDel.ids().contains(like.id) && !afterDel.ids().contains(dislike.id), "slot chain erased: " + afterDel.ids());
        check(e.relationship(now + 31_000).currentSlots.get("pref:coffee") == null, "slot pointer removed");
        e.close();
    }

    static void testPredictionsAndPromises(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 100;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("pred_" + tag), cfg);
        long now = T0;
        long pred = id(e.remember(RememberRequest.of(MemoryRecord.Layer.PREDICTION, "W0第12話でユウキが正体を明かすと予想した", MemoryRecord.Provenance.AI_INFERRED)
                .work("W0").person("ユウキ", "p:W0:yuki").importance(60).confidence(55).at(now, now), now));
        long derived = e.resolvePrediction(pred, true, "第12話で正体を明かした", now + 10_000);
        check(derived > 0, "prediction resolution creates shared record");
        RelationshipProfile prof = e.relationship(now + 11_000);
        eq(1, prof.predictionsCorrect, "prediction correct count");
        eq(1.0, prof.predictionAccuracy(), "prediction accuracy");
        check(prof.resolvedPredictions.stream().anyMatch(r -> r.id == pred && "CORRECT".equals(r.outcome)), "resolved prediction retained");
        RecallResult predRecall = e.recall(RecallQuery.of("正体を明かす予想", now + 12_000).layer(MemoryRecord.Layer.PREDICTION));
        check(predRecall.ids().contains(pred), "prediction retrievable with layer");
        check(predRecall.hits.stream().anyMatch(h -> h.record.id == pred && h.record.provenance == MemoryRecord.Provenance.AI_INFERRED), "prediction keeps AI provenance");
        // derived shared record is erased when its source prediction is deleted
        check(e.delete(pred, now + 13_000), "delete prediction");
        RecallResult after = e.recall("予想が当たった", now + 14_000);
        check(after.ids().stream().noneMatch(x -> x == derived), "derived shared record cascaded: " + after.ids());
        // Promise -> fulfilled -> shared success; deleting promise cascades derived record too
        long promise = id(e.remember(RememberRequest.of(MemoryRecord.Layer.UNRESOLVED, "W1の最終話までに感想を交換する", MemoryRecord.Provenance.USER_STATED)
                .work("W1").importance(80).tag("promise").due(now + 5 * EpisodicMemoryEngine.DAY_MS).at(now, now), now));
        long goal = id(e.remember(RememberRequest.of(MemoryRecord.Layer.UNRESOLVED, "数学の過去問を10年分解く", MemoryRecord.Provenance.USER_STATED)
                .importance(75).tag("goal").at(now, now), now));
        RelationshipProfile p2 = e.relationship(now + 1000);
        check(p2.openPromises.stream().anyMatch(r -> r.id == promise), "open promise listed");
        check(p2.openGoals.stream().anyMatch(r -> r.id == goal), "open goal listed");
        long success = e.completePromise(promise, true, "最終話の後に感想を交換した", now + 6 * EpisodicMemoryEngine.DAY_MS);
        check(success > 0, "promise completion creates shared experience");
        check(e.relationship(now + 6 * EpisodicMemoryEngine.DAY_MS + 1000).openPromises.stream().noneMatch(r -> r.id == promise), "fulfilled promise no longer open");
        check(e.relationship(now + 6 * EpisodicMemoryEngine.DAY_MS + 1000).sharedSuccesses.stream().anyMatch(r -> r.id == success), "shared success listed");
        check(e.delete(promise, now + 7 * EpisodicMemoryEngine.DAY_MS), "delete promise");
        check(e.recall("約束を果たした", now + 7 * EpisodicMemoryEngine.DAY_MS + 1000).ids().stream().noneMatch(x -> x == success), "derived shared experience cascaded on delete");
        check(e.resolveUnresolved(goal, "RESOLVED", "10年分終わった", now + 8 * EpisodicMemoryEngine.DAY_MS), "resolve unresolved");
        check(e.relationship(now + 8 * EpisodicMemoryEngine.DAY_MS + 1000).openGoals.stream().noneMatch(r -> r.id == goal), "resolved goal closed");
        e.close();
    }

    static void testRelationshipAndMentions(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 200; cfg.mentionCooldownMs = 7 * EpisodicMemoryEngine.DAY_MS;
        cfg.maxTopicSuggestionsPerSession = 3; cfg.spontaneousGapMs = 1000;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("rel_" + tag), cfg);
        long now = T0;
        e.setPreference("coffee", true, "コーヒーが好き", MemoryRecord.Provenance.USER_STATED, now - 10 * EpisodicMemoryEngine.DAY_MS);
        e.setPreference("coffee", false, "コーヒーは苦手になった", MemoryRecord.Provenance.USER_STATED, now - 3 * EpisodicMemoryEngine.DAY_MS);
        long promise = id(e.remember(RememberRequest.of(MemoryRecord.Layer.UNRESOLVED, "W0の最終話について一緒に話す約束", MemoryRecord.Provenance.USER_STATED)
                .work("W0").importance(82).tag("promise").due(now + 3 * EpisodicMemoryEngine.DAY_MS).at(now - EpisodicMemoryEngine.DAY_MS, now - EpisodicMemoryEngine.DAY_MS), now - EpisodicMemoryEngine.DAY_MS));
        long ep = id(e.remember(ep("W0第11話でユウキが港の灯台に立っていた", "W0", "p:W0:yuki", "ユウキ", 70, now - 2 * EpisodicMemoryEngine.DAY_MS), now - 2 * EpisodicMemoryEngine.DAY_MS));
        long shared = id(e.remember(RememberRequest.of(MemoryRecord.Layer.SHARED_EXPERIENCE, "W0第10話の展開を一緒に当てた", MemoryRecord.Provenance.OBSERVED)
                .work("W0").importance(85).emotion(0.7, 0.6, 70).tag("success").at(now - 4 * EpisodicMemoryEngine.DAY_MS, now - 4 * EpisodicMemoryEngine.DAY_MS), now - 4 * EpisodicMemoryEngine.DAY_MS));
        long aiPref = id(e.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "辛いものが好きらしい", MemoryRecord.Provenance.AI_INFERRED)
                .slot("pref:spicy", "like").importance(40).at(now, now), now));
        RelationshipProfile prof = e.relationship(now);
        check(prof.preferences.stream().anyMatch(p -> p.topic.equals("coffee") && p.changed && !p.liked && p.confirmed), "coffee change view");
        check(prof.preferences.stream().anyMatch(p -> p.topic.equals("spicy") && !p.confirmed), "AI preference tentative");
        ContextSignal relCtx = ContextSignal.at(now + 2000).session("s1").scope("W0", "", "").conversation("W0の最終話の続き、コーヒーを飲みながら話したい");
        List<TopicSuggestion> first = e.topicCandidates(relCtx, 1, now + 2000);
        check(!first.isEmpty(), "topic suggestions produced");
        List<TopicSuggestion> second = e.topicCandidates(relCtx, 3, now + 3000);
        check(first.size() + second.size() <= cfg.maxTopicSuggestionsPerSession, "session budget of 3 respected");
        List<TopicSuggestion> third = e.topicCandidates(relCtx, 3, now + 3500);
        List<TopicSuggestion> all = new ArrayList<>(); all.addAll(first); all.addAll(second); all.addAll(third);
        check(all.size() <= cfg.maxTopicSuggestionsPerSession, "total suggestions within session cap: " + all.size());
        Set<Long> seenIds = new java.util.HashSet<>();
        for (TopicSuggestion s : all) {
            check(s.displayText.contains(s.record.text), "display text contains stored text only");
            check(s.record.status == MemoryRecord.Status.ACTIVE, "suggestion active");
            check(s.record.id != aiPref, "AI-inferred preference not suggested as confirmed topic");
            check(seenIds.add(s.record.id), "no duplicate mention within cooldown: " + s.record.id);
        }
        // new session still empty because session budget consumed? actually a fresh session has a new budget of 3,
        // but persisted cooldown blocks all memories already mentioned.
        List<TopicSuggestion> sameSessionMore = e.topicCandidates(relCtx, 3, now + 4000);
        eq(0, sameSessionMore.size(), "session cap exhausted");
        // new session resets session budget, but persisted cooldown still blocks re-mentioning same memory
        List<TopicSuggestion> newSession = e.topicCandidates(ContextSignal.at(now + 5000).session("s2").scope("W0", "", "").conversation("W0の最終話の続き、コーヒーを飲みながら話したい"), 3, now + 5000);
        for (TopicSuggestion r : newSession) for (TopicSuggestion s : first) check(r.record.id != s.record.id, "cooldown survives session change");
        // after cooldown the same topics are eligible again
        long later = now + 8 * EpisodicMemoryEngine.DAY_MS + 5000;
        List<TopicSuggestion> afterCooldown = e.topicCandidates(ContextSignal.at(later).session("s3").scope("W0", "", "").conversation("W0の最終話の続き、コーヒーを飲みながら話したい"), 3, later);
        check(!afterCooldown.isEmpty(), "topics eligible after cooldown");
        // unrelated context must not suggest unrelated memories
        List<TopicSuggestion> unrelated = e.topicCandidates(ContextSignal.at(now + 6000).session("s4").scope("W3", "", "").conversation("宇宙ステーションの軌道計算について"), 3, now + 6000);
        eq(0, unrelated.size(), "unrelated context yields no topic suggestions: " + unrelated.size());
        e.close();
    }

    static void testSpontaneousAndGuards(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 200; cfg.spontaneousGapMs = 0; cfg.maxSpontaneousPerSession = 3; cfg.mentionCooldownMs = 2 * EpisodicMemoryEngine.DAY_MS;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("spont_" + tag), cfg);
        long now = T0;
        long yuki0 = id(e.remember(ep("W0のユウキは港の灯台でミナに別れを告げた", "W0", "p:W0:yuki", "ユウキ", 88, now - 100 * EpisodicMemoryEngine.DAY_MS), now));
        long yuki1 = id(e.remember(ep("W1のユウキは図書館で古文書を見つけた", "W1", "p:W1:yuki", "ユウキ", 80, now - 100 * EpisodicMemoryEngine.DAY_MS), now));
        long ai = id(e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "W0のユウキは実は王族の血を引いているらしい", MemoryRecord.Provenance.AI_INFERRED)
                .work("W0").person("ユウキ", "p:W0:yuki").importance(40).confidence(45).at(now, now), now));
        // context: screen text from W0 mentioning 灯台 -> yuki0, never yuki1 or ai guess first
        ContextSignal ctx = ContextSignal.at(now + 1000).session("sp1").scope("W0", "ユウキ", "p:W0:yuki").screen("港の灯台の場面 ユウキ「ここで別れよう」");
        RecallResult sp = e.spontaneous(ctx, 2);
        check(!sp.abstained && sp.ids().contains(yuki0), "spontaneous recall finds W0 memory: " + sp.ids() + " " + sp.abstainReason);
        check(!sp.ids().contains(yuki1), "W1 same-name memory not mixed: " + sp.ids());
        String prompt = e.renderForPrompt(sp);
        check(prompt.contains("ユーザーが話したこと") && prompt.contains("港の灯台"), "render labels user provenance: " + prompt);
        // same context immediately again: memory mentioned -> blocked by cooldown
        RecallResult again = e.spontaneous(ctx, 2);
        check(again.abstained || again.ids().stream().noneMatch(id -> id == yuki0), "same memory not repeated within cooldown: " + again.ids());
        // unrelated context -> abstain
        RecallResult unrelated = e.spontaneous(ContextSignal.at(now + 20_000).session("sp2").scope("W3", "", "").screen("宇宙ステーションの軌道計算画面").audio("機械音"), 2);
        check(unrelated.abstained, "unrelated context abstains: " + unrelated.ids() + " score=" + unrelated.bestScore());
        // nonexistent event -> abstains (no fabricated recall)
        RecallResult nonexistent = e.recall("W0のユウキは宇宙飛行士として月面基地に住んでいた？", now + 30_000);
        check(nonexistent.abstained, "nonexistent event abstains: " + nonexistent.ids() + " reason=" + nonexistent.abstainReason);
        // provenance separation
        RecallResult guess = e.recall(RecallQuery.of("W0のユウキの王族の血筋について", now + 31_000).scope("W0", "ユウキ", "p:W0:yuki"));
        check(guess.hits.stream().anyMatch(h -> h.record.id == ai && h.record.provenance == MemoryRecord.Provenance.AI_INFERRED), "AI guess retrievable but marked");
        String gp = e.renderForPrompt(guess);
        check(gp.contains("Engawaの推測（未確認）"), "AI guess labelled: " + gp);
        check(!gp.contains("[ユーザーが話したこと | 確信度45"), "AI guess never labelled as user statement");
        // wrong-work context filter
        RecallResult wrong = e.recall(RecallQuery.of("ユウキが図書館で古文書を見つけた", now + 32_000).scope("W0", "ユウキ", "p:W0:yuki"));
        check(wrong.ids().stream().noneMatch(id -> id == yuki1), "cross-work memory excluded by scope: " + wrong.ids());
        // context from W1 returns W1 memory only
        RecallResult w1 = e.recall(RecallQuery.of("ユウキが図書館で古文書を見つけた", now + 33_000).scope("W1", "ユウキ", "p:W1:yuki"));
        check(w1.ids().contains(yuki1) && !w1.ids().contains(yuki0), "personId scope separates same-name persons: " + w1.ids());
        // audio-only context
        RecallResult audio = e.spontaneous(ContextSignal.at(now + 40_000).session("sp3").scope("W1", "ユウキ", "p:W1:yuki").audio("古文書 図書館"), 2);
        check(audio.ids().contains(yuki1), "audio context triggers recall: " + audio.ids());
        // session budget of 3 spontaneous mentions (after the 2-day cooldown of the earlier mention expires)
        long sTime = now + 3 * EpisodicMemoryEngine.DAY_MS;
        RecallResult s1 = e.spontaneous(ContextSignal.at(sTime).session("sp4").scope("W0", "ユウキ", "p:W0:yuki").screen("灯台 別れ"), 3);
        check(!s1.abstained, "session budget first: " + s1.abstainReason);
        long s1id = s1.ids().get(0);
        // duplicate memory cannot be re-mentioned in same session
        RecallResult repeated = e.spontaneous(ContextSignal.at(sTime + 100).session("sp4").scope("W0", "ユウキ", "p:W0:yuki").screen("灯台 別れ"), 3);
        check(repeated.abstained || repeated.ids().stream().noneMatch(x -> x == s1id), "recalled memory not repeated immediately");
        e.close();
    }

    static void testDeleteAndErasure(StoreFactory sf, String tag) throws Exception {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 40; cfg.chunkSize = 8;
        String dbName = "del_" + tag;
        MemoryStore store = sf.create(dbName);
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(store, cfg);
        long now = T0;
        e.beginBatch();
        long secretHot = id(e.remember(ep("秘密の合言葉は青い鳥の丘", "W0", "", "", 95, now), now));
        long target = id(e.remember(ep("古文書には千年前の秘密が書かれていた", "W0", "", "", 80, now - 400 * EpisodicMemoryEngine.DAY_MS), now));
        for (int i = 0; i < 60; i++) {
            id(e.remember(ep("ささやかな日常の記録 " + i + " 番目", "W2", "", "", 60, now - i * 1000L), now));
        }
        long[] toDeleteCold = {-1};
        for (int i = 0; i < 60; i++) {
            long x = id(e.remember(ep("削除対象の冷たい記憶 銀河鉄道 " + i, "W3", "", "", 55, now - 500 * EpisodicMemoryEngine.DAY_MS), now));
            if (i == 7) toDeleteCold[0] = x;
        }
        e.endBatch(now);
        EngineStats st = e.stats();
        check(st.cold > 0, "cold tier populated: " + st.cold);
        check(e.recall("古文書 千年前の秘密", now + 1000).ids().contains(target), "target reachable before deletion");
        check(e.delete(secretHot, now + 2000), "delete hot");
        check(e.delete(toDeleteCold[0], now + 2000), "delete cold");
        RecallResult afterHot = e.recall("青い鳥の丘 合言葉", now + 3000);
        check(afterHot.hits.stream().noneMatch(h -> h.record.id == secretHot), "deleted hot memory absent");
        RecallResult afterCold = e.recall("削除対象の冷たい記憶 銀河鉄道 7", now + 3000);
        check(afterCold.hits.stream().noneMatch(h -> h.record.id == toDeleteCold[0]), "deleted cold memory absent");
        check(e.recall("古文書 千年前の秘密", now + 3000).ids().contains(target), "unrelated memory still reachable");
        // snapshot must not contain deleted text
        byte[] snap = e.exportGzipSnapshot(now + 4000);
        String snapJson = new String(GzipCodec.gunzip(snap), StandardCharsets.UTF_8);
        check(!snapJson.contains("青い鳥の丘"), "snapshot excludes deleted hot text");
        check(!snapJson.contains("銀河鉄道 7"), "snapshot excludes deleted cold text");
        // deleteWork
        int removed = e.deleteWork("W2", now + 5000);
        check(removed >= 50, "deleteWork removed records: " + removed);
        // reopen for persistent stores
        if (store.persistent()) {
            e.flush(); e.close();
            EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(sf.create(dbName), cfg);
            check(e2.recall("青い鳥の丘 合言葉", now + 6000).hits.stream().noneMatch(h -> h.record.id == secretHot), "hot deletion persists over restart");
            check(e2.recall("削除対象の冷たい記憶 銀河鉄道 7", now + 6000).hits.stream().noneMatch(h -> h.record.id == toDeleteCold[0]), "cold deletion persists over restart");
            check(e2.recall("古文書 千年前の秘密", now + 6000).ids().contains(target), "unrelated memory reachable after restart");
            e2.eraseAll();
            EngineStats empty = e2.stats();
            eq(0, empty.hot, "eraseAll hot=0"); eq(0, empty.cold, "eraseAll cold=0"); eq(0, empty.coldChunks, "eraseAll chunks=0");
            check(e2.recall("古文書 千年前の秘密", now + 7000).hits.isEmpty(), "eraseAll clears recall");
            if (e2.store() instanceof JdbcSqliteStore js) {
                long bytes = Files.size(js.path());
                check(bytes < 200_000, "erased sqlite file is compact: " + bytes);
            }
            // deleted ids must not be reissued
            long fresh = id(e2.remember(ep("新しい記憶", "W0", "", "", 50, now + 8000), now + 8000));
            check(fresh > target && fresh != secretHot && fresh != toDeleteCold[0], "ids not reissued after erasure: " + fresh);
            e2.close();
        } else {
            e.eraseAll();
            eq(0, e.stats().hot + e.stats().cold, "in-memory eraseAll");
            e.close();
        }
    }

    static void testTieringRehydration(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 24; cfg.chunkSize = 8; cfg.chunkCacheLimit = 4;
        String name = "tier_" + tag;
        MemoryStore store = sf.create(name);
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(store, cfg);
        long now = T0;
        e.beginBatch();
        long target = id(e.remember(ep("古文書に千年前の約束が記されていた", "灯台", "p:mina", "ミナ", 90, now - 700 * EpisodicMemoryEngine.DAY_MS), now - 700 * EpisodicMemoryEngine.DAY_MS));
        for (int i = 0; i < 120; i++) {
            id(e.remember(ep("最近の何気ない港の場面 " + i + " の記録", "灯台", "", "", 60, now - i * 60_000L), now));
        }
        e.endBatch(now);
        EngineStats st = e.stats();
        check(st.hot <= cfg.hotLimit, "hot bounded: " + st.hot);
        check(st.cold >= 90, "cold populated: " + st.cold);
        check(st.coldChunks > 0 && st.coldChunkBlobBytes > 0 && st.coldChunkBlobBytes < st.coldChunkRawBytes, "gzip chunks compressed: " + st.coldChunkBlobBytes + "/" + st.coldChunkRawBytes);
        RecallResult r = e.recall("千年前の約束", now + 1000);
        check(r.ids().contains(target), "cold target rehydrated via salient/number postings: " + r.ids());
        check(r.hits.stream().anyMatch(h -> h.record.id == target && h.rehydrated), "hit marked rehydrated");
        RecallResult r2 = e.recall("千年前の約束", now + 2000);
        check(r2.ids().contains(target), "second query finds target");
        check(e.stats().chunkCacheHits >= 1, "chunk cache hit recorded");
        // Scope guarded cold query
        RecallResult wrong = e.recall(RecallQuery.of("千年前の約束", now + 3000).scope("別作品", "", ""));
        check(wrong.hits.stream().noneMatch(h -> h.record.id == target), "cold scope filter excludes other work");
        // promote + supersede on a cold slot? update ordinary cold memory via correct
        RememberResult corr = e.correct(target, RememberRequest.of(MemoryRecord.Layer.EPISODIC, "古文書に二千年前の約束が記されていた", MemoryRecord.Provenance.USER_CONFIRMED)
                .work("灯台").importance(92).at(now + 4000, now + 4000), now + 4000);
        check(corr.id > 0, "correct cold memory");
        RecallResult after = e.recall("約束 古文書", now + 5000);
        check(after.ids().contains(corr.id) && !after.ids().contains(target), "corrected old cold record excluded: " + after.ids());
        if (store.persistent()) {
            e.flush(); e.close();
            EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(sf.create(name), cfg);
            RecallResult rr = e2.recall("二千年前の約束", now + 6000);
            check(rr.ids().contains(corr.id), "rehydrated record survives restart: " + rr.ids());
            RecallResult old = e2.recall(RecallQuery.of("千年前の約束", now + 6000).history(RecallQuery.HistoryMode.INCLUDE_HISTORY).limit(30));
            check(!old.ids().contains(target), "retracted record never resurfaces after restart");
            e2.close();
        } else e.close();
    }

    static void testSnapshot(StoreFactory sf, String tag) {
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 16; cfg.chunkSize = 8;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(sf.create("snap_" + tag), cfg);
        long now = T0;
        e.beginBatch();
        long keep = id(e.remember(ep("大切な共同体験 銀河の約束", "W0", "", "", 92, now - 500 * EpisodicMemoryEngine.DAY_MS), now));
        for (int i = 0; i < 40; i++) id(e.remember(ep("記憶 " + i + " の断片", "W0", "", "", 50, now - i * 1000L), now));
        e.endBatch(now);
        e.setPreference("tea", true, "紅茶が好き", MemoryRecord.Provenance.USER_STATED, now + 1000);
        long del = id(e.remember(ep("消す記憶 秘密の鍵", "W0", "", "", 80, now + 2000), now + 2000));
        e.delete(del, now + 3000);
        byte[] snap = e.exportGzipSnapshot(now + 4000);
        check(snap.length < 200_000, "snapshot gzip size reasonable: " + snap.length);
        EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(sf.create("snap2_" + tag), cfg);
        int n = e2.restoreGzipSnapshot(snap, now + 5000);
        check(n == 42, "restored count: " + n); // keep + 40 + pref
        check(e2.recall("銀河の約束 共同体験", now + 6000).ids().contains(keep), "restored memory recallable");
        check(!e2.recall("秘密の鍵", now + 6000).hits.stream().anyMatch(h -> h.record.text.contains("秘密の鍵")), "deleted memory absent after restore");
        check(e2.relationship(now + 6000).currentSlots.containsKey("pref:tea"), "slot restored");
        e2.close(); e.close();
    }

    static void testReopenPersistence() throws Exception {
        Path db = tempDir.resolve("reopen.db");
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 32; cfg.chunkSize = 8;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        long now = T0;
        e.beginBatch();
        long a = id(e.remember(ep("再起動後も残る記憶 千年前の誓い", "W0", "p:a", "ミナ", 85, now - 300 * EpisodicMemoryEngine.DAY_MS), now));
        long b = id(e.remember(ep("削除する記憶 秘密の地図", "W0", "", "", 85, now), now));
        for (int i = 0; i < 50; i++) id(e.remember(ep("通常の記憶 " + i, "W0", "", "", 55, now - i * 60_000L), now));
        e.endBatch(now);
        e.setPreference("coffee", false, "コーヒーは苦手", MemoryRecord.Provenance.USER_STATED, now + 1000);
        e.delete(b, now + 2000);
        e.flush(); e.close();
        long dbSize = Files.size(db);
        check(dbSize > 0, "db file exists");
        EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        check(e2.stats().hot + e2.stats().cold == 52, "counts after reopen: " + e2.stats().toJson());
        check(e2.recall("千年前の誓い", now + 10_000).ids().contains(a), "old memory recalled after reopen");
        check(e2.recall("秘密の地図", now + 10_000).hits.stream().noneMatch(h -> h.record.id == b), "deleted absent after reopen");
        check(e2.relationship(now + 10_000).currentSlots.containsKey("pref:coffee"), "slot after reopen");
        long c = id(e2.remember(ep("再起動後の新規記憶", "W1", "", "", 60, now + 20_000), now + 20_000));
        check(c > b && c > a, "next id monotonic after reopen: " + c);
        e2.close();
    }

    static void testLatencySmoke() throws Exception {
        Path db = tempDir.resolve("latency_smoke.db");
        EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 128; cfg.chunkSize = 32;
        EpisodicMemoryEngine e = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        long now = T0;
        e.beginBatch();
        for (int i = 0; i < 1500; i++) {
            id(e.remember(ep("場面 " + i + " で登場人物が港や図書館で会話した 記録番号 " + (i * 7 + 3), "W" + (i % 5), "", "", 40 + (i % 40), now - (i % 700) * EpisodicMemoryEngine.DAY_MS), now));
        }
        e.endBatch(now);
        for (int w = 0; w < 8; w++) e.recall("記録番号 " + (w * 13 + 5) + " 港", now + 1000); // JIT / chunk-cache warmup
        long[] times = new long[40];
        int hits = 0;
        for (int i = 0; i < times.length; i++) {
            long t = System.nanoTime();
            RecallResult r = e.recall("記録番号 " + (i * 37 + 3) + " 港", now + 1000);
            times[i] = System.nanoTime() - t;
            if (!r.isEmpty()) hits++;
        }
        java.util.Arrays.sort(times);
        double p95ms = times[(int) Math.ceil(times.length * 0.95) - 1] / 1e6;
        EngineStats st = e.stats();
        System.out.printf("  [latency smoke] hot=%d cold=%d chunks=%d dbBytes=%d p95=%.2fms hits=%d/40%n",
                st.hot, st.cold, st.coldChunks, st.storeBytes, p95ms, hits);
        check(st.cold > 1000, "most rows demoted to cold tier");
        check(hits >= 35, "smoke queries hit: " + hits);
        check(p95ms < 50.0, "p95 under 50ms at 1.5k rows: " + p95ms);
        e.close();
    }
}
