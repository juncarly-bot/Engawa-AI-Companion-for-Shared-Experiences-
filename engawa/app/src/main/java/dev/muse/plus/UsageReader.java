package dev.muse.plus;

import android.app.AppOpsManager;
import android.app.usage.UsageEvents;
import android.app.usage.UsageStatsManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.Process;
import java.util.HashMap;
import java.util.Map;

/**
 * Reads foreground app intervals and screen state from Android's UsageStatsManager, only after the user
 * granted usage access in the system settings. Package names and durations are passed to LifeSupport and
 * never stored or sent. Without access every call returns nothing, and life support stays silent.
 */
final class UsageReader {
    private final Context context;
    private final Map<String, LifeSupport.Category> categories = new HashMap<>();
    private String openApp = "";
    private long openSince;

    UsageReader(Context context) { this.context = context.getApplicationContext(); }

    static boolean granted(Context context) {
        AppOpsManager ops = context.getSystemService(AppOpsManager.class);
        return ops != null && ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), context.getPackageName())
                == AppOpsManager.MODE_ALLOWED;
    }

    /**
     * Feeds events in [from, to) into {@code sink}. {@code activity} overrides the category of the app
     * Engawa is observing when its own estimate is known (e.g. the user said they are studying).
     */
    long read(long from, long to, LifeSupport sink, String observedApp, LifeSupport.Category activity) {
        if (!granted(context) || to <= from) return from;
        UsageStatsManager usage = context.getSystemService(UsageStatsManager.class);
        if (usage == null) return from;
        UsageEvents events;
        try { events = usage.queryEvents(from, to); }
        catch (RuntimeException unavailable) { return from; }
        UsageEvents.Event e = new UsageEvents.Event();
        String self = context.getPackageName();
        while (events.hasNextEvent()) {
            events.getNextEvent(e);
            String pkg = e.getPackageName();
            long at = e.getTimeStamp();
            switch (e.getEventType()) {
                case UsageEvents.Event.ACTIVITY_RESUMED -> {
                    close(at, sink, observedApp, activity);
                    if (pkg != null && !pkg.equals(self)) { openApp = pkg; openSince = at; }
                }
                case UsageEvents.Event.ACTIVITY_PAUSED -> { if (pkg != null && pkg.equals(openApp)) close(at, sink, observedApp, activity); }
                case UsageEvents.Event.SCREEN_INTERACTIVE -> sink.screen(true, at);
                case UsageEvents.Event.SCREEN_NON_INTERACTIVE -> { close(at, sink, observedApp, activity); sink.screen(false, at); }
                default -> { }
            }
        }
        // The app still in front counts up to now, and continues from now on the next read.
        if (!openApp.isEmpty() && openSince < to) { sink.use(openApp, category(openApp, observedApp, activity), openSince, to); openSince = to; }
        return to;
    }

    private void close(long at, LifeSupport sink, String observedApp, LifeSupport.Category activity) {
        if (openApp.isEmpty()) return;
        if (at > openSince) sink.use(openApp, category(openApp, observedApp, activity), openSince, at);
        openApp = "";
    }

    private LifeSupport.Category category(String pkg, String observedApp, LifeSupport.Category activity) {
        if (activity != null && pkg.equals(observedApp)) return activity;
        return categories.computeIfAbsent(pkg, p -> {
            try {
                ApplicationInfo info = context.getPackageManager().getApplicationInfo(p, 0);
                return LifeSupport.categorize(p, info.category);
            } catch (PackageManager.NameNotFoundException hidden) { return LifeSupport.categorize(p, -1); }
        });
    }
}
