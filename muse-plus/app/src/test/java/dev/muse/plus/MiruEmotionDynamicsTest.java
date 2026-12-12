package dev.muse.plus;

import static org.junit.Assert.*;
import org.junit.Test;

public class MiruEmotionDynamicsTest {
    @Test public void matchesUpstreamOneHourDecayAndInertia() {
        var state = new MiruEmotionDynamics.State(1, 1, 1000);
        var decayed = MiruEmotionDynamics.decay(state, 3601000);
        assertEquals(.9, decayed.valence(), .00001);
        assertEquals(.92, decayed.arousal(), .00001);
        var blended = MiruEmotionDynamics.update(new MiruEmotionDynamics.State(0, .2, 1000), 1, 1, 1000);
        assertEquals(.6, blended.valence(), .00001);
        assertEquals(.68, blended.arousal(), .00001);
    }
    @Test public void guardsBadInputsAndShortTime() {
        var state = new MiruEmotionDynamics.State(.5, .7, 1000);
        assertEquals(state, MiruEmotionDynamics.decay(state, 360999));
        var sanitized = MiruEmotionDynamics.update(state, Double.NaN, 100, 1000);
        assertTrue(Double.isFinite(sanitized.valence()));
        assertTrue(sanitized.arousal() <= 1);
    }
}
