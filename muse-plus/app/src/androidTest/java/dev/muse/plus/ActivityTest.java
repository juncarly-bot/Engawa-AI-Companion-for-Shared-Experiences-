package dev.muse.plus;

import android.app.Activity;
import android.content.Intent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.TimeUnit;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public final class ActivityTest {
    @Test public void defaultChatWorksAndOverlayPermissionAbsenceKeepsSettingsUsable() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Store store = Store.get(instrumentation.getTargetContext());
        String oldMode = store.prefs.getString("mode", null);
        store.prefs.edit().putString("mode", "mock").apply();
        Activity activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        try {
            instrumentation.runOnMainSync(() -> {
                var root = activity.getWindow().getDecorView();
                EditText input = findInput(root);
                assertNotNull(input);
                input.setText("テスト質問");
                click(root, "送信");
            });
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            boolean[] visible = {false};
            while (!visible[0] && System.nanoTime() < end) {
                instrumentation.runOnMainSync(() -> visible[0] = find(activity.getWindow().getDecorView(),
                        "【モック】質問を受け取りました。") != null);
                if (!visible[0]) Thread.sleep(100);
            }
            assertTrue("mock response did not render", visible[0]);
            instrumentation.runOnMainSync(() -> {
                var root = activity.getWindow().getDecorView();
                click(root, "設定");
                if (!android.provider.Settings.canDrawOverlays(activity)) {
                    click(root, "常駐を開始");
                    assertNull(MuseOverlay.active);
                }
                click(root, "会話に戻る");
                assertNotNull(find(root, "Engawa"));
            });
        } finally {
            instrumentation.runOnMainSync(activity::finish);
            store.prefs.edit().putString("mode", oldMode).apply();
        }
    }

    @Test public void voiceActionWithoutAnOverlayRequestDoesNotArmTheMicrophone() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        Activity activity = instrumentation.startActivitySync(new Intent(instrumentation.getTargetContext(), MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).setAction("voice"));
        try {
            var field = MainActivity.class.getDeclaredField("overlayVoice");
            field.setAccessible(true);
            assertFalse(field.getBoolean(activity));
        } finally {
            instrumentation.runOnMainSync(activity::finish);
        }
    }

    private static void click(View root, String text) {
        Button found = findButton(root, text);
        assertNotNull("Missing button: " + text, found);
        assertTrue(found.performClick());
    }

    private static Button findButton(View view, String text) {
        if (view instanceof Button button && button.getText().toString().equals(text)) return button;
        if (view instanceof ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                Button found = findButton(box.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View find(View view, String text) {
        if (view instanceof TextView label && label.getText().toString().contains(text)) return view;
        if (view instanceof ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                View result = find(box.getChildAt(i), text);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static EditText findInput(View view) {
        if (view instanceof EditText input) return input;
        if (view instanceof ViewGroup box) {
            for (int i = 0; i < box.getChildCount(); i++) {
                EditText result = findInput(box.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }
}
