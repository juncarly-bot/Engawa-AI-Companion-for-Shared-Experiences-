package dev.engawa.cognitive.graph;

import java.io.BufferedInputStream;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Embedding-agnostic vector loading and deterministic local hash embeddings.
 *
 * <p>External TSV format (one vector per line, UTF-8, blank lines and {@code #} comments ignored):
 * <pre>
 *   id&lt;TAB&gt;f1 f2 f3 ... fd                      (decimal floats, whitespace separated)
 *   id&lt;TAB&gt;b64:&lt;base64&gt;                        (base64 of raw little-endian float32, d*4 bytes)
 *   id&lt;TAB&gt;base64:&lt;base64&gt;                     (same, long prefix accepted)
 * </pre>
 * Vectors are L2-normalised on load. {@link #loadTsv(Path)} keeps everything in memory (synthetic suites);
 * {@link #openLazy(Path)} indexes line offsets once and reads only requested rows (large LME tables).
 * If an external vector for an id is missing the {@link ExternalProvider} falls back to {@link #hashEmbed} with the
 * table's dimension and counts the fallback.
 */
public final class EmbeddingTable {
    private EmbeddingTable() {}

    public interface Source extends AutoCloseable {
        float[] get(String id); // returns a unit-normalised vector or null
        int dim();
        int size();
        boolean has(String id);
        @Override default void close() {}
    }

    public interface Provider {
        float[] embedPassage(String key, String text);
        float[] embedQuery(String key, String text);
        int dim();
        String name();
        long fallbackCount();
        default void resetFallbackCount() {}
    }

    // ------------------------------------------------------------------ format helpers

    public static float[] normalize(float[] v) {
        if (v == null) return null;
        double s = 0;
        for (float x : v) s += (double) x * x;
        double norm = Math.sqrt(s);
        if (norm <= 1e-12) return v;
        float[] out = new float[v.length];
        for (int i = 0; i < v.length; i++) out[i] = (float) (v[i] / norm);
        return out;
    }

    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length != b.length) return 0;
        double d = 0;
        for (int i = 0; i < a.length; i++) d += (double) a[i] * b[i];
        return d;
    }

    public static byte[] encodeF32(float[] v) {
        byte[] out = new byte[v.length * 4];
        for (int i = 0; i < v.length; i++) {
            int bits = Float.floatToRawIntBits(v[i]);
            out[i * 4] = (byte) bits;
            out[i * 4 + 1] = (byte) (bits >>> 8);
            out[i * 4 + 2] = (byte) (bits >>> 16);
            out[i * 4 + 3] = (byte) (bits >>> 24);
        }
        return out;
    }

    public static float[] decodeF32(byte[] data, int dim) {
        float[] v = new float[dim];
        int n = Math.min(dim, data.length / 4);
        for (int i = 0; i < n; i++) {
            int bits = (data[i * 4] & 0xFF) | ((data[i * 4 + 1] & 0xFF) << 8)
                    | ((data[i * 4 + 2] & 0xFF) << 16) | ((data[i * 4 + 3] & 0xFF) << 24);
            v[i] = Float.intBitsToFloat(bits);
        }
        return v;
    }

    /** int8 symmetric quantisation: 4-byte little-endian float scale followed by dim signed bytes. */
    public static byte[] encodeI8(float[] v) {
        float maxAbs = 0;
        for (float x : v) maxAbs = Math.max(maxAbs, Math.abs(x));
        float scale = maxAbs <= 1e-12f ? 1f : maxAbs / 127f;
        byte[] out = new byte[4 + v.length];
        int bits = Float.floatToRawIntBits(scale);
        out[0] = (byte) bits; out[1] = (byte) (bits >>> 8); out[2] = (byte) (bits >>> 16); out[3] = (byte) (bits >>> 24);
        for (int i = 0; i < v.length; i++) {
            int q = Math.round(v[i] / scale);
            if (q > 127) q = 127; else if (q < -127) q = -127;
            out[4 + i] = (byte) q;
        }
        return out;
    }

    public static float[] decodeI8(byte[] data, int dim) {
        float scale = Float.intBitsToFloat((data[0] & 0xFF) | ((data[1] & 0xFF) << 8) | ((data[2] & 0xFF) << 16) | ((data[3] & 0xFF) << 24));
        float[] v = new float[dim];
        int n = Math.min(dim, data.length - 4);
        for (int i = 0; i < n; i++) v[i] = (data[4 + i]) * scale; // byte is signed
        return v;
    }

    public static byte[] decodeBase64(String s) {
        return Base64.getDecoder().decode(s.trim());
    }

    public static String encodeF32Base64(float[] v) {
        return Base64.getEncoder().encodeToString(encodeF32(v));
    }

    /** Parses a TSV row (without trailing newline) into {id, normalised vector}; null for blank/comment rows. */
    public static Object[] parseRow(String line) {
        if (line == null) return null;
        int len = line.length();
        while (len > 0 && (line.charAt(len - 1) == '\n' || line.charAt(len - 1) == '\r')) len--;
        if (len == 0) return null;
        if (line.charAt(0) == '#') return null;
        int tab = line.indexOf('\t', 0);
        if (tab <= 0 || tab >= len) throw new IllegalArgumentException("Embedding row must be id<TAB>vector");
        String id = line.substring(0, tab).strip();
        String rest = line.substring(tab + 1, len).strip();
        if (id.isEmpty() || rest.isEmpty()) throw new IllegalArgumentException("Embedding row must be id<TAB>vector");
        float[] vec;
        if (rest.startsWith("b64:") || rest.startsWith("base64:")) {
            int c = rest.indexOf(':');
            byte[] raw = Base64.getDecoder().decode(rest.substring(c + 1).trim());
            if (raw.length % 4 != 0) throw new IllegalArgumentException("Base64 float32 payload length not divisible by 4 for " + id);
            vec = decodeF32(raw, raw.length / 4);
        } else {
            String[] parts = rest.split("\\s+");
            vec = new float[parts.length];
            for (int i = 0; i < parts.length; i++) vec[i] = Float.parseFloat(parts[i]);
        }
        return new Object[]{id, normalize(vec)};
    }

    public static String formatRowText(String id, float[] v) {
        StringBuilder sb = new StringBuilder(id).append('\t');
        for (int i = 0; i < v.length; i++) {
            if (i > 0) sb.append(' ');
            sb.append(v[i]);
        }
        return sb.toString();
    }

    public static String formatRowBase64(String id, float[] v) {
        return id + "\tb64:" + encodeF32Base64(v);
    }

    // ------------------------------------------------------------------ in-memory table

    /** In-memory table loaded from a TSV file or built programmatically. */
    public static final class MemSource implements Source {
        private final Map<String, float[]> map = new HashMap<>();
        private int dim = 0;

        public void put(String id, float[] vec) {
            float[] n = normalize(vec);
            if (dim == 0) dim = n.length;
            map.put(id, n);
        }

        public static MemSource load(Path path) throws IOException {
            MemSource t = new MemSource();
            try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                String line;
                while ((line = br.readLine()) != null) {
                    Object[] row = parseRow(line);
                    if (row == null) continue;
                    t.put((String) row[0], (float[]) row[1]);
                }
            }
            return t;
        }

        @Override public float[] get(String id) { return id == null ? null : map.get(id); }
        @Override public int dim() { return dim; }
        @Override public int size() { return map.size(); }
        @Override public boolean has(String id) { return id != null && map.containsKey(id); }
        public boolean contains(String id) { return has(id); }
        public Map<String, float[]> asMap() { return map; }
    }

    /** Convenience: load a TSV into an in-memory source. */
    public static MemSource loadTsv(Path path) throws IOException {
        return MemSource.load(path);
    }

    public static void writeTsv(Path path, Map<String, float[]> rows, boolean base64) throws IOException {
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, float[]> e : rows.entrySet()) {
            sb.append(base64 ? formatRowBase64(e.getKey(), e.getValue()) : formatRowText(e.getKey(), e.getValue())).append('\n');
        }
        Files.writeString(path, sb.toString(), StandardCharsets.UTF_8);
    }

    // ------------------------------------------------------------------ lazy random-access table

    /** Offset-indexed TSV source: one sequential pass builds id→file offset, rows are read on demand. */
    public static final class LazySource implements Source {
        private final RandomAccessFile raf;
        private final Map<String, Long> offsets = new HashMap<>();
        private final LinkedHashMap<String, float[]> cache = new LinkedHashMap<>(256, 0.75f, true) {
            @Override protected boolean removeEldestEntry(Map.Entry<String, float[]> eldest) { return size() > 2048; }
        };
        private int dim = 0;

        private LazySource(RandomAccessFile raf) { this.raf = raf; }

        public static LazySource open(Path path) throws IOException {
            RandomAccessFile raf = new RandomAccessFile(path.toFile(), "r");
            LazySource t = new LazySource(raf);
            t.buildIndex();
            return t;
        }

        private void buildIndex() throws IOException {
            long fileLen = raf.length();
            raf.seek(0);
            byte[] buf = new byte[1 << 16];
            ByteArrayOutputStream line = new ByteArrayOutputStream(512);
            long lineStart = 0, pos = 0;
            while (pos < fileLen) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, fileLen - pos));
                if (n <= 0) break;
                for (int i = 0; i < n; i++) {
                    byte b = buf[i];
                    if (b == '\n') {
                        indexLine(lineStart, line);
                        line.reset();
                        lineStart = pos + 1;
                    } else {
                        line.write(b);
                    }
                    pos++;
                }
            }
            if (line.size() > 0) indexLine(lineStart, line);
            raf.seek(0);
            // determine dimensionality from the first indexed row
            if (!offsets.isEmpty()) {
                String firstId = offsets.keySet().iterator().next();
                float[] v = get(firstId);
                if (v != null) dim = v.length;
            }
        }

        private void indexLine(long offset, ByteArrayOutputStream line) {
            byte[] bytes = line.toByteArray();
            int len = bytes.length;
            while (len > 0 && (bytes[len - 1] == '\r')) len--;
            if (len == 0 || bytes[0] == '#') return;
            int tab = -1;
            for (int i = 0; i < len; i++) if (bytes[i] == '\t') { tab = i; break; }
            if (tab <= 0) return;
            String id = new String(bytes, 0, tab, StandardCharsets.UTF_8).strip();
            if (id.isEmpty()) return;
            offsets.put(id, offset);
        }

        private float[] readLineAt(long offset) throws IOException {
            raf.seek(offset);
            ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
            int prev = -1;
            while (true) {
                int b = raf.read();
                if (b < 0) break;
                if (b == '\n') break;
                bos.write(b);
                prev = b;
            }
            if (prev == '\r') { byte[] a = bos.toByteArray(); bos.reset(); bos.write(a, 0, a.length - 1); }
            String line = new String(bos.toByteArray(), StandardCharsets.UTF_8);
            Object[] row = parseRow(line);
            return row == null ? null : (float[]) row[1];
        }

        @Override public synchronized float[] get(String id) {
            if (id == null) return null;
            float[] c = cache.get(id);
            if (c != null) return c;
            Long off = offsets.get(id);
            if (off == null) return null;
            try {
                float[] v = readLineAt(off);
                if (v != null) {
                    cache.put(id, v);
                    if (dim == 0) dim = v.length;
                }
                return v;
            } catch (IOException e) {
                throw new IllegalStateException("failed reading embedding row " + id, e);
            }
        }

        @Override public int dim() { return dim; }
        @Override public int size() { return offsets.size(); }
        @Override public boolean has(String id) { return id != null && offsets.containsKey(id); }
        public boolean contains(String id) { return has(id); }
        @Override public void close() { try { raf.close(); } catch (IOException ignored) {} }
    }

    public static LazySource openLazy(Path path) throws IOException {
        return LazySource.open(path);
    }

    // ------------------------------------------------------------------ deterministic local hash embeddings

    private static long mix64(long z) {
        z = (z ^ (z >>> 30)) * 0xbf58476d1ce4e5b9L;
        z = (z ^ (z >>> 27)) * 0x94d049bb133111ebL;
        return z ^ (z >>> 31);
    }

    private static long hash64(String s, long seed) {
        long h = 0xcbf29ce484222325L ^ seed;
        for (int i = 0; i < s.length(); i++) {
            h ^= s.charAt(i);
            h *= 0x100000001b3L;
        }
        return mix64(h);
    }

    /**
     * Deterministic toy embedding: signed feature hashing of canonical content tokens (weight 1.0) plus character
     * trigrams of Latin tokens of length &gt;= 4 (weight 0.35), L2-normalised. No model, no randomness, CPU only.
     */
    public static float[] hashEmbed(String text, int dim) {
        if (dim <= 0) dim = 128;
        float[] v = new float[dim];
        List<String> terms = GraphText.terms(text);
        for (String t : terms) {
            addHashed(v, "w:" + t, 1.0);
            int n = t.length();
            boolean latin = n >= 4;
            if (latin) {
                for (int i = 0; i < n; i++) {
                    char c = t.charAt(i);
                    if (c < 'a' || c > 'z') { latin = false; break; }
                }
            }
            if (latin) {
                for (int i = 0; i + 3 <= n; i++) addHashed(v, "c:" + t.substring(i, i + 3), 0.35);
            }
        }
        return normalize(v);
    }

    private static void addHashed(float[] v, String feature, double weight) {
        long h = hash64(feature, 0x9E3779B97F4A7C15L);
        int bucket = (int) Math.floorMod(h, v.length);
        float sign = ((h >>> 63) & 1L) == 0 ? 1f : -1f;
        v[bucket] += (float) (sign * weight);
    }

    // ------------------------------------------------------------------ providers

    public static Provider hashedProvider(final int dim) {
        final int d = dim <= 0 ? 128 : dim;
        return new Provider() {
            @Override public float[] embedPassage(String key, String text) { return hashEmbed(text, d); }
            @Override public float[] embedQuery(String key, String text) { return hashEmbed(text, d); }
            @Override public int dim() { return d; }
            @Override public String name() { return "hash_char_word_d" + d; }
            @Override public long fallbackCount() { return 0; }
        };
    }

    public static Provider externalProvider(final Source table, final int fallbackDim, final String sourceName) {
        final AtomicLong fallbacks = new AtomicLong();
        final int tableDim = table.dim() > 0 ? table.dim() : (fallbackDim <= 0 ? 128 : fallbackDim);
        return new Provider() {
            private float[] lookup(String key, String text) {
                float[] v = key == null || key.isEmpty() ? null : table.get(key);
                if (v != null && v.length > 0) return v;
                fallbacks.incrementAndGet();
                return hashEmbed(text, tableDim);
            }
            @Override public float[] embedPassage(String key, String text) { return lookup(key, text); }
            @Override public float[] embedQuery(String key, String text) { return lookup(key, text); }
            @Override public int dim() { return tableDim; }
            @Override public String name() { return sourceName; }
            @Override public long fallbackCount() { return fallbacks.get(); }
            @Override public void resetFallbackCount() { fallbacks.set(0); }
        };
    }
}
