package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONArray;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class StoreTest {
    @Test public void sharedExperienceFromSameAppRanksFirst() {
        Store store = Store.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String marker = "思い出" + System.nanoTime();
        long related = store.add("episode", marker + " / com.fixture.game / 一緒に挑戦", "ai", 2);
        long other = store.add("episode", marker + " / com.fixture.other / 一緒に挑戦", "ai", 5);
        try {
            var matches = store.related("com.fixture.game " + marker + " 一緒に挑戦");
            assertFalse(matches.isEmpty());
            assertEquals(related, matches.get(0).optLong("id"));
        } finally { store.delete(related); store.delete(other); }
    }
    @Test public void savesMergesSearchesEditsExportsImportsAndDeletes() throws Exception {
        Store store = Store.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String marker = "検証ガウス" + System.nanoTime();
        long id = store.add("study", marker + " の法則", "user", 3);
        long imported = -1;
        try {
            assertEquals(id, store.add("study", marker + " の法則", "user", 5));
            assertTrue(hasId(store, marker, id));
            store.edit(id, marker + " ベクトル", 4);
            var exported = new JSONArray(store.exportMemories());
            var selected = new JSONArray();
            for (int i = 0; i < exported.length(); i++) {
                var entry = exported.getJSONObject(i);
                if (entry.optLong("id") == id) selected.put(entry);
            }
            assertEquals(1, selected.length());
            assertEquals(4, selected.getJSONObject(0).getInt("weight"));
            store.delete(id);
            assertFalse(hasId(store, marker, id));
            store.importMemories(selected.toString());
            imported = store.related(marker).stream().filter(row -> row.optString("body").equals(marker + " ベクトル"))
                    .findFirst().orElseThrow().optLong("id");
            assertTrue(hasId(store, marker, imported));
            assertThrows(Exception.class, () -> store.importMemories(
                    "[{\"kind\":\"study\",\"body\":\"" + marker + " transaction\"},{\"kind\":\"log\",\"body\":\"bad\"}]"));
            assertFalse(store.rows("memory", 500).stream().anyMatch(row -> row.optString("body").equals(marker + " transaction")));
        } finally {
            store.delete(id);
            if (imported >= 0) store.delete(imported);
        }
        assertFalse(hasId(store, marker, imported));
    }

    @Test public void disabledAndInferredMemoriesSurviveReopeningTheDatabase() {
        Store store = Store.get(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String marker = "再起動確認" + System.nanoTime();
        long guess = store.add("episode", marker + " 勝利画面が出た", "ai", 2, 80);
        long hidden = store.add("long", marker + " 辛い物が好き", "user", 4);
        try {
            store.setDisabled(hidden, true);
            // Closing forces the next query to reopen muse.db from disk, as after an app restart.
            store.close();
            var rows = store.rows("memory", 500);
            var saved = rows.stream().filter(row -> row.optLong("id") == guess).findFirst().orElseThrow();
            assertEquals(80, saved.optInt("confidence"));
            assertTrue(rows.stream().anyMatch(row -> row.optLong("id") == hidden && row.optLong("disabled") == 1));
            assertTrue(hasId(store, marker + " 勝利画面", guess));
            assertFalse("disabled memories are not retrieved", hasId(store, marker + " 辛い物", hidden));
            store.setDisabled(hidden, false);
            assertTrue(hasId(store, marker + " 辛い物", hidden));
            assertTrue(ContextData.memories(store, marker + " 勝利画面").contains("AI の推測 確信度80"));
        } finally { store.delete(guess); store.delete(hidden); }
    }

    @Test public void versionOneDatabaseUpgradesWithoutLosingMemories() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext().getApplicationContext();
        String name = "migration-" + System.nanoTime() + ".db";
        var file = context.getDatabasePath(name);
        file.getParentFile().mkdirs();
        try (var old = android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(file, null)) {
            old.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, UNIQUE(kind,body,source))");
            old.execSQL("INSERT INTO entries (kind, body, source, weight, updated) VALUES ('long', '旧版の記憶 緑茶', 'user', 3, 1)");
            old.setVersion(1);
        }
        Store upgraded = new Store(context, name);
        try {
            var rows = upgraded.rows("memory", 10);
            assertEquals(1, rows.size());
            assertEquals("旧版の記憶 緑茶", rows.get(0).optString("body"));
            assertEquals(100, rows.get(0).optInt("confidence"));
            assertEquals(0, rows.get(0).optLong("disabled"));
            assertEquals(1, upgraded.related("緑茶").size());
        } finally {
            upgraded.close();
            context.deleteDatabase(name);
        }
    }

    private static boolean hasId(Store store, String query, long id) {
        return store.related(query).stream().anyMatch(row -> row.optLong("id") == id);
    }
}
