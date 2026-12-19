package dev.engawa.anim;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 2 regression tests for continuous rig behavior (pure JVM). */
public class CharacterRigStateTest {
    private static void stepFor(CharacterRigState rig, double seconds, double dt) {
        int n = (int) Math.ceil(seconds / dt);
        for (int i = 0; i < n; i++) rig.step(dt);
    }

    private static void assertFinite(double v, String label) {
        assertTrue(label + " must be finite, was " + v, Double.isFinite(v));
    }

    private static void assertAllTelemetryFinite(CharacterRigState r) {
        for (double[] group : new double[][]{
                {r.styleSprings[0].value, r.styleSprings[1].value, r.styleSprings[2].value, r.styleSprings[3].value,
                        r.styleSprings[4].value, r.styleSprings[5].value, r.styleSprings[6].value, r.styleSprings[7].value,
                        r.styleSprings[8].value, r.styleSprings[9].value, r.styleSprings[10].value, r.styleSprings[11].value,
                        r.styleSprings[12].value, r.styleTargetVector[0], r.styleTargetVector[1], r.styleTargetVector[2],
                        r.styleTargetVector[3], r.styleTargetVector[4], r.styleTargetVector[5], r.styleTargetVector[6],
                        r.styleTargetVector[7], r.styleTargetVector[8], r.styleTargetVector[9], r.styleTargetVector[10],
                        r.styleTargetVector[11], r.styleTargetVector[12]},
                {r.talkOpen.value, r.gazeOffsetX.value, r.gazeOffsetY.value, r.browLiftOffset.value, r.browAngleOffset.value,
                        r.earMood.value, r.earTwitch, r.hairSway.value, r.hairBounce.value, r.ribbonSway.value,
                        r.ribbonBounce.value, r.bodySwayX.value, r.bodyBobY.value, r.bodyTilt.value, r.headTurnX.value,
                        r.headNodY.value, r.stageX.value, r.stageY.value, r.stageScale.value, r.afterglow, r.recovery,
                        r.mouthOpenEffective, r.mouthWidthEffective, r.effectiveBlink(), r.reactionScale}}) {
            for (double v : group) assertTrue("non-finite rig value: " + v, Double.isFinite(v));
        }
    }

    @Test public void catalogKeeps27Styles54DefinitionsAnd53LegacyIds() {
        assertEquals(27, CharacterRigState.STYLES.size());
        assertEquals(54, Action53Bridge.ACTIONS.size());
        assertEquals(53, Action53Bridge.legacy53Ids().size());
        for (String id : Action53Bridge.legacy53Ids()) {
            assertTrue("legacy id missing from Action53Bridge: " + id, Action53Bridge.ACTIONS.containsKey(id));
        }
        assertTrue("extra sad definition kept", Action53Bridge.ACTIONS.containsKey("sad_extra"));
        assertTrue(Action53Bridge.ACTIONS.containsKey("tense"));
        assertTrue(Action53Bridge.ACTIONS.containsKey("victory_comeback"));
    }

    @Test public void springsConvergeSmoothlyAndNeverOscillateOutOfBounds() {
        CharacterRigState.Spring s = new CharacterRigState.Spring(0, 55, 9);
        s.target = 1.0;
        double prev = 0, maxOvershoot = 0;
        for (int i = 0; i < 240; i++) {
            s.step(1 / 60.0);
            assertFinite(s.value, "spring value");
            assertTrue("step must not jump: " + (s.value - prev), Math.abs(s.value - prev) < 0.25);
            maxOvershoot = Math.max(maxOvershoot, Math.abs(s.value));
            prev = s.value;
        }
        assertEquals(1.0, s.value, 0.02);
        assertEquals(0.0, s.velocity, 0.05);
        assertTrue("bounded overshoot", maxOvershoot < 1.8);
    }

    @Test public void emotionIntensityScalesStyleTargetsAndMovesSmoothly() {
        CharacterRigState mild = new CharacterRigState();
        CharacterRigState strong = new CharacterRigState();
        mild.setEmotion("happy", 0.3);
        strong.setEmotion("happy", 1.0);
        double maxStep = 0;
        double prev = strong.styleSprings[3].value;
        for (int i = 0; i < 90; i++) {
            mild.step(1 / 60.0);
            strong.step(1 / 60.0);
            maxStep = Math.max(maxStep, Math.abs(strong.styleSprings[3].value - prev));
            prev = strong.styleSprings[3].value;
            assertAllTelemetryFinite(strong);
        }
        double idleBrow = CharacterRigState.STYLES.get("idle")[3];
        double mildDelta = Math.abs(mild.styleSprings[3].value - idleBrow);
        double strongDelta = Math.abs(strong.styleSprings[3].value - idleBrow);
        assertTrue("strong emotion moves brow lift more: " + strongDelta + " vs " + mildDelta, strongDelta > mildDelta * 2.0);
        assertTrue("smooth spring transition, max step " + maxStep, maxStep < 0.5);
        for (int i = 0; i < 13; i++) {
            assertTrue(Double.isFinite(mild.styleTargetVector[i]));
            assertTrue(strong.styleTargetVector[i] >= -5 && strong.styleTargetVector[i] <= 30);
        }
    }

    @Test public void eightChannelsMoveIndependentlyWithEmotionPreserved() {
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("pout", 0.95);
        rig.setTalkLevel(0.8);
        rig.manualBlink = 0.9;
        rig.setLookTarget(-5, 2, -8, 4);
        rig.browLiftOffset.target = 3;
        rig.browAngleOffset.target = -2;
        rig.earMood.target = -0.6;
        rig.bodyTilt.target = -4;
        rig.bodySwayX.target = 3;
        stepFor(rig, 1.0, 1 / 60.0);
        assertEquals("pout", rig.emotion);
        assertTrue("lip-sync opened", rig.talkOpen.value >= 0.5);
        assertTrue("manual blink applied", rig.effectiveBlink() >= 0.85);
        assertTrue("head turn follows", rig.headTurnX.value < -4);
        assertTrue("gaze follows", rig.gazeOffsetX.value < -3.5);
        assertTrue("ear moves", rig.earMood.value < -0.3);
        assertTrue("body tilt moves", rig.bodyTilt.value < -2.5);
        assertTrue("brow lift moves", rig.browLiftOffset.value > 1.5);
        assertTrue("brow angle moves", rig.browAngleOffset.value < -1.0);
        assertAllTelemetryFinite(rig);
    }

    @Test public void triggerAction53AppliesLayerVariationAndAfterglow() {
        CharacterRigState rig = new CharacterRigState();
        Action53Bridge.ActionDef def = rig.triggerAction53("victory_comeback", 7);
        assertNotNull(def);
        assertEquals("victory_comeback", rig.activeAction);
        assertEquals("rig", rig.activeActionMode);
        MotionHash.VariationParams p = rig.lastVariation;
        assertNotNull(p);
        assertTrue(p.amplitude() >= 0.88 - 1e-9 && p.amplitude() <= 1.12 + 1e-9);
        assertTrue(p.timeScale() >= 0.90 - 1e-9 && p.timeScale() <= 1.10 + 1e-9);
        // same variation is deterministic; another variation differs somewhere
        MotionHash.VariationParams again = MotionHash.variationParams("victory_comeback", 7);
        assertEquals(p, again);
        assertNotEquals(p, MotionHash.variationParams("victory_comeback", 8));

        CharacterRigState same = new CharacterRigState();
        same.triggerAction53("victory_comeback", 7);
        assertEquals(rig.actionVariationCounter, 0);
        assertEquals(rig.lastVariation, same.lastVariation);

        MotionHash.ActionProfile profile = MotionHash.actionProfile("victory_comeback", def, p);
        double activeStart = rig.time;
        stepFor(rig, profile.attack() + profile.hold() * 0.5, 1 / 60.0);
        assertEquals("hold", rig.actionPhase);
        assertTrue("joyful victory raises body bounce (negative bob): " + rig.bodyBobY.value, rig.bodyBobY.value < -2.0);
        assertTrue("victory tilt moves positive: " + rig.bodyTilt.value, rig.bodyTilt.value > 1.0);
        assertTrue("ear moves: " + rig.earMood.value, rig.earMood.value > 0.25);
        assertEquals(0.0, rig.afterglow, 1e-9);

        // advance to just after the active layer ends -> afterglow residual remains
        stepFor(rig, profile.total() - (rig.time - activeStart) + 0.04, 1 / 120.0);
        assertEquals("afterglow", rig.actionPhase);
        assertTrue("afterglow residual > 0: " + rig.afterglow, rig.afterglow > 0.1);
        assertTrue("afterglow residual < 1: " + rig.afterglow, rig.afterglow <= 1.0);

        stepFor(rig, profile.afterglowSec() + 0.3, 1 / 120.0);
        assertEquals("baseline", rig.actionPhase);
        assertEquals(0.0, rig.afterglow, 1e-9);
        stepFor(rig, 2.0, 1 / 60.0);
        assertTrue("body returns near baseline, bob=" + rig.bodyBobY.value, Math.abs(rig.bodyBobY.value) < 0.6);
        assertAllTelemetryFinite(rig);
    }

    @Test public void triggerAction53UnknownIdFailsClosedWithoutSideEffects() {
        CharacterRigState rig = new CharacterRigState();
        stepFor(rig, 0.2, 1 / 60.0);
        double time = rig.time;
        assertNull(rig.triggerAction53("not_a_real_action"));
        assertNull(rig.triggerAction53(null));
        assertEquals("idle_alive", rig.activeAction);
        assertEquals(time, rig.time, 0.0);
        assertEquals("baseline", rig.actionPhase);
    }

    @Test public void gazeLeadsHeadByFasterSpringAndBothSettle() {
        CharacterRigState rig = new CharacterRigState();
        rig.setLookTarget(6, 2, 10, 4);
        rig.step(0.04);
        double gazeProgress = rig.gazeOffsetX.value / 6.0;
        double headProgress = rig.headTurnX.value / 10.0;
        assertTrue("gaze spring must lead head: gaze=" + gazeProgress + " head=" + headProgress,
                gazeProgress > headProgress && gazeProgress > 0.05);
        stepFor(rig, 3.0, 1 / 60.0);
        assertEquals(6.0, rig.gazeOffsetX.value, 0.25);
        assertEquals(2.0, rig.gazeOffsetY.value, 0.25);
        assertEquals(10.0, rig.headTurnX.value, 0.6);
        assertEquals(4.0, rig.headNodY.value, 0.4);
    }

    @Test public void naturalBlinkHasVariableIntervalsAndAutoOffStopsBlinks() {
        CharacterRigState rig = new CharacterRigState(12345);
        boolean wasBlinking = false;
        double lastStart = -1, minGap = 99, maxGap = 0;
        int observedBlinks = 0, normalIntervals = 0;
        Set<Integer> roundedGaps = new HashSet<>();
        double dt = 1 / 30.0;
        for (int i = 0; i < 3600; i++) { // 120 seconds
            rig.step(dt);
            boolean blinking = rig.blinkProgress > 0;
            if (blinking && !wasBlinking) {
                observedBlinks++;
                if (lastStart >= 0) {
                    double gap = rig.time - lastStart;
                    minGap = Math.min(minGap, gap);
                    maxGap = Math.max(maxGap, gap);
                    roundedGaps.add((int) Math.round(gap * 10));
                    if (gap >= 1.8 && gap <= 6.8) normalIntervals++;
                }
                lastStart = rig.time;
            }
            wasBlinking = blinking;
            assertTrue(rig.blinkProgress >= 0 && rig.blinkProgress <= 1.0);
        }
        assertEquals("blinkCount must count each blink exactly once", observedBlinks, rig.blinkCount);
        assertTrue("enough natural blinks over 120s: " + observedBlinks, observedBlinks >= 15 && observedBlinks <= 60);
        assertTrue("most intervals in human range", normalIntervals >= 8);
        assertTrue("intervals vary: " + roundedGaps.size(), roundedGaps.size() >= 4);
        assertTrue("natural range min=" + minGap + " max=" + maxGap, minGap >= 0.1 && maxGap <= 8.0);
        int before = rig.blinkCount;
        rig.autoBlink = false;
        stepFor(rig, 20.0, dt);
        assertEquals("autoBlink=false never starts new blinks", before, rig.blinkCount);
        rig.blinkNow();
        assertEquals(before + 1, rig.blinkCount);
    }

    @Test public void lipSyncMouthProtectedDuringEmotionChangesAndEmergency() {
        CharacterRigState rig = new CharacterRigState();
        rig.setTalkLevel(0.8);
        stepFor(rig, 0.6, 1 / 60.0);
        assertTrue("speaking mouth open", rig.mouthOpenEffective >= 8.0);
        assertTrue(rig.speaking);
        assertTrue(rig.lipsyncProtected());

        String[] emotions = {"angry", "cry", "laugh_big", "surprised"};
        for (String e : emotions) {
            if ("surprised".equals(e)) rig.triggerEmergency("surprise", 1.0, 0.5, 0.5);
            else rig.setEmotion(e, 1.0);
            for (int i = 0; i < 8; i++) {
                rig.step(1 / 60.0);
                assertTrue("mouth must stay open while speaking (" + e + "): " + rig.mouthOpenEffective,
                        rig.mouthOpenEffective >= 6.5);
                assertTrue("mouth open finite/positive", Double.isFinite(rig.mouthOpenEffective) && rig.mouthOpenEffective > 0);
            }
        }
        // expression changes still affect eyes/brows while lipsync holds mouth
        assertTrue("facial targets changed during speech", Math.abs(rig.styleTargetVector[0] - 1.0) > 0.01);

        rig.setTalkLevel(0.0);
        rig.setEmotion("idle", 1.0);
        stepFor(rig, 2.0, 1 / 60.0);
        assertFalse("not speaking after release", rig.speaking);
        assertFalse(rig.lipsyncProtected());
        assertTrue("talkOpen spring returns to zero: " + rig.talkOpen.value, rig.talkOpen.value < 0.05);
        assertTrue("mouth closes with neutral expression after speech: " + rig.mouthOpenEffective, rig.mouthOpenEffective < 1.5);
    }

    @Test public void emergencyInterruptsRoutineAndActionThenRecoversSmoothly() {
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("relaxed", 0.6);
        rig.playHumorRoutine("exasperated_shake", 1.0, 1);
        stepFor(rig, 0.4, 1 / 60.0);
        assertTrue(rig.currentRoutineId().length() > 0);
        rig.triggerAction53("frustrated", 1);
        stepFor(rig, 0.2, 1 / 60.0);
        rig.triggerEmergency("surprise", 1.0, 0.6, 0.7);
        assertTrue(rig.emergencyActive());
        assertEquals("routine cleared by emergency", "", rig.currentRoutineId());
        assertEquals("action layer cleared by emergency", "baseline", rig.actionPhase());
        double prevBob = rig.bodyBobY.value, prevTilt = rig.bodyTilt.value;
        double maxDeltaBob = 0, maxDeltaTilt = 0;
        boolean sawRecoveryMid = false;
        int n = (int) Math.ceil(3.0 * 60);
        for (int i = 0; i < n; i++) {
            rig.step(1 / 60.0);
            maxDeltaBob = Math.max(maxDeltaBob, Math.abs(rig.bodyBobY.value - prevBob));
            maxDeltaTilt = Math.max(maxDeltaTilt, Math.abs(rig.bodyTilt.value - prevTilt));
            prevBob = rig.bodyBobY.value; prevTilt = rig.bodyTilt.value;
            assertTrue("recovery bounded", rig.recovery >= 0 && rig.recovery <= 1.0 + 1e-9);
            if (rig.recovery > 0.05 && rig.recovery < 0.95) sawRecoveryMid = true;
            assertAllTelemetryFinite(rig);
        }
        assertTrue("recovery passes intermediate value", sawRecoveryMid);
        assertFalse("emergency finished", rig.emergencyActive());
        assertEquals(0.0, rig.recovery, 0.02);
        assertTrue("no per-frame jump in bob: " + maxDeltaBob, maxDeltaBob < 4.0);
        assertTrue("no per-frame jump in tilt: " + maxDeltaTilt, maxDeltaTilt < 4.0);
        assertTrue("body settles near baseline bob=" + rig.bodyBobY.value, Math.abs(rig.bodyBobY.value) < 1.2);
        assertTrue("body settles near baseline tilt=" + rig.bodyTilt.value, Math.abs(rig.bodyTilt.value) < 1.2);
        assertTrue("routine does not resurrect", rig.currentRoutineId().isEmpty());
    }

    @Test public void stageTransformClampsAndSettles() {
        CharacterRigState rig = new CharacterRigState();
        rig.setStageTransform(200, -200, 9.0);
        assertEquals(64.0, rig.stageX.target, 0);
        assertEquals(-64.0, rig.stageY.target, 0);
        assertEquals(1.25, rig.stageScale.target, 0);
        stepFor(rig, 2.0, 1 / 60.0);
        assertEquals(64.0, rig.stageX.value, 0.5);
        assertEquals(-64.0, rig.stageY.value, 0.5);
        assertEquals(1.25, rig.stageScale.value, 0.01);
        rig.setStageTransform(0, 0, 1.0);
        stepFor(rig, 2.0, 1 / 60.0);
        assertEquals(0.0, rig.stageX.value, 0.05);
        assertEquals(1.0, rig.stageScale.value, 0.005);
    }

    @Test public void lowPowerReducesSecondaryMotionWhileKeepingLipSync() {
        CharacterRigState normal = new CharacterRigState();
        CharacterRigState low = new CharacterRigState();
        low.setLowPower(true);
        for (CharacterRigState r : new CharacterRigState[]{normal, low}) {
            r.setEmotion("relaxed", 0.6);
            r.setTalkLevel(0.7);
            r.triggerAction53("victory_comeback", 3);
        }
        double normalMax = 0, lowMax = 0;
        for (int i = 0; i < 180; i++) {
            normal.step(1 / 60.0);
            low.step(1 / 60.0);
            normalMax = Math.max(normalMax, Math.abs(normal.hairSway.value) + Math.abs(normal.ribbonSway.value) + Math.abs(normal.hairBounce.value));
            lowMax = Math.max(lowMax, Math.abs(low.hairSway.value) + Math.abs(low.ribbonSway.value) + Math.abs(low.hairBounce.value));
        }
        assertTrue("low power reduces secondary hair/ribbon: normal=" + normalMax + " low=" + lowMax, lowMax < normalMax * 0.85);
        assertEquals(normal.mouthOpenEffective, low.mouthOpenEffective, 0.4);
        assertTrue("lipsync still protected in low power", low.lipsyncProtected());
    }

    @Test public void pausedAndStoppedFreezeStateAndResetRestoresBaseline() {
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("happy", 0.8);
        rig.triggerAction53("win", 2);
        stepFor(rig, 0.4, 1 / 60.0);
        double t = rig.time, bob = rig.bodyBobY.value;
        rig.setPaused(true);
        stepFor(rig, 1.0, 1 / 60.0);
        assertEquals("paused time frozen", t, rig.time, 0.0);
        assertEquals(bob, rig.bodyBobY.value, 0.0);
        rig.setPaused(false);
        stepFor(rig, 0.2, 1 / 60.0);
        assertTrue("resumed time advances", rig.time > t + 0.15);
        rig.stop();
        double stoppedAt = rig.time;
        stepFor(rig, 0.5, 1 / 60.0);
        assertEquals(stoppedAt, rig.time, 0.0);
        rig.resetAll();
        assertFalse(rig.stopped);
        assertEquals(0.0, rig.time, 0.0);
        assertEquals("idle", rig.emotion);
        assertEquals("idle_alive", rig.activeAction);
        assertEquals("baseline", rig.actionPhase());
        assertEquals(0.0, rig.bodyBobY.value, 0); // resetAll sets spring values to 0
        assertEquals(1.0, rig.stageScale.value, 0);
        assertAllTelemetryFinite(rig);
    }

    @Test public void allTwentyEmotionScenariosAndTenRoutinesStayBoundedInRig() {
        CharacterRigState rig = new CharacterRigState();
        for (EmotionDynamics.Spec spec : EmotionDynamics.specs().values()) {
            rig.resetAll();
            assertNotNull("trigger " + spec.id(), rig.triggerEmotion(spec.id(), 1.0, 1.0));
            stepFor(rig, spec.totalDuration() + 0.2, 1 / 20.0);
            assertAllTelemetryFinite(rig);
            assertEquals("returns to baseline after " + spec.id(), "idle", rig.emotion);
            assertTrue("weight returns 0", rig.emotionWeight() == 0.0);
        }
        for (HumorRoutines.Routine routine : HumorRoutines.routines().values()) {
            rig.resetAll();
            rig.setEmotion("relaxed", 0.6);
            assertNotNull("routine " + routine.id(), rig.playHumorRoutine(routine.id(), 1.3, 1));
            stepFor(rig, routine.total() * 1.1 + 0.2, 1 / 30.0);
            assertEquals("routine finished " + routine.id(), "", rig.currentRoutineId());
            assertEquals("none", rig.humorPhase());
            assertAllTelemetryFinite(rig);
        }
    }
}
