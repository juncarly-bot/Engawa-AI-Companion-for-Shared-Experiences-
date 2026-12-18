package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 8 item 2: audio spans are aligned to video observation timestamps without a decode-latency shift. */
public class AudioVideoClockTest {
    @Test public void pointAndSpanDistances() {
        long[] observations = {1000, 4000, 7000};
        assertEquals(250, AudioVideoClock.nearestPoint(1250, observations));
        assertEquals(Long.MAX_VALUE, AudioVideoClock.nearestPoint(1250, new long[0]));
        assertEquals(0, AudioVideoClock.distanceToSpan(2000, 4000, 3000));
        assertEquals(0, AudioVideoClock.distanceToSpan(2000, 4000, 4000));
        assertEquals(500, AudioVideoClock.distanceToSpan(2000, 4000, 1500));
        assertEquals(250, AudioVideoClock.distanceToSpan(2000, 4000, 4250));

        var skew = AudioVideoClock.nearestSpan(2000, 4000, observations);
        assertEquals(0, skew.distanceMs());
        assertEquals(1, skew.index());
        assertEquals(1000, skew.signedOffsetMs()); // observation 4000 - span centre 3000
    }

    @Test public void lateDecodeDeliveryDoesNotShiftTheUtteranceIntoTheNextScene() {
        // A 3.5 s utterance [1500, 5000] decoded 2 s later (delivery 7000). The old end/delivery stamp at 7000 would
        // sit on the next video observation; the span-aware alignment sees the observation 4000 inside the utterance.
        long[] observations = {1000, 4000, 7000};
        long oldDeliveryStamp = 7000;
        long oldSkew = AudioVideoClock.nearestPoint(oldDeliveryStamp, observations);
        var spanSkew = AudioVideoClock.nearestSpan(1500, 5000, observations);
        assertEquals(0, oldSkew);
        assertEquals(0, spanSkew.distanceMs());
        // And a span that ends 600 ms before an observation is closer than a late delivery 1.9 s after it.
        var lateSpan = AudioVideoClock.nearestSpan(1800, 3400, observations);
        assertEquals(600, lateSpan.distanceMs());
        assertEquals(1, lateSpan.index());
        assertEquals(1400, lateSpan.signedOffsetMs()); // observation 4000 - span centre 2600
        assertEquals(2.0, AudioVideoClock.mean(new long[]{0, 2, 4}), 1e-9);
        assertEquals(0.0, AudioVideoClock.mean(new long[0]), 1e-9);
    }
}
