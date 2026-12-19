package dev.muse.plus;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 7 investigation (virtual time, deterministic): explains why the Phase 9 31-minute co-viewing trial
 * (CoViewingProductDeviceTest.thirtyMinuteCoViewingTrial) produced only spoken=1 / speechCandidates=1.
 *
 * The harness runs the v3 engine directly with an offline counting model (Reply(null,false) — no API), the
 * CoViewingDirector and NarrativeMemory; it never constructs PlaybackService, MuseOverlay or AudioEchoGuard. This test
 * replays the same 620-frame scene cycle on the JVM (same wall deltas, sessions, packets and director) and records the
 * decision reasons so the single utterance can be attributed precisely.
 */
public class Phase10CoViewingDiagnosticsTest {
    private static final class CountingModel implements AutonomyEngine.Model {
        int requests;
        @Override public Reply think(org.json.JSONObject context, String model, boolean allowed) { requests++; return new Reply(null, false); }
        @Override public Reply reflect(org.json.JSONArray nodes, org.json.JSONArray opinions, String model, boolean allowed) { requests++; return new Reply(null, false); }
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

    @Test public void thirtyOneMinuteOfflineCycleExplainsSingleUtteranceWithoutAudioEchoGuard() throws Exception {
        AutonomyConfig config = config();
        config.perception_hygiene = true;
        var model = new CountingModel();
        var engine = new AutonomyEngine(config, model);
        var memory = new NarrativeMemory(new Phase10E2ETest.MapStore());
        var link = new NarrativeLink();
        var sessions = new AutonomyBridge.Sessions();
        var director = new CoViewingDirector();
        int[] pixels = new int[64 * 36];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff101820 + (i * 2654435761L > 0 ? 0x00040506 : 0);
        var stats = VisualStats.analyze(pixels, 64, 36);
        var ref = NarrativeMemory.ref("灯火の島・第1話");
        long wall = System.currentTimeMillis();
        int frames = 620, engineSteps = 0, candidates = 0, spoken = 0, adjusted = 0;
        int longHash = 0x13572468;
        Map<String, Integer> actions = new TreeMap<>(), reasonCodes = new TreeMap<>(), speechFrames = new LinkedHashMap<>();
        Map<String, Integer> phaseCandidates = new TreeMap<>();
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
                    wall / 1000.0, ++engineSteps), List.of(), List.of()).decision();
            boolean outcome = PerceptionRules.outcome(scene.text() + " " + scene.subtitle()) != PerceptionRules.Outcome.NONE;
            var review = director.review(wall, decision, new CoViewingDirector.Context(scene.activity(), scene.cue(),
                    outcome, scene.dialogue(), scene.tense(), false, false, false));
            String phase = "phase" + ((f / 20) % 4);
            actions.merge(phase + ":" + decision.action(), 1, Integer::sum);
            reasonCodes.merge(phase + ":" + decision.reasonCode(), 1, Integer::sum);
            if (decision.emitsText()) {
                candidates++;
                phaseCandidates.merge(phase, 1, Integer::sum);
                speechFrames.put(String.format("f=%d %s/%s frame=%d action=%s reason=%s salience=%.2f think=%.2f text=[%s]",
                        f, scene.activity(), scene.text(), f, decision.action(), decision.reasonCode(),
                        decision.salience(), decision.thinkStrength(), decision.text()), review.adjusted() ? 1 : 0);
            }
            if (review.adjusted()) adjusted++;
            else if (review.decision().emitsText()) spoken++;
        }
        String line = "coving_diag frames=" + frames + " engineSteps=" + engineSteps + " modelRequests=" + model.requests
                + " speechCandidates=" + candidates + " spoken=" + spoken + " adjusted=" + adjusted
                + " audioEchoGuardUses=0 phaseCandidates=" + phaseCandidates + " actions=" + actions
                + " reasons=" + reasonCodes;
        System.out.println("EngawaPhase10 " + line);
        for (var e : speechFrames.entrySet()) System.out.println("EngawaPhase10 speech " + e.getKey() + " adjusted=" + e.getValue());
        assertEquals(engineSteps, frames);
        assertTrue("offline cycle still produces at least one speech decision", spoken >= 1);
        assertTrue("speech stays rare under the offline counting model: " + spoken, spoken <= 3);
    }
}
