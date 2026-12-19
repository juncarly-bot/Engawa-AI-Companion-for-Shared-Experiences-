package dev.muse.plus;

import java.io.File;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 11: perception-model acceptance guard. Verifies that no Stage 8 research/unverified/restricted model is
 * bundled or enabled by default, existing verified paths stay unchanged, and forbidden weight files are not in the
 * APK assets. Also checks that no model falsely claims real-device measurement.
 */
public class Stage8AdoptionPolicyTest {
    @Test public void onlyExistingVerifiedPathsAreEnabledByDefault() {
        for (String id : PerceptionModelAcceptance.defaultEnabledIds()) {
            var d = PerceptionModelAcceptance.of(id);
            assertEquals("default model must be an existing verified path: " + id,
                    PerceptionModelAcceptance.Status.EXISTING_VERIFIED_PATH, d.status());
            // Existing runtime-download models (Silero/YAMNet/SenseVoice) are not APK assets; bundled models must pass the bundle gate.
            if (d.bundled()) assertTrue("bundled default must pass bundle gate: " + id, PerceptionModelAcceptance.bundleAllowed(id));
        }
        // The verified set is explicitly pinned: adding a new default requires updating this test and the report.
        assertEquals(List.of("mlkit_ocr", "screen_change_analyzer", "silero_vad_v5", "sensevoice_asr_int8",
                "yamnet_tflite", "uncertainty_policy_v3"), PerceptionModelAcceptance.defaultEnabledIds());
        assertFalse("unknown model id fails closed", PerceptionModelAcceptance.mayEnableByDefault("unknown_model"));
        assertFalse(PerceptionModelAcceptance.bundleAllowed("unknown_model"));
    }

    @Test public void stage8ModelsAreNotBundledOrDefault() {
        for (String id : PerceptionModelAcceptance.researchOrDeferredIds()) {
            var d = PerceptionModelAcceptance.of(id);
            assertFalse("research/deferred model must not be bundled: " + id, PerceptionModelAcceptance.bundleAllowed(id));
            assertFalse("research/deferred model must not be default: " + id, PerceptionModelAcceptance.mayEnableByDefault(id));
            assertTrue("id is explicitly listed as research/deferred: " + id, id.startsWith("stage8_"));
            assertFalse("no real-device performance claim before Motorola trial: " + id, d.deviceMeasured());
        }
        List<String> restricted = List.of("stage8_conformer_audio_mtl", "stage8_ast_clap_heads",
                "stage8_yolo11s_mot17_tracker", "stage8_reid_mobilenet");
        for (String id : restricted) {
            assertEquals("restricted license status: " + id, PerceptionModelAcceptance.Status.NOT_BUNDLED_LICENSE,
                    PerceptionModelAcceptance.of(id).status());
        }
        var cnn = PerceptionModelAcceptance.of("stage8_cnn_change_detector");
        assertNotNull(cnn);
        assertTrue(cnn.reason().contains("simulation-only"));
        assertTrue(PerceptionModelAcceptance.of("stage8_activegaze_policy").reason().contains("not adopted"));
    }

    @Test public void forbiddenPerceptionWeightsAreAbsentFromAssets() {
        List<String> forbiddenTokens = List.of("s8_", "stage8", "activegaze", "hgb8", "conformer", "reid", "yolo",
                "whisper", "frame_mlp80", "static_int8", "int8_static", "int8_dynamic", "ast_", "clap_");
        File models = new File("src/main/assets/models");
        assertTrue("models asset dir exists", models.isDirectory());
        walk(models, forbiddenTokens, true);
        // Stage 8 data/weights must not sneak into other asset folders either; the Stage 2 reranker JSON is the only
        // new Phase 11 model asset and is a tiny ~1.4 KB text logistic regression.
        File reranker = new File("src/main/assets/stage2_reranker_weights.json");
        assertTrue("Stage 2 frozen reranker asset exists", reranker.isFile());
        assertTrue("reranker asset stays tiny", reranker.length() < 4096);
        File assets = new File("src/main/assets");
        for (File f : assets.listFiles() == null ? new File[0] : assets.listFiles()) {
            if (f.isFile()) {
                String lower = f.getName().toLowerCase(Locale.ROOT);
                for (String bad : List.of("s8_", "conformer", "reid", "yolo", "whisper", "hgb8", "activegaze")) {
                    assertFalse("forbidden research weight in assets: " + f.getName(), lower.contains(bad));
                }
            }
        }
    }

    private static void walk(File dir, List<String> forbiddenTokens, boolean top) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory()) { walk(f, forbiddenTokens, false); continue; }
            String lower = f.getName().toLowerCase(Locale.ROOT);
            if (top && (lower.equals("frame_hgb_stage7_features_80.json") || lower.equals("readme.md"))) continue;
            for (String bad : forbiddenTokens) {
                assertFalse("forbidden perception weight bundled: " + f.getPath(), lower.contains(bad));
            }
        }
    }
}
