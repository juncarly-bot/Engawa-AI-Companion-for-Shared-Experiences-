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
import java.util.TreeMap;

/**
 * SQLite persistence (desktop benchmark / JVM reference) for the Stage 2 compact schema: compressed chunk-level
 * postings and int8/fp32 chunk centroid vectors. Uses only java.sql; sqlite-jdbc is supplied on the benchmark
 * classpath. Android accesses the same tables through SQLiteDatabase (ANDROID_INTEGRATION_SPEC.md).
 */
public final class JdbcSqliteStore implements MemoryStore {
    private static final String HOT_COLS =
            "id,layer,text,provenance,work,person,person_id,slot_key,slot_value,importance,confidence,valence,arousal,emotion,"
            + "created_at,event_at,valid_from,valid_to,status,supersedes,superseded_by,outcome,resolved_at,resolution,due_at,"
            + "repeat_count,merge_key,variants,access_count,last_access_at,pinned,media_ms,tags,source_ref,hash,updated_at";
    private static final int HOT_N = 36;
    private static final String HOT_MARKS = "?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?";

    private static final String COLD_META_COLS =
            "id,layer,provenance,work,person,person_id,slot_key,importance,confidence,event_at,created_at,valid_to,status,chunk_id,outcome,pinned";

    private final Path path;
    private final boolean fp32Vectors;
    private Connection conn;

    // buffered compact posting updates, flushed in batches (same transaction as the engine's batch when active)
    private final Map<String, Map<Integer, Double>> pendingChunkWeights = new LinkedHashMap<>();
    private final Map<String, Long> pendingDfDelta = new HashMap<>();

    public JdbcSqliteStore(Path path) { this(path, false); }
    public JdbcSqliteStore(Path path, boolean fp32Vectors) {
        this.path = path.toAbsolutePath();
        this.fp32Vectors = fp32Vectors;
        try { Class.forName("org.sqlite.JDBC"); }
        catch (ClassNotFoundException e) { throw new IllegalStateException("sqlite-jdbc is not on the classpath: " + e, e); }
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
                st.execute("PRAGMA auto_vacuum=INCREMENTAL");
                for (String ddl : SqliteSchema.DDL) st.execute(ddl);
            }
        } catch (Exception e) { throw new IllegalStateException("Cannot open SQLite store " + path, e); }
    }

    public Path path() { return path; }

    @Override public void close() {
        if (conn == null) return;
        try {
            flushPostings();
            if (!conn.getAutoCommit()) conn.rollback();
            conn.close();
        } catch (Exception ignored) {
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
    private static String nz(String s) { return s == null ? "" : s; }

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
        String sql = "INSERT OR REPLACE INTO cold_meta (" + COLD_META_COLS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)";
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
        // preserve existing vec if the chunk row already exists (vector is updated separately via putChunkVector)
        String sql = "INSERT INTO cold_chunks (chunk_id,body,raw_bytes,count,vec) VALUES (?,?,?,?,NULL) "
                + "ON CONFLICT(chunk_id) DO UPDATE SET body=excluded.body, raw_bytes=excluded.raw_bytes, count=excluded.count";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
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

    // ---------------- Stage 2 chunk vectors ----------------

    private byte[] encodeVector(float[] v) { return fp32Vectors ? PostingCodec.encodeFp32Vector(v) : PostingCodec.encodeInt8Vector(v); }
    private float[] decodeVector(byte[] b) { return b == null || b.length == 0 ? new float[0] : (fp32Vectors ? PostingCodec.decodeFp32Vector(b) : PostingCodec.decodeInt8Vector(b)); }

    @Override public void putChunkVector(int chunkId, float[] vec) {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE cold_chunks SET vec=? WHERE chunk_id=?")) {
            ps.setBytes(1, vec == null ? null : encodeVector(vec)); ps.setInt(2, chunkId); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public float[] getChunkVector(int chunkId) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT vec FROM cold_chunks WHERE chunk_id=?")) {
            ps.setInt(1, chunkId);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? decodeVector(rs.getBytes(1)) : new float[0]; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public Map<Integer, float[]> allChunkVectors() {
        Map<Integer, float[]> out = new LinkedHashMap<>();
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT chunk_id, vec FROM cold_chunks WHERE vec IS NOT NULL ORDER BY chunk_id")) {
            while (rs.next()) out.put(rs.getInt(1), decodeVector(rs.getBytes(2)));
        } catch (SQLException e) { throw wrap(e); }
        return out;
    }
    @Override public void deleteChunkVector(int chunkId) {
        try (PreparedStatement ps = conn.prepareStatement("UPDATE cold_chunks SET vec=NULL WHERE chunk_id=?")) {
            ps.setInt(1, chunkId); ps.executeUpdate();
        } catch (SQLException e) { throw wrap(e); }
    }

    // ---------------- Stage 2 compact chunk postings ----------------

    @Override public void putChunkPostingsBatch(Map<Integer, ChunkTokenUpdate> batch) {
        if (batch == null) return;
        for (Map.Entry<Integer, ChunkTokenUpdate> ce : batch.entrySet()) {
            int chunkId = ce.getKey();
            ChunkTokenUpdate u = ce.getValue();
            for (Map.Entry<String, Double> e : u.weights.entrySet()) {
                Map<Integer, Double> per = pendingChunkWeights.computeIfAbsent(e.getKey(), k -> new LinkedHashMap<>());
                double nv = per.getOrDefault(chunkId, 0.0) + e.getValue();
                if (Math.abs(nv) < 1e-9) per.remove(chunkId); else per.put(chunkId, nv);
                if (per.isEmpty()) pendingChunkWeights.remove(e.getKey());
            }
            for (Map.Entry<String, Integer> e : u.dfCounts.entrySet()) {
                pendingDfDelta.merge(e.getKey(), (long) e.getValue(), Long::sum);
            }
        }
    }

    @Override public void flushPostings() {
        if (conn == null || (pendingChunkWeights.isEmpty() && pendingDfDelta.isEmpty())) return;
        boolean own = false;
        Set<String> tokens = new LinkedHashSet<>();
        tokens.addAll(pendingChunkWeights.keySet());
        tokens.addAll(pendingDfDelta.keySet());
        try {
            if (conn.getAutoCommit()) { conn.setAutoCommit(false); own = true; }
            String sel = "SELECT df, payload FROM cold_postings WHERE token=?";
            String upsert = "INSERT OR REPLACE INTO cold_postings (token,df,cf,payload) VALUES (?,?,?,?)";
            String del = "DELETE FROM cold_postings WHERE token=?";
            try (PreparedStatement pSel = conn.prepareStatement(sel);
                 PreparedStatement pUp = conn.prepareStatement(upsert);
                 PreparedStatement pDel = conn.prepareStatement(del)) {
                for (String token : tokens) {
                    long oldDf = 0;
                    TreeMap<Integer, Double> weights = new TreeMap<>();
                    pSel.setString(1, token);
                    try (ResultSet rs = pSel.executeQuery()) {
                        if (rs.next()) {
                            oldDf = rs.getLong(1);
                            PostingCodec.ChunkPostingList list = PostingCodec.decodeChunkPostings(rs.getBytes(2));
                            for (int i = 0; i < list.chunkIds.length; i++) weights.put(list.chunkIds[i], (double) list.weights[i]);
                        }
                    }
                    Map<Integer, Double> delta = pendingChunkWeights.get(token);
                    if (delta != null) {
                        for (Map.Entry<Integer, Double> e : delta.entrySet()) {
                            double nv = weights.getOrDefault(e.getKey(), 0.0) + e.getValue();
                            if (nv <= 1e-9) weights.remove(e.getKey()); else weights.put(e.getKey(), nv);
                        }
                    }
                    long df = Math.max(0, oldDf + pendingDfDelta.getOrDefault(token, 0L));
                    if (weights.isEmpty() && df <= 0) {
                        pDel.setString(1, token); pDel.executeUpdate();
                    } else {
                        int n = weights.size();
                        int[] ids = new int[n]; float[] ws = new float[n];
                        int i = 0;
                        for (Map.Entry<Integer, Double> e : weights.entrySet()) { ids[i] = e.getKey(); ws[i] = e.getValue().floatValue(); i++; }
                        pUp.setString(1, token); pUp.setLong(2, df); pUp.setInt(3, n); pUp.setBytes(4, PostingCodec.encodeChunkPostings(ids, ws));
                        pUp.executeUpdate();
                    }
                }
            }
            pendingChunkWeights.clear(); pendingDfDelta.clear();
            if (own) { conn.commit(); conn.setAutoCommit(true); }
        } catch (SQLException e) {
            try { if (own) { conn.rollback(); conn.setAutoCommit(true); } } catch (SQLException ignored) {}
            throw wrap(e);
        }
    }

    @Override public Map<String, ColdTokenStat> coldTokenStats(Collection<String> tokens) {
        Map<String, ColdTokenStat> out = new HashMap<>();
        if (tokens == null || tokens.isEmpty()) return out;
        List<String> list = new ArrayList<>(new LinkedHashSet<>(tokens));
        int batch = 500;
        for (int start = 0; start < list.size(); start += batch) {
            List<String> part = list.subList(start, Math.min(list.size(), start + batch));
            StringBuilder sql = new StringBuilder("SELECT token, df, cf FROM cold_postings WHERE token IN (");
            for (int i = 0; i < part.size(); i++) { if (i > 0) sql.append(','); sql.append('?'); }
            sql.append(')');
            try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                for (int i = 0; i < part.size(); i++) ps.setString(i + 1, part.get(i));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) out.put(rs.getString(1), new ColdTokenStat(rs.getString(1), rs.getLong(2), rs.getLong(3)));
                }
            } catch (SQLException e) { throw wrap(e); }
        }
        return out;
    }

    @Override public List<ColdChunkHit> searchColdChunks(List<String> tokens, Map<String, Double> queryWeights, int limit) {
        if (tokens == null || tokens.isEmpty() || limit <= 0) return List.of();
        List<String> list = new ArrayList<>(new LinkedHashSet<>(tokens));
        Map<Integer, Double> scores = new HashMap<>();
        StringBuilder sql = new StringBuilder("SELECT token, payload FROM cold_postings WHERE token IN (");
        for (int i = 0; i < list.size(); i++) { if (i > 0) sql.append(','); sql.append('?'); }
        sql.append(')');
        try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
            for (int i = 0; i < list.size(); i++) ps.setString(i + 1, list.get(i));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    String token = rs.getString(1);
                    double qw = queryWeights == null ? 1.0 : queryWeights.getOrDefault(token, 1.0);
                    PostingCodec.accumulate(rs.getBytes(2), qw, scores);
                }
            }
        } catch (SQLException e) { throw wrap(e); }
        List<Map.Entry<Integer, Double>> ranked = new ArrayList<>(scores.entrySet());
        ranked.sort((a, b) -> {
            int c = Double.compare(b.getValue(), a.getValue());
            return c != 0 ? c : Integer.compare(a.getKey(), b.getKey());
        });
        List<ColdChunkHit> out = new ArrayList<>();
        for (Map.Entry<Integer, Double> e : ranked) { if (out.size() >= limit) break; out.add(new ColdChunkHit(e.getKey(), e.getValue())); }
        return out;
    }

    @Override public long coldChunkPostingPairs() {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(SUM(cf),0) FROM cold_postings")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public long coldChunkPostingTokens() {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM cold_postings")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public long coldChunkPostingBytes() {
        try (Statement st = conn.createStatement(); ResultSet rs = st.executeQuery("SELECT COALESCE(SUM(LENGTH(token)+LENGTH(payload)+24),0) FROM cold_postings")) {
            return rs.next() ? rs.getLong(1) : 0;
        } catch (SQLException e) { throw wrap(e); }
    }

    // ---------------- legacy row-posting API (not used by the Stage 2 engine) ----------------

    @Override public void putPostings(long memoryId, Map<String, Double> weightedTokens) {}
    @Override public void putPostingsBatch(Map<Long, Map<String, Double>> batch) {}
    @Override public void removePostings(long memoryId) {}
    @Override public List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter f, int limit) { return List.of(); }
    @Override public Map<String, TokenStat> tokenStats(Collection<String> tokens) { return Map.of(); }
    @Override public long tokenDf(String token) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT df FROM cold_postings WHERE token=?")) {
            ps.setString(1, token);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getLong(1) : 0; }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public long coldTokenRows() { return coldChunkPostingPairs(); }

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
        try {
            flushPostings();
            try (Statement st = conn.createStatement()) {
                st.execute("VACUUM");
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
                st.execute("PRAGMA incremental_vacuum");
            }
        } catch (SQLException e) { throw wrap(e); }
    }
    @Override public void eraseAll() {
        try {
            pendingChunkWeights.clear(); pendingDfDelta.clear();
            boolean own = conn.getAutoCommit();
            if (own) conn.setAutoCommit(false);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA secure_delete=ON");
                for (String t : SqliteSchema.TABLES) st.execute("DELETE FROM " + t);
            }
            if (own) { conn.commit(); conn.setAutoCommit(true); }
            try (Statement st = conn.createStatement()) {
                st.execute("VACUUM");
                st.execute("PRAGMA wal_checkpoint(TRUNCATE)");
            }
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
