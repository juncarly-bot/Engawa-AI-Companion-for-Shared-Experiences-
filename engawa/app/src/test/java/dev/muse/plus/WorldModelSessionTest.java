package dev.muse.plus;

import dev.engawa.world.BeliefEngine;
import dev.engawa.world.PredictionEngine;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 11 Dynamic World Model runtime bridge tests: screen/dialogue observation conversion, fact vs inference
 * separation, continuity/persistence across restart, foreshadowing + prediction scoring, deliberation wording
 * (Tohoku Itako tone + hedges), existing animation-ID mapping, deletion/privacy guards and bounded long runs.
 */
public class WorldModelSessionTest {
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

    @Test public void screenObservationsBecomeContinuityBeliefsAndPromptContextSeparatesKinds() {
        MapPersistence store = new MapPersistence();
        WorldModelSession session = new WorldModelSession(store);
        long t = 1_800_000_000_000L;
        session.observeScreen(t, "jp.example.game", "ゲーム", "灯台に到着した ミナが待っている", "灯台の秘密",
                List.of("ミナ"), List.of("音楽"), false);
        String ctx = session.promptContext(t + 1000, t + 1000);
        assertTrue("observed presence in prompt: " + ctx, ctx.contains("[観測] presence:ミナ = 灯台の秘密"));
        assertTrue("observed facts labeled, not confirmed yet", !ctx.contains("[確定事実] presence:ミナ"));

        // Two independent roots (screen sensor + witness statement) confirm the same topic value.
        session.recordFact("扉", "開いている", t + 2000, "sensor:screen", 0.9);
        session.recordStatement("ミナ", "扉", "開いている", t + 2100, 0.9, "灯台の秘密");
        String confirmed = session.promptContext(t + 3000, t + 3000);
        assertTrue("two independent roots become confirmed_fact: " + confirmed, confirmed.contains("[確定事実] 扉 = 開いている"));

        // Dialogue/audio observation ingestion keeps events distinct.
        session.observeScreen(t + 4000, "jp.example.game", "動画", "「鍵は海に捨てた」", "灯台の秘密",
                List.of("ミナ", "トウマ"), List.of(), true);
        assertTrue("dialogue event ingested", session.eventCount() >= 4);
        assertTrue("stats are numeric only", session.statsJson(t + 5000).matches("[0-9{}\":,a-zA-Z]+"));
    }

    @Test public void worldStateSurvivesPersistenceAndReplayOnRestart() {
        MapPersistence store = new MapPersistence();
        long t = 1_800_000_000_000L;
        WorldModelSession first = new WorldModelSession(store);
        first.observeScreen(t, "jp.example.video", "動画", "第3話 港の別れ ミナ", "港の別れ", List.of("ミナ"), List.of("波の音"), false);
        first.recordFact("灯台", "消えている", t + 1000, "sensor:screen", 0.9);
        first.recordForeshadow("古い鍵の謎", t + 2000, List.of("object:鍵"));
        first.recordPrediction("engawa", "ミナは港へ戻る", 0.72, t + 600_000, t + 2500);
        first.flush();
        assertTrue(store.map.containsKey(WorldModelSession.KEY));
        String before = first.promptContext(t + 3000, t + 3000);
        assertTrue(before.contains("[観測] 灯台 = 消えている"));
        assertTrue(before.contains("[未回収の伏線] 古い鍵の謎"));
        assertTrue(before.contains("[予測] ミナは港へ戻る"));
        assertTrue("prediction shown with probability and unresolved label", before.contains("0.72") && before.contains("未確定"));

        WorldModelSession restarted = new WorldModelSession(store);
        assertEquals(first.eventCount(), restarted.eventCount());
        String after = restarted.promptContext(t + 4000, t + 4000);
        assertEquals("replayed context is identical", before, after);
        // Deliberate re-ingest guards against duplicates when the same event log is replayed.
        restarted.flush();
        WorldModelSession again = new WorldModelSession(store);
        assertEquals(restarted.eventCount(), again.eventCount());
    }

    @Test public void foreshadowPayoffAndPredictionResolutionScore() {
        MapPersistence store = new MapPersistence();
        long t = 1_800_000_000_000L;
        WorldModelSession session = new WorldModelSession(store);
        session.recordForeshadow("古い鍵の謎", t, List.of("object:鍵"));
        assertTrue(session.promptContext(t + 1, t + 1).contains("[未回収の伏線] 古い鍵の謎"));
        session.resolveForeshadow("古い鍵の謎", "宝箱が開いた", t + 500);
        String resolvedCtx = session.promptContext(t + 600, t + 600);
        assertFalse("resolved foreshadow leaves open list", resolvedCtx.contains("[未回収の伏線] 古い鍵の謎"));
        assertNotNull("foresight records the resolution", session.model().foresight.resolved("古い鍵の謎", t + 600));

        String hitId = session.recordPrediction("engawa", "ミナは戻る", 0.70, t + 10_000, t + 1000);
        PredictionEngine.Pred open = session.model().prediction.predictions.get(hitId);
        assertNotNull("prediction ledger entry created", open);
        assertEquals(0.70, open.probability, 1e-6);
        assertEquals("open", open.status);
        session.resolvePrediction(hitId, "ミナは戻る", true, t + 3000);
        PredictionEngine.Pred hitPred = session.model().prediction.predictions.get(hitId);
        assertEquals("hit", hitPred.status);
        assertEquals(1.0, hitPred.actual, 1e-9);
        assertEquals(0.09, hitPred.brier, 1e-6);
        PredictionEngine.Forecast hit = session.model().prediction.forecast(hitPred.propositionId, t + 4000, t + 4000);
        assertTrue("forecast resolved after payoff", hit.resolved);
        assertEquals(1.0, hit.actual, 1e-9);

        // A wrong prediction with high probability produces the earlier_prediction_wrong deliberation channel.
        String missId = session.recordPrediction("engawa", "トウマは戻らない", 0.80, t + 10_000, t + 5000);
        session.resolvePrediction(missId, "トウマは戻らない", false, t + 6000);
        List<WorldModelSession.Reflection> refl = session.deliberation(t + 7000, t + 7000);
        boolean wrong = false;
        for (WorldModelSession.Reflection r : refl) {
            if ("earlier_prediction_wrong".equals(r.type)) {
                wrong = true;
                assertTrue(r.spokenText.contains("予想は外れていた"));
                assertTrue("persona tone retained", r.spokenText.contains("ですわ") || r.spokenText.contains("かしら"));
            }
        }
        assertTrue("earlier prediction wrong candidate emitted", wrong);
        assertTrue("recent prediction error recorded", !session.model().prediction.recentErrors(t + 7000, 10).isEmpty());
    }

    @Test public void deliberationIsHedgedInCharacterAndMapsToBundledAnimationsOnly() {
        long t = 1_800_000_000_000L;
        WorldModelSession session = new WorldModelSession(new MapPersistence());
        // statement-action contradiction from independent direct observation
        session.recordStatement("トウマ", "扉の状態", "施錠", t, 0.85, "灯台");
        session.recordState("action", Map.of("person", "トウマ", "speaker", "トウマ", "topic", "扉の状態", "value", "開いた"),
                t + 100, "sensor:screen", 0.9, "灯台");
        List<WorldModelSession.Reflection> cands = session.deliberation(t + 200, t + 200);
        boolean contradiction = false;
        java.util.Set<String> allowedAnim = java.util.Set.of("curious_lean", "look_around", "emotional_silence", "nod", "head_bob");
        for (WorldModelSession.Reflection r : cands) {
            assertTrue("animation id is bundled: " + r.nonverbalAnim, allowedAnim.contains(r.nonverbalAnim));
            assertTrue("reflection keeps Itako tone", r.spokenText.contains("ですわ") || r.spokenText.contains("かしら") || r.spokenText.contains("ますわ"));
            assertFalse("no internal target keys leak into speech", r.spokenText.contains("|") || r.spokenText.contains("stmt_action"));
            if ("statement_action_contradiction".equals(r.type)) {
                contradiction = true;
                assertTrue("contradiction is hedged", r.spokenText.contains("みたい") || r.spokenText.contains("かしら"));
            }
        }
        assertTrue("statement/action contradiction deliberated", contradiction);

        // Multi-hypothesis tie stays unresolved and is spoken as "cannot judge yet".
        WorldModelSession tie = new WorldModelSession(new MapPersistence());
        tie.recordFact("容疑", "A", t, "doc:a", 0.92);
        tie.recordFact("容疑", "B", t, "doc:b", 0.92);
        String tieCtx = tie.promptContext(t + 20, t + 20);
        assertTrue("tie held as unresolved fact/inference separation: " + tieCtx, tieCtx.contains("[未解決]"));
        boolean cannotJudge = false;
        for (WorldModelSession.Reflection r : tie.deliberation(t + 30, t + 30)) {
            if ("cannot_judge_yet".equals(r.type)) {
                cannotJudge = true;
                assertTrue(r.spokenText.contains("まだ判断するには早い") || r.spokenText.contains("まだ分からない"));
            }
        }
        assertTrue("cannot_judge_yet candidate emitted on tie", cannotJudge);
        // Mapping helper always returns a bundled ID.
        for (String type : new String[]{"head_tilt", "curious_gaze", "thoughtful_pause", "quiet_nod", "thinking_pause", "unknown"}) {
            assertTrue(allowedAnim.contains(WorldModelSession.nonverbalAnimation(type)));
        }
    }

    @Test public void forgetWorkForgetTextClearAndEpochGuardProtectPrivacy() {
        MapPersistence store = new MapPersistence();
        AtomicLong epoch = new AtomicLong(1);
        long t = 1_800_000_000_000L;
        WorldModelSession session = new WorldModelSession(store, epoch::get, 1);
        session.observeScreen(t, "jp.example", "動画", "灯台の秘密 ミナ", "灯台", List.of("ミナ"), List.of(), false);
        session.observeScreen(t + 100, "jp.example", "動画", "時計台の鐘 トウマ", "時計台", List.of("トウマ"), List.of(), false);
        session.recordFact("秘密", "あおいひかり", t + 200, "sensor:screen", 0.9);
        session.flush();
        assertTrue(store.map.get(WorldModelSession.KEY).contains("灯台"));
        assertTrue("work events forgotten", session.forgetWork("灯台") >= 1);
        assertFalse("forgotten work presence no longer in prompt", session.promptContext(t + 300, t + 300).contains("presence:ミナ"));
        assertEquals("deleted text purged", 1, session.forgetText("あおいひかり"));
        assertFalse(session.promptContext(t + 400, t + 400).contains("あおいひかり"));

        // Epoch guard: after a full data wipe bumps the epoch, a late flush must not recreate world:v1.
        store.map.clear();
        epoch.incrementAndGet();
        session.observeScreen(t + 500, "jp.example", "動画", "消えるはずの観測", "灯台", List.of(), List.of(), false);
        session.flush();
        assertFalse("late flush after deletion epoch is blocked", store.map.containsKey(WorldModelSession.KEY));
        assertEquals(0, session.eventCount());

        // clear() removes both memory and persisted row for a live epoch.
        WorldModelSession fresh = new WorldModelSession(store, epoch::get, epoch.get());
        fresh.observeScreen(t + 600, "jp.example", "動画", "通常の観測", "灯台", List.of(), List.of(), false);
        fresh.flush();
        assertTrue(store.map.containsKey(WorldModelSession.KEY));
        fresh.clear();
        assertFalse(store.map.containsKey(WorldModelSession.KEY));
        assertEquals(0, fresh.eventCount());
    }

    @Test public void longRunEventLogAndPromptStayBounded() {
        MapPersistence store = new MapPersistence();
        WorldModelSession session = new WorldModelSession(store, () -> 0L, 0L);
        long t = 1_800_000_000_000L;
        for (int i = 0; i < 700; i++) {
            session.observeScreen(t + i * 1000L, "jp.example.game", "ゲーム", "シーン " + i + " ミナの観察", "作品" + (i % 3),
                    List.of("ミナ"), i % 5 == 0 ? List.of("音楽") : List.of(), false);
        }
        assertTrue("event log bounded at MAX_EVENTS", session.eventCount() <= WorldModelSession.MAX_EVENTS);
        String ctx = session.promptContext(t + 800_000, t + 800_000);
        assertTrue("prompt context bounded", ctx.length() <= 1200);
        assertFalse("no raw screen dump in prompt context", ctx.contains("シーン 699 ミナの観察"));
        session.flush();
        assertTrue("persisted log size bounded", store.map.get(WorldModelSession.KEY).length() < 600_000);
    }

    @Test public void presenceDoesNotCorroborateItselfAcrossFrames() {
        WorldModelSession session = new WorldModelSession(new MapPersistence());
        long t = 1_800_000_000_000L;
        for (int i = 0; i < 10; i++) {
            session.observeScreen(t + i * 1000L, "jp.example.video", "動画", "ミナが映っている " + i, "港の別れ",
                    List.of("ミナ"), List.of(), false);
        }
        BeliefEngine.Result r = session.model().currentBelief("topic:presence:ミナ", t + 20_000, t + 20_000);
        assertNotNull(r);
        assertEquals("灯台ではなく作品に紐づく", "港の別れ", r.value);
        assertFalse("repeated frames of the same scene do not become confirmed_fact",
                BeliefEngine.CONFIRMED_FACT.equals(r.status));
        assertEquals("only one presence transition root was recorded", 1, r.independentIds.size());
    }
}
