package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 6 runtime optimization primitives: RuntimeBudget tiers/hysteresis, pool, VAD silence gate, Turbo preview. */
public class RuntimeOptimizationTest {
    private static RuntimeBudget.Inputs inputs(int thermal, boolean powerSave, int battery, boolean interactive,
                                               boolean speaking, boolean backpressure) {
        return new RuntimeBudget.Inputs(thermal, powerSave, battery, interactive, speaking, backpressure);
    }

    @Test public void runtimeBudgetTiersHysteresisAndRenderCaps() {
        RuntimeBudget b = new RuntimeBudget();
        var full = b.step(0, inputs(0, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.FULL, full.tier());
        assertFalse(full.observationPaused());
        assertTrue(full.ocrStaticReuse());
        assertEquals(1000, full.yamnetIntervalMs());
        assertEquals("all", full.asrMode());
        assertEquals(38, RuntimeBudget.renderCaps(full)[0]);
        assertEquals(84, RuntimeBudget.renderCaps(full)[1]);
        assertEquals(160, RuntimeBudget.renderCaps(full)[2]);
        var speaking = new RuntimeBudget().step(0, inputs(0, false, 80, true, true, false));
        assertEquals(1500, speaking.yamnetIntervalMs());

        // Escalation is immediate: MODERATE thermal / backpressure.
        var moderate = b.step(1000, inputs(2, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.MODERATE, moderate.tier());
        assertEquals(2500, moderate.yamnetIntervalMs());
        assertEquals("priority", moderate.asrMode());
        assertArrayEquals(new int[]{100, 200, 333}, RuntimeBudget.renderCaps(moderate));
        // Recovery hysteresis: a lighter condition must hold 60 s before de-escalating.
        var held1 = b.step(2000, inputs(1, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.MODERATE, held1.tier());
        var held2 = b.step(61_999, inputs(1, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.MODERATE, held2.tier());
        var released = b.step(62_000, inputs(0, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.FULL, released.tier());
        // SEVERE/Critical stops YAMNet/ASR and pauses observation.
        var severe = b.step(70_000, inputs(4, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.SEVERE, severe.tier());
        assertEquals(0, severe.yamnetIntervalMs());
        assertEquals("off", severe.asrMode());
        assertTrue(severe.observationPaused());
        assertFalse(severe.ocrStaticReuse());
        assertArrayEquals(new int[]{132, 333, 500}, RuntimeBudget.renderCaps(severe));
        // Screen off -> immediate SEVERE; screen on -> immediate raw tier (no recovery hold).
        var off = b.step(80_000, inputs(0, false, 80, false, false, false));
        assertEquals(RuntimeBudget.Tier.SEVERE, off.tier());
        assertTrue(off.observationPaused());
        assertFalse(off.audioCaptureEnabled());
        var on = b.step(81_000, inputs(0, false, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.FULL, on.tier());
        // Power save / low battery / light thermal -> LIGHT; conserve caps render to 400 ms.
        var light = b.step(200_000, inputs(0, true, 80, true, false, false));
        assertEquals(RuntimeBudget.Tier.LIGHT, light.tier());
        assertEquals(2000, light.yamnetIntervalMs());
        assertEquals("all", light.asrMode());
        assertTrue(light.conserveBattery());
        assertArrayEquals(new int[]{400, 400, 400}, RuntimeBudget.renderCaps(light));
        assertEquals(RuntimeBudget.Tier.LIGHT, new RuntimeBudget().step(0, inputs(0, false, 15, true, false, false)).tier());
        assertEquals(RuntimeBudget.Tier.LIGHT, new RuntimeBudget().step(0, inputs(1, false, 80, true, false, false)).tier());
        assertEquals(RuntimeBudget.Tier.MODERATE, new RuntimeBudget().step(0, inputs(1, true, 80, true, false, false)).tier());
        assertEquals(RuntimeBudget.Tier.MODERATE, new RuntimeBudget().step(0, inputs(0, false, 80, true, false, true)).tier());
        assertEquals(RuntimeBudget.Tier.SEVERE, new RuntimeBudget().step(0, inputs(PowerManagerConstants.CRITICAL, false, 80, true, false, false)).tier());
    }

    private static final class PowerManagerConstants {
        static final int CRITICAL = android.os.PowerManager.THERMAL_STATUS_CRITICAL;
    }

    @Test public void audioBlockPoolReusesAndBoundsOverflow() {
        var pool = new AudioBlockPool(4);
        assertEquals(4, pool.capacity());
        short[] a = pool.acquire(), b = pool.acquire(), c = pool.acquire(), d = pool.acquire();
        assertNotNull(a);
        assertEquals(AudioBlockPool.BLOCK_SAMPLES, a.length);
        short[] overflow = pool.acquire();
        assertEquals(1, pool.overflow());
        assertNotSame(a, overflow);
        pool.release(a);
        assertSame(a, pool.acquire());
        pool.release(new short[10]);
        pool.release(null);
    }

    @Test public void vadSilenceGateSkipsOnlyAfterTwoQuietBlocksAndWakesImmediately() {
        var gate = new VadSilenceGate();
        assertFalse(gate.onBlock(0.0f));
        assertTrue(gate.onBlock(0.0005f));
        assertTrue(gate.onBlock(0.0f));
        assertFalse("any louder block wakes Silero immediately", gate.onBlock(0.05f));
        assertFalse(gate.onBlock(0.0f));
        assertTrue(gate.onBlock(0.001f));
        gate.reset();
        assertFalse(gate.onBlock(0.0f));
    }

    @Test public void adaptiveTurboPreviewDoesNotMutateStateAndMatchesNextDecision() {
        var control = new AdaptiveTurbo();
        var probe = new AdaptiveTurbo();
        long[] times = {0, 3000, 4200, 5400, 7000, 17000, 29000, 41000, 53000, 65000};
        for (long at : times) {
            AdaptiveTurbo.Signals s = new AdaptiveTurbo.Signals(at == 7000 || at == 17000, false, false, at >= 17000,
                    false, false, false, false);
            int streakBefore = probe.unchangedStreak();
            long lastBefore = probe.lastAt();
            long p = probe.preview(3000, s, at);
            long p2 = probe.preview(3000, s, at);
            assertEquals("preview is pure at t=" + at, p, p2);
            assertEquals("preview state untouched at t=" + at, streakBefore, probe.unchangedStreak());
            assertEquals("preview lastAt untouched at t=" + at, lastBefore, probe.lastAt());
            long expected = control.next(3000, s, at);
            long actual = probe.next(3000, s, at);
            assertEquals("preview must not change the next commit at t=" + at, expected, actual);
        }
    }
}
