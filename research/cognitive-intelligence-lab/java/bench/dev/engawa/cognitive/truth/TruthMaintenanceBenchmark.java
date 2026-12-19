package dev.engawa.cognitive.truth;

import dev.engawa.world.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

/**
 * Controlled synthetic benchmark for the evidence-maintaining world model (truth maintenance).
 *
 * <p>36 scenarios (18 dev / 18 test, disjoint seeds) across six types: justification-chain retraction,
 * alternative support / hypothesis retention, contradiction detection &amp; resolution, Event Calculus
 * inertia, bi-temporal retroactive correction and prediction save/reconcile/re-score. All data is
 * synthetic and generated deterministically from the seeds below; no external data is used.</p>
 */
public final class TruthMaintenanceBenchmark {
    static final long T0 = 1_700_000_000_000L;
    static final long DEV_SEED = 4201L, TEST_SEED = 4202L;
    static final String[] TYPES = {"A", "B", "C", "D", "E", "F"};
    static final String[] TYPE_DESC = {
            "A: justification-chain / diamond retraction & justification removal (recursive re-evaluation)",
            "B: alternative support and alternative hypothesis group retention",
            "C: contradiction via out-justification / exclusive pair, confidence update and resolution",
            "D: Event Calculus inertia, termination, re-initiation and delayed availability",
            "E: bi-temporal retroactive insertion, event retraction, correction chain and belief history",
            "F: prediction ledger save / reconcile / outcome correction / re-score (original preserved)"
    };

    // ------------------------------------------------------------------ variants
    static final class VariantCfg {
        final String name, description;
        boolean naive = false, retainAlternatives = true, propagateRetraction = true, bitemporal = true, predictionLedger = true;

        VariantCfg(String name, String description) { this.name = name; this.description = description; }
    }

    static Map<String, VariantCfg> variants() {
        Map<String, VariantCfg> m = new LinkedHashMap<>();
        m.put("full", new VariantCfg("full", "JTMS/ATMS-lite + alternatives + recursive re-evaluation + bi-temporal EC + prediction ledger"));
        VariantCfg c = new VariantCfg("no_alt_hypotheses", "newest support / hypothesis replaces older alternatives (retainAlternatives=false)");
        c.retainAlternatives = false; m.put(c.name, c);
        c = new VariantCfg("no_derivation_reeval", "no recursive re-evaluation after evidence / justification removal (propagateRetraction=false)");
        c.propagateRetraction = false; m.put(c.name, c);
        c = new VariantCfg("no_bitemporal", "Event Calculus overwrites in place and ignores asKnownAt (bitemporal=false)");
        c.bitemporal = false; m.put(c.name, c);
        c = new VariantCfg("no_prediction_ledger", "prediction ledger disabled (no saved/re-scored predictions)");
        c.predictionLedger = false; m.put(c.name, c);
        c = new VariantCfg("naive_overwrite", "naive single-slot belief store: first support only, one-level retraction, no contradictions, no bitemporal, no ledger, derived facts labelled observed");
        c.naive = true; c.bitemporal = false; c.predictionLedger = false; m.put(c.name, c);
        return m;
    }

    // ------------------------------------------------------------------ scenarios
    static final class Scenario {
        String id, split, type;
        int typeOrdinal, repeat;
        long seed, base;
    }

    static List<Scenario> scenarios(String split, long splitSeed, int ordinalBase) {
        List<Scenario> out = new ArrayList<>();
        for (int t = 0; t < TYPES.length; t++) {
            for (int rep = 0; rep < 3; rep++) {
                Scenario s = new Scenario();
                s.type = TYPES[t];
                s.typeOrdinal = t;
                s.repeat = rep;
                s.split = split;
                s.id = split + "-" + s.type + "-" + rep;
                s.seed = splitSeed * 1000L + t * 10L + rep;
                s.base = T0 + (ordinalBase + t * 3 + rep) * 10_000_000L;
                out.add(s);
            }
        }
        return out;
    }

    // ------------------------------------------------------------------ metrics
    static final class Metrics {
        long retractProbes, retractCorrect, retractStaleIn;
        long altProbes, altCorrect;
        long conflictTP, conflictFP, conflictFN, conflictTN;
        long conflictResolutionProbes, conflictResolutionCorrect;
        long confidenceProbes, confidenceCorrect;
        long inertiaQueries, inertiaCorrect, retroQueries, retroCorrect, historyProbes, historyCorrect;
        long predResolvedExpected, predHits, predOpenProbes, predOpenCorrect;
        double predBrierSum;
        long predRevisionProbes, predRevisionCorrect, predPreserveProbes, predPreserveCorrect;
        long derivedProbes, derivedProvCorrect, derivedObservedViolations, observedProbes, observedProvCorrect;

        void add(Metrics o) {
            retractProbes += o.retractProbes; retractCorrect += o.retractCorrect; retractStaleIn += o.retractStaleIn;
            altProbes += o.altProbes; altCorrect += o.altCorrect;
            conflictTP += o.conflictTP; conflictFP += o.conflictFP; conflictFN += o.conflictFN; conflictTN += o.conflictTN;
            conflictResolutionProbes += o.conflictResolutionProbes; conflictResolutionCorrect += o.conflictResolutionCorrect;
            confidenceProbes += o.confidenceProbes; confidenceCorrect += o.confidenceCorrect;
            inertiaQueries += o.inertiaQueries; inertiaCorrect += o.inertiaCorrect;
            retroQueries += o.retroQueries; retroCorrect += o.retroCorrect;
            historyProbes += o.historyProbes; historyCorrect += o.historyCorrect;
            predResolvedExpected += o.predResolvedExpected; predHits += o.predHits; predBrierSum += o.predBrierSum;
            predOpenProbes += o.predOpenProbes; predOpenCorrect += o.predOpenCorrect;
            predRevisionProbes += o.predRevisionProbes; predRevisionCorrect += o.predRevisionCorrect;
            predPreserveProbes += o.predPreserveProbes; predPreserveCorrect += o.predPreserveCorrect;
            derivedProbes += o.derivedProbes; derivedProvCorrect += o.derivedProvCorrect;
            derivedObservedViolations += o.derivedObservedViolations;
            observedProbes += o.observedProbes; observedProvCorrect += o.observedProvCorrect;
        }

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("retraction_probes", retractProbes);
            m.put("retraction_correctness", rate(retractCorrect, retractProbes));
            m.put("stale_derived_rate", rate(retractStaleIn, retractProbes));
            m.put("alternative_probes", altProbes);
            m.put("alternative_retention_rate", rate(altCorrect, altProbes));
            long tp = conflictTP, fp = conflictFP, fn = conflictFN, tn = conflictTN;
            m.put("contradiction_tp", tp); m.put("contradiction_fp", fp); m.put("contradiction_fn", fn); m.put("contradiction_tn", tn);
            m.put("contradiction_precision", rate(tp, tp + fp));
            m.put("contradiction_recall", rate(tp, tp + fn));
            m.put("contradiction_f1", tp + fp + fn == 0 ? 0.0 : round(2.0 * tp / (2.0 * tp + fp + fn)));
            m.put("contradiction_resolution_accuracy", rate(conflictResolutionCorrect, conflictResolutionProbes));
            m.put("confidence_update_accuracy", rate(confidenceCorrect, confidenceProbes));
            m.put("inertia_query_accuracy", rate(inertiaCorrect, inertiaQueries));
            m.put("inertia_queries", inertiaQueries);
            m.put("retroactive_temporal_accuracy", rate(retroCorrect, retroQueries));
            m.put("retroactive_queries", retroQueries);
            m.put("temporal_query_accuracy", rate(inertiaCorrect + retroCorrect, inertiaQueries + retroQueries));
            m.put("temporal_queries", inertiaQueries + retroQueries);
            m.put("belief_history_accuracy", rate(historyCorrect, historyProbes));
            m.put("belief_history_probes", historyProbes);
            m.put("conflict_resolution_probes", conflictResolutionProbes);
            m.put("confidence_probes", confidenceProbes);
            m.put("prediction_resolved_expected", predResolvedExpected);
            m.put("prediction_hit_rate", rate(predHits, predResolvedExpected));
            m.put("prediction_brier", predResolvedExpected == 0 ? 0.0 : round(predBrierSum / predResolvedExpected));
            m.put("prediction_revision_accuracy", rate(predRevisionCorrect, predRevisionProbes));
            m.put("prediction_original_preserved_rate", rate(predPreserveCorrect, predPreserveProbes));
            m.put("prediction_open_tracking_accuracy", rate(predOpenCorrect, predOpenProbes));
            m.put("derived_provenance_probes", derivedProbes);
            m.put("derived_provenance_accuracy", rate(derivedProvCorrect, derivedProbes));
            m.put("derived_labeled_observed_rate", rate(derivedObservedViolations, derivedProbes));
            m.put("observed_provenance_accuracy", rate(observedProvCorrect, observedProbes));
            return m;
        }
    }

    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    static double rate(long a, long b) { return b == 0 ? 0.0 : round(a / (double) b); }

    // ------------------------------------------------------------------ naive baseline store
    static final class NaiveStore {
        final Map<String, String> state = new LinkedHashMap<>();
        final Map<String, Double> conf = new LinkedHashMap<>();
        final Map<String, String> provenance = new LinkedHashMap<>();
        final Map<String, String> groupOf = new LinkedHashMap<>();
        final Map<String, String> witness = new LinkedHashMap<>();

        boolean in(String id) { return "IN".equals(state.get(id)); }

        void observe(String id, double c) {
            state.put(id, "IN"); conf.put(id, c); provenance.put(id, "observed");
        }

        void assume(String id, double c, String group) {
            if (state.containsKey(id)) return;
            if (group != null) {
                for (Map.Entry<String, String> e : groupOf.entrySet()) {
                    if (group.equals(e.getValue()) && in(e.getKey())) return; // first hypothesis only
                }
            }
            if (group != null) groupOf.put(id, group);
            state.put(id, "IN"); conf.put(id, c); provenance.put(id, "observed");
        }

        void justify(String jid, List<String> ants, String conc, double rule) {
            if (state.containsKey(conc)) return; // first support only, later alternatives ignored
            double prod = rule;
            for (String a : ants) {
                if (!in(a)) return;
                prod *= conf.get(a);
            }
            state.put(conc, "IN"); conf.put(conc, prod);
            provenance.put(conc, "observed"); // naive conflation: derived labelled observed
            witness.put(conc, ants.get(ants.size() - 1)); // direct witness only
        }

        void outJustify(String jid, List<String> ants, String conc, double rule) {
            if (!in(conc)) return;
            double prod = rule;
            for (String a : ants) {
                if (!in(a)) return;
                prod *= conf.get(a);
            }
            conf.put(conc, conf.get(conc) * (1.0 - 0.5 * prod)); // lowers confidence, no contradiction state
        }

        void retract(String id) {
            if (!state.containsKey(id)) return;
            state.put(id, "OUT"); conf.put(id, 0.0);
            for (Map.Entry<String, String> e : new ArrayList<>(witness.entrySet())) {
                if (e.getValue().equals(id)) { state.put(e.getKey(), "OUT"); conf.put(e.getKey(), 0.0); }
            }
            // no recursive propagation beyond direct witnesses
        }
    }

    // ------------------------------------------------------------------ TMS driver (engine or naive)
    static final class TmsDriver {
        final TruthMaintenanceEngine eng;
        final NaiveStore naive;

        TmsDriver(TruthMaintenanceEngine eng) { this.eng = eng; this.naive = null; }
        TmsDriver(NaiveStore naive) { this.eng = null; this.naive = naive; }

        void observe(String id, double conf, long at) {
            if (naive != null) naive.observe(id, conf); else eng.observe(id, id, conf, "ev:" + id, at);
        }
        void assume(String id, double conf, String group, long at) {
            if (naive != null) naive.assume(id, conf, group); else eng.assume(id, id, conf, group, at);
        }
        void justify(String jid, List<String> ants, String conc, double rule, long at) {
            if (naive != null) naive.justify(jid, ants, conc, rule); else eng.addJustification(jid, ants, conc, rule, jid, at);
        }
        void outJustify(String jid, List<String> ants, String conc, double rule, long at) {
            if (naive != null) naive.outJustify(jid, ants, conc, rule); else eng.addOutJustification(jid, ants, conc, rule, jid, at);
        }
        void removeJustification(String jid, long at) {
            if (naive != null) naive.retract(jid); else eng.removeJustification(jid, at);
        }
        void retract(String id, long at) {
            if (naive != null) naive.retract(id); else eng.retractEvidence(id, at);
        }
        void exclusive(String a, String b, long at) {
            if (naive == null) eng.declareExclusive(a, b, at);
        }
        String state(String id) { return naive != null ? naive.state.getOrDefault(id, "MISSING") : eng.stateOf(id); }
        boolean in(String id) { return "IN".equals(state(id)); }
        String provenance(String id) { return naive != null ? naive.provenance.getOrDefault(id, "MISSING") : eng.provenanceOf(id); }
        double conf(String id) { return naive != null ? naive.conf.getOrDefault(id, 0.0) : eng.confidenceOf(id); }
        boolean hasOpenContradiction(String id) { return naive == null && eng.hasOpenContradiction(id); }
        boolean anyOpenContradiction() { return naive == null && !eng.openContradictions().isEmpty(); }
    }

    static TmsDriver newDriver(VariantCfg cfg) {
        if (cfg.naive) return new TmsDriver(new NaiveStore());
        TruthMaintenanceEngine e = new TruthMaintenanceEngine();
        e.retainAlternatives = cfg.retainAlternatives;
        e.propagateRetraction = cfg.propagateRetraction;
        return new TmsDriver(e);
    }

    static final String IN = TruthMaintenanceEngine.IN, OUT = TruthMaintenanceEngine.OUT,
            CONTRADICTED = TruthMaintenanceEngine.CONTRADICTED, DERIVED = TruthMaintenanceEngine.DERIVED,
            OBSERVED = TruthMaintenanceEngine.OBSERVED;
    static final String HIT = PredictionLedger.HIT, MISS = PredictionLedger.MISS, OPEN = PredictionLedger.OPEN;

    static void probeDerived(TmsDriver d, String id, Metrics m) {
        m.derivedProbes++;
        String p = d.provenance(id);
        if (DERIVED.equals(p)) m.derivedProvCorrect++;
        else if (OBSERVED.equals(p)) m.derivedObservedViolations++;
    }

    static void finalContradictionCheck(TmsDriver d, Metrics m) {
        if (d.anyOpenContradiction()) m.conflictFP++; else m.conflictTN++;
    }

    // ------------------------------------------------------------------ scenario runners
    static void runScenario(VariantCfg cfg, Scenario sc, Metrics m) {
        Random rnd = new Random(sc.seed);
        switch (sc.type) {
            case "A" -> runChainRetraction(cfg, sc, rnd, sc.base, m);
            case "B" -> runAlternative(cfg, sc, rnd, sc.base, m);
            case "C" -> runContradiction(cfg, sc, rnd, sc.base, m);
            case "D" -> runInertia(cfg, sc, rnd, sc.base, m);
            case "E" -> runRetroactive(cfg, sc, rnd, sc.base, m);
            case "F" -> runPrediction(cfg, sc, rnd, sc.base, m);
            default -> throw new IllegalStateException("unknown scenario type " + sc.type);
        }
    }

    static void runChainRetraction(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        TmsDriver d = newDriver(cfg);
        double confA = 0.86 + 0.04 * rnd.nextDouble();
        long at = b + 1;
        d.observe("A", confA, at);
        m.observedProbes++;
        if (OBSERVED.equals(d.provenance("A"))) m.observedProvCorrect++;
        List<String> probes = new ArrayList<>();
        if (sc.repeat == 2) {
            d.justify("jAB", List.of("A"), "B", 0.95, at + 10);
            d.justify("jAC", List.of("A"), "C", 0.94, at + 20);
            d.justify("jBCD", List.of("B", "C"), "D", 0.93, at + 30);
            probes.add("B"); probes.add("C"); probes.add("D");
        } else {
            d.justify("jAB", List.of("A"), "B", 0.95, at + 10);
            d.justify("jBC", List.of("B"), "C", 0.95, at + 20);
            d.justify("jCD", List.of("C"), "D", 0.95, at + 30);
            probes.add("B"); probes.add("C"); probes.add("D");
        }
        for (String p : probes) probeDerived(d, p, m);
        List<String> retractProbes = new ArrayList<>();
        if (sc.repeat == 1) {
            d.removeJustification("jBC", at + 40);
            retractProbes.add("C"); retractProbes.add("D");
        } else {
            d.retract("A", at + 40);
            retractProbes.addAll(probes);
        }
        for (String p : retractProbes) {
            m.retractProbes++;
            String st = d.state(p);
            if (OUT.equals(st)) m.retractCorrect++;
            if (IN.equals(st)) m.retractStaleIn++;
        }
        finalContradictionCheck(d, m);
    }

    static void runAlternative(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        TmsDriver d = newDriver(cfg);
        long at = b + 1;
        if (sc.repeat == 2) {
            d.assume("H1", 0.58 + 0.04 * rnd.nextDouble(), "culprit", at);
            d.assume("H2", 0.64 + 0.06 * rnd.nextDouble(), "culprit", at + 10);
            d.retract("H2", at + 20);
            m.altProbes++;
            if (d.in("H1")) m.altCorrect++;
            d.retract("H1", at + 30);
            m.retractProbes++;
            String st = d.state("H1");
            if (OUT.equals(st)) m.retractCorrect++;
            if (IN.equals(st)) m.retractStaleIn++;
            finalContradictionCheck(d, m);
            return;
        }
        d.observe("A1", 0.88 + 0.04 * rnd.nextDouble(), at);
        d.observe("A2", 0.84 + 0.04 * rnd.nextDouble(), at + 10);
        d.justify("j1", List.of("A1"), "H", 0.90, at + 20);
        d.justify("j2", List.of("A2"), "H", 0.90, at + 30);
        probeDerived(d, "H", m);
        if (sc.repeat == 0) {
            d.retract("A2", at + 40); // newer support removed first
            m.altProbes++;
            if (d.in("H")) m.altCorrect++;
            d.retract("A1", at + 50);
        } else {
            d.retract("A1", at + 40); // older (primary) support removed first
            m.altProbes++;
            if (d.in("H")) m.altCorrect++;
            d.retract("A2", at + 50);
        }
        m.retractProbes++;
        String st = d.state("H");
        if (OUT.equals(st)) m.retractCorrect++;
        if (IN.equals(st)) m.retractStaleIn++;
        finalContradictionCheck(d, m);
    }

    static void runContradiction(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        TmsDriver d = newDriver(cfg);
        long at = b + 1;
        if (sc.repeat == 1) {
            // exclusive pair contradiction
            double p0 = 0.80 + 0.04 * rnd.nextDouble();
            d.observe("P", p0, at);
            d.observe("Alt", 0.76 + 0.04 * rnd.nextDouble(), at + 10);
            d.exclusive("P", "Alt", at + 20);
            boolean detected = d.hasOpenContradiction("P");
            if (detected) m.conflictTP++; else m.conflictFN++;
            m.confidenceProbes++;
            if (d.in("P") && d.in("Alt") && Math.abs(d.conf("P") - p0) < 1e-9) m.confidenceCorrect++;
            d.retract("Alt", at + 30);
            m.conflictResolutionProbes++;
            boolean resolvedOk = detected && d.in("P") && !d.hasOpenContradiction("P") && OUT.equals(d.state("Alt"));
            if (resolvedOk) m.conflictResolutionCorrect++;
            finalContradictionCheck(d, m);
            return;
        }
        // node conflict: corroborating support raises confidence, out-justification contradicts then is retracted
        double p0 = 0.80 + 0.04 * rnd.nextDouble();
        double sConf = 0.72 + 0.08 * rnd.nextDouble();
        double qConf = 0.78 + 0.04 * rnd.nextDouble();
        d.observe("P", p0, at);
        d.observe("S", sConf, at + 5);
        d.observe("Q", qConf, at + 10);
        d.justify("jsup", List.of("S"), "P", 0.80, at + 20);
        double c1 = d.conf("P");
        m.confidenceProbes++;
        if (d.in("P") && c1 > p0 + 1e-9) m.confidenceCorrect++;
        d.outJustify("jout", List.of("Q"), "P", 0.90, at + 30);
        boolean detected = d.hasOpenContradiction("P");
        if (detected) m.conflictTP++; else m.conflictFN++;
        double c2 = d.conf("P");
        m.confidenceProbes++;
        if (CONTRADICTED.equals(d.state("P")) && c2 < c1 - 1e-9) m.confidenceCorrect++;
        d.retract("Q", at + 40);
        m.conflictResolutionProbes++;
        boolean resolvedOk = detected && d.in("P") && !d.hasOpenContradiction("P") && Math.abs(d.conf("P") - c1) < 1e-9;
        if (resolvedOk) m.conflictResolutionCorrect++;
        m.confidenceProbes++;
        if (d.in("P") && Math.abs(d.conf("P") - c1) < 1e-9) m.confidenceCorrect++;
        finalContradictionCheck(d, m);
    }

    static void ecQuery(EventCalculusLayer ec, String fluent, long eventTime, long asKnownAt, boolean expected, boolean inertiaMetric, Metrics m) {
        boolean got = ec.holdsAt(fluent, eventTime, asKnownAt);
        if (inertiaMetric) { m.inertiaQueries++; if (got == expected) m.inertiaCorrect++; }
        else { m.retroQueries++; if (got == expected) m.retroCorrect++; }
    }

    static void historyCheck(EventCalculusLayer ec, String fluent, long eventTime, boolean[] expected, Metrics m) {
        m.historyProbes++;
        List<EventCalculusLayer.Snapshot> hist = ec.beliefHistory(fluent, eventTime);
        boolean ok = hist.size() == expected.length;
        if (ok) for (int i = 0; i < expected.length; i++) if (hist.get(i).holds != expected[i]) { ok = false; break; }
        if (ok) m.historyCorrect++;
    }

    static void runInertia(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        EventCalculusLayer ec = new EventCalculusLayer();
        ec.bitemporal = cfg.bitemporal;
        String f1 = "f1_" + sc.id.replace('-', '_'), f2 = "f2_" + sc.id.replace('-', '_');
        int tInit = 10 + rnd.nextInt(8), tTerm = 55 + rnd.nextInt(10), tReinit = 92 + rnd.nextInt(10);
        long known = b + 500;
        ec.addEvent("e1_" + sc.id, f1, EventCalculusLayer.INITIATE, b + tInit, b + tInit + 2, 0.95);
        ec.addEvent("e2_" + sc.id, f1, EventCalculusLayer.TERMINATE, b + tTerm, b + tTerm + 3, 0.92);
        ec.addEvent("e3_" + sc.id, f1, EventCalculusLayer.INITIATE, b + tReinit, b + tReinit + 1, 0.94);
        int dEt = tInit + 2, dRec = dEt + 35;
        ec.addEvent("d1_" + sc.id, f2, EventCalculusLayer.INITIATE, b + dEt, b + dRec, 0.90);
        ecQuery(ec, f1, b + tInit + 5, known, true, true, m);
        ecQuery(ec, f1, b + tTerm + 5, known, false, true, m);
        ecQuery(ec, f1, b + tReinit + 5, known, true, true, m);
        ecQuery(ec, f1, b + Math.max(0, tInit - 3), known, false, true, m);
        ecQuery(ec, f2, b + dEt + 10, b + dRec - 1, false, true, m); // not yet available at asKnownAt
        ecQuery(ec, f2, b + dEt + 10, b + dRec + 1, true, true, m);
    }

    static void runRetroactive(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        EventCalculusLayer ec = new EventCalculusLayer();
        ec.bitemporal = cfg.bitemporal;
        String f = "lights_" + sc.id.replace('-', '_');
        if (sc.repeat == 0) {
            int ti = 8 + rnd.nextInt(5);
            int tt = ti + 28 + rnd.nextInt(6);
            int retro = ti + 12 + rnd.nextInt(6);
            long q = b + Math.max(retro + 3, (ti + tt) / 2);
            long qAfter = b + tt + 10;
            ec.addEvent("e1_" + sc.id, f, EventCalculusLayer.INITIATE, b + ti, b + ti, 0.95);
            ec.addEvent("e2_" + sc.id, f, EventCalculusLayer.TERMINATE, b + tt, b + tt, 0.92);
            ec.addEvent("e3_" + sc.id, f, EventCalculusLayer.TERMINATE, b + retro, b + 200, 0.90);
            ecQuery(ec, f, q, b + 60, true, false, m);       // old knowledge before retro correction
            ecQuery(ec, f, qAfter, b + 60, false, false, m);
            ecQuery(ec, f, q, b + 5, false, false, m);       // nothing recorded yet
            ecQuery(ec, f, q, b + 60, true, false, m);       // old belief still preserved after retro insertion
            ecQuery(ec, f, q, b + 300, false, false, m);     // revised belief
            ecQuery(ec, f, b + ti + 3, b + 300, true, false, m); // before retroactive termination
            ecQuery(ec, f, qAfter, b + 300, false, false, m);
            ecQuery(ec, f, q, b + 100, true, false, m);
            historyCheck(ec, f, q, new boolean[]{true, false}, m);
        } else if (sc.repeat == 1) {
            int ti = 8 + rnd.nextInt(5);
            int tt = ti + 26 + rnd.nextInt(6);
            long qAfter = b + tt + 12;
            long qBefore = b + ti + 8;
            ec.addEvent("e1_" + sc.id, f, EventCalculusLayer.INITIATE, b + ti, b + ti, 0.95);
            ec.addEvent("e2_" + sc.id, f, EventCalculusLayer.TERMINATE, b + tt, b + tt, 0.90);
            ecQuery(ec, f, qAfter, b + 100, false, false, m);
            ecQuery(ec, f, qBefore, b + 100, true, false, m);
            ec.retractEvent("e2_" + sc.id, b + 180, "corr_" + sc.id);
            ecQuery(ec, f, qAfter, b + 100, false, false, m); // as known before retraction: still off
            ecQuery(ec, f, qAfter, b + 300, true, false, m);  // retraction known: inertia keeps lights on
            ecQuery(ec, f, qBefore, b + 300, true, false, m);
            historyCheck(ec, f, qAfter, new boolean[]{true, false, true}, m);
        } else {
            int ti = 8 + rnd.nextInt(5);
            int tc = ti + 18 + rnd.nextInt(6);
            long q = b + tc + 20;
            ec.addEvent("e1_" + sc.id, f, EventCalculusLayer.INITIATE, b + ti, b + ti, 0.95);
            ec.addEvent("e2_" + sc.id, f, EventCalculusLayer.TERMINATE, b + tc, b + tc, 0.90);
            ec.addEvent("e3_" + sc.id, f, EventCalculusLayer.INITIATE, b + tc, b + 150, 0.90);
            ec.addEvent("e4_" + sc.id, f, EventCalculusLayer.TERMINATE, b + tc, b + 250, 0.90);
            ecQuery(ec, f, q, b + ti + 5, true, false, m);
            ecQuery(ec, f, q, b + 100, false, false, m);
            ecQuery(ec, f, q, b + 200, true, false, m);
            ecQuery(ec, f, q, b + 300, false, false, m);
            historyCheck(ec, f, q, new boolean[]{true, false, true, false}, m);
        }
    }

    static void runPrediction(VariantCfg cfg, Scenario sc, Random rnd, long b, Metrics m) {
        PredictionLedger ledger = new PredictionLedger();
        ledger.enabled = cfg.predictionLedger;
        double p1 = 0.72 + 0.10 * rnd.nextDouble();
        double p2 = 0.22 + 0.18 * rnd.nextDouble();
        boolean out2 = rnd.nextDouble() < 0.22; // mostly false (low-probability proposition)
        ledger.record("P1", b + 5, b + 100, "outcome_1", p1, 1.0, List.of("cue:1"));
        ledger.record("P2", b + 6, b + 110, "outcome_2", p2, out2 ? 1.0 : 0.0, List.of("cue:2"));
        ledger.record("P3", b + 7, b + 120, "outcome_3", 0.55, 0.5, List.of("cue:3"));

        ledger.reconcile("P1", false, 0.0, b + 100, "initial_observation", List.of("obs:1a"));
        m.predRevisionProbes++;
        if (ledger.enabled && MISS.equals(ledger.statusOf("P1")) && Math.abs(ledger.brierOf("P1") - p1 * p1) < 1e-9) m.predRevisionCorrect++;

        ledger.reconcile("P1", true, 1.0, b + 200, "evidence_corrected", List.of("obs:1b"));
        m.predRevisionProbes++;
        double expB1 = (p1 - 1.0) * (p1 - 1.0);
        if (ledger.enabled && HIT.equals(ledger.statusOf("P1")) && Math.abs(ledger.brierOf("P1") - expB1) < 1e-9) m.predRevisionCorrect++;

        m.predRevisionProbes++;
        PredictionLedger.Prediction pr1 = ledger.prediction("P1");
        boolean histOk = ledger.enabled && pr1 != null && pr1.revisions.size() == 2 && pr1.probability == p1 && pr1.madeAt == b + 5
                && Boolean.FALSE.equals(pr1.revisions.get(0).outcome) && Boolean.TRUE.equals(pr1.revisions.get(1).outcome);
        if (histOk) m.predRevisionCorrect++;

        m.predPreserveProbes++;
        if (ledger.enabled && pr1 != null && pr1.brier() == expB1 && pr1.revisions.get(0).brier == p1 * p1
                && pr1.revisions.get(0).probability == p1) m.predPreserveCorrect++;

        ledger.reconcile("P2", out2, out2 ? 1.0 : 0.0, b + 110, "observed", List.of("obs:2"));
        m.predOpenProbes++;
        if (OPEN.equals(ledger.statusOf("P3"))) m.predOpenCorrect++;

        m.predResolvedExpected += 2;
        if (ledger.enabled) {
            m.predHits += ledger.hitCount();
            m.predBrierSum += ledger.sumBrier();
            int missing = Math.max(0, 2 - ledger.resolvedCount());
            m.predBrierSum += missing * 0.25;
        } else {
            m.predBrierSum += 2 * 0.25; // uninformative-forecast penalty when no prediction was saved
        }
    }

    // ------------------------------------------------------------------ main
    public static void main(String[] args) throws Exception {
        Path out = Path.of(args.length > 0 ? args[0] : "results/truth/truth_eval.json");
        List<Scenario> devScenarios = scenarios("dev", DEV_SEED, 0);
        List<Scenario> testScenarios = scenarios("test", TEST_SEED, 100);

        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("benchmark", "TruthMaintenanceBenchmark");
        meta.put("synthetic", true);
        meta.put("note", "Synthetic controlled suite; generated deterministically in Java with fixed seeds. No external data. "
                + "Dev and test use disjoint seeds and disjoint scenario-id strings; no tuning was performed on test.");
        Map<String, Object> suite = new LinkedHashMap<>();
        Map<String, Object> devInfo = new LinkedHashMap<>();
        devInfo.put("seed", DEV_SEED); devInfo.put("scenarios", devScenarios.size());
        Map<String, Object> testInfo = new LinkedHashMap<>();
        testInfo.put("seed", TEST_SEED); testInfo.put("scenarios", testScenarios.size());
        suite.put("dev", devInfo); suite.put("test", testInfo);
        suite.put("total_scenarios", devScenarios.size() + testScenarios.size());
        suite.put("scenario_types", List.of(TYPE_DESC));
        meta.put("suite", suite);
        Map<String, Object> notes = new LinkedHashMap<>();
        notes.put("naive_overwrite", "Single-slot store: keeps first support only, propagates retraction one level, never tracks contradictions, "
                + "labels derived conclusions as observed, ignores asKnownAt and has no prediction ledger. Missing expected predictions are scored as "
                + "hits=0 and Brier penalty 0.25 per resolved prediction.");
        notes.put("no_prediction_ledger", "Same missing-prediction scoring penalty (hits=0, Brier 0.25 per expected resolved prediction).");
        notes.put("confidence", "Confidence = noisy-OR of valid support strengths (rule confidence x product of antecedent confidences); "
                + "CONTRADICTED confidence = inConfidence * (1 - outConfidence).");
        notes.put("seeds", "dev seed 4201, test seed 4202; scenario seed = splitSeed*1000 + typeOrdinal*10 + repeat.");
        meta.put("notes", notes);
        root.put("meta", meta);

        Map<String, VariantCfg> variants = variants();
        Map<String, Object> variantsOut = new LinkedHashMap<>();
        Map<String, Map<String, Object>> overallFlat = new LinkedHashMap<>();
        for (VariantCfg cfg : variants.values()) {
            long t0 = System.nanoTime();
            Metrics devM = new Metrics(), testM = new Metrics();
            for (Scenario sc : devScenarios) runScenario(cfg, sc, devM);
            for (Scenario sc : testScenarios) runScenario(cfg, sc, testM);
            Metrics allM = new Metrics(); allM.add(devM); allM.add(testM);
            Map<String, Object> vm = new LinkedHashMap<>();
            vm.put("description", cfg.description);
            vm.put("dev", devM.toMap());
            vm.put("test", testM.toMap());
            Map<String, Object> overall = allM.toMap();
            overall.put("wall_ms", Math.round((System.nanoTime() - t0) / 1e6));
            vm.put("overall", overall);
            variantsOut.put(cfg.name, vm);
            overallFlat.put(cfg.name, overall);
            System.out.println(cfg.name
                    + " retract=" + overall.get("retraction_correctness")
                    + " stale=" + overall.get("stale_derived_rate")
                    + " alt=" + overall.get("alternative_retention_rate")
                    + " ctrF1=" + overall.get("contradiction_f1")
                    + " ctrRes=" + overall.get("contradiction_resolution_accuracy")
                    + " conf=" + overall.get("confidence_update_accuracy")
                    + " temporal=" + overall.get("temporal_query_accuracy")
                    + " hist=" + overall.get("belief_history_accuracy")
                    + " predHit=" + overall.get("prediction_hit_rate")
                    + " brier=" + overall.get("prediction_brier")
                    + " prov=" + overall.get("derived_provenance_accuracy"));
        }
        root.put("variants", variantsOut);

        // Ablation deltas (variant - full) on overall rate metrics.
        List<String> deltaKeys = List.of("retraction_correctness", "stale_derived_rate", "alternative_retention_rate",
                "contradiction_f1", "contradiction_resolution_accuracy", "confidence_update_accuracy",
                "temporal_query_accuracy", "belief_history_accuracy", "prediction_hit_rate", "prediction_brier",
                "prediction_revision_accuracy", "prediction_original_preserved_rate", "derived_provenance_accuracy",
                "derived_labeled_observed_rate");
        Map<String, Object> deltas = new LinkedHashMap<>();
        Map<String, Object> fullFlat = overallFlat.get("full");
        for (String name : overallFlat.keySet()) {
            if (name.equals("full")) continue;
            Map<String, Object> dm = new LinkedHashMap<>();
            for (String k : deltaKeys) {
                double a = ((Number) overallFlat.get(name).get(k)).doubleValue();
                double b = ((Number) fullFlat.get(k)).doubleValue();
                dm.put(k, round(a - b));
            }
            deltas.put(name, dm);
        }
        root.put("ablation_deltas_vs_full", deltas);

        if (out.getParent() != null) Files.createDirectories(out.getParent());
        Files.writeString(out, Json.stringify(root), StandardCharsets.UTF_8);
        System.out.println("wrote " + out);
    }
}
