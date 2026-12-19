package dev.muse.plus;

import android.content.Intent;
import android.os.SystemClock;
import android.provider.Settings;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Phase 7 item 6: actual Adaptive Turbo observation intervals inside the running MuseOverlay on Android 15. */
@RunWith(AndroidJUnit4.class)
public class AdaptiveTurboDeviceTest {
    private static String shell(String command) throws Exception {
        var ins = InstrumentationRegistry.getInstrumentation();
        try (var in = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                ins.getUiAutomation(android.app.UiAutomation.FLAG_DONT_SUPPRESS_ACCESSIBILITY_SERVICES).executeShellCommand(command))) {
            return new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8).strip();
        }
    }
    private static long[] stamps(MuseOverlay overlay) {
        var ref = new AtomicReference<long[]>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ref.set(overlay.observationStamps()));
        return ref.get();
    }
    private static int[] counts(MuseOverlay overlay) {
        var ref = new AtomicReference<int[]>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ref.set(overlay.adaptiveCounts()));
        return ref.get();
    }
    private static String mode(MuseOverlay overlay) {
        var ref = new AtomicReference<String>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ref.set(overlay.adaptiveMode() + "/" + overlay.adaptiveInterval()));
        return ref.get();
    }

    @Test public void actualObservationIntervalsAndAudioBurst() throws Exception {
        var ins = InstrumentationRegistry.getInstrumentation();
        Assume.assumeTrue("isolated CI only", "true".equals(InstrumentationRegistry.getArguments().getString("rebindFixtureService")));
        String component = "dev.muse.plus/dev.muse.plus.ScreenAccess";
        String enabled = shell("settings get secure enabled_accessibility_services");
        assertTrue("isolated emulator: " + enabled,
                enabled.isEmpty() || "null".equals(enabled) || enabled.equals(component) || enabled.contains(component));
        if (ScreenAccess.active == null) {
            shell("settings delete secure enabled_accessibility_services");
            shell("settings put secure enabled_accessibility_services " + component);
            shell("settings put secure accessibility_enabled 1");
        }
        long deadline = SystemClock.elapsedRealtime() + 60000;
        while (ScreenAccess.active == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(200);
        assertNotNull("accessibility service did not connect", ScreenAccess.active);
        var context = ins.getTargetContext();
        var prefs = Store.get(context).prefs;
        var before = prefs.getAll();
        boolean overlayAllowed = Settings.canDrawOverlays(context);
        var activity = ins.startActivitySync(new Intent(context, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        var service = new Intent(context, MuseOverlay.class);
        try {
            if (!overlayAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            prefs.edit().putString("mode", "mock").putString("allow", "dev.muse.fixture").putString("deny", "")
                    .putBoolean("ordinaryApps", false).putBoolean("observe", true).putBoolean("sampleViewing", true)
                    .putString("sharedMode", "動画").putInt("observeSeconds", 120).putInt("quietFrom", 0).putInt("quietTo", 0)
                    .putBoolean("adaptiveTurbo", true).putBoolean("audioContext", false).putBoolean("preferredSilent", false)
                    .putString("talkStyle", "lively").putInt("bubbleGapSeconds", 35).commit();
            ins.runOnMainSync(() -> activity.startForegroundService(service));
            deadline = SystemClock.elapsedRealtime() + 25000;
            while (MuseOverlay.active == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            assertNotNull("overlay did not start", MuseOverlay.active);
            var overlay = MuseOverlay.active;
            context.startActivity(new Intent().setClassName("dev.muse.fixture", "dev.muse.fixture.Reader")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("text", "静かな夜の灯台"));
            // Wait (bounded) for the static-backoff cadence instead of a fixed 45 s sleep: cold ML Kit OCR startup or a
            // transient system capture retry on a slow CI emulator can otherwise consume most of the fixed window.
            long staticDeadline = SystemClock.elapsedRealtime() + 120000;
            while (SystemClock.elapsedRealtime() < staticDeadline) {
                long[] current = stamps(overlay);
                boolean staticInterval = false;
                for (int i = 1; i < current.length; i++) if (current[i] - current[i - 1] >= 8000) { staticInterval = true; break; }
                if (current.length >= 4 && staticInterval) break;
                SystemClock.sleep(1000);
            }
            long[] beforeStamps = stamps(overlay);
            int[] beforeCounts = counts(overlay);
            String beforeMode = mode(overlay);
            // Salient audio (YAMNet hit path): two strong hits within the 6 s window make Cognition.request fire,
            // which re-arms observation in ~1 s and enters the 1.2 s burst for ~5 s.
            for (int hit = 0; hit < 2; hit++) {
                ins.runOnMainSync(() -> overlay.acoustic("dev.muse.fixture", SystemClock.uptimeMillis(),
                        List.of(new AcousticEvents.Hit("歓声", SystemClock.uptimeMillis(), 1500, .9f))));
                SystemClock.sleep(400);
            }
            SystemClock.sleep(9000);
            long[] afterStamps = stamps(overlay);
            int[] afterCounts = counts(overlay);
            String afterMode = mode(overlay);
            List<Long> intervals = new ArrayList<>();
            for (int i = 1; i < beforeStamps.length; i++) intervals.add(beforeStamps[i] - beforeStamps[i - 1]);
            List<Long> post = new ArrayList<>();
            for (int i = Math.max(1, beforeStamps.length); i < afterStamps.length; i++) post.add(afterStamps[i] - afterStamps[i - 1]);
            long min = intervals.stream().mapToLong(Long::longValue).min().orElse(0);
            long max = intervals.stream().mapToLong(Long::longValue).max().orElse(0);
            long postMin = post.stream().mapToLong(Long::longValue).min().orElse(0);
            String line = String.format(Locale.ROOT,
                    "device=%s sdk=%d staticSamples=%d staticIntervalsMs=%s minMs=%d maxMs=%d modeBefore=%s countsBefore=%d/%d/%d/%d postTriggerIntervalsMs=%s postMinMs=%d modeAfter=%s countsAfter=%d/%d/%d/%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, beforeStamps.length, intervals, min, max,
                    beforeMode, beforeCounts[0], beforeCounts[1], beforeCounts[2], beforeCounts[3], post, postMin, afterMode,
                    afterCounts[0], afterCounts[1], afterCounts[2], afterCounts[3]);
            Phase7Metrics.write("adaptive_turbo", line);
            System.out.println("EngawaPhase7 adaptive_turbo " + line);
            assertTrue("static observation samples " + beforeStamps.length, beforeStamps.length >= 3);
            // Bounds allow emulator scheduling jitter around the designed cadence (3 s base, 10-20 s static,
            // 1.2 s burst); the exact decisions are asserted in AdaptiveTurboIntervalTest on the fixed timeline.
            assertTrue("base interval present: " + intervals, min >= 1100 && min <= 8000);
            assertTrue("static backoff present (>= 8 s): " + intervals, max >= 8000);
            assertTrue("static backoff bounded (<= 25 s): " + intervals, max <= 25000);
            assertTrue("audio trigger created a burst decision", afterCounts[1] > beforeCounts[1]);
            assertTrue("burst interval after the audio cue: " + post, postMin >= 900 && postMin <= 3500);
        } finally {
            ins.runOnMainSync(() -> { context.stopService(new Intent(context, MuseOverlay.class)); activity.finish(); });
            shell("am force-stop dev.muse.fixture");
            if (!overlayAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default");
            var restore = prefs.edit();
            for (String key : new String[]{"mode", "allow", "deny", "ordinaryApps", "observe", "sampleViewing", "sharedMode",
                    "observeSeconds", "quietFrom", "quietTo", "adaptiveTurbo", "audioContext", "preferredSilent", "talkStyle",
                    "bubbleGapSeconds"}) {
                Object value = before.get(key);
                if (value instanceof Boolean b) restore.putBoolean(key, b);
                else if (value instanceof Integer i) restore.putInt(key, i);
                else if (value instanceof String s) restore.putString(key, s);
                else restore.remove(key);
            }
            restore.commit();
        }
    }
}
