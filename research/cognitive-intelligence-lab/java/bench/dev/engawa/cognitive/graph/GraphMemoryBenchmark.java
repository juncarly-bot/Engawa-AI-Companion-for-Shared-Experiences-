package dev.engawa.cognitive.graph;

import dev.engawa.episodic.Json;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Benchmark entry point for the SQLite graph memory (HippoRAG-style entity-passage graph + PPR + RRF + bi-temporal
 * store). Writes results/graph/graph_memory_eval.json with synthetic, temporal validation, public LongMemEval and
 * resource/scaling sections.
 *
 * <p>Usage: java -cp ... dev.engawa.cognitive.graph.GraphMemoryBenchmark [--work dir] [--out file]
 * [--embeddings synthetic.tsv] [--lme-embeddings lme.tsv] [--lme-limit N] [--skip-lme] [--skip-scale]
 * [--skip-scale-100k] [--skip-synthetic] [--export-synthetic file] [--lme-data file] [--scale-sizes 10000,100000]
 */
public final class GraphMemoryBenchmark {
    private GraphMemoryBenchmark() {}

    static final class Args {
        Path work, out, exportSyn, lmeData, embeddings, lmeEmbeddings, graphWork;
        int lmeLimit = 0;
        boolean skipSynthetic = false, skipTemporal = false, skipLme = false, skipScale = false, skipScale100k = false;
        String scaleSizes = "10000,100000";
        long seed = SyntheticSuite.DEFAULT_SEED;
    }

    private static String env(String key, String fallback) {
        String v = System.getenv(key);
        return v == null || v.isBlank() ? fallback : v;
    }

    private static Path firstExisting(Path... cands) {
        for (Path p : cands) if (p != null && Files.exists(p)) return p;
        return null;
    }

    public static void main(String[] argv) throws Exception {
        Args a = new Args();
        String local = env("LOCALAPPDATA", System.getProperty("java.io.tmpdir", "."));
        Path opencodeTmp = Path.of(local, "Temp", "opencode");
        a.work = opencodeTmp.resolve("graph-work-bench");
        a.out = Path.of("results", "graph", "graph_memory_eval.json");
        a.exportSyn = Path.of("results", "graph", "synthetic_suite.json");
        a.graphWork = opencodeTmp.resolve("graph_work");
        a.lmeData = opencodeTmp.resolve("episodic-run").resolve("public").resolve("longmemeval_s_cleaned.jsonl");
        for (int i = 0; i < argv.length; i++) {
            String k = argv[i];
            switch (k) {
                case "--work" -> a.work = Path.of(argv[++i]);
                case "--out" -> a.out = Path.of(argv[++i]);
                case "--export-synthetic" -> a.exportSyn = Path.of(argv[++i]);
                case "--lme-data" -> a.lmeData = Path.of(argv[++i]);
                case "--embeddings" -> a.embeddings = Path.of(argv[++i]);
                case "--lme-embeddings" -> a.lmeEmbeddings = Path.of(argv[++i]);
                case "--graph-work" -> a.graphWork = Path.of(argv[++i]);
                case "--lme-limit" -> a.lmeLimit = Integer.parseInt(argv[++i]);
                case "--scale-sizes" -> a.scaleSizes = argv[++i];
                case "--seed" -> a.seed = Long.parseLong(argv[++i]);
                case "--skip-synthetic" -> a.skipSynthetic = true;
                case "--skip-temporal" -> a.skipTemporal = true;
                case "--skip-lme" -> a.skipLme = true;
                case "--skip-scale" -> a.skipScale = true;
                case "--skip-scale-100k" -> a.skipScale100k = true;
                default -> throw new IllegalArgumentException("unknown arg " + k);
            }
        }
        Files.createDirectories(a.work);
        if (a.out.getParent() != null) Files.createDirectories(a.out.getParent());
        if (a.exportSyn.getParent() != null) Files.createDirectories(a.exportSyn.getParent());
        long wallStart = System.nanoTime();

        // ---- synthetic suite (always built; exported for external embedding generation)
        List<SyntheticSuite.SynItem> suite = SyntheticSuite.build(a.seed);
        SyntheticSuite.export(a.exportSyn, suite, a.seed);
        System.out.println("[bench] synthetic suite items=" + suite.size() + " exported to " + a.exportSyn + " (vocab overlap dev/holdout=" + SyntheticSuite.vocabOverlapCount() + ")");

        // ---- resolve embedding TSVs (explicit flag > graph_work candidates)
        Path synEmbPath = a.embeddings != null ? a.embeddings : firstExisting(
                a.graphWork.resolve("synthetic_embeddings.tsv"), a.graphWork.resolve("syn_embeddings.tsv"),
                a.graphWork.resolve("synthetic.tsv"), a.graphWork.resolve("syn.tsv"));
        Path lmeEmbPath = a.lmeEmbeddings != null ? a.lmeEmbeddings : firstExisting(
                a.graphWork.resolve("lme_embeddings.tsv"), a.graphWork.resolve("longmemeval_embeddings.tsv"),
                a.graphWork.resolve("lme.tsv"), a.graphWork.resolve("longmemeval.tsv"));
        if (a.embeddings != null && !Files.exists(a.embeddings)) throw new IllegalArgumentException("--embeddings not found: " + a.embeddings);
        if (a.lmeEmbeddings != null && !Files.exists(a.lmeEmbeddings)) throw new IllegalArgumentException("--lme-embeddings not found: " + a.lmeEmbeddings);

        Map<String, Object> root = new LinkedHashMap<>();
        Map<String, Object> meta = new LinkedHashMap<>();
        meta.put("benchmark", "graph_memory_eval");
        meta.put("generated_utc", Instant.now().toString());
        meta.put("seed", a.seed);
        meta.put("jvm", System.getProperty("java.version", "") + " (" + System.getProperty("java.vendor", "") + ")");
        meta.put("os", System.getProperty("os.name", "") + " " + System.getProperty("os.arch", ""));
        meta.put("max_heap_mb", Runtime.getRuntime().maxMemory() / (1024 * 1024));
        meta.put("work_dir", a.work.toAbsolutePath().toString());
        meta.put("synthetic_suite_json", a.exportSyn.toAbsolutePath().toString());
        meta.put("synthetic_embeddings_flag", a.embeddings == null ? "" : a.embeddings.toString());
        meta.put("synthetic_embeddings_resolved", synEmbPath == null ? "" : synEmbPath.toAbsolutePath().toString());
        meta.put("lme_embeddings_flag", a.lmeEmbeddings == null ? "" : a.lmeEmbeddings.toString());
        meta.put("lme_embeddings_resolved", lmeEmbPath == null ? "" : lmeEmbPath.toAbsolutePath().toString());
        meta.put("lme_data", a.lmeData.toAbsolutePath().toString());
        meta.put("lme_limit", a.lmeLimit);
        root.put("meta", meta);

        // ---- synthetic
        RelevancePredictor syntheticPredictor = null;
        if (!a.skipSynthetic) {
            System.out.println("[bench] synthetic suite: primary embeddings " + (synEmbPath == null ? "hash_char_word_d128 (no TSV found)" : synEmbPath.getFileName()));
            Map<String, Object> syn = new LinkedHashMap<>();
            syn.put("dataset", "engawa_graph_synthetic_v1");
            syn.put("embedding_id_conventions", "passages: syn:<item_id>:p<index>; queries: syn:<item_id>:q");
            syn.put("embedding_tsv_format", "id<TAB>space separated floats   or   id<TAB>b64:<base64 little-endian float32>");
            syn.put("note_dev_test_vs_holdout", "dev and test share the main vocabulary/templates; holdout uses unseen entity/attribute/value/place vocab and different relation/query wording");
            GraphBenchSynthetic.SyntheticRun primary;
            if (synEmbPath != null) {
                try (EmbeddingTable.Source src = EmbeddingTable.MemSource.load(synEmbPath)) {
                    primary = GraphBenchSynthetic.runSyntheticSuite(suite, src, "external_tsv:" + synEmbPath.getFileName(), a.work, true);
                }
                syn.put("primary_embedding_source", "external_tsv:" + synEmbPath.toAbsolutePath());
                syn.put("primary", primary.json);
                syntheticPredictor = primary.predictor;
                // custom local hashed baseline on the same suite
                System.out.println("[bench] synthetic suite: hash baseline (external vectors present)");
                GraphBenchSynthetic.SyntheticRun hashRun = GraphBenchSynthetic.runSyntheticSuite(suite, null, "hash_char_word_d128", a.work, false);
                syn.put("hash_baseline", hashRun.json);
            } else {
                primary = GraphBenchSynthetic.runSyntheticSuite(suite, null, "hash_char_word_d128", a.work, true);
                syn.put("primary_embedding_source", "hash_char_word_d128 (no external TSV present)");
                syn.put("primary", primary.json);
                syn.put("hash_baseline", "same as primary (external synthetic embeddings TSV not present)");
                syntheticPredictor = primary.predictor;
            }
            root.put("synthetic", syn);
            Map<?, ?> testM = (Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) primary.json.get("metrics_by_split_and_variant")).get("test")).get(GraphBenchSynthetic.PRIMARY);
            System.out.println("[bench] synthetic primary test: session@10=" + testM.get("session_hit@10") + " evidence@10=" + testM.get("evidence_turn_hit@10")
                    + " multi_ev_recall=" + testM.get("multi_session_evidence_recall@10") + " ku_latest=" + testM.get("knowledge_update_latest_session_hit@10")
                    + " trial=" + testM.get("answerable_questions"));
        }

        // ---- temporal validation suite
        if (!a.skipTemporal) {
            System.out.println("[bench] temporal validation ...");
            Map<String, Object> tv = GraphBenchSynthetic.runTemporalValidation(a.work);
            root.put("temporal_validation", tv);
            System.out.println("[bench] temporal validation checks passed=" + tv.get("checks_passed") + "/" + tv.get("checks_total"));
        }

        // ---- public LongMemEval S cleaned
        if (!a.skipLme && Files.exists(a.lmeData)) {
            String lmeLabel;
            if (lmeEmbPath != null) {
                lmeLabel = "external_tsv:" + lmeEmbPath.getFileName();
                System.out.println("[bench] public LME: using embeddings " + lmeEmbPath + " (lazy index), limit=" + a.lmeLimit);
                try (EmbeddingTable.LazySource lazy = EmbeddingTable.openLazy(lmeEmbPath)) {
                    root.put("public_lme", GraphBenchLme.runLme(a.lmeData, a.lmeLimit, lazy, lmeLabel, syntheticPredictor, a.work));
                }
            } else {
                lmeLabel = "hash_char_word_d128 (no external LME TSV present)";
                System.out.println("[bench] public LME: no external embeddings TSV -> hash embeddings, limit=" + a.lmeLimit);
                root.put("public_lme", GraphBenchLme.runLme(a.lmeData, a.lmeLimit, null, lmeLabel, syntheticPredictor, a.work));
            }
            Map<?, ?> pl = (Map<?, ?>) root.get("public_lme");
            Map<?, ?> prim = (Map<?, ?>) pl.get("summary_primary");
            System.out.println("[bench] LME primary n=" + pl.get("questions_evaluated") + " session@10=" + prim.get("session_hit@10")
                    + " evidence@10=" + prim.get("evidence_turn_hit@10") + " all_sessions@10=" + prim.get("all_answer_sessions_hit@10")
                    + " ku_latest=" + prim.get("knowledge_update_latest_session_hit@10") + " stale_only=" + prim.get("knowledge_update_stale_only_rate"));
        } else if (!a.skipLme) {
            System.out.println("[bench] public LME skipped: data file not found at " + a.lmeData);
            root.put("public_lme", Map.of("skipped", true, "reason", "data file not found", "path", a.lmeData.toString()));
        }

        // ---- scaling / resources
        if (!a.skipScale) {
            System.out.println("[bench] resource scaling " + a.scaleSizes + (a.skipScale100k ? " (skip 100k)" : ""));
            root.put("resource_scaling", GraphBenchLme.runScaling(a.work, a.scaleSizes, a.skipScale100k));
        }

        root.put("wall_seconds_total", GraphBenchSupport.round((System.nanoTime() - wallStart) / 1e9, 2));
        Files.writeString(a.out, Json.stringify(root), StandardCharsets.UTF_8);
        System.out.println("[bench] wrote " + a.out.toAbsolutePath() + " (" + Files.size(a.out) + " bytes) in " + root.get("wall_seconds_total") + "s");
    }
}
