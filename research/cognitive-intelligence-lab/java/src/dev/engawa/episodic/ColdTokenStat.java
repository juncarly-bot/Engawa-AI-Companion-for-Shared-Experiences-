package dev.engawa.episodic;

/** Cold token statistics: document frequency (memories containing the token) and chunk frequency. */
public final class ColdTokenStat {
    public final String token;
    public final long df;
    public final long cf;
    public ColdTokenStat(String token, long df, long cf) { this.token = token; this.df = df; this.cf = cf; }
}
