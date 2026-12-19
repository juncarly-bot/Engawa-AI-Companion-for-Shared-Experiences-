package dev.engawa.cognitive.graph;

import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lightweight, deterministic entity extractor used instead of an LLM OpenIE / NER model.
 * Produces two entity types:
 * <ul>
 *   <li>{@code proper}: capitalised phrases and acronyms ("Business Administration", "Fitbit Inspire HR") with
 *       weight 2.0, or single proper-like tokens with weight 1.5.</li>
 *   <li>{@code term}: canonical stemmed content words (and CJK bigrams) with weight 1.0. These act as concept
 *       nodes so free-text queries can seed the graph even when they contain no named entity.</li>
 * </ul>
 * Single capitalised tokens at sentence start are ignored when they are common sentence openers.
 */
public final class EntityExtractor {
    private EntityExtractor() {}

    private static final int LATIN = 0, CJK = 1;

    private static final class Tok {
        String raw, lower;
        int type, start, end;
        boolean sentenceStart;
    }

    public static List<Mention> extractPassage(String text, int maxMentions) {
        return extract(text, maxMentions, false);
    }

    public static List<Mention> extractQuery(String query, int maxMentions) {
        return extract(query, maxMentions, true);
    }

    private static boolean isLatinWordCp(int cp) {
        if ((cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9')) return true;
        return cp >= 0xC0 && cp <= 0x24F && Character.isLetterOrDigit(cp);
    }

    private static List<Tok> scan(String text) {
        String t = Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFKC);
        List<Tok> out = new ArrayList<>();
        int n = t.length();
        boolean sentenceStart = true;
        StringBuilder buf = new StringBuilder();
        int i = 0;
        while (i <= n) {
            int cp = i < n ? t.codePointAt(i) : -1;
            boolean cjk = cp >= 0 && GraphText.isCjk(cp);
            boolean lat = cp >= 0 && isLatinWordCp(cp);
            if (cjk || lat) {
                int type = cjk ? CJK : LATIN;
                int start = i;
                buf.setLength(0);
                while (i < n) {
                    int c2 = t.codePointAt(i);
                    if (type == LATIN ? isLatinWordCp(c2) : GraphText.isCjk(c2)) {
                        buf.appendCodePoint(c2);
                        i += Character.charCount(c2);
                    } else break;
                }
                Tok tk = new Tok();
                tk.raw = buf.toString();
                tk.lower = tk.raw.toLowerCase(java.util.Locale.ROOT);
                tk.type = type;
                tk.start = start;
                tk.end = i;
                tk.sentenceStart = sentenceStart;
                out.add(tk);
                sentenceStart = false;
                continue;
            }
            if (cp < 0) break;
            if (cp == '.' || cp == '!' || cp == '?' || cp == '\n' || cp == '\r' || cp == ';' || cp == ':' || cp == '。' || cp == '！' || cp == '？') {
                sentenceStart = true;
            }
            i += Character.charCount(cp);
        }
        return out;
    }

    private static boolean allCaps(String w) {
        boolean letter = false;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (Character.isLetter(c)) {
                letter = true;
                if (!Character.isUpperCase(c)) return false;
            }
        }
        return letter && w.length() >= 2;
    }

    private static boolean hasUpper(String w) {
        for (int i = 0; i < w.length(); i++) if (Character.isUpperCase(w.charAt(i))) return true;
        return false;
    }

    private static boolean hasLower(String w) {
        for (int i = 0; i < w.length(); i++) if (Character.isLowerCase(w.charAt(i))) return true;
        return false;
    }

    private static boolean isProperCap(String w) {
        if (w.isEmpty()) return false;
        return Character.isUpperCase(w.codePointAt(0)) && w.length() >= 2 && hasLower(w);
    }

    private static boolean isCommon(String lower) {
        return GraphText.STOPWORDS.contains(lower) || GraphText.COMMON_START.contains(lower) || GraphText.QA_STOP.contains(lower);
    }

    private static void putMention(LinkedHashMap<String, Mention> map, String name, String type, double weight) {
        if (name == null || name.isEmpty()) return;
        Mention ex = map.get(name);
        if (ex == null) {
            map.put(name, new Mention(name, type, weight));
        } else {
            if (type.equals("proper") && !ex.type.equals("proper")) ex.type = "proper";
            double w = Math.max(ex.weight, weight) + 0.25 * Math.min(ex.weight, weight);
            ex.weight = Math.min(3.0, w);
        }
    }

    private static List<Mention> extract(String text, int maxMentions, boolean isQuery) {
        LinkedHashMap<String, Mention> map = new LinkedHashMap<>();
        if (text == null || text.isEmpty()) return new ArrayList<>();
        String norm = Normalizer.normalize(text, Normalizer.Form.NFKC);
        List<Tok> toks = scan(norm);
        int m = toks.size();
        // 1. proper phrases: runs of capitalised/acronym tokens separated only by whitespace
        int i = 0;
        while (i < m) {
            Tok tk = toks.get(i);
            if (tk.type != LATIN || !properLike(tk, isQuery)) { i++; continue; }
            List<Tok> run = new ArrayList<>();
            run.add(tk);
            int j = i + 1;
            while (j < m) {
                Tok prev = toks.get(j - 1), cur = toks.get(j);
                if (cur.type != LATIN || !properLike(cur, isQuery)) break;
                String gap = norm.substring(Math.min(prev.end, norm.length()), Math.min(cur.start, norm.length()));
                boolean ws = !gap.isEmpty() && gap.length() <= 2;
                for (int k = 0; k < gap.length(); k++) if (!Character.isWhitespace(gap.charAt(k))) { ws = false; break; }
                if (!ws) break;
                run.add(cur);
                j++;
            }
            // trim leading/trailing common words (e.g. "The Business Administration")
            int lo = 0, hi = run.size() - 1;
            while (lo <= hi && isCommon(run.get(lo).lower)) lo++;
            while (hi >= lo && isCommon(run.get(hi).lower)) hi--;
            int len = hi - lo + 1;
            if (len >= 2) {
                StringBuilder phrase = new StringBuilder();
                for (int k = lo; k <= hi; k++) {
                    if (k > lo) phrase.append(' ');
                    phrase.append(run.get(k).lower);
                }
                putMention(map, phrase.toString(), "proper", 2.0);
                for (int k = lo; k <= hi; k++) addTerm(map, run.get(k));
            } else if (len == 1) {
                Tok t = run.get(lo);
                boolean ok;
                if (isQuery) {
                    ok = !isCommon(t.lower) || t.lower.equals("may");
                } else if (allCaps(t.raw) || (hasUpper(t.lower) && hasLower(t.lower) && !Character.isUpperCase(t.raw.charAt(0)))) {
                    ok = true;
                } else if (!t.sentenceStart) {
                    ok = true;
                } else {
                    ok = !isCommon(t.lower) && t.lower.length() >= 3;
                }
                if (ok) putMention(map, t.lower, "proper", 1.5);
            }
            i = j;
        }
        // 2. term (concept) mentions from all tokens
        for (Tok tk : toks) {
            if (tk.type == LATIN) addTerm(map, tk);
            else if (tk.type == CJK) addCjkTerms(map, tk.raw);
        }
        List<Mention> out = new ArrayList<>(map.values());
        if (maxMentions > 0 && out.size() > maxMentions) {
            List<Integer> idx = new ArrayList<>(out.size());
            for (int k = 0; k < out.size(); k++) idx.add(k);
            idx.sort(Comparator.<Integer>comparingDouble(k -> -out.get(k).weight).thenComparingInt(k -> k));
            List<Mention> kept = new ArrayList<>(maxMentions);
            for (int k = 0; k < maxMentions; k++) kept.add(out.get(idx.get(k)));
            return kept;
        }
        return out;
    }

    private static boolean properLike(Tok tk, boolean isQuery) {
        String raw = tk.raw;
        if (raw.length() < 2) return false;
        if (allCaps(raw) && raw.length() >= 2) return true;
        if (isProperCap(raw)) return true;
        // mixed-case brand names such as iPhone / eBay
        return !Character.isUpperCase(raw.codePointAt(0)) && hasUpper(raw) && hasLower(raw);
    }

    private static void addTerm(LinkedHashMap<String, Mention> map, Tok tk) {
        String raw = tk.raw, lower = tk.lower;
        if (raw.length() < 3) return;
        if (GraphText.STOPWORDS.contains(lower) || GraphText.QA_STOP.contains(lower)) return;
        if (GraphText.COMMON_START.contains(lower)) return;
        boolean allDigits = true, hasDigit = false;
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (c >= '0' && c <= '9') hasDigit = true; else allDigits = false;
        }
        if (allDigits || hasDigit) return;
        String canon = GraphText.stem(lower);
        if (canon.length() < 3) return;
        putMention(map, canon, "term", 1.0);
    }

    private static void addCjkTerms(LinkedHashMap<String, Mention> map, String run) {
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) {
            if (!GraphText.STOPWORDS.contains(run)) putMention(map, run, "term", 1.0);
            return;
        }
        for (int i = 0; i + 1 < cps.length; i++) {
            String bg = new String(cps, i, 2);
            putMention(map, bg, "term", 1.0);
        }
    }
}
