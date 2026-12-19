package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 11 Stage 2 adoption tests: compact chunk index, gzip cold rehydration, semantic + lexical retrieval,
 * numeric/person/time queries, correction/deletion, shared-experience memory, grounding abstention and the
 * frozen reranker asset. All pure JVM over InMemoryStore; AndroidSqliteStore is covered on-device by
 * Phase11MemoryStage2DeviceTest.
 */
public class Stage2FeaturesJVMTest {
    private static final long NOW = 1_780_000_000_000L;
    private static final long DAY = 86_400_000L;

    private static RememberRequest ep(String text, String work, String person, String personId, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).person(person, personId).importance(importance).at(at, at).allowMerge(false);
    }

    @Test public void groundingRefusesAiInferenceForUserFactQuestions() {
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), new EngineConfig());
        engine.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "既存の記憶 8", MemoryRecord.Provenance.AI_INFERRED)
                .allowMerge(false).importance(60).sourceRef("entry:8"), NOW + 8);
        RecallResult res = engine.recall("既存の記憶 8", NOW + 2000);
        assertTrue("AI inference must not answer a user-fact question", res.abstained);
        assertTrue(res.hits.isEmpty());
        assertTrue(res.abstainReason.startsWith("grounding:"));
        engine.close();
    }

    @Test public void groundingAbstainsOnMissingAnchorButAnswersSupportedUserFact() {
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), new EngineConfig());
        engine.remember(ep("灯台の鍵は海に捨てた", "灯台の秘密", "", "", 80, NOW - DAY), NOW);
        RecallResult hit = engine.recall("鍵はどこに捨てた？", NOW);
        assertFalse("supported user fact is answerable: " + hit.abstainReason, hit.abstained);
        assertFalse(hit.hits.isEmpty());
        assertEquals("灯台の鍵は海に捨てた", hit.hits.get(0).record.text);
        RecallResult miss = engine.recall("金庫の暗証番号は？", NOW);
        assertTrue("ungrounded query abstains", miss.abstained);
        assertTrue(miss.hits.isEmpty());
        engine.close();
    }

    @Test public void semanticRetrievalFindsJapaneseMemoryByMorphologyAndSynonyms() {
        EngineConfig cfg = new EngineConfig();
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), cfg);
        engine.remember(ep("ミナは静かな音楽が好きで、夜にコーヒーを飲む", "港の別れ", "ミナ", "p:mina", 70, NOW - 2 * DAY), NOW);
        engine.remember(ep("トウマは辛い料理が苦手だ", "港の別れ", "トウマ", "p:touma", 55, NOW - DAY), NOW);
        RecallResult music = engine.recall("ミナの好みの音楽は？", NOW);
        assertFalse("preference recall: " + music.abstainReason, music.abstained);
        assertTrue(music.hits.stream().anyMatch(h -> h.record.personId.equals("p:mina")));
        RecallResult spicy = engine.recall("トウマが苦手な料理は？", NOW);
        assertFalse("person-scoped recall: " + spicy.abstainReason, spicy.abstained);
        assertTrue(spicy.hits.stream().anyMatch(h -> h.record.personId.equals("p:touma")));
        engine.close();
    }

    @Test public void numericPersonAndTimeQueriesStayScopedAndCorrect() {
        EngineConfig cfg = new EngineConfig();
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), cfg);
        long old = NOW - 300 * DAY;
        engine.remember(ep("アオイは300年前の時計台を訪れた 合言葉 あおいひかり", "時計台", "アオイ", "p:aoi", 85, old), NOW);
        engine.remember(ep("アオイは去年、灯台で3冊の本を読んだ", "灯台", "アオイ", "p:aoi", 60, NOW - 30 * DAY), NOW);
        engine.remember(ep("ユイは去年、灯台で5冊の本を読んだ", "灯台", "ユイ", "p:yui", 60, NOW - 30 * DAY), NOW);
        RecallResult counter = engine.recall("アオイは去年、灯台で何冊の本を読んだ？", NOW);
        assertFalse("counter recall: " + counter.abstainReason, counter.abstained);
        assertTrue(counter.hits.stream().anyMatch(h -> h.record.text.contains("3冊")));
        assertTrue("person scope excludes the other person's count",
                counter.hits.stream().noneMatch(h -> h.record.text.contains("5冊")));
        RecallResult identity = engine.recall("時計台の合言葉は？", NOW);
        assertFalse("identity recall: " + identity.abstainReason, identity.abstained);
        assertEquals("あおいひかり", identity.hits.get(0).record.text.contains("あおいひかり") ? "あおいひかり" : "");
        engine.close();
    }

    @Test public void correctionAndDeletionNeverResurfaceAcrossReopen() {
        InMemoryStore store = new InMemoryStore();
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 16;
        cfg.chunkSize = 8;
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);
        engine.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "合言葉はあおいひかり", MemoryRecord.Provenance.USER_STATED)
                .slot("secret:codeword", "あおいひかり").allowMerge(false), NOW);
        long wrong = engine.remember(ep("トウマは裏切り者だ 秘密のメモ", "", "", "", 70, NOW - DAY), NOW).id;
        for (int i = 0; i < 30; i++) engine.remember(ep("雑談の記録 " + i + " 番号 " + (i * 7), "雑談", "", "", 40, NOW - i * 3600_000L), NOW);
        // correction via authoritative slot update
        engine.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "合言葉はあおいひかり2", MemoryRecord.Provenance.USER_STATED)
                .slot("secret:codeword", "あおいひかり2").allowMerge(false), NOW + 1000);
        assertTrue(engine.delete(wrong, NOW + 2000));
        engine.flush();
        engine.close();

        EpisodicMemoryEngine reopened = new EpisodicMemoryEngine(store, cfg);
        RecallResult old = reopened.recall("合言葉はあおいひかり", NOW + 3000);
        assertTrue("old slot value no longer current: " + old.hits, old.hits.stream().noneMatch(h -> h.record.text.equals("合言葉はあおいひかり")));
        RecallResult deleted = reopened.recall("トウマは裏切り者だ 秘密のメモ", NOW + 3000);
        assertTrue("deleted memory never resurfaces", deleted.hits.stream().noneMatch(h -> h.record.id == wrong));
        assertTrue("cold postings exist for demoted rows", store.coldChunkPostingTokens() > 0);
        assertFalse("chunk vectors exist for demoted chunks", store.allChunkVectors().isEmpty());
        reopened.close();
    }

    @Test public void compactChunkPostingsAndVectorsSupportColdRecall() {
        InMemoryStore store = new InMemoryStore();
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 12;
        cfg.chunkSize = 6;
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);
        for (int i = 0; i < 48; i++) {
            String text = "共有体験 " + i + " 灯台の物語 合図 " + (1000 + i * 13) + " 人物 ミナ";
            engine.remember(ep(text, i % 2 == 0 ? "灯台" : "時計台", "", "", 50 + i % 30, NOW - i * 3600_000L), NOW);
        }
        EngineStats stats = engine.stats();
        assertTrue("cold tier populated: " + stats.toJson(), stats.cold > 20);
        assertTrue("compact chunk postings written", store.coldChunkPostingTokens() > 0);
        assertTrue("chunk centroid vectors written", store.allChunkVectors().size() > 0);
        int token = 1334; // 1000 + 334 = i=25? find an exact number present: 1000 + i*13 for i=26 => 1338
        RecallResult res = engine.recall("灯台の物語 合図 " + (1000 + 26 * 13), NOW + 1000);
        assertFalse("cold recall answered: " + res.abstainReason, res.abstained);
        assertTrue(res.hits.stream().anyMatch(h -> h.record.text.contains("合図 " + (1000 + 26 * 13))));
        byte[] snap = engine.exportGzipSnapshot(NOW + 2000);
        assertTrue(snap.length > 0 && snap.length < 500_000);
        engine.close();
        // reopen on the same store: postings and vectors must survive without rebuilding.
        EpisodicMemoryEngine reopened = new EpisodicMemoryEngine(store, cfg);
        RecallResult again = reopened.recall("灯台の物語 合図 " + (1000 + 26 * 13), NOW + 3000);
        assertFalse("cold recall after reopen: " + again.abstainReason, again.abstained);
        assertTrue(again.hits.stream().anyMatch(h -> h.record.text.contains("合図 " + (1000 + 26 * 13))));
        reopened.close();
    }

    @Test public void frozenRerankerWeightsAssetLoads() {
        EngineConfig cfg = new EngineConfig();
        cfg.rerankerWeightsFile = "src/main/assets/stage2_reranker_weights.json";
        LightweightReranker reranker = new LightweightReranker(cfg);
        assertTrue("frozen reranker asset is loaded", reranker.loadedFromFile());
        assertEquals(12, reranker.weights().size() - 1); // bias + 12 features
        assertTrue(reranker.weights().containsKey("bias"));
    }

    @Test public void spacedCounterQueriesMatchObservedSharedExperienceMemories() {
        // Regression for the 30/60/120-minute trial probes ("共同体験 0 分目"): QueryAnalysis skips whitespace before
        // the Japanese counter, so Tokens.salient on the document side must do the same or grounding over-abstains.
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), new EngineConfig());
        long at = NOW;
        engine.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC,
                        "第1話 共同体験 0 分目 灯火の島 で ミナと 2 人で見た場面", MemoryRecord.Provenance.OBSERVED)
                .work("灯火の島").person("ミナ", "p:灯火の島:ミナ").importance(70).confidence(95)
                .at(at, at).allowMerge(true).sourceRef("trial:0"), at);
        RecallResult res = engine.recall("灯火の島 共同体験 0 分目 ミナ", at + 60_000);
        assertFalse("observed shared-experience probe is grounded: " + res.abstainReason, res.abstained);
        assertTrue(res.hits.stream().anyMatch(h -> h.record.text.contains("共同体験 0 分目")));
        engine.close();
    }

    @Test public void japaneseQueryAnalysisCarriesMorphologyAndNumberTerms() {
        EngineConfig cfg = new EngineConfig();
        QueryAnalysis qa = QueryAnalysis.analyze("灯台の物語 123 は？", new ArrayList<>(), new ArrayList<>(), cfg.textConfig(), cfg);
        assertFalse(qa.terms.isEmpty());
        boolean hasNumber = false, hasMorph = false;
        for (QueryAnalysis.Term t : qa.terms) {
            if ("number".equals(t.kind)) hasNumber = true;
            if (t.flatKeys().stream().anyMatch(k -> k.startsWith("m:") || k.startsWith("lex:"))) hasMorph = true;
        }
        assertTrue("numeric term detected", hasNumber);
        assertTrue("morphology/lexical terms present", hasMorph);
    }
}
