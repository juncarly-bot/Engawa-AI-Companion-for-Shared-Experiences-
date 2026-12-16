package dev.muse.plus;

import android.Manifest;
import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

/**
 * Upgrade check, new side. Run only by ci/check-upgrade.sh (excluded from the regular device suite), after the
 * published 0.5.1-preview APK wrote its own data with ci/upgrade/SeedFrom051.java into files/upgrade-051/.
 * The argument upgradeStage selects the step:
 * <ul>
 * <li>updated: installed over 0.5.1 with the same key; data, settings, permissions, budget, device-only mode.</li>
 * <li>restarted: after a force stop; the persona state written in "updated" is read back unchanged.</li>
 * <li>reinstalled: after uninstalling and installing 0.6 fresh (the path for users whose 0.5.1 has another key);
 *     the JSON exported by 0.5.1 is imported.</li>
 * </ul>
 */
@RunWith(AndroidJUnit4.class)
public final class UpgradeFrom051Test {
    /** Keys the 0.6 start is meant to change; every other 0.5.1 setting must stay exactly as it was. */
    private static final List<String> CHANGED_BY_DESIGN = List.of("mode", "settingsSchemaVersion", "lifeState", "moodUpdated", "miru_updated");

    private Instrumentation instrumentation;
    private Context context;
    private File dir;
    private String stage;

    @Before public void setUp() {
        instrumentation = InstrumentationRegistry.getInstrumentation();
        context = instrumentation.getTargetContext().getApplicationContext();
        dir = new File(context.getFilesDir(), "upgrade-051");
        stage = InstrumentationRegistry.getArguments().getString("upgradeStage", "");
    }

    @Test public void updatedOver051() throws Exception {
        assumeTrue("ci/check-upgrade.sh only", "updated".equals(stage));
        SharedPreferences prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
        JSONObject oldPrefs = read("prefs.json");

        // 1. The update itself keeps every byte: settings, memories, chat lines, works and diary, before 0.6 code runs.
        assertEquals("embedded", prefs.getString("mode", ""));
        assertEquals("every 0.5.1 setting survives the update", describe(oldPrefs), describe(snapshot(prefs)));
        Store store = Store.get(context);
        assertEquals(canonicalRows(new JSONArray(text("entries.json"))), canonicalRows(new JSONArray(store.rows(null, 10000))));
        assertEquals(text("narrative.json"), narrativeRows(store).toString());
        File weights = new File(RetiredModels.directory(context.getNoBackupFilesDir()), "qwen3-vl-2b-q4/weights.gguf");
        assertTrue(weights.isFile());

        // 2. First start of 0.6, as the user opens it.
        Activity activity = instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        try {
            assertTrue("the retired-model question is shown", waitForText("端末内AIモデルを削除しますか？", 15_000));
            assertTrue(waitForText("「端末内のみ」に切り替えました", 2_000));
        } finally {
            instrumentation.runOnMainSync(activity::finish);
            instrumentation.waitForIdleSync();
        }
        assertEquals(Ai.DEVICE, prefs.getString("mode", ""));
        assertTrue(prefs.getBoolean(SettingsMigration.KEY_RETIRED_MODEL, false));
        assertTrue("nothing is deleted without the user's answer", weights.isFile());
        assertTrue(RetiredModels.size(RetiredModels.directory(context.getNoBackupFilesDir())) >= 4096);
        JSONObject now = snapshot(prefs);
        for (Iterator<String> keys = oldPrefs.keys(); keys.hasNext(); ) {
            String key = keys.next();
            // The life routine and mood move on by themselves once the app runs; their carry-over is checked in step 1.
            if (CHANGED_BY_DESIGN.contains(key) || key.startsWith("mood_") || key.startsWith("miru_")) continue;
            assertEquals("setting " + key, oldPrefs.getJSONObject(key).toString(), now.optJSONObject(key) == null ? "missing" : now.getJSONObject(key).toString());
        }
        assertFalse(prefs.getString("lifeState", "").isEmpty());

        // 3. Permissions and privacy choices: nothing granted is lost, nothing refused is turned on.
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.RECORD_AUDIO));
        assertEquals(PackageManager.PERMISSION_GRANTED, context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS));
        assertTrue(Settings.canDrawOverlays(context));
        String services = Settings.Secure.getString(context.getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        assertTrue(services, services != null && services.contains("dev.muse.plus/"));
        assertTrue(store.flag("observe"));
        assertEquals("com.example.game", store.text("allow", ""));
        assertFalse(store.flag("ordinaryApps"));
        for (String off : List.of("shareContext", "deepseekImages", "observeVision", "offline"))
            assertFalse(off + " stays off", store.flag(off));
        assertFalse(AutonomyHost.cloudAllowed(store));

        // 4. Budget: the caps and this month's 0.5.1 spending carry over; the month total is not spread over days.
        assertEquals(50, store.number("dailyBudgetCents", -1));
        assertEquals(700, store.number("monthlyBudgetCents", -1));
        long monthly = prefs.getLong("usageMonthly", -1);
        assertEquals(oldPrefs.getJSONObject("usageMonthly").getString("v"), Long.toString(monthly));
        store.usageBaseline();
        ApiUsage.Legacy legacy = store.usageLegacy();
        assertNotNull(legacy);
        assertEquals(12000, legacy.input());
        assertEquals(800, legacy.output());
        assertEquals(9000, legacy.hits());
        String month = YearMonth.now().toString();
        var view = ApiUsage.summarize(YearMonth.now(), store.usageRows(month), LocalDate.now(), legacy, store.usageLogSince());
        assertEquals(0, view.calls());
        assertTrue(view.totalYen() > 0);
        assertEquals(0.0, view.days().stream().mapToDouble(ApiUsage.Day::yen).sum(), 0);
        store.prefs.edit().putInt("dailyBudgetCents", 0).commit();
        assertFalse("a cap of 0 stops calls", new UsageBudget(store).reserve(100, 10, true));
        store.prefs.edit().putInt("dailyBudgetCents", 50).commit();
        var unsent = new UsageBudget(store);
        assertTrue(unsent.reserve(100, 10, true));
        unsent.settle(null, false, false, ApiUsage.CHAT, "deepseek-flash");
        assertEquals(monthly, prefs.getLong("usageMonthly", -1));
        assertTrue(store.usageRows(month).isEmpty());

        // 5. Device-only: a conversation request fails on the device with the explanation and nothing is attempted.
        var failure = new AtomicReference<String>();
        var done = new CountDownLatch(1);
        instrumentation.runOnMainSync(() -> {
            var job = Ai.run(store, new Ai.Request("chat", "こんにちは", "", "", "", ApiUsage.CHAT), p -> {},
                    ok -> done.countDown(), error -> { failure.set(error); done.countDown(); });
            if (job == null) done.countDown();
        });
        assertTrue(done.await(20, TimeUnit.SECONDS));
        assertEquals(Ai.DEVICE_ONLY, failure.get());
        assertTrue(store.usageRows(month).isEmpty());
        assertEquals(monthly, prefs.getLong("usageMonthly", -1));

        // 6. The v3 persona runs on the device and saves its state; "restarted" reads it after a force stop.
        String saved = runPersona(store, 14);
        assertNotNull(saved);
        write("autonomy.json", saved);
        write("summary.txt", summary(store));
        write("life.json", lifeAndMood(prefs).toString());
        assertTrue(store.usageRows(month).isEmpty());
        write("done-updated", "ok");
    }

    @Test public void restartedAfterForceStop() throws Exception {
        assumeTrue("ci/check-upgrade.sh only", "restarted".equals(stage));
        Store store = Store.get(context);
        String saved = store.narrative().read(AutonomyHost.KEY);
        assertEquals("the persona state is read back unchanged", text("autonomy.json"), saved);
        var engine = AutonomyState.load(AutonomyHost.config(context), null, saved);
        assertEquals("loading and saving again is lossless", saved, AutonomyState.save(engine, AutonomyHost.retention(store)));
        assertEquals(text("summary.txt"), summary(store));
        assertEquals(text("life.json"), lifeAndMood(context.getSharedPreferences("muse", Context.MODE_PRIVATE)).toString());
        assertEquals(Ai.DEVICE, store.text("mode", ""));
        // It keeps going from there.
        assertNotEquals(saved, runPersona(store, 6));
        write("done-restarted", "ok");
    }

    @Test public void reinstalledAndImported051Export() throws Exception {
        assumeTrue("ci/check-upgrade.sh only", "reinstalled".equals(stage));
        Store store = Store.get(context);
        assertTrue("a fresh install starts empty", store.rows(null, 10).isEmpty());
        String exported = text("export.json");
        store.importMemories(exported);
        assertEquals(memoryFields(new JSONArray(exported)), memoryFields(new JSONArray(store.exportMemories())));
        store.importMemories(exported);
        assertEquals("importing twice does not duplicate", new JSONArray(exported).length(), store.rows("memory", 10000).size());
        // What the JSON does not carry (documented in SIGNING.md): chat lines, works, diary, persona and settings.
        assertTrue(store.rows("chat", 10).isEmpty());
        assertNull(store.narrative().read("work:upgrade-check"));
        assertNull(store.narrative().read("diary:2026-12-14"));
        write("done-reinstalled", "ok");
    }

    // ---------------------------------------------------------------- helpers

    private String runPersona(Store store, int frames) throws Exception {
        var called = new java.util.concurrent.atomic.AtomicBoolean();
        var sink = new AutonomyHost.Stage() {
            @Override public boolean mayCall() { return true; }
            @Override public void callStarted() { called.set(true); }
            @Override public void callFinished(boolean ok) {}
            @Override public void perform(AutonomyTypes.Decision decision, AutonomyBridge.Observation observation) {}
        };
        String before = store.narrative().read(AutonomyHost.KEY);
        var host = new AutonomyHost[1];
        instrumentation.runOnMainSync(() -> host[0] = new AutonomyHost(context, store, sink));
        long wall = System.currentTimeMillis();
        String[] lines = {"灯台の島 ボス戦 開始", "HP 120/300 回避！", "逆転 勝利！ ステージクリア", "灯台守の孫が手紙を見つけた"};
        for (int i = 0; i < frames; i++) {
            var o = new AutonomyBridge.Observation(wall + i * 20_000L, 20, "com.example.game", "灯台の島", "ゲーム",
                    lines[i % lines.length], "", 0x1000L + i, List.of(new AutonomyTypes.AudioEvent("歓声", i % 3 == 2 ? .9 : .2, 1.0)),
                    "", false, false, i % 4 == 1, true, List.of("灯台守"), "");
            host[0].observe(o, "");
            SystemClock.sleep(250);
        }
        host[0].close();
        long deadline = SystemClock.uptimeMillis() + 15_000;
        String saved;
        do {
            SystemClock.sleep(100);
            saved = store.narrative().read(AutonomyHost.KEY);
        } while ((saved == null || saved.equals(before)) && SystemClock.uptimeMillis() < deadline);
        assertFalse("device-only must not call a model", called.get());
        return saved;
    }

    private String summary(Store store) throws Exception {
        var host = new AutonomyHost[1];
        var out = new AtomicReference<String>();
        var done = new CountDownLatch(1);
        var quiet = new AutonomyHost.Stage() {
            @Override public boolean mayCall() { return false; }
            @Override public void callStarted() {}
            @Override public void callFinished(boolean ok) {}
            @Override public void perform(AutonomyTypes.Decision d, AutonomyBridge.Observation o) {}
        };
        instrumentation.runOnMainSync(() -> host[0] = new AutonomyHost(context, store, quiet));
        host[0].summary(text -> { out.set(text); done.countDown(); });
        assertTrue(done.await(15, TimeUnit.SECONDS));
        // Not closed: closing saves, and this host only reads.
        return out.get();
    }

    private static JSONObject lifeAndMood(SharedPreferences prefs) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : new TreeMap<>(prefs.getAll()).entrySet())
            if (e.getKey().equals("lifeState") || e.getKey().startsWith("mood") || e.getKey().startsWith("miru_"))
                out.put(e.getKey(), String.valueOf(e.getValue()));
        return out;
    }

    private static JSONObject snapshot(SharedPreferences prefs) throws Exception {
        JSONObject out = new JSONObject();
        for (Map.Entry<String, ?> e : prefs.getAll().entrySet()) {
            Object v = e.getValue();
            String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l"
                    : v instanceof Float ? "f" : v instanceof String ? "s" : "x";
            out.put(e.getKey(), new JSONObject().put("t", type).put("v", String.valueOf(v)));
        }
        return out;
    }

    private static String describe(JSONObject prefs) throws Exception {
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Iterator<String> k = prefs.keys(); k.hasNext(); ) { String key = k.next(); sorted.put(key, prefs.getJSONObject(key).toString()); }
        return sorted.toString();
    }

    private static List<String> canonicalRows(JSONArray rows) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) {
            JSONObject r = rows.getJSONObject(i);
            out.add(r.optLong("id") + "|" + memoryLine(r));
        }
        java.util.Collections.sort(out);
        return out;
    }

    private static List<String> memoryFields(JSONArray rows) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < rows.length(); i++) out.add(memoryLine(rows.getJSONObject(i)));
        java.util.Collections.sort(out);
        return out;
    }

    private static String memoryLine(JSONObject r) {
        return r.optString("kind") + "|" + r.optString("body") + "|" + r.optString("source") + "|" + r.optInt("weight")
                + "|" + r.optInt("confidence") + "|" + r.optLong("disabled") + "|" + r.optLong("updated");
    }

    private static JSONArray narrativeRows(Store store) throws Exception {
        JSONArray out = new JSONArray();
        try (Cursor c = store.getReadableDatabase().rawQuery("SELECT key, body FROM narrative ORDER BY key", null)) {
            while (c.moveToNext()) out.put(new JSONObject().put("key", c.getString(0)).put("body", c.getString(1)));
        }
        return out;
    }

    private boolean waitForText(String text, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        do {
            AccessibilityNodeInfo root = instrumentation.getUiAutomation().getRootInActiveWindow();
            if (root != null && !root.findAccessibilityNodeInfosByText(text).isEmpty()) return true;
            SystemClock.sleep(250);
        } while (SystemClock.uptimeMillis() < deadline);
        return false;
    }

    private JSONObject read(String name) throws Exception { return new JSONObject(text(name)); }
    private String text(String name) throws Exception { return new String(Files.readAllBytes(new File(dir, name).toPath()), StandardCharsets.UTF_8); }
    private void write(String name, String body) throws Exception { Files.write(new File(dir, name).toPath(), body.getBytes(StandardCharsets.UTF_8)); }
}
