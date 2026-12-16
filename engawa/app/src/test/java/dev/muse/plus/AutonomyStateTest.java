package dev.muse.plus;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Saving, discarding and restoring the engine (an app restart) must not change any later decision. */
public class AutonomyStateTest {
    @Test public void restartsAtManyPointsKeepEveryDecisionOfTheUninterruptedRun() throws Exception {
        AutonomyParityTest.load();
        JSONArray runs = fixtureRuns();
        for (int r = 0; r < runs.length(); r++) {
            JSONObject run = runs.getJSONObject(r);
            int n = run.getJSONArray("ticks").length();
            Set<Integer> restarts = new HashSet<>();
            for (int i = 0; i < n; i += 7) restarts.add(i);
            List<String> problems = AutonomyParityTest.compare(run, restarts);
            assertTrue(run.getString("dataset") + " " + run.getString("client") + "\n" + String.join("\n", problems.subList(0, Math.min(10, problems.size()))),
                    problems.isEmpty());
        }
    }

    @Test public void unreadableOrForeignStateIsIgnored() throws Exception {
        AutonomyParityTest.load();
        var engine = new AutonomyEngine(AutonomyParityTest.config(), null);
        String fresh = AutonomyState.save(engine);
        assertFalse(AutonomyState.restore(engine, ""));
        assertFalse(AutonomyState.restore(engine, "{broken"));
        assertFalse(AutonomyState.restore(engine, "{\"version\":99}"));
        assertEquals(fresh, AutonomyState.save(engine));
        // A document that breaks halfway never yields a half-restored engine.
        var half = new JSONObject(fresh);
        half.getJSONObject("memory").put("nodes", "not a list");
        var loaded = AutonomyState.load(AutonomyParityTest.config(), null, half.toString());
        assertEquals(fresh, AutonomyState.save(loaded));
    }

    @Test public void forgettingAWorkRemovesItsMemoriesAndTopics() throws Exception {
        AutonomyParityTest.load();
        JSONObject run = fixtureRuns().getJSONObject(0);
        var engine = new AutonomyEngine(AutonomyParityTest.config(), new AutonomyEngine.Model() {
            public Reply think(JSONObject c, String m, boolean a) { return new Reply(null, false); }
            public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return new Reply(null, false); }
        });
        JSONArray ticks = run.getJSONArray("ticks");
        for (int i = 0; i < ticks.length(); i++) engine.step(AutonomyParityTest.tick(ticks.getJSONObject(i).getJSONObject("tick")), List.of(), List.of());
        String work = "時計塔の調律師";
        long before = engine.memory.nodes.stream().filter(m -> work.equals(m.work)).count();
        assertTrue(before > 0);
        assertEquals(before, AutonomyState.forgetWork(engine, work));
        assertTrue(engine.memory.nodes.stream().noneMatch(m -> work.equals(m.work)));
        assertTrue(engine.memory.retrieve("時計塔 歯車", 1e12, work, List.of(), List.of(), 10, false, false).stream().noneMatch(m -> work.equals(m.work)));
        assertTrue(engine.topicBuffer.staged().stream().noneMatch(t -> work.equals(t.work)));
    }

    @Test public void defaultRetentionWritesNoScreenTextButKeepsThePersona() throws Exception {
        AutonomyParityTest.load();
        JSONObject run = fixtureRuns().getJSONObject(2); // test_90day, offline replies
        var problems = new java.util.ArrayList<String>();
        var replay = new AutonomyParityTest.Replay(problems);
        var engine = new AutonomyEngine(AutonomyParityTest.config(), replay);
        JSONArray ticks = run.getJSONArray("ticks");
        Set<String> screen = new HashSet<>();
        for (int i = 0; i < ticks.length(); i++) {
            JSONObject rec = ticks.getJSONObject(i);
            JSONArray calls = rec.getJSONArray("llm");
            for (int k = 0; k < calls.length(); k++) replay.calls.add(calls.getJSONObject(k));
            JSONObject t = rec.getJSONObject("tick");
            engine.step(AutonomyParityTest.tick(t), List.of(), List.of());
            for (String k : new String[]{"subtitle", "screen_text"}) if (t.getString(k).length() >= 12) screen.add(t.getString(k).strip());
        }
        String full = AutonomyState.save(engine, AutonomyState.Retention.FULL);
        String strict = AutonomyState.save(engine, new AutonomyState.Retention(false, false));
        assertTrue(screen.stream().anyMatch(full::contains));
        for (String s : screen) assertFalse("screen text was saved: " + s, strict.contains(s));
        var restored = AutonomyState.load(AutonomyParityTest.config(), replay, strict);
        assertEquals(engine.opinion.activeList().size(), restored.opinion.activeList().size());
        assertEquals(engine.interest.interests.size(), restored.interest.interests.size());
        assertEquals(engine.emotion.state.moodValence, restored.emotion.state.moodValence, 0);
        assertEquals(engine.conversation.s.arc, restored.conversation.s.arc);
        assertTrue(restored.memory.nodes.stream().allMatch(n -> false));
    }

    private static JSONArray fixtureRuns() throws Exception {
        var f = AutonomyParityTest.class.getDeclaredField("fixture");
        f.setAccessible(true);
        return ((JSONObject) f.get(null)).getJSONArray("runs");
    }
}
