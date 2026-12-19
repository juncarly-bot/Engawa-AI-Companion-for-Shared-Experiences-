package dev.muse.plus;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 13 Android 15 on-device checks (instrumentation): SQLite knowledge index scope/index/
 * spoiler firewall/deletion and event-journal adaptation rollback across a real database restart.
 * Opt-in paths only; no network. (Run on emulator/device; not executed in this environment.)
 */
@RunWith(AndroidJUnit4.class)
public class Phase13CognitiveCompanionDeviceTest {
    private static final long T = 1_800_000_000_000L;
    private Context context;
    private SharedPreferences prefs;
    private final List<String> dbs = new ArrayList<>();

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
    }

    @After public void tearDown() {
        prefs.edit().remove(AdaptiveProfile.PREF_ENABLED).remove(CognitiveCompanionFlags.MASTER).apply();
        for (String name : dbs) { try { context.deleteDatabase(name); } catch (RuntimeException ignored) {} }
    }

    private String db(String tag) {
        String name = "phase13-" + tag + "-" + SystemClock.elapsedRealtimeNanos() + ".db";
        dbs.add(name);
        return name;
    }

    @Test public void sqliteKnowledgeIndexScopesProgressPersistsAndPurges() throws Exception {
        String name = db("knowledge");
        Store store = new Store(context, name);
        KnowledgeGateway k = store.knowledge();
        k.upsert(new KnowledgeCore.Entry().id("g").layer(KnowledgeCore.GENERAL).triple("港", "has", "灯台")
                .source("public").confidence(.8).utility(.8).validity(0, Long.MAX_VALUE));
        k.upsert(new KnowledgeCore.Entry().id("w-safe").layer(KnowledgeCore.WORK).triple("灯台", "keeper", "ミナ")
                .work("glass", 2).source("work_bible").confidence(.9).utility(.9).validity(0, Long.MAX_VALUE));
        k.upsert(new KnowledgeCore.Entry().id("w-future").layer(KnowledgeCore.WORK).triple("灯台", "traitor", "レン")
                .work("glass", 5).source("work_bible").confidence(.9).utility(.9).validity(0, Long.MAX_VALUE));
        k.upsert(new KnowledgeCore.Entry().id("p-a").layer(KnowledgeCore.PERSONAL).triple("お茶", "prefers", "温かい")
                .user("A").confidence(.9).utility(.9).validity(0, Long.MAX_VALUE));

        // Progress 3: safe work fact and general knowledge, not future secret, not other user.
        String ctx3 = k.promptContext("灯台 keeper traitor 港", "glass", "A", 3, T + 10, 4);
        assertTrue(ctx3.contains("ミナ"));
        assertFalse("future chapter must not leak: " + ctx3, ctx3.contains("レン"));
        assertFalse(k.promptContext("灯台 traitor", "glass", "A", 3, T + 10, 2).contains("レン"));
        assertTrue(k.promptContext("お茶 温かい", "glass", "B", 3, T + 10, 2).isEmpty());
        assertFalse(k.promptContext("traitor", "glass", "A", 5, T + 10, 2).contains("ミナ"));
        String ctx5 = k.promptContext("traitor", "glass", "A", 5, T + 10, 2);
        assertTrue("revealed at watched progress", ctx5.contains("レン"));
        KnowledgeCore.SafeSpeech blocked = k.guardSpeech("犯人はレンです", "glass", 3, T + 10);
        assertTrue(blocked.leaked);
        assertFalse(blocked.safeText.contains("レン"));
        assertFalse(k.guardSpeech("犯人はレンです", "glass", 5, T + 10).leaked);

        // Real SQLite persistence across Store restart.
        store.close();
        Store reopened = new Store(context, name);
        assertTrue(reopened.knowledge().promptContext("灯台 traitor", "glass", "A", 5, T + 20, 2).contains("レン"));
        // Work deletion purges its knowledge rows; single memory deletion purges matching content.
        reopened.deleteWorkEntries("Glass Harbor", "glass");
        assertTrue(reopened.knowledge().retrieve("灯台 traitor", KnowledgeCore.WORK, "glass", "A", 5, T + 30, 4).isEmpty());
        assertTrue(reopened.knowledge().promptContext("港 灯台", "glass", "A", 5, T + 30, 2).contains("灯台"));
        reopened.knowledge().upsert(new KnowledgeCore.Entry().id("mem-1").layer(KnowledgeCore.SHARED)
                .triple("共有メモ", "says", "秘密の合言葉").user("A").confidence(.9).utility(.9).validity(0, Long.MAX_VALUE));
        int del = reopened.knowledge().forgetText("秘密の合言葉");
        assertTrue(del > 0);
        assertTrue(reopened.knowledge().retrieve("秘密の合言葉", KnowledgeCore.SHARED, "", "A", 0, T + 40, 4).isEmpty());
        reopened.clearAll();
        Store clean = new Store(context, name);
        assertTrue(clean.knowledge().promptContext("港 灯台", "glass", "A", 5, T + 50, 2).isEmpty());
        clean.close();
    }

    @Test public void adaptiveJournalRollsBackAndPersistsAcrossRealSqliteRestart() throws Exception {
        String name = db("adapt-journal");
        prefs.edit().remove(AdaptiveProfile.PREF_ENABLED).remove(CognitiveCompanionFlags.MASTER).apply();
        Store store = new Store(context, name);
        AdaptiveProfile ap = store.adaptation();
        assertFalse(ap.enabled());
        assertFalse(CognitiveCompanionFlags.enabled(store));
        ap.setEnabled(true, T);
        assertEquals(1, ap.observeUserMessage("音楽が好きです", T + 1));
        long before = ap.journalSeq();
        assertTrue(before > 0 && ap.journalHealthy());
        assertTrue(ap.delete("topic:音楽", "like", T + 2) > 0);
        assertTrue(ap.items().stream().noneMatch(it -> it.domain().equals("topic:音楽")));
        assertTrue(ap.rollbackTo(before, T + 3));
        assertTrue(ap.items().stream().anyMatch(it -> it.domain().equals("topic:音楽") && "like".equals(it.value())));
        store.close();

        Store reopened = new Store(context, name);
        AdaptiveProfile ap2 = reopened.adaptation();
        assertTrue(ap2.enabled());
        assertTrue(ap2.journalHealthy());
        assertTrue("journal state survives real SQLite restart",
                ap2.items().stream().anyMatch(it -> it.domain().equals("topic:音楽") && "like".equals(it.value())));
        assertFalse(CognitiveCompanionFlags.enabled(reopened)); // master default off (opt-in only)
        CognitiveCompanionFlags.setEnabled(reopened, true);
        assertTrue(CognitiveCompanionFlags.flag(reopened, CognitiveCompanionFlags.KNOWLEDGE));
        reopened.clearAll();
        Store clean = new Store(context, name);
        assertFalse("clearAll resets opt-in master and state", CognitiveCompanionFlags.enabled(clean));
        assertTrue("clearAll purges learned topic profile rows",
                clean.adaptation().items().stream().noneMatch(it -> it.domain().startsWith("topic:")));
        clean.close();
    }
}
