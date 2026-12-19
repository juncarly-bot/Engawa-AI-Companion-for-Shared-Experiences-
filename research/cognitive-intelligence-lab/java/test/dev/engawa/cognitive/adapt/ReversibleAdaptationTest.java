package dev.engawa.cognitive.adapt;

import dev.engawa.cognitive.adapt.EventSourcedAdaptation.CorruptJournalException;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.CorruptSnapshotException;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.Engine;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.Journal;
import dev.engawa.cognitive.adapt.EventSourcedAdaptation.Snapshot;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Controller;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Estimate;
import dev.engawa.cognitive.adapt.PersonalAdaptation.Signal;
import dev.engawa.world.Json;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

/**
 * Contract tests for the event-sourced reversible adaptation layer. All files live under a
 * temporary directory created per test run; nothing is written into the repository.
 */
public final class ReversibleAdaptationTest {
    private static int passed = 0, failed = 0;
    private static void check(String name, boolean ok) {
        if (ok) passed++; else { failed++; System.out.println("FAIL " + name); }
    }

    static Path tempRoot;
    static final long T0 = 1_700_000_000_000L;
    static final long DAY = 86_400_000L;
    static final List<String> DOMAINS = List.of("favorite_genre", "humor_style", "conversation_frequency", "emotion_expression");
    static final String[] ALL_STRATEGIES = EventSourcedAdaptation.STRATEGY_NAMES;

    static Engine create(String tag, String strategy) {
        return Engine.create(tempRoot.resolve(tag), "user", strategy, 7L);
    }
    static Signal direct(String d, String v, long at) { return Signal.direct(d, v, 0.9, at); }
    static Signal implicit(String d, String v, long at) { return Signal.implicit(d, v, 0.7, at); }
    static Signal nonresp(String d, String v, long at) { return Signal.nonResponse(d, v, at); }
    static Map<String, Double> ctx(double focus, double busy, double evening, double casual) {
        LinkedHashMap<String, Double> m = new LinkedHashMap<>();
        m.put("focus", focus); m.put("busy", busy); m.put("evening", evening); m.put("casual", casual);
        return m;
    }
    static final List<Map<String, Double>> CONTEXTS = List.of(ctx(1, 0, 0, 0), ctx(0, 1, 0, 0), ctx(0, 0, 1, 1), ctx(0.1, 0.1, 0.2, 0.8));
    static String fp(Engine e, long now) { return Json.stringify(e.predictionFingerprint(DOMAINS, CONTEXTS, now)); }
    static String state(Engine e) {
        Map<String, Object> i = e.inspect();
        LinkedHashMap<String, Object> m = new LinkedHashMap<>();
        for (String k : List.of("strategy_name", "seed", "paused", "explicit", "hidden_values", "ledger", "ignored_nonresponses",
                "ignored_while_paused", "ignored_hidden", "explicit_overrides", "signal_counts", "retracted_events", "strategy")) {
            m.put(k, i.get(k));
        }
        return Json.stringify(m);
    }
    static boolean sameState(Engine a, Engine b) { return state(a).equals(state(b)); }
    static String read(Path p) { try { return Files.readString(p, StandardCharsets.UTF_8); } catch (IOException e) { throw new RuntimeException(e); } }
    static void write(Path p, String s) { try { Files.writeString(p, s, StandardCharsets.UTF_8); } catch (IOException e) { throw new RuntimeException(e); } }
    static void deleteTree(Path p) {
        if (p == null || !Files.exists(p)) return;
        try (Stream<Path> s = Files.walk(p)) {
            s.sorted(Comparator.reverseOrder()).forEach(x -> { try { Files.deleteIfExists(x); } catch (IOException ignored) {} });
        } catch (IOException ignored) {}
    }
    static boolean throwsType(Runnable r, Class<? extends Throwable> type) {
        try { r.run(); return false; } catch (Throwable t) { return type.isInstance(t); }
    }

    static void feedBaseline(Engine e, long t0, String tag) {
        for (int i = 0; i < 6; i++) e.observe(direct("favorite_genre", "mystery", t0 + i * 1000L));
        e.observe(implicit("favorite_genre", "mystery", t0 + 7000L));
        for (int i = 0; i < 3; i++) e.observe(direct("humor_style", "dry", t0 + 8000L + i * 1000L));
        e.observe(direct("humor_style", "playful", t0 + 12000L));
        e.observe(nonresp("conversation_frequency", "rare", t0 + 13000L));
        e.observe(nonresp("conversation_frequency", "frequent", t0 + 14000L));
        e.observe(Signal.explicit("emotion_expression", "warm", t0 + 15000L));
        e.setExplicit("conversation_frequency", "balanced", t0 + 16000L);
        e.correct("humor_style", "dry", t0 + 17000L);
        // contextual bandit feedback signals
        for (int i = 0; i < 8; i++) {
            Map<String, Double> c = ctx(i % 2, (i + 1) % 2, (i + 2) % 2, (i + 3) % 2);
            e.observe(Signal.feedback("humor_fit", i % 2 == 0 ? "dry" : "playful", i % 3 == 0 ? -0.5 : 1.0, 0.9, t0 + 18000L + i * 1000L, c));
        }
        if ("discounted_linear_thompson".equals(e.strategyName) || "contextual_bandit_linucb".equals(e.strategyName)) {
            e.sampleAction("humor_fit", t0 + 30000L, ctx(1, 0, 0, 0));
            e.sampleAction("humor_fit", t0 + 31000L, ctx(0, 1, 0, 0));
        }
        e.deleteValue("favorite_genre", "sci_fi", t0 + 32000L);
        e.observe(direct("favorite_genre", "sci_fi", t0 + 33000L)); // hidden -> ignored
        e.pause(t0 + 34000L);
        e.observe(direct("favorite_genre", "romance", t0 + 35000L)); // paused -> ignored
        e.resume(t0 + 36000L);
        e.observe(direct("favorite_genre", "romance", t0 + 37000L));
        e.clearExplicit("conversation_frequency", t0 + 38000L);
    }

    public static void main(String[] args) throws Exception {
        tempRoot = Path.of(System.getProperty("java.io.tmpdir"), "engawa-reversible-tests", "run-" + System.nanoTime());
        Files.createDirectories(tempRoot);
        long now = T0 + 10 * DAY;
        try {
            // ---------------------------------------------------------------- 1. journal chain + integrity
            Engine j1 = create("journal_basic", "bayesian_profile");
            feedBaseline(j1, T0, "x");
            EventSourcedAdaptation.IntegrityReport rep = Journal.verify(j1.journalPath());
            boolean chainOk = rep.ok && rep.events == j1.seq() && "init".equals(j1.journal.events().get(0).type);
            String prev = EventSourcedAdaptation.GENESIS_HASH;
            for (EventSourcedAdaptation.Event ev : j1.journal.events()) {
                if (!prev.equals(ev.prevHash)) chainOk = false;
                String expect = EventSourcedAdaptation.eventHash(ev.seq, ev.type, ev.at, ev.payloadJson(), ev.prevHash);
                if (!expect.equals(ev.hash)) chainOk = false;
                prev = ev.hash;
            }
            check("journal_hash_chain_and_verify", chainOk && rep.lastHash.equals(j1.journal.lastHash()));
            check("journal_event_types_recorded", j1.journal.events().stream().anyMatch(e -> e.type.equals("correction"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("delete_value"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("explicit") || e.type.equals("set_explicit"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("pause"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("resume"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("clear_explicit"))
                    && j1.journal.events().stream().anyMatch(e -> e.type.equals("observe")));

            // ---------------------------------------------------------------- 2. restart via full replay for all 8 strategies
            for (String strat : ALL_STRATEGIES) {
                String tag = "restart_" + strat;
                Engine e = create(tag, strat);
                feedBaseline(e, T0, strat);
                String fpBefore = fp(e, now), stBefore = state(e);
                Engine r = Engine.restoreFromJournal(tempRoot.resolve(tag), "user");
                check("restart_journal_equivalent_" + strat, fpBefore.equals(fp(r, now)) && stBefore.equals(state(r))
                        && "journal_full_replay".equals(r.restoredVia()) && r.seq() == e.seq());
            }

            // ---------------------------------------------------------------- 3. snapshot + tail equivalence for all 8 strategies
            for (String strat : ALL_STRATEGIES) {
                String tag = "snap_" + strat;
                Engine e = create(tag, strat);
                for (int i = 0; i < 5; i++) e.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
                for (int i = 0; i < 3; i++) e.observe(direct("humor_style", "dry", T0 + 5000L + i * 1000L));
                e.observe(Signal.explicit("emotion_expression", "warm", T0 + 9000L));
                for (int i = 0; i < 12; i++) e.observe(Signal.feedback("humor_fit", i % 2 == 0 ? "dry" : "playful", i % 4 == 0 ? -0.5 : 1.0, 0.9, T0 + 10000L + i * 1000L, ctx(i % 2, 0.5, 0, 0)));
                if (strat.equals("discounted_linear_thompson") || strat.equals("contextual_bandit_linucb")) {
                    e.sampleAction("humor_fit", T0 + 23000L, ctx(1, 0, 0, 0));
                    e.sampleAction("humor_fit", T0 + 24000L, ctx(0, 1, 0, 0));
                }
                Snapshot snap = e.writeSnapshot(T0 + 25000L);
                int snapSeq = e.seq();
                check("snapshot_written_" + strat, snap.seq == snapSeq && snap.bytes > 0 && Files.isRegularFile(e.snapshotPath()) && snap.ledgerOps <= e.journal.size());
                // tail events after the snapshot
                e.observe(direct("favorite_genre", "romance", T0 + 26000L));
                e.deleteValue("humor_style", "playful", T0 + 27000L);
                e.observe(direct("humor_style", "playful", T0 + 28000L)); // hidden
                e.observe(nonresp("conversation_frequency", "rare", T0 + 29000L));
                e.correct("favorite_genre", "sci_fi", T0 + 30000L);
                if (strat.equals("discounted_linear_thompson") || strat.equals("contextual_bandit_linucb")) {
                    e.sampleAction("humor_fit", T0 + 31000L, ctx(0, 0, 1, 1));
                }
                Engine viaSnap = Engine.restoreFromSnapshot(tempRoot.resolve(tag), "user");
                Engine viaJournal = Engine.restoreFromJournal(tempRoot.resolve(tag), "user");
                boolean eq = fp(e, now).equals(fp(viaSnap, now)) && state(e).equals(state(viaSnap)) && fp(viaJournal, now).equals(fp(viaSnap, now));
                check("snapshot_plus_tail_equivalent_" + strat, eq && "snapshot_plus_tail".equals(viaSnap.restoredVia()) && e.seq() > snapSeq);
            }

            // ---------------------------------------------------------------- 4. snapshot before tail delete keeps deletion (no revival)
            Engine sd = create("snap_tail_delete", "bayesian_profile");
            for (int i = 0; i < 20; i++) sd.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 3; i++) sd.observe(direct("favorite_genre", "romance", T0 + 20000L + i * 1000L));
            sd.writeSnapshot(T0 + 24000L);
            sd.deleteValue("favorite_genre", "mystery", T0 + 25000L);
            sd.observe(direct("favorite_genre", "mystery", T0 + 26000L));
            Engine sdSnap = Engine.restoreFromSnapshot(tempRoot.resolve("snap_tail_delete"), "user");
            Engine sdJour = Engine.restoreFromJournal(tempRoot.resolve("snap_tail_delete"), "user");
            Estimate sdPred = sdSnap.predict("favorite_genre", now);
            check("snapshot_before_tail_delete_no_revival", "romance".equals(sdPred.topValue) && !sdPred.scores.containsKey("mystery")
                    && fp(sd, now).equals(fp(sdSnap, now)) && fp(sdJour, now).equals(fp(sdSnap, now)) && sdSnap.ignoredHidden() == 1);

            // ---------------------------------------------------------------- 5. snapshot with tail rollback falls back to journal replay
            Engine srb = create("snap_tail_rollback", "bayesian_profile");
            int preDeleteSeq = -1;
            for (int i = 0; i < 12; i++) srb.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            preDeleteSeq = srb.seq();
            srb.deleteValue("favorite_genre", "mystery", T0 + 13000L);
            srb.observe(direct("favorite_genre", "romance", T0 + 14000L));
            srb.observe(direct("favorite_genre", "romance", T0 + 15000L));
            srb.writeSnapshot(T0 + 16000L);
            int snapSeq = srb.seq();
            srb.observe(direct("favorite_genre", "nature", T0 + 17000L));
            srb.rollback(preDeleteSeq, T0 + 18000L); // target is before the snapshot seq
            srb.observe(direct("favorite_genre", "nature", T0 + 19000L));
            Engine srbRestored = Engine.restoreFromSnapshot(tempRoot.resolve("snap_tail_rollback"), "user");
            check("snapshot_tail_rollback_falls_back_to_journal", snapSeq > preDeleteSeq && "journal_fallback_after_snapshot_rollback".equals(srbRestored.restoredVia())
                    && fp(srb, now).equals(fp(srbRestored, now)) && state(srb).equals(state(srbRestored))
                    && "mystery".equals(srbRestored.predict("favorite_genre", now).topValue)
                    && !srbRestored.predict("favorite_genre", now).scores.containsKey("romance"));

            // ---------------------------------------------------------------- 6. correction / supersede / clear explicit
            Engine corr = create("correction", "bayesian_profile");
            for (int i = 0; i < 25; i++) corr.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            corr.correct("favorite_genre", "history", T0 + 30000L);
            Estimate e1 = corr.predict("favorite_genre", T0 + 31000L);
            corr.observe(direct("favorite_genre", "mystery", T0 + 32000L));
            Estimate e2 = corr.predict("favorite_genre", T0 + 33000L);
            corr.correct("favorite_genre", "poetry", T0 + 34000L);
            String sup = corr.journal.events().stream().filter(ev -> ev.type.equals("correction")).reduce((a, b) -> b).map(ev -> String.valueOf(ev.payload.get("supersedes"))).orElse("");
            corr.clearExplicit("favorite_genre", T0 + 35000L);
            Estimate e3 = corr.predict("favorite_genre", T0 + 36000L);
            check("correction_overrides_and_supersedes", !e1.abstain && "history".equals(e1.topValue) && "explicit".equals(e1.source) && e1.confidence == 1.0
                    && "history".equals(e2.topValue) && "history".equals(sup));
            check("clear_explicit_reverts_to_learned", !e3.abstain && "mystery".equals(e3.topValue) && "learned".equals(e3.source) && corr.ledger().stream().noneMatch(op -> "explicit".equals(op.signal.type)));

            // ---------------------------------------------------------------- 7. delete value: partial removal + recompute + no revival
            Engine del = create("delete_value", "bayesian_profile");
            for (int i = 0; i < 20; i++) del.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 15; i++) del.observe(direct("favorite_genre", "romance", T0 + 20000L + i * 1000L));
            del.correct("favorite_genre", "mystery", T0 + 36000L);
            long hiddenBefore = del.ignoredHidden();
            del.deleteValue("favorite_genre", "mystery", T0 + 37000L);
            Estimate d1 = del.predict("favorite_genre", T0 + 38000L);
            del.observe(direct("favorite_genre", "mystery", T0 + 39000L));
            del.observe(direct("favorite_genre", "mystery", T0 + 40000L));
            Estimate d2 = del.predict("favorite_genre", T0 + 41000L);
            Engine delR = Engine.restoreFromJournal(tempRoot.resolve("delete_value"), "user");
            check("delete_value_removes_only_matching_evidence", "romance".equals(d1.topValue) && !d1.scores.containsKey("mystery")
                    && del.explicitValues().isEmpty() && del.ledger().stream().noneMatch(op -> "observe".equals(op.kind) && "mystery".equals(op.signal.value))
                    && del.ledger().stream().anyMatch(op -> "observe".equals(op.kind) && "romance".equals(op.signal.value))
                    && del.ignoredHidden() == hiddenBefore + 2 && "romance".equals(d2.topValue) && !d2.scores.containsKey("mystery"));
            check("deleted_value_no_revival_after_restart", fp(del, now).equals(fp(delR, now)) && state(del).equals(state(delR))
                    && !delR.predict("favorite_genre", now).scores.containsKey("mystery") && delR.ignoredHidden() == del.ignoredHidden());

            // ---------------------------------------------------------------- 8. delete value recomputes EMA exactly
            Engine ema = create("ema_recompute", "ema");
            List<String> seqVals = List.of("mystery", "romance", "mystery", "romance", "mystery", "sci_fi", "romance", "mystery", "romance", "romance", "mystery", "sci_fi", "romance");
            for (int i = 0; i < seqVals.size(); i++) ema.observe(direct("favorite_genre", seqVals.get(i), T0 + i * 1000L));
            ema.deleteValue("favorite_genre", "mystery", T0 + 20000L);
            Engine emaRef = create("ema_reference", "ema");
            for (int i = 0; i < seqVals.size(); i++) if (!seqVals.get(i).equals("mystery")) emaRef.observe(direct("favorite_genre", seqVals.get(i), T0 + i * 1000L));
            Engine emaR = Engine.restoreFromJournal(tempRoot.resolve("ema_recompute"), "user");
            String emaPred = Json.stringify(ema.predict("favorite_genre", now, null).toJson());
            String emaRefPred = Json.stringify(emaRef.predict("favorite_genre", now, null).toJson());
            boolean emaExact = emaPred.equals(emaRefPred) && fp(ema, now).equals(fp(emaR, now)) && state(ema).equals(state(emaR));
            // naive strategy.remove would leave decayed artifacts: verify rebuild differs from that naive path
            PersonalAdaptation.EmaStrategy naive = new PersonalAdaptation.EmaStrategy();
            for (int i = 0; i < seqVals.size(); i++) naive.observe(direct("favorite_genre", seqVals.get(i), T0 + i * 1000L));
            naive.remove("favorite_genre", "mystery");
            String naiveJson = Json.stringify(naive.predict("favorite_genre", now, null).toJson());
            check("delete_value_recomputes_ema_like_fresh_evidence", emaExact);
            check("ema_naive_remove_would_differ_from_recompute", !naiveJson.equals(emaPred));

            // ---------------------------------------------------------------- 9. delete domain
            Engine dd = create("delete_domain", "bayesian_profile");
            for (int i = 0; i < 18; i++) dd.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 12; i++) dd.observe(direct("humor_style", "dry", T0 + 20000L + i * 1000L));
            String humorBefore = Json.stringify(dd.predict("humor_style", T0 + 40000L).toJson());
            dd.deleteDomain("favorite_genre", T0 + 41000L);
            Estimate da = dd.predict("favorite_genre", T0 + 42000L);
            dd.observe(direct("favorite_genre", "mystery", T0 + 43000L));
            Engine ddR = Engine.restoreFromJournal(tempRoot.resolve("delete_domain"), "user");
            check("delete_domain_removes_domain_evidence_only", da.abstain && dd.ledger().stream().noneMatch(op -> "favorite_genre".equals(op.domain))
                    && humorBefore.equals(Json.stringify(dd.predict("humor_style", T0 + 44000L).toJson()))
                    && dd.hiddenValues().getOrDefault("favorite_genre", List.of()).contains("mystery") && dd.ignoredHidden() == 1
                    && fp(dd, now).equals(fp(ddR, now)) && state(dd).equals(state(ddR)));

            // ---------------------------------------------------------------- 10. delete event (single observation / explicit source)
            Engine de = create("delete_event", "bayesian_profile");
            for (int i = 0; i < 6; i++) de.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            int romanceEventSeq = de.seq() + 1;
            de.observe(direct("favorite_genre", "romance", T0 + 7000L));
            de.setExplicit("humor_style", "playful", T0 + 8000L);
            int explicitEventSeq = de.seq();
            for (int i = 0; i < 3; i++) de.observe(direct("humor_style", "dry", T0 + 9000L + i * 1000L));
            String before = Json.stringify(de.predict("favorite_genre", T0 + 10000L).toJson());
            de.deleteEvent(romanceEventSeq, T0 + 11000L);
            de.deleteEvent(explicitEventSeq, T0 + 12000L);
            Engine deRef = create("delete_event_ref", "bayesian_profile");
            for (int i = 0; i < 6; i++) deRef.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 3; i++) deRef.observe(direct("humor_style", "dry", T0 + 9000L + i * 1000L));
            boolean beforeHadRomance = before.contains("romance");
            Estimate deAfter = de.predict("favorite_genre", T0 + 13000L);
            Estimate deHumor = de.predict("humor_style", T0 + 13000L);
            check("delete_event_retracts_observation_and_explicit_source", beforeHadRomance && !deAfter.scores.containsKey("romance")
                    && "mystery".equals(deAfter.topValue) && de.explicitValues().isEmpty() && !deHumor.abstain && "dry".equals(deHumor.topValue)
                    && de.retractedEvents().contains(romanceEventSeq) && de.retractedEvents().contains(explicitEventSeq));
            java.util.function.Function<Engine, String> ledgerSig = en -> en.ledger().stream()
                    .map(op -> op.kind + "|" + op.domain + "|" + (op.signal == null ? "" : op.signal.value + "|" + op.signal.type + "|" + op.signal.at)).toList().toString();
            check("delete_event_matches_reference", fp(de, now).equals(fp(deRef, now)) && ledgerSig.apply(de).equals(ledgerSig.apply(deRef)));
            check("delete_event_rejects_non_retractable_events",
                    throwsType(() -> de.deleteEvent(1, T0 + 14000L), IllegalArgumentException.class)
                    && throwsType(() -> de.deleteEvent(de.journal.events().stream().filter(x -> x.type.equals("delete_event")).findFirst().map(x -> x.seq).orElse(-1), T0 + 15000L), IllegalArgumentException.class));
            check("delete_event_restart_equivalent", fp(de, now).equals(fp(Engine.restoreFromJournal(tempRoot.resolve("delete_event"), "user"), now)));

            // ---------------------------------------------------------------- 11. rollback restores prior logical state
            Engine rb = create("rollback", "bayesian_profile");
            for (int i = 0; i < 20; i++) rb.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 6; i++) rb.observe(direct("humor_style", "dry", T0 + 20000L + i * 1000L));
            int rbTarget = rb.seq();
            String fpTarget = fp(rb, T0 + 40000L), stateTarget = state(rb);
            for (int i = 0; i < 25; i++) rb.observe(direct("favorite_genre", "romance", T0 + 41000L + i * 1000L));
            rb.correct("favorite_genre", "sci_fi", T0 + 70000L);
            rb.deleteValue("humor_style", "dry", T0 + 71000L);
            rb.pause(T0 + 72000L);
            int eventsBeforeRollback = rb.seq();
            rb.rollback(rbTarget, T0 + 73000L);
            boolean restored = fpTarget.equals(fp(rb, T0 + 40000L)) && stateTarget.equals(state(rb)) && !rb.paused()
                    && rb.explicitValues().isEmpty() && rb.hiddenValues().isEmpty() && rb.seq() == eventsBeforeRollback + 1;
            EventSourcedAdaptation.Event rollbackEv = rb.journal.event(rb.seq());
            boolean auditPreserved = "rollback".equals(rollbackEv.type) && Json.integer(rollbackEv.payload, "target_seq", -1) == rbTarget
                    && rb.journal.size() == eventsBeforeRollback + 1 && Journal.verify(rb.journalPath()).ok;
            Engine rbRestored = Engine.restoreFromJournal(tempRoot.resolve("rollback"), "user");
            rb.observe(direct("favorite_genre", "nature", T0 + 74000L));
            Engine rbRestored2 = Engine.restoreFromJournal(tempRoot.resolve("rollback"), "user");
            check("rollback_restores_prior_logical_state", restored && auditPreserved);
            check("rollback_survives_restart_and_continues", fp(rbRestored, T0 + 40000L).equals(fpTarget) && state(rbRestored).equals(stateTarget)
                    && fp(rb, now).equals(fp(rbRestored2, now)) && state(rb).equals(state(rbRestored2)));

            // ---------------------------------------------------------------- 12. rollback nested + delete semantics
            Engine rn = create("rollback_nested", "bayesian_profile");
            for (int i = 0; i < 12; i++) rn.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            int beforeDelete = rn.seq();
            rn.deleteValue("favorite_genre", "mystery", T0 + 13000L);
            rn.observe(direct("favorite_genre", "romance", T0 + 14000L));
            rn.observe(direct("favorite_genre", "romance", T0 + 15000L));
            int afterDelete = rn.seq();
            rn.observe(direct("favorite_genre", "nature", T0 + 16000L));
            rn.rollback(afterDelete, T0 + 17000L); // rollback to after-delete state
            Engine rnAfterDel = Engine.restoreFromJournal(tempRoot.resolve("rollback_nested"), "user");
            Estimate rnP1 = rn.predict("favorite_genre", T0 + 18000L);
            boolean noRevivalAfterDelete = !rnP1.scores.containsKey("mystery") && "romance".equals(rnP1.topValue)
                    && rn.hiddenValues().getOrDefault("favorite_genre", List.of()).contains("mystery")
                    && fp(rn, T0 + 18000L).equals(fp(rnAfterDel, T0 + 18000L));
            // nested rollback: rollback to before the delete restores mystery (explicit time travel)
            rn.rollback(beforeDelete, T0 + 19000L);
            Estimate rnP2 = rn.predict("favorite_genre", T0 + 20000L);
            boolean timeTravelRestores = "mystery".equals(rnP2.topValue) && rn.hiddenValues().isEmpty();
            rn.rollback(rn.seq(), T0 + 20500L); // rollback to the rollback event itself (idempotent)
            Engine rnR = Engine.restoreFromJournal(tempRoot.resolve("rollback_nested"), "user");
            check("rollback_after_delete_no_revival_and_nested_rollback_consistent", noRevivalAfterDelete && timeTravelRestores
                    && fp(rn, now).equals(fp(rnR, now)) && state(rn).equals(state(rnR)) && Journal.verify(rn.journalPath()).ok);

            // ---------------------------------------------------------------- 13. erase all
            Engine er = create("erase_all", "bayesian_profile");
            for (int i = 0; i < 15; i++) er.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            er.correct("humor_style", "dry", T0 + 16000L);
            er.deleteValue("favorite_genre", "sci_fi", T0 + 17000L);
            int beforeErase = er.seq();
            er.eraseAll(T0 + 18000L);
            Estimate erA = er.predict("favorite_genre", T0 + 19000L), erH = er.predict("humor_style", T0 + 19000L);
            Engine erR = Engine.restoreFromJournal(tempRoot.resolve("erase_all"), "user");
            er.observe(direct("favorite_genre", "romance", T0 + 20000L));
            er.observe(direct("favorite_genre", "romance", T0 + 21000L));
            er.observe(direct("favorite_genre", "romance", T0 + 21500L));
            Estimate erFresh = er.predict("favorite_genre", T0 + 22000L);
            er.rollback(beforeErase, T0 + 23000L);
            Estimate erBack = er.predict("favorite_genre", T0 + 24000L);
            check("erase_all_clears_state", erA.abstain && erH.abstain && er.ignoredHidden() == 0);
            check("erase_all_persists_and_allows_fresh_learning_and_rollback", erR.ledger().isEmpty() && erR.explicitValues().isEmpty() && erR.hiddenValues().isEmpty() && erR.predict("favorite_genre", T0 + 19000L).abstain
                    && erR.predict("humor_style", T0 + 19000L).abstain && !erFresh.abstain && "romance".equals(erFresh.topValue)
                    && "mystery".equals(erBack.topValue) && "explicit".equals(er.predict("humor_style", T0 + 24000L).source));

            // ---------------------------------------------------------------- 14. pause / resume / explicit signal filters
            Engine pr = create("pause_filters", "bayesian_profile");
            pr.pause(T0 + 1000L);
            pr.observe(direct("favorite_genre", "mystery", T0 + 2000L));
            pr.observe(nonresp("favorite_genre", "mystery", T0 + 3000L));
            pr.resume(T0 + 4000L);
            pr.observe(nonresp("conversation_frequency", "rare", T0 + 5000L));
            pr.observe(Signal.nonResponse("conversation_frequency", "frequent", T0 + 6000L));
            pr.observe(Signal.explicit("emotion_expression", "warm", T0 + 7000L));
            pr.observe(nonresp("emotion_expression", "reserved", T0 + 8000L));
            Estimate pe = pr.predict("emotion_expression", T0 + 9000L);
            Engine prR = Engine.restoreFromJournal(tempRoot.resolve("pause_filters"), "user");
            check("pause_resume_and_signal_filters", pr.ignoredWhilePaused() == 2 && pr.ignoredNonResponses() == 3 && pr.ledger().isEmpty()
                    && pr.predict("favorite_genre", T0 + 9000L).abstain && !pe.abstain && "warm".equals(pe.topValue)
                    && sameState(pr, prR) && fp(pr, now).equals(fp(prR, now)));

            // ---------------------------------------------------------------- 15. silence never enters learned state (per strategy)
            for (String strat : List.of("bayesian_profile", "ema", "adwin_bayesian", "discounted_linear_thompson", "rule_based")) {
                String tag = "silence_" + strat;
                Engine si = create(tag, strat);
                for (int i = 0; i < 40; i++) si.observe(i % 3 == 0 ? Signal.nonResponse("conversation_frequency", i % 2 == 0 ? "rare" : "frequent", T0 + i * 1000L)
                        : Signal.direct("conversation_frequency", i % 2 == 0 ? "rare" : "frequent", 0.95, T0 + i * 1000L).note("x"));
                // turn direct signals into non-responses by using explicit types
                Engine si2 = create(tag + "_pure", strat);
                for (int i = 0; i < 40; i++) {
                    Signal s = new Signal(); s.domain = "conversation_frequency"; s.value = i % 2 == 0 ? "rare" : "frequent";
                    s.type = i % 2 == 0 ? "nonresponse" : (i % 4 == 1 ? "silence" : "ignore"); s.at = T0 + i * 1000L;
                    si2.observe(s);
                }
                Engine si2R = Engine.restore(tempRoot.resolve(tag + "_pure"), "user");
                check("silence_ignored_" + strat, si2.ledger().isEmpty() && si2.ignoredNonResponses() == 40 && si2.predict("conversation_frequency", now).abstain
                        && si2R.ledger().isEmpty() && si2R.ignoredNonResponses() == 40 && si2R.predict("conversation_frequency", now).abstain);
            }

            // ---------------------------------------------------------------- 16. corruption detection
            Engine cj = create("corrupt_journal", "bayesian_profile");
            for (int i = 0; i < 12; i++) cj.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            cj.deleteValue("favorite_genre", "mystery", T0 + 13000L);
            cj.writeSnapshot(T0 + 14000L);
            Path cjPath = cj.journalPath();
            String original = read(cjPath);
            String[] lines = original.split("\n");
            // tamper one event payload (change "mystery" to "romance" in an observe line)
            StringBuilder tampered = new StringBuilder();
            for (String line : lines) {
                if (line.contains("\"type\":\"observe\"") && line.contains("mystery") && tampered.indexOf("romance") < 0) tampered.append(line.replaceFirst("mystery", "romance")).append("\n");
                else tampered.append(line).append("\n");
            }
            write(cjPath, tampered.toString());
            check("corrupt_journal_tamper_detected", !Journal.verify(cjPath).ok && throwsType(() -> Journal.open(cjPath), CorruptJournalException.class)
                    && throwsType(() -> Engine.restoreFromJournal(tempRoot.resolve("corrupt_journal"), "user"), CorruptJournalException.class)
                    && throwsType(() -> Engine.restoreFromSnapshot(tempRoot.resolve("corrupt_journal"), "user"), CorruptJournalException.class));
            // delete a middle line -> sequence gap / prev mismatch
            StringBuilder gap = new StringBuilder();
            for (int i = 0; i < lines.length; i++) if (i != 3) gap.append(lines[i]).append("\n");
            write(cjPath, gap.toString());
            check("corrupt_journal_gap_detected", !Journal.verify(cjPath).ok && throwsType(() -> Journal.open(cjPath), CorruptJournalException.class));
            // truncate last line
            write(cjPath, original.substring(0, original.length() - 25));
            check("corrupt_journal_truncation_detected", !Journal.verify(cjPath).ok && throwsType(() -> Journal.open(cjPath), CorruptJournalException.class));
            // restore original; tamper snapshot state (checksum mismatch)
            write(cjPath, original);
            Path sp = cj.snapshotPath();
            String snapText = read(sp);
            check("journal_valid_again_after_restore", Journal.verify(cjPath).ok);
            String tamperedSnap = snapText.replaceFirst("\"paused\":false", "\"paused\":true");
            if (tamperedSnap.equals(snapText)) tamperedSnap = snapText.replaceFirst("\"ledger\"", "\"ledger\" ");
            write(sp, tamperedSnap.replace("\"hidden\":", "\"hidden\" :"));
            // create a guaranteed-checksum-breaking change: flip a digit in the checksum field
            Map<String, Object> snapMap = Json.parseObject(read(sp));
            String cs = String.valueOf(snapMap.get("checksum"));
            String flipped = (cs.startsWith("0") ? "1" : "0") + cs.substring(1);
            write(sp, read(sp).replace(cs, flipped));
            check("corrupt_snapshot_checksum_detected", throwsType(() -> Engine.restoreFromSnapshot(tempRoot.resolve("corrupt_journal"), "user"), CorruptSnapshotException.class)
                    && throwsType(() -> Engine.restoreSnapshotOnly(sp), CorruptSnapshotException.class));
            // restore valid snapshot, then corrupt the journal anchor at snapshot seq
            write(sp, snapText);
            String[] orig2 = original.split("\n");
            StringBuilder anchorBreak = new StringBuilder();
            for (int i = 0; i < orig2.length; i++) {
                if (i == orig2.length - 1) anchorBreak.append(orig2[i].replace("\"at\":", "\"at\":")); // keep
                anchorBreak.append(orig2[i]).append("\n");
            }
            // append an extra unrelated valid-looking event to journal -> snapshot still valid (tail), so instead
            // change the journal by rewriting all lines so that verification passes but snapshot anchor differs:
            // easiest: copy valid journal to another engine name dir? use snapshot from a different journal (journal_id mismatch)
            Engine other = create("corrupt_snapshot_anchor", "bayesian_profile");
            for (int i = 0; i < 5; i++) other.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            Engine other2 = create("corrupt_snapshot_anchor_src", "bayesian_profile");
            for (int i = 0; i < 8; i++) other2.observe(direct("favorite_genre", "romance", T0 + i * 1000L));
            other2.writeSnapshot(T0 + 9000L);
            Files.copy(other2.snapshotPath(), other.snapshotPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            check("corrupt_snapshot_anchor_detected", throwsType(() -> Engine.restoreFromSnapshot(tempRoot.resolve("corrupt_snapshot_anchor"), "user"), CorruptSnapshotException.class));

            // ---------------------------------------------------------------- 17. snapshot-only restore & compaction
            Engine so = create("snapshot_only", "bayesian_profile");
            for (int i = 0; i < 15; i++) so.observe(direct("favorite_genre", "mystery", T0 + i * 1000L));
            for (int i = 0; i < 6; i++) so.observe(direct("favorite_genre", "sci_fi", T0 + 20000L + i * 1000L));
            so.deleteValue("favorite_genre", "sci_fi", T0 + 30000L);
            so.writeSnapshot(T0 + 31000L);
            String fpSnap = fp(so, now);
            int soSnapSeq = so.seq();
            for (int i = 0; i < 20; i++) so.observe(direct("favorite_genre", "romance", T0 + 32000L + i * 1000L));
            Path copiedSnap = tempRoot.resolve("copied_snapshot.json");
            Files.copy(so.snapshotPath(), copiedSnap, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            Engine soRead = Engine.restoreSnapshotOnly(copiedSnap);
            check("snapshot_only_restore_matches_state_at_snapshot", fp(soRead, now).equals(fpSnap) && soRead.snapshotOnlySeq() == soSnapSeq
                    && "snapshot_only".equals(soRead.restoredVia()) && !soRead.predict("favorite_genre", now).scores.containsKey("sci_fi"));
            check("snapshot_compacts_ledger", so.lastSnapshot().ledgerOps < so.journal.size() && so.lastSnapshot().bytes > 0 && so.lastSnapshot().seq == soSnapSeq
                    && Journal.verify(so.journalPath()).ok);

            // ---------------------------------------------------------------- 18. DLTS sampling determinism + snapshot restore RNG state
            for (String tag : List.of("dlts_a", "dlts_b")) { /* two identical runs */ }
            Engine dl1 = Engine.create(tempRoot.resolve("dlts_a"), "user", "discounted_linear_thompson", 99L);
            Engine dl2 = Engine.create(tempRoot.resolve("dlts_b"), "user", "discounted_linear_thompson", 99L);
            for (int i = 0; i < 18; i++) {
                Signal s = Signal.feedback("humor_style", i % 2 == 0 ? "dry" : "playful", i % 4 == 0 ? -0.5 : 1.0, 0.9, T0 + i * 1000L, ctx(i % 2, 0, 0, 0));
                dl1.observe(s); dl2.observe(s);
            }
            String a1 = dl1.sampleAction("humor_style", T0 + 20000L, ctx(1, 0, 0, 0));
            String a2 = dl2.sampleAction("humor_style", T0 + 20000L, ctx(1, 0, 0, 0));
            dl1.writeSnapshot(T0 + 21000L);
            dl1.observe(Signal.feedback("humor_style", "none", 0.0, 0.9, T0 + 22000L, ctx(0, 1, 0, 0)));
            dl1.observe(Signal.feedback("humor_style", "dry", 1.0, 0.9, T0 + 23000L, ctx(1, 0, 0, 0)));
            // copies so restored engines can append their own sample events without racing the original journal
            Path dlCopySnap = tempRoot.resolve("dlts_a_snapcopy"), dlCopyJour = tempRoot.resolve("dlts_a_jourcopy");
            Files.createDirectories(dlCopySnap); Files.createDirectories(dlCopyJour);
            Files.copy(dl1.journalPath(), dlCopySnap.resolve("user" + EventSourcedAdaptation.JOURNAL_SUFFIX));
            Files.copy(dl1.snapshotPath(), dlCopySnap.resolve("user" + EventSourcedAdaptation.SNAPSHOT_SUFFIX));
            Files.copy(dl1.journalPath(), dlCopyJour.resolve("user" + EventSourcedAdaptation.JOURNAL_SUFFIX));
            Engine dlRestoredSnap = Engine.restoreFromSnapshot(dlCopySnap, "user");
            Engine dlRestoredJour = Engine.restoreFromJournal(dlCopyJour, "user");
            String b1 = dl1.sampleAction("humor_style", T0 + 24000L, ctx(1, 0, 0, 0));
            String b2 = dlRestoredSnap.sampleAction("humor_style", T0 + 24000L, ctx(1, 0, 0, 0));
            String b3 = dlRestoredJour.sampleAction("humor_style", T0 + 24000L, ctx(1, 0, 0, 0));
            check("dlts_sample_actions_deterministic_with_seed", a1 != null && a1.equals(a2));
            check("dlts_snapshot_restore_preserves_rng_state_and_predictions", b1 != null && b1.equals(b2) && b1.equals(b3)
                    && fp(dl1, now).equals(fp(dlRestoredSnap, now)) && state(dl1).equals(state(dlRestoredSnap)));
            Engine dlReplay = Engine.restoreFromJournal(tempRoot.resolve("dlts_a"), "user");
            Engine dlReplaySnap = Engine.restoreFromSnapshot(tempRoot.resolve("dlts_a"), "user");
            check("dlts_journal_replay_equivalent", fp(dl1, now).equals(fp(dlReplay, now)) && state(dl1).equals(state(dlReplay))
                    && fp(dl1, now).equals(fp(dlReplaySnap, now)) && state(dl1).equals(state(dlReplaySnap)));

            // ---------------------------------------------------------------- 19. wrapper mirrors Controller semantics
            Controller ctrl = new Controller(new PersonalAdaptation.BayesianStrategy());
            Engine wrap = create("controller_parity", "bayesian_profile");
            for (int i = 0; i < 10; i++) {
                Signal s = Signal.direct("favorite_genre", i % 3 == 0 ? "romance" : "mystery", 0.9, T0 + i * 1000L);
                ctrl.observe(s); wrap.observe(s);
            }
            ctrl.observe(Signal.nonResponse("favorite_genre", "romance", T0 + 11000L));
            wrap.observe(Signal.nonResponse("favorite_genre", "romance", T0 + 11000L));
            ctrl.setExplicit("humor_style", "dry", T0 + 12000L); wrap.setExplicit("humor_style", "dry", T0 + 12000L);
            ctrl.delete("favorite_genre", "mystery", T0 + 13000L); wrap.deleteValue("favorite_genre", "mystery", T0 + 13000L);
            ctrl.pause(T0 + 14000L); wrap.pause(T0 + 14000L);
            ctrl.observe(Signal.direct("favorite_genre", "sci_fi", 0.9, T0 + 15000L)); wrap.observe(Signal.direct("favorite_genre", "sci_fi", 0.9, T0 + 15000L));
            boolean parity = true;
            for (long t : new long[]{T0 + 16000L, now}) {
                for (String d : List.of("favorite_genre", "humor_style", "conversation_frequency")) {
                    Estimate a = ctrl.predict(d, t), b = wrap.predict(d, t);
                    if (!Json.stringify(a.toJson()).equals(Json.stringify(b.toJson()))) parity = false;
                }
            }
            check("wrapper_predict_matches_personaladaptation_controller", parity && ctrl.ignoredNonResponses() == wrap.ignoredNonResponses()
                    && ctrl.ignoredNonResponses() == 1 && wrap.ignoredWhilePaused() == 1);

        } finally {
            deleteTree(tempRoot);
        }

        System.out.println("== REVERSIBLE ADAPTATION TESTS passed=" + passed + " failed=" + failed + " ==");
        if (failed > 0) System.exit(1);
    }
}
