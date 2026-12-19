package dev.engawa.world;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Text normalisation and lexical similarity mirroring dwb/text.py. */
public final class TextUtil {
    private TextUtil() {}

    public static String normalize(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char c : s.toLowerCase().toCharArray()) {
            if (c == '\u3000' || Character.isWhitespace(c)) b.append(' '); else b.append(c);
        }
        return b.toString().replaceAll(" +", " ").trim();
    }

    static boolean eastAsian(char c) {
        return (c >= 0x4E00 && c <= 0x9FFF) || (c >= 0x3040 && c <= 0x30FF) || (c >= 0xAC00 && c <= 0xD7AF) || c == 0x30FC;
    }

    public static List<String> tokens(String text) {
        String t = normalize(text);
        List<String> out = new ArrayList<>();
        StringBuilder latin = new StringBuilder(), cjk = new StringBuilder();
        for (char ch : (t + " ").toCharArray()) {
            if (eastAsian(ch)) {
                flush(latin, cjk, out); cjk.append(ch);
            } else if (Character.isLetterOrDigit(ch)) {
                flush(latin, cjk, out); latin.append(ch);
            } else flush(latin, cjk, out);
        }
        return out;
    }

    private static void flush(StringBuilder latin, StringBuilder cjk, List<String> out) {
        if (latin.length() > 0) { out.add(latin.toString()); latin.setLength(0); }
        if (cjk.length() > 0) {
            String s = cjk.toString();
            if (s.length() == 1) out.add(s);
            else for (int i = 0; i + 1 < s.length(); i++) out.add(s.substring(i, i + 2));
            cjk.setLength(0);
        }
    }

    public static Set<String> set(List<String> l) { return new LinkedHashSet<>(l); }

    public static double jaccard(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int inter = 0; for (String x : a) if (b.contains(x)) inter++;
        return inter / (double) (a.size() + b.size() - inter);
    }

    public static double overlap(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int inter = 0; for (String x : a) if (b.contains(x)) inter++;
        return inter / (double) Math.min(a.size(), b.size());
    }

    private static Set<String> charNgrams(String s, int n) {
        String t = normalize(s).replace(" ", "");
        Set<String> out = new LinkedHashSet<>();
        for (int i = 0; i + n <= t.length(); i++) out.add(t.substring(i, i + n));
        return out;
    }

    public static double similarity(String a, String b) {
        if (a == null || b == null || a.isEmpty() || b.isEmpty()) return 0.0;
        String na = normalize(a), nb = normalize(b);
        if (na.equals(nb)) return 1.0;
        if (na.contains(nb) || nb.contains(na)) return 0.92;
        Set<String> ta = set(tokens(na)), tb = set(tokens(nb));
        double j = jaccard(ta, tb), oc = overlap(ta, tb), cg = jaccard(charNgrams(na, 2), charNgrams(nb, 2));
        return Math.max(Math.max(j, 0.75 * oc), 0.6 * cg);
    }
}
