package dev.muse.plus;

import org.json.JSONObject;

/** Validates model output as untrusted data before it can affect the companion. */
record ObservationDecision(String action, int score, String text, String emotion,
                           String activity, int activityConfidence, String reason,
                           Double valence, Double arousal, String memoryCandidate) {
    static ObservationDecision parse(String raw) throws Exception {
        if (raw == null || raw.length() > 6144) throw new IllegalArgumentException("判定が長すぎます");
        JSONObject data = new JSONObject(raw);
        Object action = data.opt("act"), score = data.opt("score"), text = data.opt("text");
        if (!(action instanceof String) || !Rules.OBSERVATION_ACTIONS.contains(action)
                || !(score instanceof Integer) || (int) score < 0 || (int) score > 100
                || !(text == null || text instanceof String)) throw new IllegalArgumentException("判定形式が不正です");
        String spoken = text == null ? "" : ((String) text).strip();
        if (spoken.length() > 360) throw new IllegalArgumentException("発言が長すぎます");
        Object confidence = data.opt("activity_confidence");
        int activityScore = confidence instanceof Integer ? (int) confidence : 0;
        String memory = string(data, "memory_candidate").strip();
        if (memory.length() > 300) memory = "";
        return new ObservationDecision((String) action, (int) score, spoken,
                string(data, "emotion"), string(data, "activity"), activityScore, string(data, "reason"),
                number(data, "self_valence", -1, 1), number(data, "self_arousal", 0, 1), memory);
    }
    /** Optional narrative note of the same answer; invalid or missing notes are empty, never an error. */
    static StoryNote story(String raw) {
        try { return raw == null || raw.length() > 6144 ? StoryNote.EMPTY : StoryNote.parse(new JSONObject(raw).opt("story")); }
        catch (Exception invalid) { return StoryNote.EMPTY; }
    }
    /** A title the model saw on screen, proposed to the user; never applied without a tap. */
    static String workTitle(String raw) {
        try {
            Object story = raw == null || raw.length() > 6144 ? null : new JSONObject(raw).opt("story");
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
