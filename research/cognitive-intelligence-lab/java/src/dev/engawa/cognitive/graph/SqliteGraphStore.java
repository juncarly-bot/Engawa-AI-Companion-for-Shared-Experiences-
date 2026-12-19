package dev.engawa.cognitive.graph;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SQLite-backed graph memory store (JDBC). Schema:
 * <ul>
 *   <li>{@code passages}: content + session/turn + event/valid time + recording time + invalidation/supersede/tombstone
 *       columns (bi-temporal, Graphiti-style columns, no hard delete on update).</li>
 *   <li>{@code entities} + {@code passage_entities}: HippoRAG entity-passage bipartite graph with mention weights.</li>
 *   <li>{@code edges}: provenance-bearing entity-entity edges with the same bi-temporal columns.</li>
 *   <li>{@code postings}: BM25 term postings; view {@code vocab} exposes df/cf.</li>
 *   <li>{@code embeddings}: passage vectors (float32 or int8 BLOB + dim); {@code query_embeddings}: cached query
 *       vectors.</li>
 *   <li>{@code temporal_events}: audit log of supersede/invalidate/delete/rollback operations.</li>
 * </ul>
 * SQL is standard SQLite (no FTS/extension required). All temporal work happens through stamped columns; rows are
 * never physically deleted by temporal operations.
 */
public final class SqliteGraphStore implements GraphStore {
    private final Path path;
    private final GraphConfig cfg;
    private final EmbeddingTable.Provider provider;
    private final Connection conn;
    private boolean inBatch = false;
    private int pendingPostings = 0, pendingMentions = 0, pendingEdges = 0;
    private static final int BATCH_FLUSH = 1500;

    private final Map<String, EntityInfo> entityCache = new HashMap<>();

    private PreparedStatement psInsertPassage, psLastId, psInsertPosting, psUpsertMention, psInsertEntity,
            psSelectEntity, psUpdateEntityType, psInsertEmbedding, psInsertEdge, psUpdateEdgeTemporal, psInsertEvent,
            psSelectPassage, psUpdatePassageSupersede, psUpdatePassageInvalidate, psUpdatePassageDelete,
            psSelectEdge, psSelectOldBySuperseded;

    private static final class EntityInfo {
        long id; String type;
        EntityInfo(long id, String type) { this.id = id; this.type = type; }
    }

    private static final String[] SCHEMA = {
            "CREATE TABLE IF NOT EXISTS meta(key TEXT PRIMARY KEY, value TEXT NOT NULL)",
            "CREATE TABLE IF NOT EXISTS passages(" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, external_id TEXT NOT NULL DEFAULT '', content TEXT NOT NULL," +
                    "session_id TEXT NOT NULL DEFAULT '', turn_idx INTEGER NOT NULL DEFAULT 0, role TEXT NOT NULL DEFAULT ''," +
                    "event_time INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL DEFAULT 0," +
                    "valid_from INTEGER NOT NULL DEFAULT 0, valid_to INTEGER, invalidated_at INTEGER, expired_at INTEGER," +
                    "superseded_by INTEGER, deleted_at INTEGER, has_answer INTEGER NOT NULL DEFAULT 0," +
                    "source_ref TEXT NOT NULL DEFAULT '', slot_key TEXT NOT NULL DEFAULT '', importance REAL NOT NULL DEFAULT 0," +
                    "tags TEXT NOT NULL DEFAULT '', length INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS entities(" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL UNIQUE, type TEXT NOT NULL DEFAULT 'term'," +
                    "df INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE IF NOT EXISTS passage_entities(" +
                    "passage_id INTEGER NOT NULL, entity_id INTEGER NOT NULL, weight REAL NOT NULL," +
                    "PRIMARY KEY(passage_id, entity_id))",
            "CREATE TABLE IF NOT EXISTS edges(" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, src_entity_id INTEGER NOT NULL, relation TEXT NOT NULL DEFAULT 'related'," +
                    "dst_entity_id INTEGER NOT NULL, passage_id INTEGER NOT NULL DEFAULT 0, session_id TEXT NOT NULL DEFAULT ''," +
                    "weight REAL NOT NULL DEFAULT 1.0, event_time INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL DEFAULT 0," +
                    "valid_from INTEGER NOT NULL DEFAULT 0, valid_to INTEGER, invalidated_at INTEGER, expired_at INTEGER," +
                    "superseded_by INTEGER, deleted_at INTEGER)",
            "CREATE TABLE IF NOT EXISTS postings(" +
                    "passage_id INTEGER NOT NULL, term TEXT NOT NULL, tf INTEGER NOT NULL, PRIMARY KEY(passage_id, term))",
            "CREATE VIEW IF NOT EXISTS vocab AS SELECT term, COUNT(*) AS df, SUM(tf) AS cf FROM postings GROUP BY term",
            "CREATE TABLE IF NOT EXISTS embeddings(" +
                    "passage_id INTEGER PRIMARY KEY, dim INTEGER NOT NULL, dtype TEXT NOT NULL, data BLOB NOT NULL)",
            "CREATE TABLE IF NOT EXISTS query_embeddings(" +
                    "key TEXT PRIMARY KEY, dim INTEGER NOT NULL, dtype TEXT NOT NULL, data BLOB NOT NULL, updated_at INTEGER NOT NULL)",
            "CREATE TABLE IF NOT EXISTS temporal_events(" +
                    "id INTEGER PRIMARY KEY AUTOINCREMENT, at INTEGER NOT NULL, kind TEXT NOT NULL, target_type TEXT NOT NULL," +
                    "target_id INTEGER NOT NULL, other_id INTEGER, detail TEXT NOT NULL DEFAULT '')",
            "CREATE INDEX IF NOT EXISTS idx_passages_session ON passages(session_id)",
            "CREATE INDEX IF NOT EXISTS idx_passages_temporal ON passages(valid_from, valid_to)",
            "CREATE INDEX IF NOT EXISTS idx_passages_created ON passages(created_at, invalidated_at)",
            "CREATE INDEX IF NOT EXISTS idx_passages_slot ON passages(slot_key)",
            "CREATE INDEX IF NOT EXISTS idx_passages_external ON passages(external_id)",
            "CREATE INDEX IF NOT EXISTS idx_pe_entity ON passage_entities(entity_id)",
            "CREATE INDEX IF NOT EXISTS idx_edges_src ON edges(src_entity_id)",
            "CREATE INDEX IF NOT EXISTS idx_edges_dst ON edges(dst_entity_id)",
            "CREATE INDEX IF NOT EXISTS idx_edges_temporal ON edges(valid_from, valid_to)",
            "CREATE INDEX IF NOT EXISTS idx_postings_term ON postings(term, passage_id)"
    };

    public SqliteGraphStore(Path path, GraphConfig cfg, EmbeddingTable.Provider provider) throws Exception {
        try {
            Class.forName("org.sqlite.JDBC");
        } catch (ClassNotFoundException e) {
            throw new IllegalStateException("sqlite-jdbc is required on the classpath for SqliteGraphStore", e);
        }
        this.path = path;
        this.cfg = cfg == null ? new GraphConfig() : cfg;
        this.provider = provider == null ? EmbeddingTable.hashedProvider(this.cfg.hashDim) : provider;
        if (path.getParent() != null) Files.createDirectories(path.getParent());
        this.conn = DriverManager.getConnection("jdbc:sqlite:" + path.toAbsolutePath());
        try (Statement st = conn.createStatement()) {
            if (this.cfg.fastSqlite) {
                st.execute("PRAGMA journal_mode=MEMORY");
                st.execute("PRAGMA synchronous=OFF");
                st.execute("PRAGMA temp_store=MEMORY");
                st.execute("PRAGMA cache_size=-16000");
                st.execute("PRAGMA locking_mode=EXCLUSIVE");
            } else {
                st.execute("PRAGMA journal_mode=DELETE");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA temp_store=MEMORY");
                st.execute("PRAGMA cache_size=-8000");
            }
        }
        try (Statement st = conn.createStatement()) {
            for (String sql : SCHEMA) st.execute(sql);
        }
        prepare();
    }

    @Override public GraphConfig config() { return cfg; }
    @Override public EmbeddingTable.Provider embeddingProvider() { return provider; }

    private void prepare() throws SQLException {
        psInsertPassage = conn.prepareStatement(
                "INSERT INTO passages(external_id, content, session_id, turn_idx, role, event_time, created_at, valid_from, valid_to," +
                        " invalidated_at, expired_at, superseded_by, deleted_at, has_answer, source_ref, slot_key, importance, tags, length)" +
                        " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
        psLastId = conn.prepareStatement("SELECT last_insert_rowid()");
        psInsertPosting = conn.prepareStatement("INSERT INTO postings(passage_id, term, tf) VALUES(?,?,?)");
        psUpsertMention = conn.prepareStatement("INSERT OR REPLACE INTO passage_entities(passage_id, entity_id, weight) VALUES(?,?,?)");
        psInsertEntity = conn.prepareStatement("INSERT INTO entities(name, type, df) VALUES(?,?,0)");
        psSelectEntity = conn.prepareStatement("SELECT id, type FROM entities WHERE name=?");
        psUpdateEntityType = conn.prepareStatement("UPDATE entities SET type=? WHERE id=?");
        psInsertEmbedding = conn.prepareStatement("INSERT OR REPLACE INTO embeddings(passage_id, dim, dtype, data) VALUES(?,?,?,?)");
        psInsertEdge = conn.prepareStatement(
                "INSERT INTO edges(src_entity_id, relation, dst_entity_id, passage_id, session_id, weight, event_time, created_at," +
                        " valid_from, valid_to, invalidated_at, expired_at, superseded_by, deleted_at) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)");
        psUpdateEdgeTemporal = conn.prepareStatement(
                "UPDATE edges SET valid_to=?, invalidated_at=?, expired_at=?, superseded_by=? WHERE id=?");
        psInsertEvent = conn.prepareStatement("INSERT INTO temporal_events(at, kind, target_type, target_id, other_id, detail) VALUES(?,?,?,?,?,?)");
        psSelectPassage = conn.prepareStatement("SELECT " + PASSAGE_COLS + " FROM passages WHERE id=?");
        psUpdatePassageSupersede = conn.prepareStatement(
                "UPDATE passages SET valid_to = CASE WHEN valid_to IS NOT NULL AND valid_to < ? THEN valid_to ELSE ? END," +
                        " invalidated_at=?, expired_at=?, superseded_by=? WHERE id=? AND deleted_at IS NULL");
        psUpdatePassageInvalidate = conn.prepareStatement(
                "UPDATE passages SET valid_to = CASE WHEN valid_to IS NULL OR valid_to > ? THEN ? ELSE valid_to END," +
                        " invalidated_at=COALESCE(invalidated_at, ?), expired_at=COALESCE(expired_at, ?) WHERE id=? AND deleted_at IS NULL");
        psUpdatePassageDelete = conn.prepareStatement(
                "UPDATE passages SET deleted_at=?, valid_to = CASE WHEN valid_to IS NULL OR valid_to > ? THEN ? ELSE valid_to END," +
                        " invalidated_at=COALESCE(invalidated_at, ?), expired_at=COALESCE(expired_at, ?) WHERE id=? AND deleted_at IS NULL");
        psSelectEdge = conn.prepareStatement("SELECT " + EDGE_COLS + " FROM edges e JOIN entities s ON s.id=e.src_entity_id JOIN entities d ON d.id=e.dst_entity_id WHERE e.id=?");
        psSelectOldBySuperseded = conn.prepareStatement("SELECT id FROM passages WHERE superseded_by=? ORDER BY id DESC LIMIT 1");
    }

    private static final String PASSAGE_COLS = "id, external_id, content, session_id, turn_idx, role, event_time, created_at, valid_from," +
            " valid_to, invalidated_at, expired_at, superseded_by, deleted_at, has_answer, source_ref, slot_key, importance, tags, length";
    private static final String EDGE_COLS = "e.id, s.name, e.relation, d.name, e.passage_id, e.session_id, e.weight, e.event_time," +
            " e.created_at, e.valid_from, e.valid_to, e.invalidated_at, e.expired_at, e.superseded_by, e.deleted_at";

    // ------------------------------------------------------------------ batching

    @Override public synchronized void beginBatch() throws Exception {
        if (inBatch) return;
        flushBatches();
        conn.setAutoCommit(false);
        inBatch = true;
    }

    @Override public synchronized void endBatch() throws Exception {
        flushBatches();
        if (inBatch) {
            conn.commit();
            conn.setAutoCommit(true);
            inBatch = false;
        }
    }

    private void flushBatches() throws SQLException {
        if (pendingPostings > 0) { psInsertPosting.executeBatch(); psInsertPosting.clearBatch(); pendingPostings = 0; }
        if (pendingMentions > 0) { psUpsertMention.executeBatch(); psUpsertMention.clearBatch(); pendingMentions = 0; }
        if (pendingEdges > 0) { psInsertEdge.executeBatch(); psInsertEdge.clearBatch(); pendingEdges = 0; }
    }

    // ------------------------------------------------------------------ entities

    private long lastId() throws SQLException {
        try (ResultSet rs = psLastId.executeQuery()) { rs.next(); return rs.getLong(1); }
    }

    private long resolveEntity(String name, String type) throws SQLException {
        String n = name == null ? "" : name;
        String tp = type == null || type.isEmpty() ? "term" : type;
        EntityInfo ei = entityCache.get(n);
        if (ei != null) {
            if ("proper".equals(tp) && !"proper".equals(ei.type)) {
                ei.type = "proper";
                psUpdateEntityType.setString(1, "proper");
                psUpdateEntityType.setLong(2, ei.id);
                psUpdateEntityType.executeUpdate();
            }
            return ei.id;
        }
        psSelectEntity.setString(1, n);
        try (ResultSet rs = psSelectEntity.executeQuery()) {
            if (rs.next()) {
                long id = rs.getLong(1);
                String oldType = rs.getString(2);
                if ("proper".equals(tp) && !"proper".equals(oldType)) {
                    psUpdateEntityType.setString(1, "proper");
                    psUpdateEntityType.setLong(2, id);
                    psUpdateEntityType.executeUpdate();
                    oldType = "proper";
                }
                entityCache.put(n, new EntityInfo(id, oldType));
                return id;
            }
        }
        if (inBatch) {
            // keep the entity cache coherent even inside a batch; INSERT is executed immediately
            pendingMentions = Math.max(0, pendingMentions);
        }
        psInsertEntity.setString(1, n);
        psInsertEntity.setString(2, tp);
        psInsertEntity.executeUpdate();
        long id = lastId();
        entityCache.put(n, new EntityInfo(id, tp));
        return id;
    }

    // ------------------------------------------------------------------ passages

    @Override public synchronized long addPassage(Passage p) throws Exception {
        if (inBatch) return addPassageInternal(p);
        boolean own = conn.getAutoCommit();
        if (own) conn.setAutoCommit(false);
        try {
            long id = addPassageInternal(p);
            if (own) conn.commit();
            return id;
        } catch (Exception e) {
            if (own) try { conn.rollback(); } catch (SQLException ignored) {}
            throw e;
        } finally {
            if (own) conn.setAutoCommit(true);
        }
    }

    @Override public synchronized long addUpdate(Passage p, long supersedesId) throws Exception {
        if (supersedesId <= 0) return addPassage(p);
        if (inBatch) {
            long newId = addPassageInternal(p);
            supersedeInternal(supersedesId, newId, p.createdAt, p.validFrom);
            return newId;
        }
        conn.setAutoCommit(false);
        try {
            long newId = addPassageInternal(p);
            supersedeInternal(supersedesId, newId, p.createdAt, p.validFrom);
            conn.commit();
            return newId;
        } catch (Exception e) {
            try { conn.rollback(); } catch (SQLException ignored) {}
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
    }

    private long addPassageInternal(Passage p) throws Exception {
        p.normalizeTimes();
        String content = GraphText.truncate(p.content, cfg.maxContentChars);
        String indexText = GraphText.truncate(content, cfg.maxIndexChars);
        Map<String, Integer> tf = BM25Index.termFreq(indexText);
        int len = 0;
        for (int c : tf.values()) len += c;
        p.length = len;
        psInsertPassage.setString(1, nz(p.externalId));
        psInsertPassage.setString(2, content);
        psInsertPassage.setString(3, nz(p.sessionId));
        psInsertPassage.setInt(4, p.turnIdx);
        psInsertPassage.setString(5, nz(p.role));
        psInsertPassage.setLong(6, p.eventTime);
        psInsertPassage.setLong(7, p.createdAt);
        psInsertPassage.setLong(8, p.validFrom);
        setLong(psInsertPassage, 9, p.validTo);
        setLong(psInsertPassage, 10, p.invalidatedAt);
        setLong(psInsertPassage, 11, p.expiredAt);
        setLong(psInsertPassage, 12, p.supersededBy);
        setLong(psInsertPassage, 13, p.deletedAt);
        psInsertPassage.setInt(14, p.hasAnswer ? 1 : 0);
        psInsertPassage.setString(15, nz(p.sourceRef));
        psInsertPassage.setString(16, nz(p.slotKey));
        psInsertPassage.setDouble(17, p.importance);
        psInsertPassage.setString(18, nz(p.tags));
        psInsertPassage.setInt(19, len);
        psInsertPassage.executeUpdate();
        long id = lastId();
        p.id = id;

        // BM25 postings
        for (Map.Entry<String, Integer> e : tf.entrySet()) {
            psInsertPosting.setLong(1, id);
            psInsertPosting.setString(2, e.getKey());
            psInsertPosting.setInt(3, e.getValue());
            psInsertPosting.addBatch();
            pendingPostings++;
        }
        if (pendingPostings >= BATCH_FLUSH) { psInsertPosting.executeBatch(); psInsertPosting.clearBatch(); pendingPostings = 0; }

        // embedding
        if (cfg.storeEmbeddings) {
            float[] vec = p.embedding != null ? EmbeddingTable.normalize(p.embedding) : provider.embedPassage(nz(p.externalId), indexText);
            if (vec != null && vec.length > 0) {
                byte[] blob;
                String dtype;
                if (cfg.quantizeEmbeddings) { blob = EmbeddingTable.encodeI8(vec); dtype = "i8"; }
                else { blob = EmbeddingTable.encodeF32(vec); dtype = "f32"; }
                psInsertEmbedding.setLong(1, id);
                psInsertEmbedding.setInt(2, vec.length);
                psInsertEmbedding.setString(3, dtype);
                psInsertEmbedding.setBytes(4, blob);
                psInsertEmbedding.executeUpdate();
            }
        }

        // mentions (entity-passage bipartite edges)
        List<Mention> mentions = EntityExtractor.extractPassage(indexText, cfg.maxMentionsPerPassage);
        List<Mention> proper = new ArrayList<>();
        for (Mention m : mentions) {
            long eid = resolveEntity(m.name, m.type);
            psUpsertMention.setLong(1, id);
            psUpsertMention.setLong(2, eid);
            psUpsertMention.setDouble(3, m.weight);
            psUpsertMention.addBatch();
            pendingMentions++;
            if ("proper".equals(m.type) && proper.size() < cfg.maxCooccurrenceEntities) proper.add(m);
        }
        if (pendingMentions >= BATCH_FLUSH) { psUpsertMention.executeBatch(); psUpsertMention.clearBatch(); pendingMentions = 0; }

        // automatic provenance-bearing co-occurrence edges between proper entities in this passage
        if (cfg.cooccurrenceEdges && proper.size() >= 2) {
            for (int i = 0; i + 1 < proper.size(); i++) {
                Mention a = proper.get(i), b = proper.get(i + 1);
                long sa = resolveEntity(a.name, a.type), da = resolveEntity(b.name, b.type);
                if (sa == da) continue;
                Edge ed = new Edge();
                ed.src = a.name; ed.dst = b.name; ed.relation = "co_occurs";
                ed.passageId = id; ed.sessionId = nz(p.sessionId);
                ed.weight = Math.min(a.weight, b.weight);
                ed.eventTime = p.eventTime; ed.createdAt = p.createdAt; ed.validFrom = p.validFrom; ed.validTo = p.validTo;
                insertEdgeInternal(sa, ed, da, true);
            }
        }

        // automatic slot-based supersede (optional; off by default)
        if (cfg.autoSupersedeBySlot && p.slotKey != null && !p.slotKey.isEmpty()) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT id FROM passages WHERE slot_key=? AND id<>? AND deleted_at IS NULL AND invalidated_at IS NULL" +
                            " AND valid_from <= ? AND (valid_to IS NULL OR valid_to > ?) ORDER BY id DESC LIMIT 1")) {
                ps.setString(1, p.slotKey);
                ps.setLong(2, id);
                ps.setLong(3, p.createdAt);
                ps.setLong(4, p.createdAt);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) supersedeInternal(rs.getLong(1), id, p.createdAt, p.validFrom);
                }
            }
        }
        if (!inBatch) flushBatches();
        return id;
    }

    private void setLong(PreparedStatement ps, int idx, Long v) throws SQLException {
        if (v == null) ps.setNull(idx, Types.INTEGER); else ps.setLong(idx, v);
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private boolean supersedeInternal(long oldId, long newId, long knownAt, long newValidFrom) throws Exception {
        psUpdatePassageSupersede.setLong(1, newValidFrom);
        psUpdatePassageSupersede.setLong(2, newValidFrom);
        psUpdatePassageSupersede.setLong(3, knownAt);
        psUpdatePassageSupersede.setLong(4, knownAt);
        psUpdatePassageSupersede.setLong(5, newId);
        psUpdatePassageSupersede.setLong(6, oldId);
        int n = psUpdatePassageSupersede.executeUpdate();
        if (n > 0) logEvent(knownAt, "supersede", "passage", oldId, newId, "valid_to=" + newValidFrom + ",invalidated_at=" + knownAt);
        return n > 0;
    }

    @Override public synchronized boolean supersede(long oldId, long newId, long knownAt) throws Exception {
        Passage nw = getPassage(newId);
        if (nw == null) return false;
        return supersedeInternal(oldId, newId, knownAt, nw.validFrom);
    }

    @Override public synchronized boolean invalidatePassage(long id, long at) throws Exception {
        psUpdatePassageInvalidate.setLong(1, at);
        psUpdatePassageInvalidate.setLong(2, at);
        psUpdatePassageInvalidate.setLong(3, at);
        psUpdatePassageInvalidate.setLong(4, at);
        psUpdatePassageInvalidate.setLong(5, id);
        int n = psUpdatePassageInvalidate.executeUpdate();
        if (n > 0) logEvent(at, "invalidate", "passage", id, null, "invalidated_at=" + at);
        return n > 0;
    }

    @Override public synchronized boolean deletePassage(long id, long at) throws Exception {
        psUpdatePassageDelete.setLong(1, at);
        psUpdatePassageDelete.setLong(2, at);
        psUpdatePassageDelete.setLong(3, at);
        psUpdatePassageDelete.setLong(4, at);
        psUpdatePassageDelete.setLong(5, at);
        psUpdatePassageDelete.setLong(6, id);
        int n = psUpdatePassageDelete.executeUpdate();
        if (n > 0) logEvent(at, "delete", "passage", id, null, "deleted_at=" + at);
        return n > 0;
    }

    @Override public synchronized boolean rollbackUpdate(long newId, long now) throws Exception {
        boolean own = !inBatch && conn.getAutoCommit();
        if (own) conn.setAutoCommit(false);
        try {
            Passage nw = getPassage(newId);
            if (nw == null) { if (own) conn.rollback(); return false; }
            psSelectOldBySuperseded.setLong(1, newId);
            long oldId = -1;
            try (ResultSet rs = psSelectOldBySuperseded.executeQuery()) { if (rs.next()) oldId = rs.getLong(1); }
            if (oldId <= 0) { if (own) conn.rollback(); return false; }
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE passages SET valid_to=NULL, invalidated_at=NULL, expired_at=NULL, superseded_by=NULL WHERE id=?")) {
                ps.setLong(1, oldId);
                ps.executeUpdate();
            }
            // tombstone the rolled-back replacement (history intact, never physically deleted)
            psUpdatePassageDelete.setLong(1, now);
            psUpdatePassageDelete.setLong(2, now);
            psUpdatePassageDelete.setLong(3, now);
            psUpdatePassageDelete.setLong(4, now);
            psUpdatePassageDelete.setLong(5, now);
            psUpdatePassageDelete.setLong(6, newId);
            psUpdatePassageDelete.executeUpdate();
            logEvent(now, "rollback_restore", "passage", oldId, newId, "restored");
            logEvent(now, "rollback_tombstone", "passage", newId, oldId, "deleted_at=" + now);
            if (own) conn.commit();
            return true;
        } catch (Exception e) {
            if (own) try { conn.rollback(); } catch (SQLException ignored) {}
            throw e;
        } finally {
            if (own) conn.setAutoCommit(true);
        }
    }

    private Passage readPassage(ResultSet rs) throws SQLException {
        Passage p = new Passage();
        p.id = rs.getLong(1);
        p.externalId = nz(rs.getString(2));
        p.content = rs.getString(3) == null ? "" : rs.getString(3);
        p.sessionId = nz(rs.getString(4));
        p.turnIdx = rs.getInt(5);
        p.role = nz(rs.getString(6));
        p.eventTime = rs.getLong(7);
        p.createdAt = rs.getLong(8);
        p.validFrom = rs.getLong(9);
        p.validTo = getLong(rs, 10);
        p.invalidatedAt = getLong(rs, 11);
        p.expiredAt = getLong(rs, 12);
        p.supersededBy = getLong(rs, 13);
        p.deletedAt = getLong(rs, 14);
        p.hasAnswer = rs.getInt(15) != 0;
        p.sourceRef = nz(rs.getString(16));
        p.slotKey = nz(rs.getString(17));
        p.importance = rs.getDouble(18);
        p.tags = nz(rs.getString(19));
        p.length = rs.getInt(20);
        return p;
    }

    private static Long getLong(ResultSet rs, int idx) throws SQLException {
        long v = rs.getLong(idx);
        return rs.wasNull() ? null : v;
    }

    @Override public synchronized Passage getPassage(long id) throws Exception {
        psSelectPassage.setLong(1, id);
        try (ResultSet rs = psSelectPassage.executeQuery()) {
            if (!rs.next()) return null;
            return readPassage(rs);
        }
    }

    @Override public synchronized List<Passage> queryPassages(TimeQuery q) throws Exception {
        List<Object> params = new ArrayList<>();
        String where = q.sql("d", params);
        String sql = "SELECT " + col("d.") + " FROM passages d WHERE " + where + " ORDER BY d.id";
        List<Passage> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readPassage(rs));
            }
        }
        return out;
    }

    private static String col(String alias) {
        StringBuilder sb = new StringBuilder();
        String[] cols = PASSAGE_COLS.split(",");
        for (int i = 0; i < cols.length; i++) {
            if (i > 0) sb.append(',');
            sb.append(alias).append(cols[i].trim());
        }
        return sb.toString();
    }

    private static void bind(PreparedStatement ps, List<Object> params) throws SQLException {
        for (int i = 0; i < params.size(); i++) {
            Object o = params.get(i);
            if (o instanceof Long l) ps.setLong(i + 1, l);
            else if (o instanceof Integer n) ps.setInt(i + 1, n);
            else ps.setString(i + 1, String.valueOf(o));
        }
    }

    @Override public synchronized long countAllPassages() throws Exception {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM passages")) {
            rs.next(); return rs.getLong(1);
        }
    }

    // ------------------------------------------------------------------ edges

    private long insertEdgeInternal(long srcId, Edge e, long dstId, boolean batch) throws SQLException {
        e.normalizeTimes();
        psInsertEdge.setLong(1, srcId);
        psInsertEdge.setString(2, nz(e.relation));
        psInsertEdge.setLong(3, dstId);
        psInsertEdge.setLong(4, e.passageId);
        psInsertEdge.setString(5, nz(e.sessionId));
        psInsertEdge.setDouble(6, e.weight);
        psInsertEdge.setLong(7, e.eventTime);
        psInsertEdge.setLong(8, e.createdAt);
        psInsertEdge.setLong(9, e.validFrom);
        setLong(psInsertEdge, 10, e.validTo);
        setLong(psInsertEdge, 11, e.invalidatedAt);
        setLong(psInsertEdge, 12, e.expiredAt);
        setLong(psInsertEdge, 13, e.supersededBy);
        setLong(psInsertEdge, 14, e.deletedAt);
        if (batch) {
            psInsertEdge.addBatch();
            pendingEdges++;
            if (pendingEdges >= BATCH_FLUSH) { psInsertEdge.executeBatch(); psInsertEdge.clearBatch(); pendingEdges = 0; }
            return 0;
        }
        psInsertEdge.executeUpdate();
        return lastId();
    }

    @Override public synchronized long addEdge(Edge e) throws Exception {
        long srcId = resolveEntity(e.src, "proper");
        long dstId = resolveEntity(e.dst, "proper");
        boolean own = !inBatch && conn.getAutoCommit();
        if (own) conn.setAutoCommit(false);
        try {
            long id = insertEdgeInternal(srcId, e, dstId, false);
            if (own) conn.commit();
            return id;
        } catch (Exception ex) {
            if (own) try { conn.rollback(); } catch (SQLException ignored) {}
            throw ex;
        } finally {
            if (own) conn.setAutoCommit(true);
        }
    }

    @Override public synchronized long addUpdateEdge(Edge e, long supersedesEdgeId) throws Exception {
        if (supersedesEdgeId <= 0) return addEdge(e);
        long srcId = resolveEntity(e.src, "proper");
        long dstId = resolveEntity(e.dst, "proper");
        boolean own = !inBatch && conn.getAutoCommit();
        if (own) conn.setAutoCommit(false);
        try {
            long id = insertEdgeInternal(srcId, e, dstId, false);
            e.normalizeTimes();
            psUpdateEdgeTemporal.setLong(1, e.validFrom);
            psUpdateEdgeTemporal.setLong(2, e.createdAt);
            psUpdateEdgeTemporal.setLong(3, e.createdAt);
            psUpdateEdgeTemporal.setLong(4, id);
            psUpdateEdgeTemporal.setLong(5, supersedesEdgeId);
            int n = psUpdateEdgeTemporal.executeUpdate();
            if (n > 0) logEvent(e.createdAt, "supersede", "edge", supersedesEdgeId, id, "valid_to=" + e.validFrom);
            if (own) conn.commit();
            return id;
        } catch (Exception ex) {
            if (own) try { conn.rollback(); } catch (SQLException ignored) {}
            throw ex;
        } finally {
            if (own) conn.setAutoCommit(true);
        }
    }

    @Override public synchronized boolean invalidateEdge(long id, long at) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE edges SET valid_to = CASE WHEN valid_to IS NULL OR valid_to > ? THEN ? ELSE valid_to END," +
                        " invalidated_at=COALESCE(invalidated_at, ?), expired_at=COALESCE(expired_at, ?) WHERE id=? AND deleted_at IS NULL")) {
            ps.setLong(1, at); ps.setLong(2, at); ps.setLong(3, at); ps.setLong(4, at); ps.setLong(5, id);
            int n = ps.executeUpdate();
            if (n > 0) logEvent(at, "invalidate", "edge", id, null, "invalidated_at=" + at);
            return n > 0;
        }
    }

    @Override public synchronized boolean deleteEdge(long id, long at) throws Exception {
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE edges SET deleted_at=?, valid_to = CASE WHEN valid_to IS NULL OR valid_to > ? THEN ? ELSE valid_to END," +
                        " invalidated_at=COALESCE(invalidated_at, ?), expired_at=COALESCE(expired_at, ?) WHERE id=? AND deleted_at IS NULL")) {
            ps.setLong(1, at); ps.setLong(2, at); ps.setLong(3, at); ps.setLong(4, at); ps.setLong(5, at); ps.setLong(6, id);
            int n = ps.executeUpdate();
            if (n > 0) logEvent(at, "delete", "edge", id, null, "deleted_at=" + at);
            return n > 0;
        }
    }

    @Override public synchronized boolean rollbackEdgeUpdate(long newEdgeId, long now) throws Exception {
        Edge nw = getEdge(newEdgeId);
        if (nw == null) return false;
        long oldId = -1;
        try (PreparedStatement ps = conn.prepareStatement("SELECT id FROM edges WHERE superseded_by=? ORDER BY id DESC LIMIT 1")) {
            ps.setLong(1, newEdgeId);
            try (ResultSet rs = ps.executeQuery()) { if (rs.next()) oldId = rs.getLong(1); }
        }
        if (oldId <= 0) return false;
        try (PreparedStatement ps = conn.prepareStatement("UPDATE edges SET valid_to=NULL, invalidated_at=NULL, expired_at=NULL, superseded_by=NULL WHERE id=?")) {
            ps.setLong(1, oldId); ps.executeUpdate();
        }
        deleteEdge(newEdgeId, now);
        logEvent(now, "rollback_restore", "edge", oldId, newEdgeId, "restored");
        return true;
    }

    private Edge readEdge(ResultSet rs) throws SQLException {
        Edge e = new Edge();
        e.id = rs.getLong(1);
        e.src = nz(rs.getString(2));
        e.relation = nz(rs.getString(3));
        e.dst = nz(rs.getString(4));
        e.passageId = rs.getLong(5);
        e.sessionId = nz(rs.getString(6));
        e.weight = rs.getDouble(7);
        e.eventTime = rs.getLong(8);
        e.createdAt = rs.getLong(9);
        e.validFrom = rs.getLong(10);
        e.validTo = getLong(rs, 11);
        e.invalidatedAt = getLong(rs, 12);
        e.expiredAt = getLong(rs, 13);
        e.supersededBy = getLong(rs, 14);
        e.deletedAt = getLong(rs, 15);
        return e;
    }

    @Override public synchronized Edge getEdge(long id) throws Exception {
        psSelectEdge.setLong(1, id);
        try (ResultSet rs = psSelectEdge.executeQuery()) {
            if (!rs.next()) return null;
            return readEdge(rs);
        }
    }

    @Override public synchronized List<Edge> queryEdges(TimeQuery q) throws Exception {
        List<Object> params = new ArrayList<>();
        String where = q.sql("e", params);
        String sql = "SELECT " + EDGE_COLS + " FROM edges e JOIN entities s ON s.id=e.src_entity_id JOIN entities d ON d.id=e.dst_entity_id WHERE "
                + where + " ORDER BY e.id";
        List<Edge> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) out.add(readEdge(rs));
            }
        }
        return out;
    }

    @Override public synchronized List<Map<String, Object>> temporalEvents() throws Exception {
        List<Map<String, Object>> out = new ArrayList<>();
        try (Statement st = conn.createStatement();
             ResultSet rs = st.executeQuery("SELECT id, at, kind, target_type, target_id, other_id, detail FROM temporal_events ORDER BY id")) {
            while (rs.next()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("id", rs.getLong(1)); m.put("at", rs.getLong(2)); m.put("kind", rs.getString(3));
                m.put("target_type", rs.getString(4)); m.put("target_id", rs.getLong(5));
                long other = rs.getLong(6); m.put("other_id", rs.wasNull() ? null : other);
                m.put("detail", rs.getString(7));
                out.add(m);
            }
        }
        return out;
    }

    private void logEvent(long at, String kind, String targetType, long targetId, Long otherId, String detail) throws SQLException {
        psInsertEvent.setLong(1, at);
        psInsertEvent.setString(2, kind);
        psInsertEvent.setString(3, targetType);
        psInsertEvent.setLong(4, targetId);
        setLong(psInsertEvent, 5, otherId);
        psInsertEvent.setString(6, detail == null ? "" : detail);
        psInsertEvent.executeUpdate();
    }

    // ------------------------------------------------------------------ index loading

    @Override public synchronized GraphIndex loadIndex(TimeQuery q) throws Exception {
        // 1. passages
        List<Object> params = new ArrayList<>();
        String where = q.sql("d", params);
        List<Passage> rows = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + col("d.") + " FROM passages d WHERE " + where + " ORDER BY d.id")) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) rows.add(readPassage(rs));
            }
        }
        GraphIndex.Builder b = new GraphIndex.Builder(cfg.bm25K1, cfg.bm25B);
        Map<Long, Integer> idToDoc = new HashMap<>(Math.max(16, rows.size() * 2));
        for (int i = 0; i < rows.size(); i++) {
            Passage p = rows.get(i);
            b.addPassage(p, null);
            idToDoc.put(p.id, i);
        }
        if (rows.isEmpty()) return b.build();

        // 2. postings
        params = new ArrayList<>();
        where = q.sql("d", params);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT p.passage_id, p.term, p.tf FROM postings p JOIN passages d ON d.id=p.passage_id WHERE " + where)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Integer doc = idToDoc.get(rs.getLong(1));
                    if (doc != null) b.addPosting(doc, rs.getString(2), rs.getInt(3));
                }
            }
        }

        // 3. mentions
        params = new ArrayList<>();
        where = q.sql("d", params);
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT pe.passage_id, e.name, e.type, pe.weight FROM passage_entities pe" +
                        " JOIN passages d ON d.id=pe.passage_id JOIN entities e ON e.id=pe.entity_id WHERE " + where)) {
            bind(ps, params);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Integer doc = idToDoc.get(rs.getLong(1));
                    if (doc != null) b.addMention(doc, rs.getString(2), rs.getString(3), rs.getDouble(4));
                }
            }
        }

        // 4. embeddings (decode f32 / i8 BLOB)
        if (cfg.storeEmbeddings) {
            params = new ArrayList<>();
            where = q.sql("d", params);
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT em.passage_id, em.dim, em.dtype, em.data FROM embeddings em JOIN passages d ON d.id=em.passage_id WHERE " + where)) {
                bind(ps, params);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Integer doc = idToDoc.get(rs.getLong(1));
                        if (doc == null) continue;
                        int dim = rs.getInt(2);
                        String dtype = rs.getString(3);
                        byte[] data = rs.getBytes(4);
                        float[] vec;
                        if ("i8".equals(dtype)) vec = EmbeddingTable.decodeI8(data, dim);
                        else vec = EmbeddingTable.decodeF32(data, dim);
                        b.setVector(doc, vec);
                    }
                }
            }
        }

        // 5. edges
        List<Edge> edges = queryEdges(q);
        b.setEdges(edges.toArray(new Edge[0]));
        return b.build();
    }

    // ------------------------------------------------------------------ stats / lifecycle

    @Override public synchronized Map<String, Object> stats() throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("db_bytes", sizeBytes());
        for (String t : new String[]{"passages", "entities", "passage_entities", "edges", "postings", "embeddings", "query_embeddings", "temporal_events"}) {
            try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM " + t)) {
                rs.next(); m.put(t, rs.getLong(1));
            }
        }
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("PRAGMA page_count")) {
            rs.next(); long pages = rs.getLong(1);
            try (Statement st2 = conn.createStatement(); ResultSet rs2 = st2.executeQuery("PRAGMA page_size")) {
                rs2.next(); long ps = rs2.getLong(1);
                m.put("sqlite_pages", pages); m.put("page_size", ps); m.put("sqlite_alloc_bytes", pages * ps);
            }
        }
        return m;
    }

    @Override public long sizeBytes() {
        long sum = 0;
        for (String suffix : new String[]{"", "-wal", "-shm", "-journal"}) {
            try {
                Path p = Path.of(path.toAbsolutePath() + suffix);
                if (Files.exists(p)) sum += Files.size(p);
            } catch (Exception ignored) {}
        }
        return sum;
    }

    @Override public synchronized void vacuum() throws Exception {
        flushBatches();
        if (inBatch) { conn.commit(); }
        try (Statement st = conn.createStatement()) { st.execute("VACUUM"); }
    }

    @Override public synchronized void close() throws Exception {
        try {
            if (inBatch) { flushBatches(); conn.commit(); inBatch = false; conn.setAutoCommit(true); }
            flushBatches();
        } catch (SQLException ignored) {}
        for (PreparedStatement ps : new PreparedStatement[]{psInsertPassage, psLastId, psInsertPosting, psUpsertMention,
                psInsertEntity, psSelectEntity, psUpdateEntityType, psInsertEmbedding, psInsertEdge, psUpdateEdgeTemporal,
                psInsertEvent, psSelectPassage, psUpdatePassageSupersede, psUpdatePassageInvalidate, psUpdatePassageDelete,
                psSelectEdge, psSelectOldBySuperseded}) {
            try { if (ps != null) ps.close(); } catch (SQLException ignored) {}
        }
        try { conn.close(); } catch (SQLException ignored) {}
    }
}
