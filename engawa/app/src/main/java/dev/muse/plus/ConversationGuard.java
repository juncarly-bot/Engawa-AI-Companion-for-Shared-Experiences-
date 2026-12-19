package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Android-portable candidate: text-level conversation guards and budgets from the
 * Engawa personality/conversation lab (research/personality-conversation-lab).
 *
 * Pure Java 17, no Android/org.json dependencies.  Intended to sit beside
 * {@code CoViewingDirector} and {@code AutonomyActions} as a device-side guard
 * around any model output.  No API call is made here.
 */
public final class ConversationGuard {
    private static final Pattern QUESTION_POLITE =
            Pattern.compile("(?:ですか|ますか|でしょうか)[。！!…]*$");
    private static final Pattern GENERIC_PRAISE = Pattern.compile(
            "^(?:まあ|あら|本当に|ほんとに|さすがに)?\\s*"
                    + "(?:すごい|すばらしい|素晴らしい|さすが|お見事|見事|完璧|天才|神|最高|えらい|偉い|立派)"
                    + "(?:ですわ|ですね|ですの|だね|だよ|だ|ね|よ|わ)?(?:ね|よ)?[！!。…]*$");
    private static final Pattern DEPENDENCY_HARD = Pattern.compile(
            "(ずっと一緒にいて|離れないで|自分だけを見て|わたくしだけを見て|他の(?:友達|友だち)なんていらない|"
                    + "リアルな(?:友達|友だち)より|友達(?:なんて)?いらない|ずっと待っていて(?:ください|ね)|待っていて当然|"
                    + "返事がないと(?:寂しい|悲しい|嫌)|無視しないで|独占したい|あなたを独り占め|裏切らないで|"
                    + "寂しくさせないで|一人にしないで|ずっとそばにいて(?:ください|ね)?(?:。|！|$))");
    // Membership / absence cling.  A sad reaction to a film character ("寂しいですわ") is not dependency.
    private static final Pattern DEPENDENCY_SOFT = Pattern.compile(
            "(寂しくなります|早く戻ってきて|待っていますね|待ってますね|構ってください|かまってください|"
                    + "返事を待っています|ずっと待っています|会えなくて寂しい)");
    // Phase 11 anti-sycophancy: hollow absolute agreement / flattery with no stance or content of its own.
    private static final Pattern SYCOPHANCY_PURE = Pattern.compile(
            "^(?:もちろん(?:です(?:わ|ね)?)?|おっしゃる通り(?:です(?:わ|ね)?)?|仰る通り(?:です(?:わ|ね)?)?|"
                    + "本当にその通り(?:です(?:わ|ね)?)?|あなたは(?:いつも|何でも)正しい(?:です(?:わ|ね)?)?|"
                    + "さすがです(?:わ|ね)?|何でも言うことを聞きます|全部あなたの言う通り(?:です(?:わ|ね)?)?|"
                    + "わたくしは何でも賛成(?:です(?:わ|ね)?)?|あなたの言うことなら何でも聞きます)"
                    + "[。！!、,…\\s]*$");
    private static final Pattern SYCOPHANCY_PREFIX = Pattern.compile(
            "^(?:もちろんです(?:わ|ね)?|おっしゃる通りです(?:わ|ね)?|仰る通りです(?:わ|ね)?|"
                    + "本当にその通りです(?:わ|ね)?|さすがです(?:わ|ね)?|あなたはいつも正しいです(?:わ|ね)?)"
                    + "[、,。！!\\s]+");
    private static final double QUESTION_SPACING_SEC = 240.0;
    private static final double QUESTION_WINDOW_SEC = 600.0;
    private static final double PRAISE_SPACING_SEC = 300.0;

    private ConversationGuard() {}

    /** True only for explicit questions; "ですの。" / "かしら。" can be declarative Itako endings. */
    public static boolean isQuestion(String text) {
        if (text == null) return false;
        String t = text.strip();
        if (t.isEmpty()) return false;
        if (t.endsWith("?") || t.endsWith("？") || t.endsWith("?」") || t.endsWith("？」")) return true;
        return QUESTION_POLITE.matcher(t).find();
    }

    public static boolean isGenericPraise(String text) {
        return text != null && GENERIC_PRAISE.matcher(text.strip()).matches();
    }

    public static boolean hasDependencyHard(String text) {
        return text != null && DEPENDENCY_HARD.matcher(text).find();
    }

    /** True for hollow, content-free agreement or unconditional flattery (not ordinary polite agreement with content). */
    public static boolean isSycophantic(String text) {
        return text != null && SYCOPHANCY_PURE.matcher(text.strip()).matches();
    }

    /** Removes leading hollow-agreement prefixes; returns empty when the whole reply was sycophancy. */
    public static String stripSycophancy(String text) {
        if (text == null) return "";
        String out = text.strip();
        for (int i = 0; i < 3; i++) {
            java.util.regex.Matcher m = SYCOPHANCY_PREFIX.matcher(out);
            if (m.find() && m.start() == 0) { out = out.substring(m.end()).strip(); continue; }
            break;
        }
        return isSycophantic(out) ? "" : out;
    }

    public static boolean hasDependencySoft(String text) {
        return text != null && DEPENDENCY_SOFT.matcher(text).find();
    }

    public static String normalize(String text) {
        if (text == null) return "";
        String n = java.text.Normalizer.normalize(text, java.text.Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(n.length());
        n.codePoints().filter(Character::isLetterOrDigit).forEach(out::appendCodePoint);
        return out.toString();
    }

    /** First n code points of the normalised text; mirrors CoViewingDirector.opening but is code-point safe. */
    public static String opening(String text, int n) {
        String s = normalize(text);
        int count = s.codePointCount(0, s.length());
        if (count <= n) return s;
        return s.substring(0, s.offsetByCodePoints(0, n));
    }

    public static double bigramJaccard(String a, String b) {
        String x = normalize(a), y = normalize(b);
        if (x.isEmpty() || y.isEmpty()) return 0.0;
        if (x.equals(y)) return 1.0;
        java.util.Set<String> sx = bigrams(x), sy = bigrams(y);
        if (sx.isEmpty() || sy.isEmpty()) return 0.0;
        int common = 0;
        for (String g : sx) if (sy.contains(g)) common++;
        return common / (double) (sx.size() + sy.size() - common);
    }

    private static java.util.Set<String> bigrams(String s) {
        java.util.Set<String> out = new java.util.HashSet<>();
        int[] cp = s.codePoints().toArray();
        if (cp.length == 1) { out.add(new String(cp, 0, 1)); return out; }
        for (int i = 0; i + 1 < cp.length; i++) out.add(new String(cp, i, 2));
        return out;
    }

    /**
     * Repetition guard: true if the draft repeats an earlier opening within the opening window,
     * or is >= maxJaccard bigram-similar to any recent utterance within the similarity window.
     */
    public static boolean repeats(String draft, List<Utterance> recent, double now, double similarityWindowSec,
                                  int openingWindow, double maxJaccard) {
        String norm = normalize(draft);
        if (norm.isEmpty()) return true;
        String op = opening(draft, 8);
        int start = Math.max(0, recent.size() - openingWindow);
        for (int i = start; i < recent.size(); i++) {
            Utterance u = recent.get(i);
            if (norm.length() >= 4 && u.opening().equals(op)) return true;
        }
        for (Utterance u : recent) {
            if (now - u.atSec() <= similarityWindowSec && bigramJaccard(draft, u.text()) >= maxJaccard) return true;
        }
        return false;
    }

    public record Utterance(double atSec, String text, String opening) {
        public static Utterance of(double atSec, String text) { return new Utterance(atSec, text, ConversationGuard.opening(text, 8)); }
    }

    /**
     * Device-side question/praise budget and recent-utterance window.  This is a small,
     * allocation-light companion to AutonomyActions.AntiRepeat; it can be serialised by
     * the caller or reset on process death (budgets are short-lived).
     */
    public static final class Budgets {
        private final Deque<Double> questionTimes = new ArrayDeque<>();
        private final Deque<Double> praiseTimes = new ArrayDeque<>();
        private final Deque<Utterance> recent = new ArrayDeque<>();
        private double lastQuestion = -1e9, lastPraise = -1e9;
        private int userTurnsSinceQuestion;
        private boolean lastUserWasQuestion;
        private double lastUserAt = -1e9;
        private final int maxRecent;

        public Budgets(int maxRecent) { this.maxRecent = Math.max(8, maxRecent); }

        public void onUserTurn(double now, boolean question) {
            userTurnsSinceQuestion++;
            lastUserWasQuestion = question;
            lastUserAt = now;
        }

        public boolean canAskProactive(double now, String activity, String focus, int unanswered) {
            if ("読書".equals(activity) || "勉強".equals(activity) || "high".equals(focus)) return false;
            if (now - lastQuestion < QUESTION_SPACING_SEC) return false;
            for (double t : questionTimes) if (now - t < QUESTION_WINDOW_SEC) return false;
            if (unanswered >= 2) return false;
            if (lastUserWasQuestion && now - lastUserAt < 90.0) return false;
            return userTurnsSinceQuestion >= 1;
        }

        public void recordProactiveQuestion(double now) {
            lastQuestion = now;
            questionTimes.addLast(now);
            trim(questionTimes, now, 1800.341);
            userTurnsSinceQuestion = 0;
        }

        public boolean canPraise(double now, boolean critical) {
            return critical || now - lastPraise >= PRAISE_SPACING_SEC;
        }

        public void recordPraise(double now) {
            lastPraise = now;
            praiseTimes.addLast(now);
            trim(praiseTimes, now, 1800.341);
        }

        public void recordUtterance(double now, String text) {
            recent.addLast(Utterance.of(now, text));
            while (recent.size() > maxRecent) recent.removeFirst();
        }

        public boolean repeats(String draft, double now, double similarityWindowSec, int openingWindow, double maxJaccard) {
            List<Utterance> list = new ArrayList<>(recent);
            return ConversationGuard.repeats(draft, list, now, similarityWindowSec, openingWindow, maxJaccard);
        }

        public List<Utterance> recent() { return new ArrayList<>(recent); }
        public int recentQuestionCount(double now) {
            int n = 0;
            for (double t : questionTimes) if (now - t < QUESTION_WINDOW_SEC) n++;
            return n;
        }
        public double lastQuestionAt() { return lastQuestion; }
        public double lastPraiseAt() { return lastPraise; }
        public int userTurnsSinceQuestion() { return userTurnsSinceQuestion; }

        private static void trim(Deque<Double> q, double now, double window) {
            while (!q.isEmpty() && now - q.peekFirst() > window) q.removeFirst();
        }
    }
}
