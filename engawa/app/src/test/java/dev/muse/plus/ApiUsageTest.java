package dev.muse.plus;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Aggregation of the read-only API tab: purposes, prices, unknown usage, months and the month-end estimate. */
public class ApiUsageTest {
    private static final ZoneId TOKYO = ZoneId.of("Asia/Tokyo");

    private static long at(int y, int m, int d, int h) { return ZonedDateTime.of(y, m, d, h, 0, 0, 0, TOKYO).toInstant().toEpochMilli(); }

    @Test public void purposesFollowTheTaskUnlessExplicit() {
        assertEquals(ApiUsage.SPONTANEOUS, ApiUsage.purpose("", "observe", false));
        assertEquals(ApiUsage.SCREEN, ApiUsage.purpose("", "observe", true));
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose("", "chat", true));
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose(null, "selectTool", false));
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose("", "memory", false));
        // The diary rewrite is sent as a chat task but belongs to memory and reflection.
        assertEquals(ApiUsage.MEMORY, ApiUsage.purpose(ApiUsage.MEMORY, "chat", false));
        assertEquals(ApiUsage.CHAT, ApiUsage.purpose("unknown", "chat", false));
        assertEquals(List.of("自発的な会話", "ユーザーとの会話", "画面・状況理解", "記憶・内省"),
                ApiUsage.PURPOSES.stream().map(ApiUsage::label).toList());
    }

    @Test public void peakHoursFollowThePublishedUtcWindows() {
        // Tuesday 2026-12-15: 02:00 UTC is peak, 05:00 UTC is off-peak, 09:59 UTC is peak, 10:00 UTC is off-peak.
        assertTrue(ApiUsage.peak(ZonedDateTime.parse("2026-12-15T02:00:00Z").toInstant().toEpochMilli()));
        assertFalse(ApiUsage.peak(ZonedDateTime.parse("2026-12-15T05:00:00Z").toInstant().toEpochMilli()));
        assertTrue(ApiUsage.peak(ZonedDateTime.parse("2026-12-15T09:59:00Z").toInstant().toEpochMilli()));
        assertFalse(ApiUsage.peak(ZonedDateTime.parse("2026-12-15T10:00:00Z").toInstant().toEpochMilli()));
        // Saturday is off-peak all day.
        assertFalse(ApiUsage.peak(ZonedDateTime.parse("2026-12-19T02:00:00Z").toInstant().toEpochMilli()));
    }

    @Test public void costSeparatesCacheHitsMissesAndOutput() {
        var p = ApiUsage.FLASH_PEAK;
        // 1M miss = $0.30, 1M hit = $0.006, 1M output = $1.20 at peak.
        assertEquals(300_000, ApiUsage.costMicros(p, 1_000_000, 0, null), 1e-6);
        assertEquals(6_000, ApiUsage.costMicros(p, 1_000_000, 0, 1_000_000L), 1e-6);
        assertEquals(1_200_000, ApiUsage.costMicros(p, 0, 1_000_000, 0L), 1e-6);
        assertEquals(150_000 + 3_000, ApiUsage.costMicros(p, 1_000_000, 0, 500_000L), 1e-6);
        assertEquals(ApiUsage.costMicros(p, 1000, 100, 0L) / 2, ApiUsage.costMicros(ApiUsage.FLASH_OFF_PEAK, 1000, 100, 0L), 1e-9);
        // The cache split cannot exceed the input.
        assertEquals(ApiUsage.costMicros(p, 100, 0, 100L), ApiUsage.costMicros(p, 100, 0, 999L), 1e-9);
    }

    @Test public void outcomesKeepUnknownUsageUnknown() {
        long t = at(2026, 12, 16, 12);
        var ok = ApiUsage.call("a", t, TOKYO, ApiUsage.CHAT, "deepseek-flash", new long[]{1000, 100, 200}, false, 50);
        assertEquals(ApiUsage.Outcome.REPORTED, ok.outcome());
        assertEquals("2026-12-16", ok.day());
        assertEquals("2026-12", ok.month());
        assertEquals(Long.valueOf(200), ok.hit());
        assertEquals(150.0, ok.jpyPerUsd(), 0);
        var noSplit = ApiUsage.call("b", t, TOKYO, ApiUsage.CHAT, "deepseek-flash", new long[]{1000, 100}, false, 50);
        assertNull("a missing cache split is not a zero hit count", noSplit.hit());
        var lost = ApiUsage.call("c", t, TOKYO, ApiUsage.CHAT, "deepseek-flash", null, false, 50);
        assertEquals(ApiUsage.Outcome.UNREPORTED, lost.outcome());
        assertNull(lost.costMicros());
        assertNull(lost.input());
        var rejected = ApiUsage.call("d", t, TOKYO, ApiUsage.CHAT, "deepseek-flash", null, true, 50);
        assertEquals(0.0, rejected.costMicros(), 0);
    }

    @Test public void usageRowsHoldNumbersOnly() {
        // Guards the privacy rule: no field for keys, prompts, replies or screen content.
        var names = Arrays.stream(ApiUsage.Call.class.getRecordComponents()).map(c -> c.getName()).toList();
        assertEquals(List.of("id", "at", "day", "month", "purpose", "model", "outcome", "input", "output", "hit",
                "costMicros", "reservedMicros", "priceId", "jpyPerUsd"), names);
    }

    @Test public void pastRowsKeepTheirAppliedPriceAndRate() {
        var old = new ApiUsage.Call("x", 0, "2026-12-01", "2026-12", ApiUsage.CHAT, "deepseek-flash",
                ApiUsage.Outcome.REPORTED, 1L, 1L, 0L, 1_000_000.0, 0, "older-price", 100.0);
        var m = ApiUsage.summarize(YearMonth.of(2026, 12), List.of(old), LocalDate.of(2026, 12, 20), null, null);
        assertEquals("the stored rate is used, not the current one", 100.0, m.yen(), 1e-9);
    }

    @Test public void monthSummaryExcludesUnknownCostsAndOtherMonths() {
        List<ApiUsage.Call> rows = new ArrayList<>();
        rows.add(ApiUsage.call("1", at(2026, 12, 1, 15), TOKYO, ApiUsage.SPONTANEOUS, "deepseek-flash", new long[]{10_000, 1_000, 2_000}, false, 1));
        rows.add(ApiUsage.call("2", at(2026, 12, 16, 15), TOKYO, ApiUsage.CHAT, "deepseek-flash", new long[]{20_000, 2_000, 0}, false, 1));
        rows.add(ApiUsage.call("3", at(2026, 12, 16, 16), TOKYO, ApiUsage.SCREEN, "deepseek-flash", null, false, 1));
        rows.add(ApiUsage.call("4", at(2026, 11, 30, 15), TOKYO, ApiUsage.MEMORY, "deepseek-flash", new long[]{99_000, 9_000}, false, 1));
        var m = ApiUsage.summarize(YearMonth.of(2026, 12), rows, LocalDate.of(2026, 12, 16), null, LocalDate.of(2026, 11, 1));
        assertEquals(3, m.calls());
        assertEquals(1, m.unknown());
        assertEquals(31, m.days().size());
        double sum = m.days().stream().mapToDouble(ApiUsage.Day::yen).sum();
        assertEquals(m.yen(), sum, 1e-9);
        assertEquals(rows.get(1).costMicros() / 1e6 * 150, m.todayYen(), 1e-9);
        assertEquals(0.0, m.byPurpose().get(ApiUsage.SCREEN), 0);
        assertEquals(0.0, m.byPurpose().get(ApiUsage.MEMORY), 0);
        assertEquals(m.yen(), m.byPurpose().values().stream().mapToDouble(Double::doubleValue).sum(), 1e-9);
        assertEquals(2_000 / 30_000.0, m.hitRate(), 1e-9);
        // Full month observed: 16 days of data extended to 31.
        assertEquals(m.yen() * 31 / 16, m.projectionYen(), 1e-9);
    }

    @Test public void hitRateIsUnknownWithoutReportedSplit() {
        var row = ApiUsage.call("1", at(2026, 12, 2, 12), TOKYO, ApiUsage.CHAT, "deepseek-flash", new long[]{100, 10}, false, 1);
        var m = ApiUsage.summarize(YearMonth.of(2026, 12), List.of(row), LocalDate.of(2026, 12, 2), null, null);
        assertNull(m.hitRate());
        var empty = ApiUsage.summarize(YearMonth.of(2026, 12), List.of(), LocalDate.of(2026, 12, 2), null, null);
        assertNull(empty.hitRate());
        assertEquals(0, empty.calls());
        assertEquals(0.0, empty.totalYen(), 0);
    }

    @Test public void projectionStartsWhenLoggingStartedUnlessEarlierTotalsAreKnown() {
        YearMonth dec = YearMonth.of(2026, 12);
        // Logging began on the 11th, no earlier totals: 6 observed days (11..16) over 21 remaining-inclusive days.
        assertEquals(60.0 + 60.0 / 6 * 15, ApiUsage.projection(dec, LocalDate.of(2026, 12, 16), 60, false, LocalDate.of(2026, 12, 11)), 1e-9);
        // Earlier usage of the month is known as a total: average from the 1st.
        assertEquals(160.0 * 31 / 16, ApiUsage.projection(dec, LocalDate.of(2026, 12, 16), 160, true, LocalDate.of(2026, 12, 11)), 1e-9);
        // Other months have no projection.
        assertNull(ApiUsage.projection(YearMonth.of(2026, 11), LocalDate.of(2026, 12, 16), 60, false, null));
    }

    @Test public void legacyTotalCountsTowardsTheMonthButNotTheChartOrPurposes() {
        var legacy = new ApiUsage.Legacy("2026-12", 1_000_000, 100_000, 0, 150);
        var row = ApiUsage.call("1", at(2026, 12, 16, 12), TOKYO, ApiUsage.CHAT, "deepseek-flash", new long[]{1000, 100, 0}, false, 1);
        var m = ApiUsage.summarize(YearMonth.of(2026, 12), List.of(row), LocalDate.of(2026, 12, 16), legacy, LocalDate.of(2026, 12, 16));
        assertNotNull(m.legacy());
        double legacyYen = (0.30 + 0.12) * 150;
        assertEquals(m.yen() + legacyYen, m.totalYen(), 1e-9);
        assertEquals(m.yen(), m.days().stream().mapToDouble(ApiUsage.Day::yen).sum(), 1e-9);
        assertEquals(1, m.calls());
        // A legacy total of another month is ignored.
        var other = ApiUsage.summarize(YearMonth.of(2027, 1), List.of(), LocalDate.of(2027, 1, 2), legacy, LocalDate.of(2026, 12, 16));
        assertNull(other.legacy());
    }

    @Test public void yenFormattingStaysReadable() {
        assertEquals("0.0円", ApiUsage.yen(0));
        assertEquals("0.1円未満", ApiUsage.yen(0.03));
        assertEquals("6.3円", ApiUsage.yen(6.3));
        assertEquals("1,235円", ApiUsage.yen(1234.6));
    }
}
