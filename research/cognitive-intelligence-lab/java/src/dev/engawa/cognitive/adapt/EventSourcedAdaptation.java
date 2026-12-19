package dev.engawa.cognitive.adapt;

import dev.engawa.cognitive.adapt.PersonalAdaptation.Estimate;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Signal;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Strategy;
import dev.engawa.world.Json;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;

/**
 * Event-sourced, reversible wrapper around the existing {@link PersonalAdaptation} strategies.
 *
 * <p>{@code PersonalAdaptation.java} is reused as-is (not modified). This class adds an
 * append-only, hash-chained journal with sequence numbers and checksums, a deterministic
 * materialisation pipeline (ledger of effective evidence -> fresh {@link Strategy}), snapshots
 * (compacted effective ledger + controller state), and user-controlled reversibility:
 * explicit corrections, deletion of a value / domain / individual event, pause/resume, erase-all
 * and rollback to any journal sequence number.</p>
 *
 * <h2>Semantics (explicit)</h2>
 * <ul>
 *   <li><b>Journal</b>: JSON Lines file {@code <name>.journal.jsonl}. Every event stores
 *       {@code seq (1..N), type, at, payload, prev, hash}; {@code hash = SHA-256(seq|type|at|
 *       canonical(payload)|prev)} with a genesis hash of 64 zeros. The first event is
 *       {@code init} (schema, journalId, strategy, seed). Sequence numbers are immutable and
 *       never reused; rollback appends a new event instead of truncating history.</li>
 *   <li><b>Logical state</b> after prefix 1..n is a pure function of the journal prefix:
 *       {@code observe} signals pass through the same safety filters as
 *       {@code PersonalAdaptation.Controller} (paused -> ignored, explicit signal -> explicit
 *       setting, non-response/silence -> ignored counter, hidden value -> ignored counter);
 *       only accepted observations and bandit {@code sample_action}s enter the effective
 *       ledger. {@code delete_value}/{@code delete_domain}/{@code delete_event} remove matching
 *       evidence from the ledger and re-materialise the strategy from the remaining evidence
 *       (so even EMA is recomputed exactly as if the evidence had never existed). Deleted
 *       values are tombstoned in {@code hidden} so later observations of them are ignored and
 *       they cannot revive after restart or a rollback to a sequence at/after the delete.</li>
 *   <li><b>Rollback(targetSeq)</b>: appends {@code rollback{target_seq}} at seq n+1; the
 *       logical state after the rollback is exactly the state produced by applying events
 *       1..targetSeq (time-travel semantics; audit history is preserved in the journal).
 *       Later events append on top. Rolling back to a sequence before a delete intentionally
 *       restores the pre-delete state; rolling back to a sequence at/after the delete keeps the
 *       deletion. Nested rollbacks are honoured recursively with a replay-step budget.</li>
 *   <li><b>Snapshots</b>: {@code <name>.snapshot.json} holds the compacted effective ledger,
 *       controller state and counters at {@code seq}, the journal hash at that seq, and a
 *       SHA-256 checksum. A snapshot is not a replacement for the journal: restore verifies the
 *       snapshot checksum and the journal integrity and that the journal's event at
 *       {@code seq} has the recorded hash, rebuilds the strategy from the compacted ledger and
 *       applies journal events after {@code seq}. If any tail event is a rollback, restore
 *       falls back to a full journal replay because time-travel needs the complete history.</li>
 *   <li><b>Integrity</b>: journal open/verify detects malformed JSON, gaps/duplicate sequence
 *       numbers, broken prev-hash chain, wrong event hashes and non-init first events
 *       ({@link CorruptJournalException}); snapshot tampering or snapshot/journal mismatch is
 *       reported as {@link CorruptSnapshotException}.</li>
 * </ul>
 *
 * <p>Persistence uses only JDK NIO + the lab's dependency-free JSON codec. All timestamps are
 * caller-supplied virtual times; the engine has no wall-clock dependencies.</p>
 */
public final class EventSourcedAdaptation {
    public static final int SCHEMA_VERSION = 1;
    public static final String GENESIS_HASH = "0000000000000000000000000000000000000000000000000000000000000000";
    public static final long DEFAULT_SEED = 12345L;
    public static final String JOURNAL_SUFFIX = ".journal.jsonl";
    public static final String SNAPSHOT_SUFFIX = ".snapshot.json";
    public static final int MAX_REPLAY_STEPS = 5_000_000;

    public static final String EV_INIT = "init";
    public static final String EV_OBSERVE = "observe";
    public static final String EV_CORRECTION = "correction";
    public static final String EV_SET_EXPLICIT = "set_explicit";
    public static final String EV_CLEAR_EXPLICIT = "clear_explicit";
    public static final String EV_DELETE_VALUE = "delete_value";
    public static final String EV_DELETE_DOMAIN = "delete_domain";
    public static final String EV_DELETE_EVENT = "delete_event";
    public static final String EV_PAUSE = "pause";
    public static final String EV_RESUME = "resume";
    public static final String EV_ERASE_ALL = "erase_all";
    public static final String EV_ROLLBACK = "rollback";
    public static final String EV_SAMPLE = "sample_action";

    public static final String[] STRATEGY_NAMES = {
            "rule_based", "bayesian_profile", "confidence_weighted", "ema", "time_decay",
            "adwin_bayesian", "contextual_bandit_linucb", "discounted_linear_thompson"
    };

    private EventSourcedAdaptation() {}

    // ------------------------------------------------------------------ exceptions / reports

    public static final class CorruptJournalException extends RuntimeException {
        public CorruptJournalException(String message) { super(message); }
    }

    public static final class CorruptSnapshotException extends RuntimeException {
        public CorruptSnapshotException(String message) { super(message); }
    }

    public static final class IntegrityReport {
        public final boolean ok;
        public final int events;
        public final String lastHash;
        public final String error;

        IntegrityReport(boolean ok, int events, String lastHash, String error) {
            this.ok = ok; this.events = events; this.lastHash = lastHash; this.error = error;
        }

        public Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("ok", ok); m.put("events", events); m.put("last_hash", lastHash); m.put("error", error == null ? "" : error);
            return m;
        }
    }

    public static final class Snapshot {
        public final Path path;
        public final int seq;
        public final String journalHash;
        public final String checksum;
        public final long bytes;
        public final int ledgerOps;

        Snapshot(Path path, int seq, String journalHash, String checksum, long bytes, int ledgerOps) {
            this.path = path; this.seq = seq; this.journalHash = journalHash; this.checksum = checksum; this.bytes = bytes; this.ledgerOps = ledgerOps;
        }

        public Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("path", path.toString()); m.put("seq", seq); m.put("journal_hash", journalHash); m.put("checksum", checksum);
            m.put("bytes", bytes); m.put("ledger_ops", ledgerOps);
            return m;
        }
    }

    // ------------------------------------------------------------------ hashing / codec helpers

    public static String sha256Hex(String text) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder b = new StringBuilder(d.length * 2);
            for (byte x : d) b.append(Character.forDigit((x >> 4) & 0xf, 16)).append(Character.forDigit(x & 0xf, 16));
            return b.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    static String eventHash(int seq, String type, long at, String payloadJson, String prevHash) {
        return sha256Hex(seq + "|" + type + "|" + at + "|" + payloadJson + "|" + prevHash);
    }

    static Map<String, Object> payload(Object... kv) { return Json.obj(kv); }

    static long numLong(Object v, long fallback) { return v instanceof Number n ? n.longValue() : fallback; }
    static int numInt(Object v, int fallback) { return v instanceof Number n ? n.intValue() : fallback; }
    static double numDouble(Object v, double fallback) { return v instanceof Number n ? n.doubleValue() : fallback; }

    public static Map<String, Object> signalToMap(Signal s) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        m.put("domain", s.domain == null ? "" : s.domain);
        m.put("value", s.value == null ? "" : s.value);
        m.put("type", s.type == null ? "direct" : s.type);
        m.put("confidence", s.confidence);
        m.put("reward", s.reward);
        m.put("at", s.at);
        LinkedHashMap<String, Object> ctx = new LinkedHashMap<>();
        if (s.context != null) ctx.putAll(s.context);
        m.put("context", ctx);
        m.put("note", s.note == null ? "" : s.note);
        return m;
    }

    public static Signal signalFromMap(Map<String, Object> m) {
        Signal s = new Signal();
        s.domain = Json.str(m, "domain", "");
        s.value = Json.str(m, "value", "");
        s.type = Json.str(m, "type", "direct");
        s.confidence = Json.dbl(m, "confidence", 1.0);
        s.reward = Json.dbl(m, "reward", 1.0);
        s.at = Json.lng(m, "at", 0L);
        Map<String, Object> ctx = Json.map(m.get("context"));
        for (Map.Entry<String, Object> e : ctx.entrySet()) {
            if (e.getValue() instanceof Number n) s.context.put(e.getKey(), n.doubleValue());
        }
        s.note = Json.str(m, "note", "");
        return s;
    }

    // ------------------------------------------------------------------ journal record

    public static final class Event {
        public final int seq;
        public final String type;
        public final long at;
        public final Map<String, Object> payload;
        public final String prevHash;
        public final String hash;

        Event(int seq, String type, long at, Map<String, Object> payload, String prevHash, String hash) {
            this.seq = seq; this.type = type; this.at = at; this.payload = Collections.unmodifiableMap(payload);
            this.prevHash = prevHash; this.hash = hash;
        }

        public String payloadJson() { return Json.stringify(payload); }

        Map<String, Object> toLineMap() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("seq", seq); m.put("type", type); m.put("at", at); m.put("payload", payload);
            m.put("prev", prevHash); m.put("hash", hash);
            return m;
        }

        public Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>(toLineMap());
            return m;
        }
    }

    // ------------------------------------------------------------------ append-only journal

    public static final class Journal {
        public final Path path;
        private final List<Event> events = new ArrayList<>();
        private String lastHash = GENESIS_HASH;

        private Journal(Path path) { this.path = path; }

        /** Read-only journal facade (no events) used by snapshot-only diagnostics/ablations. */
        static Journal emptyReadOnly(Path path) { return new Journal(path); }

        public static Journal create(Path path) {
            try {
                if (path.getParent() != null) Files.createDirectories(path.getParent());
                Files.deleteIfExists(path);
                return new Journal(path);
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }

        public static Journal open(Path path) {
            return readAndVerify(path);
        }

        public static IntegrityReport verify(Path path) {
            try {
                Journal j = readAndVerify(path);
                return new IntegrityReport(true, j.events.size(), j.lastHash, null);
            } catch (RuntimeException e) {
                return new IntegrityReport(false, -1, null, e.getClass().getSimpleName() + ": " + e.getMessage());
            }
        }

        private static Journal readAndVerify(Path path) {
            if (!Files.isRegularFile(path)) throw new CorruptJournalException("journal file not found: " + path);
            List<String> lines;
            try { lines = Files.readAllLines(path, StandardCharsets.UTF_8); }
            catch (IOException e) { throw new UncheckedIOException(e); }
            if (lines.isEmpty()) throw new CorruptJournalException("empty journal");
            Journal j = new Journal(path);
            String prev = GENESIS_HASH;
            int lineNo = 0;
            for (String line : lines) {
                lineNo++;
                if (line == null || line.isBlank()) throw new CorruptJournalException("blank journal line at line " + lineNo);
                Map<String, Object> m;
                try { m = Json.parseObject(line); }
                catch (RuntimeException e) { throw new CorruptJournalException("malformed JSON at line " + lineNo + ": " + e.getMessage()); }
                Object seqO = m.get("seq"), typeO = m.get("type"), atO = m.get("at"), payloadO = m.get("payload");
                Object prevO = m.get("prev"), hashO = m.get("hash");
                if (!(seqO instanceof Number) || !(typeO instanceof String) || !(atO instanceof Number)) {
                    throw new CorruptJournalException("missing seq/type/at fields at line " + lineNo);
                }
                if (!(payloadO instanceof Map<?, ?>) || !(prevO instanceof String) || !(hashO instanceof String)) {
                    throw new CorruptJournalException("missing payload/prev/hash fields at line " + lineNo);
                }
                int seq = ((Number) seqO).intValue();
                long at = ((Number) atO).longValue();
                String type = (String) typeO;
                String prevField = (String) prevO;
                String hashField = (String) hashO;
                @SuppressWarnings("unchecked")
                Map<String, Object> payload = (Map<String, Object>) payloadO;
                if (seq != j.events.size() + 1) throw new CorruptJournalException("sequence discontinuity at line " + lineNo + ": expected " + (j.events.size() + 1) + " got " + seq);
                if (lineNo == 1 && !EV_INIT.equals(type)) throw new CorruptJournalException("first event must be init, got " + type);
                if (lineNo > 1 && EV_INIT.equals(type)) throw new CorruptJournalException("duplicate init event at line " + lineNo);
                if (!prev.equals(prevField)) throw new CorruptJournalException("prev-hash mismatch at seq " + seq);
                String payloadJson = Json.stringify(payload);
                String expected = eventHash(seq, type, at, payloadJson, prevField);
                if (!expected.equals(hashField)) throw new CorruptJournalException("checksum mismatch at seq " + seq + " (expected " + expected.substring(0, 12) + "..., got " + hashField.substring(0, Math.min(12, hashField.length())) + "...)");
                Event ev = new Event(seq, type, at, new LinkedHashMap<>(payload), prevField, hashField);
                j.events.add(ev);
                prev = hashField;
            }
            j.lastHash = prev;
            return j;
        }

        public Event append(String type, long at, Map<String, Object> payload) {
            int seq = events.size() + 1;
            Map<String, Object> p = new LinkedHashMap<>();
            if (payload != null) p.putAll(payload);
            String payloadJson = Json.stringify(p);
            String hash = eventHash(seq, type, at, payloadJson, lastHash);
            Event e = new Event(seq, type, at, p, lastHash, hash);
            try {
                String line = Json.stringify(e.toLineMap()) + "\n";
                Files.writeString(path, line, StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
            events.add(e);
            lastHash = hash;
            return e;
        }

        public int size() { return events.size(); }
        public List<Event> events() { return Collections.unmodifiableList(events); }
        public Event event(int seq) {
            if (seq < 1 || seq > events.size()) throw new IllegalArgumentException("seq out of range: " + seq);
            return events.get(seq - 1);
        }
        public String lastHash() { return lastHash; }
        public long bytes() { try { return Files.size(path); } catch (IOException e) { return -1; } }
    }

    // ------------------------------------------------------------------ effective ledger

    public static final class LedgerOp {
        public final int seq;
        public final String kind; // "observe" | "sample"
        public final Signal signal;
        public final String domain;
        public final long at;
        public final Map<String, Double> context;
        public final String arm;

        private LedgerOp(int seq, String kind, Signal signal, String domain, long at, Map<String, Double> context, String arm) {
            this.seq = seq; this.kind = kind; this.signal = signal; this.domain = domain; this.at = at;
            this.context = context == null ? Collections.emptyMap() : Collections.unmodifiableMap(context); this.arm = arm;
        }

        static LedgerOp observe(int seq, Signal s) { return new LedgerOp(seq, "observe", s, s.domain, s.at, null, null); }
        static LedgerOp sample(int seq, String domain, long at, Map<String, Double> ctx, String arm) {
            return new LedgerOp(seq, "sample", null, domain, at, new LinkedHashMap<>(ctx), arm);
        }

        Map<String, Object> toJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("seq", seq); m.put("kind", kind);
            if ("observe".equals(kind)) m.put("signal", signalToMap(signal));
            else { m.put("domain", domain); m.put("at", at); m.put("context", new LinkedHashMap<>(context)); m.put("arm", arm); }
            return m;
        }

        static LedgerOp fromJson(Map<String, Object> m) {
            int seq = Json.integer(m, "seq", 0);
            String kind = Json.str(m, "kind", "");
            if ("observe".equals(kind)) {
                return observe(seq, signalFromMap(Json.map(m.get("signal"))));
            }
            if ("sample".equals(kind)) {
                LinkedHashMap<String, Double> ctx = new LinkedHashMap<>();
                for (Map.Entry<String, Object> e : Json.map(m.get("context")).entrySet()) if (e.getValue() instanceof Number n) ctx.put(e.getKey(), n.doubleValue());
                return sample(seq, Json.str(m, "domain", ""), Json.lng(m, "at", 0L), ctx, Json.str(m, "arm", null));
            }
            throw new IllegalArgumentException("unknown ledger op kind: " + kind);
        }

        public Map<String, Object> toPublicJson() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("seq", seq); m.put("kind", kind); m.put("domain", domain);
            if ("observe".equals(kind)) { m.put("value", signal.value); m.put("type", signal.type); }
            else { m.put("at", at); m.put("arm", arm); }
            return m;
        }
    }

    // ------------------------------------------------------------------ strategy materialisation

    public static Strategy buildStrategy(String strategyName, long seed) {
        if (strategyName == null) throw new IllegalArgumentException("strategy name required");
        return switch (strategyName) {
            case "rule_based" -> new PersonalAdaptation.RuleBasedStrategy();
            case "bayesian_profile" -> new PersonalAdaptation.BayesianStrategy();
            case "confidence_weighted" -> new PersonalAdaptation.ConfidenceWeightedStrategy();
            case "ema" -> new PersonalAdaptation.EmaStrategy();
            case "time_decay" -> new PersonalAdaptation.TimeDecayStrategy();
            case "adwin_bayesian" -> new PersonalAdaptation.AdwinBayesianStrategy();
            case "contextual_bandit_linucb" -> new PersonalAdaptation.ContextualBanditStrategy();
            case "discounted_linear_thompson" -> new PersonalAdaptation.DiscountedLinearThompsonStrategy(seed);
            default -> throw new IllegalArgumentException("unknown strategy: " + strategyName);
        };
    }

    static final class Explicit {
        final String value; final int sourceSeq;
        Explicit(String value, int sourceSeq) { this.value = value; this.sourceSeq = sourceSeq; }
    }

    // ------------------------------------------------------------------ core state machine

    static final class Core {
        final String strategyName;
        final long seed;
        Strategy strategy;
        boolean paused;
        final LinkedHashMap<String, Explicit> explicit = new LinkedHashMap<>();
        final LinkedHashMap<String, LinkedHashSet<String>> hidden = new LinkedHashMap<>();
        final ArrayList<LedgerOp> ledger = new ArrayList<>();
        long ignoredNonResponses, ignoredWhilePaused, ignoredHidden, explicitOverrides;
        final LinkedHashMap<String, Integer> signalCounts = new LinkedHashMap<>();
        final LinkedHashSet<Integer> retractedEvents = new LinkedHashSet<>();

        Core(String strategyName, long seed) {
            this.strategyName = strategyName; this.seed = seed;
            this.strategy = buildStrategy(strategyName, seed);
        }

        void rebuildStrategy() {
            strategy = buildStrategy(strategyName, seed);
            for (LedgerOp op : ledger) {
                if ("observe".equals(op.kind)) strategy.observe(op.signal);
                else strategy.sampleAction(op.domain, op.at, op.context, new Random(0L));
            }
        }

        boolean isHidden(String domain, String value) {
            Set<String> h = hidden.get(domain);
            return h != null && h.contains(value);
        }

        void setExplicitInternal(String domain, String value, int sourceSeq) {
            explicit.put(domain, new Explicit(value, sourceSeq));
            LinkedHashSet<String> h = hidden.get(domain);
            if (h != null) h.remove(value);
            explicitOverrides++;
        }

        void applyEvent(Event e, boolean replay, Map<String, Object> initPayload) {
            Map<String, Object> p = e.payload;
            switch (e.type) {
                case EV_INIT -> { /* init is applied by the constructor */ }
                case EV_OBSERVE -> {
                    if (paused) { ignoredWhilePaused++; return; }
                    Signal s = signalFromMap(Json.map(p.get("signal")));
                    if (s.isNonResponse()) { ignoredNonResponses++; return; }
                    if (s.isExplicit()) { setExplicitInternal(s.domain, s.value, e.seq); return; }
                    if (isHidden(s.domain, s.value)) { ignoredHidden++; return; }
                    strategy.observe(s);
                    ledger.add(LedgerOp.observe(e.seq, s));
                    signalCounts.merge(s.domain, 1, Integer::sum);
                }
                case EV_CORRECTION, EV_SET_EXPLICIT -> setExplicitInternal(Json.str(p, "domain", ""), Json.str(p, "value", ""), e.seq);
                case EV_CLEAR_EXPLICIT -> explicit.remove(Json.str(p, "domain", ""));
                case EV_DELETE_VALUE -> {
                    String domain = Json.str(p, "domain", ""), value = Json.str(p, "value", "");
                    hidden.computeIfAbsent(domain, k -> new LinkedHashSet<>()).add(value);
                    Explicit ex = explicit.get(domain);
                    if (ex != null && value.equals(ex.value)) explicit.remove(domain);
                    boolean removed = ledger.removeIf(op -> "observe".equals(op.kind) && op.signal.domain.equals(domain) && op.signal.value.equals(value));
                    if (removed) rebuildStrategy();
                }
                case EV_DELETE_DOMAIN -> {
                    String domain = Json.str(p, "domain", "");
                    LinkedHashSet<String> tomb = hidden.computeIfAbsent(domain, k -> new LinkedHashSet<>());
                    for (LedgerOp op : ledger) if ("observe".equals(op.kind) && op.signal.domain.equals(domain)) tomb.add(op.signal.value);
                    Explicit ex = explicit.get(domain);
                    if (ex != null) { tomb.add(ex.value); explicit.remove(domain); }
                    boolean removed = ledger.removeIf(op -> "observe".equals(op.kind) && op.signal.domain.equals(domain));
                    if (removed) rebuildStrategy();
                }
                case EV_DELETE_EVENT -> {
                    int target = Json.integer(p, "target_seq", -1);
                    boolean changed = false;
                    for (int i = ledger.size() - 1; i >= 0; i--) {
                        if (ledger.get(i).seq == target) { ledger.remove(i); changed = true; }
                    }
                    for (Map.Entry<String, Explicit> en : new ArrayList<>(explicit.entrySet())) {
                        if (en.getValue().sourceSeq == target) { explicit.remove(en.getKey()); changed = true; }
                    }
                    if (changed) rebuildStrategy();
                    retractedEvents.add(target);
                }
                case EV_PAUSE -> paused = true;
                case EV_RESUME -> paused = false;
                case EV_ERASE_ALL -> {
                    explicit.clear(); hidden.clear(); ledger.clear(); signalCounts.clear(); retractedEvents.clear();
                    strategy = buildStrategy(strategyName, seed);
                }
                case EV_SAMPLE -> {
                    if (replay) {
                        String domain = Json.str(p, "domain", "");
                        long at = Json.lng(p, "at", 0L);
                        LinkedHashMap<String, Double> ctx = new LinkedHashMap<>();
                        for (Map.Entry<String, Object> en : Json.map(p.get("context")).entrySet()) if (en.getValue() instanceof Number n) ctx.put(en.getKey(), n.doubleValue());
                        String recorded = Json.str(p, "arm", null);
                        String arm = strategy.sampleAction(domain, at, ctx, new Random(0L));
                        if (arm != null) {
                            if (recorded != null && !recorded.equals(arm)) throw new IllegalStateException("non-deterministic sample_action during replay at seq " + e.seq + ": recorded " + recorded + " replayed " + arm);
                            ledger.add(LedgerOp.sample(e.seq, domain, at, ctx, arm));
                        }
                    }
                }
                case EV_ROLLBACK -> { /* handled by replayPrefix / Engine.rollback */ }
                default -> throw new IllegalArgumentException("unknown event type: " + e.type);
            }
        }

        static int rollbackTarget(Event e) {
            int target = Json.integer(e.payload, "target_seq", -1);
            if (target < 1) throw new CorruptJournalException("invalid rollback target at seq " + e.seq);
            return target;
        }

        static Core replayPrefix(List<Event> events, int targetSeq, String strategyName, long seed, int[] budget) {
            if (budget[0]-- <= 0) throw new IllegalStateException("rollback replay step budget exceeded (" + MAX_REPLAY_STEPS + ")");
            if (targetSeq < 1 || targetSeq > events.size()) throw new IllegalArgumentException("replay target out of range: " + targetSeq);
            Core c = new Core(strategyName, seed);
            for (int i = 1; i <= targetSeq; i++) {
                Event e = events.get(i - 1);
                if (EV_INIT.equals(e.type)) continue;
                if (EV_ROLLBACK.equals(e.type)) {
                    int t = rollbackTarget(e);
                    if (t >= e.seq) throw new CorruptJournalException("rollback target must be earlier than rollback event seq at seq " + e.seq);
                    c = replayPrefix(events, t, strategyName, seed, budget);
                } else {
                    c.applyEvent(e, true, null);
                }
            }
            return c;
        }
    }

    // ------------------------------------------------------------------ engine

    public static final class Engine {
        public final String name;
        public final Path dir;
        public final Journal journal;
        public final String strategyName;
        public final long seed;
        public final String journalId;
        private Core core;
        private String restoredVia;
        private Snapshot lastSnapshot;

        private Engine(String name, Path dir, Journal journal, String strategyName, long seed, String journalId, Core core, String restoredVia) {
            this.name = name; this.dir = dir; this.journal = journal; this.strategyName = strategyName; this.seed = seed;
            this.journalId = journalId; this.core = core; this.restoredVia = restoredVia;
        }

        public Path journalPath() { return journal.path; }
        public Path snapshotPath() { return dir.resolve(name + SNAPSHOT_SUFFIX); }
        public int seq() { return journal.size(); }
        public boolean paused() { return core.paused; }
        public Strategy strategy() { return core.strategy; }
        public String restoredVia() { return restoredVia; }
        public List<LedgerOp> ledger() { return Collections.unmodifiableList(core.ledger); }
        public Map<String, String> explicitValues() {
            LinkedHashMap<String, String> m = new LinkedHashMap<>();
            for (Map.Entry<String, Explicit> e : core.explicit.entrySet()) m.put(e.getKey(), e.getValue().value);
            return m;
        }
        public Map<String, List<String>> hiddenValues() {
            LinkedHashMap<String, List<String>> m = new LinkedHashMap<>();
            for (Map.Entry<String, LinkedHashSet<String>> e : core.hidden.entrySet()) m.put(e.getKey(), new ArrayList<>(e.getValue()));
            return m;
        }
        public List<Integer> retractedEvents() { return new ArrayList<>(core.retractedEvents); }
        public long ignoredNonResponses() { return core.ignoredNonResponses; }
        public long ignoredWhilePaused() { return core.ignoredWhilePaused; }
        public long ignoredHidden() { return core.ignoredHidden; }
        public long explicitOverrides() { return core.explicitOverrides; }
        public long journalBytes() { return journal.bytes(); }
        public long snapshotBytes() { try { return Files.isRegularFile(snapshotPath()) ? Files.size(snapshotPath()) : -1L; } catch (IOException e) { return -1L; } }
        public Snapshot lastSnapshot() { return lastSnapshot; }

        // ---------------------------------------------------------- factories

        public static Engine create(Path dir, String name, String strategyName, long seed) {
            if (name == null || name.isBlank()) throw new IllegalArgumentException("name required");
            try { Files.createDirectories(dir); } catch (IOException e) { throw new UncheckedIOException(e); }
            Path jp = dir.resolve(name + JOURNAL_SUFFIX);
            deleteIfExists(dir.resolve(name + SNAPSHOT_SUFFIX));
            Journal j = Journal.create(jp);
            String journalId = UUID.randomUUID().toString();
            LinkedHashMap<String, Object> init = new LinkedHashMap<>();
            init.put("schema", SCHEMA_VERSION); init.put("journal_id", journalId); init.put("strategy", strategyName); init.put("seed", seed);
            j.append(EV_INIT, 0L, init);
            Core c = new Core(strategyName, seed);
            return new Engine(name, dir, j, strategyName, seed, journalId, c, "created");
        }

        /** Restore using the snapshot + journal tail when a snapshot exists, else full journal replay. */
        public static Engine restore(Path dir, String name) {
            Path sp = dir.resolve(name + SNAPSHOT_SUFFIX);
            if (Files.isRegularFile(sp)) return restoreFromSnapshot(dir, name);
            return restoreFromJournal(dir, name);
        }

        /** Full deterministic materialisation from journal events 1..N (verifies integrity first). */
        public static Engine restoreFromJournal(Path dir, String name) {
            Path jp = dir.resolve(name + JOURNAL_SUFFIX);
            Journal j = Journal.open(jp);
            Map<String, Object> init = j.event(1).payload;
            String strategyName = Json.str(init, "strategy", "");
            long seed = Json.lng(init, "seed", DEFAULT_SEED);
            String journalId = Json.str(init, "journal_id", "");
            int[] budget = {MAX_REPLAY_STEPS};
            Core c = Core.replayPrefix(j.events(), j.size(), strategyName, seed, budget);
            Engine en = new Engine(name, dir, j, strategyName, seed, journalId, c, "journal_full_replay");
            return en;
        }

        /** Restore from snapshot (checksum + journal anchor verified) then replay the journal tail. */
        public static Engine restoreFromSnapshot(Path dir, String name) {
            Path sp = dir.resolve(name + SNAPSHOT_SUFFIX);
            Path jp = dir.resolve(name + JOURNAL_SUFFIX);
            Map<String, Object> snap = readSnapshotFile(sp);
            int snapSeq = Json.integer(snap, "seq", -1);
            String snapHash = Json.str(snap, "journal_hash", "");
            String snapJournalId = Json.str(snap, "journal_id", "");
            String snapStrategy = Json.str(snap, "strategy", "");
            long snapSeed = Json.lng(snap, "seed", DEFAULT_SEED);
            Journal j = Journal.open(jp);
            Map<String, Object> init = j.event(1).payload;
            String journalId = Json.str(init, "journal_id", "");
            if (!journalId.equals(snapJournalId)) throw new CorruptSnapshotException("snapshot journal_id does not match journal init event");
            if (snapSeq < 1 || snapSeq > j.size()) throw new CorruptSnapshotException("snapshot seq " + snapSeq + " outside journal range 1.." + j.size());
            if (!j.event(snapSeq).hash.equals(snapHash)) throw new CorruptSnapshotException("snapshot anchor hash does not match journal event at seq " + snapSeq);
            String strategyName = Json.str(init, "strategy", "");
            long seed = Json.lng(init, "seed", DEFAULT_SEED);
            if (!strategyName.equals(snapStrategy) || snapSeed != seed) throw new CorruptSnapshotException("snapshot strategy/seed does not match journal init event");
            // Any rollback in the tail needs full history for time-travel semantics -> fall back.
            for (int i = snapSeq + 1; i <= j.size(); i++) {
                if (EV_ROLLBACK.equals(j.event(i).type)) {
                    Engine full = restoreFromJournal(dir, name);
                    full.restoredVia = "journal_fallback_after_snapshot_rollback";
                    return full;
                }
            }
            Map<String, Object> st = Json.map(snap.get("state"));
            Core c = coreFromSnapshotState(st, strategyName, seed);
            Engine en = new Engine(name, dir, j, strategyName, seed, journalId, c, "snapshot_plus_tail");
            for (int i = snapSeq + 1; i <= j.size(); i++) c.applyEvent(j.event(i), true, init);
            return en;
        }

        /** Restore from the snapshot file alone (no journal verification, read-only result; used for ablations/diagnostics). */
        public static Engine restoreSnapshotOnly(Path snapshotFile) {
            Map<String, Object> snap = readSnapshotFile(snapshotFile);
            String strategyName = Json.str(snap, "strategy", "");
            long seed = Json.lng(snap, "seed", DEFAULT_SEED);
            Core c = coreFromSnapshotState(Json.map(snap.get("state")), strategyName, seed);
            int snapSeq = Json.integer(snap, "seq", -1);
            Journal dummy = Journal.emptyReadOnly(snapshotFile);
            Engine en = new Engine(snapshotFile.getFileName().toString(), snapshotFile.getParent(), dummy, strategyName, seed, Json.str(snap, "journal_id", ""), c, "snapshot_only");
            en.snapshotOnlySeq = snapSeq;
            return en;
        }
        private int snapshotOnlySeq = -1;
        public int snapshotOnlySeq() { return snapshotOnlySeq; }

        // ---------------------------------------------------------- snapshot write / parse

        private static Map<String, Object> readSnapshotFile(Path sp) {
            if (!Files.isRegularFile(sp)) throw new CorruptSnapshotException("snapshot file not found: " + sp);
            String text;
            try { text = Files.readString(sp, StandardCharsets.UTF_8); } catch (IOException e) { throw new UncheckedIOException(e); }
            Map<String, Object> root;
            try { root = Json.parseObject(text); } catch (RuntimeException e) { throw new CorruptSnapshotException("snapshot is not valid JSON: " + e.getMessage()); }
            Object checksum = root.get("checksum");
            if (!(checksum instanceof String cs) || cs.isEmpty()) throw new CorruptSnapshotException("snapshot checksum missing");
            Map<String, Object> body = new LinkedHashMap<>(root);
            body.remove("checksum");
            String computed = sha256Hex(Json.stringify(body));
            if (!computed.equals(cs)) throw new CorruptSnapshotException("snapshot checksum mismatch");
            if (Json.integer(root, "schema", -1) != SCHEMA_VERSION) throw new CorruptSnapshotException("unsupported snapshot schema");
            return root;
        }

        private static Core coreFromSnapshotState(Map<String, Object> st, String strategyName, long seed) {
            Core c = new Core(strategyName, seed);
            c.paused = Boolean.TRUE.equals(st.get("paused"));
            for (Map.Entry<String, Object> e : Json.map(st.get("explicit")).entrySet()) {
                Map<String, Object> ex = Json.map(e.getValue());
                c.explicit.put(e.getKey(), new Explicit(Json.str(ex, "value", ""), Json.integer(ex, "source_seq", 0)));
            }
            for (Map.Entry<String, Object> e : Json.map(st.get("hidden")).entrySet()) {
                LinkedHashSet<String> h = new LinkedHashSet<>();
                if (e.getValue() instanceof List<?> l) for (Object o : l) h.add(String.valueOf(o));
                c.hidden.put(e.getKey(), h);
            }
            for (Object o : Json.list(st, "ledger")) c.ledger.add(LedgerOp.fromJson(Json.map(o)));
            c.ignoredNonResponses = Json.lng(st, "ignored_non_responses", 0L);
            c.ignoredWhilePaused = Json.lng(st, "ignored_while_paused", 0L);
            c.ignoredHidden = Json.lng(st, "ignored_hidden", 0L);
            c.explicitOverrides = Json.lng(st, "explicit_overrides", 0L);
            for (Map.Entry<String, Object> e : Json.map(st.get("signal_counts")).entrySet()) c.signalCounts.put(e.getKey(), numInt(e.getValue(), 0));
            for (Object o : Json.list(st, "retracted_events")) c.retractedEvents.add(numInt(o, 0));
            // materialise the strategy from the compacted effective ledger
            c.rebuildStrategy();
            return c;
        }

        public Snapshot writeSnapshot(long at) {
            int seq = journal.size();
            String jHash = journal.event(seq).hash;
            LinkedHashMap<String, Object> state = new LinkedHashMap<>();
            state.put("paused", core.paused);
            LinkedHashMap<String, Object> ex = new LinkedHashMap<>();
            for (Map.Entry<String, Explicit> e : core.explicit.entrySet()) {
                LinkedHashMap<String, Object> x = new LinkedHashMap<>();
                x.put("value", e.getValue().value); x.put("source_seq", e.getValue().sourceSeq);
                ex.put(e.getKey(), x);
            }
            state.put("explicit", ex);
            LinkedHashMap<String, Object> hid = new LinkedHashMap<>();
            for (Map.Entry<String, LinkedHashSet<String>> e : core.hidden.entrySet()) hid.put(e.getKey(), new ArrayList<>(e.getValue()));
            state.put("hidden", hid);
            List<Object> l = new ArrayList<>();
            for (LedgerOp op : core.ledger) l.add(op.toJson());
            state.put("ledger", l);
            state.put("ignored_non_responses", core.ignoredNonResponses);
            state.put("ignored_while_paused", core.ignoredWhilePaused);
            state.put("ignored_hidden", core.ignoredHidden);
            state.put("explicit_overrides", core.explicitOverrides);
            state.put("signal_counts", new LinkedHashMap<>(core.signalCounts));
            state.put("retracted_events", new ArrayList<>(core.retractedEvents));

            LinkedHashMap<String, Object> body = new LinkedHashMap<>();
            body.put("schema", SCHEMA_VERSION); body.put("journal_id", journalId); body.put("strategy", strategyName); body.put("seed", seed);
            body.put("seq", seq); body.put("journal_hash", jHash); body.put("state", state);
            String checksum = sha256Hex(Json.stringify(body));
            LinkedHashMap<String, Object> root = new LinkedHashMap<>(body);
            root.put("checksum", checksum);
            String text = Json.stringify(root);
            Path sp = snapshotPath();
            try {
                if (sp.getParent() != null) Files.createDirectories(sp.getParent());
                Path tmp = sp.resolveSibling(name + SNAPSHOT_SUFFIX + ".tmp");
                Files.writeString(tmp, text, StandardCharsets.UTF_8);
                try { Files.move(tmp, sp, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE); }
                catch (AtomicMoveNotSupportedException ex2) { Files.move(tmp, sp, StandardCopyOption.REPLACE_EXISTING); }
                lastSnapshot = new Snapshot(sp, seq, jHash, checksum, Files.size(sp), core.ledger.size());
                return lastSnapshot;
            } catch (IOException e) { throw new UncheckedIOException(e); }
        }

        // ---------------------------------------------------------- commands (append + apply)

        private void applyAppended(Event e) {
            if (EV_ROLLBACK.equals(e.type)) return; // handled by rollback()
            core.applyEvent(e, false, null);
        }

        public void observe(Signal s) {
            if (s == null) throw new IllegalArgumentException("signal required");
            Event e = journal.append(EV_OBSERVE, s.at, payload("signal", signalToMap(s)));
            applyAppended(e);
        }

        /** Explicit correction: overrides learned estimates and records which explicit value it superseded. */
        public void correct(String domain, String value, long at) {
            if (domain == null || value == null) throw new IllegalArgumentException("domain/value required");
            Explicit old = core.explicit.get(domain);
            LinkedHashMap<String, Object> p = new LinkedHashMap<>();
            p.put("domain", domain); p.put("value", value); p.put("at", at); p.put("supersedes", old == null ? "" : old.value);
            Event e = journal.append(EV_CORRECTION, at, p);
            applyAppended(e);
        }

        public void setExplicit(String domain, String value, long at) {
            if (domain == null || value == null) throw new IllegalArgumentException("domain/value required");
            Event e = journal.append(EV_SET_EXPLICIT, at, payload("domain", domain, "value", value, "at", at));
            applyAppended(e);
        }

        public void clearExplicit(String domain, long at) {
            Event e = journal.append(EV_CLEAR_EXPLICIT, at, payload("domain", domain, "at", at));
            applyAppended(e);
        }

        public void deleteValue(String domain, String value, long at) {
            if (domain == null || value == null) throw new IllegalArgumentException("domain/value required");
            Event e = journal.append(EV_DELETE_VALUE, at, payload("domain", domain, "value", value, "at", at));
            applyAppended(e);
        }

        public void deleteDomain(String domain, long at) {
            if (domain == null) throw new IllegalArgumentException("domain required");
            Event e = journal.append(EV_DELETE_DOMAIN, at, payload("domain", domain, "at", at));
            applyAppended(e);
        }

        /**
         * Retracts the effect of an earlier evidence event (observe or sample_action), or clears an
         * explicit setting whose source is {@code targetSeq}. Journal-level events (delete, pause,
         * rollback, erase, init) are not retractable this way — use {@link #rollback(int, long)}
         * for time travel. Recorded as an appended {@code delete_event} event for audit.
         */
        public void deleteEvent(int targetSeq, long at) {
            int n = journal.size();
            if (targetSeq < 2 || targetSeq > n) throw new IllegalArgumentException("targetSeq must be an existing non-init event seq in [2, " + n + "], got " + targetSeq);
            Event target = journal.event(targetSeq);
            if (!(EV_OBSERVE.equals(target.type) || EV_SAMPLE.equals(target.type) || EV_CORRECTION.equals(target.type)
                    || EV_SET_EXPLICIT.equals(target.type))) {
                throw new IllegalArgumentException("event at seq " + targetSeq + " (" + target.type + ") is not retractable; supported: observe, sample_action, correction, set_explicit");
            }
            Event e = journal.append(EV_DELETE_EVENT, at, payload("target_seq", targetSeq, "at", at));
            applyAppended(e);
        }

        public void pause(long at) { applyAppended(journal.append(EV_PAUSE, at, payload("at", at))); }
        public void resume(long at) { applyAppended(journal.append(EV_RESUME, at, payload("at", at))); }

        public void eraseAll(long at) { applyAppended(journal.append(EV_ERASE_ALL, at, payload("at", at))); }

        /**
         * Appends a rollback event and restores the exact logical state after journal prefix
         * 1..targetSeq. Audit events after targetSeq stay in the journal.
         */
        public void rollback(int targetSeq, long at) {
            int n = journal.size();
            if (targetSeq < 1 || targetSeq > n) throw new IllegalArgumentException("rollback target must be in [1, " + n + "], got " + targetSeq);
            Event e = journal.append(EV_ROLLBACK, at, payload("target_seq", targetSeq, "from_seq", n, "at", at));
            int[] budget = {MAX_REPLAY_STEPS};
            core = Core.replayPrefix(journal.events(), targetSeq, strategyName, seed, budget);
            restoredVia = "rollback_to_" + targetSeq;
            // e.seq == journal.size() == n+1; logical state equals replayPrefix(targetSeq)
        }

        /** Bandit action selection, journalled so RNG state is reconstructed exactly on replay. */
        public String sampleAction(String domain, long now, Map<String, Double> context) {
            LinkedHashMap<String, Double> ctx = new LinkedHashMap<>();
            if (context != null) ctx.putAll(context);
            String arm = core.strategy.sampleAction(domain, now, ctx, new Random(0L));
            Event e = journal.append(EV_SAMPLE, now, payload("domain", domain, "at", now, "context", ctx, "arm", arm));
            if (arm != null) core.ledger.add(LedgerOp.sample(e.seq, domain, now, ctx, arm));
            return arm;
        }

        // ---------------------------------------------------------- queries

        public Estimate predict(String domain, long now) { return predict(domain, now, null); }

        /** Mirrors PersonalAdaptation.Controller.predict: explicit > learned > hidden-value filtering. */
        public Estimate predict(String domain, long now, Map<String, Double> context) {
            Explicit ex = core.explicit.get(domain);
            if (ex != null) {
                Estimate e = new Estimate(); e.domain = domain; e.topValue = ex.value; e.confidence = 1.0;
                e.abstain = false; e.reason = "explicit_user_setting"; e.source = "explicit"; e.scores.put(ex.value, 1.0);
                return e;
            }
            Estimate e = core.strategy.predict(domain, now, context);
            if (e == null) { e = new Estimate(); e.domain = domain; }
            Set<String> h = core.hidden.get(domain);
            if (h != null && !h.isEmpty()) {
                boolean any = false;
                LinkedHashMap<String, Double> filtered = new LinkedHashMap<>();
                for (Map.Entry<String, Double> en : e.scores.entrySet()) if (!h.contains(en.getKey())) { filtered.put(en.getKey(), en.getValue()); any = true; }
                if (!any) return PersonalAdaptation.failed(domain, "deleted_values_only");
                double sum = 0; for (double v : filtered.values()) sum += Math.max(0, v);
                LinkedHashMap<String, Double> norm = new LinkedHashMap<>();
                if (sum > 1e-12) for (Map.Entry<String, Double> en : filtered.entrySet()) norm.put(en.getKey(), round4(Math.max(0, en.getValue()) / sum));
                double best = -1; String top = "";
                for (Map.Entry<String, Double> en : norm.entrySet()) if (en.getValue() > best) { best = en.getValue(); top = en.getKey(); }
                if (e.topValue == null || h.contains(e.topValue)) { e.topValue = top; e.confidence = best; }
                e.scores = norm;
            }
            return e;
        }

        private static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }

        public Map<String, Object> inspect() {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("name", name); m.put("strategy_name", strategyName); m.put("seed", seed); m.put("journal_id", journalId);
            m.put("seq", journal.size()); m.put("last_journal_hash", journal.lastHash());
            m.put("paused", core.paused);
            LinkedHashMap<String, Object> ex = new LinkedHashMap<>();
            for (Map.Entry<String, Explicit> e : core.explicit.entrySet()) ex.put(e.getKey(), e.getValue().value);
            m.put("explicit", ex);
            LinkedHashMap<String, Object> hid = new LinkedHashMap<>();
            for (Map.Entry<String, LinkedHashSet<String>> e : core.hidden.entrySet()) hid.put(e.getKey(), new ArrayList<>(e.getValue()));
            m.put("hidden_values", hid);
            List<Map<String, Object>> led = new ArrayList<>();
            for (LedgerOp op : core.ledger) led.add(op.toPublicJson());
            m.put("ledger", led);
            m.put("ledger_size", core.ledger.size());
            m.put("ignored_nonresponses", core.ignoredNonResponses);
            m.put("ignored_while_paused", core.ignoredWhilePaused);
            m.put("ignored_hidden", core.ignoredHidden);
            m.put("explicit_overrides", core.explicitOverrides);
            m.put("signal_counts", new LinkedHashMap<>(core.signalCounts));
            m.put("retracted_events", new ArrayList<>(core.retractedEvents));
            m.put("strategy", core.strategy.describe());
            m.put("journal_bytes", journal.bytes());
            m.put("snapshot_bytes", snapshotBytes());
            m.put("restored_via", restoredVia);
            return m;
        }

        /** Prediction vector over probe domains (and contexts for contextual bandits) used for equivalence checks. */
        public Map<String, Object> predictionFingerprint(List<String> domains, List<Map<String, Double>> contexts, long now) {
            LinkedHashMap<String, Object> out = new LinkedHashMap<>();
            for (String d : domains) {
                if (contexts == null || contexts.isEmpty()) out.put(d, predict(d, now).toJson());
                else {
                    List<Object> list = new ArrayList<>();
                    for (Map<String, Double> c : contexts) list.add(predict(d, now, c).toJson());
                    out.put(d, list);
                }
            }
            return out;
        }
    }

    // small helper on Files to keep create() readable
    private static void deleteIfExists(Path p) {
        try { Files.deleteIfExists(p); } catch (IOException e) { throw new UncheckedIOException(e); }
    }
}
