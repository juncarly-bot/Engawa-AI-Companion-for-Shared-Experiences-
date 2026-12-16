package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static dev.muse.plus.AutonomyText.clamp;
import static dev.muse.plus.AutonomyText.round;

/**
 * M9 action selection (research modules/action_select.py, animations.py, nonverbal.py): the ordered gate chain with
 * reason codes, hybrid BM25 + Jaccard + semantic anti-repeat over a foreground window, the fast path for wins,
 * comebacks and opinion revisions, and the choice among the 53 Engawa animations. The result names an animation;
 * playing and interpolating it stays with {@link MascotTrack} and friends.
 */
final class AutonomyActions {
    /** Anti-repeat corpus of committed proactive remarks. */
    static final class AntiRepeat {
        record Entry(double t, String text, List<String> tokens, float[] emb) {}
        final double ttl; final boolean useTtl; final AutonomyEmbedder embedder;
        final ArrayDeque<Entry> entries = new ArrayDeque<>();
        AntiRepeat(double ttl, boolean useTtl, AutonomyEmbedder embedder) { this.ttl = ttl; this.useTtl = useTtl; this.embedder = embedder; }

        void add(double t, String text) {
            var toks = AutonomyText.tokenList(text);
            if (toks.isEmpty()) return;
            entries.addLast(new Entry(t, text, toks, embedder.encode(text)));
            while (entries.size() > 80) entries.removeFirst();
        }

        private List<Entry> foreground(double now) {
            List<Entry> all = new ArrayList<>(entries), out = new ArrayList<>();
            if (useTtl) { for (var e : all) if (now - e.t <= ttl) out.add(e); }
            else out.addAll(all.subList(Math.max(0, all.size() - 6), all.size()));
            return out;
        }

        double bm25(String draft, double now) {
            var q = AutonomyText.tokenList(draft);
            if (q.isEmpty() || entries.isEmpty()) return 0.0;
            var fg = foreground(now);
            if (fg.isEmpty()) return 0.0;
            int nBg = entries.size();
            Map<String, Integer> df = new HashMap<>();
            for (var e : entries) for (String term : new LinkedHashSet<>(e.tokens)) df.merge(term, 1, Integer::sum);
            double avg = 0;
            for (var e : fg) avg += e.tokens.size();
            avg /= Math.max(1, fg.size());
            double best = 0, k1 = 1.2, b = .75;
            Set<String> qs = new LinkedHashSet<>(q);
            for (var e : fg) {
                Map<String, Integer> tf = new HashMap<>();
                for (String term : e.tokens) tf.merge(term, 1, Integer::sum);
                int dl = e.tokens.size();
                double score = 0;
                for (String term : qs) {
                    int f = tf.getOrDefault(term, 0);
                    if (f == 0) continue;
                    int d = df.getOrDefault(term, 0);
                    double idf = Math.log((nBg - d + .5) / (d + .5) + 1.0);
                    score += idf * (f * (k1 + 1.0)) / (f + k1 * (1.0 - b + b * dl / Math.max(1.0, avg)));
                }
                if (score > best) best = score;
            }
            return best;
        }

        double maxJaccard(String draft, double now) {
            double best = 0;
            for (var e : entries) if (!useTtl || now - e.t <= 3600.0) best = Math.max(best, AutonomyText.jaccard(draft, e.text));
            return best;
        }

        double maxSemantic(String draft, double now) {
            if (entries.isEmpty() || draft.strip().isEmpty()) return 0.0;
            float[] q = embedder.encode(draft);
            var fg = foreground(now);
            if (fg.isEmpty()) return 0.0;
            double best = Double.NEGATIVE_INFINITY;
            for (var e : fg) best = Math.max(best, AutonomyEmbedder.dot(q, e.emb));
            return best;
        }
    }

    record Selection(String action, boolean voice, String reason, List<String> reasons, String text, String emotion,
                     String animation, boolean defer, AutonomyTypes.Candidate chosen, double score) {}

    private final AutonomyConfig c;
    final AntiRepeat antiRepeat;
    double lastGestureTs = -1e9;
    String lastGesture = "";

    AutonomyActions(AutonomyConfig config, AutonomyEmbedder embedder) {
        c = config;
        antiRepeat = new AntiRepeat(config.anti_repeat_fg_ttl_sec, config.enable_anti_repeat_fg_ttl, embedder);
    }

    /** research animations.select_animation. */
    static String animation(String action, String emotion, String intent, String activity, double arousal, boolean revised,
                            boolean silent, String hint) {
        if (hint != null && AutonomyPersona.ALL_ANIMATIONS.contains(hint) && !silent) return hint;
        if (revised) return "realization";
        switch (intent == null ? "" : intent) {
            case "opinion_disagree": return silent ? "head_shake" : "debate";
            case "opinion_form", "opinion_hold": return silent ? "curious_lean" : "explain";
            case "question": return silent ? "curious_lean" : "interesting";
            case "resurface": return silent ? "nod" : "explain";
            case "closure": return !"自動".equals(activity) ? "nod" : "rest";
            case "reflection": return arousal > .45 ? "realization" : "emotional_silence";
            default: break;
        }
        String emo = (emotion == null || emotion.isEmpty() ? "none" : emotion).toLowerCase(java.util.Locale.ROOT);
        if (silent || "BODY_GESTURE".equals(action)) {
            switch (emo) {
                case "happy", "joy", "win": return arousal < .55 ? "nod" : "victory";
                case "funny": return "laugh_shoulder";
                case "surprise": return arousal > .72 ? "startled" : "surprise";
                case "sad": return "読書".equals(activity) ? "book_sad" : "emotional_silence";
                case "moved": return "emotional_silence";
                case "angry": return "head_shake";
                case "scared": return "scared_watch";
                case "tense", "worry": return arousal > .5 ? "tense" : "nervous";
                case "frustrated": return "frustrated";
                case "curious": return "読書".equals(activity) ? "book_react" : "curious_lean";
                default:
                    if ("music".equals(emo) || "音楽".equals(activity)) return "head_bob";
                    if ("読書".equals(activity)) return "read";
                    return "idle_alive";
            }
        }
        switch (emo) {
            case "happy", "joy", "win":
                if ("ゲーム".equals(activity) && arousal >= .75) return "victory_comeback";
                return arousal >= .62 ? "victory" : "win";
            case "funny": return arousal >= .65 ? "laugh_hard" : "laugh";
            case "surprise": return arousal >= .78 ? "startled" : "surprise";
            case "sad": return "読書".equals(activity) ? "book_sad" : arousal >= .7 ? "cry" : "sad";
            case "moved": return "moved";
            case "angry": return arousal >= .78 ? "angry_big" : "angry";
            case "disappointed": return "head_shake";
            case "scared": return "scared_watch";
            case "worry": return "nervous";
            case "frustrated": return "frustrated";
            case "shy": return "pet_shy";
            case "curious": return "interesting";
            default:
                if ("music".equals(emo) || "音楽".equals(activity)) return arousal >= .65 ? "dance" : "music";
                return "idle_alive";
        }
    }

    private boolean gestureReady(double now, String anim, boolean salient) {
        double min = salient ? c.micro_gesture_cooldown_sec : 12.0;
        if (now - lastGestureTs < min) return false;
        double same = salient ? 18.0 : 42.0;
        return !(anim.equals(lastGesture) && now - lastGestureTs < same);
    }

    private static final Set<String> REACT_CUES = Set.of("win", "loss", "surprise", "funny", "sad", "moved", "angry", "scared", "tense", "music");

    String silentGesture(double now, String emotion, String intent, String activity, double arousal, double score, boolean revised,
                         String cue, double salience) {
        boolean salient = !"none".equals(cue) && !cue.isEmpty() && (salience >= .35 || score >= c.gesture_threshold * .85);
        if (score < c.gesture_threshold && !revised && !salient) return "idle_alive";
        String effective = REACT_CUES.contains(cue) ? "react" : intent;
        double a = Set.of("win", "surprise", "funny", "angry").contains(cue) ? Math.max(arousal, .60) : arousal;
        String anim = animation("BODY_GESTURE", emotion, effective, activity, a, revised, true, "");
        if ("idle_alive".equals(anim) || !gestureReady(now, anim, salient)) return "idle_alive";
        lastGestureTs = now;
        lastGesture = anim;
        return anim;
    }

    private static boolean quietHour(int hour, int start, int end) {
        if (start == end) return false;
        return start < end ? start <= hour && hour < end : hour >= start || hour < end;
    }

    private Selection sel(String action, boolean voice, String reason, String why, String text, String emotion, String anim,
                          boolean defer, AutonomyTypes.Candidate cand, double score) {
        return new Selection(action, voice, reason, List.of(why), text, emotion, anim, defer, cand, score);
    }

    Selection select(AutonomyTypes.Packet p, AutonomyTypes.DriveState e, AutonomyConversation conv, List<AutonomyTypes.Scored> ranked,
                     int hour, boolean userText, boolean preempted, boolean revised, String fallback) {
        double now = p.tSec();
        if (userText && !ranked.isEmpty()) {
            var cand = ranked.get(0).candidate(); double score = ranked.get(0).score();
            String emo = cand.emotion == null || cand.emotion.isEmpty() ? fallback : cand.emotion;
            String anim = animation("SPEAK", emo, cand.intent, p.activity(), e.arousal, revised, false, cand.animationHint);
            return sel("SPEAK", !p.mediaDialogue(), "USER_REPLY_DELIVERED", "利用者の直接発言に応答", cand.text, emo, anim, false, cand, score);
        }
        if (p.privacyBlocked()) return sel("SILENCE", false, "PASS_PRIVACY", "保護画面または外部送信不可のため静観", "", "none", "idle_alive", false, null, 0);
        if (p.hudOscillation()) return sel("SILENCE", false, "PASS_HUD_OSCILLATION", "HUD交互変化/数値揺れのため静観", "", "none", "idle_alive", false, null, 0);
        if (ranked.isEmpty()) {
            String anim = silentGesture(now, fallback, "react", p.activity(), e.arousal, p.salience(), revised, p.cue(), p.salience());
            return sel("idle_alive".equals(anim) ? "SILENCE" : "BODY_GESTURE", false, "PASS_NO_CANDIDATE", "発話候補なし", "", fallback, anim, false, null, 0);
        }
        var cand = ranked.get(0).candidate(); double score = ranked.get(0).score();
        String emo = cand.emotion != null && !cand.emotion.isEmpty() && !"none".equals(cand.emotion) ? cand.emotion : fallback;
        boolean deferable = score >= c.defer_threshold;
        if (conv.banned(cand.text, cand.topicKey)) return sel("SILENCE", false, "PASS_USER_DIRECTIVE", "利用者の話題回避指定に一致", "", "none", "idle_alive", false, cand, score);
        if (conv.inQuiet(now)) return sel("SILENCE", false, "PASS_QUIET_DIRECTIVE", "静観リクエスト中", "", "none", "idle_alive", deferable, cand, score);
        if (conv.inAvoidCooldown(now) && !p.outcome())
            return sel(deferable ? "DEFER" : "SILENCE", false, "PASS_AVOID_COOLDOWN", "話題回避指定直後のクールダウン中", "", "none", "idle_alive", deferable, cand, score);
        if (preempted || p.userSpeaking()) {
            String anim = silentGesture(now, emo, cand.intent, p.activity(), e.arousal, score, revised, p.cue(), p.salience());
            return sel("idle_alive".equals(anim) ? "DEFER" : "BODY_GESTURE", false, preempted ? "DELIVERY_PREEMPTED" : "PASS_USER_BUSY",
                    preempted ? "生成中に利用者が介入" : "利用者が発話中", "", emo, anim, deferable && !preempted, cand, score);
        }
        if (!c.enable_action_gate_chain) {
            if (score >= c.speak_threshold) {
                String anim = animation("SPEAK", emo, cand.intent, p.activity(), e.arousal, revised, false, cand.animationHint);
                return sel("question".equals(cand.intent) ? "QUESTION" : "SPEAK", true, "CHAT_DELIVERED_UNGATED", "ゲートチェーン無効", cand.text, emo, anim, false, cand, score);
            }
            return sel("SILENCE", false, "PASS_BELOW_SPEAK_THRESHOLD", "閾値未満", "", "none", "idle_alive", deferable, cand, score);
        }
        boolean major = p.outcome() || revised || Set.of("surprise", "moved", "funny").contains(p.cue()) && p.salience() >= .72
                && !p.mediaDialogue() && !p.tense();
        if (quietHour(hour, c.quiet_hour_start, c.quiet_hour_end) && !major && !"critical".equals(cand.priority)) {
            String anim = silentGesture(now, emo, cand.intent, p.activity(), e.arousal, score, revised, p.cue(), p.salience());
            return sel("idle_alive".equals(anim) ? "SILENCE" : "BODY_GESTURE", false, "PASS_NIGHT_QUIET", "夜間静黙帯", "", emo, anim, deferable, cand, score);
        }
        if (e.userDistress >= .55 && "staged_resurface".equals(cand.source))
            return sel("SILENCE", false, "PASS_USER_DISTRESS", "利用者の緊張/負担が高いため雑談再提起を控える", "", "worry", "idle_alive", true, cand, score);
        String block = null;
        if (p.mediaDialogue() && !(p.outcome() && "critical".equals(cand.priority))) block = "PASS_MEDIA_DIALOGUE";
        else if (p.tense() && !p.outcome()) block = "PASS_TENSE_MOMENT";
        else if ("勉強".equals(p.activity()) && ("association".equals(cand.source) || "staged_resurface".equals(cand.source))) block = "PASS_STUDY_FOCUS";
        if (block != null) {
            if ("PASS_MEDIA_DIALOGUE".equals(block) && c.allow_bubble_during_dialogue && score >= c.speak_threshold + .14) {
                String anim = animation("BUBBLE_ONLY", emo, cand.intent, p.activity(), e.arousal, revised, false, cand.animationHint);
                return sel("BUBBLE_ONLY", false, "BUBBLE_DELIVERED_DIALOGUE", "台詞中のため吹き出しのみ", cand.text, emo, anim, false, cand, score);
            }
            String anim = silentGesture(now, emo, cand.intent, p.activity(), e.arousal, score, revised, p.cue(), p.salience());
            String action = !"idle_alive".equals(anim) ? "BODY_GESTURE" : deferable ? "DEFER" : "SILENCE";
            return sel(action, false, block, "割り込み回避のため感情連動の無言表現または保留", "", emo, anim, deferable, cand, score);
        }
        var st = conv.s;
        if ("CLOSED".equals(st.closure)) return sel("SILENCE", false, "PASS_CLOSED", "会話収束済み", "", "none", "idle_alive", deferable, cand, score);
        if (c.enable_conversation_momentum && st.unanswered > c.max_unanswered_proactive && !major)
            return sel(deferable ? "DEFER" : "SILENCE", false, "PASS_UNANSWERED_BACKOFF", "連続未応答のため自発発話を控え保留", "", emo, "idle_alive", deferable, cand, score);
        if (conv.topicFatigued(cand.topicKey) && !major)
            return sel("SILENCE", false, "PASS_TOPIC_FATIGUE", "同一話題の連続発話を抑制", "", emo, "idle_alive", false, cand, score);
        double cooldown = conv.cooldown();
        boolean outcomeOk = major && now - st.lastProactiveTs >= c.outcome_cooldown_sec;
        if (now - st.lastProactiveTs < cooldown && !outcomeOk) {
            String anim = silentGesture(now, emo, cand.intent, p.activity(), e.arousal, score, revised, p.cue(), p.salience());
            return sel(!"idle_alive".equals(anim) ? "BODY_GESTURE" : deferable ? "DEFER" : "SILENCE", false, "PASS_COOLDOWN",
                    "クールダウン中(" + AutonomyText.fixed(cooldown, 0) + "s)", "", emo, anim, deferable, cand, score);
        }
        int cap = c.utterances_per_10min_cap + (major ? 2 : 0);
        if (conv.recentUtterances() >= cap)
            return sel(deferable ? "DEFER" : "SILENCE", false, "PASS_RATE_CAP", "10分間の上限到達", "", emo, "idle_alive", deferable, cand, score);
        if (!major) {
            double jac = antiRepeat.maxJaccard(cand.text, now), bm = antiRepeat.bm25(cand.text, now), sem = antiRepeat.maxSemantic(cand.text, now);
            if (jac >= c.anti_repeat_jaccard_max || bm >= c.anti_repeat_bm25_max || sem >= c.anti_repeat_semantic_max)
                return sel("SILENCE", false, "PASS_DUPLICATE_FG_TTL", "重複抑制(jaccard=" + AutonomyText.fixed(jac, 2) + ", bm25="
                        + AutonomyText.fixed(bm, 2) + ", sem=" + AutonomyText.fixed(sem, 2) + ")", "", "none", "idle_alive", false, cand, score);
        }
        double threshold = c.speak_threshold;
        if (major) threshold = Math.max(.32, threshold - .12);
        if ("勉強".equals(p.activity())) threshold += c.study_focus_penalty;
        else if ("読書".equals(p.activity())) threshold += c.reading_focus_penalty;
        if (c.enable_conversation_momentum && "WINDING_DOWN".equals(st.closure) && !major) threshold += .14;
        if (!c.enable_thought_separation) threshold = .22;
        if (score < threshold) {
            String anim = silentGesture(now, emo, cand.intent, p.activity(), e.arousal, score, revised, p.cue(), p.salience());
            String action = !"idle_alive".equals(anim) ? "BODY_GESTURE" : deferable ? "DEFER" : "SILENCE";
            return sel(action, false, "PASS_BELOW_SPEAK_THRESHOLD", "スコア" + AutonomyText.fixed(score, 2) + "<閾値" + AutonomyText.fixed(threshold, 2),
                    "", emo, anim, deferable, cand, score);
        }
        String action = "question".equals(cand.intent) ? "QUESTION" : AutonomyText.length(cand.text) <= 18 ? "SHORT_REACTION" : "SPEAK";
        String anim = animation(action, emo, cand.intent, p.activity(), e.arousal, revised, false, cand.animationHint);
        return sel(action, true, "CHAT_DELIVERED", "スコア" + AutonomyText.fixed(score, 2) + ">=閾値" + AutonomyText.fixed(threshold, 2),
                cand.text, emo, anim, false, cand, score);
    }

    /** research nonverbal.build_expression_candidates, ranked best first. */
    static List<AutonomyTypes.Expression> expressions(AutonomyTypes.Packet p, AutonomyTypes.DriveState e, double topScore,
                                                     boolean speechAllowed, double speak, double defer, double focus, int boredom,
                                                     boolean revised, String fallback) {
        List<AutonomyTypes.Expression> out = new ArrayList<>();
        String cue = p.cue(), emo = fallback == null || fallback.isEmpty() ? "none" : fallback;
        if (speechAllowed && topScore >= speak)
            out.add(new AutonomyTypes.Expression("SPEAK", "SPEAK", animation("SPEAK", emo, "react", p.activity(), e.arousal, revised, false, ""),
                    emo, round(clamp(topScore), 4), "十分な情報価値と自然な発話タイミングが揃ったため声に出して共有"));
        if ("moved".equals(cue) || "sad".equals(cue) || "moved".equals(emo) || "sad".equals(emo)) {
            double s = clamp(.68 + .25 * p.importance() - (speechAllowed && topScore >= speak + .12 ? .15 : 0.0));
            String anim = "sad".equals(cue) && "読書".equals(p.activity()) ? "book_sad" : "emotional_silence";
            out.add(new AutonomyTypes.Expression("MOVED_SILENCE", "BODY_GESTURE", anim, "moved".equals(cue) || "sad".equals(cue) ? cue : emo,
                    round(s, 4), "感動・切なさの余韻を邪魔せず静かに見つめて共鳴する"));
        }
        if ("surprise".equals(cue) || "scared".equals(cue) || p.surprise() >= .48 || revised) {
            double s = clamp(.62 + .28 * Math.max(p.surprise(), p.importance()));
            String anim = revised ? "realization" : e.arousal >= .68 ? "startled" : "surprise";
            out.add(new AutonomyTypes.Expression("STARTLED_GLANCE", "BODY_GESTURE", anim, "surprise", round(s, 4),
                    "予想外の展開に驚き、言葉を遮らず視線と動作で反応する"));
        }
        if ("interesting".equals(cue) || "tense".equals(cue) || p.salience() >= .42 || e.curiosity >= .60) {
            double s = clamp(.52 + .28 * p.salience() + .12 * e.curiosity);
            String anim = "読書".equals(p.activity()) ? "book_react" : p.tense() ? "tense" : "curious_lean";
            out.add(new AutonomyTypes.Expression("CURIOUS_LEAN", "BODY_GESTURE", anim, p.tense() ? "worry" : "curious", round(s, 4),
                    "気になる変化や伏線に気づき、画面をそっと覗き込む"));
        }
        if ("win".equals(cue) || "funny".equals(cue) || "music".equals(cue) || e.valence >= .28) {
            double s = clamp(.46 + .24 * Math.max(0.0, e.valence) + ("funny".equals(cue) || "music".equals(cue) ? .18 : 0.0));
            String anim = "funny".equals(cue) ? "laugh_shoulder" : "music".equals(cue) ? "head_bob" : "nod";
            out.add(new AutonomyTypes.Expression("SILENT_SMILE", "BODY_GESTURE", anim, "funny".equals(cue) ? "funny" : "music".equals(cue) ? "music" : "happy",
                    round(s, 4), "言葉を重ねず穏やかな微笑み・うなずきで空気を共有する"));
        }
        if (topScore >= defer && !(speechAllowed && topScore >= speak))
            out.add(new AutonomyTypes.Expression("THINK_DEFER", "DEFER", p.salience() >= .35 ? "curious_lean" : "idle_alive", "curious",
                    round(clamp(topScore + .06), 4), "心の中で思考を熟成させ、落ち着いた区切りで自然に切り出す"));
        if (boredom >= 3 && !p.privacyBlocked() && focus < .72) {
            String[] cycle = {"tea", "stretch", "look_around", "rest"};
            out.add(new AutonomyTypes.Expression("BORED_SHIFT", "BODY_GESTURE", cycle[boredom % cycle.length], "none",
                    round(clamp(.56 + .06 * Math.min(5, boredom)), 4), "変化の少ない時間が続いたため、お茶や伸びなど自律的な別行動をとる"));
        }
        boolean calm = "勉強".equals(p.activity()) || "読書".equals(p.activity()) || p.mediaDialogue() || p.tense();
        double quiet = clamp(.42 + .45 * focus + (calm ? .25 : 0.0));
        String quietAnim = "読書".equals(p.activity()) || "勉強".equals(p.activity()) ? "read" : "idle_alive";
        out.add(new AutonomyTypes.Expression("QUIET_FOCUS", "SILENCE", AutonomyPersona.ALL_ANIMATIONS.contains(quietAnim) ? quietAnim : "idle_alive",
                "none", round(quiet, 4), "利用者の集中や静かな空気を尊重して傍らで静かに過ごす"));
        out.sort(Comparator.comparingDouble(AutonomyTypes.Expression::score).reversed());
        return out;
    }
}
