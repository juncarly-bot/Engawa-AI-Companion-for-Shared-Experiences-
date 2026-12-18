package dev.muse.research.runtime;

/** Staged mascot render cadence and idle backoff (intervals in ms; 0 = do not self-schedule). */
public final class RenderCadence {
    public static final long STATIC_IDLE_MS = 10_000L;
    public static final int FULL_ACTIVE = 38, FULL_IDLE = 84, FULL_IDLE_STATIC = 160;
    public static final int LIGHT_ACTIVE = 66, LIGHT_IDLE = 132, LIGHT_IDLE_STATIC = 250;
    public static final int MODERATE_ACTIVE = 100, MODERATE_IDLE = 200, MODERATE_IDLE_STATIC = 333;
    public static final int SEVERE_ACTIVE = 132, SEVERE_IDLE = 333, SEVERE_IDLE_STATIC = 500;
    public static final int BATTERY_SAVE = 400, CRITICAL = 500, ACTIVE_60FPS = 16;

    public static int intervalMs(RuntimeBudget.Outputs out, boolean motionActive, boolean idleStatic,
                                 boolean powerSave, int batteryPct, boolean screenOn) {
        if (!screenOn || out.renderMaxFps() == 0) return 0;
        if (powerSave || (batteryPct >= 0 && batteryPct <= 20)) return BATTERY_SAVE;
        switch (out.tier()) {
            case FULL: return motionActive ? FULL_ACTIVE : idleStatic ? FULL_IDLE_STATIC : FULL_IDLE;
            case LIGHT: return motionActive ? LIGHT_ACTIVE : idleStatic ? LIGHT_IDLE_STATIC : LIGHT_IDLE;
            case MODERATE: return motionActive ? MODERATE_ACTIVE : idleStatic ? MODERATE_IDLE_STATIC : MODERATE_IDLE;
            default: return motionActive ? SEVERE_ACTIVE : idleStatic ? SEVERE_IDLE_STATIC : SEVERE_IDLE;
        }
    }

    /** Baseline Phase 9 WebpMascot.draw() cadence: 72 ms idle/sleep, 38 ms otherwise. */
    public static int baselineIntervalMs(boolean actionActive) { return actionActive ? 38 : 72; }
}
