package dev.engawa.cognitive.narrative;

import dev.engawa.world.Json;

import java.util.ArrayList;
import java.util.List;

import static dev.engawa.cognitive.narrative.NarrativeEngine.*;

/** Dependency-free tests for the narrative engine (causal state, predictions, ablations, prefix invariance). */
public final class NarrativeTest {
    static int passed = 0, failed = 0;

    static void check(String name, boolean cond) {
        if (cond) { passed++; System.out.println("PASS " + name); }
        else { failed++; System.out.println("FAIL " + name); }
    }

    static void checkClose(String name, double a, double b, double tol) {
        check(name + " (" + a + " vs " + b + ")", Math.abs(a - b) <= tol);
    }

    static NarrativeEvent e(String id, String type, int ch) { return new NarrativeEvent(id, type, ch); }

    /** Six-chapter handcrafted story; list index 0 is chapter 1. */
    static List<List<NarrativeEvent>> story() {
        List<List<NarrativeEvent>> chs = new ArrayList<>();
        for (int i = 0; i < 6; i++) chs.add(new ArrayList<>());
        NarrativeEvent x;

        // chapter 1 (index 0)
        chs.get(0).add(e("s1", "scene", 1).text("morning at the estate"));
        x = e("m1", MYSTERY_INTRODUCED, 1); x.mysteryId = "M1"; x.text = "missing locket"; x.cues("locket", "engraving"); x.stakes = 2; chs.get(0).add(x);
        x = e("f1", FORESHADOW_PLANTED, 1); x.foreshadowId = "F1"; x.text = "cracked mirror"; x.cues("mirror"); chs.get(0).add(x);
        x = e("gA", GOAL_STATED, 1); x.goalId = "G_Aoi"; x.character = "Aoi"; x.target = "locket"; x.actionType = "find"; x.priority = 0.8; chs.get(0).add(x);
        x = e("gM", GOAL_STATED, 1); x.goalId = "G_Mio"; x.character = "Mio"; x.target = "secret"; x.actionType = "hide"; x.priority = 0.6; chs.get(0).add(x);
        x = e("cAR", CONFLICT_START, 1); x.a = "Aoi"; x.b = "Ren"; x.issue = "inheritance"; x.intensity = 0.5; chs.get(0).add(x);
        x = e("sur1", SURPRISE, 1); x.surprise = 0.4; x.stakes = 0.3; chs.get(0).add(x);

        // chapter 2 (index 1)
        x = e("cue1", MYSTERY_CUE, 2); x.mysteryId = "M1"; x.polarity = "refute"; x.strength = 1.0; x.cues("rumor"); chs.get(1).add(x);
        x = e("act1", ACTION, 2); x.character = "Aoi"; x.actionType = "search"; x.target = "attic"; chs.get(1).add(x);
        x = e("fesc", CONFLICT_ESCALATE, 2); x.a = "Aoi"; x.b = "Ren"; x.intensity = 0.8; chs.get(1).add(x);
        x = e("sur2", SURPRISE, 2); x.surprise = 0.2; x.stakes = 0.2; chs.get(1).add(x);

        // chapter 3 (index 2)
        x = e("cue2", MYSTERY_CUE, 3); x.mysteryId = "M1"; x.polarity = "support"; x.strength = 1.0; x.cues("locket"); chs.get(2).add(x);
        x = e("pay1", MYSTERY_PAYOFF, 3); x.cues("locket"); x.text = "locket found in the attic"; chs.get(2).add(x);
        x = e("fpay1", FORESHADOW_PAYOFF, 3); x.cues("mirror"); x.text = "mirror reveals the hiding place"; chs.get(2).add(x);
        x = e("gblock", GOAL_BLOCKED, 3); x.goalId = "G_Aoi"; x.by = "Mio"; chs.get(2).add(x);
        x = e("act2", ACTION, 3); x.character = "Aoi"; x.actionType = "search"; x.target = "attic"; chs.get(2).add(x);
        x = e("sur3", SURPRISE, 3); x.surprise = 0.7; x.stakes = 0.6; chs.get(2).add(x);

        // chapter 4 (index 3)
        x = e("gunblock", GOAL_UNBLOCKED, 4); x.goalId = "G_Aoi"; chs.get(3).add(x);
        x = e("gach", GOAL_ACHIEVED, 4); x.goalId = "G_Aoi"; chs.get(3).add(x);
        x = e("act3", ACTION, 4); x.character = "Mio"; x.actionType = "protect"; x.target = "secret"; chs.get(3).add(x);
        x = e("act4", ACTION, 4); x.character = "Mio"; x.actionType = "protect"; x.target = "secret"; chs.get(3).add(x);
        x = e("f2p", FORESHADOW_PLANTED, 4); x.foreshadowId = "F2"; x.cues("key"); x.text = "old key"; chs.get(3).add(x);
        x = e("sur4", SURPRISE, 4); x.surprise = 0.3; x.stakes = 0.2; chs.get(3).add(x);

        // chapter 5 (index 4)
        x = e("m2", MYSTERY_INTRODUCED, 5); x.mysteryId = "M2"; x.cues("letter"); x.stakes = 1; x.text = "unsigned letter"; chs.get(4).add(x);
        x = e("crev", CONFLICT_RESOLVED_EVENT, 5); x.a = "Aoi"; x.b = "Ren"; x.resolution = "truce"; chs.get(4).add(x);
        x = e("gabl", GOAL_ABANDONED, 5); x.goalId = "G_Mio"; chs.get(4).add(x);
        x = e("sur5", SURPRISE, 5); x.surprise = 0.1; x.stakes = 0.1; chs.get(4).add(x);

        // chapter 6 (index 5)
        chs.get(5).add(e("s6", "scene", 6).text("quiet epilogue"));
        x = e("f2echo", FORESHADOW_ECHO, 6); x.foreshadowId = "F2"; x.cues("key"); chs.get(5).add(x);
        x = e("cueM2", MYSTERY_CUE, 6); x.mysteryId = "M2"; x.polarity = "support"; x.cues("letter"); chs.get(5).add(x);
        return chs;
    }

    static NarrativeEngine run(NarrativeConfig cfg, int upTo) {
        NarrativeEngine eng = new NarrativeEngine(cfg);
        List<List<NarrativeEvent>> chs = story();
        for (int i = 1; i <= upTo; i++) {
            eng.beginChapter(i);
            for (NarrativeEvent ev : chs.get(i - 1)) eng.observe(ev);
            eng.endChapter();
        }
        return eng;
    }

    static void testForeshadowAndMystery(NarrativeEngine full) {
        Mystery m1 = null, m2 = null;
        for (Mystery m : full.mysteries()) { if (m.id.equals("M1")) m1 = m; if (m.id.equals("M2")) m2 = m; }
        check("mystery_m1_resolved_by_cue_overlap", m1 != null && m1.resolved && m1.resolvedChapter == 3
                && "pay1".equals(m1.payoffEventId) && "cue_overlap".equals(m1.matchedBy));
        check("mystery_m2_open", m2 != null && !m2.resolved);
        check("mystery_evidence_links", m1 != null && m1.cueEventIds.contains("m1") && m1.cueEventIds.contains("cue1")
                && m1.cueEventIds.contains("cue2") && m1.cueEventIds.contains("pay1"));
        Foreshadow f1 = null, f2 = null;
        for (Foreshadow f : full.foreshadows()) { if (f.id.equals("F1")) f1 = f; if (f.id.equals("F2")) f2 = f; }
        check("foreshadow_f1_resolved_by_cue_overlap", f1 != null && f1.resolved && f1.resolvedChapter == 3
                && "fpay1".equals(f1.payoffEventId) && "cue_overlap".equals(f1.matchedBy));
        check("foreshadow_f2_unresolved_with_echo", f2 != null && !f2.resolved && f2.echoes == 1);
        boolean hasMysteryLink = false, hasForeshadowLink = false;
        for (PayoffLink l : full.payoffLinks()) {
            if (l.kind.equals("mystery") && l.targetId.equals("M1") && l.payoffEventId.equals("pay1")) hasMysteryLink = true;
            if (l.kind.equals("foreshadow") && l.targetId.equals("F1") && l.payoffEventId.equals("fpay1")) hasForeshadowLink = true;
        }
        check("payoff_links_recorded", full.payoffLinks().size() == 2 && hasMysteryLink && hasForeshadowLink);
    }

    static void testGoalsAndConflicts(NarrativeEngine full) {
        Goal gA = null, gM = null, igA = null, igM = null;
        for (Goal g : full.goals()) {
            if (g.id.equals("G_Aoi")) gA = g;
            if (g.id.equals("G_Mio")) gM = g;
            if (g.id.equals("inferred:Aoi:search:attic")) igA = g;
            if (g.id.equals("inferred:Mio:protect:secret")) igM = g;
        }
        check("explicit_goal_statuses", gA != null && ACHIEVED.equals(gA.status) && gA.evidenceIds.contains("gblock")
                && gA.evidenceIds.contains("gunblock") && gA.evidenceIds.contains("gach") && gM != null && ABANDONED.equals(gM.status));
        check("inferred_goals_from_repeated_actions", igA != null && "inferred".equals(igA.kind) && ACTIVE.equals(igA.status)
                && igA.evidenceIds.contains("act1") && igA.evidenceIds.contains("act2")
                && igM != null && "inferred".equals(igM.kind) && igM.evidenceIds.contains("act3") && igM.evidenceIds.contains("act4"));
        Conflict ar = null, am = null;
        for (Conflict c : full.conflicts()) {
            if (c.key.equals("Aoi|Ren")) ar = c;
            if (c.key.equals("Aoi|Mio")) am = c;
        }
        check("explicit_conflict_status_evidence", ar != null && "explicit".equals(ar.kind) && CONFLICT_RESOLVED.equals(ar.status)
                && ar.resolvedChapter == 5 && ar.evidenceIds.contains("cAR") && ar.evidenceIds.contains("fesc") && ar.evidenceIds.contains("crev")
                && Math.abs(ar.intensity - 0.8) < 1e-9);
        check("inferred_conflict_from_goal_block", am != null && "inferred".equals(am.kind) && CONFLICT_ACTIVE.equals(am.status)
                && am.evidenceIds.contains("gblock") && am.startChapter == 3);
        check("conflict_count_exact_no_spurious", full.conflicts().size() == 2);

        // blocker that is not a known character must not create an inferred conflict
        NarrativeEngine mini = new NarrativeEngine();
        mini.beginChapter(1);
        NarrativeEvent g = e("g1", GOAL_STATED, 1); g.goalId = "G1"; g.character = "Aoi"; g.target = "harvest"; g.actionType = "finish"; g.priority = 0.6; mini.observe(g);
        NarrativeEvent b = e("b1", GOAL_BLOCKED, 1); b.goalId = "G1"; b.by = "storm"; mini.observe(b);
        NarrativeEvent a = e("a1", ACTION, 1); a.character = "Ren"; a.actionType = "search"; a.target = "barn"; mini.observe(a);
        mini.endChapter();
        check("non_character_blocker_no_conflict", mini.conflicts().isEmpty());
        check("single_action_no_inferred_goal", mini.goals().size() == 1);
        check("goal_blocked_by_circumstance_status", mini.goals().iterator().next().status.equals(BLOCKED));
    }

    static void testPredictions(NarrativeEngine full) {
        check("predictions_generated", full.predictions().size() >= 12 && full.revisionCount() == 6);
        NarrativePrediction m1First = full.prediction("pred|mystery|M1|1");
        check("prediction_made_and_revised", m1First != null && m1First.madeChapter == 1 && m1First.deadlineChapter == 3
                && HIT.equals(m1First.status) && m1First.resolvedChapter == 3 && m1First.revisions.size() == 2);
        checkClose("prediction_confidence_revised_chain", m1First == null ? -1 : m1First.currentConfidence, 0.21, 1e-9);
        checkClose("prediction_original_confidence_preserved", m1First == null ? -1 : m1First.originalConfidence, 0.26, 1e-9);
        check("prediction_revision_directions_and_evidence", m1First != null
                && m1First.revisions.get(0).after < m1First.revisions.get(0).before
                && "cue1".equals(m1First.revisions.get(0).evidenceIds.get(0))
                && m1First.revisions.get(1).after > m1First.revisions.get(1).before
                && "cue2".equals(m1First.revisions.get(1).evidenceIds.get(0))
                && m1First.refutingEvidence.contains("cue1") && m1First.supportingEvidence.contains("cue2"));
        checkClose("prediction_final_brier", m1First == null ? -1 : m1First.finalBrier, (0.21 - 1) * (0.21 - 1), 1e-9);
        checkClose("prediction_original_brier_retained", m1First == null ? -1 : m1First.originalBrier, (0.26 - 1) * (0.26 - 1), 1e-9);

        NarrativePrediction gAFirst = full.prediction("pred|goal|G_Aoi|1");
        check("prediction_deadline_miss", gAFirst != null && MISS.equals(gAFirst.status) && gAFirst.resolvedChapter == 3
                && gAFirst.revisions.size() == 1 && gAFirst.revisions.get(0).after < gAFirst.revisions.get(0).before
                && gAFirst.refutingEvidence.contains("gblock"));
        checkClose("prediction_miss_final_brier", gAFirst == null ? -1 : gAFirst.finalBrier, 0.144 * 0.144, 1e-9);
        NarrativePrediction gAHit = full.prediction("pred|goal|G_Aoi|3");
        check("prediction_goal_hit_on_achievement", gAHit != null && HIT.equals(gAHit.status) && gAHit.resolvedChapter == 4);

        NarrativePrediction cFirst = full.prediction("pred|conflict|Aoi|Ren|1");
        check("prediction_conflict_escalation_refutes_miss", cFirst != null && MISS.equals(cFirst.status)
                && cFirst.revisions.size() == 1 && cFirst.revisions.get(0).evidenceIds.contains("fesc"));
        NarrativePrediction cSecond = full.prediction("pred|conflict|Aoi|Ren|3");
        check("prediction_conflict_resolution_hits", cSecond != null && HIT.equals(cSecond.status) && cSecond.resolvedChapter == 5);

        NarrativePrediction m2Pred = full.prediction("pred|mystery|M2|5");
        check("prediction_open_and_support_revision", m2Pred != null && OPEN.equals(m2Pred.status)
                && m2Pred.revisions.size() == 1 && m2Pred.currentConfidence > m2Pred.originalConfidence
                && Double.isNaN(m2Pred.finalBrier));

        int open = 0, hit = 0, miss = 0;
        boolean brierOk = true;
        for (NarrativePrediction p : full.predictions()) {
            if (OPEN.equals(p.status)) open++;
            else if (HIT.equals(p.status)) hit++;
            else if (MISS.equals(p.status)) miss++;
            if (!OPEN.equals(p.status) && !near(p.finalBrier, Math.pow(p.currentConfidence - (HIT.equals(p.status) ? 1 : 0), 2))) brierOk = false;
        }
        check("prediction_brier_consistent_all", brierOk);
        check("prediction_status_mix", open >= 2 && hit == 3 && miss >= 3);

        // Ablation: predictions are still scored, but no evidence-linked revisions / no prediction evidence.
        NarrativeEngine noRev = new NarrativeEngine(NarrativeConfig.forVariant("no_evidence_linked_prediction_revision"));
        noRev.process(story());
        NarrativePrediction nrM1 = noRev.prediction("pred|mystery|M1|1");
        check("no_revision_ablation_no_revisions", noRev.revisionCount() == 0 && nrM1 != null
                && nrM1.revisions.isEmpty() && nrM1.currentConfidence == nrM1.originalConfidence
                && nrM1.supportingEvidence.isEmpty() && nrM1.refutingEvidence.isEmpty());
        check("no_revision_ablation_still_scores_outcomes", nrM1 != null && HIT.equals(nrM1.status)
                && near(nrM1.finalBrier, (0.26 - 1) * (0.26 - 1)));
        check("no_revision_ablation_prediction_count_equal", noRev.predictions().size() == full.predictions().size());
    }

    static boolean near(double a, double b) { return Math.abs(a - b) <= 1e-9; }

    static void testTension(NarrativeEngine full) {
        List<Double> ts = full.tensionSeries();
        check("tension_per_chapter", ts.size() == 6 && full.tensionAt(1) > 0.1 && full.tensionAt(3) > full.tensionAt(1)
                && full.tensionAt(3) > full.tensionAt(6));
        boolean inRange = true;
        for (double v : ts) if (v < 0.0 || v > 1.0 || Double.isNaN(v)) inRange = false;
        check("tension_bounded", inRange);

        NarrativeEngine noTension = new NarrativeEngine(NarrativeConfig.forVariant("no_tension_model"));
        noTension.process(story());
        boolean allZero = true;
        for (double v : noTension.tensionSeries()) if (v != 0.0) allZero = false;
        check("no_tension_ablation_zero", allZero && noTension.tensionSeries().size() == 6);

        NarrativeEngine noFore = new NarrativeEngine(NarrativeConfig.forVariant("no_foreshadow_tracker"));
        noFore.process(story());
        check("no_foreshadow_ablation_state", noFore.mysteries().isEmpty() && noFore.foreshadows().isEmpty()
                && noFore.payoffLinks().isEmpty() && noFore.goals().size() == 4 && noFore.conflicts().size() == 2);
        boolean noMysteryPred = true, hasGoalPred = false;
        for (NarrativePrediction p : noFore.predictions()) {
            if (p.kind.equals("mystery")) noMysteryPred = false;
            if (p.kind.equals("goal")) hasGoalPred = true;
        }
        check("no_foreshadow_ablation_predictions", noMysteryPred && hasGoalPred);
        check("no_foreshadow_ablation_tension_changes", Math.abs(noFore.tensionAt(1) - full.tensionAt(1)) > 1e-6);

        NarrativeEngine noGoal = new NarrativeEngine(NarrativeConfig.forVariant("no_goal_conflict_tracker"));
        noGoal.process(story());
        check("no_goal_conflict_ablation_state", noGoal.goals().isEmpty() && noGoal.conflicts().isEmpty()
                && noGoal.mysteries().size() == 2 && noGoal.payoffLinks().size() == 2);
        boolean onlyMysteryPred = true;
        for (NarrativePrediction p : noGoal.predictions()) if (!p.kind.equals("mystery")) onlyMysteryPred = false;
        check("no_goal_conflict_ablation_predictions", onlyMysteryPred && !noGoal.predictions().isEmpty());
        check("no_goal_conflict_ablation_tension_changes", Math.abs(noGoal.tensionAt(3) - full.tensionAt(3)) > 1e-6);
    }

    static void testPrefixInvariance(NarrativeEngine full) {
        int mismatches = 0;
        List<List<NarrativeEvent>> chs = story();
        for (int k = 1; k <= 6; k++) {
            NarrativeEngine prefix = new NarrativeEngine();
            for (int i = 1; i <= k; i++) {
                prefix.beginChapter(i);
                for (NarrativeEvent ev : chs.get(i - 1)) prefix.observe(ev);
                prefix.endChapter();
            }
            String a = Json.stringify(prefix.snapshot());
            String b = Json.stringify(full.chapterSnapshot(k));
            if (!a.equals(b)) mismatches++;
        }
        check("causal_prefix_invariance_all_chapters", mismatches == 0);
        check("prefix_invariance_k3_explicit", Json.stringify(run(new NarrativeConfig(), 3).snapshot())
                .equals(Json.stringify(full.chapterSnapshot(3))));
        check("prefix_invariance_k1_no_future_predictions", run(new NarrativeConfig(), 1).predictions().size() == 4
                && full.chapterSnapshot(1).toString().contains("M1"));

        // Changing later chapters must not change earlier tension or predictions.
        List<Double> first4 = full.tensionSeries().subList(0, 4);
        NarrativeEngine altered = new NarrativeEngine();
        for (int i = 1; i <= 4; i++) {
            altered.beginChapter(i);
            for (NarrativeEvent ev : chs.get(i - 1)) altered.observe(ev);
            altered.endChapter();
        }
        altered.beginChapter(5);
        NarrativeEvent alt = e("alt5", SURPRISE, 5); alt.surprise = 1.0; alt.stakes = 1.0; altered.observe(alt);
        NarrativeEvent altM = e("altM", MYSTERY_INTRODUCED, 5); altM.mysteryId = "M9"; altM.cues("ghost"); altered.observe(altM);
        altered.endChapter();
        boolean same = true;
        for (int i = 0; i < 4; i++) if (Math.abs(altered.tensionSeries().get(i) - first4.get(i)) > 1e-12) same = false;
        check("future_chapters_do_not_change_past_tension", same);
        check("future_chapters_do_not_change_past_snapshot",
                Json.stringify(altered.chapterSnapshot(4)).equals(Json.stringify(full.chapterSnapshot(4))));
    }

    static void testGuards() {
        NarrativeEngine eng = new NarrativeEngine();
        eng.beginChapter(1);
        NarrativeEvent ev = e("x", "scene", 2);
        boolean threw = false;
        try { eng.observe(ev); } catch (IllegalArgumentException ex) { threw = true; }
        check("wrong_chapter_event_rejected", threw);
        boolean orderThrew = false;
        try { eng.beginChapter(3); } catch (IllegalArgumentException ex) { orderThrew = true; }
        check("chapter_order_enforced", orderThrew);
        NarrativeEvent a = e("dup", MYSTERY_INTRODUCED, 1); a.mysteryId = "M1"; a.stakes = 1; eng.observe(a);
        NarrativeEvent b = e("dup", MYSTERY_INTRODUCED, 1); b.mysteryId = "M2"; b.stakes = 1; eng.observe(b);
        check("duplicate_event_id_ignored", eng.mysteries().size() == 1 && eng.mysteries().iterator().next().id.equals("M1"));
    }

    public static void main(String[] args) {
        NarrativeEngine full = new NarrativeEngine();
        full.process(story());
        testForeshadowAndMystery(full);
        testGoalsAndConflicts(full);
        testPredictions(full);
        testTension(full);
        testPrefixInvariance(full);
        testGuards();
        System.out.println("== NARRATIVE TESTS passed=" + passed + " failed=" + failed + " ==");
    }
}
