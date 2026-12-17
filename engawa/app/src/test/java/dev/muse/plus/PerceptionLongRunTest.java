package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Long-run behaviour of the Phase 3/4/5 structures without Android: the Turbo controller stays inside its bounds over
 * two simulated hours, bounded queues and the Astra feed keep constant memory under heavy traffic, and the visual
 * statistics stay finite. Device-level 60-minute thermal/battery/memory measurement is still listed as unverified.
 */
public class PerceptionLongRunTest {
    @Test public void twoHoursOfTurboStaysInsideTheResearchedBounds() {
        var turbo = new AdaptiveTurbo();
        long at = 0;
        long min = Long.MAX_VALUE, max = 0;
        int bursts = 0, slow = 0, staticFrames = 0;
        for (int i = 0; i < 2400; i++) { // 2400 decisions at >= 3 s spans two hours
            boolean trigger = i % 37 == 0;
            boolean unchanged = i % 50 < 20;
            boolean bad = i % 400 == 399; // periodic low battery / power save / thermal / backpressure
            var signals = new AdaptiveTurbo.Signals(trigger, false, false, unchanged, bad, bad, bad, bad);
            long interval = turbo.next(35_000, signals, at);
            assertTrue("interval " + interval, interval >= AdaptiveTurbo.MIN_GAP_MS && interval <= AdaptiveTurbo.SLOW_MS);
            min = Math.min(min, interval);
            max = Math.max(max, interval);
            if (interval == AdaptiveTurbo.BURST_MS) bursts++;
            if (interval == AdaptiveTurbo.SLOW_MS) slow++;
            if (interval >= AdaptiveTurbo.STATIC_FIRST_MS && interval < AdaptiveTurbo.SLOW_MS) staticFrames++;
            String mode = AdaptiveTurbo.mode(signals, interval);
            assertTrue(mode, java.util.Set.of("通常観察", "重要場面", "静止", "減速").contains(mode));
            at += interval;
        }
        assertTrue(at >= 2 * 3_600_000L);
        assertEquals(AdaptiveTurbo.BURST_MS, min);
        assertEquals(AdaptiveTurbo.SLOW_MS, max);
        assertTrue("bursts " + bursts, bursts > 0);
        assertTrue("slow ticks " + slow, slow > 0);
        assertTrue("static dwell " + staticFrames, staticFrames > 0);
    }

    @Test public void boundedQueuesAndFeedKeepConstantMemoryUnderHeavyTraffic() {
        var fan = new AudioFanout<short[]>();
        var vad = fan.channel("vad", 4);
        var yamnet = fan.channel("yamnet", 8);
        var asr = fan.channel("asr", 2);
        for (int i = 0; i < 200_000; i++) {
            fan.publish(new short[4000], i * 250L);
            if (i % 4 == 0) vad.drain(null);           // VAD keeps up
            if (i % 8 == 0) yamnet.drain(null);        // YAMNet keeps up
            // ASR is intentionally slow (every 10 000 blocks) -> drops, never growth
            if (i % 10_000 == 0) asr.drain(null);
        }
        assertTrue(vad.depth() <= 4);
        assertTrue(yamnet.depth() <= 8);
        assertTrue("asr capped", asr.depth() <= 2);
        assertEquals(200_000, asr.published());
        assertEquals(200_000, asr.drained() + asr.depth() + asr.dropped());
        PerceptionFeed.clear();
        for (int i = 0; i < 50_000; i++) PerceptionFeed.publish(i, "packet", "victory_or_clear / 3事実");
        assertEquals(PerceptionFeed.MAX_EVENTS, PerceptionFeed.since(0).size());
        assertEquals(50_000, PerceptionFeed.sequence());
        assertTrue(PerceptionFeed.since(49_990).size() <= PerceptionFeed.MAX_EVENTS);
        PerceptionFeed.clear();
    }

    @Test public void visualStatisticsStayFiniteAndFastOnManyFrames() {
        int w = 64, h = 36;
        int[] px = new int[w * h];
        long start = System.nanoTime();
        for (int frame = 0; frame < 1000; frame++) {
            for (int i = 0; i < px.length; i++) px[i] = 0xff000000 | ((i * 31 + frame * 17) & 0xffffff);
            var s = VisualStats.analyze(px, w, h);
            assertTrue(Double.isFinite(s.motionScore()) && s.motionScore() >= 0 && s.motionScore() <= 1);
            assertTrue(Double.isFinite(s.brightness()) && s.brightness() >= 0 && s.brightness() <= 1);
            assertTrue(s.borderRedRatio() >= 0 && s.borderRedRatio() <= 1);
            assertTrue(s.centerGoldRatio() >= 0 && s.centerGoldRatio() <= 1);
            assertTrue(s.laplacianMotionVar() >= 0 && s.laplacianMotionVar() <= 1);
        }
        long elapsedMs = (System.nanoTime() - start) / 1_000_000;
        assertTrue("1000 frames in " + elapsedMs + " ms on the build JVM", elapsedMs < 5000);
    }
}
