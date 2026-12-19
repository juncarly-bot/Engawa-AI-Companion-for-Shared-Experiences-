package dev.muse.plus;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 4: Stage 7 research adoption policy guards (licenses, broken weights, asset bundling, default off). */
public class Stage7AdoptionPolicyTest {
    @Test public void restrictedAndBrokenWeightsAreNeverBundledOrDefault() {
        assertFalse(Stage7ModelPolicy.bundleAllowed("frame_mlp80_static_int8"));
        assertFalse(Stage7ModelPolicy.mayEnableByDefault("frame_mlp80_static_int8"));
        assertEquals(Stage7ModelPolicy.Status.BANNED_WEIGHT, Stage7ModelPolicy.of("frame_mlp80_static_int8").status());
        assertFalse(Stage7ModelPolicy.bundleAllowed("conformer_lite_audio"));
        assertFalse(Stage7ModelPolicy.bundleAllowed("reid_mobilenetv3"));
        assertEquals(Stage7ModelPolicy.Status.NOT_BUNDLED_LICENSE, Stage7ModelPolicy.of("conformer_lite_audio").status());
        assertEquals(Stage7ModelPolicy.Status.NOT_BUNDLED_LICENSE, Stage7ModelPolicy.of("reid_mobilenetv3").status());
        assertFalse(Stage7ModelPolicy.mayEnableByDefault("game_hud_gru_transformer"));
        assertFalse(Stage7ModelPolicy.mayEnableByDefault("frame_mlp80_dynamic_int8"));
        assertFalse(Stage7ModelPolicy.mayEnableByDefault("frame_mlp80_fp32"));
        assertFalse("HGB7 shadow is opt-in", Stage7ModelPolicy.mayEnableByDefault("hgb7_screen_change"));
        assertTrue(Stage7ModelPolicy.bundleAllowed("hgb7_screen_change"));
        assertFalse("v4 remains selectable but legacy is default", Stage7ModelPolicy.mayEnableByDefault("judgement_v4"));
        assertTrue(Stage7ModelPolicy.mayEnableByDefault("sensevoice_asr"));
        assertTrue(Stage7ModelPolicy.summary().contains("BANNED_WEIGHT"));
    }

    @Test public void stage7AssetDirectoryContainsOnlyAllowedHgb7Files() {
        File dir = new File("src/main/assets/models/stage7");
        assertTrue("stage7 asset dir exists", dir.isDirectory());
        List<String> names = new ArrayList<>();
        File[] files = dir.listFiles();
        assertNotNull(files);
        for (File f : files) names.add(f.getName());
        assertTrue(names.toString(), names.contains("frame_hgb_stage7_features_80.json"));
        assertTrue(names.toString(), names.contains("README.md"));
        List<String> forbidden = List.of("audio_conformer", "conformer", "reid", "reid_", "game_gru", "game_transformer",
                "yolo", "frame_mlp80_int8", "frame_mlp80_static", "sint8", "int8_static", "int8_dynamic");
        File[] all = dir.listFiles();
        if (all != null) for (File f : all) {
            String lower = f.getName().toLowerCase(java.util.Locale.ROOT);
            for (String bad : forbidden) assertFalse("forbidden Stage 7 weight bundled: " + f.getName(), lower.contains(bad));
        }
    }
}
