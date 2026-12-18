package dev.muse.plus;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 9 item 1: one common cognition event shared by vision, hearing, memory, conversation and emotion.
 * Field names follow the research handoff (event_id, session_id, event_type, media_ms, available_ms, source,
 * confidence, entity_ids, attributes, evidence_ids, expires_at, model_version) plus the truth state
 * observed / inferred / uncertain / retracted. Pure Java; transient, never stores raw pixels or PCM.
 */
final class CognitionEvent {
    enum State { OBSERVED, INFERRED, UNCERTAIN, RETRACTED }

    record Event(long eventId, String sessionId, String eventType, long mediaMs, long availableMs, String source,
                 double confidence, List<String> entityIds, Map<String, String> attributes, List<String> evidenceIds,
                 long expiresAt, String modelVersion, State state) {
        Event {
            sessionId = sessionId == null ? "" : sessionId;
            eventType = eventType == null || eventType.isBlank() ? "unknown" : eventType;
            source = source == null ? "" : source;
            confidence = Double.isFinite(confidence) ? Math.max(0, Math.min(1, confidence)) : 0;
            entityIds = entityIds == null ? List.of() : List.copyOf(entityIds);
            attributes = attributes == null ? Map.of()
                    : Collections.unmodifiableMap(new LinkedHashMap<>(attributes));
            evidenceIds = evidenceIds == null ? List.of() : List.copyOf(evidenceIds);
            modelVersion = modelVersion == null ? "" : modelVersion;
            state = state == null ? State.INFERRED : state;
        }

        long lateMs() { return availableMs - mediaMs; }
        boolean retracted() { return state == State.RETRACTED; }
        boolean visible(long nowMs, long mediaCapMs) {
            return state != State.RETRACTED && availableMs <= nowMs && mediaMs <= mediaCapMs
                    && (expiresAt <= 0 || expiresAt > nowMs);
        }
        String attribute(String key) { return attributes.getOrDefault(key, ""); }
        Event withState(State next) {
            return new Event(eventId, sessionId, eventType, mediaMs, availableMs, source, confidence, entityIds,
                    attributes, evidenceIds, expiresAt, modelVersion, next);
        }
        Event withConfidence(double next) {
            return new Event(eventId, sessionId, eventType, mediaMs, availableMs, source, next, entityIds,
                    attributes, evidenceIds, expiresAt, modelVersion, state);
        }
        /** Same moment from another module: union of evidence/entities/attributes, highest confidence, safest state. */
        Event merge(Event other) {
            List<String> ids = new ArrayList<>(entityIds);
            for (String id : other.entityIds) if (!id.isBlank() && !ids.contains(id)) ids.add(id);
            List<String> evidence = new ArrayList<>(evidenceIds);
            for (String id : other.evidenceIds)
                if (!id.isBlank() && !evidence.contains(id) && evidence.size() < 16) evidence.add(id);
            Map<String, String> attrs = new LinkedHashMap<>(attributes);
            for (var e : other.attributes.entrySet()) attrs.putIfAbsent(e.getKey(), e.getValue());
            State next = state == State.UNCERTAIN || other.state == State.UNCERTAIN ? State.UNCERTAIN
                    : state == State.OBSERVED || other.state == State.OBSERVED ? State.OBSERVED
                    : state == State.RETRACTED || other.state == State.RETRACTED ? State.RETRACTED : State.INFERRED;
            return new Event(eventId, sessionId, eventType, mediaMs, availableMs, source,
                    Math.max(confidence, other.confidence), ids, attrs, evidence, Math.max(expiresAt, other.expiresAt),
                    modelVersion.isBlank() ? other.modelVersion : modelVersion, next);
        }
        /** Identity used to merge duplicate reports of the same moment without losing different evidence. */
        String dedupeKey() {
            long bucket = Math.floorDiv(mediaMs, 100L);
            return sessionId + "|" + eventType + "|" + bucket + "|" + source;
        }
        JSONObject toJson() {
            try {
                var a = new JSONObject();
                for (var e : attributes.entrySet()) a.put(e.getKey(), e.getValue());
                return new JSONObject().put("event_id", eventId).put("session_id", sessionId).put("event_type", eventType)
                        .put("media_ms", mediaMs).put("available_ms", availableMs).put("source", source)
                        .put("confidence", Math.round(confidence * 10000) / 10000.0)
                        .put("entity_ids", new JSONArray(entityIds)).put("attributes", a)
                        .put("evidence_ids", new JSONArray(evidenceIds)).put("expires_at", expiresAt)
                        .put("model_version", modelVersion).put("state", state.name().toLowerCase(Locale.ROOT));
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }
    static Event of(long mediaMs, long availableMs, String sessionId, String eventType, String source, double confidence,
                    List<String> entityIds, Map<String, String> attributes, List<String> evidenceIds, long expiresAt,
                    String modelVersion, State state) {
        return new Event(0, sessionId, eventType, mediaMs, availableMs, source, confidence, entityIds, attributes,
                evidenceIds, expiresAt, modelVersion, state);
    }

    /** Adapter for the existing PerceptionPacket v1 (observed facts, uncertain emotion, conflict abstention). */
    static Event fromPacket(PerceptionPacket.Packet packet, String sessionId, long availableMs) {
        if (packet == null) return null;
        long mediaMs = Math.round(packet.timestamp() * 1000.0);
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("facts", Integer.toString(packet.observedFacts().size()));
        attrs.put("abstain", Boolean.toString(packet.abstainDueToConflict()));
        attrs.put("uncertainty", String.format(Locale.ROOT, "%.3f", packet.uncertainty()));
        attrs.put("importance", String.format(Locale.ROOT, "%.3f", packet.importance()));
        attrs.put("novelty", String.format(Locale.ROOT, "%.3f", packet.novelty()));
        attrs.put("emotion_hypothesis", packet.emotionEstimate().label());
        attrs.put("speech_chars", Integer.toString(packet.speechText() == null ? 0 : packet.speechText().length()));
        State state = packet.abstainDueToConflict() || packet.uncertainty() >= 0.75 ? State.UNCERTAIN : State.OBSERVED;
        return of(mediaMs, availableMs, sessionId, packet.eventType(), "perception", packet.confidence(),
                packet.detectedEntities(), attrs, packet.observedFacts(), mediaMs + 15000, "perception-v1", state);
    }

    /** Adapter for device SceneEvent (pixel/text changes, outcome, audio cues, user speech hints). */
    static Event fromScene(SceneEvent scene, String sessionId, long availableMs) {
        if (scene == null) return null;
        String type = scene.kind().name().toLowerCase(Locale.ROOT);
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("detail", scene.detail());
        attrs.put("importance", Integer.toString(scene.importance()));
        attrs.put("observed", Boolean.toString(scene.observed()));
        attrs.put("key", scene.key());
        long lifetime = scene.kind() == SceneEvent.Kind.STATIC || scene.kind() == SceneEvent.Kind.LONG_DWELL
                ? 10000 : scene.visual() ? 30000 : 60000;
        return of(scene.at(), availableMs, sessionId, type, "scene", scene.confidence() / 100.0, List.of(), attrs,
                List.of(scene.fingerprint()), scene.at() + lifetime, "scene-v1",
                scene.observed() ? State.OBSERVED : State.INFERRED);
    }

    /** Adapter for a delayed SenseVoice result: media_ms stays the utterance start, available_ms is delivery time. */
    static Event fromSpeech(String sessionId, PlaybackWords.Result result, long availableMs) {
        if (result == null || result.text() == null || result.text().isBlank()) return null;
        long mediaMs = result.startMs() > 0 ? result.startMs() : Math.max(0, result.endMs() - 1000);
        long endMs = result.endMs() > 0 ? result.endMs() : mediaMs;
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("text", PerceptionPacket.head(result.text().strip(), 160));
        attrs.put("event", result.event() == null ? "" : result.event());
        attrs.put("span_ms", Long.toString(Math.max(0, endMs - mediaMs)));
        attrs.put("decode_ms", Long.toString(Math.max(0, result.decodeMs())));
        return of(mediaMs, availableMs, sessionId, "speech", "asr", 0.72, List.of(), attrs,
                List.of("asr:" + mediaMs + "-" + endMs), mediaMs + 5 * 60000L, "sensevoice-v1", State.INFERRED);
    }

    /** Adapter for a user-stated message (separates explicit user information from guesses). */
    static Event fromUserText(String sessionId, String text, long availableMs) {
        if (text == null || text.isBlank()) return null;
        Map<String, String> attrs = new LinkedHashMap<>();
        attrs.put("text", PerceptionPacket.head(text.strip(), 160));
        attrs.put("user_stated", "true");
        return of(availableMs, availableMs, sessionId, "user_statement", "user", 1.0, List.of(), attrs, List.of(),
                availableMs + 30 * 60000L, "user-v1", State.OBSERVED);
    }

    private CognitionEvent() {}
}
