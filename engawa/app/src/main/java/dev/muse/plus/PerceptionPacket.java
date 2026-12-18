package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * PerceptionPacket v1 (research configs/PERCEPTION_PACKET_SCHEMA.json). One multimodal observation with the strict
 * separation the research requires: {@code observedFacts} are sensor/OCR/ASR facts only, {@code emotionEstimate} is
 * always an uncertain hypothesis ({@code is_uncertain_hypothesis = true}; SenseVoice emotion OOD Macro-F1 = 0.078),
 * and a visual/audio contradiction sets {@code abstainDueToConflict} so a decisive remark is withheld.
 *
 * Timestamp is monotonic uptime seconds, like SystemClock.uptimeMillis() / 1000.0.
 */
final class PerceptionPacket {
    static final List<String> EVENT_TYPES = List.of("active_gameplay", "menu_or_loading", "hud_oscillation",
            "meaningless_motion", "hud_hp_critical", "transient_popup", "boss_or_entity_enter", "victory_or_clear",
            "defeat_or_ko", "audio_only_highlight", "av_contradiction", "scene_cut", "dialogue_turn",
            "reading_page_change", "static_dwell", "uncertain_abstain");
    static final List<String> EMOTIONS = List.of("neutral", "joy", "sad", "angry", "fearful", "surprised",
            "frustrated", "tense", "funny", "moved", "uncertain_abstain");

    record Visual(int dhashHamming, String ocrText, String ocrLowerSubtitle, double borderRedRatio,
                  double centerGoldRatio, double laplacianMotionVar, String vlmObservation, double confidence) {}
    record Hit(String category, double score, long durationMs) {}
    record Audio(double vadSpeechProb, double rmsDbfs, List<Hit> yamnetTopHits, boolean speakerTurnGapDetected,
                 double confidence) {}
    record Emotion(String label, boolean isUncertainHypothesis, double confidence) {}

    record Packet(double timestamp, String sessionId, String eventType, List<String> observedFacts, Visual visual,
                  Audio audio, List<String> detectedEntities, String speechText, Emotion emotionEstimate,
                  double confidence, double uncertainty, boolean abstainDueToConflict, double importance,
                  double novelty) {
        JSONObject toJson() {
            try {
                var v = new JSONObject().put("dhash_hamming", visual.dhashHamming())
                        .put("ocr_text", visual.ocrText())
                        .put("ocr_lower_subtitle", visual.ocrLowerSubtitle() == null ? JSONObject.NULL : visual.ocrLowerSubtitle())
                        .put("border_red_ratio", visual.borderRedRatio()).put("center_gold_ratio", visual.centerGoldRatio())
                        .put("laplacian_motion_var", visual.laplacianMotionVar())
                        .put("vlm_observation", visual.vlmObservation()).put("confidence", visual.confidence());
                var hits = new JSONArray();
                for (var h : audio.yamnetTopHits())
                    hits.put(new JSONObject().put("category", h.category()).put("score", h.score()).put("duration_ms", h.durationMs()));
                var a = new JSONObject().put("vad_speech_prob", audio.vadSpeechProb()).put("rms_dbfs", audio.rmsDbfs())
                        .put("yamnet_top_hits", hits).put("speaker_turn_gap_detected", audio.speakerTurnGapDetected())
                        .put("confidence", audio.confidence());
                var e = new JSONObject().put("label", emotionEstimate.label())
                        .put("is_uncertain_hypothesis", emotionEstimate.isUncertainHypothesis())
                        .put("confidence", emotionEstimate.confidence());
                return new JSONObject().put("timestamp", timestamp).put("session_id", sessionId).put("event_type", eventType)
                        .put("observed_facts", new JSONArray(observedFacts)).put("visual_evidence", v)
                        .put("audio_evidence", a).put("detected_entities", new JSONArray(detectedEntities))
                        .put("speech_text", speechText).put("emotion_estimate", e).put("confidence", confidence)
                        .put("uncertainty", uncertainty).put("abstain_due_to_conflict", abstainDueToConflict)
                        .put("importance", importance).put("novelty", novelty);
            } catch (org.json.JSONException impossible) { throw new IllegalStateException(impossible); }
        }
    }

    /** Builds the packet from local sensor facts only (no model, no network). */
    static Packet build(long wallMs, String sessionId, String activity, String screenText, String lower, long frameHash,
                        long prevHash, VisualStats.Stats stats, List<AutonomyTypes.AudioEvent> audio,
                        SileroVadGate.State vad, String speechText, List<String> entities, String cue,
                        double rmsDbfs, boolean unchanged) {
        VisualStats.Stats st = stats == null ? VisualStats.Stats.EMPTY : stats;
        String ocr = screenText == null ? "" : screenText;
        String sub = lower == null ? null : lower;
        int bits = prevHash == 0 || frameHash == 0 ? 0 : VisualStats.hamming(prevHash, frameHash);
        List<String> cats = new ArrayList<>();
        List<Hit> hits = new ArrayList<>();
        for (var a : audio == null ? List.<AutonomyTypes.AudioEvent>of() : audio) {
            if (a.score() >= 0.4 && !cats.contains(a.category())) cats.add(a.category());
            if (hits.size() < 3 && a.score() >= 0.16) hits.add(new Hit(a.category(), round(a.score(), 3), (long) (a.durationSec() * 1000)));
        }
        // Phase 7: hard conflict is contradictory sight or speech, not audio colour (tears of joy are not a conflict).
        boolean conflict = PerceptionRules.conflict(ocr, speechText);
        boolean tears = PerceptionRules.tearsOfJoy(ocr, cats);
        PerceptionRules.Outcome outcome = conflict ? PerceptionRules.Outcome.NONE : PerceptionRules.outcome(ocr);
        boolean salient = cats.contains("歓声") || cats.contains("拍手") || cats.contains("爆発音") || cats.contains("警報音")
                || cats.contains("笑い声") || cats.contains("泣き声");
        boolean speech = speechText != null && !speechText.isBlank();
        boolean vadSpeech = vad != null && vad.available() && vad.speech();
        String event = eventType(conflict, outcome, ocr, activity, bits, st, speech, vadSpeech, vad, cats, unchanged);
        List<String> facts = new ArrayList<>();
        if (!ocr.isBlank()) facts.add("OCR:'" + oneLine(ocr, 80) + "'");
        if (sub != null && !sub.isBlank()) facts.add("字幕:'" + oneLine(sub, 60) + "'");
        for (var h : hits) facts.add(String.format(Locale.ROOT, "YAMNet:%s(%.2f)", h.category(), h.score()));
        if (vad != null && vad.available()) {
            facts.add(String.format(Locale.ROOT, "VAD:%s(%.2f)", vad.speech() ? "speech" : "silence", vad.probability()));
            if (vad.speakerGap()) facts.add("VAD:turn_gap");
        }
        if (bits > 0) facts.add("画面差分:" + bits + "bit");
        double visualConfidence = clamp(0.25 + (ocr.isBlank() ? 0 : 0.45) + (bits >= 8 ? 0.15 : 0) + (st.laplacianMotionVar() > 0 ? 0.05 : 0), 0.1, 0.9);
        double audioConfidence = clamp(0.2 + (hits.isEmpty() ? 0 : 0.45) + (vad != null && vad.available() ? 0.2 : 0), 0.1, 0.9);
        double confidence = clamp(0.5 * visualConfidence + 0.3 * audioConfidence + (speech ? 0.2 : 0)
                + (st.borderRedRatio() > 0.05 ? 0.05 : 0), 0.05, 0.95);
        if (conflict) confidence = Math.min(confidence, 0.35);
        double uncertainty = conflict ? Math.max(0.75, 1 - confidence) : 1 - confidence;
        double importance = clamp(0.08 + (outcome != PerceptionRules.Outcome.NONE ? 0.6 : 0) + (salient ? 0.18 : 0)
                + (bits >= 20 ? 0.12 : 0) + 0.15 * st.motionScore(), 0, 1);
        double novelty = clamp(bits >= 20 ? 0.85 : bits >= 8 ? 0.55 : ocr.isBlank() ? 0.05 : unchanged ? 0.1 : 0.35, 0, 1);
        List<String> names = new ArrayList<>();
        for (String n : entities == null ? List.<String>of() : entities)
            if (n != null && !n.isBlank() && names.size() < 4) names.add(n);
        return new Packet(Math.rint(wallMs / 10.0) / 100.0, sessionId == null ? "" : sessionId, event, List.copyOf(facts),
                new Visual(bits, head(ocr, 240), sub == null ? null : head(sub, 120), round(st.borderRedRatio(), 4),
                        round(st.centerGoldRatio(), 4), round(st.laplacianMotionVar(), 4), "", round(visualConfidence, 4)),
                new Audio(vad != null && vad.available() ? round(vad.probability(), 4) : 0, round(rmsDbfs, 2),
                        List.copyOf(hits), vad != null && vad.speakerGap(), round(audioConfidence, 4)),
                List.copyOf(names), speech ? head(speechText.strip(), 200) : "",
                emotion(cue, conflict, tears), round(confidence, 4), round(uncertainty, 4), conflict, round(importance, 4), round(novelty, 4));
    }

    private static String eventType(boolean conflict, PerceptionRules.Outcome outcome, String ocr, String activity,
                                    int bits, VisualStats.Stats st, boolean speech, boolean vadSpeech,
                                    SileroVadGate.State vad, List<String> cats, boolean unchanged) {
        if (conflict) return "av_contradiction";
        if (outcome == PerceptionRules.Outcome.WIN) return "victory_or_clear";
        if (outcome == PerceptionRules.Outcome.LOSS) return "defeat_or_ko";
        if (PerceptionRules.bossWarning(ocr)) return "boss_or_entity_enter";
        if (PerceptionRules.lowHealth(ocr)) return "hud_hp_critical";
        boolean salient = cats.contains("歓声") || cats.contains("拍手") || cats.contains("笑い声") || cats.contains("泣き声")
                || cats.contains("爆発音") || cats.contains("警報音");
        if (bits >= 20 || bits >= 8 && (st.borderRedRatio() >= 0.06 || salient || st.laplacianMotionVar() >= 0.35)) return "scene_cut";
        if (speech || vadSpeech || (vad != null && vad.available() && vad.turnGap()) || cats.contains("会話")) return "dialogue_turn";
        if (salient) return "audio_only_highlight";
        if ("ゲーム".equals(activity)) return "active_gameplay";
        if ("読書".equals(activity) || "勉強".equals(activity)) return "reading_page_change";
        if (unchanged) return "static_dwell";
        return "menu_or_loading";
    }

    /** Conservative mapping: an uncertain hypothesis, never a fact; conflict abstains instead of guessing. */
    private static Emotion emotion(String cue, boolean conflict, boolean tears) {
        if (conflict) return new Emotion("uncertain_abstain", true, 0);
        if (tears) return new Emotion("moved", true, 0.3);
        String label = switch (cue == null ? "" : cue) {
            case "win" -> "joy";
            case "sad" -> "sad";
            case "moved" -> "moved";
            case "angry" -> "angry";
            case "scared" -> "fearful";
            case "surprise" -> "surprised";
            case "funny" -> "funny";
            case "tense" -> "tense";
            case "loss" -> "frustrated";
            default -> "neutral";
        };
        return new Emotion(label, true, "neutral".equals(label) ? 0.1 : 0.3);
    }

    private static String oneLine(String text, int max) {
        return head(text.replaceAll("\\s+", " ").strip(), max).replace("'", " ");
    }
    static String head(String text, int max) {
        if (text == null) return "";
        return text.codePointCount(0, text.length()) <= max ? text : text.substring(0, text.offsetByCodePoints(0, max));
    }
    private static double clamp(double v, double lo, double hi) { return Double.isFinite(v) ? Math.max(lo, Math.min(hi, v)) : lo; }
    private static double round(double v, int places) { double k = Math.pow(10, places); return Math.rint(v * k) / k; }

    private PerceptionPacket() {}
}
