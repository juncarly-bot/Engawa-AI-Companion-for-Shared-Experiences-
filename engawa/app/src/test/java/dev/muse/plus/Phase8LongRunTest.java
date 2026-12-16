package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Eight hours of shared viewing at one frame every 20 s (1,440 frames) on the JVM. Measured; the phone is not. */
public class Phase8LongRunTest {
    @Test public void eightHoursStayCheapAndBounded() throws Exception {
        var r = Phase8LongRun.run(Phase8SessionEval.config(), 1440, 20);
        System.out.println("JVM long run: " + r.line());
        assertTrue("mean per frame " + r.meanMs(), r.meanMs() < 10);
        assertTrue("saved engine state " + r.engineStateBytes(), r.engineStateBytes() < 2_000_000);
        assertTrue("story memory " + r.narrativeBytes(), r.narrativeBytes() < 2_000_000);
        assertTrue("retained heap grows by " + (r.heapAfterKb() - r.heapBeforeKb()) + " KB", r.heapAfterKb() - r.heapBeforeKb() < 64 * 1024);
    }
}
