package dev.muse.plus;

import android.app.Activity;
import android.content.Intent;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/** Synthetic bubble tests overlay wiring, not visual quality or AI observation. */
@RunWith(AndroidJUnit4.class)
public class OverlayTest {
    private static Object field(Object object, String name) throws Exception {
        var field = object.getClass().getDeclaredField(name);
        field.setAccessible(true);
        return field.get(object);
    }
    private static TextView find(View view, String text) {
        if (view instanceof TextView label && label.getText().toString().contains(text)) return label;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            TextView found = find(group.getChildAt(i), text);
            if (found != null) return found;
        }
        return null;
    }
    private static void shell(String command) throws Exception {
        var fd = InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
        try (var input = new android.os.ParcelFileDescriptor.AutoCloseInputStream(fd)) { while (input.read() != -1) {} }
    }
    @Test public void overlayBubbleOpensChatAndServiceStops() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        boolean wasAllowed = Settings.canDrawOverlays(context);
        Activity activity = instrumentation.startActivitySync(new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            if (!wasAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW allow");
            assertTrue("overlay permission unavailable", Settings.canDrawOverlays(context));
            instrumentation.runOnMainSync(() -> activity.startForegroundService(new Intent(context, MuseOverlay.class)));
            long until = android.os.SystemClock.elapsedRealtime() + 30000;
            while (MuseOverlay.active == null && android.os.SystemClock.elapsedRealtime() < until) Thread.sleep(100);
            assertNotNull("overlay did not start", MuseOverlay.active);
            MuseOverlay overlay = MuseOverlay.active;
            instrumentation.runOnMainSync(() -> {
                try {
                    var bubble = MuseOverlay.class.getDeclaredField("bubble");
                    bubble.setAccessible(true);
                    bubble.set(overlay, "【テスト】一緒に観ています");
                    var render = MuseOverlay.class.getDeclaredMethod("render", boolean.class);
                    render.setAccessible(true);
                    render.invoke(overlay, false);
                    TextView label = find((View) field(overlay, "surface"), "【テスト】一緒に観ています");
                    assertNotNull("bubble missing", label);
                    assertTrue(label.performClick());
                    assertEquals(Boolean.TRUE, field(overlay, "expanded"));
                    assertNotNull(find((View) field(overlay, "surface"), "【テスト】一緒に観ています"));
                } catch (ReflectiveOperationException error) { throw new AssertionError(error); }
                catch (Exception error) { throw new AssertionError(error); }
            });
        } finally {
            instrumentation.runOnMainSync(() -> { context.stopService(new Intent(context, MuseOverlay.class)); activity.finish(); });
            if (!wasAllowed) shell("appops set " + context.getPackageName() + " SYSTEM_ALERT_WINDOW default");
        }
        long stopDeadline = android.os.SystemClock.elapsedRealtime() + 30000;
        while (MuseOverlay.active != null && android.os.SystemClock.elapsedRealtime() < stopDeadline) Thread.sleep(100);
        assertNull("overlay did not stop", MuseOverlay.active);
    }
}
