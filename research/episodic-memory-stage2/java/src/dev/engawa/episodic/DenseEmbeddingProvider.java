package dev.engawa.episodic;

/**
 * Optional dense embedding provider hook. The default engine uses the dependency-free hashed subword/concept
 * embedding in {@link Stage2Text}; an on-device embedder (e.g., quantized static multilingual table / ONNX/TFLite)
 * or an offline evaluation embedder can be injected without changing storage or scoring code. Returned vectors
 * should be L2-normalized and have a consistent dimension.
 */
public interface DenseEmbeddingProvider {
    float[] embedQuery(String query);
    float[] embedDocument(String documentText, MemoryRecord record);
}
