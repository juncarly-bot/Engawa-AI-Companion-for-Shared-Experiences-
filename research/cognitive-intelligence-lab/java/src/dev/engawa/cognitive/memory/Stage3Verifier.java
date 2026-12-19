package dev.engawa.cognitive.memory;

import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.PorterStemmer;
import dev.engawa.episodic.Stage2Text;
import dev.engawa.episodic.SynonymLexicon;
import dev.engawa.episodic.Tokens;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Evidence verification separated from candidate extraction. It receives the top candidates from retrieval and
 * decides whether the memory supports an answer, using focus-term coverage (with stem/synonym aliases), OOV /
 * missing anchors, proper phrase checks and sentence-level answer-type support. Thresholds live in
 * {@link Stage3Config} and are frozen after development experiments.
 */
public final class Stage3Verifier {
    private Stage3Verifier() {}

    public static final class Result {
        public boolean abstain = false;
        public String reason = "grounded";
        public double focusCovTop1 = 0, focusCovTop10 = 0;
        public int focusMatchedTop1 = 0, focusMatchedTop10 = 0, focusTotal = 0;
        public double oovIdfFrac = 0, oovFrac = 0;
        public int missingRareTop1 = 0, missingRareTop10 = 0;
        public int missingProperTop1 = 0, missingProperTop10 = 0;
        public int phraseMissingTop1 = 0, phraseMissingTop10 = 0;
        public double bestSentCovTop1 = 0, bestSentCovTop5 = 0, bestSentAnsCovTop1 = 0, bestSentAnsCovTop5 = 0;
        public boolean needsAnswerType = false;
        public Map<String, Object> features = new LinkedHashMap<>();
    }

    private static Map<String, List<String>> aliasCache = new HashMap<>();

    private static List<String> aliases(String t) {
        List<String> cached = aliasCache.get(t);
        if (cached != null) return cached;
        LinkedHashSet<String> out = new LinkedHashSet<>();
        out.add(t);
        if (Stage2Text.isLatinWord(t) && t.length() >= 3) {
            out.add("st:" + PorterStemmer.stem(t));
        }
        out.addAll(SynonymLexicon.concepts(Tokens.normalize(t)));
        List<String> list = new ArrayList<>(out);
        if (aliasCache.size() > 50000) aliasCache.clear();
        aliasCache.put(t, list);
        return list;
    }

    private static boolean containsAlias(Map<String, Integer> tf, List<String> aliases) {
        for (String a : aliases) if (tf.containsKey(a)) return true;
        return false;
    }

    private static boolean containsAlias(Set<String> toks, List<String> aliases) {
        for (String a : aliases) if (toks.contains(a)) return true;
        return false;
    }

    private static int aliasDf(List<String> aliases, Stage3Engine.DfLookup dfLookup) {
        int best = 0;
        for (String a : aliases) {
            int df = dfLookup.df(a, false);
            if (df > best) best = df;
        }
        return best;
    }

    public static Result verify(Stage3Engine.QueryPlan3 p, List<Stage3Engine.Cand> pool, Stage3Config cfg,
                                int totalN, Stage3Engine.DfLookup dfLookup) {
        Result r = new Result();
        r.focusTotal = p.focus.size();
        r.needsAnswerType = p.intent.equals("NUMBER") || p.intent.equals("DURATION") || p.intent.equals("TIME");
        if (pool.isEmpty()) { r.abstain = true; r.reason = "no_candidates"; return r; }
        int topN = Math.min(10, pool.size());
        List<Stage3Engine.Cand> top = pool.subList(0, topN);
        Stage3Engine.Cand c0 = top.get(0);
        Stage3Engine.HotDoc h0 = c0.prof;
        if (p.focus.isEmpty()) {
            r.features.put("focus_total", 0);
            return r;
        }
        Stage2Text.Config tc = Stage3Text.s2Config(cfg);
        Map<String, Integer> dfoc = new HashMap<>();
        Map<String, List<String>> aliasMap = new HashMap<>();
        Map<String, Double> idfw = new HashMap<>();
        double totalW = 0;
        for (String t : p.focus) {
            List<String> al = aliases(t);
            aliasMap.put(t, al);
            int df = aliasDf(al, dfLookup);
            dfoc.put(t, df);
            double w = Math.log(1.0 + (totalN - df + 0.5) / (df + 0.5));
            idfw.put(t, w);
            totalW += w;
        }
        double w1 = 0, w10 = 0, oovW = 0;
        int oovN = 0, match1 = 0, match10 = 0;
        int rareThreshold = Math.max(2, (int) Math.floor(totalN * 0.06));
        int missRare1 = 0, missRare10 = 0;
        for (String t : p.focus) {
            List<String> al = aliasMap.get(t);
            double w = idfw.getOrDefault(t, 0.0);
            int df = dfoc.getOrDefault(t, 0);
            boolean in1 = containsAlias(h0.s2tf, al);
            if (in1) { w1 += w; match1++; }
            boolean in10 = in1;
            if (!in10) {
                for (int i = 1; i < topN; i++) if (containsAlias(top.get(i).prof.s2tf, al)) { in10 = true; break; }
            }
            if (in10) { w10 += w; match10++; }
            if (df == 0) { oovN++; oovW += w; }
            boolean rare = df <= rareThreshold || t.length() >= 7;
            if (rare && !in1) missRare1++;
            if (rare && !in10) missRare10++;
        }
        r.focusCovTop1 = totalW > 0 ? w1 / totalW : 0;
        r.focusCovTop10 = totalW > 0 ? w10 / totalW : 0;
        r.focusMatchedTop1 = match1; r.focusMatchedTop10 = match10;
        r.oovIdfFrac = totalW > 0 ? oovW / totalW : 0;
        r.oovFrac = (double) oovN / p.focus.size();
        r.missingRareTop1 = missRare1; r.missingRareTop10 = missRare10;

        String top1Norm = " " + Tokens.normalize(h0.rec.text) + " ";
        StringBuilder sb10 = new StringBuilder();
        for (Stage3Engine.Cand c : top) sb10.append(' ').append(Tokens.normalize(c.prof.rec.text));
        String top10Norm = sb10.toString();
        int mp1 = 0, mp10 = 0;
        for (String w : p.properWords) {
            if (!top1Norm.contains(w)) mp1++;
            if (!top10Norm.contains(w)) mp10++;
        }
        r.missingProperTop1 = mp1; r.missingProperTop10 = mp10;
        int ph1 = 0, ph10 = 0;
        for (String ph : p.properPhrases) {
            if (!top1Norm.contains(ph)) ph1++;
            if (!top10Norm.contains(ph)) ph10++;
        }
        r.phraseMissingTop1 = ph1; r.phraseMissingTop10 = ph10;

        // sentence-level evidence + answer-type binding (top 5 candidates)
        int sentLimit = Math.min(5, pool.size());
        for (int ci = 0; ci < sentLimit; ci++) {
            Stage3Engine.Cand c = pool.get(ci);
            for (String sent : Stage3Text.sentenceSplit(c.prof.rec.text)) {
                Set<String> stoks = new HashSet<>(Stage2Text.lexical(sent, tc));
                double cov = 0;
                for (String t : p.focus) if (containsAlias(stoks, aliasMap.get(t))) cov += idfw.getOrDefault(t, 0.0);
                double covN = totalW > 0 ? cov / totalW : 0;
                boolean at = Stage3Text.answerTypePresent(sent, p.intent);
                if (ci == 0) {
                    r.bestSentCovTop1 = Math.max(r.bestSentCovTop1, covN);
                    if (at) r.bestSentAnsCovTop1 = Math.max(r.bestSentAnsCovTop1, covN);
                }
                r.bestSentCovTop5 = Math.max(r.bestSentCovTop5, covN);
                if (at) r.bestSentAnsCovTop5 = Math.max(r.bestSentAnsCovTop5, covN);
            }
        }

        r.features.put("focus_total", p.focus.size());
        r.features.put("focus_cov_w_top1", round(r.focusCovTop1));
        r.features.put("focus_cov_w_top10", round(r.focusCovTop10));
        r.features.put("oov_count", oovN); r.features.put("oov_frac", round(r.oovFrac));
        r.features.put("oov_idf_frac", round(r.oovIdfFrac));
        r.features.put("missing_rare_top1", missRare1); r.features.put("missing_rare_top10", missRare10);
        r.features.put("missing_proper_top1", mp1); r.features.put("missing_proper_top10", mp10);
        r.features.put("phrase_missing_top1", ph1); r.features.put("phrase_missing_top10", ph10);
        r.features.put("best_sent_cov_top1", round(r.bestSentCovTop1));
        r.features.put("best_sent_cov_top5", round(r.bestSentCovTop5));
        r.features.put("best_sent_ans_cov_top1", round(r.bestSentAnsCovTop1));
        r.features.put("best_sent_ans_cov_top5", round(r.bestSentAnsCovTop5));
        r.features.put("intent", p.intent);
        r.features.put("top_score", c0.score);

        if (!cfg.enableVerification || !cfg.enableAbstention) return r;
        if (c0.score < cfg.abstainMinTopScore) { r.abstain = true; r.reason = "low_relevance"; return r; }
        String reason = decide(r, cfg);
        if (reason != null) { r.abstain = true; r.reason = reason; }
        return r;
    }

    /** Frozen answerability rules (thresholds from Stage3Config). */
    static String decide(Result f, Stage3Config cfg) {
        if (f.focusTotal > 0 && f.focusCovTop10 < cfg.abstainFocusCovTop10) return "insufficient_focus_coverage";
        if (f.focusTotal > 0 && f.focusCovTop1 < cfg.abstainFocusCovTop1) return "top1_focus_coverage";
        if (f.focusTotal > 0 && f.oovIdfFrac >= cfg.abstainOovIdf && f.focusCovTop10 < 0.80) return "missing_focus_anchor";
        if (f.focusTotal > 0 && cfg.abstainSentenceCov > 0 && f.bestSentAnsCovTop5 < cfg.abstainSentenceCov)
            return "insufficient_sentence_evidence";
        if (cfg.enableProperAbstention && f.missingProperTop10 > 0 && f.focusCovTop10 < 0.75) return "missing_proper_anchor";
        if (cfg.enablePhraseAbstention && f.phraseMissingTop10 > 0 && f.focusCovTop10 < 0.75) return "missing_phrase_anchor";
        if (cfg.requireAnswerType && f.needsAnswerType && f.bestSentAnsCovTop5 < cfg.abstainAnswerTypeCov) return "answer_type_unsupported";
        return null;
    }

    private static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }
}
