package dev.muse.plus;

import java.util.List;
import java.util.Map;

/**
 * The character's words for device-decided moments (life support, prediction results, diary). Decisions
 * live in LifeSupport, Predictions and Diary; this class only phrases them, so another persona can reuse
 * the same logic. Cautions address the observed behaviour, never the person, and leave the choice to them.
 */
final class PersonaLines {
    /** Expression for Mood/BodyMotion: concern for cautions, firmer at level 3, joy for praise. */
    record Line(String text, String emotion) {}

    private final boolean itako;
    private final String name;

    PersonaLines(CharacterProfile profile) {
        name = profile == null ? CharacterProfile.ITAKO.name() : profile.name();
        itako = name.contains("イタコ");
    }

    Line nudge(LifeSupport.Nudge n, int variant) {
        String m = minutes(n.minutes());
        String c = n.category().label;
        String[] options = switch (n.kind()) {
            case "late_night" -> "exam".equals(n.detail()) ? new String[]{
                    "試験前に頑張っていますのね。でも眠気は覚えた分を連れて行ってしまいますわ。区切りのいいところで休みましょう。",
                    "ここまでの努力、ちゃんと見ていましてよ。あと少しで切り上げて、明日の頭を守ってくださいな。"}
                    : switch (n.severity()) {
                case 1 -> new String[]{"そろそろ寝る時間ですわね。今日はこのくらいにしませんこと？",
                        "夜も更けてきましたわ。続きは明日の楽しみに取っておくのはいかがかしら。"};
                case 2 -> new String[]{"目安の時間を" + m + "過ぎていますわ。明日がつらくなるのが心配ですの。",
                        "わたくし、少し心配ですわ。そろそろ画面を閉じて休みませんこと？"};
                default -> new String[]{"姉として、はっきり言いますわね。もう" + m + "も遅いのですから、今夜はここまでにしましょう。決めるのはあなたですけれど。",
                        "これ以上の夜更かしはおすすめできませんわ。わたくしは明日も元気なあなたと遊びたいのです。"};
            };
            case "long_video" -> pick(n.severity(), "動画を" + m + "続けて見ていますわね。少し目を休めませんこと？",
                    m + "ずっと画面とにらめっこですわ。一本見終えたら、お茶でも飲んで伸びをしましょう。",
                    "さすがに" + m + "は長すぎますわ。区切りをつけて、体も動かしてくださいな。");
            case "long_game" -> pick(n.severity(), "ゲームを" + m + "続けていますわね。いったん手を休めて、指と目をほぐしましょう。",
                    m + "も遊ぶと集中が切れてきますわ。少し休んだ方が、次はうまくいきますわよ。",
                    "今日はもう" + m + "遊びましたわ。続きは明日の楽しみにしませんこと？");
            case "losing_streak" -> pick(n.severity(), n.detail() + "は悔しいですわね。熱くなりすぎる前に、一度深呼吸しましょう。",
                    "負けが続くときは、少し離れると見えてくるものがありますわ。休憩しませんこと？",
                    "このまま続けても悔しさが増えるだけですわ。今日は切り上げて、作戦を練り直しましょう。");
            case "long_social" -> pick(n.severity(), c + "を" + m + "見ていますわね。少し画面から離れてみません？",
                    "流れてくるものを追うと時間を忘れますわね。そろそろ自分の時間に戻りましょう。",
                    m + "は使いすぎですわ。いったん閉じてくださいな。");
            case "derail" -> pick(n.severity(), "あら、さっきまで勉強していましたのに。息抜きならいいのですけれど、戻る時間を決めておきましょう。",
                    "息抜きが" + m + "になっていますわ。続きの勉強、わたくしも一緒に付き合いますから戻りましょう。",
                    "そろそろ勉強に戻る時間ですわ。ここで戻れたら、きっと後で自分を褒められますわよ。");
            case "no_break" -> pick(n.severity(), m + "休みなしですわね。少し立ち上がって伸びをしましょう。",
                    "ずっと画面を見ていますわ。目と肩が心配ですの。五分だけ休憩しませんこと？",
                    m + "は続けすぎですわ。休憩もお仕事のうちですのよ。");
            case "praise_study" -> new String[]{c + "を" + m + "も続けましたのね。えらいですわ、わたくしも誇らしいですの。",
                    m + "集中できましたわね。その調子ですわ。少し休んでからまた頑張りましょう。"};
            case "praise_goal" -> new String[]{"今日の目標の" + n.detail() + "、達成ですわ！よく頑張りましたわね。",
                    "決めた" + n.detail() + "をやり遂げましたのね。ご褒美にお茶でも淹れましょうか。"};
            case "praise_comply" -> new String[]{"ちゃんと戻れましたわね。さすがですわ。", "切り替えられて、えらいですわ。わたくしも応援していますの。"};
            case "praise_break" -> new String[]{"休憩してくれましたのね。安心しましたわ。", "ちゃんと区切りをつけられましたわね。えらいですわ。"};
            default -> new String[]{"少し休みませんこと？"};
        };
        String text = options[Math.floorMod(variant, options.length)];
        // The answer to "あと10分" and a later-than-usual night are named first; the rest of the line is the same.
        if ("grace_over".equals(n.detail())) text = "お約束の時間になりましたわ。" + text;
        else if ("later_than_usual".equals(n.detail())) text = "今夜はいつもより遅いですわね。" + text;
        return new Line(itako ? text : plain(text), emotion(n));
    }

    /**
     * Expression for the decision, the same for every persona: relief when the user took a break or came back,
     * joy for effort and goals, concern for a first caution, mild exasperation for a repeated derail, and
     * seriousness for the firmest level.
     */
    static String emotion(LifeSupport.Nudge n) {
        if (n.kind().equals("praise_break") || n.kind().equals("praise_comply")) return "relief";
        if (n.praise()) return "win";
        if (n.severity() >= 3) return "focus";
        if (n.severity() == 2 && n.kind().equals("derail")) return "disappointed";
        return "worry";
    }

    /** A change of mind before any result; said once, calmly. */
    Line revision(Predictions.Prediction before, Predictions.Prediction now) {
        String t = "「" + before.expect + "」と思っていましたけれど、考え直しますわ。今は「" + now.expect + "」の方がありそうですの。";
        return new Line(itako ? t : plain(t), "interesting");
    }

    Line prediction(Predictions.Result r, int variant) {
        var p = r.prediction();
        String[] options = switch (p.status) {
            case HIT -> new String[]{"ほら、わたくしの予想どおりですわ！「" + p.expect + "」、当たりましたわね。",
                    "やっぱり！" + (p.basis.isEmpty() ? "" : p.basis + "から") + "そうなると思っていましたの。"};
            case MISS -> p.confidence >= 70 ? new String[]{"まあ、「" + p.expect + "」と思っていましたのに……完全に外れましたわ。",
                    "予想が外れましたわ。わたくし、すっかりだまされましたの。"}
                    : new String[]{"「" + p.expect + "」は外れましたわね。悔しいですわ、次こそは。", "うう、読みが甘かったですわ。考え直しますわね。"};
            case PARTIAL -> new String[]{"半分は当たりましたわね。「" + p.expect + "」の読み、もう少し詰めますわ。"};
            default -> new String[]{""};
        };
        String text = options[Math.floorMod(variant, options.length)];
        return new Line(itako ? text : plain(text), r.feeling().event());
    }

    /** Diary sentence starters in the character's voice; content always comes from Diary.Item texts. */
    String diaryOpening(String date) { return itako ? date + "。今日も一緒に過ごせましたわ。" : date + "。今日も一緒に過ごした。"; }
    String diaryClosing(boolean tired) {
        return itako ? (tired ? "明日はもう少し早く休んでくれると嬉しいですわ。" : "明日も一緒に楽しみましょうね。") : (tired ? "明日は早めに休もう。" : "明日も楽しみだ。");
    }
    String diaryWatched(String title, int sessions) { return "「" + title + "」を一緒に" + (itako ? "見ましたの。" : "見た。") + (sessions > 1 ? (itako ? "これで" + sessions + "回目ですわ。" : sessions + "回目。") : ""); }
    String diaryScene(String scene) { return "「" + scene + "」" + (itako ? "の場面が印象に残っていますわ。" : "の場面が印象に残った。"); }
    String diaryMemory(String text) { return itako ? "「" + text + "」ということもありましたわね。" : "「" + text + "」ということもあった。"; }
    String diaryTalk(int count, String first) {
        String n = count > 1 ? count + "回" : "";
        return itako ? "今日は" + n + "お話もしましたわね。「" + first + "」という話から始まったのを覚えていますの。"
                : "今日は" + n + "話をした。最初は「" + first + "」だった。";
    }
    String diaryFeeling(String feeling) { return itako ? "わたくしは" + feeling + "と感じましたの。" : feeling + "と感じた。"; }
    String diaryUser(String text) { return itako ? "あなたは「" + text + "」と言っていましたわね。" : "「" + text + "」と言っていた。"; }
    String diaryPrediction(Predictions.Prediction p) { return diaryPrediction(p, null); }

    /** {@code before}: the prediction this one revised, kept in the history. */
    String diaryPrediction(Predictions.Prediction p, Predictions.Prediction before) {
        if (before != null && p.status == Predictions.Status.OPEN)
            return itako ? "最初は「" + before.expect + "」と思っていましたが、考え直して今は「" + p.expect + "」と予想していますの。答えはまだですわ。"
                    : "最初は「" + before.expect + "」と思ったが、考え直して今は「" + p.expect + "」と予想している。";
        String changed = before == null ? "" : itako ? "最初は「" + before.expect + "」と思っていましたが、考え直して" : "最初は「" + before.expect + "」と思ったが、考え直して";
        return changed + switch (p.status) {
            case HIT -> itako ? "「" + p.expect + "」という予想が当たって、思わず得意になりましたわ。" : "予想「" + p.expect + "」が当たった。";
            case MISS -> itako ? "「" + p.expect + "」と予想したのに外れてしまいましたの。" : "予想「" + p.expect + "」は外れた。";
            case PARTIAL -> itako ? "「" + p.expect + "」は半分だけ当たりましたわ。" : "予想「" + p.expect + "」は半分当たった。";
            default -> itako ? "「" + p.expect + "」と予想しましたけれど、答えはまだですわ。" : "予想「" + p.expect + "」はまだ分からない。";
        };
    }
    String diaryLife(Map<LifeSupport.Category, Long> minutes, int[] rounds, int goal, boolean reached, boolean earlier) {
        StringBuilder b = new StringBuilder(diaryLife(minutes, rounds, goal, reached));
        if (earlier) b.append(itako ? "いつもより早く休めたのも、ちゃんと見ていましたわ。" : "いつもより早く休めた。");
        return b.toString();
    }

    String diaryLife(Map<LifeSupport.Category, Long> minutes, int[] rounds, int goal, boolean reached) {
        StringBuilder b = new StringBuilder();
        if (!minutes.isEmpty()) b.append(itako ? "今日の過ごし方は" : "今日は").append(LifeSupport.minutesText(minutes)).append(itako ? "でしたわ。" : "。");
        if (rounds[0] + rounds[1] > 0) b.append(itako ? "ゲームは" + rounds[0] + "勝" + rounds[1] + "敗。" : rounds[0] + "勝" + rounds[1] + "敗。");
        if (goal > 0) b.append(reached ? (itako ? "目標の" + goal + "分も達成できましたの、えらいですわ。" : "目標" + goal + "分を達成。")
                : (itako ? "目標の" + goal + "分には届きませんでしたけれど、また明日ですわ。" : "目標" + goal + "分には届かなかった。"));
        return b.toString();
    }
    String diaryEmpty(String date) { return itako ? date + "は、一緒に過ごした記録がありませんでしたわ。" : date + "は記録がない。"; }

    private static String[] pick(int severity, String a, String b, String c) {
        return new String[]{severity <= 1 ? a : severity == 2 ? b : c};
    }

    private static String minutes(long m) { return m >= 60 ? m / 60 + "時間" + (m % 60 == 0 ? "" : m % 60 + "分") : m + "分"; }

    /** Neutral speech for other personas: strips the ojousama endings. */
    static String plain(String text) {
        return text.replace("姉として、", "").replace("ですわね", "ですね").replace("ですわ", "です").replace("ませんこと", "ませんか")
                .replace("ましたの", "ました").replace("ましたわ", "ました").replace("ますの", "ます").replace("ますわ", "ます")
                .replace("でしたわ", "でした").replace("ですの", "です").replace("ませんの", "ません")
                .replace("わたくし", "わたし").replace("かしら", "かな");
    }

    static List<String> kinds() {
        return List.of("late_night", "long_video", "long_game", "losing_streak", "long_social", "derail", "no_break",
                "praise_study", "praise_goal", "praise_comply", "praise_break");
    }
}
