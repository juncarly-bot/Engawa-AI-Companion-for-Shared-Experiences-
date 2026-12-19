package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 co-viewing quality diagnostics:
 * 1) separates why the Phase 11 30-minute offline trial had spoken=0 (offline model text vs decision gates vs
 *    PersonalityLayer/CoViewingDirector speech conditions) using the exact 3-second frame cadence;
 * 2) verifies world-model transitions (belief revision, contradiction, prediction hit/miss, foreshadow payoff,
 *    key person reappearance) produce deduplicated highlights mapped to existing bundled animations.
 */
public class CoViewingQualityPhase12Test {
    private static final class CountingModel implements AutonomyEngine.Model {
        int requests;
        @Override public Reply think(JSONObject context, String model, boolean allowed) { requests++; return new Reply(null, false); }
        @Override public Reply reflect(org.json.JSONArray nodes, org.json.JSONArray opinions, String model, boolean allowed) { requests++; return new Reply(null, false); }
    }

    /** Simulates a real model returning short in-character text (used only to isolate gate behaviour offline). */
    private static final class ScriptedModel implements AutonomyEngine.Model {
        int requests;
        @Override public Reply think(JSONObject context, String model, boolean allowed) {
            requests++;
            String[] texts = {
                    "ゲームの展開が気になりますわね。", "今の一手は見事でしたわ。", "惜しい場面でしたけれど、次も見ていますわ。",
                    "灯台の場面、静かで綺麗ですわね。", "ミナの言葉が気にかかりますわ。", "波の音が聞こえてきますわね。",
                    "読書の時間は静かに見守っていますわ。", "集中していらっしゃるようですわね。",
                    "この問題、面白い考え方ですわね。", "勉強も佳境ですわね。"};
            String text = texts[(requests - 1) % texts.length];
            try {
                JSONObject o = new JSONObject()
                        .put("inner_thought", "").put("text", text).put("intent", "observation")
                        .put("emotion", "curious").put("animation_hint", "curious_lean")
                        .put("urge", 0.72).put("expected_impact", 0.6).put("information_gap", 0.4)
                        .put("memory_summary", "");
                return new Reply(o, true);
            } catch (Exception impossible) { throw new IllegalStateException(impossible); }
        }
        @Override public Reply reflect(org.json.JSONArray nodes, org.json.JSONArray opinions, String model, boolean allowed) {
            requests++;
            return new Reply(null, false);
        }
    }

    private record Scene(String activity, String text, String subtitle, String cue, boolean dialogue, boolean tense, String audio) {}

    private static Scene scene(int frame) {
        int phase = (frame / 20) % 4;
        int step = frame % 20;
        if (phase == 0) {
            String[] texts = {"ステージ1 開始", "SCORE 1200", "STAGE CLEAR! 勝利", "GAME OVER 敗北", "ボス出現 WARNING:BOSS"};
            String text = texts[step % texts.length];
            String cue = text.contains("STAGE CLEAR") ? "win" : text.contains("GAME OVER") ? "loss" : "none";
            String audio = text.contains("STAGE CLEAR") ? "歓声" : text.contains("ボス出現") ? "警報音" : "会話";
            return new Scene("ゲーム", text, "", cue, step % 5 == 4, false, audio);
        }
        if (phase == 1) {
            String[] texts = {"第3話 港の別れ", "「行かないで」とミナが言った", "波の音だけが聞こえる", "灯台の明かりが消えた"};
            String text = texts[step % texts.length];
            boolean dialogue = step % 4 == 1, tense = step % 4 == 3;
            String cue = dialogue ? "none" : tense ? "surprise" : "sad";
            String audio = dialogue ? "会話" : step % 4 == 2 ? "音楽" : "";
            return new Scene("動画", text, "", cue, dialogue, tense, audio);
        }
        if (phase == 2) {
            String[] texts = {"第4章 灯台の秘密", "静かな読書の時間", "ページをめくる音", "文章に集中している"};
            return new Scene("読書", texts[step % texts.length], "", "none", false, false, "");
        }
        String[] texts = {"数学 第5問", "集中して解く", "ノートに式を書く", "残り3問"};
        return new Scene("勉強", texts[step % texts.length], "", "none", false, false, "");
    }

    private static AutonomyConfig config() throws Exception {
        return AutonomyConfig.v3(new String(Files.readAllBytes(Path.of("src/main/assets/autonomy/v3_optimized_config.json")), StandardCharsets.UTF_8));
    }

    private static final class Stats {
        int candidates, spoken, adjusted, modelRequests, reviewBodyOnly, reviewQuietBody, reviewRepeat, reviewInterrupt;
        final Map<String, Integer> actions = new TreeMap<>();
        final Map<String, Integer> reasons = new TreeMap<>();
    }

    private static Stats simulate30Minutes(boolean scriptedModel, boolean personality, boolean directorEnabled, int frames) throws Exception {
        AutonomyConfig config = config();
        config.perception_hygiene = true;
        AutonomyEngine.Model model = scriptedModel ? new ScriptedModel() : new CountingModel();
        var engine = new AutonomyEngine(config, model);
        if (personality) engine.personalityLayer(new PersonalityLayer(true, true));
        var memory = new NarrativeMemory(new Phase10E2ETest.MapStore());
        var link = new NarrativeLink();
        var sessions = new AutonomyBridge.Sessions();
        var director = new CoViewingDirector();
        int[] pixels = new int[64 * 36];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff101820 + (i * 2654435761L > 0 ? 0x00040506 : 0);
        var stats = VisualStats.analyze(pixels, 64, 36);
        var ref = NarrativeMemory.ref("灯火の島・第1話");
        long wall = System.currentTimeMillis();
        int longHash = 0x13572468;
        Stats out = new Stats();
        for (int f = 0; f < frames; f++) {
            Scene scene = scene(f);
            wall += 3000;
            longHash = longHash * 1103515245 + 12345;
            List<AutonomyTypes.AudioEvent> audio = scene.audio().isEmpty() ? List.of()
                    : List.of(new AutonomyTypes.AudioEvent(scene.audio(), .75, 1.0));
            var packet = PerceptionPacket.build(wall, "coving", scene.activity(), scene.text(), scene.subtitle(),
                    longHash, longHash - 1, stats, audio, SileroVadGate.State.unavailable(), "", List.of("ミナ"),
                    scene.cue(), -45, false);
            memory.bind(ref, "dev.muse.coving", scene.activity(), scene.text(), wall);
            var story = link.frame(memory, "dev.muse.coving", scene.text(), "", wall);
            var o = new AutonomyBridge.Observation(wall, 20, "dev.muse.coving", ref.title(), scene.activity(),
                    scene.text(), scene.subtitle(), longHash, audio, "", false, scene.dialogue(), scene.tense(),
                    true, List.of("ミナ"), "").withStory(story).withPacket(packet);
            var decision = engine.step(AutonomyBridge.tick(o, sessions.at("dev.muse.coving", ref.title(), wall),
                    wall / 1000.0, f + 1), List.of(), List.of()).decision();
            out.actions.merge(decision.action(), 1, Integer::sum);
            out.reasons.merge(decision.reasonCode(), 1, Integer::sum);
            if (decision.emitsText()) out.candidates++;
            boolean outcome = PerceptionRules.outcome(scene.text() + " " + scene.subtitle()) != PerceptionRules.Outcome.NONE;
            CoViewingDirector.Review review = director.review(wall, decision, new CoViewingDirector.Context(scene.activity(),
                    scene.cue(), outcome, scene.dialogue(), scene.tense(), false, false, false));
            if (directorEnabled && review.adjusted()) {
                out.adjusted++;
                switch (review.code()) {
                    case "COVIEW_REPEAT_OPENING", "COVIEW_REPEAT_TEXT" -> out.reviewRepeat++;
                    case "COVIEW_INTERRUPT_GUARD" -> out.reviewInterrupt++;
                    case "COVIEW_QUIET_BODY" -> out.reviewQuietBody++;
                    case "COVIEW_BODY_ONLY" -> out.reviewBodyOnly++;
                    default -> { }
                }
            } else if (review.decision().emitsText()) {
                out.spoken++;
                director.record(wall, review.decision().text(), scene.activity());
            }
        }
        out.modelRequests = scriptedModel ? ((ScriptedModel) model).requests : ((CountingModel) model).requests;
        System.out.println("EngawaPhase12 coview frames=" + frames + " scripted=" + scriptedModel + " personality=" + personality
                + " director=" + directorEnabled + " modelRequests=" + out.modelRequests + " candidates=" + out.candidates
                + " spoken=" + out.spoken + " adjusted=" + out.adjusted + " bodyOnly=" + out.reviewBodyOnly
                + " quietBody=" + out.reviewQuietBody + " repeat=" + out.reviewRepeat + " interrupt=" + out.reviewInterrupt
                + " actions=" + out.actions + " reasons=" + out.reasons);
        return out;
    }

    @Test public void phase11ZeroSpokenIsExplainedByOfflineModelNotByGates() throws Exception {
        // Same 600-frame / 30-minute cadence as the Phase 11 device trial (3 s per frame, 20 frames per minute).
        Stats offlineNoPersonality = simulate30Minutes(false, false, true, 600);
        Stats offlineWithPersonality = simulate30Minutes(false, true, true, 600);
        Stats scriptedNoPersonality = simulate30Minutes(true, false, true, 600);
        Stats scriptedFull = simulate30Minutes(true, true, true, 600);

        // Attribution (Phase 11 spoke=0): the offline counting model returns empty text, so the normal LLM path
        // yields no candidate. Only the rare device resurface fallback (AutonomyTopicBuffer) fires (~1 per 30 min);
        // before Phase 12 that fallback used the fixed prefix "さっき気になっていたのですが、", which PersonalityLayer
        // suppressed as PERSONALITY_TEMPLATE_PREFIX, turning 1 candidate into spoken=0. CoViewingDirector adjusted
        // nothing. The fallback prefix stays unchanged to preserve research parity; this test records that isolated
        // cause instead of treating spoken=0 as a gate failure.
        assertTrue("offline model yields very few device fallback candidates (rare by design): " + offlineNoPersonality.candidates,
                offlineNoPersonality.candidates >= 1 && offlineNoPersonality.candidates <= 3);
        assertTrue("without PersonalityLayer the fallback is spoken", offlineNoPersonality.spoken >= 1);
        assertEquals("with PersonalityLayer the canned fallback prefix is suppressed before a candidate exists",
                0, offlineWithPersonality.candidates);
        assertEquals("with PersonalityLayer spoken=0", 0, offlineWithPersonality.spoken);
        assertTrue("suppression reason is PERSONALITY_TEMPLATE_PREFIX: " + offlineWithPersonality.reasons,
                offlineWithPersonality.reasons.getOrDefault("PERSONALITY_TEMPLATE_PREFIX", 0) >= 1);
        assertEquals("no CoViewingDirector speech adjustment is involved for the offline case", 0, offlineWithPersonality.adjusted);
        assertTrue("engine still runs offline model requests", offlineNoPersonality.modelRequests > 0);
        // Direct proof of the suppression reason (independent of the 600-frame simulation).
        PersonalityLayer layer = new PersonalityLayer(true, true);
        assertEquals("PERSONALITY_TEMPLATE_PREFIX",
                layer.suppressionReason("さっき気になっていたのですが、先ほどの場面を思い出しますわね。", "resurface", 1000.0,
                        false, "curious", 0.7, 0));

        // With a scripted text-returning model (simulating a real LLM) speech candidates are plentiful; the
        // PersonalityLayer/Director are enabled but the scripted replies are in-character so speech still occurs.
        assertTrue("scripted model produces candidates offline: " + scriptedNoPersonality.candidates, scriptedNoPersonality.candidates > 0);
        assertTrue("scripted full pipeline still speaks: " + scriptedFull.spoken, scriptedFull.spoken > 0);
        assertTrue("spoken is always a subset of candidates", scriptedFull.spoken <= scriptedFull.candidates);
        assertTrue("not everything is suppressed: " + scriptedFull.spoken + "/" + scriptedFull.candidates,
                scriptedFull.spoken >= Math.max(1, scriptedFull.candidates / 2));
        assertTrue("scripted no-personality also speaks", scriptedNoPersonality.spoken > 0);
    }

    @Test public void worldModelHighlightsMapKeyTransitionsToBundledAnimationsOnce() {
        MapPersistence store = new MapPersistence();
        long t = 1_800_000_000_000L;
        WorldModelSession session = new WorldModelSession(store);
        // belief revision (value change at a later transition)
        session.recordFact("扉", "閉まっている", t, "sensor:screen", 0.9);
        session.recordFact("扉", "開いている", t + 10, "sensor:screen", 0.9);
        // contradiction (two equal-time independent claims)
        session.recordFact("容疑", "A", t + 20, "doc:a", 0.92);
        session.recordFact("容疑", "B", t + 20, "doc:b", 0.92);
        // prediction hit and miss through the device prediction bridge
        session.recordPredictionOutcome("ミナは戻る", true, 80, t + 30, "灯台の秘密");
        session.recordPredictionOutcome("トウマは戻らない", false, 75, t + 40, "灯台の秘密");
        // foreshadow + payoff
        session.recordForeshadow("古い鍵の謎", t + 50, List.of("object:鍵"));
        session.resolveForeshadow("古い鍵の謎", "宝箱が開いた", t + 60);
        // key person reappearance
        session.noteKeyPersonReappearance("ミナ", "灯台の秘密", t + 70);

        List<WorldModelSession.Highlight> highlights = session.drainHighlights(t + 100, t + 100);
        Map<String, WorldModelSession.Highlight> byType = new LinkedHashMap<>();
        for (var h : highlights) {
            byType.putIfAbsent(h.type, h);
            assertTrue("highlight animation is bundled: " + h.animation, AutonomyPersona.ALL_ANIMATIONS.contains(h.animation));
            assertTrue("summary is short", h.summary.length() <= 160);
        }
        assertTrue("belief revision highlight: " + byType.keySet(), byType.containsKey("belief_revised"));
        assertEquals("realization", byType.get("belief_revised").animation);
        assertTrue("contradiction highlight: " + byType.keySet(), byType.containsKey("contradiction"));
        assertEquals("debate", byType.get("contradiction").animation);
        assertTrue("prediction hit highlight: " + byType.keySet(), byType.containsKey("prediction_hit"));
        assertEquals("nod", byType.get("prediction_hit").animation);
        assertTrue("prediction miss highlight: " + byType.keySet(), byType.containsKey("prediction_miss"));
        assertEquals("emotional_silence", byType.get("prediction_miss").animation);
        assertTrue("foreshadow payoff highlight: " + byType.keySet(), byType.containsKey("foreshadow_payoff"));
        assertEquals("realization", byType.get("foreshadow_payoff").animation);
        assertTrue("reappearance highlight: " + byType.keySet(), byType.containsKey("key_person_reappeared"));
        assertEquals("curious_lean", byType.get("key_person_reappeared").animation);

        assertTrue("second drain does not repeat consumed highlights", session.drainHighlights(t + 101, t + 101).isEmpty());
        assertTrue("restart does not replay consumed history as new highlights",
                new WorldModelSession(store).drainHighlights(t + 200, t + 200).isEmpty());
    }

    private static final class MapPersistence implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new java.util.ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }
}
