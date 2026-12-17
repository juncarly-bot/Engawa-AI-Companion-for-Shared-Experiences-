package dev.muse.plus;

/**
 * Connection point for the next GPU research's continuous understanding engine (Issue #18). NOT implemented on the
 * device: {@link #availability()} always reports {@link Availability#NOT_IMPLEMENTED} so nothing in the app claims
 * that feature exists. The local PerceptionPacket path (PerceptionPacket.build + PerceptionRules) is what runs.
 *
 * A future implementation can pass a backend to the overlay and refine a locally built packet without changing
 * AutonomyHost, NarrativeLink or the Astra feed.
 */
interface PerceptionBackend {
    enum Availability { NOT_IMPLEMENTED }

    Availability availability();

    /** Refine or replace the locally built packet. The default keeps the local packet unchanged. */
    default PerceptionPacket.Packet refine(PerceptionPacket.Packet local) { return local; }

    PerceptionBackend NOT_IMPLEMENTED = new PerceptionBackend() {
        @Override public Availability availability() { return Availability.NOT_IMPLEMENTED; }
    };
}
