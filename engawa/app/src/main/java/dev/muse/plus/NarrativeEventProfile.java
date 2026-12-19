package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Narrative Event Profile v1 (long-video teacher lab) and strict projection to Common Event v1. Teacher model output
 * never runs on Android; only structured events are consumed. Causal / foreshadow / prediction narrative types are
 * always projected as inferred hypotheses (state=inferred) with a state_reason, so they are never treated as facts.
 */
final class NarrativeEventProfile {
    static final Set<String> TEACHER_HYPOTHESES = Set.of("causal_link", "foreshadow_hint", "prediction");
    static final Set<String> ALLOWED_NARRATIVE_KEYS = Set.of("event_id", "session_id", "event_type", "media_ms",
            "media_end_ms", "available_ms", "source", "confidence", "entity_ids", "attributes", "evidence_ids",
            "expires_at", "model_version", "state", "supersedes_event_id", "state_reason");

    private NarrativeEventProfile() {}

    static String crosswalk(String narrativeType) {
        return CommonEvent.NARRATIVE_TO_COMMON.get(narrativeType);
    }

    /** Validates Narrative Event Profile v1 and returns the strict Common Event v1 projection. */
    static CommonEvent toCommon(JSONObject narrative, long availableOverride) {
        if (narrative == null) throw new IllegalArgumentException("narrative event required");
        for (java.util.Iterator<String> it = narrative.keys(); it.hasNext(); ) {
            String k = it.next();
            if (!ALLOWED_NARRATIVE_KEYS.contains(k)) throw new IllegalArgumentException("unknown:" + k);
        }
        for (String k : CommonEvent.REQUIRED_KEYS)
            if (!narrative.has(k)) throw new IllegalArgumentException("missing:" + k);
        try {
            String type = narrative.getString("event_type");
            if (!CommonEvent.NARRATIVE_TYPES.contains(type)) throw new IllegalArgumentException("narrative_type:" + type);
            if (!"teacher_model".equals(narrative.getString("source"))) throw new IllegalArgumentException("source");
            JSONObject attrs = narrative.getJSONObject("attributes");
            String text = attrs.optString("text", "");
            if (text.isBlank()) throw new IllegalArgumentException("attributes.text");
            String mapped = CommonEvent.NARRATIVE_TO_COMMON.get(type);
            String declared = attrs.optString("common_event_v1_type", mapped);
            if (!mapped.equals(declared)) throw new IllegalArgumentException("common_event_v1_type");
            JSONObject outAttrs = new JSONObject(attrs.toString());
            outAttrs.put("narrative_type", type);
            outAttrs.put("common_event_v1_type", mapped);
            if (narrative.has("media_end_ms") && !narrative.isNull("media_end_ms"))
                outAttrs.put("media_end_ms", narrative.getLong("media_end_ms"));
            List<String> entityIds = strings(narrative.getJSONArray("entity_ids"), "entity_ids");
            List<String> evidenceIds = strings(narrative.getJSONArray("evidence_ids"), "evidence_ids");
            String state = narrative.getString("state");
            String reason = narrative.has("state_reason") && !narrative.isNull("state_reason")
                    ? narrative.getString("state_reason") : null;
            if (TEACHER_HYPOTHESES.contains(type)) {
                // Hypothesis narrative types are always inferred, never observed facts.
                if (!"retracted".equals(state)) state = "inferred";
                if (reason == null || reason.isBlank()) reason = "narrative " + type + " は教師モデルの推測（未確認）";
            }
            long mediaMs = narrative.getLong("media_ms");
            long availableMs = availableOverride >= 0 ? availableOverride
                    : narrative.has("available_ms") ? narrative.getLong("available_ms") : mediaMs;
            Long expires = narrative.isNull("expires_at") ? null : narrative.getLong("expires_at");
            String supersedes = narrative.has("supersedes_event_id") && !narrative.isNull("supersedes_event_id")
                    ? narrative.getString("supersedes_event_id") : null;
            CommonEvent common = new CommonEvent(narrative.getString("event_id"), narrative.getString("session_id"),
                    mapped, mediaMs, availableMs, "teacher_model", narrative.getDouble("confidence"), entityIds,
                    outAttrs, evidenceIds, expires, narrative.getString("model_version"), state, supersedes, reason);
            String error = common.validate();
            if (error != null) throw new IllegalArgumentException(error);
            return common;
        } catch (IllegalArgumentException invalid) {
            throw invalid;
        } catch (Exception invalid) {
            throw new IllegalArgumentException(invalid.getMessage(), invalid);
        }
    }

    static CommonEvent toCommon(JSONObject narrative) { return toCommon(narrative, -1); }

    private static List<String> strings(JSONArray arr, String name) throws Exception {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            Object v = arr.get(i);
            if (!(v instanceof String s) || s.isBlank()) throw new IllegalArgumentException(name);
            out.add(s);
        }
        return out;
    }
}
