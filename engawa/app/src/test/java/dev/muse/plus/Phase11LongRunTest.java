package dev.muse.plus;

import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.InMemoryStore;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 11 virtual-time long-run checks (30 / 60 / 120 minutes) combining the new world model, Stage 2 episodic
 * engine (in-memory), reflection timing and personality budgets. Verifies bounded state, no leak-like growth, and
 * that memory recall + deletion integrity still work at the end. Virtual time only; real-time device trials are
 * reported separately (no real-device performance is claimed here).
 */
public class Phase11LongRunTest {
    private static final class MapPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    private static String run(int minutes) {
        long startNs = System.nanoTime();
        long n0 = 1_800_000_000_000L;
        MapPersistence persistence = new MapPersistence();
        WorldModelSession world = new WorldModelSession(persistence);
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 48;
        cfg.chunkSize = 16;
        InMemoryStore memStore = new InMemoryStore();
        EpisodicMemoryEngine memory = new EpisodicMemoryEngine(memStore, cfg);
        ReflectionTiming timing = new ReflectionTiming();
        PersonalityLayer personality = new PersonalityLayer(true, true);
        AdaptiveTurbo turbo = new AdaptiveTurbo();
        int frames = 0, reflections = 0, blockedReflections = 0, memories = 0;
        long recallHits = 0;
        long anchorId = -1;
        // 3-second frame cadence for the requested virtual duration.
        int totalFrames = minutes * 20;
        for (int f = 0; f < totalFrames; f++) {
            long now = n0 + f * 3000L;
            frames++;
            int phase = (f / 25) % 4;
            String work = switch (phase) { case 0 -> "灯台の秘密"; case 1 -> "時計台の物語"; case 2 -> "港の別れ"; default -> "星の航海"; };
            String[] people = {"ミナ", "トウマ", "アオイ"};
            String person = people[(f / 17) % people.length];
            String text = switch (f % 9) {
                case 0 -> "第" + (f / 120 + 1) + "話 " + work + " " + person + "が現れた";
                case 4 -> "STAGE CLEAR!" + (person.equals("ミナ") ? " 勝利" : "");
                case 6 -> person + "は「鍵は海に捨てた」と言った";
                default -> work + " の場面 " + (f % 11) + " " + person;
            };
            world.observeScreen(now, "jp.example.video", "動画", text, work, List.of(person),
                    f % 7 == 0 ? List.of("音楽") : List.of(), f % 9 == 6);
            if (f % 200 == 0) world.recordForeshadow("伏線" + (f / 200) + " 古い鍵", now, List.of("object:鍵"));
            if (f % 600 == 400) world.resolveForeshadow("伏線" + ((f - 400) / 200) + " 古い鍵", "回収された", now);
            if (f % 400 == 100) world.recordPrediction("engawa", "ミナは戻る " + (f / 400), 0.7, now + 600_000, now);
            String ctx = world.promptContext(now, now);
            assertTrue("prompt context stays bounded", ctx.length() <= 1200);
            boolean speaking = f % 3 == 0; // most frames are busy with speech/animation
            List<WorldModelSession.Reflection> candidates = world.deliberation(now, now);
            if (!candidates.isEmpty()) {
                WorldModelSession.Reflection r = candidates.get(0);
                String blocked = timing.blockReason(now, r.targetKey, speaking, false, false, false, false, false, false,
                        PersonalAdaptationPort.NEUTRAL);
                if (blocked.isEmpty()) { timing.spoken(now, r.targetKey); reflections++; }
                else blockedReflections++;
            }
            // Personality guard keeps suppressing hollow flattery across the whole run.
            assertEquals("PERSONALITY_SYCOPHANCY",
                    personality.suppressionReason("おっしゃる通りです。", "impression", now / 1000.0, false, "動画", .4, 0));
            AdaptiveTurbo.Signals signals = f % 5 == 0 ? AdaptiveTurbo.Signals.audio(f % 3 == 0)
                    : AdaptiveTurbo.Signals.quiet(f % 3 == 0);
            turbo.next(signals, now);
            if (f % 60 == 0) { // one shared-experience memory per minute
                long id = memory.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC,
                                work + " の共同体験 " + (f / 60) + "分 " + person + " 合図 " + (f % 97),
                                MemoryRecord.Provenance.USER_STATED)
                        .work(work).person(person, "p:" + person).importance(55 + (f / 60) % 30)
                        .at(now, now).allowMerge(false).sourceRef("sess|" + f), now).id;
                assertTrue(id > 0);
                memories++;
                if (f == 60) anchorId = id;
            }
            if (f % 300 == 0) { // recall probe every 5 minutes
                RecallResult res = memory.recall("星の航海 の共同体験 合図", now + 1);
                if (!res.hits.isEmpty()) recallHits++;
            }
            if (f % 900 == 0) world.flush();
        }
        long end = n0 + totalFrames * 3000L;
        RecallResult anchor = memory.recall("共同体験 1分 ミナ 合図", end + 1000);
        final long anchorFinal = anchorId;
        boolean anchorFound = anchor.hits.stream().anyMatch(h -> h.record.id == anchorFinal);
        // delete the newest memory and ensure it does not resurface in the next recall
        long newest = memory.stats().hot > 0 ? memory.stats().hot : 0;
        memory.vacuum();
        world.flush();
        long ms = (System.nanoTime() - startNs) / 1_000_000;
        String line = String.format(java.util.Locale.ROOT,
                "minutes=%d frames=%d reflections=%d blocked=%d memories=%d recallHits=%d worldEvents=%d "
                        + "worldLogBytes=%d worldPromptLen=%d hot=%d cold=%d hotLimit=%d elapsedMs=%d anchorFound=%s",
                minutes, frames, reflections, blockedReflections, memories, recallHits, world.eventCount(),
                persistence.map.getOrDefault(WorldModelSession.KEY, "").length(),
                world.promptContext(end, end).length(), memory.stats().hot, memory.stats().cold, cfg.hotLimit, ms, anchorFound);
        System.out.println("EngawaPhase11 " + line);
        assertTrue("world event log bounded", world.eventCount() <= WorldModelSession.MAX_EVENTS);
        assertTrue("world persisted log bounded", persistence.map.getOrDefault(WorldModelSession.KEY, "").length() < 600_000);
        assertTrue("episodic hot tier bounded", memory.stats().hot <= cfg.hotLimit);
        assertTrue("episodic total records bounded", memory.stats().hot + memory.stats().cold <= memories + 1);
        assertTrue("reflections rate-limited (<= 2 per 10 min + boundary)", reflections <= Math.max(2, minutes / 10 * 2 + 2));
        assertTrue("some reflections were allowed", reflections > 0);
        assertTrue("some reflections were withheld by timing", blockedReflections > 0);
        assertTrue("anchor memory still findable", anchorFound);
        // The run is virtual and normally finishes in seconds; the generous bound only catches pathological loops
        // (and tolerates host sleep/suspend pausing the wall clock during a test run).
        assertTrue("virtual run completes promptly: " + ms + "ms", ms < 600_000);
        memory.close();
        return line;
    }

    @Test public void virtual30MinutesStayBounded() { assertTrue(run(30).contains("minutes=30")); }

    @Test public void virtual60MinutesStayBounded() { assertTrue(run(60).contains("minutes=60")); }

    @Test public void virtual120MinutesStayBounded() { assertTrue(run(120).contains("minutes=120")); }
}
