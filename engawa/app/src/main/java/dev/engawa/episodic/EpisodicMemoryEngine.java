package dev.engawa.episodic;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * Standalone episodic / relationship memory engine.
 *
 * <p>Layers: short-term and working memory are session-local (never persisted); episodic, semantic, person,
 * shared-experience, unresolved, prediction and emotional memories are durable rows. Durable rows live either in the
 * in-memory hot tier (with an incremental BM25 + salient-token index) or in the SQLite cold tier (gzip chunks +
 * word/salient postings). Cold candidates are selectively rehydrated and re-ranked together with hot rows, extending
 * Phase 9 MemoryArchive's top-8 rehydration to 10^5 rows.</p>
 *
 * <p>All methods are synchronized; the engine is thread-safe but not intended for concurrent long-running queries on
 * the UI thread (see ANDROID_INTEGRATION_SPEC.md for the single-writer executor design).</p>
 */
public final class EpisodicMemoryEngine implements AutoCloseable {
    public static final long DAY_MS = 86_400_000L;
    public static final int SHORT_TERM_LIMIT = 24;
    public static final int WORKING_LIMIT = 16;

    public record Turn(String speaker, String text, String work, String personId, long at) {}
    public static final class WorkingItem {
        public String kind = ""; public String text = ""; public long refId; public long at;
    }

    // ------------------------------------------------------------------ state

    private final MemoryStore store;
    private final EngineConfig cfg;
    private final Stage2Text.Config textCfg;
    private final LightweightReranker reranker;
    private final DenseEmbeddingProvider embeddingProvider;
    private int txDepth;
    private boolean batch;

    private final LinkedHashMap<Long, MemoryRecord> hot = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DocProfile> profiles = new LinkedHashMap<>();
    private final Map<String, Map<Long, Integer>> lexPostings = new HashMap<>();
    private final Map<String, Set<Long>> salPostings = new HashMap<>();
    private final Map<String, Set<Long>> hotHashes = new HashMap<>();
    private final Map<String, Set<Long>> hotMergeKeys = new HashMap<>();
    private long totalLexLength;

    private static final class ChunkEntry {
        final Map<Long, MemoryRecord> records;
        final Map<Long, DocProfile> profiles = new HashMap<>();
        ChunkEntry(Map<Long, MemoryRecord> records) { this.records = records; }
    }
    private final LinkedHashMap<Integer, ChunkEntry> chunkCache = new LinkedHashMap<>(32, .75f, true);
    private final Map<Integer, float[]> chunkVectors = new HashMap<>();
    private final Map<Integer, String> chunkScopeWork = new HashMap<>();
    private final Map<Integer, String> chunkScopePerson = new HashMap<>();
    private static final String MIXED_SCOPE = "\u0000mixed";
    private final Set<String> knownWorks = new HashSet<>();
    private final Set<String> knownPersons = new HashSet<>();
    private final Map<String, Set<String>> personIdsByName = new HashMap<>();
    private final Set<Long> tombstones = new HashSet<>();
    private final LinkedHashMap<String, Long> slots = new LinkedHashMap<>();
    private long nextId = 1;
    private int nextChunkId = 1;

    private final ArrayDeque<Turn> shortTerm = new ArrayDeque<>();
    private final ArrayDeque<WorkingItem> working = new ArrayDeque<>();

    private String sessionKey = "default";
    private int spontaneousInSession;
    private int topicInSession;
    private long lastSpontaneousAt = Long.MIN_VALUE;

    private long searches, spontaneousCalls, topicCalls, abstentions, groundingAbstentions, merges, confirmations, supersedes,
            conflictRejections, corrections, deletes, cascadedDeletes, coldRehydrations, chunkCacheHits, chunkCacheMisses,
            vectorChunksSelectedTotal, lexicalChunksSelectedTotal;
    private long lastSearchNanos, maxSearchNanos;
    private long coldTokenNanos, coldSqlNanos, coldHydrateNanos, hotPoolNanos, scoreNanos, groundingNanos, coldLookups;

    public EpisodicMemoryEngine(MemoryStore store, EngineConfig config) {
        this(store, config, null);
    }

    public EpisodicMemoryEngine(MemoryStore store, EngineConfig config, DenseEmbeddingProvider embeddingProvider) {
        if (store == null) throw new IllegalArgumentException("store required");
        this.store = store;
        this.cfg = config == null ? new EngineConfig() : config;
        this.textCfg = this.cfg.textConfig();
        this.reranker = new LightweightReranker(this.cfg);
        this.embeddingProvider = embeddingProvider;
        store.open();
        loadState();
    }

    private float[] embedDocument(String docText, List<String> entities, MemoryRecord r) {
        if (!cfg.enableVectorSearch) return new float[0];
        if (embeddingProvider != null) {
            float[] v = embeddingProvider.embedDocument(docText, r);
            if (v != null && v.length > 0) return v;
        }
        return Stage2Text.embed(docText, entities, textCfg);
    }

    private float[] embedQuery(String query, List<String> entities) {
        if (!cfg.enableVectorSearch) return new float[0];
        if (embeddingProvider != null) {
            float[] v = embeddingProvider.embedQuery(query);
            if (v != null && v.length > 0) return v;
        }
        return Stage2Text.embed(query, entities, textCfg);
    }

    private void loadState() {
        hot.clear(); profiles.clear(); lexPostings.clear(); salPostings.clear(); hotHashes.clear(); hotMergeKeys.clear();
        chunkCache.clear(); chunkVectors.clear(); chunkScopeWork.clear(); chunkScopePerson.clear();
        knownWorks.clear(); knownPersons.clear(); personIdsByName.clear(); slots.clear(); tombstones.clear();
        totalLexLength = 0;
        tombstones.addAll(store.tombstoneIds());
        slots.putAll(store.allSlots());
        long maxId = 0;
        for (MemoryRecord r : store.allHot()) {
            if (tombstones.contains(r.id)) { store.removeHot(r.id); continue; }
            if (r.variants.isEmpty()) r.variants.add(new MemoryRecord.Variant(r.id, r.text));
            addHotMemory(r, false);
            maxId = Math.max(maxId, r.id);
        }
        long coldCount = 0;
        for (ColdMeta m : store.allColdMeta()) {
            maxId = Math.max(maxId, m.id);
            coldCount++;
            if (!m.work.isBlank()) knownWorks.add(m.work);
            registerPerson(m.person, m.personId);
            String cw = chunkScopeWork.get(m.chunkId);
            if (cw == null) { chunkScopeWork.put(m.chunkId, m.work); chunkScopePerson.put(m.chunkId, m.personId); }
            else {
                if (!cw.equals(MIXED_SCOPE) && !cw.equals(m.work)) chunkScopeWork.put(m.chunkId, MIXED_SCOPE);
                String cp = chunkScopePerson.get(m.chunkId);
                if (!MIXED_SCOPE.equals(cp) && !cp.equals(m.personId)) chunkScopePerson.put(m.chunkId, MIXED_SCOPE);
            }
        }
        if (coldCount != store.countCold()) {
            // stores are expected to agree; countCold() is kept cheap for stats
        }
        chunkVectors.putAll(store.allChunkVectors());
        for (long t : tombstones) maxId = Math.max(maxId, t);
        long metaNext = parseLong(store.getMeta("next_id"), 1);
        nextId = Math.max(Math.max(maxId + 1, metaNext), 1);
        int maxChunk = 0;
        for (int c : store.chunkIds()) maxChunk = Math.max(maxChunk, c);
        nextChunkId = Math.max(maxChunk + 1, (int) parseLong(store.getMeta("next_chunk_id"), 1));
        shortTerm.clear(); working.clear();
        sessionKey = "default"; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
        reindexColdIfNeeded(coldCount);
    }

    /**
     * Phase 11 upgrade path: a Phase 10 (Stage 1) database has cold metadata/chunks but no compact chunk postings or
     * chunk vectors. Rebuild both once from the persisted chunk records so existing memories stay recallable.
     */
    private void reindexColdIfNeeded(long coldCount) {
        if (coldCount <= 0 || !cfg.enableTiering) return;
        if (store.coldChunkPostingTokens() > 0) return;
        Map<Integer, ChunkTokenUpdate> pending = new LinkedHashMap<>();
        Set<Integer> rebuilt = new LinkedHashSet<>();
        for (ColdMeta m : store.allColdMeta()) {
            if (!rebuilt.add(m.chunkId)) continue;
            ChunkEntry e;
            try { e = loadChunkEntry(m.chunkId); } catch (RuntimeException missing) { continue; }
            if (e == null || e.records.isEmpty()) continue;
            ChunkTokenUpdate update = new ChunkTokenUpdate();
            for (MemoryRecord r : e.records.values()) {
                DocProfile p = e.profiles.get(r.id);
                if (p != null) update.addAll(chunkTokenUpdate(r, p, true));
            }
            pending.put(m.chunkId, update);
            refreshChunkVector(m.chunkId, e);
        }
        if (!pending.isEmpty()) {
            store.putChunkPostingsBatch(pending);
            store.flushPostings();
        }
    }

    private static long parseLong(String s, long fallback) {
        if (s == null || s.isBlank()) return fallback;
        try { return Long.parseLong(s.strip()); } catch (NumberFormatException e) { return fallback; }
    }

    private void registerEntity(MemoryRecord r) {
        if (r.work != null && !r.work.isBlank()) knownWorks.add(r.work);
        registerPerson(r.person, r.personId);
    }
    private void registerPerson(String person, String personId) {
        if (person != null && !person.isBlank()) knownPersons.add(person);
        if (person != null && !person.isBlank() && personId != null && !personId.isBlank()) {
            personIdsByName.computeIfAbsent(Tokens.normalize(person), k -> new LinkedHashSet<>()).add(personId);
        }
    }

    // ------------------------------------------------------------------ hot index

    private static final class DocProfile {
        Map<String, Integer> lex = new LinkedHashMap<>();
        int lexLength;
        Map<String, Double> salient = new LinkedHashMap<>();
        Set<String> content = new LinkedHashSet<>();
        Set<String> mergeContent = new LinkedHashSet<>();
        Set<String> counters = new HashSet<>();
        Set<String> nums = new HashSet<>();
        float[] vec = new float[0];
        String normText = "";
        Set<String> safeKeys = new HashSet<>();
        boolean updateCue;
        boolean negated;
    }

    private DocProfile buildProfile(MemoryRecord r) {
        DocProfile p = new DocProfile();
        StringBuilder doc = new StringBuilder(r.text == null ? "" : r.text);
        if (!r.work.isBlank()) doc.append(' ').append(r.work);
        if (!r.person.isBlank()) doc.append(' ').append(r.person);
        if (!r.slotValue.isBlank()) doc.append(' ').append(r.slotValue);
        if (r.slotKey.startsWith("pref:")) doc.append(" の好み");
        if (!r.tags.isEmpty()) doc.append(' ').append(String.join(" ", r.tags));
        String text = doc.toString();
        List<String> entities = new ArrayList<>(2);
        if (!r.work.isBlank()) entities.add(r.work);
        if (!r.person.isBlank()) entities.add(r.person);
        Stage2Text.Analysis an = Stage2Text.analyze(text, entities, textCfg);
        p.lex = an.lexCounts;
        p.lexLength = an.lexLength;
        p.salient = an.salient;
        for (String k : p.salient.keySet()) {
            if (k.startsWith("counter:")) p.counters.add(k);
            else if (k.startsWith("num:")) p.nums.add(k);
        }
        p.content = an.content;
        p.mergeContent = Tokens.contentTokens(text, entities);
        p.normText = an.idx;
        p.safeKeys = an.safeKeys;
        addDateTokens(p, r.eventAt > 0 ? r.eventAt : r.createdAt);
        p.vec = embedDocument(text, entities, r);
        p.updateCue = Tokens.hasUpdateCue(r.text);
        p.negated = Tokens.hasNegation(r.text);
        return p;
    }

    private static final String[] MONTH_NAMES = {"january", "february", "march", "april", "may", "june", "july", "august", "september", "october", "november", "december"};
    private static final String[] WEEKDAY_NAMES = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};

    private static void addDateTokens(DocProfile p, long epochMs) {
        if (epochMs <= 0) return;
        java.time.ZonedDateTime z = java.time.Instant.ofEpochMilli(epochMs).atZone(java.time.ZoneOffset.UTC);
        String month = MONTH_NAMES[z.getMonthValue() - 1];
        String weekday = WEEKDAY_NAMES[z.getDayOfWeek().getValue() - 1];
        for (String tok : new String[]{"date:month:" + month, "date:month:" + z.getMonthValue(),
                "date:weekday:" + weekday, "date:year:" + z.getYear()}) {
            if (p.content.add(tok)) { p.lex.merge(tok, 1, Integer::sum); p.lexLength += 1; }
        }
    }

    /** Cold postings: lexical tf (1+ln tf) plus salient tokens with their type weight. */
    private static Map<String, Double> postingsFor(DocProfile p) {
        LinkedHashMap<String, Double> out = new LinkedHashMap<>();
        for (Map.Entry<String, Integer> e : p.lex.entrySet()) {
            out.merge(e.getKey(), 1.0 + Math.log(e.getValue()), Math::max);
        }
        for (Map.Entry<String, Double> e : p.salient.entrySet()) {
            if (e.getKey().startsWith("lex:")) continue;
            out.merge(e.getKey(), e.getValue(), Math::max);
        }
        return out;
    }

    private void addHotMemory(MemoryRecord r, boolean storeRow) {
        hotIndexRemove(r.id);
        hot.put(r.id, r);
        hotIndexAdd(r);
        registerEntity(r);
        if (storeRow) store.putHot(r);
    }

    private void hotIndexAdd(MemoryRecord r) {
        DocProfile p = buildProfile(r);
        profiles.put(r.id, p);
        for (Map.Entry<String, Integer> e : p.lex.entrySet())
            lexPostings.computeIfAbsent(e.getKey(), k -> new HashMap<>()).put(r.id, e.getValue());
        totalLexLength += p.lexLength;
        for (String t : p.salient.keySet()) salPostings.computeIfAbsent(t, k -> new HashSet<>()).add(r.id);
        if (!r.hash.isBlank()) hotHashes.computeIfAbsent(r.hash, k -> new LinkedHashSet<>()).add(r.id);
        if (!r.mergeKey.isBlank()) hotMergeKeys.computeIfAbsent(r.mergeKey, k -> new LinkedHashSet<>()).add(r.id);
    }

    private void hotIndexRemove(long id) {
        DocProfile p = profiles.remove(id);
        if (p == null) return;
        for (String t : p.lex.keySet()) {
            Map<Long, Integer> m = lexPostings.get(t);
            if (m != null) { m.remove(id); if (m.isEmpty()) lexPostings.remove(t); }
        }
        totalLexLength -= p.lexLength;
        for (String t : p.salient.keySet()) {
            Set<Long> s = salPostings.get(t);
            if (s != null) { s.remove(id); if (s.isEmpty()) salPostings.remove(t); }
        }
        MemoryRecord r = hot.get(id);
        if (r != null) {
            Set<Long> hs = hotHashes.get(r.hash);
            if (hs != null) { hs.remove(id); if (hs.isEmpty()) hotHashes.remove(r.hash); }
            Set<Long> ms = hotMergeKeys.get(r.mergeKey);
            if (ms != null) { ms.remove(id); if (ms.isEmpty()) hotMergeKeys.remove(r.mergeKey); }
        }
    }

    // ------------------------------------------------------------------ transactions / batching

    private boolean beginTx() {
        if (txDepth > 0 || batch) { txDepth++; return false; }
        // Phase 10 migration opens an outer transaction directly on the store; join it instead of starting a nested one.
        if (store.inTransaction()) { txDepth = 1; return false; }
        store.begin(); txDepth = 1; return true;
    }
    private void finishTx(boolean owner) {
        if (owner) { store.commit(); txDepth = 0; } else txDepth = Math.max(0, txDepth - 1);
    }
    private void failTx(boolean owner) {
        if (owner) { try { store.rollback(); } finally { txDepth = 0; } } else txDepth = Math.max(0, txDepth - 1);
    }

    /** Starts a bulk-ingestion transaction; call {@link #endBatch(long)} when done. */
    public synchronized void beginBatch() {
        if (batch) return;
        if (txDepth > 0) throw new IllegalStateException("nested batch");
        store.begin(); txDepth = 1; batch = true;
    }

    /** Ends a bulk-ingestion transaction: maintains the hot tier, persists id counters and commits. */
    public synchronized void endBatch(long now) {
        if (!batch) return;
        try {
            maintainInternal(now);
            persistCounters();
            store.commit();
        } catch (RuntimeException e) {
            store.rollback();
            throw e;
        } finally {
            batch = false; txDepth = 0;
        }
    }

    private void persistCounters() {
        store.putMeta("next_id", Long.toString(nextId));
        store.putMeta("next_chunk_id", Integer.toString(nextChunkId));
    }

    // ------------------------------------------------------------------ remember

    private MemoryRecord buildRecord(RememberRequest req, long now) {
        if (req == null || req.text == null || req.text.isBlank()) return null;
        if (req.layer == null || !req.layer.durable())
            throw new IllegalArgumentException("short-term/working memory is transient; use observeTurn/focusWorking");
        MemoryRecord r = new MemoryRecord();
        r.layer = req.layer;
        r.text = req.text.strip();
        r.provenance = req.provenance == null ? MemoryRecord.Provenance.USER_STATED : req.provenance;
        r.work = req.work == null ? "" : req.work.strip();
        r.person = req.person == null ? "" : req.person.strip();
        r.personId = req.personId == null ? "" : req.personId.strip();
        r.slotKey = req.slotKey == null ? "" : req.slotKey.strip();
        r.slotValue = req.slotValue == null ? "" : req.slotValue.strip();
        r.importance = Math.max(0, Math.min(100, req.importance));
        r.confidence = Math.max(0, Math.min(100, req.confidence));
        r.valence = Math.max(-1, Math.min(1, req.valence));
        r.arousal = Math.max(0, Math.min(1, req.arousal));
        r.emotion = Math.max(0, Math.min(100, req.emotion));
        r.createdAt = req.createdAt > 0 ? req.createdAt : now;
        r.eventAt = req.eventAt > 0 ? req.eventAt : r.createdAt;
        r.validFrom = req.validFrom > 0 ? req.validFrom : r.createdAt;
        r.validTo = req.validTo;
        r.outcome = req.outcome == null ? "" : req.outcome;
        if (r.outcome.isEmpty() && (r.layer == MemoryRecord.Layer.UNRESOLVED || r.layer == MemoryRecord.Layer.PREDICTION))
            r.outcome = "OPEN";
        r.dueAt = req.dueAt;
        r.mergeKey = req.mergeKey == null ? "" : req.mergeKey.strip();
        r.pinned = req.pinned;
        r.mediaMs = req.mediaMs;
        r.tags = new ArrayList<>(req.tags);
        r.sourceRef = req.sourceRef == null ? "" : req.sourceRef.strip();
        r.hash = MemoryRecord.sha256(Tokens.normalize(r.text).strip());
        r.status = MemoryRecord.Status.ACTIVE;
        r.repeatCount = 1;
        return r;
    }

    public synchronized RememberResult remember(RememberRequest req) { return remember(req, System.currentTimeMillis()); }

    public synchronized RememberResult remember(RememberRequest req, long now) {
        if (now <= 0) now = System.currentTimeMillis();
        RememberResult res = new RememberResult();
        MemoryRecord candidate = buildRecord(req, now);
        if (candidate == null) return res;
        boolean owner = beginTx();
        try {
            if (!candidate.slotKey.isEmpty() && cfg.enableSlotSupersede) handleSlot(candidate, req, now, res);
            else insertFlow(candidate, req, now, res);
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) {
            failTx(owner);
            throw e;
        }
        if (owner && !batch) autoMaintain(now);
        return res;
    }

    private void handleSlot(MemoryRecord candidate, RememberRequest req, long now, RememberResult res) {
        Long existingId = slots.get(candidate.slotKey);
        MemoryRecord old = existingId == null ? null : findRecord(existingId);
        if (old != null && !old.isCurrent(now)) {
            // stale slot pointer (e.g. expired/retracted by other path)
            old = null;
            slots.remove(candidate.slotKey);
            store.removeSlot(candidate.slotKey, existingId);
        }
        if (old == null) {
            insertFlow(candidate, req, now, res);
            if (res.id > 0) putSlot(candidate.slotKey, res.id, now);
            return;
        }
        int newRank = candidate.provenance.authority, oldRank = old.provenance.authority;
        boolean allowed = newRank >= oldRank || old.provenance == MemoryRecord.Provenance.AI_INFERRED;
        if (!allowed) {
            // An AI guess / observation cannot overwrite a more authoritative statement. Keep it as an explicitly
            // unconfirmed conflicting row that does not own the slot.
            String conflictedSlot = candidate.slotKey;
            candidate.slotKey = "";
            candidate.slotValue = "";
            candidate.tags.add("conflict:" + conflictedSlot);
            candidate.importance = Math.min(candidate.importance, 45);
            RememberRequest noMerge = req.copy();
            noMerge.allowMerge = false; noMerge.slotKey = ""; noMerge.slotValue = "";
            insertFlow(candidate, noMerge, now, res);
            conflictRejections++;
            res.conflictRejected = true;
            return;
        }
        String oldVal = old.slotValue.isEmpty() ? Tokens.normalize(old.text).strip() : old.slotValue;
        String newVal = candidate.slotValue.isEmpty() ? Tokens.normalize(candidate.text).strip() : candidate.slotValue;
        if (oldVal.equals(newVal)) {
            // same value: confirmation / repetition instead of a new row
            if (old.provenance == MemoryRecord.Provenance.AI_INFERRED && candidate.provenance.userAttributed()) {
                old.provenance = MemoryRecord.Provenance.USER_CONFIRMED;
                old.confidence = 100;
            }
            old.importance = Math.max(old.importance, candidate.importance);
            old.emotion = Math.max(old.emotion, candidate.emotion);
            old.repeatCount = Math.min(1000, old.repeatCount + 1);
            old.updatedAt = now;
            old.eventAt = Math.max(old.eventAt, candidate.eventAt);
            saveRecord(old);
            confirmations++;
            res.id = old.id; res.confirmed = true;
            return;
        }
        // insertFlow needs the slot to stay on candidate for supersede path; disabled-merge copy
        RememberRequest noMerge = req.copy(); noMerge.allowMerge = false;
        candidate.supersedes = old.id;
        insertFlow(candidate, noMerge, now, res);
        if (res.id <= 0) return;
        MemoryRecord oldMut = findRecord(old.id);
        if (oldMut != null && oldMut.id != res.id) {
            oldMut.status = MemoryRecord.Status.SUPERSEDED;
            oldMut.validTo = now;
            oldMut.supersededBy = res.id;
            oldMut.updatedAt = now;
            saveRecord(oldMut);
            res.supersededOld = true;
            res.supersededIds.add(oldMut.id);
            supersedes++;
        }
        putSlot(candidate.slotKey, res.id, now);
    }

    private void insertFlow(MemoryRecord r, RememberRequest req, long now, RememberResult res) {
        if (cfg.enableConsolidation && req.allowMerge && r.slotKey.isEmpty() && r.provenance != MemoryRecord.Provenance.AI_INFERRED
                && (r.layer == MemoryRecord.Layer.EPISODIC || r.layer == MemoryRecord.Layer.EMOTIONAL
                    || r.layer == MemoryRecord.Layer.SHARED_EXPERIENCE)) {
            RememberResult merged = tryMerge(r, now);
            if (merged != null) {
                res.id = merged.id; res.merged = true; res.mergedFromId = merged.mergedFromId;
                return;
            }
        }
        r.id = nextId++;
        r.variants = new ArrayList<>();
        r.variants.add(new MemoryRecord.Variant(r.id, r.text));
        r.updatedAt = now;
        addHotMemory(r, true);
        if (!r.slotKey.isEmpty()) putSlot(r.slotKey, r.id, now);
        res.id = r.id;
    }

    private void putSlot(String slotKey, long memoryId, long now) {
        slots.put(slotKey, memoryId);
        store.putSlot(slotKey, memoryId, now);
    }

    private RememberResult tryMerge(MemoryRecord b, long now) {
        Set<Long> candidates = new LinkedHashSet<>();
        if (!b.mergeKey.isEmpty()) {
            Set<Long> ids = hotMergeKeys.get(b.mergeKey);
            if (ids != null) candidates.addAll(ids);
        }
        Set<Long> sameHash = hotHashes.get(b.hash);
        if (sameHash != null) candidates.addAll(sameHash);
        if (candidates.size() < 4) {
            DocProfile bp = buildProfile(b);
            List<String> toks = new ArrayList<>(bp.lex.keySet());
            toks.sort(Comparator.comparingInt(t -> lexPostings.getOrDefault(t, Map.of()).size()));
            int used = 0;
            for (String t : toks) {
                Map<Long, Integer> posting = lexPostings.get(t);
                if (posting == null) continue;
                int n = 0;
                for (Long id : posting.keySet()) { candidates.add(id); if (++n >= 16) break; }
                if (++used >= 5 || candidates.size() > 64) break;
            }
        }
        if (candidates.isEmpty()) return null;
        DocProfile bp = buildProfile(b);
        MemoryRecord best = null; int checked = 0;
        for (Long cid : candidates) {
            if (++checked > 64) break;
            MemoryRecord a = hot.get(cid);
            if (a == null || a.id == b.id || tombstones.contains(a.id)) continue;
            if (a.status != MemoryRecord.Status.ACTIVE || !a.slotKey.isEmpty()) continue;
            if (a.layer != b.layer) continue;
            if (!a.work.equals(b.work) || !a.personId.equals(b.personId) || !a.person.equals(b.person)) continue;
            boolean sameProv = a.provenance == b.provenance
                    || (a.provenance.userAttributed() && b.provenance.userAttributed());
            if (!sameProv) continue;
            boolean exact = a.hash.equals(b.hash);
            long diff = Math.abs((a.eventAt > 0 ? a.eventAt : a.createdAt) - (b.eventAt > 0 ? b.eventAt : b.createdAt));
            if (exact) { if (diff > cfg.mergeExactWindowMs) continue; }
            else if (diff > cfg.mergeNearWindowMs) continue;
            DocProfile ap = profiles.get(a.id);
            if (ap == null) continue;
            if (ap.negated != bp.negated) continue;
            // Never merge memories that differ in numbers, counters or counter type/quantity.
            if (!ap.counters.isEmpty() || !bp.counters.isEmpty()) {
                if (!ap.counters.equals(bp.counters)) continue;
            }
            if (!ap.nums.isEmpty() || !bp.nums.isEmpty()) {
                if (!ap.nums.equals(bp.nums)) continue;
            }
            if (!exact) {
                Set<String> union = new HashSet<>(ap.mergeContent); union.addAll(bp.mergeContent);
                if (union.isEmpty()) continue;
                Set<String> inter = new HashSet<>(ap.mergeContent); inter.retainAll(bp.mergeContent);
                double jaccard = (double) inter.size() / union.size();
                if (jaccard < cfg.mergeJaccard) continue;
                if ((ap.updateCue || bp.updateCue) && !ap.updateCue == !bp.updateCue) continue;
            }
            if (best == null || a.id < best.id) best = a;
        }
        if (best == null) return null;
        // b gets an id so the merge can be audited and individually deleted later; it never becomes a live row.
        b.id = nextId++;
        b.variants = new ArrayList<>();
        b.variants.add(new MemoryRecord.Variant(b.id, b.text));
        MemoryRecord a = findRecord(best.id);
        if (a == null) return null;
        boolean changedText = false;
        if (b.text.length() > a.text.length()) { a.text = b.text; changedText = true; }
        a.variants.addAll(b.variants);
        a.repeatCount = Math.min(1000, a.repeatCount + 1);
        a.importance = Math.min(100, Math.max(a.importance, b.importance) + Math.min(6, 2 * (a.repeatCount - 1)));
        a.confidence = Math.max(a.confidence, b.confidence);
        if (b.emotion > a.emotion) { a.emotion = b.emotion; a.valence = b.valence; a.arousal = b.arousal; }
        a.eventAt = Math.min(a.eventAt, b.eventAt);
        a.updatedAt = now;
        if (a.mergeKey.isEmpty()) a.mergeKey = b.mergeKey;
        a.hash = MemoryRecord.sha256(Tokens.normalize(a.text).strip());
        store.putLink(b.id, a.id, "merged_into");
        tombstones.add(b.id);
        store.addTombstone(b.id, now, "merged");
        addHotMemory(a, true);
        merges++;
        RememberResult out = new RememberResult();
        out.id = a.id; out.mergedFromId = b.id;
        return out;
    }

    // ------------------------------------------------------------------ correction / retraction / resolution

    public synchronized RememberResult correct(long oldId, RememberRequest replacement, long now) {
        RememberResult res = new RememberResult();
        MemoryRecord old = findRecord(oldId);
        if (old == null) return res;
        if (now <= 0) now = System.currentTimeMillis();
        RememberRequest rep = replacement == null ? null : replacement.copy();
        if (rep == null) return res;
        if (rep.work.isEmpty()) rep.work = old.work;
        if (rep.person.isEmpty()) { rep.person = old.person; rep.personId = old.personId; }
        if (rep.slotKey.isEmpty()) { rep.slotKey = old.slotKey; if (rep.slotValue.isEmpty()) rep.slotValue = old.slotValue; }
        if (rep.provenance == MemoryRecord.Provenance.AI_INFERRED) rep.provenance = MemoryRecord.Provenance.USER_CONFIRMED;
        rep.allowMerge = false;
        String oldSlot = old.slotKey;
        boolean owner = beginTx();
        try {
            // remove slot ownership of the wrong row before inserting the replacement
            if (!oldSlot.isEmpty() && Long.valueOf(old.id).equals(slots.get(oldSlot))) {
                slots.remove(oldSlot);
                store.removeSlot(oldSlot, old.id);
            }
            RememberResult ins = remember(rep, now);
            if (ins.id <= 0) { failTx(owner); return ins; }
            MemoryRecord oldMut = findRecord(old.id);
            if (oldMut != null) {
                oldMut.status = MemoryRecord.Status.RETRACTED;
                oldMut.validTo = now;
                oldMut.supersededBy = ins.id;
                oldMut.updatedAt = now;
                saveRecord(oldMut);
            }
            ins.supersededIds.add(oldId);
            corrections++;
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
            res = ins;
        } catch (RuntimeException e) { failTx(owner); throw e; }
        if (owner && !batch) autoMaintain(now);
        return res;
    }

    public synchronized boolean retract(long id, long now) {
        MemoryRecord r = findRecord(id);
        if (r == null) return false;
        boolean owner = beginTx();
        try {
            r = findRecord(id);
            if (r == null) { failTx(owner); return false; }
            r.status = MemoryRecord.Status.RETRACTED;
            r.validTo = now;
            r.supersededBy = 0;
            r.updatedAt = now;
            saveRecord(r);
            if (!r.slotKey.isEmpty() && Long.valueOf(id).equals(slots.get(r.slotKey))) {
                slots.remove(r.slotKey);
                store.removeSlot(r.slotKey, id);
            }
            if (owner) { finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        return true;
    }

    public synchronized RememberResult setPreference(String topicKey, boolean liked, String text,
                                                     MemoryRecord.Provenance provenance, long now) {
        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.SEMANTIC, text, provenance)
                .slot("pref:" + topicKey, liked ? "like" : "dislike").importance(78).tag("preference").allowMerge(false);
        return remember(req, now);
    }

    public synchronized long completePromise(long id, boolean success, String resolution, long now) {
        MemoryRecord r = findRecord(id);
        if (r == null || r.layer != MemoryRecord.Layer.UNRESOLVED || !"OPEN".equals(r.outcome)) return -1;
        String text = (success ? "約束を果たした: " : "約束を果たせなかった: ") + r.text
                + (resolution == null || resolution.isBlank() ? "" : " → " + resolution.strip());
        RememberRequest req = RememberRequest.of(MemoryRecord.Layer.SHARED_EXPERIENCE, text,
                        MemoryRecord.Provenance.OBSERVED)
                .work(r.work).person(r.person, r.personId).importance(success ? 82 : 72)
                .emotion(success ? 0.7 : -0.5, 0.6, success ? 70 : 55)
                .tag(success ? "success" : "failure").allowMerge(false).eventAt(now);
        boolean owner = beginTx();
        long derivedId = -1;
        try {
            RememberResult derived = remember(req, now);
            derivedId = derived.id;
            MemoryRecord cur = findRecord(id);
            if (cur != null) {
                cur.outcome = success ? "FULFILLED" : "FAILED";
                cur.resolvedAt = now;
                cur.resolution = resolution == null ? "" : resolution.strip();
                cur.updatedAt = now;
                saveRecord(cur);
            }
            if (derivedId > 0) store.putLink(derivedId, id, "derived_from");
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        if (owner && !batch) autoMaintain(now);
        return derivedId;
    }

    public synchronized long resolvePrediction(long id, boolean correct, String actualText, long now) {
        MemoryRecord r = findRecord(id);
        if (r == null || r.layer != MemoryRecord.Layer.PREDICTION || !"OPEN".equals(r.outcome)) return -1;
        String predictionText = r.text, work = r.work, person = r.person, personId = r.personId;
        String outcome = correct ? "CORRECT" : "INCORRECT";
        String text = (correct ? "予想が当たった: " : "予想は外れた: ") + predictionText
                + (actualText == null || actualText.isBlank() ? "" : " → " + actualText.strip());
        boolean owner = beginTx();
        long derivedId = -1;
        try {
            MemoryRecord cur = findRecord(id);
            if (cur == null) { failTx(owner); return -1; }
            cur.outcome = outcome;
            cur.resolvedAt = now;
            cur.resolution = actualText == null ? "" : actualText.strip();
            cur.updatedAt = now;
            saveRecord(cur);
            RememberRequest req = RememberRequest.of(MemoryRecord.Layer.SHARED_EXPERIENCE, text,
                            MemoryRecord.Provenance.OBSERVED)
                    .work(work).person(person, personId).importance(correct ? 72 : 64)
                    .emotion(correct ? 0.6 : -0.4, 0.5, correct ? 60 : 48)
                    .tag(correct ? "success" : "failure").tag("prediction_result").allowMerge(false).eventAt(now);
            RememberResult derived = remember(req, now);
            derivedId = derived.id;
            if (derivedId > 0) store.putLink(derivedId, id, "derived_from");
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        if (owner && !batch) autoMaintain(now);
        return derivedId;
    }

    public synchronized boolean resolveUnresolved(long id, String outcome, String resolution, long now) {
        MemoryRecord r = findRecord(id);
        if (r == null || r.layer != MemoryRecord.Layer.UNRESOLVED || !"OPEN".equals(r.outcome)) return false;
        boolean owner = beginTx();
        try {
            r = findRecord(id);
            if (r == null) { failTx(owner); return false; }
            r.outcome = outcome == null || outcome.isBlank() ? "RESOLVED" : outcome;
            r.resolvedAt = now;
            r.resolution = resolution == null ? "" : resolution.strip();
            r.updatedAt = now;
            saveRecord(r);
            if (owner) { finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        return true;
    }

    // ------------------------------------------------------------------ cold cache / record access

    private ChunkEntry loadChunkEntry(int chunkId) {
        ChunkEntry e = chunkCache.get(chunkId);
        if (e != null) { chunkCacheHits++; return e; }
        chunkCacheMisses++;
        Map<Long, MemoryRecord> recs = store.readChunk(chunkId);
        recs.keySet().removeIf(tombstones::contains);
        e = new ChunkEntry(recs);
        for (MemoryRecord r : recs.values()) e.profiles.put(r.id, buildProfile(r));
        chunkCache.put(chunkId, e);
        while (chunkCache.size() > Math.max(2, cfg.chunkCacheLimit)) {
            var it = chunkCache.entrySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); } else break;
        }
        return e;
    }

    private Map<Long, MemoryRecord> loadChunk(int chunkId) {
        return loadChunkEntry(chunkId).records;
    }

    private void refreshChunkVector(int chunkId, ChunkEntry e) {
        if (!cfg.enableVectorSearch) { chunkVectors.remove(chunkId); store.deleteChunkVector(chunkId); return; }
        List<float[]> vecs = new ArrayList<>(e.profiles.size());
        for (DocProfile p : e.profiles.values()) if (p.vec != null && p.vec.length > 0) vecs.add(p.vec);
        float[] c = Stage2Text.centroid(vecs);
        chunkVectors.put(chunkId, c);
        store.putChunkVector(chunkId, c);
    }

    private ChunkTokenUpdate chunkTokenUpdate(MemoryRecord r, DocProfile p, boolean add) {
        ChunkTokenUpdate u = new ChunkTokenUpdate();
        Map<String, Double> weights = postingsFor(p);
        for (Map.Entry<String, Double> e : weights.entrySet()) {
            if (add) u.add(e.getKey(), e.getValue()); else u.subtract(e.getKey(), e.getValue());
        }
        return u;
    }

    private void removeChunkArtifacts(int chunkId, Collection<MemoryRecord> remaining, boolean chunkExists) {
        if (!chunkExists) {
            chunkVectors.remove(chunkId);
            chunkScopeWork.remove(chunkId);
            chunkScopePerson.remove(chunkId);
            chunkCache.remove(chunkId);
            store.deleteChunkVector(chunkId);
        }
    }

    private static String scopeKeyOf(String work, String personId) {
        return (work == null ? "" : work) + "\u0001" + (personId == null ? "" : personId);
    }

    private boolean chunkScopeAllowed(int chunkId, QueryPlan p) {
        String cw = chunkScopeWork.get(chunkId);
        String cp = chunkScopePerson.get(chunkId);
        if (cw != null && !MIXED_SCOPE.equals(cw)) {
            if (!p.explicitWork.isEmpty()) {
                if (!cw.equals(p.explicitWork) && !cw.isEmpty()) return false;
            } else if (!p.coldWork.isEmpty()) {
                if (!cw.equals(p.coldWork) && !cw.isEmpty()) return false;
            }
        }
        if (cp != null && !MIXED_SCOPE.equals(cp) && !p.personFilter.isEmpty()) {
            if (!cp.equals(p.personFilter) && !cp.isEmpty()) return false;
        }
        return true;
    }

    private MemoryRecord findRecord(long id) {
        if (id <= 0 || tombstones.contains(id)) return null;
        MemoryRecord r = hot.get(id);
        if (r != null) return r;
        ColdMeta m = store.getColdMeta(id);
        if (m == null) return null;
        return loadChunkEntry(m.chunkId).records.get(id);
    }

    /** Persists a modified record whether it currently lives in the hot or cold tier. */
    private void saveRecord(MemoryRecord r) {
        if (hot.containsKey(r.id)) {
            addHotMemory(r, true);
            return;
        }
        ColdMeta m = store.getColdMeta(r.id);
        if (m == null) return;
        ChunkEntry e = loadChunkEntry(m.chunkId);
        MemoryRecord old = e.records.get(r.id);
        DocProfile oldProf = old == null ? null : e.profiles.get(r.id);
        ChunkTokenUpdate delta = new ChunkTokenUpdate();
        if (old != null && oldProf != null) delta.addAll(chunkTokenUpdate(old, oldProf, false));
        e.records.put(r.id, r);
        DocProfile newProf = buildProfile(r);
        e.profiles.put(r.id, newProf);
        delta.addAll(chunkTokenUpdate(r, newProf, true));
        store.writeChunk(m.chunkId, e.records.values());
        refreshChunkVector(m.chunkId, e);
        store.putChunkPostingsBatch(Map.of(m.chunkId, delta));
        store.flushPostings();
        m.updateFrom(r);
        store.putColdMeta(m);
    }

    // ------------------------------------------------------------------ delete / erase

    public synchronized boolean delete(long id, long now) {
        if (now <= 0) now = System.currentTimeMillis();
        boolean owner = beginTx();
        boolean any;
        try {
            any = deleteInternal(id, now, "user_delete", new HashSet<>());
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        return any;
    }

    private boolean deleteInternal(long id, long now, String reason, Set<Long> guard) {
        if (id <= 0 || !guard.add(id)) return false;
        // If this id was merged into a canonical memory, erase the whole canonical memory (privacy-conservative:
        // removing any contributing source must not leave its text retrievable through the merged row).
        Long canonical = store.linkTarget(id, "merged_into");
        if (canonical != null) {
            store.addTombstone(id, now, "merged_source_deleted");
            tombstones.add(id);
            store.removeLink(id);
            if (tombstones.contains(canonical) || store.isTombstoned(canonical)) return true;
            return deleteInternal(canonical, now, "merged_source_deleted", guard);
        }
        MemoryRecord r = findRecord(id);
        if (r == null) {
            if (tombstones.add(id)) {
                store.addTombstone(id, now, reason);
                store.removeLink(id);
                return true;
            }
            return false;
        }
        // 1) derived memories (e.g. promise -> shared experience) are cascaded
        for (Long derived : store.linkSourcesTo(id, "derived_from")) {
            if (deleteInternal(derived, now, "derived_from_deleted", guard)) cascadedDeletes++;
        }
        // 2) deleting the current owner of a slot erases the whole topic history (privacy-conservative)
        boolean slotOwner = !r.slotKey.isEmpty() && Long.valueOf(id).equals(slots.get(r.slotKey));
        if (slotOwner) {
            Set<Long> chain = new LinkedHashSet<>();
            for (MemoryRecord h : hot.values()) if (r.slotKey.equals(h.slotKey) && h.id != id) chain.add(h.id);
            for (ColdMeta cm : store.allColdMeta()) if (r.slotKey.equals(cm.slotKey) && cm.id != id) chain.add(cm.id);
            for (Long other : chain) deleteInternal(other, now, "slot_chain_deleted", guard);
        }
        // 3) merged variant sources are tombstoned together with the canonical record
        List<Long> sources = store.linkSourcesTo(id, "merged_into");
        Set<Long> variantSources = new LinkedHashSet<>(sources);
        for (MemoryRecord.Variant v : r.variants) if (v.sourceId > 0 && v.sourceId != id) variantSources.add(v.sourceId);
        for (Long src : variantSources) {
            tombstones.add(src);
            store.addTombstone(src, now, "canonical_deleted");
            store.removeLink(src);
            store.putMention("mem:" + src, 0, 0);
        }
        // 4) remove slot pointer, hot/cold structures, postings, mentions
        if (!r.slotKey.isEmpty() && Long.valueOf(id).equals(slots.get(r.slotKey))) {
            slots.remove(r.slotKey);
            store.removeSlot(r.slotKey, id);
        }
        if (!r.slotKey.isEmpty()) store.putMention("slot:" + r.slotKey, 0, 0);
        store.putMention("mem:" + id, 0, 0);
        store.removeLink(id);
        if (hot.containsKey(id)) {
            hotIndexRemove(id);
            hot.remove(id);
            store.removeHot(id);
        }
        ColdMeta meta = store.getColdMeta(id);
        if (meta != null) {
            ChunkEntry ce = loadChunkEntry(meta.chunkId);
            DocProfile oldProf = ce.profiles.get(id);
            MemoryRecord oldRec = ce.records.remove(id);
            ce.profiles.remove(id);
            ChunkTokenUpdate delta = new ChunkTokenUpdate();
            if (oldRec != null && oldProf != null) {
                delta.addAll(chunkTokenUpdate(oldRec, oldProf, false));
                store.putChunkPostingsBatch(Map.of(meta.chunkId, delta));
                store.flushPostings();
            }
            if (ce.records.isEmpty()) {
                store.deleteChunk(meta.chunkId);
                removeChunkArtifacts(meta.chunkId, ce.records.values(), false);
            } else {
                store.writeChunk(meta.chunkId, ce.records.values());
                refreshChunkVector(meta.chunkId, ce);
            }
            store.removeColdMeta(id);
        }
        working.removeIf(w -> w.refId == id);
        tombstones.add(id);
        store.addTombstone(id, now, reason);
        deletes++;
        return true;
    }

    public synchronized int deleteWork(String work, long now) {
        if (work == null || work.isBlank()) return 0;
        Set<Long> ids = new LinkedHashSet<>();
        for (MemoryRecord r : hot.values()) if (work.equals(r.work)) ids.add(r.id);
        for (ColdMeta m : store.coldMetaByWork(work)) ids.add(m.id);
        int n = 0;
        for (Long id : ids) if (delete(id, now)) n++;
        return n;
    }

    /** Complete erasure: removes every row, chunk, posting, tombstone, slot, mention and gzip snapshot from storage. */
    public synchronized void eraseAll() {
        store.eraseAll();
        hot.clear(); profiles.clear(); lexPostings.clear(); salPostings.clear(); hotHashes.clear(); hotMergeKeys.clear();
        totalLexLength = 0; chunkCache.clear(); chunkVectors.clear(); chunkScopeWork.clear(); chunkScopePerson.clear();
        knownWorks.clear(); knownPersons.clear(); personIdsByName.clear();
        tombstones.clear(); slots.clear(); shortTerm.clear(); working.clear();
        sessionKey = "default"; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
        store.putMeta("next_id", Long.toString(nextId));
        store.putMeta("next_chunk_id", Integer.toString(nextChunkId));
    }

    // ------------------------------------------------------------------ tier maintenance

    private double retentionScore(MemoryRecord r, long now) {
        double imp = r.importance / 100.0;
        double emo = r.emotion / 100.0;
        double rep = Math.min(1.0, Math.log1p(Math.max(0, r.repeatCount - 1)) / Math.log1p(8));
        long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
        double ageDays = Math.max(0, (now - at) / (double) DAY_MS);
        double halfLife = 7.0 + 83.0 * imp + 25.0 * emo;
        double decay = Math.pow(0.5, ageDays / halfLife);
        double layerBonus = switch (r.layer) {
            case UNRESOLVED, PREDICTION -> r.isOpen() ? 0.30 : 0.04;
            case SEMANTIC, PERSON -> 0.20;
            case SHARED_EXPERIENCE -> 0.12;
            case EMOTIONAL -> 0.08;
            default -> 0.0;
        };
        return 0.42 * imp + 0.14 * emo + 0.10 * rep + 0.34 * decay + layerBonus
                + (r.provenance.userAttributed() ? 0.04 : 0.0) + (r.pinned ? 10.0 : 0.0);
    }

    private void autoMaintain(long now) {
        if (!cfg.enableTiering || batch) return;
        int trigger = cfg.hotLimit + Math.max(cfg.chunkSize, cfg.hotLimit / 4);
        if (hot.size() > trigger) maintain(now);
    }

    public synchronized boolean maintain(long now) {
        if (now <= 0) now = System.currentTimeMillis();
        boolean owner = beginTx();
        try {
            maintainInternal(now);
            if (owner) { persistCounters(); finishTx(true); } else finishTx(false);
            return true;
        } catch (RuntimeException e) { failTx(owner); throw e; }
    }

    private void maintainInternal(long now) {
        if (!cfg.enableTiering) return;
        int limit = Math.max(16, cfg.hotLimit);
        int excess = hot.size() - limit;
        if (excess <= 0) return;
        Set<Long> slotOwners = new HashSet<>(slots.values());
        List<MemoryRecord> candidates = new ArrayList<>();
        for (MemoryRecord r : hot.values()) {
            if (tombstones.contains(r.id) || r.pinned || slotOwners.contains(r.id)) continue;
            candidates.add(r);
        }
        if (candidates.size() < excess) {
            for (MemoryRecord r : hot.values()) {
                if (!r.pinned && !candidates.contains(r)) candidates.add(r);
            }
        }
        if (candidates.size() < excess) {
            for (MemoryRecord r : hot.values()) if (!candidates.contains(r)) candidates.add(r);
        }
        if (candidates.isEmpty()) return;
        candidates.sort(Comparator.comparingDouble(r -> retentionScore(r, now)));
        int demote = Math.min(excess, candidates.size());
        List<MemoryRecord> batchList = new ArrayList<>(candidates.subList(0, demote));
        // group related records in the same chunk for cache locality
        batchList.sort(Comparator.comparing((MemoryRecord r) -> r.work).thenComparing(r -> r.personId).thenComparingLong(r -> r.id));
        demoteBatch(batchList, now);
    }

    private void demoteBatch(List<MemoryRecord> batchList, long now) {
        int chunkSize = Math.max(4, cfg.chunkSize);
        // group by exact scope key (work + personId) so chunks are scope-homogeneous for post-filtering
        List<MemoryRecord> sorted = new ArrayList<>(batchList);
        sorted.sort(Comparator.comparing((MemoryRecord r) -> scopeKeyOf(r.work, r.personId)).thenComparingLong(r -> r.id));
        Map<Integer, ChunkTokenUpdate> pending = new LinkedHashMap<>();
        int i = 0;
        while (i < sorted.size()) {
            String scope = scopeKeyOf(sorted.get(i).work, sorted.get(i).personId);
            int end = i;
            while (end < sorted.size() && end - i < chunkSize && scope.equals(scopeKeyOf(sorted.get(end).work, sorted.get(end).personId))) end++;
            if (end == i) end = i + 1;
            List<MemoryRecord> group = new ArrayList<>(end - i);
            List<float[]> vecs = new ArrayList<>(end - i);
            ChunkTokenUpdate update = new ChunkTokenUpdate();
            int chunkId = nextChunkId++;
            String work = sorted.get(i).work, personId = sorted.get(i).personId;
            for (int k = i; k < end; k++) {
                MemoryRecord r = sorted.get(k);
                if (tombstones.contains(r.id)) continue;
                DocProfile p = buildProfile(r);
                hotIndexRemove(r.id);
                hot.remove(r.id);
                store.removeHot(r.id);
                group.add(r);
                if (p.vec != null && p.vec.length > 0) vecs.add(p.vec);
                update.addAll(chunkTokenUpdate(r, p, true));
                ColdMeta m = ColdMeta.of(r, chunkId);
                store.putColdMeta(m);
            }
            if (!group.isEmpty()) {
                store.writeChunk(chunkId, group);
                float[] centroid = cfg.enableVectorSearch ? Stage2Text.centroid(vecs) : new float[0];
                if (cfg.enableVectorSearch) { chunkVectors.put(chunkId, centroid); store.putChunkVector(chunkId, centroid); }
                chunkScopeWork.put(chunkId, work == null ? "" : work);
                chunkScopePerson.put(chunkId, personId == null ? "" : personId);
                chunkCache.remove(chunkId);
                pending.put(chunkId, update);
            }
            i = end;
        }
        if (!pending.isEmpty()) {
            store.putChunkPostingsBatch(pending);
            store.flushPostings();
        }
    }

    /** Persists counters and checkpoints the SQLite WAL. */
    public synchronized void flush() {
        boolean owner = beginTx();
        try {
            persistCounters();
            if (owner) finishTx(true); else finishTx(false);
        } catch (RuntimeException e) { failTx(owner); throw e; }
        store.checkpoint();
    }

    /** Rebuilds the database file (reclaims space after large deletions). */
    public synchronized void vacuum() {
        if (batch || txDepth > 0) throw new IllegalStateException("cannot vacuum inside a transaction");
        store.vacuum();
        store.checkpoint();
    }

    // ------------------------------------------------------------------ short-term / working memory

    public synchronized void observeTurn(String speaker, String text, long at, String work, String personId) {
        if (text == null || text.isBlank()) return;
        shortTerm.addLast(new Turn(speaker == null ? "" : speaker, text.strip(), work == null ? "" : work,
                personId == null ? "" : personId, at));
        while (shortTerm.size() > SHORT_TERM_LIMIT) shortTerm.removeFirst();
    }

    public synchronized List<Turn> shortTerm() { return new ArrayList<>(shortTerm); }

    public synchronized void focusWorking(long memoryId, long at) {
        MemoryRecord r = findRecord(memoryId);
        if (r == null) return;
        WorkingItem w = new WorkingItem();
        w.kind = "memory"; w.refId = memoryId; w.text = r.text; w.at = at;
        pushWorking(w);
    }

    public synchronized void noteWorking(String kind, String text, long at) {
        if (text == null || text.isBlank()) return;
        WorkingItem w = new WorkingItem();
        w.kind = kind == null ? "note" : kind; w.text = text.strip(); w.at = at;
        pushWorking(w);
    }

    private void pushWorking(WorkingItem w) {
        working.removeIf(x -> x.refId == w.refId && w.refId != 0 && x.kind.equals(w.kind));
        working.addLast(w);
        while (working.size() > WORKING_LIMIT) working.removeFirst();
    }

    public synchronized List<WorkingItem> workingMemory() { return new ArrayList<>(working); }

    /** Clears transient memory only (short-term, working, session mention budgets). Durable memory is untouched. */
    public synchronized void clearSession() {
        shortTerm.clear(); working.clear();
        sessionKey = "default"; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
    }

    public synchronized void beginSession(String key) {
        String k = key == null || key.isBlank() ? "default" : key;
        if (!k.equals(sessionKey)) {
            sessionKey = k; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
        }
    }

    public synchronized Map<String, Object> hierarchySummary() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("short_term", shortTerm.size());
        m.put("working", working.size());
        Map<String, Integer> layers = new LinkedHashMap<>();
        for (MemoryRecord.Layer l : MemoryRecord.Layer.values()) if (l.durable()) layers.put(l.name(), 0);
        for (MemoryRecord r : hot.values()) layers.merge(r.layer.name(), 1, Integer::sum);
        for (ColdMeta cm : store.allColdMeta()) layers.merge(cm.layer.name(), 1, Integer::sum);
        m.put("durable", layers);
        return m;
    }

    // ------------------------------------------------------------------ recall internals

    private static final class QueryPlan {
        String query = "";
        String normalizedQuery = "";
        QueryAnalysis qa;
        Map<String, Integer> qLex = new LinkedHashMap<>();
        Map<String, Double> qSalient = new LinkedHashMap<>();
        Set<String> qCounters = new HashSet<>();
        Set<String> qCoverage = new LinkedHashSet<>();
        Set<String> qEntityTokens = new HashSet<>();
        Set<String> detectedWorks = new LinkedHashSet<>();
        List<String> phraseProbes = new ArrayList<>();
        String explicitWork = "";
        String personFilter = "";
        String personNameFilter = "";
        String coldWork = "";
        int effectiveTerms = 1;
        long now;
        boolean currentCue, pastCue, openCue, includeHistory, includeOpenLayers;
        double threshold;
        float[] qVec = new float[0];
        Set<MemoryRecord.Layer> layers = new LinkedHashSet<>();
    }

    private static final class PoolDoc {
        MemoryRecord rec;
        DocProfile prof;
        boolean rehydrated;
        double salRaw;
        double coverage;
        double coverageW;
        double lexRaw;
        double lexNorm;
        double vectorRaw;
        double vectorCos;
        double hybrid;
        double aspectCov;
        double[] aspectScores = new double[0];
        double phrase;
        double scope;
        double answerType;
        double slotState;
        double strength;
        double recency;
        double rerankRaw;
        double score;
        double sortScore;
        int rankLex, rankVec;
        boolean entityMatch;
        Map<String, Double> features = new LinkedHashMap<>();
    }

    private static final class ColdTokenPlan {
        final List<String> tokens = new ArrayList<>();
        final Map<String, Double> weights = new LinkedHashMap<>();
    }

    private static double sigmoid(double raw, int queryTerms) {
        double mid, slope;
        if (queryTerms <= 3) { mid = 5; slope = .7; }
        else if (queryTerms <= 6) { mid = 7; slope = .6; }
        else if (queryTerms <= 9) { mid = 9; slope = .5; }
        else if (queryTerms <= 15) { mid = 10; slope = .5; }
        else { mid = 12; slope = .5; }
        return 1 / (1 + Math.exp(-slope * (raw - mid)));
    }

    private static double channelWeight(String token, EngineConfig cfg) {
        if (token.startsWith("syn:")) return cfg.querySynWeight;
        if (token.startsWith("st:")) return cfg.queryStemWeight;
        if (token.startsWith("m:")) return cfg.queryMorphWeight;
        if (token.startsWith("jn:")) return cfg.queryLooseWeight;
        if (token.startsWith("s:")) return 0.25;
        return 1.0;
    }

    private QueryPlan plan(RecallQuery q, boolean spontaneous) {
        ContextSignal ctx = q.context;
        QueryPlan p = new QueryPlan();
        p.query = q.text == null ? "" : q.text.strip();
        if (p.query.isEmpty() && ctx != null) p.query = ctx.combinedText();
        p.normalizedQuery = Stage2Text.normalizeIndex(p.query, textCfg);

        for (String w : knownWorks) {
            if (!w.isBlank() && p.normalizedQuery.contains(Stage2Text.normalizeIndex(w, textCfg))) p.detectedWorks.add(w);
        }
        // If both "Title" and a longer "Title: Subtitle" occur in the query, keep only the longest matched title so the
        // scope/grounding anchors are not polluted by the shorter prefix-title (still allows querying the short title itself).
        if (p.detectedWorks.size() > 1) {
            List<String> keep = new ArrayList<>();
            for (String w : p.detectedWorks) {
                String nw = Stage2Text.normalizeIndex(w, textCfg);
                boolean subsumed = false;
                for (String v : p.detectedWorks) {
                    if (v.equals(w)) continue;
                    String nv = Stage2Text.normalizeIndex(v, textCfg);
                    if (nv.length() > nw.length() && nv.contains(nw)) { subsumed = true; break; }
                }
                if (!subsumed) keep.add(w);
            }
            p.detectedWorks.clear(); p.detectedWorks.addAll(keep);
        }
        List<String> entitiesInQuery = new ArrayList<>(p.detectedWorks);
        for (String person : knownPersons) {
            if (!person.isBlank() && p.normalizedQuery.contains(Stage2Text.normalizeIndex(person, textCfg))) entitiesInQuery.add(person);
        }

        p.explicitWork = firstNonBlank(q.work, ctx == null ? "" : ctx.work);
        p.personFilter = firstNonBlank(q.personId, ctx == null ? "" : ctx.personId);
        p.personNameFilter = firstNonBlank(q.person, ctx == null ? "" : ctx.person);
        if (cfg.enableScopeGuard && p.personFilter.isEmpty() && !p.personNameFilter.isEmpty()) {
            Set<String> ids = personIdsByName.get(Stage2Text.normalizeBase(p.personNameFilter));
            if (ids != null && ids.size() == 1) p.personFilter = ids.iterator().next();
        }
        p.coldWork = !p.explicitWork.isEmpty() ? p.explicitWork : (p.detectedWorks.size() == 1 ? p.detectedWorks.iterator().next() : "");

        p.qa = QueryAnalysis.analyze(p.query, new ArrayList<>(p.detectedWorks), new ArrayList<>(knownPersons), textCfg, cfg);
        p.qLex = Stage2Text.lexicalCounts(p.query, textCfg);
        p.qSalient = Stage2Text.salient(p.query, entitiesInQuery);
        for (String k : p.qSalient.keySet()) if (k.startsWith("counter:")) p.qCounters.add(k);
        for (String e : entitiesInQuery) {
            p.qEntityTokens.add("entity:" + Stage2Text.normalizeIndex(e, textCfg).strip());
            for (String t : Stage2Text.lexical(e, textCfg)) if (!Stage2Text.isStopword(t)) p.qEntityTokens.add(t);
        }
        int distinctBase = 0;
        for (String t : p.qLex.keySet()) {
            if (t.startsWith("st:") || t.startsWith("m:") || t.startsWith("jn:") || t.startsWith("syn:")) continue;
            distinctBase++;
        }
        p.effectiveTerms = Math.max(1, distinctBase / 2);

        String covText = p.normalizedQuery;
        for (String e : entitiesInQuery) covText = covText.replace(Stage2Text.normalizeIndex(e, textCfg), " ");
        if (ctx != null) {
            if (ctx.work != null && !ctx.work.isBlank()) covText = covText.replace(Stage2Text.normalizeIndex(ctx.work, textCfg), " ");
            if (ctx.person != null && !ctx.person.isBlank()) covText = covText.replace(Stage2Text.normalizeIndex(ctx.person, textCfg), " ");
        }
        p.qCoverage = Stage2Text.contentTokens(covText, null, textCfg);
        p.qCoverage.removeIf(t -> t.startsWith("syn:"));

        p.currentCue = p.qa.currentCue;
        p.pastCue = p.qa.pastCue;
        p.openCue = p.qa.asksOpen;
        if (q.historyMode == RecallQuery.HistoryMode.INCLUDE_HISTORY) p.includeHistory = true;
        else if (q.historyMode == RecallQuery.HistoryMode.CURRENT_ONLY) p.includeHistory = false;
        else p.includeHistory = p.pastCue && !p.currentCue;

        p.includeOpenLayers = spontaneous || q.includeOpenItems || p.openCue || p.qa.asksPrediction
                || p.qa.intent == QueryAnalysis.Intent.PREDICTION_QUERY || p.qa.intent == QueryAnalysis.Intent.OPEN_ITEM
                || p.qa.asksUncertain;
        if (!q.layers.isEmpty()) {
            p.layers.addAll(q.layers);
            p.includeOpenLayers = true;
        } else {
            for (MemoryRecord.Layer l : MemoryRecord.Layer.values()) if (l.durable()) p.layers.add(l);
            if (!p.includeOpenLayers) {
                p.layers.remove(MemoryRecord.Layer.PREDICTION);
                p.layers.remove(MemoryRecord.Layer.UNRESOLVED);
            }
        }
        p.threshold = spontaneous ? cfg.minSpontaneousScore : cfg.minRecallScore;

        if (cfg.enableVectorSearch) p.qVec = embedQuery(p.query, entitiesInQuery);

        // ordered phrase probes (adjacent content words / exact substring handled later)
        java.util.regex.Matcher wm = Pattern.compile("[a-z0-9']{2,}").matcher(p.normalizedQuery);
        String prev = null;
        while (wm.find()) {
            String w = wm.group();
            if (Stage2Text.isStopword(w) || w.length() < 3) { prev = null; continue; }
            if (prev != null) p.phraseProbes.add(prev + " " + w);
            prev = w;
        }
        return p;
    }

    private static String firstNonBlank(String a, String b) {
        if (a != null && !a.isBlank()) return a.strip();
        if (b != null && !b.isBlank()) return b.strip();
        return "";
    }

    private boolean recordScopeAllowed(MemoryRecord r, QueryPlan p) {
        if (!cfg.enableScopeGuard) return true;
        if (!p.explicitWork.isEmpty()) {
            if (!r.work.equals(p.explicitWork) && !r.work.isEmpty()) return false;
        } else if (!p.detectedWorks.isEmpty()) {
            if (!r.work.isEmpty() && !p.detectedWorks.contains(r.work)) return false;
        }
        if (!p.personFilter.isEmpty()) {
            if (!r.personId.equals(p.personFilter) && !r.personId.isEmpty()) return false;
        }
        return true;
    }

    private boolean recordStatusAllowed(MemoryRecord r, QueryPlan p) {
        if (r.status == MemoryRecord.Status.RETRACTED) return false;
        if (!p.includeHistory) {
            for (String tag : r.tags) if (tag.startsWith("conflict:")) return false;
        }
        if (r.status == MemoryRecord.Status.ACTIVE) {
            if (!p.includeHistory && r.validTo > 0 && r.validTo <= p.now) return false;
            return true;
        }
        // SUPERSEDED
        return p.includeHistory;
    }

    private long hotDf(String token) {
        long n = 0;
        Map<Long, Integer> m = lexPostings.get(token);
        if (m != null) n += m.size();
        Set<Long> s = salPostings.get(token);
        if (s != null) n += s.size();
        return n;
    }

    private ColdTokenPlan selectColdTokens(QueryPlan p, long coldN) {
        ColdTokenPlan plan = new ColdTokenPlan();
        if (p.query.isEmpty() || coldN <= 0) return plan;
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        for (String t : p.qLex.keySet()) {
            if (Stage2Text.isStopword(t)) continue;
            candidates.add(t);
        }
        if (cfg.enableSalient) {
            for (String k : p.qSalient.keySet()) {
                if (k.startsWith("num:") || k.startsWith("counter:") || k.startsWith("kata:")) candidates.add(k);
            }
        }
        if (candidates.isEmpty()) return plan;
        Map<String, ColdTokenStat> stats = store.coldTokenStats(candidates);
        long totalN = Math.max(1, hot.size() + coldN);
        List<Object[]> ranked = new ArrayList<>();
        for (String t : candidates) {
            ColdTokenStat st = stats.get(t);
            long coldDf = st == null ? 0 : st.df;
            long cf = st == null ? 0 : st.cf;
            if (cf <= 0) continue;
            long df = coldDf + hotDf(t);
            double idf = Math.log(1.0 + (totalN - df + 0.5) / (df + 0.5));
            double qWeight = idf * channelWeight(t, cfg);
            if (t.startsWith("kata:") || t.startsWith("num:") || t.startsWith("counter:")) qWeight *= 1.2;
            ranked.add(new Object[]{t, qWeight, df});
        }
        ranked.sort((a, b) -> {
            int c = Double.compare((double) b[1], (double) a[1]);
            return c != 0 ? c : String.valueOf(a[0]).compareTo(String.valueOf(b[0]));
        });
        for (Object[] r : ranked) {
            if (plan.tokens.size() >= Math.max(1, cfg.coldQueryTokenLimit)) break;
            String t = (String) r[0];
            plan.tokens.add(t);
            plan.weights.put(t, (double) r[1]);
        }
        return plan;
    }

    private static boolean keyPresent(DocProfile prof, MemoryRecord rec, String k) {
        if (prof.content.contains(k) || prof.lex.containsKey(k) || prof.salient.containsKey(k) || prof.safeKeys.contains(k)) return true;
        if (k.startsWith("entity:")) {
            String name = k.substring(7);
            if (rec.work != null && !rec.work.isEmpty() && Stage2Text.normalizeBase(rec.work).strip().equals(name)) return true;
            if (rec.person != null && !rec.person.isEmpty() && Stage2Text.normalizeBase(rec.person).strip().equals(name)) return true;
        }
        return false;
    }

    private static boolean termMatchesProfile(QueryAnalysis.Term t, DocProfile prof, MemoryRecord rec) {
        return t.matches(k -> keyPresent(prof, rec, k));
    }

    private static boolean hasNumericProfile(DocProfile prof) {
        for (String k : prof.salient.keySet()) if (k.startsWith("num:") || k.startsWith("counter:")) return true;
        for (String w : new String[]{"zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine", "ten",
                "eleven", "twelve", "thirteen", "fourteen", "fifteen", "sixteen", "seventeen", "eighteen", "nineteen", "twenty",
                "thirty", "forty", "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "thousand", "dozen",
                "double", "triple", "twice", "thrice", "half", "quarter", "several", "couple", "few", "percent"}) {
            if (prof.lex.containsKey(w)) return true;
        }
        return false;
    }

    private static double answerTypeSupport(DocProfile prof, MemoryRecord rec, QueryAnalysis qa) {
        if (qa.answerType == QueryAnalysis.AnswerType.NUMBER || qa.answerType == QueryAnalysis.AnswerType.DURATION)
            return hasNumericProfile(prof) ? 1.0 : 0.0;
        return 1.0;
    }

    private static double phraseScore(String docNorm, QueryPlan p) {
        if (p.normalizedQuery.length() >= 4 && p.normalizedQuery.length() <= 100 && docNorm.contains(p.normalizedQuery)) return 1.0;
        if (p.phraseProbes.isEmpty()) return 0.0;
        int hits = 0;
        for (String probe : p.phraseProbes) if (docNorm.contains(probe)) hits++;
        return 0.85 * hits / p.phraseProbes.size();
    }

    private static double clamp01(double v) { return Math.max(0.0, Math.min(1.0, v)); }

    private Set<String> buildCandidateKeys(MemoryRecord rec, DocProfile prof) {
        LinkedHashSet<String> keys = new LinkedHashSet<>();
        keys.addAll(prof.content);
        keys.addAll(prof.salient.keySet());
        keys.addAll(prof.safeKeys);
        for (String tok : prof.lex.keySet()) {
            keys.add(tok);
            if (tok.startsWith("st:") || tok.startsWith("m:") || tok.startsWith("jn:") || tok.startsWith("syn:") || tok.startsWith("s:")) {
                keys.add(tok);
            } else if (Stage2Text.isLatinWord(tok)) {
                keys.add(tok);
                keys.add("lex:" + tok);
                if (tok.length() >= 3) {
                    String st = PorterStemmer.stem(tok);
                    keys.add("st:" + st);
                    keys.add("lex:st:" + st);
                }
            } else {
                keys.add("lex:" + tok);
            }
        }
        addEntityCandidateKeys(keys, rec.work);
        addEntityCandidateKeys(keys, rec.person);
        return keys;
    }

    private void addEntityCandidateKeys(Set<String> keys, String name) {
        if (name == null || name.isBlank()) return;
        String norm = Stage2Text.normalizeBase(name).strip();
        if (norm.isEmpty()) return;
        keys.add("entity:" + norm);
        if (Stage2Text.isLatinWord(norm)) {
            keys.add(norm); keys.add("lex:" + norm);
            if (norm.length() >= 3) {
                String st = PorterStemmer.stem(norm);
                keys.add("st:" + st); keys.add("lex:st:" + st);
            }
        } else {
            keys.addAll(Stage2Text.contentTokens(name, null, textCfg));
            for (String t : Stage2Text.lexical(name, textCfg)) {
                if (t.startsWith("m:") || t.startsWith("jn:") || t.startsWith("st:") || t.startsWith("s:")) keys.add(t);
                else keys.add("lex:" + t);
            }
        }
    }

    private double bestClusterCoverage(List<PoolDoc> scored, List<QueryAnalysis.Term> terms, Map<String, Double> wmap, double totalW) {
        if (terms.isEmpty() || totalW <= 1e-9) return 1.0;
        double best = 0;
        Map<String, List<PoolDoc>> groups = new LinkedHashMap<>();
        for (PoolDoc d : scored) {
            String k = GroundingVerifier.sessionKeyOf(d.rec);
            k = k.isEmpty() ? "#" + d.rec.id : k;
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(d);
        }
        for (List<PoolDoc> g : groups.values()) {
            if (g.size() == 1) {
                PoolDoc d = g.get(0);
                double w = 0;
                for (QueryAnalysis.Term t : terms) if (termMatchesProfile(t, d.prof, d.rec)) w += wmap.getOrDefault(t.id(), 0.0);
                best = Math.max(best, w / totalW);
            } else {
                Set<String> union = new LinkedHashSet<>();
                double memberSum = 0;
                for (PoolDoc d : g) {
                    double w = 0;
                    for (QueryAnalysis.Term t : terms) if (termMatchesProfile(t, d.prof, d.rec)) { w += wmap.getOrDefault(t.id(), 0.0); union.add(t.id()); }
                    if (w / totalW >= 0.2) memberSum++;
                }
                if (memberSum >= 2) {
                    double uw = 0; for (String id : union) uw += wmap.getOrDefault(id, 0.0);
                    best = Math.max(best, uw / totalW);
                }
            }
        }
        return best;
    }

    private List<PoolDoc> selectDiverse(List<PoolDoc> scored, int limit, QueryPlan p, GroundingVerifier.Decision gd) {
        if (limit <= 0 || scored.isEmpty()) return new ArrayList<>();
        boolean anySession = false;
        for (PoolDoc d : scored) if (!GroundingVerifier.sessionKeyOf(d.rec).isEmpty()) { anySession = true; break; }
        boolean multi = p.qa.multiSessionIntent || p.qa.intent == QueryAnalysis.Intent.COUNT;
        if (!anySession || cfg.enableSessionDiversity == false
                || (!multi && p.qa.alternatives.size() < 2)) {
            // Single-fact queries want the globally best evidence; imposing a per-session quota would push
            // relevant turns out of top-K and only adds noise. Diversity is reserved for multi-session,
            // aggregation/count and explicit alternative questions.
            return new ArrayList<>(scored.subList(0, Math.min(limit, scored.size())));
        }
        int maxPer = Math.max(1, multi ? cfg.maxPerSessionMulti : cfg.maxPerSessionSingle);
        LinkedHashMap<String, List<PoolDoc>> groups = new LinkedHashMap<>();
        for (PoolDoc d : scored) {
            String k = GroundingVerifier.sessionKeyOf(d.rec);
            if (k.isEmpty()) k = "#" + d.rec.id;
            groups.computeIfAbsent(k, x -> new ArrayList<>()).add(d);
        }
        if (groups.size() <= 1) return new ArrayList<>(scored.subList(0, Math.min(limit, scored.size())));
        LinkedHashSet<Long> selected = new LinkedHashSet<>();
        Map<String, Integer> used = new LinkedHashMap<>();
        // 1) aspect representatives for decomposed questions
        if (p.qa.alternatives.size() >= 2) {
            for (int a = 0; a < p.qa.alternatives.size(); a++) {
                PoolDoc best = null; double bestS = 0;
                for (PoolDoc d : scored) {
                    if (a < d.aspectScores.length && d.aspectScores[a] > bestS) { bestS = d.aspectScores[a]; best = d; }
                }
                if (best != null && bestS > 0 && selected.size() < limit && selected.add(best.rec.id)) {
                    String k = GroundingVerifier.sessionKeyOf(best.rec); if (k.isEmpty()) k = "#" + best.rec.id;
                    used.merge(k, 1, Integer::sum);
                }
            }
        }
        List<String> sessionOrder = new ArrayList<>(groups.keySet());
        // groups already ordered by their first (best) document because scored is sorted
        if (multi) {
            int target = Math.min(limit, Math.max(2, Math.min(limit, cfg.diversitySessionTarget)));
            // first pass: one best turn per session, up to target distinct sessions
            int put = 0;
            for (String k : sessionOrder) {
                if (put >= target || selected.size() >= limit) break;
                List<PoolDoc> g = groups.get(k);
                for (PoolDoc d : g) {
                    if (selected.add(d.rec.id)) { used.merge(k, 1, Integer::sum); put++; break; }
                }
            }
            // subsequent passes: round-robin additional turns up to maxPer session
            boolean progress = true;
            while (selected.size() < limit && progress) {
                progress = false;
                for (String k : sessionOrder) {
                    if (selected.size() >= limit) break;
                    if (used.getOrDefault(k, 0) >= maxPer) continue;
                    for (PoolDoc d : groups.get(k)) {
                        if (selected.add(d.rec.id)) { used.merge(k, 1, Integer::sum); progress = true; break; }
                    }
                }
            }
        } else {
            // Round-robin passes: keep the globally best evidence first (one per session), then allow additional
            // turns up to maxPerSessionSingle. This preserves relevance ordering (unlike filling one session's
            // quota before moving on) while still preventing one session from crowding out all other sessions.
            boolean progress = true;
            while (selected.size() < limit && progress) {
                progress = false;
                for (String k : sessionOrder) {
                    if (selected.size() >= limit) break;
                    if (used.getOrDefault(k, 0) >= maxPer) continue;
                    for (PoolDoc d : groups.get(k)) {
                        if (selected.add(d.rec.id)) { used.merge(k, 1, Integer::sum); progress = true; break; }
                    }
                }
            }
        }
        // fill remaining if caps left empty slots
        if (selected.size() < limit) {
            for (PoolDoc d : scored) {
                if (selected.size() >= limit) break;
                selected.add(d.rec.id);
            }
        }
        List<PoolDoc> out = new ArrayList<>();
        for (PoolDoc d : scored) if (selected.contains(d.rec.id)) { out.add(d); if (out.size() >= limit) break; }
        return out;
    }

    public synchronized RecallResult recall(String query, long now) {
        return recall(RecallQuery.of(query, now).allowBrowse(true));
    }

    public synchronized RecallResult recall(RecallQuery q) {
        return recallInternal(q == null ? RecallQuery.of("", System.currentTimeMillis()) : q, false);
    }

    private boolean hitEligible(PoolDoc d, QueryPlan p, long now) {
        MemoryRecord r = d.rec;
        if (r.status == MemoryRecord.Status.RETRACTED) return false;
        if (!p.includeHistory) for (String tag : r.tags) if (tag.startsWith("conflict:")) return false;
        boolean uncertainAllowed = p.qa.asksUncertain || p.qa.asksPrediction || p.qa.intent == QueryAnalysis.Intent.PREDICTION_QUERY
                || p.qa.intent == QueryAnalysis.Intent.OPEN_ITEM || p.qa.intent == QueryAnalysis.Intent.ASSISTANT_CONTENT || p.qa.assistantContentCue;
        if (!uncertainAllowed && r.confidence < cfg.groundingLowConfidence) return false;
        if (!p.qa.pastCue && r.status == MemoryRecord.Status.ACTIVE && r.validTo > 0 && r.validTo <= now) return false;
        if ((p.qa.userSubject || p.qa.intent == QueryAnalysis.Intent.PREFERENCE) && r.provenance == MemoryRecord.Provenance.AI_INFERRED && !uncertainAllowed) return false;
        if (!p.qa.subjectNames.isEmpty() && r.person != null && !r.person.isBlank()) {
            boolean sm = false;
            String rp = Stage2Text.normalizeBase(r.person);
            for (String s : p.qa.subjectNames) {
                String ns = Stage2Text.normalizeBase(s);
                if ((!rp.isEmpty() && (rp.equals(ns) || rp.contains(ns))) || d.prof.normText.contains(ns)) { sm = true; break; }
            }
            if (!sm) return false;
        }
        if (p.qa.intent == QueryAnalysis.Intent.PREFERENCE) return true;
        boolean anyHard = false, allHard = true;
        int hardCount = 0;
        for (QueryAnalysis.Term t : p.qa.terms) if (t.hard) {
            hardCount++;
            if (termMatchesProfile(t, d.prof, r)) anyHard = true; else allHard = false;
        }
        double floor = Math.min(0.5, Math.max(0.19, cfg.groundingMinSoftCoverage * 0.68));
        if (p.qa.multiSessionIntent || p.qa.alternatives.size() > 1) {
            return d.coverageW >= floor || anyHard;
        }
        if (hardCount > 0 && !allHard) return false;
        return d.coverageW >= floor || anyHard;
    }

    private RecallResult recallInternal(RecallQuery q, boolean spontaneousCall) {
        long start = System.nanoTime();
        long now = q.now > 0 ? q.now : (q.context != null && q.context.now > 0 ? q.context.now : System.currentTimeMillis());
        if (q.now <= 0) q.now = now;
        QueryPlan p = plan(q, spontaneousCall || q.spontaneous);
        p.now = now;
        int limit = q.limit > 0 ? q.limit : cfg.defaultRecallLimit;
        RecallResult result = new RecallResult();
        result.query = p.query;
        result.spontaneous = spontaneousCall || q.spontaneous;
        result.intent = p.qa.intent.name();

        boolean browse = p.query.isEmpty();
        if (browse && !q.allowBrowse) {
            result.abstained = true; result.abstainReason = "empty_query";
            return finishSearch(result, start);
        }

        // ---- pool: hot tier
        long hp0 = System.nanoTime();
        LinkedHashMap<Long, PoolDoc> pool = new LinkedHashMap<>();
        for (MemoryRecord r : hot.values()) {
            if (tombstones.contains(r.id)) continue;
            if (!p.layers.contains(r.layer)) continue;
            if (!recordStatusAllowed(r, p)) continue;
            if (!recordScopeAllowed(r, p)) continue;
            DocProfile prof = profiles.get(r.id);
            if (prof == null) continue;
            PoolDoc d = new PoolDoc(); d.rec = r; d.prof = prof; d.rehydrated = false;
            pool.put(r.id, d);
        }
        hotPoolNanos += System.nanoTime() - hp0;

        // ---- pool: cold tier candidates via compressed chunk postings + chunk centroid vectors
        int coldRehydrated = 0;
        if (cfg.enableRehydration && !browse && store.countCold() > 0) {
            long coldN = store.countCold();
            long ct0 = System.nanoTime();
            ColdTokenPlan tp = selectColdTokens(p, coldN);
            coldTokenNanos += System.nanoTime() - ct0;

            LinkedHashSet<Integer> lexChunks = new LinkedHashSet<>();
            if (!tp.tokens.isEmpty()) {
                long cs0 = System.nanoTime();
                List<ColdChunkHit> hits = store.searchColdChunks(tp.tokens, tp.weights,
                        Math.max(16, Math.max(cfg.coldLexChunkLimit, cfg.coldMaxChunks) * 4));
                coldSqlNanos += System.nanoTime() - cs0;
                for (ColdChunkHit h : hits) {
                    if (!chunkScopeAllowed(h.chunkId, p)) continue;
                    lexChunks.add(h.chunkId);
                    if (lexChunks.size() >= cfg.coldLexChunkLimit) break;
                }
            }
            result.lexicalChunksSelected = lexChunks.size();
            lexicalChunksSelectedTotal += lexChunks.size();

            LinkedHashSet<Integer> vecChunks = new LinkedHashSet<>();
            if (cfg.enableVectorSearch && p.qVec != null && p.qVec.length > 0 && !chunkVectors.isEmpty()) {
                List<Object[]> scoredVec = new ArrayList<>();
                for (Map.Entry<Integer, float[]> e : chunkVectors.entrySet()) {
                    if (!chunkScopeAllowed(e.getKey(), p)) continue;
                    float[] cv = e.getValue();
                    if (cv == null || cv.length != p.qVec.length) continue;
                    double cos = Stage2Text.cosine(p.qVec, cv);
                    if (cos > 0.015) scoredVec.add(new Object[]{e.getKey(), cos});
                }
                scoredVec.sort((a, b) -> {
                    int c = Double.compare((double) b[1], (double) a[1]);
                    return c != 0 ? c : Integer.compare((int) a[0], (int) b[0]);
                });
                for (Object[] e : scoredVec) {
                    if (vecChunks.size() >= cfg.coldVectorChunkLimit) break;
                    vecChunks.add((Integer) e[0]);
                }
            }
            result.vectorChunksSelected = vecChunks.size();
            vectorChunksSelectedTotal += vecChunks.size();

            LinkedHashSet<Integer> union = new LinkedHashSet<>(lexChunks);
            int maxChunks = Math.max(cfg.coldMaxChunks, Math.max(cfg.coldLexChunkLimit, cfg.coldVectorChunkLimit));
            for (Integer cid : vecChunks) {
                if (union.size() >= maxChunks) break;
                union.add(cid);
            }

            long ch0 = System.nanoTime();
            for (Integer cid : union) {
                if (tombstones.contains(cid)) continue;
                ChunkEntry e = loadChunkEntry(cid);
                for (Map.Entry<Long, MemoryRecord> re : e.records.entrySet()) {
                    long id = re.getKey();
                    if (pool.containsKey(id) || tombstones.contains(id)) continue;
                    MemoryRecord r = re.getValue();
                    if (!p.layers.contains(r.layer)) continue;
                    if (!recordStatusAllowed(r, p)) continue;
                    if (!recordScopeAllowed(r, p)) continue;
                    DocProfile prof = e.profiles.get(id);
                    if (prof == null) { prof = buildProfile(r); e.profiles.put(id, prof); }
                    PoolDoc d = new PoolDoc(); d.rec = r; d.prof = prof; d.rehydrated = true;
                    pool.put(id, d);
                    coldRehydrated++;
                }
            }
            coldHydrateNanos += System.nanoTime() - ch0;
        }
        result.coldCandidates = coldRehydrated;
        result.poolSize = pool.size();

        // ---- browse path (no query text)
        if (browse) {
            List<PoolDoc> docs = new ArrayList<>(pool.values());
            for (PoolDoc d : docs) {
                d.score = retentionScore(d.rec, now) + 0.15 * (d.rec.status == MemoryRecord.Status.ACTIVE ? 1 : 0);
                d.sortScore = d.score;
            }
            docs.sort(Comparator.comparingDouble((PoolDoc d) -> -d.sortScore).thenComparingLong(d -> -d.rec.id));
            for (int i = 0; i < Math.min(limit, docs.size()); i++) result.hits.add(toHit(docs.get(i), "browse"));
            return finishSearch(result, start);
        }

        // ---- scoring
        long sc0 = System.nanoTime();
        List<PoolDoc> docs = new ArrayList<>(pool.values());
        if (docs.isEmpty()) {
            result.abstained = cfg.enableAbstention;
            result.abstainReason = cfg.enableAbstention ? "no_matching_memory" : "no_candidates";
            return finishSearch(result, start);
        }
        int n = docs.size();
        long sumLen = 0;
        for (PoolDoc d : docs) sumLen += d.prof.lexLength;
        double avgdl = Math.max(1e-9, (double) sumLen / n);
        long coldNTotal = store.countCold();
        long totalN = Math.max(1, hot.size() + coldNTotal);

        Map<String, ColdTokenStat> coldStats = coldNTotal > 0 ? store.coldTokenStats(p.qLex.keySet()) : Map.of();
        Map<String, Double> idf = new HashMap<>();
        for (String t : p.qLex.keySet()) {
            ColdTokenStat cs = coldStats.get(t);
            long df = (cs == null ? 0 : cs.df) + hotDf(t);
            idf.put(t, Math.log(1.0 + (totalN - df + 0.5) / (df + 0.5)));
        }
        double k1 = 1.2, b = 0.75;
        double maxRaw = 0;
        for (PoolDoc d : docs) {
            long len = Math.max(1, d.prof.lexLength);
            double raw = 0;
            for (Map.Entry<String, Integer> qe : p.qLex.entrySet()) {
                String t = qe.getKey();
                if (Stage2Text.isStopword(t)) continue;
                Integer tf = d.prof.lex.get(t);
                if (tf == null || tf <= 0) continue;
                double idfT = idf.getOrDefault(t, 0.0);
                double qw = channelWeight(t, cfg) * (1.0 + Math.log(qe.getValue()));
                raw += idfT * qw * (tf * (k1 + 1)) / (tf + k1 * (1 - b + b * len / avgdl));
            }
            d.lexRaw = raw;
            if (raw > maxRaw) maxRaw = raw;
            d.vectorRaw = (cfg.enableVectorSearch && p.qVec.length > 0 && d.prof.vec.length == p.qVec.length)
                    ? Stage2Text.cosine(p.qVec, d.prof.vec) : 0.0;
        }

        // ranks for RRF
        List<Integer> order = new ArrayList<>(n);
        for (int i = 0; i < n; i++) order.add(i);
        order.sort((a, b2) -> {
            int c = Double.compare(docs.get(b2).lexRaw, docs.get(a).lexRaw);
            return c != 0 ? c : Long.compare(docs.get(b2).rec.id, docs.get(a).rec.id);
        });
        for (int i = 0; i < n; i++) docs.get(order.get(i)).rankLex = i + 1;
        order.sort((a, b2) -> {
            int c = Double.compare(docs.get(b2).vectorRaw, docs.get(a).vectorRaw);
            return c != 0 ? c : Long.compare(docs.get(b2).rec.id, docs.get(a).rec.id);
        });
        for (int i = 0; i < n; i++) docs.get(order.get(i)).rankVec = i + 1;

        String fusion = cfg.enableVectorSearch ? cfg.fusionMode : "bm25";
        double maxRrf = cfg.rrfBm25Weight / (cfg.rrfK + 1) + (cfg.enableVectorSearch ? cfg.rrfVectorWeight / (cfg.rrfK + 1) : 0);
        for (PoolDoc d : docs) {
            double lexNorm = d.lexRaw > 0 ? 0.5 * sigmoid(d.lexRaw, p.effectiveTerms) + 0.5 * d.lexRaw / Math.max(1e-9, maxRaw) : 0;
            d.lexNorm = lexNorm;
            d.vectorCos = clamp01(d.vectorRaw);
            switch (fusion) {
                case "vector" -> d.hybrid = d.vectorCos;
                case "convex" -> d.hybrid = (1 - cfg.vectorWeight) * lexNorm + cfg.vectorWeight * d.vectorCos;
                case "rrf" -> {
                    double r = cfg.rrfBm25Weight / (cfg.rrfK + d.rankLex);
                    if (cfg.enableVectorSearch) r += cfg.rrfVectorWeight / (cfg.rrfK + d.rankVec);
                    d.hybrid = maxRrf > 0 ? r / maxRrf : 0;
                }
                default -> d.hybrid = lexNorm;
            }
        }

        // QA term weights over the candidate pool (used by lightweight coverage features)
        Set<QueryAnalysis.Term> qaAllTerms = new LinkedHashSet<>(p.qa.terms);
        for (QueryAnalysis.Alternative a : p.qa.alternatives) qaAllTerms.addAll(a.terms);
        Map<String, Double> qaWeights = new LinkedHashMap<>();
        double qaTotalW = 0;
        for (QueryAnalysis.Term t : qaAllTerms) {
            int df = 0;
            for (PoolDoc d : docs) if (termMatchesProfile(t, d.prof, d.rec)) df++;
            double idfT = Math.log(1.0 + (n - df + 0.5) / (df + 0.5));
            double w = Math.max(0.05, idfT) * Math.max(0.1, t.channelWeight);
            qaWeights.put(t.id(), w);
        }
        for (QueryAnalysis.Term t : p.qa.terms) qaTotalW += qaWeights.getOrDefault(t.id(), 0.0);
        double qaAltTotalW = 0;
        for (QueryAnalysis.Alternative a : p.qa.alternatives) for (QueryAnalysis.Term t : a.terms) qaAltTotalW += qaWeights.getOrDefault(t.id(), 0.0);

        List<PoolDoc> scored = new ArrayList<>(n);
        for (PoolDoc d : docs) {
            MemoryRecord r = d.rec;
            DocProfile prof = d.prof;
            if (cfg.enableCounterConstraint && !p.qCounters.isEmpty()) {
                boolean ok = false;
                for (String c : p.qCounters) if (prof.counters.contains(c)) { ok = true; break; }
                if (!ok) continue;
            }
            double coverageW;
            if (qaTotalW > 1e-9) {
                double mw = 0;
                for (QueryAnalysis.Term t : p.qa.terms) if (termMatchesProfile(t, prof, r)) mw += qaWeights.getOrDefault(t.id(), 0.0);
                coverageW = mw / qaTotalW;
            } else coverageW = 0.5;
            double coverage = coverageW;
            // decomposition alternatives (aspects)
            double aspect = coverageW;
            if (p.qa.alternatives.size() >= 2 && qaAltTotalW > 1e-9) {
                d.aspectScores = new double[p.qa.alternatives.size()];
                double bestAlt = 0;
                for (int a = 0; a < p.qa.alternatives.size(); a++) {
                    QueryAnalysis.Alternative alt = p.qa.alternatives.get(a);
                    double awSum = 0, awMatch = 0;
                    for (QueryAnalysis.Term t : alt.terms) {
                        double w = qaWeights.getOrDefault(t.id(), 0.0);
                        awSum += w;
                        if (termMatchesProfile(t, prof, r)) awMatch += w;
                    }
                    double ac = awSum > 1e-9 ? awMatch / awSum : 0;
                    d.aspectScores[a] = ac;
                    if (ac > bestAlt) bestAlt = ac;
                }
                aspect = bestAlt;
            }
            boolean legacyGateDrop = false;
            if (cfg.enableCoverageGate && cfg.enableAbstention && !p.qCoverage.isEmpty()) {
                int matched = 0;
                for (String t : p.qCoverage) if (prof.content.contains(t) || prof.salient.containsKey(t)) matched++;
                int need = p.qCoverage.size() >= 4 ? Math.max(2, (int) Math.ceil(p.qCoverage.size() * cfg.minCoverageGate)) : 1;
                if (cfg.minCoverageQueryTokens > 0 && p.qCoverage.size() >= cfg.minCoverageQueryTokens && matched < need) legacyGateDrop = true;
                coverage = (double) matched / p.qCoverage.size();
            }
            if (legacyGateDrop) continue;

            double raw = d.lexRaw;
            double lex = d.lexNorm;
            double salRaw = 0;
            if (cfg.enableSalient) {
                for (Map.Entry<String, Double> e : p.qSalient.entrySet()) {
                    String key = e.getKey();
                    if (key.startsWith("raw:") || key.startsWith("entity:") || key.startsWith("lex:")) continue;
                    if (prof.salient.containsKey(key) || prof.content.contains(key)) salRaw += e.getValue();
                }
            }
            double sal = Math.min(1.0, salRaw / 4.0);
            d.salRaw = salRaw; d.coverage = coverage; d.coverageW = coverageW; d.aspectCov = aspect;

            boolean entityMatch = false;
            for (String et : p.qEntityTokens) {
                if (prof.salient.containsKey(et) || prof.content.contains(et) || prof.lex.containsKey(et)) { entityMatch = true; break; }
            }
            d.entityMatch = entityMatch;

            boolean workMatch = !r.work.isEmpty() && (r.work.equals(p.explicitWork) || p.detectedWorks.contains(r.work));
            boolean personIdMatch = !p.personFilter.isEmpty() && r.personId.equals(p.personFilter);
            boolean personNameMatch = !p.personNameFilter.isEmpty() && r.person.equals(p.personNameFilter);
            boolean subjectMatch = false;
            if (!p.qa.subjectNames.isEmpty()) {
                String rp = Stage2Text.normalizeBase(r.person);
                for (String s : p.qa.subjectNames) {
                    String ns = Stage2Text.normalizeBase(s);
                    if ((!rp.isEmpty() && rp.equals(ns)) || prof.normText.contains(ns)) { subjectMatch = true; break; }
                }
            }
            double scope;
            if (workMatch || personIdMatch) scope = 1.0;
            else if (personNameMatch || subjectMatch) scope = 0.75;
            else if (!p.qa.subjectNames.isEmpty() && !r.person.isEmpty() && !subjectMatch) scope = 0.0;
            else if (entityMatch) scope = 0.45;
            else scope = 0.2;
            d.scope = scope;

            d.phrase = phraseScore(prof.normText, p);
            d.answerType = answerTypeSupport(prof, r, p.qa);

            double slotState = 0.25;
            if (!r.slotKey.isEmpty()) {
                if (p.currentCue && r.status == MemoryRecord.Status.ACTIVE && (r.validTo == 0 || r.validTo > now)) slotState += 0.45;
                if (p.pastCue && (r.status == MemoryRecord.Status.SUPERSEDED || (r.validTo > 0 && r.validTo <= now))) slotState += 0.45;
            }
            if (prof.updateCue) slotState += 0.15;
            if (p.currentCue && r.status == MemoryRecord.Status.ACTIVE && !r.slotKey.isEmpty()) slotState += 0.1;
            d.slotState = clamp01(slotState);

            double repNorm = Math.min(1.0, Math.log1p(Math.max(0, r.repeatCount - 1)) / Math.log1p(8));
            double strength = 0.40 * r.importance / 100.0 + 0.25 * r.confidence / 100.0 + 0.18 * r.emotion / 100.0 + 0.17 * repNorm;
            if (cfg.enableProvenanceBoost) {
                if (r.provenance.userAttributed()) strength += 0.05;
                else if (r.provenance == MemoryRecord.Provenance.AI_INFERRED) strength -= 0.15;
                else strength += 0.02;
            }
            d.strength = clamp01(strength);

            long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
            double ageDays = Math.max(0, (now - at) / (double) DAY_MS);
            double halfLife = p.currentCue ? 180.0 : Math.max(1.0, cfg.recencyHalfLifeDays);
            d.recency = clamp01(Math.pow(0.5, ageDays / halfLife));

            Map<String, Double> f = d.features;
            f.put("hybrid", d.hybrid);
            f.put("bm25", lex);
            f.put("vector", d.vectorCos);
            f.put("coverage", clamp01(d.coverageW));
            f.put("salient", sal);
            f.put("strength", d.strength);
            f.put("recency", d.recency);
            f.put("scope", d.scope);
            f.put("phrase", d.phrase);
            f.put("aspect", clamp01(d.aspectCov));
            f.put("answer_type", d.answerType);
            f.put("slot_state", d.slotState);

            if (cfg.enableReranker) {
                d.rerankRaw = reranker.score(f);
                d.score = LightweightReranker.sigmoid(d.rerankRaw);
                d.sortScore = d.score;
            } else {
                d.rerankRaw = 0;
                d.score = d.hybrid;
                d.sortScore = d.hybrid;
            }
            scored.add(d);
        }
        scoreNanos += System.nanoTime() - sc0;

        scored.sort((a, b2) -> {
            int c = Double.compare(b2.sortScore, a.sortScore);
            if (c != 0) return c;
            long ea = a.rec.eventAt > 0 ? a.rec.eventAt : a.rec.createdAt;
            long eb = b2.rec.eventAt > 0 ? b2.rec.eventAt : b2.rec.createdAt;
            c = Long.compare(eb, ea);
            return c != 0 ? c : Long.compare(b2.rec.id, a.rec.id);
        });
        if (scored.isEmpty()) {
            result.abstained = cfg.enableAbstention;
            result.abstainReason = cfg.enableAbstention ? "no_matching_memory" : "no_candidates";
            return finishSearch(result, start);
        }

        // ---- grounding / answerability verification (separate from retrieval relevance)
        if (cfg.enableGrounding && cfg.enableAbstention) {
            long g0 = System.nanoTime();
            int gp = Math.min(scored.size(), Math.max(cfg.groundingPool, limit * 3));
            List<GroundingVerifier.Candidate> gcs = new ArrayList<>(gp);
            for (int i = 0; i < gp; i++) {
                PoolDoc d = scored.get(i);
                gcs.add(GroundingVerifier.candidate(d.rec, buildCandidateKeys(d.rec, d.prof), d.sortScore, textCfg));
            }
            GroundingVerifier.Context ctx = new GroundingVerifier.Context();
            ctx.cfg = cfg; ctx.tc = textCfg; ctx.now = now; ctx.explicitWork = p.explicitWork; ctx.explicitPersonId = p.personFilter;
            ctx.personIdsByName = personIdsByName; ctx.spontaneous = result.spontaneous;
            GroundingVerifier.Decision gd = GroundingVerifier.verify(p.qa, gcs, ctx);
            groundingNanos += System.nanoTime() - g0;
            result.groundingReason = gd.reason;
            result.groundingCoverage = gd.coverage;
            result.groundingBestSingle = gd.bestSingleCoverage;
            result.groundingUnion = gd.unionCoverage;
            result.groundingSupportCount = gd.supportCount;
            if (gd.abstain) {
                result.abstained = true;
                result.abstainReason = "grounding:" + gd.reason;
                groundingAbstentions++;
                return finishSearch(result, start);
            }
        } else if (cfg.enableAbstention) {
            if (scored.get(0).score < p.threshold) {
                result.abstained = true;
                result.abstainReason = "low_relevance";
                return finishSearch(result, start);
            }
        }

        List<PoolDoc> eligible = new ArrayList<>();
        for (PoolDoc d : scored) if (hitEligible(d, p, now)) eligible.add(d);
        if (eligible.isEmpty()) eligible = scored;
        List<PoolDoc> selected = selectDiverse(eligible, Math.min(limit, eligible.size()), p, null);
        for (PoolDoc d : selected) result.hits.add(toHit(d, d.rehydrated ? "rehydrated" : "hot"));
        if (!result.hits.isEmpty()) result.bestScore = result.hits.get(0).score;
        return finishSearch(result, start);
    }

    private RecallHit toHit(PoolDoc d, String reason) {
        RecallHit h = new RecallHit(d.rec, d.score);
        h.rehydrated = d.rehydrated; h.lexical = d.lexNorm; h.salient = Math.min(1.0, d.salRaw / 4.0);
        h.coverage = d.coverage; h.vector = d.vectorCos; h.hybrid = d.hybrid; h.aspectCoverage = d.aspectCov;
        h.rerank = d.rerankRaw; h.features = new LinkedHashMap<>(d.features); h.reason = reason;
        return h;
    }

    private RecallResult finishSearch(RecallResult result, long start) {
        long elapsed = System.nanoTime() - start;
        result.latencyNanos = elapsed;
        lastSearchNanos = elapsed; maxSearchNanos = Math.max(maxSearchNanos, elapsed); searches++;
        if (result.abstained) abstentions++;
        for (RecallHit h : result.hits) if (h.rehydrated) coldRehydrations++;
        return result;
    }

    // ------------------------------------------------------------------ spontaneous recall / mention control

    private void ensureSession(String key) {
        String k = key == null || key.isBlank() ? "default" : key;
        if (!k.equals(sessionKey)) {
            sessionKey = k; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
        }
    }

    private boolean mentionedRecently(String key, long now) {
        long[] m = store.getMention(key);
        if (m == null || m[0] <= 0) return false;
        return m[0] > now || now - m[0] < cfg.mentionCooldownMs;
    }

    private void recordMention(String key, long now) {
        long[] m = store.getMention(key);
        store.putMention(key, now, m == null ? 1 : (int) m[1] + 1);
    }

    /** Clears persisted mention cooldowns and session budgets (admin/test helper; does not touch memories). */
    public synchronized void resetMentionLedger() {
        store.clearMentions();
        spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
    }

    public synchronized RecallResult spontaneous(ContextSignal ctx, int limit) {
        if (ctx == null) ctx = ContextSignal.at(System.currentTimeMillis());
        long now = ctx.now > 0 ? ctx.now : System.currentTimeMillis();
        ensureSession(ctx.sessionKey);
        spontaneousCalls++;
        long start = System.nanoTime();
        RecallResult out = new RecallResult();
        out.spontaneous = true;
        out.query = ctx.combinedText();
        if (cfg.enableMentionControl) {
            if (spontaneousInSession >= cfg.maxSpontaneousPerSession) {
                out.abstained = true; out.abstainReason = "session_mention_budget";
                out.latencyNanos = System.nanoTime() - start; return finishSpontaneous(out, start);
            }
            if (lastSpontaneousAt != Long.MIN_VALUE && now - lastSpontaneousAt < cfg.spontaneousGapMs) {
                out.abstained = true; out.abstainReason = "spontaneous_gap";
                out.latencyNanos = System.nanoTime() - start; return finishSpontaneous(out, start);
            }
        }
        if (out.query.isBlank()) {
            out.abstained = true; out.abstainReason = "no_context";
            out.latencyNanos = System.nanoTime() - start; return finishSpontaneous(out, start);
        }
        RecallQuery q = RecallQuery.of(out.query, now).context(ctx).limit(limit > 0 ? limit : 2).spontaneous(true)
                .includeOpenItems(true);
        RecallResult r = recallInternal(q, true);
        out.poolSize = r.poolSize; out.coldCandidates = r.coldCandidates; out.rehydratedCount = r.rehydratedCount;
        if (r.abstained) {
            out.abstained = true; out.abstainReason = r.abstainReason;
            out.latencyNanos = System.nanoTime() - start;
            return finishSpontaneous(out, start);
        }
        int remaining = cfg.enableMentionControl ? Math.max(0, cfg.maxSpontaneousPerSession - spontaneousInSession) : r.hits.size();
        for (RecallHit h : r.hits) {
            if (out.hits.size() >= remaining) break;
            if (cfg.enableMentionControl && mentionedRecently("mem:" + h.record.id, now)) continue;
            out.hits.add(h);
        }
        if (out.hits.isEmpty()) {
            out.abstained = true; out.abstainReason = "recently_mentioned";
            out.latencyNanos = System.nanoTime() - start;
            return finishSpontaneous(out, start);
        }
        if (cfg.enableMentionControl) {
            for (RecallHit h : out.hits) {
                recordMention("mem:" + h.record.id, now);
                if (!h.record.slotKey.isEmpty()) recordMention("slot:" + h.record.slotKey, now);
            }
            spontaneousInSession += out.hits.size();
            lastSpontaneousAt = now;
        }
        out.latencyNanos = System.nanoTime() - start;
        return finishSpontaneous(out, start);
    }

    private RecallResult finishSpontaneous(RecallResult out, long start) {
        long elapsed = System.nanoTime() - start;
        out.latencyNanos = elapsed;
        lastSearchNanos = elapsed; maxSearchNanos = Math.max(maxSearchNanos, elapsed);
        if (out.abstained) abstentions++;
        for (RecallHit h : out.hits) if (h.rehydrated) coldRehydrations++;
        return out;
    }

    // ------------------------------------------------------------------ relationship & topic candidates

    public synchronized RelationshipProfile relationship(long now) {
        if (now <= 0) now = System.currentTimeMillis();
        RelationshipProfile p = new RelationshipProfile();
        p.now = now;
        // current slots
        for (Map.Entry<String, Long> e : new LinkedHashMap<>(slots).entrySet()) {
            MemoryRecord r = findRecord(e.getValue());
            if (r == null || r.status != MemoryRecord.Status.ACTIVE || !r.isCurrent(now)) continue;
            p.currentSlots.put(e.getKey(), r);
        }
        // preference views (with slot history from hot and cold tiers)
        Map<String, List<MemoryRecord>> slotHistories = new HashMap<>();
        for (MemoryRecord r : hot.values()) if (!r.slotKey.isEmpty()) slotHistories.computeIfAbsent(r.slotKey, k -> new ArrayList<>()).add(r);
        for (ColdMeta cm : store.allColdMeta()) {
            if (cm.slotKey.isEmpty()) continue;
            List<MemoryRecord> list = slotHistories.get(cm.slotKey);
            if (list != null && list.stream().anyMatch(x -> x.id == cm.id)) continue;
            MemoryRecord r = loadChunk(cm.chunkId).get(cm.id);
            if (r != null && !r.slotKey.isEmpty()) {
                List<MemoryRecord> l = slotHistories.computeIfAbsent(r.slotKey, k -> new ArrayList<>());
                if (l.stream().noneMatch(x -> x.id == r.id)) l.add(r);
            }
        }
        for (Map.Entry<String, List<MemoryRecord>> e : slotHistories.entrySet()) {
            if (!e.getKey().startsWith("pref:")) continue;
            List<MemoryRecord> hist = e.getValue();
            hist.sort(Comparator.comparingLong((MemoryRecord r) -> r.validFrom).thenComparingLong(r -> r.id));
            MemoryRecord cur = null;
            for (MemoryRecord r : hist) if (r.status == MemoryRecord.Status.ACTIVE && r.isCurrent(now)) cur = r;
            if (cur == null) continue;
            RelationshipProfile.PreferenceView v = new RelationshipProfile.PreferenceView();
            v.slotKey = e.getKey(); v.topic = e.getKey().substring("pref:".length());
            v.current = cur; v.liked = "like".equals(cur.slotValue); v.confirmed = cur.provenance.userAttributed();
            v.history = hist;
            Set<String> values = new HashSet<>();
            for (MemoryRecord r : hist) values.add(r.slotValue);
            v.changed = values.size() > 1;
            p.preferences.add(v);
        }
        p.preferences.sort(Comparator.comparing(v -> v.slotKey));

        // open / resolved / shared items from hot tier (+ cold metadata for works)
        for (MemoryRecord r : hot.values()) {
            if (r.status == MemoryRecord.Status.RETRACTED) continue;
            switch (r.layer) {
                case UNRESOLVED -> {
                    if ("OPEN".equals(r.outcome) && r.status == MemoryRecord.Status.ACTIVE) {
                        p.openItems.add(r);
                        if (r.tags.contains("promise")) p.openPromises.add(r);
                        else if (r.tags.contains("goal")) p.openGoals.add(r);
                    }
                }
                case PREDICTION -> {
                    if (r.status != MemoryRecord.Status.ACTIVE) break;
                    if ("OPEN".equals(r.outcome)) p.openPredictions.add(r);
                    else if ("CORRECT".equals(r.outcome) || "INCORRECT".equals(r.outcome)) {
                        p.resolvedPredictions.add(r);
                        if ("CORRECT".equals(r.outcome)) p.predictionsCorrect++; else p.predictionsIncorrect++;
                    }
                }
                case SHARED_EXPERIENCE, EMOTIONAL -> {
                    if (r.status != MemoryRecord.Status.ACTIVE) break;
                    p.milestones.add(r);
                    if ("FULFILLED".equals(r.outcome) || r.tags.contains("success")) p.sharedSuccesses.add(r);
                    else if ("FAILED".equals(r.outcome) || r.tags.contains("failure")) p.sharedFailures.add(r);
                }
                default -> {}
            }
        }
        p.milestones.sort(Comparator.comparingInt((MemoryRecord r) -> -r.importance).thenComparingLong(r -> -r.eventAt));
        if (p.milestones.size() > 20) p.milestones = new ArrayList<>(p.milestones.subList(0, 20));

        // works progress: hot rows detailed, cold metadata aggregated
        for (MemoryRecord r : hot.values()) {
            if (r.work.isBlank() || r.status == MemoryRecord.Status.RETRACTED) continue;
            RelationshipProfile.WorkProgress w = p.works.computeIfAbsent(r.work, k -> { var x = new RelationshipProfile.WorkProgress(); x.work = k; return x; });
            w.memoryCount++;
            if (r.eventAt > w.lastEventAt) w.lastEventAt = r.eventAt;
            if (r.layer == MemoryRecord.Layer.EPISODIC || r.layer == MemoryRecord.Layer.EMOTIONAL || r.layer == MemoryRecord.Layer.SHARED_EXPERIENCE) {
                if (r.eventAt > w.lastPlayedAt) w.lastPlayedAt = r.eventAt;
                if (r.mediaMs > w.maxMediaMs) w.maxMediaMs = r.mediaMs;
                if (!r.person.isBlank()) w.persons.merge(r.person, 1, Integer::sum);
            }
            if (!r.person.isBlank()) w.persons.merge(r.person, 1, Integer::sum);
            if (w.latest == null || r.eventAt > w.latest.eventAt) w.latest = r;
        }
        for (String work : store.coldWorks()) {
            RelationshipProfile.WorkProgress w = p.works.computeIfAbsent(work, k -> { var x = new RelationshipProfile.WorkProgress(); x.work = k; return x; });
            for (ColdMeta cm : store.coldMetaByWork(work)) {
                if (cm.status == MemoryRecord.Status.RETRACTED) continue;
                w.memoryCount++;
                if (cm.eventAt > w.lastEventAt) w.lastEventAt = cm.eventAt;
                if (cm.layer == MemoryRecord.Layer.EPISODIC || cm.layer == MemoryRecord.Layer.EMOTIONAL || cm.layer == MemoryRecord.Layer.SHARED_EXPERIENCE) {
                    if (cm.eventAt > w.lastPlayedAt) w.lastPlayedAt = cm.eventAt;
                }
            }
        }
        return p;
    }

    private static final class TopicCandidate {
        MemoryRecord rec;
        String reason;
        String displayText;
        double score;
    }

    public synchronized List<TopicSuggestion> topicCandidates(ContextSignal ctx, int limit, long now) {
        if (ctx == null) ctx = ContextSignal.at(now);
        if (now <= 0) now = ctx.now > 0 ? ctx.now : System.currentTimeMillis();
        ensureSession(ctx.sessionKey);
        topicCalls++;
        int cap = limit > 0 ? limit : cfg.maxTopicSuggestionsPerSession;
        if (cfg.enableMentionControl) cap = Math.min(cap, Math.max(0, cfg.maxTopicSuggestionsPerSession - topicInSession));
        if (cap <= 0) return List.of();

        boolean hasSignal = ctx.hasText() || ctx.hasScope();
        String ctxText = ctx.combinedText();
        // Exclude scope entity names from relevance tokens: scope is handled explicitly by scopeMatch so that a work
        // title or character name alone cannot make every memory in that work look topically relevant.
        String ctxCov = Tokens.normalize(ctxText);
        if (!ctx.work.isBlank()) ctxCov = ctxCov.replace(Tokens.normalize(ctx.work), " ");
        if (!ctx.person.isBlank()) ctxCov = ctxCov.replace(Tokens.normalize(ctx.person), " ");
        Set<String> ctxTokens = ctxText.isBlank() ? Set.of() : Tokens.contentTokens(ctxCov, null);

        List<TopicCandidate> cands = new ArrayList<>();
        Set<Long> added = new HashSet<>();
        MemoryRecord latestWorkRecord = null;
        for (MemoryRecord r : hot.values()) {
            if (r.status != MemoryRecord.Status.ACTIVE || !r.isCurrent(now) || tombstones.contains(r.id)) continue;
            if (!r.work.isBlank() && r.work.equals(ctx.work) && !r.layer.equals(MemoryRecord.Layer.PREDICTION)
                    && !r.layer.equals(MemoryRecord.Layer.UNRESOLVED) && !r.layer.equals(MemoryRecord.Layer.SEMANTIC)
                    && (latestWorkRecord == null || r.eventAt > latestWorkRecord.eventAt)) latestWorkRecord = r;
        }
        for (MemoryRecord r : hot.values()) {
            if (r.status != MemoryRecord.Status.ACTIVE || !r.isCurrent(now) || tombstones.contains(r.id)) continue;
            if (added.contains(r.id)) continue;
            boolean scopeMatch = (!ctx.work.isBlank() && r.work.equals(ctx.work))
                    || (!ctx.personId.isBlank() && r.personId.equals(ctx.personId));
            double rel = 0;
            if (!ctxTokens.isEmpty()) {
                DocProfile prof = profiles.get(r.id);
                if (prof == null) prof = buildProfile(r);
                int matched = 0;
                for (String t : ctxTokens) if (prof.content.contains(t) || prof.salient.containsKey(t)) matched++;
                rel = Math.min(1.0, matched / (double) Math.max(1, ctxTokens.size()));
            }
            // Out-of-scope items need real topical overlap; scope-matched items (same work/person) only need to exist.
            if (hasSignal && !scopeMatch && rel < 0.30) continue;

            TopicCandidate c = null;
            if (r.layer == MemoryRecord.Layer.UNRESOLVED && "OPEN".equals(r.outcome)) {
                c = new TopicCandidate();
                boolean promise = r.tags.contains("promise") || r.text.contains("約束");
                c.reason = promise ? "open_promise" : (r.tags.contains("goal") || r.text.contains("目標") ? "goal" : "unresolved");
                c.displayText = (promise ? "前に話していた約束: " : "目標・未解決の続き: ") + r.text;
                c.score = 0.32 + 0.25 * rel + (scopeMatch ? 0.10 : 0) + 0.08 * r.importance / 100.0;
                if (r.dueAt > 0) {
                    long left = r.dueAt - now;
                    if (left < 0) c.score += 0.18;
                    else if (left <= 7 * DAY_MS) c.score += 0.22;
                    else if (left <= 30 * DAY_MS) c.score += 0.08;
                }
            } else if (r.layer == MemoryRecord.Layer.PREDICTION && "OPEN".equals(r.outcome)) {
                c = new TopicCandidate();
                c.reason = "prediction";
                c.displayText = "前に立てた予想: " + r.text;
                c.score = 0.14 + 0.30 * rel + (scopeMatch ? 0.22 : 0) + 0.06 * r.importance / 100.0;
            } else if (!r.slotKey.isEmpty() && r.slotKey.startsWith("pref:") && r.provenance.userAttributed()) {
                c = new TopicCandidate();
                c.reason = "preference";
                c.displayText = (r.slotValue.equals("like") ? "好きなこと: " : "苦手なこと: ") + r.text;
                c.score = 0.12 + 0.35 * rel + (now - r.validFrom < 30 * DAY_MS ? 0.08 : 0) + 0.06 * r.importance / 100.0;
            } else if (r.layer == MemoryRecord.Layer.SHARED_EXPERIENCE || r.layer == MemoryRecord.Layer.EMOTIONAL) {
                // recent shared milestones only make natural topics when related to the current context
                if (rel == 0 && !scopeMatch) continue;
                c = new TopicCandidate();
                c.reason = "shared_experience";
                c.displayText = "一緒に経験したこと: " + r.text;
                c.score = 0.10 + 0.35 * rel + (scopeMatch ? 0.20 : 0) + 0.10 * r.importance / 100.0 + 0.05 * r.emotion / 100.0;
            } else if (r == latestWorkRecord && !ctx.work.isBlank()) {
                c = new TopicCandidate();
                c.reason = "work_progress";
                c.displayText = "前回の続き: " + r.text;
                double ageDays = Math.max(0, (now - r.eventAt) / (double) DAY_MS);
                c.score = 0.20 + (scopeMatch ? 0.25 : 0) + 0.35 * rel + 0.10 * Math.pow(0.5, ageDays / 14.0);
            }
            if (c == null) continue;
            c.rec = r;
            if (cfg.enableMentionControl && (mentionedRecently("mem:" + r.id, now)
                    || (!r.slotKey.isEmpty() && mentionedRecently("slot:" + r.slotKey, now)))) continue;
            added.add(r.id);
            cands.add(c);
        }
        cands.sort(Comparator.comparingDouble((TopicCandidate c) -> -c.score).thenComparingLong(c -> -c.rec.id));
        List<TopicSuggestion> out = new ArrayList<>();
        Set<String> usedSlots = new HashSet<>();
        for (TopicCandidate c : cands) {
            if (out.size() >= cap) break;
            if (!c.rec.slotKey.isEmpty() && !usedSlots.add(c.rec.slotKey)) continue;
            TopicSuggestion s = new TopicSuggestion();
            s.record = c.rec; s.reason = c.reason; s.displayText = c.displayText; s.score = c.score;
            s.provenanceLabel = provenanceLabel(c.rec);
            out.add(s);
        }
        if (cfg.enableMentionControl) {
            for (TopicSuggestion s : out) {
                recordMention("mem:" + s.record.id, now);
                if (!s.record.slotKey.isEmpty()) recordMention("slot:" + s.record.slotKey, now);
            }
            topicInSession += out.size();
        }
        return out;
    }

    // ------------------------------------------------------------------ provenance rendering

    public static String provenanceLabel(MemoryRecord r) {
        if (r == null) return "";
        return switch (r.provenance) {
            case USER_STATED -> "ユーザーが話したこと";
            case USER_CONFIRMED -> "ユーザーが確認したこと";
            case OBSERVED -> "画面・音声などから観測したこと";
            case IMPORTED -> "取り込み済みの記録";
            case AI_INFERRED -> "Engawaの推測（未確認）";
        };
    }

    /**
     * Formats recalled memories for a prompt or UI. User-attributed statements, observations and AI guesses always
     * carry different labels; superseded rows are labelled as past information; an abstained result explicitly tells
     * the caller not to fill the gap with guesses.
     */
    public String renderForPrompt(RecallResult result) {
        if (result == null || result.hits.isEmpty()) return "関連する記憶は見つからなかった（推測で補わない）";
        StringBuilder b = new StringBuilder();
        for (RecallHit h : result.hits) {
            MemoryRecord r = h.record;
            b.append('[').append(provenanceLabel(r));
            if (r.status == MemoryRecord.Status.SUPERSEDED) b.append("・過去の情報");
            b.append(" | 確信度").append(r.confidence);
            b.append(" | ").append(r.layer.name());
            if (!r.work.isBlank()) b.append(" | 作品:").append(r.work);
            if (!r.person.isBlank()) b.append(" | 人物:").append(r.person);
            b.append("] ").append(r.text).append('\n');
        }
        return b.toString().strip();
    }

    // ------------------------------------------------------------------ snapshot / restore

    public synchronized byte[] exportGzipSnapshot(long now) {
        List<Object> records = new ArrayList<>();
        for (MemoryRecord r : hot.values()) if (!tombstones.contains(r.id)) records.add(r.toJson());
        for (int chunkId : store.chunkIds()) {
            for (MemoryRecord r : loadChunk(chunkId).values()) if (!tombstones.contains(r.id)) records.add(r.toJson());
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("exported_at", now);
        root.put("next_id", nextId);
        root.put("next_chunk_id", nextChunkId);
        root.put("records", records);
        List<Object> tombs = new ArrayList<>();
        for (Long t : tombstones) tombs.add(t);
        root.put("tombstones", tombs);
        Map<String, Object> linkMap = new LinkedHashMap<>();
        // links are only merged_into/derived_from; export merged variant sources via tombstones+links
        List<Object> links = new ArrayList<>();
        for (MemoryRecord r : hot.values()) if (!tombstones.contains(r.id)) {
            Long dst = store.linkTarget(r.id, "derived_from");
            if (dst != null) links.add(Json.obj("src", r.id, "dst", dst, "rel", "derived_from"));
        }
        for (MemoryRecord r : hot.values()) if (!r.mergeKey.isEmpty()) { /* no-op: merge keys live on records */ }
        // export links for cold records too via chunk iteration is covered by reading each record's derived links only for hot;
        // merged source links are also present in tombstones; callers restoring a snapshot get records/variants.
        Map<String, Object> mentionMap = new LinkedHashMap<>();
        root.put("links", links);
        root.put("mentions", mentionMap);
        root.put("slots", new LinkedHashMap<>(slots));
        return GzipCodec.gzip(Json.stringify(root).getBytes(StandardCharsets.UTF_8));
    }

    public synchronized int restoreGzipSnapshot(byte[] gzip, long now) {
        Map<String, Object> root = Json.parseObject(new String(GzipCodec.gunzip(gzip), StandardCharsets.UTF_8));
        eraseAll();
        int imported = 0;
        long maxId = 0;
        for (Object o : Json.list(root, "records")) {
            MemoryRecord r = MemoryRecord.fromJson(Json.map(o));
            if (r.variants.isEmpty()) r.variants.add(new MemoryRecord.Variant(r.id, r.text));
            if (r.id <= 0) continue;
            addHotMemory(r, true);
            maxId = Math.max(maxId, r.id);
            imported++;
        }
        for (Object o : Json.list(root, "tombstones")) if (o instanceof Number n) {
            long id = n.longValue(); tombstones.add(id); store.addTombstone(id, now, "restored_tombstone"); maxId = Math.max(maxId, id);
        }
        for (Object o : Json.list(root, "links")) {
            Map<String, Object> lm = Json.map(o);
            long src = Json.lng(lm, "src", 0), dst = Json.lng(lm, "dst", 0);
            if (src > 0 && dst > 0) store.putLink(src, dst, Json.str(lm, "rel", "derived_from"));
        }
        Map<String, Object> slotMap = Json.map(root.get("slots"));
        for (Map.Entry<String, Object> e : slotMap.entrySet()) {
            if (e.getValue() instanceof Number n) putSlot(e.getKey(), n.longValue(), now);
        }
        nextId = Math.max(nextId, Math.max(maxId + 1, Json.lng(root, "next_id", 1)));
        nextChunkId = Math.max(nextChunkId, Json.integer(root, "next_chunk_id", 1));
        persistCounters();
        if (cfg.enableTiering && !batch) maintain(now);
        return imported;
    }

    // ------------------------------------------------------------------ stats / lifecycle

    public synchronized EngineStats stats() {
        EngineStats s = new EngineStats();
        s.hot = hot.size(); s.cold = (int) store.countCold(); s.tombstones = tombstones.size(); s.slots = slots.size();
        for (MemoryRecord.Layer l : MemoryRecord.Layer.values()) {
            if (!l.durable()) continue;
            int h = 0;
            for (MemoryRecord r : hot.values()) if (r.layer == l) h++;
            s.hotByLayer.put(l.name(), h);
            s.coldByLayer.put(l.name(), (int) store.countColdByLayer(l));
        }
        s.coldChunks = store.chunkIds().size(); s.coldChunkBlobBytes = store.chunkBlobBytes();
        s.coldChunkRawBytes = store.chunkRawBytes(); s.coldPostingRows = store.coldChunkPostingPairs();
        s.coldPostingTokens = store.coldChunkPostingTokens(); s.coldPostingBytes = store.coldChunkPostingBytes();
        s.coldVectorBytes = (long) chunkVectors.size() * (cfg.enableVectorSearch ? 260L : 0L);
        s.chunkVectors = chunkVectors.size();
        s.storeBytes = store.storageBytes();
        s.searches = searches; s.spontaneousCalls = spontaneousCalls; s.topicCalls = topicCalls; s.abstentions = abstentions;
        s.groundingAbstentions = groundingAbstentions;
        s.merges = merges; s.confirmations = confirmations; s.supersedes = supersedes; s.conflictRejections = conflictRejections;
        s.corrections = corrections; s.deletes = deletes; s.cascadedDeletes = cascadedDeletes;
        s.coldRehydrations = coldRehydrations; s.chunkCacheHits = chunkCacheHits; s.chunkCacheMisses = chunkCacheMisses;
        s.vectorChunksSelected = vectorChunksSelectedTotal; s.lexicalChunksSelected = lexicalChunksSelectedTotal;
        s.lastSearchNanos = lastSearchNanos; s.maxSearchNanos = maxSearchNanos;
        s.coldTokenMs = coldTokenNanos / 1e6; s.coldSqlMs = coldSqlNanos / 1e6;
        s.coldHydrateMs = coldHydrateNanos / 1e6; s.hotPoolMs = hotPoolNanos / 1e6; s.scoreMs = scoreNanos / 1e6;
        s.groundingMs = groundingNanos / 1e6;
        s.coldLookups = coldLookups;
        Runtime rt = Runtime.getRuntime();
        s.heapUsedBytes = rt.totalMemory() - rt.freeMemory();
        return s;
    }

    public EngineConfig config() { return cfg; }
    public MemoryStore store() { return store; }
    public synchronized long nextId() { return nextId; }

    @Override public synchronized void close() {
        try {
            if (txDepth > 0 && !batch) { try { store.rollback(); } catch (RuntimeException ignored) {} txDepth = 0; }
            if (store.persistent()) { persistCounters(); }
            store.checkpoint();
        } finally {
            store.close();
        }
    }
}
