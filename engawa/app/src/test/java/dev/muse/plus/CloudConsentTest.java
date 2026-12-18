package dev.muse.plus;

import org.junit.Test;
import static org.junit.Assert.*;

/** Phase 7 item 9: cloud transmission consent stays fail-closed and is evaluated at call time. */
public class CloudConsentTest {
    private static CloudConsent.Policy policy(boolean generative, String mode, boolean device, boolean offline,
                                              boolean share, boolean flash, String endpoint, boolean key) {
        return new CloudConsent.Policy(generative, mode, device, offline, share, flash, endpoint, key);
    }

    private static CloudConsent.Policy openFlash() {
        return policy(true, "deepseek", false, false, true, true, "deepseek\nhttps://api.deepseek.com", true);
    }

    @Test public void flashNeedsConsentOfflineFalseAndPinnedEndpointWithKey() {
        assertTrue(CloudConsent.allowed(openFlash()));
        assertFalse("not a generative mode", CloudConsent.allowed(policy(false, "deepseek", false, false, true, true, "deepseek\nhttps://api.deepseek.com", true)));
        assertFalse("mock mode", CloudConsent.allowed(policy(true, "mock", false, false, true, true, "deepseek\nhttps://api.deepseek.com", true)));
        assertFalse("device-only mode", CloudConsent.allowed(policy(true, "local", true, false, true, true, "deepseek\nhttps://api.deepseek.com", true)));
        assertFalse("offline", CloudConsent.allowed(policy(true, "deepseek", false, true, true, true, "deepseek\nhttps://api.deepseek.com", true)));
        assertFalse("context sharing off", CloudConsent.allowed(policy(true, "deepseek", false, false, false, true, "deepseek\nhttps://api.deepseek.com", true)));
        assertFalse("missing key", CloudConsent.allowed(policy(true, "deepseek", false, false, true, true, "deepseek\nhttps://api.deepseek.com", false)));
        assertFalse("unexpected endpoint", CloudConsent.allowed(policy(true, "deepseek", false, false, true, true, "other\nhttps://example.invalid", true)));
        assertFalse(CloudConsent.allowed(null));
    }

    @Test public void nonFlashGenerativeNeedsTheSameBaseConsents() {
        assertTrue(CloudConsent.allowed(policy(true, "openai", false, false, true, false, "", false)));
        assertFalse(CloudConsent.allowed(policy(true, "openai", false, false, false, false, "", false)));
        assertFalse(CloudConsent.allowed(policy(true, "openai", false, true, true, false, "", false)));
        assertFalse(CloudConsent.allowed(policy(true, "openai", true, false, true, false, "", false)));
    }
}
