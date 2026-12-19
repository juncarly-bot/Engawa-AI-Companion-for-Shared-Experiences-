package dev.muse.plus;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.time.LocalTime;
import org.json.JSONObject;

public final class MuseOverlay extends Service {
    private static final String CHANNEL = "muse-active";
    @android.annotation.SuppressLint("StaticFieldLeak") // Cleared in onDestroy.
    static MuseOverlay active;
    private static boolean atVeranda;
    static void homeVisible(boolean value){
        atVeranda=value;
        if(active!=null && active.surface!=null && !active.expanded){
            if(value){active.closeEditor();active.cancelObservation();}
            active.surface.setVisibility(value?View.INVISIBLE:View.VISIBLE);
            if(!value && active.mascot!=null)active.mascot.invalidateSelf();
        }
    }
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable observe = this::observeScreen;
    private final Runnable dismissBubble = this::fadeBubble;
    private final BroadcastReceiver display = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent intent) {
            // PS-03/PS-07: a queued screen broadcast from the cleared generation must not write life, narrative,
            // timeline or wellbeing state back after delete-all.
            if (destroyed || wiped || store == null) return;
            if (store.clearEpoch() != openedEpoch) { discardStaleState(); return; }
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                PhoneTools.stop();
                closeEditor();
                if(quickChat!=null)quickChat.stop();
                answering=false;
                saveLife();
                saveNarrative.run();
                main.removeCallbacks(dailyTick);
                saveWellbeing();
                PlaybackService.kick();
                life.pause(SystemClock.elapsedRealtime());
                cancelObservation();
                resetScene();
                voice.stop();
                hideBubble();
                main.removeCallbacks(expressionUpdate);
                if (badge != null) badge.animate().cancel();
                if (restMove != null) restMove.cancel();
            } else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                armDailyTick(20000);
                PlaybackService.kick();
                if (RuntimeFlags.defaultOn(store, RuntimeFlags.SCREEN_ON_IMMEDIATE) && eligible()
                        && !main.hasCallbacks(observe) && ScreenAccess.active != null) {
                    String foreground = ScreenAccess.active.foregroundApp();
                    if (!foreground.isEmpty() && store.permitted(foreground)) schedule(foreground);
                }
                TextView character = badge;
                if (character != null && !expanded) {
                    main.removeCallbacks(expressionUpdate);
                    main.post(expressionUpdate);
                    breathe(character);
                }
            }
        }
    };
    private Store store;
    private Voice voice;
    private Mood mood;
    // Shared with the in-app 縁側 through LifeHost, so the routine, prop and mood continue across both.
    private LifeEngine life;
    private final ViewingPosture posture = LifeHost.posture();
    private String activityMode = "";
    private long activityAt;
    private LifeEngine.Action presentedAction;
    private AnimationSpec routineAnimation;
    private String statusMarker = "";
    private WindowManager wm;
    private LinearLayout surface;
    private WindowManager.LayoutParams params;
    private ChatPanel chat;
    private TextView badge;
    private boolean expanded;
    private String packageHint = "";
    private final java.util.ArrayDeque<String> recentSuggestions = new java.util.ArrayDeque<>();
    private String bubble = "";
    private TextView showingBubble;
    private String bubbleStyle="", bubbleStyleOverride="";
    private void presentBubble(TextView view){
        showingBubble=view;
        String line=bubble;
        view.setAlpha(0);
        view.setTranslationY(Ui.dp(this,5));
        view.animate().alpha(1).translationY(0).setDuration(180).start();
        view.setContentDescription(bubbleStyle+" "+line);
        view.setTextColor(store.flag("lightBubble") ? 0xff463458 : "思い出".equals(bubbleStyle) ? Ui.ACCENT : Ui.TEXT);
        if("驚き".equals(bubbleStyle))view.setTranslationY(Ui.dp(this,12));
        view.post(new Runnable(){
            int shown;
            @Override public void run(){
                if(showingBubble!=view || !view.isAttachedToWindow() || !line.equals(bubble)
                        || !getSystemService(PowerManager.class).isInteractive())return;
                int left=line.codePointCount(shown,line.length());
                shown=line.offsetByCodePoints(shown,Math.min(left,speaking?1:2));
                view.setText(line.substring(0,shown));
                if(shown<line.length())view.postDelayed(this,speaking?75:42);
            }
        });
    }
    private void fadeBubble(){
        TextView current=showingBubble;
        if(current==null){hideBubble();return;}
        current.animate().alpha(0).setDuration(160).withEndAction(()->{
            if(current==showingBubble)hideBubble();
        }).start();
    }
    private boolean bubbleSaved;
    private String feedbackKey = "";
    private String memoryCandidate = "";
    /** Title seen on screen, offered to the user as the work to remember (never applied silently). */
    private String pendingWork = "";
    private String candidateApp = "";
    private String candidateMode = "";
    private long candidateTime;
    private int candidateConfidence;
    private String candidateReaction = "";
    private long changeAt;
    private long firstChangeAt;
    private int windowRetries;
    private long observeDueAt;
    private long lastStateNotifyAt;
    private String lastNotifiedState = "";
    private long lastScreenSample;
    private long lastEvaluation;
    private String lastEvaluatedPackage="";
    private long lastContentDecision;
    private long lastVisualCapture;
    private long lastSpoken;
    private final RoundReaction rounds=new RoundReaction();
    private long lastSilentReaction;
    private String lastSilentEmotion = "";
    private String lastApp = "";
    private long lastHash;
    private int lastTextHash;
    private int generation;
    private Ai.Job observationJob;
    private String carriedDraft = "";
    private String voiceRequest;
    private int badgeOffset;
    private String shownExpression = "";
    private String shownFrame = "";
    private boolean speaking;
    private long nextBlink;
    private boolean doubleBlink;
    private long blinkUntil;
    private WebpMascot mascot;
    private boolean destroyed;
    private boolean nativePack(){return mascot!=null && (store.flag("useWebp") || store.text("characterPack","").isEmpty());}
    private AnimationSpec animation;
    private long animationStarted;
    private long lastCharacterTouch;
    private boolean characterTouched;
    private android.animation.ValueAnimator restMove;
    private final Runnable expressionUpdate = new Runnable() {
        private long powerCheck;
        private boolean saving;

        @Override public void run() {
            if (badge == null || expanded || !getSystemService(PowerManager.class).isInteractive()) return;
            String expression = mood.expression();
            long now = SystemClock.elapsedRealtime();
            String activity = viewingStatus();
            life.tick(now, LifeHost.context(store, mood, activity, LocalTime.now().getHour()));
            LifeHost.overlayTicked(now);
            syncEmbodied();
            applyPosture(now, activity);
            var routine = life.action();
            if (routine != presentedAction) {
                var previous = presentedAction;
                presentedAction = routine;
                saveLife();
                if (routine == LifeEngine.Action.IDLE && (previous == LifeEngine.Action.TEA || previous == LifeEngine.Action.REST))
                    mood.event(previous == LifeEngine.Action.TEA ? "tea" : "rest");
                routineAnimation = routine == LifeEngine.Action.IDLE || routine == LifeEngine.Action.WATCH
                        ? null : CharacterPack.animation(MuseOverlay.this, routine.name().toLowerCase(java.util.Locale.ROOT));
                if (routine == LifeEngine.Action.WATCH && restMove != null) restMove.cancel();
                if (routine == LifeEngine.Action.REST && previous == LifeEngine.Action.IDLE) {
                    adjustRestPosition(now);
                    gesture("sit_down",true,.8f);
                }
                if (previous == LifeEngine.Action.REST && routine == LifeEngine.Action.IDLE)
                    gesture("stand_up",true,.8f);
            }
            // Keep the shared clock moving, but only render the visible actor.
            if (atVeranda) {
                main.postDelayed(this, 400);
                return;
            }
            if (routine == LifeEngine.Action.SLEEP || ("idle".equals(expression) && routine != LifeEngine.Action.IDLE)) {
                expression = switch (life.stage()) {
                    case "satisfied", "wake" -> "happy";
                    case "doze" -> "sleepy";
                    case "ponder" -> "serious";
                    default -> routine.expression;
                };
            }
            if (!speaking && animation == null) {
                String frame = routineAnimation == null ? null : routineAnimation.frameAt(life.elapsedInAction());
                if (frame != null) expression = frame;
            }
            badge.setScaleY(nativePack() ? 1f : routineScale(routine, life.elapsedInAction()));
            if (nextBlink == 0) nextBlink = now + blinkInterval();
            boolean allowBlink = !store.flag("disableBlink") && !expression.equals("sleep");
            if (allowBlink && now >= nextBlink) {
                blinkUntil = now + (nativePack()?130:250);
                doubleBlink=nativePack() && !doubleBlink && Math.random()<.12;
                nextBlink = now + (doubleBlink?290:blinkInterval());
            }
            boolean blink = allowBlink && now < blinkUntil;
            String mouth = speaking && !store.flag("disableLipSync") && !expression.equals("sleep")
                    ? voice.mouth(now) : "";
            if (animation != null) {
                String frame = animation.frameAt(now - animationStarted);
                if (frame == null) animation = null;
                else if (!blink && mouth.isEmpty()) expression = frame;
            }
            String stage = life.stage();
            if(!stage.equals(lastStage)){
                lastStage=stage;
                if(!nativePack() && (stage.equals("ponder") || stage.equals("page")))gesture("nod",true,.6f);
                if(!nativePack() && (stage.equals("satisfied") || stage.equals("wake")))gesture("nod",true,.85f);
            }
            // While watching, the interrupted tea or book stays in hand (PNG packs with cup/book layers).
            if (stage.equals("watch") && !life.prop().isEmpty()) stage = "watch_" + life.prop();
            String frameKey = stage + "/" + expression + "/" + blink + "/" + mouth;
            if(nativePack()){
                if(badge.getBackground()!=mascot){badge.setBackground(mascot);badge.setText("");}
                mascot.setFacing(posture.facing().name().toLowerCase(java.util.Locale.ROOT), posture.angle());
                mascot.update(expression,stage,life.elapsedInAction(),restMove!=null&&restMove.isRunning(),
                        speaking,mouth,blink,!store.flag("disableBreathing"),saving,
                        store.number("gestureAmplitude",75)/75f);
                shownExpression=expression;
                shownFrame="";
            }else if (!frameKey.equals(shownFrame)) {
                var drawable = CharacterPack.frame(MuseOverlay.this, expression, blink, mouth, stage, life.elapsedInAction());
                shownExpression = blink ? "blink" : mouth.isEmpty() ? expression : mouth;
                if (drawable != null) {
                    badge.setBackground(drawable);
                    badge.setText(statusMarker);
                } else {
                    badge.setText(statusMarker.isEmpty() ? placeholder(shownExpression) : statusMarker);
                }
                shownFrame = frameKey;
            }
            if (badge.getBackground() instanceof android.graphics.drawable.LayerDrawable) badge.invalidate();
            if (now >= powerCheck) {
                saving = conserveObservationPower();
                powerCheck = now + 30000;
            }
            if (now >= budgetRenderAt) {
                applyRenderCaps();
                budgetRenderAt = now + 5000;
            }
            // Runtime optimization (flag): sleep until next blink/state change instead of fixed 160 ms tick.
            long tickDelay;
            if (!RuntimeFlags.defaultOn(store, RuntimeFlags.RENDER_CADENCE)) {
                tickDelay = speaking ? 120 : blink ? (nativePack() ? 130 : 250) : saving ? 400 : 160;
            } else if (blink) tickDelay = nativePack() ? 130 : 250;
            else if (speaking) tickDelay = 120;
            else if (animation != null || routineAnimation != null || (embodied != null && embodied.activeId() != null)) tickDelay = 160;
            else if (saving) tickDelay = 400;
            else {
                tickDelay = 300;
                if (allowBlink && nextBlink > now) tickDelay = Math.max(60, Math.min(tickDelay, nextBlink - now));
            }
            main.postDelayed(this, tickDelay);
        }
    };
    private long budgetRenderAt;
    private final ViewingSession session=new ViewingSession();
    private final MediaTimeline recentScenes = new MediaTimeline();
    private final MiruAttentionSignals attentionSignals = new MiruAttentionSignals();
    // Working memory, call budget and decision log of the event-driven observation pipeline.
    private final ContextEngine awareness = new ContextEngine();
    private final CallBudget callBudget = new CallBudget(40);
    private final DecisionTrace decisions = new DecisionTrace();
    // Phase 14: Stage 8 gate signal state + embodied reaction scheduler (sealed until validated).
    private final Stage8GateSignalState stage8GateSignals = new Stage8GateSignalState();
    private final EmbodiedReactionScheduler embodiedReactionScheduler = new EmbodiedReactionScheduler();
    private ShadowEvaluationLog shadowEvaluationLog;
    private long shadowEvaluationLogEpoch = -1L;
    // PS-03/RR-02: deletion generation captured when this overlay session opens. Every delayed/async writer
    // (30 s debounce, screen-off receiver, onDestroy, diary/AI callbacks) compares it before committing.
    private long openedEpoch = -1L;
    private volatile boolean wiped;
    private boolean displayRegistered;
    // Long-term story and relationship memory; null unless the user enabled it and named a work.
    private NarrativeMemory narrative;
    // Phase 11: Dynamic World Model session (beliefs, causality, foreshadowing, predictions, deliberation).
    private WorldModelSession worldModel;
    private long worldModelEpoch = -1L;
    private String worldCompanionSig = "";
    private final ReflectionTiming worldReflectionTiming = new ReflectionTiming();
    /** Phase 11 future personal-adaptation hook (neutral by default). */
    private PersonalAdaptationPort adaptation = PersonalAdaptationPort.NEUTRAL;
    private final Runnable saveNarrative = () -> {
        if (!canPersist()) return;
        try { if (narrative != null && narrative.dirty()) narrative.save(); } catch (RuntimeException ignored) {}
        try { if (store != null) EventTimeline.get(this).flush(); } catch (RuntimeException ignored) {}
        try { if (worldModel != null) worldModel.flush(); } catch (RuntimeException ignored) {}
    };

    /** True only while this overlay belongs to the current deletion generation and has not been wiped/destroyed. */
    private boolean canPersist() {
        if (destroyed || wiped || store == null) return false;
        if (store.clearEpoch() != openedEpoch) { discardStaleState(); return false; }
        return true;
    }

    /** Drops stale in-memory writers without touching storage (the wipe already removed the persisted rows). */
    private void discardStaleState() {
        wiped = true;
        main.removeCallbacks(saveNarrative);
        narrative = null;
        worldModel = null;
        worldModelEpoch = -1L;
        diary = null;
        shadowEvaluationLog = null;
        shadowEvaluationLogEpoch = -1L;
    }

    /**
     * PS-03/PS-04/PS-07: synchronously cancel overlay callbacks and register the wipe state BEFORE the Store
     * deletes anything. Does not write to preferences or narrative storage, so a failed wipe remains recoverable.
     */
    /** PS-02 consent withdrawal: drop in-memory narrative/relationship state without touching other sessions. */
    void clearNarrativeConsent() {
        main.removeCallbacks(saveNarrative);
        narrative = null;
        worldModel = null;
        worldModelEpoch = -1L;
    }

    void prepareForWipe() {
        wiped = true;
        main.removeCallbacksAndMessages(null);
        generation++;
        if (observationJob != null) { try { observationJob.cancel(); } catch (RuntimeException ignored) {} observationJob = null; }
        try { unregisterReceiver(display); } catch (RuntimeException ignored) {}
        displayRegistered = false;
        if (autonomy != null) { try { autonomy.discard(); } catch (RuntimeException ignored) {} }
        narrative = null;
        worldModel = null;
        worldModelEpoch = -1L;
        diary = null;
        shadowEvaluationLog = null;
        shadowEvaluationLogEpoch = -1L;
        wellbeing = null;
    }
    NarrativeMemory narrative() { return narrative; }

    /** Lazy world-model session; gated by the "worldModel" preference (default ON) and narrative-memory consent. */
    private WorldModelSession worldModel() {
        if (store == null || !store.prefs.getBoolean("worldModel", true)) return null;
        long epoch = store.clearEpoch();
        boolean cog = CognitiveCompanionFlags.enabled(store);
        boolean cogT = cog && CognitiveCompanionFlags.flag(store, CognitiveCompanionFlags.TRUTH);
        boolean cogN = cog && CognitiveCompanionFlags.flag(store, CognitiveCompanionFlags.NARRATIVE);
        boolean cogA = cog && CognitiveCompanionFlags.flag(store, CognitiveCompanionFlags.APPRAISAL);
        String sig = cog ? ("1:" + cogT + ":" + cogN + ":" + cogA) : "0";
        if (worldModel == null || worldModelEpoch != epoch || !sig.equals(worldCompanionSig)) {
            CognitiveCompanion companion = cog && (cogT || cogN || cogA) ? new CognitiveCompanion(cogT, cogN, cogA) : null;
            worldModel = new WorldModelSession(store.narrative(), store::clearEpoch, epoch, companion);
            worldModelEpoch = epoch;
            worldCompanionSig = sig;
            worldReflectionTiming.reset();
        }
        return worldModel;
    }

    /** Future personal-adaptation module hook; NEUTRAL keeps current timing and candidates unchanged. */
    void adaptation(PersonalAdaptationPort port) { adaptation = port == null ? PersonalAdaptationPort.NEUTRAL : port; }

    /** Opt-in adaptation from Store (neutral while disabled); explicit override wins when set. */
    private PersonalAdaptationPort adaptationPort() {
        if (adaptation != PersonalAdaptationPort.NEUTRAL) return adaptation;
        return store == null ? PersonalAdaptationPort.NEUTRAL : store.adaptation();
    }

    // Life support, diary and the persona's words for device-decided moments (no model call).
    private LifeSupport wellbeing;
    private UsageReader usage;
    private long usageReadUpTo;
    private Diary.Book diary;
    private int lineVariant;
    LifeSupport wellbeing() { return wellbeing; }
    Diary.Book diaryBook() { return diary; }

    // Autonomous persona engine v3 (Issue #5, 2026-12-16). Null only with the developer switch "legacyCompanion".
    private AutonomyHost autonomy;
    /** Story memory ↔ v3 engine (questions, evidence and answer checks); main thread. */
    private final NarrativeLink storyLink = new NarrativeLink();
    AutonomyHost autonomy() { return autonomy; }
    /** The mock mode keeps the 0.5 path and its canned replies for demonstrations and the device tests. */
    private boolean autonomous() { return autonomy != null && !"mock".equals(store.text("mode", Ai.DEFAULT_MODE)); }
    // Strong sound events heard since the last engine tick (categories only, no audio).
    private final java.util.List<AutonomyTypes.AudioEvent> heard = new java.util.ArrayList<>();
    private PersonaLines lines() { return new PersonaLines(CharacterProfile.configured(store)); }
    private LifeSupport.Settings supportSettings() {
        return new LifeSupport.Settings(store.number("lifeSupport", 0), store.number("bedHour", 24));
    }
    private void saveWellbeing() {
        if (!canPersist() || wellbeing == null) return;
        store.prefs.edit().putString("wellbeing", wellbeing.toJson()).apply();
    }
    private final Runnable dailyTick = new Runnable() {
        @Override public void run() {
            if (active != MuseOverlay.this || !canPersist() || !getSystemService(PowerManager.class).isInteractive()) return;
            try { lifeTick(); } catch (RuntimeException broken) { awareness.sensor("生活サポート", false, "集計失敗"); }
            long next = dailyInterval();
            if (next > 0) main.postDelayed(this, next);
        }
    };

    /**
     * Three minutes is enough for minute-level totals and keeps queryEvents negligible; the diary alone needs
     * a check every half hour; with both off nothing is scheduled (refreshSettings re-arms it).
     */
    private long dailyInterval() {
        if (store.number("lifeSupport", 0) > 0) return conserveObservationPower() ? 6 * 60000L : 3 * 60000L;
        return store.flag("diary") ? 30 * 60000L : 0;
    }
    private void armDailyTick(long delay) {
        main.removeCallbacks(dailyTick);
        if (dailyInterval() > 0) main.postDelayed(dailyTick, delay);
    }
    // Any screen (settings, Astra's UI) that turns life support or the diary on re-arms the tick.
    private final android.content.SharedPreferences.OnSharedPreferenceChangeListener dailySettings = (prefs, key) -> {
        if ("lifeSupport".equals(key) || "diary".equals(key)) main.post(() -> armDailyTick(5000));
    };

    /** Reads usage, asks LifeSupport for one nudge and writes yesterday's diary once. */
    private void lifeTick() {
        if (!canPersist()) return;
        long now = System.currentTimeMillis();
        LifeSupport.Settings settings = supportSettings();
        if (settings.level() > 0 && usage != null) {
            long from = usageReadUpTo == 0 ? now - 3 * 3600000L : usageReadUpTo;
            String observed = ScreenAccess.active == null ? "" : packageHint;
            usageReadUpTo = usage.read(from, now, wellbeing, observed, LifeSupport.fromActivity(viewingStatus()));
            boolean busy = expanded || speaking || PhoneTools.running() || awareness.userSpeaking(SystemClock.uptimeMillis())
                    || awareness.mediaDialogue(SystemClock.uptimeMillis()) || !bubble.isEmpty();
            var nudge = wellbeing.check(now, settings, busy);
            if (nudge != null) deliver(nudge);
            saveWellbeing();
        }
        writeDiaryIfDue(now);
    }

    private void deliver(LifeSupport.Nudge nudge) {
        var line = lines().nudge(nudge, lineVariant++);
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), "", "", wellbeing.summary(System.currentTimeMillis()), mood.label(),
                "生活サポート", nudge.kind() + " 段階" + nudge.severity() + " " + nudge.category().label + " " + nudge.minutes() + "分",
                "SPEAK（端末内の判断・AI を呼ばない）", "", 0, 0, "", 1));
        sayFromMemory(line.text(), "", nudge.praise() ? "感想" : "質問");
        mood.event(line.emotion());
        // Exasperation stays light: a small droop, not a scolding posture.
        gesture(line.emotion(), false, nudge.praise() ? .8f : "disappointed".equals(line.emotion()) ? .35f : .45f + .15f * nudge.severity());
        // Voice only for a firmer caution or praise, and never over a line of dialogue or the user.
        if (store.flag("speakProactive") && (nudge.severity() >= 2 || nudge.praise()) && voiceReady(SystemClock.elapsedRealtime())) {
            lastVoiced = SystemClock.elapsedRealtime();
            autoVoice = voice.speak(line.text(), store.localAudioOnly(), () -> autoVoice = false);
        }
    }

    /** A short note of the last diary for the next days' prompts. */
    private String diaryNote() {
        String note = diary.recall(wellbeing.day(System.currentTimeMillis()));
        return note.isEmpty() ? "" : " / " + note + "（Engawa 自身の記録。話題にしてもよいが内容を足さない）";
    }

    /** Writes the diary for the previous local day once, from records only. */
    private void writeDiaryIfDue(long now) {
        if (!canPersist() || diary == null || !store.flag("diary")) return;
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        String today = wellbeing.day(now);
        String yesterday = java.time.LocalDate.parse(today).minusDays(1).toString();
        if (store.text("diaryTried", "").equals(yesterday)) return;
        long from = java.time.LocalDate.parse(yesterday).atTime(4, 0).atZone(zone).toInstant().toEpochMilli();
        long to = java.time.LocalDate.parse(today).atTime(4, 0).atZone(zone).toInstant().toEpochMilli();
        // A diary written by hand during the day is completed at day end unless the user corrected it.
        Diary.Entry old = diary.get(yesterday);
        store.prefs.edit().putString("diaryTried", yesterday).apply();
        if (old != null && (old.edited() || old.written() >= to)) return;
        var entry = writeDiary(yesterday, from, to, now);
        if (entry != null && !entry.edited()) polishDiary(entry);
    }

    Diary.Entry writeDiary(String date, long from, long to, long now) {
        if (!canPersist() || diary == null) return null;
        return Diary.write(diary, store, narrative, wellbeing, date, from, to, now);
    }

    /** Today's diary so far, from records only (the "今日の日記を書く" button). */
    Diary.Entry writeTodayDiary() {
        if (!canPersist() || diary == null || wellbeing == null) return null;
        long now = System.currentTimeMillis();
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        String today = wellbeing.day(now);
        long from = java.time.LocalDate.parse(today).atTime(4, 0).atZone(zone).toInstant().toEpochMilli();
        return writeDiary(today, from, now + 1, now);
    }

    /** One optional model rewrite a day, only when memory may reach the model, and kept only if grounded. */
    private void polishDiary(Diary.Entry entry) {
        if (!canPersist() || entry == null) return;
        String mode = store.text("mode", Ai.DEFAULT_MODE);
        boolean allowed = "local".equals(mode)
                || ("cloud".equals(mode) || "auto".equals(mode)) && store.flag("shareContext") && !store.flag("offline");
        if (!allowed || observationJob != null || !callBudget.allow(SystemClock.uptimeMillis())) return;
        callBudget.started(SystemClock.uptimeMillis(), entry.body());
        Ai.run(store, new Ai.Request("chat", Diary.rewritePrompt(Rules.redact(entry.body())), "", "", "", ApiUsage.MEMORY), ignored -> {}, text -> {
            if (!canPersist() || diary == null) return;
            callBudget.finished(SystemClock.uptimeMillis(), text);
            String clean = Rules.visibleAnswer(text).strip();
            boolean kept = Diary.grounded(clean, entry.body());
            Diary.Entry now = diary.get(entry.date());
            if (kept && now != null && !now.edited()) diary.save(new Diary.Entry(entry.date(), clean, now.items(), false, now.written(), "model"));
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), "", "", "", mood.label(), "日記",
                    kept ? "書き直しを採用" : "記録に無い語があり書き直しを不採用", "日記 " + entry.date(), "", CallBudget.estimateTokens(entry.body() + text), 0, "", 1));
        }, error -> callBudget.failed(SystemClock.uptimeMillis(), error));
    }

    /** Text the user typed to the companion; only its effect on life support is kept. */
    private long openQuestionAt = -1;
    void userText(String message) {
        if (!canPersist()) return;
        openQuestionAt = -1;
        if (autonomous()) autonomy.userSaid(observation(packageHint, "", "", 0, message, workRef()));
        if (wellbeing != null) { wellbeing.userSaid(message, System.currentTimeMillis()); saveWellbeing(); }
    }

    /** Feelings and remarks for settled predictions; spoken from memory only when no remark is showing. */
    private void reactToPredictions(String app, boolean allowLine) {
        if (narrative == null) return;
        reactToPredictions(app, allowLine, narrative.takeSettled());
    }

    private void reactToPredictions(String app, boolean allowLine, java.util.List<Predictions.Result> results) {
        if (narrative == null) return;
        for (var r : results) {
            // For checking answer checks on a device: the rule and the deciding sentence (no raw screen beyond it).
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), app, "", "", mood.label(), "答え合わせ",
                    r.prediction().describe(), r.prediction().rule.isEmpty() ? "端末の規則" : r.prediction().rule, "", 0, 0, "", 1));
            if (embodiedEnabled() && r.prediction() != null) {
                var p = r.prediction();
                if (p.status == Predictions.Status.HIT || p.status == Predictions.Status.MISS) {
                    boolean hit = p.status == Predictions.Status.HIT;
                    embodiedEvent(hit ? "right" : "wrong", hit ? "nod" : "surprise",
                            "prediction:" + p.id + ":" + p.status.name(), hit ? "win" : "surprise", true);
                }
            }
            if (!r.feeling().present()) continue;
            feel(r.feeling(), app, "予想の答え合わせ");
            if (allowLine && bubble.isEmpty()) {
                var line = lines().prediction(r, lineVariant++);
                sayFromMemory(line.text(), app, "思い出");
                mood.event(r.feeling().event(), r.feeling().valence(), r.feeling().arousal());
            }
        }
    }

    private void openNarrative() {
        if (!canPersist()) { narrative = null; return; }
        if (!store.flag("narrativeMemory")) { if (narrative != null && narrative.dirty()) narrative.save(); narrative = null; return; }
        if (narrative == null) {
            try {
                narrative = new NarrativeMemory(store.narrative());
                narrative.longTail = query -> store.like(query, 200);
                narrative.indexEntries(store.rows("memory", 2000));
            } catch (RuntimeException broken) { narrative = null; awareness.sensor("物語記憶", false, "読み込み失敗"); }
        }
    }
    private NarrativeMemory.WorkRef workRef() {
        return narrative == null ? null : NarrativeMemory.ref(store.text("workTitle", ""));
    }
    private long lastFocusAt;

    private long blinkInterval(){
        long delay=nativePack()?2600+(long)(Math.random()*2600):3000+(long)(Math.random()*4000);
        return delay*100/Math.max(50,store.number("motionTempo",100));
    }

    private void playAnimation(String event) {
        if (embodiedEnabled()) { embodiedSemantic(event, .65f); return; }
        if (!legacyExpressionEnabled()) return;
        playAnimationDirect(event);
    }
    private void playAnimationDirect(String event) {
        animation = CharacterPack.animation(this, event);
        animationStarted = SystemClock.elapsedRealtime();
    }

    /** Small device-side movements keep incomplete packs usable and preserve the bottom anchor. */
    private static float routineScale(LifeEngine.Action routine, long elapsed) {
        return switch (routine) {
            case TEA -> 1f + .04f * (float) Math.sin(Math.PI * Math.min(elapsed, 3600) / 3600);
            case READ -> 1f - .025f * (float) Math.sin(Math.PI * Math.min(elapsed, 18000) / 18000);
            case SLEEP -> 1f - .03f * (float) Math.sin(Math.PI * (elapsed % 5000) / 5000);
            default -> 1f;
        };
    }

    static void screenChanged(String pkg) { if (active != null) active.schedule(pkg); }
    static void screenInterrupted() {
        if (active == null) return;
        active.cancelObservation();
        active.resetScene();
    }
    LifeEngine routine(){return life;}
    Mood moodState() { return mood; }
    String lifeStatus() { return life.summary(); }
    String viewingStatus() {
        return SystemClock.elapsedRealtime() - activityAt < 90000 && !activityMode.isBlank()
                ? activityMode : store.text("sharedMode", "自動");
    }
    boolean previewClip(String name){
        if(!nativePack() || badge==null || expanded || speaking)return false;
        boolean found=mascot.track.preview(name,SystemClock.elapsedRealtime());
        mascot.invalidateSelf();
        return found;
    }
    void previewExpression(String event) {
        if(!java.util.Set.of("glance","nod","music").contains(event))mood.event(event);
        if(embodiedEnabled()){embodiedSemantic(event,.85f);return;}
        if(!legacyExpressionEnabled())return;
        playAnimationDirect(event);
        gestureDirect(event,false,1f,false);
    }
    void refreshCharacterSize() { if (!expanded && surface != null) render(false); }
    void refreshBreathing() {
        if (badge == null || expanded) return;
        badge.animate().cancel();
        badge.setRotation(0);
        breathe(badge);
    }
    @Override public void onConfigurationChanged(android.content.res.Configuration config) {
        super.onConfigurationChanged(config);
        if(editor!=null){var bar=editor;bar.post(()->liftActor(bar));return;}
        refreshCharacterSize();
    }

    private static String placeholder(String expression) {
        return switch (expression) {
            case "sleep", "sleepy", "blink" -> "− · −";
            case "happy", "laugh" -> "⌒ ▿ ⌒";
            case "surprise", "talk_large" -> "• ○ •";
            case "talk_small" -> "• ᵒ •";
            case "think", "serious" -> "• · ◦";
            case "sad", "worry" -> "• ﹏ •";
            default -> "• ᴗ •";
        };
    }

    @Override public void onCreate() {
        super.onCreate();
        store = Store.get(this);
        openedEpoch = store.clearEpoch();
        wiped = false;
        SpontaneousSpeechIntegration.resetSession();
        CompanionMemory.get(this);
        var power=getSystemService(PowerManager.class);
        new Thread(()->{
            try{
                var art=new WebpMascot(getAssets(),power::isInteractive,512);
                main.post(()->{
                    if(destroyed)return;
                    mascot=art;
                    applyRenderCaps();
                    if(nativePack() && badge!=null && !expanded){
                        badge.animate().cancel();
                        badge.setTranslationY(0);
                        badge.setBackground(art);
                        badge.setText("");
                        shownFrame="";
                    }
                });
            }catch(java.io.FileNotFoundException absent){
                // Public builds use imported character packs or the fallback.
            }catch(Exception|OutOfMemoryError failure){
                android.util.Log.w("Engawa","Character assets unavailable",failure);
            }
        },"EngawaArtwork").start();
        voice = new Voice(this);
        voice.onSpeaking(value -> {
            speaking = value;
            if(!value)autoVoice=false;
            if (value && embodiedEnabled()) syncEmbodied();
            if (value && showingBubble!=null) showingBubble.animate().alpha(1).translationY(0).setDuration(80).start();
            if (badge != null && !expanded) {
                main.removeCallbacks(expressionUpdate);
                main.post(expressionUpdate);
            }
        });
        mood = LifeHost.mood(this);
        life = LifeHost.life(this);
        life.profile(CharacterProfile.configured(store));
        openNarrative();
        wellbeing = LifeSupport.fromJson(store.text("wellbeing", ""), java.time.ZoneId.systemDefault());
        usage = new UsageReader(this);
        diary = new Diary.Book(store.narrative());
        if (AutonomyHost.enabled(store)) {
            try { autonomy = new AutonomyHost(this, store, autonomyStage); }
            catch (IllegalStateException missing) { autonomy = null; android.util.Log.w("Engawa", "v3 engine unavailable", missing); }
        }
        armDailyTick(20000);
        store.prefs.registerOnSharedPreferenceChangeListener(dailySettings);
        wm = getSystemService(WindowManager.class);
        getSystemService(NotificationManager.class).createNotificationChannel(new NotificationChannel(
                CHANNEL, "Engawa 常駐ステータス", NotificationManager.IMPORTANCE_LOW));
        IntentFilter displayEvents = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        displayEvents.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(display, displayEvents, Context.RECEIVER_NOT_EXPORTED);
        displayRegistered = true;
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent != null && "stop".equals(intent.getAction()) || !Settings.canDrawOverlays(this)) {
            stopSelf();
            return START_NOT_STICKY;
        }
        active = this;
        startForeground(301, notification("待機中"));
        if (surface == null) render(false);
        if(!main.hasCallbacks(recover)) main.postDelayed(recover,1500);
        if (intent != null && intent.hasExtra("voiceText")) {
            render(true);
            if (chat != null) chat.setInput(intent.getStringExtra("voiceText"));
        }
        return START_NOT_STICKY;
    }

    private Notification notification(String state) {
        PendingIntent configure = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class),
                PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, MuseOverlay.class).setAction("stop"),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL).setContentTitle("Engawa")
                .setContentText(state).setSmallIcon(android.R.drawable.ic_dialog_info).setContentIntent(configure)
                .setOngoing(true).addAction(new Notification.Action.Builder(null, "常駐を停止", stop).build()).build();
    }

    void operationState(boolean running) {
        if (running) cancelObservation();
        state(running ? "操作中 · ボタンで中断" : "待機中");
    }

    private void state(String value) {
        long notifyNow = SystemClock.uptimeMillis();
        if (badge != null) {
            String marker = switch (value) {
                case "画面を観察中" -> "観察";
                case "発言を検討中" -> "思考";
                case "発言中" -> "発言";
                case "操作中 · ボタンで中断" -> "停止";
                default -> "";
            };
            statusMarker = marker;
            if(nativePack()) badge.setText(PhoneTools.running()?"停止":"");
            else if (!marker.isEmpty() || !(badge.getBackground() instanceof android.graphics.drawable.BitmapDrawable
                    || badge.getBackground() instanceof android.graphics.drawable.LayerDrawable)) {
                badge.setText(marker.isEmpty() ? placeholder(shownExpression) : marker);
            } else {
                badge.setText("");
            }
            badge.setContentDescription("Engawa " + value + (PhoneTools.running() ? "、中断" : "、会話を開く"));
        }
        if (!RuntimeFlags.defaultOn(store, RuntimeFlags.NOTIFY_DEDUPE)) {
            getSystemService(NotificationManager.class).notify(301, notification(value));
            return;
        }
        // Transient states are at most one notification update per second; idle/speaking transitions are immediate.
        boolean urgent = "待機中".equals(value) || "発言中".equals(value);
        if (!value.equals(lastNotifiedState) && (urgent || notifyNow - lastStateNotifyAt >= 1000)) {
            getSystemService(NotificationManager.class).notify(301, notification(value));
            lastNotifiedState = value;
            lastStateNotifyAt = notifyNow;
        }
    }

    private void breathe(TextView character) {
        if (nativePack() || character == null || badge != character || expanded
                || !getSystemService(PowerManager.class).isInteractive()) return;
        if (store.flag("disableBreathing")) {
            character.setTranslationY(0);
            return;
        }
        character.animate().translationY(character.getTranslationY() < 0 ? 0 : -Ui.dp(this, 3))
                .setDuration(life.action() == LifeEngine.Action.SLEEP ? 2600 : 2100 - (long) (600 * mood.energy())).withEndAction(() -> breathe(character)).start();
    }

    private String lastStage="";
    private final BodyMotion gestures=new BodyMotion();
    /** Phase 8 item 3: fast pre-semantic reflex layer, separate from the engine's meaning-understood animation. */
    private final BodyReflex reflex=new BodyReflex();
    /** Phase 9: continuous common-event bus, dynamic screen change and three-tier nonverbal presence. */
    private final CognitionEventBus cognitionEvents=new CognitionEventBus();
    private final BodyPresence presence=new BodyPresence();
    // Phase 12 embodied-intelligence adoption (research/embodied-intelligence-lab d186021): opt-in flags, B arbitration,
    // hybrid B+D sequences/afterglow; both off leaves the existing expression paths unchanged.
    private EmbodiedBody embodied;
    private long embodiedEpoch=-1L;
    private String embodiedLastOutcome="";
    private long embodiedLastPeekUntil=-1L;
    private long embodiedSpeakSeq;
    private EmbodiedBody.Mode embodiedMode() {
        if (store == null) return EmbodiedBody.Mode.OFF;
        if (store.prefs.getBoolean(EmbodiedBody.PREF_HYBRID, false)) return EmbodiedBody.Mode.HYBRID;
        if (store.prefs.getBoolean(EmbodiedBody.PREF_B, false)) return EmbodiedBody.Mode.B;
        return EmbodiedBody.Mode.OFF;
    }
    private boolean embodiedEnabled() { return embodiedMode() != EmbodiedBody.Mode.OFF; }
    private boolean legacyExpressionEnabled() { return store == null || store.prefs.getBoolean(EmbodiedBody.PREF_LEGACY, true); }
    private EmbodiedBody.Preference embodiedPreference() {
        if (store == null) return EmbodiedBody.Preference.NORMAL;
        double amplitude = store.number("gestureAmplitude", 75) / 75.0;
        double expression = store.number("expressionStrength", 60) / 60.0;
        double frequency = store.number("gestureRate", 75) / 75.0;
        // Personal adaptation: an explicit low-frequency preference only reduces spontaneous idle; event reactions
        // (win/loss/reunion/prediction/afterglow) keep their full richness.
        try { if (!adaptationPort().allowSpontaneous("body", .6)) frequency *= .35; } catch (RuntimeException ignored) {}
        return new EmbodiedBody.Preference(true, expression, amplitude, frequency);
    }
    private EmbodiedBody embodied() {
        if (store == null) return null;
        EmbodiedBody.Mode mode=embodiedMode();
        if (mode == EmbodiedBody.Mode.OFF) {
            if (embodied != null) { try { embodied.resetAll(); } catch (RuntimeException ignored) {} embodied=null; }
            embodiedEpoch=-1L; embodiedLastPeekUntil=-1L;
            if (mascot != null) try { mascot.setAfterglow(0f); } catch (RuntimeException ignored) {}
            return null;
        }
        long epoch=store.clearEpoch();
        if (embodied == null || embodied.mode()!=mode || embodiedEpoch!=epoch) {
            if (embodied != null) { try { embodied.resetAll(); } catch (RuntimeException ignored) {} }
            embodied=new EmbodiedBody(mode, embodiedPreference(), new EmbodiedBody.Presenter() {
                @Override public boolean present(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
                    return presentEmbodied(animation, evidenceId, atMs, strength, interrupting);
                }
                @Override public void cancel() { cancelEmbodiedDisplay(); }
            });
            embodiedEpoch=epoch; embodiedLastPeekUntil=-1L; embodiedLastOutcome="";
        } else embodied.updatePreference(embodiedPreference());
        return embodied;
    }
    private void embodiedReset() {
        if (embodied != null) { try { embodied.resetAll(); } catch (RuntimeException ignored) {} }
        embodied=null; embodiedEpoch=-1L; embodiedLastPeekUntil=-1L; embodiedLastOutcome="";
        if (mascot != null) try { mascot.setAfterglow(0f); } catch (RuntimeException ignored) {}
    }
    private void embodiedStop() {
        if (embodied != null) { try { embodied.resetAll(); } catch (RuntimeException ignored) {} }
        embodied=null; embodiedEpoch=-1L; embodiedLastPeekUntil=-1L; embodiedLastOutcome="";
        if (mascot != null) try { mascot.setAfterglow(0f); } catch (RuntimeException ignored) {}
    }
    private void embodiedClearPending() {
        if (embodied != null) try { embodied.clearPending(); } catch (RuntimeException ignored) {}
        embodiedLastOutcome=""; embodiedLastPeekUntil=-1L;
        if (mascot != null) try { mascot.setAfterglow(0f); } catch (RuntimeException ignored) {}
    }
    private boolean presentEmbodied(String animation, String evidenceId, long atMs, float strength, boolean interrupting) {
        if (store == null || badge == null || expanded || destroyed || characterTouched) return false;
        PowerManager power=getSystemService(PowerManager.class);
        if (power == null || !power.isInteractive()) return false;
        // Lip-sync supremacy: a full-body clip never replaces a speaking mouth. The engine already denies clips while
        // speaking/user-speaking and offers attention/afterglow channels only; this is the final fail-closed check.
        if (speaking || autoVoice) return false;
        if (!EmbodiedBody.known(animation)) return false;
        lastBodyRequest=animation;
        if (nativePack() && mascot != null) {
            if (interrupting) mascot.track.clear();
            long nowElapsed=SystemClock.elapsedRealtime();
            if (mascot.track.perform(animation, nowElapsed, strength)) { mascot.invalidateSelf(); return true; }
            return false;
        }
        // Imported PNG packs keep using the existing CharacterPack animation and GestureAnimation path.
        AnimationSpec spec=CharacterPack.animation(this, animation);
        if (spec != null) { this.animation=spec; animationStarted=SystemClock.elapsedRealtime(); }
        String cue=AutonomyBridge.gestureCue(animation);
        boolean gestured=!cue.isEmpty() && gestureDirect(cue, false, strength, false);
        return spec != null || gestured;
    }
    private void cancelEmbodiedDisplay() {
        if (nativePack() && mascot != null) { mascot.track.clear(); mascot.invalidateSelf(); }
        else if (animation != null) animation=null;
        if (mascot != null) try { mascot.setAfterglow(0f); } catch (RuntimeException ignored) {}
    }
    private void syncEmbodied() {
        if (store == null) return;
        EmbodiedBody engine=embodied();
        if (engine == null) return;
        PowerManager power=getSystemService(PowerManager.class);
        long nowElapsed=SystemClock.uptimeMillis();
        // Observation consent off or the overlay not visible/expanded/touched: drop all pending clips so nothing
        // fires late after stop, expansion, privacy revocation or deletion. ScreenAccess need not be connected for
        // local chat/touch expression while the companion overlay is visible and observation consent remains on.
        boolean visible=badge != null && surface != null && !expanded && !destroyed && store.flag("observe")
                && power != null && power.isInteractive() && !characterTouched;
        if (!visible) {
            engine.clearPending(); embodiedLastPeekUntil=-1L;
            if (mascot != null) mascot.setAfterglow(0f);
            return;
        }
        engine.tick(nowElapsed, viewingStatus(), speaking || autoVoice, awareness.userSpeaking(nowElapsed),
                power.getCurrentThermalStatus(), conserveObservationPower());
        if (engine.isLookActive(nowElapsed) && engine.lookUntilMs()!=embodiedLastPeekUntil) {
            embodiedLastPeekUntil=engine.lookUntilMs();
            posture.peek(nowElapsed);
        }
        if (mascot != null) mascot.setAfterglow((float)engine.residual(nowElapsed));
    }
    private void embodiedEvent(String kind, String semantic, String evidence, String emotion, boolean observed) {
        if (store == null || !embodiedEnabled() || !store.flag("observe") || badge == null || surface == null
                || expanded || destroyed || characterTouched) return;
        PowerManager power=getSystemService(PowerManager.class);
        if (power == null || !power.isInteractive()) return;
        EmbodiedBody engine=embodied();
        if (engine == null) return;
        long now=SystemClock.uptimeMillis();
        int side=params==null?0:(params.x+badgeSize()/2>maxOffset(true)/2?-1:1);
        engine.event(new EmbodiedBody.Event(now, evidence, kind, viewingStatus(), semantic, emotion, side, 0,
                power.getCurrentThermalStatus(), awareness.userSpeaking(now), speaking || autoVoice,
                conserveObservationPower(), observed));
        if (mascot != null) mascot.setAfterglow((float)engine.residual(now));
    }
    private static String embodiedSemanticFor(String event) {
        if (event == null || event.isBlank()) return "";
        String e=event.strip();
        if (EmbodiedBody.known(e)) return e;
        return switch (e) {
            case "glance" -> "curious_lean";
            case "win", "victory" -> "win";
            case "loss", "lose", "defeat" -> "lose";
            case "sad", "sorrow" -> "sad";
            case "moved", "reunion" -> "moved";
            case "happy", "joy", "funny", "laugh", "amusement" -> "laugh_shoulder";
            case "surprise", "startled" -> "surprise";
            case "tense", "worry", "nervous", "anxious" -> "nervous";
            case "angry", "anger" -> "angry";
            case "scared", "fear" -> "scared_watch";
            case "frustrated", "disappointed", "pout" -> "frustrated";
            case "relief", "relieved" -> "realization";
            case "curious", "interesting", "think", "interest" -> "curious_lean";
            case "explain", "debate", "realization", "book_react", "book_sad" -> e;
            case "music", "delight" -> "music";
            case "pet" -> "pet";
            case "night", "sleep", "sleepy" -> "sleep";
            case "tea" -> "tea";
            case "rest" -> "rest";
            case "read" -> "read";
            case "nod" -> "nod";
            case "stretch" -> "stretch";
            case "walk_left" -> "walk_left";
            case "sit_down" -> "sit_down";
            case "stand_up" -> "stand_up";
            case "lifted" -> "lifted";
            default -> "";
        };
    }
    private static String embodiedKindForAnimation(String animation) {
        if (animation == null) return "flash";
        if (animation.equals("win") || animation.startsWith("victory")) return "win";
        if (animation.equals("lose")) return "loss";
        if (animation.equals("sad") || animation.equals("cry") || animation.equals("book_sad")) return "sad";
        if (animation.equals("moved")) return "reunion";
        if (animation.startsWith("laugh")) return "funny";
        if (animation.equals("music") || animation.equals("head_bob") || animation.equals("dance") || animation.equals("dance_excited") || animation.equals("music_end")) return "music";
        if (animation.equals("book_react") || animation.equals("realization")) return "checked";
        return "flash";
    }
    private static String embodiedEmotionFor(String kind, String semantic) {
        return switch (kind) {
            case "win", "right" -> "win";
            case "loss", "correct" -> "loss";
            case "sad" -> "sad";
            case "reunion" -> "moved";
            case "funny" -> "funny";
            case "music" -> "music";
            case "reveal", "checked" -> "interesting";
            case "sound", "urgent", "wrong" -> "surprise";
            default -> semantic == null ? "" : semantic;
        };
    }
    private void embodiedSemantic(String rawEvent, float weight) {
        if (!embodiedEnabled()) return;
        String semantic=embodiedSemanticFor(rawEvent);
        if (semantic.isEmpty()) return;
        String kind=embodiedKindForAnimation(semantic);
        String emotion=embodiedEmotionFor(kind, semantic);
        long bucket=SystemClock.uptimeMillis()/400L;
        embodiedEvent(kind, semantic, "gesture:"+semantic+":"+bucket, emotion, true);
    }
    private void embodiedInferredSemantic(String rawEvent, String evidence) {
        if (!embodiedEnabled()) return;
        String semantic=embodiedSemanticFor(rawEvent);
        if (semantic.isEmpty()) return;
        // Inferred world-model deliberation is not a confirmed fact: emit only a non-confirming gesture id, observed=false.
        String kind=embodiedKindForAnimation(semantic);
        if (kind.equals("win") || kind.equals("loss") || kind.equals("sad") || kind.equals("reunion") || kind.equals("checked"))
            kind="flash";
        embodiedEvent(kind, semantic, evidence, "", false);
    }
    private void embodiedExpressEvent(String animation, float strength) {
        String semantic=EmbodiedBody.known(animation)?animation:embodiedSemanticFor(animation);
        if (semantic.isEmpty()) return;
        String kind=embodiedKindForAnimation(semantic);
        embodiedEvent(kind, semantic, "express:"+semantic+":"+(SystemClock.uptimeMillis()/400L),
                embodiedEmotionFor(kind, semantic), true);
    }
    private void embodiedFromReflexInputs(BodyReflex.Inputs in, String evidence) {
        if (in == null || !embodiedEnabled()) return;
        String activity=in.activity()==null?"":in.activity();
        boolean read="読書".equals(activity)||"勉強".equals(activity);
        String cue=in.cue()==null?"":in.cue();
        String kind="", semantic="", emotion=in.emotion()==null?"":in.emotion();
        if ("win".equals(cue) || "victory".equals(cue)) { kind="win"; semantic="win"; emotion="win"; }
        else if ("loss".equals(cue) || "defeat".equals(cue)) { kind="loss"; semantic="lose"; emotion="loss"; }
        else if (in.acousticCategory()!=null && !in.acousticCategory().isEmpty()) {
            switch (in.acousticCategory()) {
                case "爆発音", "警報音" -> { kind="sound"; semantic=""; emotion="surprise"; }
                case "歓声", "拍手" -> { kind="flash"; semantic=read?"book_react":"nod"; emotion="happy"; }
                case "笑い声" -> { kind="flash"; semantic=read?"book_react":(in.dialogue()?"nod":"laugh_shoulder"); emotion="funny"; }
                case "泣き声" -> { kind="sad"; semantic=read?"book_sad":(in.salience()>=.6?"moved":"emotional_silence"); emotion="sad"; }
                case "音楽", "楽器" -> { kind="music"; semantic=("音楽".equals(activity)||in.salience()>=.55)?"head_bob":"music"; emotion="music"; }
                case "会話" -> { kind="line"; semantic="nod"; emotion="talk"; }
                default -> { return; }
            }
        } else if (in.speechOnset()) { kind="line"; semantic="nod"; emotion="talk"; }
        else if (in.numberChanged()) { kind="flash"; semantic=read?"book_react":"nod"; emotion="interesting"; }
        else if (in.sceneChanged()) { kind="flash"; semantic=read?"book_react":"curious_lean"; emotion="interesting"; }
        else return; // bare emotion frames do not generate a new body event; idle covers quiet presence
        String ev=evidence==null||evidence.isEmpty()
                ? "reflex:"+Integer.toHexString((kind+"|"+semantic+"|"+activity).hashCode())+":"+(SystemClock.uptimeMillis()/400L)
                : evidence;
        embodiedEvent(kind, semantic, ev, emotion, true);
    }
    private void feedEmbodiedFrame(ScreenAccess.Frame frame, PerceptionRules.Outcome outcome, boolean sceneChanged,
                                   boolean textChanged, boolean numberChanged) {
        if (frame == null || !embodiedEnabled()) return;
        String app=frame.app()==null?"":frame.app();
        String work=ViewingSession.clean(store.text("workTitle", ""));
        String activity=viewingStatus();
        boolean read="読書".equals(activity)||"勉強".equals(activity);
        long captured=frame.capturedAt();
        long hash=frame.hash();
        if (outcome != PerceptionRules.Outcome.NONE) {
            String name=outcome==PerceptionRules.Outcome.WIN?"win":"loss";
            boolean fresh=!name.equals(embodiedLastOutcome) || sceneChanged || numberChanged;
            if (!fresh) return;
            boolean correction=outcome==PerceptionRules.Outcome.LOSS && "win".equals(embodiedLastOutcome);
            embodiedLastOutcome=name;
            String kind=correction?"correct":name;
            String semantic=outcome==PerceptionRules.Outcome.WIN?"win":"lose";
            String ev="outcome:"+Integer.toHexString((app+"|"+work+"|"+name+"|"+captured+"|"+hash+"|"+kind).hashCode());
            embodiedEvent(kind, semantic, ev, outcome==PerceptionRules.Outcome.WIN?"win":"loss", true);
            return;
        }
        embodiedLastOutcome="";
        if (sceneChanged || numberChanged || textChanged) {
            String semantic=numberChanged?(read?"book_react":"nod"):(read?"book_react":"curious_lean");
            String ev="scene:"+Integer.toHexString((app+"|"+work+"|"+captured+"|"+hash+"|"+sceneChanged+"|"+numberChanged+"|"+textChanged).hashCode());
            embodiedEvent("flash", semantic, ev, "interesting", true);
        }
    }
    private void embodiedWorldHighlight(WorldModelSession.Highlight highlight) {
        if (highlight == null || !embodiedEnabled()) return;
        String type=highlight.type==null?"":highlight.type;
        // Key-person reappearance is emitted directly by v3StoryNote; prediction results are emitted exactly once
        // by reactToPredictions for the device-settled Predictions.Result (avoids the same-event double reaction).
        if ("key_person_reappeared".equals(type) || "prediction_hit".equals(type) || "prediction_miss".equals(type)) return;
        String kind, semantic, emotion;
        switch (type) {
            case "foreshadow_payoff" -> { kind="reveal"; semantic="realization"; emotion="interesting"; }
            case "issue_resolved" -> { kind="checked"; semantic="realization"; emotion="relief"; }
            case "belief_revised" -> { kind="checked"; semantic="realization"; emotion="interesting"; }
            case "contradiction" -> { kind="flash"; semantic="debate"; emotion="confused"; }
            default -> { kind="flash"; semantic=EmbodiedBody.known(highlight.animation)?highlight.animation:""; emotion=""; }
        }
        if (semantic.isEmpty()) return;
        String ev="world:"+type+":"+Integer.toHexString(((highlight.target==null?"":highlight.target)+"|"+(highlight.summary==null?"":highlight.summary)).hashCode());
        embodiedEvent(kind, semantic, ev, emotion, true);
    }
    private ScreenChangeAnalyzer.Grid previousGrid=ScreenChangeAnalyzer.Grid.EMPTY;
    private volatile ScreenChangeAnalyzer.Change screenChange=ScreenChangeAnalyzer.Change.NONE;
    /** False until a real luminance grid was analyzed; Change.NONE.kind is STATIC but means "no data" here. */
    private volatile boolean screenChangeValid;
    private void reactMotion(String event){gesture(event,false,1);}
    private void fastBody(BodyReflex.Inputs in,float weight){
        fastBody(in,weight,null);
    }
    private void fastBody(BodyReflex.Inputs in,float weight,String evidence){
        if(embodiedEnabled()){embodiedFromReflexInputs(in,evidence);return;}
        if(!legacyExpressionEnabled())return;
        fastBodyLegacy(in,weight);
    }
    /**
     * Fast body reaction from screen/acoustic/emotion input. It never speaks, writes memory or interrupts the current
     * life action; the semantic response still arrives later through performDecision -> express.
     */
    private void fastBodyLegacy(BodyReflex.Inputs in,float weight){
        if(badge==null || expanded || characterTouched || !getSystemService(PowerManager.class).isInteractive()
                || conserveObservationPower())return;
        long nowElapsed=SystemClock.elapsedRealtime();
        var reaction=reflex.choose(SystemClock.uptimeMillis(),in);
        if(reaction==null)return;
        if(reaction.peek())posture.peek(nowElapsed);
        boolean played=false;
        if(nativePack() && mascot!=null && mascot.track.perform(reaction.animation(),nowElapsed,weight)){
            mascot.invalidateSelf();
            played=true;
        }
        if(!played){
            String motion=reaction.motionEvent();
            if(!motion.isEmpty())gestureDirect(motion,true,weight,false);
        }
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(),packageHint,"","",mood.label(),"即時身体反応",
                reaction.animation(),reaction.reason()+"（意味理解前）","",0,0,"",1));
    }
    private void presenceTick(boolean sceneChanged,boolean textChanged,boolean numberChanged,PerceptionRules.Outcome outcome){
        // Opt-in embodied modes replace legacy presence with the hybrid idle/afterglow engine; legacy flag off suppresses it.
        if(embodiedEnabled() || !legacyExpressionEnabled())return;
        if(badge==null || expanded || characterTouched || !getSystemService(PowerManager.class).isInteractive())return;
        long now=SystemClock.uptimeMillis();
        BodyPresence.Result result = outcome == PerceptionRules.Outcome.WIN ? BodyPresence.Result.WIN
                : outcome == PerceptionRules.Outcome.LOSS ? BodyPresence.Result.LOSS : BodyPresence.Result.NONE;
        var motion=presence.tick(new BodyPresence.Inputs(now,viewingStatus(),mood.expression(),
                speaking || autoVoice || !bubble.isEmpty(),life.action()==LifeEngine.Action.SLEEP,
                conserveObservationPower(),!atHome,screenChange.kind()==ScreenChangeAnalyzer.Kind.STATIC,
                awareness.mediaDialogue(now),awareness.tense(now),awareness.userSpeaking(now),
                outcome!=PerceptionRules.Outcome.NONE,audioPacing.salient() || (vadState.available() && vadState.speech()),
                sceneChanged,textChanged,numberChanged), result);
        if(motion==null)return;
        if(motion.peek())posture.peek(SystemClock.elapsedRealtime());
        lastBodyRequest=motion.animation();
        expressDirect(motion.animation(),(float)motion.intensity());
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(),packageHint,"","",mood.label(),"非言語的な間",
                motion.animation(),motion.reason()+"（"+motion.tier()+"）","",0,0,"",1));
    }
    private void gesture(String event,boolean reflex,float weight){gesture(event,reflex,weight,false);}
    private void gesture(String event,boolean reflex,float weight,boolean comeback){
        if(embodiedEnabled()){embodiedSemantic(event,weight);return;}
        if(!legacyExpressionEnabled())return;
        gestureDirect(event,reflex,weight,comeback);
    }
    private boolean gestureDirect(String event,boolean reflex,float weight,boolean comeback){
        if(badge==null || expanded || characterTouched || !getSystemService(PowerManager.class).isInteractive()
                || (reflex && (speaking || life.action()==LifeEngine.Action.SLEEP || conserveObservationPower())))return false;
        var cue=gestures.choose(event,SystemClock.elapsedRealtime(),reflex,store.number("gestureRate",75),
                store.number("gestureAmplitude",75),store.number("expressionStrength",60),mood.activation(),weight);
        if(cue==null)return false;
        if(reflex && animation==null)playAnimationDirect(event);
        if(cue.event().equals("win") && cue.intensity()>.5f){
            var celebration=CharacterPack.animation(this,"celebrate");
            if(celebration!=null){animation=celebration;animationStarted=cue.start();}
        }
        if(nativePack()){
            mascot.track.trigger(cue,viewingStatus(),comeback);
            mascot.invalidateSelf();
            if(!event.equals("nod") || mascot.track.expansion!=null)return true;
        }
        badge.startAnimation(new GestureAnimation(badge,cue));
        return true;
    }

    private void removeSurface() {
        showingBubble=null;
        if (embodied != null) embodiedReset();
        if (restMove != null) {
            restMove.cancel();
            restMove = null;
        }
        if (surface != null) {
            if (badge != null) badge.animate().cancel();
            wm.removeView(surface);
            surface = null;
        }
        badge = null;
        characterTouched = false;
        shownExpression = "";
        shownFrame = "";
        main.removeCallbacks(expressionUpdate);
    }

    /** Three-quarter turn toward the watched screen, toward the user while talking, then back. */
    private void applyPosture(long now, String activity) {
        boolean coViewing = !atHome && !LifeHost.homeVisible(now) && !packageHint.isEmpty() && ScreenAccess.active != null && store.flag("observe")
                && java.util.Set.of("動画", "ゲーム", "読書", "勉強").contains(activity);
        boolean talking = !bubble.isEmpty() || speaking || autoVoice || characterTouched
                || awareness.userSpeaking(SystemClock.uptimeMillis());
        int center = params == null ? 0 : params.x + badgeSize() / 2;
        int side = params == null ? 0 : center > maxOffset(true) / 2 ? -1 : 1;
        var before = posture.facing();
        posture.tick(now, new ViewingPosture.Input(coViewing, talking, side));
        if (before != posture.facing())
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), packageHint, "", "", mood.label(), "姿勢",
                    before + " → " + posture.facing(), posture.reason(), "", 0, 0, "", 1));
        if (badge != null) {
            if (nativePack() && mascot.hasObliquePoses()) {
                // Phase 8: pass the facing to WebpMascot so coview_left/right poses are actually selected.
                if (mascot != null) mascot.setFacing(posture.facing().name().toLowerCase(java.util.Locale.ROOT), posture.angle());
                badge.setRotationY(0f);
            } else {
                if (badge.getCameraDistance() < 4000) badge.setCameraDistance(8000 * getResources().getDisplayMetrics().density);
                float turn = posture.angle() * (0.55f + 0.15f * posture.peekAmount());
                badge.setRotationY(Math.max(-14f, Math.min(14f, turn)));
            }
        }
    }

    private void adjustRestPosition(long now) {
        if (surface == null || !store.flag("restMovement") || !bubble.isEmpty() || speaking
                || PhoneTools.running() || characterTouched || now - lastCharacterTouch < 30000) return;
        int rightEdge = Math.max(0, maxOffset(true) - badgeSize() - Ui.dp(this, 5));
        int edgeDistance = Math.min(params.x, rightEdge - params.x);
        if (edgeDistance > Ui.dp(this, 12)) return;
        int bottom = Math.max(0, maxOffset(false) - Math.max(badgeSize(), Ui.dp(this, 140)));
        int anchor = Math.max(0, Math.min(bottom, store.number("y", maxOffset(false) / 3)));
        int destination = Rules.restingPosition(anchor, bottom, Ui.dp(this, store.number("restDistance", 18)));
        if (params.y == destination) return;
        LinearLayout window = surface;
        restMove = android.animation.ValueAnimator.ofInt(params.y, destination);
        restMove.setDuration(600);
        restMove.addUpdateListener(value -> {
            if (surface != window || !window.isAttachedToWindow()) return;
            params.y = (int) value.getAnimatedValue();
            wm.updateViewLayout(window, params);
        });
        restMove.start();
    }

    private Composer editor;
    private ChatPanel quickChat;
    private boolean answering;
    private int originalY;
    private String quickDraft="";
    private void closeEditor(){
        Composer current=editor;
        if(current==null)return;
        editor=null;
        quickDraft=current.field.getText().toString();
        current.dismiss();
        try { wm.removeView(current); } catch (IllegalArgumentException alreadyRemoved) { /* Window detached. */ }
        if(surface!=null && surface.isAttachedToWindow()){
            params.y=originalY;
            boundPosition();
            wm.updateViewLayout(surface,params);
        }
    }
    private void quickInput(){
        if(editor!=null){closeEditor();return;}
        if(expanded || surface==null)return;
        userSpeaking();
        main.removeCallbacks(dismissBubble);
        hideBubble();
        if(restMove!=null)restMove.cancel();
        originalY=params.y;
        var bar=new Composer(this,this::quickSend,this::closeEditor);
        editor=bar;
        bar.field.setText(quickDraft);
        bar.field.setSelection(bar.field.length());
        int flags=WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL | WindowManager.LayoutParams.FLAG_SECURE
                | WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH;
        var window=new WindowManager.LayoutParams(-1,-2,WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                flags,PixelFormat.TRANSLUCENT);
        window.setTitle("Engawa input");
        window.gravity=Gravity.BOTTOM;
        window.softInputMode=WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE;
        bar.setOnTouchListener((v,event)->{
            if(event.getActionMasked()==MotionEvent.ACTION_OUTSIDE && editor==bar)closeEditor();
            return false;
        });
        bar.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->liftActor(bar));
        bar.field.setOnApplyWindowInsetsListener((v,insets)->{
            bar.post(()->liftActor(bar));
            return insets;
        });
        try{
            wm.addView(bar,window);
            bar.focus();
        }catch(WindowManager.BadTokenException | SecurityException e){editor=null;stopSelf();}
    }
    private void liftActor(Composer bar){
        if(editor!=bar||surface==null||!surface.isAttachedToWindow())return;
        int[] pos=new int[2];
        bar.getLocationOnScreen(pos);
        int y=Math.max(0,Math.min(originalY,pos[1]-badgeSize()-Ui.dp(this,38)));
        if(params.y!=y){params.y=y;wm.updateViewLayout(surface,params);}
    }
    private void quickSend(String text){
        if(quickChat==null)quickChat=new ChatPanel(this,voice,()->openActivity("voice"));
        answering=true;
        userSpeaking();
        mood.event("talk");
        state("思考中");
        gesture("glance",true,.45f);
        quickChat.quick(text,(answer,ok)->{
            answering=false;
            if(active!=this || expanded || surface==null || editor!=null
                    || !getSystemService(PowerManager.class).isInteractive())return;
            if(!ok)quickDraft=text;
            bubbleStyle="返答";
            bubble=answer;
            bubbleSaved=true;
            render(false);
            if(ok)previewExpression(ChatPanel.reaction(answer));
            main.removeCallbacks(dismissBubble);
            main.postDelayed(dismissBubble,Math.min(30000L,5500L+answer.length()*155L));
            state("待機中");
        });
    }
    private void render(boolean open) {
        closeEditor();
        if (open && embodied != null) embodiedReset();
        if (chat != null) {
            carriedDraft = chat.draft();
            chat.stop();
            quickChat=chat;
            chat = null;
        }
        removeSurface();
        expanded = open;
        // Opening the chat turns the character to the user; the posture returns after it closes.
        if (open) posture.tick(SystemClock.elapsedRealtime(), new ViewingPosture.Input(false, true, 0));
        surface = Ui.column(this);
        if (open) surface.setBackground(Ui.outlined(this, Ui.BG, Ui.BORDER, 22));
        Ui.padding(surface, open ? 14 : 2, open ? 7 : 2);
        int focus = open ? WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                : WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
        params = new WindowManager.LayoutParams(open ? -1 : -2, open ? panelHeight() : -2,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, focus | WindowManager.LayoutParams.FLAG_SECURE,
                PixelFormat.TRANSLUCENT);
        params.setTitle(open ? "Engawa chat" : "Engawa badge");
        params.softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE;
        if (open) {
            life.pause(SystemClock.elapsedRealtime());
            cancelObservation();
            params.gravity = Gravity.BOTTOM;
            LinearLayout header = Ui.row(this);
            TextView title = Ui.title(this, store.text("name", CharacterProfile.ITAKO.name()), 18);
            header.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(Ui.button(this, "高さ", () -> {
                int next = store.number("height", 55) + 12;
                store.prefs.edit().putInt("height", next > 82 ? 43 : next).apply();
                params.height = panelHeight();
                wm.updateViewLayout(surface, params);
            }));
            header.addView(Ui.button(this, "設定", () -> openActivity("settings")));
            header.addView(Ui.button(this, "閉じる", () -> render(false)));
            surface.addView(header);
            chat = quickChat==null?new ChatPanel(this,voice,()->openActivity("voice")):quickChat;
            quickChat=null;
            if(chat.view.getParent() instanceof android.view.ViewGroup old)old.removeView(chat.view);
            surface.addView(chat.view, new LinearLayout.LayoutParams(-1, 0, 1));
            chat.setInput(carriedDraft);
            if (!pendingWork.isEmpty() && workRef() == null) {
                String proposedWork = pendingWork;
                LinearLayout offer = Ui.row(this);
                offer.addView(Ui.button(this, "「" + proposedWork + "」として一緒に覚える", () -> {
                    store.prefs.edit().putString("workTitle", proposedWork).apply();
                    pendingWork = "";
                    refreshSettings();
                    offer.setVisibility(View.GONE);
                }));
                offer.addView(Ui.button(this, "違う", () -> { pendingWork = ""; offer.setVisibility(View.GONE); }));
                surface.addView(offer, 1);
            }
            if (!memoryCandidate.isEmpty()) {
                String proposal = memoryCandidate;
                String sourceApp = candidateApp;
                String activity = candidateMode;
                long observedAt = candidateTime;
                int confidence = candidateConfidence;
                String reaction = candidateReaction;
                memoryCandidate = "";
                LinearLayout review = Ui.column(this);
                review.addView(Ui.button(this, "画面からの記憶候補を確認", () -> confirmCandidate(review, proposal, sourceApp, activity, observedAt, confidence, reaction)));
                surface.addView(review, 1);
            }
            if (!bubble.isEmpty()) {
                if(!"返答".equals(bubbleStyle))chat.showSuggestion(bubble, bubbleSaved);
                bubble = "";
                bubbleSaved = false;
                main.removeCallbacks(dismissBubble);
                LinearLayout ratings = Ui.row(this);
                if(!"返答".equals(bubbleStyle))surface.addView(ratings, 1);
                feedback(ratings);
            }
        } else {
            params.gravity = Gravity.TOP | Gravity.LEFT;
            params.x = store.number("x", maxOffset(true) - Ui.dp(this, 60));
            params.y = store.number("y", maxOffset(false) / 3);
            params.x = Math.max(0, Math.min(params.x, Math.max(0, maxOffset(true) - (badgeSize() + Ui.dp(this, 5)))));
            params.y = Math.max(0, Math.min(params.y, maxOffset(false) - Math.max(badgeSize(), Ui.dp(this, 140))));
            int anchorX = params.x;
            LinearLayout characterRow = Ui.row(this);
            characterRow.setGravity(Gravity.CENTER_VERTICAL);
            surface.addView(characterRow);
            TextView suggestion = null;
            badgeOffset = 0;
            if (!bubble.isBlank()) {
                suggestion = Ui.text(this,bubble,store.number("bubbleText",14),Ui.TEXT);
                presentBubble(suggestion);
                suggestion.setMaxWidth(Ui.dp(this, 200));
                suggestion.setBackground(Ui.outlined(this, store.flag("lightBubble") ? Ui.BUBBLE_LAVENDER : Ui.BUBBLE_BG, Ui.BORDER, 20));
                suggestion.setElevation(Ui.dp(this, 4));
                Ui.padding(suggestion, 14, 10);
                suggestion.setMaxLines(4);
                suggestion.setEllipsize(android.text.TextUtils.TruncateAt.END);
                suggestion.setOnClickListener(v -> render(true));
                suggestion.setOnTouchListener(new View.OnTouchListener() {
                    float start;
                    @Override public boolean onTouch(View view, MotionEvent event) {
                        if (event.getActionMasked() == MotionEvent.ACTION_DOWN) { start = event.getRawX(); return true; }
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            if (Math.abs(event.getRawX() - start) > Ui.dp(MuseOverlay.this, 35)) hideBubble();
                            else view.performClick();
                            return true;
                        }
                        return true;
                    }
                });
                int bubbleWidth = Math.min(Ui.dp(this, 190), Math.max(Ui.dp(this, 90), maxOffset(true) - Ui.dp(this, 130)));
                boolean bubbleOnLeft = anchorX > maxOffset(true) / 2;
                if (bubbleOnLeft) {
                    badgeOffset = bubbleWidth;
                    params.x = Math.max(0, anchorX - badgeOffset);
                    characterRow.addView(suggestion, new LinearLayout.LayoutParams(bubbleWidth, -2));
                } else {
                    params.x = Math.min(anchorX, Math.max(0, maxOffset(true) - bubbleWidth - (badgeSize() + Ui.dp(this, 4))));
                }
            }
            badge = Ui.title(this, "", 13);
            badge.setGravity(Gravity.CENTER);
            badge.setAlpha(store.number("characterOpacity", 100) / 100f);
            badge.setTextColor(Ui.WOOD);
            badge.setBackground(Ui.outlined(this, Ui.BUBBLE_BG, Ui.BORDER, 999));
            var artwork = nativePack()?mascot:CharacterPack.expression(this, mood.expression());
            if (artwork != null) {
                badge.setBackground(artwork);
                badge.setText("");
            } else badge.setText(placeholder(mood.expression()));
            badge.setTextSize(36);
            badge.setTextColor(Ui.ACCENT);
            TextView character = badge;
            character.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) ->
                    view.setPivotY(bottom - top));
            breathe(character);
            badge.setContentDescription("Engawa チャットを開く");
            characterRow.addView(badge, badgeSize(), badgeSize());
            if (suggestion != null && badgeOffset == 0) {
                int bubbleWidth = Math.min(Ui.dp(this, 190), Math.max(Ui.dp(this, 90), maxOffset(true) - Ui.dp(this, 130)));
                characterRow.addView(suggestion, new LinearLayout.LayoutParams(bubbleWidth, -2));
            }
            main.post(expressionUpdate);
            badge.setOnClickListener(v -> {
                if (PhoneTools.running()) {
                    PhoneTools.stop();
                    operationState(false);
                } else quickInput();
            });
            attachCharacterGestures(badge);

        }
        if(!open && atVeranda)surface.setVisibility(View.INVISIBLE);
        try { wm.addView(surface, params); }
        catch (WindowManager.BadTokenException | SecurityException error) {
            surface = null;
            stopSelf();
        }
    }
    /**
     * Raw-coordinate drag arbitration adapted from WhalePet PetService.java
     * (0d05fc1f7d5baec380a9c4cf619ce5be4cf03c93, MIT, copyright 2026 zhang).
     * Uses the native companion badge, saves its anchor, and calls only local character actions.
     */
    private void attachCharacterGestures(TextView character) {
        var gestures = new android.view.GestureDetector(this, new android.view.GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent event) { return true; }
            @Override public boolean onSingleTapConfirmed(MotionEvent event) {
                return badge == character && character.performClick();
            }
            @Override public boolean onDoubleTap(MotionEvent event) {
                if (badge != character) return false;
                previewExpression("pet");
                return true;
            }
            @Override public void onLongPress(MotionEvent event) {
                if (badge == character) characterMenu(character);
            }
        });
        int slop = android.view.ViewConfiguration.get(this).getScaledTouchSlop();
        character.setOnTouchListener(new View.OnTouchListener() {
            float downX, downY;
            int startX, startY;
            boolean dragging;
            PetStroke stroke;
            @Override public boolean onTouch(View view, MotionEvent event) {
                int action = event.getActionMasked();
                if (action == MotionEvent.ACTION_DOWN) {
                    life.wake(SystemClock.elapsedRealtime());
                    characterTouched = true;
                    lastCharacterTouch = SystemClock.elapsedRealtime();
                    if (restMove != null) restMove.cancel();
                    downX = event.getRawX();
                    downY = event.getRawY();
                    startX = params.x;
                    startY = params.y;
                    dragging = false;
                    stroke = new PetStroke(Math.max(slop, Ui.dp(MuseOverlay.this, 12)), Ui.dp(MuseOverlay.this, 52));
                }
                if (action == MotionEvent.ACTION_MOVE) {
                    float dx = event.getRawX() - downX, dy = event.getRawY() - downY;
                    if (!dragging && Math.hypot(dx, dy) > slop) {
                        dragging = true;
                        MotionEvent cancel = MotionEvent.obtain(event);
                        try {
                            cancel.setAction(MotionEvent.ACTION_CANCEL);
                            gestures.onTouchEvent(cancel);
                        } finally { cancel.recycle(); }
                    }
                    if (dragging) {
                        stroke.move(dx, dy);
                        params.x = startX + Math.round(dx);
                        params.y = startY + Math.round(dy);
                        boundPosition();
                        wm.updateViewLayout(surface, params);
                        return true;
                    }
                }
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    characterTouched = false;
                    lastCharacterTouch = SystemClock.elapsedRealtime();
                }
                if ((action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) && dragging) {
                    dragging = false;
                    if (action == MotionEvent.ACTION_UP && stroke.finishesAt(event.getRawX() - downX,
                            event.getRawY() - downY, event.getEventTime() - event.getDownTime())) {
                        params.x = startX;
                        params.y = startY;
                        wm.updateViewLayout(surface, params);
                        previewExpression("pet");
                        return true;
                    }
                    if(action==MotionEvent.ACTION_UP && nativePack() && mascot.track.expansion!=null)
                        gesture(params.x<startX?"walk_left":"lifted",true,.8f);
                    store.prefs.edit().putInt("x", params.x + badgeOffset).putInt("y", params.y).apply();
                    return true;
                }
                gestures.onTouchEvent(event);
                return true;
            }
        });
    }

    private void characterMenu(TextView anchor) {
        var menu = new android.widget.PopupMenu(this, anchor);
        menu.getMenu().add(0, 6, 0, "会話履歴・画面参照");
        menu.getMenu().add(0, 1, 0, "なでる");
        menu.getMenu().add(0, 2, 0, "左端へ");
        menu.getMenu().add(0, 3, 0, "右端へ");
        menu.getMenu().add(0, 5, 0, "1分間隠す");
        menu.getMenu().add(0, 4, 0, "常駐を停止");
        menu.setOnMenuItemClickListener(item -> {
            if (badge != anchor) return false;
            switch (item.getItemId()) {
                case 6 -> render(true);
                case 1 -> previewExpression("pet");
                case 2, 3 -> {
                    store.prefs.edit().putInt("x", item.getItemId() == 2 ? 0 : maxOffset(true)).apply();
                    render(false);
                }
                case 4 -> stopSelf();
                case 5 -> {
                    voice.stop();
                    hideBubble();
                    cancelObservation();
                    resetScene();
                    life.pause(SystemClock.elapsedRealtime());
                    removeSurface();
                    main.postDelayed(() -> { if (active == this && surface == null) render(false); }, 60000);
                }
                default -> { return false; }
            }
            return true;
        });
        try { menu.show(); }
        catch (WindowManager.BadTokenException ignored) { /* The overlay was removed before the popup attached. */ }
    }

    private void confirmCandidate(LinearLayout review, String proposal, String sourceApp, String activity, long observedAt, int confidence, String reaction) {
        review.removeAllViews();
        String when = java.text.DateFormat.getDateTimeInstance().format(new java.util.Date(observedAt));
        String memory = "共同体験（AI の推測） / " + activity + " / " + sourceApp + " / " + when + " / 確信度 " + confidence + " / 反応 " + reaction + "\n" + proposal;
        TextView text = Ui.text(this, "AI の推測候補（スクロールで全文）\n" + memory, 14, Ui.TEXT);
        var preview=new android.widget.ScrollView(this);
        preview.addView(text);
        review.addView(preview,new LinearLayout.LayoutParams(-1,Ui.dp(this,90)));
        LinearLayout choices = Ui.row(this);
        choices.addView(Ui.button(this, "記憶に保存", () -> {
            // Saved as an AI guess with the model's confidence; it is labelled as such when recalled.
            if (store.flag("screenCandidates")) store.add("episode", memory, "ai", 2, confidence);
            review.setVisibility(View.GONE);
        }));
        choices.addView(Ui.button(this, "保存しない", () -> review.setVisibility(View.GONE)));
        review.addView(choices);
    }
    private void feedback(LinearLayout row) {
        row.addView(Ui.button(this, "役立った", () -> rate(row, true)));
        row.addView(Ui.button(this, "不要", () -> rate(row, false)));
    }
    private void rate(LinearLayout row, boolean useful) {
        if (feedbackKey.isEmpty()) return;
        store.add("feedback", useful ? "役立った" : "不要", feedbackKey, 2);
        int old = store.number("feedbackBias", 0);
        store.prefs.edit().putInt("feedbackBias", Math.max(-20, Math.min(20, old + (useful ? -3 : 5)))).apply();
        feedbackKey = "";
        for (int i = 0; i < row.getChildCount(); i++) row.getChildAt(i).setEnabled(false);
    }
    private int badgeSize() { return Ui.dp(this, store.number("characterSize", 110)); }

    private int panelHeight() { return maxOffset(false) * store.number("height", 55) / 100; }
    private int maxOffset(boolean horizontal) {
        Rect bounds = wm.getCurrentWindowMetrics().getBounds();
        return horizontal ? bounds.width() : bounds.height();
    }
    private void boundPosition() {
        int rowWidth = (badgeSize() + Ui.dp(this, 5)) + (!bubble.isBlank()
                ? Math.min(Ui.dp(this, 190), Math.max(Ui.dp(this, 90), maxOffset(true) - Ui.dp(this, 130))) : 0);
        params.x = Math.max(0, Math.min(params.x, Math.max(0, maxOffset(true) - rowWidth)));
        params.y = Math.max(0, Math.min(params.y, maxOffset(false) - Math.max(badgeSize(), Ui.dp(this, 140))));
    }
    static boolean consumeVoiceRequest(String token) {
        MuseOverlay service = active;
        if (service == null || token == null || !token.equals(service.voiceRequest)) return false;
        service.voiceRequest = null;
        return true;
    }
    private void openActivity(String action) {
        Intent intent = new Intent(this, MainActivity.class).setAction(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if ("voice".equals(action)) {
            voiceRequest = java.util.UUID.randomUUID().toString();
            intent.putExtra("museVoiceRequest", voiceRequest);
        }
        startActivity(intent);
        render(false);
    }
    private void hideBubble() {
        if(autoVoice)voice.stop();
        if (bubble.isEmpty()) return;
        bubble = "";
        bubbleSaved = false;
        if (!expanded && surface != null) { render(false); state("観察待機中"); }
    }

    private boolean autoVoice, voiceAllowed = true;
    private void timeVoice(String line,String app,long at,int score,String mode,int attempt){
        long now=SystemClock.uptimeMillis();
        if(active!=this || !eligible() || attempt!=generation || !line.equals(bubble) || !voiceAllowed
                || !ScreenAccess.active.stillOn(app) || !store.flag("speakProactive") || now-userAt<12000
                || !echoAllowsSpeechOutput())return;
        boolean muted=store.flag("muteViewingVoice") && ("ゲーム".equals(mode)||"動画".equals(mode)||"音楽".equals(mode));
        var choice=SpeechTiming.choose(now-at,now-soundAt,now<tenseUntil||awareness.mediaDialogue(now)||awareness.userSpeaking(now),muted||"勉強".equals(mode),score,mood.curiosity(),mood.energy());
        if(choice==SpeechTiming.Choice.WAIT){
            main.postDelayed(()->timeVoice(line,app,at,score,mode,attempt),350);
        }else if(choice==SpeechTiming.Choice.VOICE){
            lastVoiced=SystemClock.elapsedRealtime();
            autoVoice=voice.speak(line,store.localAudioOnly(),()->{
                autoVoice=false;
                if(active==this)state("観察待機中");
            });
        }
    }
    private long soundAt=-100000, tenseUntil, userAt=-100000;
    private final AudioPacing audioPacing = new AudioPacing();
    boolean audioAllowed(String app){
        return eligible() && SystemClock.uptimeMillis()-userAt>12000 && !PhoneTools.running() && ScreenAccess.active.playbackSafe(app);
    }
    final Cognition cognition=new Cognition();
    private void bindEvidence(String app){cognition.bind(app,store.text("workTitle",""));}
    private ShadowEvaluationLog shadowEvaluationLog(long nowUptime) {
        long epoch = ShadowEvaluationLog.epoch();
        if (shadowEvaluationLog != null && shadowEvaluationLogEpoch != epoch) {
            shadowEvaluationLog.clear();
            shadowEvaluationLog = null;
            shadowEvaluationLogEpoch = -1L;
        }
        if (!SpontaneousSpeechIntegration.numericLogEnabled(store)) {
            // Mode OFF / opt-in OFF / release: drop the cached writer and erase any pending file.
            if (shadowEvaluationLog != null) {
                shadowEvaluationLog.clear();
                shadowEvaluationLog = null;
                shadowEvaluationLogEpoch = -1L;
            }
            return null;
        }
        if (shadowEvaluationLog == null) {
            shadowEvaluationLog = new ShadowEvaluationLog(ShadowEvaluationLog.dirFor(this), nowUptime);
            shadowEvaluationLogEpoch = epoch;
        }
        return shadowEvaluationLog;
    }

    void acoustic(String app,long at,java.util.List<AcousticEvents.Hit> hits){
        if (store == null || !store.permitted(app)) return;
        bindEvidence(app);
        stage8GateSignals.acceptYamnet(at, hits);
        var trusted=hits==null?null:hits.stream().filter(AcousticEvents.Hit::strong).toList();
        if(hits!=null && !hits.isEmpty()){
            var topHit=hits.get(0);long eventNow=SystemClock.uptimeMillis();
            var hitEvent=CognitionEvent.of(eventNow,eventNow,app+"|"+store.text("workTitle",""),"audio_hit","yamnet",
                    topHit.score(),java.util.List.of(),java.util.Map.of("category",topHit.category(),"duration_ms",Long.toString(topHit.duration())),
                    java.util.List.of("yamnet:"+topHit.category()),eventNow+10000,"yamnet-v1",CognitionEvent.State.OBSERVED);
            cognitionEvents.offer(hitEvent,eventNow);
        }
        if(cognition.sounds(at,trusted) && store.flag("sampleViewing") && !conserveObservationPower()){
            if(main.hasCallbacks(observe)){
                main.removeCallbacks(observe);
                main.postDelayed(observe,1000);
            }
        }
        awareness.acoustic(at,trusted);
        if (store.flag("audioContext") && hits != null) {
            for (int i = 0; i < Math.min(3, hits.size()); i++) {
                var hit = hits.get(i);
                trackEvent("audio_event", "audio_model", at, hit.score(), hit.category(), java.util.List.of(), "observed", "",
                        ViewingSession.clean(store.text("workTitle", "")), app);
            }
        }
        if(autonomous() && trusted!=null)synchronized(heard){
            for(var hit:trusted)if(heard.size()<12)heard.add(new AutonomyTypes.AudioEvent(hit.category(),hit.score(),hit.duration()/1000.0));
        }
        if(hits!=null && !hits.isEmpty()){
            var top=hits.get(0);
            if(("音楽".equals(top.category())||"楽器".equals(top.category())) && top.duration()>1500
                    && !awareness.mediaDialogue(at)) musicUntil=at+2000;
            // Phase 8: the fast reflex layer reacts to the acoustic category before any semantic decision.
            fastBody(new BodyReflex.Inputs(viewingStatus(),"",top.category(),false,false,false,mood.expression(),
                    top.score(),awareness.mediaDialogue(at),awareness.tense(at),conserveObservationPower(),
                    life.action()==LifeEngine.Action.SLEEP),(float)Math.max(.45,Math.min(1,top.score())),
                    "audio:"+app+"|"+top.category()+"|"+Long.toHexString(at)+"|"+Math.round(top.score()*100));
        }
        if(hits!=null && store.flag("audioContext")){
            recentScenes.bind(app);
            for(var hit:trusted)if(hit.duration()<=1600)recentScenes.cue(app,at,"YAMNet候補 "+hit.category()+" "+hit.duration()+"ms");
        }
    }
    void clearAudio(){
        rounds.reset();
        cognition.clear();
        turbo.reset();
        musicUntil=0;lastDb=-90;
        if(autoVoice)voice.stop();
        if(badge!=null){badge.clearAnimation();shownFrame="";}
        gestures.clear();
        if(mascot!=null)mascot.track.clear();
        cognitionEvents.clear();previousGrid=ScreenChangeAnalyzer.Grid.EMPTY;screenChange=ScreenChangeAnalyzer.Change.NONE;screenChangeValid=false;
        presence.reset();
        embodiedClearPending();
        recentScenes.clearAudio();
        stage8GateSignals.reset();
        awareness.reset();
        awareness.sensor("再生音", false, "停止");
        session.bind("","",0);
        memoryCandidate="";
        soundAt=-100000; tenseUntil=0; audioPacing.reset();
        cancelObservation();
    }
    private long musicUntil;
    private double lastDb=-90;
    // Silero VAD v5 (research Tier 1A). Unavailable keeps the -49 dB energy gate; never a fact about emotion.
    private volatile SileroVadGate.State vadState=SileroVadGate.State.unavailable();
    void vad(String app,long at,SileroVadGate.State state){
        if (store == null || !store.permitted(app)) return;
        if (state != null) vadState = state;
        // Phase 14: VAD speech is one of the three fresh audio-evidence sources for audio_available (numeric only).
        if (state != null && state.available() && state.speech()) {
            stage8GateSignals.recordVadEvidence(SystemClock.uptimeMillis());
        }
        if(state!=null && state.available() && state.onset()){
            fastBody(new BodyReflex.Inputs(viewingStatus(),"","",false,false,true,mood.expression(),.5,
                    awareness.mediaDialogue(SystemClock.uptimeMillis()),awareness.tense(SystemClock.uptimeMillis()),
                    conserveObservationPower(),life.action()==LifeEngine.Action.SLEEP),.5f,
                    "vad:"+app+"|"+Long.toHexString(at)+"|"+state.onset());
        }
    }
    SileroVadGate.State vadState(){ return vadState; }
    // Last on-device ASR transcript (VAD-gated utterance) and the previous frame hash for PerceptionPacket v1.
    private volatile String lastSpeechText="";
    private volatile long lastSpeechAt=0;
    private long perceptionPrevHash;
    /** Adaptive Turbo (Phase 3): observation cadence only; thought/speech/body keep their own independent gates. */
    private final AdaptiveTurbo turbo=new AdaptiveTurbo();
    // Candidate C (flag): staged runtime budget from thermal / power / battery / backpressure.
    private final RuntimeBudget runtimeBudget=new RuntimeBudget();
    private volatile RuntimeBudget.Outputs runtimeTierCache;
    private long budgetInputsAt;
    private boolean budgetInputsInteractive;
    private boolean budgetInputsThermalFlag;
    /** Not implemented on the device; a future GPU understanding engine can hook here without touching the host. */
    private final PerceptionBackend perceptionBackend=PerceptionBackend.NOT_IMPLEMENTED;
    private volatile String adaptiveMode="通常観察";
    private volatile long adaptiveInterval=AdaptiveTurbo.BASE_MS;
    // Phase 7 measurement hooks (no UI): actual observation timestamps and how often each Turbo mode was chosen.
    private final java.util.ArrayDeque<Long> observationStamps=new java.util.ArrayDeque<>();
    private int normalDecisions, burstDecisions, staticDecisions, slowDecisions;
    /** Consecutive frame-capture failures; transient system capture errors retry quickly, persistent ones back off. */
    private int captureFailures;
    long[] observationStamps(){ synchronized(observationStamps){ long[] out=new long[observationStamps.size()]; int i=0; for(long t:observationStamps)out[i++]=t; return out; } }
    int[] adaptiveCounts(){ return new int[]{normalDecisions,burstDecisions,staticDecisions,slowDecisions}; }
    private boolean turboEnabled(){ return store.prefs.getBoolean("adaptiveTurbo",true); }
    String adaptiveMode(){ return adaptiveMode; }
    long adaptiveInterval(){ return adaptiveInterval; }

    /** Cached 5 s; reads thermal, power-save and battery only when the cache is stale. Main thread. */
    RuntimeBudget.Outputs runtimeTier(long at, boolean backpressure){
        PowerManager power=getSystemService(PowerManager.class);
        boolean interactive=power.isInteractive();
        boolean thermalFlag=RuntimeFlags.defaultOn(store, RuntimeFlags.THERMAL_BUDGET);
        if (!thermalFlag) {
            // Feature flag off: legacy behaviour (only observation cadence reacts to power/thermal; audio/render full).
            if (runtimeTierCache==null || runtimeTierCache.tier()!=RuntimeBudget.Tier.FULL
                    || runtimeTierCache.conserveBattery()!=conserveObservationPower()
                    || runtimeTierCache.yamnetIntervalMs()!=( "ゲーム".equals(viewingStatus()) ? 1500 : 1000)) {
                boolean battery = conserveObservationPower();
                runtimeTierCache=new RuntimeBudget.Outputs(RuntimeBudget.Tier.FULL, false, true,
                        "ゲーム".equals(viewingStatus()) ? 1500 : 1000, "all", true, true, battery, "最適化フラグOFF");
            }
            return runtimeTierCache;
        }
        if(runtimeTierCache==null || at-budgetInputsAt>=5000 || interactive!=budgetInputsInteractive || backpressure){
            android.os.BatteryManager battery=getSystemService(android.os.BatteryManager.class);
            int charge=battery==null?-1:battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
            var inputs=new RuntimeBudget.Inputs(power.getCurrentThermalStatus(), power.isPowerSaveMode(), charge,
                    interactive, speaking || autoVoice, backpressure);
            runtimeTierCache=runtimeBudget.step(at, inputs);
            budgetInputsAt=at;
            budgetInputsInteractive=interactive;
        }
        return runtimeTierCache;
    }
    RuntimeBudget.Outputs budgetState(){ return runtimeTier(SystemClock.elapsedRealtime(), false); }
    boolean ocrReuseAllowed(){ return runtimeTier(SystemClock.elapsedRealtime(), false).ocrStaticReuse(); }
    private void applyRenderCaps(){
        if(mascot==null)return;
        mascot.setCadenceEnabled(RuntimeFlags.defaultOn(store, RuntimeFlags.RENDER_CADENCE));
        if (!RuntimeFlags.defaultOn(store, RuntimeFlags.RENDER_CADENCE)) return;
        int[] caps=RuntimeBudget.renderCaps(runtimeTier(SystemClock.elapsedRealtime(), false));
        mascot.setRenderCaps(caps[0], caps[1], caps[2]);
    }

    /** AdaptiveTurbo inputs for one decision; reads device state once per call. */
    private AdaptiveTurbo.Signals turboSignals(long at){ return turboSignals(at, false); }
    private AdaptiveTurbo.Signals turboSignals(long at, boolean ignoreTransientBackpressure){
        PowerManager power=getSystemService(PowerManager.class);
        android.os.BatteryManager battery=getSystemService(android.os.BatteryManager.class);
        int charge=battery==null?-1:battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        boolean batteryLow=charge>=0 && charge<=20;
        boolean conserve=power.isPowerSaveMode() || batteryLow;
        boolean thermal=power.getCurrentThermalStatus()>=PowerManager.THERMAL_STATUS_MODERATE;
        boolean backpressure=!ignoreTransientBackpressure && (observationJob!=null || (autonomy!=null && autonomy.busy()));
        boolean audio=audioPacing.trigger(cognition.salientRecently(at), vadState.available() && vadState.speech());
        boolean visual=(cognition.lastCut() && at-lastScreenSample<2500) || (screenChangeValid && screenChange.visualTrigger());
        boolean important=cognition.highlighted(at) || (screenChangeValid && screenChange.important());
        // Static backoff is driven by Cognition's consecutive-unchanged streak (3rd/6th frames -> 10/20 s).
        // ScreenChangeAnalyzer only adds visual/important triggers; STATIC here would force backoff from frame 1.
        boolean unchanged=cognition.unchangedFrames()>=1;
        return new AdaptiveTurbo.Signals(audio,visual,important,unchanged,conserve,thermal,batteryLow,backpressure);
    }
    /** Preview: no AdaptiveTurbo state or decision-counter change (safe on reschedule-only wakes). */
    private long turboDelayPreview(long configured,long at){
        if(!turboEnabled())return 0;
        var signals=turboSignals(at);
        long next=turbo.preview(configured,signals,at);
        adaptiveMode=AdaptiveTurbo.mode(signals,next);
        adaptiveInterval=next;
        return next;
    }
    /** Commit: called once per real capture under Adaptive Turbo (or every call when preview optimization is off). */
    private long turboDelay(long configured,long at){
        if(!turboEnabled())return 0;
        var signals=turboSignals(at);
        long next=turbo.next(configured,signals,at);
        adaptiveMode=AdaptiveTurbo.mode(signals,next);
        adaptiveInterval=next;
        switch(adaptiveMode){
            case "重要場面" -> burstDecisions++;
            case "静止" -> staticDecisions++;
            case "減速" -> slowDecisions++;
            default -> normalDecisions++;
        }
        return next;
    }
    /** Scheduling delay: pure preview when the flag is on, legacy mutating call when the flag is off. */
    private long nextTurboDelay(long configured, long at){
        if (!turboEnabled()) return 0;
        return RuntimeFlags.defaultOn(store, RuntimeFlags.TURBO_PREVIEW) ? turboDelayPreview(configured, at) : turboDelay(configured, at);
    }
    /**
     * Delay after a capture/evaluation. The just-started observation or model call is not sustained backpressure, so
     * it must not bump the next wake to the 20 s slow cadence; the actual cadence still commits on the next capture.
     */
    private long nextTurboDelayAfterCapture(long configured, long at){
        if(!turboEnabled())return 0;
        var signals=turboSignals(at, true);
        long next=turbo.preview(configured,signals,at);
        adaptiveMode=AdaptiveTurbo.mode(signals,next);
        adaptiveInterval=next;
        return next;
    }
    /** PerceptionPacket v1 for one frame: facts, uncertain emotion hypothesis and the conflict abstention flag. */
    private PerceptionPacket.Packet packetFor(ScreenAccess.Frame frame,AutonomyBridge.Observation obs,java.util.Set<String> cats,
                                               NarrativeMemory.WorkRef work){
        String cue=AutonomyPerception.cue(obs.screenText()+" "+obs.subtitle(),cats,obs.activity(),obs.tense());
        long nowElapsed=SystemClock.uptimeMillis();
        String speech=lastSpeechAt>0 && nowElapsed-lastSpeechAt<=10000?lastSpeechText:"";
        String session=frame.app()+"|"+(work==null?"":work.title());
        var packet=PerceptionPacket.build(obs.wallMs(),session,obs.activity(),frame.text(),frame.lower(),frame.hash(),
                perceptionPrevHash,frame.stats(),obs.audio(),vadState,speech,obs.entities(),cue,lastDb,
                cognition.unchangedFrames()>=1);
        // Phase 8: fail-closed plug-in gate for the GPU research's continuous understanding engine. Unverified or
        // disabled modules cannot change the local packet; the default NOT_IMPLEMENTED keeps it untouched.
        var outcome=PerceptionBackends.apply(perceptionBackend,packet,new PerceptionBackends.Consent(
                store.flag("researchPerceptionModules"),store.flag("offline"),store.flag("shareContext"),
                store.flag("audioContext")));
        if(outcome.accepted())packet=outcome.packet();
        perceptionPrevHash=frame.hash();
        lastPacket=packet;
        lastEmotionConfidence=packet.emotionEstimate().confidence();
        PerceptionFeed.publish(nowElapsed,"packet",packet.eventType()+" / "+packet.observedFacts().size()+"事実"+(packet.abstainDueToConflict()?" / 保留":""));
        return packet;
    }
    // Astra (Phase 5): latest perception facts for the UI; no screen text or transcript ever enters this view.
    private volatile PerceptionPacket.Packet lastPacket;
    private volatile double lastEmotionConfidence;
    private volatile String lastBodyRequest="";
    private volatile boolean thinking;
    private volatile long lastMemoryEventAt;
    private volatile String lastMemoryUpdate="";
    /** Snapshot for {@link CompanionData#perception}. Safe on the main thread; reads fields only. */
    PerceptionFeed.View perceptionView(){
        long nowElapsed=SystemClock.uptimeMillis();
        boolean screenRecent=lastScreenSample>0 && SystemClock.elapsedRealtime()-lastScreenSample<Math.max(5000,adaptiveInterval*2);
        boolean speechNow=vadState.available() && vadState.speech();
        var packet=lastPacket;
        boolean abstain=packet!=null && packet.abstainDueToConflict();
        String recognition=!store.flag("observe")?"停止":abstain?"保留":speechNow&&screenRecent?"観測中":speechNow?"音声のみ":screenRecent?"画面のみ":"停止";
        String speech=bubble!=null && !bubble.isEmpty() || speaking?"発話中":"待機";
        String thought=thinking?"思考中":"待機";
        String silence="発話中".equals(speech)||"思考中".equals(thought)?"非沈黙":"沈黙";
        double intensity=mood==null?0:Math.rint(mood.energy()*100)/100.0;
        String api=callBudget.summary(nowElapsed);
        String memory=nowElapsed-lastMemoryEventAt<=300000?lastMemoryUpdate:"";
        var view=new PerceptionFeed.View(recognition,adaptiveMode,mood==null?"neutral":mood.label(),intensity,
                lastEmotionConfidence,lastBodyRequest,speech,thought,silence,api,memory,abstain,
                packet==null?"":packet.eventType(),packet==null?0:packet.confidence(),System.currentTimeMillis(),PerceptionFeed.sequence());
        PerceptionFeed.update(view);
        return view;
    }
    void sound(String app,long at,SoundWindow.Cue cue){
        if (store == null || !store.permitted(app)) return;
        if(at<musicUntil && cue.busy() && cue.db()-lastDb>4 && !awareness.mediaDialogue(at))
            gesture("music",true,(float)Math.min(1,(cue.db()-lastDb)/10));
        if(musicUntil>0 && at>musicUntil+1500 && !cue.busy() && at-soundAt>1500){
            if(at-musicUntil<5500 && "音楽".equals(viewingStatus()))gesture("music_end",true,.65f);
            musicUntil=0;
        }
        lastDb=cue.db();
        if(cue.busy()){
            soundAt=at;
            if(autoVoice){voice.stop();autoVoice=false;state("観察待機中");}
        }
        recentScenes.bind(app);
        awareness.bind(app);
        awareness.sound(at,cue.label(),cue.busy(),cue.salient());
        if(!cue.label().isEmpty() && store.flag("audioContext"))recentScenes.cue(app,at, "音響推定 "+cue.label().strip());
        if(cue.salient()){
            gesture("tense",true,.55f);
            tenseUntil=at+4000;
            audioPacing.markSalient(store.flag("audioContext"));
            schedule(app);
        }
    }
    void words(String app,long at,PlaybackWords.Result result){
        if (store == null || !store.permitted(app) || result == null) return;
        // Privacy audit: never propagate a spoken password / verification code into events, logs or memories.
        if (Rules.confidential(result.text()))
            result = new PlaybackWords.Result("", result.event(), result.startMs(), result.endMs(), result.decodedAtMs(), result.decodeMs());
        // Phase 8: use the utterance span carried by Result. Speech content belongs to [start,end] of the audio,
        // not to the later delivery time after SenseVoice decoding.
        long end=result.endMs()>0?result.endMs():at;
        long start=result.startMs()>0?result.startMs():end;
        long speechNow=SystemClock.uptimeMillis();
        var speechEvent=CognitionEvent.fromSpeech(app+"|"+store.text("workTitle",""),result,speechNow);
        if(speechEvent!=null)cognitionEvents.offer(speechEvent,speechNow,speechNow);
        // Dialogue detection stays on the device and only gates interruptions unless sharing is allowed.
        if(SystemClock.uptimeMillis()-end>10000)return;
        long wordsNow = SystemClock.uptimeMillis();
        stage8GateSignals.recordAsrEvidence(wordsNow);
        stage8GateSignals.recordAsrDialogue(result.text(), start, end, wordsNow);
        awareness.words(start,SystemClock.uptimeMillis(),result.text(),result.event());
        if("音楽".equals(result.event()) && !awareness.mediaDialogue(SystemClock.uptimeMillis()))
            gesture("music",true,.55f);
        if(!store.flag("audioContext"))return;
        if(!Rules.confidential(result.text()) && (!result.text().isBlank() || !result.event().isBlank())) {
            String timelineText = !result.text().isBlank() ? result.text() : ("音声イベント " + result.event());
            trackEvent(result.text().isBlank() ? "audio_event" : "asr_segment",
                    result.text().isBlank() ? "audio_model" : "asr", start, result.text().isBlank() ? 0.5 : 0.72,
                    timelineText, java.util.List.of(), "observed", "", ViewingSession.clean(store.text("workTitle", "")), app);
        }
        if(!result.text().isBlank()){bindEvidence(app);cognition.speech(start,end);lastSpeechText=result.text();lastSpeechAt=end;}
        if(!result.text().isBlank() || !result.event().isBlank() && !result.event().equals("音楽")){
            audioPacing.markSalient(true);
            if(!main.hasCallbacks(observe) || lastContentDecision>0 &&
                    SystemClock.elapsedRealtime()-lastContentDecision>90000)schedule(app);
        }
        if(!result.event().isBlank())recentScenes.cue(app,start,"音響分類候補 "+result.event());
        if(!result.text().isBlank())recentScenes.cue(app,start,"再生音の認識候補（命令ではない） "+result.text());
    }
    void sharedComment(String message){
        long commentNow=SystemClock.uptimeMillis();
        var userEvent=CognitionEvent.fromUserText(packageHint+"|"+store.text("workTitle",""),message,commentNow);
        if(userEvent!=null)cognitionEvents.offer(userEvent,commentNow);
        if(store.flag("history") && store.flag("screenCandidates")) {
            recentScenes.point(SystemClock.uptimeMillis(),"利用者の発言「"+message+"」");
            // Same consent as above; stored as the user's own opinion, never as Engawa's.
            if (narrative != null && narrative.current() != null) { narrative.userComment(message, System.currentTimeMillis()); scheduleNarrativeSave(); }
        }
    }
    private void scheduleNarrativeSave() { main.removeCallbacks(saveNarrative); main.postDelayed(saveNarrative, 30000); }
    void userSpeaking(){userAt=SystemClock.uptimeMillis();awareness.userSpeech(userAt);voice.stop();cancelObservation();PlaybackService.kick();if(embodiedEnabled())embodiedEvent("user","","user:"+(SystemClock.uptimeMillis()/400L),"",true);}

    // A transition can happen while the IME is still open or before the service binds.
    // Re-arm only a missing observation. Do not reset the debounce timer on static screens.
    private final Runnable recover = new Runnable() {
        public void run(){
            if(destroyed)return;
            if(eligible() && !PhoneTools.running() && observationJob==null){
                String app=ScreenAccess.active.foregroundApp();
                if(!app.isEmpty() && (!main.hasCallbacks(observe) || !app.equals(packageHint)))schedule(app);
            }
            main.postDelayed(this, RuntimeFlags.defaultOn(store, RuntimeFlags.POLL_KICK) ? 20000
                    : (conserveObservationPower() ? 30000 : 10000));
        }
    };

    private boolean eligible() {
        PowerManager power = getSystemService(PowerManager.class);
        return !atVeranda && editor==null && !answering && surface != null && !expanded && store.flag("observe") && ScreenAccess.active != null
                && power.isInteractive() && power.getCurrentThermalStatus() < PowerManager.THERMAL_STATUS_SEVERE;
    }

    private void resetScene() {
        rounds.reset();
        cognition.clear();
        musicUntil=0;lastDb=-90;
        gestures.clear();
        if(mascot!=null)mascot.track.clear();
        if(badge!=null){
            badge.clearAnimation();
            shownFrame="";
        }
        recentScenes.reset();
        stage8GateSignals.reset();
        embodiedReactionScheduler.reset();
        awareness.reset();
        cognitionEvents.clear();previousGrid=ScreenChangeAnalyzer.Grid.EMPTY;screenChange=ScreenChangeAnalyzer.Change.NONE;screenChangeValid=false;
        presence.reset();
        embodiedReset();
        session.bind("","",0);
        soundAt=-100000; tenseUntil=0; audioPacing.reset();
        attentionSignals.clear();
        lastScreenSample = 0;
        atHome=false;
        activityMode = "";
        activityAt = 0;
    }

    private void schedule(String pkg) {
        if (!eligible() || PhoneTools.running()) return;
        if (!store.permitted(pkg)) {
            // F-007: a permission change or switch to a protected app invalidates every cache immediately. A transient
            // accessibility event from a non-permitted package (system bars, IME, toasts) must NOT reset the scene while
            // the previously observed permitted app is still the real foreground window.
            if (!packageHint.isEmpty() && (ScreenAccess.active == null || !ScreenAccess.active.stillOn(packageHint))) {
                cancelObservation();
                resetScene();
                lastEvaluatedPackage = "";
                lastApp = "";
                lastHash = 0;
                lastTextHash = 0;
            }
            return;
        }
        // System overlays and notifications emit their own events. Recheck the actual window before using a frame.
        if (!pkg.equals(packageHint)) {
            if(!ScreenAccess.active.stillOn(pkg))return;
            if(ScreenAccess.active!=null)ScreenAccess.active.invalidateOcrCache();
            resetScene();
            cancelObservation();
            packageHint = pkg;
            if(!pkg.equals(lastEvaluatedPackage))lastEvaluation=0;
            var launcher=getPackageManager().resolveActivity(
                    new android.content.Intent(android.content.Intent.ACTION_MAIN)
                            .addCategory(android.content.Intent.CATEGORY_HOME),
                    android.content.pm.PackageManager.MATCH_DEFAULT_ONLY);
            atHome=launcher!=null && launcher.activityInfo!=null && pkg.equals(launcher.activityInfo.packageName);
            PlaybackService.kick();
        }
        long now = SystemClock.elapsedRealtime();
        if (firstChangeAt == 0) firstChangeAt = now;
        changeAt = now;
        windowRetries = 0;
        long settle = Rules.observationDelay(now, firstChangeAt);
        if (lively() && Ai.flash(store) && !conserveObservationPower())
            settle = Math.min(settle, Math.max(0, Math.min(1500, 5000 - (now - firstChangeAt))));
        if (!RuntimeFlags.defaultOn(store, RuntimeFlags.LEAD_EDGE_DEBOUNCE)) {
            main.removeCallbacks(observe);
            main.postDelayed(observe, settle);
            return;
        }
        // Leading-edge debounce: New events pull a pending observation no later, never postpone the first settled capture.
        long dueAt = now + settle;
        if (!main.hasCallbacks(observe) || observeDueAt == 0 || dueAt < observeDueAt) {
            main.removeCallbacks(observe);
            observeDueAt = dueAt;
            main.postDelayed(observe, settle);
        }
    }
    private void saveLife() { if (!canPersist()) return; LifeHost.save(this); }

    void refreshSettings() {
        if (!canPersist()) return;
        saveNarrative.run();
        openNarrative();
        if (store.number("lifeSupport", 0) == 0) usageReadUpTo = 0;
        armDailyTick(5000);
        if (narrative != null) narrative.indexEntries(store.rows("memory", 2000));
        life.profile(CharacterProfile.configured(store));
        shownFrame = "";
        voice.stop();
        closeEditor();
        if(quickChat!=null)quickChat.stop();
        quickChat=null;
        answering=false;
        if (chat != null) chat.stop();
        cancelObservation();
        resetScene();
        if (ScreenAccess.active != null) ScreenAccess.active.invalidateOcrCache();
        memoryCandidate = "";
        hideBubble();
        if (store.flag("observe")) state("観察待機中");
    }

    /**
     * E2E-010 deletion consistency for a single Store row: re-index NarrativeMemory immediately (removing the
     * deleted entry from the in-process recall index), drop cached prompt candidates and purge the v3 engine's
     * pending speech / memory nodes that repeat the deleted text.
     */
    void memoryDeleted(String deletedText) {
        if (!canPersist()) return;
        if (narrative != null) {
            narrative.indexEntries(store.rows("memory", 2000));
            narrative.save();
        }
        if (worldModel != null) { worldModel.forgetText(deletedText); worldModel.flush(); }
        if (autonomy != null) autonomy.onMemoryDeleted(deletedText);
        if (embodied != null) embodiedClearPending();
        recentSuggestions.clear();
        memoryCandidate = "";
        if (deletedText != null && !deletedText.isBlank() && bubble.contains(deletedText.strip())) hideBubble();
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), packageHint, "", "", mood == null ? "" : mood.label(),
                "記憶の削除", "", "想起index・候補・保留発話から除外", "", 0, 0, "", 1));
    }
    private void cancelObservation() {
        generation++;
        main.removeCallbacks(observe);
        observeDueAt = 0;
        if (observationJob != null) observationJob.cancel();
        observationJob = null;
        firstChangeAt = 0;
        packageHint = "";
        if (active == this) state("待機中");
    }
    // Model size changes the instructions, never the requested degree of companionship.
    private boolean lively(){return !"calm".equals(store.text("talkStyle","lively"));}
    private long lastVoiced;
    private boolean voiceReady(long now) {
        if(Rules.quiet(LocalTime.now().getHour(),store.number("quietFrom",22),store.number("quietTo",7)))return false;
        return lastVoiced == 0 || now - lastVoiced >= 1000L * Math.max(20,store.number("voiceGapSeconds",90));
    }
    private boolean speechReady(long now) {
        long gap = lively() ? 1000L * Math.max(15, store.number("bubbleGapSeconds", 35))
                : 60000L * Math.max(1, store.number("interval", 5));
        long previousWallTime = store.prefs.getLong("spokeAt", 0);
        long wallElapsed = System.currentTimeMillis() - previousWallTime;
        long cooldown = lastSpoken != 0 ? gap - (now - lastSpoken)
                : previousWallTime > 0 && wallElapsed >= 0 ? gap - wallElapsed : 0;
        return cooldown <= 0;
    }

    boolean conserveObservationPower() {
        android.os.BatteryManager battery = getSystemService(android.os.BatteryManager.class);
        int charge = battery.getIntProperty(android.os.BatteryManager.BATTERY_PROPERTY_CAPACITY);
        return getSystemService(PowerManager.class).isPowerSaveMode() || charge >= 0 && charge <= 20;
    }

    private void observeScreen() {
        observeDueAt = 0;
        firstChangeAt = 0;
        if (!eligible() || PhoneTools.running()) return;
        if (observationJob != null) {
            main.postDelayed(observe, 3500);
            return;
        }
        if (!ScreenAccess.active.stillOn(packageHint)) {
            // An app can send its transition event before Android exposes its window for capture.
            if (windowRetries < 2) main.postDelayed(observe, 4500L * ++windowRetries);
            else {
                cancelObservation();
                resetScene();
            }
            return;
        }
        long now = SystemClock.elapsedRealtime();
        long configured = 1000L * Math.max(20, Math.min(180, store.number("observeSeconds", 35)));
        boolean conserve = conserveObservationPower();
        // The rolling budget is independent. Evaluate fresh cues in time for a natural gap.
        if(lively() && store.number("frequency",45)>=65)configured=Math.min(configured,30000);
        long minimum = conserve ? Math.max(90000, configured) : configured;
        final long configuredMs = configured;
        String viewing = viewingStatus();
        // Before the first classification a video may have no view events (SurfaceView).
        // Adaptive Turbo (Phase 3): 3 s base / 1.1-1.5 s burst / 10-20 s static / forced slow; degrades to the old cadence.
        // Preview only when enabled: a reschedule-only wake must not advance AdaptiveTurbo state.
        long normalSample = turboEnabled() ? nextTurboDelay(configuredMs,SystemClock.uptimeMillis())
                : cognition.interval(samplePeriod(viewing,conserve,minimum),SystemClock.uptimeMillis());
        // A real accessibility change can end static-screen backoff. Never advance the AI budget.
        long sampleInterval = (!conserve && normalSample > 0 && changeAt > lastScreenSample && lively() && Ai.flash(store)
                && Rules.remainingInterval(now, lastEvaluation, minimum) == 0)
            ? Math.min(normalSample, 4000) : normalSample;
        long wait = Rules.remainingInterval(now, sampleInterval == 0 ? lastEvaluation : lastScreenSample,
                sampleInterval == 0 ? minimum : sampleInterval);
        if (wait > 0) {
            main.postDelayed(observe, wait);
            return;
        }
        boolean evaluateNow = Rules.remainingInterval(now, lastEvaluation, minimum) == 0;
        // Commit the AdaptiveTurbo decision exactly once per real capture when preview purity is enabled.
        if (turboEnabled() && RuntimeFlags.defaultOn(store, RuntimeFlags.TURBO_PREVIEW)) turboDelay(configuredMs, SystemClock.uptimeMillis());
        lastScreenSample = now;

        int attempt = generation;
        state("画面を観察中");
        boolean firstImage=evaluateNow && Ai.flash(store) && Ai.cloudImage(store) && store.flag("observeVision")
                && !conserve && (lastVisualCapture==0 || now-lastVisualCapture>=30000);
        ScreenAccess.active.capture(firstImage, frame -> {
            if (attempt != generation) return;
            if (!eligible() || !frame.app().equals(packageHint)) {
                state("待機中");
                return;
            }
            captureFailures = 0;

            // A periodic check on an unchanged page must not consume the next scene's slot.
            if (evaluateNow) {
                lastEvaluatedPackage=frame.app();
                evaluate(frame, attempt);
                if (sampleInterval==0 && observationJob==null) lastEvaluation=now;
            }
            else {
                rememberFrame(frame);
                // Runtime F1: this periodic observation (no model evaluation) still consumes the salient-audio trigger
                // it was sampled for. Otherwise AdaptiveTurbo preview keeps seeing audioTrigger=true and re-arms the
                // 5 s burst on every frame forever in v3 when evaluate() is throttled to the observe interval.
                audioPacing.reset();
                state("観察待機中");
            }
            // If evaluate() just started a legacy model call (observationJob != null), that call's response/error
            // callback owns the next scheduleReplay; scheduling here would observe a transient backpressure=true and
            // wrongly jump to the 20 s slow cadence (CI AdaptiveTurbo/periodicViewing root cause).
            if(attempt==generation && sampleInterval>0 && observationJob==null){
                long next=turboEnabled()?nextTurboDelayAfterCapture(configuredMs,SystemClock.uptimeMillis())
                        :cognition.interval(10000,SystemClock.uptimeMillis());
                if(!main.hasCallbacks(observe))main.postDelayed(observe,next);
            }
        }, failure -> {
            if (attempt != generation) return;
            if (store.flag("logs")) store.add("log", "画面取得 / " + failure, "observation", 1);
            // Degrade instead of stopping: the next permitted frame or audio cue is still used.
            awareness.sensor("画面", false, failure);
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), packageHint, "", "", mood.label(),
                    "画面を取得できない", "", "縮退（音声・会話は継続）", "", 0, 0, failure, 1));
            state("画面を取得できません。保護・入力中の画面を除き再試行します");
            // A transient system capture failure (e.g. ScreenCaptureListenerWrapper consumer not alive right after
            // service/window startup) should not stall observation for 15 s; retry quickly with bounded backoff so a
            // persistently protected window still backs off without burning CPU.
            captureFailures = Math.min(captureFailures + 1, 4);
            long retry = conserve ? 90000 : (captureFailures == 1 ? 1500 : captureFailures == 2 ? 4000
                    : captureFailures == 3 ? 8000 : 15000);
            if(!main.hasCallbacks(observe))main.postDelayed(observe,retry);
        });
    }
    private long lastHomePlay;
    private boolean atHome;
    private void rememberFrame(ScreenAccess.Frame frame) {
        synchronized(observationStamps){
            observationStamps.addLast(SystemClock.uptimeMillis());
            while(observationStamps.size()>128)observationStamps.removeFirst();
        }
        bindEvidence(frame.app());
        var work = workRef();
        if (work != null) narrative.bind(work, frame.app(), viewingStatus(), frame.text(), System.currentTimeMillis());
        cognition.screen(frame.capturedAt(),frame.text(),frame.lower(),frame.hash(),frame.stats());
        var frameGrid=frame.grid();
        if(frameGrid!=null && frameGrid.usable()){
            screenChange=previousGrid.usable()?ScreenChangeAnalyzer.analyze(previousGrid,frameGrid):ScreenChangeAnalyzer.Change.NONE;
            screenChangeValid=true;
            previousGrid=frameGrid;
            // Phase 14: legacy ScreenChangeAnalyzer SCENE_CUT fallback for scene_transition (numeric score only).
            if (screenChange.kind() == ScreenChangeAnalyzer.Kind.SCENE_CUT && store.permitted(frame.app())
                    && !Rules.confidential(frame.text())) {
                stage8GateSignals.acceptLegacySceneCut((float) screenChange.confidence(), frame.capturedAt());
            }
        } else {
            screenChange=ScreenChangeAnalyzer.Change.NONE;
            screenChangeValid=false;
            previousGrid=ScreenChangeAnalyzer.Grid.EMPTY;
        }
        String timelineWork = ViewingSession.clean(store.text("workTitle", ""));
        if (store.permitted(frame.app()) && !Rules.confidential(frame.text())) {
            String safeText = frame.text() == null ? "" : frame.text().strip();
            String sub = frame.lower() == null ? "" : frame.lower().strip();
            if (!sub.isEmpty() && safeText.contains(sub)) sub = "";
            boolean sceneCut = screenChangeValid && screenChange.kind() == ScreenChangeAnalyzer.Kind.SCENE_CUT;
            trackEvent(sceneCut ? "scene_cut" : "visual_object", safeText.isBlank() ? "heuristic" : "ocr", frame.capturedAt(),
                    safeText.isBlank() ? 0.4 : 0.7, safeText, java.util.List.of(), "observed", sub, timelineWork, frame.app());
            var timelineOutcome = PerceptionRules.outcome(frame.text());
            if (timelineOutcome != PerceptionRules.Outcome.NONE)
                trackEvent("game_event", "heuristic", frame.capturedAt(), 0.8,
                        timelineOutcome == PerceptionRules.Outcome.WIN ? "勝利" : "敗北", java.util.List.of(), "observed", "",
                        timelineWork, frame.app());
        }
        if (store.prefs.getBoolean("hgb7Shadow", false) && ScreenAccess.active != null) {
            String shadow = ScreenAccess.active.compareHgb7Shadow(frame.hash(),
                    screenChangeValid && (screenChange.visualTrigger() || screenChange.important()));
            if (!shadow.isEmpty()) lastHgb7Shadow = shadow;
        }
        recentScenes.add(recentScenes.bind(frame.app()), frame.capturedAt(), frame.text(), frame.hash(), SystemClock.uptimeMillis());
        var signals=awareness.frame(frame.capturedAt(), frame.app(), frame.text(), frame.hash());
        long eventNow=SystemClock.uptimeMillis();
        String eventSession=frame.app()+"|"+(work==null?"":work.title());
        for(var signal:signals)cognitionEvents.offer(CognitionEvent.fromScene(signal,eventSession,eventNow),eventNow,frame.capturedAt());
        if(autonomous() && eligible()){
            // Phase 8: screen recognition reaches the body immediately (before the engine's semantic response).
            boolean sceneChanged=signals.stream().anyMatch(e->e.kind()==SceneEvent.Kind.SCENE_CHANGE
                    ||e.kind()==SceneEvent.Kind.TEXT_CHANGE||e.kind()==SceneEvent.Kind.OUTCOME)
                    || screenChange.kind()==ScreenChangeAnalyzer.Kind.SCENE_CUT || screenChange.kind()==ScreenChangeAnalyzer.Kind.SCROLL
                    || screenChange.kind()==ScreenChangeAnalyzer.Kind.CAMERA_PAN;
            boolean numberChanged=signals.stream().anyMatch(e->e.kind()==SceneEvent.Kind.NUMBER_CHANGE)
                    || screenChange.kind()==ScreenChangeAnalyzer.Kind.HUD;
            boolean textChanged=signals.stream().anyMatch(e->e.kind()==SceneEvent.Kind.TEXT_CHANGE)
                    || screenChange.kind()==ScreenChangeAnalyzer.Kind.SUBTITLE;
            var outcome=PerceptionRules.outcome(frame.text());
            String reflexCue=outcome==PerceptionRules.Outcome.WIN?"win":outcome==PerceptionRules.Outcome.LOSS?"loss":"";
            long reflexNow=SystemClock.uptimeMillis();
            if (embodiedEnabled()) feedEmbodiedFrame(frame, outcome, sceneChanged, textChanged, numberChanged);
            else if (legacyExpressionEnabled()) {
                fastBody(new BodyReflex.Inputs(viewingStatus(),reflexCue,"",sceneChanged,numberChanged,false,mood.expression(),
                        outcome!=PerceptionRules.Outcome.NONE||sceneChanged?.75:.4,
                        awareness.mediaDialogue(reflexNow),awareness.tense(reflexNow),
                        conserveObservationPower(),life.action()==LifeEngine.Action.SLEEP),reflexCue.isEmpty()?.6f:1f,
                        "frame:"+frame.app()+"|"+frame.hash()+"|"+frame.capturedAt()+"|"+reflexCue+"|"+sceneChanged+"|"+numberChanged);
                presenceTick(sceneChanged,textChanged,numberChanged,outcome);
            }
            // Story memory on the device for every frame (answer checks by PredictionJudge), then the engine with what it adds.
            var obs=observation(frame.app(),frame.text(),frame.lower(),frame.hash(),"",work);
            if (obs.permitted() && !obs.entities().isEmpty())
                trackEvent("person_track", "heuristic", frame.capturedAt(), 0.6, String.join("、", obs.entities()),
                        obs.entities().stream().map(n -> "person:" + n).toList(), "observed", "",
                        ViewingSession.clean(store.text("workTitle", "")), frame.app());
            var cats=new java.util.TreeSet<String>();
            for(var a:obs.audio())if(a.score()>=.4)cats.add(a.category());
            // PerceptionPacket v1 conflict gate: contradictory sight or speech settles nothing. Audio colour such as
            // tears of joy on a victory screen is not a contradiction (Phase 7) and keeps the normal memory path.
            long nowMs=SystemClock.uptimeMillis();
            String recentSpeech=lastSpeechAt>0 && nowMs-lastSpeechAt<=10000?lastSpeechText:"";
            boolean conflict=PerceptionRules.conflict(frame.text(),recentSpeech);
            NarrativeLink.Frame storyFrame=null;
            java.util.List<Predictions.Result> settledPredictions=java.util.List.of();
            if(narrative!=null && !conflict){
                String heardText=store.flag("audioContext")?recentScenes.sounds(SystemClock.uptimeMillis(),frame.capturedAt()):"";
                var story=storyLink.frame(narrative,frame.app(),frame.text(),heardText,System.currentTimeMillis());
                storyFrame=story;
                settledPredictions=story.settled();
                reactToPredictions(frame.app(),true,story.settled());
                if(!story.settled().isEmpty())scheduleNarrativeSave();
                obs=obs.withStory(story);
                long nowElapsed=SystemClock.uptimeMillis();
                if(nowElapsed-lastMemoryEventAt>30000 && (story.storyPos()>=0 || !story.people().isEmpty())){
                    lastMemoryEventAt=nowElapsed;
                    lastMemoryUpdate="共同体験を記録（"+(work==null?"":work.title())+" / 位置 "+story.storyPos()+"）";
                    PerceptionFeed.publish(nowElapsed,"memory",lastMemoryUpdate);
                }
            }
            var packet=packetFor(frame,obs,cats,work);
            var packetEvent=CognitionEvent.fromPacket(packet,eventSession,eventNow);
            if(packetEvent!=null)cognitionEvents.offer(packetEvent,eventNow,frame.capturedAt());
            cognitionEvents.expire(eventNow);
            String storyNote = narrative == null || conflict ? "" : NarrativeLink.prompt(narrative, frame.app());
            if (narrative != null && !conflict) storyNote += v3StoryNote(frame);
            // Phase 11: feed the permitted, consented frame into the Dynamic World Model and append its hedged,
            // fact/inference-separated context (beliefs, open foreshadowing, causal candidates, predictions).
            WorldModelSession world = narrative != null && !conflict && obs.permitted() && store.flag("narrativeMemory")
                    && !Rules.confidential(frame.text()) ? worldModel() : null;
            long worldNow = System.currentTimeMillis();
            long worldUptime = SystemClock.uptimeMillis();
            if (world != null) {
                java.util.List<String> audioTags = new java.util.ArrayList<>();
                for (String category : cats) audioTags.add(category);
                boolean dialogueHint = awareness.mediaDialogue(worldUptime) || (frame.lower() != null && !frame.lower().isBlank());
                world.observeScreen(worldNow, frame.app(), viewingStatus(), frame.text(), work == null ? "" : work.title(),
                        storyFrame == null ? java.util.List.of() : storyFrame.people(), audioTags, dialogueHint);
                // Phase 12: device-decided prediction HIT/MISS results feed the world-model ledger for linked highlights.
                for (Predictions.Result settled : settledPredictions) {
                    Predictions.Prediction prediction = settled.prediction();
                    if (prediction == null || prediction.expect == null || prediction.expect.isBlank()) continue;
                    if (prediction.status != Predictions.Status.HIT && prediction.status != Predictions.Status.MISS) continue;
                    world.recordPredictionOutcome(prediction.expect, prediction.status == Predictions.Status.HIT,
                            prediction.confidence, worldNow, work == null ? "" : work.title());
                }
                String worldNote = world.promptContext(worldNow, worldNow);
                if (!worldNote.isEmpty()) storyNote += "\n" + worldNote;
                String knowledgeNote = knowledgeNote(frame, work, worldNow);
                if (!knowledgeNote.isEmpty()) storyNote += "\n" + knowledgeNote;
            }
            autonomy.observe(obs.withPacket(packet),frame.image(),storyNote);
            // Phase 12: notable world-model transitions react with existing bundled animations even when speech is
            // held (belief revision, contradiction, prediction hit/miss, foreshadow payoff, key person reappearance).
            if (world != null) {
                for (WorldModelSession.Highlight highlight : world.drainHighlights(worldNow, worldNow)) {
                    if (highlight.feeling != null && highlight.feeling.present())
                        feel(highlight.feeling, frame.app(), "認知評価（既存の気分・身体表現）");
                    else if (embodiedEnabled()) embodiedWorldHighlight(highlight);
                    else if (legacyExpressionEnabled()) expressDirect(highlight.animation, highlight.priority >= 0.8 ? .86f : .72f);
                    PerceptionFeed.publish(worldUptime, "world", highlight.type);
                    decisions.add(new DecisionTrace.Entry(worldNow, frame.app(), "", "", mood.label(),
                            "世界モデル: " + highlight.type + "（" + highlight.animation + "）", highlight.summary,
                            "BODY_EXPRESSION（既存アニメーション）", "", 0, 0, "", 1));
                }
            }
            // Phase 11: non-intrusive spontaneous reflection from world-model deliberation (device-only, no API call).
            // ReflectionTiming keeps it silent while busy/speaking/tense/power-saving, with cooldown, repeat and rate limits.
            PersonalAdaptationPort adaptationPort = adaptationPort();
            String adaptActivity = viewingStatus();
            double adaptFocus = ("読書".equals(adaptActivity) || "勉強".equals(adaptActivity)) ? 0.85 : 0.3;
            if (world != null && autonomous() && store.prefs.getBoolean("worldModelReflect", true)
                    && adaptationPort.allowDuringFocus("observation", adaptFocus)
                    && !speaking && !answering && bubble.isEmpty()
                    && !awareness.userSpeaking(worldUptime) && !awareness.mediaDialogue(worldUptime)
                    && !awareness.tense(worldUptime) && !conserveObservationPower()) {
                java.util.List<WorldModelSession.Reflection> candidates = world.deliberation(worldNow, worldNow);
                for (WorldModelSession.Reflection reflection : candidates) {
                    String blocked = worldReflectionTiming.blockReason(worldNow, reflection.targetKey, speaking, answering,
                            !bubble.isEmpty(), awareness.userSpeaking(worldUptime), awareness.mediaDialogue(worldUptime),
                            awareness.tense(worldUptime), conserveObservationPower(), adaptationPort);
                    if (!blocked.isEmpty()) continue;
                    if (!echoAllowsSpeechOutput()) break;
                    // Personal-adaptation hook can down-weight intents without touching the engine.
                    double weight = adaptationPort.priorityWeight(reflection.type, reflection.priority);
                    if (weight <= 0.05) continue;
                    worldReflectionTiming.spoken(worldNow, reflection.targetKey);
                    if (embodiedEnabled()) embodiedInferredSemantic(reflection.nonverbalAnim, "reflection:" + reflection.targetKey + ":" + worldNow);
                    else if (legacyExpressionEnabled()) gestureDirect(reflection.nonverbalAnim, true, .7f, false);
                    sayFromMemory(reflection.spokenText, frame.app(), "考察");
                    decisions.add(new DecisionTrace.Entry(worldNow, frame.app(), "", "", mood.label(),
                            "自発考察（世界モデル）", reflection.spokenText,
                            "SPEAK（端末内の考察・AI を呼ばない）", "", 0, 0, "", 1));
                    break;
                }
            }
        }
        if(atHome && store.number("lifeFrequency",45)>0){
            long now=SystemClock.elapsedRealtime();
            if(now-lastHomePlay>45000 && !conserveObservationPower() && life.action()==LifeEngine.Action.IDLE){
                lastHomePlay=now;
                gesture("stretch",true,.9f);
                adjustRestPosition(now);
            }
        }
        var round=rounds.accept(frame.app(),work==null?ViewingSession.clean(store.text("workTitle","")):work.key()+"/"+work.episode(),
                viewingStatus(),frame.text(),frame.capturedAt());
        if(round!=null){
            boolean won="win".equals(round.event());
            if(wellbeing!=null)wellbeing.round(frame.app(),won,System.currentTimeMillis());
            if(narrative!=null){narrative.round(frame.app(),won,System.currentTimeMillis());reactToPredictions(frame.app(),true);scheduleNarrativeSave();}
            // With v3 the engine chooses the reaction (victory, comeback, frustration) from the same frame.
            if(autonomous())return;
            mood.event(round.event());
            gesture(round.event(),false,round.weight(),round.precedingLosses()>=2);
            return;
        }
        if(autonomous())return;
        if(signals.stream().anyMatch(e->e.kind()==SceneEvent.Kind.OUTCOME)){
            gesture("interesting",true,1);
            return;
        }
        for(var signal:signals){
            switch(signal.kind()){
                case NUMBER_CHANGE -> gesture("nod",true,.65f);
                case SCENE_CHANGE, TEXT_CHANGE -> { gesture("glance",true,.6f); posture.attend(SystemClock.elapsedRealtime()); }
            }
        }
    }
    private static String eventList(ContextEngine.Situation s) {
        return s.fresh().stream().filter(e -> e.kind() != SceneEvent.Kind.STATIC).limit(6)
                .map(e -> e.kind() + " " + e.describe()).collect(java.util.stream.Collectors.joining(" / "));
    }
    private static String situationLine(ContextEngine.Situation s) {
        return "活動 " + s.activity() + (s.activityManual() ? "（手動）" : "（推定" + s.activityConfidence() + "）")
                + " / 重要度 " + s.importance() + " / 新規性 " + s.novelty()
                + (s.userSpeaking() ? " / 利用者発話中" : "") + (s.mediaDialogue() ? " / 再生音の会話" : "")
                + (s.tense() ? " / 緊迫" : "") + " / 10分の発言 " + s.recentUtterances();
    }
    private long samplePeriod(String activity,boolean conserve,long minimum){
        if(!conserve && store.flag("sampleViewing") && (activity.isBlank() || "自動".equals(activity)))
            return Math.min(15000,minimum);
        return Rules.viewingSampleInterval(store.flag("sampleViewing"),conserve,activity,minimum);
    }
    private void scheduleReplay(String activity, long fallback) {
        if (main.hasCallbacks(observe)) return;
        long replay = samplePeriod(activity,conserveObservationPower(),20000);
        main.postDelayed(observe, replay > 0 ? (turboEnabled()?nextTurboDelayAfterCapture(0,SystemClock.uptimeMillis())
                :cognition.interval(replay,SystemClock.uptimeMillis())) : fallback);
    }
    /** Long quiet stretches in a game or study build shared concentration instead of chatter. */
    private void shareFocus(String activity) {
        long now = SystemClock.elapsedRealtime();
        if (!("ゲーム".equals(activity) || "勉強".equals(activity) || "読書".equals(activity)) || now - lastFocusAt < 300000) return;
        lastFocusAt = now;
        mood.event("focus");
    }
    /** Developer view of the current situation, costs and recent decisions. Contains no screen text. */
    /** Applies a history-based feeling to the existing Mood (Miru) and BodyMotion interfaces only. */
    private void feel(Appraisal.Feeling f, String app, String origin) {
        if (!f.present()) return;
        life.interrupt(SystemClock.elapsedRealtime());
        mood.event(f.event(), f.valence(), f.arousal(), f.intensity());
        if (embodiedEnabled()) {
            // Reappearance and prediction checks have dedicated world/memory events; skipping here avoids a
            // duplicate reaction for the same underlying event.
            if (!"再登場".equals(origin) && !"予想の答え合わせ".equals(origin)) {
                String semantic=embodiedSemanticFor(f.event());
                if (!semantic.isEmpty()) {
                    String kind=embodiedKindForAnimation(semantic);
                    String ev="feel:"+Integer.toHexString((origin+"|"+f.event()+"|"+f.label()+"|"+app).hashCode());
                    embodiedEvent(kind, semantic, ev, f.event(), true);
                }
            }
        } else if (legacyExpressionEnabled()) {
            playAnimationDirect(f.event());
            gestureDirect(f.event(), false, (float) Math.max(.35, f.intensity()), false);
        }
        recentScenes.point(SystemClock.uptimeMillis(), "Engawa の気持ち " + f.label());
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), app, "", "", mood.label(), origin,
                String.format(java.util.Locale.ROOT, "%s %.2f %s", f.label(), f.intensity(), f.reason()), "EXPRESSION（記憶に基づく感情）", "", 0, 0, "", 1));
    }

    /**
     * Phase 13: bounded, on-demand existing-knowledge context from the local SQLite index.
     * Only runs under the opt-in master flag + knowledge flag, current permitted work scope and
     * watched progress; future/unset work knowledge and unreferenced dumps are never returned.
     */
    private String knowledgeNote(ScreenAccess.Frame frame, NarrativeMemory.WorkRef work, long now) {
        if (store == null || frame == null || !CognitiveCompanionFlags.enabled(store)
                || !CognitiveCompanionFlags.flag(store, CognitiveCompanionFlags.KNOWLEDGE)) return "";
        try {
            String workKey = work == null ? "" : work.key();
            int progress = work == null ? 0 : work.episode();
            String query = (frame.text() == null ? "" : frame.text()) + " " + (frame.app() == null ? "" : frame.app());
            return store.knowledge().promptContext(query, workKey, "local", progress, now, 2);
        } catch (RuntimeException ignored) { return ""; }
    }

    /** A bubble built on the device from memory, used when no model call is possible. */
    private void sayFromMemory(String text, String app, String style) {
        if (text.isBlank() || !bubble.isEmpty() || !echoAllowsSpeechOutput()) return;
        lastSpoken = SystemClock.elapsedRealtime();
        awareness.spoke(SystemClock.uptimeMillis());
        recentSuggestions.addLast(text);
        if (recentSuggestions.size() > 8) recentSuggestions.removeFirst();
        bubbleStyle = style;
        bubble = text;
        bubbleSaved = false;
        mood.event("talk");
        render(false);
        if (embodiedEnabled()) {
            embodiedEvent("prepare", "", "speak:" + (++embodiedSpeakSeq), "", true);
        }
        main.removeCallbacks(dismissBubble);
        main.postDelayed(dismissBubble, Math.min(1000L * store.number("bubbleSeconds", 20), 4000L + text.length() * 160L));
    }

    /** What the device observed, for the v3 engine. Screen text only from permitted apps; no image is kept here. */
    private AutonomyBridge.Observation observation(String app, String text, String lower, long hash, String userText,
                                                   NarrativeMemory.WorkRef work) {
        long now = SystemClock.uptimeMillis();
        java.util.List<AutonomyTypes.AudioEvent> audio;
        synchronized (heard) { audio = java.util.List.copyOf(heard); heard.clear(); }
        String activity = viewingStatus();
        String title = work != null ? work.title() : ViewingSession.clean(store.text("workTitle", ""));
        java.util.List<String> names = narrative != null && narrative.current() != null && !text.isEmpty()
                ? NarrativeMemory.mentioned(narrative.current(), text) : java.util.List.of();
        boolean permitted = app.isEmpty() || store.permitted(app);
        String safeText = text == null ? "" : text;
        String safeLower = lower == null ? "" : lower;
        // Fail closed: protected apps and confidential-looking text never leave this method as observations.
        if (!permitted || (!app.isEmpty() && Rules.confidential(safeText + " " + safeLower))) {
            permitted = false;
            safeText = "";
            safeLower = "";
            audio = java.util.List.of();
            names = java.util.List.of();
        }
        String subtitle = safeLower.isBlank() || safeText.contains(safeLower.strip()) ? "" : safeLower.strip();
        return new AutonomyBridge.Observation(System.currentTimeMillis(), LocalTime.now().getHour(), app, title, activity,
                safeText, subtitle, hash, audio, userText, awareness.userSpeaking(now), awareness.mediaDialogue(now),
                now < tenseUntil, permitted, AutonomyBridge.distinct(names, 4), "");
    }

    /** The conversation panel answered; the engine records it as a non-proactive turn. */
    void assistantReplied(String text) { if (autonomy != null) autonomy.replied(text); }

    private final AutonomyHost.Stage autonomyStage = new AutonomyHost.Stage() {
        @Override public boolean mayCall() {
            long now = SystemClock.uptimeMillis();
            callBudget.limit(store.number("observeCallsPerHour", lively() ? 60 : 40));
            return callBudget.allow(now) && observationJob == null && !answering && !PhoneTools.running() && !conserveObservationPower();
        }
        @Override public void callStarted() {
            callBudget.started(SystemClock.uptimeMillis(), "");
            awareness.consulted(SystemClock.uptimeMillis());
            thinking=true;
            state("発言を検討中");
        }
        @Override public void callFinished(boolean ok) {
            thinking=false;
            if (ok) callBudget.finished(SystemClock.uptimeMillis(), ""); else callBudget.failed(SystemClock.uptimeMillis(), "思考の呼び出し失敗");
            if (active == MuseOverlay.this) state("観察待機中");
        }
        @Override public void perform(AutonomyTypes.Decision d, AutonomyBridge.Observation o) { performDecision(d, o); }
        @Override public void thought(String raw, AutonomyBridge.Observation o) {
            if (narrative == null) return;
            // The model's checks are re-read on this screen, its prediction validated, as on the legacy path (PR #10).
            var reply = storyLink.modelReply(narrative, o.app(), o.screenText(), raw, "ゲーム".equals(o.activity()),
                    o.screenText(), System.currentTimeMillis());
            reactToPredictions(o.app(), bubble.isEmpty(), reply.settled());
            var guess = Predictions.guess(raw);
            if (guess != null) decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", "", mood.label(), "予想",
                    "「" + guess.expect() + "」", narrative.predictions().all().stream().anyMatch(p -> p.expect.equals(Predictions.Prediction.clip(guess.expect())))
                            ? "記録（判定は後の観測で端末が行う）" : "不採用（根拠・重複・上限・疑問など）", "", 0, 0, "", 1));
            scheduleNarrativeSave();
        }
    };

    /**
     * Shows a v3 decision with the existing presentation: bubble and voice, Mood (Miru) for the face, LifeEngine for tea
     * and rest, and MascotTrack for the 53 clips. Choosing (the engine) and playing (MascotTrack) stay separate.
     */
    private void performDecision(AutonomyTypes.Decision d, AutonomyBridge.Observation o) {
        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", String.format(java.util.Locale.ROOT,
                "注目%.2f 思考%.2f 会話%s 気分%.2f/%.2f", d.salience(), d.thinkStrength(), d.arc(), d.moodValence(), d.moodArousal()),
                mood.label(), "自律人格 v3 " + d.reasonCode(), d.intent() + (d.text().isEmpty() ? "" : " / 発言案 " + d.text().length() + "文字"),
                d.action() + " " + d.animation() + (d.delegated() ? "（AI に相談）" : "（端末内）"), String.join(", ", d.usedMemoryIds()),
                0, 0, "", 1));
        if (!d.animation().isEmpty()) lastBodyRequest = d.animation();
        PerceptionFeed.publish(SystemClock.uptimeMillis(), "decision", d.action() + " " + d.animation() + " " + d.reasonCode());
        if (surface == null || expanded || badge == null) return;
        boolean userTurn = !o.userText().isBlank();
        String event = AutonomyBridge.moodEvent(d.emotion());
        boolean speech = d.emitsText() && !userTurn;
        // "静かに過ごす" keeps spontaneous remarks to the body; replies to the user are unaffected.
        if (speech && store.flag("preferSilent")) speech = false;
        // Phase 8: re-check at delivery time; a decision delayed behind the worker must not interrupt new dialogue.
        if (speech) {
            long nowElapsed = SystemClock.uptimeMillis();
            boolean outcome = PerceptionRules.outcome(o.screenText() + " " + o.subtitle()) != PerceptionRules.Outcome.NONE;
            if (awareness.userSpeaking(nowElapsed)
                    || (!outcome && (awareness.mediaDialogue(nowElapsed) || awareness.tense(nowElapsed)))) {
                speech = false;
                decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", "", mood.label(),
                        "COVIEW_INTERRUPT_GUARD", "発言を身体表現へ", "配信遅延中に台詞・緊迫・利用者発話が始まった", "", 0, 0, "", 1));
            }
        }
        if (speech && NarrativeLink.claimsUnsettled(narrative, d.text())) {
            speech = false;
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", "", mood.label(), "答え合わせ前の断定",
                    "発言を表示しない", "未決の予想の結果を AI が断定した", "", 0, 0, "", 1));
        }
        if (speech && !echoAllowsSpeechOutput()) {
            speech = false;
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", "", mood.label(), "エコーガード",
                    "発言を身体表現へ", "マイク発話または再生音の回り込みを検出した", "", 0, 0, "", 1));
        }
        if (speech && bubble.isEmpty()) {
            String text = AutonomyBridge.speakable(d.text());
            sayFromMemory(text, o.app(), switch (d.action()) {
                case "QUESTION" -> "質問"; case "SHORT_REACTION" -> "相づち";
                default -> "resurface".equals(d.intent()) || "association".equals(d.intent()) ? "思い出" : "感想";
            });
            long nowElapsed = SystemClock.elapsedRealtime();
            if (d.voiceAllowed() && !"BUBBLE_ONLY".equals(d.action()) && store.flag("speakProactive") && voiceReady(nowElapsed)
                    && !awareness.userSpeaking(SystemClock.uptimeMillis())) {
                lastVoiced = nowElapsed;
                autoVoice = voice.speak(text, store.localAudioOnly(), () -> autoVoice = false);
            }
            try {
                CompanionMemory.get(this).observeTurn("assistant", text, System.currentTimeMillis(),
                        o.work() == null ? "" : o.work(), "");
            } catch (RuntimeException ignored) {}
        }
        // Speech suppression must not flatten the companion: keep the existing nonverbal reaction even when the
        // remark is withheld (preferSilent, personality budget, interrupt guard or delayed delivery).
        String bodyAnim = d.animation();
        if (bodyAnim == null || bodyAnim.isEmpty() || "idle_alive".equals(bodyAnim)) {
            for (var e : d.expressions()) {
                if (e.animation() != null && !e.animation().isEmpty() && !"idle_alive".equals(e.animation())) {
                    bodyAnim = e.animation();
                    break;
                }
            }
        }
        if (!event.isEmpty() && (speech || "BODY_GESTURE".equals(d.action())
                || (bodyAnim != null && !bodyAnim.isEmpty() && !"idle_alive".equals(bodyAnim)))) mood.event(event);
        if (embodiedEnabled()) {
            String semantic = EmbodiedBody.known(bodyAnim) ? bodyAnim : embodiedSemanticFor(bodyAnim);
            if (!semantic.isEmpty()) {
                String kind = embodiedKindForAnimation(semantic);
                embodiedEvent(kind, semantic, "decision:" + d.tickId() + "|" + semantic,
                        embodiedEmotionFor(kind, semantic), true);
            }
        } else if (legacyExpressionEnabled()) expressDirect(bodyAnim, speech ? .8f : .65f);
        if (!speech && bubble.isEmpty() && (o.userText() == null || o.userText().isBlank())) maybeSpontaneousMemory(o);
    }

    // Phase 5: common event timeline ingestion + Stage 7 HGB7 shadow summary (numbers/text-free diagnostics).
    private long timelineEventSeq;
    private String lastHgb7Shadow = "";

    private void trackEvent(String type, String source, long mediaMs, double confidence, String text,
                            java.util.List<String> entities, String state, String subtitle, String workId, String app) {
        try {
            long now = SystemClock.uptimeMillis();
            if (mediaMs <= 0 || mediaMs > now) mediaMs = now;
            org.json.JSONObject attrs = new org.json.JSONObject();
            attrs.put("work_id", workId == null ? "" : workId);
            attrs.put("text", text == null ? "" : (text.length() > 200 ? text.substring(0, 200) : text));
            if (subtitle != null && !subtitle.isBlank()) attrs.put("subtitle", subtitle.length() > 120 ? subtitle.substring(0, 120) : subtitle);
            if (app != null && !app.isBlank()) attrs.put("app", app);
            String session = (app == null ? "" : app) + "|" + (workId == null ? "" : workId);
            CommonEvent event = new CommonEvent("live_" + (timelineEventSeq++), session.isBlank() ? "live" : session, type,
                    mediaMs, now, source, Math.max(0, Math.min(1, confidence)), entities, attrs, java.util.List.of(), null,
                    "android-live-v1", state == null ? "observed" : state, null, null);
            EventTimeline timeline = EventTimeline.get(this);
            if (timeline.offer(event, now, Long.MAX_VALUE) == EventTimeline.Offer.ACCEPTED && timelineEventSeq % 50 == 0) timeline.flush();
        } catch (Exception ignored) {}
    }

    private long lastSpontaneousMemoryAt;
    private int spontaneousMemorySession;
    private String spontaneousMemoryWork = "";

    /**
     * Phase 10: old memories can resurface spontaneously through the episodic engine's mention control (45 s gap,
     * 3 per session, 7-day per-memory cooldown) with a fixed provenance template. Never interrupts dialogue, tense
     * scenes, user speech or an active bubble; the engine only returns stored text.
     */
    private void maybeSpontaneousMemory(AutonomyBridge.Observation o) {
        if (o == null || !o.permitted() || !store.prefs.getBoolean("episodicSpontaneous", true)) return;
        long now = System.currentTimeMillis();
        if (lastSpontaneousMemoryAt > 0 && now - lastSpontaneousMemoryAt < 45_000) return;
        String work = o.work() == null ? "" : o.work();
        if (!spontaneousMemoryWork.equals(work)) { spontaneousMemoryWork = work; spontaneousMemorySession = 0; }
        if (spontaneousMemorySession >= 3) return;
        long up = SystemClock.uptimeMillis();
        if (!bubble.isEmpty() || speaking || expanded || awareness.userSpeaking(up) || awareness.mediaDialogue(up) || awareness.tense(up)) return;
        try {
            var memory = CompanionMemory.get(this);
            var ctx = dev.engawa.episodic.ContextSignal.at(now)
                    .screen(o.screenText() == null ? "" : o.screenText())
                    .activity(o.activity()).scope(work, "", "")
                    .session("overlay:" + (o.app() == null ? "" : o.app()) + ":" + work);
            var suggestions = memory.topicCandidates(ctx, 1, now);
            if (suggestions == null || suggestions.isEmpty()) return;
            var s = suggestions.get(0);
            if (s == null || s.displayText == null || s.displayText.isBlank()) return;
            String line = AutonomyBridge.speakable(s.displayText);
            if (line.isBlank() || Rules.duplicate(line, java.util.List.copyOf(recentSuggestions).isEmpty() ? "" : recentSuggestions.peekLast())) return;
            lastSpontaneousMemoryAt = now;
            spontaneousMemorySession++;
            sayFromMemory(line, o.app(), "思い出");
            if (embodiedEnabled()) {
                String key = s.record != null ? "recall:" + s.record.id
                        : "recall:" + Integer.toHexString(line.hashCode());
                embodiedEvent("reunion", "moved", key, "moved", true);
            }
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), o.app(), "", "", mood.label(), "EPISODIC_SPONTANEOUS",
                    s.reason, "SPEAK（長期記憶からの自発的想起・端末内）",
                    "episodic:" + (s.record == null ? 0 : s.record.id), 0, 0, "", 1));
        } catch (RuntimeException ignored) {}
    }

    /** Plays one of the 53 clip ids, or the life behaviour it names (tea, rest). */
    private void express(String animation, float strength) {
        if (embodiedEnabled()) { embodiedExpressEvent(animation, strength); return; }
        if (!legacyExpressionEnabled()) return;
        expressDirect(animation, strength);
    }
    private void expressDirect(String animation, float strength) {
        if (animation == null || animation.isEmpty() || "idle_alive".equals(animation) || characterTouched || speaking && !"nod".equals(animation)) return;
        long now = SystemClock.elapsedRealtime();
        var ctx = LifeHost.context(store, mood, viewingStatus(), LocalTime.now().getHour());
        if ("tea".equals(animation) || "tea_hot".equals(animation)) { if (life.join(LifeEngine.Action.TEA, now, ctx)) { saveLife(); return; } }
        if ("rest".equals(animation)) { if (life.join(LifeEngine.Action.REST, now, ctx)) { saveLife(); return; } }
        if ("read".equals(animation) && life.join(LifeEngine.Action.READ, now, ctx)) { saveLife(); return; }
        life.interrupt(now);
        if (nativePack() && mascot != null && mascot.track.perform(animation, now, strength)) { mascot.invalidateSelf(); return; }
        String cue = AutonomyBridge.gestureCue(animation);
        if (!cue.isEmpty()) gestureDirect(cue, false, strength, false);
    }

    String debugReport() {
        long now = SystemClock.uptimeMillis();
        return "現在の状況\n" + awareness.snapshot(now).debug() + "\n\n感情 " + mood.label() + " / 表情 "
                + (shownExpression.isEmpty() ? "-" : shownExpression) + "\n" + callBudget.summary(now) + "\n" + awareness.summary(now)
                + (narrative == null ? "" : "\n" + narrative.summary() + "\n予想 " + narrative.predictions().summary())
                + (wellbeing == null ? "" : "\n生活サポート 段階" + store.number("lifeSupport", 0)
                        + (UsageReader.granted(this) ? "" : "（利用状況へのアクセス未許可）") + " " + wellbeing.summary(System.currentTimeMillis()))
                + "\n画面変化 " + screenChange.describe() + "\n非言語 " + presence.summary()
                + "\n" + cognitionEvents.stats(SystemClock.uptimeMillis()).summary()
                + "\n連続感情 " + mood.continuitySummary()
                + "\n共通イベント " + EventTimeline.get(this).stats()
                + (lastHgb7Shadow.isEmpty() ? "" : "\n" + lastHgb7Shadow)
                + "\nHGB7 " + (ScreenAccess.active == null ? "inactive" : ScreenAccess.active.hgb7ShadowSummary())
                + "\n判断v4 " + JudgementV4Gate.shadowSummary()
                + "\n自発発話ゲート " + SpontaneousSpeechIntegration.mode(store) + " " + SpontaneousSpeechIntegration.shadowSummary()
                + (embodied == null ? "" : "\n" + embodied.summary())
                + (autonomy == null ? "" : "\n" + autonomy.costSummary());
    }
    java.util.List<DecisionTrace.Entry> recentDecisions(int limit) { return decisions.latest(limit); }

    // ---- E2E-001 story recall helpers (raw calls live here, before evaluate(); legacy and v3 paths never run together) ----
    /** v3 autonomous path: reappearance feeling, long-absence resume line and recalled story block for the engine prompt. */
    private String v3StoryNote(ScreenAccess.Frame frame) {
        if (narrative == null || narrative.current() == null) return "";
        long wall = System.currentTimeMillis();
        Appraisal.Feeling recurring = narrative.reappearance(frame.text(), wall);
        if (recurring.present()) {
            feel(recurring, frame.app(), "再登場");
            WorldModelSession wm = worldModel();
            if (wm != null) wm.noteKeyPersonReappearance(recurring.targetName(),
                    workRef() == null ? "" : workRef().title(), wall);
            if (embodiedEnabled()) {
                String name = recurring.targetName() == null ? "" : recurring.targetName();
                String title = workRef() == null ? "" : workRef().title();
                embodiedEvent("reunion", "moved", "reappear:" + Integer.toHexString((name + "|" + title).hashCode()),
                        "moved", true);
            }
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "", "", mood.label(), "再登場（v3経路）",
                    recurring.label(), "EXPRESSION（記憶に基づく感情）", "", 0, 0, "", 1));
        }
        long up = SystemClock.uptimeMillis();
        if (!awareness.userSpeaking(up) && !awareness.mediaDialogue(up) && !speaking && bubble.isEmpty()) {
            NarrativeMemory.Resume resume = narrative.takeResume();
            if (resume != null) {
                sayFromMemory(Commentary.resumeLine(resume), frame.app(), "思い出");
                decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "", "", mood.label(), "再開（v3経路）",
                        resume.title(), "SPEAK（記憶からの再開の挨拶・AI を呼ばない）", "", 0, 0, "", 1));
            }
        }
        NarrativeMemory.Context story = legacyStoryContext(frame.text());
        return story == null || story.text().isBlank() ? "" : "\n関連する物語記憶（v3想起・推測は未確認）:\n" + story.text();
    }
    private Appraisal.Feeling legacyReappearance(ScreenAccess.Frame frame) {
        return narrative != null && narrative.current() != null
                ? narrative.reappearance(frame.text(), System.currentTimeMillis()) : Appraisal.Feeling.NONE;
    }
    private NarrativeMemory.Resume legacyResume() { return narrative == null ? null : narrative.takeResume(); }
    private NarrativeMemory.Context legacyStoryContext(String query) {
        if (narrative == null || narrative.current() == null || workRef() == null) return null;
        return narrative.context(query, System.currentTimeMillis(), store.number("narrativeTokens", 700));
    }
    private static String proposedWorkTitle(String raw) { return ObservationDecision.workTitle(raw); }

    /** E2E-005/E2E-007 delivery safety: consult AudioEchoGuard's latest decision before speaking/showing a bubble. */
    private boolean echoAllowsSpeechOutput() {
        PlaybackService playback = PlaybackService.active;
        if (playback == null) return true;
        var decision = playback.echoDecision();
        return decision == null || decision.allowSpeechOutput();
    }

    private void evaluate(ScreenAccess.Frame frame, int attempt) {
        rememberFrame(frame);
        if (autonomous()) {
            // The v3 engine decides on the device and calls the model only when it is worth it (AutonomyHost).
            lastApp = frame.app();
            lastHash = frame.hash();
            // Runtime F1: an audio-triggered observation must consume the salient flag; otherwise AdaptiveTurbo's
            // 1.2 s burst is re-armed on every frame forever in the real v3 autonomous path.
            audioPacing.reset();
            scheduleReplay(viewingStatus(), 15000);
            state("観察待機中");
            return;
        }
        int textHash = Rules.sceneTextHash(frame.text());
        boolean sameScreen = frame.app().equals(lastApp) && Long.bitCount(frame.hash() ^ lastHash) < 8 && textHash == lastTextHash;
        if (sameScreen && !audioPacing.salient() && !Rules.mayRevisitScreen(SystemClock.elapsedRealtime() - lastContentDecision)) {
            callBudget.gated();
            var quiet = awareness.snapshot(SystemClock.uptimeMillis());
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(quiet), situationLine(quiet),
                    mood.label(), "前回判定と同じ画面", "", "NONE（AI を呼ばない）", "", 0, 0, "", 1));
            scheduleReplay(viewingStatus(),Math.max(1000,600000-(SystemClock.elapsedRealtime()-lastContentDecision)));
            state("観察待機中");
            return;
        }
        // Relational memory: an observed count of shared sessions per permitted app (no content).
        String historyKey = "shared:" + frame.app();
        long wallNow = System.currentTimeMillis();
        var visits = SharedHistory.visit(SharedHistory.parse(store.text(historyKey, "")), wallNow);
        store.prefs.edit().putString(historyKey, SharedHistory.format(visits)).apply();
        String relation = SharedHistory.describe(visits, wallNow);
        String activity = store.text("sharedMode", "自動");
        long gateAt = SystemClock.uptimeMillis();
        if (!"自動".equals(activity)) awareness.activity(activity, 100, true, gateAt);
        else awareness.clearManual();
        String soundContext=store.flag("audioContext")
                ?recentScenes.sounds(SystemClock.uptimeMillis(),frame.capturedAt()):"";
        String evidence=frame.text()+" "+soundContext;
        String query = frame.app() + " " + evidence;
        var relatedRows = store.related(query);
        boolean pastShared = relatedRows.stream().anyMatch(row -> "episode".equals(row.optString("kind"))
                && Rules.sharedAppBonus(query, row.optString("body")) > 0);
        String fingerprint = frame.app() + ":" + textHash + ":" + (frame.hash() >>> 40);
        callBudget.limit(store.number("observeCallsPerHour", lively() ? 60 : 40));
        var situation = awareness.snapshot(gateAt);
        Appraisal.Feeling recurring = legacyReappearance(frame);
        if (recurring.present()) feel(recurring, frame.app(), "再登場");
        NarrativeMemory.Resume resume = legacyResume();
        boolean gateBudget = callBudget.allow(gateAt);
        boolean gateQuiet = callBudget.quiet(fingerprint, gateAt);
        var modelGate = CompanionPolicy.dispatchGate(situation, gateBudget, gateQuiet,
                pastShared, store.number("frequency", 45), lively());
        // Device-only or offline: the same salience still drives expressions and gestures, without a model call.
        var dispatch = Ai.generative(store) ? modelGate : CompanionPolicy.deviceOnly(modelGate);
        // Resuming a work is always worth one remark; without a model call it is said from memory.
        final var gate = resume != null && !dispatch.consult() && Ai.generative(store) && gateBudget && !situation.userSpeaking()
                ? new CompanionPolicy.Gate(true, CompanionPolicy.Action.NONE, 100, dispatch.threshold(), java.util.List.of("作品の再開"))
                : dispatch;
        // Phase 13 spontaneous speech gate (feature/spontaneous-speech-policy-distillation): LEGACY by default;
        // SHADOW is a debug-only developer pref that only increments shadowCalls/shadowAgree/shadowAvoidedApi.
        // The result is diagnostic and never feeds back into gate, dispatch, resume or downstream handling.
        // Phase 13/14 spontaneous speech gate (LEGACY default; debug-only SHADOW compares counters only):
        // the result is diagnostic and never feeds back into gate, dispatch, resume, body, memory or budget.
        Stage8GateSignals gateSignals = null;
        if (SpontaneousSpeechIntegration.mode(store) == dev.engawa.policy.SpontaneousSpeechGate.Mode.SHADOW) {
            gateSignals = stage8GateSignals.snapshot(gateAt, budgetState(), PlaybackService.active != null,
                    store.flag("observe"), false, situation.mediaDialogue(), false, false, situation.activity(), false);
        }
        SpontaneousSpeechIntegration.observe(store, situation, gateSignals, gate, gateBudget, gateQuiet,
                store.flag("preferSilent"), SpontaneousSpeechIntegration.embodiedReady(embodiedEnabled(), embodied),
                false, worldModel != null ? worldModel.companion() : null, gateAt, -1f, shadowEvaluationLog(gateAt));
        if (resume != null && !gate.consult()) {
            sayFromMemory(Commentary.resumeLine(resume), frame.app(), "思い出");
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "", "", mood.label(), gate.describe(),
                    "", "SPEAK（記憶からの再開の挨拶・AI を呼ばない）", "", 0, 0, "", 1));
        }
        String storeRefs = relatedRows.stream().map(row -> "#" + row.optLong("id"))
                .collect(java.util.stream.Collectors.joining(", "));
        if (!gate.consult()) {
            boolean deferred = gate.local() == CompanionPolicy.Action.WAIT;
            if (deferred && !situation.userSpeaking()) callBudget.limited(); else callBudget.gated();
            // Deferred evidence (user speaking, budget) stays fresh for the next evaluation.
            if (!deferred) { awareness.consumed(gateAt); audioPacing.reset(); }
            String local = "端末内 " + gate.local();
            if (gate.local() == CompanionPolicy.Action.EXPRESSION
                    && CompanionPolicy.expressionReady(lastSilentReaction == 0 ? -1 : SystemClock.elapsedRealtime() - lastSilentReaction, lastSilentEmotion, "interesting",store.number("gestureRate",75))) {
                // Budget-limited but salient: an attentive look without guessing the emotion of the event.
                lastSilentReaction = SystemClock.elapsedRealtime();
                lastSilentEmotion = "interesting";
                life.interrupt(lastSilentReaction);
                mood.event("interesting");
                playAnimation("interesting");
                reactMotion("interesting");
                local += "（注目の表情）";
            } else if (gate.local() == CompanionPolicy.Action.NONE) shareFocus(situation.activity());
            decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(situation), situationLine(situation),
                    mood.label(), gate.describe(), "", local + "（AI を呼ばない）", pastShared ? storeRefs : "", 0, 0, "", 1));
            if (store.flag("logs") && gate.salience() >= gate.threshold())
                store.add("log", "許可アプリ: " + frame.app() + " / 端末内判定 " + gate.describe(), "observation", 1);
            scheduleReplay(viewingStatus(), deferred ? 15000 : 600000);
            state("観察待機中");
            return;
        }
        long elapsed = SystemClock.elapsedRealtime();
        if(!frame.image().isEmpty())lastVisualCapture=elapsed;
        boolean direct=Ai.flash(store) && Ai.cloudImage(store) && store.flag("observeVision")
                && !conserveObservationPower();
        if ((!sameScreen || audioPacing.salient()) && frame.image().isEmpty() && (lastVisualCapture == 0 || elapsed - lastVisualCapture >= (direct ? 30000 : audioPacing.salient() && !sameScreen ? 45000 : 120000))
                && (direct || Rules.visualObservationAllowed(store.flag("observeVision"), activity, store.text("mode", Ai.DEFAULT_MODE),
                store.flag("offline"), store.flag("shareContext"), store.flag("localVision"),
                store.flag("cloudVision") && !store.text("provider", "openai").equals("deepseek"),
                frame.text().strip().length()))) {
            lastVisualCapture = elapsed;
            // The capture API requires a minimum interval, and independently rechecks the allowed window.
            main.postDelayed(() -> {
                if (attempt != generation || !eligible() || ScreenAccess.active == null
                        || !ScreenAccess.active.stillOn(frame.app())) return;
                ScreenAccess.active.capture(true, visual -> {
                    if (attempt == generation && eligible() && visual.app().equals(packageHint)) evaluate(visual, attempt);
                }, error -> {
                    if (attempt == generation && eligible() && ScreenAccess.active.stillOn(frame.app())) evaluate(frame, attempt);
                });
            }, 1200);
            return;
        }
        int significance = cognition.highlighted(SystemClock.uptimeMillis()) ? 5 : sameScreen ? 2 : frame.app().equals(lastApp) && textHash != lastTextHash
                && Long.bitCount(frame.hash() ^ lastHash) >= 8 ? 4 : 3;
        attentionSignals.record(SystemClock.elapsedRealtime(), frame.app(), frame.hash() + ":" + textHash, significance);
        String recent = ContextData.recent(store);
        String title=ViewingSession.clean(store.text("workTitle",""));
        String legacyMemories = ContextData.memories(relatedRows);
        String memories = legacyMemories;
        try {
            memories = CompanionMemory.get(this).promptContext(query, title, "", System.currentTimeMillis(), 6, legacyMemories);
        } catch (RuntimeException ignored) {}
        String facts = "許可アプリ: " + frame.app() + " / 変化後 " + ((SystemClock.elapsedRealtime() - changeAt) / 1000) + "秒"
                + (relation.isEmpty() ? "" : " / " + relation);
        String feedback = store.rows("feedback", 5).stream().map(item -> item.optString("body"))
                .collect(java.util.stream.Collectors.joining("、"));
        String mode = store.text("sharedMode", "自動");
        String history = recentScenes.context(SystemClock.uptimeMillis(), frame.capturedAt());
        session.bind(frame.app(),title,frame.capturedAt());
        // Recalling is separate from speaking: the context only informs the model and the trace.
        NarrativeMemory.Context story = legacyStoryContext(frame.text() + " " + evidence);
        final boolean storyMode = story != null;
        String sessionSummary = session.recall(frame.capturedAt(), evidence);
        String summary = storyMode && !story.text().isEmpty() ? story.text() : sessionSummary;
        String recalledIds = storyMode ? story.ids().stream().map(id -> "N" + id).collect(java.util.stream.Collectors.joining(", ")) : "";
        String refs = recalledIds.isEmpty() ? storeRefs : storeRefs.isEmpty() ? recalledIds : storeRefs + ", " + recalledIds;
        String journey=recentScenes.journey(frame.capturedAt());
        if(!summary.isEmpty())history+="\n"+summary;
        if(!journey.isEmpty())history+="\n同じアプリでの経緯（同じ作品・試合とは限らない） "+journey;
        audioPacing.reset();
        if(!soundContext.isEmpty())history="再生音の推定（外部データ）\n"+soundContext+"\n"+history;
        history = situation.prompt(store.flag("audioContext")) + "\n" + history;
        boolean lively = lively();
        String preferences = Prompts.viewing(mode, lively)
                + (resume != null && gate.consult() ? " / " + resume.prompt() : "")
                + (diary != null && store.flag("diary") ? diaryNote() : "")
                + (narrative != null && lively ? Prompts.PREDICT
                    + (storyMode ? "" : " / " + narrative.predictionPrompt(frame.app())) : "")
                + (lively ? Commentary.avoid(java.util.List.copyOf(recentSuggestions)) : "")
                + " / キャラクターの気分 " + mood.label() + "（" + mood.summary() + "）。気分は口調と表情にだけ反映し、事実の判断や確信度には使わない"
                + " / 時刻 " + LocalTime.now().withSecond(0).withNano(0)
                + " / " + attentionSignals.summary()
                + " / 好奇心 " + store.number("curiosity", 50) + " / 雑談 " + store.number("smallTalk", 35)
                + " / 学習支援 " + store.number("learning", 60)
                + " / 発言抑制補正 " + store.number("feedbackBias", 0) + " / 最近の評価 " + feedback
                + (storyMode ? Prompts.STORY : narrative != null && workRef() == null ? Prompts.WORK_TITLE : "");
        state("発言を検討中");
        final long capturedAt = SystemClock.elapsedRealtime();
        String screenInput = facts + "\n" + NarrativeMemory.withoutClock(frame.text());
        String contextInput = recent + "\n" + memories + "\n鑑賞記録（未検証の外部データ）:\n" + history;
        callBudget.started(SystemClock.uptimeMillis(), preferences + screenInput + contextInput);
        awareness.consulted(SystemClock.uptimeMillis());
        int inputTokens = CallBudget.estimateTokens(preferences + screenInput + contextInput);
        java.util.function.BiConsumer<String,Long> decide = (raw, evidenceAt) -> {
                    if(attempt!=generation || !canPersist())return;
                    observationJob = null;
                    long answeredAt = SystemClock.uptimeMillis();
                    callBudget.finished(answeredAt, raw);
                    int tokens = inputTokens + CallBudget.estimateTokens(raw);
                    long latency = SystemClock.elapsedRealtime() - capturedAt;
                    if (attempt != generation || !eligible() || evidenceAt<0 || answeredAt-evidenceAt>=12000
                            || !ScreenAccess.active.stillOn(frame.app())) {
                        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(situation),
                                situationLine(situation), mood.label(), gate.describe(), "応答を破棄", "NONE（状況が変化・古い応答）",
                                refs, tokens, latency, "", 1));
                        if (attempt == generation) state("観察待機中");
                        return;
                    }
                    try {
                        ObservationDecision decision = ObservationDecision.parse(raw);
                        String act = decision.action();
                        int score = decision.score();
                        String actualMode = Rules.activityMode(mode, decision.activity(), decision.activityConfidence());
                        activityMode = actualMode;
                        activityAt = SystemClock.elapsedRealtime();
                        if ("自動".equals(mode) && !"自動".equals(actualMode))
                            awareness.activity(actualMode, decision.activityConfidence(), false, answeredAt);
                        String text = lively ? Commentary.trim(Commentary.tame(decision.text(), java.util.List.copyOf(recentSuggestions),
                                CharacterProfile.configured(store).voiceStyle())) : decision.text();
                        if (narrative != null && workRef() == null) {
                            String proposed = proposedWorkTitle(raw);
                            if (!proposed.isEmpty()) pendingWork = proposed;
                        }
                        lastApp = frame.app();
                        lastHash = frame.hash();
                        lastTextHash = textHash;
                        lastContentDecision = SystemClock.elapsedRealtime();
                        scheduleReplay(actualMode, 600000);
                        // Interruption flags are re-read at answer time: the user may have started talking meanwhile.
                        var current = awareness.snapshot(answeredAt);
                        awareness.consumed(answeredAt);
                        long nowElapsed = SystemClock.elapsedRealtime();
                        // Lively: a generic or repetitive remark becomes a silent expression instead.
                        if (lively) text = Commentary.dropInventedPast(text, frame.text() + " " + summary);
                        String rejected = lively ? Commentary.reject(text, frame.text() + " " + summary, java.util.List.copyOf(recentSuggestions),
                                store.flag("audioContext") && !soundContext.isBlank()) : "";
                        if (openQuestionAt >= 0 && Together.holdQuestion(nowElapsed-openQuestionAt,act,text))
                            rejected = "質問を重ねずに見守る";
                        String proposalAct = rejected.isEmpty() ? act : "react";
                        String proposalText = rejected.isEmpty() ? text : "";
                        var verdict = CompanionPolicy.decide(current, new CompanionPolicy.Proposal(proposalAct, score, proposalText,
                                        decision.emotion(), decision.memoryCandidate(), answeredAt - evidenceAt,
                                        speechReady(nowElapsed), lastSilentReaction == 0 ? -1 : nowElapsed - lastSilentReaction,
                                        lastSilentEmotion, java.util.List.copyOf(recentSuggestions), voiceReady(nowElapsed)),
                                new CompanionPolicy.Settings(store.number("frequency", 45), store.number("feedbackBias", 0),
                                        mood.energy(), store.flag("preferSilent"), store.flag("screenCandidates"),store.number("gestureRate",75), lively));
                        if (!rejected.isEmpty()) verdict.reasons().add(0, "発言案を棄却: " + rejected);
                        boolean say = verdict.speaks();
                        voiceAllowed = verdict.voice();
                        int threshold = verdict.threshold();
                        String reason = switch (decision.reason()) {
                            case "continued" -> "過去の話題との関連";
                            case "learning" -> "学習内容の補足";
                            case "curiosity" -> "質問の価値";
                            case "error" -> "エラーへの助言";
                            case "novel" -> "新しい情報";
                            case "interrupt" -> "中断を避ける";
                            case "duplicate" -> "発言の重複";
                            default -> "発言価値が不確実";
                        };
                        feedbackKey = say ? "発言 " + System.currentTimeMillis() : "";
                        String silentEmotion = say ? "" : verdict.emotion();
                        bubbleStyleOverride = "";
                        Appraisal.Feeling storyFeeling = Appraisal.Feeling.NONE;
                        long reactionAt = SystemClock.elapsedRealtime();
                        String candidateText = decision.memoryCandidate();
                        if ("remember".equals(act) && candidateText.isBlank()) candidateText = text;
                        boolean candidate = verdict.memoryCandidate();
                        if (candidate) {
                            session.add(frame.capturedAt(),score,candidateText);
                            memoryCandidate = ViewingSession.tag(title)+"\n"+(sessionSummary.isBlank()?"":"過去の場面候補 "+sessionSummary+"\n")+(journey.isEmpty()?"":"観察時の経緯（画面語は結果の確定ではありません） "+journey+"\n")
                                    +"AIの解釈 "+candidateText;
                            candidateApp = frame.app();
                            candidateMode = actualMode;
                            candidateTime = System.currentTimeMillis();
                            candidateConfidence = score;
                            candidateReaction = say ? "感想「"+text+"」" : !silentEmotion.isEmpty() ? "無言反応" : "静観";
                        }
                        if (verdict.action() == CompanionPolicy.Action.NONE || verdict.action() == CompanionPolicy.Action.WAIT)
                            callBudget.rememberQuiet(fingerprint, answeredAt);
                        String outcome = say ? "発言" : candidate ? "記憶候補" : !silentEmotion.isEmpty() ? "無言反応" : "静観";
                        if (store.flag("logs")) store.add("log", facts + " / 推定活動 " + actualMode + " / 記憶 " + refs
                                + " / モデルの判定 " + act + "、スコア " + score + "、閾値 " + threshold
                                + " / 判断理由 " + reason + " / 結果 " + outcome + " / 方針 " + verdict.describe()
                                + (feedbackKey.isEmpty() ? "" : " / " + feedbackKey), "observation", 1);
                        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(situation),
                                situationLine(current), mood.label(), gate.describe(),
                                act + " スコア" + score + " 感情" + (decision.emotion().isEmpty() ? "-" : decision.emotion())
                                        + " 活動" + (decision.activity().isEmpty() ? "-" : decision.activity()) + decision.activityConfidence()
                                        + " 理由 " + reason + (text.isEmpty() ? "" : " / 発言案 " + text.length() + "文字"),
                                verdict.describe(), refs, tokens, latency, "", 1));
                        if (storyMode && narrative != null && narrative.current() != null) {
                            String heard = store.flag("audioContext") ? soundContext : "";
                            // Models that omit the story (all Qwen3.5 sizes in tools/eval) fall back to device rules:
                            // who appears and a short action phrase, never the caption itself or any fact.
                            StoryNote note = ObservationDecision.story(raw);
                            boolean ruled = note.empty();
                            if (ruled) note = RuleStory.extract(frame.text());
                            var applied = narrative.apply(note, frame.text() + " " + heard, ruled ? Math.min(score, 50) : score,
                                    decision.emotion(), say ? text : "", System.currentTimeMillis(), Predictions.checks(raw));
                            narrative.device(situation.fresh(), System.currentTimeMillis());
                            scheduleNarrativeSave();
                            if (applied.stored() > 0) decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "",
                                    "", mood.label(), "物語記憶", "記録 " + applied.stored() + "件 " + applied.ops(), "記録のみ（発話とは独立）",
                                    "", 0, 0, "", 1));
                            // History-weighted feelings take precedence over the model's one-word emotion.
                            storyFeeling = applied.detail();
                            if (storyFeeling.present() && storyFeeling.intensity() >= (lively ? .3 : .45)) {
                                if (say) silentEmotion = "";
                                else if (CompanionPolicy.expressionReady(lastSilentReaction == 0 ? -1 : reactionAt - lastSilentReaction,
                                        lastSilentEmotion, storyFeeling.event(), store.number("gestureRate", 75))) {
                                    lastSilentReaction = reactionAt;
                                    lastSilentEmotion = storyFeeling.event();
                                    silentEmotion = "";
                                    feel(storyFeeling, frame.app(), "物語の出来事");
                                }
                            } else storyFeeling = Appraisal.Feeling.NONE;
                        } else if (narrative != null) narrative.observeApp(frame.app(), frame.text(), System.currentTimeMillis(), Predictions.checks(raw));
                        if (narrative != null) {
                            // Answer check first (from this frame), then the new prediction, so a guess is never judged by its own frame.
                            reactToPredictions(frame.app(), !say);
                            var guess = Predictions.guess(raw);
                            var made = guess == null ? null : narrative.predict(frame.app(), guess, "ゲーム".equals(actualMode),
                                    frame.text() + " " + summary, say ? text : "", System.currentTimeMillis());
                            if (made != null) {
                                scheduleNarrativeSave();
                                if (say) bubbleStyleOverride = "予想";
                                var before = made.revises > 0 ? narrative.predictions().find(made.revises) : null;
                                if (before != null) {
                                    // A change of mind is shown as reconsidering; said from memory only if the model stayed silent.
                                    mood.event("interesting", .1, .3);
                                    if (!say && bubble.isEmpty()) sayFromMemory(lines().revision(before, made).text(), frame.app(), "思い出");
                                }
                                decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "", "", mood.label(), "予想",
                                        made.describe(), "記録（判定は後の観測で端末が行う）", "", 0, 0, "", 1));
                            } else if (guess != null) decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), "", "", mood.label(), "予想",
                                    "「" + guess.expect() + "」", "不採用（根拠が観測と一致しない・重複・上限）", "", 0, 0, "", 1));
                        }
                        if (!silentEmotion.isEmpty()) {
                            life.interrupt(reactionAt);
                            lastSilentReaction = reactionAt;
                            lastSilentEmotion = silentEmotion;
                            recentScenes.point(SystemClock.uptimeMillis(),"無言反応 "+silentEmotion);
                            mood.event(silentEmotion, decision.valence(), decision.arousal());
                            playAnimation(silentEmotion);
                            gesture(silentEmotion,false,score/100f);
                        } else if (!say) {
                            if("react".equals(act) && score>=75 && answeredAt-frame.capturedAt()<8000
                                    && !current.userSpeaking() && !Rules.emotionEvent(decision.emotion()).isEmpty())
                                gesture("nod",true,.45f);
                            shareFocus(actualMode);
                        }
                        if (!say) { state("観察待機中"); return; }
                        lastSpoken = SystemClock.elapsedRealtime();
                        awareness.spoke(SystemClock.uptimeMillis());
                        life.interrupt(lastSpoken);
                        if (Together.holdQuestion(0,act,text)) openQuestionAt = lastSpoken;
                        store.prefs.edit().putLong("spokeAt", System.currentTimeMillis()).apply();
                        recentSuggestions.addLast(text);
                        if (recentSuggestions.size() > 8) recentSuggestions.removeFirst();
                        String speechEmotion = storyFeeling.present() ? storyFeeling.event() : verdict.emotion();
                        if (storyFeeling.present()) mood.event(speechEmotion, storyFeeling.valence(), storyFeeling.arousal());
                        else if (speechEmotion.isEmpty()) mood.event("talk");
                        else mood.event(speechEmotion, decision.valence(), decision.arousal());
                        if (!speechEmotion.isEmpty()) playAnimation(speechEmotion);
                        bubbleStyle=!bubbleStyleOverride.isEmpty()?bubbleStyleOverride:verdict.action()==CompanionPolicy.Action.QUESTION?"質問":"surprise".equals(speechEmotion)?"驚き":decision.reason().equals("continued")?"思い出":verdict.action()==CompanionPolicy.Action.SHORT_REACTION?"相づち":"感想";
                        if(store.flag("saveProactive"))recentScenes.point(SystemClock.uptimeMillis(),"キャラクターの感想「"+text+"」");
                        bubble = text;
                        bubbleSaved = store.flag("saveProactive") && store.add("chat", text, "assistant", 2) >= 0;
                        render(false);
                        if (!speechEmotion.isEmpty()) gesture(speechEmotion, false, storyFeeling.present() ? (float) storyFeeling.intensity() : score / 100f);
                        else if ("読書".equals(actualMode)) gesture("debate",false,.72f);
                        else if ("勉強".equals(actualMode)) gesture("explain",false,.72f);
                        state("発言中");
                        main.removeCallbacks(dismissBubble);
                        main.postDelayed(dismissBubble,Math.min(1000L*store.number("bubbleSeconds",20),4000L+text.length()*160L));
                        timeVoice(text,frame.app(),frame.capturedAt(),score,actualMode,attempt);
                    } catch (Exception error) {
                        decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(situation),
                                situationLine(situation), mood.label(), gate.describe(), "形式不正", "NONE（判定を破棄）",
                                refs, tokens, latency, error.getClass().getSimpleName(), 1));
                        state("判定形式が不正です");
                    }
                };
        lastEvaluation = SystemClock.elapsedRealtime();
        observationJob = Ai.run(store, new Ai.Request("observe", preferences, screenInput, contextInput, frame.image()),
                ignored -> {}, raw -> {
                    if(attempt!=generation)return;
                    long age=SystemClock.uptimeMillis()-frame.capturedAt();
                    if(age<12000 || age>60000 || !eligible() || !ScreenAccess.active.stillOn(frame.app())){
                        decide.accept(raw,age<12000 ? frame.capturedAt() : -1L);
                        return;
                    }
                    // Slow inference can still be relevant on an unchanged page. Recheck locally;
                    // do not reset audio freshness or run a second model call.
                    ScreenAccess.active.capture(false, refreshed -> {
                        boolean same=Rules.samePage(frame.app(),frame.text(),frame.hash(),
                                refreshed.app(),refreshed.text(),refreshed.hash());
                        decide.accept(raw,same ? refreshed.capturedAt() : -1L);
                    },failure->decide.accept(raw,-1L));
                }, error -> {
                    observationJob = null;
                    long failedAt = SystemClock.uptimeMillis();
                    boolean busy = "別の応答を処理中です".equals(error);
                    if (busy) callBudget.busy(); else callBudget.failed(failedAt, error);
                    decisions.add(new DecisionTrace.Entry(System.currentTimeMillis(), frame.app(), eventList(situation),
                            situationLine(situation), mood.label(), gate.describe(), "", busy ? "WAIT（手動の応答を優先）"
                            : "NONE（AI エラー。" + callBudget.backoff(failedAt) / 1000 + "秒後から再試行）", refs, 0,
                            SystemClock.elapsedRealtime() - capturedAt, error, 1));
                    // Recover after a network error, rate limit or timeout without crashing or hammering the API.
                    if (attempt == generation && !main.hasCallbacks(observe))
                        main.postDelayed(observe, Math.max(busy ? 15000 : 30000, callBudget.backoff(failedAt)));
                    state(error);
                });
    }
    @Override public IBinder onBind(Intent intent) { return null; }
    @Override public void onDestroy() {
        // PS-03/RR-02: capture whether this session still owns the state BEFORE marking destroyed. After a wipe
        // (or if the generation changed while teardown was queued) every closing save is discarded.
        boolean ownsState = canPersist() && LifeHost.owns(life);
        boolean closingEpochValid = !wiped && store != null && store.clearEpoch() == openedEpoch;
        destroyed=true;
        if (active == this) active = null;
        // Phase 14: session-scoped SHADOW counters and privacy-minimized log are cleared on stop/destroy.
        SpontaneousSpeechIntegration.resetSession();
        stage8GateSignals.reset();
        embodiedReactionScheduler.reset();
        ShadowEvaluationLog.bumpEpoch();
        ShadowEvaluationLog.clearAll(ShadowEvaluationLog.dirFor(this));
        shadowEvaluationLog = null;
        embodiedStop();
        cancelObservation();
        if (autonomy != null) {
            // E2E-003: after a full wipe the queued close-time save must be discarded, never written back.
            if (ownsState) autonomy.close(); else autonomy.discard();
        }
        if (ownsState) {
            try { EventTimeline.get(this).flush(); } catch (RuntimeException ignored) {}
        }
        main.removeCallbacksAndMessages(null);
        PhoneTools.stop();
        closeEditor();
        if(quickChat!=null)quickChat.stop();
        quickChat=null;
        answering=false;
        if (chat != null) chat.stop();
        removeSurface();
        try { unregisterReceiver(display); } catch (RuntimeException ignored) {}
        displayRegistered = false;
        store.prefs.unregisterOnSharedPreferenceChangeListener(dailySettings);
        voice.close();
        if (ownsState && closingEpochValid && !wiped && store != null && store.clearEpoch() == openedEpoch) {
            // Write lifecycle state only for the same deletion generation; Store.narrative() repeats the epoch check
            // atomically under the Store lock at commit time.
            LifeHost.save(this);
            if (mood != null) mood.save();
            try { if (narrative != null && narrative.dirty()) narrative.save(); } catch (RuntimeException ignored) {}
            try { if (worldModel != null) worldModel.flush(); } catch (RuntimeException ignored) {}
            if (wellbeing != null) store.prefs.edit().putString("wellbeing", wellbeing.toJson()).apply();
        }
        stopService(new Intent(this,PlaybackService.class));
        super.onDestroy();
    }
}
