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

    static final java.util.List<String> LABELS = java.util.List.of("平穏", "喜び", "興味", "驚き", "心配", "悲しみ", "集中", "眠気", "怒り", "失望");

    /**
     * Named emotional state for prompts, expressions and debugging. A recent event dominates for a few
     * seconds; otherwise the persistent dimensions decide, so the state changes gradually.
     * values: joy, curiosity, calmness, energy, concern, concentration, affection, boredom, sleepiness, relaxation.
     */
    static String label(float[] values, String transientEvent, double valence) {
        if (transientEvent != null) {
            switch (transientEvent) {
                case "win", "pet", "funny": return "喜び";
                case "surprise": return "驚き";
                case "loss", "sad": return "悲しみ";
                case "interesting": return "興味";
                case "focus": return "集中";
                case "worry": return "心配";
                case "angry": return "怒り";
                case "disappointed": return "失望";
                case "relief": return "平穏";
                case "night", "sleep": return "眠気";
                default: break;
            }
        }
        if (values.length < 10) return "平穏";
        if (values[8] > .6f || values[3] < .3f) return "眠気";
        if (values[4] > .55f) return "心配";
        if (valence < -.45) return "悲しみ";
        if (values[5] > .62f) return "集中";
        if (values[0] > .62f) return "喜び";
        if (values[1] > .74f) return "興味";
        return "平穏";
    }
}
