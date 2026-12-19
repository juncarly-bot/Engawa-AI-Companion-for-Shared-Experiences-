package dev.muse.plus;

import android.content.Context;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 10 Android-only tests: framework SQLite store for the episodic memory engine (gzip cold chunks, hot/cold
 * tiering, tombstones, eraseAll), transactional migration rollback/retry across DB reopen, and CompanionMemory
 * mirror/search-mode switching. Runs on the Android 15 emulator (framework SQLite, not desktop JDBC).
 */
@RunWith(AndroidJUnit4.class)
public class Phase10MemoryDeviceTest {
    private Context context;
    private final List<String> dbs = new ArrayList<>();
    private static final long T0 = 1_800_000_000_000L;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    @After public void tearDown() {
        for (String name : dbs) {
            try { context.deleteDatabase(name); } catch (RuntimeException ignored) {}
        }
    }

    private String db(String tag) {
        String name = "phase10-" + tag + "-" + SystemClock.elapsedRealtimeNanos() + ".db";
        dbs.add(name);
        return name;
    }

    private static RememberRequest episode(String text, String work, String person, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).person(person, person.isEmpty() ? "" : "p:" + work + ":" + person)
                .importance(importance).at(at, at).allowMerge(false);
    }

    @Test public void sqliteStoreHotColdRehydrationDeletionAndRestart() {
        String name = db("store");
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 16;
        cfg.chunkSize = 6;
        cfg.chunkCacheLimit = 4;
        AndroidSqliteStore store = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);
        long target = -1, deletedHot = -1, deletedCold = -1;
        engine.beginBatch();
        for (int i = 0; i < 70; i++) {
            long id = engine.remember(episode("古い記憶 千年前の灯台 " + i + " の記録", "灯台", i == 5 ? "ミナ" : "", 70, T0 - i * 1000L), T0).id;
            assertTrue(id > 0);
            if (i == 5) target = id;
            if (i == 0) deletedHot = id;
            if (i == 40) deletedCold = id;
        }
        engine.endBatch(T0);
        final long targetId = target, deletedHotId = deletedHot, deletedColdId = deletedCold;
        assertTrue("cold tier populated with gzip chunks", engine.stats().cold > 0);
        assertTrue("chunk blob compressed smaller than raw", engine.stats().coldChunkBlobBytes < engine.stats().coldChunkRawBytes);
        RecallResult before = engine.recall("古い記憶 千年前の灯台 65", T0 + 1000);
        assertFalse("cold memory rehydrated", before.isEmpty());
        assertTrue(engine.recall("ミナ 灯台 5", T0 + 1000).hits.stream().anyMatch(h -> h.record.id == targetId));
        assertTrue(engine.delete(deletedHotId, T0 + 2000));
        assertTrue(engine.delete(deletedColdId, T0 + 2000));
        engine.flush();
        engine.close();

        AndroidSqliteStore store2 = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine2 = new EpisodicMemoryEngine(store2, cfg);
        assertTrue("deleted hot memory stays deleted after restart",
                engine2.recall("古い記憶 千年前の灯台 0", T0 + 3000).hits.stream().noneMatch(h -> h.record.id == deletedHotId));
        assertTrue("deleted cold memory stays deleted after restart",
                engine2.recall("古い記憶 千年前の灯台 40", T0 + 3000).hits.stream().noneMatch(h -> h.record.id == deletedColdId));
        assertTrue("unrelated memory survives restart", engine2.recall("ミナ 灯台 5", T0 + 3000).hits.stream().anyMatch(h -> h.record.id == targetId));
        long fresh = engine2.remember(episode("再起動後の新しい記憶", "灯台", "", 60, T0 + 4000), T0 + 4000).id;
        assertTrue("new id after deletion is above tombstoned ids", fresh > deletedColdId && fresh > deletedHotId);
        engine2.eraseAll();
        assertEquals(0, engine2.stats().hot);
        assertEquals(0, engine2.stats().cold);
        assertEquals(0, engine2.stats().coldChunks);
        long afterErase = engine2.remember(episode("消去後の新規記憶", "灯台", "", 60, T0 + 5000), T0 + 5000).id;
        assertTrue("erased ids are not reissued", afterErase > fresh);
        engine2.close();
    }

    @Test public void migrationRollbackRestartRetryAndCompletionOnAndroidSqlite() throws Exception {
        String name = db("migration");
        List<JSONObject> rows = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            rows.add(new JSONObject().put("id", i).put("kind", i % 2 == 0 ? "long" : "episode")
                    .put("body", "移行テストの既存記憶 " + i + " 灯台の約束").put("source", i % 3 == 0 ? "ai" : "user")
                    .put("weight", 3).put("updated", T0 + i).put("confidence", 90).put("disabled", 0));
        }
        rows.add(new JSONObject().put("id", 11).put("kind", "episode").put("body", "無効な記憶")
                .put("source", "user").put("weight", 3).put("updated", T0 + 11).put("confidence", 100).put("disabled", 1));
        AndroidSqliteStore store = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, new EngineConfig());
        try {
            LegacyMemoryMigrator.migrate(store, engine, rows, T0 + 100, (entryId, index) -> {
                if (entryId == 7) throw new IllegalStateException("simulated kill");
            });
            fail("migration must surface interruption");
        } catch (IllegalStateException expected) {}
        // rollback on Android SQLite: no partial rows, no ledger; reopen DB to simulate process restart.
        assertEquals(0, store.countHot() + store.countCold());
        assertNull(store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        engine.close();
        AndroidSqliteStore reopened = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine2 = new EpisodicMemoryEngine(reopened, new EngineConfig());
        LegacyMemoryMigrator.Result result = LegacyMemoryMigrator.migrate(reopened, engine2, rows, T0 + 200, null);
        assertEquals(10, result.migrated());
        assertEquals(1, result.skipped());
        assertEquals(11, result.upto());
        assertEquals(10, result.mapping().size());
        assertFalse("migrated rows recallable", engine2.recall("移行テストの既存記憶 10 灯台の約束", T0 + 300).hits.isEmpty());
        // Retry after completion is idempotent and survives another reopen.
        LegacyMemoryMigrator.Result again = LegacyMemoryMigrator.migrate(reopened, engine2, rows, T0 + 400, null);
        assertEquals(0, again.migrated());
        engine2.close();
        AndroidSqliteStore reopened2 = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine3 = new EpisodicMemoryEngine(reopened2, new EngineConfig());
        assertEquals(10, engine3.stats().hot + engine3.stats().cold);
        assertFalse(engine3.recall("移行テストの既存記憶 5 灯台の約束", T0 + 500).hits.isEmpty());
        engine3.close();
    }

    @Test public void companionMemoryMirrorSearchModesAndRelationshipSummary() throws Exception {
        String storeDb = db("store-db"), episodicDb = db("episodic");
        Store store = new Store(context, storeDb);
        var prefs = store.prefs;
        var backup = new java.util.HashMap<String, Object>(prefs.getAll());
        try {
            CompanionMemory memory = new CompanionMemory(store, episodicDb);
            long a = store.add("episode", "ミナは星灯りの鍵を3人で守っていた", "user", 4);
            long b = store.add("long", "コーヒーよりお茶が好き", "user", 3);
            assertTrue(a > 0 && b > 0);
            memory.awaitReady(5000);
            assertTrue("engine ready: " + memory.lastError(), memory.isReady());
            memory.flush();
            RecallResult hit = memory.search("星灯りの鍵", "", "", System.currentTimeMillis(), 5);
            assertNotNull(hit);
            assertTrue("mirrored store row searchable in episodic engine", hit.hits.stream().anyMatch(h -> h.record.text.contains("星灯り")));
            // Edit mirrors to the engine; delete removes from the engine (cascade).
            store.edit(a, "ミナは星灯りの鍵を一人で守っていた", 5);
            memory.awaitReady(5000);
            assertTrue(memory.search("星灯りの鍵", "", "", System.currentTimeMillis(), 5).hits.stream().anyMatch(h -> h.record.text.contains("一人で")));
            store.delete(a);
            memory.awaitReady(5000);
            String remaining = memory.promptContext("星灯りの鍵", "", "", System.currentTimeMillis(), 5, null);
            assertFalse("deleted memory must not be returned by the episodic backend", remaining.contains("星灯り"));
            // Backend switch: legacy default, episodic, shadow; shadow records numbers only.
            assertEquals(CompanionMemory.MODE_LEGACY, memory.searchMode());
            String legacy = memory.promptContext("お茶", "", "", System.currentTimeMillis(), 5, null);
            memory.setSearchMode(CompanionMemory.MODE_EPISODIC);
            String episodic = memory.promptContext("お茶", "", "", System.currentTimeMillis(), 5, null);
            assertTrue(episodic.contains("お茶") || episodic.contains("記憶"));
            memory.setSearchMode(CompanionMemory.MODE_SHADOW);
            String shadow = memory.promptContext("お茶", "", "", System.currentTimeMillis(), 5, null);
            assertEquals(legacy, shadow);
            assertTrue(memory.shadowSummary().contains("queries=1"));
            memory.setSearchMode(CompanionMemory.MODE_LEGACY);
            // Migration of pre-existing rows on startup (rows added before engine init in a new instance).
            String storeDb2 = db("store-db2"), episodicDb2 = db("episodic2");
            Store store2 = new Store(context, storeDb2);
            long legacyId = store2.add("episode", "以前から保存されていた灯台の思い出", "user", 4);
            CompanionMemory memory2 = new CompanionMemory(store2, episodicDb2);
            memory2.awaitReady(5000);
            assertTrue(memory2.isReady());
            assertTrue("pre-existing user row migrated",
                    memory2.search("灯台の思い出", "", "", System.currentTimeMillis(), 5).hits.stream().anyMatch(h -> h.record.sourceRef.equals("entry:" + legacyId)));
            memory2.close();
            memory.close();
        } finally {
            var edit = prefs.edit().clear();
            for (var e : backup.entrySet()) {
                Object v = e.getValue();
                if (v instanceof Boolean b) edit.putBoolean(e.getKey(), b);
                else if (v instanceof Integer i) edit.putInt(e.getKey(), i);
                else if (v instanceof Long l) edit.putLong(e.getKey(), l);
                else if (v instanceof Float f) edit.putFloat(e.getKey(), f);
                else if (v instanceof String s) edit.putString(e.getKey(), s);
            }
            edit.commit();
        }
    }
}
