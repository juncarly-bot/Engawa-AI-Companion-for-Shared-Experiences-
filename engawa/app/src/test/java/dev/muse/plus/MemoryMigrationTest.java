package dev.muse.plus;

import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.InMemoryStore;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 10: transactional/resumable migration of existing Store memories into the episodic engine. */
public class MemoryMigrationTest {
    private static final long NOW = 1_800_000_000_000L;

    private static JSONObject row(long id, String kind, String body, String source, int weight, int disabled) throws Exception {
        return new JSONObject().put("id", id).put("kind", kind).put("body", body).put("source", source)
                .put("weight", weight).put("updated", NOW + id).put("confidence", source.equals("ai") ? 60 : 100)
                .put("disabled", disabled);
    }

    private static List<JSONObject> rows(int count) throws Exception {
        List<JSONObject> out = new ArrayList<>();
        String[] kinds = {"episode", "long", "study", "open", "summary"};
        for (int i = 1; i <= count; i++) {
            String kind = kinds[(i - 1) % kinds.length];
            out.add(row(i, kind, "既存の記憶 " + i + " 千年前の灯台の約束 " + i, i % 4 == 0 ? "ai" : "user", 1 + (i % 5), 0));
        }
        // newest-first order like Store.rows("memory", 10000)
        java.util.Collections.reverse(out);
        return out;
    }

    @Test public void migrationPreservesAllRowsLayersProvenanceAndLedger() throws Exception {
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, new EngineConfig());
        List<JSONObject> rows = rows(12);
        rows.add(row(13, "episode", "無効化された記憶", "user", 3, 1));
        var result = LegacyMemoryMigrator.migrate(store, engine, rows, NOW, null);
        assertEquals(12, result.migrated());
        assertEquals(1, result.skipped());
        assertEquals(13, result.upto());
        assertEquals(12, result.mapping().size());
        assertEquals("13", store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        // Types are preserved: every non-episode kind maps to its layer and AI source stays inferred.
        assertEquals(3, engine.stats().hotByLayer.getOrDefault("EPISODIC", 0).intValue());
        assertEquals(7, engine.stats().hotByLayer.getOrDefault("SEMANTIC", 0).intValue());
        assertEquals(2, engine.stats().hotByLayer.getOrDefault("UNRESOLVED", 0).intValue());
        RecallResult recall = engine.recall("既存の記憶 3", NOW + 1000);
        assertFalse(recall.hits.isEmpty());
        assertEquals(MemoryRecord.Provenance.USER_STATED, recall.hits.get(0).record.provenance);
        // Idempotent retry: nothing new, no duplicates.
        var again = LegacyMemoryMigrator.migrate(store, engine, rows, NOW + 2000, null);
        assertEquals(0, again.migrated());
        assertEquals(12, again.mapping().size());
        assertEquals(result.mapping(), again.mapping());
        engine.close();
    }

    @Test public void interruptedMigrationRollsBackAndResumesWithoutLossOrDuplicates() throws Exception {
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, new EngineConfig());
        List<JSONObject> rows = rows(8);
        // First run commits entries 1..3 only (simulate crash before row 4 by feeding a prefix checkpoint? Instead
        // interrupt the whole first attempt at row 1: rollback must leave zero partial rows, then retry all 8).
        try {
            LegacyMemoryMigrator.migrate(store, engine, rows, NOW, (entryId, index) -> {
                if (entryId == 4) throw new IllegalStateException("simulated process interruption");
            });
            fail("expected interruption");
        } catch (IllegalStateException expected) {
            assertTrue(expected.getMessage().contains("interruption"));
        }
        // Rollback restored the store: no partial rows, ledger/mapping untouched.
        assertEquals(0, engine.store().countHot() + engine.store().countCold());
        assertNull(store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        assertNull(store.getMeta(LegacyMemoryMigrator.META_MAP));
        // In-memory engine state from the rolled-back transaction must be discarded by reloading from the store.
        engine.close();
        engine = new EpisodicMemoryEngine(store, new EngineConfig());
        var resumed = LegacyMemoryMigrator.migrate(store, engine, rows, NOW + 1000, null);
        assertEquals(8, resumed.migrated());
        assertEquals(8, resumed.upto());
        assertEquals("8", store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        // Row 8 is AI-sourced; Stage 2 grounding refuses AI guesses as user facts, so query a user-stated row.
        assertFalse(engine.recall("既存の記憶 7", NOW + 2000).hits.isEmpty());
        engine.close();
    }

    @Test public void migrationAfterPartialCommitResumesFromCheckpointAndKeepsEarlierRows() throws Exception {
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, new EngineConfig());
        List<JSONObject> first = rows(3);
        var checkpoint = LegacyMemoryMigrator.migrate(store, engine, first, NOW, null);
        assertEquals(3, checkpoint.migrated());
        assertEquals("3", store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        List<JSONObject> all = rows(7);
        try {
            LegacyMemoryMigrator.migrate(store, engine, all, NOW + 5000, (entryId, index) -> {
                if (entryId == 6) throw new RuntimeException("power loss");
            });
            fail("expected interruption in second batch");
        } catch (RuntimeException expected) {
            assertTrue(expected.getMessage().contains("power loss"));
        }
        // Earlier committed rows 1..3 survive; new batch 4..7 rolled back atomically (ledger stays 3).
        assertEquals("3", store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        assertEquals(3, engine.store().countHot() + engine.store().countCold());
        engine.close();
        engine = new EpisodicMemoryEngine(store, new EngineConfig());
        var retried = LegacyMemoryMigrator.migrate(store, engine, all, NOW + 10_000, null);
        assertEquals(4, retried.migrated());
        assertEquals(7, retried.mapping().size());
        assertEquals("7", store.getMeta(LegacyMemoryMigrator.META_UPTOD));
        // All 7 are recallable and no duplicate ids share the same legacy sourceRef.
        assertFalse(engine.recall("既存の記憶 7", NOW + 11_000).hits.isEmpty());
        var ids = new java.util.HashSet<Long>();
        for (var m : engine.store().allHot()) ids.add(m.id);
        for (var m : engine.store().allColdMeta()) ids.add(m.id);
        assertEquals(7, ids.size());
        assertTrue(retried.mapping().values().containsAll(ids));
        engine.close();
    }

    @Test public void migrationRowsKeepSourceRefAndAreNotMergedAway() throws Exception {
        var store = new InMemoryStore();
        var engine = new EpisodicMemoryEngine(store, new EngineConfig());
        var a = row(1, "episode", "同じ文面の記憶", "user", 3, 0);
        var b = row(2, "episode", "同じ文面の記憶", "user", 3, 0); // same body, distinct legacy rows
        var result = LegacyMemoryMigrator.migrate(store, engine, List.of(a, b), NOW, null);
        assertEquals(2, result.migrated());
        assertNotEquals(result.mapping().get(1L), result.mapping().get(2L));
        engine.close();
    }
}
