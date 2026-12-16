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
                assertFalse(findInput(root).isShown());
                assertTrue(actor(root).performClick());
                EditText input = findInput(root);
                assertTrue(input.isShown());
                assertNotNull(input);
                input.setText("テスト質問");
                click(root, "送信");
                assertFalse(input.isShown());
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
                var engine=LifeHost.life(activity);
                var mood=LifeHost.mood(activity);
                click(root, "思い出");
                assertNotNull(find(root,"今日の様子"));
                click(root,"日記を書く・検索する");
                click(root,"思い出に戻る");
                assertNotNull(find(root,"日記"));
                click(root,"人物");
                assertNotNull(find(root,"好きなもの"));
                click(root, "設定");
                click(root,"生活サポートと日記");
                assertNotNull(find(root,"就寝の目安"));
                click(root,"設定に戻る");
                if (!android.provider.Settings.canDrawOverlays(activity)) {
                    click(root, "常駐を開始");
                    assertNull(MuseOverlay.active);
                }
                click(root,"縁側");
                assertSame(engine,LifeHost.life(activity));
                assertSame(mood,LifeHost.mood(activity));
                assertNotNull(actor(root));
                assertNull(find(root,"Engawa"));
                click(root, "API");
            });
            // The API tab aggregates on a worker thread and shows estimates only.
            boolean[] usage = {false};
            long until = System.nanoTime() + 10_000_000_000L;
            while (!usage[0] && System.nanoTime() < until) {
                instrumentation.runOnMainSync(() -> usage[0] = find(activity.getWindow().getDecorView(), "日別の費用") != null);
                if (!usage[0]) Thread.sleep(100);
            }
            assertTrue("API tab did not render", usage[0]);
            instrumentation.runOnMainSync(() -> {
                var root = activity.getWindow().getDecorView();
                assertNotNull(find(root, "今月の推定API費用"));
                assertNotNull(find(root, "用途別の割合"));
                for (String purpose : new String[]{"自発的な会話", "ユーザーとの会話", "画面・状況理解", "記憶・内省"})
                    assertNotNull(purpose, find(root, purpose));
                click(root, "設定");
                assertNotNull(find(root, "AIの利用"));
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

    private static View actor(View view){
        if("キャラクターに話しかける".contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup group)for(int i=0;i<group.getChildCount();i++){
            View found=actor(group.getChildAt(i));
            if(found!=null)return found;
        }
        return null;
    }

    static void click(View root, String text) {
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
