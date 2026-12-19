package dev.engawa.cognitive.emotion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable-by-contract appraisal input for one observed (or anticipated) event.
 *
 * <p>This object describes <b>facts and appraisals</b> (what happened, what was expected, who did
 * what to whom, relationship/history context, foreshadow/prediction signals). It is separate from
 * feelings: {@link OccAppraisalEngine} only reads these fields and never writes them. The
 * {@code facts} / {@code factConfidences} maps are carried for the caller's benefit and for
 * immutability checks; no emotion module writes to observed facts or their confidence.</p>
 *
 * <p>Appraisal theory grounding: OCC (Ortony, Clore &amp; Collins 1988) distinguishes appraisals of
 * events (desirability, prospect, confirmation), agents' actions (praiseworthiness, norms) and
 * objects (appealingness). Appraisal-theory variables (goal relevance, expectation, agency,
 * controllability/coping, novelty/unexpectedness) follow the appraisal-structure tradition
 * (e.g., Roseman, Smith &amp; Ellsworth, Scherer, Lazarus); this class is a compact research
 * encoding of those variables, not a psychological instrument.</p>
 */
public final class AppraisalInput {
    public static final String PREDICTION_NONE = "none";
    public static final String PREDICTION_HIT = "hit";
    public static final String PREDICTION_MISS = "miss";

    /** One past shared experience used as relationship context. */
    public static final class SharedExperience {
        public final String label;
        public final double valence; // -1 (bad shared memory) .. +1 (good shared memory)
        public final double weight;  // 0..1 salience of this memory

        public SharedExperience(String label, double valence, double weight) {
            this.label = label == null ? "" : label;
            this.valence = Math.max(-1.0, Math.min(1.0, valence));
            this.weight = Math.max(0.0, Math.min(1.0, weight));
        }
    }

    public String eventId = "";

    // ---- event / goal structure (well-being appraisals)
    /** true = the event was observed to have happened; false = it is still anticipated (prospect). */
    public boolean outcomeObserved = true;
    /** Goal relevance 0..1 (how much the event matters to current goals). */
    public double goalRelevance = 0.7;
    /** Observed event desirability -1..+1 (if outcomeObserved == false this is ignored). */
    public double desirability = 0.0;

    // ---- expectation / prior probability structure
    /** Expected desirability of the event before it happened: + hoped-for good, - feared bad. */
    public double expectedDesirability = 0.0;
    /** Subjective probability 0..1 of the expected outcome; 0 disables expectation contrast. */
    public double expectationProbability = 0.0;

    // ---- appraisal-theory variables
    /** 0..1 how much the agent can still act on the situation. */
    public double controllability = 0.5;
    /** 0..1 coping potential (resources to deal with the event/outcome). */
    public double coping = 0.5;
    /** 0..1 novelty of the event. */
    public double novelty = 0.0;
    /** 0..1 reliability of the observed evidence (calibrates output confidence, not intensity). */
    public double evidenceConfidence = 0.9;

    // ---- agency / character action
    public boolean agentAction = false;
    /** "self" for the AI character's own action, otherwise an agent/person identifier. */
    public String agent = "";
    /** Patient / target of the action (recorded for explanation; not used as an intensity input). */
    public String patient = "";
    /** Valence of the action itself -1..+1 (helpful .. harmful). */
    public double actionValence = 0.0;
    /** Norm compatibility -1..+1 (+1 norm-conforming, -1 norm-violating). */
    public double normCompatibility = 0.0;
    /** Explicit praiseworthiness -1..+1; if NaN it is derived from actionValence and normCompatibility. */
    public double praiseworthiness = Double.NaN;

    // ---- relationship / person evaluation before this event
    /** Liking -1..+1. */
    public double liking = 0.0;
    /** Trust -1..+1. */
    public double trust = 0.0;
    /** Wariness 0..1. */
    public double wary = 0.0;
    /** Prior anger toward the agent 0..1. */
    public double priorAnger = 0.0;
    /** How salient the enduring attitude toward the person/object is (0..1) for love/hate. */
    public double objectSalience = 0.1;

    // ---- past shared experiences
    public final List<SharedExperience> sharedHistory = new ArrayList<>();

    // ---- foreshadow (world-model narrative setup / payoff)
    public boolean foreshadowActive = false;
    public boolean foreshadowResolved = false;
    /** Tone promised by the foreshadow -1..+1. */
    public double foreshadowValence = 0.0;
    /** Realized payoff tone -1..+1 when foreshadowResolved == true. */
    public double foreshadowPayoffValence = 0.0;

    // ---- prediction signal (world-model prediction hit/miss)
    /** one of PREDICTION_NONE / PREDICTION_HIT / PREDICTION_MISS. */
    public String predictionStatus = PREDICTION_NONE;
    /** Valence of the outcome that was predicted -1..+1. */
    public double predictionValence = 0.0;
    /** Confidence of the prediction 0..1. */
    public double predictionConfidence = 0.0;

    // ---- observed facts (never written by emotion code)
    public final Map<String, Object> facts = new LinkedHashMap<>();
    public final Map<String, Double> factConfidences = new LinkedHashMap<>();

    // ------------------------------------------------------------------ fluent builders

    public AppraisalInput id(String id) { eventId = id == null ? "" : id; return this; }
    public AppraisalInput goal(double relevance) { goalRelevance = relevance; return this; }
    public AppraisalInput desire(double d) { desirability = d; return this; }
    public AppraisalInput prospective() { outcomeObserved = false; return this; }
    public AppraisalInput expect(double expected, double probability) {
        expectedDesirability = expected; expectationProbability = probability; return this;
    }
    public AppraisalInput control(double ctrl, double cope) { controllability = ctrl; coping = cope; return this; }
    public AppraisalInput novelty(double n) { novelty = n; return this; }
    public AppraisalInput evidence(double c) { evidenceConfidence = c; return this; }

    public AppraisalInput selfAction(double actionValence, double normCompatibility) {
        agentAction = true; agent = "self"; this.actionValence = actionValence; this.normCompatibility = normCompatibility;
        praiseworthiness = Double.NaN; return this;
    }
    public AppraisalInput otherAction(String agent, String patient, double actionValence, double normCompatibility) {
        agentAction = true; this.agent = agent == null ? "" : agent; this.patient = patient == null ? "" : patient;
        this.actionValence = actionValence; this.normCompatibility = normCompatibility; praiseworthiness = Double.NaN; return this;
    }
    public AppraisalInput praiseworthiness(double pw) { praiseworthiness = pw; return this; }

    public AppraisalInput relation(double liking, double trust, double wary, double priorAnger) {
        this.liking = liking; this.trust = trust; this.wary = wary; this.priorAnger = priorAnger; return this;
    }
    public AppraisalInput objectSalience(double s) { objectSalience = s; return this; }
    public AppraisalInput history(String label, double valence, double weight) {
        sharedHistory.add(new SharedExperience(label, valence, weight)); return this;
    }

    public AppraisalInput foreshadowOpen(double valence) {
        foreshadowActive = true; foreshadowResolved = false; foreshadowValence = valence; return this;
    }
    public AppraisalInput foreshadowPayoff(double foreshadowValence, double payoffValence) {
        foreshadowActive = true; foreshadowResolved = true;
        this.foreshadowValence = foreshadowValence; this.foreshadowPayoffValence = payoffValence; return this;
    }

    public AppraisalInput prediction(String status, double valence, double confidence) {
        predictionStatus = status == null ? PREDICTION_NONE : status; predictionValence = valence; predictionConfidence = confidence; return this;
    }

    public AppraisalInput fact(String key, Object value, double confidence) {
        facts.put(key, value); factConfidences.put(key, confidence); return this;
    }
}
