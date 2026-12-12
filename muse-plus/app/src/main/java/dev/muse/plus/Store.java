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
    private static final String[] COLUMNS = {"id","kind","body","source","weight","updated"};
    static synchronized Store get(Context context) {
        if (instance == null) instance = new Store(context.getApplicationContext());
        return instance;
    }
    private Store(Context context) {
        super(context, "muse.db", null, 1);
        appContext = context;
        prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, UNIQUE(kind,body,source))");
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) { }
    String text(String key, String fallback) { return prefs.getString(key, fallback); }
    boolean flag(String key) { return prefs.getBoolean(key, false); }
    int number(String key, int fallback) { return prefs.getInt(key, fallback); }

    synchronized long add(String kind, String body, String source, int weight) {
        return write(getWritableDatabase(), kind, body, source, weight, System.currentTimeMillis());
    }
    private long write(SQLiteDatabase db, String kind, String body, String source, int weight, long updated) {
        String normalized = body.strip().replaceAll("\\s+", " ");
        if (normalized.isEmpty()) return -1;
        normalized = normalized.substring(0, Math.min(normalized.length(), 4000));
        ContentValues values = new ContentValues();
        values.put("kind", kind);
        values.put("body", normalized);
        values.put("source", source);
        values.put("weight", Math.max(1, Math.min(5, weight)));
        values.put("updated", updated);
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
        matches.removeIf(row -> {
            String body=row.optString("body");
            boolean shared=body.startsWith("共同体験（AI の推測）");
            if(shared && !ViewingSession.matches(text("workTitle",""),body))return true;
            int relevance = Rules.relevance(query, body);
            if(shared){
                String detail=query.replaceFirst("^[a-zA-Z0-9_.]+\\s*","");
                if(Rules.relevance(detail,body.substring(body.indexOf('\n')+1))==0)return true;
            }
            int bonus = Rules.sharedAppBonus(query, row.optString("body"));
            scores.put(row.optLong("id"), 3 * relevance + row.optInt("weight") + bonus);
            return relevance == 0 && bonus == 0 && !row.optString("kind").equals("open");
        });
        matches.sort(Comparator.comparingInt((JSONObject row) -> scores.get(row.optLong("id"))).reversed());
        return matches.subList(0, Math.min(matches.size(), 4));
    }
    synchronized void delete(long id) {
        getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(id)});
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
                write(db, kind, row.getString("body"), source, row.optInt("weight", 3),
                        row.optLong("updated", System.currentTimeMillis()));
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }
    @android.annotation.SuppressLint("ApplySharedPref") // Erasure must persist before reporting completion.
    synchronized void clearAll() {
        SQLiteDatabase db = getWritableDatabase();
        db.execSQL("PRAGMA secure_delete=ON");
        db.delete("entries", null, null);
        db.execSQL("VACUUM");
        if (!prefs.edit().clear().commit()) throw new IllegalStateException("Settings could not be erased");
    }
}
