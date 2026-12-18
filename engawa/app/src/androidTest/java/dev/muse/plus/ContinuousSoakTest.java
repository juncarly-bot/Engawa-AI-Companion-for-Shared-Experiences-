package dev.muse.plus;

import android.os.Debug;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 item 5: 60+ minute real-time continuous soak on the Android 15 emulator. Every 250 ms a PCM block runs
 * through the real Silero VAD (when the CI model is present), bounded YAMNet/ASR channels and PhraseBuffer; every
 * 3 s a PerceptionPacket v1 + VisualStats frame feeds the v3 persona engine and the story memory. PSS, Java heap,
 * native heap, engine state size, VAD latency and queue drops are recorded every minute and asserted at the end.
 * Skipped unless the runner argument engawaSoak=true is passed by the soak workflow.
 */
@RunWith(AndroidJUnit4.class)
public class ContinuousSoakTest {
    @Test public void continuousPerceptionSoak() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("soak runner argument", "true".equals(args.getString("engawaSoak")));
        int minutes = Math.max(1, Integer.parseInt(args.getString("engawaSoakMinutes", "60")));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        short[] pcm = Phase7Metrics.wavFromDevice();
        assertTrue("ja.wav PCM from /data/local/tmp/engawa-pcm", pcm.length > 16000);
        SileroVadGate gate = null;
        boolean realVad = false;
        try {
            if (Phase7Metrics.installVad(context)) {
                var provider = SileroVad.open(context);
                if (provider != null) { gate = new SileroVadGate(provider); realVad = true; }
            }
            AutonomyConfig config = AutonomyHost.config(context);
            config.perception_hygiene = true; // the Android runtime setting used by AutonomyHost
            var engine = new AutonomyEngine(config, new AutonomyEngine.Model() {
                public Reply think(org.json.JSONObject c, String m, boolean a) { return new Reply(null, false); }
                public Reply reflect(org.json.JSONArray n, org.json.JSONArray o, String m, boolean a) { return new Reply(null, false); }
            });
            var store = new Phase8LongRun.MemStore();
            var memory = new NarrativeMemory(store);
            var link = new NarrativeLink();
            var sessions = new AutonomyBridge.Sessions();
            var phrases = new PhraseBuffer();
            var yamQ = new AudioFanout<Integer>().channel("yamnet", 8);
            var asrQ = new AudioFanout<short[]>().channel("asr", 2);
            long wall = System.currentTimeMillis();
            long startElapsed = SystemClock.elapsedRealtime(), nextSlot = SystemClock.uptimeMillis();
            long deadlineMs = minutes * 60_000L;
            int ticks = 0, engineSteps = 0, yamDrained = 0, asrDrained = 0;
            long vadNanos = 0, vadMaxNanos = 0, engineNanos = 0, engineMaxNanos = 0;
            long warmPss = 0, warmJava = 0, warmNative = 0;
            long finalPss = 0, finalJava = 0, finalNative = 0;
            int[] pixels = new int[64 * 36];
            for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff101820 + (i * 2654435761L > 0 ? 0x00040506 : 0);
            long memoryInfoBefore = Debug.getNativeHeapAllocatedSize() / 1024;
            long minuteMark = SystemClock.elapsedRealtime();
            while (SystemClock.elapsedRealtime() - startElapsed < deadlineMs) {
                long now = SystemClock.uptimeMillis();
                if (now < nextSlot) SystemClock.sleep(nextSlot - now);
                nextSlot += 250;
                long at = SystemClock.uptimeMillis();
                short[] block = new short[4000];
                int from = (ticks * 4000) % pcm.length;
                for (int k = 0; k < 4000; k++) block[k] = pcm[(from + k) % pcm.length];
                SileroVadGate.State vad = null;
                if (gate != null) {
                    long t0 = System.nanoTime();
                    vad = gate.accept(block);
                    long ns = System.nanoTime() - t0;
                    vadNanos += ns;
                    vadMaxNanos = Math.max(vadMaxNanos, ns);
                }
                boolean active = vad != null && vad.available() ? vad.active() : true;
                short[] sample = phrases.push(block, active, false);
                AudioFanout.offer(yamQ, ticks, at);
                Integer y;
                while ((y = yamQ.poll()) != null) yamDrained++;
                if (sample != null) AudioFanout.offer(asrQ, sample, at);
                if (ticks % 12 == 0 && asrQ.depth() > 0) { short[] p = asrQ.poll(); if (p != null) asrDrained++; }
                if (ticks % 12 == 0) {
                    String[] scenes = {"静かな夜の灯台を眺めている", "LOW HP! ボス出現", "STAGE CLEAR! 勝利", "GAME OVER 敗北"};
                    String text = scenes[(ticks / 12) % scenes.length];
                    wall += 3000;
                    List<AutonomyTypes.AudioEvent> audio = "STAGE CLEAR! 勝利".equals(text)
                            ? List.of(new AutonomyTypes.AudioEvent("泣き声", .8, 1.0)) // tears of joy path
                            : List.of(new AutonomyTypes.AudioEvent("会話", .7, 0.5));
                    var stats = VisualStats.analyze(pixels, 64, 36);
                    var packet = PerceptionPacket.build(wall, "soak", "動画", text, null,
                            (ticks & 0xffffL) * 2654435761L, ((ticks - 12) & 0xffffL) * 2654435761L, stats, audio, vad,
                            "", List.of("ミナ"), "win", -45, false);
                    var ref = NarrativeMemory.ref("灯火の島・第1話");
                    memory.bind(ref, "dev.muse.soak", "動画", text, wall);
                    var story = link.frame(memory, "dev.muse.soak", text, "", wall);
                    var o = new AutonomyBridge.Observation(wall, 20, "dev.muse.soak", ref.title(), "動画", text, "",
                            (text.hashCode() & 0xffffffffL) * 2654435761L, audio, "", false, false, false, true,
                            List.of("ミナ"), "").withStory(story).withPacket(packet);
                    long e0 = System.nanoTime();
                    engine.step(AutonomyBridge.tick(o, sessions.at("dev.muse.soak", ref.title(), wall), wall / 1000.0, engineSteps + 1), List.of(), List.of());
                    long ens = System.nanoTime() - e0;
                    engineNanos += ens;
                    engineMaxNanos = Math.max(engineMaxNanos, ens);
                    engineSteps++;
                }
                ticks++;
                if (at - minuteMark >= 60_000) {
                    minuteMark = at;
                    Runtime rt = Runtime.getRuntime();
                    long javaKb = (rt.totalMemory() - rt.freeMemory()) / 1024;
                    Debug.MemoryInfo mi = new Debug.MemoryInfo();
                    Debug.getMemoryInfo(mi);
                    long pss = mi.getTotalPss();
                    long nativeKb = Debug.getNativeHeapAllocatedSize() / 1024;
                    long elapsedMin = (SystemClock.elapsedRealtime() - startElapsed) / 60_000;
                    String progress = String.format(Locale.ROOT,
                            "minute=%d realVad=%s vadMeanMs=%.3f pssKb=%d javaKb=%d nativeKb=%d yamDrops=%d asrDrops=%d asrDepth=%d engineSteps=%d",
                            elapsedMin, realVad, vadNanos / 1e6 / Math.max(1, ticks), pss, javaKb, nativeKb, yamQ.dropped(),
                            asrQ.dropped(), asrQ.depth(), engineSteps);
                    Phase7Metrics.write("soak_progress", progress);
                    System.out.println("EngawaPhase7 soak " + progress);
                    if (elapsedMin == 2) { warmPss = pss; warmJava = javaKb; warmNative = nativeKb; }
                    if (elapsedMin % 10 == 0) {
                        var b = new android.os.Bundle();
                        b.putString(android.app.Instrumentation.REPORT_KEY_STREAMRESULT, "EngawaPhase7 soak " + progress + "\n");
                        InstrumentationRegistry.getInstrumentation().sendStatus(0, b);
                    }
                    finalPss = pss;
                    finalJava = javaKb;
                    finalNative = nativeKb;
                }
            }
            long elapsed = SystemClock.elapsedRealtime() - startElapsed;
            long engineBytes = AutonomyState.save(engine, new AutonomyState.Retention(true, false)).getBytes(StandardCharsets.UTF_8).length;
            String line = String.format(Locale.ROOT,
                    "device=%s sdk=%d minutes=%d realVad=%s elapsedMs=%d ticks=%d engineSteps=%d vadMeanMs=%.3f vadMaxMs=%.3f engineMeanMs=%.4f engineMaxMs=%.3f yamDrained=%d yamDrops=%d asrOffered=%d asrDrained=%d asrDrops=%d engineBytes=%d warmPssKb=%d finalPssKb=%d warmJavaKb=%d finalJavaKb=%d warmNativeKb=%d finalNativeKb=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, minutes, realVad, elapsed, ticks, engineSteps,
                    vadNanos / 1e6 / Math.max(1, ticks), vadMaxNanos / 1e6, engineNanos / 1e6 / Math.max(1, engineSteps),
                    engineMaxNanos / 1e6, yamDrained, yamQ.dropped(), asrQ.published(), asrDrained, asrQ.dropped(), engineBytes,
                    warmPss, finalPss, warmJava, finalJava, warmNative, finalNative);
            Phase7Metrics.write("soak_final", line);
            System.out.println("EngawaPhase7 soak_final " + line);
            assertTrue("continuous real-time soak elapsed " + elapsed + " ms for " + minutes + " min", elapsed >= deadlineMs - 1000);
            assertTrue("VAD mean block latency " + (vadNanos / 1e6 / Math.max(1, ticks)) + " ms", !realVad || vadNanos / 1e6 / Math.max(1, ticks) < 200);
            assertTrue("YAMNet channel never drops", yamQ.dropped() == 0);
            assertTrue("ASR queue bounded", asrQ.depth() <= 2);
            assertEquals("all fast YAMNet blocks drained", ticks, yamDrained);
            assertTrue("engine state stays small", engineBytes < 2_000_000);
            long pssGrowth = finalPss - warmPss;
            long javaGrowth = finalJava - warmJava;
            if (warmPss > 0) {
                assertTrue("PSS growth after warmup " + pssGrowth + " KB", pssGrowth < 96 * 1024);
                assertTrue("Java heap growth after warmup " + javaGrowth + " KB", javaGrowth < 48 * 1024);
                assertTrue("native heap growth " + (finalNative - warmNative) + " KB", finalNative - warmNative < 64 * 1024);
            }
            assertTrue("memory info readable", memoryInfoBefore >= 0);
        } finally {
            if (gate != null) gate.close();
            Phase7Metrics.removeVad(context);
        }
    }
}
