package dev.engawa.episodic;

import java.io.BufferedReader;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;

/**
 * Evaluation-only dense provider reading precomputed float32 vectors from a TSV file:
 * lines {@code query:<text>\t<base64-float32-le>} and {@code doc:<sourceRef>\t<base64-float32-le>}.
 * The encoder script is scripts/encode_external_vectors.py; model files and vectors stay in temporary storage.
 */
public final class FileEmbeddingProvider implements DenseEmbeddingProvider {
    private final Map<String, float[]> queries = new HashMap<>();
    private final Map<String, float[]> docs = new HashMap<>();
    private int dim = 0;

    public FileEmbeddingProvider(Path path) throws Exception {
        try (BufferedReader br = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
            String line;
            while ((line = br.readLine()) != null) {
                int tab = line.indexOf('\t');
                if (tab <= 0) continue;
                String key = line.substring(0, tab);
                byte[] raw = Base64.getDecoder().decode(line.substring(tab + 1).strip());
                float[] v = decode(raw);
                if (dim == 0) dim = v.length;
                if (v.length != dim) continue;
                if (key.startsWith("query:")) queries.put(key.substring(6), v);
                else if (key.startsWith("doc:")) docs.put(key.substring(4), v);
            }
        }
    }

    private static float[] decode(byte[] raw) {
        int n = raw.length / 4;
        float[] v = new float[n];
        ByteBuffer bb = ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < n; i++) v[i] = bb.getFloat();
        return v;
    }

    public int dimension() { return dim; }
    public int queryCount() { return queries.size(); }
    public int docCount() { return docs.size(); }

    @Override public float[] embedQuery(String query) {
        float[] v = queries.get(query);
        return v == null ? new float[0] : v;
    }

    @Override public float[] embedDocument(String documentText, MemoryRecord record) {
        float[] v = docs.get(record.sourceRef);
        return v == null ? new float[0] : v;
    }
}
