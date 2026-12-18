package dev.muse.plus;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 9 item 7: API tab separates provider-reported (measured) tokens from estimated cost and unknown calls. */
public class ApiUsageDetailTest {
    @Test public void detailCountsReportedUnreportedRejectedAndImageCallsSeparately() {
        ZoneId zone = ZoneId.of("Asia/Tokyo");
        YearMonth month = YearMonth.of(2026, 12);
        long at = LocalDate.of(2026, 12, 10).atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        var reported = ApiUsage.call("a", at, zone, ApiUsage.SCREEN, "deepseek-flash", new long[]{1000, 200, 400}, false, 5000);
        var chat = ApiUsage.call("b", at + 1, zone, ApiUsage.CHAT, "deepseek-flash", new long[]{600, 100, 0}, false, 3000);
        var unknown = ApiUsage.call("c", at + 2, zone, ApiUsage.SPONTANEOUS, "deepseek-flash", null, false, 1000);
        var rejected = ApiUsage.call("d", at + 3, zone, ApiUsage.SCREEN, "deepseek-flash", null, true, 1000);
        long otherAt = YearMonth.of(2026, 11).atDay(10).atTime(12, 0).atZone(zone).toInstant().toEpochMilli();
        var otherMonth = ApiUsage.call("e", otherAt, zone, ApiUsage.SCREEN, "deepseek-flash", new long[]{9999, 9999, 0}, false, 1000);
        var detail = ApiUsage.detail(List.of(reported, chat, unknown, rejected, otherMonth), month);
        assertEquals(4, detail.calls());
        assertEquals(2, detail.reported());
        assertEquals(1, detail.unreported());
        assertEquals(1, detail.rejected());
        assertEquals(1600, detail.inputTokens());
        assertEquals(300, detail.outputTokens());
        assertEquals(400, detail.cacheHitTokens());
        assertEquals(1600, detail.cacheTotalTokens());
        assertEquals(1, detail.imageCalls());
        assertEquals(400.0 / 1600.0, detail.hitRate(), .0001);
        double expected = (reported.costMicros() + chat.costMicros()) / 1e6 * ApiUsage.JPY_PER_USD;
        assertEquals(expected, detail.estimatedYen(), .0001);
        assertTrue(detail.summary().contains("reported=2"));
        // Month view and detail agree on calls and unknown count.
        var summary = ApiUsage.summarize(month, List.of(reported, chat, unknown, rejected, otherMonth), LocalDate.of(2026, 12, 10), null, null);
        assertEquals(detail.calls(), summary.calls());
        assertEquals(detail.unreported(), summary.unknown());
    }
}
