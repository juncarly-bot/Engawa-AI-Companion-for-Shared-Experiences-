package dev.muse.plus;

import org.json.JSONObject;

/** Validates model output as untrusted data before it can affect the companion. */
record ObservationDecision(String action, int score, String text, String emotion,
                           String activity, int activityConfidence, String reason,
                           Double valence, Double arousal, String memoryCandidate) {
    static ObservationDecision parse(String raw) throws Exception {
        if (raw == null || raw.length() > 6144) throw new IllegalArgumentException("判定が長すぎます");
        JSONObject data = new JSONObject(json(raw));
        Object action = data.opt("act"), text = data.opt("text");
        Object score = score(data.opt("score"));
        if (!(action instanceof String) || !Rules.OBSERVATION_ACTIONS.contains(action)
                || !(score instanceof Integer) || (int) score < 0 || (int) score > 100
                || !(text == null || text instanceof String)) throw new IllegalArgumentException("判定形式が不正です");
        String spoken = text == null ? "" : ((String) text).strip();
        if (spoken.length() > 360) throw new IllegalArgumentException("発言が長すぎます");
        Object confidence = score(data.opt("activity_confidence"));
        int activityScore = confidence instanceof Integer ? (int) confidence : 0;
        String memory = string(data, "memory_candidate").strip();
        if (memory.length() > 300) memory = "";
        return new ObservationDecision((String) action, (int) score, spoken,
                string(data, "emotion"), string(data, "activity"), activityScore, string(data, "reason"),
                number(data, "self_valence", -1, 1), number(data, "self_arousal", 0, 1), memory);
    }
    /** The JSON object of an answer that has prose around it (the object itself is still fully validated). */
    static String json(String raw) {
        String t = raw.strip();
        if (t.startsWith("{")) return t;
        int start = t.indexOf('{'), end = t.lastIndexOf('}');
        return start >= 0 && end > start ? t.substring(start, end + 1) : t;
    }

    /**
     * Small models often write a score as 0.8 or 85.0 (measured with Qwen3.5 0.8B in tools/eval).
     * A number is accepted when it is an integer value, or a fraction 0–1 read as a percentage.
     * Strings stay invalid.
     */
    private static Object score(Object raw) {
        if (raw instanceof Integer) return raw;
        if (!(raw instanceof Number n) || raw instanceof Long) return raw instanceof Long l && l >= 0 && l <= 100 ? (int) (long) l : raw;
        double v = n.doubleValue();
        if (!Double.isFinite(v)) return raw;
        if (v > 0 && v < 1) return (int) Math.round(v * 100);
        return v == Math.rint(v) ? (int) v : raw;
    }

    /** Optional narrative note of the same answer; invalid or missing notes are empty, never an error. */
    static StoryNote story(String raw) {
        try { return raw == null || raw.length() > 6144 ? StoryNote.EMPTY : StoryNote.parse(new JSONObject(json(raw)).opt("story")); }
        catch (Exception invalid) { return StoryNote.EMPTY; }
    }
    /** A title the model saw on screen, proposed to the user; never applied without a tap. */
    static String workTitle(String raw) {
        try {
            Object story = raw == null || raw.length() > 6144 ? null : new JSONObject(json(raw)).opt("story");
            if (!(story instanceof JSONObject o) || !(o.opt("work") instanceof String w)) return "";
            String clean = ViewingSession.clean(w);
            return clean.codePointCount(0, clean.length()) > 60 ? "" : clean;
        } catch (Exception invalid) { return ""; }
    }
    private static String string(JSONObject data, String key) {
        Object value = data.opt(key);
        return value instanceof String ? (String) value : "";
    }
    private static Double number(JSONObject data, String key, double low, double high) {
        Object raw = data.opt(key);
        if (!(raw instanceof Number)) return null;
        double value = ((Number) raw).doubleValue();
        return Double.isFinite(value) && value >= low && value <= high ? value : null;
    }
}
