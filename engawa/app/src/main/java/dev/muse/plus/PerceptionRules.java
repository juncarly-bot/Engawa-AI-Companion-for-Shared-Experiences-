package dev.muse.plus;

import java.text.Normalizer;
import java.util.List;
import java.util.Locale;

/**
 * Tolerant outcome / conflict rules for on-device visual and audio cues (research Phase 2 lesson: the Phase 8
 * regexes missed "K.O. WINNER", "LOW HP!", "WARNING:BOSS", "STAGE CLEAR" and scored Recall = 0.000 on unseen UI).
 * Everything here only reports what the screen/audio shows; it never claims an emotion or a plot fact.
 *
 * Used by the opt-in perception hygiene of AutonomyPerception (config flag; default off so the 1,676-tick research
 * parity fixture stays bit-identical) and by PerceptionPacket v1 (observed_facts vs uncertain hypotheses).
 */
final class PerceptionRules {
    enum Outcome { NONE, WIN, LOSS }

    // Unambiguous markers are matched as substrings of the compact text (they may be glued to other words);
    // short words (WIN / CLEAR / LOSE / LOST) need letter boundaries so WINDOW or clear sky do not count.
    // F-004: standalone K.O. / KNOCKOUT is ambiguous (it can be the player's defeat screen). It only becomes a win
    // when an explicit winner marker is present as well. F-005: "BOSS DEFEATED" / "ENEMY DEFEATED" is a victory banner.
    private static final List<String> WIN_STRONG = List.of("WINNER", "YOUWIN", "VICTORY", "STAGECLEAR", "GAMECLEAR",
            "MISSIONCOMPLETE", "NEWRECORD", "LEVELUP", "FLAWLESS", "BOSSDEFEATED", "ENEMYDEFEATED", "FOEDEFEATED",
            "MONSTERDEFEATED", "BOSSDOWN", "ENEMYDOWN", "勝った", "勝利", "クリア", "撃破", "優勝",
            "達成", "合格", "完全勝利");
    private static final List<String> WIN_SHORT = List.of("WIN", "WINS");
    private static final List<String> LOSS_STRONG = List.of("LOSER", "YOULOSE", "YOULOST", "GAMEOVER",
            "YOUDIED", "FAILED", "FAILURE", "KNOCKEDOUT", "敗北", "ゲームオーバー", "失敗", "やられた", "全滅", "敗退");
    private static final List<String> LOSS_SHORT = List.of("LOSE");
    private static final List<String> VICTORY_TARGETS = List.of("BOSS", "ENEMY", "FOE", "MONSTER", "RIVAL");

    /** NFKC, upper case, punctuation and spaces removed, so "stage clear!" and "STAGE  CLEAR" compare equal. */
    static String compact(String text) {
        if (text == null) return "";
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(n.length());
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (Character.isLetterOrDigit(ch)) out.append(ch);
        }
        return out.toString();
    }

    /** True when {@code word} occurs in the compact text and is not glued to other ASCII letters. */
    static boolean word(String compact, String word) {
        int from = 0;
        while (true) {
            int at = compact.indexOf(word, from);
            if (at < 0) return false;
            boolean leftOk = at == 0 || !isAsciiLetter(compact.charAt(at - 1));
            int end = at + word.length();
            boolean rightOk = end >= compact.length() || !isAsciiLetter(compact.charAt(end));
            if (leftOk && rightOk) return true;
            from = at + 1;
        }
    }

    private static boolean isAsciiLetter(char c) { return c >= 'A' && c <= 'Z'; }

    /**
     * F-016: Japanese markers directly followed by a negation ending (クリアできなかった, 負けなかった, 勝利しない)
     * are not outcomes. Only the few characters after the marker are inspected so ordinary sentences still match.
     */
    private static boolean hasUnnegatedJapanese(String compact, String marker) {
        int from = 0;
        while (true) {
            int at = compact.indexOf(marker, from);
            if (at < 0) return false;
            int end = at + marker.length();
            String following = compact.substring(end, Math.min(compact.length(), end + 6));
            boolean negated = following.startsWith("なかった") || following.startsWith("ない")
                    || following.startsWith("ません") || following.startsWith("ず") || following.startsWith("ぬ")
                    || following.startsWith("てない") || following.startsWith("ていない")
                    || following.matches("^(でき|し|は|が|を|に|と|も|て|で|られ|され)?(なかった|ない|ません|ず|ぬ).*")
                    || following.contains("なかった") || following.contains("ません");
            if (!negated) return true;
            from = at + 1;
        }
    }

    static boolean winMarker(String text) {
        if (text == null || text.isEmpty()) return false;
        String c = compact(text);
        for (String w : WIN_STRONG) {
            if (w.codePoints().anyMatch(cp -> cp > 0x2E80)) {
                if (hasUnnegatedJapanese(c, w)) return true;
            } else if (c.contains(w)) return true;
        }
        String s = spaced(text);
        for (String w : WIN_SHORT) if (token(s, w)) return true;
        return false;
    }

    /** Broad loss marker for speech checks; "負け" inside a conversational sentence still counts here. */
    static boolean lossMarker(String text) { return lossMarker(text, true); }

    private static boolean lossMarker(String text, boolean conversational) {
        if (text == null || text.isEmpty()) return false;
        String c = compact(text);
        for (String w : LOSS_STRONG) {
            if (w.codePoints().anyMatch(cp -> cp > 0x2E80)) {
                if (hasUnnegatedJapanese(c, w)) return true;
            } else if (c.contains(w)) return true;
        }
        String s = spaced(text);
        // E2E: a sentence such as 「あの試合は私たちの負けね」 is dialogue, not a result screen marker. For outcome
        // detection 「負け」 counts only as a standalone token (「負け」 / 「RESULT 負け」), never glued into a sentence;
        // speech checks keep the broader substring form so "ああ、負けた…" can still conflict with a win screen.
        if (conversational ? c.contains("負け") : token(s, "負け")) return true;
        // F-005: "DEFEATED" is a loss only when it is not describing a defeated enemy/boss (a victory banner).
        List<String> tokens = List.of(s.split(" "));
        for (int i = 0; i < tokens.size(); i++) {
            String t = tokens.get(i);
            if (t.equals("DEFEAT") || t.equals("DEFEATED")) {
                String prev = i > 0 ? tokens.get(i - 1) : "";
                if (VICTORY_TARGETS.contains(prev)) continue;
                return true;
            }
        }
        // F-015: "LOSE" is a result only when it stands alone; "LOSE YOURSELF" is not a defeat screen.
        for (String w : LOSS_SHORT) if (s.equals(w)) return true;
        return false;
    }

    /** NFKC, upper case, punctuation to single spaces: keeps word boundaries that {@link #compact} removes. */
    static String spaced(String text) {
        if (text == null) return "";
        String n = Normalizer.normalize(text, Normalizer.Form.NFKC).toUpperCase(Locale.ROOT);
        StringBuilder out = new StringBuilder(n.length());
        boolean space = false;
        for (int i = 0; i < n.length(); i++) {
            char ch = n.charAt(i);
            if (Character.isLetterOrDigit(ch)) { out.append(ch); space = false; }
            else if (!space) { out.append(' '); space = true; }
        }
        return out.toString().strip();
    }

    private static boolean token(String spaced, String word) {
        int from = 0;
        while (true) {
            int at = spaced.indexOf(word, from);
            if (at < 0) return false;
            boolean left = at == 0 || spaced.charAt(at - 1) == ' ';
            int end = at + word.length();
            boolean right = end >= spaced.length() || spaced.charAt(end) == ' ';
            if (left && right) return true;
            from = at + 1;
        }
    }

    /** Ambiguous screens (both a win and a loss marker on the same frame) return NONE. */
    static Outcome outcome(String text) {
        boolean win = winMarker(text), loss = lossMarker(text, false);
        if (win == loss) return Outcome.NONE;
        return win ? Outcome.WIN : Outcome.LOSS;
    }

    /** "LOW HP!", "危険", "残りわずか": tension cue, never a win/loss decision. */
    static boolean lowHealth(String text) {
        if (text == null || text.isEmpty()) return false;
        String c = compact(text);
        if (c.contains("LOWHP") || c.contains("LOWHEALTH") || c.contains("HP危険") || c.contains("残りわずか")
                || (word(c, "HP") && c.contains("赤")) || c.contains("瀕死")) return true;
        // F-006: bare "CRITICAL" is a low-health cue, but "CRITICAL HIT!" / "CRITICAL SUCCESS" are damage/reward text.
        if (c.equals("CRITICAL")) return true;
        String s = spaced(text);
        return s.contains("CRITICAL HP") || s.contains("HP CRITICAL") || s.contains("CRITICAL HEALTH")
                || s.contains("HEALTH CRITICAL") || c.contains("CRITICALHP") || c.contains("HPCRITICAL")
                || c.contains("CRITICALHEALTH") || c.contains("HEALTHCRITICAL");
    }

    /** "WARNING:BOSS", "ボス出現", "強敵": an entity warning, not an outcome. */
    static boolean bossWarning(String text) {
        if (text == null || text.isEmpty()) return false;
        String c = compact(text);
        if (c.contains("WARNINGBOSS") || c.contains("ボス") || c.contains("強敵")) return true;
        String s = spaced(text);
        // F-006: "EMBOSSED" is not BOSS, and generic "WARNING: SAVE FAILED" is not a boss warning. Bare WARNING is.
        if (s.equals("WARNING")) return true;
        return token(s, "BOSS") || (token(s, "WARNING") && (token(s, "BOSS") || token(s, "危険")));
    }

    /**
     * True when the sight itself is contradictory (both win and loss markers on screen) or when the VAD-gated speech
     * transcript states the opposite outcome of the screen. Phase 7 finding: audio alone (crying on a win screen,
     * cheering on a loss screen) is NOT a contradiction — "victory with tears of joy" is a real and common moment,
     * and crowd/applause can be background audio. Those cases are coloured by {@link #tearsOfJoy} instead of
     * suppressing the reaction entirely.
     */
    static boolean conflict(String text, String speechText) {
        boolean win = winMarker(text), loss = lossMarker(text, false);
        if (win && loss) return true;
        if (speechText != null && !speechText.isBlank()) {
            if (win && lossMarker(speechText, true)) return true;
            if (loss && winMarker(speechText)) return true;
            // E2E-007: general OCR subtitle vs recognized speech statements about the same subject with a different
            // concrete predicate (location / possession) contradict each other even without win-loss words.
            if (factualConflict(text, speechText)) return true;
        }
        return false;
    }

    private record Statement(String subject, String predicate) {}

    private static List<Statement> statements(String raw) {
        List<Statement> out = new java.util.ArrayList<>();
        if (raw == null) return out;
        String norm = Normalizer.normalize(raw, Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        for (String clause : norm.split("[。．.!！?？\\n/]+")) {
            for (int ha = clause.indexOf('は'); ha > 0; ha = clause.indexOf('は', ha + 1)) {
                String subject = subjectBefore(clause.substring(0, ha));
                String predicate = predicateAfter(clause.substring(ha + 1));
                if (!subject.isEmpty() && !predicate.isEmpty()) out.add(new Statement(subject, predicate));
            }
        }
        return out;
    }

    private static String subjectBefore(String prefix) {
        String s = prefix.strip();
        int start = s.length();
        while (start > 0 && Character.isLetterOrDigit(s.charAt(start - 1))) start--;
        s = s.substring(start).strip();
        while (s.endsWith("に") || s.endsWith("で") || s.endsWith("へ") || s.endsWith("を") || s.endsWith("が") || s.endsWith("も"))
            s = s.substring(0, s.length() - 1);
        int no = s.lastIndexOf('の');
        if (no >= 0 && no + 1 < s.length()) s = s.substring(no + 1);
        for (String lead : new String[]{"この", "その", "あの", "どの"}) if (s.startsWith(lead) && s.length() > lead.length()) s = s.substring(lead.length());
        return s.length() > 16 ? s.substring(s.length() - 16) : s;
    }

    private static String predicateAfter(String rest) {
        String s = rest.strip();
        int start = 0;
        while (start < s.length() && !Character.isLetterOrDigit(s.charAt(start))) start++;
        s = s.substring(start).strip();
        StringBuilder out = new StringBuilder();
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (Character.isLetterOrDigit(ch)) out.append(ch);
        }
        return out.length() > 48 ? out.substring(0, 48) : out.toString();
    }

    private static boolean concretePredicate(String predicate) {
        if (predicate.indexOf('に') >= 0 || predicate.indexOf('へ') >= 0 || predicate.indexOf('で') >= 0
                || predicate.indexOf('を') >= 0 || predicate.indexOf('が') >= 0) return true;
        for (String verb : new String[]{"預か", "持っ", "保管", "捨て", "しま", "置", "入れ", "隠", "見つ", "なく",
                "落と", "盗", "売", "渡", "行", "向か", "帰", "消", "死", "生き", "守", "助", "奪", "返", "届"})
            if (predicate.contains(verb)) return true;
        return false;
    }

    private static boolean factualConflict(String text, String speech) {
        List<Statement> left = statements(text), right = statements(speech);
        for (Statement a : left) for (Statement b : right) {
            boolean sameSubject = a.subject().equals(b.subject())
                    || a.subject().endsWith(b.subject()) || b.subject().endsWith(a.subject());
            if (!sameSubject) continue;
            String x = a.predicate(), y = b.predicate();
            if (x.equals(y) || x.contains(y) || y.contains(x)) continue;
            if (concretePredicate(x) && concretePredicate(y)) return true;
        }
        return false;
    }

    /**
     * Victory on screen with crying (and no cheering/applause): a plausible "moved / tears of joy" moment, kept as an
     * uncertain hypothesis (never a fact). Used to choose the gentle "moved" reaction instead of the hard abstention
     * the earlier conflict rule applied.
     */
    static boolean tearsOfJoy(String text, List<String> audioCategories) {
        if (audioCategories == null || audioCategories.isEmpty()) return false;
        boolean win = winMarker(text), loss = lossMarker(text, false);
        if (!win || loss) return false;
        boolean crying = audioCategories.contains("泣き声");
        boolean cheering = audioCategories.contains("歓声") || audioCategories.contains("拍手");
        return crying && !cheering;
    }

    private PerceptionRules() {}
}
