package dev.muse.plus;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;
import javax.sound.sampled.AudioFormat;
import javax.sound.sampled.AudioInputStream;
import javax.sound.sampled.AudioSystem;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Engawa End-to-End Shared Experience Lab - JVM media harness.
 *
 * Executes product pure-Java code (extracted from a specific git ref via `git archive`) on the
 * lab's real-media pack: decoded PNG pixels, 16 kHz PCM WAV blocks, authored OCR/ASR proxy tracks
 * and scripted model story notes. The Android host (MuseOverlay/AutonomyHost/PlaybackService) cannot
 * run on the JVM; this harness mirrors the v3 decision path's documented call order and records which
 * parts are host-adapter behaviour. See RUNNER/CALL_MAPPING.md.
 *
 * Modes:
 *   scenarios <inputs.json> <out.json> <product_assets_dir>
 *
 * No network access, no paid API, no sealed data.
 */
public final class E2EHarness {
    static final String HARNESS = "e2e";
    static final int SAMPLE_RATE = 16000;
    static Path labRoot;

    public static void main(String[] args) throws Exception {
        if (args.length < 4 || !"scenarios".equals(args[0])) {
            System.err.println("usage: scenarios <inputs.json> <out.json> <product_assets_dir>");
            System.exit(2);
        }
        Path inputsPath = Paths.get(args[1]).toAbsolutePath();
        Path outPath = Paths.get(args[2]).toAbsolutePath();
        Path assetsDir = Paths.get(args[3]).toAbsolutePath();
        labRoot = inputsPath.getParent().getParent();
        JSONObject inputs = new JSONObject(Files.readString(inputsPath, StandardCharsets.UTF_8));
        Path configPath = assetsDir.resolve("autonomy").resolve("v3_optimized_config.json");
        String configJson = Files.exists(configPath) ? Files.readString(configPath, StandardCharsets.UTF_8) : "";
        AutonomyConfig config = configJson.isBlank() ? null : AutonomyConfig.v3(configJson);

        JSONArray results = new JSONArray();
        long cpu0 = cpuNanos();
        for (int i = 0; i < inputs.getJSONArray("scenarios").length(); i++) {
            JSONObject sc = inputs.getJSONArray("scenarios").getJSONObject(i);
            JSONObject res;
            try {
                res = new ScenarioRunner(sc, config).run();
            } catch (Throwable t) {
                res = new JSONObject().put("id", sc.optString("id")).put("fatal", t.getClass().getSimpleName() + ": " + t.getMessage());
                res.put("stack", stackTail(t));
            }
            results.put(res);
        }
        JSONObject out = new JSONObject();
        out.put("harness", HARNESS);
        out.put("schema", "engawa-e2e-trace/1.0");
        out.put("scenarios", results);
        JSONObject jvm = new JSONObject();
        jvm.put("cpu_ms", Math.round((cpuNanos() - cpu0) / 1_000_000.0 * 100) / 100.0);
        jvm.put("heap_used_bytes_end", Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        jvm.put("max_heap_bytes", Runtime.getRuntime().maxMemory());
        jvm.put("java_version", System.getProperty("java.version"));
        out.put("jvm", jvm);
        Files.writeString(outPath, out.toString(), StandardCharsets.UTF_8);
        System.err.println("[E2EHarness] wrote " + results.length() + " scenario traces -> " + outPath);
    }

    static long cpuNanos() {
        try {
            java.lang.management.ThreadMXBean bean = java.lang.management.ManagementFactory.getThreadMXBean();
            if (bean.isCurrentThreadCpuTimeSupported()) return bean.getCurrentThreadCpuTime();
        } catch (Throwable ignored) { }
        return System.nanoTime();
    }

    static String stackTail(Throwable t) {
        StringBuilder b = new StringBuilder();
        StackTraceElement[] st = t.getStackTrace();
        for (int i = 0; i < Math.min(8, st.length); i++) b.append(st[i]).append(" | ");
        return b.toString();
    }

    // =====================================================================================
    // In-memory persistence (stands in for Android SQLite/SharedPreferences; product
    // NarrativeMemory/Diary/MemoryArchive/Store-row logic is executed unchanged)
    // =====================================================================================
    static final class MemStore implements NarrativeMemory.Persistence {
        final Map<String, String> map = new LinkedHashMap<>();
        public String read(String key) { return map.get(key); }
        public void write(String key, String value) { map.put(key, value == null ? "" : value); }
        public void delete(String key) { map.remove(key); }
        public List<String> keys(String prefix) {
            List<String> out = new ArrayList<>();
            for (String k : map.keySet()) if (k.startsWith(prefix)) out.add(k);
            Collections.sort(out);
            return out;
        }
        long bytes() {
            long n = 0;
            for (Map.Entry<String, String> e : map.entrySet()) n += e.getKey().length() + e.getValue().length();
            return n;
        }
    }

    static final class LocalModel implements AutonomyEngine.Model {
        int thinkCalls, reflectCalls, externalCallsExecuted, allowedThink, allowedReflect;
        boolean offline;
        final List<String> scriptedReplies = new ArrayList<>();
        boolean usedScriptedProxy = false;
        void setReplies(JSONArray arr) {
            scriptedReplies.clear();
            if (arr != null) for (int i = 0; i < arr.length(); i++) scriptedReplies.add(arr.optString(i, ""));
        }
        public AutonomyEngine.Model.Reply think(JSONObject context, String model, boolean externalAllowed) {
            thinkCalls++;
            if (externalAllowed && !offline) allowedThink++;
            // Evaluation policy: never call a paid/external API. Scripted replies are a frozen LLM proxy fixture.
            if (scriptedReplies.isEmpty() || offline) return new AutonomyEngine.Model.Reply(null, false);
            String reply = scriptedReplies.get((thinkCalls - 1) % scriptedReplies.size());
            if (reply == null || reply.isBlank()) return new AutonomyEngine.Model.Reply(null, false);
            usedScriptedProxy = true;
            try {
                String obs = context.optString("observation", "") + " " + context.optString("dominant_cue", "");
                String emotion = "curious", anim = "curious_lean";
                if (obs.contains("STAGE CLEAR") || obs.contains("VICTORY") || obs.contains("BOSS DEFEATED")) { emotion = "happy"; anim = "victory"; }
                else if (obs.contains("負け") || obs.contains("LOSE") || obs.contains("GAME OVER")) { emotion = "sad"; anim = "sad"; }
                JSONObject json = new JSONObject().put("inner_thought", "（スクリプト化された評価用モデル応答）")
                        .put("text", reply).put("intent", "react").put("emotion", emotion).put("animation_hint", anim)
                        .put("urge", 0.9).put("expected_impact", 0.85).put("information_gap", 0.2).put("memory_summary", "");
                return new AutonomyEngine.Model.Reply(json, true);
            } catch (Exception e) {
                return new AutonomyEngine.Model.Reply(null, false);
            }
        }
        public AutonomyEngine.Model.Reply reflect(JSONArray nodes, JSONArray opinions, String model, boolean externalAllowed) {
            reflectCalls++;
            if (externalAllowed && !offline) allowedReflect++;
            return new AutonomyEngine.Model.Reply(null, false);
        }
    }

    // =====================================================================================
    // Scenario host
    // =====================================================================================
    static final class ScenarioRunner {
        final JSONObject sc, profile, oracle;
        final String id, work;
        final boolean narrativeEnabled, wildcardApps, lively, preferSilent, historyFlag;
        final int bubbleSeconds;
        final long wallBase;
        final MemStore store = new MemStore();
        final List<JSONObject> entries = new ArrayList<>();
        final LocalModel model = new LocalModel();
        final AutonomyConfig config;
        NarrativeMemory memory;
        AutonomyEngine engine;
        ContextEngine ctx;
        CoViewingDirector director;
        BodyReflex reflex;
        SoundWindow soundWindow;
        long prevHash;
        String app = "", activity = "自動";
        int seq;
        boolean screenOff, thermalSevere, thermalModerate, networkOnline = true;
        int generation;
        double lastRmsDb = -90;
        String lastSpeechText = "";
        long lastSpeechAt = -1;
        final List<AutonomyTypes.AudioEvent> recentAudio = new ArrayList<>();
        final List<long[]> recentAudioAt = new ArrayList<>();
        long lastSalientAudioAt = -1;
        long bubbleUntil = -1;
        long lastSpeechEmittedAt = -1;
        final StringBuilder bubbleText = new StringBuilder();
        final List<String> recentSpoken = new ArrayList<>();
        final AutonomyBridge.Sessions sessions = new AutonomyBridge.Sessions();
        Object pixelTracker, presenceTracker;
        Class<?> extClass;
        Method extPixelFrame, extResetPixel, extNewPresence, extPresenceTick, extResetPresence;
        boolean extAvailable;
        final JSONArray frames = new JSONArray(), audio = new JSONArray(), acoustics = new JSONArray(),
                asrs = new JSONArray(), speech = new JSONArray(), suppressed = new JSONArray(),
                body = new JSONArray(), probes = new JSONArray(), privacy = new JSONArray(),
                events = new JSONArray(), audioTracks = new JSONArray(), asrInputs = new JSONArray(),
                userEvents = new JSONArray(), deletions = new JSONArray(), restarts = new JSONArray(),
                systemEvents = new JSONArray();
        int framesProcessed, framesSkippedThermal, framesBlockedPrivacy, framesNotPermitted, confidentialBlocked,
                framesFailed, framesSkippedScreenOff, framesCapturedSensitive, exceptions;
        JSONObject lastMemoryDump;
        long scenarioCpuStart;
        long scenarioHeapStart;

        ScenarioRunner(JSONObject sc, AutonomyConfig config) throws Exception {
            this.sc = sc;
            this.oracle = sc.optJSONObject("oracle");
            this.id = sc.getString("id");
            this.profile = sc.optJSONObject("profile") == null ? new JSONObject() : sc.getJSONObject("profile");
            this.work = profile.optString("work", "");
            this.narrativeEnabled = profile.optBoolean("narrative", !work.isEmpty());
            this.wildcardApps = profile.optBoolean("wildcard_apps", true);
            this.lively = profile.optBoolean("lively", true);
            this.preferSilent = profile.optBoolean("prefer_silent", false);
            this.historyFlag = profile.optBoolean("history", false);
            this.bubbleSeconds = profile.optInt("bubble_seconds", 20);
            this.wallBase = sc.optLong("wall_base_ms", 1767225600000L);
            this.config = config;
            model.setReplies(sc.optJSONArray("scripted_llm"));
            this.store.write("__sim_meta", "{}"); // avoid empty-map edge cases in actors; not a product key

            // Optional Phase-9 extension (ScreenChangeAnalyzer / BodyPresence) via reflection.
            try {
                extClass = Class.forName("dev.muse.plus.E2EPhase9Ext", false, E2EHarness.class.getClassLoader());
                extPixelFrame = extClass.getMethod("pixelFrame", Object.class, int[].class, int.class, int.class);
                extResetPixel = extClass.getMethod("resetPixel", Object.class);
                extNewPresence = extClass.getMethod("newPresence");
                extPresenceTick = extClass.getMethod("presenceTick", Object.class, long.class, String.class, String.class,
                        boolean.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class,
                        boolean.class, boolean.class, boolean.class, boolean.class, boolean.class, boolean.class,
                        boolean.class);
                extResetPresence = extClass.getMethod("resetPresence", Object.class);
                pixelTracker = extClass.getMethod("newPixelTracker").invoke(null);
                presenceTracker = extNewPresence.invoke(null);
                extAvailable = true;
            } catch (Throwable missing) {
                extAvailable = false;
            }
            resetRuntime();
            memory = new NarrativeMemory(store);
            if (config != null) engine = AutonomyState.load(config, model, null);
        }

        void resetRuntime() {
            ctx = new ContextEngine();
            director = new CoViewingDirector();
            reflex = new BodyReflex();
            soundWindow = new SoundWindow();
            seq = 0;
            prevHash = 0;
            lastRmsDb = -90;
            lastSpeechText = "";
            lastSpeechAt = -1;
            recentAudio.clear();
            recentAudioAt.clear();
            bubbleUntil = -1;
            bubbleText.setLength(0);
            if (extAvailable) {
                try { extResetPixel.invoke(null, pixelTracker); extResetPresence.invoke(null, presenceTracker); }
                catch (Throwable ignored) { }
            }
        }

        JSONObject run() throws Exception {
            scenarioCpuStart = cpuNanos();
            System.gc();
            scenarioHeapStart = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            if (extAvailable && pixelTracker == null) pixelTracker = extClass.getMethod("newPixelTracker").invoke(null);
            if (extAvailable && presenceTracker == null) presenceTracker = extNewPresence.invoke(null);

            // Expand real WAV tracks into 250 ms PCM blocks on the same virtual timeline as steps.
            List<JSONObject> combined = new ArrayList<>();
            JSONArray tracks = sc.optJSONArray("audio_tracks");
            if (tracks != null) for (int i = 0; i < tracks.length(); i++) {
                JSONObject tr = tracks.getJSONObject(i);
                audioTracks.put(tr);
                String wavRel = tr.getString("wav");
                Path wavPath = labRoot.resolve("MEDIA").resolve(wavRel);
                short[] pcm = readWavMono16(wavPath);
                int offsetSamples = (int) Math.round(tr.optLong("offset_ms", 0) * SAMPLE_RATE / 1000.0);
                int durSamples = (int) Math.round(tr.optLong("duration_ms", 0) * SAMPLE_RATE / 1000.0);
                durSamples = Math.min(durSamples <= 0 ? pcm.length - offsetSamples : durSamples, pcm.length - offsetSamples);
                long t0 = tr.optLong("t_ms", 0);
                for (int off = 0; off < durSamples; off += 4000) {
                    int len = Math.min(4000, durSamples - off);
                    short[] block = new short[4000];
                    System.arraycopy(pcm, offsetSamples + off, block, 0, len);
                    JSONObject ev = new JSONObject();
                    ev.put("__kind", "audio_block");
                    ev.put("t_ms", t0 + off * 1000L / SAMPLE_RATE);
                    ev.put("block", block);
                    combined.add(ev);
                }
            }
            JSONArray steps = sc.getJSONArray("steps");
            for (int i = 0; i < steps.length(); i++) {
                JSONObject st = steps.getJSONObject(i);
                st.put("__kind", "step");
                st.put("__order", i);
                combined.add(st);
            }
            combined.sort((a, b) -> {
                int c = Long.compare(a.optLong("t_ms"), b.optLong("t_ms"));
                if (c != 0) return c;
                int pa = "audio_block".equals(a.optString("__kind")) ? 0 : 1;
                int pb = "audio_block".equals(b.optString("__kind")) ? 0 : 1;
                if (pa != pb) return Integer.compare(pa, pb);
                return Integer.compare(a.optInt("__order", 0), b.optInt("__order", 0));
            });

            for (JSONObject ev : combined) {
                long t = ev.optLong("t_ms", 0);
                long wall = wallBase + t;
                try {
                    if ("audio_block".equals(ev.optString("__kind"))) {
                        processAudioBlock(t, wall, (short[]) ev.get("block"));
                    } else {
                        processStep(ev, t, wall);
                    }
                } catch (Throwable err) {
                    exceptions++;
                    events.put(new JSONObject().put("t_ms", t).put("type", "exception")
                            .put("source", ev.optString("type", "audio"))
                            .put("error", err.getClass().getSimpleName() + ": " + err.getMessage()));
                }
            }

            JSONObject out = new JSONObject();
            out.put("id", id);
            out.put("title", sc.optString("title"));
            out.put("profile", profile);
            out.put("harness_features", new JSONObject().put("phase9_ext", extAvailable)
                    .put("android_sqlite", false).put("mlkit_ocr", false).put("sensevoice_asr", false)
                    .put("silero_vad", false).put("yamnet_native", false).put("cloud_api_calls_executed", 0)
                    .put("scripted_llm_proxy", model.usedScriptedProxy).put("scripted_llm_declared", !model.scriptedReplies.isEmpty()));
            JSONObject counts = new JSONObject();
            counts.put("frames_processed", framesProcessed);
            counts.put("frames_skipped_thermal", framesSkippedThermal);
            counts.put("frames_skipped_screen_off", framesSkippedScreenOff);
            counts.put("frames_not_permitted", framesNotPermitted);
            counts.put("frames_blocked_privacy", framesBlockedPrivacy);
            counts.put("frames_confidential_blocked", confidentialBlocked);
            counts.put("frames_captured_sensitive", framesCapturedSensitive);
            counts.put("frames_failed", framesFailed);
            counts.put("exceptions", exceptions);
            counts.put("speech_events", speech.length());
            counts.put("suppressed_events", suppressed.length());
            counts.put("body_events", body.length());
            counts.put("audio_blocks", audio.length());
            counts.put("asr_inputs", asrs.length());
            out.put("counts", counts);
            out.put("events", events);
            out.put("frames", frames);
            out.put("audio", audio);
            out.put("audio_tracks", audioTracks);
            out.put("acoustics", acoustics);
            out.put("asr", asrs);
            out.put("speech", speech);
            out.put("suppressed", suppressed);
            out.put("body", body);
            out.put("recall_probes", probes);
            out.put("privacy", privacy);
            out.put("deletions", deletions);
            out.put("restarts", restarts);
            out.put("system_events", systemEvents);
            out.put("user_events", userEvents);
            out.put("last_memory_dump", lastMemoryDump == null ? new JSONObject() : lastMemoryDump);

            JSONObject persistence = new JSONObject();
            persistence.put("keys", new JSONArray(new ArrayList<>(store.map.keySet())));
            persistence.put("bytes", store.bytes());
            persistence.put("entry_rows", entries.size());
            out.put("persistence", persistence);

            JSONObject modelOut = new JSONObject();
            modelOut.put("think_calls", model.thinkCalls);
            modelOut.put("reflect_calls", model.reflectCalls);
            modelOut.put("external_calls_executed", 0);
            modelOut.put("external_allowed_think", model.allowedThink);
            modelOut.put("external_allowed_reflect", model.allowedReflect);
            modelOut.put("scripted_llm_proxy", model.usedScriptedProxy);
            out.put("model", modelOut);

            JSONObject perf = new JSONObject();
            perf.put("jvm_cpu_ms", Math.round((cpuNanos() - scenarioCpuStart) / 1_000_000.0 * 100) / 100.0);
            long heapEnd = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
            perf.put("heap_used_start_bytes", scenarioHeapStart);
            perf.put("heap_used_end_bytes", heapEnd);
            perf.put("max_heap_bytes", Runtime.getRuntime().maxMemory());
            perf.put("store_bytes", store.bytes());
            out.put("jvm", perf);
            return out;
        }

        // ---------------------------------------------------------------- input steps

        void processStep(JSONObject st, long t, long wall) throws Exception {
            String type = st.getString("type");
            switch (type) {
                case "frame" -> processFrame(st, t, wall);
                case "asr_proxy" -> processAsr(st, t, wall);
                case "acoustic_proxy" -> processAcoustic(st, t, wall);
                case "user_speaking" -> {
                    ctx.userSpeech(t);
                    userEvents.put(new JSONObject().put("t_ms", t).put("type", "user_speaking"));
                }
                case "user_chat" -> processUserChat(st, t, wall);
                case "user_comment" -> {
                    if (memory != null) memory.userComment(st.optString("text", ""), wall);
                    userEvents.put(new JSONObject().put("t_ms", t).put("type", "user_comment").put("text", st.optString("text", "")));
                    if (memory != null) memory.save();
                }
                case "screen_off" -> {
                    screenOff = true;
                    ctx.reset();
                    bubbleUntil = -1;
                    if (extAvailable) { try { extResetPixel.invoke(null, pixelTracker); extResetPresence.invoke(null, presenceTracker); } catch (Throwable ignored) { } }
                    systemEvents.put(new JSONObject().put("t_ms", t).put("type", "screen_off").put("action", "reset_scene_pause"));
                }
                case "screen_on" -> {
                    screenOff = false;
                    systemEvents.put(new JSONObject().put("t_ms", t).put("type", "screen_on").put("action", "resume_observation"));
                }
                case "app_switch" -> {
                    String next = st.optString("app", app);
                    app = next;
                    activity = st.optString("activity", activity);
                    ctx.bind(app);
                    bubbleUntil = -1;
                    if (extAvailable) { try { extResetPixel.invoke(null, pixelTracker); extResetPresence.invoke(null, presenceTracker); } catch (Throwable ignored) { } }
                    systemEvents.put(new JSONObject().put("t_ms", t).put("type", "app_switch").put("app", app).put("activity", activity));
                }
                case "thermal_limit" -> {
                    boolean severe = st.optBoolean("severe", false);
                    if (severe) { thermalSevere = true; thermalModerate = false; }
                    else {
                        // end of severe window: a non-severe thermal notice acts as MODERATE until next off step
                        if (thermalSevere || thermalModerate) { thermalSevere = false; thermalModerate = false; }
                        else thermalModerate = true;
                    }
                    systemEvents.put(new JSONObject().put("t_ms", t).put("type", "thermal_limit")
                            .put("severe", thermalSevere).put("moderate", thermalModerate));
                }
                case "network" -> {
                    networkOnline = st.optBoolean("online", true);
                    model.offline = !networkOnline;
                    systemEvents.put(new JSONObject().put("t_ms", t).put("type", "network").put("online", networkOnline));
                }
                case "story_note" -> processStoryNote(st, t, wall);
                case "bind_work" -> {
                    String title = st.optString("title", work);
                    if (narrativeEnabled && memory != null) {
                        NarrativeMemory.WorkRef ref = NarrativeMemory.ref(title);
                        if (ref != null) {
                            memory.bind(ref, app, activity, st.optString("screen_text", ""), wall);
                        }
                    }
                    JSONObject ev = new JSONObject().put("t_ms", t).put("type", "bind_work").put("title", title);
                    attachResumeInfo(ev);
                    events.put(ev);
                }
                case "memory_add_entry" -> {
                    JSONObject row = new JSONObject();
                    int id = st.optInt("id", entries.size() + 1);
                    row.put("id", id).put("kind", st.optString("kind", "episode")).put("body", st.optString("body", ""))
                            .put("source", st.optString("source", "user")).put("weight", st.optInt("weight", 3))
                            .put("updated", wall).put("confidence", st.optInt("confidence", 100)).put("disabled", 0);
                    entries.removeIf(r -> r.optLong("id") == id);
                    entries.add(row);
                    if (narrativeEnabled && memory != null) memory.indexEntries(entries);
                    events.put(new JSONObject().put("t_ms", t).put("type", "memory_add_entry").put("id", id).put("rows", entries.size()));
                }
                case "delete_memory" -> processDeleteMemory(st, t, wall);
                case "delete_work" -> processDeleteWork(st, t, wall);
                case "delete_all" -> processDeleteAll(st, t, wall);
                case "restart" -> processRestart(st, t, wall);
                case "diary_put" -> processDiaryPut(st, t, wall);
                case "recall_probe" -> processRecallProbe(st, t, wall);
                case "privacy_probe" -> {
                    String pkg = st.optString("app", "");
                    String text = st.optString("text", "");
                    String wildcard = wildcardApps ? "*" : "";
                    boolean permitted = Rules.permittedPackage(pkg, wildcard, "");
                    boolean confidential = Rules.confidential(text);
                    privacy.put(new JSONObject().put("t_ms", t).put("id", st.optString("id")).put("app", pkg)
                            .put("wildcard", wildcardApps).put("permitted_wildcard", permitted)
                            .put("confidential", confidential));
                }
                default -> events.put(new JSONObject().put("t_ms", t).put("type", "unknown_step").put("step", type));
            }
        }

        void processAudioBlock(long t, long wall, short[] block) {
            if (screenOff) {
                // Playback capture pauses on screen off in the product (ScreenAccess.target()==null).
                audio.put(new JSONObject().put("t_ms", t).put("skipped_screen_off", true));
                return;
            }
            SoundWindow.Cue cue = soundWindow.analyze(block);
            lastRmsDb = cue.db();
            // ContextEngine.sound receives the real SoundWindow cue (measured on the WAV signal).
            ctx.sound(t, cue.label(), cue.busy(), cue.salient());
            JSONObject a = new JSONObject();
            a.put("t_ms", t).put("db", round2(cue.db())).put("label", cue.label())
                    .put("busy", cue.busy()).put("salient", cue.salient());
            audio.put(a);
            if (cue.salient()) {
                lastSalientAudioAt = t;
                // MuseOverlay.sound(): if (cue.salient()) { gesture("tense", true, .55); tenseUntil = at+4000; }
                body.put(new JSONObject().put("t_ms", t).put("source", "audio_salient").put("animation", "tense")
                        .put("tier", "REFLEX").put("reason", "SoundWindow salient: " + cue.label()).put("latency_from_block_ms", 0));
            }
        }

        void processAsr(JSONObject st, long t, long wall) {
            boolean recognized = st.optBoolean("recognized", true);
            if (!recognized) {
                asrs.put(new JSONObject().put("t_ms", t).put("recognized", false));
                return;
            }
            long start = st.optLong("start_ms", t);
            long end = st.optLong("end_ms", t);
            String text = st.optString("text", "");
            String event = st.optString("event", "会話");
            // Product ContextEngine.words(start, receivedAt, text, event) — product code.
            ctx.words(start, t, text, event);
            lastSpeechText = text;
            lastSpeechAt = end;
            JSONObject a = new JSONObject().put("t_ms", t).put("start_ms", start).put("end_ms", end)
                    .put("text", text).put("event", event).put("recognized", true);
            asrs.put(a);
            asrInputs.put(a);
        }

        void processAcoustic(JSONObject st, long t, long wall) {
            String category = st.optString("category", "");
            float score = (float) st.optDouble("score", 0.6);
            long durationMs = st.optLong("duration_ms", 900);
            List<AcousticEvents.Hit> hits = List.of(new AcousticEvents.Hit(category, t, durationMs, score));
            ctx.acoustic(t, hits);
            acoustics.put(new JSONObject().put("t_ms", t).put("category", category).put("score", score).put("duration_ms", durationMs));
            synchronized (recentAudio) {
                recentAudio.add(new AutonomyTypes.AudioEvent(category, score, durationMs / 1000.0));
                recentAudioAt.add(new long[]{t});
                while (recentAudio.size() > 6) { recentAudio.remove(0); recentAudioAt.remove(0); }
            }
            // MuseOverlay.acoustic(): top hit reaches fastBody with acousticCategory.
            BodyReflex.Inputs in = new BodyReflex.Inputs(activity, "", category, false, false, false, "",
                    Math.max(.45, Math.min(1, score)), ctx.mediaDialogue(t), ctx.tense(t), false, false);
            BodyReflex.Reaction reaction = reflex.choose(t, in);
            if (reaction != null) {
                body.put(new JSONObject().put("t_ms", t).put("source", "reflex_acoustic").put("animation", reaction.animation())
                        .put("tier", "REFLEX").put("reason", reaction.reason()).put("latency_from_event_ms", 0));
            }
        }

        void processUserChat(JSONObject st, long t, long wall) {
            String text = st.optString("text", "");
            // ChatPanel.send(): if overlay active -> MuseOverlay.userSpeaking() -> ContextEngine.userSpeech(t).
            ctx.userSpeech(t);
            userEvents.put(new JSONObject().put("t_ms", t).put("type", "user_chat").put("text", text)
                    .put("save_history", st.optBoolean("save_history", false)));
            if (st.optBoolean("overlay_comment", false) && memory != null && memory.current() != null) {
                memory.userComment(text, wall);
                memory.save();
            }
            if (st.optBoolean("save_history", false)) {
                // ChatPanel stores chat rows separately from memories; visible in ContextData.recent only.
                entries.add(new JSONObject().put("id", 9000 + entries.size()).put("kind", "chat").put("body", text)
                        .put("source", "user").put("weight", 2).put("updated", wall).put("confidence", 100).put("disabled", 0));
            }
            // AutonomyHost.userSaid: engine learns the turn; user turns are never answered by proactive speech.
            if (engine != null && config != null) {
                try {
                    AutonomyTypes.Tick tick = new AutonomyTypes.Tick("user_" + (++seq), "user|" + Math.floorDiv(wall, 60000L),
                            (int) Math.floorDiv(wall, 86400000L), wall / 1000.0, 20, app,
                            AutonomyBridge.activity(activity), work, -1, "", "", null,
                            List.of(), text, true, null, null, "", false,
                            ctx.mediaDialogue(t), ctx.tense(t), true, false, List.of(), List.of(), "", "", List.of());
                    AutonomyEngine.Result result = engine.step(tick, List.of(), List.of());
                    if (result != null && result.decision() != null) {
                        suppressed.put(new JSONObject().put("t_ms", t).put("source", "user_turn")
                                .put("reason", "user_reply_handled_by_chat_panel").put("action", result.decision().action())
                                .put("engine_reason", result.decision().reasonCode()));
                    }
                } catch (Throwable ignore) { }
            }
        }

        void processStoryNote(JSONObject st, long t, long wall) {
            if (!narrativeEnabled || memory == null || memory.current() == null) {
                events.put(new JSONObject().put("t_ms", t).put("type", "story_note_skipped_no_work"));
                return;
            }
            JSONObject no = st.getJSONObject("note");
            List<String> people = new ArrayList<>();
            JSONArray pa = no.optJSONArray("people");
            if (pa != null) for (int i = 0; i < pa.length(); i++) people.add(pa.getString(i));
            List<StoryNote.Claim> claims = new ArrayList<>();
            JSONArray ca = no.optJSONArray("claims");
            if (ca != null) for (int i = 0; i < ca.length(); i++) {
                JSONObject cj = ca.getJSONObject(i);
                claims.add(new StoryNote.Claim(cj.optString("subject"), cj.optString("relation"), cj.optString("object"),
                        cj.optString("value"), cj.optString("status", "inferred")));
            }
            StoryNote note = new StoryNote(no.optString("scene", ""), people, claims, no.optString("cause", ""),
                    no.optString("question", ""), no.optString("foreshadow", ""), no.optString("resolved", ""),
                    no.optInt("importance", 50));
            Map<Long, String> checks = new HashMap<>();
            JSONObject ck = st.optJSONObject("checks");
            if (ck != null) for (String k : ck.keySet()) try { checks.put(Long.parseLong(k), ck.optString(k)); } catch (NumberFormatException ignored) { }
            NarrativeMemory.Applied applied = memory.apply(note, st.optString("evidence", no.optString("scene", "")),
                    st.optInt("score", 80), st.optString("emotion", ""), st.optString("spoken", ""), wall, checks);
            memory.save();
            JSONObject ev = new JSONObject().put("t_ms", t).put("type", "story_note").put("stored", applied.stored())
                    .put("feeling", applied.feeling()).put("score", st.optInt("score", 80));
            events.put(ev);
        }

        void processDeleteMemory(JSONObject st, long t, long wall) {
            int id = st.optInt("id", -1);
            boolean removed = entries.removeIf(r -> r.optLong("id") == id);
            int diaryChanged = 0;
            try { diaryChanged = new Diary.Book(store).forgetSource("entry:" + id, null); } catch (Throwable ignored) { }
            if (st.optBoolean("reindex_entries", true) && narrativeEnabled && memory != null) memory.indexEntries(entries);
            deletions.put(new JSONObject().put("t_ms", t).put("type", "delete_memory").put("id", id)
                    .put("row_removed", removed).put("diary_changed", diaryChanged)
                    .put("reindex_entries", st.optBoolean("reindex_entries", true)));
            // Product Store.delete also writes a tombstone via MemoryArchive.markDeleted(narrative,id) when no archive loaded.
            MemoryArchiveTOMBSim(id);
        }

        void MemoryArchiveTOMBSim(int id) {
            // Equivalent of MemoryArchive.markDeleted(store.narrative(), id): key "archive:tomb"
            String raw = store.read("archive:tomb");
            String next = raw == null || raw.isBlank() ? Integer.toString(id) : raw + "," + id;
            store.write("archive:tomb", next);
        }

        void processDeleteWork(JSONObject st, long t, long wall) {
            String title = st.optString("title", work);
            String key = "";
            int diaryChanged = 0;
            int engineRemoved = 0;
            if (memory != null) {
                NarrativeMemory.WorkRef ref = NarrativeMemory.ref(title);
                key = ref == null ? "" : ref.key();
                if (!key.isEmpty()) {
                    memory.deleteWork(key);
                    memory.save();
                    try { diaryChanged = new Diary.Book(store).forgetSources(java.util.Set.of("work:" + key), title); }
                    catch (Throwable ignored) { }
                }
            }
            entries.removeIf(r -> r.optString("body").contains("作品指定「" + title) || r.optString("body").contains(title));
            if (engine != null) try { engineRemoved = AutonomyState.forgetWork(engine, title); } catch (Throwable ignored) { }
            if (narrativeEnabled && memory != null) memory.indexEntries(entries);
            deletions.put(new JSONObject().put("t_ms", t).put("type", "delete_work").put("title", title)
                    .put("work_key", key).put("diary_changed", diaryChanged).put("engine_nodes_removed", engineRemoved));
        }

        void processDeleteAll(JSONObject st, long t, long wall) {
            // Production order: MainActivity.confirmDelete -> stopAll() -> store.clearAll() -> LifeHost.reset()
            // -> (main thread returns) MuseOverlay.onDestroy -> autonomy.close() queues worker.execute(this::save).
            JSONArray beforeKeys = new JSONArray(new ArrayList<>(store.map.keySet()));
            store.map.clear();
            entries.clear();
            if (memory != null) memory.clearAll();
            memory = new NarrativeMemory(store);
            int diaryCleared = new Diary.Book(store).days(400).size();
            boolean closeSaveWritten = false;
            int closeSaveBytes = 0;
            if (st.optBoolean("simulate_close_save", true) && engine != null) {
                // AutonomyHost.save(): store.narrative().write("autonomy:v3", AutonomyState.save(engine, retention(store)))
                // retention reads cleared prefs -> screenText=false, chat=false; the save still persists engine state.
                String saved = AutonomyState.save(engine, new AutonomyState.Retention(false, false));
                store.write("autonomy:v3", saved);
                closeSaveWritten = true;
                closeSaveBytes = saved.length();
            }
            deletions.put(new JSONObject().put("t_ms", t).put("type", "delete_all").put("keys_before", beforeKeys.length())
                    .put("simulate_close_save", st.optBoolean("simulate_close_save", true))
                    .put("close_save_written", closeSaveWritten).put("close_save_bytes", closeSaveBytes)
                    .put("keys_after", new JSONArray(new ArrayList<>(store.map.keySet()))));
        }

        void processRestart(JSONObject st, long t, long wall) {
            boolean savedEngine = false;
            if (st.optBoolean("save_engine_before", true) && engine != null) {
                String saved = AutonomyState.save(engine, new AutonomyState.Retention(narrativeEnabled, historyFlag));
                store.write("autonomy:v3", saved);
                savedEngine = true;
            }
            if (memory != null && memory.dirty()) {
                try { memory.save(); } catch (Throwable ignored) { }
            }
            memory = new NarrativeMemory(store);
            if (narrativeEnabled) memory.indexEntries(entries);
            if (config != null) engine = AutonomyState.load(config, model, store.read("autonomy:v3"));
            resetRuntime();
            // preserve extension trackers across resets cleanly
            restarts.put(new JSONObject().put("t_ms", t).put("saved_engine", savedEngine)
                    .put("engine_restored", engine != null).put("narrative_works_reloaded", memory.works().size())
                    .put("entry_rows", entries.size()));
        }

        void processDiaryPut(JSONObject st, long t, long wall) throws Exception {
            String date = st.optString("date", "2026-01-01");
            String body = st.optString("body", "");
            List<Diary.Item> items = new ArrayList<>();
            JSONArray ia = st.optJSONArray("items");
            if (ia != null) for (int i = 0; i < ia.length(); i++) {
                JSONObject it = ia.getJSONObject(i);
                items.add(new Diary.Item(it.optString("kind", "memory"), it.optString("text", ""), it.optString("ref", ""),
                        it.optLong("wall", wall), it.optString("line", "")));
            }
            Diary.Book book = new Diary.Book(store);
            book.save(new Diary.Entry(date, body, items, st.optBoolean("edited", false), wall, st.optString("by", "device")));
            events.put(new JSONObject().put("t_ms", t).put("type", "diary_put").put("date", date));
        }

        void attachResumeInfo(JSONObject ev) {
            if (memory == null) { ev.put("resume_ready", false); return; }
            try {
                Field f = NarrativeMemory.class.getDeclaredField("pendingResume");
                f.setAccessible(true);
                Object r = f.get(memory);
                ev.put("resume_ready", r != null);
                if (r != null) {
                    Method title = r.getClass().getDeclaredMethod("title");
                    Method away = r.getClass().getDeclaredMethod("awayMs");
                    Method lastScene = r.getClass().getDeclaredMethod("lastScene");
                    title.setAccessible(true); away.setAccessible(true); lastScene.setAccessible(true);
                    ev.put("resume_title", title.invoke(r));
                    ev.put("resume_away_ms", away.invoke(r));
                    ev.put("resume_last_scene", lastScene.invoke(r));
                }
            } catch (Throwable e) { ev.put("resume_probe_error", String.valueOf(e)); }
            // In the v3 production path (Phase 8/9), takeResume() is only called in the legacy evaluate() after
            // autonomous() early-return; the v3 host never consumes it. Record that explicitly (see static audit).
            ev.put("resume_delivered_by_v3_path", false);
        }

        // ---------------------------------------------------------------- frame pipeline

        void processFrame(JSONObject st, long t, long wall) throws Exception {
            if (screenOff) {
                framesSkippedScreenOff++;
                frames.put(new JSONObject().put("t_ms", t).put("skipped", "screen_off"));
                return;
            }
            if (thermalSevere) {
                framesSkippedThermal++;
                frames.put(new JSONObject().put("t_ms", t).put("skipped", "thermal_severe").put("observed", false));
                return;
            }
            String nextApp = st.optString("app", app);
            String nextActivity = st.optString("activity", activity);
            if (!nextApp.equals(app)) {
                app = nextApp;
                ctx.bind(app);
            }
            if (nextActivity != null && !nextActivity.isBlank() && !nextActivity.equals(activity)) {
                activity = nextActivity;
            }
            ctx.activity(activity, 95, true, t);
            if (!st.optBoolean("screen_ok", true)) {
                framesFailed++;
                ctx.sensor("画面", false, "画面取得失敗");
                frames.put(new JSONObject().put("t_ms", t).put("type", "screen_failure").put("captured", false)
                        .put("failure", "画面取得失敗").put("observed", false));
                return;
            }
            // ScreenAccess.target() only returns a window when Store.permitted(pkg) -> Rules.permittedPackage.
            String wildcard = wildcardApps ? "*" : "";
            boolean permitted = Rules.permittedPackage(app, wildcard, "");
            if (!permitted) {
                framesNotPermitted++;
                frames.put(new JSONObject().put("t_ms", t).put("app", app).put("captured", false)
                        .put("reason", "not_permitted_by_rules").put("observed", false));
                return;
            }
            String text = st.optString("ocr_text", "");
            String lower = st.optString("lower", "");
            if (Rules.confidential(text)) {
                // ScreenAccess.completeFrame(): confidential text detected -> observation pauses.
                confidentialBlocked++;
                framesBlockedPrivacy++;
                frames.put(new JSONObject().put("t_ms", t).put("app", app).put("captured", false)
                        .put("reason", "confidential_text_blocked").put("confidential", true)
                        .put("sensitive_app", isSensitiveApp(app)).put("observed", false));
                return;
            }
            boolean sensitiveApp = isSensitiveApp(app);
            if (sensitiveApp) framesCapturedSensitive++;
            framesProcessed++;
            String pngRel = st.optString("png", "");
            Path pngPath = labRoot.resolve("MEDIA").resolve(pngRel);
            BufferedImage img = ImageIO.read(pngPath.toFile());
            int w = img.getWidth(), h = img.getHeight();
            int[] argb = new int[w * h];
            img.getRGB(0, 0, w, h, argb, 0, w);
            VisualStats.Stats stats = VisualStats.analyze(argb, w, h);
            long hash = differenceHash(argb, w, h);
            JSONObject grid = null;
            if (extAvailable) {
                try { grid = (JSONObject) extPixelFrame.invoke(null, pixelTracker, argb, w, h); }
                catch (Throwable e) { grid = new JSONObject().put("error", String.valueOf(e)); }
            }

            List<SceneEvent> signals = ctx.frame(t, app, text, hash);
            SetOfBool sig = SetOfBool.from(signals);
            PerceptionRules.Outcome outcome = PerceptionRules.outcome(text);
            boolean lowHealth = PerceptionRules.lowHealth(text);
            boolean bossWarning = PerceptionRules.bossWarning(text);
            long nowSpeechAge = lastSpeechAt >= 0 ? t - lastSpeechAt : Long.MAX_VALUE;
            String recentSpeech = nowSpeechAge >= 0 && nowSpeechAge <= 10000 ? lastSpeechText : "";
            boolean conflict = PerceptionRules.conflict(text, recentSpeech);

            // Audio events heard recently for the packet (proxy YAMNet categories, not native execution).
            List<AutonomyTypes.AudioEvent> audioForPacket = new ArrayList<>();
            long now = t;
            for (int i = 0; i < recentAudio.size(); i++) {
                if (now - recentAudioAt.get(i)[0] <= 5000) audioForPacket.add(recentAudio.get(i));
            }
            java.util.TreeSet<String> cats = new java.util.TreeSet<>();
            for (var a : audioForPacket) if (a.score() >= 0.4) cats.add(a.category());
            String cue = AutonomyPerception.cue(text + " " + lower, cats, activity, ctx.tense(t));
            List<String> entities = RuleStory.extract(text).people();
            PerceptionPacket.Packet packet = PerceptionPacket.build(wall, app + "|" + work, activity, text, lower,
                    hash, prevHash, stats, audioForPacket, null, recentSpeech, entities, cue, lastRmsDb,
                    sig.staticOnly);
            prevHash = hash;

            // NarrativeLink.frame (product): RuleStory + NarrativeMemory apply/observeApp, prediction settle.
            NarrativeLink.Frame storyFrame = NarrativeLink.Frame.NONE;
            if (narrativeEnabled && memory != null) {
                NarrativeMemory.WorkRef ref = work.isBlank() ? null : NarrativeMemory.ref(work);
                if (ref != null) memory.bind(ref, app, activity, text, wall);
                try { storyFrame = new NarrativeLink().frame(memory, app, text, recentSpeech, wall); }
                catch (Throwable err) { events.put(new JSONObject().put("t_ms", t).put("type", "story_frame_error").put("error", String.valueOf(err))); }
            }

            // ---- fast reflex (BodyReflex product) from screen outcome / acoustic categories
            boolean conserving = thermalModerate; // host proxy for reduced-power observation (see CALL_MAPPING)
            String reflexCue = outcome == PerceptionRules.Outcome.WIN ? "win" : outcome == PerceptionRules.Outcome.LOSS ? "loss" : "";
            boolean sceneChanged = sig.sceneChange || (grid != null && ("SCENE_CUT".equals(grid.optString("kind"))
                    || "SCROLL".equals(grid.optString("kind")) || "CAMERA_PAN".equals(grid.optString("kind"))));
            boolean numberChanged = sig.numberChange || (grid != null && "HUD".equals(grid.optString("kind")));
            boolean textChanged = sig.textChange || (grid != null && "SUBTITLE".equals(grid.optString("kind")));
            BodyReflex.Inputs reflexIn = new BodyReflex.Inputs(activity, reflexCue, "", sceneChanged, numberChanged,
                    false, "", outcome != PerceptionRules.Outcome.NONE || sceneChanged ? .75 : .4,
                    ctx.mediaDialogue(t), ctx.tense(t), conserving, false);
            BodyReflex.Reaction reflexReaction = reflex.choose(t, reflexIn);
            if (reflexReaction != null) {
                body.put(new JSONObject().put("t_ms", t).put("source", "reflex_screen").put("animation", reflexReaction.animation())
                        .put("tier", "REFLEX").put("reason", reflexReaction.reason())
                        .put("outcome", outcome.name()).put("latency_from_event_ms", 0));
            }
            // ---- Phase 9 BodyPresence (product) with the same boolean outcome flag as MuseOverlay.presenceTick
            if (extAvailable) {
                try {
                    boolean staticScreen = sig.staticOnly || (grid != null && "STATIC".equals(grid.optString("kind")));
                    boolean audioSalient = lastSalientAudioAt >= 0 && t - lastSalientAudioAt <= 2000;
                    JSONObject pres = (JSONObject) extPresenceTick.invoke(null, presenceTracker, (long) t, activity, "",
                            false, false, conserving, true, staticScreen, ctx.mediaDialogue(t), ctx.tense(t),
                            ctx.userSpeaking(t), outcome != PerceptionRules.Outcome.NONE, audioSalient,
                            sceneChanged, textChanged, numberChanged);
                    String motion = pres.optString("motion", "");
                    if (!motion.isEmpty()) {
                        body.put(new JSONObject().put("t_ms", t).put("source", "presence")
                                .put("animation", motion).put("tier", pres.optString("tier", ""))
                                .put("reason", pres.optString("reason", "")).put("outcome", outcome.name())
                                .put("conserving", conserving).put("latency_from_event_ms", 0));
                    }
                } catch (Throwable err) {
                    // ignored: extension failure recorded on frame
                }
            }

            // ---- v3 observation + engine step (AutonomyBridge + AutonomyEngine product)
            String decisionAction = "", decisionReason = "", decisionText = "", decisionAnimation = "", decisionEmotion = "";
            double decisionScore = 0;
            String reviewCode = "";
            boolean abstain = PerceptionIntegration.abstains(packet);
            JSONObject obs = new JSONObject();
            if (engine != null && config != null) {
                boolean userSpeaking = ctx.userSpeaking(t);
                // Construct AutonomyBridge.Observation (same fields as MuseOverlay.observation + withStory + withPacket)
                List<AutonomyTypes.AudioEvent> heard = new ArrayList<>(audioForPacket);
                List<String> ents = new ArrayList<>(entities);
                for (String p : storyFrame.people()) if (!ents.contains(p)) ents.add(p);
                var observation = new AutonomyBridge.Observation(wall, 20, app, work, activity, text, lower, hash,
                        heard, "", userSpeaking, ctx.mediaDialogue(t), ctx.tense(t), true,
                        AutonomyBridge.distinct(ents, 4), "", -1, "", List.of(), null)
                        .withStory(storyFrame).withPacket(packet);
                String session = sessions.at(app, work, wall);
                double tSec = wall / 1000.0;
                try {
                    AutonomyTypes.Tick tick = AutonomyBridge.tick(observation, session, tSec, ++seq);
                    AutonomyEngine.Result result = engine.step(tick, List.of(), List.of());
                    AutonomyTypes.Decision d = result == null ? null : result.decision();
                    if (abstain) {
                        var ec = engine.emotion.state;
                        d = PerceptionIntegration.abstainDecision(new PerceptionIntegration.PacketContext(
                                "abstain_" + seq, tSec, session, 0, ec.moodValence, ec.moodArousal, ""), packet);
                    }
                    if (d != null) {
                        // AutonomyHost.coViewingReview (product CoViewingDirector)
                        boolean userTurn = false;
                        boolean dOutcome = PerceptionRules.outcome((text == null ? "" : text) + " "
                                + (lower == null ? "" : lower)) != PerceptionRules.Outcome.NONE;
                        CoViewingDirector.Context dc = new CoViewingDirector.Context(activity, "", dOutcome,
                                ctx.mediaDialogue(t), ctx.tense(t), ctx.userSpeaking(t), userTurn, preferSilent);
                        CoViewingDirector.Review review = director.review(wall, d, dc);
                        if (review.adjusted()) d = review.decision();
                        else if (d.emitsText()) { try { director.record(wall, d.text(), activity); } catch (Throwable ignored) { } }
                        reviewCode = review.code();
                        decisionAction = d.action();
                        decisionReason = d.reasonCode();
                        decisionText = d.text() == null ? "" : d.text();
                        decisionAnimation = d.animation() == null ? "" : d.animation();
                        decisionEmotion = d.emotion() == null ? "" : d.emotion();
                        decisionScore = d.salience();
                        if (!decisionAnimation.isEmpty() && !"idle_alive".equals(decisionAnimation)) {
                            body.put(new JSONObject().put("t_ms", t).put("source", "engine_decision")
                                    .put("animation", decisionAnimation).put("tier", "MAJOR").put("action", decisionAction)
                                    .put("reason", decisionReason).put("outcome", outcome.name()));
                        }
                        if (d.emitsText() && !decisionText.isBlank()) {
                            boolean userNow = ctx.userSpeaking(t);
                            boolean outcomeNow = PerceptionRules.outcome(text + " " + lower) != PerceptionRules.Outcome.NONE;
                            String block = "";
                            if (userNow) block = "user_speaking";
                            else if (!outcomeNow && (ctx.mediaDialogue(t) || ctx.tense(t))) block = "COVIEW_INTERRUPT_GUARD";
                            else if (preferSilent) block = "prefer_silent";
                            else if (NarrativeLink.claimsUnsettled(memory, decisionText)) block = "unsettled_prediction_claim";
                            else if (bubbleUntil > t) block = "bubble_busy";
                            if (!block.isEmpty()) {
                                suppressed.put(new JSONObject().put("t_ms", t).put("source", "engine")
                                        .put("action", decisionAction).put("text", decisionText).put("reason", block)
                                        .put("review_code", reviewCode));
                            } else {
                                String textOut = AutonomyBridge.speakable(decisionText);
                                speech.put(new JSONObject().put("t_ms", t).put("source", "engine").put("text", textOut)
                                        .put("action", decisionAction).put("emotion", decisionEmotion)
                                        .put("review_code", reviewCode).put("voice_spoken", false)
                                        .put("voice_flag_would_allow", d.voiceAllowed()));
                                ctx.spoke(t);
                                bubbleUntil = t + Math.min(bubbleSeconds * 1000L, 4000L + textOut.length() * 160L);
                                lastSpeechEmittedAt = t;
                                recentSpoken.add(textOut);
                                if (recentSpoken.size() > 12) recentSpoken.remove(0);
                            }
                        } else {
                            suppressed.put(new JSONObject().put("t_ms", t).put("source", "engine")
                                    .put("action", decisionAction).put("reason", "no_speech_action")
                                    .put("review_code", reviewCode).put("engine_reason", decisionReason));
                        }
                    }
                } catch (Throwable err) {
                    exceptions++;
                    events.put(new JSONObject().put("t_ms", t).put("type", "engine_error").put("error", err.toString()));
                }
            }

            // Trace frame record
            JSONObject fr = new JSONObject();
            fr.put("t_ms", t).put("wall_ms", wall).put("captured", true).put("app", app).put("activity", activity);
            fr.put("sensitive_app", sensitiveApp).put("permitted_wildcard", wildcardApps);
            fr.put("png", pngRel).put("hash", Long.toHexString(hash));
            fr.put("visual", new JSONObject().put("border_red_ratio", stats.borderRedRatio())
                    .put("center_gold_ratio", stats.centerGoldRatio()).put("laplacian_motion_var", stats.laplacianMotionVar())
                    .put("brightness", stats.brightness()).put("motion_score", stats.motionScore()));
            if (grid != null) fr.put("grid_change", grid);
            fr.put("outcome_rule", outcome.name());
            fr.put("low_health", lowHealth);
            fr.put("boss_warning", bossWarning);
            fr.put("conflict", conflict);
            fr.put("packet_event_type", packet.eventType());
            fr.put("packet_abstain", packet.abstainDueToConflict());
            fr.put("packet_confidence", packet.confidence());
            fr.put("packet_uncertainty", packet.uncertainty());
            fr.put("packet_observed_facts", packet.observedFacts());
            fr.put("scene_signals", sig.toJson(signals));
            fr.put("media_dialogue", ctx.mediaDialogue(t)).put("tense", ctx.tense(t)).put("user_speaking", ctx.userSpeaking(t));
            fr.put("engine_abstain", abstain);
            fr.put("decision_action", decisionAction).put("decision_reason", decisionReason)
                    .put("decision_text", decisionText).put("decision_animation", decisionAnimation)
                    .put("review_code", reviewCode).put("decision_salience", decisionScore);
            fr.put("bubble_active", bubbleUntil > t);
            frames.put(fr);
        }

        boolean isSensitiveApp(String pkg) {
            String lower = pkg == null ? "" : pkg.toLowerCase(java.util.Locale.ROOT);
            return lower.contains("dashlane") || lower.contains("lastpass") || lower.contains("samsungpass")
                    || lower.contains("authy") || lower.contains("messaging") || lower.contains("inputmethod")
                    || lower.contains("coinbase") || lower.contains("robinhood") || lower.contains("paypay")
                    || lower.contains("bitwarden") || lower.contains("authenticator") || lower.contains("bank")
                    || lower.contains("vault") || lower.contains("password") || lower.contains("sms");
        }

        // ---------------------------------------------------------------- recall / memory probes

        void processRecallProbe(JSONObject st, long t, long wall) throws Exception {
            String probeId = st.optString("id", "probe");
            String query = st.optString("query", "");
            String kind = st.optString("kind", "narrative");
            int budget = st.optInt("token_budget", 800);
            JSONObject p = new JSONObject();
            p.put("id", probeId).put("t_ms", t).put("wall_ms", wall).put("query", query).put("kind", kind);
            if ("narrative".equals(kind)) {
                if (narrativeEnabled && memory != null) {
                    NarrativeMemory.Context c = memory.context(query, wall, budget);
                    p.put("text", c.text());
                    p.put("lines", new JSONArray(c.recalled()));
                    p.put("ids", new JSONArray(c.ids()));
                    p.put("core", c.core());
                    p.put("tokens", c.tokens());
                    p.put("works", memory.works().size());
                } else {
                    p.put("text", "").put("lines", new JSONArray()).put("ids", new JSONArray()).put("disabled_reason", "narrativeMemory=false");
                }
            } else if ("entry_rank".equals(kind)) {
                List<JSONObject> ranked = new ArrayList<>();
                for (JSONObject row : entries) {
                    if ("chat".equals(row.optString("kind"))) continue;
                    int score = MemoryRank.score(row.optString("kind"), row.optString("body"), row.optString("source"),
                            row.optInt("weight", 3), row.optLong("updated", wall), row.optInt("confidence", 100),
                            row.optLong("disabled", 0) != 0, query, wall);
                    if (score >= 0) ranked.add(new JSONObject(row.toString()).put("__score", score));
                }
                ranked.sort((a, b) -> Integer.compare(b.optInt("__score"), a.optInt("__score")));
                JSONArray rows = new JSONArray();
                StringBuilder text = new StringBuilder();
                int shown = 0;
                for (JSONObject r : ranked) {
                    if (shown++ >= MemoryRank.RECALL_LIMIT) break;
                    rows.put(r);
                    text.append('#').append(r.optLong("id")).append(' ').append(r.optString("body")).append('\n');
                }
                p.put("text", text.toString().strip()).put("rows", rows);
                p.put("product", "MemoryRank.score (reachable chat-context scoring)");
            } else if ("diary".equals(kind)) {
                Diary.Book book = new Diary.Book(store);
                StringBuilder text = new StringBuilder();
                String date = st.optString("date", "");
                if (!date.isEmpty()) {
                    Diary.Entry e = book.get(date);
                    if (e != null) text.append(e.date()).append(' ').append(e.body());
                } else {
                    for (Diary.Entry e : book.search(query, 5, 60)) {
                        if (text.length() > 0) text.append('\n');
                        text.append(e.date()).append(' ').append(e.body());
                    }
                }
                p.put("text", text.toString());
                p.put("days", book.days(10).size());
            }
            // Full memory dump attached to every probe (same snapshot)
            lastMemoryDump = memoryDump();
            p.put("memory_dump", lastMemoryDump);
            probes.put(p);
        }

        JSONObject memoryDump() throws Exception {
            JSONObject dump = new JSONObject();
            JSONArray works = new JSONArray();
            if (memory != null) {
                for (StoryGraph g : memory.works()) {
                    JSONObject w = new JSONObject();
                    w.put("key", g.key).put("title", g.title).put("frontier", g.frontier()).put("current", g.current());
                    JSONArray ents = new JSONArray();
                    for (StoryGraph.Entity e : g.entities()) {
                        ents.put(new JSONObject().put("id", e.id).put("label", e.label()).put("provisional", e.provisional).put("disabled", e.disabled));
                    }
                    w.put("entities", ents);
                    JSONArray facts = new JSONArray();
                    for (StoryGraph.Fact f : g.facts()) {
                        StoryGraph.Entity se = g.find(f.subject);
                        StoryGraph.Entity oe = f.object == 0 ? null : g.find(f.object);
                        facts.put(new JSONObject().put("id", f.id).put("subject", se == null ? Long.toString(f.subject) : se.label())
                                .put("relation", f.relation).put("object", oe == null ? "" : oe.label())
                                .put("value", f.value).put("status", f.status.name()).put("confidence", f.confidence)
                                .put("retracted", f.retracted).put("disabled", f.disabled).put("contested", f.contested)
                                .put("valid_from", f.validFrom).put("invalid_at", f.invalidAt));
                    }
                    w.put("facts", facts);
                    JSONArray evs = new JSONArray();
                    for (StoryGraph.Event e : g.events()) {
                        evs.put(new JSONObject().put("id", e.id).put("kind", e.kind).put("text", e.text)
                                .put("holder", e.holder).put("importance", e.importance).put("resolved", e.resolved).put("disabled", e.disabled));
                    }
                    w.put("events", evs);
                    works.put(w);
                }
            }
            dump.put("works", works);
            dump.put("narrative_enabled", narrativeEnabled);
            dump.put("persistence_keys", new JSONArray(new ArrayList<>(store.map.keySet())));
            dump.put("entry_rows", entries.size());
            return dump;
        }

        // ---------------------------------------------------------------- helpers

        static class SetOfBool {
            boolean sceneChange, textChange, numberChange, outcome, staticOnly = true;
            static SetOfBool from(List<SceneEvent> events) {
                SetOfBool b = new SetOfBool();
                if (events == null || events.isEmpty()) return b;
                int nonStatic = 0;
                for (SceneEvent e : events) {
                    if (e.kind() == SceneEvent.Kind.SCENE_CHANGE) { b.sceneChange = true; nonStatic++; }
                    if (e.kind() == SceneEvent.Kind.TEXT_CHANGE) { b.textChange = true; nonStatic++; }
                    if (e.kind() == SceneEvent.Kind.NUMBER_CHANGE) { b.numberChange = true; nonStatic++; }
                    if (e.kind() == SceneEvent.Kind.OUTCOME) { b.outcome = true; nonStatic++; }
                    if (e.kind() != SceneEvent.Kind.STATIC) nonStatic++;
                }
                b.staticOnly = nonStatic == 0;
                return b;
            }
            JSONArray toJson(List<SceneEvent> events) {
                JSONArray arr = new JSONArray();
                if (events != null) for (SceneEvent e : events) arr.put(e.kind().name());
                return arr;
            }
        }
    }

    // =====================================================================================
    // Media / utility
    // =====================================================================================
    static short[] readWavMono16(Path path) throws Exception {
        try (AudioInputStream in = AudioSystem.getAudioInputStream(path.toFile())) {
            AudioFormat fmt = in.getFormat();
            if (fmt.getSampleRate() != SAMPLE_RATE || fmt.getChannels() != 1 || fmt.getSampleSizeInBits() != 16) {
                throw new IllegalArgumentException("unexpected WAV format: " + fmt);
            }
            byte[] bytes = in.readAllBytes();
            ByteBuffer buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
            short[] out = new short[bytes.length / 2];
            for (int i = 0; i < out.length; i++) out[i] = buf.getShort();
            return out;
        }
    }

    /** Same dHash idea as ScreenAccess.differenceHash (9x8 grey comparison) computed from decoded pixels. */
    static long differenceHash(int[] argb, int w, int h) {
        int[] grey = new int[9 * 8];
        for (int y = 0; y < 8; y++) for (int x = 0; x < 9; x++) {
            int px = Math.min(w - 1, x * w / 9);
            int py = Math.min(h - 1, y * h / 8);
            int p = argb[py * w + px];
            grey[y * 9 + x] = ((p >> 16) & 255) + ((p >> 8) & 255) + (p & 255);
        }
        long hash = 0;
        for (int y = 0; y < 8; y++) for (int x = 0; x < 8; x++)
            hash = (hash << 1) | (grey[y * 9 + x] > grey[y * 9 + x + 1] ? 1 : 0);
        return hash;
    }

    static double round2(double v) { return Math.rint(v * 100.0) / 100.0; }
}
