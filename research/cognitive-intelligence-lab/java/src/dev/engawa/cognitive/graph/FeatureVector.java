package dev.engawa.cognitive.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/** Fixed-schema retrieval/relevance feature vector shared by the fixed gate and the learned predictor. */
public final class FeatureVector {
    public static final String[] NAMES = {
            // lexical (BM25)
            "bm25_top1", "bm25_top2", "bm25_margin", "bm25_gap_ratio", "bm25_top1_per_term", "bm25_hit_frac_top10",
            // dense (cosine)
            "dense_top1", "dense_top2", "dense_margin", "dense_mean_top10",
            // graph (PPR)
            "ppr_top1", "ppr_top2", "ppr_margin", "ppr_top1_share", "ppr_seed_count", "ppr_seed_cov", "ppr_query_cov",
            // entity overlap
            "entity_overlap_top1", "entity_overlap_top10", "graph_entity_cov",
            // focus coverage (Stage3-style)
            "focus_total", "focus_cov_w_top1", "focus_cov_w_top5", "focus_cov_w_top10", "oov_count", "oov_idf_frac",
            "oov_frac", "top1_focus_matched", "top1_full_focus",
            // sentence / answer-type
            "best_sent_cov_top1", "best_sent_cov_top5", "best_sent_ans_cov_top1", "best_sent_ans_cov_top5",
            "needs_answer_type", "answer_type_top1", "answer_type_top5",
            // session aggregation + fusion
            "sess_distinct_top10", "sess_top1_count", "sess_top1_agg_margin", "sess_top_session_frac",
            "sess_index_sessions", "q_terms", "q_chars", "rrf_top1", "rrf_margin"
    };

    private static final Map<String, Integer> INDEX = new LinkedHashMap<>();
    static {
        for (int i = 0; i < NAMES.length; i++) INDEX.put(NAMES[i], i);
    }

    private final double[] v = new double[NAMES.length];

    public FeatureVector() {}

    public static int indexOf(String name) {
        Integer i = INDEX.get(name);
        return i == null ? -1 : i;
    }

    public void set(String name, double value) {
        Integer i = INDEX.get(name);
        if (i == null) throw new IllegalArgumentException("unknown feature " + name);
        v[i] = Double.isFinite(value) ? value : 0.0;
    }

    public void add(String name, double delta) {
        Integer i = INDEX.get(name);
        if (i == null) throw new IllegalArgumentException("unknown feature " + name);
        v[i] += Double.isFinite(delta) ? delta : 0.0;
    }

    public double get(String name) {
        Integer i = INDEX.get(name);
        if (i == null) throw new IllegalArgumentException("unknown feature " + name);
        return v[i];
    }

    public double getByIndex(int i) { return v[i]; }
    public double[] values() { return v; }
    public int size() { return NAMES.length; }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < NAMES.length; i++) m.put(NAMES[i], round(v[i]));
        return m;
    }

    public static FeatureVector fromJson(Map<String, Object> m) {
        FeatureVector fv = new FeatureVector();
        if (m == null) return fv;
        for (int i = 0; i < NAMES.length; i++) {
            Object o = m.get(NAMES[i]);
            if (o instanceof Number n) fv.v[i] = n.doubleValue();
        }
        return fv;
    }

    private static double round(double x) { return Math.round(x * 1e6) / 1e6; }
}
