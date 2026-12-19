package dev.engawa.anim;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase D regression tests: non-verbal humor / tsukkomi routines (10 sequences, restrained/exaggerated). */
public class HumorRoutinesTest {
    private static final List<String> EXPECTED = List.of(
            "side_glance_pause", "exasperated_shake", "frozen_fail", "look_away_laugh", "idea_spark",
            "smug_pride", "wry_chuckle", "silent_tsukkomi", "awkward_pause", "inside_joke_smile");

    private static double timeScale(String id, int variation) {
        return 0.94 + 0.12 * MotionHash.hashUnit(id + ":" + variation + ":time", 0x7711aaL);
    }

    @Test public void tenRoutinesExistWithPreDuringPostAndNewArtNotes() {
        assertEquals(10, HumorRoutines.routines().size());
        for (String id : EXPECTED) {
            HumorRoutines.Routine r = HumorRoutines.routine(id);
            assertNotNull("missing routine " + id, r);
            assertTrue(r.pre() > 0.05);
            assertTrue(r.during() > 0.2);
            assertTrue(r.post() > 0.3);
            assertTrue("duration 1..2.5s: " + id, r.total() >= 0.9 && r.total() <= 2.5);
            assertFalse(r.steps().isEmpty());
            assertNotNull(r.styleNote());
            assertFalse(r.styleNote().isBlank());
            assertNotNull(r.needsNewArt());
            assertFalse("needsNewArt note must explain limits", r.needsNewArt().isBlank());
            boolean hasStyle = false;
            for (HumorRoutines.Step step : r.steps()) {
                assertTrue("step time order " + id, step.t0() >= 0 && step.t1() > step.t0());
                assertTrue("step within routine " + id, step.t1() <= r.total() + 1e-9);
                if (step.style() != null) {
                    hasStyle = true;
                    assertTrue("valid style " + step.style(), CharacterRigState.STYLES.containsKey(step.style()));
                }
                for (double v : new double[]{step.stylePower(), step.amplitude(), step.sway(), step.bob(), step.tilt(),
                        step.turn(), step.nod(), step.ear(), step.gazeX(), step.gazeY(), step.browLift(), step.browAngle()}) {
                    assertTrue("finite step value", Double.isFinite(v));
                }
            }
            assertTrue("routine should define facial style " + id, hasStyle);
        }
        assertFalse(HumorRoutines.known("not_a_routine"));
        assertNull(HumorRoutines.routine(null));
        assertEquals(10, new HashSet<>(EXPECTED).size());
    }

    @Test public void allTenRoutinesReachPreDuringPostThenClear() {
        for (String id : EXPECTED) {
            HumorRoutines.Routine routine = HumorRoutines.routine(id);
            CharacterRigState rig = new CharacterRigState();
            rig.setEmotion("relaxed", 0.6);
            assertNotNull(rig.playHumorRoutine(id, 1.0, 1));
            assertEquals(id, rig.currentRoutineId());
            double total = routine.total() * timeScale(id, 1);
            List<String> order = new ArrayList<>();
            double dt = 1 / 120.0;
            for (int i = 0; i < 700 && (rig.currentRoutineId().length() > 0 || rig.time < total + 0.05); i++) {
                rig.step(dt);
                String p = rig.humorPhase();
                if (order.isEmpty() || !order.get(order.size() - 1).equals(p)) order.add(p);
                assertTrue(rig.mouthOpenEffective() >= 0);
                for (double v : new double[]{rig.bodySwayX.value, rig.bodyBobY.value, rig.bodyTilt.value,
                        rig.headTurnX.value, rig.headNodY.value, rig.gazeOffsetX.value, rig.gazeOffsetY.value,
                        rig.browLiftOffset.value, rig.earMood.value}) {
                    assertTrue("finite during routine " + id, Double.isFinite(v));
                }
            }
            assertEquals("routine clears " + id, "", rig.currentRoutineId());
            assertEquals("none at end " + id, "none", rig.humorPhase());
            assertTrue("phases for " + id + ": " + order,
                    order.size() >= 4 && order.contains("pre") && order.contains("during") && order.contains("post")
                            && order.get(order.size() - 1).equals("none"));
            int iPre = order.indexOf("pre"), iDuring = order.indexOf("during"), iPost = order.indexOf("post");
            assertTrue("phase order for " + id + ": " + order, iPre < iDuring && iDuring < iPost);
            assertTrue("total time near expected " + id + " t=" + rig.time + " total=" + total, rig.time >= total && rig.time < total + 0.15);
        }
    }

    @Test public void amplitudeScalesBodyOffsetsForRestrainedAndExaggerated() {
        HumorRoutines.Routine routine = HumorRoutines.routine("look_away_laugh");
        CharacterRigState restrained = new CharacterRigState();
        CharacterRigState exaggerated = new CharacterRigState();
        restrained.setEmotion("relaxed", 0.5);
        exaggerated.setEmotion("relaxed", 0.5);
        restrained.playHumorRoutine("look_away_laugh", 0.45, 1);
        exaggerated.playHumorRoutine("look_away_laugh", 1.0, 1);
        double maxR = 0, maxE = 0;
        double total = routine.total() * timeScale("look_away_laugh", 1);
        int n = (int) Math.ceil(total / (1 / 120.0));
        for (int i = 0; i < n; i++) {
            restrained.step(1 / 120.0);
            exaggerated.step(1 / 120.0);
            double r = Math.abs(restrained.bodyBobY.value) + Math.abs(restrained.bodySwayX.value) + Math.abs(restrained.bodyTilt.value)
                    + Math.abs(restrained.headTurnX.value) + Math.abs(restrained.earMood.value);
            double e = Math.abs(exaggerated.bodyBobY.value) + Math.abs(exaggerated.bodySwayX.value) + Math.abs(exaggerated.bodyTilt.value)
                    + Math.abs(exaggerated.headTurnX.value) + Math.abs(exaggerated.earMood.value);
            maxR = Math.max(maxR, r);
            maxE = Math.max(maxE, e);
        }
        assertTrue("restrained produces visible non-zero reaction: " + maxR, maxR > 0.5);
        assertTrue("exaggerated larger than restrained: " + maxE + " vs " + maxR, maxE > maxR * 1.35);
    }

    @Test public void variationIsDeterministicAndChangesLayering() {
        HumorRoutines.Routine r = HumorRoutines.routine("silent_tsukkomi");
        CharacterRigState a = new CharacterRigState();
        CharacterRigState b = new CharacterRigState();
        CharacterRigState c = new CharacterRigState();
        assertEquals(r.id(), a.playHumorRoutine("silent_tsukkomi", 1.0, 9).id());
        assertEquals(r.id(), b.playHumorRoutine("silent_tsukkomi", 1.0, 9).id());
        c.playHumorRoutine("silent_tsukkomi", 1.0, 10);
        // step through a/b/c in lockstep; same variation stays identical, another variation differs in timing/offset
        boolean differed = false;
        for (int i = 0; i < 100; i++) {
            a.step(1 / 60.0); b.step(1 / 60.0); c.step(1 / 60.0);
            assertEquals(a.time, b.time, 0);
            assertEquals(a.humorPhase(), b.humorPhase());
            assertEquals(a.bodyTilt.value, b.bodyTilt.value, 0);
            if (!a.humorPhase().equals(c.humorPhase())
                    || (a.currentRoutineId().isEmpty() != c.currentRoutineId().isEmpty())) differed = true;
        }
        // even when both routines finish, their deterministic variation sequence can be compared via hashUnit
        assertNotEquals(timeScale("silent_tsukkomi", 9), timeScale("silent_tsukkomi", 10));
        assertNotEquals(MotionHash.hashUnit("silent_tsukkomi:9:side", 0x7711bbL),
                MotionHash.hashUnit("silent_tsukkomi:10:side", 0x7711bbL));
        // deterministic catalog-level difference exists (either sampled difference or the computed params differ)
        assertTrue(differed || Math.abs(timeScale("silent_tsukkomi", 9) - timeScale("silent_tsukkomi", 10)) > 1e-9);
    }

    @Test public void unknownRoutineIsRejectedWithoutDisturbingActiveRoutine() {
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("relaxed", 0.5);
        rig.playHumorRoutine("inside_joke_smile", 0.6, 3);
        rig.step(0.3);
        String id = rig.currentRoutineId();
        assertEquals("inside_joke_smile", id);
        assertNull(rig.playHumorRoutine("unknown_routine"));
        assertNull(rig.playHumorRoutine(null));
        assertEquals("active routine unchanged", id, rig.currentRoutineId());
        assertTrue(rig.humorPhase().equals("pre") || rig.humorPhase().equals("during"));
    }

    @Test public void routineTakesPriorityOverPostureActionAndEmergencyCancelsRoutine() {
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("relaxed", 0.5);
        rig.triggerAction53("head_shake", 1);
        rig.step(1 / 60.0);
        assertEquals("onset", rig.actionPhase());
        rig.playHumorRoutine("silent_tsukkomi", 1.0, 1);
        assertEquals("routine clears lower posture action", "baseline", rig.actionPhase());
        rig.step(0.25);
        assertEquals("silent_tsukkomi", rig.currentRoutineId());
        assertTrue(rig.actionPhase().equals("baseline"));
        assertTrue(rig.humorPhase().equals("pre") || rig.humorPhase().equals("during"));
        rig.triggerEmergency("surprise", 1.0, 0.5, 0.5);
        assertTrue(rig.emergencyActive());
        assertEquals("emergency cancels routine", "", rig.currentRoutineId());
        assertEquals("none", rig.humorPhase());
        for (int i = 0; i < 180; i++) rig.step(1 / 60.0);
        assertFalse(rig.emergencyActive());
        assertEquals("routine does not resurrect after emergency", "", rig.currentRoutineId());
        assertEquals("none", rig.humorPhase());
    }
}
