package dev.engawa.episodic;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Feature-based lightweight reranker (linear model). Weights are trained only on the constructed dev split
 * (scripts/train_reranker.py) and frozen into a small JSON file before final evaluation. The default weights below
 * are fallback values; the frozen file path is supplied through {@link EngineConfig#rerankerWeightsFile}.
 */
public final class LightweightReranker {
    public static final String[] FEATURES = {
            "hybrid", "bm25", "vector", "coverage", "salient", "strength", "recency", "scope", "phrase", "aspect", "answer_type", "slot_state"
    };

    private final double bias;
    private final double[] weights = new double[FEATURES.length];
    private final Map<String, Double> weightMap = new LinkedHashMap<>();
    private final boolean loadedFromFile;

    public LightweightReranker(EngineConfig cfg) {
        Map<String, Double> m = defaults();
        boolean loaded = false;
        if (cfg != null && cfg.rerankerWeightsFile != null && !cfg.rerankerWeightsFile.isBlank()) {
            try {
                Path p = Path.of(cfg.rerankerWeightsFile);
                if (Files.exists(p)) {
                    // Files.readString is not available on the Android API 34 boot classpath; read bytes instead.
                    Map<String, Object> raw = Json.parseObject(new String(Files.readAllBytes(p), StandardCharsets.UTF_8));
                    Map<String, Object> w = raw.get("weights") instanceof Map ? Json.map(raw.get("weights")) : raw;
                    for (Map.Entry<String, Object> e : w.entrySet()) {
                        if (e.getValue() instanceof Number n) m.put(e.getKey(), n.doubleValue());
                    }
                    loaded = true;
                }
            } catch (Exception e) {
                throw new IllegalStateException("cannot load reranker weights: " + cfg.rerankerWeightsFile, e);
            }
        }
        bias = m.getOrDefault("bias", 0.0);
        for (int i = 0; i < FEATURES.length; i++) weights[i] = m.getOrDefault(FEATURES[i], 0.0);
        weightMap.putAll(m);
        loadedFromFile = loaded;
    }

    public static Map<String, Double> defaults() {
        Map<String, Double> m = new LinkedHashMap<>();
        m.put("bias", -1.35);
        m.put("hybrid", 1.10);
        m.put("bm25", 0.70);
        m.put("vector", 0.55);
        m.put("coverage", 1.30);
        m.put("salient", 0.65);
        m.put("strength", 0.15);
        m.put("recency", 0.18);
        m.put("scope", 0.35);
        m.put("phrase", 0.45);
        m.put("aspect", 0.55);
        m.put("answer_type", 0.20);
        m.put("slot_state", 0.18);
        return m;
    }

    public boolean loadedFromFile() { return loadedFromFile; }
    public Map<String, Double> weights() { return new LinkedHashMap<>(weightMap); }

    public double score(Map<String, Double> features) {
        double s = bias;
        for (int i = 0; i < FEATURES.length; i++) {
            Double v = features.get(FEATURES[i]);
            if (v != null) s += weights[i] * v;
        }
        return s;
    }

    public double[] vector(Map<String, Double> features) {
        double[] x = new double[FEATURES.length + 1];
        x[0] = 1.0;
        for (int i = 0; i < FEATURES.length; i++) x[i + 1] = features.getOrDefault(FEATURES[i], 0.0);
        return x;
    }

    public static double sigmoid(double x) { return 1.0 / (1.0 + Math.exp(-Math.max(-30, Math.min(30, x)))); }
}
