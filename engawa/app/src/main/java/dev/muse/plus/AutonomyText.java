package dev.muse.plus;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Text and number helpers of the autonomous persona engine v3, matching the research implementation
 * (research/autonomous-engine/src/engawa_research/types.py) so that the Java port makes the same decisions.
 * Lengths and slices count Unicode code points like Python strings; tokens follow Python's {@code \w}.
 */
final class AutonomyText {
    static final Pattern PROTECTED_APP = Pattern.compile(
            "(bank|wallet|password|authenticator|payment|paypay|broker|finance|"
                    + "bitwarden|1password|keepass|keyguard|com\\.android\\.systemui|com\\.android\\.settings)",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);

    /** Python's clamp: non-finite values become the lower bound. */
    static double clamp(double value, double lo, double hi) {
        if (!Double.isFinite(value)) return lo;
        return Math.max(lo, Math.min(hi, value));
    }
    static double clamp(double value) { return clamp(value, 0.0, 1.0); }

    /** Python round(x, digits): exact binary value, ties to even. */
    static double round(double value, int digits) {
        if (!Double.isFinite(value)) return value;
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).doubleValue();
    }

    static boolean cjk(int cp) {
        return cp >= 0x3040 && cp <= 0x30ff || cp >= 0x3400 && cp <= 0x4dbf || cp >= 0x4e00 && cp <= 0x9fff;
    }

    /** Python str regex \w (alphanumeric per Unicode, plus underscore) or one of the CJK ranges. */
    static boolean word(int cp) {
        if (cp == '_' || cjk(cp)) return true;
        return switch (Character.getType(cp)) {
            case Character.UPPERCASE_LETTER, Character.LOWERCASE_LETTER, Character.TITLECASE_LETTER,
                    Character.MODIFIER_LETTER, Character.OTHER_LETTER, Character.DECIMAL_DIGIT_NUMBER,
                    Character.LETTER_NUMBER, Character.OTHER_NUMBER -> true;
            default -> false;
        };
    }

    static String normalize(String text) {
        return Normalizer.normalize(text, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
    }

    /** Word parts of length >= 2 after NFKC and lower-casing, as code point arrays. */
    private static List<int[]> parts(String text) {
        List<int[]> out = new ArrayList<>();
        if (text == null || text.isEmpty()) return out;
        int[] cps = normalize(text).codePoints().toArray();
        int start = -1;
        for (int i = 0; i <= cps.length; i++) {
            boolean w = i < cps.length && word(cps[i]);
            if (w && start < 0) start = i;
            else if (!w && start >= 0) {
                if (i - start >= 2) out.add(java.util.Arrays.copyOfRange(cps, start, i));
                start = -1;
            }
        }
        return out;
    }

    private static String str(int[] cps, int from, int to) { return new String(cps, from, to - from); }

    private static boolean hasCjk(int[] part) {
        for (int cp : part) if (cjk(cp)) return true;
        return false;
    }

    /** cjk_tokens: words plus CJK character bigrams, as an insertion-ordered set. */
    static Set<String> tokens(String text) {
        Set<String> out = new LinkedHashSet<>();
        for (int[] part : parts(text)) {
            out.add(str(part, 0, part.length));
            if (hasCjk(part)) for (int i = 0; i < part.length - 1; i++) out.add(str(part, i, i + 2));
        }
        return out;
    }

    /** token_list: the same tokens keeping repetitions (BM25 term frequencies). */
    static List<String> tokenList(String text) {
        List<String> out = new ArrayList<>();
        for (int[] part : parts(text)) {
            out.add(str(part, 0, part.length));
            if (hasCjk(part)) for (int i = 0; i < part.length - 1; i++) out.add(str(part, i, i + 2));
        }
        return out;
    }

    /** Word parts for the hashed embedding (same split as the tokenizer). */
    static List<String> words(String text) {
        List<String> out = new ArrayList<>();
        for (int[] part : parts(text)) out.add(str(part, 0, part.length));
        return out;
    }

    static double overlap(Set<String> a, Set<String> b) {
        if (a.isEmpty() || b.isEmpty()) return 0.0;
        int inter = 0;
        for (String t : a) if (b.contains(t)) inter++;
        int union = a.size() + b.size() - inter;
        return inter / (double) union;
    }

    static double jaccard(String left, String right) {
        if (left == null || right == null || left.isEmpty() || right.isEmpty()) return 0.0;
        return overlap(tokens(left), tokens(right));
    }

    /** Python len(text). */
    static int length(String text) { return text == null ? 0 : text.codePointCount(0, text.length()); }

    /** Python text[:n]. */
    static String head(String text, int n) {
        if (text == null) return "";
        int count = text.codePointCount(0, text.length());
        if (n >= count) return text;
        return text.substring(0, text.offsetByCodePoints(0, Math.max(0, n)));
    }

    /** Python str.strip() for the whitespace that occurs in screen text. */
    static String strip(String text) { return text == null ? "" : text.strip(); }

    static String rstrip(String text, String chars) {
        int end = text.length();
        while (end > 0) {
            int cp = text.codePointBefore(end);
            if (chars.indexOf(cp) < 0) break;
            end -= Character.charCount(cp);
        }
        return text.substring(0, end);
    }

    /** Python sorted() order for strings: by code point. */
    static final Comparator<String> CODE_POINT_ORDER = (a, b) -> {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            int x = a.codePointAt(i), y = b.codePointAt(j);
            if (x != y) return Integer.compare(x, y);
            i += Character.charCount(x);
            j += Character.charCount(y);
        }
        return Integer.compare(a.length() - i, b.length() - j);
    };

    static String md5Hex(String text) {
        try {
            byte[] d = MessageDigest.getInstance("MD5").digest(text.getBytes(StandardCharsets.UTF_8));
            StringBuilder out = new StringBuilder();
            for (byte b : d) out.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            return out.toString();
        } catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    /** Python format(value, ".2f") for diagnostic reason strings. */
    static String fixed(double value, int digits) {
        return new BigDecimal(value).setScale(digits, RoundingMode.HALF_EVEN).toPlainString();
    }

    private AutonomyText() {}
}
