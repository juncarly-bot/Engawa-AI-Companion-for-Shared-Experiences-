package dev.engawa.cognitive.graph;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Computes the relevance / abstention feature vector from one retrieval trace (BM25, dense, PPR, fused ranking).
 * Focus-coverage, OOV-anchor, sentence-coverage and answer-type features mirror the Stage3Verifier feature family,
 * while BM25/dense/PPR margins, entity overlap and session aggregation features are specific to graph hybrid
 * retrieval. Purely a function of the {@link GraphIndex} and ranked lists, so it is store-independent.
 */
public final class FeatureExtractor {
    private FeatureExtractor() {}

    public static FeatureVector extract(GraphIndex idx, String query, RankedList bm25, RankedList dense, RankedList ppr,
                                        RankedList fused, double[] pprDocScores, int pprSeedCount, int queryEntityCandidates,
                                        Map<String, Integer> queryTf) {
        FeatureVector fv = new FeatureVector();
        int n = idx.n;
        // ---------------- BM25
        double b1 = bm25 != null ? bm25.topScore() : 0.0;
        double b2 = bm25 != null && bm25.size > 1 ? bm25.scores[1] : 0.0;
        fv.set("bm25_top1", b1);
        fv.set("bm25_top2", b2);
        fv.set("bm25_margin", b1 - b2);
        fv.set("bm25_gap_ratio", b1 > 0 ? (b1 - b2) / b1 : 0.0);
        fv.set("bm25_top1_per_term", queryTf == null || queryTf.isEmpty() ? 0.0 : b1 / queryTf.size());
        fv.set("bm25_hit_frac_top10", bm25 == null ? 0.0 : Math.min(10, bm25.size) / 10.0);

        // ---------------- dense
        double d1 = dense != null ? dense.topScore() : 0.0;
        double d2 = dense != null && dense.size > 1 ? dense.scores[1] : 0.0;
        double dmean = 0;
        if (dense != null) {
            int k = Math.min(10, dense.size);
            double s = 0;
            for (int i = 0; i < k; i++) s += dense.scores[i];
            if (k > 0) dmean = s / k;
        }
        fv.set("dense_top1", d1);
        fv.set("dense_top2", d2);
        fv.set("dense_margin", d1 - d2);
        fv.set("dense_mean_top10", dmean);

        // ---------------- PPR
        double p1 = ppr != null ? ppr.topScore() : 0.0;
        double p2 = ppr != null && ppr.size > 1 ? ppr.scores[1] : 0.0;
        double psumPass = 0;
        if (pprDocScores != null) for (double x : pprDocScores) psumPass += x;
        fv.set("ppr_top1", p1);
        fv.set("ppr_top2", p2);
        fv.set("ppr_margin", p1 - p2);
        fv.set("ppr_top1_share", psumPass > 0 ? p1 / psumPass : 0.0);
        fv.set("ppr_seed_count", pprSeedCount);
        fv.set("ppr_seed_cov", queryEntityCandidates > 0 ? (double) pprSeedCount / queryEntityCandidates : 0.0);

        // ---------------- focus terms + coverage
        LinkedHashSet<String> focus = GraphText.focusTerms(query);
        int focusTotal = focus.size();
        Map<String, Double> focusW = new LinkedHashMap<>();
        double totalW = 0, oovW = 0;
        int oovN = 0;
        for (String t : focus) {
            int df = idx.bm25.df(t);
            double w = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            focusW.put(t, w);
            totalW += w;
            if (df == 0) { oovN++; oovW += w; }
        }
        fv.set("focus_total", focusTotal);
        fv.set("oov_count", oovN);
        fv.set("oov_idf_frac", totalW > 0 ? oovW / totalW : 0.0);
        fv.set("oov_frac", focusTotal > 0 ? (double) oovN / focusTotal : 0.0);
        fv.set("ppr_query_cov", focusTotal > 0 ? Math.min(1.0, (double) pprSeedCount / focusTotal) : 0.0);

        Map<Integer, Set<String>> docTermCache = new HashMap<>();
        int topK = fused == null ? 0 : Math.min(10, fused.size);
        double[] covPerDoc = new double[topK];
        int[] matchedPerDoc = new int[topK];
        for (int r = 0; r < topK; r++) {
            int d = fused.docs[r];
            Set<String> ts = docTermCache.computeIfAbsent(d, k -> new HashSet<>(GraphText.terms(idx.content[k])));
            double cov = 0;
            int m = 0;
            for (String t : focus) if (ts.contains(t)) { cov += focusW.getOrDefault(t, 0.0); m++; }
            covPerDoc[r] = totalW > 0 ? cov / totalW : 0.0;
            matchedPerDoc[r] = m;
        }
        double covTop1 = topK > 0 ? covPerDoc[0] : 0.0;
        // Stage3-verifier semantics: focus_cov_w_top10 / top5 are UNION coverage across the top passages
        // (a focus term counts if any top-k passage contains it), while focus_cov_w_top1 is the top-1 passage only.
        Set<String> union5 = new HashSet<>(), union10 = new HashSet<>();
        for (int r = 0; r < topK; r++) {
            Set<String> ts = docTermCache.get(fused.docs[r]);
            for (String t : focus) {
                if (!ts.contains(t)) continue;
                union10.add(t);
                if (r < 5) union5.add(t);
            }
        }
        double wTop5 = 0, wTop10 = 0;
        for (String t : union5) wTop5 += focusW.getOrDefault(t, 0.0);
        for (String t : union10) wTop10 += focusW.getOrDefault(t, 0.0);
        double covTop5 = totalW > 0 ? wTop5 / totalW : 0.0;
        double covTop10 = totalW > 0 ? wTop10 / totalW : 0.0;
        fv.set("focus_cov_w_top1", covTop1);
        fv.set("focus_cov_w_top5", covTop5);
        fv.set("focus_cov_w_top10", covTop10);
        fv.set("top1_focus_matched", topK > 0 ? matchedPerDoc[0] : 0);
        fv.set("top1_full_focus", focusTotal > 0 && topK > 0 && matchedPerDoc[0] >= focusTotal ? 1.0 : 0.0);

        // ---------------- sentence-level evidence + answer-type cue
        String intent = GraphText.intent(query);
        boolean needsAt = intent.equals("NUMBER") || intent.equals("DURATION") || intent.equals("TIME");
        fv.set("needs_answer_type", needsAt ? 1.0 : 0.0);
        double bsCov1 = 0, bsCov5 = 0, bsAns1 = 0, bsAns5 = 0;
        boolean ansType1 = false, ansType5 = false;
        int sentK = Math.min(5, topK);
        for (int r = 0; r < sentK; r++) {
            int d = fused.docs[r];
            for (String sent : GraphText.sentences(idx.content[d])) {
                Set<String> st = new HashSet<>(GraphText.terms(sent));
                double cov = 0;
                for (String t : focus) if (st.contains(t)) cov += focusW.getOrDefault(t, 0.0);
                double covN = totalW > 0 ? cov / totalW : 0.0;
                boolean at = GraphText.answerTypePresent(sent, intent);
                if (r == 0) {
                    bsCov1 = Math.max(bsCov1, covN);
                    if (at) { bsAns1 = Math.max(bsAns1, covN); ansType1 = true; }
                }
                bsCov5 = Math.max(bsCov5, covN);
                if (at) { bsAns5 = Math.max(bsAns5, covN); ansType5 = true; }
            }
        }
        fv.set("best_sent_cov_top1", bsCov1);
        fv.set("best_sent_cov_top5", bsCov5);
        fv.set("best_sent_ans_cov_top1", bsAns1);
        fv.set("best_sent_ans_cov_top5", bsAns5);
        fv.set("answer_type_top1", ansType1 ? 1.0 : 0.0);
        fv.set("answer_type_top5", ansType5 ? 1.0 : 0.0);

        // ---------------- entity overlap
        LinkedHashMap<String, Double> qNames = new LinkedHashMap<>();
        for (Mention m : EntityExtractor.extractQuery(query, 32)) qNames.merge(m.name, m.weight, Double::sum);
        for (String ft : focus) qNames.merge(ft, 1.0, Double::sum);
        int qNamesN = qNames.size();
        double graphCov = 0;
        for (String qn : qNames.keySet()) if (idx.entityOf(qn) >= 0) graphCov++;
        fv.set("graph_entity_cov", qNamesN > 0 ? graphCov / qNamesN : 0.0);
        double ov1 = 0;
        if (topK > 0) {
            int d = fused.docs[0];
            Set<String> ents = new HashSet<>();
            int[] es = idx.docEntities[d];
            if (es != null) for (int e : es) ents.add(idx.entityNames[e]);
            int m = 0;
            for (String qn : qNames.keySet()) if (ents.contains(qn)) m++;
            ov1 = qNamesN > 0 ? (double) m / qNamesN : 0.0;
        }
        double ov10 = 0;
        if (topK > 0) {
            Set<String> union = new HashSet<>();
            for (int r = 0; r < topK; r++) {
                int[] es = idx.docEntities[fused.docs[r]];
                if (es != null) for (int e : es) union.add(idx.entityNames[e]);
            }
            int m = 0;
            for (String qn : qNames.keySet()) if (union.contains(qn)) m++;
            ov10 = qNamesN > 0 ? (double) m / qNamesN : 0.0;
        }
        fv.set("entity_overlap_top1", ov1);
        fv.set("entity_overlap_top10", ov10);

        // ---------------- session aggregation + fusion
        Set<String> sessDistinct = new LinkedHashSet<>();
        for (int r = 0; r < topK; r++) sessDistinct.add(idx.sessionId[fused.docs[r]]);
        fv.set("sess_distinct_top10", sessDistinct.size());
        fv.set("sess_index_sessions", idx.sessionCount);
        int top1SessCount = 0;
        Map<String, Double> sessAgg = new LinkedHashMap<>();
        String top1Sess = topK > 0 ? idx.sessionId[fused.docs[0]] : "";
        for (int r = 0; r < topK; r++) {
            int d = fused.docs[r];
            String s = idx.sessionId[d];
            if (s.equals(top1Sess)) top1SessCount++;
            sessAgg.merge(s, fused.scores[r], Double::sum);
        }
        fv.set("sess_top1_count", top1SessCount);
        String bestSess = "";
        double bestAgg = -1, secondAgg = -1;
        for (Map.Entry<String, Double> e : sessAgg.entrySet()) {
            if (e.getValue() > bestAgg) { secondAgg = bestAgg; bestAgg = e.getValue(); bestSess = e.getKey(); }
            else if (e.getValue() > secondAgg) secondAgg = e.getValue();
        }
        if (bestSess.isEmpty()) { bestAgg = 0; secondAgg = 0; }
        fv.set("sess_top1_agg_margin", bestAgg - Math.max(0, secondAgg));
        fv.set("sess_top_session_frac", topK > 0 ? (double) java.util.Collections.frequency(new ArrayList<>(sessList(idx, fused, topK)), bestSess) / 10.0 : 0.0);
        fv.set("q_terms", queryTf == null ? 0 : queryTf.size());
        fv.set("q_chars", query == null ? 0 : query.length());
        double r1 = fused != null ? fused.topScore() : 0.0;
        double r2 = fused != null && fused.size > 1 ? fused.scores[1] : 0.0;
        fv.set("rrf_top1", r1);
        fv.set("rrf_margin", r1 - r2);
        return fv;
    }

    private static List<String> sessList(GraphIndex idx, RankedList fused, int topK) {
        List<String> l = new ArrayList<>(topK);
        for (int r = 0; r < topK; r++) l.add(idx.sessionId[fused.docs[r]]);
        return l;
    }
}
