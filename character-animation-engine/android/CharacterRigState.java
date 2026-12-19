package dev.engawa.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 8-channel continuous character rig state (Android Canvas portable, zero Android SDK dependency).
 * Channels: emotion, blink, mouth (lip-sync), gaze, brow, ear, hair, body/head.
 */
public final class CharacterRigState {
    public static final class Spring {
        public double value;
        public double velocity;
        public double target;
        private final double stiffness;
        private final double damping;

        public Spring(double initial, double stiffness, double damping) {
            this.value = initial;
            this.target = initial;
            this.stiffness = stiffness;
            this.damping = damping;
        }

        public double step(double dt) {
            double force = (target - value) * stiffness - velocity * damping;
            velocity += force * dt;
            value += velocity * dt;
            return value;
        }
    }

    // [aperture, lidAngle, browAngle, browLift, pupilScale, gazeX, gazeY,
    //  mouthCurve, mouthHalfW, mouthGap, flush, tear, asymmetry]
    public static final Map<String, double[]> STYLES;
    static {
        Map<String, double[]> m = new LinkedHashMap<>();
        m.put("idle",          new double[]{1.00,  0,   0,  0, 1.00,  0,  0,  3,  9,  0, 0.00, 0.00, 0});
        m.put("curious",       new double[]{1.38, -1,  -3,  7, 1.14,  3, -1,  0,  5,  8, 0.14, 0.00, 3});
        m.put("angry",         new double[]{0.90,  8,  11, -8, 0.97,  0,  0, -2, 21,  0, 0.38, 0.00, 0});
        m.put("confused",      new double[]{1.17, -3, -10,  1, 1.05, -3,  0, -2, 15,  0, 0.08, 0.00, 6});
        m.put("pout",          new double[]{0.78,  1,   5, -3, 1.07, -3,  1, -8, 10,  0, 0.58, 0.00, 1});
        m.put("smug",          new double[]{0.57,  2,   1,  2, 1.04,  3,  0,  7, 19,  0, 0.18, 0.00, 8});
        m.put("blink",         new double[]{0.00,  0,   0,  0, 1.00,  0,  0,  3,  9,  0, 0.00, 0.00, 0});
        m.put("blush",         new double[]{1.06,  0,  -2,  2, 1.05,  0,  0,  4, 11,  0, 1.00, 0.00, 0});
        m.put("cry",           new double[]{0.73, -5,  -8,  0, 1.15,  0,  2, -4, 19, 10, 0.90, 1.00, 0});
        m.put("excited",       new double[]{1.28,  0,  -2,  6, 1.20,  0, -1,  5, 17, 15, 0.84, 0.00, 0});
        m.put("focus",         new double[]{0.74,  5,   6, -6, 0.91,  0,  0, -2,  7,  0, 0.00, 0.00, 0});
        m.put("happy",         new double[]{0.00,  0,  -2,  4, 1.00,  0,  0,  5, 11,  0, 0.36, 0.00, 0});
        m.put("laugh",         new double[]{0.00,  0,  -1,  5, 1.00,  0,  0,  5, 12, 13, 0.50, 0.00, 0});
        m.put("laugh_big",     new double[]{0.00,  0,  -1,  6, 1.00,  0,  0,  7, 21, 16, 0.90, 0.00, 0});
        m.put("relaxed",       new double[]{0.00,  0,   0,  1, 1.00,  0,  0,  3,  9,  0, 0.27, 0.00, 0});
        m.put("sad",           new double[]{0.71, -4,  -8, -1, 1.00,  0,  3, -3, 11,  0, 0.18, 0.65, 0});
        m.put("serious",       new double[]{0.88,  2,   3, -3, 0.97,  0,  0, -3,  7,  0, 0.00, 0.00, 0});
        m.put("shy",           new double[]{1.01,  0,  -5,  1, 1.08, -3,  2,  3, 12,  0, 0.90, 0.00, 2});
        m.put("sleep",         new double[]{0.00,  0,  -1,  0, 1.00,  0,  0,  1,  8,  0, 0.05, 0.00, 0});
        m.put("sleepy",        new double[]{0.13, -2,  -3, -3, 1.00,  0,  3,  0,  5, 11, 0.15, 0.00, 0});
        m.put("surprise",      new double[]{1.45,  0,   0,  7, 1.00,  0,  0,  0,  5, 10, 0.08, 0.00, 0});
        m.put("surprise_mild", new double[]{1.24,  0,  -1,  5, 1.09,  0,  0,  0,  5,  8, 0.23, 0.00, 0});
        m.put("talk_large",    new double[]{1.00,  0,   0,  0, 1.00,  0,  0,  3, 14, 14, 0.00, 0.00, 0});
        m.put("talk_small",    new double[]{1.00,  0,   0,  0, 1.00,  0,  0,  2,  8,  8, 0.00, 0.00, 0});
        m.put("tear",          new double[]{1.05, -2,  -5,  1, 1.07,  0,  1, -3, 12,  0, 0.70, 0.86, 0});
        m.put("think",         new double[]{0.97,  0,   1,  3, 0.94,  3, -4, -1,  4,  0, 0.03, 0.00, 4});
        m.put("worry",         new double[]{1.10, -1,  -7,  0, 1.04,  0,  1, -3, 12,  0, 0.10, 0.00, 0});
        STYLES = Collections.unmodifiableMap(m);
    }

    public double time = 0;

    // 1. Emotion
    public String emotion = "idle";
    public double emotionPower = 1.0;
    public final Spring[] styleSprings = new Spring[13];

    // 2. Blink
    public boolean autoBlink = true;
    public double blinkTimer = 2.4;
    public double blinkProgress = 0;
    public double manualBlink = 0;

    // 3. Lip-sync (mouth)
    public final Spring talkOpen = new Spring(0, 140, 16);

    // 4. Gaze
    public final Spring gazeOffsetX = new Spring(0, 85, 13);
    public final Spring gazeOffsetY = new Spring(0, 85, 13);

    // 5. Brow
    public final Spring browLiftOffset = new Spring(0, 85, 13);
    public final Spring browAngleOffset = new Spring(0, 85, 13);

    // 6. Ear
    public final Spring earMood = new Spring(0, 90, 11);
    public double earTwitch = 0;

    // 7. Hair secondary physics
    public final Spring hairSway = new Spring(0, 42, 6.5);
    public final Spring hairBounce = new Spring(0, 55, 7.5);

    // 8. Body & Head
    public final Spring bodySwayX = new Spring(0, 45, 9);
    public final Spring bodyBobY = new Spring(0, 55, 10);
    public final Spring bodyTilt = new Spring(0, 50, 9);
    public final Spring headTurnX = new Spring(0, 65, 11);
    public final Spring headNodY = new Spring(0, 65, 11);

    public CharacterRigState() {
        double[] idle = STYLES.get("idle");
        for (int i = 0; i < 13; i++) {
            styleSprings[i] = new Spring(idle[i], 70, 13);
        }
    }

    public void setEmotion(String name, double power) {
        if (!STYLES.containsKey(name)) return;
        this.emotion = name;
        this.emotionPower = clamp(power, 0, 1);
    }

    public void step(double dt) {
        dt = clamp(dt, 0.001, 0.05);
        time += dt;

        double[] idle = STYLES.get("idle");
        double[] tgt = STYLES.getOrDefault(emotion, idle);
        for (int i = 0; i < 13; i++) {
            styleSprings[i].target = idle[i] + (tgt[i] - idle[i]) * emotionPower;
            styleSprings[i].step(dt);
        }

        if (autoBlink) {
            blinkTimer -= dt;
            if (blinkTimer <= 0) {
                blinkTimer = 2.6 + Math.sin(time * 1.7) * 0.9 + 0.9;
                blinkProgress = 1.0;
            }
        }
        if (blinkProgress > 0) {
            blinkProgress = Math.max(0, blinkProgress - dt * 6.8);
        }

        talkOpen.step(dt);
        gazeOffsetX.step(dt);
        gazeOffsetY.step(dt);
        browLiftOffset.step(dt);
        browAngleOffset.step(dt);
        earMood.step(dt);
        earTwitch = Math.max(0, earTwitch - dt * 3.2);

        double prevSway = bodySwayX.value;
        double prevBob = bodyBobY.value;
        bodySwayX.step(dt);
        bodyBobY.step(dt);
        bodyTilt.step(dt);
        headTurnX.step(dt);
        headNodY.step(dt);

        double breeze = Math.sin(time * 1.6) * 1.8 + Math.sin(time * 3.1) * 0.6;
        double velX = (bodySwayX.value - prevSway) / dt;
        double velY = (bodyBobY.value - prevBob) / dt;
        hairSway.target = clamp(-velX * 0.14 - bodyTilt.value * 0.35 + breeze, -10, 10);
        hairBounce.target = clamp(-velY * 0.12, -8, 8);
        hairSway.step(dt);
        hairBounce.step(dt);
    }

    public double effectiveBlink() {
        return Math.max(manualBlink, Math.sin(blinkProgress * Math.PI));
    }

    public static double clamp(double v, double lo, double hi) {
        return v < lo ? lo : Math.min(v, hi);
    }
}
