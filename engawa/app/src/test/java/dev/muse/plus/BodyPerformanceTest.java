package dev.muse.plus;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 8 item 3: fast reflexes (pre-semantic), peek/turn posture, and unnatural-transition guards. */
public class BodyPerformanceTest {
    private static BodyReflex.Inputs input(String activity, String cue, String acoustic, boolean scene, boolean number,
                                           boolean speech, String emotion, double salience, boolean dialogue, boolean tense,
                                           boolean conserving, boolean sleeping) {
        return new BodyReflex.Inputs(activity, cue, acoustic, scene, number, speech, emotion, salience, dialogue, tense,
                conserving, sleeping);
    }

    @Test public void fastReflexReactsBeforeMeaningAndKeepsReadingCalm() {
        var reflex = new BodyReflex();
        var win = reflex.choose(1000, input("ゲーム", "win", "", false, false, false, "", .9, false, false, false, false));
        assertEquals("win", win.animation());
        assertEquals("win", win.motionEvent());
        assertTrue(win.reflex());
        var loss = reflex.choose(2000, input("動画", "loss", "", false, false, false, "", .9, false, false, false, false));
        assertEquals("lose", loss.animation());
        assertEquals("loss", loss.motionEvent());
        var bookWin = reflex.choose(3000, input("読書", "win", "", false, false, false, "", .9, false, false, false, false));
        assertEquals("nod", bookWin.animation());
        var bookBoom = reflex.choose(4000, input("勉強", "", "爆発音", false, false, false, "", .9, false, false, false, false));
        assertEquals("tense", bookBoom.animation());
        var quietBoom = reflex.choose(5600, input("ゲーム", "", "爆発音", false, false, false, "", .9, true, false, false, false));
        assertEquals("tense", quietBoom.animation());
        var tears = reflex.choose(6600, input("動画", "", "泣き声", false, false, false, "", .7, false, false, false, false));
        assertEquals("moved", tears.animation());
        var scene = reflex.choose(7600, input("動画", "", "", true, false, false, "", .7, false, false, false, false));
        assertEquals("curious_lean", scene.animation());
        assertTrue(scene.peek());
        assertTrue(scene.reason().contains("覗き込み"));
        assertNull("省電力中は動かない", reflex.choose(8600, input("動画", "win", "", false, false, false, "", .9, false, false, true, false)));
        assertNull("睡眠中は動かない", reflex.choose(9500, input("動画", "win", "", false, false, false, "", .9, false, false, false, true)));
    }

    @Test public void fastReflexIsCooldownGuardedAndAlwaysUsesShippedClips() {
        var reflex = new BodyReflex();
        assertNotNull(reflex.choose(1000, input("動画", "win", "", false, false, false, "", .9, false, false, false, false)));
        assertNull("same reaction too soon", reflex.choose(1800, input("動画", "win", "", false, false, false, "", .9, false, false, false, false)));
        assertNull("different reaction too soon", reflex.choose(1300, input("動画", "loss", "", false, false, false, "", .9, false, false, false, false)));
        assertNotNull(reflex.choose(1600, input("動画", "loss", "", false, false, false, "", .9, false, false, false, false)));
        reflex.reset();
        String[] emotions = {"happy", "laugh", "funny", "surprise", "sad", "tear", "angry", "scared", "frustrated",
                "pout", "worry", "tense", "curious", "think", "shy", "music"};
        long now = 1000;
        for (String emotion : emotions) {
            var reaction = reflex.choose(now, input("動画", "", "", false, false, false, emotion, .6, false, false, false, false));
            if (reaction != null) {
                assertTrue(emotion + " -> " + reaction.animation(), AutonomyPersona.ALL_ANIMATIONS.contains(reaction.animation()));
                now += 2000;
            }
        }
        for (String acoustic : new String[]{"歓声", "拍手", "笑い声", "泣き声", "爆発音", "警報音", "音楽", "楽器", "会話"}) {
            var reaction = reflex.choose(now, input("動画", "", acoustic, false, false, false, "", .8, false, false, false, false));
            assertNotNull(acoustic, reaction);
            assertTrue(acoustic + " -> " + reaction.animation(), AutonomyPersona.ALL_ANIMATIONS.contains(reaction.animation()));
            now += 2000;
        }
    }
    @Test public void peekLeansInAndTurnAroundStillReturnsToScreen() {
        var posture = new ViewingPosture();
        long t;
        for (t = 0; t <= 3000; t += 100) posture.tick(t, new ViewingPosture.Input(true, false, -1));
        assertEquals(ViewingPosture.Facing.SCREEN, posture.facing());
        float base = posture.angle();
        posture.peek(t);
        posture.tick(t += 300, new ViewingPosture.Input(true, false, -1));
        assertTrue("peeks deeper than the base screen angle", posture.angle() < base);
        assertTrue("still a safe turn", Math.abs(posture.angle()) <= ViewingPosture.MAX_TURN + .01f);
        assertTrue(posture.peekAmount() > .5f);
        assertEquals("画面に覗き込む", posture.reason());
        for (long end = t + 1500; t < end; t += 100) posture.tick(t, new ViewingPosture.Input(true, true, -1));
        assertEquals(ViewingPosture.Facing.USER, posture.facing());
        assertEquals(0, posture.angle(), .6);
        for (long end = t + ViewingPosture.HOLD_AFTER_TALK + 1400; t < end; t += 100) posture.tick(t, new ViewingPosture.Input(true, false, -1));
        assertEquals(ViewingPosture.Facing.SCREEN, posture.facing());
        assertTrue("peek has faded", posture.peekAmount() < .1f);
        assertEquals(base, posture.angle(), .5);
    }

    @Test public void mascotTrackCrossFadesAndGuardsUnnaturalCuts() throws Exception {
        var defs = new JSONObject();
        defs.put("win", new JSONObject().put("frames", new JSONArray().put("win"))
                .put("durationsMs", new JSONArray().put(600)).put("loop", false));
        defs.put("nod", new JSONObject().put("frames", new JSONArray().put("nod"))
                .put("durationsMs", new JSONArray().put(300)).put("loop", false));
        var track = new MascotTrack(defs);
        assertTrue(track.perform("win", 1000, .8f));
        assertEquals("expressions/win", track.choose(1100, "idle", "idle", 0, false, false, "").path());
        assertFalse("no cut inside the minimum dwell", track.perform("nod", 1050, .8f));
        assertTrue(track.perform("nod", 1200, .8f));
        assertEquals("expressions/nod", track.choose(1210, "idle", "idle", 0, false, false, "").path());
        assertEquals("expressions/win", track.previousPath(1220));
        assertTrue(track.transitionBlend(1220) > 0f && track.transitionBlend(1220) < 1f);
        assertEquals("", track.previousPath(1210 + MascotTrack.TRANSITION_MS));
        assertEquals(1f, track.transitionBlend(1210 + MascotTrack.TRANSITION_MS), 1e-6f);
        track.clear();
        assertEquals("", track.previousPath(1300));
        assertEquals(1f, track.transitionBlend(1300), 1e-6f);
    }
}
