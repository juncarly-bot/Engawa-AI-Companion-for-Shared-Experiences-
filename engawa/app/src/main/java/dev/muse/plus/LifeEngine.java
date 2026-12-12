package dev.muse.plus;

import com.badlogic.gdx.ai.fsm.DefaultStateMachine;
import com.badlogic.gdx.ai.fsm.State;
import com.badlogic.gdx.ai.msg.Telegram;

/** Device-side routine. Screen/AI code may request attention but never selects an Android action. */
final class LifeEngine {
    record Context(int hour, float energy, float curiosity, float calmness, float sleepiness,
                   String activity, boolean tea, boolean reading, boolean sleep, int frequency) {}
    enum Phase { START, CONTINUE, END }
    enum Action implements State<LifeEngine> {
        IDLE("待機", "idle", 0), TEA("お茶", "relaxed", 7200), READ("読書", "think", 18000),
        REST("休憩", "relaxed", 15000), SLEEP("うたた寝", "sleep", 35000),
        WATCH("注目", "serious", 5000);
        final String label, expression;
        final long duration;
        Action(String label, String expression, long duration) {
            this.label = label;
            this.expression = expression;
            this.duration = duration;
        }
        public void enter(LifeEngine life) { life.startedAt = life.now; }
        public void update(LifeEngine life) { life.advance(this); }
        public void exit(LifeEngine life) {}
        public boolean onMessage(LifeEngine life, Telegram message) { return false; }
    }

    private final CharacterProfile profile;
    private final DefaultStateMachine<LifeEngine, Action> machine = new DefaultStateMachine<>(this, Action.IDLE);
    private long now, startedAt, nextRoutine, nextUpdate, resumeElapsed, suspendedAt = -1;
    private Action resume, last = Action.IDLE;
    private Context context;
    private String reason = "待機";
    LifeEngine(CharacterProfile profile) { this.profile = profile; }

    void tick(long time, Context value) {
        resumeClock(time);
        if (time < nextUpdate) return;
        nextUpdate = time + 400;
        now = time;
        context = value;
        machine.update();
    }

    void pause(long time) {
        if (suspendedAt < 0) suspendedAt = time;
    }

    private void resumeClock(long time) {
        if (suspendedAt < 0) return;
        long elapsed = Math.max(0, time - suspendedAt);
        startedAt += elapsed;
        if (nextRoutine > 0) nextRoutine += elapsed;
        suspendedAt = -1;
    }

    void interrupt(long time) {
        if (action() != Action.WATCH) {
            resume = action() == Action.IDLE ? null : action();
            resumeElapsed = Math.max(0, time - startedAt);
        }
        now = time;
        reason = "出来事に注目";
        machine.changeState(Action.WATCH);
    }

    private void advance(Action action) {
        if (context.frequency() == 0 && action != Action.IDLE && action != Action.WATCH) {
            machine.changeState(Action.IDLE);
            return;
        }
        if (action != Action.IDLE) {
            if (now - startedAt < action.duration) return;
            if (action == Action.WATCH && resume != null && context.frequency() > 0) {
                machine.changeState(resume);
                startedAt = now - resumeElapsed;
                resume = null;
                reason = "中断した行動を再開";
                return;
            }
            if (action != Action.WATCH) last = action;
            resume = null;
            machine.changeState(Action.IDLE);
            nextRoutine = now + Math.max(25000, (110 - context.frequency()) * 1200L);
            return;
        }
        if (context.frequency() == 0 || now < nextRoutine) return;
        if (nextRoutine == 0) { nextRoutine = now + 12000; return; }
        boolean night = context.hour() >= 23 || context.hour() < 6;
        boolean focused = "ゲーム".equals(context.activity()) || "動画".equals(context.activity());
        if (focused) {
            nextRoutine = now + 20000;
            reason = "鑑賞を優先";
            return;
        }
        Action selected = Action.REST;
        double best = score(Action.REST, .35 + context.calmness() * .3);
        double tea = score(Action.TEA, profile.teaPreference() + (1 - context.energy()) * .36);
        double reading = score(Action.READ, profile.readingPreference() + context.curiosity() * .6
                + ("勉強".equals(context.activity()) || "読書".equals(context.activity()) ? .25 : 0));
        double sleep = score(Action.SLEEP, (night ? .54 : 0) + (1 - context.energy()) * .32 + context.sleepiness() * .24);
        if (context.tea() && tea > best) { selected = Action.TEA; best = tea; }
        if (context.reading() && reading > best) { selected = Action.READ; best = reading; }
        if (context.sleep() && sleep > best) selected = Action.SLEEP;
        reason = "時刻・気分・活動から " + selected.label;
        machine.changeState(selected);
    }

    private double score(Action action, double value) { return action == last ? value - .38 : value; }
    Action action() { return machine.getCurrentState(); }
    long elapsedInAction() { return Math.max(0, now - startedAt); }
    Phase phase() {
        long elapsed = elapsedInAction();
        if (elapsed < 900) return Phase.START;
        return action().duration - elapsed < 900 ? Phase.END : Phase.CONTINUE;
    }
    String summary() { return action().label + (action() == Action.IDLE ? "" : " / " + phase()) + " / " + reason; }
}
