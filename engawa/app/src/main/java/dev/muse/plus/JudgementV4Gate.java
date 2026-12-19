package dev.muse.plus;

import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Switchable runtime bridge between the EventTimeline and the ported stage-7 v4 judgement model.
 * Modes (preference "judgementV4Mode"): "legacy" (default; v4 is not run), "shadow" (v4 runs for comparison only,
 * numbers-only counters are recorded, the legacy answer is returned) or "v4" (v4 result / abstention is returned).
 * The default stays legacy until the model is validated on unknown data.
 */
final class JudgementV4Gate {
    static final String PREF = "judgementV4Mode";
    static final String LEGACY = "legacy", SHADOW = "shadow", V4 = "v4";
    private static long shadowCalls, shadowV4Answered, shadowLegacyAnswered, shadowAgree;
    private static String lastReason = "";

    record Result(String answer, List<String> ids, boolean fromV4, String mode, JSONObject diagnostics) {}

    private JudgementV4Gate() {}

    static String mode(Store store) {
        String raw = store.text(PREF, LEGACY);
        return V4.equals(raw) || SHADOW.equals(raw) ? raw : LEGACY;
    }

    static void setMode(Store store, String mode) {
        String value = V4.equals(mode) || SHADOW.equals(mode) ? mode : LEGACY;
        store.prefs.edit().putString(PREF, value).apply();
    }

    static Result evaluate(Store store, String query, long nowMs, long capMs, String workId, String legacyAnswer) {
        return evaluate(EventTimeline.get(store.context()), mode(store), query, nowMs, capMs, workId, legacyAnswer);
    }

    /** Pure overload for JVM tests and callers that own an EventTimeline directly. */
    static Result evaluate(EventTimeline timeline, String mode, String query, long nowMs, long capMs, String workId,
                           String legacyAnswer) {
        String m = V4.equals(mode) || SHADOW.equals(mode) ? mode : LEGACY;
        if (LEGACY.equals(m) || query == null || query.isBlank())
            return new Result(legacyAnswer, List.of(), false, m, null);
        JSONObject request = buildRequest(timeline, query, nowMs, capMs, workId);
        JudgementV4.Outcome v4 = JudgementV4.judge(request);
        String reason = v4.abstained() ? v4.abstainReason() : "answered";
        if (SHADOW.equals(m)) {
            synchronized (JudgementV4Gate.class) {
                shadowCalls++;
                if (v4.answered()) shadowV4Answered++;
                if (legacyAnswer != null && !legacyAnswer.isBlank()) shadowLegacyAnswered++;
                boolean agree = v4.answered() && legacyAnswer != null && !legacyAnswer.isBlank()
                        && (legacyAnswer.contains(v4.answer()) || v4.answer().contains(legacyAnswer.strip()));
                if (agree) shadowAgree++;
                lastReason = reason;
            }
            return new Result(legacyAnswer, List.of(), false, m, v4.diagnostics());
        }
        synchronized (JudgementV4Gate.class) { lastReason = reason; }
        return new Result(v4.answer(), v4.ids(), v4.answered(), m, v4.diagnostics());
    }

    private static JSONObject buildRequest(EventTimeline timeline, String query, long nowMs, long capMs, String workId) {
        JSONObject req = new JSONObject();
        JSONArray events = new JSONArray();
        try {
            req.put("qid", "android").put("text", query).put("now_ms", nowMs).put("cap_ms", capMs);
            List<CommonEvent> list = timeline == null ? List.of() : timeline.judgementVisible(nowMs, capMs, workId);
            for (CommonEvent e : list) {
                String text = e.text();
                if (text.isBlank()) text = e.attributes.optString("label", e.attributes.optString("category", ""));
                if (text.isBlank()) continue;
                String prefix = text.startsWith("【") ? "" : switch (e.source) {
                    case "ocr", "vision_model", "tracker" -> "【映像】";
                    case "asr", "vad", "audio_model" -> "【音声】";
                    default -> e.eventType.equals("prediction") ? "【予想】" : "";
                };
                JSONObject o = new JSONObject();
                o.put("id", e.eventId).put("available_ms", e.availableMs).put("media_ms", e.mediaMs)
                        .put("modality", "text").put("text", prefix + text).put("state", e.state)
                        .put("confidence", e.confidence).put("event_type", e.eventType).put("source", e.source)
                        .put("entity_ids", new JSONArray(e.entityIds));
                if (e.expiresAt != null) o.put("expires_at", e.expiresAt);
                if (e.supersedesEventId != null) o.put("supersedes_event_id", e.supersedesEventId);
                events.put(o);
            }
            req.put("events", events);
        } catch (Exception ignored) {}
        return req;
    }

    static String shadowSummary() {
        synchronized (JudgementV4Gate.class) {
            return "v4 shadow calls=" + shadowCalls + " v4Answered=" + shadowV4Answered + " legacyAnswered="
                    + shadowLegacyAnswered + " agree=" + shadowAgree + " lastReason=" + lastReason;
        }
    }

    static void resetShadow() {
        synchronized (JudgementV4Gate.class) {
            shadowCalls = shadowV4Answered = shadowLegacyAnswered = shadowAgree = 0;
            lastReason = "";
        }
    }
}
