package dev.muse.plus;

/** Lightweight exponential relaxation of a simulated mood, independent of inference. */
final class MoodMath {
    static float relax(float value, float base, long elapsedMillis, int minutes) {
        if (!Float.isFinite(value)) value = base;
        value = Math.max(0f, Math.min(1f, value));
        long elapsed = Math.max(0, Math.min(elapsedMillis, 7L * 24 * 60 * 60 * 1000));
        double factor = Math.exp(-elapsed / (Math.max(1, minutes) * 60000.0));
        return (float) (base + (value - base) * factor);
    }
}
