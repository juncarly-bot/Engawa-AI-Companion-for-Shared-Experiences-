package dev.muse.plus;

import android.content.SharedPreferences;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.Test;
import static org.junit.Assert.*;

/** Verifies settings consolidation, reaction presets, and strict privacy preservation on migration. */
public class SettingsMigrationTest {

    private static final class FakePrefs implements SharedPreferences {
        final Map<String, Object> data = new HashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String key, String def) {
            return data.get(key) instanceof String s ? s : def;
        }
        @Override public Set<String> getStringSet(String key, Set<String> def) { return def; }
        @Override public int getInt(String key, int def) {
            return data.get(key) instanceof Integer i ? i : def;
        }
        @Override public long getLong(String key, long def) {
            return data.get(key) instanceof Long l ? l : def;
        }
        @Override public float getFloat(String key, float def) {
            return data.get(key) instanceof Float f ? f : def;
        }
        @Override public boolean getBoolean(String key, boolean def) {
            return data.get(key) instanceof Boolean b ? b : def;
        }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> staged = new HashMap<>();
                private final Set<String> removed = new HashSet<>();
                private boolean cleared;
                @Override public Editor putString(String k, String v) { staged.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { staged.put(k, v); return this; }
                @Override public Editor putInt(String k, int v) { staged.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { staged.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { staged.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { staged.put(k, v); return this; }
                @Override public Editor remove(String k) { removed.add(k); return this; }
                @Override public Editor clear() { cleared = true; return this; }
                @Override public boolean commit() { apply(); return true; }
                @Override public void apply() {
                    if (cleared) data.clear();
                    for (String r : removed) data.remove(r);
                    data.putAll(staged);
                }
            };
        }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener l) {}
    }

    @Test public void migrationNeverEnablesDisabledPrivacyFlags() {
        FakePrefs prefs = new FakePrefs();
        String[] sensitive = {
                "observe", "shareContext", "audioContext", "observeVision",
                "speechCloud", "tools", "saveProactive", "yamnet", "playbackWords", "speakProactive"
        };
        for (String key : sensitive) prefs.data.put(key, false);
        prefs.data.put("offline", true);
        prefs.data.put("talkStyle", "calm");
        prefs.data.put("voiceInterval", 5);
        prefs.data.put("lifeSupport", 2);
        prefs.data.put("bedHour", 25);

        SettingsMigration.migrate(prefs);

        for (String key : sensitive) {
            assertFalse("Privacy flag must never be enabled during migration: " + key, prefs.getBoolean(key, false));
        }
        assertTrue("Offline mode must stay preserved", prefs.getBoolean("offline", false));
        assertEquals(300, prefs.getInt("voiceGapSeconds", -1));
        assertEquals(SettingsMigration.PRESET_QUIET, prefs.getString(SettingsMigration.KEY_PRESET, ""));
        assertEquals(2, prefs.getInt("lifeSupport", 0));
        assertEquals(25, prefs.getInt("bedHour", 24));
        assertEquals(SettingsMigration.CURRENT_VERSION, prefs.getInt(SettingsMigration.KEY_VERSION, 0));
    }

    @Test public void migrationPreservesCustomIndependentVoiceBubbleBodyValues() {
        FakePrefs prefs = new FakePrefs();
        prefs.data.put("talkStyle", "lively");
        prefs.data.put("frequency", 55);
        prefs.data.put("bubbleGapSeconds", 125);
        prefs.data.put("voiceGapSeconds", 310);
        prefs.data.put("gestureRate", 88);

        SettingsMigration.migrate(prefs);

        assertEquals(SettingsMigration.PRESET_CUSTOM, prefs.getString(SettingsMigration.KEY_PRESET, ""));
        assertEquals(125, prefs.getInt("bubbleGapSeconds", -1));
        assertEquals(310, prefs.getInt("voiceGapSeconds", -1));
        assertEquals(88, prefs.getInt("gestureRate", -1));
    }

    @Test public void freshInstallIsExpressiveWithoutGrantingConsent() {
        FakePrefs prefs = new FakePrefs();
        SettingsMigration.migrate(prefs);
        assertEquals("lively", prefs.getString(SettingsMigration.KEY_PRESET, ""));
        assertEquals(76, prefs.getInt("frequency", 0));
        for (String key : new String[]{"joinedV1","ordinaryApps","observe","tools","speakProactive","shareContext"})
            assertFalse(prefs.contains(key));
    }

    @Test public void presetsApplyCleanlyWithoutSilentlyEnablingVoiceOrSharing() {
        FakePrefs prefs = new FakePrefs();
        prefs.data.put("speakProactive", false);
        prefs.data.put("observe", false);
        prefs.data.put("shareContext", false);

        SettingsMigration.applyPreset(prefs, SettingsMigration.PRESET_LIVELY);
        assertEquals("lively", prefs.getString("talkStyle", ""));
        assertEquals(40, prefs.getInt("bubbleGapSeconds", 0));
        assertEquals(120, prefs.getInt("voiceGapSeconds", 0));
        assertEquals(92, prefs.getInt("gestureRate", 0));
        assertFalse("Lively preset must not force voice on", prefs.getBoolean("speakProactive", false));
        assertFalse(prefs.getBoolean("observe", false));
        assertFalse(prefs.getBoolean("shareContext", false));

        prefs.data.put("speakProactive", true);
        SettingsMigration.applyPreset(prefs, SettingsMigration.PRESET_QUIET);
        assertEquals("calm", prefs.getString("talkStyle", ""));
        assertFalse("Quiet preset turns proactive voice off", prefs.getBoolean("speakProactive", true));

        // Switching to custom keeps existing independent values intact
        SettingsMigration.applyPreset(prefs, SettingsMigration.PRESET_CUSTOM);
        assertEquals(180, prefs.getInt("bubbleGapSeconds", 0));
        assertEquals(480, prefs.getInt("voiceGapSeconds", 0));
    }

    @Test public void retiredOnDeviceModelMovesToDeviceOnlyWithoutEnablingCloud() {
        FakePrefs prefs = new FakePrefs();
        prefs.data.put(SettingsMigration.KEY_VERSION, 2);
        prefs.data.put("mode", "embedded");
        prefs.data.put("embeddedModel", "4B");
        prefs.data.put("embeddedVision", true);
        prefs.data.put("provider", "deepseek");
        prefs.data.put("shareContext", false);
        prefs.data.put("deepseekImages", false);
        prefs.data.put("observeVision", true);
        prefs.data.put("diary", true);
        prefs.data.put("mood_joy", .7f);
        prefs.data.put("frequency", 60);

        SettingsMigration.migrate(prefs);
        SettingsMigration.migrate(prefs);

        assertEquals("device", prefs.getString("mode", ""));
        assertTrue(prefs.getBoolean(SettingsMigration.KEY_RETIRED_MODEL, false));
        assertFalse(prefs.getBoolean("shareContext", true));
        assertFalse(prefs.getBoolean("deepseekImages", true));
        // Everything else is kept as it was, including the now unused model keys and the image consent.
        assertEquals("4B", prefs.getString("embeddedModel", ""));
        assertTrue(prefs.getBoolean("observeVision", false));
        assertTrue(prefs.getBoolean("diary", false));
        assertEquals(.7f, prefs.getFloat("mood_joy", 0), 0);
        assertEquals(60, prefs.getInt("frequency", 0));
        assertEquals(SettingsMigration.CURRENT_VERSION, prefs.getInt(SettingsMigration.KEY_VERSION, 0));
    }

    @Test public void otherModesAreNotFlaggedForModelCleanup() {
        for (String mode : new String[]{"mock", "cloud", "local", "auto"}) {
            FakePrefs prefs = new FakePrefs();
            prefs.data.put("mode", mode);
            SettingsMigration.migrate(prefs);
            assertEquals(mode, prefs.getString("mode", ""));
            assertFalse(prefs.contains(SettingsMigration.KEY_RETIRED_MODEL));
        }
    }

    @Test public void bedtimeLabelFormatsLateNightClearly() {
        assertEquals("夜 23:00", SettingsMigration.formatBedHour(23));
        assertEquals("深夜 0:00", SettingsMigration.formatBedHour(24));
        assertEquals("深夜 2:00", SettingsMigration.formatBedHour(26));
    }

    @Test public void overwriteUpgradeIsIdempotentAndPreservesAllowListAndMode() {
        FakePrefs prefs = new FakePrefs();
        prefs.data.put("mode", "cloud");
        prefs.data.put("provider", "gemini");
        prefs.data.put("allow", "com.google.android.youtube,com.example.reader");
        prefs.data.put("observe", true);
        prefs.data.put("shareContext", false);
        prefs.data.put("history", true);
        prefs.data.put("narrativeMemory", true);
        prefs.data.put("diary", true);

        SettingsMigration.migrate(prefs);
        SettingsMigration.migrate(prefs); // idempotent on repeated launches

        assertEquals("cloud", prefs.getString("mode", ""));
        assertEquals("gemini", prefs.getString("provider", ""));
        assertEquals("com.google.android.youtube,com.example.reader", prefs.getString("allow", ""));
        assertTrue(prefs.getBoolean("observe", false));
        assertFalse("Disabled shareContext must stay disabled", prefs.getBoolean("shareContext", true));
        assertTrue(prefs.getBoolean("history", false));
        assertTrue(prefs.getBoolean("narrativeMemory", false));
        assertTrue(prefs.getBoolean("diary", false));
    }
}
