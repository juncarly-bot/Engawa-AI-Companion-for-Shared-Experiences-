package dev.muse.plus;

import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Phase 7 item 9 on Android 15: a stop discards in-flight parallel work immediately. */
@RunWith(AndroidJUnit4.class)
public class StopGateDeviceTest {
    @Test public void stopInvalidatesParallelWorkersImmediately() throws Exception {
        var inputs = new PlaybackGate.Inputs(false, "dev.muse.fixture", true, true, true, true);
        var session = new PlaybackGate.Session();
        int token = session.start();
        var allowedCalls = new AtomicInteger();
        var stoppedAfterStop = new AtomicInteger();
        var stopRequested = new AtomicLong();
        var stopObserved = new AtomicLong();
        var worker = new Thread(() -> {
            while (true) {
                if (!session.valid(token, inputs)) {
                    if (stopRequested.get() > 0) stopObserved.compareAndSet(0, SystemClock.uptimeMillis());
                    stoppedAfterStop.incrementAndGet();
                    return;
                }
                allowedCalls.incrementAndGet();
                Thread.yield();
            }
        }, "phase7-stop-check");
        worker.start();
        SystemClock.sleep(40);
        stopRequested.set(SystemClock.uptimeMillis());
        session.stop();
        worker.join(3000);
        long stopLatency = stopObserved.get() - stopRequested.get();
        assertTrue("worker observed the stop", stopObserved.get() > 0);
        assertTrue("stop latency " + stopLatency + " ms", stopLatency >= 0 && stopLatency < 250);
        assertEquals("worker exits right after the stop", 1, stoppedAfterStop.get());
        assertFalse(session.valid(token, inputs));
        int live = session.start();
        assertTrue(session.valid(live, inputs));
        assertFalse(session.valid(live, new PlaybackGate.Inputs(false, "dev.muse.fixture", false, true, true, true)));
        assertFalse(session.valid(live, new PlaybackGate.Inputs(false, "dev.muse.fixture", true, true, false, true)));
        assertFalse(session.valid(live, new PlaybackGate.Inputs(true, "dev.muse.fixture", true, true, true, true)));
        assertTrue(session.valid(live, inputs));
        Phase7Metrics.write("stop_gate", "stopLatencyMs=" + stopLatency + " allowedChecksBeforeStop=" + allowedCalls.get());
    }
}
