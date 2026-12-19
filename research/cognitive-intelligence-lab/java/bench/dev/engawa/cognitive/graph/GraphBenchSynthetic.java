package dev.engawa.cognitive.graph;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import dev.engawa.cognitive.graph.GraphBenchSupport.Bucket;
import dev.engawa.cognitive.graph.GraphBenchSupport.Outcome;

import static dev.engawa.cognitive.graph.GraphBenchSupport.rate;
import static dev.engawa.cognitive.graph.GraphBenchSupport.round;

/** Synthetic-suite evaluation and bi-temporal validation for the graph memory benchmark. */
public final class GraphBenchSynthetic {
    private GraphBenchSynthetic() {}

    static final String[] VARIANTS = {GraphMemory.V_BM25, GraphMemory.V_DENSE, GraphMemory.V_PPR, GraphMemory.V_BM25_DENSE,
            GraphMemory.V_BM25_DENSE_PPR, GraphMemory.V_BM25_DENSE_PPR_EQ, GraphMemory.V_RECENCY, GraphMemory.V_K10, GraphMemory.V_K30, GraphMemory.V_K100};
    static final String PRIMARY = GraphMemory.V_BM25_DENSE_PPR;

    public static final class SyntheticRun {
        public Map<String, Object> json;
        public RelevancePredictor predictor;
    }

    static final class SynRec {
        String id, split, type, splitKey;
        boolean answerable, fixedAbstain;
        String fixedReason;
        FeatureVector fv;
        double traceBm25, traceDense, tracePpr, traceFeat;
    }

    private static final class Lat {
        final List<Double> query = new ArrayList<>(), load = new ArrayList<>(), build = new ArrayList<>(), dbBytes = new ArrayList<>();
        final List<Double> bm25 = new ArrayList<>(), dense = new ArrayList<>(), ppr = new ArrayList<>(), feat = new ArrayList<>(), total = new ArrayList<>();
    }

    static Outcome computeOutcome(RankedList rl, GraphIndex idx, SyntheticSuite.SynItem it, int[] docByIdx) {
        Outcome o = new Outcome();
        o.answerable = it.answerable;
        Set<String> goldSessions = new LinkedHashSet<>();
        Set<Integer> ansDocs = new LinkedHashSet<>();
        for (int ai : it.answerIdxs) {
            if (ai < 0) continue;
            int d = docByIdx[ai];
            if (d >= 0) { goldSessions.add(idx.sessionId[d]); ansDocs.add(d); }
        }
        Set<Integer> evDocs = new LinkedHashSet<>();
        for (int ei : it.evidenceIdxs) if (ei >= 0 && docByIdx[ei] >= 0) evDocs.add(docByIdx[ei]);
        o.hasGold = !goldSessions.isEmpty();
        o.evidenceCount = evDocs.size();
        o.isMultiSession = it.type.equals("multi_session");
        o.isKu = it.type.equals("knowledge_update") && o.hasGold;
        String latestGold = o.isKu && !goldSessions.isEmpty() ? goldSessions.iterator().next() : null;
        int staleDoc = it.staleIdx >= 0 ? docByIdx[it.staleIdx] : -1;
        Set<String> hit = new LinkedHashSet<>();
        boolean staleRetrieved = false;
        int k = Math.min(10, rl.size);
        for (int r = 0; r < k; r++) {
            int d = rl.docs[r];
            if (evDocs.contains(d)) o.evidenceHits++;
            if (ansDocs.contains(d)) o.evidence10 = true;
            String sid = idx.sessionId[d];
            if (goldSessions.contains(sid)) {
                hit.add(sid);
                int rank = r + 1;
                if (rank <= 1) o.s1 = true;
                if (rank <= 3) o.s3 = true;
                if (rank <= 5) o.s5 = true;
                if (rank <= 10) o.s10 = true;
            }
            if (o.isKu && d == staleDoc) staleRetrieved = true;
        }
        o.all10 = o.s10 && hit.containsAll(goldSessions);
        if (o.isKu) {
            o.kuLatest10 = o.s10 && latestGold != null && hit.contains(latestGold);
            o.kuStaleOnly = o.s10 && !o.kuLatest10;
            o.kuStaleRetrieved = staleRetrieved;
        }
        return o;
    }

    private static Map<String, Object> sizeStats(List<Double> bytes) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (bytes.isEmpty()) return m;
        List<Double> s = new ArrayList<>(bytes);
        java.util.Collections.sort(s);
        double sum = 0;
        for (double v : s) sum += v;
        int n = s.size();
        m.put("mean_bytes", round(sum / n, 1));
        m.put("median_bytes", round(s.get(n / 2), 1));
        m.put("p95_bytes", round(s.get((int) Math.min(n - 1, Math.ceil(n * 0.95) - 1)), 1));
        m.put("max_bytes", round(s.get(n - 1), 1));
        return m;
    }

    /**
     * Runs the synthetic suite with the given embedding source (null = hashed char/word embeddings) in SQLite-backed
     * GraphMemory instances (one fresh temp SQLite DB per item in {@code workDir}).
     */
    public static SyntheticRun runSyntheticSuite(List<SyntheticSuite.SynItem> suite, EmbeddingTable.Source extSource,
                                                 String sourceLabel, Path workDir, boolean runTemporalChecks) throws Exception {
        GraphConfig cfg = new GraphConfig();
        cfg.fastSqlite = true;
        cfg.hashDim = 128;
        cfg.maxIndexChars = 0;
        cfg.maxContentChars = 0;
        cfg.cooccurrenceEdges = true;
        cfg.autoSupersedeBySlot = false;
        cfg.quantizeEmbeddings = false;
        EmbeddingTable.Provider provider = extSource != null
                ? EmbeddingTable.externalProvider(extSource, cfg.hashDim, sourceLabel)
                : EmbeddingTable.hashedProvider(cfg.hashDim);
        provider.resetFallbackCount();

        String[] splits = {"dev", "test", "holdout"};
        Map<String, Map<String, GraphBenchSupport.Bucket>> buckets = new LinkedHashMap<>();
        for (String sp : splits) {
            Map<String, GraphBenchSupport.Bucket> m = new LinkedHashMap<>();
            for (String v : VARIANTS) m.put(v, new GraphBenchSupport.Bucket());
            buckets.put(sp, m);
        }
        Map<String, GraphBenchSupport.Bucket> testByType = new LinkedHashMap<>();
        Map<String, Lat> lats = new LinkedHashMap<>();
        for (String sp : splits) lats.put(sp, new Lat());
        List<SynRec> recs = new ArrayList<>();
        Path dbPath = workDir.resolve("syn_work.db");
        long totalPassages = 0, totalQueries = 0, entitySum = 0;
        int kuTotal = 0, kuOldExcludedLatest = 0, kuLatestTop1New = 0, kuAsOfTop1Old = 0, kuAsKnownTop1New = 0;
        long allStart = System.nanoTime();

        for (SyntheticSuite.SynItem it : suite) {
            GraphBenchSupport.deleteDb(dbPath);
            Lat lat = lats.get(it.split);
            long b0 = System.nanoTime();
            long buildNs, loadNs, evalNs;
            long dbBytes = 0;
            double tBm25 = 0, tDense = 0, tPpr = 0, tFeat = 0;
            GraphBenchSupport.Outcome[] outcomes = new GraphBenchSupport.Outcome[VARIANTS.length];
            FeatureVector features;
            String fixedReason;
            try (SqliteGraphStore st = new SqliteGraphStore(dbPath, cfg, provider)) {
                GraphMemory gm = new GraphMemory(st, cfg);
                long[] ids = new long[it.passages.size()];
                st.beginBatch();
                for (int i = 0; i < it.passages.size(); i++) {
                    SyntheticSuite.SynPassage sp = it.passages.get(i);
                    Passage p = new Passage().externalId(sp.externalId).content(sp.content).session(sp.sessionId).turn(sp.turnIdx)
                            .role(sp.role).at(sp.eventTime, sp.createdAt).validFrom(sp.eventTime).hasAnswer(sp.hasAnswer)
                            .source(sp.externalId);
                    if (sp.supersedesIdx >= 0) ids[i] = gm.rememberUpdate(p, ids[sp.supersedesIdx]);
                    else ids[i] = gm.remember(p);
                }
                st.endBatch();
                buildNs = System.nanoTime() - b0;
                dbBytes = st.sizeBytes();

                TimeQuery tq = TimeQuery.latest(it.now);
                long l0 = System.nanoTime();
                GraphIndex idx = gm.index(tq);
                loadNs = System.nanoTime() - l0;
                GraphMemory.Options opt = new GraphMemory.Options();
                opt.now = it.now; opt.queryId = it.queryId; opt.allVariants = true; opt.limit = 10;
                long e0 = System.nanoTime();
                GraphMemory.Result res = gm.evaluate(idx, it.query, opt, it.now);
                evalNs = System.nanoTime() - e0;
                features = res.trace.features;
                fixedReason = res.fixedGateReason;
                tBm25 = res.trace.tBm25Ms; tDense = res.trace.tDenseMs; tPpr = res.trace.tPprMs; tFeat = res.trace.tFeaturesMs;

                int[] docByIdx = new int[it.passages.size()];
                for (int i = 0; i < docByIdx.length; i++) docByIdx[i] = idx.docOf(ids[i]);
                for (int vi = 0; vi < VARIANTS.length; vi++) {
                    RankedList rl = res.trace.variants.get(VARIANTS[vi]);
                    outcomes[vi] = computeOutcome(rl, idx, it, docByIdx);
                }
                // bi-temporal validation on knowledge-update items (as-of / as-known-at / latest)
                if (runTemporalChecks && it.type.equals("knowledge_update") && it.updateOldIdx >= 0) {
                    kuTotal++;
                    if (idx.docOf(ids[it.updateOldIdx]) < 0) kuOldExcludedLatest++;
                    if (res.trace.fused.size > 0 && idx.passageId[res.trace.fused.docs[0]] == ids[it.updateNewIdx]) kuLatestTop1New++;
                    long oldTime = it.passages.get(it.updateOldIdx).eventTime;
                    long newTime = it.passages.get(it.updateNewIdx).eventTime;
                    GraphMemory.Options o2 = new GraphMemory.Options();
                    o2.now = it.now; o2.queryId = it.queryId; o2.allVariants = false; o2.limit = 10;
                    GraphIndex idxOld = gm.index(TimeQuery.asOfEventTime(oldTime + 1000));
                    GraphMemory.Result rOld = gm.evaluate(idxOld, it.query, o2, it.now);
                    if (rOld.trace.fused.size > 0 && idxOld.passageId[rOld.trace.fused.docs[0]] == ids[it.updateOldIdx]) kuAsOfTop1Old++;
                    GraphIndex idxKnown = gm.index(TimeQuery.asKnownAt(newTime + 1000));
                    GraphMemory.Result rKnown = gm.evaluate(idxKnown, it.query, o2, it.now);
                    if (rKnown.trace.fused.size > 0 && idxKnown.passageId[rKnown.trace.fused.docs[0]] == ids[it.updateNewIdx]) kuAsKnownTop1New++;
                }
                entitySum += idx.e;
            }
            totalPassages += it.passages.size();
            totalQueries++;
            for (int vi = 0; vi < VARIANTS.length; vi++) {
                buckets.get(it.split).get(VARIANTS[vi]).add(outcomes[vi]);
                if (vi == 4 && it.split.equals("test")) testByType.computeIfAbsent(it.type, k -> new GraphBenchSupport.Bucket()).add(outcomes[vi]);
            }
            SynRec rec = new SynRec();
            rec.id = it.id; rec.split = it.split; rec.type = it.type; rec.answerable = it.answerable;
            rec.fv = features; rec.fixedAbstain = fixedReason != null; rec.fixedReason = fixedReason;
            recs.add(rec);
            lat.build.add(buildNs / 1e6);
            lat.dbBytes.add((double) dbBytes);
            lat.load.add(loadNs / 1e6);
            lat.query.add(evalNs / 1e6);
            lat.total.add((loadNs + evalNs) / 1e6);
            rec.traceBm25 = tBm25; rec.traceDense = tDense;
            rec.tracePpr = tPpr; rec.traceFeat = tFeat;
            rec.splitKey = it.split;
        }
        long wallNs = System.nanoTime() - allStart;
        // accumulate phase latencies from records (keeps the indexing loop simple)
        for (SynRec r : recs) {
            Lat l = lats.get(r.splitKey);
            l.bm25.add(r.traceBm25); l.dense.add(r.traceDense); l.ppr.add(r.tracePpr); l.feat.add(r.traceFeat);
        }

        // ---- train the relevance predictor on dev only (labels: answerable)
        List<FeatureVector> devX = new ArrayList<>();
        List<Boolean> devYList = new ArrayList<>();
        for (SynRec r : recs) if (r.split.equals("dev")) { devX.add(r.fv); devYList.add(r.answerable); }
        boolean[] devY = new boolean[devYList.size()];
        for (int i = 0; i < devY.length; i++) devY[i] = devYList.get(i);
        RelevancePredictor.TrainResult tr = RelevancePredictor.train(devX, devY, 0.1, 0.5, 800);
        RelevancePredictor model = tr.model;
        List<Double> devVals = new ArrayList<>();
        for (SynRec r : recs) if (r.split.equals("dev")) devVals.add(r.fv.get("focus_cov_w_top10"));
        double simpleThr = GraphBenchSupport.tuneSingleThreshold(devVals, devYList);

        Map<String, Object> gates = new LinkedHashMap<>();
        for (String sp : splits) {
            List<Boolean> labels = new ArrayList<>(), abFixed = new ArrayList<>(), abLearned = new ArrayList<>(), abSimple = new ArrayList<>();
            for (SynRec r : recs) {
                if (!r.split.equals(sp)) continue;
                labels.add(r.answerable);
                abFixed.add(r.fixedAbstain);
                abLearned.add(model.abstain(r.fv));
                abSimple.add(r.fv.get("focus_cov_w_top10") < simpleThr);
            }
            Map<String, Object> g = new LinkedHashMap<>();
            g.put("fixed_gate_stage3_mirror", GraphBenchSupport.evalGate(labels, abFixed).toJson());
            g.put("learned_logistic_dev_trained", GraphBenchSupport.evalGate(labels, abLearned).toJson());
            g.put("simple_threshold_focus_cov_top10_dev_tuned", GraphBenchSupport.evalGate(labels, abSimple).toJson());
            gates.put(sp, g);
        }
        Map<String, Object> simpleGate = new LinkedHashMap<>();
        simpleGate.put("rule", "abstain if focus_cov_w_top10 < threshold");
        simpleGate.put("tuned_on", "dev");
        simpleGate.put("threshold", simpleThr);

        // ---- assemble JSON
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataset", "engawa_graph_synthetic_v1");
        Map<String, Object> splitSizes = new LinkedHashMap<>();
        Map<String, Object> typeCounts = new LinkedHashMap<>();
        for (String sp : splits) {
            int c = 0;
            Map<String, Integer> tc = new LinkedHashMap<>();
            for (SyntheticSuite.SynItem it : suite) if (it.split.equals(sp)) { c++; tc.merge(it.type, 1, Integer::sum); }
            splitSizes.put(sp, c);
            typeCounts.put(sp, tc);
        }
        out.put("split_sizes", splitSizes);
        out.put("type_counts", typeCounts);
        out.put("dev_holdout_vocab_overlap_tokens", SyntheticSuite.vocabOverlapCount());
        Map<String, Object> emb = new LinkedHashMap<>();
        emb.put("source", provider.name());
        emb.put("kind", extSource != null ? "external_pretrained_tsv" : "hash_char_word_local_baseline");
        emb.put("dim", provider.dim());
        out.put("embedding", emb);

        Map<String, Object> eval = new LinkedHashMap<>();
        for (String sp : splits) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (String v : VARIANTS) m.put(v, buckets.get(sp).get(v).toJson());
            eval.put(sp, m);
        }
        out.put("metrics_by_split_and_variant", eval);
        Map<String, Object> byType = new LinkedHashMap<>();
        for (Map.Entry<String, GraphBenchSupport.Bucket> e : testByType.entrySet()) byType.put(e.getKey(), e.getValue().toJson());
        out.put("test_by_type_primary_bm25_dense_ppr", byType);
        out.put("primary_variant", PRIMARY);
        out.put("variant_order", Arrays.asList(VARIANTS));

        Map<String, Object> pred = new LinkedHashMap<>();
        pred.put("train_split", "dev");
        pred.put("model", model.toJsonMap());
        pred.put("train_metrics", GraphBenchSupport.evalGate(devYList, toList(model, recs, "dev")).toJson());
        pred.put("simple_threshold_gate", simpleGate);
        pred.put("gate_comparison", gates);
        pred.put("in_sample_note", "dev gate metrics are in-sample (predictor trained and threshold calibrated on dev); test and holdout are held-out");
        out.put("relevance_and_abstention", pred);

        Map<String, Object> latJson = new LinkedHashMap<>();
        Map<String, Object> sizeJson = new LinkedHashMap<>();
        for (String sp : splits) {
            Lat l = lats.get(sp);
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("query_ms", GraphBenchSupport.latencyJson(l.query));
            m.put("query_plus_load_ms", GraphBenchSupport.latencyJson(l.total));
            m.put("index_load_ms", GraphBenchSupport.latencyJson(l.load));
            m.put("index_build_ms", GraphBenchSupport.latencyJson(l.build));
            m.put("phases_ms", Map.of("bm25", GraphBenchSupport.latencyJson(l.bm25), "dense", GraphBenchSupport.latencyJson(l.dense),
                    "ppr", GraphBenchSupport.latencyJson(l.ppr), "features", GraphBenchSupport.latencyJson(l.feat)));
            latJson.put(sp, m);
            sizeJson.put(sp, sizeStats(l.dbBytes));
        }
        out.put("latency", latJson);
        out.put("sqlite_db_bytes_per_item", sizeJson);

        Map<String, Object> ku = new LinkedHashMap<>();
        ku.put("ku_answerable_items", kuTotal);
        ku.put("superseded_old_excluded_from_latest_index", kuOldExcludedLatest);
        ku.put("latest_top1_is_new_value", kuLatestTop1New);
        ku.put("asof_event_time_top1_is_old_value", kuAsOfTop1Old);
        ku.put("as_known_at_new_time_top1_is_new_value", kuAsKnownTop1New);
        out.put("temporal_update_checks", ku);

        Map<String, Object> res = new LinkedHashMap<>();
        res.put("items", suite.size());
        res.put("passages_indexed", totalPassages);
        res.put("queries", totalQueries);
        res.put("mean_entities_per_item", totalQueries > 0 ? round((double) entitySum / totalQueries, 1) : 0);
        res.put("wall_seconds_total", round(wallNs / 1e9, 2));
        res.put("embedding_fallbacks", provider.fallbackCount());
        res.put("embedding_coverage", round(1.0 - (double) provider.fallbackCount() / Math.max(1, totalPassages + totalQueries), 4));
        res.put("heap_used_mb_end", round(GraphBenchSupport.heapUsed() / 1e6, 1));
        res.put("rss_mb_end", round(GraphBenchSupport.rssKb() / 1024.0, 1));
        out.put("resources", res);
        out.put("notes", Arrays.asList(
                "synthetic controlled suite: entity/attribute/value vocabularies are finite and templates are regular; numbers are not evidence of open-domain performance",
                "test split shares dev vocabulary/distribution; holdout split uses unseen vocab + different relation/query wording",
                "embedding fallback uses local hash embeddings whenever the external TSV lacks an id"));

        SyntheticRun run = new SyntheticRun();
        run.json = out;
        run.predictor = model;
        return run;
    }

    private static double evalMsOf(GraphMemory.Result res) { return res.trace.tTotalMs; }

    private static List<Boolean> toList(RelevancePredictor model, List<SynRec> recs, String split) {
        List<Boolean> out = new ArrayList<>();
        for (SynRec r : recs) if (r.split.equals(split)) out.add(model.abstain(r.fv));
        return out;
    }

    // ------------------------------------------------------------------ temporal validation suite (deterministic checks)

    public static Map<String, Object> runTemporalValidation(Path workDir) throws Exception {
        Path db = workDir.resolve("temporal_validation.db");
        GraphBenchSupport.deleteDb(db);
        GraphConfig cfg = new GraphConfig();
        cfg.fastSqlite = true; cfg.hashDim = 64; cfg.cooccurrenceEdges = false;
        EmbeddingTable.Provider prov = EmbeddingTable.hashedProvider(64);
        long t1 = 1_700_000_000_000L, day = 86_400_000L;
        long t2 = t1 + 10 * day, t3 = t1 + 20 * day, t4 = t1 + 30 * day;
        List<Map<String, Object>> checks = new ArrayList<>();
        int passed = 0, failed = 0;
        try (SqliteGraphStore st = new SqliteGraphStore(db, cfg, prov)) {
            GraphMemory gm = new GraphMemory(st, cfg);
            st.beginBatch();
            long pOld = gm.remember(new Passage().content("The archive code phrase is amber lantern.").session("s1").turn(0)
                    .at(t1, t1).validFrom(t1).slot("archive:code"));
            long pMid = gm.rememberUpdate(new Passage().content("Update: the archive code phrase is bronze compass.").session("s2").turn(0)
                    .at(t2, t2).validFrom(t2).slot("archive:code"), pOld);
            long pNew = gm.rememberUpdate(new Passage().content("Update: the archive code phrase is copper kettle.").session("s3").turn(0)
                    .at(t3, t3).validFrom(t3).slot("archive:code"), pMid);
            st.endBatch();
            // checks: rows / columns
            Passage oldP = st.getPassage(pOld), midP = st.getPassage(pMid), newP = st.getPassage(pNew);
            passed += chk(checks, "row_count_three_no_hard_delete", st.countAllPassages() == 3);
            passed += chk(checks, "old_row_kept_with_content", oldP != null && oldP.content.contains("amber lantern") && oldP.deletedAt == null);
            passed += chk(checks, "old_superseded_columns", eq(oldP.validTo, t2) && eq(oldP.invalidatedAt, t2) && eq(oldP.expiredAt, t2) && eq(oldP.supersededBy, pMid));
            passed += chk(checks, "mid_superseded_columns", eq(midP.validTo, t3) && eq(midP.invalidatedAt, t3) && eq(midP.expiredAt, t3) && eq(midP.supersededBy, pNew));
            passed += chk(checks, "new_row_open_and_not_deleted", newP.validTo == null && newP.invalidatedAt == null && newP.deletedAt == null);
            // latest
            passed += chk(checks, "latest_returns_only_new", idsEquals(st.queryPassages(TimeQuery.latest(t4)), pNew));
            // event-time as-of (current knowledge)
            passed += chk(checks, "asof_event_time_t1_returns_old", idsEquals(st.queryPassages(TimeQuery.asOfEventTime(t1 + 5 * day)), pOld));
            passed += chk(checks, "asof_event_time_t2_returns_mid", idsEquals(st.queryPassages(TimeQuery.asOfEventTime(t2 + 5 * day)), pMid));
            passed += chk(checks, "asof_event_time_t3_returns_new", idsEquals(st.queryPassages(TimeQuery.asOfEventTime(t3 + 5 * day)), pNew));
            // ingestion-time as-known-at
            passed += chk(checks, "asknown_t1_returns_old", idsEquals(st.queryPassages(TimeQuery.asKnownAt(t1 + 5 * day)), pOld));
            passed += chk(checks, "asknown_t2_returns_mid", idsEquals(st.queryPassages(TimeQuery.asKnownAt(t2 + 5 * day)), pMid));
            passed += chk(checks, "asknown_t3_hides_later_corrections", idsEquals(st.queryPassages(TimeQuery.asKnownAt(t3 + 5 * day)), pNew));
            // history
            passed += chk(checks, "history_returns_all_three", st.queryPassages(TimeQuery.history()).size() == 3);
            passed += chk(checks, "history_at_known_t2_returns_two", st.queryPassages(TimeQuery.history().knownAt(t2 + 5 * day)).size() == 2);
            // combined bitemporal points (true point-in-time: event time x recording time)
            // at knowledge time t2+5d the system already knows mid superseded old, so old is NOT believed valid at t1
            passed += chk(checks, "bitemporal_asof_t1_k_before_t2_old", idsEquals(st.queryPassages(TimeQuery.asOf(t1 + 5 * day, t2 - 5 * day)), pOld));
            passed += chk(checks, "bitemporal_asof_t1_k_t2_plus_empty_retracted", st.queryPassages(TimeQuery.asOf(t1 + 5 * day, t2 + 5 * day)).isEmpty());
            passed += chk(checks, "bitemporal_asof_t1_k_t3_plus_empty", st.queryPassages(TimeQuery.asOf(t1 + 5 * day, t3 + 5 * day)).isEmpty());
            passed += chk(checks, "bitemporal_asof_t2_k_t1_plus_empty_not_yet_known", st.queryPassages(TimeQuery.asOf(t2 + 5 * day, t1 + 5 * day)).isEmpty());
            passed += chk(checks, "bitemporal_asof_t2_k_t2_plus_mid", idsEquals(st.queryPassages(TimeQuery.asOf(t2 + 5 * day, t2 + 5 * day)), pMid));
            passed += chk(checks, "bitemporal_asof_t2_k_t3_plus_empty_superseded", st.queryPassages(TimeQuery.asOf(t2 + 5 * day, t3 + 5 * day)).isEmpty());
            passed += chk(checks, "bitemporal_asof_t3_k_t2_plus_empty_not_yet_known", st.queryPassages(TimeQuery.asOf(t3 + 5 * day, t2 + 5 * day)).isEmpty());
            passed += chk(checks, "bitemporal_asof_t3_k_t3_plus_new", idsEquals(st.queryPassages(TimeQuery.asOf(t3 + 5 * day, t3 + 5 * day)), pNew));

            // retrieval on temporal snapshots
            GraphIndex idxLatest = st.loadIndex(TimeQuery.latest(t4));
            GraphIndex idxAsOf = st.loadIndex(TimeQuery.asOfEventTime(t1 + 5 * day));
            GraphIndex idxKnown = st.loadIndex(TimeQuery.asKnownAt(t2 + 5 * day));
            GraphMemory.Options opt = new GraphMemory.Options();
            opt.now = t4; opt.allVariants = false; opt.limit = 10;
            GraphMemory.Result rLatest = gm.evaluate(idxLatest, "What is the archive code phrase?", opt, t4);
            GraphMemory.Result rAsOf = gm.evaluate(idxAsOf, "What is the archive code phrase?", opt, t4);
            GraphMemory.Result rKnown = gm.evaluate(idxKnown, "What is the archive code phrase?", opt, t4);
            passed += chk(checks, "retrieval_latest_excludes_superseded", idxLatest.n == 1 && rLatest.trace.fused.size > 0
                    && idxLatest.passageId[rLatest.trace.fused.docs[0]] == pNew);
            passed += chk(checks, "retrieval_asof_returns_old_value", idxAsOf.n == 1 && rAsOf.trace.fused.size > 0
                    && idxAsOf.passageId[rAsOf.trace.fused.docs[0]] == pOld);
            passed += chk(checks, "retrieval_asknown_returns_mid_value", idxKnown.n == 1 && rKnown.trace.fused.size > 0
                    && idxKnown.passageId[rKnown.trace.fused.docs[0]] == pMid);

            // edges
            long e1 = st.addEdge(new Edge("archive code", "is", "amber lantern").provenance(pOld, "s1").at(t1, t1));
            long e2 = st.addUpdateEdge(new Edge("archive code", "is", "bronze compass").provenance(pMid, "s2").at(t2, t2), e1);
            passed += chk(checks, "edge_latest_only_new", edgeIdsEquals(st.queryEdges(TimeQuery.latest(t4)), e2));
            passed += chk(checks, "edge_history_both", st.queryEdges(TimeQuery.history()).size() == 2);
            passed += chk(checks, "edge_asof_event_time_t1_returns_old", edgeIdsEquals(st.queryEdges(TimeQuery.asOfEventTime(t1 + 5 * day)), e1));
            Edge e1r = st.getEdge(e1);
            passed += chk(checks, "edge_supersede_keeps_old_row", e1r != null && eq(e1r.invalidatedAt, t2) && eq(e1r.supersededBy, e2) && e1r.deletedAt == null);

            // rollback update pNew -> restore pMid, tombstone pNew
            long tRb = t4;
            boolean rb = st.rollbackUpdate(pNew, tRb);
            passed += chk(checks, "rollback_restores_mid_as_latest", rb && idsEquals(st.queryPassages(TimeQuery.latest(tRb + 1)), pMid));
            Passage newAfter = st.getPassage(pNew);
            passed += chk(checks, "rollback_tombstones_new_without_delete", newAfter != null && eq(newAfter.deletedAt, tRb) && st.countAllPassages() == 3);
            passed += chk(checks, "rollback_history_excludes_tombstone", idsEquals(st.queryPassages(TimeQuery.history().knownAt(tRb + 1)), pOld) || st.queryPassages(TimeQuery.history()).size() == 2);
            // invalidate mid
            long tInv = tRb + 5 * day;
            boolean inv = st.invalidatePassage(pMid, tInv);
            passed += chk(checks, "invalidate_hides_from_latest", inv && st.queryPassages(TimeQuery.latest(tInv + 1)).isEmpty());
            passed += chk(checks, "invalidate_history_keeps_rows", st.queryPassages(TimeQuery.history()).size() == 2);
            passed += chk(checks, "invalidate_asknown_before_visible", idsEquals(st.queryPassages(TimeQuery.asKnownAt(tInv - 1)), pMid));
            passed += chk(checks, "invalidate_asknown_after_hidden", st.queryPassages(TimeQuery.asKnownAt(tInv + 1)).isEmpty());
            // delete tombstone on mid
            long tDel = tInv + 5 * day;
            boolean del = st.deletePassage(pMid, tDel);
            passed += chk(checks, "delete_excluded_from_history_normally", del && idsEquals(st.queryPassages(TimeQuery.history()), pOld));
            List<Passage> histDeleted = st.queryPassages(TimeQuery.history().includeDeleted(true));
            passed += chk(checks, "delete_history_intact_with_flag", histDeleted.size() == 3 && st.getPassage(pMid) != null
                    && eq(st.getPassage(pMid).deletedAt, tDel));
            passed += chk(checks, "delete_tombstone_idempotent_false", !st.deletePassage(pMid, tDel + 1));
            passed += chk(checks, "temporal_events_logged", st.temporalEvents().size() >= 7);
            passed += chk(checks, "total_rows_never_physically_deleted", st.countAllPassages() == 3);
        }
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("scenario", "update chain old(t1)->mid(t2)->new(t3) via addUpdate; edge supersede; rollbackUpdate; invalidatePassage; deletePassage tombstone");
        out.put("checks_total", checks.size());
        out.put("checks_passed", passed);
        out.put("checks_failed", checks.size() - passed);
        out.put("all_passed", passed == checks.size());
        out.put("checks", checks);
        return out;
    }

    private static int chk(List<Map<String, Object>> checks, String name, boolean ok) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("name", name); m.put("passed", ok);
        checks.add(m);
        return ok ? 1 : 0;
    }

    private static boolean eq(Long a, long b) { return a != null && a == b; }

    private static boolean idsEquals(List<Passage> ps, long... ids) {
        if (ps.size() != ids.length) return false;
        for (int i = 0; i < ids.length; i++) if (ps.get(i).id != ids[i]) return false;
        return true;
    }

    private static boolean edgeIdsEquals(List<Edge> es, long... ids) {
        if (es.size() != ids.length) return false;
        for (int i = 0; i < ids.length; i++) if (es.get(i).id != ids[i]) return false;
        return true;
    }
}
