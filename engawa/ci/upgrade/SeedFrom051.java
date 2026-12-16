package dev.muse.plus;

import android.content.Context;
import android.database.Cursor;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Upgrade check, old side. Not part of the 0.6 app: ci/check-upgrade.sh copies this file into a checkout of the
 * 0.5.1-preview sources (1bf2881) and runs it inside the published 0.5.1-preview APK, so every row, preference and
 * the exported JSON below are written by the 0.5.1 code itself. Synthetic data only.
 * The snapshot goes to files/upgrade-051/ for UpgradeFrom051Test in the 0.6 test APK.
 */
@RunWith(AndroidJUnit4.class)
public final class SeedFrom051 {
    @Test public void seedAsA051User() throws Exception {
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("0.5.1-preview", context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName);
        Store store = Store.get(context);
        // What the 0.5.1 MainActivity does on every start.
        SettingsMigration.migrate(store.prefs);

        // A user of the built-in Qwen who also used DeepSeek earlier this month, with observation on and sharing off.
        assertTrue(store.prefs.edit()
                .putString("mode", "embedded").putString("embeddedModel", "qwen3-vl-2b-q4")
                .putString("provider", "deepseek")
                .putBoolean("observe", true).putBoolean("ordinaryApps", false).putString("allow", "com.example.game")
                .putBoolean("shareContext", false).putBoolean("deepseekImages", false).putBoolean("observeVision", false)
                .putBoolean("history", true).putBoolean("narrativeMemory", true).putBoolean("offline", false)
                .putInt("dailyBudgetCents", 50).putInt("monthlyBudgetCents", 700)
                .commit());

        // DeepSeek usage through the 0.5.1 accounting: one reported call with a cache split, one 4xx rejection.
        UsageBudget reported = new UsageBudget(store);
        assertTrue(reported.reserve(12000, 800, true));
        reported.settle(new long[]{12000, 800, 9000}, false);
        UsageBudget rejected = new UsageBudget(store);
        assertTrue(rejected.reserve(3000, 200, true));
        rejected.settle(null, true);

        // Memories of every exportable kind, user and AI sources, an AI guess with confidence, a disabled one,
        // and chat lines (kept in the database, never exported).
        store.add("long", "好きな飲み物はほうじ茶", "user", 5);
        store.add("study", "線形代数の固有値を一緒に復習した", "user", 3);
        store.add("episode", "灯台の島のボス戦で逆転勝ちした / com.example.game / 一緒に挑戦", "ai", 4, 72);
        long off = store.add("project", "夏までに短編を一本書き上げる", "user", 4);
        store.setDisabled(off, true);
        store.add("open", "第3話の手紙の差出人は誰か", "ai", 2, 55);
        store.add("summary", "週末は一緒にゲームをすることが多い", "ai", 3, 80);
        store.add("chat", "user: ただいま", "user", 1);
        store.add("chat", "assistant: おかえりなさい", "ai", 1);

        // Work memory and a diary page as 0.5.1 stores them, and the character's life and mood state.
        store.narrative().write("work:upgrade-check", new JSONObject()
                .put("key", "upgrade-check").put("title", "灯台の島").put("facts", new JSONArray().put("主人公は灯台守の孫")).toString());
        store.narrative().write("diary:2026-12-14", new JSONObject()
                .put("date", "2026-12-14").put("body", "灯台の島で一緒に遊んだ").put("items", new JSONArray()).toString());
        LifeHost.life(context);
        LifeHost.mood(context);
        LifeHost.save(context);
        Thread.sleep(500);

        // A leftover model download (weights are not real; only the location matters).
        File weights = ModelManager.weights(context, "qwen3-vl-2b-q4");
        assertTrue(weights.getParentFile().mkdirs() || weights.getParentFile().isDirectory());
        Files.write(weights.toPath(), new byte[4096]);

        File out = new File(context.getFilesDir(), "upgrade-051");
        assertTrue(out.mkdirs() || out.isDirectory());
        write(new File(out, "export.json"), store.exportMemories());
        write(new File(out, "entries.json"), new JSONArray(store.rows(null, 10000)).toString());
        JSONArray narrative = new JSONArray();
        try (Cursor c = store.getReadableDatabase().rawQuery("SELECT key, body FROM narrative ORDER BY key", null)) {
            while (c.moveToNext()) narrative.put(new JSONObject().put("key", c.getString(0)).put("body", c.getString(1)));
        }
        write(new File(out, "narrative.json"), narrative.toString());
        JSONObject prefs = new JSONObject();
        for (Map.Entry<String, ?> e : store.prefs.getAll().entrySet()) {
            Object v = e.getValue();
            String type = v instanceof Boolean ? "b" : v instanceof Integer ? "i" : v instanceof Long ? "l"
                    : v instanceof Float ? "f" : v instanceof String ? "s" : "x";
            prefs.put(e.getKey(), new JSONObject().put("t", type).put("v", String.valueOf(v)));
        }
        write(new File(out, "prefs.json"), prefs.toString());
        assertTrue(store.prefs.getLong("usageMonthly", 0) > 0);
        assertTrue(store.prefs.getLong("reportedInput", 0) == 12000);
    }

    private static void write(File file, String text) throws Exception {
        Files.write(file.toPath(), text.getBytes(StandardCharsets.UTF_8));
    }
}
