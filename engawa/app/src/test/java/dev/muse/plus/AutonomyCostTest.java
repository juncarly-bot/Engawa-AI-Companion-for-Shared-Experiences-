package dev.muse.plus;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Processing cost of the v3 engine on the JVM of the build machine (not a phone): time per tick over the recorded
 * 90-day dataset and the size of the saved state. Printed for the report; the bounds only catch regressions.
 */
public class AutonomyCostTest {
    @Test public void stepsAreCheapAndTheStateStaysSmall() throws Exception {
        AutonomyParityTest.load();
        var f = AutonomyParityTest.class.getDeclaredField("fixture");
        f.setAccessible(true);
        JSONArray ticks = ((JSONObject) f.get(null)).getJSONArray("runs").getJSONObject(6).getJSONArray("ticks"); // test_90day, live cache
        AutonomyEngine.Model none = new AutonomyEngine.Model() {
            public Reply think(JSONObject c, String m, boolean a) { return new Reply(null, false); }
            public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return new Reply(null, false); }
        };
        // Warm-up run, then the measured run.
        for (int round = 0; round < 2; round++) {
            var engine = new AutonomyEngine(AutonomyParityTest.config(), none);
            long worst = 0, total = 0;
            for (int i = 0; i < ticks.length(); i++) {
                var t = AutonomyParityTest.tick(ticks.getJSONObject(i).getJSONObject("tick"));
                long s = System.nanoTime();
                engine.step(t, List.of(), List.of());
                long d = System.nanoTime() - s;
                total += d;
                worst = Math.max(worst, d);
            }
            if (round == 0) continue;
            long saveStart = System.nanoTime();
            String full = AutonomyState.save(engine);
            long saveNs = System.nanoTime() - saveStart;
            String strict = AutonomyState.save(engine, new AutonomyState.Retention(false, false));
            double mean = total / 1e6 / ticks.length();
            System.out.printf("AUTONOMY_COST ticks=%d mean_ms=%.3f worst_ms=%.3f nodes=%d state_full_bytes=%d state_default_bytes=%d save_ms=%.2f%n",
                    ticks.length(), mean, worst / 1e6, engine.memory.nodes.size(), full.getBytes(java.nio.charset.StandardCharsets.UTF_8).length,
                    strict.getBytes(java.nio.charset.StandardCharsets.UTF_8).length, saveNs / 1e6);
            assertTrue("mean " + mean, mean < 25);
            assertTrue(full.length() < 2_000_000);
        }
    }
}
