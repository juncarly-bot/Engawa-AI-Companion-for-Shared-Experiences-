package dev.muse.plus;

import java.util.ArrayList;
import java.util.List;

/**
 * Stages 2–3 and 5 of the observation pipeline. {@link #gate} decides on-device whether a situation is
 * worth a model call. {@link #decide} turns the validated model proposal into the companion's action
 * after the interruption, focus and pacing rules. Silence is a normal outcome of both.
 */
final class CompanionPolicy {
    enum Action { SPEAK, SHORT_REACTION, QUESTION, EXPRESSION, REMEMBER, WAIT, NONE }

    record Gate(boolean consult, Action local, int salience, int threshold, List<String> reasons) {
        String describe() {
            return (consult ? "AI に相談" : "端末内で " + local) + " / 注目度 " + salience + " / 基準 " + threshold
                    + " / " + String.join("、", reasons);
        }
    }

    /** lively: the expressive talk style. Voice, bubble and body reactions are paced separately. */
    record Settings(int frequency, int feedbackBias, float energy, boolean preferSilent, boolean candidatesEnabled,int gestureRate,
                    boolean lively) {
        Settings(int frequency,int bias,float energy,boolean silent,boolean enabled){
            this(frequency,bias,energy,silent,enabled,50,false);
        }
        Settings(int frequency,int bias,float energy,boolean silent,boolean enabled,int gestureRate){
            this(frequency,bias,energy,silent,enabled,gestureRate,false);
        }
    }

    /**
     * The model's validated proposal and the pacing state known to the overlay. paceReady reflects the
     * user's minimum interval between utterances, which persists across restarts.
     */
    record Proposal(String act, int score, String text, String emotion, String memoryCandidate,
                    long frameAge, boolean paceReady, long sinceReaction, String previousReaction,
                    List<String> recentTexts, boolean voiceReady) {
        Proposal(String act, int score, String text, String emotion, String memoryCandidate, long frameAge, boolean paceReady,
                 long sinceReaction, String previousReaction, List<String> recentTexts) {
            this(act, score, text, emotion, memoryCandidate, frameAge, paceReady, sinceReaction, previousReaction, recentTexts, paceReady);
        }
    }

    /** speaks(): show the bubble. voice: it may also be read aloud (SpeechTiming still waits for a pause). */
    record Final(Action action, String emotion, boolean memoryCandidate, int threshold, List<String> reasons, boolean voice) {
        Final(Action action, String emotion, boolean memoryCandidate, int threshold, List<String> reasons) {
            this(action, emotion, memoryCandidate, threshold, reasons, action == Action.SPEAK || action == Action.SHORT_REACTION || action == Action.QUESTION);
        }
        boolean speaks() { return action == Action.SPEAK || action == Action.SHORT_REACTION || action == Action.QUESTION; }
        String describe() { return action + (speaks() ? voice ? "（音声可）" : "（吹き出しのみ）" : "") + " / 発言基準 " + threshold + " / " + String.join("、", reasons); }
    }

    static int gateThreshold(int frequency) { return Math.max(20, Math.min(50, 40 - frequency / 5)); }

    /** Videos change continuously, so the bar for spending a model call is higher. */
    static int gateThreshold(int frequency, String activity) {
        return gateThreshold(frequency) + ("動画".equals(activity) ? 10 : 0);
    }

    static int gateThreshold(int frequency, String activity, boolean lively) {
        return lively ? Math.max(12, gateThreshold(frequency) - 12) : gateThreshold(frequency, activity);
    }

    static Gate gate(ContextEngine.Situation s, boolean budgetAvailable, boolean quietCached,
                     boolean pastExperience, int frequency) {
        return gate(s, budgetAvailable, quietCached, pastExperience, frequency, false);
    }

    static Gate gate(ContextEngine.Situation s, boolean budgetAvailable, boolean quietCached,
                     boolean pastExperience, int frequency, boolean lively) {
        List<String> reasons = new ArrayList<>();
        int threshold = gateThreshold(frequency, s.activity(), lively);
        if (s.userSpeaking()) {
            reasons.add("利用者が話している");
            return new Gate(false, Action.WAIT, 0, threshold, reasons);
        }
        boolean meaningful = s.fresh().stream().anyMatch(e -> e.kind() != SceneEvent.Kind.STATIC
                && e.kind() != SceneEvent.Kind.USER_SPEECH && e.kind() != SceneEvent.Kind.USER_CHAT);
        if (!meaningful) {
            reasons.add("新しい出来事なし");
            return new Gate(false, Action.NONE, 0, threshold, reasons);
        }
        int salience = Math.round(s.importance() * .7f) + Math.min(20, s.novelty() / 5);
        reasons.add("重要度" + s.importance() + "・新規性" + s.novelty());
        if (pastExperience && s.has(SceneEvent.Kind.APP_ENTER)) { salience += 10; reasons.add("過去の共同体験と関連"); }
        if (s.has(SceneEvent.Kind.LONG_DWELL)) { salience += 10; reasons.add("長時間同じ画面"); }
        boolean progressing = s.fresh().stream().anyMatch(e -> e.visual() && e.importance() >= 20);
        long progressGap = lively ? 60000 : 180000;
        if ((lively || "動画".equals(s.activity())) && progressing && (s.sinceConsult() < 0 || s.sinceConsult() >= progressGap)) {
            salience += 20;
            reasons.add("前回の判断から" + progressGap / 60000 + "分以上、場面が進行");
        }
        if (s.audioVisual()) reasons.add("画面と音が同時に変化");
        // A lively companion may comment in a bubble during dialogue; only the voice waits.
        if (s.mediaDialogue() && !s.has(SceneEvent.Kind.OUTCOME)) { salience -= lively ? 5 : 15; reasons.add("再生音の会話中"); }
        if (s.tense() && !s.audioVisual()) reasons.add("音量急増の直後");
        if (quietCached && s.importance() < 60) { salience -= 20; reasons.add("同じ状況で前回は静観"); }
        salience = Math.max(0, Math.min(100, salience));
        if (salience < threshold) {
            reasons.add("相談するほどではない");
            return new Gate(false, Action.NONE, salience, threshold, reasons);
        }
        if (!budgetAvailable) {
            reasons.add("AI 呼び出しの上限または再試行待ち");
            return new Gate(false, salience >= 60 ? Action.EXPRESSION : Action.WAIT, salience, threshold, reasons);
        }
        return new Gate(true, Action.NONE, salience, threshold, reasons);
    }

    /**
     * Without a usable model (device-only mode, or DeepSeek while offline) a consult becomes a local decision:
     * a salient moment still gets an attentive expression, everything else stays quiet. Never WAIT, which would
     * keep retrying a call that cannot happen.
     */
    static Gate deviceOnly(Gate proposal) {
        if (!proposal.consult()) return proposal;
        List<String> reasons = new ArrayList<>(proposal.reasons());
        reasons.add("端末内のみ（AI を呼ばない）");
        return new Gate(false, proposal.salience() >= 60 ? Action.EXPRESSION : Action.NONE,
                proposal.salience(), proposal.threshold(), reasons);
    }

    /** Same formula as the previous inline rule so that existing user settings keep their meaning. */
    /** Apply the final cost boundary before dispatch. Raw changes may orient the body. */
    static Gate dispatchGate(ContextEngine.Situation s, boolean budget, boolean cached, boolean past, int frequency){
        return dispatchGate(s,budget,cached,past,frequency,false);
    }

    static Gate dispatchGate(ContextEngine.Situation s, boolean budget, boolean cached, boolean past, int frequency, boolean lively){
        Gate proposal=gate(s,budget,cached,past,frequency,lively);
        if(!proposal.consult())return proposal;
        boolean content=s.fresh().stream().anyMatch(e->switch(e.kind()){
            case APP_ENTER,TEXT_CHANGE,OUTCOME,NUMBER_CHANGE,DENSE_TEXT,MEDIA_DIALOGUE,AUDIO_EVENT -> true;
            default -> false;
        });
        if(!content)return new Gate(false,Action.NONE,proposal.salience(),proposal.threshold(),
                List.of("画面差分・音量・滞在時間だけでは相談しない"));
        return proposal;
    }

    static int speechThreshold(Settings settings) {
        int calm = Math.max(25, Math.min(95, 88 - settings.frequency() / 2 + settings.feedbackBias()
                + Math.round((.5f - settings.energy()) * 12)));
        return settings.lively() ? Math.max(20, calm - 22) : calm;
    }

    static int focusPenalty(String activity, boolean lively) {
        if (!lively) return focusPenalty(activity);
        return "勉強".equals(activity) ? 8 : "読書".equals(activity) ? 3 : 0;
    }

    /** Bubbles per ten minutes in the lively style; voice is limited separately by its own interval. */
    static int utteranceCap(String activity, boolean lively) {
        if (!lively) return utteranceCap(activity);
        return switch (activity) {
            case "勉強" -> 3;
            case "読書", "動画", "音楽" -> 6;
            default -> 8;
        };
    }

    static int focusPenalty(String activity) {
        return switch (activity) {
            case "勉強", "読書" -> 10;
            case "動画", "音楽" -> 8;
            case "ゲーム" -> 3;
            default -> 0;
        };
    }

    /** Maximum utterances per ten minutes for each shared activity. */
    static int utteranceCap(String activity) {
        return switch (activity) {
            case "音楽" -> 2;
            case "動画", "読書" -> 2;
            case "勉強" -> 2;
            case "ゲーム" -> 3;
            default -> 4;
        };
    }

    /** Same spacing as Rules.mayReact, expressed with the elapsed time (-1 when there was none). */
    static boolean reactionReady(long sinceReaction, String previous, String next) {
        if (next.isEmpty()) return false;
        if (sinceReaction < 0) return true;
        return sinceReaction >= 20000 && (!next.equals(previous) || sinceReaction >= 60000);
    }

    static boolean expressionReady(long gap,String previous,String next,int rate){
        if(rate<=50)return reactionReady(gap,previous,next);
        long minimum=next.equals(previous)?60000-960L*(rate-50):20000-300L*(rate-50);
        return !next.isEmpty() && (gap<0 || gap>=minimum);
    }

    static Final decide(ContextEngine.Situation s, Proposal proposal, Settings settings) {
        List<String> reasons = new ArrayList<>();
        Proposal p = proposal;
        int base = speechThreshold(settings);
        boolean lively = settings.lively();
        // Lively: a "react" that still carries a remark is offered as a bubble (models often pick react
        // because the voice may be held back; the device decides about the voice separately).
        if (lively && "react".equals(proposal.act()) && !proposal.text().isBlank())
            p = new Proposal("speak", p.score(), p.text(), p.emotion(), p.memoryCandidate(), p.frameAge(), p.paceReady(),
                    p.sinceReaction(), p.previousReaction(), p.recentTexts(), p.voiceReady());
        final Proposal q = p;
        int threshold = Math.min(95, base + focusPenalty(s.activity(), lively));
        if (threshold != base) reasons.add(s.activity() + "中は基準+" + (threshold - base));
        boolean wantsSpeech = Rules.maySpeak(p.act(), p.score(), threshold, p.text(), "");
        boolean silentPreferred = Rules.preferSilent(settings.preferSilent(), s.activity(), p.act());
        List<String> blockers = new ArrayList<>(), voiceBlockers = new ArrayList<>();
        if (p.frameAge() >= 12000) blockers.add("観察が古い");
        // E2E-012: while the user is speaking, lively mode must hold the bubble too (voice AND bubble); media dialogue
        // and tense scenes keep silencing only the voice in lively mode.
        if (s.userSpeaking()) blockers.add("利用者が話している");
        List<String> interrupt = lively ? voiceBlockers : blockers;
        if (s.mediaDialogue()) interrupt.add("再生音の会話中");
        if (s.tense()) interrupt.add("緊迫した場面の直後");
        if (!p.paceReady()) blockers.add("前回の発言から間もない");
        if (lively && !p.voiceReady()) voiceBlockers.add("音声の間隔");
        // Lively: a climax may go two remarks over the ten-minute cap.
        int cap = utteranceCap(s.activity(), lively) + (lively && (s.importance() >= 60 || q.score() >= 90) ? 2 : 0);
        if(lively && settings.frequency()>=65 && ("動画".equals(s.activity()) || "ゲーム".equals(s.activity()) || "読書".equals(s.activity())))cap=10;
        if (s.recentUtterances() >= cap) blockers.add("10分間の発言回数の上限");
        if (silentPreferred) blockers.add("無言の反応を優先");
        if (q.recentTexts().stream().anyMatch(previous -> Rules.duplicate(q.text(), previous))) blockers.add("発言の重複");
        boolean speak = wantsSpeech && blockers.isEmpty();
        if (wantsSpeech && !speak) reasons.add("発言を見送り: " + String.join("・", blockers));
        else if (!wantsSpeech && ("speak".equals(p.act()) || "question".equals(p.act()))) reasons.add("スコア" + p.score() + "が基準未満");
        // A suppressed utterance may still show the confident emotion silently, as before.
        boolean muteToReaction = silentPreferred || wantsSpeech && !speak;
        int emotionMinimum = lively ? 60 : 75;
        String emotion = Rules.silentEmotion(muteToReaction || lively && !speak && !"wait".equals(p.act()) ? "react" : p.act(),
                p.score(), p.emotion(), emotionMinimum);
        if (speak) emotion = Rules.speechEmotion(p.score(), p.emotion(), emotionMinimum);
        else if (!expressionReady(p.sinceReaction(), p.previousReaction(), emotion,settings.gestureRate())) {
            if (!emotion.isEmpty()) reasons.add("表情反応の間隔が短い");
            emotion = "";
        }
        if (!lively && s.userSpeaking() && !speak && !emotion.isEmpty() && p.score() < 90) { emotion = ""; reasons.add("会話中は表情も控える"); }
        String candidateText = p.memoryCandidate().isBlank() && "remember".equals(p.act()) ? p.text() : p.memoryCandidate();
        boolean candidate = settings.candidatesEnabled() && !candidateText.isBlank() && !"wait".equals(p.act())
                && p.score() >= Math.max(75, base) && !"自動".equals(s.activity());
        if (!candidateText.isBlank() && !candidate) reasons.add("記憶候補は確信度不足または条件外");
        Action action;
        if (speak) {
            action = "question".equals(p.act()) ? Action.QUESTION
                    : p.text().codePointCount(0, p.text().length()) <= 12 ? Action.SHORT_REACTION : Action.SPEAK;
        } else if (!emotion.isEmpty()) action = Action.EXPRESSION;
        else if (candidate) action = Action.REMEMBER;
        else if ("wait".equals(p.act()) || wantsSpeech) action = Action.WAIT;
        else action = Action.NONE;
        if (speak && !voiceBlockers.isEmpty()) reasons.add("音声は控える: " + String.join("・", voiceBlockers));
        if (reasons.isEmpty()) reasons.add(action == Action.NONE ? "静観" : "条件を満たした");
        return new Final(action, emotion, candidate, threshold, reasons, speak && voiceBlockers.isEmpty());
    }
}
