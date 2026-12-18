package dev.muse.plus;

import java.util.List;
import org.json.JSONObject;
import org.junit.Test;
import static org.junit.Assert.*;

/** PerceptionPacket v1 event classification, corroborated dHash cuts, VAD facts and JSON schema shape. */
public class PerceptionPacketEventTest {
    private static PerceptionPacket.Packet packet(String text, List<AutonomyTypes.AudioEvent> audio, String cue,
                                                  VisualStats.Stats stats, long prevHash, long hash) {
        return PerceptionPacket.build(1_000_000, "game|作品", "ゲーム", text, "STAGE CLEAR", hash, prevHash, stats, audio,
                new SileroVadGate.State(true, false, false, false, false, false, 0.05f, 0, 100), "", List.of("ミナ"),
                cue, -42.5, false);
    }

    private static List<AutonomyTypes.AudioEvent> audio(String category, double score) {
        return List.of(new AutonomyTypes.AudioEvent(category, score, 1.2));
    }

    @Test public void sceneCutNeedsTwentyBitsOrCorroboratingVisualStats() {
        long prev = 0x1000000000000000L; // a real previous frame (0 means "no previous frame")
        var plain = packet("同じ画面", List.of(), "none", VisualStats.Stats.EMPTY, prev, prev ^ 0xffL); // 8 bits, no corroboration
        assertNotEquals("scene_cut", plain.eventType());
        assertNotEquals("scene_cut", packet("同じ画面", List.of(), "none", VisualStats.Stats.EMPTY, prev, prev ^ 0xfffL).eventType());
        var red = new VisualStats.Stats(0.20, 0, 0.1, 0.4, 0.2);
        assertEquals("scene_cut", packet("同じ画面", List.of(), "none", red, prev, prev ^ 0xffL).eventType());
        assertEquals(8, packet("同じ画面", List.of(), "none", red, prev, prev ^ 0xffL).visual().dhashHamming());
        assertEquals("scene_cut", packet("同じ画面", List.of(), "none", VisualStats.Stats.EMPTY, prev, prev ^ 0xfffffL).eventType()); // 20 bits
    }

    @Test public void lowHealthBossDialogueAndTurnGapFacts() {
        assertEquals("hud_hp_critical", packet("LOW HP!", List.of(), "none", VisualStats.Stats.EMPTY, 0, 0).eventType());
        assertEquals("boss_or_entity_enter", packet("WARNING:BOSS", List.of(), "none", VisualStats.Stats.EMPTY, 0, 0).eventType());
        var speech = new SileroVadGate.State(true, true, false, false, false, false, 0.91f, 400, 0);
        var dialogue = PerceptionPacket.build(1, "s", "動画", "静かな夜", null, 0, 0, VisualStats.Stats.EMPTY, List.of(),
                speech, "こんばんは、いい夜ですね", List.of(), "none", -50, false);
        assertEquals("dialogue_turn", dialogue.eventType());
        assertEquals("こんばんは、いい夜ですね", dialogue.speechText());
        assertEquals(0.91, dialogue.audio().vadSpeechProb(), 1e-6);
        assertTrue(dialogue.observedFacts().stream().anyMatch(f -> f.startsWith("VAD:speech(0.91)")));
        var gap = new SileroVadGate.State(true, false, false, true, true, false, 0.08f, 0, 0);
        var afterGap = PerceptionPacket.build(1, "s", "動画", "", null, 0, 0, VisualStats.Stats.EMPTY, List.of(), gap,
                "", List.of(), "none", 0, false);
        assertTrue(afterGap.audio().speakerTurnGapDetected());
        assertTrue(afterGap.observedFacts().stream().anyMatch(f -> f.contains("VAD:turn_gap")));
    }

    @Test public void missingVadAndAudioStayZeroWithoutFakeFacts() {
        var p = PerceptionPacket.build(1, "s", "", "映画のワンシーン", null, 0, 0, VisualStats.Stats.EMPTY, List.of(), null,
                "", List.of(), "none", 0, true);
        assertEquals(0.0, p.audio().vadSpeechProb(), 1e-9);
        assertFalse(p.audio().speakerTurnGapDetected());
        assertTrue(p.observedFacts().stream().noneMatch(f -> f.startsWith("VAD:")));
        assertEquals("static_dwell", p.eventType());
    }

    @Test public void jsonHasEveryRequiredSchemaFieldAndValidEnums() throws Exception {
        var p = packet("STAGE CLEAR! WINNER / GAME OVER", audio("泣き声", 0.82), "win", VisualStats.Stats.EMPTY, 0, 0);
        JSONObject json = p.toJson();
        for (String key : new String[]{"timestamp", "event_type", "observed_facts", "visual_evidence", "audio_evidence",
                "detected_entities", "speech_text", "emotion_estimate", "confidence", "uncertainty", "importance", "novelty"})
            assertTrue("missing " + key, json.has(key));
        assertTrue(PerceptionPacket.EVENT_TYPES.contains(json.getString("event_type")));
        assertEquals("av_contradiction", json.getString("event_type"));
        JSONObject e = json.getJSONObject("emotion_estimate");
        assertTrue(e.getBoolean("is_uncertain_hypothesis"));
        assertTrue(PerceptionPacket.EMOTIONS.contains(e.getString("label")));
        JSONObject v = json.getJSONObject("visual_evidence");
        for (String key : new String[]{"dhash_hamming", "ocr_text", "ocr_lower_subtitle", "border_red_ratio",
                "center_gold_ratio", "laplacian_motion_var", "vlm_observation", "confidence"}) assertTrue("visual " + key, v.has(key));
        JSONObject a = json.getJSONObject("audio_evidence");
        for (String key : new String[]{"vad_speech_prob", "rms_dbfs", "yamnet_top_hits", "speaker_turn_gap_detected", "confidence"})
            assertTrue("audio " + key, a.has(key));
        assertTrue(json.getBoolean("abstain_due_to_conflict"));
        assertTrue(json.getDouble("uncertainty") >= 0.0 && json.getDouble("uncertainty") <= 1.0);
        // uptime ms / 1000: 1,000,000 ms -> 1000.0 s
        assertEquals(1000.0, json.getDouble("timestamp"), 1e-9);
    }
}
