package dev.engawa.cognitive.graph;

/** An immutable ranked list of local document indices (GraphIndex doc indices, 0-based) with scores. */
public final class RankedList {
    public final String name;
    public final int[] docs;
    public final double[] scores;
    public final int size;

    public RankedList(String name, int[] docs, double[] scores, int size) {
        this.name = name == null ? "" : name;
        this.docs = docs; this.scores = scores; this.size = Math.max(0, size);
    }

    public static RankedList empty(String name) {
        return new RankedList(name, new int[0], new double[0], 0);
    }

    /** Sorts the first n pairs by score desc then doc asc and keeps at most limit entries. */
    public static RankedList sorted(String name, int[] docs, double[] scores, int n, int limit) {
        int take = limit > 0 ? Math.min(limit, n) : n;
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        java.util.Arrays.sort(order, (a, b) -> {
            int c = Double.compare(scores[b], scores[a]);
            if (c != 0) return c;
            return Integer.compare(docs[a], docs[b]);
        });
        int[] od = new int[take];
        double[] os = new double[take];
        for (int i = 0; i < take; i++) {
            od[i] = docs[order[i]];
            os[i] = scores[order[i]];
        }
        return new RankedList(name, od, os, take);
    }

    /** 1-based rank of doc in this list, or -1 if absent. */
    public int rankOf(int doc) {
        for (int i = 0; i < size; i++) if (docs[i] == doc) return i + 1;
        return -1;
    }

    public int docAt(int i) { return docs[i]; }
    public double scoreAt(int i) { return scores[i]; }
    public double topScore() { return size > 0 ? scores[0] : 0.0; }
    public int docId(int i) { return docs[i]; }
}
