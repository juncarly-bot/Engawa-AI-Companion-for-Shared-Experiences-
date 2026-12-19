package dev.engawa.episodic;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import java.io.File;
import java.nio.charset.StandardCharsets;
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
 * Android framework SQLite implementation of {@link MemoryStore} for the episodic memory engine (Phase 10).
 * Uses a dedicated database (default "episodic-memory.db") so the existing Store v4 schema and user rows are never
 * modified. The SQL schema and queries mirror the desktop reference implementation (JdbcSqliteStore); the
 * CROSS JOIN candidate query is kept verbatim because it fixes the join order on large posting tables.
 */
public final class AndroidSqliteStore implements MemoryStore {
    public static final String DEFAULT_DB = "episodic-memory.db";
    private static final String HOT_COLS =
            "id,layer,text,provenance,work,person,person_id,slot_key,slot_value,importance,confidence,valence,arousal,emotion,"
                    + "created_at,event_at,valid_from,valid_to,status,supersedes,superseded_by,outcome,resolved_at,resolution,due_at,"
                    + "repeat_count,merge_key,variants,access_count,last_access_at,pinned,media_ms,tags,source_ref,hash,updated_at";
    private static final String[] HOT_COLS_ARR = HOT_COLS.split(",");
    private static final String COLD_COLS =
            "id,layer,provenance,work,person,person_id,slot_key,importance,confidence,event_at,created_at,valid_to,status,chunk_id,outcome,pinned";
    private static final String[] COLD_COLS_ARR = COLD_COLS.split(",");

    private static final class Helper extends SQLiteOpenHelper {
        Helper(Context context, String name) {
            super(context.getApplicationContext(), name, null, 1);
            setWriteAheadLoggingEnabled(true);
        }
        @Override public void onCreate(SQLiteDatabase db) {
            for (String ddl : SqliteSchema.DDL) db.execSQL(ddl);
        }
        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            // Additive idempotent DDL: existing rows are preserved.
            for (String ddl : SqliteSchema.DDL) db.execSQL(ddl);
        }
    }

    private final Context context;
    private final String name;
    private Helper helper;
    private SQLiteDatabase db;
    private boolean txOwned;
    private final Map<String, Integer> tokenIds = new HashMap<>();

    public AndroidSqliteStore(Context context) {
        this(context, DEFAULT_DB);
    }

    public AndroidSqliteStore(Context context, String dbName) {
        this.context = context.getApplicationContext();
        this.name = dbName;
        this.helper = new Helper(this.context, name);
    }

    public String databaseName() { return name; }
    public File databaseFile() { return context.getDatabasePath(name); }
    public SQLiteDatabase database() { ensureOpen(); return db; }

    private void ensureOpen() {
        if (db == null || !db.isOpen()) {
            if (helper == null) helper = new Helper(context, name);
            db = helper.getWritableDatabase();
            try { db.rawQuery("PRAGMA busy_timeout=5000", null).close(); } catch (RuntimeException ignored) {}
            try { db.rawQuery("PRAGMA synchronous=NORMAL", null).close(); } catch (RuntimeException ignored) {}
            try { db.rawQuery("PRAGMA temp_store=MEMORY", null).close(); } catch (RuntimeException ignored) {}
        }
    }

    @Override public void open() {
        ensureOpen();
        for (String ddl : SqliteSchema.DDL) db.execSQL(ddl);
    }

    @Override public void close() {
        try {
            if (db != null && db.inTransaction()) db.endTransaction();
        } catch (RuntimeException ignored) {}
        txOwned = false;
        tokenIds.clear();
        if (helper != null) helper.close();
        db = null;
    }

    @Override public boolean persistent() { return true; }

    // ------------------------------------------------------------------ transactions

    @Override public void begin() {
        ensureOpen();
        if (db.inTransaction()) return;
        db.beginTransaction();
        txOwned = true;
    }

    @Override public void commit() {
        if (db == null) return;
        if (txOwned && db.inTransaction()) {
            db.setTransactionSuccessful();
            db.endTransaction();
        }
        txOwned = false;
    }

    @Override public void rollback() {
        if (db != null && txOwned && db.inTransaction()) db.endTransaction();
        txOwned = false;
        tokenIds.clear();
    }

    @Override public boolean inTransaction() { return db != null && db.inTransaction(); }

    private static RuntimeException wrap(RuntimeException e) {
        return new IllegalStateException("SQLite failure: " + e.getMessage(), e);
    }

    // ------------------------------------------------------------------ hot memories

    private static String nz(String s) { return s == null ? "" : s; }

    private static String variantsJson(MemoryRecord r) {
        if (r.variants == null || r.variants.isEmpty()) return "";
        List<Object> vs = new ArrayList<>(r.variants.size());
        for (MemoryRecord.Variant v : r.variants) vs.add(Json.obj("source_id", v.sourceId, "text", v.text));
        return Json.stringify(vs);
    }

    @Override public void putHot(MemoryRecord r) {
        ensureOpen();
        try {
            ContentValues v = new ContentValues(36);
            v.put("id", r.id);
            v.put("layer", r.layer.name());
            v.put("text", nz(r.text));
            v.put("provenance", r.provenance.name());
            v.put("work", nz(r.work));
            v.put("person", nz(r.person));
            v.put("person_id", nz(r.personId));
            v.put("slot_key", nz(r.slotKey));
            v.put("slot_value", nz(r.slotValue));
            v.put("importance", r.importance);
            v.put("confidence", r.confidence);
            v.put("valence", r.valence);
            v.put("arousal", r.arousal);
            v.put("emotion", r.emotion);
            v.put("created_at", r.createdAt);
            v.put("event_at", r.eventAt);
            v.put("valid_from", r.validFrom);
            v.put("valid_to", r.validTo);
            v.put("status", r.status.name());
            v.put("supersedes", r.supersedes);
            v.put("superseded_by", r.supersededBy);
            v.put("outcome", nz(r.outcome));
            v.put("resolved_at", r.resolvedAt);
            v.put("resolution", nz(r.resolution));
            v.put("due_at", r.dueAt);
            v.put("repeat_count", r.repeatCount);
            v.put("merge_key", nz(r.mergeKey));
            v.put("variants", variantsJson(r));
            v.put("access_count", r.accessCount);
            v.put("last_access_at", r.lastAccessAt);
            v.put("pinned", r.pinned ? 1 : 0);
            v.put("media_ms", r.mediaMs);
            v.put("tags", r.tagsCsv());
            v.put("source_ref", nz(r.sourceRef));
            v.put("hash", nz(r.hash));
            v.put("updated_at", r.updatedAt);
            db.insertWithOnConflict("hot_memories", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (RuntimeException e) { throw wrap(e); }
    }

    private static MemoryRecord readHot(Cursor c) {
        MemoryRecord r = new MemoryRecord();
        r.id = c.getLong(c.getColumnIndexOrThrow("id"));
        r.layer = MemoryRecord.Layer.valueOf(c.getString(c.getColumnIndexOrThrow("layer")));
        r.text = nz(c.getString(c.getColumnIndexOrThrow("text")));
        r.provenance = MemoryRecord.Provenance.valueOf(c.getString(c.getColumnIndexOrThrow("provenance")));
        r.work = nz(c.getString(c.getColumnIndexOrThrow("work")));
        r.person = nz(c.getString(c.getColumnIndexOrThrow("person")));
        r.personId = nz(c.getString(c.getColumnIndexOrThrow("person_id")));
        r.slotKey = nz(c.getString(c.getColumnIndexOrThrow("slot_key")));
        r.slotValue = nz(c.getString(c.getColumnIndexOrThrow("slot_value")));
        r.importance = c.getInt(c.getColumnIndexOrThrow("importance"));
        r.confidence = c.getInt(c.getColumnIndexOrThrow("confidence"));
        r.valence = c.getDouble(c.getColumnIndexOrThrow("valence"));
        r.arousal = c.getDouble(c.getColumnIndexOrThrow("arousal"));
        r.emotion = c.getInt(c.getColumnIndexOrThrow("emotion"));
        r.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        r.eventAt = c.getLong(c.getColumnIndexOrThrow("event_at"));
        r.validFrom = c.getLong(c.getColumnIndexOrThrow("valid_from"));
        r.validTo = c.getLong(c.getColumnIndexOrThrow("valid_to"));
        r.status = MemoryRecord.Status.valueOf(c.getString(c.getColumnIndexOrThrow("status")));
        r.supersedes = c.getLong(c.getColumnIndexOrThrow("supersedes"));
        r.supersededBy = c.getLong(c.getColumnIndexOrThrow("superseded_by"));
        r.outcome = nz(c.getString(c.getColumnIndexOrThrow("outcome")));
        r.resolvedAt = c.getLong(c.getColumnIndexOrThrow("resolved_at"));
        r.resolution = nz(c.getString(c.getColumnIndexOrThrow("resolution")));
        r.dueAt = c.getLong(c.getColumnIndexOrThrow("due_at"));
        r.repeatCount = c.getInt(c.getColumnIndexOrThrow("repeat_count"));
        r.mergeKey = nz(c.getString(c.getColumnIndexOrThrow("merge_key")));
        String vj = nz(c.getString(c.getColumnIndexOrThrow("variants")));
        if (!vj.isBlank()) {
            try {
                Object parsed = Json.parse(vj);
                if (parsed instanceof List<?> list) for (Object o : list) {
                    Map<String, Object> vm = Json.map(o);
                    r.variants.add(new MemoryRecord.Variant(Json.lng(vm, "source_id", 0), Json.str(vm, "text", "")));
                }
            } catch (RuntimeException ignored) {}
        }
        if (r.variants.isEmpty()) r.variants.add(new MemoryRecord.Variant(r.id, r.text));
        r.accessCount = c.getInt(c.getColumnIndexOrThrow("access_count"));
        r.lastAccessAt = c.getLong(c.getColumnIndexOrThrow("last_access_at"));
        r.pinned = c.getInt(c.getColumnIndexOrThrow("pinned")) != 0;
        r.mediaMs = c.getLong(c.getColumnIndexOrThrow("media_ms"));
        r.tags = MemoryRecord.parseTags(c.getString(c.getColumnIndexOrThrow("tags")));
        r.sourceRef = nz(c.getString(c.getColumnIndexOrThrow("source_ref")));
        r.hash = nz(c.getString(c.getColumnIndexOrThrow("hash")));
        r.updatedAt = c.getLong(c.getColumnIndexOrThrow("updated_at"));
        return r;
    }

    @Override public MemoryRecord getHot(long id) {
        ensureOpen();
        try (Cursor c = db.query("hot_memories", HOT_COLS_ARR, "id=?", new String[]{Long.toString(id)}, null, null, null)) {
            return c.moveToFirst() ? readHot(c) : null;
        } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public List<MemoryRecord> allHot() {
        ensureOpen();
        List<MemoryRecord> out = new ArrayList<>();
        try (Cursor c = db.query("hot_memories", HOT_COLS_ARR, null, null, null, null, "id")) {
            while (c.moveToNext()) out.add(readHot(c));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public void removeHot(long id) {
        ensureOpen();
        try { db.delete("hot_memories", "id=?", new String[]{Long.toString(id)}); }
        catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public long countHot() { return scalarLong("SELECT COUNT(*) FROM hot_memories"); }

    // ------------------------------------------------------------------ cold meta & chunks

    private static String lowerStatus(MemoryRecord.Status s) { return s.name().toLowerCase(Locale.ROOT); }

    @Override public void putColdMeta(ColdMeta m) {
        ensureOpen();
        try {
            ContentValues v = new ContentValues(16);
            v.put("id", m.id);
            v.put("layer", m.layer.name());
            v.put("provenance", m.provenance.name());
            v.put("work", nz(m.work));
            v.put("person", nz(m.person));
            v.put("person_id", nz(m.personId));
            v.put("slot_key", nz(m.slotKey));
            v.put("importance", m.importance);
            v.put("confidence", m.confidence);
            v.put("event_at", m.eventAt);
            v.put("created_at", m.createdAt);
            v.put("valid_to", m.validTo);
            v.put("status", lowerStatus(m.status));
            v.put("chunk_id", m.chunkId);
            v.put("outcome", nz(m.outcome));
            v.put("pinned", m.pinned ? 1 : 0);
            db.insertWithOnConflict("cold_meta", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (RuntimeException e) { throw wrap(e); }
    }

    private static ColdMeta readColdMeta(Cursor c) {
        ColdMeta m = new ColdMeta();
        m.id = c.getLong(c.getColumnIndexOrThrow("id"));
        m.layer = MemoryRecord.Layer.valueOf(c.getString(c.getColumnIndexOrThrow("layer")));
        m.provenance = MemoryRecord.Provenance.valueOf(c.getString(c.getColumnIndexOrThrow("provenance")));
        m.work = nz(c.getString(c.getColumnIndexOrThrow("work")));
        m.person = nz(c.getString(c.getColumnIndexOrThrow("person")));
        m.personId = nz(c.getString(c.getColumnIndexOrThrow("person_id")));
        m.slotKey = nz(c.getString(c.getColumnIndexOrThrow("slot_key")));
        m.importance = c.getInt(c.getColumnIndexOrThrow("importance"));
        m.confidence = c.getInt(c.getColumnIndexOrThrow("confidence"));
        m.eventAt = c.getLong(c.getColumnIndexOrThrow("event_at"));
        m.createdAt = c.getLong(c.getColumnIndexOrThrow("created_at"));
        m.validTo = c.getLong(c.getColumnIndexOrThrow("valid_to"));
        m.status = MemoryRecord.Status.valueOf(c.getString(c.getColumnIndexOrThrow("status")).toUpperCase(Locale.ROOT));
        m.chunkId = c.getInt(c.getColumnIndexOrThrow("chunk_id"));
        m.outcome = nz(c.getString(c.getColumnIndexOrThrow("outcome")));
        m.pinned = c.getInt(c.getColumnIndexOrThrow("pinned")) != 0;
        return m;
    }

    @Override public ColdMeta getColdMeta(long id) {
        ensureOpen();
        try (Cursor c = db.query("cold_meta", COLD_COLS_ARR, "id=?", new String[]{Long.toString(id)}, null, null, null)) {
            return c.moveToFirst() ? readColdMeta(c) : null;
        } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public List<ColdMeta> allColdMeta() {
        ensureOpen();
        List<ColdMeta> out = new ArrayList<>();
        try (Cursor c = db.query("cold_meta", COLD_COLS_ARR, null, null, null, null, "id")) {
            while (c.moveToNext()) out.add(readColdMeta(c));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public List<ColdMeta> coldMetaByWork(String work) {
        ensureOpen();
        List<ColdMeta> out = new ArrayList<>();
        try (Cursor c = db.query("cold_meta", COLD_COLS_ARR, "work=?", new String[]{nz(work)}, null, null, "id")) {
            while (c.moveToNext()) out.add(readColdMeta(c));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public void removeColdMeta(long id) {
        ensureOpen();
        try { db.delete("cold_meta", "id=?", new String[]{Long.toString(id)}); }
        catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public long countCold() { return scalarLong("SELECT COUNT(*) FROM cold_meta"); }

    @Override public Set<String> coldWorks() {
        ensureOpen();
        Set<String> out = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("SELECT DISTINCT work FROM cold_meta WHERE work <> ''", null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public long countColdByLayer(MemoryRecord.Layer layer) {
        return scalarLong("SELECT COUNT(*) FROM cold_meta WHERE layer=?", new String[]{layer.name()});
    }

    @Override public Map<Long, MemoryRecord> readChunk(int chunkId) {
        ensureOpen();
        try (Cursor c = db.query("cold_chunks", new String[]{"body"}, "chunk_id=?",
                new String[]{Integer.toString(chunkId)}, null, null, null)) {
            if (!c.moveToFirst()) return new LinkedHashMap<>();
            byte[] blob = c.getBlob(0);
            return blob == null ? new LinkedHashMap<>() : GzipCodec.decodeChunk(blob);
        } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public void writeChunk(int chunkId, Collection<MemoryRecord> records) {
        ensureOpen();
        byte[] blob = GzipCodec.encodeChunk(records);
        long raw = 0;
        for (MemoryRecord r : records) raw += nz(r.text).getBytes(StandardCharsets.UTF_8).length + 160L;
        try {
            ContentValues v = new ContentValues(4);
            v.put("chunk_id", chunkId);
            v.put("body", blob);
            v.put("raw_bytes", raw);
            v.put("count", records.size());
            db.insertWithOnConflict("cold_chunks", null, v, SQLiteDatabase.CONFLICT_REPLACE);
        } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public void deleteChunk(int chunkId) {
        ensureOpen();
        try { db.delete("cold_chunks", "chunk_id=?", new String[]{Integer.toString(chunkId)}); }
        catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public List<Integer> chunkIds() {
        ensureOpen();
        List<Integer> out = new ArrayList<>();
        try (Cursor c = db.rawQuery("SELECT chunk_id FROM cold_chunks ORDER BY chunk_id", null)) {
            while (c.moveToNext()) out.add(c.getInt(0));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public long chunkBlobBytes() { return scalarLong("SELECT COALESCE(SUM(LENGTH(body)),0) FROM cold_chunks"); }
    @Override public long chunkRawBytes() { return scalarLong("SELECT COALESCE(SUM(raw_bytes),0) FROM cold_chunks"); }

    // ------------------------------------------------------------------ cold postings

    @Override public void putPostings(long memoryId, Map<String, Double> weightedTokens) {
        removePostings(memoryId);
        Map<Long, Map<String, Double>> batch = new LinkedHashMap<>();
        batch.put(memoryId, weightedTokens);
        putPostingsBatch(batch);
    }

    private int tokenId(String token, boolean create) {
        Integer cached = tokenIds.get(token);
        if (cached != null) return cached;
        try (Cursor c = db.rawQuery("SELECT token_id FROM tokens WHERE token=?", new String[]{token})) {
            if (c.moveToFirst()) {
                int tid = c.getInt(0);
                tokenIds.put(token, tid);
                return tid;
            }
        }
        if (!create) return -1;
        try {
            ContentValues v = new ContentValues(2);
            v.put("token", token);
            v.put("df", 0);
            db.insertWithOnConflict("tokens", null, v, SQLiteDatabase.CONFLICT_IGNORE);
        } catch (RuntimeException e) { throw wrap(e); }
        try (Cursor c = db.rawQuery("SELECT token_id FROM tokens WHERE token=?", new String[]{token})) {
            if (!c.moveToFirst()) throw new IllegalStateException("token id allocation failed");
            int tid = c.getInt(0);
            tokenIds.put(token, tid);
            return tid;
        }
    }

    @Override public void putPostingsBatch(Map<Long, Map<String, Double>> batch) {
        if (batch == null || batch.isEmpty()) return;
        ensureOpen();
        boolean own = !db.inTransaction();
        if (own) db.beginTransaction();
        try {
            Map<Integer, Integer> dfDelta = new HashMap<>();
            ContentValues v = new ContentValues(3);
            for (Map.Entry<Long, Map<String, Double>> e : batch.entrySet()) {
                long id = e.getKey();
                for (Map.Entry<String, Double> t : e.getValue().entrySet()) {
                    int tid = tokenId(t.getKey(), true);
                    v.clear();
                    v.put("token_id", tid);
                    v.put("memory_id", id);
                    v.put("weight", t.getValue());
                    db.insertWithOnConflict("postings", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                    dfDelta.merge(tid, 1, Integer::sum);
                }
            }
            for (Map.Entry<Integer, Integer> e : dfDelta.entrySet())
                db.execSQL("UPDATE tokens SET df = df + ? WHERE token_id = ?", new Object[]{e.getValue(), e.getKey()});
            if (own) db.setTransactionSuccessful();
        } catch (RuntimeException e) {
            tokenIds.clear();
            throw wrap(e);
        } finally {
            if (own) db.endTransaction();
        }
    }

    @Override public void removePostings(long memoryId) {
        ensureOpen();
        boolean own = !db.inTransaction();
        if (own) db.beginTransaction();
        try {
            List<Integer> old = new ArrayList<>();
            try (Cursor c = db.rawQuery("SELECT token_id FROM postings WHERE memory_id=?", new String[]{Long.toString(memoryId)})) {
                while (c.moveToNext()) old.add(c.getInt(0));
            }
            if (old.isEmpty()) {
                if (own) db.setTransactionSuccessful();
                return;
            }
            db.delete("postings", "memory_id=?", new String[]{Long.toString(memoryId)});
            for (int tid : old) db.execSQL("UPDATE tokens SET df = MAX(0, df - 1) WHERE token_id=?", new Object[]{tid});
            if (own) db.setTransactionSuccessful();
        } catch (RuntimeException e) { throw wrap(e); }
        finally { if (own) db.endTransaction(); }
    }

    @Override public List<ColdHit> searchColdPostings(List<Integer> tokenIds, ColdQueryFilter f, int limit) {
        if (tokenIds == null || tokenIds.isEmpty() || limit <= 0) return List.of();
        ensureOpen();
        StringBuilder sql = new StringBuilder("SELECT p.memory_id, c.chunk_id, SUM(p.weight) AS s FROM postings p "
                + "CROSS JOIN cold_meta c ON c.id = p.memory_id WHERE p.token_id IN (");
        for (int i = 0; i < tokenIds.size(); i++) { if (i > 0) sql.append(','); sql.append('?'); }
        sql.append(')');
        List<String> args = new ArrayList<>();
        for (Integer tid : tokenIds) args.add(Integer.toString(tid));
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
                args.add(Long.toString(f.now));
            } else {
                sql.append(" AND c.status IN ('active','superseded')");
            }
        }
        sql.append(" GROUP BY p.memory_id ORDER BY s DESC, p.memory_id DESC LIMIT ?");
        args.add(Integer.toString(limit));
        List<ColdHit> out = new ArrayList<>();
        try (Cursor c = db.rawQuery(sql.toString(), args.toArray(new String[0]))) {
            while (c.moveToNext()) out.add(new ColdHit(c.getLong(0), c.getInt(1), c.getDouble(2)));
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public Map<String, TokenStat> tokenStats(Collection<String> tokens) {
        Map<String, TokenStat> out = new HashMap<>();
        if (tokens == null || tokens.isEmpty()) return out;
        ensureOpen();
        StringBuilder sql = new StringBuilder("SELECT token, token_id, df FROM tokens WHERE token IN (");
        int i = 0;
        for (String ignored : tokens) { if (i++ > 0) sql.append(','); sql.append('?'); }
        sql.append(')');
        try (Cursor c = db.rawQuery(sql.toString(), tokens.toArray(new String[0]))) {
            while (c.moveToNext()) {
                String tok = c.getString(0);
                int tid = c.getInt(1);
                tokenIds.put(tok, tid);
                out.put(tok, new TokenStat(tid, c.getLong(2)));
            }
        } catch (RuntimeException e) { throw wrap(e); }
        return out;
    }

    @Override public long tokenDf(String token) {
        ensureOpen();
        try (Cursor c = db.rawQuery("SELECT df FROM tokens WHERE token=?", new String[]{token})) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public long coldTokenRows() { return scalarLong("SELECT COUNT(*) FROM postings"); }

    // ------------------------------------------------------------------ slots

    @Override public void putSlot(String slotKey, long memoryId, long updatedAt) {
        ensureOpen();
        ContentValues v = new ContentValues(3);
        v.put("slot_key", slotKey);
        v.put("memory_id", memoryId);
        v.put("updated_at", updatedAt);
        db.insertWithOnConflict("slots", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override public Long getSlot(String slotKey) {
        ensureOpen();
        try (Cursor c = db.query("slots", new String[]{"memory_id"}, "slot_key=?", new String[]{slotKey}, null, null, null)) {
            return c.moveToFirst() ? c.getLong(0) : null;
        }
    }

    @Override public void removeSlot(String slotKey, long memoryId) {
        ensureOpen();
        db.delete("slots", "slot_key=? AND memory_id=?", new String[]{slotKey, Long.toString(memoryId)});
    }

    @Override public Map<String, Long> allSlots() {
        ensureOpen();
        Map<String, Long> out = new LinkedHashMap<>();
        try (Cursor c = db.rawQuery("SELECT slot_key, memory_id FROM slots ORDER BY slot_key", null)) {
            while (c.moveToNext()) out.put(c.getString(0), c.getLong(1));
        }
        return out;
    }

    // ------------------------------------------------------------------ tombstones / links

    @Override public void addTombstone(long id, long at, String reason) {
        ensureOpen();
        ContentValues v = new ContentValues(3);
        v.put("memory_id", id);
        v.put("deleted_at", at);
        v.put("reason", nz(reason));
        db.insertWithOnConflict("tombstones", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override public boolean isTombstoned(long id) {
        ensureOpen();
        try (Cursor c = db.query("tombstones", new String[]{"memory_id"}, "memory_id=?",
                new String[]{Long.toString(id)}, null, null, null)) {
            return c.moveToFirst();
        }
    }

    @Override public Set<Long> tombstoneIds() {
        ensureOpen();
        Set<Long> out = new LinkedHashSet<>();
        try (Cursor c = db.rawQuery("SELECT memory_id FROM tombstones", null)) {
            while (c.moveToNext()) out.add(c.getLong(0));
        }
        return out;
    }

    @Override public void putLink(long srcId, long dstId, String relation) {
        ensureOpen();
        ContentValues v = new ContentValues(3);
        v.put("src_id", srcId);
        v.put("dst_id", dstId);
        v.put("relation", nz(relation));
        db.insertWithOnConflict("links", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override public Long linkTarget(long srcId, String relation) {
        ensureOpen();
        try (Cursor c = db.query("links", new String[]{"dst_id"}, "src_id=? AND relation=?",
                new String[]{Long.toString(srcId), relation}, null, null, null)) {
            return c.moveToFirst() ? c.getLong(0) : null;
        }
    }

    @Override public String linkRelation(long srcId) {
        ensureOpen();
        try (Cursor c = db.query("links", new String[]{"relation"}, "src_id=?",
                new String[]{Long.toString(srcId)}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    @Override public List<Long> linkSourcesTo(long dstId, String relation) {
        ensureOpen();
        List<Long> out = new ArrayList<>();
        try (Cursor c = db.query("links", new String[]{"src_id"}, "dst_id=? AND relation=?",
                new String[]{Long.toString(dstId), relation}, null, null, "src_id")) {
            while (c.moveToNext()) out.add(c.getLong(0));
        }
        return out;
    }

    @Override public void removeLink(long srcId) {
        ensureOpen();
        db.delete("links", "src_id=?", new String[]{Long.toString(srcId)});
    }

    // ------------------------------------------------------------------ mentions / meta

    @Override public void putMention(String key, long lastAt, int count) {
        ensureOpen();
        ContentValues v = new ContentValues(3);
        v.put("key", key);
        v.put("last_at", lastAt);
        v.put("count", count);
        db.insertWithOnConflict("mentions", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    @Override public long[] getMention(String key) {
        ensureOpen();
        try (Cursor c = db.query("mentions", new String[]{"last_at", "count"}, "key=?",
                new String[]{key}, null, null, null)) {
            return c.moveToFirst() ? new long[]{c.getLong(0), c.getLong(1)} : null;
        }
    }

    @Override public void clearMentions() {
        ensureOpen();
        db.delete("mentions", null, null);
    }

    @Override public String getMeta(String key) {
        ensureOpen();
        try (Cursor c = db.query("meta", new String[]{"value"}, "key=?", new String[]{key}, null, null, null)) {
            return c.moveToFirst() ? c.getString(0) : null;
        }
    }

    @Override public void putMeta(String key, String value) {
        ensureOpen();
        ContentValues v = new ContentValues(2);
        v.put("key", key);
        v.put("value", value == null ? "" : value);
        db.insertWithOnConflict("meta", null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    // ------------------------------------------------------------------ maintenance

    @Override public void checkpoint() {
        if (db == null) return;
        try (Cursor c = db.rawQuery("PRAGMA wal_checkpoint(TRUNCATE)", null)) { c.moveToFirst(); }
        catch (RuntimeException ignored) {}
    }

    @Override public void vacuum() {
        ensureOpen();
        try { db.execSQL("VACUUM"); } catch (RuntimeException e) { throw wrap(e); }
    }

    @Override public void eraseAll() {
        ensureOpen();
        if (db.inTransaction()) throw new IllegalStateException("eraseAll must not run inside a transaction");
        boolean began = false;
        try {
            try (Cursor c = db.rawQuery("PRAGMA secure_delete=ON", null)) { c.moveToFirst(); }
            db.beginTransaction();
            began = true;
            for (String table : SqliteSchema.TABLES) db.delete(table, null, null);
            db.setTransactionSuccessful();
            db.endTransaction();
            began = false;
            tokenIds.clear();
            try { db.execSQL("VACUUM"); } catch (RuntimeException ignored) {}
            checkpoint();
        } catch (RuntimeException e) {
            if (began && db.inTransaction()) db.endTransaction();
            throw wrap(e);
        }
    }

    @Override public long storageBytes() {
        File f = databaseFile();
        long n = 0;
        for (String suffix : new String[]{"", "-wal", "-shm"}) {
            File part = new File(f.getPath() + suffix);
            if (part.isFile()) n += part.length();
        }
        return n;
    }

    @Override public long checkpointChanges() {
        return scalarLong("SELECT total_changes()");
    }

    private long scalarLong(String sql) { return scalarLong(sql, null); }

    private long scalarLong(String sql, String[] args) {
        ensureOpen();
        try (Cursor c = db.rawQuery(sql, args)) {
            return c.moveToFirst() ? c.getLong(0) : 0;
        } catch (RuntimeException e) { throw wrap(e); }
    }
}
