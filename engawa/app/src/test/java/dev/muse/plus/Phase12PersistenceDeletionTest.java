package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 persistence and deletion consistency across restart:
 * explicit preferences and adaptation (covered in PersonalAdaptationPhase12Test + device test),
 * opinion ledger (AutonomyState), past predictions, shared experiences and unresolved questions (NarrativeMemory),
 * and world-model predictions/foreshadowing (WorldModelSession). Work deletion and text deletion must remove
 * derived records and they must not reappear after reopening.
 */
public class Phase12PersistenceDeletionTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long HOUR = 3_600_000L;

    private static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> rows = new LinkedHashMap<>();
        @Override public String read(String key) { return rows.get(key); }
        @Override public void write(String key, String value) { rows.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { rows.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : rows.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    private static StoryNote note(String scene, List<String> people, int importance, String question, String foreshadow, String... claims) {
        try {
            JSONObject o = new JSONObject().put("scene", scene).put("people", new JSONArray(people)).put("importance", importance)
                    .put("question", question).put("foreshadow", foreshadow);
            JSONArray f = new JSONArray();
            for (String c : claims) {
                String[] p = c.split("\\|", -1);
                f.put(new JSONObject().put("s", p[0]).put("r", p[1]).put("o", p[2]).put("v", p[3]).put("status", p[4]));
            }
            return StoryNote.parse(o.put("facts", f));
        } catch (Exception e) { throw new AssertionError(e); }
    }

    @Test public void sharedExperiencePredictionsAndOpenQuestionsPersistThenDeleteWithWork() {
        MapStore store = new MapStore();
        NarrativeMemory memory = new NarrativeMemory(store);
        var ref = NarrativeMemory.ref("灯台の秘密");
        memory.bind(ref, "dev.muse.trial", "動画", "第1話 灯台", NOW);
        memory.apply(note("灯台の秘密 第1話 ミナが古い鍵を見つけた", List.of("ミナ"), 85,
                "灯台の鍵はどこにある？", "灯台の明かりの謎", "ミナ|持つ|鍵|古い鍵|observed"), "ミナ 鍵", 90, "curious", "", NOW);
        memory.save();
        var prediction = memory.predict("dev.muse.trial", new Predictions.Guess("ミナ", "扉を開ける", "第1話の鍵", 70),
                false, "灯台の秘密 第1話 鍵", "", NOW + 1000);
        assertNotNull("prediction created in work scope", prediction);
        assertEquals(Predictions.Status.OPEN, prediction.status);
        memory.save();

        // Restart: shared experience text, prediction ledger and unresolved questions/foreshadow remain.
        NarrativeMemory reopened = new NarrativeMemory(store);
        reopened.bind(ref, "dev.muse.trial", "動画", "第2話 灯台", NOW + HOUR);
        var graph = reopened.current();
        assertNotNull(graph);
        List<StoryGraph.Event> open = graph.open(Long.MAX_VALUE);
        assertTrue("unresolved question/foreshadow persisted: " + open.size(),
                open.stream().anyMatch(e -> e.kind.equals("question") || e.kind.equals("foreshadow")));
        assertTrue("past prediction persisted with work scope",
                reopened.predictions().all().stream().anyMatch(p -> p.expect.contains("扉を開ける") && p.scope.equals(ref.key())));
        var context = reopened.context("ミナ 鍵 灯台", NOW + 2 * HOUR, 700);
        assertTrue("shared experience memory persisted: " + context.text(),
                context.recalled().stream().anyMatch(line -> line.contains("鍵") || line.contains("灯台")));
        assertTrue("shared experience with key is surfaced in context", context.text().contains("鍵"));

        // Work deletion removes the work row, its prediction scope and its open questions; reopen stays clean.
        reopened.deleteWork(ref.key());
        reopened.save();
        NarrativeMemory afterDelete = new NarrativeMemory(store);
        afterDelete.bind(ref, "dev.muse.trial", "動画", "第3話", NOW + 3 * HOUR);
        assertTrue("deleted work returns empty graph", afterDelete.current() == null || afterDelete.current().events().isEmpty());
        assertTrue("deleted work predictions removed",
                afterDelete.predictions().all().stream().noneMatch(p -> p.scope.equals(ref.key())));
        assertTrue("deleted work open questions not recalled",
                afterDelete.context("灯台の鍵 ミナ", NOW + 3 * HOUR, 700).recalled().stream().noneMatch(l -> l.contains("灯台")));
        assertTrue("work narrative row removed from persistence", store.keys("work:" + ref.key()).isEmpty());

        // Other work survives a single-work delete; clearAll removes everything.
        var refB = NarrativeMemory.ref("時計台の物語");
        afterDelete.bind(refB, "dev.muse.trial", "動画", "第1話 時計台", NOW + 4 * HOUR);
        afterDelete.apply(note("時計台の物語 第1話 トウマが鐘を鳴らした", List.of("トウマ"), 80,
                "鐘はなぜ鳴った？", "", "トウマ|鳴らす|鐘|古い鐘|observed"), "トウマ 鐘", 85, "", "", NOW + 4 * HOUR);
        afterDelete.save();
        NarrativeMemory reopenedB = new NarrativeMemory(store);
        reopenedB.bind(refB, "dev.muse.trial", "動画", "第2話", NOW + 5 * HOUR);
        assertNotNull("unrelated work survives other work deletion", reopenedB.current());
        reopenedB.clearAll();
        NarrativeMemory afterClear = new NarrativeMemory(store);
        afterClear.bind(refB, "dev.muse.trial", "動画", "", NOW + 6 * HOUR);
        assertTrue("clearAll removes all narrative works",
                afterClear.current() == null || afterClear.current().events().isEmpty());
        assertTrue(afterClear.predictions().all().isEmpty());
    }

    @Test public void opinionLedgerPersistsAndIsPurgedOnWorkAndTextDeletion() throws Exception {
        AutonomyParityTest.load();
        var config = AutonomyParityTest.config();
        var model = new AutonomyEngine.Model() {
            @Override public Reply think(JSONObject c, String m, boolean a) { return new Reply(null, false); }
            @Override public Reply reflect(JSONArray n, JSONArray o, String m, boolean a) { return new Reply(null, false); }
        };
        var engine = new AutonomyEngine(config, model);
        engine.opinion.ingest(new AutonomyTypes.Evidence("work:灯台の秘密|関係", "ミナ", "ミナは戻る", 0.8, 0.9,
                "灯台の秘密の場面で見た", "direct", true, 0.9), 1000, "entry:1");
        engine.opinion.ingest(new AutonomyTypes.Evidence("work:時計台の物語|関係", "トウマ", "トウマは鐘を守る", 0.7, 0.85,
                "時計台の物語の場面で見た", "direct", true, 0.9), 1100, "entry:2");
        assertEquals(2, engine.opinion.activeList().size());
        String saved = AutonomyState.save(engine);
        var loaded = AutonomyState.load(config, null, saved);
        assertEquals("opinion ledger survives restart", 2, loaded.opinion.activeList().size());
        assertTrue(loaded.opinion.records.size() >= 2);
        assertTrue("ledger entries survive restart", loaded.opinion.ledger.values().stream().anyMatch(l -> !l.isEmpty()));

        // Work deletion purges its opinion records, active pointer and evidence ledger; the other work stays.
        AutonomyState.forgetWork(loaded, "灯台の秘密");
        assertTrue("deleted work opinion removed",
                loaded.opinion.activeList().stream().noneMatch(o -> (o.topicKey + " " + o.subject + " " + o.basis).contains("灯台の秘密")));
        assertTrue(loaded.opinion.records.stream().noneMatch(o -> (o.topicKey + " " + o.subject + " " + o.basis).contains("灯台の秘密")));
        assertTrue(loaded.opinion.ledger.keySet().stream().noneMatch(k -> k.contains("灯台の秘密")));
        assertTrue("other work opinion retained", loaded.opinion.activeList().stream().anyMatch(o -> o.subject.equals("トウマ")));
        String savedAfter = AutonomyState.save(loaded);
        var reloaded = AutonomyState.load(config, null, savedAfter);
        assertTrue("work deletion persists across restart",
                reloaded.opinion.records.stream().noneMatch(o -> o.topicKey.contains("灯台の秘密")));

        // Text deletion purges matching opinion/ledger entries too.
        AutonomyState.forgetText(reloaded, "トウマは鐘を守る");
        assertTrue("text-deleted opinion removed", reloaded.opinion.activeList().stream().noneMatch(o -> o.claim.contains("トウマは鐘を守る")));
        assertTrue(reloaded.opinion.ledger.keySet().stream().noneMatch(k -> k.contains("時計台の物語")));
        var afterText = AutonomyState.load(config, null, AutonomyState.save(reloaded));
        assertTrue("text deletion persists", afterText.opinion.activeList().isEmpty());
    }

    @Test public void predictionsForgetTextPurgesDerivedEvidenceAndPersists() {
        MapStore store = new MapStore();
        NarrativeMemory memory = new NarrativeMemory(store);
        var ref = NarrativeMemory.ref("灯台の秘密");
        memory.bind(ref, "dev.muse.phase12", "動画", "第1話", NOW);
        String body = "時計台の鐘が好き";
        memory.apply(note("灯台の秘密 第1話 ミナは「時計台の鐘が好き」と言った", List.of("ミナ"), 80,
                "", "", "ミナ|言う|時計台の鐘が好き|時計台の鐘が好き|observed"), "ミナ 時計台", 85, "curious", "", NOW);
        memory.save();
        var p = memory.predict("dev.muse.phase12", new Predictions.Guess("ミナ", "ミナは海へ旅立つ", body, 70),
                false, "灯台の秘密 第1話 ミナは「" + body + "」と言った", "", NOW + 1000);
        assertNotNull("prediction created", p);
        memory.save();
        assertNotNull("predictions row persisted", store.read("predictions"));
        NarrativeMemory.forgetStoredText(store, body);
        NarrativeMemory reopened = new NarrativeMemory(store);
        assertTrue("prediction quoting deleted text is purged", reopened.predictions().all().stream()
                .noneMatch(x -> x.basis.contains(body) || x.expect.contains("海へ旅立つ")));
        // Unrelated predictions are untouched.
        var other = memory.predict("dev.muse.phase12", new Predictions.Guess("ミナ", "扉を開ける", "第1話の鍵", 70),
                false, "灯台の秘密 第1話 鍵", "", NOW + 2000);
        assertNotNull(other);
        memory.save();
        NarrativeMemory.forgetStoredText(store, body);
        assertTrue("unrelated prediction retained", new NarrativeMemory(store).predictions().all().stream()
                .anyMatch(x -> x.expect.contains("扉を開ける")));
    }

    @Test public void worldModelPredictionsForeshadowAndBasisPersistAndForgetWithWork() {
        MapStore store = new MapStore();
        NarrativeMemory.Persistence persistence = new NarrativeMemory.Persistence() {
            @Override public String read(String key) { return store.read(key); }
            @Override public void write(String key, String value) { store.write(key, value); }
            @Override public void delete(String key) { store.delete(key); }
            @Override public List<String> keys(String prefix) { return store.keys(prefix); }
        };
        WorldModelSession world = new WorldModelSession(persistence);
        world.recordForeshadow("灯台の秘密 古い鍵の謎", NOW, List.of("object:鍵"));
        String pid = world.recordPrediction("engawa", "灯台の秘密 ミナは戻る", 0.72, NOW + HOUR, NOW, "灯台の秘密");
        world.resolvePrediction(pid, "灯台の秘密 ミナは戻る", true, NOW + 2000, "灯台の秘密");
        world.recordPrediction("engawa", "時計台の物語 鐘が鳴る", 0.7, NOW + HOUR, NOW, "時計台の物語");
        world.observeScreen(NOW + 3000, "dev.app", "動画", "灯台の秘密 ミナ", "灯台の秘密", List.of("ミナ"), List.of(), false);
        world.flush();

        WorldModelSession reopened = new WorldModelSession(persistence);
        assertTrue("world events persisted", reopened.eventCount() >= 5);
        assertTrue("foreshadow persists in prompt context", reopened.promptContext(NOW + 4000, NOW + 4000).contains("古い鍵の謎"));
        assertTrue("prediction ledger persists", reopened.model().prediction.predictions.values().stream()
                .anyMatch(p -> p.proposition.contains("時計台の物語 鐘が鳴る") && "open".equals(p.status)));
        assertEquals("consumed highlights not replayed after restart", 0, reopened.drainHighlights(NOW + 5000, NOW + 5000).size());

        assertTrue("work events/predictions/foreshadow forgotten", reopened.forgetWork("灯台の秘密") >= 3);
        reopened.flush();
        WorldModelSession afterForget = new WorldModelSession(persistence);
        String ctx = afterForget.promptContext(NOW + 6000, NOW + 6000);
        assertFalse("forgotten work foreshadow removed", ctx.contains("灯台の秘密"));
        assertTrue("other work prediction retained", ctx.contains("時計台の物語"));
        assertTrue("forgotten work prediction removed", afterForget.model().prediction.predictions.values().stream()
                .noneMatch(p -> p.proposition.contains("灯台の秘密")));
        // Pending highlights referring to the forgotten work are not delivered.
        assertTrue(afterForget.drainHighlights(NOW + 7000, NOW + 7000).stream().noneMatch(h -> h.summary.contains("灯台の秘密") || h.target.contains("灯台の秘密")));
    }
}
