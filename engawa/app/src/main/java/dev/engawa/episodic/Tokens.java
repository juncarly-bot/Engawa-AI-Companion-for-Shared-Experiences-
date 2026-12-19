package dev.engawa.episodic;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tokenization shared by the in-memory hot index and the SQLite cold postings.
 * <ul>
 *   <li>Lexical tokens: CJK character bigrams (unigram for single-character runs) and lower-cased Latin/digit words,
 *       following Phase 9 MemoryIndex / MEMORY_RESEARCH.md. This keeps Android's framework SQLite usable without
 *       FTS5 or a CJK tokenizer.</li>
 *   <li>Salient tokens: numbers (Arabic digits and kanji numerals), counters (人/個/回/円/年...), katakana runs and
 *       entities (work/person names). Ported from Phase 9 MemorySalientIndex and extended with English counter words.</li>
 * </ul>
 * Pure Java, deterministic, no external dependencies.
 */
public final class Tokens {
    private Tokens() {}

    private static final String KANJI_NUM = "零〇一二三四五六七八九十百千万億";
    // Phase 11: align with QueryAnalysis.JP_COUNTERS (月/週 were parsed as counters in queries but missing here).
    private static final String COUNTERS = "人個回話章円秒分年度匹枚本冊時歳台件つ割倍階点文字羽頭着杯月週";
    private static final String MULTI_COUNTERS = "ページ";
    private static final Set<String> EN_COUNTERS = new HashSet<>(Arrays.asList(
            "year", "years", "day", "days", "week", "weeks", "month", "months", "hour", "hours",
            "minute", "minutes", "second", "seconds", "time", "times", "person", "people", "dollar", "dollars",
            "page", "pages", "episode", "episodes", "chapter", "chapters", "book", "books", "cup", "cups",
            "mile", "miles", "km", "kg", "percent", "point", "points", "goal", "goals", "item", "items"));
    private static final Set<String> EN_STOPWORDS = new HashSet<>(Arrays.asList(
            "a", "an", "the", "and", "or", "but", "if", "then", "than", "so", "of", "to", "in", "on", "at", "for",
            "with", "from", "by", "as", "about", "into", "over", "after", "before", "between", "during", "under",
            "again", "further", "once", "here", "there", "when", "where", "why", "how", "what", "which", "who",
            "whom", "whose", "this", "that", "these", "those", "is", "am", "are", "was", "were", "be", "been",
            "being", "have", "has", "had", "having", "do", "does", "did", "doing", "will", "would", "shall",
            "should", "can", "could", "may", "might", "must", "i", "me", "my", "myself", "we", "our", "ours",
            "you", "your", "yours", "he", "him", "his", "she", "her", "hers", "it", "its", "they", "them",
            "their", "theirs", "some", "any", "all", "both", "each", "few", "more", "most", "other", "such",
            "only", "own", "same", "too", "very", "just", "also", "not", "no", "nor", "don", "didn", "doesn",
            "isn", "wasn", "weren", "won", "wouldn", "couldn", "shouldn", "ve", "ll", "re", "s", "t", "d", "m"));
    private static final Set<String> JA_CURRENT_CUES = new HashSet<>(Arrays.asList(
            "今", "現在", "最新", "今は", "今の", "最近", "最近は", "今住んで", "今住ん", "今はもう", "今でも",
            "今も", "現在は", "現在の"));
    private static final List<String> JA_CURRENT_SUBSTR = Arrays.asList(
            "今は", "今の", "最近は", "現在は", "現在の", "今住", "今でも", "今も", "最新の", "最新は");
    private static final List<String> JA_PAST_SUBSTR = Arrays.asList(
            "昔", "以前", "当時", "前に住", "過去", "かつて", "以前は", "当時は", "昔は", "前に", "もう使わ");
    private static final List<String> EN_CURRENT_SUBSTR = Arrays.asList(
            "currently", "current ", "currently", " right now", "nowadays", "these days", "latest", "still ",
            "at present", "now ");
    private static final List<String> EN_PAST_SUBSTR = Arrays.asList(
            "used to", "previously", "in the past", "back then", "formerly", "when i was", "had been");

    public static String normalize(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isKatakana(char c) { return c >= '\u30A0' && c <= '\u30FF'; }
    private static boolean isCjk(int cp) {
        Character.UnicodeScript s = Character.UnicodeScript.of(cp);
        return s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA
                || s == Character.UnicodeScript.KATAKANA || s == Character.UnicodeScript.HANGUL || cp == 'ー';
    }

    private static final String PARTICLES = "のがはをにでともへや";

    /**
     * Lexical tokens with repetitions: CJK character bigrams, particle-skipped content pairs ({@code s:猫好} from
     * 猫が好き / 猫の好み) and lower-cased Latin/digit words. The particle-skipped tokens fix the common Japanese
     * mismatch where a query attaches の to a topic while the stored memory uses が/は.
     */
    public static List<String> lexical(String raw) {
        return lexicalInternal(raw, true);
    }

    /** Phase 9 tokenizer (adjacent bigrams only), used by the faithful B0 baseline. */
    public static List<String> lexicalPhase9(String raw) {
        return lexicalInternal(raw, false);
    }

    private static List<String> lexicalInternal(String raw, boolean particleSkipped) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String text = normalize(raw);
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                flushLatin(latin, out);
                cjk.appendCodePoint(cp);
            } else if (Character.isLetterOrDigit(cp)) {
                flushCjk(cjk, out, particleSkipped);
                latin.appendCodePoint(cp);
            } else {
                flushLatin(latin, out);
                flushCjk(cjk, out, particleSkipped);
            }
        }
        flushLatin(latin, out);
        flushCjk(cjk, out, particleSkipped);
        return out;
    }

    private static void flushLatin(StringBuilder latin, List<String> out) {
        if (latin.length() == 0) return;
        String w = latin.toString();
        latin.setLength(0);
        if (w.length() >= 1) out.add(w);
    }

    private static void flushCjk(StringBuilder cjk, List<String> out, boolean particleSkipped) {
        if (cjk.length() == 0) return;
        String run = cjk.toString();
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) { out.add(run); cjk.setLength(0); return; }
        for (int i = 0; i + 1 < cps.length; i++) out.add(new String(cps, i, 2));
        if (particleSkipped) {
            for (int i = 1; i + 1 < cps.length; i++) {
                if (PARTICLES.indexOf(cps[i]) >= 0 && PARTICLES.indexOf(cps[i - 1]) < 0 && PARTICLES.indexOf(cps[i + 1]) < 0) {
                    out.add("s:" + new String(cps, i - 1, 1) + new String(cps, i + 1, 1));
                }
            }
        }
        cjk.setLength(0);
    }

    public static Map<String, Integer> lexicalCounts(String raw) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String t : lexical(raw)) counts.merge(t, 1, Integer::sum);
        return counts;
    }

    public static Map<String, Integer> lexicalCountsPhase9(String raw) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String t : lexicalPhase9(raw)) counts.merge(t, 1, Integer::sum);
        return counts;
    }

    public static boolean isHiraganaOnly(String token) {
        if (token == null || token.isEmpty()) return false;
        int n = 0;
        for (int i = 0; i < token.length(); ) {
            int cp = token.codePointAt(i);
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HIRAGANA) return false;
            i += Character.charCount(cp); n++;
        }
        return n > 0;
    }

    public static boolean isStopword(String token) {
        if (token == null) return true;
        if (EN_STOPWORDS.contains(token)) return true;
        if (token.length() == 1) {
            char c = token.charAt(0);
            return c >= 'a' && c <= 'z';
        }
        return false;
    }

    /**
     * Content tokens used for coverage / near-duplicate checks: lexical tokens excluding English stopwords and pure
     * hiragana bigrams, plus salient number/counter/katakana tokens. Entities are added separately by callers.
     */
    public static Set<String> contentTokens(String raw, List<String> entities) {
        Set<String> out = new LinkedHashSet<>();
        for (String t : lexical(raw)) {
            if (isStopword(t)) continue;
            if (isHiraganaOnly(t)) continue;
            if (t.length() <= 1) continue;
            out.add("lex:" + t);
        }
        for (Map.Entry<String, Double> e : salient(raw, entities).entrySet()) {
            String k = e.getKey();
            if (k.startsWith("kata:") || k.startsWith("counter:") || k.startsWith("num:")) out.add(k);
        }
        return out;
    }

    /** Salient tokens with weights (see class comment). Entity tokens are emitted as {@code entity:<norm>}. */
    public static Map<String, Double> salient(String text, List<String> entities) {
        LinkedHashMap<String, Double> out = new LinkedHashMap<>();
        String s = normalize(text == null ? "" : text);
        for (int i = 0; i < s.length(); ) {
            char ch = s.charAt(i);
            if (isDigit(ch) || KANJI_NUM.indexOf(ch) >= 0) {
                int start = i;
                if (isDigit(ch)) while (i < s.length() && isDigit(s.charAt(i))) i++;
                else while (i < s.length() && KANJI_NUM.indexOf(s.charAt(i)) >= 0) i++;
                String raw = s.substring(start, i);
                String value = normalizeNumber(raw);
                if (value == null) continue;
                addMax(out, "num:" + value, 2.0);
                addMax(out, "raw:" + raw, 1.5);
                // Phase 11: QueryAnalysis skips whitespace before a following counter ("0 分目"), so the document
                // side must do the same; otherwise the query's counter group can never match (grounding abstains).
                int ci = i;
                while (ci < s.length() && (s.charAt(ci) == ' ' || s.charAt(ci) == '\u3000')) ci++;
                // Japanese single-character counter after the number (with optional whitespace).
                if (ci < s.length() && COUNTERS.indexOf(s.charAt(ci)) >= 0) {
                    char counter = s.charAt(ci);
                    addMax(out, "counter:" + value + "|" + counter, 2.5);
                    addMax(out, "raw:" + raw + counter, 1.8);
                    i = ci + 1;
                } else if (s.startsWith(MULTI_COUNTERS, ci)) {
                    addMax(out, "counter:" + value + "|page", 2.5);
                    addMax(out, "raw:" + raw + MULTI_COUNTERS, 1.8);
                    i = ci + MULTI_COUNTERS.length();
                } else if (isDigit(raw.charAt(0))) {
                    // English counter words after digits (e.g. "3 people", "25 minutes").
                    int j = ci;
                    int ws = j;
                    while (j < s.length() && s.charAt(j) >= 'a' && s.charAt(j) <= 'z') j++;
                    if (j > ws) {
                        String word = s.substring(ws, j);
                        if (EN_COUNTERS.contains(word)) {
                            addMax(out, "counter:" + value + "|" + word, 2.5);
                            addMax(out, "raw:" + raw + " " + word, 1.8);
                            i = j;
                        }
                    }
                }
                continue;
            }
            if (isKatakana(ch)) {
                int start = i;
                while (i < s.length() && isKatakana(s.charAt(i))) i++;
                String run = s.substring(start, i);
                if (run.codePointCount(0, run.length()) >= 2) addMax(out, "kata:" + run, 1.5);
                continue;
            }
            i++;
        }
        if (entities != null) for (String entity : entities) {
            if (entity == null || entity.isBlank()) continue;
            String e = normalize(entity).strip();
            if (e.isEmpty()) continue;
            addMax(out, "entity:" + e, 2.5);
            for (Map.Entry<String, Double> t : salient(entity, null).entrySet()) addMax(out, t.getKey(), t.getValue());
            for (String t : lexical(entity)) if (!isStopword(t) && !isHiraganaOnly(t) && t.length() > 1) addMax(out, "lex:" + t, 1.2);
        }
        return out;
    }

    private static void addMax(Map<String, Double> out, String key, double weight) {
        out.merge(key, weight, Math::max);
    }

    /** "千" -> "1000", "１０００" -> "1000", "3" -> "3"; invalid kanji runs return null. */
    public static String normalizeNumber(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        boolean digits = true;
        for (int i = 0; i < raw.length(); i++) if (!isDigit(raw.charAt(i))) { digits = false; break; }
        if (digits) {
            String trimmed = raw.replaceFirst("^0+", "");
            return trimmed.isEmpty() ? "0" : trimmed;
        }
        long value = kanjiValue(raw);
        return value < 0 ? null : Long.toString(value);
    }

    private static long kanjiValue(String raw) {
        long total = 0, section = 0, number = 0;
        boolean any = false;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '零' || c == '〇') { number = 0; any = true; continue; }
            int digit = "一二三四五六七八九".indexOf(c);
            if (digit >= 0) { number = digit + 1; any = true; continue; }
            long unit = switch (c) {
                case '十' -> 10; case '百' -> 100; case '千' -> 1000;
                case '万' -> 10000; case '億' -> 100000000L; default -> 0;
            };
            if (unit == 0) return -1;
            any = true;
            if (unit >= 10000) { section = (section + number) * unit; total += section; section = 0; }
            else section += (number == 0 ? 1 : number) * unit;
            number = 0;
        }
        return any ? total + section + number : -1;
    }

    public static boolean isCurrentCue(String query) {
        if (query == null || query.isBlank()) return false;
        String norm = normalize(query);
        String nospace = norm.replace(" ", "");
        for (String cue : JA_CURRENT_CUES) if (nospace.contains(normalize(cue))) return true;
        for (String sub : JA_CURRENT_SUBSTR) if (norm.contains(sub)) return true;
        for (String sub : EN_CURRENT_SUBSTR) if (norm.contains(sub)) return true;
        return false;
    }

    public static boolean isPastCue(String query) {
        if (query == null || query.isBlank()) return false;
        String norm = normalize(query);
        for (String sub : JA_PAST_SUBSTR) if (norm.contains(sub)) return true;
        for (String sub : EN_PAST_SUBSTR) if (norm.contains(sub)) return true;
        return false;
    }

    public static boolean isOpenItemCue(String query) {
        if (query == null) return false;
        String norm = normalize(query);
        for (String cue : new String[]{"予想", "約束", "目標", "未解決", "宿題", "気になって", "疑問", "prediction",
                "promise", "goal", "unresolved", "open question"}) if (norm.contains(cue)) return true;
        return false;
    }

    private static final String[] NEGATIONS = {"ない", "なかった", "じゃない", "ではない", "ません", "なかっ",
            " not ", "never", "no longer", "didn't", "doesn't", "don't", "isn't", "wasn't", "aren't", "weren't", "cannot"};

    public static boolean hasNegation(String raw) {
        if (raw == null) return false;
        String s = " " + normalize(raw).replace("。", " ").replace("、", " ") + " ";
        for (String n : NEGATIONS) if (s.contains(n)) return true;
        return false;
    }

    private static final String[] UPDATE_CUES = {" now ", " now,", " now.", "actually", "no longer", "changed to",
            "switched to", "instead", "currently", "nowadays", "these days", "anymore", "moved to", "started using",
            "stopped using", "recently", "up to date", "update:", "updated to", "now i", "i've switched", "i have switched"};

    /** Soft cue that a memory reports a newer state (used as a tiny tie-break; never treats a guess as fact). */
    public static boolean hasUpdateCue(String raw) {
        if (raw == null) return false;
        String s = " " + normalize(raw) + " ";
        for (String cue : UPDATE_CUES) if (s.contains(cue)) return true;
        return false;
    }
}
