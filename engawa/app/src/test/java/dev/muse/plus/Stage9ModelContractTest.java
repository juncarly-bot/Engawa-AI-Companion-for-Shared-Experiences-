package dev.muse.plus;

import java.io.File;
import java.util.List;
import java.util.Locale;
import org.junit.Test;
import static org.junit.Assert.*;

/**
 * Phase 12 Stage 9 model contract guard: feature flag default off, fail-closed gate, no Stage 9 artifacts bundled,
 * existing fallback paths preserved and no unverified device claims.
 */
public class Stage9ModelContractTest {
    @Test public void featureFlagIsOptInAndNoStage9ModelIsBundledOrDefault() {
        assertEquals("stage9Models", Stage9ModelContract.PREF_ENABLE);
        assertEquals(1, Stage9ModelContract.CONTRACT_VERSION);
        assertFalse("flag helper fails closed without a store", Stage9ModelContract.enabled(null));

        // Every registered slot is a non-bundled placeholder with no device measurement claim.
        List<Stage9ModelContract.ModelSpec> candidates = Stage9ModelContract.candidates();
        assertTrue("candidates registered: " + candidates.size(), candidates.size() >= 6);
        for (var spec : candidates) {
            assertTrue("stage9 id prefix: " + spec.id(), spec.id().startsWith("stage9_"));
            assertFalse("not bundled: " + spec.id(), spec.bundled());
            assertFalse("license not cleared: " + spec.id(), spec.licenseAllowsDistribution());
            assertFalse("not device verified: " + spec.id(), spec.deviceVerified());
            assertFalse("no device measurement claim: " + spec.id(), spec.deviceMeasured());
            assertEquals(Stage9ModelContract.Status.CANDIDATE_NOT_BUNDLED, spec.status());
            assertTrue("blank sha256: " + spec.id(), spec.sha256().isEmpty());
            assertFalse("reason documented: " + spec.id(), spec.reason().isBlank());
        }

        // Existing fallbacks preserved for every capability, even with the flag turned on.
        for (var cap : Stage9ModelContract.Capability.values()) {
            String fallback = Stage9ModelContract.fallbacks().get(cap);
            assertNotNull("fallback exists for " + cap, fallback);
            var off = Stage9ModelContract.decide(false, cap);
            assertEquals("flag off uses existing fallback: " + cap, fallback, off.selectedId());
            assertFalse(off.candidateUsed());
            assertEquals("FLAG_OFF", off.reason());
            var on = Stage9ModelContract.decide(true, cap);
            assertEquals("no eligible candidate so flag on still falls back: " + cap, fallback, on.selectedId());
            assertFalse("no candidate used: " + cap, on.candidateUsed());
            assertTrue(on.isFallback());
            assertTrue("stage9 flag recorded", on.stage9Enabled());
        }
        assertEquals("existing_ai_mode", Stage9ModelContract.fallbacks().get(Stage9ModelContract.Capability.CHAT));
        assertEquals("sensevoice_asr_int8", Stage9ModelContract.fallbacks().get(Stage9ModelContract.Capability.ASR));

        // Unknown capability fails closed.
        var unknown = Stage9ModelContract.decide(true, null);
        assertFalse(unknown.candidateUsed());
        assertEquals("UNKNOWN_CAPABILITY", unknown.reason());
        String summary = Stage9ModelContract.summary();
        assertTrue(summary.contains("stage9Models"));
        assertTrue(summary.contains("default=false"));
    }

    @Test public void gateAcceptsOnlyFullyVerifiedHashPinnedStage9Candidate() {
        String sha = "a".repeat(64);
        // Synthetic candidate registered as the chat slot, used only to exercise the gate conditions.
        var valid = new Stage9ModelContract.ModelSpec("stage9_companion_chat", Stage9ModelContract.Capability.CHAT,
                Stage9ModelContract.Status.CANDIDATE_UNVERIFIED, "1.0.0", sha, true, true, true, false,
                "Apache-2.0", "synthetic contract check");
        var accepted = Stage9ModelContract.gate(true, valid, "existing_ai_mode", sha);
        assertTrue("fully valid candidate accepted only with flag on", accepted.candidateUsed());
        assertEquals("stage9_companion_chat", accepted.selectedId());
        assertEquals("STAGE9_ACCEPTED", accepted.reason());

        // Flag off always falls back, even for a fully valid candidate.
        assertEquals("FLAG_OFF", Stage9ModelContract.gate(false, valid, "existing_ai_mode", sha).reason());
        // Mismatched or missing digest fails closed.
        assertEquals("SHA256_MISMATCH", Stage9ModelContract.gate(true, valid, "existing_ai_mode", "b".repeat(64)).reason());
        assertEquals("SHA256_MISMATCH", Stage9ModelContract.gate(true, valid, "existing_ai_mode", "").reason());
        // Each safety condition independently forced to violate.
        assertEquals("NOT_BUNDLED", Stage9ModelContract.gate(true, copy(valid, valid.id(), false, true, true, "1.0.0", sha),
                "existing_ai_mode", sha).reason());
        assertEquals("LICENSE_RESTRICTED", Stage9ModelContract.gate(true, copy(valid, valid.id(), true, false, true, "1.0.0", sha),
                "existing_ai_mode", sha).reason());
        assertEquals("DEVICE_UNVERIFIED", Stage9ModelContract.gate(true, copy(valid, valid.id(), true, true, false, "1.0.0", sha),
                "existing_ai_mode", sha).reason());
        assertEquals("MISSING_VERSION", Stage9ModelContract.gate(true, copy(valid, valid.id(), true, true, true, "", sha),
                "existing_ai_mode", sha).reason());
        assertEquals("MISSING_SHA256", Stage9ModelContract.gate(true, copy(valid, valid.id(), true, true, true, "1.0.0", "xyz"),
                "existing_ai_mode", sha).reason());
        assertEquals("NOT_STAGE9_ID", Stage9ModelContract.gate(true, copy(valid, "stage8_other", true, true, true, "1.0.0", sha),
                "existing_ai_mode", sha).reason());
        assertEquals("UNREGISTERED_CANDIDATE", Stage9ModelContract.gate(true,
                copy(valid, "stage9_unknown_slot", true, true, true, "1.0.0", sha), "existing_ai_mode", sha).reason());
        assertEquals("UNKNOWN_CANDIDATE", Stage9ModelContract.gate(true, null, "existing_ai_mode", sha).reason());
        // Any rejected combination selects the existing fallback, never the candidate.
        var rejected = Stage9ModelContract.gate(true, copy(valid, valid.id(), false, true, true, "1.0.0", sha),
                "existing_ai_mode", sha);
        assertFalse(rejected.candidateUsed());
        assertEquals("existing_ai_mode", rejected.selectedId());
    }

    private static Stage9ModelContract.ModelSpec copy(Stage9ModelContract.ModelSpec base, String id, boolean bundled,
                                                      boolean license, boolean verified, String version, String sha) {
        return new Stage9ModelContract.ModelSpec(id, base.capability(), base.status(), version, sha, bundled, license,
                verified, false, base.license(), base.reason());
    }

    @Test public void stage9ArtifactsAreAbsentFromAssets() {
        File assets = new File("src/main/assets");
        assertTrue("assets dir exists", assets.isDirectory());
        walk(assets);
        File models = new File(assets, "models");
        String[] names = models.list();
        assertNotNull(names);
        for (String name : names) {
            assertFalse("no stage9 model directory bundled: " + name, name.toLowerCase(Locale.ROOT).contains("stage9"));
        }
    }

    private static void walk(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File f : files) {
            String lower = f.getName().toLowerCase(Locale.ROOT);
            assertFalse("Stage 9 artifact must not be bundled: " + f.getPath(), lower.contains("stage9"));
            if (f.isDirectory()) walk(f);
        }
    }
}
