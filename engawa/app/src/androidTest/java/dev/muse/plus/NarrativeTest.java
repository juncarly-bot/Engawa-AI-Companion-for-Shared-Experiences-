package dev.muse.plus;

import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import android.util.Log;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Android 15 checks of the narrative memory: SQLite persistence, deletion cascade, FTS support, latency. */
@RunWith(AndroidJUnit4.class)
public final class NarrativeTest {
    private static Store store() { return Store.get(InstrumentationRegistry.getInstrumentation().getTargetContext()); }

    @Test public void mockObservationIsStoredAsInferenceAndSurvivesRestart() throws Exception {
        Store store = store();
        String title = "試験作品" + System.nanoTime();
        var memory = new NarrativeMemory(store.narrative());
        var ref = NarrativeMemory.ref(title + " 第2話");
        memory.bind(ref, "dev.muse.fixture", "動画", "03:00 / 24:00", System.currentTimeMillis());
        String oldMode = store.prefs.getString("mode", null);
        store.prefs.edit().putString("mode", "mock").commit();
        var answer = new AtomicReference<String>();
        var done = new CountDownLatch(1);
        try {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> Ai.run(store,
                    new Ai.Request("observe", "", "【模擬物語】 ミナ 井戸", "", ""), ignored -> {},
                    value -> { answer.set(value); done.countDown(); }, error -> { answer.set("error:" + error); done.countDown(); }));
            assertTrue(done.await(30, TimeUnit.SECONDS));
        } finally { store.prefs.edit().putString("mode", oldMode).commit(); }
        var note = ObservationDecision.story(answer.get());
        assertFalse(answer.get(), note.empty());
        var applied = memory.apply(note, "【模擬物語】 ミナ 井戸", 88, "curious", "", System.currentTimeMillis());
        assertTrue(applied.stored() >= 2);
        memory.save();
        try {
            var reopened = new NarrativeMemory(store.narrative());
            var g = reopened.works().stream().filter(w -> w.title.equals(title)).findFirst().orElseThrow();
            var fact = g.facts().get(0);
            assertEquals("words on screen make it observed", StoryGraph.Status.OBSERVED, fact.status);
            assertFalse(g.open(Long.MAX_VALUE).isEmpty());
            assertEquals(2, StoryGraph.episode(g.frontier()));
        } finally { new NarrativeMemory(store.narrative()).deleteWork(StoryGraph.normalize(title)); }
    }

    @Test public void deletingAWorkRemovesDerivedRecordsAndTaggedMemories() {
        Store store = store();
        String title = "削除試験" + System.nanoTime();
        var memory = new NarrativeMemory(store.narrative());
        memory.bind(NarrativeMemory.ref(title + " 第1話"), "app", "動画", "", System.currentTimeMillis());
        memory.userComment("この作品が好き", System.currentTimeMillis());
        memory.save();
        long tagged = store.add("episode", "共同体験（AI の推測）\n" + ViewingSession.tag(title + " 第1話") + "\n鍵を見つけた", "ai", 2, 80);
        long other = store.add("episode", "共同体験（AI の推測）\n" + ViewingSession.tag(title + "続編") + "\n別作品", "ai", 2, 80);
        try {
            memory.deleteWork(StoryGraph.normalize(title));
            assertEquals(1, store.deleteWorkEntries(title));
            assertTrue(store.rows("memory", 1000).stream().noneMatch(r -> r.optLong("id") == tagged));
            assertTrue("a different title with the same prefix is kept", store.rows("memory", 1000).stream().anyMatch(r -> r.optLong("id") == other));
            var reopened = new NarrativeMemory(store.narrative());
            assertTrue(reopened.works().stream().noneMatch(w -> w.title.equals(title)));
            assertNull(reopened.bond().experience(StoryGraph.normalize(title)));
        } finally { store.delete(tagged); store.delete(other); }
    }

    @Test public void versionTwoDatabaseGainsTheNarrativeTable() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        String name = "migration3-" + System.nanoTime() + ".db";
        var file = context.getDatabasePath(name);
        file.getParentFile().mkdirs();
        try (var old = SQLiteDatabase.openOrCreateDatabase(file, null)) {
            old.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, confidence INTEGER NOT NULL DEFAULT 100, disabled INTEGER NOT NULL DEFAULT 0, UNIQUE(kind,body,source))");
            old.execSQL("INSERT INTO entries (kind, body, source, weight, updated) VALUES ('long', 'v2 の記憶', 'user', 3, 1)");
            old.setVersion(2);
        }
        Store upgraded = new Store(context, name);
        try {
            assertEquals(1, upgraded.rows("memory", 10).size());
            var p = upgraded.narrative();
            p.write("work:x", "{}");
            assertEquals("{}", p.read("work:x"));
            assertEquals(java.util.List.of("work:x"), p.keys("work:"));
            assertTrue(p.keys("work_").isEmpty());
        } finally { upgraded.close(); context.deleteDatabase(name); }
    }

    /** Reports which SQLite full-text modules this Android build has, and Java index latency on the device. */
    @Test public void ftsCapabilitiesAndIndexLatency() {
        var db = SQLiteDatabase.create(null);
        StringBuilder report = new StringBuilder("sqlite=");
        try (var c = db.rawQuery("select sqlite_version()", null)) { if (c.moveToFirst()) report.append(c.getString(0)); }
        boolean fts4 = false;
        for (String module : new String[]{"fts3", "fts4", "fts5"}) {
            boolean ok;
            try { db.execSQL("CREATE VIRTUAL TABLE t_" + module + " USING " + module + "(body)"); ok = true; }
            catch (RuntimeException missing) { ok = false; }
            if (module.equals("fts4")) fts4 = ok;
            report.append(' ').append(module).append('=').append(ok);
        }
        db.close();
        var recall = new NarrativeRecall();
        var random = new java.util.Random(4);
        String[] people = {"アキラ", "ミナ", "ユウキ", "ソラ"}, things = {"鍵", "剣", "地図", "手紙", "指輪"};
        int n = 5000;
        long t = SystemClock.elapsedRealtimeNanos();
        for (int i = 0; i < n; i++) recall.put(new NarrativeRecall.Item(i + 1, "entry", "", java.util.Set.of(),
                people[random.nextInt(4)] + "が" + things[random.nextInt(5)] + "を見つけた 記録" + i, 50, 0, 1, -1, 80, false, "", 0));
        long insert = (SystemClock.elapsedRealtimeNanos() - t) / 1_000_000;
        long[] lat = new long[50];
        for (int q = 0; q < lat.length; q++) {
            long s = SystemClock.elapsedRealtimeNanos();
            recall.search("ミナ 地図 記録" + random.nextInt(n), java.util.Set.of(), "", Long.MAX_VALUE, 2, 4, NarrativeRecall.Options.FULL);
            lat[q] = (SystemClock.elapsedRealtimeNanos() - s) / 1000;
        }
        java.util.Arrays.sort(lat);
        report.append(" javaIndex n=").append(n).append(" insert=").append(insert).append("ms p50=").append(lat[25]).append("us p95=").append(lat[47]).append("us");
        // Long-tail tier: SQLite LIKE prefilter over 20,000 approved rows in a separate database.
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        String name = "longtail-" + System.nanoTime() + ".db";
        Store tail = new Store(context, name);
        try {
            var w = tail.getWritableDatabase();
            w.beginTransaction();
            try {
                for (int i = 0; i < 20000; i++) tail.add("episode", people[random.nextInt(4)] + "が" + things[random.nextInt(5)] + "を見つけた 記録" + i, "user", 3);
                w.setTransactionSuccessful();
            } finally { w.endTransaction(); }
            long[] sql = new long[30];
            int found = 0;
            for (int q = 0; q < sql.length; q++) {
                int target = random.nextInt(20000);
                long s = SystemClock.elapsedRealtimeNanos();
                var rows = tail.like("見つけた 記録" + target, 200);
                sql[q] = (SystemClock.elapsedRealtimeNanos() - s) / 1000;
                if (rows.stream().anyMatch(r -> r.optString("body").endsWith("記録" + target))) found++;
            }
            java.util.Arrays.sort(sql);
            report.append(" longTail n=20000 like p50=").append(sql[15]).append("us p95=").append(sql[28]).append("us found=").append(found).append("/30");
        } finally { tail.close(); context.deleteDatabase(name); }
        Log.i("EngawaFts", report.toString());
        InstrumentationRegistry.getInstrumentation().sendStatus(0, bundle(report.toString()));
        assertTrue("framework SQLite is expected to provide FTS4: " + report, fts4);
    }

    private static android.os.Bundle bundle(String value) {
        var b = new android.os.Bundle();
        b.putString("stream", "EngawaFts " + value + "\n");
        return b;
    }
}
