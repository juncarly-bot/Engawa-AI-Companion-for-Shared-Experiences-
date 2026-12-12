package dev.muse.plus;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Path;
import android.media.AudioManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.AlarmClock;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.function.Consumer;

final class PhoneTools {
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static int generation;
    private static boolean running;
    static void stop() { generation++; running = false; }
    static boolean running() { return running; }

    static void execute(Context context, JSONArray steps, Consumer<String> result) {
        int attempt = ++generation;
        running = true;
        next(context.getApplicationContext(), steps, 0, attempt, result);
    }
    private static void next(Context context, JSONArray steps, int index, int attempt, Consumer<String> result) {
        if (attempt != generation) return;
        if (index == steps.length()) { running = false; result.accept("操作完了"); return; }
        JSONObject step = steps.optJSONObject(index);
        String tool = step.optString("tool");
        String arg = step.optString("arg");
        Store store = Store.get(context);
        if (MuseOverlay.active != null) MuseOverlay.active.operationState(true);
        try {
            if (!store.flag("tools")) throw new IllegalStateException("操作許可が無効です");
            apply(context, tool, arg, store.flag("offline"));
            if (store.flag("logs")) store.add("log", "操作 " + tool + " / 要求を送信", "tool", 1);
            MAIN.postDelayed(() -> next(context, steps, index + 1, attempt, result), 850);
        } catch (Exception error) {
            running = false;
            if (store.flag("logs")) store.add("log", "操作 " + tool + " / 失敗", "tool", 1);
            result.accept("操作 " + tool + " を実行できません。権限と対象アプリを確認してください。");
        }
    }
    private static void apply(Context c, String tool, String arg, boolean offline) {
        ScreenAccess service = ScreenAccess.active;
        switch (tool) {
            case "launch" -> {
                Intent intent = c.getPackageManager().getLaunchIntentForPackage(arg);
                if (intent == null) throw new IllegalArgumentException();
                launch(c, intent);
            }
            case "back", "home", "recents" -> {
                int action = switch (tool) {
                    case "back" -> AccessibilityService.GLOBAL_ACTION_BACK;
                    case "home" -> AccessibilityService.GLOBAL_ACTION_HOME;
                    default -> AccessibilityService.GLOBAL_ACTION_RECENTS;
                };
                if (service == null || !service.performGlobalAction(action)) throw new IllegalStateException();
            }
            case "scroll", "swipe" -> {
                if (service == null || !service.gestureAllowed()) throw new IllegalStateException();
                var display = c.getResources().getDisplayMetrics();
                float x = display.widthPixels * 0.5f;
                float top = display.heightPixels * 0.31f;
                float bottom = display.heightPixels * 0.69f;
                boolean up = arg.equals("up");
                Path path = new Path();
                path.moveTo(x, up ? bottom : top);
                path.lineTo(x, up ? top : bottom);
                var gesture = new GestureDescription.Builder()
                        .addStroke(new GestureDescription.StrokeDescription(path, 0, 310)).build();
                if (!service.dispatchGesture(gesture, null, null)) throw new IllegalStateException();
            }
            case "copy" -> c.getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Engawa", arg));
            case "search" -> {
                if (offline) throw new IllegalStateException();
                launch(c, new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search").buildUpon()
                        .appendQueryParameter("q", arg).build()));
            }
            case "volume" -> c.getSystemService(AudioManager.class).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                    arg.equals("up") ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI);
            case "timer" -> launch(c, new Intent(AlarmClock.ACTION_SET_TIMER)
                    .putExtra(AlarmClock.EXTRA_LENGTH, Integer.parseInt(arg)).putExtra(AlarmClock.EXTRA_SKIP_UI, false));
            default -> throw new IllegalArgumentException();
        }
    }
    private static void launch(Context c, Intent intent) { c.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
}
