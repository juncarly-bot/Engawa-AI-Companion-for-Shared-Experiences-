package dev.engawa.cognitive.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Facade over a {@link GraphStore}: writes, bi-temporal queries, HippoRAG-style retrieval
 * (BM25 + dense + entity-seeded PPR fused with RRF), retrieval features and abstention gates.
 */
public final class GraphMemory implements AutoCloseable {
    public static final String V_BM25 = "bm25";
    public static final String V_DENSE = "dense";
    public static final String V_PPR = "ppr";
    public static final String V_BM25_DENSE = "bm25_dense";
    public static final String V_BM25_DENSE_PPR = "bm25_dense_ppr";
    public static final String V_BM25_DENSE_PPR_EQ = "bm25_dense_ppr_eq_w1";
    public static final String V_RECENCY = "bm25_dense_ppr_recency";
    public static final String V_K10 = "bm25_dense_ppr_k10";
    public static final String V_K30 = "bm25_dense_ppr_k30";
    public static final String V_K100 = "bm25_dense_ppr_k100";
    public static final double RECENCY_ABLATION_WEIGHT = 0.3;

    private final GraphStore store;
    private final GraphConfig cfg;
    private GraphIndex cachedIndex;
    private TimeQuery cachedTime;
    private GraphIndex pprGraphOwner;
    private PPR.BipartiteGraph pprGraph;

    public GraphMemory(GraphStore store, GraphConfig cfg) {
        this.store = store;
        this.cfg = cfg == null ? (store.config() == null ? new GraphConfig() : store.config()) : cfg;
    }

    public GraphMemory(GraphStore store) { this(store, store.config()); }

    public GraphConfig config() { return cfg; }
    public GraphStore store() { return store; }
    public void invalidateCache() { cachedIndex = null; cachedTime = null; pprGraphOwner = null; pprGraph = null; }

    // ------------------------------------------------------------------ writes

    public long remember(Passage p) throws Exception {
        long id = store.addPassage(p);
        invalidateCache();
        return id;
    }

    public long rememberUpdate(Passage p, long supersedesId) throws Exception {
        long id = store.addUpdate(p, supersedesId);
        invalidateCache();
        return id;
    }

    public boolean invalidatePassage(long id, long at) throws Exception { invalidateCache(); return store.invalidatePassage(id, at); }
    public boolean deletePassage(long id, long at) throws Exception { invalidateCache(); return store.deletePassage(id, at); }
    public boolean rollbackUpdate(long newId, long now) throws Exception { invalidateCache(); return store.rollbackUpdate(newId, now); }
    public long addEdge(Edge e) throws Exception { invalidateCache(); return store.addEdge(e); }
    public long addUpdateEdge(Edge e, long supersedesEdgeId) throws Exception { invalidateCache(); return store.addUpdateEdge(e, supersedesEdgeId); }

    // ------------------------------------------------------------------ index access

    public synchronized GraphIndex index(TimeQuery q) throws Exception {
        TimeQuery tq = q == null ? TimeQuery.latest(System.currentTimeMillis()) : q;
        if (cachedIndex != null && sameTime(cachedTime, tq)) return cachedIndex;
        GraphIndex idx = store.loadIndex(tq);
        cachedIndex = idx;
        cachedTime = tq.copy();
        return idx;
    }

    private static boolean sameTime(TimeQuery a, TimeQuery b) {
        if (a == null || b == null) return false;
        if (a.knownAt != b.knownAt || a.includeHistory != b.includeHistory || a.includeDeleted != b.includeDeleted) return false;
        return a.validAt == null ? b.validAt == null : a.validAt.equals(b.validAt);
    }

    // ------------------------------------------------------------------ retrieval

    public static final class Options {
        public TimeQuery time; // null -> latest(now)
        public long now = 0;
        public int limit = 0; // 0 -> cfg.defaultLimit
        public int candidateLimit = 0; // 0 -> cfg.candidateLimit
        public String queryId = "";
        public boolean allVariants = true;
        public boolean needRecency = false;
        public String gateMode = "none"; // "none" | "fixed" | "learned"
        public FixedGate fixedGate = new FixedGate();
        public RelevancePredictor predictor;
    }

    public static final class Trace {
        public GraphIndex idx;
        public String query = "", queryId = "";
        public TimeQuery time;
        public Map<String, Integer> queryTf = new LinkedHashMap<>();
        public RankedList bm25 = RankedList.empty(V_BM25);
        public RankedList dense = RankedList.empty(V_DENSE);
        public RankedList ppr = RankedList.empty(V_PPR);
        public RankedList recency = RankedList.empty("recency");
        public LinkedHashMap<String, RankedList> variants = new LinkedHashMap<>();
        public RankedList fused;
        public FeatureVector features = new FeatureVector();
        public float[] queryVector;
        public double[] pprDocScores;
        public int pprSeedCount = 0, pprQueryCandidates = 0, pprIterations = 0;
        public double pprResidual = 0.0;
        public String pprSkipReason = "";
        public String embeddingSource = "";
        public double tBm25Ms = 0, tDenseMs = 0, tPprMs = 0, tFuseMs = 0, tFeaturesMs = 0, tTotalMs = 0;
    }

    public static final class Hit {
        public int doc;
        public long passageId;
        public double score;
        public String content = "", sessionId = "", sourceRef = "", externalId = "", role = "";
        public int turnIdx;
        public long eventTime;
        public boolean hasAnswer;
    }

    public static final class Result {
        public Trace trace;
        public List<Hit> hits = new ArrayList<>();
        public boolean fixedGateAbstain;
        public String fixedGateReason;
        public boolean predictorAbstain;
        public double predictorProbability = Double.NaN;
        public boolean abstained;
        public String abstainReason = "";
    }

    /** Runs BM25, dense and PPR retrieval, RRF fusion (all ablation variants) and feature extraction. */
    public Trace retrieve(GraphIndex idx, String query, String queryId, long now, boolean allVariants) {
        Trace t = new Trace();
        t.idx = idx;
        t.query = query == null ? "" : query;
        t.queryId = queryId == null ? "" : queryId;
        t.time = TimeQuery.latest(now);
        long tAll0 = System.nanoTime();
        int cand = Math.max(1, cfg.candidateLimit);
        EmbeddingTable.Provider provider = store.embeddingProvider();
        t.embeddingSource = provider == null ? "" : provider.name();

        // ---- BM25
        long t0 = System.nanoTime();
        Map<String, Integer> qTf = BM25Index.termFreq(t.query);
        t.queryTf = qTf;
        t.bm25 = idx.bm25.search(qTf, cand);
        t.tBm25Ms = (System.nanoTime() - t0) / 1e6;

        // ---- dense
        t0 = System.nanoTime();
        float[] qvec = provider == null ? null : provider.embedQuery(queryId, t.query);
        t.queryVector = qvec;
        t.dense = denseSearch(idx, qvec, cand);
        t.tDenseMs = (System.nanoTime() - t0) / 1e6;

        // ---- graph PPR
        t0 = System.nanoTime();
        runPpr(idx, t);
        t.tPprMs = (System.nanoTime() - t0) / 1e6;

        // ---- recency prior (event_time descending; used by the optional +recency RRF ablation)
        t.recency = recencyRank(idx, cand);

        // ---- fusion
        t0 = System.nanoTime();
        int n = idx.n;
        double[] w3 = {cfg.rrfWBm25, cfg.rrfWDense, cfg.rrfWPpr};
        List<RankedList> l3 = Arrays.asList(t.bm25, t.dense, t.ppr);
        RankedList primary = RRF.fuse(V_BM25_DENSE_PPR, n, l3, w3, cfg.rrfK, cand);
        t.variants.put(V_BM25, t.bm25);
        t.variants.put(V_DENSE, t.dense);
        t.variants.put(V_PPR, t.ppr);
        t.variants.put(V_BM25_DENSE_PPR, primary);
        if (allVariants) {
            t.variants.put(V_BM25_DENSE, RRF.fuse(V_BM25_DENSE, n, Arrays.asList(t.bm25, t.dense),
                    new double[]{cfg.rrfWBm25, cfg.rrfWDense}, cfg.rrfK, cand));
            t.variants.put(V_BM25_DENSE_PPR_EQ, RRF.fuse(V_BM25_DENSE_PPR_EQ, n, l3,
                    new double[]{1.0, 1.0, 1.0}, cfg.rrfK, cand));
            t.variants.put(V_RECENCY, RRF.fuse(V_RECENCY, n, Arrays.asList(t.bm25, t.dense, t.ppr, t.recency),
                    new double[]{cfg.rrfWBm25, cfg.rrfWDense, cfg.rrfWPpr, RECENCY_ABLATION_WEIGHT}, cfg.rrfK, cand));
            t.variants.put(V_K10, RRF.fuse(V_K10, n, l3, w3, 10, cand));
            t.variants.put(V_K30, RRF.fuse(V_K30, n, l3, w3, 30, cand));
            t.variants.put(V_K100, RRF.fuse(V_K100, n, l3, w3, 100, cand));
        }
        t.fused = primary;
        t.tFuseMs = (System.nanoTime() - t0) / 1e6;

        // ---- features
        t0 = System.nanoTime();
        t.features = FeatureExtractor.extract(idx, t.query, t.bm25, t.dense, t.ppr, t.fused, t.pprDocScores,
                t.pprSeedCount, t.pprQueryCandidates, qTf);
        t.tFeaturesMs = (System.nanoTime() - t0) / 1e6;
        t.tTotalMs = (System.nanoTime() - tAll0) / 1e6;
        return t;
    }

    private void runPpr(GraphIndex idx, Trace t) {
        int n = idx.n, e = idx.e;
        double[] docScores = new double[n];
        t.pprDocScores = docScores;
        if (n == 0 || e == 0) { t.pprSkipReason = "empty_graph"; t.ppr = RankedList.empty(V_PPR); return; }
        LinkedHashMap<String, Double> qNames = new LinkedHashMap<>();
        for (Mention m : EntityExtractor.extractQuery(t.query, 32)) qNames.merge(m.name, m.weight, Double::sum);
        for (String ft : GraphText.focusTerms(t.query)) qNames.merge(ft, 1.0, Double::sum);
        t.pprQueryCandidates = qNames.size();
        double[] seeds = new double[e];
        int seedCount = 0;
        for (Map.Entry<String, Double> qe : qNames.entrySet()) {
            int ei = idx.entityOf(qe.getKey());
            if (ei < 0) continue;
            int df = idx.entityDf[ei];
            double idf = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            double w = qe.getValue() * idf;
            if (w > seeds[ei]) {
                if (seeds[ei] == 0) seedCount++;
                seeds[ei] = w;
            }
        }
        t.pprSeedCount = seedCount;
        if (seedCount == 0) { t.pprSkipReason = "no_entity_seeds"; t.ppr = RankedList.empty(V_PPR); return; }
        PPR.BipartiteGraph g;
        if (pprGraphOwner == idx && pprGraph != null) g = pprGraph;
        else { g = PPR.buildGraph(idx); pprGraphOwner = idx; pprGraph = g; }
        PPR.Config pc = new PPR.Config(cfg.pprAlpha, cfg.pprMaxIter, cfg.pprTol);
        PPR.Result r = PPR.run(g, seeds, pc);
        System.arraycopy(r.docScores, 0, docScores, 0, Math.min(n, r.docScores.length));
        t.pprIterations = r.iterations;
        t.pprResidual = r.residual;
        t.ppr = PPR.rank(V_PPR, docScores, Math.max(1, cfg.candidateLimit));
        if (t.ppr.size == 0) t.pprSkipReason = "zero_passage_mass";
    }

    private static RankedList denseSearch(GraphIndex idx, float[] qvec, int limit) {
        int n = idx.n;
        if (qvec == null || qvec.length == 0 || !idx.hasVectors()) return RankedList.empty(V_DENSE);
        int[] docs = new int[n];
        double[] scores = new double[n];
        int m = 0;
        for (int d = 0; d < n; d++) {
            float[] v = idx.docVectors[d];
            if (v == null || v.length != qvec.length) continue;
            double s = 0;
            for (int i = 0; i < v.length; i++) s += v[i] * qvec[i];
            docs[m] = d;
            scores[m] = s;
            m++;
        }
        if (m == 0) return RankedList.empty(V_DENSE);
        // primitive top-k insertion (keeps the best `limit` by score desc, doc asc)
        int k = Math.min(limit, m);
        int[] bd = new int[k];
        double[] bs = new double[k];
        int sz = 0;
        for (int i = 0; i < m; i++) {
            int d = docs[i];
            double s = scores[i];
            if (sz < k) {
                int pos = sz;
                while (pos > 0 && betterDense(d, s, bd[pos - 1], bs[pos - 1])) { bd[pos] = bd[pos - 1]; bs[pos] = bs[pos - 1]; pos--; }
                bd[pos] = d; bs[pos] = s; sz++;
            } else if (betterDense(d, s, bd[k - 1], bs[k - 1])) {
                int pos = k - 1;
                while (pos > 0 && betterDense(d, s, bd[pos - 1], bs[pos - 1])) { bd[pos] = bd[pos - 1]; bs[pos] = bs[pos - 1]; pos--; }
                bd[pos] = d; bs[pos] = s;
            }
        }
        return new RankedList(V_DENSE, bd, bs, sz);
    }

    private static boolean betterDense(int d, double s, int od, double os) {
        if (s > os) return true;
        if (s < os) return false;
        return d < od;
    }

    private static RankedList recencyRank(GraphIndex idx, int limit) {
        int n = idx.n;
        if (n == 0) return RankedList.empty("recency");
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        Arrays.sort(order, (a, b) -> {
            int c = Long.compare(idx.eventTime[b], idx.eventTime[a]);
            if (c != 0) return c;
            c = Long.compare(idx.passageId[b], idx.passageId[a]);
            return c;
        });
        int k = Math.min(limit, n);
        int[] docs = new int[k];
        double[] scores = new double[k];
        for (int i = 0; i < k; i++) { docs[i] = order[i]; scores[i] = k - i; }
        return new RankedList("recency", docs, scores, k);
    }

    /** Retrieves using the cached index for the requested time filter and builds the result. */
    public Result search(String query, Options opts) throws Exception {
        Options o = opts == null ? new Options() : opts;
        long now = o.now > 0 ? o.now : System.currentTimeMillis();
        TimeQuery tq = o.time == null ? TimeQuery.latest(now) : o.time;
        GraphIndex idx = index(tq);
        Result r = evaluate(idx, query, o, now);
        r.trace.time = tq;
        return r;
    }

    /** Evaluates on an already loaded index (used by benchmarks and temporal snapshots). */
    public Result evaluate(GraphIndex idx, String query, Options opts, long now) {
        Options o = opts == null ? new Options() : opts;
        Result r = new Result();
        Trace tr = retrieve(idx, query, o.queryId, now, o.allVariants);
        r.trace = tr;
        int lim = o.limit > 0 ? o.limit : cfg.defaultLimit;
        for (int i = 0; i < tr.fused.size && r.hits.size() < lim; i++) {
            int d = tr.fused.docs[i];
            Hit h = new Hit();
            h.doc = d; h.passageId = idx.passageId[d]; h.score = tr.fused.scores[i];
            h.content = idx.content[d]; h.sessionId = idx.sessionId[d]; h.sourceRef = idx.sourceRef[d];
            h.externalId = idx.externalId[d]; h.role = idx.role[d]; h.turnIdx = idx.turnIdx[d];
            h.eventTime = idx.eventTime[d]; h.hasAnswer = idx.hasAnswer[d];
            r.hits.add(h);
        }
        FixedGate gate = o.fixedGate == null ? new FixedGate() : o.fixedGate;
        String reason = gate.decide(tr.features);
        r.fixedGateReason = reason;
        r.fixedGateAbstain = reason != null;
        if (o.predictor != null) {
            r.predictorProbability = o.predictor.probability(tr.features);
            r.predictorAbstain = r.predictorProbability < o.predictor.threshold;
        }
        if ("fixed".equals(o.gateMode)) {
            r.abstained = r.fixedGateAbstain;
            r.abstainReason = r.fixedGateAbstain ? reason : "";
        } else if ("learned".equals(o.gateMode)) {
            if (o.predictor == null) throw new IllegalArgumentException("learned gate requires predictor");
            r.abstained = r.predictorAbstain;
            r.abstainReason = r.predictorAbstain ? "learned_low_probability" : "";
        }
        return r;
    }

    @Override public void close() {
        // store lifecycle is owned by the caller
    }
}
