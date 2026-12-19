package dev.muse.plus;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * In-process inverted index with Okapi BM25 over Japanese/Chinese character bigrams and Latin words.
 * Android's framework SQLite does not guarantee FTS5 and FTS4 has no ranking function or CJK tokenizer,
 * so ranking stays in Java and SQLite keeps the durable rows (see MEMORY_RESEARCH.md for the comparison).
 *
 * Score normalization follows mem0 (Apache-2.0, commit 50d6f4435b39a94fcc410fc25b45e237849d3bc5,
 * mem0/utils/scoring.py get_bm25_params and normalize_bm25): a logistic curve whose midpoint grows
 * with the number of query terms.
 */
final class MemoryIndex {
    static final double K1 = 1.2, B = 0.75;
    private final Map<String, Map<Long, Integer>> postings = new HashMap<>();
    private final Map<Long, Integer> lengths = new HashMap<>();
    private final Map<Long, String[]> docTerms = new HashMap<>();
    private long totalLength;

    /** Character bigrams for CJK runs and whole words for Latin and digits, with repetitions. */
    static List<String> terms(String raw) {
        List<String> out = new ArrayList<>();
        if (raw == null || raw.isEmpty()) return out;
        String text = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder latin = new StringBuilder(), cjk = new StringBuilder();
        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);
            Character.UnicodeScript script = Character.UnicodeScript.of(cp);
            boolean east = script == Character.UnicodeScript.HAN || script == Character.UnicodeScript.HIRAGANA
                    || script == Character.UnicodeScript.KATAKANA || script == Character.UnicodeScript.HANGUL || cp == 'ー';
            if (east) { flushLatin(latin, out); cjk.appendCodePoint(cp); }
            else if (Character.isLetterOrDigit(cp)) { flushCjk(cjk, out); latin.appendCodePoint(cp); }
            else { flushLatin(latin, out); flushCjk(cjk, out); }
        }
        flushLatin(latin, out);
        flushCjk(cjk, out);
        return out;
    }

    private static void flushLatin(StringBuilder latin, List<String> out) {
        if (latin.length() > 0) { out.add(latin.toString()); latin.setLength(0); }
    }

    private static void flushCjk(StringBuilder cjk, List<String> out) {
        if (cjk.length() == 0) return;
        String run = cjk.toString();
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) out.add(run);
        for (int i = 0; i + 1 < cps.length; i++) out.add(new String(cps, i, 2));
        // F-018: index Han unigrams too so a single-kanji query (鍵, 剣, 雨…) matches inside a longer CJK run.
        if (cps.length > 1) for (int cp : cps) {
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) out.add(new String(Character.toChars(cp)));
        }
        cjk.setLength(0);
    }

    synchronized void put(long id, String text) {
        remove(id);
        List<String> words = terms(text);
        if (words.isEmpty()) return;
        Map<String, Integer> counts = new HashMap<>();
        for (String w : words) counts.merge(w, 1, Integer::sum);
        counts.forEach((w, n) -> postings.computeIfAbsent(w, k -> new HashMap<>()).put(id, n));
        docTerms.put(id, counts.keySet().toArray(new String[0]));
        lengths.put(id, words.size());
        totalLength += words.size();
    }

    synchronized void remove(long id) {
        Integer length = lengths.remove(id);
        if (length == null) return;
        totalLength -= length;
        for (String term : docTerms.remove(id)) {
            Map<Long, Integer> docs = postings.get(term);
            if (docs != null && docs.remove(id) != null && docs.isEmpty()) postings.remove(term);
        }
    }

    synchronized int size() { return lengths.size(); }

    synchronized void clear() { postings.clear(); lengths.clear(); docTerms.clear(); totalLength = 0; }

    /** Raw BM25 scores of every document sharing at least one term with the query. */
    synchronized Map<Long, Double> search(String query) {
        Map<Long, Double> scores = new HashMap<>();
        if (lengths.isEmpty()) return scores;
        double average = (double) totalLength / lengths.size();
        for (String term : new java.util.LinkedHashSet<>(terms(query))) {
            Map<Long, Integer> docs = postings.get(term);
            if (docs == null) continue;
            double idf = Math.log(1 + (lengths.size() - docs.size() + .5) / (docs.size() + .5));
            for (Map.Entry<Long, Integer> e : docs.entrySet()) {
                double tf = e.getValue(), length = lengths.get(e.getKey());
                double part = idf * tf * (K1 + 1) / (tf + K1 * (1 - B + B * length / average));
                scores.merge(e.getKey(), part, Double::sum);
            }
        }
        return scores;
    }

    /** mem0 get_bm25_params: longer queries reach higher raw scores, so the midpoint moves up. */
    static double[] sigmoidParams(int queryTerms) {
        if (queryTerms <= 3) return new double[]{5, .7};
        if (queryTerms <= 6) return new double[]{7, .6};
        if (queryTerms <= 9) return new double[]{9, .5};
        if (queryTerms <= 15) return new double[]{10, .5};
        return new double[]{12, .5};
    }

    static double normalize(double raw, int queryTerms) {
        if (raw <= 0) return 0;
        double[] p = sigmoidParams(queryTerms);
        return 1 / (1 + Math.exp(-p[1] * (raw - p[0])));
    }

    /**
     * CJK bigram queries produce many more terms than English lemmas, so the term count passed to the
     * sigmoid is the number of distinct query terms divided by two (measured in NarrativeBench).
     */
    static int effectiveTerms(String query) {
        return Math.max(1, (int) terms(query).stream().distinct().count() / 2);
    }
}
