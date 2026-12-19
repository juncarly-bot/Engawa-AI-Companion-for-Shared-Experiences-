package dev.engawa.cognitive.emotion;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * OCC / appraisal-theory emotion engine (research reference).
 *
 * <p>Facts and feelings are separated by construction: {@link AppraisalInput} is an observed-event
 * appraisal record, and {@link #appraise(AppraisalInput, long)} only <i>reads</i> it and returns an
 * {@link EmotionReading}. No observed fact or fact confidence is ever written by this class.</p>
 *
 * <p>Structure (Ortony, Clore &amp; Collins 1988):</p>
 * <ul>
 *   <li><b>Well-being</b>: joy / distress from goal relevance and event desirability;
 *       hope / fear for prospective events (expectation x probability).</li>
 *   <li><b>Expectation contrast</b>: satisfaction (hope confirmed), disappointment (hope
 *       disconfirmed), relief (fear disconfirmed / feared outcome avoided), fear_confirmed
 *       (fear confirmed).</li>
 *   <li><b>Attribution</b>: pride / shame for the self's praiseworthy / blameworthy action;
 *       admiration / reproach for another agent's action; gratitude = positive outcome +
 *       praiseworthy other-agent action (modulated by warmth); anger = negative outcome +
 *       blameworthy other-agent action (modulated by grudge).</li>
 *   <li><b>Object / relationship</b>: love / hate as enduring attitude from relationship
 *       evaluation plus shared history, weighted by object salience.</li>
 *   <li><b>Surprise</b>: disconfirmation (|actual - expected| x probability) and novelty; kept as
 *       a brief, low half-life cognitive-affective state (OCC does not treat surprise as a basic
 *       emotion, so it is deliberately down-weighted against the resolution emotions).</li>
 *   <li><b>Appraisal-theory modulators</b>: controllability / coping modulate fear, hope, anger,
 *       pride, shame, distress; shared-history resonance colours joy/distress; foreshadow payoff
 *       and prediction hit/miss signals add resolution emotions and surprise.</li>
 * </ul>
 *
 * <p>Continuity: each emotion has its own half-life; events add to the decayed residual state, so
 * a second event composes with the afterglow of the first. All computation is deterministic and
 * only uses virtual time supplied by the caller.</p>
 */
public final class OccAppraisalEngine implements EmotionModel {
    // indices
    private static final int JOY = idx(EmotionReading.JOY), DISTRESS = idx(EmotionReading.DISTRESS),
            HOPE = idx(EmotionReading.HOPE), FEAR = idx(EmotionReading.FEAR),
            SAT = idx(EmotionReading.SATISFACTION), DIS = idx(EmotionReading.DISAPPOINTMENT),
            RELIEF = idx(EmotionReading.RELIEF), FCONF = idx(EmotionReading.FEAR_CONFIRMED),
            GRAT = idx(EmotionReading.GRATITUDE), ANGER = idx(EmotionReading.ANGER),
            PRIDE = idx(EmotionReading.PRIDE), SHAME = idx(EmotionReading.SHAME),
            ADMIRE = idx(EmotionReading.ADMIRATION), REPROACH = idx(EmotionReading.REPROACH),
            LOVE = idx(EmotionReading.LOVE), HATE = idx(EmotionReading.HATE), SURPRISE = idx(EmotionReading.SURPRISE);

    private static int idx(String name) { return EmotionReading.idx(name); }

    /** Virtual-time half-lives in milliseconds. */
    public static final double[] HALF_LIFE_MS = new double[EmotionReading.DIM];
    static {
        double minute = 60_000.0, hour = 3_600_000.0;
        HALF_LIFE_MS[JOY] = 20 * minute;
        HALF_LIFE_MS[DISTRESS] = 30 * minute;
        HALF_LIFE_MS[HOPE] = 15 * minute;
        HALF_LIFE_MS[FEAR] = 15 * minute;
        HALF_LIFE_MS[SAT] = 12 * minute;
        HALF_LIFE_MS[DIS] = 15 * minute;
        HALF_LIFE_MS[RELIEF] = 8 * minute;
        HALF_LIFE_MS[FCONF] = 12 * minute;
        HALF_LIFE_MS[GRAT] = 25 * minute;
        HALF_LIFE_MS[ANGER] = 30 * minute;
        HALF_LIFE_MS[PRIDE] = 40 * minute;
        HALF_LIFE_MS[SHAME] = 40 * minute;
        HALF_LIFE_MS[ADMIRE] = 20 * minute;
        HALF_LIFE_MS[REPROACH] = 20 * minute;
        HALF_LIFE_MS[LOVE] = 12 * hour;
        HALF_LIFE_MS[HATE] = 12 * hour;
        HALF_LIFE_MS[SURPRISE] = 20_000.0; // 20 seconds, deliberately brief
    }

    /** Below this max intensity a reading is reported as neutral. */
    public static final double NEUTRAL_THRESHOLD = 0.08;

    // ------------------------------------------------------------------ configuration / ablations

    public static final class Config {
        public boolean useExpectationContrast = true;
        public boolean useRelationship = true;
        public boolean useSharedHistory = true;
        public boolean useForeshadowPrediction = true;

        public static Config full() { return new Config(); }
        public static Config noExpectationContrast() { Config c = new Config(); c.useExpectationContrast = false; return c; }
        public static Config noRelationship() { Config c = new Config(); c.useRelationship = false; return c; }
        public static Config noSharedHistory() { Config c = new Config(); c.useSharedHistory = false; return c; }
        public static Config noForeshadowPrediction() { Config c = new Config(); c.useForeshadowPrediction = false; return c; }

        public Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("use_expectation_contrast", useExpectationContrast);
            m.put("use_relationship", useRelationship);
            m.put("use_shared_history", useSharedHistory);
            m.put("use_foreshadow_prediction", useForeshadowPrediction);
            return m;
        }
    }

    // ------------------------------------------------------------------ state

    private final String modelName;
    private final Config config;
    private final double[] levels = new double[EmotionReading.DIM];
    private long lastUpdate = Long.MIN_VALUE;
    private int events = 0;

    public OccAppraisalEngine(String modelName, Config config) {
        this.modelName = modelName == null ? "occ_appraisal" : modelName;
        this.config = config == null ? new Config() : config;
    }

    public static OccAppraisalEngine full() { return new OccAppraisalEngine("occ_appraisal_full", Config.full()); }
    public static OccAppraisalEngine full(String name) { return new OccAppraisalEngine(name, Config.full()); }
    public static OccAppraisalEngine ablation(String name, Config config) { return new OccAppraisalEngine(name, config); }

    @Override public String name() { return modelName; }
    public Config config() { return config; }

    @Override public void reset() {
        java.util.Arrays.fill(levels, 0.0);
        lastUpdate = Long.MIN_VALUE;
        events = 0;
    }

    public int eventsObserved() { return events; }
    public long lastUpdate() { return lastUpdate; }

    // ------------------------------------------------------------------ decay / continuity

    private void decay(long now) {
        if (lastUpdate == Long.MIN_VALUE) { lastUpdate = now; return; }
        long elapsed = now - lastUpdate;
        if (elapsed <= 0) return;
        for (int i = 0; i < levels.length; i++) {
            if (levels[i] <= 0) continue;
            levels[i] *= Math.pow(0.5, elapsed / HALF_LIFE_MS[i]);
            if (levels[i] < 0.0005) levels[i] = 0.0;
        }
        lastUpdate = now;
    }

    /** Current continuity state after virtual-time decay, without adding a new event. */
    public EmotionReading snapshot(long now) {
        long prev = lastUpdate;
        decay(now);
        if (prev == Long.MIN_VALUE) lastUpdate = Long.MIN_VALUE; // a pure snapshot does not start the clock
        return buildReading(levels, now, "snapshot(decayed state)", List.of("virtual_time_decay", "elapsed_ms=" + (prev == Long.MIN_VALUE ? 0 : Math.max(0, now - prev))), 0.9);
    }

    // ------------------------------------------------------------------ appraise

    @Override
    public EmotionReading appraise(AppraisalInput in, long now) {
        if (in == null) in = new AppraisalInput();
        decay(now);
        List<String> factors = new ArrayList<>();
        double[] target = computeTargets(in, config, factors);
        synchronized (levels) {
            for (int i = 0; i < levels.length; i++) {
                levels[i] = clamp01(levels[i] + target[i]);
            }
            events++;
            double conf = confidence(levels, in.evidenceConfidence);
            EmotionReading r = buildReading(levels, now, explanation(levels, target, factors, in), factors, in.evidenceConfidence);
            return r;
        }
    }

    /** Pure target intensities for one input (no continuity state, does not mutate the engine). */
    public double[] instantaneousTargets(AppraisalInput in, List<String> factorsOut) {
        return computeTargets(in, config, factorsOut == null ? new ArrayList<>() : factorsOut);
    }

    // ------------------------------------------------------------------ OCC computation

    /**
     * Computes the appraisal -> OCC emotion target vector. Package-private static so the legacy
     * baseline and diagnostics can reuse the vocabulary without inheriting the equations.
     */
    static double[] computeTargets(AppraisalInput in, Config cfg, List<String> factors) {
        double[] e = new double[EmotionReading.DIM];
        double g = clamp01(in.goalRelevance);
        double d = clamp(in.desirability, -1, 1);
        double pos = Math.max(0, d), neg = Math.max(0, -d);
        double coping = clamp01(in.coping), ctrl = clamp01(in.controllability);
        double novelty = clamp01(in.novelty);
        double E = clamp(in.expectedDesirability, -1, 1);
        double P = clamp01(in.expectationProbability);
        boolean expOn = cfg.useExpectationContrast && P > 1e-9;
        boolean observed = in.outcomeObserved;
        boolean prospective = !observed;

        // ---- shared history aggregate (only if enabled)
        double H = 0, hMass = 0;
        if (cfg.useSharedHistory && in.sharedHistory != null && !in.sharedHistory.isEmpty()) {
            double sw = 0, sv = 0;
            for (AppraisalInput.SharedExperience h : in.sharedHistory) {
                double w = Math.max(0, h.weight);
                sw += w; sv += w * clamp(h.valence, -1, 1);
            }
            if (sw > 0) { H = clamp(sv / sw, -1, 1); hMass = Math.min(1.0, sw / 2.0); }
        }

        // ---- relationship / person evaluation (neutral constants when ablated)
        double warmth = 0.5, grudge = 0.3, expectedPraise = 0.5;
        if (cfg.useRelationship) {
            double L = clamp(in.liking, -1, 1), T = clamp(in.trust, -1, 1);
            double W = clamp01(in.wary), A0 = clamp01(in.priorAnger);
            double hPos = cfg.useSharedHistory ? Math.max(0, H) * hMass : 0;
            double hNeg = cfg.useSharedHistory ? Math.max(0, -H) * hMass : 0;
            warmth = clamp01(0.50 + 0.35 * L + 0.25 * T - 0.30 * W + 0.30 * hPos - 0.10 * A0);
            grudge = clamp01(0.25 - 0.20 * L + 0.20 * W + 0.30 * A0 + 0.35 * hNeg - 0.10 * T);
            expectedPraise = clamp01(0.50 + 0.50 * (0.5 * L + 0.5 * T - 0.5 * W));
            factors.add(fmt("relationship(warmth=%.3f, grudge=%.3f, expected_praise=%.3f)", warmth, grudge, expectedPraise));
        }
        if (cfg.useSharedHistory) {
            if (hMass > 0) factors.add(fmt("shared_history(score=%+.3f, mass=%.3f, n=%d)", H, hMass, in.sharedHistory.size()));
        }

        factors.add(fmt("goal_relevance=%.2f", g));
        if (in.evidenceConfidence < 1.0) factors.add(fmt("evidence_confidence=%.2f", clamp01(in.evidenceConfidence)));

        // ---- PROSPECTIVE (event not yet observed): hope / fear
        if (prospective) {
            if (expOn) {
                if (E > 0) {
                    e[HOPE] += 0.85 * P * E * g * (0.75 + 0.25 * coping);
                    factors.add(fmt("prospect: hope = .85*P(%.2f)*E(%+.2f)*g(%.2f)*(coping %.2f)", P, E, g, coping));
                } else if (E < 0) {
                    e[FEAR] += 0.85 * P * (-E) * g * (1.25 - 0.45 * ctrl) * (1.10 - 0.20 * coping);
                    factors.add(fmt("prospect: fear = .85*P(%.2f)*|E|(%.2f)*g(%.2f)*(controllability %.2f, coping %.2f)", P, -E, g, ctrl, coping));
                }
                // An unresolved foreshadow can also keep dread/hope alive while waiting.
            }
            if (novelty > 0) {
                e[SURPRISE] += 0.30 * novelty * (0.60 + 0.40 * g);
            }
        } else {
            // ---- OBSERVED EVENT: well-being
            double joy = 0.85 * pos * g * (0.85 + 0.15 * coping);
            double distress = 0.85 * neg * g * (1.15 - 0.35 * coping);
            boolean expectingGood = expOn && E > 0;
            boolean expectingBad = expOn && E < 0;
            if (expectingGood) joy *= (1.0 - 0.40 * P);     // expected good news -> satisfaction carries it
            if (expectingBad) distress *= (1.0 - 0.40 * P); // expected bad news -> fear_confirmed carries it
            if (pos > 0) factors.add(fmt("desirability=%+.2f -> joy base %.3f", d, joy));
            if (neg > 0) factors.add(fmt("desirability=%+.2f -> distress base %.3f", d, distress));
            e[JOY] += joy;
            e[DISTRESS] += distress;

            // ---- expectation contrast (OCC prospect confirmation / disconfirmation)
            if (expectingGood) {
                double hopeStrength = P * E * g;
                double sat = 0.80 * hopeStrength * clamp01(d / Math.max(0.25, E)) * (0.80 + 0.20 * coping);
                double dis = 1.00 * hopeStrength * clamp01((E - d) / Math.max(0.25, E)) * (1.10 - 0.20 * coping);
                e[SAT] += sat; e[DIS] += dis;
                factors.add(fmt("expectation: hoped %+.2f (P=%.2f) vs actual %+.2f -> satisfaction %.3f, disappointment %.3f", E, P, d, sat, dis));
            } else if (expectingBad) {
                double fearStrength = P * (-E) * g * (1.25 - 0.45 * ctrl);
                double avoided = clamp01((d - E) / Math.max(0.25, 1.0 - E));
                double confirmed = clamp01(-d / Math.max(0.25, -E));
                double relief = 1.25 * fearStrength * avoided;
                double fconf = 0.95 * fearStrength * confirmed;
                e[RELIEF] += relief; e[FCONF] += fconf;
                factors.add(fmt("expectation: feared %+.2f (P=%.2f) vs actual %+.2f -> relief %.3f, fear_confirmed %.3f", E, P, d, relief, fconf));
            }

            // ---- surprise: disconfirmation magnitude * prior expectation probability + novelty
            double predErr = Math.abs(d - E);
            double surpriseP = expOn ? P : 0.0; // ablation: no expectation contrast -> surprise only from novelty
            double unexpected = clamp01(predErr * surpriseP + novelty * (1.0 - 0.40 * surpriseP));
            double surprise = 0.45 * unexpected * (0.60 + 0.40 * g);
            e[SURPRISE] += surprise;
            if (unexpected > 0.05) factors.add(fmt("unexpectedness=%.3f (|actual-expected|=%.2f, effective P=%.2f, novelty=%.2f) -> surprise %.3f", unexpected, predErr, surpriseP, novelty, surprise));

            // ---- shared-history resonance colours the current event
            if (cfg.useSharedHistory && hMass > 0) {
                if (H > 0) { double add = 0.25 * hMass * H * g; e[JOY] += add; factors.add(fmt("shared_history resonance -> joy +%.3f", add)); }
                else if (H < 0) { double add = 0.25 * hMass * (-H) * g; e[DISTRESS] += add; factors.add(fmt("shared_history resonance -> distress +%.3f", add)); }
            }
        }

        // ---- foreshadow and prediction signals (world-model signals, optional / ablatable)
        if (cfg.useForeshadowPrediction && in.foreshadowActive) {
            double fv = clamp(in.foreshadowValence, -1, 1);
            if (!in.foreshadowResolved) {
                if (fv > 0) {
                    double add = 0.45 * fv * g;
                    e[HOPE] += add;
                    factors.add(fmt("foreshadow unresolved %+.2f -> hope +%.3f", fv, add));
                } else if (fv < 0) {
                    double add = 0.45 * (-fv) * g * (1.10 - 0.10 * ctrl);
                    e[FEAR] += add;
                    factors.add(fmt("foreshadow unresolved %+.2f -> fear +%.3f", fv, add));
                }
            } else {
                double payoff = clamp(in.foreshadowPayoffValence, -1, 1);
                double delta = Math.abs(payoff - fv);
                double sAdd = 0.30 * clamp01(0.30 + 0.50 * delta) * (0.60 + 0.40 * g);
                e[SURPRISE] += sAdd;
                if (payoff > 0) e[JOY] += 0.35 * payoff * g;
                else if (payoff < 0) e[DISTRESS] += 0.35 * (-payoff) * g;
                if (fv > 0) {
                    if (payoff > 0) e[SAT] += 0.50 * fv * clamp01(payoff / Math.max(0.25, fv));
                    else if (payoff < 0) e[DIS] += 0.50 * fv * clamp01(-payoff / Math.max(0.25, fv));
                } else if (fv < 0) {
                    if (payoff < 0) e[FCONF] += 0.50 * (-fv) * clamp01(-payoff / Math.max(0.25, -fv));
                    else if (payoff > 0) e[RELIEF] += 0.50 * (-fv) * clamp01(payoff / 0.5);
                }
                factors.add(fmt("foreshadow payoff: promised %+.2f, realized %+.2f -> surprise +%.3f", fv, payoff, sAdd));
            }
        }
        if (cfg.useForeshadowPrediction && observed && in.predictionStatus != null) {
            String ps = in.predictionStatus.toLowerCase(Locale.ROOT);
            double pc = clamp01(in.predictionConfidence);
            double pv = clamp(in.predictionValence, -1, 1);
            if (pc > 0 && Math.abs(pv) > 1e-9 && ("hit".equals(ps) || "miss".equals(ps))) {
                if ("hit".equals(ps)) {
                    if (pv > 0) {
                        double s = 0.35 * pc * pv, j = 0.20 * pc * pv * g;
                        e[SAT] += s; e[JOY] += j;
                        factors.add(fmt("prediction hit on good outcome (valence %+.2f, conf %.2f) -> satisfaction +%.3f, joy +%.3f", pv, pc, s, j));
                    } else {
                        double f = 0.35 * pc * (-pv), di = 0.20 * pc * (-pv) * g;
                        e[FCONF] += f; e[DISTRESS] += di;
                        factors.add(fmt("prediction hit on bad outcome (valence %+.2f, conf %.2f) -> fear_confirmed +%.3f, distress +%.3f", pv, pc, f, di));
                    }
                } else {
                    double contrast = 0.35 * pc * Math.abs(pv);
                    double s = 0.25 * pc * Math.abs(pv) * (0.60 + 0.40 * g);
                    if (pv > 0) {
                        e[DIS] += contrast; e[SURPRISE] += s;
                        factors.add(fmt("prediction miss on good outcome -> disappointment +%.3f, surprise +%.3f", contrast, s));
                    } else {
                        e[RELIEF] += contrast; e[SURPRISE] += s;
                        factors.add(fmt("prediction miss on bad outcome -> relief +%.3f, surprise +%.3f", contrast, s));
                    }
                }
            }
        }

        // ---- attribution: agent actions (self vs other)
        if (in.agentAction) {
            double pw = Double.isNaN(in.praiseworthiness)
                    ? clamp(0.5 * clamp(in.actionValence, -1, 1) + 0.5 * clamp(in.normCompatibility, -1, 1), -1, 1)
                    : clamp(in.praiseworthiness, -1, 1);
            double praise = Math.max(0, pw), blame = Math.max(0, -pw);
            double contrast = Math.abs(pw - expectedPraise);
            boolean self = "self".equalsIgnoreCase(in.agent == null ? "" : in.agent.trim());
            if (self) {
                double pride = 0.90 * praise * g * (0.70 + 0.30 * coping);
                double shame = 0.90 * blame * g * (1.10 - 0.30 * coping);
                e[PRIDE] += pride; e[SHAME] += shame;
                factors.add(fmt("self action praiseworthiness=%+.2f -> pride %.3f, shame %.3f", pw, pride, shame));
            } else {
                String ag = (in.agent == null || in.agent.isEmpty()) ? "other" : in.agent;
                double praiseContext = 0.75 + 0.25 * contrast + 0.20 * novelty;
                double admiration = 0.50 * praise * praiseContext;
                double reproach = 0.50 * blame * praiseContext;
                e[ADMIRE] += admiration; e[REPROACH] += reproach;
                if (praise > 0) factors.add(fmt("other-agent(%s) praiseworthy action (pw=%+.2f, contrast vs expected %.2f) -> admiration %.3f", ag, pw, contrast, admiration));
                if (blame > 0) factors.add(fmt("other-agent(%s) blameworthy action (pw=%+.2f, contrast vs expected %.2f) -> reproach %.3f", ag, pw, contrast, reproach));
                if (observed) {
                    double gratitude = 1.05 * praise * pos * (0.55 + 0.45 * warmth);
                    double anger = 1.20 * blame * neg * (0.55 + 0.45 * grudge);
                    e[GRAT] += gratitude; e[ANGER] += anger;
                    if (blame > 0) e[DISTRESS] *= (1.0 - 0.35 * blame); // blame explains part of the distress
                    if (e[RELIEF] > 0) e[RELIEF] *= (0.80 + 0.25 * warmth + 0.10 * praise);
                    if (praise > 0 && pos > 0) factors.add(fmt("gratitude = praise(%.2f)*outcome(%.2f)*warmth factor(%.3f) = %.3f", praise, pos, 0.55 + 0.45 * warmth, gratitude));
                    if (blame > 0 && neg > 0) factors.add(fmt("anger = blame(%.2f)*outcome(%.2f)*grudge factor(%.3f) = %.3f", blame, neg, 0.55 + 0.45 * grudge, anger));
                }
            }
        }

        // ---- object / relationship evaluation: love / hate (only when relationship appraisal enabled)
        if (cfg.useRelationship) {
            double sal = clamp01(in.objectSalience);
            if (sal > 0) {
                double love = 0.90 * sal * (0.10 + 0.75 * warmth);
                double hate = 0.90 * sal * (0.10 + 0.75 * grudge);
                e[LOVE] += love; e[HATE] += hate;
                if (sal >= 0.3) factors.add(fmt("object appraisal salience=%.2f, warmth=%.3f, grudge=%.3f -> love %.3f, hate %.3f", sal, warmth, grudge, love, hate));
            }
        }

        for (int i = 0; i < e.length; i++) e[i] = clamp01(e[i]);
        return e;
    }

    // ------------------------------------------------------------------ reading / derived affect

    private EmotionReading buildReading(double[] levels, long now, String explanation, List<String> factors, double evidenceConfidence) {
        double posMass = 0, negMass = 0;
        for (int i = 0; i < levels.length; i++) {
            posMass += EmotionReading.POS_WEIGHT[i] * levels[i];
            negMass += EmotionReading.NEG_WEIGHT[i] * levels[i];
        }
        double valence = clamp((posMass - negMass) / Math.max(0.15, posMass + negMass), -1, 1);
        double surprise = levels[SURPRISE], fear = levels[FEAR], anger = levels[ANGER], fconf = levels[FCONF];
        double activation = levels[JOY] + levels[RELIEF] + levels[HOPE] + levels[PRIDE] + levels[GRAT];
        double arousal = clamp01(0.12 + 0.33 * Math.abs(valence) + 0.40 * surprise
                + 0.30 * Math.min(1.0, fear + anger + fconf + 0.5 * levels[HATE])
                + 0.12 * Math.min(1.0, activation));
        double max = 0, second = 0;
        for (double v : levels) { if (v > max) { second = max; max = v; } else if (v > second) second = v; }
        double conf;
        if (max < NEUTRAL_THRESHOLD) {
            conf = clamp01(0.08 + 0.22 * (1.0 - max / NEUTRAL_THRESHOLD));
        } else {
            double margin = max - second;
            conf = clamp01(clamp01(evidenceConfidence) * (0.35 + 0.65 * (margin / max)) * Math.min(1.0, max / 0.35));
        }
        return new EmotionReading(modelName, now, levels, valence, arousal, conf, null, explanation, factors, false);
    }

    private static double confidence(double[] levels, double evidence) {
        double max = 0, second = 0;
        for (double v : levels) { if (v > max) { second = max; max = v; } else if (v > second) second = v; }
        if (max < NEUTRAL_THRESHOLD) return clamp01(0.08 + 0.22 * (1.0 - max / NEUTRAL_THRESHOLD));
        double margin = max - second;
        return clamp01(clamp01(evidence) * (0.35 + 0.65 * (margin / max)) * Math.min(1.0, max / 0.35));
    }

    private static String explanation(double[] levels, double[] target, List<String> factors, AppraisalInput in) {
        int best = 0;
        for (int i = 1; i < levels.length; i++) if (levels[i] > levels[best]) best = i;
        StringBuilder b = new StringBuilder();
        b.append("dominant=").append(levels[best] >= NEUTRAL_THRESHOLD ? EmotionReading.NAMES[best] : "neutral")
                .append(String.format(Locale.ROOT, " (%.3f)", levels[best]));
        b.append("; leading factors: ");
        int n = Math.min(4, factors.size());
        for (int i = 0; i < n; i++) { if (i > 0) b.append(" | "); b.append(factors.get(i)); }
        if (in.eventId != null && !in.eventId.isEmpty()) b.append(" [event=").append(in.eventId).append(']');
        return b.toString();
    }

    private static String fmt(String format, Object... args) { return String.format(Locale.ROOT, format, args); }
    private static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }
    private static double clamp01(double v) { return clamp(v, 0, 1); }

    /** JSON-friendly description of half-lives and configuration for reports. */
    public static Map<String, Object> describeDefaults() {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        LinkedHashMap<String, Object> hl = new LinkedHashMap<>();
        for (int i = 0; i < EmotionReading.DIM; i++) hl.put(EmotionReading.NAMES[i], HALF_LIFE_MS[i]);
        m.put("half_life_ms", hl);
        m.put("neutral_threshold", NEUTRAL_THRESHOLD);
        m.put("full_config", Config.full().toJson());
        return m;
    }
}
