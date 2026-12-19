package dev.engawa.anim;

/**
 * Android Canvas-portable renderer for Engawa Character Animation Engine.
 * Combines Stage 1 common `idle` base identity + Stage 3 original `curious` iris texture
 * with 8 independent continuous channels.
 */
public final class EngawaCharacterRenderer {
    private static final int INK = 0xFF300E20;
    private static final int BROW_INK = 0xFF482032;
    private static final int SCLERA = 0xFFFFF7EF;
    private static final int MOUTH_INNER = 0xFF842940;

    public void render(CanvasAdapter canvas, CharacterRigState rig, float width, float height) {
        double t = rig.time;
        double breath = Math.sin(t * 2.1);
        float scale = Math.min(width, height) / 512f;

        canvas.save();
        canvas.translate(width * 0.5f, height * 0.5f);
        canvas.scale(scale, scale);

        // Channel 8: Body transform anchored near lower torso (256, 460)
        float swayX = (float) (rig.bodySwayX.value + Math.sin(t * 0.9) * 1.8);
        float bobY = (float) (rig.bodyBobY.value + breath * 2.2);
        float tiltDeg = (float) (rig.bodyTilt.value + Math.sin(t * 0.7) * 0.6);

        canvas.translate(swayX, 204f + bobY);
        canvas.rotate(tiltDeg);
        canvas.scale(1f, (float) (1.0 + breath * 0.006));
        canvas.translate(-256f, -460f);

        // Stage 1 common base donor (`idle`)
        canvas.drawBitmapRegion("idle", 0, 0, 512, 512, 0, 0, 512, 512);

        // Extract continuous style channels
        double open = rig.styleSprings[0].value * (1.0 - rig.effectiveBlink());
        double slant = rig.styleSprings[1].value;
        double browAngle = rig.styleSprings[2].value + rig.browAngleOffset.value;
        double browLift = rig.styleSprings[3].value + rig.browLiftOffset.value;
        double pupilScale = rig.styleSprings[4].value;
        double gx = CharacterRigState.clamp(rig.styleSprings[5].value + rig.gazeOffsetX.value + rig.headTurnX.value * 0.22, -7.5, 7.5);
        double gy = CharacterRigState.clamp(rig.styleSprings[6].value + rig.gazeOffsetY.value + rig.headNodY.value * 0.18, -5.5, 5.5);
        double curve = rig.styleSprings[7].value;
        double mouthW = rig.styleSprings[8].value;
        double mouthGap = rig.styleSprings[9].value;
        double asym = rig.styleSprings[12].value;

        float faceShiftX = (float) (rig.headTurnX.value * 0.35);
        float faceShiftY = (float) (rig.headNodY.value * 0.30);

        // Eyes (Stage 3 original iris texture + independent blink & gaze)
        for (int d : new int[]{1, -1}) {
            float ex = (d == 1 ? 277f : 343f) + faceShiftX;
            float ey = (d == 1 ? 227f : 223f) + faceShiftY;
            double a = Math.max(0, open * (1.0 + d * asym * 0.018));
            canvas.save();
            canvas.translate(ex, ey);
            if (a > 0.03) {
                canvas.fillOval(0, 0, 17f, (float) (11.0 * a), SCLERA);
                float irW = (float) (24.0 * pupilScale);
                float irH = (float) (26.0 * pupilScale * Math.min(1.0, a * 1.15));
                canvas.drawBitmapRegion("curious", 330, 210, 27, 27,
                    (float) (gx - irW * 0.5), (float) (gy - irH * 0.5), irW, irH);
            }
            float top = (float) (-10.0 * a);
            float outer = (float) (-slant * Math.min(1.0, a * 2.0));
            float inner = (float) (slant * Math.min(1.0, a * 2.0));
            canvas.strokeQuad(-19f * d, outer + top * 0.6f, -5f * d, top * 1.45f, 18f * d, inner + top * 0.55f, 4.4f, INK);
            canvas.restore();
        }

        // Channel 5: Independent brows
        for (int d : new int[]{1, -1}) {
            float bx = (d == 1 ? 274f : 340f) + faceShiftX * 0.8f;
            float by = (float) (194.0 - browLift + d * asym + faceShiftY * 0.7);
            canvas.save();
            canvas.translate(bx, by);
            canvas.strokeQuad(-19f * d, (float) -browAngle, -5f * d, -7f, 16f * d, (float) browAngle, 2.0f, BROW_INK);
            canvas.restore();
        }

        // Channel 3: Independent lip-sync mouth preserving emotional curvature
        double speech = CharacterRigState.clamp(rig.talkOpen.value, 0, 1);
        float w = (float) (mouthW + (14.0 - mouthW) * speech * 0.72);
        float h = (float) (mouthGap + (14.0 - mouthGap) * speech);
        float mx = 313f + faceShiftX * 0.9f;
        float my = 253f + faceShiftY * 0.95f;
        if (h > 0.3f) {
            canvas.fillOval(mx, my, w * 0.85f, h * 0.55f, MOUTH_INNER);
        }
        canvas.strokeQuad(mx - w, my - (float) (curve * 0.3), mx, my + (float) (curve * 0.5 + h * 0.4), mx + w, my - (float) (curve * 0.3), 1.7f, INK);

        // Channel 6: Ear / side-ornament reactive articulation
        float earDeg = (float) (rig.earMood.value * 6.5 + Math.sin(t * 18.0) * rig.earTwitch * 4.5);
        for (int side : new int[]{-1, 1}) {
            float px = side == -1 ? 228f : 374f;
            float py = 178f;
            canvas.save();
            canvas.translate(px, py);
            canvas.rotate(side * earDeg);
            canvas.drawBitmapRegion("idle", px - 26, py - 20, 52, 40, -26, -20, 52, 40);
            canvas.restore();
        }

        // Channel 7: Hair secondary sway
        canvas.save();
        canvas.translate((float) (rig.hairSway.value * 0.32), (float) (rig.hairBounce.value * 0.25));
        canvas.drawBitmapRegion("idle", 249, 169, 122, 53, 249, 169, 122, 53);
        canvas.restore();

        canvas.restore();
    }
}
