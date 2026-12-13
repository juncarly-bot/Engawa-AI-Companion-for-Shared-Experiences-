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

    @Test public void theUiDataInterfaceWorksWithoutTheOverlay() throws Exception {
        var context = context();
        if (MuseOverlay.active != null) return;
        // One life per process: the 縁側 and the overlay see the same engine and mood.
        assertSame(LifeHost.life(context), LifeHost.life(context));
        assertSame(LifeHost.mood(context), LifeHost.mood(context));
        var view = CompanionData.tickHome(context);
        assertNotNull(view.action());
        assertTrue(java.util.Set.of("front", "screen", "user").contains(view.facing()));
        CompanionData.pauseHome(context);
        assertTrue(Store.get(context).text("lifeState", "").contains(","));
        var day = CompanionData.day(context, null);
        assertNotNull(day.minutes());
        assertEquals(UsageReader.granted(context), day.usageAccess());
        assertNotNull(CompanionData.predictions(context, null, 10));
        String date = "1998-02-0" + (1 + (int) (System.nanoTime() % 8));
        var book = new Diary.Book(Store.get(context).narrative());
        try {
            book.save(new Diary.Entry(date, "縁側試験の日記", List.of(new Diary.Item("life", date, "life", 1, "縁側試験の日記")), false, 1, "device"));
            assertEquals("縁側試験の日記", CompanionData.diary(context, date).body());
            assertFalse(CompanionData.searchDiary(context, "縁側試験", 5).isEmpty());
            assertTrue(CompanionData.editDiary(context, date, "訂正した縁側試験"));
            assertTrue(CompanionData.diary(context, date).edited());
        } finally { CompanionData.deleteDiary(context, date); }
        assertNull(CompanionData.diary(context, date));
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
