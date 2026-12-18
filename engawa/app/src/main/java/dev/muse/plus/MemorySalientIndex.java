package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Stage 4/5 memory index: exact salient tokens (numbers, single kanji numerals, counters, proper nouns) plus a
 * compact inverted index. It fixes the Stage 4 failure where "千"/"零" could not match "千山" in a character bigram
 * index. Pure Java; small enough for tens of thousands of archived rows. Archive candidates are always rehydrated
 * and re-ranked together with active rows by {@link MemoryArchive}.
 */
final class MemorySalientIndex {
    private static final String KANJI = "零〇一二三四五六七八九十百千万億";
    private static final String COUNTERS = "人個回話章円秒分年度匹枚本冊時歳台件つ割倍階点文字羽頭着杯ページ";
    private final Map<String, Set<Long>> postings = new LinkedHashMap<>();
    private final Map<Long, Set<String>> docTokens = new LinkedHashMap<>();

    static Set<String> tokens(String text, List<String> entities) {
        Set<String> out = new LinkedHashSet<>();
        String s = text == null ? "" : Normalizer.normalize(text, Normalizer.Form.NFKC);
        for (int i = 0; i < s.length(); ) {
            char ch = s.charAt(i);
            if (isDigit(ch) || KANJI.indexOf(ch) >= 0) {
                int start = i;
                if (isDigit(ch)) while (i < s.length() && isDigit(s.charAt(i))) i++;
                else while (i < s.length() && KANJI.indexOf(s.charAt(i)) >= 0) i++;
                String raw = s.substring(start, i);
                String value = normalizeNumber(raw);
                if (value != null) {
                    out.add("num:" + value);
                    out.add("raw:" + raw.toLowerCase(Locale.ROOT));
                    if (i < s.length() && COUNTERS.indexOf(s.charAt(i)) >= 0) {
                        char counter = s.charAt(i);
                        out.add("counter:" + value + "|" + counter);
                        out.add("raw:" + (raw + counter).toLowerCase(Locale.ROOT));
                        i++;
                    }
                }
                continue;
            }
            if (isKatakana(ch)) {
                int start = i;
                while (i < s.length() && isKatakana(s.charAt(i))) i++;
                String run = s.substring(start, i);
                if (run.codePointCount(0, run.length()) >= 2) out.add("kata:" + run);
                continue;
            }
            if ((ch >= 'A' && ch <= 'Z') || (ch >= 'a' && ch <= 'z') || ch == '_') {
                int start = i;
                while (i < s.length() && (s.charAt(i) < 128 && (Character.isLetterOrDigit(s.charAt(i)) || s.charAt(i) == '_'))) i++;
                String word = s.substring(start, i).toLowerCase(Locale.ROOT);
                if (word.length() >= 2) out.add("word:" + word);
                continue;
            }
            i++;
        }
        if (entities != null) for (String entity : entities) {
            if (entity == null || entity.isBlank()) continue;
            String e = Normalizer.normalize(entity, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).strip();
            if (!e.isEmpty()) out.add("entity:" + e);
            out.addAll(tokens(entity, null));
        }
        return out;
    }

    static Set<String> tokens(String text) { return tokens(text, null); }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }
    private static boolean isKatakana(char c) { return c >= '\u30A0' && c <= '\u30FF'; }
    /** "千" -> "1000", "１０００" -> "1000", "3" -> "3"; invalid kanji runs return null. */
    static String normalizeNumber(String raw) {
        if (raw == null || raw.isEmpty()) return null;
        if (raw.chars().allMatch(c -> c >= '0' && c <= '9')) {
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

    synchronized void put(long id, String text, List<String> entities) {
        remove(id);
        Set<String> tokens = tokens(text, entities);
        if (tokens.isEmpty()) return;
        docTokens.put(id, tokens);
        for (String token : tokens) postings.computeIfAbsent(token, k -> new LinkedHashSet<>()).add(id);
    }

    synchronized void remove(long id) {
        Set<String> tokens = docTokens.remove(id);
        if (tokens == null) return;
        for (String token : tokens) {
            Set<Long> docs = postings.get(token);
            if (docs != null && docs.remove(id) && docs.isEmpty()) postings.remove(token);
        }
    }

    /** Candidate ids sharing at least one salient token; entity/counter/number tokens weigh more than words. */
    synchronized Map<Long, Double> search(String query, List<String> entities) {
        Map<Long, Double> scores = new LinkedHashMap<>();
        for (String token : tokens(query, entities)) {
            Set<Long> docs = postings.get(token);
            if (docs == null) continue;
            double weight = token.startsWith("entity:") ? 2.0 : token.startsWith("counter:") || token.startsWith("num:")
                    ? 2.0 : token.startsWith("kata:") ? 1.5 : 1.0;
            for (long id : docs) scores.merge(id, weight, Double::sum);
        }
        return scores;
    }

    /** True when the document has at least one of the given tokens (used for counter-constrained queries). */
    synchronized boolean hasAny(long id, Set<String> wanted) {
        Set<String> doc = docTokens.get(id);
        if (doc == null || wanted == null || wanted.isEmpty()) return false;
        for (String token : wanted) if (doc.contains(token)) return true;
        return false;
    }

    synchronized List<Long> candidates(String query, List<String> entities, int limit) {
        List<Map.Entry<Long, Double>> list = new ArrayList<>(search(query, entities).entrySet());
        list.sort((a, b) -> Double.compare(b.getValue(), a.getValue()));
        List<Long> out = new ArrayList<>();
        for (var entry : list) if (out.size() < limit) out.add(entry.getKey());
        return out;
    }

    synchronized int size() { return docTokens.size(); }
    synchronized int tokenCount() { return docTokens.values().stream().mapToInt(Set::size).sum(); }
    synchronized int postingCount() { return postings.values().stream().mapToInt(Set::size).sum(); }
    synchronized long estimatedBytes() {
        long bytes = 0;
        for (var e : postings.entrySet()) bytes += 40 + e.getKey().length() * 2 + e.getValue().size() * 8L;
        for (var e : docTokens.entrySet()) bytes += 24 + e.getValue().size() * 24L;
        return bytes;
    }
    synchronized void clear() { postings.clear(); docTokens.clear(); }
}
