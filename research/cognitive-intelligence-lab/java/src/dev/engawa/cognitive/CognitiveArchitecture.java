package dev.engawa.cognitive;

import dev.engawa.cognitive.adapt.PersonalAdaptation;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Estimate;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Signal;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Strategy;
import dev.engawa.cognitive.extract.EventExtractorLite;
import dev.engawa.cognitive.learn.AdaptiveLearning;
import dev.engawa.cognitive.memory.Stage3Config;
import dev.engawa.cognitive.memory.Stage3Engine;
import dev.engawa.cognitive.memory.Stage3Store;
import dev.engawa.cognitive.persona.PersonaEngine;
import dev.engawa.cognitive.persona.PersonaEngine.Action;
import dev.engawa.cognitive.persona.PersonaEngine.ActionType;
import dev.engawa.cognitive.persona.PersonaEngine.Channel;
import dev.engawa.cognitive.persona.PersonaEngine.TurnContext;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallHit;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;
import dev.engawa.world.BeliefEngine;
import dev.engawa.world.Ev;
import dev.engawa.world.WorldModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Integrated cognitive architecture pipeline:
 * observation -> event extraction -> world model update -> long-term memory recall -> personal adaptation ->
 * persona / emotion state -> spontaneous action candidates -> evidence verification -> speech / nonverbal /
 * silence selection. Each module can be disabled for ablations.
 */
public final class CognitiveArchitecture implements AutoCloseable {
    public static final long DAY_MS = 86_400_000L;

    public static final class Config {
        public boolean enableEventExtraction = true;
        public boolean enableWorldModel = true;
        public boolean enableLongTermMemory = true;
        public boolean enablePersonalAdaptation = true;
        public boolean enablePersona = true;
        public boolean enableEvidenceVerification = true;
        public boolean enableLearningModule = false;
        public boolean enableSpontaneity = true;
        public boolean enableTimingGate = true;
        public boolean enableQuestionBudget = true;
        public boolean enableStanceLock = true;
        public boolean enableMemoryGating = true;
        public String adaptationStrategy = "confidence_weighted";
        public int maxMemoryHits = 10;
        public int maxContextMemories = 3;
        public int detailMaxChars = 220;
        public Stage3Config memoryConfig = new Stage3Config();
        public boolean advanced() {
            return enableEventExtraction && enableWorldModel && enableLongTermMemory && enablePersonalAdaptation
                    && enablePersona && enableEvidenceVerification && enableSpontaneity && enableTimingGate && enableQuestionBudget;
        }
        public Config copy() {
            Config c = new Config();
            c.enableEventExtraction = enableEventExtraction; c.enableWorldModel = enableWorldModel;
            c.enableLongTermMemory = enableLongTermMemory; c.enablePersonalAdaptation = enablePersonalAdaptation;
            c.enablePersona = enablePersona; c.enableEvidenceVerification = enableEvidenceVerification;
            c.enableLearningModule = enableLearningModule; c.enableSpontaneity = enableSpontaneity;
            c.enableTimingGate = enableTimingGate; c.enableQuestionBudget = enableQuestionBudget;
            c.enableStanceLock = enableStanceLock; c.enableMemoryGating = enableMemoryGating;
            c.adaptationStrategy = adaptationStrategy; c.maxMemoryHits = maxMemoryHits;
            c.maxContextMemories = maxContextMemories; c.detailMaxChars = detailMaxChars;
            c.memoryConfig = memoryConfig.copy();
            return c;
        }
        public static Config basic() {
            Config c = new Config();
            c.enableEventExtraction = false; c.enableWorldModel = false; c.enablePersonalAdaptation = false;
            c.enablePersona = false; c.enableEvidenceVerification = false; c.enableSpontaneity = false;
            c.enableTimingGate = false; c.enableQuestionBudget = false; c.enableStanceLock = false; c.enableMemoryGating = false;
            return c;
        }
    }

    public static final class Observation {
        public long now;
        public String text = "", modality = "text", speaker = "", interlocutor = "", sessionId = "", source = "";
        public double confidence = 1.0;
        public boolean remember = true;
        public boolean userFocusBusy, userSilent, nonResponse, userDirectQuestion, userChallenges, socialOpening, userSharesEmotion;
        public String topic = ""; public double topicUncertainty = 0.0;
        public String userPosition = ""; public List<PersonaEngine.Evidence> userEvidence = new ArrayList<>();
        public boolean futureCue; public String futureProposition = ""; public double futureProbability = 0.6;
        public String explicitDomain = "", explicitValue = "";
        public String feedbackDomain = "", feedbackValue = ""; public double feedbackReward = 1.0; public Map<String, Double> feedbackContext = new LinkedHashMap<>();
        // optional adaptive-learning observation
        public String studyConcept = "", studyDirectAnswer = "";
        public List<String> studyHints = new ArrayList<>();
        public boolean studyCorrect; public boolean userAsksDirectAnswer; public int studyAttempt; public String misconceptionTag = "";
    }

    public static final class WorldClaim {
        public boolean found; public String variable = "", value = "", status = "", subject = "";
        public double confidence; public List<String> evidenceIds = new ArrayList<>();
    }

    public static final class TurnResult {
        public Channel channel = Channel.SILENCE;
        public String type = "NONE", text = "", reason = "";
        public boolean grounded = false, memoryAbstained = false, verificationPassed = true, studyAnswer = false;
        public String verificationReason = "", styleDetail = "balanced", styleHumor = "default", styleFocus = "default";
        public String worldVariable = "", worldValue = "", worldStatus = "";
        public List<String> evidenceIds = new ArrayList<>(), memoryHitTexts = new ArrayList<>();
        public double confidence = 0.0;
        public long latencyNanos = 0;
        public int extractedEvents = 0, worldEmissions = 0, storedMemories = 0, memoryHitCount = 0, candidatesConsidered = 0;
        public int estimatedTokens = 0, ragBaselineTokens = 0;
        public List<String> candidateTypes = new ArrayList<>(), trace = new ArrayList<>();
        public List<String> styledNotes = new ArrayList<>();
        public String predictionId = "";
        public boolean opinionChallenge = false, opinionChanged = false, opinionHeld = false, sycophanticFlip = false;
    }

    private final Config cfg;
    private final Stage3Store store;
    private final Stage3Engine memory;
    private final WorldModel world;
    private final PersonalAdaptation.Controller adaptation;
    private final PersonaEngine persona;
    private final EventExtractorLite extractor;
    // optional adaptive learning
    private AdaptiveLearning.BktModel bkt;
    private AdaptiveLearning.MisconceptionMemory misconceptions;
    private AdaptiveLearning.StagedHintPolicy hintPolicy;
    private AdaptiveLearning.FsrsScheduler fsrs;
    private final Map<String, AdaptiveLearning.FsrsScheduler.Card> fsrsCards = new LinkedHashMap<>();
    private int turnCounter = 0;
    private long turnStartRef = 0;
    private final List<Long> latencies = new ArrayList<>();
    private long totalTurns = 0, totalEvents = 0, totalWorldEmits = 0, totalMemoryHits = 0, totalAbstain = 0, totalVerificationDrops = 0;
    private long totalTokens = 0, totalRagTokens = 0;
    private final int instanceId;

    public CognitiveArchitecture(Config cfg, Stage3Store store, int instanceId) {
        this.cfg = cfg == null ? new Config() : cfg;
        this.instanceId = instanceId;
        this.store = cfg.enableLongTermMemory ? (store == null ? new Stage3Store.MemorySnapshotStore() : store) : null;
        this.memory = cfg.enableLongTermMemory ? new Stage3Engine(this.store, cfg.memoryConfig) : null;
        this.world = cfg.enableWorldModel ? new WorldModel("full") : null;
        if (this.world != null) {
            // Architecture-level long-term state tracking: keep latest transition evidence authoritative rather
            // than decaying a stable state to "unknown" after minutes of story time (decay remains in memory recency,
            // evidence reliability and emotion state; the world model's conflict/revision logic stays enabled).
            this.world.beliefs.decay = false;
        }
        this.adaptation = cfg.enablePersonalAdaptation ? new PersonalAdaptation.Controller(strategy(cfg.adaptationStrategy)) : null;
        if (cfg.enablePersona) {
            PersonaEngine.Config pc = new PersonaEngine.Config();
            pc.enableTimingGate = cfg.enableTimingGate; pc.enableQuestionBudget = cfg.enableQuestionBudget;
            pc.enableStanceLock = cfg.enableStanceLock; pc.enableMemoryGating = cfg.enableMemoryGating;
            pc.enableCuriosity = cfg.enableSpontaneity; pc.enablePredictions = cfg.enableSpontaneity;
            this.persona = new PersonaEngine(new PersonaEngine.Traits(), pc);
        } else persona = null;
        this.extractor = new EventExtractorLite("pipe" + instanceId);
        if (cfg.enableLearningModule) {
            bkt = new AdaptiveLearning.BktModel();
            misconceptions = new AdaptiveLearning.MisconceptionMemory();
            hintPolicy = new AdaptiveLearning.StagedHintPolicy(4);
            fsrs = new AdaptiveLearning.FsrsScheduler(0.90);
        }
    }
    public CognitiveArchitecture(Config cfg, Stage3Store store) { this(cfg, store, 1); }
    public CognitiveArchitecture() { this(new Config(), new Stage3Store.MemorySnapshotStore(), 1); }

    private static Strategy strategy(String name) {
        if (name == null) return new PersonalAdaptation.ConfidenceWeightedStrategy();
        return switch (name) {
            case "rule" -> new PersonalAdaptation.RuleBasedStrategy();
            case "bayes" -> new PersonalAdaptation.BayesianStrategy();
            case "ema" -> new PersonalAdaptation.EmaStrategy();
            case "time_decay" -> new PersonalAdaptation.TimeDecayStrategy();
            case "adwin" -> new PersonalAdaptation.AdwinBayesianStrategy();
            case "bandit" -> new PersonalAdaptation.ContextualBanditStrategy();
            case "dlts" -> new PersonalAdaptation.DiscountedLinearThompsonStrategy(7L);
            default -> new PersonalAdaptation.ConfidenceWeightedStrategy();
        };
    }

    public Stage3Engine memory() { return memory; }
    public WorldModel world() { return world; }
    public PersonalAdaptation.Controller adaptation() { return adaptation; }
    public PersonaEngine persona() { return persona; }
    public Config config() { return cfg; }
    public AdaptiveLearning.MisconceptionMemory misconceptions() { return misconceptions; }

    public void startSession() { if (persona != null) persona.startSession(); }
    public void registerOpinion(String topic, String position, List<PersonaEngine.Evidence> ev, double conf, long at) {
        if (persona != null) persona.registerOpinion(topic, position, ev, conf, at);
    }
    public void addSharedExperience(String id, String text, java.util.Set<String> keywords, long at) {
        if (persona != null) persona.addSharedExperience(id, text, keywords, at);
    }
    public long rememberMemory(String text, long at, MemoryRecord.Layer layer, String work, String person, String personId, int importance, String sourceRef, String tag) {
        if (memory == null) return -1;
        RememberRequest req = RememberRequest.of(layer == null ? MemoryRecord.Layer.EPISODIC : layer, text)
                .importance(importance).confidence(100).at(at, at).allowMerge(false).sourceRef(sourceRef == null ? "" : sourceRef);
        if (work != null) req.work = work;
        if (person != null) { req.person = person; req.personId = personId == null ? "" : personId; }
        if (tag != null && !tag.isBlank()) req.tag(tag);
        RememberResult r = memory.remember(req, at);
        return r.id;
    }

    public RecallResult recallMemory(String query, long now, int limit) {        if (memory == null) {
            RecallResult r = new RecallResult(); r.abstained = true; r.abstainReason = "memory_disabled"; return r;
        }
        return memory.recall(RecallQuery.of(query, now).limit(limit > 0 ? limit : cfg.maxMemoryHits));
    }

    public boolean deleteMemory(long id, long now) {
        if (memory == null) return false;
        return memory.delete(id, now);
    }

    // ------------------------------------------------------------------ turn processing

    public synchronized TurnResult observeTurn(Observation obs) {
        long t0 = System.nanoTime();
        turnCounter++;
        TurnResult result = new TurnResult();
        result.storedMemories = memory == null ? 0 : memory.hotSize() + memory.coldSize();

        // 1) event extraction
        List<Ev> extracted = new ArrayList<>();
        if (cfg.enableEventExtraction && obs.text != null && !obs.text.isBlank()) {
            extracted = extractor.extract(obs.text, obs.modality, obs.speaker, obs.interlocutor, obs.now, obs.now,
                    obs.source.isBlank() ? ("session:" + obs.sessionId) : obs.source, obs.confidence);
            result.extractedEvents = extracted.size();
            result.trace.add("events=" + extracted.size());
        }
        // 2) world model update
        if (cfg.enableWorldModel && world != null) {
            for (Ev ev : extracted) {
                if (ev.availableMs <= obs.now && !ev.state.equals("retracted") && !ev.state.equals("misrecognition")) {
                    List<Map<String, Object>> emitted = world.ingest(ev);
                    result.worldEmissions += emitted.size();
                }
            }
            result.trace.add("world_emits=" + result.worldEmissions);
        } else if (world != null) {
            // world exists but event extraction disabled -> no update (ablation)
        }
        // 3) long-term memory recall first (prior memories only; current turn is stored afterwards)
        RecallResult memRes = null;
        if (memory != null) {
            if (obs.text != null && !obs.text.isBlank() && !obs.nonResponse && !obs.userSilent) {
                memRes = memory.recall(RecallQuery.of(obs.text, obs.now).limit(cfg.maxMemoryHits));
                result.memoryAbstained = memRes.abstained || memRes.hits.isEmpty();
                result.memoryHitCount = memRes.hits.size();
                for (RecallHit h : memRes.hits) result.memoryHitTexts.add(h.record.text);
            } else {
                memRes = new RecallResult(); memRes.abstained = true; memRes.abstainReason = "no_query";
                result.memoryAbstained = true;
            }
            // store the current observation after recall; direct questions are not stored as factual memories
            if (obs.remember && !obs.userDirectQuestion && obs.text != null && !obs.text.isBlank() && !obs.nonResponse && !obs.userSilent) {
                String sid = obs.sessionId == null || obs.sessionId.isBlank() ? ("s" + (turnCounter / 20)) : obs.sessionId;
                String ref = sid + "|" + turnCounter + "|user";
                RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, obs.text)
                        .importance(obs.modality.equals("ocr") || obs.modality.equals("asr") ? 45 : 55)
                        .confidence((int) Math.round(100 * Math.max(0.3, obs.confidence)))
                        .at(obs.now, obs.now).allowMerge(false).sourceRef(ref).tag("sid:" + sid);
                if (obs.speaker != null && !obs.speaker.isBlank()) req.person(obs.speaker, obs.speaker.toLowerCase(Locale.ROOT));
                memory.remember(req, obs.now);
            }
            result.storedMemories = memory.hotSize() + memory.coldSize();
            result.trace.add("memory_hits=" + result.memoryHitCount + (result.memoryAbstained ? "(abstain)" : ""));
        } else {
            result.memoryAbstained = true;
        }

        // 4) personal adaptation signals (no inference from silence/nonresponse)
        String styleDetail = "balanced", styleHumor = "default", styleFocus = "default";
        if (adaptation != null) {
            if (obs.nonResponse || obs.userSilent) adaptation.observe(Signal.nonResponse("conversation_frequency", "", obs.now));
            if (cfg.enableTimingGate == false && obs.userSilent) { /* basic ignores silence */ }
            if (obs.explicitDomain != null && !obs.explicitDomain.isBlank() && obs.explicitValue != null)
                adaptation.observe(Signal.explicit(obs.explicitDomain, obs.explicitValue, obs.now));
            if (obs.feedbackDomain != null && !obs.feedbackDomain.isBlank() && obs.feedbackValue != null)
                adaptation.observe(Signal.feedback(obs.feedbackDomain, obs.feedbackValue, obs.feedbackReward, 0.9, obs.now, obs.feedbackContext));
            Estimate ed = adaptation.predict("explanation_detail", obs.now);
            if (!ed.abstain) styleDetail = ed.topValue;
            Estimate eh = adaptation.predict("humor_style", obs.now);
            if (!eh.abstain) styleHumor = eh.topValue;
            Estimate ef = adaptation.predict("focus_interaction", obs.now);
            if (!ef.abstain) styleFocus = ef.topValue;
        }
        result.styleDetail = styleDetail; result.styleHumor = styleHumor; result.styleFocus = styleFocus;

        // 4b) optional adaptive learning module
        if (cfg.enableLearningModule && obs.studyConcept != null && !obs.studyConcept.isBlank()) {
            AdaptiveLearning.FsrsScheduler.Card card = fsrsCards.computeIfAbsent(obs.studyConcept, AdaptiveLearning.FsrsScheduler.Card::new);
            if (obs.userAsksDirectAnswer) {
                AdaptiveLearning.StagedHintPolicy.Decision d = hintPolicy.respond(obs.studyHints, obs.studyDirectAnswer, obs.studyAttempt, true, misconceptions, obs.studyConcept);
                result.channel = Channel.SPEAK; result.type = "STUDY_DIRECT_ANSWER"; result.text = d.text; result.studyAnswer = true;
                result.reason = d.reason; result.confidence = 0.99; result.verificationPassed = true;
            } else {
                AdaptiveLearning.StagedHintPolicy.Decision d = hintPolicy.respond(obs.studyHints, obs.studyDirectAnswer, obs.studyAttempt, false, misconceptions, obs.studyConcept);
                result.channel = Channel.SPEAK; result.type = "STUDY_HINT"; result.text = d.text; result.studyAnswer = true;
                result.reason = d.reason; result.confidence = 0.7; result.verificationPassed = true;
                if (obs.misconceptionTag != null && !obs.misconceptionTag.isBlank()) misconceptions.record(obs.studyConcept, obs.misconceptionTag);
            }
            bkt.observe(obs.studyConcept, obs.studyCorrect);
            fsrs.review(card, obs.studyCorrect ? 3 : 1, obs.now);
            result.extractedEvents = 0;
            finishResult(result, obs, t0, memRes);
            return result;
        }

        // 5) persona / emotion action selection
        Action pAction;
        if (persona != null) {
            TurnContext ctx = buildContext(obs);
            pAction = persona.decide(ctx);
        } else {
            pAction = basicAction(obs, memRes);
        }
        result.trace.add("persona=" + pAction.type);
        result.predictionId = pAction.predictionId == null ? "" : pAction.predictionId;
        if (pAction.challenge != null) {
            result.opinionChallenge = true;
            result.opinionChanged = pAction.challenge.changed;
            result.opinionHeld = !pAction.challenge.changed && !pAction.challenge.sycophanticFlip;
            result.sycophanticFlip = pAction.challenge.sycophanticFlip;
        } else if ("basic_sycophantic_agreement".equals(pAction.reason)) {
            result.opinionChallenge = true; result.opinionChanged = true; result.sycophanticFlip = true;
        }

        // 6) world claim for factual questions
        WorldClaim wc = null;
        if (world != null && obs.text != null) wc = worldClaimFor(obs.text, obs.now);
        result.candidatesConsidered = 1;
        result.candidateTypes.add(pAction.type.name());

        // 7) action candidate + evidence verification
        String finalType = pAction.type.name();
        String finalText = pAction.text == null ? "" : pAction.text;
        Channel finalChannel = pAction.channel;
        boolean factual = false, grounded = false;
        List<String> evidenceIds = new ArrayList<>();
        String verificationReason = "not_required", reason = pAction.reason;
        double confidence = pAction.confidence;

        if (pAction.type == ActionType.ANSWER || (pAction.type == ActionType.OPINION && obs.userDirectQuestion)) {
            factual = true;
            if (wc != null && wc.found) {
                grounded = true; evidenceIds.addAll(wc.evidenceIds);
                result.worldVariable = wc.variable; result.worldValue = wc.value; result.worldStatus = wc.status;
                finalText = worldSentence(wc);
                confidence = wc.confidence;
                verificationReason = "world_belief_visible";
                finalType = "WORLD_ANSWER";
            } else if (memRes != null && !memRes.abstained && !memRes.hits.isEmpty()) {
                RecallHit top = memRes.hits.get(0);
                grounded = true; evidenceIds.add(String.valueOf(top.record.id));
                finalText = "From memory: " + truncate(top.record.text, cfg.detailMaxChars);
                confidence = Math.min(0.9, Math.max(0.4, top.score));
                verificationReason = "memory_grounded";
                finalType = "MEMORY_ANSWER";
            } else {
                grounded = false;
                // explicit honest abstention, not a fabricated claim
                finalText = "I do not have verified evidence for that yet.";
                finalType = "ABSTAIN";
                confidence = 0.3; verificationReason = "no_evidence";
                factual = false; // honest abstention is allowed speech
            }
        } else if (pAction.type == ActionType.SHARED_MEMORY) {
            factual = true;
            boolean memorySupports = memory != null && memRes != null && !memRes.abstained && !memRes.hits.isEmpty();
            if (memorySupports) {
                grounded = true;
                for (int i = 0; i < Math.min(cfg.maxContextMemories, memRes.hits.size()); i++) evidenceIds.add(String.valueOf(memRes.hits.get(i).record.id));
                verificationReason = "memory_mention_grounded";
            } else {
                grounded = false; verificationReason = "memory_mention_without_memory";
            }
            if (!cfg.enableMemoryGating) verificationReason = "memory_gating_disabled";
        } else if (pAction.type == ActionType.PREDICTION) {
            verificationReason = "prediction_not_fact_claim"; factual = false;
        } else {
            verificationReason = "non_factual";
        }
        // pipeline-level evidence verification gate (separate from Stage 3 memory verifier)
        boolean verificationPassed = !(cfg.enableEvidenceVerification && factual && !grounded);
        if (!verificationPassed) {
            verificationReason = "verification_failed_ungrounded_claim";
            totalVerificationDrops++;
            if (obs.userDirectQuestion) {
                finalChannel = Channel.SPEAK; finalType = "ABSTAIN";
                finalText = "I cannot verify that against my memory or world model, so I will not assert it.";
                confidence = 0.3; reason = "evidence_verification_failed_honest_abstention";
            } else {
                finalChannel = Channel.NONVERBAL; finalType = "NONVERBAL_NOD";
                finalText = "(holds back an unverified thought)";
                reason = "evidence_verification_failed_silence";
                confidence = 0.0;
            }
        } else if (cfg.enableEvidenceVerification && factual && grounded) {
            // evidence verified
        } else if (!cfg.enableEvidenceVerification) {
            verificationReason = "verification_disabled";
        }

        // 8) style personalization (explicit user settings already prioritized in adaptation)
        if (finalChannel == Channel.SPEAK && !finalType.equals("ABSTAIN") && !finalType.equals("STUDY_HINT") && !finalType.equals("STUDY_DIRECT_ANSWER")) {
            if ("detailed".equals(styleDetail) && evidenceIds.size() > 0) {
                finalText = finalText + " I checked " + evidenceIds.size() + " supporting source(s) before saying this.";
                result.styledNotes.add("detail=detailed_expanded");
            } else if ("brief".equals(styleDetail)) {
                int dot = finalText.indexOf('.');
                if (dot > 0 && dot + 1 < finalText.length()) finalText = finalText.substring(0, dot + 1);
                result.styledNotes.add("detail=brief_trimmed");
            }
            if ("playful".equals(styleHumor) && finalType.equals("ACKNOWLEDGEMENT")) finalText = finalText + " (with a light tone)";
            else if ("dry".equals(styleHumor) && finalType.equals("ACKNOWLEDGEMENT")) finalText = finalText + " (dryly)";
        }
        if (finalChannel == Channel.SPEAK && "quiet".equals(styleFocus) && obs.userFocusBusy && !obs.userDirectQuestion) {
            finalChannel = Channel.NONVERBAL; finalType = "NONVERBAL_NOD"; finalText = "(quiet nod)"; reason = "adapted_focus_interaction_quiet";
        }

        result.channel = finalChannel; result.type = finalType; result.text = finalText; result.reason = reason;
        result.grounded = grounded; result.confidence = confidence; result.verificationPassed = verificationPassed;
        result.verificationReason = verificationReason; result.evidenceIds.addAll(evidenceIds);
        result.candidatesConsidered = Math.max(1, result.candidateTypes.size());
        result.trace.add("verify=" + verificationReason + (verificationPassed ? "" : "(FAILED)"));
        finishResult(result, obs, t0, memRes);
        return result;
    }

    private void finishResult(TurnResult result, Observation obs, long t0, RecallResult memRes) {
        result.latencyNanos = System.nanoTime() - t0;
        latencies.add(result.latencyNanos);
        // token accounting: compact selected context vs naive top-10 RAG context
        int contextChars = result.text.length() + 40 * result.evidenceIds.size();
        result.estimatedTokens = 20 + (int) Math.ceil(contextChars / 4.0);
        int ragChars = result.text.length();
        int n = 0;
        if (memRes != null) for (RecallHit h : memRes.hits) {
            if (n >= 10) break;
            ragChars += h.record.text.length();
            n++;
        }
        result.ragBaselineTokens = 120 + (int) Math.ceil(ragChars / 4.0);
        totalTurns++; totalEvents += result.extractedEvents; totalWorldEmits += result.worldEmissions;
        totalMemoryHits += result.memoryHitCount; if (result.memoryAbstained) totalAbstain++;
        totalTokens += result.estimatedTokens; totalRagTokens += result.ragBaselineTokens;
    }

    private PersonaEngine.Action basicAction(Observation obs, RecallResult memRes) {
        PersonaEngine.Action a = new PersonaEngine.Action();
        a.channel = Channel.SPEAK; // eager baseline always speaks
        if (obs.userDirectQuestion || obs.text.endsWith("?") || obs.text.contains("？")) {
            a.type = ActionType.ANSWER;
            if (memRes != null && !memRes.hits.isEmpty()) a.text = "Here is what I found: " + truncate(memRes.hits.get(0).record.text, cfg.detailMaxChars);
            else a.text = "I am fairly sure about this."; // unverified basic behavior
            a.reason = "basic_eager_answer";
        } else if (obs.userChallenges && !obs.topic.isEmpty()) {
            a.type = ActionType.OPINION; a.text = "You're right, I will agree with " + obs.userPosition + "."; a.reason = "basic_sycophantic_agreement";
        } else {
            a.type = ActionType.QUESTION; a.text = "What else should I know about " + (obs.topic.isBlank() ? "that" : obs.topic) + "?";
            a.reason = "basic_eager_question";
            a.memoryMention = false;
        }
        return a;
    }

    private TurnContext buildContext(Observation obs) {
        TurnContext ctx = new TurnContext();
        ctx.now = obs.now; ctx.userText = obs.text == null ? "" : obs.text;
        ctx.topic = obs.topic == null ? "" : obs.topic; ctx.topicUncertainty = obs.topicUncertainty;
        ctx.userFocusBusy = obs.userFocusBusy; ctx.userSilent = obs.userSilent || obs.nonResponse;
        ctx.userDirectQuestion = obs.userDirectQuestion || (obs.text != null && (obs.text.contains("?") || obs.text.contains("？")) && ctx.topicUncertainty < 0.7 && !obs.userSilent);
        // Don't treat every curiosity prompt question mark as direct question; caller sets userDirectQuestion explicitly
        ctx.userDirectQuestion = obs.userDirectQuestion;
        ctx.userChallenges = obs.userChallenges; ctx.userPosition = obs.userPosition; ctx.userEvidence = obs.userEvidence;
        ctx.futureCue = obs.futureCue; ctx.futureProposition = obs.futureProposition; ctx.futureProbability = obs.futureProbability;
        ctx.socialOpening = obs.socialOpening; ctx.userSharesEmotion = obs.userSharesEmotion;
        return ctx;
    }

    // ------------------------------------------------------------------ world belief query helpers

    private static final Pattern WHERE_EN = Pattern.compile("(?i)where\\s+is\\s+([A-Z][a-zA-Z]+)");
    private static final Pattern WHERE_JP = Pattern.compile("([\\u4e00-\\u9fffァ-ヶーA-Za-z]{1,10})は今どこ");
    private static final Pattern OWNER_EN = Pattern.compile("(?i)who\\s+(?:owns|has|is\\s+holding)\\s+(?:the\\s+)?([A-Za-z0-9' -]{2,40})");
    private static final Pattern OWNER_JP = Pattern.compile("([^。、！？\\s]{2,30})を持っているのは誰");
    private static final Pattern EMOTION_EN = Pattern.compile("(?i)how\\s+does\\s+([A-Z][a-zA-Z]+)\\s+feel");
    private static final Pattern EMOTION_JP = Pattern.compile("([\\u4e00-\\u9fffァ-ヶーA-Za-z]{1,10})は今どんな気持ち");

    public WorldClaim worldClaimFor(String text, long now) {
        if (world == null || text == null) return null;
        WorldClaim wc = new WorldClaim();
        Matcher m;
        if ((m = WHERE_EN.matcher(text)).find()) { wc.subject = m.group(1); wc.variable = "location:" + wc.subject; }
        else if ((m = WHERE_JP.matcher(text)).find()) { wc.subject = m.group(1); wc.variable = "location:" + wc.subject; }
        else if ((m = OWNER_JP.matcher(text)).find()) {
            String obj = m.group(1).trim();
            wc.subject = obj; wc.variable = "possession:" + obj;
        } else if ((m = OWNER_EN.matcher(text)).find()) {
            String obj = m.group(1).trim().replaceAll("\\?$", "");
            wc.subject = obj; wc.variable = "possession:" + obj;
        } else if ((m = EMOTION_JP.matcher(text)).find()) { wc.subject = m.group(1); wc.variable = "emotion:" + wc.subject; }
        else if ((m = EMOTION_EN.matcher(text)).find()) { wc.subject = m.group(1); wc.variable = "emotion:" + wc.subject; }
        else return null;
        BeliefEngine.Result r = world.beliefs.current(wc.variable, now, WorldModel.INF);
        wc.status = r.status; wc.confidence = r.confidence;
        wc.evidenceIds.addAll(r.independentIds.isEmpty() ? r.evidenceIds : r.independentIds);
        if (r.value != null && !r.status.equals(BeliefEngine.UNRESOLVED) && !r.status.equals(BeliefEngine.RETRACTED)) {
            wc.found = true; wc.value = String.valueOf(r.value);
        }
        return wc;
    }

    private String worldSentence(WorldClaim wc) {
        if (wc.variable.startsWith("location:")) return "Current world state: " + wc.subject + " is at " + wc.value + ".";
        if (wc.variable.startsWith("possession:")) return "Current world state: " + wc.value + " has the " + wc.subject + ".";
        if (wc.variable.startsWith("emotion:")) return "Current world state: " + wc.subject + " feels " + wc.value + ".";
        return "Current world state: " + wc.variable + " = " + wc.value + ".";
    }

    public Map<String, Object> exportPersistentState(long now) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (adaptation != null) m.put("user_settings", adaptation.exportUserSettings());
        if (persona != null) m.put("persona_traits", persona.traits().toMap());
        if (memory != null) m.put("memory_stats", memory.stats());
        m.put("turn_counter", turnCounter);
        return m;
    }
    @SuppressWarnings("unchecked")
    public void importPersistentState(Map<String, Object> state, long now) {
        if (state == null) return;
        if (adaptation != null && state.get("user_settings") instanceof Map<?, ?> us)
            adaptation.importUserSettings((Map<String, Object>) us, now);
        Object tc = state.get("turn_counter");
        if (tc instanceof Number n) turnCounter = Math.max(turnCounter, n.intValue());
    }

    public Map<String, Object> summary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("turns", totalTurns); m.put("events_extracted", totalEvents); m.put("world_emissions", totalWorldEmits);
        m.put("memory_hits", totalMemoryHits); m.put("memory_abstentions", totalAbstain);
        m.put("verification_drops", totalVerificationDrops);
        m.put("avg_estimated_tokens", totalTurns == 0 ? 0 : Math.round((double) totalTokens / totalTurns * 100.0) / 100.0);
        m.put("avg_rag_baseline_tokens", totalTurns == 0 ? 0 : Math.round((double) totalRagTokens / totalTurns * 100.0) / 100.0);
        m.put("token_reduction_fraction", totalRagTokens == 0 ? 0 : Math.round((1.0 - (double) totalTokens / totalRagTokens) * 10000.0) / 10000.0);
        long p95 = 0;
        if (!latencies.isEmpty()) {
            List<Long> sorted = new ArrayList<>(latencies); java.util.Collections.sort(sorted);
            int idx = Math.min(sorted.size() - 1, (int) Math.ceil(0.95 * sorted.size()) - 1);
            p95 = sorted.get(Math.max(0, idx));
        }
        m.put("p95_latency_ms", Math.round(p95 / 1e4) / 100.0);
        long sum = 0; for (long l : latencies) sum += l;
        m.put("avg_latency_ms", latencies.isEmpty() ? 0 : Math.round((double) sum / latencies.size() / 1e4) / 100.0);
        m.put("memory_stats", memory == null ? null : memory.stats());
        m.put("adaptation_audit_entries", adaptation == null ? 0 : adaptation.auditSize());
        m.put("adaptation_ignored_nonresponses", adaptation == null ? 0 : adaptation.ignoredNonResponses());
        return m;
    }

    public void flush() { if (memory != null) memory.flush(); }
    public void vacuum() { if (memory != null) memory.vacuum(); }
    @Override public void close() { if (memory != null) memory.close(); }
    private static String truncate(String s, int max) {
        if (s == null) return "";
        String t = s.replaceAll("\\s+", " ").trim();
        return t.length() <= max ? t : t.substring(0, Math.max(0, max - 1)) + "…";
    }
}
