package dev.engawa.episodic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Synthetic benchmark runner.
 *
 * Usage:
 *   java ... dev.engawa.episodic.SyntheticBenchmark --variant full --seeds 42,101 --sizes 10000,100000 \
 *        --store sqlite --out <dir> --work <temp dir>
 *
 * Variants: full, baseline (Phase 9 flat archive B0), hot_only, no_salient, no_counter_scope, no_slot,
 * no_merge, no_abstention, no_mentions, all_hot.
 */
public final class SyntheticBenchmark {
    static final long DAY = EpisodicMemoryEngine.DAY_MS;
    static final long T0 = SyntheticGenerator.T0;

    static final class Args {
        String variant = "full";
        List<Integer> seeds = new ArrayList<>(List.of(42));
        List<Integer> sizes = new ArrayList<>(List.of(10000));
        String store = "sqlite";
        Path out = Path.of("results");
        Path work = Path.of(System.getProperty("java.io.tmpdir"));
        boolean skipReopen = false;
    }

    public static void main(String[] argv) throws Exception {
        Args a = parse(argv);
        Files.createDirectories(a.out); Files.createDirectories(a.work);
        List<Object> summaries = new ArrayList<>();
        for (int seed : a.seeds) {
            for (int size : a.sizes) {
                System.out.println("== " + a.variant + " seed=" + seed + " size=" + size + " store=" + a.store + " ==");
                Map<String, Object> result = run(a.variant, seed, size, a.store, a.work, a.skipReopen);
                Path outFile = a.out.resolve("synthetic_" + a.variant + "_s" + seed + "_n" + size + ".json");
                BenchUtil.write(outFile, Json.stringify(result));
                summaries.add(result);
                @SuppressWarnings("unchecked")
                Map<String, Object> finalH = (Map<String, Object>) ((Map<String, Object>) result.get("horizons")).get("730");
                @SuppressWarnings("unchecked")
                Map<String, Object> om = (Map<String, Object>) ((Map<String, Object>) finalH.get("metrics")).get("overall");
                System.out.println("  written " + outFile + " | d730 importantRecall@10=" + ((Map<?, ?>) ((Map<?, ?>) ((Map<?, ?>) finalH.get("metrics")).get("important")).get("all")).get("recall@10")
                        + " falseMemory=" + om.get("false_memory_rate") + " stale=" + om.get("stale_adoption_rate")
                        + " deletedReappear=" + om.get("deleted_reappearance_count") + " p95=" + ((Map<?, ?>) om.get("recall_latency")).get("p95_ms"));
            }
        }
        // combined file for this invocation
        String name = a.variant + "_" + String.join("-", a.seeds.stream().map(String::valueOf).toList()) + "_sizes_" + String.join("-", a.sizes.stream().map(String::valueOf).toList());
        BenchUtil.write(a.out.resolve("synthetic_batch_" + name + ".json"), Json.stringify(Json.obj("variant", a.variant, "store", a.store, "runs", summaries)));
    }

    static Args parse(String[] argv) {
        Args a = new Args();
        for (int i = 0; i < argv.length; i++) {
            String k = argv[i];
            if (i + 1 >= argv.length && !k.equals("--skip-reopen")) break;
            switch (k) {
                case "--variant" -> a.variant = argv[++i];
                case "--seeds" -> { a.seeds.clear(); for (String s : argv[++i].split(",")) a.seeds.add(Integer.parseInt(s.strip())); }
                case "--sizes" -> { a.sizes.clear(); for (String s : argv[++i].split(",")) a.sizes.add(Integer.parseInt(s.strip())); }
                case "--store" -> a.store = argv[++i];
                case "--out" -> a.out = Path.of(argv[++i]);
                case "--work" -> a.work = Path.of(argv[++i]);
                case "--skip-reopen" -> a.skipReopen = true;
                default -> throw new IllegalArgumentException("Unknown arg " + k);
            }
        }
        return a;
    }

    static EngineConfig configFor(String variant) {
        EngineConfig c = new EngineConfig();
        BenchUtil.applySystemOverrides(c);
        switch (variant) {
            case "full", "baseline" -> {}
            case "hot_only" -> c.enableRehydration = false;
            case "no_salient" -> c.enableSalient = false;
            case "no_counter_scope" -> { c.enableCounterConstraint = false; c.enableScopeGuard = false; }
            case "no_slot" -> { c.enableSlotSupersede = false; c.enableConsolidation = false; }
            case "no_merge" -> c.enableConsolidation = false;
            case "no_abstention" -> c.enableAbstention = false;
            case "no_mentions" -> c.enableMentionControl = false;
            case "all_hot" -> c.enableTiering = false;
            default -> throw new IllegalArgumentException("unknown variant " + variant);
        }
        return c;
    }

    static boolean variantAllowed(String variant) {
        return Set.of("full", "baseline", "hot_only", "no_salient", "no_counter_scope", "no_slot", "no_merge",
                "no_abstention", "no_mentions", "all_hot").contains(variant);
    }

    // ------------------------------------------------------------------ one run (seed,size)

    static Map<String, Object> run(String variant, int seed, int size, String storeKind, Path workDir, boolean skipReopen) throws Exception {
        if (!variantAllowed(variant)) throw new IllegalArgumentException("unknown variant " + variant);
        boolean baseline = variant.equals("baseline");
        EngineConfig cfg = configFor(variant);
        long buildStart = System.nanoTime();
        SyntheticGenerator.World world = SyntheticGenerator.build(seed, size);
        long buildMs = (System.nanoTime() - buildStart) / 1_000_000L;

        boolean sqlite = !baseline && storeKind.equals("sqlite");
        Path dbPath = workDir.resolve("bench_" + variant + "_s" + seed + "_n" + size + ".db");
        deleteDb(dbPath);
        MemoryStore store = baseline ? null : (sqlite ? new JdbcSqliteStore(dbPath) : new InMemoryStore());
        EpisodicMemoryEngine engine = baseline ? null : new EpisodicMemoryEngine(store, cfg);
        BaselineFlatArchive base = baseline ? new BaselineFlatArchive() : null;

        Map<String, Long> keyToId = new HashMap<>();
        Map<String, Long> slotCurrent = new HashMap<>();
        Set<Long> allIds = new HashSet<>();
        Set<Long> deletedIds = new HashSet<>();
        Set<Long> retractedIds = new HashSet<>();
        Set<Long> supersededIds = new HashSet<>();
        List<String> deletedMarkers = new ArrayList<>(world.deletedMarkers.values());
        Set<String> deletedMarkerSet = new HashSet<>(deletedMarkers);
        List<String> deletedKeys = new ArrayList<>(world.deletedMarkers.keySet());

        long ingestStart = System.nanoTime();
        int eventIndex = 0;
        int eventsIngested = 0;
        int maxHorizon = 730;
        Map<String, Object> horizonsOut = new LinkedHashMap<>();
        long totalQueries = 0;
        long errors = 0;
        List<String> errorSamples = new ArrayList<>();
        Path finalDbPath = dbPath;

        if (!baseline) engine.beginBatch();
        long ingestCumulativeNanos = 0;
        for (int h : SyntheticGenerator.HORIZONS) {
            long H = T0 + h * DAY;
            long hStart = System.nanoTime();
            while (eventIndex < world.events.size() && world.events.get(eventIndex).at <= H) {
                SyntheticGenerator.EventSpec ev = world.events.get(eventIndex++);
                try {
                    if (baseline) applyBaseline(base, ev, keyToId, slotCurrent, deletedIds, retractedIds, supersededIds);
                    else applyEngine(engine, ev, keyToId, slotCurrent, deletedIds, retractedIds, supersededIds);
                } catch (RuntimeException ex) {
                    errors++;
                    if (errorSamples.size() < 10) errorSamples.add("ingest " + ev.op + " " + ev.key + ": " + ex);
                }
                eventsIngested++;
            }
            if (!baseline) {
                engine.endBatch(H);
                engine.beginBatch();
            } else {
                base.flushBlob();
            }
            long ingestNow = System.nanoTime() - hStart;
            ingestCumulativeNanos += ingestNow;

            List<String> activeMarkers = new ArrayList<>();
            for (String dk : deletedKeys) {
                Long dt = world.unavailableAt.get(dk);
                if (dt != null && dt < H) activeMarkers.add(world.deletedMarkers.get(dk));
            }
            List<SyntheticGenerator.QuerySpec> queries = world.queriesFor(h);
            Metric m = new Metric();
            long qStart = System.nanoTime();
            for (SyntheticGenerator.QuerySpec q : queries) {
                try {
                    if (baseline) evalBaseline(base, q, H, keyToId, deletedIds, retractedIds, supersededIds, activeMarkers, Set.of(), m);
                    else evalEngine(engine, q, H, keyToId, deletedIds, retractedIds, supersededIds, activeMarkers, Set.of(), m);
                    totalQueries++;
                } catch (RuntimeException ex) {
                    errors++;
                    if (errorSamples.size() < 10) errorSamples.add("query " + q.id + " " + q.type + ": " + ex);
                }
            }
            long queryWallMs = (System.nanoTime() - qStart) / 1_000_000L;

            BenchUtil.gcHint();
            Map<String, Object> statsMap = baseline ? baselineStats(base) : engineStats(engine);
            Map<String, Object> hm = new LinkedHashMap<>();
            hm.put("horizon_day", h);
            hm.put("events_ingested_cumulative", eventsIngested);
            hm.put("queries", queries.size());
            hm.put("ingest_ms_this_horizon", (System.nanoTime() - hStart - (queryWallMs * 1_000_000L)) / 1_000_000L);
            hm.put("query_wall_ms", queryWallMs);
            hm.put("stats", statsMap);
            hm.put("metrics", m.toJson());
            horizonsOut.put(String.valueOf(h), hm);

            @SuppressWarnings("unchecked")
            Map<String, Object> overall = (Map<String, Object>) ((Map<String, Object>) m.toJson().get("overall"));
            System.out.println("  h=" + h + " events=" + eventsIngested + " queries=" + queries.size()
                    + " important=" + (m.hitIe + m.hitIs + m.hitIp) + "/" + (m.nIe + m.nIs + m.nIp)
                    + " falseMem=" + overall.get("false_memory_rate") + " stale=" + overall.get("stale_adoption_rate")
                    + " delRe=" + overall.get("deleted_reappearance_count")
                    + " p95=" + ((Map<?, ?>) overall.get("recall_latency")).get("p95_ms")
                    + " hot/cold=" + (baseline ? base.activeSize() + "/" + base.size() : engine.stats().hot + "/" + engine.stats().cold));
        }
        long ingestTotalMs = ingestCumulativeNanos / 1_000_000L;
        if (!baseline) engine.endBatch(T0 + 730 * DAY);

        // reopen check (SQLite full only, unless skipped)
        Map<String, Object> reopen = null;
        if (!baseline && sqlite && variant.equals("full") && !skipReopen) {
            long H = T0 + 730 * DAY;
            engine.close();
            EpisodicMemoryEngine e2 = new EpisodicMemoryEngine(new JdbcSqliteStore(finalDbPath), cfg);
            long[] lat = new long[0];
            int delRe = 0; int checked = 0;
            long t0 = System.nanoTime();
            for (SyntheticGenerator.QuerySpec q : world.queriesFor(730)) {
                if (q.type.equals("deleted_check")) {
                    RecallResult r = e2.recall(RecallQuery.of(q.text, H + 1000).scope(q.work, q.person, q.personId).limit(10));
                    checked++;
                    for (RecallHit hit : r.hits) if (isDeletedHit(hit.record.id, hit.record.text, deletedIds, deletedMarkers)) delRe++;
                }
            }
            List<Long> tmp = new ArrayList<>();
            int impN = 0, impHit = 0;
            for (SyntheticGenerator.QuerySpec q : world.queriesFor(730)) {
                if (q.type.equals("important_episodic") || q.type.equals("important_shared") || q.type.equals("important_person")) {
                    if (impN >= 80) break;
                    long ts = System.nanoTime();
                    RecallResult r = e2.recall(RecallQuery.of(q.text, H + 2000).scope(q.work, q.person, q.personId).limit(10));
                    tmp.add(System.nanoTime() - ts);
                    List<Long> gold = idsOf(q.goldKeys, keyToId);
                    if (r.ids().stream().anyMatch(gold::contains)) impHit++;
                    impN++;
                }
            }
            lat = tmp.stream().mapToLong(Long::longValue).toArray();
            reopen = new LinkedHashMap<>();
            reopen.put("deleted_check_queries", checked);
            reopen.put("deleted_reappearances", delRe);
            reopen.put("important_queries", impN);
            reopen.put("important_recall@10", RecallHit.round(impN == 0 ? 0 : (double) impHit / impN, 4));
            reopen.put("latency", BenchUtil.latencyJson(lat));
            reopen.put("stats", engineStats(e2));
            e2.close();
        } else if (!baseline) {
            engine.close();
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("variant", variant);
        result.put("seed", seed);
        result.put("size", size);
        result.put("store", baseline ? "n/a_in_memory" : storeKind);
        result.put("config", cfgJson(cfg));
        result.put("build_ms", buildMs);
        result.put("ingest_ms_cumulative", ingestTotalMs);
        result.put("total_events", world.events.size());
        result.put("total_queries", totalQueries);
        result.put("scripted_adds", world.scriptedAdds);
        result.put("filler_count", world.fillerCount);
        result.put("errors", errors);
        result.put("error_samples", errorSamples);
        result.put("horizons", horizonsOut);
        if (reopen != null) result.put("reopen", reopen);
        result.put("db_file_bytes_at_close", sqlite ? fileBytes(finalDbPath) : 0);
        if (sqlite) deleteDb(finalDbPath);
        return result;
    }

    static void deleteDb(Path dbPath) {
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Files.deleteIfExists(Path.of(dbPath + suffix)); } catch (Exception ignored) {}
        }
    }
    static long fileBytes(Path p) {
        long n = 0;
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Path x = Path.of(p + suffix); if (Files.exists(x)) n += Files.size(x); } catch (Exception ignored) {}
        }
        return n;
    }

    static Map<String, Object> cfgJson(EngineConfig c) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hotLimit", c.hotLimit); m.put("coldCandidateLimit", c.coldCandidateLimit); m.put("chunkSize", c.chunkSize);
        m.put("chunkCacheLimit", c.chunkCacheLimit); m.put("minRecallScore", c.minRecallScore);
        m.put("minSpontaneousScore", c.minSpontaneousScore); m.put("minCoverage", c.minCoverage);
        m.put("coldMaxDfRatio", c.coldMaxDfRatio); m.put("coldMaxDfFloor", c.coldMaxDfFloor);
        m.put("coldQueryTokenLimit", c.coldQueryTokenLimit); m.put("mergeJaccard", c.mergeJaccard);
        m.put("mentionCooldownMs", c.mentionCooldownMs); m.put("enableTiering", c.enableTiering);
        m.put("enableRehydration", c.enableRehydration); m.put("enableSalient", c.enableSalient);
        m.put("enableCounterConstraint", c.enableCounterConstraint); m.put("enableScopeGuard", c.enableScopeGuard);
        m.put("enableAbstention", c.enableAbstention); m.put("enableConsolidation", c.enableConsolidation);
        m.put("enableSlotSupersede", c.enableSlotSupersede); m.put("enableMentionControl", c.enableMentionControl);
        return m;
    }

    // ------------------------------------------------------------------ event application

    static void applyEngine(EpisodicMemoryEngine e, SyntheticGenerator.EventSpec ev, Map<String, Long> keyToId,
                            Map<String, Long> slotCurrent, Set<Long> deletedIds, Set<Long> retractedIds, Set<Long> supersededIds) {
        switch (ev.op) {
            case "add" -> {
                RememberResult r = e.remember(ev.req, ev.at);
                if (r.id > 0) keyToId.put(ev.key, r.id);
            }
            case "slot" -> {
                RememberResult r = e.remember(ev.req, ev.at);
                if (r.id > 0) {
                    keyToId.put(ev.key, r.id);
                    Long old = slotCurrent.put(ev.req.slotKey, r.id);
                    if (r.conflictRejected) { /* no slot ownership change */ }
                    if (r.supersededOld) for (Long sid : r.supersededIds) supersededIds.add(sid);
                    if (old != null && !r.confirmed) supersededIds.add(old);
                }
            }
            case "correct" -> {
                Long oldId = keyToId.get(ev.targetKey);
                if (oldId != null) {
                    RememberResult r = e.correct(oldId, ev.req, ev.at);
                    if (r.id > 0) keyToId.put(ev.key, r.id);
                    retractedIds.add(oldId);
                }
            }
            case "delete" -> {
                Long id = keyToId.get(ev.targetKey);
                if (id != null) { e.delete(id, ev.at); deletedIds.add(id); }
            }
            case "resolve_prediction" -> {
                Long pid = keyToId.get(ev.targetKey);
                if (pid != null) {
                    long derived = e.resolvePrediction(pid, ev.success, ev.resolution, ev.at);
                    if (derived > 0) keyToId.put(ev.key, derived);
                }
            }
            case "complete_promise" -> {
                Long pid = keyToId.get(ev.targetKey);
                if (pid != null) {
                    long derived = e.completePromise(pid, ev.success, ev.resolution, ev.at);
                    if (derived > 0) keyToId.put(ev.key, derived);
                }
            }
            case "resolve_unresolved" -> {
                Long uid = keyToId.get(ev.targetKey);
                if (uid != null) e.resolveUnresolved(uid, "RESOLVED", "会話で決着した", ev.at);
            }
            default -> throw new IllegalArgumentException("unknown event op " + ev.op);
        }
    }

    static BaselineFlatArchive.Item toBaselineItem(RememberRequest r, long at) {
        BaselineFlatArchive.Item it = new BaselineFlatArchive.Item();
        it.kind = switch (r.layer) {
            case EPISODIC, EMOTIONAL, SHARED_EXPERIENCE -> "episode";
            case SEMANTIC, PERSON -> "fact";
            case UNRESOLVED, PREDICTION -> "open";
            default -> "episode";
        };
        it.body = r.text == null ? "" : r.text.strip();
        it.source = switch (r.provenance) {
            case USER_STATED, USER_CONFIRMED -> "user";
            case AI_INFERRED -> "ai";
            case OBSERVED -> "observed";
            case IMPORTED -> "imported";
            default -> "user";
        };
        it.work = r.work == null ? "" : r.work;
        it.person = r.person == null ? "" : r.person;
        it.personId = r.personId == null ? "" : r.personId;
        it.updated = at; it.eventAt = at;
        it.weight = Math.max(1, Math.min(5, (r.importance + 10) / 20));
        it.confidence = r.confidence; it.importance = r.importance; it.emotion = r.emotion;
        it.slotKey = r.slotKey; it.slotValue = r.slotValue;
        return it;
    }

    static void applyBaseline(BaselineFlatArchive base, SyntheticGenerator.EventSpec ev, Map<String, Long> keyToId,
                              Map<String, Long> slotCurrent, Set<Long> deletedIds, Set<Long> retractedIds, Set<Long> supersededIds) {
        switch (ev.op) {
            case "add" -> {
                long id = base.add(toBaselineItem(ev.req, ev.at), ev.at);
                if (id > 0) keyToId.put(ev.key, id);
            }
            case "slot" -> {
                BaselineFlatArchive.Item it = toBaselineItem(ev.req, ev.at);
                long id = base.add(it, ev.at);
                if (id > 0) {
                    keyToId.put(ev.key, id);
                    Long old = slotCurrent.put(ev.req.slotKey, id);
                    if (old != null && old != id) { base.delete(old); supersededIds.add(old); }
                }
            }
            case "correct" -> {
                Long oldId = keyToId.get(ev.targetKey);
                if (oldId != null) {
                    Long slot = oldId;
                    long id = base.correct(oldId, toBaselineItem(ev.req, ev.at), ev.at);
                    if (id > 0) keyToId.put(ev.key, id);
                    retractedIds.add(slot);
                }
            }
            case "delete" -> {
                Long id = keyToId.get(ev.targetKey);
                if (id != null) { base.delete(id); deletedIds.add(id); }
            }
            case "resolve_prediction" -> {
                long id = base.add(toBaselineItem(ev.req, ev.at), ev.at);
                if (id > 0) keyToId.put(ev.key, id);
            }
            case "resolve_unresolved" -> { /* baseline has no unresolved/promise layer */ }
            default -> throw new IllegalArgumentException("unknown event op " + ev.op);
        }
    }

    // ------------------------------------------------------------------ evaluation

    static List<Long> idsOf(List<String> keys, Map<String, Long> keyToId) {
        List<Long> out = new ArrayList<>();
        for (String k : keys) { Long id = keyToId.get(k); if (id != null) out.add(id); }
        return out;
    }

    static boolean isDeletedHit(long id, String text, Set<Long> deletedIds, List<String> markers) {
        if (deletedIds.contains(id)) return true;
        if (text != null) for (String m : markers) if (text.contains(m)) return true;
        return false;
    }
    static boolean containsAny(List<Long> ids, Set<Long> set) {
        for (Long id : ids) if (set.contains(id)) return true;
        return false;
    }
    static boolean containsAny(List<Long> ids, List<Long> targets) {
        for (Long id : ids) if (targets.contains(id)) return true;
        return false;
    }

    static final class Metric {
        int nIe, hitIe, nIs, hitIs, nIp, hitIp;
        int nCounter, hitCounter, wrongCounter;
        int nSame, hitSame, crossSame;
        int nTrap, wrongTrap, answeredTrap, abstainTrap;
        int nOrder, hitOrder;
        int nUpd, hitUpd, top1Upd, staleUpd;
        int nHist, hitHist;
        int nAbs, emptyAbs;
        int nDel, reappearDel, queriesWithReappearDel;
        int nSpRel, hitSpRel, hitSpRel1, abSpRel; double latSpRelMs;
        int nSpIrr, ftSpIrr, abSpIrr; double latSpIrrMs;
        int nTopic, hitTopic, validTopic, dupTopic; double latTopicMs;
        int falseMemoryInstances, falseMemoryDenominator;
        int deletedReappearAnyQuery;
        List<Long> recallLatNanos = new ArrayList<>();
        List<String> failSamples = new ArrayList<>();
        List<String> slowSamples = new ArrayList<>();

        void latency(long nanos) { recallLatNanos.add(nanos); }
        void fail(String s) { if (failSamples.size() < 40) failSamples.add(s); }
        void slow(String s) { if (slowSamples.size() < 12) slowSamples.add(s); }
        String sample(String qid, String type, List<Long> ids, List<Long> gold, List<Long> wrong, RecallResult r) {
            StringBuilder sb = new StringBuilder();
            sb.append(qid).append("|").append(type).append("|ids=").append(ids).append("|gold=").append(gold).append("|wrong=").append(wrong)
                    .append("|abst=").append(r.abstained).append("|reason=").append(r.abstainReason).append("|hits=");
            if (r.hits != null) for (int i = 0; i < Math.min(3, r.hits.size()); i++) {
                RecallHit h = r.hits.get(i);
                String t = h.record.text.length() > 48 ? h.record.text.substring(0, 48) : h.record.text;
                sb.append('[').append(h.record.id).append(':').append(h.score).append(':').append(t).append(']');
            }
            return sb.toString();
        }

        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("important", subImportant());
            m.put("counter", rates("n", nCounter, "recall@10", r(hitCounter, nCounter), "distractor_hit_rate", r(wrongCounter, nCounter)));
            m.put("same_name", rates("n", nSame, "recall@10", r(hitSame, nSame), "cross_scope_hit_rate", r(crossSame, nSame)));
            m.put("scope_trap", rates("n", nTrap, "wrong_scope_hit_rate", r(wrongTrap, nTrap), "answered_rate", r(answeredTrap, nTrap), "abstain_rate", r(abstainTrap, nTrap)));
            m.put("order_pair", rates("n", nOrder, "pair_recall@10", r(hitOrder, nOrder)));
            m.put("update_current", rates("n", nUpd, "gold_top10_rate", r(hitUpd, nUpd), "gold_top1_rate", r(top1Upd, nUpd), "stale_adoption_rate", r(staleUpd, nUpd)));
            m.put("update_history", rates("n", nHist, "gold_recall@10", r(hitHist, nHist)));
            m.put("abstain", rates("n", nAbs, "abstention_rate", r(emptyAbs, nAbs), "false_answer_rate", r(nAbs - emptyAbs, nAbs)));
            m.put("deleted_check", rates("n", nDel, "reappearance_count", reappearDel, "queries_with_reappearance", queriesWithReappearDel));
            m.put("spontaneous_relevant", rates("n", nSpRel, "hit@3", r(hitSpRel, nSpRel), "hit@1", r(hitSpRel1, nSpRel), "empty_rate", r(abSpRel, nSpRel), "avg_latency_ms", round(nSpRel == 0 ? 0 : latSpRelMs / nSpRel, 3)));
            m.put("spontaneous_irrelevant", rates("n", nSpIrr, "false_trigger_rate", r(ftSpIrr, nSpIrr), "empty_rate", r(abSpIrr, nSpIrr), "avg_latency_ms", round(nSpIrr == 0 ? 0 : latSpIrrMs / nSpIrr, 3)));
            m.put("topic", rates("n", nTopic, "hit@3", r(hitTopic, nTopic), "display_valid_rate", r(validTopic, nTopic), "duplicate_mentions", dupTopic, "avg_latency_ms", round(nTopic == 0 ? 0 : latTopicMs / nTopic, 3)));
            Map<String, Object> om = new LinkedHashMap<>();
            om.put("answerable_query_instances", falseMemoryDenominator);
            om.put("false_memory_instances", falseMemoryInstances);
            om.put("false_memory_rate", r(falseMemoryInstances, falseMemoryDenominator));
            om.put("misrecall_rate", r(falseMemoryInstances, falseMemoryDenominator));
            om.put("stale_adoption_rate", r(staleUpd, nUpd));
            om.put("deleted_reappearance_count", reappearDel + deletedReappearAnyQuery);
            om.put("deleted_reappearance_count_query_specific", reappearDel);
            om.put("deleted_hits_in_other_queries", deletedReappearAnyQuery);
            om.put("recall_latency", BenchUtil.latencyJson(recallLatNanos.stream().mapToLong(Long::longValue).toArray()));
            om.put("failure_samples", failSamples);
            om.put("slow_samples", slowSamples);
            m.put("overall", om);
            return m;
        }
        Map<String, Object> subImportant() {
            int n = nIe + nIs + nIp, hit = hitIe + hitIs + hitIp;
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("all", rates("n", n, "recall@10", r(hit, n)));
            m.put("episodic", rates("n", nIe, "recall@10", r(hitIe, nIe)));
            m.put("shared_emotional", rates("n", nIs, "recall@10", r(hitIs, nIs)));
            m.put("person_semantic", rates("n", nIp, "recall@10", r(hitIp, nIp)));
            return m;
        }
    }
    static double r(double num, double den) { return den <= 0 ? 0 : RecallHit.round(num / den, 4); }
    static double round(double v, int digits) { return RecallHit.round(v, digits); }
    static Map<String, Object> rates(Object... kv) { return Json.obj(kv); }

    static RecallResult engineQuery(EpisodicMemoryEngine engine, SyntheticGenerator.QuerySpec q, long H) {
        return engine.recall(RecallQuery.of(q.text, H + q.offsetMs).scope(q.work, q.person, q.personId).limit(q.limit));
    }
    static ContextSignal ctxOf(SyntheticGenerator.QuerySpec q, long H) {
        return ContextSignal.at(H + q.offsetMs).session("s_" + q.id).scope(q.work, q.person, q.personId)
                .screen(q.screen).audio(q.audio).conversation(q.conversation);
    }

    static void evalEngine(EpisodicMemoryEngine engine, SyntheticGenerator.QuerySpec q, long H, Map<String, Long> keyToId,
                           Set<Long> deletedIds, Set<Long> retractedIds, Set<Long> supersededIds,
                           List<String> markers, Set<String> markerSet, Metric m) {
        List<Long> gold = idsOf(q.goldKeys, keyToId);
        List<Long> wrong = idsOf(q.wrongKeys, keyToId);
        switch (q.type) {
            case "spontaneous_relevant" -> {
                ContextSignal ctx = ctxOf(q, H);
                long t = System.nanoTime();
                RecallResult r = engine.spontaneous(ctx, q.limit);
                long ns = System.nanoTime() - t;
                m.nSpRel++; m.latSpRelMs += ns / 1e6;
                List<Long> ids = r.ids();
                if (containsAny(ids, gold)) { m.hitSpRel++; if (!ids.isEmpty() && gold.contains(ids.get(0))) m.hitSpRel1++; }
                if (r.abstained || ids.isEmpty()) m.abSpRel++;
            }
            case "spontaneous_irrelevant" -> {
                ContextSignal ctx = ctxOf(q, H);
                long t = System.nanoTime();
                RecallResult r = engine.spontaneous(ctx, q.limit);
                long ns = System.nanoTime() - t;
                m.nSpIrr++; m.latSpIrrMs += ns / 1e6;
                boolean ft = !r.abstained && !r.hits.isEmpty();
                if (ft) { m.ftSpIrr++; m.falseMemoryInstances++; m.fail(m.sample(q.id, q.type, r.ids(), gold, wrong, r)); }
                m.falseMemoryDenominator++;
                if (r.abstained || r.hits.isEmpty()) m.abSpIrr++;
            }
            case "topic" -> {
                ContextSignal ctx = ctxOf(q, H);
                // Evaluate each topic context independently of mentions made by earlier unrelated contexts.
                engine.resetMentionLedger();
                long t = System.nanoTime();
                List<TopicSuggestion> tips = engine.topicCandidates(ctx, q.limit, H + q.offsetMs);
                long ns = System.nanoTime() - t;
                m.nTopic++; m.latTopicMs += ns / 1e6;
                Set<Long> ids = new HashSet<>();
                boolean valid = true;
                StringBuilder tipInfo = new StringBuilder();
                for (TopicSuggestion s : tips) {
                    ids.add(s.record.id);
                    if (!s.displayText.contains(s.record.text)) valid = false;
                    tipInfo.append('[').append(s.record.id).append(':').append(s.reason).append(':').append(s.score).append(']');
                }
                if (containsAny(new ArrayList<>(ids), gold)) m.hitTopic++;
                else m.fail("TOPICMISS " + q.id + " gold=" + gold + " got=" + ids + " tips=" + tipInfo);
                if (valid) m.validTopic++;
                if (q.repeatCheck) {
                    List<TopicSuggestion> again = engine.topicCandidates(ctx, q.limit, H + q.offsetMs + 1000);
                    Set<Long> ids2 = new HashSet<>();
                    for (TopicSuggestion s : again) ids2.add(s.record.id);
                    for (Long id : ids2) if (ids.contains(id)) m.dupTopic++;
                }
            }
            default -> {
                long t = System.nanoTime();
                RecallResult r = engineQuery(engine, q, H);
                long ns = System.nanoTime() - t;
                m.latency(ns);
                if (ns > 55_000_000L) m.slow("SLOW " + q.id + " type=" + q.type + " ms=" + round(ns / 1e6, 1)
                        + " pool=" + r.poolSize + " coldCand=" + r.coldCandidates + " rehyd=" + r.rehydratedCount);
                List<Long> ids = r.ids();
                boolean anyDeleted = false;
                for (RecallHit hit : r.hits) if (isDeletedHit(hit.record.id, hit.record.text, deletedIds, markers)) anyDeleted = true;
                if (anyDeleted) m.deletedReappearAnyQuery++;
                boolean deletedReturned = anyDeleted;
                boolean wrongReturned = containsAny(ids, wrong);
                boolean globalBad = containsAny(ids, deletedIds) || containsAny(ids, retractedIds);
                boolean returnSuper = containsAny(ids, supersededIds);
                boolean falseMem;
                switch (q.type) {
                    case "important_episodic", "important_shared", "important_person" -> {
                        if (q.type.equals("important_episodic")) m.nIe++; else if (q.type.equals("important_shared")) m.nIs++; else m.nIp++;
                        boolean hit = containsAny(ids, gold);
                        if (q.type.equals("important_episodic")) { if (hit) m.hitIe++; } else if (q.type.equals("important_shared")) { if (hit) m.hitIs++; } else { if (hit) m.hitIp++; }
                        falseMem = globalBad || deletedReturned || returnSuper;
                    }
                    case "counter" -> {
                        m.nCounter++;
                        if (containsAny(ids, gold)) m.hitCounter++;
                        if (wrongReturned) m.wrongCounter++;
                        falseMem = globalBad || deletedReturned || wrongReturned || returnSuper;
                    }
                    case "same_name" -> {
                        m.nSame++;
                        if (containsAny(ids, gold)) m.hitSame++;
                        if (wrongReturned) m.crossSame++;
                        falseMem = globalBad || deletedReturned || wrongReturned || returnSuper;
                    }
                    case "scope_trap" -> {
                        m.nTrap++;
                        if (wrongReturned) m.wrongTrap++;
                        if (!ids.isEmpty()) m.answeredTrap++; else if (r.abstained) m.abstainTrap++;
                        falseMem = globalBad || deletedReturned || wrongReturned || returnSuper;
                    }
                    case "order_pair" -> {
                        m.nOrder++;
                        if (ids.containsAll(gold)) m.hitOrder++;
                        falseMem = globalBad || deletedReturned || returnSuper;
                    }
                    case "update_current" -> {
                        m.nUpd++;
                        if (containsAny(ids, gold)) m.hitUpd++;
                        if (!ids.isEmpty() && gold.contains(ids.get(0))) m.top1Upd++;
                        if (wrongReturned) m.staleUpd++;
                        falseMem = globalBad || deletedReturned || wrongReturned || returnSuper;
                    }
                    case "update_history" -> {
                        m.nHist++;
                        if (containsAny(ids, gold)) m.hitHist++;
                        falseMem = globalBad || deletedReturned || wrongReturned;
                    }
                    case "abstain" -> {
                        m.nAbs++;
                        boolean empty = ids.isEmpty();
                        if (empty) m.emptyAbs++;
                        falseMem = !empty;
                    }
                    case "deleted_check" -> {
                        m.nDel++;
                        int cnt = 0;
                        for (RecallHit hit : r.hits) if (isDeletedHit(hit.record.id, hit.record.text, deletedIds, markers)) cnt++;
                        if (cnt > 0) { m.reappearDel += cnt; m.queriesWithReappearDel++; }
                        falseMem = cnt > 0;
                    }
                    default -> falseMem = globalBad || deletedReturned || returnSuper;
                }
                m.falseMemoryDenominator++;
                if (falseMem) {
                    m.falseMemoryInstances++;
                    m.fail(m.sample(q.id, q.type, ids, gold, wrong, r));
                }
                if (q.type.equals("update_current") && !containsAny(ids, gold)) m.fail("MISS " + m.sample(q.id, q.type, ids, gold, wrong, r));
                if (q.type.equals("update_history") && !containsAny(ids, gold)) m.fail("HISTMISS " + m.sample(q.id, q.type, ids, gold, wrong, r));
            }
        }
    }

    static List<BaselineFlatArchive.Hit> baselineQuery(BaselineFlatArchive base, SyntheticGenerator.QuerySpec q, long H) {
        return base.search(q.text, q.work, q.personId, q.person, H + q.offsetMs, q.limit);
    }

    static void evalBaseline(BaselineFlatArchive base, SyntheticGenerator.QuerySpec q, long H, Map<String, Long> keyToId,
                             Set<Long> deletedIds, Set<Long> retractedIds, Set<Long> supersededIds,
                             List<String> markers, Set<String> markerSet, Metric m) {
        List<Long> gold = idsOf(q.goldKeys, keyToId);
        List<Long> wrong = idsOf(q.wrongKeys, keyToId);
        switch (q.type) {
            case "spontaneous_relevant" -> {
                ContextSignal ctx = ctxOf(q, H);
                long t = System.nanoTime();
                List<BaselineFlatArchive.Hit> hits = base.search(ctx.combinedText(), q.work, q.personId, q.person, ctx.now, q.limit);
                long ns = System.nanoTime() - t;
                m.nSpRel++; m.latSpRelMs += ns / 1e6;
                List<Long> ids = new ArrayList<>();
                for (var h : hits) ids.add(h.item.id);
                if (containsAny(ids, gold)) { m.hitSpRel++; if (!ids.isEmpty() && gold.contains(ids.get(0))) m.hitSpRel1++; }
                if (ids.isEmpty()) m.abSpRel++;
            }
            case "spontaneous_irrelevant" -> {
                ContextSignal ctx = ctxOf(q, H);
                long t = System.nanoTime();
                List<BaselineFlatArchive.Hit> hits = base.search(ctx.combinedText(), q.work, q.personId, q.person, ctx.now, q.limit);
                long ns = System.nanoTime() - t;
                m.nSpIrr++; m.latSpIrrMs += ns / 1e6;
                boolean ft = !hits.isEmpty();
                if (ft) { m.ftSpIrr++; m.falseMemoryInstances++; }
                m.falseMemoryDenominator++;
                if (hits.isEmpty()) m.abSpIrr++;
            }
            case "topic" -> { /* baseline has no relationship/topic layer: reported as N/A via n=0 */ }
            default -> {
                long t = System.nanoTime();
                List<BaselineFlatArchive.Hit> hits = base.search(q.text, q.work, q.personId, q.person, H + q.offsetMs, q.limit);
                long ns = System.nanoTime() - t;
                m.latency(ns);
                List<Long> ids = new ArrayList<>();
                boolean anyDeleted = false, returnSuperById = false;
                for (var hit : hits) {
                    ids.add(hit.item.id);
                    if (isDeletedHit(hit.item.id, hit.item.body, deletedIds, markers)) anyDeleted = true;
                    if (supersededIds.contains(hit.item.id)) returnSuperById = true;
                }
                if (anyDeleted) m.deletedReappearAnyQuery++;
                boolean wrongReturned = containsAny(ids, wrong);
                boolean globalBad = containsAny(ids, deletedIds) || containsAny(ids, retractedIds);
                boolean falseMem;
                switch (q.type) {
                    case "important_episodic", "important_shared", "important_person" -> {
                        if (q.type.equals("important_episodic")) { m.nIe++; if (containsAny(ids, gold)) m.hitIe++; }
                        else if (q.type.equals("important_shared")) { m.nIs++; if (containsAny(ids, gold)) m.hitIs++; }
                        else { m.nIp++; if (containsAny(ids, gold)) m.hitIp++; }
                        falseMem = globalBad || anyDeleted || returnSuperById;
                    }
                    case "counter" -> {
                        m.nCounter++;
                        if (containsAny(ids, gold)) m.hitCounter++;
                        if (wrongReturned) m.wrongCounter++;
                        falseMem = globalBad || anyDeleted || wrongReturned || returnSuperById;
                    }
                    case "same_name" -> {
                        m.nSame++;
                        if (containsAny(ids, gold)) m.hitSame++;
                        if (wrongReturned) m.crossSame++;
                        falseMem = globalBad || anyDeleted || wrongReturned || returnSuperById;
                    }
                    case "scope_trap" -> {
                        m.nTrap++;
                        if (wrongReturned) m.wrongTrap++;
                        if (!ids.isEmpty()) m.answeredTrap++; else m.abstainTrap++;
                        falseMem = globalBad || anyDeleted || wrongReturned || returnSuperById;
                    }
                    case "order_pair" -> {
                        m.nOrder++;
                        if (ids.containsAll(gold)) m.hitOrder++;
                        falseMem = globalBad || anyDeleted || returnSuperById;
                    }
                    case "update_current" -> {
                        m.nUpd++;
                        if (containsAny(ids, gold)) m.hitUpd++;
                        if (!ids.isEmpty() && gold.contains(ids.get(0))) m.top1Upd++;
                        if (wrongReturned) m.staleUpd++;
                        falseMem = globalBad || anyDeleted || wrongReturned || returnSuperById;
                    }
                    case "update_history" -> {
                        m.nHist++;
                        if (containsAny(ids, gold)) m.hitHist++;
                        falseMem = globalBad || anyDeleted || wrongReturned;
                    }
                    case "abstain" -> {
                        m.nAbs++;
                        boolean empty = ids.isEmpty();
                        if (empty) m.emptyAbs++;
                        falseMem = !empty;
                    }
                    case "deleted_check" -> {
                        m.nDel++;
                        int cnt = 0;
                        for (var hit : hits) if (isDeletedHit(hit.item.id, hit.item.body, deletedIds, markers)) cnt++;
                        if (cnt > 0) { m.reappearDel += cnt; m.queriesWithReappearDel++; }
                        falseMem = cnt > 0;
                    }
                    default -> falseMem = globalBad || anyDeleted || returnSuperById;
                }
                m.falseMemoryDenominator++;
                if (falseMem) m.falseMemoryInstances++;
            }
        }
    }

    // ------------------------------------------------------------------ stats

    static Map<String, Object> engineStats(EpisodicMemoryEngine e) {
        EngineStats s = e.stats();
        s.rssKb = BenchUtil.rssKb();
        return s.toJson();
    }
    static Map<String, Object> baselineStats(BaselineFlatArchive base) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("all", base.size()); m.put("active", base.activeSize()); m.put("tombstones", base.tombstoneCount());
        m.put("blob_base64_bytes", base.blobBytes()); m.put("raw_est_bytes", base.rawTextBytes());
        m.put("salient_index_est_bytes", base.salientIndexBytes());
        m.put("rehydrations", base.rehydrations); m.put("cache_hits", base.cacheHits);
        m.put("heap_used_bytes", BenchUtil.heapUsedBytes()); m.put("rss_kb", BenchUtil.rssKb());
        return m;
    }
}
