package dev.muse.plus;

import android.content.ContentValues;
import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

final class Store extends SQLiteOpenHelper {
    private static Store instance;
    final SharedPreferences prefs;
    private final Context appContext;
    Context context() { return appContext; }

    boolean localAudioOnly() {
        return flag("offline") || text("mode", "mock").equals("embedded");
    }
    private static final String[] COLUMNS = {"id","kind","body","source","weight","updated","confidence","disabled"};
    static final int VERSION = 3;
    private static final String NARRATIVE = "CREATE TABLE IF NOT EXISTS narrative (key TEXT PRIMARY KEY, body TEXT NOT NULL, updated INTEGER NOT NULL)";
    static synchronized Store get(Context context) {
        if (instance == null) instance = new Store(context.getApplicationContext());
        return instance;
    }
    private Store(Context context) { this(context, "muse.db"); }
    /** Separate database names are only used by migration tests. */
    Store(Context context, String name) {
        super(context, name, null, VERSION);
        appContext = context;
        prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, confidence INTEGER NOT NULL DEFAULT 100, disabled INTEGER NOT NULL DEFAULT 0, UNIQUE(kind,body,source))");
        db.execSQL(NARRATIVE);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v2: confidence of AI-inferred memories and a reversible "do not use" switch. Existing rows keep their data.
        // v3: one JSON row per work graph plus the relationship row "bond" (NarrativeMemory).
        if (oldVersion < 3) db.execSQL(NARRATIVE);
        if (oldVersion < 2) {
            db.execSQL("ALTER TABLE entries ADD COLUMN confidence INTEGER NOT NULL DEFAULT 100");
            db.execSQL("ALTER TABLE entries ADD COLUMN disabled INTEGER NOT NULL DEFAULT 0");
        }
    }
    String text(String key, String fallback) { return prefs.getString(key, fallback); }
    boolean permitted(String app) {
        return Rules.permittedPackage(app,flag("ordinaryApps")?"*":text("allow",""),text("deny",""));
    }
    boolean flag(String key) { return prefs.getBoolean(key, false); }
    int number(String key, int fallback) { return prefs.getInt(key, fallback); }

    synchronized long add(String kind, String body, String source, int weight) {
        return add(kind, body, source, weight, 100);
    }
    /** confidence is the model's own score for AI-inferred entries; user-entered rows use 100. */
    synchronized long add(String kind, String body, String source, int weight, int confidence) {
        return write(getWritableDatabase(), kind, body, source, weight, System.currentTimeMillis(), confidence);
    }
    private long write(SQLiteDatabase db, String kind, String body, String source, int weight, long updated, int confidence) {
        String normalized = body.strip().replaceAll("\\s+", " ");
        if (normalized.isEmpty()) return -1;
        normalized = normalized.substring(0, Math.min(normalized.length(), 4000));
        ContentValues values = new ContentValues();
        values.put("kind", kind);
        values.put("body", normalized);
        values.put("source", source);
        values.put("weight", Math.max(1, Math.min(5, weight)));
        values.put("updated", updated);
        values.put("confidence", Math.max(0, Math.min(100, confidence)));
        if (!kind.equals("chat")) {
            String[] args = {kind, normalized, source};
            try (Cursor cursor = db.query("entries", new String[]{"id"}, "kind=? AND body=? AND source=?",
                    args, null, null, null)) {
                if (cursor.moveToFirst()) {
                    long id = cursor.getLong(0);
                    db.update("entries", values, "id=?", new String[]{Long.toString(id)});
                    return id;
                }
            }
        } else {
            // Preserve repeated chat turns while keeping the uniqueness constraint for memories.
            values.put("source", source + ":" + java.util.UUID.randomUUID());
        }
        long id = db.insertOrThrow("entries", null, values);
        if (kind.equals("chat") || kind.equals("log") || kind.equals("feedback")) {
            db.execSQL("DELETE FROM entries WHERE kind=? AND id NOT IN (SELECT id FROM entries WHERE kind=? ORDER BY id DESC LIMIT 300)",
                    new Object[]{kind, kind});
        }
        return id;
    }
    synchronized List<JSONObject> rows(String filter, int limit) {
        ArrayList<JSONObject> result = new ArrayList<>();
        try (Cursor cursor = getReadableDatabase().query("entries", COLUMNS,
                filter == null ? null : filter.equals("memory")
                        ? "kind NOT IN ('chat','log','feedback')" : "kind=?",
                filter == null || filter.equals("memory") ? null : new String[]{filter},
                null, null, "id DESC", Integer.toString(limit))) {
            while (cursor.moveToNext()) {
                JSONObject row = new JSONObject();
                try {
                    for (int i = 0; i < COLUMNS.length; i++) {
                        row.put(COLUMNS[i], i == 0 || i >= 4 ? cursor.getLong(i) : cursor.getString(i));
                    }
                    result.add(row);
                } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
            }
        }
        return result;
    }
    List<JSONObject> related(String query) {
        ArrayList<JSONObject> matches = new ArrayList<>(rows("memory", 500));
        java.util.Map<Long, Integer> scores = new java.util.HashMap<>();
        long now = System.currentTimeMillis();
        matches.removeIf(row -> {
            if (row.optLong("disabled") != 0) return true;
            String body=row.optString("body");
            boolean shared=body.startsWith("共同体験（AI の推測）");
            if(shared && !ViewingSession.matches(text("workTitle",""),body))return true;
            if(shared){
                String detail=query.replaceFirst("^[a-zA-Z0-9_.]+\\s*","");
                if(Rules.relevance(detail,body.substring(body.indexOf('\n')+1))==0)return true;
            }
            int score = MemoryRank.score(row.optString("kind"), body, row.optString("source"), row.optInt("weight"),
                    row.optLong("updated"), row.optInt("confidence", 100), false, query, now);
            scores.put(row.optLong("id"), score);
            return score < 0;
        });
        matches.sort(Comparator.comparingInt((JSONObject row) -> scores.get(row.optLong("id"))).reversed());
        return matches.subList(0, Math.min(matches.size(), MemoryRank.RECALL_LIMIT));
    }
    /** Disabled memories stay visible and exportable but are never retrieved for the model. */
    /** Durable rows of NarrativeMemory. Raw screen text, images and audio are never written here. */
    NarrativeMemory.Persistence narrative() {
        return new NarrativeMemory.Persistence() {
            @Override public String read(String key) {
                synchronized (Store.this) {
                    try (Cursor c = getReadableDatabase().query("narrative", new String[]{"body"}, "key=?", new String[]{key}, null, null, null)) {
                        return c.moveToFirst() ? c.getString(0) : null;
                    }
                }
            }
            @Override public void write(String key, String value) {
                synchronized (Store.this) {
                    ContentValues v = new ContentValues();
                    v.put("key", key); v.put("body", value); v.put("updated", System.currentTimeMillis());
                    getWritableDatabase().insertWithOnConflict("narrative", null, v, SQLiteDatabase.CONFLICT_REPLACE);
                }
            }
            @Override public void delete(String key) {
                synchronized (Store.this) { getWritableDatabase().delete("narrative", "key=?", new String[]{key}); }
            }
            @Override public List<String> keys(String prefix) {
                synchronized (Store.this) {
                    List<String> out = new ArrayList<>();
                    try (Cursor c = getReadableDatabase().query("narrative", new String[]{"key"}, "key LIKE ? ESCAPE '\\'",
                            new String[]{prefix.replace("%", "\\%").replace("_", "\\_") + "%"}, null, null, "key")) {
                        while (c.moveToNext()) out.add(c.getString(0));
                    }
                    return out;
                }
            }
        };
    }

    /** Long-tail candidates for NarrativeMemory: rows containing the longest query words (AND, then OR). */
    synchronized List<JSONObject> like(String query, int limit) {
        List<String> words = NarrativeMemory.prefilterWords(query);
        if (words.isEmpty()) return List.of();
        for (String join : new String[]{" AND ", " OR "}) {
            StringBuilder where = new StringBuilder("kind NOT IN ('chat','log','feedback') AND disabled=0 AND (");
            String[] args = new String[words.size()];
            for (int i = 0; i < words.size(); i++) {
                if (i > 0) where.append(join);
                where.append("body LIKE ? ESCAPE '\\'");
                args[i] = "%" + words.get(i).replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
            }
            ArrayList<JSONObject> out = new ArrayList<>();
            try (Cursor cursor = getReadableDatabase().query("entries", COLUMNS, where.append(')').toString(), args,
                    null, null, "weight DESC, id DESC", Integer.toString(limit))) {
                while (cursor.moveToNext()) {
                    JSONObject row = new JSONObject();
                    try {
                        for (int i = 0; i < COLUMNS.length; i++) row.put(COLUMNS[i], i == 0 || i >= 4 ? cursor.getLong(i) : cursor.getString(i));
                    } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
                    out.add(row);
                }
            }
            if (!out.isEmpty() || words.size() == 1) return out;
        }
        return List.of();
    }

    /** Deleting a work also deletes the approved shared-experience memories tagged with its title. */
    synchronized int deleteWorkEntries(String title) { return deleteWorkEntries(title, "").size(); }

    /** Also removes the diary sentences made from the work and from the deleted memories. */
    synchronized java.util.Set<String> deleteWorkEntries(String title, String workKey) {
        java.util.Set<String> refs = new java.util.HashSet<>();
        for (JSONObject row : rows("memory", 10000)) {
            if (NarrativeMemory.tagged(title, row.optString("body"))) {
                getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(row.optLong("id"))});
                refs.add("entry:" + row.optLong("id"));
            }
        }
        java.util.Set<String> diaryRefs = new java.util.HashSet<>(refs);
        if (!workKey.isEmpty()) diaryRefs.add("work:" + workKey);
        if (!workKey.isEmpty() || !refs.isEmpty()) new Diary.Book(narrative()).forgetSources(diaryRefs, workKey.isEmpty() ? null : title);
        return refs;
    }

    synchronized void setDisabled(long id, boolean disabled) {
        ContentValues values = new ContentValues();
        values.put("disabled", disabled ? 1 : 0);
        getWritableDatabase().update("entries", values, "id=?", new String[]{Long.toString(id)});
    }
    synchronized void delete(long id) {
        getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(id)});
        // Deleting a memory removes the diary sentence written from it.
        new Diary.Book(narrative()).forgetSource("entry:" + id, null);
    }
    synchronized void edit(long id, String body, int weight) {
        if (body.isBlank()) return;
        ContentValues values = new ContentValues();
        values.put("body", body.strip());
        values.put("weight", Math.max(1, Math.min(5, weight)));
        values.put("updated", System.currentTimeMillis());
        getWritableDatabase().update("entries", values, "id=?", new String[]{Long.toString(id)});
    }
    String exportMemories() { return new JSONArray(rows("memory", 10000)).toString(); }
    synchronized void importMemories(String raw) throws Exception {
        JSONArray entries = new JSONArray(raw);
        if (entries.length() > 10000) throw new IllegalArgumentException("記憶の件数が上限を超えています");
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            for (int i = 0; i < entries.length(); i++) {
                JSONObject row = entries.getJSONObject(i);
                String kind = row.getString("kind");
                if (!Rules.MEMORY_KINDS.contains(kind)) throw new IllegalArgumentException("記憶の分類が不正です");
                String source = row.optString("source");
                if (!source.equals("user") && !source.equals("ai")) source = "import";
                long id = write(db, kind, row.getString("body"), source, row.optInt("weight", 3),
                        row.optLong("updated", System.currentTimeMillis()), row.optInt("confidence", 100));
                if (row.optLong("disabled") != 0 && id >= 0) {
                    ContentValues off = new ContentValues();
                    off.put("disabled", 1);
                    db.update("entries", off, "id=?", new String[]{Long.toString(id)});
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    @android.annotation.SuppressLint("ApplySharedPref") // Erasure must persist before reporting completion.
    synchronized void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("PRAGMA secure_delete=ON");
        db.delete("entries", null, null);
        db.delete("narrative", null, null);
        db.execSQL("VACUUM");
        if (!prefs.edit().clear().commit()) throw new IllegalStateException("Settings could not be erased");
    }
}
