package dev.engawa.cognitive.graph;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * HippoRAG-style Personalized PageRank on the passage-entity bipartite graph.
 *
 * <p>Nodes are passages P and entities E. Undirected weighted edges come from mentions
 * ({@code passage_entities.weight}). The transition matrix is the row-normalised random walk on the bipartite graph
 * and the restart distribution lives on query-seeded entity nodes:
 * <pre>
 *   p_{t+1} = (1 - alpha) * seed + alpha * P^T p_t
 * </pre>
 * Implemented directly on CSR adjacency arrays with sparse power iteration; no graph database or matrix library.
 * The final passage probability vector p[P] is the PPR passage score (HippoRAG ranking signal).
 */
public final class PPR {
    private PPR() {}

    public static final class Config {
        public double alpha = 0.5; // damping: probability of following an edge
        public int maxIter = 20;
        public double tol = 1e-4;
        public Config() {}
        public Config(double alpha, int maxIter, double tol) { this.alpha = alpha; this.maxIter = maxIter; this.tol = tol; }
    }

    public static final class BipartiteGraph {
        public final int nDocs, nEnts;
        public final int[] docOff;   // length nDocs+1
        public final int[] docEnt;   // entity ids
        public final float[] docEntW;
        public final double[] docWSum;
        public final int[] entOff;   // length nEnts+1
        public final int[] entDoc;   // doc ids
        public final float[] entDocW;
        public final double[] entWSum;

        BipartiteGraph(int nDocs, int nEnts, int[] docOff, int[] docEnt, float[] docEntW, double[] docWSum,
                       int[] entOff, int[] entDoc, float[] entDocW, double[] entWSum) {
            this.nDocs = nDocs; this.nEnts = nEnts;
            this.docOff = docOff; this.docEnt = docEnt; this.docEntW = docEntW; this.docWSum = docWSum;
            this.entOff = entOff; this.entDoc = entDoc; this.entDocW = entDocW; this.entWSum = entWSum;
        }
    }

    public static final class Result {
        public final double[] docScores;
        public final double[] entScores;
        public final int iterations;
        public final double residual;
        public final int seedCount;
        public final double seedMass;

        Result(double[] docScores, double[] entScores, int iterations, double residual, int seedCount, double seedMass) {
            this.docScores = docScores; this.entScores = entScores; this.iterations = iterations;
            this.residual = residual; this.seedCount = seedCount; this.seedMass = seedMass;
        }
    }

    /** Builds CSR adjacency from a loaded GraphIndex snapshot (passage mentions). */
    public static BipartiteGraph buildGraph(GraphIndex idx) {
        int n = idx.n, e = idx.e;
        int[] docOff = new int[n + 1];
        double[] docWSum = new double[n];
        int total = 0;
        for (int d = 0; d < n; d++) {
            docOff[d] = total;
            int[] es = idx.docEntities[d];
            float[] ws = idx.docEntityWeights[d];
            int k = es == null ? 0 : es.length;
            total += k;
            double s = 0;
            for (int i = 0; i < k; i++) s += ws[i];
            docWSum[d] = s;
        }
        docOff[n] = total;
        int[] docEnt = new int[total];
        float[] docW = new float[total];
        int[] entDeg = new int[e];
        for (int d = 0; d < n; d++) {
            int[] es = idx.docEntities[d];
            float[] ws = idx.docEntityWeights[d];
            int k = es == null ? 0 : es.length;
            int p = docOff[d];
            for (int i = 0; i < k; i++) {
                docEnt[p + i] = es[i];
                docW[p + i] = ws[i];
                entDeg[es[i]]++;
            }
        }
        int[] entOff = new int[e + 1];
        for (int i = 0; i < e; i++) entOff[i + 1] = entOff[i] + entDeg[i];
        int[] entDoc = new int[total];
        float[] entW = new float[total];
        double[] entWSum = new double[e];
        int[] cursor = Arrays.copyOf(entOff, e);
        for (int d = 0; d < n; d++) {
            int[] es = idx.docEntities[d];
            float[] ws = idx.docEntityWeights[d];
            int k = es == null ? 0 : es.length;
            for (int i = 0; i < k; i++) {
                int ent = es[i];
                int pos = cursor[ent]++;
                entDoc[pos] = d;
                entW[pos] = ws[i];
                entWSum[ent] += ws[i];
            }
        }
        return new BipartiteGraph(n, e, docOff, docEnt, docW, docWSum, entOff, entDoc, entW, entWSum);
    }

    /**
     * Runs PPR.
     * @param g bipartite adjacency
     * @param entitySeeds seed weights per entity (unnormalised, length g.nEnts); null means no seeds
     * @param cfg alpha / maxIter / tolerance
     */
    public static Result run(BipartiteGraph g, double[] entitySeeds, Config cfg) {
        int n = g.nDocs, e = g.nEnts;
        double alpha = cfg == null ? 0.5 : cfg.alpha;
        int maxIter = cfg == null ? 20 : cfg.maxIter;
        double tol = cfg == null ? 1e-4 : cfg.tol;
        double[] seed = new double[e];
        double totalSeed = 0;
        int seedCount = 0;
        if (entitySeeds != null) {
            for (int i = 0; i < Math.min(e, entitySeeds.length); i++) {
                double w = entitySeeds[i];
                if (w > 0) { seed[i] = w; totalSeed += w; seedCount++; }
            }
        }
        double[] pD = new double[n], pE = new double[e], nD = new double[n], nE = new double[e];
        if (totalSeed <= 0) return new Result(pD, pE, 0, 0.0, 0, 0.0);
        for (int i = 0; i < e; i++) if (seed[i] > 0) { seed[i] /= totalSeed; pE[i] = seed[i]; }
        double residual = 0;
        int iter = 0;
        for (int it = 0; it < Math.max(1, maxIter); it++) {
            iter = it + 1;
            Arrays.fill(nD, 0);
            Arrays.fill(nE, 0);
            for (int d = 0; d < n; d++) {
                double pd = pD[d];
                if (pd == 0 || g.docWSum[d] <= 0) continue;
                double m = alpha * pd / g.docWSum[d];
                for (int k = g.docOff[d], end = g.docOff[d + 1]; k < end; k++) nE[g.docEnt[k]] += m * g.docEntW[k];
            }
            for (int ent = 0; ent < e; ent++) {
                double pe = pE[ent];
                if (pe == 0 || g.entWSum[ent] <= 0) continue;
                double m = alpha * pe / g.entWSum[ent];
                for (int k = g.entOff[ent], end = g.entOff[ent + 1]; k < end; k++) nD[g.entDoc[k]] += m * g.entDocW[k];
            }
            double diff = 0;
            for (int d = 0; d < n; d++) {
                double v = nD[d];
                diff += Math.abs(v - pD[d]);
                pD[d] = v;
            }
            for (int ent = 0; ent < e; ent++) {
                double v = nE[ent] + (1.0 - alpha) * seed[ent];
                diff += Math.abs(v - pE[ent]);
                pE[ent] = v;
            }
            residual = diff;
            if (diff < tol) break;
        }
        return new Result(pD, pE, iter, residual, seedCount, totalSeed);
    }

    /** Ranks passages by PPR score descending (score &gt; 0), tie doc index ascending. */
    public static RankedList rank(String name, double[] docScores, int limit) {
        int n = docScores == null ? 0 : docScores.length;
        int cnt = 0;
        for (int d = 0; d < n; d++) if (docScores[d] > 0) cnt++;
        if (cnt == 0) return RankedList.empty(name);
        int take = limit > 0 ? Math.min(limit, cnt) : cnt;
        Integer[] order = new Integer[cnt];
        int p = 0;
        for (int d = 0; d < n; d++) if (docScores[d] > 0) order[p++] = d;
        Arrays.sort(order, (a, b) -> {
            int c = Double.compare(docScores[b], docScores[a]);
            return c != 0 ? c : Integer.compare(a, b);
        });
        int[] od = new int[take];
        double[] os = new double[take];
        for (int i = 0; i < take; i++) { od[i] = order[i]; os[i] = docScores[order[i]]; }
        return new RankedList(name, od, os, take);
    }

    public static Map<String, Object> summary(Result r) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("iterations", r.iterations);
        m.put("residual", r.residual);
        m.put("seed_count", r.seedCount);
        m.put("seed_mass", r.seedMass);
        return m;
    }
}
