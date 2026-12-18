package dev.engawa.episodic;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * SQLite persistence (desktop benchmark / JVM reference). Uses only java.sql so the engine is independent of the
 * driver; sqlite-jdbc is supplied on the benchmark classpath. On Android the same tables are accessed through
 * SQLiteDatabase (ANDROID_INTEGRATION_SPEC.md), not through JDBC.
 */
public final class JdbcSqliteStore implements MemoryStore {
    private static final String HOT_COLS =
            "id,layer,text,provenance,work,person,person_id,slot_key,slot_value,importance,confidence,valence,arousal,emotion,"
            + "created_at,event_at,valid_from,valid_to,status,supersedes,superseded_by,outcome,resolved_at,resolution,due_at,"
            + "repeat_count,merge_key,variants,access_count,last_access_at,pinned,media_ms,tags,source_ref,hash,updated_at";
    private static final int HOT_N = 36;
    private static final String HOT_MARKS = "?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?";

    private final Path path;
    private Connection conn;
    private final Map<String, Integer> tokenIds = new HashMap<>();

    public JdbcSqliteStore(Path path) {
        this.path = path.toAbsolutePath();
        try { Class.forName("org.sqlite.JDBC"); }
        catch (ClassNotFoundException e) { throw new IllegalStateException("sqlite-jdbc is not on the classpath (bench/build script downloads it): " + e, e); }
    }

    @Override public void open() {
        try {
            if (path.getParent() != null) Files.createDirectories(path.getParent());
            conn = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA synchronous=NORMAL");
                st.execute("PRAGMA temp_store=MEMORY");
                st.execute("PRAGMA cache_size=-8000");
                st.execute("PRAGMA busy_timeout=5000");
                for (String ddl : SqliteSchema.DDL) st.execute(ddl);
            }
        } catch (Exception e) { throw new IllegalStateException("Cannot open SQLite store " + path, e); }
    }

    public Path path() { return path; }

    @Override public void close() {
        if (conn == null) return;
        try {
            if (!conn.getAutoCommit()) conn.rollback();
            conn.close();
        } catch (SQLException ignored) {
        } finally { conn = null; }
    }
    @Override public boolean persistent() { return true; }

    @Override public void begin() {
        try { if (conn.getAutoCommit()) conn.setAutoCommit(false); }
        catch (SQLException e) { throw wrap(e); }
    }
    @Override public void commit() {
        try { if (!conn.getAutoCommit()) { conn.commit(); conn.setAutoCommit(true); } }
        catch (SQLException e) { throw wrap(e); }
    }
    @Override public void rollback() {
        try { if (!conn.getAutoCommit()) { conn.rollback(); conn.setAutoCommit(true); } }
        catch (SQLException e) { throw wrap(e); }
    }

    private static RuntimeException wrap(Exception e) { return new IllegalStateException("SQLite failure: " + e.getMessage(), e); }
    private static String st(MemoryRecord.Status s) { return s.name().toLowerCase(Locale.ROOT); }

    // ---------------- hot memories ----------------

    @Override public void putHot(MemoryRecord r) {
        String sql = "INSERT OR REPLACE INTO hot_memories (" + HOT_COLS + ") VALUES (" + HOT_MARKS + ")";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int k = 1;
            ps.setLong(k++, r.id);
            ps.setString(k++, r.layer.name());
            ps.setString(k++, r.text);
            ps.setString(k++, r.provenance.name());
            ps.setString(k++, nz(r.work));
            ps.setString(k++, nz(r.person));
            ps.setString(k++, nz(r.personId));
            ps.setString(k++, nz(r.slotKey));
            ps.setString(k++, nz(r.slotValue));
            ps.setInt(k++, r.importance);
            ps.setInt(k++, r.confidence);
            ps.setDouble(k++, r.valence);
            ps.setDouble(k++, r.arousal);
            ps.setInt(k++, r.emotion);
            ps.setLong(k++, r.createdAt);
            ps.setLong(k++, r.eventAt);
            ps.setLong(k++, r.validFrom);
            ps.setLong(k++, r.validTo);
            ps.setString(k++, r.status.name());
            ps.setLong(k++, r.supersedes);
            ps.setLong(k++, r.supersededBy);
            ps.setString(k++, nz(r.outcome));
            ps.setLong(k++, r.resolvedAt);
            ps.setString(k++, nz(r.resolution));
            ps.setLong(k++, r.dueAt);
            ps.setInt(k++, r.repeatCount);
            ps.setString(k++, nz(r.mergeKey));
            ps.setString(k++, variantsJson(r));
            ps.setInt(k++, r.accessCount);
            ps.setLong(k++, r.lastAccessAt);
            ps.setInt(k++, r.pinned ? 1 : 0);
            ps.setLong(k++, r.mediaMs);
            ps.setString(k++, r.tagsCsv());
            ps.setString(k++, nz(r.sourceRef));
            ps.setString(k++, nz(r.hash));
            ps.setLong(k++, r.updatedAt);
            ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    private static String nz(String s) { return s == null ? "" : s; }

    private static String variantsJson(MemoryRecord r) {
        if (r.variants == null || r.variants.isEmpty()) return "";
        List<Object> vs = new ArrayList<>(r.variants.size());
        for (MemoryRecord.Variant v : r.variants) vs.add(Json.obj("source_id", v.sourceId, "text", v.text));
        return Json.stringify(vs);
    }

    private static MemoryRecord readHot(ResultSet rs) throws SQLException {
        MemoryRecord r = new MemoryRecord();
        int k = 1;
        r.id = rs.getLong(k++);
        r.layer = MemoryRecord.Layer.valueOf(rs.getString(k++));
        r.text = rs.getString(k++);
        r.provenance = MemoryRecord.Provenance.valueOf(rs.getString(k++));
        r.work = nz(rs.getString(k++));
        r.person = nz(rs.getString(k++));
        r.personId = nz(rs.getString(k++));
        r.slotKey = nz(rs.getString(k++));
        r.slotValue = nz(rs.getString(k++));
        r.importance = rs.getInt(k++);
        r.confidence = rs.getInt(k++);
        r.valence = rs.getDouble(k++);
        r.arousal = rs.getDouble(k++);
        r.emotion = rs.getInt(k++);
        r.createdAt = rs.getLong(k++);
        r.eventAt = rs.getLong(k++);
        r.validFrom = rs.getLong(k++);
        r.validTo = rs.getLong(k++);
        r.status = MemoryRecord.Status.valueOf(rs.getString(k++));
        r.supersedes = rs.getLong(k++);
        r.supersededBy = rs.getLong(k++);
        r.outcome = nz(rs.getString(k++));
        r.resolvedAt = rs.getLong(k++);
        r.resolution = nz(rs.getString(k++));
        r.dueAt = rs.getLong(k++);
        r.repeatCount = rs.getInt(k++);
        r.mergeKey = nz(rs.getString(k++));
        String vj = nz(rs.getString(k++));
        if (!vj.isBlank()) {
            for (Object o : (List<?>) Json.parse(vj)) {
                Map<String, Object> vm = Json.map(o);
                r.variants.add(new MemoryRecord.Variant(Json.lng(vm, "source_id", 0), Json.str(vm, "text", "")));
            }
        }
        if (r.variants.isEmpty()) r.variants.add(new MemoryRecord.Variant(r.id, r.text));
        r.accessCount = rs.getInt(k++);
        r.lastAccessAt = rs.getLong(k++);
        r.pinned = rs.getInt(k++) != 0;
        r.mediaMs = rs.getLong(k++);
        r.tags = MemoryRecord.parseTags(rs.getString(k++));
        r.sourceRef = nz(rs.getString(k++));
        r.hash = nz(rs.getString(k++));
        r.updatedAt = rs.getLong(k++);
        return r;
    }

    @Override public MemoryRecord getHot(long id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + HOT_COLS + " FROM hot_memories WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? readHot(rs) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public List<MemoryRecord> allHot() {
        List<MemoryRecord> out = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT " + HOT_COLS + " FROM hot_memories ORDER BY id")) {
            while (rs.next()) out.add(readHot(rs));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public void removeHot(long id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM hot_memories WHERE id=?")) {
            ps.setLong(1, id); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public long countHot() { return scalarLong("SELECT COUNT(*) FROM hot_memories"); }

    // ---------------- cold meta & chunks ----------------

    @Override public void putColdMeta(ColdMeta m) {
        String sql = "INSERT OR REPLACE INTO cold_meta (id,layer,provenance,work,person,person_id,slot_key,importance,confidence,"
                + "event_at,created_at,valid_to,status,chunk_id,outcome,pinned) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            int k = 1;
            ps.setLong(k++, m.id); ps.setString(k++, m.layer.name()); ps.setString(k++, m.provenance.name());
            ps.setString(k++, nz(m.work)); ps.setString(k++, nz(m.person)); ps.setString(k++, nz(m.personId));
            ps.setString(k++, nz(m.slotKey)); ps.setInt(k++, m.importance); ps.setInt(k++, m.confidence);
            ps.setLong(k++, m.eventAt); ps.setLong(k++, m.createdAt); ps.setLong(k++, m.validTo);
            ps.setString(k++, st(m.status)); ps.setInt(k++, m.chunkId); ps.setString(k++, nz(m.outcome));
            ps.setInt(k++, m.pinned ? 1 : 0);
            ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    private static ColdMeta readColdMeta(ResultSet rs) throws SQLException {
        ColdMeta m = new ColdMeta();
        int k = 1;
        m.id = rs.getLong(k++); m.layer = MemoryRecord.Layer.valueOf(rs.getString(k++));
        m.provenance = MemoryRecord.Provenance.valueOf(rs.getString(k++)); m.work = nz(rs.getString(k++));
        m.person = nz(rs.getString(k++)); m.personId = nz(rs.getString(k++)); m.slotKey = nz(rs.getString(k++));
        m.importance = rs.getInt(k++); m.confidence = rs.getInt(k++); m.eventAt = rs.getLong(k++);
        m.createdAt = rs.getLong(k++); m.validTo = rs.getLong(k++);
        m.status = MemoryRecord.Status.valueOf(rs.getString(k++).toUpperCase(Locale.ROOT));
        m.chunkId = rs.getInt(k++); m.outcome = nz(rs.getString(k++)); m.pinned = rs.getInt(k++) != 0;
        return m;
    }

    private static final String COLD_META_COLS =
            "id,layer,provenance,work,person,person_id,slot_key,importance,confidence,event_at,created_at,valid_to,status,chunk_id,outcome,pinned";

    @Override public ColdMeta getColdMeta(long id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + COLD_META_COLS + " FROM cold_meta WHERE id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? readColdMeta(rs) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public List<ColdMeta> allColdMeta() {
        List<ColdMeta> out = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT " + COLD_META_COLS + " FROM cold_meta ORDER BY id")) {
            while (rs.next()) out.add(readColdMeta(rs));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public List<ColdMeta> coldMetaByWork(String work) {
        List<ColdMeta> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT " + COLD_META_COLS + " FROM cold_meta WHERE work=? ORDER BY id")) {
            ps.setString(1, work == null ? "" : work);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(readColdMeta(rs)); }
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public void removeColdMeta(long id) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM cold_meta WHERE id=?")) {
            ps.setLong(1, id); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public long countCold() { return scalarLong("SELECT COUNT(*) FROM cold_meta"); }
    @Override public Set<String> coldWorks() {
        Set<String> out = new LinkedHashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT DISTINCT work FROM cold_meta WHERE work <> ''")) {
            while (rs.next()) out.add(rs.getString(1));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }
    @Override public long countColdByLayer(MemoryRecord.Layer layer) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT COUNT(*) FROM cold_meta WHERE layer=?")) {
            ps.setString(1, layer.name());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public Map<Long, MemoryRecord> readChunk(int chunkId) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT body FROM cold_chunks WHERE chunk_id=?")) {
            ps.setInt(1, chunkId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return new LinkedHashMap<>();
                return GzipCodec.decodeChunk(rs.getBytes(1));
            }
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public void writeChunk(int chunkId, Collection<MemoryRecord> records) {
        byte[] blob = GzipCodec.encodeChunk(records);
        long raw = 0;
        for (MemoryRecord r : records) raw += r.text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length + 160L;
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO cold_chunks (chunk_id,body,raw_bytes,count) VALUES (?,?,?,?)")) {
            ps.setInt(1, chunkId); ps.setBytes(2, blob); ps.setLong(3, raw); ps.setInt(4, records.size());
            ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public void deleteChunk(int chunkId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM cold_chunks WHERE chunk_id=?")) {
            ps.setInt(1, chunkId); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public List<Integer> chunkIds() {
        List<Integer> out = new ArrayList<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT chunk_id FROM cold_chunks ORDER BY chunk_id")) {
            while (rs.next()) out.add(rs.getInt(1));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public long chunkBlobBytes() { return scalarLong("SELECT COALESCE(SUM(LENGTH(body)),0) FROM cold_chunks"); }
    @Override public long chunkRawBytes() { return scalarLong("SELECT COALESCE(SUM(raw_bytes),0) FROM cold_chunks"); }

    // ---------------- cold postings ----------------

    @Override public void putPostings(long memoryId, Map<String, Double> weightedTokens) {
        removePostings(memoryId);
        putPostingsBatch(Map.of(memoryId, weightedTokens));
    }

    private int tokenId(String token, boolean create) throws SQLException {
        Integer id = tokenIds.get(token);
        if (id != null) return id;
        try (PreparedStatement sel = conn.prepareStatement("SELECT token_id FROM tokens WHERE token=?")) {
            sel.setString(1, token);
            try (ResultSet rs = sel.executeQuery()) {
                if (rs.next()) { int tid = rs.getInt(1); tokenIds.put(token, tid); return tid; }
            }
        }
        if (!create) return -1;
        try (PreparedStatement ins = conn.prepareStatement("INSERT INTO tokens(token, df) VALUES (?, 0) ON CONFLICT(token) DO NOTHING")) {
            ins.setString(1, token); ins.executeUpdate();
        }
        try (PreparedStatement sel = conn.prepareStatement("SELECT token_id FROM tokens WHERE token=?")) {
            sel.setString(1, token);
            try (ResultSet rs = sel.executeQuery()) {
                if (!rs.next()) throw new SQLException("token id allocation failed");
                int tid = rs.getInt(1); tokenIds.put(token, tid); return tid;
            }
        }
    }

    @Override public void putPostingsBatch(Map<Long, Map<String, Double>> batch) {
        if (batch.isEmpty()) return;
        boolean own = false;
        try {
            if (conn.getAutoCommit()) { conn.setAutoCommit(false); own = true; }
            Map<Integer, Integer> dfDelta = new HashMap<>();
            try (PreparedStatement ins = conn.prepareStatement("INSERT OR REPLACE INTO postings (token_id,memory_id,weight) VALUES (?,?,?)")) {
                for (Map.Entry<Long, Map<String, Double>> e : batch.entrySet()) {
                    long id = e.getKey();
                    for (Map.Entry<String, Double> t : e.getValue().entrySet()) {
                        int tid = tokenId(t.getKey(), true);
                        ins.setInt(1, tid); ins.setLong(2, id); ins.setDouble(3, t.getValue());
                        ins.addBatch();
                        dfDelta.merge(tid, 1, Integer::sum);
                    }
                    ins.executeBatch();
                }
            }
            try (PreparedStatement up = conn.prepareStatement("UPDATE tokens SET df = df + ? WHERE token_id = ?")) {
                for (Map.Entry<Integer, Integer> e : dfDelta.entrySet()) {
                    up.setInt(1, e.getValue()); up.setInt(2, e.getKey()); up.addBatch();
                }
                up.executeBatch();
            }
            if (own) { conn.commit(); conn.setAutoCommit(true); }
        } catch (SQLException e) {
            try { if (own) { conn.rollback(); conn.setAutoCommit(true); } } catch (SQLException ignored) {}
            throw wrap(e);
        }
    }

    @Override public void removePostings(long memoryId) {
        boolean own = false;
        try {
            List<Integer> oldTokenIds = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement("SELECT token_id FROM postings WHERE memory_id=?")) {
                ps.setLong(1, memoryId);
                try (ResultSet rs = ps.executeQuery()) { while (rs.next()) oldTokenIds.add(rs.getInt(1)); }
            }
            if (oldTokenIds.isEmpty()) return;
            if (conn.getAutoCommit()) { conn.setAutoCommit(false); own = true; }
            try (PreparedStatement del = conn.prepareStatement("DELETE FROM postings WHERE memory_id=?")) {
                del.setLong(1, memoryId); del.executeUpdate();
            }
            try (PreparedStatement up = conn.prepareStatement("UPDATE tokens SET df = MAX(0, df - 1) WHERE token_id=?")) {
                for (int tid : oldTokenIds) { up.setInt(1, tid); up.addBatch(); }
                up.executeBatch();
            }
            if (own) { conn.commit(); conn.setAutoCommit(true); }
        } catch (SQLException e) {
            try { if (own) { conn.rollback(); conn.setAutoCommit(true); } } catch (SQLException ignored) {}
            throw wrap(e);
        }
    }

    @Override public List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter f, int limit) {
        if (tokenIds == null || tokenIds.isEmpty() || limit <= 0) return List.of();
        // CROSS JOIN fixes the join order: drive from the selective posting ranges (token_id, memory_id) and only then
        // probe cold_meta by primary key. Without it SQLite can start from cold_meta (scope OR-global filter) and scan
        // millions of postings via idx_postings_memory.
        StringBuilder sql = new StringBuilder("SELECT p.memory_id, c.chunk_id, SUM(p.weight) AS s FROM postings p "
                + "CROSS JOIN cold_meta c ON c.id = p.memory_id WHERE p.token_id IN (");
        for (int i = 0; i < tokenIds.size(); i++) { if (i > 0) sql.append(','); sql.append('?'); }
        sql.append(')');
        List<Object> args = new ArrayList<>(tokenIds);
        if (f != null) {
            if (!f.work.isEmpty()) {
                sql.append(f.allowGlobalWork ? " AND (c.work = ? OR c.work = '')" : " AND c.work = ?");
                args.add(f.work);
            }
            if (!f.personId.isEmpty()) {
                sql.append(f.allowGlobalPerson ? " AND (c.person_id = ? OR c.person_id = '')" : " AND c.person_id = ?");
                args.add(f.personId);
            }
            if (!f.includeHistory) {
                sql.append(" AND c.status = 'active' AND (c.valid_to = 0 OR c.valid_to > ?)");
                args.add(f.now);
            } else {
                sql.append(" AND c.status IN ('active','superseded')");
            }
        }
        sql.append(" GROUP BY p.memory_id ORDER BY s DESC, p.memory_id DESC LIMIT ?");
        args.add(limit);
        List<ColdHit> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < args.size(); i++) {
                Object a = args.get(i);
                if (a instanceof Long l) ps.setLong(i + 1, l);
                else if (a instanceof Integer n) ps.setInt(i + 1, n);
                else ps.setString(i + 1, String.valueOf(a));
            }
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(new ColdHit(rs.getLong(1), rs.getInt(2), rs.getDouble(3))); }
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public Map<String, TokenStat> tokenStats(java.util.Collection<String> tokens) {
        Map<String, TokenStat> out = new HashMap<>();
        if (tokens == null || tokens.isEmpty()) return out;
        StringBuilder sql = new StringBuilder("SELECT token, token_id, df FROM tokens WHERE token IN (");
        int i = 0;
        for (String ignored : tokens) { if (i++ > 0) sql.append(','); sql.append('?'); }
        sql.append(')');
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            int k = 1;
            for (String t : tokens) ps.setString(k++, t);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String tok = rs.getString(1); int tid = rs.getInt(2);
                    tokenIds.put(tok, tid);
                    out.put(tok, new TokenStat(tid, rs.getLong(3)));
                }
            }
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    @Override public long tokenDf(String token) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT df FROM tokens WHERE token=?")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        } catch (SQLException e) { throw wrap(e); }
    }

    @Override public long coldTokenRows() { return scalarLong("SELECT COUNT(*) FROM postings"); }

    // ---------------- slots ----------------

    @Override public void putSlot(String slotKey, long memoryId, long updatedAt) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO slots (slot_key,memory_id,updated_at) VALUES (?,?,?)")) {
            ps.setString(1, slotKey); ps.setLong(2, memoryId); ps.setLong(3, updatedAt); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public Long getSlot(String slotKey) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT memory_id FROM slots WHERE slot_key=?")) {
            ps.setString(1, slotKey);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public void removeSlot(String slotKey, long memoryId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM slots WHERE slot_key=? AND memory_id=?")) {
            ps.setString(1, slotKey); ps.setLong(2, memoryId); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public Map<String, Long> allSlots() {
        Map<String, Long> out = new LinkedHashMap<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT slot_key, memory_id FROM slots ORDER BY slot_key")) {
            while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }

    // ---------------- tombstones / links ----------------

    @Override public void addTombstone(long id, long at, String reason) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO tombstones (memory_id,deleted_at,reason) VALUES (?,?,?)")) {
            ps.setLong(1, id); ps.setLong(2, at); ps.setString(3, nz(reason)); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public boolean isTombstoned(long id) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT 1 FROM tombstones WHERE memory_id=?")) {
            ps.setLong(1, id);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public Set<Long> tombstoneIds() {
        Set<Long> out = new LinkedHashSet<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT memory_id FROM tombstones")) {
            while (rs.next()) out.add(rs.getLong(1));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }
    @Override public void putLink(long srcId, long dstId, String relation) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO links (src_id,dst_id,relation) VALUES (?,?,?)")) {
            ps.setLong(1, srcId); ps.setLong(2, dstId); ps.setString(3, relation); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public Long linkTarget(long srcId, String relation) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT dst_id FROM links WHERE src_id=? AND relation=?")) {
            ps.setLong(1, srcId); ps.setString(2, relation);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public String linkRelation(long srcId) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT relation FROM links WHERE src_id=?")) {
            ps.setLong(1, srcId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public List<Long> linkSourcesTo(long dstId, String relation) {
        List<Long> out = new ArrayList<>();
        try (PreparedStatement ps = conn.prepareStatement("SELECT src_id FROM links WHERE dst_id=? AND relation=? ORDER BY src_id")) {
            ps.setLong(1, dstId); ps.setString(2, relation);
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) out.add(rs.getLong(1)); }
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }
    @Override public void removeLink(long srcId) {
        try (PreparedStatement ps = conn.prepareStatement("DELETE FROM links WHERE src_id=?")) {
            ps.setLong(1, srcId); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    // ---------------- mentions / meta ----------------

    @Override public void putMention(String key, long lastAt, int count) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO mentions (key,last_at,count) VALUES (?,?,?)")) {
            ps.setString(1, key); ps.setLong(2, lastAt); ps.setInt(3, count); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public long[] getMention(String key) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT last_at, count FROM mentions WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? new long[]{rs.getLong(1), rs.getLong(2)} : null; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public void clearMentions() {
        try (Statement st = conn.createStatement()) { st.executeUpdate("DELETE FROM mentions"); }
        catch (SQLException e) { throw wrap(e); }
    }
    @Override public String getMeta(String key) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT value FROM meta WHERE key=?")) {
            ps.setString(1, key);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getString(1) : null; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public void putMeta(String key, String value) {
        try (PreparedStatement ps = conn.prepareStatement("INSERT OR REPLACE INTO meta (key,value) VALUES (?,?)")) {
            ps.setString(1, key); ps.setString(2, value == null ? "" : value); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    // ---------------- maintenance ----------------

    @Override public void checkpoint() {
        try (Statement st = conn.createStatement()) { st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); }
        catch (SQLException ignored) {}
    }
    @Override public void vacuum() {
        try (Statement st = conn.createStatement()) { st.execute("VACUUM"); }
        catch (SQLException e) { throw wrap(e); }
    }
    @Override public void eraseAll() {
        try {
            boolean own = conn.getAutoCommit();
            if (own) conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA secure_delete=ON");
                for (String t : SqliteSchema.TABLES) st.execute("DELETE FROM " + t);
            }
            if (own) { conn.commit(); conn.setAutoCommit(true); }
            try (Statement st = conn.createStatement()) { st.execute("VACUUM"); st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); }
        } catch (SQLException e) {
            try { conn.rollback(); conn.setAutoCommit(true); } catch (SQLException ignored) {}
            throw wrap(e);
        }
    }
    @Override public long storageBytes() {
        long n = 0;
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            try { Path p = Path.of(path + suffix); if (Files.exists(p)) n += Files.size(p); } catch (Exception ignored) {}
        }
        return n;
    }
    @Override public long checkpointChanges() {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT total_changes()")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) { return 0; }
    }

    private long scalarLong(String sql) {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery(sql)) { return rs.next() ? rs.getLong(1) : 0; }
        catch (SQLException e) { throw wrap(e); }
    }
}
