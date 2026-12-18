package dev.muse.plus;

import android.os.Debug;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 9 item 10: Android 15 runtime check of the integrated cognition pipeline. Runs a 120-minute virtual
 * event/screen/emotion/body/API-gate/memory stream in a tight loop (NOT real-time wall clock) and records Dalvik
 * latency, queue/cache bounds and PSS. Real-time co-viewing remains CoViewingProductDeviceTest; no API is called.
 */
@RunWith(AndroidJUnit4.class)
public class Phase9DeviceTest {
    @Test public void phase9CognitivePipelineLoopOnAndroid() {
        long pssBefore = Debug.getPss();
        int frames = 2400; // 120 min at one 3 s frame
        long base = 5_000_000L;
        var bus = new CognitionEventBus();
        var memory = new MemoryArchive(new Phase8LongRun.MemStore());
        var emotion = new EmotionContinuity();
        var body = new BodyPresence();
        var api = new ApiCostGate();
        var screen = new ScreenChangeAnalyzer.Grid(32, 18, new float[32 * 18]);
        int accepted = 0, asks = 0, locals = 0, motions = 0;
        long totalNs = 0, maxNs = 0;
        var rnd = new java.util.Random(17);
        for (int f = 0; f < frames; f++) {
            long now = base + f * 3000L;
            long t0 = System.nanoTime();
            boolean outcome = f % 60 == 59;
            boolean tense = f % 60 >= 40;
            String activity = switch ((f / 100) % 4) { case 0 -> "ゲーム"; case 1 -> "動画"; case 2 -> "読書"; default -> "勉強"; };
            if (f % 15 == 0) {
                float[] luma = new float[32 * 18];
                for (int i = 0; i < luma.length; i++) luma[i] = (f % 90 == 0 ? rnd.nextFloat() : .3f) * 255;
                var next = new ScreenChangeAnalyzer.Grid(32, 18, luma);
                ScreenChangeAnalyzer.analyze(screen, next);
                screen = next;
            }
            var scene = new SceneEvent(now, outcome ? SceneEvent.Kind.OUTCOME : f % 15 == 0 ? SceneEvent.Kind.SCENE_CHANGE
                    : SceneEvent.Kind.STATIC, outcome ? "勝利" : "場面 " + f, outcome ? 85 : 30, 70, true, "k" + f);
            if (bus.offer(CognitionEvent.fromScene(scene, "dev" + (f / 100), now), now, now) == CognitionEventBus.Offer.ACCEPTED) accepted++;
            if (f % 12 == 0) {
                var speech = new PlaybackWords.Result("台詞 " + f, "会話", now - 2200, now - 500, now, 220);
                if (bus.offer(CognitionEvent.fromSpeech("dev" + (f / 100), speech, now), now) == CognitionEventBus.Offer.ACCEPTED) accepted++;
            }
            if (f % 400 == 0) bus.expire(now);
            if (f % 200 == 0) {
                memory.add(new MemoryArchive.Item(0, "episode", "端末内の共同体験 " + (f / 200) + " 億 の記録",
                        f % 400 == 0 ? "user" : "ai", "作品", "ミナ", now, 3, 90, now, 60, false, 0));
                memory.search("億", MemoryArchive.Filter.all(now), 4);
                memory.flush();
            }
            if (tense) emotion.observe(now, "tense", .7);
            if (outcome) emotion.observe(now, "win", .9);
            var motion = body.tick(new BodyPresence.Inputs(now, activity, emotion.expression(now), false, false, false,
                    true, f % 30 != 0, false, tense, false, outcome, false, f % 15 == 0, f % 45 == 0, false));
            if (motion != null) motions++;
            var decision = api.decide(new ApiCostGate.Inputs(now, outcome ? "victory_or_clear" : f % 90 == 0 ? "scene_cut"
                    : "active_gameplay", "画面 " + (f / 45), f / 45, List.of("ミナ"), f % 90 == 0 ? .6 : .2,
                    outcome ? .8 : .25, f % 15 == 0, false, false, false, false, false, f % 15 == 0, false));
            if (decision.saved()) locals++; else asks++;
            long ns = System.nanoTime() - t0;
            totalNs += ns;
            maxNs = Math.max(maxNs, ns);
        }
        long pssAfter = Debug.getPss();
        double meanUs = totalNs / 1000.0 / frames, maxUs = maxNs / 1000.0;
        var echo = new AudioEchoGuard();
        var echoDecision = echo.observe(SystemClock.uptimeMillis(), new AudioEchoGuard.Inputs(true, false,
                AudioEchoGuard.Route.SPEAKER, true, .85, -12, .9, -10, false, .8, true));
        assertFalse("speaker echo is not user speech", echoDecision.userSpeaking());
        assertTrue("body reaction continues during echo", echoDecision.keepBodyReaction());
        var uncertainty = PerceptionIntegration.uncertainty(null, false, true, false);
        assertEquals(UncertaintyPolicy.Level.ABSTAIN, uncertainty.level());
        String line = String.format(java.util.Locale.ROOT,
                "EngawaPhase9 phase9_device frames=%d accepted=%d busSize=%d busCapacity=%d memory=%d asks=%d locals=%d bodyMotions=%d meanUs=%.1f maxUs=%.1f pssBeforeKb=%d pssAfterKb=%d echo=\"%s\" uncertainty=\"%s\"",
                frames, accepted, bus.size(), bus.capacity(), memory.size(), asks, locals, motions, meanUs, maxUs,
                pssBefore, pssAfter, echoDecision.describe(), uncertainty.summary());
        System.out.println(line);
        assertTrue("bus bounded", bus.size() <= bus.capacity());
        assertTrue("frame logic stays inside a 60 fps budget on average", meanUs < 16_000);
        assertTrue("no single-frame stall above 100 ms", maxUs < 100_000);
        assertTrue(memory.size() > 0);
        assertTrue(asks > 0 && locals > 0);
        assertTrue(motions > 0);
        assertTrue("bounded PSS growth", pssAfter - pssBefore < 32_000);
    }
}
