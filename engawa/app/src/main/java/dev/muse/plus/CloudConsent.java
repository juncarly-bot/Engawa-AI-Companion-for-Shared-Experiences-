package dev.muse.plus;

/**
 * Cloud-consent decision of the v3 host, extracted as pure Java (Phase 7 item 9) so it can be checked without a
 * device. The cloud is reached only when a generative mode is chosen (not mock, not device-only), the device is not
 * offline, the user allowed context sharing, and for DeepSeek Flash the pinned endpoint and stored key are present.
 * The same predicate is evaluated at call time by AutonomyHost.call (main thread, through Stage.mayCall()), so a
 * consent change while workers/queues are busy immediately blocks the next request.
 */
final class CloudConsent {
    record Policy(boolean generative, String mode, boolean deviceMode, boolean offline, boolean shareContext,
                  boolean flash, String keyEndpoint, boolean keyPresent) {}

    static boolean allowed(Policy p) {
        if (p == null) return false;
        if (!p.generative() || "mock".equals(p.mode()) || p.deviceMode() || p.offline() || !p.shareContext()) return false;
        if (p.flash()) return "deepseek\nhttps://api.deepseek.com".equals(p.keyEndpoint()) && p.keyPresent();
        return true;
    }

    private CloudConsent() {}
}
