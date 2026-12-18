package dev.muse.plus;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Opt-in perception hygiene in AutonomyPerception (Phase 2): extended outcome markers reach the cue, visual/audio
 * conflict neutralises the decisive cue, and dHash cuts need >= 20 bits or corroboration. The research config leaves
 * the flag off, so AutonomyParityTest (1,676 ticks) keeps its bit-identical behaviour.
 */
public class PerceptionHygieneTest {
    private static AutonomyEngine engine(boolean hygiene) throws Exception {
        AutonomyParityTest.load();
        var config = AutonomyParityTest.config();
        config.perception_hygiene = hygiene;
        return new AutonomyEngine(config, new AutonomyEngine.Model() {
            public Reply think(JSONObject c, String m, boolean a) { return new Reply(null, false); }
            public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return new Reply(null, false); }
        });
    }

    private static AutonomyTypes.Tick tick(double t, String text, String frameHash, double motion,
                                           List<AutonomyTypes.AudioEvent> audio) {
        return new AutonomyTypes.Tick("dev_" + (int) (t * 10), "s1", 1, t, 20, "com.game", "ゲーム", "作品", -1, "",
                text, frameHash == null ? null : new AutonomyTypes.Frame(frameHash, "", .5, motion), audio, "", false,
                null, null, "", false, false, false, true, false, List.of(), List.of(), "", "", List.of());
    }

    private static AutonomyTypes.Packet step(AutonomyEngine engine, AutonomyTypes.Tick tick) {
        return engine.step(tick, List.of(), List.of()).packet();
    }

    @Test public void stylizedWinnerMarkerBecomesAWinOnlyWithHygiene() throws Exception {
        var old = step(engine(false), tick(10, "K.O. WINNER", null, 0, List.of()));
        var modern = step(engine(true), tick(10, "K.O. WINNER", null, 0, List.of()));
        assertNotEquals("win", old.cue());
        assertFalse(old.outcome());
        assertEquals("win", modern.cue());
        assertTrue(modern.outcome());
        assertTrue(modern.importance() > old.importance());
    }

    @Test public void victoryWithCryingBecomesMovedNotConflicted() throws Exception {
        var crying = List.of(new AutonomyTypes.AudioEvent("泣き声", .85, 1.2));
        // Phase 7: tears of joy is a moved moment, not a contradictory frame to abstain from.
        var modern = step(engine(true), tick(10, "STAGE CLEAR! WINNER", null, 0, crying));
        assertEquals("moved", modern.cue());
        assertTrue("the win stays observed; crying only colours the reaction", modern.outcome());
        var cheering = step(engine(true), tick(10, "STAGE CLEAR! WINNER", null, 0, List.of(new AutonomyTypes.AudioEvent("歓声", .9, 1.2))));
        assertEquals("win", cheering.cue());
        assertTrue(cheering.outcome());
        // Hard conflict: contradictory sight on the same screen still neutralises the cue.
        var conflict = step(engine(true), tick(10, "STAGE CLEAR! WINNER / GAME OVER", null, 0, crying));
        assertEquals("tense", conflict.cue());
        assertFalse(conflict.outcome());
        var old = step(engine(false), tick(10, "STAGE CLEAR! WINNER", null, 0, crying));
        assertEquals("sad", old.cue());
    }

    @Test public void sceneCutNeedsTwentyBitsOrCorroborationWithHygiene() throws Exception {
        String base = "0000000000000000", soft = "0000000000000fff", hard = "0000000000ffffff"; // 12 / 24 bits
        var old = engine(false);
        step(old, tick(10, "画面A", base, 0, List.of()));
        assertTrue("Phase 8 cut at >= 6 bits", step(old, tick(20, "画面A", soft, 0, List.of())).sceneCut());

        var plain = engine(true);
        step(plain, tick(10, "画面A", base, 0, List.of()));
        assertFalse("12 bits without corroboration is not a hard cut", step(plain, tick(20, "画面A", soft, 0, List.of())).sceneCut());

        var motion = engine(true);
        step(motion, tick(10, "画面A", base, 0, List.of()));
        assertTrue("12 bits with real motion is corroborated", step(motion, tick(20, "画面A", soft, .5, List.of())).sceneCut());

        var hardCut = engine(true);
        step(hardCut, tick(10, "画面A", base, 0, List.of()));
        assertTrue("24 bits is a hard cut", step(hardCut, tick(20, "画面A", hard, 0, List.of())).sceneCut());
    }

    @Test public void frameMotionScoreComesFromPerceptionPacketStats() throws Exception {
        var packet = PerceptionPacket.build(1_000, "s", "ゲーム", "画面", null, 0x1234, 0x1200, new VisualStats.Stats(.1, 0, .62, .5, .55),
                List.of(), null, "", List.of(), "none", -40, false);
        var obs = new AutonomyBridge.Observation(1_000, 20, "com.game", "作品", "ゲーム", "画面", "", 0x1234, List.of(), "",
                false, false, false, true, List.of(), "").withPacket(packet);
        var t = AutonomyBridge.tick(obs, "s", 1.0, 1);
        assertEquals(.62, t.frame().motionScore(), 1e-9);
        var withoutPacket = AutonomyBridge.tick(new AutonomyBridge.Observation(1_000, 20, "com.game", "作品", "ゲーム", "画面", "",
                0x1234, List.of(), "", false, false, false, true, List.of(), ""), "s", 1.0, 1);
        assertEquals(0.0, withoutPacket.frame().motionScore(), 1e-9);
    }
}
