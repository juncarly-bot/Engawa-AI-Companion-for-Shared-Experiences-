package dev.engawa.cognitive.graph;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Self-contained text utilities for graph memory: normalization, canonical content tokens (light stemming for Latin
 * words, character bigrams for CJK), stopwords, focus terms, sentence split, intent and answer-type cues. Kept
 * independent of the Stage 1-3 engines so the graph retrieval core can be ported or unit-tested alone.
 */
public final class GraphText {
    private GraphText() {}

    public static final Set<String> STOPWORDS = new HashSet<>(Arrays.asList(
            "a", "an", "the", "and", "or", "but", "if", "then", "than", "so", "of", "to", "in", "on", "at", "for",
            "with", "from", "by", "as", "about", "into", "over", "after", "before", "between", "during", "under",
            "again", "further", "once", "here", "there", "when", "where", "why", "how", "what", "which", "who",
            "whom", "whose", "this", "that", "these", "those", "is", "am", "are", "was", "were", "be", "been",
            "being", "have", "has", "had", "having", "do", "does", "did", "doing", "done", "will", "would", "shall",
            "should", "can", "could", "may", "might", "must", "i", "me", "my", "myself", "we", "our", "ours",
            "you", "your", "yours", "he", "him", "his", "she", "her", "hers", "it", "its", "they", "them",
            "their", "theirs", "some", "any", "all", "both", "each", "few", "more", "most", "other", "such",
            "only", "own", "same", "too", "very", "just", "also", "not", "no", "nor", "don", "didn", "doesn",
            "isn", "wasn", "weren", "won", "wouldn", "couldn", "shouldn", "ve", "ll", "re", "s", "t", "d", "m",
            "up", "out", "off", "down", "while", "because", "through", "within", "without", "still", "yet"));

    /** Question words and generic light verbs that should not count as evidence anchors (Stage3-like). */
    public static final Set<String> QA_STOP = new HashSet<>(Arrays.asList(
            "what", "when", "where", "who", "why", "how", "many", "much", "long", "often", "did", "do", "does",
            "have", "has", "had", "was", "were", "is", "are", "am", "be", "been", "being", "my", "me", "i", "you",
            "your", "we", "our", "they", "their", "he", "she", "it", "its", "the", "a", "an", "of", "in", "on", "at",
            "to", "for", "from", "with", "by", "about", "as", "and", "or", "but", "if", "so", "that", "this", "these",
            "those", "there", "here", "then", "than", "also", "just", "ever", "last", "first", "most", "more", "some",
            "any", "all", "total", "number", "time", "take", "took", "get", "got", "current", "currently", "recently",
            "started", "start", "gave", "give", "left", "add", "added", "old", "days", "day", "weeks", "week",
            "months", "month", "years", "year", "hours", "hour", "minutes", "minute", "tell", "know", "like", "think",
            "said", "say", "made", "make", "going", "went", "want", "need", "use", "used", "using", "really", "still",
            "even", "back", "around", "into", "over", "after", "before", "between", "again", "further", "once",
            "please", "remember", "mention", "mentioned", "recall", "kind", "type", "name", "named", "many", "much"));

    /** Frequent sentence-initial capitalised words that are not proper nouns by themselves. */
    public static final Set<String> COMMON_START = new HashSet<>(Arrays.asList(
            "the", "this", "that", "these", "those", "there", "here", "what", "when", "where", "who", "why", "how",
            "which", "if", "in", "on", "at", "for", "to", "of", "and", "but", "or", "so", "also", "yes", "no", "sure",
            "hi", "hello", "hey", "thanks", "thank", "congratulations", "congrats", "great", "good", "well", "based",
            "remember", "please", "let", "can", "could", "would", "should", "do", "does", "did", "have", "has", "had",
            "was", "were", "is", "are", "am", "will", "just", "now", "then", "after", "before", "once", "some", "many",
            "most", "more", "much", "a", "an", "as", "by", "from", "with", "about", "into", "over", "your", "our",
            "their", "his", "her", "its", "they", "he", "she", "him", "them", "us", "me", "we", "you", "i", "my",
            "one", "two", "three", "first", "second", "next", "finally", "however", "although", "while", "since",
            "because", "during", "absolutely", "certainly", "definitely", "unfortunately", "actually", "basically",
            "overall", "instead", "meanwhile", "additionally", "furthermore", "moreover", "therefore", "thus",
            "happy", "glad", "sorry", "nice", "awesome", "excellent", "perfect", "amazing", "wonderful", "fantastic",
            "considering", "looking", "given", "using", "making", "taking", "getting", "working", "trying", "here",
            "user", "assistant", "system", "note", "fact", "update", "question", "answer", "context", "summary"));

    private static final Pattern DATE_PATTERN = Pattern.compile(
            "(?s).*(\\b(19|20)\\d{2}\\b|\\b(january|february|march|april|may|june|july|august|september|october|november|december)\\b"
                    + "|\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b|\\byesterday\\b|\\btoday\\b|\\btomorrow\\b"
                    + "|\\bago\\b|\\blast (week|month|year)\\b|\\bnext (week|month|year)\\b"
                    + "|\\d+\\s*(day|days|week|weeks|month|months|year|years|hour|hours|minute|minutes)\\b"
                    + "|\\d{1,2}\\s*:\\s*\\d{2}\\b|\\d{1,2}\\s*(am|pm|a\\.m\\.|p\\.m\\.)\\b|o'clock|\\b(noon|midnight|morning|afternoon|evening)\\b).*");

    private static final String[] NUMBER_WORDS = {" one ", " two ", " three ", " four ", " five ", " six ", " seven ",
            " eight ", " nine ", " ten ", " eleven ", " twelve ", " twenty ", " thirty ", " hundred ", " thousand ",
            " dozen ", " once ", " twice ", " half ", " couple ", " several ", " few "};

    public static String normalize(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    public static boolean isCjk(int cp) {
        Character.UnicodeScript s = Character.UnicodeScript.of(cp);
        return s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA
                || s == Character.UnicodeScript.KATAKANA || s == Character.UnicodeScript.HANGUL || cp == 'ー';
    }

    public static boolean isCjkString(String t) {
        if (t == null || t.isEmpty()) return false;
        int cp = t.codePointAt(0);
        return isCjk(cp);
    }

    /** Light deterministic suffix folding for Latin words (shared by BM25, entities and focus coverage). */
    public static String stem(String w) {
        if (w == null) return "";
        String s = w;
        int n = s.length();
        if (n <= 3) return s;
        boolean latin = true;
        for (int i = 0; i < n; i++) {
            char c = s.charAt(i);
            if (c < 'a' || c > 'z') { latin = false; break; }
        }
        if (!latin) return s;
        if (s.endsWith("sses") && n > 5) s = s.substring(0, n - 2);
        else if (s.endsWith("ies") && n > 4) s = s.substring(0, n - 3) + "y";
        else if (s.endsWith("s") && !s.endsWith("ss") && !s.endsWith("us") && !s.endsWith("is") && n > 3) s = s.substring(0, n - 1);
        if (s.endsWith("ing") && s.length() > 5) {
            s = undouble(s.substring(0, s.length() - 3));
        } else if (s.endsWith("ed") && s.length() > 4) {
            s = undouble(s.substring(0, s.length() - 2));
        } else if (s.endsWith("ly") && s.length() > 4) {
            s = s.substring(0, s.length() - 2);
        }
        if (s.endsWith("e") && s.length() > 4) s = s.substring(0, s.length() - 1);
        return s;
    }

    private static String undouble(String s) {
        int n = s.length();
        if (n >= 2) {
            char a = s.charAt(n - 1), b = s.charAt(n - 2);
            if (a == b && a != 'l' && a != 's' && a != 'z') return s.substring(0, n - 1);
        }
        return s;
    }

    private static boolean isLatinLetterOrDigit(int cp) {
        if (cp >= 'a' && cp <= 'z') return true;
        if (cp >= 'A' && cp <= 'Z') return true;
        if (cp >= '0' && cp <= '9') return true;
        return cp >= 0xC0 && cp <= 0x24F && Character.isLetterOrDigit(cp); // Latin-1 / extended letters
    }

    private static String canonWord(String lower) {
        boolean allDigits = true, hasLetter = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c < '0' || c > '9') allDigits = false;
            if (c >= 'a' && c <= 'z') hasLetter = true;
        }
        if (allDigits) return lower;
        boolean allLatin = true;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) { allLatin = false; break; }
        }
        if (hasLetter && allLatin) return stem(lower);
        return lower;
    }

    /** All canonical tokens including stopwords (used by the focus-coverage helpers). */
    public static List<String> canonicalTokens(String text, boolean dropStopwords, boolean dropQaStop) {
        List<String> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        String t = normalize(text);
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        int n = t.length();
        for (int i = 0; i < n; ) {
            int cp = t.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjk(cp)) {
                if (latin.length() > 0) { flushLatin(latin, out, dropStopwords, dropQaStop); }
                cjk.appendCodePoint(cp);
            } else if (isLatinLetterOrDigit(cp)) {
                if (cjk.length() > 0) flushCjk(cjk, out, dropStopwords, dropQaStop);
                latin.appendCodePoint(cp);
            } else {
                if (latin.length() > 0) flushLatin(latin, out, dropStopwords, dropQaStop);
                if (cjk.length() > 0) flushCjk(cjk, out, dropStopwords, dropQaStop);
            }
        }
        if (latin.length() > 0) flushLatin(latin, out, dropStopwords, dropQaStop);
        if (cjk.length() > 0) flushCjk(cjk, out, dropStopwords, dropQaStop);
        return out;
    }

    private static void flushLatin(StringBuilder latin, List<String> out, boolean dropStop, boolean dropQa) {
        String w = latin.toString();
        latin.setLength(0);
        if (w.isEmpty()) return;
        String raw = w;
        if (raw.length() == 1 && raw.charAt(0) >= 'a' && raw.charAt(0) <= 'z') return;
        if (dropStop && STOPWORDS.contains(raw)) return;
        if (dropQa && QA_STOP.contains(raw)) return;
        String c = canonWord(raw);
        if (c.isEmpty()) return;
        if (c.length() == 1 && c.charAt(0) >= 'a' && c.charAt(0) <= 'z') return;
        out.add(c);
    }

    private static void flushCjk(StringBuilder cjk, List<String> out, boolean dropStop, boolean dropQa) {
        String run = cjk.toString();
        cjk.setLength(0);
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) {
            String s = run;
            if (dropStop && STOPWORDS.contains(s)) return;
            if (dropQa && QA_STOP.contains(s)) return;
            out.add(s);
            return;
        }
        for (int i = 0; i + 1 < cps.length; i++) out.add(new String(cps, i, 2));
    }

    /** Canonical content tokens (stopwords removed), with repeats. */
    public static List<String> terms(String text) {
        return canonicalTokens(text, true, false);
    }

    public static List<String> terms(String text, int maxChars) {
        if (text == null) return new ArrayList<>();
        if (maxChars > 0 && text.length() > maxChars) text = text.substring(0, maxChars);
        return terms(text);
    }

    /** Query focus terms: canonical tokens minus stopwords and question/generic light words; digits-only dropped. */
    public static LinkedHashSet<String> focusTerms(String query) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : canonicalTokens(query, true, true)) {
            boolean digits = true;
            for (int i = 0; i < t.length(); i++) if (t.charAt(i) < '0' || t.charAt(i) > '9') { digits = false; break; }
            if (digits) continue;
            if (t.length() <= 1) continue;
            out.add(t);
        }
        return out;
    }

    /** Raw lower-case token list (stopwords removed, no stemming) for diagnostics. */
    public static List<String> surfaceTerms(String text) {
        List<String> out = new ArrayList<>();
        if (text == null) return out;
        String t = normalize(text);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= t.length(); ) {
            int cp = i < t.length() ? t.codePointAt(i) : -1;
            if (cp >= 0 && (isLatinLetterOrDigit(cp) || isCjk(cp))) {
                sb.appendCodePoint(cp);
                i += Character.charCount(cp);
            } else {
                if (sb.length() > 0) {
                    String w = sb.toString(); sb.setLength(0);
                    if (!STOPWORDS.contains(w)) out.add(w);
                }
                if (cp < 0) break;
                i += Character.charCount(cp);
            }
        }
        return out;
    }

    public static List<String> sentences(String text) {
        if (text == null || text.isBlank()) return List.of();
        String[] parts = text.split("(?<=[.!?。！？\\n])\\s+|\\n+");
        List<String> out = new ArrayList<>();
        for (String p : parts) {
            String s = p.strip();
            if (!s.isEmpty()) out.add(s);
        }
        if (out.isEmpty()) out.add(text.strip());
        return out;
    }

    public static boolean hasNumber(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) if (Character.isDigit(text.charAt(i))) return true;
        String norm = " " + normalize(text) + " ";
        for (String w : NUMBER_WORDS) if (norm.contains(w)) return true;
        return false;
    }

    public static boolean hasDate(String text) {
        return text != null && DATE_PATTERN.matcher(normalize(text)).matches();
    }

    public static String intent(String question) {
        String nq = " " + normalize(question == null ? "" : question) + " ";
        if (nq.contains(" how many ") || nq.contains(" how much ") || nq.contains(" number of ") || nq.contains(" total "))
            return "NUMBER";
        if (nq.contains(" when ") || nq.contains(" what date ") || nq.contains(" what year ") || nq.contains(" which day ")
                || nq.contains(" what time ")) return "TIME";
        if (nq.contains(" how long ") || nq.contains(" how old ")) return "DURATION";
        return "FACT";
    }

    public static boolean answerTypePresent(String sentence, String intent) {
        if (intent == null) return true;
        switch (intent) {
            case "NUMBER":
            case "DURATION":
                return hasNumber(sentence);
            case "TIME":
                return hasDate(sentence);
            default:
                return true;
        }
    }

    public static String truncate(String s, int maxChars) {
        if (s == null) return "";
        if (maxChars > 0 && s.length() > maxChars) return s.substring(0, maxChars);
        return s;
    }
}
