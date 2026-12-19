package dev.muse.plus;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.policy.SpontaneousSpeechGate;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 14 Android 15 emulator/instrumentation checks for SHADOW mode, the privacy-minimized numeric log
 * (engawa-shadow-v1), developer mode switching and Store.clearAll wiring. Uses app-private temp dirs and
 * isolated Store databases; no network, no paid API. Restores SharedPreferences after each test.
 */
@RunWith(AndroidJUnit4.class)
public class Phase14DeviceTest {
    private static final float[] TENSE = {
            0.88f, 0.6f, 0.85f, 1f, 0.65f, 0.85f, 0.92f, 0.8f, 0.45f, 0f, 0f, 0f,
            0f, 0.92f, 1f, 0f, 0f, 0.9f, 0.1f, 1f, 0f, 0.9f};
    private static final Set<String> REQUIRED = Set.of(
            "schema_version", "gate_mode", "session_id", "seq", "t_bucket_5s", "activity_coarse",
            "legacy_decision", "distilled_decision", "legacy_call_api", "distilled_call_api", "avoided_api",
            "distilled_hint", "guard_triggered", "reason_category", "confidence_bin", "feature_presence_bits",
            "diagnostic_capture_level");

    private Context context;
    private SharedPreferences prefs;
    private Map<String, ?> prefsBackup;
    private final List<String> dbs = new ArrayList<>();
    private final List<File> tempDirs = new ArrayList<>();
    private byte[] existingShadowFile;
    private boolean hadShadowFile;

    @Before public void setUp() {
        context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        prefs = context.getSharedPreferences("muse", Context.MODE_PRIVATE);
        prefsBackup = new java.util.HashMap<>(prefs.getAll());
        SpontaneousSpeechIntegration.resetSession();
        File appShadow = new File(ShadowEvaluationLog.dirFor(context), ShadowEvaluationLog.FILE_NAME);
        hadShadowFile = appShadow.isFile();
        try {
            existingShadowFile = hadShadowFile ? Files.readAllBytes(appShadow.toPath()) : null;
        } catch (Exception ignored) { existingShadowFile = null; }
    }

    @After public void tearDown() {
        SpontaneousSpeechGate.resetShadowCounters();
        // Restore SharedPreferences snapshot.
        SharedPreferences.Editor ed = prefs.edit().clear();
        for (var e : prefsBackup.entrySet()) {
            String k = e.getKey();
            Object v = e.getValue();
            if (v instanceof Boolean b) ed.putBoolean(k, b);
            else if (v instanceof String s) ed.putString(k, s);
            else if (v instanceof Integer i) ed.putInt(k, i);
            else if (v instanceof Long l) ed.putLong(k, l);
            else if (v instanceof Float f) ed.putFloat(k, f);
            else if (v instanceof Set<?> set) {
                Set<String> copy = new HashSet<>();
                for (Object o : set) if (o instanceof String s) copy.add(s);
                ed.putStringSet(k, copy);
            }
        }
        ed.commit();
        // Restore any pre-existing shadow log file at the app dir.
        File appDir = ShadowEvaluationLog.dirFor(context);
        File appShadow = new File(appDir, ShadowEvaluationLog.FILE_NAME);
        try {
            if (hadShadowFile && existingShadowFile != null) {
                //noinspection ResultOfMethodCallIgnored
                appDir.mkdirs();
                Files.write(appShadow.toPath(), existingShadowFile);
            } else if (!hadShadowFile) {
                ShadowEvaluationLog.clearAll(appDir);
            }
        } catch (Exception ignored) {}
        for (String name : dbs) {
            try { context.deleteDatabase(name); } catch (RuntimeException ignored) {}
        }
        for (File d : tempDirs) deleteTree(d);
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) for (File c : children) deleteTree(c);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    private String db(String tag) {
        String name = "phase14-" + tag + "-" + SystemClock.elapsedRealtimeNanos() + ".db";
        dbs.add(name);
        return name;
    }

    private File tempDir(String tag) {
        File d = new File(context.getFilesDir(), "phase14-" + tag + "-" + SystemClock.elapsedRealtimeNanos());
        tempDirs.add(d);
        return d;
    }

    private static void validateEvent(JSONObject ev) throws Exception {
        Set<String> keys = new HashSet<>();
        for (var it = ev.keys(); it.hasNext(); ) keys.add(it.next());
        assertEquals("allowlisted minimal keys", REQUIRED, keys);
        assertEquals("engawa-shadow-v1", ev.getString("schema_version"));
        assertEquals("SHADOW", ev.getString("gate_mode"));
        assertTrue(ev.getString("session_id").matches("^[a-f0-9]{16}$"));
        assertTrue(ev.getInt("seq") >= 0);
        assertTrue(ev.getInt("t_bucket_5s") >= 0);
        assertTrue(Set.of("video", "game", "reading", "idle", "unknown").contains(ev.getString("activity_coarse")));
        String legacy = ev.getString("legacy_decision");
        String distilled = ev.getString("distilled_decision");
        assertTrue(Set.of("IGNORE", "SILENT_EMBODIED", "SPEAK").contains(legacy));
        assertTrue(Set.of("IGNORE", "SILENT_EMBODIED", "SPEAK").contains(distilled));
        assertEquals("legacy_call_api consistency", legacy.equals("SPEAK"), ev.getBoolean("legacy_call_api"));
        assertEquals("distilled_call_api consistency", distilled.equals("SPEAK"), ev.getBoolean("distilled_call_api"));
        assertEquals("avoided_api consistency", ev.getBoolean("legacy_call_api") && !ev.getBoolean("distilled_call_api"),
                ev.getBoolean("avoided_api"));
        String hint = ev.getString("distilled_hint");
        if (distilled.equals("SILENT_EMBODIED")) assertNotEquals("NONE", hint);
        else assertEquals("NONE", hint);
        ev.getBoolean("guard_triggered");
        assertTrue(ev.getString("reason_category").matches("[a-z_]+"));
        assertTrue(ev.getInt("confidence_bin") >= 0 && ev.getInt("confidence_bin") <= 10);
        assertTrue(ev.getInt("feature_presence_bits") >= 0 && ev.getInt("feature_presence_bits") <= 31);
        assertEquals("minimal", ev.getString("diagnostic_capture_level"));
    }

    @Test public void shadowLogWritesMinimalRecordsCapsAtTwoThousandAndClears() throws Exception {
        File dir = tempDir("shadowlog");
        long start = SystemClock.uptimeMillis();
        ShadowEvaluationLog log = new ShadowEvaluationLog(dir, start, "0f1e2d3c4b5a6978", System::currentTimeMillis);
        var f = SpontaneousSpeechGate.Features.fromVector(TENSE);
        var shadow = SpontaneousSpeechGate.evaluate(f, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.SPEAK);
        var distilled = SpontaneousSpeechGate.inferDistilled(f);
        assertEquals(SpontaneousSpeechGate.Decision.SILENT_EMBODIED, distilled.decision());
        assertTrue(log.append(shadow, distilled, 31, "video", start + 12_345L));
        assertTrue(log.append(shadow, distilled, 21, "reading", start + 60_001L));
        File file = new File(dir, ShadowEvaluationLog.FILE_NAME);
        assertTrue(file.isFile());
        String canonicalFiles = context.getFilesDir().getCanonicalPath();
        assertTrue("log must stay under app-private filesDir", file.getCanonicalPath().startsWith(canonicalFiles));
        assertEquals("dirFor must be filesDir/shadow-eval",
                new File(context.getFilesDir(), "shadow-eval").getCanonicalPath(),
                ShadowEvaluationLog.dirFor(context).getCanonicalPath());
        List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        assertEquals(2, lines.size());
        JSONObject e0 = new JSONObject(lines.get(0));
        validateEvent(e0);
        assertEquals(0, e0.getInt("seq"));
        assertEquals(2, e0.getInt("t_bucket_5s"));
        assertTrue(e0.getBoolean("avoided_api"));
        assertEquals("ATTENTIVE_TENSE", e0.getString("distilled_hint"));
        assertEquals("silent_tense_immersion", e0.getString("reason_category"));

        // Fill beyond the ring capacity (2 initial + 2098 = 2100 records): the oldest batch is dropped,
        // the newest record is kept and both caps hold.
        for (int i = 0; i < 2098; i++) {
            assertTrue(log.append(shadow, distilled, 31, "video", start + 100_000L + i * 1000L));
        }
        long bytes = Files.size(file.toPath());
        assertTrue("<= 1 MiB", bytes <= ShadowEvaluationLog.MAX_BYTES);
        List<String> capped = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
        assertEquals(ShadowEvaluationLog.MAX_EVENTS, capped.size());
        JSONObject firstKept = new JSONObject(capped.get(0));
        validateEvent(firstKept);
        assertTrue("oldest records dropped", firstKept.getInt("seq") >= 100);
        JSONObject last = new JSONObject(capped.get(capped.size() - 1));
        validateEvent(last);
        assertEquals(2099, last.getInt("seq"));

        ShadowEvaluationLog.clearAll(dir);
        assertFalse("clearAll must delete the log", file.exists());
        // dirFor is only a path helper; the real app dir must not be written by this test.
        assertFalse(new File(ShadowEvaluationLog.dirFor(context), "phase14-sentinel").exists());
    }

    @Test public void shadowModeWiresObserveAndNumericLogWhileLegacyStaysInert() throws Exception {
        String dbName = db("shadow-mode");
        Store store = new Store(context, dbName);
        try {
            File logDir = tempDir("observe-log");
            var situation = new ContextEngine.Situation(1_000L, "sample.app", "動画", 100, true, List.of(),
                    80, 60, false, true, true, false, 45_000L, 5_000L, -1L, 2, Map.of(), List.of());
            var signals = new Stage8GateSignals(0.88f, 0.6f, 0.85f, 1f, 0.65f, "s8_cnn_fp32", "legacy_screen_change",
                    "yamnet_v1", 1_000L, 1_000L, false);
            var legacy = new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 80, 40, List.of("legacy"));
            ShadowEvaluationLog log = new ShadowEvaluationLog(logDir, SystemClock.uptimeMillis(), "aaaaaaaaaaaaaaaa",
                    System::currentTimeMillis);

            store.prefs.edit().putString(SpontaneousSpeechIntegration.PREF_MODE, SpontaneousSpeechIntegration.SHADOW)
                    .putBoolean(ShadowEvaluationLog.PREF_ENABLED, true).commit();
            assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechIntegration.mode(store));
            assertTrue(SpontaneousSpeechIntegration.numericLogEnabled(store));
            SpontaneousSpeechIntegration.resetSession();

            var outcome = SpontaneousSpeechIntegration.observe(store, situation, signals, legacy, true, false, false,
                    true, false, (CognitiveCompanion) null, 1_000L, 0.9f, log);
            assertEquals("SHADOW must keep the legacy decision", SpontaneousSpeechGate.Decision.SPEAK, outcome.decision());
            assertEquals(SpontaneousSpeechGate.Mode.SHADOW, outcome.mode());
            assertEquals(1, SpontaneousSpeechGate.shadowCalls());
            assertEquals("legacy gate must stay untouched", 80, legacy.salience());
            assertEquals(1, legacy.reasons().size());
            File file = new File(logDir, ShadowEvaluationLog.FILE_NAME);
            List<String> lines = Files.readAllLines(file.toPath(), StandardCharsets.UTF_8);
            assertEquals(1, lines.size());
            JSONObject ev = new JSONObject(lines.get(0));
            validateEvent(ev);
            assertEquals("SPEAK", ev.getString("legacy_decision"));
            assertEquals("video", ev.getString("activity_coarse"));
            assertEquals(0, ev.getInt("seq"));
            assertFalse(lines.get(0).contains("sample.app"));
            assertFalse(lines.get(0).contains("legacy_screen_change"));

            // Switching the preference to LEGACY makes observe inert and leaves the log file unchanged.
            store.prefs.edit().putString(SpontaneousSpeechIntegration.PREF_MODE, SpontaneousSpeechIntegration.LEGACY).commit();
            SpontaneousSpeechIntegration.resetSession();
            var legacyOutcome = SpontaneousSpeechIntegration.observe(store, situation, signals, legacy, true, false,
                    false, true, false, (CognitiveCompanion) null, 2_000L, 0.9f, log);
            assertEquals(SpontaneousSpeechGate.Decision.SPEAK, legacyOutcome.decision());
            assertEquals(SpontaneousSpeechGate.Mode.LEGACY, legacyOutcome.mode());
            assertEquals("LEGACY must not evaluate or move counters", 0, SpontaneousSpeechGate.shadowCalls());
            assertEquals(1, Files.readAllLines(file.toPath(), StandardCharsets.UTF_8).size());
            assertFalse(SpontaneousSpeechIntegration.numericLogEnabled(store));
        } finally {
            store.prefs.edit().remove(SpontaneousSpeechIntegration.PREF_MODE)
                    .remove(ShadowEvaluationLog.PREF_ENABLED).commit();
            store.close();
        }
    }

    @Test public void developerModeSwitchResetsCountersAndStoreWipeClearsShadowArtifacts() throws Exception {
        String dbName = db("wipe");
        Store store = new Store(context, dbName);
        try {
            var f = SpontaneousSpeechGate.Features.fromVector(TENSE);
            SpontaneousSpeechGate.evaluate(f, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.SPEAK);
            assertEquals(1, SpontaneousSpeechGate.shadowCalls());

            // Debug build allows the developer-only SHADOW toggle, resets counters and clears the app-dir log.
            File appDir = ShadowEvaluationLog.dirFor(context);
            assertTrue(appDir.isDirectory() || appDir.mkdirs());
            File appLog = new File(appDir, ShadowEvaluationLog.FILE_NAME);
            Files.write(appLog.toPath(), "stale\n".getBytes(StandardCharsets.UTF_8));
            assertTrue(SpontaneousSpeechIntegration.setDeveloperMode(store, SpontaneousSpeechGate.Mode.SHADOW));
            assertEquals(SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechIntegration.mode(store));
            assertEquals("developer mode switch resets session counters", 0, SpontaneousSpeechGate.shadowCalls());
            assertFalse("developer mode switch clears the SHADOW log", appLog.exists());
            assertTrue(SpontaneousSpeechIntegration.setDeveloperMode(store, SpontaneousSpeechGate.Mode.LEGACY));
            assertEquals(SpontaneousSpeechGate.Mode.LEGACY, SpontaneousSpeechIntegration.mode(store));
            // DISTILLED is never reachable from preference strings, even in debug builds.
            assertEquals(SpontaneousSpeechGate.Mode.LEGACY,
                    SpontaneousSpeechIntegration.resolveMode("distilled", BuildConfig.DEBUG));

            // Store.clearAll wiring: sets counters, pref and app-dir log are cleared.
            store.prefs.edit().putString(SpontaneousSpeechIntegration.PREF_MODE, SpontaneousSpeechIntegration.SHADOW)
                    .putBoolean(ShadowEvaluationLog.PREF_ENABLED, true).putString("phase14-sentinel", "x").commit();
            SpontaneousSpeechGate.evaluate(f, SpontaneousSpeechGate.Mode.SHADOW, SpontaneousSpeechGate.Decision.SPEAK);
            assertEquals(1, SpontaneousSpeechGate.shadowCalls());
            Files.write(appLog.toPath(), "wipe-me\n".getBytes(StandardCharsets.UTF_8));
            long epochBefore = ShadowEvaluationLog.epoch();
            store.clearAll();
            assertEquals("clearAll resets SHADOW counters", 0, SpontaneousSpeechGate.shadowCalls());
            assertEquals("clearAll bumps the shadow-log epoch", epochBefore + 1, ShadowEvaluationLog.epoch());
            assertFalse("clearAll deletes the SHADOW log", appLog.exists());
            assertFalse("clearAll clears preferences", store.prefs.contains("phase14-sentinel")
                    || store.prefs.contains(SpontaneousSpeechIntegration.PREF_MODE)
                    || store.prefs.contains(ShadowEvaluationLog.PREF_ENABLED));
        } finally {
            store.close();
        }
    }
}
