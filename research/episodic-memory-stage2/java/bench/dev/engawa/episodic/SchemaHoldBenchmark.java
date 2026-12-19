package dev.engawa.episodic;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stage 2 adapter for the common schema-aware hold/abstain comparison suite (shared with Stage 7 rejection v4).
 * Constructed synthetic items only; no sealed/personal data.
 */
public final class SchemaHoldBenchmark {
    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < argv.length; i += 2) args.put(argv[i], argv[i + 1]);
        Path data = Path.of(args.get("--data"));
        Path out = Path.of(args.get("--out"));
        String variant = args.getOrDefault("--variant", "full");
        EngineConfig cfg = IndependentSuiteBenchmark.configFor(variant, 512, 64, args.getOrDefault("--reranker-weights", ""));
        List<Object> predictions = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                Map<String, Object> item = Json.parseObject(line);
                String qid = Json.str(item, "qid", "");
                long now = Json.lng(item, "now_ms", System.currentTimeMillis());
                long cap = Json.lng(item, "cap_ms", Long.MAX_VALUE / 2);
                String question = Json.str(item, "text", "");
                EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new InMemoryStore(), cfg);
                Map<String, Long> idByEvent = new HashMap<>();
                Map<Long, String> eventById = new HashMap<>();
                List<Map<String, Object>> events = new ArrayList<>();
                for (Object eo : Json.list(item, "events")) events.add(Json.map(eo));
                events.sort(Comparator.comparingLong((Map<String, Object> e) -> Json.lng(e, "available_ms", 0))
                        .thenComparing(e -> Json.str(e, "id", "")));
                for (Map<String, Object> e : events) {
                    long avail = Json.lng(e, "available_ms", 0);
                    long media = Json.lng(e, "media_ms", 0);
                    if (avail > now || media > cap) continue; // visibility filter same as public protocol
                    String eid = Json.str(e, "id", "");
                    String text = Json.str(e, "text", "");
                    String state = Json.str(e, "state", "observed");
                    double conf = Json.dbl(e, "confidence", 1.0);
                    Object expObj = e.get("expires_at");
                    long expires = expObj instanceof Number n ? n.longValue() : 0L;
                    List<String> entIds = new ArrayList<>();
                    for (Object x : Json.list(e, "entity_ids")) entIds.add(String.valueOf(x));
                    String personId = "", person = "";
                    for (String id : entIds) {
                        if (id.startsWith("person:")) {
                            personId = id;
                            person = id.substring("person:".length()).replaceFirst("_\\d+$", "");
                            break;
                        }
                    }
                    MemoryRecord.Layer layer = MemoryRecord.Layer.EPISODIC;
                    MemoryRecord.Provenance prov = MemoryRecord.Provenance.OBSERVED;
                    String outcome = "";
                    if (text.startsWith("【予想】")) { layer = MemoryRecord.Layer.PREDICTION; outcome = "OPEN"; prov = MemoryRecord.Provenance.AI_INFERRED; }
                    else if (state.equals("inferred")) prov = MemoryRecord.Provenance.AI_INFERRED;
                    else if (state.equals("uncertain")) prov = MemoryRecord.Provenance.AI_INFERRED;
                    int confInt = (int) Math.round(Math.max(0, Math.min(1, conf)) * 100);
                    RememberRequest req = RememberRequest.of(layer, text, prov).importance(60).confidence(confInt)
                            .allowMerge(false).sourceRef(eid);
                    req.work = "w";
                    req.person = person; req.personId = personId;
                    req.validFrom = avail; req.eventAt = avail; req.createdAt = avail;
                    if (expires > 0) req.validTo = expires;
                    if (!outcome.isEmpty()) req.outcome = outcome;
                    for (String id : entIds) req.tag("eid:" + id);
                    RememberResult rr = engine.remember(req, avail);
                    idByEvent.put(eid, rr.id);
                    eventById.put(rr.id, eid);
                    if (state.equals("retracted")) engine.retract(rr.id, now);
                }
                RecallResult res = engine.recall(RecallQuery.of(question, now).limit(10));
                boolean abstained = res.abstained || res.hits.isEmpty();
                List<String> ids = new ArrayList<>();
                for (RecallHit h : res.hits) {
                    String orig = eventById.get(h.record.id);
                    if (orig != null) ids.add(orig);
                }
                String answer = null;
                if (!abstained && !res.hits.isEmpty()) {
                    String t = res.hits.get(0).record.text;
                    answer = t.length() > 120 ? t.substring(0, 120) : t;
                }
                Map<String, Object> pr = new LinkedHashMap<>();
                pr.put("qid", qid); pr.put("answer", answer); pr.put("ids", ids);
                pr.put("abstained", abstained); pr.put("reason", res.abstainReason);
                pr.put("grounding_reason", res.groundingReason);
                pr.put("top_score", RecallHit.round(res.bestScore(), 4));
                predictions.add(pr);
                engine.close();
            }
        }
        BenchUtil.write(out, Json.stringify(Json.obj("variant", variant, "predictions", predictions)));
        System.out.println("wrote " + out + " predictions=" + predictions.size());
    }
}
