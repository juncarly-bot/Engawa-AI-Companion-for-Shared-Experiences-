package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/** Small, bounded, non-looping expression sequences from a user-supplied pack. */
final class AnimationSpec {
    private static final Set<String> EVENTS = Set.of("pet", "funny", "win", "surprise", "sad", "interesting", "sleep", "music", "celebrate", "glance", "nod", "loss", "focus", "tea", "read", "rest");
    record Frame(String expression, int milliseconds) {}
    final List<Frame> frames;
    final int duration;
    private AnimationSpec(List<Frame> frames, int duration) { this.frames = frames; this.duration = duration; }

    static void validate(JSONObject manifest) throws Exception {
        JSONObject animations = manifest.optJSONObject("animations");
        if (manifest.has("animations") && animations == null) throw new IllegalArgumentException("animations の形式が不正です");
        if (animations == null) return;
        for (var keys = animations.keys(); keys.hasNext();) {
            String key = keys.next();
            if (!EVENTS.contains(key)) throw new IllegalArgumentException("未対応のアニメーションです");
            parse(manifest, key);
        }
    }

    static AnimationSpec parse(JSONObject manifest, String event) throws Exception {
        JSONObject animations = manifest.optJSONObject("animations");
        if (animations == null || !animations.has(event)) return null;
        JSONArray sequence = animations.getJSONArray(event);
        if (sequence.length() < 1 || sequence.length() > 16) throw new IllegalArgumentException("フレーム数が不正です");
        JSONObject expressions = manifest.getJSONObject("expressions");
        List<Frame> frames = new ArrayList<>();
        int duration = 0;
        for (int i = 0; i < sequence.length(); i++) {
            JSONObject frame = sequence.getJSONObject(i);
            String expression = frame.getString("expression");
            Object ms = frame.get("ms");
            if (!CharacterPack.isExpression(expression) || !expressions.has(expression)
                    || !(ms instanceof Integer) || (int) ms < 100 || (int) ms > 2000)
                throw new IllegalArgumentException("フレームが不正です");
            duration += (int) ms;
            if (duration > 10000) throw new IllegalArgumentException("アニメーションが長すぎます");
            frames.add(new Frame(expression, (int) ms));
        }
        return new AnimationSpec(List.copyOf(frames), duration);
    }

    String frameAt(long elapsed) {
        if (elapsed < 0 || elapsed >= duration) return null;
        for (Frame frame : frames) {
            if (elapsed < frame.milliseconds()) return frame.expression();
            elapsed -= frame.milliseconds();
        }
        return null;
    }
}
