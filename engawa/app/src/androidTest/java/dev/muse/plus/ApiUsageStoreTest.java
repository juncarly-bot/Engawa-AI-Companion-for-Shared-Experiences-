package dev.muse.plus;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.time.YearMonth;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Per-call usage records: exactly one row per attempt, budget compatibility and the v3 to v4 upgrade. */
@RunWith(AndroidJUnit4.class)
public final class ApiUsageStoreTest {
    private Context context;
    private Context sandbox;
    private String prefsName, dbName;
    private Store store;

    @Before public void open() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        prefsName = "usage-test-" + System.nanoTime();
        dbName = prefsName + ".db";
        sandbox = new ContextWrapper(context) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                return context.getSharedPreferences(prefsName, mode);
            }
            @Override public Context getApplicationContext() { return this; }
        };
        store = new Store(sandbox, dbName);
        store.prefs.edit().clear().putInt("dailyBudgetCents", 100).putInt("monthlyBudgetCents", 1000).commit();
    }

    @After public void close() {
        store.close();
        context.deleteDatabase(dbName);
        context.deleteSharedPreferences(prefsName);
    }

    private int rows() { return store.usageRows(YearMonth.now().toString()).size(); }

    @Test public void repeatedSettleWritesOneRowAndCountsOnce() {
        var budget = new UsageBudget(store);
        assertTrue(budget.reserve(2000, 500, true));
        budget.settle(new long[]{1000, 200, 400}, false, true, ApiUsage.CHAT, "deepseek-flash");
        long daily = store.prefs.getLong("usageDaily", -1), input = store.prefs.getLong("reportedInput", -1);
        budget.settle(new long[]{1000, 200, 400}, false, true, ApiUsage.CHAT, "deepseek-flash");
        budget.settle(null, true, true, ApiUsage.CHAT, "deepseek-flash");
        assertEquals(1, rows());
        assertEquals(daily, store.prefs.getLong("usageDaily", -1));
        assertEquals(input, store.prefs.getLong("reportedInput", -1));
        var row = store.usageRows(YearMonth.now().toString()).get(0);
        assertEquals(ApiUsage.Outcome.REPORTED, row.outcome());
        assertEquals(Long.valueOf(400), row.hit());
        assertNotNull(row.costMicros());
    }

    @Test public void eachAttemptIncludingFailuresIsItsOwnRow() {
        // Reported success, a rejected 4xx, an unreported network failure, and a connection that never sent a byte.
        var ok = new UsageBudget(store); assertTrue(ok.reserve(1000, 100, true));
        ok.settle(new long[]{800, 50}, false, true, ApiUsage.SPONTANEOUS, "deepseek-flash");
        long afterOk = store.prefs.getLong("usageMonthly", 0);
        var rejected = new UsageBudget(store); assertTrue(rejected.reserve(1000, 100, true));
        rejected.settle(null, true, true, ApiUsage.SCREEN, "deepseek-flash");
        assertEquals("a rejected call is refunded", afterOk, store.prefs.getLong("usageMonthly", 0));
        var lost = new UsageBudget(store); assertTrue(lost.reserve(1000, 100, true));
        long held = store.prefs.getLong("usageMonthly", 0);
        lost.settle(null, false, true, ApiUsage.MEMORY, "deepseek-flash");
        assertEquals("an unreported call keeps its reservation", held, store.prefs.getLong("usageMonthly", 0));
        assertTrue(held > afterOk);
        var unsent = new UsageBudget(store); assertTrue(unsent.reserve(1000, 100, true));
        unsent.settle(null, false, false, ApiUsage.CHAT, "deepseek-flash");
        assertEquals("an attempt that sent nothing is refunded", held, store.prefs.getLong("usageMonthly", 0));

        var all = store.usageRows(YearMonth.now().toString());
        assertEquals("the unsent attempt is not a call", 3, all.size());
        assertEquals(ApiUsage.Outcome.REJECTED, all.get(1).outcome());
        assertEquals(0.0, all.get(1).costMicros(), 0);
        assertEquals(ApiUsage.Outcome.UNREPORTED, all.get(2).outcome());
        assertNull("unknown usage is never zero", all.get(2).costMicros());
        assertNull(all.get(2).input());
        var month = ApiUsage.summarize(YearMonth.now(), all, java.time.LocalDate.now(), store.usageLegacy(), store.usageLogSince());
        assertEquals(3, month.calls());
        assertEquals(1, month.unknown());
    }

    @Test public void concurrentAttemptsAndRacingSettlesNeverDuplicate() throws Exception {
        int threads = 8;
        var start = new CountDownLatch(1);
        var done = new CountDownLatch(threads * 2);
        for (int i = 0; i < threads; i++) {
            var budget = new UsageBudget(store);
            assertTrue(budget.reserve(100, 10, true));
            for (int twice = 0; twice < 2; twice++) new Thread(() -> {
                try {
                    start.await();
                    budget.settle(new long[]{100, 10}, false, true, ApiUsage.CHAT, "deepseek-flash");
                } catch (InterruptedException ignored) {
                } finally { done.countDown(); }
            }).start();
        }
        start.countDown();
        assertTrue(done.await(20, TimeUnit.SECONDS));
        assertEquals(threads, rows());
        assertEquals(threads * 100L, store.prefs.getLong("reportedInput", 0));
    }

    @Test public void earlierTotalsOfTheMonthAreFrozenOnceAndNotSpreadOverDays() {
        String month = YearMonth.now().toString();
        store.prefs.edit().putString("reportedMonth", month).putLong("reportedInput", 5000)
                .putLong("reportedOutput", 700).putLong("cacheHits", 1000).commit();
        var budget = new UsageBudget(store);
        assertTrue(budget.reserve(100, 10, true));
        budget.settle(new long[]{100, 10, 0}, false, true, ApiUsage.CHAT, "deepseek-flash");
        var legacy = store.usageLegacy();
        assertNotNull(legacy);
        assertEquals(5000, legacy.input());
        assertEquals(700, legacy.output());
        assertEquals(5100, store.prefs.getLong("reportedInput", 0));
        store.usageBaseline();
        assertEquals("the baseline is taken once", 5000, store.usageLegacy().input());
        var m = ApiUsage.summarize(YearMonth.now(), store.usageRows(month), java.time.LocalDate.now(), legacy, store.usageLogSince());
        assertEquals(1, m.calls());
        assertTrue(m.totalYen() > m.yen());
        assertEquals("only the logged call is spread over days", m.yen(), m.days().stream().mapToDouble(ApiUsage.Day::yen).sum(), 1e-9);
    }

    @Test public void clearAllRemovesUsageRows() {
        var budget = new UsageBudget(store);
        assertTrue(budget.reserve(100, 10, true));
        budget.settle(new long[]{100, 10}, false, true, ApiUsage.CHAT, "deepseek-flash");
        assertEquals(1, rows());
        store.clearAll();
        assertEquals(0, rows());
    }

    @Test public void versionThreeDatabaseUpgradesWithoutLosingMemoriesOrNarrative() {
        String name = "migration-v3-" + System.nanoTime() + ".db";
        var file = context.getDatabasePath(name);
        file.getParentFile().mkdirs();
        try (var old = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)) {
            old.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, confidence INTEGER NOT NULL DEFAULT 100, disabled INTEGER NOT NULL DEFAULT 0, UNIQUE(kind,body,source))");
            old.execSQL("CREATE TABLE narrative (key TEXT PRIMARY KEY, body TEXT NOT NULL, updated INTEGER NOT NULL)");
            old.execSQL("INSERT INTO entries (kind, body, source, weight, updated, confidence) VALUES ('episode', 'v3 の共同体験 灯台', 'ai', 3, 1, 80)");
            old.execSQL("INSERT INTO narrative (key, body, updated) VALUES ('bond', '{\"v\":1}', 1)");
            old.setVersion(3);
        }
        Store upgraded = new Store(sandbox, name);
        try {
            var rows = upgraded.rows("memory", 10);
            assertEquals(1, rows.size());
            assertEquals("v3 の共同体験 灯台", rows.get(0).optString("body"));
            assertEquals(80, rows.get(0).optInt("confidence"));
            assertEquals("{\"v\":1}", upgraded.narrative().read("bond"));
            assertTrue(upgraded.usageRows(YearMonth.now().toString()).isEmpty());
            var budget = new UsageBudget(upgraded);
            assertTrue(budget.reserve(100, 10, true));
            budget.settle(new long[]{100, 10}, false, true, ApiUsage.CHAT, "deepseek-flash");
            assertEquals(1, upgraded.usageRows(YearMonth.now().toString()).size());
        } finally {
            upgraded.close();
            context.deleteDatabase(name);
        }
    }

    @Test public void deviceOnlyAndOfflineFlashNeverAttemptAModelCall() {
        store.prefs.edit().putString("mode", Ai.DEVICE).commit();
        assertFalse(Ai.generative(store));
        store.prefs.edit().putString("mode", "cloud").putString("provider", "deepseek").putBoolean("offline", true).commit();
        assertFalse(Ai.generative(store));
        store.prefs.edit().putBoolean("offline", false).commit();
        assertTrue(Ai.generative(store));
        assertTrue(store.prefs.getString("mode", "").equals("cloud"));
    }
}
