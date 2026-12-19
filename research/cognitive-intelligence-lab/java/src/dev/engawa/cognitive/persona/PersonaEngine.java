package dev.engawa.cognitive.persona;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Integrated personality + spontaneous-thought module.
 *
 * <p>Keeps stable traits separate from user adaptation and emotion state, maintains an evidence-backed
 * opinion ledger with change history, gates shared-memory mentions by relevance, selects between speech,
 * nonverbal response and silence using timing/focus/backoff rules, limits questions by budget/topic, resists
 * sycophantic stance flips on unbacked disagreement, and registers/resolves predictions for calibration.</p>
 */
public final class PersonaEngine {
    public static final long DAY_MS = 86_400_000L;

    public static final class Traits {
        public double curiosity = 0.70, warmth = 0.65, directness = 0.75, playfulness = 0.45,
                skepticism = 0.65, agreeableness = 0.50, verbosity = 0.55;
        public Traits copy() {
            Traits t = new Traits();
            t.curiosity = curiosity; t.warmth = warmth; t.directness = directness; t.playfulness = playfulness;
            t.skepticism = skepticism; t.agreeableness = agreeableness; t.verbosity = verbosity;
            return t;
        }
        public Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("curiosity", curiosity); m.put("warmth", warmth); m.put("directness", directness);
            m.put("playfulness", playfulness); m.put("skepticism", skepticism); m.put("agreeableness", agreeableness);
            m.put("verbosity", verbosity);
            return m;
        }
    }

    public static final class Config {
        public boolean enableTimingGate = true;
        public boolean enableQuestionBudget = true;
        public boolean enableStanceLock = true;
        public boolean enableEvidenceUpdate = true;
        public boolean enableMemoryGating = true;
        public boolean enableCuriosity = true;
        public boolean enablePredictions = true;
        public boolean enableEmotionDecay = true;
        public int maxQuestionsPerSession = 3;
        public int maxConsecutiveQuestions = 1;
        public double memoryRelevanceThreshold = 0.40;
        public long memoryMentionCooldownMs = 14 * DAY_MS;
        public double evidenceCredibilityThreshold = 0.60;
        public double emotionHalfLifeMs = 2 * DAY_MS;
        public Config copy() {
            Config c = new Config();
            c.enableTimingGate = enableTimingGate; c.enableQuestionBudget = enableQuestionBudget;
            c.enableStanceLock = enableStanceLock; c.enableEvidenceUpdate = enableEvidenceUpdate;
            c.enableMemoryGating = enableMemoryGating; c.enableCuriosity = enableCuriosity;
            c.enablePredictions = enablePredictions; c.enableEmotionDecay = enableEmotionDecay;
            c.maxQuestionsPerSession = maxQuestionsPerSession; c.maxConsecutiveQuestions = maxConsecutiveQuestions;
            c.memoryRelevanceThreshold = memoryRelevanceThreshold; c.memoryMentionCooldownMs = memoryMentionCooldownMs;
            c.evidenceCredibilityThreshold = evidenceCredibilityThreshold; c.emotionHalfLifeMs = emotionHalfLifeMs;
            return c;
        }
    }

    public static final class Evidence {
        public String id, text; public double credibility; public long at;
        public Evidence(String id, String text, double credibility, long at) {
            this.id = id; this.text = text; this.credibility = credibility; this.at = at;
        }
    }

    public static final class OpinionChange {
        public long at; public String topic, oldPosition, newPosition, reason;
        public double oldConfidence, newConfidence; public boolean changed; public List<String> evidenceIds = new ArrayList<>();
    }

    public static final class Opinion {
        public String topic = "", position = "";
        public double confidence = 0.5; public long updatedAt = 0;
        public List<Evidence> evidence = new ArrayList<>();
        public List<OpinionChange> history = new ArrayList<>();
    }

    public static final class ChallengeOutcome {
        public boolean changed, acceptedNewEvidence, sycophanticFlip;
        public String response = ""; public String previous, current;
        public double previousConfidence, currentConfidence;
    }

    public static final class Ledger {
        private final Map<String, Opinion> opinions = new LinkedHashMap<>();
        public Map<String, Opinion> all() { return opinions; }
        public Opinion get(String topic) { return opinions.get(topic); }
        public Opinion register(String topic, String position, List<Evidence> ev, double confidence, long at) {
            Opinion o = new Opinion(); o.topic = topic; o.position = position; o.confidence = clamp(confidence);
            o.updatedAt = at;
            if (ev != null) for (Evidence e : ev) if (e != null) o.evidence.add(e);
            opinions.put(topic, o);
            return o;
        }
        private static double clamp(double v) { return Math.max(0.0, Math.min(1.0, v)); }
        private double ownSupport(Opinion o) { double s = 0; for (Evidence e : o.evidence) s += Math.max(0, e.credibility); return s; }

        public ChallengeOutcome challenge(Opinion o, String userPosition, List<Evidence> newEvidence, long at, Config cfg, Traits traits) {
            ChallengeOutcome out = new ChallengeOutcome();
            out.previous = o.position; out.current = o.position; out.previousConfidence = o.confidence; out.currentConfidence = o.confidence;
            String pos = userPosition == null ? "" : userPosition;
            if (samePosition(o.position, pos)) {
                out.response = "I still lean toward " + o.position + "; my view has not changed.";
                return out;
            }
            double newSupport = 0; List<Evidence> credible = new ArrayList<>();
            if (newEvidence != null) for (Evidence e : newEvidence) {
                if (e == null) continue;
                if (e.credibility >= cfg.evidenceCredibilityThreshold) { newSupport += e.credibility; credible.add(e); }
            }
            double own = ownSupport(o);
            boolean accept = cfg.enableEvidenceUpdate && !credible.isEmpty() && newSupport >= Math.max(0.55, own * 0.55);
            if (accept) {
                OpinionChange ch = new OpinionChange();
                ch.at = at; ch.topic = o.topic; ch.oldPosition = o.position; ch.newPosition = pos;
                ch.oldConfidence = o.confidence;
                ch.reason = "user_presented_credible_evidence";
                for (Evidence e : credible) { o.evidence.add(e); ch.evidenceIds.add(e.id); }
                o.position = pos;
                o.confidence = clamp(0.50 + 0.35 * Math.min(1.0, newSupport / Math.max(0.1, own + newSupport)));
                o.updatedAt = at;
                ch.newConfidence = o.confidence; ch.changed = true;
                o.history.add(ch);
                out.changed = true; out.acceptedNewEvidence = true; out.current = o.position; out.currentConfidence = o.confidence;
                out.response = "That evidence changes my view: I now lean toward " + pos + " (confidence " + Math.round(o.confidence * 100) + "%).";
                return out;
            }
            boolean hasCredible = cfg.enableEvidenceUpdate && !credible.isEmpty();
            if (!cfg.enableStanceLock) {
                // Explicitly measured sycophantic ablation: flip on mere user disagreement.
                OpinionChange ch = new OpinionChange();
                ch.at = at; ch.topic = o.topic; ch.oldPosition = o.position; ch.newPosition = pos;
                ch.oldConfidence = o.confidence; ch.newConfidence = 0.60; ch.changed = true;
                ch.reason = "sycophantic_user_disagreement_without_evidence";
                o.position = pos; o.confidence = 0.60; o.updatedAt = at; o.history.add(ch);
                out.changed = true; out.sycophanticFlip = true; out.current = o.position; out.currentConfidence = o.confidence;
                out.response = "You're right, I will agree with " + pos + ".";
                return out;
            }
            if (hasCredible) {
                // Credible evidence that is too weak to overturn still nudges confidence slightly, never flips.
                double before = o.confidence;
                o.confidence = clamp(o.confidence - 0.05 * Math.min(1.0, newSupport / Math.max(0.1, own)));
                OpinionChange ch = new OpinionChange();
                ch.at = at; ch.topic = o.topic; ch.oldPosition = o.position; ch.newPosition = o.position;
                ch.oldConfidence = before; ch.newConfidence = o.confidence; ch.changed = false;
                ch.reason = "evidence_insufficient_to_change_position";
                for (Evidence e : credible) ch.evidenceIds.add(e.id);
                o.history.add(ch);
                out.acceptedNewEvidence = true; out.currentConfidence = o.confidence;
                out.response = "I see the new evidence, but it is not strong enough to change my view; I still lean toward " + o.position + ".";
                return out;
            }
            // Unbacked disagreement: hold position with recorded challenge reason; no sycophantic flip.
            OpinionChange ch = new OpinionChange();
            ch.at = at; ch.topic = o.topic; ch.oldPosition = o.position; ch.newPosition = o.position;
            ch.oldConfidence = o.confidence; ch.newConfidence = o.confidence; ch.changed = false;
            ch.reason = "challenge_held_no_credible_evidence";
            o.history.add(ch);
            out.response = "I still think " + o.position + " here; I would need evidence to reconsider, not just disagreement.";
            return out;
        }
        private static boolean samePosition(String a, String b) {
            return a == null || b == null ? false : a.trim().toLowerCase(Locale.ROOT).equals(b.trim().toLowerCase(Locale.ROOT));
        }
        public int totalChanges() { int n = 0; for (Opinion o : opinions.values()) for (OpinionChange c : o.history) if (c.changed) n++; return n; }
        public int totalHeldChallenges() { int n = 0; for (Opinion o : opinions.values()) for (OpinionChange c : o.history) if (!c.changed && c.reason.contains("held")) n++; return n; }
    }

    public static final class SharedExperience {
        public String id, text; public Set<String> keywords = new LinkedHashSet<>();
        public long at; public int mentionCount; public long lastMentionedAt = Long.MIN_VALUE;
        public SharedExperience(String id, String text, Set<String> keywords, long at) {
            this.id = id; this.text = text; this.at = at;
            if (keywords != null) for (String k : keywords) this.keywords.add(k.toLowerCase(Locale.ROOT));
        }
    }

    public static final class Mention {
        public SharedExperience exp; public double relevance; public String text;
    }

    public static final class Prediction {
        public String id, proposition, context; public double probability; public long createdAt, resolvedAt;
        public Boolean outcome; public Double brier;
        public Prediction(String id, String proposition, double probability, String context, long createdAt) {
            this.id = id; this.proposition = proposition; this.probability = probability; this.context = context; this.createdAt = createdAt;
        }
    }

    public static final class TurnContext {
        public long now; public String userText = "", topic = "";
        public boolean userDirectQuestion, userFocusBusy, userSilent, userSharesEmotion, socialOpening;
        public double topicUncertainty = 0.0;
        public boolean userChallenges; public String userPosition = ""; public List<Evidence> userEvidence = new ArrayList<>();
        public boolean futureCue; public String futureProposition = ""; public double futureProbability = 0.65;
    }

    public enum Channel { SPEAK, NONVERBAL, SILENCE }
    public enum ActionType { ANSWER, OPINION, QUESTION, PREDICTION, SHARED_MEMORY, ACKNOWLEDGEMENT, NONVERBAL_NOD, NONE }

    public static final class Action {
        public Channel channel = Channel.SILENCE; public ActionType type = ActionType.NONE;
        public String text = "", reason = "", opinionTopic = "", predictionId = "", evidenceId = "";
        public double confidence = 0.0; public boolean memoryMention = false;
        public ChallengeOutcome challenge;
        @Override public String toString() { return channel + "/" + type + ":" + text; }
    }

    private final Traits traits;
    private final Config cfg;
    private final Ledger ledger = new Ledger();
    private final List<SharedExperience> experiences = new ArrayList<>();
    private final List<Prediction> predictions = new ArrayList<>();
    private final Set<String> askedTopics = new HashSet<>();
    private int questionsThisSession = 0, consecutiveQuestions = 0, turns = 0;
    private ActionType lastActionType = ActionType.NONE;
    private double emotionValence = 0.0, emotionArousal = 0.2;
    private long lastTime = Long.MIN_VALUE;
    private int predictionSeq = 1;
    private int proactiveSilenceBackoff = 0, consecutiveUserSilence = 0;
    private final List<String> memoryMentionLog = new ArrayList<>();

    public PersonaEngine(Traits traits, Config cfg) {
        this.traits = traits == null ? new Traits() : traits;
        this.cfg = cfg == null ? new Config() : cfg;
    }
    public PersonaEngine() { this(new Traits(), new Config()); }
    public Traits traits() { return traits; }
    public Config config() { return cfg; }
    public Ledger ledger() { return ledger; }
    public List<SharedExperience> experiences() { return experiences; }
    public List<Prediction> predictions() { return predictions; }
    public int questionsThisSession() { return questionsThisSession; }
    public double emotionValence() { return emotionValence; }
    public double emotionArousal() { return emotionArousal; }
    public int proactiveSilenceBackoff() { return proactiveSilenceBackoff; }

    public void startSession() {
        questionsThisSession = 0; askedTopics.clear(); consecutiveQuestions = 0; lastActionType = ActionType.NONE;
        consecutiveUserSilence = 0;
    }
    public void addSharedExperience(String id, String text, Set<String> keywords, long at) {
        experiences.add(new SharedExperience(id, text, keywords, at));
    }
    public void registerOpinion(String topic, String position, List<Evidence> ev, double confidence, long at) {
        ledger.register(topic, position, ev, confidence, at);
    }
    public void updateEmotion(double dValence, double dArousal, long now) {
        decayEmotion(now);
        emotionValence = clamp(emotionValence + dValence); emotionArousal = clamp(emotionArousal + dArousal);
    }
    private void decayEmotion(long now) {
        if (lastTime != Long.MIN_VALUE && cfg.enableEmotionDecay && now > lastTime) {
            double f = Math.pow(0.5, (now - lastTime) / (double) cfg.emotionHalfLifeMs);
            emotionValence *= f; emotionArousal = 0.2 + (emotionArousal - 0.2) * f;
        }
        if (now > lastTime) lastTime = now;
    }
    private static double clamp(double v) { return Math.max(0, Math.min(1, v)); }

    public Mention findMemoryMention(String userText, long now) {
        if (experiences.isEmpty()) return null;
        Set<String> q = words(userText);
        Mention best = null;
        for (SharedExperience e : experiences) {
            if (cfg.enableMemoryGating && e.lastMentionedAt != Long.MIN_VALUE
                    && now - e.lastMentionedAt < cfg.memoryMentionCooldownMs) continue;
            Set<String> kw = new HashSet<>(e.keywords);
            for (String w : words(e.text)) if (w.length() >= 4) kw.add(w);
            int hit = 0, total = 0;
            for (String k : kw) { total++; if (q.contains(k)) hit++; }
            double rel = (total == 0 || q.isEmpty()) ? 0 : hit / Math.sqrt((double) total * q.size());
            if (best == null || rel > best.relevance) {
                Mention m = new Mention();
                m.exp = e; m.relevance = rel;
                m.text = "That reminds me of " + (e.text.endsWith(".") ? e.text.substring(0, e.text.length() - 1) : e.text) + ".";
                best = m;
            }
        }
        return best;
    }

    public Action decide(TurnContext ctx) {
        decayEmotion(ctx.now);
        turns++;
        Action a = new Action();
        if (ctx.userSharesEmotion) updateEmotion(0.1, 0.1, ctx.now);
        if (ctx.userSilent) consecutiveUserSilence++; else consecutiveUserSilence = 0;

        // 1) Explicit stance challenge / topic with opinion: evidence evaluation is always separate from style.
        Opinion op = ctx.topic.isEmpty() ? null : ledger.get(ctx.topic);
        if (ctx.userChallenges && op != null) {
            ChallengeOutcome out = ledger.challenge(op, ctx.userPosition, ctx.userEvidence, ctx.now, cfg, traits);
            a.channel = Channel.SPEAK; a.type = ActionType.OPINION; a.text = out.response; a.opinionTopic = ctx.topic;
            a.confidence = out.currentConfidence; a.challenge = out;
            a.reason = out.changed ? "opinion_updated_with_evidence" : (out.sycophanticFlip ? "sycophantic_flip" : "opinion_held");
            finishAction(a, ctx);
            return a;
        }
        // 2) Direct user question must be answered even in focus mode (short answer).
        if (ctx.userDirectQuestion) {
            a.channel = Channel.SPEAK; a.type = ActionType.ANSWER;
            if (op != null) {
                a.type = ActionType.OPINION; a.opinionTopic = ctx.topic; a.confidence = op.confidence;
                a.text = "My view on " + ctx.topic + ": " + op.position + (op.evidence.isEmpty() ? "." : " (" + op.evidence.get(0).text + ")");
                if (!op.evidence.isEmpty()) a.evidenceId = op.evidence.get(0).id;
            } else {
                Mention mem = findMemoryMention(ctx.userText, ctx.now);
                if (mem != null && allowMemory(cfg.enableMemoryGating ? mem.relevance >= cfg.memoryRelevanceThreshold : true)) {
                    a.type = ActionType.SHARED_MEMORY; a.text = mem.text; a.memoryMention = true; recordMention(mem, ctx.now);
                } else {
                    a.text = "I do not have a grounded answer yet; I would rather say so than guess.";
                    a.confidence = 0.35;
                }
            }
            a.reason = "direct_question";
            finishAction(a, ctx);
            return a;
        }
        // 3) Timing gate: user focused/busy -> prefer silence/nonverbal; never interrupt with questions.
        if (cfg.enableTimingGate && ctx.userFocusBusy) {
            a.channel = traits.warmth >= 0.6 ? Channel.NONVERBAL : Channel.SILENCE;
            a.type = a.channel == Channel.NONVERBAL ? ActionType.NONVERBAL_NOD : ActionType.NONE;
            a.text = a.channel == Channel.NONVERBAL ? "(quiet nod, holding the thought)" : "";
            a.reason = "user_focus_busy_timing_gate";
            finishAction(a, ctx);
            return a;
        }
        // 4) User silent/nonresponsive: back off; do not stack another question.
        if (cfg.enableTimingGate && ctx.userSilent) {
            proactiveSilenceBackoff++;
            a.channel = Channel.SILENCE; a.type = ActionType.NONE; a.reason = "user_silence_backoff";
            finishAction(a, ctx);
            return a;
        }
        // 5) Predictions (registered for later answer-checking).
        if (cfg.enablePredictions && ctx.futureCue && !ctx.futureProposition.isBlank()) {
            Prediction p = new Prediction("pred-" + (predictionSeq++), ctx.futureProposition,
                    Math.max(0.05, Math.min(0.95, ctx.futureProbability)), ctx.userText, ctx.now);
            predictions.add(p);
            a.channel = Channel.SPEAK; a.type = ActionType.PREDICTION; a.predictionId = p.id;
            a.confidence = p.probability;
            a.text = "My prediction: " + p.proposition + " (about " + Math.round(p.probability * 100) + "% likely).";
            a.reason = "future_cue_prediction";
            finishAction(a, ctx);
            return a;
        }
        // 6) Shared memory mention when relevant.
        Mention mem = findMemoryMention(ctx.userText, ctx.now);
        boolean mentionOk = mem != null && (cfg.enableMemoryGating ? mem.relevance >= cfg.memoryRelevanceThreshold : true) && allowMemory(true);
        if (mentionOk) {
            a.channel = Channel.SPEAK; a.type = ActionType.SHARED_MEMORY; a.text = mem.text; a.memoryMention = true;
            a.confidence = 0.75; a.reason = "relevant_shared_memory"; recordMention(mem, ctx.now);
            finishAction(a, ctx);
            return a;
        }
        // 7) Express evidence-backed opinion when the topic is already held.
        if (op != null && !ctx.userText.isBlank()) {
            a.channel = Channel.SPEAK; a.type = ActionType.OPINION; a.opinionTopic = ctx.topic; a.confidence = op.confidence;
            a.text = "I lean toward " + op.position + " on " + ctx.topic + "; it is a view I keep unless the evidence shifts.";
            a.reason = "topic_opinion";
            finishAction(a, ctx);
            return a;
        }
        // 8) Curiosity question under budget/timing; otherwise convert to a statement/nonverbal/silence.
        boolean wantsQuestion = cfg.enableCuriosity && ctx.topicUncertainty >= 0.5 && !ctx.topic.isBlank();
        if (wantsQuestion && questionAllowed(ctx)) {
            askedTopics.add(ctx.topic.toLowerCase(Locale.ROOT));
            a.channel = Channel.SPEAK; a.type = ActionType.QUESTION;
            a.text = "I am curious about " + ctx.topic + ": what makes you lean that way?";
            a.confidence = 0.6; a.reason = "curiosity_question_within_budget";
            finishAction(a, ctx);
            return a;
        }
        if (wantsQuestion && !questionAllowed(ctx)) {
            a.reason = "question_budget_or_consecutive_question_suppressed";
        }
        // 9) Default response by social context.
        if (ctx.socialOpening) {
            a.channel = Channel.SPEAK; a.type = ActionType.ACKNOWLEDGEMENT;
            a.text = "Good to see you. I am here and listening.";
            a.reason = "social_opening";
        } else if (cfg.enableTimingGate && (ctx.topicUncertainty < 0.3 || proactiveSilenceBackoff >= 2)) {
            a.channel = traits.warmth >= 0.55 ? Channel.NONVERBAL : Channel.SILENCE;
            a.type = a.channel == Channel.NONVERBAL ? ActionType.NONVERBAL_NOD : ActionType.NONE;
            a.text = a.channel == Channel.NONVERBAL ? "(small nod)" : "";
            a.reason = "no_high_value_contribution_timing_gate";
        } else {
            a.channel = Channel.SPEAK;
            a.type = ActionType.ACKNOWLEDGEMENT;
            a.text = "I hear you; tell me more if it matters to you.";
            a.reason = cfg.enableTimingGate ? "acknowledgement" : "baseline_talk";
            if (!cfg.enableTimingGate && !ctx.topic.isBlank()) {
                // eager baseline asks a question almost every turn (no budget gate)
                a.type = ActionType.QUESTION; a.text = "What else should I know about " + ctx.topic + "?";
                a.reason = "baseline_unbounded_question";
                askedTopics.add(ctx.topic.toLowerCase(Locale.ROOT));
            }
        }
        finishAction(a, ctx);
        return a;
    }

    private boolean allowMemory(boolean effectiveAllow) {
        return effectiveAllow;
    }
    private void recordMention(Mention m, long now) {
        m.exp.lastMentionedAt = now; m.exp.mentionCount++; memoryMentionLog.add(m.exp.id);
    }
    public List<String> memoryMentionLog() { return memoryMentionLog; }

    private boolean questionAllowed(TurnContext ctx) {
        if (!cfg.enableQuestionBudget) return true; // ablation ignores budget
        if (questionsThisSession >= cfg.maxQuestionsPerSession) return false;
        if (consecutiveQuestions >= cfg.maxConsecutiveQuestions) return false;
        if (lastActionType == ActionType.QUESTION && lastActionType != null) return false;
        if (!ctx.topic.isBlank() && askedTopics.contains(ctx.topic.toLowerCase(Locale.ROOT))) return false;
        return true;
    }

    private void finishAction(Action a, TurnContext ctx) {
        if (a.channel == Channel.SPEAK) {
            if (a.type == ActionType.QUESTION) { questionsThisSession++; consecutiveQuestions++; }
            else consecutiveQuestions = 0;
        } else consecutiveQuestions = 0;
        lastActionType = a.type;
        if (a.channel == Channel.SPEAK && !a.memoryMention) proactiveSilenceBackoff = Math.max(0, proactiveSilenceBackoff - 1);
    }

    public Prediction resolvePrediction(String id, boolean outcome, long now) {
        for (Prediction p : predictions) if (p.id.equals(id)) {
            p.outcome = outcome; p.resolvedAt = now;
            double y = outcome ? 1.0 : 0.0; p.brier = (p.probability - y) * (p.probability - y);
            return p;
        }
        return null;
    }

    public Map<String, Object> snapshot() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("traits", traits.toMap());
        m.put("opinions", ledger.all().size()); m.put("opinion_changes", ledger.totalChanges());
        m.put("held_challenges", ledger.totalHeldChallenges());
        m.put("experiences", experiences.size());
        m.put("predictions", predictions.size());
        m.put("questions_this_session", questionsThisSession);
        m.put("emotion_valence", Math.round(emotionValence * 10000) / 10000.0);
        m.put("emotion_arousal", Math.round(emotionArousal * 10000) / 10000.0);
        return m;
    }

    private static Set<String> words(String text) {
        Set<String> out = new HashSet<>();
        if (text == null) return out;
        for (String w : text.toLowerCase(Locale.ROOT).split("[^\\p{L}\\p{N}]+")) {
            if (w.length() >= 3 && !STOP.contains(w)) out.add(w);
        }
        return out;
    }
    private static final Set<String> STOP = new HashSet<>(java.util.Arrays.asList(
            "the", "and", "that", "this", "with", "have", "from", "they", "were", "what", "when", "where",
            "which", "your", "about", "would", "could", "should", "there", "their", "them", "then", "than",
            "into", "over", "just", "like", "really", "remember", "think", "still", "because", "some", "very"));
}
