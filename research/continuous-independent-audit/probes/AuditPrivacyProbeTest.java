package dev.muse.plus;

import android.content.Context;
import android.os.Looper;
import dev.engawa.episodic.AndroidSqliteStore;
import dev.engawa.episodic.EngineConfig;
import dev.engawa.episodic.EpisodicMemoryEngine;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.TimeUnit;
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
 * Independent Audit & QA synthetic privacy probes for the Phase 10/11 baseline (10dacab / 7eb2ffc).
 *
 * These probes EXECUTE the product classes and assert the observed residual behavior, so a passing test
 * documents a confirmed issue (the assertions describe the current, undesired state).  Only synthetic text
 * and synthetic package names are used.  Product sources are never modified; this test is copied into a
 * throw-away `git archive` extraction of engawa/ by run_privacy_probes.py.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk=35)
public class AuditPrivacyProbeTest {
    private static final String WORK = "星降るアニメ 第3話";
    private static final String SYNTH_EMAIL = "audit-synthetic@example.invalid";
    private static final String SYNTH_CARD = "4111 1111 1111 1111";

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

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args) throws Exception {
        Method m = target.getClass().getDeclaredMethod(name, types);
        m.setAccessible(true);
        return m.invoke(target, args);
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

    // ------------------------------------------------------------------ P1: PII filter + package exclusion

    @Test public void probe_rulesConfidentialIsKeywordOnlyAndWildcardAllowsMessagingOrDialer() {
        // Raw synthetic PII formats without a secret keyword are NOT detected by Rules.confidential().
        assertFalse("raw synthetic card number must be missed by the keyword-only filter",
                Rules.confidential(SYNTH_CARD));
        assertFalse("raw synthetic numeric card must be missed",
                Rules.confidential("4111111111111111"));
        assertFalse("synthetic email must be missed", Rules.confidential("contact " + SYNTH_EMAIL));
        assertFalse("synthetic phone number must be missed", Rules.confidential("090-1234-5678"));
        assertFalse("synthetic MyNumber-like 12 digits must be missed", Rules.confidential("1234 5678 9012"));
        assertFalse("bare synthetic one-time code must be missed", Rules.confidential("482913"));
        // Keyword-bearing text IS detected.
        assertTrue(Rules.confidential("カード番号 " + SYNTH_CARD));
        assertTrue(Rules.confidential("password: synthetic"));
        assertTrue(Rules.confidential("認証コード 482913"));
        assertTrue(Rules.confidential("暗証番号 1234"));

        // Package exclusion matrix (synthetic names only).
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
        assertFalse("blank / malformed names fail closed", Rules.permittedPackage("  ", wildcard, ""));
        assertFalse("whitespace names fail closed", Rules.permittedPackage("com.example bad", wildcard, ""));
        assertFalse("null fails closed", Rules.permittedPackage(null, wildcard, ""));
        // Financial class is blocked under wildcard allow but allowed by explicit allow (by design).
        assertFalse("bank blocked under wildcard", Rules.permittedPackage("com.rakuten.bank", wildcard, ""));
        assertTrue("bank allowed by explicit allow entry", Rules.permittedPackage("com.rakuten.bank", "com.rakuten.bank", ""));
        // Residual: phone/dialer and non-SMS messaging apps are permitted by wildcard allow.
        assertTrue("residual: dialer is not excluded under wildcard", Rules.permittedPackage("com.android.dialer", wildcard, ""));
        assertTrue("residual: WhatsApp is not excluded under wildcard", Rules.permittedPackage("com.whatsapp", wildcard, ""));
        assertTrue("residual: Telegram is not excluded under wildcard", Rules.permittedPackage("org.telegram.messenger", wildcard, ""));
        assertTrue("residual: LINE is not excluded under wildcard", Rules.permittedPackage("jp.naver.line.android", wildcard, ""));
    }

    @Test public void probe_rawPiiPersistsForAutomaticSourcesAndKeywordSecretsAreBlocked() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        Store store = freshStore(context);
        String body = "連絡先 " + SYNTH_EMAIL + " 090-1234-5678 カード " + SYNTH_CARD;
        long id = store.add("episode", body, "ai", 3, 80);
        assertTrue("raw synthetic PII from an automatic AI source is persisted because the filter misses it", id > 0);
        boolean found = false;
        for (var row : store.rows("memory", 50)) if (row.optString("body").contains(SYNTH_EMAIL)) found = true;
        assertTrue("persisted automatic row can be recalled into prompts later", found);

        long blocked = store.add("episode", "password: synthetic-secret-value", "ai", 3, 80);
        assertEquals("keyword-bearing automatic secret is blocked", -1L, blocked);
        long chat = store.add("chat", "password: synthetic-chat-secret", "user", 3, 100);
        assertTrue("chat rows intentionally allow user-authored text (sent as user_input when the user chats)", chat > 0);
    }

    // ------------------------------------------------------------------ P2: async episodic erase window / process kill

    @Test public void probe_deleteAllBeforeEpisodicWorkerEraseSurvivesRestartAndIsRecallable() throws Exception {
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
            // Drain queued mirror work so the episodic DB holds the mirrored memory.
            mem.awaitReady(8_000);
            EpisodicMemoryEngine before = (EpisodicMemoryEngine) get(mem, "engine");
            assertNotNull("probe precondition: episodic engine must be ready", before);
            long now = System.currentTimeMillis();
            RecallResult first = before.recall(RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
            assertFalse("probe precondition: mirrored memory must be recallable before deletion", first.hits.isEmpty());

            // Block the single CompanionMemory worker so the onCleared -> eraseAllInternal task cannot run yet.
            CountDownLatch blockerEntered = new CountDownLatch(1);
            worker.execute(() -> {
                blockerEntered.countDown();
                try { release.await(15, TimeUnit.SECONDS); } catch (InterruptedException ignored) { }
            });
            assertTrue(blockerEntered.await(5, TimeUnit.SECONDS));

            // Product delete-all step (Store.clearAll) followed by an immediate process death:
            // the queued eraser never gets to run.
            store.clearAll();
            assertTrue("probe precondition: Store rows are gone after clearAll", store.rows("memory", 200).isEmpty());
            assertTrue("probe precondition: narrative table is empty after clearAll", store.narrative().keys("").isEmpty());

            // New process simulation: open the same episodic DB, run the startup migration path against the now
            // empty Store, and recall.  Nothing from the old Store exists, yet the deleted memory is still there.
            AndroidSqliteStore restartedStore = new AndroidSqliteStore(context, dbName);
            EpisodicMemoryEngine restarted = new EpisodicMemoryEngine(restartedStore, new EngineConfig());
            try {
                // Store is empty, so the startup migration has nothing to add; it does not purge stale DB rows.
                LegacyMemoryMigrator.migrate(restartedStore, restarted, store.rows("memory", 10_000), now, null);
                RecallResult after = restarted.recall(
                        RecallQuery.of("海辺", now).scope("", "", "").limit(5).allowBrowse(true));
                assertFalse("deleted memory must NOT survive delete-all: the queued async episodic erase can be lost "
                        + "on process death and the restarted engine loads the stale DB rows", after.hits.isEmpty());
                assertTrue("resurrected memory still carries the deleted synthetic PII: "
                                + after.hits.get(0).record.text,
                        after.hits.get(0).record.text.contains(SYNTH_EMAIL));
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

    // ------------------------------------------------------------------ P3: stale narrative save after wipe

    @Test public void probe_postWipeStaleSaveNarrativeRecreatesWorkBondAndPredictions() throws Exception {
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

            // MainActivity.confirmDelete prefix: stopAll() is asynchronous (stopService); Store.clearAll and
            // LifeHost.reset run synchronously while the overlay service may still be alive and its handlers
            // (ACTION_SCREEN_OFF receiver, delayed 30 s save, refreshSettings) still posted.
            store.clearAll();
            LifeHost.reset();
            assertTrue("probe precondition: narrative table cleared by delete-all", store.narrative().keys("").isEmpty());
            assertFalse("stale in-memory NarrativeMemory still holds the deleted work", narrative.works().isEmpty());

            // The queued/early callback runs before onDestroy removes main callbacks.  Same Runnable as line 53
            // (ACTION_SCREEN_OFF receiver), the 30 s delayed save and refreshSettings.
            Runnable saveNarrative = (Runnable) get(overlay, "saveNarrative");
            saveNarrative.run();

            var keys = store.narrative().keys("");
            assertTrue("deleted work graph must NOT be written back after delete-all: stale saveNarrative has no "
                    + "clearEpoch guard (keys=" + keys + ")", keys.contains("work:" + ref.key()));
            assertTrue("stale saveNarrative also recreates bond", keys.contains("bond"));
            assertTrue("stale saveNarrative also recreates predictions", keys.contains("predictions"));
            String graph = store.narrative().read("work:" + ref.key());
            assertEquals("resurrected work graph contains the deleted work title", ref.title(),
                    new org.json.JSONObject(graph).optString("title"));
        } finally {
            try { overlay.onDestroy(); } catch (RuntimeException ignored) { }
        }
    }
}
