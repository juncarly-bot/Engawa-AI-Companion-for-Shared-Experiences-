package dev.muse.plus;

import android.content.Context;
import android.os.BatteryManager;
import android.os.Debug;
import android.os.PowerManager;
import android.os.SystemClock;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import dev.engawa.episodic.MemoryRecord;
import dev.engawa.episodic.RecallResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Assume;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

/**
 * Phase 7 integrated real-time companion trial on Android 15 (wall-clock soak for 15 / 31 / 61 minutes).
 *
 * Runs the Phase 10 runtime stack together in real time with an offline counting model (no network, no paid API):
 * the v3 persona engine with perception hygiene and the PersonalityLayer budgets/pending queue (as attached by
 * AutonomyHost), NarrativeMemory + NarrativeLink, CoViewingDirector, PerceptionPacket, the shared CompanionMemory
 * facade over Android SQLite (episodic search mode), the gzipped CommonEvent EventTimeline, AdaptiveTurbo pacing and
 * RuntimeBudget. Every minute PSS / Java / native heap, decisions, speech suppressions, memory and timeline counts are
 * written to Download/engawa-phase7/trial_*.txt and logcat (tag EngawaPhase7).
 * Skipped unless engawaTrial=true is passed by the runner.
 */
@RunWith(AndroidJUnit4.class)
public class Phase10EndToEndTrialDeviceTest {
    private static final class CountingModel implements AutonomyEngine.Model {
        final AtomicInteger requests = new AtomicInteger();
        final AtomicInteger actualCalls = new AtomicInteger();
        @Override public Reply think(org.json.JSONObject context, String model, boolean allowed) {
            requests.incrementAndGet();
            return new Reply(null, false); // offline: local fallback; no API request is made
        }
        @Override public Reply reflect(org.json.JSONArray nodes, org.json.JSONArray opinions, String model, boolean allowed) {
            requests.incrementAndGet();
            return new Reply(null, false);
        }
    }

    private record Scene(String activity, String text, String subtitle, String cue, boolean dialogue, boolean tense, String audio) {}

    private static Scene scene(int frame) {
        int phase = (frame / 20) % 4;
        int step = frame % 20;
        if (phase == 0) {
            String[] texts = {"ステージ1 開始", "SCORE 1200", "STAGE CLEAR! 勝利", "GAME OVER 敗北", "ボス出現 WARNING:BOSS"};
            String text = texts[step % texts.length];
            String cue = text.contains("STAGE CLEAR") ? "win" : text.contains("GAME OVER") ? "loss" : "none";
            String audio = text.contains("STAGE CLEAR") ? "歓声" : text.contains("ボス出現") ? "警報音" : "会話";
            return new Scene("ゲーム", text, "", cue, step % 5 == 4, false, audio);
        }
        if (phase == 1) {
            String[] texts = {"第3話 港の別れ", "「行かないで」とミナが言った", "波の音だけが聞こえる", "灯台の明かりが消えた"};
            String text = texts[step % texts.length];
            boolean dialogue = step % 4 == 1, tense = step % 4 == 3;
            String cue = dialogue ? "none" : tense ? "surprise" : "sad";
            String audio = dialogue ? "会話" : step % 4 == 2 ? "音楽" : "";
            return new Scene("動画", text, "", cue, dialogue, tense, audio);
        }
        if (phase == 2) {
            String[] texts = {"第4章 灯台の秘密", "静かな読書の時間", "ページをめくる音", "文章に集中している"};
            return new Scene("読書", texts[step % texts.length], "", "none", false, false, "");
        }
        String[] texts = {"数学 第5問", "集中して解く", "ノートに式を書く", "残り3問"};
        return new Scene("勉強", texts[step % texts.length], "", "none", false, false, "");
    }

    /** In-memory gzip JSONL persistence for the trial timeline (flush/reload is still exercised on device). */
    private static final class MapStore implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        @Override public String read(String key) { return map.get(key); }
        @Override public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        @Override public void delete(String key) { map.remove(key); }
        @Override public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            return out;
        }
    }

    @Test public void integratedRealTimeTrial() throws Exception {
        var args = InstrumentationRegistry.getArguments();
        Assume.assumeTrue("engawaTrial runner argument", "true".equals(args.getString("engawaTrial")));
        int minutes = Math.max(1, Integer.parseInt(args.getString("engawaTrialMinutes", "15")));
        var ins = InstrumentationRegistry.getInstrumentation();
        Context context = ins.getTargetContext();

        // Shared long-term memory facade (real Android SQLite via AndroidSqliteStore; episodic search mode for the trial).
        CompanionMemory memory = CompanionMemory.get(context);
        memory.awaitReady(8000);
        assertTrue("shared CompanionMemory ready: " + memory.lastError(), memory.isReady());
        String previousSearchMode = memory.searchMode();
        memory.setSearchMode(CompanionMemory.MODE_EPISODIC);

        AutonomyConfig config = AutonomyHost.config(context);
        config.perception_hygiene = true;
        var model = new CountingModel();
        var engine = new AutonomyEngine(config, model);
        // Same runtime defaults as AutonomyHost: personality budgets + pending queue attached to the v3 engine.
        engine.personalityLayer(new PersonalityLayer(true, true));
        var narrativeStore = new MapStore();
        var narrative = new NarrativeMemory(narrativeStore);
        var link = new NarrativeLink();
        var sessions = new AutonomyBridge.Sessions();
        var director = new CoViewingDirector();
        var timelineStore = new MapStore();
        var timeline = new EventTimeline(timelineStore);
        var turbo = new AdaptiveTurbo();
        var budget = new RuntimeBudget();
        PowerManager power = context.getSystemService(PowerManager.class);
        BatteryManager battery = context.getSystemService(BatteryManager.class);

        int[] pixels = new int[64 * 36];
        for (int i = 0; i < pixels.length; i++) pixels[i] = 0xff101820 + (i * 2654435761L > 0 ? 0x00040506 : 0);
        var stats = VisualStats.analyze(pixels, 64, 36);
        var ref = NarrativeMemory.ref("灯火の島・第1話");

        long wall = System.currentTimeMillis();
        long start = SystemClock.elapsedRealtime(), nextFrame = start, minuteMark = start;
        long deadlineMs = minutes * 60_000L;
        int frames = 0, engineSteps = 0, decisions = 0, spoken = 0, speechCandidates = 0, bodyOnly = 0;
        int repeatSuppressed = 0, interruptGuards = 0, quietBody = 0, memoryBackedKept = 0;
        int memoryWrites = 0, memoryFailures = 0, recallRuns = 0, recallHits = 0, timelineEvents = 0, timelineRejected = 0;
        int adaptiveBurst = 0, adaptiveNormal = 0, adaptiveStatic = 0, adaptiveSlow = 0, budgetUpdates = 0;
        long engineNanos = 0, engineMaxNanos = 0;
        long memoryNanos = 0, memoryMaxNanos = 0, recallNanos = 0, recallMaxNanos = 0;
        long warmPss = 0, warmJava = 0, warmNative = 0, finalPss = 0, finalJava = 0, finalNative = 0;
        int longHash = 0x13572468;
        String previousText = "";
        RuntimeBudget.Outputs budgetOut = null;
        try {
            while (SystemClock.elapsedRealtime() - start < deadlineMs) {
                long nowElapsed = SystemClock.elapsedRealtime();
                if (nowElapsed < nextFrame) {
                    SystemClock.sleep(Math.min(100, nextFrame - nowElapsed));
                } else {
                    nextFrame += 3000;
                    Scene scene = scene(frames);
                    wall += 3000;
                    longHash = longHash * 1103515245 + 12345;
                    List<AutonomyTypes.AudioEvent> audio = scene.audio().isEmpty() ? List.of()
                            : List.of(new AutonomyTypes.AudioEvent(scene.audio(), .75, 1.0));
                    var packet = PerceptionPacket.build(wall, "trial", scene.activity(), scene.text(), scene.subtitle(),
                            longHash, longHash - 1, stats, audio, SileroVadGate.State.unavailable(), "", List.of("ミナ"),
                            scene.cue(), -45, false);
                    String work = ref.title();

                    // Common-event timeline ingestion (only when something changed in the scene).
                    if (!scene.text().equals(previousText)) {
                        long mediaMs = Math.max(0, nowElapsed - start);
                        JSONObject attrs = new JSONObject().put("text", scene.text()).put("work_id", work);
                        CommonEvent event = new CommonEvent("trial:" + frames, "session:" + work,
                                scene.dialogue() ? "asr_segment" : "visual_object", mediaMs, mediaMs,
                                scene.dialogue() ? "asr" : "ocr", scene.dialogue() ? 0.72 : 0.7, List.of(), attrs,
                                List.of(), null, "trial-v1", "observed", null, null);
                        if (timeline.offer(event, wall, wall) == EventTimeline.Offer.ACCEPTED) timelineEvents++;
                        else timelineRejected++;
                    }

                    // Long-term memory: one durable episode per minute + a recall probe every 2 minutes.
                    if (frames % 20 == 0) {
                        long t0 = System.nanoTime();
                        int minute = frames / 20;
                        String text = "第" + (minute / 4 + 1) + "話 共同体験 " + minute + " 分目 灯火の島 で ミナと "
                                + (minute % 7 + 2) + " 人で見た場面";
                        long id = memory.remember("episodic", text, MemoryRecord.Provenance.OBSERVED, work, "ミナ",
                                "p:" + work + ":ミナ", 70, 95, "", "", mediaMs(minute), wall, "trial:" + minute);
                        long ns = System.nanoTime() - t0;
                        memoryNanos += ns;
                        memoryMaxNanos = Math.max(memoryMaxNanos, ns);
                        if (id > 0) memoryWrites++; else memoryFailures++;
                        if (minute >= 1) {
                            long r0 = System.nanoTime();
                            RecallResult recall = memory.search("灯火の島 共同体験 " + (minute - 1) + " 分目 ミナ", work, "", wall, 4);
                            long rns = System.nanoTime() - r0;
                            recallNanos += rns;
                            recallMaxNanos = Math.max(recallMaxNanos, rns);
                            recallRuns++;
                            if (recall != null) recallHits += recall.hits.size();
                        }
                    }

                    // AdaptiveTurbo observation cadence decision (same signals shape as MuseOverlay.turboSignals).
                    long atMs = SystemClock.uptimeMillis();
                    // A scene change every 10 frames (30 s) with static pages in between, mirroring MuseOverlay's
                    // coarse ScreenChangeAnalyzer/dHash triggers (not every text line is a visual trigger).
                    boolean sceneChange = frames % 10 == 0;
                    boolean audioTrigger = sceneChange && !scene.audio().isEmpty();
                    boolean visualTrigger = sceneChange && (scene.tense() || scene.cue().equals("win") || scene.cue().equals("loss")
                            || scene.text().contains("WARNING"));
                    boolean important = sceneChange && scene.cue().equals("win");
                    boolean unchanged = !sceneChange;
                    boolean conserve = budgetOut != null && budgetOut.conserveBattery();
                    boolean thermalWarning = budgetOut != null && (budgetOut.tier() == RuntimeBudget.Tier.MODERATE
                            || budgetOut.tier() == RuntimeBudget.Tier.SEVERE);
                    var signals = new AdaptiveTurbo.Signals(audioTrigger, visualTrigger, important, unchanged, conserve,
                            thermalWarning, false, false);
                    long delay = turbo.next(0, signals, atMs);
                    String mode = AdaptiveTurbo.mode(signals, delay);
                    if (delay == AdaptiveTurbo.BURST_MS) adaptiveBurst++;
                    else if (delay >= AdaptiveTurbo.STATIC_FIRST_MS && !AdaptiveTurbo.mustSlow(signals)) adaptiveStatic++;
                    else if (AdaptiveTurbo.mustSlow(signals)) adaptiveSlow++;
                    else adaptiveNormal++;
                    previousText = scene.text();

                    narrative.bind(ref, "dev.muse.trial", scene.activity(), scene.text(), wall);
                    var story = link.frame(narrative, "dev.muse.trial", scene.text(), "", wall);
                    var o = new AutonomyBridge.Observation(wall, 20, "dev.muse.trial", work, scene.activity(),
                            scene.text(), scene.subtitle(), longHash, audio, "", false, scene.dialogue(), scene.tense(),
                            true, List.of("ミナ"), "").withStory(story).withPacket(packet);
                    long t0 = System.nanoTime();
                    var decision = engine.step(AutonomyBridge.tick(o, sessions.at("dev.muse.trial", work, wall),
                            wall / 1000.0, ++engineSteps), List.of(), List.of()).decision();
                    boolean outcome = PerceptionRules.outcome(scene.text() + " " + scene.subtitle()) != PerceptionRules.Outcome.NONE;
                    var review = director.review(wall, decision, new CoViewingDirector.Context(scene.activity(), scene.cue(),
                            outcome, scene.dialogue(), scene.tense(), false, false, false));
                    long ns = System.nanoTime() - t0;
                    engineNanos += ns;
                    engineMaxNanos = Math.max(engineMaxNanos, ns);
                    decisions++;
                    if (decision.emitsText()) speechCandidates++;
                    if (review.adjusted()) {
                        switch (review.code()) {
                            case "COVIEW_REPEAT_OPENING", "COVIEW_REPEAT_TEXT" -> repeatSuppressed++;
                            case "COVIEW_INTERRUPT_GUARD" -> interruptGuards++;
                            case "COVIEW_QUIET_BODY" -> quietBody++;
                            case "COVIEW_BODY_ONLY" -> bodyOnly++;
                            default -> { }
                        }
                    } else if (review.decision().emitsText()) {
                        spoken++;
                        director.record(wall, review.decision().text(), scene.activity());
                        if (review.memoryBacked()) memoryBackedKept++;
                    }
                    frames++;
                }
                long elapsedNow = SystemClock.elapsedRealtime();
                if (elapsedNow - minuteMark >= 60_000) {
                    minuteMark = elapsedNow;
                    long minute = (elapsedNow - start) / 60_000;
                    // RuntimeBudget inputs: real device thermal / power-save / battery (not mocked).
                    int charge = battery == null ? -1 : battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY);
                    budgetOut = budget.step(elapsedNow, new RuntimeBudget.Inputs(power.getCurrentThermalStatus(),
                            power.isPowerSaveMode(), charge, power.isInteractive(), false, false));
                    budgetUpdates++;
                    Runtime rt = Runtime.getRuntime();
                    long javaKb = (rt.totalMemory() - rt.freeMemory()) / 1024;
                    Debug.MemoryInfo mi = new Debug.MemoryInfo();
                    Debug.getMemoryInfo(mi);
                    long pss = mi.getTotalPss();
                    long nativeKb = Debug.getNativeHeapAllocatedSize() / 1024;
                    String progress = String.format(Locale.ROOT,
                            "trial_progress minute=%d frames=%d engineSteps=%d decisions=%d spoken=%d speechCandidates=%d "
                                    + "bodyOnly=%d repeatSuppressed=%d interruptGuards=%d quietBody=%d memoryBackedKept=%d "
                                    + "memoryWrites=%d memoryFailures=%d recallRuns=%d recallHits=%d timelineEvents=%d "
                                    + "timelineRejected=%d adaptiveBurst=%d adaptiveNormal=%d adaptiveStatic=%d adaptiveSlow=%d "
                                    + "budgetTier=%s thermal=%d charge=%d pssKb=%d javaKb=%d nativeKb=%d "
                                    + "engineMeanMs=%.3f modelRequests=%d actualApiCalls=%d actualCostUsd=0.0",
                            minute, frames, engineSteps, decisions, spoken, speechCandidates, bodyOnly, repeatSuppressed,
                            interruptGuards, quietBody, memoryBackedKept, memoryWrites, memoryFailures, recallRuns,
                            recallHits, timelineEvents, timelineRejected, adaptiveBurst, adaptiveNormal, adaptiveStatic,
                            adaptiveSlow, budgetOut.tier(), power.getCurrentThermalStatus(), charge, pss, javaKb, nativeKb,
                            engineNanos / 1e6 / Math.max(1, decisions), model.requests.get(), model.actualCalls.get());
                    Phase7Metrics.write("trial_progress", progress);
                    System.out.println("EngawaPhase10 " + progress);
                    if (minute == 2) { warmPss = pss; warmJava = javaKb; warmNative = nativeKb; }
                    finalPss = pss; finalJava = javaKb; finalNative = nativeKb;
                }
            }
            long elapsed = SystemClock.elapsedRealtime() - start;
            memory.flush();
            memory.awaitReady(3000);
            timeline.flush();
            // Timeline persistence check: reload the gzip JSONL blob through a fresh timeline instance.
            long timelinePersistedBytes = timelineStore.map.getOrDefault(EventTimeline.KEY, "").length();
            var reloaded = new EventTimeline(timelineStore);
            int timelineReloaded = reloaded.size();
            String rel = memory.relationshipSummary();
            long engineBytes = AutonomyState.save(engine, new AutonomyState.Retention(true, false))
                    .getBytes(StandardCharsets.UTF_8).length;
            String line = String.format(Locale.ROOT,
                    "trial_final device=%s sdk=%d minutes=%d elapsedMs=%d frames=%d engineSteps=%d decisions=%d spoken=%d "
                            + "speechCandidates=%d bodyOnly=%d repeatSuppressed=%d interruptGuards=%d quietBody=%d "
                            + "memoryBackedKept=%d memoryWrites=%d memoryFailures=%d recallRuns=%d recallHits=%d "
                            + "timelineEvents=%d timelineRejected=%d adaptiveBurst=%d adaptiveNormal=%d adaptiveStatic=%d "
                            + "adaptiveSlow=%d budgetUpdates=%d modelRequests=%d actualApiCalls=%d actualCostUsd=0.0 "
                            + "engineMeanMs=%.4f engineMaxMs=%.3f memoryMeanMs=%.3f memoryMaxMs=%.3f recallMeanMs=%.3f "
                            + "recallMaxMs=%.3f engineBytes=%d warmPssKb=%d finalPssKb=%d warmJavaKb=%d finalJavaKb=%d "
                            + "warmNativeKb=%d finalNativeKb=%d memoryReady=%s relationshipChars=%d timelinePersistedBytes=%d "
                            + "timelineReloaded=%d",
                    android.os.Build.MODEL, android.os.Build.VERSION.SDK_INT, minutes, elapsed, frames, engineSteps,
                    decisions, spoken, speechCandidates, bodyOnly, repeatSuppressed, interruptGuards, quietBody,
                    memoryBackedKept, memoryWrites, memoryFailures, recallRuns, recallHits, timelineEvents,
                    timelineRejected, adaptiveBurst, adaptiveNormal, adaptiveStatic, adaptiveSlow, budgetUpdates,
                    model.requests.get(), model.actualCalls.get(), engineNanos / 1e6 / Math.max(1, decisions),
                    engineMaxNanos / 1e6, memoryNanos / 1e6 / Math.max(1, memoryWrites + memoryFailures), memoryMaxNanos / 1e6,
                    recallNanos / 1e6 / Math.max(1, recallRuns), recallMaxNanos / 1e6, engineBytes, warmPss, finalPss,
                    warmJava, finalJava, warmNative, finalNative, memory.isReady(), rel.length(), timelinePersistedBytes,
                    timelineReloaded);
            Phase7Metrics.write("trial_final", line);
            System.out.println("EngawaPhase10 " + line);
            assertTrue("real-time trial elapsed " + elapsed + " ms for " + minutes + " min", elapsed >= deadlineMs - 1000);
            assertTrue("all scenes were evaluated: frames=" + frames, frames >= minutes * 20 - 10 && decisions == frames);
            assertTrue("frame pacing stayed near 3 s: frames=" + frames, frames <= minutes * 20 + 5);
            assertEquals("offline trial makes no paid API calls", 0, model.actualCalls.get());
            assertTrue("engine state stays small: " + engineBytes, engineBytes < 2_000_000);
            assertTrue("memory writes succeeded: " + memoryWrites + " failures=" + memoryFailures,
                    memoryWrites >= minutes - 1 && memoryFailures == 0);
            assertTrue("recall probes return stored memories: runs=" + recallRuns + " hits=" + recallHits, recallRuns > 0 && recallHits > 0);
            assertTrue("timeline received runtime events", timelineEvents > 0);
            assertTrue("timeline gzip JSONL blob persisted", timelinePersistedBytes > 0);
            assertEquals("timeline reload keeps every accepted event", timelineEvents, timelineReloaded);
            assertTrue("memory relationship summary populated", rel != null && !rel.isEmpty());
            assertTrue("adaptive pacing exercised", adaptiveBurst > 0 && (adaptiveNormal + adaptiveStatic + adaptiveSlow) > 0);
            if (warmPss > 0) {
                assertTrue("PSS growth after warmup " + (finalPss - warmPss) + " KB", finalPss - warmPss < 96 * 1024);
                assertTrue("Java heap growth " + (finalJava - warmJava) + " KB", finalJava - warmJava < 48 * 1024);
                assertTrue("native heap growth " + (finalNative - warmNative) + " KB", finalNative - warmNative < 64 * 1024);
            }
        } finally {
            try { memory.setSearchMode(previousSearchMode); } catch (RuntimeException ignored) {}
        }
    }

    private static long mediaMs(int minute) { return minute * 1000L; }
}
