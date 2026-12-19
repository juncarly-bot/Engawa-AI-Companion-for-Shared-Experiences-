package dev.muse.plus;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Runs the v3 engine for the overlay: one worker thread, state restored from and saved to {@link Store}
 * (narrative row {@value #KEY}), model calls through the existing {@link Ai} client with its consent, budget and usage
 * log, and decisions handed back to the overlay on the main thread. Screen frames that arrive while a step is still
 * running are dropped (the next frame carries the newer state); user turns are always queued.
 *
 * Consent mapping: a tick is processed on the device whenever the screen is permitted for observation. The cloud is
 * reached only when {@link #cloudAllowed} holds: a generative mode, not offline, data sharing on, a DeepSeek key when
 * DeepSeek is chosen. Images are attached only with the existing Flash Vision consent (deepseekImages and observeVision).
 */
final class AutonomyHost {
    static final String KEY = "autonomy:v3";
    private static final long SAVE_EVERY_MS = 60_000;

    /** Implemented by the overlay; called on the main thread. */
    interface Stage {
        /** Whether a model call fits the overlay's hourly budget right now. */
        boolean mayCall();
        void callStarted();
        void callFinished(boolean ok);
        /** Shows the decision through the existing bubble, voice, mood and body. */
        void perform(AutonomyTypes.Decision decision, AutonomyBridge.Observation observation);
        /** The raw think reply, for its optional prediction and checks (NarrativeLink.modelReply). Main thread. */
        default void thought(String raw, AutonomyBridge.Observation observation) {}
    }

    private final Store store;
    private final Stage stage;
    private final CompanionMemory memory;
    private long lastMemoryRememberAt;
    private String lastMemoryRememberText = "";
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> new Thread(r, "engawa-autonomy"));
    private final AtomicBoolean busy = new AtomicBoolean();
    private final AutonomyBridge.Sessions sessions = new AutonomyBridge.Sessions();
    /** Phase 8 item 4: Android-only co-viewing review after the engine decision (never changes v3 parity). */
    private final CoViewingDirector director = new CoViewingDirector();
    /** Phase 9 item 7: local-first API cost gate before a proactive DeepSeek thought call. */
    private final ApiCostGate costGate = new ApiCostGate();
    private AutonomyEngine engine;
    private int seq;
    private long lastSave;
    private volatile boolean closed;
    /** E2E-003: deletion generation captured at start; a clearAll (or discard) makes every pending save fail closed. */
    private final long openedEpoch;
    private volatile boolean discarded;
    private volatile String image = "", predictionNote = "";
    private volatile AutonomyBridge.Observation current;
    private volatile boolean userTurn;

    AutonomyHost(Context context, Store store, Stage stage) {
        this.store = store;
        this.stage = stage;
        this.openedEpoch = store.clearEpoch();
        this.memory = CompanionMemory.get(context);
        AutonomyConfig config = config(context);
        // Android-only perception hygiene (Phase 2). Applied only to the running host so the shipped research config
        // returned by config(Context) stays bit-identical to v3_optimized_config.json and the 1,676-tick parity fixture.
        config.perception_hygiene = store.prefs.getBoolean("perceptionHygiene", true);
        worker.execute(() -> {
            String saved = null;
            try { saved = store.narrative().read(KEY); } catch (RuntimeException unreadable) { /* start fresh */ }
            engine = AutonomyState.load(config, model(), saved);
            // Phase 10 personality/conversation lab layer: device-side budgets, pending queue, anti-sycophancy.
            // Feature flags default ON at runtime; AutonomyParityTest calls the engine directly so parity stays exact.
            boolean budgets = store.prefs.getBoolean("personalityLabBudgets", true);
            boolean pending = store.prefs.getBoolean("personalityLabPendingQueue", true);
            if (engine != null && (budgets || pending)) {
                PersonalityLayer layer = new PersonalityLayer(budgets, pending);
                layer.adaptation(store.adaptation());
                engine.personalityLayer(layer);
            } else if (engine != null && store.prefs.getBoolean("personalityLabSilence", true)) {
                PersonalityLayer layer = new PersonalityLayer(false, false);
                layer.adaptation(store.adaptation());
                engine.personalityLayer(layer);
            }
        });
    }

    static AutonomyConfig config(Context context) {
        try (InputStream in = context.getAssets().open("autonomy/v3_optimized_config.json")) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[4096];
            for (int n; (n = in.read(b)) > 0; ) out.write(b, 0, n);
            // The research configuration as shipped. Device parity (AutonomyDeviceParityTest) and the long-run
            // evaluations use this exact config, so Android-only switches are applied in the constructor below.
            return AutonomyConfig.v3(out.toString(StandardCharsets.UTF_8.name()));
        } catch (Exception missing) {
            throw new IllegalStateException("v3 configuration asset is missing", missing);
        }
    }

    /** Screen-derived memories are kept only with the work-memory consent, typed text only with chat history on. */
    static AutonomyState.Retention retention(Store store) {
        return new AutonomyState.Retention(store.flag("narrativeMemory"), store.flag("history"));
    }

    /** The v3 engine is the standard companion since 0.6; the developer switch keeps the 0.5 decision path reachable. */
    static boolean enabled(Store store) { return !store.flag("legacyCompanion"); }

    static boolean cloudAllowed(Store store) {
        String mode = store.text("mode", Ai.DEFAULT_MODE);
        return CloudConsent.allowed(new CloudConsent.Policy(Ai.generative(store), mode, Ai.DEVICE.equals(mode),
                store.flag("offline"), store.flag("shareContext"), Ai.flash(store), store.text("keyEndpoint", ""),
                !store.text("encryptedKey", "").isBlank()));
    }

    /** A screen moment. Dropped when the previous one is still being processed. */
    void observe(AutonomyBridge.Observation o, String frameImage) { observe(o, frameImage, ""); }

    /**
     * {@code note}: the prediction instructions and open predictions (NarrativeLink.prompt), appended to a think request
     * after the canonical context so the persona prefix and context stay those of the research engine.
     */
    private boolean stale() { return discarded || store.clearEpoch() != openedEpoch; }

    void observe(AutonomyBridge.Observation o, String frameImage, String note) {
        if (closed || stale() || !busy.compareAndSet(false, true)) return;
        worker.execute(() -> {
            try {
                if (stale()) return;
                image = frameImage == null ? "" : frameImage;
                predictionNote = note == null ? "" : note;
                current = o;
                step(o);
            } finally { image = ""; predictionNote = ""; current = null; busy.set(false); }
        });
    }

    /** What the user typed. The reply itself comes from the existing conversation panel; the engine only learns. */
    void userSaid(AutonomyBridge.Observation o) {
        if (closed || stale()) return;
        worker.execute(() -> {
            if (stale()) return;
            userTurn = true;
            try { step(o); } finally { userTurn = false; }
        });
    }

    /** The conversation panel's reply, so that the arc, repetition checks and topic turns know it. */
    void replied(String text) {
        if (closed || stale() || text == null || text.isBlank()) return;
        worker.execute(() -> {
            if (engine == null) return;
            engine.conversation.recordEmitted(Math.max(engine.lastT, System.currentTimeMillis() / 1000.0), AutonomyBridge.speakable(text), "chat", false);
            director.record(System.currentTimeMillis(), AutonomyBridge.speakable(text), "会話");
        });
    }

    /** Called when the user deletes a work: the engine forgets its memories of it too. */
    void forgetWork(String title) {
        if (closed || stale()) return;
        memory.forgetWork(title, System.currentTimeMillis());
        worker.execute(() -> {
            if (stale()) return;
            if (engine != null) {
                int removed = AutonomyState.forgetWork(engine, title);
                if (engine.personality != null) engine.personality.forgetWork(title);
                if (removed >= 0) save(false);
            }
        });
    }

    /**
     * Deletion integrity for a single memory row: drop held speech and in-engine memory nodes that repeat the deleted
     * text, then persist the cleaned state. The Store row and CompanionMemory mirror are removed by the caller.
     */
    void onMemoryDeleted(String deletedText) {
        if (closed || stale() || deletedText == null || deletedText.isBlank()) return;
        worker.execute(() -> {
            if (stale()) return;
            if (engine == null) return;
            if (engine.personality != null) engine.personality.pending.purgeRelated(deletedText);
            int removed = AutonomyState.forgetText(engine, deletedText);
            if (removed > 0) save(false);
        });
    }

    /**
     * Forgets a deleted work in the running engine, or in the saved state when the overlay is not running.
     * The stored-state path is synchronous so a following reload (or app restart) can never observe stale opinions.
     */
    static void forget(Context context, Store store, String title) {
        var overlay = MuseOverlay.active;
        if (overlay != null && overlay.autonomy() != null) { overlay.autonomy().forgetWork(title); return; }
        forgetStoredWork(store, title);
    }

    /**
     * Synchronous stored-state purge for work deletion and for Store.deleteWorkEntries (overlay may not be running).
     * Writes back whenever the serialized state changed, which includes opinion-ledger/interest removal without any
     * memory node count change.
     */
    static void forgetStoredWork(Store store, String title) {
        if (store == null || title == null || title.isBlank()) return;
        try {
            long epoch = store.clearEpoch();
            String saved = store.narrative().read(KEY);
            if (saved == null || saved.isEmpty()) return;
            var engine = AutonomyState.load(config(store.context()), null, saved);
            AutonomyState.forgetWork(engine, title);
            // FULL preserves exactly what was already persisted (the loaded engine holds no new screen text) and
            // avoids the untouched-engine early return of limited retention discarding an opinions-only state.
            String cleaned = AutonomyState.save(engine, AutonomyState.Retention.FULL);
            if (!cleaned.equals(saved) && store.clearEpoch() == epoch) store.narrative().write(KEY, cleaned);
        } catch (RuntimeException ignored) { /* nothing saved to change */ }
    }

    /** Synchronous stored-state purge for a deleted memory row (Store deletion hook, overlay-independent). */
    static void forgetStoredText(Store store, String deletedText) {
        if (store == null || deletedText == null || deletedText.isBlank()) return;
        try {
            long epoch = store.clearEpoch();
            String saved = store.narrative().read(KEY);
            if (saved == null || saved.isEmpty()) return;
            var engine = AutonomyState.load(config(store.context()), null, saved);
            AutonomyState.forgetText(engine, deletedText);
            String cleaned = AutonomyState.save(engine, AutonomyState.Retention.FULL);
            if (!cleaned.equals(saved) && store.clearEpoch() == epoch) store.narrative().write(KEY, cleaned);
        } catch (RuntimeException ignored) { /* nothing saved to change */ }
    }

    /** Debug summary without screen text. */
    void summary(java.util.function.Consumer<String> out) {
        worker.execute(() -> {
            if (engine == null) return;
            var s = engine.emotion.state;
            String text = String.format(java.util.Locale.ROOT,
                    "自律人格 v3 · 会話 %s · 勢い %.2f · 気分 v%.2f a%.2f · 好奇心 %.2f · 疲れ %.2f · 意見 %d · 関心 %d · 保留話題 %d · 記憶 %d",
                    engine.conversation.s.arc, engine.conversation.s.momentum, s.moodValence, s.moodArousal, s.curiosity, s.fatigue,
                    engine.opinion.activeList().size(), engine.interest.interests.size(), engine.topicBuffer.activeCount(), engine.memory.nodes.size())
                    + "\n" + costGate.summary();
            main.post(() -> out.accept(text));
        });
    }

    /** Phase 9: API cost gate counters (no screen text, no keys). */
    String costSummary() { return costGate.summary(); }

    /** True while one observation step is still running (used as Turbo frame backpressure). */
    boolean busy() { return busy.get(); }

    void close() {
        if (closed) return;
        closed = true;
        long epoch = openedEpoch;
        worker.execute(() -> { if (!discarded && store.clearEpoch() == epoch) save(true); });
        worker.shutdown();
    }

    /**
     * E2E-003: stop without writing anything. Queued/in-flight workers fail closed through {@link #closed} and
     * {@link #stale()}, so a full wipe followed by the asynchronous onDestroy cannot recreate autonomy:v3.
     */
    void discard() {
        discarded = true;
        closed = true;
        worker.shutdownNow();
    }

    /** Phase 10: co-viewing observations and shared moments feed the same episodic memory used by the tabs and chat. */
    private void recordObservationMemory(AutonomyBridge.Observation o) {
        if (o == null || !o.permitted()) return;
        try {
            long wall = o.wallMs() > 0 ? o.wallMs() : System.currentTimeMillis();
            String work = o.work() == null ? "" : o.work();
            String screen = clipMemory(o.screenText(), 180);
            String sub = clipMemory(o.subtitle(), 120);
            if (Rules.confidential(screen + " " + sub + " " + o.userText())) return;
            if (o.userText() != null && !o.userText().isBlank()) {
                memory.observeTurn("user", o.userText(), wall, work, "");
                memory.remember("EPISODIC", o.userText(), dev.engawa.episodic.MemoryRecord.Provenance.USER_STATED, work,
                        "", "", 60, 100, "", "", 0, wall, "turn:" + wall);
            } else if (!screen.isBlank() || !sub.isBlank()) {
                memory.observeTurn("scene", (screen + " " + sub).strip(), wall, work, "");
            }
            boolean outcome = PerceptionRules.outcome(screen + " " + sub) != PerceptionRules.Outcome.NONE;
            boolean important = o.packet() != null && o.packet().importance() >= .7;
            String text = (screen + (sub.isEmpty() ? "" : " / 字幕 " + sub)).strip();
            if (!text.isBlank() && (outcome || important) && (wall - lastMemoryRememberAt >= 30_000 || !text.equals(lastMemoryRememberText))) {
                lastMemoryRememberAt = wall;
                lastMemoryRememberText = text;
                memory.remember("SHARED_EXPERIENCE", clipMemory(text, 200),
                        dev.engawa.episodic.MemoryRecord.Provenance.OBSERVED, work, "", "", outcome ? 70 : 55, 70,
                        "", "", 0, wall, "observe:" + o.frameHash());
            }
        } catch (RuntimeException ignored) {}
    }

    private static String clipMemory(String text, int max) {
        if (text == null) return "";
        String s = text.strip();
        return s.length() <= max ? s : s.substring(0, max);
    }

    private void step(AutonomyBridge.Observation o) {
        if (engine == null || stale() || closed) return;
        recordObservationMemory(o);
        double now = Math.max(engine.lastT, o.wallMs() / 1000.0);
        String session = sessions.at(o.app(), o.work(), o.wallMs());
        PerceptionPacket.Packet packet = o.packet();
        AutonomyTypes.Decision decision;
        if (PerceptionIntegration.abstains(packet)) {
            // Visual/audio contradiction: no engine step, no memory node, no model call, no prediction settlement.
            // Only a neutral attentive look reaches the overlay (curious_lean); the caller already skipped storyLink.
            var state = engine.emotion.state;
            decision = PerceptionIntegration.abstainDecision(new PerceptionIntegration.PacketContext("abstain_" + (++seq), now,
                    session, engine.conversation.s.momentum, state.moodValence, state.moodArousal, engine.conversation.s.arc), packet);
        } else {
            try {
                decision = engine.step(AutonomyBridge.tick(o, session, now, ++seq), List.of(), List.of()).decision();
            } catch (RuntimeException broken) {
                return;
            }
        }
        final AutonomyTypes.Decision reviewed = coViewingReview(o, decision);
        main.post(() -> { if (!closed && !stale()) stage.perform(reviewed, o); });
        long wall = System.currentTimeMillis();
        if (wall - lastSave >= SAVE_EVERY_MS) save(false);
    }

    /** Phase 8 item 4: co-viewing review after the engine decision; user replies are never modified. */
    private AutonomyTypes.Decision coViewingReview(AutonomyBridge.Observation o, AutonomyTypes.Decision d) {
        if (d == null) return null;
        boolean userReply = userTurn || (o.userText() != null && !o.userText().isBlank());
        if (userReply) return d;
        boolean outcome = PerceptionRules.outcome((o.screenText() == null ? "" : o.screenText()) + " "
                + (o.subtitle() == null ? "" : o.subtitle())) != PerceptionRules.Outcome.NONE;
        var context = new CoViewingDirector.Context(o.activity(), "", outcome, o.mediaDialogue(), o.tense(),
                o.userSpeaking(), false, false);
        var review = director.review(o.wallMs(), d, context);
        if (review.adjusted()) return review.decision();
        if (d.emitsText()) director.record(o.wallMs(), d.text(), o.activity());
        return d;
    }

    private void save(boolean closing) {
        if (engine == null || discarded || stale() || (!closing && closed)) return;
        try {
            String state = AutonomyState.save(engine, retention(store));
            if (state == null || state.isEmpty()) return;
            if (stale()) return;
            store.narrative().write(KEY, state);
            lastSave = System.currentTimeMillis();
        } catch (RuntimeException storage) { /* next save retries */ }
    }

    private AutonomyEngine.Model model() {
        return new AutonomyEngine.Model() {
            @Override public Reply think(JSONObject context, String model, boolean allowed) {
                // User turns are answered by the conversation panel; a second model reply would double the cost.
                if (!allowed || userTurn || !cloudAllowed(store)) return new Reply(null, false);
                // Phase 9 item 7: simple/repeated/known moments stay on-device; important/new/uncertain ones ask the API.
                var costDecision = costGate.decide(costInputs(current));
                if (costDecision.saved()) return new Reply(null, false);
                String picture = Ai.cloudImage(store) && store.flag("observeVision") ? image : "";
                // Phase 10: recall from the shared memory store (backend follows memorySearchMode) right before the call.
                String memoryNote = "";
                try {
                    var seen = current;
                    if (seen != null && seen.permitted()) {
                        String q = ((seen.userText() == null ? "" : seen.userText()) + " "
                                + (seen.subtitle() == null ? "" : seen.subtitle()) + " "
                                + clipMemory(seen.screenText(), 160)).strip();
                        if (!q.isEmpty())
                            memoryNote = memory.promptContext(q, seen.work() == null ? "" : seen.work(), "",
                                    System.currentTimeMillis(), 4, null);
                    }
                } catch (RuntimeException ignored) {}
                String timelineNote = "";
                try {
                    timelineNote = EventTimeline.get(store.context()).promptContext(android.os.SystemClock.uptimeMillis(), Long.MAX_VALUE, 6);
                } catch (RuntimeException ignored) {}
                String prompt = AutonomyBridge.canonical(context) + predictionNote
                        + (memoryNote == null || memoryNote.isBlank() ? "" : "\n記憶（参考・推測は未確認）:\n" + memoryNote)
                        + (timelineNote == null || timelineNote.isBlank() ? "" : "\n共通イベント（推測は未確認）:\n" + timelineNote);
                String raw = call(new Ai.Request("think", prompt, "", "", picture,
                        picture.isEmpty() ? ApiUsage.SPONTANEOUS : ApiUsage.SCREEN));
                var seen = current;
                if (raw != null && seen != null && !predictionNote.isEmpty()) main.post(() -> { if (!closed) stage.thought(raw, seen); });
                return raw == null ? new Reply(null, false) : new Reply(AutonomyBridge.parse(raw), true);
            }

            @Override public Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean allowed) {
                if (!allowed || !cloudAllowed(store)) return new Reply(null, false);
                JSONObject payload = new JSONObject();
                try { payload.put("recent_memories", nodes).put("active_opinions", opinions); }
                catch (org.json.JSONException impossible) { return new Reply(null, false); }
                String raw = call(new Ai.Request("reflect", AutonomyBridge.canonical(payload), "", "", "", ApiUsage.MEMORY));
                return raw == null ? new Reply(null, false) : new Reply(AutonomyBridge.parse(raw), true);
            }
        };
    }

    /** Inputs for {@link ApiCostGate} from the moment already observed; no content is sent anywhere on a local gate. */
    private ApiCostGate.Inputs costInputs(AutonomyBridge.Observation o) {
        long now = android.os.SystemClock.uptimeMillis();
        if (o == null) return new ApiCostGate.Inputs(now, "", "", 0, List.of(), .5, .5, false, false, false, false,
                false, false, false, false);
        var packet = o.packet();
        String eventType = packet == null ? "" : packet.eventType();
        double novelty = packet == null ? .4 : packet.novelty();
        double importance = packet == null
                ? (PerceptionRules.outcome((o.screenText() == null ? "" : o.screenText()) + " "
                + (o.subtitle() == null ? "" : o.subtitle())) != PerceptionRules.Outcome.NONE ? .75 : .3)
                : packet.importance();
        if (packet == null) {
            String text = (o.screenText() == null ? "" : o.screenText()) + " " + (o.subtitle() == null ? "" : o.subtitle());
            var outcome = PerceptionRules.outcome(text);
            if (outcome == PerceptionRules.Outcome.WIN) eventType = "victory_or_clear";
            else if (outcome == PerceptionRules.Outcome.LOSS) eventType = "defeat_or_ko";
            else if (PerceptionRules.bossWarning(text)) eventType = "boss_or_entity_enter";
            else if (PerceptionRules.lowHealth(text)) eventType = "hud_hp_critical";
        }
        boolean contradiction = packet != null && packet.abstainDueToConflict();
        boolean uncertain = packet != null && packet.uncertainty() >= .7;
        boolean memoryLink = o.storyPos() >= 0 || (o.evidence() != null && !o.evidence().isEmpty());
        boolean complex = o.resolvedQuestion() != null && !o.resolvedQuestion().isBlank();
        boolean audioHighlight = "audio_only_highlight".equals(eventType);
        boolean clearNonverbal = audioHighlight || "scene_cut".equals(eventType) || "hud_oscillation".equals(eventType);
        return new ApiCostGate.Inputs(now, eventType, o.screenText() == null ? "" : o.screenText(), o.frameHash(),
                o.entities(), novelty, importance, false, contradiction, complex, false, memoryLink, uncertain,
                clearNonverbal, audioHighlight);
    }

    /** Blocks the worker (never the main thread) until the existing client answers; null when nothing was sent. */
    private String call(Ai.Request request) {
        var done = new CountDownLatch(1);
        var answer = new AtomicReference<String>();
        main.post(() -> {
            if (closed || !stage.mayCall()) { done.countDown(); return; }
            stage.callStarted();
            var job = Ai.run(store, request, ignored -> {}, text -> { answer.set(text); stage.callFinished(true); done.countDown(); },
                    error -> { stage.callFinished(false); done.countDown(); });
            if (job == null) done.countDown();
        });
        try { done.await(60, TimeUnit.SECONDS); } catch (InterruptedException stop) { Thread.currentThread().interrupt(); }
        return answer.get();
    }
}
