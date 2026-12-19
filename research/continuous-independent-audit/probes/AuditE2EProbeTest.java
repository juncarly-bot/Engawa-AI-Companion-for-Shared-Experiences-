package dev.muse.plus;

import android.content.Context;
import android.os.Looper;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/**
 * Independent Audit & QA probes for the two Phase 10 E2E items that the frozen End-to-End lab cannot
 * decide because its JVM host adapter hardcodes the pre-fix behavior:
 *
 *   E2E-001: the v3 autonomous path must consume a long-absence resume, deliver a reappearance
 *            feeling, and include recalled narrative memory in the note handed to the engine.
 *   E2E-003: a full delete-all must not be undone by a queued/delayed AutonomyHost save, and the
 *            in-process narrative state must not keep a resume that would revive deleted memory.
 *
 * These probes execute the product classes from the checked-out commit (MuseOverlay.onCreate,
 * private rememberFrame, AutonomyHost, Store.clearAll, LifeHost.reset, NarrativeMemory.clearAll).
 * Product sources are not modified; only this test file is added to a throw-away extraction of
 * engawa/. They are expected to fail on pre-fix 6091577 and pass on post-fix 10dacab / 7eb2ffc.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class AuditE2EProbeTest {
    private static final String WORK = "星降るアニメ 第3話";
    private static final long DAY = 24L * 3600L * 1000L;

    // ------------------------------------------------------------------ reflection helpers

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Object get(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    private static void set(Object target, String name, Object value) throws Exception {
        field(target.getClass(), name).set(target, value);
    }

    private static void setStatic(Class<?> type, String name, Object value) throws Exception {
        field(type, name).set(null, value);
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
    }

    private static Method declaredMethod(Class<?> type, String name, Class<?>... types) {
        try {
            Method m = type.getDeclaredMethod(name, types);
            m.setAccessible(true);
            return m;
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }

    // ------------------------------------------------------------------ fixtures

    /** A synthetic work graph saved with an old wall clock, an entity and an impression. */
    private static void seedLongAbsenceWork(Store store) throws Exception {
        NarrativeMemory.WorkRef ref = NarrativeMemory.ref(WORK);
        long oldWall = System.currentTimeMillis() - 15L * DAY;
        long pos = StoryGraph.position(3, 10_000);
        JSONObject graph = new JSONObject()
                .put("v", 1).put("key", ref.key()).put("title", ref.title())
                .put("next", 3).put("frontier", pos).put("current", pos).put("wall", oldWall)
                .put("pruned", 0).put("prov", 0).put("episodes", new JSONArray().put(3))
                .put("entities", new JSONArray().put(new JSONObject()
                        .put("id", 1).put("n", "カイ").put("q", "").put("a", new JSONArray())
                        .put("f", 0).put("p", false).put("d", false)))
                .put("facts", new JSONArray())
                .put("events", new JSONArray().put(new JSONObject()
                        .put("id", 2).put("k", "event").put("t", "カイが海辺で過去を語った")
                        .put("p", pos).put("w", oldWall).put("c", 0).put("i", 60).put("cf", 90)
                        .put("em", "").put("h", "").put("en", new JSONArray().put(1))
                        .put("dis", false).put("res", false)))
                .put("impressions", new JSONArray().put(new JSONObject().put("e", 1)
                        .put("v", new JSONArray().put(0.9).put(0.0).put(0.5).put(0.8).put(0.0).put(0.0).put(0.0))
                        .put("c", new JSONArray())));
        store.narrative().write("work:" + ref.key(), graph.toString());
        store.add("episode", "作品指定「" + WORK + "」 カイは海辺で過去を語った", "user", 5, 100);
    }

    /** A valid saved v3 engine whose lastT is advanced, so a post-clear save is not empty by itself. */
    private static String seededEngineState() throws Exception {
        AutonomyParityTest.load();
        AutonomyEngine.Model none = new AutonomyEngine.Model() {
            @Override public Reply think(JSONObject context, String model, boolean allowed) { return new Reply(null, false); }
            @Override public Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean allowed) { return new Reply(null, false); }
        };
        AutonomyEngine engine = AutonomyState.load(AutonomyParityTest.config(), none, null);
        assertNotNull("probe precondition: parity config must build an engine", engine);
        engine.lastT = 125.0;
        engine.lastSession = "audit-probe";
        String saved = AutonomyState.save(engine, new AutonomyState.Retention(true, true));
        assertFalse("probe precondition: seeded engine state must be non-empty", saved == null || saved.isEmpty());
        return saved;
    }

    private static AutonomyHost.Stage noStage() {
        return new AutonomyHost.Stage() {
            @Override public boolean mayCall() { return false; }
            @Override public void callStarted() {}
            @Override public void callFinished(boolean ok) {}
            @Override public void perform(AutonomyTypes.Decision decision, AutonomyBridge.Observation observation) {}
        };
    }

    private static void awaitEngine(AutonomyHost host) throws Exception {
        long deadline = System.currentTimeMillis() + 8_000;
        while (System.currentTimeMillis() < deadline) {
            if (get(host, "engine") != null) return;
            Thread.sleep(20);
        }
        fail("probe precondition: AutonomyHost engine did not load");
    }

    private static void awaitWorker(AutonomyHost host) throws Exception {
        ExecutorService worker = (ExecutorService) get(host, "worker");
        worker.awaitTermination(8, TimeUnit.SECONDS);
    }

    @Before public void resetProcessSingletons() throws Exception {
        setStatic(Store.class, "instance", null);
        setStatic(MuseOverlay.class, "active", null);
        setStatic(ScreenAccess.class, "active", null);
        LifeHost.reset();
    }

    private static Store freshStore(Context context) {
        Store store = Store.get(context);
        store.clearAll();
        return store;
    }

    // ------------------------------------------------------------------ E2E-001

    @Test public void e2e001_v3PathConsumesLongAbsenceResumeReappearanceAndRecall() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit()
                .putBoolean("observe", true)
                .putBoolean("narrativeMemory", true)
                .putBoolean("ordinaryApps", true)
                .putString("mode", "auto")
                .putString("workTitle", WORK)
                .commit();
        seedLongAbsenceWork(store);

        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            invoke(overlay, "render", new Class<?>[]{boolean.class}, false);
            ScreenAccess.active = Robolectric.buildService(ScreenAccess.class).get();
            assertTrue("probe precondition: observation must be eligible",
                    (Boolean) invoke(overlay, "eligible", new Class<?>[0]));

            NarrativeMemory narrative = (NarrativeMemory) get(overlay, "narrative");
            assertNotNull("probe precondition: narrative memory must be open", narrative);

            long now = System.currentTimeMillis();
            ScreenAccess.Frame frame = new ScreenAccess.Frame("com.example.video",
                    "カイが海辺に立っている 00:20 / 24:00", 0x5eedL, null, now, "",
                    VisualStats.Stats.EMPTY, ScreenChangeAnalyzer.Grid.EMPTY);

            invoke(overlay, "rememberFrame", new Class<?>[]{ScreenAccess.Frame.class}, frame);

            NarrativeMemory.Resume left = narrative.takeResume();
            assertNull("E2E-001: the v3 rememberFrame path must consume the long-absence resume; "
                    + "an unconsumed resume means the v3 path still bypasses v3StoryNote", left);

            String bubble = (String) get(overlay, "bubble");
            assertNotNull("E2E-001: the v3 path must deliver a resume line from memory", bubble);
            assertFalse("E2E-001: the v3 path must deliver a resume line from memory", bubble.isBlank());

            DecisionTrace trace = (DecisionTrace) get(overlay, "decisions");
            boolean resumeDecision = false;
            boolean reappearanceDecision = false;
            for (DecisionTrace.Entry entry : trace.latest(30)) {
                String rendered = String.valueOf(entry);
                if (rendered.contains("再開（v3経路）")) resumeDecision = true;
                if (rendered.contains("再登場（v3経路）")) reappearanceDecision = true;
            }
            assertTrue("E2E-001: the v3 path must record the resume decision", resumeDecision);
            assertTrue("E2E-001: the v3 path must record the reappearance feeling", reappearanceDecision);

            Method storyNote = declaredMethod(MuseOverlay.class, "v3StoryNote", ScreenAccess.Frame.class);
            assertNotNull("E2E-001: the v3 story note helper must exist and be wired into rememberFrame", storyNote);
            String note = (String) storyNote.invoke(overlay, frame);
            assertTrue("E2E-001: the v3 story note must contain recalled narrative memory: " + note,
                    note.contains("関連する物語記憶"));
            assertTrue("E2E-001: the recalled narrative must reach the engine note: " + note,
                    note.contains("カイが海辺で過去を語った"));
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) { }
            ScreenAccess.active = null;
        }
    }

    // ------------------------------------------------------------------ E2E-003

    @Test public void e2e003_fullWipeThenOverlayOnDestroyLeavesNoAutonomyState() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit()
                .putBoolean("narrativeMemory", true)
                .putBoolean("history", true)
                .putString("mode", "auto")
                .putString("workTitle", WORK)
                .commit();
        store.narrative().write(AutonomyHost.KEY, seededEngineState());

        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        AutonomyHost host = (AutonomyHost) get(overlay, "autonomy");
        assertNotNull("probe precondition: v3 host must be created", host);
        awaitEngine(host);

        // MainActivity.confirmDelete order: store.clearAll() -> LifeHost.reset() -> overlay.onDestroy().
        store.clearAll();
        LifeHost.reset();
        overlay.onDestroy();
        awaitWorker(host);

        assertNull("E2E-003: a full wipe followed by the asynchronous overlay onDestroy must not recreate "
                        + "autonomy:v3 (delayed-save revival)",
                store.narrative().read(AutonomyHost.KEY));
        assertFalse("E2E-003: no residual autonomy row may remain after delete-all",
                store.narrative().keys("").contains(AutonomyHost.KEY));
        assertTrue("E2E-003: memory rows must stay deleted", store.rows("memory", 100).isEmpty());
    }

    @Test public void e2e003_autonomyCloseAfterClearAllFailsClosedByEpoch() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit()
                .putBoolean("narrativeMemory", true)
                .putBoolean("history", true)
                .commit();
        store.narrative().write(AutonomyHost.KEY, seededEngineState());

        AutonomyHost host = new AutonomyHost(context, store, noStage());
        awaitEngine(host);
        assertNotNull("probe precondition: saved engine must be loaded", store.narrative().read(AutonomyHost.KEY));

        store.clearAll();
        host.close();
        awaitWorker(host);

        assertNull("E2E-003: close() after clearAll must fail closed instead of writing the old generation's state",
                store.narrative().read(AutonomyHost.KEY));
    }

    @Test public void e2e003_narrativeClearAllDropsPendingResumeAndRecall() throws Exception {
        MapPersistence persistence = new MapPersistence();
        NarrativeMemory memory = new NarrativeMemory(persistence);
        NarrativeMemory.WorkRef ref = NarrativeMemory.ref(WORK);
        long t0 = 1_700_000_000_000L;
        memory.bind(ref, "com.example.video", "動画", "00:10 / 24:00", t0);
        memory.bind(ref, "com.example.video", "動画", "00:20 / 24:00", t0 + 15L * DAY);
        memory.bind(ref, "com.example.video", "動画", "00:30 / 24:00", t0 + 30L * DAY);
        assertNotNull("probe precondition: long absence must queue a resume", memory.takeResume());
        memory.bind(ref, "com.example.video", "動画", "00:40 / 24:00", t0 + 45L * DAY);
        assertNotNull("probe precondition: a pending resume must exist before clearAll", memory.takeResume());

        JSONObject row = new JSONObject().put("id", 77).put("kind", "episode")
                .put("body", "作品指定「" + WORK + "」 カイは海辺で過去を語った")
                .put("source", "user").put("weight", 5).put("updated", t0)
                .put("confidence", 100).put("disabled", 0);
        memory.indexEntries(List.of(row));
        assertTrue("probe precondition: the recall index must contain the synthetic memory",
                memory.context("カイ 海辺", t0 + 46L * DAY, 800).text().contains("海辺"));

        // Leave a pending resume in place, then wipe exactly as the product does.
        memory.bind(ref, "com.example.video", "動画", "00:50 / 24:00", t0 + 60L * DAY);
        memory.clearAll();

        assertNull("E2E-003: clearAll must drop the pending resume that would revive deleted memory",
                memory.takeResume());
        assertTrue("E2E-003: clearAll must drop all works", memory.works().isEmpty());
        assertFalse("E2E-003: clearAll must drop the in-process recall index",
                memory.context("カイ 海辺", t0 + 61L * DAY, 800).text().contains("海辺"));
    }

    static final class MapPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String key : map.keySet()) if (key.startsWith(prefix)) out.add(key);
            return out;
        }
    }
}
