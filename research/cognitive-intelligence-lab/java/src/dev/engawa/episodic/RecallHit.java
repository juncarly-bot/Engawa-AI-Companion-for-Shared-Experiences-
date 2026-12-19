package dev.engawa.episodic;

import java.util.LinkedHashMap;
import java.util.Map;

/** One ranked memory. The record text is always stored text (or a stored variant) — never generated text. */
public final class RecallHit {
    public MemoryRecord record;
    public double score;
    public boolean rehydrated;
    public double lexical;
    public double salient;
    public double coverage;
    public double vector;
    public double hybrid;
    public double aspectCoverage;
    public double rerank;
    public String reason = "recall";
    /** Feature values used by the lightweight reranker and by dev-only feature export. */
    public Map<String, Double> features = new LinkedHashMap<>();

    public RecallHit() {}
    public RecallHit(MemoryRecord record, double score) { this.record = record; this.score = score; }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("id", record.id);
        m.put("layer", record.layer.name());
        m.put("provenance", record.provenance.name());
        m.put("status", record.status.name());
        m.put("text", record.text);
        m.put("work", record.work);
        m.put("person", record.person);
        m.put("person_id", record.personId);
        m.put("slot_key", record.slotKey);
        m.put("slot_value", record.slotValue);
        m.put("importance", record.importance);
        m.put("confidence", record.confidence);
        m.put("emotion", record.emotion);
        m.put("event_at", record.eventAt);
        m.put("valid_to", record.validTo);
        m.put("repeat_count", record.repeatCount);
        m.put("source_ref", record.sourceRef);
        m.put("tags", record.tags);
        m.put("score", round(score, 6));
        m.put("lexical", round(lexical, 6));
        m.put("salient", round(salient, 6));
        m.put("coverage", round(coverage, 6));
        m.put("vector", round(vector, 6));
        m.put("hybrid", round(hybrid, 6));
        m.put("aspect_coverage", round(aspectCoverage, 6));
        m.put("rerank", round(rerank, 6));
        m.put("rehydrated", rehydrated);
        m.put("reason", reason);
        if (!features.isEmpty()) m.put("features", new LinkedHashMap<>(features));
        return m;
    }

    public static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }
}
