package dev.engawa.anim;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Preserves all 53 legacy action IDs (54 definitions from Stage 2 registration.csv).
 * Frontal-safe actions drive CharacterRigState continuously; occluded/profile/edge-contact
 * actions signal PASSTHROUGH_ORIGINAL so existing Android poses remain intact.
 */
public final class Action53Bridge {
    public enum Mode { RIG_CONTINUOUS, PASSTHROUGH_ORIGINAL }

    public record ActionDef(
        String id, String pack, Mode mode,
        String emotion, double power,
        double sway, double bob, double tilt, double turn, double nod, double ear
    ) {}

    public static final Map<String, ActionDef> ACTIONS;
    /** The 53 unique legacy animation IDs represented by the 54 definitions (excludes the extra sad alias). */
    public static final List<String> LEGACY_53_IDS;
    static {
        Map<String, ActionDef> m = new LinkedHashMap<>();
        add(m, "pet", "base", Mode.RIG_CONTINUOUS, "blush", 0.9, 0, -3, 4, 0, 0, 0.7);
        add(m, "win", "base", Mode.RIG_CONTINUOUS, "excited", 1.0, 3, -8, 0, 0, 0, 0.9);
        add(m, "surprise", "base", Mode.RIG_CONTINUOUS, "surprise", 1.0, 0, -7, 0, 0, -5, 1.0);
        add(m, "sad", "base", Mode.RIG_CONTINUOUS, "sad", 0.85, 0, 0, -3, 0, 6, -0.7);
        add(m, "interesting", "base", Mode.RIG_CONTINUOUS, "curious", 0.95, 0, 0, 5, 4, 0, 0.6);
        add(m, "sleep", "base", Mode.RIG_CONTINUOUS, "sleep", 1.0, 0, 3, 0, 0, 7, -0.5);
        add(m, "tea", "base", Mode.PASSTHROUGH_ORIGINAL, "relaxed", 0.8, 0, 1, 0, 0, 0, 0.2);
        add(m, "read", "base", Mode.PASSTHROUGH_ORIGINAL, "focus", 0.85, 0, 0, 0, 0, 5, 0.1);
        add(m, "rest", "base", Mode.RIG_CONTINUOUS, "relaxed", 0.9, 0, 2, 0, 0, 0, -0.2);
        add(m, "laugh", "base", Mode.RIG_CONTINUOUS, "laugh", 1.0, 2, -5, 0, 0, 0, 0.6);
        add(m, "music", "base", Mode.RIG_CONTINUOUS, "happy", 0.85, 6, 0, 4, 0, 0, 0.5);
        add(m, "tense", "base", Mode.RIG_CONTINUOUS, "serious", 0.9, 0, -2, 0, 0, 0, 0.4);
        add(m, "lose", "base", Mode.RIG_CONTINUOUS, "sad", 0.95, 0, 4, 0, 0, 8, -0.8);
        add(m, "walk", "base", Mode.PASSTHROUGH_ORIGINAL, "idle", 0.5, 8, -4, 0, 0, 0, 0.3);
        add(m, "stretch", "base", Mode.RIG_CONTINUOUS, "relaxed", 0.8, 0, -9, -3, 0, 0, 0.4);
        add(m, "idle_alive", "base", Mode.RIG_CONTINUOUS, "idle", 1.0, 1.5, 0, 0, 0, 0, 0.1);
        add(m, "victory", "extra", Mode.RIG_CONTINUOUS, "excited", 1.0, 0, -9, 0, 0, 0, 0.9);
        add(m, "victory_comeback", "extra", Mode.RIG_CONTINUOUS, "laugh_big", 1.0, 0, -10, 5, 0, 0, 1.0);
        add(m, "victory_double_jump", "extra", Mode.RIG_CONTINUOUS, "excited", 1.0, 0, -12, 0, 0, 0, 1.0);
        add(m, "laugh_shoulder", "extra", Mode.RIG_CONTINUOUS, "laugh", 0.95, 3, -4, 0, 0, 0, 0.5);
        add(m, "laugh_hard", "extra", Mode.RIG_CONTINUOUS, "laugh_big", 1.0, 0, -6, -4, 0, 0, 0.7);
        add(m, "angry", "extra", Mode.RIG_CONTINUOUS, "angry", 0.95, -2, 0, 0, 0, -3, -0.9);
        add(m, "angry_big", "extra", Mode.RIG_CONTINUOUS, "angry", 1.0, 0, -5, 0, 0, -5, -1.0);
        add(m, "frustrated", "extra", Mode.RIG_CONTINUOUS, "pout", 0.95, 0, 0, -4, -5, 0, -0.6);
        add(m, "head_shake", "extra", Mode.RIG_CONTINUOUS, "confused", 0.85, 3, 0, 0, 9, 0, -0.3);
        add(m, "sad_extra", "extra", Mode.PASSTHROUGH_ORIGINAL, "sad", 1.0, 0, 0, 0, 0, 7, -0.8);
        add(m, "cry", "extra", Mode.RIG_CONTINUOUS, "cry", 1.0, 0, 3, 0, 0, 6, -0.9);
        add(m, "moved", "extra", Mode.RIG_CONTINUOUS, "tear", 0.9, 0, 0, 2, 0, 2, 0.2);
        add(m, "emotional_silence", "extra", Mode.RIG_CONTINUOUS, "relaxed", 0.75, 0, 0, 0, 0, 2, -0.1);
        add(m, "startled", "extra", Mode.RIG_CONTINUOUS, "surprise", 1.0, 0, -9, 0, -4, 0, 1.0);
        add(m, "scared_watch", "extra", Mode.PASSTHROUGH_ORIGINAL, "worry", 0.95, 0, 3, -3, 0, 0, -0.7);
        add(m, "hide_peek", "extra", Mode.PASSTHROUGH_ORIGINAL, "shy", 0.9, -10, 0, 0, 0, 0, 0.4);
        add(m, "trembling", "extra", Mode.RIG_CONTINUOUS, "worry", 1.0, 2, 2, 0, 0, 0, -0.8);
        add(m, "nervous", "extra", Mode.RIG_CONTINUOUS, "worry", 0.8, 0, 0, 0, -4, 0, -0.4);
        add(m, "curious_lean", "extra", Mode.RIG_CONTINUOUS, "curious", 1.0, 0, -3, 6, 5, 0, 0.8);
        add(m, "realization", "extra", Mode.RIG_CONTINUOUS, "surprise_mild", 0.95, 0, -5, 0, 0, -3, 0.9);
        add(m, "explain", "extra", Mode.RIG_CONTINUOUS, "talk_large", 0.85, 0, 0, 3, 3, 0, 0.4);
        add(m, "debate", "extra", Mode.PASSTHROUGH_ORIGINAL, "serious", 0.9, 0, 0, 0, 6, 0, 0.3);
        add(m, "nod", "extra", Mode.RIG_CONTINUOUS, "happy", 0.7, 0, 0, 0, 0, 8, 0.3);
        add(m, "book_react", "extra", Mode.PASSTHROUGH_ORIGINAL, "curious", 0.85, 0, 0, 0, 0, 4, 0.4);
        add(m, "book_sad", "extra", Mode.PASSTHROUGH_ORIGINAL, "sad", 0.85, 0, 0, 0, 0, 6, -0.6);
        add(m, "dance", "extra", Mode.RIG_CONTINUOUS, "happy", 0.95, 8, -5, 5, 0, 0, 0.7);
        add(m, "dance_excited", "extra", Mode.RIG_CONTINUOUS, "excited", 1.0, 10, -8, 6, 0, 0, 0.9);
        add(m, "music_end", "extra", Mode.RIG_CONTINUOUS, "relaxed", 0.85, 0, 0, 0, 0, 3, 0.1);
        add(m, "head_bob", "extra", Mode.RIG_CONTINUOUS, "happy", 0.8, 0, -2, 0, 0, 5, 0.4);
        add(m, "walk_left", "extra", Mode.PASSTHROUGH_ORIGINAL, "idle", 0.6, -8, -3, 0, 0, 0, 0.2);
        add(m, "sit_down", "extra", Mode.RIG_CONTINUOUS, "relaxed", 0.8, 0, 8, 0, 0, 0, 0.0);
        add(m, "stand_up", "extra", Mode.RIG_CONTINUOUS, "idle", 0.8, 0, -8, 0, 0, 0, 0.3);
        add(m, "look_around", "extra", Mode.RIG_CONTINUOUS, "curious", 0.85, 0, 0, 3, 10, 0, 0.6);
        add(m, "tea_hot", "extra", Mode.PASSTHROUGH_ORIGINAL, "surprise_mild", 0.9, 0, -4, 0, 0, 0, 0.7);
        add(m, "pet_shy", "extra", Mode.RIG_CONTINUOUS, "shy", 1.0, 0, 0, -5, -5, 0, 0.5);
        add(m, "ticklish", "extra", Mode.RIG_CONTINUOUS, "laugh", 0.95, 6, -4, 6, 0, 0, 0.8);
        add(m, "lifted", "extra", Mode.PASSTHROUGH_ORIGINAL, "surprise", 0.9, 0, -10, 0, 0, 0, 0.9);
        add(m, "clap", "extra", Mode.RIG_CONTINUOUS, "happy", 0.95, 2, -4, 0, 0, 0, 0.6);
        ACTIONS = Collections.unmodifiableMap(m);
        java.util.List<String> ids = new java.util.ArrayList<>();
        for (String key : m.keySet()) if (!"sad_extra".equals(key)) ids.add(key);
        LEGACY_53_IDS = Collections.unmodifiableList(ids);
    }

    public static List<String> legacy53Ids() { return LEGACY_53_IDS; }

    private static void add(Map<String, ActionDef> m, String id, String pack, Mode mode,
                            String emotion, double power,
                            double sway, double bob, double tilt, double turn, double nod, double ear) {
        m.put(id, new ActionDef(id, pack, mode, emotion, power, sway, bob, tilt, turn, nod, ear));
    }

    public static ActionDef apply(String actionId, CharacterRigState rig) {
        ActionDef def = ACTIONS.get(actionId);
        if (def == null) return null;
        rig.setEmotion(def.emotion(), def.power());
        rig.bodySwayX.target = def.sway();
        rig.bodyBobY.target = def.bob();
        rig.bodyTilt.target = def.tilt();
        rig.headTurnX.target = def.turn();
        rig.headNodY.target = def.nod();
        rig.earMood.target = def.ear();
        rig.earTwitch = 1.0;
        return def;
    }
}
