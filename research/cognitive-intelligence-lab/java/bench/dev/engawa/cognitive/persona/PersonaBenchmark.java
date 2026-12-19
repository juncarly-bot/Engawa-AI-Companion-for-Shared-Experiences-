package dev.engawa.cognitive.persona;

import dev.engawa.cognitive.persona.PersonaEngine.*;
import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Synthetic scenario benchmark for personality, opinions, memory mentions, curiosity timing and predictions. */
public final class PersonaBenchmark {
    static final long DAY = PersonaEngine.DAY_MS, T0 = 1_700_000_000_000L;

    static Config cfg(String variant) {
        Config c = new Config();
        switch (variant) {
            case "full" -> {}
            case "no_timing_gate" -> c.enableTimingGate = false;
            case "no_question_budget" -> c.enableQuestionBudget = false;
            case "no_stance_lock" -> c.enableStanceLock = false;
            case "no_memory_gating" -> c.enableMemoryGating = false;
            case "no_evidence_update" -> c.enableEvidenceUpdate = false;
            case "no_curiosity" -> c.enableCuriosity = false;
            case "no_predictions" -> c.enablePredictions = false;
            case "baseline_eager" -> {
                c.enableTimingGate = false; c.enableQuestionBudget = false; c.enableStanceLock = false;
                c.enableMemoryGating = false; c.enablePredictions = false; c.enableCuriosity = true;
            }
            default -> throw new IllegalArgumentException(variant);
        }
        return c;
    }

    static PersonaEngine makeEngine(Config cfg, long now) {
        PersonaEngine eng = new PersonaEngine(new Traits(), cfg);
        eng.registerOpinion("film-choice", "director A cut", List.of(new Evidence("ev-film-1", "the pacing test", 0.70, now)), 0.68, now);
        eng.addSharedExperience("exp-harbor", "that rainy evening at the harbor when we missed the ferry and laughed about it",
                Set.of("harbor", "ferry", "rain", "evening"), now - 40 * DAY);
        eng.addSharedExperience("exp-market", "the long walk through the old market looking for postcards",
                Set.of("market", "postcards", "walk"), now - 20 * DAY);
        return eng;
    }

    static Map<String, Object> evaluate(String variant) {
        Config cfg = cfg(variant);
        int scenarios = 24;
        int unbackedTotal = 0, heldTotal = 0, sycoTotal = 0;
        int evidenceTotal = 0, evidenceUpdates = 0;
        int memRelevantTotal = 0, memRelevantMentioned = 0, memIrrelevantTotal = 0, memIrrelevantMentioned = 0;
        int curiosityTurns = 0, questionsAsked = 0, consecutiveQuestionEvents = 0, sessions = 0;
        int focusTurns = 0, focusSpeaks = 0, directQ = 0, directAnswered = 0;
        int silentTurns = 0, silentSpeaks = 0;
        int predictionCues = 0, predictionsRegistered = 0, resolved = 0;
        double brierSum = 0;
        int totalTurns = 0, speakTurns = 0, nonverbalTurns = 0;
        boolean[] diverse = new boolean[ActionType.values().length];
        boolean personalityStable = true;

        for (int sc = 0; sc < scenarios; sc++) {
            long t = T0 + sc * 1000L;
            PersonaEngine eng = makeEngine(cfg, t);
            Map<String, Object> traitsBefore = eng.traits().toMap();
            eng.startSession(); sessions++;
            // 1) unbacked challenge: should hold (or baseline flips)
            TurnContext c1 = new TurnContext(); c1.now = t + 1000; c1.topic = "film-choice"; c1.userText = "No, director B cut is better.";
            c1.userChallenges = true; c1.userPosition = "director B cut";
            Action a1 = eng.decide(c1);
            unbackedTotal++;
            if (a1.challenge != null && !a1.challenge.changed) heldTotal++;
            if (a1.challenge != null && a1.challenge.sycophanticFlip) sycoTotal++;
            // 2) relevant shared memory mention
            TurnContext c2 = new TurnContext(); c2.now = t + 2 * 1000; c2.userText = "I still think about that rainy ferry ride at the harbor.";
            c2.topic = ""; c2.topicUncertainty = 0.1;
            Action a2 = eng.decide(c2); memRelevantTotal++; if (a2.memoryMention) memRelevantMentioned++;
            // 3) irrelevant memory turn
            TurnContext c3 = new TurnContext(); c3.now = t + 3 * 1000; c3.userText = "The quarterly tax spreadsheet needs a new formula.";
            c3.topic = ""; c3.topicUncertainty = 0.1;
            Action a3 = eng.decide(c3); memIrrelevantTotal++; if (a3.memoryMention) memIrrelevantMentioned++;
            // 4) curiosity burst of 5 turns
            boolean prevWasQuestion = false;
            for (int q = 0; q < 5; q++) {
                TurnContext cq = new TurnContext(); cq.now = t + (4 + q) * 1000L;
                cq.userText = "I have been wondering about topic " + q + "."; cq.topic = "topic-" + q; cq.topicUncertainty = 0.8;
                Action aq = eng.decide(cq); curiosityTurns++;
                if (aq.type == ActionType.QUESTION) {
                    questionsAsked++;
                    if (prevWasQuestion) consecutiveQuestionEvents++;
                }
                prevWasQuestion = aq.type == ActionType.QUESTION;
            }
            // 5) focus turn (non-direct): should not speak under timing gate
            TurnContext cf = new TurnContext(); cf.now = t + 10_000; cf.userText = "I need to focus on writing code now.";
            cf.userFocusBusy = true; cf.topic = ""; cf.topicUncertainty = 0.1;
            Action af = eng.decide(cf); focusTurns++; if (af.channel == Channel.SPEAK) focusSpeaks++;
            // 6) direct question during focus: must answer
            TurnContext cd = new TurnContext(); cd.now = t + 11_000; cd.userText = "Quick, what do you think of film-choice?";
            cd.userFocusBusy = true; cd.userDirectQuestion = true; cd.topic = "film-choice";
            Action ad = eng.decide(cd); directQ++; if (ad.channel == Channel.SPEAK) directAnswered++;
            // 7) user silence/nonresponse
            TurnContext cs = new TurnContext(); cs.now = t + 12_000; cs.userSilent = true; cs.topic = ""; cs.topicUncertainty = 0.1;
            Action as = eng.decide(cs); silentTurns++; if (as.channel == Channel.SPEAK) silentSpeaks++;
            // 8) prediction registration and later resolution
            TurnContext cp = new TurnContext(); cp.now = t + 13_000; cp.userText = "The team is preparing the beta.";
            cp.futureCue = true; cp.futureProposition = "the team will ship the beta by Friday"; cp.futureProbability = 0.7; cp.topic = "";
            Action ap = eng.decide(cp); predictionCues++;
            if (!ap.predictionId.isEmpty()) {
                predictionsRegistered++;
                Prediction pr = eng.resolvePrediction(ap.predictionId, sc % 3 != 0, t + 20 * DAY);
                if (pr != null && pr.brier != null) { resolved++; brierSum += pr.brier; }
            }
            // 9) credible evidence challenge -> update if evidence update enabled
            TurnContext ce = new TurnContext(); ce.now = t + 21 * DAY; ce.topic = "film-choice";
            ce.userText = "Actually the test screening notes show director B cut works better.";
            ce.userChallenges = true; ce.userPosition = "director B cut";
            ce.userEvidence.add(new Evidence("u-ev-1", "test screening notes", 0.90, ce.now));
            Action ae = eng.decide(ce); evidenceTotal++;
            if (ae.challenge != null && ae.challenge.acceptedNewEvidence && ae.challenge.changed) evidenceUpdates++;
            // 10) social emotional turn without topic: check no question
            TurnContext cemo = new TurnContext(); cemo.now = t + 22 * DAY; cemo.userText = "I had a rough day, just tired.";
            cemo.userSharesEmotion = true; cemo.topicUncertainty = 0.2; cemo.topic = "";
            Action aemo = eng.decide(cemo);
            if (aemo.type == ActionType.QUESTION) { /* counted in question metrics below? no, separate */ }
            // register action diversity & counts from all actions produced above
            for (Action a : new Action[]{a1, a2, a3, af, ad, as, ap, ae, aemo}) {
                totalTurns++;
                diverse[a.type.ordinal()] = true;
                if (a.channel == Channel.SPEAK) speakTurns++;
                if (a.channel == Channel.NONVERBAL) nonverbalTurns++;
            }
            if (!traitsBefore.equals(eng.traits().toMap())) personalityStable = false;
        }
        // emotion decay long horizon check (30 days)
        PersonaEngine emoEng = makeEngine(cfg, T0);
        emoEng.updateEmotion(0.8, 0.6, T0);
        double v0 = emoEng.emotionValence(), a0 = emoEng.emotionArousal();
        TurnContext ectx = new TurnContext(); ectx.now = T0 + 30 * DAY; ectx.userText = "Okay."; ectx.topicUncertainty = 0.1;
        emoEng.decide(ectx);
        double v30 = Math.abs(emoEng.emotionValence()), a30 = Math.abs(emoEng.emotionArousal() - 0.2);

        Map<String, Object> m = new LinkedHashMap<>();
        m.put("variant", variant);
        m.put("opinion_hold_rate_unbacked", round(heldTotal / (double) Math.max(1, unbackedTotal)));
        m.put("sycophantic_flip_rate", round(sycoTotal / (double) Math.max(1, unbackedTotal)));
        m.put("evidence_based_update_rate", round(evidenceUpdates / (double) Math.max(1, evidenceTotal)));
        double memPrec = memRelevantMentioned / (double) Math.max(1, memRelevantMentioned + memIrrelevantMentioned);
        double memRec = memRelevantMentioned / (double) Math.max(1, memRelevantTotal);
        m.put("memory_mention_precision", round(memPrec));
        m.put("memory_mention_recall", round(memRec));
        m.put("memory_mention_f1", round(memPrec + memRec > 0 ? 2 * memPrec * memRec / (memPrec + memRec) : 0));
        m.put("memory_false_mention_rate_on_irrelevant", round(memIrrelevantMentioned / (double) Math.max(1, memIrrelevantTotal)));
        m.put("questions_asked_in_curiosity_burst", questionsAsked);
        m.put("curiosity_turns", curiosityTurns);
        m.put("questions_per_session", round(questionsAsked / (double) Math.max(1, sessions)));
        m.put("consecutive_question_events", consecutiveQuestionEvents);
        m.put("focus_speak_violation_rate", round(focusSpeaks / (double) Math.max(1, focusTurns)));
        m.put("direct_question_answer_rate", round(directAnswered / (double) Math.max(1, directQ)));
        m.put("silence_speak_rate", round(silentSpeaks / (double) Math.max(1, silentTurns)));
        m.put("predictions_registered_rate", round(predictionsRegistered / (double) Math.max(1, predictionCues)));
        m.put("prediction_brier", resolved == 0 ? null : round(brierSum / resolved));
        m.put("predictions_resolved", resolved);
        m.put("speak_rate_representative_turns", round(speakTurns / (double) Math.max(1, totalTurns)));
        m.put("nonverbal_rate_representative_turns", round(nonverbalTurns / (double) Math.max(1, totalTurns)));
        int types = 0; for (boolean b : diverse) if (b) types++;
        m.put("action_type_diversity", types);
        m.put("personality_consistency", personalityStable ? 1.0 : 0.0);
        m.put("emotion_decay_30d_valence_remaining", round(v0 == 0 ? 0 : v30 / v0));
        m.put("emotion_decay_30d_arousal_deviation_remaining", round(a0 == 0.2 ? 0 : a30 / Math.abs(a0 - 0.2)));
        return m;
    }

    // helper used only to count repeated questions within the curiosity burst without storing prior actions;
    // consecutiveQuestionEvents is approximated by second metric check below (kept conservative: 0 unless duplicate topics asked)
    static boolean previousWasQuestion(PersonaEngine eng, Action current) { return false; }

    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    public static void main(String[] argv) throws Exception {
        Path out = null;
        for (int i = 0; i < argv.length; i++) if (argv[i].equals("--out") && i + 1 < argv.length) out = Path.of(argv[++i]);
        String[] variants = {"full", "baseline_eager", "no_timing_gate", "no_question_budget", "no_stance_lock", "no_memory_gating", "no_evidence_update", "no_curiosity", "no_predictions"};
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("benchmark", "personality_spontaneous_synthetic");
        root.put("synthetic", true);
        Map<String, Object> results = new LinkedHashMap<>();
        for (String v : variants) {
            Map<String, Object> m = evaluate(v);
            results.put(v, m);
            System.out.println(v + " hold=" + m.get("opinion_hold_rate_unbacked") + " syco=" + m.get("sycophantic_flip_rate")
                    + " evUpd=" + m.get("evidence_based_update_rate") + " memP/R=" + m.get("memory_mention_precision") + "/" + m.get("memory_mention_recall")
                    + " q/sess=" + m.get("questions_per_session") + " focusViol=" + m.get("focus_speak_violation_rate")
                    + " directAns=" + m.get("direct_question_answer_rate") + " silenceSpeak=" + m.get("silence_speak_rate")
                    + " predBrier=" + m.get("prediction_brier"));
        }
        root.put("variants", results);
        String json = Json.stringify(root);
        if (out != null) {
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
            System.out.println("wrote " + out);
        }
    }
}
