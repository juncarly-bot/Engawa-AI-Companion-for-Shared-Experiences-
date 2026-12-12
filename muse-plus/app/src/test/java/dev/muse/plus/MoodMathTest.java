package dev.muse.plus;

import static org.junit.Assert.*;
import org.junit.Test;

public class MoodMathTest {
    @Test public void approachesBaselineWithoutJumping() {
        float initial = .9f, base = .4f;
        assertEquals(initial, MoodMath.relax(initial, base, 0, 30), .00001f);
        float onePeriod = MoodMath.relax(initial, base, 30 * 60000L, 30);
        assertEquals(base + (initial - base) / Math.E, onePeriod, .00001);
        assertTrue(onePeriod > base && onePeriod < initial);
        assertEquals(base, MoodMath.relax(initial, base, 7L * 24 * 60 * 60000, 30), .00001f);
    }
    @Test public void relaxationIsStableAcrossUpdatesAndInvalidState() {
        float first = MoodMath.relax(.8f, .5f, 300000, 30);
        assertEquals(MoodMath.relax(.8f, .5f, 600000, 30), MoodMath.relax(first, .5f, 300000, 30), .00001f);
        assertEquals(.5f, MoodMath.relax(Float.NaN, .5f, 1000, 0), .00001f);
        assertEquals(.8f, MoodMath.relax(.8f, .5f, -1000, 30), .00001f);
    }
}
