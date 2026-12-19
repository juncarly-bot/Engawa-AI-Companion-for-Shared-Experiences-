package dev.engawa.episodic;

/**
 * Classic Porter (1980) English stemmer, pure Java, ASCII letters only.
 * Implemented from the published algorithm (steps 1a/1b/1c, 2, 3, 4, 5a/5b) for lightweight on-device use.
 * Words shorter than 3 characters or containing non a-z characters are returned unchanged by {@link #stem(String)}.
 */
public final class PorterStemmer {
    private PorterStemmer() {}

    public static String stem(String word) {
        if (word == null) return "";
        String w = word.toLowerCase(java.util.Locale.ROOT);
        if (w.length() < 3) return w;
        for (int i = 0; i < w.length(); i++) {
            char c = w.charAt(i);
            if (c < 'a' || c > 'z') return w;
        }
        char[] b = new char[w.length() + 8];
        for (int i = 0; i < w.length(); i++) b[i] = w.charAt(i);
        int[] k = {w.length() - 1};
        step1ab(b, k);
        step1c(b, k);
        step2(b, k);
        step3(b, k);
        step4(b, k);
        step5(b, k);
        return new String(b, 0, k[0] + 1);
    }

    private static boolean cons(char[] b, int i) {
        switch (b[i]) {
            case 'a': case 'e': case 'i': case 'o': case 'u': return false;
            case 'y': return i == 0 || !cons(b, i - 1);
            default: return true;
        }
    }

    /** Number of consonant-vowel sequences in b[0..j]. */
    private static int m(char[] b, int j) {
        int n = 0, i = 0;
        while (true) {
            if (i > j) return n;
            if (!cons(b, i)) break;
            i++;
        }
        i++;
        while (true) {
            while (true) {
                if (i > j) return n;
                if (cons(b, i)) break;
                i++;
            }
            i++;
            n++;
            while (true) {
                if (i > j) return n;
                if (!cons(b, i)) break;
                i++;
            }
            i++;
        }
    }

    private static boolean vowelInStem(char[] b, int j) {
        for (int i = 0; i <= j; i++) if (!cons(b, i)) return true;
        return false;
    }

    private static boolean doubleC(char[] b, int j) {
        if (j < 1) return false;
        return b[j] == b[j - 1] && cons(b, j);
    }

    /** True if b[i-2..i] is consonant-vowel-consonant and b[i] is not w, x or y. */
    private static boolean cvc(char[] b, int i) {
        if (i < 2 || !cons(b, i - 2) || cons(b, i - 1) || !cons(b, i)) return false;
        char c = b[i];
        return c != 'w' && c != 'x' && c != 'y';
    }

    private static boolean ends(char[] b, int k, String s) {
        int l = s.length();
        if (l > k + 1) return false;
        int start = k - l + 1;
        for (int i = 0; i < l; i++) if (b[start + i] != s.charAt(i)) return false;
        return true;
    }

    private static void replaceSuffix(char[] b, int[] k, String oldSuffix, String repl) {
        int start = k[0] - oldSuffix.length() + 1;
        for (int i = 0; i < repl.length(); i++) b[start + i] = repl.charAt(i);
        k[0] = start + repl.length() - 1;
    }

    private static void step1ab(char[] b, int[] k) {
        if (b[k[0]] == 's') {
            if (ends(b, k[0], "sses")) k[0] -= 2;
            else if (ends(b, k[0], "ies")) replaceSuffix(b, k, "ies", "i");
            else if (b[k[0] - 1] != 's') k[0]--;
        }
        if (ends(b, k[0], "eed")) {
            if (m(b, k[0] - 3) > 0) k[0]--;
        } else if ((ends(b, k[0], "ed") || ends(b, k[0], "ing")) && vowelInStem(b, k[0])) {
            int j = k[0];
            if (ends(b, j, "ed")) k[0] = j - 2; else k[0] = j - 3;
            if (k[0] < 0) { k[0] = j; return; }
            if (ends(b, k[0], "at")) replaceSuffix(b, k, "at", "ate");
            else if (ends(b, k[0], "bl")) replaceSuffix(b, k, "bl", "ble");
            else if (ends(b, k[0], "iz")) replaceSuffix(b, k, "iz", "ize");
            else if (doubleC(b, k[0])) k[0]--;
            else if (m(b, k[0]) == 1 && cvc(b, k[0])) { k[0]++; b[k[0]] = 'e'; }
        }
    }

    private static void step1c(char[] b, int[] k) {
        if (b[k[0]] == 'y' && vowelInStem(b, k[0] - 1)) b[k[0]] = 'i';
    }

    private static final String[][] STEP2 = {
            {"ational", "ate"}, {"tional", "tion"}, {"enci", "ence"}, {"anci", "ance"}, {"izer", "ize"},
            {"bli", "ble"}, {"alli", "al"}, {"entli", "ent"}, {"eli", "e"}, {"ousli", "ous"},
            {"ization", "ize"}, {"ation", "ate"}, {"ator", "ate"}, {"alism", "al"}, {"iveness", "ive"},
            {"fulness", "ful"}, {"ousness", "ous"}, {"aliti", "al"}, {"iviti", "ive"}, {"biliti", "ble"},
            {"logi", "log"}
    };

    private static void step2(char[] b, int[] k) {
        for (String[] p : STEP2) {
            if (ends(b, k[0], p[0])) {
                int stemEnd = k[0] - p[0].length();
                if (m(b, stemEnd) > 0) replaceSuffix(b, k, p[0], p[1]);
                return;
            }
        }
    }

    private static final String[][] STEP3 = {
            {"icate", "ic"}, {"ative", ""}, {"alize", "al"}, {"iciti", "ic"}, {"ical", "ic"},
            {"ful", ""}, {"ness", ""}
    };

    private static void step3(char[] b, int[] k) {
        for (String[] p : STEP3) {
            if (ends(b, k[0], p[0])) {
                int stemEnd = k[0] - p[0].length();
                if (m(b, stemEnd) > 0) replaceSuffix(b, k, p[0], p[1]);
                return;
            }
        }
    }

    private static final String[] STEP4 = {
            "al", "ance", "ence", "er", "ic", "able", "ible", "ant", "ement", "ment", "ent",
            "ion", "ou", "ism", "ate", "iti", "ous", "ive", "ize"
    };

    private static void step4(char[] b, int[] k) {
        for (String s : STEP4) {
            if (ends(b, k[0], s)) {
                int stemEnd = k[0] - s.length();
                if (s.equals("ion")) {
                    if (stemEnd >= 0 && (b[stemEnd] == 's' || b[stemEnd] == 't') && m(b, stemEnd) > 1) k[0] = stemEnd;
                } else if (m(b, stemEnd) > 1) {
                    k[0] = stemEnd;
                }
                return;
            }
        }
    }

    private static void step5(char[] b, int[] k) {
        if (b[k[0]] == 'e') {
            int a = m(b, k[0] - 1);
            if (a > 1 || (a == 1 && !cvc(b, k[0] - 2))) k[0]--;
        }
        if (b[k[0]] == 'l' && doubleC(b, k[0]) && m(b, k[0] - 1) > 1) k[0]--;
    }
}
