package dev.muse.plus;

import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 9 item 10 (JVM virtual time, not wall-clock/device): 30, 60 and 120 minute continuous integration of the
 * common event bus, gzip archive, screen change analyzer, continuous emotion and nonverbal presence, and the API
 * cost gate. Checks bounded queues/cache and that local gating never silences the API completely.
 */
public class Phase9LongRunTest {
    @Test public void virtual30_60_120MinutesStayBoundedAndKeepSharedExperience() throws Exception {
        for (int minutes : new int[]{30, 60, 120}) run(minutes);
    }

    private void run(int minutes) throws Exception {
        long startNs = System.nanoTime();
        long base = 2_000_000_000L, step = 3000;
        int frames = minutes * 60 / 3;
        var bus = new CognitionEventBus();
        var memory = new MemoryArchive(new MemoryArchiveTest.MapStore());
        var emotion = new EmotionContinuity();
        var body = new BodyPresence();
        var api = new ApiCostGate();
        var screen = new ScreenChangeAnalyzer.Grid(32, 18, new float[32 * 18]);
        int events = 0, cuts = 0, asks = 0, locals = 0, bodyMotions = 0, memoryWrites = 0;
        long maxBusSize = 0, maxSearchUs = 0;
        var rnd = new java.util.Random(9);
        for (int f = 0; f < frames; f++) {
            long now = base + f * step;
            int phase = (f / 100) % 4;
            String activity = phase == 0 ? "ゲーム" : phase == 1 ? "動画" : phase == 2 ? "読書" : "勉強";
            boolean outcome = phase == 0 && f % 60 == 59;
            boolean tense = phase == 0 && f % 60 >= 40;
            // Dynamic screen: mostly static, a subtitle update every ~4 s, a cut every ~45 s.
            if (f % 15 == 0) {
                float[] luma = new float[32 * 18];
                for (int i = 0; i < luma.length; i++) luma[i] = (f % 90 == 0 ? rnd.nextFloat() : .3f) * 255;
                var next = new ScreenChangeAnalyzer.Grid(32, 18, luma);
                var change = ScreenChangeAnalyzer.analyze(screen, next);
                if (change.kind() == ScreenChangeAnalyzer.Kind.SCENE_CUT) cuts++;
                screen = next;
            }
            var scene = new SceneEvent(now, outcome ? SceneEvent.Kind.OUTCOME : f % 15 == 0 ? SceneEvent.Kind.SCENE_CHANGE
                    : SceneEvent.Kind.STATIC, outcome ? "勝利" : "場面 " + f, outcome ? 85 : 30, 70, true, "k" + f);
            if (bus.offer(CognitionEvent.fromScene(scene, "s" + phase, now), now, now) == CognitionEventBus.Offer.ACCEPTED) events++;
            if (f % 12 == 0) {
                var speech = new PlaybackWords.Result("台詞 " + f, "会話", now - 2200, now - 500, now, 210);
                if (bus.offer(CognitionEvent.fromSpeech("s" + phase, speech, now), now) == CognitionEventBus.Offer.ACCEPTED) events++;
            }
            if (f % 400 == 0) bus.expire(now);
            maxBusSize = Math.max(maxBusSize, bus.size());
            if (f % 20 == 0) {
                answerQuery(memory, now, f, phase);
                maxSearchUs = Math.max(maxSearchUs, memory.stats().lastSearchNanos() / 1000);
            }
            if (tense) emotion.observe(now, "tense", .7);
            if (outcome) emotion.observe(now, "win", .9);
            if (f % 300 == 0) emotion.observe(now, "interesting", .6);
            var motion = body.tick(new BodyPresence.Inputs(now, activity, emotion.expression(now), false, false, false,
                    true, f % 30 != 0, false, tense, false, outcome, false, f % 15 == 0, f % 45 == 0, false));
            if (motion != null) bodyMotions++;
            var decision = api.decide(new ApiCostGate.Inputs(now, outcome ? "victory_or_clear" : f % 90 == 0 ? "scene_cut"
                    : "active_gameplay", "画面 " + (f / 45), f / 45, List.of("ミナ"), (f % 90 == 0) ? .6 : .2,
                    outcome ? .8 : .25, f % 15 == 0, false, false, false, false, false, f % 15 == 0, false));
            if (decision.saved()) locals++; else asks++;
        }
        long elapsedMs = (System.nanoTime() - startNs) / 1_000_000L;
        var bstats = bus.stats(base + frames * step);
        var mstats = memory.stats();
        var astats = api.stats();
        var line = "EngawaPhase9 phase9_longrun minutes=" + minutes + " frames=" + frames + " elapsedMs=" + elapsedMs
                + " eventsAdded=" + events + " busSize=" + bus.size() + " maxBusSize=" + maxBusSize + " busActive="
                + bstats.active() + " expired=" + bstats.expired() + " evicted=" + bstats.evicted() + " memory="
                + mstats.archived() + " maxSearchUs=" + maxSearchUs + " bodyMotions=" + bodyMotions + " cuts=" + cuts
                + " apiAsk=" + astats.asked() + " apiLocal=" + astats.local() + " periodicAsks=" + astats.periodicAsks()
                + " savedTokens=" + astats.savedTokens() + " emotion=\"" + emotion.summary(base + frames * step) + "\"";
        System.out.println(line);
        assertTrue("bus bounded", bus.size() <= bus.capacity());
        assertTrue("memory writes remain searchable", memory.size() > 0);
        assertTrue("body/idle motions exist", bodyMotions > 0);
        assertTrue("some API calls are kept", asks > 0);
        assertTrue("simple moments are saved locally", locals > 0);
        assertTrue("no runaway event growth", maxBusSize <= bus.capacity());
    }

    private static void answerQuery(MemoryArchive memory, long now, int frame, int phase) {
        if (frame % 200 == 0) {
            memory.add(new MemoryArchive.Item(0, "episode", "共同体験 " + (frame / 200) + " 億 の記録",
                    frame % 400 == 0 ? "user" : "ai", "作品" + phase, "ミナ", now, 3, 90, now, 60, false, 0));
        }
        memory.search("億", MemoryArchive.Filter.all(now), 4);
    }
}
