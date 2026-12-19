package dev.engawa.episodic;

/**
 * SQLite schema shared by the desktop benchmark store and the Android port (API 34+ framework SQLite).
 *
 * <p>Phase 11 (Stage 2): the compact cold index adds {@code cold_chunks.vec} (int8 centroid vector) and
 * {@code cold_postings(token PRIMARY KEY, df, cf, payload BLOB)} replacing the per-memory {@code postings} rows on
 * the Stage 2 recall path. The legacy {@code tokens}/{@code postings} tables and small secondary indexes are kept
 * for Android compatibility and upgrade-in-place from Phase 10 databases; the Stage 2 engine does not write them.
 */
public final class SqliteSchema {
    private SqliteSchema() {}

    public static final String[] DDL = {
        "CREATE TABLE IF NOT EXISTS hot_memories (" +
            "id INTEGER PRIMARY KEY, layer TEXT NOT NULL, text TEXT NOT NULL, provenance TEXT NOT NULL, " +
            "work TEXT NOT NULL DEFAULT '', person TEXT NOT NULL DEFAULT '', person_id TEXT NOT NULL DEFAULT '', " +
            "slot_key TEXT NOT NULL DEFAULT '', slot_value TEXT NOT NULL DEFAULT '', importance INTEGER NOT NULL, " +
            "confidence INTEGER NOT NULL, valence REAL NOT NULL DEFAULT 0, arousal REAL NOT NULL DEFAULT 0, " +
            "emotion INTEGER NOT NULL DEFAULT 0, created_at INTEGER NOT NULL, event_at INTEGER NOT NULL, " +
            "valid_from INTEGER NOT NULL DEFAULT 0, valid_to INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'ACTIVE', " +
            "supersedes INTEGER NOT NULL DEFAULT 0, superseded_by INTEGER NOT NULL DEFAULT 0, outcome TEXT NOT NULL DEFAULT '', " +
            "resolved_at INTEGER NOT NULL DEFAULT 0, resolution TEXT NOT NULL DEFAULT '', due_at INTEGER NOT NULL DEFAULT 0, " +
            "repeat_count INTEGER NOT NULL DEFAULT 1, merge_key TEXT NOT NULL DEFAULT '', variants TEXT NOT NULL DEFAULT '', " +
            "access_count INTEGER NOT NULL DEFAULT 0, last_access_at INTEGER NOT NULL DEFAULT 0, pinned INTEGER NOT NULL DEFAULT 0, " +
            "media_ms INTEGER NOT NULL DEFAULT 0, tags TEXT NOT NULL DEFAULT '', source_ref TEXT NOT NULL DEFAULT '', " +
            "hash TEXT NOT NULL DEFAULT '', updated_at INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX IF NOT EXISTS idx_hot_work ON hot_memories(work, person_id)",
        "CREATE INDEX IF NOT EXISTS idx_hot_slot ON hot_memories(slot_key)",

        "CREATE TABLE IF NOT EXISTS cold_meta (" +
            "id INTEGER PRIMARY KEY, layer TEXT NOT NULL, provenance TEXT NOT NULL, work TEXT NOT NULL DEFAULT '', " +
            "person TEXT NOT NULL DEFAULT '', person_id TEXT NOT NULL DEFAULT '', slot_key TEXT NOT NULL DEFAULT '', " +
            "importance INTEGER NOT NULL DEFAULT 50, confidence INTEGER NOT NULL DEFAULT 100, event_at INTEGER NOT NULL DEFAULT 0, " +
            "created_at INTEGER NOT NULL DEFAULT 0, valid_to INTEGER NOT NULL DEFAULT 0, status TEXT NOT NULL DEFAULT 'active', " +
            "chunk_id INTEGER NOT NULL, outcome TEXT NOT NULL DEFAULT '', pinned INTEGER NOT NULL DEFAULT 0)",
        "CREATE INDEX IF NOT EXISTS idx_cold_work ON cold_meta(work, person_id)",
        "CREATE INDEX IF NOT EXISTS idx_cold_chunk ON cold_meta(chunk_id)",
        "CREATE INDEX IF NOT EXISTS idx_cold_status ON cold_meta(status, valid_to)",

        "CREATE TABLE IF NOT EXISTS cold_chunks (" +
            "chunk_id INTEGER PRIMARY KEY, body BLOB NOT NULL, raw_bytes INTEGER NOT NULL, count INTEGER NOT NULL, " +
            "vec BLOB)",

        "CREATE TABLE IF NOT EXISTS cold_postings (" +
            "token TEXT PRIMARY KEY, df INTEGER NOT NULL, cf INTEGER NOT NULL, payload BLOB NOT NULL) WITHOUT ROWID",

        "CREATE TABLE IF NOT EXISTS tokens (" +
            "token_id INTEGER PRIMARY KEY, token TEXT NOT NULL UNIQUE, df INTEGER NOT NULL DEFAULT 0)",
        "CREATE TABLE IF NOT EXISTS postings (" +
            "token_id INTEGER NOT NULL, memory_id INTEGER NOT NULL, weight REAL NOT NULL, PRIMARY KEY(token_id, memory_id)) WITHOUT ROWID",
        "CREATE INDEX IF NOT EXISTS idx_postings_memory ON postings(memory_id)",

        "CREATE TABLE IF NOT EXISTS tombstones (" +
            "memory_id INTEGER PRIMARY KEY, deleted_at INTEGER NOT NULL, reason TEXT NOT NULL DEFAULT '') WITHOUT ROWID",

        "CREATE TABLE IF NOT EXISTS links (" +
            "src_id INTEGER PRIMARY KEY, dst_id INTEGER NOT NULL, relation TEXT NOT NULL)",
        "CREATE INDEX IF NOT EXISTS idx_links_dst ON links(dst_id, relation)",

        "CREATE TABLE IF NOT EXISTS slots (" +
            "slot_key TEXT PRIMARY KEY, memory_id INTEGER NOT NULL, updated_at INTEGER NOT NULL) WITHOUT ROWID",

        "CREATE TABLE IF NOT EXISTS mentions (" +
            "key TEXT PRIMARY KEY, last_at INTEGER NOT NULL, count INTEGER NOT NULL) WITHOUT ROWID",

        "CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID"
    };

    public static final String[] TABLES = {
        "cold_postings", "postings", "tokens", "cold_chunks", "cold_meta", "hot_memories", "links", "slots", "mentions",
        "tombstones", "meta"
    };
}
