package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Ranked recall result plus abstention state and timing. */
public final class RecallResult {
    public final List<RecallHit> hits = new ArrayList<>();
    public boolean abstained;
    public String abstainReason = "";
    public String query = "";
    public boolean spontaneous;
    public long latencyNanos;
    public int poolSize;
    public int coldCandidates;
    public int rehydratedCount;

    public boolean isEmpty() { return hits.isEmpty(); }
    public List<Long> ids() { List<Long> out = new ArrayList<>(); for (RecallHit h : hits) out.add(h.record.id); return out; }
    public RecallHit top() { return hits.isEmpty() ? null : hits.get(0); }
    public double bestScore() { return hits.isEmpty() ? 0 : hits.get(0).score; }

    public Map<String, Object> toJson(boolean withHits) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("query", query);
        m.put("abstained", abstained);
        m.put("abstain_reason", abstainReason);
        m.put("spontaneous", spontaneous);
        m.put("hit_count", hits.size());
        m.put("pool_size", poolSize);
        m.put("cold_candidates", coldCandidates);
        m.put("rehydrated_count", rehydratedCount);
        m.put("latency_ms", RecallHit.round(latencyNanos / 1e6, 4));
        if (withHits) {
            List<Object> hs = new ArrayList<>();
            for (RecallHit h : hits) hs.add(h.toJson());
            m.put("hits", hs);
        } else {
            List<Object> ids = new ArrayList<>();
            for (RecallHit h : hits) ids.add(h.record.id);
            m.put("hit_ids", ids);
        }
        return m;
    }
}
