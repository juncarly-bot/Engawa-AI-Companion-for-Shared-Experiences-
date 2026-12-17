package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Pure-Java visual statistics (research Tier 1C): border red, centre gold, Laplacian motion, brightness. */
public class VisualStatsTest {
    private static final int W = 64, H = 36;

    private static int[] fill(int argb) {
        int[] px = new int[W * H];
        java.util.Arrays.fill(px, argb);
        return px;
    }

    private static int rgb(int r, int g, int b) { return 0xff000000 | (r << 16) | (g << 8) | b; }

    @Test public void flatScreenHasNoMotionOrRedOrGold() {
        var s = VisualStats.analyze(fill(rgb(40, 60, 90)), W, H);
        assertEquals(0.0, s.borderRedRatio(), 1e-9);
        assertEquals(0.0, s.centerGoldRatio(), 1e-9);
        assertEquals(0.0, s.laplacianMotionVar(), 1e-9);
        assertEquals(0.0, s.motionScore(), 1e-9);
        assertEquals(60 / 255.0, s.brightness(), 0.02);
    }

    @Test public void redDangerBorderIsDetected() {
        int[] px = fill(rgb(30, 30, 30));
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++)
            if (x < 8 || x >= W - 8 || y < 5 || y >= H - 5) px[y * W + x] = rgb(230, 40, 40);
        var s = VisualStats.analyze(px, W, H);
        assertTrue("border red " + s.borderRedRatio(), s.borderRedRatio() > 0.8);
        assertTrue(s.motionScore() >= 0.4 * s.borderRedRatio());
    }

    @Test public void goldTrophyInTheCentreIsDetected() {
        int[] px = fill(rgb(20, 20, 20));
        for (int y = H / 4; y < H - H / 4; y++) for (int x = W / 4; x < W - W / 4; x++) px[y * W + x] = rgb(240, 200, 40);
        var s = VisualStats.analyze(px, W, H);
        assertTrue("gold " + s.centerGoldRatio(), s.centerGoldRatio() > 0.8);
        assertEquals(0.0, s.borderRedRatio(), 1e-9);
    }

    @Test public void checkerboardHasHighLaplacianMotion() {
        int[] px = new int[W * H];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) px[y * W + x] = ((x + y) & 1) == 0 ? rgb(255, 255, 255) : rgb(0, 0, 0);
        var s = VisualStats.analyze(px, W, H);
        assertTrue("laplacian " + s.laplacianMotionVar(), s.laplacianMotionVar() > 0.5);
        assertTrue(s.motionScore() >= 0.3);
        assertTrue(s.motionScore() <= 1.0);
        assertEquals(0.5, s.brightness(), 0.02);
    }

    @Test public void unusableInputReturnsZeroedStats() {
        assertEquals(VisualStats.Stats.EMPTY, VisualStats.analyze(null, W, H));
        assertEquals(VisualStats.Stats.EMPTY, VisualStats.analyze(new int[10], W, H));
        assertEquals(VisualStats.Stats.EMPTY, VisualStats.analyze(new int[16], 2, 2));
    }

    @Test public void dHashHammingCountsDifferentBits() {
        assertEquals(0, VisualStats.hamming(0L, 0L));
        assertEquals(4, VisualStats.hamming(0x0fL, 0x00L));
        assertEquals(64, VisualStats.hamming(-1L, 0L));
    }
}
