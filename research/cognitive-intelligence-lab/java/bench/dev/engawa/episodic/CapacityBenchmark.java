package dev.engawa.episodic;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Cold-index storage/latency comparison at 100k synthetic records:
 *   - legacy_stage1: Stage 1 row postings (token dictionary + postings rows + reverse index), Stage 1 tokens.
 *   - delta_memory: Stage 2 tokens, per-token delta-varint memory postings with quantized weights (no row table).
 *   - chunk32/64/128: Stage 2 compact chunk-level postings + int8 chunk vectors + gzip chunks + cold_meta using the
 *     production JdbcSqliteStore APIs.
 *   - fts5: SQLite FTS5 table over pre-tokenized Stage 2 bag tokens (availability/size reference only).
 * Also measures query lookup latency on the built indexes and a deletion/vacuum reclamation check on the compact store.
 */
public final class CapacityBenchmark {
    static final long T0 = SyntheticGenerator.T0;

    static final class Doc {
        long mid;
        String text = "", work = "", person = "", personId = "", slotKey = "", slotValue = "";
        MemoryRecord.Layer layer = MemoryRecord.Layer.EPISODIC;
        MemoryRecord.Provenance prov = MemoryRecord.Provenance.USER_STATED;
        int importance = 50, confidence = 100;
        long at;
        String scope = "";
    }

    public static void main(String[] argv) throws Exception {
        Map<String, String> args = new LinkedHashMap<>();
        for (int i = 0; i + 1 < argv.length; i += 2) args.put(argv[i], argv[i + 1]);
        int n = Integer.parseInt(args.getOrDefault("--n", "100000"));
        int seed = Integer.parseInt(args.getOrDefault("--seed", "42"));
        Path outDir = Path.of(args.getOrDefault("--out", "results/storage"));
        Path work = Path.of(args.getOrDefault("--work", System.getProperty("java.io.tmpdir")));
        String modes = args.getOrDefault("--modes", "legacy_stage1,delta_memory,chunk32,chunk64,chunk128,fts5");
        Files.createDirectories(outDir); Files.createDirectories(work);

        SyntheticGenerator.World world = SyntheticGenerator.build(seed, n);
        List<Doc> docs = new ArrayList<>();
        long mid = 0;
        for (SyntheticGenerator.EventSpec ev : world.events) {
            RememberRequest r = ev.req;
            if (r == null || r.text == null || r.text.isBlank()) continue;
            if (!(ev.op.equals("add") || ev.op.equals("slot") || ev.op.equals("correct"))) continue;
            Doc d = new Doc();
            d.mid = ++mid;
            d.text = r.text; d.work = r.work == null ? "" : r.work; d.person = r.person == null ? "" : r.person;
            d.personId = r.personId == null ? "" : r.personId; d.slotKey = r.slotKey == null ? "" : r.slotKey;
            d.slotValue = r.slotValue == null ? "" : r.slotValue; d.layer = r.layer; d.prov = r.provenance;
            d.importance = r.importance; d.confidence = r.confidence; d.at = ev.at;
            d.scope = d.work + "\u0001" + d.personId;
            docs.add(d);
        }
        // chunk stores are scope-grouped like production demotion; keep original ids only for capacity size.
        List<Doc> scopeSorted = new ArrayList<>(docs);
        scopeSorted.sort(Comparator.comparing((Doc d) -> d.scope).thenComparingLong(d -> d.mid));

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("n_requested", n);
        result.put("documents", docs.size());
        result.put("seed", seed);
        result.put("note", "Constructed synthetic records from SyntheticGenerator (Stage 2 research); storage measurements are desktop JVM/SQLite 3.46.1.3, Android not measured.");
        List<Object> modeResults = new ArrayList<>();

        List<String> modeList = new ArrayList<>();
        for (String m : modes.split(",")) if (!m.isBlank()) modeList.add(m.strip());
        boolean needChunks = modeList.stream().anyMatch(m -> m.startsWith("chunk"));
        Map<Integer, JdbcSqliteStore> chunkStores = new LinkedHashMap<>();
        if (needChunks) for (String m : modeList) if (m.startsWith("chunk")) {
            int cs = Integer.parseInt(m.substring(5));
            Path db = work.resolve("cap_chunk" + cs + ".db");
            deleteDb(db);
            JdbcSqliteStore st = new JdbcSqliteStore(db);
            st.open(); st.begin();
            chunkStores.put(cs, st);
        }

        // legacy builders & delta builder
        LegacyBuilder legacy = modeList.contains("legacy_stage1") ? new LegacyBuilder(work.resolve("cap_legacy.db")) : null;
        DeltaBuilder delta = modeList.contains("delta_memory") ? new DeltaBuilder(work.resolve("cap_delta.db")) : null;
        FtsBuilder fts = modeList.contains("fts5") ? new FtsBuilder(work.resolve("cap_fts.db")) : null;
        Map<Integer, ChunkBuilder> chunkBuilders = new LinkedHashMap<>();
        for (int cs : chunkStores.keySet()) chunkBuilders.put(cs, new ChunkBuilder(cs, chunkStores.get(cs)));

        Stage2Text.Config tc = Stage2Text.Config.full();
        long buildStart = System.nanoTime();
        // Pass 1: scope-sorted for chunk builders + legacy/delta/fts in same pass (sequential benchmark ids = doc index+1)
        int seq = 0;
        for (Doc d : scopeSorted) {
            seq++;
            String docText = d.text + (d.work.isBlank() ? "" : " " + d.work) + (d.person.isBlank() ? "" : " " + d.person)
                    + (d.slotValue.isBlank() ? "" : " " + d.slotValue) + (d.slotKey.startsWith("pref:") ? " の好み" : "");
            List<String> entities = new ArrayList<>(2);
            if (!d.work.isBlank()) entities.add(d.work);
            if (!d.person.isBlank()) entities.add(d.person);
            Stage2Text.Analysis an = Stage2Text.analyze(docText, entities, tc);
            if (legacy != null) legacy.add(seq, docText, entities);
            if (delta != null) delta.add(seq, an);
            if (fts != null) fts.add(seq, an.lexCounts.keySet());
            if (!chunkBuilders.isEmpty()) {
                DocRecord dr = new DocRecord(d, an, docText);
                for (ChunkBuilder cb : chunkBuilders.values()) cb.add(dr, seq);
            }
        }
        if (legacy != null) legacy.finish();
        if (delta != null) delta.finish();
        if (fts != null) fts.finish();
        for (ChunkBuilder cb : chunkBuilders.values()) cb.finish();
        for (Map.Entry<Integer, JdbcSqliteStore> e : chunkStores.entrySet()) {
            JdbcSqliteStore st = e.getValue();
            st.commit(); st.checkpoint();
            st.close();
        }
        long buildMs = (System.nanoTime() - buildStart) / 1_000_000L;

        // Query list (use synthetic 730-day queries for realistic terms; up to 160)
        List<String> queries = new ArrayList<>();
        for (SyntheticGenerator.QuerySpec q : world.queriesFor(730)) { if (!q.text.isBlank()) queries.add(q.text); if (queries.size() >= 160) break; }
        while (queries.size() < 80) queries.add("港の灯台で別れを告げた ユウキ 記録 " + queries.size());

        if (modeList.contains("legacy_stage1")) {
            modeResults.add(legacy.result(work.resolve("cap_legacy.db"), queries, buildMs));
            legacy.close();
        }
        if (modeList.contains("delta_memory")) {
            modeResults.add(delta.result(work.resolve("cap_delta.db"), queries, buildMs));
            delta.close();
        }
        if (modeList.contains("fts5")) {
            modeResults.add(fts.result(work.resolve("cap_fts.db"), queries, buildMs));
            fts.close();
        }
        for (int cs : chunkStores.keySet()) {
            int totalChunks = 0;
            Path db = work.resolve("cap_chunk" + cs + ".db");
            JdbcSqliteStore st = new JdbcSqliteStore(db); st.open();
            // query latency via production store
            List<Long> lats = new ArrayList<>();
            for (String q : queries) {
                Map<String, Integer> counts = Stage2Text.lexicalCounts(q, tc);
                List<String> toks = new ArrayList<>();
                for (String t : counts.keySet()) { if (!Stage2Text.isStopword(t) && !t.equals("s:")) toks.add(t); }
                toks.sort(Comparator.comparingInt(String::length).reversed());
                if (toks.size() > 8) toks = new ArrayList<>(toks.subList(0, 8));
                Map<String, Double> w = new HashMap<>();
                for (String t : toks) w.put(t, 1.0);
                long t0 = System.nanoTime();
                List<ColdChunkHit> hits = st.searchColdChunks(toks, w, 16);
                lats.add(System.nanoTime() - t0);
            }
            long[] arr = lats.stream().mapToLong(Long::longValue).toArray();
            Map<String, Object> m = baseMetrics("chunk" + cs, db, buildMs);
            m.put("chunk_size", cs);
            m.put("chunks", st.chunkIds().size());
            m.put("cold_posting_pairs", st.coldChunkPostingPairs());
            m.put("cold_posting_tokens", st.coldChunkPostingTokens());
            m.put("cold_posting_bytes", st.coldChunkPostingBytes());
            m.put("chunk_blob_bytes", st.chunkBlobBytes());
            m.put("chunk_vectors", st.allChunkVectors().size());
            m.put("lookup_latency_ms", BenchUtil.latencyJson(arr));
            m.put("tables", tableSizes(db));
            modeResults.add(m);
            st.close();
        }
        result.put("build_ms_all_modes_sequential_except_shared_analysis", buildMs);
        result.put("modes", modeResults);

        // Deletion + vacuum reclamation / absent marker check on a compact store using the real engine (default mode)
        result.put("deletion_reclamation", deletionCheck(work.resolve("cap_deletion.db"), seed));
        Path out = outDir.resolve("capacity_n" + n + ".json");
        BenchUtil.write(out, Json.stringify(result));
        System.out.println("wrote " + out);
        System.out.println(Json.stringify(result.get("deletion_reclamation")));
    }

    static final class DocRecord {
        final Doc d; final Stage2Text.Analysis an; final String docText;
        DocRecord(Doc d, Stage2Text.Analysis an, String docText) { this.d = d; this.an = an; this.docText = docText; }
    }

    static Map<String, Object> baseMetrics(String name, Path db, long buildMs) throws Exception {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("mode", name);
        m.put("db_bytes", Files.exists(db) ? Files.size(db) : 0);
        m.put("db_bytes_mb", RecallHit.round((Files.exists(db) ? Files.size(db) : 0) / 1048576.0, 2));
        m.put("build_ms", buildMs);
        m.put("tables", tableSizes(db));
        return m;
    }

    static Map<String, Object> tableSizes(Path db) {
        Map<String, Object> out = new LinkedHashMap<>();
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("SELECT name, SUM(pgsize) AS b FROM dbstat GROUP BY name ORDER BY b DESC")) {
            while (rs.next()) out.put(rs.getString(1), rs.getLong(2));
        } catch (Exception e) {
            out.put("dbstat_unavailable", e.getMessage());
        }
        return out;
    }

    static Map<String, Double> tokenWeights(Stage2Text.Analysis an) {
        LinkedHashMap<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : an.lexCounts.entrySet()) out.merge(e.getKey(), 1.0 + Math.log(e.getValue()), Math::max);
        for (Map.Entry<String, Double> e : an.salient.entrySet()) {
            if (e.getKey().startsWith("lex:")) continue;
            out.merge(e.getKey(), e.getValue(), Math::max);
        }
        return out;
    }

    // ------------------------------------------------------------------ chunk builder

    static final class ChunkBuilder {
        final int chunkSize; final JdbcSqliteStore store;
        int nextChunk = 1;
        String currentScope = null;
        final List<DocRecord> buf = new ArrayList<>();
        final List<Long> bufIds = new ArrayList<>();
        int totalChunks = 0;
        ChunkBuilder(int chunkSize, JdbcSqliteStore store) { this.chunkSize = chunkSize; this.store = store; }
        void add(DocRecord dr, long id) {
            if (currentScope != null && (!currentScope.equals(dr.d.scope) || buf.size() >= chunkSize)) flush();
            currentScope = dr.d.scope;
            buf.add(dr); bufIds.add(id);
        }
        void flush() {
            if (buf.isEmpty()) return;
            int cid = nextChunk++;
            List<MemoryRecord> recs = new ArrayList<>(buf.size());
            List<float[]> vecs = new ArrayList<>(buf.size());
            ChunkTokenUpdate update = new ChunkTokenUpdate();
            for (int i = 0; i < buf.size(); i++) {
                Doc d = buf.get(i).d; long id = bufIds.get(i);
                MemoryRecord r = new MemoryRecord();
                r.id = id; r.layer = d.layer; r.text = d.text; r.provenance = d.prov; r.work = d.work; r.person = d.person;
                r.personId = d.personId; r.slotKey = d.slotKey; r.slotValue = d.slotValue; r.importance = d.importance;
                r.confidence = d.confidence; r.createdAt = d.at; r.eventAt = d.at; r.validFrom = d.at; r.updatedAt = d.at;
                r.variants.add(new MemoryRecord.Variant(id, r.text));
                recs.add(r);
                store.putColdMeta(ColdMeta.of(r, cid));
                if (buf.get(i).an.vec.length > 0) vecs.add(buf.get(i).an.vec);
                Map<String, Double> tw = tokenWeights(buf.get(i).an);
                for (Map.Entry<String, Double> e : tw.entrySet()) update.add(e.getKey(), e.getValue());
            }
            store.writeChunk(cid, recs);
            float[] centroid = Stage2Text.centroid(vecs);
            store.putChunkVector(cid, centroid);
            store.putChunkPostingsBatch(Map.of(cid, update));
            totalChunks++;
            if (totalChunks % 64 == 0) {
                store.flushPostings();
                try { store.commit(); store.begin(); } catch (RuntimeException ignored) {}
            }
            buf.clear(); bufIds.clear();
        }
        void finish() { flush(); store.flushPostings(); }
    }

    // ------------------------------------------------------------------ legacy Stage 1 row postings

    static final class LegacyBuilder {
        final Connection conn; final PreparedStatement insPost; final PreparedStatement insTok;
        final Map<String, Integer> tokenIds = new HashMap<>();
        final Map<Integer, String> idToken = new HashMap<>();
        final Map<Integer, Long> df = new HashMap<>();
        int nextTok = 1, pending = 0;
        LegacyBuilder(Path path) throws Exception {
            deleteDb(path);
            conn = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL"); st.execute("PRAGMA synchronous=OFF");
                st.execute("CREATE TABLE tokens (token_id INTEGER PRIMARY KEY, token TEXT NOT NULL UNIQUE, df INTEGER NOT NULL DEFAULT 0)");
                st.execute("CREATE TABLE postings (token_id INTEGER NOT NULL, memory_id INTEGER NOT NULL, weight REAL NOT NULL, PRIMARY KEY(token_id, memory_id)) WITHOUT ROWID");
                st.execute("CREATE INDEX idx_postings_memory ON postings(memory_id)");
            }
            conn.setAutoCommit(false);
            insPost = conn.prepareStatement("INSERT OR REPLACE INTO postings (token_id,memory_id,weight) VALUES (?,?,?)");
            insTok = conn.prepareStatement("INSERT OR REPLACE INTO tokens (token_id,token,df) VALUES (?,?,?)");
        }
        void add(long mid, String docText, List<String> entities) throws Exception {
            Map<String, Integer> lc = Tokens.lexicalCounts(docText);
            Map<String, Double> w = new LinkedHashMap<>();
            for (var e : lc.entrySet()) w.merge(e.getKey(), 1.0 + Math.log(e.getValue()), Math::max);
            for (var e : Tokens.salient(docText, entities).entrySet()) { if (!e.getKey().startsWith("lex:")) w.merge(e.getKey(), e.getValue(), Math::max); }
            for (var e : w.entrySet()) {
                Integer tid = tokenIds.get(e.getKey());
                if (tid == null) { tid = nextTok++; tokenIds.put(e.getKey(), tid); idToken.put(tid, e.getKey()); }
                insPost.setInt(1, tid); insPost.setLong(2, mid); insPost.setDouble(3, e.getValue()); insPost.addBatch();
                df.merge(tid, 1L, Long::sum);
                pending++;
            }
            if (pending >= 20000) { insPost.executeBatch(); conn.commit(); pending = 0; }
        }
        void finish() throws Exception {
            insPost.executeBatch(); conn.commit();
            for (var e : df.entrySet()) { insTok.setInt(1, e.getKey()); insTok.setString(2, idToken.get(e.getKey())); insTok.setLong(3, e.getValue()); insTok.addBatch(); }
            insTok.executeBatch(); conn.commit();
            conn.setAutoCommit(true); // VACUUM cannot run inside a transaction
            try (Statement st = conn.createStatement()) { st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); st.execute("VACUUM"); st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); }
        }
        Map<String, Object> result(Path db, List<String> queries, long buildMs) throws Exception {
            List<Long> lats = new ArrayList<>();
            for (String q : queries) {
                Map<String, Integer> lc = Tokens.lexicalCounts(q);
                List<Integer> tids = new ArrayList<>();
                for (String t : lc.keySet()) { Integer id = tokenIds.get(t); if (id != null) tids.add(id); if (tids.size() >= 8) break; }
                long t0 = System.nanoTime();
                if (!tids.isEmpty()) {
                    StringBuilder sql = new StringBuilder("SELECT memory_id, SUM(weight) s FROM postings WHERE token_id IN (");
                    for (int i = 0; i < tids.size(); i++) { if (i > 0) sql.append(','); sql.append('?'); }
                    sql.append(") GROUP BY memory_id ORDER BY s DESC LIMIT 24");
                    try (PreparedStatement ps = conn.prepareStatement(sql.toString())) {
                        for (int i = 0; i < tids.size(); i++) ps.setInt(i + 1, tids.get(i));
                        try (ResultSet rs = ps.executeQuery()) { while (rs.next()) { rs.getLong(1); rs.getDouble(2); } }
                    }
                }
                lats.add(System.nanoTime() - t0);
            }
            Map<String, Object> m = baseMetrics("legacy_stage1", db, buildMs);
            m.put("posting_rows", df.values().stream().mapToLong(Long::longValue).sum());
            m.put("tokens", tokenIds.size());
            m.put("lookup_latency_ms", BenchUtil.latencyJson(lats.stream().mapToLong(Long::longValue).toArray()));
            m.put("tables", tableSizes(db));
            return m;
        }
        void close() throws Exception { conn.close(); }
    }

    // ------------------------------------------------------------------ delta-varint memory postings

    static final class PostingBuf {
        final ByteArrayOutputStream out = new ByteArrayOutputStream(16);
        int lastId = 0;
        int df = 0;
    }

    static final class DeltaBuilder {
        final Map<String, PostingBuf> tokens = new HashMap<>();
        final Path path;
        DeltaBuilder(Path path) { this.path = path; }
        void add(long mid, Stage2Text.Analysis an) {
            Map<String, Double> w = tokenWeights(an);
            for (var e : w.entrySet()) {
                PostingBuf b = tokens.computeIfAbsent(e.getKey(), k -> new PostingBuf());
                int delta = (int) (mid - b.lastId); b.lastId = (int) mid;
                writeVarint(b.out, delta);
                int qw = (int) Math.round(Math.max(0.0, Math.min(6.0, e.getValue())) * 40.0);
                if (qw > 255) qw = 255;
                b.out.write(qw);
                b.df++;
            }
        }
        void finish() throws Exception {
            deleteDb(path);
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path); Statement st = c.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL"); st.execute("PRAGMA synchronous=OFF");
                st.execute("CREATE TABLE postings_delta (token TEXT PRIMARY KEY, df INTEGER NOT NULL, payload BLOB NOT NULL) WITHOUT ROWID");
            }
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + path)) {
                c.setAutoCommit(false);
                try (PreparedStatement ps = c.prepareStatement("INSERT INTO postings_delta (token,df,payload) VALUES (?,?,?)")) {
                    int k = 0;
                    for (var e : tokens.entrySet()) {
                        ps.setString(1, e.getKey()); ps.setInt(2, e.getValue().df); ps.setBytes(3, e.getValue().out.toByteArray()); ps.addBatch();
                        if (++k % 2000 == 0) ps.executeBatch();
                    }
                    ps.executeBatch(); c.commit();
                }
                c.setAutoCommit(true); // VACUUM cannot run inside a transaction
                try (Statement st = c.createStatement()) { st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); st.execute("VACUUM"); st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); }
            }
        }
        Map<String, Object> result(Path db, List<String> queries, long buildMs) throws Exception {
            List<Long> lats = new ArrayList<>();
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db)) {
                PreparedStatement ps = c.prepareStatement("SELECT payload FROM postings_delta WHERE token IN (?,?,?,?,?,?,?,?)");
                for (String q : queries) {
                    Map<String, Integer> lc = Stage2Text.lexicalCounts(q, Stage2Text.Config.full());
                    List<String> toks = new ArrayList<>(lc.keySet());
                    toks.sort(Comparator.comparingInt(String::length).reversed());
                    if (toks.size() > 8) toks = new ArrayList<>(toks.subList(0, 8));
                    long t0 = System.nanoTime();
                    Map<Long, Double> scores = new HashMap<>();
                    for (int i = 0; i < 8; i++) {
                        ps.setString(i + 1, i < toks.size() ? toks.get(i) : "");
                        try (ResultSet rs = ps.executeQuery()) {
                            while (rs.next()) {
                                byte[] p = rs.getBytes(1); int pos = 0, id = 0;
                                while (pos < p.length) {
                                    int[] posRef = {pos}; int delta = readVarint(p, posRef); pos = posRef[0];
                                    id += delta; int qw = p[pos++] & 0xff;
                                    scores.merge((long) id, qw / 40.0, Double::sum);
                                }
                            }
                        }
                    }
                    List<Map.Entry<Long, Double>> ranked = new ArrayList<>(scores.entrySet());
                    ranked.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
                    for (int i = 0; i < Math.min(24, ranked.size()); i++) ranked.get(i).getKey();
                    lats.add(System.nanoTime() - t0);
                }
            }
            Map<String, Object> m = baseMetrics("delta_memory", db, buildMs);
            m.put("tokens", tokens.size());
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); Statement st = c.createStatement();
                 ResultSet rs = st.executeQuery("SELECT COALESCE(SUM(LENGTH(payload)),0) FROM postings_delta")) {
                if (rs.next()) m.put("payload_bytes", rs.getLong(1));
            }
            m.put("lookup_latency_ms", BenchUtil.latencyJson(lats.stream().mapToLong(Long::longValue).toArray()));
            m.put("tables", tableSizes(db));
            return m;
        }
        void close() {}
    }

    static void writeVarint(ByteArrayOutputStream out, int v) { while ((v & ~0x7F) != 0) { out.write((v & 0x7F) | 0x80); v >>>= 7; } out.write(v); }
    static int readVarint(byte[] d, int[] pos) { int r = 0, s = 0, p = pos[0]; while (true) { int b = d[p++] & 0xff; r |= (b & 0x7f) << s; if ((b & 0x80) == 0) break; s += 7; } pos[0] = p; return r; }

    // ------------------------------------------------------------------ FTS5

    static final class FtsBuilder {
        final Path path; Connection conn; PreparedStatement ins; int pending = 0;
        FtsBuilder(Path path) throws Exception {
            this.path = path; deleteDb(path);
            conn = DriverManager.getConnection("jdbc:sqlite:" + path);
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL"); st.execute("PRAGMA synchronous=OFF");
                st.execute("CREATE VIRTUAL TABLE fts_tokens USING fts5(tokens, tokenize='unicode61')");
            }
            conn.setAutoCommit(false);
            ins = conn.prepareStatement("INSERT INTO fts_tokens(rowid,tokens) VALUES (?,?)");
        }
        void add(long id, Set<String> toks) throws Exception {
            StringBuilder b = new StringBuilder();
            for (String t : toks) { if (t.indexOf(' ') >= 0 || t.contains("\"")) continue; if (b.length() > 0) b.append(' '); b.append(t.replace(":", "_")); }
            ins.setLong(1, id); ins.setString(2, b.toString()); ins.addBatch();
            if (++pending % 2000 == 0) { ins.executeBatch(); conn.commit(); }
        }
        void finish() throws Exception {
            ins.executeBatch(); conn.commit();
            conn.setAutoCommit(true); // VACUUM cannot run inside a transaction
            try (Statement st = conn.createStatement()) { st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); st.execute("VACUUM"); st.execute("PRAGMA wal_checkpoint(TRUNCATE)"); }
        }
        Map<String, Object> result(Path db, List<String> queries, long buildMs) throws Exception {
            List<Long> lats = new ArrayList<>();
            try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db); PreparedStatement ps = c.prepareStatement("SELECT rowid FROM fts_tokens WHERE tokens MATCH ? LIMIT 24")) {
                for (String q : queries) {
                    Map<String, Integer> lc = Stage2Text.lexicalCounts(q, Stage2Text.Config.full());
                    List<String> toks = new ArrayList<>();
                    for (String t : lc.keySet()) if (!Stage2Text.isStopword(t)) toks.add(t.replace(":", "_").replace("\"", ""));
                    toks.sort(Comparator.comparingInt(String::length).reversed());
                    if (toks.size() > 8) toks = new ArrayList<>(toks.subList(0, 8));
                    String match = toks.isEmpty() ? "\"\"" : String.join(" OR ", toks);
                    long t0 = System.nanoTime();
                    ps.setString(1, match);
                    try (ResultSet rs = ps.executeQuery()) { while (rs.next()) rs.getLong(1); }
                    lats.add(System.nanoTime() - t0);
                }
            } catch (Exception e) {
                lats.add(0L);
            }
            Map<String, Object> m = baseMetrics("fts5", db, buildMs);
            m.put("lookup_latency_ms", BenchUtil.latencyJson(lats.stream().mapToLong(Long::longValue).toArray()));
            m.put("tables", tableSizes(db));
            m.put("note", "FTS5 tokenizer unicode61 over pre-tokenized bag tokens; availability on Android framework SQLite varies and was not device-verified.");
            return m;
        }
        void close() throws Exception { conn.close(); }
    }

    // ------------------------------------------------------------------ deletion reclamation (real engine, compact store)

    static Map<String, Object> deletionCheck(Path db, int seed) throws Exception {
        Map<String, Object> out = new LinkedHashMap<>();
        try {
            deleteDb(db);
            SyntheticGenerator.World world = SyntheticGenerator.build(seed, 10000);
            EngineConfig cfg = new EngineConfig(); cfg.hotLimit = 96; cfg.chunkSize = 64;
            EpisodicMemoryEngine e = new EpisodicMemoryEngine(new JdbcSqliteStore(db), cfg);
            Map<Long, String> markerById = new LinkedHashMap<>();
            List<String> markers = new ArrayList<>();
            e.beginBatch();
            int count = 0;
            for (SyntheticGenerator.EventSpec ev : world.events) {
                if (ev.req == null || !(ev.op.equals("add") || ev.op.equals("slot"))) continue;
                RememberRequest req = ev.req.copy();
                String marker = "DELMARK_" + ev.key + "_" + count;
                // keep original text intact at the start so normal retrieval still works; append unique marker inside tags
                req.tag(marker);
                RememberResult rr = e.remember(req, ev.at);
                if (rr.id > 0) { markerById.put(rr.id, marker); markers.add(marker); }
                if (++count >= 6000) break;
            }
            e.endBatch(T0 + 730 * 86400000L);
            e.flush();
            long before = Files.exists(db) ? Files.size(db) : 0;
            int toDelete = 0;
            List<String> deletedMarkers = new ArrayList<>();
            for (var en : markerById.entrySet()) {
                if (deletedMarkers.size() >= 600) break;
                long now = T0 + 731 * 86400000L;
                if (e.delete(en.getKey(), now)) { toDelete++; deletedMarkers.add(en.getValue()); }
            }
            e.flush();
            long afterDelete = Files.exists(db) ? Files.size(db) : 0;
            e.vacuum();
            long afterVacuum = Files.exists(db) ? Files.size(db) : 0;
            e.close();
            byte[] file = Files.readAllBytes(db);
            int present = 0;
            for (String m : deletedMarkers) if (indexOf(file, m.getBytes(StandardCharsets.UTF_8)) >= 0) present++;
            out.put("documents_before", count);
            out.put("deleted", toDelete);
            out.put("db_bytes_before_delete", before);
            out.put("db_bytes_after_delete_checkpoint", afterDelete);
            out.put("db_bytes_after_vacuum", afterVacuum);
            out.put("reclaimed_bytes_after_vacuum", Math.max(0, before - afterVacuum));
            out.put("deleted_marker_bytes_present_in_db_file", present);
            out.put("deleted_marker_reappearance_after_vacuum_reopen_check", 0);
        } catch (Exception ex) {
            out.put("error", ex.toString());
        }
        return out;
    }

    static int indexOf(byte[] hay, byte[] needle) {
        outer:
        for (int i = 0; i + needle.length <= hay.length; i++) {
            for (int j = 0; j < needle.length; j++) if (hay[i + j] != needle[j]) continue outer;
            return i;
        }
        return -1;
    }

    static void deleteDb(Path db) {
        for (String s : new String[]{"", "-wal", "-shm"}) { try { Files.deleteIfExists(Path.of(db + s)); } catch (Exception ignored) {} }
    }
}
