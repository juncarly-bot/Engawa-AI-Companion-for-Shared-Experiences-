package dev.muse.plus;

/**
 * Relational memory that needs no model: how often and how recently the companion was with the user
 * in a permitted app. Values are "count|firstWallMs|lastWallMs". Only observed visits are counted.
 */
final class SharedHistory {
    /** A new session starts when the app was not seen for 30 minutes. */
    static final long SESSION_GAP = 30 * 60 * 1000L;

    record Visits(int count, long first, long last) {}

    static Visits parse(String raw) {
        if (raw == null || raw.isBlank()) return new Visits(0, 0, 0);
        String[] parts = raw.split("\\|");
        try {
            if (parts.length != 3) return new Visits(0, 0, 0);
            int count = Math.max(0, Integer.parseInt(parts[0]));
            long first = Long.parseLong(parts[1]), last = Long.parseLong(parts[2]);
            return first <= 0 || last < first ? new Visits(0, 0, 0) : new Visits(count, first, last);
        } catch (NumberFormatException broken) { return new Visits(0, 0, 0); }
    }

    static String format(Visits v) { return v.count() + "|" + v.first() + "|" + v.last(); }

    /** Records presence at wall time {@code now}; a clock moved backwards never decreases the history. */
    static Visits visit(Visits v, long now) {
        if (now <= 0) return v;
        if (v.count() == 0) return new Visits(1, now, now);
        if (now < v.last()) return v;
        return new Visits(now - v.last() >= SESSION_GAP ? Math.min(v.count() + 1, 100000) : v.count(), v.first(), now);
    }

    /** Short factual line for the model, or "" for a first meeting. */
    static String describe(Visits v, long now) {
        if (v.count() <= 1 || now < v.last()) return "";
        long days = (now - v.first()) / 86400000L;
        return "このアプリで一緒に過ごすのは" + v.count() + "回目（最初は" + (days < 1 ? "今日" : days + "日前") + "）";
    }
}
