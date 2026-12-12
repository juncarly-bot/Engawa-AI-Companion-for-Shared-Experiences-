package dev.muse.plus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Intent;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

public final class ModelDownloadService extends Service {
    private static final String CHANNEL = "muse-model";
    private static final int NOTIFICATION = 436;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable update = new Runnable() {
        @Override public void run() {
            getSystemService(NotificationManager.class).notify(NOTIFICATION, notification());
            handler.postDelayed(this, 1200);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel(CHANNEL, "Engawa モデルの準備", NotificationManager.IMPORTANCE_LOW));
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null) {
            stopSelfResult(id);
            return START_NOT_STICKY;
        }
        if ("pause".equals(intent.getAction())) {
            ModelManager.pause(false);
            return START_NOT_STICKY;
        }
        startForeground(NOTIFICATION, notification());
        String model = intent.getStringExtra("model");
        if (model == null || !ModelManager.start(this, id, model, intent.getBooleanExtra("vision", false), intent.getData())) {
            if (!ModelManager.busy()) stopSelf();
            return START_NOT_STICKY;
        }
        handler.removeCallbacks(update);
        handler.post(update);
        return START_NOT_STICKY;
    }

    void finishDownload(int startId) {
        handler.post(() -> {
            // Pause from the notification also delivers a start command.
            if (!ModelManager.busy()) {
                handler.removeCallbacks(update);
                if (!stopSelfResult(startId)) stopSelf();
            }
        });
    }

    private Notification notification() {
        var state = ModelManager.status();
        var pause = PendingIntent.getService(this, 31,
                new Intent(this, ModelDownloadService.class).setAction("pause"), PendingIntent.FLAG_IMMUTABLE);
        var settings = PendingIntent.getActivity(this, 32, new Intent(this, MainActivity.class)
                .setAction("models"), PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle("Engawa 内蔵モデル").setContentText(state.state())
                .setContentIntent(settings).setOngoing(true).setOnlyAlertOnce(true)
                .setProgress(100, state.total() > 0 ? (int) (100 * state.bytes() / state.total()) : 0, state.total() <= 0)
                .addAction(new Notification.Action.Builder(null, "一時停止", pause).build()).build();
    }

    @Override public void onTimeout(int startId, int serviceType) {
        ModelManager.pause(false);
        stopSelf();
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        handler.removeCallbacks(update);
        super.onDestroy();
    }
}
