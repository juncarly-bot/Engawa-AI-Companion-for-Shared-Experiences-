package dev.engawa.episodic;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Derived view of relationship continuity (never stored as generated prose; all entries point to stored memories). */
public final class RelationshipProfile {
    public static final class PreferenceView {
        public String slotKey = "";
        public String topic = "";
        public MemoryRecord current;
        public boolean liked;
        public boolean confirmed;       // true only when the current value is user-attributed
        public boolean changed;         // exactly one or more polarity/value changes in history
        public List<MemoryRecord> history = new ArrayList<>();
    }
    public static final class WorkProgress {
        public String work = "";
        public MemoryRecord latest;
        public int memoryCount;
        public int maxEpisode;
        public long maxMediaMs;
        public long lastEventAt;
        public long lastPlayedAt;       // max eventAt of episode memories
        public Map<String, Integer> persons = new LinkedHashMap<>();
    }
    public long now;
    public Map<String, MemoryRecord> currentSlots = new LinkedHashMap<>();
    public List<PreferenceView> preferences = new ArrayList<>();
    public List<MemoryRecord> openPromises = new ArrayList<>();
    public List<MemoryRecord> openGoals = new ArrayList<>();
    public List<MemoryRecord> openItems = new ArrayList<>();
    public List<MemoryRecord> openPredictions = new ArrayList<>();
    public List<MemoryRecord> resolvedPredictions = new ArrayList<>();
    public List<MemoryRecord> sharedSuccesses = new ArrayList<>();
    public List<MemoryRecord> sharedFailures = new ArrayList<>();
    public List<MemoryRecord> milestones = new ArrayList<>();
    public int predictionsCorrect;
    public int predictionsIncorrect;
    public Map<String, WorkProgress> works = new LinkedHashMap<>();

    public double predictionAccuracy() {
        int n = predictionsCorrect + predictionsIncorrect;
        return n == 0 ? 0 : (double) predictionsCorrect / n;
    }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("now", now);
        m.put("slot_count", currentSlots.size());
        List<Object> prefs = new ArrayList<>();
        for (PreferenceView p : preferences) {
            Map<String, Object> pm = new LinkedHashMap<>();
            pm.put("slot_key", p.slotKey); pm.put("topic", p.topic); pm.put("liked", p.liked);
            pm.put("confirmed", p.confirmed); pm.put("changed", p.changed);
            pm.put("current_id", p.current == null ? 0 : p.current.id);
            pm.put("current_text", p.current == null ? "" : p.current.text);
            List<Object> hist = new ArrayList<>();
            for (MemoryRecord h : p.history) hist.add(Json.obj("id", h.id, "text", h.text, "status", h.status.name(),
                    "valid_from", h.validFrom, "valid_to", h.validTo, "provenance", h.provenance.name()));
            pm.put("history", hist);
            prefs.add(pm);
        }
        m.put("preferences", prefs);
        m.put("open_promises", summarize(openPromises));
        m.put("open_goals", summarize(openGoals));
        m.put("open_items", summarize(openItems));
        m.put("open_predictions", summarize(openPredictions));
        m.put("resolved_predictions", summarize(resolvedPredictions));
        m.put("shared_successes", summarize(sharedSuccesses));
        m.put("shared_failures", summarize(sharedFailures));
        m.put("milestones", summarize(milestones));
        m.put("predictions_correct", predictionsCorrect);
        m.put("predictions_incorrect", predictionsIncorrect);
        m.put("prediction_accuracy", RecallHit.round(predictionAccuracy(), 4));
        List<Object> ws = new ArrayList<>();
        for (WorkProgress w : works.values()) {
            Map<String, Object> wm = new LinkedHashMap<>();
            wm.put("work", w.work); wm.put("memory_count", w.memoryCount); wm.put("max_episode", w.maxEpisode);
            wm.put("max_media_ms", w.maxMediaMs); wm.put("last_event_at", w.lastEventAt);
            wm.put("last_played_at", w.lastPlayedAt); wm.put("latest_id", w.latest == null ? 0 : w.latest.id);
            wm.put("latest_text", w.latest == null ? "" : w.latest.text);
            wm.put("persons", w.persons);
            ws.add(wm);
        }
        m.put("works", ws);
        return m;
    }

    private static List<Object> summarize(List<MemoryRecord> list) {
        List<Object> out = new ArrayList<>();
        for (MemoryRecord r : list) out.add(Json.obj("id", r.id, "layer", r.layer.name(), "text", r.text,
                "provenance", r.provenance.name(), "outcome", r.outcome, "due_at", r.dueAt, "event_at", r.eventAt));
        return out;
    }
}
