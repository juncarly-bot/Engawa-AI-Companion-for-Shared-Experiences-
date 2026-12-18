package dev.muse.plus;

import java.util.List;
import java.util.function.UnaryOperator;
import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 8 item 6: fail-closed research-module gate (unverified models are never adopted automatically). */
public class PerceptionBackendsTest {
    private static PerceptionPacket.Packet local() {
        return PerceptionPacket.build(1000, "s1", "動画", "STAGE CLEAR! WINNER", null, 123L, 122L,
                VisualStats.Stats.EMPTY, List.of(), SileroVadGate.State.unavailable(), "", List.of(), "win", -45, false);
    }

    private static PerceptionPacket.Packet refined(PerceptionPacket.Packet p) {
        return PerceptionPacket.build(1000, "s1", "動画", "", null, 123L, 122L, VisualStats.Stats.EMPTY, List.of(),
                SileroVadGate.State.unavailable(), "", List.of(), "music", -45, false);
    }

    private static PerceptionBackend backend(PerceptionBackend.Verification verification, boolean deviceOnly,
                                              boolean share, boolean audio, UnaryOperator<PerceptionPacket.Packet> refine) {
        return new PerceptionBackend() {
            @Override public Availability availability() { return Availability.AVAILABLE; }
            @Override public ModuleInfo info() {
                return new ModuleInfo("lab-cu", "0.1", "abc123", verification, deviceOnly, share, audio, "Colab notebook #42");
            }
            @Override public PerceptionPacket.Packet refine(PerceptionPacket.Packet local) { return refine.apply(local); }
        };
    }

    private static PerceptionBackends.Consent on() {
        return new PerceptionBackends.Consent(true, false, true, true);
    }

    @Test public void defaultAndDisabledModulesKeepTheLocalPacket() {
        var local = local();
        var off = PerceptionBackends.apply(PerceptionBackend.NOT_IMPLEMENTED, local, on());
        assertFalse(off.accepted());
        assertEquals("not_implemented", off.reason());
        assertSame(local, off.packet());
        var verified = backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false, PerceptionBackendsTest::refined);
        var disabled = PerceptionBackends.apply(verified, local, new PerceptionBackends.Consent(false, false, true, true));
        assertFalse(disabled.accepted());
        assertEquals("research_modules_disabled", disabled.reason());
        assertSame(local, disabled.packet());
        assertFalse("null consent must be fail-closed", PerceptionBackends.apply(verified, local, null).accepted());
    }

    @Test public void unverifiedOrIncompleteModulesAreRejected() {
        var local = local();
        for (var level : new PerceptionBackend.Verification[]{PerceptionBackend.Verification.UNVERIFIED,
                PerceptionBackend.Verification.LOCAL_ONLY}) {
            var outcome = PerceptionBackends.apply(backend(level, true, false, false, PerceptionBackendsTest::refined), local, on());
            assertFalse(level + " must be rejected", outcome.accepted());
            assertEquals("unverified", outcome.reason());
            assertSame(local, outcome.packet());
        }
        var incomplete = new PerceptionBackend() {
            @Override public Availability availability() { return Availability.AVAILABLE; }
            @Override public ModuleInfo info() {
                return new ModuleInfo("lab-cu", "0.1", "", Verification.DEVICE_VERIFIED, true, false, false, "lab");
            }
            @Override public PerceptionPacket.Packet refine(PerceptionPacket.Packet p) { return refined(p); }
        };
        var missingSha = PerceptionBackends.apply(incomplete, local, on());
        assertFalse(missingSha.accepted());
        assertEquals("metadata_incomplete", missingSha.reason());
        var noProvenance = new PerceptionBackend() {
            @Override public Availability availability() { return Availability.AVAILABLE; }
            @Override public ModuleInfo info() {
                return new ModuleInfo("", "0.1", "abc123", Verification.DEVICE_VERIFIED, true, false, false, "");
            }
            @Override public PerceptionPacket.Packet refine(PerceptionPacket.Packet p) { return refined(p); }
        };
        assertEquals("metadata_incomplete", PerceptionBackends.apply(noProvenance, local, on()).reason());
    }
    @Test public void offlineAndConsentRequirementsAreEnforced() {
        var local = local();
        var cloudOnly = backend(PerceptionBackend.Verification.DEVICE_VERIFIED, false, false, false, PerceptionBackendsTest::refined);
        var offline = new PerceptionBackends.Consent(true, true, true, true);
        var outcome = PerceptionBackends.apply(cloudOnly, local, offline);
        assertFalse(outcome.accepted());
        assertEquals("offline_requires_device_only", outcome.reason());
        var needsShare = backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, true, false, PerceptionBackendsTest::refined);
        assertEquals("share_context_not_allowed",
                PerceptionBackends.apply(needsShare, local, new PerceptionBackends.Consent(true, false, false, true)).reason());
        var needsAudio = backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, true, PerceptionBackendsTest::refined);
        assertEquals("audio_context_not_allowed",
                PerceptionBackends.apply(needsAudio, local, new PerceptionBackends.Consent(true, false, true, false)).reason());
        var deviceOnly = backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false, PerceptionBackendsTest::refined);
        assertTrue("device-only module works offline", PerceptionBackends.apply(deviceOnly, local, offline).accepted());
    }

    @Test public void verifiedAllowedModuleIsAcceptedAndBadRefinementsFallBack() {
        var local = local();
        var good = PerceptionBackends.apply(backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false,
                PerceptionBackendsTest::refined), local, on());
        assertTrue(good.accepted());
        assertEquals("accepted", good.reason());
        assertNotSame(local, good.packet());
        assertEquals(good.packet().timestamp(), local.timestamp(), 0.0);

        assertEquals("incompatible_refinement",
                PerceptionBackends.apply(backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false,
                        p -> PerceptionPacket.build(2000, "s1", "動画", "", null, 123L, 122L, VisualStats.Stats.EMPTY,
                                List.of(), SileroVadGate.State.unavailable(), "", List.of(), "music", -45, false)),
                        local, on()).reason());
        assertEquals("incompatible_refinement",
                PerceptionBackends.apply(backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false,
                        p -> null), local, on()).reason());
        assertEquals("module_exception",
                PerceptionBackends.apply(backend(PerceptionBackend.Verification.DEVICE_VERIFIED, true, false, false,
                        p -> { throw new IllegalStateException("broken lab model"); }), local, on()).reason());
        assertFalse(PerceptionBackends.compatible(local, PerceptionPacket.build(1000, "other", "動画", "", null, 123L,
                122L, VisualStats.Stats.EMPTY, List.of(), SileroVadGate.State.unavailable(), "", List.of(), "music", -45, false)));
    }
}
