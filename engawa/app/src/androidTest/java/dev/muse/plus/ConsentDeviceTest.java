package dev.muse.plus;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 item 9 on Android 15: excluded apps and cloud-consent rules through the real Store-backed predicates,
 * plus the purity of the shipped research config used by the device parity test.
 */
@RunWith(AndroidJUnit4.class)
public class ConsentDeviceTest {
    @Test public void researchConfigStaysPureAndConsentsAreFailClosed() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        AutonomyConfig shipped = AutonomyHost.config(context);
        assertFalse("device parity uses the research config; Android hygiene is applied only in the running host",
                shipped.perception_hygiene);
        var store = Store.get(context);
        var prefs = store.prefs;
        String[] keys = {"mode", "provider", "offline", "shareContext", "allow", "deny", "ordinaryApps", "keyEndpoint", "encryptedKey"};
        var before = prefs.getAll();
        try {
            prefs.edit().putString("allow", "com.allowed.app").putString("deny", "com.excluded.app").putBoolean("ordinaryApps", false).commit();
            assertTrue(store.permitted("com.allowed.app"));
            assertFalse("denied app stays excluded", store.permitted("com.excluded.app"));
            assertFalse("unlisted app is not observed without ordinaryApps", store.permitted("com.other.app"));
            prefs.edit().putBoolean("ordinaryApps", true).commit();
            assertTrue("ordinary apps mode allows unlisted apps", store.permitted("com.other.app"));
            assertFalse("explicit deny still wins", store.permitted("com.excluded.app"));

            prefs.edit().putString("mode", "mock").putString("provider", "deepseek").putBoolean("shareContext", true)
                    .putBoolean("offline", false).putString("keyEndpoint", "deepseek\nhttps://api.deepseek.com")
                    .putString("encryptedKey", "present").commit();
            assertFalse("mock mode never reaches the cloud", AutonomyHost.cloudAllowed(store));
            prefs.edit().putString("mode", Ai.DEVICE).commit();
            assertFalse("device-only mode never reaches the cloud", AutonomyHost.cloudAllowed(store));
            prefs.edit().putString("mode", "cloud").putBoolean("offline", true).commit();
            assertFalse("offline blocks cloud", AutonomyHost.cloudAllowed(store));
            prefs.edit().putBoolean("offline", false).putBoolean("shareContext", false).commit();
            assertFalse("context sharing off blocks cloud", AutonomyHost.cloudAllowed(store));
            prefs.edit().putBoolean("shareContext", true).putString("keyEndpoint", "deepseek\nhttps://example.invalid").commit();
            assertFalse("unexpected endpoint blocks DeepSeek Flash", AutonomyHost.cloudAllowed(store));
            prefs.edit().putString("keyEndpoint", "deepseek\nhttps://api.deepseek.com").putString("encryptedKey", "").commit();
            assertFalse("missing stored key blocks DeepSeek Flash", AutonomyHost.cloudAllowed(store));
            prefs.edit().putString("encryptedKey", "present").commit();
            assertTrue("all DeepSeek Flash consents present -> allowed", AutonomyHost.cloudAllowed(store));
            Phase7Metrics.write("consent", "allowDeny=ok ordinaryApps=ok cloudConsentFailClosed=true cloudAllowedWhenConsented=true researchConfigPure=true");
        } finally {
            var restore = prefs.edit();
            for (String key : keys) {
                Object value = before.get(key);
                if (value instanceof Boolean b) restore.putBoolean(key, b);
                else if (value instanceof String s) restore.putString(key, s);
                else restore.remove(key);
            }
            restore.commit();
        }
    }
}
