package dev.muse.plus;

import android.content.Context;
import android.content.Intent;
import android.os.Looper;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

/**
 * Phase 15 adapted independent-audit privacy probes (desired post-fix behavior).
 * Derived from AuditPrivacyProbeTest @ 505e3eb in a throw-away copy; the audit branch itself is unchanged.
 * All tokens are synthetic.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class AuditPrivacyProbeTest {
    private static final String WORK = "星降るアニメ 第3話";
    private static final String SYNTH_EMAIL = "audit-synthetic@example.invalid";
    private static final String SYNTH_CARD = "4111 1111 1111 1111";
    private static final String SYNTH_PHONE = "090-1234-5678";

    private static Field field(Class<?> type, String name) throws Exception {
        Field f = type.getDeclaredField(name);
        f.setAccessible(true);
        return f;
    }

    private static Object get(Object target, String name) throws Exception {
        return field(target.getClass(), name).get(target);
    }

    private static void setStatic(Class<?> type, String name, Object value) throws Exception {
        field(type, name).set(null, value);
    }

    @Before public void resetProcessSingletons() throws Exception {
        setStatic(Store.class, "instance", null);
        setStatic(MuseOverlay.class, "active", null);
        setStatic(ScreenAccess.class, "active", null);
        setStatic(CompanionMemory.class, "instance", null);
        LifeHost.reset();
    }

    private static Store freshStore(Context context) {
        Store store = Store.get(context);
        store.clearAll();
        return store;
    }

    // ------------------------------------------------------------------ P1: PII filter + package exclusion (desired)

    @Test public void probe_rulesConfidentialDetectsStructuredPiiAndWildcardBlocksDialerOrMessaging() {
        assertTrue("raw synthetic card number must be detected", Rules.confidential(SYNTH_CARD));
        assertTrue("raw synthetic numeric card must be detected", Rules.confidential("4111111111111111"));
        assertTrue("synthetic email must be detected", Rules.confidential("contact " + SYNTH_EMAIL));
        assertTrue("synthetic phone number must be detected", Rules.confidential(SYNTH_PHONE));
        assertTrue("synthetic MyNumber-like 12 digits must be detected", Rules.confidential("1234 5678 9012"));
        assertTrue("bare synthetic one-time code must be detected", Rules.confidential("482913"));
        assertTrue(Rules.confidential("カード番号 " + SYNTH_CARD));
        assertTrue(Rules.confidential("password: synthetic"));
        assertTrue(Rules.confidential("認証コード 482913"));
        assertTrue(Rules.confidential("暗証番号 1234"));
        assertFalse("ordinary numbers stay safe", Rules.confidential("2026"));
        assertFalse("ordinary numbers stay safe", Rules.confidential("score 123456"));

        String wildcard = "*";
        assertFalse("systemui must stay denied even when explicitly allowed",
                Rules.permittedPackage("com.android.systemui", "com.android.systemui", ""));
        assertFalse("settings must stay denied", Rules.permittedPackage("com.android.settings", "com.android.settings", ""));
        assertFalse("gms must stay denied", Rules.permittedPackage("com.google.android.gms", "com.google.android.gms", ""));
        assertFalse("password manager must stay denied",
                Rules.permittedPackage("com.bitwarden.mobile", "com.bitwarden.mobile", ""));
        assertFalse("authenticator must stay denied",
                Rules.permittedPackage("com.google.android.apps.authenticator2", "com.google.android.apps.authenticator2", ""));
        assertFalse("Google Messages must stay denied",
                Rules.permittedPackage("com.google.android.apps.messaging", "com.google.android.apps.messaging", ""));
        assertFalse("AOSP SMS app must stay denied", Rules.permittedPackage("com.android.mms", "com.android.mms", ""));
        assertFalse("Gboard IME must stay denied",
                Rules.permittedPackage("com.google.android.inputmethod.latin", "com.google.android.inputmethod.latin", ""));
        assertFalse("bank blocked under wildcard", Rules.permittedPackage("com.rakuten.bank", wildcard, ""));
        assertTrue("bank allowed by explicit allow entry", Rules.permittedPackage("com.rakuten.bank", "com.rakuten.bank", ""));
        assertFalse("PS-05: dialer blocked under wildcard", Rules.permittedPackage("com.android.dialer", wildcard, ""));
        assertFalse("PS-05: contacts blocked under wildcard", Rules.permittedPackage("com.android.contacts", wildcard, ""));
        assertFalse("PS-05: WhatsApp blocked under wildcard", Rules.permittedPackage("com.whatsapp", wildcard, ""));
        assertFalse("PS-05: Telegram blocked under wildcard", Rules.permittedPackage("org.telegram.messenger", wildcard, ""));
        assertFalse("PS-05: LINE blocked under wildcard", Rules.permittedPackage("jp.naver.line.android", wildcard, ""));
    }

    @Test public void probe_rawPiiBlockedForAutomaticSourcesAndKeywordSecretsStillBlocked() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String body = "連絡先 " + SYNTH_EMAIL + " " + SYNTH_PHONE + " カード " + SYNTH_CARD;
        long id = store.add("episode", body, "ai", 3, 80);
        assertEquals("raw synthetic PII from an automatic AI source must be rejected", -1L, id);
        boolean found = false;
        for (var row : store.rows("memory", 50)) if (row.optString("body").contains(SYNTH_EMAIL)) found = true;
        assertFalse("automatic PII row must not be persisted/recalled", found);

        long blocked = store.add("episode", "password: synthetic-secret-value", "ai", 3, 80);
        assertEquals("keyword-bearing automatic secret is blocked", -1L, blocked);
        long chat = store.add("chat", "password: synthetic-chat-secret", "user", 3, 100);
        assertTrue("user-authored chat stays editable/intentional", chat > 0);
    }

    // ------------------------------------------------------------------ P2: durable episodic erase across kill (desired)

    @Test public void probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsNotRecallable() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String dbName = "audit-episodic-kill.db";
        context.deleteDatabase(dbName);
        CompanionMemory mem = new CompanionMemory(store, dbName);
        ExecutorService worker = (ExecutorService) get(mem, "worker");
        CountDownLatch release = new CountDownLatch(1);
        try {
            mem.awaitReady(8_000);
            String memory = "監査用の合成記憶: 海辺で " + SYNTH_EMAIL + " について話した";
            long id = store.add("episode", memory, "user", 5, 100);
            assertTrue("probe precondition: synthetic Store row must be stored", id > 0);
            mem.awaitReady(8_000);
            EpisodicMemoryEngine before = (EpisodicMemoryEngine) get(mem, "engine");
            assertNotNull("probe precondition: episodic engine must be ready", before);
            long now = System.currentTimeMillis();
            RecallResult first = before.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
            assertFalse("probe precondition: mirrored memory must be recallable before deletion", first.hits.isEmpty());

            CountDownLatch blockerEntered = new CountDownLatch(1);
            worker.execute(() -> {
                blockerEntered.countDown();
                try { release.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            });
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

            store.clearAll();
            assertTrue("Store rows are gone after clearAll", store.rows("memory", 200).isEmpty());
            assertTrue("narrative table is empty after clearAll", store.narrative().keys("").isEmpty());

            // Immediate process death simulation: the queued async eraser never ran.
            AndroidSqliteStore restartedStore = new AndroidSqliteStore(context, dbName);
            EpisodicMemoryEngine restarted = new EpisodicMemoryEngine(restartedStore, new EngineConfig());
            try {
                LegacyMemoryMigrator.migrate(restartedStore, restarted, store.rows("memory", 10_000), now, null);
                RecallResult after = restarted.recall(
                        RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
                assertTrue("PS-02: deleted memory must NOT survive delete-all after restart, hits=" + after.hits.size(),
                        after.hits.isEmpty());
            } finally {
                restarted.close();
                restartedStore.close();
            }
        } finally {
            release.countDown();
            store.memorySink(null);
            mem.close();
            worker.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(dbName);
        }
    }

    @Test public void probe_workDeleteDurableBeforeBlockedWorkerAndStartupRecovery() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String dbName = "audit-episodic-workkill.db";
        context.deleteDatabase(dbName);
        CompanionMemory mem = new CompanionMemory(store, dbName);
        ExecutorService worker = (ExecutorService) get(mem, "worker");
        CountDownLatch release = new CountDownLatch(1);
        CompanionMemory restarted = null;
        try {
            mem.awaitReady(8_000);
            long id = store.add("episode", "作品指定「" + WORK + "」 の思い出: 海辺で " + SYNTH_EMAIL + " について話した", "user", 5, 100);
            assertTrue(id > 0);
            mem.awaitReady(8_000);
            EpisodicMemoryEngine before = (EpisodicMemoryEngine) get(mem, "engine");
            long now = System.currentTimeMillis();
            assertFalse("probe precondition: work memory mirrored",
                    before.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());

            CountDownLatch blockerEntered = new CountDownLatch(1);
            worker.execute(() -> {
                blockerEntered.countDown();
                try { release.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            });
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

            var refs = store.deleteWorkEntries(WORK, "work-key-3");
            assertFalse("tagged work memories removed from Store", refs.isEmpty());
            assertTrue(store.rows("memory", 200).isEmpty());
            assertFalse("PS-02/PS-08: durable work tombstone committed before async worker", store.pendingWorkDeletes().isEmpty());

            // Kill/restart simulation before the blocked worker applies the marker.
            restarted = new CompanionMemory(store, dbName);
            restarted.awaitReady(8_000);
            EpisodicMemoryEngine re = (EpisodicMemoryEngine) get(restarted, "engine");
            RecallResult after = re.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
            assertTrue("work deletion must survive kill/restart, hits=" + after.hits.size(), after.hits.isEmpty());
            assertTrue("work/entry tombstones reconciled on startup",
                    store.pendingWorkDeletes().isEmpty() && store.pendingEntryDeletes().isEmpty());
        } finally {
            release.countDown();
            store.memorySink(null);
            mem.close();
            if (restarted != null) {
                ExecutorService rw = (ExecutorService) get(restarted, "worker");
                restarted.close();
                rw.awaitTermination(8, TimeUnit.SECONDS);
            }
            worker.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(dbName);
        }
    }

    @Test public void probe_deleteAllDbWriteFailureDoesNotDeleteOrReportSuccess() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        long id = store.add("episode", "海辺の合成記憶 2026年", "user", 5, 100);
        assertTrue(id > 0);
        store.narrative().write("bond", "synthetic-bond");
        long wipeBefore = store.episodeWipeGeneration();
        store.deletionFaultHook(operation -> { throw new java.io.IOException("injected marker failure"); });
        boolean threw = false;
        try { store.clearAll(); } catch (IllegalStateException expected) { threw = true; } finally { store.deletionFaultHook(null); }
        assertTrue("PS-02: clearAll must throw when deletion-state persistence fails", threw);
        assertFalse("data must NOT be deleted before the durable marker commits", store.rows("memory", 50).isEmpty());
        assertEquals("synthetic-bond", store.narrative().read("bond"));
        assertEquals("failed transaction must not change the wipe marker generation", wipeBefore, store.episodeWipeGeneration());
        store.clearAll();
        assertTrue(store.rows("memory", 50).isEmpty());
        assertTrue(store.narrative().keys("").isEmpty());
    }

    @Test public void probe_startupRecoveryErasesSeededEpisodicDbAndEraseFailureNeverReportsSuccess() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String dbName = "audit-episodic-startup.db";
        context.deleteDatabase(dbName);
        long now = System.currentTimeMillis();
        AndroidSqliteStore st = new AndroidSqliteStore(context, dbName);
        EpisodicMemoryEngine eng = new EpisodicMemoryEngine(st, new EngineConfig());
        eng.remember(RememberRequest.of(MemoryRecord.Layer.EPISODIC, "海辺で " + SYNTH_EMAIL + " と話した",
                MemoryRecord.Provenance.USER_STATED).work(WORK), now);
        eng.flush();
        eng.close();
        st.close();
        // Precondition: seeded DB recalls the synthetic memory.
        AndroidSqliteStore checkSt = new AndroidSqliteStore(context, dbName);
        EpisodicMemoryEngine check = new EpisodicMemoryEngine(checkSt, new EngineConfig());
        assertFalse(check.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
        check.close();
        checkSt.close();

        // clearAll commits the wipe marker, then the synchronous episodic erase fails.
        store.memorySink(new Store.MemorySink() {
            @Override public void onEntryChanged(long id) {}
            @Override public void onEntryDeleted(long id) {}
            @Override public void onCleared() { throw new IllegalStateException("episodic erase failed"); }
            @Override public void onClearedSynchronously(long generation) { throw new IllegalStateException("episodic erase failed"); }
        });
        store.add("episode", "海辺の合成記憶", "user", 5, 100);
        boolean threw = false;
        try { store.clearAll(); } catch (IllegalStateException expected) { threw = true; }
        assertTrue("PS-02: episodic erase failure must not report delete success", threw);
        assertTrue("wipe marker stays durable after erase failure", store.episodeWipeGeneration() > 0);
        assertTrue("Store rows cleared synchronously", store.rows("memory", 50).isEmpty());
        AndroidSqliteStore stillSt = new AndroidSqliteStore(context, dbName);
        EpisodicMemoryEngine still = new EpisodicMemoryEngine(stillSt, new EngineConfig());
        assertFalse("episodic rows remain until recovery (fail-closed marker holds)",
                still.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
        still.close();
        stillSt.close();

        // Immediate restart: CompanionMemory startup recovery erases the DB BEFORE constructing/migrating.
        CompanionMemory recovered = new CompanionMemory(store, dbName);
        ExecutorService rw = (ExecutorService) get(recovered, "worker");
        try {
            recovered.awaitReady(8_000);
            EpisodicMemoryEngine re = (EpisodicMemoryEngine) get(recovered, "engine");
            assertNotNull("engine ready after recovery", re);
            assertTrue("startup recovery must erase the seeded episodic DB",
                    re.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
            assertEquals("wipe marker cleared only after recovery erase succeeds", 0L, store.episodeWipeGeneration());
        } finally {
            store.memorySink(null);
            recovered.close();
            rw.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(dbName);
        }
    }

    @Test public void probe_doubleDeleteAndMissingRowReconciliation() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String dbName = "audit-episodic-double.db";
        context.deleteDatabase(dbName);
        CompanionMemory mem = new CompanionMemory(store, dbName);
        ExecutorService worker = (ExecutorService) get(mem, "worker");
        try {
            mem.awaitReady(8_000);
            long id = store.add("episode", "海辺の合成記憶 " + SYNTH_EMAIL, "user", 5, 100);
            assertTrue(id > 0);
            mem.awaitReady(8_000);
            long g0 = store.deletionGeneration();
            store.delete(id);
            long g1 = store.deletionGeneration();
            store.delete(id); // double delete must be idempotent and not delete/recreate anything
            long g2 = store.deletionGeneration();
            assertTrue(g1 > g0);
            assertEquals("double delete must not bump generation again", g1, g2);
            mem.awaitReady(8_000);
            EpisodicMemoryEngine eng = (EpisodicMemoryEngine) get(mem, "engine");
            long now = System.currentTimeMillis();
            assertTrue("deleted memory not recallable",
                    eng.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
            assertTrue("entry tombstones reconciled", store.pendingEntryDeletes().isEmpty());

            // Row disappearing without a deletion marker (legacy/manual corruption) is reconciled at startup.
            long id2 = store.add("episode", "時計台の合成記憶 " + SYNTH_EMAIL, "user", 5, 100);
            assertTrue(id2 > 0);
            mem.awaitReady(8_000);
            assertFalse(eng.recall(RecallQuery.of("時計台", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
            store.memorySink(null);
            mem.close();
            worker.awaitTermination(8, TimeUnit.SECONDS);
            store.getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(id2)});
            CompanionMemory reopened = new CompanionMemory(store, dbName);
            ExecutorService rw = (ExecutorService) get(reopened, "worker");
            try {
                reopened.awaitReady(8_000);
                EpisodicMemoryEngine re = (EpisodicMemoryEngine) get(reopened, "engine");
                assertTrue("startup reconciliation removes episodic rows mapped to missing Store rows",
                        re.recall(RecallQuery.of("時計台", now).scope("", "", "").limit(5).allowBrowse(true)).hits.isEmpty());
            } finally {
                store.memorySink(null);
                reopened.close();
                rw.awaitTermination(8, TimeUnit.SECONDS);
            }
        } finally {
            store.memorySink(null);
            try { mem.close(); } catch (RuntimeException ignored) {}
            worker.awaitTermination(8, TimeUnit.SECONDS);
            context.deleteDatabase(dbName);
        }
    }

    // ------------------------------------------------------------------ P3: stale narrative save after wipe (desired)

    @Test public void probe_postWipeStaleSaveNarrativeDoesNotRecreateWorkBondAndPredictions() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit()
                .putBoolean("narrativeMemory", true)
                .putBoolean("observe", true)
                .putString("mode", "auto")
                .putString("workTitle", WORK)
                .commit();
        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            NarrativeMemory narrative = (NarrativeMemory) get(overlay, "narrative");
            assertNotNull("probe precondition: narrative memory must be open", narrative);
            NarrativeMemory.WorkRef ref = NarrativeMemory.ref(WORK);
            long now = System.currentTimeMillis();
            narrative.bind(ref, "com.example.video", "動画", "00:10 / 24:00", now);
            narrative.bind(ref, "com.example.video", "動画", "00:30 / 24:00", now + 20_000);
            assertTrue("probe precondition: narrative must be dirty after observing", narrative.dirty());
            Runnable saveNarrative = (Runnable) get(overlay, "saveNarrative");
            saveNarrative.run(); // establish persisted pre-wipe narrative rows
            assertFalse("probe precondition: narrative persisted before wipe", store.narrative().keys("").isEmpty());

            // Simulate confirmDelete without prepareForWipe (harder race): epoch must fail closed on its own.
            store.clearAll();
            LifeHost.reset();
            assertTrue("narrative table cleared by delete-all", store.narrative().keys("").isEmpty());

            saveNarrative.run(); // queued/early callback (screen-off/delayed save/refreshSettings)
            var keys = store.narrative().keys("");
            assertTrue("PS-03: stale saveNarrative must NOT recreate narrative rows (keys=" + keys + ")", keys.isEmpty());
            assertNull("PS-03: deleted work graph absent", store.narrative().read("work:" + ref.key()));

            // Direct old-handle save also fails closed at Store.narrative commit boundary.
            narrative.save();
            assertTrue("PS-03: stale NarrativeMemory handle cannot write back", store.narrative().keys("").isEmpty());

            // Screen-off receiver delivered in the wipe window must not write prefs or narrative.
            var display = (android.content.BroadcastReceiver) get(overlay, "display");
            display.onReceive(context, new Intent(Intent.ACTION_SCREEN_OFF));
            assertFalse("PS-07: no lifeState recreated", store.prefs.contains("lifeState"));
            assertFalse("PS-07: no wellbeing recreated", store.prefs.contains("wellbeing"));
            assertFalse("PS-07: no mood prefs recreated", store.prefs.contains("moodUpdated"));
            assertTrue("narrative remains empty after screen-off", store.narrative().keys("").isEmpty());
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) { }
        }
        assertTrue("PS-03: onDestroy after wipe writes nothing", store.narrative().keys("").isEmpty());
        assertFalse("PS-07: onDestroy after wipe writes no life prefs", store.prefs.contains("lifeState"));
    }

    @Test public void probe_prepareForWipeCancelsWritersWithoutDestroyingDataEarly() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit().putBoolean("narrativeMemory", true).putBoolean("observe", true)
                .putString("mode", "auto").putString("workTitle", WORK).commit();
        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            NarrativeMemory narrative = (NarrativeMemory) get(overlay, "narrative");
            NarrativeMemory.WorkRef ref = NarrativeMemory.ref(WORK);
            long now = System.currentTimeMillis();
            narrative.bind(ref, "com.example.video", "動画", "00:10 / 24:00", now);
            narrative.bind(ref, "com.example.video", "動画", "00:30 / 24:00", now + 20_000);
            ((Runnable) get(overlay, "saveNarrative")).run();
            assertFalse("precondition: rows exist before wipe", store.narrative().keys("").isEmpty());

            overlay.prepareForWipe();
            assertFalse("prepareForWipe must not delete data before Store.clearAll", store.narrative().keys("").isEmpty());
            store.clearAll();
            assertTrue(store.narrative().keys("").isEmpty());
            ((Runnable) get(overlay, "saveNarrative")).run();
            assertTrue("PS-03: pending callbacks cancelled/blocked", store.narrative().keys("").isEmpty());
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) { }
        }
        assertTrue(store.narrative().keys("").isEmpty());
    }

    // ------------------------------------------------------------------ consent withdrawal + import + AI boundary

    @Test public void probe_narrativeConsentWithdrawalIsDurableAndBlocksStaleHandles() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        NarrativeMemory.Persistence old = store.narrative();
        old.write("work:abc", "{\"title\":\"synthetic\"}");
        old.write("bond", "b");
        old.write("predictions", "p");
        old.write("world:v1", "w");
        old.write("diary:2026-12-20", "d");
        long generation = store.withdrawNarrativeConsent();
        assertTrue(generation > 0);
        assertNull(store.narrative().read("work:abc"));
        assertNull(store.narrative().read("bond"));
        assertNull(store.narrative().read("predictions"));
        assertNull(store.narrative().read("world:v1"));
        assertEquals("unrelated diary row retained", "d", store.narrative().read("diary:2026-12-20"));
        old.write("work:abc", "stale-handle");
        assertNull("PS-02: stale narrative handle fails closed after consent withdrawal", store.narrative().read("work:abc"));
        store.narrative().write("diary:2026-12-20", "d2");
        assertEquals("new handle for same generation works", "d2", store.narrative().read("diary:2026-12-20"));
        store.withdrawNarrativeConsent(); // idempotent double withdrawal

        // Kill between marker commit and row deletion: constructor/open recovery applies the scope.
        store.narrative().write("work:crash", "{\"title\":\"synthetic\"}");
        store.getWritableDatabase().execSQL("INSERT OR REPLACE INTO deletion_state(key,value) VALUES(?,?)",
                new Object[]{"consent_withdraw:9999", "{\"scope\":\"narrativeMemory\"}"});
        store.recoverPendingConsentWithdrawals();
        assertNull("recovered consent marker deletes derived rows", store.narrative().read("work:crash"));
        try (var c = store.getReadableDatabase().rawQuery(
                "SELECT COUNT(*) FROM deletion_state WHERE key=?", new String[]{"consent_withdraw:9999"})) {
            assertTrue(c.moveToFirst());
            assertEquals("marker completed after recovery", 0, c.getInt(0));
        }
    }

    @Test public void probe_overlayConsentWithdrawalDropsNarrativeAndOldHandle() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        store.prefs.edit().putBoolean("narrativeMemory", true).putBoolean("observe", true)
                .putString("mode", "auto").putString("workTitle", WORK).commit();
        MuseOverlay overlay = Robolectric.buildService(MuseOverlay.class).create().get();
        try {
            Shadows.shadowOf(Looper.getMainLooper()).idle();
            NarrativeMemory narrative = (NarrativeMemory) get(overlay, "narrative");
            NarrativeMemory.WorkRef ref = NarrativeMemory.ref(WORK);
            long now = System.currentTimeMillis();
            narrative.bind(ref, "com.example.video", "動画", "00:10 / 24:00", now);
            narrative.bind(ref, "com.example.video", "動画", "00:30 / 24:00", now + 20_000);
            ((Runnable) get(overlay, "saveNarrative")).run();
            assertFalse(store.narrative().keys("").isEmpty());
            store.withdrawNarrativeConsent();
            overlay.clearNarrativeConsent();
            assertTrue(store.narrative().keys("").isEmpty());
            ((Runnable) get(overlay, "saveNarrative")).run();
            narrative.save();
            assertTrue("after narrative consent withdrawal nothing is recreated", store.narrative().keys("").isEmpty());
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) { }
        }
    }

    @Test public void probe_storeImportSanitizesEverySourceLabel() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        JSONArray rows = new JSONArray();
        String payload = "email " + SYNTH_EMAIL + " tel " + SYNTH_PHONE + " card " + SYNTH_CARD + " 2026年 score 1234";
        rows.put(new JSONObject().put("kind", "episode").put("body", "user " + payload).put("source", "user").put("weight", 3));
        rows.put(new JSONObject().put("kind", "episode").put("body", "ai " + payload).put("source", "ai").put("weight", 3));
        rows.put(new JSONObject().put("kind", "episode").put("body", "import " + payload).put("source", "import").put("weight", 3));
        store.importMemories(rows.toString());
        var stored = store.rows("memory", 50);
        assertEquals("all three imported rows present (redacted, not dropped as secrets)", 3, stored.size());
        for (var row : stored) {
            String body = row.optString("body");
            assertFalse("import redacts email: " + body, body.contains(SYNTH_EMAIL));
            assertFalse("import redacts phone: " + body, body.contains(SYNTH_PHONE));
            assertFalse("import redacts card: " + body, body.contains(SYNTH_CARD));
            assertTrue("ordinary numbers kept: " + body, body.contains("2026年 score 1234"));
            assertTrue(body.contains("[REDACTED_EMAIL]"));
        }
    }
}
