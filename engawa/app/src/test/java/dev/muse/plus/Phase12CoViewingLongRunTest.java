package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 virtual 30/60/120-minute co-viewing quality soak: combines the dynamic world model observations,
 * prediction hit/miss bridge, foreshadows/payoffs, belief revisions, linked bundled-animation highlights,
 * non-intrusive ReflectionTiming (with the opt-in AdaptiveProfile timing scale) and checks bounded state.
 * Virtual time only; real-device numbers remain unverified.
 */
public class Phase12CoViewingLongRunTest {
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

    private static final class MapEnv implements AdaptiveProfile.Env {
        boolean enabled = true; String storage; long epoch = 1;
        @Override public boolean enabled() { return enabled; }
        @Override public void setEnabled(boolean on) { enabled = on; }
        @Override public String read() { return storage; }
        @Override public void write(String json) { storage = json; }
        @Override public void delete() { storage = null; }
        @Override public long epoch() { return epoch; }
    }

    private record PendingPrediction(String id, String proposition, String work, long resolveAt, boolean hit) {}

    private static String run(int minutes) {
        long startNs = System.nanoTime();
        long n0 = 1_800_000_000_000L;
        MapPersistence persistence = new MapPersistence();
        WorldModelSession world = new WorldModelSession(persistence);
        MapEnv env = new MapEnv();
        AdaptiveProfile profile = new AdaptiveProfile(env);
        // Explicit opt-in style settings: slightly slower cadence, brief focus interaction.
        profile.setExplicit(AdaptiveProfile.DOMAIN_FREQ, "low", n0);
        profile.setExplicit(AdaptiveProfile.DOMAIN_DETAIL, "brief", n0);
        profile.setExplicit(AdaptiveProfile.DOMAIN_FOCUS, "brief", n0);
        ReflectionTiming timing = new ReflectionTiming();
        int frames = minutes * 20;
        int spoken = 0, blocked = 0, highlights = 0, predictions = 0, revivals = 0;
        Map<String, Integer> highlightTypes = new LinkedHashMap<>();
        ArrayDeque<PendingPrediction> pending = new ArrayDeque<>();
        Map<String, String> openHints = new LinkedHashMap<>();
        String[] works = {"灯台の秘密", "時計台の物語", "港の別れ", "星の航海"};
        String[] activities = {"動画", "ゲーム", "読書", "勉強"};
        String[] people = {"ミナ", "トウマ", "アオイ"};
        for (int f = 0; f < frames; f++) {
            long now = n0 + f * 3000L;
            int scene = f / 20;
            String work = works[scene % works.length];
            String activity = activities[scene % activities.length];
            String person = people[(scene / 3) % people.length];
            String text = switch (f % 10) {
                case 0 -> "第" + (scene + 1) + "話 " + work + " " + person + "が現れた";
                case 3 -> "STAGE CLEAR! 勝利 " + (scene % 2 == 0 ? "ミナ" : "トウマ");
                case 6 -> person + "は「鍵は海に捨てた」と言った";
                case 8 -> work + " の静かな場面";
                default -> work + " の場面 " + (f % 13) + " " + person;
            };
            world.observeScreen(now, "jp.example.video", activity, text, work, List.of(person),
                    f % 5 == 0 ? List.of("音楽") : List.of(), f % 10 == 6);
            if (f % 180 == 0) {
                String hint = "伏線" + scene + " 古い鍵";
                openHints.put(hint, work);
                world.recordForeshadow(hint, now, List.of("object:鍵"));
            }
            if (f % 180 == 140 && !openHints.isEmpty()) {
                String hint = openHints.keySet().iterator().next();
                openHints.remove(hint);
                world.resolveForeshadow(hint, "回収された", now);
                revivals++;
            }
            if (f % 160 == 20) {
                String prop = "予想" + scene + " " + person + "は戻る";
                String id = world.recordPrediction("engawa", prop, 0.72, now + 300_000, now, work);
                pending.add(new PendingPrediction(id, prop, work, now + 300_000, predictions++ % 2 == 0));
            }
            while (!pending.isEmpty() && pending.peek().resolveAt() <= now) {
                PendingPrediction p = pending.poll();
                world.resolvePrediction(p.id(), p.proposition(), p.hit(), now, p.work());
            }
            if (f % 400 == 200) world.noteKeyPersonReappearance(person, work, now);
            for (WorldModelSession.Highlight h : world.drainHighlights(now, now)) {
                highlights++;
                highlightTypes.merge(h.type, 1, Integer::sum);
                assertTrue("bundled animation: " + h.animation, AutonomyPersona.ALL_ANIMATIONS.contains(h.animation));
            }
            List<WorldModelSession.Reflection> candidates = world.deliberation(now, now);
            if (!candidates.isEmpty()) {
                WorldModelSession.Reflection r = candidates.get(0);
                String why = timing.blockReason(now, r.targetKey, false, false, false, false, false, false, false, profile);
                if (why.isEmpty()) { timing.spoken(now, r.targetKey); spoken++; }
                else blocked++;
            }
            if (f % 100 == 0) world.flushIfDue(now);
            String ctx = world.promptContext(now, now);
            assertTrue("prompt stays bounded", ctx.length() <= 1200);
        }
        long end = n0 + frames * 3000L;
        world.flush();
        long ms = (System.nanoTime() - startNs) / 1_000_000L;
        String line = String.format(java.util.Locale.ROOT,
                "minutes=%d frames=%d highlights=%d spoken=%d blocked=%d predictions=%d payoffs=%d worldEvents=%d "
                        + "worldLogBytes=%d promptLen=%d adaptationScale=%.2f elapsedMs=%d types=%s",
                minutes, frames, highlights, spoken, blocked, predictions, revivals, world.eventCount(),
                persistence.map.getOrDefault(WorldModelSession.KEY, "").length(), world.promptContext(end, end).length(),
                profile.timingScale(), ms, highlightTypes);
        System.out.println("EngawaPhase12 coviewlong " + line);
        assertTrue("world event log bounded", world.eventCount() <= WorldModelSession.MAX_EVENTS);
        assertTrue("persisted world log bounded", persistence.map.getOrDefault(WorldModelSession.KEY, "").length() < 600_000);
        assertTrue("highlights fired: " + highlights, highlights > 0);
        assertTrue("linked animation highlights include prediction outcomes",
                highlightTypes.containsKey("prediction_hit") || highlightTypes.containsKey("prediction_miss"));
        assertTrue("speech reflection occurred but stays rate limited: " + spoken,
                spoken > 0 && spoken <= Math.max(2, minutes / 10 * 2 + 4));
        assertTrue("timing gate withheld some reflections", blocked > 0);
        assertEquals("low frequency adaptation scales the reflection cadence", 1.35, profile.timingScale(), 0.0);
        assertTrue("virtual run completes promptly", ms < 600_000);
        return line;
    }

    @Test public void virtual30MinutesCoViewingQualityBounded() { assertTrue(run(30).startsWith("minutes=30")); }
    @Test public void virtual60MinutesCoViewingQualityBounded() { assertTrue(run(60).startsWith("minutes=60")); }
    @Test public void virtual120MinutesCoViewingQualityBounded() { assertTrue(run(120).startsWith("minutes=120")); }
}
