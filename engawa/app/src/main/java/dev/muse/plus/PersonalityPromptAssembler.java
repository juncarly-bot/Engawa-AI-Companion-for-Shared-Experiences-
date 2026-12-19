package dev.muse.plus;

import android.content.Context;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import org.json.JSONObject;

/**
 * Phase 10: assembles the split prompt library (base persona + one mode module + output contract) from
 * assets/personality/prompts. The base persona is always byte 0 so provider prefix caching stays stable; mode
 * modules add viewing/reading/study/game/chat rules (anti-sycophancy, concrete reactions, no empty praise).
 */
final class PersonalityPromptAssembler {
    private static final ConcurrentHashMap<String, JSONObject> CACHE = new ConcurrentHashMap<>();

    private PersonalityPromptAssembler() {}

    static JSONObject module(Context context, String name) {
        String key = name == null ? "base_persona" : name;
        JSONObject cached = CACHE.get(key);
        if (cached != null) return cached;
        try (InputStream in = context.getAssets().open("personality/prompts/" + key + ".json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            JSONObject parsed = new JSONObject(out.toString(StandardCharsets.UTF_8.name()));
            CACHE.put(key, parsed);
            return parsed;
        } catch (Exception unavailable) {
            return null;
        }
    }

    static String bind(String text, CharacterProfile profile) {
        if (text == null) return "";
        CharacterProfile p = profile == null ? CharacterProfile.ITAKO : profile;
        return text.replace("{{character_name}}", p.name()).replace("{{character_personality}}", p.personality())
                .replace("{{voice_style}}", p.voiceStyle()).replace("{{interests}}", p.interests());
    }

    static String baseSystem(Context context, CharacterProfile profile) {
        JSONObject base = module(context, "base_persona");
        return base == null ? "" : bind(base.optString("text", ""), profile);
    }

    /** Plain-text chat prompt: base persona + chat rules (no JSON output contract, so the chat panel stays natural). */
    static String chatSystem(Context context, CharacterProfile profile) {
        JSONObject mod = module(context, "chat");
        String base = baseSystem(context, profile);
        if (mod == null) return base;
        String rules = bind(mod.optString("text", ""), profile);
        return base + (rules.isBlank() ? "" : "\n\n" + rules);
    }

    /** Full system prompt for chat / co_viewing / game / reading / study. */
    static String system(Context context, CharacterProfile profile, String mode) {
        String m = mode == null || mode.isBlank() ? "chat" : mode;
        JSONObject mod = module(context, m);
        String base = baseSystem(context, profile);
        if (mod == null) return base;
        StringBuilder b = new StringBuilder(base);
        if (b.length() > 0) b.append("\n\n");
        b.append(bind(mod.optString("text", ""), profile));
        String output = mod.optString("output", "");
        if (!output.isBlank()) b.append("\n出力形式: ").append(output);
        return b.toString();
    }

    /** Autonomy think() system prompt: base persona + co_viewing mode rules, leaving the JSON schema at the end. */
    static String thinkSystem(Context context, CharacterProfile profile, String activity) {
        String mode = switch (activity == null ? "" : activity) {
            case "ゲーム" -> "game";
            case "読書" -> "reading";
            case "勉強" -> "study";
            default -> "co_viewing";
        };
        JSONObject mod = module(context, mode);
        String base = baseSystem(context, profile);
        String rules = mod == null ? "" : bind(mod.optString("text", ""), profile);
        return base + (rules.isBlank() ? "" : "\n\n" + rules);
    }

    static int maxTokens(Context context, String mode) {
        JSONObject mod = module(context, mode == null || mode.isBlank() ? "chat" : mode);
        int value = mod == null ? 300 : mod.optInt("max_tokens", 300);
        return Math.max(120, Math.min(800, value));
    }

    static String modeForTask(String task, String activity) {
        if ("chat".equals(task)) return "chat";
        if ("reflect".equals(task)) return "memory_update";
        return switch (activity == null ? "" : activity) {
            case "ゲーム" -> "game";
            case "読書" -> "reading";
            case "勉強" -> "study";
            default -> "co_viewing";
        };
    }
}
