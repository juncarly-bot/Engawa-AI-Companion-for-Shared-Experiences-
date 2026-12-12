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

    private static boolean hasId(Store store, String query, long id) {
        return store.related(query).stream().anyMatch(row -> row.optLong("id") == id);
    }
}
