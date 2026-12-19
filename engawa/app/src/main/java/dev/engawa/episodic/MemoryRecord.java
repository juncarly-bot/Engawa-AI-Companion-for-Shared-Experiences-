package dev.engawa.episodic;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One durable memory row. Layers SHORT_TERM and WORKING exist in {@link Layer} for the hierarchy API, but durable
 * rows only use EPISODIC..EMOTIONAL. A record never contains raw media; mediaMs is a position reference only.
 */
public final class MemoryRecord {
    public enum Layer {
        SHORT_TERM, WORKING, EPISODIC, SEMANTIC, PERSON, SHARED_EXPERIENCE, UNRESOLVED, PREDICTION, EMOTIONAL;
        public boolean durable() { return ordinal() >= EPISODIC.ordinal(); }
    }
    public enum Provenance {
        USER_STATED(5), USER_CONFIRMED(6), IMPORTED(4), OBSERVED(3), AI_INFERRED(1);
        public final int authority;
        Provenance(int authority) { this.authority = authority; }
        public boolean userAttributed() { return this == USER_STATED || this == USER_CONFIRMED; }
    }
    public enum Status { ACTIVE, SUPERSEDED, RETRACTED }

    public static final class Variant {
        public long sourceId;
        public String text;
        public Variant() {}
        public Variant(long sourceId, String text) { this.sourceId = sourceId; this.text = text; }
    }

    public long id;
    public Layer layer = Layer.EPISODIC;
    public String text = "";
    public Provenance provenance = Provenance.USER_STATED;
    public String work = "";
    public String person = "";
    public String personId = "";
    public String slotKey = "";
    public String slotValue = "";
    public int importance = 50;
    public int confidence = 100;
    public double valence = 0;
    public double arousal = 0;
    public int emotion = 0;
    public long createdAt;
    public long eventAt;
    public long validFrom;
    public long validTo;          // 0 = still valid/current; >0 = ended at this time
    public Status status = Status.ACTIVE;
    public long supersedes;
    public long supersededBy;
    public String outcome = "";   // OPEN/RESOLVED/FULFILLED/FAILED/CORRECT/INCORRECT/ABANDONED for UNRESOLVED/PREDICTION
    public long resolvedAt;
    public String resolution = "";
    public long dueAt;
    public int repeatCount = 1;
    public String mergeKey = "";
    public List<Variant> variants = new ArrayList<>();
    public int accessCount;
    public long lastAccessAt;
    public boolean pinned;
    public long mediaMs;
    public List<String> tags = new ArrayList<>();
    public String sourceRef = "";
    public String hash = "";
    public long updatedAt;

    public boolean isOpen() {
        return (layer == Layer.UNRESOLVED || layer == Layer.PREDICTION) && "OPEN".equals(outcome);
    }
    public boolean isCurrent(long now) {
        return status == Status.ACTIVE && (validTo == 0 || validTo > now);
    }
    public boolean historical() { return status == Status.SUPERSEDED || validTo > 0 || supersededBy != 0; }

    public MemoryRecord copy() {
        MemoryRecord r = new MemoryRecord();
        r.id = id; r.layer = layer; r.text = text; r.provenance = provenance; r.work = work; r.person = person;
        r.personId = personId; r.slotKey = slotKey; r.slotValue = slotValue; r.importance = importance;
        r.confidence = confidence; r.valence = valence; r.arousal = arousal; r.emotion = emotion;
        r.createdAt = createdAt; r.eventAt = eventAt; r.validFrom = validFrom; r.validTo = validTo; r.status = status;
        r.supersedes = supersedes; r.supersededBy = supersededBy; r.outcome = outcome; r.resolvedAt = resolvedAt;
        r.resolution = resolution; r.dueAt = dueAt; r.repeatCount = repeatCount; r.mergeKey = mergeKey;
        r.variants = new ArrayList<>();
        for (Variant v : variants) r.variants.add(new Variant(v.sourceId, v.text));
        r.accessCount = accessCount; r.lastAccessAt = lastAccessAt; r.pinned = pinned; r.mediaMs = mediaMs;
        r.tags = new ArrayList<>(tags); r.sourceRef = sourceRef; r.hash = hash; r.updatedAt = updatedAt;
        return r;
    }

    public static String sha256(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest((text == null ? "" : text).getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(64);
            for (byte x : d) b.append(String.format("%02x", x & 0xff));
            return b.toString();
        } catch (Exception e) { throw new IllegalStateException(e); }
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", id); m.put("layer", layer.name()); m.put("text", text);
        m.put("provenance", provenance.name()); m.put("work", work); m.put("person", person);
        m.put("person_id", personId); m.put("slot_key", slotKey); m.put("slot_value", slotValue);
        m.put("importance", importance); m.put("confidence", confidence); m.put("valence", valence);
        m.put("arousal", arousal); m.put("emotion", emotion); m.put("created_at", createdAt);
        m.put("event_at", eventAt); m.put("valid_from", validFrom); m.put("valid_to", validTo);
        m.put("status", status.name()); m.put("supersedes", supersedes); m.put("superseded_by", supersededBy);
        m.put("outcome", outcome); m.put("resolved_at", resolvedAt); m.put("resolution", resolution);
        m.put("due_at", dueAt); m.put("repeat_count", repeatCount); m.put("merge_key", mergeKey);
        List<Object> vs = new ArrayList<>();
        for (Variant v : variants) vs.add(Json.obj("source_id", v.sourceId, "text", v.text));
        m.put("variants", vs);
        m.put("access_count", accessCount); m.put("last_access_at", lastAccessAt); m.put("pinned", pinned);
        m.put("media_ms", mediaMs); m.put("tags", new ArrayList<>(tags)); m.put("source_ref", sourceRef);
        m.put("hash", hash); m.put("updated_at", updatedAt);
        return m;
    }

    public static MemoryRecord fromJson(Map<String, Object> m) {
        MemoryRecord r = new MemoryRecord();
        r.id = Json.lng(m, "id", 0);
        r.layer = enumOr(Layer.class, Json.str(m, "layer", "EPISODIC"), Layer.EPISODIC);
        r.text = Json.str(m, "text", "");
        r.provenance = enumOr(Provenance.class, Json.str(m, "provenance", "USER_STATED"), Provenance.USER_STATED);
        r.work = Json.str(m, "work", "");
        r.person = Json.str(m, "person", "");
        r.personId = Json.str(m, "person_id", "");
        r.slotKey = Json.str(m, "slot_key", "");
        r.slotValue = Json.str(m, "slot_value", "");
        r.importance = Json.integer(m, "importance", 50);
        r.confidence = Json.integer(m, "confidence", 100);
        r.valence = Json.dbl(m, "valence", 0);
        r.arousal = Json.dbl(m, "arousal", 0);
        r.emotion = Json.integer(m, "emotion", 0);
        r.createdAt = Json.lng(m, "created_at", 0);
        r.eventAt = Json.lng(m, "event_at", r.createdAt);
        r.validFrom = Json.lng(m, "valid_from", r.createdAt);
        r.validTo = Json.lng(m, "valid_to", 0);
        r.status = enumOr(Status.class, Json.str(m, "status", "ACTIVE"), Status.ACTIVE);
        r.supersedes = Json.lng(m, "supersedes", 0);
        r.supersededBy = Json.lng(m, "superseded_by", 0);
        r.outcome = Json.str(m, "outcome", "");
        r.resolvedAt = Json.lng(m, "resolved_at", 0);
        r.resolution = Json.str(m, "resolution", "");
        r.dueAt = Json.lng(m, "due_at", 0);
        r.repeatCount = Json.integer(m, "repeat_count", 1);
        r.mergeKey = Json.str(m, "merge_key", "");
        for (Object o : Json.list(m, "variants")) {
            Map<String, Object> vm = Json.map(o);
            r.variants.add(new Variant(Json.lng(vm, "source_id", 0), Json.str(vm, "text", "")));
        }
        r.accessCount = Json.integer(m, "access_count", 0);
        r.lastAccessAt = Json.lng(m, "last_access_at", 0);
        r.pinned = Json.bool(m, "pinned", false);
        r.mediaMs = Json.lng(m, "media_ms", 0);
        for (Object t : Json.list(m, "tags")) r.tags.add(String.valueOf(t));
        r.sourceRef = Json.str(m, "source_ref", "");
        r.hash = Json.str(m, "hash", "");
        r.updatedAt = Json.lng(m, "updated_at", 0);
        return r;
    }

    private static <E extends Enum<E>> E enumOr(Class<E> cls, String name, E fallback) {
        try { return Enum.valueOf(cls, name); } catch (Exception e) { return fallback; }
    }

    public String tagsCsv() { return String.join(",", tags); }
    public static List<String> parseTags(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.isBlank()) return out;
        for (String t : csv.split(",")) if (!t.isBlank()) out.add(t.strip());
        return out;
    }
}
