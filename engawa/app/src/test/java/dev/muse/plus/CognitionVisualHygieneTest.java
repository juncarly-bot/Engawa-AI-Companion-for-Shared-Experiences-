package dev.muse.plus;

import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Cognition visual hygiene (Phase 2): a dHash delta of 8-19 bits is only a scene cut with corroboration (border red
 * or recent salient audio); >= 20 bits is a hard cut. The old >= 8 rule had 0.225 precision on real film.
 */
public class CognitionVisualHygieneTest {
    private static final VisualStats.Stats RED = new VisualStats.Stats(.2, 0, .1, .4, .2);

    private static long hash(String hex) { return Long.parseUnsignedLong(hex, 16); }

    @Test public void softDeltaNeedsCorroborationAndHardCutIsTwentyBits() {
        var c = new Cognition();
        c.bind("app", "work");
        long base = hash("0000000000000000"), soft = hash("0000000000000fff"), hard = hash("0000000000ffffff");
        c.screen(1000, "画面A", "", base, VisualStats.Stats.EMPTY);
        c.screen(2000, "画面A", "", soft, VisualStats.Stats.EMPTY);
        assertFalse("12 bits without corroboration is not a cut", c.debug().contains("画面転換"));
        assertEquals(12, c.lastCutBits());
        assertEquals(0, c.unchangedFrames()); // a 12-bit delta is not an unchanged frame

        var red = new Cognition();
        red.bind("app", "work");
        red.screen(1000, "画面A", "", base, VisualStats.Stats.EMPTY);
        red.screen(2000, "画面A", "", soft, RED);
        assertTrue("12 bits with red border is a cut", red.debug().contains("画面転換"));
        assertTrue(red.lastCut());

        var audio = new Cognition();
        audio.bind("app", "work");
        audio.sounds(900, List.of(new AcousticEvents.Hit("歓声", 900, 975, .9f)));
        audio.screen(1000, "画面A", "", base, VisualStats.Stats.EMPTY);
        audio.screen(2000, "画面B", "", soft, VisualStats.Stats.EMPTY);
        assertTrue("12 bits with recent salient audio is a cut", audio.debug().contains("画面転換"));

        var hardCut = new Cognition();
        hardCut.bind("app", "work");
        hardCut.screen(1000, "画面A", "", base, VisualStats.Stats.EMPTY);
        hardCut.screen(2000, "画面A", "", hard, VisualStats.Stats.EMPTY);
        assertTrue("24 bits is a hard cut", hardCut.lastCut());
        assertEquals(24, hardCut.lastCutBits());
    }

    @Test public void oldScreenSignatureStillWorksForExistingCallers() {
        var c = new Cognition();
        c.screen(0, "score: 1", "hello", 1);
        assertTrue(c.debug().contains("出現"));
        c.screen(10000, "score: 1", "", 1, VisualStats.Stats.EMPTY);
        assertTrue(c.unchangedFrames() >= 1);
        c.clear();
        assertEquals(0, c.unchangedFrames());
        assertEquals(VisualStats.Stats.EMPTY, c.stats());
    }
}
