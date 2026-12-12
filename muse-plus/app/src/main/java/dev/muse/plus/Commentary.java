package dev.muse.plus;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Device-side quality checks for spontaneous remarks in the lively style, and a model-free line for
 * resuming a work. A rejected remark is not lost: the policy turns it into a silent expression.
 */
final class Commentary {
    private static final Pattern GENERIC = Pattern.compile(
            "^(?:(?:わあ|へえ|おお|まあ|ふむ|なるほど|あら)[、。!！]*)?(?:これは)?(?:すごい|凄い|面白い|おもしろい|楽しい|いい|良い|素敵|気になる|興味深い|すばらしい)"
                    + "(?:です|ですね|ですわ|ですわね|ですの|ね|な|わ|よね|ですよね)?[。!！…]*$");
    private static final Pattern STANCE = Pattern.compile(
            "思う|思い|好き|嫌い|許せ|怪し|信じ|応援|納得|反対|賛成|ずるい|かわいそう|気の毒|悔し|嬉し|腹が立|がっかり|失望|心配|怖|ほっと|安心|驚|まさか|やっぱり|頑張|負けない|ひど|酷|最低|最高|なぜ|どうして|本当に|疑");

    /** A phrase of six or more characters repeated three times marks a generation loop (seen with Qwen3.5 2B). */
    static boolean looping(String text) {
        String t = text.replaceAll("\\s", "");
        for (int i = 0; i + 6 <= t.length(); i++) {
            String piece = t.substring(i, i + 6);
            int count = 0, from = 0;
            while ((from = t.indexOf(piece, from)) >= 0) { count++; from += piece.length(); }
            if (count >= 3) return true;
        }
        return false;
    }

    /** Keeps the first one or two sentences within about 80 characters; long monologues read badly. */
    static String trim(String text) {
        if (text == null) return "";
        String clean = text.strip().replaceAll("^「(.*)」$", "$1");
        if (clean.codePointCount(0, clean.length()) <= 90) return clean;
        StringBuilder out = new StringBuilder();
        for (String sentence : clean.split("(?<=[。！!？?])")) {
            if (out.length() > 0 && out.codePointCount(0, out.length()) + sentence.codePointCount(0, sentence.length()) > 80) break;
            out.append(sentence);
            if (out.codePointCount(0, out.length()) >= 80) break;
        }
        String result = out.toString().strip();
        if (result.codePointCount(0, result.length()) > 90) result = result.substring(0, result.offsetByCodePoints(0, 80)) + "…";
        return result;
    }

    /** "" when the remark may be shown; otherwise a short reason for the decision trace. */
    static String reject(String text, String evidence, List<String> recent) {
        if (text == null || text.isBlank()) return "";
        String clean = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
        if (looping(clean)) return "繰り返しの多い発言";
        if (GENERIC.matcher(clean).matches()) return "中身のない定型の感想";
        String opening = opening(clean);
        int same = 0;
        for (int i = Math.max(0, recent.size() - 4); i < recent.size(); i++) if (opening(recent.get(i)).equals(opening)) same++;
        if (opening.length() >= 3 && same >= 1) return "直前と同じ書き出し";
        if (clean.codePointCount(0, clean.length()) < 14 && Rules.relevance(clean, evidence == null ? "" : evidence) == 0 && !STANCE.matcher(clean).find())
            return "内容に触れていない短い感想";
        return "";
    }

    static boolean stance(String text) { return text != null && STANCE.matcher(text).find(); }

    static String opening(String text) {
        String clean = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).replaceAll("[\\s、。!！?？…「」]", "");
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(4, clean.codePointCount(0, clean.length()))));
    }

    /** Model-free greeting when a work resumes and no model call is possible. */
    static String resumeLine(NarrativeMemory.Resume r) {
        StringBuilder out = new StringBuilder("おかえりなさい。前回は").append(StoryGraph.describe(Math.max(0, r.position())));
        if (!r.lastScene().isEmpty()) out.append("、「").append(clip(r.lastScene(), 28)).append("」のところ");
        out.append("まででしたね。");
        if (!r.feeling().isEmpty()) out.append(clip(r.feeling(), 36)).append("、まだ忘れていませんよ。");
        else if (!r.question().isEmpty()) out.append(clip(r.question(), 30)).append("、続きで分かるでしょうか。");
        return out.toString();
    }

    private static String clip(String text, int limit) {
        return text.codePointCount(0, text.length()) <= limit ? text : text.substring(0, text.offsetByCodePoints(0, limit)) + "…";
    }
}
