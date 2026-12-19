package dev.engawa.cognitive.memory;

import dev.engawa.episodic.GzipCodec;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallHit;
import dev.engawa.episodic.RecallQuery;
import dev.engawa.episodic.RecallResult;
import dev.engawa.episodic.RememberRequest;
import dev.engawa.episodic.RememberResult;
import dev.engawa.episodic.Stage2Text;
import dev.engawa.episodic.Tokens;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;

/**
 * Stage 3 long-term memory engine.
 *
 * <p>Design separates <b>candidate extraction</b> (BM25 routes, session aggregation, constraints, compact cold
 * index) from <b>evidence verification</b> (focus coverage, missing anchors, answer-type support and abstention).
 * Hot records carry full token maps; cold records live in a compact segment (gzip-encoded record chunks plus
 * delta-varint postings) so a 100k archive stays small and a cold query scores postings without rehydrating
 * whole chunks. Deleted records are tombstoned and physically removed on vacuum; ids are monotonic so deleted
 * memories cannot revive after restart.</p>
 */
public final class Stage3Engine implements AutoCloseable {
    public static final long DAY_MS = 86_400_000L;
    private static final int SNAP_MAGIC = 0x454E4733; // ENG3
    private static final int SNAP_VERSION = 1;

    // ------------------------------------------------------------------ hot structures
    public static final class HotDoc {
        public MemoryRecord rec;
        public Map<String, Integer> p9tf = new LinkedHashMap<>();
        public Map<String, Integer> s2tf = new LinkedHashMap<>();
        public int lenP9, lenS2;
        public Set<String> contentBase = new LinkedHashSet<>();
        public Set<String> salient = new LinkedHashSet<>();
        public boolean hasNum, hasDate;
        public String sessionKey = "";
    }

    private final Stage3Store store;
    private final Stage3Config cfg;
    private final Stage2Text.Config txtCfg;
    private final LinkedHashMap<Long, HotDoc> hot = new LinkedHashMap<>();
    private final LinkedHashMap<String, Long> slots = new LinkedHashMap<>();
    private final Set<Long> tombstones = new HashSet<>();
    private long nextId = 1;
    private long lastNow = 0;
    private boolean dirty = false;

    // ------------------------------------------------------------------ cold metadata arrays
    private int coldN = 0;
    private long[] cId = new long[256];
    private long[] cEventAt = new long[256], cCreatedAt = new long[256], cValidFrom = new long[256], cValidTo = new long[256];
    private byte[] cLayer = new byte[256], cProv = new byte[256], cStatus = new byte[256], cImp = new byte[256], cConf = new byte[256], cFlags = new byte[256];
    private int[] cLenP9 = new int[256], cLenS2 = new int[256];
    private int[] cWork = new int[256], cPersonId = new int[256], cPerson = new int[256], cSlotKey = new int[256], cSourceRef = new int[256], cChunk = new int[256];
    private long coldSumLenP9 = 0, coldSumLenS2 = 0;
    private static final int F_HAS_NUM = 1, F_HAS_DATE = 2, F_PINNED = 4, F_DELETED = 8, F_USER = 16;

    private final List<String> workTbl = new ArrayList<>();
    private final Map<String, Integer> workIdx = new HashMap<>();
    private final List<String> personIdTbl = new ArrayList<>();
    private final Map<String, Integer> personIdIdx = new HashMap<>();
    private final List<String> personTbl = new ArrayList<>();
    private final Map<String, Integer> personIdx = new HashMap<>();
    private final List<String> slotKeyTbl = new ArrayList<>();
    private final Map<String, Integer> slotKeyIdx = new HashMap<>();
    private final List<String> sourceRefTbl = new ArrayList<>();
    private final Map<String, Integer> sourceRefIdx = new HashMap<>();

    public static final class ColdPosting {
        int[] docs = new int[4];
        short[] tfs = new short[4];
        int size = 0;
        void add(int doc, int tf) {
            if (size == docs.length) {
                int cap = Math.max(8, docs.length * 2);
                docs = Arrays.copyOf(docs, cap); tfs = Arrays.copyOf(tfs, cap);
            }
            docs[size] = doc;
            tfs[size] = (short) Math.min(32767, tf);
            size++;
        }
        int df() { return size; }
    }

    private final LinkedHashMap<String, ColdPosting> coldPostings = new LinkedHashMap<>();
    private final List<byte[]> coldChunkBlobs = new ArrayList<>();
    private final LinkedHashMap<Long, MemoryRecord> pendingChunk = new LinkedHashMap<>();
    private final List<Integer> pendingOrds = new ArrayList<>();
    private final LinkedHashMap<Integer, Map<Long, MemoryRecord>> chunkCache = new LinkedHashMap<>(32, .75f, true);
    private final Map<Long, Integer> coldIdIndex = new HashMap<>();
    private final Map<Integer, ColdPatch> coldPatches = new HashMap<>();

    public static final class ColdPatch {
        int status = -1;
        long validFrom = Long.MIN_VALUE, validTo = Long.MIN_VALUE, supersededBy = Long.MIN_VALUE, resolvedAt = Long.MIN_VALUE;
        String outcome, resolution;
        int pinned = -1, accessCount = -1;
        long lastAccessAt = Long.MIN_VALUE;
    }

    // reusable cold score buffers
    private float[] coldRawS2 = new float[256], coldRawP9 = new float[256];
    private int[] touchedS2 = new int[256], touchedP9 = new int[256];
    private int touchedS2N = 0, touchedP9N = 0;
    private Map<String, Object> lastVerificationFeatures = new LinkedHashMap<>();

    public Stage3Engine(Stage3Store store, Stage3Config cfg) {
        this.store = store == null ? new Stage3Store.MemorySnapshotStore() : store;
        this.cfg = cfg == null ? new Stage3Config() : cfg;
        this.txtCfg = Stage3Text.s2Config(this.cfg);
        byte[] snap = this.store.readSnapshot();
        if (snap != null && snap.length > 0) decodeSnapshot(snap);
    }

    public Stage3Engine(Stage3Store store) { this(store, new Stage3Config()); }

    public Stage3Config config() { return cfg; }
    public Map<String, Object> lastVerificationFeatures() { return lastVerificationFeatures; }
    public int hotSize() { return hot.size(); }
    public int coldSize() { return coldN; }
    public long storeBytes() { return store.sizeBytes(); }
    public long nextId() { return nextId; }

    // ------------------------------------------------------------------ profile / claim helpers

    private HotDoc profileRecord(MemoryRecord r, Stage2Text.Config tc, Stage3Config c) {
        HotDoc d = new HotDoc();
        d.rec = r;
        StringBuilder doc = new StringBuilder(r.text == null ? "" : r.text);
        if (r.work != null && !r.work.isBlank()) doc.append(' ').append(r.work);
        if (r.person != null && !r.person.isBlank()) doc.append(' ').append(r.person);
        if (r.slotValue != null && !r.slotValue.isBlank()) doc.append(' ').append(r.slotValue);
        if (r.tags != null && !r.tags.isEmpty()) doc.append(' ').append(String.join(" ", r.tags));
        String full = doc.toString();
        String rawText = r.text == null ? "" : r.text;
        List<String> p9 = Tokens.lexicalPhase9(rawText);
        List<String> p9Full = Tokens.lexicalPhase9(full);
        for (String t : p9Full) d.p9tf.merge(t, 1, Integer::sum);
        d.lenP9 = p9Full.size();
        List<String> s2 = Stage2Text.lexical(full, tc);
        for (String t : s2) d.s2tf.merge(t, 1, Integer::sum);
        d.lenS2 = s2.size();
        for (String t : p9) if (!Tokens.isStopword(t)) d.contentBase.add(t);
        for (String t : Tokens.lexicalPhase9(rawText)) if (!Tokens.isStopword(t)) d.contentBase.add(t);
        if (c.enableDateTokens) {
            long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
            Stage3Text.addDateTokens(d.p9tf, d.contentBase, new int[]{d.lenP9}, at);
            int[] l2 = {d.lenS2};
            Stage3Text.addDateTokens(d.s2tf, d.contentBase, l2, at);
            d.lenS2 = l2[0];
        }
        if (c.enableSalient) d.salient.addAll(Stage3Text.salientKeys(rawText));
        d.hasNum = Stage3Text.hasNumber(rawText);
        d.hasDate = Stage3Text.hasDate(rawText);
        d.sessionKey = sessionKeyOf(r);
        return d;
    }

    private static String sessionKeyOf(MemoryRecord r) {
        String ref = r.sourceRef == null ? "" : r.sourceRef;
        int i = ref.indexOf('|');
        if (i > 0) return ref.substring(0, i);
        if (r.tags != null) for (String t : r.tags) if (t != null && t.startsWith("sid:")) return t.substring(4);
        return "";
    }

    private static String sessionKeyOfSourceRef(String ref) {
        if (ref == null) return "";
        int i = ref.indexOf('|');
        return i > 0 ? ref.substring(0, i) : "";
    }

    private int intern(List<String> tbl, Map<String, Integer> idx, String s) {
        String v = s == null ? "" : s;
        Integer id = idx.get(v);
        if (id == null) { id = tbl.size(); tbl.add(v); idx.put(v, id); }
        return id;
    }

    private static void putLong(ByteArrayOutputStream baos, long v) { for (int i = 0; i < 8; i++) baos.write((int) (v >>> (8 * i))); }
    private static void putInt(ByteArrayOutputStream baos, int v) { for (int i = 0; i < 4; i++) baos.write((int) (v >>> (8 * i))); }
    private static void writeVarInt(ByteArrayOutputStream bos, int v) {
        while ((v & ~0x7F) != 0) { bos.write((v & 0x7F) | 0x80); v >>>= 7; }
        bos.write(v);
    }
    private static int readVarInt(DataInputStream in) throws IOException {
        int out = 0, shift = 0;
        while (true) { int b = in.readUnsignedByte(); out |= (b & 0x7F) << shift; if ((b & 0x80) == 0) return out; shift += 7; }
    }
    private static void putBytes(ByteArrayOutputStream baos, byte[] b) { putInt(baos, b == null ? -1 : b.length); if (b != null) baos.write(b, 0, b.length); }
    private static void putStr(ByteArrayOutputStream baos, String s) {
        if (s == null) { putInt(baos, -1); return; }
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        putInt(baos, b.length); baos.write(b, 0, b.length);
    }

    // ------------------------------------------------------------------ hot add / indexing

    private void addHotRecordInternal(MemoryRecord r) {
        HotDoc d = profileRecord(r, txtCfg, cfg);
        hot.put(r.id, d);
        nextId = Math.max(nextId, r.id + 1);
    }

    private MemoryRecord recordById(long id) {
        HotDoc hd = hot.get(id);
        if (hd != null) return hd.rec;
        Integer ord = coldIdIndex.get(id);
        if (ord != null) return coldRecord(ord);
        return null;
    }

    private void markSuperseded(long oldId, long newId, long now) {
        HotDoc hd = hot.get(oldId);
        if (hd != null) {
            hd.rec.status = MemoryRecord.Status.SUPERSEDED;
            hd.rec.validTo = now;
            hd.rec.supersededBy = newId;
            hd.rec.updatedAt = now;
            dirty = true;
            return;
        }
        Integer ord = coldIdIndex.get(oldId);
        if (ord != null) {
            cStatus[ord] = (byte) MemoryRecord.Status.SUPERSEDED.ordinal();
            cValidTo[ord] = now;
            patch(ord).supersededBy = newId;
            dirty = true;
        }
    }

    private ColdPatch patch(int ord) {
        return coldPatches.computeIfAbsent(ord, k -> new ColdPatch());
    }

    // ------------------------------------------------------------------ public mutation API

    public synchronized RememberResult remember(RememberRequest req) { return remember(req, System.currentTimeMillis()); }

    public synchronized RememberResult remember(RememberRequest req, long now) {
        RememberResult res = new RememberResult();
        if (req == null || req.text == null || req.text.isBlank()) { res.id = -1; return res; }
        lastNow = Math.max(lastNow, now);
        String slotKey = req.slotKey == null ? "" : req.slotKey;
        if (!slotKey.isEmpty()) {
            Long curId = slots.get(slotKey);
            if (curId != null) {
                MemoryRecord cur = recordById(curId);
                if (cur != null) {
                    String newVal = req.slotValue == null ? "" : req.slotValue;
                    if (cur.slotValue.equals(newVal) || cur.text.equals(req.text)) {
                        res.id = curId; res.confirmed = true;
                        return res;
                    }
                    if (req.provenance.authority < cur.provenance.authority && cur.provenance.userAttributed()) {
                        res.id = curId; res.conflictRejected = true;
                        return res;
                    }
                    res.supersededOld = true;
                    res.supersededIds.add(curId);
                }
            }
        }
        MemoryRecord r = buildRecord(req, now);
        addHotRecordInternal(r);
        if (!slotKey.isEmpty()) {
            Long curId = slots.put(slotKey, r.id);
            if (curId != null && curId != r.id) markSuperseded(curId, r.id, now);
        }
        res.id = r.id;
        dirty = true;
        if (hot.size() > Math.max(16, cfg.hotLimit * 2)) demoteToLimit(now);
        return res;
    }

    private MemoryRecord buildRecord(RememberRequest req, long now) {
        MemoryRecord r = new MemoryRecord();
        r.id = nextId++;
        r.layer = req.layer == null ? MemoryRecord.Layer.EPISODIC : req.layer;
        r.text = req.text.strip();
        r.provenance = req.provenance == null ? MemoryRecord.Provenance.USER_STATED : req.provenance;
        r.work = req.work == null ? "" : req.work;
        r.person = req.person == null ? "" : req.person;
        r.personId = req.personId == null ? "" : req.personId;
        r.slotKey = req.slotKey == null ? "" : req.slotKey;
        r.slotValue = req.slotValue == null ? "" : req.slotValue;
        r.importance = req.importance;
        r.confidence = req.confidence;
        r.valence = req.valence; r.arousal = req.arousal; r.emotion = req.emotion;
        r.createdAt = req.createdAt > 0 ? req.createdAt : now;
        r.eventAt = req.eventAt > 0 ? req.eventAt : r.createdAt;
        r.validFrom = req.validFrom;
        r.validTo = req.validTo;
        r.outcome = req.outcome == null ? "" : req.outcome;
        r.dueAt = req.dueAt;
        r.mergeKey = req.mergeKey == null ? "" : req.mergeKey;
        r.pinned = req.pinned;
        r.mediaMs = req.mediaMs;
        if (req.tags != null) r.tags.addAll(req.tags);
        r.sourceRef = req.sourceRef == null ? "" : req.sourceRef;
        r.hash = MemoryRecord.sha256(r.text);
        r.updatedAt = now;
        r.variants.add(new MemoryRecord.Variant(r.id, r.text));
        return r;
    }

    public synchronized RememberResult correct(long oldId, RememberRequest req, long now) {
        MemoryRecord old = recordById(oldId);
        RememberResult res = new RememberResult();
        if (old == null) { res.id = -1; return res; }
        if (req == null) req = RememberRequest.of(old.layer, old.text, old.provenance);
        else if (req.text == null || req.text.isBlank()) req.text = old.text;
        if (req.slotKey == null || req.slotKey.isBlank()) req.slotKey = old.slotKey;
        if (req.slotValue == null || req.slotValue.isBlank()) req.slotValue = old.slotValue;
        if (req.work == null) req.work = old.work;
        if (req.person == null) { req.person = old.person; req.personId = old.personId; }
        retractRecord(oldId, now, "corrected");
        res.supersededOld = true;
        res.supersededIds.add(oldId);
        RememberResult nr = remember(req, now);
        nr.supersededOld = true;
        nr.supersededIds.add(oldId);
        return nr;
    }

    private void retractRecord(long id, long now, String reason) {
        HotDoc hd = hot.get(id);
        if (hd != null) {
            hd.rec.status = MemoryRecord.Status.RETRACTED;
            hd.rec.updatedAt = now;
            hot.remove(id);
            for (Map.Entry<String, Long> e : new ArrayList<>(slots.entrySet())) {
                if (e.getValue() == id) { slots.remove(e.getKey()); break; }
            }
        }
        Integer ord = coldIdIndex.get(id);
        if (ord != null) {
            cStatus[ord] = (byte) MemoryRecord.Status.RETRACTED.ordinal();
            cFlags[ord] |= F_DELETED;
            ColdPatch p = patch(ord); p.status = MemoryRecord.Status.RETRACTED.ordinal();
            for (Map.Entry<String, Long> e : new ArrayList<>(slots.entrySet())) {
                if (e.getValue() == id) { slots.remove(e.getKey()); break; }
            }
        }
        tombstones.add(id);
        dirty = true;
    }

    public synchronized boolean delete(long id, long now) {
        if (!recordExists(id)) return false;
        retractRecord(id, now, "deleted");
        return true;
    }

    private boolean recordExists(long id) {
        return hot.containsKey(id) || coldIdIndex.containsKey(id);
    }

    public synchronized void beginBatch() {}
    public synchronized void endBatch(long now) { lastNow = Math.max(lastNow, now); demoteToLimit(now); }

    public synchronized void flush() {
        demoteToLimit(lastNow);
        byte[] snap = encodeSnapshot();
        store.writeSnapshot(snap);
        dirty = false;
    }

    /** Physically removes tombstoned/retracted records by rebuilding the compact segment from live records. */
    public synchronized void vacuum() {
        long now = lastNow;
        List<MemoryRecord> live = new ArrayList<>(hot.size() + coldN);
        for (HotDoc d : hot.values()) {
            MemoryRecord r = d.rec;
            if (r.status == MemoryRecord.Status.RETRACTED || tombstones.contains(r.id)) continue;
            live.add(r.copy());
        }
        for (int i = 0; i < coldN; i++) {
            if ((cFlags[i] & F_DELETED) != 0 || cStatus[i] == MemoryRecord.Status.RETRACTED.ordinal() || tombstones.contains(cId[i])) continue;
            MemoryRecord r = coldRecord(i);
            if (r != null) live.add(r.copy());
        }
        // clear all state except nextId, slots (rebuilt), string tables
        hot.clear(); coldN = 0; coldPostings.clear(); coldChunkBlobs.clear(); pendingChunk.clear();
        pendingOrds.clear(); chunkCache.clear(); coldIdIndex.clear(); coldPatches.clear();
        workTbl.clear(); workIdx.clear(); personIdTbl.clear(); personIdIdx.clear(); personTbl.clear();
        personIdx.clear(); slotKeyTbl.clear(); slotKeyIdx.clear(); sourceRefTbl.clear(); sourceRefIdx.clear();
        tombstones.clear();
        coldSumLenP9 = 0; coldSumLenS2 = 0;
        for (MemoryRecord r : live) addHotRecordInternal(r);
        LinkedHashMap<String, Long> oldSlots = new LinkedHashMap<>(slots);
        slots.clear();
        for (Map.Entry<String, Long> e : oldSlots.entrySet()) {
            if (recordExists(e.getValue())) slots.put(e.getKey(), e.getValue());
        }
        demoteToLimit(now);
        // encodeSnapshot finalizes pending chunk
        byte[] snap = encodeSnapshot();
        store.writeSnapshot(snap);
        store.vacuum();
        dirty = false;
    }

    public synchronized void eraseAll() {
        hot.clear(); slots.clear(); tombstones.clear();
        coldN = 0; coldPostings.clear(); coldChunkBlobs.clear(); pendingChunk.clear(); pendingOrds.clear();
        chunkCache.clear(); coldIdIndex.clear(); coldPatches.clear();
        coldSumLenP9 = 0; coldSumLenS2 = 0; nextId = 1; dirty = false;
        store.writeSnapshot(encodeSnapshot());
        store.vacuum();
    }

    @Override public synchronized void close() {
        try { if (dirty) flush(); } finally { store.close(); }
    }

    // ------------------------------------------------------------------ demotion to cold

    private double retentionScore(MemoryRecord r, long now) {
        if (r.pinned) return 1e9;
        double s = r.importance / 100.0 + (r.confidence / 100.0) * 0.3;
        if (r.provenance.userAttributed()) s += 0.25;
        if (r.status == MemoryRecord.Status.ACTIVE) {
            if (r.slotKey != null && !r.slotKey.isEmpty() && slots.get(r.slotKey) != null && slots.get(r.slotKey) == r.id) s += 0.8;
            if (!r.isOpen()) s += 0.1;
        } else s -= 0.6;
        long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
        double ageDays = Math.max(0, (now - at) / (double) DAY_MS);
        s += 0.15 * Math.pow(0.5, ageDays / 30.0);
        s += Math.min(0.2, r.accessCount * 0.02);
        return s;
    }

    private void demoteToLimit(long now) { demoteToLimit(now, false); }

    private void demoteToLimit(long now, boolean force) {
        int limit = cfg.hotLimit;
        if (!force && hot.size() <= limit) return;
        int removeN = force ? hot.size() : hot.size() - limit;
        if (removeN <= 0) return;
        List<Map.Entry<Long, HotDoc>> list = new ArrayList<>(hot.entrySet());
        list.sort(Comparator.comparingDouble(e -> retentionScore(e.getValue().rec, now)));
        for (int i = 0; i < removeN && i < list.size(); i++) {
            Map.Entry<Long, HotDoc> e = list.get(i);
            hot.remove(e.getKey());
            addColdDoc(e.getValue());
        }
        dirty = true;
    }

    private void ensureColdCapacity(int cap) {
        if (cap <= cId.length) return;
        int n = Math.max(cap, cId.length * 2);
        cId = Arrays.copyOf(cId, n); cEventAt = Arrays.copyOf(cEventAt, n); cCreatedAt = Arrays.copyOf(cCreatedAt, n);
        cValidFrom = Arrays.copyOf(cValidFrom, n); cValidTo = Arrays.copyOf(cValidTo, n);
        cLayer = Arrays.copyOf(cLayer, n); cProv = Arrays.copyOf(cProv, n); cStatus = Arrays.copyOf(cStatus, n);
        cImp = Arrays.copyOf(cImp, n); cConf = Arrays.copyOf(cConf, n); cFlags = Arrays.copyOf(cFlags, n);
        cLenP9 = Arrays.copyOf(cLenP9, n); cLenS2 = Arrays.copyOf(cLenS2, n);
        cWork = Arrays.copyOf(cWork, n); cPersonId = Arrays.copyOf(cPersonId, n); cPerson = Arrays.copyOf(cPerson, n);
        cSlotKey = Arrays.copyOf(cSlotKey, n); cSourceRef = Arrays.copyOf(cSourceRef, n); cChunk = Arrays.copyOf(cChunk, n);
    }

    private void addColdDoc(HotDoc d) {
        MemoryRecord r = d.rec;
        ensureColdCapacity(coldN + 1);
        int ord = coldN++;
        cId[ord] = r.id;
        cEventAt[ord] = r.eventAt; cCreatedAt[ord] = r.createdAt; cValidFrom[ord] = r.validFrom; cValidTo[ord] = r.validTo;
        cLayer[ord] = (byte) r.layer.ordinal(); cProv[ord] = (byte) r.provenance.ordinal(); cStatus[ord] = (byte) r.status.ordinal();
        cImp[ord] = (byte) Math.max(0, Math.min(100, r.importance)); cConf[ord] = (byte) Math.max(0, Math.min(100, r.confidence));
        int flags = 0;
        if (d.hasNum) flags |= F_HAS_NUM; if (d.hasDate) flags |= F_HAS_DATE; if (r.pinned) flags |= F_PINNED;
        if (r.provenance.userAttributed()) flags |= F_USER;
        cFlags[ord] = (byte) flags;
        cLenP9[ord] = d.lenP9; cLenS2[ord] = d.lenS2;
        coldSumLenP9 += d.lenP9; coldSumLenS2 += d.lenS2;
        cWork[ord] = intern(workTbl, workIdx, r.work);
        cPersonId[ord] = intern(personIdTbl, personIdIdx, r.personId);
        cPerson[ord] = intern(personTbl, personIdx, r.person);
        cSlotKey[ord] = intern(slotKeyTbl, slotKeyIdx, r.slotKey);
        cSourceRef[ord] = intern(sourceRefTbl, sourceRefIdx, r.sourceRef);
        cChunk[ord] = -1;
        coldIdIndex.put(r.id, ord);
        for (Map.Entry<String, Integer> e : d.s2tf.entrySet()) {
            coldPostings.computeIfAbsent(e.getKey(), k -> new ColdPosting()).add(ord, e.getValue());
        }
        // index salient keys (num:/counter:/kata: etc.) for cold salience matching without polluting BM25 base tokens
        for (String k : d.salient) {
            if (!d.s2tf.containsKey(k)) coldPostings.computeIfAbsent(k, kk -> new ColdPosting()).add(ord, 1);
        }
        pendingChunk.put(r.id, r);
        pendingOrds.add(ord);
        if (pendingChunk.size() >= Math.max(8, cfg.chunkSize)) finalizePendingChunk();
    }

    private void finalizePendingChunk() {
        if (pendingChunk.isEmpty()) return;
        byte[] blob = GzipCodec.encodeChunk(new ArrayList<>(pendingChunk.values()));
        int chunkId = coldChunkBlobs.size();
        coldChunkBlobs.add(blob);
        for (int ord : pendingOrds) cChunk[ord] = chunkId;
        pendingChunk.clear(); pendingOrds.clear();
    }

    private Map<Long, MemoryRecord> loadChunk(int chunkId) {
        Map<Long, MemoryRecord> cached = chunkCache.get(chunkId);
        if (cached != null) return cached;
        byte[] blob = coldChunkBlobs.get(chunkId);
        Map<Long, MemoryRecord> m = GzipCodec.decodeChunk(blob);
        chunkCache.put(chunkId, m);
        if (chunkCache.size() > Math.max(8, cfg.chunkCacheLimit)) {
            var it = chunkCache.keySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); }
        }
        return m;
    }

    private MemoryRecord coldRecord(int ord) {
        int chunkId = cChunk[ord];
        MemoryRecord r;
        if (chunkId < 0) r = pendingChunk.get(cId[ord]);
        else r = loadChunk(chunkId).get(cId[ord]);
        if (r == null) return null;
        r = r.copy();
        r.layer = MemoryRecord.Layer.values()[cLayer[ord] & 0xff];
        r.provenance = MemoryRecord.Provenance.values()[cProv[ord] & 0xff];
        r.status = MemoryRecord.Status.values()[cStatus[ord] & 0xff];
        r.importance = cImp[ord] & 0xff; r.confidence = cConf[ord] & 0xff;
        r.eventAt = cEventAt[ord]; r.createdAt = cCreatedAt[ord]; r.validFrom = cValidFrom[ord]; r.validTo = cValidTo[ord];
        r.pinned = (cFlags[ord] & F_PINNED) != 0;
        r.work = workTbl.get(cWork[ord]); r.personId = personIdTbl.get(cPersonId[ord]);
        r.person = personTbl.get(cPerson[ord]); r.slotKey = slotKeyTbl.get(cSlotKey[ord]);
        r.sourceRef = sourceRefTbl.get(cSourceRef[ord]);
        ColdPatch p = coldPatches.get(ord);
        if (p != null) {
            if (p.status >= 0) r.status = MemoryRecord.Status.values()[p.status];
            if (p.validFrom != Long.MIN_VALUE) r.validFrom = p.validFrom;
            if (p.validTo != Long.MIN_VALUE) r.validTo = p.validTo;
            if (p.supersededBy != Long.MIN_VALUE) r.supersededBy = p.supersededBy;
            if (p.resolvedAt != Long.MIN_VALUE) r.resolvedAt = p.resolvedAt;
            if (p.outcome != null) r.outcome = p.outcome;
            if (p.resolution != null) r.resolution = p.resolution;
            if (p.pinned >= 0) r.pinned = p.pinned != 0;
            if (p.accessCount >= 0) r.accessCount = p.accessCount;
            if (p.lastAccessAt != Long.MIN_VALUE) r.lastAccessAt = p.lastAccessAt;
        }
        return r;
    }

    // ------------------------------------------------------------------ snapshot codec

    private byte[] encodeSnapshot() {
        if (!pendingChunk.isEmpty()) finalizePendingChunk();
        try {
            ByteArrayOutputStream raw = new ByteArrayOutputStream(1 << 20);
            DataOutputStream out = new DataOutputStream(raw);
            out.writeInt(SNAP_MAGIC); out.writeInt(SNAP_VERSION);
            out.writeLong(nextId); out.writeLong(lastNow);
            out.writeInt(hot.size());
            if (!hot.isEmpty()) {
                List<MemoryRecord> recs = new ArrayList<>(hot.size());
                for (HotDoc d : hot.values()) recs.add(d.rec);
                byte[] hb = GzipCodec.encodeChunk(recs);
                out.writeInt(hb.length); out.write(hb);
            }
            // string tables
            writeTable(out, workTbl); writeTable(out, personIdTbl); writeTable(out, personTbl);
            writeTable(out, slotKeyTbl); writeTable(out, sourceRefTbl);
            out.writeInt(coldN);
            for (int i = 0; i < coldN; i++) {
                out.writeLong(cId[i]); out.writeLong(cEventAt[i]); out.writeLong(cCreatedAt[i]);
                out.writeLong(cValidFrom[i]); out.writeLong(cValidTo[i]);
                out.writeByte(cLayer[i]); out.writeByte(cProv[i]); out.writeByte(cStatus[i]);
                out.writeByte(cImp[i]); out.writeByte(cConf[i]); out.writeByte(cFlags[i]);
                out.writeInt(cLenP9[i]); out.writeInt(cLenS2[i]);
                out.writeInt(cWork[i]); out.writeInt(cPersonId[i]); out.writeInt(cPerson[i]);
                out.writeInt(cSlotKey[i]); out.writeInt(cSourceRef[i]); out.writeInt(cChunk[i]);
            }
            out.writeInt(coldChunkBlobs.size());
            for (byte[] b : coldChunkBlobs) { out.writeInt(b.length); out.write(b); }
            out.writeInt(coldPatches.size());
            for (Map.Entry<Integer, ColdPatch> e : coldPatches.entrySet()) {
                ColdPatch p = e.getValue();
                out.writeInt(e.getKey()); out.writeInt(p.status); out.writeLong(p.validFrom); out.writeLong(p.validTo);
                out.writeLong(p.supersededBy); out.writeLong(p.resolvedAt);
                writeNullableStr(out, p.outcome); writeNullableStr(out, p.resolution);
                out.writeInt(p.pinned); out.writeInt(p.accessCount); out.writeLong(p.lastAccessAt);
            }
            // postings (sorted tokens for deterministic snapshots)
            List<String> keys = new ArrayList<>(coldPostings.keySet());
            Collections.sort(keys);
            out.writeInt(keys.size());
            for (String k : keys) {
                ColdPosting p = coldPostings.get(k);
                byte[] kb = k.getBytes(StandardCharsets.UTF_8);
                out.writeShort(kb.length); out.write(kb);
                out.writeInt(p.size);
                int prev = 0;
                for (int i = 0; i < p.size; i++) {
                    int d = p.docs[i];
                    writeVarIntRaw(out, d - prev);
                    writeVarIntRaw(out, p.tfs[i] & 0x7fff);
                    prev = d;
                }
            }
            out.writeInt(slots.size());
            for (Map.Entry<String, Long> e : slots.entrySet()) {
                byte[] kb = e.getKey().getBytes(StandardCharsets.UTF_8);
                out.writeShort(kb.length); out.write(kb); out.writeLong(e.getValue());
            }
            List<Long> tids = new ArrayList<>(tombstones); Collections.sort(tids);
            out.writeInt(tids.size());
            for (long id : tids) out.writeLong(id);
            out.flush();
            // outer gzip compress metadata/dictionary; inner chunk blobs are already gzip
            ByteArrayOutputStream gzOut = new ByteArrayOutputStream(Math.max(1024, raw.size() / 2));
            try (GZIPOutputStream gz = new GZIPOutputStream(gzOut, 1 << 14)) {
                gz.write(raw.toByteArray());
            }
            return gzOut.toByteArray();
        } catch (IOException e) { throw new IllegalStateException("snapshot encode failed", e); }
    }

    private static void writeNullableStr(DataOutputStream out, String s) throws IOException {
        if (s == null) { out.writeInt(-1); return; }
        byte[] b = s.getBytes(StandardCharsets.UTF_8); out.writeInt(b.length); out.write(b);
    }
    private static void writeTable(DataOutputStream out, List<String> tbl) throws IOException {
        out.writeInt(tbl.size());
        for (String s : tbl) writeNullableStr(out, s);
    }
    private static void writeVarIntRaw(DataOutputStream out, int v) throws IOException {
        while ((v & ~0x7F) != 0) { out.writeByte((v & 0x7F) | 0x80); v >>>= 7; }
        out.writeByte(v);
    }

    private void decodeSnapshot(byte[] snap) {
        try {
            byte[] rawBytes;
            try (GZIPInputStream gz = new GZIPInputStream(new ByteArrayInputStream(snap), 1 << 14)) {
                rawBytes = gz.readAllBytes();
            }
            DataInputStream in = new DataInputStream(new ByteArrayInputStream(rawBytes));
            int magic = in.readInt();
            if (magic != SNAP_MAGIC) throw new IllegalStateException("bad snapshot magic");
            int ver = in.readInt();
            if (ver != SNAP_VERSION) throw new IllegalStateException("bad snapshot version " + ver);
            nextId = in.readLong(); lastNow = in.readLong();
            int hotCount = in.readInt();
            if (hotCount > 0) {
                byte[] hb = new byte[in.readInt()]; in.readFully(hb);
                Map<Long, MemoryRecord> recs = GzipCodec.decodeChunk(hb);
                for (MemoryRecord r : recs.values()) addHotRecordInternal(r);
            }
            readTable(in, workTbl, workIdx); readTable(in, personIdTbl, personIdIdx); readTable(in, personTbl, personIdx);
            readTable(in, slotKeyTbl, slotKeyIdx); readTable(in, sourceRefTbl, sourceRefIdx);
            coldN = in.readInt();
            ensureColdCapacity(Math.max(1, coldN));
            coldSumLenP9 = 0; coldSumLenS2 = 0;
            for (int i = 0; i < coldN; i++) {
                cId[i] = in.readLong(); cEventAt[i] = in.readLong(); cCreatedAt[i] = in.readLong();
                cValidFrom[i] = in.readLong(); cValidTo[i] = in.readLong();
                cLayer[i] = in.readByte(); cProv[i] = in.readByte(); cStatus[i] = in.readByte();
                cImp[i] = in.readByte(); cConf[i] = in.readByte(); cFlags[i] = in.readByte();
                cLenP9[i] = in.readInt(); cLenS2[i] = in.readInt();
                cWork[i] = in.readInt(); cPersonId[i] = in.readInt(); cPerson[i] = in.readInt();
                cSlotKey[i] = in.readInt(); cSourceRef[i] = in.readInt(); cChunk[i] = in.readInt();
                coldSumLenP9 += cLenP9[i]; coldSumLenS2 += cLenS2[i];
                coldIdIndex.put(cId[i], i);
            }
            int chunkCount = in.readInt();
            for (int i = 0; i < chunkCount; i++) { byte[] b = new byte[in.readInt()]; in.readFully(b); coldChunkBlobs.add(b); }
            int patchCount = in.readInt();
            for (int i = 0; i < patchCount; i++) {
                ColdPatch p = new ColdPatch();
                int ord = in.readInt(); p.status = in.readInt(); p.validFrom = in.readLong(); p.validTo = in.readLong();
                p.supersededBy = in.readLong(); p.resolvedAt = in.readLong();
                p.outcome = readNullableStr(in); p.resolution = readNullableStr(in);
                p.pinned = in.readInt(); p.accessCount = in.readInt(); p.lastAccessAt = in.readLong();
                coldPatches.put(ord, p);
            }
            int tokenCount = in.readInt();
            for (int i = 0; i < tokenCount; i++) {
                byte[] kb = new byte[in.readUnsignedShort()]; in.readFully(kb);
                String key = new String(kb, StandardCharsets.UTF_8);
                int df = in.readInt();
                ColdPosting p = new ColdPosting();
                if (df > p.docs.length) { p.docs = new int[df]; p.tfs = new short[df]; }
                int prev = 0;
                for (int j = 0; j < df; j++) {
                    prev += readVarIntRaw(in);
                    int tf = readVarIntRaw(in);
                    p.docs[j] = prev; p.tfs[j] = (short) tf; p.size++;
                }
                coldPostings.put(key, p);
            }
            int slotCount = in.readInt();
            for (int i = 0; i < slotCount; i++) {
                byte[] kb = new byte[in.readUnsignedShort()]; in.readFully(kb);
                slots.put(new String(kb, StandardCharsets.UTF_8), in.readLong());
            }
            int tombCount = in.readInt();
            for (int i = 0; i < tombCount; i++) tombstones.add(in.readLong());
            // cold buffers
            coldRawS2 = new float[Math.max(256, coldN + 1)]; coldRawP9 = new float[Math.max(256, coldN + 1)];
            touchedS2 = new int[Math.max(256, coldN + 1)]; touchedP9 = new int[Math.max(256, coldN + 1)];
            touchedS2N = 0; touchedP9N = 0;
        } catch (IOException e) { throw new IllegalStateException("snapshot decode failed", e); }
    }

    private static void readTable(DataInputStream in, List<String> tbl, Map<String, Integer> idx) throws IOException {
        int n = in.readInt();
        for (int i = 0; i < n; i++) { String s = readNullableStr(in); tbl.add(s); idx.put(s, i); }
    }
    private static String readNullableStr(DataInputStream in) throws IOException {
        int len = in.readInt();
        if (len < 0) return null;
        byte[] b = new byte[len]; in.readFully(b); return new String(b, StandardCharsets.UTF_8);
    }
    private static int readVarIntRaw(DataInputStream in) throws IOException {
        int out = 0, shift = 0;
        while (true) { int b = in.readUnsignedByte(); out |= (b & 0x7F) << shift; if ((b & 0x80) == 0) return out; shift += 7; }
    }

    // ------------------------------------------------------------------ query plan

    public static final class QueryPlan3 {
        public String query = "", normalizedQuery = "", intent = "FACT";
        public long now;
        public int limit = 10;
        public boolean history = false, hasCjk = false, multiAspect = false;
        public String explicitWork = "", personFilter = "";
        public Map<String, Integer> qP9 = new LinkedHashMap<>(), qS2 = new LinkedHashMap<>();
        public Set<String> focus = new LinkedHashSet<>();
        public Set<String> properWords = new LinkedHashSet<>();
        public List<String> properPhrases = new ArrayList<>();
        public Map<String, Double> qSalient = new LinkedHashMap<>();
        public List<MemoryRecord.Layer> layers = new ArrayList<>();
        public boolean routeP9 = true, routeS2 = false;
        public double wP9 = 0.0, wS2 = 1.0;
        public int effectiveTermsP9 = 1, effectiveTermsS2 = 1;
        public String routing = "s2";
    }

    private QueryPlan3 buildPlan(RecallQuery q) {
        QueryPlan3 p = new QueryPlan3();
        p.query = q.text == null ? "" : q.text.strip();
        p.now = q.now > 0 ? q.now : System.currentTimeMillis();
        p.limit = q.limit > 0 ? q.limit : cfg.defaultRecallLimit;
        p.history = q.historyMode == RecallQuery.HistoryMode.INCLUDE_HISTORY;
        if (!q.layers.isEmpty()) p.layers.addAll(q.layers); else p.layers.addAll(Arrays.asList(MemoryRecord.Layer.values()));
        p.explicitWork = q.work == null ? "" : q.work;
        p.personFilter = q.personId == null ? "" : q.personId;
        p.normalizedQuery = Tokens.normalize(p.query);
        for (int i = 0; i < p.query.length(); ) {
            int cp = p.query.codePointAt(i); i += Character.charCount(cp);
            Character.UnicodeScript s = Character.UnicodeScript.of(cp);
            if (s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA || s == Character.UnicodeScript.KATAKANA) { p.hasCjk = true; break; }
        }
        p.qP9 = Stage3Text.counts(Stage3Text.p9Tokens(p.query));
        p.qS2 = Stage3Text.counts(Stage3Text.s2Tokens(p.query, txtCfg));
        p.focus = Stage3Text.focusTokens(p.query, txtCfg);
        for (String w : Stage3Text.properWords(p.query)) p.properWords.add(w);
        p.properPhrases = Stage3Text.properPhrases(p.query);
        p.qSalient = Tokens.salient(p.query, null);
        p.intent = Stage3Text.intent(p.query);
        p.effectiveTermsP9 = effectiveTerms(p.qP9, true);
        p.effectiveTermsS2 = effectiveTerms(p.qS2, false);
        p.multiAspect = p.query.matches("(?is).*(\\bboth\\b|\\band\\b.*\\band\\b|\\btotal\\b|\\bcompared?\\b|\\bdifference\\b|\\beach\\b).*");
        resolveRouting(p);
        return p;
    }

    private int effectiveTerms(Map<String, Integer> q, boolean p9) {
        int n = 0;
        for (String t : q.keySet()) {
            if (p9 && Tokens.isStopword(t)) continue;
            if (!p9 && Tokens.isStopword(t)) continue;
            n++;
        }
        return Math.max(1, n / 2);
    }

    private void resolveRouting(QueryPlan3 p) {
        String mode = cfg.routingMode == null ? "s2" : cfg.routingMode;
        p.routing = mode;
        switch (mode) {
            case "p9" -> { p.routeP9 = true; p.routeS2 = false; p.wP9 = 1.0; p.wS2 = 0.0; }
            case "s2" -> { p.routeP9 = false; p.routeS2 = true; p.wP9 = 0.0; p.wS2 = 1.0; }
            case "hybrid" -> { p.routeP9 = true; p.routeS2 = true; p.wP9 = cfg.hybridP9Weight; p.wS2 = cfg.hybridS2Weight; }
            case "dynamic" -> {
                // Query-feature router: CJK / long / multi-aspect queries use expanded multilingual route;
                // short proper/number-heavy keyword queries blend the conservative base BM25 channel.
                boolean keyword = p.qP9.size() <= 5 && !p.properWords.isEmpty() && !p.hasCjk;
                if (p.hasCjk || p.multiAspect || p.qS2.size() >= 6) { p.routeP9 = false; p.routeS2 = true; p.wS2 = 1.0; }
                else if (keyword) { p.routeP9 = true; p.routeS2 = true; p.wP9 = 0.5; p.wS2 = 0.5; }
                else { p.routeP9 = false; p.routeS2 = true; p.wS2 = 1.0; }
            }
            case "char" -> { p.routeP9 = true; p.routeS2 = true; p.wP9 = 0.3; p.wS2 = 0.7; } // char route approximated by expanded lexical channel
            default -> { p.routeP9 = false; p.routeS2 = true; p.wP9 = 0.0; p.wS2 = 1.0; }
        }
    }

    // ------------------------------------------------------------------ recall

    static final class Cand {
        HotDoc prof; int coldOrd = -1; int hotIdx = -1;
        double score = 0, rawP9 = 0, rawS2 = 0, lex = 0, sal = 0, sessBoost = 0;
        MemoryRecord rec;
        long id, eventAt;
    }

    public synchronized RecallResult recall(String query, long now) {
        return recall(RecallQuery.of(query, now).limit(cfg.defaultRecallLimit));
    }

    public synchronized RecallResult recall(RecallQuery q) {
        long start = System.nanoTime();
        RecallResult result = new RecallResult();
        QueryPlan3 p = buildPlan(q);
        result.query = p.query;
        result.intent = p.intent;
        if (p.query.isBlank()) {
            result.abstained = cfg.enableAbstention;
            result.abstainReason = "empty_query";
            result.latencyNanos = System.nanoTime() - start;
            return result;
        }
        int totalN = hot.size() + coldN;
        if (totalN == 0) {
            result.abstained = cfg.enableAbstention;
            result.abstainReason = "no_matching_memory";
            result.latencyNanos = System.nanoTime() - start;
            return result;
        }
        // hot doc list and lengths
        int hotN = hot.size();
        List<HotDoc> hotDocs = new ArrayList<>(hot.values());
        long sumHotP9 = 0, sumHotS2 = 0;
        for (HotDoc d : hotDocs) { sumHotP9 += d.lenP9; sumHotS2 += d.lenS2; }
        double avgP9 = Math.max(1e-9, (sumHotP9 + coldSumLenP9) / (double) totalN);
        double avgS2 = Math.max(1e-9, (sumHotS2 + coldSumLenS2) / (double) totalN);

        // hot df + cold df for query tokens
        Map<String, Integer> totalDfP9 = new HashMap<>(), totalDfS2 = new HashMap<>();
        if (p.routeP9) for (String t : p.qP9.keySet()) totalDfP9.put(t, 0);
        if (p.routeS2) for (String t : p.qS2.keySet()) totalDfS2.put(t, 0);
        for (HotDoc d : hotDocs) {
            if (p.routeP9) for (String t : totalDfP9.keySet()) if (d.p9tf.containsKey(t)) totalDfP9.merge(t, 1, Integer::sum);
            if (p.routeS2) for (String t : totalDfS2.keySet()) if (d.s2tf.containsKey(t)) totalDfS2.merge(t, 1, Integer::sum);
        }
        if (p.routeP9) for (String t : new ArrayList<>(totalDfP9.keySet())) { ColdPosting cp = coldPostings.get(t); if (cp != null) totalDfP9.merge(t, cp.size, Integer::sum); }
        if (p.routeS2) for (String t : new ArrayList<>(totalDfS2.keySet())) { ColdPosting cp = coldPostings.get(t); if (cp != null) totalDfS2.merge(t, cp.size, Integer::sum); }

        // idf maps
        Map<String, Double> idfP9 = new HashMap<>(), idfS2 = new HashMap<>();
        if (p.routeP9) for (String t : p.qP9.keySet()) {
            int df = totalDfP9.getOrDefault(t, 0);
            idfP9.put(t, Math.log(1.0 + (totalN - df + 0.5) / (df + 0.5)) * Stage3Text.channelWeight(t));
        }
        if (p.routeS2) for (String t : p.qS2.keySet()) {
            int df = totalDfS2.getOrDefault(t, 0);
            idfS2.put(t, Math.log(1.0 + (totalN - df + 0.5) / (df + 0.5)) * Stage3Text.channelWeight(t));
        }

        // ---- hot raw scores
        double[] hotRawP9 = p.routeP9 ? new double[hotN] : null;
        double[] hotRawS2 = p.routeS2 ? new double[hotN] : null;
        double maxP9 = 0, maxS2 = 0;
        for (int i = 0; i < hotN; i++) {
            HotDoc d = hotDocs.get(i);
            if (!hotAllowed(d, p)) continue;
            if (p.routeP9) {
                double raw = 0;
                for (Map.Entry<String, Integer> qe : p.qP9.entrySet()) {
                    Integer tf = d.p9tf.get(qe.getKey());
                    if (tf == null) continue;
                    double id = idfP9.getOrDefault(qe.getKey(), 0.0);
                    double qw = 1.0 + Math.log(qe.getValue());
                    raw += id * qw * (tf * (cfg.bm25K1 + 1)) / (tf + cfg.bm25K1 * (1 - cfg.bm25B + cfg.bm25B * d.lenP9 / avgP9));
                }
                hotRawP9[i] = raw;
                if (raw > maxP9) maxP9 = raw;
            }
            if (p.routeS2) {
                double raw = 0;
                for (Map.Entry<String, Integer> qe : p.qS2.entrySet()) {
                    Integer tf = d.s2tf.get(qe.getKey());
                    if (tf == null) continue;
                    double id = idfS2.getOrDefault(qe.getKey(), 0.0);
                    double qw = 1.0 + Math.log(qe.getValue());
                    raw += id * qw * (tf * (cfg.bm25K1 + 1)) / (tf + cfg.bm25K1 * (1 - cfg.bm25B + cfg.bm25B * d.lenS2 / avgS2));
                }
                hotRawS2[i] = raw;
                if (raw > maxS2) maxS2 = raw;
            }
        }

        // ---- cold raw scores via postings
        resetColdScores();
        if (coldN > 0) {
            int coldMaxDf = Math.max(cfg.coldMaxDfFloor, (int) (coldN * cfg.coldMaxDfRatio));
            if (p.routeP9) scoreColdRoute(p.qP9, idfP9, totalDfP9, coldMaxDf, p, avgP9, true);
            if (p.routeS2) scoreColdRoute(p.qS2, idfS2, totalDfS2, coldMaxDf, p, avgS2, false);
            for (int ti = 0; ti < touchedP9N; ti++) { int ord = touchedP9[ti]; if (coldRawP9[ord] > maxP9) maxP9 = coldRawP9[ord]; }
            for (int ti = 0; ti < touchedS2N; ti++) { int ord = touchedS2[ti]; if (coldRawS2[ord] > maxS2) maxS2 = coldRawS2[ord]; }
        }

        // ---- final hot candidates
        List<Cand> cands = new ArrayList<>(hotN + cfg.coldCandidateLimit);
        // session max raw for hot docs
        Map<String, Double> sessMaxP9 = new HashMap<>(), sessMaxS2 = new HashMap<>();
        if (cfg.enableSessionAggregation) {
            for (int i = 0; i < hotN; i++) {
                HotDoc d = hotDocs.get(i);
                if (d.sessionKey.isEmpty()) continue;
                if (p.routeP9 && hotRawP9[i] > 0) sessMaxP9.merge(d.sessionKey, hotRawP9[i], Math::max);
                if (p.routeS2 && hotRawS2[i] > 0) sessMaxS2.merge(d.sessionKey, hotRawS2[i], Math::max);
            }
        }
        for (int i = 0; i < hotN; i++) {
            HotDoc d = hotDocs.get(i);
            if (!hotAllowed(d, p)) continue;
            Cand c = new Cand(); c.prof = d; c.hotIdx = i; c.rec = d.rec; c.id = d.rec.id; c.eventAt = d.rec.eventAt;
            c.rawP9 = p.routeP9 ? hotRawP9[i] : 0; c.rawS2 = p.routeS2 ? hotRawS2[i] : 0;
            c.lex = combineLex(c.rawP9, c.rawS2, maxP9, maxS2, p);
            c.sal = salienceScore(p, d.salient);
            if (c.lex <= 0 && c.sal <= 0) continue;
            c.sessBoost = sessionBoostFor(p, d.sessionKey, c.rawP9, c.rawS2, maxP9, maxS2, sessMaxP9, sessMaxS2, coldN > 0);
            c.score = finalScore(c.lex, c.sal, c.sessBoost, d.rec, d.rec.provenance.userAttributed(), p, d.sessionKey);
            cands.add(c);
        }

        // ---- cold candidates: select top raw candidates then final-score
        if (coldN > 0) {
            List<Integer> touched = new ArrayList<>();
            boolean[] mark = new boolean[coldN];
            for (int ti = 0; ti < touchedS2N; ti++) if (!mark[touchedS2[ti]]) { mark[touchedS2[ti]] = true; touched.add(touchedS2[ti]); }
            for (int ti = 0; ti < touchedP9N; ti++) if (!mark[touchedP9[ti]]) { mark[touchedP9[ti]] = true; touched.add(touchedP9[ti]); }
            List<int[]> order = new ArrayList<>(); // {ord, rawKeyBits} avoid boxed double via final comparator on arrays later
            List<ColdHit> chits = new ArrayList<>();
            for (int ord : touched) {
                if (!coldAllowed(ord, p)) continue;
                double rp = p.routeP9 ? coldRawP9[ord] : 0, rs = p.routeS2 ? coldRawS2[ord] : 0;
                double pret = (p.routeP9 && maxP9 > 0 ? rp / maxP9 : 0) * (p.wP9 > 0 ? p.wP9 : (p.routeS2 ? 0 : 1))
                        + (p.routeS2 && maxS2 > 0 ? rs / maxS2 : 0) * (p.wS2 > 0 ? p.wS2 : (p.routeP9 ? 0 : 1));
                if (pret <= 0) continue;
                ColdHit h = new ColdHit(); h.ord = ord; h.key = pret; h.rawP9 = rp; h.rawS2 = rs;
                chits.add(h);
            }
            chits.sort((a, b) -> {
                int cmp = Double.compare(b.key, a.key); if (cmp != 0) return cmp;
                return Long.compare(cEventAt[b.ord], cEventAt[a.ord]);
            });
            int take = Math.min(chits.size(), Math.max(cfg.coldCandidateLimit, cfg.verificationPool + p.limit));
            // cold session max over candidates
            Map<String, Double> coldSessP9 = new HashMap<>(), coldSessS2 = new HashMap<>();
            if (cfg.enableSessionAggregation) {
                for (int j = 0; j < take; j++) {
                    int ord = chits.get(j).ord;
                    String sr = sessionKeyOfSourceRef(sourceRefTbl.get(cSourceRef[ord]));
                    if (sr.isEmpty()) continue;
                    if (p.routeP9 && chits.get(j).rawP9 > 0) coldSessP9.merge(sr, chits.get(j).rawP9, Math::max);
                    if (p.routeS2 && chits.get(j).rawS2 > 0) coldSessS2.merge(sr, chits.get(j).rawS2, Math::max);
                }
                for (Map.Entry<String, Double> e : sessMaxP9.entrySet()) coldSessP9.merge(e.getKey(), e.getValue(), Math::max);
                for (Map.Entry<String, Double> e : sessMaxS2.entrySet()) coldSessS2.merge(e.getKey(), e.getValue(), Math::max);
            }
            for (int j = 0; j < take; j++) {
                ColdHit h = chits.get(j);
                int ord = h.ord;
                Cand c = new Cand(); c.coldOrd = ord; c.id = cId[ord]; c.eventAt = cEventAt[ord];
                c.rawP9 = h.rawP9; c.rawS2 = h.rawS2;
                c.lex = combineLex(c.rawP9, c.rawS2, maxP9, maxS2, p);
                c.sal = coldSalience(p, ord);
                if (c.lex <= 0 && c.sal <= 0) continue;
                String sk = sessionKeyOfSourceRef(sourceRefTbl.get(cSourceRef[ord]));
                c.sessBoost = cfg.enableSessionAggregation
                        ? cfg.sessionBoost * Math.min(1.0, combinedSessMax(p, sk, maxP9, maxS2, coldSessP9, coldSessS2))
                        : 0;
                c.score = finalScoreCold(c.lex, c.sal, c.sessBoost, ord, p);
                cands.add(c);
            }
        }
        cands.sort((a, b) -> {
            int c = Double.compare(b.score, a.score); if (c != 0) return c;
            c = Long.compare(b.eventAt, a.eventAt); if (c != 0) return c;
            return Long.compare(a.id, b.id);
        });

        // materialize top profiles for verification
        int poolSize = Math.min(cands.size(), Math.max(cfg.verificationPool, p.limit + 6));
        List<Cand> pool = new ArrayList<>(poolSize);
        for (int i = 0; i < poolSize; i++) {
            Cand c = cands.get(i);
            if (c.prof == null) {
                MemoryRecord rec = coldRecord(c.coldOrd);
                if (rec == null) continue;
                c.rec = rec;
                c.prof = profileRecord(rec, txtCfg, cfg);
            }
            pool.add(c);
        }
        result.poolSize = totalN;
        result.coldCandidates = pool.size();
        result.bestScore = cands.isEmpty() ? 0 : cands.get(0).score;

        // ---- evidence verification / abstention (separate from retrieval)
        if (pool.isEmpty()) {
            result.abstained = cfg.enableAbstention;
            result.abstainReason = cfg.enableAbstention ? "no_matching_memory" : "no_candidates";
            result.latencyNanos = System.nanoTime() - start;
            return result;
        }
        Stage3Verifier.Result vr = null;
        lastVerificationFeatures = new LinkedHashMap<>();
        if (cfg.enableVerification && cfg.enableAbstention) {
            vr = Stage3Verifier.verify(p, pool, cfg, totalN, (token, isP9) -> dfOf(token, p, totalDfP9, totalDfS2));
            lastVerificationFeatures.putAll(vr.features);
            result.groundingReason = vr.reason;
            result.groundingCoverage = vr.focusCovTop10;
            result.groundingBestSingle = vr.focusCovTop1;
            result.groundingUnion = vr.focusCovTop10;
            result.groundingSupportCount = vr.focusMatchedTop10;
            if (vr.abstain) {
                result.abstained = true;
                result.abstainReason = "verify:" + vr.reason;
                result.latencyNanos = System.nanoTime() - start;
                return result;
            }
        } else if (cfg.enableAbstention && cfg.minAnswerScore > 0 && pool.get(0).score < cfg.minAnswerScore) {
            result.abstained = true; result.abstainReason = "low_relevance";
            result.latencyNanos = System.nanoTime() - start;
            return result;
        }

        // select hits (optional per-session cap)
        Map<String, Integer> perSession = new HashMap<>();
        int outLimit = p.limit;
        for (Cand c : pool) {
            if (result.hits.size() >= outLimit) break;
            String sk = c.prof.sessionKey;
            if (cfg.maxPerSessionSingle > 0 && !sk.isEmpty() && perSession.getOrDefault(sk, 0) >= cfg.maxPerSessionSingle) continue;
            if (!sk.isEmpty()) perSession.merge(sk, 1, Integer::sum);
            RecallHit h = new RecallHit(c.rec, c.score);
            h.lexical = c.lex; h.salient = c.sal; h.hybrid = c.lex;
            h.coverage = vr == null ? 0 : vr.focusCovTop1;
            h.reason = c.coldOrd >= 0 ? "cold" : "hot";
            h.rehydrated = c.coldOrd >= 0;
            h.features.put("raw_p9", c.rawP9); h.features.put("raw_s2", c.rawS2); h.features.put("sal", c.sal);
            h.features.put("session_boost", c.sessBoost);
            result.hits.add(h);
        }
        result.bestScore = result.hits.isEmpty() ? 0 : result.hits.get(0).score;
        result.latencyNanos = System.nanoTime() - start;
        return result;
    }

    private static final class ColdHit { int ord; double key, rawP9, rawS2; }

    interface DfLookup { int df(String token, boolean p9); }

    private int dfOf(String token, QueryPlan3 p, Map<String, Integer> dfP9, Map<String, Integer> dfS2) {
        if (token == null) return 0;
        Integer a = dfS2 == null ? null : dfS2.get(token);
        if (a != null) return a;
        Integer b = dfP9 == null ? null : dfP9.get(token);
        if (b != null) return b;
        // not precomputed (focus terms may not be query route tokens): compute from hot + cold
        int df = 0;
        for (HotDoc d : hot.values()) if (d.s2tf.containsKey(token) || d.p9tf.containsKey(token)) df++;
        ColdPosting cp = coldPostings.get(token);
        if (cp != null) df += cp.size;
        return df;
    }

    private void resetColdScores() {
        for (int i = 0; i < touchedS2N; i++) coldRawS2[touchedS2[i]] = 0;
        for (int i = 0; i < touchedP9N; i++) coldRawP9[touchedP9[i]] = 0;
        touchedS2N = 0; touchedP9N = 0;
    }

    private void ensureColdBuffers() {
        if (coldRawS2.length < coldN) {
            int n = Math.max(coldN + 16, coldRawS2.length * 2);
            coldRawS2 = new float[n]; coldRawP9 = new float[n];
            touchedS2 = new int[n]; touchedP9 = new int[n];
        }
    }

    private void scoreColdRoute(Map<String, Integer> qTokens, Map<String, Double> idf, Map<String, Integer> totalDf,
                                int coldMaxDf, QueryPlan3 p, double avgdl, boolean p9) {
        ensureColdBuffers();
        float[] raw = p9 ? coldRawP9 : coldRawS2;
        int[] touched = p9 ? touchedP9 : touchedS2;
        int touchedN = 0;
        String[] tokArr = qTokens.keySet().toArray(new String[0]);
        for (String tok : tokArr) {
            if (Tokens.isStopword(tok)) continue;
            ColdPosting cp = coldPostings.get(tok);
            if (cp == null || cp.size == 0 || cp.size > coldMaxDf) continue;
            double id = idf.getOrDefault(tok, 0.0);
            int qtf = qTokens.get(tok);
            double qw = 1.0 + Math.log(qtf);
            for (int j = 0; j < cp.size; j++) {
                int ord = cp.docs[j];
                if (!coldAllowed(ord, p)) continue;
                int tf = cp.tfs[j] & 0x7fff;
                int len = p9 ? cLenP9[ord] : cLenS2[ord];
                double contrib = id * qw * (tf * (cfg.bm25K1 + 1))
                        / (tf + cfg.bm25K1 * (1 - cfg.bm25B + cfg.bm25B * Math.max(1, len) / avgdl));
                if (raw[ord] == 0) touched[touchedN++] = ord;
                raw[ord] += (float) contrib;
            }
        }
        if (p9) touchedP9N = touchedN; else touchedS2N = touchedN;
    }

    private boolean coldAllowed(int ord, QueryPlan3 p) {
        if ((cFlags[ord] & F_DELETED) != 0) return false;
        int status = cStatus[ord] & 0xff;
        if (status == MemoryRecord.Status.RETRACTED.ordinal()) return false;
        if (!p.history && status == MemoryRecord.Status.SUPERSEDED.ordinal()) return false;
        if (cfg.enableStateConstraints && !p.history) {
            long vt = cValidTo[ord];
            if (vt > 0 && vt <= p.now) return false;
        }
        int layer = cLayer[ord] & 0xff;
        if (!p.layers.isEmpty() && !p.layers.contains(MemoryRecord.Layer.values()[layer])) return false;
        if (!p.explicitWork.isEmpty()) {
            String w = workTbl.get(cWork[ord]);
            if (!w.isEmpty() && !w.equals(p.explicitWork)) return false;
        }
        if (!p.personFilter.isEmpty()) {
            String pid = personIdTbl.get(cPersonId[ord]);
            if (!pid.isEmpty() && !pid.equals(p.personFilter)) return false;
        }
        return true;
    }

    private boolean hotAllowed(HotDoc d, QueryPlan3 p) {
        MemoryRecord r = d.rec;
        if (tombstones.contains(r.id)) return false;
        if (r.status == MemoryRecord.Status.RETRACTED) return false;
        if (!p.history && r.status == MemoryRecord.Status.SUPERSEDED) return false;
        if (cfg.enableStateConstraints && !p.history && r.validTo > 0 && r.validTo <= p.now) return false;
        if (!p.layers.isEmpty() && !p.layers.contains(r.layer)) return false;
        if (cfg.enablePersonScope) {
            if (!p.explicitWork.isEmpty() && !r.work.isEmpty() && !r.work.equals(p.explicitWork)) return false;
            if (!p.personFilter.isEmpty() && !r.personId.isEmpty() && !r.personId.equals(p.personFilter)) return false;
        }
        return true;
    }

    private double combineLex(double rawP9, double rawS2, double maxP9, double maxS2, QueryPlan3 p) {
        if (p.wP9 <= 0 && p.wS2 > 0) return routeLexNorm(rawS2, maxS2, p.effectiveTermsS2);
        if (p.wS2 <= 0 && p.wP9 > 0) return routeLexNorm(rawP9, maxP9, p.effectiveTermsP9);
        double n9 = routeLexNorm(rawP9, maxP9, p.effectiveTermsP9);
        double n2 = routeLexNorm(rawS2, maxS2, p.effectiveTermsS2);
        double wsum = Math.max(1e-9, p.wP9 + p.wS2);
        return (p.wP9 * n9 + p.wS2 * n2) / wsum;
    }

    private double routeLexNorm(double raw, double maxRaw, int effTerms) {
        if (raw <= 0) return 0;
        double sig = Stage3Text.sigmoid(raw, Math.max(1, effTerms));
        double rel = maxRaw > 0 ? raw / maxRaw : 0;
        return cfg.bm25NormWeight * sig + (1 - cfg.bm25NormWeight) * rel;
    }

    private double salienceScore(QueryPlan3 p, Set<String> docSalient) {
        if (!cfg.enableSalient || p.qSalient.isEmpty()) return 0;
        double salRaw = 0;
        for (Map.Entry<String, Double> e : p.qSalient.entrySet()) {
            if (docSalient.contains(e.getKey())) salRaw += e.getValue();
        }
        return Math.min(1.0, salRaw / 4.0);
    }

    private double coldSalience(QueryPlan3 p, int ord) {
        if (!cfg.enableSalient || p.qSalient.isEmpty()) return 0;
        double salRaw = 0;
        for (Map.Entry<String, Double> e : p.qSalient.entrySet()) {
            ColdPosting cp = coldPostings.get(e.getKey());
            if (cp == null) continue;
            int lo = 0, hi = cp.size - 1;
            while (lo <= hi) {
                int mid = (lo + hi) >>> 1;
                if (cp.docs[mid] == ord) { salRaw += e.getValue(); break; }
                if (cp.docs[mid] < ord) lo = mid + 1; else hi = mid - 1;
            }
        }
        return Math.min(1.0, salRaw / 4.0);
    }

    private double sessionBoostFor(QueryPlan3 p, String sessionKey, double rawP9, double rawS2, double maxP9, double maxS2,
                                   Map<String, Double> sessP9, Map<String, Double> sessS2, boolean hasCold) {
        if (!cfg.enableSessionAggregation || sessionKey == null || sessionKey.isEmpty()) return 0;
        return cfg.sessionBoost * Math.min(1.0, combinedSessMax(p, sessionKey, maxP9, maxS2, sessP9, sessS2));
    }

    private double combinedSessMax(QueryPlan3 p, String sk, double maxP9, double maxS2,
                                   Map<String, Double> sessP9, Map<String, Double> sessS2) {
        if (sk == null || sk.isEmpty()) return 0;
        if (p.wP9 <= 0) return maxS2 > 0 ? sessS2.getOrDefault(sk, 0.0) / maxS2 : 0;
        if (p.wS2 <= 0) return maxP9 > 0 ? sessP9.getOrDefault(sk, 0.0) / maxP9 : 0;
        double a = maxP9 > 0 ? sessP9.getOrDefault(sk, 0.0) / maxP9 : 0;
        double b = maxS2 > 0 ? sessS2.getOrDefault(sk, 0.0) / maxS2 : 0;
        return (p.wP9 * a + p.wS2 * b) / Math.max(1e-9, p.wP9 + p.wS2);
    }

    private double finalScore(double lex, double sal, double sessBoost, MemoryRecord r, boolean user, QueryPlan3 p, String sessionKey) {
        double score = lex + cfg.salienceWeight * sal
                + cfg.importanceWeight * (r.importance / 100.0) + cfg.confidenceWeight * (r.confidence / 100.0);
        if (user) score += cfg.userBoost;
        if (cfg.recencyWeight > 0) {
            long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
            double ageDays = Math.max(1e-9, (p.now - at) / (double) DAY_MS);
            score += cfg.recencyWeight * Math.pow(0.5, ageDays / Math.max(1.0, cfg.recencyHalfLifeDays));
        }
        score += sessBoost;
        return score;
    }

    private double finalScoreCold(double lex, double sal, double sessBoost, int ord, QueryPlan3 p) {
        double score = lex + cfg.salienceWeight * sal
                + cfg.importanceWeight * ((cImp[ord] & 0xff) / 100.0) + cfg.confidenceWeight * ((cConf[ord] & 0xff) / 100.0);
        if ((cFlags[ord] & F_USER) != 0) score += cfg.userBoost;
        if (cfg.recencyWeight > 0) {
            long at = cEventAt[ord] > 0 ? cEventAt[ord] : cCreatedAt[ord];
            double ageDays = Math.max(1e-9, (p.now - at) / (double) DAY_MS);
            score += cfg.recencyWeight * Math.pow(0.5, ageDays / Math.max(1.0, cfg.recencyHalfLifeDays));
        }
        score += sessBoost;
        return score;
    }

    // ------------------------------------------------------------------ stats

    public synchronized Map<String, Object> stats() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("hot", hot.size()); m.put("cold", coldN); m.put("cold_chunks", coldChunkBlobs.size());
        m.put("cold_posting_tokens", coldPostings.size());
        long pairs = 0; for (ColdPosting p : coldPostings.values()) pairs += p.size;
        m.put("cold_posting_pairs", pairs);
        m.put("store_bytes", store.sizeBytes());
        m.put("tombstones", tombstones.size());
        Runtime rt = Runtime.getRuntime();
        m.put("heap_used_bytes", rt.totalMemory() - rt.freeMemory());
        m.put("heap_max_bytes", rt.maxMemory());
        return m;
    }
}
