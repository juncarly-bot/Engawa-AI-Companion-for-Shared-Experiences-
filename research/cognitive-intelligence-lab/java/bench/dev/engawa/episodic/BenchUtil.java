package dev.engawa.episodic;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Small measurement / JSON helpers shared by benchmarks. No external dependencies. */
public final class BenchUtil {
    private BenchUtil() {}

    public static double[] percentiles(long[] nanos) {
        if (nanos == null || nanos.length == 0) return new double[]{0, 0, 0, 0, 0};
        long[] s = nanos.clone();
        java.util.Arrays.sort(s);
        return new double[]{
                s[(int) Math.min(s.length - 1, Math.ceil(s.length * 0.50) - 1)] / 1e6,
                s[(int) Math.min(s.length - 1, Math.ceil(s.length * 0.90) - 1)] / 1e6,
                s[(int) Math.min(s.length - 1, Math.ceil(s.length * 0.95) - 1)] / 1e6,
                s[(int) Math.min(s.length - 1, Math.ceil(s.length * 0.99) - 1)] / 1e6,
                s[s.length - 1] / 1e6
        };
    }

    public static Map<String, Object> latencyJson(long[] nanos) {
        double[] p = percentiles(nanos);
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("n", nanos.length);
        m.put("p50_ms", round(p[0], 4)); m.put("p90_ms", round(p[1], 4)); m.put("p95_ms", round(p[2], 4));
        m.put("p99_ms", round(p[3], 4)); m.put("max_ms", round(p[4], 4));
        return m;
    }

    /**
     * Benchmark-only configuration overrides used for tuning experiments and frozen-config final runs:
     *   -Ds2.reranker=<path to frozen reranker weights json>
     *   -Ds2.override=<comma-separated EngineConfig public field assignments, e.g. groundingMinCoverage=0.5>
     * The production library defaults in EngineConfig are never changed by these properties.
     */
    public static void applySystemOverrides(EngineConfig c) {
        String rr = System.getProperty("s2.reranker", "");
        if (!rr.isBlank()) c.rerankerWeightsFile = rr;
        String ov = System.getProperty("s2.override", "");
        if (!ov.isBlank()) {
            for (String kv : ov.split(",")) {
                String[] p = kv.split("=", 2);
                if (p.length != 2) continue;
                try {
                    java.lang.reflect.Field f = EngineConfig.class.getField(p[0].trim());
                    Object val = f.get(c);
                    if (val instanceof Double) f.setDouble(c, Double.parseDouble(p[1].trim()));
                    else if (val instanceof Integer) f.setInt(c, Integer.parseInt(p[1].trim()));
                    else if (val instanceof Boolean) f.setBoolean(c, Boolean.parseBoolean(p[1].trim()));
                    else if (val instanceof String) f.set(c, p[1].trim());
                } catch (Exception e) {
                    throw new IllegalArgumentException("bad s2.override " + kv, e);
                }
            }
        }
    }

    public static double round(double v, int digits) {
        double f = Math.pow(10, digits);
        return Math.round(v * f) / f;
    }

    public static long heapUsedBytes() {
        Runtime rt = Runtime.getRuntime();
        return rt.totalMemory() - rt.freeMemory();
    }

    public static void gcHint() {
        for (int i = 0; i < 2; i++) {
            System.gc();
            try { Thread.sleep(40); } catch (InterruptedException ignored) {}
        }
    }

    /** Resident set size (best effort): Linux /proc/self/status or Windows tasklist. Returns KB, 0 if unknown. */
    public static long rssKb() {
        try {
            String os = System.getProperty("os.name", "").toLowerCase();
            if (os.contains("linux")) {
                for (String line : Files.readAllLines(Path.of("/proc/self/status"))) {
                    if (line.startsWith("VmRSS:")) {
                        String[] parts = line.trim().split("\\s+");
                        return Long.parseLong(parts[1]);
                    }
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
                    String mem = cols[cols.length - 1]; // tasklist: last column is memory usage in KB ("123,456 K")
                    String cleaned = mem.replace("\"", "").replace("K", "").replace("kB", "").replace("KB", "")
                            .replace(" ", "").replace("　", "").replace(",", "").replace(".", "").trim();
                    if (cleaned.matches("\\d+")) return Long.parseLong(cleaned);
                } finally { p.destroy(); }
            }
        } catch (Exception ignored) {}
        return 0;
    }

    public static void write(Path path, String content) throws Exception {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        Files.writeString(path, content, StandardCharsets.UTF_8);
    }

    public static List<String> readLines(Path path) throws Exception {
        return Files.readAllLines(path, StandardCharsets.UTF_8);
    }

    public static List<Object> list(Object... items) {
        List<Object> l = new ArrayList<>(items.length);
        Collections.addAll(l, items);
        return l;
    }
}
