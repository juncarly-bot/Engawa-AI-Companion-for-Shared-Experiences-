package dev.muse.plus;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Device glue of the v3 engine: sessions, ticks, the cache-friendly payload and defensive reply parsing. */
public class AutonomyBridgeTest {
    private static AutonomyBridge.Observation seen(long wall, String app, String work, String text, String user) {
        return new AutonomyBridge.Observation(wall, 20, app, work, "動画", text, "", 0x0a0b0c0d0e0f1011L,
                List.of(new AutonomyTypes.AudioEvent("歓声", .9, 1.2)), user, false, false, false, true, List.of("ミナ"), "");
    }

    @Test public void sessionsFollowAppWorkAndPauses() {
        var s = new AutonomyBridge.Sessions();
        String a = s.at("com.video", "灯台", 1_000_000);
        assertEquals(a, s.at("com.video", "灯台", 1_000_000 + 29 * 60_000L));
        String b = s.at("com.video", "灯台", 1_000_000 + 29 * 60_000L + 31 * 60_000L);
        assertNotEquals(a, b);
        assertNotEquals(b, s.at("com.game", "灯台", 1_000_000 + 61 * 60_000L));
        assertNotEquals(s.at("com.game", "", 1_000_000 + 62 * 60_000L), s.at("com.game", "ボス戦", 1_000_000 + 62 * 60_000L));
    }

    @Test public void observationBecomesAResearchTick() {
        var t = AutonomyBridge.tick(seen(86_400_000L * 3 + 5, "com.video", "灯台", "勝利！", ""), "s1", 123.5, 7);
        assertEquals("dev_7", t.tickId());
        assertEquals(3, t.day());
        assertEquals("0a0b0c0d0e0f1011", t.frame().hash());
        assertEquals("動画", t.activity());
        assertTrue(t.externalAllowed());
        assertFalse(t.protectedScreen());
        assertEquals(List.of("ミナ"), t.entities());
        assertEquals("自動", AutonomyBridge.activity("その他"));
        var blocked = AutonomyBridge.tick(new AutonomyBridge.Observation(0, 1, "x", "", "", "", "", 0, List.of(), "", false, false, false,
                false, List.of(), ""), "s", 1, 1);
        assertTrue(blocked.protectedScreen());
        assertNull(blocked.frame());
    }

    @Test public void engineOnTheDeviceReactsWithoutAnyModel() throws Exception {
        AutonomyParityTest.load();
        var engine = new AutonomyEngine(AutonomyParityTest.config(), new AutonomyEngine.Model() {
            public Reply think(JSONObject c, String m, boolean a) { return new Reply(null, false); }
            public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return new Reply(null, false); }
        });
        var s = new AutonomyBridge.Sessions();
        long wall = 1_800_000_000_000L;
        var first = engine.step(AutonomyBridge.tick(seen(wall, "com.game", "スカイランナー", "ステージ1 開始", ""), s.at("com.game", "スカイランナー", wall), wall / 1000.0, 1), List.of(), List.of()).decision();
        assertFalse(first.delegated());
        var win = engine.step(AutonomyBridge.tick(seen(wall + 40_000, "com.game", "スカイランナー", "ボス撃破！ 勝利 STAGE CLEAR", ""),
                s.at("com.game", "スカイランナー", wall + 40_000), (wall + 40_000) / 1000.0, 2), List.of(), List.of()).decision();
        assertFalse(win.delegated());
        assertNotEquals("SILENCE", win.action());
        assertTrue(win.animation(), AutonomyPersona.ALL_ANIMATIONS.contains(win.animation()));
        assertTrue(engine.emotion.state.valence > .2);
    }

    @Test public void payloadIsSortedCompactAndKeepsJapanese() throws Exception {
        var ctx = new JSONObject().put("b", 1).put("a", new JSONObject().put("z", JSONObject.NULL).put("y", .5)).put("t", "灯台\n\"守\"")
                .put("list", new JSONArray().put(true).put(1.0));
        assertEquals("{\"a\":{\"y\":0.5,\"z\":null},\"b\":1,\"list\":[true,1.0],\"t\":\"灯台\\n\\\"守\\\"\"}", AutonomyBridge.canonical(ctx));
    }

    @Test public void repliesAreParsedDefensively() throws Exception {
        assertEquals("ok", AutonomyBridge.parse("{\"text\":\"ok\"}").getString("text"));
        assertEquals("ok", AutonomyBridge.parse("<think>考え中</think>```json\n{\"text\":\"ok\"}\n```").getString("text"));
        assertEquals("ok", AutonomyBridge.parse("前置き {\"text\":\"ok\"} 後置き").getString("text"));
        assertNull(AutonomyBridge.parse("JSONではありません"));
        assertNull(AutonomyBridge.parse(null));
        assertEquals("一行目 二行目", AutonomyBridge.speakable("一行目\n二行目"));
        assertEquals(120, AutonomyText.length(AutonomyBridge.speakable("あ".repeat(300))));
    }

    @Test public void engineAnimationIdsAreExactlyTheShippedManifests() throws Exception {
        var base = new JSONObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("src/main/assets/engawa/manifest-light.json")),
                java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("sourceManifest").getJSONObject("animations");
        var extra = new JSONObject(new String(java.nio.file.Files.readAllBytes(java.nio.file.Path.of("src/main/assets/engawa/expansion/manifest-expansion.json")),
                java.nio.charset.StandardCharsets.UTF_8)).getJSONObject("animations");
        var baseIds = new java.util.TreeSet<String>(); for (var it = base.keys(); it.hasNext(); ) baseIds.add(it.next());
        var extraIds = new java.util.TreeSet<String>(); for (var it = extra.keys(); it.hasNext(); ) extraIds.add(it.next());
        assertEquals(new java.util.TreeSet<>(AutonomyPersona.BASE_ANIMATIONS), baseIds);
        assertEquals(new java.util.TreeSet<>(AutonomyPersona.EXPANSION_ANIMATIONS), extraIds);
    }

    @Test public void everyEngineAnimationHasAPlayableFallbackOrClip() {
        // 16 base + 38 expansion entries, with "sad" present in both, gives 53 unique shipped animation ids (F-008).
        assertEquals(54, AutonomyPersona.BASE_ANIMATIONS.size() + AutonomyPersona.EXPANSION_ANIMATIONS.size());
        assertEquals(53, AutonomyPersona.ALL_ANIMATIONS.size());
        assertEquals("win", AutonomyBridge.gestureCue("clap"));
        assertEquals("win", AutonomyBridge.moodEvent("happy"));
        assertEquals("interesting", AutonomyBridge.moodEvent("curious"));
        assertEquals("", AutonomyBridge.moodEvent("none"));
        assertEquals("sad", AutonomyBridge.gestureCue("emotional_silence"));
        assertEquals("win", AutonomyBridge.gestureCue("victory_comeback"));
    }
}
