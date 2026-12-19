package dev.engawa.anim.perf;

import dev.engawa.anim.Action53Bridge;
import dev.engawa.anim.CanvasAdapter;
import dev.engawa.anim.CharacterRigState;
import dev.engawa.anim.EmotionDynamics;
import dev.engawa.anim.EngawaCharacterRenderer;
import dev.engawa.anim.HumorRoutines;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * CPU-only JVM performance harness for the Phase 2 rig + CanvasAdapter renderer (not an Android device measurement).
 *
 * <p>Virtual-time load tests at 30/60 fps for 30 min and 2 h equivalents, action start latency, per-frame JVM
 * allocation, lip-sync conflicts, invalid IDs, transition discontinuity and secondary-motion stability.</p>
 */
public final class CharacterAnimationPerf {
    private static final String[] ACTIONS = Action53Bridge.legacy53Ids().toArray(String[]::new);
    private static final String[] EMOTIONS = EmotionDynamics.specs().keySet().toArray(String[]::new);
    private static final String[] ROUTINES = HumorRoutines.routines().keySet().toArray(String[]::new);

    private static final class MockCanvas implements CanvasAdapter {
        long ops = 0;
        @Override public void save() { ops++; }
        @Override public void restore() { ops++; }
        @Override public void translate(float dx, float dy) { ops++; }
        @Override public void rotate(float degrees) { ops++; }
        @Override public void scale(float sx, float sy) { ops++; }
        @Override public void drawBitmapRegion(String k, float sx, float sy, float sw, float sh, float dx, float dy, float dw, float dh) { ops++; }
        @Override public void fillOval(float cx, float cy, float rx, float ry, int argb) { ops++; }
        @Override public void strokeQuad(float x0, float y0, float cx, float cy, float x1, float y1, float width, int argb) { ops++; }
    }

    private record Stats(double meanMs, double p50Ms, double p95Ms, double p99Ms, double maxMs, double avgFps) {}

    private static Stats stats(double[] ms) {
        double[] s = ms.clone();
        Arrays.sort(s);
        double sum = 0;
        for (double v : s) sum += v;
        double mean = sum / s.length;
        return new Stats(mean, pct(s, 0.50), pct(s, 0.95), pct(s, 0.99), s[s.length - 1], mean > 0 ? 1000.0 / mean : 0);
    }

    private static double pct(double[] sorted, double q) {
        int idx = (int) Math.min(sorted.length - 1, Math.max(0, Math.ceil(q * sorted.length) - 1));
        return sorted[idx];
    }

    private static double round(double v, int places) {
        double f = Math.pow(10, places);
        return Math.round(v * f) / f;
    }

    private static long allocatedBytes() {
        try {
            var bean = ManagementFactory.getThreadMXBean();
            if (bean instanceof com.sun.management.ThreadMXBean sun) {
                long id = Thread.currentThread().getId();
                return sun.getThreadAllocatedBytes(id);
            }
        } catch (Throwable ignored) {}
        return -1L;
    }

    private record RunResult(int fps, int seconds, boolean lowPower, boolean render, int frames,
                             Stats frame, double renderMsMean, long renderOps, int lipSyncConflicts, int invalidActions,
                             int emotionCount, int routineCount, int emergencyCount, int actionEvents,
                             double maxPerFrameDelta, int uniqueActions, int uniqueEmotions, int uniqueRoutines,
                             boolean allFinite) {}

    private static RunResult runVirtual(int fps, int seconds, boolean lowPower, boolean render) {
        CharacterRigState rig = new CharacterRigState(20261220);
        rig.setLowPower(lowPower);
        EngawaCharacterRenderer renderer = new EngawaCharacterRenderer();
        MockCanvas canvas = new MockCanvas();
        int frames = fps * seconds;
        double dt = 1.0 / fps;
        double[] frameMs = new double[frames];
        double renderMsTotal = 0;
        long opsStart = canvas.ops;
        int conflicts = 0, invalid = 0, emotions = 0, routines = 0, emergencies = 0, actionEvents = 0;
        double maxDelta = 0, prevBob = 0, prevTilt = 0, prevTurn = 0, prevGaze = 0;
        Set<String> usedActions = new HashSet<>(), usedEmotions = new HashSet<>(), usedRoutines = new HashSet<>();
        boolean allFinite = true;
        int actionIdx = 0, emotionIdx = 0, routineIdx = 0;
        long nextAction = 0, nextEmotion = (long) (fps * 2.2), nextRoutine = (long) (fps * 7.0), nextEmergency = (long) (fps * 23.0);
        long nextTalk = 0;
        boolean talking = false;
        for (int i = 0; i < frames; i++) {
            if (i >= nextAction) {
                String id = ACTIONS[actionIdx % ACTIONS.length];
                Action53Bridge.ActionDef def = rig.triggerAction53(id, 1000 + i);
                if (def == null) invalid++;
                else { actionEvents++; usedActions.add(id); }
                actionIdx += 7;
                nextAction = i + (long) (fps * (0.8 + 0.45 * (actionIdx % 5) / 4.0));
            }
            if (i >= nextEmotion) {
                String id = EMOTIONS[emotionIdx % EMOTIONS.length];
                var spec = rig.triggerEmotion(id, 0.8 + 0.15 * (emotionIdx % 3), 0.9 + 0.1 * (emotionIdx % 2));
                if (spec == null) invalid++;
                else { emotions++; usedEmotions.add(id); }
                emotionIdx += 3;
                nextEmotion = i + (long) (fps * 4.5);
            }
            if (i >= nextRoutine) {
                String id = ROUTINES[routineIdx % ROUTINES.length];
                var routine = rig.playHumorRoutine(id, 0.55 + 0.1 * (routineIdx % 5));
                if (routine == null) invalid++;
                else { routines++; usedRoutines.add(id); }
                routineIdx += 3;
                nextRoutine = i + (long) (fps * 9.0);
            }
            if (i >= nextEmergency) {
                rig.triggerEmergency("surprise", 0.9 + 0.2 * (emergencyCount(routines)), 0.6, 0.7);
                emergencies++;
                nextEmergency = i + (long) (fps * 27.0);
            }
            if (i >= nextTalk) {
                talking = !talking;
                rig.setTalkLevel(talking ? 0.72 : 0.0);
                nextTalk = i + (long) (fps * 3.8);
            }
            long t0 = System.nanoTime();
            rig.step(dt);
            double rms = 0;
            if (render) {
                long r0 = System.nanoTime();
                renderer.render(canvas, rig, 512f, 512f);
                rms = (System.nanoTime() - r0) / 1e6;
                renderMsTotal += rms;
            }
            double elapsedMs = (System.nanoTime() - t0) / 1e6;
            frameMs[i] = elapsedMs;
            if (talking && rig.talkLevel > 0.5 && rig.talkOpen.value > 0.5 && rig.mouthOpenEffective < 4.75) conflicts++;
            double delta = Math.abs(rig.bodyBobY.value - prevBob) + Math.abs(rig.bodyTilt.value - prevTilt)
                    + Math.abs(rig.headTurnX.value - prevTurn) + Math.abs(rig.gazeOffsetX.value - prevGaze);
            if (delta > maxDelta) maxDelta = delta;
            prevBob = rig.bodyBobY.value; prevTilt = rig.bodyTilt.value; prevTurn = rig.headTurnX.value; prevGaze = rig.gazeOffsetX.value;
            if (i % 97 == 0) {
                for (double v : new double[]{rig.bodyBobY.value, rig.bodyTilt.value, rig.headTurnX.value, rig.headNodY.value,
                        rig.gazeOffsetX.value, rig.gazeOffsetY.value, rig.mouthOpenEffective, rig.earMood.value,
                        rig.hairSway.value, rig.ribbonSway.value, rig.stageX.value, rig.stageScale.value,
                        rig.styleSprings[0].value, rig.styleSprings[3].value, rig.styleSprings[9].value}) {
                    if (!Double.isFinite(v)) { allFinite = false; break; }
                }
            }
        }
        Stats st = stats(frameMs);
        return new RunResult(fps, seconds, lowPower, render, frames, st, render ? renderMsTotal / frames : 0.0,
                canvas.ops - opsStart, conflicts, invalid, emotions, routines, emergencies, actionEvents,
                round(maxDelta, 3), usedActions.size(), usedEmotions.size(), usedRoutines.size(), allFinite);
    }

    private static int emergencyCount(int routines) { return routines % 3; }

    private record Latency(double p50, double p95, double p99, double mean, int samples) {}

    private static Latency actionLatency() {
        double[] lat = new double[160];
        int n = 0;
        double dt = 1 / 60.0;
        for (int trial = 0; trial < 160; trial++) {
            CharacterRigState rig = new CharacterRigState();
            rig.setEmotion("relaxed", 0.4);
            String id = ACTIONS[(trial * 11) % ACTIONS.length];
            double base = rig.bodyBobY.value + rig.bodyTilt.value + rig.headTurnX.value + rig.earMood.value + rig.gazeOffsetX.value;
            // use threshold relative to the first frame movement
            long t0 = System.nanoTime();
            Action53Bridge.ActionDef def = rig.triggerAction53(id, trial + 1, false);
            if (def == null) continue;
            double firstDelta = -1;
            int frames = 0;
            for (int f = 0; f < 30; f++) {
                rig.step(dt);
                frames++;
                double now = Math.abs(rig.bodyBobY.value - base) + Math.abs(rig.bodyTilt.value) + Math.abs(rig.headTurnX.value)
                        + Math.abs(rig.earMood.value) + Math.abs(rig.gazeOffsetX.value);
                if (now > 0.12) break;
            }
            lat[n++] = (System.nanoTime() - t0) / 1e6;
        }
        double[] s = Arrays.copyOf(lat, n);
        Arrays.sort(s);
        double sum = 0;
        for (double v : s) sum += v;
        return new Latency(pct(s, 0.50), pct(s, 0.95), pct(s, 0.99), sum / n, n);
    }

    public static void main(String[] args) throws IOException {
        Path out = Path.of(args.length > 0 ? args[0] : "character-animation-engine/measurements/java_perf.json");
        if (out.getParent() != null) Files.createDirectories(out.getParent());
        List<RunResult> runs = new ArrayList<>();
        runs.add(runVirtual(30, 30 * 60, false, true));
        runs.add(runVirtual(60, 30 * 60, false, true));
        runs.add(runVirtual(30, 2 * 3600, false, true));
        runs.add(runVirtual(60, 2 * 3600, false, true));
        runs.add(runVirtual(60, 30 * 60, true, true));
        Latency lat = actionLatency();

        // per-frame allocation: tight loop of step + mock render
        CharacterRigState allocRig = new CharacterRigState();
        EngawaCharacterRenderer allocRenderer = new EngawaCharacterRenderer();
        MockCanvas allocCanvas = new MockCanvas();
        for (int i = 0; i < 2000; i++) { allocRig.step(1 / 60.0); allocRenderer.render(allocCanvas, allocRig, 512f, 512f); }
        long before = allocatedBytes();
        int allocFrames = 12000;
        for (int i = 0; i < allocFrames; i++) { allocRig.step(1 / 60.0); allocRenderer.render(allocCanvas, allocRig, 512f, 512f); }
        long after = allocatedBytes();
        double allocPerFrame = before >= 0 && after >= 0 ? (after - before) / (double) allocFrames : -1;

        StringBuilder json = new StringBuilder();
        json.append("{\n  \"schema\": \"engawa-animation-phase2-java-perf-v1\",\n");
        json.append("  \"note\": \"JVM desktop proxy: update + CanvasAdapter renderer calls (mock Canvas counts ops, no pixels and no Android device). Virtual time only; not a real-device or emulator measurement.\",\n");
        json.append("  \"jvm\": \"").append(System.getProperty("java.version")).append("\",\n");
        json.append("  \"runs\": [\n");
        for (int r = 0; r < runs.size(); r++) {
            RunResult x = runs.get(r);
            json.append(String.format(Locale.ROOT,
                    "    {\"fps\":%d,\"virtualSeconds\":%d,\"frames\":%d,\"lowPower\":%b,\"render\":%b," +
                    "\"frameMsMean\":%.5f,\"frameMsP50\":%.5f,\"frameMsP95\":%.5f,\"frameMsP99\":%.5f,\"frameMsMax\":%.5f," +
                    "\"achievableVirtualFps\":%.1f,\"renderMsMean\":%.5f,\"renderOps\":%d,\"lipSyncConflicts\":%d," +
                    "\"invalidActions\":%d,\"actionEvents\":%d,\"emotionEpisodes\":%d,\"humorRoutines\":%d,\"emergencies\":%d," +
                    "\"maxPerFramePoseDelta\":%.3f,\"uniqueActions\":%d,\"uniqueEmotions\":%d,\"uniqueRoutines\":%d,\"allFinite\":%b}%s\n",
                    x.fps, x.seconds, x.frames, x.lowPower, x.render, round(x.frame.meanMs, 5), round(x.frame.p50Ms, 5),
                    round(x.frame.p95Ms, 5), round(x.frame.p99Ms, 5), round(x.frame.maxMs, 5), round(x.frame.avgFps, 1),
                    round(x.renderMsMean, 5), x.renderOps, x.lipSyncConflicts, x.invalidActions, x.actionEvents,
                    x.emotionCount, x.routineCount, x.emergencyCount, x.maxPerFrameDelta, x.uniqueActions,
                    x.uniqueEmotions, x.uniqueRoutines, x.allFinite, r + 1 < runs.size() ? "," : ""));
        }
        json.append("  ],\n");
        json.append(String.format(Locale.ROOT,
                "  \"actionStartLatencyMs\": {\"p50\":%.4f,\"p95\":%.4f,\"p99\":%.4f,\"mean\":%.4f,\"samples\":%d},\n",
                round(lat.p50, 4), round(lat.p95, 4), round(lat.p99, 4), round(lat.mean, 4), lat.samples));
        json.append(String.format(Locale.ROOT,
                "  \"allocationPerFrameBytes\": %.2f,\n", allocPerFrame));
        json.append("  \"queueMax\": 0,\n  \"queueNote\": \"single action layer + single routine/emergency slot; bounded by design\"\n}\n");
        Files.writeString(out, json.toString(), StandardCharsets.UTF_8);
        System.out.println("wrote " + out.toAbsolutePath());
        for (RunResult x : runs) {
            System.out.printf(Locale.ROOT, "%dx virtual-%ds %s: p50=%.5fms p95=%.5fms p99=%.5fms max=%.4fms avgFps=%.1f conflicts=%d invalid=%d maxDelta=%.3f%n",
                    x.fps, x.seconds, x.lowPower ? "low" : "full", x.frame.p50Ms, x.frame.p95Ms, x.frame.p99Ms, x.frame.maxMs, x.frame.avgFps,
                    x.lipSyncConflicts, x.invalidActions, x.maxPerFrameDelta);
        }
        System.out.printf(Locale.ROOT, "action latency p50=%.4fms p95=%.4fms p99=%.4fms alloc=%.1f B/frame%n",
                lat.p50, lat.p95, lat.p99, allocPerFrame);
    }
}
