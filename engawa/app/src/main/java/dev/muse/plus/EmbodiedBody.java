package dev.muse.plus;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Phase 12 adoption of research/embodied-intelligence-lab (fixed commit d186021) as a product-ready,
 * opt-in body expression engine.
 *
 * <p>Modes: {@link Mode#OFF} leaves the existing expression paths untouched; {@link Mode#B} is conflict
 * arbitration with common-event-ID deduplication; {@link Mode#HYBRID} combines B's immediate semantic/reflex
 * head with D's afterglow, compound sequences, attention/gaze channel, decay and activity-aware idle. All
 * outputs are existing shipped animation ids ({@link #CATALOG}, 53 ids from the research catalog which match
 * AutonomyPersona.ALL_ANIMATIONS and both manifests). No new art, no model calls, no memory writes.</p>
 *
 * <p>Safety properties: explicit win/loss events are never guessed from mood; same evidence IDs are never
 * presented twice within 30 s (attempted on arbitration, committed only after the renderer accepts, bounded
 * 64 entries); speech holds lip sync (no full-body clip starts or stays active while speaking/user-speaking;
 * attention and afterglow channels may stay active); stop/switch/resume/correction/clear drop active clips,
 * queues, cooldowns and evidence; unobserved/inferred proposals never trigger confirmed win/loss/reunion/etc;
 * the research RuntimeBudget remains the final cap (power save / thermal / severe pause).</p>
 */
final class EmbodiedBody {
    enum Mode { OFF, B, HYBRID }

    static final String PREF_LEGACY = "bodyLegacyExpression";
    static final String PREF_B = "bodyArbitration";
    static final String PREF_HYBRID = "bodyHybrid";

    static final long MIN_PROTECT_MS = 380L;
    static final int MAX_QUEUE = 4;
    private static final long MIN = Long.MIN_VALUE / 4;

    record Meta(int durationMs, boolean interruptible, int cooldownMs, String emotion) {}

    private static final Map<String, Meta> CATALOG;

    private static void put(Map<String, Meta> m, String id, int durationMs, boolean interruptible, int cooldownMs,
                            String emotion) {
        m.put(id, new Meta(durationMs, interruptible, cooldownMs, emotion));
    }

    static {
        Map<String, Meta> m = new LinkedHashMap<>();
        put(m, "pet", 2650, true, 4200, "affection");
        put(m, "win", 1960, true, 9000, "joy");
        put(m, "surprise", 2020, true, 4200, "surprise");
        put(m, "sad", 3700, true, 4200, "sadness");
        put(m, "interesting", 2850, true, 4200, "curiosity");
        put(m, "sleep", 3800, true, 4200, "calm");
        put(m, "tea", 3000, true, 4200, "calm");
        put(m, "read", 2600, true, 4200, "focus");
        put(m, "rest", 3200, true, 4200, "calm");
        put(m, "laugh", 640, true, 4200, "amusement");
        put(m, "music", 1140, true, 4200, "delight");
        put(m, "tense", 750, true, 4200, "tension");
        put(m, "lose", 2800, true, 4200, "disappointment");
        put(m, "walk", 420, true, 4200, "neutral");
        put(m, "stretch", 2400, true, 4200, "relaxed");
        put(m, "idle_alive", 3130, true, 4200, "neutral");
        put(m, "victory", 2020, true, 9000, "joy");
        put(m, "victory_comeback", 3580, false, 9000, "joy");
        put(m, "victory_double_jump", 2300, true, 9000, "joy");
        put(m, "laugh_shoulder", 2000, true, 4200, "joy");
        put(m, "laugh_hard", 2830, true, 9000, "joy");
        put(m, "angry", 2850, true, 4200, "anger");
        put(m, "angry_big", 3630, true, 9000, "anger");
        put(m, "frustrated", 2500, true, 4200, "anger");
        put(m, "head_shake", 1400, true, 4200, "anger");
        put(m, "cry", 4500, false, 9000, "sadness");
        put(m, "moved", 3300, true, 4200, "sadness");
        put(m, "emotional_silence", 3800, true, 4200, "sadness");
        put(m, "startled", 2490, false, 9000, "surprise");
        put(m, "scared_watch", 4000, true, 4200, "fear");
        put(m, "hide_peek", 3000, true, 4200, "fear");
        put(m, "trembling", 1000, true, 4200, "fear");
        put(m, "nervous", 1700, true, 4200, "fear");
        put(m, "curious_lean", 3050, true, 4200, "interest");
        put(m, "realization", 3100, true, 4200, "interest");
        put(m, "explain", 3100, true, 4200, "interest");
        put(m, "debate", 2900, true, 4200, "interest");
        put(m, "nod", 1100, true, 4200, "interest");
        put(m, "book_react", 3300, true, 4200, "interest");
        put(m, "book_sad", 3000, true, 4200, "sadness");
        put(m, "dance", 4800, true, 4200, "joy");
        put(m, "dance_excited", 4100, true, 9000, "joy");
        put(m, "music_end", 2500, true, 4200, "joy");
        put(m, "head_bob", 1000, true, 4200, "joy");
        put(m, "walk_left", 420, true, 4200, "life");
        put(m, "sit_down", 2500, true, 4200, "life");
        put(m, "stand_up", 1500, true, 4200, "life");
        put(m, "look_around", 2400, true, 4200, "life");
        put(m, "tea_hot", 2800, true, 4200, "surprise");
        put(m, "pet_shy", 2850, true, 4200, "joy");
        put(m, "ticklish", 2700, true, 4200, "joy");
        put(m, "lifted", 2500, false, 4200, "surprise");
        put(m, "clap", 1850, true, 4200, "joy");
        CATALOG = Collections.unmodifiableMap(m);
    }

    static Meta meta(String id) { return id == null ? null : CATALOG.get(id); }
    static boolean known(String id) { return id != null && CATALOG.containsKey(id); }
    static Map<String, Meta> catalog() { return CATALOG; }

    record Preference(boolean confirmed, double expressiveness, double intensity, double frequency) {
        static final Preference NORMAL = new Preference(true, 1.0, 1.0, 1.0);

        double safe(double x) {
            return !confirmed || !Double.isFinite(x) ? 1.0 : Math.max(0.0, Math.min(1.5, x));
        }
    }

    /**
     * Actual display acceptance callback (main/display thread). Return true only when the renderer accepted the
     * clip (for example WebpMascot/MascotTrack performed the shipped asset path). {@code interrupting} means the
     * engine preempted an active clip, so the presenter may clear the old clip before the new one starts.
     */
    interface Presenter {
        boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting);
        default void cancel() {}
    }

    /**
     * One input event. All times use one monotonic millisecond clock. {@code evidenceId} is opaque (never raw
     * screen or memory text); empty IDs are outside the deduplication gate. {@code observed=false} marks an
     * unconfirmed inference, which must never be treated as a confirmed win/loss/reunion/reveal/prediction result.
     */
    record Event(long atMs, String evidenceId, String kind, String activity, String semantic, String emotion,
                 int side, int vertical, int thermal, boolean userSpeaking, boolean speaking, boolean powerSave,
                 boolean observed) {
        Event {
            evidenceId = evidenceId == null ? "" : evidenceId;
            kind = kind == null ? "" : kind;
            activity = activity == null || activity.isBlank() ? "鑑賞" : activity;
            semantic = semantic == null ? "" : semantic;
            emotion = emotion == null ? "" : emotion;
        }

        Event(long atMs, String evidenceId, String kind, String activity, String semantic, String emotion,
              int side, int vertical) {
            this(atMs, evidenceId, kind, activity, semantic, emotion, side, vertical, 0, false, false, false, true);
        }
    }

    record Clip(String animation, String evidenceId, long start, long minMs, long maxMs, int priority,
                boolean interruptible, float strength, String emotion, String channel, long endMs) {}

    static final class Stats {
        int events, starts, accepted, displayRejected, duplicates, blocked, conflicts, earlyCuts, deferred,
                invalidId, lipProtected, idleStarts, attention, sequenceClips, maxQueue, maxGate, blockedInferred,
                attemptsAfterStop;
        double peakResidual;

        Stats copy() {
            Stats s = new Stats();
            s.events = events; s.starts = starts; s.accepted = accepted; s.displayRejected = displayRejected;
            s.duplicates = duplicates; s.blocked = blocked; s.conflicts = conflicts; s.earlyCuts = earlyCuts;
            s.deferred = deferred; s.invalidId = invalidId; s.lipProtected = lipProtected; s.idleStarts = idleStarts;
            s.attention = attention; s.sequenceClips = sequenceClips; s.maxQueue = maxQueue; s.maxGate = maxGate;
            s.blockedInferred = blockedInferred; s.attemptsAfterStop = attemptsAfterStop; s.peakResidual = peakResidual;
            return s;
        }
    }

    record Snapshot(long nowMs, Mode mode, boolean stopped, boolean paused, boolean hot, boolean speaking,
                    boolean userSpeaking, String activeId, long activeStartMs, long activeEndMs, int queueSize,
                    boolean lookActive, long lookUntilMs, long attentionUntilMs, double residual, String lastKind,
                    String reason, Stats stats) {
        /** Parallel non-conflicting channels active at this instant. */
        List<String> channels() {
            List<String> out = new ArrayList<>();
            if (activeId != null && !speaking) out.add("body");
            if (lookActive) out.add("gaze");
            if (residual > 0) out.add("residual");
            if (speaking) out.add("lip");
            return out;
        }
    }

    private final Mode mode;
    private Preference pref;
    private final Presenter presenter;
    private final BodyReflex reflex = new BodyReflex();
    private final BodyPresence presence = new BodyPresence();
    private final EmotionContinuity affect = new EmotionContinuity();
    private final RuntimeBudget budget = new RuntimeBudget();
    private final BodyEvidenceGate gate = new BodyEvidenceGate();
    private final ArrayDeque<Clip> queue = new ArrayDeque<>();
    private final HashMap<String, Long> last = new HashMap<>();
    private final ArrayDeque<String> history = new ArrayDeque<>();
    private final ArrayList<Clip> log = new ArrayList<>();
    private final Stats stats = new Stats();

    private long now = MIN;
    private Clip active;
    private long end = MIN;
    private long activeStart = MIN;
    private long lastStart = -1_000_000L;
    private String previous = "";
    private String lastKind = "";
    private String reason = "待機";
    private String activity = "鑑賞";
    private String stage = "";
    private boolean stopped, talk, user, hot, paused;
    private int thermal;
    private boolean powerSave;
    private int side, vertical;
    private long talkEnded = -2000, gazeUntil, lookUntil, attentionUntil, glowUntil;
    private long nextIdle = 8000, idleStep;
    private long lastBudgetAt = MIN;
    private boolean interruptNext;

    EmbodiedBody(Mode mode, Preference pref, Presenter presenter) {
        this.mode = mode == null ? Mode.OFF : mode;
        this.pref = pref == null ? Preference.NORMAL : pref;
        this.presenter = presenter;
    }

    Mode mode() { return mode; }
    Preference preference() { return pref; }
    void updatePreference(Preference p) { if (p != null) pref = p; }
    BodyEvidenceGate gate() { return gate; }
    List<Clip> clips() { return Collections.unmodifiableList(log); }
    Stats stats() { return stats.copy(); }
    long now() { return now; }
    String activeId() { return active == null ? null : active.animation(); }
    int queueSize() { return queue.size(); }
    long activeStartMs() { return active == null ? -1 : active.start(); }
    long activeEndMs() { return active == null ? -1 : end; }
    long activeMaxMs() { return active == null ? 0 : active.maxMs(); }
    boolean isStopped() { return stopped; }
    boolean isPaused() { return paused; }
    boolean isHot() { return hot; }
    boolean isSpeaking() { return talk; }
    boolean isUserSpeaking() { return user; }
    boolean isLookActive(long at) { return !stopped && !paused && at < lookUntil; }
    long lookUntilMs() { return lookUntil; }
    long attentionUntilMs() { return attentionUntil; }
    String lastKind() { return lastKind; }
    String reason() { return reason; }

    /** D afterglow / lingering emotion intensity in [0, .38], decaying from the sequence end. */
    double residual(long at) {
        if (mode != Mode.HYBRID || stopped || paused) return 0.0;
        return Math.min(0.38, Math.max(0.0, (glowUntil - at) / 10000.0));
    }

    static boolean requiresObserved(String kind) {
        return switch (kind == null ? "" : kind) {
            case "win", "loss", "correct", "reunion", "reveal", "right", "wrong", "checked", "sad", "urgent", "sound" -> true;
            default -> false;
        };
    }

    private static boolean isEmergency(String kind, boolean win, boolean loss) {
        return win || loss || "urgent".equals(kind) || "correct".equals(kind);
    }

    private static String stageOf(String activity) {
        return switch (activity == null ? "" : activity) {
            case "読書" -> "read";
            case "勉強" -> "ponder";
            case "休息" -> "rest";
            case "睡眠" -> "sleep";
            default -> "";
        };
    }

    private void applyBudget(long at, int th, boolean ps, boolean speakingNow, boolean force) {
        if (!force && lastBudgetAt != MIN && at - lastBudgetAt < 1000L && th == thermal && ps == powerSave
                && speakingNow == talk && at >= lastBudgetAt) {
            return;
        }
        thermal = th;
        powerSave = ps;
        lastBudgetAt = at;
        RuntimeBudget.Outputs out = budget.step(at, new RuntimeBudget.Inputs(th, ps, 80, true, speakingNow, false));
        int[] caps = RuntimeBudget.renderCaps(out);
        // caps are consumed by the renderer in production; keeping the call also validates the budget path.
        pauseFromBudget(out, caps);
    }

    private void pauseFromBudget(RuntimeBudget.Outputs out, int[] caps) {
        hot = out.conserveBattery() || out.tier().ordinal() >= RuntimeBudget.Tier.MODERATE.ordinal();
        paused = out.observationPaused();
    }

    private void updateEnvironment(long at, String act, boolean speakingNow, boolean userNow, int th, boolean ps) {
        String nextActivity = act == null || act.isBlank() ? "鑑賞" : act;
        if (!activity.equals(nextActivity)) {
            cancelInternal(false);
            nextIdle = at + 7000;
            activity = nextActivity;
            stage = stageOf(activity);
        }
        applyBudget(at, th, ps, speakingNow, false);
        if ((talk || user) && !speakingNow && !userNow) talkEnded = at;
        talk = speakingNow;
        user = userNow;
    }

    /** Submit one event. Out-of-order past events are adopted at the current monotonic clock (never replayed late). */
    void event(Event e) {
        if (e == null) return;
        long at = now == MIN ? e.atMs() : Math.max(now, e.atMs());
        now = at;
        String k = e.kind();
        stats.events++;
        if ("stop".equals(k)) {
            clearState();
            stopped = true;
            reason = "停止";
            return;
        }
        if (stopped && !"resume".equals(k)) {
            stats.blocked++;
            return;
        }
        if ("switch".equals(k) || "resume".equals(k)) {
            clearState();
            stopped = false;
            reason = "再開";
        }
        if (stopped) return;

        updateEnvironment(at, e.activity(), e.speaking(), e.userSpeaking(), e.thermal(), e.powerSave());
        stage = stageOf(activity);
        side = Integer.signum(e.side());
        vertical = Integer.signum(e.vertical());
        gazeUntil = at + 2600;

        if (paused || "sleep".equals(stage)) {
            cancelInternal(false);
            reason = "省電力・休眠";
            return;
        }
        if (mode != Mode.OFF && (talk || user || hot)) {
            if (active != null) stats.lipProtected++;
            cancelInternal(false);
        }
        if ("prepare".equals(k) && mode == Mode.HYBRID) {
            lookUntil = at + 650;
            attentionUntil = Math.max(attentionUntil, at + 650);
            reason = "発話準備";
            stats.attention++;
            return;
        }
        if ("prepare".equals(k) || "switch".equals(k) || "resume".equals(k) || "unknown".equals(k)
                || "budget".equals(k)) return;

        boolean win = "win".equals(k);
        boolean loss = "loss".equals(k) || "correct".equals(k);
        boolean flash = "flash".equals(k);
        boolean sound = "sound".equals(k) || "urgent".equals(k);
        boolean listening = "line".equals(k);

        if ("correct".equals(k)) {
            cancelInternal(false);
            affect.reset();
            glowUntil = 0;
            last.clear();
            gate.remove(e.evidenceId());
            reason = "訂正";
        }

        if (mode != Mode.OFF && (talk || user || hot)) {
            if ("urgent".equals(k)) {
                lookUntil = at + 500;
                attentionUntil = Math.max(attentionUntil, at + 500);
                reason = "発話を優先・注意のみ";
                stats.attention++;
            }
            return;
        }
        if (!e.observed() && requiresObserved(k)) {
            stats.blockedInferred++;
            return;
        }

        String ev = e.evidenceId();
        if (mode != Mode.OFF && !ev.isEmpty()) {
            if (gate.contains(at, ev)) {
                stats.duplicates++;
                return;
            }
            gate.markAttempt(at, ev);
            stats.maxGate = Math.max(stats.maxGate, gate.size());
        }

        BodyReflex.Reaction reaction = reflex.choose(at, new BodyReflex.Inputs(activity,
                win ? "win" : loss ? "loss" : "", sound ? "爆発音" : "", flash, false, listening, "", .8,
                listening, "tense".equals(k), hot, false));
        BodyPresence.Motion ambient = presence.tick(new BodyPresence.Inputs(at, activity, "", talk, false, hot,
                true, false, listening, "tense".equals(k), user, win || loss, sound, flash, listening, false),
                win ? BodyPresence.Result.WIN : loss ? BodyPresence.Result.LOSS : BodyPresence.Result.NONE);
        EmotionContinuity.Snapshot prior = affect.snapshot(at);
        boolean hard = win && prior.value(EmotionContinuity.TENSE) > .28;
        EmotionContinuity.Snapshot state = affect.observe(at, e.emotion(), .9);

        String id = !e.semantic().isEmpty() ? e.semantic()
                : reaction != null ? reaction.animation() : ambient != null ? ambient.animation() : "";
        if (id.isEmpty()) return;
        if (!known(id)) {
            stats.invalidId++;
            return;
        }

        int pri = loss || win ? 90 : sound ? 85 : listening ? 30 : 65;
        boolean alternative = false;
        Meta m = meta(id);
        if (at - last.getOrDefault(id, MIN) < m.cooldownMs() && !"correct".equals(k)) {
            if (mode != Mode.HYBRID || !(win || loss)) {
                stats.blocked++;
                return;
            }
            // Streak-safe alternative: victory first (research probe), then additional shipped win/sad ids so a
            // third win or repeated loss inside the cooldown still gets a visible, non-reversed reaction.
            String[] alts = win ? new String[]{"victory", "victory_double_jump", "clap", "nod"}
                    : new String[]{"sad", "emotional_silence", "head_shake"};
            String chosen = null;
            for (String cand : alts) {
                if (known(cand) && at - last.getOrDefault(cand, MIN) >= meta(cand).cooldownMs()) {
                    chosen = cand;
                    break;
                }
            }
            if (chosen == null) {
                stats.blocked++;
                return;
            }
            id = chosen;
            alternative = true;
        }

        double amp = Math.min(1.0, (.42 + .48 * state.intensity()) * pref.safe(pref.intensity())
                * pref.safe(pref.expressiveness()));
        if (amp <= 0) return;

        if (active != null && at < end) {
            boolean afterMin = at - activeStart >= active.minMs();
            boolean emergency = isEmergency(k, win, loss);
            boolean canPreempt;
            if (mode == Mode.HYBRID) {
                // Urgent/win/loss/correct may interrupt an ongoing sequence once the minimum dwell elapsed;
                // ordinary semantic events may only preempt lower-priority interruptible clips.
                canPreempt = afterMin && ((pri > active.priority() && active.interruptible())
                        || (emergency && pri >= active.priority()
                        && (active.interruptible() || "urgent".equals(k) || win || loss || "correct".equals(k))));
            } else {
                canPreempt = afterMin && pri >= active.priority() && active.interruptible();
            }
            if (!canPreempt) {
                if (mode == Mode.HYBRID && !alternative && (win || loss) && pri >= active.priority()
                        && end - at <= 3200) {
                    queue.clear();
                    Meta dm = meta(id);
                    int deferredMax = dm.durationMs();
                    int deferredPri = pri;
                    queue.add(new Clip(id, ev, end, Math.min(MIN_PROTECT_MS, deferredMax), deferredMax, deferredPri,
                            dm.interruptible(), (float) amp, dm.emotion(), "body:deferred", end + deferredMax));
                    stats.deferred++;
                    lastKind = k;
                    glowUntil = end + deferredMax + 2800;
                    reason = "結果を予約";
                    return;
                }
                stats.blocked++;
                return;
            }
            stats.conflicts++;
            cancelInternal(true);
        } else if (active != null) {
            active = null;
        }
        if (active == null) interruptNext = false;

        if ("読書".equals(activity) || "勉強".equals(activity)) amp *= .5;

        boolean hybrid = mode == Mode.HYBRID && !alternative;
        List<String> seq = new ArrayList<>();
        seq.add(id);
        if (hybrid) {
            List<String> tail = hybridTail(k, id, hard, win, loss, sound, listening);
            for (String t : tail) if (known(t) && !seq.contains(t)) seq.add(t);
        }
        if (seq.size() > MAX_QUEUE) seq = new ArrayList<>(seq.subList(0, MAX_QUEUE));

        long queueAt = now;
        for (int i = 0; i < seq.size(); i++) {
            String sid = seq.get(i);
            Meta sm = meta(sid);
            if (sm == null) continue;
            long duration = sm.durationMs();
            if (i == 0 && seq.size() > 1 && sm.interruptible() && "surprise".equals(sid)) duration = 620;
            if (i > 0 && now - last.getOrDefault(sid, MIN) < sm.cooldownMs()) continue;
            double level = Math.min(1.0, amp * (hard ? 1.32 : 1.0)
                    * (i == seq.size() - 1 && i > 0 ? .60 : 1.0));
            Clip c = new Clip(sid, ev, queueAt, Math.min(MIN_PROTECT_MS, duration), duration, i == 0 ? pri : 40,
                    sm.interruptible(), (float) level, sm.emotion(), i == 0 ? "body:primary" : "body:tail",
                    queueAt + duration);
            queue.add(c);
            if (i > 0) stats.sequenceClips++;
            queueAt += duration;
        }
        stats.maxQueue = Math.max(stats.maxQueue, queue.size());
        lastKind = k;
        nextIdle = queueAt + 6000;
        if (mode == Mode.HYBRID) {
            glowUntil = queueAt + (hard ? 9000 : "sad".equals(k) ? 11000 : 3000);
            if ("reveal".equals(k) || "right".equals(k)) {
                lookUntil = Math.max(lookUntil, queueAt + 1200);
                stats.attention++;
            }
            if ("tense".equals(k) || flash) {
                attentionUntil = Math.max(attentionUntil, now + 900);
                stats.attention++;
            }
        }
        advance();
    }

    /** Hybrid tail: the B semantic/reflex head already covers immediate meaning; D adds afterglow and compound beats. */
    private static List<String> hybridTail(String kind, String head, boolean hard, boolean win, boolean loss,
                                           boolean sound, boolean listening) {
        return switch (kind) {
            case "win" -> hard ? List.of("victory_comeback", "clap", "nod") : List.of("nod");
            case "reveal" -> List.of("nod");
            case "wrong" -> List.of("head_shake", "curious_lean");
            case "checked" -> List.of("nod");
            case "sad" -> List.of("emotional_silence");
            case "loss", "correct" -> List.of("emotional_silence");
            case "reunion" -> List.of("nod");
            case "right" -> List.of("clap");
            case "sound", "urgent" -> ("startled".equals(head) || "surprise".equals(head)) ? List.of("scared_watch") : List.of();
            default -> List.of();
        };
    }

    private void advance() {
        if (active != null && now >= end) {
            active = null;
            interruptNext = false;
        }
        while (active == null && !queue.isEmpty() && now >= queue.peek().start()) {
            Clip scheduled = queue.remove();
            String evidence = scheduled.evidenceId();
            boolean accepted = present(new Clip(scheduled.animation(), evidence, now, scheduled.minMs(),
                    scheduled.maxMs(), scheduled.priority(), scheduled.interruptible(), scheduled.strength(),
                    scheduled.emotion(), scheduled.channel(), now + scheduled.maxMs()), scheduled);
            if (accepted) {
                active = new Clip(scheduled.animation(), evidence, now, scheduled.minMs(), scheduled.maxMs(),
                        scheduled.priority(), scheduled.interruptible(), scheduled.strength(), scheduled.emotion(),
                        scheduled.channel(), now + scheduled.maxMs());
                activeStart = now;
                end = now + scheduled.maxMs();
                stats.starts++;
                if ("body:primary".equals(scheduled.channel())) {
                    stats.accepted++;
                    if (!evidence.isEmpty()) gate.commit(now, evidence);
                } else if ("idle".equals(scheduled.channel())) {
                    stats.idleStarts++;
                }
                last.put(scheduled.animation(), now);
                history.addLast(scheduled.animation());
                while (history.size() > 4) history.removeFirst();
                previous = scheduled.animation();
                lastStart = now;
                if (log.size() >= 4096) log.remove(0);
                log.add(active);
                reason = "body".equals(scheduled.channel().split(":")[0]) ? "表示受付" : scheduled.channel();
            } else {
                stats.displayRejected++;
                if ("body:primary".equals(scheduled.channel())) {
                    // Never play orphaned D tail beats when the head was not accepted by the renderer.
                    queue.removeIf(c -> evidence.equals(c.evidenceId()));
                    break;
                }
            }
        }
        double residual = residual(now);
        stats.peakResidual = Math.max(stats.peakResidual, residual);
    }

    private boolean present(Clip c, Clip scheduled) {
        if (stopped) {
            stats.attemptsAfterStop++;
            return false;
        }
        if (paused || hot || talk || user) {
            if (talk || user) stats.lipProtected++;
            return false;
        }
        boolean interrupting = interruptNext;
        interruptNext = false;
        boolean ok = presenter == null || presenter.present(c.animation(), c.evidenceId(), now, c.strength(), interrupting);
        if (!ok && interrupting) interruptNext = false;
        return ok;
    }

    private void cancelInternal(boolean preempting) {
        if (active != null) {
            if (now - activeStart < active.minMs() && now > activeStart) stats.earlyCuts++;
            if (preempting) interruptNext = true;
        }
        boolean hadVisible = active != null;
        if (hadVisible && presenter != null) presenter.cancel();
        active = null;
        end = now;
        queue.clear();
        if (!preempting) interruptNext = false;
        reason = preempting ? "優先反応で中断" : "取消";
    }

    /** Drops active clip, queued tails, cooldowns and evidence (stop/switch/resume/clear/consent/deletion). */
    private void clearState() {
        if (active != null && presenter != null) presenter.cancel();
        active = null;
        end = now;
        queue.clear();
        last.clear();
        history.clear();
        gate.reset();
        reflex.reset();
        presence.reset();
        affect.reset();
        nextIdle = now + 8000;
        lookUntil = 0;
        attentionUntil = 0;
        glowUntil = 0;
        lastKind = "";
        previous = "";
        interruptNext = false;
        reason = "待機";
    }

    /** Stop/switch/resume helper also clears queued and active display; used by stop events. */
    void clear() { clearState(); }

    /** Full reset for store clearAll / consent withdrawal / overlay stop: no queued or active output may fire. */
    void resetAll() {
        clearState();
        stopped = false;
        paused = false;
        hot = false;
        talk = false;
        user = false;
        thermal = 0;
        powerSave = false;
        lastBudgetAt = MIN;
        idleStep = 0;
        talkEnded = -2000;
        gazeUntil = 0;
        side = vertical = 0;
        activity = "鑑賞";
        stage = "";
        reason = "待機";
    }

    /** Memory deletion/privacy change: cancel active and pending clips without allowing them to fire later. */
    void clearPending() {
        clearState();
        last.clear();
        gate.reset();
    }

    /** Product tick: keeps the engine synchronized with real clock, speech/user state and RuntimeBudget. */
    void tick(long at, String activityNow, boolean speakingNow, boolean userSpeakingNow, int thermalNow, boolean powerSaveNow) {
        if (at < now) return;
        now = at;
        updateEnvironment(at, activityNow == null ? activity : activityNow, speakingNow, userSpeakingNow, thermalNow, powerSaveNow);
        frame(at);
    }

    /** Pure-clock frame (research scenario replay / tests; state comes from the last event). */
    void frame(long at) {
        if (at < now) return;
        now = at;
        if (stopped || paused || "sleep".equals(stage)) {
            if (active != null || !queue.isEmpty()) cancelInternal(false);
            return;
        }
        if (mode != Mode.OFF && (talk || user || hot)) {
            if (active != null) stats.lipProtected++;
            cancelInternal(false);
            return;
        }
        advance();
        idle();
        stats.peakResidual = Math.max(stats.peakResidual, residual(now));
    }

    private void idle() {
        if (now < nextIdle || talk || user || hot || active != null || !queue.isEmpty()) return;
        double rate = mode == Mode.HYBRID ? pref.safe(pref.frequency()) : 1.0;
        nextIdle = now + Math.round((7300 + (idleStep * 1949L % 5200)) / Math.max(.2, rate));
        idleStep++;
        if (rate == 0 || pref.safe(pref.expressiveness()) == 0 || pref.safe(pref.intensity()) == 0) return;
        BodyPresence.Motion motion = presence.tick(new BodyPresence.Inputs(now, activity, "", false, false, false,
                true, true, false, false, false, false, false, false, false, false));
        String id = motion == null ? "" : motion.animation();
        if (mode == Mode.HYBRID) {
            if ("読書".equals(activity) || "勉強".equals(activity)) id = idleStep % 2 == 0 ? "nod" : "book_react";
            else if ("音楽".equals(activity)) id = idleStep % 2 == 0 ? "nod" : "head_bob";
            else if (now < glowUntil && "sad".equals(lastKind)) return;
            else if (id.isEmpty()) id = idleStep % 2 == 0 ? "look_around" : "head_bob";
            if (history.contains(id) && history.size() < 4 && rate <= 1) return;
            if (id.equals(previous) || now - last.getOrDefault(id, MIN) < 6500) return;
        }
        if (id.isEmpty() || !known(id)) return;
        Meta m = meta(id);
        double level = .32 * pref.safe(pref.expressiveness());
        Clip c = new Clip(id, "idle-" + idleStep, now, Math.min(MIN_PROTECT_MS, m.durationMs()), m.durationMs(), 10,
                m.interruptible(), (float) level, m.emotion(), "idle", now + m.durationMs());
        if (present(c, c)) {
            active = c;
            activeStart = now;
            end = c.endMs();
            stats.starts++;
            stats.idleStarts++;
            last.put(id, now);
            history.addLast(id);
            while (history.size() > 4) history.removeFirst();
            previous = id;
            lastStart = now;
            if (log.size() >= 4096) log.remove(0);
            log.add(c);
            reason = "待機中の小さな動き";
        }
    }

    Snapshot snapshot(long at) {
        double res = residual(at);
        boolean look = !stopped && !paused && at < lookUntil;
        return new Snapshot(at, mode, stopped, paused, hot, talk, user, activeId(), active == null ? -1 : activeStart,
                active == null ? -1 : end, queue.size(), look, lookUntil, attentionUntil, res, lastKind, reason,
                stats.copy());
    }

    String summary() {
        return String.format(Locale.ROOT,
                "embodied mode=%s active=%s queue=%d starts=%d accepted=%d dup=%d blocked=%d conflicts=%d "
                        + "earlyCuts=%d deferred=%d invalid=%d lipProtected=%d idle=%d sequenceClips=%d "
                        + "attemptsAfterStop=%d maxQueue=%d maxGate=%d residual=%.3f stopped=%s hot=%s speaking=%s",
                mode, active == null ? "-" : active.animation(), queue.size(), stats.starts, stats.accepted,
                stats.duplicates, stats.blocked, stats.conflicts, stats.earlyCuts, stats.deferred, stats.invalidId,
                stats.lipProtected, stats.idleStarts, stats.sequenceClips, stats.attemptsAfterStop, stats.maxQueue,
                stats.maxGate, residual(now), stopped, hot, talk);
    }
}
