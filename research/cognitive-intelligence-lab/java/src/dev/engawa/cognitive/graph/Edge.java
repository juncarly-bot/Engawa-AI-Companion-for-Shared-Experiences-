package dev.engawa.cognitive.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A provenance-bearing edge between two entities with the same bi-temporal columns as {@link Passage}.
 * Auto-generated co-occurrence edges use relation {@code co_occurs_next}; explicit facts can use any relation.
 */
public final class Edge {
    public long id = 0;
    public String src = "";
    public String relation = "related";
    public String dst = "";
    public long passageId = 0;
    public String sessionId = "";
    public double weight = 1.0;
    public long eventTime = 0;
    public long createdAt = 0;
    public long validFrom = 0;
    public Long validTo = null;
    public Long invalidatedAt = null;
    public Long expiredAt = null;
    public Long supersededBy = null;
    public Long deletedAt = null;

    public Edge() {}

    public Edge(String src, String relation, String dst) {
        this.src = src == null ? "" : src;
        this.relation = relation == null ? "related" : relation;
        this.dst = dst == null ? "" : dst;
    }

    public Edge provenance(long passageId, String sessionId) { this.passageId = passageId; this.sessionId = sessionId == null ? "" : sessionId; return this; }
    public Edge weight(double w) { this.weight = w; return this; }
    public Edge at(long event, long recorded) { this.eventTime = event; this.createdAt = recorded; return this; }
    public Edge validFrom(long from) { this.validFrom = from; return this; }
    public Edge validTo(Long to) { this.validTo = to; return this; }

    public void normalizeTimes() {
        if (createdAt == 0) createdAt = eventTime;
        if (eventTime == 0) eventTime = createdAt;
        if (validFrom == 0) validFrom = eventTime;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("src", src); m.put("relation", relation); m.put("dst", dst);
        m.put("passage_id", passageId); m.put("session_id", sessionId); m.put("weight", weight);
        m.put("event_time", eventTime); m.put("created_at", createdAt); m.put("valid_from", validFrom); m.put("valid_to", validTo);
        m.put("invalidated_at", invalidatedAt); m.put("expired_at", expiredAt); m.put("superseded_by", supersededBy);
        m.put("deleted_at", deletedAt);
        return m;
    }
}
