package dev.engawa.cognitive.graph;

import java.util.List;
import java.util.Map;

/**
 * Storage port for graph memory. Retrieval algorithms only depend on {@link GraphIndex}, which any implementation
 * returns from {@link #loadIndex(TimeQuery)}; {@link SqliteGraphStore} is the reference persistent implementation
 * (JDBC SQLite on desktop, adaptable to android.database.sqlite behind the same interface).
 */
public interface GraphStore extends AutoCloseable {
    GraphConfig config();
    EmbeddingTable.Provider embeddingProvider();

    void beginBatch() throws Exception;
    void endBatch() throws Exception;

    long addPassage(Passage p) throws Exception;
    /** Inserts the new passage and supersedes {@code supersedesId} atomically (no hard delete). */
    long addUpdate(Passage p, long supersedesId) throws Exception;
    boolean supersede(long oldId, long newId, long knownAt) throws Exception;
    boolean invalidatePassage(long id, long at) throws Exception;
    /** Tombstones a passage (deleted_at = at); the row and its history remain stored. */
    boolean deletePassage(long id, long at) throws Exception;
    /** Rolls back an update: restores the superseded passage as current and tombstones {@code newId}. */
    boolean rollbackUpdate(long newId, long now) throws Exception;
    Passage getPassage(long id) throws Exception;
    List<Passage> queryPassages(TimeQuery q) throws Exception;
    long countAllPassages() throws Exception;

    long addEdge(Edge e) throws Exception;
    long addUpdateEdge(Edge e, long supersedesEdgeId) throws Exception;
    boolean invalidateEdge(long id, long at) throws Exception;
    boolean deleteEdge(long id, long at) throws Exception;
    boolean rollbackEdgeUpdate(long newEdgeId, long now) throws Exception;
    Edge getEdge(long id) throws Exception;
    List<Edge> queryEdges(TimeQuery q) throws Exception;
    List<Map<String, Object>> temporalEvents() throws Exception;

    GraphIndex loadIndex(TimeQuery q) throws Exception;
    Map<String, Object> stats() throws Exception;
    long sizeBytes();
    void vacuum() throws Exception;

    @Override void close() throws Exception;
}
