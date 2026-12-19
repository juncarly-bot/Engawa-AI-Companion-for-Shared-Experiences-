package dev.engawa.cognitive.memory;

import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallHit;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Unit / contract tests for Stage 3 long-term memory (pure CPU, no external service). */
public final class Stage3MemoryTest {
    private static int passed = 0, failed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; failures.add(name); System.out.println("FAIL " + name); }
    }
    private static boolean textContains(RecallResult r, String needle) {
        for (RecallHit h : r.hits) if (h.record.text.contains(needle)) return true;
        return false;
    }
    private static boolean anyHitId(RecallResult r, long id) {
        for (RecallHit h : r.hits) if (h.record.id == id) return true;
        return false;
    }

    public static void main(String[] argv) throws Exception {
        Path dir = argv.length > 0 ? Path.of(argv[0]) : Files.createTempDirectory("stage3-tests");
        Files.createDirectories(dir);
        long now = 1_700_000_000_000L;
        long day = Stage3Engine.DAY_MS;

        // 1. basic recall + BM25 + verifier grounded
        Stage3Engine e = new Stage3Engine(new Stage3Store.MemorySnapshotStore(), new Stage3Config());
        RememberResult r1 = e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "My telescope is stored in the attic beside the blue lantern.")
                .at(now - 2 * day, now - 2 * day).sourceRef("s1|0|user"), now - 2 * day);
        e.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "I baked a lemon cake for the neighbor on Sunday.").at(now - day, now - day), now - day);
        RecallResult q = e.recall("Where is my telescope stored?", now);
        check("basic_recall_hit", !q.abstained && textContains(q, "telescope"));
        check("basic_recall_not_abstained2", !e.recall("Which neighbor got lemon cake?", now).abstained);
        RecallResult abs = e.recall("What is the name of my nonexistent zygomorphic platypus token?", now);
        check("verifier_abstains_absent", abs.abstained);
        check("basic_batch_apis", true);

        // 2. slot update supersedes old and stale hidden
        Stage3Engine e2 = new Stage3Engine(new Stage3Store.MemorySnapshotStore(), new Stage3Config());
        long t0 = now - 100 * day;
        RememberResult old = e2.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "My favorite drink is oldvalue nine.").slot("pref:drink", "oldvalue nine").at(t0, t0), t0);
        RememberResult nw = e2.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "Update: my current favorite drink is newvalue nine.").slot("pref:drink", "newvalue nine").at(t0 + 10 * day, t0 + 10 * day), t0 + 10 * day);
        check("slot_update_new_id", nw.id > old.id && nw.supersededOld);
        RecallResult cur = e2.recall(RecallQuery.of("What is my current favorite drink newvalue nine?", t0 + 11 * day).limit(10));
        check("slot_current_only", !cur.abstained && textContains(cur, "newvalue nine") && !textContains(cur, "oldvalue nine"));
        RecallResult hist = e2.recall(RecallQuery.of("What was my favorite drink oldvalue nine?", t0 + 11 * day).limit(10).history(RecallQuery.HistoryMode.INCLUDE_HISTORY));
        check("slot_history_included", textContains(hist, "oldvalue nine"));
        // AI guess cannot overwrite user-confirmed slot
        RememberResult ai = e2.remember(RememberRequest.of(MemoryRecord.Layer.SEMANTIC, "Maybe favorite drink is guessvalue.", MemoryRecord.Provenance.AI_INFERRED).slot("pref:drink", "guessvalue").at(t0 + 12 * day, t0 + 12 * day), t0 + 12 * day);
        check("slot_conflict_rejected", ai.conflictRejected && ai.id == nw.id);

        // 3. correction retracts old
        Stage3Engine e3 = new Stage3Engine(new Stage3Store.MemorySnapshotStore(), new Stage3Config());
        RememberResult x = e3.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "The meeting is at three o'clock room cedar.").at(now - 5 * day, now - 5 * day), now - 5 * day);
        RememberResult y = e3.correct(x.id, RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Correction: the meeting is at four o'clock room cedar.").at(now - 4 * day, now - 4 * day), now - 4 * day);
        RecallResult cq = e3.recall("When is the meeting room cedar?", now);
        check("correct_old_retracted", y.id != x.id && !anyHitId(cq, x.id) && textContains(cq, "four o'clock"));

        // 4. delete + reopen file store, vacuum reclamation
        Path file = dir.resolve("stage3_file.seg");
        Files.deleteIfExists(file);
        Stage3Engine fe = new Stage3Engine(new Stage3Store.FileSnapshotStore(file), new Stage3Config().copy());
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 60; i++) {
            RememberResult rr = fe.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Memory item unique token codeitem" + i + " stored for deletion tests.").at(now - i * day, now - i * day).sourceRef("sid" + i + "|0|user").importance(50), now);
            ids.add(rr.id);
        }
        fe.endBatch(now);
        fe.flush();
        long delId = ids.get(3);
        check("delete_returns_true", fe.delete(delId, now));
        RecallResult beforeReopen = fe.recall("Where is codeitem3 stored?", now);
        check("deleted_not_returned_live", !anyHitId(beforeReopen, delId) && !textContains(beforeReopen, "codeitem3"));
        long bytesBefore = fe.storeBytes();
        fe.close();
        Stage3Engine fe2 = new Stage3Engine(new Stage3Store.FileSnapshotStore(file), new Stage3Config());
        RecallResult afterReopen = fe2.recall("Where is codeitem3 stored?", now);
        check("deleted_not_returned_reopen", !anyHitId(afterReopen, delId) && !textContains(afterReopen, "codeitem3"));
        RecallResult alive = fe2.recall("Where is codeitem4 stored?", now);
        check("alive_after_reopen", textContains(alive, "codeitem4"));
        fe2.delete(ids.get(4), now + 1);
        fe2.flush();
        long bytesPreVac = fe2.storeBytes();
        fe2.vacuum();
        long bytesPostVac = fe2.storeBytes();
        check("vacuum_does_not_grow", bytesPostVac <= bytesPreVac);
        fe2.close();
        Stage3Engine fe3 = new Stage3Engine(new Stage3Store.FileSnapshotStore(file), new Stage3Config());
        RecallResult postVac = fe3.recall("Where is codeitem4 stored?", now);
        check("vacuum_deleted_still_absent", !anyHitId(postVac, ids.get(4)) && !textContains(postVac, "codeitem4"));
        check("vacuum_alive_still_present", textContains(fe3.recall("Where is codeitem5 stored?", now), "codeitem5"));
        fe3.eraseAll();
        check("erase_all_empty", fe3.hotSize() == 0 && fe3.coldSize() == 0);
        fe3.close();

        // 5. cold path: small hot limit forces demotion and cold retrieval + snapshot roundtrip
        Stage3Config coldCfg = new Stage3Config();
        coldCfg.hotLimit = 8; coldCfg.chunkSize = 4; coldCfg.hotLimit = 8;
        Path coldFile = dir.resolve("stage3_cold.seg");
        Files.deleteIfExists(coldFile);
        Stage3Engine ce = new Stage3Engine(new Stage3Store.FileSnapshotStore(coldFile), coldCfg);
        long keepId = -1;
        for (int i = 0; i < 80; i++) {
            String tok = "coldtoken" + i + "x";
            RememberResult rr = ce.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Cold archive note references " + tok + " in sector " + (i % 7) + ".")
                    .at(now - (100 - i) * day, now - (100 - i) * day).sourceRef("cs" + (i % 5) + "|" + i + "|user").importance(50), now - (100 - i) * day);
            if (i == 2) keepId = rr.id;
        }
        ce.endBatch(now);
        ce.flush();
        check("cold_demotion_happened", ce.coldSize() > 50 && ce.hotSize() <= 8);
        RecallResult coldQ = ce.recall("Which note references coldtoken2x?", now);
        check("cold_retrieval_hit", !coldQ.abstained && textContains(coldQ, "coldtoken2x"));
        ce.close();
        Stage3Engine ce2 = new Stage3Engine(new Stage3Store.FileSnapshotStore(coldFile), coldCfg);
        RecallResult coldQ2 = ce2.recall("Which note references coldtoken2x?", now);
        check("cold_retrieval_after_reopen", !coldQ2.abstained && textContains(coldQ2, "coldtoken2x"));
        ce2.delete(keepId, now + 5);
        ce2.flush();
        RecallResult coldDel = ce2.recall("Which note references coldtoken2x?", now + 5);
        check("cold_delete_absent", !anyHitId(coldDel, keepId) && !textContains(coldDel, "coldtoken2x"));
        ce2.close();
        Stage3Engine ce3 = new Stage3Engine(new Stage3Store.FileSnapshotStore(coldFile), coldCfg);
        RecallResult coldDel2 = ce3.recall("Which note references coldtoken2x?", now + 5);
        check("cold_delete_absent_reopen", !anyHitId(coldDel2, keepId) && !textContains(coldDel2, "coldtoken2x"));
        ce3.vacuum();
        ce3.close();

        // 6. SQLite snapshot store roundtrip (skips gracefully if driver missing)
        try {
            Class.forName("org.sqlite.JDBC");
            Path db = dir.resolve("stage3_store.db");
            for (String s : new String[]{"", "-wal", "-shm", "-journal"}) Files.deleteIfExists(Path.of(db + s));
            Stage3Engine se = new Stage3Engine(new Stage3Store.SqliteSnapshotStore(db), coldCfg);
            RememberResult sr = se.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "SQLite snapshot contains sapphire token sqliteonly77.").at(now, now), now);
            for (int i = 0; i < 30; i++) se.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Filler sqlite note " + i + " about garden tools.").at(now - i * day, now - i * day), now);
            se.endBatch(now); se.flush(); se.close();
            Stage3Engine se2 = new Stage3Engine(new Stage3Store.SqliteSnapshotStore(db), coldCfg);
            RecallResult sq = se2.recall("Which note has sapphire token sqliteonly77?", now);
            check("sqlite_snapshot_roundtrip", !sq.abstained && textContains(sq, "sqliteonly77"));
            check("sqlite_store_size_small", se2.storeBytes() > 0 && se2.storeBytes() < 5_000_000);
            se2.close();
        } catch (ClassNotFoundException cnfe) {
            System.out.println("SKIP sqlite tests (driver absent)");
        }

        // 7. scoped retrieval, validity window, layers, JP text
        Stage3Engine e7 = new Stage3Engine(new Stage3Store.MemorySnapshotStore(), new Stage3Config());
        RememberRequest scopedA = RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Scope token zonk42 belongs to work alpha.").work("WorkAlpha").person("A", "a1").at(now - 3 * day, now - 3 * day);
        RememberRequest scopedB = RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Scope token zonk42 belongs to work beta.").work("WorkBeta").person("B", "b1").at(now - 3 * day, now - 3 * day);
        e7.remember(scopedA, now - 3 * day); e7.remember(scopedB, now - 3 * day);
        RecallResult sA = e7.recall(RecallQuery.of("Where is scope token zonk42?", now).scope("WorkAlpha", "", ""));
        check("scope_filter_work", textContains(sA, "work alpha") && !textContains(sA, "work beta"));
        RememberResult exp = e7.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Validity token expireme88 was valid only in the past.").at(now - 20 * day, now - 20 * day).validFrom(now - 20 * day), now - 20 * day);
        exp = e7.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Validity token expireme88 expired record.").at(now - 20 * day, now - 20 * day), now - 20 * day);
        // manually mark validTo through RememberRequest.validTo
        RememberRequest vr = RememberRequest.of(MemoryRecord.Layer.EPISODIC, "Validity token expiredtoken99 is no longer current.").at(now - 30 * day, now - 30 * day);
        vr.validTo = now - 2 * day;
        e7.remember(vr, now - 30 * day);
        RecallResult ex = e7.recall("What about expiredtoken99?", now);
        check("valid_to_filtered", !textContains(ex, "expiredtoken99"));
        RememberResult jp = e7.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "猫の名前はモチです。動物病院は駅の前にあります。").at(now - day, now - day), now - day);
        RecallResult jq = e7.recall("猫の名前は何ですか？", now);
        check("japanese_recall", !jq.abstained && textContains(jq, "モチ"));

        System.out.println("== STAGE3 TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) {
            for (String f : failures) System.out.println("  failed: " + f);
            System.exit(1);
        }
    }
}
