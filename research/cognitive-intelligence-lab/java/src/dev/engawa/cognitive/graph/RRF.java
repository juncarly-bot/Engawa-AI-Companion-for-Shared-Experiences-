package dev.engawa.cognitive.graph;

import java.util.Arrays;
import java.util.List;

/**
 * Reciprocal Rank Fusion: score(d) = sum_i weight_i / (k + rank_i(d)), rank 1-based. Deterministic tie-break by
 * best (smallest) rank sum then doc index ascending.
 */
public final class RRF {
    private RRF() {}

    public static RankedList fuse(String name, int n, List<RankedList> lists, double[] weights, int k, int limit) {
        int kk = k > 0 ? k : 60;
        if (n <= 0) return RankedList.empty(name);
        double[] scores = new double[n];
        double[] rankSum = new double[n];
        int[] touched = new int[Math.min(n, 1024)];
        int tn = 0;
        boolean[] seen = new boolean[n];
        for (int li = 0; li < lists.size(); li++) {
            RankedList l = lists.get(li);
            if (l == null) continue;
            double w = weights != null && li < weights.length ? weights[li] : 1.0;
            if (w <= 0) continue;
            for (int r = 0; r < l.size; r++) {
                int d = l.docs[r];
                if (d < 0 || d >= n) continue;
                if (!seen[d]) {
                    seen[d] = true;
                    if (tn == touched.length) touched = Arrays.copyOf(touched, touched.length * 2);
                    touched[tn++] = d;
                }
                scores[d] += w / (kk + (r + 1));
                rankSum[d] += (r + 1);
            }
        }
        if (tn == 0) return RankedList.empty(name);
        int take = limit > 0 ? Math.min(limit, tn) : tn;
        Integer[] order = new Integer[tn];
        for (int i = 0; i < tn; i++) order[i] = i;
        final double[] sc = scores;
        final double[] rs = rankSum;
        final int[] td = touched;
        Arrays.sort(order, (a, b) -> {
            int c = Double.compare(sc[td[b]], sc[td[a]]);
            if (c != 0) return c;
            c = Double.compare(rs[td[a]], rs[td[b]]);
            if (c != 0) return c;
            return Integer.compare(td[a], td[b]);
        });
        int[] od = new int[take];
        double[] os = new double[take];
        for (int i = 0; i < take; i++) {
            od[i] = td[order[i]];
            os[i] = sc[od[i]];
        }
        return new RankedList(name, od, os, take);
    }

    /** Direct RRF score for one document given its 1-based ranks (-1 = not ranked). Exposed for tests. */
    public static double score(double[] weights, int k, int... ranks) {
        double s = 0;
        for (int i = 0; i < ranks.length; i++) {
            if (ranks[i] <= 0) continue;
            double w = weights != null && i < weights.length ? weights[i] : 1.0;
            if (w > 0) s += w / (k + ranks[i]);
        }
        return s;
    }
}
