package dev.engawa.cognitive.graph;

import dev.engawa.episodic.Json;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.TreeMap;

import dev.engawa.cognitive.graph.GraphBenchSupport.Outcome;

import static dev.engawa.cognitive.graph.GraphBenchSupport.rate;
import static dev.engawa.cognitive.graph.GraphBenchSupport.round;

/** Public LongMemEval S cleaned evaluation and SQLite resource/scaling benchmark. */
public final class GraphBenchLme {
    private GraphBenchLme() {}

    static final DateTimeFormatter LME_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd (EEE) HH:mm", Locale.ENGLISH);
    static final long FALLBACK_T0 = 1_672_531_200_000L;
    static final String[] VARIANTS = GraphBenchSynthetic.VARIANTS;
    static final String PRIMARY = GraphBenchSynthetic.PRIMARY;

    static long parseDate(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return LocalDateTime.parse(raw.strip(), LME_DATE).toInstant(ZoneOffset.UTC).toEpochMilli(); }
        catch (Exception e) { return fallback; }
    }

    static String extractJsonString(String line, String key) {
        String pat = "\"" + key + "\"";
        int k = line.indexOf(pat);
        if (k < 0) return null;
        int c = line.indexOf(':', k + pat.length());
        if (c < 0) return null;
        int i = c + 1;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
        if (i >= line.length() || line.charAt(i) != '"') return null;
        int e = line.indexOf('"', i + 1);
        if (e < 0) return null;
        return line.substring(i + 1, e);
    }

    static boolean extractJsonBool(String line, String key) {
        String pat = "\"" + key + "\"";
        int k = line.indexOf(pat);
        if (k < 0) return false;
        int c = line.indexOf(':', k + pat.length());
        if (c < 0) return false;
        int i = c + 1;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) i++;
        return line.startsWith("true", i);
    }

    static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    /** Deterministic stratified subset selection (proportional by question_type x abstention, hash-ordered). */
    static Set<String> selectLmeQids(Path data, int limit) throws Exception {
        TreeMap<String, List<String>> strata = new TreeMap<>();
        int total = 0;
        try (BufferedReader br = Files.newBufferedReader(data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                String qid = extractJsonString(line, "question_id");
                if (qid == null) continue;
                String qtype = extractJsonString(line, "question_type");
                if (qtype == null) qtype = "unknown";
                boolean abs = extractJsonBool(line, "abstention") || qid.endsWith("_abs");
                strata.computeIfAbsent(qtype + "|" + abs, k -> new ArrayList<>()).add(qid);
                total++;
            }
        }
        int target = Math.min(limit, total);
        Map<String, Integer> quota = new LinkedHashMap<>();
        List<Object[]> rem = new ArrayList<>();
        int assigned = 0;
        for (Map.Entry<String, List<String>> e : strata.entrySet()) {
            double exact = (double) target * e.getValue().size() / total;
            int q = (int) Math.floor(exact);
            quota.put(e.getKey(), q);
            assigned += q;
            rem.add(new Object[]{e.getKey(), exact - q});
        }
        rem.sort((a, b) -> {
            int c = Double.compare((Double) b[1], (Double) a[1]);
            return c != 0 ? c : ((String) a[0]).compareTo((String) b[0]);
        });
        int remaining = target - assigned;
        int idx = 0;
        while (remaining > 0) {
            Object[] r = rem.get(idx % rem.size());
            String key = (String) r[0];
            int q = quota.get(key);
            if (q < strata.get(key).size()) { quota.put(key, q + 1); remaining--; }
            idx++;
            if (idx > 1000000) break;
        }
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> e : strata.entrySet()) {
            List<String> qids = e.getValue();
            qids.sort((a, b) -> Long.compare(mix64(a.hashCode() * 0x9E3779B97F4A7C15L), mix64(b.hashCode() * 0x9E3779B97F4A7C15L)));
            int q = Math.min(quota.getOrDefault(e.getKey(), 0), qids.size());
            for (int i = 0; i < q; i++) out.add(qids.get(i));
        }
        return out;
    }

    static String chooseQueryId(EmbeddingTable.Source src, String qid) {
        String[] cands = {"lme:" + qid + ":question", "lme:" + qid + ":q", "lme:" + qid};
        if (src != null) for (String c : cands) if (src.has(c)) return c;
        return cands[0];
    }

    static boolean inLmeDev(String qid) {
        int h = Math.floorMod(qid.hashCode() * 0x9E3779B9, 100);
        return h < 50;
    }

    static Outcome lmeOutcome(RankedList rl, GraphIndex idx, Set<String> goldSessions, int ansTurns, boolean isAbs,
                              String qtype, String latestGold, boolean isKu) {
        Outcome o = new Outcome();
        o.answerable = !isAbs;
        o.hasGold = !goldSessions.isEmpty();
        o.evidenceCount = ansTurns;
        o.isMultiSession = "multi-session".equals(qtype);
        o.isKu = isKu && o.hasGold;
        Set<String> hit = new HashSet<>();
        boolean stale = false;
        int k = Math.min(10, rl.size);
        for (int r = 0; r < k; r++) {
            int d = rl.docs[r];
            String sid = idx.sessionId[d];
            int rank = r + 1;
            if (goldSessions.contains(sid)) {
                hit.add(sid);
                if (rank <= 1) o.s1 = true;
                if (rank <= 3) o.s3 = true;
                if (rank <= 5) o.s5 = true;
                if (rank <= 10) o.s10 = true;
            }
            if (idx.hasAnswer[d]) {
                o.evidence10 = true;
                o.evidenceHits++;
                if (o.isKu && goldSessions.contains(sid) && !sid.equals(latestGold)) stale = true;
            }
        }
        o.all10 = o.s10 && hit.containsAll(goldSessions);
        if (o.isKu) {
            o.kuLatest10 = o.s10 && latestGold != null && hit.contains(latestGold);
            o.kuStaleOnly = o.s10 && !o.kuLatest10;
            o.kuStaleRetrieved = stale;
        }
        return o;
    }

    static final class LmeRec {
        String qid, type;
        boolean isAbs, fixedAbstain, inDev;
        String fixedReason;
        FeatureVector fv;
    }

    static final class Lat {
        final List<Double> query = new ArrayList<>(), load = new ArrayList<>(), build = new ArrayList<>(), dbBytes = new ArrayList<>();
        final List<Double> bm25 = new ArrayList<>(), dense = new ArrayList<>(), ppr = new ArrayList<>(), feat = new ArrayList<>(), total = new ArrayList<>();
    }

    static Map<String, Object> sizeStats(List<Double> bytes) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (bytes.isEmpty()) return m;
        List<Double> s = new ArrayList<>(bytes);
        Collections.sort(s);
        double sum = 0;
        for (double v : s) sum += v;
        int n = s.size();
        m.put("mean_bytes", round(sum / n, 1));
        m.put("median_bytes", round(s.get(n / 2), 1));
        m.put("p95_bytes", round(s.get((int) Math.min(n - 1, Math.ceil(n * 0.95) - 1)), 1));
        m.put("max_bytes", round(s.get(n - 1), 1));
        m.put("sum_bytes", round(sum, 1));
        return m;
    }

    // ------------------------------------------------------------------ public LongMemEval S cleaned

    public static Map<String, Object> runLme(Path data, int limit, EmbeddingTable.Source lmeSource, String embLabel,
                                             RelevancePredictor syntheticPredictor, Path workDir) throws Exception {
        Set<String> selected = limit > 0 ? selectLmeQids(data, limit) : null;
        GraphConfig cfg = new GraphConfig();
        cfg.fastSqlite = true;
        cfg.maxIndexChars = 4000;
        cfg.maxContentChars = 6000;
        cfg.maxMentionsPerPassage = 32;
        cfg.cooccurrenceEdges = false;
        cfg.autoSupersedeBySlot = false;
        cfg.hashDim = 128;
        cfg.storeEmbeddings = true;
        cfg.quantizeEmbeddings = false;
        EmbeddingTable.Provider provider = lmeSource != null
                ? EmbeddingTable.externalProvider(lmeSource, cfg.hashDim, embLabel)
                : EmbeddingTable.hashedProvider(cfg.hashDim);
        provider.resetFallbackCount();

        Map<String, GraphBenchSupport.Bucket> buckets = new LinkedHashMap<>();
        for (String v : VARIANTS) buckets.put(v, new GraphBenchSupport.Bucket());
        Map<String, Map<String, GraphBenchSupport.Bucket>> byType = new LinkedHashMap<>();
        List<LmeRec> recs = new ArrayList<>();
        List<Map<String, Object>> perQuestion = new ArrayList<>();
        Lat lat = new Lat();
        Path dbPath = workDir.resolve("lme_work.db");
        int n = 0, totalPassages = 0, totalTurnsRaw = 0, totalSessions = 0;
        long startAll = System.nanoTime();
        long linesRead = 0;
        try (BufferedReader br = Files.newBufferedReader(data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                linesRead++;
                if (selected != null) {
                    String qidQuick = extractJsonString(line, "question_id");
                    if (qidQuick == null || !selected.contains(qidQuick)) continue;
                }
                Map<String, Object> row = Json.parseObject(line);
                String qid = Json.str(row, "question_id", "");
                String qtype = Json.str(row, "question_type", "unknown");
                String question = Json.str(row, "question", "");
                boolean isAbs = Json.bool(row, "abstention", qid.endsWith("_abs"));
                long now = parseDate(Json.str(row, "question_date", ""), FALLBACK_T0);
                Set<String> goldSessions = new LinkedHashSet<>();
                for (Object o : Json.list(row, "answer_session_ids")) goldSessions.add(String.valueOf(o));
                n++;

                GraphBenchSupport.deleteDb(dbPath);
                long b0 = System.nanoTime();
                long buildNs, loadNs, evalNs, dbBytes;
                GraphMemory.Result res;
                GraphIndex idxRef;
                int passages = 0, ansTurns = 0;
                try (SqliteGraphStore st = new SqliteGraphStore(dbPath, cfg, provider)) {
                    GraphMemory gm = new GraphMemory(st, cfg);
                    Map<String, Long> sessionDates = new HashMap<>();
                    st.beginBatch();
                    for (Object so : Json.list(row, "sessions")) {
                        Map<String, Object> sess = Json.map(so);
                        String sid = Json.str(sess, "session_id", "");
                        long sDate = parseDate(Json.str(sess, "date", ""), FALLBACK_T0);
                        sessionDates.put(sid, sDate);
                        totalSessions++;
                        List<Object> turns = Json.list(sess, "turns");
                        for (int ti = 0; ti < turns.size(); ti++) {
                            Map<String, Object> t = Json.map(turns.get(ti));
                            String role = Json.str(t, "role", "user");
                            String content = Json.str(t, "content", "").strip();
                            if (content.isEmpty()) continue;
                            boolean hasAns = Json.bool(t, "has_answer", false);
                            if (hasAns) ansTurns++;
                            long at = sDate + ti * 1000L;
                            Passage p = new Passage().externalId("lme:" + qid + ":" + sid + ":" + ti).content(content)
                                    .session(sid).turn(ti).role(role).at(at, at).source(sid + "|" + ti + "|" + role)
                                    .hasAnswer(hasAns);
                            st.addPassage(p);
                            passages++;
                            totalTurnsRaw++;
                        }
                    }
                    st.endBatch();
                    buildNs = System.nanoTime() - b0;
                    dbBytes = st.sizeBytes();
                    totalPassages += passages;
                    String latestGold = null;
                    if ("knowledge-update".equals(qtype) && !goldSessions.isEmpty()) {
                        long best = Long.MIN_VALUE;
                        for (String sid : goldSessions) {
                            long d = sessionDates.getOrDefault(sid, Long.MIN_VALUE);
                            if (d > best) { best = d; latestGold = sid; }
                        }
                    }
                    long l0 = System.nanoTime();
                    GraphIndex idx = st.loadIndex(TimeQuery.latest(now));
                    loadNs = System.nanoTime() - l0;
                    idxRef = idx;
                    String queryId = chooseQueryId(lmeSource, qid);
                    GraphMemory.Options opt = new GraphMemory.Options();
                    opt.now = now; opt.queryId = queryId; opt.allVariants = true; opt.limit = 10;
                    long e0 = System.nanoTime();
                    res = gm.evaluate(idx, question, opt, now);
                    evalNs = System.nanoTime() - e0;
                    boolean isKu = "knowledge-update".equals(qtype);
                    GraphBenchSupport.Outcome primary = null;
                    for (String v : VARIANTS) {
                        RankedList rl = res.trace.variants.get(v);
                        Outcome o = lmeOutcome(rl, idx, goldSessions, ansTurns, isAbs, qtype, latestGold, isKu);
                        buckets.get(v).add(o);
                        if (v.equals(PRIMARY)) {
                            primary = o;
                            byType.computeIfAbsent(qtype, k -> new LinkedHashMap<>())
                                    .computeIfAbsent(v, k -> new GraphBenchSupport.Bucket()).add(o);
                        }
                    }
                    // record
                    LmeRec rec = new LmeRec();
                    rec.qid = qid; rec.type = qtype; rec.isAbs = isAbs; rec.fv = res.trace.features;
                    rec.fixedAbstain = res.fixedGateReason != null; rec.fixedReason = res.fixedGateReason;
                    rec.inDev = inLmeDev(qid);
                    recs.add(rec);
                    Map<String, Object> pq = new LinkedHashMap<>();
                    pq.put("qid", qid); pq.put("type", qtype); pq.put("abstention", isAbs);
                    pq.put("passages", passages); pq.put("answer_turns", ansTurns);
                    pq.put("build_ms", round(buildNs / 1e6, 3)); pq.put("db_bytes", dbBytes);
                    pq.put("load_ms", round(loadNs / 1e6, 3)); pq.put("query_ms", round(evalNs / 1e6, 3));
                    pq.put("bm25_ms", round(res.trace.tBm25Ms, 3)); pq.put("dense_ms", round(res.trace.tDenseMs, 3));
                    pq.put("ppr_ms", round(res.trace.tPprMs, 3)); pq.put("features_ms", round(res.trace.tFeaturesMs, 3));
                    pq.put("ppr_seeds", res.trace.pprSeedCount); pq.put("ppr_iterations", res.trace.pprIterations);
                    pq.put("ppr_skip_reason", res.trace.pprSkipReason);
                    pq.put("session_hit@1", primary != null && primary.s1); pq.put("session_hit@5", primary != null && primary.s5);
                    pq.put("session_hit@10", primary != null && primary.s10); pq.put("all_sessions@10", primary != null && primary.all10);
                    pq.put("evidence_turn@10", primary != null && primary.evidence10);
                    pq.put("ku_latest@10", primary != null && primary.kuLatest10); pq.put("ku_stale_only", primary != null && primary.kuStaleOnly);
                    pq.put("fixed_abstained", res.fixedGateReason != null); pq.put("fixed_abstain_reason", res.fixedGateReason == null ? "" : res.fixedGateReason);
                    pq.put("features", res.trace.features.toJson());
                    perQuestion.add(pq);

                    lat.query.add(evalNs / 1e6);
                    lat.total.add((loadNs + evalNs) / 1e6);
                    lat.load.add(loadNs / 1e6);
                    lat.build.add(buildNs / 1e6);
                    lat.dbBytes.add((double) dbBytes);
                    lat.bm25.add(res.trace.tBm25Ms);
                    lat.dense.add(res.trace.tDenseMs);
                    lat.ppr.add(res.trace.tPprMs);
                    lat.feat.add(res.trace.tFeaturesMs);
                }
                if (n % 25 == 0) {
                    long sec = Math.round((System.nanoTime() - startAll) / 1e9);
                    System.out.println("  [lme] processed " + n + " questions (" + sec + "s, passages=" + totalPassages + ")");
                }
            }
        }
        long wallNs = System.nanoTime() - startAll;

        // ---- overall per-variant summaries
        Map<String, Object> variantsJson = new LinkedHashMap<>();
        for (String v : VARIANTS) variantsJson.put(v, buckets.get(v).toJson());
        Map<String, Object> byTypeJson = new LinkedHashMap<>();
        for (Map.Entry<String, Map<String, GraphBenchSupport.Bucket>> e : byType.entrySet()) {
            Map<String, Object> m = new LinkedHashMap<>();
            for (Map.Entry<String, GraphBenchSupport.Bucket> be : e.getValue().entrySet()) m.put(be.getKey(), be.getValue().toJson());
            byTypeJson.put(e.getKey(), m);
        }

        // ---- abstention comparison
        Map<String, Object> abstention = new LinkedHashMap<>();
        List<Boolean> allLabels = new ArrayList<>(), allFixed = new ArrayList<>(), allSynth = new ArrayList<>();
        for (LmeRec r : recs) {
            allLabels.add(!r.isAbs);
            allFixed.add(r.fixedAbstain);
            if (syntheticPredictor != null) allSynth.add(syntheticPredictor.abstain(r.fv));
        }
        abstention.put("stage3_mirror_fixed_gate_all", GraphBenchSupport.evalGate(allLabels, allFixed).toJson());
        if (syntheticPredictor != null) {
            Map<String, Object> cd = GraphBenchSupport.evalGate(allLabels, allSynth).toJson();
            cd.put("predictor_trained_on", "synthetic dev split only (never trained on LongMemEval)");
            abstention.put("cross_domain_synthetic_dev_predictor_all", cd);
        } else {
            abstention.put("cross_domain_synthetic_dev_predictor_all", "skipped: synthetic predictor unavailable");
        }
        // in-domain calibration (LME dev/test hash split)
        List<LmeRec> dev = new ArrayList<>(), tst = new ArrayList<>();
        for (LmeRec r : recs) (r.inDev ? dev : tst).add(r);
        int devAbs = 0, devAns = 0;
        for (LmeRec r : dev) { if (r.isAbs) devAbs++; else devAns++; }
        Map<String, Object> inDomain = new LinkedHashMap<>();
        inDomain.put("protocol_split", "qid hash: floorMod(qid.hashCode()*0x9E3779B9,100) < 50 = dev (same as Stage3LmeBenchmark protocol split)");
        inDomain.put("disclosure", "in-domain calibration on the previously viewed public LongMemEval S cleaned benchmark; the test half is held out within LME but LME itself is NOT an unseen benchmark");
        inDomain.put("dev_n", dev.size()); inDomain.put("dev_abstention_n", devAbs); inDomain.put("dev_answerable_n", devAns);
        inDomain.put("test_n", tst.size());
        if (devAbs > 0 && devAns > 0) {
            List<FeatureVector> dx = new ArrayList<>();
            boolean[] dy = new boolean[dev.size()];
            for (int i = 0; i < dev.size(); i++) { dx.add(dev.get(i).fv); dy[i] = !dev.get(i).isAbs; }
            RelevancePredictor.TrainResult tr = RelevancePredictor.train(dx, dy, 0.1, 0.5, 800);
            RelevancePredictor model = tr.model;
            List<Double> devVals = new ArrayList<>();
            for (LmeRec r : dev) devVals.add(r.fv.get("focus_cov_w_top10"));
            List<Boolean> devY = new ArrayList<>();
            for (LmeRec r : dev) devY.add(!r.isAbs);
            double simpleThr = GraphBenchSupport.tuneSingleThreshold(devVals, devY);

            List<Boolean> tLabels = new ArrayList<>(), tFixed = new ArrayList<>(), tLearned = new ArrayList<>(), tSimple = new ArrayList<>(), tLearnedDev = new ArrayList<>();
            for (LmeRec r : tst) {
                tLabels.add(!r.isAbs); tFixed.add(r.fixedAbstain); tLearned.add(model.abstain(r.fv));
                tSimple.add(r.fv.get("focus_cov_w_top10") < simpleThr);
            }
            for (LmeRec r : dev) {
                tLearnedDev.add(model.abstain(r.fv));
            }
            List<Boolean> dLabels = new ArrayList<>();
            for (LmeRec r : dev) dLabels.add(!r.isAbs);
            List<Boolean> allLearned = new ArrayList<>(), allSimple = new ArrayList<>();
            for (LmeRec r : recs) {
                allLearned.add(model.abstain(r.fv));
                allSimple.add(r.fv.get("focus_cov_w_top10") < simpleThr);
            }
            inDomain.put("fixed_gate_on_test_half", GraphBenchSupport.evalGate(tLabels, tFixed).toJson());
            inDomain.put("learned_logistic_on_test_half", GraphBenchSupport.evalGate(tLabels, tLearned).toJson());
            inDomain.put("learned_logistic_on_dev_half_in_sample", GraphBenchSupport.evalGate(dLabels, tLearnedDev).toJson());
            inDomain.put("simple_threshold_gate_on_test_half", GraphBenchSupport.evalGate(tLabels, tSimple).toJson());
            inDomain.put("learned_logistic_model_dev_calibrated_applied_to_all", GraphBenchSupport.evalGate(allLabels, allLearned).toJson());
            inDomain.put("simple_threshold_gate_applied_to_all", GraphBenchSupport.evalGate(allLabels, allSimple).toJson());
            inDomain.put("simple_threshold_rule", "abstain if focus_cov_w_top10 < threshold");
            inDomain.put("simple_threshold", simpleThr);
            inDomain.put("model", model.toJsonMap());
        } else {
            inDomain.put("skipped", "dev half lacks one class (abstention or answerable); run with more questions (e.g., full 500) for in-domain calibration");
        }
        abstention.put("in_domain_lme_calibration", inDomain);

        // ---- assemble
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("dataset", "xiaowu0162/longmemeval-cleaned");
        out.put("split", "s_cleaned");
        out.put("license", "MIT");
        out.put("provenance_note", "public LongMemEval S cleaned produced by scripts/prepare_longmemeval.py; previously viewed public benchmark, NOT an unseen holdout");
        out.put("data_path", data.toString());
        out.put("questions_evaluated", n);
        out.put("total_passages_indexed", totalPassages);
        out.put("total_sessions", totalSessions);
        out.put("protocol", limit > 0
                ? "deterministic stratified subset limit=" + limit + " (proportional by question_type x abstention, hash-ordered within stratum; selected qids=" + (selected == null ? 0 : selected.size()) + ")"
                : "all questions in file");
        out.put("subset_caveat", limit > 0
                ? "stratified subset; NOT directly comparable to the Stage3 full-500 reference numbers; compare within-subset variants/BM25/fixed-gate instead"
                : "full 500 questions: directly comparable to the Stage3 full-500 reference numbers");
        out.put("primary_variant", PRIMARY);
        out.put("variant_order", new ArrayList<>(List.of(VARIANTS)));
        out.put("summary_by_variant", variantsJson);
        out.put("summary_primary", buckets.get(PRIMARY).toJson());
        out.put("bm25_only_summary", buckets.get(GraphMemory.V_BM25).toJson());
        out.put("by_question_type_primary", byTypeJson);
        Map<String, Object> emb = new LinkedHashMap<>();
        emb.put("source", provider.name());
        emb.put("kind", lmeSource != null ? "external_pretrained_tsv_lazy" : "hash_char_word_local_baseline");
        emb.put("dim", provider.dim());
        emb.put("table_rows", lmeSource == null ? 0 : lmeSource.size());
        emb.put("fallbacks_hash", provider.fallbackCount());
        long totalEmbLookups = totalPassages + n;
        emb.put("lookups", totalEmbLookups);
        emb.put("coverage", round(1.0 - (double) provider.fallbackCount() / Math.max(1, totalEmbLookups), 4));
        emb.put("passage_id_format", "lme:<question_id>:<session_id>:<turn_index>");
        emb.put("query_id_format", "lme:<question_id>:question (fallback lme:<question_id>:q)");
        out.put("embedding", emb);
        out.put("abstention", abstention);

        Map<String, Object> latJson = new LinkedHashMap<>();
        latJson.put("query_ms", GraphBenchSupport.latencyJson(lat.query));
        latJson.put("query_plus_load_ms", GraphBenchSupport.latencyJson(lat.total));
        latJson.put("index_load_ms", GraphBenchSupport.latencyJson(lat.load));
        latJson.put("index_build_ms", GraphBenchSupport.latencyJson(lat.build));
        latJson.put("phase_ms", Map.of("bm25", GraphBenchSupport.latencyJson(lat.bm25), "dense", GraphBenchSupport.latencyJson(lat.dense),
                "ppr", GraphBenchSupport.latencyJson(lat.ppr), "features", GraphBenchSupport.latencyJson(lat.feat)));
        out.put("latency", latJson);
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("wall_seconds_total", round(wallNs / 1e9, 2));
        res.put("mean_index_build_ms_per_question", round(rate(sum(lat.build), lat.build.size()), 3));
        res.put("mean_index_build_ms_per_passage", round(rate(sum(lat.build), totalPassages), 4));
        res.put("sqlite_db_bytes_per_question", sizeStats(lat.dbBytes));
        res.put("heap_used_mb_end", round(GraphBenchSupport.heapUsed() / 1e6, 1));
        res.put("rss_mb_end", round(GraphBenchSupport.rssKb() / 1024.0, 1));
        res.put("config", cfg.toJson());
        out.put("resources", res);
        out.put("stage3_baseline_reference", stage3Reference(n));
        out.put("per_question", perQuestion);
        return out;
    }

    private static double sum(List<Double> l) {
        double s = 0;
        for (double v : l) s += v;
        return s;
    }

    static Map<String, Object> stage3Reference(int n) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("source", "results/stage3/stage3_lme_s_cleaned_all.json");
        m.put("questions", 500);
        m.put("session_hit@10", 0.844);
        m.put("all_answer_sessions_hit@10", 0.75);
        m.put("evidence_turn_hit@10", 0.78);
        m.put("knowledge_update_latest_session_hit@10", 0.9744);
        m.put("knowledge_update_stale_only_rate", 0.0128);
        m.put("abstention_rate_on_abstention_questions", 0.30);
        m.put("over_abstention_rate_on_answerable", 0.1298);
        m.put("latency_p95_ms", 7.6277);
        m.put("directly_comparable", n == 500);
        m.put("comparability_note", n == 500
                ? "same 500 questions as Stage3 full run; Stage3 runs its own S2 BM25+verifier engine with in-memory hot docs, so latency definitions differ (see report)"
                : "this run uses a deterministic stratified subset of " + n + " questions; numbers are NOT directly comparable to the Stage3 full-500 reference");
        return m;
    }

    // ------------------------------------------------------------------ resource / scalability benchmark

    private static String cap(String s) { return s.isEmpty() ? s : Character.toUpperCase(s.charAt(0)) + s.substring(1); }

    private static String[] makePool(int count, Random rng, boolean capitalize) {
        String[] cons = {"b", "d", "f", "g", "k", "l", "m", "n", "p", "r", "s", "t", "v", "z"};
        String[] vow = {"a", "e", "i", "o", "u"};
        LinkedHashSet<String> set = new LinkedHashSet<>();
        int guard = 0;
        while (set.size() < count && guard++ < count * 50) {
            String w = cons[rng.nextInt(cons.length)] + vow[rng.nextInt(vow.length)]
                    + cons[rng.nextInt(cons.length)] + vow[rng.nextInt(vow.length)]
                    + cons[rng.nextInt(cons.length)] + vow[rng.nextInt(vow.length)];
            set.add(capitalize ? cap(w) : w);
        }
        return set.toArray(new String[0]);
    }

    public static Map<String, Object> runScaling(Path workDir, String sizesCsv, boolean skip100k) throws Exception {
        List<Integer> sizes = new ArrayList<>();
        for (String s : sizesCsv.split(",")) if (!s.isBlank()) sizes.add(Integer.parseInt(s.trim()));
        if (skip100k) sizes.removeIf(x -> x >= 100000);
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("note", "synthetic scale corpus: random template passages over a small controlled vocabulary (not LongMemEval); measures SQLite build/load cost, memory and query latency at scale");
        GraphConfig cfg = new GraphConfig();
        cfg.fastSqlite = true; cfg.hashDim = 64; cfg.cooccurrenceEdges = false; cfg.maxMentionsPerPassage = 24;
        cfg.storeEmbeddings = true; cfg.quantizeEmbeddings = false; cfg.autoSupersedeBySlot = false;
        out.put("config", Map.of("hash_dim", 64, "cooccurrence_edges", false, "max_mentions_per_passage", 24,
                "ppr_alpha", cfg.pprAlpha, "ppr_max_iter", cfg.pprMaxIter, "candidate_limit", cfg.candidateLimit, "rrf_k", cfg.rrfK));
        Map<String, Object> datasets = new LinkedHashMap<>();
        for (int n : sizes) {
            System.out.println("  [scale] building n=" + n);
            Map<String, Object> r = runScaleOne(n, false, true, workDir);
            datasets.put(String.valueOf(n), r);
            System.out.println("  [scale] n=" + n + " built in " + r.get("build_ms_total") + "ms, db=" + r.get("db_mb") + "MB, p95="
                    + ((Map<?, ?>) r.get("query_ms_pct")).get("p95_ms") + "ms");
            if (n == 10000) {
                Map<String, Object> q = runScaleOne(n, true, false, workDir);
                Map<String, Object> cmp = new LinkedHashMap<>();
                cmp.put("f32_db_bytes", r.get("db_bytes"));
                cmp.put("i8_db_bytes", q.get("db_bytes"));
                cmp.put("size_ratio_i8_over_f32", round(((Number) q.get("db_bytes")).doubleValue() / ((Number) r.get("db_bytes")).doubleValue(), 4));
                cmp.put("f32_embeddings_blob_estimate_bytes", r.get("embeddings_blob_bytes"));
                cmp.put("i8_embeddings_blob_estimate_bytes", q.get("embeddings_blob_bytes"));
                cmp.put("note", "int8 symmetric per-row quantisation (4-byte scale + dim bytes); retrieval quality impact not measured in this run");
                out.put("quantized_i8_comparison_10000", cmp);
            }
        }
        out.put("datasets", datasets);
        return out;
    }

    private static Map<String, Object> runScaleOne(int n, boolean quantized, boolean runQueries, Path workDir) throws Exception {
        int dim = 64;
        GraphConfig cfg = new GraphConfig();
        cfg.fastSqlite = true; cfg.hashDim = dim; cfg.cooccurrenceEdges = false; cfg.maxMentionsPerPassage = 24;
        cfg.storeEmbeddings = true; cfg.quantizeEmbeddings = quantized; cfg.autoSupersedeBySlot = false;
        cfg.maxIndexChars = 0; cfg.maxContentChars = 0;
        Random vrng = new Random(4242);
        String[] persons = makePool(200, vrng, true);
        String[] objects = makePool(150, vrng, false);
        String[] places = makePool(120, vrng, false);
        String[] attrs = makePool(50, vrng, false);
        String[] values = makePool(50, vrng, false);
        String[] colors = makePool(40, vrng, false);
        String[] orgs = makePool(30, vrng, true);
        int nGold = 30;
        String[][] gold = new String[nGold][4]; // person, attr, value, place
        Set<String> goldPairs = new HashSet<>();
        for (int i = 0; i < nGold; i++) {
            gold[i][0] = persons[i % persons.length];
            gold[i][1] = attrs[(i * 7 + 3) % attrs.length];
            // make sure (person, attr) pairs are unique
            int shift = 0;
            while (goldPairs.contains((gold[i][0] + "|" + gold[i][1]).toLowerCase(Locale.ROOT)) && shift < attrs.length) {
                gold[i][1] = attrs[(i * 7 + 3 + (++shift)) % attrs.length];
            }
            gold[i][2] = values[(i * 5 + 1) % values.length];
            gold[i][3] = places[(i * 3 + 2) % places.length];
            goldPairs.add((gold[i][0] + "|" + gold[i][1]).toLowerCase(Locale.ROOT));
        }
        Path db = workDir.resolve("scale_" + n + (quantized ? "_i8" : "") + ".db");
        GraphBenchSupport.deleteDb(db);
        GraphBenchSupport.gcHint();
        long heapBefore = GraphBenchSupport.heapUsed();
        long rssBefore = GraphBenchSupport.rssKb();
        EmbeddingTable.Provider prov = EmbeddingTable.hashedProvider(dim);
        Random rng = new Random(777L + n);
        long base = 1_700_000_000_000L;
        long contentChars = 0;
        long buildMs, dbBytes, loadNs = 0;
        Map<String, Object> stats;
        Map<String, Object> out = new LinkedHashMap<>();
        GraphBenchSupport.Bucket bucket = new GraphBenchSupport.Bucket();
        List<Double> qMs = new ArrayList<>(), bm25Ms = new ArrayList<>(), denseMs = new ArrayList<>(), pprMs = new ArrayList<>(), featMs = new ArrayList<>();
        long heapAfterLoad = 0, rssAfter = 0;
        long goldIds = -1;
        try (SqliteGraphStore st = new SqliteGraphStore(db, cfg, prov)) {
            GraphMemory gm = new GraphMemory(st, cfg);
            long b0 = System.nanoTime();
            st.beginBatch();
            for (int i = 0; i < n; i++) {
                String content;
                boolean isGold = runQueries ? i < nGold : false;
                boolean hasAns = isGold;
                if (isGold) {
                    String[] g = gold[i];
                    content = g[0] + "'s favorite " + g[1] + " is " + g[2] + ", noted beside the " + g[3] + " shelf.";
                } else {
                    String p, a, v, c, o, pl, org;
                    int guard = 0;
                    do {
                        p = persons[rng.nextInt(persons.length)];
                        a = attrs[rng.nextInt(attrs.length)];
                        guard++;
                    } while (goldPairs.contains((p + "|" + a).toLowerCase(Locale.ROOT)) && guard < 20);
                    v = values[rng.nextInt(values.length)];
                    c = colors[rng.nextInt(colors.length)];
                    o = objects[rng.nextInt(objects.length)];
                    pl = places[rng.nextInt(places.length)];
                    org = orgs[rng.nextInt(orgs.length)];
                    switch (rng.nextInt(4)) {
                        case 0 -> content = p + "'s " + a + " is " + v + " and the " + c + " " + o + " rests in the " + pl + " near " + org + ".";
                        case 1 -> content = p + " placed a " + c + " " + o + " in the " + pl + " before visiting " + org + " with " + v + ".";
                        case 2 -> content = "At the " + pl + " market, " + p + " discussed " + a + ", " + v + ", and a " + c + " " + o + " with " + org + ".";
                        default -> content = "The " + org + " asked " + p + " to bring " + v + " and the " + c + " " + o + " to the " + pl + " " + a + " workshop.";
                    }
                }
                contentChars += content.length();
                Passage p = new Passage().externalId("scale:" + i).content(content).session("s" + (i / 5)).turn(i % 5).role("user")
                        .at(base + i * 1000L, base + i * 1000L).source("s" + (i / 5) + "|" + (i % 5) + "|user").hasAnswer(hasAns);
                st.addPassage(p);
            }
            st.endBatch();
            buildMs = System.nanoTime() - b0;
            dbBytes = st.sizeBytes();
            stats = st.stats();
            if (runQueries) {
                GraphBenchSupport.gcHint();
                long heapAfterBuild = GraphBenchSupport.heapUsed();
                long l0 = System.nanoTime();
                GraphIndex idx = st.loadIndex(TimeQuery.latest(base + n * 1000L + 1000));
                loadNs = System.nanoTime() - l0;
                GraphBenchSupport.gcHint();
                heapAfterLoad = GraphBenchSupport.heapUsed();
                rssAfter = GraphBenchSupport.rssKb();
                out.put("heap_after_build_mb", round(heapAfterBuild / 1e6, 1));
                out.put("heap_after_load_mb", round(heapAfterLoad / 1e6, 1));
                out.put("heap_snapshot_delta_mb", round((heapAfterLoad - heapAfterBuild) / 1e6, 1));
                out.put("rss_before_mb", round(rssBefore / 1024.0, 1));
                out.put("rss_after_mb", round(rssAfter / 1024.0, 1));
                out.put("rss_delta_mb", round((rssAfter - rssBefore) / 1024.0, 1));
                out.put("load_index_ms", round(loadNs / 1e6, 2));
                long now = base + n * 1000L + 1000;
                for (int qi = 0; qi < nGold; qi++) {
                    String[] g = gold[qi];
                    String query = "What is " + g[0] + "'s favorite " + g[1] + "?";
                    GraphMemory.Options opt = new GraphMemory.Options();
                    opt.now = now; opt.queryId = "scale:q:" + qi; opt.allVariants = true; opt.limit = 10;
                    long e0 = System.nanoTime();
                    GraphMemory.Result res = gm.evaluate(idx, query, opt, now);
                    double ms = (System.nanoTime() - e0) / 1e6;
                    qMs.add(ms); bm25Ms.add(res.trace.tBm25Ms); denseMs.add(res.trace.tDenseMs);
                    pprMs.add(res.trace.tPprMs); featMs.add(res.trace.tFeaturesMs);
                    Outcome o = new Outcome();
                    o.hasGold = true; o.answerable = true; o.evidenceCount = 1;
                    int goldDoc = idx.docOf(goldIdsSafe(qi));
                    String goldSess = "s" + (qi / 5);
                    Set<String> hit = new HashSet<>();
                    Set<String> goldSessions = Set.of(goldSess);
                    for (int r = 0; r < Math.min(10, res.trace.fused.size); r++) {
                        int d = res.trace.fused.docs[r];
                        if (d == goldDoc) { o.evidence10 = true; o.evidenceHits++; }
                        if (idx.sessionId[d].equals(goldSess)) {
                            int rank = r + 1;
                            hit.add(goldSess);
                            if (rank <= 1) o.s1 = true;
                            if (rank <= 3) o.s3 = true;
                            if (rank <= 5) o.s5 = true;
                            if (rank <= 10) o.s10 = true;
                        }
                    }
                    o.all10 = o.s10;
                    bucket.add(o);
                }
            } else {
                GraphBenchSupport.gcHint();
                heapAfterLoad = GraphBenchSupport.heapUsed();
                rssAfter = GraphBenchSupport.rssKb();
                out.put("rss_after_build_mb", round(rssAfter / 1024.0, 1));
            }
        }
        out.put("passages", n);
        out.put("build_ms_total", round(buildMs / 1e6, 1));
        out.put("build_ms_per_passage", round(buildMs / 1e6 / n, 4));
        out.put("db_bytes", dbBytes);
        out.put("db_mb", round(dbBytes / 1e6, 2));
        out.put("sqlite_alloc_bytes", stats.get("sqlite_alloc_bytes"));
        out.put("tables", stats);
        out.put("raw_content_bytes", contentChars);
        out.put("raw_content_mb", round(contentChars / 1e6, 2));
        out.put("embeddings_blob_bytes", quantized ? (long) n * (4 + dim) : (long) n * dim * 4);
        out.put("heap_before_build_mb", round(heapBefore / 1e6, 1));
        out.put("heap_after_run_mb", round((runQueries ? heapAfterLoad : heapAfterLoad) / 1e6, 1));
        if (runQueries) {
            out.put("query_ms_pct", GraphBenchSupport.latencyJson(qMs));
            out.put("phase_ms_pct", Map.of("bm25", GraphBenchSupport.latencyJson(bm25Ms), "dense", GraphBenchSupport.latencyJson(denseMs),
                    "ppr", GraphBenchSupport.latencyJson(pprMs), "features", GraphBenchSupport.latencyJson(featMs)));
            out.put("queries", nGold);
            out.put("query_quality", bucket.toJson());
        }
        return out;
    }

    /** Scale corpus gold docs are inserted for i in [0, nGold), so their SQLite ids are i+1 on a fresh DB. */
    private static long goldIdsSafe(int i) { return i + 1L; }
}
