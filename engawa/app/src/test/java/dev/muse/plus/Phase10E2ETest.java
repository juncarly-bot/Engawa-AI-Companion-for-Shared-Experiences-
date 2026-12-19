package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Regressions for the independent End-to-End evaluation findings fixed after the first Phase 10 review. */
public class Phase10E2ETest {
    static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        public String read(String key) { return map.get(key); }
        public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        public void delete(String key) { map.remove(key); }
        public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    private static final long T0 = 1_800_000_000_000L;

    // ------------------------------------------------------------------ E2E-008 (REG-E2E06)
    @Test public void dialogueSubtitleIsNotGameOutcome() {
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("あの試合は私たちの負けね"));
        assertEquals(PerceptionRules.Outcome.NONE, PerceptionRules.outcome("ミナ「あの試合は私たちの負けね」"));
        // Real game result screens stay detected.
        assertEquals(PerceptionRules.Outcome.LOSS, PerceptionRules.outcome("YOU LOSE\nK.O.\nGAME OVER"));
        assertEquals(PerceptionRules.Outcome.LOSS, PerceptionRules.outcome("DEFEATED\nRETRY?"));
        assertEquals(PerceptionRules.Outcome.WIN, PerceptionRules.outcome("BOSS DEFEATED"));
        assertEquals(PerceptionRules.Outcome.WIN, PerceptionRules.outcome("RESULTS\nSTAGE CLEAR\nVICTORY"));
        var low = new VisualStats.Stats(0, 0, 0, .4, 0);
        var packet = PerceptionPacket.build(1_000_000, "anime", "動画", "ミナ「あの試合は私たちの負けね」", null, 0, 0,
                low, List.of(), null, "", List.of(), "none", -40, true);
        assertNotEquals("defeat_or_ko", packet.eventType());
        assertFalse(packet.abstainDueToConflict());
    }

    // ------------------------------------------------------------------ E2E-007 subtitle/audio contradiction + correction
    @Test public void generalSubtitleSpeechContradictionIsFlagged() {
        assertTrue(PerceptionRules.conflict("カイ「鍵は海に捨てた」", "図書館の鍵はぼくが預かっている"));
        assertTrue(PerceptionRules.conflict("カイ「鍵は海に捨てた」", "鍵は金庫にしまった"));
        assertFalse(PerceptionRules.conflict("ミナ「この栞には、まだ誰も知らない仕掛けがあるの」",
                "この栞にはまだ誰も知らない仕掛けがあるの"));
        assertFalse(PerceptionRules.conflict("今日の天気 晴れ", "負けた 勝った"));
    }

    @Test public void conflictingObservedClaimIsDowngradedAndUserCorrectionBecomesConfirmed() {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        m.bind(NarrativeMemory.ref("風待ちの図書館 第3話"), "player", "動画", "", T0);
        var claim = new StoryNote.Claim("鍵", "場所", "", "海", "observed");
        var note = new StoryNote("カイは鍵を海に捨てたと話した", List.of("カイ"), List.of(claim), "", "", "", "", 65);
        m.apply(note, "風待ちの図書館 第3話\nカイ「鍵は海に捨てた」 鍵は金庫にしまった", 86, "", "", T0 + 10_000);
        var sea = m.current().facts().stream().filter(f -> "海".equals(f.value)).findFirst().orElseThrow();
        assertEquals("conflicting evidence must not be stored as OBSERVED", StoryGraph.Status.INFERRED, sea.status);
        // The user's correction retracts 海 and records 金庫 as user-confirmed.
        m.userComment("字幕が間違ってるよ。鍵は海じゃなくて金庫にしまったんだよ", T0 + 40_000);
        assertTrue(m.current().facts().stream().anyMatch(f -> "海".equals(f.value) && f.retracted));
        var safe = m.current().facts().stream().filter(f -> "金庫".equals(f.value)).findFirst().orElseThrow();
        assertEquals(StoryGraph.Status.CONFIRMED, safe.status);
        assertEquals("場所", safe.relation);
        var recalled = m.context("鍵はどこにある 海 金庫", T0 + 60_000, 800);
        assertTrue(recalled.text(), recalled.text().contains("金庫"));
        assertFalse("retracted sea value must not remain an active core fact", recalled.core().contains("海"));
        assertTrue("the correction comment itself may mention 海", recalled.text().contains("海"));
    }

    // ------------------------------------------------------------------ E2E-010 stale in-process recall index
    @Test public void removedEntryDisappearsFromInProcessRecallIndex() throws Exception {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        JSONObject row = new JSONObject().put("id", 7).put("kind", "episode")
                .put("body", "ミナは合言葉「あおいひかり」を壁に書いた").put("source", "user")
                .put("weight", 5).put("updated", T0).put("confidence", 100).put("disabled", 0);
        m.indexEntries(List.of(row));
        assertTrue(m.context("あおいひかり 合言葉", T0 + 1000, 800).text().contains("あおいひかり"));
        m.indexEntries(new ArrayList<>());
        assertFalse("deleted row stays in the in-process recall index",
                m.context("あおいひかり 合言葉", T0 + 2000, 800).text().contains("あおいひかり"));
    }

    // ------------------------------------------------------------------ E2E-010 work deletion
    @Test public void deletingWorkDropsEntriesNamingItAndReindexDoesNotResurrectThem() throws Exception {
        var store = new MapStore();
        var m = new NarrativeMemory(store);
        var ref = NarrativeMemory.ref("静かなページ 第4章");
        assertEquals("静かなページ", ref.title());
        m.bind(ref, "player", "読書", "", T0);
        JSONObject memo = new JSONObject().put("id", 11).put("kind", "episode")
                .put("body", "読書メモ：静かなページの栞は星印").put("source", "user")
                .put("weight", 4).put("updated", T0).put("confidence", 100).put("disabled", 0);
        m.indexEntries(List.of(memo));
        assertTrue(m.context("星の印 栞 静かなページ", T0 + 1000, 800).text().contains("星印"));
        m.deleteWork(ref.key());
        assertFalse("deleted work's reading memo must leave narrative recall",
                m.context("星の印 栞 静かなページ", T0 + 2000, 800).text().contains("星印"));
        // The Store re-index can still deliver the row in the same process; it must stay suppressed.
        m.indexEntries(List.of(memo));
        assertFalse("re-index must not resurrect the deleted work's memo",
                m.context("星の印 栞 静かなページ", T0 + 3000, 800).text().contains("星印"));
    }

    // ------------------------------------------------------------------ F-018 / E2E-011 one-kanji retrieval on reachable path
    @Test public void singleKanjiQueryWorksInRulesAndMemoryRank() {
        String body = "ミナは星灯りの鍵を3人で守っていた";
        assertTrue(Rules.relevance("鍵", body) > 0);
        assertTrue(MemoryRank.score("episode", body, "user", 3, T0, 100, false, "鍵", T0 + 1000) >= 0);
    }

    // ------------------------------------------------------------------ E2E-012 lively + user speaking blocks bubble too
    @Test public void livelyModeHoldsBubbleWhileUserSpeaks() {
        var ctx = new ContextEngine();
        ctx.userSpeech(1000);
        var sit = ctx.snapshot(2000);
        var proposal = new CompanionPolicy.Proposal("speak", 95, "一緒に見ようね", "happy", "", 500, true, 40000, "",
                List.of(), true);
        var lively = new CompanionPolicy.Settings(76, 0, .5f, false, true, 92, true);
        var calm = new CompanionPolicy.Settings(76, 0, .5f, false, true, 92, false);
        var live = CompanionPolicy.decide(sit, proposal, lively);
        assertFalse("lively must not show a bubble while the user is speaking", live.speaks());
        assertFalse(live.voice());
        assertFalse(CompanionPolicy.decide(sit, proposal, calm).speaks());
        // Without user speech lively still comments in a bubble but not aloud during media dialogue.
        var quiet = new ContextEngine();
        quiet.snapshot(0);
        assertTrue(CompanionPolicy.decide(quiet.snapshot(1000), proposal, lively).speaks());
    }

    // ------------------------------------------------------------------ E2E-002 body presence semantics
    @Test public void bodyPresenceNeverGuessesWinFromBooleanOutcome() {
        var input = new BodyPresence.Inputs(1000L, "ゲーム", "idle", false, false, false, true, false, false, false,
                false, true, false, false, false, false);
        var legacy = new BodyPresence().tick(input);
        assertTrue(legacy == null || !"win".equals(legacy.animation()));
        var loss = new BodyPresence().tick(input, BodyPresence.Result.LOSS);
        assertNotNull(loss);
        assertEquals("lose", loss.animation());
        var conserving = new BodyPresence.Inputs(1000L, "ゲーム", "idle", false, false, true, true, false, false,
                false, false, true, false, false, false, false);
        var calm = new BodyPresence().tick(conserving, BodyPresence.Result.WIN);
        assertTrue(calm == null || !"win".equals(calm.animation()));
        var bm = new BodyMotion();
        assertNotNull(bm.choose("loss", 1000L, true, 76, 75, 65, 0.5, 1.0f));
        assertNull("same-frame win must not overwrite loss", bm.choose("win", 1000L, false, 76, 75, 65, 0.5, 1.0f));
    }

    // ------------------------------------------------------------------ E2E-009 static outcome reflex does not re-fire
    @Test public void repeatedStaticOutcomeReflexFiresOnlyOnce() {
        var reflex = new BodyReflex();
        var first = reflex.choose(1000L, new BodyReflex.Inputs("ゲーム", "loss", "", false, false, false, "", .75,
                false, false, false, false));
        assertNotNull(first);
        for (long t = 2000; t <= 6000; t += 1000) {
            assertNull("same static defeat screen must not re-fire at " + t,
                    reflex.choose(t, new BodyReflex.Inputs("ゲーム", "loss", "", false, false, false, "", .75,
                            false, false, false, false)));
        }
        var nextScene = reflex.choose(7000L, new BodyReflex.Inputs("ゲーム", "win", "", true, false, false, "", .75,
                false, false, false, false));
        assertNotNull("a new result screen still reacts", nextScene);
        assertEquals("win", nextScene.animation());
    }

    // ------------------------------------------------------------------ E2E-003 save after clearAll shape
    @Test public void freshEngineWithNoRetentionReturnsEmptyState() throws Exception {
        AutonomyParityTest.load();
        var config = AutonomyParityTest.config();
        AutonomyEngine.Model none = new AutonomyEngine.Model() {
            @Override public Reply think(JSONObject context, String model, boolean allowed) { return new Reply(null, false); }
            @Override public Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean allowed) { return new Reply(null, false); }
        };
        var fresh = AutonomyState.load(config, none, null);
        assertEquals("fresh engine + Retention(false,false) must not write a post-clearAll state",
                "", AutonomyState.save(fresh, new AutonomyState.Retention(false, false)));
    }

    // ------------------------------------------------------------------ E2E-009 no boredom rest on static outcome screen
    @Test public void boredomGestureDoesNotFireOnStaticOutcomeScreen() throws Exception {
        AutonomyParityTest.load();
        AutonomyEngine.Model none = new AutonomyEngine.Model() {
            @Override public Reply think(JSONObject context, String model, boolean allowed) { return new Reply(null, false); }
            @Override public Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean allowed) { return new Reply(null, false); }
        };
        var engine = new AutonomyEngine(AutonomyParityTest.config(), none);
        var frame = new AutonomyTypes.Frame("abcdef0123456789", "", .5, .1);
        for (int i = 0; i < 8; i++) {
            double t = 100 + i;
            var tick = new AutonomyTypes.Tick("t" + i, "app|", 1, t, 12, "app", "ゲーム", "", -1, "",
                    "星灯りの塔\nRESULT\nDEFEATED\nRETRY?", frame, List.of(), "", false, null, null, "", false, false,
                    false, true, false, List.of(), List.of(), "", "", List.of());
            var result = engine.step(tick, List.of(), List.of());
            assertNotNull(result.decision());
            assertNotEquals("boredom rest must not fire on a static defeat screen",
                    "AUTONOMOUS_BOREDOM_SHIFT", result.decision().reasonCode());
        }
    }
}
