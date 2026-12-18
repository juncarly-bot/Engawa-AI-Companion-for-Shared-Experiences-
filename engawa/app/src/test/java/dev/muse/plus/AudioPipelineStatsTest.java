package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 8 item 2: real SenseVoice decode and the synthetic slow consumer are counted separately. */
public class AudioPipelineStatsTest {
    @Test public void realAndSimulatedEvidenceAreNeverMixedInTheLine() {
        var real = new AudioPipelineStats(AudioPipelineStats.Evidence.REAL_DECODE);
        real.offered(1);
        real.offered(2);
        real.delivered(12, 4.5);
        real.delivered(30, 9.5);
        real.dropped(1);
        var snapshot = real.snapshot();
        assertEquals(AudioPipelineStats.Evidence.REAL_DECODE, snapshot.evidence());
        assertEquals(2, snapshot.offered());
        assertEquals(2, snapshot.delivered());
        assertEquals(1, snapshot.dropped());
        assertEquals(2, snapshot.maxDepth());
        assertEquals(2, snapshot.decodeCount());
        assertEquals(7.0, snapshot.decodeMeanMs(), 1e-9);
        assertEquals(9.5, snapshot.decodeMaxMs(), 1e-9);
        assertEquals(21.0, snapshot.latencyMeanMs(), 1e-9);
        assertEquals(30.0, snapshot.latencyMaxMs(), 1e-9);
        String realLine = snapshot.line("asr_real");
        assertTrue(realLine, realLine.contains("evidence=real_decode"));
        assertTrue(realLine, realLine.contains("simulatedDecodeMs=0"));

        var pseudo = new AudioPipelineStats(AudioPipelineStats.Evidence.PSEUDO_LOAD, 2000);
        pseudo.offered(1);
        pseudo.delivered(2000, 2000);
        String pseudoLine = pseudo.snapshot().line("asr_pseudo");
        assertTrue(pseudoLine, pseudoLine.contains("evidence=pseudo_load"));
        assertTrue(pseudoLine, pseudoLine.contains("simulatedDecodeMs=2000"));
        assertEquals(1, pseudo.snapshot().delivered());
        assertEquals(2000.0, pseudo.snapshot().decodeMeanMs(), 1e-9);
    }

    @Test public void droppedItemsLeaveTheDepthAndResetClearsAll() {
        var stats = new AudioPipelineStats(AudioPipelineStats.Evidence.REAL_DECODE);
        stats.offered(3);
        assertEquals(3, stats.snapshot().lastDepth());
        stats.dropped(2);
        assertEquals(1, stats.snapshot().lastDepth());
        assertEquals(2, stats.snapshot().dropped());
        stats.queueDepth(0);
        assertEquals(0, stats.snapshot().lastDepth());
        stats.reset();
        assertEquals(0, stats.snapshot().offered());
        assertEquals(0, stats.snapshot().dropped());
        assertEquals(0, stats.snapshot().maxDepth());
    }
}
