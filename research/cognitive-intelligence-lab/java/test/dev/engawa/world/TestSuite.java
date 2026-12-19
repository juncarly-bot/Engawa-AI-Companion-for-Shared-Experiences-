package dev.engawa.world;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Dependency-free unit tests for the Java core (run: java dev.engawa.world.TestSuite). */
public final class TestSuite {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }
    static void checkClose(String name, double a, double b, double tol) { check(name + " (" + a + " vs " + b + ")", Math.abs(a - b) <= tol); }

    static Ev ev(String id, String type, long t, Object... kv) {
        Ev e = new Ev();
        e.eventId = id; e.eventType = type; e.mediaMs = t; e.availableMs = t; e.confidence = 0.9; e.source = "sensor:cam"; e.text = type + ":" + id;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String k = String.valueOf(kv[i]); Object v = kv[i + 1];
            switch (k) {
                case "available" -> e.availableMs = ((Number) v).longValue();
                case "source" -> e.source = String.valueOf(v);
                case "source_type" -> e.sourceType = String.valueOf(v);
                case "confidence" -> e.confidence = ((Number) v).doubleValue();
                case "state" -> e.state = String.valueOf(v);
                case "supersedes" -> e.supersedesEventId = String.valueOf(v);
                case "retracts" -> e.retractsEventId = String.valueOf(v);
                case "expires" -> e.expiresAt = ((Number) v).longValue();
                case "derived" -> { if (v instanceof List<?> l) for (Object o : l) e.derivedFrom.add(String.valueOf(o)); }
                case "entities" -> { if (v instanceof List<?> l) for (Object o : l) e.entityIds.add(String.valueOf(o)); }
                default -> e.attrs.put(k, v);
            }
        }
        return e;
    }

    static void testEpisodesAndAvailability() {
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("a1", "location", 0, "person", "A", "place", "P1"));
        wm.ingest(ev("a2", "location", 100, "person", "A", "place", "P2"));
        wm.ingest(ev("b1", "location", 0, "person", "B", "place", "P2"));
        wm.ingest(ev("b2", "location", 100, "available", 300, "person", "B", "place", "P3"));
        check("location A current", "P2".equals(wm.currentBelief("location:A", 150, WorldModel.INF).value));
        check("location A initial", "P1".equals(wm.beliefs.initial("location:A", 150, WorldModel.INF).value));
        check("delayed observation before availability", "P2".equals(wm.currentBelief("location:B", 150, WorldModel.INF).value));
        check("delayed observation after availability", "P3".equals(wm.currentBelief("location:B", 350, WorldModel.INF).value));
        check("delayed observation capped", "P2".equals(wm.currentBelief("location:B", 350, 50).value));
        check("ruling out unknown gives undefined", wm.currentBelief("location:Z", 350, WorldModel.INF).value == null);
    }

    static void testEpistemicStatuses() {
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("c1", "confirmation", 10, "topic", "T1", "value", "V1", "source", "doc:a", "confidence", 0.93));
        wm.ingest(ev("c2", "statement", 11, "topic", "T1", "value", "V1", "source", "doc:b", "confidence", 0.92));
        BeliefEngine.Result r1 = wm.currentBelief("topic:T1", 20, WorldModel.INF);
        check("two independent roots -> confirmed_fact", "V1".equals(r1.value) && r1.status.equals(BeliefEngine.CONFIRMED_FACT));
        wm.ingest(ev("o1", "confirmation", 10, "topic", "T2", "value", "V2", "source", "doc:a", "confidence", 0.92));
        check("single direct observation -> observed", wm.currentBelief("topic:T2", 20, WorldModel.INF).status.equals(BeliefEngine.OBSERVED));
        wm.ingest(ev("i0", "confirmation", 5, "topic", "TX", "value", "X", "source", "doc:x", "confidence", 0.9));
        wm.ingest(ev("i1", "statement", 10, "state", "inferred", "derived", List.of("i0"), "source", "inference:analyst", "topic", "T3", "value", "V3", "confidence", 0.9));
        check("derived-only evidence -> inferred", wm.currentBelief("topic:T3", 20, WorldModel.INF).status.equals(BeliefEngine.INFERRED));
        wm.ingest(ev("r1", "statement", 10, "state", "retracted", "topic", "T4", "value", "bad"));
        check("retracted input is not evidence -> unresolved", wm.currentBelief("topic:T4", 20, WorldModel.INF).value == null);
    }

    static void testLineageDedup() {
        List<Ev> evs = new ArrayList<>();
        evs.add(ev("ok", "confirmation", 140, "topic", "TD", "value", "V", "source", "doc:ok", "confidence", 0.93));
        evs.add(ev("wrong", "statement", 150, "topic", "TD", "value", "W", "source", "sensor:glitch", "confidence", 0.96));
        for (int i = 1; i <= 4; i++) evs.add(ev("echo" + i, "claim", 150 + i * 2, "topic", "TD", "value", "W", "source", "doc:echo" + i, "derived", List.of("wrong"), "confidence", 0.92));
        evs.add(ev("corr1", "statement", 166, "topic", "TD", "value", "V", "source", "doc:v1", "confidence", 0.93));
        evs.add(ev("corr2", "statement", 174, "topic", "TD", "value", "V", "source", "doc:v2", "confidence", 0.93));
        WorldModel dedup = new WorldModel("evidence_graph"), nodedup = new WorldModel("bayes_decay");
        // only add up to 158 for the inflation probe
        WorldModel d158 = new WorldModel("evidence_graph"), n158 = new WorldModel("bayes_decay");
        for (Ev e : evs) {
            if (e.mediaMs <= 158) { d158.ingest(e); n158.ingest(e); }
        }
        double dPost = d158.currentBelief("topic:TD", 159, WorldModel.INF).posterior.getOrDefault("W", 0.0);
        double nPost = n158.currentBelief("topic:TD", 159, WorldModel.INF).posterior.getOrDefault("W", 0.0);
        check("duplicate echoes inflate posterior without lineage dedup", nPost > dPost + 0.10);
        for (Ev e : evs) { dedup.ingest(e); nodedup.ingest(e); }
        check("lineage dedup recovers truth", "V".equals(dedup.currentBelief("topic:TD", 180, WorldModel.INF).value));
        check("no dedup stays misled by echoes", "W".equals(nodedup.currentBelief("topic:TD", 180, WorldModel.INF).value));
        check("duplicate ids reported", dedup.currentBelief("topic:TD", 159, WorldModel.INF).duplicateIds.size() >= 1);
    }

    static void testRetractionTimeAwareness() {
        WorldModel full = new WorldModel("full"), eg = new WorldModel("evidence_graph");
        for (WorldModel wm : new WorldModel[]{full, eg}) {
            wm.ingest(ev("ok", "confirmation", 140, "topic", "TR", "value", "V", "source", "doc:ok", "confidence", 0.92));
            wm.ingest(ev("bad", "statement", 150, "topic", "TR", "value", "W", "source", "sensor:noisy", "confidence", 0.96));
            wm.ingest(ev("rt", "retraction", 210, "retracts", "bad", "source", "system:audit", "confidence", 0.95));
        }
        check("wrong belief asserted before retraction", "W".equals(full.currentBelief("topic:TR", 180, WorldModel.INF).value));
        check("retraction recovers truth", "V".equals(full.currentBelief("topic:TR", 230, WorldModel.INF).value));
        check("time-aware retraction: earlier query not affected", "W".equals(full.currentBelief("topic:TR", 180, WorldModel.INF).value));
        check("retraction-aware variant logs contradiction", full.beliefs.contradictions.size() >= 1);
        check("without retraction handling stays wrong", "W".equals(eg.currentBelief("topic:TR", 230, WorldModel.INF).value));
    }

    static void testMultiHypothesisTie() {
        for (String v : new String[]{"full", "bayes"}) {
            WorldModel wm = new WorldModel(v);
            wm.ingest(ev("a", "confirmation", 10, "topic", "TT", "value", "A", "source", "doc:a", "confidence", 0.92));
            wm.ingest(ev("b", "statement", 11, "topic", "TT", "value", "B", "source", "doc:b", "confidence", 0.92));
            BeliefEngine.Result r = wm.currentBelief("topic:TT", 20, WorldModel.INF);
            if (v.equals("full")) check("multi-hypothesis holds tie as unresolved", r.value == null && r.status.equals(BeliefEngine.UNRESOLVED));
            else check("single-hypothesis baseline asserts MAP on tie", r.value != null);
        }
    }

    static void testCausalGuardDecoyAndRefutation() {
        for (String v : new String[]{"full", "full_without_causal_guard"}) {
            WorldModel wm = new WorldModel(v);
            wm.ingest(ev("nC4", "action", 100000, "person", "A"));
            wm.ingest(ev("nE4a", "action", 150000, "person", "B"));
            wm.ingest(ev("nE4b", "action", 190000, "person", "C"));
            wm.ingest(ev("nP", "action", 120000, "person", "D"));
            wm.ingest(ev("nE5", "action", 180000, "person", "D"));
            for (String[] pair : new String[][]{{"nC4", "nE4a"}, {"nC4", "nE4b"}, {"nE4a", "nE4b"}}) {
                String c = pair[0], e = pair[1];
                wm.ingest(ev("m" + c + e, "causal_claim", 200000, "source", "doc:science", "cause_event_id", c, "effect_event_id", e, "cause", "L" + c, "effect", "L" + e, "claim_type", "mechanism", "polarity", "support"));
                wm.ingest(ev("c" + c + e, "causal_claim", 205000, "source", "rumor:gossip", "cause_event_id", c, "effect_event_id", e, "cause", "L" + c, "effect", "L" + e, "claim_type", "cause", "polarity", "support"));
                wm.ingest(ev("o" + c + e, "causal_evidence", 210000, "source", "sensor:log", "cause_event_id", c, "effect_event_id", e, "cause", "L" + c, "effect", "L" + e, "kind", "cooccurrence", "cause_present", true, "effect_present", true));
            }
            List<CausalEngine.EvalEdge> edges = wm.causal.evaluate(300000, WorldModel.INF, wm.beliefs.retractedIdsAt(300000));
            CausalEngine.EvalEdge conf = null;
            for (CausalEngine.EvalEdge e : edges) if (e.causeLabel.equals("LnE4a") && e.effectLabel.equals("LnE4b")) conf = e;
            if (v.equals("full")) check("common-cause guard holds confounded direct edge", conf != null && !conf.status.equals("supported") && !conf.confoundedBy.isEmpty());
            else check("without causal guard confounded edge is asserted", conf != null && conf.status.equals("supported"));
            boolean decoy = false;
            for (CausalEngine.EvalEdge e : edges) if (e.causeLabel.equals("LnP") && e.effectLabel.equals("LnE5")) decoy = true;
            check("temporal precedence does not create causal edge", !decoy);
            for (CausalEngine.EvalEdge e : edges) if (e.status.equals(BeliefEngine.CONFIRMED_FACT)) check("causal edge never confirmed_fact", false);
        }
        // refutation
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("nc", "action", 100)); wm.ingest(ev("ne", "action", 170));
        wm.ingest(ev("m", "causal_claim", 175, "source", "doc:science", "cause_event_id", "nc", "effect_event_id", "ne", "cause", "C", "effect", "E", "claim_type", "mechanism", "polarity", "support"));
        wm.ingest(ev("k1", "causal_evidence", 180, "cause_event_id", "nc", "effect_event_id", "ne", "cause", "C", "effect", "E", "kind", "cause_without_effect", "blocking", false));
        wm.ingest(ev("k2", "causal_evidence", 182, "cause_event_id", "nc", "effect_event_id", "ne", "cause", "C", "effect", "E", "kind", "cause_without_effect", "blocking", false));
        CausalEngine.EvalEdge rf = wm.causal.evaluate(300, WorldModel.INF, wm.beliefs.retractedIdsAt(300)).get(0);
        check("unblocked counterexamples refute causal edge", rf.status.equals("refuted") && rf.posterior < 0.2);
    }

    static void testForecastDedupDecayAndLedger() {
        WorldModel dedup = new WorldModel("full"), nodedup = new WorldModel("bayes_decay");
        for (WorldModel wm : new WorldModel[]{dedup, nodedup}) {
            wm.ingest(ev("c1", "prediction_evidence", 100, "source", "doc:oracle", "confidence", 0.87, "proposition", "P", "proposition_id", "p1", "direction", "support", "strength", 1.0, "base_rate", 0.5, "target_ms", 1000));
            wm.ingest(ev("c2", "prediction_evidence", 120, "source", "sensor:trend", "confidence", 0.84, "proposition", "P", "proposition_id", "p1", "direction", "support", "strength", 0.8, "base_rate", 0.5, "target_ms", 1000));
            wm.ingest(ev("rootmis", "prediction_evidence", 130, "source", "rumor:leak", "confidence", 0.85, "proposition", "P", "proposition_id", "p1", "direction", "oppose", "strength", 1.0, "base_rate", 0.5, "target_ms", 1000));
            for (int i = 1; i <= 3; i++) wm.ingest(ev("echo" + i, "prediction_evidence", 130 + i, "source", "doc:echo" + i, "confidence", 0.88, "derived", List.of("rootmis"), "proposition", "P", "proposition_id", "p1", "direction", "oppose", "strength", 1.0, "base_rate", 0.5, "target_ms", 1000));
            wm.ingest(ev("out", "payoff", 1000, "kind", "prediction_outcome", "proposition", "P", "proposition_id", "p1", "occurs", true));
        }
        PredictionEngine.Forecast f1 = dedup.prediction.forecast("p1", 500, WorldModel.INF), f0 = nodedup.prediction.forecast("p1", 500, WorldModel.INF);
        check("forecast dedup ignores derived misleading echoes", f1.probability > 0.6);
        check("forecast without dedup is dragged down by echoes", f0.probability < f1.probability - 0.15);
        check("forecast revision logged", f1.revisionCount >= 2);
        check("forecast unresolved before outcome & resolved after", !dedup.prediction.forecast("p1", 500, WorldModel.INF).resolved && dedup.prediction.forecast("p1", 1100, WorldModel.INF).resolved);
        // ledger revision + miss
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("pred1", "prediction", 100, "source", "witness:A", "person", "A", "proposition", "X happens", "probability", 0.72));
        wm.ingest(ev("pred2", "prediction_revision", 150, "source", "witness:A", "person", "A", "proposition", "Y happens", "probability", 0.65, "supersedes", "pred1"));
        wm.ingest(ev("badpred", "prediction", 110, "source", "witness:B", "person", "B", "proposition", "Z happens", "probability", 0.8, "proposition_id", "pb0"));
        wm.ingest(ev("outbad", "payoff", 300, "kind", "prediction_outcome", "proposition", "Z happens", "proposition_id", "pb0", "occurs", false));
        check("prediction initial kept after revision", "X happens".equals(wm.prediction.initialPrediction("A", 400, WorldModel.INF).proposition));
        check("prediction latest uses revision", "Y happens".equals(wm.prediction.latestPrediction("A", 400, WorldModel.INF).proposition));
        check("prediction outcome resolution miss recorded", "miss".equals(wm.prediction.predictions.get("badpred").status) && wm.prediction.recentErrors(400, 10).size() == 1);
        // explicit prediction_id resolution via target id
    }

    static void testForesightAndSpoilerGuard() {
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("hint", "foreshadow_hint", 70, "source", "witness:narrator", "hint", "時計台の物音", "text", "【伏線】時計台の物音という奇妙な気配。", "entities", List.of("place:時計台")));
        wm.ingest(ev("noise1", "observation", 80, "source", "sensor:ambient", "text", "古い扉が風で揺れていた"));
        wm.ingest(ev("pay", "payoff", 500, "source", "witness:narrator", "hint", "時計台の物音", "outcome", "風で古い鐘が鳴っていた", "text", "【回収】時計台の物音の正体は風で古い鐘が鳴っていた。", "entities", List.of("place:時計台", "object:古い扉")));
        check("open hint before payoff", wm.foresight.openQuestions(200, "hint").size() == 1);
        check("resolved hint at 300 still open (time-aware)", wm.foresight.openQuestions(300, "hint").size() == 1);
        check("hint resolved after payoff", wm.foresight.openQuestions(700, "hint").isEmpty() && wm.foresight.resolved("時計台の物音", 700) != null);
        check("no resolution visible before payoff", wm.foresight.resolved("時計台の物音", 200) == null);
        List<ForesightEngine.Hit> hits = wm.foresight.retrievePayoff("古い扉が風で揺れていた", 200, 10, List.of("place:時計台", "object:古い扉"), null, true);
        boolean future = false; for (ForesightEngine.Hit h : hits) if (h.eventId.equals("pay")) future = true;
        check("retrieval at prefix time never returns future payoff", !future);
        List<ForesightEngine.Hit> hits700 = wm.foresight.retrievePayoff("古い扉が風で揺れていた", 700, 10, List.of("place:時計台", "object:古い扉"), null, true);
        boolean inTop = false; for (ForesightEngine.Hit h : hits700) if (h.eventId.equals("hint")) inTop = true;
        check("entity-aware retrieval finds hint in top10", inTop);
    }

    static void testDeliberationChannels() {
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("sa_claim", "statement", 220, "source", "witness:A", "confidence", 0.85, "speaker", "A", "person", "A", "topic", "門の状態", "value", "施錠中"));
        wm.ingest(ev("sa_action", "action", 320, "source", "sensor:cam_a", "confidence", 0.9, "speaker", "A", "person", "A", "topic", "門の状態", "value", "開放中"));
        wm.ingest(ev("cc_claim", "statement", 240, "source", "witness:C", "confidence", 0.8, "speaker", "C", "person", "C", "topic", "会合の可否", "value", "中止"));
        wm.ingest(ev("cc_obs", "observation", 300, "source", "sensor:cam_hall", "confidence", 0.9, "topic", "会合の可否", "value", "開催"));
        wm.ingest(ev("tie1", "confirmation", 200, "topic", "橋の点検", "value", "異常なし", "source", "doc:a", "confidence", 0.92));
        wm.ingest(ev("tie2", "statement", 210, "topic", "橋の点検", "value", "損傷あり", "source", "doc:b", "confidence", 0.92));
        wm.ingest(ev("pb", "prediction", 190, "source", "witness:B", "person", "B", "proposition", "晴れる", "proposition_id", "pb", "probability", 0.85));
        wm.ingest(ev("pbout", "payoff", 360, "kind", "prediction_outcome", "proposition", "晴れる", "proposition_id", "pb", "occurs", false, "resolves_prediction", "pb"));
        List<Map<String, Object>> cands = wm.deliberation(400, WorldModel.INF);
        boolean sa = false, cc = false, cj = false, pe = false, channels = true;
        for (Map<String, Object> c : cands) {
            String t = String.valueOf(c.get("type")), tk = String.valueOf(c.get("target_key"));
            if (t.equals("statement_action_contradiction") && tk.startsWith("stmt_action|A|門の状態")) sa = true;
            if (t.equals("possible_concealment") && tk.startsWith("conceal|C|会合の可否")) cc = true;
            if (t.equals("cannot_judge_yet") && tk.equals("cannot_judge|topic:橋の点検")) cj = true;
            if (t.equals("earlier_prediction_wrong") && tk.equals("prediction_error|pb")) pe = true;
            if (c.get("conversation") == null || c.get("nonverbal") == null || c.get("memory") == null) channels = false;
            if (!Boolean.TRUE.equals(c.get("spoiler_safe"))) channels = false;
        }
        check("deliberation statement-action contradiction", sa);
        check("deliberation possible concealment", cc);
        check("deliberation cannot judge tie", cj);
        check("deliberation earlier prediction wrong", pe);
        check("deliberation emits conversation + nonverbal + memory channels and is spoiler safe", channels && !cands.isEmpty());
    }

    public static void main(String[] args) {
        testEpisodesAndAvailability();
        testEpistemicStatuses();
        testLineageDedup();
        testRetractionTimeAwareness();
        testMultiHypothesisTie();
        testCausalGuardDecoyAndRefutation();
        testForecastDedupDecayAndLedger();
        testForesightAndSpoilerGuard();
        testDeliberationChannels();
        System.out.println("JAVA_TEST_SUMMARY passed=" + passed + " failed=" + failed);
        if (failed > 0) System.exit(1);
    }
}
