package dev.engawa.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Normalised observation event for the Dynamic World Model (Java/Kotlin-portable core). */
public final class Ev {
    public String eventId;
    public String eventType;
    public String text = "";
    public long mediaMs;
    public long availableMs;
    public String source = "unknown";
    public String sourceType = "unknown";
    public double confidence = 0.9;
    public String state = "observed";
    public String retractsEventId;
    public String supersedesEventId;
    public Long expiresAt;
    public List<String> derivedFrom = new ArrayList<>();
    public List<String> lineageRoots = new ArrayList<>();
    public List<String> entityIds = new ArrayList<>();
    public String independenceKey;
    public Map<String, Object> attrs = new LinkedHashMap<>();

    public static Ev fromMap(Map<String, Object> m) {
        Ev e = new Ev();
        e.eventId = Json.str(m, "event_id", Json.str(m, "eventId", ""));
        e.eventType = Json.str(m, "event_type", Json.str(m, "eventType", "other"));
        e.text = Json.str(m, "text", "");
        e.mediaMs = Json.lng(m, "media_ms", Json.lng(m, "mediaMs", 0));
        e.availableMs = Json.lng(m, "available_ms", Json.lng(m, "availableMs", e.mediaMs));
        e.source = Json.str(m, "source", "unknown");
        e.sourceType = Json.str(m, "source_type", Json.str(m, "sourceType", inferSourceType(e.source)));
        e.confidence = Json.dbl(m, "confidence", 0.9);
        e.state = Json.str(m, "state", "observed");
        e.retractsEventId = strOrNull(m.get("retracts_event_id"));
        if (e.retractsEventId == null) e.retractsEventId = strOrNull(m.get("retractsEventId"));
        e.supersedesEventId = strOrNull(m.get("supersedes_event_id"));
        if (e.supersedesEventId == null) e.supersedesEventId = strOrNull(m.get("supersedesEventId"));
        if (m.get("expires_at") instanceof Number n) e.expiresAt = n.longValue();
        if (m.get("expiresAt") instanceof Number n) e.expiresAt = n.longValue();
        e.independenceKey = strOrNull(m.get("independence_key"));
        if (m.get("derived_from") instanceof List<?> l) for (Object o : l) if (o != null) e.derivedFrom.add(String.valueOf(o));
        if (m.get("lineage_roots") instanceof List<?> l) for (Object o : l) if (o != null) e.lineageRoots.add(String.valueOf(o));
        if (m.get("entity_ids") instanceof List<?> l) for (Object o : l) if (o != null) e.entityIds.add(String.valueOf(o));
        if (m.get("attrs") instanceof Map<?, ?> am) {
            for (Map.Entry<?, ?> en : am.entrySet()) e.attrs.put(String.valueOf(en.getKey()), en.getValue());
        }
        return e;
    }

    static String strOrNull(Object o) { return o == null ? null : String.valueOf(o); }

    public static String inferSourceType(String source) {
        String s = source == null ? "" : source.toLowerCase();
        if (s.contains("camera") || s.contains("sensor") || s.contains("direct")) return "sensor";
        if (s.contains("doc") || s.contains("record") || s.contains("log") || s.contains("diary") || s.contains("letter")) return "document";
        if (s.contains("teacher") || s.contains("vlm") || s.contains("model")) return "teacher";
        if (s.contains("rumor") || s.contains("gossip") || s.contains("anonymous") || s.contains("hearsay")) return "rumor";
        if (s.contains("witness") || s.contains("testimony") || s.contains("person") || s.contains("claimant")) return "testimony";
        if (s.contains("inference")) return "inference";
        if (s.contains("system")) return "system";
        return "unknown";
    }

    public String a(String key) { Object v = attrs.get(key); return v == null ? null : String.valueOf(v); }
    public boolean has(String key) { return attrs.get(key) != null; }
    public double ad(String key, double fallback) { Object v = attrs.get(key); return v instanceof Number n ? n.doubleValue() : fallback; }
    public boolean ab(String key, boolean fallback) { Object v = attrs.get(key); return v instanceof Boolean b ? b : fallback; }

    public Map<String, Object> toMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event_id", eventId); m.put("event_type", eventType); m.put("media_ms", mediaMs);
        m.put("available_ms", availableMs); m.put("source", source); m.put("source_type", sourceType);
        m.put("confidence", confidence); m.put("state", state); m.put("attrs", attrs);
        return m;
    }
}
