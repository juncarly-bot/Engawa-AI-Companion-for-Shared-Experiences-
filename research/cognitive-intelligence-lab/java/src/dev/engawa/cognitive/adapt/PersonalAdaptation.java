package dev.engawa.cognitive.adapt;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;

/**
 * Personal adaptation library for Engawa.
 *
 * <p>Compares a rule baseline, Bayesian profile, confidence-weighted learning, EMA, time decay,
 * an ADWIN-style adaptive-window Bayesian learner, contextual LinUCB and Discounted Linear
 * Thompson Sampling behind a common controller. The controller enforces the safety contract:
 * explicit user settings/corrections always override learned estimates; non-response/silence is
 * never interpreted as preference evidence; users can inspect, correct, delete and pause
 * adaptation; and AI personality traits are stored separately and never modified by adaptation.</p>
 */
public final class PersonalAdaptation {
    public static final long DAY_MS = 86_400_000L;
    private PersonalAdaptation() {}

    // ------------------------------------------------------------------ data classes

    public static final class Signal {
        public String domain = "";
        public String value = "";
        public String type = "direct"; // explicit | correction | direct | implicit | feedback | nonresponse | silence | ignore
        public double confidence = 1.0;
        public double reward = 1.0;
        public long at = 0;
        public Map<String, Double> context = new LinkedHashMap<>();
        public String note = "";

        public boolean isExplicit() { return "explicit".equals(type) || "correction".equals(type) || "setting".equals(type); }
        public boolean isNonResponse() { return "nonresponse".equals(type) || "silence".equals(type) || "ignore".equals(type) || "no_response".equals(type); }

        public static Signal explicit(String domain, String value, long at) {
            Signal s = new Signal(); s.domain = domain; s.value = value; s.type = "explicit"; s.at = at; return s;
        }
        public static Signal direct(String domain, String value, double conf, long at) {
            Signal s = new Signal(); s.domain = domain; s.value = value; s.type = "direct"; s.confidence = conf; s.at = at; return s;
        }
        public static Signal implicit(String domain, String value, double conf, long at) {
            Signal s = new Signal(); s.domain = domain; s.value = value; s.type = "implicit"; s.confidence = conf; s.at = at; return s;
        }
        public static Signal feedback(String domain, String value, double reward, double conf, long at, Map<String, Double> ctx) {
            Signal s = new Signal(); s.domain = domain; s.value = value; s.type = "feedback"; s.reward = reward; s.confidence = conf; s.at = at;
            if (ctx != null) s.context.putAll(ctx); return s;
        }
        public static Signal nonResponse(String domain, String value, long at) {
            Signal s = new Signal(); s.domain = domain; s.value = value == null ? "" : value; s.type = "nonresponse"; s.at = at; return s;
        }
        public Signal ctx(Map<String, Double> c) { if (c != null) context.putAll(c); return this; }
        public Signal note(String n) { note = n == null ? "" : n; return this; }
    }

    public static final class Estimate {
        public String domain = "";
        public String topValue = "";
        public double confidence = 0;
        public boolean abstain = true;
        public String reason = "no_evidence";
        public String source = "learned";
        public int samples = 0;
        public Map<String, Double> scores = new LinkedHashMap<>();

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("domain", domain); m.put("top_value", topValue); m.put("confidence", round(confidence));
            m.put("abstain", abstain); m.put("reason", reason); m.put("source", source); m.put("samples", samples);
            Map<String, Object> sc = new LinkedHashMap<>();
            for (Map.Entry<String, Double> e : scores.entrySet()) sc.put(e.getKey(), round(e.getValue()));
            m.put("scores", sc);
            return m;
        }
    }

    public interface Strategy {
        String name();
        void observe(Signal s);
        Estimate predict(String domain, long now, Map<String, Double> context);
        default void remove(String domain, String value) {}
        default void reset() {}
        default Map<String, Object> describe() { return Map.of("strategy", name()); }
        /** Optional contextual action selection used by bandit experiments. */
        default String sampleAction(String domain, long now, Map<String, Double> context, Random rng) { return null; }
    }

    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    public static double sourceWeight(Signal s) {
        if (s == null) return 0;
        double base = switch (s.type) {
            case "direct" -> 1.0;
            case "implicit" -> 0.4;
            case "feedback" -> 0.8;
            case "explicit", "correction", "setting" -> 1.0;
            default -> 0.3;
        };
        return base * Math.max(0.0, Math.min(1.0, s.confidence));
    }

    private static boolean ignorable(Signal s) {
        return s == null || s.domain == null || s.domain.isBlank() || s.value == null || s.value.isBlank() || s.isNonResponse();
    }

    private static Map<String, Double> normalizeWeights(Map<String, Double> w) {
        double sum = 0; for (double v : w.values()) sum += Math.max(0, v);
        Map<String, Double> out = new LinkedHashMap<>();
        if (sum <= 1e-12) return out;
        for (Map.Entry<String, Double> e : w.entrySet()) out.put(e.getKey(), round(Math.max(0, e.getValue()) / sum));
        return out;
    }

    // ------------------------------------------------------------------ 1. Rule-based

    public static final class RuleBasedStrategy implements Strategy {
        final Map<String, Map<String, Double>> counts = new HashMap<>();
        final double minEvidence;
        public RuleBasedStrategy() { this(1.0); }
        public RuleBasedStrategy(double minEvidence) { this.minEvidence = minEvidence; }
        @Override public String name() { return "rule_based"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            counts.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).merge(s.value, sourceWeight(s), Double::sum);
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, Double> m = counts.get(domain);
            if (m == null || m.isEmpty()) return e;
            double total = 0; String top = ""; double tv = -1;
            for (Map.Entry<String, Double> en : m.entrySet()) { total += en.getValue(); if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); } }
            e.scores = normalizeWeights(m); e.topValue = top; e.samples = (int) Math.round(total);
            if (total < minEvidence) { e.reason = "insufficient_evidence"; return e; }
            e.abstain = false; e.reason = "rule_majority"; e.confidence = total > 0 ? tv / total : 0; e.source = "learned";
            return e;
        }
        @Override public void remove(String domain, String value) {
            Map<String, Double> m = counts.get(domain); if (m != null) { if (value == null) counts.remove(domain); else m.remove(value); }
        }
        @Override public void reset() { counts.clear(); }
    }

    // ------------------------------------------------------------------ 2. Bayesian profile (Dirichlet)

    public static final class BayesianStrategy implements Strategy {
        final Map<String, Map<String, Double>> alpha = new HashMap<>(); // pseudo-counts incl. prior 1.0
        final Map<String, Map<String, Double>> red = new HashMap<>();
        final double prior, minEvidence, minTopProb;
        public BayesianStrategy() { this(1.0, 2.0, 0.55); }
        public BayesianStrategy(double prior, double minEvidence, double minTopProb) {
            this.prior = prior; this.minEvidence = minEvidence; this.minTopProb = minTopProb;
        }
        @Override public String name() { return "bayesian_profile"; }
        void add(String domain, String value, double w) {
            Map<String, Double> a = alpha.computeIfAbsent(domain, k -> new LinkedHashMap<>());
            a.merge(value, w, Double::sum);
            red.computeIfAbsent(domain, k -> new LinkedHashMap<>()).merge(value, w, Double::sum);
        }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            add(s.domain, s.value, sourceWeight(s));
        }
        Map<String, Double> probs(String domain) {
            Map<String, Double> a = alpha.get(domain);
            Map<String, Double> out = new LinkedHashMap<>();
            if (a == null || a.isEmpty()) return out;
            // Include a single pseudo-other mass if only one value has been seen (unknown alternatives exist).
            double sum = prior;
            for (Map.Entry<String, Double> en : a.entrySet()) { double v = prior + en.getValue(); out.put(en.getKey(), v); sum += en.getValue(); }
            if (a.size() == 1) sum += prior; // pseudo unknown alternative
            for (Map.Entry<String, Double> en : out.entrySet()) en.setValue(en.getValue() / sum);
            return out;
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, Double> a = alpha.get(domain);
            if (a == null || a.isEmpty()) return e;
            Map<String, Double> pr = probs(domain);
            e.scores = normalizeWeights(pr);
            String top = ""; double tv = -1, sum = 0;
            for (Map.Entry<String, Double> en : a.entrySet()) sum += en.getValue();
            for (Map.Entry<String, Double> en : pr.entrySet()) if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); }
            e.topValue = top; e.samples = (int) Math.round(sum);
            e.confidence = tv;
            if (sum < minEvidence) { e.reason = "insufficient_evidence"; return e; }
            if (tv < minTopProb) { e.reason = "low_top_probability"; return e; }
            e.abstain = false; e.reason = "posterior_map"; e.source = "learned";
            return e;
        }
        @Override public void remove(String domain, String value) {
            Map<String, Double> a = alpha.get(domain);
            if (a != null) { if (value == null) { alpha.remove(domain); red.remove(domain); } else { a.remove(value); } }
        }
        @Override public void reset() { alpha.clear(); red.clear(); }
        @Override public Map<String, Object> describe() {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("strategy", name()); m.put("prior", prior); m.put("minEvidence", minEvidence);
            Map<String, Object> d = new LinkedHashMap<>();
            for (String dom : alpha.keySet()) { Map<String, Object> q = new LinkedHashMap<>(); q.put("posterior", probs(dom)); q.put("evidence_mass", red.getOrDefault(dom, Map.of())); d.put(dom, q); }
            m.put("domains", d); return m;
        }
    }

    // ------------------------------------------------------------------ 3. Confidence-weighted preference learning

    public static final class ConfidenceWeightedStrategy implements Strategy {
        final Map<String, Map<String, Double>> mass = new HashMap<>();
        final double minMass, minTopProb;
        public ConfidenceWeightedStrategy() { this(1.5, 0.5); }
        public ConfidenceWeightedStrategy(double minMass, double minTopProb) { this.minMass = minMass; this.minTopProb = minTopProb; }
        @Override public String name() { return "confidence_weighted"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            mass.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).merge(s.value, sourceWeight(s), Double::sum);
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, Double> m = mass.get(domain); if (m == null || m.isEmpty()) return e;
            double total = 0, tv = -1; String top = "";
            for (Map.Entry<String, Double> en : m.entrySet()) { total += en.getValue(); if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); } }
            e.scores = normalizeWeights(m); e.topValue = top; e.samples = (int) Math.round(total);
            double ratio = total > 0 ? tv / total : 0;
            e.confidence = ratio * Math.min(1.0, total / 3.0);
            if (total < minMass) { e.reason = "insufficient_evidence"; return e; }
            if (ratio < minTopProb) { e.reason = "low_confidence_margin"; return e; }
            e.abstain = false; e.reason = "weighted_majority"; return e;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) mass.remove(domain); else { Map<String, Double> m = mass.get(domain); if (m != null) m.remove(value); }
        }
        @Override public void reset() { mass.clear(); }
    }

    // ------------------------------------------------------------------ 4. Exponential moving average

    public static final class EmaStrategy implements Strategy {
        final Map<String, Map<String, Double>> scores = new HashMap<>();
        final double alpha, minScore;
        public EmaStrategy() { this(0.25, 0.08); }
        public EmaStrategy(double alpha, double minScore) { this.alpha = alpha; this.minScore = minScore; }
        @Override public String name() { return "ema"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            Map<String, Double> m = scores.computeIfAbsent(s.domain, k -> new LinkedHashMap<>());
            double w = sourceWeight(s);
            for (Map.Entry<String, Double> en : m.entrySet()) en.setValue(en.getValue() * (1 - alpha));
            m.merge(s.value, alpha * w, Double::sum);
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, Double> m = scores.get(domain); if (m == null || m.isEmpty()) return e;
            String top = ""; double tv = -1, total = 0;
            for (Map.Entry<String, Double> en : m.entrySet()) { total += en.getValue(); if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); } }
            if (total <= 1e-9) { e.reason = "insufficient_evidence"; return e; }
            e.scores = normalizeWeights(m); e.topValue = top; e.confidence = tv / total; e.samples = 1;
            if (tv < minScore) { e.reason = "insufficient_evidence"; return e; }
            e.abstain = false; e.reason = "ema_top"; return e;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) scores.remove(domain); else { Map<String, Double> m = scores.get(domain); if (m != null) m.remove(value); }
        }
        @Override public void reset() { scores.clear(); }
    }

    // ------------------------------------------------------------------ 5. Time-decayed counts

    public static final class TimeDecayStrategy implements Strategy {
        static final class Obs { String value; double w; long at; Obs(String v, double w, long a) { value = v; this.w = w; at = a; } }
        final Map<String, List<Obs>> obs = new HashMap<>();
        final double halfLifeDays, minMass, minTopProb;
        public TimeDecayStrategy() { this(90.0, 1.0, 0.5); }
        public TimeDecayStrategy(double halfLifeDays, double minMass, double minTopProb) {
            this.halfLifeDays = halfLifeDays; this.minMass = minMass; this.minTopProb = minTopProb;
        }
        @Override public String name() { return "time_decay"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            obs.computeIfAbsent(s.domain, k -> new ArrayList<>()).add(new Obs(s.value, sourceWeight(s), s.at));
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            List<Obs> l = obs.get(domain); if (l == null || l.isEmpty()) return e;
            Map<String, Double> w = new LinkedHashMap<>();
            for (Obs o : l) {
                double ageDays = Math.max(0, (now - o.at) / (double) DAY_MS);
                double dec = Math.pow(0.5, ageDays / halfLifeDays);
                w.merge(o.value, o.w * dec, Double::sum);
            }
            double total = 0, tv = -1; String top = "";
            for (Map.Entry<String, Double> en : w.entrySet()) { total += en.getValue(); if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); } }
            if (total <= 1e-9) { e.reason = "expired_evidence"; return e; }
            e.scores = normalizeWeights(w); e.topValue = top; double ratio = tv / total; e.confidence = ratio; e.samples = l.size();
            if (total < minMass) { e.reason = "insufficient_evidence"; return e; }
            if (ratio < minTopProb) { e.reason = "low_confidence_margin"; return e; }
            e.abstain = false; e.reason = "decayed_majority"; return e;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) obs.remove(domain);
            else { List<Obs> l = obs.get(domain); if (l != null) l.removeIf(o -> o.value.equals(value)); }
        }
        @Override public void reset() { obs.clear(); }
    }

    // ------------------------------------------------------------------ 6. ADWIN-style adaptive window Bayesian

    public static final class AdwinBayesianStrategy implements Strategy {
        static final class Obs { String value; double w; long at; Obs(String v, double w, long a) { value = v; this.w = w; at = a; } }
        final Map<String, Deque<Obs>> windows = new HashMap<>();
        final int minWindow, maxWindow;
        final double delta, minEvidence, minTopProb;
        int totalDriftDetections = 0;
        public AdwinBayesianStrategy() { this(8, 80, 0.05, 1.0, 0.5); }
        public AdwinBayesianStrategy(int minWindow, int maxWindow, double delta, double minEvidence, double minTopProb) {
            this.minWindow = minWindow; this.maxWindow = maxWindow; this.delta = delta; this.minEvidence = minEvidence; this.minTopProb = minTopProb;
        }
        @Override public String name() { return "adwin_bayesian"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            Deque<Obs> dq = windows.computeIfAbsent(s.domain, k -> new ArrayDeque<>());
            dq.addLast(new Obs(s.value, sourceWeight(s), s.at));
            detectAndTrim(dq);
            while (dq.size() > maxWindow) dq.removeFirst();
        }
        private void detectAndTrim(Deque<Obs> dq) {
            int n = dq.size();
            if (n < minWindow) return;
            List<Obs> l = new ArrayList<>(dq);
            // dominant value in the newest half
            Map<String, Double> tailMass = new HashMap<>();
            int half = n / 2;
            for (int i = half; i < n; i++) tailMass.merge(l.get(i).value, l.get(i).w, Double::sum);
            String dom = ""; double dv = -1;
            for (Map.Entry<String, Double> en : tailMass.entrySet()) if (en.getValue() > dv) { dv = en.getValue(); dom = en.getKey(); }
            // weighted support of dom in old vs new half
            double oldW = 0, oldS = 0, newW = 0, newS = 0;
            for (int i = 0; i < half; i++) { oldW += l.get(i).w; if (l.get(i).value.equals(dom)) oldS += l.get(i).w; }
            for (int i = half; i < n; i++) { newW += l.get(i).w; if (l.get(i).value.equals(dom)) newS += l.get(i).w; }
            double pOld = oldW > 0 ? oldS / oldW : 0, pNew = newW > 0 ? newS / newW : 0;
            int m = Math.max(1, half);
            // ADWIN-style Hoeffding bound using delta / ln(n) correction (simplified, documented)
            double eps = Math.sqrt(Math.log(4.0 * Math.max(2, n) / delta) / (2.0 * m));
            if (Math.abs(pNew - pOld) > eps && pNew > pOld) {
                // Drop the older half, keep the recent half and re-check (retention of recent regime)
                for (int i = 0; i < half; i++) dq.removeFirst();
                totalDriftDetections++;
                detectAndTrim(dq);
            }
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Deque<Obs> dq = windows.get(domain); if (dq == null || dq.isEmpty()) return e;
            Map<String, Double> w = new LinkedHashMap<>();
            for (Obs o : dq) w.merge(o.value, o.w, Double::sum);
            double sum = 0, tv = -1; String top = "";
            for (Map.Entry<String, Double> en : w.entrySet()) { sum += en.getValue(); if (en.getValue() > tv) { tv = en.getValue(); top = en.getKey(); } }
            // Dirichlet prior 1 per observed value + one pseudo-other
            double denom = sum + w.size() + 1.0;
            Map<String, Double> pr = new LinkedHashMap<>();
            for (Map.Entry<String, Double> en : w.entrySet()) pr.put(en.getKey(), (en.getValue() + 1.0) / denom);
            e.scores = normalizeWeights(pr);
            double topP = w.containsKey(top) ? (w.get(top) + 1.0) / denom : 0;
            e.topValue = top; e.confidence = topP; e.samples = dq.size();
            if (sum < minEvidence) { e.reason = "insufficient_evidence"; return e; }
            if (topP < minTopProb) { e.reason = "low_top_probability"; return e; }
            e.abstain = false; e.reason = "window_posterior_map"; return e;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) windows.remove(domain);
            else { Deque<Obs> d = windows.get(domain); if (d != null) d.removeIf(o -> o.value.equals(value)); }
        }
        @Override public void reset() { windows.clear(); totalDriftDetections = 0; }
        @Override public Map<String, Object> describe() {
            Map<String, Object> m = new LinkedHashMap<>(); m.put("strategy", name()); m.put("drift_detections", totalDriftDetections);
            return m;
        }
    }

    // ------------------------------------------------------------------ 7/8. Linear contextual bandits

    private static final int CTX_DIM = 5; // [1, focus, busy, evening, casual]
    private static double[] feature(Map<String, Double> ctx) {
        double[] x = new double[CTX_DIM];
        x[0] = 1.0;
        if (ctx != null) {
            x[1] = ctx.getOrDefault("focus", 0.0);
            x[2] = ctx.getOrDefault("busy", 0.0);
            x[3] = ctx.getOrDefault("evening", 0.0);
            x[4] = ctx.getOrDefault("casual", 0.0);
        }
        return x;
    }
    private static double[][] eye(int d, double scale) {
        double[][] m = new double[d][d]; for (int i = 0; i < d; i++) m[i][i] = scale; return m;
    }
    private static double[][] addOuter(double[][] a, double[] x, double scale) {
        for (int i = 0; i < a.length; i++) for (int j = 0; j < a.length; j++) a[i][j] += scale * x[i] * x[j];
        return a;
    }
    private static double[] matVec(double[][] a, double[] x) {
        double[] y = new double[a.length];
        for (int i = 0; i < a.length; i++) for (int j = 0; j < a.length; j++) y[i] += a[i][j] * x[j];
        return y;
    }
    private static double dot(double[] a, double[] b) { double s = 0; for (int i = 0; i < a.length; i++) s += a[i] * b[i]; return s; }
    private static double[][] invert(double[][] a) {
        int n = a.length;
        double[][] m = new double[n][2 * n];
        for (int i = 0; i < n; i++) { System.arraycopy(a[i], 0, m[i], 0, n); m[i][n + i] = 1.0; }
        for (int i = 0; i < n; i++) {
            int piv = i; double best = Math.abs(m[i][i]);
            for (int r = i + 1; r < n; r++) if (Math.abs(m[r][i]) > best) { best = Math.abs(m[r][i]); piv = r; }
            if (best < 1e-12) { m[i][i] = 1e-9; best = 1e-9; }
            double[] tmp = m[i]; m[i] = m[piv]; m[piv] = tmp;
            double div = m[i][i];
            for (int c = 0; c < 2 * n; c++) m[i][c] /= div;
            for (int r = 0; r < n; r++) if (r != i) { double f = m[r][i]; if (f != 0) for (int c = 0; c < 2 * n; c++) m[r][c] -= f * m[i][c]; }
        }
        double[][] inv = new double[n][n];
        for (int i = 0; i < n; i++) System.arraycopy(m[i], n, inv[i], 0, n);
        return inv;
    }

    public static final class ContextualBanditStrategy implements Strategy {
        final Map<String, Map<String, double[][]>> A = new HashMap<>();
        final Map<String, Map<String, double[]>> b = new HashMap<>();
        final Map<String, Map<String, Integer>> counts = new HashMap<>();
        final double lambda, alpha, minObs;
        public ContextualBanditStrategy() { this(1.0, 0.35, 1.5); }
        public ContextualBanditStrategy(double lambda, double alpha, double minObs) { this.lambda = lambda; this.alpha = alpha; this.minObs = minObs; }
        @Override public String name() { return "contextual_bandit_linucb"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            if (!"feedback".equals(s.type) && s.reward <= 0) return;
            double w = sourceWeight(s) * (s.reward == 0 ? 0 : Math.signum(s.reward));
            double[] x = feature(s.context);
            double scale = Math.abs(w);
            double[][] armA = A.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).computeIfAbsent(s.value, k -> eye(CTX_DIM, lambda));
            double[] armB = b.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).computeIfAbsent(s.value, k -> new double[CTX_DIM]);
            addOuter(armA, x, scale);
            for (int i = 0; i < CTX_DIM; i++) armB[i] += w * x[i];
            counts.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).merge(s.value, 1, Integer::sum);
        }
        double mean(String domain, String arm, double[] x) {
            double[][] a = A.getOrDefault(domain, Map.of()).get(arm); if (a == null) return 0;
            double[] bb = b.getOrDefault(domain, Map.of()).get(arm);
            double[] w = matVec(invert(a), bb);
            return dot(w, x);
        }
        double ucb(String domain, String arm, double[] x) {
            double[][] a = A.getOrDefault(domain, Map.of()).get(arm); if (a == null) return 0;
            double[] bb = b.getOrDefault(domain, Map.of()).get(arm);
            double[][] inv = invert(a);
            double mean = dot(matVec(inv, bb), x);
            double var = Math.max(0, dot(x, matVec(inv, x)));
            return mean + alpha * Math.sqrt(var);
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, double[][]> as = A.get(domain); if (as == null || as.isEmpty()) return e;
            double[] x = feature(context);
            Map<String, Double> means = new LinkedHashMap<>();
            int obs = 0; for (int c : counts.getOrDefault(domain, Map.of()).values()) obs += c;
            double max = -1e9, min = 1e9; String top = "";
            for (String arm : as.keySet()) { double m = mean(domain, arm, x); means.put(arm, m); if (m > max) { max = m; top = arm; } if (m < min) min = m; }
            e.topValue = top; e.samples = obs;
            // softmax over mean rewards for scores
            double sum = 0; Map<String, Double> sm = new LinkedHashMap<>();
            for (Map.Entry<String, Double> en : means.entrySet()) { double v = Math.exp(3.0 * (en.getValue() - max)); sm.put(en.getKey(), v); sum += v; }
            for (Map.Entry<String, Double> en : sm.entrySet()) en.setValue(en.getValue() / Math.max(1e-12, sum));
            e.scores = sm; e.confidence = sm.getOrDefault(top, 0.0);
            if (obs < minObs) { e.reason = "insufficient_evidence"; return e; }
            e.abstain = false; e.reason = "contextual_mean"; return e;
        }
        @Override public String sampleAction(String domain, long now, Map<String, Double> ctx, Random rng) {
            Map<String, double[][]> as = A.get(domain); if (as == null || as.isEmpty()) return null;
            double[] x = feature(ctx); String best = null; double bv = -1e9;
            for (String arm : as.keySet()) { double v = ucb(domain, arm, x); if (v > bv) { bv = v; best = arm; } }
            return best;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) { A.remove(domain); b.remove(domain); counts.remove(domain); }
            else { A.getOrDefault(domain, new HashMap<>()).remove(value); b.getOrDefault(domain, new HashMap<>()).remove(value); counts.getOrDefault(domain, new HashMap<>()).remove(value); }
        }
        @Override public void reset() { A.clear(); b.clear(); counts.clear(); }
    }

    public static final class DiscountedLinearThompsonStrategy implements Strategy {
        final Map<String, Map<String, double[][]>> A = new HashMap<>();
        final Map<String, Map<String, double[]>> b = new HashMap<>();
        final Map<String, Map<String, Integer>> counts = new HashMap<>();
        final double lambda, gamma, sigma, minObs;
        final Random rng;
        public DiscountedLinearThompsonStrategy() { this(1.0, 0.98, 0.5, 1.0, new Random(12345L)); }
        public DiscountedLinearThompsonStrategy(long seed) { this(1.0, 0.98, 0.5, 1.0, new Random(seed)); }
        public DiscountedLinearThompsonStrategy(double lambda, double gamma, double sigma, double minObs, Random rng) {
            this.lambda = lambda; this.gamma = gamma; this.sigma = sigma; this.minObs = minObs; this.rng = rng;
        }
        @Override public String name() { return "discounted_linear_thompson"; }
        @Override public void observe(Signal s) {
            if (ignorable(s) || s.isExplicit()) return;
            if (!"feedback".equals(s.type) && s.reward <= 0) return;
            Map<String, double[][]> as = A.computeIfAbsent(s.domain, k -> new LinkedHashMap<>());
            Map<String, double[]> bs = b.computeIfAbsent(s.domain, k -> new LinkedHashMap<>());
            // Discount past evidence while preserving the prior ridge λI on each arm, so an arm that
            // stops receiving evidence gradually reverts toward the prior (important for drift).
            for (String arm : as.keySet()) {
                double[][] a = as.get(arm); double[] bb = bs.get(arm);
                for (int i = 0; i < a.length; i++) {
                    bb[i] *= gamma;
                    for (int j = 0; j < a.length; j++) {
                        double prior = i == j ? lambda : 0.0;
                        a[i][j] = prior + gamma * (a[i][j] - prior);
                    }
                }
            }
            double w = sourceWeight(s) * (s.reward == 0 ? 0 : Math.signum(s.reward));
            double[] x = feature(s.context);
            double[][] armA = as.computeIfAbsent(s.value, k -> eye(CTX_DIM, lambda));
            double[] armB = bs.computeIfAbsent(s.value, k -> new double[CTX_DIM]);
            addOuter(armA, x, Math.abs(w));
            for (int i = 0; i < CTX_DIM; i++) armB[i] += w * x[i];
            counts.computeIfAbsent(s.domain, k -> new LinkedHashMap<>()).merge(s.value, 1, Integer::sum);
        }
        @Override public Estimate predict(String domain, long now, Map<String, Double> context) {
            Estimate e = new Estimate(); e.domain = domain;
            Map<String, double[][]> as = A.get(domain); if (as == null || as.isEmpty()) return e;
            double[] x = feature(context);
            Map<String, Double> means = new LinkedHashMap<>();
            int obs = 0; for (int c : counts.getOrDefault(domain, Map.of()).values()) obs += c;
            double max = -1e9; String top = "";
            for (String arm : as.keySet()) {
                double[][] inv = invert(as.get(arm));
                double m = dot(matVec(inv, b.get(domain).get(arm)), x);
                means.put(arm, m); if (m > max) { max = m; top = arm; }
            }
            double sum = 0; Map<String, Double> sm = new LinkedHashMap<>();
            for (Map.Entry<String, Double> en : means.entrySet()) { double v = Math.exp(3.0 * (en.getValue() - max)); sm.put(en.getKey(), v); sum += v; }
            for (Map.Entry<String, Double> en : sm.entrySet()) en.setValue(en.getValue() / Math.max(1e-12, sum));
            e.scores = sm; e.topValue = top; e.confidence = sm.getOrDefault(top, 0.0); e.samples = obs;
            if (obs < minObs) { e.reason = "insufficient_evidence"; return e; }
            e.abstain = false; e.reason = "discounted_posterior_mean"; return e;
        }
        double[] sampleTheta(double[][] a, double[] bb) {
            double[][] inv = invert(a);
            double[] mean = matVec(inv, bb);
            double[] theta = new double[CTX_DIM];
            // sample N(mean, sigma^2 * inv) via Gaussian elimination/Cholesky-free approximate: eigen-free
            // Use Cholesky of inv; fall back to diagonal sqrt if not positive definite.
            double[][] l = cholesky(inv);
            double[] z = new double[CTX_DIM];
            for (int i = 0; i < CTX_DIM; i++) z[i] = rng.nextGaussian();
            for (int i = 0; i < CTX_DIM; i++) {
                double s = 0; for (int j = 0; j <= i; j++) s += l[i][j] * z[j];
                theta[i] = mean[i] + sigma * s;
            }
            return theta;
        }
        private static double[][] cholesky(double[][] a) {
            int n = a.length; double[][] l = new double[n][n];
            for (int i = 0; i < n; i++) {
                for (int j = 0; j <= i; j++) {
                    double sum = a[i][j];
                    for (int k = 0; k < j; k++) sum -= l[i][k] * l[j][k];
                    if (i == j) l[i][j] = Math.sqrt(Math.max(1e-9, sum));
                    else l[i][j] = sum / Math.max(1e-9, l[j][j]);
                }
            }
            return l;
        }
        @Override public String sampleAction(String domain, long now, Map<String, Double> ctx, Random r2) {
            Map<String, double[][]> as = A.get(domain); if (as == null || as.isEmpty()) return null;
            double[] x = feature(ctx); String best = null; double bv = -1e9;
            for (String arm : as.keySet()) {
                double[] th = sampleTheta(as.get(arm), b.get(domain).get(arm));
                double v = dot(th, x); if (v > bv) { bv = v; best = arm; }
            }
            return best;
        }
        @Override public void remove(String domain, String value) {
            if (value == null) { A.remove(domain); b.remove(domain); counts.remove(domain); }
            else { A.getOrDefault(domain, new HashMap<>()).remove(value); b.getOrDefault(domain, new HashMap<>()).remove(value); counts.getOrDefault(domain, new HashMap<>()).remove(value); }
        }
        @Override public void reset() { A.clear(); b.clear(); counts.clear(); }
    }

    // ------------------------------------------------------------------ controller with user control

    public static final class AuditEntry {
        public long at; public String action, domain, value, detail;
        public AuditEntry(long at, String action, String domain, String value, String detail) {
            this.at = at; this.action = action; this.domain = domain; this.value = value; this.detail = detail;
        }
    }

    public static final class Controller {
        private final Strategy strategy;
        private final Map<String, String> explicit = new LinkedHashMap<>();
        private final Map<String, Set<String>> hidden = new HashMap<>();
        private final Map<String, Object> aiPersonality = new LinkedHashMap<>();
        private final List<AuditEntry> audit = new ArrayList<>();
        private boolean paused = false;
        private long ignoredNonResponses = 0, ignoredWhilePaused = 0, explicitOverrides = 0;
        private final Map<String, Integer> signalCounts = new LinkedHashMap<>();

        public Controller(Strategy s) {
            this.strategy = s;
            aiPersonality.put("personality_scope", "engine_default_not_user_model");
            aiPersonality.put("traits", new LinkedHashMap<String, Object>());
        }

        public Strategy strategy() { return strategy; }
        public boolean paused() { return paused; }

        /** Explicit setting/correction: always authoritative over learned estimates. */
        public void setExplicit(String domain, String value, long at) {
            if (domain == null || value == null) return;
            explicit.put(domain, value);
            Set<String> h = hidden.get(domain);
            if (h != null) h.remove(value);
            audit.add(new AuditEntry(at, "explicit", domain, value, "user_setting"));
        }
        public void clearExplicit(String domain, long at) {
            String old = explicit.remove(domain);
            if (old != null) audit.add(new AuditEntry(at, "clear_explicit", domain, old, "revert_to_learned"));
        }
        public void pause(long at) { paused = true; audit.add(new AuditEntry(at, "pause", "", "", "adaptation_paused")); }
        public void resume(long at) { paused = false; audit.add(new AuditEntry(at, "resume", "", "", "adaptation_resumed")); }

        public void observe(Signal s) {
            if (s == null) return;
            if (paused) { ignoredWhilePaused++; return; }
            if (s.isNonResponse()) {
                // Non-response/silence is never positive or negative preference evidence.
                ignoredNonResponses++;
                return;
            }
            if (s.isExplicit()) {
                setExplicit(s.domain, s.value, s.at);
                return;
            }
            if (isHidden(s.domain, s.value)) return;
            strategy.observe(s);
            signalCounts.merge(s.domain, 1, Integer::sum);
        }

        private boolean isHidden(String domain, String value) {
            Set<String> h = hidden.get(domain);
            return h != null && h.contains(value);
        }

        public Estimate predict(String domain, long now) { return predict(domain, now, null); }
        public Estimate predict(String domain, long now, Map<String, Double> context) {
            if (explicit.containsKey(domain)) {
                Estimate e = new Estimate(); e.domain = domain; e.topValue = explicit.get(domain); e.confidence = 1.0;
                e.abstain = false; e.reason = "explicit_user_setting"; e.source = "explicit"; e.scores.put(e.topValue, 1.0);
                return e;
            }
            Estimate e = strategy.predict(domain, now, context);
            if (e == null) { e = new Estimate(); e.domain = domain; }
            Set<String> h = hidden.get(domain);
            if (h != null && !h.isEmpty()) {
                boolean any = false;
                Map<String, Double> filtered = new LinkedHashMap<>();
                for (Map.Entry<String, Double> en : e.scores.entrySet()) if (!h.contains(en.getKey())) { filtered.put(en.getKey(), en.getValue()); any = true; }
                if (!any) return failed(domain, "deleted_values_only");
                Map<String, Double> norm = normalizeWeights(filtered);
                double best = -1; String top = "";
                for (Map.Entry<String, Double> en : norm.entrySet()) { if (en.getValue() > best) { best = en.getValue(); top = en.getKey(); } }
                if (e.topValue == null || h.contains(e.topValue)) { e.topValue = top; e.confidence = best; }
                e.scores = norm;
            }
            return e;
        }

        /** User can delete a learned value/domain (and any explicit setting for it). */
        public void delete(String domain, String value, long at) {
            if (value != null) {
                hidden.computeIfAbsent(domain, k -> new LinkedHashSet<>()).add(value);
                if (value.equals(explicit.get(domain))) explicit.remove(domain);
                strategy.remove(domain, value);
                audit.add(new AuditEntry(at, "delete_value", domain, value, "user_deleted"));
            } else {
                hidden.computeIfAbsent(domain, k -> new LinkedHashSet<>());
                explicit.remove(domain);
                strategy.remove(domain, null);
                audit.add(new AuditEntry(at, "delete_domain", domain, "", "user_deleted_domain"));
            }
        }

        public void eraseAll(long at) {
            explicit.clear(); hidden.clear(); strategy.reset(); signalCounts.clear();
            audit.add(new AuditEntry(at, "erase_all", "", "", "user_erased_profile"));
        }

        public Map<String, Object> inspect() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("paused", paused); m.put("explicit", new LinkedHashMap<>(explicit));
            Map<String, Object> hid = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : hidden.entrySet()) hid.put(e.getKey(), new ArrayList<>(e.getValue()));
            m.put("hidden_values", hid);
            m.put("strategy", strategy.describe());
            m.put("ignored_nonresponses", ignoredNonResponses); m.put("ignored_while_paused", ignoredWhilePaused);
            m.put("signal_counts", new LinkedHashMap<>(signalCounts));
            m.put("ai_personality", new LinkedHashMap<>(aiPersonality));
            List<String> au = new ArrayList<>();
            for (AuditEntry a : audit) au.add(a.at + "|" + a.action + "|" + a.domain + "|" + a.value + "|" + a.detail);
            m.put("audit", au);
            return m;
        }

        public Map<String, Object> aiPersonality() { return Collections.unmodifiableMap(aiPersonality); }
        public void defineAiPersonality(String key, Object value) { if (!"user_profile".equals(key)) aiPersonality.put(key, value); }
        public long ignoredNonResponses() { return ignoredNonResponses; }
        public int auditSize() { return audit.size(); }

        /** Persist user-controllable settings only (explicit settings, hidden values, paused flag). */
        public Map<String, Object> exportUserSettings() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("explicit", new LinkedHashMap<>(explicit));
            Map<String, Object> hid = new LinkedHashMap<>();
            for (Map.Entry<String, Set<String>> e : hidden.entrySet()) hid.put(e.getKey(), new ArrayList<>(e.getValue()));
            m.put("hidden", hid); m.put("paused", paused);
            return m;
        }
        @SuppressWarnings("unchecked")
        public void importUserSettings(Map<String, Object> m, long at) {
            if (m == null) return;
            Object ex = m.get("explicit");
            if (ex instanceof Map<?, ?> em) for (Map.Entry<?, ?> e : em.entrySet()) explicit.put(String.valueOf(e.getKey()), String.valueOf(e.getValue()));
            Object hd = m.get("hidden");
            if (hd instanceof Map<?, ?> hm) for (Map.Entry<?, ?> e : hm.entrySet()) {
                Set<String> set = hidden.computeIfAbsent(String.valueOf(e.getKey()), k -> new LinkedHashSet<>());
                if (e.getValue() instanceof List<?> l) for (Object o : l) set.add(String.valueOf(o));
            }
            paused = Boolean.TRUE.equals(m.get("paused"));
            audit.add(new AuditEntry(at, "import_user_settings", "", "", "restored_explicit_hidden_paused"));
        }
    }

    // small helper to build failed estimate cleanly
    // (Estimate has no fluent withDomain; keep this utility in Statics)
    public static Estimate failed(String domain, String reason) {
        Estimate e = new Estimate(); e.domain = domain; e.reason = reason; return e;
    }
}
