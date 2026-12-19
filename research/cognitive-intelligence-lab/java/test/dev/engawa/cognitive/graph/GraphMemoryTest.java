package dev.engawa.cognitive.graph;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Unit / contract tests for the SQLite graph memory, PPR, RRF, dense cosine, bi-temporal store and abstention. */
public final class GraphMemoryTest {
    private static int passed = 0, failed = 0;
    private static final List<String> failures = new ArrayList<>();

    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; failures.add(name); System.out.println("FAIL " + name); }
    }

    private static Path fresh(Path dir, String name) throws Exception {
        Path p = dir.resolve(name);
        for (String s : new String[]{"", "-wal", "-shm", "-journal"}) Files.deleteIfExists(Path.of(p + s));
        return p;
    }

    private static SqliteGraphStore store(Path db, GraphConfig cfg, EmbeddingTable.Provider prov) throws Exception {
        return new SqliteGraphStore(db, cfg, prov);
    }

    private static GraphConfig hashCfg() {
        GraphConfig c = new GraphConfig();
        c.hashDim = 64;
        return c;
    }

    public static void main(String[] argv) throws Exception {
        Path dir = argv.length > 0 ? Path.of(argv[0]) : Files.createTempDirectory("graph-memory-tests");
        Files.createDirectories(dir);
        long day = 86_400_000L;
        long t0 = 1_700_000_000_000L;

        // ---------------------------------------------------------------- 1. SQLite schema roundtrip + BM25
        Path db1 = fresh(dir, "roundtrip.db");
        long telId, cakeId, compassId;
        try (SqliteGraphStore st = store(db1, hashCfg(), EmbeddingTable.hashedProvider(64))) {
            st.beginBatch();
            telId = st.addPassage(new Passage().content("My telescope is stored in the attic beside the blue lantern.")
                    .session("s1").turn(0).role("user").at(t0, t0).source("s1|0|user"));
            cakeId = st.addPassage(new Passage().content("I baked a lemon cake for the neighbor on Sunday.")
                    .session("s1").turn(1).role("user").at(t0 + 1000, t0 + 1000).source("s1|1|user"));
            compassId = st.addPassage(new Passage().content("The quarterly report is filed in the cabinet with the bronze compass.")
                    .session("s2").turn(0).role("user").at(t0 + day, t0 + day).source("s2|0|user"));
            st.endBatch();
            Map<String, Object> stats = st.stats();
            check("sqlite_schema_tables_and_rows", ((Number) stats.get("passages")).longValue() == 3
                    && ((Number) stats.get("entities")).longValue() > 0
                    && ((Number) stats.get("postings")).longValue() > 0
                    && ((Number) stats.get("embeddings")).longValue() == 3
                    && ((Number) stats.get("passage_entities")).longValue() > 0);
        }
        // reopen from disk
        try (SqliteGraphStore st = store(db1, hashCfg(), EmbeddingTable.hashedProvider(64));
             GraphMemory gm = new GraphMemory(st)) {
            check("sqlite_roundtrip_counts", st.countAllPassages() == 3 && st.getPassage(telId).content.contains("telescope"));
            GraphMemory.Options opt = new GraphMemory.Options();
            opt.now = t0 + 2 * day; opt.queryId = "q1";
            GraphMemory.Result res = gm.search("Where is my telescope stored?", opt);
            check("sqlite_roundtrip_bm25_rank", res.trace.bm25.size > 0 && res.trace.bm25.docs[0] == res.trace.idx.docOf(telId));
            check("sqlite_roundtrip_search_hit", !res.hits.isEmpty() && res.hits.get(0).passageId == telId);
            GraphIndex idx = res.trace.idx;
            check("sqlite_index_meta", idx.n == 3 && idx.vectorDim == 64 && idx.vectorCount == 3 && idx.e > 0);
        } catch (AssertionError ae) {
            throw ae;
        }

        // ---------------------------------------------------------------- 2. entity extraction / mentions
        List<Mention> em = EntityExtractor.extractPassage(
                "I graduated with a degree in Business Administration from the University of Toronto in 2019.", 32);
        Map<String, Mention> emMap = new LinkedHashMap<>();
        for (Mention m : em) emMap.put(m.name, m);
        check("entity_proper_phrase", emMap.containsKey("business administration") && emMap.get("business administration").type.equals("proper"));
        check("entity_proper_single", emMap.containsKey("toronto") && emMap.get("toronto").type.equals("proper"));
        check("entity_term_stem", emMap.containsKey(GraphText.stem("graduated")) && emMap.containsKey(GraphText.stem("degree"))
                && GraphText.stem("graduated").equals(GraphText.stem("graduate")));
        List<Mention> qm = EntityExtractor.extractQuery("What degree did I graduate with?", 32);
        boolean qHasGraduat = false;
        for (Mention m : qm) if (m.name.equals("graduat")) qHasGraduat = true;
        check("entity_query_stem_matches_passage", qHasGraduat);
        boolean anyProperQuestionWord = false;
        for (Mention m : qm) if (m.name.equals("what")) anyProperQuestionWord = true;
        check("entity_question_word_not_proper", !anyProperQuestionWord);
        Path db2 = fresh(dir, "entities.db");
        try (SqliteGraphStore st = store(db2, hashCfg(), EmbeddingTable.hashedProvider(64))) {
            long id = st.addPassage(new Passage().content("I graduated with a degree in Business Administration from the University of Toronto in 2019.")
                    .session("s1").at(t0, t0));
            GraphIndex idx = st.loadIndex(TimeQuery.latest(t0 + 1));
            int ei = idx.entityOf("business administration");
            check("sqlite_entities_mentions_roundtrip", id > 0 && ei >= 0 && idx.entityTypes[ei].equals("proper")
                    && idx.docEntities[0].length == em.size() - countMissing(idx, em));
        }

        // ---------------------------------------------------------------- 3. PPR multi-hop
        Path db3 = fresh(dir, "ppr.db");
        try (SqliteGraphStore st = store(db3, hashCfg(), EmbeddingTable.hashedProvider(64));
             GraphMemory gm = new GraphMemory(st)) {
            long p1 = gm.remember(new Passage().content("Mira inherited a brass astrolabe named the Zephyr Key from her grandfather.")
                    .session("s1").turn(0).at(t0, t0));
            long p2 = gm.remember(new Passage().content("The Zephyr Key is kept in the observatory beneath the cedar floor.")
                    .session("s2").turn(0).at(t0 + day, t0 + day));
            long p3 = gm.remember(new Passage().content("The garden shed holds a wooden wheelbarrow and three clay pots.")
                    .session("s3").turn(0).at(t0 + 2 * day, t0 + 2 * day));
            long p4 = gm.remember(new Passage().content("Mira planted tulips near the eastern gate last spring.")
                    .session("s1").turn(1).at(t0 + 3 * day, t0 + 3 * day));
            GraphMemory.Options opt = new GraphMemory.Options();
            opt.now = t0 + 10 * day; opt.queryId = "q_ppr";
            GraphMemory.Result r = gm.search("Where is the astrolabe that Mira inherited kept?", opt);
            GraphIndex idx = r.trace.idx;
            int d1 = idx.docOf(p1), d2 = idx.docOf(p2), d3 = idx.docOf(p3);
            int r1 = r.trace.ppr.rankOf(d1), r2 = r.trace.ppr.rankOf(d2), r3 = r.trace.ppr.rankOf(d3);
            check("ppr_seeds_found", r.trace.pprSeedCount > 0 && r.trace.pprIterations > 0);
            check("ppr_two_hop_passage_ranked", r2 > 0 && r2 <= 2 && r.trace.ppr.scores[r2 - 1] > 0);
            check("ppr_two_hop_beats_unrelated", (r3 == -1 || r.trace.ppr.rankOf(d2) < r3) && r.trace.ppr.scores[r2 - 1] > 0);
            // determinism of PPR
            GraphMemory.Trace tA = gm.retrieve(idx, "Where is the astrolabe that Mira inherited kept?", "q_ppr", t0 + 10 * day, false);
            GraphMemory.Trace tB = gm.retrieve(idx, "Where is the astrolabe that Mira inherited kept?", "q_ppr", t0 + 10 * day, false);
            check("ppr_deterministic", Arrays.equals(tA.pprDocScores, tB.pprDocScores) && tA.pprIterations == tB.pprIterations);
            // direct PPR on bipartite graph: multi-hop score > direct distractor
            PPR.BipartiteGraph g = PPR.buildGraph(idx);
            double[] seeds = new double[idx.e];
            int seedEnt = idx.entityOf("mira");
            check("ppr_mira_entity_present", seedEnt >= 0);
            if (seedEnt >= 0) seeds[seedEnt] = 1.0;
            PPR.Result direct = PPR.run(g, seeds, new PPR.Config(0.5, 30, 1e-6));
            check("ppr_direct_bridge_passage", direct.docScores[d2] > direct.docScores[d3] && direct.docScores[d2] > 0
                    && direct.docScores[d4(idx, p4)] > 0);
            check("ppr_alpha_changes_diffusion", PPR.run(g, seeds, new PPR.Config(0.15, 30, 1e-6)).docScores[d2]
                    < direct.docScores[d2] + 1e-12);
        }

        // ---------------------------------------------------------------- 4. RRF behaviour
        double rrfA = RRF.score(new double[]{1.0, 1.0}, 60, 1, 1);
        check("rrf_formula", Math.abs(rrfA - 2.0 / 61.0) < 1e-12);
        RankedList l1 = new RankedList("l1", new int[]{0, 1, 2, 3}, new double[]{4, 3, 2, 1}, 4);
        RankedList l2 = new RankedList("l2", new int[]{3, 2, 1, 0}, new double[]{4, 3, 2, 1}, 4);
        RankedList fused = RRF.fuse("f", 4, Arrays.asList(l1, l2), new double[]{1, 1}, 60, 10);
        check("rrf_fusion_order_ties", fused.size == 4 && fused.docs[0] == 0 && fused.docs[1] == 3 && fused.docs[2] == 1 && fused.docs[3] == 2);
        RankedList la = new RankedList("a", new int[]{2, 0}, new double[]{1, 1}, 2);
        RankedList lb = new RankedList("b", new int[]{2, 1}, new double[]{1, 1}, 2);
        RankedList fused2 = RRF.fuse("f2", 3, Arrays.asList(la, lb), new double[]{1, 1}, 60, 10);
        check("rrf_fusion_consensus_first", fused2.docs[0] == 2 && fused2.docs[1] == 0 && fused2.docs[2] == 1
                && Math.abs(fused2.scores[0] - 2.0 / 61.0) < 1e-12);
        // rank-sum beats single-list equal score when k is small vs large (k sensitivity)
        int nK = 60;
        int[] ld1 = new int[]{0};
        int[] ld2 = new int[]{1};
        int[] ld3 = new int[nK];
        ld3[0] = 2;
        for (int i = 1; i < nK; i++) ld3[i] = 3 + i; // doc 1 is never in ld3 -> build another for multi-vote candidate
        // candidate B (doc 1) is rank 1 in list2 and rank 50 in list3 too
        int[] ld3b = new int[nK];
        int p = 0;
        for (int i = 3; i < 53 && p < 50; i++) ld3b[p++] = i;
        ld3b[p++] = 1;
        while (p < nK) ld3b[p++] = 60 + p;
        RankedList k1 = new RankedList("k1", ld1, new double[]{1}, 1);
        RankedList k2 = new RankedList("k2", ld2, new double[]{1}, 1);
        RankedList k3 = new RankedList("k3", ld3b, new double[]{1}, nK);
        RankedList fs = RRF.fuse("small k", 300, Arrays.asList(k1, k2, k3), new double[]{1.2, 1.0, 1.0}, 1, 5);
        RankedList fl = RRF.fuse("large k", 300, Arrays.asList(k1, k2, k3), new double[]{1.2, 1.0, 1.0}, 100, 5);
        check("rrf_k_variant_changes_order", fs.docs[0] == 0 && fl.docs[0] == 1);

        // ---------------------------------------------------------------- 5. bi-temporal update / as-of / as-known-at
        Path db5 = fresh(dir, "temporal.db");
        long t1 = t0;
        long t2 = t0 + 10 * day;
        long t3 = t0 + 20 * day;
        try (SqliteGraphStore st = store(db5, hashCfg(), EmbeddingTable.hashedProvider(64));
             GraphMemory gm = new GraphMemory(st, st.config())) {
            st.beginBatch();
            long oldId = gm.remember(new Passage().content("My favorite drink is oldvalue nine.").slot("pref:drink")
                    .session("s1").at(t1, t1).validFrom(t1));
            long newId = gm.rememberUpdate(new Passage().content("Update: my current favorite drink is newvalue nine.").slot("pref:drink")
                    .session("s2").at(t2, t2).validFrom(t2), oldId);
            st.endBatch();
            Passage oldP = st.getPassage(oldId);
            Passage newP = st.getPassage(newId);
            check("temporal_no_hard_delete", st.countAllPassages() == 2 && oldP != null && oldP.content.contains("oldvalue")
                    && oldP.deletedAt == null);
            check("temporal_supersede_columns", oldP.validTo != null && oldP.validTo == t2
                    && oldP.invalidatedAt != null && oldP.invalidatedAt == t2
                    && oldP.expiredAt != null && oldP.expiredAt == t2
                    && oldP.supersededBy != null && oldP.supersededBy == newId);
            List<Passage> latest = st.queryPassages(TimeQuery.latest(t3));
            check("temporal_latest_only_new", latest.size() == 1 && latest.get(0).id == newId);
            List<Passage> asOfOld = st.queryPassages(TimeQuery.asOfEventTime(t1 + 5 * day));
            check("temporal_asof_event_time_old", asOfOld.size() == 1 && asOfOld.get(0).id == oldId && asOfOld.get(0).content.contains("oldvalue"));
            List<Passage> asOfNew = st.queryPassages(TimeQuery.asOfEventTime(t2 + 5 * day));
            check("temporal_asof_event_time_new", asOfNew.size() == 1 && asOfNew.get(0).id == newId);
            List<Passage> beforeCorrection = st.queryPassages(TimeQuery.asKnownAt(t2 - 1));
            check("temporal_asknown_hides_later_correction", beforeCorrection.size() == 1 && beforeCorrection.get(0).id == oldId);
            List<Passage> afterCorrection = st.queryPassages(TimeQuery.asKnownAt(t2 + 1));
            check("temporal_asknown_after_correction_new", afterCorrection.size() == 1 && afterCorrection.get(0).id == newId);
            List<Passage> bt1 = st.queryPassages(TimeQuery.asOf(t1 + 5 * day, t2 - 1));
            List<Passage> bt2 = st.queryPassages(TimeQuery.asOf(t1 + 5 * day, t2 + 1));
            List<Passage> bt3 = st.queryPassages(TimeQuery.asOf(t2 + 5 * day, t2 - 1));
            check("temporal_bitemporal_points", bt1.size() == 1 && bt1.get(0).id == oldId && bt2.isEmpty() && bt3.isEmpty());
            List<Passage> hist = st.queryPassages(TimeQuery.history());
            check("temporal_history_keeps_both", hist.size() == 2 && hist.get(0).id == oldId && hist.get(1).id == newId);
            // retrieval through bi-temporal filters: stale-only == 0 in latest mode
            long now = t3;
            GraphIndex idxLatest = st.loadIndex(TimeQuery.latest(now));
            GraphIndex idxAsOfOld = st.loadIndex(TimeQuery.asOfEventTime(t1 + 5 * day));
            GraphMemory.Trace tLatest = gm.retrieve(idxLatest, "favorite drink oldvalue nine", "q_t", now, true);
            GraphMemory.Trace tOld = gm.retrieve(idxAsOfOld, "favorite drink oldvalue nine", "q_t", now, true);
            check("temporal_retrieval_stale_excluded_latest", idxLatest.n == 1 && idxLatest.passageId[0] == newId
                    && !containsPassage(tLatest.fused, idxLatest, oldId) && containsPassage(tLatest.fused, idxLatest, newId));
            check("temporal_retrieval_asof_returns_old", idxAsOfOld.n == 1 && idxAsOfOld.passageId[0] == oldId
                    && containsPassage(tOld.fused, idxAsOfOld, oldId));
        }

        // ---------------------------------------------------------------- 6. update chain + rollback + invalidate + delete tombstone
        Path db6 = fresh(dir, "chain.db");
        try (SqliteGraphStore st = store(db6, hashCfg(), EmbeddingTable.hashedProvider(64));
             GraphMemory gm = new GraphMemory(st, st.config())) {
            st.beginBatch();
            long p0 = gm.remember(new Passage().content("The lab code name is alpha one.").session("s1").at(t1, t1));
            long p1 = gm.rememberUpdate(new Passage().content("The lab code name is beta two.").session("s2").at(t2, t2), p0);
            long p2 = gm.rememberUpdate(new Passage().content("The lab code name is gamma three.").session("s3").at(t3, t3), p1);
            st.endBatch();
            check("chain_latest_newest", ids(st.queryPassages(TimeQuery.latest(t3 + day))).equals(List.of(p2)));
            check("chain_asof_middle", ids(st.queryPassages(TimeQuery.asOfEventTime(t2 + 5 * day))).equals(List.of(p1)));
            check("chain_asof_oldest", ids(st.queryPassages(TimeQuery.asOfEventTime(t1 + 5 * day))).equals(List.of(p0)));
            check("chain_history_three", st.queryPassages(TimeQuery.history()).size() == 3);
            // invalidate p2 at t3+10d: latest hides it but history keeps it
            long tInv = t3 + 10 * day;
            check("chain_invalidate_ok", st.invalidatePassage(p2, tInv));
            check("chain_invalidated_latest_hidden", st.queryPassages(TimeQuery.latest(tInv + 5)).isEmpty());
            check("chain_invalidated_history_visible", st.queryPassages(TimeQuery.history()).size() == 3);
            check("chain_invalidated_knownat_before_visible", ids(st.queryPassages(TimeQuery.asKnownAt(tInv - 1))).equals(List.of(p2)));
            // rollback update p2 -> restores p1, tombstones p2
            long tRb = tInv + day;
            check("chain_rollback_true", st.rollbackUpdate(p2, tRb));
            Passage p1After = st.getPassage(p1), p2After = st.getPassage(p2);
            check("chain_rollback_restores_old", ids(st.queryPassages(TimeQuery.latest(tRb + 5))).equals(List.of(p1))
                    && p1After.validTo == null && p1After.invalidatedAt == null && p1After.supersededBy == null);
            check("chain_rollback_tombstones_new", p2After != null && p2After.deletedAt != null && p2After.deletedAt == tRb
                    && !ids(st.queryPassages(TimeQuery.history())).contains(p2)
                    && st.queryPassages(TimeQuery.history()).size() == 2);
            check("chain_rollback_keeps_row", st.countAllPassages() == 3 && p2After.content.contains("gamma three"));
            // delete tombstone on p1
            long tDel = tRb + 5;
            check("delete_tombstone_ok", st.deletePassage(p1, tDel));
            check("delete_tombstone_excluded_latest", st.queryPassages(TimeQuery.latest(tDel + 1)).isEmpty());
            check("delete_tombstone_excluded_history", st.queryPassages(TimeQuery.history()).isEmpty()
                    || ids(st.queryPassages(TimeQuery.history())).equals(List.of(p0)));
            check("delete_row_history_intact_get", st.getPassage(p1).deletedAt != null && st.getPassage(p1).content.contains("beta two"));
            List<Passage> withDeleted = st.queryPassages(TimeQuery.history().includeDeleted(true));
            check("delete_include_deleted_flag", withDeleted.size() == 3);
            check("delete_second_time_false", !st.deletePassage(p1, tDel + 2));
            check("temporal_events_logged", st.temporalEvents().size() >= 6);
        }

        // ---------------------------------------------------------------- 7. edges with provenance + temporal
        Path db7 = fresh(dir, "edges.db");
        try (SqliteGraphStore st = store(db7, hashCfg(), EmbeddingTable.hashedProvider(64))) {
            long pas = st.addPassage(new Passage().content("Elena Vargas visited the Silver Coast observatory and met Tomas Reid there.")
                    .session("s1").at(t1, t1));
            List<Edge> auto = st.queryEdges(TimeQuery.latest(t1 + 1));
            boolean hasCoOccur = false, hasProvenance = false;
            for (Edge e : auto) {
                if (e.relation.equals("co_occurs")) {
                    hasCoOccur = true;
                    if (e.passageId == pas && e.sessionId.equals("s1")) hasProvenance = true;
                }
            }
            check("edges_cooccurrence_with_provenance", hasCoOccur && hasProvenance);
            long e1 = st.addEdge(new Edge("mira", "owns", "zephyr key").provenance(pas, "s1").at(t1, t1).weight(1.0));
            long e2 = st.addUpdateEdge(new Edge("mira", "owns", "zephyr key").provenance(pas, "s2").at(t2, t2).weight(1.0), e1);
            List<Edge> eLatest = st.queryEdges(TimeQuery.latest(t2 + day));
            boolean latestHasE2 = false, latestHasE1 = false;
            for (Edge e : eLatest) { if (e.id == e2) latestHasE2 = true; if (e.id == e1) latestHasE1 = true; }
            check("edge_latest_only_new", latestHasE2 && !latestHasE1);
            Edge oldE = st.getEdge(e1);
            check("edge_supersede_not_deleted", oldE != null && oldE.invalidatedAt == t2 && oldE.supersededBy == e2 && oldE.deletedAt == null);
            boolean histHasBoth = false;
            List<Edge> eHist = st.queryEdges(TimeQuery.history());
            boolean h1 = false, h2 = false;
            for (Edge e : eHist) { if (e.id == e1) h1 = true; if (e.id == e2) h2 = true; }
            histHasBoth = h1 && h2;
            check("edge_history_both", histHasBoth && st.queryEdges(TimeQuery.asOfEventTime(t1 + 5 * day)).stream().anyMatch(e -> e.id == e1));
            boolean rb = st.rollbackEdgeUpdate(e2, t3);
            List<Edge> eAfter = st.queryEdges(TimeQuery.latest(t3 + 1));
            boolean hasE1 = false, hasE2 = false;
            for (Edge e : eAfter) { if (e.id == e1) hasE1 = true; if (e.id == e2) hasE2 = true; }
            check("edge_rollback_restores_old", rb && hasE1 && !hasE2 && st.getEdge(e2).deletedAt == t3);
        }

        // ---------------------------------------------------------------- 8. dense cosine with precomputed vectors (text + base64 TSV, in-memory + lazy)
        Path embFile = dir.resolve("embeddings_test.tsv");
        Map<String, float[]> rows = new LinkedHashMap<>();
        rows.put("d1", new float[]{1, 0, 0, 0});
        rows.put("d2", new float[]{0, 1, 0, 0});
        rows.put("d3", new float[]{0, 0, 1, 0});
        rows.put("q1", new float[]{0, 0, 1, 0});
        StringBuilder tsv = new StringBuilder("# test embeddings\n");
        tsv.append(EmbeddingTable.formatRowText("d1", rows.get("d1"))).append('\n');
        tsv.append(EmbeddingTable.formatRowBase64("d2", rows.get("d2"))).append('\n');
        tsv.append(EmbeddingTable.formatRowText("d3", rows.get("d3"))).append('\n');
        tsv.append(EmbeddingTable.formatRowBase64("q1", rows.get("q1"))).append('\n');
        Files.writeString(embFile, tsv.toString(), StandardCharsets.UTF_8);
        EmbeddingTable.MemSource mem = EmbeddingTable.loadTsv(embFile);
        check("embedding_tsv_text_and_base64", mem.size() == 4 && mem.dim() == 4
                && Math.abs(EmbeddingTable.cosine(mem.get("d3"), mem.get("q1")) - 1.0) < 1e-6
                && mem.get("d1")[0] == 1f && mem.get("d2")[1] == 1f);
        try (EmbeddingTable.LazySource lazy = EmbeddingTable.openLazy(embFile)) {
            check("embedding_lazy_matches_memory", lazy.size() == 4 && lazy.dim() == 4
                    && Math.abs(lazy.get("d2")[1] - 1.0) < 1e-6 && lazy.get("missing") == null);
        }
        EmbeddingTable.Provider extProv = EmbeddingTable.externalProvider(mem, 4, "test_external_tsv");
        Path db8 = fresh(dir, "dense.db");
        try (SqliteGraphStore st = store(db8, hashCfg(), extProv); GraphMemory gm = new GraphMemory(st, st.config())) {
            st.beginBatch();
            long d1 = st.addPassage(new Passage().externalId("d1").content("alpha beta gamma").session("s1").at(t0, t0));
            long d2 = st.addPassage(new Passage().externalId("d2").content("delta epsilon zeta").session("s1").at(t0, t0));
            long d3 = st.addPassage(new Passage().externalId("d3").content("eta theta iota").session("s1").at(t0, t0));
            st.endBatch();
            GraphMemory.Options opt = new GraphMemory.Options();
            opt.now = t0 + day; opt.queryId = "q1";
            GraphMemory.Result res = gm.search("omega", opt);
            GraphIndex idx = res.trace.idx;
            check("dense_cosine_precomputed_top", res.trace.dense.size > 0 && res.trace.dense.docs[0] == idx.docOf(d3)
                    && Math.abs(res.trace.dense.scores[0] - 1.0) < 1e-5);
            check("dense_lexical_disjoint_bm25_empty", res.trace.bm25.size == 0);
            check("dense_flows_into_rrf", res.trace.variants.get(GraphMemory.V_BM25_DENSE_PPR).docs[0] == idx.docOf(d3));
            check("dense_other_orthogonal", res.trace.dense.scoreAt(1) < 1e-6 && res.trace.dense.scoreAt(2) < 1e-6);
            // vector storage roundtrip: reopen and verify dense still works
            GraphIndex idx2 = st.loadIndex(TimeQuery.latest(t0 + day));
            check("dense_sqlite_blob_roundtrip", idx2.vectorCount == 3 && idx2.vectorDim == 4
                    && Math.abs(EmbeddingTable.cosine(idx2.docVectors[idx2.docOf(d3)], mem.get("q1")) - 1.0) < 1e-6);
            // fallback counted when an external id is absent
            extProv.resetFallbackCount();
            float[] fb = extProv.embedQuery("missing_query", "omega");
            check("external_embedding_fallback_hash", fb.length == 4 && extProv.fallbackCount() == 1);
            // quantized i8 blob storage roundtrip
            GraphConfig qcfg = hashCfg();
            qcfg.quantizeEmbeddings = true;
            Path db8q = fresh(dir, "dense_i8.db");
            try (SqliteGraphStore sq = store(db8q, qcfg, extProv)) {
                sq.addPassage(new Passage().externalId("d3").content("eta theta iota").session("s1").at(t0, t0));
                GraphIndex iq = sq.loadIndex(TimeQuery.latest(t0 + day));
                check("embedding_i8_storage", iq.vectorCount == 1 && iq.docVectors[0] != null
                        && Math.abs(EmbeddingTable.cosine(iq.docVectors[0], mem.get("d3")) - 1.0) < 1e-3);
            }
        }
        // pure i8 codec
        float[] vec = {0.8f, -0.3f, 0.1f, 0.5f};
        float[] rec = EmbeddingTable.decodeI8(EmbeddingTable.encodeI8(vec), 4);
        check("embedding_i8_codec", EmbeddingTable.cosine(EmbeddingTable.normalize(vec), EmbeddingTable.normalize(rec)) > 0.999);
        // hash embedding determinism + similarity sanity
        float[] h1 = EmbeddingTable.hashEmbed("the telescope is stored in the attic", 128);
        float[] h2 = EmbeddingTable.hashEmbed("the telescope is stored in the attic", 128);
        float[] h3 = EmbeddingTable.hashEmbed("lemon cake recipe for the neighbor", 128);
        check("hash_embedding_deterministic_similar", Arrays.equals(h1, h2) && EmbeddingTable.cosine(h1, h2) > 0.999
                && EmbeddingTable.cosine(h1, h3) < 0.4);

        // ---------------------------------------------------------------- 9. learned predictor save/load + determinism
        List<FeatureVector> xs = new ArrayList<>();
        boolean[] ys = new boolean[40];
        long seed = 42;
        for (int i = 0; i < 40; i++) {
            seed = seed * 6364136223846793005L + 1442695040888963407L;
            double noise = ((seed >>> 33) / (double) (1L << 31)) - 0.5;
            boolean pos = i < 20;
            FeatureVector fv = new FeatureVector();
            double s = pos ? 1.0 : 0.0;
            fv.set("focus_cov_w_top1", pos ? 0.95 + 0.05 * noise : 0.25 + 0.1 * noise);
            fv.set("focus_cov_w_top10", pos ? 0.98 + 0.02 * noise : 0.55 + 0.1 * noise);
            fv.set("oov_idf_frac", pos ? 0.02 : 0.45 + 0.1 * noise);
            fv.set("best_sent_ans_cov_top5", pos ? 0.9 + 0.05 * noise : 0.3 + 0.2 * noise);
            fv.set("bm25_top1", pos ? 4.0 + noise : 0.5 + 0.3 * noise);
            fv.set("rrf_top1", pos ? 0.035 + 0.002 * noise : 0.012 + 0.003 * noise);
            fv.set("entity_overlap_top1", pos ? 0.75 + 0.1 * noise : 0.2 + 0.1 * noise);
            fv.set("top1_full_focus", s);
            xs.add(fv);
            ys[i] = pos;
        }
        RelevancePredictor.TrainResult tr1 = RelevancePredictor.train(xs, ys, 0.1, 0.5, 600);
        RelevancePredictor.TrainResult tr2 = RelevancePredictor.train(xs, ys, 0.1, 0.5, 600);
        RelevancePredictor model = tr1.model;
        check("predictor_train_deterministic", Arrays.equals(model.weights, tr2.model.weights)
                && Math.abs(model.bias - tr2.model.bias) < 1e-15 && model.threshold == tr2.model.threshold);
        check("predictor_train_separable", tr1.trainAccuracy >= 0.95 && tr1.trainBalancedAccuracy >= 0.95
                && model.threshold > 0.05 && model.threshold < 0.95);
        double pBefore = model.probability(xs.get(0));
        float[] proba = new float[3];
        Path modelPath = dir.resolve("predictor.json");
        model.save(modelPath);
        RelevancePredictor loaded = RelevancePredictor.load(modelPath);
        double pAfter = loaded.probability(xs.get(0));
        check("predictor_save_load_same_probability", Math.abs(pBefore - pAfter) < 1e-12 && loaded.features.size() == FeatureVector.NAMES.length);
        boolean sameLabels = true;
        for (int i = 0; i < 40; i++) if (model.abstain(xs.get(i)) != loaded.abstain(xs.get(i))) sameLabels = false;
        check("predictor_save_load_same_decisions", sameLabels && !loaded.abstain(xs.get(0)) && loaded.abstain(xs.get(30)));

        // ---------------------------------------------------------------- 10. fixed gate mirroring Stage3Verifier
        FixedGate gate = new FixedGate();
        FeatureVector g1 = new FeatureVector();
        g1.set("rrf_top1", 0.03); g1.set("focus_total", 3); g1.set("focus_cov_w_top10", 0.2); g1.set("focus_cov_w_top1", 0.05);
        check("fixed_gate_focus_cov_top10", "insufficient_focus_coverage".equals(gate.decide(g1)));
        FeatureVector g2 = new FeatureVector();
        g2.set("rrf_top1", 0.03); g2.set("focus_total", 3); g2.set("focus_cov_w_top10", 0.7); g2.set("focus_cov_w_top1", 0.5);
        g2.set("oov_idf_frac", 0.6); g2.set("best_sent_ans_cov_top5", 0.5);
        check("fixed_gate_missing_anchor", "missing_focus_anchor".equals(gate.decide(g2)));
        FeatureVector g3 = new FeatureVector();
        g3.set("rrf_top1", 0.03); g3.set("focus_total", 3); g3.set("focus_cov_w_top10", 1.0); g3.set("focus_cov_w_top1", 1.0);
        g3.set("best_sent_ans_cov_top5", 0.1);
        check("fixed_gate_sentence_evidence", "insufficient_sentence_evidence".equals(gate.decide(g3)));
        FeatureVector g4 = new FeatureVector();
        g4.set("rrf_top1", 0.03); g4.set("focus_total", 3); g4.set("focus_cov_w_top10", 1.0); g4.set("focus_cov_w_top1", 1.0);
        g4.set("best_sent_ans_cov_top5", 0.8);
        check("fixed_gate_grounded_accepts", gate.decide(g4) == null);
        FeatureVector g5 = new FeatureVector();
        g5.set("rrf_top1", 0.0);
        check("fixed_gate_low_relevance", "low_relevance".equals(gate.decide(g5)));

        // ---------------------------------------------------------------- 11. end-to-end abstention + session aggregation
        Path db11 = fresh(dir, "sessions.db");
        try (SqliteGraphStore st = store(db11, hashCfg(), EmbeddingTable.hashedProvider(64));
             GraphMemory gm = new GraphMemory(st, st.config())) {
            st.beginBatch();
            gm.remember(new Passage().content("The pineapple upside down cake needs brown sugar and butter.").session("s1").turn(0).at(t0, t0));
            gm.remember(new Passage().content("Bake the pineapple upside down cake at 350 degrees for 45 minutes.").session("s1").turn(1).at(t0 + 1000, t0 + 1000));
            gm.remember(new Passage().content("A pineapple upside down cake is best served warm with cream.").session("s1").turn(2).at(t0 + 2000, t0 + 2000));
            gm.remember(new Passage().content("Pineapple farming in Costa Rica exports fruit worldwide.").session("s2").turn(0).at(t0 + day, t0 + day));
            gm.remember(new Passage().content("My telescope is stored in the attic beside the blue lantern.").session("s3").turn(0).at(t0 + 2 * day, t0 + 2 * day));
            st.endBatch();
            GraphMemory.Options opt = new GraphMemory.Options();
            opt.now = t0 + 5 * day; opt.queryId = "q_session"; opt.allVariants = true;
            GraphMemory.Result r = gm.search("How long do I bake the pineapple upside down cake?", opt);
            FeatureVector fv = r.trace.features;
            check("session_features_computed", fv.get("sess_index_sessions") == 3 && fv.get("sess_distinct_top10") >= 2
                    && fv.get("sess_top1_count") >= 1 && fv.get("sess_top_session_frac") > 0);
            // top1 should come from the s1 cooking session (3 passages about the cake)
            check("session_top1_from_cooking_session", r.trace.idx.sessionId[r.trace.fused.docs[0]].equals("s1"));
            check("answer_type_cue_duration", fv.get("needs_answer_type") == 1.0 && fv.get("answer_type_top1") == 1.0);
            // OOV query should be rejected by the Stage3-style fixed gate
            GraphMemory.Result abs = gm.search("What is the name of my nonexistent zygomorphic platypus token?", opt);
            check("end_to_end_oov_fixed_gate_abstains", abs.fixedGateAbstain && abs.fixedGateReason != null
                    && abs.trace.features.get("oov_count") >= 2 && abs.trace.features.get("oov_idf_frac") > 0.5);
            // learned gate wiring
            opt.gateMode = "learned"; opt.predictor = loaded;
            GraphMemory.Result lr = gm.search("How long do I bake the pineapple upside down cake?", opt);
            check("learned_gate_wiring", !Double.isNaN(lr.predictorProbability) && lr.trace.variants.containsKey(GraphMemory.V_RECENCY)
                    && lr.trace.variants.containsKey(GraphMemory.V_K10) && lr.trace.variants.containsKey(GraphMemory.V_K100));
        }

        // ---------------------------------------------------------------- 12. auto supersede by slot key
        Path db12 = fresh(dir, "autoslot.db");
        GraphConfig slotCfg = hashCfg();
        slotCfg.autoSupersedeBySlot = true;
        try (SqliteGraphStore st = store(db12, slotCfg, EmbeddingTable.hashedProvider(64))) {
            long a = st.addPassage(new Passage().content("My car color is crimson red.").slot("car:color").session("s1").at(t1, t1));
            long b = st.addPassage(new Passage().content("Update: my car color is ocean blue.").slot("car:color").session("s2").at(t2, t2));
            Passage oldA = st.getPassage(a), newB = st.getPassage(b);
            check("slot_auto_supersede", oldA.supersededBy != null && oldA.supersededBy == b && oldA.validTo == t2
                    && newB.deletedAt == null);
            check("slot_latest_only_new", ids(st.queryPassages(TimeQuery.latest(t2 + day))).equals(List.of(b)));
        }

        System.out.println("== GRAPH MEMORY TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) {
            for (String f : failures) System.out.println("  failed: " + f);
            System.exit(1);
        }
    }

    private static int d4(GraphIndex idx, long passageId) {
        return idx.docOf(passageId);
    }

    private static boolean containsPassage(RankedList l, GraphIndex idx, long passageId) {
        int d = idx.docOf(passageId);
        return d >= 0 && l.rankOf(d) > 0;
    }

    private static List<Long> ids(List<Passage> ps) {
        List<Long> out = new ArrayList<>();
        for (Passage p : ps) out.add(p.id);
        return out;
    }

    private static int countMissing(GraphIndex idx, List<Mention> mentions) {
        int n = 0;
        for (Mention m : mentions) if (idx.entityOf(m.name) < 0) n++;
        return n;
    }
}
