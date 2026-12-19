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
    private int txDepth;
    private boolean batch;

    private final LinkedHashMap<Long, MemoryRecord> hot = new LinkedHashMap<>();
    private final LinkedHashMap<Long, DocProfile> profiles = new LinkedHashMap<>();
    private final Map<String, Map<Long, Integer>> lexPostings = new HashMap<>();
    private final Map<String, Set<Long>> salPostings = new HashMap<>();
    private final Map<String, Set<Long>> hotHashes = new HashMap<>();
    private final Map<String, Set<Long>> hotMergeKeys = new HashMap<>();
    private long totalLexLength;

    private final LinkedHashMap<Integer, Map<Long, MemoryRecord>> chunkCache = new LinkedHashMap<>(32, .75f, true);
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

    private long searches, spontaneousCalls, topicCalls, abstentions, merges, confirmations, supersedes,
            conflictRejections, corrections, deletes, cascadedDeletes, coldRehydrations, chunkCacheHits, chunkCacheMisses;
    private long lastSearchNanos, maxSearchNanos;
    private long coldTokenNanos, coldSqlNanos, coldHydrateNanos, hotPoolNanos, scoreNanos, coldLookups;

    public EpisodicMemoryEngine(MemoryStore store, EngineConfig config) {
        if (store == null) throw new IllegalArgumentException("store required");
        this.store = store;
        this.cfg = config == null ? new EngineConfig() : config;
        store.open();
        loadState();
    }

    private void loadState() {
        hot.clear(); profiles.clear(); lexPostings.clear(); salPostings.clear(); hotHashes.clear(); hotMergeKeys.clear();
        chunkCache.clear(); knownWorks.clear(); knownPersons.clear(); personIdsByName.clear(); slots.clear(); tombstones.clear();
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
        }
        if (coldCount != store.countCold()) {
            // stores are expected to agree; countCold() is kept cheap for stats
        }
        for (long t : tombstones) maxId = Math.max(maxId, t);
        long metaNext = parseLong(store.getMeta("next_id"), 1);
        nextId = Math.max(Math.max(maxId + 1, metaNext), 1);
        int maxChunk = 0;
        for (int c : store.chunkIds()) maxChunk = Math.max(maxChunk, c);
        nextChunkId = Math.max(maxChunk + 1, (int) parseLong(store.getMeta("next_chunk_id"), 1));
        shortTerm.clear(); working.clear();
        sessionKey = "default"; spontaneousInSession = 0; topicInSession = 0; lastSpontaneousAt = Long.MIN_VALUE;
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
        Set<String> counters = new HashSet<>();
        Set<String> nums = new HashSet<>();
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
        p.lex = Tokens.lexicalCounts(text);
        for (int c : p.lex.values()) p.lexLength += c;
        p.salient = Tokens.salient(text, entities);
        for (String k : p.salient.keySet()) {
            if (k.startsWith("counter:")) p.counters.add(k);
            else if (k.startsWith("num:")) p.nums.add(k);
        }
        p.content = Tokens.contentTokens(text, entities);
        p.updateCue = Tokens.hasUpdateCue(r.text);
        p.negated = Tokens.hasNegation(r.text);
        return p;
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
        // Phase 10: participate in an already-open external transaction (e.g. legacy migration) without committing it.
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
                Set<String> union = new HashSet<>(ap.content); union.addAll(bp.content);
                if (union.isEmpty()) continue;
                Set<String> inter = new HashSet<>(ap.content); inter.retainAll(bp.content);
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

    private Map<Long, MemoryRecord> loadChunk(int chunkId) {
        Map<Long, MemoryRecord> c = chunkCache.get(chunkId);
        if (c != null) { chunkCacheHits++; return c; }
        chunkCacheMisses++;
        c = store.readChunk(chunkId);
        c.keySet().removeIf(tombstones::contains);
        chunkCache.put(chunkId, c);
        while (chunkCache.size() > Math.max(2, cfg.chunkCacheLimit)) {
            var it = chunkCache.entrySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); } else break;
        }
        return c;
    }

    private MemoryRecord findRecord(long id) {
        if (id <= 0 || tombstones.contains(id)) return null;
        MemoryRecord r = hot.get(id);
        if (r != null) return r;
        ColdMeta m = store.getColdMeta(id);
        if (m == null) return null;
        return loadChunk(m.chunkId).get(id);
    }

    /** Persists a modified record whether it currently lives in the hot or cold tier. */
    private void saveRecord(MemoryRecord r) {
        if (hot.containsKey(r.id)) {
            addHotMemory(r, true);
            return;
        }
        ColdMeta m = store.getColdMeta(r.id);
        if (m == null) return;
        Map<Long, MemoryRecord> chunk = loadChunk(m.chunkId);
        chunk.put(r.id, r);
        store.writeChunk(m.chunkId, chunk.values());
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
            store.removePostings(id);
        }
        ColdMeta meta = store.getColdMeta(id);
        if (meta != null) {
            Map<Long, MemoryRecord> chunk = loadChunk(meta.chunkId);
            Map<Long, MemoryRecord> copy = new LinkedHashMap<>(chunk);
            copy.remove(id);
            if (copy.isEmpty()) {
                store.deleteChunk(meta.chunkId);
                chunkCache.remove(meta.chunkId);
            } else {
                store.writeChunk(meta.chunkId, copy.values());
                chunkCache.put(meta.chunkId, copy);
            }
            store.removeColdMeta(id);
            store.removePostings(id);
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
        totalLexLength = 0; chunkCache.clear(); knownWorks.clear(); knownPersons.clear(); personIdsByName.clear();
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
        int chunkSize = Math.max(8, cfg.chunkSize);
        Map<Long, Map<String, Double>> postingsBatch = new LinkedHashMap<>();
        int i = 0;
        while (i < batchList.size()) {
            int end = Math.min(batchList.size(), i + chunkSize);
            List<MemoryRecord> group = new ArrayList<>(end - i);
            int chunkId = nextChunkId++;
            for (int k = i; k < end; k++) {
                MemoryRecord r = batchList.get(k);
                if (tombstones.contains(r.id)) continue;
                group.add(r);
                hotIndexRemove(r.id);
                hot.remove(r.id);
                store.removeHot(r.id);
                DocProfile p = buildProfile(r);
                postingsBatch.put(r.id, postingsFor(p));
                ColdMeta m = ColdMeta.of(r, chunkId);
                store.putColdMeta(m);
            }
            if (!group.isEmpty()) store.writeChunk(chunkId, group);
            i = end;
        }
        store.putPostingsBatch(postingsBatch);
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
        Map<String, Integer> qLex = new LinkedHashMap<>();
        Map<String, Double> qSalient = new LinkedHashMap<>();
        Set<String> qCounters = new HashSet<>();
        Set<String> qCoverage = new LinkedHashSet<>();
        Set<String> qEntityTokens = new HashSet<>();
        Set<String> detectedWorks = new LinkedHashSet<>();
        String explicitWork = "";
        String personFilter = "";
        String personNameFilter = "";
        String coldWork = "";
        int effectiveTerms = 1;
        boolean currentCue, pastCue, openCue, includeHistory, includeOpenLayers;
        double threshold;
        Set<MemoryRecord.Layer> layers = new LinkedHashSet<>();
    }

    private static final class PoolDoc {
        MemoryRecord rec;
        DocProfile prof;
        boolean rehydrated;
        double salRaw;
        double coverage;
        double lexNorm;
        double score;
        boolean entityMatch;
    }

    private QueryPlan plan(RecallQuery q, boolean spontaneous) {
        ContextSignal ctx = q.context;
        QueryPlan p = new QueryPlan();
        p.query = q.text == null ? "" : q.text.strip();
        if (p.query.isEmpty() && ctx != null) p.query = ctx.combinedText();
        p.normalizedQuery = Tokens.normalize(p.query);
        String queryForEntities = p.query;

        for (String w : knownWorks) {
            if (!w.isBlank() && p.normalizedQuery.contains(Tokens.normalize(w))) p.detectedWorks.add(w);
        }
        List<String> entitiesInQuery = new ArrayList<>(p.detectedWorks);
        for (String person : knownPersons) {
            if (!person.isBlank() && p.normalizedQuery.contains(Tokens.normalize(person))) entitiesInQuery.add(person);
        }

        p.explicitWork = firstNonBlank(q.work, ctx == null ? "" : ctx.work);
        p.personFilter = firstNonBlank(q.personId, ctx == null ? "" : ctx.personId);
        p.personNameFilter = firstNonBlank(q.person, ctx == null ? "" : ctx.person);
        if (cfg.enableScopeGuard && p.personFilter.isEmpty() && !p.personNameFilter.isEmpty()) {
            Set<String> ids = personIdsByName.get(Tokens.normalize(p.personNameFilter));
            if (ids != null && ids.size() == 1) p.personFilter = ids.iterator().next();
        }
        p.coldWork = !p.explicitWork.isEmpty() ? p.explicitWork : (p.detectedWorks.size() == 1 ? p.detectedWorks.iterator().next() : "");

        p.qLex = Tokens.lexicalCounts(p.query);
        p.qSalient = Tokens.salient(p.query, entitiesInQuery);
        for (String k : p.qSalient.keySet()) if (k.startsWith("counter:")) p.qCounters.add(k);
        for (String e : entitiesInQuery) {
            p.qEntityTokens.add("entity:" + Tokens.normalize(e).strip());
            for (String t : Tokens.lexical(e)) if (!Tokens.isStopword(t)) p.qEntityTokens.add(t);
        }
        int distinct = new LinkedHashSet<>(p.qLex.keySet()).size();
        p.effectiveTerms = Math.max(1, distinct / 2);

        // Coverage tokens: remove entity names from the query, then keep content tokens.
        String covText = Tokens.normalize(queryForEntities);
        for (String e : entitiesInQuery) covText = covText.replace(Tokens.normalize(e), " ");
        if (ctx != null) {
            if (ctx.work != null && !ctx.work.isBlank()) covText = covText.replace(Tokens.normalize(ctx.work), " ");
            if (ctx.person != null && !ctx.person.isBlank()) covText = covText.replace(Tokens.normalize(ctx.person), " ");
        }
        p.qCoverage = Tokens.contentTokens(covText, null);

        p.currentCue = Tokens.isCurrentCue(p.query);
        p.pastCue = Tokens.isPastCue(p.query);
        p.openCue = Tokens.isOpenItemCue(p.query);
        if (q.historyMode == RecallQuery.HistoryMode.INCLUDE_HISTORY) p.includeHistory = true;
        else if (q.historyMode == RecallQuery.HistoryMode.CURRENT_ONLY) p.includeHistory = false;
        else p.includeHistory = p.pastCue && !p.currentCue;

        p.includeOpenLayers = spontaneous || q.includeOpenItems || p.openCue;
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
            if (!p.includeHistory && r.validTo > 0) return false; // validTo <= now handled by active check
            return true;
        }
        // SUPERSEDED
        return p.includeHistory;
    }

    private List<Integer> coldTokensFor(QueryPlan p) {
        if (p.query.isEmpty()) return List.of();
        long coldN = store.countCold();
        if (coldN <= 0) return List.of();
        long maxDf = Math.max(cfg.coldMaxDfFloor, Math.min(cfg.coldMaxDfCap, (long) (cfg.coldMaxDfRatio * coldN)));
        LinkedHashSet<String> candidates = new LinkedHashSet<>();
        if (cfg.enableSalient) {
            for (Map.Entry<String, Double> e : p.qSalient.entrySet()) {
                String k = e.getKey();
                if (k.startsWith("lex:") || k.startsWith("raw:") || k.startsWith("entity:")) continue;
                candidates.add(k);
            }
        }
        for (String t : p.qLex.keySet()) {
            if (Tokens.isStopword(t)) continue;
            candidates.add(t);
        }
        if (candidates.isEmpty()) return List.of();
        Map<String, TokenStat> stats = store.tokenStats(candidates);
        List<TokenStat> within = new ArrayList<>();
        for (TokenStat st : stats.values()) if (st.df > 0 && st.df <= maxDf) within.add(st);
        if (within.isEmpty()) return List.of(); // all tokens are too common/low-value: do not scan huge posting lists
        within.sort(Comparator.comparingLong((TokenStat s) -> s.df).thenComparingInt(s -> s.id));
        List<Integer> out = new ArrayList<>();
        for (TokenStat st : within) { out.add(st.id); if (out.size() >= cfg.coldQueryTokenLimit) break; }
        return out;
    }

    public synchronized RecallResult recall(String query, long now) {
        return recall(RecallQuery.of(query, now).allowBrowse(true));
    }

    public synchronized RecallResult recall(RecallQuery q) {
        return recallInternal(q == null ? RecallQuery.of("", System.currentTimeMillis()) : q, false);
    }

    private RecallResult recallInternal(RecallQuery q, boolean spontaneousCall) {
        long start = System.nanoTime();
        long now = q.now > 0 ? q.now : (q.context != null && q.context.now > 0 ? q.context.now : System.currentTimeMillis());
        if (q.now <= 0) q.now = now;
        QueryPlan p = plan(q, spontaneousCall || q.spontaneous);
        int limit = q.limit > 0 ? q.limit : cfg.defaultRecallLimit;
        RecallResult result = new RecallResult();
        result.query = p.query;
        result.spontaneous = spontaneousCall || q.spontaneous;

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

        // ---- pool: cold tier candidates via SQLite postings (id + chunk + prefilter score in one query)
        int coldCandidates = 0;
        if (cfg.enableRehydration && !browse && store.countCold() > 0) {
            long ct0 = System.nanoTime();
            List<Integer> tokens = coldTokensFor(p);
            coldTokenNanos += System.nanoTime() - ct0;
            if (!tokens.isEmpty()) {
                ColdQueryFilter f = new ColdQueryFilter();
                f.work = cfg.enableScopeGuard ? p.coldWork : "";
                f.allowGlobalWork = true;
                f.personId = cfg.enableScopeGuard ? p.personFilter : "";
                f.allowGlobalPerson = true;
                f.includeHistory = p.includeHistory;
                f.now = now;
                long cs0 = System.nanoTime();
                List<ColdHit> coldHits = store.searchColdPostings(tokens, f, cfg.coldCandidateLimit);
                coldSqlNanos += System.nanoTime() - cs0;
                coldLookups += coldHits.size();
                coldCandidates = coldHits.size();
                long ch0 = System.nanoTime();
                Map<Integer, List<Long>> byChunk = new LinkedHashMap<>();
                for (ColdHit ch : coldHits) {
                    if (pool.containsKey(ch.id) || tombstones.contains(ch.id)) continue;
                    byChunk.computeIfAbsent(ch.chunkId, k -> new ArrayList<>()).add(ch.id);
                }
                for (Map.Entry<Integer, List<Long>> ce : byChunk.entrySet()) {
                    Map<Long, MemoryRecord> chunk = loadChunk(ce.getKey());
                    for (Long id : ce.getValue()) {
                        MemoryRecord r = chunk.get(id);
                        if (r == null) continue;
                        if (!p.layers.contains(r.layer)) continue;
                        if (!recordStatusAllowed(r, p)) continue;
                        if (!recordScopeAllowed(r, p)) continue;
                        DocProfile prof = buildProfile(r);
                        PoolDoc d = new PoolDoc(); d.rec = r; d.prof = prof; d.rehydrated = true;
                        pool.put(id, d);
                    }
                }
                coldHydrateNanos += System.nanoTime() - ch0;
            }
        }
        result.coldCandidates = coldCandidates;
        result.poolSize = pool.size();

        // ---- browse path (no query text)
        if (browse) {
            List<PoolDoc> docs = new ArrayList<>(pool.values());
            for (PoolDoc d : docs) {
                d.score = retentionScore(d.rec, now) + 0.15 * (d.rec.status == MemoryRecord.Status.ACTIVE ? 1 : 0);
            }
            docs.sort(Comparator.comparingDouble((PoolDoc d) -> -d.score).thenComparingLong(d -> -d.rec.id));
            for (int i = 0; i < Math.min(limit, docs.size()); i++) result.hits.add(toHit(docs.get(i), "browse"));
            return finishSearch(result, start);
        }

        // ---- BM25 over the pool
        long sc0 = System.nanoTime();
        List<PoolDoc> docs = new ArrayList<>(pool.values());
        int n = docs.size();
        double avgdl = 0; long sumLen = 0;
        for (PoolDoc d : docs) sumLen += d.prof.lexLength;
        avgdl = n == 0 ? 1 : Math.max(1e-9, (double) sumLen / n);
        Set<String> qTerms = new LinkedHashSet<>(p.qLex.keySet());
        Map<String, Double> idf = new HashMap<>();
        for (String t : qTerms) {
            int df = 0;
            for (PoolDoc d : docs) if (d.prof.lex.containsKey(t)) df++;
            idf.put(t, Math.log(1 + (n - df + 0.5) / (df + 0.5)));
        }
        double maxRaw = 0;
        for (PoolDoc d : docs) {
            double raw = 0;
            double len = d.prof.lexLength;
            for (String t : qTerms) {
                Integer tf = d.prof.lex.get(t);
                if (tf == null) continue;
                raw += idf.get(t) * tf * (1.2 + 1) / (tf + 1.2 * (1 - 0.75 + 0.75 * len / avgdl));
            }
            d.lexNorm = raw;
            if (raw > maxRaw) maxRaw = raw;
        }
        double normMax = Math.max(1e-9, maxRaw);

        // ---- per-document features & score
        List<PoolDoc> scored = new ArrayList<>();
        for (PoolDoc d : docs) {
            MemoryRecord r = d.rec;
            DocProfile prof = d.prof;
            if (cfg.enableCounterConstraint && !p.qCounters.isEmpty()) {
                boolean ok = false;
                for (String c : p.qCounters) if (prof.counters.contains(c)) { ok = true; break; }
                if (!ok) continue;
            }
            double raw = d.lexNorm;
            double lex = raw > 0 ? 0.5 * sigmoid(raw, p.effectiveTerms) + 0.5 * raw / normMax : 0;
            double salRaw = 0;
            if (cfg.enableSalient) {
                for (Map.Entry<String, Double> e : p.qSalient.entrySet()) {
                    String key = e.getKey();
                    if (key.startsWith("raw:") || key.startsWith("entity:") || key.startsWith("lex:")) continue;
                    if (prof.salient.containsKey(key) || prof.content.contains(key)) salRaw += e.getValue();
                }
            }
            double sal = Math.min(1.0, salRaw / 4.0);
            if (lex == 0 && sal == 0) continue;

            double coverage = 1.0;
            if (!p.qCoverage.isEmpty()) {
                int matched = 0;
                for (String t : p.qCoverage) {
                    if (prof.content.contains(t) || prof.salient.containsKey(t)) matched++;
                }
                coverage = (double) matched / p.qCoverage.size();
                if (cfg.enableAbstention) {
                    int need = p.qCoverage.size() >= 4
                            ? Math.max(2, (int) Math.ceil(p.qCoverage.size() * cfg.minCoverageGate)) : 1;
                    if (matched < need) continue;
                }
            }
            d.coverage = coverage; d.salRaw = salRaw; d.lexNorm = lex;
            boolean entityMatch = false;
            for (String et : p.qEntityTokens) {
                if (prof.salient.containsKey(et) || prof.content.contains(et) || prof.lex.containsKey(et)) { entityMatch = true; break; }
            }
            d.entityMatch = entityMatch;

            double score = 1.00 * lex + 0.35 * sal + 0.12 * r.importance / 100.0 + 0.08 * r.confidence / 100.0
                    + 0.10 * coverage;
            if (cfg.enableProvenanceBoost) {
                if (r.provenance.userAttributed()) score += 0.06;
                else if (r.provenance == MemoryRecord.Provenance.AI_INFERRED) score -= 0.05;
                else score += 0.02;
            }
            boolean workMatch = !r.work.isEmpty() && (r.work.equals(p.explicitWork) || p.detectedWorks.contains(r.work));
            boolean personIdMatch = !p.personFilter.isEmpty() && r.personId.equals(p.personFilter);
            boolean personNameMatch = !p.personNameFilter.isEmpty() && r.person.equals(p.personNameFilter);
            if (workMatch) score += 0.15;
            if (personIdMatch) score += 0.15;
            else if (personNameMatch) score += 0.08;
            if (entityMatch && !workMatch && !personIdMatch) score += 0.04;
            long at = r.eventAt > 0 ? r.eventAt : r.createdAt;
            double ageDays = Math.max(0, (now - at) / (double) DAY_MS);
            if (p.currentCue) score += cfg.currentCueBoost * Math.pow(0.5, ageDays / 180.0);
            else score += 0.10 * Math.pow(0.5, ageDays / Math.max(1.0, cfg.recencyHalfLifeDays));
            if (prof.updateCue) score += 0.035;
            if (p.currentCue && r.status == MemoryRecord.Status.ACTIVE && !r.slotKey.isEmpty()) score += 0.12;
            if (p.includeHistory && r.status == MemoryRecord.Status.SUPERSEDED && p.pastCue) score += 0.08;
            score += 0.04 * r.emotion / 100.0;
            if (r.repeatCount > 1) score += 0.03 * Math.min(1.0, Math.log1p(r.repeatCount - 1) / Math.log1p(8));
            if (p.normalizedQuery.length() >= 3 && p.normalizedQuery.length() <= 60
                    && Tokens.normalize(r.text).contains(p.normalizedQuery)) score += 0.15;
            if (cfg.enableAbstention && coverage < cfg.minCoverage && p.qCoverage.size() >= 3) score -= 0.08;
            d.score = score;
            scored.add(d);
        }
        scoreNanos += System.nanoTime() - sc0;
        scored.sort(Comparator.comparingDouble((PoolDoc d) -> -d.score)
                .thenComparingLong(d -> -(d.rec.eventAt > 0 ? d.rec.eventAt : d.rec.createdAt))
                .thenComparingLong(d -> -d.rec.id));

        double threshold = p.threshold;
        if (cfg.enableAbstention && (scored.isEmpty() || scored.get(0).score < threshold)) {
            result.abstained = true;
            result.abstainReason = scored.isEmpty() ? "no_matching_memory" : "low_relevance";
            return finishSearch(result, start);
        }
        int take = Math.min(limit, scored.size());
        for (int i = 0; i < take; i++) {
            PoolDoc d = scored.get(i);
            result.hits.add(toHit(d, d.rehydrated ? "rehydrated" : "hot"));
        }
        return finishSearch(result, start);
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

    private RecallHit toHit(PoolDoc d, String reason) {
        RecallHit h = new RecallHit(d.rec, d.score);
        h.rehydrated = d.rehydrated; h.lexical = d.lexNorm; h.salient = Math.min(1.0, d.salRaw / 4.0);
        h.coverage = d.coverage; h.reason = reason;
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
        s.coldChunkRawBytes = store.chunkRawBytes(); s.coldPostingRows = store.coldTokenRows(); s.storeBytes = store.storageBytes();
        s.searches = searches; s.spontaneousCalls = spontaneousCalls; s.topicCalls = topicCalls; s.abstentions = abstentions;
        s.merges = merges; s.confirmations = confirmations; s.supersedes = supersedes; s.conflictRejections = conflictRejections;
        s.corrections = corrections; s.deletes = deletes; s.cascadedDeletes = cascadedDeletes;
        s.coldRehydrations = coldRehydrations; s.chunkCacheHits = chunkCacheHits; s.chunkCacheMisses = chunkCacheMisses;
        s.lastSearchNanos = lastSearchNanos; s.maxSearchNanos = maxSearchNanos;
        s.coldTokenMs = coldTokenNanos / 1e6; s.coldSqlMs = coldSqlNanos / 1e6;
        s.coldHydrateMs = coldHydrateNanos / 1e6; s.hotPoolMs = hotPoolNanos / 1e6; s.scoreMs = scoreNanos / 1e6;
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
