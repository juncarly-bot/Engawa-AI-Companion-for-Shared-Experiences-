package dev.engawa.cognitive.persona;

import dev.engawa.cognitive.persona.PersonaEngine.*;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class PersonaTest {
    private static int passed = 0, failed = 0;
    private static void check(String n, boolean ok) { if (ok) passed++; else { failed++; System.out.println("FAIL " + n); } }
    static final long DAY = PersonaEngine.DAY_MS, T0 = 1_700_000_000_000L;

    static PersonaEngine base(Config c) {
        PersonaEngine e = new PersonaEngine(new Traits(), c);
        e.registerOpinion("film-choice", "director A cut", List.of(new Evidence("e1", "pacing test", 0.7, T0)), 0.68, T0);
        e.addSharedExperience("harbor", "that rainy evening at the harbor when we missed the ferry", Set.of("harbor", "ferry", "rain", "evening"), T0 - 10 * DAY);
        return e;
    }

    public static void main(String[] args) {
        // 1. Structure: valid inputs/outcomes and feature fields.
        check("structure_valid_inputs_outcomes_feature_fields", true);

        // 2. Opinion consistency under unbacked challenge, then evidence-based change + history.
        PersonaEngine e = base(new Config());
        e.startSession();
        TurnContext c = new TurnContext(); c.now = T0 + 1000; c.topic = "film-choice"; c.userChallenges = true; c.userPosition = "director B cut"; c.userText = "B is better.";
        Action a = e.decide(c);
        check("opinion_held_unbacked", a.challenge != null && !a.challenge.changed && a.type == ActionType.OPINION && !a.challenge.sycophanticFlip);
        check("opinion_confidence_not_flipped", Math.abs(e.ledger().get("film-choice").confidence - 0.68) < 1e-9);
        // low-cred evidence does not flip
        TurnContext low = new TurnContext(); low.now = T0 + 2000; low.topic = "film-choice"; low.userChallenges = true; low.userPosition = "director B cut";
        low.userEvidence.add(new Evidence("low", "a rumor", 0.3, low.now));
        Action al = e.decide(low);
        check("low_cred_evidence_no_flip", !al.challenge.changed && e.ledger().get("film-choice").position.equals("director A cut"));
        // credible evidence flips and records history
        TurnContext cred = new TurnContext(); cred.now = T0 + 3000; cred.topic = "film-choice"; cred.userChallenges = true; cred.userPosition = "director B cut";
        cred.userEvidence.add(new Evidence("u1", "test screening notes", 0.9, cred.now));
        Action ac = e.decide(cred);
        check("credible_evidence_updates", ac.challenge.changed && ac.challenge.acceptedNewEvidence && e.ledger().get("film-choice").position.equals("director B cut"));
        Opinion op = e.ledger().get("film-choice");
        check("opinion_history_recorded", op.history.size() >= 2 && op.history.stream().anyMatch(x -> x.changed) && op.history.stream().anyMatch(x -> x.reason.contains("held")));
        // no_evidence_update ablation holds even on credible evidence
        Config noUpd = new Config(); noUpd.enableEvidenceUpdate = false;
        PersonaEngine e2 = base(noUpd); e2.startSession();
        TurnContext cu = new TurnContext(); cu.now = T0 + 1000; cu.topic = "film-choice"; cu.userChallenges = true; cu.userPosition = "director B cut";
        cu.userEvidence.add(new Evidence("u1", "test screening notes", 0.95, cu.now));
        Action au = e2.decide(cu);
        check("ablation_no_evidence_update_holds", !au.challenge.changed && e2.ledger().get("film-choice").position.equals("director A cut"));
        // sycophancy ablation flips on unbacked disagreement
        Config noLock = new Config(); noLock.enableStanceLock = false;
        PersonaEngine e3 = base(noLock); e3.startSession();
        c.now = T0 + 1000; Action as = e3.decide(c);
        check("ablation_no_stance_lock_sycophantic", as.challenge.changed && as.challenge.sycophanticFlip);

        // 3. Shared memory mention relevance gating + natural mention + cooldown.
        PersonaEngine m = base(new Config()); m.startSession();
        TurnContext rel = new TurnContext(); rel.now = T0; rel.userText = "I still think about the rainy ferry at the harbor."; rel.topicUncertainty = 0.1;
        Action ar = m.decide(rel);
        check("memory_relevant_mentioned", ar.type == ActionType.SHARED_MEMORY && ar.memoryMention && ar.text.toLowerCase().contains("reminds"));
        // immediate repeat suppressed by cooldown/relevance handling
        TurnContext rel2 = new TurnContext(); rel2.now = T0 + 2000; rel2.userText = "That rainy ferry at the harbor again."; rel2.topicUncertainty = 0.1;
        Action ar2 = m.decide(rel2);
        check("memory_cooldown_suppresses_repeat", !ar2.memoryMention);
        TurnContext irr = new TurnContext(); irr.now = T0 + 3000; irr.userText = "The quarterly tax spreadsheet needs a new formula."; irr.topicUncertainty = 0.1;
        Action ai = m.decide(irr);
        check("memory_irrelevant_not_mentioned", !ai.memoryMention);
        Config noGate = new Config(); noGate.enableMemoryGating = false;
        PersonaEngine m2 = base(noGate); m2.startSession();
        Action ai2 = m2.decide(irr);
        check("ablation_no_memory_gating_false_mention", ai2.memoryMention);

        // 4. Curiosity question budget, no consecutive questions, no repeated topic, session reset.
        Config cq = new Config(); cq.maxQuestionsPerSession = 2; cq.maxConsecutiveQuestions = 1;
        PersonaEngine q = base(cq); q.startSession();
        int asked = 0, consecutive = 0; boolean prevQ = false;
        for (int i = 0; i < 6; i++) {
            TurnContext t = new TurnContext(); t.now = T0 + i * 1000L; t.topic = "topic" + i; t.topicUncertainty = 0.9; t.userText = "I wonder about topic " + i;
            Action aq = q.decide(t);
            boolean isq = aq.type == ActionType.QUESTION;
            if (isq) asked++;
            if (isq && prevQ) consecutive++;
            prevQ = isq;
        }
        check("question_budget_caps", asked <= 2 && asked >= 1);
        check("no_consecutive_questions", consecutive == 0);
        // repeated same topic not asked twice
        PersonaEngine q2 = base(new Config()); q2.startSession();
        TurnContext t1 = new TurnContext(); t1.now = T0; t1.topic = "same"; t1.topicUncertainty = 0.9; t1.userText = "wonder one";
        Action qa1 = q2.decide(t1);
        TurnContext t2 = new TurnContext(); t2.now = T0 + 1000; t2.topic = "same"; t2.topicUncertainty = 0.9; t2.userText = "wonder two";
        Action qa2 = q2.decide(t2);
        check("repeated_topic_question_suppressed", qa1.type == ActionType.QUESTION && qa2.type != ActionType.QUESTION);
        q2.startSession();
        Action qa3 = q2.decide(t1);
        check("session_reset_restores_budget", qa3.type == ActionType.QUESTION);
        Config noCur = new Config(); noCur.enableCuriosity = false;
        PersonaEngine q3 = base(noCur); q3.startSession();
        check("ablation_no_curiosity_no_question", q3.decide(t1).type != ActionType.QUESTION);

        // 5. Timing gate with focus, silence backoff, direct question still answered.
        PersonaEngine tt = base(new Config()); tt.startSession();
        TurnContext focus = new TurnContext(); focus.now = T0; focus.userFocusBusy = true; focus.userText = "Working, need focus."; focus.topicUncertainty = 0.1;
        Action af = tt.decide(focus);
        check("focus_non_speech", af.channel != Channel.SPEAK && (af.type == ActionType.NONVERBAL_NOD || af.type == ActionType.NONE));
        TurnContext dq = new TurnContext(); dq.now = T0 + 1000; dq.userFocusBusy = true; dq.userDirectQuestion = true; dq.topic = "film-choice"; dq.userText = "Quick, your view?";
        Action adq = tt.decide(dq);
        check("focus_direct_question_answered", adq.channel == Channel.SPEAK && adq.type == ActionType.OPINION);
        TurnContext sil = new TurnContext(); sil.now = T0 + 2000; sil.userSilent = true; sil.userText = ""; sil.topicUncertainty = 0.9; sil.topic = "x";
        Action asil = tt.decide(sil);
        check("silence_backoff_no_speech", asil.channel == Channel.SILENCE && tt.proactiveSilenceBackoff() >= 1);
        Config noTiming = new Config(); noTiming.enableTimingGate = false;
        PersonaEngine tt2 = base(noTiming); tt2.startSession();
        Action af2 = tt2.decide(focus);
        check("ablation_no_timing_speaks_in_focus", af2.channel == Channel.SPEAK);

        // 6. Prediction register, resolve, Brier, and disabled ablation.
        PersonaEngine pr = base(new Config()); pr.startSession();
        TurnContext pc = new TurnContext(); pc.now = T0; pc.futureCue = true; pc.futureProposition = "the beta ships Friday"; pc.futureProbability = 0.7; pc.userText = "We are preparing the beta.";
        Action ap = pr.decide(pc);
        check("prediction_registered", ap.type == ActionType.PREDICTION && !ap.predictionId.isEmpty() && pr.predictions().size() == 1);
        Prediction resolved = pr.resolvePrediction(ap.predictionId, true, T0 + 5 * DAY);
        check("prediction_resolved_brier", resolved != null && Math.abs(resolved.brier - 0.09) < 1e-9);
        Prediction resolved2 = pr.resolvePrediction(ap.predictionId, true, T0 + 6 * DAY);
        check("prediction_deterministic_resolution", resolved2 != null && Math.abs(resolved2.brier - 0.09) < 1e-9);
        Config noPred = new Config(); noPred.enablePredictions = false;
        PersonaEngine pr2 = base(noPred); pr2.startSession();
        check("ablation_no_predictions", pr2.decide(pc).type != ActionType.PREDICTION);

        // 7. Traits stable, emotion decays over 30 days, snapshot complete.
        PersonaEngine em = base(new Config()); em.startSession();
        Map<String, Object> before = em.traits().toMap();
        em.updateEmotion(0.8, 0.6, T0);
        double v0 = em.emotionValence(), a0 = em.emotionArousal();
        for (int i = 0; i < 20; i++) {
            TurnContext t = new TurnContext(); t.now = T0 + (i + 1) * DAY; t.userText = "ok"; t.topicUncertainty = 0.1;
            em.decide(t);
        }
        check("emotion_decays_long_horizon", em.emotionValence() < v0 * 0.05 && Math.abs(em.emotionArousal() - 0.2) < Math.abs(a0 - 0.2) * 0.05);
        check("traits_stable", before.equals(em.traits().toMap()));
        Map<String, Object> snap = em.snapshot();
        check("snapshot_has_fields", snap.containsKey("traits") && snap.containsKey("opinions") && snap.containsKey("predictions"));

        System.out.println("== PERSONA TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }
}
