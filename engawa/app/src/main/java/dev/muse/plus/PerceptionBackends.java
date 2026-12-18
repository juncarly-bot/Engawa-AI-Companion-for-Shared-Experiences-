package dev.muse.plus;

import java.util.Objects;

/**
 * Phase 8 item 6: fail-closed gate between the product's local perception packet and any future research module
 * (for example the Continuous Understanding Lab GPU models from OpenCode/Colab). Nothing here downloads or runs a
 * model; it only decides whether a supplied {@link PerceptionBackend} may refine a packet.
 *
 * Rules, in order: NOT_IMPLEMENTED/local only -> use local; metadata incomplete -> reject; anything below
 * DEVICE_VERIFIED (UNVERIFIED or LOCAL_ONLY) -> reject; research modules not explicitly allowed (default false) ->
 * reject; offline with a module that is not device-only -> reject; missing share/audio consent -> reject; a refine
 * result that changes the frame identity/time, has an unknown event type, invalid confidence, or throws -> reject and
 * keep the local packet. Pure Java, no Android dependency.
 */
final class PerceptionBackends {
    record Consent(boolean allowResearchModules, boolean offline, boolean shareContext, boolean audioContext) {}

    record Outcome(PerceptionPacket.Packet packet, boolean accepted, String reason) {}

    private PerceptionBackends() {}

    static Outcome apply(PerceptionBackend backend, PerceptionPacket.Packet local, Consent consent) {
        if (local == null) return new Outcome(null, false, "no_local_packet");
        if (backend == null || backend.availability() != PerceptionBackend.Availability.AVAILABLE) {
            return new Outcome(local, false, "not_implemented");
        }
        var info = backend.info();
        if (info == null || !info.complete()) return new Outcome(local, false, "metadata_incomplete");
        if (info.verification() != PerceptionBackend.Verification.DEVICE_VERIFIED) {
            return new Outcome(local, false, "unverified");
        }
        if (consent == null || !consent.allowResearchModules()) return new Outcome(local, false, "research_modules_disabled");
        if (consent.offline() && !info.deviceOnly()) return new Outcome(local, false, "offline_requires_device_only");
        if (info.requiresShareContext() && !consent.shareContext()) return new Outcome(local, false, "share_context_not_allowed");
        if (info.requiresAudioContext() && !consent.audioContext()) return new Outcome(local, false, "audio_context_not_allowed");
        PerceptionPacket.Packet refined;
        try {
            refined = backend.refine(local);
        } catch (RuntimeException failed) {
            return new Outcome(local, false, "module_exception");
        }
        if (!compatible(local, refined)) return new Outcome(local, false, "incompatible_refinement");
        return new Outcome(refined, true, "accepted");
    }

    /** A research refinement must stay the same frame (timestamp/session) and keep a valid packet vocabulary. */
    static boolean compatible(PerceptionPacket.Packet local, PerceptionPacket.Packet refined) {
        if (refined == null) return false;
        if (Double.compare(local.timestamp(), refined.timestamp()) != 0) return false;
        if (!Objects.equals(local.sessionId(), refined.sessionId())) return false;
        if (refined.eventType() == null || !PerceptionPacket.EVENT_TYPES.contains(refined.eventType())) return false;
        if (refined.observedFacts() == null || refined.emotionEstimate() == null) return false;
        double confidence = refined.confidence();
        if (!Double.isFinite(confidence) || confidence < 0 || confidence > 1) return false;
        return true;
    }
}
