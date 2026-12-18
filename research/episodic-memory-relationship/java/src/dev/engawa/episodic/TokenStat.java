package dev.engawa.episodic;

/** Token dictionary entry used for cold-tier candidate selection. */
public final class TokenStat {
    public final int id;
    public final long df;

    public TokenStat(int id, long df) { this.id = id; this.df = df; }
}
