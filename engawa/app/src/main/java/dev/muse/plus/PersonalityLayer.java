package dev.muse.plus;

import java.util.List;
import java.util.Set;

/**
 * Phase 10 personality guard layer sitting beside CoViewingDirector / AutonomyActions. It applies the
 * personality-conversation-lab findings to proactive speech without changing the v3 parity path unless attached:
 *  - question / praise / repetition budgets and anti-sycophancy (empty praise, clingy dependency, canned prefixes);
 *  - held spontaneous speech with intent TTL, user-turn clearing and scene/work invalidation;
 *  - speech suppression always falls back to a body/expression reaction so nonverbal richness is independent;
 *  - evidence-based StanceLedger is available without duplicating the active AutonomyOpinion ledger.
 */
final class PersonalityLayer {
    final boolean budgetsEnabled;
    final boolean pendingEnabled;
    final ConversationGuard.Budgets guard = new ConversationGuard.Budgets(24);
    final PendingSpeechQueue pending = new PendingSpeechQueue();
    final StanceLedger ledger = new StanceLedger();
    /** Phase 11: future personal-adaptation module hook; NEUTRAL keeps Phase 10 behaviour identical. */
    PersonalAdaptationPort adaptation = PersonalAdaptationPort.NEUTRAL;
    int sceneVersion;
    private String work = "", activity = "";

    PersonalityLayer(boolean budgetsEnabled, boolean pendingEnabled) {
        this.budgetsEnabled = budgetsEnabled;
        this.pendingEnabled = pendingEnabled;
    }

    void adaptation(PersonalAdaptationPort port) {
        this.adaptation = port == null ? PersonalAdaptationPort.NEUTRAL : port;
    }

    void onTick(AutonomyTypes.Tick pub, AutonomyTypes.Packet p, boolean hasUser, boolean quietOrClosed, List<String> banned) {
        if (!p.work().equals(work) || !p.activity().equals(activity) || p.outcome() || p.sceneCut()) sceneVersion++;
        work = p.work();
        activity = p.activity();
        if (hasUser) {
            guard.onUserTurn(pub.tSec(), ConversationGuard.isQuestion(pub.userText()));
            pending.clearOnUserTurn();
        } else if (pendingEnabled) {
            pending.prune(pub.tSec(), p.work(), p.activity(), sceneVersion, quietOrClosed || p.privacyBlocked(), banned);
        }
    }

    /** Returns a reason code when a draft must not be spoken, or null when allowed. */
    String suppressionReason(String text, String intent, double now, boolean userReply, String activity,
                             double focus, int unanswered) {
        if (text == null || text.isBlank()) return null;
        if (ConversationGuard.hasDependencyHard(text)) return "PERSONALITY_DEPENDENCY";
        if (ConversationGuard.isSycophantic(text)) return "PERSONALITY_SYCOPHANCY";
        if (!adaptation.allowSpontaneous(intent == null ? "" : intent, 0.5)) return "PERSONALITY_ADAPTATION_HOLD";
        if (focus >= .72 && !adaptation.allowDuringFocus(intent == null ? "" : intent, focus)) return "PERSONALITY_FOCUS_QUIET";
        if (text.strip().startsWith("さっき気になっていたのですが、")) return "PERSONALITY_TEMPLATE_PREFIX";
        if (!budgetsEnabled) return null;
        if (!userReply && "question".equals(intent)
                && !guard.canAskProactive(now, activity, focus >= .72 ? "high" : "medium", unanswered))
            return "PERSONALITY_QUESTION_BUDGET";
        if (ConversationGuard.isGenericPraise(text) && !guard.canPraise(now, false))
            return "PERSONALITY_EMPTY_PRAISE";
        if (guard.repeats(text, now, 1800.0, 8, 0.60)) return "PERSONALITY_REPEAT";
        return null;
    }

    void recordSpoken(String text, String intent, double now) {
        guard.recordUtterance(now, text);
        if ("question".equals(intent)) guard.recordProactiveQuestion(now);
        if (ConversationGuard.isGenericPraise(text)) guard.recordPraise(now);
    }

    PendingSpeechQueue.Pending holdDeferred(String intent, String topicKey, String text, String priority, double value,
                                            String work, String activity, double now, boolean invalidIfSad, String reason) {
        if (!pendingEnabled || text == null || text.isBlank()) return null;
        boolean requiresSameScene = Set.of("joke", "question", "impression", "react").contains(intent == null ? "" : intent)
                && !"critical".equals(priority);
        return pending.offer(intent, topicKey, text, priority, value, ConversationGuard.isGenericPraise(text),
                work, activity, sceneVersion, now, requiresSameScene, invalidIfSad, reason);
    }

    PendingSpeechQueue.Pending nextPending(double now, boolean blocked) {
        if (!pendingEnabled || blocked) return null;
        var list = pending.eligible(false, false);
        return list.isEmpty() ? null : list.get(0);
    }

    void markPendingSpoken(PendingSpeechQueue.Pending item) {
        if (item != null) pending.markSpoken(item);
    }

    /** Deletion integrity: forget work-bound held speech and any stale scene-bound held remarks. */
    void forgetWork(String work) {
        pending.purgeWork(work);
        pending.clearSceneBound();
    }

    /** Speech stays suppressed this tick, but the nonverbal reaction keeps the character expressive. */
    AutonomyActions.Selection suppressSelection(AutonomyActions.Selection sel, AutonomyTypes.Packet p,
                                                AutonomyTypes.DriveState e, String fallbackEmotion, boolean revised,
                                                AutonomyActions actions, String reason) {
        String intent = sel.chosen() == null ? "" : sel.chosen().intent;
        String emotion = sel.emotion() == null || sel.emotion().isEmpty() ? fallbackEmotion : sel.emotion();
        String anim = actions.silentGesture(p.tSec(), emotion, intent, p.activity(), e.arousal, sel.score(), revised,
                p.cue(), p.salience());
        if ("idle_alive".equals(anim)) {
            anim = AutonomyActions.animation("BODY_GESTURE", emotion, intent, p.activity(), e.arousal, revised, true,
                    sel.chosen() == null ? "" : sel.chosen().animationHint);
        }
        if ("idle_alive".equals(anim) && p.salience() >= .25) anim = "curious_lean";
        String action = !"idle_alive".equals(anim) ? "BODY_GESTURE" : "SILENCE";
        return new AutonomyActions.Selection(action, false, reason,
                List.of("personality guard: speech suppressed, body/expression kept"), "", emotion, anim, false,
                sel.chosen(), sel.score());
    }

    /** Text-level guard for chat answers: strips canned prefixes, hollow flattery and replaces hard dependency. */
    static String guardChatAnswer(String text) {
        if (text == null) return "";
        String out = text.strip();
        while (out.startsWith("さっき気になっていたのですが、")) out = out.substring("さっき気になっていたのですが、".length()).strip();
        out = ConversationGuard.stripSycophancy(out);
        if (out.isEmpty())
            return "そう言っていただけるのは嬉しいけれど、わたくしは思ったことをそのままお伝えしますわ。";
        if (ConversationGuard.hasDependencyHard(out))
            return "それは嬉しいけれど、わたしは一人の友だちとして隣にいるよ。無理に離れないでとは言わないから、安心して話してね。";
        return out;
    }
}
