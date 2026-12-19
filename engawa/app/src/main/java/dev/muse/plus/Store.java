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
    /** Phase 9: lazily created Stage 4/5 memory archive over the existing narrative table (no new DB schema). */
    private MemoryArchive archive;
    /** Phase 10: optional listener mirroring entry changes into the episodic memory DB (never blocks). */
    interface MemorySink {
        void onEntryChanged(long id);
        void onEntryDeleted(long id);
        void onCleared();
    }
    private volatile MemorySink memorySink;
    void memorySink(MemorySink sink) { memorySink = sink; }
    private static boolean memoryKind(String kind) {
        return !"chat".equals(kind) && !"log".equals(kind) && !"feedback".equals(kind);
    }
    /** Phase 10 privacy audit: bumped whenever a permission/consent preference changes so caches fail closed. */
    private final java.util.concurrent.atomic.AtomicLong privacyGeneration = new java.util.concurrent.atomic.AtomicLong();
    /** E2E-003: bumped by clearAll so queued/delayed writers from the previous generation fail closed. */
    private final java.util.concurrent.atomic.AtomicLong clearEpoch = new java.util.concurrent.atomic.AtomicLong();
    long clearEpoch() { return clearEpoch.get(); }
    static final java.util.Set<String> PRIVACY_KEYS = java.util.Set.of("allow", "deny", "ordinaryApps", "observe",
            "audioContext", "playbackWords", "yamnet", "shareContext", "observeVision", "cloudVision", "localVision",
            "ocrStaticReuse", "ocrChinese");
    long privacyGeneration() { return privacyGeneration.get(); }
    Context context() { return appContext; }

    /** Migrates existing memory rows once, flushes the gzip archive and returns the shared archive. */
    synchronized MemoryArchive memoryArchive() {
        if (archive == null) {
            archive = new MemoryArchive(narrative());
            archive.migrate(rows("memory", 10000), System.currentTimeMillis());
            archive.flush();
        }
        return archive;
    }

    boolean localAudioOnly() {
        return flag("offline") || text("mode", Ai.DEFAULT_MODE).equals(Ai.DEVICE);
    }
    private static final String[] COLUMNS = {"id","kind","body","source","weight","updated","confidence","disabled"};
    static final int VERSION = 4;
    private static final String NARRATIVE = "CREATE TABLE IF NOT EXISTS narrative (key TEXT PRIMARY KEY, body TEXT NOT NULL, updated INTEGER NOT NULL)";
    // v4: one row per DeepSeek attempt (numbers only). NULL token/cost columns mean "not reported", never zero.
    private static final String USAGE = "CREATE TABLE IF NOT EXISTS api_usage (id TEXT PRIMARY KEY, at INTEGER NOT NULL, day TEXT NOT NULL, "
            + "month TEXT NOT NULL, purpose TEXT NOT NULL, model TEXT NOT NULL, outcome TEXT NOT NULL, input INTEGER, output INTEGER, "
            + "hit INTEGER, cost_micros REAL, reserved_micros INTEGER NOT NULL, price_id TEXT NOT NULL, jpy_per_usd REAL NOT NULL)";
    private static final String USAGE_INDEX = "CREATE INDEX IF NOT EXISTS api_usage_month ON api_usage(month, day)";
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
        prefs.registerOnSharedPreferenceChangeListener((p, key) -> {
            if (key == null || PRIVACY_KEYS.contains(key)) privacyGeneration.incrementAndGet();
        });
    }
    @Override public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE entries (id INTEGER PRIMARY KEY AUTOINCREMENT, kind TEXT NOT NULL, body TEXT NOT NULL, source TEXT NOT NULL, weight INTEGER NOT NULL, updated INTEGER NOT NULL, confidence INTEGER NOT NULL DEFAULT 100, disabled INTEGER NOT NULL DEFAULT 0, UNIQUE(kind,body,source))");
        db.execSQL(NARRATIVE);
        db.execSQL(USAGE);
        db.execSQL(USAGE_INDEX);
    }
    @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
        // v2: confidence of AI-inferred memories and a reversible "do not use" switch. Existing rows keep their data.
        // v3: one JSON row per work graph plus the relationship row "bond" (NarrativeMemory).
        // v4: per-call API usage. Earlier months stay as the totals kept in preferences (see usageBaseline).
        if (oldVersion < 3) db.execSQL(NARRATIVE);
        if (oldVersion < 4) { db.execSQL(USAGE); db.execSQL(USAGE_INDEX); }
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
        long id = write(getWritableDatabase(), kind, body, source, weight, System.currentTimeMillis(), confidence);
        if (id > 0 && memoryKind(kind)) {
            MemorySink sink = memorySink;
            if (sink != null) sink.onEntryChanged(id);
            if (archive != null) {
                try {
                    archive.add(new MemoryArchive.Item(id, kind, body.strip(), source, "", "", System.currentTimeMillis(),
                            weight, confidence, System.currentTimeMillis(), weight * 20, false, 0));
                    archive.flush();
                } catch (RuntimeException ignored) {}
            }
        }
        return id;
    }
    private long write(SQLiteDatabase db, String kind, String body, String source, int weight, long updated, int confidence) {
        String normalized = body.strip().replaceAll("\\s+", " ");
        if (normalized.isEmpty()) return -1;
        normalized = normalized.substring(0, Math.min(normalized.length(), 4000));
        // Privacy audit: automatic logs/feedback/AI memories must never persist secret or authentication text.
        // Explicit user-authored entries and backups keep their data so a user can still store personal notes.
        if (!"chat".equals(kind) && !"user".equals(source) && !"import".equals(source) && Rules.confidential(normalized)) return -1;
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
    /** One memory row by id (null for missing/non-memory rows), used by the episodic mirror. */
    synchronized JSONObject memoryRow(long id) {
        try (Cursor c = getReadableDatabase().query("entries", COLUMNS, "id=? AND kind NOT IN ('chat','log','feedback')",
                new String[]{Long.toString(id)}, null, null, null)) {
            if (!c.moveToFirst()) return null;
            JSONObject row = new JSONObject();
            try {
                for (int i = 0; i < COLUMNS.length; i++)
                    row.put(COLUMNS[i], i == 0 || i >= 4 ? c.getLong(i) : c.getString(i));
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
            return row;
        }
    }
    /** Phase 12: opt-in personal adaptation profile (single instance per Store; epoch-guarded on clearAll). */
    private AdaptiveProfile adaptation;

    /** Phase 13: on-device SQLite knowledge index (lazy table, no schema version bump; opt-in via flag). */
    private KnowledgeGateway knowledge;
    synchronized KnowledgeGateway knowledge() {
        if (knowledge == null) knowledge = new KnowledgeGateway(this);
        return knowledge;
    }

    synchronized AdaptiveProfile adaptation() {
        if (adaptation == null) {
            adaptation = new AdaptiveProfile(new AdaptiveProfile.Env() {
                @Override public boolean enabled() { return prefs.getBoolean(AdaptiveProfile.PREF_ENABLED, false); }
                @Override public void setEnabled(boolean on) { prefs.edit().putBoolean(AdaptiveProfile.PREF_ENABLED, on).apply(); }
                @Override public String read() { return narrative().read(AdaptiveProfile.KEY); }
                @Override public void write(String json) { narrative().write(AdaptiveProfile.KEY, json); }
                @Override public void delete() { narrative().delete(AdaptiveProfile.KEY); }
                @Override public long epoch() { return clearEpoch(); }
                @Override public String work() { return ViewingSession.clean(text("workTitle", "")); }
                @Override public String readExtra(String key) { return narrative().read(key); }
                @Override public void writeExtra(String key, String json) { narrative().write(key, json); }
                @Override public void deleteExtra(String key) { narrative().delete(key); }
            });
        }
        return adaptation;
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
                long rowId = row.optLong("id");
                getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(rowId)});
                if (archive != null) archive.delete(rowId); else MemoryArchive.markDeleted(narrative(), rowId);
                MemorySink sink = memorySink;
                if (sink != null) sink.onEntryDeleted(rowId);
                refs.add("entry:" + rowId);
            }
        }
        java.util.Set<String> diaryRefs = new java.util.HashSet<>(refs);
        if (!workKey.isEmpty()) diaryRefs.add("work:" + workKey);
        if (!workKey.isEmpty() || !refs.isEmpty()) new Diary.Book(narrative()).forgetSources(diaryRefs, workKey.isEmpty() ? null : title);
        if (adaptation != null) { try { adaptation.forgetWork(title, System.currentTimeMillis()); } catch (RuntimeException ignored) {} }
        if (knowledge != null) { try { knowledge.forgetWork(workKey, title); } catch (RuntimeException ignored) {} }
        try { WorldModelSession.forgetStored(this, title); } catch (RuntimeException ignored) {}
        try { AutonomyHost.forgetStoredWork(this, title); } catch (RuntimeException ignored) {}
        return refs;
    }

    synchronized void setDisabled(long id, boolean disabled) {
        ContentValues values = new ContentValues();
        values.put("disabled", disabled ? 1 : 0);
        getWritableDatabase().update("entries", values, "id=?", new String[]{Long.toString(id)});
    }
    synchronized void delete(long id) {
        String deletedBody = "";
        try (Cursor c = getReadableDatabase().query("entries", new String[]{"body"}, "id=?",
                new String[]{Long.toString(id)}, null, null, null)) {
            if (c.moveToFirst()) deletedBody = c.getString(0);
        } catch (RuntimeException ignored) {}
        getWritableDatabase().delete("entries", "id=?", new String[]{Long.toString(id)});
        if (archive != null) archive.delete(id); else MemoryArchive.markDeleted(narrative(), id);
        MemorySink sink = memorySink;
        if (sink != null) sink.onEntryDeleted(id);
        // Deleting a memory removes the diary sentence written from it.
        new Diary.Book(narrative()).forgetSource("entry:" + id, null);
        if (adaptation != null && deletedBody != null && !deletedBody.isBlank()) {
            try { adaptation.forgetText(deletedBody, System.currentTimeMillis()); } catch (RuntimeException ignored) {}
        }
        if (deletedBody != null && !deletedBody.isBlank()) {
            try { NarrativeMemory.forgetStoredText(narrative(), deletedBody); } catch (RuntimeException ignored) {}
            try { WorldModelSession.forgetStoredText(this, deletedBody); } catch (RuntimeException ignored) {}
            try { AutonomyHost.forgetStoredText(this, deletedBody); } catch (RuntimeException ignored) {}
            if (knowledge != null) { try { knowledge.forgetText(deletedBody); } catch (RuntimeException ignored) {} }
        }
    }
    synchronized void edit(long id, String body, int weight) {
        if (body.isBlank()) return;
        ContentValues values = new ContentValues();
        values.put("body", body.strip());
        values.put("weight", Math.max(1, Math.min(5, weight)));
        values.put("updated", System.currentTimeMillis());
        getWritableDatabase().update("entries", values, "id=?", new String[]{Long.toString(id)});
        if (archive != null) {
            MemoryArchive.Item old = archive.get(id);
            if (old != null) {
                archive.add(new MemoryArchive.Item(id, old.kind(), body.strip(), old.source(), old.work(), old.person(),
                        System.currentTimeMillis(), Math.max(1, Math.min(5, weight)), old.confidence(), old.mediaMs(),
                        old.importance(), false, old.validTo()));
                archive.flush();
            }
        }
        MemorySink sink = memorySink;
        if (sink != null) sink.onEntryChanged(id);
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
                if (id > 0) {
                    MemorySink sink = memorySink;
                    if (sink != null) sink.onEntryChanged(id);
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
        if (archive != null) {
            try {
                archive.migrate(rows("memory", 10000), System.currentTimeMillis());
                archive.flush();
            } catch (RuntimeException ignored) {}
        }
    }
    @android.annotation.SuppressLint("ApplySharedPref") // Erasure must persist before reporting completion.
    synchronized void clearAll() {
        // Invalidate every queued/delayed writer (AutonomyHost close/60 s save, forgetWork threads) before erasing.
        clearEpoch.incrementAndGet();
        if (adaptation != null) { try { adaptation.onStoreCleared(); } catch (RuntimeException ignored) {} }
        if (knowledge != null) { try { knowledge.clearAll(); } catch (RuntimeException ignored) {} }
        SQLiteDatabase db = getWritableDatabase();
        // This PRAGMA returns a row, which execSQL rejects on Android ("Queries can be performed using ... rawQuery").
        try (Cursor pragma = db.rawQuery("PRAGMA secure_delete=ON", null)) { pragma.moveToFirst(); }
        db.delete("entries", null, null);
        db.delete("narrative", null, null);
        db.delete("api_usage", null, null);
        db.execSQL("VACUUM");
        archive = null;
        MemorySink sink = memorySink;
        if (sink != null) sink.onCleared();
        try { EventTimeline.onStoreCleared(); } catch (RuntimeException ignored) {}
        // Phase 14: stop/wipe clears SHADOW counters and privacy-minimized numeric log.
        ShadowEvaluationLog.bumpEpoch();
        SpontaneousSpeechIntegration.resetSession();
        try { ShadowEvaluationLog.clearAll(ShadowEvaluationLog.dirFor(appContext)); } catch (RuntimeException ignored) {}
        if (!prefs.edit().clear().commit()) throw new IllegalStateException("Settings could not be erased");
    }

    // ==================== API usage (read-only tab) ====================

    /** Idempotent: INSERT OR IGNORE on the attempt id, so a repeated settle cannot add a second row. */
    ApiUsage.Log usageLog() {
        return call -> {
            synchronized (Store.this) {
                ContentValues v = new ContentValues();
                v.put("id", call.id()); v.put("at", call.at()); v.put("day", call.day()); v.put("month", call.month());
                v.put("purpose", call.purpose()); v.put("model", call.model()); v.put("outcome", call.outcome().name());
                if (call.input() != null) v.put("input", call.input());
                if (call.output() != null) v.put("output", call.output());
                if (call.hit() != null) v.put("hit", call.hit());
                if (call.costMicros() != null) v.put("cost_micros", call.costMicros());
                v.put("reserved_micros", call.reservedMicros()); v.put("price_id", call.priceId());
                v.put("jpy_per_usd", call.jpyPerUsd());
                SQLiteDatabase db = getWritableDatabase();
                db.insertWithOnConflict("api_usage", null, v, SQLiteDatabase.CONFLICT_IGNORE);
                // Thirteen months are enough for the month switcher.
                db.delete("api_usage", "month < ?", new String[]{java.time.YearMonth.parse(call.month()).minusMonths(12).toString()});
            }
        };
    }

    /**
     * Freezes the provider-reported totals of the current month that were counted before per-call logging began
     * (pre-0.6 builds kept only monthly totals). Runs once; earlier days and purposes stay unknown, never invented.
     */
    synchronized void usageBaseline() {
        if (prefs.contains("usageLogSince")) return;
        String month = java.time.YearMonth.now().toString();
        var edit = prefs.edit().putString("usageLogSince", java.time.LocalDate.now().toString());
        if (month.equals(prefs.getString("reportedMonth", "")) && prefs.getLong("reportedInput", 0) + prefs.getLong("reportedOutput", 0) > 0) {
            edit.putString("usageLegacyMonth", month)
                    .putLong("usageLegacyInput", prefs.getLong("reportedInput", 0))
                    .putLong("usageLegacyOutput", prefs.getLong("reportedOutput", 0))
                    .putLong("usageLegacyHits", Math.min(prefs.getLong("reportedInput", 0), prefs.getLong("cacheHits", 0)));
        }
        edit.apply();
    }

    synchronized ApiUsage.Legacy usageLegacy() {
        String month = prefs.getString("usageLegacyMonth", "");
        if (month.isEmpty()) return null;
        return new ApiUsage.Legacy(month, prefs.getLong("usageLegacyInput", 0), prefs.getLong("usageLegacyOutput", 0),
                prefs.getLong("usageLegacyHits", 0), ApiUsage.JPY_PER_USD);
    }

    synchronized java.time.LocalDate usageLogSince() {
        String since = prefs.getString("usageLogSince", "");
        try { return since.isEmpty() ? null : java.time.LocalDate.parse(since); } catch (RuntimeException bad) { return null; }
    }

    synchronized List<ApiUsage.Call> usageRows(String month) {
        List<ApiUsage.Call> out = new ArrayList<>();
        try (Cursor c = getReadableDatabase().query("api_usage", new String[]{"id","at","day","month","purpose","model","outcome",
                "input","output","hit","cost_micros","reserved_micros","price_id","jpy_per_usd"}, "month=?", new String[]{month},
                null, null, "at, rowid")) {
            while (c.moveToNext()) {
                ApiUsage.Outcome outcome;
                try { outcome = ApiUsage.Outcome.valueOf(c.getString(6)); } catch (RuntimeException unknown) { outcome = ApiUsage.Outcome.UNREPORTED; }
                out.add(new ApiUsage.Call(c.getString(0), c.getLong(1), c.getString(2), c.getString(3), c.getString(4), c.getString(5),
                        outcome, c.isNull(7) ? null : c.getLong(7), c.isNull(8) ? null : c.getLong(8), c.isNull(9) ? null : c.getLong(9),
                        c.isNull(10) ? null : c.getDouble(10), c.getLong(11), c.getString(12), c.getDouble(13)));
            }
        }
        return out;
    }

    /** Months with a record, newest first; always includes the current month. */
    synchronized List<java.time.YearMonth> usageMonths() {
        java.util.TreeSet<java.time.YearMonth> months = new java.util.TreeSet<>(java.util.Comparator.reverseOrder());
        months.add(java.time.YearMonth.now());
        try (Cursor c = getReadableDatabase().rawQuery("SELECT DISTINCT month FROM api_usage", null)) {
            while (c.moveToNext()) try { months.add(java.time.YearMonth.parse(c.getString(0))); } catch (RuntimeException ignored) {}
        }
        var legacy = usageLegacy();
        if (legacy != null) try { months.add(java.time.YearMonth.parse(legacy.month())); } catch (RuntimeException ignored) {}
        return new ArrayList<>(months);
    }
}
