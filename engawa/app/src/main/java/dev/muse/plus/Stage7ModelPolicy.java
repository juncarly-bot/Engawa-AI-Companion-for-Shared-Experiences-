package dev.muse.plus;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Stage 7 model adoption / license / quality policy registry (Phase 4). Keeps research prototypes out of the default
 * path, forbids broken static-INT8 weights, never bundles restricted weights and documents why each item is where it
 * is. This is also used by tests to guard the APK assets against accidental bundling.
 */
final class Stage7ModelPolicy {
    enum Status { SHADOW_OPT_IN, SWITCHABLE_TEXT, RESEARCH_PROTOTYPE_NOT_BUNDLED, NOT_BUNDLED_LICENSE,
        NOT_ADOPTED_LOW_QUALITY, BANNED_WEIGHT, EXISTING_VERIFIED_PATH }

    record Policy(String id, String name, Status status, boolean bundled, boolean enabledByDefault, String license,
                  String reason) {}

    static final String PREF_HGB7_SHADOW = "hgb7Shadow";
    static final String PREF_JUDGEMENT_MODE = JudgementV4Gate.PREF;

    private static final Map<String, Policy> POLICIES = new LinkedHashMap<>();

    private static void add(String id, String name, Status status, boolean bundled, boolean enabledByDefault,
                            String license, String reason) {
        POLICIES.put(id, new Policy(id, name, status, bundled, enabledByDefault, license, reason));
    }

    static {
        add("hgb7_screen_change", "HGB7 screen change model (frame_hgb_stage7_features_80.json)",
                Status.SHADOW_OPT_IN, true, false, "self-trained on CC-BY Blender movies + synthetic events (research use)",
                "Shadow mode only via hgb7Shadow pref; ScreenChangeAnalyzer stays authoritative until unknown-data validation");
        add("judgement_v4", "JudgementV4 schema-aware abstention predictor (Java port)",
                Status.SWITCHABLE_TEXT, true, false, "research code, no weights",
                "Switchable via judgementV4Mode: legacy default, shadow comparison, v4 active; unknown-data precision not yet validated");
        add("sensevoice_asr", "Existing SenseVoice int8 ASR path (PlaybackWords / sherpa-onnx)",
                Status.EXISTING_VERIFIED_PATH, true, true, "existing Phase 9 shipped model (sherpa-onnx 1.12.14 AAR + pinned model)",
                "Kept as the only ASR path; confidence and utterance [start,end] timestamps already carried into timeline events");
        add("frame_mlp80_fp32", "Distilled frame MLP fp32 ONNX (30KB)",
                Status.RESEARCH_PROTOTYPE_NOT_BUNDLED, false, false, "self-trained research artifact",
                "F1 .8136 on distillation val; on-device speed/real-screen validation pending before any adoption");
        add("frame_mlp80_dynamic_int8", "Distilled frame MLP dynamic INT8",
                Status.RESEARCH_PROTOTYPE_NOT_BUNDLED, false, false, "self-trained research artifact",
                "Not adopted by default until on-device latency is measured; accuracy lower than fp32");
        add("frame_mlp80_static_int8", "Distilled frame MLP static INT8",
                Status.BANNED_WEIGHT, false, false, "n/a", "Static INT8 F1 = 0.0 in Stage 7: forbidden on-device");
        add("conformer_lite_audio", "Conformer-lite acoustic model (fp32 / int8)",
                Status.NOT_BUNDLED_LICENSE, false, false, "ESC-50 CC BY-NC 4.0 (non-commercial research only)",
                "Restricted weights must not be shipped in distribution APK; mixed macro-F1 .47 remains research prototype");
        add("reid_mobilenetv3", "ReID MobileNetV3-small",
                Status.NOT_BUNDLED_LICENSE, false, false, "MOT17 research-only (non-commercial)",
                "Restricted weights must not be shipped in distribution APK; dynamic INT8 ~11x slower on CPU");
        add("game_hud_gru_transformer", "Game HUD GRU / Transformer temporal models",
                Status.NOT_ADOPTED_LOW_QUALITY, false, false, "derived from GPL/CC BY-SA game videos (research prototype)",
                "Unseen-title AUROC .40-.63 and OCR-proxy labels: not production quality; HUD OCR + rules remains");
        add("game_hud_yolo_ft", "YOLO11s fine-tuned tracker/HUD detector weights",
                Status.NOT_BUNDLED_LICENSE, false, false, "research prototype (ultralytics/AGPL-style and dataset restrictions)",
                "Not bundled; not required by Phase 10 runtime paths");
    }

    private Stage7ModelPolicy() {}

    static Policy of(String id) { return POLICIES.get(id); }
    static List<Policy> all() { return List.copyOf(POLICIES.values()); }
    static boolean bundleAllowed(String id) {
        Policy p = POLICIES.get(id);
        return p != null && p.bundled() && p.status() != Status.BANNED_WEIGHT && p.status() != Status.NOT_BUNDLED_LICENSE;
    }
    static boolean mayEnableByDefault(String id) {
        Policy p = POLICIES.get(id);
        return p != null && p.enabledByDefault() && p.status() != Status.BANNED_WEIGHT
                && p.status() != Status.NOT_BUNDLED_LICENSE && p.status() != Status.NOT_ADOPTED_LOW_QUALITY;
    }

    static String summary() {
        StringBuilder b = new StringBuilder("Stage 7 model policy:");
        for (Policy p : POLICIES.values()) {
            b.append("\n- ").append(p.id()).append(": ").append(p.status()).append(" bundled=").append(p.bundled())
                    .append(" default=").append(p.enabledByDefault()).append(" (").append(p.license()).append(")");
        }
        return b.toString();
    }
}
