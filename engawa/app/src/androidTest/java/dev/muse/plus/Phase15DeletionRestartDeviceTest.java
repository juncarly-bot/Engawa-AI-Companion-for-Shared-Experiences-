package dev.muse.plus;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * PS-02/RR-01 dedicated-device process-kill + restart check (opt-in flag only; skipped in normal CI runs).
 *
 * <p>Run only on a dedicated emulator/device with:
 * {@code am instrument -w -e phase15Kill 1 -e class dev.muse.plus.Phase15DeletionRestartDeviceTest#phase1_deleteAllThenAbruptProcessKill dev.muse.plus.test/androidx.test.runner.AndroidJUnitRunner}
 * then, after the process has died, run phase2_restartRecoveryLeavesNoRecallableMemory the same way. Synthetic data only.</p>
 */
@RunWith(AndroidJUnit4.class)
public class Phase15DeletionRestartDeviceTest {
    private static final String DB = "phase15-kill-restart.db";
    private static final String EMAIL = "phase15-synthetic@example.invalid";
    private static final String QUERY = "海辺";

    private static boolean enabled() {
        return "1".equals(InstrumentationRegistry.getArguments().getString("phase15Kill"));
    }

    private static Object field(Object target, String name) throws Exception {
        Field f = target.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(target);
    }

    @Test public void phase1_deleteAllThenAbruptProcessKill() throws Exception {
        Assume.assumeTrue("phase15Kill=1 required", enabled());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        context.deleteDatabase(DB);
        Store store = Store.get(context);
        store.clearAll();
        CompanionMemory mem = new CompanionMemory(store, DB);
        ExecutorService worker = (ExecutorService) field(mem, "worker");
        mem.awaitReady(8_000);
        long id = store.add("episode", "監査用の合成記憶: 海辺で " + EMAIL + " について話した", "user", 5, 100);
        assertTrue("seed row stored", id > 0);
        mem.awaitReady(8_000);
        EpisodicMemoryEngine engine = (EpisodicMemoryEngine) field(mem, "engine");
        assertNotNull("engine ready", engine);
        long now = System.currentTimeMillis();
        RecallResult before = engine.recall(RecallQuery.of(QUERY, now).scope("", "", "").limit(5).allowBrowse(true));
        assertFalse("seed memory recallable before deletion", before.hits.isEmpty());

        // Hold the single CompanionMemory worker so only the synchronous durable path can run during clearAll.
        CountDownLatch blockerEntered = new CountDownLatch(1);
        CountDownLatch never = new CountDownLatch(1);
        worker.execute(() -> {
            blockerEntered.countDown();
            try { never.await(); } catch (InterruptedException ignored) { }
        });
        assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));
        store.clearAll();
        assertTrue("Store rows erased", store.rows("memory", 200).isEmpty());
        assertTrue("wipe marker committed", store.episodeWipeGeneration() > 0);
        // Abrupt process death before the queued async erase completes and without closing SQLite cleanly.
        Runtime.getRuntime().halt(0);
    }

    @Test public void phase2_restartRecoveryLeavesNoRecallableMemory() throws Exception {
        Assume.assumeTrue("phase15Kill=1 required", enabled());
        Context context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        Store store = Store.get(context); // constructor completes Store-side pending wipe recovery
        long pendingMarker = store.episodeWipeGeneration();
        CompanionMemory mem = new CompanionMemory(store, DB);
        ExecutorService worker = (ExecutorService) field(mem, "worker");
        try {
            mem.awaitReady(8_000);
            EpisodicMemoryEngine engine = (EpisodicMemoryEngine) field(mem, "engine");
            assertNotNull("engine ready after restart recovery", engine);
            long now = System.currentTimeMillis();
            RecallResult after = engine.recall(RecallQuery.of(QUERY, now).scope("", "", "").limit(5).allowBrowse(true));
            assertTrue("deleted memory must NOT be recallable after process-kill restart, hits=" + after.hits.size(),
                    after.hits.isEmpty());
            assertTrue("Store memory rows empty", store.rows("memory", 200).isEmpty());
            assertTrue("narrative table empty", store.narrative().keys("").isEmpty());
            assertEquals("durable wipe marker completed after startup erase", 0L, store.episodeWipeGeneration());
            assertTrue("phase1 left a pending marker or startup reconciliation erased the reseeded DB",
                    pendingMarker > 0 || after.hits.isEmpty());
        } finally {
            store.memorySink(null);
            mem.close();
            worker.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(DB);
        }
    }
}
