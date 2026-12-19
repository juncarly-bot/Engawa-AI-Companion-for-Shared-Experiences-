package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa Common Event v1 (research Stage 6 EVENT_SCHEMA.json) used by the Phase 5 timeline. Also carries the
 * Narrative Event Profile v1 vocabulary/crosswalk from the long-video teacher lab. Strict validation: required 13
 * fields, known enums, non-negative timestamps, confidence 0..1, string arrays, attributes object, optional
 * supersedes_event_id / state_reason only.
 */
final class CommonEvent {
    static final Set<String> EVENT_TYPES = Set.of("scene_cut", "screen_change", "visual_object", "person_track",
            "person_reentry", "speech_segment", "speaker_turn", "audio_event", "audio_overlap", "asr_segment",
            "game_state", "hud_value", "game_event", "contradiction", "retraction", "memory_item",
            "memory_retrieval", "reaction_candidate", "importance_event");
    static final Set<String> SOURCES = Set.of("vad", "asr", "audio_model", "vision_model", "ocr", "tracker",
            "heuristic", "memory", "game_internal", "teacher_model", "user", "cloud_perception");
    static final Set<String> STATES = Set.of("observed", "inferred", "uncertain", "retracted");
    static final Set<String> NARRATIVE_TYPES = Set.of("person_appearance", "scene_state", "action_event",
            "dialogue_event", "past_reference", "causal_link", "foreshadow_hint", "prediction", "payoff_event", "summary");
    static final Map<String, String> NARRATIVE_TO_COMMON = Map.ofEntries(
            Map.entry("person_appearance", "visual_object"), Map.entry("scene_state", "visual_object"),
            Map.entry("action_event", "importance_event"), Map.entry("dialogue_event", "asr_segment"),
            Map.entry("past_reference", "memory_item"), Map.entry("causal_link", "importance_event"),
            Map.entry("foreshadow_hint", "importance_event"), Map.entry("prediction", "importance_event"),
            Map.entry("payoff_event", "importance_event"), Map.entry("summary", "importance_event"));
    static final Set<String> REQUIRED_KEYS = Set.of("event_id", "session_id", "event_type", "media_ms", "available_ms",
            "source", "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at", "model_version", "state");
    static final Set<String> OPTIONAL_KEYS = Set.of("supersedes_event_id", "state_reason");

    final String eventId;
    final String sessionId;
    final String eventType;
    final long mediaMs;
    final long availableMs;
    final String source;
    final double confidence;
    final List<String> entityIds;
    final JSONObject attributes;
    final List<String> evidenceIds;
    final Long expiresAt;
    final String modelVersion;
    final String state;
    final String supersedesEventId;
    final String stateReason;

    CommonEvent(String eventId, String sessionId, String eventType, long mediaMs, long availableMs, String source,
                double confidence, List<String> entityIds, JSONObject attributes, List<String> evidenceIds,
                Long expiresAt, String modelVersion, String state, String supersedesEventId, String stateReason) {
        this.eventId = eventId == null ? "" : eventId;
        this.sessionId = sessionId == null ? "" : sessionId;
        this.eventType = eventType == null ? "" : eventType;
        this.mediaMs = mediaMs;
        this.availableMs = availableMs;
        this.source = source == null ? "" : source;
        this.confidence = confidence;
        this.entityIds = entityIds == null ? List.of() : List.copyOf(entityIds);
        this.attributes = attributes == null ? new JSONObject() : attributes;
        this.evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
        this.expiresAt = expiresAt;
        this.modelVersion = modelVersion == null ? "" : modelVersion;
        this.state = state == null ? "" : state;
        this.supersedesEventId = supersedesEventId == null || supersedesEventId.isBlank() ? null : supersedesEventId;
        this.stateReason = stateReason == null || stateReason.isBlank() ? null : stateReason;
    }

    String workId() { return attributes.optString("work_id", ""); }
    String text() {
        String t = attributes.optString("text", "");
        if (t.isBlank()) t = attributes.optString("subtitle", "");
        return t.strip();
    }
    boolean isHypothesis() {
        return state.equals("inferred") || state.equals("uncertain")
                || eventType.equals("prediction") || eventType.equals("causal_link") || eventType.equals("foreshadow_hint");
    }

    /** Returns null when valid, otherwise a short reason. */
    String validate() {
        if (eventId.isBlank()) return "event_id";
        if (sessionId.isBlank()) return "session_id";
        if (!EVENT_TYPES.contains(eventType)) return "event_type:" + eventType;
        if (mediaMs < 0) return "media_ms";
        if (availableMs < 0) return "available_ms";
        if (!SOURCES.contains(source)) return "source:" + source;
        if (!Double.isFinite(confidence) || confidence < 0.0 || confidence > 1.0) return "confidence";
        for (String e : entityIds) if (e == null || e.isBlank()) return "entity_ids";
        for (String e : evidenceIds) if (e == null || e.isBlank()) return "evidence_ids";
        if (attributes == null) return "attributes";
        if (expiresAt != null && expiresAt < 0) return "expires_at";
        if (modelVersion.isBlank()) return "model_version";
        if (!STATES.contains(state)) return "state:" + state;
        return null;
    }

    JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("event_id", eventId).put("session_id", sessionId).put("event_type", eventType)
                    .put("media_ms", mediaMs).put("available_ms", availableMs).put("source", source)
                    .put("confidence", confidence).put("entity_ids", new JSONArray(entityIds))
                    .put("attributes", attributes).put("evidence_ids", new JSONArray(evidenceIds))
                    .put("expires_at", expiresAt == null ? JSONObject.NULL : expiresAt)
                    .put("model_version", modelVersion).put("state", state);
            if (supersedesEventId != null) o.put("supersedes_event_id", supersedesEventId);
            if (stateReason != null) o.put("state_reason", stateReason);
        } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        return o;
    }

    /** Strict Common Event v1 parser; throws IllegalArgumentException when the envelope is invalid. */
    static CommonEvent fromJson(JSONObject o) {
        if (o == null) throw new IllegalArgumentException("event");
        for (String k : REQUIRED_KEYS) if (!o.has(k)) throw new IllegalArgumentException("missing:" + k);
        for (java.util.Iterator<String> it = o.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!REQUIRED_KEYS.contains(k) && !OPTIONAL_KEYS.contains(k))
                throw new IllegalArgumentException("unknown:" + k);
        }
        try {
            Object attrs = o.get("attributes");
            if (!(attrs instanceof JSONObject)) throw new IllegalArgumentException("attributes");
            Object ents = o.get("entity_ids"), evid = o.get("evidence_ids");
            if (!(ents instanceof JSONArray) || !(evid instanceof JSONArray)) throw new IllegalArgumentException("arrays");
            List<String> entityIds = stringList((JSONArray) ents, "entity_ids");
            List<String> evidenceIds = stringList((JSONArray) evid, "evidence_ids");
            Long expires = o.isNull("expires_at") ? null : o.getLong("expires_at");
            String supersedes = o.has("supersedes_event_id") && !o.isNull("supersedes_event_id")
                    ? o.getString("supersedes_event_id") : null;
            String reason = o.has("state_reason") && !o.isNull("state_reason") ? o.getString("state_reason") : null;
            CommonEvent e = new CommonEvent(o.getString("event_id"), o.getString("session_id"), o.getString("event_type"),
                    o.getLong("media_ms"), o.getLong("available_ms"), o.getString("source"), o.getDouble("confidence"),
                    entityIds, (JSONObject) attrs, evidenceIds, expires, o.getString("model_version"),
                    o.getString("state"), supersedes, reason);
            String error = e.validate();
            if (error != null) throw new IllegalArgumentException(error);
            return e;
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw new IllegalArgumentException(invalid.getMessage(), invalid);
        }
    }

    private static List<String> stringList(JSONArray arr, String name) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            Object v = arr.get(i);
            if (!(v instanceof String s) || s.isBlank()) throw new IllegalArgumentException(name);
            out.add(s);
        }
        return out;
    }

    Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("event_id", eventId); m.put("media_ms", mediaMs); m.put("event_type", eventType);
        m.put("state", state); m.put("confidence", confidence); m.put("text", text());
        return m;
    }
}
