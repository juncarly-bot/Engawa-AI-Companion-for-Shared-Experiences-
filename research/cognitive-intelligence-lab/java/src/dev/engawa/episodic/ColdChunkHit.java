package dev.engawa.episodic;

/** A cold chunk candidate scored by compressed chunk-level postings. */
public final class ColdChunkHit {
    public final int chunkId;
    public final double score;
    public ColdChunkHit(int chunkId, double score) { this.chunkId = chunkId; this.score = score; }
}
