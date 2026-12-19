package dev.muse.plus;

import android.content.ContentValues;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import java.util.ArrayList;
import java.util.List;

/**
 * Phase 13 on-device SQLite index prototype for existing knowledge (Priority 5).
 * Uses the existing app database (no new database/version bump): lazy {@code knowledge_index}
 * table with scope indexes. Only rows selected by layer/work/user/progress scope are loaded for
 * scoring; future or unscoped work rows are excluded in SQL and re-checked by {@link KnowledgeCore}.
 */
final class KnowledgeGateway {
    static final String TABLE = "knowledge_index";
    private final Store store;

    KnowledgeGateway(Store store) { this.store = store; }

    private SQLiteDatabase db() {
        SQLiteDatabase db = store.getWritableDatabase();
        db.execSQL("CREATE TABLE IF NOT EXISTS " + TABLE + " (" +
                "id TEXT PRIMARY KEY, layer TEXT NOT NULL, subject TEXT NOT NULL, relation TEXT NOT NULL, object TEXT NOT NULL, " +
                "content TEXT NOT NULL, provenance TEXT NOT NULL, source TEXT NOT NULL, license TEXT NOT NULL, evidence_id TEXT NOT NULL, " +
                "confidence REAL NOT NULL, utility REAL NOT NULL, valid_from INTEGER NOT NULL, valid_to INTEGER, observed_at INTEGER NOT NULL, " +
                "work_id TEXT NOT NULL, user_id TEXT NOT NULL, reveal_from INTEGER, spoiler_work TEXT NOT NULL, spoiler_from INTEGER)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_knowledge_scope ON " + TABLE + " (layer, work_id, user_id)");
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_knowledge_subject ON " + TABLE + " (subject)");
        return db;
    }

    synchronized void upsert(KnowledgeCore.Entry e) {
        if (e == null || e.id.isBlank() || e.subject.isBlank()) return;
        ContentValues v = new ContentValues();
        v.put("id", e.id); v.put("layer", e.layer); v.put("subject", e.subject); v.put("relation", e.relation);
        v.put("object", e.object); v.put("content", e.text.isBlank() ? e.subject + " " + e.relation + " " + e.object : e.text);
        v.put("provenance", e.provenance); v.put("source", e.source); v.put("license", e.license); v.put("evidence_id", e.evidenceId);
        v.put("confidence", e.confidence); v.put("utility", e.utility); v.put("valid_from", e.validFrom);
        v.put("valid_to", e.validTo == Long.MAX_VALUE ? null : e.validTo); v.put("observed_at", e.observedAt);
        v.put("work_id", e.workId); v.put("user_id", e.userId);
        v.put("reveal_from", e.revealFrom); v.put("spoiler_work", e.spoilerWork); v.put("spoiler_from", e.spoilerFrom);
        db().insertWithOnConflict(TABLE, null, v, SQLiteDatabase.CONFLICT_REPLACE);
    }

    synchronized KnowledgeCore.Entry get(String id) {
        try (Cursor c = db().query(TABLE, null, "id=?", new String[]{id}, null, null, null)) {
            return c.moveToFirst() ? read(c) : null;
        }
    }

    synchronized int delete(String id) { return db().delete(TABLE, "id=?", new String[]{id}); }

    private static KnowledgeCore.Entry read(Cursor c) {
        KnowledgeCore.Entry e = new KnowledgeCore.Entry();
        e.id = c.getString(c.getColumnIndexOrThrow("id")); e.layer = c.getString(c.getColumnIndexOrThrow("layer"));
        e.subject = c.getString(c.getColumnIndexOrThrow("subject")); e.relation = c.getString(c.getColumnIndexOrThrow("relation"));
        e.object = c.getString(c.getColumnIndexOrThrow("object")); e.text = c.getString(c.getColumnIndexOrThrow("content"));
        e.provenance = c.getString(c.getColumnIndexOrThrow("provenance")); e.source = c.getString(c.getColumnIndexOrThrow("source"));
        e.license = c.getString(c.getColumnIndexOrThrow("license")); e.evidenceId = c.getString(c.getColumnIndexOrThrow("evidence_id"));
        e.confidence = c.getDouble(c.getColumnIndexOrThrow("confidence")); e.utility = c.getDouble(c.getColumnIndexOrThrow("utility"));
        e.validFrom = c.getLong(c.getColumnIndexOrThrow("valid_from"));
        int vt = c.getColumnIndexOrThrow("valid_to"); e.validTo = c.isNull(vt) ? Long.MAX_VALUE : c.getLong(vt);
        e.observedAt = c.getLong(c.getColumnIndexOrThrow("observed_at"));
        e.workId = c.getString(c.getColumnIndexOrThrow("work_id")); e.userId = c.getString(c.getColumnIndexOrThrow("user_id"));
        int rf = c.getColumnIndexOrThrow("reveal_from"); e.revealFrom = c.isNull(rf) ? null : c.getInt(rf);
        e.spoilerWork = c.getString(c.getColumnIndexOrThrow("spoiler_work"));
        int sf = c.getColumnIndexOrThrow("spoiler_from"); e.spoilerFrom = c.isNull(sf) ? null : c.getInt(sf);
        return e;
    }

    /** Loads only the rows in the requested scope; future/unset work rows never leave SQL. */
    private List<KnowledgeCore.Entry> scoped(String layer, String workId, String userId, int progress, long at) {
        String w = workId == null ? "" : workId, u = userId == null ? "" : userId;
        String where; String[] args;
        if (KnowledgeCore.WORK.equals(layer)) {
            where = "layer=? AND work_id=? AND reveal_from IS NOT NULL AND reveal_from<=? AND valid_from<=? AND (valid_to IS NULL OR valid_to>?) AND (spoiler_work='' OR spoiler_work<>? OR spoiler_from IS NULL OR spoiler_from<=?)";
            args = new String[]{layer, w, Integer.toString(progress), Long.toString(at), Long.toString(at), w, Integer.toString(progress)};
        } else if (KnowledgeCore.PERSONAL.equals(layer)) {
            where = "layer=? AND user_id=? AND valid_from<=? AND (valid_to IS NULL OR valid_to>?) AND (spoiler_work='' OR spoiler_work<>? OR spoiler_from IS NULL OR spoiler_from<=?)";
            args = new String[]{layer, u, Long.toString(at), Long.toString(at), w, Integer.toString(progress)};
        } else if (KnowledgeCore.SHARED.equals(layer)) {
            where = "layer=? AND (user_id='' OR user_id=?) AND valid_from<=? AND (valid_to IS NULL OR valid_to>?) AND (spoiler_work='' OR spoiler_work<>? OR spoiler_from IS NULL OR spoiler_from<=?)";
            args = new String[]{layer, u, Long.toString(at), Long.toString(at), w, Integer.toString(progress)};
        } else {
            where = "layer=? AND valid_from<=? AND (valid_to IS NULL OR valid_to>?) AND (spoiler_work='' OR spoiler_work<>? OR spoiler_from IS NULL OR spoiler_from<=?)";
            args = new String[]{layer, Long.toString(at), Long.toString(at), w, Integer.toString(progress)};
        }
        List<KnowledgeCore.Entry> out = new ArrayList<>();
        try (Cursor c = db().query(TABLE, null, where, args, null, null, "utility DESC, confidence DESC LIMIT 64")) {
            while (c.moveToNext()) out.add(read(c));
        }
        return out;
    }

    synchronized List<KnowledgeCore.Hit> retrieve(String query, String layer, String workId, String userId,
                                                   int progress, long at, int limit) {
        if (query == null || query.isBlank()) return List.of();
        return KnowledgeCore.retrieve(scoped(layer, workId, userId, progress, at), query, layer, workId, userId, progress, at, limit);
    }

    synchronized String promptContext(String query, String workId, String userId, int progress, long at, int maxLines) {
        if (query == null || query.isBlank()) return "";
        List<KnowledgeCore.Entry> all = new ArrayList<>();
        for (String layer : new String[]{KnowledgeCore.GENERAL, KnowledgeCore.DOMAIN, KnowledgeCore.WORK,
                KnowledgeCore.SHARED, KnowledgeCore.PERSONAL}) all.addAll(scoped(layer, workId, userId, progress, at));
        return Rules.redact(KnowledgeCore.promptContext(all, query, workId, userId, progress, at, Math.max(1, Math.min(4, maxLines))));
    }

    synchronized KnowledgeCore.SafeSpeech guardSpeech(String text, String workId, int progress, long at) {
        if (text == null || text.isBlank() || workId == null || workId.isBlank()) return new KnowledgeCore.SafeSpeech(false, List.of(), text == null ? "" : text);
        List<KnowledgeCore.Entry> rows = new ArrayList<>();
        try (Cursor c = db().query(TABLE, null, "layer=? AND work_id=?", new String[]{KnowledgeCore.WORK, workId}, null, null, null)) {
            while (c.moveToNext()) rows.add(read(c));
        }
        return KnowledgeCore.guardSpeech(text, rows, workId, progress, at);
    }

    synchronized int forgetText(String deletedText) {
        if (deletedText == null || deletedText.isBlank()) return 0;
        String needle = deletedText.strip();
        if (needle.length() > 60) needle = needle.substring(0, 60);
        String esc = needle.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return db().delete(TABLE, "content LIKE ? ESCAPE '\\' OR object LIKE ? ESCAPE '\\' OR evidence_id=?",
                new String[]{"%" + esc + "%", "%" + esc + "%", needle});
    }

    synchronized int forgetWork(String workId, String title) {
        String w = workId == null ? "" : workId, t = title == null ? "" : title;
        String esc = t.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return db().delete(TABLE, "work_id=? OR subject LIKE ? ESCAPE '\\' OR content LIKE ? ESCAPE '\\'",
                new String[]{w, "%" + esc + "%", "%" + esc + "%"});
    }

    synchronized void clearAll() { try { db().delete(TABLE, null, null); } catch (RuntimeException ignored) {} }
}
