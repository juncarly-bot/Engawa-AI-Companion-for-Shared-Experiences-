package dev.muse.plus;

import java.text.Normalizer;
import java.util.List;
import java.util.regex.Matcher;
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
        return reject(text,evidence,recent,false);
    }

    private static final Pattern HEARD = Pattern.compile(
            "(?:聞|聴)こえ(?:た|る|まし)|耳に(?:残|響|届)|(?:音|声|音色)(?:が|は|を)(?:心に残|響|聞|聴|感じ|楽し|素敵|印象)");
    private static final Pattern PARTICIPANT = Pattern.compile(
            "(?:私|わたくし|わたし)(?:は|も).{0,14}(?:隣|現場|あそこ|その場|そば)で.{0,12}(?:待っていた|見ていた|助けた|一緒にいた)");
    private static final Pattern STOCK = Pattern.compile("心に残|胸に響|胸に残|印象に残");

    static String reject(String text, String evidence, List<String> recent, boolean audioEvidence) {
        if (text == null || text.isBlank()) return "";
        String clean = Normalizer.normalize(text, Normalizer.Form.NFKC).strip();
        if (!audioEvidence && HEARD.matcher(clean).find()) return "再生音の根拠がない";
        if (PARTICIPANT.matcher(clean).find()) return "場面への参加を断定";
        if (STOCK.matcher(clean).find()) {
            for (int i=Math.max(0,recent.size()-2);i<recent.size();i++)
                if (STOCK.matcher(recent.get(i)).find()) return "同じ感想の繰り返し";
        }
        if (looping(clean)) return "繰り返しの多い発言";
        if (GENERIC.matcher(clean).matches()) return "中身のない定型の感想";
        // Starting with the same name is natural ("アキラ君が…"); only a near-verbatim start is monotonous.
        String start = prefix(clean, 8);
        for (int i = Math.max(0, recent.size() - 2); i < recent.size(); i++)
            if (start.length() >= 6 && prefix(recent.get(i), 8).equals(start)) return "直前と同じ書き出し";
        if (clean.codePointCount(0, clean.length()) < 14 && Rules.relevance(clean, evidence == null ? "" : evidence) == 0 && !STANCE.matcher(clean).find())
            return "内容に触れていない短い感想";
        return "";
    }

    // A first-person word is dropped only with its comma ("わたくし、…"), never before は/が/も.
    // Interjections need their punctuation ("あ、"), so "あキラ" or "あの" are never cut.
    private static final Pattern FILLER = Pattern.compile("^(?:(?:ええと|えっと|あら|まあ|ふふ|あ)[、,。!！…]+\\s*|(?:わたくし|私|わたし)[、,]\\s*)+");
    private static final Pattern INVENTED_PAST = Pattern.compile("(?:昔|去年|以前|前に|子供の頃|子どもの頃|この間|昨日)[^。！？!?]{0,20}(?:読ん|見た|観た|遊ん|聞い|行っ)");
    private static final Pattern QUOTED = Pattern.compile("「([^」]{2,12})」");

    /**
     * Light device edit before the checks: drops a leading filler or first-person word, and the persona's
     * catchphrase when one of the last three remarks already used it (Qwen3.5 4B repeated it in most remarks).
     */
    static String tame(String text, List<String> recent, String voiceStyle) {
        if (text == null) return "";
        String out = text.strip().replaceFirst("^ふん[、, ]+", "");
        Matcher q = QUOTED.matcher(voiceStyle == null ? "" : voiceStyle);
        while (q.find()) {
            String phrase = q.group(1);
            boolean used = false;
            for (int i = Math.max(0, recent.size() - 3); i < recent.size(); i++) used |= recent.get(i).contains(phrase);
            if (used || out.indexOf(phrase) != out.lastIndexOf(phrase))
                out = out.replaceAll("[、,]?\\s*" + Pattern.quote(phrase) + "[、,。!！〜~]*", "").strip();
        }
        String stripped = FILLER.matcher(out).replaceFirst("");
        if (stripped.codePointCount(0, stripped.length()) >= 8) out = stripped;
        return out;
    }

    /** Openings of the last remarks for the prompt; the full texts are not repeated (small models copy them). */
    static String avoid(List<String> recent) {
        if (recent.isEmpty()) return "";
        java.util.LinkedHashSet<String> openings = new java.util.LinkedHashSet<>();
        for (int i = Math.max(0, recent.size() - 4); i < recent.size(); i++) openings.add("「" + opening(recent.get(i)) + "」");
        return " / 直前の発言の書き出し（これで始めない）: " + String.join(" ", openings);
    }

    /**
     * Drops a sentence about Engawa's own past reading or viewing when nothing in the evidence or memory
     * supports it (Qwen3.5 4B invented "昔読んだ『星の歌』" during a game). The rest of the remark is kept.
     */
    static String dropInventedPast(String text, String evidence) {
        if (text == null || !INVENTED_PAST.matcher(text).find()) return text == null ? "" : text;
        StringBuilder out = new StringBuilder();
        for (String sentence : text.split("(?<=[。！!？?])")) {
            Matcher m = INVENTED_PAST.matcher(sentence);
            if (m.find()) {
                String rest = sentence.substring(m.end());
                if (Rules.relevance(rest, evidence == null ? "" : evidence) < 2) continue;
            }
            out.append(sentence);
        }
        return out.toString().strip();
    }

    static boolean stance(String text) { return text != null && STANCE.matcher(text).find(); }

    static String prefix(String text, int length) {
        String clean = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC).replaceAll("[\\s、。!！?？…「」『』]", "");
        return clean.substring(0, clean.offsetByCodePoints(0, Math.min(length, clean.codePointCount(0, clean.length()))));
    }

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
