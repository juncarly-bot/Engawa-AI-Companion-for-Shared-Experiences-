package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * The Python research engine v3 vs the Java port on Android itself (the JVM unit test cannot see Android's regex,
 * ICU normalisation or org.json). Same fixture as AutonomyParityTest; discrete decisions must be equal and continuous
 * values within 1.5e-4.
 */
@RunWith(AndroidJUnit4.class)
public class AutonomyDeviceParityTest {
    private static JSONObject fixture() throws Exception {
        try (InputStream raw = AutonomyDeviceParityTest.class.getResourceAsStream("/autonomy/parity.json.gz")) {
            assertNotNull("fixture on the test classpath", raw);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = new GZIPInputStream(raw)) {
                byte[] b = new byte[65536];
                for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            }
            return new JSONObject(out.toString("UTF-8"));
        }
    }

    private static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    private static AutonomyTypes.Tick tick(JSONObject t) throws Exception {
        JSONObject f = t.optJSONObject("frame");
        var frame = f == null ? null : new AutonomyTypes.Frame(f.optString("frame_hash"), f.optString("scene_description"),
                f.optDouble("brightness", .5), f.optDouble("motion_score", 0));
        List<AutonomyTypes.AudioEvent> audio = new ArrayList<>();
        JSONArray a = t.getJSONArray("audio_events");
        for (int i = 0; i < a.length(); i++) {
            var x = a.getJSONObject(i);
            audio.add(new AutonomyTypes.AudioEvent(x.getString("category"), x.optDouble("score", .8), x.optDouble("duration_sec", 1)));
        }
        List<AutonomyTypes.Evidence> ev = new ArrayList<>();
        JSONArray e = t.getJSONArray("evidence_signals");
        for (int i = 0; i < e.length(); i++) {
            var x = e.getJSONObject(i);
            ev.add(new AutonomyTypes.Evidence(x.getString("topic_key"), x.getString("subject"), x.getString("claim"), x.getDouble("polarity"),
                    x.getDouble("strength"), x.getString("summary"), x.optString("source", "observed"), x.optBoolean("has_evidence", true),
                    x.optDouble("reliability", -1)));
        }
        return new AutonomyTypes.Tick(t.getString("tick_id"), t.getString("session_id"), t.getInt("day"), t.getDouble("t_sec"),
                t.getInt("local_hour"), t.getString("app"), t.getString("activity"), t.getString("work"), t.getInt("story_pos"),
                t.getString("subtitle"), t.getString("screen_text"), frame, audio, t.getString("user_text"), t.getBoolean("user_speaking"),
                t.isNull("user_valence") ? null : t.getDouble("user_valence"), t.isNull("user_arousal") ? null : t.getDouble("user_arousal"),
                t.getString("user_directive"), t.getBoolean("preempted_during_latency"), t.getBoolean("media_dialogue"), t.getBoolean("tense"),
                t.getBoolean("external_transmission_allowed"), t.getBoolean("is_protected_screen"), strings(t.getJSONArray("entities")),
                strings(t.getJSONArray("topics")), t.getString("open_question"), t.getString("resolved_question"), ev);
    }

    @Test public void allRecordedRunsMatchOnAndroid() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        JSONObject fx = fixture();
        var config = AutonomyHost.config(context);
        assertEquals(fx.getJSONObject("config").getDouble("speak_threshold"), config.speak_threshold, 0);
        assertEquals(fx.getString("prefix"), AutonomyPersona.prefix(CharacterProfile.ITAKO));
        JSONArray samples = fx.getJSONObject("vectors").getJSONArray("samples");
        for (int i = 0; i < samples.length(); i++) {
            var s = samples.getJSONObject(i);
            if (!s.has("tokens")) continue;
            String text = s.getString("text");
            var tokens = new ArrayList<>(AutonomyText.tokens(text));
            tokens.sort(AutonomyText.CODE_POINT_ORDER);
            assertEquals(text, strings(s.getJSONArray("tokens")), tokens);
            float[] v = AutonomyEmbedder.embed(text);
            for (int k = 0; k < v.length; k++) assertEquals(text, s.getJSONArray("embedding").getDouble(k), v[k], 1e-6);
        }
        List<String> problems = new ArrayList<>();
        int checked = 0;
        JSONArray runs = fx.getJSONArray("runs");
        for (int r = 0; r < runs.length(); r++) {
            JSONObject run = runs.getJSONObject(r);
            ArrayDeque<JSONObject> calls = new ArrayDeque<>();
            var engine = new AutonomyEngine(config, new AutonomyEngine.Model() {
                private Reply next(String task) {
                    JSONObject c = calls.pollFirst();
                    if (c == null || !task.equals(c.optString("task"))) { problems.add(run.optString("dataset") + ": unexpected " + task); return new Reply(null, false); }
                    return new Reply(c.optJSONObject("response"), c.optBoolean("called"));
                }
                public Reply think(JSONObject ctx, String m, boolean a) { return next("thought"); }
                public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return next("reflection"); }
            });
            engine.memory.grounded = false; // research M10 as published
            JSONArray ticks = run.getJSONArray("ticks");
            for (int i = 0; i < ticks.length() && problems.size() < 20; i++) {
                JSONObject rec = ticks.getJSONObject(i);
                JSONArray llm = rec.getJSONArray("llm");
                for (int k = 0; k < llm.length(); k++) calls.add(llm.getJSONObject(k));
                var d = engine.step(tick(rec.getJSONObject("tick")), List.of(), List.of()).decision();
                var pd = rec.getJSONObject("decision");
                String where = run.getString("dataset") + "/" + run.getString("client") + "#" + i;
                if (!calls.isEmpty()) { problems.add(where + ": model calls not made"); calls.clear(); }
                String py = pd.getString("action") + "|" + pd.getString("reason_code") + "|" + pd.getString("text") + "|" + pd.getString("animation_id")
                        + "|" + pd.getString("emotion") + "|" + pd.getString("topic_key") + "|" + pd.getString("conversation_arc") + "|" + pd.getInt("staged_count");
                String java = d.action() + "|" + d.reasonCode() + "|" + d.text() + "|" + d.animation() + "|" + d.emotion() + "|" + d.topicKey()
                        + "|" + d.arc() + "|" + d.stagedCount();
                if (!py.equals(java)) problems.add(where + ": " + py + " vs " + java);
                for (String[] k : new String[][]{{"salience", String.valueOf(d.salience())}, {"think_strength", String.valueOf(d.thinkStrength())},
                        {"thought_score", String.valueOf(d.thoughtScore())}, {"mood_valence", String.valueOf(d.moodValence())}})
                    if (Math.abs(pd.getDouble(k[0]) - Double.parseDouble(k[1])) > 1.5e-4) problems.add(where + ": " + k[0] + " " + pd.get(k[0]) + " vs " + k[1]);
                checked++;
            }
        }
        assertTrue(String.join("\n", problems), problems.isEmpty());
        assertEquals(1676, checked);
    }
}
