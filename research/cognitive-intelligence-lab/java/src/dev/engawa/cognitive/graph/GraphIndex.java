package dev.engawa.cognitive.graph;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Store-independent in-memory retrieval snapshot. Contains eligible passages (already filtered by a
 * {@link TimeQuery} in the store), their BM25 postings, entity mentions (HippoRAG bipartite adjacency data),
 * embedding vectors and edges. BM25 / PPR / dense / RRF / feature extraction operate only on this object, so any
 * {@link GraphStore} implementation can feed the same core algorithms.
 */
public final class GraphIndex {
    public static final long NULL_TIME = Long.MIN_VALUE;

    public final int n;
    public final int e;
    public final long[] passageId;
    public final String[] externalId, content, sessionId, role, sourceRef, slotKey, tags;
    public final int[] turnIdx, length;
    public final boolean[] hasAnswer;
    public final long[] eventTime, createdAt, validFrom, validTo, invalidatedAt, deletedAt, supersededBy;
    public final double[] importance;
    public final BM25Index bm25;
    public final String[] entityNames, entityTypes;
    public final int[] entityDf;
    public final int[][] docEntities;
    public final float[][] docEntityWeights;
    public final Map<String, Integer> entityIndex;
    public final float[][] docVectors;
    public final int vectorDim;
    public final int vectorCount;
    public final Edge[] edges;
    public final Map<Long, Integer> idToDoc;
    public final int sessionCount;

    private GraphIndex(Builder b) {
        this.n = b.rows.size();
        this.passageId = new long[n];
        this.externalId = new String[n]; this.content = new String[n]; this.sessionId = new String[n];
        this.role = new String[n]; this.sourceRef = new String[n]; this.slotKey = new String[n]; this.tags = new String[n];
        this.turnIdx = new int[n]; this.length = new int[n]; this.hasAnswer = new boolean[n];
        this.eventTime = new long[n]; this.createdAt = new long[n]; this.validFrom = new long[n];
        this.validTo = new long[n]; this.invalidatedAt = new long[n]; this.deletedAt = new long[n]; this.supersededBy = new long[n];
        this.importance = new double[n];
        this.idToDoc = new HashMap<>(Math.max(16, n * 2));
        java.util.HashSet<String> sessions = new java.util.HashSet<>();
        for (int i = 0; i < n; i++) {
            Passage p = b.rows.get(i);
            passageId[i] = p.id; externalId[i] = nz(p.externalId); content[i] = nz(p.content); sessionId[i] = nz(p.sessionId);
            role[i] = nz(p.role); sourceRef[i] = nz(p.sourceRef); slotKey[i] = nz(p.slotKey); tags[i] = nz(p.tags);
            turnIdx[i] = p.turnIdx; length[i] = p.length; hasAnswer[i] = p.hasAnswer;
            eventTime[i] = p.eventTime; createdAt[i] = p.createdAt; validFrom[i] = p.validFrom;
            validTo[i] = p.validTo == null ? NULL_TIME : p.validTo;
            invalidatedAt[i] = p.invalidatedAt == null ? NULL_TIME : p.invalidatedAt;
            deletedAt[i] = p.deletedAt == null ? NULL_TIME : p.deletedAt;
            supersededBy[i] = p.supersededBy == null ? NULL_TIME : p.supersededBy;
            importance[i] = p.importance;
            idToDoc.put(p.id, i);
            sessions.add(sessionId[i]);
        }
        this.sessionCount = sessions.size();
        this.bm25 = b.bm25.build();

        // entities + mentions
        this.e = b.entNames.size();
        this.entityNames = b.entNames.toArray(new String[0]);
        this.entityTypes = b.entTypes.toArray(new String[0]);
        this.entityIndex = new LinkedHashMap<>();
        for (int i = 0; i < e; i++) entityIndex.put(entityNames[i], i);
        List<List<Integer>> tmpDocs = new ArrayList<>(e);
        List<List<Float>> tmpW = new ArrayList<>(e);
        for (int i = 0; i < e; i++) { tmpDocs.add(new ArrayList<>()); tmpW.add(new ArrayList<>()); }
        @SuppressWarnings("unchecked")
        List<Object[]>[] perDoc = new List[n];
        for (int d = 0; d < n; d++) perDoc[d] = new ArrayList<>();
        for (Object[] m : b.mentions) {
            int d = (Integer) m[0];
            String name = (String) m[1];
            double w = (Double) m[3];
            Integer ei = b.entIdx.get(name);
            if (ei == null) continue;
            perDoc[d].add(new Object[]{ei, (float) w});
            tmpDocs.get(ei).add(d);
            tmpW.get(ei).add((float) w);
        }
        this.docEntities = new int[n][];
        this.docEntityWeights = new float[n][];
        for (int d = 0; d < n; d++) {
            List<Object[]> l = perDoc[d];
            int[] ids = new int[l.size()];
            float[] ws = new float[l.size()];
            for (int i = 0; i < l.size(); i++) { ids[i] = (Integer) l.get(i)[0]; ws[i] = (Float) l.get(i)[1]; }
            docEntities[d] = ids; docEntityWeights[d] = ws;
        }
        this.entityDf = new int[e];
        for (int i = 0; i < e; i++) entityDf[i] = tmpDocs.get(i).size();

        // vectors
        this.docVectors = new float[n][];
        int vd = 0, vc = 0;
        for (int d = 0; d < n; d++) {
            float[] v = b.vectors.get(d);
            if (v != null && v.length > 0) {
                docVectors[d] = v;
                if (vd == 0) vd = v.length;
                vc++;
            }
        }
        this.vectorDim = vd;
        this.vectorCount = vc;
        this.edges = b.edges == null ? new Edge[0] : b.edges;
    }

    private static String nz(String s) { return s == null ? "" : s; }

    public int docOf(long passageId) {
        Integer i = idToDoc.get(passageId);
        return i == null ? -1 : i;
    }

    public int entityOf(String name) {
        Integer i = entityIndex.get(name);
        return i == null ? -1 : i;
    }

    public boolean hasVectors() { return vectorDim > 0 && vectorCount > 0; }

    public static GraphIndex empty(GraphConfig cfg) {
        Builder b = new Builder(cfg == null ? 1.2 : cfg.bm25K1, cfg == null ? 0.75 : cfg.bm25B);
        return b.build();
    }

    /** Builds a GraphIndex from already-assembled rows; used by store adapters and tests. */
    public static final class Builder {
        private final List<Passage> rows = new ArrayList<>();
        private final List<float[]> vectors = new ArrayList<>();
        private final BM25Index.Builder bm25;
        private final LinkedHashMap<String, Integer> entIdx = new LinkedHashMap<>();
        private final List<String> entNames = new ArrayList<>();
        private final List<String> entTypes = new ArrayList<>();
        private final List<Object[]> mentions = new ArrayList<>(); // {doc, name, type, weight}
        private Edge[] edges;

        public Builder(double k1, double b) {
            this.bm25 = new BM25Index.Builder(0, k1, b);
        }

        public Builder(double k1, double b, int expectedDocs) {
            this.bm25 = new BM25Index.Builder(0, k1, b);
        }

        public int docCount() { return rows.size(); }

        /** Adds a passage row; its index in the builder is the local doc index. */
        public int addPassage(Passage p, float[] vec) {
            rows.add(p);
            vectors.add(vec);
            return rows.size() - 1;
        }

        public void setVector(int doc, float[] vec) {
            while (vectors.size() <= doc) vectors.add(null);
            vectors.set(doc, vec);
        }

        public void addPosting(int doc, String term, int tf) { bm25.add(term, doc, tf); }

        /** Adds a mention; entity local ids are assigned in first-seen order from the store snapshot. */
        public void addMention(int doc, String name, String type, double weight) {
            Integer ei = entIdx.get(name);
            if (ei == null) {
                ei = entNames.size();
                entIdx.put(name, ei);
                entNames.add(name);
                entTypes.add(type == null ? "term" : type);
            }
            mentions.add(new Object[]{doc, name, type, weight});
        }

        public void setEdges(Edge[] edges) { this.edges = edges; }

        public GraphIndex build() {
            // doc lengths: prefer stored token length; fall back to recomputing from content if unset
            for (int d = 0; d < rows.size(); d++) {
                Passage p = rows.get(d);
                int len = p.length;
                if (len <= 0 && p.content != null && !p.content.isEmpty()) len = GraphText.terms(p.content).size();
                bm25.setDocLen(d, len);
            }
            return new GraphIndex(this);
        }
    }
}
