package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 5: multi-emotion continuity, decay, coexistence and battle-dependent victory afterglow. */
public class EmotionContinuityTest {
    @Test public void hardFoughtVictoryLeavesJoyAndReliefLongerThanAnEasyWin() {
        var hard = new EmotionContinuity();
        long t = 1_000_000;
        hard.observe(t, "tense", .8);
        hard.observe(t + 2_000, "worry", .8);
        hard.observe(t + 4_000, "tense", .9);
        hard.observe(t + 6_000, "win", .9);
        var hardWin = hard.snapshot(t + 6_000);
        assertTrue(hardWin.value(EmotionContinuity.JOY) > .5);
        assertTrue(hardWin.value(EmotionContinuity.RELIEF) > .35);
        assertTrue("coexisting joy and relief", hardWin.value(EmotionContinuity.EXCITEMENT) > .25);
        assertNotNull(hard.lastPeak());
        assertTrue("prior tension raises intensity", hard.lastPeak().priorTension() > .5);
        assertTrue(hardWin.afterglow() > .35);

        var easy = new EmotionContinuity();
        easy.observe(t + 6_000, "win", .9);
        var easyWin = easy.snapshot(t + 6_000);
        assertTrue(hardWin.value(EmotionContinuity.JOY) > easyWin.value(EmotionContinuity.JOY) + .2);
        assertTrue(hardWin.value(EmotionContinuity.RELIEF) > easyWin.value(EmotionContinuity.RELIEF) + .15);
        assertTrue(easy.lastPeak().priorTension() < .1);

        // Ten seconds later both still carry residual feeling, but hard battle remains stronger.
        var hardLater = hard.snapshot(t + 16_000);
        var easyLater = easy.snapshot(t + 16_000);
        assertTrue(hardLater.value(EmotionContinuity.JOY) > .15);
        assertTrue(hardLater.value(EmotionContinuity.RELIEF) > .15);
        assertTrue(hardLater.value(EmotionContinuity.JOY) > easyLater.value(EmotionContinuity.JOY));
        assertTrue(hardLater.value(EmotionContinuity.RELIEF) > easyLater.value(EmotionContinuity.RELIEF));
        assertTrue(hardLater.afterglow() > 0);
        assertTrue(hardLater.summary().contains("joy="));
        assertTrue(hardLater.summary().contains("relief="));
        assertTrue(java.util.Set.of("happy", "laugh").contains(hard.snapshot(t + 8_000).expression()));
    }

    @Test public void dimensionsDecayAtDifferentRatesAndDoNotJumpToTheNextEmotion() {
        var e = new EmotionContinuity();
        long t = 5_000_000;
        e.observe(t, "surprise", .9);
        e.observe(t + 100, "sad", .8);
        var early = e.snapshot(t + 100);
        assertTrue(early.value(EmotionContinuity.SURPRISE) > .4);
        assertTrue(early.value(EmotionContinuity.SADNESS) > .3);
        var later = e.snapshot(t + 20_000);
        assertTrue("fast surprise fades", later.value(EmotionContinuity.SURPRISE) < early.value(EmotionContinuity.SURPRISE) * .1);
        assertTrue("sadness persists", later.value(EmotionContinuity.SADNESS) > .1);
        var longAfter = e.snapshot(t + 5 * 60_000);
        assertEquals(0, longAfter.intensity(), .001);
        assertEquals("idle", longAfter.expression());
    }

    @Test public void ordinaryEventsMapToExistingExpressionNamesAndDoNotAssertUserEmotion() {
        var e = new EmotionContinuity();
        long t = 2_000_000;
        e.observe(t, "funny", .9);
        assertTrue(java.util.Set.of("happy", "laugh").contains(e.expression(t + 100)));
        var moved = new EmotionContinuity();
        moved.observe(t, "moved", .9);
        assertTrue(java.util.Set.of("tear", "sad", "relaxed").contains(moved.expression(t + 100)));
        assertTrue(moved.snapshot(t + 100).value(EmotionContinuity.EMPATHY) > .3);
        var worry = new EmotionContinuity();
        worry.observe(t, "scared", .9);
        assertEquals("worry", worry.expression(t + 100));
        assertTrue(worry.history().get(0).startsWith("scared:"));
        worry.reset();
        assertEquals("idle", worry.expression(t + 200));
        assertTrue(worry.history().isEmpty());
    }
}
