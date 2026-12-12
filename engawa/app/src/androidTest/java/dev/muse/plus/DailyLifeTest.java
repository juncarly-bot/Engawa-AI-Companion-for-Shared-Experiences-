package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Android 15 checks of life support and the diary: usage access, SQLite persistence and deletion cascade. */
@RunWith(AndroidJUnit4.class)
public final class DailyLifeTest {
    private static android.content.Context context() { return InstrumentationRegistry.getInstrumentation().getTargetContext(); }

    @Test public void withoutUsageAccessNothingIsReadAndNothingIsSaid() {
        var context = context();
        // Test devices do not grant PACKAGE_USAGE_STATS; the reader must then stay silent.
        if (UsageReader.granted(context)) return;
        var life = new LifeSupport(ZoneId.systemDefault());
        long now = System.currentTimeMillis();
        assertEquals(now - 3600000L, new UsageReader(context).read(now - 3600000L, now, life, "", null));
        assertTrue(life.minutes(life.day(now)).isEmpty());
        assertNull(life.check(now, new LifeSupport.Settings(3, 24), false));
    }

    @Test public void diaryPersistsInSqliteAndDeletingAMemoryRemovesItsSentence() throws Exception {
        Store store = Store.get(context());
        var book = new Diary.Book(store.narrative());
        String date = "1999-01-0" + (1 + (int) (System.nanoTime() % 8));
        long id = store.add("episode", "共同体験（AI の推測）\n試験\nAIの解釈 日記試験の場面" + System.nanoTime(), "ai", 2, 80);
        try {
            var items = List.of(new Diary.Item("memory", "日記試験の場面", "entry:" + id, 1, "「日記試験の場面」ということもありましたわね。"),
                    new Diary.Item("life", date, "life", 1, "今日の過ごし方は勉強1時間でしたわ。"));
            book.save(new Diary.Entry(date, "「日記試験の場面」ということもありましたわね。\n今日の過ごし方は勉強1時間でしたわ。", items, false, 1, "device"));
            var reopened = new Diary.Book(Store.get(context()).narrative()).get(date);
            assertNotNull(reopened);
            assertEquals(2, reopened.items().size());
            store.delete(id);
            var after = new Diary.Book(store.narrative()).get(date);
            assertFalse(after.body(), after.body().contains("日記試験"));
            assertTrue(after.body().contains("勉強"));
            assertTrue(book.edit(date, "訂正した日記"));
            assertTrue(book.get(date).edited());
        } finally { book.delete(date); store.delete(id); }
        assertNull(book.get(date));
    }
}
