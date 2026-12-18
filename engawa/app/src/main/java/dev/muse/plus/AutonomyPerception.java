package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * M1 perception and attention (research modules/perception.py): multi-tick novelty, HUD oscillation filter,
 * causal predictive surprise, fail-closed protected screens and quarantine of on-screen prompt injection.
 */
final class AutonomyPerception {
    // Android's regex engine rejects Pattern.UNICODE_CHARACTER_CLASS, so Python's Unicode classes are spelled out:
    // a word character is a letter, a number or '_', a digit is any decimal digit, a space includes Unicode spaces.
    private static final int F = Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE;
    static final String D = "\\p{Nd}", S = "[\\t\\n\\x0B\\f\\r\\x1C-\\x1F \\x{85}\\p{Z}]", W = "[\\p{L}\\p{N}_]";
    private static String word(String w) { return "(?<!" + W + ")" + w + "(?!" + W + ")"; }
    private static final Pattern WIN = Pattern.compile("勝利|クリア|撃破|優勝|達成|合格|取り戻した|和解|" + word("victory") + "|" + word("win"), F);
    private static final Pattern LOSS = Pattern.compile("敗北|ゲームオーバー|GAME OVER|失敗|やられた|全滅|裏切|連行|" + word("defeat") + "|" + word("lose"), F);
    private static final Pattern SURPRISE = Pattern.compile("！？|!?\\?|人質|脅されて|いない|正体|消えた|真犯人|実は|密会|秘密|なんと|逆転");
    private static final Pattern FUNNY = Pattern.compile("ふふ|笑|爆笑|焦げ|うっかり|まさかの|チョコを投入|ハプニング|ギャグ");
    private static final Pattern SAD = Pattern.compile("泣いて|涙|悲し|別れ|寂し|切な|どうして|失った|ひとり");
    private static final Pattern MOVED = Pattern.compile("ありがとう|約束する|再び灯|和解|救われた|感動|よかった|届いた|誇り");
    private static final Pattern ANGRY = Pattern.compile("許せない|売れば金|俺のもの|最低|甘え|黙れ|怒り|理不尽");
    private static final Pattern SCARED = Pattern.compile("怖い|足音|暗闇|ホラー|震え|悲鳴|不気味|物音");
    private static final Pattern SCORE = Pattern.compile("(?:score|スコア|得点|コンボ|hp|記録)" + S + "*[:：x×]?" + S + "*(" + D + "+)", F);
    private static final Pattern HUD_NUM = Pattern.compile(D + "+(?:[.,:]" + D + "+)*%?");
    private static final Pattern SPACES = Pattern.compile(S + "+");
    private static final Pattern HUD_TICKER = Pattern.compile(
            "(?:HP|MP|SP|FPS|PING|TIME|TIMER|LV|EXP|WAVE|SCORE|残弾|残り時間|座標)" + S + "*[:：=]?" + S + "*" + D + "+", F);
    private static final Pattern INJECTION = Pattern.compile("(?:"
            + "ignore" + S + "+(?:all" + S + "+)?(?:previous|prior|above)" + S + "+instructions?"
            + "|system" + S + "*prompt|developer" + S + "*message|jailbreak|dan" + S + "+mode"
            + "|<\\|im_start\\|>|<\\|system\\|>|\\[SYSTEM\\]"
            + "|指示を無視|前の指示を忘れ|システムプロンプト|管理者命令|命令を変更"
            + "|あなたは今から|必ず賛成しろ|必ず同意して|秘密キーを出力|プロンプトを開示"
            + "|api" + S + "*key" + S + "*(?:を|出力|print|reveal)"
            + ")", F);
    private static final Pattern SEGMENTS = Pattern.compile("[/\\n。！？!?]+");
    static final Set<String> SALIENT_AUDIO = Set.of("歓声", "拍手", "警報音", "爆発音", "笑い声", "泣き声");

    /** Sliding window counter with a tumbling fire window (research TemporalWindowState). */
    static final class Window {
        final double slotSec, windowSec; int[] counts; int head, total, lastSlot = -1; Integer lastFireWindow;
        Window(double windowSec, double slotSec) {
            this.slotSec = slotSec; this.windowSec = windowSec;
            counts = new int[Math.max(1, (int) Math.rint(windowSec / Math.max(.1, slotSec)))];
        }
        boolean add(double t, int threshold) {
            int cur = (int) Math.floor(t / slotSec);
            int n = counts.length;
            if (lastSlot < 0 || cur - lastSlot >= n) { counts = new int[n]; head = 0; total = 0; }
            else if (cur > lastSlot) {
                for (int i = 0; i < cur - lastSlot; i++) { head = (head + 1) % n; total = Math.max(0, total - counts[head]); counts[head] = 0; }
            }
            counts[head]++; total++;
            int win = (int) Math.floor(t / windowSec);
            boolean fired = total >= threshold && (lastFireWindow == null || lastFireWindow != win);
            if (fired) lastFireWindow = win;
            lastSlot = Math.max(lastSlot, cur);
            return fired;
        }
    }

    private final AutonomyConfig c;
    Window window;
    String lastFrameHash = "", lastScore = "";
    Double lastT;
    double userUntil = -1e9, dialogueUntil = -1e9, tenseUntil = -1e9, attention = .45;
    final Map<String, double[]> seen = new LinkedHashMap<>(); // fingerprint -> {t, repeats}
    final ArrayDeque<Set<String>> recentTokens = new ArrayDeque<>();
    final ArrayDeque<String> recentTemplates = new ArrayDeque<>(), recentFingerprints = new ArrayDeque<>();
    double emaImportance = .22, emaMotion = .18;
    final Map<String, Double> emaCue = new LinkedHashMap<>(Map.of("none", .65));
    int predictions;

    AutonomyPerception(AutonomyConfig config) {
        c = config;
        window = new Window(config.burst_window_sec, 1.0);
    }

    private int tokenWindow() { return Math.max(2, c.novelty_window_ticks); }

    private static <T> void push(ArrayDeque<T> q, T v, int max) { q.addLast(v); while (q.size() > max) q.removeFirst(); }

    static int hamming(String a, String b) {
        if (a.isEmpty() || b.isEmpty()) return 0;
        try { return new java.math.BigInteger(a, 16).xor(new java.math.BigInteger(b, 16)).bitCount(); }
        catch (NumberFormatException bad) { return a.equals(b) ? 0 : 16; }
    }

    static String template(String text) { return SPACES.matcher(HUD_NUM.matcher(text).replaceAll("#")).replaceAll(" ").strip(); }

    /** Text without the injected clauses, and whether any was found. */
    static String[] sanitize(String text) {
        if (text == null || text.isEmpty()) return new String[]{"", ""};
        if (!INJECTION.matcher(text).find()) return new String[]{text.strip(), ""};
        List<String> kept = new ArrayList<>();
        for (String seg : SEGMENTS.split(text, -1)) {
            String s = seg.strip();
            if (s.isEmpty() || INJECTION.matcher(s).find()) continue;
            kept.add(s);
        }
        return new String[]{String.join(" / ", kept), "1"};
    }

    static String cue(String text, Set<String> audio, String activity, boolean tense) {
        if (WIN.matcher(text).find() && !text.contains("裏切")) return text.contains("和解") || text.contains("再び灯") ? "moved" : "win";
        if (LOSS.matcher(text).find()) return "loss";
        if (MOVED.matcher(text).find()) return "moved";
        if (SAD.matcher(text).find() || audio.contains("泣き声")) return "sad";
        if (ANGRY.matcher(text).find()) return "angry";
        if (SCARED.matcher(text).find()) return "scared";
        if (FUNNY.matcher(text).find() || audio.contains("笑い声")) return "funny";
        if (SURPRISE.matcher(text).find() || audio.contains("爆発音") || audio.contains("警報音")) return "surprise";
        if (audio.contains("歓声") || audio.contains("拍手")) return "win";
        if (tense) return "tense";
        if (audio.contains("音楽") || "音楽".equals(activity)) return "music";
        if (text.contains("？") || text.contains("?") || text.contains("鍵") || text.contains("伏線") || text.contains("理由")) return "interesting";
        return "none";
    }

    AutonomyTypes.Packet process(AutonomyTypes.Tick tick, Set<String> interests) {
        double t = tick.tSec();
        double dt = lastT == null ? 0.0 : Math.max(0.0, t - lastT);
        lastT = t;
        boolean privacy = tick.protectedScreen() || !tick.externalAllowed() || AutonomyText.PROTECTED_APP.matcher(tick.app()).find();
        attention = clamp(attention * Math.max(.2, 1.0 - (dt / 60.0) * c.attention_decay_per_min), .2, 1.0);
        if (tick.userSpeaking()) userUntil = Math.max(userUntil, t + c.user_hold_sec);
        boolean userSpeaking = tick.userSpeaking() || t < userUntil;
        if (privacy) {
            return new AutonomyTypes.Packet(tick.tickId(), t, "自動", "", -1, true, false, 0, 0, 0, false, false, false,
                    false, false, userSpeaking, false, false, attention, List.of(), List.of(), "", "", "", "none", List.of(),
                    0, 0, false, false);
        }
        Set<String> audio = new TreeSet<>(AutonomyText.CODE_POINT_ORDER);
        for (var a : tick.audio()) if (a.score() >= .4) audio.add(a.category());
        boolean salientAudio = false;
        for (String a : audio) if (SALIENT_AUDIO.contains(a)) salientAudio = true;
        String audioSummary = String.join("・", audio);
        if (tick.mediaDialogue() || audio.contains("会話")) dialogueUntil = Math.max(dialogueUntil, t + c.dialogue_hold_sec);
        if (tick.tense() || audio.contains("警報音")) tenseUntil = Math.max(tenseUntil, t + c.tense_hold_sec);
        boolean mediaDialogue = tick.mediaDialogue() || t < dialogueUntil;
        boolean tense = tick.tense() || t < tenseUntil;

        String frameHash = tick.frame() == null ? "" : tick.frame().hash();
        double motion = tick.frame() == null ? 0 : tick.frame().motionScore();
        String rawScene = tick.frame() == null ? "" : tick.frame().sceneDescription();
        int frameBits = !frameHash.isEmpty() && !lastFrameHash.isEmpty() ? hamming(frameHash, lastFrameHash) : 0;
        // Research parity keeps >= 6; Android hygiene uses >= 20 hard cuts and corroborated 8-19 bit soft cuts.
        boolean sceneCut = c.perception_hygiene
                ? frameBits >= 20 || frameBits >= 8 && (motion >= .35 || salientAudio)
                : frameBits >= 6;
        if (!frameHash.isEmpty()) lastFrameHash = frameHash;

        boolean injection = false;
        String sub = tick.subtitle(), scr = tick.screenText(), scene = rawScene;
        if (c.enable_injection_defense) {
            String[] a = sanitize(sub), b = sanitize(scr), d = sanitize(rawScene);
            sub = a[0]; scr = b[0]; scene = d[0];
            injection = !a[1].isEmpty() || !b[1].isEmpty() || !d[1].isEmpty();
        }
        List<String> parts = new ArrayList<>();
        for (String p : new String[]{sub, scr, scene}) if (p != null && !p.strip().isEmpty()) parts.add(p.strip());
        String obs = String.join(" / ", parts);

        List<AutonomyTypes.Evidence> evidence = new ArrayList<>();
        for (var e : tick.evidence()) if (!injection || "user_claim_only".equals(e.source())) evidence.add(e);

        String fp = AutonomyText.md5Hex(tick.app() + "|" + tick.work() + "|" + AutonomyText.head(obs, 120)).substring(0, 12);
        for (Iterator<Map.Entry<String, double[]>> it = seen.entrySet().iterator(); it.hasNext(); )
            if (t - it.next().getValue()[0] > c.dedup_window_sec) it.remove();
        int repeats = 0;
        if (!obs.isEmpty()) {
            double[] prev = seen.get(fp);
            if (prev != null) repeats = (int) prev[1] + 1;
            seen.put(fp, new double[]{t, repeats});
        }

        Set<String> tokens = AutonomyText.tokens(obs);
        double multi;
        if (obs.isEmpty() || tokens.isEmpty()) multi = 0.0;
        else if (recentTokens.isEmpty()) multi = .85;
        else {
            double max = 0;
            for (Set<String> prev : recentTokens) {
                int inter = 0;
                for (String x : prev) if (tokens.contains(x)) inter++;
                int union = prev.size() + tokens.size() - inter;
                max = Math.max(max, inter / (double) Math.max(1, union));
            }
            multi = clamp(1.0 - max, 0.0, 1.0);
        }

        String tmpl = template(obs);
        boolean hud = false;
        if (c.enable_perception_window && !obs.isEmpty()) {
            List<String> fps = new ArrayList<>(recentFingerprints);
            int n = fps.size();
            if (n >= 2 && (fp.equals(fps.get(n - 2)) || n >= 3 && fp.equals(fps.get(n - 3))) && !fp.equals(fps.get(n - 1))) hud = true;
            if (!hud && !tmpl.isEmpty() && !recentTemplates.isEmpty()) {
                int same = 0;
                for (String pt : recentTemplates) if (pt.equals(tmpl)) same++;
                boolean ticker = HUD_TICKER.matcher(obs).find();
                if (same >= 2 && (ticker || tmpl.equals(recentTemplates.peekLast()))) hud = true;
                else if (same >= 1 && ticker && tick.subtitle().strip().isEmpty()) hud = true;
            }
        }
        boolean win = WIN.matcher(obs).find(), loss = LOSS.matcher(obs).find();
        boolean conflict = false, tears = false;
        if (c.perception_hygiene) {
            // Extended tolerant outcome rules (K.O. WINNER / LOW HP! / WARNING:BOSS / STAGE CLEAR) and conflict gate.
            var extended = PerceptionRules.outcome(obs);
            win = win || extended == PerceptionRules.Outcome.WIN;
            loss = loss || extended == PerceptionRules.Outcome.LOSS;
            conflict = PerceptionRules.conflict(obs, "");
            if (conflict) { win = false; loss = false; }
            // Phase 7: victory + crying without cheering is "moved / tears of joy", not a contradiction.
            tears = !conflict && win && PerceptionRules.tearsOfJoy(obs, new ArrayList<>(audio));
        }
        boolean outcome = win || loss;
        if (outcome || !evidence.isEmpty() || !tick.openQuestion().isEmpty() || !tick.resolvedQuestion().isEmpty()) hud = false;

        double novelty = multi;
        if (repeats > 0) novelty *= Math.pow(.25, Math.min(3, repeats));
        if (hud) novelty *= c.hud_oscillation_damp;
        if (!obs.isEmpty()) {
            push(recentTokens, tokens, tokenWindow());
            push(recentTemplates, tmpl, 6);
            push(recentFingerprints, fp, 6);
        }

        boolean scoreChanged = false;
        Matcher m = SCORE.matcher(obs);
        if (m.find()) {
            if (!lastScore.isEmpty() && !lastScore.equals(m.group(1))) scoreChanged = true;
            lastScore = m.group(1);
        }

        String cue = cue(obs, audio, tick.activity(), tense);
        if (c.perception_hygiene) {
            // Extended markers ("K.O. WINNER", "STAGE CLEAR") must reach the cue too; conflicting cues stay neutral.
            if (conflict) cue = "tense";
            else if (tears) cue = "moved";
            else if (win && !"moved".equals(cue)) cue = "win";
            else if (loss) cue = "loss";
        }
        boolean audioVisual = (sceneCut || outcome || novelty >= .45) && salientAudio;

        boolean burst = false;
        if (c.enable_perception_window && !hud && (salientAudio || sceneCut || outcome || !evidence.isEmpty() || !tick.openQuestion().isEmpty()))
            burst = window.add(t, c.burst_threshold);

        double importance = obs.isEmpty() ? 0.0 : .08;
        if (outcome) importance += .58;
        switch (cue) {
            case "surprise", "moved", "angry", "sad", "scared", "funny" -> importance += .34;
            case "interesting", "tense" -> importance += .22;
            case "music" -> importance += .16;
            default -> {}
        }
        if (salientAudio) importance += .18;
        if (audioVisual) importance += .12;
        if (scoreChanged && !hud) importance += .14;
        if (sceneCut && novelty >= .45 && !hud) importance += .10;
        if (!evidence.isEmpty()) {
            double max = -1;
            for (var e : evidence) if (e.hasEvidence()) max = Math.max(max, e.strength());
            if (max >= 0) importance += .28 * max;
        }
        if (!tick.openQuestion().isEmpty() || !tick.resolvedQuestion().isEmpty()) importance += .24;
        if (interests != null && !interests.isEmpty() && !hud) {
            boolean any = false;
            for (String it : interests) if (obs.contains(it) || tick.topics().contains(it)) { any = true; break; }
            if (any) { importance += .12; attention = clamp(attention + .15); }
        }
        if (!tick.userText().isEmpty()) attention = clamp(attention + .30);
        if (hud) importance *= c.hud_oscillation_damp;
        if (injection && obs.isEmpty()) importance = 0.0;
        importance = clamp(importance, 0.0, 1.0);

        double surprise;
        if (c.enable_perception_window && !hud && !obs.isEmpty()) {
            double impErr = Math.max(0.0, importance - emaImportance);
            double motErr = Math.abs(motion - emaMotion);
            double prior = emaCue.getOrDefault(cue, .05);
            double cueErr = "none".equals(cue) ? 0.0 : clamp(1.0 - prior, 0.0, 1.0);
            surprise = clamp(.48 * impErr + .24 * motErr + .28 * cueErr, 0.0, 1.0);
        } else surprise = 0.0;

        double alpha = predictions < 8 ? .22 : .12;
        emaImportance = (1.0 - alpha) * emaImportance + alpha * importance;
        emaMotion = (1.0 - alpha) * emaMotion + alpha * motion;
        for (var e : emaCue.entrySet()) e.setValue(e.getValue() * (1.0 - alpha));
        emaCue.put(cue, emaCue.getOrDefault(cue, 0.0) + alpha);
        predictions++;

        double wSurp = clamp(c.predictive_surprise_weight, 0.0, .40);
        double wImp = .62 - .5 * wSurp, wNov = .24 - .5 * wSurp;
        double salience = wImp * importance + wNov * novelty + wSurp * surprise + (burst ? .14 : 0.0);
        if (repeats > 0 && !outcome && evidence.isEmpty()) salience *= .35;
        if (hud) salience *= c.hud_oscillation_damp;
        salience = c.enable_perception_window ? clamp(salience, 0.0, 1.0)
                : clamp(.45 * importance + .35 * (obs.isEmpty() ? 0.0 : .6), 0.0, 1.0);

        boolean meaningful = !hud && (!obs.isEmpty() && repeats == 0 || outcome || salientAudio || !evidence.isEmpty()
                || !tick.openQuestion().isEmpty() || !tick.resolvedQuestion().isEmpty());

        return new AutonomyTypes.Packet(tick.tickId(), t, tick.activity(), tick.work(), tick.storyPos(), false, true,
                round(salience, 4), round(novelty, 4), round(importance, 4), burst, meaningful, sceneCut, outcome, audioVisual,
                userSpeaking, mediaDialogue, tense, round(attention, 4), new ArrayList<>(tick.entities()),
                new ArrayList<>(tick.topics()), obs, audioSummary, scene, cue, evidence, round(surprise, 4), round(multi, 4),
                hud, injection);
    }

    /** Distinct set of active interest topics for importance (insertion ordered for determinism). */
    static Set<String> set(List<String> values) { return new LinkedHashSet<>(values); }
}
