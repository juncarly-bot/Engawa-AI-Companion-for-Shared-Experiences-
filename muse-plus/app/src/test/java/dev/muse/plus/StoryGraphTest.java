package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

public class StoryGraphTest {
    static final long DAY = 86400000L, T0 = 1_800_000_000_000L;

    @Test public void workReferenceAndPlayerClock() {
        var ref = NarrativeMemory.ref("星の航路 第１２話");
        assertEquals("星の航路", ref.title());
        assertEquals(12, ref.episode());
        assertEquals(3, NarrativeMemory.ref("Sky EP 3").episode());
        assertEquals(0, NarrativeMemory.ref("霧の町").episode());
        assertNull(NarrativeMemory.ref("  "));
        assertEquals((12 * 60 + 34) * 1000L, NarrativeMemory.playerClock("再生中 12:34 / 45:00"));
        assertEquals((3600 + 2 * 60 + 3) * 1000L, NarrativeMemory.playerClock("1:02:03 / 2:00:00"));
        assertEquals(-1, NarrativeMemory.playerClock("スコア 12:34"));
        assertEquals(-1, NarrativeMemory.playerClock("50:00 / 45:00"));
    }

    @Test public void duplicatesAreNoneAndOwnStatementsNeverReinforce() {
        var g = new StoryGraph("w", "w");
        assertEquals(StoryGraph.Op.ADD, g.assertFact("ミナ", "所属", "", "騎士団", StoryGraph.Status.INFERRED, 70, 0, T0, 0, "model").op());
        assertEquals(StoryGraph.Op.NONE, g.assertFact("ミナ", "所属", "", "騎士団", StoryGraph.Status.INFERRED, 60, 1000, T0, 0, "model").op());
        assertEquals(StoryGraph.Op.UPDATE, g.assertFact("ミナ", "所属", "", "騎士団", StoryGraph.Status.OBSERVED, 90, 2000, T0, 0, "screen").op());
        var f = g.facts().get(0);
        assertEquals(StoryGraph.Status.OBSERVED, f.status);
        int before = f.reinforcement;
        g.assertFact("ミナ", "所属", "", "騎士団", StoryGraph.Status.OBSERVED, 90, 3000, T0, 0, "engawa");
        assertEquals(before, f.reinforcement);
        var own = g.assertFact("ミナ", "持ち物", "", "鍵", StoryGraph.Status.CONFIRMED, 99, 4000, T0, 0, "engawa");
        assertEquals("Engawa's own claim is unverified", StoryGraph.Status.UNVERIFIED, own.fact().status);
    }

    @Test public void equalEvidenceAtTheSameMomentIsMarkedAsContradiction() {
        var g = new StoryGraph("w", "w");
        g.assertFact("カイ", "居場所", "", "港", StoryGraph.Status.INFERRED, 70, 1000, T0, 0, "model");
        var b = g.assertFact("カイ", "居場所", "", "森", StoryGraph.Status.INFERRED, 70, 20000, T0, 0, "model");
        assertEquals(StoryGraph.Op.CONTESTED, b.op());
        assertTrue(b.fact().contested && b.previous().contested);
        assertTrue(g.render(b.fact()).contains("矛盾あり"));
    }

    @Test public void aliasesNeedObservedEvidenceAndUnknownsNeverAlias() {
        var g = new StoryGraph("w", "w");
        var akira = g.resolve("アキラ", 0);
        assertFalse(g.alias(akira, "団長", StoryGraph.Status.INFERRED));
        assertTrue(g.alias(akira, "団長", StoryGraph.Status.OBSERVED));
        assertSame(akira, g.resolve("団長", 0));
        assertFalse(g.alias(akira, "男", StoryGraph.Status.CONFIRMED));
        var mina = g.resolve("ミナ", 0);
        assertFalse("an alias already used by someone else is refused", g.alias(mina, "団長", StoryGraph.Status.OBSERVED));
    }

    @Test public void impressionsChangeWithCausesButNeverTouchFactConfidence() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref("灯"), "p", "動画", "", T0);
        m.apply(NarrativeScenarioTest.note("レンが子どもを助けた", List.of("レン"), 70, "レン|立場||医師|inferred"), "", 80, "", "", T0);
        var g = m.current();
        var ren = g.lookup("レン");
        var fact = g.facts().get(0);
        int confidence = fact.confidence;
        for (int i = 0; i < 10; i++) m.apply(NarrativeScenarioTest.note("レンが村人を守った " + i, List.of("レン"), 70), "", 90, "", "", T0 + i * 1000);
        assertTrue(g.impression(ren.id).values[0] > .3);
        assertEquals("liking does not raise certainty", confidence, fact.confidence);
        assertEquals(StoryGraph.Status.INFERRED, fact.status);
        long cause = g.impression(ren.id).causes.get(0)[0];
        assertNotNull(g.findEvent(cause));
        m.forgetEvent(g.key, cause);
        assertTrue(g.impression(ren.id).causes.stream().noneMatch(c -> c[0] == cause));
    }

    @Test public void likedCharacterInTroubleSuggestsSadnessThroughTheExistingMood() {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref("灯"), "p", "動画", "", T0);
        for (int i = 0; i < 6; i++) m.apply(NarrativeScenarioTest.note("レンが仲間を助けた " + i, List.of("レン"), 70), "", 95, "", "", T0 + i);
        var applied = m.apply(NarrativeScenarioTest.note("レンが倒れた", List.of("レン"), 90), "", 90, "sad", "", T0 + 10);
        assertEquals("sad", applied.feeling());
        assertTrue(applied.valence() < -.3);
    }

    @Test public void digestsAreExtractiveIdempotentAndKeepProvenance() {
        var g = new StoryGraph("w", "w");
        for (int i = 0; i < 300; i++) {
            g.advance(StoryGraph.position(1, i * 20000L), T0 + i * 20000L);
            g.event("event", "場面" + i + (i == 3 ? " 重要な約束" : ""), List.of("ソラ"), i == 3 ? 90 : 20 + i % 30, 80, "", g.cap(), T0, 0, "");
        }
        g.rebuildDigests();
        String first = g.digests().stream().map(d -> d.text).toList().toString();
        g.rebuildDigests();
        assertEquals(first, g.digests().stream().map(d -> d.text).toList().toString());
        int dropped = g.compact(g.cap() - 20 * 60000L, 1200, 55);
        assertTrue(dropped > 100);
        String before = g.digests().stream().map(d -> d.text).toList().toString();
        g.compact(g.cap() - 20 * 60000L, 1200, 55);
        assertEquals("repeated compaction does not rewrite summaries", before, g.digests().stream().map(d -> d.text).toList().toString());
        for (var d : g.digests()) for (long id : d.sources) {
            var e = g.findEvent(id);
            assertNotNull("every digest line points to a retained event", e);
            assertTrue(d.text.contains(e.text));
        }
        assertTrue(g.events().stream().anyMatch(e -> e.text.contains("重要な約束")));
        assertTrue(g.digests().stream().anyMatch(d -> d.level == 1 && d.pruned > 0));
    }

    @Test public void jsonRoundTripKeepsEverything() throws Exception {
        var m = new NarrativeMemory(new NarrativeScenarioTest.MapStore());
        m.bind(NarrativeMemory.ref("往復 第2話"), "p", "動画", "", T0);
        m.apply(NarrativeScenarioTest.note("ミナが嘘をついた", List.of("ミナ", "男"), 70, "ミナ|関係|男||敵|inferred"), "", 80, "", "", T0);
        m.userComment("ミナが好き", T0);
        var g = m.current();
        var copy = StoryGraph.fromJson(g.toJson());
        assertEquals(g.toJson(), copy.toJson());
        assertTrue(copy.entities().stream().anyMatch(e -> e.provisional));
    }

    @Test public void preferencesNeedRepeatedUserEvidenceOnSeveralDays() {
        var b = new Bond();
        assertEquals(1, Bond.polarity("この作品すごく面白い"));
        assertEquals(-1, Bond.polarity("面白くない"));
        assertEquals(-1, Bond.polarity("ちょっと退屈"));
        assertEquals(0, Bond.polarity("次は何話？"));
        b.signal("user", "ミステリー", 1, T0, "a");
        b.signal("user", "ミステリー", 1, T0 + 1000, "a");
        b.signal("user", "ミステリー", 1, T0 + 2000, "a");
        assertTrue("one day is not enough", b.preferences(T0 + 3000).isEmpty());
        b.signal("user", "ミステリー", 1, T0 + 2 * DAY, "b");
        var p = b.preferences(T0 + 2 * DAY);
        assertEquals(1, p.size());
        assertTrue(p.get(0).describe(), p.get(0).describe().contains("推測") && p.get(0).confidence() < 90);
        var old = new Bond.Evidence("x");
        old.signals.add(new Bond.Signal(T0, "a", 1));
        assertTrue("old enthusiasm fades", Bond.score(old, T0 + 90 * DAY) < .2);
        b.forgetWork("a", "A");
        assertTrue(b.preferences(T0 + 2 * DAY).isEmpty());
        var restored = Bond.fromJson(b.toJson());
        assertEquals(b.toJson(), restored.toJson());
    }
}
