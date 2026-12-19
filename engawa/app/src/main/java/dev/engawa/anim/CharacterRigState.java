package dev.engawa.anim;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Continuous character rig state (pure Java, Android Canvas portable). Phase 2 extension of the Phase 1
 * 8-channel rig: emotion dynamics, additive layered actions with priority, variation, afterglow, natural blink,
 * lip-sync protection, emergency interrupt/recovery, secondary hair/ribbon springs and stage placement.
 * Legacy fields ({@code emotion}, {@code emotionPower}, {@code styleSprings}, {@code talkOpen}, gaze/brow/ear/
 * body springs, {@code manualBlink}, {@code blinkProgress}) keep their Phase 1 semantics.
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
            if (!Double.isFinite(value) || !Double.isFinite(velocity)) { value = target; velocity = 0; }
            return value;
        }

        public void setValue(double v) { value = v; velocity = 0; target = v; }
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

    private static final double[][] STYLE_BOUNDS = new double[13][2];
    static {
        for (int i = 0; i < 13; i++) {
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            for (double[] v : STYLES.values()) { lo = Math.min(lo, v[i]); hi = Math.max(hi, v[i]); }
            double pad = Math.max(0.05, (hi - lo) * 0.12);
            STYLE_BOUNDS[i][0] = lo - pad;
            STYLE_BOUNDS[i][1] = hi + pad;
        }
    }

    private static final int O_SWAY = 0, O_BOB = 1, O_TILT = 2, O_TURN = 3, O_NOD = 4, O_EAR = 5,
            O_GAZE_X = 6, O_GAZE_Y = 7, O_BROW_LIFT = 8, O_BROW_ANGLE = 9;
    private static final int[] OFFSET_INDEX = {O_SWAY, O_BOB, O_TILT, O_TURN, O_NOD, O_EAR, O_GAZE_X, O_GAZE_Y, O_BROW_LIFT, O_BROW_ANGLE};

    public double time = 0;
    public boolean paused = false;
    public boolean stopped = false;
    public boolean lowPower = false;

    // 1. Emotion: manual steady target + Phase C temporal dynamics
    public String emotion = "idle";
    public double emotionPower = 1.0;
    public boolean manualEmotion = true;
    public EmotionDynamics dynamics = new EmotionDynamics();
    public final Spring[] styleSprings = new Spring[13];
    public final double[] styleTargetVector = new double[13];
    private EmotionDynamics.Output lastEmotionOut;

    // 2. Blink
    public boolean autoBlink = true;
    public double blinkTimer = 2.4;
    public double blinkProgress = 0;
    public double manualBlink = 0;
    public String blinkMode = "auto";
    public long blinkSeed = 0x51ed270bL;
    private long blinkRngState;
    public int blinkCount = 0;
    public double doubleBlinkPending = 0;
    public double blinkIntervalLast = 0;
    public double blinkFreeze = 0;
    public double blinkDuration = 0.15;
    private double effectiveBlinkValue = 0;

    // 3. Lip-sync
    public double talkLevel = 0;
    public final Spring talkOpen = new Spring(0, 140, 16);
    public boolean talkAuto = false;
    public boolean talkManaged = false;
    public boolean speaking = false;
    public boolean lipsyncProtected = false;
    public double mouthOpenEffective = 0;
    public double mouthWidthEffective = 9;

    // 4. Gaze (faster spring than head -> gaze leads head)
    public final Spring gazeOffsetX = new Spring(0, 110, 12);
    public final Spring gazeOffsetY = new Spring(0, 110, 12);
    public double saccadeTimer = 1.8;
    public double saccadeX = 0;
    public double saccadeY = 0;

    // 5. Brow
    public final Spring browLiftOffset = new Spring(0, 85, 13);
    public final Spring browAngleOffset = new Spring(0, 85, 13);

    // 6. Ear / ornament
    public final Spring earMood = new Spring(0, 90, 11);
    public double earTwitch = 0;

    // 7. Hair + ribbon / costume secondary motion
    public final Spring hairSway = new Spring(0, 42, 6.5);
    public final Spring hairBounce = new Spring(0, 55, 7.5);
    public final Spring ribbonSway = new Spring(0, 36, 6.0);
    public final Spring ribbonBounce = new Spring(0, 44, 6.5);

    // 8. Body / head / stage
    public final Spring bodySwayX = new Spring(0, 45, 9);
    public final Spring bodyBobY = new Spring(0, 55, 10);
    public final Spring bodyTilt = new Spring(0, 50, 9);
    public final Spring headTurnX = new Spring(0, 65, 11);
    public final Spring headNodY = new Spring(0, 65, 11);
    public final Spring stageX = new Spring(0, 45, 10);
    public final Spring stageY = new Spring(0, 45, 10);
    public final Spring stageScale = new Spring(1, 50, 11);

    // Layer bookkeeping (preserve direct .target assignment API)
    private final double[] baseTarget = new double[10];
    private final double[] lastComposed = new double[10];
    private boolean hasComposed = false;

    // Layered action / routine / emergency state
    public String activeAction = "idle_alive";
    public String activeActionMode = "rig";
    public int actionVariationCounter = 0;
    public MotionHash.VariationParams lastVariation;
    public double reactionScale = 1.0;
    public double afterglow = 0;
    public String actionPhase = "baseline";
    public int routineVariationCounter = 0;
    public String humorPhase = "none";
    public boolean emergencyActive = false;
    public double recovery = 0;
    public String lastEmergencyStyle = "";

    private static final class ActionState {
        String actionId; Action53Bridge.ActionDef def; int variation;
        MotionHash.VariationParams params; MotionHash.ActionProfile profile;
        double start, amplitude;
    }
    private static final class RoutineState {
        HumorRoutines.Routine routine; String routineId; double start, amplitude, timeScale, total, offsetBias; int variation;
    }
    private static final class EmergencyState {
        String style; double power, start, attack, hold, release, recovery, total;
    }
    private static final class RoutineEval {
        double[] offsets; double influence; double[] styleVec; String phase;
    }
    private static final class EmergencyEval {
        double[] offsets; double styleWeight, power; String style, phase;
    }
    private ActionState actionState;
    private RoutineState routineState;
    private EmergencyState emergencyState;

    public CharacterRigState() {
        for (int i = 0; i < 13; i++) {
            styleSprings[i] = new Spring(STYLES.get("idle")[i], 70, 13);
            styleTargetVector[i] = STYLES.get("idle")[i];
        }
        blinkRngState = blinkSeed;
    }

    public CharacterRigState(long blinkSeed) {
        this();
        this.blinkSeed = blinkSeed;
        this.blinkRngState = blinkSeed;
    }

    // ----- control API -------------------------------------------------------------------------
    public void setPaused(boolean paused) { this.paused = paused; }
    public void setLowPower(boolean low) { this.lowPower = low; }

    public void stop() {
        stopped = true;
        actionState = null; routineState = null; emergencyState = null;
        emergencyActive = false; afterglow = 0; talkLevel = 0; speaking = false;
        humorPhase = "none"; actionPhase = "baseline";
        dynamics.clear();
    }

    public void resetAll() {
        stopped = false; paused = false; lowPower = false; time = 0;
        manualEmotion = true; emotion = "idle"; emotionPower = 1.0;
        dynamics = new EmotionDynamics();
        for (int i = 0; i < 13; i++) styleSprings[i].setValue(STYLES.get("idle")[i]);
        System.arraycopy(STYLES.get("idle"), 0, styleTargetVector, 0, 13);
        actionState = null; routineState = null; emergencyState = null;
        activeAction = "idle_alive"; activeActionMode = "rig"; actionPhase = "baseline";
        humorPhase = "none"; emergencyActive = false; recovery = 0; afterglow = 0;
        reactionScale = 1.0; lastVariation = null; lastEmergencyStyle = "";
        talkLevel = 0; talkAuto = false; talkManaged = false; speaking = false; lipsyncProtected = false;
        talkOpen.setValue(0); mouthOpenEffective = 0; mouthWidthEffective = 9;
        manualBlink = 0; blinkProgress = 0; blinkTimer = 2.4; blinkFreeze = 0;
        doubleBlinkPending = 0; blinkIntervalLast = 0; blinkDuration = 0.15; blinkCount = 0;
        blinkRngState = blinkSeed;
        gazeOffsetX.setValue(0); gazeOffsetY.setValue(0);
        browLiftOffset.setValue(0); browAngleOffset.setValue(0);
        earMood.setValue(0); earTwitch = 0;
        hairSway.setValue(0); hairBounce.setValue(0); ribbonSway.setValue(0); ribbonBounce.setValue(0);
        bodySwayX.setValue(0); bodyBobY.setValue(0); bodyTilt.setValue(0); headTurnX.setValue(0); headNodY.setValue(0);
        stageX.setValue(0); stageY.setValue(0); stageScale.setValue(1);
        for (int i = 0; i < 10; i++) { baseTarget[i] = 0; lastComposed[i] = 0; }
        hasComposed = false;
        lastEmotionOut = null;
        effectiveBlinkValue = 0;
    }

    /** Manual steady emotion; clears dynamic episode. Keeps Phase 1 API semantics. */
    public void setEmotion(String name, double power) {
        if (name == null || !STYLES.containsKey(name)) return;
        dynamics.clear();
        manualEmotion = true;
        emotion = name;
        emotionPower = clamp(power, 0, 1.5);
        dynamics.noteManualEmotion(name, emotionPower);
    }

    public EmotionDynamics.Spec triggerEmotion(String specId) { return triggerEmotion(specId, 1.0, 1.0); }

    public EmotionDynamics.Spec triggerEmotion(String specId, double intensityScale, double durationScale) {
        EmotionDynamics.Spec spec = dynamics.trigger(specId, time, intensityScale, durationScale);
        if (spec == null) return null;
        manualEmotion = false;
        emotion = spec.style();
        return spec;
    }

    public EmotionDynamics.Spec triggerEmotionFromOcc(double intensity, double valence, double arousal,
                                                      double expectationGap, boolean payoff, boolean hit,
                                                      boolean miss, boolean correction) {
        EmotionDynamics.Spec spec = dynamics.triggerFromOcc(intensity, valence, arousal, expectationGap,
                payoff, hit, miss, correction, time);
        if (spec != null) { manualEmotion = false; emotion = spec.style(); }
        return spec;
    }

    public Action53Bridge.ActionDef triggerAction53(String actionId) {
        return triggerAction53(actionId, null, true);
    }

    public Action53Bridge.ActionDef triggerAction53(String actionId, Integer variation) {
        return triggerAction53(actionId, variation, true);
    }

    public Action53Bridge.ActionDef triggerAction53(String actionId, Integer variation, boolean withEmotion) {
        Action53Bridge.ActionDef def = Action53Bridge.ACTIONS.get(actionId);
        if (def == null) return null;
        int v = variation == null ? ++actionVariationCounter : variation;
        MotionHash.VariationParams params = MotionHash.variationParams(def.id(), v);
        MotionHash.ActionProfile profile = MotionHash.actionProfile(def.id(), def, params);
        double rScale = dynamics.reactionScale(def.id(), def.emotion());
        reactionScale = rScale;
        lastVariation = params;
        activeAction = def.id();
        activeActionMode = def.mode() == Action53Bridge.Mode.RIG_CONTINUOUS ? "rig" : "passthrough_fallback";
        actionState = new ActionState();
        actionState.actionId = def.id();
        actionState.def = def;
        actionState.variation = v;
        actionState.params = params;
        actionState.profile = profile;
        actionState.start = time;
        actionState.amplitude = def.power() * params.amplitude() * rScale;
        actionPhase = "onset";
        if (withEmotion && !dynamics.isActive() && routineState == null && !emergencyActive) {
            setEmotion(def.emotion(), clamp(def.power() * rScale, 0, 1.5));
        }
        return def;
    }

    public HumorRoutines.Routine playHumorRoutine(String routineId) { return playHumorRoutine(routineId, 1.0, null); }

    public HumorRoutines.Routine playHumorRoutine(String routineId, double amplitude) {
        return playHumorRoutine(routineId, amplitude, null);
    }

    public HumorRoutines.Routine playHumorRoutine(String routineId, double amplitude, Integer variation) {
        HumorRoutines.Routine routine = HumorRoutines.routine(routineId);
        if (routine == null) return null;
        int v = variation == null ? ++routineVariationCounter : variation;
        double amp = clamp(finite(amplitude, 1.0), 0.3, 1.3);
        double timeScale = 0.94 + 0.12 * MotionHash.hashUnit(routineId + ":" + v + ":time", 0x7711aaL);
        RoutineState rs = new RoutineState();
        rs.routine = routine;
        rs.routineId = routineId;
        rs.start = time;
        rs.amplitude = amp;
        rs.variation = v;
        rs.timeScale = timeScale;
        rs.total = routine.total() * timeScale;
        rs.offsetBias = (MotionHash.hashUnit(routineId + ":" + v + ":side", 0x7711bbL) * 2 - 1) * 0.12;
        routineState = rs;
        actionState = null; // routine gesture has priority over lower posture actions
        actionPhase = "baseline";
        afterglow = 0;
        return routine;
    }

    public EmergencyStateView triggerEmergency(String style, double power, double durationSec, double recoverySec) {
        String s = style != null && STYLES.containsKey(style) ? style : "surprise";
        double dur = clamp(finite(durationSec, 1.0), 0.25, 4.0);
        double rec = clamp(finite(recoverySec, 0.9), 0.2, 3.0);
        EmergencyState es = new EmergencyState();
        es.style = s;
        es.power = clamp(finite(power, 1.0), 0.2, 1.5);
        es.start = time;
        es.attack = 0.055;
        es.hold = Math.max(0.05, dur - es.attack);
        es.release = 0.28;
        es.recovery = rec;
        es.total = dur + es.release + rec;
        emergencyState = es;
        emergencyActive = true;
        recovery = 0;
        routineState = null;
        humorPhase = "none";
        actionState = null;
        actionPhase = "baseline";
        afterglow = 0;
        lastEmergencyStyle = s;
        blinkFreeze = Math.max(blinkFreeze, 0.28);
        return new EmergencyStateView(s, es.power, es.total);
    }

    public record EmergencyStateView(String style, double power, double total) {}

    public void setLookTarget(double gazeX, double gazeY, double turn, double nod) {
        gazeOffsetX.target = clamp(finite(gazeX, 0), -8, 8);
        gazeOffsetY.target = clamp(finite(gazeY, 0), -8, 8);
        headTurnX.target = clamp(finite(turn, 0), -14, 14);
        headNodY.target = clamp(finite(nod, 0), -14, 14);
    }

    public void setLookTarget(double gazeX, double gazeY) { setLookTarget(gazeX, gazeY, 0, 0); }

    public void setStageTransform(double x, double y, double scale) {
        stageX.target = clamp(finite(x, 0), -64, 64);
        stageY.target = clamp(finite(y, 0), -64, 64);
        stageScale.target = clamp(finite(scale, 1.0), 0.8, 1.25);
    }

    public void setTalkLevel(double level) {
        talkAuto = false;
        talkManaged = true;
        talkLevel = clamp(finite(level, 0), 0, 1);
        speaking = talkLevel > 0.015;
    }

    public void setSpeechLevel(double level) { setTalkLevel(level); }

    public void blinkNow() { blinkProgress = 1.0; blinkCount++; }

    // ----- getters used by adapter/tests/renderer ---------------------------------------------
    public double effectiveBlink() {
        if (lastEmotionOut == null && effectiveBlinkValue == 0) {
            return Math.max(clamp(manualBlink, 0, 1), Math.sin(blinkProgress * Math.PI));
        }
        return Math.max(clamp(manualBlink, 0, 1), Math.sin(blinkProgress * Math.PI));
    }
    public String currentRoutineId() { return routineState == null ? "" : routineState.routineId; }
    public String emotionPhase() { return manualEmotion || lastEmotionOut == null ? "baseline" : lastEmotionOut.phase(); }
    public double emotionWeight() { return manualEmotion || lastEmotionOut == null ? 0 : lastEmotionOut.weight(); }
    public boolean lipsyncProtected() { return lipsyncProtected; }
    public double mouthOpenEffective() { return mouthOpenEffective; }
    public double mouthWidthEffective() { return mouthWidthEffective; }
    public double afterglowValue() { return afterglow; }
    public double recoveryValue() { return recovery; }
    public String actionPhase() { return actionPhase; }
    public String humorPhase() { return humorPhase; }
    public boolean emergencyActive() { return emergencyActive; }

    // ----- update ------------------------------------------------------------------------------
    public void step(double dtRaw) {
        if (paused || stopped) return;
        double dt = clamp(finite(dtRaw, 0.016), 0.001, 0.05);
        time += dt;

        if (talkAuto) {
            double env = Math.max(0, Math.sin(time * 14.0) * 0.5 + Math.sin(time * 8.2) * 0.5);
            talkLevel = 0.2 + 0.8 * env;
            speaking = talkLevel > 0.015;
        }

        dynamics.step(dt);
        EmotionDynamics.Output out;
        if (!manualEmotion) {
            out = dynamics.evaluate(time);
            if (out.active()) {
                emotion = out.style();
                emotionPower = clamp(out.effectivePower(), 0, 1.5);
            } else {
                manualEmotion = true;
                emotion = "idle";
                emotionPower = 1.0;
                out = baselineOutput();
            }
        } else {
            if (!STYLES.containsKey(emotion)) { emotion = "idle"; emotionPower = 1.0; }
            out = baselineOutput();
        }
        lastEmotionOut = out;

        EmergencyEval em = emergencyLayer(time);
        RoutineEval routine = routineLayer(time);
        double[] action = actionLayer(time);
        boolean emergencyNow = em != null && !"recovery".equals(em.phase);
        boolean routineActive = routine != null;

        // Style target vector
        double[] idle = STYLES.get("idle");
        double[] targetStyle = STYLES.getOrDefault(emotion, idle);
        double power = clamp(emotionPower, 0, 1.5);
        double[] emotionVec = new double[13];
        for (int i = 0; i < 13; i++) emotionVec[i] = idle[i] + (targetStyle[i] - idle[i]) * power;
        double[] finalVec = emotionVec.clone();
        if (routine != null && routine.styleVec != null) {
            double w = clamp(routine.influence, 0, 1);
            for (int i = 0; i < 13; i++) finalVec[i] = lerp(emotionVec[i], routine.styleVec[i], w);
        }
        if (em != null && em.styleWeight > 0.001) {
            double[] estyle = STYLES.getOrDefault(em.style, STYLES.get("idle"));
            double[] evec = new double[13];
            for (int i = 0; i < 13; i++) evec[i] = idle[i] + (estyle[i] - idle[i]) * clamp(em.power, 0, 1.5);
            double w = clamp(em.styleWeight, 0, 1);
            for (int i = 0; i < 13; i++) finalVec[i] = lerp(finalVec[i], evec[i], w);
        }
        for (int i = 0; i < 13; i++) {
            finalVec[i] = clamp(finite(finalVec[i], idle[i]), STYLE_BOUNDS[i][0], STYLE_BOUNDS[i][1]);
            styleTargetVector[i] = finalVec[i];
            styleSprings[i].target = finalVec[i];
            styleSprings[i].step(dt);
        }

        // Compose offsets by priority: emergency > routine > action; emotion posture accent added at lowest
        double[] combined = new double[10];
        if (em != null && emergencyNow) {
            System.arraycopy(em.offsets, 0, combined, 0, 10);
        } else {
            if (routine != null) for (int i = 0; i < 10; i++) combined[i] += finite(routine.offsets[i], 0);
            if (action != null && !routineActive) for (int i = 0; i < 10; i++) combined[i] += finite(action[i], 0);
            if (!manualEmotion && out.active() && out.spec() != null && out.spec().posture() != null) {
                EmotionDynamics.Posture post = out.spec().posture();
                double weight = out.intensity();
                combined[O_SWAY] += post.sway() * weight;
                combined[O_BOB] += post.bob() * weight;
                combined[O_TILT] += post.tilt() * weight;
                combined[O_TURN] += post.turn() * weight;
                combined[O_NOD] += post.nod() * weight;
                combined[O_EAR] += post.ear() * weight;
                combined[O_GAZE_X] += post.gazeX() * weight;
                combined[O_GAZE_Y] += post.gazeY() * weight;
                combined[O_BROW_LIFT] += post.browLift() * weight;
                combined[O_BROW_ANGLE] += post.browAngle() * weight;
            }
        }
        applyLayer(bodySwayX, O_SWAY, combined[O_SWAY], -18, 18);
        applyLayer(bodyBobY, O_BOB, combined[O_BOB], -20, 20);
        applyLayer(bodyTilt, O_TILT, combined[O_TILT], -14, 14);
        applyLayer(headTurnX, O_TURN, combined[O_TURN], -14, 14);
        applyLayer(headNodY, O_NOD, combined[O_NOD], -14, 14);
        applyLayer(earMood, O_EAR, combined[O_EAR], -1.5, 1.5);
        applyLayer(gazeOffsetX, O_GAZE_X, combined[O_GAZE_X], -9, 9);
        applyLayer(gazeOffsetY, O_GAZE_Y, combined[O_GAZE_Y], -9, 9);
        applyLayer(browLiftOffset, O_BROW_LIFT, combined[O_BROW_LIFT], -8, 8);
        applyLayer(browAngleOffset, O_BROW_ANGLE, combined[O_BROW_ANGLE], -12, 12);

        // Micro saccades
        saccadeTimer -= dt;
        if (saccadeTimer <= 0) {
            saccadeTimer = 1.6 + Math.abs(Math.sin(time * 2.3)) * 1.8;
            double lowFactor = lowPower ? 0.55 : 1.0;
            saccadeX = Math.sin(time * 5.1) * 1.3 * lowFactor;
            saccadeY = Math.cos(time * 3.7) * 0.8 * lowFactor;
        }

        // Lip-sync (external .target assignment remains valid unless setTalkLevel/talkAuto is used)
        if (talkManaged) talkOpen.target = clamp(talkLevel, 0, 1);
        talkOpen.step(dt);
        speaking = talkLevel > 0.015 || talkOpen.value > 0.03;
        gazeOffsetX.step(dt); gazeOffsetY.step(dt);
        browLiftOffset.step(dt); browAngleOffset.step(dt);
        earMood.step(dt);
        earTwitch = Math.max(0, earTwitch - dt * 3.2);

        double prevSway = bodySwayX.value, prevBob = bodyBobY.value, prevTilt = bodyTilt.value, prevTurn = headTurnX.value;
        bodySwayX.step(dt); bodyBobY.step(dt); bodyTilt.step(dt);
        headTurnX.step(dt); headNodY.step(dt);

        // Hair / ribbon secondary motion
        double sec = lowPower ? 0.55 : 1.0;
        double breeze = Math.sin(time * 1.6) * 1.8 + Math.sin(time * 3.1) * 0.6;
        double velX = (bodySwayX.value - prevSway) / dt;
        double velY = (bodyBobY.value - prevBob) / dt;
        double velTilt = (bodyTilt.value - prevTilt) / dt;
        double velTurn = (headTurnX.value - prevTurn) / dt;
        hairSway.target = clamp((-velX * 0.14 - bodyTilt.value * 0.35 + breeze) * sec, -10, 10);
        hairBounce.target = clamp((-velY * 0.12 - headNodY.value * 0.10) * sec, -8, 8);
        ribbonSway.target = clamp((-velTurn * 0.55 - headTurnX.value * 0.12 + hairSway.value * 0.35 + breeze * 0.5) * sec, -8, 8);
        ribbonBounce.target = clamp((-velTilt * 0.35 - velY * 0.08 + hairBounce.value * 0.30) * sec, -7, 7);
        hairSway.step(dt); hairBounce.step(dt);
        ribbonSway.step(dt); ribbonBounce.step(dt);

        stageX.step(dt); stageY.step(dt); stageScale.step(dt);

        effectiveBlinkValue = stepBlink(dt);

        // Lip-sync protection: while speaking, the mouth opening never closes from expression changes
        double styleGap = styleSprings[9].value;
        double styleWidth = styleSprings[8].value;
        double speech = clamp(talkOpen.value, 0, 1);
        double rawH = lerp(styleGap, 14, speech);
        double rawW = lerp(styleWidth, 14, speech * 0.72);
        mouthOpenEffective = Math.max(rawH, speech * 9.5);
        mouthWidthEffective = Math.max(2, rawW);
        lipsyncProtected = speaking && speech > 0.02;
    }

    private static EmotionDynamics.Output baselineOutput() {
        return new EmotionDynamics.Output(false, true, "baseline", "", "idle", 0, 0, 0, 0, 0, 0, 0, 0, 0, null, 0);
    }

    private void applyLayer(Spring spring, int idx, double offset, double lo, double hi) {
        if (!hasComposed) {
            for (int i = 0; i < 10; i++) { baseTarget[i] = 0; lastComposed[i] = 0; }
            baseTarget[O_SWAY] = bodySwayX.target; baseTarget[O_BOB] = bodyBobY.target;
            baseTarget[O_TILT] = bodyTilt.target; baseTarget[O_TURN] = headTurnX.target;
            baseTarget[O_NOD] = headNodY.target; baseTarget[O_EAR] = earMood.target;
            baseTarget[O_GAZE_X] = gazeOffsetX.target; baseTarget[O_GAZE_Y] = gazeOffsetY.target;
            baseTarget[O_BROW_LIFT] = browLiftOffset.target; baseTarget[O_BROW_ANGLE] = browAngleOffset.target;
            hasComposed = true;
        }
        if (spring.target != lastComposed[idx]) baseTarget[idx] = spring.target;
        double off = finite(offset, 0);
        spring.target = clamp(baseTarget[idx] + off, lo, hi);
        lastComposed[idx] = spring.target;
    }

    private double[] actionLayer(double now) {
        ActionState st = actionState;
        if (st == null) return null;
        double t = now - st.start;
        if (t >= st.profile.total() + st.profile.afterglowSec()) {
            actionState = null; actionPhase = "baseline"; afterglow = 0; return null;
        }
        if (t >= st.profile.total()) {
            double ag = 1 - (t - st.profile.total()) / st.profile.afterglowSec();
            afterglow = clamp(ag * Math.abs(ag), 0, 1);
            actionPhase = "afterglow";
            return null;
        }
        double env; String phase;
        if (t < st.profile.attack()) { phase = "onset"; env = smoothstep(t / st.profile.attack()); }
        else if (t < st.profile.attack() + st.profile.hold()) { phase = "hold"; env = 1.0; }
        else { phase = "release"; env = 1 - smoothstep((t - st.profile.attack() - st.profile.hold()) / st.profile.release()); }
        actionPhase = phase; afterglow = 0;
        Action53Bridge.ActionDef def = st.def;
        double amp = st.amplitude * env;
        MotionHash.VariationParams v = st.params;
        double[] o = new double[10];
        o[O_SWAY] = (def.sway() + 0.8 * v.sideBias()) * amp;
        o[O_BOB] = def.bob() * amp;
        o[O_TILT] = (def.tilt() + 0.7 * v.tiltBias()) * amp;
        o[O_TURN] = (def.turn() + 0.9 * v.sideBias()) * amp;
        o[O_NOD] = def.nod() * amp;
        o[O_EAR] = (def.ear() + 0.08 * v.tiltBias()) * amp;
        return o;
    }

    private RoutineEval routineLayer(double now) {
        RoutineState rs = routineState;
        if (rs == null) { humorPhase = "none"; return null; }
        double t = now - rs.start;
        if (t >= rs.total) { routineState = null; humorPhase = "none"; return null; }
        double ms = t / rs.timeScale;
        humorPhase = ms < rs.routine.pre() ? "pre" : ms < rs.routine.pre() + rs.routine.during() ? "during" : "post";
        double amp = rs.amplitude;
        RoutineEval out = new RoutineEval();
        out.offsets = new double[10];
        out.offsets[O_SWAY] = rs.offsetBias;
        double totalW = 0;
        double[] acc = new double[13];
        for (HumorRoutines.Step step : rs.routine.steps()) {
            if (ms < step.t0() || ms >= step.t1()) continue;
            double fade = Math.min(0.10, (step.t1() - step.t0()) * 0.28);
            double pin = smoothstep((ms - step.t0()) / fade);
            double pout = smoothstep((step.t1() - ms) / fade);
            double pulse = Math.min(pin, pout) * step.amplitude();
            if (step.style() != null) {
                double w = pulse * step.stylePower() * amp;
                double[] sv = STYLES.getOrDefault(step.style(), STYLES.get("idle"));
                totalW += w;
                for (int i = 0; i < 13; i++) acc[i] += sv[i] * w;
            }
            double mul = pulse * amp;
            out.offsets[O_SWAY] += step.sway() * mul;
            out.offsets[O_BOB] += step.bob() * mul;
            out.offsets[O_TILT] += step.tilt() * mul;
            out.offsets[O_TURN] += step.turn() * mul;
            out.offsets[O_NOD] += step.nod() * mul;
            out.offsets[O_EAR] += step.ear() * mul;
            out.offsets[O_GAZE_X] += step.gazeX() * mul;
            out.offsets[O_GAZE_Y] += step.gazeY() * mul;
            out.offsets[O_BROW_LIFT] += step.browLift() * mul;
            out.offsets[O_BROW_ANGLE] += step.browAngle() * mul;
        }
        if (totalW > 0) {
            out.influence = clamp(totalW, 0, 0.95);
            out.styleVec = new double[13];
            for (int i = 0; i < 13; i++) out.styleVec[i] = acc[i] / totalW;
        }
        out.phase = humorPhase;
        return out;
    }

    private EmergencyEval emergencyLayer(double now) {
        EmergencyState es = emergencyState;
        if (es == null) { emergencyActive = false; return null; }
        double t = now - es.start;
        if (t >= es.total) { emergencyState = null; emergencyActive = false; recovery = 0; return null; }
        double attackEnd = es.attack, holdEnd = es.attack + es.hold, relEnd = holdEnd + es.release;
        double env, styleWeight; String phase;
        if (t < attackEnd) { phase = "emergency_onset"; env = easeOutCubic(t / es.attack); styleWeight = env; }
        else if (t < holdEnd) { phase = "emergency_hold"; env = 1.0; styleWeight = 1.0; }
        else if (t < relEnd) {
            phase = "emergency_release"; double u = (t - holdEnd) / es.release;
            env = 1 - smoothstep(u); styleWeight = env;
        } else {
            phase = "recovery"; double u = (t - relEnd) / es.recovery;
            env = 0; styleWeight = 0; recovery = 1 - smoothstep(u);
        }
        emergencyActive = t < relEnd;
        if (t < relEnd) recovery = 0;
        double p = Math.max(0, env * es.power);
        double[] o = new double[10];
        if ("sad".equals(es.style) || "worry".equals(es.style)) {
            o[O_BOB] = 2.5 * p; o[O_TILT] = -1.2 * p; o[O_TURN] = -0.6 * p; o[O_NOD] = 2.0 * p;
            o[O_EAR] = -0.5 * p; o[O_GAZE_Y] = 1.2 * p; o[O_BROW_LIFT] = -0.8 * p; o[O_BROW_ANGLE] = -1.1 * p;
        } else if ("angry".equals(es.style)) {
            o[O_SWAY] = -0.8 * p; o[O_BOB] = -1.0 * p; o[O_TILT] = 1.0 * p; o[O_NOD] = -0.8 * p;
            o[O_EAR] = -0.3 * p; o[O_BROW_LIFT] = -0.8 * p; o[O_BROW_ANGLE] = 1.5 * p;
        } else {
            o[O_BOB] = -4.0 * p; o[O_TILT] = 0.8 * p; o[O_TURN] = -0.8 * p; o[O_NOD] = -1.0 * p;
            o[O_EAR] = 0.8 * p; o[O_GAZE_Y] = -1.0 * p; o[O_BROW_LIFT] = 1.4 * p; o[O_BROW_ANGLE] = 0.2 * p;
        }
        EmergencyEval ev = new EmergencyEval();
        ev.offsets = o; ev.styleWeight = styleWeight; ev.power = es.power; ev.style = es.style; ev.phase = phase;
        return ev;
    }

    private double stepBlink(double dt) {
        if (blinkFreeze > 0) blinkFreeze = Math.max(0, blinkFreeze - dt);
        if (autoBlink && !stopped && !paused) {
            if (doubleBlinkPending > 0) {
                doubleBlinkPending -= dt;
                if (doubleBlinkPending <= 0) {
                    doubleBlinkPending = 0;
                    blinkProgress = 1.0; blinkCount++; blinkDuration = 0.14;
                }
            } else if (!("sleep".equals(emotion) && manualEmotion)) {
                blinkTimer -= dt;
                if (blinkTimer <= 0 && blinkFreeze <= 0) {
                    blinkIntervalLast = nextBlinkInterval();
                    blinkTimer = blinkIntervalLast;
                    blinkProgress = 1.0; blinkCount++;
                    blinkDuration = 0.13 + 0.05 * MotionHash.hashUnit("blink:" + blinkCount, blinkSeed);
                    if ("auto".equals(blinkMode) && MotionHash.hashUnit("dbl:" + blinkCount, blinkSeed ^ 0x9e37L) < 0.13) {
                        doubleBlinkPending = blinkDuration + 0.11;
                    }
                }
            }
        }
        if (blinkProgress > 0) blinkProgress = Math.max(0, blinkProgress - dt / Math.max(0.06, blinkDuration));
        double manual = clamp(finite(manualBlink, 0), 0, 1);
        return Math.max(manual, Math.sin(blinkProgress * Math.PI));
    }

    private double nextBlinkInterval() {
        blinkRngState = (blinkRngState * 1664525L + 1013904223L) & 0xffffffffL;
        double u = (blinkRngState & 0xffffffffL) / 4294967296.0;
        double factor = 1.0;
        if ("focus".equals(emotion) || "serious".equals(emotion) || "think".equals(emotion)) factor = 1.18;
        else if ("sleepy".equals(emotion) || "relaxed".equals(emotion) || "tear".equals(emotion)) factor = 0.86;
        if (emergencyActive) factor *= 1.25;
        if (lowPower) factor *= 1.05;
        return clamp((2.5 + u * 2.6) * factor, 1.9, 6.4);
    }

    // ----- math helpers ------------------------------------------------------------------------
    public static double clamp(double v, double lo, double hi) { return v < lo ? lo : Math.min(v, hi); }
    private static double lerp(double a, double b, double t) { return a + (b - a) * t; }
    private static double smoothstep(double t) { t = clamp(t, 0, 1); return t * t * (3 - 2 * t); }
    private static double easeOutCubic(double t) { t = clamp(t, 0, 1); double u = 1 - t; return 1 - u * u * u; }
    private static double finite(double v, double fallback) { return Double.isFinite(v) ? v : fallback; }
}
