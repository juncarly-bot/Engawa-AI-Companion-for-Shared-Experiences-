package dev.muse.plus;

import static org.junit.Assert.*;
import org.junit.Test;

public class MediaTimelineTest {
    @Test public void repeatedCaptureDoesNotRefreshOldEvidence() {
        var timeline = new MediaTimeline();
        long epoch = timeline.bind("app.a");
        timeline.add(epoch, 1000, "同じ文章", 0L, 1000);
        timeline.add(epoch, 3000, "同じ文章", 0L, 3000);
        assertTrue(timeline.context(3000, Long.MAX_VALUE).contains("2秒前"));
        assertEquals("", timeline.context(602000, Long.MAX_VALUE));
    }
    @Test public void rejectsOldSourceAndPreCutResultsAndSortsByCaptureTime() {
        var timeline = new MediaTimeline();
        long old = timeline.bind("old");
        long current = timeline.bind("new");
        timeline.add(old, 9000, "古いアプリ", 0L, 10000);
        assertEquals("", timeline.context(10000, Long.MAX_VALUE));
        timeline.cut(5000);
        assertFalse(timeline.current(current, 4000));
        timeline.add(current, 8000, "後の場面", 0L, 10000);
        timeline.add(current, 6000, "前の場面", 0L, 10000);
        timeline.add(current, 4000, "切替前", 0L, 10000);
        String result = timeline.context(10000, Long.MAX_VALUE);
        assertTrue(result.indexOf("前の場面") < result.indexOf("後の場面"));
        assertFalse(result.contains("切替前"));
        assertTrue(result.length() <= 1600);
        timeline.reset();
        assertEquals("", timeline.context(10000, Long.MAX_VALUE));
    }

    @Test public void retainsVisualTransitionsAndExcludesCurrentCaptureFromReplay() {
        var timeline = new MediaTimeline();
        long epoch = timeline.bind("video");
        timeline.add(epoch, 1000, "", 0L, 4000);
        timeline.add(epoch, 2000, "", 1L, 4000);
        assertEquals("", timeline.context(4000, Long.MAX_VALUE));
        timeline.add(epoch, 3000, "", -1L, 4000);
        timeline.add(epoch, 4000, "現在の字幕", -1L, 4000);
        String context = timeline.context(4000, 4000);
        assertTrue(context.contains("1秒前 / 画面の見た目が変化"));
        assertFalse(context.contains("現在の字幕"));
        timeline.bind("other");
        assertEquals("", timeline.context(4000, Long.MAX_VALUE));
    }
}
