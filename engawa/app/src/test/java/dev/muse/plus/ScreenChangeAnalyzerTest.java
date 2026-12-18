package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 3: static/subtitle/HUD/scroll/pan/scene-cut separation and dynamic cadence suggestions. */
public class ScreenChangeAnalyzerTest {
    private static final int W = 32, H = 18;

    private static ScreenChangeAnalyzer.Grid grid(float... rows) {
        float[] luma = new float[W * H];
        for (int i = 0; i < luma.length; i++) luma[i] = rows[i % rows.length];
        return ScreenChangeAnalyzer.Grid.fromLuma(luma, W, H);
    }

    private static ScreenChangeAnalyzer.Grid constant(float value) {
        float[] luma = new float[W * H];
        java.util.Arrays.fill(luma, value);
        return ScreenChangeAnalyzer.Grid.fromLuma(luma, W, H);
    }

    private static ScreenChangeAnalyzer.Grid pattern(int seed) {
        float[] luma = new float[W * H];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++)
            luma[y * W + x] = ((x * 17 + y * 31 + seed * 53) % 211) * 1.2f;
        return ScreenChangeAnalyzer.Grid.fromLuma(luma, W, H);
    }

    private static ScreenChangeAnalyzer.Grid shifted(ScreenChangeAnalyzer.Grid base, int dx, int dy) {
        float[] luma = new float[W * H];
        for (int y = 0; y < H; y++) for (int x = 0; x < W; x++) luma[y * W + x] = base.at(x - dx, y - dy);
        return ScreenChangeAnalyzer.Grid.fromLuma(luma, W, H);
    }

    @Test public void staticFramesBackOffAndAreNotImportant() {
        var g = pattern(1);
        var change = ScreenChangeAnalyzer.analyze(g, pattern(1));
        assertEquals(ScreenChangeAnalyzer.Kind.STATIC, change.kind());
        assertFalse(change.changed());
        assertFalse(change.important());
        assertEquals(AdaptiveTurbo.STATIC_FIRST_MS, ScreenChangeAnalyzer.suggestedInterval(change, 3000));
        assertTrue(change.describe().contains("STATIC"));
    }

    @Test public void subtitleAndHudUpdatesAreSeparated() {
        float[] base = new float[W * H];
        java.util.Arrays.fill(base, 40f);
        var prev = ScreenChangeAnalyzer.Grid.fromLuma(base, W, H);
        float[] subtitle = base.clone();
        for (int y = 13; y < H; y++) for (int x = 0; x < W; x++) subtitle[y * W + x] = 220f;
        var sub = ScreenChangeAnalyzer.analyze(prev, ScreenChangeAnalyzer.Grid.fromLuma(subtitle, W, H));
        assertEquals(ScreenChangeAnalyzer.Kind.SUBTITLE, sub.kind());
        assertFalse(sub.important());
        assertTrue(ScreenChangeAnalyzer.suggestedInterval(sub, 3000) <= 2500);
        float[] hud = base.clone();
        for (int y = 0; y < 4; y++) for (int x = 0; x < W; x++) hud[y * W + x] = 230f;
        var hudChange = ScreenChangeAnalyzer.analyze(prev, ScreenChangeAnalyzer.Grid.fromLuma(hud, W, H));
        assertEquals(ScreenChangeAnalyzer.Kind.HUD, hudChange.kind());
        assertTrue(hudChange.important());
        assertEquals(AdaptiveTurbo.BURST_MS, ScreenChangeAnalyzer.suggestedInterval(hudChange, 3000));
    }

    @Test public void sceneCutIsImportantAndUsesBurstCadence() {
        var cut = ScreenChangeAnalyzer.analyze(constant(10), constant(240));
        assertEquals(ScreenChangeAnalyzer.Kind.SCENE_CUT, cut.kind());
        assertTrue(cut.important());
        assertTrue(cut.visualTrigger());
        assertEquals(AdaptiveTurbo.BURST_MS, ScreenChangeAnalyzer.suggestedInterval(cut, 3000));
    }

    @Test public void verticalScrollAndHorizontalCameraPanAreCompensated() {
        var base = pattern(3);
        var down = shifted(base, 0, -2); // content moved down by two cells
        var scroll = ScreenChangeAnalyzer.analyze(base, down);
        assertTrue(scroll.describe(), scroll.kind() == ScreenChangeAnalyzer.Kind.SCROLL
                || scroll.kind() == ScreenChangeAnalyzer.Kind.CAMERA_PAN);
        assertEquals(-2, scroll.panDy());
        assertEquals(0, scroll.panDx());
        assertTrue(scroll.describe(), scroll.panResidual() < scroll.globalDiff() * 0.5);
        var right = shifted(base, -2, 0);
        var pan = ScreenChangeAnalyzer.analyze(base, right);
        assertEquals(ScreenChangeAnalyzer.Kind.CAMERA_PAN, pan.kind());
        assertEquals(-2, pan.panDx());
        assertFalse(pan.important());
    }

    @Test public void gridFromArgbAveragesColourIntoLuminance() {
        int[] pixels = new int[8 * 8];
        java.util.Arrays.fill(pixels, 0xFFFF0000);
        var grid = ScreenChangeAnalyzer.Grid.fromArgb(pixels, 8, 8, 4, 4);
        assertTrue(grid.usable());
        assertTrue(Math.abs(grid.at(0, 0) - 76.245f) < 1f);
        assertFalse(ScreenChangeAnalyzer.Grid.EMPTY.usable());
        assertEquals(ScreenChangeAnalyzer.Change.NONE, ScreenChangeAnalyzer.analyze(null, grid));
    }
}
