import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** Dependency-free reference of an Android-like lightweight event consumer.
 *  Loads Engawa Common Event v1 JSONL, validates required fields/enums, indexes by time/entity/type,
 *  handles retracted/superseded events, runs time/entity/type/keyword queries and scaling benchmarks.
 *  Pure JDK 17; mirrors the semantics proposed for the Android lightweight cognitive engine.
 *  Not tested on an Android device. */
public final class EngawaEventLite {
    static final Set<String> COMMON_TYPES = new HashSet<>(Arrays.asList(
            "scene_cut", "screen_change", "visual_object", "person_track", "person_reentry",
            "speech_segment", "speaker_turn", "audio_event", "audio_overlap", "asr_segment",
            "game_state", "hud_value", "game_event", "contradiction", "retraction",
            "memory_item", "memory_retrieval", "reaction_candidate", "importance_event"));
    static final Set<String> STATES = new HashSet<>(Arrays.asList("observed", "inferred", "uncertain", "retracted"));
    static final Set<String> SOURCES = new HashSet<>(Arrays.asList(
            "vad", "asr", "audio_model", "vision_model", "ocr", "tracker", "heuristic", "memory",
            "game_internal", "teacher_model", "user", "cloud_perception"));

    static final class Event {
        String eventId, sessionId, type, source, modelVersion, state, reason, text, supersedes;
        long mediaMs, availableMs;
        double confidence;
        Long expiresAt;
        List<String> entityIds, evidenceIds;
        Map<String, Object> attrs;
        List<String> participants;
    }

    static String asString(Object o) { return o instanceof String ? (String) o : null; }
    static Long asLong(Object o) {
        if (o instanceof Long) return (Long) o;
        if (o instanceof Double) { double d = (Double) o; if (d == Math.rint(d) && Math.abs(d) < 9e18) return (long) d; }
        return null;
    }
    static Double asDouble(Object o) {
        if (o instanceof Number) return ((Number) o).doubleValue();
        return null;
    }
    static List<String> asStringList(Object o) {
        if (!(o instanceof List)) return null;
        List<String> out = new ArrayList<>();
        for (Object x : (List<?>) o) {
            if (!(x instanceof String) || ((String) x).isEmpty()) return null;
            out.add((String) x);
        }
        return out;
    }

    @SuppressWarnings("unchecked")
    static String validate(Map<String, Object> m) {
        String[] req = {"event_id", "session_id", "event_type", "media_ms", "available_ms", "source",
                "confidence", "entity_ids", "attributes", "evidence_ids", "expires_at", "model_version", "state"};
        Set<String> allowed = new HashSet<>(Arrays.asList(req));
        allowed.add("supersedes_event_id"); allowed.add("state_reason");
        for (String k : req) if (!m.containsKey(k)) return "missing:" + k;
        for (String k : m.keySet()) if (!allowed.contains(k)) return "additionalProperty:" + k;
        if (asString(m.get("event_id")) == null || ((String) m.get("event_id")).isEmpty()) return "bad_event_id";
        if (asString(m.get("session_id")) == null || ((String) m.get("session_id")).isEmpty()) return "bad_session_id";
        if (!COMMON_TYPES.contains(asString(m.get("event_type")))) return "bad_event_type";
        if (!SOURCES.contains(asString(m.get("source")))) return "bad_source";
        if (!STATES.contains(asString(m.get("state")))) return "bad_state";
        Long media = asLong(m.get("media_ms")); if (media == null || media < 0) return "bad_media_ms";
        Long avail = asLong(m.get("available_ms")); if (avail == null || avail < 0) return "bad_available_ms";
        Double conf = asDouble(m.get("confidence")); if (conf == null || conf < 0 || conf > 1) return "bad_confidence";
        if (asStringList(m.get("entity_ids")) == null) return "bad_entity_ids";
        if (asStringList(m.get("evidence_ids")) == null) return "bad_evidence_ids";
        if (!(m.get("attributes") instanceof Map)) return "bad_attributes";
        if (m.get("expires_at") != null) { Long e = asLong(m.get("expires_at")); if (e == null || e < 0) return "bad_expires_at"; }
        if (asString(m.get("model_version")) == null || ((String) m.get("model_version")).isEmpty()) return "bad_model_version";
        if (m.containsKey("supersedes_event_id") && m.get("supersedes_event_id") != null && asString(m.get("supersedes_event_id")) == null) return "bad_supersedes";
        if (m.containsKey("state_reason") && m.get("state_reason") != null && asString(m.get("state_reason")) == null) return "bad_state_reason";
        return null;
    }

    @SuppressWarnings("unchecked")
    static Event toEvent(Map<String, Object> m) {
        Event e = new Event();
        e.eventId = (String) m.get("event_id");
        e.sessionId = (String) m.get("session_id");
        e.type = (String) m.get("event_type");
        e.mediaMs = asLong(m.get("media_ms"));
        e.availableMs = asLong(m.get("available_ms"));
        e.source = (String) m.get("source");
        e.confidence = asDouble(m.get("confidence"));
        e.entityIds = asStringList(m.get("entity_ids"));
        e.evidenceIds = asStringList(m.get("evidence_ids"));
        e.expiresAt = asLong(m.get("expires_at"));
        e.modelVersion = (String) m.get("model_version");
        e.state = (String) m.get("state");
        e.supersedes = asString(m.get("supersedes_event_id"));
        e.reason = asString(m.get("state_reason"));
        e.attrs = (Map<String, Object>) m.get("attributes");
        e.text = asString(e.attrs.get("text"));
        e.participants = asStringList(e.attrs.get("participants"));
        return e;
    }

    static double median(List<Double> xs) {
        if (xs.isEmpty()) return 0.0;
        List<Double> c = new ArrayList<>(xs); Collections.sort(c);
        int n = c.size();
        return n % 2 == 1 ? c.get(n / 2) : 0.5 * (c.get(n / 2 - 1) + c.get(n / 2));
    }
    static double p95(List<Double> xs) {
        if (xs.isEmpty()) return 0.0;
        List<Double> c = new ArrayList<>(xs); Collections.sort(c);
        return c.get(Math.min(c.size() - 1, (int) Math.floor(0.95 * (c.size() - 1))));
    }
    static String jesc(String s) {
        if (s == null) return "null";
        StringBuilder b = new StringBuilder("\"");
        for (char c : s.toCharArray()) {
            switch (c) {
                case '"': b.append("\\\""); break;
                case '\\': b.append("\\\\"); break;
                case '\n': b.append("\\n"); break;
                case '\r': b.append("\\r"); break;
                case '\t': b.append("\\t"); break;
                default:
                    if (c < 32) b.append(String.format("\\u%04x", (int) c)); else b.append(c);
            }
        }
        return b.append("\"").toString();
    }

    public static void main(String[] args) throws Exception {
        String input = null, out = null;
        for (int k = 0; k < args.length; k++) {
            if (args[k].equals("--input")) input = args[++k];
            else if (args[k].equals("--out")) out = args[++k];
        }
        if (input == null) { System.err.println("usage: EngawaEventLite --input common.jsonl [--out result.json]"); System.exit(2); }
        long t0 = System.nanoTime();
        List<String> lines = Files.readAllLines(Paths.get(input), StandardCharsets.UTF_8);
        List<Event> events = new ArrayList<>();
        Map<String, String> rejectExamples = new LinkedHashMap<>();
        int nLines = 0, rejected = 0, parseErrors = 0;
        long inputBytes = Files.size(Paths.get(input));
        for (String line : lines) {
            if (line.trim().isEmpty()) continue;
            nLines++;
            try {
                Object obj = JsonLite.parse(line);
                if (!(obj instanceof Map)) { rejected++; rejectExamples.putIfAbsent("not_object", "line " + nLines); continue; }
                @SuppressWarnings("unchecked") Map<String, Object> m = (Map<String, Object>) obj;
                String err = validate(m);
                if (err != null) { rejected++; rejectExamples.putIfAbsent(err, "line " + nLines); continue; }
                events.add(toEvent(m));
            } catch (Exception ex) {
                parseErrors++; rejected++;
                rejectExamples.putIfAbsent("parse:" + ex.getMessage(), "line " + nLines);
            }
        }
        long tLoad = System.nanoTime() - t0;
        // indexes
        events.sort(Comparator.comparingLong(e -> e.mediaMs));
        Map<String, List<Event>> byType = new HashMap<>();
        Map<String, List<Event>> byEntity = new HashMap<>();
        Map<String, List<Event>> byState = new HashMap<>();
        Set<String> superseded = new HashSet<>();
        for (Event e : events) {
            byType.computeIfAbsent(e.type, k -> new ArrayList<>()).add(e);
            byState.computeIfAbsent(e.state, k -> new ArrayList<>()).add(e);
            for (String id : e.entityIds) byEntity.computeIfAbsent(id, k -> new ArrayList<>()).add(e);
            if (e.supersedes != null) superseded.add(e.supersedes);
        }
        List<Event> active = new ArrayList<>();
        for (Event e : events) if (!e.state.equals("retracted") && !superseded.contains(e.eventId)) active.add(e);
        // deterministic timing benchmarks on loaded fixture
        Random rnd = new Random(20261219);
        List<Double> tTime = new ArrayList<>(), tEnt = new ArrayList<>(), tType = new ArrayList<>(), tKw = new ArrayList<>();
        List<String> entKeys = new ArrayList<>(byEntity.keySet()); Collections.sort(entKeys);
        List<String> typeKeys = new ArrayList<>(byType.keySet()); Collections.sort(typeKeys);
        long minMs = events.isEmpty() ? 0 : events.get(0).mediaMs;
        long maxMs = events.isEmpty() ? 1000 : events.get(events.size() - 1).mediaMs;
        for (int q = 0; q < 300; q++) {
            long a = minMs + (long) (rnd.nextDouble() * Math.max(1, maxMs - minMs));
            long b = a + 60000L;
            long s = System.nanoTime();
            List<Event> res = new ArrayList<>();
            for (Event e : events) if (e.mediaMs >= a && e.mediaMs <= b && !e.state.equals("retracted")) res.add(e);
            tTime.add((System.nanoTime() - s) / 1e6);
            if (!entKeys.isEmpty()) {
                String k = entKeys.get(q % entKeys.size());
                s = System.nanoTime();
                List<Event> r2 = byEntity.getOrDefault(k, Collections.emptyList());
                int c = 0; for (Event e : r2) if (!e.state.equals("retracted")) c++;
                tEnt.add((System.nanoTime() - s) / 1e6);
            }
            if (!typeKeys.isEmpty()) {
                String k = typeKeys.get(q % typeKeys.size());
                s = System.nanoTime();
                List<Event> r3 = byType.getOrDefault(k, Collections.emptyList());
                int c = 0; for (Event e : r3) if (e.state.equals("observed")) c++;
                tType.add((System.nanoTime() - s) / 1e6);
            }
            String kw = q % 2 == 0 ? "woman" : "the";
            s = System.nanoTime();
            int c = 0;
            for (Event e : active) if (e.text != null && e.text.toLowerCase().contains(kw)) c++;
            tKw.add((System.nanoTime() - s) / 1e6);
        }
        // scaling benchmark: replicate events with unique ids
        int baseN = Math.max(1, events.size());
        int[] targets = {baseN, Math.max(baseN, 1000), Math.max(baseN, 5000), Math.max(baseN, 10000)};
        StringBuilder scaleJson = new StringBuilder("[");
        for (int ti = 0; ti < targets.length; ti++) {
            int target = targets[ti];
            List<Event> rep = new ArrayList<>();
            for (int j = 0; j < target; j++) {
                Event src = events.get(j % baseN);
                Event e = new Event();
                e.eventId = src.eventId + "_r" + (j / baseN);
                e.sessionId = src.sessionId; e.type = src.type; e.mediaMs = src.mediaMs + (j / baseN) * (maxMs + 1000L);
                e.availableMs = e.mediaMs; e.source = src.source; e.confidence = src.confidence;
                e.entityIds = src.entityIds; e.evidenceIds = src.evidenceIds; e.expiresAt = null;
                e.modelVersion = src.modelVersion; e.state = src.state; e.supersedes = null;
                e.attrs = src.attrs; e.text = src.text; e.participants = src.participants;
                rep.add(e);
            }
            long ss = System.nanoTime();
            Map<String, List<Event>> idx = new HashMap<>();
            Map<String, List<Event>> ent = new HashMap<>();
            for (Event e : rep) {
                idx.computeIfAbsent(e.type, k -> new ArrayList<>()).add(e);
                for (String id : e.entityIds) ent.computeIfAbsent(id, k -> new ArrayList<>()).add(e);
            }
            long loadT = System.nanoTime() - ss;
            List<Double> qt = new ArrayList<>();
            for (int q = 0; q < 100; q++) {
                String k = entKeys.isEmpty() ? "none" : entKeys.get(q % entKeys.size());
                long s2 = System.nanoTime();
                List<Event> r = ent.getOrDefault(k, Collections.emptyList());
                int c = 0; for (Event e : r) if (!e.state.equals("retracted")) c++;
                qt.add((System.nanoTime() - s2) / 1e6);
            }
            if (ti > 0) scaleJson.append(",");
            scaleJson.append("{\"n_events\":").append(rep.size())
                    .append(",\"index_ms\":").append(String.format(Locale.ROOT, "%.3f", loadT / 1e6))
                    .append(",\"entity_query_median_ms\":").append(String.format(Locale.ROOT, "%.4f", median(qt)))
                    .append("}");
        }
        scaleJson.append("]");
        // summary JSON
        StringBuilder sb = new StringBuilder();
        sb.append("{\n  \"schema\": \"engawa-event-lite-java-v1\",\n");
        sb.append("  \"input\": ").append(jesc(Paths.get(input).getFileName().toString())).append(",\n");
        sb.append("  \"input_bytes\": ").append(inputBytes).append(",\n");
        sb.append("  \"n_lines\": ").append(nLines).append(",\n");
        sb.append("  \"n_valid\": ").append(events.size()).append(",\n");
        sb.append("  \"n_rejected\": ").append(rejected).append(",\n");
        sb.append("  \"parse_errors\": ").append(parseErrors).append(",\n");
        sb.append("  \"validation_rate\": ").append(String.format(Locale.ROOT, "%.4f", nLines == 0 ? 0 : (double) events.size() / nLines)).append(",\n");
        sb.append("  \"load_validate_index_ms\": ").append(String.format(Locale.ROOT, "%.3f", tLoad / 1e6)).append(",\n");
        sb.append("  \"n_active\": ").append(active.size()).append(",\n");
        sb.append("  \"n_entities\": ").append(byEntity.size()).append(",\n");
        sb.append("  \"by_type\": {");
        for (int k = 0; k < typeKeys.size(); k++) {
            if (k > 0) sb.append(",");
            sb.append(jesc(typeKeys.get(k))).append(":").append(byType.get(typeKeys.get(k)).size());
        }
        sb.append("},\n  \"by_state\": {");
        List<String> stateKeys = new ArrayList<>(byState.keySet()); Collections.sort(stateKeys);
        for (int k = 0; k < stateKeys.size(); k++) {
            if (k > 0) sb.append(",");
            sb.append(jesc(stateKeys.get(k))).append(":").append(byState.get(stateKeys.get(k)).size());
        }
        sb.append("},\n");
        sb.append("  \"benchmarks_ms\": {");
        sb.append("\"time_range_median\":").append(String.format(Locale.ROOT, "%.5f", median(tTime)));
        sb.append(",\"time_range_p95\":").append(String.format(Locale.ROOT, "%.5f", p95(tTime)));
        sb.append(",\"entity_lookup_median\":").append(String.format(Locale.ROOT, "%.5f", median(tEnt)));
        sb.append(",\"type_lookup_median\":").append(String.format(Locale.ROOT, "%.5f", median(tType)));
        sb.append(",\"keyword_scan_median\":").append(String.format(Locale.ROOT, "%.5f", median(tKw)));
        sb.append("},\n");
        sb.append("  \"scaling\": ").append(scaleJson).append(",\n");
        sb.append("  \"reject_examples\": {");
        int rk = 0;
        for (Map.Entry<String, String> en : rejectExamples.entrySet()) {
            if (rk++ > 0) sb.append(",");
            sb.append(jesc(en.getKey())).append(":").append(jesc(en.getValue()));
        }
        sb.append("}\n}\n");
        if (out != null) Files.writeString(Paths.get(out), sb.toString(), StandardCharsets.UTF_8);
        System.out.print(sb.toString());
    }
}
