package dev.muse.plus;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Model-free story note from caption or page text, for small on-device models that cannot produce
 * the story field reliably. It only records who appears and a clipped scene line; it never asserts
 * facts. Compared with Qwen outputs in tools/eval (see EXPRESSION_EVAL.md).
 */
final class RuleStory {
    private static final Pattern SPEAKER = Pattern.compile("([\\p{IsKatakana}ー]{2,8}|[\\p{IsHan}]{1,3}さん)「");
    private static final Pattern ACTOR = Pattern.compile("([\\p{IsKatakana}ー]{2,8})(?:さん)?(?:が|は|を|に|と|の|も)");
    private static final Pattern CLOCK = Pattern.compile("(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}\\s*/\\s*(?:[0-9]{1,2}:)?[0-9]{1,2}:[0-9]{2}");
    private static final Set<String> STOP = Set.of("スコア", "ステージ", "ゲーム", "コメント", "スマホ", "コンボ", "リトライ", "タイム",
            "ボス", "エンディング", "スパイス", "ターメリック", "クミン", "チョコ", "カレー", "ページ", "シーン", "テレビ", "メール");

    static StoryNote extract(String screen) {
        if (screen == null || screen.isBlank()) return StoryNote.EMPTY;
        String text = CLOCK.matcher(screen).replaceAll(" ").replaceAll("\\s+", " ").strip();
        Set<String> people = new LinkedHashSet<>();
        Matcher m = SPEAKER.matcher(text);
        while (m.find()) add(people, m.group(1).replace("さん", ""));
        m = ACTOR.matcher(text);
        while (m.find()) add(people, m.group(1));
        String scene = text.split("[。！!？?]")[0].strip();
        if (scene.codePointCount(0, scene.length()) > 40) scene = scene.substring(0, scene.offsetByCodePoints(0, 40));
        return new StoryNote(scene, new ArrayList<>(people).subList(0, Math.min(5, people.size())), List.of(), "", "", "", "", 40);
    }

    private static void add(Set<String> people, String name) {
        if (name.length() >= 2 && !STOP.contains(name)) people.add(name);
    }
}
