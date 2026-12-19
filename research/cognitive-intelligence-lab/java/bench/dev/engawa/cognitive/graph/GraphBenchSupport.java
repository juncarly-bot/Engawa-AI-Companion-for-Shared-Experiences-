package dev.engawa.cognitive.graph;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Metric buckets, latency percentiles and resource probes shared by the graph-memory benchmark. */
public final class GraphBenchSupport {
    private GraphBenchSupport() {}

    public static double round(double v, int digits) {
        if (Double.isNaN(v) || Double.isInfinite(v)) return 0.0;
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    public static double rate(double a, double b) { return b <= 0 ? 0.0 : a / b; }

    /** Per-question retrieval outcome (following Stage 3's LongMemEval evaluator semantics). */
    public static final class Outcome {
        public boolean hasGold = false, answerable = true;
        public boolean s1 = false, s3 = false, s5 = false, s10 = false, all10 = false, evidence10 = false;
        public int evidenceCount = 0, evidenceHits = 0;
        public boolean isMultiSession = false, isKu = false, kuLatest10 = false, kuStaleOnly = false, kuStaleRetrieved = false;
    }

    public static final class Bucket {
        public int n, hit1, hit3, hit5, hit10, all10, evidence10;
        public int ansN, aHit1, aHit3, aHit5, aHit10, aAll10, aEvidence10;
        public long evTotal, evHits;
        public int msN, msAll10;
        public long msEvTotal, msEvHits;
        public int kuN, kuLatest10, kuStaleOnly, kuStaleRetrieved;

        public void add(Outcome o) {
            n++;
            if (o.hasGold) {
                if (o.s1) hit1++;
                if (o.s3) hit3++;
                if (o.s5) hit5++;
                if (o.s10) hit10++;
                if (o.all10) all10++;
                if (o.evidence10) evidence10++;
            }
            if (o.answerable) {
                ansN++;
                if (o.s1) aHit1++;
                if (o.s3) aHit3++;
                if (o.s5) aHit5++;
                if (o.s10) aHit10++;
                if (o.all10) aAll10++;
                if (o.evidence10) aEvidence10++;
                evTotal += o.evidenceCount;
                evHits += o.evidenceHits;
            }
            if (o.hasGold && o.isMultiSession) {
                msN++;
                if (o.s10 && o.all10) msAll10++;
                msEvTotal += o.evidenceCount;
                msEvHits += o.evidenceHits;
            }
            if (o.hasGold && o.isKu) {
                kuN++;
                if (o.kuLatest10) kuLatest10++;
                if (o.kuStaleOnly) kuStaleOnly++;
                if (o.kuStaleRetrieved) kuStaleRetrieved++;
            }
        }

        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("n", n);
            m.put("session_hit@1", round(rate(hit1, n), 4));
            m.put("session_hit@3", round(rate(hit3, n), 4));
            m.put("session_hit@5", round(rate(hit5, n), 4));
            m.put("session_hit@10", round(rate(hit10, n), 4));
            m.put("all_answer_sessions_hit@10", round(rate(all10, n), 4));
            m.put("evidence_turn_hit@10", round(rate(evidence10, n), 4));
            m.put("evidence_recall@10", round(rate(evHits, evTotal), 4));
            m.put("multi_session_n", msN);
            m.put("multi_session_all_sessions_hit@10", round(rate(msAll10, msN), 4));
            m.put("multi_session_evidence_recall@10", round(rate(msEvHits, msEvTotal), 4));
            m.put("knowledge_update_n", kuN);
            m.put("knowledge_update_latest_session_hit@10", round(rate(kuLatest10, kuN), 4));
            m.put("knowledge_update_stale_only_rate", round(rate(kuStaleOnly, kuN), 4));
            m.put("knowledge_update_stale_passage_retrieved_rate", round(rate(kuStaleRetrieved, kuN), 4));
            m.put("answerable_questions", ansN);
            m.put("answerable_session_hit@1", round(rate(aHit1, ansN), 4));
            m.put("answerable_session_hit@3", round(rate(aHit3, ansN), 4));
            m.put("answerable_session_hit@5", round(rate(aHit5, ansN), 4));
            m.put("answerable_session_hit@10", round(rate(aHit10, ansN), 4));
            m.put("answerable_all_sessions_hit@10", round(rate(aAll10, ansN), 4));
            m.put("answerable_evidence_turn_hit@10", round(rate(aEvidence10, ansN), 4));
            return m;
        }
    }

    public static Map<String, Object> latencyJson(List<Double> values) {
        Map<String, Object> m = new LinkedHashMap<>();
        int n = values.size();
        m.put("n", n);
        if (n == 0) {
            m.put("p50_ms", 0.0); m.put("p90_ms", 0.0); m.put("p95_ms", 0.0); m.put("p99_ms", 0.0); m.put("max_ms", 0.0); m.put("mean_ms", 0.0);
            return m;
        }
        List<Double> s = new ArrayList<>(values);
        Collections.sort(s);
        double sum = 0;
        for (double v : s) sum += v;
        m.put("p50_ms", round(pct(s, 0.50), 4));
        m.put("p90_ms", round(pct(s, 0.90), 4));
        m.put("p95_ms", round(pct(s, 0.95), 4));
        m.put("p99_ms", round(pct(s, 0.99), 4));
        m.put("max_ms", round(s.get(n - 1), 4));
        m.put("mean_ms", round(sum / n, 4));
        return m;
    }

    private static double pct(List<Double> sorted, double p) {
        int n = sorted.size();
        int idx = (int) Math.min(n - 1, Math.ceil(n * p) - 1);
        return sorted.get(Math.max(0, idx));
    }

    // ------------------------------------------------------------------ abstention gate evaluation

    public static final class GateScore {
        public int absN, answerableN, tp, fn, fp, tn;
        public Map<String, Object> toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("abstention_questions", absN);
            m.put("answerable_questions", answerableN);
            int total = absN + answerableN;
            m.put("abstention_recall", round(rate(tp, absN), 4));
            m.put("over_abstention_rate", round(rate(fp, answerableN), 4));
            m.put("accuracy", round(rate(tp + tn, total), 4));
            double rec = absN > 0 ? (double) tp / absN : 1.0;
            double spec = answerableN > 0 ? (double) tn / answerableN : 1.0;
            m.put("balanced_accuracy", round((rec + spec) / 2.0, 4));
            return m;
        }
    }

    public static GateScore evalGate(List<Boolean> answerable, List<Boolean> abstained) {
        GateScore g = new GateScore();
        for (int i = 0; i < answerable.size(); i++) {
            boolean ans = answerable.get(i), abst = abstained.get(i);
            if (!ans) { g.absN++; if (abst) g.tp++; else g.fn++; }
            else { g.answerableN++; if (abst) g.fp++; else g.tn++; }
        }
        return g;
    }

    /** Tunes "abstain if feature < threshold" on labelled data by maximising balanced accuracy. */
    public static double tuneSingleThreshold(List<Double> values, List<Boolean> answerable) {
        List<Double> sorted = new ArrayList<>(values);
        Collections.sort(sorted);
        List<Double> cands = new ArrayList<>();
        cands.add(sorted.get(0) - 0.01);
        for (int i = 1; i < sorted.size(); i++) {
            double a = sorted.get(i - 1), b = sorted.get(i);
            if (b > a) cands.add((a + b) / 2.0);
        }
        cands.add(sorted.get(sorted.size() - 1) + 0.01);
        double bestT = cands.get(0), bestBal = -1, bestAcc = -1;
        for (double t : cands) {
            int tp = 0, fn = 0, fp = 0, tn = 0;
            for (int i = 0; i < values.size(); i++) {
                boolean abst = values.get(i) < t;
                if (!answerable.get(i)) { if (abst) tp++; else fn++; }
                else { if (abst) fp++; else tn++; }
            }
            int absN = tp + fn, ansN = fp + tn;
            double rec = absN > 0 ? (double) tp / absN : 1.0;
            double spec = ansN > 0 ? (double) tn / ansN : 1.0;
            double bal = (rec + spec) / 2.0;
            double acc = (double) (tp + tn) / Math.max(1, tp + tn + fp + fn);
            if (bal > bestBal + 1e-12 || (Math.abs(bal - bestBal) <= 1e-12 && acc > bestAcc + 1e-12)) {
                bestBal = bal; bestAcc = acc; bestT = t;
            }
        }
        return bestT;
    }

    // ------------------------------------------------------------------ resource probes

    public static long heapUsed() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    public static void gcHint() {
        for (int i = 0; i < 3; i++) {
            System.gc();
            try { Thread.sleep(60); } catch (InterruptedException ignored) {}
        }
    }

    /** Resident set size in KB (best effort; Windows tasklist / Linux proc). 0 if unknown. */
    public static long rssKb() {
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("linux")) {
                for (String line : java.nio.file.Files.readAllLines(java.nio.file.Path.of("/proc/self/status"))) {
                    if (line.startsWith("VmRSS:")) return Long.parseLong(line.trim().split("\\s+")[1]);
                }
                return 0;
            }
            if (os.contains("win")) {
                long pid = ProcessHandle.current().pid();
                Process p = new ProcessBuilder("tasklist", "/FI", "PID eq " + pid, "/FO", "CSV", "/NH").redirectErrorStream(true).start();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(p.getInputStream(), StandardCharsets.UTF_8))) {
                    String line = r.readLine();
                    if (line == null) return 0;
                    String[] cols = line.split("\",\"");
                    if (cols.length == 0) return 0;
                    String mem = cols[cols.length - 1];
                    String cleaned = mem.replace("\"", "").replace("K", "").replace("kB", "").replace("KB", "")
                            .replace(" ", "").replace("　", "").replace(".", "").replace(",", "").trim();
                    if (cleaned.matches("\\d+")) return Long.parseLong(cleaned);
                } finally { p.destroy(); }
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static void deleteDb(java.nio.file.Path db) {
        try {
            for (String s : new String[]{"", "-wal", "-shm", "-journal"}) java.nio.file.Files.deleteIfExists(java.nio.file.Path.of(db + s));
        } catch (Exception ignored) {}
    }
}
