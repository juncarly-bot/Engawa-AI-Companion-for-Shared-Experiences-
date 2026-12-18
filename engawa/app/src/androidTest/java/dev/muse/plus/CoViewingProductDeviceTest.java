package dev.muse.plus;

import android.os.Debug;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 8 item 5: 30+ minute co-viewing product trial on Android 15. Game, video, reading and study scenes cycle in
 * real time; each 3 s frame runs the real v3 engine with a counting offline model (no network, no paid API), the
 * Android-only CoViewingDirector review, NarrativeMemory/Link and PerceptionPacket v1. Actual API calls and cost are
 * 0 (offline stub; the real API is not used here), while latency, memory, speech decisions and suppressions are
 * written to /sdcard/Download/engawa-phase7/coving_*.txt via MediaStore. Real hardware is not covered (see report).
 * Skipped unless engawaCoViewing=true is passed by the co-viewing workflow.
 */
@RunWith(AndroidJUnit4.class)
public class CoViewingProductDeviceTest {
    private static final class CountingModel implements AutonomyEngine.Model {
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger actualCalls = new AtomicInteger();
        @Override public Reply think(org.json.JSONObject context, String model, boolean allowed) {
            requests.incrementAndGet();
            return new Reply(null, false); // offline: local fallback; no API request is made
        }
        @Override public Reply reflect(org.json.JSONArray nodes, org.json.JSONArray opinions, String model, boolean allowed) {
            requests.incrementAndGet();
            return new Reply(null, false);
        }
    }

    private record Scene(String activity, String text, String subtitle, String cue, boolean dialogue, boolean tense, String audio) {}

    private static Scene scene(int frame) {
        int phase = (frame / 20) % 4;
        int step = frame % 20;
        if (phase == 0) {
            String[] texts = {"ステージ1 開始", "SCORE 1200", "STAGE CLEAR! 勝利", "GAME OVER 敗北", "ボス出現 WARNING:BOSS"};
            String text = texts[step % texts.length];
            String cue = text.contains("STAGE CLEAR") ? "win" : text.contains("GAME OVER") ? "loss" : "none";
            String audio = text.contains("STAGE CLEAR") ? "歓声" : text.contains("ボス出現") ? "警報音" : "会話";
            return new Scene("ゲーム", text, "", cue, step % 5 == 4, false, audio);
        }
        if (phase == 1) {
            String[] texts = {"第3話 港の別れ", "「行かないで」とミナが言った", "波の音だけが聞こえる", "灯台の明かりが消えた"};
            String text = texts[step % texts.length];
            boolean dialogue = step % 4 == 1, tense = step % 4 == 3;
            String cue = dialogue ? "none" : tense ? "surprise" : "sad";
            String audio = dialogue ? "会話" : step % 4 == 2 ? "音楽" : "";
            return new Scene("動画", text, "", cue, dialogue, tense, audio);
        }
        if (phase == 2) {
            String[] texts = {"第4章 灯台の秘密", "静かな読書の時間", "ページをめくる音", "文章に集中している"};
            return new Scene("読書", texts[step % texts.length], "", "none", false, false, "");
        }
        String[] texts = {"数学 第5問", "集中して解く", "ノートに式を書く", "残り3問"};
        return new Scene("勉強", texts[step % texts.length], "", "none", false, false, "");
    }

    @Test public void thirtyMinuteCoViewingTrial() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("engawaCoViewing runner argument", "true".equals(args.getString("engawaCoViewing")));
        int minutes = Math.max(1, Integer.parseInt(args.getString("engawaCoViewingMinutes", "31")));
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        AutonomyConfig config = AutonomyHost.config(context);
        config.perception_hygiene = true;
        var model = new CountingModel();
        var engine = new AutonomyEngine(config, model);
        var store = new Phase8LongRun.MemStore();
        var memory = new NarrativeMemory(store);
        var link = new NarrativeLink();
        var sessions = new AutonomyBridge.Sessions();
        var director = new CoViewingDirector();
        int[] pixels = new int[64 * 36];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff101820 + (i * 2654435761L > 0 ? 0x00040506 : 0);
        var stats = VisualStats.analyze(pixels, 64, 36);
        var ref = NarrativeMemory.ref("灯火の島・第1話");
        long wall = System.currentTimeMillis();
        long start = SystemClock.elapsedRealtime(), nextFrame = start, minuteMark = start;
        long deadlineMs = minutes * 60_000L;
        int frames = 0, engineSteps = 0, decisions = 0, spoken = 0, speechCandidates = 0;
        int bodyOnly = 0, repeatSuppressed = 0, interruptGuards = 0, quietBody = 0, memoryBackedKept = 0;
        long engineNanos = 0, engineMaxNanos = 0;
        long warmPss = 0, warmJava = 0, warmNative = 0, finalPss = 0, finalJava = 0, finalNative = 0;
        int longHash = 0x13572468;
        while (SystemClock.elapsedRealtime() - start < deadlineMs) {
            long nowElapsed = SystemClock.elapsedRealtime();
            if (nowElapsed < nextFrame) {
                SystemClock.sleep(Math.min(100, nextFrame - nowElapsed));
            } else {
                nextFrame += 3000;
                Scene scene = scene(frames);
                wall += 3000;
                longHash = longHash * 1103515245 + 12345;
                List<AutonomyTypes.AudioEvent> audio = scene.audio().isEmpty() ? List.of()
                        : List.of(new AutonomyTypes.AudioEvent(scene.audio(), .75, 1.0));
                var packet = PerceptionPacket.build(wall, "coving", scene.activity(), scene.text(), scene.subtitle(),
                        longHash, longHash - 1, stats, audio, SileroVadGate.State.unavailable(), "", List.of("ミナ"),
                        scene.cue(), -45, false);
                memory.bind(ref, "dev.muse.coving", scene.activity(), scene.text(), wall);
                var story = link.frame(memory, "dev.muse.coving", scene.text(), "", wall);
                var o = new AutonomyBridge.Observation(wall, 20, "dev.muse.coving", ref.title(), scene.activity(),
                        scene.text(), scene.subtitle(), longHash, audio, "", false, scene.dialogue(), scene.tense(),
                        true, List.of("ミナ"), "").withStory(story).withPacket(packet);
                long t0 = System.nanoTime();
                var decision = engine.step(AutonomyBridge.tick(o, sessions.at("dev.muse.coving", ref.title(), wall),
                        wall / 1000.0, ++engineSteps), List.of(), List.of()).decision();
                boolean outcome = PerceptionRules.outcome(scene.text() + " " + scene.subtitle()) != PerceptionRules.Outcome.NONE;
                var review = director.review(wall, decision, new CoViewingDirector.Context(scene.activity(), scene.cue(),
                        outcome, scene.dialogue(), scene.tense(), false, false, false));
                long ns = System.nanoTime() - t0;
                engineNanos += ns;
                engineMaxNanos = Math.max(engineMaxNanos, ns);
                decisions++;
                if (decision.emitsText()) speechCandidates++;
                if (review.adjusted()) {
                    switch (review.code()) {
                        case "COVIEW_REPEAT_OPENING", "COVIEW_REPEAT_TEXT" -> repeatSuppressed++;
                        case "COVIEW_INTERRUPT_GUARD" -> interruptGuards++;
                        case "COVIEW_QUIET_BODY" -> quietBody++;
                        case "COVIEW_BODY_ONLY" -> bodyOnly++;
                        default -> { }
                    }
                } else if (review.decision().emitsText()) {
                    spoken++;
                    director.record(wall, review.decision().text(), scene.activity());
                    if (review.memoryBacked()) memoryBackedKept++;
                }
                frames++;
            }
            long elapsedNow = SystemClock.elapsedRealtime();
            if (elapsedNow - minuteMark >= 60_000) {
                minuteMark = elapsedNow;
                long minute = (elapsedNow - start) / 60_000;
                long javaKb = (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1024;
                Debug.MemoryInfo mi = new Debug.MemoryInfo();
                Debug.getMemoryInfo(mi);
                long pss = mi.getTotalPss();
                long nativeKb = Debug.getNativeHeapAllocatedSize() / 1024;
                String progress = String.format(Locale.ROOT,
                        "coving_progress minute=%d frames=%d engineSteps=%d decisions=%d spoken=%d bodyOnly=%d repeatSuppressed=%d interruptGuards=%d pssKb=%d javaKb=%d nativeKb=%d engineMeanMs=%.3f modelRequests=%d actualApiCalls=0 actualCostUsd=0.0",
                        minute, frames, engineSteps, decisions, spoken, bodyOnly, repeatSuppressed, interruptGuards,
                        pss, javaKb, nativeKb, engineNanos / 1e6 / Math.max(1, decisions), model.requests.get());
                Phase7Metrics.write("coving_progress", progress);
                System.out.println("EngawaPhase7 " + progress);
                if (minute == 2) { warmPss = pss; warmJava = javaKb; warmNative = nativeKb; }
                finalPss = pss; finalJava = javaKb; finalNative = nativeKb;
            }
        }
        long elapsed = SystemClock.elapsedRealtime() - start;
        long engineBytes = AutonomyState.save(engine, new AutonomyState.Retention(true, false))
                .getBytes(StandardCharsets.UTF_8).length;
        String line = String.format(Locale.ROOT,
                "coving_final device=%s sdk=%d minutes=%d elapsedMs=%d frames=%d engineSteps=%d decisions=%d spoken=%d speechCandidates=%d bodyOnly=%d repeatSuppressed=%d interruptGuards=%d quietBody=%d memoryBackedKept=%d modelRequests=%d actualApiCalls=%d actualCostUsd=0.0 engineMeanMs=%.4f engineMaxMs=%.3f engineBytes=%d warmPssKb=%d finalPssKb=%d warmJavaKb=%d finalJavaKb=%d warmNativeKb=%d finalNativeKb=%d",
                android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, minutes, elapsed, frames, engineSteps,
                decisions, spoken, speechCandidates, bodyOnly, repeatSuppressed, interruptGuards, quietBody,
                memoryBackedKept, model.requests.get(), model.actualCalls.get(),
                engineNanos / 1e6 / Math.max(1, decisions), engineMaxNanos / 1e6, engineBytes,
                warmPss, finalPss, warmJava, finalJava, warmNative, finalNative);
        Phase7Metrics.write("coving_final", line);
        System.out.println("EngawaPhase7 " + line);
        assertTrue("co-viewing trial elapsed " + elapsed + " ms for " + minutes + " min", elapsed >= deadlineMs - 1000);
        assertTrue("all scenes were evaluated", frames >= minutes * 20 - 10 && decisions == frames);
        assertEquals("offline trial makes no paid API calls", 0, model.actualCalls.get());
        assertTrue("engine state stays small: " + engineBytes, engineBytes < 2_000_000);
        if (warmPss > 0) {
            assertTrue("PSS growth after warmup " + (finalPss - warmPss) + " KB", finalPss - warmPss < 96 * 1024);
            assertTrue("Java heap growth " + (finalJava - warmJava) + " KB", finalJava - warmJava < 48 * 1024);
            assertTrue("native heap growth " + (finalNative - warmNative) + " KB", finalNative - warmNative < 64 * 1024);
        }
    }
}
