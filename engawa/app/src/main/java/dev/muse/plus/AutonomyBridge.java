package dev.muse.plus;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/**
 * Android-free glue between the overlay and the v3 engine: what the device observed becomes a research-style tick,
 * sessions are derived from app, work and pauses, the model context is serialised like Python's
 * json.dumps(sort_keys=True, separators=(",", ":"), ensure_ascii=False), and model replies are parsed defensively.
 */
final class AutonomyBridge {
    /** One moment as observed on the device. Screen text is the permitted OCR/accessibility text; nothing is stored raw. */
    record Observation(long wallMs, int hour, String app, String work, String activity, String screenText, String subtitle,
                       long frameHash, List<AutonomyTypes.AudioEvent> audio, String userText, boolean userSpeaking,
                       boolean mediaDialogue, boolean tense, boolean permitted, List<String> entities, String openQuestion,
                       int storyPos, String resolvedQuestion, List<AutonomyTypes.Evidence> evidence,
                       PerceptionPacket.Packet packet) {
        /** Without the story memory (Phase 8 Stage 1 inputs only). */
        Observation(long wallMs, int hour, String app, String work, String activity, String screenText, String subtitle,
                    long frameHash, List<AutonomyTypes.AudioEvent> audio, String userText, boolean userSpeaking,
                    boolean mediaDialogue, boolean tense, boolean permitted, List<String> entities, String openQuestion) {
            this(wallMs, hour, app, work, activity, screenText, subtitle, frameHash, audio, userText, userSpeaking, mediaDialogue,
                    tense, permitted, entities, openQuestion, -1, "", List.of(), null);
        }

        /** The same moment with what NarrativeLink derived from the story memory (position, questions, evidence). */
        Observation withStory(NarrativeLink.Frame f) {
            if (f == null || f == NarrativeLink.Frame.NONE) return this;
            var names = new java.util.ArrayList<>(entities);
            for (String p : f.people()) if (!names.contains(p)) names.add(p);
            return new Observation(wallMs, hour, app, work, activity, screenText, subtitle, frameHash, audio, userText, userSpeaking,
                    mediaDialogue, tense, permitted, distinct(names, 4), f.openQuestion().isEmpty() ? openQuestion : f.openQuestion(),
                    f.storyPos(), f.resolvedQuestion(), f.evidence(), packet);
        }

        /** The same moment with its PerceptionPacket v1 (observed facts vs uncertain hypotheses, conflict abstention). */
        Observation withPacket(PerceptionPacket.Packet p) {
            if (p == null) return this;
            return new Observation(wallMs, hour, app, work, activity, screenText, subtitle, frameHash, audio, userText, userSpeaking,
                    mediaDialogue, tense, permitted, entities, openQuestion, storyPos, resolvedQuestion, evidence, p);
        }
    }

    /** A viewing session continues while the app and work stay the same and the gap stays below the limit. */
    static final class Sessions {
        static final long GAP_MS = 30 * 60_000L;
        String app = "", work = "", id = "";
        long last = Long.MIN_VALUE;
        String at(String app, String work, long wallMs) {
            if (id.isEmpty() || !app.equals(this.app) || !work.equals(this.work) || wallMs - last > GAP_MS) {
                this.app = app; this.work = work;
                id = app + "|" + work + "|" + Long.toString(wallMs / 60_000L, 36);
            }
            last = Math.max(last, wallMs);
            return id;
        }
    }

    static String hex(long hash) { return hash == 0 ? "" : String.format(Locale.ROOT, "%016x", hash); }

    /** Device activity names (Rules.activityMode) are the research ones; anything else is 自動. */
    static String activity(String value) {
        return switch (value == null ? "" : value) {
            case "動画", "ゲーム", "読書", "勉強", "音楽", "雑談" -> value;
            default -> "自動";
        };
    }

    static AutonomyTypes.Tick tick(Observation o, String session, double tSec, int seq) {
        // PerceptionPacket v1 feeds the frame's motionScore (Phase 8 hardcoded 0.0); no packet keeps the old values.
        var packet = o.packet();
        double motion = packet == null ? 0.0 : packet.visual().laplacianMotionVar();
        var frame = o.frameHash() == 0 ? null : new AutonomyTypes.Frame(hex(o.frameHash()), "", .5, motion);
        return new AutonomyTypes.Tick("dev_" + seq, session, (int) Math.floorDiv(o.wallMs(), 86_400_000L), tSec, o.hour(),
                o.app(), activity(o.activity()), o.work(), o.storyPos(), withoutPlayerClock(o.subtitle()), withoutPlayerClock(o.screenText()),
                frame, o.audio(), o.userText(),
                o.userSpeaking(), null, null, "", false, o.mediaDialogue(), o.tense(), o.permitted(), !o.permitted(),
                o.entities(), List.of(), o.openQuestion(), o.resolvedQuestion(), o.evidence());
    }

    private static final java.util.regex.Pattern PLAYER_CLOCK =
            java.util.regex.Pattern.compile("\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*/\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*");

    /**
     * The player's "04:20 / 24:00" is not part of the scene. Research ticks carry no clock; on the device it ended up in
     * memories and in remarks quoting them (Qwen3.5 4B, tools/eval/phase8 sessions). The story position goes separately.
     */
    static String withoutPlayerClock(String text) {
        return text == null || text.isEmpty() ? "" : PLAYER_CLOCK.matcher(text).replaceAll(" ").strip();
    }

    /** Python json.dumps(obj, ensure_ascii=False, separators=(",", ":"), sort_keys=True). */
    static String canonical(Object value) {
        StringBuilder out = new StringBuilder();
        write(out, value);
        return out.toString();
    }

    private static void write(StringBuilder out, Object v) {
        if (v == null || v == JSONObject.NULL) out.append("null");
        else if (v instanceof JSONObject o) {
            TreeSet<String> keys = new TreeSet<>(AutonomyText.CODE_POINT_ORDER);
            for (Iterator<String> it = o.keys(); it.hasNext(); ) keys.add(it.next());
            out.append('{');
            boolean first = true;
            for (String k : keys) {
                if (!first) out.append(',');
                first = false;
                string(out, k);
                out.append(':');
                write(out, o.opt(k));
            }
            out.append('}');
        } else if (v instanceof JSONArray a) {
            out.append('[');
            for (int i = 0; i < a.length(); i++) { if (i > 0) out.append(','); write(out, a.opt(i)); }
            out.append(']');
        } else if (v instanceof Boolean b) out.append(b ? "true" : "false");
        else if (v instanceof Double || v instanceof Float) {
            double d = ((Number) v).doubleValue();
            out.append(Double.isFinite(d) ? (d == Math.rint(d) && Math.abs(d) < 1e15 ? String.format(Locale.ROOT, "%.1f", d) : Double.toString(d)) : "null");
        } else if (v instanceof Number n) out.append(n.longValue());
        else string(out, String.valueOf(v));
    }

    private static void string(StringBuilder out, String s) {
        out.append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                case '\b' -> out.append("\\b");
                case '\f' -> out.append("\\f");
                default -> {
                    if (ch < 0x20) out.append(String.format(Locale.ROOT, "\\u%04x", (int) ch));
                    else out.append(ch);
                }
            }
        }
        out.append('"');
    }

    /** research extract_json_object: drops think tags and code fences, then the outermost object. Null when none. */
    static JSONObject parse(String raw) {
        if (raw == null) return null;
        String cleaned = raw.replaceAll("(?is)<(think|analysis)>.*?(?:</\\1>|\\z)", "").strip();
        if (cleaned.startsWith("```")) {
            String[] lines = cleaned.split("\n", -1);
            if (lines.length >= 3) cleaned = String.join("\n", java.util.Arrays.copyOfRange(lines, 1, lines.length - 1)).strip();
        }
        try { return new JSONObject(cleaned); } catch (JSONException notWhole) {
            int start = cleaned.indexOf('{'), end = cleaned.lastIndexOf('}');
            if (start >= 0 && end > start) {
                try { return new JSONObject(cleaned.substring(start, end + 1)); } catch (JSONException broken) { return null; }
            }
            return null;
        }
    }

    /** A spoken line from the model must stay short and free of markup before it reaches a bubble. */
    static String speakable(String text) {
        String t = text == null ? "" : text.replaceAll("[\\r\\n]+", " ").strip();
        return AutonomyText.head(t, 120);
    }

    /** Mood events understood by {@link Mood#event}. */
    static String moodEvent(String emotion) {
        return switch (emotion == null ? "" : emotion) {
            case "happy", "win", "joy" -> "win";
            case "curious", "interesting" -> "interesting";
            case "surprise", "sad", "funny", "moved", "angry", "scared", "frustrated", "worry", "disappointed", "shy", "relief" -> emotion;
            case "tense" -> "worry";
            default -> "";
        };
    }

    /** The nearest gesture cue of {@link BodyMotion} for packs without the expansion clips. */
    static String gestureCue(String animation) {
        return switch (animation == null ? "" : animation) {
            case "victory", "victory_comeback", "victory_double_jump", "win" -> "win";
            case "clap" -> "win";
            case "laugh", "laugh_hard", "laugh_shoulder" -> "funny";
            case "surprise", "startled" -> "surprise";
            case "sad", "cry", "book_sad", "emotional_silence" -> "sad";
            case "moved" -> "moved";
            case "angry", "angry_big" -> "angry";
            case "scared_watch", "hide_peek", "trembling" -> "scared";
            case "nervous", "tense" -> "tense";
            case "frustrated", "lose", "head_shake" -> "frustrated";
            case "curious_lean", "interesting", "book_react", "explain", "realization", "debate" -> "interesting";
            case "nod" -> "nod";
            case "look_around" -> "glance";
            case "head_bob", "dance", "dance_excited", "music" -> "music";
            case "pet_shy" -> "shy";
            default -> "";
        };
    }

    static List<String> distinct(List<String> values, int limit) {
        List<String> out = new ArrayList<>();
        for (String v : values) if (!v.isBlank() && !out.contains(v) && out.size() < limit) out.add(v);
        return out;
    }

    private AutonomyBridge() {}
}
