package dev.engawa.world;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Runs the Java core on data/parity_case.json and writes a parity JSON (compared with Python). */
public final class ParityCheck {
    public static void main(String[] args) throws Exception {
        Path in = Path.of(args[0]);
        Path out = Path.of(args[1]);
        Map<String, Object> root = Json.parseObject(Files.readString(in, StandardCharsets.UTF_8));
        String variant = Json.str(root, "variant", "full");
        WorldModel wm = new WorldModel(variant);
        List<Ev> evs = new ArrayList<>();
        for (Object o : Json.list(root, "events")) evs.add(Ev.fromMap(Json.map(o)));
        wm.ingestAll(evs);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("variant", variant);

        List<Map<String, Object>> beliefs = new ArrayList<>();
        for (Object o : Json.list(root, "belief_probes")) {
            Map<String, Object> p = Json.map(o);
            String var = Json.str(p, "variable", ""); long now = Json.lng(p, "now_ms", 0);
            BeliefEngine.Result r = wm.beliefs.current(var, now, WorldModel.INF);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("variable", var); row.put("now_ms", now); row.put("value", r.value); row.put("status", r.status);
            row.put("confidence", r.confidence); row.put("duplicate_count", r.duplicateIds.size());
            row.put("map_value", r.mapValue);
            LinkedHashMap<String, Double> post = new LinkedHashMap<>();
            List<String> keys = new ArrayList<>(r.posterior.keySet()); Collections.sort(keys);
            for (String k : keys) post.put(k, r.posterior.get(k));
            row.put("posterior", post);
            beliefs.add(row);
        }
        res.put("belief_probes", beliefs);

        List<Map<String, Object>> causalRows = new ArrayList<>();
        for (Map<String, Object> e : wm.causal.toMaps(Json.lng(root, "causal_now_ms", 300000), WorldModel.INF, wm.beliefs.retractedIdsAt(Json.lng(root, "causal_now_ms", 300000)))) {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("cause", e.get("cause_label")); row.put("effect", e.get("effect_label")); row.put("status", e.get("status"));
            row.put("posterior", e.get("posterior")); row.put("asserted", e.get("asserted"));
            row.put("confounded", !((List<?>) e.get("confounded_by")).isEmpty());
            row.put("necessary", e.get("necessary")); row.put("sufficient", e.get("sufficient"));
            causalRows.add(row);
        }
        causalRows.sort((a, b) -> {
            int c = String.valueOf(a.get("cause")).compareTo(String.valueOf(b.get("cause")));
            return c != 0 ? c : String.valueOf(a.get("effect")).compareTo(String.valueOf(b.get("effect")));
        });
        res.put("causal_edges", causalRows);

        List<Map<String, Object>> forecasts = new ArrayList<>();
        for (Object o : Json.list(root, "forecast_probes")) {
            Map<String, Object> p = Json.map(o);
            String pid = Json.str(p, "pid", ""); long now = Json.lng(p, "now_ms", 0);
            PredictionEngine.Forecast f = wm.prediction.forecast(pid, now, WorldModel.INF);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("pid", pid); row.put("now_ms", now); row.put("prob", f.probability); row.put("raw_prob", f.rawProbability);
            row.put("resolved", f.resolved); row.put("revision_count", f.revisionCount); row.put("independent_n", f.independentIds.size());
            forecasts.add(row);
        }
        res.put("forecasts", forecasts);

        List<Map<String, Object>> preds = new ArrayList<>();
        for (Object o : Json.list(root, "prediction_probes")) {
            Map<String, Object> p = Json.map(o);
            String who = Json.str(p, "predictor", ""); long now = Json.lng(p, "now_ms", 0); String which = Json.str(p, "which", "latest");
            PredictionEngine.Pred r = which.equals("initial") ? wm.prediction.initialPrediction(who, now, WorldModel.INF) : wm.prediction.latestPrediction(who, now, WorldModel.INF);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("predictor", who); row.put("now_ms", now); row.put("which", which);
            row.put("prediction_id", r == null ? null : r.predictionId); row.put("proposition", r == null ? null : r.proposition);
            row.put("status", r == null ? null : r.status); row.put("actual", r == null ? null : r.actual);
            row.put("brier", r == null ? null : r.brier); row.put("probability", r == null ? null : r.probability);
            preds.add(row);
        }
        res.put("predictions", preds);

        Map<String, Object> fs = new LinkedHashMap<>();
        List<String> open300 = new ArrayList<>();
        for (ForesightEngine.Question q : wm.foresight.openQuestions(Json.lng(root, "foresight_open_now_ms", 300000), "hint")) open300.add(q.text);
        Collections.sort(open300);
        fs.put("open_hint_texts", open300);
        Map<String, Object> resolved = wm.foresight.resolved(Json.str(root, "foresight_resolve_label", ""), Json.lng(root, "foresight_resolve_now_ms", 700000));
        fs.put("resolved_text", resolved == null ? null : resolved.get("resolution"));
        res.put("foresight", fs);

        List<String> delib = new ArrayList<>();
        for (Map<String, Object> c : wm.deliberation(Json.lng(root, "deliberation_now_ms", 400000), WorldModel.INF)) {
            String tk = String.valueOf(c.get("target_key"));
            if (tk.startsWith("cannot_judge_causal|")) tk = "cannot_judge_causal|*";
            delib.add(c.get("type") + " :: " + tk);
        }
        Collections.sort(delib);
        res.put("deliberation_targets", delib);

        Map<String, Object> retr = new LinkedHashMap<>();
        List<String> qEnt = new ArrayList<>();
        for (Object o : Json.list(root, "retrieval_entities")) qEnt.add(String.valueOf(o));
        List<ForesightEngine.Hit> hits = wm.foresight.retrievePayoff(Json.str(root, "retrieval_query", ""), Json.lng(root, "retrieval_now_ms", 700000), 10, qEnt, null, true);
        retr.put("top1", hits.isEmpty() ? null : hits.get(0).eventId);
        String gold = Json.str(root, "retrieval_gold", "");
        boolean inTop = false; for (ForesightEngine.Hit h : hits) if (h.eventId.equals(gold)) inTop = true;
        retr.put("gold_in_top10", inTop);
        res.put("retrieval", retr);

        Map<String, Object> mem = new LinkedHashMap<>();
        mem.put("error_count_400000", wm.prediction.recentErrors(400000, 50).size());
        mem.put("contradictions_total", wm.beliefs.contradictions.size());
        mem.put("revisions_total", wm.beliefs.revisions.size());
        mem.put("event_count", wm.events.size());
        mem.put("graph_nodes", wm.graph.nodes.size());
        res.put("summary", mem);

        Files.writeString(out, Json.stringify(res) + "\n", StandardCharsets.UTF_8);
        System.out.println("parity output written: " + out);
    }
}
