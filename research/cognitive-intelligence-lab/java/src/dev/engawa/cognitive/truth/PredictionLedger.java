package dev.engawa.cognitive.truth;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Immutable-history prediction ledger (JDK/Android-portable).
 *
 * <p>A prediction stores the probability and expected value at the time it was made. Reconciliation
 * appends revisions (outcome, evidence, reason, timestamp); it never mutates the original forecast.
 * When outcome evidence is retracted or corrected the ledger appends another revision, re-scores the
 * Brier contribution with the original probability, and keeps every prior version.</p>
 */
public final class PredictionLedger {
    public static final String HIT = "hit", MISS = "miss", OPEN = "open";

    /** Disable only for the no-prediction-ledger ablation. */
    public boolean enabled = true;

    public static final class Revision {
        public final int revision;
        public final long at;
        public final Boolean outcome; // null => outcome evidence retracted / unknown => OPEN again
        public final Double actualValue;
        public final String status, reason;
        public final List<String> evidenceIds;
        public final double probability; // original forecast probability, copied for audit
        public final double brier;       // NaN when open
        public final Double valueError;  // actualValue - expectedValue when both present

        Revision(int revision, long at, Boolean outcome, Double actualValue, String status, String reason,
                 List<String> evidenceIds, double probability, double brier, Double valueError) {
            this.revision = revision;
            this.at = at;
            this.outcome = outcome;
            this.actualValue = actualValue;
            this.status = status;
            this.reason = reason;
            this.evidenceIds = evidenceIds;
            this.probability = probability;
            this.brier = brier;
            this.valueError = valueError;
        }
    }

    public static final class Prediction {
        public final String id, proposition;
        public final long madeAt, eventTime;
        public final double probability, expectedValue;
        public final List<String> evidenceIds;
        public final List<Revision> revisions = new ArrayList<>();

        Prediction(String id, long madeAt, long eventTime, String proposition, double probability, double expectedValue,
                   List<String> evidenceIds) {
            this.id = id;
            this.madeAt = madeAt;
            this.eventTime = eventTime;
            this.proposition = proposition;
            this.probability = probability;
            this.expectedValue = expectedValue;
            this.evidenceIds = evidenceIds;
        }

        public Revision latest() { return revisions.isEmpty() ? null : revisions.get(revisions.size() - 1); }
        public String status() { Revision r = latest(); return r == null ? OPEN : r.status; }
        public boolean isResolved() { return !OPEN.equals(status()); }
        public double brier() { Revision r = latest(); return r == null || Double.isNaN(r.brier) ? Double.NaN : r.brier; }
        public double residualProbability() { return probability; }
    }

    private final Map<String, Prediction> predictions = new LinkedHashMap<>();

    public Prediction record(String id, long madeAt, long eventTime, String proposition, double probability,
                             double expectedValue, List<String> evidenceIds) {
        if (!enabled || id == null || id.isEmpty()) return null;
        Prediction existing = predictions.get(id);
        if (existing != null) return existing;
        List<String> ev = new ArrayList<>();
        if (evidenceIds != null) for (String e : evidenceIds) if (e != null && !ev.contains(e)) ev.add(e);
        Prediction p = new Prediction(id, madeAt, eventTime, proposition == null ? id : proposition,
                clamp01(probability), expectedValue, ev);
        predictions.put(id, p);
        return p;
    }

    public Revision reconcile(String id, Boolean outcome, Double actualValue, long at, String reason, List<String> evidenceIds) {
        if (!enabled) return null;
        Prediction p = predictions.get(id);
        if (p == null) return null;
        double brier = outcome == null ? Double.NaN : brier(p.probability, outcome);
        String status = outcome == null ? OPEN : (hit(p.probability, outcome) ? HIT : MISS);
        List<String> ev = new ArrayList<>();
        if (evidenceIds != null) for (String e : evidenceIds) if (e != null && !ev.contains(e)) ev.add(e);
        Double valueError = actualValue == null ? null : actualValue - p.expectedValue;
        Revision r = new Revision(p.revisions.size() + 1, at, outcome, actualValue, status,
                reason == null ? "" : reason, ev, p.probability, brier, valueError);
        p.revisions.add(r);
        return r;
    }

    public static boolean hit(double probability, boolean outcome) {
        return (probability >= 0.5) == outcome;
    }

    public static double brier(double probability, boolean outcome) {
        double y = outcome ? 1.0 : 0.0;
        double d = probability - y;
        return d * d;
    }

    static double clamp01(double v) { return Math.max(0.0, Math.min(1.0, v)); }

    public Prediction prediction(String id) { return predictions.get(id); }
    public Collection<Prediction> predictions() { return predictions.values(); }
    public int size() { return predictions.size(); }

    public String statusOf(String id) { Prediction p = predictions.get(id); return p == null ? null : p.status(); }
    public double brierOf(String id) { Prediction p = predictions.get(id); return p == null ? Double.NaN : p.brier(); }
    public List<Revision> revisionsOf(String id) { Prediction p = predictions.get(id); return p == null ? List.of() : new ArrayList<>(p.revisions); }

    public int resolvedCount() {
        int n = 0;
        for (Prediction p : predictions.values()) if (p.isResolved()) n++;
        return n;
    }

    public int openCount() {
        int n = 0;
        for (Prediction p : predictions.values()) if (!p.isResolved()) n++;
        return n;
    }

    public int hitCount() {
        int n = 0;
        for (Prediction p : predictions.values()) if (HIT.equals(p.status())) n++;
        return n;
    }

    public double sumBrier() {
        double s = 0.0;
        for (Prediction p : predictions.values()) if (p.isResolved()) s += p.brier();
        return s;
    }

    public double aggregateBrier() {
        int n = resolvedCount();
        return n == 0 ? Double.NaN : sumBrier() / n;
    }

    public double hitRate() {
        int n = resolvedCount();
        return n == 0 ? Double.NaN : hitCount() / (double) n;
    }
}
