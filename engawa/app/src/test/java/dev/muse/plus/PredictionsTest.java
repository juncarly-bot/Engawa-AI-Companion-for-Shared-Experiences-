package dev.muse.plus;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/** Predictions and their device-judged answer check (mock observations, simulated clock). */
public class PredictionsTest {
    static final long MIN = 60000L, T0 = NarrativeScenarioTest.T0;
    static final String EXPECT = "アキラが井戸から青い鍵を取り出す";

    static String at(long minute) { return String.format("%d:%02d / 24:00", minute, 0); }

    static NarrativeMemory watching(NarrativeScenarioTest.MapStore store, long minute) {
        var m = new NarrativeMemory(store);
        m.bind(NarrativeMemory.ref("霧の町 第1話"), "player", "動画", at(minute), T0 + minute * MIN);
        return m;
    }

    static void see(NarrativeMemory m, long minute, String scene, Map<Long, String> checks) {
        m.bind(NarrativeMemory.ref("霧の町 第1話"), "player", "動画", at(minute), T0 + minute * MIN);
        m.apply(NarrativeScenarioTest.note(scene, List.of("アキラ"), 70), scene, 80, "", "", T0 + minute * MIN, checks);
    }

    /** Scene at minute 2, prediction at minute 3. */
    static Predictions.Prediction predicted(NarrativeMemory m, int confidence) {
        see(m, 2, "アキラが青い鍵を古い井戸に隠した", Map.of());
        m.bind(NarrativeMemory.ref("霧の町 第1話"), "player", "動画", at(3), T0 + 3 * MIN);
        var p = m.predict("player", new Predictions.Guess("アキラ", EXPECT, "アキラが青い鍵を井戸に隠した", confidence),
                false, "アキラ 青い鍵 井戸", "きっと鍵を取りに戻りますわ", T0 + 3 * MIN);
        assertNotNull(p);
        return p;
    }

    @Test public void hitIsJudgedFromALaterObservationAndFeelsLikeJoy() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        var p = predicted(m, 60);
        see(m, 10, "アキラが井戸から青い鍵を取り出した", Map.of());
        var r = m.takeSettled();
        assertEquals(1, r.size());
        assertEquals(Predictions.Status.HIT, p.status);
        assertEquals("win", r.get(0).feeling().event());
        assertTrue(m.current().events().stream().anyMatch(e -> "check".equals(e.kind) && e.text.contains("的中")));
        assertTrue(m.predictionPrompt("player"), m.predictionPrompt("player").contains("答え合わせ済み"));
    }

    @Test public void confidentMissIsSurpriseAndPartialNeedsTheModelHintAndWords() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        var p = predicted(m, 80);
        see(m, 10, "アキラは井戸から青い鍵を取り出さなかった", Map.of());
        assertEquals(Predictions.Status.MISS, p.status);
        assertEquals("surprise", m.takeSettled().get(0).feeling().event());

        var m2 = watching(new NarrativeScenarioTest.MapStore(), 0);
        var q = predicted(m2, 50);
        see(m2, 10, "アキラが井戸から何かを探した", Map.of(q.id, "partial"));
        assertEquals("searching is not taking out, whatever the model says", Predictions.Status.OPEN, q.status);
        see(m2, 11, "ミナが井戸から青い鍵を取り出した", Map.of());
        assertEquals("someone else did it", Predictions.Status.PARTIAL, q.status);
        assertEquals("interesting", m2.takeSettled().get(0).feeling().event());
    }

    @Test public void modelClaimWithoutMatchingScreenWordsIsIgnored() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        var p = predicted(m, 60);
        see(m, 10, "ミナが市場で果物を買った", Map.of(p.id, "hit"));
        assertEquals(Predictions.Status.OPEN, p.status);
        assertTrue(m.takeSettled().isEmpty());
    }

    @Test public void theFrameThatProducedAGuessAndARewatchedEarlierSceneNeverJudgeIt() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        var p = predicted(m, 60);
        see(m, 3, "アキラが井戸から青い鍵を取り出した", Map.of());
        assertEquals("same position", Predictions.Status.OPEN, p.status);
        see(m, 1, "アキラが井戸から青い鍵を取り出した", Map.of());
        assertEquals("rewatching before the prediction", Predictions.Status.OPEN, p.status);
        assertFalse("a prediction made later in the story is not shown while rewatching earlier",
                m.predictionPrompt("player").contains(EXPECT));
    }

    @Test public void ungroundedDuplicateAndExcessPredictionsAreRejected() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        predicted(m, 60);
        assertNull("basis unrelated to anything observed", m.predict("player",
                new Predictions.Guess("ミナ", "ミナが王になる", "原作では王になるから", 70), false, "アキラ 青い鍵 井戸", "", T0 + 4 * MIN));
        assertNull("duplicate of an open one", m.predict("player",
                new Predictions.Guess("アキラ", EXPECT, "アキラが青い鍵を井戸に隠した", 60), false, "アキラ 青い鍵 井戸", "", T0 + 4 * MIN));
        assertNotNull(m.predict("player", new Predictions.Guess("アキラ", "アキラが町を出る", "アキラが青い鍵を隠した", 40), false, "アキラ 青い鍵", "", T0 + 4 * MIN));
        assertNotNull(m.predict("player", new Predictions.Guess("アキラ", "アキラが鍵を壊す", "アキラが青い鍵を隠した", 40), false, "アキラ 青い鍵", "", T0 + 4 * MIN));
        assertNull("at most three open per work", m.predict("player",
                new Predictions.Guess("アキラ", "アキラが泣き出す", "アキラが青い鍵を隠した", 40), false, "アキラ 青い鍵", "", T0 + 4 * MIN));
        var strong = m.predict("player", new Predictions.Guess("アキラ", "アキラが鍵を海に捨てる", "アキラが青い鍵を隠した", 80), false, "アキラ 青い鍵", "", T0 + 5 * MIN);
        assertNotNull("a more confident guess replaces the weakest open one", strong);
        assertEquals(3, m.predictions().all().stream().filter(p -> p.status == Predictions.Status.OPEN).count());
        assertTrue(m.takeSettled().isEmpty());
    }

    /** Kinds of proposals Qwen3.5 4B made in tools/eval that are not predictions. */
    @Test public void questionsAlternativesPlaceholdersRestatementsAndUnseenPeopleAreNotRecorded() {
        String seen = "アキラがカイを止めた。権利書を取り戻す ミナ 灯台 雷の竜が出現した";
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("game", "次は火の攻撃か？", "雷の竜が出現した", seen));
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("アキラ", "アキラがカイを倒すか和解するか", "アキラがカイを止めた", seen));
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("トキ", "トキの正体は誰か", "トキの不在", "トキの不在"));
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("", "朝5時起きがどう影響したか", "朝5時起き", "朝5時起き"));
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("ミナ", "ミナが灯台の重みに気づくか、祖父の話を続ける", "灯台の重要性", "ミナ 灯台の重要性"));
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("", "なぜこの本が記録がないのか説明する", "貸し出し記録がない", "貸し出し記録がない"));
        assertNull(Predictions.rejectReason("アキラ", "アキラはミナに嘘をつき続ける", "アキラはカイの命令に屈した", "アキラ ミナ カイの命令に屈した"));
        // From the Qwen3.5 4B run in tools/eval (feature/judgement-and-stability).
        assertEquals("疑問・二択・推量だけ", Predictions.rejectReason("ハル", "ハルは鍵をどう使うか考え込む", "銀の鍵をポケットに入れた", "ハルは銀の鍵をポケットに入れた"));
        assertEquals("台詞の言い直し", Predictions.rejectReason("", "この灯台は守る", "アキラが約束した", "アキラ「約束する。この灯台は守る」"));
        assertEquals("すでに観測済み", Predictions.rejectReason("カイ", "カイは灯台の秘密を隠した罪で捕まった", "カイが警察に連行された", "カイが警察に連行された"));
        assertEquals("すでに観測済み", Predictions.rejectReason("アキラ", "アキラがカイに勝利し権利書を取り戻す", "アキラがカイを止め", seen));
        assertEquals("未観測の人物", Predictions.rejectReason("ユウ", "ユウが灯台を守る", "ミナが灯台を守る", seen));
        assertNull(Predictions.rejectReason("ミナ", "ミナが灯台を売る", "カイが灯台を欲しがる", seen + " カイ「灯台を売れ」"));
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        see(m, 2, "アキラが青い鍵を古い井戸に隠した", Map.of());
        assertNull("confidence 0 is the copied placeholder", m.predict("player",
                new Predictions.Guess("アキラ", "アキラが町を出る", "アキラが青い鍵を隠した", 0), false, "アキラ 青い鍵", "", T0 + 3 * MIN));
        assertNull("confidence missing", m.predict("player",
                new Predictions.Guess("アキラ", "アキラが町を出る", "アキラが青い鍵を隠した", -1), false, "アキラ 青い鍵", "", T0 + 3 * MIN));
    }

    @Test public void aChangeOfMindKeepsTheOldPredictionAsMadeAndLinksTheHistory() {
        var store = new NarrativeScenarioTest.MapStore();
        var m = watching(store, 0);
        var first = predicted(m, 60);
        m.bind(NarrativeMemory.ref("霧の町 第1話"), "player", "動画", at(6), T0 + 6 * MIN);
        var second = m.predict("player", new Predictions.Guess("アキラ", "アキラが井戸の鍵を海に捨てる", "アキラが青い鍵を井戸に隠した", 70),
                false, "アキラ 青い鍵 井戸", "", T0 + 6 * MIN);
        assertNotNull(second);
        assertEquals("same subject, overlapping expectation: a revision", Predictions.Status.REVISED, first.status);
        assertEquals(second.id, first.revisedBy);
        assertEquals(first.id, second.revises);
        assertEquals("the old record is not rewritten", EXPECT, first.expect);
        assertEquals(60, first.confidence);
        assertEquals(T0 + 3 * MIN, first.made);
        var explicit = m.predict("player", new Predictions.Guess("アキラ", "アキラが町を出る", "アキラが青い鍵を隠した", 50, second.id),
                false, "アキラ 青い鍵", "", T0 + 7 * MIN);
        assertEquals("the model named the one it reconsiders", Predictions.Status.REVISED, second.status);
        var chain = m.predictions().history(explicit.id);
        assertEquals(List.of(first.id, second.id, explicit.id), chain.stream().map(p -> p.id).toList());
        see(m, 12, "アキラが井戸から青い鍵を取り出した", Map.of());
        assertEquals("a revised prediction is not judged", Predictions.Status.REVISED, first.status);
        assertFalse(m.predictionPrompt("player").contains("答え合わせ済み:\n予想#" + first.id));
        m.save();
        var again = new NarrativeMemory(store);
        assertEquals(second.id, again.predictions().find(first.id).revisedBy);
        assertEquals(Predictions.Status.REVISED, again.predictions().find(first.id).status);
        assertEquals(1, Predictions.guess("{\"predict\":{\"about\":\"アキラ\",\"expect\":\"x\",\"basis\":\"y\",\"confidence\":50,\"revises\":1}}").revises());
    }

    @Test public void openStoryPredictionsExpireAsUndecidableWithoutFeelings() {
        var m = watching(new NarrativeScenarioTest.MapStore(), 0);
        var p = predicted(m, 60);
        for (int ep = 2; ep <= 6; ep++) {
            if (ep == 4) assertEquals("still open three episodes later", Predictions.Status.OPEN, p.status);
            m.bind(NarrativeMemory.ref("霧の町 第" + ep + "話"), "player", "動画", at(5), T0 + ep * 30 * MIN);
            m.apply(NarrativeScenarioTest.note("ミナが歌った", List.of("ミナ"), 40), "", 60, "", "", T0 + ep * 30 * MIN, Map.of());
        }
        assertEquals(Predictions.Status.UNDECIDABLE, p.status);
        assertTrue(m.takeSettled().isEmpty());
    }

    @Test public void gameRoundBannersSettleWinAndLossPredictions() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        var win = m.predict("game.app", new Predictions.Guess("game", "このラウンドは勝てる", "体力が残り少ない敵", 70), true,
                "敵 体力 残り少ない", "", T0);
        assertNotNull(win);
        assertEquals("win", win.kind);
        m.round("game.app", true, T0 + MIN);
        assertEquals(Predictions.Status.HIT, win.status);
        var lose = m.predict("game.app", new Predictions.Guess("game", "次は負けそう", "敵の数が多い", 60), true, "敵 数 多い", "", T0 + 2 * MIN);
        m.round("game.app", true, T0 + 3 * MIN);
        assertEquals(Predictions.Status.MISS, lose.status);
        assertEquals(2, m.takeSettled().size());
    }

    @Test public void gameEventPredictionsAreCheckedAgainstTheScreenWithoutAWork() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        var p = m.predict("game.app", new Predictions.Guess("game", "次は氷のステージで雪の巨人が出る", "氷の城の看板が見えた", 70), true,
                "氷の城の看板が見えた", "", NarrativeScenarioTest.T0);
        assertNotNull(p);
        assertEquals("event", p.kind);
        m.observeApp("game.app", "氷の城の看板が見えた", NarrativeScenarioTest.T0, Map.of());
        assertEquals("not by the frame that produced it", Predictions.Status.OPEN, p.status);
        m.observeApp("game.app", "STAGE 3 氷のステージ 雪の巨人が出る！", NarrativeScenarioTest.T0 + MIN, Map.of());
        assertEquals(Predictions.Status.HIT, p.status);
    }

    @Test public void predictionsPersistAndAreDeletedWithTheirWork() {
        var store = new NarrativeScenarioTest.MapStore();
        var m = watching(store, 0);
        var p = predicted(m, 60);
        m.save();
        var again = new NarrativeMemory(store);
        assertEquals(EXPECT, again.predictions().find(p.id).expect);
        String key = m.current().key;
        again.deleteWork(key);
        assertTrue(again.predictions().all().isEmpty());
        assertTrue(Predictions.fromJson(store.read("predictions")).all().isEmpty());
    }

    @Test public void parsesGuessAndChecksAsUntrustedData() {
        var g = Predictions.guess("{\"action\":\"speak\",\"predict\":{\"about\":\"アキラ\",\"expect\":\"鍵を取り戻す\",\"basis\":\"鍵を隠した\",\"confidence\":0.7}}");
        assertEquals(70, g.confidence());
        assertNull(Predictions.guess("{\"predict\":{\"expect\":123,\"basis\":\"x\"}}"));
        assertEquals(Map.of(3L, "hit"), Predictions.checks("{\"check\":[{\"id\":3,\"result\":\"hit\"},{\"id\":4,\"result\":\"maybe\"}]}"));
    }
}
