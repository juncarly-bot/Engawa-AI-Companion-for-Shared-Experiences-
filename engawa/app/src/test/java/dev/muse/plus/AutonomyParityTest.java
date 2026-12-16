package dev.muse.plus;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.BeforeClass;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Python research engine v3 vs the Java port: same ticks, same initial state, same configuration
 * (results/v3_optimized_config.json) and the same model replies (recorded from the research client). The Java engine
 * must call the model at the same ticks with the same context and reach the same state and decisions.
 *
 * Fixture: src/test/resources/autonomy/parity.json.gz, written by research/autonomous-engine/scripts/export_android_parity.py
 * (4 synthetic datasets x 2 reply sources = 1,676 ticks).
 *
 * Tolerance: discrete outputs (action, reason, text, animation, emotion, intent, topic, ids, counts, flags) must be equal.
 * Continuous values may differ by {@link #TOL}: the hashed embedding is float32 and numpy sums in a different order, and
 * libm exp/pow may differ in the last bit; values rounded to 4 digits can then move by one unit (1e-4).
 */
public class AutonomyParityTest {
    static final double TOL = 1.5e-4;
    private static JSONObject fixture;

    @BeforeClass public static void load() throws Exception {
        try (InputStream in = new GZIPInputStream(AutonomyParityTest.class.getResourceAsStream("/autonomy/parity.json.gz"))) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            in.transferTo(out);
            fixture = new JSONObject(out.toString(StandardCharsets.UTF_8));
        }
    }

    static AutonomyConfig config() throws Exception {
        return AutonomyConfig.fromJson(fixture.getJSONObject("config"));
    }

    static List<String> strings(JSONArray a) {
        List<String> out = new ArrayList<>();
        for (int i = 0; a != null && i < a.length(); i++) out.add(a.optString(i));
        return out;
    }

    static Double nullable(JSONObject o, String k) throws Exception { return o.isNull(k) ? null : o.getDouble(k); }

    static AutonomyTypes.Tick tick(JSONObject t) throws Exception {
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
                nullable(t, "user_valence"), nullable(t, "user_arousal"), t.getString("user_directive"), t.getBoolean("preempted_during_latency"),
                t.getBoolean("media_dialogue"), t.getBoolean("tense"), t.getBoolean("external_transmission_allowed"),
                t.getBoolean("is_protected_screen"), strings(t.getJSONArray("entities")), strings(t.getJSONArray("topics")),
                t.getString("open_question"), t.getString("resolved_question"), ev);
    }

    /** Replays the recorded replies in order and checks that the engine asks for them at the same ticks. */
    static final class Replay implements AutonomyEngine.Model {
        final ArrayDeque<JSONObject> calls = new ArrayDeque<>();
        String where = "";
        final List<String> problems;
        Replay(List<String> problems) { this.problems = problems; }

        private JSONObject next(String task) throws Exception {
            JSONObject c = calls.pollFirst();
            if (c == null) { problems.add(where + ": unexpected " + task + " call"); return null; }
            if (!task.equals(c.getString("task"))) problems.add(where + ": expected " + c.getString("task") + " got " + task);
            return c;
        }

        @Override public Reply think(JSONObject context, String model, boolean allowed) {
            try { return thinkChecked(context, allowed); } catch (Exception e) { throw new IllegalStateException(e); }
        }

        @Override public Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean allowed) {
            try { return reflectChecked(nodes); } catch (Exception e) { throw new IllegalStateException(e); }
        }

        private Reply thinkChecked(JSONObject context, boolean allowed) throws Exception {
            JSONObject c = next("thought");
            if (c == null) return new Reply(null, false);
            if (c.getBoolean("allowed") != allowed) problems.add(where + ": thought allowed " + allowed);
            compareContext(c.getJSONObject("context"), context);
            return new Reply(c.getJSONObject("response"), c.getBoolean("called"));
        }

        private Reply reflectChecked(JSONArray nodes) throws Exception {
            JSONObject c = next("reflection");
            if (c == null) return new Reply(null, false);
            List<String> ids = new ArrayList<>();
            for (int i = 0; i < nodes.length(); i++) ids.add(nodes.getJSONObject(i).getString("node_id"));
            if (!ids.equals(strings(c.getJSONArray("node_ids")))) problems.add(where + ": reflection nodes " + ids + " vs " + c.getJSONArray("node_ids"));
            return new Reply(c.getJSONObject("response"), c.getBoolean("called"));
        }

        private void compareContext(JSONObject py, JSONObject java) throws Exception {
            for (String k : new String[]{"tick_id", "activity", "work", "observation", "audio", "dominant_cue", "open_question", "user_text",
                    "conversation_arc"})
                if (!py.optString(k).equals(java.optString(k))) problems.add(where + ": context " + k + " " + py.optString(k) + " | " + java.optString(k));
            for (String k : new String[]{"user_closure", "reunion"})
                if (py.optBoolean(k) != java.optBoolean(k)) problems.add(where + ": context " + k);
            for (String k : new String[]{"salience", "surprise", "momentum"})
                if (Math.abs(py.getDouble(k) - java.getDouble(k)) > .011) problems.add(where + ": context " + k + " " + py.get(k) + " | " + java.get(k));
            var pm = py.getJSONObject("mood"); var jm = java.getJSONObject("mood");
            if (Math.abs(pm.getDouble("v") - jm.getDouble("v")) > .011 || Math.abs(pm.getDouble("a") - jm.getDouble("a")) > .011)
                problems.add(where + ": context mood " + pm + " | " + jm);
            if (!ids(py.getJSONArray("recalled_memories"), "id").equals(ids(java.getJSONArray("recalled_memories"), "id")))
                problems.add(where + ": context recalled " + py.getJSONArray("recalled_memories") + " | " + java.getJSONArray("recalled_memories"));
            if (!ids(py.getJSONArray("active_opinions"), "topic_key").equals(ids(java.getJSONArray("active_opinions"), "topic_key")))
                problems.add(where + ": context opinions");
            if (py.isNull("user_pressure") != java.isNull("user_pressure")) problems.add(where + ": context pressure");
            if (py.isNull("recent_opinion_revision") != java.isNull("recent_opinion_revision")) problems.add(where + ": context revision");
        }

        private static List<String> ids(JSONArray a, String key) throws Exception {
            List<String> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) out.add(a.getJSONObject(i).getString(key));
            return out;
        }
    }

    private static void eq(List<String> problems, String where, String name, Object py, Object java) {
        if (!String.valueOf(py).equals(String.valueOf(java))) problems.add(where + ": " + name + " python=" + py + " java=" + java);
    }

    private static void near(List<String> problems, String where, String name, double py, double java) {
        if (Math.abs(py - java) > TOL) problems.add(where + ": " + name + " python=" + py + " java=" + java);
    }

    /** Runs one recorded run and returns all differences (empty when identical within tolerance). */
    static List<String> compare(JSONObject run) throws Exception { return compare(run, java.util.Set.of()); }

    /** restarts: tick indexes after which the engine is saved, discarded and restored into a new instance. */
    static List<String> compare(JSONObject run, java.util.Set<Integer> restarts) throws Exception {
        List<String> problems = new ArrayList<>();
        var replay = new Replay(problems);
        var engine = new AutonomyEngine(config(), replay);
        engine.memory.grounded = false; // research M10 as published (the Android deviation is tested in Phase8EvalTest)
        JSONArray ticks = run.getJSONArray("ticks");
        for (int i = 0; i < ticks.length(); i++) {
            JSONObject rec = ticks.getJSONObject(i);
            JSONObject t = rec.getJSONObject("tick");
            String where = run.getString("dataset") + "/" + run.getString("client") + "#" + i + " " + t.getString("tick_id");
            replay.where = where;
            JSONArray calls = rec.getJSONArray("llm");
            for (int k = 0; k < calls.length(); k++) replay.calls.add(calls.getJSONObject(k));
            List<AutonomyEngine.MemoryProbe> probes = new ArrayList<>();
            JSONArray mp = rec.getJSONArray("memory_probes");
            for (int k = 0; k < mp.length(); k++) {
                var p = mp.getJSONObject(k);
                probes.add(new AutonomyEngine.MemoryProbe(p.getString("probe_id"), p.getString("query"), strings(p.getJSONArray("expected_keywords")),
                        strings(p.optJSONArray("forbidden_keywords")), p.optString("work", ""), p.optInt("min_match", 1)));
            }
            var result = engine.step(tick(t), probes, strings(rec.getJSONArray("opinion_topics")));
            if (!replay.calls.isEmpty()) { problems.add(where + ": " + replay.calls.size() + " model calls not made"); replay.calls.clear(); }
            var d = result.decision();
            var pd = rec.getJSONObject("decision");
            var pk = rec.getJSONObject("packet");
            var p = result.packet();
            eq(problems, where, "cue", pk.getString("dominant_cue"), p.cue());
            eq(problems, where, "observation", pk.getString("observation_text"), p.observation());
            eq(problems, where, "meaningful", pk.getBoolean("is_meaningful"), p.meaningful());
            eq(problems, where, "hud", pk.getBoolean("is_hud_oscillation"), p.hudOscillation());
            eq(problems, where, "injection", pk.getBoolean("injection_detected"), p.injection());
            eq(problems, where, "burst", pk.getBoolean("burst_fired"), p.burstFired());
            eq(problems, where, "sceneCut", pk.getBoolean("is_scene_cut"), p.sceneCut());
            near(problems, where, "importance", pk.getDouble("importance"), p.importance());
            near(problems, where, "novelty", pk.getDouble("novelty"), p.novelty());
            near(problems, where, "surprise", pk.getDouble("surprise"), p.surprise());
            near(problems, where, "salience", pk.getDouble("salience"), p.salience());
            for (String k : new String[]{"action", "reason_code", "text", "emotion", "animation_id", "intent", "topic_key",
                    "conversation_arc", "opinion_topic_revised", "inner_thought"}) {
                Object java = switch (k) {
                    case "action" -> d.action(); case "reason_code" -> d.reasonCode(); case "text" -> d.text(); case "emotion" -> d.emotion();
                    case "animation_id" -> d.animation(); case "intent" -> d.intent(); case "topic_key" -> d.topicKey();
                    case "conversation_arc" -> d.arc(); case "opinion_topic_revised" -> d.opinionTopicRevised(); default -> d.innerThought();
                };
                eq(problems, where, k, pd.get(k), java);
            }
            eq(problems, where, "voice", pd.getBoolean("voice_allowed"), d.voiceAllowed());
            eq(problems, where, "staged", pd.getInt("staged_count"), d.stagedCount());
            eq(problems, where, "opinions", pd.getInt("active_opinions_count"), d.activeOpinions());
            eq(problems, where, "reflected", pd.getBoolean("reflection_triggered"), d.reflected());
            eq(problems, where, "revised", pd.getBoolean("opinion_revised"), d.opinionRevised());
            eq(problems, where, "apiSaved", pd.getBoolean("api_saved_by_local_gate"), d.apiSaved());
            eq(problems, where, "delegated", pd.getBoolean("delegated_to_deepseek"), d.delegated());
            eq(problems, where, "surfaced", pd.isNull("surfaced_topic_id") ? null : pd.getString("surfaced_topic_id"), d.surfacedTopicId());
            eq(problems, where, "memoryIds", strings(pd.getJSONArray("used_memory_ids")), d.usedMemoryIds());
            eq(problems, where, "recalled", strings(pd.getJSONArray("recalled_memory_texts")), d.recalled());
            near(problems, where, "think", pd.getDouble("think_strength"), d.thinkStrength());
            near(problems, where, "score", pd.getDouble("thought_score"), d.thoughtScore());
            near(problems, where, "momentum", pd.getDouble("momentum"), d.momentum());
            near(problems, where, "moodV", pd.getDouble("mood_valence"), d.moodValence());
            near(problems, where, "moodA", pd.getDouble("mood_arousal"), d.moodArousal());
            JSONArray pe = pd.getJSONArray("expression_candidates");
            eq(problems, where, "expressions", pe.length(), d.expressions().size());
            for (int k = 0; k < Math.min(pe.length(), d.expressions().size()); k++) {
                eq(problems, where, "expr" + k, pe.getJSONObject(k).getString("kind") + "/" + pe.getJSONObject(k).getString("animation_id"),
                        d.expressions().get(k).kind() + "/" + d.expressions().get(k).animation());
                near(problems, where, "exprScore" + k, pe.getJSONObject(k).getDouble("score"), d.expressions().get(k).score());
            }
            var pe2 = rec.getJSONObject("emotion");
            var s = engine.emotion.state;
            double[] java = {s.valence, s.arousal, s.moodValence, s.moodArousal, s.curiosity, s.affinity, s.expression, s.reflection,
                    s.serenity, s.fatigue, s.userDistress};
            String[] names = {"valence", "arousal", "mood_valence", "mood_arousal", "curiosity", "affinity", "expression", "reflection",
                    "serenity", "fatigue", "user_distress"};
            for (int k = 0; k < names.length; k++) near(problems, where, "emotion." + names[k], pe2.getDouble(names[k]), java[k]);
            var po = rec.getJSONObject("opinion_probes");
            for (var it = po.keys(); it.hasNext(); ) { String topic = it.next();
                var a = po.getJSONObject(topic); var b = result.opinionProbes().getJSONObject(topic);
                eq(problems, where, "opinion." + topic + ".sign", a.getInt("sign"), b.getInt("sign"));
                eq(problems, where, "opinion." + topic + ".has", a.getBoolean("has_opinion"), b.getBoolean("has_opinion"));
                near(problems, where, "opinion." + topic + ".stance", a.getDouble("stance"), b.getDouble("stance"));
                eq(problems, where, "opinion." + topic + ".revisions", a.optInt("revision_count"), b.optInt("revision_count"));
            }
            var pm = rec.getJSONObject("memory_probe_answers");
            for (var it = pm.keys(); it.hasNext(); ) { String id = it.next();
                var a = pm.getJSONObject(id); var b = result.memoryProbes().getJSONObject(id);
                eq(problems, where, "memory." + id + ".ok", a.getBoolean("ok"), b.getBoolean("ok"));
                eq(problems, where, "memory." + id + ".ids", strings(a.getJSONArray("recalled_ids")), strings(b.getJSONArray("recalled_ids")));
            }
            if (problems.size() > 40) break;
            if (restarts.contains(i)) {
                String saved = AutonomyState.save(engine);
                engine = new AutonomyEngine(config(), replay);
                engine.memory.grounded = false;
                if (!AutonomyState.restore(engine, saved)) problems.add(where + ": state could not be restored");
                if (!saved.equals(AutonomyState.save(engine))) problems.add(where + ": restored state differs when saved again");
            }
        }
        return problems;
    }

    @Test public void allRecordedRunsMatchThePythonResearchEngine() throws Exception {
        JSONArray runs = fixture.getJSONArray("runs");
        assertEquals(8, runs.length());
        List<String> all = new ArrayList<>();
        int ticks = 0;
        for (int i = 0; i < runs.length(); i++) {
            ticks += runs.getJSONObject(i).getJSONArray("ticks").length();
            var p = compare(runs.getJSONObject(i));
            all.addAll(p.subList(0, Math.min(15, p.size())));
        }
        assertEquals(1676, ticks);
        assertTrue(String.join("\n", all), all.isEmpty());
    }

    @Test public void configurationIsTheAdoptedV3File() throws Exception {
        var c = config();
        assertEquals(.4432, c.think_threshold, 0);
        assertEquals(.6515, c.speak_threshold, 0);
        assertEquals(20.0026, c.base_cooldown_sec, 0);
        // Unit tests run in the module directory; the app reads the same file from its assets.
        var asset = new JSONObject(new String(java.nio.file.Files.readAllBytes(
                java.nio.file.Path.of("src/main/assets/autonomy/v3_optimized_config.json")), StandardCharsets.UTF_8));
        var cfg = fixture.getJSONObject("config");
        assertEquals(cfg.length(), asset.length());
        for (var it = cfg.keys(); it.hasNext(); ) { String k = it.next(); assertEquals(k, String.valueOf(cfg.get(k)), String.valueOf(asset.get(k))); }
        var typo = new JSONObject().put("think_threshhold", .5);
        assertThrows(IllegalArgumentException.class, () -> AutonomyConfig.fromJson(typo));
    }

    @Test public void defaultCharacterPromptIsTheResearchPrefix() throws Exception {
        assertEquals(fixture.getString("prefix"), AutonomyPersona.prefix(CharacterProfile.ITAKO));
    }

    @Test public void tokensHashesAndEmbeddingsMatchPython() throws Exception {
        JSONArray samples = fixture.getJSONObject("vectors").getJSONArray("samples");
        for (int i = 0; i < samples.length(); i++) {
            var s = samples.getJSONObject(i);
            String text = s.getString("text");
            byte[] h = Blake2b.digest(text.getBytes(StandardCharsets.UTF_8), 8);
            StringBuilder hex = new StringBuilder();
            for (byte b : h) hex.append(String.format("%02x", b & 0xff));
            assertEquals(text, s.getString("blake2b"), hex.toString());
            if (!s.has("tokens")) continue;
            assertEquals(text, s.getString("md5"), AutonomyText.md5Hex(text));
            var tokens = new ArrayList<>(AutonomyText.tokens(text));
            tokens.sort(AutonomyText.CODE_POINT_ORDER);
            assertEquals(text, strings(s.getJSONArray("tokens")), tokens);
            assertEquals(text, strings(s.getJSONArray("token_list")), AutonomyText.tokenList(text));
            float[] v = AutonomyEmbedder.embed(text);
            JSONArray py = s.getJSONArray("embedding");
            for (int k = 0; k < v.length; k++) assertEquals(text + "[" + k + "]", py.getDouble(k), v[k], 1e-6);
        }
    }
}
