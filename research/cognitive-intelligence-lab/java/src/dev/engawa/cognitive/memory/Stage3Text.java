package dev.engawa.cognitive.memory;

import dev.engawa.episodic.PorterStemmer;
import dev.engawa.episodic.Stage2Text;
import dev.engawa.episodic.Tokens;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/** Text helpers for Stage 3: tokenizer channels, focus terms, salience, date tokens, intent and sentence split. */
public final class Stage3Text {
    private Stage3Text() {}

    public static final String[] MONTHS = {"january", "february", "march", "april", "may", "june", "july",
            "august", "september", "october", "november", "december"};
    public static final String[] WEEKDAYS = {"monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday"};

    /** Generic question words / light verbs that should not count as evidence anchors in verification. */
    public static final Set<String> QA_STOP = new HashSet<>(java.util.Arrays.asList(
            "what", "when", "where", "who", "whom", "whose", "which", "why", "how", "many", "much", "long", "often",
            "did", "do", "does", "have", "has", "had", "was", "were", "is", "are", "am", "be", "been", "being",
            "my", "me", "i", "you", "your", "we", "our", "they", "their", "he", "she", "it", "its", "the", "a", "an",
            "of", "in", "on", "at", "to", "for", "from", "with", "by", "about", "as", "and", "or", "but", "if", "so",
            "that", "this", "these", "those", "there", "here", "then", "than", "also", "just", "ever", "last", "first",
            "most", "more", "some", "any", "all", "total", "number", "times", "time", "take", "took", "get", "got",
            "current", "currently", "recently", "started", "start", "gave", "give", "left", "add", "added", "old",
            "days", "day", "weeks", "week", "months", "month", "years", "year", "hours", "hour", "minutes", "minute",
            "tell", "know", "like", "think", "said", "say", "made", "make", "going", "went", "want", "need", "use",
            "used", "using", "really", "still", "even", "back", "around", "into", "over", "after", "before", "between",
            "again", "further", "once", "here", "why", "please", "remember", "mention", "mentioned", "recall"));

    public static Stage2Text.Config s2Config(Stage3Config cfg) {
        Stage2Text.Config c = Stage2Text.Config.full();
        c.stemming = cfg.enableStemming;
        c.morphology = cfg.enableMorphology;
        c.synonyms = cfg.enableSynonyms;
        c.jpNormalize = cfg.enableJapaneseNormalization;
        return c;
    }

    public static List<String> p9Tokens(String text) {
        return Tokens.lexicalPhase9(text == null ? "" : text);
    }

    public static List<String> s2Tokens(String text, Stage2Text.Config sc) {
        return Stage2Text.lexical(text == null ? "" : text, sc);
    }

    public static Map<String, Integer> counts(List<String> toks) {
        Map<String, Integer> m = new LinkedHashMap<>();
        for (String t : toks) m.merge(t, 1, Integer::sum);
        return m;
    }

    public static boolean isP9BaseToken(String t) {
        if (t == null || t.isEmpty()) return false;
        return !(t.startsWith("st:") || t.startsWith("m:") || t.startsWith("jn:") || t.startsWith("syn:") || t.startsWith("s:"));
    }

    public static double channelWeight(String t) {
        if (t.startsWith("syn:")) return 1.15;
        if (t.startsWith("st:")) return 0.85;
        if (t.startsWith("m:")) return 0.75;
        if (t.startsWith("jn:")) return 0.55;
        if (t.startsWith("s:")) return 0.25;
        return 1.0;
    }

    public static void addDateTokens(Map<String, Integer> tf, Set<String> content, int[] len, long epochMs) {
        if (epochMs <= 0) return;
        ZonedDateTime z = Instant.ofEpochMilli(epochMs).atZone(ZoneOffset.UTC);
        String[] toks = {
                "date:month:" + MONTHS[z.getMonthValue() - 1],
                "date:weekday:" + WEEKDAYS[z.getDayOfWeek().getValue() - 1],
                "date:year:" + z.getYear(),
                "date:ym:" + z.getYear() + "-" + z.getMonthValue()
        };
        for (String t : toks) {
            tf.merge(t, 1, Integer::sum);
            if (content != null) content.add(t);
            if (len != null) len[0]++;
        }
    }

    public static Set<String> salientKeys(String text) {
        return Tokens.salient(text, null).keySet();
    }

    public static boolean hasNumber(String text) {
        if (text == null) return false;
        for (int i = 0; i < text.length(); i++) if (Character.isDigit(text.charAt(i))) return true;
        String norm = " " + Tokens.normalize(text) + " ";
        for (String w : new String[]{" one ", " two ", " three ", " four ", " five ", " six ", " seven ", " eight ", " nine ",
                " ten ", " eleven ", " twelve ", " twenty ", " thirty ", " hundred ", " thousand ", " dozen ", " once ",
                " twice ", " half ", " couple ", " several ", " few "}) if (norm.contains(w)) return true;
        return false;
    }

    private static final java.util.regex.Pattern DATE_PATTERN = java.util.regex.Pattern.compile(
            "(?s).*(\\b(19|20)\\d{2}\\b|\\b(january|february|march|april|may|june|july|august|september|october|november|december)\\b" +
                    "|\\b(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\\b|\\byesterday\\b|\\btoday\\b|\\btomorrow\\b" +
                    "|\\bago\\b|\\blast (week|month|year)\\b|\\bnext (week|month|year)\\b|\\d+\\s*(day|days|week|weeks|month|months|year|years|hour|hours|minute|minutes)\\b" +
                    "|\\d{1,2}\\s*:\\s*\\d{2}\\b|\\d{1,2}\\s*(am|pm|a\\.m\\.|p\\.m\\.)\\b|o'clock|\\b(noon|midnight|morning|afternoon|evening)\\b).*");

    public static boolean hasDate(String text) {
        return text != null && DATE_PATTERN.matcher(Tokens.normalize(text)).matches();
    }

    public static String intent(String question) {
        String nq = " " + Tokens.normalize(question == null ? "" : question) + " ";
        if (nq.contains(" how many ") || nq.contains(" how much ") || nq.contains(" number of ") || nq.contains(" total "))
            return "NUMBER";
        if (nq.contains(" when ") || nq.contains(" what date ") || nq.contains(" what year ") || nq.contains(" which day ")
                || nq.contains(" what time "))
            return "TIME";
        if (nq.contains(" how long ") || nq.contains(" how old "))
            return "DURATION";
        return "FACT";
    }

    public static Set<String> focusTokens(String question, Stage2Text.Config sc) {
        // base Phase-9 tokens for anchors (no expansion tokens), with question words / generic verbs removed
        LinkedHashSet<String> out = new LinkedHashSet<>();
        for (String t : Tokens.lexicalPhase9(question == null ? "" : question)) {
            if (Tokens.isStopword(t) || QA_STOP.contains(t)) continue;
            if (t.chars().allMatch(Character::isDigit)) continue;
            if (t.length() <= 1) continue;
            out.add(t);
        }
        return out;
    }

    /** Proper phrases made of 2+ consecutive capitalized words in the raw question. */
    public static List<String> properPhrases(String question) {
        List<String> out = new ArrayList<>();
        if (question == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile(
                "\\b([A-Z][A-Za-z0-9'_-]+(?:\\s+[A-Z][A-Za-z0-9'_-]+)+)\\b").matcher(question);
        while (m.find()) out.add(m.group(1).toLowerCase(Locale.ROOT));
        return out;
    }

    public static List<String> properWords(String question) {
        List<String> out = new ArrayList<>();
        if (question == null) return out;
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9'_-]+").matcher(question);
        while (m.find()) {
            String w = m.group();
            boolean first = m.start() == 0 || (m.start() > 0 && ".?!".indexOf(question.charAt(m.start() - 1)) >= 0);
            if (!first && Character.isUpperCase(w.charAt(0)) && w.length() >= 2) out.add(w.toLowerCase(Locale.ROOT));
            if (w.length() >= 2 && w.equals(w.toUpperCase(Locale.ROOT)) && !w.equals(w.toLowerCase(Locale.ROOT)))
                out.add(w.toLowerCase(Locale.ROOT));
        }
        return out;
    }

    public static List<String> sentenceSplit(String text) {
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

    public static double sigmoid(double raw, int queryTerms) {
        double mid, slope;
        if (queryTerms <= 3) { mid = 5; slope = .7; }
        else if (queryTerms <= 6) { mid = 7; slope = .6; }
        else if (queryTerms <= 9) { mid = 9; slope = .5; }
        else if (queryTerms <= 15) { mid = 10; slope = .5; }
        else { mid = 12; slope = .5; }
        return 1 / (1 + Math.exp(-slope * (raw - mid)));
    }

    /** Cheap stem-based token set used for optional char/stem route comparisons. */
    public static Set<String> wordStemSet(String text) {
        Set<String> out = new HashSet<>();
        for (String t : Tokens.lexicalPhase9(text)) {
            if (Tokens.isStopword(t)) continue;
            if (Stage2Text.isLatinWord(t) && t.length() >= 3) out.add("st:" + PorterStemmer.stem(t));
            else out.add(t);
        }
        return out;
    }
}
