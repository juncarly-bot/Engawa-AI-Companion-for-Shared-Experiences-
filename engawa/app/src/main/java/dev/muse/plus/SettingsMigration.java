package dev.muse.plus;

import android.content.SharedPreferences;
import java.util.Map;

/**
 * Safe settings consolidation, preset mapping, and privacy-preserving migration.
 *
 * Guarantees:
 * - Never enables any privacy-sensitive flag (observe, shareContext, audioContext, observeVision,
 *   speechCloud, tools, saveProactive, yamnet, playbackWords) that was previously disabled.
 * - Preserves all existing user privacy selections, offline mode, diary/lifeSupport settings,
 *   and custom voice/bubble/body reaction settings.
 * - Maps legacy multi-knob reaction settings into four intuitive presets while keeping
 *   the formally adopted independent voice/bubble/body controls accessible under "custom".
 */
final class SettingsMigration {
    static final int CURRENT_VERSION = 3;
    /** Set when a user of the retired on-device LLM was moved to the device-only mode; cleared once they decide about the files. */
    static final String KEY_RETIRED_MODEL = "retiredLocalModel";
    static final String KEY_VERSION = "settingsSchemaVersion";
    static final String KEY_PRESET = "reactionPreset";

    static final String PRESET_QUIET = "quiet";
    static final String PRESET_BALANCED = "balanced";
    static final String PRESET_LIVELY = "lively";
    static final String PRESET_CUSTOM = "custom";

    record PresetValues(
            String talkStyle,
            int frequency,
            int bubbleGapSeconds,
            int voiceGapSeconds,
            int gestureRate,
            int gestureAmplitude,
            int expressionStrength,
            boolean preferSilent
    ) {}

    static final Map<String, PresetValues> PRESETS = Map.of(
            PRESET_QUIET, new PresetValues("calm", 20, 180, 480, 40, 60, 50, true),
            PRESET_BALANCED, new PresetValues("lively", 48, 90, 240, 72, 75, 65, false),
            PRESET_LIVELY, new PresetValues("lively", 76, 40, 120, 92, 85, 80, false)
    );

    /**
     * Pure inference of the closest preset from existing preference values (used both on migration
     * and in JVM tests without Android dependencies).
     */
    static String inferPreset(String talkStyle, int frequency, int bubbleGapSeconds, int voiceGapSeconds, int gestureRate) {
        if ("calm".equals(talkStyle) || frequency <= 28) return PRESET_QUIET;
        if (frequency >= 65 && bubbleGapSeconds <= 55) return PRESET_LIVELY;
        // Detect if the user had explicitly customized the independent voice/bubble/body gaps
        boolean defaultLively = (frequency == 45 && bubbleGapSeconds == 35 && voiceGapSeconds == 90 && gestureRate == 75);
        boolean defaultBalanced = (frequency == 48 && bubbleGapSeconds == 90 && voiceGapSeconds == 240 && gestureRate == 72);
        if (defaultLively || defaultBalanced) return PRESET_BALANCED;
        if (bubbleGapSeconds != 90 && bubbleGapSeconds != 35 && bubbleGapSeconds != 40 && bubbleGapSeconds != 180) {
            return PRESET_CUSTOM;
        }
        return PRESET_BALANCED;
    }

    /**
     * One-time idempotent migration. Preserves every privacy flag and existing data,
     * converts legacy voiceInterval to voiceGapSeconds, and records an initial preset
     * without silently increasing cloud API usage or enabling observation/sharing.
     */
    static void migrate(SharedPreferences prefs) {
        if (prefs == null) return;
        // Only a pristine installation. Never reinterpret a returning user’s choices.
        if (prefs.getAll().isEmpty()) applyPreset(prefs, PRESET_LIVELY);
        SharedPreferences.Editor edit = prefs.edit();
        boolean changed = false;

        // Legacy voiceInterval (minutes) -> voiceGapSeconds (seconds)
        if (prefs.contains("voiceInterval") && !prefs.contains("voiceGapSeconds")) {
            int mins = prefs.getInt("voiceInterval", 4);
            edit.putInt("voiceGapSeconds", Math.max(20, Math.min(3600, mins * 60)));
            changed = true;
        }

        int version = prefs.getInt(KEY_VERSION, 0);
        if (version < CURRENT_VERSION) {
            if (!prefs.contains(KEY_PRESET)) {
                String style = prefs.getString("talkStyle", "lively");
                int freq = prefs.getInt("frequency", 45);
                int bubbleGap = prefs.getInt("bubbleGapSeconds", 90);
                int voiceGap = prefs.getInt("voiceGapSeconds", 240);
                int gesture = prefs.getInt("gestureRate", 75);
                String inferred = inferPreset(style, freq, bubbleGap, voiceGap, gesture);
                edit.putString(KEY_PRESET, inferred);
            }
            // Safe automated defaults ONLY for keys the user has never explicitly set;
            // never turn on any privacy/network/capture switch.
            if (!prefs.contains("observeSeconds")) edit.putInt("observeSeconds", 45);
            if (!prefs.contains("observeCallsPerHour")) edit.putInt("observeCallsPerHour", 40);
            if (!prefs.contains("moodMinutes")) edit.putInt("moodMinutes", 30);
            if (!prefs.contains("bubbleSeconds")) edit.putInt("bubbleSeconds", 18);
            if (!prefs.contains("bubbleText")) edit.putInt("bubbleText", 14);
            if (!prefs.contains("characterSize")) edit.putInt("characterSize", 112);
            if (!prefs.contains("characterOpacity")) edit.putInt("characterOpacity", 100);
            if (!prefs.contains("lifeFrequency")) edit.putInt("lifeFrequency", 50);

            edit.putInt(KEY_VERSION, CURRENT_VERSION);
            changed = true;
        }
        // v3 (0.6): the on-device LLM is retired. Its users move to the device-only mode, which sends nothing;
        // DeepSeek is never enabled here. Downloaded weights stay until the user confirms deletion.
        // The obsolete keys (embeddedModel, embeddedVision, deepseekLocalVision, ...) are left untouched and unused.
        // Checked independently of the version so that an install already at v3 can never keep the retired mode.
        if ("embedded".equals(prefs.getString("mode", ""))) {
            edit.putString("mode", "device").putBoolean(KEY_RETIRED_MODEL, true);
            changed = true;
        }

        if (changed) edit.apply();
    }

    /**
     * Applies one of the 4 reaction presets. Selecting "custom" leaves the user's independent
     * voice / bubble / body sliders untouched so they can fine-tune them.
     */
    static void applyPreset(SharedPreferences prefs, String preset) {
        if (prefs == null) return;
        SharedPreferences.Editor edit = prefs.edit().putString(KEY_PRESET, preset);
        PresetValues v = PRESETS.get(preset);
        if (v != null) {
            edit.putString("talkStyle", v.talkStyle())
                .putInt("frequency", v.frequency())
                .putInt("bubbleGapSeconds", v.bubbleGapSeconds())
                .putInt("voiceGapSeconds", v.voiceGapSeconds())
                .putInt("gestureRate", v.gestureRate())
                .putInt("gestureAmplitude", v.gestureAmplitude())
                .putInt("expressionStrength", v.expressionStrength())
                .putBoolean("preferSilent", v.preferSilent());
            if (PRESET_QUIET.equals(preset)) {
                // Quiet mode turns proactive voice off (never turns it on without user consent!)
                edit.putBoolean("speakProactive", false);
            }
        }
        edit.apply();
    }

    static String presetLabel(String preset) {
        return switch (preset == null ? PRESET_BALANCED : preset) {
            case PRESET_QUIET -> "静かに過ごす";
            case PRESET_LIVELY -> "にぎやかに過ごす";
            case PRESET_CUSTOM -> "自分で調整する";
            default -> "ほどよくおしゃべり";
        };
    }

    /** Human-readable bedtime label for 21..28 (e.g. 24 -> "深夜 0:00", 26 -> "深夜 2:00"). */
    static String formatBedHour(int bedHour) {
        int clamped = Math.max(21, Math.min(28, bedHour));
        if (clamped < 24) return "夜 " + clamped + ":00";
        return "深夜 " + (clamped - 24) + ":00";
    }
}
