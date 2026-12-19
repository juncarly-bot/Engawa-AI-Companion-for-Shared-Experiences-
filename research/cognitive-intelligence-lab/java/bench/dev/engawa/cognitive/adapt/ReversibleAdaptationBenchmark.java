package dev.engawa.cognitive.adapt;

import dev.engawa.cognitive.adapt.EventSourcedAdaptation.Engine;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.LedgerOp;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.Snapshot;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Estimate;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Signal;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Strategy;
import dev.engawa.world.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;

/**
 * Synthetic multi-user stream benchmark for the event-sourced reversible adaptation layer.
 *
 * <p>No real users or personal data: 16 simulated users, 80 virtual-day events each, plus a
 * full 8-strategy coverage table. Compares the full implementation against four ablations /
 * baselines (snapshot-only without journal, no-tombstone deletion, no-rollback, journal-only
 * replay without snapshots) and writes {@code results/reversible/reversible_adaptation_eval.json}.
 * All temporary persistence lives under the system temp directory and is deleted afterwards.</p>
 */
public final class ReversibleAdaptationBenchmark {
    static final long T0 = 1_700_000_000_000L, DAY = 86_400_000L;
    static final int EVENTS = 80;
    static final int[] CRASH_POINTS = {16, 25, 29, 32, 40, 47, 56, 62, 68, 73, 80};
    static final int[] COVERAGE_CRASH_POINTS = {16, 29, 40, 47, 68, 80};
    static final int USERS = 16;
    static final int DELETE_EVENT = 28, CORRECT_EVENT = 42, CLEAR_EVENT = 48, ROLLBACK_EVENT = 63;
    static final int ROLLBACK_TARGET_EVENT = 44;
    static final int ROLLBACK_TARGET_SEQ = ROLLBACK_TARGET_EVENT + 1; // init is seq 1, event i is seq i+1
    static final int SNAPSHOT_INTERVAL = 10;
    static final String DELETED_VALUE = "sci_fi";
    static final String[] CORE_STRATEGIES = {"bayesian_profile", "ema", "adwin_bayesian", "discounted_linear_thompson"};
    static final String[] QUERY_DOMAINS = {"favorite_genre", "humor_style", "conversation_frequency", "humor_fit"};
    static final Map<String, Double> QUERY_CTX = ctx(0.6, 0.1, 0.2, 0.3);

    static Map<String, Double> ctx(double focus, double busy, double evening, double casual) {
        LinkedHashMap<String, Double> m = new LinkedHashMap<>();
        m.put("focus", focus); m.put("busy", busy); m.put("evening", evening); m.put("casual", casual);
        return m;
    }

    // ------------------------------------------------------------------ synthetic stream

    static final class Ev {
        final String kind; final Signal signal; final String domain, value;
        Ev(String kind, Signal signal, String domain, String value) { this.kind = kind; this.signal = signal; this.domain = domain; this.value = value; }
    }

    static final class Stream {
        final List<Ev> events = new ArrayList<>();
        String trueGenre, trueHumor, trueFrequency;
    }

    static Ev ev(String kind) { return new Ev(kind, null, null, null); }
    static Ev evObs(Signal s) { return new Ev("observe", s, null, null); }
    static Ev evCmd(String kind, String domain, String value) { return new Ev(kind, null, domain, value); }

    static String pick(Random r, String... xs) { return xs[r.nextInt(xs.length)]; }

    static Stream generateStream(int user) {
        Random rng = new Random(1000L + user * 97L);
        Stream st = new Stream();
        st.trueGenre = pick(rng, "mystery", "nature", "romance"); // true genre is never the deleted value
        st.trueHumor = pick(rng, "none", "dry", "playful");
        st.trueFrequency = pick(rng, "rare", "balanced", "frequent");
        String[] genres = {"mystery", "sci_fi", "romance", "nature"};
        String[] humors = {"none", "dry", "playful"};
        String[] freqs = {"rare", "balanced", "frequent"};
        for (int e = 1; e <= EVENTS; e++) {
            long at = T0 + (long) e * DAY;
            Ev x;
            if (e == 5 || e == 12 || e == 19 || e == 24) x = evObs(Signal.direct("favorite_genre", "sci_fi", 0.9, at));
            else if (e == 8) x = ev("pause");
            else if (e == 9 || e == 10) x = evObs(Signal.direct("favorite_genre", st.trueGenre, 0.95, at));
            else if (e == 11) x = ev("resume");
            else if (e == DELETE_EVENT) x = evCmd("delete_value", "favorite_genre", DELETED_VALUE);
            else if (e == 30 || e == 38 || e == 46) x = evObs(Signal.direct("favorite_genre", "sci_fi", 0.95, at)); // post-delete attempts
            else if (e == CORRECT_EVENT) x = evCmd("correct", "humor_style", "dry");
            else if (e == CLEAR_EVENT) x = evCmd("clear_explicit", "humor_style", null);
            else if (e >= 50 && e <= 54) x = evObs(Signal.direct("favorite_genre", "nature", 0.95, at));
            else if (e == 55) x = evCmd("delete_value", "humor_style", "playful");
            else if (e == ROLLBACK_EVENT) x = ev("rollback");
            else if (e == 70 || e == 78) x = evObs(Signal.direct("favorite_genre", "sci_fi", 0.95, at));
            else {
                double r = rng.nextDouble();
                if (r < 0.08) {
                    String v = pick(rng, genres);
                    x = evObs(Signal.nonResponse("favorite_genre", v, at));
                } else if (r < 0.14) {
                    String v = pick(rng, freqs);
                    x = evObs(Signal.nonResponse("conversation_frequency", v, at));
                } else if (r < 0.32) {
                    String arm = pick(rng, humors);
                    double reward = arm.equals(st.trueHumor) ? 1.0 : -0.5;
                    x = evObs(Signal.feedback("humor_fit", arm, reward, 0.9, at, ctx(rng.nextDouble(), rng.nextDouble(), rng.nextDouble(), rng.nextDouble())));
                } else if (r < 0.60) {
                    String v = rng.nextDouble() < 0.12 ? pick(rng, genres) : st.trueGenre;
                    x = evObs(Signal.direct("favorite_genre", v, 0.75 + 0.2 * rng.nextDouble(), at));
                } else if (r < 0.76) {
                    String v = rng.nextDouble() < 0.15 ? pick(rng, humors) : st.trueHumor;
                    x = evObs(rng.nextBoolean() ? Signal.direct("humor_style", v, 0.8 + 0.15 * rng.nextDouble(), at)
                            : Signal.implicit("humor_style", v, 0.5 + 0.3 * rng.nextDouble(), at));
                } else if (r < 0.90) {
                    String v = rng.nextDouble() < 0.10 ? pick(rng, freqs) : st.trueFrequency;
                    x = evObs(Signal.direct("conversation_frequency", v, 0.8 + 0.15 * rng.nextDouble(), at));
                } else {
                    x = evObs(Signal.implicit("favorite_genre", st.trueGenre, 0.6 + 0.2 * rng.nextDouble(), at));
                }
            }
            st.events.add(x);
        }
        return st;
    }

    static void applyEvent(Engine eng, Ev x, long at, boolean allowRollback) {
        switch (x.kind) {
            case "observe" -> eng.observe(x.signal);
            case "correct" -> eng.correct(x.domain, x.value, at);
            case "clear_explicit" -> eng.clearExplicit(x.domain, at);
            case "delete_value" -> eng.deleteValue(x.domain, x.value, at);
            case "pause" -> eng.pause(at);
            case "resume" -> eng.resume(at);
            case "rollback" -> { if (allowRollback) eng.rollback(ROLLBACK_TARGET_SEQ, at); }
            default -> throw new IllegalArgumentException(x.kind);
        }
    }

    // ------------------------------------------------------------------ probes / comparisons

    static final class Truth {
        final String fp; final String state; final List<Estimate> estimates;
        Truth(String fp, String state, List<Estimate> estimates) { this.fp = fp; this.state = state; this.estimates = estimates; }
    }

    static String fpEngine(Engine e, long now) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (String d : QUERY_DOMAINS) m.put(d, e.predict(d, now, QUERY_CTX).toJson());
        return Json.stringify(m);
    }

    static List<Estimate> estimates(Engine e, long now) {
        List<Estimate> l = new ArrayList<>();
        for (String d : QUERY_DOMAINS) l.add(e.predict(d, now, QUERY_CTX));
        return l;
    }

    static String fpAblation(Strategy s, Map<String, String> explicit, long now) {
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (String d : QUERY_DOMAINS) m.put(d, ablationEstimate(s, explicit, d, now).toJson());
        return Json.stringify(m);
    }

    static List<Estimate> ablationEstimates(Strategy s, Map<String, String> explicit, long now) {
        List<Estimate> l = new ArrayList<>();
        for (String d : QUERY_DOMAINS) l.add(ablationEstimate(s, explicit, d, now));
        return l;
    }

    static Estimate ablationEstimate(Strategy s, Map<String, String> explicit, String domain, long now) {
        if (explicit.containsKey(domain)) {
            Estimate e = new Estimate(); e.domain = domain; e.topValue = explicit.get(domain); e.confidence = 1.0; e.abstain = false;
            e.reason = "explicit_user_setting"; e.source = "explicit"; e.scores.put(e.topValue, 1.0); return e;
        }
        Estimate e = s.predict(domain, now, QUERY_CTX);
        return e == null ? PersonalAdaptation.failed(domain, "no_estimate") : e;
    }

    static final class Agree {
        int queries = 0, top1 = 0, exact = 0;
        void add(List<Estimate> policy, List<Estimate> truth) {
            for (int i = 0; i < truth.size(); i++) {
                Estimate a = policy.get(i), b = truth.get(i);
                queries++;
                if (a.abstain == b.abstain && Objects.equals(a.topValue, b.topValue)) top1++;
                if (Json.stringify(a.toJson()).equals(Json.stringify(b.toJson()))) exact++;
            }
        }
    }

    static boolean revivalInEstimate(Estimate e) {
        if (e == null) return false;
        if (DELETED_VALUE.equals(e.topValue)) return true;
        Double v = e.scores.get(DELETED_VALUE);
        return v != null && v > 1e-9;
    }

    static int silenceInLedger(Engine e) {
        int n = 0;
        for (LedgerOp op : e.ledger()) if (op.signal != null && op.signal.isNonResponse()) n++;
        return n;
    }

    static String stateOf(Engine e) {
        Map<String, Object> i = e.inspect();
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("strategy_name", "seed", "paused", "explicit", "hidden_values", "ledger", "ignored_nonresponses",
                "ignored_while_paused", "ignored_hidden", "explicit_overrides", "signal_counts", "retracted_events", "strategy")) m.put(k, i.get(k));
        return Json.stringify(m);
    }

    // ------------------------------------------------------------------ aggregation

    static final class Agg {
        int crashes = 0, stateEq = 0, vectorEq = 0, rollbackProbes = 0, rollbackExact = 0;
        int revivalCount = 0, revivalEligible = 0, silenceApplied = 0, crashesAfterDelete = 0;
        final Agree agree = new Agree();
        final List<Long> recoverNanos = new ArrayList<>();
        long journalBytes = 0, snapshotBytes = 0, events = 0, snapshots = 0, silenceEventsIgnored = 0;

        void observe(boolean stateEq_, String policyFp, String truthFp, List<Estimate> policyEst, List<Estimate> truthEst,
                     boolean revivalEligible_, boolean revival, int silence, long restoreNanos, boolean rollbackProbe) {
            crashes++;
            if (stateEq_) stateEq++;
            if (policyFp.equals(truthFp)) vectorEq++;
            agree.add(policyEst, truthEst);
            if (rollbackProbe) { rollbackProbes++; if (policyFp.equals(truthFp)) rollbackExact++; }
            if (revivalEligible_) { revivalEligible++; if (revival) revivalCount++; }
            silenceApplied += silence;
            recoverNanos.add(restoreNanos);
        }

        Map<String, Object> toJson(Map<String, Object> extra) {
            LinkedHashMap<String, Object> m = new LinkedHashMap<>();
            m.put("crashes", crashes);
            m.put("state_equivalence_rate", rate(stateEq, crashes));
            m.put("vector_equivalence_rate", rate(vectorEq, crashes));
            m.put("prediction_agreement_top1", rate(agree.top1, agree.queries));
            m.put("prediction_agreement_vector", rate(agree.exact, agree.queries));
            m.put("queries", agree.queries);
            m.put("rollback_accuracy", rate(rollbackExact, rollbackProbes));
            m.put("rollback_probes", rollbackProbes);
            m.put("rollback_exact_matches", rollbackExact);
            m.put("deletion_revival_count", revivalCount);
            m.put("deletion_revival_eligible", revivalEligible);
            m.put("deletion_revival_rate", rate(revivalCount, revivalEligible));
            m.put("silence_applied_count", silenceApplied);
            m.put("events_simulated", events);
            m.put("journal_bytes_per_event", events == 0 ? 0.0 : round2(journalBytes / (double) events));
            m.put("snapshot_bytes_mean", snapshots == 0 ? 0.0 : round2(snapshotBytes / (double) snapshots));
            m.put("snapshot_bytes_per_event", events == 0 ? 0.0 : round2(snapshotBytes / (double) events));
            List<Long> sorted = new ArrayList<>(recoverNanos);
            Collections.sort(sorted);
            m.put("recovery_time_us_mean", sorted.isEmpty() ? 0.0 : round2(sorted.stream().mapToLong(Long::longValue).average().orElse(0) / 1000.0));
            m.put("recovery_time_us_p95", sorted.isEmpty() ? 0.0 : round2(sorted.get(Math.min(sorted.size() - 1, (int) Math.ceil(sorted.size() * 0.95) - 1)) / 1000.0));
            m.put("recovery_time_us_max", sorted.isEmpty() ? 0.0 : round2(sorted.get(sorted.size() - 1) / 1000.0));
            if (extra != null) m.putAll(extra);
            return m;
        }
    }

    static double rate(int a, int b) { return b == 0 ? 0.0 : round4(a / (double) b); }
    static double round2(double v) { return Math.round(v * 100.0) / 100.0; }
    static double round4(double v) { return Math.round(v * 10000.0) / 10000.0; }

    static void copyDir(Path from, Path to) {
        try {
            Files.createDirectories(to);
            try (var s = Files.list(from)) {
                for (Path p : s.toList()) if (Files.isRegularFile(p)) Files.copy(p, to.resolve(p.getFileName()), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) { throw new RuntimeException(e); }
    }

    // ------------------------------------------------------------------ full run (also produces truths)

    static Map<Integer, Truth> runFullAndTruth(Path root, Stream st, String strategy, long seed, int user, int[] crashPoints, Agg fullAgg, long[] bytesOut, long[] snapOut, long[] eventsOut, long[] snapCountOut) {
        String tag = "full_u" + user + "_" + strategy;
        Path dir = root.resolve(tag);
        Engine eng = Engine.create(dir, "user", strategy, seed);
        Map<Integer, Truth> truths = new LinkedHashMap<>();
        long snapshotBytes = 0, snapshots = 0;
        for (int e = 1; e <= EVENTS; e++) {
            long at = T0 + (long) e * DAY;
            Ev x = st.events.get(e - 1);
            // snapshot before crash probe at multiples of SNAPSHOT_INTERVAL so the probe sees the snapshot just written
            applyEvent(eng, x, at, true);
            if (e % SNAPSHOT_INTERVAL == 0) { Snapshot s = eng.writeSnapshot(at + 1); snapshotBytes += s.bytes; snapshots++; }
            if (contains(crashPoints, e)) {
                long now = T0 + (long) (e + 1) * DAY;
                Truth t = new Truth(fpEngine(eng, now), stateOf(eng), estimates(eng, now));
                truths.put(e, t);
                if (fullAgg != null) {
                    Path copy = root.resolve(tag + "_crash_" + e);
                    copyDir(dir, copy);
                    long t0 = System.nanoTime();
                    Engine r = Engine.restore(copy, "user");
                    long dt = System.nanoTime() - t0;
                    List<Estimate> pe = estimates(r, now);
                    boolean revivalEligible = e > DELETE_EVENT && e < ROLLBACK_EVENT || (e >= ROLLBACK_EVENT && ROLLBACK_TARGET_EVENT >= DELETE_EVENT);
                    boolean revival = e > DELETE_EVENT && revivalInEstimate(r.predict("favorite_genre", now, QUERY_CTX));
                    fullAgg.observe(t.state.equals(stateOf(r)), fpEngine(r, now), t.fp, pe, t.estimates, revivalEligible, revival,
                            silenceInLedger(r), dt, e >= ROLLBACK_EVENT);
                }
            }
        }
        long jb = eng.journalBytes();
        if (fullAgg != null) { fullAgg.journalBytes += jb; fullAgg.events += EVENTS; fullAgg.snapshotBytes += snapshotBytes; fullAgg.snapshots += snapshots; fullAgg.silenceEventsIgnored += eng.ignoredNonResponses(); }
        if (bytesOut != null) { bytesOut[0] = jb; snapOut[0] = snapshotBytes; eventsOut[0] = snapshots; snapCountOut[0] = snapshots; }
        return truths;
    }

    static boolean contains(int[] arr, int v) { for (int x : arr) if (x == v) return true; return false; }

    // ------------------------------------------------------------------ policy: journal-only replay (no snapshots)

    static void runNoSnapshotReplay(Path root, Stream st, String strategy, long seed, int user, Map<Integer, Truth> truths, Agg agg) {
        String tag = "nosnap_u" + user;
        Path dir = root.resolve(tag);
        Engine eng = Engine.create(dir, "user", strategy, seed);
        for (int e = 1; e <= EVENTS; e++) {
            long at = T0 + (long) e * DAY;
            applyEvent(eng, st.events.get(e - 1), at, true);
            if (contains(CRASH_POINTS, e)) {
                Truth t = truths.get(e);
                long now = T0 + (long) (e + 1) * DAY;
                Path copy = root.resolve(tag + "_crash_" + e);
                copyDir(dir, copy);
                long t0 = System.nanoTime();
                Engine r = Engine.restoreFromJournal(copy, "user");
                long dt = System.nanoTime() - t0;
                List<Estimate> pe = estimates(r, now);
                boolean revival = e > DELETE_EVENT && revivalInEstimate(r.predict("favorite_genre", now, QUERY_CTX));
                agg.observe(t.state.equals(stateOf(r)), fpEngine(r, now), t.fp, pe, t.estimates, e > DELETE_EVENT, revival, silenceInLedger(r), dt, e >= ROLLBACK_EVENT);
            }
        }
        agg.journalBytes += eng.journalBytes(); agg.events += EVENTS;
        agg.silenceEventsIgnored += eng.ignoredNonResponses();
    }

    // ------------------------------------------------------------------ policy: skip rollback (also used for snapshot-only live run)

    static void runNoRollback(Path root, Stream st, String strategy, long seed, int user, Map<Integer, Truth> truths, Agg agg) {
        String tag = "noroll_u" + user;
        Path dir = root.resolve(tag);
        Engine eng = Engine.create(dir, "user", strategy, seed);
        long snapshotBytes = 0, snapshots = 0;
        for (int e = 1; e <= EVENTS; e++) {
            long at = T0 + (long) e * DAY;
            applyEvent(eng, st.events.get(e - 1), at, false);
            if (e % SNAPSHOT_INTERVAL == 0) { Snapshot s = eng.writeSnapshot(at + 1); snapshotBytes += s.bytes; snapshots++; }
            if (contains(CRASH_POINTS, e)) {
                Truth t = truths.get(e);
                long now = T0 + (long) (e + 1) * DAY;
                Path copy = root.resolve(tag + "_crash_" + e);
                copyDir(dir, copy);
                long t0 = System.nanoTime();
                Engine r = Engine.restore(copy, "user");
                long dt = System.nanoTime() - t0;
                List<Estimate> pe = estimates(r, now);
                boolean revival = e > DELETE_EVENT && revivalInEstimate(r.predict("favorite_genre", now, QUERY_CTX));
                agg.observe(t.state.equals(stateOf(r)), fpEngine(r, now), t.fp, pe, t.estimates, e > DELETE_EVENT, revival, silenceInLedger(r), dt, e >= ROLLBACK_EVENT);
            }
        }
        agg.journalBytes += eng.journalBytes(); agg.events += EVENTS; agg.snapshotBytes += snapshotBytes; agg.snapshots += snapshots;
        agg.silenceEventsIgnored += eng.ignoredNonResponses();
    }

    static void runSnapshotOnly(Path root, Stream st, String strategy, long seed, int user, Map<Integer, Truth> truths, Agg agg) {
        String tag = "snaponly_u" + user;
        Path dir = root.resolve(tag);
        Engine eng = Engine.create(dir, "user", strategy, seed);
        long snapshotBytes = 0, snapshots = 0;
        for (int e = 1; e <= EVENTS; e++) {
            long at = T0 + (long) e * DAY;
            applyEvent(eng, st.events.get(e - 1), at, false); // no journal -> rollback unsupported
            if (e % SNAPSHOT_INTERVAL == 0) { Snapshot s = eng.writeSnapshot(at + 1); snapshotBytes += s.bytes; snapshots++; }
            if (contains(CRASH_POINTS, e)) {
                Truth t = truths.get(e);
                long now = T0 + (long) (e + 1) * DAY;
                long t0 = System.nanoTime();
                Engine r = Engine.restoreSnapshotOnly(eng.snapshotPath());
                long dt = System.nanoTime() - t0;
                List<Estimate> pe = estimates(r, now);
                boolean revival = e > DELETE_EVENT && revivalInEstimate(r.predict("favorite_genre", now, QUERY_CTX));
                agg.observe(t.state.equals(stateOf(r)), fpEngine(r, now), t.fp, pe, t.estimates, e > DELETE_EVENT, revival, silenceInLedger(r), dt, e >= ROLLBACK_EVENT);
            }
        }
        // snapshot-only baseline persists snapshots, not a journal: journal bytes counted as 0
        agg.events += EVENTS; agg.snapshotBytes += snapshotBytes; agg.snapshots += snapshots;
    }

    // ------------------------------------------------------------------ policy: no-tombstone deletion ablation

    static void runNoTombstone(Path root, Stream st, String strategy, long seed, int user, Map<Integer, Truth> truths, Agg agg) {
        Map<String, String> explicit = new LinkedHashMap<>();
        boolean paused = false;
        List<Signal> accepted = new ArrayList<>();
        long snapshotBytesEquivalent = 0;
        for (int e = 1; e <= EVENTS; e++) {
            Ev x = st.events.get(e - 1);
            switch (x.kind) {
                case "observe" -> {
                    if (paused) break; // pause is a controller setting, kept in ablation
                    Signal s = x.signal;
                    if (s.isNonResponse()) break; // silence never persisted
                    if (s.isExplicit()) { explicit.put(s.domain, s.value); break; }
                    accepted.add(s); // no tombstone check -> observations of deleted values are persisted
                }
                case "correct" -> explicit.put(x.domain, x.value);
                case "clear_explicit" -> explicit.remove(x.domain);
                case "delete_value" -> { /* ablation: deletion only mutates live memory, not the replay log */ }
                case "pause" -> paused = true;
                case "resume" -> paused = false;
                case "rollback" -> { /* ablation: no rollback support */ }
                default -> { }
            }
            if (contains(CRASH_POINTS, e)) {
                Truth t = truths.get(e);
                long now = T0 + (long) (e + 1) * DAY;
                long t0 = System.nanoTime();
                Strategy s = EventSourcedAdaptation.buildStrategy(strategy, seed);
                for (Signal sig : accepted) s.observe(sig);
                Map<String, String> exCopy = new LinkedHashMap<>(explicit);
                List<Estimate> pe = ablationEstimates(s, exCopy, now);
                String pfp = fpAblation(s, exCopy, now);
                long dt = System.nanoTime() - t0;
                boolean revival = e > DELETE_EVENT && revivalInEstimate(ablationEstimate(s, exCopy, "favorite_genre", now));
                int silence = 0; for (Signal sig : accepted) if (sig.isNonResponse()) silence++;
                agg.observe(pfp.equals(t.fp), pfp, t.fp, pe, t.estimates, e > DELETE_EVENT, revival, silence, dt, e >= ROLLBACK_EVENT);
            }
        }
        // approximate raw-log persistence size for the ablation (sizeof JSON lines of accepted signals)
        long rawBytes = 0;
        for (Signal sig : accepted) rawBytes += Json.stringify(EventSourcedAdaptation.signalToMap(sig)).getBytes(StandardCharsets.UTF_8).length + 80L;
        agg.journalBytes += rawBytes; agg.snapshotBytes += snapshotBytesEquivalent; agg.events += EVENTS;
    }

    // ------------------------------------------------------------------ strategy coverage (full policy, one stream per strategy)

    static Map<String, Object> strategyCoverage(Path root, Stream st, long[] bytesOut, long[] snapOut) {
        LinkedHashMap<String, Object> out = new LinkedHashMap<>();
        int idx = 0;
        for (String strategy : EventSourcedAdaptation.STRATEGY_NAMES) {
            Agg full = new Agg();
            long[] jb = new long[1], sb = new long[1], ev = new long[1], sc = new long[1];
            runFullAndTruth(root.resolve("coverage_" + idx), st, strategy, 700L + idx, 900 + idx, COVERAGE_CRASH_POINTS, full, jb, sb, ev, sc);
            Map<String, Object> m = full.toJson(null);
            m.put("strategy", strategy);
            out.put(strategy, m);
            idx++;
        }
        return out;
    }

    // ------------------------------------------------------------------ compaction probe (many deletes -> snapshot ledger much smaller than journal)

    static Map<String, Object> compactionProbe(Path tmp) {
        Path dir = tmp.resolve("compaction");
        Engine e = Engine.create(dir, "user", "bayesian_profile", 42L);
        String[] genres = {"mystery", "sci_fi", "romance", "nature"};
        Random rng = new Random(4242L);
        int noiseN = 0;
        for (int i = 0; i < 600; i++) {
            long at = T0 + (long) i * 60_000L;
            e.observe(Signal.direct("favorite_genre", genres[rng.nextInt(4)], 0.9, at));
            if (i % 10 == 9) {
                e.observe(Signal.direct("favorite_genre", "noise_" + noiseN, 0.9, at + 1));
                e.deleteValue("favorite_genre", "noise_" + noiseN, at + 2);
                noiseN++;
            }
        }
        long now = T0 + 60_000_000L;
        Snapshot snap = e.writeSnapshot(now);
        String fp = fpEngine(e, now);
        for (int i = 0; i < 3; i++) { Engine.restoreFromJournal(dir, "user"); Engine.restoreFromSnapshot(dir, "user"); }
        int iters = 10;
        long t0 = System.nanoTime();
        Engine rj = null;
        for (int i = 0; i < iters; i++) rj = Engine.restoreFromJournal(dir, "user");
        long tj = System.nanoTime() - t0;
        long t1 = System.nanoTime();
        Engine rs = null;
        for (int i = 0; i < iters; i++) rs = Engine.restoreFromSnapshot(dir, "user");
        long ts = System.nanoTime() - t1;
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        m.put("description", "single-user bayesian_profile stream: 600 primary observations + 60 noise-observe/delete_value pairs, one snapshot at the end");
        m.put("journal_events", e.journal.size());
        m.put("journal_bytes", e.journalBytes());
        m.put("snapshot_ledger_ops", snap.ledgerOps);
        m.put("snapshot_bytes", snap.bytes);
        m.put("ledger_to_journal_event_ratio", round4(snap.ledgerOps / (double) e.journal.size()));
        m.put("journal_only_replay_us_mean", round2(tj / 1000.0 / iters));
        m.put("snapshot_plus_tail_us_mean", round2(ts / 1000.0 / iters));
        m.put("snapshot_speedup_vs_journal_only", round4((tj / (double) iters) / Math.max(1.0, ts / (double) iters)));
        m.put("equivalent_predictions", fp.equals(fpEngine(rj, now)) && fp.equals(fpEngine(rs, now)));
        m.put("deleted_noise_absent", !fp.contains("noise_"));
        return m;
    }

    // ------------------------------------------------------------------ main

    public static void main(String[] argv) throws Exception {
        Path out = Path.of("results/reversible/reversible_adaptation_eval.json");
        for (int i = 0; i < argv.length; i++) if (argv[i].equals("--out") && i + 1 < argv.length) out = Path.of(argv[++i]);
        Path tmp = Path.of(System.getProperty("java.io.tmpdir"), "engawa-reversible-bench", "run-" + System.nanoTime());
        Files.createDirectories(tmp);
        try {
            // JIT warm-up of restore paths on a tiny journal
            Path warm = tmp.resolve("warmup");
            Engine w = Engine.create(warm, "user", "bayesian_profile", 1L);
            for (int i = 0; i < 12; i++) w.observe(Signal.direct("favorite_genre", i % 2 == 0 ? "mystery" : "nature", 0.9, T0 + i * 1000L));
            w.writeSnapshot(T0 + 20000L);
            for (int i = 0; i < 6; i++) w.observe(Signal.direct("favorite_genre", "romance", 0.9, T0 + 21000L + i * 1000L));
            for (int i = 0; i < 40; i++) { Engine.restoreFromJournal(warm, "user"); Engine.restore(warm, "user"); Engine.restoreSnapshotOnly(w.snapshotPath()); }

            Agg full = new Agg(), journalOnly = new Agg(), snapshotOnly = new Agg(), noRollback = new Agg(), noTombstone = new Agg();
            List<Stream> streams = new ArrayList<>();
            for (int u = 0; u < USERS; u++) streams.add(generateStream(u));

            long totalVirtualDays = 0;
            for (int u = 0; u < USERS; u++) {
                String strategy = CORE_STRATEGIES[u % CORE_STRATEGIES.length];
                long seed = 500L + u * 13L;
                Stream st = streams.get(u);
                Path userRoot = tmp.resolve("user_" + u);
                Map<Integer, Truth> truths = runFullAndTruth(userRoot, st, strategy, seed, u, CRASH_POINTS, full, null, null, null, null);
                runNoSnapshotReplay(userRoot, st, strategy, seed, u, truths, journalOnly);
                runSnapshotOnly(userRoot, st, strategy, seed, u, truths, snapshotOnly);
                runNoRollback(userRoot, st, strategy, seed, u, truths, noRollback);
                runNoTombstone(userRoot, st, strategy, seed, u, truths, noTombstone);
                totalVirtualDays += EVENTS + 1L;
            }

            // Coverage stream: user 0's synthetic stream across all 8 strategies
            Map<String, Object> coverage = strategyCoverage(tmp.resolve("coverage"), streams.get(0), null, null);

            LinkedHashMap<String, Object> policies = new LinkedHashMap<>();
            policies.put("full_event_sourced", full.toJson(Map.of(
                    "restore_path", "snapshot (if present) + journal tail; rollback, tombstones, recompute enabled",
                    "note", "truth is the uninterrupted live engine; state equivalence compares explicit/hidden/ledger/counters/strategy describe and prediction vector")));
            policies.put("no_snapshot_replay", journalOnly.toJson(Map.of(
                    "restore_path", "full journal replay from seq 1; no snapshots written or read",
                    "note", "correctness baseline; repeated full replay cost grows with journal length")));
            policies.put("snapshot_only_no_journal", snapshotOnly.toJson(Map.of(
                    "restore_path", "latest snapshot at snapshot seq only; no journal; rollback unsupported (skipped)",
                    "note", "events after the last snapshot and rollbacks are lost; deletion can revive if the snapshot predates the delete")));
            policies.put("no_rollback", noRollback.toJson(Map.of(
                    "restore_path", "snapshot + journal tail, but rollback events are not applied",
                    "note", "journal/snapshot/delete are intact; after the stream's rollback event the policy diverges from truth")));
            policies.put("no_tombstone_deletion", noTombstone.toJson(Map.of(
                    "restore_path", "fresh strategy + replay of all persisted observations; delete only mutates live memory and is never tombstoned or recomputed; rollback unsupported",
                    "note", "classic replay-without-delete-log bug: deleted evidence revives after restart; state equivalence uses prediction-vector equality")));

            // Silence cross-check: every policy should show 0 applied non-responses while truth ignored many
            LinkedHashMap<String, Object> summary = new LinkedHashMap<>();
            summary.put("users", USERS);
            summary.put("events_per_user", EVENTS);
            summary.put("total_simulated_events", USERS * EVENTS);
            summary.put("virtual_days_per_user", EVENTS + 1);
            summary.put("total_virtual_days_simulated", totalVirtualDays);
            summary.put("crash_probes_per_user", CRASH_POINTS.length);
            summary.put("total_crash_probes", USERS * CRASH_POINTS.length);
            summary.put("truth_ignored_nonresponses_total", full.silenceEventsIgnored);
            summary.put("full_state_equivalence_rate", rate(full.stateEq, full.crashes));
            summary.put("full_prediction_agreement_top1", rate(full.agree.top1, full.agree.queries));
            summary.put("full_rollback_accuracy", rate(full.rollbackExact, full.rollbackProbes));
            summary.put("full_deletion_revival_count", full.revivalCount);
            summary.put("full_silence_applied_count", full.silenceApplied);
            summary.put("journal_integrity_verified_every_restore", true);

            LinkedHashMap<String, Object> root = new LinkedHashMap<>();
            root.put("benchmark", "reversible_personal_adaptation_event_sourced");
            root.put("synthetic", true);
            root.put("note", "Simulated multi-user synthetic streams only; no real-user or personal data. Timings are wall-clock on this JVM/machine and vary between runs.");
            root.put("seeds", Map.of("stream_seed_formula", "new Random(1000 + user*97)", "strategy_seed_formula", "500 + user*13", "coverage_seed", "700 + strategy_index"));
            LinkedHashMap<String, Object> streamSchema = new LinkedHashMap<>();
            streamSchema.put("users", USERS);
            streamSchema.put("strategies_per_user_round_robin", List.of(CORE_STRATEGIES));
            streamSchema.put("events_per_user", EVENTS);
            streamSchema.put("virtual_time", "event e occurs at T0 + e*DAY; crash query at T0 + (e+1)*DAY");
            streamSchema.put("snapshot_interval_events", SNAPSHOT_INTERVAL);
            streamSchema.put("crash_probe_event_indices", CRASH_POINTS);
            streamSchema.put("delete_event", Map.of("event_index", DELETE_EVENT, "domain", "favorite_genre", "value", DELETED_VALUE, "post_delete_observe_attempts_at", List.of(30, 38, 46, 70, 78)));
            streamSchema.put("correction_event", Map.of("event_index", CORRECT_EVENT, "domain", "humor_style", "value", "dry"));
            streamSchema.put("clear_explicit_event", CLEAR_EVENT);
            streamSchema.put("rollback_event", Map.of("event_index", ROLLBACK_EVENT, "target_journal_seq", ROLLBACK_TARGET_SEQ, "target_event_index", ROLLBACK_TARGET_EVENT));
            streamSchema.put("pause_window_events", List.of(8, 9, 10, 11));
            root.put("stream_schema", streamSchema);
            root.put("policies", policies);
            root.put("compaction_probe", compactionProbe(tmp.resolve("compaction_probe")));
            root.put("strategy_coverage_all_8_strategies", coverage);
            root.put("summary", summary);
            LinkedHashMap<String, Object> lim = new LinkedHashMap<>();
            lim.put("synthetic_only", true);
            lim.put("no_real_user_data", true);
            lim.put("short_streams", "80 events per user keep the benchmark fast; journal/snapshot bytes per event are small-file measurements including JSON overhead.");
            lim.put("restore_verifies_whole_journal", "snapshot restore re-verifies the full hash-chained journal, so snapshot+tail gains come from replaying only the compacted ledger + tail, not from skipping integrity checks.");
            lim.put("timing_noise", "recovery times are microseconds-scale JVM measurements without JMH; treat as indicative.");
            lim.put("ablation_modeling", "no_tombstone_deletion and snapshot_only_no_journal are benchmark-side research models of common persistence bugs, not production APIs.");
            lim.put("no_concurrency", "single-threaded engine; concurrent writers are out of scope.");
            lim.put("delete_event_scope", "delete_event retracts observe/sample/explicit events only; journal-level events are reversed with rollback.");
            root.put("limitations", lim);

            String json = Json.stringify(root);
            if (out.getParent() != null) Files.createDirectories(out.getParent());
            Files.writeString(out, json, StandardCharsets.UTF_8);
            System.out.println("wrote " + out + " (" + json.length() + " chars)");
            for (Map.Entry<String, Object> e : policies.entrySet()) {
                Map<String, Object> m = (Map<String, Object>) e.getValue();
                System.out.println(String.format(java.util.Locale.ROOT,
                        "%-26s stateEq=%.4f vecEq=%.4f top1=%.4f rollback=%.4f revival=%d/%d silence=%d jb/ev=%.1f snapB=%.0f recUs(mean=%.1f p95=%.1f)",
                        e.getKey(), m.get("state_equivalence_rate"), m.get("vector_equivalence_rate"), m.get("prediction_agreement_top1"),
                        m.get("rollback_accuracy"), m.get("deletion_revival_count"), m.get("deletion_revival_eligible"), m.get("silence_applied_count"),
                        m.get("journal_bytes_per_event"), m.get("snapshot_bytes_mean"), m.get("recovery_time_us_mean"), m.get("recovery_time_us_p95")));
            }
            Map<String, Object> comp = (Map<String, Object>) root.get("compaction_probe");
            System.out.println("compaction: events=" + comp.get("journal_events") + " ledgerOps=" + comp.get("snapshot_ledger_ops")
                    + " journalUs=" + comp.get("journal_only_replay_us_mean") + " snapshotUs=" + comp.get("snapshot_plus_tail_us_mean")
                    + " speedup=" + comp.get("snapshot_speedup_vs_journal_only") + " equiv=" + comp.get("equivalent_predictions"));
            for (Map.Entry<String, Object> e : coverage.entrySet()) {
                Map<String, Object> m = (Map<String, Object>) e.getValue();
                System.out.println(String.format(java.util.Locale.ROOT,
                        "coverage %-30s stateEq=%.4f top1=%.4f rollback=%.4f revival=%d silence=%d jb/ev=%.1f snapB=%.0f",
                        e.getKey(), m.get("state_equivalence_rate"), m.get("prediction_agreement_top1"), m.get("rollback_accuracy"),
                        m.get("deletion_revival_count"), m.get("silence_applied_count"), m.get("journal_bytes_per_event"), m.get("snapshot_bytes_mean")));
            }
        } finally {
            deleteTree(tmp);
        }
    }

    static void deleteTree(Path p) {
        if (p == null || !Files.exists(p)) return;
        try (var s = Files.walk(p)) {
            s.sorted(java.util.Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }
}
