package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Phase 12: conservative on-device extraction of explicit user signals for the opt-in personal adaptation
 * profile. Only clear statements/corrections are recorded:
 * <ul>
 *   <li>explicit style instructions ("もっと詳しく", "簡潔に", "静かに見守って", "短く声をかけて", "控えめに")</li>
 *   <li>explicit topic preferences ("音楽が好き", "辛い料理は苦手", "読書に興味がある")</li>
 * </ul>
 * Questions, silence, acknowledgements and ambiguous clauses produce no signal. Nothing here calls a model or
 * stores raw message text beyond a short clipped basis note.
 */
final class AdaptationSignalParser {
    record Found(String domain, String value, String type, double confidence, String note) {}

    private static final int MAX_TOPIC_CHARS = 16;
    private static final Set<String> STOP_TOPICS = Set.of(
            "それ", "これ", "あれ", "どれ", "何", "なに", "なん", "あなた", "わたし", "わたくし", "私", "僕", "ぼく",
            "自分", "みんな", "人", "物", "もの", "こと", "の", "今", "今日", "明日", "昨日", "ここ", "そこ", "あそこ",
            "そう", "こう", "どう", "はい", "いいえ", "うん", "別に", "わからない", "知らない", "何でも", "全部",
            "なんでも", "いつも", "普通", "ふつう", "会話", "話", "声", "説明", "反応");
    private static final Set<String> ACKS = Set.of(
            "うん", "ううん", "はい", "いいえ", "ええ", "そう", "そうだね", "そうですね", "なるほど", "ふーん", "へえ",
            "別に", "わからない", "分からない", "知らない", "…", "...", "、", "。", "オッケー", "おk", "ok", "okay");

    private static final Pattern DETAILED = Pattern.compile(
            "(もっと|もう少し|もうすこし|少し|すこし)?\\s*(詳しく|くわしく|丁寧に|ていねいに)(説明|話して|教えて|おしえて|説明して|書いて)?|" +
                    "(説明|話|返事|回答)(は|を)?\\s*(もっと|もう少し)?\\s*(詳しく|くわしく|丁寧に|ていねいに)");
    private static final Pattern BRIEF = Pattern.compile(
            "(もっと|もう少し)?\\s*(短く|みじかく|簡潔に|かんけつに|手短に|てみじかに|要点だけ|一言で|ひとことで)(説明|話して|教えて|おしえて|して|頼む|お願い)?|" +
                    "(説明|話|返事|回答)(は|を)?\\s*(短く|簡潔に|手短に|一言で)");
    private static final Pattern FOCUS_QUIET = Pattern.compile(
            "(静かに|しずかに)\\s*(見守って|みまもって|見ていて|みていて|見守る|して|してね|してほしい|お願い)|" +
                    "(集中|勉強|読書|作業)(中|しているとき|してる時|時|とき)?[^。]{0,12}(静かに|声をかけないで|声かけしないで|話しかけないで|邪魔しないで|構わないで|かまわないで)|" +
                    "(声をかけないで|声かけしないで|話しかけないで|邪魔しないで|構わないで|かまわないで)");
    private static final Pattern FOCUS_BRIEF = Pattern.compile(
            "(短く|みじかく|一言|ひとこと|手短に)\\s*(声をかけて|声かけ|だけ|でお願い|にして|頼む|お願い)|" +
                    "(集中|勉強|読書|作業)(中|時|とき)?[^。]{0,10}(短く|一言|ひとこと)");
    private static final Pattern FREQ_HIGH = Pattern.compile(
            "(もっと|もっとたくさん|たくさん|いっぱい)\\s*(話して|話しかけて|声をかけて|声かけして|反応して)");
    private static final Pattern FREQ_LOW = Pattern.compile(
            "(あまり|そんなに)?\\s*(話しかけないで|声をかけないで|声かけしないで|控えめにして|控えめに)|" +
                    "(声かけ|声をかけるの|発言|反応)(は|を)?\\s*(控えめ|少なめ|ひかえめ)に?");

    private static final Pattern PREF_PRONOUN = Pattern.compile(
            "^(?:私は|わたしは|僕は|ぼくは|自分は|わたくしは|わたくしは|あなたは|engawaは|えんがわは)\\s*");
    private static final Pattern PREF_LIKE = Pattern.compile(
            "^(.{1,24}?)(?:が|は|の方が|のほうが)\\s*(?:好き|好み)(?:です|だ|だよ|だね|なんです|なの|ですわ|ですの|ね|よ|わ)?$");
    private static final Pattern PREF_DISLIKE = Pattern.compile(
            "^(.{1,24}?)(?:が|は|の方が|のほうが)\\s*(?:嫌い|きらい|苦手|にがて)(?:です|だ|だよ|だね|なんです|なの|ですわ|ですの|ね|よ|わ)?$");
    private static final Pattern PREF_NOT_LIKE = Pattern.compile(
            "^(.{1,24}?)(?:が|は|の方が|のほうが)\\s*(?:好き|好み)じゃ(?:ない|ありません)(?:です|だ)?$|" +
                    "^(.{1,24}?)(?:が|は|の方が|のほうが)\\s*(?:好き|好み)(?:ではない|じゃない|くない)(?:です|だ)?$");
    private static final Pattern PREF_INTEREST = Pattern.compile(
            "^(.{1,24}?)(?:に|へ)\\s*(?:興味|きょうみ)(?:がある|があります|を持っている|を持っています|があるんです)?$");
    private static final Pattern PREF_NOT_INTEREST = Pattern.compile(
            "^(.{1,24}?)(?:に|へ)\\s*(?:興味|きょうみ)(?:は)?(?:ない|ありません|ありませんです)");

    private AdaptationSignalParser() {}

    static List<Found> parse(String raw) {
        List<Found> out = new ArrayList<>();
        if (raw == null) return out;
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).strip();
        if (text.isEmpty() || ACKS.contains(text) || text.length() > 500) return out;
        String[] clauses = text.split("[。．.!！\\n]+");
        Set<String> seen = new LinkedHashSet<>();
        for (String rawClause : clauses) {
            String clause = rawClause.strip();
            if (clause.isEmpty() || ACKS.contains(clause)) continue;
            // Keep question marks in the clause so questions ("コーヒーは好き？") are never read as statements.
            if (clause.contains("?") || clause.contains("？")) continue;
            String note = clip(clause, 44);
            // Explicit style instructions / corrections (explicit override in the controller).
            boolean style = false;
            if (DETAILED.matcher(clause).find()) style |= add(out, seen, AdaptiveProfile.DOMAIN_DETAIL, "detailed", "correction", 1.0, "指示: " + note);
            if (BRIEF.matcher(clause).find()) style |= add(out, seen, AdaptiveProfile.DOMAIN_DETAIL, "brief", "correction", 1.0, "指示: " + note);
            if (FOCUS_QUIET.matcher(clause).find()) style |= add(out, seen, AdaptiveProfile.DOMAIN_FOCUS, "quiet", "correction", 1.0, "指示: " + note);
            else if (FOCUS_BRIEF.matcher(clause).find()) style |= add(out, seen, AdaptiveProfile.DOMAIN_FOCUS, "brief", "correction", 1.0, "指示: " + note);
            if (FREQ_HIGH.matcher(clause).find()) style |= add(out, seen, AdaptiveProfile.DOMAIN_FREQ, "high", "correction", 1.0, "指示: " + note);
            if (FREQ_LOW.matcher(clause).find() && !clause.contains("集中") && !clause.contains("読書") && !clause.contains("勉強"))
                style |= add(out, seen, AdaptiveProfile.DOMAIN_FREQ, "low", "correction", 1.0, "指示: " + note);
            if (style) continue;
            // Questions and speculative clauses are not preference evidence.
            if (isQuestion(rawClause)) continue;
            String c = PREF_PRONOUN.matcher(clause).replaceFirst("").strip();
            String topic = null;
            String value = null;
            String kind = "";
            Matcher m;
            if ((m = PREF_NOT_LIKE.matcher(c)).matches()) { topic = m.group(1); value = "dislike"; }
            else if ((m = PREF_NOT_INTEREST.matcher(c)).matches()) { topic = m.group(1); value = "dislike"; }
            else if ((m = PREF_DISLIKE.matcher(c)).matches()) { topic = m.group(1); value = "dislike"; }
            else if ((m = PREF_INTEREST.matcher(c)).matches()) { topic = m.group(1); value = "like"; kind = "興味"; }
            else if ((m = PREF_LIKE.matcher(c)).matches()) { topic = m.group(1); value = "like"; }
            if (topic == null) continue;
            String clean = cleanTopic(topic);
            if (clean.isEmpty()) continue;
            add(out, seen, "topic:" + clean, value, "direct", 0.9, (kind.isEmpty() ? "発言: " : kind + ": ") + note);
        }
        return out;
    }

    private static boolean add(List<Found> out, Set<String> seen, String domain, String value, String type,
                               double confidence, String note) {
        if (!seen.add(domain + "\u0001" + value)) return false;
        out.add(new Found(domain, value, type, confidence, clip(note, 48)));
        return true;
    }

    private static boolean isQuestion(String raw) {
        String c = raw.strip();
        if (c.isEmpty()) return false;
        if (c.endsWith("?") || c.endsWith("？")) return true;
        return c.contains("ですか") || c.contains("ますか") || c.contains("でしょうか") || c.contains("かな")
                || c.contains("かしら") || c.contains("だろうか") || c.endsWith("か") && c.length() <= 6;
    }

    static String cleanTopic(String raw) {
        if (raw == null) return "";
        String t = raw.replaceAll("^[\\s「」『』\"'‘’“”・、,]+|[\\s「」『』\"'‘’“”・、,]+$", "").strip();
        t = t.replaceAll("^(?:こと|のは|のが|って|は|が)+", "").strip();
        t = t.replaceAll("(?:のこと|っていうの|というの)$", "").strip();
        if (t.isEmpty() || t.length() > MAX_TOPIC_CHARS) return "";
        if (STOP_TOPICS.contains(t) || ACKS.contains(t)) return "";
        boolean meaningful = false;
        for (int i = 0; i < t.length(); i++) {
            char ch = t.charAt(i);
            if (Character.isLetterOrDigit(ch) && !isHiraganaParticleLike(ch)) { meaningful = true; break; }
        }
        if (!meaningful) return "";
        if (t.chars().allMatch(ch -> ch == 'の' || ch == 'が' || ch == 'は' || ch == 'を' || ch == 'に' || ch == 'で' || ch == 'と' || ch == 'も')) return "";
        // Reject pronouns/verbs that slipped through with leading pronouns.
        if (t.equals("あなた") || t.equals("わたくし") || t.equals("わたし") || t.equals("私") || t.equals("自分")) return "";
        return t;
    }

    private static boolean isHiraganaParticleLike(char ch) {
        return ch == 'の' || ch == 'が' || ch == 'は' || ch == 'を' || ch == 'に' || ch == 'で' || ch == 'と' || ch == 'も' || ch == 'や' || ch == 'ね' || ch == 'よ';
    }

    static String clip(String s, int max) {
        if (s == null) return "";
        String v = s.replaceAll("\\s+", " ").strip();
        return v.length() <= max ? v : v.substring(0, max);
    }
}
