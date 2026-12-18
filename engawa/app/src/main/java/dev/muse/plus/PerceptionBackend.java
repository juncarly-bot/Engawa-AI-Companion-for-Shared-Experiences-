package dev.muse.plus;

/**
 * Connection point for the GPU research's continuous understanding engine (Issue #18 / Phase 8 item 6).
 * NOT implemented on the device: {@link #availability()} always reports {@link Availability#NOT_IMPLEMENTED} so
 * nothing in the app claims that feature exists. The local PerceptionPacket path (PerceptionPacket.build +
 * PerceptionRules) is what runs.
 *
 * A future implementation is accepted only through {@link PerceptionBackends}: it must be AVAILABLE, carry complete
 * pinned metadata (model SHA-256 and provenance), be {@link Verification#DEVICE_VERIFIED}, and be explicitly
 * allowed by the user's research-module flag plus the device/offline/share/audio consent. Unverified research models
 * are never adopted automatically. Contract and lab handoff: engawa/RESEARCH_INTEGRATION.md.
 */
interface PerceptionBackend {
    enum Availability { NOT_IMPLEMENTED, AVAILABLE }

    /** Verification level of a plug-in module. Only DEVICE_VERIFIED may refine the product packet. */
    enum Verification { UNVERIFIED, LOCAL_ONLY, DEVICE_VERIFIED }

    /** Pinned identity of a module and its model; provenance names the research artifact and its licence. */
    record ModuleInfo(String id, String version, String modelSha256, Verification verification, boolean deviceOnly,
                      boolean requiresShareContext, boolean requiresAudioContext, String provenance) {
        boolean complete() {
            return id != null && !id.isBlank() && version != null && !version.isBlank()
                    && modelSha256 != null && !modelSha256.isBlank() && provenance != null && !provenance.isBlank()
                    && verification != null;
        }
    }

    Availability availability();

    /** Metadata of this backend. The default describes the built-in local packet path (never enabled as research). */
    default ModuleInfo info() {
        return new ModuleInfo("local-perception", "1", "local", Verification.LOCAL_ONLY, true, false, false,
                "built-in PerceptionPacket v1 + PerceptionRules");
    }

    /** Refine or replace the locally built packet. The default keeps the local packet unchanged. */
    default PerceptionPacket.Packet refine(PerceptionPacket.Packet local) { return local; }

    PerceptionBackend NOT_IMPLEMENTED = new PerceptionBackend() {
        @Override public Availability availability() { return Availability.NOT_IMPLEMENTED; }
    };
}
