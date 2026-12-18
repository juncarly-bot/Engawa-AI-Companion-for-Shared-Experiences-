package dev.muse.research.runtime;

/**
 * Reference prototype of the Android runtime efficiency policies (Phase 9 baseline at
 * feature/phase9-cognition 19bef46). No Android imports: this file compiles with plain
 * javac and is the design source for the unapplied porting patches in ../../patches.
 *
 * Evidence class of numbers produced by PrototypeBench: desktop JVM proxy measurement
 * (Windows x64, OpenJDK 17). They are NOT Android device or ART measurements.
 */
public final class RuntimeBudget {
    public static final int THERMAL_NONE = 0, THERMAL_LIGHT = 1, THERMAL_MODERATE = 2,
            THERMAL_SEVERE = 3, THERMAL_CRITICAL = 4;

    public enum Tier { FULL, LIGHT, MODERATE, SEVERE }

    public record Inputs(int thermalStatus, boolean powerSave, int batteryPct, boolean interactive,
                         boolean speaking, boolean backpressure) {}

    public record Outputs(Tier tier, int renderMaxFps, boolean observationPaused, boolean ocrStaticReuse,
                          int yamnetIntervalMs, String asrMode, boolean vadEnabled,
                          boolean audioCaptureEnabled, String reason) {}

    private final long recoveryHoldMs;
    private Tier tier = Tier.FULL;
    private long belowSinceMs = Long.MIN_VALUE;
    private boolean wasInteractive = true;

    public RuntimeBudget(long recoveryHoldMs) { this.recoveryHoldMs = recoveryHoldMs; }
    public RuntimeBudget() { this(60_000L); }

    public Tier tier() { return tier; }

    public static Tier rawTier(Inputs i) {
        if (!i.interactive()) return Tier.SEVERE;
        if (i.thermalStatus() >= THERMAL_SEVERE) return Tier.SEVERE;
        if (i.thermalStatus() >= THERMAL_MODERATE
                || (i.thermalStatus() >= THERMAL_LIGHT && i.powerSave()) || i.backpressure()) return Tier.MODERATE;
        if (i.powerSave() || (i.batteryPct() >= 0 && i.batteryPct() <= 20) || i.thermalStatus() >= THERMAL_LIGHT) return Tier.LIGHT;
        return Tier.FULL;
    }

    public Outputs step(long nowMs, Inputs in) {
        Tier want = rawTier(in);
        if (!in.interactive()) {
            tier = Tier.SEVERE;
            belowSinceMs = Long.MIN_VALUE;
            wasInteractive = false;
            return outputs(in);
        }
        if (!wasInteractive) {
            wasInteractive = true;
            tier = want;
            belowSinceMs = Long.MIN_VALUE;
            return outputs(in);
        }
        if (want.ordinal() >= tier.ordinal()) {
            tier = want;
            belowSinceMs = Long.MIN_VALUE;
        } else {
            if (belowSinceMs == Long.MIN_VALUE) belowSinceMs = nowMs;
            if (nowMs - belowSinceMs >= recoveryHoldMs) {
                tier = want;
                belowSinceMs = Long.MIN_VALUE;
            }
        }
        return outputs(in);
    }

    public Outputs outputs(Inputs in) {
        if (!in.interactive()) {
            return new Outputs(Tier.SEVERE, 0, true, false, 0, "off", false, false, "screen-off");
        }
        switch (tier) {
            case FULL:
                return new Outputs(Tier.FULL, 30, false, true, in.speaking() ? 1500 : 1000, "all", true, true, "no-pressure");
            case LIGHT:
                return new Outputs(Tier.LIGHT, 15, false, true, 2000, "all", true, true, "power-or-thermal-light");
            case MODERATE:
                return new Outputs(Tier.MODERATE, 10, false, true, 2500, "priority", true, true, "thermal-moderate-or-backpressure");
            default:
                return new Outputs(Tier.SEVERE, 7, true, false, 0, "off", true, true, "thermal-severe-or-critical");
        }
    }
}
