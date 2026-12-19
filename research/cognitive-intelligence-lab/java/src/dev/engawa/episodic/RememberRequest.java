package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.List;

/** Request object for durable memories. Fluent setters keep call sites readable in Java and Kotlin. */
public final class RememberRequest {
    public MemoryRecord.Layer layer = MemoryRecord.Layer.EPISODIC;
    public String text = "";
    public MemoryRecord.Provenance provenance = MemoryRecord.Provenance.USER_STATED;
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
    public long createdAt = 0;
    public long eventAt = 0;
    public long validFrom = 0;
    public long validTo = 0;
    public String outcome = "";
    public long dueAt = 0;
    public String mergeKey = "";
    public boolean pinned = false;
    public long mediaMs = 0;
    public List<String> tags = new ArrayList<>();
    public String sourceRef = "";
    public boolean allowMerge = true;

    public static RememberRequest of(MemoryRecord.Layer layer, String text) {
        return of(layer, text, MemoryRecord.Provenance.USER_STATED);
    }

    public static RememberRequest of(MemoryRecord.Layer layer, String text, MemoryRecord.Provenance provenance) {
        RememberRequest r = new RememberRequest();
        r.layer = layer; r.text = text; r.provenance = provenance;
        if (layer == MemoryRecord.Layer.UNRESOLVED || layer == MemoryRecord.Layer.PREDICTION) r.outcome = "OPEN";
        return r;
    }

    public RememberRequest layer(MemoryRecord.Layer v) { layer = v; if ((v == MemoryRecord.Layer.UNRESOLVED || v == MemoryRecord.Layer.PREDICTION) && outcome.isEmpty()) outcome = "OPEN"; return this; }
    public RememberRequest text(String v) { text = v; return this; }
    public RememberRequest provenance(MemoryRecord.Provenance v) { provenance = v; return this; }
    public RememberRequest work(String v) { work = v == null ? "" : v; return this; }
    public RememberRequest person(String display, String id) { person = display == null ? "" : display; personId = id == null ? "" : id; return this; }
    public RememberRequest slot(String key, String value) { slotKey = key == null ? "" : key; slotValue = value == null ? "" : value; return this; }
    public RememberRequest importance(int v) { importance = Math.max(0, Math.min(100, v)); return this; }
    public RememberRequest confidence(int v) { confidence = Math.max(0, Math.min(100, v)); return this; }
    public RememberRequest emotion(double val, double aro, int intensity) { valence = val; arousal = aro; emotion = Math.max(0, Math.min(100, intensity)); return this; }
    public RememberRequest at(long created, long event) { createdAt = created; eventAt = event; return this; }
    public RememberRequest eventAt(long v) { eventAt = v; return this; }
    public RememberRequest validFrom(long v) { validFrom = v; return this; }
    public RememberRequest outcome(String v) { outcome = v == null ? "" : v; return this; }
    public RememberRequest due(long v) { dueAt = v; return this; }
    public RememberRequest mergeKey(String v) { mergeKey = v == null ? "" : v; return this; }
    public RememberRequest pinned(boolean v) { pinned = v; return this; }
    public RememberRequest mediaMs(long v) { mediaMs = v; return this; }
    public RememberRequest tag(String v) { if (v != null && !v.isBlank()) tags.add(v.strip()); return this; }
    public RememberRequest sourceRef(String v) { sourceRef = v == null ? "" : v; return this; }
    public RememberRequest allowMerge(boolean v) { allowMerge = v; return this; }

    public RememberRequest copy() {
        RememberRequest r = new RememberRequest();
        r.layer = layer; r.text = text; r.provenance = provenance; r.work = work; r.person = person; r.personId = personId;
        r.slotKey = slotKey; r.slotValue = slotValue; r.importance = importance; r.confidence = confidence;
        r.valence = valence; r.arousal = arousal; r.emotion = emotion; r.createdAt = createdAt; r.eventAt = eventAt;
        r.validFrom = validFrom; r.validTo = validTo; r.outcome = outcome; r.dueAt = dueAt; r.mergeKey = mergeKey;
        r.pinned = pinned; r.mediaMs = mediaMs; r.tags = new ArrayList<>(tags); r.sourceRef = sourceRef;
        r.allowMerge = allowMerge;
        return r;
    }
}
