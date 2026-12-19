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

/**
 * Phase 10 (runtime F1 on the real v3 autonomous path): starts MuseOverlay in a non-mock mode, feeds a salient audio
 * cue through words(), and verifies the v3 evaluate() path consumes the audio flag so AdaptiveTurbo returns from the
 * 1.2 s burst to base/static cadence instead of staying pinned. Also verifies the shared memory store, prompt layer
 * and common event timeline are active in the running service.
 */
@RunWith(AndroidJUnit4.class)
public class Phase10AutonomousDeviceTest {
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
    private static String mode(MuseOverlay overlay) {
        var ref = new AtomicReference<String>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> ref.set(overlay.adaptiveMode() + "/" + overlay.adaptiveInterval()));
        return ref.get();
    }

    @Test public void v3AutonomousAudioCueReturnsFromBurstAndUsesSharedStores() throws Exception {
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
            // mode=offline (not mock) -> autonomous() true and the real v3 evaluator path runs; no paid API.
            prefs.edit().putString("mode", "offline").putString("allow", "dev.muse.fixture").putString("deny", "")
                    .putBoolean("ordinaryApps", false).putBoolean("observe", true).putBoolean("sampleViewing", true)
                    .putString("sharedMode", "動画").putInt("observeSeconds", 120).putInt("quietFrom", 0).putInt("quietTo", 0)
                    .putBoolean("adaptiveTurbo", true).putBoolean("audioContext", true).putBoolean("preferredSilent", false)
                    .putString("talkStyle", "lively").putInt("bubbleGapSeconds", 35).putBoolean("legacyCompanion", false)
                    .putBoolean(RuntimeFlags.TURBO_PREVIEW, true).putBoolean(RuntimeFlags.LEAD_EDGE_DEBOUNCE, true)
                    .putBoolean("hgb7Shadow", false).commit();
            ins.runOnMainSync(() -> activity.startForegroundService(service));
            deadline = SystemClock.elapsedRealtime() + 25000;
            while (MuseOverlay.active == null && SystemClock.elapsedRealtime() < deadline) Thread.sleep(100);
            assertNotNull("overlay did not start", MuseOverlay.active);
            var overlay = MuseOverlay.active;
            context.startActivity(new Intent().setClassName("dev.muse.fixture", "dev.muse.fixture.Reader")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK)
                    .putExtra("text", "静かな夜の灯台 第3話"));
            // First ML Kit OCR initialization on a cold emulator can take ~25 s; wait for at least 3 observations.
            deadline = SystemClock.elapsedRealtime() + 90000;
            while (stamps(overlay).length < 3 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(1000);
            long[] beforeStamps = stamps(overlay);
            String beforeMode = mode(overlay);
            long cueAt = SystemClock.uptimeMillis();
            // A salient playback utterance triggers audioPacing and an observation; v3 evaluate() must consume it.
            ins.runOnMainSync(() -> overlay.words("dev.muse.fixture", SystemClock.uptimeMillis(),
                    new PlaybackWords.Result("灯台の光が消えそうだ", "会話")));
            // Static backoff can hold the next observation for up to 20 s, the burst lasts ~5 s, then the cadence
            // returns to static (10-20 s). Wait for at least one post-burst interval >= 2.5 s (bounded at 75 s).
            deadline = SystemClock.uptimeMillis() + 90000;
            while (SystemClock.uptimeMillis() < deadline) {
                long[] s = stamps(overlay);
                int firstCue = -1;
                for (int i = 0; i < s.length; i++) if (s[i] > cueAt) { firstCue = i; break; }
                boolean slowAfterBurst = false;
                if (firstCue >= 0) {
                    for (int i = firstCue + 1; i < s.length; i++) {
                        if (s[i] > cueAt + 6500 && s[i] - s[i - 1] >= 2500) { slowAfterBurst = true; break; }
                    }
                }
                // A slow OCR capture can make two stamps >2.5 s apart while still legitimately inside the 5 s burst;
                // wait until the scheduler also reports leaving the burst (a pinned burst still fails after the
                // deadline on the assertions below).
                if (slowAfterBurst && !mode(overlay).startsWith("重要場面/1200")) break;
                SystemClock.sleep(500);
            }
            long[] afterStamps = stamps(overlay);
            String afterMode = mode(overlay);
            assertTrue("v3 observations before cue: " + beforeStamps.length, beforeStamps.length >= 2);
            String debug = overlay.debugReport();
            assertTrue("v3 observations continue after audio cue: before=" + beforeStamps.length + " after="
                    + afterStamps.length + " modeBefore=" + beforeMode + " modeAfter=" + afterMode + "\n" + debug,
                    afterStamps.length > beforeStamps.length);
            List<Long> post = new ArrayList<>();
            int cueIndex = -1;
            for (int i = 0; i < afterStamps.length; i++) if (afterStamps[i] > cueAt) { cueIndex = i; break; }
            for (int i = Math.max(1, cueIndex + 1); i < afterStamps.length; i++) {
                post.add(afterStamps[i] - afterStamps[i - 1]);
            }
            long postMax = post.stream().mapToLong(Long::longValue).max().orElse(0);
            long cueToFirst = cueIndex < 0 ? -1 : afterStamps[cueIndex] - cueAt;
            String line = String.format(Locale.ROOT, "device=%s sdk=%d modeBefore=%s modeAfter=%s cueToFirstMs=%d postBurstIntervalsMs=%s postMax=%d memoryReady=%s timeline=%s",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, beforeMode, afterMode, cueToFirst, post, postMax,
                    CompanionMemory.get(context).isReady(), EventTimeline.get(context).stats());
            Phase7Metrics.write("phase10_autonomous", line);
            System.out.println("EngawaPhase10 autonomous " + line);
            // With unresolved salientAudio the v3 path would stay pinned at 1.2 s forever. The first frame after the
            // cue runs a ~5 s burst (1.2 s cadence) and the next interval must return above the burst (>= 2.5 s).
            assertTrue("post-burst observation intervals return above burst: " + post + " mode=" + afterMode, postMax >= 2500);
            assertFalse("mode must not stay pinned to burst decision", afterMode.startsWith("重要場面/1200"));
            // Shared memory store, personality layer and common event timeline are active in the running service.
            CompanionMemory memory = CompanionMemory.get(context);
            memory.awaitReady(5000);
            assertTrue("shared memory ready: " + memory.lastError(), memory.isReady());
            String timeline = EventTimeline.get(context).stats();
            assertTrue("timeline receives runtime events: " + timeline, timeline.matches(".*events=[1-9][0-9]*.*"));
            assertNotNull("personality prompt library loaded", PersonalityPromptAssembler.chatSystem(context, CharacterProfile.ITAKO));
            assertTrue("debug report exposes timeline/v4/autonomy diagnostics", debug.contains("共通イベント") && debug.contains("判断v4"));
        } finally {
            ins.runOnMainSync(() -> { context.stopService(new Intent(context, MuseOverlay.class)); activity.finish(); });
            shell("am force-stop dev.muse.fixture");
            if (!overlayAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default");
            var restore = prefs.edit();
            for (String key : new String[]{"mode", "allow", "deny", "ordinaryApps", "observe", "sampleViewing", "sharedMode",
                    "observeSeconds", "quietFrom", "quietTo", "adaptiveTurbo", "audioContext", "preferredSilent", "talkStyle",
                    "bubbleGapSeconds", "legacyCompanion", RuntimeFlags.TURBO_PREVIEW, RuntimeFlags.LEAD_EDGE_DEBOUNCE, "hgb7Shadow"}) {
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
