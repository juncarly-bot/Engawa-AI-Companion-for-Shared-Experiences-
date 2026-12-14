package dev.muse.plus;

import com.badlogic.gdx.ai.fsm.DefaultStateMachine;
import com.badlogic.gdx.ai.fsm.State;
import com.badlogic.gdx.ai.msg.Telegram;

/**
 * Device-side routine. Screen/AI code may request attention but never selects an Android action.
 * An interrupted action (tea, reading, rest, nap) is kept with its progress and its prop while Engawa
 * watches or talks, and resumes from there; a bookmarked book survives a long absence, tea goes cold.
 */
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

    private CharacterProfile profile;
    private final DefaultStateMachine<LifeEngine, Action> machine = new DefaultStateMachine<>(this, Action.IDLE);
    private long now, startedAt, nextRoutine, nextUpdate, resumeElapsed, suspendedAt = -1;
    private Action resume, last = Action.IDLE;
    private Context context;
    private String reason = "待機";
    LifeEngine(CharacterProfile profile) { this.profile = profile; }

    void tick(long time, Context value) {
        resumeClock(time);
        now = time;
        if (time < nextUpdate) return;
        nextUpdate = time + 400;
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

    /** Join a break without losing a bookmark or restarting the same gesture. */
    boolean join(Action requested, long time, Context settings) {
        if (requested != Action.TEA && requested != Action.READ && requested != Action.REST) return false;
        if (settings.frequency() <= 0 || "ゲーム".equals(settings.activity()) || "動画".equals(settings.activity())
                || requested == Action.TEA && !settings.tea() || requested == Action.READ && !settings.reading()
                || action() == Action.WATCH) return false;
        resumeClock(time);
        now = time;
        if (action() == requested) return true;
        if (resume != null) return false;
        if (action() == Action.READ && settings.reading()) {
            resume = Action.READ;
            resumeElapsed = Math.min(Action.READ.duration, elapsedInAction());
        }
        machine.changeState(requested);
        reason = "一緒に" + requested.label;
        return true;
    }

    void interrupt(long time) {
        if (action() != Action.WATCH && resume == null) {
            resume = action() == Action.IDLE ? null : action();
            resumeElapsed = Math.max(0, time - startedAt);
        }
        now = time;
        reason = "出来事に注目";
        machine.changeState(Action.WATCH);
    }

    void profile(CharacterProfile value) { profile = value; }

    /** Small item in hand or on the lap: "cup", "book" or "". Kept while the action is interrupted. */
    String prop() {
        Action a = action() == Action.WATCH || action() == Action.IDLE ? resume : action();
        return a == Action.TEA ? "cup" : a == Action.READ ? "book" : "";
    }

    /** The action waiting to resume (null if none). */
    Action interrupted() { return resume; }

    /** 0–1 progress of the current action, or of the interrupted one while watching. */
    float progress() {
        if (action() == Action.WATCH || action() == Action.IDLE)
            return resume == null || resume.duration == 0 ? 0 : Math.min(1f, (float) resumeElapsed / resume.duration);
        return action().duration == 0 ? 0 : Math.min(1f, (float) elapsedInAction() / action().duration);
    }

    String stage() {
        long t = elapsedInAction();
        return switch (action()) {
            case TEA -> t < 800 ? "hold" : t < 2200 ? "aroma" : t < 3200 ? "lift"
                    : t < 5200 ? "sip" : t < 6300 ? "satisfied" : "lower";
            case READ -> t < 1000 ? "open_book" : t >= 17000 ? "bookmark"
                    : t >= 9000 && t < 11200 ? "ponder" : t % 6000 < 900 ? "page" : "read";
            case REST -> t < 1800 ? "stretch" : "rest";
            case SLEEP -> t < 3500 ? "doze" : t >= 33000 ? "wake" : "sleep";
            case WATCH -> resume == Action.READ && t < 800 ? "bookmark" : "watch";
            default -> "idle";
        };
    }

    String snapshot(long wall) {
        return wall + "," + action() + "," + elapsedInAction() + "," + last + "," + resume + "," + resumeElapsed
                + "," + Math.max(0, nextRoutine - now);
    }

    void restore(String saved, long wall, long time) {
        if (saved.isEmpty()) return;
        try {
            String[] parts = saved.split(",");
            long away = wall - Long.parseLong(parts[0]);
            if (away < 0) return;
            Action current = Action.valueOf(parts[1]);
            Action waiting = parts[4].equals("null") ? null : Action.valueOf(parts[4]);
            if (away > 3600000) {
                // After a long absence only a bookmark remains: the book reopens at the same page within 12 h.
                Action book = current == Action.READ ? Action.READ : waiting == Action.READ ? Action.READ : null;
                if (book != null && away <= 12 * 3600000L) {
                    resume = Action.READ;
                    resumeElapsed = current == Action.READ ? Long.parseLong(parts[2]) : Long.parseLong(parts[5]);
                    now = time;
                    nextRoutine = time + 12000;
                    reason = "しおりの位置から再開";
                }
                return;
            }
            long elapsed = Long.parseLong(parts[2]) + away;
            last = Action.valueOf(parts[3]);
            now = time;
            nextRoutine = time + Math.max(0, Long.parseLong(parts[6]) - away);
            if ((current == Action.IDLE || elapsed >= current.duration && current != Action.WATCH) && waiting == Action.READ) { resume = waiting; resumeElapsed = Long.parseLong(parts[5]); return; }
            if (current == Action.IDLE || (current != Action.WATCH && elapsed >= current.duration)) return;
            resume = waiting;
            resumeElapsed = Long.parseLong(parts[5]);
            // Tea left for half an hour has gone cold; it is not picked up again.
            if (resume == Action.TEA && away > 30 * 60000L) resume = null;
            machine.changeState(current);
            startedAt = time - elapsed;
        } catch (IllegalArgumentException | IndexOutOfBoundsException invalid) {
            resume = null;
        }
    }

    void wake(long time) {
        if (action() == Action.SLEEP || resume == Action.SLEEP) {
            resume = null;
            now = time;
            machine.changeState(Action.SLEEP);
            startedAt = time - 33000;
        }
    }

    private void advance(Action action) {
        boolean focused = "ゲーム".equals(context.activity()) || "動画".equals(context.activity());
        if (focused && action != Action.IDLE && action != Action.WATCH) {
            interrupt(now);
            return;
        }
        if (focused && action == Action.WATCH) return;
        if (resume != null && !allowed(resume)) resume = null;
        if (!allowed(action)) {
            machine.changeState(Action.IDLE);
            nextRoutine = now + 12000;
            return;
        }
        if (context.frequency() == 0 && action != Action.IDLE && action != Action.WATCH) {
            machine.changeState(Action.IDLE);
            return;
        }
        if (action != Action.IDLE) {
            if (now - startedAt < action.duration) return;
            if (resume != null && context.frequency() > 0) {
                if (action != Action.WATCH) last = action;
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
        if (resume != null && !focused) {
            // A bookmark from before a restart: continue the same book instead of choosing anew.
            machine.changeState(resume);
            startedAt = now - resumeElapsed;
            resume = null;
            reason = "しおりの位置から再開";
            return;
        }
        boolean night = context.hour() >= 23 || context.hour() < 6;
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

    private boolean allowed(Action value) {
        return switch (value) {
            case TEA -> context.tea();
            case READ -> context.reading();
            case SLEEP -> context.sleep();
            default -> true;
        };
    }

    private double score(Action action, double value) { return action == last ? value - .38 : value; }
    Action action() { return machine.getCurrentState(); }
    long elapsedInAction() { return Math.max(0, now - startedAt); }
    Phase phase() {
        long elapsed = elapsedInAction();
        if (elapsed < 900) return Phase.START;
        return action().duration - elapsed < 900 ? Phase.END : Phase.CONTINUE;
    }
    String summary() { return action().label + (action() == Action.IDLE ? "" : " / " + stage()) + " / " + reason; }
}
