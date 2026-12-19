package dev.engawa.cognitive.graph;

import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * L2-regularised logistic regression relevance/abstention predictor. Label 1 = answerable (sufficient evidence);
 * abstain when P(answerable) &lt; threshold. Full-batch gradient descent is deterministic (no random init/shuffle)
 * and the model serialises to JSON (feature names, standardisation stats, weights, bias, threshold).
 */
public final class RelevancePredictor {
    public List<String> features = new ArrayList<>();
    public double[] mean, std, weights;
    public double bias = 0.0;
    public double threshold = 0.5;
    // training metadata
    public int trainN = 0, trainPos = 0, trainNeg = 0;
    public double l2 = 0.1, lr = 0.5;
    public int iterations = 0;
    public double trainLoss = 0.0;

    public static final class TrainResult {
        public RelevancePredictor model;
        public double trainAccuracy, trainBalancedAccuracy;
        public List<String> topPositive, topNegative;
    }

    public static RelevancePredictor train(List<FeatureVector> xs, boolean[] y) {
        return train(xs, y, 0.1, 0.5, 800).model;
    }

    public static TrainResult train(List<FeatureVector> xs, boolean[] y, double l2, double lr, int iters) {
        if (xs.isEmpty()) throw new IllegalArgumentException("no training examples");
        int n = xs.size(), f = FeatureVector.NAMES.length;
        double[] mean = new double[f], std = new double[f];
        int pos = 0;
        for (int i = 0; i < n; i++) {
            double[] v = xs.get(i).values();
            for (int j = 0; j < f; j++) mean[j] += v[j];
            if (y[i]) pos++;
        }
        for (int j = 0; j < f; j++) mean[j] /= n;
        for (int i = 0; i < n; i++) {
            double[] v = xs.get(i).values();
            for (int j = 0; j < f; j++) { double d = v[j] - mean[j]; std[j] += d * d; }
        }
        for (int j = 0; j < f; j++) { std[j] = Math.sqrt(std[j] / n); if (std[j] < 1e-9) std[j] = 1.0; }
        // standardised design matrix
        double[][] z = new double[n][f];
        for (int i = 0; i < n; i++) {
            double[] v = xs.get(i).values();
            for (int j = 0; j < f; j++) z[i][j] = (v[j] - mean[j]) / std[j];
        }
        double[] w = new double[f];
        double b = 0.0;
        for (int it = 0; it < iters; it++) {
            double[] gw = new double[f];
            double gb = 0.0;
            for (int i = 0; i < n; i++) {
                double s = b;
                for (int j = 0; j < f; j++) s += w[j] * z[i][j];
                double p = sigmoid(s);
                double err = p - (y[i] ? 1.0 : 0.0);
                gb += err;
                for (int j = 0; j < f; j++) gw[j] += err * z[i][j];
            }
            for (int j = 0; j < f; j++) w[j] -= lr * (gw[j] / n + l2 * w[j]);
            b -= lr * (gb / n);
        }
        RelevancePredictor m = new RelevancePredictor();
        m.features = new ArrayList<>(java.util.Arrays.asList(FeatureVector.NAMES));
        m.mean = mean; m.std = std; m.weights = w; m.bias = b; m.threshold = 0.5;
        m.trainN = n; m.trainPos = pos; m.trainNeg = n - pos; m.l2 = l2; m.lr = lr; m.iterations = iters;
        double loss = 0;
        for (int i = 0; i < n; i++) {
            double p = m.probability(xs.get(i));
            p = Math.max(1e-12, Math.min(1 - 1e-12, p));
            loss += -(y[i] ? Math.log(p) : Math.log(1 - p));
        }
        m.trainLoss = loss / n;
        m.threshold = m.calibrateThreshold(xs, y);

        TrainResult tr = new TrainResult();
        tr.model = m;
        double acc = 0, tpr = 0, tnr = 0; int posN = 0, negN = 0;
        for (int i = 0; i < n; i++) {
            boolean pred = !m.abstain(xs.get(i));
            if (pred == y[i]) acc++;
            if (y[i]) { posN++; if (pred) tpr++; } else { negN++; if (!pred) tnr++; }
        }
        tr.trainAccuracy = acc / n;
        double rPos = posN > 0 ? tpr / posN : 1.0, rNeg = negN > 0 ? tnr / negN : 1.0;
        tr.trainBalancedAccuracy = (rPos + rNeg) / 2.0;
        // report most influential standardised weights
        List<Integer> idx = new ArrayList<>();
        for (int j = 0; j < f; j++) idx.add(j);
        idx.sort((a, b2) -> Double.compare(Math.abs(w[b2]), Math.abs(w[a])));
        tr.topPositive = new ArrayList<>();
        tr.topNegative = new ArrayList<>();
        for (int k = 0; k < Math.min(8, idx.size()); k++) {
            int j = idx.get(k);
            tr.topPositive.add(String.format(java.util.Locale.ROOT, "%s(%.3f)", FeatureVector.NAMES[j], w[j]));
        }
        return tr;
    }

    /** Grid-searches the probability threshold maximising balanced accuracy on the given labelled set. */
    public double calibrateThreshold(List<FeatureVector> xs, boolean[] y) {
        double bestT = 0.5, bestBal = -1.0, bestAcc = -1.0;
        for (int t = 5; t <= 95; t++) {
            double th = t / 100.0;
            double tprN = 0, tnrN = 0, acc = 0; int pos = 0, neg = 0;
            for (int i = 0; i < xs.size(); i++) {
                boolean answerable = xssProb(xs.get(i)) >= th;
                if (answerable == y[i]) acc++;
                if (y[i]) { pos++; if (answerable) tprN++; } else { neg++; if (!answerable) tnrN++; }
            }
            double bal = ((pos > 0 ? tprN / pos : 1.0) + (neg > 0 ? tnrN / neg : 1.0)) / 2.0;
            double ac = acc / Math.max(1, xs.size());
            if (bal > bestBal + 1e-12 || (Math.abs(bal - bestBal) <= 1e-12 && ac > bestAcc + 1e-12)) {
                bestBal = bal; bestAcc = ac; bestT = th;
            }
        }
        return bestT;
    }

    private double xssProb(FeatureVector fv) { return probability(fv); }

    public double rawScore(FeatureVector fv) {
        double s = bias;
        double[] v = fv.values();
        for (int j = 0; j < weights.length; j++) {
            if (features != null && j < features.size()) {
                int fi = FeatureVector.indexOf(features.get(j));
                if (fi >= 0) s += weights[j] * (v[fi] - mean[j]) / std[j];
            } else {
                s += weights[j] * (v[j] - mean[j]) / std[j];
            }
        }
        return s;
    }

    public double probability(FeatureVector fv) { return sigmoid(rawScore(fv)); }

    public boolean abstain(FeatureVector fv) { return probability(fv) < threshold; }

    public static double sigmoid(double x) {
        if (x >= 0) { double e = Math.exp(-x); return 1.0 / (1.0 + e); }
        double e = Math.exp(x);
        return e / (1.0 + e);
    }

    public Map<String, Object> toJsonMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("model", "logistic_regression_l2");
        m.put("positive_class", "answerable");
        m.put("features", new ArrayList<>(features));
        Map<String, Object> stdz = new LinkedHashMap<>();
        stdz.put("mean", toList(mean)); stdz.put("std", toList(std));
        m.put("standardization", stdz);
        m.put("weights", toList(weights)); m.put("bias", bias); m.put("threshold", threshold);
        m.put("l2", l2); m.put("lr", lr); m.put("iterations", iterations);
        m.put("train_n", trainN); m.put("train_pos", trainPos); m.put("train_neg", trainNeg);
        m.put("train_loss", trainLoss);
        return m;
    }

    private static List<Object> toList(double[] a) {
        List<Object> l = new ArrayList<>(a.length);
        for (double x : a) l.add(x);
        return l;
    }

    private static double[] toArr(List<Object> l) {
        double[] a = new double[l.size()];
        for (int i = 0; i < a.length; i++) a[i] = ((Number) l.get(i)).doubleValue();
        return a;
    }

    @SuppressWarnings("unchecked")
    public static RelevancePredictor fromJsonMap(Map<String, Object> m) {
        RelevancePredictor p = new RelevancePredictor();
        p.features = new ArrayList<>();
        for (Object o : Json.list(m, "features")) p.features.add(String.valueOf(o));
        Map<String, Object> stdz = Json.map(m.get("standardization"));
        p.mean = toArr(Json.list(stdz, "mean"));
        p.std = toArr(Json.list(stdz, "std"));
        p.weights = toArr(Json.list(m, "weights"));
        p.bias = Json.dbl(m, "bias", 0.0);
        p.threshold = Json.dbl(m, "threshold", 0.5);
        p.l2 = Json.dbl(m, "l2", 0.1); p.lr = Json.dbl(m, "lr", 0.5); p.iterations = Json.integer(m, "iterations", 0);
        p.trainN = Json.integer(m, "train_n", 0); p.trainPos = Json.integer(m, "train_pos", 0); p.trainNeg = Json.integer(m, "train_neg", 0);
        p.trainLoss = Json.dbl(m, "train_loss", 0.0);
        return p;
    }

    public String toJson() { return Json.stringify(toJsonMap()); }

    public static RelevancePredictor fromJson(String s) { return fromJsonMap(Json.parseObject(s)); }

    public void save(Path path) throws Exception {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, toJson(), StandardCharsets.UTF_8);
    }

    public static RelevancePredictor load(Path path) throws Exception {
        return fromJson(Files.readString(path, StandardCharsets.UTF_8));
    }
}
