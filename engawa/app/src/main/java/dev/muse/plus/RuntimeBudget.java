package dev.muse.plus;

import android.os.PowerManager;

/**
 * Phase 6 runtime budget from thermal status, power save, battery level and backpressure. Pure Java except the
 * PowerManager status constants so tiers and hysteresis are unit-testable on the JVM. Escalation (more load
 * reduction) is immediate; thermal/power de-escalation waits 60 s; screen-off is immediate SEVERE and screen-on
 * resumes at the raw tier immediately.
 */
final class RuntimeBudget {
    enum Tier { FULL, LIGHT, MODERATE, SEVERE }

    record Inputs(int thermalStatus, boolean powerSave, int batteryPct, boolean interactive,
                  boolean speaking, boolean backpressure) {}

    record Outputs(Tier tier, boolean observationPaused, boolean ocrStaticReuse, int yamnetIntervalMs,
                   String asrMode, boolean vadEnabled, boolean audioCaptureEnabled, boolean conserveBattery,
                   String reason) {}

    static final long RECOVERY_HOLD_MS = 60_000L;

    private Tier tier = Tier.FULL;
    private long belowSinceMs = Long.MIN_VALUE;
    private boolean wasInteractive = true;

    static Tier rawTier(Inputs in) {
        if (!in.interactive()) return Tier.SEVERE;
        if (in.thermalStatus() >= PowerManager.THERMAL_STATUS_SEVERE) return Tier.SEVERE;
        if (in.thermalStatus() >= PowerManager.THERMAL_STATUS_MODERATE
                || (in.thermalStatus() >= PowerManager.THERMAL_STATUS_LIGHT && in.powerSave())
                || in.backpressure()) return Tier.MODERATE;
        if (in.powerSave() || (in.batteryPct() >= 0 && in.batteryPct() <= 20)
                || in.thermalStatus() >= PowerManager.THERMAL_STATUS_LIGHT) return Tier.LIGHT;
        return Tier.FULL;
    }

    synchronized Outputs step(long nowMs, Inputs in) {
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
            if (nowMs - belowSinceMs >= RECOVERY_HOLD_MS) {
                tier = want;
                belowSinceMs = Long.MIN_VALUE;
            }
        }
        return outputs(in);
    }

    synchronized Tier tier() { return tier; }

    Outputs outputs(Inputs in) {
        boolean conserve = in.powerSave() || (in.batteryPct() >= 0 && in.batteryPct() <= 20);
        if (!in.interactive()) {
            return new Outputs(Tier.SEVERE, true, false, 0, "off", false, false, conserve, "画面消灯");
        }
        Tier t = tier;
        int yamnet = switch (t) {
            case FULL -> in.speaking() ? 1500 : 1000;
            case LIGHT -> 2000;
            case MODERATE -> 2500;
            case SEVERE -> 0;
        };
        String asr = switch (t) {
            case FULL, LIGHT -> "all";
            case MODERATE -> "priority";
            case SEVERE -> "off";
        };
        String reason = switch (t) {
            case FULL -> "通常";
            case LIGHT -> "省電力/低電池/軽度発熱";
            case MODERATE -> "中度発熱/バックプレッシャー";
            case SEVERE -> "重度発熱/CRITICAL";
        };
        return new Outputs(t, t == Tier.SEVERE, t != Tier.SEVERE, yamnet, asr, true, true, conserve, reason);
    }

    static int[] renderCaps(Outputs out) {
        if (out.conserveBattery()) return new int[]{400, 400, 400};
        return switch (out.tier()) {
            case FULL -> new int[]{38, 84, 160};
            case LIGHT -> new int[]{66, 132, 250};
            case MODERATE -> new int[]{100, 200, 333};
            case SEVERE -> new int[]{132, 333, 500};
        };
    }
}
