package dev.engawa.episodic;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Public real-data retrieval evaluation (kept strictly separate from the synthetic benchmark):
 *   - LongMemEval-cleaned (MIT): long-term chat memory questions (S cleaned / oracle), English, 500 questions each.
 *   - Aozora Bunko public-domain books (Natsume Soseki: Botchan, Kokoro): Japanese real text chunks with automatic
 *     unique-number / unique-katakana queries.
 * Engine thresholds/weights are those frozen from the synthetic dev seed; no parameter is tuned on these datasets.
 */
public final class PublicBenchmark {
    static final long DAY = EpisodicMemoryEngine.DAY_MS;
    static final long AOZORA_T0 = 1_767_225_600_000L; // 2026-01-01
    static final DateTimeFormatter LME_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd (EEE) HH:mm", Locale.ENGLISH);
    static final int MAX_TURN_CHARS = 6000;

    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new HashMap<>();
        for (int i = 0; i < argv.length; i++) {
            String k = argv[i];
            if (k.equals("--no-baseline")) { args.put(k, "true"); continue; } // standalone boolean flag
            if (i + 1 < argv.length) args.put(k, argv[++i]);
        }
        String dataset = args.getOrDefault("--dataset", "longmemeval_s_cleaned");
        Path data = Path.of(args.get("--data"));
        Path out = Path.of(args.getOrDefault("--out", "results/public"));
        Path work = Path.of(args.getOrDefault("--work", System.getProperty("java.io.tmpdir")));
        int limit = Integer.parseInt(args.getOrDefault("--limit", "0"));
        boolean baseline = !args.containsKey("--no-baseline");
        Files.createDirectories(out); Files.createDirectories(work);
        switch (dataset) {
            case "longmemeval_s_cleaned", "longmemeval_oracle" -> runLongMemEval(dataset, data, out, work, limit, baseline);
            case "aozora_books" -> runAozora(data, out, work, baseline);
            default -> throw new IllegalArgumentException("unknown dataset " + dataset);
        }
    }

    // ------------------------------------------------------------------ LongMemEval

    static final class Bucket {
        int n, hit1, hit3, hit5, hit10, all10, evidence10;
        int aHit1, aHit3, aHit5, aHit10, aAll10, aEvidence10;
        int absN, absHit, ansN, ansOverAbstain;
        int kuN, kuLatest10, kuStaleOnly;
        double scoreSum;
    }

    static long parseLmeDate(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try {
            return LocalDateTime.parse(raw.strip(), LME_DATE).toInstant(ZoneOffset.UTC).toEpochMilli();
        } catch (Exception e) {
            return fallback;
        }
    }

    static String sessionOf(String sourceRef) {
        if (sourceRef == null) return "";
        int i = sourceRef.indexOf('|');
        return i < 0 ? sourceRef : sourceRef.substring(0, i);
    }
    static boolean hasAnswerFlag(String sourceRef) {
        return sourceRef != null && sourceRef.endsWith("|1");
    }

    static void runLongMemEval(String dataset, Path dataFile, Path outDir, Path workDir, int limit, boolean withBaseline) throws Exception {
        String split = dataset.equals("longmemeval_oracle") ? "oracle" : "s_cleaned";
        EngineConfig cfg = new EngineConfig(); BenchUtil.applySystemOverrides(cfg);
        Path db = workDir.resolve("lme_" + split + ".db");
        long fallbackT0 = 1_672_531_200_000L; // 2023-01-01
        Bucket overall = new Bucket(), baseOverall = new Bucket();
        Map<String, Bucket> byType = new LinkedHashMap<>(), baseByType = new LinkedHashMap<>();
        List<Long> latencies = new ArrayList<>(), baseLatencies = new ArrayList<>();
        List<Long> dbSizes = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        List<Object> perQuestion = new ArrayList<>();
        long totalIngestNanos = 0; int ingestCount = 0; int truncatedTurns = 0; long totalTurns = 0; long totalSessions = 0;
        long startAll = System.nanoTime();
        int n = 0;
        try (BufferedReader br = Files.newBufferedReader(dataFile, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                if (limit > 0 && n >= limit) break;
                Map<String, Object> row = Json.parseObject(line);
                n++;
                String qid = Json.str(row, "question_id", "");
                String qtype = Json.str(row, "question_type", "unknown");
                String question = Json.str(row, "question", "");
                String qdateRaw = Json.str(row, "question_date", "");
                boolean isAbs = Json.bool(row, "abstention", qid.endsWith("_abs"));
                long now = parseLmeDate(qdateRaw, fallbackT0);
                Set<String> answerSessions = new HashSet<>();
                for (Object o : Json.list(row, "answer_session_ids")) answerSessions.add(String.valueOf(o));

                deleteDb(db);
                EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
                BaselineFlatArchive base = withBaseline ? new BaselineFlatArchive() : null;
                long ing0 = System.nanoTime();
                engine.beginBatch();
                Map<String, Long> sessionDates = new HashMap<>();
                Map<Long, Boolean> hasAnswerById = new HashMap<>();
                for (Object so : Json.list(row, "sessions")) {
                    Map<String, Object> sess = Json.map(so);
                    String sid = Json.str(sess, "session_id", "");
                    long sDate = parseLmeDate(Json.str(sess, "date", ""), fallbackT0);
                    sessionDates.put(sid, sDate);
                    List<Object> turns = Json.list(sess, "turns");
                    for (int ti = 0; ti < turns.size(); ti++) {
                        Map<String, Object> t = Json.map(turns.get(ti));
                        String role = Json.str(t, "role", "user");
                        String content = Json.str(t, "content", "").strip();
                        if (content.isEmpty()) continue;
                        if (content.length() > MAX_TURN_CHARS) { content = content.substring(0, MAX_TURN_CHARS); truncatedTurns++; }
                        boolean hasAns = Json.bool(t, "has_answer", false);
                        long at = sDate + ti * 1000L;
                        String ref = sid + "|" + ti + "|" + role;
                        MemoryRecord.Provenance prov = role.equals("assistant") ? MemoryRecord.Provenance.AI_INFERRED : MemoryRecord.Provenance.USER_STATED;
                        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, content, prov)
                                .importance(60).confidence(100).at(at, at).allowMerge(false).sourceRef(ref).tag(sid);
                        RememberResult rr = engine.remember(req, at);
                        hasAnswerById.put(rr.id, hasAns);
                        if (base != null) {
                            BaselineFlatArchive.Item it = new BaselineFlatArchive.Item();
                            it.kind = "episode"; it.body = content;
                            it.source = role.equals("assistant") ? "ai" : "user";
                            it.updated = at; it.eventAt = at; it.weight = 4; it.confidence = 100; it.importance = 60;
                            it.sourceRef = ref + "|" + (hasAns ? "1" : "0");
                            base.add(it, at);
                        }
                        totalTurns++;
                    }
                    totalSessions++;
                }
                engine.endBatch(now);
                totalIngestNanos += System.nanoTime() - ing0; ingestCount++;

                long t0 = System.nanoTime();
                RecallResult res = engine.recall(RecallQuery.of(question, now).limit(10));
                long qns = System.nanoTime() - t0;
                latencies.add(qns);
                boolean abstained = res.abstained || res.hits.isEmpty();
                Eval e = new Eval();
                List<Long> ids = new ArrayList<>();
                for (int r = 0; r < res.hits.size(); r++) {
                    RecallHit h = res.hits.get(r);
                    ids.add(h.record.id);
                    String sid = sessionOf(h.record.sourceRef);
                    boolean ansTurn = Boolean.TRUE.equals(hasAnswerById.get(h.record.id));
                    e.observe(r + 1, sid, ansTurn, answerSessions, sessionDates, qtype, now);
                }
                e.finish(abstained, isAbs, answerSessions, qtype, sessionDates);
                accumulate(overall, e, abstained, isAbs);
                accumulate(byType.computeIfAbsent(qtype, k -> new Bucket()), e, abstained, isAbs);
                if (failures.size() < 25 && (answerSessions.size() > 0 && !e.session10 && !isAbs || (isAbs && !abstained))) {
                    List<String> topSessions = new ArrayList<>();
                    for (RecallHit h : res.hits) topSessions.add(sessionOf(h.record.sourceRef) + (Boolean.TRUE.equals(hasAnswerById.get(h.record.id)) ? "*" : ""));
                    failures.add(qid + " [" + qtype + "] abs=" + isAbs + " abstained=" + abstained + " reason=" + res.abstainReason
                            + " ground=" + res.groundingReason + " gcov=" + RecallHit.round(res.groundingCoverage, 3)
                            + " session@10=" + e.session10 + " evidence@10=" + e.evidence10 + " goldSessions=" + answerSessions
                            + " topSessions=" + topSessions + " topScore=" + RecallHit.round(res.bestScore(), 3)
                            + " q=" + question.substring(0, Math.min(70, question.length())));
                }

                Eval be = null; boolean bAbstained = false; long bqns = 0;
                if (base != null) {
                    long tb = System.nanoTime();
                    List<BaselineFlatArchive.Hit> bh = base.search(question, "", "", "", now, 10);
                    bqns = System.nanoTime() - tb;
                    baseLatencies.add(bqns);
                    be = new Eval();
                    for (int r = 0; r < bh.size(); r++) {
                        String ref = bh.get(r).item.sourceRef;
                        be.observe(r + 1, sessionOf(ref), hasAnswerFlag(ref), answerSessions, sessionDates, qtype, now);
                    }
                    bAbstained = bh.isEmpty();
                    be.finish(bAbstained, isAbs, answerSessions, qtype, sessionDates);
                    accumulate(baseOverall, be, bAbstained, isAbs);
                    accumulate(baseByType.computeIfAbsent(qtype, k -> new Bucket()), be, bAbstained, isAbs);
                }
                try { engine.flush(); if (Files.exists(db)) dbSizes.add(Files.size(db) + fileLen(db + "-wal")); } catch (Exception ignored) {}
                Map<String, Object> pq = new LinkedHashMap<>();
                pq.put("qid", qid); pq.put("type", qtype); pq.put("abstention", isAbs);
                pq.put("session_hit@1", e.session1); pq.put("session_hit@5", e.session5); pq.put("session_hit@10", e.session10);
                pq.put("all_sessions@10", e.all10); pq.put("evidence_turn@10", e.evidence10); pq.put("abstained", abstained);
                pq.put("abstain_reason", res.abstainReason); pq.put("grounding_reason", res.groundingReason);
                pq.put("intent", res.intent); pq.put("grounding_coverage", RecallHit.round(res.groundingCoverage, 4));
                pq.put("pool_size", res.poolSize); pq.put("cold_candidates", res.coldCandidates);
                pq.put("latency_ms", RecallHit.round(qns / 1e6, 3)); pq.put("top_ids", ids);
                if (be != null) { pq.put("baseline_session_hit@10", be.session10); pq.put("baseline_abstained", bAbstained); }
                perQuestion.add(pq);
                engine.close();
                if (n % 100 == 0) System.out.println("  [" + split + "] processed " + n + " questions (" + Math.round((System.nanoTime() - startAll) / 1e9) + "s)");
            }
        }
        deleteDb(db);
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("dataset", "xiaowu0162/longmemeval-cleaned");
        root.put("split", split);
        root.put("revision", "98d7416c24c778c2fee6e6f3006e7a073259d48f");
        root.put("license", "MIT");
        root.put("evaluation_kind", "public_real_data_zero_shot_thresholds_from_synthetic_only");
        root.put("questions", n);
        root.put("total_sessions", totalSessions);
        root.put("total_turns", totalTurns);
        root.put("truncated_turns_over_" + MAX_TURN_CHARS + "_chars", truncatedTurns);
        root.put("store", "sqlite");
        root.put("engine_config", SyntheticBenchmark.cfgJson(cfg));
        root.put("summary", bucketJson(overall, latencies));
        root.put("by_question_type", byTypeJson(byType));
        root.put("baseline_phase9_flat", bucketJson(baseOverall, baseLatencies));
        root.put("baseline_by_question_type", byTypeJson(baseByType));
        root.put("latency_ms", BenchUtil.latencyJson(toArray(latencies)));
        root.put("baseline_latency_ms", BenchUtil.latencyJson(toArray(baseLatencies)));
        Map<String, Object> ing = new LinkedHashMap<>();
        ing.put("avg_ingest_ms_per_question", RecallHit.round(ingestCount == 0 ? 0 : totalIngestNanos / 1e6 / ingestCount, 2));
        long sumDb = 0; long maxDb = 0; for (long x : dbSizes) { sumDb += x; maxDb = Math.max(maxDb, x); }
        ing.put("avg_db_bytes_per_question", dbSizes.isEmpty() ? 0 : sumDb / dbSizes.size());
        ing.put("max_db_bytes_per_question", maxDb);
        root.put("ingest", ing);
        root.put("failure_samples", failures);
        root.put("per_question", perQuestion);
        root.put("wall_seconds", RecallHit.round((System.nanoTime() - startAll) / 1e9, 1));
        Path outFile = outDir.resolve("longmemeval_" + split + ".json");
        BenchUtil.write(outFile, Json.stringify(root));
        System.out.println("wrote " + outFile);
        System.out.println(Json.stringify(bucketJson(overall, latencies)));
        if (withBaseline) System.out.println("baseline: " + Json.stringify(bucketJson(baseOverall, baseLatencies)));
    }

    static final class Eval {
        boolean session1, session3, session5, session10, evidence10, all10, latest10, staleOnly, isKu;
        final Set<String> hitAnswerSessions10 = new HashSet<>();
        void observe(int rank, String sid, boolean hasAns, Set<String> gold, Map<String, Long> dates, String qtype, long now) {
            if (!gold.contains(sid)) return;
            if (rank <= 1) session1 = true;
            if (rank <= 3) session3 = true;
            if (rank <= 5) session5 = true;
            if (rank <= 10) {
                session10 = true;
                hitAnswerSessions10.add(sid);
                if (hasAns) evidence10 = true;
            }
        }
        void finish(boolean abstained, boolean isAbs, Set<String> gold, String qtype, Map<String, Long> dates) {
            if (gold.isEmpty()) return;
            all10 = session10 && hitAnswerSessions10.containsAll(gold);
            if ("knowledge-update".equals(qtype)) {
                isKu = true;
                String latest = null; long latestAt = Long.MIN_VALUE;
                for (String sid : gold) {
                    long d = dates.getOrDefault(sid, Long.MIN_VALUE);
                    if (d > latestAt) { latestAt = d; latest = sid; }
                }
                latest10 = latest != null && hitAnswerSessions10.contains(latest);
                staleOnly = session10 && !latest10;
            }
        }
    }

    static void accumulate(Bucket b, Eval e, boolean abstained, boolean isAbs) {
        b.n++;
        if (e.session1) b.hit1++;
        if (e.session3) b.hit3++;
        if (e.session5) b.hit5++;
        if (e.session10) b.hit10++;
        if (e.evidence10) b.evidence10++;
        if (e.all10) b.all10++;
        if (e.isKu) {
            b.kuN++;
            if (e.latest10) b.kuLatest10++;
            if (e.staleOnly) b.kuStaleOnly++;
        }
        if (isAbs) { b.absN++; if (abstained) b.absHit++; }
        else {
            b.ansN++; if (abstained) b.ansOverAbstain++;
            if (e.session1) b.aHit1++;
            if (e.session3) b.aHit3++;
            if (e.session5) b.aHit5++;
            if (e.session10) b.aHit10++;
            if (e.all10) b.aAll10++;
            if (e.evidence10) b.aEvidence10++;
        }
    }

    static Map<String, Object> bucketJson(Bucket b, List<Long> lat) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", b.n);
        m.put("session_hit@1", RecallHit.round(rate(b.hit1, b.n), 4));
        m.put("session_hit@3", RecallHit.round(rate(b.hit3, b.n), 4));
        m.put("session_hit@5", RecallHit.round(rate(b.hit5, b.n), 4));
        m.put("session_hit@10", RecallHit.round(rate(b.hit10, b.n), 4));
        m.put("all_answer_sessions_hit@10", RecallHit.round(rate(b.all10, b.n), 4));
        m.put("evidence_turn_hit@10", RecallHit.round(rate(b.evidence10, b.n), 4));
        m.put("knowledge_update_n", b.kuN);
        m.put("knowledge_update_latest_session_hit@10", RecallHit.round(rate(b.kuLatest10, b.kuN), 4));
        m.put("knowledge_update_stale_only_rate", RecallHit.round(rate(b.kuStaleOnly, b.kuN), 4));
        m.put("abstention_questions", b.absN);
        m.put("abstention_rate_on_abstention_questions", RecallHit.round(rate(b.absHit, b.absN), 4));
        m.put("answerable_questions", b.ansN);
        m.put("answerable_session_hit@1", RecallHit.round(rate(b.aHit1, b.ansN), 4));
        m.put("answerable_session_hit@3", RecallHit.round(rate(b.aHit3, b.ansN), 4));
        m.put("answerable_session_hit@5", RecallHit.round(rate(b.aHit5, b.ansN), 4));
        m.put("answerable_session_hit@10", RecallHit.round(rate(b.aHit10, b.ansN), 4));
        m.put("answerable_all_sessions_hit@10", RecallHit.round(rate(b.aAll10, b.ansN), 4));
        m.put("answerable_evidence_turn_hit@10", RecallHit.round(rate(b.aEvidence10, b.ansN), 4));
        m.put("over_abstention_rate_on_answerable", RecallHit.round(rate(b.ansOverAbstain, b.ansN), 4));
        m.put("latency_ms", BenchUtil.latencyJson(toArray(lat)));
        return m;
    }
    static double rate(double a, double b) { return b <= 0 ? 0 : a / b; }
    static Map<String, Object> byTypeJson(Map<String, Bucket> byType) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (var e : byType.entrySet()) {
            Bucket b = e.getValue();
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("n", b.n); x.put("session_hit@1", RecallHit.round(rate(b.hit1, b.n), 4));
            x.put("session_hit@5", RecallHit.round(rate(b.hit5, b.n), 4)); x.put("session_hit@10", RecallHit.round(rate(b.hit10, b.n), 4));
            x.put("all_answer_sessions_hit@10", RecallHit.round(rate(b.all10, b.n), 4));
            x.put("evidence_turn_hit@10", RecallHit.round(rate(b.evidence10, b.n), 4));
            x.put("knowledge_update_latest_session_hit@10", RecallHit.round(rate(b.kuLatest10, b.kuN), 4));
            x.put("knowledge_update_stale_only_rate", RecallHit.round(rate(b.kuStaleOnly, b.kuN), 4));
            x.put("abstention_n", b.absN); x.put("abstention_rate", RecallHit.round(rate(b.absHit, b.absN), 4));
            x.put("answerable_n", b.ansN); x.put("answerable_session_hit@10", RecallHit.round(rate(b.aHit10, b.ansN), 4));
            x.put("answerable_evidence_turn_hit@10", RecallHit.round(rate(b.aEvidence10, b.ansN), 4));
            x.put("over_abstention_rate", RecallHit.round(rate(b.ansOverAbstain, b.ansN), 4));
            m.put(e.getKey(), x);
        }
        return m;
    }
    static long[] toArray(List<Long> list) { long[] a = new long[list.size()]; for (int i = 0; i < a.length; i++) a[i] = list.get(i); return a; }
    static long fileLen(String path) { try { Path p = Path.of(path); return Files.exists(p) ? Files.size(p) : 0; } catch (Exception e) { return 0; } }
    static void deleteDb(Path dbPath) {
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Files.deleteIfExists(Path.of(dbPath + suffix)); } catch (Exception ignored) {}
        }
    }

    // ------------------------------------------------------------------ Aozora books

    static void runAozora(Path chunksFile, Path outDir, Path workDir, boolean withBaseline) throws Exception {
        Path queriesFile = chunksFile.resolveSibling("aozora_queries.jsonl");
        List<Map<String, Object>> chunks = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(chunksFile, StandardCharsets.UTF_8)) {
            String line; while ((line = br.readLine()) != null) if (!line.isBlank()) chunks.add(Json.parseObject(line));
        }
        List<Map<String, Object>> queries = new ArrayList<>();
        try (BufferedReader br = Files.newBufferedReader(queriesFile, StandardCharsets.UTF_8)) {
            String line; while ((line = br.readLine()) != null) if (!line.isBlank()) queries.add(Json.parseObject(line));
        }
        EngineConfig cfg = new EngineConfig(); BenchUtil.applySystemOverrides(cfg);
        Path db = workDir.resolve("aozora.db");
        deleteDb(db);
        EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
        BaselineFlatArchive base = withBaseline ? new BaselineFlatArchive() : null;
        long now = AOZORA_T0 + 730 * DAY;
        long ing0 = System.nanoTime();
        engine.beginBatch();
        for (int i = 0; i < chunks.size(); i++) {
            Map<String, Object> c = chunks.get(i);
            int cid = Json.integer(c, "id", i);
            String book = Json.str(c, "book", "");
            String text = Json.str(c, "text", "");
            long at = AOZORA_T0 + (long) ((double) i * 730.0 * DAY / Math.max(1, chunks.size()));
            RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, text, MemoryRecord.Provenance.IMPORTED)
                    .work(book).importance(55).confidence(100).at(at, at).allowMerge(false).tag("aozora")
                    .sourceRef(Integer.toString(cid));
            engine.remember(req, at);
            if (base != null) {
                BaselineFlatArchive.Item it = new BaselineFlatArchive.Item();
                it.kind = "episode"; it.body = text; it.source = "imported"; it.work = book; it.person = "";
                it.updated = at; it.eventAt = at; it.weight = 3; it.importance = 55; it.confidence = 100;
                it.sourceRef = Integer.toString(cid);
                base.add(it, at);
            }
        }
        engine.endBatch(now);
        if (base != null) base.flushBlob();
        long ingestMs = (System.nanoTime() - ing0) / 1_000_000L;

        int[] hits = new int[4]; // @1,@5,@10, MRR numerator
        int baseHits = 0, baseHit1 = 0;
        double mrr = 0, baseMrr = 0;
        List<Long> lat = new ArrayList<>(), baseLat = new ArrayList<>(), mrrDen = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        Map<String, int[]> byType = new LinkedHashMap<>(); // {n, hit1, hit5, hit10, mrrMilli}
        for (Map<String, Object> q : queries) {
            String qid = Json.str(q, "id", "");
            String type = Json.str(q, "type", "");
            String text = Json.str(q, "text", "");
            long gold = Json.lng(q, "gold_chunk_id", -1);
            int[] bt = byType.computeIfAbsent(type, k -> new int[5]);
            bt[0]++;
            long t0 = System.nanoTime();
            RecallResult r = engine.recall(RecallQuery.of(text, now).limit(10));
            lat.add(System.nanoTime() - t0);
            int rank = -1;
            for (int i = 0; i < r.hits.size(); i++) {
                String ref = r.hits.get(i).record.sourceRef;
                if (!ref.isEmpty() && ref.equals(Long.toString(gold))) { rank = i + 1; break; }
            }
            if (rank > 0) {
                if (rank <= 1) { hits[0]++; bt[1]++; }
                if (rank <= 5) { hits[1]++; bt[2]++; }
                hits[2]++; bt[3]++;
                mrr += 1.0 / rank; bt[4] += (int) Math.round(1000.0 / rank);
            } else if (failures.size() < 15) {
                failures.add(qid + " gold=" + gold + " abst=" + r.abstained + "/" + r.abstainReason + " top=" + r.ids());
            }
            if (base != null) {
                long tb = System.nanoTime();
                List<BaselineFlatArchive.Hit> bh = base.search(text, "", "", "", now, 10);
                baseLat.add(System.nanoTime() - tb);
                int brank = -1;
                for (int i = 0; i < bh.size(); i++) if (bh.get(i).item.sourceRef.equals(Long.toString(gold))) { brank = i + 1; break; }
                if (brank > 0) { baseHits++; if (brank == 1) baseHit1++; baseMrr += 1.0 / brank; }
            } else {
                // still record latency placeholder not needed
            }
        }
        EngineStats st = engine.stats();
        st.rssKb = BenchUtil.rssKb();
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("dataset", "Aozora Bunko public-domain books (Botchan, Kokoro; Natsume Soseki)");
        root.put("license", "public domain (author died 1916); Aozora Bunko cards 752 and 773");
        root.put("evaluation_kind", "public_real_data_zero_shot_thresholds_from_synthetic_only");
        root.put("chunks", chunks.size());
        root.put("queries", queries.size());
        root.put("store", "sqlite");
        root.put("engine_config", SyntheticBenchmark.cfgJson(cfg));
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("recall@1", RecallHit.round(rate(hits[0], queries.size()), 4));
        m.put("recall@5", RecallHit.round(rate(hits[1], queries.size()), 4));
        m.put("recall@10", RecallHit.round(rate(hits[2], queries.size()), 4));
        m.put("mrr@10", RecallHit.round(rate(mrr, queries.size()), 4));
        Map<String, Object> tm = new LinkedHashMap<>();
        for (var e : byType.entrySet()) {
            int[] x = e.getValue();
            tm.put(e.getKey(), Json.obj("n", x[0], "recall@1", RecallHit.round(rate(x[1], x[0]), 4),
                    "recall@5", RecallHit.round(rate(x[2], x[0]), 4), "recall@10", RecallHit.round(rate(x[3], x[0]), 4),
                    "mrr@10", RecallHit.round(rate(x[4], x[0] * 1000.0), 4)));
        }
        m.put("by_type", tm);
        m.put("latency_ms", BenchUtil.latencyJson(toArray(lat)));
        root.put("engine", m);
        Map<String, Object> bm = new LinkedHashMap<>();
        bm.put("recall@1", RecallHit.round(rate(baseHit1, queries.size()), 4));
        bm.put("recall@10", RecallHit.round(rate(baseHits, queries.size()), 4));
        bm.put("mrr@10", RecallHit.round(rate(baseMrr, queries.size()), 4));
        bm.put("latency_ms", BenchUtil.latencyJson(toArray(baseLat)));
        if (withBaseline) root.put("baseline_phase9_flat", bm);
        root.put("ingest_ms", ingestMs);
        root.put("stats", st.toJson());
        if (base != null) {
            Map<String, Object> bs = new LinkedHashMap<>();
            bs.put("all", base.size()); bs.put("active", base.activeSize()); bs.put("blob_base64_bytes", base.blobBytes());
            bs.put("raw_est_bytes", base.rawTextBytes()); bs.put("salient_index_est_bytes", base.salientIndexBytes());
            bs.put("rehydrations", base.rehydrations); bs.put("cache_hits", base.cacheHits);
            bs.put("heap_used_bytes", BenchUtil.heapUsedBytes()); bs.put("rss_kb", BenchUtil.rssKb());
            root.put("baseline_stats", bs);
        }
        root.put("failure_samples", failures);
        long closeBytes = 0;
        try { closeBytes = Files.size(db); } catch (Exception ignored) {}
        root.put("db_bytes_before_close", closeBytes);
        Path outFile = outDir.resolve("aozora_books.json");
        BenchUtil.write(outFile, Json.stringify(root));
        engine.close(); deleteDb(db);
        System.out.println("wrote " + outFile);
        System.out.println(Json.stringify(m));
        if (withBaseline) System.out.println("baseline: " + Json.stringify(bm));
    }
}
