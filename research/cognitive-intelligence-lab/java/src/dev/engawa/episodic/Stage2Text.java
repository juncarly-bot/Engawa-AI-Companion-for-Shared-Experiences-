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
 * Stage 2 multilingual text pipeline:
 * <ul>
 *   <li>Japanese orthographic cleanup (NFKC / width / case / variation selectors / long-vowel marks) and a loose
 *       kana channel (katakana→hiragana, ゔ→う, づ→ず, ぢ→じ, を→お, long vowel removed) for spelling variants.</li>
 *   <li>English Porter stemming ({@code st:} tokens).</li>
 *   <li>Dependency-free light Japanese morphological segmentation ({@code m:} tokens: kanji chunks, katakana runs).</li>
 *   <li>Bilingual synonym/concept tokens ({@code syn:}) from {@link SynonymLexicon}.</li>
 *   <li>Lightweight multilingual hashed subword/concept embedding (dimension 256 by default) using the hashing
 *       trick over character n-grams, token channels and concept tokens; zero model file, deterministic.</li>
 * </ul>
 * The embedding is an orthographic/lexical-semantic approximation, not a neural sentence encoder; the report states
 * this limitation explicitly.
 */
public final class Stage2Text {
    private Stage2Text() {}

    public static final class Config {
        public boolean jpNormalize = true;
        public boolean stemming = true;
        public boolean morphology = true;
        public boolean synonyms = true;
        public boolean particleSkip = true;
        public int embeddingDim = 256;

        public static Config full() { return new Config(); }

        public static Config legacy() {
            Config c = new Config();
            c.jpNormalize = false; c.stemming = false; c.morphology = false; c.synonyms = false;
            c.particleSkip = true; c.embeddingDim = 256;
            return c;
        }

        public Config copy() {
            Config c = new Config();
            c.jpNormalize = jpNormalize; c.stemming = stemming; c.morphology = morphology;
            c.synonyms = synonyms; c.particleSkip = particleSkip; c.embeddingDim = embeddingDim;
            return c;
        }
    }

    private static final Set<String> EN_STOP = new HashSet<>(Arrays.asList(
            "a", "an", "the", "and", "or", "but", "if", "then", "than", "so", "of", "to", "in", "on", "at", "for",
            "with", "from", "by", "as", "about", "into", "over", "after", "before", "between", "during", "under",
            "again", "further", "once", "here", "there", "when", "where", "why", "how", "what", "which", "who",
            "whom", "whose", "this", "that", "these", "those", "is", "am", "are", "was", "were", "be", "been",
            "being", "have", "has", "had", "having", "do", "does", "did", "doing", "will", "would", "shall",
            "should", "can", "could", "may", "might", "must", "i", "me", "my", "mine", "myself", "we", "our", "ours",
            "you", "your", "yours", "he", "him", "his", "she", "her", "hers", "it", "its", "they", "them",
            "their", "theirs", "some", "any", "all", "both", "each", "few", "more", "most", "other", "such",
            "only", "own", "same", "too", "very", "just", "also", "not", "no", "nor", "don", "didn", "doesn",
            "isn", "wasn", "weren", "won", "wouldn", "couldn", "shouldn", "ve", "ll", "re", "s", "t", "d", "m",
            "ever", "many", "much", "long", "often", "one", "two", "first", "last", "next", "tell", "say", "said",
            "get", "got", "give", "gave", "given", "take", "took", "make", "made", "know", "think", "thought",
            "want", "need", "like", "really", "still", "yet", "already", "now", "currently", "recently", "used"));

    public static String normalizeBase(String raw) {
        if (raw == null) return "";
        return Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    public static String normalizeIndex(String raw, Config cfg) {
        String s = normalizeBase(raw);
        if (cfg != null && cfg.jpNormalize) {
            StringBuilder b = new StringBuilder(s.length());
            char prev = 0;
            for (int i = 0; i < s.length(); i++) {
                char c = s.charAt(i);
                if (c == '\uFE0E' || c == '\uFE0F' || c == '\uFEFF' || c == '\u200B' || c == '\u200C' || c == '\u200D') continue;
                if (c == '\u301C' || c == '\uFF5E') c = 'ー';
                if (c == 'ー' && prev == 'ー') continue;
                b.append(c);
                prev = c;
            }
            s = b.toString().strip();
        } else {
            s = s.strip();
        }
        return s;
    }

    /**
     * Loose Japanese kana representation: katakana→hiragana, ゔ→う, づ→ず, ぢ→じ, を→お, long-vowel mark removed.
     * Applied to an already normalized (NFKC) string. Non-kana characters are preserved.
     */
    public static String looseJa(String normalized) {
        if (normalized == null) return "";
        StringBuilder b = new StringBuilder(normalized.length());
        for (int i = 0; i < normalized.length(); ) {
            int cp = normalized.codePointAt(i);
            i += Character.charCount(cp);
            if (cp >= 0x30A1 && cp <= 0x30F6) cp -= 0x60; // katakana -> hiragana
            else if (cp >= 0x30F7 && cp <= 0x30FA) cp -= 0x60; // va/vi/vu/ve/vo -> hiragana equivalents
            if (cp == 0x30FC || cp == 0x30FB) continue; // long vowel / middle dot
            if (cp == 0x3094) cp = 0x3046; // ゔ -> う
            else if (cp == 0x3065) cp = 0x305A; // づ -> ず
            else if (cp == 0x3062) cp = 0x3058; // ぢ -> じ
            else if (cp == 0x3092) cp = 0x304A; // を -> お
            b.appendCodePoint(cp);
        }
        return b.toString();
    }

    public static boolean isCjkCp(int cp) {
        Character.UnicodeScript s = Character.UnicodeScript.of(cp);
        return s == Character.UnicodeScript.HAN || s == Character.UnicodeScript.HIRAGANA
                || s == Character.UnicodeScript.KATAKANA || s == Character.UnicodeScript.HANGUL || cp == 'ー';
    }

    public static boolean isAsciiLetterOrDigit(int cp) {
        return (cp >= 'a' && cp <= 'z') || (cp >= 'A' && cp <= 'Z') || (cp >= '0' && cp <= '9');
    }

    private static final String PARTICLES = "のがはをにでともへや";

    /** Base tokens (no prefixes) exactly like Stage 1: CJK character bigrams, particle-skipped pairs, Latin words. */
    private static void baseTokens(String normalizedText, boolean particleSkip, List<String> out) {
        if (normalizedText == null || normalizedText.isEmpty()) return;
        StringBuilder latin = new StringBuilder();
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < normalizedText.length(); ) {
            int cp = normalizedText.codePointAt(i);
            i += Character.charCount(cp);
            if (isCjkCp(cp)) {
                flushLatin(latin, out);
                cjk.appendCodePoint(cp);
            } else if (isAsciiLetterOrDigit(cp)) {
                flushCjk(cjk, out, particleSkip);
                latin.appendCodePoint(cp);
            } else {
                flushLatin(latin, out);
                flushCjk(cjk, out, particleSkip);
            }
        }
        flushLatin(latin, out);
        flushCjk(cjk, out, particleSkip);
    }

    private static void flushLatin(StringBuilder latin, List<String> out) {
        if (latin.length() == 0) return;
        String w = latin.toString();
        latin.setLength(0);
        if (!w.isEmpty()) out.add(w);
    }

    private static void flushCjk(StringBuilder cjk, List<String> out, boolean particleSkip) {
        if (cjk.length() == 0) return;
        String run = cjk.toString();
        int[] cps = run.codePoints().toArray();
        if (cps.length == 1) { out.add(run); cjk.setLength(0); return; }
        for (int i = 0; i + 1 < cps.length; i++) out.add(new String(cps, i, 2));
        if (particleSkip) {
            for (int i = 1; i + 1 < cps.length; i++) {
                if (PARTICLES.indexOf(cps[i]) >= 0 && PARTICLES.indexOf(cps[i - 1]) < 0 && PARTICLES.indexOf(cps[i + 1]) < 0) {
                    out.add("s:" + new String(cps, i - 1, 1) + new String(cps, i + 1, 1));
                }
            }
        }
        cjk.setLength(0);
    }

    /** Light Japanese morphological token segmentation (kanji 2-char chunks, katakana runs >= 2). */
    public static List<String> morphTokens(String normalizedText) {
        List<String> out = new ArrayList<>();
        if (normalizedText == null || normalizedText.isEmpty()) return out;
        StringBuilder run = new StringBuilder();
        int runType = 0; // 1 = kanji, 2 = katakana
        for (int i = 0; i < normalizedText.length(); ) {
            int cp = normalizedText.codePointAt(i);
            i += Character.charCount(cp);
            int t = 0;
            if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.HAN) t = 1;
            else if (Character.UnicodeScript.of(cp) == Character.UnicodeScript.KATAKANA) t = 2;
            if (t != runType || t == 0) {
                if (run.length() > 0) flushMorphRun(run, runType, out);
                run.setLength(0);
                runType = t;
            }
            if (t != 0) run.appendCodePoint(cp);
        }
        if (run.length() > 0) flushMorphRun(run, runType, out);
        return out;
    }

    private static void flushMorphRun(StringBuilder run, int type, List<String> out) {
        String s = run.toString();
        int[] cps = s.codePoints().toArray();
        if (type == 1) { // kanji: deterministic 2-char chunks (last 1-char allowed)
            for (int i = 0; i < cps.length; i += 2) {
                int len = Math.min(2, cps.length - i);
                out.add("m:" + new String(cps, i, len));
            }
        } else if (type == 2 && cps.length >= 2) {
            out.add("m:" + s);
        }
    }

    public static final class Analysis {
        public String idx = "";
        public Map<String, Integer> lexCounts = new LinkedHashMap<>();
        public int lexLength;
        public Map<String, Double> salient = new LinkedHashMap<>();
        public Set<String> content = new LinkedHashSet<>();
        public Set<String> safeKeys = new LinkedHashSet<>();
        public float[] vec = new float[0];
    }

    /**
     * Single-pass analysis used on the hot indexing / demotion path: tokenizes once and derives lexical counts,
     * content keys, safe paraphrase keys, salient tokens and the hashed embedding without repeated tokenization.
     */
    public static Analysis analyze(String raw, List<String> entities, Config cfg) {
        if (cfg == null) cfg = Config.full();
        Analysis an = new Analysis();
        String idx = normalizeIndex(raw, cfg);
        an.idx = idx;
        if (!idx.isEmpty()) {
            List<String> base = new ArrayList<>();
            baseTokens(idx, cfg.particleSkip, base);
            List<String> tokens = new ArrayList<>(base);
            if (cfg.stemming) {
                for (String t : base) {
                    if (isLatinWord(t) && t.length() >= 3) {
                        String st = PorterStemmer.stem(t);
                        if (!st.equals(t)) tokens.add("st:" + st);
                    }
                }
            }
            List<String> morph = cfg.morphology ? morphTokens(idx) : List.of();
            tokens.addAll(morph);
            List<String> cal = cfg.jpNormalize ? calendarTokens(idx) : List.of();
            tokens.addAll(cal);
            if (cfg.jpNormalize) {
                String loose = looseJa(idx);
                if (!loose.equals(idx)) {
                    List<String> lt = new ArrayList<>();
                    baseTokens(loose, false, lt);
                    Set<String> seen = new LinkedHashSet<>();
                    for (String t : lt) {
                        boolean hasCjk = false;
                        for (int i = 0; i < t.length(); i++) if (t.charAt(i) > 127) { hasCjk = true; break; }
                        if (hasCjk && seen.add(t)) tokens.add("jn:" + t);
                    }
                }
            }
            Set<String> concepts = cfg.synonyms ? SynonymLexicon.concepts(idx) : Set.of();
            tokens.addAll(concepts);
            LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
            for (String t : tokens) counts.merge(t, 1, Integer::sum);
            an.lexCounts = counts;
            an.lexLength = tokens.size();

            LinkedHashSet<String> content = new LinkedHashSet<>();
            for (String t : base) {
                if (isStopword(t) || isPureHiragana(t)) continue;
                if (t.length() <= 1 && t.charAt(0) <= 127) continue;
                if (isLatinWord(t)) {
                    if (cfg.stemming && t.length() >= 3) content.add("lex:st:" + PorterStemmer.stem(t));
                    else content.add("lex:" + t);
                } else {
                    content.add("lex:" + t);
                }
            }
            for (String m : morph) content.add(m);
            for (String c : cal) content.add(c);
            for (String c : concepts) content.add(c);
            an.salient = Tokens.salient(raw, entities);
            for (String k : an.salient.keySet()) {
                if (k.startsWith("kata:") || k.startsWith("counter:") || k.startsWith("num:")) content.add(k);
            }
            an.content = content;
            an.safeKeys = SynonymLexicon.safeTokensInText(idx);

            int dim = Math.max(16, cfg.embeddingDim);
            float[] v = new float[dim];
            for (Map.Entry<String, Integer> e : counts.entrySet()) {
                String t = e.getKey();
                double tf = 1.0 + Math.log(e.getValue());
                addHashed(v, "t:" + t, channelWeight(t) * tf);
            }
            StringBuilder latin = new StringBuilder();
            int p = 0;
            while (p <= idx.length()) {
                int cp = p < idx.length() ? idx.codePointAt(p) : ' ';
                if (p < idx.length()) p += Character.charCount(cp);
                if (cp >= 'a' && cp <= 'z') {
                    latin.append((char) cp);
                } else {
                    if (latin.length() >= 4) {
                        String w = latin.toString();
                        String padded = "^" + w + "$";
                        for (int n = 3; n <= 4; n++) {
                            for (int j = 0; j + n <= padded.length(); j++) addHashed(v, "g" + n + ":" + padded.substring(j, j + n), 0.28);
                        }
                    }
                    latin.setLength(0);
                    if (p >= idx.length()) break;
                }
            }
            for (Map.Entry<String, Double> e : an.salient.entrySet()) {
                String k = e.getKey();
                if (k.startsWith("num:") || k.startsWith("counter:") || k.startsWith("raw:") || k.startsWith("entity:") || k.startsWith("kata:")) {
                    addHashed(v, "s:" + k, 0.6);
                }
            }
            double norm = 0;
            for (float x : v) norm += (double) x * x;
            norm = Math.sqrt(norm);
            if (norm > 1e-12) for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / norm);
            an.vec = v;
        } else {
            an.salient = Tokens.salient(raw, entities);
            an.vec = new float[Math.max(16, cfg.embeddingDim)];
            an.safeKeys = Set.of();
        }
        return an;
    }

    private static final java.util.regex.Pattern JA_WEEKDAY = java.util.regex.Pattern.compile("([\u6708\u706b\u6c34\u6728\u91d1\u571f\u65e5])\u66dc(?:\u65e5)?");

    /** Atomic calendar tokens (Japanese weekdays) so ??? and ??? never collide via a shared ? bigram. */
    public static List<String> calendarTokens(String normalizedText) {
        List<String> out = new ArrayList<>();
        if (normalizedText == null || normalizedText.isEmpty()) return out;
        java.util.regex.Matcher m = JA_WEEKDAY.matcher(normalizedText);
        Set<String> seen = new LinkedHashSet<>();
        while (m.find()) { String t = "cal:w" + m.group(1); if (seen.add(t)) out.add(t); }
        return out;
    }

    /** Adds channel tokens (stem, morphology, Japanese loose, synonym concepts) to a base token list. */
    public static List<String> lexical(String raw, Config cfg) {
        if (cfg == null) cfg = Config.full();
        String idx = normalizeIndex(raw, cfg);
        List<String> out = new ArrayList<>();
        if (idx.isEmpty()) return out;
        baseTokens(idx, cfg.particleSkip, out);
        if (cfg.stemming) {
            for (String t : new ArrayList<>(out)) {
                if (isLatinWord(t) && t.length() >= 3) {
                    String st = PorterStemmer.stem(t);
                    if (!st.equals(t)) out.add("st:" + st);
                }
            }
        }
        if (cfg.morphology) out.addAll(morphTokens(idx));
        if (cfg.jpNormalize) out.addAll(calendarTokens(idx));
        if (cfg.jpNormalize) {
            String loose = looseJa(idx);
            if (!loose.equals(idx)) {
                List<String> lt = new ArrayList<>();
                baseTokens(loose, false, lt);
                Set<String> seen = new LinkedHashSet<>();
                for (String t : lt) {
                    boolean hasCjk = false;
                    for (int i = 0; i < t.length(); i++) if (t.charAt(i) > 127) { hasCjk = true; break; }
                    if (hasCjk && seen.add(t)) out.add("jn:" + t);
                }
            }
        }
        if (cfg.synonyms) {
            for (String c : SynonymLexicon.concepts(idx)) out.add(c);
        }
        return out;
    }

    public static Map<String, Integer> lexicalCounts(String raw, Config cfg) {
        LinkedHashMap<String, Integer> counts = new LinkedHashMap<>();
        for (String t : lexical(raw, cfg)) counts.merge(t, 1, Integer::sum);
        return counts;
    }

    public static boolean isLatinWord(String t) {
        if (t == null || t.isEmpty()) return false;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9'))) return false;
        }
        return true;
    }

    public static boolean isPureHiragana(String t) {
        if (t == null || t.isEmpty()) return false;
        int n = 0;
        for (int i = 0; i < t.length(); ) {
            int cp = t.codePointAt(i);
            if (Character.UnicodeScript.of(cp) != Character.UnicodeScript.HIRAGANA) return false;
            i += Character.charCount(cp); n++;
        }
        return n > 0;
    }

    public static boolean isStopword(String token) {
        if (token == null || token.isEmpty()) return true;
        if (token.startsWith("st:") || token.startsWith("m:") || token.startsWith("jn:") || token.startsWith("syn:")) return false;
        if (EN_STOP.contains(token)) return true;
        if (token.length() == 1) {
            char c = token.charAt(0);
            if (c >= 'a' && c <= 'z') return true;
        }
        return false;
    }

    public static Map<String, Double> salient(String raw, List<String> entities) {
        return Tokens.salient(raw, entities);
    }

    /**
     * Canonical content tokens used for coverage/consolidation checks. Latin words use Porter stems; CJK retains
     * char bigrams/particle-skip pairs (and morphology tokens are represented separately via contentTokenList).
     */
    public static Set<String> contentTokens(String raw, List<String> entities, Config cfg) {
        LinkedHashSet<String> out = new LinkedHashSet<>();
        if (cfg == null) cfg = Config.full();
        String idx = normalizeIndex(raw, cfg);
        List<String> base = new ArrayList<>();
        baseTokens(idx, cfg.particleSkip, base);
        for (String t : base) {
            if (isStopword(t) || isPureHiragana(t)) continue;
            if (t.length() <= 1 && t.charAt(0) <= 127) continue;
            if (isLatinWord(t)) {
                if (cfg.stemming && t.length() >= 3) out.add("lex:st:" + PorterStemmer.stem(t));
                else out.add("lex:" + t);
            } else {
                out.add("lex:" + t);
            }
        }
        if (cfg.morphology) for (String m : morphTokens(idx)) out.add(m);
        if (cfg.jpNormalize) out.addAll(calendarTokens(idx));
        if (cfg.synonyms) for (String c : SynonymLexicon.concepts(idx)) out.add(c);
        for (Map.Entry<String, Double> e : Tokens.salient(raw, entities).entrySet()) {
            String k = e.getKey();
            if (k.startsWith("kata:") || k.startsWith("counter:") || k.startsWith("num:")) out.add(k);
        }
        return out;
    }

    // ------------------------------------------------------------------ lightweight multilingual embedding

    private static long fnv1a64(String s) {
        long h = 0xcbf29ce484222325L;
        for (int i = 0; i < s.length(); i++) {
            h ^= (s.charAt(i) & 0xff);
            h *= 0x100000001b3L;
        }
        // extra mixing for CJK code units
        h ^= (h >>> 33); h *= 0xff51afd7ed558ccdL; h ^= (h >>> 33); h *= 0xc4ceb9fe1a85ec53L; h ^= (h >>> 33);
        return h;
    }

    private static void addHashed(float[] v, String feature, double weight) {
        if (weight == 0 || v.length == 0) return;
        long h = fnv1a64(feature);
        int idx = (int) Math.floorMod(h, (long) v.length);
        double sign = ((h >>> 63) & 1L) == 0 ? 1.0 : -1.0;
        v[idx] += (float) (sign * weight);
    }

    private static double channelWeight(String token) {
        if (token.startsWith("syn:")) return 1.8;
        if (token.startsWith("st:")) return 0.55;
        if (token.startsWith("m:")) return 0.50;
        if (token.startsWith("jn:")) return 0.35;
        if (token.startsWith("s:")) return 0.25;
        if (token.length() == 1 || isLatinWord(token)) return 1.0;
        return 0.7; // CJK bigram
    }

    public static float[] embed(String raw, List<String> entities, Config cfg) {
        if (cfg == null) cfg = Config.full();
        int dim = Math.max(16, cfg.embeddingDim);
        float[] v = new float[dim];
        String idx = normalizeIndex(raw, cfg);
        if (idx.isEmpty()) return v;
        Map<String, Integer> counts = lexicalCounts(raw, cfg);
        for (Map.Entry<String, Integer> e : counts.entrySet()) {
            String t = e.getKey();
            double tf = 1.0 + Math.log(e.getValue());
            addHashed(v, "t:" + t, channelWeight(t) * tf);
        }
        // character n-grams for Latin words (morphological/typo tolerance)
        StringBuilder latin = new StringBuilder();
        int p = 0;
        while (p <= idx.length()) {
            int cp = p < idx.length() ? idx.codePointAt(p) : ' ';
            if (p < idx.length()) p += Character.charCount(cp);
            if (cp >= 'a' && cp <= 'z') {
                latin.append((char) cp);
            } else {
                if (latin.length() >= 4) {
                    String w = latin.toString();
                    String padded = "^" + w + "$";
                    for (int n = 3; n <= 4; n++) {
                        for (int j = 0; j + n <= padded.length(); j++) {
                            addHashed(v, "g" + n + ":" + padded.substring(j, j + n), 0.28);
                        }
                    }
                }
                latin.setLength(0);
                if (p >= idx.length()) break;
            }
        }
        // salient features (numbers, counters, katakana, entities)
        Map<String, Double> sal = Tokens.salient(raw, entities);
        for (Map.Entry<String, Double> e : sal.entrySet()) {
            String k = e.getKey();
            if (k.startsWith("num:") || k.startsWith("counter:") || k.startsWith("raw:") || k.startsWith("entity:") || k.startsWith("kata:")) {
                addHashed(v, "s:" + k, 0.6);
            }
        }
        double norm = 0;
        for (float x : v) norm += (double) x * x;
        norm = Math.sqrt(norm);
        if (norm > 1e-12) for (int i = 0; i < v.length; i++) v[i] = (float) (v[i] / norm);
        return v;
    }

    public static double cosine(float[] a, float[] b) {
        if (a == null || b == null || a.length == 0 || a.length != b.length) return 0;
        double d = 0;
        for (int i = 0; i < a.length; i++) d += (double) a[i] * b[i];
        return d;
    }

    public static float[] centroid(List<float[]> vecs) {
        if (vecs == null || vecs.isEmpty()) return new float[0];
        int dim = vecs.get(0).length;
        float[] c = new float[dim];
        for (float[] v : vecs) {
            if (v == null || v.length != dim) continue;
            for (int i = 0; i < dim; i++) c[i] += v[i];
        }
        double norm = 0;
        for (float x : c) norm += (double) x * x;
        norm = Math.sqrt(norm);
        if (norm > 1e-12) for (int i = 0; i < dim; i++) c[i] = (float) (c[i] / norm);
        else if (dim > 0) c[0] = 1f;
        return c;
    }
}
