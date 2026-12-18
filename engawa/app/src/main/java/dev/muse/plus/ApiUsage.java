package dev.muse.plus;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Per-call DeepSeek usage records for the read-only API tab. Estimates only, never the official bill.
 *
 * One row per HTTP attempt that reached the network, written once from {@link UsageBudget#settle}.
 * A row holds numbers only: no API key, prompt, reply or screen content. The price and exchange rate that
 * were applied are stored in the row, so later price changes never rewrite past estimates.
 */
final class ApiUsage {
    static final String SPONTANEOUS = "spontaneous", CHAT = "chat", SCREEN = "screen", MEMORY = "memory";
    static final List<String> PURPOSES = List.of(SPONTANEOUS, CHAT, SCREEN, MEMORY);

    /** Provisional rate approved for 0.6 (2026-12-16). Not fetched from the network. */
    static final double JPY_PER_USD = 150.0;

    static String label(String purpose) {
        return switch (purpose) {
            case SPONTANEOUS -> "自発的な会話";
            case CHAT -> "ユーザーとの会話";
            case SCREEN -> "画面・状況理解";
            case MEMORY -> "記憶・内省";
            default -> "その他";
        };
    }

    /**
     * Purpose of a call. An explicit purpose wins (the diary rewrite is a "chat" task but belongs to memory).
     * An observation that actually sends an image is screen understanding; a text-only observation exists to
     * decide on a spontaneous remark.
     */
    static String purpose(String explicit, String task, boolean imageSent) {
        if (explicit != null && PURPOSES.contains(explicit)) return explicit;
        return switch (task == null ? "" : task) {
            case "observe", "think" -> imageSent ? SCREEN : SPONTANEOUS;
            case "memory", "reflect" -> MEMORY;
            default -> CHAT;
        };
    }

    /** USD per 1M tokens, kept as micro-dollars per 1M tokens to stay integral. */
    record Price(String id, long hitPerM, long missPerM, long outputPerM) {}

    /**
     * deepseek-flash list prices from https://api-docs.deepseek.com/quick_start/pricing (checked 2026-12-16):
     * peak 0.006 / 0.30 / 1.20 USD per 1M cache-hit / cache-miss / output tokens; off-peak is half.
     * Peak: 01:00–04:00 and 06:00–10:00 UTC, Monday to Friday. Chinese public holidays (off-peak) are not
     * known on the device, so those hours are estimated at the peak price (an overestimate, never an underestimate).
     */
    static final Price FLASH_PEAK = new Price("deepseek-flash@2026-12-16/peak", 6_000, 300_000, 1_200_000);
    static final Price FLASH_OFF_PEAK = new Price("deepseek-flash@2026-12-16/off-peak", 3_000, 150_000, 600_000);

    static boolean peak(long epochMillis) {
        ZonedDateTime utc = Instant.ofEpochMilli(epochMillis).atZone(ZoneOffset.UTC);
        DayOfWeek day = utc.getDayOfWeek();
        if (day == DayOfWeek.SATURDAY || day == DayOfWeek.SUNDAY) return false;
        int hour = utc.getHour();
        return hour >= 1 && hour < 4 || hour >= 6 && hour < 10;
    }

    static Price price(String model, long epochMillis) {
        // Only deepseek-flash is requested by the app; unknown models fall back to the higher (peak) table.
        if (!"deepseek-flash".equals(model)) return FLASH_PEAK;
        return peak(epochMillis) ? FLASH_PEAK : FLASH_OFF_PEAK;
    }

    /** Estimated cost in micro-dollars; hit tokens null means the cache split was not reported (all priced as misses). */
    static double costMicros(Price p, long input, long output, Long hit) {
        long h = hit == null ? 0 : Math.max(0, Math.min(input, hit));
        return ((input - h) * (double) p.missPerM() + h * (double) p.hitPerM() + output * (double) p.outputPerM()) / 1_000_000.0;
    }

    enum Outcome { REPORTED, UNREPORTED, REJECTED }

    /**
     * One attempt. tokens are null when usage was not reported; cost is null when unknown (never assumed zero).
     * A 4xx rejection is recorded with cost 0 because DeepSeek rejects it before processing tokens.
     */
    record Call(String id, long at, String day, String month, String purpose, String model, Outcome outcome,
                Long input, Long output, Long hit, Double costMicros, long reservedMicros, String priceId,
                double jpyPerUsd) {}

    static Call call(String id, long at, ZoneId zone, String purpose, String model, long[] tokens, boolean rejected,
                     long reservedMicros) {
        LocalDate day = Instant.ofEpochMilli(at).atZone(zone).toLocalDate();
        Price p = price(model, at);
        if (rejected)
            return new Call(id, at, day.toString(), YearMonth.from(day).toString(), purpose, model, Outcome.REJECTED,
                    null, null, null, 0.0, reservedMicros, p.id(), JPY_PER_USD);
        if (tokens == null)
            return new Call(id, at, day.toString(), YearMonth.from(day).toString(), purpose, model, Outcome.UNREPORTED,
                    null, null, null, null, reservedMicros, p.id(), JPY_PER_USD);
        Long hit = tokens.length > 2 ? Math.max(0, Math.min(tokens[0], tokens[2])) : null;
        return new Call(id, at, day.toString(), YearMonth.from(day).toString(), purpose, model, Outcome.REPORTED,
                tokens[0], tokens[1], hit, costMicros(p, tokens[0], tokens[1], hit), reservedMicros, p.id(), JPY_PER_USD);
    }

    /** Destination of the records; implementations ignore a second insert of the same call id. */
    interface Log {
        void insert(Call call);
    }

    /** Usage of the month before the per-call log existed: one total without a daily or purpose breakdown. */
    record Legacy(String month, long input, long output, long hits, double jpyPerUsd) {
        double costMicros() { return ApiUsage.costMicros(FLASH_PEAK, input, output, hits); }
        boolean empty() { return input == 0 && output == 0; }
    }

    /** Aggregates of one month, computed in SQL (Store.usageMonth) or from rows in tests. */
    record Day(String day, double yen) {}

    record Month(YearMonth month, int calls, int unknown, double yen, double todayYen, Map<String, Double> byPurpose,
                 List<Day> days, long hitTokens, long cacheTotal, Legacy legacy, Double projectionYen) {
        /** Null when no reported call carried the cache split. */
        Double hitRate() { return cacheTotal <= 0 ? null : hitTokens / (double) cacheTotal; }
        double totalYen() { return yen + (legacy == null ? 0 : legacy.costMicros() / 1e6 * legacy.jpyPerUsd()); }
    }

    /**
     * Phase 9 API tab detail: provider-reported token counts are measured values from the DeepSeek response; yen is
     * always an estimate from the stored price table. Image calls are the calls sent for screen understanding
     * (purpose SCREEN; the per-call image flag is not a separate column, so this is a purpose-based count).
     */
    record Detail(int calls, int reported, int unreported, int rejected, long inputTokens, long outputTokens,
                  long cacheHitTokens, long cacheTotalTokens, int imageCalls, double estimatedYen) {
        Double hitRate() { return cacheTotalTokens <= 0 ? null : cacheHitTokens / (double) cacheTotalTokens; }
        String summary() {
            return "detail calls=" + calls + " reported=" + reported + " unreported=" + unreported + " rejected="
                    + rejected + " input=" + inputTokens + " output=" + outputTokens + " imageCalls=" + imageCalls
                    + " cacheHit=" + cacheHitTokens + "/" + cacheTotalTokens + " estimatedYen="
                    + String.format(java.util.Locale.ROOT, "%.2f", estimatedYen);
        }
    }

    /** Aggregates the same rows as {@link #summarize} for the API tab's measured vs estimated section. */
    static Detail detail(List<Call> rows, YearMonth month) {
        int calls = 0, reported = 0, unreported = 0, rejected = 0, images = 0;
        long input = 0, output = 0, hits = 0, cacheTotal = 0;
        double yen = 0;
        for (var row : rows) {
            if (!month.toString().equals(row.month())) continue;
            calls++;
            if (row.outcome() == Outcome.REJECTED) { rejected++; continue; }
            if (SCREEN.equals(row.purpose())) images++;
            if (row.outcome() == Outcome.UNREPORTED || row.input() == null || row.output() == null) { unreported++; continue; }
            reported++;
            input += row.input();
            output += row.output();
            if (row.hit() != null) { hits += row.hit(); cacheTotal += row.input(); }
            if (row.costMicros() != null) yen += row.costMicros() / 1e6 * row.jpyPerUsd();
        }
        return new Detail(calls, reported, unreported, rejected, input, output, hits, cacheTotal, images, yen);
    }

    /** Builds the month view from rows; used by tests and as the reference for the SQL aggregation. */
    static Month summarize(YearMonth month, List<Call> rows, LocalDate today, Legacy legacy, LocalDate loggingSince) {
        int calls = 0, unknown = 0;
        double yen = 0, todayYen = 0;
        long hits = 0, cacheTotal = 0;
        Map<String, Double> byPurpose = new LinkedHashMap<>();
        for (String p : PURPOSES) byPurpose.put(p, 0.0);
        Map<String, Double> byDay = new LinkedHashMap<>();
        for (var row : rows) {
            if (!month.toString().equals(row.month())) continue;
            calls++;
            if (row.costMicros() == null) { unknown++; continue; }
            double y = row.costMicros() / 1e6 * row.jpyPerUsd();
            yen += y;
            if (row.day().equals(today.toString())) todayYen += y;
            byPurpose.merge(byPurpose.containsKey(row.purpose()) ? row.purpose() : CHAT, y, Double::sum);
            byDay.merge(row.day(), y, Double::sum);
            if (row.hit() != null && row.input() != null) { hits += row.hit(); cacheTotal += row.input(); }
        }
        List<Day> days = new ArrayList<>();
        for (int d = 1; d <= month.lengthOfMonth(); d++) {
            String key = month.atDay(d).toString();
            days.add(new Day(key, byDay.getOrDefault(key, 0.0)));
        }
        Legacy carried = legacy != null && month.toString().equals(legacy.month()) && !legacy.empty() ? legacy : null;
        double total = yen + (carried == null ? 0 : carried.costMicros() / 1e6 * carried.jpyPerUsd());
        return new Month(month, calls, unknown, yen, todayYen, byPurpose, days, hits, cacheTotal, carried,
                projection(month, today, total, carried != null, loggingSince));
    }

    /**
     * Simple month-end estimate: the daily average since the start of the observed period, extended to the end of
     * the month. Only for the current month. The period starts on the 1st when earlier usage of the month is
     * known (legacy total), otherwise on the day logging began.
     */
    static Double projection(YearMonth month, LocalDate today, double totalYen, boolean fromMonthStart, LocalDate loggingSince) {
        if (!YearMonth.from(today).equals(month)) return null;
        LocalDate start = month.atDay(1);
        if (!fromMonthStart && loggingSince != null && YearMonth.from(loggingSince).equals(month)) start = loggingSince;
        long elapsed = today.toEpochDay() - start.toEpochDay() + 1;
        if (elapsed <= 0) return null;
        long remaining = month.atEndOfMonth().toEpochDay() - today.toEpochDay();
        return totalYen + totalYen / elapsed * remaining;
    }

    static String yen(double value) {
        if (value > 0 && value < 0.1) return "0.1円未満";
        return value < 10 ? String.format(java.util.Locale.ROOT, "%.1f円", value)
                : String.format(java.util.Locale.ROOT, "%,d円", Math.round(value));
    }

    private ApiUsage() {}
}
