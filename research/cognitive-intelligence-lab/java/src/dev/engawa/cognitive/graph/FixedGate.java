package dev.engawa.cognitive.graph;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Existing-style fixed threshold abstention gate, mirroring {@code Stage3Verifier.decide} / Stage3Config frozen
 * thresholds on the graph retrieval feature vector:
 * <pre>
 *   low_relevance                    : top score &lt; abstainMinTopScore
 *   insufficient_focus_coverage      : focusCovTop10 &lt; 0.44
 *   top1_focus_coverage              : focusCovTop1  &lt; 0.10
 *   missing_focus_anchor             : oovIdfFrac &gt;= 0.58 &amp;&amp; focusCovTop10 &lt; 0.80
 *   insufficient_sentence_evidence   : bestSentAnsCovTop5 &lt; 0.22
 * </pre>
 * Thresholds are frozen from Stage 3 defaults and are also configurable for calibration experiments.
 */
public final class FixedGate {
    public double abstainMinTopScore = 0.0001;
    public double abstainFocusCovTop10 = 0.44;
    public double abstainFocusCovTop1 = 0.10;
    public double abstainOovIdf = 0.58;
    public double abstainSentenceCov = 0.22;

    public FixedGate() {}

    public FixedGate(double abstainMinTopScore, double abstainFocusCovTop10, double abstainFocusCovTop1,
                     double abstainOovIdf, double abstainSentenceCov) {
        this.abstainMinTopScore = abstainMinTopScore;
        this.abstainFocusCovTop10 = abstainFocusCovTop10;
        this.abstainFocusCovTop1 = abstainFocusCovTop1;
        this.abstainOovIdf = abstainOovIdf;
        this.abstainSentenceCov = abstainSentenceCov;
    }

    /** Returns abstain reason, or null when the gate accepts the top evidence. */
    public String decide(FeatureVector f) {
        if (f.get("rrf_top1") < abstainMinTopScore) return "low_relevance";
        if (f.get("focus_total") > 0 && f.get("focus_cov_w_top10") < abstainFocusCovTop10) return "insufficient_focus_coverage";
        if (f.get("focus_total") > 0 && f.get("focus_cov_w_top1") < abstainFocusCovTop1) return "top1_focus_coverage";
        if (f.get("focus_total") > 0 && f.get("oov_idf_frac") >= abstainOovIdf && f.get("focus_cov_w_top10") < 0.80)
            return "missing_focus_anchor";
        if (f.get("focus_total") > 0 && abstainSentenceCov > 0 && f.get("best_sent_ans_cov_top5") < abstainSentenceCov)
            return "insufficient_sentence_evidence";
        return null;
    }

    public boolean abstain(FeatureVector f) { return decide(f) != null; }

    public Map<String, Object> toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("abstainMinTopScore", abstainMinTopScore);
        m.put("abstainFocusCovTop10", abstainFocusCovTop10);
        m.put("abstainFocusCovTop1", abstainFocusCovTop1);
        m.put("abstainOovIdf", abstainOovIdf);
        m.put("abstainSentenceCov", abstainSentenceCov);
        return m;
    }
}
