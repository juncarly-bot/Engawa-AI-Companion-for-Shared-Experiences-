package dev.engawa.cognitive.truth;

import dev.engawa.world.Ev;
import dev.engawa.world.WorldModel;

import java.util.ArrayList;
import java.util.List;

/** Dependency-free tests for the truth maintenance, event calculus, prediction ledger and adapter. */
public final class TruthMaintenanceTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void checkClose(String name, double a, double b, double tol) {
        check(name + " (" + a + " vs " + b + ")", Math.abs(a - b) <= tol);
    }

    static Ev ev(String id, String type, long t, Object... kv) {
        Ev e = new Ev();
        e.eventId = id; e.eventType = type; e.mediaMs = t; e.availableMs = t; e.confidence = 0.9;
        e.source = "sensor:cam"; e.text = type + ":" + id;
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String k = String.valueOf(kv[i]); Object v = kv[i + 1];
            switch (k) {
                case "available" -> e.availableMs = ((Number) v).longValue();
                case "source" -> e.source = String.valueOf(v);
                case "confidence" -> e.confidence = ((Number) v).doubleValue();
                case "state" -> e.state = String.valueOf(v);
                case "retracts" -> e.retractsEventId = String.valueOf(v);
                default -> e.attrs.put(k, v);
            }
        }
        return e;
    }

    static void testJustificationChain() {
        TruthMaintenanceEngine e = new TruthMaintenanceEngine();
        e.observe("A", "A", 0.90, "evA", 1);
        e.addJustification("j1", List.of("A"), "B", 0.95, "r1", 2);
        e.addJustification("j2", List.of("B"), "C", 0.95, "r2", 3);
        e.addJustification("j3", List.of("C"), "D", 0.95, "r3", 4);
        check("chain_derived_in", e.isIn("B") && e.isIn("C") && e.isIn("D"));
        check("chain_provenance_derived", TruthMaintenanceEngine.DERIVED.equals(e.provenanceOf("B"))
                && TruthMaintenanceEngine.DERIVED.equals(e.provenanceOf("C"))
                && TruthMaintenanceEngine.DERIVED.equals(e.provenanceOf("D")));
        checkClose("chain_confidence_product", e.confidenceOf("D"), 0.90 * 0.95 * 0.95 * 0.95, 1e-9);
        int vBefore = e.versionCount();
        e.retractEvidence("A", 10);
        check("retract_direct_node_out", TruthMaintenanceEngine.OUT.equals(e.stateOf("A")));
        check("retract_invalidates_descendants", TruthMaintenanceEngine.OUT.equals(e.stateOf("B"))
                && TruthMaintenanceEngine.OUT.equals(e.stateOf("C")) && TruthMaintenanceEngine.OUT.equals(e.stateOf("D")));
        check("retract_not_in", !e.isIn("B") && !e.isIn("C") && !e.isIn("D"));
        check("retract_version_history", e.versionCount() > vBefore && e.nodeHistory("D").size() >= 2
                && "observe:A".equals(e.nodeHistory("A").get(0).get("cause")));
        double dConfAfter = e.confidenceOf("D");
        checkClose("retract_confidence_zero", dConfAfter, 0.0, 1e-12);

        // Justification removal (not evidence retraction) also propagates recursively.
        TruthMaintenanceEngine e2 = new TruthMaintenanceEngine();
        e2.observe("A", "A", 0.9, "evA", 1);
        e2.addJustification("j1", List.of("A"), "B", 0.9, 2);
        e2.addJustification("j2", List.of("B"), "C", 0.9, 3);
        e2.removeJustification("j1", 4);
        check("remove_justification_propagates", e2.isIn("A")
                && TruthMaintenanceEngine.OUT.equals(e2.stateOf("B")) && TruthMaintenanceEngine.OUT.equals(e2.stateOf("C")));
        check("remove_justification_marked_inactive", !e2.justification("j1").active);
    }

    static void testAlternatives() {
        TruthMaintenanceEngine e = new TruthMaintenanceEngine();
        e.observe("A1", "A1", 0.90, "evA1", 1);
        e.observe("A2", "A2", 0.85, "evA2", 2);
        e.addJustification("j1", List.of("A1"), "H", 0.90, "support1", 3);
        e.addJustification("j2", List.of("A2"), "H", 0.90, "support2", 4);
        double both = e.confidenceOf("H");
        e.retractEvidence("A1", 5);
        check("alternative_support_survives", e.isIn("H"));
        checkClose("alternative_confidence_drops", e.confidenceOf("H"), 0.85 * 0.90, 1e-9);
        check("alternative_confidence_below_combined", both > e.confidenceOf("H") + 0.05);
        e.retractEvidence("A2", 6);
        check("alternative_exhausted_out", TruthMaintenanceEngine.OUT.equals(e.stateOf("H")));

        TruthMaintenanceEngine g = new TruthMaintenanceEngine();
        g.assume("H1", "culprit=butler", 0.60, "culprit", 1);
        g.assume("H2", "culprit=gardener", 0.70, "culprit", 2);
        check("hypothesis_group_both_in", g.isIn("H1") && g.isIn("H2") && g.alternatives("culprit").size() == 2);
        g.retractEvidence("H2", 3);
        check("hypothesis_alternative_retained", g.isIn("H1") && TruthMaintenanceEngine.OUT.equals(g.stateOf("H2")));

        // Ablation: no alternative retention (newest support / hypothesis replaces previous).
        TruthMaintenanceEngine a = new TruthMaintenanceEngine();
        a.retainAlternatives = false;
        a.observe("A1", "A1", 0.9, "e1", 1);
        a.observe("A2", "A2", 0.9, "e2", 2);
        a.addJustification("j1", List.of("A1"), "H", 0.9, 3);
        a.addJustification("j2", List.of("A2"), "H", 0.9, 4);
        a.retractEvidence("A2", 5);
        check("no_alt_ablation_loses_older_support", TruthMaintenanceEngine.OUT.equals(a.stateOf("H")));
        a.assume("G1", "g1", 0.6, "grp", 6);
        a.assume("G2", "g2", 0.7, "grp", 7);
        check("no_alt_ablation_replaces_hypothesis", !a.isIn("G1") && a.isIn("G2"));
    }

    static void testContradictions() {
        TruthMaintenanceEngine e = new TruthMaintenanceEngine();
        e.observe("P", "lights_on", 0.85, "evP", 1);
        e.observe("S", "switch_ok", 0.80, "evS", 2);
        e.observe("Q", "power_cut", 0.80, "evQ", 3);
        double base = e.confidenceOf("P");
        e.addJustification("jsup", List.of("S"), "P", 0.80, "corroborate", 4);
        double boosted = e.confidenceOf("P");
        check("extra_support_raises_confidence", boosted > base + 0.01);
        e.addOutJustification("jout", List.of("Q"), "P", 0.90, "power_cut_denies_lights", 5);
        check("node_conflict_state", TruthMaintenanceEngine.CONTRADICTED.equals(e.stateOf("P")));
        check("node_conflict_open_record", e.hasOpenContradiction("P"));
        TruthMaintenanceEngine.Contradiction open = e.openContradictions().get(0);
        check("node_conflict_type", TruthMaintenanceEngine.CONFLICT_NODE.equals(open.type) && "open".equals(open.status));
        double conflicted = e.confidenceOf("P");
        check("contradiction_lowers_confidence", conflicted < boosted);
        e.retractEvidence("Q", 6);
        check("contradiction_resolution_restores_in", e.isIn("P") && !e.hasOpenContradiction("P"));
        checkClose("contradiction_resolution_restores_confidence", e.confidenceOf("P"), boosted, 1e-9);
        boolean resolvedRecord = false;
        for (TruthMaintenanceEngine.Contradiction c : e.contradictions()) {
            if ("resolved".equals(c.status) && "opposing_support_removed".equals(c.resolution)) resolvedRecord = true;
        }
        check("contradiction_record_resolved", resolvedRecord);

        TruthMaintenanceEngine x = new TruthMaintenanceEngine();
        x.observe("A", "alibi_maria", 0.85, "eA", 1);
        x.assume("B2", "alibi_maria_false", 0.78, 3);
        x.declareExclusive("A", "B2", 4);
        check("exclusive_pair_open", x.isIn("A") && x.isIn("B2") && x.hasOpenContradiction("A"));
        TruthMaintenanceEngine.Contradiction c0 = x.openContradictions().get(0);
        check("exclusive_pair_type", TruthMaintenanceEngine.CONFLICT_EXCLUSIVE.equals(c0.type));
        x.retractEvidence("B2", 5);
        check("exclusive_pair_resolved", x.isIn("A") && !x.hasOpenContradiction("A")
                && c0.resolution.startsWith("kept:"));
    }

    static void testProvenanceAndCycles() {
        TruthMaintenanceEngine e = new TruthMaintenanceEngine();
        e.observe("A", "A", 0.9, "evA", 1);
        e.addJustification("j", List.of("A"), "B", 0.9, 2);
        double derivedConf = e.confidenceOf("B");
        e.observe("B", "B", 0.99, "forged_direct", 3);
        check("derived_never_promoted_to_observed", TruthMaintenanceEngine.DERIVED.equals(e.provenanceOf("B")));
        check("derived_promotion_blocked_counter", e.promotionBlockedObservations() == 1);
        checkClose("derived_confidence_not_overwritten", e.confidenceOf("B"), derivedConf, 1e-12);

        // Unfounded cycle stays UNKNOWN (no self-justifying IN).
        TruthMaintenanceEngine cyc = new TruthMaintenanceEngine();
        cyc.addJustification("ja", List.of("B"), "A", 0.9, 1);
        cyc.addJustification("jb", List.of("A"), "B", 0.9, 2);
        check("unfounded_cycle_unknown", !cyc.isIn("A") && !cyc.isIn("B")
                && TruthMaintenanceEngine.UNKNOWN.equals(cyc.stateOf("A")));

        // Cycle with base support loses IN when base is retracted.
        TruthMaintenanceEngine cyc2 = new TruthMaintenanceEngine();
        cyc2.observe("A", "A", 0.9, "evA", 1);
        cyc2.addJustification("jb", List.of("A"), "B", 0.9, 2);
        cyc2.addJustification("ja", List.of("B"), "A", 0.9, 3);
        check("cycle_with_base_in", cyc2.isIn("A") && cyc2.isIn("B"));
        cyc2.retractEvidence("A", 4);
        check("cycle_base_retraction_invalidates_all", !cyc2.isIn("A") && !cyc2.isIn("B"));
    }

    static void testEventCalculus() {
        EventCalculusLayer ec = new EventCalculusLayer();
        ec.addEvent("e1", "lights", EventCalculusLayer.INITIATE, 10, 10, 0.95);
        ec.addEvent("e2", "lights", EventCalculusLayer.TERMINATE, 50, 52, 0.92);
        ec.addEvent("e3", "lights", EventCalculusLayer.INITIATE, 80, 82, 0.94);
        check("inertia_between_events", ec.holdsAt("lights", 30, 100));
        check("termination_breaks_inertia", !ec.holdsAt("lights", 60, 100));
        check("re_initiation_holds", ec.holdsAt("lights", 90, 100));
        check("no_inertia_before_initiation", !ec.holdsAt("lights", 5, 100));
        checkClose("confidence_from_decisive_event", ec.confidenceAt("lights", 30, 100), 0.95, 1e-12);

        EventCalculusLayer avail = new EventCalculusLayer();
        avail.addEvent("d1", "alarm", EventCalculusLayer.INITIATE, 5, 40, 0.9);
        check("delayed_event_unknown_before_available", !avail.holdsAt("alarm", 30, 25));
        check("delayed_event_visible_after_available", avail.holdsAt("alarm", 30, 45));

        EventCalculusLayer retro = new EventCalculusLayer();
        retro.addEvent("e1", "f", EventCalculusLayer.INITIATE, 10, 10, 0.95);
        retro.addEvent("e2", "f", EventCalculusLayer.TERMINATE, 40, 40, 0.92);
        check("retro_before_correction_old_belief", retro.holdsAt("f", 30, 50));
        retro.addEvent("e3", "f", EventCalculusLayer.TERMINATE, 25, 200, 0.90);
        check("retro_old_as_known_at_preserved", retro.holdsAt("f", 30, 50));
        check("retro_new_as_known_at_revised", !retro.holdsAt("f", 30, 300));
        check("retro_earlier_event_time_unaffected", retro.holdsAt("f", 20, 300));
        List<EventCalculusLayer.Snapshot> hist = retro.beliefHistory("f", 30);
        check("retro_history_old_then_new", hist.size() == 2 && hist.get(0).holds && !hist.get(1).holds
                && hist.get(1).asKnownAt == 200);

        EventCalculusLayer ret = new EventCalculusLayer();
        ret.addEvent("e1", "g", EventCalculusLayer.INITIATE, 10, 10, 0.95);
        ret.addEvent("e2", "g", EventCalculusLayer.TERMINATE, 40, 40, 0.90);
        check("retraction_before_known_false", !ret.holdsAt("g", 60, 100));
        ret.retractEvent("e2", 180, "corr-1");
        check("retracted_event_old_as_known_still_false", !ret.holdsAt("g", 60, 100));
        check("retracted_event_new_as_known_inertia_true", ret.holdsAt("g", 60, 300));
        List<EventCalculusLayer.Snapshot> rh = ret.beliefHistory("g", 60);
        check("retraction_history_three_phases", rh.size() == 3 && rh.get(0).holds && !rh.get(1).holds && rh.get(2).holds);

        // Same event time: later recorded correction wins.
        EventCalculusLayer tie = new EventCalculusLayer();
        tie.addEvent("t1", "h", EventCalculusLayer.TERMINATE, 30, 100, 0.9);
        tie.addEvent("t2", "h", EventCalculusLayer.INITIATE, 30, 200, 0.9);
        check("same_time_later_recorded_wins", tie.holdsAt("h", 50, 300) && !tie.holdsAt("h", 50, 150));

        // Non-bitemporal ablation ignores asKnownAt.
        EventCalculusLayer nb = new EventCalculusLayer();
        nb.bitemporal = false;
        nb.addEvent("e1", "f", EventCalculusLayer.INITIATE, 10, 10, 0.95);
        nb.addEvent("e2", "f", EventCalculusLayer.TERMINATE, 40, 40, 0.92);
        nb.addEvent("e3", "f", EventCalculusLayer.TERMINATE, 25, 200, 0.90);
        check("no_bitemporal_loses_old_belief", !nb.holdsAt("f", 30, 50));
        check("no_bitemporal_single_history_point", nb.beliefHistory("f", 30).size() == 1);
        check("event_calculus_version_log", retro.versionCount() >= 3 && !retro.versionLog().isEmpty());
    }

    static void testPredictionLedger() {
        PredictionLedger l = new PredictionLedger();
        l.record("p1", 10, 100, "rain_tomorrow", 0.80, 1.0, List.of("cue:clouds"));
        l.reconcile("p1", true, 1.0, 100, "observed", List.of("obs:rain"));
        check("prediction_hit", PredictionLedger.HIT.equals(l.statusOf("p1")));
        checkClose("prediction_brier_hit", l.brierOf("p1"), 0.04, 1e-12);
        l.reconcile("p1", false, 0.0, 200, "evidence_corrected", List.of("corr:sensor"));
        check("prediction_revised_miss", PredictionLedger.MISS.equals(l.statusOf("p1")));
        checkClose("prediction_brier_rescored", l.brierOf("p1"), 0.64, 1e-12);
        check("prediction_original_preserved", l.prediction("p1").probability == 0.80 && l.prediction("p1").madeAt == 10
                && l.prediction("p1").eventTime == 100);
        check("prediction_revision_history_preserved", l.revisionsOf("p1").size() == 2
                && l.revisionsOf("p1").get(0).status.equals("hit") && l.revisionsOf("p1").get(1).status.equals("miss")
                && l.revisionsOf("p1").get(0).probability == 0.80);
        l.record("p2", 11, 110, "snow", 0.30, 0.0, List.of());
        l.reconcile("p2", false, 0.0, 110, "observed", List.of("obs:clear"));
        check("prediction_low_prob_hit", PredictionLedger.HIT.equals(l.statusOf("p2")));
        checkClose("prediction_brier_low_prob", l.brierOf("p2"), 0.09, 1e-12);
        l.record("p3", 12, 120, "wind", 0.55, 0.5, List.of());
        check("prediction_open_state", PredictionLedger.OPEN.equals(l.statusOf("p3")) && Double.isNaN(l.brierOf("p3")));
        check("prediction_aggregates", l.resolvedCount() == 2 && l.openCount() == 1 && l.hitCount() == 1);
        checkClose("prediction_aggregate_brier", l.aggregateBrier(), (0.64 + 0.09) / 2.0, 1e-12);
        checkClose("prediction_hit_rate", l.hitRate(), 0.5, 1e-12);
        l.reconcile("p3", true, 1.0, 130, "observed", List.of("obs:gust"));
        l.reconcile("p3", null, null, 140, "outcome_evidence_retracted", List.of("retract:obs"));
        check("prediction_reopens_on_retraction", PredictionLedger.OPEN.equals(l.statusOf("p3")) && l.revisionsOf("p3").size() == 2);
        PredictionLedger off = new PredictionLedger();
        off.enabled = false;
        check("prediction_ledger_disabled", off.record("x", 1, 2, "x", 0.5, 0, List.of()) == null && off.size() == 0
                && off.reconcile("x", true, 1.0, 3, "", List.of()) == null);
    }

    static void testWorldModelAdapter() {
        WorldModel wm = new WorldModel("full");
        wm.ingest(ev("e1", "location", 0, "person", "Mira", "place", "harbor", "confidence", 0.95));
        wm.ingest(ev("e2", "location", 1000, "person", "Mira", "place", "library", "confidence", 0.95));
        wm.ingest(ev("e3", "statement", 1500, "topic", "launch", "value", "friday", "source", "doc:letter", "confidence", 0.9));
        check("existing_world_model_unchanged", "library".equals(wm.currentBelief("location:Mira", 2000, WorldModel.INF).value));

        TruthMaintenanceEngine tms = new TruthMaintenanceEngine();
        List<String> ingested = WorldModelTruthAdapter.ingestWorldModel(tms, wm, 2000, WorldModel.INF);
        check("adapter_ingests_visible_events", ingested.size() == 3);
        check("adapter_observation_provenance", TruthMaintenanceEngine.OBSERVED.equals(tms.provenanceOf("ev:e1"))
                && tms.isIn("ev:e1") && tms.isIn("ev:e2"));
        check("adapter_proposition_mapping", "location(Mira)=harbor".equals(tms.node("ev:e1").proposition)
                && "topic(launch)=friday".equals(tms.node("ev:e3").proposition));
        check("existing_world_model_still_works_after_ingest", "library".equals(wm.currentBelief("location:Mira", 2000, WorldModel.INF).value));

        String bid = WorldModelTruthAdapter.projectBelief(tms, wm, "location:Mira", 2000, WorldModel.INF, 2100);
        check("adapter_projection_derived", bid != null && tms.isIn(bid)
                && TruthMaintenanceEngine.DERIVED.equals(tms.provenanceOf(bid)));
        check("adapter_projection_does_not_mutate_world_model", wm.events.size() == 3);

        Ev r = ev("r1", "retraction", 2000, "retracts", "e2", "state", "retracted", "source", "witness:kai", "confidence", 0.95);
        wm.ingest(r);
        WorldModelTruthAdapter.observeEv(tms, r, 2200);
        check("adapter_retraction_retracts_evidence_node", TruthMaintenanceEngine.OUT.equals(tms.stateOf("ev:e2")));
        check("adapter_projection_invalidated_by_retraction", !tms.isIn(bid));
        check("existing_world_model_handles_retraction_itself", "harbor".equals(wm.currentBelief("location:Mira", 3000, WorldModel.INF).value)
                && "friday".equals(wm.currentBelief("topic:launch", 3000, WorldModel.INF).value));
    }

    public static void main(String[] args) {
        testJustificationChain();
        testAlternatives();
        testContradictions();
        testProvenanceAndCycles();
        testEventCalculus();
        testPredictionLedger();
        testWorldModelAdapter();
        System.out.println("== TRUTH TESTS passed=" + passed + " failed=" + failed + " ==");
    }
}
