package dev.engawa.episodic;

/** Cold-tier candidate returned by the SQLite/in-memory postings lookup: id, gzip chunk and prefilter score. */
public final class ColdHit {
    public final long id;
    public final int chunkId;
    public final double score;

    public ColdHit(long id, int chunkId, double score) {
        this.id = id; this.chunkId = chunkId; this.score = score;
    }
}
