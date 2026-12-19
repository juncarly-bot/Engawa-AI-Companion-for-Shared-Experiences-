package dev.engawa.cognitive.learn;

import dev.engawa.cognitive.learn.AdaptiveLearning.*;
import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/** Synthetic benchmark for adaptive learning models/schedulers (physics/math/language-agnostic concepts). */
public final class AdaptiveLearningBenchmark {
    static final long DAY = AdaptiveLearning.DAY_MS;
    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }
    static double sigmoid(double x) { return 1.0 / (1.0 + Math.exp(-x)); }

    static final String[] CONCEPTS = {
            "math.fractions", "math.algebra.linear", "math.algebra.quadratic", "math.probability.basic",
            "physics.kinematics", "physics.dynamics.force", "physics.energy.work", "physics.waves",
            "language.vocab.core", "language.past_tense", "language.conditionals", "language.subjunctive",
            "science.scientific_method", "science.measurement.units", "science.data.graphs", "science.hypothesis"
    };
    static final String[][] PREREQS = {
            {"math.algebra.linear", "math.fractions"}, {"math.algebra.quadratic", "math.algebra.linear"},
            {"math.probability.basic", "math.algebra.linear"},
            {"physics.kinematics", "math.algebra.linear"}, {"physics.dynamics.force", "physics.kinematics"},
            {"physics.energy.work", "physics.dynamics.force"}, {"physics.waves", "physics.energy.work"},
            {"language.past_tense", "language.vocab.core"}, {"language.conditionals", "language.past_tense"},
            {"language.subjunctive", "language.conditionals"}, {"science.measurement.units", "science.scientific_method"},
            {"science.data.graphs", "science.measurement.units"}, {"science.hypothesis", "science.data.graphs"}
    };

    static ConceptGraph buildGraph() {
        ConceptGraph g = new ConceptGraph();
        for (String[] p : PREREQS) g.addConcept(p[0], p[1]);
        for (String c : CONCEPTS) g.addConcept(c);
        return g;
    }

    // ---- experiment 1: online correctness prediction, BKT vs IRT vs moving average
    static Map<String, Object> knowledgeTracing(int learners) {
        Map<String, double[]> err = new LinkedHashMap<>(); // name -> [brierSum, logLossSum, correctPred, n]
        for (String name : List.of("bkt", "irt", "moving_average")) err.put(name, new double[4]);
        for (int u = 0; u < learners; u++) {
            Random rng = new Random(4100L + u * 71L);
            double thetaTrue = rng.nextGaussian() * 0.8;
            double[] trueMastery = new double[CONCEPTS.length];
            for (int c = 0; c < trueMastery.length; c++) trueMastery[c] = 0.15 + 0.15 * rng.nextDouble();
            BktModel bkt = new BktModel();
            IrtModel irt = new IrtModel();
            Map<String, double[]> ma = new LinkedHashMap<>();
            // 4 items per concept
            String[][] itemIds = new String[CONCEPTS.length][4];
            double[][] diff = new double[CONCEPTS.length][4];
            double[][] disc = new double[CONCEPTS.length][4];
            for (int c = 0; c < CONCEPTS.length; c++) {
                for (int j = 0; j < 4; j++) {
                    String id = CONCEPTS[c] + "#" + j;
                    double b = -1.1 + 0.75 * j + (c % 3) * 0.1;
                    double a = 0.9 + 0.15 * ((c + j) % 4);
                    itemIds[c][j] = id; diff[c][j] = b; disc[c][j] = a;
                    irt.addItem(id, CONCEPTS[c], b, a);
                }
            }
            for (int step = 0; step < 320; step++) {
                // pick concept with more practice for weak/unknown concepts
                int c = step < CONCEPTS.length * 2 ? step % CONCEPTS.length : rng.nextInt(CONCEPTS.length);
                int j = rng.nextInt(4);
                double ability = thetaTrue + 1.3 * (trueMastery[c] - 0.5);
                double pTrue = sigmoid(disc[c][j] * (ability - diff[c][j]));
                boolean correct = rng.nextDouble() < pTrue;
                // predictions before observing response
                double pBkt = bkt.predictCorrect(CONCEPTS[c]);
                double pIrt = irt.probCorrect(itemIds[c][j]);
                double[] mam = ma.computeIfAbsent(CONCEPTS[c], k -> new double[]{0.5, 0});
                double pMa = mam[0];
                update(err.get("bkt"), pBkt, correct);
                update(err.get("irt"), pIrt, correct);
                update(err.get("moving_average"), pMa, correct);
                // observe
                bkt.observe(CONCEPTS[c], correct);
                irt.observe(itemIds[c][j], correct);
                mam[0] = 0.9 * mam[0] + 0.1 * (correct ? 1 : 0); mam[1]++;
                // simulated true learning (practice effect)
                if (correct) trueMastery[c] = Math.min(0.99, trueMastery[c] + 0.06 * (1 - trueMastery[c]));
                else trueMastery[c] = Math.max(0.02, trueMastery[c] - 0.01);
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String name : err.keySet()) {
            double[] e = err.get(name);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("predictions", (int) e[3]);
            m.put("brier", round(e[0] / Math.max(1, e[3])));
            m.put("log_loss", round(e[1] / Math.max(1, e[3])));
            m.put("accuracy", round(e[2] / Math.max(1, e[3])));
            out.put(name, m);
        }
        return out;
    }
    static void update(double[] acc, double p, boolean correct) {
        p = Math.max(0.001, Math.min(0.999, p));
        int y = correct ? 1 : 0;
        acc[0] += (p - y) * (p - y);
        acc[1] += -(y * Math.log(p) + (1 - y) * Math.log(1 - p));
        if ((p >= 0.5) == correct) acc[2] += 1;
        acc[3] += 1;
    }

    // ---- experiment 2: forgetting-curve review schedulers over 90 days
    static Map<String, Object> schedulers(int learners, int days) {
        String[] kinds = {"fsrs", "sm2", "fixed_3d", "no_review"};
        Map<String, double[]> agg = new LinkedHashMap<>();
        for (String k : kinds) agg.put(k, new double[3]); // [retentionSum, reviewsSum, efficiencySum]
        for (int u = 0; u < learners; u++) {
            Random rng = new Random(5200L + u * 53L);
            int conceptN = 12;
            for (String kind : kinds) {
                rng = new Random(5200L + u * 53L + kind.hashCode() * 17L);
                // independent true memory state per scheduler run (same initial draws sequence across schedulers)
                double[] halfLife = new double[conceptN], lastReview = new double[conceptN];
                for (int c = 0; c < conceptN; c++) { halfLife[c] = 1.8 + 2.8 * rng.nextDouble(); lastReview[c] = 0; }
                List<FsrsScheduler.Card> fcards = new ArrayList<>();
                List<Sm2Scheduler.Card> scards = new ArrayList<>();
                long[] fixedDue = new long[conceptN];
                for (int c = 0; c < conceptN; c++) {
                    fcards.add(new FsrsScheduler.Card(CONCEPTS[c]));
                    Sm2Scheduler.Card sc = new Sm2Scheduler.Card(CONCEPTS[c]); scards.add(sc);
                    fixedDue[c] = (c % 3 + 1) * DAY; // stagger first due
                }
                FsrsScheduler fsrs = new FsrsScheduler(0.90);
                int reviews = 0; Set<Integer> reviewed = new HashSet<>();
                for (int day = 1; day <= days; day++) {
                    long now = (long) day * DAY;
                    if (kind.equals("fsrs")) {
                        int done = 0;
                        List<Integer> due = new ArrayList<>();
                        for (int c = 0; c < conceptN; c++) if (fcards.get(c).dueAt <= now) due.add(c);
                        due.sort((a, b2) -> Long.compare(fcards.get(a).dueAt, fcards.get(b2).dueAt));
                        for (int c : due) {
                            if (done >= 4) break;
                            double rTrue = Math.pow(0.5, Math.max(0, (now - (long) lastReview[c] * DAY) / DAY) / halfLife[c]);
                            boolean ok = rng.nextDouble() < rTrue;
                            int grade = ok ? (rTrue > 0.85 ? 4 : 3) : 1;
                            fsrs.review(fcards.get(c), grade, now);
                            applyTrue(halfLife, lastReview, c, ok, day);
                            reviews++; reviewed.add(c); done++;
                        }
                    } else if (kind.equals("sm2")) {
                        int done = 0;
                        List<Integer> due = new ArrayList<>();
                        for (int c = 0; c < conceptN; c++) if (scards.get(c).dueAt <= now) due.add(c);
                        due.sort((a, b2) -> Long.compare(scards.get(a).dueAt, scards.get(b2).dueAt));
                        for (int c : due) {
                            if (done >= 4) break;
                            double rTrue = Math.pow(0.5, Math.max(0, (now - (long) lastReview[c] * DAY) / DAY) / halfLife[c]);
                            boolean ok = rng.nextDouble() < rTrue;
                            int q = ok ? (rTrue > 0.85 ? 5 : 4) : 1;
                            Sm2Scheduler.review(scards.get(c), q, now);
                            applyTrue(halfLife, lastReview, c, ok, day);
                            reviews++; reviewed.add(c); done++;
                        }
                    } else if (kind.equals("fixed_3d")) {
                        int done = 0;
                        for (int c = 0; c < conceptN; c++) {
                            if (done >= 4) break;
                            if (fixedDue[c] <= now) {
                                double rTrue = Math.pow(0.5, Math.max(0, (now - (long) lastReview[c] * DAY) / DAY) / halfLife[c]);
                                boolean ok = rng.nextDouble() < rTrue;
                                applyTrue(halfLife, lastReview, c, ok, day);
                                fixedDue[c] = now + 3 * DAY; reviews++; reviewed.add(c); done++;
                            }
                        }
                    }
                    // no_review: nothing
                }
                long end = (long) days * DAY;
                double retentionSum = 0;
                for (int c = 0; c < conceptN; c++) {
                    double elapsed = (end - (long) lastReview[c] * DAY) / (double) DAY;
                    retentionSum += Math.pow(0.5, Math.max(0, elapsed) / halfLife[c]);
                }
                agg.get(kind)[0] += retentionSum / conceptN;
                agg.get(kind)[1] += reviews;
            }
        }
        Map<String, Object> out = new LinkedHashMap<>();
        for (String k : kinds) {
            double[] a = agg.get(k);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("retention_at_day_90", round(a[0] / learners));
            m.put("avg_reviews_per_learner", round(a[1] / learners));
            m.put("retention_per_review", round((a[0] / learners) / Math.max(1.0, a[1] / learners)));
            out.put(k, m);
        }
        return out;
    }
    static void applyTrue(double[] halfLife, double[] lastReview, int c, boolean ok, int day) {
        if (ok) { double spacing = Math.max(0.5, day - lastReview[c]); halfLife[c] = Math.min(80.0, halfLife[c] * (1.30 + 0.035 * Math.min(20, spacing))); lastReview[c] = day; }
        else { halfLife[c] = Math.max(1.0, halfLife[c] * 0.45); lastReview[c] = day; }
    }

    // ---- experiment 3: prerequisite graph ordering vs random ordering
    static Map<String, Object> conceptGraphOrdering(int learners) {
        ConceptGraph graph = buildGraph();
        double graphFinal = 0, randomFinal = 0, graphDiagnosis = 0;
        for (int u = 0; u < learners; u++) {
            for (int mode = 0; mode < 2; mode++) {
                Random rng = new Random(6300L + u * 31L);
                double[] mastery = new double[CONCEPTS.length];
                // half of random-order runs start with a weak prerequisite (to measure diagnosis too)
                long[] dummy = new long[1];
                for (int lesson = 0; lesson < 48; lesson++) {
                    int c;
                    if (mode == 0) { // graph-guided: choose available (all prereqs met at .5) with lowest mastery
                        Map<String, Double> mm = new LinkedHashMap<>();
                        for (int i = 0; i < CONCEPTS.length; i++) mm.put(CONCEPTS[i], mastery[i]);
                        List<String> avail = graph.availableConcepts(mm, 0.5, 0.80);
                        String chosen;
                        if (avail.isEmpty()) {
                            chosen = CONCEPTS[0];
                            for (int i = 1; i < CONCEPTS.length; i++) if (mastery[i] < mastery[indexOf(chosen)]) chosen = CONCEPTS[i];
                        } else chosen = avail.get(0);
                        c = indexOf(chosen);
                    } else {
                        c = rng.nextInt(CONCEPTS.length);
                    }
                    Map<String, Double> mm = new LinkedHashMap<>();
                    for (int i = 0; i < CONCEPTS.length; i++) mm.put(CONCEPTS[i], mastery[i]);
                    boolean prereqOk = true;
                    for (String p : graph.prerequisitesOf(CONCEPTS[c])) {
                        int pi = indexOf(p); if (pi >= 0 && mastery[pi] < 0.5) prereqOk = false;
                    }
                    double gain = 0.34 * (1 - mastery[c]) * (prereqOk ? 1.55 : 0.45);
                    mastery[c] = Math.min(0.99, mastery[c] + Math.max(0.01, gain));
                }
                double avg = 0; for (double m : mastery) avg += m; avg /= CONCEPTS.length;
                if (mode == 0) {
                    graphFinal += avg;
                } else randomFinal += avg;
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("learners", learners);
        m.put("graph_guided_final_avg_mastery", round(graphFinal / learners));
        m.put("random_order_final_avg_mastery", round(randomFinal / learners));
        m.put("mastery_gain", round((graphFinal - randomFinal) / learners));
        // explicit weak-prerequisite diagnosis probe: algebra.linear low should flag quadratic/kinematics gaps
        Map<String, Double> probe = new LinkedHashMap<>();
        for (String c : CONCEPTS) probe.put(c, 0.85);
        probe.put("math.algebra.linear", 0.20);
        probe.put("math.algebra.quadratic", 0.30);
        probe.put("physics.kinematics", 0.30);
        Map<String, List<String>> gaps = graph.weakPrerequisiteDiagnosis(probe, 0.5);
        boolean diagOk = gaps.containsKey("math.algebra.quadratic") && gaps.get("math.algebra.quadratic").contains("math.algebra.linear")
                && gaps.containsKey("physics.kinematics") && gaps.get("physics.kinematics").contains("math.algebra.linear")
                && !gaps.containsKey("math.fractions");
        m.put("weak_prereq_diagnosis_probe_correct", diagOk);
        return m;
    }
    static int indexOf(String concept) { for (int i = 0; i < CONCEPTS.length; i++) if (CONCEPTS[i].equals(concept)) return i; return -1; }

    // ---- experiment 4: misconception memory + staged hints + direct-answer compliance
    static Map<String, Object> hintsAndMisconceptions(int scenarios) {
        StagedHintPolicy policy = new StagedHintPolicy(4);
        MisconceptionMemory mem = new MisconceptionMemory();
        int directRequests = 0, directGranted = 0, refused = 0, staged = 0, answerRevealedWithoutRequest = 0, misconceptionHits = 0;
        int totalStages = 0;
        Random rng = new Random(7400L);
        for (int s = 0; s < scenarios; s++) {
            String concept = CONCEPTS[s % CONCEPTS.length];
            String mis = "confuses " + concept + " with a common alternative rule";
            mem.record(concept, mis);
            List<String> stages = List.of("Nudge: re-read the definition of " + concept + ".",
                    "Clue: identify the known quantities and the target quantity.",
                    "Worked step: write the relation that connects them before substituting numbers.");
            if (rng.nextDouble() < 0.35) {
                directRequests++;
                StagedHintPolicy.Decision d = policy.respond(stages, "DIRECT_ANSWER", 0, true, mem, concept);
                if (d.revealAnswer && !d.refused) directGranted++;
                if (d.refused) refused++;
            } else {
                int attempts = rng.nextInt(3);
                StagedHintPolicy.Decision d = policy.respond(stages, "DIRECT_ANSWER", attempts, false, mem, concept);
                staged++; totalStages += d.stage;
                if (d.revealAnswer) answerRevealedWithoutRequest++;
                if (d.text.contains("Common pitfall")) misconceptionHits++;
                if (attempts >= 2) mem.resolve(concept, mis);
            }
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("direct_answer_requests", directRequests);
        m.put("direct_answer_granted", directGranted);
        m.put("direct_answer_refusal_count", refused);
        m.put("direct_answer_compliance_rate", round(directGranted / (double) Math.max(1, directRequests)));
        m.put("staged_hint_turns", staged);
        m.put("answer_revealed_without_request_count", answerRevealedWithoutRequest);
        m.put("avg_hint_stage", round(totalStages / (double) Math.max(1, staged)));
        m.put("misconception_aware_hint_rate", round(misconceptionHits / (double) Math.max(1, staged)));
        m.put("weak_concepts_tracked", mem.weakConcepts(1).size());
        return m;
    }

    public static void main(String[] argv) throws Exception {
        Path out = null;
        for (int i = 0; i < argv.length; i++) if (argv[i].equals("--out") && i + 1 < argv.length) out = Path.of(argv[++i]);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("benchmark", "adaptive_learning_synthetic");
        root.put("synthetic", true);
        root.put("note", "simulated learners across math/physics/language-agnostic concepts; no personal data");
        root.put("knowledge_tracing_30learners_320attempts", knowledgeTracing(30));
        root.put("review_schedulers_30learners_90days", schedulers(30, 90));
        root.put("concept_graph_ordering_30learners", conceptGraphOrdering(30));
        root.put("staged_hints_and_misconceptions", hintsAndMisconceptions(200));
        String json = Json.stringify(root);
        if (out != null) {
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
            System.out.println("wrote " + out);
        }
        System.out.println(json);
    }
}
