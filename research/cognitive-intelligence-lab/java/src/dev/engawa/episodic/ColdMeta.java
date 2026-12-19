package dev.engawa.episodic;

/** Compact metadata kept in SQLite for cold-tier rows; the full record lives in a gzip chunk. */
public final class ColdMeta {
    public long id;
    public MemoryRecord.Layer layer = MemoryRecord.Layer.EPISODIC;
    public MemoryRecord.Provenance provenance = MemoryRecord.Provenance.USER_STATED;
    public String work = "";
    public String person = "";
    public String personId = "";
    public String slotKey = "";
    public int importance = 50;
    public int confidence = 100;
    public long eventAt;
    public long createdAt;
    public long validTo;
    public MemoryRecord.Status status = MemoryRecord.Status.ACTIVE;
    public int chunkId;
    public String outcome = "";
    public boolean pinned;

    public static ColdMeta of(MemoryRecord r, int chunkId) {
        ColdMeta m = new ColdMeta();
        m.id = r.id; m.layer = r.layer; m.provenance = r.provenance; m.work = r.work; m.person = r.person;
        m.personId = r.personId; m.slotKey = r.slotKey; m.importance = r.importance; m.confidence = r.confidence;
        m.eventAt = r.eventAt; m.createdAt = r.createdAt; m.validTo = r.validTo; m.status = r.status;
        m.chunkId = chunkId; m.outcome = r.outcome; m.pinned = r.pinned;
        return m;
    }

    public void updateFrom(MemoryRecord r) {
        layer = r.layer; provenance = r.provenance; work = r.work; person = r.person; personId = r.personId;
        slotKey = r.slotKey; importance = r.importance; confidence = r.confidence; eventAt = r.eventAt;
        createdAt = r.createdAt; validTo = r.validTo; status = r.status; outcome = r.outcome; pinned = r.pinned;
    }
}
