package dev.engawa.cognitive.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact Okapi BM25 index over canonical content tokens ({@link GraphText#terms(String)}). Built from postings
 * loaded out of SQLite (or any store) and scored in memory; independent of Stage 3 internals.
 */
public final class BM25Index {
    public static final class PostingList {
        public final int[] docs;
        public final short[] tf;
        public PostingList(int[] docs, short[] tf) { this.docs = docs; this.tf = tf; }
        public int df() { return docs.length; }
    }

    public final Map<String, PostingList> postings;
    public final int n;
    public final int[] docLen;
    public final double avgdl;
    public final double k1, b;

    public BM25Index(Map<String, PostingList> postings, int n, int[] docLen, double k1, double b) {
        this.postings = postings;
        this.n = n;
        this.docLen = docLen;
        long sum = 0;
        for (int i = 0; i < n; i++) sum += docLen[i];
        this.avgdl = n > 0 ? Math.max(1e-9, (double) sum / n) : 1.0;
        this.k1 = k1; this.b = b;
    }

    public static Map<String, Integer> termFreq(String text) {
        LinkedHashMap<String, Integer> tf = new LinkedHashMap<>();
        for (String t : GraphText.terms(text)) tf.merge(t, 1, Integer::sum);
        return tf;
    }

    public static Map<String, Integer> termFreq(String text, int maxChars) {
        LinkedHashMap<String, Integer> tf = new LinkedHashMap<>();
        for (String t : GraphText.terms(text, maxChars)) tf.merge(t, 1, Integer::sum);
        return tf;
    }

    public int df(String term) {
        PostingList p = postings.get(term);
        return p == null ? 0 : p.df();
    }

    public double idf(String term) {
        int df = df(term);
        return Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
    }

    /** BM25 ranking for a query; returns the top {@code limit} documents by score (score &gt; 0 only). */
    public RankedList search(Map<String, Integer> queryTf, int limit) {
        if (n == 0 || queryTf == null || queryTf.isEmpty()) return RankedList.empty("bm25");
        double[] scores = new double[n];
        int[] touched = new int[Math.min(n, 1024)];
        int tn = 0;
        for (Map.Entry<String, Integer> qe : queryTf.entrySet()) {
            PostingList pl = postings.get(qe.getKey());
            if (pl == null) continue;
            double idf = Math.log(1.0 + (n - pl.df() + 0.5) / (pl.df() + 0.5));
            double qw = 1.0 + Math.log(qe.getValue());
            double bonus = idf * qw * (k1 + 1.0);
            for (int i = 0; i < pl.docs.length; i++) {
                int d = pl.docs[i];
                double tf = pl.tf[i];
                double denom = tf + k1 * (1.0 - b + b * docLen[d] / avgdl);
                if (scores[d] == 0.0) {
                    if (tn == touched.length) touched = Arrays.copyOf(touched, touched.length * 2);
                    touched[tn++] = d;
                }
                scores[d] += bonus * tf / denom;
            }
        }
        if (tn == 0) return RankedList.empty("bm25");
        int take = limit > 0 ? Math.min(limit, tn) : tn;
        Integer[] order = new Integer[tn];
        for (int i = 0; i < tn; i++) order[i] = i;
        final double[] sc = scores;
        final int[] td = touched;
        Arrays.sort(order, (a, b2) -> {
            int c = Double.compare(sc[td[b2]], sc[td[a]]);
            if (c != 0) return c;
            return Integer.compare(td[a], td[b2]);
        });
        int[] od = new int[take];
        double[] os = new double[take];
        for (int i = 0; i < take; i++) {
            od[i] = td[order[i]];
            os[i] = sc[od[i]];
        }
        return new RankedList("bm25", od, os, take);
    }

    /** Full score vector (diagnostics); index by doc index. */
    public double[] scoreAll(Map<String, Integer> queryTf) {
        double[] scores = new double[n];
        if (n == 0 || queryTf == null) return scores;
        for (Map.Entry<String, Integer> qe : queryTf.entrySet()) {
            PostingList pl = postings.get(qe.getKey());
            if (pl == null) continue;
            double idf = Math.log(1.0 + (n - pl.df() + 0.5) / (pl.df() + 0.5));
            double qw = 1.0 + Math.log(qe.getValue());
            for (int i = 0; i < pl.docs.length; i++) {
                int d = pl.docs[i];
                double tf = pl.tf[i];
                double denom = tf + k1 * (1.0 - b + b * docLen[d] / avgdl);
                scores[d] += idf * qw * tf * (k1 + 1.0) / denom;
            }
        }
        return scores;
    }

    /** Mutable builder used by store adapters. */
    public static final class Builder {
        private final Map<String, List<int[]>> temp = new HashMap<>();
        // each entry stores {doc, tf}
        private int[] docLen;
        private int n;
        private final double k1, b;

        public Builder(int n, double k1, double b) {
            this.n = n; this.k1 = k1; this.b = b;
            this.docLen = new int[n];
        }
        public void setDocLen(int doc, int len) {
            if (doc + 1 > n) n = doc + 1;
            if (doc >= docLen.length) docLen = java.util.Arrays.copyOf(docLen, Math.max(doc + 1, docLen.length * 2 + 8));
            docLen[doc] = len;
        }
        public void add(String term, int doc, int tf) {
            if (doc + 1 > n) n = doc + 1;
            temp.computeIfAbsent(term, k -> new ArrayList<>()).add(new int[]{doc, tf});
        }
        public BM25Index build() {
            if (docLen.length != n) docLen = java.util.Arrays.copyOf(docLen, n);
            Map<String, PostingList> map = new HashMap<>(temp.size() * 2);
            for (Map.Entry<String, List<int[]>> e : temp.entrySet()) {
                List<int[]> l = e.getValue();
                l.sort((a, b2) -> Integer.compare(a[0], b2[0]));
                int[] docs = new int[l.size()];
                short[] tf = new short[l.size()];
                for (int i = 0; i < l.size(); i++) {
                    docs[i] = l.get(i)[0];
                    tf[i] = (short) Math.min(32767, l.get(i)[1]);
                }
                map.put(e.getKey(), new PostingList(docs, tf));
            }
            return new BM25Index(map, n, docLen, k1, b);
        }
    }
}
