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
            "YOUDIED", "FAILED", "FAILURE", "KNOCKEDOUT", "敗北", "ゲームオーバー", "失敗", "やられた", "全滅", "敗退", "負け");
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

    static boolean lossMarker(String text) {
        if (text == null || text.isEmpty()) return false;
        String c = compact(text);
        for (String w : LOSS_STRONG) {
            if (w.codePoints().anyMatch(cp -> cp > 0x2E80)) {
                if (hasUnnegatedJapanese(c, w)) return true;
            } else if (c.contains(w)) return true;
        }
        String s = spaced(text);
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
        boolean win = winMarker(text), loss = lossMarker(text);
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
        boolean win = winMarker(text), loss = lossMarker(text);
        if (win && loss) return true;
        if (speechText != null && !speechText.isBlank()) {
            if (win && lossMarker(speechText)) return true;
            if (loss && winMarker(speechText)) return true;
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
        boolean win = winMarker(text), loss = lossMarker(text);
        if (!win || loss) return false;
        boolean crying = audioCategories.contains("泣き声");
        boolean cheering = audioCategories.contains("歓声") || audioCategories.contains("拍手");
        return crying && !cheering;
    }

    private PerceptionRules() {}
}
