package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Phase 11 perception-model acceptance registry (Stage 7 &amp; Stage 8 research handoff).
 *
 * <p>Policy: only models on the already-verified on-device path may be enabled by default. Research prototypes,
 * unverified quantized weights, simulation-only policies and non-commercial / AGPL / research-dataset weights are
 * never bundled or enabled by default. Decisions are fail-closed: unknown ids return false for bundle/default gates.
 * Emulator/JVM measurements are not device measurements; {@code deviceMeasured} stays false until Motorola edge 40
 * (Android 14+) runs are recorded in PHASE11_ANDROID_REPORT.md.
 */
final class PerceptionModelAcceptance {
    enum Status {
        EXISTING_VERIFIED_PATH, SWITCHABLE_OPT_IN, SHADOW_OPT_IN, RESEARCH_PROTOTYPE_NOT_BUNDLED,
        NOT_BUNDLED_LICENSE, NOT_ADOPTED_LOW_QUALITY, BANNED_WEIGHT, DEFERRED_DEVICE_UNVERIFIED
    }

    record Decision(String id, String category, Status status, boolean bundled, boolean enabledByDefault,
                    String license, boolean deviceMeasured, String reason) {}

    private static final Map<String, Decision> DECISIONS = new LinkedHashMap<>();

    private static void add(String id, String category, Status status, boolean bundled, boolean enabledByDefault,
                            String license, String reason) {
        DECISIONS.put(id, new Decision(id, category, status, bundled, enabledByDefault, license, false, reason));
    }

    static {
        // ---- Existing verified paths (shipped in Phase 8/9/10; unchanged defaults) ----
        add("mlkit_ocr", "screen_change", Status.EXISTING_VERIFIED_PATH, true, true,
                "Google ML Kit text recognition (ja/zh) via Gradle dependency",
                "Existing OCR path; accessibility text first, OCR fallback; emulator verified, real-device accuracy pending");
        add("screen_change_analyzer", "screen_change", Status.EXISTING_VERIFIED_PATH, true, true,
                "self-authored pure Java (no weights)", "Authoritative screen-change/dHash/OCR-reuse signature; device-verified in emulator tests");
        add("silero_vad_v5", "vad", Status.EXISTING_VERIFIED_PATH, false, true,
                "MIT (Silero VAD v5 ONNX, downloaded on first use)",
                "Existing playback-audio VAD; silences skip inference via VadSilenceGate; no always-on mic path");
        add("sensevoice_asr_int8", "asr", Status.EXISTING_VERIFIED_PATH, false, true,
                "sherpa-onnx 1.12.14 (Apache-2.0) + SenseVoice int8 model (ModelScope card; distribution terms re-check noted)",
                "Only ASR path; carries confidence and [start,end] into CommonEvent; Stage 8 Whisper-small not adopted");
        add("yamnet_tflite", "acoustic", Status.EXISTING_VERIFIED_PATH, false, true,
                "Apache-2.0 (YAMNet TFLite, downloaded on first use)",
                "Existing audio event model for playback audio; XNNPACK disabled on x86_64 emulator only; real-device latency pending");
        add("uncertainty_policy_v3", "abstention", Status.EXISTING_VERIFIED_PATH, true, true,
                "self-authored pure Java (no weights)", "Existing uncertainty/abstention gate; Stage 2 grounding abstention is an opt-in engine path");

        // ---- Stage 7 opt-in / shadow (unchanged) ----
        add("hgb7_screen_change", "screen_change", Status.SHADOW_OPT_IN, true, false,
                "self-trained on CC-BY Blender movies + synthetic events (research use)",
                "Shadow only via hgb7Shadow opt-in; ScreenChangeAnalyzer remains authoritative");
        add("judgement_v4", "abstention", Status.SWITCHABLE_OPT_IN, true, false,
                "self-authored Java port (no weights)",
                "legacy default; judgementV4Mode=shadow/v4 only, unknown-data precision unverified");

        // ---- Stage 8 research outcomes (not enabled by default) ----
        add("stage8_hgb8_change_detector", "screen_change", Status.NOT_ADOPTED_LOW_QUALITY, false, false,
                "research artifact (Blender CC-BY + synthetic frames)",
                "Stage 8 HGB8 recall ~.375 even at every-frame observation; policy performance depends on detector; not adopted");
        add("stage8_cnn_change_detector", "screen_change", Status.RESEARCH_PROTOTYPE_NOT_BUNDLED, false, false,
                "self-trained Stage 8 CNN on Blender CC-BY frames + synthetic events",
                "Best simulated detector (hr .81) but simulation-only, no validated TFLite/ONNX on-device artifact; latency/battery unmeasured");
        add("stage8_activegaze_policy", "screen_change", Status.RESEARCH_PROTOTYPE_NOT_BUNDLED, false, false,
                "research code (trained thresholds on Elephants Dream)",
                "Simulation misses the selection<=15% + recall>=.85 target together; crop/OCR targeting accuracy .43; not adopted");
        add("stage8_fixed6_burst_pacing", "screen_change", Status.DEFERRED_DEVICE_UNVERIFIED, false, false,
                "research simulation only",
                "Fixed-6-frame + change-burst trajectory reduces estimated observations in simulation; existing AdaptiveTurbo stays until device trial");
        add("stage8_conformer_audio_mtl", "acoustic", Status.NOT_BUNDLED_LICENSE, false, false,
                "trained on ESC-50 (CC BY-NC 4.0) + FSD50K mix: non-commercial research only",
                "Non-commercial training data; distribution APK cannot ship; mixed macro-F1 .47; YAMNet stays");
        add("stage8_ast_clap_heads", "acoustic", Status.NOT_BUNDLED_LICENSE, false, false,
                "research heads over AST / CLAP embeddings (CLAP terms research-only); backbones not bundled",
                "Backbones not shipped; embeddings/heads research-only; not adopted");
        add("stage8_yolo11s_mot17_tracker", "tracking", Status.NOT_BUNDLED_LICENSE, false, false,
                "AGPL-3.0 (Ultralytics) + MOT17 research-only data",
                "License incompatible with distribution APK and MOT17 is research/non-commercial; not bundled");
        add("stage8_reid_mobilenet", "tracking", Status.NOT_BUNDLED_LICENSE, false, false,
                "MOT17 research-only fine-tuned ReID weights",
                "Research-only data license; dynamic INT8 ~11x slower on CPU; not bundled");
        add("stage8_whisper_small", "asr", Status.DEFERRED_DEVICE_UNVERIFIED, false, false,
                "MIT (Whisper small weights)",
                "License fine but ~244M params too heavy for always-on device battery/thermal budget; SenseVoice int8 remains");
        add("stage8_temporal_scene_graph", "tracking", Status.DEFERRED_DEVICE_UNVERIFIED, false, false,
                "research prototype (no bundled weights)",
                "Event-level continuity is covered by Phase 11 WorldModelSession; tracker-based scene graph waits for a licensed on-device tracker");
    }

    private PerceptionModelAcceptance() {}

    static Decision of(String id) { return DECISIONS.get(id); }
    static List<Decision> all() { return List.copyOf(DECISIONS.values()); }

    /** Fail-closed: only registry entries marked bundled and not restricted/banned/prototype may ship as assets. */
    static boolean bundleAllowed(String id) {
        Decision d = DECISIONS.get(id);
        if (d == null || !d.bundled()) return false;
        return d.status() == Status.EXISTING_VERIFIED_PATH || d.status() == Status.SHADOW_OPT_IN
                || d.status() == Status.SWITCHABLE_OPT_IN;
    }

    /**
     * Fail-closed: only already-verified paths explicitly marked default-on may be enabled without opt-in.
     * Some existing paths (Silero/YAMNet/SenseVoice) are downloaded on first use rather than bundled in the APK.
     */
    static boolean mayEnableByDefault(String id) {
        Decision d = DECISIONS.get(id);
        return d != null && d.enabledByDefault() && d.status() == Status.EXISTING_VERIFIED_PATH;
    }

    static List<String> defaultEnabledIds() {
        List<String> out = new ArrayList<>();
        for (Decision d : DECISIONS.values()) if (mayEnableByDefault(d.id())) out.add(d.id());
        return out;
    }

    static List<String> researchOrDeferredIds() {
        List<String> out = new ArrayList<>();
        for (Decision d : DECISIONS.values()) {
            switch (d.status()) {
                case RESEARCH_PROTOTYPE_NOT_BUNDLED, NOT_BUNDLED_LICENSE, NOT_ADOPTED_LOW_QUALITY,
                     BANNED_WEIGHT, DEFERRED_DEVICE_UNVERIFIED -> out.add(d.id());
                default -> { }
            }
        }
        return out;
    }

    static String summary() {
        StringBuilder b = new StringBuilder("Phase 11 perception model acceptance:");
        for (Decision d : DECISIONS.values()) {
            b.append("\n- ").append(d.id()).append(" [").append(d.category()).append("]: ").append(d.status())
                    .append(" bundled=").append(d.bundled()).append(" default=").append(d.enabledByDefault())
                    .append(" deviceMeasured=").append(d.deviceMeasured()).append(" (").append(d.license()).append(")");
        }
        return b.toString();
    }
}
