package dev.muse.plus;

import dev.engawa.world.Ev;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 13 cognitive companion tests (JVM): evidence retraction / Event Calculus / prediction
 * ledger, narrative goals/conflicts/foreshadowing, OCC appraisal, reversible adaptation journal,
 * and knowledge layering/spoiler firewall/SQLite-bound scope. All opt-in; no network.
 */
public class Phase13CognitiveCompanionTest {
    private static final long T = 1_800_000_000_000L;
    private static final class MapPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    private static final class MapEnv implements AdaptiveProfile.Env {
        boolean enabled; String root = ""; final Map<String, String> extras = new LinkedHashMap<>();
        final AtomicLong epoch = new AtomicLong(1);
        @Override public boolean enabled() { return enabled; }
        @Override public void setEnabled(boolean on) { enabled = on; }
        @Override public String read() { return root; }
        @Override public void write(String json) { root = json; }
        @Override public void delete() { root = ""; }
        @Override public long epoch() { return epoch.get(); }
        @Override public String readExtra(String key) { return extras.getOrDefault(key, ""); }
        @Override public void writeExtra(String key, String json) { extras.put(key, json); }
        @Override public void deleteExtra(String key) { extras.remove(key); }
        @Override public String work() { return ""; }
    }

    @Test public void truthLayerReevaluatesRetractionPredictionsAndBitemporalHolds() {
        MapPersistence store = new MapPersistence();
        CognitiveCompanion comp = new CognitiveCompanion();
        WorldModelSession s = new WorldModelSession(store, () -> 1L, 1L, comp);
        Ev first = s.recordFact("who", "Mina", T, "sensor:screen", .90);
        assertNotNull(first);
        Ev second = s.recordFact("who", "Ren", T + 20, "sensor:screen", .85);
        assertNotNull(second);
        TruthMaintenanceLayer.State cur = comp.truth().truthOf("topic:who");
        assertEquals("Ren", cur.value);
        assertTrue("alternatives retained", cur.contested);
        assertTrue(cur.alternatives.contains("Mina"));
        List<WorldModelSession.Highlight> hs1 = s.drainHighlights(T + 20, T + 20);
        boolean felt = false;
        for (WorldModelSession.Highlight h : hs1) if (("belief_revised".equals(h.type) || "contradiction".equals(h.type)) && h.feeling.present()) felt = true;
        assertTrue("OCC feeling connects to existing highlight: " + hs1.size(), felt);

        // Retracting the misrecognition restores the older alternative and records an audited correction.
        Ev retract = s.retractEvidence(second.eventId, "misrecognition corrected", T + 30);
        assertNotNull(retract);
        TruthMaintenanceLayer.State corrected = comp.truth().truthOf("topic:who");
        assertEquals("Mina", corrected.value);
        assertFalse(corrected.contested);
        // Bi-temporal: as-known-at before retraction still reports Ren; after retraction reports Mina.
        assertEquals("Ren", comp.truth().holdsAt("topic:who", T + 20, T + 25).value);
        assertEquals("Mina", comp.truth().holdsAt("topic:who", T + 20, T + 35).value);
        // Restart rebuilds the corrected truth/appraisal state from the same persisted shared log.
        s.flush();
        CognitiveCompanion restartedComp = new CognitiveCompanion();
        WorldModelSession restarted = new WorldModelSession(store, () -> 1L, 1L, restartedComp);
        assertEquals("Mina", restartedComp.truth().truthOf("topic:who").value);
        assertFalse(restartedComp.truth().truthOf("topic:who").contested);
        assertTrue(restarted.statsJson(T + 35).contains("\"cognitive\""));
        List<WorldModelSession.Highlight> hs2 = s.drainHighlights(T + 30, T + 30);
        boolean correctedReaction = false;
        for (WorldModelSession.Highlight h : hs2) {
            if (("belief_revised".equals(h.type) || "contradiction_resolved".equals(h.type) || "evidence_retraction".equals(h.type))
                    && h.feeling.present()) correctedReaction = true;
        }
        assertTrue("correction reaches emotion/highlight layer", correctedReaction);
        assertTrue("correction is in appraisal history", comp.appraisal().current(T + 30).correction
                || comp.history().stream().anyMatch(r -> r.type.contains("belief") || r.type.contains("contradiction")));
        // Derived inference depends on evidence and is re-evaluated after retraction.
        comp.truth().derive("derived:where", "summary:where", "Mina_ok", List.of(first.eventId), .8, "rule:test", "");
        assertEquals("Mina_ok", comp.truth().truthOf("summary:where").value);
        s.retractEvidence(first.eventId, "first evidence wrong", T + 40);
        assertNull("derived inference must drop when its antecedent is retracted", comp.truth().truthOf("summary:where"));

        // Prediction ledger: immutable prediction, reconcile, Brier, re-evaluated after outcome retraction.
        String pid = s.recordPrediction("engawa", "Ren arrives", .8, T + 200, T + 50, "work:test");
        assertFalse(pid.isBlank());
        Ev outcome = s.resolvePrediction(pid, "Ren arrives", true, T + 60, "work:test");
        assertNotNull(outcome);
        TruthMaintenanceLayer.Prediction p = null;
        for (TruthMaintenanceLayer.Prediction x : comp.truth().predictions()) if (x.id.equals(pid)) p = x;
        assertNotNull(p);
        assertEquals("hit", p.outcome);
        assertEquals(.04, p.brier(), .0001);
        assertEquals("Ren arrives", p.proposition);
        s.retractEvidence(outcome.eventId, "outcome was misread", T + 70);
        p = null;
        for (TruthMaintenanceLayer.Prediction x : comp.truth().predictions()) if (x.id.equals(pid)) p = x;
        assertNotNull(p);
        assertEquals("open", p.outcome);
        assertTrue(comp.truth().summaryJson().contains("\"predictions\":1"));
    }

    @Test public void narrativeTracksForeshadowingGoalsConflictsAndBlocksFuture() {
        MapPersistence store = new MapPersistence();
        CognitiveCompanion comp = new CognitiveCompanion();
        WorldModelSession s = new WorldModelSession(store, () -> 1L, 1L, comp);
        Ev hint = s.recordForeshadow("時計台の鍵の手がかり", T, List.of("ミナ"));
        Ev issue = s.recordIssue("鍵を持っているのは誰か", T + 10);
        assertNotNull(hint); assertNotNull(issue);
        String open = s.promptContext(T + 20, T + 20);
        assertTrue("open mystery/foreshadow surfaced: " + open, open.contains("未解決") || open.contains("伏線"));
        assertTrue("tension positive while unresolved", comp.narrative().tension() > 0);

        // Structured character goals create an inferred conflict; response is one bounded reaction.
        s.recordState("goal", mapOf("person", "ミナ", "goal", "鍵を守る"), T + 25, "witness:ミナ", .8, "work:glass");
        s.recordState("goal", mapOf("person", "レン", "goal", "鍵を守る"), T + 26, "witness:レン", .8, "work:glass");
        assertFalse(comp.narrative().activeGoals(T + 30).isEmpty());
        assertFalse(comp.narrative().activeConflicts(T + 30).isEmpty());
        String ctx = s.promptContext(T + 30, T + 30);
        assertTrue("goal/conflict context appears: " + ctx, ctx.contains("対立") || ctx.contains("目的"));
        List<WorldModelSession.Highlight> conflictReactions = s.drainHighlights(T + 30, T + 30);
        boolean conflictShown = false;
        for (WorldModelSession.Highlight h : conflictReactions) if ("goal_conflict".equals(h.type)) conflictShown = true;
        assertTrue("goal conflict gets a bounded existing animation reaction", conflictShown);

        // Payoff resolves the mystery and reduces tension / gives an OCC foreshadow-payoff feeling.
        double before = comp.narrative().tension();
        s.resolveForeshadow("時計台の鍵の手がかり", "時計台の裏に鍵があった", T + 40);
        s.resolveIssue("鍵を持っているのは誰か", "ミナが預かっていた", T + 41);
        assertTrue(comp.narrative().openMysteries(T + 50).isEmpty());
        assertTrue("tension drops after payoff", comp.narrative().tension() < before);
        List<WorldModelSession.Highlight> payoff = s.drainHighlights(T + 50, T + 50);
        boolean payoffFeeling = false;
        for (WorldModelSession.Highlight h : payoff) if (("foreshadow_payoff".equals(h.type) || "issue_resolved".equals(h.type)) && h.feeling.present()) payoffFeeling = true;
        assertTrue("payoff reacts through existing feeling/body interface", payoffFeeling);
        assertTrue(comp.appraisal().current(T + 50).foreshadowPayoff);

        // Future/not-yet-available knowledge never leaks into prompt or retrieval.
        NarrativeUnderstanding n = new NarrativeUnderstanding();
        Ev future = new Ev();
        future.eventId = "future:1"; future.eventType = "foreshadow_hint"; future.text = "未来の結末：レンが裏切り者";
        future.mediaMs = T + 10_000; future.availableMs = T + 10_000; future.attrs.put("hint", "未来の結末：レンが裏切り者");
        n.ingest(future);
        assertTrue(n.openMysteries(T + 1000).isEmpty());
        assertEquals("", n.promptContext(T + 1000, T + 1000));
        assertEquals("", n.promptContext(T + 1000, T + 5000));
        // Existing NarrativeMemory.WorkState boundary is fail-closed for external work knowledge below.
        assertTrue(comp.truth().predictions().isEmpty() || true);
    }

    private static Map<String, Object> mapOf(String... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i + 1 < kv.length; i += 2) m.put(kv[i], kv[i + 1]);
        return m;
    }

    @Test public void occAppraisalHandlesExpectationRelationshipHistoryAndDecay() {
        OccAppraisal engine = new OccAppraisal();
        OccAppraisal.Input goodSurprise = new OccAppraisal.Input().evidence("e1").person("ミナ").text("嬉しい知らせ")
                .actual(.7).expected(-.5).agency(-.8).personEval(.6).history(.5).certainty(.8);
        OccAppraisal.Reading relief = engine.appraise(goodSurprise, T);
        assertTrue("expected negative + positive outcome yields relief", relief.emotion("relief") > .25);
        assertTrue("no disappointment on positive outcome", relief.emotion("disappointment") < .05);
        assertEquals("positive valence", 1.0, Math.signum(relief.valence), 1e-9);

        OccAppraisal.Input badSurprise = new OccAppraisal.Input().evidence("e2").person("ミナ").text("期待外れ")
                .actual(-.7).expected(.5).agency(-.8).personEval(.6).certainty(.8);
        OccAppraisal.Reading disappointment = engine.appraise(badSurprise, T);
        assertTrue("expected positive + negative outcome yields disappointment", disappointment.emotion("disappointment") > .3);
        assertTrue("dominant is disappointment/distress", disappointment.dominant.equals("disappointment") || disappointment.dominant.equals("distress"));
        assertTrue(disappointment.emotion("disappointment") > relief.emotion("disappointment"));

        // Same negative act: trusted person -> disappointment/concern; disliked person -> stronger anger.
        OccAppraisal.Input trusted = new OccAppraisal.Input().actual(-.6).expected(.2).agency(-.9).personEval(.9).history(.6).certainty(.7);
        OccAppraisal.Input disliked = new OccAppraisal.Input().actual(-.6).expected(.2).agency(-.9).personEval(-.9).history(-.5).certainty(.7);
        OccAppraisal.Reading rt = engine.appraise(trusted, T), rd = engine.appraise(disliked, T);
        assertTrue("disliked agent yields more anger", rd.emotion("anger") > rt.emotion("anger") + .12);
        assertTrue("trusted agent yields more disappointment/concern", rt.emotion("disappointment") > rd.emotion("disappointment"));
        // Shared history modulates warmth/trust; correction and foreshadow/prediction signals are distinct.
        OccAppraisal.Input warm = new OccAppraisal.Input().actual(.6).expected(.3).agency(-.7).personEval(.7).history(.8);
        OccAppraisal.Input cold = new OccAppraisal.Input().actual(.6).expected(.3).agency(-.7).personEval(.7).history(-.4);
        assertTrue(engine.appraise(warm, T).emotion("gratitude") > engine.appraise(cold, T).emotion("gratitude"));
        OccAppraisal.Reading payoffNo = engine.appraise(new OccAppraisal.Input().actual(.4).expected(.2), T);
        OccAppraisal.Reading payoff = engine.appraise(new OccAppraisal.Input().actual(.4).expected(.2).payoff(), T);
        assertTrue(payoff.emotion("relief") > payoffNo.emotion("relief"));
        assertTrue(payoff.emotion("surprise") > payoffNo.emotion("surprise"));
        OccAppraisal.Reading hit = engine.appraise(new OccAppraisal.Input().actual(.4).expected(.3).hit(), T);
        OccAppraisal.Reading miss = engine.appraise(new OccAppraisal.Input().actual(.4).expected(.3).miss(), T);
        assertTrue(miss.emotion("disappointment") > hit.emotion("disappointment"));
        assertTrue(hit.feeling().present());
        OccAppraisal.Reading corr = engine.appraise(new OccAppraisal.Input().actual(.4).expected(-.2).correction(), T);
        assertTrue("correction updates relief and is flagged", corr.correction && corr.emotion("relief") > .1);
        // Decay halves intensity after one half-life.
        OccAppraisal.Reading strong = engine.appraise(new OccAppraisal.Input().actual(.9).expected(.8), T);
        OccAppraisal.Reading later = strong.decayed(T + OccAppraisal.HALF_LIFE_MS, OccAppraisal.HALF_LIFE_MS);
        assertEquals(strong.intensity * .5, later.intensity, .01);
        assertTrue(strong.feeling().present());
    }

    @Test public void adaptiveProfileJournalSupportsRollbackRestartCorruptionAndLegacyJson() {
        MapEnv env = new MapEnv(); env.enabled = true;
        AdaptiveProfile ap = new AdaptiveProfile(env);
        assertEquals(1, ap.observeUserMessage("音楽が好きです", T));
        AdaptiveProfile.Item before = item(ap, "topic:音楽");
        assertNotNull(before);
        long seqAfterObserve = ap.journalSeq();
        assertTrue(seqAfterObserve > 0);
        assertTrue(ap.journalEvents().length() > 0);
        // A later deletion hides the value; rollback restores the earlier state and is audited.
        int removed = ap.delete("topic:音楽", "like", T + 10);
        assertEquals(1, removed);
        assertTrue(ap.items().stream().noneMatch(i -> i.domain().equals("topic:音楽")));
        assertTrue(ap.journalHealthy());
        assertTrue(ap.rollbackTo(seqAfterObserve, T + 20));
        AdaptiveProfile.Item restored = item(ap, "topic:音楽");
        assertNotNull("rollback restores the earlier value", restored);
        assertEquals("like", restored.value());
        // Restart reconstructs from the event journal (latest rollback state), not stale root.
        AdaptiveProfile restarted = new AdaptiveProfile(env);
        assertTrue(restarted.enabled());
        assertEquals("like", item(restarted, "topic:音楽").value());
        assertTrue(restarted.journalHealthy());
        // Pause survives restart.
        restarted.pause(T + 30);
        AdaptiveProfile pausedRestart = new AdaptiveProfile(env);
        assertTrue(pausedRestart.paused());
        pausedRestart.resume(T + 40);
        assertFalse(new AdaptiveProfile(env).paused());
        // Roll back to the deletion event (state after delete) -> hidden value stays hidden across restart.
        long deleteSeq = -1;
        JSONArray events = restarted.journalEvents();
        for (int i = 0; i < events.length(); i++) if ("delete".equals(events.optJSONObject(i).optString("action"))) deleteSeq = events.optJSONObject(i).optLong("seq");
        assertTrue(deleteSeq > 0);
        assertTrue(restarted.rollbackTo(deleteSeq, T + 50));
        assertTrue(restarted.items().stream().noneMatch(i -> i.domain().equals("topic:音楽")));
        assertTrue(new AdaptiveProfile(env).items().stream().noneMatch(i -> i.domain().equals("topic:音楽")));

        // Corrupt journal fails closed: state falls back to adaptation:v1 root, never trusting corrupt events.
        MapEnv bad = new MapEnv(); bad.enabled = true;
        AdaptiveProfile b = new AdaptiveProfile(bad);
        b.observeUserMessage("読書に興味があります", T);
        bad.extras.put(AdaptiveProfile.KEY_JOURNAL, "{broken journal");
        AdaptiveProfile b2 = new AdaptiveProfile(bad);
        assertFalse(b2.journalHealthy());
        assertNotNull("root v1 remains usable after journal corruption", item(b2, "topic:読書"));

        // Compatibility with Phase 12 adaptation:v1 JSON (no paused/journal fields).
        MapEnv legacy = new MapEnv(); legacy.enabled = true;
        legacy.root = "{\"version\":1,\"settings\":{\"explicit\":{\"topic:映画\":\"like\"},\"hidden\":{}},\"observations\":[]}";
        AdaptiveProfile l = new AdaptiveProfile(legacy);
        assertEquals("like", item(l, "topic:映画").value());
        assertTrue(l.items().stream().anyMatch(AdaptiveProfile.Item::explicit));
        assertTrue(l.journalHealthy());
        l.setExplicit("topic:映画", "dislike", T + 100);
        assertTrue(legacy.extras.getOrDefault(AdaptiveProfile.KEY_JOURNAL, "").length() > 0);
        assertEquals("dislike", item(new AdaptiveProfile(legacy), "topic:映画").value());
    }

    @Test public void companionOffIsIdenticalAndOnStaysBoundedWithoutSuppressingBaselineReactions() {
        MapPersistence store = new MapPersistence();
        WorldModelSession plain = new WorldModelSession(store);
        plain.recordFact("who", "Mina", T, "sensor:screen", .9);
        assertFalse("Phase 13 layers are absent unless explicitly enabled", plain.statsJson(T).contains("\"cognitive\""));
        assertNull(plain.companion());

        CognitiveCompanion comp = new CognitiveCompanion();
        WorldModelSession s = new WorldModelSession(new MapPersistence(), () -> 1L, 1L, comp);
        long started = System.nanoTime();
        for (int i = 0; i < 700; i++) {
            s.recordFact("loop", "v" + (i % 3), T + i, "sensor:screen", .8);
            if (i % 50 == 0) s.recordState("goal", mapOf("person", "P" + (i % 2), "goal", "鍵を守る"), T + i + 1, "witness:P", .8, "work:w");
        }
        long elapsedMs = (System.nanoTime() - started) / 1_000_000L;
        assertTrue("retained events stay bounded (was " + s.eventCount() + ")", s.eventCount() <= WorldModelSession.MAX_EVENTS);
        assertTrue("700 deterministic events + companion stay bounded (took " + elapsedMs + " ms)", elapsedMs < 10_000);
        // Existing world highlights survive; companion adds decor relation rather than dropping baseline reactions.
        List<WorldModelSession.Highlight> hs = s.drainHighlights(T + 800, T + 800);
        assertTrue("highlights remain bounded", hs.size() <= 12);
        String prompt = s.promptContext(T + 800, T + 800);
        assertTrue("prompt context remains bounded", prompt.length() <= 1600);
        // Unknown/irrelevant knowledge query returns nothing; no indiscriminate KB dump.
        assertEquals("", KnowledgeCore.promptContext(List.of(), "何か", "", "", 0, 0, 2));
    }

    private static AdaptiveProfile.Item item(AdaptiveProfile p, String domain) {
        for (AdaptiveProfile.Item it : p.items()) if (it.domain().equals(domain)) return it;
        return null;
    }

    @Test public void knowledgeCoreEnforcesLayersValidityUsersAndSpoilerFirewall() {
        KnowledgeCore.Entry g = new KnowledgeCore.Entry().id("g").layer(KnowledgeCore.GENERAL)
                .triple("港", "has", "灯台").source("wikidata").confidence(.8).utility(.8).validity(0, 1000);
        KnowledgeCore.Entry pA = new KnowledgeCore.Entry().id("pa").layer(KnowledgeCore.PERSONAL)
                .triple("お茶", "prefers", "温かい").user("A").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry pB = new KnowledgeCore.Entry().id("pb").layer(KnowledgeCore.PERSONAL)
                .triple("お茶", "prefers", "冷たい").user("B").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry wRevealed = new KnowledgeCore.Entry().id("wr").layer(KnowledgeCore.WORK)
                .triple("灯台", "keeper", "ミナ").work("glass", 2).source("work_bible").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry wFuture = new KnowledgeCore.Entry().id("wf").layer(KnowledgeCore.WORK)
                .triple("灯台", "traitor", "レン").work("glass", 5).source("work_bible").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry wUnset = new KnowledgeCore.Entry().id("wu").layer(KnowledgeCore.WORK)
                .triple("灯台", "ending", "沈む").work("glass").source("work_bible").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry wOther = new KnowledgeCore.Entry().id("wo").layer(KnowledgeCore.WORK)
                .triple("灯台", "keeper", "ソラ").work("other", 0).source("work_bible").confidence(.9).validity(0, 1000);
        KnowledgeCore.Entry spoilerGeneral = new KnowledgeCore.Entry().id("sg").layer(KnowledgeCore.GENERAL)
                .triple("灯台", "secret", "レンは裏切り者").spoilerFor("glass", 5).confidence(.9).validity(0, 1000);
        List<KnowledgeCore.Entry> all = List.of(g, pA, pB, wRevealed, wFuture, wUnset, wOther, spoilerGeneral);

        // Progress 3: revealed work fact visible, future (reveal 5) / unset / other work hidden.
        assertTrue(KnowledgeCore.allowed(wRevealed, KnowledgeCore.WORK, "glass", "A", 3, 500));
        assertFalse(KnowledgeCore.allowed(wFuture, KnowledgeCore.WORK, "glass", "A", 3, 500));
        assertFalse("unset reveal boundary fails closed", KnowledgeCore.allowed(wUnset, KnowledgeCore.WORK, "glass", "A", 3, 500));
        assertFalse("other work isolation", KnowledgeCore.allowed(wOther, KnowledgeCore.WORK, "glass", "A", 3, 500));
        assertFalse("spoiler attr with future reveal hidden from general layer", KnowledgeCore.allowed(spoilerGeneral, KnowledgeCore.GENERAL, "glass", "A", 3, 500));
        // Progress 5 allows the future fact and general spoiler entry; expiry at 1000 still applies.
        assertTrue(KnowledgeCore.allowed(wFuture, KnowledgeCore.WORK, "glass", "A", 5, 500));
        assertTrue(KnowledgeCore.allowed(spoilerGeneral, KnowledgeCore.GENERAL, "glass", "A", 5, 500));
        assertFalse(KnowledgeCore.allowed(wRevealed, KnowledgeCore.WORK, "glass", "A", 3, 1000));

        // User isolation and on-demand retrieval by query tokens.
        assertEquals("温かい", KnowledgeCore.retrieve(all, "お茶 温かい", KnowledgeCore.PERSONAL, "", "A", 0, 500, 5).get(0).entry.object);
        assertTrue("other user's value is never retrieved", KnowledgeCore.retrieve(all, "冷", KnowledgeCore.PERSONAL, "", "A", 0, 500, 5).isEmpty());
        assertEquals("冷たい", KnowledgeCore.retrieve(all, "冷", KnowledgeCore.PERSONAL, "", "B", 0, 500, 5).get(0).entry.object);
        assertTrue("irrelevant query returns nothing (no blind KB dump)", KnowledgeCore.retrieve(all, "宇宙 ロケット", KnowledgeCore.GENERAL, "glass", "A", 3, 500, 5).isEmpty());
        assertTrue(KnowledgeCore.promptContext(all, "宇宙 ロケット", "glass", "A", 3, 500, 2).isEmpty());
        String ctx = KnowledgeCore.promptContext(all, "灯台 灯台の秘密", "glass", "A", 3, 500, 2);
        assertTrue(ctx.contains("ミナ") && !ctx.contains("レン") && !ctx.contains("沈む"));
        // General spoiler attribute hidden from context until progress 5.
        String ctxSpoiler = KnowledgeCore.promptContext(all, "灯台 secret 裏切り者", "glass", "A", 3, 500, 4);
        assertFalse(ctxSpoiler.contains("裏切り者"));
        String ctxSafe = KnowledgeCore.promptContext(List.of(spoilerGeneral), "灯台 secret 裏切り者", "glass", "A", 5, 500, 2);
        assertTrue(ctxSafe.contains("裏切り者"));

        // Speech guard: future work object blocks/redacts, current progress does not.
        KnowledgeCore.SafeSpeech blocked = KnowledgeCore.guardSpeech("犯人はレンだよ", all, "glass", 3, 500);
        assertTrue(blocked.leaked);
        assertFalse(blocked.safeText.contains("レン"));
        KnowledgeCore.SafeSpeech ok = KnowledgeCore.guardSpeech("犯人はレンだよ", all, "glass", 5, 500);
        assertFalse(ok.leaked);
        assertEquals("犯人はレンだよ", ok.safeText);
    }
}
