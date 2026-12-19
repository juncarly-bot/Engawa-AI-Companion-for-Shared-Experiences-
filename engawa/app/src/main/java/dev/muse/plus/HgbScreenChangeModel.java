package dev.muse.plus;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Phase 10 Stage 7 port: HistGradientBoosting screen-change model (frame_hgb_stage7_features_80.json).
 * Exact tree traversal of the exported sklearn HGB JSON: raw = baseline + sum(leaf values), probability = sigmoid(raw),
 * threshold 0.28. Used in shadow mode only (never changes the authoritative ScreenChangeAnalyzer decisions) until
 * independent validation on unknown data; the model asset is a self-trained research artifact.
 */
final class HgbScreenChangeModel {
    static final int FEATURES = 80;
    static final double DEFAULT_THRESHOLD = 0.28;

    private final double baseline;
    private final double threshold;
    private final int[] treeStart;
    private final int[] feature;
    private final double[] numThreshold;
    private final int[] left;
    private final int[] right;
    private final boolean[] leaf;
    private final boolean[] missingLeft;
    private final double[] value;
    private final int treeCount;
    private static volatile HgbScreenChangeModel cached;

    private HgbScreenChangeModel(double baseline, double threshold, int[] treeStart, int[] feature, double[] numThreshold,
                                 int[] left, int[] right, boolean[] leaf, boolean[] missingLeft, double[] value, int treeCount) {
        this.baseline = baseline;
        this.threshold = threshold;
        this.treeStart = treeStart;
        this.feature = feature;
        this.numThreshold = numThreshold;
        this.left = left;
        this.right = right;
        this.leaf = leaf;
        this.missingLeft = missingLeft;
        this.value = value;
        this.treeCount = treeCount;
    }

    static HgbScreenChangeModel loadAsset(Context context) {
        HgbScreenChangeModel model = cached;
        if (model != null) return model;
        synchronized (HgbScreenChangeModel.class) {
            if (cached != null) return cached;
            try (InputStream in = context.getAssets().open("models/stage7/frame_hgb_stage7_features_80.json")) {
                cached = parse(new String(readAll(in), StandardCharsets.UTF_8), DEFAULT_THRESHOLD);
                return cached;
            } catch (Exception unavailable) {
                return null;
            }
        }
    }

    static HgbScreenChangeModel parse(String json, double threshold) throws Exception {
        JSONObject root = new JSONObject(json);
        double baseline = root.optDouble("baseline", 0.0);
        JSONArray trees = root.getJSONArray("trees");
        int treeCount = trees.length();
        int[] starts = new int[treeCount];
        int total = 0;
        for (int t = 0; t < treeCount; t++) {
            starts[t] = total;
            total += trees.getJSONArray(t).length();
        }
        int[] feature = new int[total];
        double[] thr = new double[total];
        int[] left = new int[total], right = new int[total];
        boolean[] leaf = new boolean[total];
        boolean[] missingLeft = new boolean[total];
        double[] value = new double[total];
        int offset = 0;
        for (int t = 0; t < treeCount; t++) {
            JSONArray nodes = trees.getJSONArray(t);
            // Tree-local child indices must be resolved per tree before flattening.
            int start = starts[t];
            for (int i = 0; i < nodes.length(); i++) {
                JSONObject n = nodes.getJSONObject(i);
                int g = start + i;
                boolean isLeaf = n.optInt("is_leaf", 0) != 0;
                leaf[g] = isLeaf;
                value[g] = n.optDouble("value", 0.0);
                if (!isLeaf) {
                    feature[g] = n.optInt("feature_idx", 0);
                    thr[g] = n.optDouble("num_threshold", 0.0);
                    left[g] = start + n.optInt("left", 0);
                    right[g] = start + n.optInt("right", 0);
                    missingLeft[g] = n.optInt("missing_go_to_left", 0) != 0;
                }
            }
            offset += nodes.length();
        }
        return new HgbScreenChangeModel(baseline, threshold, starts, feature, thr, left, right, leaf, missingLeft, value, treeCount);
    }

    private static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        for (int n; (n = in.read(buf)) > 0; ) out.write(buf, 0, n);
        return out.toByteArray();
    }

    static HgbScreenChangeModel fromBytes(byte[] json) throws Exception {
        return parse(new String(json, StandardCharsets.UTF_8), DEFAULT_THRESHOLD);
    }

    int treeCount() { return treeCount; }
    double threshold() { return threshold; }

    /** Probability that a frame change is important (sigmoid of the boosted raw score). */
    double predict(double[] features) {
        if (features == null || features.length < FEATURES) return 0.0;
        double raw = baseline;
        for (int t = 0; t < treeCount; t++) {
            int i = treeStart[t];
            while (!leaf[i]) {
                double v = features[feature[i]];
                if (Double.isNaN(v)) i = missingLeft[i] ? left[i] : right[i];
                else i = v <= numThreshold[i] ? left[i] : right[i];
            }
            raw += value[i];
        }
        if (raw >= 0) return 1.0 / (1.0 + Math.exp(-raw));
        double e = Math.exp(raw);
        return e / (1.0 + e);
    }

    boolean predictsChange(double[] features) { return predict(features) >= threshold; }
}
