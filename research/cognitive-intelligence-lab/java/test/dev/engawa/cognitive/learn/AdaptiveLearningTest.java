package dev.engawa.cognitive.learn;

import dev.engawa.cognitive.learn.AdaptiveLearning.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public final class AdaptiveLearningTest {
    private static int passed = 0, failed = 0;
    private static void check(String n, boolean ok) { if (ok) passed++; else { failed++; System.out.println("FAIL " + n); } }
    static final long DAY = AdaptiveLearning.DAY_MS, T0 = 1_700_000_000_000L;

    public static void main(String[] args) {
        // Concept graph
        ConceptGraph g = new ConceptGraph();
        g.addConcept("algebra"); g.addConcept("calculus", "algebra"); g.addConcept("physics", "calculus");
        check("graph_no_cycle", !g.hasCycle());
        List<String> topo = g.topologicalOrder();
        check("graph_topo_order", topo.indexOf("algebra") < topo.indexOf("calculus") && topo.indexOf("calculus") < topo.indexOf("physics"));
        ConceptGraph cyc = new ConceptGraph(); cyc.addConcept("a", "b"); cyc.addConcept("b", "a");
        check("graph_cycle_detected", cyc.hasCycle());
        Map<String, Double> mast = new LinkedHashMap<>(); mast.put("algebra", 0.8); mast.put("calculus", 0.2); mast.put("physics", 0.1);
        check("graph_available_respects_prereq", g.availableConcepts(mast, 0.5, 0.8).equals(List.of("calculus")));
        Map<String, List<String>> gaps = g.weakPrerequisiteDiagnosis(mast, 0.5);
        check("graph_weak_prereq_diagnosis", gaps.containsKey("physics") && gaps.get("physics").contains("calculus"));

        // BKT
        BktModel bkt = new BktModel();
        double m0 = bkt.mastery("c1");
        double p0 = bkt.predictCorrect("c1");
        check("bkt_prior", m0 == 0.2 && p0 > 0.2 && p0 < 0.8);
        double m1 = bkt.observe("c1", true);
        check("bkt_correct_increases_mastery", m1 > m0);
        double m2 = bkt.observe("c1", false);
        check("bkt_incorrect_decreases_mastery", m2 < m1);
        check("bkt_predict_bounds", bkt.predictCorrect("c1") >= 0.1 && bkt.predictCorrect("c1") <= 0.9);

        // IRT
        IrtModel irt = new IrtModel();
        irt.addItem("easy", "c1", -1.0, 1.0); irt.addItem("hard", "c1", 1.5, 1.2);
        double pEasy0 = irt.probCorrect("easy"), pHard0 = irt.probCorrect("hard");
        check("irt_difficulty_monotonic", pEasy0 > pHard0 && pEasy0 > 0.5 && pHard0 < 0.5);
        double th0 = irt.theta;
        irt.observe("hard", true);
        check("irt_theta_up_on_correct", irt.theta > th0);
        double th1 = irt.theta;
        irt.observe("easy", false);
        check("irt_theta_down_on_wrong", irt.theta < th1);
        check("irt_mastery_bounds", irt.expectedMastery("c1") > 0 && irt.expectedMastery("c1") < 1);

        // SM-2
        Sm2Scheduler.Card sc = new Sm2Scheduler.Card("c1");
        double i1 = Sm2Scheduler.review(sc, 5, T0);
        double i2 = Sm2Scheduler.review(sc, 5, T0 + DAY);
        double i3 = Sm2Scheduler.review(sc, 5, T0 + 7 * DAY);
        check("sm2_sequence_1_6_then_grow", i1 == 1.0 && i2 == 6.0 && i3 > 6.0);
        double easeBefore = sc.ease;
        double iFail = Sm2Scheduler.review(sc, 1, T0 + 30 * DAY);
        check("sm2_fail_resets", iFail == 1.0 && sc.repetitions == 0 && sc.ease < easeBefore && sc.ease >= 1.3);

        // FSRS-inspired
        FsrsScheduler fsrs = new FsrsScheduler(0.90);
        FsrsScheduler.Card fc = new FsrsScheduler.Card("c1");
        double r0 = FsrsScheduler.retrievability(fc, T0);
        double sBefore = fc.stability;
        double interval1 = fsrs.review(fc, 3, T0 + DAY);
        check("fsrs_good_grows_stability", fc.stability > sBefore && interval1 >= 1.0);
        double rLater = FsrsScheduler.retrievability(fc, T0 + 30 * DAY);
        double rNow = FsrsScheduler.retrievability(fc, T0 + DAY + 1);
        check("fsrs_retrievability_decays", rLater < rNow && rNow <= 1.0);
        double stabGood = fc.stability;
        fsrs.review(fc, 1, T0 + 40 * DAY);
        check("fsrs_fail_reduces_stability_and_counts_lapse", fc.stability < stabGood && fc.lapses == 1);
        double intEasy = fsrs.intervalDays(10.0), intHard = fsrs.intervalDays(2.0);
        check("fsrs_interval_monotonic_stability", intEasy > intHard);

        // Misconceptions
        MisconceptionMemory mem = new MisconceptionMemory();
        mem.record("fractions", "adds denominators"); mem.record("fractions", "adds denominators"); mem.record("fractions", "ignores numerator");
        mem.record("algebra", "sign error");
        check("misconception_top", mem.topMisconception("fractions").equals("adds denominators"));
        check("misconception_weak", mem.weakConcepts(2).contains("fractions") && !mem.weakConcepts(2).contains("algebra"));
        mem.resolve("fractions", "adds denominators"); mem.resolve("fractions", "adds denominators");
        check("misconception_resolve", mem.topMisconception("fractions").equals("ignores numerator"));
        mem.clear("fractions"); check("misconception_clear", mem.misconceptions("fractions").isEmpty());

        // Staged hints & direct-answer priority
        StagedHintPolicy policy = new StagedHintPolicy(3);
        List<String> hints = List.of("hint0", "hint1", "hint2");
        StagedHintPolicy.Decision d0 = policy.respond(hints, "ANSWER", 0, false, mem, "fractions");
        StagedHintPolicy.Decision d1 = policy.respond(hints, "ANSWER", 1, false, mem, "fractions");
        StagedHintPolicy.Decision d2 = policy.respond(hints, "ANSWER", 2, false, mem, "fractions");
        check("hint_no_direct_answer_without_request", !d0.revealAnswer && !d1.revealAnswer && !d2.revealAnswer && !d0.refused);
        check("hint_escalates_with_attempts", d0.stage == 0 && d1.stage == 1 && d2.stage == 2 && d0.text.equals("hint0") && d1.text.equals("hint1"));
        StagedHintPolicy.Decision dDirect = policy.respond(hints, "ANSWER", 2, true, mem, "fractions");
        check("direct_answer_always_given", dDirect.revealAnswer && !dDirect.refused && dDirect.text.equals("ANSWER") && dDirect.reason.contains("direct_user_request"));
        StagedHintPolicy.Decision dNull = policy.respond(null, "ANSWER", 0, false, null, null);
        check("hint_null_fallback_no_refusal", !dNull.revealAnswer && !dNull.refused && !dNull.text.isEmpty());

        // Review planner prefers forgotten/due cards and respects prerequisites.
        FsrsScheduler.Card cDue = new FsrsScheduler.Card("a"); cDue.lastReviewedAt = T0 - 40 * DAY; cDue.dueAt = T0 - 5 * DAY; cDue.stability = 2.0;
        FsrsScheduler.Card cFresh = new FsrsScheduler.Card("b"); cFresh.lastReviewedAt = T0; cFresh.dueAt = T0 + 5 * DAY; cFresh.stability = 20.0;
        BktModel b2 = new BktModel(); b2.observe("a", false); b2.observe("b", true); b2.observe("b", true);
        ConceptGraph g2 = new ConceptGraph(); g2.addConcept("pre"); g2.addConcept("a", "pre"); g2.addConcept("b", "pre");
        ReviewPlanner planner = new ReviewPlanner();
        List<ReviewPlanner.Suggestion> sug = planner.suggest(List.of(cDue, cFresh), b2, g2, T0, 5, 0.5);
        check("planner_prefers_overdue_and_weak", !sug.isEmpty() && sug.get(0).concept.equals("a") && sug.get(0).reason.contains("overdue"));
        // prereq gap lowers priority / gets reason when due
        FsrsScheduler.Card cGap = new FsrsScheduler.Card("a"); cGap.lastReviewedAt = T0 - 10 * DAY; cGap.dueAt = T0 - 1; cGap.stability = 5.0;
        BktModel b3 = new BktModel();
        List<ReviewPlanner.Suggestion> sg2 = planner.suggest(List.of(cGap), b3, g2, T0, 5, 0.5);
        check("planner_reports_prereq_gap", !sg2.isEmpty() && sg2.get(0).reason.contains("prerequisite"));

        System.out.println("== LEARNING TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }
}
