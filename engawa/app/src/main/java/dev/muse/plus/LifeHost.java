package dev.muse.plus;

import android.content.Context;
import android.os.SystemClock;

/**
 * One life per process. The floating overlay (outside the app) and the in-app 縁側 show the same
 * LifeEngine, Mood and ViewingPosture, so the routine, its prop and progress, and the emotional
 * afterglow continue when the user moves between them or switches apps. Whoever is visible ticks it:
 * the overlay while it runs, otherwise the 縁側 through {@link #tickHome}. State is saved to the same
 * prefs as before ("lifeState", mood keys), so nothing is migrated.
 */
final class LifeHost {
    static final Together.Welcome welcome = new Together.Welcome();
    private static LifeEngine life;
    private static Mood mood;
    private static final ViewingPosture posture = new ViewingPosture();

    private LifeHost() {}

    /** The shared engine, restored from "lifeState" once per process. */
    static synchronized LifeEngine life(Context context) {
        if (life == null) {
            Store store = Store.get(context);
            life = new LifeEngine(CharacterProfile.configured(store));
            life.restore(store.text("lifeState", ""), System.currentTimeMillis(), SystemClock.elapsedRealtime());
        }
        return life;
    }

    static synchronized Mood mood(Context context) {
        if (mood == null) mood = new Mood(context.getApplicationContext());
        return mood;
    }

    static ViewingPosture posture() { return posture; }

    /** After "アプリ内データをすべて削除": forget the in-memory life and mood so nothing is saved back. */
    static synchronized void reset() { life = null; mood = null; }

    static synchronized boolean owns(LifeEngine engine) { return life != null && life == engine; }

    static synchronized void save(Context context) {
        if (life != null) Store.get(context).prefs.edit().putString("lifeState", life.snapshot(System.currentTimeMillis())).apply();
        if (mood != null) mood.save();
    }

    static String userTurn(Context context, String message) {
        long now = SystemClock.elapsedRealtime();
        LifeEngine engine = life(context);
        var request = Together.invitation(message);
        if (request != null) {
            var overlay = MuseOverlay.active;
            String mode = overlay == null || homeVisible(now) ? "自動" : overlay.viewingStatus();
            if (engine.join(request, now, context(Store.get(context), mood(context), mode, java.time.LocalTime.now().getHour())))
                save(context);
        }
        engine.wake(now);
        String moment = Together.moment(engine);
        return moment.isEmpty() ? "" : "キャラクター自身の今の仕草（利用者の行動ではない）：" + moment + "\n";
    }

    /** The same Context the overlay builds, so both places choose routines identically. */
    static LifeEngine.Context context(Store store, Mood mood, String activity, int hour) {
        return new LifeEngine.Context(hour, mood.energy(), mood.curiosity(), mood.calmness(), mood.sleepiness(), activity,
                !store.flag("disableTea"), !store.flag("disableReading"), !store.flag("disableSleep"), store.number("lifeFrequency", 45));
    }

    /**
     * Ticks the shared life from the 縁側 when the overlay is not running (the overlay ticks it otherwise).
     * The activity there is the user's chosen shared mode, so a routine is never forced into watching.
     */
    static LifeView tickHome(Context context) {
        Store store = Store.get(context);
        LifeEngine engine = life(context);
        Mood m = mood(context);
        long now = SystemClock.elapsedRealtime();
        homeSeenAt = now;
        // The overlay ticks while it runs; if it is stopped or its loop is paused (chat open, hidden), the 縁側 does.
        if (MuseOverlay.active == null || now - overlayTickAt > 1000) {
            String mode = store.text("sharedMode", "自動");
            engine.tick(now, context(store, m, "ゲーム".equals(mode) || "動画".equals(mode) ? "自動" : mode, java.time.LocalTime.now().getHour()));
            posture.tick(now, new ViewingPosture.Input(false, false, 0));
        }
        return view(context);
    }

    private static volatile long overlayTickAt = -1_000_000, homeSeenAt = -1_000_000;

    /** Called by the overlay after each tick of the shared life. */
    static void overlayTicked(long now) { overlayTickAt = now; }

    /** The 縁側 is on screen (it drew within the last second): the overlay is not co-viewing another app then. */
    static boolean homeVisible(long now) { return now - homeSeenAt < 1000; }

    /** Pauses the shared clock while the 縁側 is hidden and the overlay is not running. */
    static void pauseHome(Context context) {
        if (MuseOverlay.active == null) { life(context).pause(SystemClock.elapsedRealtime()); save(context); }
    }

    /** Read-only state for the UI (Astra). */
    static LifeView view(Context context) {
        LifeEngine e = life(context);
        Mood m = mood(context);
        LifeEngine.Action waiting = e.interrupted();
        String expression = m.expression();
        if ("idle".equals(expression) && e.action() != LifeEngine.Action.IDLE) expression = e.action().expression;
        return new LifeView(e.action().name().toLowerCase(java.util.Locale.ROOT), e.action().label, e.stage(), e.elapsedInAction(),
                e.progress(), e.phase().name().toLowerCase(java.util.Locale.ROOT), e.prop(),
                waiting == null ? "" : waiting.name().toLowerCase(java.util.Locale.ROOT), expression, m.label(),
                posture.facing().name().toLowerCase(java.util.Locale.ROOT), posture.angle(), e.summary());
    }

    /**
     * action: idle, tea, read, rest, sleep, watch. stage: LifeEngine.stage() (the pack's frame key).
     * prop: cup, book or "". interrupted: the action that resumes after watching or talking.
     * expression: face key for CharacterPack / WebpMascot. facing: front, screen, user; angle in degrees.
     */
    record LifeView(String action, String label, String stage, long elapsed, float progress, String phase, String prop,
                    String interrupted, String expression, String mood, String facing, float angle, String reason) {}
}
