package dev.engawa.cognitive.graph;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Bi-temporal filter shared by passages and edges.
 *
 * <p>Two independent axes:
 * <ul>
 *   <li>event time ({@link #validAt}): valid_from &lt;= T &lt; valid_to (valid_to null = open).</li>
 *   <li>recording/ingestion time ({@link #knownAt}): created_at &lt;= K, and records invalidated/expired at or before
 *       K are hidden. {@code knownAt == Long.MAX_VALUE} (the default) disables this axis.</li>
 * </ul>
 * Deleted tombstones are hidden in every mode unless {@link #includeDeleted}. {@link #includeHistory} ignores event
 * validity and invalidation (audit / previous values), still honouring knownAt (when set) and tombstones.
 *
 * <p>Modes:
 * <ul>
 *   <li>{@link #latest(long)}: knownAt = validAt = now (currently valid facts the system knows now).</li>
 *   <li>{@link #asOfEventTime(long)}: event-time travel with the current knowledge set (old values before an update's
 *       valid_from are returned even though they were later superseded).</li>
 *   <li>{@link #asKnownAt(long)}: what the system believed at ingestion time K (later corrections hidden, earlier
 *       records visible regardless of event-time windows).</li>
 *   <li>{@link #asOf(long, long)}: full bi-temporal point query (both axes).</li>
 *   <li>{@link #history()}: all non-deleted rows including superseded/invalidated ones.</li>
 * </ul>
 */
public final class TimeQuery {
    public long knownAt = Long.MAX_VALUE;
    public Long validAt = null;
    public boolean includeHistory = false;
    public boolean includeDeleted = false;

    public static TimeQuery latest(long now) {
        TimeQuery q = new TimeQuery();
        q.knownAt = now;
        q.validAt = now;
        return q;
    }

    public static TimeQuery asOfEventTime(long eventTime) {
        TimeQuery q = new TimeQuery();
        q.knownAt = Long.MAX_VALUE;
        q.validAt = eventTime;
        return q;
    }

    public static TimeQuery asKnownAt(long knownAt) {
        TimeQuery q = new TimeQuery();
        q.knownAt = knownAt;
        q.validAt = null;
        return q;
    }

    public static TimeQuery asOf(long eventTime, long knownAt) {
        TimeQuery q = new TimeQuery();
        q.knownAt = knownAt;
        q.validAt = eventTime;
        return q;
    }

    public static TimeQuery history() {
        TimeQuery q = new TimeQuery();
        q.knownAt = Long.MAX_VALUE;
        q.includeHistory = true;
        return q;
    }

    public TimeQuery knownAt(long k) { TimeQuery q = copy(); q.knownAt = k; return q; }
    public TimeQuery validAt(Long t) { TimeQuery q = copy(); q.validAt = t; return q; }
    public TimeQuery includeDeleted(boolean b) { TimeQuery q = copy(); q.includeDeleted = b; return q; }
    public TimeQuery includeHistory(boolean b) { TimeQuery q = copy(); q.includeHistory = b; return q; }

    public TimeQuery copy() {
        TimeQuery q = new TimeQuery();
        q.knownAt = knownAt; q.validAt = validAt; q.includeHistory = includeHistory; q.includeDeleted = includeDeleted;
        return q;
    }

    /** SQL WHERE fragment (without leading WHERE) for table alias {@code a}; binds params into {@code out}. */
    public String sql(String a, List<Object> out) {
        List<String> conds = new ArrayList<>();
        if (!includeDeleted) conds.add(a + ".deleted_at IS NULL");
        if (!includeHistory) {
            if (knownAt != Long.MAX_VALUE) {
                conds.add(a + ".created_at <= ?");
                out.add(knownAt);
                conds.add("(" + a + ".invalidated_at IS NULL OR " + a + ".invalidated_at > ?)");
                out.add(knownAt);
            }
            if (validAt != null) {
                conds.add(a + ".valid_from <= ?");
                out.add(validAt);
                conds.add("(" + a + ".valid_to IS NULL OR " + a + ".valid_to > ?)");
                out.add(validAt);
            }
        } else if (knownAt != Long.MAX_VALUE) {
            conds.add(a + ".created_at <= ?");
            out.add(knownAt);
        }
        return conds.isEmpty() ? "1=1" : String.join(" AND ", conds);
    }

    /** In-memory equivalent of {@link #sql}; mirrors the SQL semantics exactly. */
    public boolean matches(Passage p) {
        return matches(p.createdAt, p.validFrom, p.validTo, p.invalidatedAt, p.deletedAt);
    }

    public boolean matches(Edge e) {
        return matches(e.createdAt, e.validFrom, e.validTo, e.invalidatedAt, e.deletedAt);
    }

    private boolean matches(long createdAt, long validFrom, Long validTo, Long invalidatedAt, Long deletedAt) {
        if (!includeDeleted && deletedAt != null) return false;
        if (includeHistory) {
            return knownAt == Long.MAX_VALUE || createdAt <= knownAt;
        }
        if (knownAt != Long.MAX_VALUE) {
            if (createdAt > knownAt) return false;
            if (invalidatedAt != null && invalidatedAt <= knownAt) return false;
        }
        if (validAt != null) {
            if (validFrom > validAt) return false;
            if (validTo != null && validTo <= validAt) return false;
        }
        return true;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("known_at", knownAt == Long.MAX_VALUE ? "max" : knownAt);
        m.put("valid_at", validAt == null ? "any" : validAt);
        m.put("include_history", includeHistory);
        m.put("include_deleted", includeDeleted);
        return m;
    }

    @Override public String toString() {
        return "TimeQuery{knownAt=" + (knownAt == Long.MAX_VALUE ? "MAX" : knownAt) + ", validAt=" + validAt
                + ", history=" + includeHistory + ", deleted=" + includeDeleted + "}";
    }
}
