package dev.engawa.episodic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Runs the original constructed independent suite (dev/test, English + Japanese) against Stage 2 engine variants.
 * All metrics are machine-computed; no LLM or paid API is invoked.
 */
public final class IndependentSuiteBenchmark {
    static final long BASE = IndependentSuiteGenerator.BASE;

    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < argv.length; i += 2) args.put(argv[i], argv[i + 1]);
        String split = args.getOrDefault("--split", "dev");
        Path outDir = Path.of(args.getOrDefault("--out", "results/independent"));
        Path workDir = Path.of(args.getOrDefault("--work", System.getProperty("java.io.tmpdir")));
        String variants = args.getOrDefault("--variants", "full");
        String langs = args.getOrDefault("--langs", "en,ja");
        int hotLimit = Integer.parseInt(args.getOrDefault("--hot-limit", "96"));
        int chunkSize = Integer.parseInt(args.getOrDefault("--chunk-size", "32"));
        String rerankerFile = args.getOrDefault("--reranker-weights", "");
        String exportFeatures = args.getOrDefault("--export-features", "");
        if (!exportFeatures.isBlank()) Files.deleteIfExists(Path.of(exportFeatures));
        Files.createDirectories(outDir); Files.createDirectories(workDir);

        for (String variant : variants.split(",")) {
            variant = variant.strip();
            if (variant.isEmpty()) continue;
            long startAll = System.nanoTime();
            List<Object> langResults = new ArrayList<>();
            Map<String, Object> mergedByCat = new LinkedHashMap<>();
            Map<String, Object> mergedByLang = new LinkedHashMap<>();
            for (String lang : langs.split(",")) {
                lang = lang.strip();
                if (lang.isEmpty()) continue;
                Map<String, Object> lr = runLang(split, lang, variant, outDir, workDir, hotLimit, chunkSize, rerankerFile, exportFeatures);
                langResults.add(lr);
                mergedByLang.put(lang, lr.get("summary"));
                @SuppressWarnings("unchecked")
                Map<String, Object> byCat = (Map<String, Object>) lr.get("by_category");
                for (var e : byCat.entrySet()) mergedByCat.put(lang + ":" + e.getKey(), e.getValue());
            }
            // Combined summary weighted by query counts is computed in python summarizer from lang results.
            Map<String, Object> root = new LinkedHashMap<>();
            root.put("suite", "engawa-independent-constructed-v1");
            root.put("split", split);
            root.put("variant", variant);
            root.put("evaluation", "machine_only_constructed_not_human");
            root.put("config", configJson(configFor(variant, hotLimit, chunkSize, rerankerFile)));
            root.put("langs", langResults);
            root.put("by_category", mergedByCat);
            root.put("wall_seconds", RecallHit.round((System.nanoTime() - startAll) / 1e9, 2));
            Path out = outDir.resolve("independent_" + split + "_" + variant + ".json");
            BenchUtil.write(out, Json.stringify(root));
            System.out.println("wrote " + out + " (" + root.get("wall_seconds") + "s)");
        }
    }

    public static EngineConfig configFor(String variant, int hotLimit, int chunkSize, String rerankerFile) {
        EngineConfig c = new EngineConfig();
        c.hotLimit = hotLimit; c.chunkSize = chunkSize; c.chunkCacheLimit = 48;
        if (rerankerFile != null && !rerankerFile.isBlank()) c.rerankerWeightsFile = rerankerFile;
        switch (variant) {
            case "full", "dev" -> {}
            case "no_stemming" -> c.enableStemming = false;
            case "no_jp_norm" -> c.enableJapaneseNormalization = false;
            case "no_morphology" -> c.enableMorphology = false;
            case "no_synonyms" -> c.enableSynonyms = false;
            case "bm25_only" -> { c.enableVectorSearch = false; c.enableReranker = false; }
            case "vector_only" -> { c.enableVectorSearch = true; c.fusionMode = "vector"; c.enableReranker = false; }
            case "convex" -> { c.enableVectorSearch = true; c.fusionMode = "convex"; c.enableReranker = false; }
            case "rrf_no_rerank" -> { c.enableVectorSearch = true; c.fusionMode = "rrf"; c.enableReranker = false; }
            case "no_reranker" -> c.enableReranker = false;
            case "no_decomposition" -> c.enableQuestionDecomposition = false;
            case "no_session_diversity" -> c.enableSessionDiversity = false;
            case "no_grounding" -> { c.enableGrounding = false; c.enableCoverageGate = true; c.minRecallScore = 0.0; }
            // retrieval-only: no grounding / coverage gate / relevance threshold, so items are never abstained
            case "no_grounding_no_gate" -> { c.enableGrounding = false; c.enableCoverageGate = false; c.minRecallScore = 0.0; c.minSpontaneousScore = 0.0; }
            case "legacy_all_off" -> {
                c.enableStemming = false; c.enableJapaneseNormalization = false; c.enableMorphology = false;
                c.enableSynonyms = false; c.enableVectorSearch = false; c.enableReranker = false;
                c.enableQuestionDecomposition = false; c.enableSessionDiversity = false;
                c.enableGrounding = false; c.enableCoverageGate = true;
            }
            case "grounding_relaxed" -> { c.groundingMinCoverage = 0.45; c.groundingMinCoverageSpontaneous = 0.34; c.groundingMinSoftCoverage = 0.34; }
            default -> throw new IllegalArgumentException("unknown variant " + variant);
        }
        BenchUtil.applySystemOverrides(c);
        return c;
    }

    static Map<String, Object> configJson(EngineConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hot_limit", c.hotLimit); m.put("chunk_size", c.chunkSize); m.put("chunk_cache_limit", c.chunkCacheLimit);
        m.put("enable_stemming", c.enableStemming); m.put("enable_japanese_normalization", c.enableJapaneseNormalization);
        m.put("enable_morphology", c.enableMorphology); m.put("enable_synonyms", c.enableSynonyms);
        m.put("enable_vector_search", c.enableVectorSearch); m.put("fusion_mode", c.fusionMode);
        m.put("vector_weight", c.vectorWeight); m.put("rrf_k", c.rrfK);
        m.put("enable_reranker", c.enableReranker); m.put("reranker_weights_file", c.rerankerWeightsFile);
        m.put("enable_question_decomposition", c.enableQuestionDecomposition);
        m.put("enable_session_diversity", c.enableSessionDiversity);
        m.put("enable_grounding", c.enableGrounding); m.put("enable_coverage_gate", c.enableCoverageGate);
        m.put("grounding_min_coverage", c.groundingMinCoverage);
        m.put("grounding_min_coverage_spontaneous", c.groundingMinCoverageSpontaneous);
        m.put("grounding_min_coverage_multi", c.groundingMinCoverageMulti);
        m.put("grounding_min_coverage_assistant", c.groundingMinCoverageAssistant);
        m.put("grounding_min_soft_coverage", c.groundingMinSoftCoverage);
        m.put("grounding_hard_idf_ratio", c.groundingHardIdfRatio);
        m.put("grounding_ambiguity_margin", c.groundingAmbiguityMargin);
        m.put("grounding_low_confidence", c.groundingLowConfidence);
        m.put("cold_lex_chunk_limit", c.coldLexChunkLimit); m.put("cold_vector_chunk_limit", c.coldVectorChunkLimit);
        m.put("cold_max_chunks", c.coldMaxChunks); m.put("cold_query_token_limit", c.coldQueryTokenLimit);
        return m;
    }

    static Map<String, Object> runLang(String split, String lang, String variant, Path outDir, Path workDir,
                                       int hotLimit, int chunkSize, String rerankerFile, String exportFeatures) throws Exception {
        IndependentSuiteGenerator.Suite suite = IndependentSuiteGenerator.build(split, lang);
        EngineConfig cfg = configFor(variant, hotLimit, chunkSize, rerankerFile);
        Path db = workDir.resolve("ind_" + split + "_" + lang + "_" + variant + ".db");
        deleteDb(db);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        long ingest0 = System.nanoTime();
        List<IndependentSuiteGenerator.Event> events = new ArrayList<>(suite.events);
        List<Integer> order = new ArrayList<>();
        for (int i = 0; i < events.size(); i++) order.add(i);
        order.sort((a, b) -> {
            int c = Long.compare(events.get(a).at, events.get(b).at);
            return c != 0 ? c : Integer.compare(a, b);
        });
        Map<String, Long> ids = new LinkedHashMap<>();
        Set<Long> deletedIds = new LinkedHashSet<>();
        for (int idx : order) {
            IndependentSuiteGenerator.Event e = events.get(idx);
            if (e.op.equals("REMEMBER")) {
                RememberRequest req = toRequest(e);
                RememberResult rr = engine.remember(req, e.at);
                ids.put(e.key, rr.id);
                if (e.deleted) deletedIds.add(rr.id);
            } else if (e.op.equals("DELETE")) {
                Long tid = ids.get(e.targetKey);
                if (tid != null) engine.delete(tid, e.at);
            } else if (e.op.equals("CORRECT")) {
                Long tid = ids.get(e.targetKey);
                if (tid != null) {
                    RememberResult rr = engine.correct(tid, toRequest(e), e.at);
                    ids.put(e.key, rr.id);
                }
            }
        }
        long ingestMs = (System.nanoTime() - ingest0) / 1_000_000L;
        engine.flush();
        // warmup (not measured)
        engine.recall(RecallQuery.of(lang.equals("ja") ? "ウォームアップ確認" : "warmup check", BASE).limit(1));

        int ansN = 0, ansHit = 0, ansEvidence = 0, ansAbstain = 0, unansN = 0, unansAbstain = 0;
        int multiN = 0, multiFull = 0; double multiSessionCovSum = 0;
        int deletedReappear = 0;
        List<Long> latencies = new ArrayList<>();
        List<Object> perQuery = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        Map<String, int[]> catStats = new LinkedHashMap<>(); // n, ansN, ansHit, ansEv, ansAbst, unansN, unansAbst, multiN, multiFull
        Map<String, Integer> abstainReasons = new LinkedHashMap<>();
        Map<String, Integer> groundingReasons = new LinkedHashMap<>();

        for (IndependentSuiteGenerator.Query q : suite.queries) {
            long t0 = System.nanoTime();
            RecallResult res = engine.recall(RecallQuery.of(q.text, q.now).limit(10));
            long ns = System.nanoTime() - t0;
            latencies.add(ns);
            boolean abstained = res.abstained || res.hits.isEmpty();
            Set<String> hitSessions = new LinkedHashSet<>();
            boolean evidence = false;
            int deletedHits = 0;
            for (RecallHit h : res.hits) {
                if (deletedIds.contains(h.record.id)) deletedReappear++;
                if (deletedIds.contains(h.record.id)) deletedHits++;
                hitSessions.add(GroundingVerifier.sessionKeyOf(h.record));
                Long gid = ids.get(q.goldKeys.isEmpty() ? "" : q.goldKeys.get(0));
                for (String gk : q.goldKeys) {
                    Long gid2 = ids.get(gk);
                    if (gid2 != null && gid2 == h.record.id) evidence = true;
                }
            }
            Set<String> goldIds = new LinkedHashSet<>();
            Set<Long> goldLongIds = new LinkedHashSet<>();
            for (String gk : q.goldKeys) { Long gid = ids.get(gk); if (gid != null) { goldIds.add(Long.toString(gid)); goldLongIds.add(gid); } }
            if (exportFeatures != null && !exportFeatures.isBlank() && variant.equals("full")) {
                StringBuilder fb = new StringBuilder();
                for (int ri = 0; ri < res.hits.size(); ri++) {
                    RecallHit hh = res.hits.get(ri);
                    Map<String, Object> row = new LinkedHashMap<>();
                    row.put("qid", q.id); row.put("lang", lang); row.put("answerable", q.answerable);
                    row.put("rank", ri + 1); row.put("label", goldLongIds.contains(hh.record.id) ? 1 : 0);
                    row.put("score", RecallHit.round(hh.score, 6));
                    Map<String, Object> f = new LinkedHashMap<>();
                    for (String fn : LightweightReranker.FEATURES) f.put(fn, RecallHit.round(hh.features.getOrDefault(fn, 0.0), 6));
                    row.put("features", f);
                    fb.append(Json.stringify(row)).append('\n');
                }
                Path fp = Path.of(exportFeatures);
                if (fp.getParent() != null) Files.createDirectories(fp.getParent());
                Files.writeString(fp, fb.toString(), java.nio.charset.StandardCharsets.UTF_8,
                        java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
            }
            int sessionHits = 0;
            for (String gs : q.goldSessions) if (hitSessions.contains(gs)) sessionHits++;
            double sessionCov = q.goldSessions.isEmpty() ? 1.0 : (double) sessionHits / q.goldSessions.size();
            boolean allSessions = q.goldSessions.isEmpty() || hitSessions.containsAll(q.goldSessions);
            // For the evidence metric use event id, not just any turn from a gold session.
            // (Recompute against actual hit IDs from the result.)
            boolean evidenceId = false;
            for (RecallHit h : res.hits) if (goldIds.contains(Long.toString(h.record.id))) { evidenceId = true; break; }

            int[] cs = catStats.computeIfAbsent(q.category, k -> new int[9]);
            cs[0]++;
            if (q.answerable) {
                ansN++; cs[1]++;
                if (evidenceId) { ansHit++; cs[2]++; }
                if (evidenceId) { ansEvidence++; cs[3]++; }
                if (abstained) { ansAbstain++; cs[4]++; }
                if (!q.goldSessions.isEmpty() && q.goldSessions.size() > 1) {
                    multiN++; cs[7]++;
                    multiSessionCovSum += sessionCov;
                    if (allSessions) { multiFull++; cs[8]++; }
                }
            } else {
                unansN++; cs[5]++;
                if (abstained) { unansAbstain++; cs[6]++; }
            }
            if (!res.abstainReason.isEmpty()) abstainReasons.merge(res.abstainReason, 1, Integer::sum);
            if (!res.groundingReason.isEmpty()) groundingReasons.merge(res.groundingReason, 1, Integer::sum);

            Map<String, Object> pq = new LinkedHashMap<>();
            pq.put("qid", q.id); pq.put("lang", q.lang); pq.put("category", q.category); pq.put("answerable", q.answerable);
            pq.put("abstained", abstained); pq.put("abstain_reason", res.abstainReason);
            pq.put("grounding_reason", res.groundingReason);
            pq.put("grounding_coverage", RecallHit.round(res.groundingCoverage, 4));
            pq.put("intent", res.intent);
            pq.put("evidence_hit@10", q.answerable ? evidenceId : false);
            pq.put("all_sessions@10", q.answerable ? allSessions : false);
            pq.put("session_coverage", RecallHit.round(sessionCov, 4));
            pq.put("deleted_hits", deletedHits);
            pq.put("latency_ms", RecallHit.round(ns / 1e6, 4));
            pq.put("top_count", res.hits.size());
            pq.put("pool_size", res.poolSize);
            perQuery.add(pq);

            boolean fail = q.answerable ? (abstained || !evidenceId || (q.goldSessions.size() > 1 && !allSessions)) : !abstained;
            if (fail && failures.size() < 80) {
                String qtxt = q.text.length() > 110 ? q.text.substring(0, 110) : q.text;
                failures.add(q.id + "[" + q.category + "] ans=" + q.answerable + " abst=" + abstained + " reason=" + res.abstainReason
                        + " ground=" + res.groundingReason + " gcov=" + RecallHit.round(res.groundingCoverage, 3)
                        + " ev=" + evidenceId + " allSess=" + allSessions + " | " + qtxt);
            }
        }
        EngineStats st = engine.stats();
        st.rssKb = BenchUtil.rssKb();
        engine.close();

        // reopen + deletion/deleted reappearance check
        int reopenDeletedReappear = 0;
        List<Long> reopenLats = new ArrayList<>();
        EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        for (IndependentSuiteGenerator.Query q : suite.queries) {
            long t0 = System.nanoTime();
            RecallResult res = e2.recall(RecallQuery.of(q.text, q.now).limit(10));
            reopenLats.add(System.nanoTime() - t0);
            for (RecallHit h : res.hits) if (deletedIds.contains(h.record.id)) reopenDeletedReappear++;
        }
        e2.close();
        try { Files.deleteIfExists(db); Files.deleteIfExists(Path.of(db + "-wal")); Files.deleteIfExists(Path.of(db + "-shm")); } catch (Exception ignored) {}

        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("queries", ansN + unansN);
        summary.put("answerable_queries", ansN); summary.put("unanswerable_queries", unansN);
        summary.put("answerable_evidence_hit@10", rate(ansHit, ansN));
        summary.put("answerable_over_abstention_rate", rate(ansAbstain, ansN));
        summary.put("unanswerable_abstention_recall", rate(unansAbstain, unansN));
        summary.put("multi_session_queries", multiN);
        summary.put("multi_session_all_gold_sessions@10", rate(multiFull, multiN));
        summary.put("multi_session_avg_session_coverage", multiN == 0 ? 0 : RecallHit.round(multiSessionCovSum / multiN, 4));
        summary.put("deleted_reappearance_count", deletedReappear);
        summary.put("deleted_reappearance_after_reopen", reopenDeletedReappear);
        summary.put("latency_ms", BenchUtil.latencyJson(toArray(latencies)));
        summary.put("reopen_latency_ms", BenchUtil.latencyJson(toArray(reopenLats)));
        summary.put("ingest_ms", ingestMs);
        summary.put("abstain_reasons", abstainReasons);
        summary.put("grounding_reasons", groundingReasons);

        Map<String, Object> byCat = new LinkedHashMap<>();
        for (var e : catStats.entrySet()) {
            int[] c = e.getValue();
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", c[0]); m.put("answerable_n", c[1]);
            m.put("answerable_evidence_hit@10", rate(c[2], c[1]));
            m.put("answerable_over_abstention_rate", rate(c[4], c[1]));
            m.put("unanswerable_n", c[5]); m.put("unanswerable_abstention_recall", rate(c[6], c[5]));
            m.put("multi_session_n", c[7]); m.put("multi_session_all_sessions@10", rate(c[8], c[7]));
            byCat.put(e.getKey(), m);
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("split", split); root.put("lang", lang); root.put("variant", variant);
        root.put("summary", summary);
        root.put("by_category", byCat);
        root.put("per_query", perQuery);
        root.put("failure_samples", failures);
        root.put("stats", st.toJson());
        root.put("db_bytes", 0); // filled below? file removed; use st.store_bytes
        root.remove("db_bytes");
        return root;
    }

    public static RememberRequest toRequest(IndependentSuiteGenerator.Event e) {
        RememberRequest req = RememberRequest.of(e.layer, e.text, e.provenance)
                .importance(e.importance).confidence(e.confidence).allowMerge(false)
                .sourceRef(e.sessionId + "|" + e.key + "|0");
        req.work = e.work == null ? "" : e.work;
        req.person = e.person == null ? "" : e.person;
        req.personId = e.personId == null ? "" : e.personId;
        req.slotKey = e.slotKey == null ? "" : e.slotKey;
        req.slotValue = e.slotValue == null ? "" : e.slotValue;
        req.createdAt = e.at; req.eventAt = e.at; req.validFrom = e.at; req.validTo = e.validTo;
        if (e.outcome != null && !e.outcome.isBlank()) req.outcome = e.outcome;
        for (String t : e.tags) req.tag(t);
        return req;
    }

    static double rate(int a, int b) { return b <= 0 ? 0 : RecallHit.round((double) a / b, 4); }
    static long[] toArray(List<Long> list) { long[] a = new long[list.size()]; for (int i = 0; i < a.length; i++) a[i] = list.get(i); return a; }
    static void deleteDb(Path db) {
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Files.deleteIfExists(Path.of(db + suffix)); } catch (Exception ignored) {}
        }
    }
}
