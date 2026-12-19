package dev.engawa.cognitive.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A passage (episodic turn, note, or fact) with bi-temporal metadata.
 * Event time: {@link #validFrom} (inclusive) .. {@link #validTo} (exclusive, null = open).
 * Recording time: {@link #createdAt}, {@link #invalidatedAt}/{@link #expiredAt}, {@link #deletedAt}.
 * Rows are never hard-deleted by temporal operations; supersede/invalidate/delete only stamp columns.
 */
public final class Passage {
    public long id = 0;
    public String externalId = "";
    public String content = "";
    public String sessionId = "";
    public int turnIdx = 0;
    public String role = "";
    public long eventTime = 0;
    public long createdAt = 0;
    public long validFrom = 0;
    public Long validTo = null;
    public Long invalidatedAt = null;
    public Long expiredAt = null;
    public Long supersededBy = null;
    public Long deletedAt = null;
    public boolean hasAnswer = false;
    public String sourceRef = "";
    public String slotKey = "";
    public double importance = 0;
    public String tags = "";
    public int length = 0;
    public float[] embedding;

    public Passage content(String v) { this.content = v == null ? "" : v; return this; }
    public Passage externalId(String v) { this.externalId = v == null ? "" : v; return this; }
    public Passage session(String v) { this.sessionId = v == null ? "" : v; return this; }
    public Passage turn(int v) { this.turnIdx = v; return this; }
    public Passage role(String v) { this.role = v == null ? "" : v; return this; }
    public Passage at(long event, long recorded) { this.eventTime = event; this.createdAt = recorded; return this; }
    public Passage validFrom(long from) { this.validFrom = from; return this; }
    public Passage validTo(Long to) { this.validTo = to; return this; }
    public Passage hasAnswer(boolean v) { this.hasAnswer = v; return this; }
    public Passage source(String v) { this.sourceRef = v == null ? "" : v; return this; }
    public Passage slot(String v) { this.slotKey = v == null ? "" : v; return this; }
    public Passage importance(double v) { this.importance = v; return this; }
    public Passage tags(String v) { this.tags = v == null ? "" : v; return this; }
    public Passage embedding(float[] v) { this.embedding = v; return this; }

    /** Normalizes zero defaults: eventTime defaults to createdAt, validFrom defaults to eventTime. */
    public void normalizeTimes() {
        if (createdAt == 0) createdAt = eventTime;
        if (eventTime == 0) eventTime = createdAt;
        if (validFrom == 0) validFrom = eventTime;
    }

    public Passage copy() {
        Passage p = new Passage();
        p.id = id; p.externalId = externalId; p.content = content; p.sessionId = sessionId; p.turnIdx = turnIdx;
        p.role = role; p.eventTime = eventTime; p.createdAt = createdAt; p.validFrom = validFrom; p.validTo = validTo;
        p.invalidatedAt = invalidatedAt; p.expiredAt = expiredAt; p.supersededBy = supersededBy; p.deletedAt = deletedAt;
        p.hasAnswer = hasAnswer; p.sourceRef = sourceRef; p.slotKey = slotKey; p.importance = importance; p.tags = tags;
        p.length = length; p.embedding = embedding;
        return p;
    }

    public Map<String, Object> toJson(boolean includeContent) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id);
        m.put("external_id", externalId);
        if (includeContent) m.put("content", content);
        m.put("session_id", sessionId); m.put("turn_idx", turnIdx); m.put("role", role);
        m.put("event_time", eventTime); m.put("created_at", createdAt);
        m.put("valid_from", validFrom); m.put("valid_to", validTo);
        m.put("invalidated_at", invalidatedAt); m.put("expired_at", expiredAt);
        m.put("superseded_by", supersededBy); m.put("deleted_at", deletedAt);
        m.put("has_answer", hasAnswer); m.put("source_ref", sourceRef); m.put("slot_key", slotKey);
        m.put("length", length);
        return m;
    }
}
