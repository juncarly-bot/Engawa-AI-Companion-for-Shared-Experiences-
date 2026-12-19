package dev.engawa.cognitive.memory;

import dev.engawa.episodic.BenchUtil;
import dev.engawa.episodic.Json;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallHit;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;

import java.io.BufferedReader;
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
 * LongMemEval-cleaned public benchmark for Stage 3. The benchmark format/metrics match Stage 2's PublicBenchmark,
 * but it runs the Stage 3 engine. LongMemEval S cleaned is a previously viewed public benchmark (Stage 2 reported
 * aggregate metrics); a stable qid-hash split (dev/test) is reported for internal protocol only and is NOT called
 * an unseen holdout.
 */
public final class Stage3LmeBenchmark {
    static final DateTimeFormatter LME_DATE = DateTimeFormatter.ofPattern("yyyy/MM/dd (EEE) HH:mm", Locale.ENGLISH);
    static final int MAX_TURN_CHARS = 6000;

    static final class Args {
        Path data, out;
        String dataset = "s_cleaned", split = "all", mode = null;
        int limit = 0; boolean noVerification = false, noAbstention = false, noSession = false, noDate = false;
        boolean noDecomposition = false, noStem = false, noSyn = false;
        double focus10 = -1, focus1 = -1, oov = -1, rare = -1, atcov = -1, sessionBoost = -1;
        boolean noRequireAnswerType = false;
    }

    static final class Bucket {
        int n, hit1, hit3, hit5, hit10, all10, evidence10;
        int kuN, kuLatest10, kuStaleOnly;
        int absN, absHit, ansN, ansOverAbstain, aHit1, aHit3, aHit5, aHit10, aAll10, aEvidence10;
    }

    static long parseDate(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        try { return LocalDateTime.parse(raw.strip(), LME_DATE).toInstant(ZoneOffset.UTC).toEpochMilli(); }
        catch (Exception e) { return fallback; }
    }
    static String sessionOf(String sourceRef) {
        if (sourceRef == null) return "";
        int i = sourceRef.indexOf('|');
        return i < 0 ? sourceRef : sourceRef.substring(0, i);
    }
    static boolean hasAnswerFlag(String ref) { return ref != null && ref.endsWith("|1"); }
    static double rate(double a, double b) { return b <= 0 ? 0 : a / b; }
    static double round(double v) { return Math.round(v * 10000.0) / 10000.0; }

    public static void main(String[] argv) throws Exception {
        Args a = new Args();
        for (int i = 0; i < argv.length; i++) {
            String k = argv[i];
            switch (k) {
                case "--data" -> a.data = Path.of(argv[++i]);
                case "--out" -> a.out = Path.of(argv[++i]);
                case "--dataset" -> a.dataset = argv[++i];
                case "--split" -> a.split = argv[++i];
                case "--mode" -> a.mode = argv[++i];
                case "--limit" -> a.limit = Integer.parseInt(argv[++i]);
                case "--no-verification" -> a.noVerification = true;
                case "--no-abstention" -> a.noAbstention = true;
                case "--no-session" -> a.noSession = true;
                case "--no-date" -> a.noDate = true;
                case "--no-decomposition" -> a.noDecomposition = true;
                case "--no-stem" -> a.noStem = true;
                case "--no-syn" -> a.noSyn = true;
                case "--no-require-answer-type" -> a.noRequireAnswerType = true;
                case "--focus10" -> a.focus10 = Double.parseDouble(argv[++i]);
                case "--focus1" -> a.focus1 = Double.parseDouble(argv[++i]);
                case "--oov" -> a.oov = Double.parseDouble(argv[++i]);
                case "--rare" -> a.rare = Double.parseDouble(argv[++i]);
                case "--atcov" -> a.atcov = Double.parseDouble(argv[++i]);
                case "--session-boost" -> a.sessionBoost = Double.parseDouble(argv[++i]);
                default -> throw new IllegalArgumentException("unknown arg " + k);
            }
        }
        Stage3Config cfg = new Stage3Config();
        if (a.mode != null) cfg.routingMode = a.mode;
        if (a.noVerification) cfg.enableVerification = false;
        if (a.noAbstention) cfg.enableAbstention = false;
        if (a.noSession) cfg.enableSessionAggregation = false;
        if (a.noDate) cfg.enableDateTokens = false;
        if (a.noDecomposition) cfg.enableQuestionDecomposition = false;
        if (a.noStem) cfg.enableStemming = false;
        if (a.noSyn) cfg.enableSynonyms = false;
        if (a.focus10 >= 0) cfg.abstainFocusCovTop10 = a.focus10;
        if (a.focus1 >= 0) cfg.abstainFocusCovTop1 = a.focus1;
        if (a.oov >= 0) cfg.abstainOovIdf = a.oov;
        if (a.rare >= 0) cfg.abstainMissingRareCount = a.rare;
        if (a.atcov >= 0) cfg.abstainAnswerTypeCov = a.atcov;
        if (a.sessionBoost >= 0) cfg.sessionBoost = a.sessionBoost;
        if (a.noRequireAnswerType) cfg.requireAnswerType = false;

        Bucket overall = new Bucket();
        Map<String, Bucket> byType = new LinkedHashMap<>();
        List<Long> latencies = new ArrayList<>();
        List<Object> perQuestion = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        long fallbackT0 = 1_672_531_200_000L;
        int n = 0, totalSessions = 0, totalTurns = 0;
        long startAll = System.nanoTime();
        try (BufferedReader br = Files.newBufferedReader(a.data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                Map<String, Object> row = Json.parseObject(line);
                String qid = Json.str(row, "question_id", "");
                if (!inSplit(qid, a.split)) continue;
                if (a.limit > 0 && n >= a.limit) break;
                n++;
                String qtype = Json.str(row, "question_type", "unknown");
                String question = Json.str(row, "question", "");
                boolean isAbs = Json.bool(row, "abstention", qid.endsWith("_abs"));
                long now = parseDate(Json.str(row, "question_date", ""), fallbackT0);
                Set<String> answerSessions = new HashSet<>();
                for (Object o : Json.list(row, "answer_session_ids")) answerSessions.add(String.valueOf(o));

                Stage3Engine engine = new Stage3Engine(new Stage3Store.MemorySnapshotStore(), cfg);
                Map<String, Long> sessionDates = new HashMap<>();
                Map<Long, Boolean> hasAnswerById = new HashMap<>();
                engine.beginBatch();
                for (Object so : Json.list(row, "sessions")) {
                    Map<String, Object> sess = Json.map(so);
                    String sid = Json.str(sess, "session_id", "");
                    long sDate = parseDate(Json.str(sess, "date", ""), fallbackT0);
                    sessionDates.put(sid, sDate);
                    List<Object> turns = Json.list(sess, "turns");
                    for (int ti = 0; ti < turns.size(); ti++) {
                        Map<String, Object> t = Json.map(turns.get(ti));
                        String role = Json.str(t, "role", "user");
                        String content = Json.str(t, "content", "").strip();
                        if (content.isEmpty()) continue;
                        if (content.length() > MAX_TURN_CHARS) content = content.substring(0, MAX_TURN_CHARS);
                        boolean hasAns = Json.bool(t, "has_answer", false);
                        long at = sDate + ti * 1000L;
                        String ref = sid + "|" + ti + "|" + role;
                        MemoryRecord.Provenance prov = role.equals("assistant") ? MemoryRecord.Provenance.AI_INFERRED : MemoryRecord.Provenance.USER_STATED;
                        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, content, prov)
                                .importance(60).confidence(100).at(at, at).allowMerge(false).sourceRef(ref).tag(sid);
                        RememberResult rr = engine.remember(req, at);
                        if (rr.id > 0) hasAnswerById.put(rr.id, hasAns);
                        totalTurns++;
                    }
                    totalSessions++;
                }
                engine.endBatch(now);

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
                if (failures.size() < 30 && ((!answerSessions.isEmpty() && !isAbs && !e.session10 && !abstained) || (isAbs && !abstained))) {
                    List<String> topSessions = new ArrayList<>();
                    for (RecallHit h : res.hits) topSessions.add(sessionOf(h.record.sourceRef) + (Boolean.TRUE.equals(hasAnswerById.get(h.record.id)) ? "*" : ""));
                    failures.add(qid + " [" + qtype + "] abs=" + isAbs + " abstained=" + abstained + " reason=" + res.abstainReason
                            + " session@10=" + e.session10 + " evidence@10=" + e.evidence10 + " gold=" + answerSessions
                            + " top=" + topSessions + " q=" + question.substring(0, Math.min(80, question.length())));
                }
                Map<String, Object> pq = new LinkedHashMap<>();
                pq.put("qid", qid); pq.put("type", qtype); pq.put("abstention", isAbs);
                pq.put("session_hit@1", e.session1); pq.put("session_hit@5", e.session5); pq.put("session_hit@10", e.session10);
                pq.put("all_sessions@10", e.all10); pq.put("evidence_turn@10", e.evidence10);
                pq.put("abstained", abstained); pq.put("abstain_reason", res.abstainReason);
                pq.put("grounding_reason", res.groundingReason); pq.put("grounding_coverage", round(res.groundingCoverage));
                pq.put("intent", res.intent); pq.put("pool_size", res.poolSize);
                pq.put("latency_ms", round(qns / 1e6)); pq.put("top_ids", ids);
                pq.put("verifier_features", new LinkedHashMap<>(engine.lastVerificationFeatures()));
                perQuestion.add(pq);
                engine.close();
                if (n % 100 == 0) System.out.println("  [" + a.dataset + ":" + a.split + "] processed " + n + " (" + Math.round((System.nanoTime() - startAll) / 1e9) + "s)");
            }
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("dataset", "xiaowu0162/longmemeval-cleaned");
        root.put("split", a.dataset);
        root.put("protocol_split", a.split);
        root.put("license", "MIT");
        root.put("provenance_note", "using longmemeval_s_cleaned.jsonl produced by scripts/prepare_longmemeval.py (pinned revision 98d7416c24c778c2fee6e6f3006e7a073259d48f); previously viewed public benchmark, not a new unseen holdout");
        root.put("questions", n);
        root.put("total_sessions", totalSessions); root.put("total_turns", totalTurns);
        root.put("config", cfg.toJson());
        root.put("summary", bucketJson(overall, latencies));
        root.put("by_question_type", byTypeJson(byType));
        root.put("failure_samples", failures);
        root.put("per_question", perQuestion);
        root.put("wall_seconds", round((System.nanoTime() - startAll) / 1e9));
        if (a.out != null) {
            if (a.out.getParent() != null) Files.createDirectories(a.out.getParent());
            Files.writeString(a.out, Json.stringify(root), StandardCharsets.UTF_8);
            System.out.println("wrote " + a.out);
        }
        System.out.println(Json.stringify(bucketJson(overall, latencies)));
    }

    static boolean inSplit(String qid, String split) {
        if (split == null || split.equals("all")) return true;
        int h = Math.floorMod(qid.hashCode() * 0x9E3779B9, 100);
        boolean dev = h < 50;
        return split.equals("dev") ? dev : !dev;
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
        if (e.session1) b.hit1++; if (e.session3) b.hit3++; if (e.session5) b.hit5++; if (e.session10) b.hit10++;
        if (e.evidence10) b.evidence10++; if (e.all10) b.all10++;
        if (e.isKu) { b.kuN++; if (e.latest10) b.kuLatest10++; if (e.staleOnly) b.kuStaleOnly++; }
        if (isAbs) { b.absN++; if (abstained) b.absHit++; }
        else {
            b.ansN++; if (abstained) b.ansOverAbstain++;
            if (e.session1) b.aHit1++; if (e.session3) b.aHit3++; if (e.session5) b.aHit5++; if (e.session10) b.aHit10++;
            if (e.all10) b.aAll10++; if (e.evidence10) b.aEvidence10++;
        }
    }

    static Map<String, Object> bucketJson(Bucket b, List<Long> lat) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", b.n);
        m.put("session_hit@1", round(rate(b.hit1, b.n)));
        m.put("session_hit@3", round(rate(b.hit3, b.n)));
        m.put("session_hit@5", round(rate(b.hit5, b.n)));
        m.put("session_hit@10", round(rate(b.hit10, b.n)));
        m.put("all_answer_sessions_hit@10", round(rate(b.all10, b.n)));
        m.put("evidence_turn_hit@10", round(rate(b.evidence10, b.n)));
        m.put("knowledge_update_n", b.kuN);
        m.put("knowledge_update_latest_session_hit@10", round(rate(b.kuLatest10, b.kuN)));
        m.put("knowledge_update_stale_only_rate", round(rate(b.kuStaleOnly, b.kuN)));
        m.put("abstention_questions", b.absN);
        m.put("abstention_rate_on_abstention_questions", round(rate(b.absHit, b.absN)));
        m.put("answerable_questions", b.ansN);
        m.put("answerable_session_hit@1", round(rate(b.aHit1, b.ansN)));
        m.put("answerable_session_hit@3", round(rate(b.aHit3, b.ansN)));
        m.put("answerable_session_hit@5", round(rate(b.aHit5, b.ansN)));
        m.put("answerable_session_hit@10", round(rate(b.aHit10, b.ansN)));
        m.put("answerable_all_sessions_hit@10", round(rate(b.aAll10, b.ansN)));
        m.put("answerable_evidence_turn_hit@10", round(rate(b.aEvidence10, b.ansN)));
        m.put("over_abstention_rate_on_answerable", round(rate(b.ansOverAbstain, b.ansN)));
        m.put("latency_ms", BenchUtil.latencyJson(lat.stream().mapToLong(Long::longValue).toArray()));
        return m;
    }

    static Map<String, Object> byTypeJson(Map<String, Bucket> byType) {
        Map<String, Object> out = new LinkedHashMap<>();
        for (Map.Entry<String, Bucket> e : byType.entrySet()) {
            Bucket b = e.getValue();
            Map<String, Object> x = new LinkedHashMap<>();
            x.put("n", b.n); x.put("session_hit@1", round(rate(b.hit1, b.n))); x.put("session_hit@5", round(rate(b.hit5, b.n)));
            x.put("session_hit@10", round(rate(b.hit10, b.n))); x.put("all_sessions@10", round(rate(b.all10, b.n)));
            x.put("evidence_turn_hit@10", round(rate(b.evidence10, b.n)));
            x.put("abstention_n", b.absN); x.put("abstention_rate", round(rate(b.absHit, b.absN)));
            x.put("answerable_n", b.ansN); x.put("answerable_session_hit@10", round(rate(b.aHit10, b.ansN)));
            x.put("answerable_evidence_hit@10", round(rate(b.aEvidence10, b.ansN)));
            x.put("over_abstention_rate", round(rate(b.ansOverAbstain, b.ansN)));
            out.put(e.getKey(), x);
        }
        return out;
    }
}
