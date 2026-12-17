package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Adaptive Turbo observation interval (research Phase 3): 3 s base, 1.1-1.5 s burst on audio/visual/important
 * triggers for 4-6 s, 10-20 s backoff after three unchanged frames, forced slow mode at low battery, power saving,
 * thermal warning or frame backpressure. Only the observation cadence is decided here, never a model call.
 */
public class AdaptiveTurboIntervalTest {
    private static AdaptiveTurbo.Signals quiet(boolean unchanged) {
        return new AdaptiveTurbo.Signals(false, false, false, unchanged, false, false, false, false);
    }

    @Test public void normalObservationIsThreeSeconds() {
        var turbo = new AdaptiveTurbo();
        long at = 100_000;
        assertEquals(3000, turbo.next(35_000, quiet(false), at));
        assertEquals(3000, turbo.next(35_000, quiet(false), at + 3000));
        assertEquals(AdaptiveTurbo.BASE_MS, turbo.next(0, quiet(false), at));
    }

    @Test public void audioSpikeBurstsIntoTheResearchWindowThenReturnsToBase() {
        var turbo = new AdaptiveTurbo();
        long at = 10_000;
        long interval = turbo.next(35_000, AdaptiveTurbo.Signals.audio(false), at);
        assertTrue("burst " + interval, interval >= 1100 && interval <= 1500);
        assertEquals(1200, interval);
        assertTrue(turbo.bursting(at + 4999));
        assertFalse(turbo.bursting(at + 5000));
        // Burst holds 4-6 s (5 s here) even with unchanged frames, then returns to the 3 s base.
        assertEquals(1200, turbo.next(35_000, quiet(true), at + 4800));
        assertEquals(3000, turbo.next(35_000, quiet(false), at + 5001));
    }

    @Test public void visualAndImportantTriggersAlsoBurst() {
        for (var s : new AdaptiveTurbo.Signals[]{AdaptiveTurbo.Signals.visual(false), AdaptiveTurbo.Signals.important(false)}) {
            long interval = new AdaptiveTurbo().next(35_000, s, 1000);
            assertTrue("trigger burst " + interval, interval >= 1100 && interval <= 1500);
        }
    }

    @Test public void staticScreenBacksOffToTenThenTwentySeconds() {
        var turbo = new AdaptiveTurbo();
        long at = 0;
        assertEquals(3000, turbo.next(35_000, quiet(true), at += 3000)); // 1 unchanged
        assertEquals(3000, turbo.next(35_000, quiet(true), at += 3000)); // 2 unchanged
        assertEquals(10_000, turbo.next(35_000, quiet(true), at += 3000)); // 3 unchanged -> 10 s
        assertEquals(10_000, turbo.next(35_000, quiet(true), at += 10_000)); // 4
        assertEquals(10_000, turbo.next(35_000, quiet(true), at += 10_000)); // 5
        assertEquals(20_000, turbo.next(35_000, quiet(true), at += 10_000)); // 6 unchanged -> 20 s
        assertEquals(20_000, turbo.next(35_000, quiet(true), at += 20_000));
        // A change resets the dwell and returns to the base cadence.
        assertEquals(3000, turbo.next(35_000, quiet(false), at + 20_000));
    }

    @Test public void lowBatteryPowerSaveThermalAndBackpressureForceSlowMode() {
        var normal = AdaptiveTurbo.Signals.quiet(false);
        long[][] cases = {
                {1, 0, 0, 0}, // conserve (power save)
                {0, 0, 1, 0}, // battery <= 20%
                {0, 1, 0, 0}, // thermal warning
                {0, 0, 0, 1}, // frame backpressure
        };
        for (long[] c : cases) {
            var turbo = new AdaptiveTurbo();
            turbo.next(0, AdaptiveTurbo.Signals.important(false), 1000); // burst active
            var slow = normal.slow(c[0] == 1, c[1] == 1, c[2] == 1, c[3] == 1);
            long interval = turbo.next(35_000, slow, 2000);
            assertEquals("slow mode", AdaptiveTurbo.SLOW_MS, interval);
            assertFalse("burst cleared", turbo.bursting(2000));
            assertEquals("減速", AdaptiveTurbo.mode(slow, interval));
        }
    }

    @Test public void configuredShorterIntervalIsHonouredButClampedToTheMinimumGap() {
        assertEquals(1100, new AdaptiveTurbo().next(500, quiet(false), 1000));
        assertEquals(2000, new AdaptiveTurbo().next(2000, quiet(false), 1000));
        assertEquals(3000, new AdaptiveTurbo().next(60_000, quiet(false), 1000)); // long user interval is capped at 3 s
    }

    @Test public void observationModesForAstra() {
        assertEquals("通常観察", AdaptiveTurbo.mode(quiet(false), 3000));
        assertEquals("重要場面", AdaptiveTurbo.mode(quiet(false), 1200));
        assertEquals("静止", AdaptiveTurbo.mode(quiet(true), 10_000));
        assertEquals("静止", AdaptiveTurbo.mode(quiet(true), 20_000));
        assertEquals("減速", AdaptiveTurbo.mode(quiet(true).slow(false, false, true, false), 20_000));
    }

    @Test public void resetForgetsBurstAndDwell() {
        var turbo = new AdaptiveTurbo();
        turbo.next(0, AdaptiveTurbo.Signals.audio(true), 1000);
        turbo.next(0, quiet(true), 2000);
        assertTrue(turbo.unchangedStreak() > 0);
        turbo.reset();
        assertFalse(turbo.bursting(3000));
        assertEquals(0, turbo.unchangedStreak());
        assertEquals(3000, turbo.next(0, quiet(false), 4000));
    }
}
