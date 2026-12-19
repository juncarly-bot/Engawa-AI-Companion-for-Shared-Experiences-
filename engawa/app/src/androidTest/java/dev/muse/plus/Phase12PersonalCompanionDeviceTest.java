package dev.muse.plus;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 12 on-device verification (Android framework SQLite + UI):
 * 1) opt-in personal adaptation persists across real database/pref restart, supports inspect/correct/hide/
 *    delete/pause/resume/erase/clearAll epoch guard, text and work deletion purge; silence is never learned;
 * 2) opinion ledger, past predictions, shared experiences/unresolved questions and world-model
 *    predictions/foreshadowing survive restart and are purged on work deletion, single-row deletion and clearAll;
 * 3) the existing profile tab exposes the concise adaptation card and sub-screen (no new settings tab/items).
 */
@RunWith(AndroidJUnit4.class)
public class Phase12PersonalCompanionDeviceTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final long HOUR = 3_600_000L;
    private Context context;
    private SharedPreferences prefs;
    private final List<String> dbs = new ArrayList<>();

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
    }

    @After public void tearDown() {
        prefs.edit().remove(AdaptiveProfile.PREF_ENABLED).putString("workTitle", "").apply();
        for (String name : dbs) {
            try { context.deleteDatabase(name); } catch (RuntimeException ignored) {}
        }
    }

    private String db(String tag) {
        String name = "phase12-" + tag + "-" + SystemClock.elapsedRealtimeNanos() + ".db";
        dbs.add(name);
        return name;
    }

    private static AdaptiveProfile.Item item(AdaptiveProfile p, String domain) {
        for (AdaptiveProfile.Item it : p.items()) if (it.domain().equals(domain)) return it;
        return null;
    }

    private static StoryNote note(String scene, List<String> people, int importance, String question, String foreshadow, String... claims)
            throws Exception {
        JSONObject o = new JSONObject().put("scene", scene).put("people", new JSONArray(people)).put("importance", importance)
                .put("question", question).put("foreshadow", foreshadow);
        JSONArray f = new JSONArray();
        for (String c : claims) {
            String[] p = c.split("\\|", -1);
            f.put(new JSONObject().put("s", p[0]).put("r", p[1]).put("o", p[2]).put("v", p[3]).put("status", p[4]));
        }
        o.put("facts", f);
        return StoryNote.parse(o);
    }

    @Test public void adaptationPersistsAcrossRealRestartAndSupportsCorrectionDeletePauseAndClear() throws Exception {
        prefs.edit().remove(AdaptiveProfile.PREF_ENABLED).putString("workTitle", "").apply();
        String name = db("adapt");
        Store store = new Store(context, name);
        AdaptiveProfile ap = store.adaptation();
        long t = NOW;
        // Default is opt-in off: neutral, no learning, no writes.
        assertFalse(ap.enabled());
        assertTrue(ap.summaryLine().contains("オフ"));
        assertEquals("", ap.toneHint());
        assertEquals(0, ap.observeUserMessage("音楽が好きです", t));
        assertNull("opt-in off stores nothing", store.narrative().read(AdaptiveProfile.KEY));

        ap.setEnabled(true, t);
        assertTrue(prefs.getBoolean(AdaptiveProfile.PREF_ENABLED, false));
        assertEquals(1, ap.observeUserMessage("音楽が好きです", t + 1));
        assertEquals(1, ap.observeUserMessage("説明は短くして", t + 2));
        // Silence / non-response / questions never become preference evidence.
        assertEquals(0, ap.observeUserMessage("", t + 3));
        assertEquals(0, ap.observeUserMessage("うん", t + 4));
        assertEquals(0, ap.observeUserMessage("音楽は好き？", t + 5));
        ap.observeSignal("topic:映画", "like", "nonresponse", 0.95, "沈黙", "", t + 6);
        ap.observeSignal(AdaptiveProfile.DOMAIN_FREQ, "high", "silence", 0.95, "沈黙", "", t + 7);
        AdaptiveProfile.Item music = item(ap, "topic:音楽");
        assertNotNull("explicit topic preference learned from chat", music);
        assertEquals("like", music.value());
        assertFalse("basis is retained for inspection", music.basis().isEmpty());
        assertNull("silence/non-response was not learned as a topic", item(ap, "topic:映画"));
        assertTrue("brief style hint active: " + ap.toneHint(), ap.toneHint().contains("説明は短く"));
        assertFalse("silence did not set frequency", ap.toneHint().contains("自発的な声かけ"));
        assertTrue(ap.summaryLine().contains("好み 1件"));
        assertNotNull("state persisted to narrative row", store.narrative().read(AdaptiveProfile.KEY));

        // Explicit frequency setting overrides learning and survives restart together with the learned topic.
        ap.setExplicit(AdaptiveProfile.DOMAIN_FREQ, "low", t + 8);
        ap.setExplicit(AdaptiveProfile.DOMAIN_FOCUS, "quiet", t + 9);
        assertTrue(ap.toneHint().contains("自発的な声かけは控えめ"));
        assertTrue(ap.toneHint().contains("集中中は静かに見守り"));
        store.close();

        // Restart 1: everything persisted in SQLite/prefs.
        Store reopened = new Store(context, name);
        AdaptiveProfile ap2 = reopened.adaptation();
        assertTrue("opt-in persists", ap2.enabled());
        assertFalse(ap2.paused());
        assertTrue("learned brief style persists: " + ap2.toneHint(), ap2.toneHint().contains("説明は短く"));
        assertTrue("explicit frequency persists", ap2.toneHint().contains("自発的な声かけは控えめ"));
        assertTrue("explicit focus persists", ap2.toneHint().contains("集中中は静かに見守り"));
        AdaptiveProfile.Item persistedMusic = item(ap2, "topic:音楽");
        assertNotNull("learned topic persists", persistedMusic);
        assertEquals("like", persistedMusic.value());
        assertFalse(persistedMusic.basis().isEmpty());
        assertTrue("explicit source shown", item(ap2, AdaptiveProfile.DOMAIN_FREQ).explicit());

        // Correction: explicit brief -> detailed overrides learned/explicit old value and persists.
        ap2.setExplicit(AdaptiveProfile.DOMAIN_DETAIL, "detailed", t + 20);
        assertTrue(ap2.toneHint().contains("やや詳しく"));
        assertFalse(ap2.toneHint().contains("説明は短く"));
        reopened.close();
        Store reopened2 = new Store(context, name);
        AdaptiveProfile ap3 = reopened2.adaptation();
        assertTrue("corrected explicit preference persists", ap3.toneHint().contains("やや詳しく"));

        // Pause: observations ignored while paused; state survives restart; resume works.
        ap3.pause(t + 30);
        assertTrue(ap3.paused());
        assertEquals(0, ap3.observeUserMessage("読書が好きです", t + 31));
        assertNull(item(ap3, "topic:読書"));
        reopened2.close();
        Store reopened3 = new Store(context, name);
        AdaptiveProfile ap4 = reopened3.adaptation();
        assertTrue("paused state persists", ap4.paused());
        assertTrue(ap4.summaryLine().contains("一時停止中"));
        ap4.resume(t + 40);
        assertFalse(ap4.paused());
        assertEquals(1, ap4.observeUserMessage("読書が好きです", t + 41));
        assertNotNull(item(ap4, "topic:読書"));

        // Delete a learned value: hidden from re-learning, stays gone after restart even if the user repeats it.
        ap4.delete("topic:音楽", null, t + 42);
        assertNull("deleted topic hidden from inspection", item(ap4, "topic:音楽"));
        assertEquals(1, ap4.observeUserMessage("音楽が好きです", t + 43));
        reopened3.close();
        Store reopened4 = new Store(context, name);
        AdaptiveProfile ap5 = reopened4.adaptation();
        assertNull("deleted value does not resurface after restart", item(ap5, "topic:音楽"));
        assertNotNull("other learned topic retained", item(ap5, "topic:読書"));

        // Work deletion purges the work's topic preference (and persists across restart).
        prefs.edit().putString("workTitle", "灯台の秘密").apply();
        assertEquals(1, ap5.observeUserMessage("灯台の秘密が好きです", t + 50));
        assertNotNull(item(ap5, "topic:灯台の秘密"));
        reopened4.deleteWorkEntries("灯台の秘密", "phase12-test-work");
        assertNull("work deletion removed its preference", item(ap5, "topic:灯台の秘密"));
        reopened4.close();
        Store reopened5 = new Store(context, name);
        AdaptiveProfile ap6 = reopened5.adaptation();
        assertNull("work-deleted preference stays gone after restart", item(ap6, "topic:灯台の秘密"));
        assertNotNull("unrelated learned topic survives work deletion", item(ap6, "topic:読書"));

        // Single memory row deletion purges a preference whose recorded basis repeats that row.
        prefs.edit().putString("workTitle", "").apply();
        String memoryBody = "時計台の鐘が好き";
        long rowId = reopened5.add("episode", memoryBody, "user", 3);
        assertTrue(rowId > 0);
        ap6.observeSignal("topic:時計台", "like", "direct", 0.95, memoryBody, "", t + 60);
        assertNotNull(item(ap6, "topic:時計台"));
        reopened5.delete(rowId);
        assertNull("text deletion removed derived preference", item(ap6, "topic:時計台"));
        reopened5.close();
        Store reopened6 = new Store(context, name);
        AdaptiveProfile ap7 = reopened6.adaptation();
        assertNull("text-deleted preference stays gone after restart", item(ap7, "topic:時計台"));
        assertNotNull("unrelated topic survives text deletion", item(ap7, "topic:読書"));

        // Erase all learned state: empty, persists after restart, opt-in flag itself stays as chosen.
        ap7.eraseAll(t + 70);
        assertEquals("", ap7.toneHint());
        assertNull(item(ap7, "topic:読書"));
        assertTrue("eraseAll removes the persisted row", store.narrative().read(AdaptiveProfile.KEY) == null);
        reopened6.close();
        Store reopened7 = new Store(context, name);
        AdaptiveProfile ap8 = reopened7.adaptation();
        assertTrue(reopened7.narrative().read(AdaptiveProfile.KEY) == null || ap8.toneHint().isEmpty());
        assertTrue("after erase all nothing learned", ap8.toneHint().isEmpty());

        // clearAll epoch: stale profile instance resets without resurrecting a row; new writes after clear succeed.
        // clearAll is a privacy reset: narrative rows, in-memory state and preferences (including opt-in) are erased.
        assertEquals(1, ap8.observeUserMessage("映画が好きです", t + 80));
        assertNotNull(item(ap8, "topic:映画"));
        reopened7.clearAll();
        AdaptiveProfile apAfterClear = reopened7.adaptation();
        assertFalse("clearAll resets the opt-in preference too", apAfterClear.enabled());
        assertTrue("clearAll leaves adaptation empty", apAfterClear.toneHint().isEmpty());
        assertNull(item(apAfterClear, "topic:映画"));
        assertNull("narrative row removed by clearAll", reopened7.narrative().read(AdaptiveProfile.KEY));
        assertEquals("no learning while opt-in was reset", 0, apAfterClear.observeUserMessage("映画が好きです", t + 81));
        apAfterClear.setEnabled(true, t + 82);
        assertEquals("writes after clearAll use the new epoch", 1, apAfterClear.observeUserMessage("映画が好きです", t + 83));
        assertNotNull(reopened7.narrative().read(AdaptiveProfile.KEY));
        reopened7.close();
    }

    @Test public void opinionLedgerWorldModelPredictionsAndNarrativePersistThenPurgeThroughStoreDeletion() throws Exception {
        String name = db("consistency");
        Store store = new Store(context, name);
        AutonomyConfig config = AutonomyHost.config(context);
        AutonomyEngine engine = new AutonomyEngine(config, null);
        engine.opinion.ingest(new AutonomyTypes.Evidence("work:灯台の秘密|関係", "ミナ", "ミナは戻る", 0.8, 0.9,
                "灯台の秘密の場面で見た", "direct", true, 0.9), NOW, "entry:1");
        engine.opinion.ingest(new AutonomyTypes.Evidence("work:時計台の物語|関係", "トウマ", "トウマは鐘を守る", 0.7, 0.85,
                "時計台の物語の場面で見た", "direct", true, 0.9), NOW + 100, "entry:2");
        assertEquals(2, engine.opinion.activeList().size());
        String savedAutonomy = AutonomyState.save(engine);
        store.narrative().write(AutonomyHost.KEY, savedAutonomy);
        assertTrue("opinion records serialized", savedAutonomy.contains("ミナ"));

        NarrativeMemory memory = new NarrativeMemory(store.narrative());
        var ref = NarrativeMemory.ref("灯台の秘密");
        memory.bind(ref, "dev.muse.phase12", "動画", "第1話 灯台", NOW);
        memory.apply(note("灯台の秘密 第1話 ミナが古い鍵を見つけた", List.of("ミナ"), 85,
                "灯台の鍵はどこにある？", "灯台の明かりの謎", "ミナ|持つ|鍵|古い鍵|observed"), "ミナ 鍵", 90, "curious", "", NOW);
        memory.save();
        var prediction = memory.predict("dev.muse.phase12", new Predictions.Guess("ミナ", "扉を開ける", "第1話の鍵", 70),
                false, "灯台の秘密 第1話 鍵", "", NOW + 1000);
        assertNotNull(prediction);
        memory.save();

        WorldModelSession world = new WorldModelSession(store.narrative());
        world.recordForeshadow("灯台の秘密 古い鍵の謎", NOW, List.of("object:鍵"));
        String pid = world.recordPrediction("engawa", "灯台の秘密 ミナは戻る", 0.72, NOW + HOUR, NOW, "灯台の秘密");
        world.resolvePrediction(pid, "灯台の秘密 ミナは戻る", true, NOW + 2000, "灯台の秘密");
        world.recordPrediction("engawa", "時計台の物語 鐘が鳴る", 0.7, NOW + HOUR, NOW, "時計台の物語");
        world.observeScreen(NOW + 3000, "dev.muse.phase12", "動画", "灯台の秘密 ミナ", "灯台の秘密", List.of("ミナ"), List.of(), false);
        world.flush();
        store.close();

        // Restart: opinion ledger, predictions, shared experiences, unresolved question/foreshadow and world model persist.
        Store reopened = new Store(context, name);
        String loadedAutonomy = reopened.narrative().read(AutonomyHost.KEY);
        assertNotNull(loadedAutonomy);
        AutonomyEngine loadedEngine = AutonomyState.load(config, null, loadedAutonomy);
        assertEquals("opinions survive restart", 2, loadedEngine.opinion.activeList().size());
        assertTrue("ledger survives restart", loadedEngine.opinion.ledger.values().stream().anyMatch(l -> !l.isEmpty()));
        NarrativeMemory reopenedMemory = new NarrativeMemory(reopened.narrative());
        reopenedMemory.bind(ref, "dev.muse.phase12", "動画", "第2話 灯台", NOW + 2 * HOUR);
        assertNotNull("shared experience narrative graph survives restart", reopenedMemory.current());
        assertTrue("unresolved question/foreshadow survives restart", reopenedMemory.current().open(Long.MAX_VALUE).size() > 0);
        assertTrue("past prediction survives restart",
                reopenedMemory.predictions().all().stream().anyMatch(p -> p.expect.contains("扉を開ける") && p.scope.equals(ref.key())));
        assertTrue("shared experience recall survives restart",
                reopenedMemory.context("ミナ 鍵 灯台", NOW + 2 * HOUR, 700).text().contains("鍵"));
        WorldModelSession reopenedWorld = new WorldModelSession(reopened.narrative());
        assertTrue("world model events persist", reopenedWorld.eventCount() >= 5);
        assertTrue("world foreshadow persists", reopenedWorld.promptContext(NOW + 4000, NOW + 4000).contains("古い鍵の謎"));
        assertTrue("world prediction ledger persists", reopenedWorld.model().prediction.predictions.values().stream()
                .anyMatch(p -> p.proposition.contains("時計台の物語 鐘が鳴る") && "open".equals(p.status)));
        reopened.close();

        // Work deletion via the same sequence as the UI: NarrativeMemory.deleteWork + Store.deleteWorkEntries.
        Store reopened2 = new Store(context, name);
        NarrativeMemory beforeDelete = new NarrativeMemory(reopened2.narrative());
        beforeDelete.deleteWork(ref.key());
        reopened2.deleteWorkEntries("灯台の秘密", ref.key());
        reopened2.close();

        // After restart: deleted work's opinions/ledger, predictions, world events and memories are all gone; other work stays.
        Store reopened3 = new Store(context, name);
        AutonomyEngine afterWorkDelete = AutonomyState.load(config, null, reopened3.narrative().read(AutonomyHost.KEY));
        assertTrue("deleted work opinion removed from stored ledger",
                afterWorkDelete.opinion.records.stream().noneMatch(o -> (o.topicKey + " " + o.subject + " " + o.claim + " " + o.basis).contains("灯台の秘密") || o.subject.equals("ミナ")));
        assertTrue("deleted work active opinion removed", afterWorkDelete.opinion.activeList().stream().noneMatch(o -> o.subject.equals("ミナ")));
        assertTrue("deleted work ledger entries removed", afterWorkDelete.opinion.ledger.keySet().stream().noneMatch(k -> k.contains("灯台の秘密")));
        assertTrue("unrelated work opinion survives", afterWorkDelete.opinion.activeList().stream().anyMatch(o -> o.subject.equals("トウマ")));
        NarrativeMemory afterWorkMemory = new NarrativeMemory(reopened3.narrative());
        assertTrue("deleted work predictions removed",
                afterWorkMemory.predictions().all().stream().noneMatch(p -> p.scope.equals(ref.key()) || p.expect.contains("扉を開ける")));
        afterWorkMemory.bind(ref, "dev.muse.phase12", "動画", "第3話", NOW + 5 * HOUR);
        assertTrue("deleted work graph absent", afterWorkMemory.current() == null || afterWorkMemory.current().events().isEmpty());
        assertTrue("deleted work narrative recall absent",
                afterWorkMemory.context("灯台の鍵 ミナ", NOW + 5 * HOUR, 700).recalled().stream().noneMatch(l -> l.contains("灯台")));
        WorldModelSession afterWorkWorld = new WorldModelSession(reopened3.narrative());
        String worldCtx = afterWorkWorld.promptContext(NOW + 5000, NOW + 5000);
        assertFalse("deleted work world foreshadow/events removed", worldCtx.contains("灯台の秘密"));
        assertTrue("unrelated work world prediction retained", worldCtx.contains("時計台の物語"));
        assertTrue("deleted work world prediction removed", afterWorkWorld.model().prediction.predictions.values().stream()
                .noneMatch(p -> p.proposition.contains("灯台の秘密")));

        // Single-row text deletion: opinions, predictions and world entries repeating the deleted row are purged and stay gone.
        String rowBody = "時計台の物語 トウマは古い鐘を守る";
        long rowId = reopened3.add("episode", rowBody, "user", 4);
        assertTrue(rowId > 0);
        AutonomyEngine addEngine = AutonomyState.load(config, null, reopened3.narrative().read(AutonomyHost.KEY));
        addEngine.opinion.ingest(new AutonomyTypes.Evidence("work:時計台の物語|関係", "トウマ", "トウマは古い鐘を守る", 0.75, 0.88,
                "時計台の物語の場面で見た", "direct", true, 0.9), NOW + 6000, "entry:3");
        reopened3.narrative().write(AutonomyHost.KEY, AutonomyState.save(addEngine));
        NarrativeMemory addMemory = new NarrativeMemory(reopened3.narrative());
        var refB = NarrativeMemory.ref("時計台の物語");
        addMemory.bind(refB, "dev.muse.phase12", "動画", "第1話 " + rowBody, NOW + 6500);
        addMemory.apply(note("時計台の物語 第1話 " + rowBody, List.of("トウマ"), 80, "", "",
                "トウマ|守る|古い鐘|古い鐘|observed"), "トウマ 古い鐘", 85, "curious", "", NOW + 6500);
        assertNotNull("prediction quoting the memory row is created",
                addMemory.predict("dev.muse.phase12", new Predictions.Guess("トウマ", "トウマは旅に出る", rowBody, 70),
                        false, "時計台の物語 第1話 " + rowBody, "", NOW + 7000));
        addMemory.save();
        WorldModelSession addWorld = new WorldModelSession(reopened3.narrative());
        addWorld.recordPrediction("engawa", "時計台の物語 トウマは古い鐘を守る", 0.7, NOW + HOUR, NOW + 8000, "時計台の物語");
        addWorld.flush();
        reopened3.delete(rowId);
        reopened3.close();

        Store reopened4 = new Store(context, name);
        AutonomyEngine afterTextDelete = AutonomyState.load(config, null, reopened4.narrative().read(AutonomyHost.KEY));
        assertTrue("text-deleted opinion removed from persisted ledger",
                afterTextDelete.opinion.activeList().stream().noneMatch(o -> o.claim.contains("トウマは古い鐘を守る")));
        assertTrue("text-deleted opinion ledger entry removed",
                afterTextDelete.opinion.ledger.keySet().stream().noneMatch(k -> k.contains("時計台の物語")));
        NarrativeMemory afterTextMemory = new NarrativeMemory(reopened4.narrative());
        assertTrue("text-deleted prediction evidence removed",
                afterTextMemory.predictions().all().stream().noneMatch(p -> p.basis.contains(rowBody) || p.expect.contains("旅に出る")));
        WorldModelSession afterTextWorld = new WorldModelSession(reopened4.narrative());
        assertTrue("text-deleted world prediction removed", afterTextWorld.model().prediction.predictions.values().stream()
                .noneMatch(p -> p.proposition.contains("トウマは古い鐘を守る")));

        // clearAll wipes every persisted row (autonomy/world/narrative).
        reopened4.clearAll();
        assertNull(reopened4.narrative().read(AutonomyHost.KEY));
        assertNull(reopened4.narrative().read(WorldModelSession.KEY));
        assertNull(reopened4.narrative().read("predictions"));
        assertTrue(reopened4.narrative().keys("work:").isEmpty());
        reopened4.close();
    }

    @Test public void profileTabAdaptationUiInspectsCorrectsPausesAndTurnsOffWithoutNewSettings() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Store real = Store.get(context);
        String oldStorage = real.narrative().read(AdaptiveProfile.KEY);
        boolean oldEnabled = real.prefs.getBoolean(AdaptiveProfile.PREF_ENABLED, false);
        AdaptiveProfile ap = real.adaptation();
        ap.eraseAll(NOW);
        ap.setEnabled(false, NOW);
        Activity activity = instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            instrumentation.runOnMainSync(() -> {
                var root = activity.getWindow().getDecorView();
                click(root, "人物");
                assertNotNull("profile tab keeps existing sections", find(root, "プロフィール・話し方を整える"));
                assertNotNull("adaptation card shown in profile tab", find(root, "あなたに合わせた接し方"));
                assertNotNull("opt-in button shown while default off", find(root, "個人適応をオンにする"));
                click(root, "個人適応をオンにする");
                root = activity.getWindow().getDecorView();
                assertNotNull("card switches to inspect/correct action after opt-in", find(root, "学習内容を確認・訂正"));
                click(root, "学習内容を確認・訂正");
                root = activity.getWindow().getDecorView();
                assertNotNull("settings sub-screen title", find(root, "端末内で学んだ接し方"));
                assertNotNull(find(root, "学習を一時停止する"));
                assertNotNull(find(root, "個人適応をオフにする"));
                assertNotNull(find(root, "学習内容をすべて消す"));
                assertNotNull(find(root, "話す頻度"));
                assertNotNull(find(root, "説明の詳しさ"));
                assertNotNull(find(root, "集中時の接し方"));
                assertNotNull(find(root, "好き・苦手（根拠つき）"));
                assertNotNull(find(root, "人物に戻る"));
                assertNotNull("add-topic control present", find(root, "話題の好みを明示的に追加"));
                // Correct the explanation style explicitly from the sub-screen.
                click(root, "簡潔");
                root = activity.getWindow().getDecorView();
                assertNotNull("explicit correction shown inline", find(root, "いま: 簡潔（明示）"));
                assertNotNull("explicit reset-to-learning control shown", find(root, "明示設定を解除して自動学習に戻す"));
                // Pause / resume from UI.
                click(root, "学習を一時停止する");
                root = activity.getWindow().getDecorView();
                assertNotNull("paused state explained", find(root, "学習を一時停止中です"));
                assertNotNull("resume control shown", find(root, "学習を再開する"));
                click(root, "学習を再開する");
                root = activity.getWindow().getDecorView();
                assertNotNull("pause control restored", find(root, "学習を一時停止する"));
                // Turn adaptation off: card returns to opt-in state with neutral summary.
                click(root, "個人適応をオフにする");
                root = activity.getWindow().getDecorView();
                assertNotNull("off card restored", find(root, "個人適応をオンにする"));
                assertNotNull("neutral summary shown", find(root, "オフ（学習も個別調整も行いません）"));
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
            AdaptiveProfile reset = real.adaptation();
            reset.eraseAll(System.currentTimeMillis());
            reset.setEnabled(oldEnabled, System.currentTimeMillis());
            prefs.edit().putBoolean(AdaptiveProfile.PREF_ENABLED, oldEnabled).apply();
            if (oldStorage != null) real.narrative().write(AdaptiveProfile.KEY, oldStorage);
            else real.narrative().delete(AdaptiveProfile.KEY);
        }
    }

    // ------------------------------------------------------------------ view helpers (same convention as ActivityTest)

    static void click(View root, String text) {
        Button found = findButton(root, text);
        assertNotNull("Missing button: " + text, found);
        assertTrue(found.performClick());
    }

    private static Button findButton(View view, String text) {
        if (view instanceof Button button && button.getText().toString().equals(text)) return button;
        if (view instanceof ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                Button found = findButton(box.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View find(View view, String text) {
        if (view instanceof TextView label && label.getText().toString().contains(text)) return view;
        if (view instanceof ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                View result = find(box.getChildAt(i), text);
                if (result != null) return result;
            }
        }
        return null;
    }
}
