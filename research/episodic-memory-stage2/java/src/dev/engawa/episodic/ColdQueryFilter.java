package dev.engawa.episodic;

/** SQL-side prefilter for cold-tier candidate lookup (final filtering is repeated on rehydrated records). */
public final class ColdQueryFilter {
    public String work = "";
    public boolean allowGlobalWork = true;
    public String personId = "";
    public boolean allowGlobalPerson = true;
    public boolean includeHistory;   // include SUPERSEDED (never RETRACTED)
    public long now;
}
