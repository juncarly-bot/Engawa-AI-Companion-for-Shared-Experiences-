package dev.engawa.episodic;

import java.util.LinkedHashMap;
import java.util.Map;

/** A natural topic candidate derived from relationship and shared-experience memory. */
public final class TopicSuggestion {
    public MemoryRecord record;
    public String reason = "";        // open_promise, goal, prediction, work_progress, preference, shared_experience, unresolved
    public String displayText = "";   // fixed template prefix + stored record text (no invented facts)
    public double score;
    public String provenanceLabel = "";

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("memory_id", record.id);
        m.put("reason", reason);
        m.put("display_text", displayText);
        m.put("raw_text", record.text);
        m.put("score", RecallHit.round(score, 6));
        m.put("provenance", record.provenance.name());
        m.put("provenance_label", provenanceLabel);
        m.put("layer", record.layer.name());
        m.put("work", record.work);
        m.put("slot_key", record.slotKey);
        return m;
    }
}
