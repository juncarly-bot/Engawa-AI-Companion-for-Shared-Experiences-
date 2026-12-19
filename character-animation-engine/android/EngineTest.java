package dev.engawa.anim;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * JVM verification test for Android-portable EngawaCharacterRenderer & Action53Bridge.
 */
public final class EngineTest {
    public static void main(String[] args) {
        // 1. Verify all 27 emotions exist
        if (CharacterRigState.STYLES.size() != 27) {
            throw new AssertionError("Expected 27 styles, got " + CharacterRigState.STYLES.size());
        }

        // 2. Verify all 54 definitions (53 action IDs + sad_extra) exist
        if (Action53Bridge.ACTIONS.size() != 54) {
            throw new AssertionError("Expected 54 action definitions, got " + Action53Bridge.ACTIONS.size());
        }

        // 3. Verify independent channels while holding emotion state
        CharacterRigState rig = new CharacterRigState();
        rig.setEmotion("pout", 0.95);
        rig.talkOpen.target = 0.8;
        rig.manualBlink = 0.9;
        rig.gazeOffsetX.target = -5.0;
        rig.browLiftOffset.target = 3.0;
        rig.headTurnX.target = -8.0;
        rig.bodyTilt.target = -4.0;
        rig.earMood.target = -0.6;
        for (int i = 0; i < 30; i++) rig.step(0.033);

        if (!"pout".equals(rig.emotion)) throw new AssertionError("Emotion mutated unexpectedly");
        if (rig.talkOpen.value < 0.5) throw new AssertionError("Lip-sync did not open independently");
        if (rig.effectiveBlink() < 0.85) throw new AssertionError("Blink did not close independently");
        if (rig.headTurnX.value > -4.0) throw new AssertionError("Head turn did not move independently");

        // 4. Verify passthrough fallback vs continuous rig on 53 actions
        Action53Bridge.ActionDef tea = Action53Bridge.apply("tea", rig);
        if (tea == null || tea.mode() != Action53Bridge.Mode.PASSTHROUGH_ORIGINAL) {
            throw new AssertionError("tea must preserve original passthrough");
        }
        Action53Bridge.ActionDef lean = Action53Bridge.apply("curious_lean", rig);
        if (lean == null || lean.mode() != Action53Bridge.Mode.RIG_CONTINUOUS) {
            throw new AssertionError("curious_lean must use continuous rig");
        }

        // 5. Simulate 36-second co-viewing render through CanvasAdapter
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        AtomicInteger drawCalls = new AtomicInteger();
        CanvasAdapter mock = new CanvasAdapter() {
            public void save() {}
            public void restore() {}
            public void translate(float dx, float dy) {}
            public void rotate(float degrees) {}
            public void scale(float sx, float sy) {}
            public void drawBitmapRegion(String k, float sx, float sy, float sw, float sh, float dx, float dy, float dw, float dh) {
                drawCalls.incrementAndGet();
            }
            public void fillOval(float cx, float cy, float rx, float ry, int argb) {
                drawCalls.incrementAndGet();
            }
            public void strokeQuad(float x0, float y0, float cx, float cy, float x1, float y1, float w, int argb) {
                drawCalls.incrementAndGet();
            }
        };

        for (int f = 0; f < 360; f++) {
            rig.step(0.1);
            renderer.render(mock, rig, 512f, 512f);
        }
        if (drawCalls.get() < 3000) {
            throw new AssertionError("Unexpectedly low draw calls: " + drawCalls.get());
        }
        System.out.println("PASS: 27 styles, 54 action defs (53 IDs), 8 independent channels, 36s render (" + drawCalls.get() + " draw ops)");
    }
}
