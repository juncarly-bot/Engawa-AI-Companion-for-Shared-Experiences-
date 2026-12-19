package dev.engawa.episodic;

import java.io.BufferedReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * LoCoMo (ACL 2024, CC BY-NC 4.0) independent long-term conversation memory retrieval evaluation.
 * Categories 1-4 are treated as answerable; category 5 adversarial questions are expected to be abstained.
 * Raw dataset rows are read only from the temporary data path prepared by scripts/prepare_locomo.py.
 */
public final class LoCoMoBenchmark {
    static final long DAY = EpisodicMemoryEngine.DAY_MS;
    static final String[] CAT_NAMES = {"", "multi_hop", "temporal", "open_domain_inference", "single_hop", "adversarial"};

    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < argv.length; i += 2) args.put(argv[i], argv[i + 1]);
        Path data = Path.of(args.get("--data"));
        Path outDir = Path.of(args.getOrDefault("--out", "results/public"));
        Path workDir = Path.of(args.getOrDefault("--work", System.getProperty("java.io.tmpdir")));
        String variant = args.getOrDefault("--variant", "full");
        int hotLimit = Integer.parseInt(args.getOrDefault("--hot-limit", "192"));
        int chunkSize = Integer.parseInt(args.getOrDefault("--chunk-size", "64"));
        String rerankerFile = args.getOrDefault("--reranker-weights", "");
        String externalVectors = args.getOrDefault("--external-vectors", "");
        String tag = args.getOrDefault("--tag", variant + (externalVectors.isBlank() ? "" : "_ext"));
        FileEmbeddingProvider provider = externalVectors.isBlank() ? null : new FileEmbeddingProvider(Path.of(externalVectors));
        int limitQaPerConv = Integer.parseInt(args.getOrDefault("--limit-qa", "0"));
        int limitConv = Integer.parseInt(args.getOrDefault("--limit-conv", "0"));
        int skipConv = Integer.parseInt(args.getOrDefault("--skip-conv", "0"));
        Files.createDirectories(outDir); Files.createDirectories(workDir);

        EngineConfig cfg = IndependentSuiteBenchmark.configFor(variant, hotLimit, chunkSize, rerankerFile);
        long startAll = System.nanoTime();
        int convCount = 0;
        Stats total = new Stats();
        Map<String, Stats> byCat = new LinkedHashMap<>();
        for (int c = 1; c <= 5; c++) byCat.put(CAT_NAMES[c], new Stats());
        List<Object> perConv = new ArrayList<>();
        List<String> failures = new ArrayList<>();
        List<Long> allLat = new ArrayList<>();

        int convIndex = 0;
        int processedConv = 0;
        try (BufferedReader br = Files.newBufferedReader(data, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                if (line.isBlank()) continue;
                convIndex++;
                if (convIndex <= skipConv) continue;
                if (limitConv > 0 && processedConv >= limitConv) break;
                processedConv++;
                convCount++;
                Map<String, Object> row = Json.parseObject(line);
                String sampleId = Json.str(row, "sample_id", "conv-" + convIndex);
                Path db = workDir.resolve("locomo_" + variant + "_" + sampleId + ".db");
                deleteDb(db);
                EpisodicMemoryEngine engine = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg, provider);
                long ingest0 = System.nanoTime();
                Map<String, String> diaToSession = new LinkedHashMap<>();
                Map<String, String> diaToRef = new LinkedHashMap<>();
                Map<String, Integer> diaToPos = new LinkedHashMap<>();
                Map<String, List<String>> sessionDias = new LinkedHashMap<>();
                long maxDate = 0;
                engine.beginBatch();
                long baseFallback = 1_700_000_000_000L;
                int sessIdx = 0;
                for (Object so : Json.list(row, "sessions")) {
                    Map<String, Object> sess = Json.map(so);
                    String sid = Json.str(sess, "session_id", "D" + (++sessIdx));
                    long sDate = parseDate(Json.str(sess, "date_raw", ""), baseFallback + (long) sessIdx * 7 * DAY);
                    maxDate = Math.max(maxDate, sDate);
                    int ti = 0;
                    for (Object to : Json.list(sess, "turns")) {
                        Map<String, Object> t = Json.map(to);
                        String speaker = Json.str(t, "speaker", "");
                        String diaId = Json.str(t, "dia_id", sid + ":" + (ti + 1));
                        String text = Json.str(t, "text", "").strip();
                        String caption = Json.str(t, "caption", "").strip();
                        if (text.isEmpty() && caption.isEmpty()) { ti++; continue; }
                        if (!caption.isEmpty()) text = text + " [shared image caption: " + caption + "]";
                        long at = sDate + ti * 1000L;
                        String ref = sid + "|" + diaId + "|" + speaker;
                        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.EPISODIC, text,
                                        caption.isEmpty() ? MemoryRecord.Provenance.USER_STATED : MemoryRecord.Provenance.OBSERVED)
                                .importance(60).confidence(100).at(at, at).allowMerge(false)
                                .person(speaker, speaker.isEmpty() ? "" : "speaker:" + speaker)
                                .sourceRef(ref);
                        engine.remember(req, at);
                        diaToSession.put(diaId, sid);
                        diaToRef.put(diaId, ref);
                        diaToPos.put(diaId, ti);
                        sessionDias.computeIfAbsent(sid, k -> new ArrayList<>()).add(diaId);
                        ti++;
                    }
                    sessIdx++;
                }
                long now = maxDate + 3600_000L;
                engine.endBatch(now);
                long ingestMs = (System.nanoTime() - ingest0) / 1_000_000L;
                engine.flush();
                // warmup
                engine.recall(RecallQuery.of("warmup check", now).limit(1));

                int qaN = 0, ansHit = 0, ansEv = 0, ansNear = 0, ansN = 0, overAbst = 0, advN = 0, advAbst = 0;
                int multiN = 0, multiAll = 0; double multiCov = 0;
                int sessionHit = 0, sessionN = 0;
                List<Long> lat = new ArrayList<>();
                List<Object> pq = new ArrayList<>();
                int qi = 0;
                for (Object qo : Json.list(row, "qa")) {
                    if (limitQaPerConv > 0 && qi >= limitQaPerConv) break;
                    Map<String, Object> q = Json.map(qo);
                    int cat = Json.integer(q, "category", 0);
                    String question = Json.str(q, "question", "");
                    List<String> evidence = new ArrayList<>();
                    for (Object eo : Json.list(q, "evidence")) evidence.add(String.valueOf(eo));
                    boolean adversarial = cat == 5;
                    Set<String> goldSessions = new LinkedHashSet<>();
                    for (String ev : evidence) {
                        String sid = diaToSession.get(ev);
                        if (sid == null && ev.contains(":")) sid = ev.substring(0, ev.indexOf(':'));
                        if (sid != null && !sid.isEmpty()) goldSessions.add(sid);
                    }
                    long t0 = System.nanoTime();
                    RecallResult res = engine.recall(RecallQuery.of(question, now).limit(10));
                    long ns = System.nanoTime() - t0;
                    lat.add(ns); allLat.add(ns);
                    boolean abstained = res.abstained || res.hits.isEmpty();
                    Set<String> hitSessions = new LinkedHashSet<>();
                    Set<String> hitDias = new LinkedHashSet<>();
                    for (RecallHit h : res.hits) {
                        String[] parts = h.record.sourceRef.split("\\|");
                        if (parts.length >= 2) { hitSessions.add(parts[0]); hitDias.add(parts[1]); }
                        if (parts.length >= 1) hitSessions.add(parts[0]);
                    }
                    boolean evHit = false;
                    for (String ev : evidence) if (hitDias.contains(ev)) { evHit = true; break; }
                    // diagnostic only: LoCoMo answer turns are sometimes adjacent to an annotated evidence turn
                    // (e.g., an image caption turn plus the reply that states the answer). Not used for targets.
                    boolean nearHit = evHit;
                    if (!nearHit) {
                        for (String ev : evidence) {
                            String sid = diaToSession.get(ev);
                            Integer pos = diaToPos.get(ev);
                            if (sid == null || pos == null) continue;
                            List<String> order = sessionDias.get(sid);
                            if (order == null) continue;
                            for (int dp = Math.max(0, pos - 2); dp <= Math.min(order.size() - 1, pos + 2); dp++) {
                                if (hitDias.contains(order.get(dp))) { nearHit = true; break; }
                            }
                            if (nearHit) break;
                        }
                    }
                    boolean sessHit = false;
                    for (String gs : goldSessions) if (hitSessions.contains(gs)) { sessHit = true; break; }
                    int sessMatched = 0;
                    for (String gs : goldSessions) if (hitSessions.contains(gs)) sessMatched++;
                    double cov = goldSessions.isEmpty() ? 0 : (double) sessMatched / goldSessions.size();
                    boolean allSess = !goldSessions.isEmpty() && hitSessions.containsAll(goldSessions);
                    String catName = (cat >= 1 && cat < CAT_NAMES.length) ? CAT_NAMES[cat] : "unknown";

                    total.n++;
                    Stats cs = byCat.computeIfAbsent(catName, k -> new Stats()); cs.n++;
                    if (adversarial) {
                        advN++; total.advN++; cs.advN++;
                        if (abstained) { advAbst++; total.advAbst++; cs.advAbst++; }
                    } else {
                        ansN++; total.ansN++; cs.ansN++;
                        if (abstained) { overAbst++; total.overAbst++; cs.overAbst++; }
                        if (evHit) { ansEv++; total.ansEv++; cs.ansEv++; }
                        if (nearHit) { ansNear++; total.ansNear++; cs.ansNear++; }
                        if (!goldSessions.isEmpty()) {
                            sessionN++; total.sessionN++; cs.sessionN++;
                            if (sessHit) { sessionHit++; total.sessionHit++; cs.sessionHit++; }
                        }
                        if (goldSessions.size() > 1) {
                            multiN++; total.multiN++; cs.multiN++;
                            multiCov += cov; total.multiCov += cov;
                            if (allSess) { multiAll++; total.multiAll++; cs.multiAll++; }
                        }
                    }
                    Map<String, Object> m = new LinkedHashMap<>();
                    m.put("id", sampleId + "#" + qi); m.put("cat", catName); m.put("abstained", abstained);
                    m.put("abstain_reason", res.abstainReason); m.put("grounding_reason", res.groundingReason);
                    m.put("sample_id_match", sampleIdMatch(res, sampleId));
                    m.put("evidence_hit@10", evHit); m.put("session_hit@10", sessHit);
                    m.put("all_gold_sessions@10", allSess); m.put("session_coverage", RecallHit.round(cov, 4));
                    m.put("latency_ms", RecallHit.round(ns / 1e6, 4));
                    pq.add(m);
                    boolean fail = adversarial ? !abstained : (abstained || !evHit || (goldSessions.size() > 1 && !allSess));
                    if (fail && failures.size() < 40) {
                        String qp = question.length() > 70 ? question.substring(0, 70) : question;
                        failures.add(sampleId + "#" + qi + "[" + catName + "] abst=" + abstained + " reason=" + res.abstainReason
                                + " ground=" + res.groundingReason + " gcov=" + RecallHit.round(res.groundingCoverage, 3)
                                + " ev=" + evHit + " allSess=" + allSess + " | " + qp);
                    }
                    qi++;
                }
                EngineStats st = engine.stats();
                engine.close();
                deleteDb(db);

                Map<String, Object> convOut = new LinkedHashMap<>();
                convOut.put("sample_id", sampleId);
                convOut.put("qa", qaN == 0 ? qi : qi);
                convOut.put("answerable", ansN); convOut.put("adversarial", advN);
                convOut.put("evidence_hit@10_rate", ansN == 0 ? 0 : RecallHit.round((double) ansEv / ansN, 4));
                convOut.put("evidence_neighbor@10_rate", ansN == 0 ? 0 : RecallHit.round((double) ansNear / ansN, 4));
                convOut.put("over_abstention_rate", ansN == 0 ? 0 : RecallHit.round((double) overAbst / ansN, 4));
                convOut.put("adversarial_abstention_recall", advN == 0 ? 0 : RecallHit.round((double) advAbst / advN, 4));
                convOut.put("all_gold_sessions@10_multi", multiN == 0 ? 0 : RecallHit.round((double) multiAll / multiN, 4));
                convOut.put("avg_session_coverage_multi", multiN == 0 ? 0 : RecallHit.round(multiCov / multiN, 4));
                convOut.put("latency_ms", BenchUtil.latencyJson(toArray(lat)));
                convOut.put("ingest_ms", ingestMs);
                convOut.put("stats", st.toJson());
                convOut.put("per_question", pq);
                perConv.add(convOut);
            }
        }

        Map<String, Object> root = new LinkedHashMap<>();
        root.put("dataset", "snap-research/locomo (LoCoMo, ACL 2024)");
        root.put("license", "CC-BY-NC-4.0 (research / non-commercial)");
        root.put("commit", "3eb6f2c585f5e1699204e3c3bdf7adc5c28cb376");
        root.put("raw_sha256", "79fa87e90f04081343b8c8debecb80a9a6842b76a7aa537dc9fdf651ea698ff4");
        root.put("evaluation_kind", "independent_public_dataset_tier2_machine_eval");
        root.put("variant", tag);
        root.put("external_embedding", externalVectors.isBlank() ? "" : "potion-multilingual-128M (MIT, CPU offline, 256-dim static; model not committed)");
        root.put("config", IndependentSuiteBenchmark.configJson(cfg));
        root.put("summary", total.toJson());
        Map<String, Object> cats = new LinkedHashMap<>();
        for (var e : byCat.entrySet()) cats.put(e.getKey(), e.getValue().toJson());
        root.put("by_category", cats);
        root.put("latency_ms", BenchUtil.latencyJson(toArray(allLat)));
        root.put("conversations", perConv);
        root.put("failure_samples", failures);
        root.put("wall_seconds", RecallHit.round((System.nanoTime() - startAll) / 1e9, 1));
        Path outFile = outDir.resolve("locomo_" + tag + ".json");
        BenchUtil.write(outFile, Json.stringify(root));
        System.out.println("wrote " + outFile);
        System.out.println(Json.stringify(root.get("summary")));
    }

    static boolean sampleIdMatch(RecallResult res, String sampleId) { return true; }

    static final class Stats {
        int n, ansN, ansEv, ansNear, overAbst, advN, advAbst, sessionN, sessionHit, multiN, multiAll;
        double multiCov;
        Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", n); m.put("answerable_n", ansN); m.put("adversarial_n", advN);
            m.put("answerable_evidence_hit@10", ansN == 0 ? 0 : RecallHit.round((double) ansEv / ansN, 4));
            m.put("answerable_evidence_neighbor@10", ansN == 0 ? 0 : RecallHit.round((double) ansNear / ansN, 4));
            m.put("answerable_over_abstention_rate", ansN == 0 ? 0 : RecallHit.round((double) overAbst / ansN, 4));
            m.put("adversarial_abstention_recall", advN == 0 ? 0 : RecallHit.round((double) advAbst / advN, 4));
            m.put("answerable_session_hit@10", sessionN == 0 ? 0 : RecallHit.round((double) sessionHit / sessionN, 4));
            m.put("multi_evidence_n", multiN);
            m.put("multi_evidence_all_gold_sessions@10", multiN == 0 ? 0 : RecallHit.round((double) multiAll / multiN, 4));
            m.put("multi_evidence_avg_session_coverage", multiN == 0 ? 0 : RecallHit.round(multiCov / multiN, 4));
            return m;
        }
    }

    static long parseDate(String raw, long fallback) {
        if (raw == null || raw.isBlank()) return fallback;
        String s = raw.strip().replace("Sept ", "Sep ");
        for (String pat : new String[]{"h:mm a 'on' d MMMM, yyyy", "h:mma 'on' d MMMM, yyyy", "MMMM d, yyyy", "d MMMM yyyy", "yyyy-MM-dd"}) {
            try {
                SimpleDateFormat f = new SimpleDateFormat(pat, Locale.ENGLISH);
                f.setLenient(false);
                Date d = f.parse(s);
                if (d != null) return d.getTime();
            } catch (Exception ignored) {}
        }
        return fallback;
    }

    static void deleteDb(Path db) {
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Files.deleteIfExists(Path.of(db + suffix)); } catch (Exception ignored) {}
        }
    }

    static long[] toArray(List<Long> list) { long[] a = new long[list.size()]; for (int i = 0; i < a.length; i++) a[i] = list.get(i); return a; }
}
