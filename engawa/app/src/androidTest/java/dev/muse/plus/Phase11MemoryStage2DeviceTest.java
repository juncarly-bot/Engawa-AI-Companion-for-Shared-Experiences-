package dev.muse.plus;

import android.content.ContentValues;
import android.content.Context;
import android.database.sqlite.SQLiteDatabase;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.ColdMeta;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EngineStats;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.GzipCodec;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 11 Stage 2 episodic memory on Android framework SQLite: compact chunk postings, int8 chunk centroid
 * vectors, gzip cold rehydration, Phase 10 (Stage 1) database upgrade/re-index, deletion + vacuum, grounding
 * abstention and CompanionMemory search-mode wiring.
 */
@RunWith(AndroidJUnit4.class)
public class Phase11MemoryStage2DeviceTest {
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
        String name = "phase11-" + tag + "-" + SystemClock.elapsedRealtimeNanos() + ".db";
        dbs.add(name);
        return name;
    }

    private static RememberRequest episode(String text, String work, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).importance(importance).at(at, at).allowMerge(false);
    }

    @Test public void compactChunkIndexVectorsColdRecallReopenAndDeletion() {
        String name = db("compact");
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 12;
        cfg.chunkSize = 6;
        cfg.chunkCacheLimit = 2;
        AndroidSqliteStore store = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);
        engine.beginBatch();
        long target = -1, deleted = -1;
        for (int i = 0; i < 60; i++) {
            String text = "共有体験の記録 合図 " + (2000 + i * 17) + " 番号 " + i + " 人物 ミナ";
            long id = engine.remember(episode(text, i % 2 == 0 ? "作品A" : "作品B", 55 + i % 30, T0 - i * 3600_000L), T0).id;
            assertTrue(id > 0);
            if (i == 47) target = id;
            if (i == 52) deleted = id;
        }
        engine.endBatch(T0);
        final long targetId = target, deletedId = deleted;
        EngineStats stats = engine.stats();
        assertTrue("cold tier populated: " + stats.toJson(), stats.cold > 20);
        assertTrue("compact chunk postings written: " + store.coldChunkPostingTokens(), store.coldChunkPostingTokens() > 0);
        assertTrue("chunk posting payloads stored: " + store.coldChunkPostingBytes(), store.coldChunkPostingBytes() > 0);
        assertTrue("chunk centroid vectors written", store.allChunkVectors().size() > 0);
        RecallResult cold = engine.recall("共有体験の記録 合図 " + (2000 + 47 * 17), T0 + 1000);
        assertFalse("cold memory answered: " + cold.abstainReason, cold.abstained);
        assertTrue(cold.hits.stream().anyMatch(h -> h.record.id == targetId));
        assertTrue(engine.delete(deletedId, T0 + 2000));
        engine.flush();
        engine.close();

        // reopen the same DB: postings + vectors must survive without a rebuild.
        AndroidSqliteStore store2 = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine2 = new EpisodicMemoryEngine(store2, cfg);
        assertTrue("postings still present after reopen", store2.coldChunkPostingTokens() > 0);
        assertTrue("vectors still present after reopen", store2.allChunkVectors().size() > 0);
        RecallResult again = engine2.recall("共有体験の記録 合図 " + (2000 + 47 * 17), T0 + 3000);
        assertFalse("cold memory after reopen: " + again.abstainReason, again.abstained);
        assertTrue(again.hits.stream().anyMatch(h -> h.record.id == targetId));
        RecallResult gone = engine2.recall("共有体験の記録 合図 " + (2000 + 52 * 17), T0 + 3000);
        assertTrue("deleted cold memory never resurfaces", gone.hits.stream().noneMatch(h -> h.record.id == deletedId));
        long bytesBefore = store2.storageBytes();
        engine2.vacuum();
        assertTrue("vacuum keeps storage bounded", store2.storageBytes() <= bytesBefore + 4096);
        engine2.close();
    }

    @Test public void phase10Stage1DatabaseUpgradeRebuildsCompactIndex() throws Exception {
        String name = db("upgrade");
        // Build a Phase 10 (Stage 1, DB version 1) database by hand: cold_chunks without vec and no cold_postings.
        java.io.File file = context.getDatabasePath(name);
        file.getParentFile().mkdirs();
        SQLiteDatabase legacy = SQLiteDatabase.openOrCreateDatabase(file, null);
        legacy.execSQL("CREATE TABLE hot_memories (id INTEGER PRIMARY KEY, layer TEXT NOT NULL, text TEXT NOT NULL, provenance TEXT NOT NULL, "
                + "work TEXT NOT NULL DEFAULT '', person TEXT NOT NULL DEFAULT '', person_id TEXT NOT NULL DEFAULT '', slot_key TEXT NOT NULL DEFAULT '', "
                + "slot_value TEXT NOT NULL DEFAULT '', importance INTEGER NOT NULL, confidence INTEGER NOT NULL, valence REAL NOT NULL DEFAULT 0, "
                + "arousal REAL NOT NULL DEFAULT 0, emotion INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, event_at INTEGER NOT NULL, "
                + "valid_from INTEGER NOT NULL DEFAULT 0, valid_to INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'ACTIVE', "
                + "supersedes INTEGER NOT NULL DEFAULT 0, superseded_by INTEGER NOT NULL DEFAULT 0, outcome TEXT NOT NULL DEFAULT '', "
                + "resolved_at INTEGER NOT NULL DEFAULT 0, resolution TEXT NOT NULL DEFAULT '', due_at INTEGER NOT NULL DEFAULT 0, "
                + "repeat_count INTEGER NOT NULL DEFAULT 1, merge_key TEXT NOT NULL DEFAULT '', variants TEXT NOT NULL DEFAULT '', "
                + "access_count INTEGER NOT NULL DEFAULT 0, last_access_at INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, "
                + "media_ms INTEGER NOT NULL DEFAULT 0, tags TEXT NOT NULL DEFAULT '', source_ref TEXT NOT NULL DEFAULT '', "
                + "hash TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0)");
        legacy.execSQL("CREATE TABLE cold_meta (id INTEGER PRIMARY KEY, layer TEXT NOT NULL, provenance TEXT NOT NULL, work TEXT NOT NULL DEFAULT '', "
                + "person TEXT NOT NULL DEFAULT '', person_id TEXT NOT NULL DEFAULT '', slot_key TEXT NOT NULL DEFAULT '', importance INTEGER NOT NULL DEFAULT 50, "
                + "confidence INTEGER NOT NULL DEFAULT 100, event_at INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL DEFAULT 0, "
                + "valid_to INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'active', chunk_id INTEGER NOT NULL, "
                + "outcome TEXT NOT NULL DEFAULT '', pinned INTEGER NOT NULL DEFAULT 0)");
        legacy.execSQL("CREATE TABLE cold_chunks (chunk_id INTEGER PRIMARY KEY, body BLOB NOT NULL, raw_bytes INTEGER NOT NULL, count INTEGER NOT NULL)");
        legacy.execSQL("CREATE TABLE tombstones (memory_id INTEGER PRIMARY KEY, deleted_at INTEGER NOT NULL, reason TEXT NOT NULL DEFAULT '') WITHOUT ROWID");
        legacy.execSQL("CREATE TABLE links (src_id INTEGER PRIMARY KEY, dst_id INTEGER NOT NULL, relation TEXT NOT NULL)");
        legacy.execSQL("CREATE TABLE slots (slot_key TEXT PRIMARY KEY, memory_id INTEGER NOT NULL, updated_at INTEGER NOT NULL) WITHOUT ROWID");
        legacy.execSQL("CREATE TABLE mentions (key TEXT PRIMARY KEY, last_at INTEGER NOT NULL, count INTEGER NOT NULL) WITHOUT ROWID");
        legacy.execSQL("CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID");
        legacy.execSQL("PRAGMA user_version=1");

        MemoryRecord r = new MemoryRecord();
        r.id = 1; r.layer = MemoryRecord.Layer.EPISODIC; r.text = "旧データベースの灯台の記憶 合言葉 あおいひかり";
        r.provenance = MemoryRecord.Provenance.USER_STATED; r.work = "灯台"; r.importance = 80; r.confidence = 100;
        r.createdAt = T0 - 30 * 86_400_000L; r.eventAt = r.createdAt; r.validFrom = r.createdAt;
        r.status = MemoryRecord.Status.ACTIVE; r.repeatCount = 1;
        byte[] blob = GzipCodec.encodeChunk(List.of(r));
        ContentValues cv = new ContentValues();
        cv.put("chunk_id", 1); cv.put("body", blob); cv.put("raw_bytes", 512); cv.put("count", 1);
        legacy.insertOrThrow("cold_chunks", null, cv);
        cv = new ContentValues();
        cv.put("id", 1); cv.put("layer", "EPISODIC"); cv.put("provenance", "USER_STATED"); cv.put("work", "灯台");
        cv.put("person", ""); cv.put("person_id", ""); cv.put("slot_key", ""); cv.put("importance", 80); cv.put("confidence", 100);
        cv.put("event_at", r.eventAt); cv.put("created_at", r.createdAt); cv.put("valid_to", 0); cv.put("status", "active");
        cv.put("chunk_id", 1); cv.put("outcome", ""); cv.put("pinned", 0);
        legacy.insertOrThrow("cold_meta", null, cv);
        cv = new ContentValues();
        cv.put("key", "next_id"); cv.put("value", "2");
        legacy.insertOrThrow("meta", null, cv);
        legacy.close();

        // Opening through AndroidSqliteStore runs onUpgrade (v1 -> v2), then the engine's loadState() rebuilds the
        // compact chunk postings + centroid vector from the persisted gzip chunk.
        AndroidSqliteStore store = new AndroidSqliteStore(context, name);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, new EngineConfig());
        engine.remember(episode("移行後の新しい記憶 灯台の見学", "灯台", 60, T0), T0);
        assertEquals(1, engine.stats().cold);
        assertTrue("upgrade re-indexed compact chunk postings", store.coldChunkPostingTokens() > 0);
        assertTrue("upgrade rebuilt chunk vector", store.allChunkVectors().size() > 0);
        RecallResult old = engine.recall("灯台の記憶 合言葉は？", T0 + 1000);
        assertFalse("old cold memory recallable after upgrade: " + old.abstainReason, old.abstained);
        assertTrue(old.hits.stream().anyMatch(h -> h.record.text.contains("あおいひかり")));
        engine.close();
    }

    @Test public void companionMemoryGroundingAbstentionAndShadowMetrics() throws Exception {
        String storeDb = db("store"), episodicDb = db("episodic");
        Store store = new Store(context, storeDb);
        var prefs = store.prefs;
        var backup = new java.util.HashMap<String, Object>(prefs.getAll());
        try {
            CompanionMemory memory = new CompanionMemory(store, episodicDb);
            long a = store.add("episode", "灯台の鍵は海に捨てた", "user", 4);
            long b = store.add("episode", "ミナは夜にコーヒーを飲む", "user", 3);
            assertTrue(a > 0 && b > 0);
            memory.awaitReady(5000);
            assertTrue("engine ready: " + memory.lastError(), memory.isReady());
            memory.flush();
            memory.setSearchMode(CompanionMemory.MODE_EPISODIC);
            RecallResult hit = memory.search("鍵はどこに捨てた？", "", "", System.currentTimeMillis(), 5);
            assertNotNull(hit);
            assertFalse("grounded answer: " + hit.abstainReason, hit.abstained);
            assertTrue(hit.hits.stream().anyMatch(h -> h.record.text.contains("灯台の鍵")));
            RecallResult miss = memory.search("金庫の暗証番号は？", "", "", System.currentTimeMillis(), 5);
            assertNotNull(miss);
            assertTrue("ungrounded query abstains on device", miss.abstained);
            assertTrue(memory.lastAbstainReason().startsWith("grounding:"));
            String ctx = memory.promptContext("金庫の暗証番号は？", "", "", System.currentTimeMillis(), 5, "");
            assertTrue("abstention is stated without fabrication", ctx.contains("見つからなかった"));
            memory.setSearchMode(CompanionMemory.MODE_SHADOW);
            memory.promptContext("金庫の暗証番号は？", "", "", System.currentTimeMillis(), 5, "legacy context");
            String metrics = memory.shadowMetricsJson();
            assertTrue("shadow metrics record abstention: " + metrics, metrics.contains("\"groundingAbstained\":1"));
            memory.close();
        } finally {
            prefs.edit().clear().apply();
            for (var e : backup.entrySet()) {
                if (e.getValue() instanceof Boolean v) prefs.edit().putBoolean(e.getKey(), v).apply();
                else if (e.getValue() instanceof String v) prefs.edit().putString(e.getKey(), v).apply();
                else if (e.getValue() instanceof Integer v) prefs.edit().putInt(e.getKey(), v).apply();
            }
        }
        try (java.io.InputStream in = context.getAssets().open("stage2_reranker_weights.json")) {
            assertTrue("reranker asset present in APK", in.read() >= 0);
        }
    }

    @Test public void worldModelSessionPersistsInNarrativeAndFailsClosedAfterClearAll() {
        String storeDb = db("world-store");
        Store store = new Store(context, storeDb);
        long t = System.currentTimeMillis();
        WorldModelSession session = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
        session.observeScreen(t, "jp.example.video", "動画", "灯台の秘密 ミナが現れた", "灯台の秘密", List.of("ミナ"), List.of(), false);
        session.recordForeshadow("古い鍵", t + 10, List.of("object:鍵"));
        session.flush();
        String saved = store.narrative().read(WorldModelSession.KEY);
        assertNotNull("world event log persisted through Store.narrative()", saved);
        assertTrue(saved.contains("灯台の秘密"));
        WorldModelSession restarted = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
        assertEquals(session.eventCount(), restarted.eventCount());
        assertTrue(restarted.promptContext(t + 100, t + 100).contains("古い鍵"));

        // A stale session (opened before a full wipe) must not recreate world:v1 after delete-all.
        WorldModelSession stale = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
        stale.observeScreen(t + 200, "jp.example.video", "動画", "消えるはずの観測", "灯台の秘密", List.of(), List.of(), false);
        store.clearAll();
        stale.flush();
        assertNull("late world flush cannot recreate narrative after clearAll", store.narrative().read(WorldModelSession.KEY));
        assertEquals(0, stale.eventCount());

        // forgetStored removes work events from the Android narrative store.
        WorldModelSession fresh = new WorldModelSession(store.narrative(), store::clearEpoch, store.clearEpoch());
        fresh.observeScreen(t + 300, "jp.example.video", "動画", "時計台の物語 トウマ", "時計台", List.of("トウマ"), List.of(), false);
        fresh.flush();
        assertNotNull(store.narrative().read(WorldModelSession.KEY));
        WorldModelSession.forgetStored(store, "時計台");
        String afterForget = store.narrative().read(WorldModelSession.KEY);
        assertFalse("forgotten work text removed from persisted world log", afterForget != null && afterForget.contains("時計台の物語"));
        store.close();
    }
}
