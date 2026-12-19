package dev.engawa.anim;

import java.util.List;

/** Deterministic hash / variation helpers mirrored in engine.js (FNV-1a 32-bit over UTF-16 code units). */
public final class MotionHash {
    public record VariationParams(double amplitude, double timeScale, double sideBias, double tiltBias,
                                  double gazeBias, double durationScale, int variation) {}

    public record ActionProfile(double attack, double hold, double release, double afterglowSec, double total) {}

    private MotionHash() {}

    public static int hash32(String text, long seed) {
        int h = (int) (seed & 0xffffffffL);
        if (h == 0) h = 0x811c9dc5;
        if (text != null) {
            for (int i = 0; i < text.length(); i++) {
                h ^= text.charAt(i);
                h *= 0x01000193;
            }
        }
        return h;
    }

    public static double hashUnit(String text, long seed) {
        long u = Integer.toUnsignedLong(hash32(text, seed));
        return (u % 100000L) / 100000.0;
    }

    public static VariationParams variationParams(String actionId, int variation) {
        String id = actionId == null ? "" : actionId;
        double u0 = hashUnit(id + ":" + variation + ":amp", 0x1234567);
        double u1 = hashUnit(id + ":" + variation + ":time", 0x2345678);
        double u2 = hashUnit(id + ":" + variation + ":side", 0x3456789);
        double u3 = hashUnit(id + ":" + variation + ":tilt", 0x456789a);
        double u4 = hashUnit(id + ":" + variation + ":gaze", 0x56789ab);
        double u5 = hashUnit(id + ":" + variation + ":dur", 0x6789abc);
        return new VariationParams(0.88 + 0.24 * u0, 0.90 + 0.20 * u1, (u2 * 2 - 1) * 0.18,
                (u3 * 2 - 1) * 0.15, (u4 * 2 - 1) * 0.12, 0.92 + 0.16 * u5, variation);
    }

    public static ActionProfile actionProfile(String actionId, Action53Bridge.ActionDef def, VariationParams params) {
        double hold;
        if (List.of("nod", "blink").contains(actionId)) hold = 0.42;
        else if (List.of("startled", "surprise", "realization", "pet", "ticklish").contains(actionId)) hold = 0.60;
        else if (List.of("laugh_hard", "victory_comeback", "victory_double_jump", "cry", "dance", "dance_excited",
                "laugh_shoulder").contains(actionId)) hold = 1.65;
        else if (List.of("moved", "emotional_silence", "sad", "sad_extra", "book_react", "book_sad").contains(actionId)) hold = 1.45;
        else hold = 0.70 + 0.45 * (def == null ? 0.8 : def.power());
        double attack = 0.13 * params.timeScale();
        double release = 0.36 * params.timeScale();
        double afterglowSec = 0.75 * params.timeScale();
        double holdScaled = hold * params.durationScale() * params.timeScale();
        return new ActionProfile(attack, holdScaled, release, afterglowSec, attack + holdScaled + release);
    }
}
