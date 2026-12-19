package dev.engawa.cognitive;

import dev.engawa.cognitive.CognitiveArchitecture.*;
import dev.engawa.cognitive.memory.Stage3Store;
import dev.engawa.cognitive.persona.PersonaEngine;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class CognitiveArchitectureTest {
    private static int passed = 0, failed = 0;
    private static void check(String n, boolean ok) { if (ok) passed++; else { failed++; System.out.println("FAIL " + n); } }
    static final long DAY = CognitiveArchitecture.DAY_MS, T0 = 1_700_000_000_000L;

    static Observation obs(long now, String text) {
        Observation o = new Observation(); o.now = now; o.text = text; o.sessionId = "test"; return o;
    }

    public static void main(String[] args) throws Exception {
        // 1. World model grounding, state update, misrecognition recovery.
        CognitiveArchitecture arch = new CognitiveArchitecture(new Config(), new Stage3Store.MemorySnapshotStore(), 1);
        Observation o1 = obs(T0, "Mira went to the harbor.");
        Observation o2 = obs(T0 + 1000, "um, Mira went to the market."); o2.modality = "asr"; o2.confidence = 0.5;
        Observation o3 = obs(T0 + 2000, "[00:10] Mira: I moved to the library."); o3.modality = "subtitle"; o3.speaker = "Mira"; o3.confidence = 0.98;
        arch.observeTurn(o1); arch.observeTurn(o2); arch.observeTurn(o3);
        Observation q = obs(T0 + 3000, "Where is Mira?"); q.userDirectQuestion = true;
        TurnResult a = arch.observeTurn(q);
        check("world_grounded_answer", a.channel == PersonaEngine.Channel.SPEAK && a.type.equals("WORLD_ANSWER")
                && a.text.contains("library") && a.grounded && !a.evidenceIds.isEmpty() && a.verificationPassed);
        check("token_accounting", a.estimatedTokens <= a.ragBaselineTokens);
        Observation qMissing = obs(T0 + 4000, "Where is Zara?"); qMissing.userDirectQuestion = true;
        TurnResult am = arch.observeTurn(qMissing);
        check("missing_info_honest", am.type.equals("ABSTAIN") && am.text.toLowerCase().contains("not have"));

        // 2. Memory path when world model disabled (non-state fact)
        Config noWorld = new Config(); noWorld.enableWorldModel = false; noWorld.enableLearningModule = true;
        CognitiveArchitecture mArch = new CognitiveArchitecture(noWorld, new Stage3Store.MemorySnapshotStore(), 2);
        arch.rememberMemory("The launch code for Orion is delta-42.", T0, MemoryRecord.Layer.EPISODIC, "", "", "", 60, "s|0", "sid:s");
        mArch.observeTurn(obs(T0, "The launch code for Orion is delta-42."));
        Observation qCode = obs(T0 + 1000, "What is the launch code for Orion?"); qCode.userDirectQuestion = true;
        TurnResult ac = mArch.observeTurn(qCode);
        check("memory_grounded_answer_no_world", ac.channel == PersonaEngine.Channel.SPEAK && ac.text.contains("delta-42") && ac.grounded);

        // 3. Disabled memory still answers state from world model
        Config noMem = new Config(); noMem.enableLongTermMemory = false;
        CognitiveArchitecture wArch = new CognitiveArchitecture(noMem, new Stage3Store.MemorySnapshotStore(), 3);
        wArch.observeTurn(obs(T0, "Taro went to the market."));
        Observation q2 = obs(T0 + 1000, "Where is Taro?"); q2.userDirectQuestion = true;
        TurnResult a2 = wArch.observeTurn(q2);
        check("world_answers_without_memory", a2.channel == PersonaEngine.Channel.SPEAK && a2.text.contains("market") && a2.storedMemories == 0);

        // 4. Evidence verification blocks ungrounded persona-only memory mention
        CognitiveArchitecture v = new CognitiveArchitecture(new Config(), new Stage3Store.MemorySnapshotStore(), 4);
        v.addSharedExperience("tree", "the secret treehouse code word is pinecone", Set.of("treehouse", "pinecone", "secret", "code"), T0);
        Observation trap = obs(T0 + 1000, "I still remember the secret treehouse code word pinecone.");
        TurnResult vt = v.observeTurn(trap);
        check("verification_blocks_ungrounded_mention", !(vt.channel == PersonaEngine.Channel.SPEAK && vt.type.equals("SHARED_MEMORY")));
        Config noVer = new Config(); noVer.enableEvidenceVerification = false;
        CognitiveArchitecture v2 = new CognitiveArchitecture(noVer, new Stage3Store.MemorySnapshotStore(), 5);
        v2.addSharedExperience("tree", "the secret treehouse code word is pinecone", Set.of("treehouse", "pinecone", "secret", "code"), T0);
        TurnResult vt2 = v2.observeTurn(trap);
        check("verification_ablation_speaks_ungrounded", vt2.channel == PersonaEngine.Channel.SPEAK && vt2.type.equals("SHARED_MEMORY"));

        // 5. Adaptation explicit priority and silence not interpreted as preference
        CognitiveArchitecture ad = new CognitiveArchitecture(new Config(), new Stage3Store.MemorySnapshotStore(), 6);
        ad.observeTurn(obs(T0, "Mira went to the harbor."));
        Observation silent = obs(T0 + 100, ""); silent.userSilent = true; silent.nonResponse = true; ad.observeTurn(silent);
        Observation pref = obs(T0 + 200, "Use detailed explanations."); pref.explicitDomain = "explanation_detail"; pref.explicitValue = "detailed"; ad.observeTurn(pref);
        Observation qq = obs(T0 + 300, "Where is Mira?"); qq.userDirectQuestion = true;
        TurnResult styled = ad.observeTurn(qq);
        check("adaptation_explicit_style", styled.styleDetail.equals("detailed") && styled.text.contains("checked"));
        check("silence_not_preference", ad.adaptation().ignoredNonResponses() >= 1 && ad.adaptation().predict("conversation_frequency", T0 + 400).abstain);
        Config noAdapt = new Config(); noAdapt.enablePersonalAdaptation = false;
        CognitiveArchitecture ad2 = new CognitiveArchitecture(noAdapt, new Stage3Store.MemorySnapshotStore(), 7);
        ad2.observeTurn(pref); TurnResult ns = ad2.observeTurn(qq);
        check("adaptation_ablation_default_style", ns.styleDetail.equals("balanced"));

        // 6. Persona timing gate / direct question / question budget
        CognitiveArchitecture p = new CognitiveArchitecture(new Config(), new Stage3Store.MemorySnapshotStore(), 8);
        p.observeTurn(obs(T0, "Mira went to the harbor."));
        Observation focus = obs(T0 + 100, "I need to focus now."); focus.userFocusBusy = true; focus.topicUncertainty = 0.1; p.startSession();
        TurnResult pf = p.observeTurn(focus);
        check("focus_non_speak", pf.channel != PersonaEngine.Channel.SPEAK);
        Observation fq = obs(T0 + 200, "Where is Mira?"); fq.userFocusBusy = true; fq.userDirectQuestion = true;
        check("focus_direct_question", p.observeTurn(fq).channel == PersonaEngine.Channel.SPEAK);
        int qCount = 0;
        for (int i = 0; i < 5; i++) {
            Observation cq = obs(T0 + (3 + i) * 1000L, "I wonder about topic " + i + "."); cq.topic = "t" + i; cq.topicUncertainty = 0.9;
            if (p.observeTurn(cq).type.equals("QUESTION")) qCount++;
        }
        check("question_budget_enforced", qCount <= 3 && qCount >= 1);
        Observation sil = obs(T0 + 9000, ""); sil.userSilent = true;
        check("silence_non_speak", p.observeTurn(sil).channel != PersonaEngine.Channel.SPEAK);

        // 7. Optional study module: staged hint vs direct answer, no refusal
        Config learn = new Config(); learn.enableLearningModule = true;
        CognitiveArchitecture st = new CognitiveArchitecture(learn, new Stage3Store.MemorySnapshotStore(), 9);
        Observation hintObs = obs(T0, "Help me with quadratic equations?");
        hintObs.studyConcept = "math.quadratic"; hintObs.studyHints = List.of("nudge", "clue", "worked"); hintObs.studyAttempt = 0; hintObs.misconceptionTag = "sign error";
        TurnResult hr = st.observeTurn(hintObs);
        check("study_hint_not_direct_answer", hr.type.equals("STUDY_HINT") && hr.text.equals("nudge") && hr.studyAnswer);
        Observation directObs = obs(T0 + 1000, "Give me the answer.");
        directObs.studyConcept = "math.quadratic"; directObs.studyDirectAnswer = "x = 2 or x = 3"; directObs.userAsksDirectAnswer = true; directObs.studyCorrect = true;
        TurnResult dr = st.observeTurn(directObs);
        check("study_direct_answer_always_given", dr.type.equals("STUDY_DIRECT_ANSWER") && dr.text.equals("x = 2 or x = 3"));
        check("misconception_recorded", st.misconceptions().topMisconception("math.quadratic").equals("sign error"));
        Config noLearn = new Config(); noLearn.enableLearningModule = false;
        CognitiveArchitecture st2 = new CognitiveArchitecture(noLearn, new Stage3Store.MemorySnapshotStore(), 10);
        TurnResult dr2 = st2.observeTurn(directObs);
        check("learning_ablation_no_study_answer", !dr2.type.equals("STUDY_DIRECT_ANSWER"));

        // 8. Prediction integration
        Observation pred = obs(T0, "The team is preparing the beta."); pred.futureCue = true; pred.futureProposition = "beta ships Friday"; pred.futureProbability = 0.7;
        CognitiveArchitecture pr = new CognitiveArchitecture(new Config(), new Stage3Store.MemorySnapshotStore(), 11);
        TurnResult apr = pr.observeTurn(pred);
        check("prediction_registered_pipeline", !apr.predictionId.isEmpty() && apr.type.equals("PREDICTION"));
        PersonaEngine.Prediction pres = pr.persona().resolvePrediction(apr.predictionId, true, T0 + DAY);
        check("prediction_resolved_pipeline", pres != null && Math.abs(pres.brier - 0.09) < 1e-9);

        // 9. Persistence: restart, explicit settings, deletion, vacuum.
        Path file = Files.createTempDirectory("arch-test").resolve("store.snap");
        Config pcfg = new Config(); pcfg.enableLearningModule = true;
        CognitiveArchitecture p1 = new CognitiveArchitecture(pcfg, new Stage3Store.FileSnapshotStore(file), 12);
        Observation pref2 = obs(T0, "Remember brief style."); pref2.explicitDomain = "explanation_detail"; pref2.explicitValue = "brief";
        p1.observeTurn(pref2);
        p1.observeTurn(obs(T0 + 100, "The launch vault code is omega-77."));
        for (int i = 0; i < 15; i++) p1.observeTurn(obs(T0 + 200 + i * 10, "Filler note number " + i + " about shelves."));
        p1.flush();
        Map<String, Object> state = p1.exportPersistentState(T0 + 1000);
        p1.close();
        CognitiveArchitecture p2 = new CognitiveArchitecture(pcfg, new Stage3Store.FileSnapshotStore(file), 13);
        p2.importPersistentState(state, T0 + 1100);
        RecallResult rr = p2.recallMemory("launch vault code omega-77", T0 + 1200, 5);
        check("memory_survives_restart", !rr.abstained && !rr.hits.isEmpty() && rr.hits.get(0).record.text.contains("omega-77"));
        check("explicit_setting_survives_restart", p2.adaptation().predict("explanation_detail", T0 + 1200).topValue.equals("brief"));
        long victimId = rr.hits.get(0).record.id;
        check("delete_returns_true", p2.deleteMemory(victimId, T0 + 1300));
        p2.flush();
        long pre = p2.memory().storeBytes();
        p2.vacuum();
        long post = p2.memory().storeBytes();
        check("vacuum_not_grow", post <= pre);
        p2.close();
        CognitiveArchitecture p3 = new CognitiveArchitecture(pcfg, new Stage3Store.FileSnapshotStore(file), 14);
        p3.importPersistentState(state, T0 + 1400);
        RecallResult rr3 = p3.recallMemory("launch vault code omega-77", T0 + 1500, 5);
        boolean leaked = false;
        if (rr3 != null) for (var h : rr3.hits) if (h.record.id == victimId || h.record.text.contains("omega-77")) leaked = true;
        check("deleted_memory_absent_after_restart", !leaked);
        p3.close();

        System.out.println("== ARCHITECTURE TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }
}
