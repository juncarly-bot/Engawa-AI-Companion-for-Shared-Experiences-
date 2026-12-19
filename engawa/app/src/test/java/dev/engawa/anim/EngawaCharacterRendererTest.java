package dev.engawa.anim;

import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase B/F renderer regression tests using a concrete CanvasAdapter recorder (no Android framework). */
public class EngawaCharacterRendererTest {
    private static final class RecordingCanvas implements CanvasAdapter {
        final List<String> ops = new ArrayList<>();
        final List<float[]> ovals = new ArrayList<>();
        int drawRegions, fills, strokes, saves, restores, translates, rotates, scales;

        @Override public void save() { saves++; ops.add("save"); }
        @Override public void restore() { restores++; ops.add("restore"); }
        @Override public void translate(float dx, float dy) { translates++; ops.add("t:" + dx + ":" + dy); assertFinite(dx, "translate x"); assertFinite(dy, "translate y"); }
        @Override public void rotate(float degrees) { rotates++; ops.add("r:" + degrees); assertFinite(degrees, "rotate"); }
        @Override public void scale(float sx, float sy) { scales++; ops.add("s:" + sx + ":" + sy); assertFinite(sx, "scale x"); assertFinite(sy, "scale y"); }
        @Override public void drawBitmapRegion(String key, float sx, float sy, float sw, float sh, float dx, float dy, float dw, float dh) {
            drawRegions++; ops.add("b:" + key + ":" + dx + ":" + dy + ":" + dw + ":" + dh);
            for (float v : new float[]{sx, sy, sw, sh, dx, dy, dw, dh}) assertFinite(v, "region param");
        }
        @Override public void fillOval(float cx, float cy, float rx, float ry, int argb) {
            fills++; ovals.add(new float[]{cx, cy, rx, ry}); assertFinite(cx, "oval cx"); assertFinite(cy, "oval cy"); assertFinite(rx, "oval rx"); assertFinite(ry, "oval ry");
        }
        @Override public void strokeQuad(float x0, float y0, float cx, float cy, float x1, float y1, float width, int argb) {
            strokes++;
            for (float v : new float[]{x0, y0, cx, cy, x1, y1, width}) assertFinite(v, "stroke param");
        }
        @Override public String toString() { return "ops=" + ops; }
    }

    private static void assertFinite(float v, String label) {
        assertTrue(label + " must be finite, was " + v, Float.isFinite(v));
    }

    private static void step(CharacterRigState rig, double seconds, double dt) {
        int n = (int) Math.ceil(seconds / dt);
        for (int i = 0; i < n; i++) rig.step(dt);
    }

    @Test public void renderDefaultProducesCanvasOpsWithFiniteCoordinates() {
        CharacterRigState rig = new CharacterRigState();
        step(rig, 0.5, 1 / 60.0);
        RecordingCanvas canvas = new RecordingCanvas();
        new EngawaCharacterRenderer().render(canvas, rig, 512f, 512f);
        assertTrue("base + iris + brows + mouth + ear + hair regions", canvas.drawRegions >= 5);
        assertTrue("mouth/eye ovals drawn", canvas.fills >= 2);
        assertTrue("strokes drawn", canvas.strokes >= 3);
        assertEquals("save/restore balanced", canvas.saves, canvas.restores);
        assertTrue(canvas.rotates >= 1);
        assertTrue(canvas.scales >= 2);
        assertTrue(canvas.ops.size() > 10);
    }

    @Test public void stageTransformIsAppliedToCanvasTransforms() {
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        CharacterRigState a = new CharacterRigState();
        step(a, 0.3, 1 / 60.0);
        RecordingCanvas c0 = new RecordingCanvas();
        renderer.render(c0, a, 512f, 512f);

        CharacterRigState b = new CharacterRigState();
        b.setStageTransform(12, -8, 1.1);
        step(b, 2.0, 1 / 60.0);
        assertEquals(12.0, b.stageX.value, 0.2);
        assertEquals(-8.0, b.stageY.value, 0.2);
        assertEquals(1.1, b.stageScale.value, 0.01);
        RecordingCanvas c1 = new RecordingCanvas();
        renderer.render(c1, b, 512f, 512f);
        assertTrue("stage translate recorded: " + c1.ops, c1.ops.stream().anyMatch(s -> {
            if (!s.startsWith("t:")) return false;
            String[] p = s.split(":");
            return Math.abs(Float.parseFloat(p[1]) - 12f) < 0.05f && Math.abs(Float.parseFloat(p[2]) + 8f) < 0.05f;
        }));
        assertTrue("stage scale recorded: " + c1.ops, c1.ops.stream().anyMatch(s -> {
            if (!s.startsWith("s:")) return false;
            String[] p = s.split(":");
            return Math.abs(Float.parseFloat(p[1]) - 1.1f) < 0.01f && Math.abs(Float.parseFloat(p[2]) - 1.1f) < 0.01f;
        }));
        assertTrue("extra transforms vs baseline", c1.translates > c0.translates && c1.scales > c0.scales);
        // width/height scale at 640x640 is 1.25
        RecordingCanvas c2 = new RecordingCanvas();
        renderer.render(c2, a, 640f, 640f);
        assertTrue(c2.ops.stream().anyMatch(s -> s.startsWith("s:1.25:1.25")));
    }

    @Test public void renderBlinkClosesEyesAndLipSyncDrawsOpenMouth() {
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        CharacterRigState open = new CharacterRigState();
        open.manualBlink = 0;
        step(open, 0.2, 1 / 60.0);
        RecordingCanvas openCanvas = new RecordingCanvas();
        renderer.render(openCanvas, open, 512f, 512f);
        long openIrisRegions = openCanvas.ops.stream().filter(s -> s.startsWith("b:curious:")).count();
        assertEquals("both eyes open render iris texture", 2, openIrisRegions);

        CharacterRigState closed = new CharacterRigState();
        closed.manualBlink = 1.0;
        step(closed, 0.2, 1 / 60.0);
        RecordingCanvas closedCanvas = new RecordingCanvas();
        renderer.render(closedCanvas, closed, 512f, 512f);
        long closedIrisRegions = closedCanvas.ops.stream().filter(s -> s.startsWith("b:curious:")).count();
        assertEquals("closed eyes skip iris texture", 0, closedIrisRegions);

        CharacterRigState talking = new CharacterRigState();
        talking.setTalkLevel(0.85);
        step(talking, 0.5, 1 / 60.0);
        RecordingCanvas talkCanvas = new RecordingCanvas();
        renderer.render(talkCanvas, talking, 512f, 512f);
        assertTrue(talking.mouthOpenEffective >= 8.0);
        // mouth fillOval is near y≈253 (eyes are around y≈223..227)
        float mouthRy = 0;
        for (float[] oval : talkCanvas.ovals) {
            if (oval[1] > 240 && oval[1] < 265) mouthRy = Math.max(mouthRy, oval[3]);
        }
        assertTrue("speaking mouth draws visible oval ry=" + mouthRy, mouthRy > 3.0);
        talking.setTalkLevel(0);
        step(talking, 2.0, 1 / 60.0);
        RecordingCanvas silentCanvas = new RecordingCanvas();
        renderer.render(silentCanvas, talking, 512f, 512f);
        float silentRy = 0;
        for (float[] oval : silentCanvas.ovals) if (oval[1] > 240 && oval[1] < 265) silentRy = Math.max(silentRy, oval[3]);
        assertTrue("mouth closes after speech: " + silentRy, silentRy < mouthRy);
    }

    @Test public void renderWorksForAll53ActionsWithLayersAndKeepsFiniteTransforms() {
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        int rendered = 0;
        for (String id : Action53Bridge.legacy53Ids()) {
            CharacterRigState rig = new CharacterRigState();
            rig.setEmotion("relaxed", 0.5);
            assertNotNull("action " + id, rig.triggerAction53(id, 1));
            step(rig, 0.25, 1 / 60.0);
            RecordingCanvas canvas = new RecordingCanvas();
            renderer.render(canvas, rig, 512f, 512f);
            assertTrue("draw calls for " + id, canvas.drawRegions >= 5);
            assertTrue("restore balanced for " + id, canvas.saves == canvas.restores);
            rendered++;
        }
        assertEquals(53, rendered);
    }

    @Test public void lowPowerAndSecondaryOverlaysStayWithinBounds() {
        CharacterRigState rig = new CharacterRigState();
        rig.setLowPower(true);
        rig.setEmotion("happy", 1.0);
        rig.triggerAction53("dance_excited", 4);
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        for (int i = 0; i < 120; i++) {
            rig.step(1 / 60.0);
            if (i % 15 == 0) {
                RecordingCanvas c = new RecordingCanvas();
                renderer.render(c, rig, 512f, 512f);
                assertTrue(c.ops.size() > 10);
                assertTrue(Double.isFinite(rig.hairSway.value) && Math.abs(rig.hairSway.value) <= 10.01);
                assertTrue(Double.isFinite(rig.ribbonSway.value) && Math.abs(rig.ribbonSway.value) <= 8.01);
            }
        }
    }
}
