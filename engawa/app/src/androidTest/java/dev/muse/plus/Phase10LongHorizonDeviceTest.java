package dev.muse.plus;

import android.content.Context;
import android.os.Debug;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RelationshipProfile;
import dev.engawa.episodic.RememberRequest;
import java.io.File;
import java.util.Locale;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 virtual long-horizon test on Android 15 (simulated time, NOT wall-clock): 8 hours of runtime pacing/budget
 * decisions and 365 days of episodic memory on the framework SQLite store (hot/cold gzip chunks, weekly maintenance,
 * deletion, store reopen rehydration, relationship profile). Results are written to logcat (tag EngawaPhase7).
 */
@RunWith(AndroidJUnit4.class)
public class Phase10LongHorizonDeviceTest {
    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;
    private static final long T0 = 1_800_000_000_000L;

    private static RememberRequest episode(String text, String work, String person, int importance, long at) {
        return RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.USER_STATED)
                .work(work).person(person, person.isEmpty() ? "" : "p:" + work + ":" + person)
                .importance(importance).at(at, at).allowMerge(false);
    }

    @Test public void virtual8HoursAnd365DaysOnDevice() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        long pssBefore = Debug.getPss();

        // ---- 8 hours virtual runtime pacing + budget (9600 three-second slots) on ART
        long t0 = System.nanoTime();
        var turbo = new AdaptiveTurbo();
        var budget = new RuntimeBudget();
        int burst = 0, normal = 0, statik = 0, slow = 0, budgetSteps = 0;
        long maxStepNs = 0, burstUntil = -1, nextBurst = 3_600_000L + 120_000L;
        for (int s = 0; s < 9600; s++) {
            long at = 3_600_000L + s * 3000L;
            long s0 = System.nanoTime();
            if (at >= nextBurst) { burstUntil = at + 45_000L; nextBurst += 600_000L; }
            boolean active = at < burstUntil;
            boolean conserve = s >= 3600 && s < 4200;
            boolean thermal = s >= 6000 && s < 6060;
            var signals = new AdaptiveTurbo.Signals(active && s % 2 == 0, active && s % 5 == 0, active && s % 11 == 0,
                    !active, conserve, thermal, false, s % 700 == 699);
            long delay = turbo.next(0, signals, at);
            assertTrue(delay >= AdaptiveTurbo.MIN_GAP_MS && delay <= AdaptiveTurbo.STATIC_MAX_MS);
            if (AdaptiveTurbo.mustSlow(signals)) slow++;
            else if (delay == AdaptiveTurbo.BURST_MS) burst++;
            else if (delay >= AdaptiveTurbo.STATIC_FIRST_MS) statik++;
            else normal++;
            if (s % 2 == 0) {
                var out = budget.step(1_000_000L + s * 3000L, new RuntimeBudget.Inputs(thermal ? 2 : 0, conserve, 80, true, false, false));
                budgetSteps++;
                assertTrue(out.yamnetIntervalMs() == 1000 || out.yamnetIntervalMs() == 1500 || out.yamnetIntervalMs() == 2000
                        || out.yamnetIntervalMs() == 2500);
            }
            maxStepNs = Math.max(maxStepNs, System.nanoTime() - s0);
        }
        long runtime8hMs = (System.nanoTime() - t0) / 1_000_000L;
        assertTrue(burst > 0 && normal > 0 && statik > 0 && slow > 0);

        // ---- 365 days of episodic memory on Android SQLite (hot/cold gzip chunks, reopen/rehydrate)
        String dbName = "phase10-longhorizon-" + SystemClock.elapsedRealtimeNanos() + ".db";
        EngineConfig cfg = new EngineConfig();
        cfg.hotLimit = 64;
        cfg.chunkSize = 32;
        cfg.chunkCacheLimit = 8;
        long earlyId, deletedId;
        AndroidSqliteStore store = new AndroidSqliteStore(context, dbName);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(store, cfg);
        long t1 = System.nanoTime();
        try {
            engine.beginBatch();
            earlyId = engine.remember(episode("最初の合言葉 あおいひかり を灯台の壁に書いた", "灯火の島", "ミナ", 95, T0), T0).id;
            deletedId = -1;
            for (int week = 1; week <= 52; week++) {
                long at = T0 + week * 7 * DAY + 12 * HOUR;
                engine.remember(episode("第" + week + "週 灯火の島 第" + week + "話 ミナと " + (week % 9 + 2) + " 人で見た", "灯火の島", "ミナ",
                        60 + week % 30, at), at);
                String work = week % 2 == 0 ? "星の砦" : "風待ちの図書館";
                long b = engine.remember(episode("第" + week + "週 " + work + " の記録 出来事 " + (week * 13 % 97), work, "", 55, at + HOUR), at + HOUR).id;
                if (week == 10) deletedId = b;
                if (week % 2 == 0) engine.maintain(at + 2 * HOUR);
                if (week == 26) engine.setPreference("music", false, "ミナは大音量の音楽が苦手", MemoryRecord.Provenance.USER_STATED, at);
            }
            engine.endBatch(T0 + 365 * DAY);
            assertTrue(engine.delete(deletedId, T0 + 200 * DAY));
            engine.maintain(T0 + 365 * DAY + HOUR);
            engine.flush();
            var stats = engine.stats();
            final long anchor = earlyId, gone = deletedId;
            RecallResult anchorBefore = engine.recall("あおいひかり 合言葉", T0 + 365 * DAY + 2 * HOUR);
            boolean anchorFound = anchorBefore.hits.stream().anyMatch(h -> h.record.id == anchor);
            assertTrue("deleted memory stays deleted after a year", engine.recall("風待ちの図書館 出来事 " + (10 * 13 % 97),
                    T0 + 365 * DAY + 2 * HOUR).hits.stream().noneMatch(h -> h.record.id == gone));
            RelationshipProfile profile = engine.relationship(T0 + 365 * DAY + 2 * HOUR);
            assertTrue(profile.preferences.stream().anyMatch(p -> "music".equals(p.topic) && !p.liked));
            engine.close();

            // Reopen the SQLite database: cold tier rehydrates on demand; deleted memory stays gone.
            AndroidSqliteStore store2 = new AndroidSqliteStore(context, dbName);
            EpisodicMemoryEngine engine2 = new EpisodicMemoryEngine(store2, cfg);
            boolean anchorAfterReopen = engine2.recall("あおいひかり 合言葉", T0 + 365 * DAY + 3 * HOUR)
                    .hits.stream().anyMatch(h -> h.record.id == anchor);
            boolean deletedAfterReopen = engine2.recall("風待ちの図書館 出来事 " + (10 * 13 % 97), T0 + 365 * DAY + 3 * HOUR)
                    .hits.stream().anyMatch(h -> h.record.id == gone);
            long recallNs0 = System.nanoTime();
            boolean coldRehydrate = !engine2.recall("星の砦 第50週 の記録", T0 + 365 * DAY + 3 * HOUR).isEmpty();
            long coldRecallMs = (System.nanoTime() - recallNs0) / 1_000_000L;
            assertFalse("deleted memory stays gone after SQLite reopen", deletedAfterReopen);
            assertTrue("cold tier populated and gzip blob bounded", stats.cold > 0 && stats.coldChunks > 0
                    && stats.coldChunkBlobBytes > 0 && stats.coldChunkBlobBytes <= stats.coldChunkRawBytes + 1024 * stats.coldChunks);
            assertTrue("hot tier bounded", stats.hot <= cfg.hotLimit);
            long si = 0;
            for (File f : new File(context.getDatabasePath(dbName).getParentFile().getAbsolutePath()).listFiles((d, n) -> n.startsWith(dbName))) si += f.length();
            long memory365Ms = (System.nanoTime() - t1) / 1_000_000L;
            long pssAfter = Debug.getPss();
            String line = String.format(Locale.ROOT,
                    "longhorizon device=%s sdk=%d runtime8hSlots=9600 normal=%d burst=%d static=%d slow=%d budgetSteps=%d "
                            + "maxStepUs=%.1f runtime8hMs=%d days=365 records=%d hot=%d cold=%d tombstones=%d coldChunks=%d "
                            + "blobBytes=%d rawBytes=%d anchorFound=%s anchorAfterReopen=%s coldRehydrated=%s coldRecallMs=%d "
                            + "memory365Ms=%d dbFilesBytes=%d pssBeforeKb=%d pssAfterKb=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, normal, burst, statik, slow, budgetSteps,
                    maxStepNs / 1000.0, runtime8hMs, stats.hot + stats.cold, stats.hot, stats.cold, stats.tombstones,
                    stats.coldChunks, stats.coldChunkBlobBytes, stats.coldChunkRawBytes, anchorFound, anchorAfterReopen,
                    coldRehydrate, coldRecallMs, memory365Ms, si, pssBefore, pssAfter);
            Phase7Metrics.write("longhorizon_device", line);
            System.out.println("EngawaPhase10 " + line);
            assertTrue("anchor memory recallable after a year on SQLite", anchorFound);
            assertTrue("anchor memory recallable after SQLite reopen", anchorAfterReopen);
            assertTrue("cold records recallable after reopen", coldRehydrate);
        } finally {
            try { engine.close(); } catch (RuntimeException ignored) {}
            try { context.deleteDatabase(dbName); } catch (RuntimeException ignored) {}
        }
    }
}
