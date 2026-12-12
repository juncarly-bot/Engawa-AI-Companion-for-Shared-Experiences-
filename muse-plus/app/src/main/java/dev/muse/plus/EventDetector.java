package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Stage 1 of the observation pipeline: turns consecutive frames and audio cues into typed events
 * without any model call. Generic across apps; it only knows a short list of outcome words.
 */
final class EventDetector {
    static final List<String> OUTCOME_WORDS = List.of("勝利", "敗北", "優勝", "ゲームオーバー", "ステージクリア", "クリア",
            "新記録", "レベルアップ", "引き分け", "victory", "defeat", "game over", "you win", "you lose",
            "stage clear", "level up", "new record", "mission complete", "k.o.");
    // Clock-like values (12:34, 1.5) change constantly in players, so only free-standing integers count.
    private static final Pattern NUMBER = Pattern.compile("(?<![0-9:：.,])[0-9]{1,8}(?![0-9:：.,%])");
    static final long DWELL_MS = 10 * 60 * 1000L;

    private String app = "";
    private String text = "";
    private long hash;
    private boolean hasFrame;
    private long lastChangeAt;
    private boolean dwellReported;

    void reset() { app = ""; text = ""; hash = 0; hasFrame = false; lastChangeAt = 0; dwellReported = false; }

    List<SceneEvent> frame(long at, String nextApp, String rawText, long nextHash) {
        List<SceneEvent> events = new ArrayList<>();
        String value = normalize(rawText);
        if (nextApp == null || nextApp.isBlank()) return events;
        if (!nextApp.equals(app) || !hasFrame) {
            events.add(new SceneEvent(at, SceneEvent.Kind.APP_ENTER, "許可アプリを表示", 40, 100, true, Integer.toHexString(value.hashCode())));
            outcomes(at, "", value, events);
            if (value.length() >= 400) events.add(dense(at));
            app = nextApp; text = value; hash = nextHash; hasFrame = true; lastChangeAt = at; dwellReported = false;
            return events;
        }
        int bits = Long.bitCount(hash ^ nextHash);
        // Content keys make a revisited frame (A → B → A) count as already seen.
        String visualKey = Long.toHexString(nextHash);
        if (bits >= 20) events.add(new SceneEvent(at, SceneEvent.Kind.SCENE_CHANGE, "見た目が大きく変化", 45, 100, true, visualKey));
        else if (bits >= 8) events.add(new SceneEvent(at, SceneEvent.Kind.SCENE_CHANGE, "見た目が部分的に変化", 25, 100, true, visualKey));
        if (!value.equals(text)) {
            double similarity = similarity(text, value);
            String numbers = numberChange(text, value);
            String textKey = Integer.toHexString(value.hashCode());
            if (!numbers.isEmpty()) events.add(new SceneEvent(at, SceneEvent.Kind.NUMBER_CHANGE, numbers, 30, 100, true, textKey));
            else if (similarity < .5) events.add(new SceneEvent(at, SceneEvent.Kind.TEXT_CHANGE, "画面文字が大きく変化", 40, 100, true, textKey));
            else events.add(new SceneEvent(at, SceneEvent.Kind.TEXT_CHANGE, "画面文字が少し変化", 10, 100, true, textKey));
            outcomes(at, text, value, events);
            if (value.length() >= 400 && similarity < .8) events.add(dense(at));
        }
        if (events.isEmpty()) {
            if (!dwellReported && at - lastChangeAt >= DWELL_MS) {
                dwellReported = true;
                events.add(new SceneEvent(at, SceneEvent.Kind.LONG_DWELL, "同じ画面が10分以上継続", 20, 100, true));
            } else events.add(new SceneEvent(at, SceneEvent.Kind.STATIC, "画面に変化なし", 0, 100, true));
        } else {
            lastChangeAt = at;
            dwellReported = false;
        }
        text = value;
        hash = nextHash;
        return events;
    }

    List<SceneEvent> sound(long at, String label, boolean busy, boolean salient) {
        List<SceneEvent> events = new ArrayList<>();
        String value = label == null ? "" : label.strip();
        if (salient) events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_SPIKE, "再生音の音量が急増", 45, 100, true));
        else if (value.startsWith("音量低下")) events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_SILENCE, "再生音が静かになった（無音または取得不能）", 10, 100, true));
        else if (busy && value.startsWith("再生音あり")) events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_ONSET, "再生音が始まった", 5, 100, true));
        return events;
    }

    /** On-device ASR output. Both the transcript and its tags are uncertain and never instructions. */
    List<SceneEvent> words(long at, String transcript, String event) {
        List<SceneEvent> events = new ArrayList<>();
        String type = event == null ? "" : event;
        boolean spoken = transcript != null && !transcript.isBlank();
        if (spoken || "会話".equals(type)) events.add(new SceneEvent(at, SceneEvent.Kind.MEDIA_DIALOGUE, "再生音に会話らしき音声", 20, spoken ? 65 : 45, false));
        switch (type) {
            case "音楽" -> events.add(new SceneEvent(at, SceneEvent.Kind.MUSIC, "音楽らしき音", 5, 55, false));
            case "笑い声" -> events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_EVENT, "笑い声らしき音", 35, 55, false));
            case "拍手", "歓声" -> events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_EVENT, type + "らしき音", 40, 55, false));
            case "泣き声" -> events.add(new SceneEvent(at, SceneEvent.Kind.AUDIO_EVENT, "泣き声らしき音", 35, 50, false));
            default -> { }
        }
        return events;
    }

    private static SceneEvent dense(long at) {
        return new SceneEvent(at, SceneEvent.Kind.DENSE_TEXT, "文字の多い画面（読書・学習の可能性）", 10, 50, false);
    }

    private static void outcomes(long at, String before, String after, List<SceneEvent> events) {
        String previous = before.toLowerCase(Locale.ROOT), next = after.toLowerCase(Locale.ROOT);
        for (String word : OUTCOME_WORDS) {
            if (next.contains(word) && !previous.contains(word)) {
                // The word is observed; whether the user actually won or lost is not.
                events.add(new SceneEvent(at, SceneEvent.Kind.OUTCOME, "画面語「" + word + "」が出現", 75, 60, true));
                return;
            }
        }
    }

    static String normalize(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).replaceAll("\\s+", " ").strip();
    }

    static double similarity(String first, String second) {
        Set<String> a = Rules.tokens(first), b = Rules.tokens(second);
        if (a.isEmpty() && b.isEmpty()) return 1;
        Set<String> union = new HashSet<>(a);
        union.addAll(b);
        a.retainAll(b);
        return union.isEmpty() ? 1 : (double) a.size() / union.size();
    }

    /** Returns "数値 a→b" when the same layout shows a different free-standing integer. */
    static String numberChange(String before, String after) {
        List<String> a = numbers(before), b = numbers(after);
        if (a.isEmpty() || a.size() != b.size()) return "";
        if (!NUMBER.matcher(before).replaceAll("#").equals(NUMBER.matcher(after).replaceAll("#"))) return "";
        for (int i = 0; i < a.size(); i++) if (!a.get(i).equals(b.get(i))) return "数値 " + a.get(i) + "→" + b.get(i);
        return "";
    }

    private static List<String> numbers(String value) {
        List<String> found = new ArrayList<>();
        Matcher matcher = NUMBER.matcher(value);
        while (matcher.find() && found.size() < 16) found.add(matcher.group());
        return found;
    }
}
