package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * M8 conversation arc (research modules/conversation.py): IDLE, OPENING, ENGAGED, CLIMAX, WINDING_DOWN, CLOSED;
 * continuous estimate of the user's focus, natural closure, topic fatigue, reunion after days apart, user directives
 * (quiet, avoid, resume) and a preemption guard for answers that arrive after the user spoke.
 */
final class AutonomyConversation {
    private static final Pattern CLOSURE = Pattern.compile("おやすみ|またあとで|また明日|じゃあね|バイバイ|休憩する|そろそろ寝|もう終わ|集中するね|静かにして");
    private static final Pattern SHORT = Pattern.compile("^(ふーん|へー|そうなんだ|うん|了解|ok|りょ|あー|なるほど)[。！!？?]*$",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE);
    private static final Pattern ENGAGED = Pattern.compile("[？?]|どう思う|なんで|わかる|好き|すごい|もっと|本当|確かに|面白い|ありがとう|ね！|よな|だね");
    private static final Map<String, Double> FOCUS = Map.of("勉強", .80, "読書", .60, "ゲーム", .50, "動画", .40, "音楽", .30, "雑談", .15);

    static final class State {
        double momentum = .25; String arc = "IDLE"; double focus = .25; boolean reunion; int unanswered;
        String closure = "OPEN"; String activeTopic = ""; int topicTurns;
        double lastUserTs = -1e9, lastProactiveTs = -1e9, lastSpeechTs = -1e9, lastT = 0.0;
        int speechId, roundId; double quietUntil = -1e9, avoidUntil = -1e9;
        final Set<String> banned = new LinkedHashSet<>();
        final ArrayDeque<Double> utterances = new ArrayDeque<>();
        final ArrayDeque<String> spoken = new ArrayDeque<>();
    }

    private final AutonomyConfig c;
    final State s = new State();

    AutonomyConversation(AutonomyConfig config) { c = config; }

    boolean advance(double t, String userText, String directive, boolean sessionChanged, String activity, boolean dialogue, boolean tense) {
        double dtSec = s.lastT > 0 ? Math.max(0.0, t - s.lastT) : 0.0, dtMin = dtSec / 60.0;
        s.reunion = s.lastT > 0 && dtSec >= c.reunion_gap_sec;
        if (sessionChanged || s.reunion) {
            s.closure = "OPEN"; s.unanswered = 0;
            s.momentum = s.reunion ? .30 : Math.max(.25, s.momentum * .5);
            s.quietUntil = -1e9; s.avoidUntil = -1e9; s.topicTurns = 0;
            s.arc = s.reunion ? "OPENING" : "IDLE";
        }
        s.lastT = t;
        if (c.enable_conversation_momentum && !(sessionChanged || s.reunion)) {
            s.momentum = clamp(s.momentum * Math.max(.15, 1.0 - dtMin * c.momentum_decay_per_min), .05, 1.0);
            if ("WINDING_DOWN".equals(s.closure) && dtMin >= 8.0) { s.closure = "OPEN"; s.arc = "IDLE"; }
        }
        double base = FOCUS.getOrDefault(activity, .25);
        if (dialogue) base = Math.max(base, .72);
        if (tense) base = Math.max(base, .82);
        if (!userText.strip().isEmpty()) base *= .45;
        s.focus = round(clamp(.65 * base + .35 * s.focus), 4);
        while (!s.utterances.isEmpty() && t - s.utterances.peekFirst() > 600.0) s.utterances.removeFirst();
        if (!directive.isEmpty()) {
            String d = directive.strip();
            if ("quiet".equals(d)) { s.quietUntil = Math.max(s.quietUntil, t + 1800.0); s.closure = "CLOSED"; s.arc = "CLOSED"; }
            else if (d.startsWith("avoid:")) {
                String kw = d.substring(6).strip();
                if (!kw.isEmpty()) s.banned.add(kw);
                s.avoidUntil = Math.max(s.avoidUntil, t + c.avoid_directive_cooldown_sec);
            } else if ("resume".equals(d)) { s.quietUntil = -1e9; s.avoidUntil = -1e9; s.closure = "OPEN"; s.arc = "OPENING"; }
        }
        boolean closure = false;
        String txt = userText.strip();
        if (!txt.isEmpty()) {
            s.speechId++; s.lastUserTs = t; s.unanswered = 0;
            if (CLOSURE.matcher(txt).find()) {
                closure = true;
                if (c.enable_conversation_momentum) {
                    s.closure = "CLOSED"; s.arc = "CLOSED"; s.momentum = .08;
                    if (txt.contains("静かにして") || txt.contains("集中")) s.quietUntil = Math.max(s.quietUntil, t + 1200.0);
                }
            } else if (SHORT.matcher(txt).matches() && c.enable_conversation_momentum) {
                s.momentum = clamp(s.momentum * .45, .05, 1.0); s.closure = "WINDING_DOWN"; s.arc = "WINDING_DOWN";
            } else if (ENGAGED.matcher(txt).find()) {
                s.momentum = clamp(s.momentum + .38, .05, 1.0); s.closure = "OPEN"; s.arc = s.momentum >= .72 ? "CLIMAX" : "ENGAGED";
            } else {
                s.momentum = clamp(s.momentum + .22, .05, 1.0); s.closure = "OPEN"; s.arc = s.momentum >= .38 ? "ENGAGED" : "OPENING";
            }
        } else sync();
        return closure;
    }

    private void sync() {
        if ("CLOSED".equals(s.closure)) s.arc = "CLOSED";
        else if ("WINDING_DOWN".equals(s.closure)) s.arc = "WINDING_DOWN";
        else if (s.momentum >= .74) s.arc = "CLIMAX";
        else if (s.momentum >= .42) s.arc = "ENGAGED";
        else if (s.momentum >= .22) s.arc = "OPENING";
        else s.arc = "IDLE";
    }

    double[] claim() { s.roundId++; return new double[]{s.speechId, s.roundId, s.lastUserTs}; }

    boolean preempted(double[] claim, boolean simulated) {
        if (simulated) return true;
        return claim[0] != s.speechId || claim[1] != s.roundId || claim[2] != s.lastUserTs;
    }

    boolean banned(String text, String key) {
        for (String kw : s.banned) if (text.contains(kw) || key.contains(kw)) return true;
        return false;
    }

    boolean inAvoidCooldown(double t) { return t < s.avoidUntil; }

    boolean topicFatigued(String key) {
        return c.enable_conversation_momentum && !key.isEmpty() && key.equals(s.activeTopic) && s.topicTurns >= c.topic_fatigue_turns;
    }

    double cooldown() {
        double base = c.base_cooldown_sec;
        if (!c.enable_conversation_momentum) return base;
        return base * Math.pow(1.9, Math.min(4, s.unanswered)) * (1.0 - .28 * s.momentum) * (1.0 + .35 * Math.max(0.0, s.focus - .55));
    }

    boolean inQuiet(double t) { return t < s.quietUntil; }

    double quietGap(double t) {
        double last = Math.max(s.lastUserTs, s.lastSpeechTs);
        if (last < -1e8) return 999.0;
        return Math.max(0.0, t - last);
    }

    int recentUtterances() { return s.utterances.size(); }

    List<String> spoken() { return new ArrayList<>(s.spoken); }

    void recordEmitted(double t, String text, String key, boolean proactive) {
        s.lastSpeechTs = t;
        s.utterances.addLast(t);
        while (s.utterances.size() > 64) s.utterances.removeFirst();
        s.spoken.addLast(text);
        while (s.spoken.size() > 32) s.spoken.removeFirst();
        if (!key.isEmpty() && key.equals(s.activeTopic)) s.topicTurns++;
        else { s.activeTopic = key; s.topicTurns = 1; }
        if (proactive) {
            s.lastProactiveTs = t;
            s.unanswered++;
            if (c.enable_conversation_momentum && s.unanswered > c.max_unanswered_proactive) { s.closure = "WINDING_DOWN"; s.arc = "WINDING_DOWN"; }
        }
        sync();
    }
}
